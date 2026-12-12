package com.offlinetracer.imaging

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class PageQuadGuess(
    val corners: List<PagePoint>,
    val fill: Double,
    val frameShare: Double,
    val edgeSupport: Double,
)

object PageCornerGuess {

    const val GUESS_EDGE_PX = 480

    const val MIN_FILL = 0.85

    const val MIN_FRAME_SHARE = 0.15

    const val MIN_EDGE_SUPPORT = 0.85

    const val MIN_CONTRAST = 12.0

    const val CLOSE_FRACTION = 1.0 / 120.0

    const val EDGE_SAMPLES = 32

    fun resampleGrey(plane: PageGrey, width: Int, height: Int): PageGrey {
        val data = ByteArray(width * height)
        for (y in 0 until height) {
            val sourceTop = (y * plane.height) / height
            val sourceBottom = max(sourceTop + 1, ((y + 1) * plane.height) / height)
            for (x in 0 until width) {
                val sourceLeft = (x * plane.width) / width
                val sourceRight = max(sourceLeft + 1, ((x + 1) * plane.width) / width)
                var total = 0.0
                var count = 0
                for (sy in sourceTop until sourceBottom) {
                    for (sx in sourceLeft until sourceRight) {
                        total += plane.at(sy * plane.width + sx)
                        count += 1
                    }
                }
                data[y * width + x] = PageRectify.clampToByte(if (count > 0) total / count else 0.0).toByte()
            }
        }
        return PageGrey(data, width, height)
    }

    fun contrastStdDev(plane: PageGrey): Double {
        val length = plane.data.size
        if (length == 0) return 0.0
        var sum = 0.0
        for (index in 0 until length) sum += plane.at(index)
        val mean = sum / length
        var squares = 0.0
        for (index in 0 until length) {
            val delta = plane.at(index) - mean
            squares += delta * delta
        }
        return sqrt(squares / length)
    }

    private fun closeBrightMask(mask: ByteArray, width: Int, height: Int, radius: Int): ByteArray {
        if (radius < 1) return mask

        fun boxPass(source: ByteArray, keep: (Double, Double) -> Boolean): ByteArray {
            val stride = width + 1
            val table = DoubleArray(stride * (height + 1))
            for (y in 0 until height) {
                var row = 0.0
                for (x in 0 until width) {
                    row += source[y * width + x].toDouble()
                    table[(y + 1) * stride + x + 1] = table[y * stride + x + 1] + row
                }
            }
            val out = ByteArray(source.size)
            for (y in 0 until height) {
                val top = max(0, y - radius)
                val bottom = min(height - 1, y + radius)
                val topRow = top * stride
                val bottomRow = (bottom + 1) * stride
                for (x in 0 until width) {
                    val left = max(0, x - radius)
                    val right = min(width - 1, x + radius)
                    val sum = table[bottomRow + right + 1] - table[bottomRow + left] -
                        table[topRow + right + 1] + table[topRow + left]
                    val count = ((bottom - top + 1) * (right - left + 1)).toDouble()
                    out[y * width + x] = if (keep(sum, count)) 1.toByte() else 0.toByte()
                }
            }
            return out
        }

        val dilated = boxPass(mask) { sum, _ -> sum > 0.0 }
        return boxPass(dilated) { sum, count -> sum == count }
    }

    fun edgeSupport(
        corners: List<PagePoint>,
        bright: ByteArray,
        width: Int,
        height: Int,
        samples: Int = EDGE_SAMPLES,
    ): Double {
        val centreX = (corners[0].x + corners[1].x + corners[2].x + corners[3].x) / 4
        val centreY = (corners[0].y + corners[1].y + corners[2].y + corners[3].y) / 4
        var weakest = 1.0
        for (edge in 0 until 4) {
            val from = corners[edge]
            val to = corners[(edge + 1) % 4]
            var hits = 0
            var total = 0
            for (step in 1 until samples) {
                val t = step.toDouble() / samples
                val x = from.x + (to.x - from.x) * t
                val y = from.y + (to.y - from.y) * t
                val towardX = centreX - x
                val towardY = centreY - y
                val length = hypot(towardX, towardY)
                if (length < 1) continue
                val px = PageRectify.jsRound(x + (towardX / length) * 2).toInt()
                val py = PageRectify.jsRound(y + (towardY / length) * 2).toInt()
                if (px < 0 || py < 0 || px >= width || py >= height) continue
                total += 1
                if (bright[py * width + px].toInt() == 1) hits += 1
            }
            if (total == 0) return 0.0
            weakest = min(weakest, hits.toDouble() / total)
        }
        return weakest
    }

    private fun shoelaceArea(corners: List<PagePoint>): Double {
        var total = 0.0
        for (index in 0 until 4) {
            val current = corners[index]
            val next = corners[(index + 1) % 4]
            total += current.x * next.y - next.x * current.y
        }
        return abs(total) / 2
    }

    fun guess(plane: PageGrey): PageQuadGuess? {
        if (plane.width < 8 || plane.height < 8) return null

        val scale = min(1.0, GUESS_EDGE_PX.toDouble() / max(plane.width, plane.height))
        val width = max(4, PageRectify.jsRound(plane.width * scale).toInt())
        val height = max(4, PageRectify.jsRound(plane.height * scale).toInt())
        val small = if (scale < 1.0) resampleGrey(plane, width, height) else plane

        if (contrastStdDev(small) < MIN_CONTRAST) return null

        val cut = PageRectify.otsuThreshold(small)
        val raw = ByteArray(small.width * small.height)
        for (index in raw.indices) raw[index] = if (small.at(index) > cut) 1.toByte() else 0.toByte()
        val radius = max(
            1,
            PageRectify.jsRound(min(small.width, small.height) * CLOSE_FRACTION).toInt(),
        )
        val bright = closeBrightMask(raw, small.width, small.height, radius)

        val labels = IntArray(bright.size) { -1 }
        val stack = IntArray(bright.size)
        var stackTop = 0
        var bestArea = 0
        var bestLabel = -1
        var label = 0
        for (seed in bright.indices) {
            if (bright[seed].toInt() == 0 || labels[seed] != -1) continue
            labels[seed] = label
            stack[stackTop++] = seed
            var area = 0
            while (stackTop > 0) {
                val index = stack[--stackTop]
                area += 1
                val x = index % small.width
                val y = (index - x) / small.width
                if (x > 0 && bright[index - 1].toInt() == 1 && labels[index - 1] == -1) {
                    labels[index - 1] = label
                    stack[stackTop++] = index - 1
                }
                if (x < small.width - 1 && bright[index + 1].toInt() == 1 && labels[index + 1] == -1) {
                    labels[index + 1] = label
                    stack[stackTop++] = index + 1
                }
                if (y > 0 && bright[index - small.width].toInt() == 1 && labels[index - small.width] == -1) {
                    labels[index - small.width] = label
                    stack[stackTop++] = index - small.width
                }
                if (y < small.height - 1 &&
                    bright[index + small.width].toInt() == 1 &&
                    labels[index + small.width] == -1
                ) {
                    labels[index + small.width] = label
                    stack[stackTop++] = index + small.width
                }
            }
            if (area > bestArea) {
                bestArea = area
                bestLabel = label
            }
            label += 1
        }
        if (bestLabel == -1 || bestArea < 16) return null

        var topLeft = PagePoint(0.0, 0.0)
        var topRight = PagePoint(0.0, 0.0)
        var bottomRight = PagePoint(0.0, 0.0)
        var bottomLeft = PagePoint(0.0, 0.0)
        var minSum = Double.POSITIVE_INFINITY
        var maxSum = Double.NEGATIVE_INFINITY
        var minDiff = Double.POSITIVE_INFINITY
        var maxDiff = Double.NEGATIVE_INFINITY
        for (index in labels.indices) {
            if (labels[index] != bestLabel) continue
            val x = index % small.width
            val y = (index - x) / small.width
            if (x + y < minSum) {
                minSum = (x + y).toDouble()
                topLeft = PagePoint(x.toDouble(), y.toDouble())
            }
            if (x + y > maxSum) {
                maxSum = (x + y).toDouble()
                bottomRight = PagePoint(x.toDouble(), y.toDouble())
            }
            if (x - y > maxDiff) {
                maxDiff = (x - y).toDouble()
                topRight = PagePoint(x.toDouble(), y.toDouble())
            }
            if (x - y < minDiff) {
                minDiff = (x - y).toDouble()
                bottomLeft = PagePoint(x.toDouble(), y.toDouble())
            }
        }

        val ordered = PageRectify.orderCorners(listOf(topLeft, topRight, bottomRight, bottomLeft))
            ?: return null
        val quadArea = shoelaceArea(ordered)
        if (quadArea <= 0) return null

        val fill = bestArea / quadArea
        val frameShare = quadArea / (small.width.toDouble() * small.height)
        val support = edgeSupport(ordered, bright, small.width, small.height)
        if (fill < MIN_FILL ||
            frameShare < MIN_FRAME_SHARE ||
            support < MIN_EDGE_SUPPORT
        ) {
            return null
        }

        val back = 1 / (if (scale < 1.0) scale else 1.0)
        val lifted = PageRectify.orderCorners(
            ordered.map { PagePoint((it.x + 0.5) * back, (it.y + 0.5) * back) },
        ) ?: return null
        return PageQuadGuess(corners = lifted, fill = fill, frameShare = frameShare, edgeSupport = support)
    }
}
