package com.offlinetracer.imaging

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PageRectifyTest {

    private fun plane(width: Int, height: Int, value: (Int, Int) -> Double): PageGrey {
        val data = ByteArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                data[y * width + x] = PageRectify.clampToByte(value(x, y)).toByte()
            }
        }
        return PageGrey(data, width, height)
    }

    private fun at(target: PageGrey, x: Int, y: Int): Int = target.at(y * target.width + x)

    private fun point(x: Double, y: Double) = PagePoint(x, y)

    private val tilt = PageHomography(
        1.1, 0.22, 140.0,
        0.13, 1.05, 90.0,
        0.00042, 0.00026, 1.0,
    )

    private fun project(p: PagePoint): PagePoint = PageRectify.applyHomography(tilt, p)

    @Test
    fun putsAnyClickOrderIntoTopLeftTopRightBottomRightBottomLeft() {
        val marks = listOf(point(320.0, 40.0), point(30.0, 220.0), point(20.0, 30.0), point(350.0, 260.0))
        assertEquals(
            listOf(point(20.0, 30.0), point(320.0, 40.0), point(350.0, 260.0), point(30.0, 220.0)),
            PageRectify.orderCorners(marks),
        )
    }

    @Test
    fun makesTheReadingOrderBowTieUnrepresentable() {
        val ordered = PageRectify.orderCorners(
            listOf(point(10.0, 10.0), point(200.0, 10.0), point(10.0, 150.0), point(200.0, 150.0)),
        )
        assertEquals(
            listOf(point(10.0, 10.0), point(200.0, 10.0), point(200.0, 150.0), point(10.0, 150.0)),
            ordered,
        )
        var shoelace = 0.0
        for (index in 0 until 4) {
            val current = ordered!![index]
            val next = ordered[(index + 1) % 4]
            shoelace += current.x * next.y - next.x * current.y
        }
        assertEquals(190.0 * 140.0, abs(shoelace) / 2, 1e-6)
    }

    @Test
    fun refusesAnythingThatIsNotFourFinitePoints() {
        assertNull(PageRectify.orderCorners(listOf(point(0.0, 0.0))))
        assertNull(
            PageRectify.orderCorners(
                listOf(point(0.0, 0.0), point(1.0, 0.0), point(1.0, 1.0), point(Double.NaN, 1.0)),
            ),
        )
    }

    private val tiny = PageGrey(byteArrayOf(0, 100, 200.toByte(), 255.toByte()), 2, 2)

    @Test
    fun bilinearReproducesSamplesAndHandComputedInterpolations() {
        assertEquals(0.0, PageRectify.bilinearSample(tiny, 0.0, 0.0), 0.0)
        assertEquals(100.0, PageRectify.bilinearSample(tiny, 1.0, 0.0), 0.0)
        assertEquals(200.0, PageRectify.bilinearSample(tiny, 0.0, 1.0), 0.0)
        assertEquals(255.0, PageRectify.bilinearSample(tiny, 1.0, 1.0), 0.0)
        assertEquals(50.0, PageRectify.bilinearSample(tiny, 0.5, 0.0), 1e-12)
        assertEquals(100.0, PageRectify.bilinearSample(tiny, 0.0, 0.5), 1e-12)
        assertEquals(138.75, PageRectify.bilinearSample(tiny, 0.5, 0.5), 1e-12)
        assertEquals(25.0, PageRectify.bilinearSample(tiny, 0.25, 0.0), 1e-12)
        assertEquals(116.5625, PageRectify.bilinearSample(tiny, 0.75, 0.25), 1e-12)
    }

    @Test
    fun readsPaperWhiteOutsideThePhotograph() {
        assertEquals(255.0, PageRectify.bilinearSample(tiny, -0.6, 0.0), 0.0)
        assertEquals(255.0, PageRectify.bilinearSample(tiny, 1.6, 0.0), 0.0)
        assertEquals(255.0, PageRectify.bilinearSample(tiny, 0.0, -0.51), 0.0)
        assertEquals(255.0, PageRectify.bilinearSample(tiny, 0.0, 1.51), 0.0)
        assertEquals(255.0, PageRectify.bilinearSample(tiny, Double.NaN, 0.0), 0.0)
        assertEquals(0.0, PageRectify.bilinearSample(tiny, -0.5, 0.0), 1e-12)
        assertEquals(0.0, PageRectify.bilinearSample(tiny, -0.25, 0.0), 1e-12)
    }

    @Test
    fun keepsAThinDiagonalStrokeContinuous() {
        val source = plane(300, 300) { x, y -> if (abs(x - y) < 1.5) 0.0 else 255.0 }
        val marked = listOf(point(30.0, 12.0), point(268.0, 34.0), point(262.0, 276.0), point(18.0, 258.0))
        val rectified = assertNotNull(PageRectify.rectifyPlane(source, marked, 220, 220))
        var emptyRows = 0
        for (y in 25 until 195) {
            var darkest = 255
            for (x in 0 until 220) darkest = min(darkest, at(rectified, x, y))
            if (darkest > 128) emptyRows += 1
        }
        assertEquals(0, emptyRows)
    }

    @Test
    fun carriesThePlateCornersOntoTheMarkedCorners() {
        val marked = listOf(point(140.0, 90.0), point(470.0, 118.0), point(505.0, 372.0), point(96.0, 340.0))
        val width = 200
        val height = 300
        val homography = assertNotNull(PageRectify.rectifyHomography(marked, width, height))
        val plateCorners = listOf(
            point(0.0, 0.0),
            point(width - 1.0, 0.0),
            point(width - 1.0, height - 1.0),
            point(0.0, height - 1.0),
        )
        plateCorners.forEachIndexed { index, corner ->
            val mapped = PageRectify.applyHomography(homography, corner)
            assertEquals(marked[index].x, mapped.x, 1e-9)
            assertEquals(marked[index].y, mapped.y, 1e-9)
        }
    }

    @Test
    fun recoversAKnownProjectiveTransformAtAPointOutsideTheFit() {
        val width = 210
        val height = 297
        val marked = listOf(
            point(0.0, 0.0),
            point(width - 1.0, 0.0),
            point(width - 1.0, height - 1.0),
            point(0.0, height - 1.0),
        ).map(::project)
        val recovered = assertNotNull(PageRectify.rectifyHomography(marked, width, height))
        for (probe in listOf(point(73.0, 129.0), point(151.0, 44.0), point(19.0, 268.0))) {
            val expected = project(probe)
            val actual = PageRectify.applyHomography(recovered, probe)
            assertEquals(expected.x, actual.x, 1e-9)
            assertEquals(expected.y, actual.y, 1e-9)
        }
    }

    @Test
    fun refusesCornersThatLieInAStraightLine() {
        val collinear = listOf(point(0.0, 0.0), point(50.0, 50.0), point(100.0, 100.0), point(150.0, 150.0))
        assertNull(PageRectify.rectifyHomography(collinear, 100, 100))
        assertNull(PageRectify.rectifyPlane(plane(20, 20) { _, _ -> 128.0 }, collinear, 100, 100))
        assertIs<PagePlate.Collinear>(PageRectify.makePlate(plane(20, 20) { _, _ -> 128.0 }, collinear))
        assertIs<PagePlate.Collinear>(
            PageRectify.makePlate(
                plane(50, 50) { _, _ -> 200.0 },
                listOf(point(0.0, 0.0), point(10.0, 10.0), point(20.0, 20.0), point(30.0, 30.0)),
            ),
        )
    }

    @Test
    fun refusesMarksThatEncloseNothing() {
        val stacked = listOf(point(5.0, 5.0), point(5.0, 5.0), point(5.0, 5.0), point(5.0, 5.0))
        assertIs<PagePlate.NotASheet>(PageRectify.makePlate(plane(20, 20) { _, _ -> 128.0 }, stacked))
    }

    @Test
    fun landsEveryOutputPixelOnTheSourcePointTheHomographyNames() {
        val a = 0.11
        val b = 0.07
        val c = 30.0
        val source = plane(600, 450) { x, y -> a * x + b * y + c }
        val marked = listOf(point(90.0, 60.0), point(470.0, 95.0), point(512.0, 372.0), point(61.0, 331.0))
        val width = 160
        val height = 220
        val rectified = assertNotNull(PageRectify.rectifyPlane(source, marked, width, height))
        val homography = assertNotNull(PageRectify.rectifyHomography(marked, width, height))
        var worst = 0.0
        var y = 0
        while (y < height) {
            var x = 0
            while (x < width) {
                val p = PageRectify.applyHomography(homography, point(x.toDouble(), y.toDouble()))
                worst = max(worst, abs(at(rectified, x, y) - (a * p.x + b * p.y + c)))
                x += 5
            }
            y += 7
        }
        assertTrue(worst <= 1.0, "worst error was $worst counts")
    }

    @Test
    fun straightensATiltedRectangleBackIntoARectangle() {
        val worldWidth = 200
        val worldHeight = 260
        val barTop = 100
        val barBottom = 130
        val marked = listOf(
            point(0.0, 0.0),
            point(worldWidth - 1.0, 0.0),
            point(worldWidth - 1.0, worldHeight - 1.0),
            point(0.0, worldHeight - 1.0),
        ).map(::project)
        val image = plane(700, 560) { _, _ -> 255.0 }
        var wy = 0.0
        while (wy < worldHeight) {
            if (wy >= barTop && wy <= barBottom) {
                var wx = 0.0
                while (wx < worldWidth) {
                    val p = project(point(wx, wy))
                    val px = PageRectify.jsRound(p.x).toInt()
                    val py = PageRectify.jsRound(p.y).toInt()
                    if (px in 0 until image.width && py in 0 until image.height) image.data[py * image.width + px] = 0
                    wx += 0.25
                }
            }
            wy += 0.25
        }
        val rectified = assertNotNull(PageRectify.rectifyPlane(image, marked, worldWidth, worldHeight))
        fun darkFraction(row: Int): Double {
            var dark = 0
            for (x in 5 until worldWidth - 5) if (at(rectified, x, row) < 128) dark += 1
            return dark.toDouble() / (worldWidth - 10)
        }
        assertTrue(darkFraction(barTop + 8) > 0.95)
        assertTrue(darkFraction((barTop + barBottom) / 2) > 0.95)
        assertTrue(darkFraction(barBottom - 8) > 0.95)
        assertTrue(darkFraction(barTop - 20) < 0.05)
        assertTrue(darkFraction(barBottom + 20) < 0.05)
    }

    @Test
    fun sizesThePlateFromTheLongerOppositeEdgesWithinTheCeiling() {
        assertEquals(
            400 to 224,
            PageRectify.rectifiedSize(listOf(point(0.0, 0.0), point(400.0, 0.0), point(300.0, 200.0), point(0.0, 200.0))),
        )
        assertEquals(
            300 to 200,
            PageRectify.rectifiedSize(listOf(point(0.0, 0.0), point(300.0, 0.0), point(300.0, 200.0), point(0.0, 200.0))),
        )
        val square = listOf(point(0.0, 0.0), point(400.0, 0.0), point(400.0, 400.0), point(0.0, 400.0))
        val declared = assertNotNull(PageRectify.rectifiedSize(square, aspect = 210.0 / 297.0))
        assertEquals(400, declared.second)
        assertEquals(PageRectify.jsRound(400.0 * (210.0 / 297.0)).toInt(), declared.first)
        val huge = listOf(point(0.0, 0.0), point(4000.0, 0.0), point(4000.0, 3000.0), point(0.0, 3000.0))
        val clamped = assertNotNull(PageRectify.rectifiedSize(huge))
        assertEquals(PageRectify.RECTIFY_MAX_EDGE_PX, max(clamped.first, clamped.second))
        assertEquals(3000.0 / 4000.0, clamped.second.toDouble() / clamped.first, 0.01)
    }

    private class LampLitPage(val page: PageGrey, val strokes: ByteArray)

    private fun lampLitPage(): LampLitPage {
        val width = 400
        val height = 200
        val strokes = ByteArray(width * height)
        val page = plane(width, height) { x, y ->
            val illumination = 70 + (185.0 * x) / (width - 1)
            val isStroke = x % 40 in 18..20 && y > 10 && y < height - 10
            if (isStroke) strokes[y * width + x] = 1
            illumination * (if (isStroke) 0.38 else 0.92)
        }
        return LampLitPage(page, strokes)
    }

    private fun blackFraction(result: PageGrey, mask: ByteArray, wanted: Int, fromX: Int, toX: Int): Double {
        var hits = 0
        var total = 0
        for (y in 0 until result.height) {
            for (x in fromX until toX) {
                val index = y * result.width + x
                if (mask[index].toInt() != wanted) continue
                total += 1
                if (result.at(index) < 128) hits += 1
            }
        }
        return if (total == 0) 0.0 else hits.toDouble() / total
    }

    private fun globalThreshold(plane: PageGrey, level: Int): PageGrey {
        val data = ByteArray(plane.data.size)
        for (index in data.indices) data[index] = if (plane.at(index) <= level) 0.toByte() else 255.toByte()
        return PageGrey(data, plane.width, plane.height)
    }

    @Test
    fun sauvolaRecoversStrokesUnderUnevenLightWhereOtsuFloods() {
        val fixture = lampLitPage()
        val half = fixture.page.width / 2
        val local = PageRectify.sauvolaThreshold(fixture.page)
        val global = globalThreshold(fixture.page, PageRectify.otsuThreshold(fixture.page))

        assertTrue(blackFraction(local, fixture.strokes, 1, 0, half) > 0.9)
        assertTrue(blackFraction(local, fixture.strokes, 1, half, fixture.page.width) > 0.9)
        assertTrue(blackFraction(local, fixture.strokes, 0, 0, half) < 0.05)
        assertTrue(blackFraction(local, fixture.strokes, 0, half, fixture.page.width) < 0.05)

        val localFlood = blackFraction(local, fixture.strokes, 0, 0, half)
        val globalFlood = blackFraction(global, fixture.strokes, 0, 0, half)
        assertTrue(globalFlood > 0.5)
        assertTrue(globalFlood > localFlood * 10)
        assertTrue(globalFlood - localFlood > 0.45)
    }

    @Test
    fun blankPaperDoesNotComeOutAsSpeckle() {
        val result = PageRectify.sauvolaThreshold(plane(240, 180) { x, _ -> (70 + (185.0 * x) / 239) * 0.92 })
        var dark = 0
        for (index in 0 until result.data.size) if (result.at(index) < 128) dark += 1
        assertEquals(0, dark)
    }

    @Test
    fun theWindowIsOddAndWiderThanAPencilStroke() {
        val window = PageRectify.sauvolaWindow(plane(1200, 900) { _, _ -> 200.0 })
        assertEquals(1, window % 2)
        assertTrue(window > 6 * 3)
    }

    @Test
    fun theIntegralTablesAgreeWithABruteForceWindowSum() {
        val width = 23
        val height = 17
        val source = plane(width, height) { x, y -> ((x * 37 + y * 91) % 251).toDouble() }
        val tables = PageRectify.integralPlanes(source)
        for (centreY in listOf(0, 1, 8, height - 2, height - 1)) {
            for (centreX in listOf(0, 1, 11, width - 2, width - 1)) {
                for (radius in listOf(1, 3, 7)) {
                    val top = max(0, centreY - radius)
                    val bottom = min(height - 1, centreY + radius)
                    val left = max(0, centreX - radius)
                    val right = min(width - 1, centreX + radius)
                    var bruteSum = 0.0
                    var bruteSquares = 0.0
                    for (y in top..bottom) {
                        for (x in left..right) {
                            val value = source.at(y * width + x).toDouble()
                            bruteSum += value
                            bruteSquares += value * value
                        }
                    }
                    val topRow = top * tables.stride
                    val bottomRow = (bottom + 1) * tables.stride
                    val tableSum = tables.sum[bottomRow + right + 1] - tables.sum[bottomRow + left] -
                        tables.sum[topRow + right + 1] + tables.sum[topRow + left]
                    val tableSquares = tables.squares[bottomRow + right + 1] - tables.squares[bottomRow + left] -
                        tables.squares[topRow + right + 1] + tables.squares[topRow + left]
                    assertEquals(bruteSum, tableSum, 1e-9, "sum at ($centreX,$centreY) r=$radius")
                    assertEquals(bruteSquares, tableSquares, 1e-9, "squares at ($centreX,$centreY) r=$radius")
                }
            }
        }
    }

    @Test
    fun producesABilevelPlateByDefaultAndAGreyOneOnRequest() {
        val fixture = lampLitPage()
        val corners = listOf(point(5.0, 5.0), point(394.0, 5.0), point(394.0, 194.0), point(5.0, 194.0))
        val lineArt = assertIs<PagePlate.Done>(PageRectify.makePlate(fixture.page, corners))
        val values = sortedSetOf<Int>()
        for (index in 0 until lineArt.plane.data.size) values.add(lineArt.plane.at(index))
        assertEquals(listOf(0, 255), values.toList())

        val grey = assertIs<PagePlate.Done>(
            PageRectify.makePlate(fixture.page, corners, PagePlateOptions(lineArt = false)),
        )
        val greyValues = sortedSetOf<Int>()
        for (index in 0 until grey.plane.data.size) greyValues.add(grey.plane.at(index))
        assertTrue(greyValues.size > 2)
    }

    @Test
    fun roundsLikeJavaScriptAndClampsLikeAByteCanvas() {
        assertEquals(3.0, PageRectify.jsRound(2.5))
        assertEquals(-2.0, PageRectify.jsRound(-2.5))
        assertEquals(-0.0, PageRectify.jsRound(-0.4))
        assertEquals(0, PageRectify.clampToByte(Double.NaN))
        assertEquals(255, PageRectify.clampToByte(300.0))
        assertEquals(2, PageRectify.clampToByte(2.5))
        assertEquals(4, PageRectify.clampToByte(3.5))
    }
}
