package com.offlinetracer.vector

import com.offlinetracer.imaging.GrayF
import com.offlinetracer.imaging.Mask
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sqrt

object Vectorize {

    enum class VectorMode { CENTERLINE, OUTLINE }

    data class VectorizeParams(
        val mode: VectorMode = VectorMode.CENTERLINE,
        val simplifyEpsilon: Float = 1.0f,
        val fitError: Float = 1.6f,
        val cornerThresholdDegrees: Float = 135f,
        val smoothIterations: Int = 1,
        val minPathLength: Float = 3f,
        val strokeWidth: Float = 1.6f,
        val modulateWidth: Boolean = false,
        val widthScale: Float = 1f,
        val minWidth: Float = 0.4f,
        val maxWidth: Float = 12f,
        val fillRegions: Boolean = false,
        val chainStrokes: Boolean = true,
        val chainMaxTurnDegrees: Float = 55f,
        val chainTangentSpan: Float = 6f,
        val chainPruneBranch: Float = 0f,
        val chainMaxNodeDegree: Int = 4,
    )

    private const val COLLINEAR_TOLERANCE = 0.05f

    private const val MAX_SMOOTH_ITERATIONS = 8

    private const val DEFAULT_STROKE = 0xFF000000.toInt()

    class EdgeField(val gray: GrayF, val band: Mask)

    private const val PLACE_SPAN = 2

    private const val PLACE_STEP = 0.5

    private const val PLACE_STEPS = 16

    private const val PLACE_MIN_BAND = 2.5

    private const val PLACE_MIN_CONTRAST = 0.04

    private const val PLACE_ASYM_LO = 0.5

    private const val PLACE_ASYM_HI = 0.9

    private const val PLACE_BORDER = 0.25

    private const val PLACE_LIGHT = 3.0

    private const val PLACE_PAST = 1.0

    private const val PLACE_BEFORE = 1.5

    private const val PIXEL_CENTRE = 0.5

    private fun bandReach(band: Mask, x: Double, y: Double, ux: Double, uy: Double): Double {
        for (k in 1..PLACE_STEPS) {
            val t = k * PLACE_STEP
            val px = floor(x + ux * t + 0.5).toInt()
            val py = floor(y + uy * t + 0.5).toInt()
            if (px < 0 || py < 0 || px >= band.width || py >= band.height) return t
            if (!band[px, py]) return t
        }
        return PLACE_STEPS * PLACE_STEP
    }

    private fun grayAt(gray: GrayF, x: Double, y: Double): Double {
        val x0 = floor(x)
        val y0 = floor(y)
        val tx = x - x0
        val ty = y - y0
        val ix = x0.toInt()
        val iy = y0.toInt()
        val v00 = gray.clamped(ix, iy).toDouble()
        val v10 = gray.clamped(ix + 1, iy).toDouble()
        val v01 = gray.clamped(ix, iy + 1).toDouble()
        val v11 = gray.clamped(ix + 1, iy + 1).toDouble()
        val a = v00 + (v10 - v00) * tx
        val b = v01 + (v11 - v01) * tx
        return a + (b - a) * ty
    }

    private fun edgeOffset(gray: GrayF, x: Double, y: Double, ux: Double, uy: Double, reach: Double, mid: Double): Double {
        var prev = grayAt(gray, x, y)
        if (prev < mid) {
            var k = 1
            while (k * PLACE_STEP <= reach + PLACE_PAST) {
                val t = k * PLACE_STEP
                val v = grayAt(gray, x + ux * t, y + uy * t)
                if (v >= mid) {
                    val at = t - PLACE_STEP + (PLACE_STEP * (mid - prev)) / (v - prev)
                    return if (at >= reach - PLACE_BEFORE) at else reach - PLACE_BORDER
                }
                prev = v
                k++
            }
        }
        return reach - PLACE_BORDER
    }

    fun placeOnEdges(points: List<VecPoint>, closed: Boolean, field: EdgeField): List<VecPoint> {
        val n = points.size
        if (n < 2) return points
        val shift = DoubleArray(n)
        val nx = DoubleArray(n)
        val ny = DoubleArray(n)
        val cap = PLACE_STEPS * PLACE_STEP
        for (i in 0 until n) {
            val p = points[i]
            val a = if (closed) points[(i - PLACE_SPAN + n) % n] else points[maxOf(0, i - PLACE_SPAN)]
            val b = if (closed) points[(i + PLACE_SPAN) % n] else points[minOf(n - 1, i + PLACE_SPAN)]
            val tx = b.x.toDouble() - a.x
            val ty = b.y.toDouble() - a.y
            val tl = sqrt(tx * tx + ty * ty)
            if (tl < 1e-6) continue
            val ux = -ty / tl
            val uy = tx / tl
            nx[i] = ux
            ny[i] = uy
            val x = p.x.toDouble()
            val y = p.y.toDouble()
            val dp = bandReach(field.band, x, y, ux, uy)
            val dm = bandReach(field.band, x, y, -ux, -uy)
            if (!(dp + dm > PLACE_MIN_BAND) || dp >= cap || dm >= cap) continue
            val ip = grayAt(field.gray, x + ux * (dp + 1), y + uy * (dp + 1))
            val im = grayAt(field.gray, x - ux * (dm + 1), y - uy * (dm + 1))
            val i0 = grayAt(field.gray, x, y)
            val contrast = maxOf(ip, im) - i0
            if (!(contrast > PLACE_MIN_CONTRAST)) continue
            var f = (abs(ip - im) / contrast - PLACE_ASYM_LO) / (PLACE_ASYM_HI - PLACE_ASYM_LO)
            if (!(f > 0)) continue
            if (f > 1) f = 1.0
            shift[i] = if (ip > im) {
                f * edgeOffset(field.gray, x, y, ux, uy, dp, (grayAt(field.gray, x + ux * (dp + PLACE_LIGHT), y + uy * (dp + PLACE_LIGHT)) + im) / 2)
            } else {
                -f * edgeOffset(field.gray, x, y, -ux, -uy, dm, (grayAt(field.gray, x - ux * (dm + PLACE_LIGHT), y - uy * (dm + PLACE_LIGHT)) + ip) / 2)
            }
        }
        val out = ArrayList<VecPoint>(n)
        for (i in 0 until n) {
            var sum = 0.0
            for (k in -PLACE_SPAN..PLACE_SPAN) {
                val j = if (closed) (((i + k) % n) + n) % n else maxOf(0, minOf(n - 1, i + k))
                sum += shift[j]
            }
            val s = sum / (2 * PLACE_SPAN + 1)
            val p = points[i]
            out.add(if (s == 0.0) p else VecPoint((p.x + nx[i] * s).toFloat(), (p.y + ny[i] * s).toFloat()))
        }
        return out
    }

    private fun centred(points: List<VecPoint>): List<VecPoint> =
        points.map { VecPoint((it.x + PIXEL_CENTRE).toFloat(), (it.y + PIXEL_CENTRE).toFloat()) }

    private fun onCracks(points: List<VecPoint>): List<VecPoint> {
        val n = points.size
        val out = ArrayList<VecPoint>(n)
        for (i in 0 until n) {
            val p = points[i]
            val a = points[(i - 1 + n) % n]
            val b = points[(i + 1) % n]
            val tx = b.x.toDouble() - a.x
            val ty = b.y.toDouble() - a.y
            val tl = sqrt(tx * tx + ty * ty)
            var x = p.x + PIXEL_CENTRE
            var y = p.y + PIXEL_CENTRE
            if (tl >= 1e-6) {
                x += (ty / tl) * PIXEL_CENTRE
                y -= (tx / tl) * PIXEL_CENTRE
            }
            out.add(VecPoint(x.toFloat(), y.toFloat()))
        }
        return out
    }

    fun run(
        mask: Mask,
        params: VectorizeParams,
        distanceTransform: GrayF? = null,
        dropped: IntArray? = null,
        edges: EdgeField? = null,
    ): List<VecShape> {
        val out = ArrayList<VecShape>()
        val dt = distanceTransform

        if (params.mode == VectorMode.OUTLINE) {
            val contours = if (params.fillRegions) {
                ContourTrace.traceOuterOnly(mask)
            } else {
                ContourTrace.trace(mask)
            }
            var holeIndex = 0
            var lastLabel = Int.MIN_VALUE
            for (c in orderByRegion(contours)) {
                if (c.label != lastLabel) {
                    lastLabel = c.label
                    holeIndex = 0
                }
                val id = if (c.isHole) "r${c.label}h${holeIndex++}" else "r${c.label}"
                val shapes = build(c.points, onCracks(c.points), true, params, null, id, params.fillRegions)
                if (shapes != null) out.addAll(shapes) else if (dropped != null) dropped[0]++
            }
        } else {
            var lines = SkeletonTrace.trace(mask)
            if (params.chainStrokes) {
                lines = SkeletonTrace.chain(
                    lines,
                    SkeletonTrace.ChainParams(
                        maxTurnDegrees = params.chainMaxTurnDegrees,
                        tangentSpan = params.chainTangentSpan,
                        minBranchLength = params.chainPruneBranch,
                        maxNodeDegree = params.chainMaxNodeDegree,
                    ),
                )
            }
            var index = 0
            for (l in lines) {
                val placed = if (edges == null) l.points else placeOnEdges(l.points, l.closed, edges)
                val shapes = build(l.points, centred(placed), l.closed, params, dt, "p$index", false)
                index++
                if (shapes != null) out.addAll(shapes) else if (dropped != null) dropped[0]++
            }
        }
        return out
    }

    private fun orderByRegion(contours: List<ContourTrace.Contour>): List<ContourTrace.Contour> {
        val n = contours.size
        if (n < 2) return contours
        val holesByLabel = HashMap<Int, MutableList<Int>>()
        for (i in 0 until n) {
            val c = contours[i]
            if (c.isHole) holesByLabel.getOrPut(c.label) { ArrayList() }.add(i)
        }
        val out = ArrayList<ContourTrace.Contour>(n)
        val taken = BooleanArray(n)
        for (i in 0 until n) {
            val c = contours[i]
            if (c.isHole) continue
            out.add(c)
            taken[i] = true
            val holes = holesByLabel[c.label] ?: continue
            for (j in holes) {
                if (taken[j]) continue
                out.add(contours[j])
                taken[j] = true
            }
        }
        for (i in 0 until n) if (!taken[i]) out.add(contours[i])
        return out
    }

    private fun build(
        source: List<VecPoint>,
        placed: List<VecPoint>,
        closed: Boolean,
        params: VectorizeParams,
        dt: GrayF?,
        id: String,
        filled: Boolean,
    ): List<VecShape>? {
        if (source.size < 2) return null
        if (params.minPathLength.isFinite() && params.minPathLength > 0f &&
            polylineLength(source, closed) < params.minPathLength
        ) {
            return null
        }

        var pts: List<VecPoint> = placed

        val iterations = when {
            params.smoothIterations < 0 -> 0
            params.smoothIterations > MAX_SMOOTH_ITERATIONS -> MAX_SMOOTH_ITERATIONS
            else -> params.smoothIterations
        }
        if (iterations > 0 && pts.size >= 3) pts = Smooth.chaikin(pts, iterations, closed)
        if (pts.size < 2) return null

        val dense = pts
        pts = Simplify.removeCollinear(pts, COLLINEAR_TOLERANCE)
        val epsilon = params.simplifyEpsilon
        if (epsilon > 0f && epsilon.isFinite() && pts.size > 2) {
            pts = Simplify.douglasPeucker(pts, epsilon)
        }
        if (pts.size < 2) return null

        val error = if (params.fitError > 0f && params.fitError.isFinite()) params.fitError else 1.6f
        val scale = params.widthScale.toDouble()
        val lo = params.minWidth.toDouble()
        val hi = params.maxWidth.toDouble()
        val widthAt: ((Double, Double) -> Double)? = if (dt == null) {
            null
        } else {
            { x: Double, y: Double ->
                var w = 2.0 * dt[floor(x).toInt().coerceIn(0, dt.width - 1), floor(y).toInt().coerceIn(0, dt.height - 1)] * scale
                if (!(w >= lo)) w = lo
                if (w > hi) w = hi
                w
            }
        }
        val fitted = BezierFit.fitPath(pts, error, closed && pts.size >= 3, params.cornerThresholdDegrees, widthAt, true, widthAt == null, dense)
        if (fitted.segments.isEmpty()) return null
        val path = fitted.copy(id = id, strokeWidths = null)

        val strokeWidth = if (params.strokeWidth.isFinite() && params.strokeWidth > 0f) {
            params.strokeWidth
        } else {
            1f
        }
        val fillStyle = VecStyle(
            stroke = null,
            strokeWidth = strokeWidth,
            fill = DEFAULT_STROKE,
            fillRule = FillRule.NONZERO,
            cap = LineCap.ROUND,
            join = LineJoin.ROUND,
            miterLimit = 4f,
            opacity = 1f,
        )
        if (filled) return listOf(VecShape(path, fillStyle))
        val lineStyle = VecStyle(
            stroke = DEFAULT_STROKE,
            strokeWidth = strokeWidth,
            fill = null,
            fillRule = FillRule.EVENODD,
            cap = LineCap.ROUND,
            join = LineJoin.ROUND,
            miterLimit = 4f,
            opacity = 1f,
        )
        if (!params.modulateWidth || widthAt == null) return listOf(VecShape(path, lineStyle))
        val rings = StrokeStyle.penOutline(
            path,
            widthAt,
            1f,
            params.minWidth,
            params.maxWidth,
            params.cornerThresholdDegrees,
        )
        if (rings.isEmpty() || rings[0].segments.isEmpty()) return listOf(VecShape(path, lineStyle))
        return rings.map { VecShape(it, fillStyle) }
    }

    private fun polylineLength(points: List<VecPoint>, closed: Boolean): Double {
        var total = 0.0
        for (i in 1 until points.size) {
            val dx = points[i].x.toDouble() - points[i - 1].x
            val dy = points[i].y.toDouble() - points[i - 1].y
            total += sqrt(dx * dx + dy * dy)
        }
        if (closed && points.size > 1) {
            val dx = points[0].x.toDouble() - points[points.size - 1].x
            val dy = points[0].y.toDouble() - points[points.size - 1].y
            total += sqrt(dx * dx + dy * dy)
        }
        return total
    }
}

typealias VectorMode = Vectorize.VectorMode
typealias VectorizeParams = Vectorize.VectorizeParams
