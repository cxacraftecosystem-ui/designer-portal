package com.offlinetracer.export

import com.offlinetracer.vector.VecDocument
import com.offlinetracer.vector.VecLayer
import com.offlinetracer.vector.VecPath
import com.offlinetracer.vector.VecPoint
import com.offlinetracer.vector.VecSeg
import com.offlinetracer.vector.VecShape
import com.offlinetracer.vector.VecStyle
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TrueScaleTest {

    private val photo = PhotoScale(0.125, ScalePlane.PHOTO)

    private val rectified = PhotoScale(0.5, ScalePlane.RECTIFIED)

    @Test
    fun isScaleAcceptsOnlyFinitePositiveValues() {
        assertTrue(TrueScale.isScale(0.25))
        assertFalse(TrueScale.isScale(null))
        assertFalse(TrueScale.isScale(0.0))
        assertFalse(TrueScale.isScale(-0.25))
        assertFalse(TrueScale.isScale(Double.NaN))
        assertFalse(TrueScale.isScale(Double.POSITIVE_INFINITY))
    }

    @Test
    fun aPhotoScaleComposesThroughCropAndResize() {
        assertEquals(0.125, TrueScale.workingScale(photo, emptyList()))
        assertEquals(0.25, TrueScale.workingScale(photo, listOf(FrameStep.Resize(0.5), FrameStep.Crop)))
        assertEquals(0.0625, TrueScale.workingScale(photo, listOf(FrameStep.Crop, FrameStep.Resize(2.0))))
    }

    @Test
    fun aPhotoScaleIsRefusedByAnyRectification() {
        assertNull(TrueScale.workingScale(photo, listOf(FrameStep.Rectify)))
        assertNull(TrueScale.workingScale(photo, listOf(FrameStep.Rectify, FrameStep.Resize(0.5))))
        assertNull(TrueScale.workingScale(photo, listOf(FrameStep.Crop) + TrueScale.engineSteps(true)))
    }

    @Test
    fun aRectifiedScaleAppliesOnlyAfterTheLastRectification() {
        assertNull(TrueScale.workingScale(rectified, emptyList()))
        assertNull(TrueScale.workingScale(rectified, listOf(FrameStep.Resize(0.5), FrameStep.Crop)))
        assertEquals(
            0.25,
            TrueScale.workingScale(
                rectified,
                listOf(FrameStep.Resize(0.25), FrameStep.Rectify, FrameStep.Crop, FrameStep.Resize(2.0)),
            ),
        )
        assertEquals(
            0.5,
            TrueScale.workingScale(
                rectified,
                listOf(FrameStep.Rectify, FrameStep.Resize(4.0), FrameStep.Rectify, FrameStep.Crop),
            ),
        )
        assertEquals(0.5, TrueScale.workingScale(rectified, TrueScale.engineSteps(true)))
    }

    @Test
    fun anInvalidScaleOrResizeGivesNoWorkingScale() {
        assertNull(TrueScale.workingScale(null, emptyList()))
        assertNull(TrueScale.workingScale(PhotoScale(0.0, ScalePlane.PHOTO), emptyList()))
        assertNull(TrueScale.workingScale(PhotoScale(Double.NaN, ScalePlane.PHOTO), emptyList()))
        assertNull(TrueScale.workingScale(photo, listOf(FrameStep.Resize(0.0))))
        assertNull(TrueScale.workingScale(photo, listOf(FrameStep.Resize(-2.0))))
        assertNull(TrueScale.workingScale(photo, listOf(FrameStep.Resize(Double.POSITIVE_INFINITY))))
        assertNull(TrueScale.workingScale(PhotoScale(Double.MIN_VALUE, ScalePlane.PHOTO), listOf(FrameStep.Resize(4.0))))
    }

    @Test
    fun engineStepsNameOnlyTheEnginesOwnRectification() {
        assertEquals(emptyList(), TrueScale.engineSteps(false))
        assertEquals(listOf<FrameStep>(FrameStep.Rectify), TrueScale.engineSteps(true))
    }

    @Test
    fun physicalSizesAndPointsFollowTheScale() {
        assertEquals(PhysicalSize(50.0, 37.5), TrueScale.physicalSize(200.0, 150.0, 0.25))
        assertEquals(72.0, TrueScale.pointsFromMm(TrueScale.MM_PER_INCH))
        assertEquals(150.0, TrueScale.pointsFromMm(200.0 * 0.26458333333333334))
    }

    @Test
    fun physicalSizesFormatLikeTheWeb() {
        assertEquals("210 × 148 mm", TrueScale.formatPhysicalSize(PhysicalSize(210.0, 148.0)))
        assertEquals("210 × 158 mm", TrueScale.formatPhysicalSize(PhysicalSize(210.0, 157.5)))
        assertEquals("53 × 40 mm", TrueScale.formatPhysicalSize(PhysicalSize(52.916667, 39.6875)))
        assertEquals("4.3 × 10 mm", TrueScale.formatPhysicalSize(PhysicalSize(4.25, 9.96)))
        assertEquals("0 × 0.1 mm", TrueScale.formatPhysicalSize(PhysicalSize(-0.04, 0.05)))
        assertEquals("1000000 × 9.9 mm", TrueScale.formatPhysicalSize(PhysicalSize(999999.5, 9.94)))
    }

    @Test
    fun jsFormattingMatchesToFixedAndMathRound() {
        assertEquals("1.00", JsFormat.toFixed(1.005, 2))
        assertEquals("1", JsFormat.toFixed(0.5, 0))
        assertEquals("3", JsFormat.toFixed(2.5, 0))
        assertEquals("-0.000000", JsFormat.toFixed(-1e-7, 6))
        assertEquals("0.000000", JsFormat.toFixed(-0.0, 6))
        assertEquals("0", JsFormat.trimmed(-0.0001, 3))
        assertEquals("141.732", JsFormat.trimmed(TrueScale.pointsFromMm(50.0), 3))
        assertEquals("0.708661", JsFormat.trimmed(TrueScale.pointsFromMm(0.25), 6))
        assertEquals(0.0, JsFormat.round(0.49999999999999994))
        assertEquals(3.0, JsFormat.round(2.5))
        assertEquals(-2.0, JsFormat.round(-2.5))
        assertEquals("1e+21", JsFormat.string(1e21))
        assertEquals("157.5", JsFormat.string(157.5))
    }

    @Test
    fun aScaleFixesThePhysicalSizeWhateverTheSizeOptions() {
        for (format in listOf(ExportFormat.SVG, ExportFormat.PDF, ExportFormat.EPS, ExportFormat.DXF)) {
            val plain = Exporter.export(doc(), null, ExportOptions(format, mmPerPx = 0.25))
            val sized = Exporter.export(doc(), null, ExportOptions(format, width = 999, height = 7, scale = 3f, dpi = 72, mmPerPx = 0.25))
            assertContentEquals(plain, sized, format.name)
        }
    }

    @Test
    fun anInvalidScaleKeepsTheUnscaledBytes() {
        for (format in listOf(ExportFormat.SVG, ExportFormat.PDF, ExportFormat.EPS, ExportFormat.DXF)) {
            val plain = Exporter.export(doc(), null, ExportOptions(format))
            for (mm in listOf(0.0, -1.0, Double.NaN, Double.NEGATIVE_INFINITY)) {
                assertNull(ExportOptions(format, mmPerPx = mm).trueScaleMmPerPx)
                assertContentEquals(plain, Exporter.export(doc(), null, ExportOptions(format, mmPerPx = mm)), "${format.name} $mm")
            }
        }
    }

    @Test
    fun scaledExportsCarryMillimetresAndKeepTheBackgroundOverride() {
        val svg = String(Exporter.export(doc(), null, ExportOptions(ExportFormat.SVG, background = 0xFFFFFFFF.toInt(), mmPerPx = 0.25)))
        assertTrue(svg.contains("width=\"50mm\" height=\"37.5mm\" viewBox=\"0 0 200 150\""), svg)
        assertTrue(svg.contains("<rect x=\"0\" y=\"0\" width=\"200\" height=\"150\" fill=\"#ffffff\"/>"), svg)
        val dxf = String(Exporter.export(doc(), null, ExportOptions(ExportFormat.DXF, mmPerPx = 0.25)))
        assertTrue(dxf.contains("\$INSUNITS\r\n70\r\n4\r\n"), dxf)
        assertTrue(dxf.contains("\$EXTMAX\r\n10\r\n50.000000\r\n20\r\n37.500000\r\n"), dxf)
        assertTrue(dxf.contains("10\r\n3.125000\r\n20\r\n32.437500\r\n"), dxf)
        val pdf = String(Exporter.export(doc(), null, ExportOptions(ExportFormat.PDF, mmPerPx = 0.25)))
        assertTrue(pdf.contains("/MediaBox [0 0 141.732 106.299]"), pdf)
        assertTrue(pdf.contains("q\n0.708661 0 0 -0.708661 0 106.299 cm\n"), pdf)
        val eps = String(Exporter.export(doc(), null, ExportOptions(ExportFormat.EPS, mmPerPx = 0.25)))
        assertTrue(eps.contains("%%BoundingBox: 0 0 142 107\n%%HiResBoundingBox: 0 0 141.732 106.299\n"), eps)
        assertTrue(eps.contains("[0.708661 0 0 -0.708661 0 106.299] concat\n"), eps)
    }

    private fun doc(): VecDocument = VecDocument(
        200f,
        150f,
        listOf(
            VecLayer(
                id = "trace",
                name = "Trace",
                shapes = listOf(
                    VecShape(
                        VecPath(
                            VecPoint(12.5f, 20.25f),
                            listOf(
                                VecSeg.Line(VecPoint(60.75f, 20.25f)),
                                VecSeg.Cubic(VecPoint(70f, 30f), VecPoint(80f, 40f), VecPoint(90f, 70.5f)),
                            ),
                        ),
                        VecStyle(stroke = 0xFF000000.toInt(), strokeWidth = 2f),
                    ),
                ),
            ),
        ),
        null,
    )
}
