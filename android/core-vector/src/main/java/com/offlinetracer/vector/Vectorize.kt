package com.offlinetracer.vector

import com.offlinetracer.imaging.GrayF
import com.offlinetracer.imaging.Mask
import kotlin.math.roundToInt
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

    fun run(
        mask: Mask,
        params: VectorizeParams,
        distanceTransform: GrayF? = null,
        dropped: IntArray? = null,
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
                val shapes = build(c.points, true, params, null, id, params.fillRegions)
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
                val shapes = build(l.points, l.closed, params, dt, "p$index", false)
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

        var pts: List<VecPoint> = source

        val iterations = when {
            params.smoothIterations < 0 -> 0
            params.smoothIterations > MAX_SMOOTH_ITERATIONS -> MAX_SMOOTH_ITERATIONS
            else -> params.smoothIterations
        }
        if (iterations > 0 && pts.size >= 3) pts = Smooth.chaikin(pts, iterations, closed)
        if (pts.size < 2) return null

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
                var w = 2.0 * dt[x.roundToInt().coerceIn(0, dt.width - 1), y.roundToInt().coerceIn(0, dt.height - 1)] * scale
                if (!(w >= lo)) w = lo
                if (w > hi) w = hi
                w
            }
        }
        val fitted = BezierFit.fitPath(pts, error, closed && pts.size >= 3, params.cornerThresholdDegrees, widthAt, true, false)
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
