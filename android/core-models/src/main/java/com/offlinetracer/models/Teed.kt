package com.offlinetracer.models

import com.offlinetracer.imaging.EdgeModel
import com.offlinetracer.imaging.GrayF
import com.offlinetracer.imaging.LearnedSpec
import kotlin.math.min

object Teed {

    private val MEANS = doubleArrayOf(LearnedSpec.EDGE_MEAN_B, LearnedSpec.EDGE_MEAN_G, LearnedSpec.EDGE_MEAN_R)

    fun tileInput(src: GrayF, x0: Int, y0: Int, width: Int, height: Int): FloatArray {
        val plane = width * height
        val out = FloatArray(plane * 3)
        val w = src.width
        val h = src.height
        for (ty in 0 until height) {
            val sy = min(y0 + ty, h - 1)
            for (tx in 0 until width) {
                val sx = min(x0 + tx, w - 1)
                val g = src.data[sy * w + sx].toDouble() * 255.0
                val i = ty * width + tx
                out[i] = (g - MEANS[0]).toFloat()
                out[plane + i] = (g - MEANS[1]).toFloat()
                out[2 * plane + i] = (g - MEANS[2]).toFloat()
            }
        }
        return out
    }

    fun edges(
        src: GrayF,
        run: TensorRunner,
        check: () -> Unit = {},
        tile: Int = LearnedSpec.EDGE_TILE,
        overlap: Int = LearnedSpec.EDGE_OVERLAP,
    ): GrayF {
        val plan = Tiles.plan(src.width, src.height, tile, overlap, LearnedSpec.EDGE_MULTIPLE)
        val data = FloatArray(src.width * src.height)
        val pw = plan.x.padded
        val ph = plan.y.padded
        for (visit in Tiles.visits(plan)) {
            check()
            val prob = run.run(tileInput(src, visit.x0, visit.y0, pw, ph), 3, ph, pw)
            check(prob.size >= pw * ph) { "the edge model returned ${prob.size} values for a ${pw}x$ph tile" }
            val wx = plan.x.weights[visit.column]
            val wy = plan.y.weights[visit.row]
            for (ty in 0 until plan.y.size) {
                val rowWeight = wy[ty]
                val base = (visit.y0 + ty) * plan.width + visit.x0
                for (tx in 0 until plan.x.size) {
                    data[base + tx] = (data[base + tx].toDouble() + prob[ty * pw + tx].toDouble() * (wx[tx] * rowWeight)).toFloat()
                }
            }
        }
        check()
        return GrayF(src.width, src.height, data)
    }
}

class TeedEdgeModel(
    private val runner: TensorRunner,
    private val check: () -> Unit = {},
) : EdgeModel {
    override val id: String get() = LearnedSpec.EDGE_MODEL_ID
    override val displayName: String get() = LearnedSpec.EDGE_LABEL
    override val isAvailable: Boolean get() = true

    override fun infer(src: GrayF): GrayF = Teed.edges(src, runner, check)
}
