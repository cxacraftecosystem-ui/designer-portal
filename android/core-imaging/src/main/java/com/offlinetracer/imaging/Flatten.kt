package com.offlinetracer.imaging

import kotlin.math.floor

object Flatten {

    class Lighting(
        @JvmField val width: Int,
        @JvmField val height: Int,
        @JvmField val lightOnDark: Boolean,
        @JvmField val radius: Int,
        @JvmField val unevenness: Double,
        @JvmField val fit: Double,
        @JvmField val background: GrayF,
        @JvmField val surface: DoubleArray?,
    )

    private class Surface(val coef: DoubleArray?, val unevenness: Double, val fit: Double)

    private const val SURFACE_TERMS = 6
    private const val SINGULAR = 1e-12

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

    private fun terms(u: Double, v: Double, out: DoubleArray) {
        out[0] = 1.0
        out[1] = u
        out[2] = v
        out[3] = u * u
        out[4] = u * v
        out[5] = v * v
    }

    fun surfaceAt(c: DoubleArray, u: Double, v: Double): Double =
        c[0] + c[1] * u + c[2] * v + c[3] * (u * u) + c[4] * (u * v) + c[5] * (v * v)

    private fun solve(q: FloatArray, qw: Int, qh: Int, keep: ByteArray, out: DoubleArray): Boolean {
        val n = SURFACE_TERMS
        val a = DoubleArray(n * n)
        val b = DoubleArray(n)
        val phi = DoubleArray(n)
        for (cy in 0 until qh) {
            val v = (cy + 0.5) / qh - 0.5
            for (cx in 0 until qw) {
                val i = cy * qw + cx
                if (keep[i].toInt() == 0) continue
                terms((cx + 0.5) / qw - 0.5, v, phi)
                val value = q[i].toDouble()
                for (r in 0 until n) {
                    b[r] += phi[r] * value
                    for (c in 0 until n) a[r * n + c] += phi[r] * phi[c]
                }
            }
        }
        for (k in 0 until n) {
            var p = k
            for (r in k + 1 until n) if (Math.abs(a[r * n + k]) > Math.abs(a[p * n + k])) p = r
            if (Math.abs(a[p * n + k]) < SINGULAR) return false
            if (p != k) {
                for (c in 0 until n) {
                    val t = a[k * n + c]
                    a[k * n + c] = a[p * n + c]
                    a[p * n + c] = t
                }
                val t = b[k]
                b[k] = b[p]
                b[p] = t
            }
            for (r in k + 1 until n) {
                val f = a[r * n + k] / a[k * n + k]
                for (c in k until n) a[r * n + c] -= f * a[k * n + c]
                b[r] -= f * b[k]
            }
        }
        for (k in n - 1 downTo 0) {
            var v = b[k]
            for (c in k + 1 until n) v -= a[k * n + c] * out[c]
            out[k] = v / a[k * n + k]
        }
        return true
    }

    private fun surfaceOf(background: GrayF, dark: Boolean): Surface {
        val qw = background.width
        val qh = background.height
        val q = background.data
        val cells = qw * qh
        if (cells < NoiseSpec.FLATTEN_SURFACE_MIN_CELLS) return Surface(null, 0.0, 0.0)
        val keep = ByteArray(cells) { 1 }
        val coef = DoubleArray(SURFACE_TERMS)
        for (it in 0..NoiseSpec.FLATTEN_SURFACE_ITERATIONS) {
            if (!solve(q, qw, qh, keep, coef)) return Surface(null, 0.0, 0.0)
            if (it == NoiseSpec.FLATTEN_SURFACE_ITERATIONS) break
            val tolerance = if (it == 0) 0.0 else NoiseSpec.FLATTEN_SURFACE_TOLERANCE
            var kept = 0
            for (cy in 0 until qh) {
                val v = (cy + 0.5) / qh - 0.5
                for (cx in 0 until qw) {
                    val i = cy * qw + cx
                    val r = q[i] - surfaceAt(coef, (cx + 0.5) / qw - 0.5, v)
                    val above = if (dark) -r else r
                    keep[i] = if (above >= -tolerance) 1 else 0
                    kept += keep[i]
                }
            }
            if (kept < NoiseSpec.FLATTEN_SURFACE_MIN_CELLS) return Surface(null, 0.0, 0.0)
        }
        val hist = DoubleArray(NoiseSpec.FLATTEN_BINS)
        var kept = 0
        var mean = 0.0
        for (i in 0 until cells) {
            if (keep[i].toInt() == 0) continue
            kept++
            mean += q[i]
        }
        mean /= kept
        var residual = 0.0
        var spread = 0.0
        for (cy in 0 until qh) {
            val v = (cy + 0.5) / qh - 0.5
            for (cx in 0 until qw) {
                val i = cy * qw + cx
                if (keep[i].toInt() == 0) continue
                val s = surfaceAt(coef, (cx + 0.5) / qw - 0.5, v)
                hist[binOf(s, NoiseSpec.FLATTEN_BINS)] += 1.0
                val r = q[i] - s
                val d = q[i] - mean
                residual += r * r
                spread += d * d
            }
        }
        val low = percentile(hist, kept.toDouble(), NoiseSpec.FLATTEN_POLARITY_LOW)
        val high = percentile(hist, kept.toDouble(), NoiseSpec.FLATTEN_POLARITY_HIGH)
        return Surface(
            coef,
            (high - low) / (if (high > 1.0) high else 1.0),
            if (spread > SINGULAR) 1 - residual / spread else 1.0,
        )
    }

    class BackgroundRows(private val l: Lighting) {
        private val xs = axis(l.width, l.background.width)
        private val ys = axis(l.height, l.background.height)
        private val mix = DoubleArray(l.background.width)
        private val us = DoubleArray(l.width)
        val row = DoubleArray(l.width)

        init {
            val span = (NoiseSpec.FLATTEN_DOWNSCALE * l.background.width).toDouble()
            for (x in 0 until l.width) us[x] = (x + 0.5) / span - 0.5
        }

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
            val coef = l.surface
            if (coef != null) {
                val v = (y + 0.5) / (NoiseSpec.FLATTEN_DOWNSCALE * b.height).toDouble() - 0.5
                val dark = l.lightOnDark
                for (x in 0 until l.width) {
                    val s = surfaceAt(coef, us[x], v)
                    val r = row[x]
                    row[x] = if (dark) (if (s < r) s else r) else if (s > r) s else r
                }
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
        val surface = surfaceOf(background, dark)
        return Lighting(width, height, dark, radius, surface.unevenness, surface.fit, background, surface.coef)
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

    fun uneven(l: Lighting): Boolean =
        l.unevenness > NoiseSpec.FLATTEN_UNEVEN_ABOVE && l.fit >= NoiseSpec.FLATTEN_SURFACE_FIT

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
        val rows = BackgroundRows(l)
        for (y in 0 until src.height) {
            val row = rows.fill(y)
            val base = y * w
            for (x in 0 until w) {
                out[base + x] = (level(d[base + x].toDouble() * 255, row[x], l.lightOnDark) / 255).toFloat()
            }
        }
        return GrayF(w, src.height, out)
    }

    fun evenRgba(src: RgbaImage, l: Lighting, inPlace: Boolean): RgbaImage {
        val coef = l.surface ?: return src
        val qw = l.background.width
        val qh = l.background.height
        val floor = NoiseSpec.FLATTEN_FLOOR
        var sum = 0.0
        for (cy in 0 until qh) {
            val v = (cy + 0.5) / qh - 0.5
            for (cx in 0 until qw) {
                val s = surfaceAt(coef, (cx + 0.5) / qw - 0.5, v)
                sum += if (s > floor) s else floor
            }
        }
        val mean = sum / (qw * qh)
        val low = NoiseSpec.CLEAN_LIGHTING_GAIN_MIN
        val high = NoiseSpec.CLEAN_LIGHTING_GAIN_MAX
        val w = src.width
        val px = src.pixels
        val out = if (inPlace) px else IntArray(px.size)
        val us = DoubleArray(w)
        val span = (NoiseSpec.FLATTEN_DOWNSCALE * qw).toDouble()
        for (x in 0 until w) us[x] = (x + 0.5) / span - 0.5
        val tall = (NoiseSpec.FLATTEN_DOWNSCALE * qh).toDouble()
        for (y in 0 until src.height) {
            val v = (y + 0.5) / tall - 0.5
            val base = y * w
            for (x in 0 until w) {
                val s = surfaceAt(coef, us[x], v)
                val raw = mean / (if (s > floor) s else floor)
                val gain = if (raw < low) low else if (raw > high) high else raw
                val p = px[base + x]
                val r = (p ushr 16) and 0xFF
                val g = (p ushr 8) and 0xFF
                val b = p and 0xFF
                val top = if (r > g) (if (r > b) r else b) else if (g > b) g else b
                val k = if (top * gain > 255) 255.0 / top else gain
                val ro = Math.round(r * k).toInt()
                val go = Math.round(g * k).toInt()
                val bo = Math.round(b * k).toInt()
                out[base + x] = (p and -0x1000000) or (ro shl 16) or (go shl 8) or bo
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
