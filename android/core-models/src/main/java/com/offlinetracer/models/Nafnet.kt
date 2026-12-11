package com.offlinetracer.models

import com.offlinetracer.imaging.LearnedSpec
import com.offlinetracer.imaging.RgbaImage
import kotlin.math.min

class LearnedBudgetException(
    val estimateMs: Double,
    val budgetMs: Long,
) : RuntimeException("The learned denoiser would take about ${Math.ceil(estimateMs / 1000.0).toLong()} s here, over its ${budgetMs / 1000} s budget")

class DenoiseRun(
    @JvmField val image: RgbaImage,
    @JvmField val tiles: Int,
    @JvmField val firstTileMs: Double,
    @JvmField val estimateMs: Double,
    @JvmField val millis: Double,
)

class DenoiseProbe(
    @JvmField val tiles: Int,
    @JvmField val firstTileMs: Double,
    @JvmField val estimateMs: Double,
    @JvmField val budgetMs: Long,
) {
    val withinBudget: Boolean get() = estimateMs <= budgetMs
}

object Nafnet {

    private fun nowMs(): Double = System.nanoTime() / 1_000_000.0

    fun plan(width: Int, height: Int, tile: Int = LearnedSpec.DENOISE_TILE, overlap: Int = LearnedSpec.DENOISE_OVERLAP): TilePlan =
        Tiles.plan(width, height, tile, overlap, LearnedSpec.DENOISE_MULTIPLE)

    fun tileInput(image: RgbaImage, x0: Int, y0: Int, width: Int, height: Int): FloatArray {
        val plane = width * height
        val out = FloatArray(plane * 3)
        val w = image.width
        val h = image.height
        val px = image.pixels
        for (ty in 0 until height) {
            val sy = min(y0 + ty, h - 1)
            for (tx in 0 until width) {
                val v = px[sy * w + min(x0 + tx, w - 1)]
                val i = ty * width + tx
                out[i] = (((v ushr 16) and 0xff) / 255.0).toFloat()
                out[plane + i] = (((v ushr 8) and 0xff) / 255.0).toFloat()
                out[2 * plane + i] = ((v and 0xff) / 255.0).toFloat()
            }
        }
        return out
    }

    private fun byte(v: Float): Int {
        val d = v.toDouble()
        return Math.round((if (d < 0.0) 0.0 else if (d > 1.0) 1.0 else d) * 255.0).toInt()
    }

    private fun flush(band: FloatArray, bandRows: Int, src: RgbaImage, out: IntArray, top: Int, rows: Int) {
        val w = src.width
        val plane = w * bandRows
        val px = src.pixels
        for (y in 0 until rows) {
            for (x in 0 until w) {
                val i = y * w + x
                val o = (top + y) * w + x
                out[o] = (px[o] and 0xff000000.toInt()) or (byte(band[i]) shl 16) or (byte(band[plane + i]) shl 8) or byte(band[2 * plane + i])
            }
        }
    }

    private fun shift(band: FloatArray, width: Int, rows: Int, by: Int) {
        val plane = width * rows
        for (c in 0 until 3) {
            val base = c * plane
            System.arraycopy(band, base + by * width, band, base, plane - by * width)
            java.util.Arrays.fill(band, base + plane - by * width, base + plane, 0f)
        }
    }

    fun denoise(
        image: RgbaImage,
        run: TensorRunner,
        check: () -> Unit = {},
        onTile: (Int, Int) -> Unit = { _, _ -> },
        budgetMs: Long? = null,
        tile: Int = LearnedSpec.DENOISE_TILE,
        overlap: Int = LearnedSpec.DENOISE_OVERLAP,
    ): DenoiseRun {
        val plan = plan(image.width, image.height, tile, overlap)
        val w = plan.width
        val rows = plan.y.size
        val pw = plan.x.padded
        val ph = plan.y.padded
        val band = FloatArray(3 * w * rows)
        val plane = w * rows
        val out = IntArray(w * plan.height)
        val started = nowMs()
        var firstTileMs = 0.0
        var estimateMs = 0.0
        var top = plan.y.origins[0]
        for (visit in Tiles.visits(plan)) {
            check()
            if (visit.y0 != top) {
                flush(band, rows, image, out, top, visit.y0 - top)
                shift(band, w, rows, visit.y0 - top)
                top = visit.y0
            }
            val tileStarted = nowMs()
            val rgb = run.run(tileInput(image, visit.x0, visit.y0, pw, ph), 3, ph, pw)
            check(rgb.size >= 3 * pw * ph) { "the denoiser returned ${rgb.size} values for a ${pw}x$ph tile" }
            if (visit.index == 0) {
                firstTileMs = nowMs() - tileStarted
                estimateMs = firstTileMs * plan.count
                if (budgetMs != null && estimateMs > budgetMs) throw LearnedBudgetException(estimateMs, budgetMs)
            }
            val wx = plan.x.weights[visit.column]
            val wy = plan.y.weights[visit.row]
            val tilePlane = pw * ph
            for (c in 0 until 3) {
                for (ty in 0 until rows) {
                    val rowWeight = wy[ty]
                    val base = c * plane + (visit.y0 - top + ty) * w + visit.x0
                    val from = c * tilePlane + ty * pw
                    for (tx in 0 until plan.x.size) {
                        band[base + tx] = (band[base + tx].toDouble() + rgb[from + tx].toDouble() * (wx[tx] * rowWeight)).toFloat()
                    }
                }
            }
            onTile(visit.index + 1, plan.count)
        }
        check()
        flush(band, rows, image, out, top, rows)
        return DenoiseRun(RgbaImage(w, plan.height, out), plan.count, firstTileMs, estimateMs, nowMs() - started)
    }

    fun probe(width: Int, height: Int, run: TensorRunner, budgetMs: Long): DenoiseProbe {
        val plan = plan(width, height)
        val pw = plan.x.padded
        val ph = plan.y.padded
        val input = FloatArray(3 * pw * ph) { i -> (((i.toLong() * 2654435761L) and 0xffffffffL) ushr 24).toFloat() / 255f }
        val started = nowMs()
        run.run(input, 3, ph, pw)
        val firstTileMs = nowMs() - started
        return DenoiseProbe(plan.count, firstTileMs, firstTileMs * plan.count, budgetMs)
    }
}
