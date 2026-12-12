package com.offlinetracer.imaging

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

object Geometry {

    fun rotate90(src: RgbaImage, quarterTurns: Int): RgbaImage {
        val q = ((quarterTurns % 4) + 4) % 4
        if (q == 0) return src.copy()
        val w = src.width
        val h = src.height
        val sp = src.pixels
        return when (q) {
            1 -> {
                val out = RgbaImage(h, w)
                val op = out.pixels
                for (y in 0 until w) {
                    val dstRow = y * h
                    for (x in 0 until h) op[dstRow + x] = sp[(h - 1 - x) * w + y]
                }
                out
            }
            2 -> {
                val out = RgbaImage(w, h)
                val op = out.pixels
                for (y in 0 until h) {
                    val dstRow = y * w
                    val srcRow = (h - 1 - y) * w
                    for (x in 0 until w) op[dstRow + x] = sp[srcRow + (w - 1 - x)]
                }
                out
            }
            else -> {
                val out = RgbaImage(h, w)
                val op = out.pixels
                for (y in 0 until w) {
                    val dstRow = y * h
                    for (x in 0 until h) op[dstRow + x] = sp[x * w + (w - 1 - y)]
                }
                out
            }
        }
    }

    fun flip(src: RgbaImage, horizontal: Boolean, vertical: Boolean): RgbaImage {
        val w = src.width
        val h = src.height
        val out = RgbaImage(w, h)
        val sp = src.pixels
        val op = out.pixels
        for (y in 0 until h) {
            val sy = if (vertical) h - 1 - y else y
            val srcRow = sy * w
            val dstRow = y * w
            if (horizontal) {
                for (x in 0 until w) op[dstRow + x] = sp[srcRow + (w - 1 - x)]
            } else {
                System.arraycopy(sp, srcRow, op, dstRow, w)
            }
        }
        return out
    }

    fun solveHomography(srcQuad: FloatArray, dstQuad: FloatArray): DoubleArray {
        val identity = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)
        if (srcQuad.size < 8 || dstQuad.size < 8) return identity

        val m = Array(8) { DoubleArray(9) }
        for (i in 0 until 4) {
            val x = srcQuad[i * 2].toDouble()
            val y = srcQuad[i * 2 + 1].toDouble()
            val u = dstQuad[i * 2].toDouble()
            val v = dstQuad[i * 2 + 1].toDouble()
            val r0 = m[i * 2]
            r0[0] = x; r0[1] = y; r0[2] = 1.0
            r0[3] = 0.0; r0[4] = 0.0; r0[5] = 0.0
            r0[6] = -u * x; r0[7] = -u * y; r0[8] = u
            val r1 = m[i * 2 + 1]
            r1[0] = 0.0; r1[1] = 0.0; r1[2] = 0.0
            r1[3] = x; r1[4] = y; r1[5] = 1.0
            r1[6] = -v * x; r1[7] = -v * y; r1[8] = v
        }

        for (col in 0 until 8) {
            var pivot = col
            var best = abs(m[col][col])
            for (r in col + 1 until 8) {
                val v = abs(m[r][col])
                if (v > best) {
                    best = v
                    pivot = r
                }
            }
            if (best < 1e-12) return identity
            if (pivot != col) {
                val tmp = m[pivot]
                m[pivot] = m[col]
                m[col] = tmp
            }
            val prow = m[col]
            val inv = 1.0 / prow[col]
            for (c in col until 9) prow[c] *= inv
            for (r in 0 until 8) {
                if (r == col) continue
                val row = m[r]
                val f = row[col]
                if (f == 0.0) continue
                for (c in col until 9) row[c] -= f * prow[c]
            }
        }

        val out = DoubleArray(9)
        for (i in 0 until 8) out[i] = m[i][8]
        out[8] = 1.0
        return out
    }

    fun warpPerspective(src: RgbaImage, h: DoubleArray, outW: Int, outH: Int): RgbaImage {
        val w = if (outW < 1) 1 else outW
        val hh = if (outH < 1) 1 else outH
        val out = RgbaImage(w, hh)
        if (h.size < 9) return out
        val inv = invert3x3(h) ?: return out

        val i0 = inv[0]; val i1 = inv[1]; val i2 = inv[2]
        val i3 = inv[3]; val i4 = inv[4]; val i5 = inv[5]
        val i6 = inv[6]; val i7 = inv[7]; val i8 = inv[8]
        val op = out.pixels
        Parallel.rows(hh) { from, to ->
            for (y in from until to) {
                val dy = y.toDouble()
                val row = y * w
                var nx = i1 * dy + i2
                var ny = i4 * dy + i5
                var nw = i7 * dy + i8
                for (x in 0 until w) {
                    if (abs(nw) > 1e-12) {
                        val invW = 1.0 / nw
                        op[row + x] = sampleArgb(src, (nx * invW).toFloat(), (ny * invW).toFloat())
                    }
                    nx += i0
                    ny += i3
                    nw += i6
                }
            }
        }
        return out
    }

    fun detectDocumentQuad(src: GrayF): FloatArray? {
        val longEdge = maxOf(src.width, src.height)
        val scale = if (longEdge > QUAD_PROXY) QUAD_PROXY.toDouble() / longEdge else 1.0
        val pw = maxOf(8, Math.round(src.width * scale).toInt())
        val ph = maxOf(8, Math.round(src.height * scale).toInt())
        val proxy = Resample.resize(src, pw, ph)
        val mag = Convolve.gradients(Convolve.gaussianBlur(proxy, 1.2f)).magnitude()
        val t = Threshold.medianDouble(mag) * 3.0 + 1e-4
        val d = mag.data
        var count = 0
        for (v in d) if (v > t) count++
        if (count < 4) return null
        val points = LongArray(count)
        var k = 0
        for (y in 0 until ph) {
            for (x in 0 until pw) {
                if (d[y * pw + x] > t) points[k++] = (x.toLong() shl 32) or y.toLong()
            }
        }
        points.sort()
        val hull = convexHull(points)
        if (hull.size < 8) return null
        val quad = reduceToQuad(hull) ?: return null
        if (abs(shoelace(quad)) < QUAD_MIN_AREA_FRACTION * pw * ph) return null
        val corners = refineQuad(quad, mag, t)
        val sx = src.width.toDouble() / pw
        val sy = src.height.toDouble() / ph
        val full = FloatArray(8)
        for (i in 0 until 4) {
            full[i * 2] = ((corners[i * 2] + 0.5) * sx - 0.5).toFloat()
            full[i * 2 + 1] = ((corners[i * 2 + 1] + 0.5) * sy - 0.5).toFloat()
        }
        return orderQuad(full)
    }

    fun orderQuad(quad: FloatArray): FloatArray {
        if (quad.size != 8) return quad.copyOf()
        var cx = 0f
        var cy = 0f
        for (i in 0 until 4) {
            cx += quad[i * 2]
            cy += quad[i * 2 + 1]
        }
        cx *= 0.25f
        cy *= 0.25f

        val angle = FloatArray(4)
        for (i in 0 until 4) angle[i] = StrictMath.atan2(quad[i * 2 + 1].toDouble() - cy, quad[i * 2].toDouble() - cx).toFloat()
        val order = intArrayOf(0, 1, 2, 3)
        for (i in 1 until 4) {
            val key = order[i]
            val a = angle[key]
            var j = i - 1
            while (j >= 0 && angle[order[j]] > a) {
                order[j + 1] = order[j]
                j--
            }
            order[j + 1] = key
        }

        var startPos = 0
        var best = Float.MAX_VALUE
        for (i in 0 until 4) {
            val p = order[i]
            val s = quad[p * 2] + quad[p * 2 + 1]
            if (s < best) {
                best = s
                startPos = i
            }
        }
        val out = FloatArray(8)
        for (i in 0 until 4) {
            val p = order[(startPos + i) % 4]
            out[i * 2] = quad[p * 2]
            out[i * 2 + 1] = quad[p * 2 + 1]
        }
        return out
    }

    fun rotate(src: RgbaImage, degrees: Float, expand: Boolean = true): RgbaImage {
        val w = src.width
        val h = src.height
        val turns = degrees / 90f
        val nearest = turns.roundToInt()
        if (abs(turns - nearest) < 1e-4f) {
            val q = ((nearest % 4) + 4) % 4
            if (expand || q % 2 == 0 || w == h) return rotate90(src, q)
        }

        val rad = degrees.toDouble() * Math.PI / 180.0
        val cosA = StrictMath.cos(rad)
        val sinA = StrictMath.sin(rad)
        val outW: Int
        val outH: Int
        if (expand) {
            outW = maxOf(1, ceil(abs(w * cosA) + abs(h * sinA) - 1e-6).toInt())
            outH = maxOf(1, ceil(abs(w * sinA) + abs(h * cosA) - 1e-6).toInt())
        } else {
            outW = w
            outH = h
        }
        val out = RgbaImage(outW, outH)
        val op = out.pixels
        val srcCx = (w - 1) * 0.5
        val srcCy = (h - 1) * 0.5
        val dstCx = (outW - 1) * 0.5
        val dstCy = (outH - 1) * 0.5

        Parallel.rows(outH) { from, to ->
            for (y in from until to) {
                val dy = y - dstCy
                val row = y * outW
                for (x in 0 until outW) {
                    val dx = x - dstCx
                    val sx = cosA * dx + sinA * dy + srcCx
                    val sy = -sinA * dx + cosA * dy + srcCy
                    op[row + x] = sampleArgb(src, sx.toFloat(), sy.toFloat())
                }
            }
        }
        return out
    }

    private fun invert3x3(m: DoubleArray): DoubleArray? {
        val a = m[4] * m[8] - m[5] * m[7]
        val b = m[5] * m[6] - m[3] * m[8]
        val c = m[3] * m[7] - m[4] * m[6]
        val det = m[0] * a + m[1] * b + m[2] * c
        if (abs(det) < 1e-14) return null
        val inv = 1.0 / det
        return doubleArrayOf(
            a * inv,
            (m[2] * m[7] - m[1] * m[8]) * inv,
            (m[1] * m[5] - m[2] * m[4]) * inv,
            b * inv,
            (m[0] * m[8] - m[2] * m[6]) * inv,
            (m[2] * m[3] - m[0] * m[5]) * inv,
            c * inv,
            (m[1] * m[6] - m[0] * m[7]) * inv,
            (m[0] * m[4] - m[1] * m[3]) * inv,
        )
    }

    private fun sampleArgb(src: RgbaImage, fx: Float, fy: Float): Int {
        val w = src.width
        val h = src.height
        if (fx < -0.5f || fy < -0.5f || fx > w - 0.5f || fy > h - 0.5f) return 0
        val x0 = floor(fx).toInt()
        val y0 = floor(fy).toInt()
        val tx = fx - x0
        val ty = fy - y0
        val cx0 = Px.clamp(x0, 0, w - 1)
        val cx1 = Px.clamp(x0 + 1, 0, w - 1)
        val cy0 = Px.clamp(y0, 0, h - 1)
        val cy1 = Px.clamp(y0 + 1, 0, h - 1)
        val p = src.pixels
        val p00 = p[cy0 * w + cx0]
        val p10 = p[cy0 * w + cx1]
        val p01 = p[cy1 * w + cx0]
        val p11 = p[cy1 * w + cx1]

        val w00 = (1f - tx) * (1f - ty)
        val w10 = tx * (1f - ty)
        val w01 = (1f - tx) * ty
        val w11 = tx * ty
        val a00 = ((p00 ushr 24) and 0xFF) * w00
        val a10 = ((p10 ushr 24) and 0xFF) * w10
        val a01 = ((p01 ushr 24) and 0xFF) * w01
        val a11 = ((p11 ushr 24) and 0xFF) * w11
        val aSum = a00 + a10 + a01 + a11
        if (aSum <= 0f) return 0
        val invA = 1f / aSum
        val r = (((p00 ushr 16) and 0xFF) * a00 + ((p10 ushr 16) and 0xFF) * a10 +
            ((p01 ushr 16) and 0xFF) * a01 + ((p11 ushr 16) and 0xFF) * a11) * invA
        val g = (((p00 ushr 8) and 0xFF) * a00 + ((p10 ushr 8) and 0xFF) * a10 +
            ((p01 ushr 8) and 0xFF) * a01 + ((p11 ushr 8) and 0xFF) * a11) * invA
        val b = ((p00 and 0xFF) * a00 + (p10 and 0xFF) * a10 +
            (p01 and 0xFF) * a01 + (p11 and 0xFF) * a11) * invA
        return RgbaImage.argb(
            Px.clamp(aSum.roundToInt(), 0, 255),
            Px.clamp(r.roundToInt(), 0, 255),
            Px.clamp(g.roundToInt(), 0, 255),
            Px.clamp(b.roundToInt(), 0, 255),
        )
    }

    private fun convexHull(points: LongArray): DoubleArray {
        val n = points.size
        val lower = IntArray(n)
        var nl = 0
        for (i in 0 until n) {
            while (nl >= 2 && cross(points[lower[nl - 2]], points[lower[nl - 1]], points[i]) <= 0L) nl--
            lower[nl++] = i
        }
        val upper = IntArray(n)
        var nu = 0
        for (i in n - 1 downTo 0) {
            while (nu >= 2 && cross(points[upper[nu - 2]], points[upper[nu - 1]], points[i]) <= 0L) nu--
            upper[nu++] = i
        }
        val total = nl - 1 + nu - 1
        if (total < 3) return DoubleArray(0)
        val hull = DoubleArray(total * 2)
        var w = 0
        for (j in 0 until nl - 1) {
            hull[w++] = (points[lower[j]] ushr 32).toDouble()
            hull[w++] = (points[lower[j]] and 0xFFFFFFFFL).toDouble()
        }
        for (j in 0 until nu - 1) {
            hull[w++] = (points[upper[j]] ushr 32).toDouble()
            hull[w++] = (points[upper[j]] and 0xFFFFFFFFL).toDouble()
        }
        return hull
    }

    private fun cross(o: Long, a: Long, b: Long): Long {
        val ox = o ushr 32
        val oy = o and 0xFFFFFFFFL
        return ((a ushr 32) - ox) * ((b and 0xFFFFFFFFL) - oy) - ((a and 0xFFFFFFFFL) - oy) * ((b ushr 32) - ox)
    }

    private fun shoelace(p: DoubleArray): Double {
        var s = 0.0
        val n = p.size / 2
        for (i in 0 until n) {
            val j = (i + 1) % n
            s += p[i * 2] * p[j * 2 + 1] - p[j * 2] * p[i * 2 + 1]
        }
        return s * 0.5
    }

    private fun reduceToQuad(hull: DoubleArray): DoubleArray? {
        var pts = hull
        var n = pts.size / 2
        var guard = 0
        while (n > 4 && guard++ < 4096) {
            var bestIdx = -1
            var bestCost = Double.POSITIVE_INFINITY
            for (i in 0 until n) {
                val p = ((i - 1 + n) % n) * 2
                val c = i * 2
                val q = ((i + 1) % n) * 2
                val cost = abs(
                    (pts[c] - pts[p]) * (pts[q + 1] - pts[p + 1]) -
                        (pts[c + 1] - pts[p + 1]) * (pts[q] - pts[p]),
                )
                if (cost < bestCost) {
                    bestCost = cost
                    bestIdx = i
                }
            }
            if (bestIdx < 0) break
            val next = DoubleArray(pts.size - 2)
            System.arraycopy(pts, 0, next, 0, bestIdx * 2)
            System.arraycopy(pts, bestIdx * 2 + 2, next, bestIdx * 2, pts.size - bestIdx * 2 - 2)
            pts = next
            n--
        }
        if (n < 4) return null
        return pts.copyOf(8)
    }

    private fun refineQuad(quad: DoubleArray, mag: GrayF, t: Double): DoubleArray {
        val lines = DoubleArray(16)
        for (k in 0 until 4) {
            val ax = quad[k * 2]
            val ay = quad[k * 2 + 1]
            val bx = quad[((k + 1) % 4) * 2]
            val by = quad[((k + 1) % 4) * 2 + 1]
            if (!fitSide(ax, ay, bx, by, mag, t, lines, k * 4)) {
                lines[k * 4] = ax
                lines[k * 4 + 1] = ay
                lines[k * 4 + 2] = bx - ax
                lines[k * 4 + 3] = by - ay
            }
        }
        val out = DoubleArray(8)
        for (k in 0 until 4) {
            val p = ((k + 3) % 4) * 4
            val c = k * 4
            val cross = lines[p + 2] * lines[c + 3] - lines[p + 3] * lines[c + 2]
            var x = quad[k * 2]
            var y = quad[k * 2 + 1]
            if (abs(cross) > 1e-9) {
                val s = ((lines[c] - lines[p]) * lines[c + 3] - (lines[c + 1] - lines[p + 1]) * lines[c + 2]) / cross
                val ix = lines[p] + s * lines[p + 2]
                val iy = lines[p + 1] + s * lines[p + 3]
                if (DetMath.hypot(ix - x, iy - y) <= QUAD_CORNER_SHIFT) {
                    x = ix
                    y = iy
                }
            }
            out[k * 2] = x
            out[k * 2 + 1] = y
        }
        return out
    }

    private fun fitSide(
        ax: Double,
        ay: Double,
        bx: Double,
        by: Double,
        mag: GrayF,
        t: Double,
        out: DoubleArray,
        at: Int,
    ): Boolean {
        val len = DetMath.hypot(bx - ax, by - ay)
        if (len < 1.0) return false
        val ux = (bx - ax) / len
        val uy = (by - ay) / len
        val w = mag.width
        val x0 = maxOf(0, floor(minOf(ax, bx) - QUAD_SIDE_BAND).toInt())
        val x1 = minOf(w - 1, ceil(maxOf(ax, bx) + QUAD_SIDE_BAND).toInt())
        val y0 = maxOf(0, floor(minOf(ay, by) - QUAD_SIDE_BAND).toInt())
        val y1 = minOf(mag.height - 1, ceil(maxOf(ay, by) + QUAD_SIDE_BAND).toInt())
        val d = mag.data
        var sw = 0.0
        var sx = 0.0
        var sy = 0.0
        var sxx = 0.0
        var sxy = 0.0
        var syy = 0.0
        var count = 0
        for (y in y0..y1) {
            for (x in x0..x1) {
                val m = d[y * w + x].toDouble()
                if (!(m > t)) continue
                val rx = x - ax
                val ry = y - ay
                val along = (rx * ux + ry * uy) / len
                if (along < QUAD_SIDE_MARGIN || along > 1 - QUAD_SIDE_MARGIN) continue
                if (abs(ry * ux - rx * uy) > QUAD_SIDE_BAND) continue
                sw += m
                sx += m * x
                sy += m * y
                sxx += m * x * x
                sxy += m * x * y
                syy += m * y * y
                count++
            }
        }
        if (count < QUAD_SIDE_MIN_PIXELS || !(sw > 0.0)) return false
        val mx = sx / sw
        val my = sy / sw
        val angle = 0.5 * StrictMath.atan2(2 * (sxy / sw - mx * my), sxx / sw - mx * mx - (syy / sw - my * my))
        out[at] = mx
        out[at + 1] = my
        out[at + 2] = StrictMath.cos(angle)
        out[at + 3] = StrictMath.sin(angle)
        return true
    }

    private const val QUAD_PROXY = 256
    private const val QUAD_MIN_AREA_FRACTION = 0.2
    private const val QUAD_SIDE_BAND = 8.0
    private const val QUAD_SIDE_MARGIN = 0.15
    private const val QUAD_SIDE_MIN_PIXELS = 8
    private const val QUAD_CORNER_SHIFT = 16.0
}
