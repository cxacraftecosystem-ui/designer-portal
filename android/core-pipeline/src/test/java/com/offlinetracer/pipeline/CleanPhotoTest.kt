package com.offlinetracer.pipeline

import com.offlinetracer.imaging.Color
import com.offlinetracer.imaging.Noise
import com.offlinetracer.imaging.NoiseSpec
import com.offlinetracer.imaging.RgbaImage
import com.offlinetracer.imaging.Xorshift32
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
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

class CleanPhotoTest {

    private fun grey(w: Int, h: Int, sigma: Double): RgbaImage {
        val rng = Xorshift32(0x9E3779B9.toInt())
        val px = IntArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val base = 96 + (x * 64.0) / w + (if (y % 40 < 20) 0 else 40)
                val u = max(rng.next(), 1e-12)
                val v = rng.next()
                val g = sqrt(-2 * ln(u)) * cos(2 * Math.PI * v)
                val c = min(255L, max(0L, Math.round(base + sigma * g))).toInt()
                px[y * w + x] = (0xFF shl 24) or (c shl 16) or (c shl 8) or c
            }
        }
        return RgbaImage(w, h, px)
    }

    @Test
    fun theEstimateReadsZeroOnAFlatImageAndTheAddedSigmaOnANoisyOne() {
        assertTrue(Noise.estimate(grey(96, 64, 0.0)).sigmaY < 0.5)
        for (sigma in doubleArrayOf(5.0, 10.0, 20.0)) {
            val e = Noise.estimate(grey(160, 120, sigma))
            assertTrue(abs(e.sigmaY - sigma) / sigma < 0.15, "sigma $sigma read as ${e.sigmaY}")
            assertTrue(e.sigmaCb < 1 && e.sigmaCr < 1)
        }
    }

    @Test
    fun theModeTableFollowsTheSpecRows() {
        assertEquals(Noise.PLAN_NONE, Noise.plan("AUTO", 1f, 1.4, 1).mode)
        val bilateral = Noise.plan("AUTO", 1f, 3.0, 1)
        assertEquals(Noise.PLAN_BILATERAL, bilateral.mode)
        assertEquals(1.75, bilateral.sigmaSpace)
        assertEquals(7.5 / 255, bilateral.sigmaRange)
        val aniso = Noise.plan("AUTO", 1f, 10.0, 1)
        assertEquals(9, aniso.iterations)
        assertEquals((20.0 / 255).toFloat(), aniso.kappa)
        val strong = Noise.plan("AUTO", 1f, 20.0, 3)
        assertEquals(Noise.PLAN_MEDIAN_BILATERAL, strong.mode)
        assertEquals(NoiseSpec.STRONG_MEDIAN_RADIUS, strong.medianRadius)
        assertEquals(20.0, strong.sigma)
        assertEquals(1 + 6.0 / 4, strong.sigmaSpace)
        assertEquals(14.0 * 2.5 / 255, strong.sigmaRange)
        assertEquals(1 + 6.0 / 4, Noise.plan("BILATERAL", 1f, 20.0, 1).sigmaSpace)
        assertEquals(1 + 5.0 / 4, Noise.plan("BILATERAL", 1f, 5.0, 1).sigmaSpace)
        assertEquals(Noise.PLAN_ANISOTROPIC, Noise.plan("AUTO", 2f, 3.0, 1).mode)
        assertEquals(Noise.PLAN_NONE, Noise.plan("AUTO", 0f, 30.0, 1).mode)
        assertEquals(Noise.PLAN_NONE, Noise.plan("NONE", 1f, 30.0, 1).mode)
        assertEquals(Noise.PLAN_MEDIAN_BILATERAL, Noise.plan("MEDIAN", 1f, 20.0, 2).mode)
        assertEquals(Noise.PLAN_BILATERAL, Noise.plan("MEDIAN", 1f, 3.0, 2).mode)
        assertEquals(Noise.PLAN_ANISOTROPIC, Noise.plan("MEDIAN", 1f, 10.0, 2).mode)
        assertEquals(Noise.PLAN_BILATERAL, Noise.plan("ANISOTROPIC", 1f, 3.0, 2).mode)
    }

    @Test
    fun despeckleSizesScaleWithWorkingSizeAndNoise() {
        assertEquals(96, Noise.effectiveMinBlobArea(24, 2048, 0.0))
        assertEquals(48, Noise.effectiveMinBlobArea(24, 1024, 12.0))
        assertEquals(24, Noise.effectiveMinBlobArea(24, 1024, 4.0))
        assertEquals(12, Noise.effectiveLength(12, 512))
        assertEquals(1, Noise.effectiveLength(1, 300))
        assertEquals(16, Noise.effectiveMinBlobArea(16, 256, 0.0))
    }

    @Test
    fun aLongBlobAboveTheNoiseFreeDustSizeIsAStroke() {
        assertTrue(Noise.keepsStroke(194, 106, 160, 440))
        assertFalse(Noise.keepsStroke(194, 83, 160, 440))
        assertTrue(Noise.keepsStroke(160, 84, 160, 440))
        assertFalse(Noise.keepsStroke(159, 300, 160, 440))
    }

    @Test
    fun cleanPhotoLowersTheNoiseInBandsAndReportsTheSameJsonAsTheWeb() {
        val noisy = grey(80, 600, 10.0)
        val result = Pipeline.cleanPhoto(noisy)
        val report = result.report
        assertEquals("CLEAN_PHOTO", report.method)
        assertEquals(NoiseSpec.ENGINE_VERSION, report.engineVersion)
        assertEquals(Noise.PLAN_ANISOTROPIC, report.params.appliedMode)
        assertTrue(report.sigmaYAfter < report.sigmaYBefore / 2)
        val plan = Noise.plan("AUTO", 1f, report.sigmaYBefore, 1)
        val original = Color.toGray(noisy)
        val whole = Noise.apply(original, plan)
        for (i in intArrayOf(0, 80 * 255 + 7, 80 * 256 + 40, 80 * 599 + 79)) {
            val delta = (whole.data[i].toDouble() - original.data[i].toDouble()) * 255
            val expected = min(255L, max(0L, Math.round((noisy.pixels[i] and 0xFF) + delta))).toInt()
            assertEquals(expected, result.image.pixels[i] and 0xFF, "pixel $i")
        }
        val keys = Json.parseToJsonElement(Json.encodeToString(CleanPhotoReport.serializer(), report)).jsonObject.keys.toList()
        assertEquals(
            listOf(
                "method", "engineVersion", "params", "sigmaY_before", "sigmaY_after", "sigmaCb", "sigmaCr",
                "blockiness", "deblocked", "flattened", "width", "height",
            ),
            keys,
        )
        val clean = grey(64, 48, 0.0)
        val untouched = CleanPhoto.run(clean, CleanPhotoOptions(deblock = false))
        assertEquals(Noise.PLAN_NONE, untouched.report.params.appliedMode)
        assertSame(clean, untouched.image)
    }
}
