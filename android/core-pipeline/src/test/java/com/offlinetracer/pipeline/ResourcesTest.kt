package com.offlinetracer.pipeline

import com.offlinetracer.imaging.GrayF
import com.offlinetracer.imaging.Mask
import com.offlinetracer.imaging.RgbaImage
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ResourcesTest {

    @Test
    fun anImageBombIsRefusedWithASentenceThatSaysWhatToDo() {
        assertNull(Resources.decodeRefusal(4000, 3000))
        val side = ceil(sqrt(ResourceSpec.MAX_SOURCE_PIXELS.toDouble())).toInt() + 1
        val refusal = Resources.decodeRefusal(side, side)
        assertEquals(
            ResourceSpec.TOO_LARGE.replace("{width}", "$side").replace("{height}", "$side")
                .replace("{edge}", "${ResourceSpec.SUGGESTED_LONG_EDGE}"),
            refusal,
        )
        assertTrue(refusal!!.contains("${ResourceSpec.SUGGESTED_LONG_EDGE} px on the long side"))
        assertNotNull(Resources.decodeRefusal((ResourceSpec.MAX_SOURCE_EDGE + 1).toInt(), 10))
    }

    @Test
    fun theMemoryModelIsTheFittedOneAndRefusesInTheSharedWording() {
        for ((engine, perWorking) in ResourceSpec.MODEL_PER_WORKING_PIXEL) {
            assertTrue(perWorking > 0, "$engine has no fitted bytes per pixel")
            val s = 2000L * 1500L
            val w = Resources.workingPixelsFor(2000, 1500, 1024)
            val transient = max(ResourceSpec.MODEL_PER_PROXY_PIXEL * Resources.proxyPixels(s), perWorking * w)
            val expected = ceil((ResourceSpec.MODEL_PER_SOURCE_PIXEL * s + transient) * ResourceSpec.MODEL_MARGIN).toLong()
            assertEquals(expected, Resources.predictPeakBytes(engine, s, w))
        }
        assertEquals(1024L * 768L, Resources.workingPixelsFor(2000, 1500, 1024))
        assertNull(Resources.memoryRefusal(100L * 1048576L, 200L * 1048576L))
        assertEquals(
            ResourceSpec.REFUSAL.replace("{need}", "300").replace("{have}", "200"),
            Resources.memoryRefusal(300L * 1048576L, 200L * 1048576L),
        )
        assertEquals(ResourceSpec.WEB_DEFAULT_BUDGET_BYTES, Resources.webBudgetBytes(null))
        assertEquals(ResourceSpec.WEB_MAX_BUDGET_BYTES, Resources.webBudgetBytes(64.0))
    }

    @Test
    fun theWorkingSetHoldsEachBufferUntilItsLastReader() {
        val ws = WorkingSet()
        val frames = FramePixels(proxy = 100, source = 100, scaled = 100, working = 100)
        val src = RgbaImage(10, 10)
        assertEquals(400L + 44L * 100L, ws.measure("orient", src, Resources.scratchBytes("orient", "on", frames)))
        val gray = GrayF(10, 10)
        assertEquals(800L, ws.measure("grayscale", gray, 0L))
        val denoised = GrayF(10, 10)
        assertEquals(1200L + 800L, ws.measure("denoise", denoised, Resources.scratchBytes("denoise", "BILATERAL", frames)))
        assertEquals(800L, ws.measure("contrast", denoised, 0L))
        assertEquals(900L, ws.measure("binarise", Mask(10, 10), 0L))
        assertEquals(4800L, ws.peakBytes)
        assertEquals(0L, Resources.scratchBytes("denoise", "off", frames))
    }
}
