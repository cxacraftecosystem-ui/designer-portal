package com.offlinetracer.vector

import com.offlinetracer.imaging.GrayF
import com.offlinetracer.imaging.Mask
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VectorizeTest {

    @Test
    fun centrelineCrossHasNoHoleAtTheJunction() {
        val m = Mask(21, 21)
        hLine(m, 10, 1, 19)
        vLine(m, 10, 1, 19)

        val shapes = Vectorize.run(m, VectorizeParams(mode = VectorMode.CENTERLINE, minPathLength = 0f))
        assertTrue(shapes.isNotEmpty(), "the cross produced no paths at all")
        for (s in shapes) {
            assertTrue(!s.path.closed, "a centreline stroke came back closed")
            assertNull(s.path.strokeWidths, "widths must be null unless modulation was asked for")
        }

        val armReach = floatArrayOf(0f, 0f, 0f, 0f)
        for (s in shapes) {
            for (p in s.path.flatten()) {
                if (abs(p.y - 10.5f) < 0.51f) {
                    if (p.x < 10.5f) armReach[0] = maxOf(armReach[0], 10.5f - p.x)
                    if (p.x > 10.5f) armReach[1] = maxOf(armReach[1], p.x - 10.5f)
                }
                if (abs(p.x - 10.5f) < 0.51f) {
                    if (p.y < 10.5f) armReach[2] = maxOf(armReach[2], 10.5f - p.y)
                    if (p.y > 10.5f) armReach[3] = maxOf(armReach[3], p.y - 10.5f)
                }
            }
        }
        for ((i, name) in listOf("left", "right", "up", "down").withIndex()) {
            assertTrue(armReach[i] > 8f, "the $name arm reaches only ${armReach[i]} px from the centre")
        }

        assertTrue(
            distanceToShapes(shapes, 10.5f, 10.5f) < 0.01f,
            "nothing passes through the junction: the centre is ${distanceToShapes(shapes, 10.5f, 10.5f)} away",
        )

        var touching = 0
        for (s in shapes) {
            if (distanceToShapes(listOf(s), 10.5f, 10.5f) < 0.01f) touching++
        }
        assertTrue(touching >= 2, "only $touching path(s) cross the junction, so the join is a seam")

        for (t in 1..19) {
            assertTrue(
                distanceToShapes(shapes, t.toFloat(), 10.5f) < 0.6f,
                "the horizontal bar is not covered at x = $t",
            )
            assertTrue(
                distanceToShapes(shapes, 10.5f, t.toFloat()) < 0.6f,
                "the vertical bar is not covered at y = $t",
            )
        }
        for (tip in listOf(VecPoint(1.5f, 10.5f), VecPoint(19.5f, 10.5f), VecPoint(10.5f, 1.5f), VecPoint(10.5f, 19.5f))) {
            assertTrue(distanceToShapes(shapes, tip.x, tip.y) < 0.05f, "tip (${tip.x}, ${tip.y}) is missing")
        }
    }

    @Test
    fun centrelineStrokeStaysOpenAndOnTheInk() {
        val m = Mask(21, 5)
        hLine(m, 2, 1, 19)
        val shapes = Vectorize.run(m, VectorizeParams(mode = VectorMode.CENTERLINE))
        assertEquals(1, shapes.size)
        val path = shapes[0].path
        assertTrue(!path.closed)
        assertEquals(18f, path.length(), 0.2f)
        for (p in path.flatten()) assertEquals(2.5f, p.y, 0.05f)
    }

    @Test
    fun outlineOfASquareWithAHoleWindsBothWays() {
        val m = Mask(21, 21)
        for (y in 3..17) for (x in 3..17) m[x, y] = true
        for (y in 8..12) for (x in 8..12) m[x, y] = false

        val shapes = Vectorize.run(m, VectorizeParams(mode = VectorMode.OUTLINE))
        assertEquals(2, shapes.size, "expected one outer contour and one hole")
        for (s in shapes) assertTrue(s.path.closed, "an outline contour came back open")

        val areaA = Boolean2D.polygonArea(shapes[0].path.flatten())
        val areaB = Boolean2D.polygonArea(shapes[1].path.flatten())
        assertTrue(abs(areaA) > 1f && abs(areaB) > 1f, "a contour collapsed to zero area")
        assertTrue(areaA * areaB < 0f, "both contours wind the same way: $areaA and $areaB")

        val outer = if (abs(areaA) > abs(areaB)) shapes[0].path else shapes[1].path
        val hole = if (abs(areaA) > abs(areaB)) shapes[1].path else shapes[0].path
        val ob = outer.bounds()
        val hb = hole.bounds()
        assertTrue(hb[0] > ob[0] && hb[1] > ob[1] && hb[2] < ob[2] && hb[3] < ob[3], "the hole is not inside")

        val faithful = Vectorize.run(
            m,
            VectorizeParams(
                mode = VectorMode.OUTLINE,
                smoothIterations = 0,
                simplifyEpsilon = 0f,
                fitError = 0.001f,
            ),
        )
        val faithfulOuter = faithful
            .map { abs(Boolean2D.polygonArea(it.path.flatten())) }
            .maxOrNull() ?: 0f
        assertEquals(225f, faithfulOuter, 1.5f, "an unsmoothed, tightly fitted square must cover its 225 pixels")

        val defaultOuter = abs(Boolean2D.polygonArea(outer.flatten()))
        assertTrue(
            defaultOuter in 170f..280f,
            "the default-params area left the band its own smoothing and 1.26 px fit licence " +
                "allow, got $defaultOuter",
        )
    }

    @Test
    fun outlineOfASolidBlobIsASingleClosedRing() {
        val m = Mask(12, 12)
        for (y in 2..9) for (x in 2..9) m[x, y] = true
        val shapes = Vectorize.run(m, VectorizeParams(mode = VectorMode.OUTLINE))
        assertEquals(1, shapes.size)
        assertTrue(shapes[0].path.closed)
        assertEquals(28f, shapes[0].path.length(), 6f)
    }

    @Test
    fun raisingMinPathLengthDropsTheShortPaths() {
        val m = Mask(21, 21)
        hLine(m, 3, 1, 17)
        hLine(m, 9, 1, 6)
        hLine(m, 15, 1, 2)

        val base = VectorizeParams(mode = VectorMode.CENTERLINE)
        val all = Vectorize.run(m, base.copy(minPathLength = 0.5f)).size
        val medium = Vectorize.run(m, base.copy(minPathLength = 3f)).size
        val long = Vectorize.run(m, base.copy(minPathLength = 10f)).size
        val none = Vectorize.run(m, base.copy(minPathLength = 100f)).size

        assertEquals(3, all)
        assertEquals(2, medium, "the 1 unit stroke should have been dropped")
        assertEquals(1, long, "only the 16 unit stroke is longer than 10")
        assertEquals(0, none)
        assertTrue(all > medium && medium > long && long > none)
    }

    @Test
    fun penPressureOutlinesFollowTheDistanceTransform() {
        val m = Mask(21, 21)
        hLine(m, 4, 2, 18)
        hLine(m, 15, 2, 18)

        val dt = GrayF(21, 21)
        for (y in 3..5) for (x in 0 until 21) dt[x, y] = 4f
        for (y in 14..16) for (x in 0 until 21) dt[x, y] = 1f

        val params = VectorizeParams(mode = VectorMode.CENTERLINE, modulateWidth = true)
        val shapes = Vectorize.run(m, params, dt)
        assertEquals(2, shapes.size)
        for (s in shapes) {
            assertNull(s.path.strokeWidths, "pen pressure is drawn as a filled outline, not a width array")
            assertNotNull(s.style.fill, "the outline is filled")
            assertNull(s.style.stroke, "the outline is not stroked")
            assertTrue(s.path.closed, "the outline is a closed ring")
        }
        val thick = shapes.minByOrNull { kotlin.math.abs(meanY(it.path) - 4f) }!!.path
        val thin = shapes.minByOrNull { kotlin.math.abs(meanY(it.path) - 15f) }!!.path
        assertEquals(8f, heightOf(thick), 1f)
        assertEquals(2f, heightOf(thin), 1f)
        assertTrue(heightOf(thick) > heightOf(thin), "the thick bar did not come out thicker")
    }

    @Test
    fun penPressureWidthIsClampedAndScaled() {
        val m = Mask(21, 9)
        hLine(m, 4, 2, 18)
        val dt = GrayF(21, 9)
        for (y in 3..5) for (x in 0 until 21) dt[x, y] = 4f

        val base = VectorizeParams(mode = VectorMode.CENTERLINE, modulateWidth = true)
        assertEquals(5f, heightOf(Vectorize.run(m, base.copy(maxWidth = 5f), dt)[0].path), 1f)
        val floored = Vectorize.run(m, base.copy(widthScale = 0f, minWidth = 0.4f), dt)
        assertTrue(floored.isNotEmpty(), "a stroke floored at minWidth still draws")
        assertTrue(heightOf(floored[0].path) < 1.5f, "width ${heightOf(floored[0].path)} ignored the scale of 0")
        assertEquals(4f, heightOf(Vectorize.run(m, base.copy(widthScale = 0.5f), dt)[0].path), 1f)
    }

    private fun meanY(p: VecPath): Float {
        val pts = p.points()
        var sum = 0.0
        for (q in pts) sum += q.y
        return (sum / pts.size).toFloat()
    }

    private fun heightOf(p: VecPath): Float {
        var lo = p.start.y
        var hi = p.start.y
        var from = p.start
        for (seg in p.segments) {
            for (k in 1..20) {
                val t = k / 20f
                val u = 1f - t
                val y = when (seg) {
                    is VecSeg.Line -> from.y + (seg.to.y - from.y) * t
                    is VecSeg.Quad -> u * u * from.y + 2f * u * t * seg.c.y + t * t * seg.to.y
                    is VecSeg.Cubic -> u * u * u * from.y + 3f * u * u * t * seg.c1.y + 3f * u * t * t * seg.c2.y + t * t * t * seg.to.y
                }
                if (y < lo) lo = y
                if (y > hi) hi = y
            }
            from = seg.to
        }
        return hi - lo
    }

    @Test
    fun widthsAreNullWithoutModulation() {
        val m = Mask(21, 9)
        hLine(m, 4, 2, 18)
        val dt = GrayF(21, 9)
        for (y in 3..5) for (x in 0 until 21) dt[x, y] = 4f

        val off = Vectorize.run(m, VectorizeParams(mode = VectorMode.CENTERLINE), dt)
        assertEquals(1, off.size)
        assertNull(off[0].path.strokeWidths, "a transform was supplied but modulation was off")

        val noDt = Vectorize.run(m, VectorizeParams(mode = VectorMode.CENTERLINE, modulateWidth = true))
        assertEquals(1, noDt.size)
        assertNull(noDt[0].path.strokeWidths)
    }

    @Test
    fun allBackgroundMaskYieldsNoShapes() {
        val m = Mask(16, 16)
        for (mode in listOf(VectorMode.CENTERLINE, VectorMode.OUTLINE)) {
            val shapes = Vectorize.run(m, VectorizeParams(mode = mode, minPathLength = 0f))
            assertTrue(shapes.isEmpty(), "$mode invented ${shapes.size} shapes from an empty mask")
        }
    }

    @Test
    fun onePixelMasksNeverThrow() {
        for (ink in listOf(false, true)) {
            val m = Mask(1, 1)
            m[0, 0] = ink
            for (mode in listOf(VectorMode.CENTERLINE, VectorMode.OUTLINE)) {
                val shapes = Vectorize.run(m, VectorizeParams(mode = mode, minPathLength = 0f))
                assertTrue(shapes.isEmpty(), "$mode produced ${shapes.size} shapes for a 1x1 mask")
            }
        }
    }

    @Test
    fun fullyForegroundMaskNeverThrows() {
        val m = Mask(6, 6).fill(true)

        val outline = Vectorize.run(m, VectorizeParams(mode = VectorMode.OUTLINE))
        assertEquals(1, outline.size)
        assertTrue(outline[0].path.closed)

        val centreline = Vectorize.run(m, VectorizeParams(mode = VectorMode.CENTERLINE))
        assertTrue(centreline.isEmpty())

        val unfiltered = Vectorize.run(m, VectorizeParams(mode = VectorMode.CENTERLINE, minPathLength = 0f))
        for (s in unfiltered) {
            val b = s.path.bounds()
            for (v in b) assertTrue(v.isFinite(), "non-finite bounds")
        }
    }

    @Test
    fun pathologicalParametersAreCoerced() {
        val m = Mask(21, 21)
        hLine(m, 10, 1, 19)
        vLine(m, 10, 1, 19)
        val hostile = VectorizeParams(
            simplifyEpsilon = Float.NaN,
            fitError = -1f,
            cornerThresholdDegrees = 0f,
            smoothIterations = 500,
            minPathLength = Float.NaN,
            strokeWidth = 0f,
            modulateWidth = true,
            widthScale = Float.NaN,
            minWidth = -3f,
            maxWidth = Float.NaN,
        )
        val dt = GrayF(21, 21).fill(Float.NaN)
        val shapes = Vectorize.run(m, hostile, dt)
        for (s in shapes) {
            assertTrue(s.style.strokeWidth > 0f, "a zero stroke width would render nothing")
            for (p in s.path.points()) assertTrue(p.x.isFinite() && p.y.isFinite())
            val widths = s.path.strokeWidths
            if (widths != null) for (w in widths) assertTrue(w.isFinite(), "non-finite stroke width")
        }
    }

    private fun hLine(m: Mask, y: Int, x0: Int, x1: Int) {
        for (x in x0..x1) m[x, y] = true
    }

    private fun vLine(m: Mask, x: Int, y0: Int, y1: Int) {
        for (y in y0..y1) m[x, y] = true
    }

    private fun pathNear(shapes: List<VecShape>, y: Float): VecPath {
        for (s in shapes) if (abs(s.path.start.y - y) < 1.5f) return s.path
        throw AssertionError("no path starts near y = $y")
    }

    private fun distanceToShapes(shapes: List<VecShape>, x: Float, y: Float): Float {
        val p = VecPoint(x, y)
        var best = Float.MAX_VALUE
        for (s in shapes) {
            val pts = s.path.flatten()
            if (pts.size == 1) {
                val d = distance(p, pts[0])
                if (d < best) best = d
                continue
            }
            for (i in 0 until pts.size - 1) {
                val d = pointSegmentDistance(p, pts[i], pts[i + 1])
                if (d < best) best = d
            }
            if (s.path.closed && pts.size > 2) {
                val d = pointSegmentDistance(p, pts[pts.size - 1], pts[0])
                if (d < best) best = d
            }
        }
        return best
    }

    private fun distance(a: VecPoint, b: VecPoint): Float {
        val dx = b.x - a.x
        val dy = b.y - a.y
        return sqrt(dx * dx + dy * dy)
    }

    private fun pointSegmentDistance(p: VecPoint, a: VecPoint, b: VecPoint): Float {
        val dx = b.x - a.x
        val dy = b.y - a.y
        val len2 = dx * dx + dy * dy
        var t = if (len2 < 1e-20f) 0f else ((p.x - a.x) * dx + (p.y - a.y) * dy) / len2
        if (t < 0f) t = 0f
        if (t > 1f) t = 1f
        val qx = a.x + dx * t - p.x
        val qy = a.y + dy * t - p.y
        return sqrt(qx * qx + qy * qy)
    }

    @Test
    fun penOutlineAroundAHookedEndIsOneSimpleRing() {
        val path = VecPath(
            VecPoint(10f, 50f),
            listOf(
                VecSeg.Line(VecPoint(60f, 50f)),
                VecSeg.Cubic(VecPoint(66f, 50f), VecPoint(66f, 56f), VecPoint(60f, 56f)),
            ),
            false,
            "hook",
        )
        val rings = StrokeStyle.penOutline(path, { _, _ -> 10.0 }, 1f, 0.4f, 12f, 135f)
        assertTrue(rings.isNotEmpty())
        for (ring in rings) {
            assertTrue(ring.closed)
            assertNull(StrokeStyle.firstCrossing(StrokeStyle.flattenRing(ring), 0))
        }
        val right = rings.flatMap { StrokeStyle.flattenRing(it) }.maxOf { it.x }
        assertTrue(right > 65f && right < 73f, "right edge $right")
    }
}
