package com.designprototype.workshop.data

import com.offlinetracer.export.FrameStep
import com.offlinetracer.export.PhotoScale
import com.offlinetracer.export.ScalePlane
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExportScaleTest {

    @Test
    fun aReferenceGivesMillimetresPerPhotoPixel() {
        assertEquals(PhotoScale(0.21, ScalePlane.PHOTO), ExportScale.scaleFromReference(1000.0, 210.0))
        assertNull(ExportScale.scaleFromReference(0.0, 210.0))
        assertNull(ExportScale.scaleFromReference(-4.0, 210.0))
        assertNull(ExportScale.scaleFromReference(1000.0, 0.0))
        assertNull(ExportScale.scaleFromReference(Double.NaN, 210.0))
        assertNull(ExportScale.scaleFromReference(1000.0, Double.POSITIVE_INFINITY))
    }

    @Test
    fun theLabelIsThePhysicalSizeOrNotToScale() {
        assertEquals("Not to scale", ExportScale.NOT_TO_SCALE)
        assertEquals("210 × 148 mm", ExportScale.exportSizeLabel(1000.0, 705.0, 0.21))
        assertEquals("8 × 6 mm", ExportScale.exportSizeLabel(40.0, 30.0, 0.2))
        assertEquals(ExportScale.NOT_TO_SCALE, ExportScale.exportSizeLabel(1000.0, 705.0, null))
        assertEquals(ExportScale.NOT_TO_SCALE, ExportScale.exportSizeLabel(1000.0, 705.0, 0.0))
        assertEquals(ExportScale.NOT_TO_SCALE, ExportScale.exportSizeLabel(0.0, 705.0, 0.21))
    }

    @Test
    fun theDecodeResizeAndTheCropComposeToWorkingPixels() {
        val scale = ExportScale.scaleFromReference(400.0, 40.0)
        assertEquals(
            listOf<FrameStep>(FrameStep.Resize(0.5)),
            ExportScale.traceFrameSteps(4000, 3000, 2000, 1500, 2000, 1500, rectified = false),
        )
        assertEquals(0.2, ExportScale.traceWorkingScale(scale, 4000, 3000, 2000, 1500, 2000, 1500, false)!!, 1e-12)
        assertEquals(
            listOf(FrameStep.Resize(0.5), FrameStep.Crop),
            ExportScale.traceFrameSteps(4000, 3000, 2000, 1500, 800, 600, rectified = false),
        )
        assertEquals(0.2, ExportScale.traceWorkingScale(scale, 4000, 3000, 2000, 1500, 800, 600, false)!!, 1e-12)
        assertEquals(0.1, ExportScale.traceWorkingScale(scale, 1200, 900, 1200, 900, 1200, 900, false)!!, 1e-12)
    }

    @Test
    fun anEngineRectificationOrAnUnknownPhotoEndsThePhotoScale() {
        val scale = ExportScale.scaleFromReference(400.0, 40.0)
        assertNull(ExportScale.traceWorkingScale(scale, 1200, 900, 1200, 900, 1200, 900, rectified = true))
        assertNull(ExportScale.traceWorkingScale(scale, 0, 0, 1200, 900, 1200, 900, rectified = false))
        assertNull(ExportScale.traceWorkingScale(null, 1200, 900, 1200, 900, 1200, 900, rectified = false))
    }
}
