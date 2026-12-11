package com.offlinetracer.imaging

import kotlin.math.floor

object Flatten {

    class Lighting(
        @JvmField val width: Int,
        @JvmField val height: Int,
        @JvmField val lightOnDark: Boolean,
        @JvmField val radius: Int,
        @JvmField val unevenness: Double,
        @JvmField val background: GrayF,
    )

    private fun binOf(v: Double, bins: Int): Int {
        val b = floor(v * (bins / 256.0)).toInt()
        return if (b < 0) 0 else if (b >= bins) bins - 1 else b
    }

    private fun percentile(hist: DoubleArray, total: Double, p: Double): Double {
        val bins = hist.size
        val target = p * total
        var cum = 0.0
        for (i in 0 until bins) {
            cum += hist[i]
            if (cum >= target) return (i + 0.5) * (256.0 / bins)
        }
        return (bins - 0.5) * (256.0 / bins)
    }

    private fun lightOnDark(hist: DoubleArray, total: Double): Boolean {
        val low = percentile(hist, total, NoiseSpec.FLATTEN_POLARITY_LOW)
        val middle = percentile(hist, total, NoiseSpec.FLATTEN_POLARITY_MEDIAN)
        val high = percentile(hist, total, NoiseSpec.FLATTEN_POLARITY_HIGH)
        return middle - low < high - middle
    }

    fun radiusFor(width: Int, height: Int): Int {
        val short = if (width < height) width else height
        val r = Math.round(short.toDouble() / NoiseSpec.FLATTEN_DOWNSCALE / NoiseSpec.FLATTEN_RADIUS_DIVISOR).toInt()
        return if (r > NoiseSpec.FLATTEN_RADIUS_MIN) r else NoiseSpec.FLATTEN_RADIUS_MIN
    }

    private fun extremeLine(
        line: FloatArray, n: Int, r: Int, max: Boolean, g: FloatArray, s: FloatArray, out: FloatArray,
    ) {
        val k = 2 * r + 1
        val padded = ((n + 2 * r + k - 1) / k) * k
        val fill = if (max) Float.NEGATIVE_INFINITY else Float.POSITIVE_INFINITY
        for (i in 0 until padded) {
            val j = i - r
            val v = if (j >= 0 && j < n) line[j] else fill
            if (i % k == 0) {
                g[i] = v
            } else {
                val prev = g[i - 1]
                g[i] = if (max) (if (v > prev) v else prev) else (if (v < prev) v else prev)
            }
        }
        for (i in padded - 1 downTo 0) {
            val j = i - r
            val v = if (j >= 0 && j < n) line[j] else fill
            if ((i + 1) % k == 0) {
                s[i] = v
            } else {
                val next = s[i + 1]
                s[i] = if (max) (if (v > next) v else next) else (if (v < next) v else next)
            }
        }
        for (j in 0 until n) {
            val a = s[j]
            val b = g[j + 2 * r]
            out[j] = if (max) (if (a > b) a else b) else (if (a < b) a else b)
        }
    }

    private fun extreme(src: FloatArray, w: Int, h: Int, r: Int, max: Boolean): FloatArray {
        val longest = if (w > h) w else h
        val k = 2 * r + 1
        val size = ((longest + 2 * r + k - 1) / k) * k
        val g = FloatArray(size)
        val s = FloatArray(size)
        val line = FloatArray(longest)
        val res = FloatArray(longest)
        val rows = FloatArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) line[x] = src[y * w + x]
            extremeLine(line, w, r, max, g, s, res)
            for (x in 0 until w) rows[y * w + x] = res[x]
        }
        val out = FloatArray(w * h)
        for (x in 0 until w) {
            for (y in 0 until h) line[y] = rows[y * w + x]
            extremeLine(line, h, r, max, g, s, res)
            for (y in 0 until h) out[y * w + x] = res[y]
        }
        return out
    }

    private fun backgroundOf(quarter: FloatArray, qw: Int, qh: Int, r: Int, darkBackground: Boolean): GrayF {
        val first = extreme(quarter, qw, qh, r, !darkBackground)
        val second = extreme(first, qw, qh, r, darkBackground)
        return Convolve.gaussianBlur(GrayF(qw, qh, second), (r * NoiseSpec.FLATTEN_SIGMA_PER_RADIUS).toFloat())
    }

    private class Axis(val lo: IntArray, val hi: IntArray, val f: DoubleArray)

    private fun axis(n: Int, q: Int): Axis {
        val f = NoiseSpec.FLATTEN_DOWNSCALE.toDouble()
        val lo = IntArray(n)
        val hi = IntArray(n)
        val t = DoubleArray(n)
        val last = q - 1
        for (i in 0 until n) {
            var s = (i + 0.5) / f - 0.5
            if (s < 0.0) s = 0.0
            if (s > last) s = last.toDouble()
            val a = floor(s).toInt()
            lo[i] = a
            hi[i] = if (a < last) a + 1 else a
            t[i] = s - a
        }
        return Axis(lo, hi, t)
    }

    private class Rows(private val l: Lighting) {
        private val xs = axis(l.width, l.background.width)
        private val ys = axis(l.height, l.background.height)
        private val mix = DoubleArray(l.background.width)
        val row = DoubleArray(l.width)

        fun fill(y: Int): DoubleArray {
            val b = l.background
            val q = b.data
            val qw = b.width
            val a = ys.lo[y] * qw
            val c = ys.hi[y] * qw
            val fy = ys.f[y]
            for (x in 0 until qw) mix[x] = (1 - fy) * q[a + x] + fy * q[c + x]
            for (x in 0 until l.width) {
                val fx = xs.f[x]
                row[x] = (1 - fx) * mix[xs.lo[x]] + fx * mix[xs.hi[x]]
            }
            return row
        }
    }

    private fun measure(width: Int, height: Int, quarter: FloatArray, hist: DoubleArray): Lighting {
        val f = NoiseSpec.FLATTEN_DOWNSCALE
        val qw = (width + f - 1) / f
        val qh = (height + f - 1) / f
        val total = width.toDouble() * height.toDouble()
        val dark = lightOnDark(hist, total)
        val radius = radiusFor(width, height)
        val background = backgroundOf(quarter, qw, qh, radius, dark)
        val partial = Lighting(width, height, dark, radius, 0.0, background)
        val rows = Rows(partial)
        val bh = DoubleArray(NoiseSpec.FLATTEN_BINS)
        for (y in 0 until height) {
            val row = rows.fill(y)
            for (x in 0 until width) bh[binOf(row[x], NoiseSpec.FLATTEN_BINS)] += 1.0
        }
        val low = percentile(bh, total, NoiseSpec.FLATTEN_POLARITY_LOW)
        val high = percentile(bh, total, NoiseSpec.FLATTEN_POLARITY_HIGH)
        return Lighting(width, height, dark, radius, (high - low) / (if (high > 1.0) high else 1.0), background)
    }

    fun measureGray(src: GrayF): Lighting {
        val w = src.width
        val h = src.height
        val f = NoiseSpec.FLATTEN_DOWNSCALE
        val qw = (w + f - 1) / f
        val qh = (h + f - 1) / f
        val d = src.data
        val hist = DoubleArray(NoiseSpec.FLATTEN_BINS)
        for (i in d.indices) hist[binOf(d[i].toDouble() * 255, NoiseSpec.FLATTEN_BINS)] += 1.0
        val quarter = FloatArray(qw * qh)
        for (cy in 0 until qh) {
            val y0 = cy * f
            val y1 = if (y0 + f < h) y0 + f else h
            for (cx in 0 until qw) {
                val x0 = cx * f
                val x1 = if (x0 + f < w) x0 + f else w
                var s = 0.0
                for (y in y0 until y1) for (x in x0 until x1) s += d[y * w + x]
                quarter[cy * qw + cx] = ((s * 255) / ((y1 - y0) * (x1 - x0))).toFloat()
            }
        }
        return measure(w, h, quarter, hist)
    }

    private fun luma(v: Int): Double =
        0.299 * ((v ushr 16) and 0xFF) + 0.587 * ((v ushr 8) and 0xFF) + 0.114 * (v and 0xFF)

    fun measureRgba(src: RgbaImage): Lighting {
        val w = src.width
        val h = src.height
        val f = NoiseSpec.FLATTEN_DOWNSCALE
        val qw = (w + f - 1) / f
        val qh = (h + f - 1) / f
        val px = src.pixels
        val hist = DoubleArray(NoiseSpec.FLATTEN_BINS)
        for (i in px.indices) hist[binOf(luma(px[i]), NoiseSpec.FLATTEN_BINS)] += 1.0
        val quarter = FloatArray(qw * qh)
        for (cy in 0 until qh) {
            val y0 = cy * f
            val y1 = if (y0 + f < h) y0 + f else h
            for (cx in 0 until qw) {
                val x0 = cx * f
                val x1 = if (x0 + f < w) x0 + f else w
                var s = 0.0
                for (y in y0 until y1) for (x in x0 until x1) s += luma(px[y * w + x])
                quarter[cy * qw + cx] = (s / ((y1 - y0) * (x1 - x0))).toFloat()
            }
        }
        return measure(w, h, quarter, hist)
    }

    fun uneven(l: Lighting): Boolean = l.unevenness > NoiseSpec.FLATTEN_UNEVEN_ABOVE

    private fun level(v: Double, b: Double, dark: Boolean): Double {
        val floor = NoiseSpec.FLATTEN_FLOOR
        val o = if (dark) {
            255 - ((255 - v) / (if (255 - b > floor) 255 - b else floor)) * NoiseSpec.FLATTEN_TARGET
        } else {
            (v / (if (b > floor) b else floor)) * NoiseSpec.FLATTEN_TARGET
        }
        return if (o < 0.0) 0.0 else if (o > 255.0) 255.0 else o
    }

    fun applyGray(src: GrayF, l: Lighting): GrayF {
        val w = src.width
        val d = src.data
        val out = FloatArray(d.size)
        val rows = Rows(l)
        for (y in 0 until src.height) {
            val row = rows.fill(y)
            val base = y * w
            for (x in 0 until w) {
                out[base + x] = (level(d[base + x].toDouble() * 255, row[x], l.lightOnDark) / 255).toFloat()
            }
        }
        return GrayF(w, src.height, out)
    }

    fun applyRgba(src: RgbaImage, l: Lighting, inPlace: Boolean): RgbaImage {
        val w = src.width
        val px = src.pixels
        val out = if (inPlace) px else IntArray(px.size)
        val rows = Rows(l)
        val dark = l.lightOnDark
        for (y in 0 until src.height) {
            val row = rows.fill(y)
            val base = y * w
            for (x in 0 until w) {
                val v = px[base + x]
                val b = row[x]
                val r = Math.round(level(((v ushr 16) and 0xFF).toDouble(), b, dark)).toInt()
                val g = Math.round(level(((v ushr 8) and 0xFF).toDouble(), b, dark)).toInt()
                val bl = Math.round(level((v and 0xFF).toDouble(), b, dark)).toInt()
                out[base + x] = (v and -0x1000000) or (r shl 16) or (g shl 8) or bl
            }
        }
        return if (inPlace) src else RgbaImage(w, src.height, out)
    }

    fun describe(l: Lighting, forced: Boolean): String {
        val percent = Math.round(l.unevenness * 100)
        val ground = if (l.lightOnDark) "dark" else "light"
        return if (forced) {
            "The lighting was evened out across the $ground background, as the setting asks (it varied by $percent%)."
        } else {
            "The lighting across the $ground background varied by $percent%, so it was evened out before tracing."
        }
    }
}
