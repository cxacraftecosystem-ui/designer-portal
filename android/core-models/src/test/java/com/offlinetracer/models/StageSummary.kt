package com.offlinetracer.models

import com.offlinetracer.imaging.GrayF
import com.offlinetracer.imaging.Mask
import com.offlinetracer.imaging.RgbaImage
import com.offlinetracer.vector.VecDocument
import com.offlinetracer.vector.VecPath
import com.offlinetracer.vector.VecSeg
import com.offlinetracer.vector.VecShape
import java.security.MessageDigest
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.test.fail
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

object StageSummary {

    private const val CURVE_STEPS = 16
    private val QUANTILES = listOf(0.01, 0.05, 0.25, 0.5, 0.75, 0.95, 0.99)

    fun of(output: Any?): JsonObject = when (output) {
        null -> buildJsonObject { put("kind", "none") }
        is RgbaImage -> {
            val luma = DoubleArray(output.pixels.size) {
                val px = output.pixels[it]
                (((px ushr 16) and 255) + ((px ushr 8) and 255) + (px and 255)) / 765.0
            }
            moments("rgba", output.width, output.height, luma)
        }
        is GrayF -> moments("gray", output.width, output.height, DoubleArray(output.data.size) { output.data[it].toDouble() })
        is Mask -> {
            val bytes = ByteArray(output.data.size) { if (output.data[it]) 1 else 0 }
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            buildJsonObject {
                put("kind", "mask")
                put("width", output.width)
                put("height", output.height)
                put("count", bytes.count { it.toInt() != 0 })
                put("components", components(bytes, output.width, output.height))
                put("hash", digest.joinToString("") { "%02x".format(it) }.substring(0, 16))
            }
        }
        is VecDocument -> {
            val g = geometry(output.layers.flatMap { it.shapes }.map { it.path })
            buildJsonObject {
                put("kind", "document")
                put("width", output.width.toDouble())
                put("height", output.height.toDouble())
                for ((k, v) in g) put(k, v)
            }
        }
        is List<*> -> {
            val g = geometry(output.filterIsInstance<VecShape>().map { it.path })
            buildJsonObject {
                put("kind", "shapes")
                for ((k, v) in g) put(k, v)
            }
        }
        else -> fail("a stage produced ${output::class.simpleName}, which the summary does not know")
    }

    private fun moments(kind: String, width: Int, height: Int, values: DoubleArray): JsonObject {
        val n = values.size
        var sum = 0.0
        for (v in values) sum += v
        val mean = sum / n
        var sq = 0.0
        for (v in values) sq += (v - mean) * (v - mean)
        val sorted = values.copyOf()
        sorted.sort()
        return buildJsonObject {
            put("kind", kind)
            put("width", width)
            put("height", height)
            put("mean", mean)
            put("std", sqrt(sq / n))
            put("q", JsonArray(QUANTILES.map { JsonPrimitive(sorted[floor(it * (n - 1)).toInt()]) }))
        }
    }

    private fun components(data: ByteArray, width: Int, height: Int): Int {
        val seen = BooleanArray(data.size)
        val stack = IntArray(data.size)
        var count = 0
        for (start in data.indices) {
            if (data[start].toInt() == 0 || seen[start]) continue
            count++
            var top = 0
            stack[top++] = start
            seen[start] = true
            while (top > 0) {
                val i = stack[--top]
                val x = i % width
                val y = i / width
                for (dy in -1..1) {
                    val ny = y + dy
                    if (ny < 0 || ny >= height) continue
                    for (dx in -1..1) {
                        val nx = x + dx
                        if (nx < 0 || nx >= width) continue
                        val j = ny * width + nx
                        if (data[j].toInt() != 0 && !seen[j]) {
                            seen[j] = true
                            stack[top++] = j
                        }
                    }
                }
            }
        }
        return count
    }

    private fun samples(p: VecPath): DoubleArray {
        val out = ArrayList<Double>()
        out.add(p.start.x.toDouble())
        out.add(p.start.y.toDouble())
        var cx = p.start.x.toDouble()
        var cy = p.start.y.toDouble()
        for (s in p.segments) {
            when (s) {
                is VecSeg.Line -> {
                    out.add(s.to.x.toDouble())
                    out.add(s.to.y.toDouble())
                }
                is VecSeg.Cubic -> for (k in 1..CURVE_STEPS) {
                    val t = k.toDouble() / CURVE_STEPS
                    val u = 1 - t
                    out.add(u * u * u * cx + 3 * u * u * t * s.c1.x + 3 * u * t * t * s.c2.x + t * t * t * s.to.x)
                    out.add(u * u * u * cy + 3 * u * u * t * s.c1.y + 3 * u * t * t * s.c2.y + t * t * t * s.to.y)
                }
                is VecSeg.Quad -> for (k in 1..CURVE_STEPS) {
                    val t = k.toDouble() / CURVE_STEPS
                    val u = 1 - t
                    out.add(u * u * cx + 2 * u * t * s.c.x + t * t * s.to.x)
                    out.add(u * u * cy + 2 * u * t * s.c.y + t * t * s.to.y)
                }
            }
            cx = s.to.x.toDouble()
            cy = s.to.y.toDouble()
        }
        if (p.closed && p.segments.isNotEmpty()) {
            out.add(p.start.x.toDouble())
            out.add(p.start.y.toDouble())
        }
        return out.toDoubleArray()
    }

    private fun geometry(paths: List<VecPath>): Map<String, JsonElement> {
        var nodes = 0
        var length = 0.0
        var minX = Double.POSITIVE_INFINITY
        var minY = Double.POSITIVE_INFINITY
        var maxX = Double.NEGATIVE_INFINITY
        var maxY = Double.NEGATIVE_INFINITY
        for (path in paths) {
            nodes += 1 + path.segments.size
            val pts = samples(path)
            var i = 0
            while (i < pts.size) {
                minX = min(minX, pts[i])
                minY = min(minY, pts[i + 1])
                maxX = max(maxX, pts[i])
                maxY = max(maxY, pts[i + 1])
                if (i >= 2) length += hypot(pts[i] - pts[i - 2], pts[i + 1] - pts[i - 1])
                i += 2
            }
        }
        val bbox = if (paths.isEmpty()) listOf(0.0, 0.0, 0.0, 0.0) else listOf(minX, minY, maxX, maxY)
        return linkedMapOf(
            "paths" to JsonPrimitive(paths.size),
            "nodes" to JsonPrimitive(nodes),
            "length" to JsonPrimitive(length),
            "bbox" to JsonArray(bbox.map { JsonPrimitive(it) }),
        )
    }
}
