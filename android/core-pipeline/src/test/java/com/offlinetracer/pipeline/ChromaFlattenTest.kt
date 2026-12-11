package com.offlinetracer.pipeline

import com.offlinetracer.imaging.Chroma
import com.offlinetracer.imaging.Flatten
import com.offlinetracer.imaging.GrayF
import com.offlinetracer.imaging.Noise
import com.offlinetracer.imaging.RgbaImage
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ChromaFlattenTest {

    private class Xorshift(private var state: Int) {
        fun next(): Double {
            var x = state
            x = x xor (x shl 13)
            x = x xor (x ushr 17)
            x = x xor (x shl 5)
            state = x
            return (x.toLong() and 0xFFFFFFFFL).toDouble() / 4294967296.0
        }
    }

    private fun colourNoise(w: Int, h: Int, sigma: Double): RgbaImage {
        val rng = Xorshift(0x9E3779B9.toInt())
        val px = IntArray(w * h)
        val base = intArrayOf(176, 120, 72)
        for (i in 0 until w * h) {
            val c = IntArray(3) { k ->
                val u = max(rng.next(), 1e-12)
                val g = sqrt(-2 * ln(u)) * cos(2 * Math.PI * rng.next())
                min(255L, max(0L, Math.round(base[k] + sigma * g))).toInt()
            }
            px[i] = (0xFF shl 24) or (c[0] shl 16) or (c[1] shl 8) or c[2]
        }
        return RgbaImage(w, h, px)
    }

    private fun luma(v: Int): Double =
        0.299 * ((v ushr 16) and 0xFF) + 0.587 * ((v ushr 8) and 0xFF) + 0.114 * (v and 0xFF)

    private fun gradientPage(w: Int, h: Int, lightOnDark: Boolean): GrayF {
        val g = GrayF(w, h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val paper = 150.0 + 90.0 * x / (w - 1)
                val ink = (x % 37 == 5) || (y % 41 == 9)
                val v = if (lightOnDark) (if (ink) 230.0 else 255.0 - paper) else (if (ink) 40.0 else paper)
                g.data[y * w + x] = (v / 255).toFloat()
            }
        }
        return g
    }

    @Test
    fun colourNoiseIsSmoothedAndBrightnessIsKept() {
        val noisy = colourNoise(96, 80, 9.0)
        val before = Noise.estimate(noisy)
        assertTrue(Chroma.applies(before.sigmaCb, before.sigmaCr))
        val r = Chroma.radius(before.sigmaCb, before.sigmaCr)
        assertEquals(Chroma.halo(r), 2 * (2 * r + 2))
        val out = Chroma.denoise(noisy, r)
        val after = Noise.estimate(out)
        assertTrue(after.sigmaCb < before.sigmaCb / 2, "Cb ${before.sigmaCb} -> ${after.sigmaCb}")
        assertTrue(after.sigmaCr < before.sigmaCr / 2, "Cr ${before.sigmaCr} -> ${after.sigmaCr}")
        var worst = 0.0
        for (i in noisy.pixels.indices) worst = max(worst, abs(luma(out.pixels[i]) - luma(noisy.pixels[i])))
        assertTrue(worst < 3.0, "luma moved by $worst")
        val banded = Chroma.denoiseBands(noisy, r, 32) {}
        assertEquals(noisy.width, banded.width)
        assertFalse(Chroma.applies(1.9, 1.9))
    }

    @Test
    fun anUnevenPageIsFlattenedAndAnEvenOneIsLeftAlone() {
        val page = gradientPage(240, 160, false)
        val lighting = Flatten.measureGray(page)
        assertFalse(lighting.lightOnDark)
        assertTrue(Flatten.uneven(lighting), "u = ${lighting.unevenness}")
        val flat = Flatten.applyGray(page, lighting)
        val left = flat.data[80 * 240 + 20] * 255
        val right = flat.data[80 * 240 + 230] * 255
        assertTrue(abs(left - right) < 12, "background $left vs $right")
        val dark = Flatten.measureGray(gradientPage(240, 160, true))
        assertTrue(dark.lightOnDark)
        val even = GrayF(120, 90).also { it.data.fill(0.9f) }
        assertFalse(Flatten.uneven(Flatten.measureGray(even)))
        val shapes = GrayF(240, 160).also { it.data.fill(0.92f) }
        for (y in 30 until 130) for (x in 20 until 110) shapes.data[y * 240 + x] = 0.3f
        for (y in 50 until 150) for (x in 150 until 230) shapes.data[y * 240 + x] = 0.55f
        assertFalse(Flatten.uneven(Flatten.measureGray(shapes)))
    }

    @Test
    fun theTraceStageObeysTheSetting() {
        val page = gradientPage(240, 160, false)
        val notes = ArrayList<String>()
        assertSame(page, StageOps.flatten(page, LightingMode.OFF, notes).image)
        assertEquals("on", StageOps.flatten(page, LightingMode.AUTO, notes).variant)
        val even = GrayF(120, 90).also { it.data.fill(0.9f) }
        assertEquals("measured", StageOps.flatten(even, LightingMode.AUTO, notes).variant)
        assertEquals("on", StageOps.flatten(even, LightingMode.ON, notes).variant)
    }

    @Test
    fun cleanPhotoAnnouncesEvenLightingAndReportsIt() {
        assertTrue(CleanPhoto.CAPABILITIES.evenLighting)
        val noisy = colourNoise(64, 48, 9.0)
        val plain = CleanPhoto.run(noisy, CleanPhotoOptions(deblock = false))
        assertFalse(plain.report.flattened)
        val even = CleanPhoto.run(noisy, CleanPhotoOptions(deblock = false, evenLighting = true))
        assertTrue(even.report.flattened)
        assertTrue(even.report.params.evenLighting)
    }
}
