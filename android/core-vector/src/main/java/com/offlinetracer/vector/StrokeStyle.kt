package com.offlinetracer.vector

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.sqrt
import com.offlinetracer.imaging.DetMath

object StrokeStyle {

    private const val OUTLINE_MAX_ARC_STEPS = 64

    private const val OUTLINE_EPS = 1e-6

    private const val RIBBON_MITER_LIMIT = 2.0

    private const val RIBBON_ARC_STEP = 0.3

    private const val RIBBON_DOT_SEGMENTS = 16

    fun outlineStroke(
        path: VecPath,
        width: Float,
        cap: LineCap,
        join: LineJoin,
        miterLimit: Float = 4f,
        flatten: Float = 0.25f,
    ): VecPath {
        val err = if (flatten > 1e-4f && flatten.isFinite()) flatten else 0.25f
        val tolerance = err.toDouble()
        val half = width.toDouble() * 0.5
        if (!half.isFinite() || half <= 0.0) return outlineEmpty(path)
        val pts = cleanOutline(path.flatten(err).map { P(it.x.toDouble(), it.y.toDouble()) })
        if (pts.size < 2) {
            val c = if (pts.isEmpty()) P(path.start.x.toDouble(), path.start.y.toDouble()) else pts[0]
            return outlineDot(c, half, cap, tolerance, path)
        }
        val limit = if (miterLimit.isFinite() && miterLimit >= 1f) miterLimit.toDouble() else 1.0
        val reversed = pts.reversed()

        if (path.closed && pts.size >= 3) {
            val a = outlineSide(pts, half, join, limit, tolerance, true)
            val b = outlineSide(reversed, half, join, limit, tolerance, true)
            if (a.size < 3 || b.size < 3) return outlineEmpty(path)
            val aOuter = abs(signedArea(a)) >= abs(signedArea(b))
            val outer = if (aOuter) a else b
            val inner = if (aOuter) b else a
            val ring = ArrayList<P>(outer.size + inner.size + 2)
            ring.addAll(outer)
            ring.add(outer[0])
            ring.addAll(inner)
            ring.add(inner[0])
            return outlinePolygon(ring, path)
        }

        val n = pts.size
        val left = outlineSide(pts, half, join, limit, tolerance, false)
        val right = outlineSide(reversed, half, join, limit, tolerance, false)
        if (left.isEmpty() || right.isEmpty()) return outlineEmpty(path)
        val out = ArrayList<P>(left.size + right.size + 8)
        out.addAll(left)
        outlineCap(out, pts[n - 1], pts[n - 2], half, cap, tolerance, 1.0)
        out.addAll(right)
        outlineCap(out, pts[0], pts[1], half, cap, tolerance, -1.0)
        return outlinePolygon(out, path)
    }

    fun variableWidthOutline(path: VecPath, widths: FloatArray, cap: LineCap): VecPath {
        val ribbon = sampleRibbon(path, widths)
        val xs = ribbon.xs
        val ys = ribbon.ys
        val hw = ribbon.hw
        val n = xs.size
        if (n < 2 || widths.isEmpty()) {
            val c = if (n > 0) VecPoint(xs[0].toFloat(), ys[0].toFloat()) else path.start
            return ribbonDot(c, if (n > 0) hw[0] else 0.0, cap, path.id)
        }
        val ring = path.closed && n >= 3
        val lx = DoubleArray(n)
        val ly = DoubleArray(n)
        val rx = DoubleArray(n)
        val ry = DoubleArray(n)
        var px = 1.0
        var py = 0.0
        for (i in 0 until n) {
            val hasPrev = ring || i > 0
            val hasNext = ring || i < n - 1
            var ax = 0.0
            var ay = 0.0
            var bx = 0.0
            var by = 0.0
            if (hasPrev) {
                val p = (i - 1 + n) % n
                val l = DetMath.hypot(xs[i] - xs[p], ys[i] - ys[p])
                if (l > 0.0) {
                    ax = -(ys[i] - ys[p]) / l
                    ay = (xs[i] - xs[p]) / l
                }
            }
            if (hasNext) {
                val q = (i + 1) % n
                val l = DetMath.hypot(xs[q] - xs[i], ys[q] - ys[i])
                if (l > 0.0) {
                    bx = -(ys[q] - ys[i]) / l
                    by = (xs[q] - xs[i]) / l
                }
            }
            val sx = ax + bx
            val sy = ay + by
            val l = DetMath.hypot(sx, sy)
            var scale = 1.0
            if (l > 1e-9) {
                px = sx / l
                py = sy / l
                if (hasPrev && hasNext) {
                    val c = px * bx + py * by
                    scale = if (c > 1.0 / RIBBON_MITER_LIMIT) 1.0 / c else RIBBON_MITER_LIMIT
                }
            } else if (hasPrev && (ax != 0.0 || ay != 0.0)) {
                px = ax
                py = ay
            }
            val r = hw[i] * scale
            lx[i] = xs[i] + px * r
            ly[i] = ys[i] + py * r
            rx[i] = xs[i] - px * r
            ry[i] = ys[i] - py * r
        }
        val out = ArrayList<VecPoint>(2 * n + 24)
        if (ring) {
            for (i in 0 until n) out.add(point(lx[i], ly[i]))
            out.add(point(lx[0], ly[0]))
            out.add(point(rx[0], ry[0]))
            for (i in n - 1 downTo 0) out.add(point(rx[i], ry[i]))
            return ribbonPath(out, path.id)
        }
        for (i in 0 until n) out.add(point(lx[i], ly[i]))
        appendRibbonCap(out, xs, ys, hw, cap, false, lx[n - 1], ly[n - 1], rx[n - 1], ry[n - 1])
        for (i in n - 1 downTo 0) out.add(point(rx[i], ry[i]))
        appendRibbonCap(out, xs, ys, hw, cap, true, rx[0], ry[0], lx[0], ly[0])
        return ribbonPath(out, path.id)
    }

    private val GAUSS5 = doubleArrayOf(1.0, 4.0, 6.0, 4.0, 1.0)

    private const val PEN_STEP = 1.0

    private const val PEN_ARC_MIN = 1e-6

    private const val PEN_DUP_SQ = 1e-12

    private const val PEN_LOOP_AREA = 4.0

    private const val PEN_MIN_SPLIT = 8

    private const val PEN_CAP_REACH = 1.0

    private const val PEN_LINE_TOLERANCE = 0.25f

    private const val PEN_FLAT_STEPS = 16

    private const val PEN_FLAT_DUP = 1e-9

    fun smoothWidths(widths: FloatArray, closed: Boolean = false): FloatArray {
        val n = widths.size
        val out = FloatArray(n)
        for (i in 0 until n) {
            var acc = 0.0
            for (k in -2..2) {
                var j = i + k
                j = if (closed) ((j % n) + n) % n else if (j < 0) 0 else if (j > n - 1) n - 1 else j
                acc += GAUSS5[k + 2] * widths[j].toDouble()
            }
            out[i] = (acc / 16.0).toFloat()
        }
        return out
    }

    private class Samples {
        var xs = DoubleArray(64)
        var ys = DoubleArray(64)
        var size = 0

        fun push(x: Double, y: Double) {
            if (size == xs.size) {
                xs = xs.copyOf(size * 2)
                ys = ys.copyOf(size * 2)
            }
            xs[size] = x
            ys[size] = y
            size++
        }

        fun add(x: Double, y: Double) {
            val dx = x - xs[size - 1]
            val dy = y - ys[size - 1]
            if (dx * dx + dy * dy < PEN_DUP_SQ) return
            push(x, y)
        }
    }

    fun penOutline(
        path: VecPath,
        widthAt: (Double, Double) -> Double,
        widthScale: Float,
        minWidth: Float,
        maxWidth: Float,
        cornerThresholdDegrees: Float,
    ): List<VecPath> {
        val s = Samples()
        var cx = path.start.x.toDouble()
        var cy = path.start.y.toDouble()
        s.push(cx, cy)
        for (seg in path.segments) {
            val tox = seg.to.x.toDouble()
            val toy = seg.to.y.toDouble()
            when (seg) {
                is VecSeg.Line -> {
                    val m = penSteps(span(cx, cy, tox, toy))
                    for (j in 1..m) {
                        val t = j.toDouble() / m
                        s.add(cx + (tox - cx) * t, cy + (toy - cy) * t)
                    }
                }
                is VecSeg.Quad -> {
                    val qx = seg.c.x.toDouble()
                    val qy = seg.c.y.toDouble()
                    val m = penSteps(span(cx, cy, qx, qy) + span(qx, qy, tox, toy))
                    for (j in 1..m) {
                        val t = j.toDouble() / m
                        val mt = 1.0 - t
                        s.add(
                            mt * mt * cx + 2.0 * mt * t * qx + t * t * tox,
                            mt * mt * cy + 2.0 * mt * t * qy + t * t * toy,
                        )
                    }
                }
                is VecSeg.Cubic -> {
                    val ax = seg.c1.x.toDouble()
                    val ay = seg.c1.y.toDouble()
                    val bx = seg.c2.x.toDouble()
                    val by = seg.c2.y.toDouble()
                    val m = penSteps(span(cx, cy, ax, ay) + span(ax, ay, bx, by) + span(bx, by, tox, toy))
                    for (j in 1..m) {
                        val t = j.toDouble() / m
                        val mt = 1.0 - t
                        s.add(
                            mt * mt * mt * cx + 3.0 * mt * mt * t * ax + 3.0 * mt * t * t * bx + t * t * t * tox,
                            mt * mt * mt * cy + 3.0 * mt * mt * t * ay + 3.0 * mt * t * t * by + t * t * t * toy,
                        )
                    }
                }
            }
            cx = tox
            cy = toy
        }
        val ring = path.closed
        if (ring && s.size > 1) {
            val dx = s.xs[s.size - 1] - s.xs[0]
            val dy = s.ys[s.size - 1] - s.ys[0]
            if (dx * dx + dy * dy < PEN_DUP_SQ) s.size--
        }
        val n = s.size
        if (n < 2 || (ring && n < 3)) return emptyList()
        val xs = s.xs
        val ys = s.ys

        val scale = widthScale.toDouble()
        val lo = minWidth.toDouble()
        val hi = maxWidth.toDouble()
        val raw = FloatArray(n)
        for (i in 0 until n) {
            var w = widthAt(xs[i], ys[i]) * scale
            if (!(w >= lo)) w = lo
            if (w > hi) w = hi
            raw[i] = w.toFloat()
        }
        val widths = smoothWidths(raw, ring)

        val nx = DoubleArray(n)
        val ny = DoubleArray(n)
        var ux = 0.0
        var uy = 1.0
        for (i in 0 until n) {
            val prev = if (ring) (i - 1 + n) % n else if (i > 0) i - 1 else 0
            val next = if (ring) (i + 1) % n else if (i < n - 1) i + 1 else n - 1
            val tx = xs[next] - xs[prev]
            val ty = ys[next] - ys[prev]
            val tl = sqrt(tx * tx + ty * ty)
            if (tl >= PEN_ARC_MIN) {
                ux = -ty / tl
                uy = tx / tl
            }
            nx[i] = ux
            ny[i] = uy
        }

        var sum = 0.0
        var widest = 0.0
        for (i in 0 until n) {
            sum += widths[i].toDouble()
            if (widths[i] > widest) widest = widths[i].toDouble()
        }
        val mean = sum / n
        val meanAt: (Double, Double) -> Double = { _, _ -> mean }
        val limit = PEN_LOOP_AREA * widest * widest

        if (ring) {
            val left = ArrayList<VecPoint>(n)
            val inner = ArrayList<VecPoint>(n)
            for (i in 0 until n) left.add(penSide(xs, ys, nx, ny, widths, i, 1.0))
            for (i in n - 1 downTo 0) inner.add(penSide(xs, ys, nx, ny, widths, i, -1.0))
            val a = untangle(left, limit)
            val b = untangle(inner, limit)
            if (a != null && b != null) {
                return listOf(
                    penRing(a, cornerThresholdDegrees, meanAt, path.id),
                    penRing(b, cornerThresholdDegrees, meanAt, path.id),
                )
            }
            val ex = xs.copyOf(n + 1)
            val ey = ys.copyOf(n + 1)
            ex[n] = xs[0]
            ey[n] = ys[0]
            val wide = widths.copyOf(n + 1)
            wide[n] = widths[0]
            val enx = nx.copyOf(n + 1)
            val eny = ny.copyOf(n + 1)
            enx[n] = nx[0]
            eny[n] = ny[0]
            val half = n shr 1
            val rings = ArrayList<List<VecPoint>>()
            openOutlines(ex, ey, enx, eny, wide, 0, half, limit, rings)
            openOutlines(ex, ey, enx, eny, wide, half, n, limit, rings)
            return rings.map { penRing(it, cornerThresholdDegrees, meanAt, path.id) }
        }

        val rings = ArrayList<List<VecPoint>>()
        openOutlines(xs, ys, nx, ny, widths, 0, n - 1, limit, rings)
        return rings.map { penRing(it, cornerThresholdDegrees, meanAt, path.id) }
    }

    private fun penSide(
        xs: DoubleArray,
        ys: DoubleArray,
        nx: DoubleArray,
        ny: DoubleArray,
        widths: FloatArray,
        i: Int,
        side: Double,
    ): VecPoint {
        val h = (side * widths[i]) / 2.0
        return VecPoint((xs[i] + nx[i] * h).toFloat(), (ys[i] + ny[i] * h).toFloat())
    }

    private fun capNormal(xs: DoubleArray, ys: DoubleArray, end: Int, toward: Int, stop: Int, reach: Double): DoubleArray? {
        val r2 = reach * reach
        var j = end
        while (j != stop) {
            j += toward
            val dx = xs[j] - xs[end]
            val dy = ys[j] - ys[end]
            if (dx * dx + dy * dy >= r2) break
        }
        val tx = (xs[end] - xs[j]) * -toward
        val ty = (ys[end] - ys[j]) * -toward
        val tl = sqrt(tx * tx + ty * ty)
        if (tl < PEN_ARC_MIN) return null
        return doubleArrayOf(-ty / tl, tx / tl)
    }

    private fun openRing(
        xs: DoubleArray,
        ys: DoubleArray,
        nx: DoubleArray,
        ny: DoubleArray,
        widths: FloatArray,
        lo: Int,
        hi: Int,
    ): ArrayList<VecPoint> {
        val head = capNormal(xs, ys, lo, 1, hi, maxOf(PEN_CAP_REACH, widths[lo].toDouble()))
        val tail = capNormal(xs, ys, hi, -1, lo, maxOf(PEN_CAP_REACH, widths[hi].toDouble()))
        val hx = head?.get(0) ?: nx[lo]
        val hy = head?.get(1) ?: ny[lo]
        val tx = tail?.get(0) ?: nx[hi]
        val ty = tail?.get(1) ?: ny[hi]
        val out = ArrayList<VecPoint>()
        for (i in lo..hi) {
            val h = widths[i].toDouble() / 2.0
            val ux = if (i == lo) hx else if (i == hi) tx else nx[i]
            val uy = if (i == lo) hy else if (i == hi) ty else ny[i]
            out.add(VecPoint((xs[i] + ux * h).toFloat(), (ys[i] + uy * h).toFloat()))
        }
        penCap(out, xs[hi], ys[hi], tx, ty, ty, -tx, widths[hi].toDouble() / 2.0)
        for (i in hi downTo lo) {
            val h = widths[i].toDouble() / 2.0
            val ux = if (i == lo) hx else if (i == hi) tx else nx[i]
            val uy = if (i == lo) hy else if (i == hi) ty else ny[i]
            out.add(VecPoint((xs[i] - ux * h).toFloat(), (ys[i] - uy * h).toFloat()))
        }
        penCap(out, xs[lo], ys[lo], -hx, -hy, -hy, hx, widths[lo].toDouble() / 2.0)
        return out
    }

    private fun openOutlines(
        xs: DoubleArray,
        ys: DoubleArray,
        nx: DoubleArray,
        ny: DoubleArray,
        widths: FloatArray,
        lo: Int,
        hi: Int,
        limit: Double,
        out: MutableList<List<VecPoint>>,
    ) {
        val small = hi - lo < PEN_MIN_SPLIT
        val simple = untangle(openRing(xs, ys, nx, ny, widths, lo, hi), if (small) Double.POSITIVE_INFINITY else limit)
        if (simple != null) {
            if (simple.size >= 3) out.add(simple)
            return
        }
        val mid = (lo + hi) shr 1
        openOutlines(xs, ys, nx, ny, widths, lo, mid, limit, out)
        openOutlines(xs, ys, nx, ny, widths, mid, hi, limit, out)
    }

    private fun cross3(ax: Double, ay: Double, bx: Double, by: Double, cx: Double, cy: Double): Double =
        (bx - ax) * (cy - ay) - (by - ay) * (cx - ax)

    fun firstCrossing(ring: List<VecPoint>, from: Int): DoubleArray? {
        val m = ring.size
        for (i in from until m) {
            val a = ring[i]
            val b = ring[(i + 1) % m]
            val ax = a.x.toDouble()
            val ay = a.y.toDouble()
            val bx = b.x.toDouble()
            val by = b.y.toDouble()
            val minX = minOf(ax, bx)
            val maxX = maxOf(ax, bx)
            val minY = minOf(ay, by)
            val maxY = maxOf(ay, by)
            val last = if (i == 0) m - 2 else m - 1
            for (j in i + 2..last) {
                val c = ring[j]
                val d = ring[(j + 1) % m]
                val cx = c.x.toDouble()
                val cy = c.y.toDouble()
                val dx = d.x.toDouble()
                val dy = d.y.toDouble()
                if (maxOf(cx, dx) < minX || minOf(cx, dx) > maxX) continue
                if (maxOf(cy, dy) < minY || minOf(cy, dy) > maxY) continue
                val d1 = cross3(ax, ay, bx, by, cx, cy)
                val d2 = cross3(ax, ay, bx, by, dx, dy)
                if (!((d1 > 0 && d2 < 0) || (d1 < 0 && d2 > 0))) continue
                val d3 = cross3(cx, cy, dx, dy, ax, ay)
                val d4 = cross3(cx, cy, dx, dy, bx, by)
                if (!((d3 > 0 && d4 < 0) || (d3 < 0 && d4 > 0))) continue
                val t = d3 / (d3 - d4)
                return doubleArrayOf(i.toDouble(), j.toDouble(), ax + (bx - ax) * t, ay + (by - ay) * t)
            }
        }
        return null
    }

    private fun loopArea(x: Double, y: Double, pts: List<VecPoint>): Double {
        var s = 0.0
        var px = x
        var py = y
        for (q in pts) {
            s += px * q.y - q.x * py
            px = q.x.toDouble()
            py = q.y.toDouble()
        }
        s += px * y - x * py
        return abs(s) / 2.0
    }

    fun untangle(points: List<VecPoint>, limit: Double): List<VecPoint>? {
        var ring = points
        var from = 0
        while (true) {
            if (ring.size < 4) return ring
            val hit = firstCrossing(ring, from) ?: return ring
            val i = hit[0].toInt()
            val j = hit[1].toInt()
            val cut = VecPoint(hit[2].toFloat(), hit[3].toFloat())
            val inner = ring.subList(i + 1, j + 1)
            val outer = ring.subList(j + 1, ring.size) + ring.subList(0, i + 1)
            val areaIn = loopArea(cut.x.toDouble(), cut.y.toDouble(), inner)
            val areaOut = loopArea(cut.x.toDouble(), cut.y.toDouble(), outer)
            if (areaIn <= areaOut) {
                if (areaIn > limit) return null
                ring = ring.subList(0, i + 1) + listOf(cut) + ring.subList(j + 1, ring.size)
                from = i
            } else {
                if (areaOut > limit) return null
                ring = listOf(cut) + inner
                from = 0
            }
        }
    }

    private fun penRing(
        points: List<VecPoint>,
        cornerThresholdDegrees: Float,
        widthAt: (Double, Double) -> Double,
        id: String,
    ): VecPath {
        val fitted = BezierFit.fitPath(points, 0f, true, cornerThresholdDegrees, widthAt, false)
        if (firstCrossing(flattenRing(fitted), 0) == null) return VecPath(fitted.start, fitted.segments, true, id)
        var lines: List<VecPoint> = Simplify.douglasPeucker(points, PEN_LINE_TOLERANCE)
        if (lines.size < 3 || firstCrossing(lines, 0) != null) lines = points
        val segs = ArrayList<VecSeg>(lines.size)
        for (i in 1 until lines.size) segs.add(VecSeg.Line(lines[i]))
        segs.add(VecSeg.Line(lines[0]))
        return VecPath(lines[0], segs, true, id)
    }

    fun flattenRing(path: VecPath): List<VecPoint> {
        val out = ArrayList<VecPoint>()
        out.add(path.start)
        var cx = path.start.x.toDouble()
        var cy = path.start.y.toDouble()
        fun push(x: Double, y: Double) {
            val last = out[out.size - 1]
            val fx = x.toFloat()
            val fy = y.toFloat()
            if (abs(last.x.toDouble() - fx) <= PEN_FLAT_DUP && abs(last.y.toDouble() - fy) <= PEN_FLAT_DUP) return
            out.add(VecPoint(fx, fy))
        }
        for (s in path.segments) {
            for (k in 1..PEN_FLAT_STEPS) {
                val t = k.toDouble() / PEN_FLAT_STEPS
                val u = 1.0 - t
                when (s) {
                    is VecSeg.Line -> push(cx + (s.to.x - cx) * t, cy + (s.to.y - cy) * t)
                    is VecSeg.Cubic -> push(
                        u * u * u * cx + 3 * u * u * t * s.c1.x + 3 * u * t * t * s.c2.x + t * t * t * s.to.x,
                        u * u * u * cy + 3 * u * u * t * s.c1.y + 3 * u * t * t * s.c2.y + t * t * t * s.to.y,
                    )
                    is VecSeg.Quad -> push(
                        u * u * cx + 2 * u * t * s.c.x + t * t * s.to.x,
                        u * u * cy + 2 * u * t * s.c.y + t * t * s.to.y,
                    )
                }
            }
            cx = s.to.x.toDouble()
            cy = s.to.y.toDouble()
        }
        if (out.size > 1) {
            val a = out[0]
            val b = out[out.size - 1]
            if (abs(a.x.toDouble() - b.x) <= PEN_FLAT_DUP && abs(a.y.toDouble() - b.y) <= PEN_FLAT_DUP) out.removeAt(out.size - 1)
        }
        return out
    }

    private fun penCap(
        out: MutableList<VecPoint>,
        px: Double,
        py: Double,
        ax: Double,
        ay: Double,
        bx: Double,
        by: Double,
        r: Double,
    ) {
        if (!(r > PEN_ARC_MIN)) return
        val m = penSteps((Math.PI / 2.0) * r)
        for (j in 1 until m) {
            val u = j.toDouble() / m
            val d = 1.0 + u * u
            val c = (1.0 - u * u) / d
            val s = (2.0 * u) / d
            out.add(VecPoint((px + r * (ax * c + bx * s)).toFloat(), (py + r * (ay * c + by * s)).toFloat()))
        }
        for (j in 0 until m) {
            val u = j.toDouble() / m
            val d = 1.0 + u * u
            val c = (1.0 - u * u) / d
            val s = (2.0 * u) / d
            out.add(VecPoint((px + r * (bx * c - ax * s)).toFloat(), (py + r * (by * c - ay * s)).toFloat()))
        }
    }

    private fun span(ax: Double, ay: Double, bx: Double, by: Double): Double {
        val dx = bx - ax
        val dy = by - ay
        return sqrt(dx * dx + dy * dy)
    }

    private fun penSteps(length: Double): Int {
        val c = ceil(length / PEN_STEP)
        return if (c > 1.0) c.toInt() else 1
    }

    private class Ribbon(val xs: DoubleArray, val ys: DoubleArray, val hw: DoubleArray)

    private fun sampleRibbon(path: VecPath, widths: FloatArray): Ribbon {
        val xs = ArrayList<Double>(path.segments.size * 4 + 1)
        val ys = ArrayList<Double>(path.segments.size * 4 + 1)
        val at = ArrayList<Double>(path.segments.size * 4 + 1)
        xs.add(path.start.x.toDouble())
        ys.add(path.start.y.toDouble())
        at.add(0.0)
        var from = path.start
        for ((k, seg) in path.segments.withIndex()) {
            val flat = VecPath(from, listOf(seg)).flatten()
            val m = flat.size - 1
            for (j in 1..m) {
                val x = flat[j].x.toDouble()
                val y = flat[j].y.toDouble()
                if (x == xs[xs.size - 1] && y == ys[ys.size - 1]) continue
                xs.add(x)
                ys.add(y)
                at.add(k + j.toDouble() / m)
            }
            from = seg.to
        }
        if (path.closed && xs.size > 1 && xs[0] == xs[xs.size - 1] && ys[0] == ys[ys.size - 1]) {
            xs.removeAt(xs.size - 1)
            ys.removeAt(ys.size - 1)
            at.removeAt(at.size - 1)
        }
        val hw = DoubleArray(at.size) { widthAt(widths, at[it]) / 2 }
        return Ribbon(xs.toDoubleArray(), ys.toDoubleArray(), hw)
    }

    private fun widthAt(widths: FloatArray, u: Double): Double {
        val last = widths.size - 1
        if (last < 0) return 0.0
        val i0 = minOf(last, kotlin.math.floor(u).toInt())
        val i1 = minOf(last, i0 + 1)
        val w = widths[i0] + (widths[i1].toDouble() - widths[i0]) * (u - i0)
        return if (w > 0.0) w else 0.0
    }

    private fun appendRibbonCap(
        out: MutableList<VecPoint>,
        xs: DoubleArray,
        ys: DoubleArray,
        hw: DoubleArray,
        cap: LineCap,
        atStart: Boolean,
        fromX: Double,
        fromY: Double,
        toX: Double,
        toY: Double,
    ) {
        if (cap == LineCap.BUTT) return
        val n = xs.size
        val i = if (atStart) 0 else n - 1
        val r = hw[i]
        if (!(r > 0.0)) return
        val k = if (atStart) 0 else n - 2
        var dx = xs[k + 1] - xs[k]
        var dy = ys[k + 1] - ys[k]
        val len = DetMath.hypot(dx, dy)
        if (len == 0.0) return
        dx /= len
        dy /= len
        val ox = if (atStart) -dx else dx
        val oy = if (atStart) -dy else dy
        if (cap == LineCap.SQUARE) {
            out.add(point(fromX + ox * r, fromY + oy * r))
            out.add(point(toX + ox * r, toY + oy * r))
            return
        }
        val a0 = StrictMath.atan2(fromY - ys[i], fromX - xs[i])
        val steps = maxOf(1, ceil(Math.PI / RIBBON_ARC_STEP).toInt())
        for (s in 1 until steps) {
            val a = a0 - Math.PI * s / steps
            out.add(point(xs[i] + r * StrictMath.cos(a), ys[i] + r * StrictMath.sin(a)))
        }
    }

    private fun ribbonDot(c: VecPoint, r: Double, cap: LineCap, id: String): VecPath {
        if (cap == LineCap.BUTT) return VecPath(c, emptyList(), true, id)
        val pts = ArrayList<VecPoint>(RIBBON_DOT_SEGMENTS)
        val cx = c.x.toDouble()
        val cy = c.y.toDouble()
        if (cap == LineCap.SQUARE) {
            pts.add(point(cx - r, cy - r))
            pts.add(point(cx + r, cy - r))
            pts.add(point(cx + r, cy + r))
            pts.add(point(cx - r, cy + r))
        } else {
            for (i in 0 until RIBBON_DOT_SEGMENTS) {
                val a = i.toDouble() / RIBBON_DOT_SEGMENTS * Math.PI * 2
                pts.add(point(cx + r * StrictMath.cos(a), cy + r * StrictMath.sin(a)))
            }
        }
        return ribbonPath(pts, id)
    }

    private fun ribbonPath(points: List<VecPoint>, id: String): VecPath {
        if (points.isEmpty()) return VecPath(VecPoint(0f, 0f), emptyList(), true, id)
        val segs = ArrayList<VecSeg>(points.size - 1)
        for (i in 1 until points.size) segs.add(VecSeg.Line(points[i]))
        return VecPath(points[0], segs, true, id)
    }

    private fun point(x: Double, y: Double): VecPoint = VecPoint(x.toFloat(), y.toFloat())

    private class P(val x: Double, val y: Double)

    private fun outlineEmpty(path: VecPath): VecPath = VecPath(path.start, emptyList(), true, path.id)

    private fun cleanOutline(points: List<P>): MutableList<P> {
        val out = ArrayList<P>(points.size)
        for (p in points) {
            if (!p.x.isFinite() || !p.y.isFinite()) continue
            if (out.isNotEmpty()) {
                val q = out[out.size - 1]
                if (abs(p.x - q.x) <= OUTLINE_EPS && abs(p.y - q.y) <= OUTLINE_EPS) continue
            }
            out.add(p)
        }
        if (out.size > 1) {
            val a = out[0]
            val b = out[out.size - 1]
            if (abs(a.x - b.x) <= OUTLINE_EPS && abs(a.y - b.y) <= OUTLINE_EPS) out.removeAt(out.size - 1)
        }
        return out
    }

    private fun outlinePolygon(points: List<P>, path: VecPath): VecPath {
        val clean = cleanOutline(points)
        if (clean.size < 3) return outlineEmpty(path)
        val segs = ArrayList<VecSeg>(clean.size - 1)
        for (i in 1 until clean.size) segs.add(VecSeg.Line(VecPoint(clean[i].x.toFloat(), clean[i].y.toFloat())))
        return VecPath(VecPoint(clean[0].x.toFloat(), clean[0].y.toFloat()), segs, true, path.id)
    }

    private fun signedArea(points: List<P>): Double {
        var area = 0.0
        var j = points.size - 1
        for (i in points.indices) {
            area += points[j].x * points[i].y - points[i].x * points[j].y
            j = i
        }
        return area * 0.5
    }

    private fun sagArc(
        out: MutableList<P>,
        cx: Double,
        cy: Double,
        r: Double,
        a1: Double,
        delta: Double,
        err: Double,
    ) {
        if (abs(delta) < 1e-6 || r <= 0.0) return
        var sag = err / r
        if (sag < 1e-4) sag = 1e-4
        if (sag > 0.5) sag = 0.5
        val maxStep = 2 * StrictMath.acos(1 - sag)
        var steps = ceil(abs(delta) / maxStep).toInt()
        if (steps < 1) steps = 1
        if (steps > OUTLINE_MAX_ARC_STEPS) steps = OUTLINE_MAX_ARC_STEPS
        for (i in 1 until steps) {
            val a = a1 + delta * i / steps
            out.add(P(cx + r * StrictMath.cos(a), cy + r * StrictMath.sin(a)))
        }
    }

    @Suppress("LongParameterList")
    private fun outlineJoin(
        out: MutableList<P>,
        v: P,
        half: Double,
        prev: Int,
        next: Int,
        dx: DoubleArray,
        dy: DoubleArray,
        join: LineJoin,
        miterLimit: Double,
        err: Double,
    ) {
        val cross = dx[prev] * dy[next] - dy[prev] * dx[next]
        if (cross > 0.0) return
        val nPrevX = -dy[prev]
        val nPrevY = dx[prev]
        val nNextX = -dy[next]
        val nNextY = dx[next]
        when (join) {
            LineJoin.MITER -> {
                val s = (1 + (dx[prev] * dx[next] + dy[prev] * dy[next])) * 0.5
                if (s <= 1e-12) return
                val ratio = 1 / sqrt(s)
                if (!ratio.isFinite() || ratio > miterLimit) return
                var mx = nPrevX + nNextX
                var my = nPrevY + nNextY
                val ml = sqrt(mx * mx + my * my)
                if (ml < OUTLINE_EPS) return
                mx /= ml
                my /= ml
                out.add(P(v.x + mx * half * ratio, v.y + my * half * ratio))
            }
            LineJoin.ROUND -> {
                val a1 = StrictMath.atan2(nPrevY, nPrevX)
                val a2 = StrictMath.atan2(nNextY, nNextX)
                var delta = a2 - a1
                while (delta > Math.PI) delta -= 2 * Math.PI
                while (delta < -Math.PI) delta += 2 * Math.PI
                sagArc(out, v.x, v.y, half, a1, delta, err)
            }
            LineJoin.BEVEL -> return
        }
    }

    private fun outlineSide(
        pts: List<P>,
        half: Double,
        join: LineJoin,
        miterLimit: Double,
        err: Double,
        ring: Boolean,
    ): MutableList<P> {
        val n = pts.size
        val segCount = if (ring) n else n - 1
        val out = ArrayList<P>(segCount * 2 + 8)
        if (segCount < 1) return out
        val dx = DoubleArray(segCount)
        val dy = DoubleArray(segCount)
        for (i in 0 until segCount) {
            val a = pts[i]
            val b = pts[(i + 1) % n]
            var ex = b.x - a.x
            var ey = b.y - a.y
            val len = sqrt(ex * ex + ey * ey)
            if (len < OUTLINE_EPS) {
                ex = 1.0
                ey = 0.0
            } else {
                ex /= len
                ey /= len
            }
            dx[i] = ex
            dy[i] = ey
        }
        for (i in 0 until segCount) {
            val a = pts[i]
            val b = pts[(i + 1) % n]
            val nx = -dy[i]
            val ny = dx[i]
            out.add(P(a.x + nx * half, a.y + ny * half))
            out.add(P(b.x + nx * half, b.y + ny * half))
            if (ring || i < segCount - 1) {
                outlineJoin(out, b, half, i, (i + 1) % segCount, dx, dy, join, miterLimit, err)
            }
        }
        return out
    }

    @Suppress("LongParameterList")
    private fun outlineCap(
        out: MutableList<P>,
        tip: P,
        prev: P,
        half: Double,
        cap: LineCap,
        err: Double,
        fallbackX: Double,
    ) {
        var dx = tip.x - prev.x
        var dy = tip.y - prev.y
        var len = sqrt(dx * dx + dy * dy)
        if (len < OUTLINE_EPS) {
            dx = fallbackX
            dy = 0.0
            len = 1.0
        }
        val ux = dx / len
        val uy = dy / len
        val nx = -uy
        val ny = ux
        when (cap) {
            LineCap.SQUARE -> {
                out.add(P(tip.x + nx * half + ux * half, tip.y + ny * half + uy * half))
                out.add(P(tip.x - nx * half + ux * half, tip.y - ny * half + uy * half))
            }
            LineCap.ROUND -> sagArc(out, tip.x, tip.y, half, StrictMath.atan2(ny, nx), -Math.PI, err)
            LineCap.BUTT -> return
        }
    }

    private fun outlineDot(c: P, half: Double, cap: LineCap, err: Double, path: VecPath): VecPath = when (cap) {
        LineCap.ROUND -> {
            val pts = ArrayList<P>(OUTLINE_MAX_ARC_STEPS)
            pts.add(P(c.x + half, c.y))
            sagArc(pts, c.x, c.y, half, 0.0, 2 * Math.PI, err)
            outlinePolygon(pts, path)
        }
        LineCap.SQUARE -> outlinePolygon(
            listOf(
                P(c.x - half, c.y - half),
                P(c.x + half, c.y - half),
                P(c.x + half, c.y + half),
                P(c.x - half, c.y + half),
            ),
            path,
        )
        LineCap.BUTT -> outlineEmpty(path)
    }
}
