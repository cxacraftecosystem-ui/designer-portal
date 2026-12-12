package com.offlinetracer.models

import kotlin.math.min

fun interface TensorRunner {
    fun run(input: FloatArray, channels: Int, height: Int, width: Int): FloatArray
}

class TileAxis(
    @JvmField val origins: IntArray,
    @JvmField val size: Int,
    @JvmField val padded: Int,
    @JvmField val weights: Array<DoubleArray>,
)

class TilePlan(
    @JvmField val width: Int,
    @JvmField val height: Int,
    @JvmField val x: TileAxis,
    @JvmField val y: TileAxis,
) {
    val count: Int get() = x.origins.size * y.origins.size
}

class TileVisit(
    @JvmField val index: Int,
    @JvmField val row: Int,
    @JvmField val column: Int,
    @JvmField val x0: Int,
    @JvmField val y0: Int,
)

object Tiles {

    private fun roundUp(value: Int, multiple: Int): Int = (value + multiple - 1) / multiple * multiple

    private fun origins(length: Int, tile: Int, overlap: Int): IntArray {
        if (length <= tile) return intArrayOf(0)
        val stride = tile - overlap
        val out = ArrayList<Int>()
        var o = 0
        while (true) {
            if (o + tile >= length) {
                out.add(length - tile)
                return out.toIntArray()
            }
            out.add(o)
            o += stride
        }
    }

    private fun axis(length: Int, tile: Int, overlap: Int, multiple: Int): TileAxis {
        val starts = origins(length, tile, overlap)
        val size = min(length, tile)
        val padded = if (length <= tile) roundUp(length, multiple) else tile
        val raw = Array(starts.size) { i ->
            DoubleArray(size) { t ->
                var v = 1.0
                if (i > 0) v = min(v, (t + 0.5) / overlap)
                if (i < starts.size - 1) v = min(v, (size - t - 0.5) / overlap)
                v
            }
        }
        val total = DoubleArray(length)
        for (i in starts.indices) for (t in 0 until size) total[starts[i] + t] += raw[i][t]
        val weights = Array(starts.size) { i -> DoubleArray(size) { t -> raw[i][t] / total[starts[i] + t] } }
        return TileAxis(starts, size, padded, weights)
    }

    fun plan(width: Int, height: Int, tile: Int, overlap: Int, multiple: Int): TilePlan {
        require(width > 0 && height > 0) { "A tiled run needs an image with pixels" }
        require(tile % multiple == 0 && overlap * 2 < tile) { "The tile size does not fit the model" }
        return TilePlan(width, height, axis(width, tile, overlap, multiple), axis(height, tile, overlap, multiple))
    }

    fun visits(plan: TilePlan): List<TileVisit> {
        val out = ArrayList<TileVisit>(plan.count)
        var index = 0
        for (row in plan.y.origins.indices) {
            for (column in plan.x.origins.indices) {
                out.add(TileVisit(index++, row, column, plan.x.origins[column], plan.y.origins[row]))
            }
        }
        return out
    }
}
