package com.offlinetracer.imaging

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PageCornerGuessTest {

    private fun plane(width: Int, height: Int, value: (Int, Int) -> Double): PageGrey {
        val data = ByteArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                data[y * width + x] = PageRectify.clampToByte(value(x, y)).toByte()
            }
        }
        return PageGrey(data, width, height)
    }

    private fun sheetOnTable(corners: List<PagePoint>, width: Int = 480, height: Int = 360): PageGrey {
        fun inside(x: Int, y: Int): Boolean {
            var sign = 0
            for (index in corners.indices) {
                val a = corners[index]
                val b = corners[(index + 1) % corners.size]
                val cross = (b.x - a.x) * (y - a.y) - (b.y - a.y) * (x - a.x)
                val current = if (cross > 0) 1 else if (cross < 0) -1 else 0
                if (current == 0) continue
                if (sign == 0) sign = current else if (sign != current) return false
            }
            return true
        }
        return plane(width, height) { x, y -> if (inside(x, y)) 225.0 else 55.0 }
    }

    private val truth = listOf(
        PagePoint(70.0, 40.0),
        PagePoint(420.0, 70.0),
        PagePoint(400.0, 320.0),
        PagePoint(50.0, 290.0),
    )

    private fun assertNear(expected: PagePoint, actual: PagePoint, tolerance: Double, what: String) {
        val distance = hypot(actual.x - expected.x, actual.y - expected.y)
        assertTrue(distance < tolerance, "$what: expected $expected but got $actual, $distance away")
    }

    private fun assertCorners(expected: List<Pair<Double, Double>>, actual: List<PagePoint>) {
        expected.forEachIndexed { index, (x, y) ->
            assertEquals(x, actual[index].x, 1e-9, "corner ${index + 1} x")
            assertEquals(y, actual[index].y, 1e-9, "corner ${index + 1} y")
        }
    }

    @Test
    fun findsATiltedSheetAndReportsItAsConfident() {
        val guess = assertNotNull(PageCornerGuess.guess(sheetOnTable(truth)))
        assertTrue(guess.fill > PageCornerGuess.MIN_FILL)
        truth.forEachIndexed { index, expected -> assertNear(expected, guess.corners[index], 12.0, "corner ${index + 1}") }
        assertCorners(listOf(70.5 to 40.5, 420.5 to 70.5, 400.5 to 320.5, 50.5 to 290.5), guess.corners)
        assertEquals(88121.0 / 88100.0, guess.fill, 1e-9)
        assertEquals(88100.0 / (480.0 * 360.0), guess.frameShare, 1e-9)
        assertEquals(1.0, guess.edgeSupport, 1e-9)
    }

    @Test
    fun findsTheSheetEvenWhenAStrokeIsRuledAcrossIt() {
        val withDrawing = sheetOnTable(truth)
        for (y in 0 until withDrawing.height) {
            for (x in 0 until withDrawing.width) {
                val onStroke = abs(y - 180) < 1.5 || abs(x - 240) < 1.5
                val index = y * withDrawing.width + x
                if (onStroke && withDrawing.at(index) > 100) withDrawing.data[index] = 45.toByte()
            }
        }
        val guess = assertNotNull(PageCornerGuess.guess(withDrawing))
        truth.forEachIndexed { index, expected -> assertNear(expected, guess.corners[index], 12.0, "corner ${index + 1}") }
        assertEquals(88121.0 / 88100.0, guess.fill, 1e-9)
        assertEquals(1.0, guess.edgeSupport, 1e-9)
    }

    @Test
    fun staysSilentWhenThereIsNoSheet() {
        assertNull(PageCornerGuess.guess(plane(480, 360) { _, _ -> 40.0 }))
        val speck = sheetOnTable(
            listOf(PagePoint(200.0, 160.0), PagePoint(260.0, 160.0), PagePoint(260.0, 210.0), PagePoint(200.0, 210.0)),
        )
        assertNull(PageCornerGuess.guess(speck))
        assertNull(PageCornerGuess.guess(plane(6, 6) { _, _ -> 200.0 }))
    }

    private fun inEll(x: Int, y: Int): Boolean {
        val inArm = x > 60 && x < 420 && y > 60 && y < 160
        val inLeg = x > 60 && x < 180 && y > 60 && y < 300
        return inArm || inLeg
    }

    @Test
    fun declinesABrightRegionThatIsNotAQuadrilateral() {
        assertNull(PageCornerGuess.guess(plane(480, 360) { x, y -> if (inEll(x, y)) 225.0 else 55.0 }))
    }

    @Test
    fun theLIsRefusedByEdgeSupportAndNotByFill() {
        val mask = ByteArray(480 * 360)
        for (y in 0 until 360) for (x in 0 until 480) mask[y * 480 + x] = if (inEll(x, y)) 1.toByte() else 0.toByte()
        val corners = listOf(PagePoint(61.0, 61.0), PagePoint(419.0, 61.0), PagePoint(419.0, 159.0), PagePoint(61.0, 299.0))
        val support = PageCornerGuess.edgeSupport(corners, mask, 480, 360)
        assertEquals(10.0 / 31.0, support, 1e-12)
        assertTrue(support < PageCornerGuess.MIN_EDGE_SUPPORT)
        assertTrue(52201.0 / 60144.0 > PageCornerGuess.MIN_FILL)
        assertTrue(60144.0 / (480.0 * 360.0) > PageCornerGuess.MIN_FRAME_SHARE)
    }

    @Test
    fun theSameQuadrilateralFilledInIsAccepted() {
        val solid = plane(480, 360) { x, y -> if (x > 60 && x < 420 && y > 60 && y < 300) 225.0 else 55.0 }
        val guess = assertNotNull(PageCornerGuess.guess(solid))
        assertEquals(61.5, guess.corners[0].x, 1e-9)
        assertEquals(61.5, guess.corners[0].y, 1e-9)
        assertEquals(419.5, guess.corners[2].x, 1e-9)
        assertEquals(299.5, guess.corners[2].y, 1e-9)
        assertEquals(85801.0 / 85204.0, guess.fill, 1e-9)
        assertEquals(85204.0 / (480.0 * 360.0), guess.frameShare, 1e-9)
        assertEquals(1.0, guess.edgeSupport, 1e-9)
    }

    @Test
    fun aSheetFoundOnALargePlaneComesBackInTheCallersPixels() {
        val big = sheetOnTable(
            listOf(PagePoint(180.0, 120.0), PagePoint(1260.0, 120.0), PagePoint(1260.0, 960.0), PagePoint(180.0, 960.0)),
            width = 1440,
            height = 1080,
        )
        val guess = assertNotNull(PageCornerGuess.guess(big))
        assertCorners(listOf(181.5 to 121.5, 1258.5 to 121.5, 1258.5 to 958.5, 181.5 to 958.5), guess.corners)
        assertEquals(100800.0 / 100161.0, guess.fill, 1e-9)
        assertEquals(100161.0 / (480.0 * 360.0), guess.frameShare, 1e-9)
        assertEquals(1.0, guess.edgeSupport, 1e-9)
    }

    @Test
    fun otsuSplitsSheetFromTableAndSaysNothingUsefulAboutAFlatFrame() {
        assertEquals(55, PageRectify.otsuThreshold(sheetOnTable(truth)))
        assertEquals(0, PageRectify.otsuThreshold(plane(64, 64) { _, _ -> 40.0 }))
        assertEquals(128, PageRectify.otsuThreshold(PageGrey(ByteArray(0), 0, 0)))
    }

    @Test
    fun aGuessedSheetStraightensIntoAnUprightPlate() {
        val photo = sheetOnTable(truth)
        val guess = assertNotNull(PageCornerGuess.guess(photo))
        val size = assertNotNull(PageRectify.rectifiedSize(guess.corners, maxEdge = 480))
        val plate = assertNotNull(PageRectify.rectifyPlane(photo, guess.corners, size.first, size.second))
        var bright = 0
        for (index in 0 until plate.data.size) if (plate.at(index) > 128) bright += 1
        assertTrue(bright.toDouble() / plate.data.size > 0.9, "the plate is the sheet, not the table")
    }
}
