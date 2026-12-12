package com.offlinetracer.vector

import kotlin.math.PI
import kotlin.math.sqrt

object Simplify {

    fun douglasPeucker(points: List<VecPoint>, epsilon: Float): List<VecPoint> {
        val n = points.size
        if (n <= 2 || epsilon <= 0f) return points

        val xs = FloatArray(n)
        val ys = FloatArray(n)
        for (i in 0 until n) {
            val p = points[i]
            xs[i] = p.x
            ys[i] = p.y
        }

        val keep = BooleanArray(n)
        keep[0] = true
        keep[n - 1] = true

        var stack = IntArray(64)
        var sp = 0
        stack[sp++] = 0
        stack[sp++] = n - 1

        val epsSq = epsilon.toDouble() * epsilon.toDouble()

        while (sp > 0) {
            val last = stack[--sp]
            val first = stack[--sp]
            if (last <= first + 1) continue

            val x0 = xs[first].toDouble()
            val y0 = ys[first].toDouble()
            val dx = xs[last] - x0
            val dy = ys[last] - y0
            val lenSq = dx * dx + dy * dy

            var bestIndex = -1
            var bestValue = 0.0
            var split = false

            if (lenSq < 1e-12) {
                for (i in first + 1 until last) {
                    val ex = xs[i] - x0
                    val ey = ys[i] - y0
                    val d = ex * ex + ey * ey
                    if (d > bestValue) {
                        bestValue = d
                        bestIndex = i
                    }
                }
                split = bestIndex >= 0 && bestValue > epsSq
            } else {
                for (i in first + 1 until last) {
                    val cross = (xs[i] - x0) * dy - (ys[i] - y0) * dx
                    val d = cross * cross
                    if (d > bestValue) {
                        bestValue = d
                        bestIndex = i
                    }
                }
                split = bestIndex >= 0 && bestValue > epsSq * lenSq
            }

            if (split) {
                keep[bestIndex] = true
                if (sp + 4 > stack.size) stack = stack.copyOf(stack.size shl 1)
                stack[sp++] = first
                stack[sp++] = bestIndex
                stack[sp++] = bestIndex
                stack[sp++] = last
            }
        }

        val out = ArrayList<VecPoint>(n)
        for (i in 0 until n) if (keep[i]) out.add(points[i])
        return out
    }

    fun removeCollinear(points: List<VecPoint>, tolerance: Float = 0.05f): List<VecPoint> {
        val n = points.size
        if (n <= 2 || tolerance <= 0f) return points

        val out = ArrayList<VecPoint>(n)
        var anchor = points[0]
        out.add(anchor)
        val tolSq = tolerance.toDouble() * tolerance.toDouble()

        for (i in 1 until n - 1) {
            val p = points[i]
            val q = points[i + 1]
            val ax = anchor.x.toDouble()
            val ay = anchor.y.toDouble()
            val dx = q.x - ax
            val dy = q.y - ay
            val lenSq = dx * dx + dy * dy
            val px = p.x - ax
            val py = p.y - ay
            val keep: Boolean
            if (lenSq < 1e-12) {
                keep = px * px + py * py > tolSq
            } else {
                val cross = px * dy - py * dx
                keep = cross * cross > tolSq * lenSq
            }
            if (keep) {
                out.add(p)
                anchor = p
            }
        }
        out.add(points[n - 1])
        return out
    }

    private fun arcLength(xs: DoubleArray, ys: DoubleArray, n: Int, i: Int, j: Int, closed: Boolean): Double {
        val d = if (j < 0) -1 else 1
        val steps = if (j < 0) -j else j
        var sum = 0.0
        var a = i
        for (e in 0 until steps) {
            val b = if (closed) (((a + d) % n) + n) % n else a + d
            val dx = xs[b] - xs[a]
            val dy = ys[b] - ys[a]
            sum += sqrt(dx * dx + dy * dy)
            a = b
        }
        return sum
    }

    fun detectCorners(
        points: List<VecPoint>,
        thresholdDegrees: Float = 100f,
        window: Int = 3,
        closed: Boolean = false,
        windows: IntArray? = null,
        confirm: ((Int) -> Boolean)? = null,
    ): IntArray {
        val n = points.size
        if (n < 3) return IntArray(0)

        val base = if (window < 1) 1 else window
        val maxW = n / 3
        val ks = IntArray(n)
        for (i in 0 until n) {
            var k = if (windows == null) base else if (windows[i] < 1) 1 else windows[i]
            if (closed && k > maxW) k = if (maxW < 1) 1 else maxW
            ks[i] = k
        }

        val xs = DoubleArray(n)
        val ys = DoubleArray(n)
        for (i in 0 until n) {
            val p = points[i]
            xs[i] = p.x.toDouble()
            ys[i] = p.y.toDouble()
        }

        val cosThreshold = StrictMath.cos(thresholdDegrees.toDouble() * PI / 180.0)
        val score = DoubleArray(n) { NOT_A_CORNER }

        val lo = if (closed) 0 else 1
        val hi = if (closed) n - 1 else n - 2
        for (i in lo..hi) {
            val w = ks[i]
            val ib = arm(xs, ys, n, i, 1, w, closed, indexAt(i, -w, n, closed))
            val ia = arm(xs, ys, n, i, -1, w, closed, ib)
            if (ia == ib) continue
            val ax = xs[ia] - xs[i]
            val ay = ys[ia] - ys[i]
            val bx = xs[ib] - xs[i]
            val by = ys[ib] - ys[i]
            val la = sqrt(ax * ax + ay * ay)
            val lb = sqrt(bx * bx + by * by)
            if (la < 1e-9 || lb < 1e-9) continue
            val c = (ax * bx + ay * by) / (la * lb)
            if (c > cosThreshold) score[i] = c
        }
        if (confirm != null) {
            for (i in 0 until n) if (score[i] != NOT_A_CORNER && !confirm(i)) score[i] = NOT_A_CORNER
        }

        val picked = IntArray(n)
        var m = 0
        for (i in 0 until n) {
            val s = score[i]
            if (s == NOT_A_CORNER) continue
            val w = ks[i]
            val reach = base * (if (windows == null) base else if (windows[i] < 1) 1 else windows[i])
            var best = true
            for (d in -(w - 1)..(w - 1)) {
                if (d == 0) continue
                var j = i + d
                if (closed) {
                    j = ((j % n) + n) % n
                } else if (j < 0 || j >= n) {
                    continue
                }
                val sj = score[j]
                if (sj > s && (confirm == null || arcLength(xs, ys, n, i, d, closed) < reach.toDouble())) {
                    best = false
                    break
                }
            }
            if (best) picked[m++] = i
        }
        return picked.copyOf(m)
    }

    fun splitAtCorners(points: List<VecPoint>, corners: IntArray): List<List<VecPoint>> {
        val n = points.size
        if (n == 0) return emptyList()
        if (n < 2 || corners.isEmpty()) return listOf(points)

        val sorted = corners.copyOf()
        sorted.sort()

        val bounds = IntArray(sorted.size + 2)
        var m = 0
        bounds[m++] = 0
        for (c in sorted) {
            if (c > 0 && c < n - 1 && c != bounds[m - 1]) bounds[m++] = c
        }
        if (bounds[m - 1] != n - 1) bounds[m++] = n - 1

        val out = ArrayList<List<VecPoint>>(m - 1)
        for (i in 0 until m - 1) {
            val a = bounds[i]
            val b = bounds[i + 1]
            if (b <= a) continue
            out.add(ArrayList(points.subList(a, b + 1)))
        }
        return if (out.isEmpty()) listOf(points) else out
    }

    fun resample(points: List<VecPoint>, spacing: Float): List<VecPoint> {
        val n = points.size
        if (n < 2) return points
        val step = (if (spacing < MIN_SPACING) MIN_SPACING else spacing).toDouble()

        val out = ArrayList<VecPoint>(n)
        val first = points[0]
        out.add(first)

        var cx = first.x.toDouble()
        var cy = first.y.toDouble()
        var remaining = step
        var i = 1
        while (i < n) {
            val tx = points[i].x.toDouble()
            val ty = points[i].y.toDouble()
            val dx = tx - cx
            val dy = ty - cy
            val d = sqrt(dx * dx + dy * dy)
            if (d < 1e-12) {
                i++
                continue
            }
            if (d >= remaining) {
                val t = remaining / d
                cx += dx * t
                cy += dy * t
                out.add(VecPoint(cx.toFloat(), cy.toFloat()))
                remaining = step
            } else {
                remaining -= d
                cx = tx
                cy = ty
                i++
            }
        }

        val last = points[n - 1]
        val tail = out[out.size - 1]
        if (tail.x != last.x || tail.y != last.y) out.add(last)
        return out
    }

    private fun indexAt(i: Int, d: Int, n: Int, closed: Boolean): Int =
        if (closed) (((i + d) % n) + n) % n
        else if (i + d < 0) 0 else if (i + d > n - 1) n - 1 else i + d

    private fun arm(
        xs: DoubleArray, ys: DoubleArray, n: Int,
        i: Int, dir: Int, w: Int, closed: Boolean, stop: Int,
    ): Int {
        var j = indexAt(i, dir * w, n, closed)
        for (e in 1..w) {
            val dx = xs[j] - xs[i]
            val dy = ys[j] - ys[i]
            if (dx * dx + dy * dy >= MIN_ARM_SQ) break
            val next = indexAt(i, dir * (w + e), n, closed)
            if (next == stop || next == i || next == j) break
            j = next
        }
        return j
    }

    private const val MIN_ARM_SQ = 1.0

    private const val NOT_A_CORNER = -2.0

    private const val MIN_SPACING = 0.01f
}
