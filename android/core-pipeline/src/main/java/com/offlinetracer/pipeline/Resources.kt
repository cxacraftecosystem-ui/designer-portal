package com.offlinetracer.pipeline

import com.offlinetracer.imaging.ClassifierSpec
import com.offlinetracer.imaging.GrayF
import com.offlinetracer.imaging.Mask
import com.offlinetracer.imaging.RgbaImage
import com.offlinetracer.vector.VecDocument
import com.offlinetracer.vector.VecShape
import java.util.IdentityHashMap
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

class FramePixels(
    var proxy: Long = 0L,
    var source: Long = 0L,
    var scaled: Long = 0L,
    var working: Long = 0L,
) {
    fun of(kind: String): Long = when (kind) {
        "proxy" -> proxy
        "source" -> source
        "scaled" -> scaled
        else -> working
    }
}

class WorkingSet {
    private class Held(val bytes: Long, var until: Int)

    private val live = IdentityHashMap<Any, Held>()

    var peakBytes: Long = 0L
        private set

    fun measure(stageId: String, output: Any?, scratch: Long): Long {
        val index = Resources.STAGE_ORDER.indexOf(stageId)
        if (output != null) {
            val until = Resources.STAGE_ORDER.indexOf(ResourceSpec.LAST_READER[stageId] ?: stageId)
            val held = live[output]
            if (held == null) live[output] = Held(Resources.bytesOf(output), until)
            else held.until = max(held.until, until)
        }
        var total = scratch
        for (entry in live.values) total += entry.bytes
        live.values.removeIf { it.until <= index }
        if (total > peakBytes) peakBytes = total
        return total
    }
}

object Resources {
    private const val MEBIBYTE = 1024.0 * 1024.0
    private const val GIBIBYTE = 1024.0 * 1024.0 * 1024.0

    val STAGE_ORDER: List<String> = ResourceSpec.LAST_READER.keys.toList()

    private fun nodesOf(shapes: List<*>): Long {
        var n = 0L
        for (shape in shapes) if (shape is VecShape) n += 1L + shape.path.segments.size
        return n
    }

    fun bytesOf(buffer: Any?): Long = when (buffer) {
        is RgbaImage -> ResourceSpec.RGBA_BYTES * buffer.width * buffer.height
        is GrayF -> ResourceSpec.GRAY_BYTES * buffer.width * buffer.height
        is Mask -> ResourceSpec.MASK_BYTES * buffer.width * buffer.height
        is VecDocument -> {
            var n = 0L
            for (layer in buffer.layers) n += nodesOf(layer.shapes)
            ResourceSpec.NODE_BYTES * n
        }
        is List<*> -> ResourceSpec.NODE_BYTES * nodesOf(buffer)
        else -> 0L
    }

    fun proxyPixels(sourcePixels: Long): Long =
        min(sourcePixels, ClassifierSpec.PROXY_LONG_EDGE.toLong() * ClassifierSpec.PROXY_LONG_EDGE.toLong())

    fun scratchBytes(stageId: String, variant: String, frames: FramePixels): Long {
        val perPixel = ResourceSpec.SCRATCH[stageId]?.get(variant) ?: 0L
        if (perPixel == 0L) return 0L
        return perPixel * frames.of(ResourceSpec.FRAMES[stageId] ?: "working")
    }

    fun workingPixelsFor(width: Int, height: Int, longEdge: Int): Long {
        val scale = min(1.0, longEdge.toDouble() / max(1, max(width, height)).toDouble())
        if (scale >= 1.0) return width.toLong() * height.toLong()
        val w = max(1L, Math.round(width * scale))
        val h = max(1L, Math.round(height * scale))
        return w * h
    }

    fun predictPeakBytes(engine: String, sourcePixels: Long, workingPixels: Long): Long {
        val perWorking = ResourceSpec.MODEL_PER_WORKING_PIXEL[engine]
            ?: ResourceSpec.MODEL_PER_WORKING_PIXEL.values.max()
        val transient = max(ResourceSpec.MODEL_PER_PROXY_PIXEL * proxyPixels(sourcePixels), perWorking * workingPixels)
        val logical = ResourceSpec.MODEL_PER_SOURCE_PIXEL * sourcePixels + transient
        return ceil(logical * ResourceSpec.MODEL_MARGIN).toLong()
    }

    fun megabytes(bytes: Long): Long = if (bytes <= 0L) 0L else (bytes / MEBIBYTE).roundToLong()

    fun memoryRefusal(needBytes: Long, spareBytes: Long): String? {
        if (needBytes <= spareBytes) return null
        return ResourceSpec.REFUSAL
            .replace("{need}", megabytes(needBytes).toString())
            .replace("{have}", megabytes(spareBytes).toString())
    }

    fun webBudgetBytes(deviceMemoryGiB: Double?): Long {
        if (deviceMemoryGiB == null || !deviceMemoryGiB.isFinite() || deviceMemoryGiB <= 0.0) {
            return ResourceSpec.WEB_DEFAULT_BUDGET_BYTES
        }
        val share = floor(deviceMemoryGiB * GIBIBYTE * ResourceSpec.WEB_DEVICE_MEMORY_FRACTION).toLong()
        return min(ResourceSpec.WEB_MAX_BUDGET_BYTES, share)
    }

    fun decodeRefusal(width: Int, height: Int): String? {
        val pixels = width.toLong() * height.toLong()
        if (pixels <= ResourceSpec.MAX_SOURCE_PIXELS && max(width, height) <= ResourceSpec.MAX_SOURCE_EDGE) return null
        return ResourceSpec.TOO_LARGE
            .replace("{width}", width.toString())
            .replace("{height}", height.toString())
            .replace("{edge}", ResourceSpec.SUGGESTED_LONG_EDGE.toString())
    }

    fun unreadableSizeSentence(): String = ResourceSpec.UNREADABLE
}
