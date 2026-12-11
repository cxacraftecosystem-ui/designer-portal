package com.offlinetracer.vector

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

object StrokeStyle {

    private const val MAX_ARC_STEPS = 64

    private const val EPS = 1e-6f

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
        val half = width * 0.5f
        if (!half.isFinite() || half <= 0f) return VecPath(path.start, emptyList(), false)

        val pts = dedupe(path.flatten(err))
        if (pts.size < 2) {
            val c = if (pts.isEmpty()) path.start else pts[0]
            return if (cap == LineCap.ROUND) circle(c, half, err) else VecPath(c, emptyList(), false)
        }

        val limit = if (miterLimit.isFinite() && miterLimit >= 1f) miterLimit else 1f

        if (path.closed && pts.size >= 3) {
            val outerA = offsetSide(pts, half, join, limit, err, true)
            val outerB = offsetSide(pts.reversed(), half, join, limit, err, true)
            if (outerA.size < 3 || outerB.size < 3) return VecPath(pts[0], emptyList(), false)
            val ringOuter: List<VecPoint>
            val ringInner: List<VecPoint>
            if (abs(Boolean2D.polygonArea(outerA)) >= abs(Boolean2D.polygonArea(outerB))) {
                ringOuter = outerA; ringInner = outerB
            } else {
                ringOuter = outerB; ringInner = outerA
            }
            val combined = ArrayList<VecPoint>(ringOuter.size + ringInner.size + 2)
            combined.addAll(ringOuter)
            combined.add(ringOuter[0])
            combined.addAll(ringInner)
            combined.add(ringInner[0])
            return polygonToPath(combined)
        }

        val n = pts.size
        val left = offsetSide(pts, half, join, limit, err, false)
        val right = offsetSide(pts.reversed(), half, join, limit, err, false)
        if (left.isEmpty() || right.isEmpty()) return VecPath(pts[0], emptyList(), false)

        val out = ArrayList<VecPoint>(left.size + right.size + 8)
        out.addAll(left)
        val eIdx = n - 1
        var dx = pts[eIdx].x - pts[eIdx - 1].x
        var dy = pts[eIdx].y - pts[eIdx - 1].y
        var len = sqrt(dx * dx + dy * dy)
        if (len < EPS) { dx = 1f; dy = 0f; len = 1f }
        appendCap(out, pts[eIdx], -dy / len, dx / len, dx / len, dy / len, half, cap, err)
        out.addAll(right)
        dx = pts[0].x - pts[1].x
        dy = pts[0].y - pts[1].y
        len = sqrt(dx * dx + dy * dy)
        if (len < EPS) { dx = -1f; dy = 0f; len = 1f }
        appendCap(out, pts[0], -dy / len, dx / len, dx / len, dy / len, half, cap, err)
        return polygonToPath(out)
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
                val l = Math.hypot(xs[i] - xs[p], ys[i] - ys[p])
                if (l > 0.0) {
                    ax = -(ys[i] - ys[p]) / l
                    ay = (xs[i] - xs[p]) / l
                }
            }
            if (hasNext) {
                val q = (i + 1) % n
                val l = Math.hypot(xs[q] - xs[i], ys[q] - ys[i])
                if (l > 0.0) {
                    bx = -(ys[q] - ys[i]) / l
                    by = (xs[q] - xs[i]) / l
                }
            }
            val sx = ax + bx
            val sy = ay + by
            val l = Math.hypot(sx, sy)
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

    fun taper(widths: FloatArray, headFraction: Float, tailFraction: Float): FloatArray {
        val n = widths.size
        if (n == 0) return FloatArray(0)
        val out = widths.copyOf()
        if (n == 1) return out
        val head = clamp01(headFraction)
        val tail = clamp01(tailFraction)
        if (head <= 0f && tail <= 0f) return out
        val last = (n - 1).toFloat()
        for (i in 0 until n) {
            val s = i / last
            var k = 1f
            if (head > 0f && s < head) k = s / head
            if (tail > 0f && s > 1f - tail) {
                val kt = (1f - s) / tail
                if (kt < k) k = kt
            }
            out[i] = widths[i] * k
        }
        return out
    }

    fun smoothWidths(widths: FloatArray, window: Int = 5): FloatArray {
        val n = widths.size
        if (n == 0) return FloatArray(0)
        var w = if (window < 1) 1 else window
        if (w % 2 == 0) w++
        if (w <= 1 || n == 1) return widths.copyOf()
        val r = w / 2
        val out = FloatArray(n)
        for (i in 0 until n) {
            var acc = 0f
            var count = 0
            for (k in -r..r) {
                var j = i + k
                if (j < 0) j = 0
                if (j >= n) j = n - 1
                acc += widths[j]
                count++
            }
            out[i] = acc / count
        }
        return out
    }

    private fun offsetSide(
        pts: List<VecPoint>,
        half: Float,
        join: LineJoin,
        miterLimit: Float,
        err: Float,
        ring: Boolean,
    ): MutableList<VecPoint> {
        val n = pts.size
        val segCount = if (ring) n else n - 1
        val out = ArrayList<VecPoint>(segCount * 2 + 8)
        if (segCount < 1) return out

        val dx = FloatArray(segCount)
        val dy = FloatArray(segCount)
        for (i in 0 until segCount) {
            val a = pts[i]
            val b = pts[(i + 1) % n]
            var ex = b.x - a.x
            var ey = b.y - a.y
            val len = sqrt(ex * ex + ey * ey)
            if (len < EPS) { ex = 1f; ey = 0f } else { ex /= len; ey /= len }
            dx[i] = ex
            dy[i] = ey
        }

        for (i in 0 until segCount) {
            val a = pts[i]
            val b = pts[(i + 1) % n]
            val nx = -dy[i]
            val ny = dx[i]
            out.add(VecPoint(a.x + nx * half, a.y + ny * half))
            out.add(VecPoint(b.x + nx * half, b.y + ny * half))
            val hasNext = ring || i < segCount - 1
            if (hasNext) {
                val j = (i + 1) % segCount
                appendJoin(
                    out, b, half,
                    nx, ny, -dy[j], dx[j],
                    dx[i], dy[i], dx[j], dy[j],
                    join, miterLimit, err,
                )
            }
        }
        return out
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
        val len = Math.hypot(dx, dy)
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
        val a0 = atan2(fromY - ys[i], fromX - xs[i])
        val steps = maxOf(1, ceil(Math.PI / RIBBON_ARC_STEP).toInt())
        for (s in 1 until steps) {
            val a = a0 - Math.PI * s / steps
            out.add(point(xs[i] + r * cos(a), ys[i] + r * sin(a)))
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
                pts.add(point(cx + r * cos(a), cy + r * sin(a)))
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

    private fun appendJoin(
        out: MutableList<VecPoint>,
        v: VecPoint,
        half: Float,
        nPrevX: Float, nPrevY: Float, nNextX: Float, nNextY: Float,
        dPrevX: Float, dPrevY: Float, dNextX: Float, dNextY: Float,
        join: LineJoin,
        miterLimit: Float,
        err: Float,
    ) {
        val cross = dPrevX * dNextY - dPrevY * dNextX
        if (cross > 0f) return
        when (join) {
            LineJoin.BEVEL -> return
            LineJoin.MITER -> {
                val dot = dPrevX * dNextX + dPrevY * dNextY
                val s = (1f + dot) * 0.5f
                if (s <= 1e-12f) return
                val ratio = 1f / sqrt(s)
                if (!ratio.isFinite() || ratio > miterLimit) return
                var mx = nPrevX + nNextX
                var my = nPrevY + nNextY
                val ml = sqrt(mx * mx + my * my)
                if (ml < EPS) return
                mx /= ml
                my /= ml
                out.add(VecPoint(v.x + mx * half * ratio, v.y + my * half * ratio))
            }
            LineJoin.ROUND -> {
                val a1 = atan2(nPrevY.toDouble(), nPrevX.toDouble())
                val a2 = atan2(nNextY.toDouble(), nNextX.toDouble())
                var delta = a2 - a1
                while (delta > Math.PI) delta -= 2.0 * Math.PI
                while (delta < -Math.PI) delta += 2.0 * Math.PI
                appendArc(out, v.x, v.y, half, a1, delta, err)
            }
        }
    }

    private fun appendCap(
        out: MutableList<VecPoint>,
        c: VecPoint,
        nx: Float, ny: Float,
        dx: Float, dy: Float,
        half: Float,
        cap: LineCap,
        err: Float,
    ) {
        if (half <= 0f) return
        when (cap) {
            LineCap.BUTT -> return
            LineCap.SQUARE -> {
                out.add(VecPoint(c.x + nx * half + dx * half, c.y + ny * half + dy * half))
                out.add(VecPoint(c.x - nx * half + dx * half, c.y - ny * half + dy * half))
            }
            LineCap.ROUND -> {
                val a1 = atan2(ny.toDouble(), nx.toDouble())
                appendArc(out, c.x, c.y, half, a1, -Math.PI, err)
            }
        }
    }

    private fun appendArc(
        out: MutableList<VecPoint>,
        cx: Float, cy: Float, r: Float, a1: Double, delta: Double, err: Float,
    ) {
        if (abs(delta) < 1e-6 || r <= 0f) return
        var sag = (err / r).toDouble()
        if (sag < 1e-4) sag = 1e-4
        if (sag > 0.5) sag = 0.5
        val maxStep = 2.0 * acos(1.0 - sag)
        var steps = ceil(abs(delta) / maxStep).toInt()
        if (steps < 1) steps = 1
        if (steps > MAX_ARC_STEPS) steps = MAX_ARC_STEPS
        for (i in 1 until steps) {
            val a = a1 + delta * i / steps
            out.add(VecPoint((cx + r * cos(a)).toFloat(), (cy + r * sin(a)).toFloat()))
        }
    }

    private fun polygonToPath(points: List<VecPoint>): VecPath {
        val clean = dedupe(points)
        if (clean.size < 3) return VecPath(if (clean.isEmpty()) VecPoint(0f, 0f) else clean[0], emptyList(), false)
        val segs = ArrayList<VecSeg>(clean.size - 1)
        for (i in 1 until clean.size) segs.add(VecSeg.Line(clean[i]))
        return VecPath(clean[0], segs, true)
    }

    private fun circle(c: VecPoint, r: Float, err: Float): VecPath {
        val pts = ArrayList<VecPoint>(MAX_ARC_STEPS)
        pts.add(VecPoint(c.x + r, c.y))
        appendArc(pts, c.x, c.y, r, 0.0, 2.0 * Math.PI, err)
        return polygonToPath(pts)
    }

    private fun dedupe(points: List<VecPoint>): List<VecPoint> {
        val out = ArrayList<VecPoint>(points.size)
        for (p in points) {
            if (!p.x.isFinite() || !p.y.isFinite()) continue
            if (out.isNotEmpty()) {
                val q = out[out.size - 1]
                if (abs(p.x - q.x) <= EPS && abs(p.y - q.y) <= EPS) continue
            }
            out.add(p)
        }
        if (out.size > 1) {
            val a = out[0]
            val b = out[out.size - 1]
            if (abs(a.x - b.x) <= EPS && abs(a.y - b.y) <= EPS) out.removeAt(out.size - 1)
        }
        return out
    }

    private fun clamp01(v: Float): Float = if (!v.isFinite() || v < 0f) 0f else if (v > 1f) 1f else v
}
