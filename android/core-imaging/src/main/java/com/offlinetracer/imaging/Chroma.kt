package com.offlinetracer.imaging

import kotlin.math.floor

object Chroma {

    fun applies(sigmaCb: Double, sigmaCr: Double): Boolean =
        sigmaCb >= NoiseSpec.CHROMA_SKIP_BELOW || sigmaCr >= NoiseSpec.CHROMA_SKIP_BELOW

    fun radius(sigmaCb: Double, sigmaCr: Double): Int {
        val s = if (sigmaCb > sigmaCr) sigmaCb else sigmaCr
        val r = Math.round(NoiseSpec.CHROMA_RADIUS_PER_SIGMA * s).toInt()
        return if (r > NoiseSpec.CHROMA_RADIUS_MIN) r else NoiseSpec.CHROMA_RADIUS_MIN
    }

    fun halo(r: Int): Int = NoiseSpec.CHROMA_DOWNSCALE * (2 * r + 2)

    private fun channel(v: Double): Int {
        val c = Math.round(v)
        return if (c < 0L) 0 else if (c > 255L) 255 else c.toInt()
    }

    private class Axis(val lo: IntArray, val hi: IntArray, val f: DoubleArray)

    private fun axis(n: Int, half: Int): Axis {
        val lo = IntArray(n)
        val hi = IntArray(n)
        val f = DoubleArray(n)
        val last = half - 1
        for (i in 0 until n) {
            var s = i * 0.5 - 0.25
            if (s < 0.0) s = 0.0
            if (s > last) s = last.toDouble()
            val a = floor(s).toInt()
            lo[i] = a
            hi[i] = if (a < last) a + 1 else a
            f[i] = s - a
        }
        return Axis(lo, hi, f)
    }

    fun denoise(src: RgbaImage, r: Int): RgbaImage {
        val w = src.width
        val h = src.height
        val hw = (w + 1) shr 1
        val hh = (h + 1) shr 1
        val px = src.pixels
        val yH = FloatArray(hw * hh)
        val cbH = FloatArray(hw * hh)
        val crH = FloatArray(hw * hh)
        for (cy in 0 until hh) {
            val y0 = cy * 2
            val y1 = if (y0 + 2 < h) y0 + 2 else h
            for (cx in 0 until hw) {
                val x0 = cx * 2
                val x1 = if (x0 + 2 < w) x0 + 2 else w
                var sy = 0.0
                var sb = 0.0
                var sr = 0.0
                var n = 0
                for (y in y0 until y1) {
                    for (x in x0 until x1) {
                        val v = px[y * w + x]
                        val rr = (v ushr 16) and 0xFF
                        val gg = (v ushr 8) and 0xFF
                        val bb = v and 0xFF
                        sy += 0.299 * rr + 0.587 * gg + 0.114 * bb
                        sb += -0.168736 * rr - 0.331264 * gg + 0.5 * bb
                        sr += 0.5 * rr - 0.418688 * gg - 0.081312 * bb
                        n++
                    }
                }
                val k = cy * hw + cx
                val d = (n * 255).toDouble()
                yH[k] = (sy / d).toFloat()
                cbH[k] = (sb / d + 0.5).toFloat()
                crH[k] = (sr / d + 0.5).toFloat()
            }
        }
        val guide = GrayF(hw, hh, yH)
        val eps = (NoiseSpec.CHROMA_EPS * NoiseSpec.CHROMA_EPS).toFloat()
        val cbF = Matte.guidedFilter(guide, GrayF(hw, hh, cbH), r, eps).data
        val crF = Matte.guidedFilter(guide, GrayF(hw, hh, crH), r, eps).data
        val xs = axis(w, hw)
        val ys = axis(h, hh)
        val out = IntArray(w * h)
        for (y in 0 until h) {
            val ra = ys.lo[y] * hw
            val rb = ys.hi[y] * hw
            val fy = ys.f[y]
            for (x in 0 until w) {
                val xa = xs.lo[x]
                val xb = xs.hi[x]
                val fx = xs.f[x]
                val cb = ((1 - fy) * ((1 - fx) * cbF[ra + xa] + fx * cbF[ra + xb]) +
                    fy * ((1 - fx) * cbF[rb + xa] + fx * cbF[rb + xb]) -
                    0.5) * 255
                val cr = ((1 - fy) * ((1 - fx) * crF[ra + xa] + fx * crF[ra + xb]) +
                    fy * ((1 - fx) * crF[rb + xa] + fx * crF[rb + xb]) -
                    0.5) * 255
                val i = y * w + x
                val v = px[i]
                val lum = 0.299 * ((v ushr 16) and 0xFF) + 0.587 * ((v ushr 8) and 0xFF) + 0.114 * (v and 0xFF)
                val rr = channel(lum + 1.402 * cr)
                val gg = channel(lum - 0.344136 * cb - 0.714136 * cr)
                val bb = channel(lum + 1.772 * cb)
                out[i] = (v and -0x1000000) or (rr shl 16) or (gg shl 8) or bb
            }
        }
        return RgbaImage(w, h, out)
    }

    fun denoiseBands(src: RgbaImage, r: Int, rows: Int, checkpoint: () -> Unit): RgbaImage {
        val w = src.width
        val h = src.height
        val margin = halo(r)
        val out = IntArray(w * h)
        var y0 = 0
        while (y0 < h) {
            checkpoint()
            val y1 = if (y0 + rows < h) y0 + rows else h
            val top = if (y0 - margin > 0) y0 - margin else 0
            val bottom = if (y1 + margin < h) y1 + margin else h
            val band = denoise(RgbaImage(w, bottom - top, src.pixels.copyOfRange(top * w, bottom * w)), r)
            System.arraycopy(band.pixels, (y0 - top) * w, out, y0 * w, (y1 - y0) * w)
            y0 += rows
        }
        return RgbaImage(w, h, out)
    }

    fun describe(sigmaCb: Double, sigmaCr: Double): String {
        val s = if (sigmaCb > sigmaCr) sigmaCb else sigmaCr
        return "Colour speckle (about ${Math.round(s)} on 0 to 255) was smoothed out of the colour channels; " +
            "brightness was left alone."
    }
}
