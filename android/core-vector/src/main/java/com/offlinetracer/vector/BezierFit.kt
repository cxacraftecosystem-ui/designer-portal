package com.offlinetracer.vector

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sqrt

object BezierFit {

    private const val DUP_EPS = 1e-7

    private const val NEWTON_ITERATIONS = 4


    private const val MAX_ALPHA_RATIO = 10.0

    fun fit(points: List<VecPoint>, error: Float, maxDepth: Int = 24): List<VecSeg.Cubic> =
        fitInternal(points, error, maxDepth, null)

    private const val CONTOUR_WIDTH = 2.0

    private const val EPS_FLOOR = 0.5

    private const val EPS_PER_WIDTH = 0.15

    private const val WINDOW_PER_WIDTH = 0.6

    private const val MIN_WINDOW = 3

    private const val MAX_DEPTH = 24

    private const val JOIN_EPS = 1e-9

    private class Piece(
        @JvmField val first: Int,
        @JvmField val last: Int,
        @JvmField val t1x: Double,
        @JvmField val t1y: Double,
        @JvmField val t2x: Double,
        @JvmField val t2y: Double,
        @JvmField val b: DoubleArray,
    )

    fun fitPath(
        points: List<VecPoint>,
        error: Float,
        closed: Boolean,
        cornerThresholdDegrees: Float = 135f,
        widthAt: ((Double, Double) -> Double)? = null,
        floorFromError: Boolean = true,
        widthWindows: Boolean = true,
        dense: List<VecPoint>? = null,
    ): VecPath {
        val clean = dedupe(points, closed)
        if (clean.isEmpty()) return VecPath(VecPoint(0f, 0f), emptyList(), closed)
        if (clean.size == 1) return VecPath(clean[0], emptyList(), closed)
        if (clean.size == 2) {
            return VecPath(clean[0], fit(clean, error), false)
        }

        val n = clean.size
        val widths = DoubleArray(n + 1)
        val windows = IntArray(n)
        for (i in 0 until n) {
            val w = if (widthAt == null) CONTOUR_WIDTH else widthAt(clean[i].x.toDouble(), clean[i].y.toDouble())
            widths[i] = if (w > 0.0 && w.isFinite()) w else 0.0
            val k = floor(WINDOW_PER_WIDTH * widths[i] + 0.5).toInt()
            windows[i] = if (widthWindows && k > MIN_WINDOW) k else MIN_WINDOW
        }
        val floorEps = if (floorFromError && error > 0f && error.isFinite()) error.toDouble() else 0.0
        val candidates = Simplify.detectCorners(clean, cornerThresholdDegrees, MIN_WINDOW, closed, windows)
        val corners = normaliseCorners(
            if (dense == null) candidates else confirmCorners(candidates, clean, dense, widths, closed, cornerThresholdDegrees),
            n,
            closed,
        )

        if (!closed) {
            val segs = ArrayList<VecSeg>(n)
            var from = 0
            for (c in corners) {
                if (c <= from || c >= n - 1) continue
                emitPieces(segs, fitRun(clean, widths, from, c, floorEps, null), false)
                from = c
            }
            emitPieces(segs, fitRun(clean, widths, from, n - 1, floorEps, null), false)
            return VecPath(clean[0], segs, false)
        }

        if (corners.isEmpty()) {
            val run = ArrayList<VecPoint>(n + 1)
            run.addAll(clean)
            run.add(clean[0])
            widths[n] = widths[0]
            val t = seamTangent(clean)
            val segs = ArrayList<VecSeg>(n)
            emitPieces(segs, fitRun(run, widths, 0, n, floorEps, doubleArrayOf(t[0], t[1], -t[0], -t[1])), true)
            return VecPath(clean[0], segs, true)
        }

        val pivot = corners[0]
        val rotated = ArrayList<VecPoint>(n + 1)
        val rotatedWidths = DoubleArray(n + 1)
        for (i in 0 until n) {
            rotated.add(clean[(pivot + i) % n])
            rotatedWidths[i] = widths[(pivot + i) % n]
        }
        rotated.add(clean[pivot])
        rotatedWidths[n] = widths[pivot]

        val segs = ArrayList<VecSeg>(n)
        var from = 0
        for (k in 1 until corners.size) {
            val c = corners[k] - pivot
            if (c <= from || c >= n) continue
            emitPieces(segs, fitRun(rotated, rotatedWidths, from, c, floorEps, null), false)
            from = c
        }
        emitPieces(segs, fitRun(rotated, rotatedWidths, from, n, floorEps, null), false)
        return VecPath(rotated[0], segs, true)
    }

    fun curveReport(shapes: List<VecShape>): String? {
        val paths = shapes.size
        if (paths == 0) return null
        var nodes = 0L
        for (s in shapes) nodes += 1L + s.path.segments.size
        val tenths = (20L * nodes + paths) / (2L * paths)
        val whole = tenths / 10L
        return "Fitted $paths ${if (paths == 1) "path" else "paths"} with $nodes nodes, " +
            "$whole.${tenths - whole * 10L} nodes per path."
    }

    private fun fitRun(
        points: List<VecPoint>,
        widths: DoubleArray,
        from: Int,
        to: Int,
        floorEps: Double,
        override: DoubleArray?,
    ): MutableList<Piece> {
        var sum = 0.0
        for (i in from..to) sum += widths[i]
        val w = sum / (to - from + 1)
        val eps = maxOf(EPS_FLOOR, maxOf(EPS_PER_WIDTH * w, floorEps))
        val err2 = eps * eps
        val poly = toPoly(points.subList(from, to + 1))
        val pieces = fitPieces(poly, err2, override)
        mergePieces(poly, pieces, err2)
        for (j in 1 until pieces.size) alignJoin(pieces[j - 1].b, pieces[j].b)
        return pieces
    }

    private fun emitPieces(into: MutableList<VecSeg>, pieces: List<Piece>, seam: Boolean) {
        if (seam && pieces.isNotEmpty()) alignJoin(pieces[pieces.size - 1].b, pieces[0].b)
        val cubics = ArrayList<VecSeg.Cubic>(pieces.size)
        for (p in pieces) {
            val b = p.b
            emit(cubics, b[2], b[3], b[4], b[5], b[6], b[7])
        }
        into.addAll(cubics)
    }

    private fun alignJoin(a: DoubleArray, b: DoubleArray) {
        val px = a[6]
        val py = a[7]
        val ax = px - a[4]
        val ay = py - a[5]
        val bx = b[2] - px
        val by = b[3] - py
        val la = sqrt(ax * ax + ay * ay)
        val lb = sqrt(bx * bx + by * by)
        if (la < JOIN_EPS || lb < JOIN_EPS) return
        var tx = ax / la + bx / lb
        var ty = ay / la + by / lb
        val lt = sqrt(tx * tx + ty * ty)
        if (lt < JOIN_EPS) return
        tx /= lt
        ty /= lt
        a[4] = px - tx * la
        a[5] = py - ty * la
        b[2] = px + tx * lb
        b[3] = py + ty * lb
    }

    private fun fitPieces(poly: Poly, err2: Double, override: DoubleArray?): MutableList<Piece> {
        val n = poly.n
        val out = ArrayList<Piece>(16)
        if (n < 2) return out
        val xs = poly.xs
        val ys = poly.ys

        val t1x: Double
        val t1y: Double
        val t2x: Double
        val t2y: Double
        if (override != null && override.size >= 4) {
            t1x = override[0]; t1y = override[1]
            t2x = override[2]; t2y = override[3]
        } else {
            val tan = DoubleArray(4)
            val third = n > 2
            endpointTangent(
                xs[0], ys[0], xs[1], ys[1],
                if (third) xs[2] else 0.0, if (third) ys[2] else 0.0, third, tan, 0,
            )
            endpointTangent(
                xs[n - 1], ys[n - 1], xs[n - 2], ys[n - 2],
                if (third) xs[n - 3] else 0.0, if (third) ys[n - 3] else 0.0, third, tan, 2,
            )
            t1x = tan[0]; t1y = tan[1]
            t2x = tan[2]; t2y = tan[3]
        }

        val stack = ArrayList<Task>(16)
        stack.add(Task(0, n - 1, t1x, t1y, t2x, t2y, 0))
        val splitOut = IntArray(1)

        while (stack.isNotEmpty()) {
            val task = stack.removeAt(stack.size - 1)
            val first = task.first
            val last = task.last
            val count = last - first + 1

            if (count < 2) continue

            if (count == 2) {
                val dist = distance(xs[first], ys[first], xs[last], ys[last]) / 3.0
                out.add(
                    Piece(
                        first, last, task.t1x, task.t1y, task.t2x, task.t2y,
                        doubleArrayOf(
                            xs[first], ys[first],
                            xs[first] + task.t1x * dist, ys[first] + task.t1y * dist,
                            xs[last] + task.t2x * dist, ys[last] + task.t2y * dist,
                            xs[last], ys[last],
                        ),
                    )
                )
                continue
            }

            val u = chordLengthParameterize(xs, ys, first, last)
            var bez = generateBezier(xs, ys, first, last, u, task.t1x, task.t1y, task.t2x, task.t2y)
            var maxErr = computeMaxError(xs, ys, first, last, bez, u, splitOut, true)

            if (maxErr > err2) {
                var previousErr = maxErr
                for (i in 0 until NEWTON_ITERATIONS) {
                    reparameterize(xs, ys, first, last, u, bez)
                    bez = generateBezier(xs, ys, first, last, u, task.t1x, task.t1y, task.t2x, task.t2y)
                    maxErr = computeMaxError(xs, ys, first, last, bez, u, splitOut, true)
                    if (maxErr <= err2) break
                    if (maxErr >= previousErr) break
                    previousErr = maxErr
                }
            }
            if (maxErr <= err2) {
                out.add(Piece(first, last, task.t1x, task.t1y, task.t2x, task.t2y, bez))
                continue
            }

            if (task.depth >= MAX_DEPTH) {
                for (i in first until last) {
                    val ax = xs[i]; val ay = ys[i]
                    val bx = xs[i + 1]; val by = ys[i + 1]
                    var tx = bx - ax
                    var ty = by - ay
                    val tl = sqrt(tx * tx + ty * ty)
                    if (tl < DUP_EPS) {
                        tx = 1.0
                        ty = 0.0
                    } else {
                        tx /= tl
                        ty /= tl
                    }
                    out.add(
                        Piece(
                            i, i + 1, tx, ty, -tx, -ty,
                            doubleArrayOf(
                                ax, ay,
                                ax + (bx - ax) / 3.0, ay + (by - ay) / 3.0,
                                ax + (bx - ax) * 2.0 / 3.0, ay + (by - ay) * 2.0 / 3.0,
                                bx, by,
                            ),
                        )
                    )
                }
                continue
            }

            var split = splitOut[0]
            if (split <= first) split = first + 1
            if (split >= last) split = last - 1

            var cx = xs[split - 1] - xs[split + 1]
            var cy = ys[split - 1] - ys[split + 1]
            var clen = sqrt(cx * cx + cy * cy)
            if (clen < DUP_EPS) {
                cx = xs[split] - xs[split - 1]
                cy = ys[split] - ys[split - 1]
                clen = sqrt(cx * cx + cy * cy)
                if (clen < DUP_EPS) { cx = 1.0; cy = 0.0; clen = 1.0 }
            }
            cx /= clen; cy /= clen

            stack.add(Task(split, last, -cx, -cy, task.t2x, task.t2y, task.depth + 1))
            stack.add(Task(first, split, task.t1x, task.t1y, cx, cy, task.depth + 1))
        }
        return out
    }

    private fun mergePieces(poly: Poly, pieces: MutableList<Piece>, err2: Double) {
        val xs = poly.xs
        val ys = poly.ys
        val splitOut = IntArray(1)
        var i = 0
        while (i < pieces.size - 1) {
            val a = pieces[i]
            val c = pieces[i + 1]
            val first = a.first
            val last = c.last
            val u = chordLengthParameterize(xs, ys, first, last)
            var bez = generateBezier(xs, ys, first, last, u, a.t1x, a.t1y, c.t2x, c.t2y)
            var maxErr = computeMaxError(xs, ys, first, last, bez, u, splitOut, true)
            if (maxErr > err2) {
                var previousErr = maxErr
                for (k in 0 until NEWTON_ITERATIONS) {
                    reparameterize(xs, ys, first, last, u, bez)
                    bez = generateBezier(xs, ys, first, last, u, a.t1x, a.t1y, c.t2x, c.t2y)
                    maxErr = computeMaxError(xs, ys, first, last, bez, u, splitOut, true)
                    if (maxErr <= err2) break
                    if (maxErr >= previousErr) break
                    previousErr = maxErr
                }
            }
            if (maxErr <= err2) {
                pieces[i] = Piece(first, last, a.t1x, a.t1y, c.t2x, c.t2y, bez)
                pieces.removeAt(i + 1)
            } else {
                i++
            }
        }
    }

    private class Poly(@JvmField val xs: DoubleArray, @JvmField val ys: DoubleArray, @JvmField val n: Int)

    private class Task(
        @JvmField val first: Int,
        @JvmField val last: Int,
        @JvmField val t1x: Double,
        @JvmField val t1y: Double,
        @JvmField val t2x: Double,
        @JvmField val t2y: Double,
        @JvmField val depth: Int,
    )

    private fun fitInternal(
        points: List<VecPoint>,
        error: Float,
        maxDepth: Int,
        overrideTangents: DoubleArray?,
    ): List<VecSeg.Cubic> {
        val poly = toPoly(points)
        val n = poly.n
        if (n < 2) return emptyList()
        val xs = poly.xs
        val ys = poly.ys

        var t1x: Double
        var t1y: Double
        var t2x: Double
        var t2y: Double
        if (overrideTangents != null && overrideTangents.size >= 4) {
            t1x = overrideTangents[0]; t1y = overrideTangents[1]
            t2x = overrideTangents[2]; t2y = overrideTangents[3]
        } else {
            val tan = DoubleArray(4)
            val third = n > 2
            endpointTangent(
                xs[0], ys[0], xs[1], ys[1],
                if (third) xs[2] else 0.0, if (third) ys[2] else 0.0, third, tan, 0,
            )
            endpointTangent(
                xs[n - 1], ys[n - 1], xs[n - 2], ys[n - 2],
                if (third) xs[n - 3] else 0.0, if (third) ys[n - 3] else 0.0, third, tan, 2,
            )
            t1x = tan[0]; t1y = tan[1]
            t2x = tan[2]; t2y = tan[3]
        }

        val err = if (error > 0f && error.isFinite()) error.toDouble() else 1e-9
        val cap = if (maxDepth < 0) 0 else if (maxDepth > 64) 64 else maxDepth

        val out = ArrayList<VecSeg.Cubic>(16)
        val stack = ArrayList<Task>(16)
        stack.add(Task(0, n - 1, t1x, t1y, t2x, t2y, 0))
        val splitOut = IntArray(1)

        while (stack.isNotEmpty()) {
            val task = stack.removeAt(stack.size - 1)
            val first = task.first
            val last = task.last
            val count = last - first + 1

            if (count < 2) continue

            if (count == 2) {
                val dist = distance(xs[first], ys[first], xs[last], ys[last]) / 3.0
                emit(
                    out,
                    xs[first] + task.t1x * dist, ys[first] + task.t1y * dist,
                    xs[last] + task.t2x * dist, ys[last] + task.t2y * dist,
                    xs[last], ys[last],
                )
                continue
            }

            val u = chordLengthParameterize(xs, ys, first, last)
            var bez = generateBezier(xs, ys, first, last, u, task.t1x, task.t1y, task.t2x, task.t2y)
            var maxErr = computeMaxError(xs, ys, first, last, bez, u, splitOut, false)

            if (maxErr < err) {
                emit(out, bez[2], bez[3], bez[4], bez[5], bez[6], bez[7])
                continue
            }

            var previousErr = maxErr
            for (i in 0 until NEWTON_ITERATIONS) {
                reparameterize(xs, ys, first, last, u, bez)
                bez = generateBezier(xs, ys, first, last, u, task.t1x, task.t1y, task.t2x, task.t2y)
                maxErr = computeMaxError(xs, ys, first, last, bez, u, splitOut, false)
                if (maxErr < err) break
                if (maxErr >= previousErr) break
                previousErr = maxErr
            }
            if (maxErr < err) {
                emit(out, bez[2], bez[3], bez[4], bez[5], bez[6], bez[7])
                continue
            }

            if (task.depth >= cap) {
                for (i in first until last) {
                    val ax = xs[i]; val ay = ys[i]
                    val bx = xs[i + 1]; val by = ys[i + 1]
                    emit(
                        out,
                        ax + (bx - ax) / 3.0, ay + (by - ay) / 3.0,
                        ax + (bx - ax) * 2.0 / 3.0, ay + (by - ay) * 2.0 / 3.0,
                        bx, by,
                    )
                }
                continue
            }

            var split = splitOut[0]
            if (split <= first) split = first + 1
            if (split >= last) split = last - 1

            var cx = xs[split - 1] - xs[split + 1]
            var cy = ys[split - 1] - ys[split + 1]
            var clen = sqrt(cx * cx + cy * cy)
            if (clen < DUP_EPS) {
                cx = xs[split] - xs[split - 1]
                cy = ys[split] - ys[split - 1]
                clen = sqrt(cx * cx + cy * cy)
                if (clen < DUP_EPS) { cx = 1.0; cy = 0.0; clen = 1.0 }
            }
            cx /= clen; cy /= clen

            stack.add(Task(split, last, -cx, -cy, task.t2x, task.t2y, task.depth + 1))
            stack.add(Task(first, split, task.t1x, task.t1y, cx, cy, task.depth + 1))
        }
        return out
    }

    private fun generateBezier(
        xs: DoubleArray, ys: DoubleArray, first: Int, last: Int, u: DoubleArray,
        t1x: Double, t1y: Double, t2x: Double, t2y: Double,
    ): DoubleArray {
        val count = last - first + 1
        val px0 = xs[first]; val py0 = ys[first]
        val px3 = xs[last]; val py3 = ys[last]

        var c00 = 0.0; var c01 = 0.0; var c11 = 0.0
        var xr0 = 0.0; var xr1 = 0.0

        for (i in 0 until count) {
            val ui = u[i]
            val omu = 1.0 - ui
            val b0 = omu * omu * omu
            val b1 = 3.0 * ui * omu * omu
            val b2 = 3.0 * ui * ui * omu
            val b3 = ui * ui * ui

            val a0x = t1x * b1; val a0y = t1y * b1
            val a1x = t2x * b2; val a1y = t2y * b2

            c00 += a0x * a0x + a0y * a0y
            c01 += a0x * a1x + a0y * a1y
            c11 += a1x * a1x + a1y * a1y

            val tmpx = xs[first + i] - (px0 * (b0 + b1) + px3 * (b2 + b3))
            val tmpy = ys[first + i] - (py0 * (b0 + b1) + py3 * (b2 + b3))
            xr0 += a0x * tmpx + a0y * tmpy
            xr1 += a1x * tmpx + a1y * tmpy
        }

        val det = c00 * c11 - c01 * c01
        var alphaL: Double
        var alphaR: Double
        if (abs(det) > 1e-12 * (1.0 + abs(c00 * c11) + abs(c01 * c01))) {
            alphaL = (xr0 * c11 - xr1 * c01) / det
            alphaR = (c00 * xr1 - c01 * xr0) / det
        } else {
            alphaL = Double.NaN
            alphaR = Double.NaN
        }

        var refLen = distance(px0, py0, px3, py3)
        if (refLen < DUP_EPS) {
            var acc = 0.0
            for (i in first until last) acc += distance(xs[i], ys[i], xs[i + 1], ys[i + 1])
            refLen = if (acc > DUP_EPS) acc else 1.0
        }

        val minAlpha = 1e-6 * refLen
        val maxAlpha = MAX_ALPHA_RATIO * refLen
        if (!alphaL.isFinite() || !alphaR.isFinite() ||
            alphaL < minAlpha || alphaR < minAlpha ||
            alphaL > maxAlpha || alphaR > maxAlpha
        ) {
            val d = refLen / 3.0
            alphaL = d
            alphaR = d
        }

        return doubleArrayOf(
            px0, py0,
            px0 + t1x * alphaL, py0 + t1y * alphaL,
            px3 + t2x * alphaR, py3 + t2y * alphaR,
            px3, py3,
        )
    }

    private fun chordLengthParameterize(xs: DoubleArray, ys: DoubleArray, first: Int, last: Int): DoubleArray {
        val count = last - first + 1
        val u = DoubleArray(count)
        for (i in 1 until count) {
            u[i] = u[i - 1] + distance(xs[first + i - 1], ys[first + i - 1], xs[first + i], ys[first + i])
        }
        val total = u[count - 1]
        if (total < DUP_EPS) {
            for (i in 0 until count) u[i] = i.toDouble() / (count - 1).toDouble()
        } else {
            for (i in 1 until count) u[i] /= total
            u[count - 1] = 1.0
        }
        return u
    }

    private fun endpointTangent(
        x0: Double, y0: Double,
        x1: Double, y1: Double,
        x2: Double, y2: Double,
        hasThird: Boolean,
        out: DoubleArray,
        offset: Int,
    ) {
        var cx = x1 - x0
        var cy = y1 - y0
        var clen = sqrt(cx * cx + cy * cy)
        if (clen < DUP_EPS) { cx = 1.0; cy = 0.0; clen = 1.0 }
        cx /= clen
        cy /= clen

        if (hasThird) {
            val hx = (-3.0 * x0 + 4.0 * x1 - x2) * 0.5
            val hy = (-3.0 * y0 + 4.0 * y1 - y2) * 0.5
            val hlen = sqrt(hx * hx + hy * hy)
            if (hlen >= DUP_EPS) {
                val ux = hx / hlen
                val uy = hy / hlen
                if (ux * cx + uy * cy > 0.0) {
                    out[offset] = ux
                    out[offset + 1] = uy
                    return
                }
            }
        }
        out[offset] = cx
        out[offset + 1] = cy
    }

    private fun reparameterize(
        xs: DoubleArray, ys: DoubleArray, first: Int, last: Int, u: DoubleArray, bez: DoubleArray,
    ) {
        val count = last - first + 1
        for (i in 0 until count) {
            u[i] = newtonStep(bez, xs[first + i], ys[first + i], u[i])
        }
        u[0] = 0.0
        u[count - 1] = 1.0
    }

    private fun newtonStep(b: DoubleArray, px: Double, py: Double, u: Double): Double {
        val omu = 1.0 - u
        val b0 = omu * omu * omu
        val b1 = 3.0 * u * omu * omu
        val b2 = 3.0 * u * u * omu
        val b3 = u * u * u
        val qx = b[0] * b0 + b[2] * b1 + b[4] * b2 + b[6] * b3
        val qy = b[1] * b0 + b[3] * b1 + b[5] * b2 + b[7] * b3

        val d0x = 3.0 * (b[2] - b[0]); val d0y = 3.0 * (b[3] - b[1])
        val d1x = 3.0 * (b[4] - b[2]); val d1y = 3.0 * (b[5] - b[3])
        val d2x = 3.0 * (b[6] - b[4]); val d2y = 3.0 * (b[7] - b[5])
        val e0x = 2.0 * (d1x - d0x); val e0y = 2.0 * (d1y - d0y)
        val e1x = 2.0 * (d2x - d1x); val e1y = 2.0 * (d2y - d1y)

        val q1x = d0x * omu * omu + d1x * 2.0 * u * omu + d2x * u * u
        val q1y = d0y * omu * omu + d1y * 2.0 * u * omu + d2y * u * u
        val q2x = e0x * omu + e1x * u
        val q2y = e0y * omu + e1y * u

        val dx = qx - px
        val dy = qy - py
        val numerator = dx * q1x + dy * q1y
        val denominator = q1x * q1x + q1y * q1y + dx * q2x + dy * q2y
        if (abs(denominator) < 1e-12) return u
        val next = u - numerator / denominator
        if (!next.isFinite()) return u
        return if (next < 0.0) 0.0 else if (next > 1.0) 1.0 else next
    }

    private fun computeMaxError(
        xs: DoubleArray, ys: DoubleArray, first: Int, last: Int, b: DoubleArray, u: DoubleArray,
        splitOut: IntArray,
        between: Boolean,
    ): Double {
        var maxDist = 0.0
        splitOut[0] = (first + last) / 2
        for (i in first + 1 until last) {
            val ui = u[i - first]
            val omu = 1.0 - ui
            val b0 = omu * omu * omu
            val b1 = 3.0 * ui * omu * omu
            val b2 = 3.0 * ui * ui * omu
            val b3 = ui * ui * ui
            val qx = b[0] * b0 + b[2] * b1 + b[4] * b2 + b[6] * b3
            val qy = b[1] * b0 + b[3] * b1 + b[5] * b2 + b[7] * b3
            val dx = qx - xs[i]
            val dy = qy - ys[i]
            val d = dx * dx + dy * dy
            if (d > maxDist) {
                maxDist = d
                splitOut[0] = i
            }
        }
        if (between) {
            for (i in first until last) {
                val um = (u[i - first] + u[i + 1 - first]) * 0.5
                val omu = 1.0 - um
                val b0 = omu * omu * omu
                val b1 = 3.0 * um * omu * omu
                val b2 = 3.0 * um * um * omu
                val b3 = um * um * um
                val qx = b[0] * b0 + b[2] * b1 + b[4] * b2 + b[6] * b3
                val qy = b[1] * b0 + b[3] * b1 + b[5] * b2 + b[7] * b3
                val ex = xs[i + 1] - xs[i]
                val ey = ys[i + 1] - ys[i]
                val l2 = ex * ex + ey * ey
                var t = if (l2 > 0.0) ((qx - xs[i]) * ex + (qy - ys[i]) * ey) / l2 else 0.0
                if (t < 0.0) t = 0.0
                if (t > 1.0) t = 1.0
                val dx = qx - (xs[i] + ex * t)
                val dy = qy - (ys[i] + ey * t)
                val d = dx * dx + dy * dy
                if (d > maxDist) {
                    maxDist = d
                    splitOut[0] = if (i + 1 < last) i + 1 else i
                }
            }
        }
        return maxDist
    }

    private fun emit(
        out: MutableList<VecSeg.Cubic>,
        c1x: Double, c1y: Double, c2x: Double, c2y: Double, ex: Double, ey: Double,
    ) {
        out.add(
            VecSeg.Cubic(
                VecPoint(c1x.toFloat(), c1y.toFloat()),
                VecPoint(c2x.toFloat(), c2y.toFloat()),
                VecPoint(ex.toFloat(), ey.toFloat()),
            )
        )
    }

    private fun distance(ax: Double, ay: Double, bx: Double, by: Double): Double {
        val dx = bx - ax
        val dy = by - ay
        return sqrt(dx * dx + dy * dy)
    }

    private fun toPoly(points: List<VecPoint>): Poly {
        val cap = points.size
        val xs = DoubleArray(if (cap > 0) cap else 1)
        val ys = DoubleArray(if (cap > 0) cap else 1)
        var m = 0
        for (i in 0 until cap) {
            val p = points[i]
            val x = p.x.toDouble()
            val y = p.y.toDouble()
            if (!x.isFinite() || !y.isFinite()) continue
            if (m > 0 && abs(x - xs[m - 1]) <= DUP_EPS && abs(y - ys[m - 1]) <= DUP_EPS) continue
            xs[m] = x
            ys[m] = y
            m++
        }
        return Poly(xs, ys, m)
    }

    private fun confirmCorners(
        corners: IntArray,
        clean: List<VecPoint>,
        dense: List<VecPoint>,
        widths: DoubleArray,
        closed: Boolean,
        thresholdDegrees: Float,
    ): IntArray {
        val m = dense.size
        if (corners.isEmpty() || m < 3) return corners
        val cosT = StrictMath.cos(thresholdDegrees.toDouble() * PI / 180.0)
        val out = ArrayList<Int>()
        var from = 0
        for (c in corners) {
            val p = clean[c]
            var at = -1
            for (s in from until m) {
                if (dense[s].x == p.x && dense[s].y == p.y) {
                    at = s
                    break
                }
            }
            if (at < 0) {
                out.add(c)
                continue
            }
            from = at
            val arm = max(MIN_WINDOW, floor(WINDOW_PER_WIDTH * widths[c] + 0.5).toInt()).toDouble()
            val a = armEnd(dense, at, -1, arm, closed)
            val b = armEnd(dense, at, 1, arm, closed)
            val ax = a[0] - p.x
            val ay = a[1] - p.y
            val bx = b[0] - p.x
            val by = b[1] - p.y
            val la = sqrt(ax * ax + ay * ay)
            val lb = sqrt(bx * bx + by * by)
            if (la < 1e-9 || lb < 1e-9 || (ax * bx + ay * by) / (la * lb) > cosT) out.add(c)
        }
        return out.toIntArray()
    }

    private fun armEnd(dense: List<VecPoint>, at: Int, dir: Int, length: Double, closed: Boolean): DoubleArray {
        val m = dense.size
        var acc = 0.0
        var i = at
        for (step in 0 until m - 1) {
            var next = i + dir
            if (closed) {
                next = (next + m) % m
            } else if (next < 0 || next >= m) {
                break
            }
            val ax = dense[i].x.toDouble()
            val ay = dense[i].y.toDouble()
            val dx = dense[next].x.toDouble() - ax
            val dy = dense[next].y.toDouble() - ay
            val seg = sqrt(dx * dx + dy * dy)
            if (acc + seg >= length) {
                val t = if (seg > 0.0) (length - acc) / seg else 0.0
                return doubleArrayOf(ax + dx * t, ay + dy * t)
            }
            acc += seg
            i = next
        }
        return doubleArrayOf(dense[i].x.toDouble(), dense[i].y.toDouble())
    }

    private fun dedupe(points: List<VecPoint>, closed: Boolean): List<VecPoint> {
        val out = ArrayList<VecPoint>(points.size)
        for (p in points) {
            if (!p.x.isFinite() || !p.y.isFinite()) continue
            if (out.isNotEmpty()) {
                val q = out[out.size - 1]
                if (abs(p.x.toDouble() - q.x) <= 1e-6 && abs(p.y.toDouble() - q.y) <= 1e-6) continue
            }
            out.add(p)
        }
        if (closed && out.size > 1) {
            val a = out[0]
            val b = out[out.size - 1]
            if (abs(a.x.toDouble() - b.x) <= 1e-6 && abs(a.y.toDouble() - b.y) <= 1e-6) out.removeAt(out.size - 1)
        }
        return out
    }

    private fun normaliseCorners(corners: IntArray, n: Int, closed: Boolean): IntArray {
        if (corners.isEmpty()) return corners
        val sorted = corners.copyOf()
        sorted.sort()
        val out = IntArray(sorted.size)
        var m = 0
        val lo = if (closed) 0 else 1
        val hi = if (closed) n - 1 else n - 2
        for (c in sorted) {
            if (c < lo || c > hi) continue
            if (m > 0 && out[m - 1] == c) continue
            out[m] = c
            m++
        }
        return if (m == sorted.size) out else out.copyOf(m)
    }

    private fun seamTangent(pts: List<VecPoint>): DoubleArray {
        val n = pts.size
        var ax = pts[0].x.toDouble() - pts[n - 1].x
        var ay = pts[0].y.toDouble() - pts[n - 1].y
        var la = sqrt(ax * ax + ay * ay)
        if (la < DUP_EPS) { ax = 1.0; ay = 0.0; la = 1.0 }
        var bx = pts[1].x.toDouble() - pts[0].x
        var by = pts[1].y.toDouble() - pts[0].y
        var lb = sqrt(bx * bx + by * by)
        if (lb < DUP_EPS) { bx = 1.0; by = 0.0; lb = 1.0 }
        var tx = ax / la + bx / lb
        var ty = ay / la + by / lb
        var lt = sqrt(tx * tx + ty * ty)
        if (lt < DUP_EPS) { tx = bx / lb; ty = by / lb; lt = 1.0 }
        return doubleArrayOf(tx / lt, ty / lt)
    }
}
