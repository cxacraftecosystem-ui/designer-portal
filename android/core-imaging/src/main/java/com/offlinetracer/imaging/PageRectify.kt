package com.offlinetracer.imaging

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class PagePoint(val x: Double, val y: Double)

class PageGrey(@JvmField val data: ByteArray, @JvmField val width: Int, @JvmField val height: Int) {
    fun at(index: Int): Int = data[index].toInt() and 0xFF
}

data class PageHomography(
    val h11: Double, val h12: Double, val h13: Double,
    val h21: Double, val h22: Double, val h23: Double,
    val h31: Double, val h32: Double, val h33: Double,
) {
    val allFinite: Boolean
        get() = h11.isFinite() && h12.isFinite() && h13.isFinite() &&
            h21.isFinite() && h22.isFinite() && h23.isFinite() &&
            h31.isFinite() && h32.isFinite() && h33.isFinite()
}

class PageIntegral(@JvmField val sum: DoubleArray, @JvmField val squares: DoubleArray, @JvmField val stride: Int)

data class PagePlateOptions(
    val aspect: Double? = null,
    val maxEdge: Int = PageRectify.RECTIFY_MAX_EDGE_PX,
    val lineArt: Boolean = true,
    val window: Int? = null,
    val k: Double = PageRectify.SAUVOLA_K,
    val r: Double = PageRectify.SAUVOLA_R,
)

sealed interface PagePlate {

    class Done(val plane: PageGrey) : PagePlate

    object NotASheet : PagePlate

    object Collinear : PagePlate
}

object PageRectify {

    const val RECTIFY_MAX_EDGE_PX = 1600

    const val SAUVOLA_K = 0.2

    const val SAUVOLA_R = 128.0

    const val SAUVOLA_WINDOW_FRACTION = 1.0 / 24.0

    const val SAUVOLA_MIN_WINDOW = 15

    const val OUTSIDE_VALUE = 255.0

    const val COLLINEAR_SIN = 0.02

    private fun finite(vararg values: Double): Boolean {
        for (value in values) if (!value.isFinite()) return false
        return true
    }

    private fun pointsFinite(points: List<PagePoint>): Boolean {
        for (point in points) if (!finite(point.x, point.y)) return false
        return true
    }

    fun jsRound(value: Double): Double {
        if (!value.isFinite()) return value
        val floored = floor(value)
        val rounded = if (value - floored >= 0.5) floored + 1.0 else floored
        if (rounded == 0.0 && (value < 0.0 || 1.0 / value < 0.0)) return -0.0
        return rounded
    }

    fun clampToByte(value: Double): Int {
        if (value.isNaN()) return 0
        if (value <= 0.0) return 0
        if (value >= 255.0) return 255
        val f = floor(value)
        return when {
            f + 0.5 < value -> (f + 1).toInt()
            value < f + 0.5 -> f.toInt()
            f.toInt() % 2 != 0 -> (f + 1).toInt()
            else -> f.toInt()
        }
    }

    private fun distanceBetween(a: PagePoint, b: PagePoint): Double = DetMath.hypot(b.x - a.x, b.y - a.y)

    private fun sineAt(a: PagePoint, b: PagePoint, c: PagePoint): Double {
        val ax = a.x - b.x
        val ay = a.y - b.y
        val cx = c.x - b.x
        val cy = c.y - b.y
        val lengths = DetMath.hypot(ax, ay) * DetMath.hypot(cx, cy)
        if (lengths == 0.0) return 0.0
        return abs(ax * cy - ay * cx) / lengths
    }

    private fun solveLinearSystem(matrix: List<DoubleArray>, rhs: DoubleArray): DoubleArray? {
        val n = rhs.size
        if (matrix.size != n) return null
        val a = Array(n) { matrix[it].copyOf() }
        val b = rhs.copyOf()
        for (row in a) {
            if (row.size != n) return null
            if (!row.all { it.isFinite() }) return null
        }
        if (!b.all { it.isFinite() }) return null

        for (column in 0 until n) {
            var pivotRow = column
            for (row in column + 1 until n) {
                if (abs(a[row][column]) > abs(a[pivotRow][column])) pivotRow = row
            }
            val pivot = a[pivotRow][column]
            if (pivot == 0.0) return null
            if (pivotRow != column) {
                val swap = a[pivotRow]
                a[pivotRow] = a[column]
                a[column] = swap
                val swapB = b[pivotRow]
                b[pivotRow] = b[column]
                b[column] = swapB
            }
            for (row in column + 1 until n) {
                val factor = a[row][column] / a[column][column]
                if (factor == 0.0) continue
                for (k in column until n) a[row][k] -= factor * a[column][k]
                b[row] -= factor * b[column]
            }
        }

        val x = DoubleArray(n)
        for (row in n - 1 downTo 0) {
            var sum = b[row]
            for (column in row + 1 until n) sum -= a[row][column] * x[column]
            x[row] = sum / a[row][row]
        }
        if (!x.all { it.isFinite() }) return null
        return x
    }

    fun applyHomography(h: PageHomography, point: PagePoint): PagePoint {
        val w = h.h31 * point.x + h.h32 * point.y + h.h33
        return PagePoint(
            x = (h.h11 * point.x + h.h12 * point.y + h.h13) / w,
            y = (h.h21 * point.x + h.h22 * point.y + h.h23) / w,
        )
    }

    fun solveHomography(from: List<PagePoint>, to: List<PagePoint>): PageHomography? {
        if (from.size != 4 || to.size != 4) return null
        if (!pointsFinite(from) || !pointsFinite(to)) return null

        for (i in 0 until 4) {
            for (j in i + 1 until 4) {
                if (distanceBetween(from[i], from[j]) == 0.0) return null
                if (distanceBetween(to[i], to[j]) == 0.0) return null
            }
        }
        for (i in 0 until 4) {
            for (j in i + 1 until 4) {
                for (k in j + 1 until 4) {
                    if (sineAt(from[i], from[j], from[k]) < COLLINEAR_SIN) return null
                    if (sineAt(to[i], to[j], to[k]) < COLLINEAR_SIN) return null
                }
            }
        }

        val matrix = ArrayList<DoubleArray>(8)
        val rhs = DoubleArray(8)
        for (index in 0 until 4) {
            val x = from[index].x
            val y = from[index].y
            val u = to[index].x
            val v = to[index].y
            matrix.add(doubleArrayOf(x, y, 1.0, 0.0, 0.0, 0.0, -x * u, -y * u))
            rhs[index * 2] = u
            matrix.add(doubleArrayOf(0.0, 0.0, 0.0, x, y, 1.0, -x * v, -y * v))
            rhs[index * 2 + 1] = v
        }
        val solved = solveLinearSystem(matrix, rhs) ?: return null

        val h = PageHomography(
            solved[0], solved[1], solved[2],
            solved[3], solved[4], solved[5],
            solved[6], solved[7], 1.0,
        )
        if (!h.allFinite) return null
        return h
    }

    fun orderCorners(points: List<PagePoint>): List<PagePoint>? {
        if (points.size != 4) return null
        for (point in points) if (!finite(point.x, point.y)) return null

        val centreX = (points[0].x + points[1].x + points[2].x + points[3].x) / 4
        val centreY = (points[0].y + points[1].y + points[2].y + points[3].y) / 4

        val ring = points.sortedBy { StrictMath.atan2(it.y - centreY, it.x - centreX) }

        var start = 0
        for (index in 1 until 4) {
            if (ring[index].x + ring[index].y < ring[start].x + ring[start].y) start = index
        }
        return listOf(ring[start % 4], ring[(start + 1) % 4], ring[(start + 2) % 4], ring[(start + 3) % 4])
    }

    fun rectifiedSize(
        corners: List<PagePoint>,
        maxEdge: Int = RECTIFY_MAX_EDGE_PX,
        aspect: Double? = null,
    ): Pair<Int, Int>? {
        if (corners.size != 4) return null
        if (maxEdge < 1) return null
        for (point in corners) if (!finite(point.x, point.y)) return null
        val (topLeft, topRight, bottomRight, bottomLeft) = corners

        val top = DetMath.hypot(topRight.x - topLeft.x, topRight.y - topLeft.y)
        val bottom = DetMath.hypot(bottomRight.x - bottomLeft.x, bottomRight.y - bottomLeft.y)
        val left = DetMath.hypot(bottomLeft.x - topLeft.x, bottomLeft.y - topLeft.y)
        val right = DetMath.hypot(bottomRight.x - topRight.x, bottomRight.y - topRight.y)

        var width = max(top, bottom)
        var height = max(left, right)
        if (!(width >= 1.0) || !(height >= 1.0)) return null

        if (aspect != null) {
            if (!finite(aspect) || aspect <= 0.0) return null
            if (width / height > aspect) width = height * aspect else height = width / aspect
        }

        val scale = min(1.0, maxEdge.toDouble() / max(width, height))
        return max(1L, jsRound(width * scale).toLong()).toInt() to
            max(1L, jsRound(height * scale).toLong()).toInt()
    }

    fun bilinearSample(plane: PageGrey, x: Double, y: Double, outside: Double = OUTSIDE_VALUE): Double {
        if (!finite(x, y)) return outside
        if (x < -0.5 || y < -0.5 || x > plane.width - 0.5 || y > plane.height - 0.5) return outside

        val x0 = floor(x)
        val y0 = floor(y)
        val fx = x - x0
        val fy = y - y0
        val left = min(max(x0.toInt(), 0), plane.width - 1)
        val right = min(max(x0.toInt() + 1, 0), plane.width - 1)
        val top = min(max(y0.toInt(), 0), plane.height - 1)
        val bottom = min(max(y0.toInt() + 1, 0), plane.height - 1)

        val topLeft = plane.at(top * plane.width + left).toDouble()
        val topRight = plane.at(top * plane.width + right).toDouble()
        val bottomLeft = plane.at(bottom * plane.width + left).toDouble()
        val bottomRight = plane.at(bottom * plane.width + right).toDouble()

        val upper = topLeft + (topRight - topLeft) * fx
        val lower = bottomLeft + (bottomRight - bottomLeft) * fx
        return upper + (lower - upper) * fy
    }

    fun rectifyHomography(corners: List<PagePoint>, width: Int, height: Int): PageHomography? {
        if (corners.size != 4) return null
        if (width < 2 || height < 2) return null
        val destination = listOf(
            PagePoint(0.0, 0.0),
            PagePoint(width - 1.0, 0.0),
            PagePoint(width - 1.0, height - 1.0),
            PagePoint(0.0, height - 1.0),
        )
        return solveHomography(destination, corners)
    }

    fun rectifyPlane(plane: PageGrey, corners: List<PagePoint>, width: Int, height: Int): PageGrey? {
        val homography = rectifyHomography(corners, width, height) ?: return null
        val data = ByteArray(width * height)
        for (y in 0 until height) {
            val rowOffset = y * width
            for (x in 0 until width) {
                val source = applyHomography(homography, PagePoint(x.toDouble(), y.toDouble()))
                data[rowOffset + x] = clampToByte(bilinearSample(plane, source.x, source.y)).toByte()
            }
        }
        return PageGrey(data, width, height)
    }

    fun integralPlanes(plane: PageGrey): PageIntegral {
        val stride = plane.width + 1
        val sum = DoubleArray(stride * (plane.height + 1))
        val squares = DoubleArray(stride * (plane.height + 1))
        for (y in 0 until plane.height) {
            var rowSum = 0.0
            var rowSquares = 0.0
            val source = y * plane.width
            val above = y * stride
            val current = (y + 1) * stride
            for (x in 0 until plane.width) {
                val value = plane.at(source + x).toDouble()
                rowSum += value
                rowSquares += value * value
                sum[current + x + 1] = sum[above + x + 1] + rowSum
                squares[current + x + 1] = squares[above + x + 1] + rowSquares
            }
        }
        return PageIntegral(sum, squares, stride)
    }

    fun sauvolaWindow(plane: PageGrey): Int {
        val shortEdge = min(plane.width, plane.height)
        val scaled = jsRound(shortEdge * SAUVOLA_WINDOW_FRACTION).toInt()
        val bounded = max(SAUVOLA_MIN_WINDOW, scaled)
        return if (bounded % 2 == 1) bounded else bounded + 1
    }

    fun sauvolaThreshold(
        plane: PageGrey,
        window: Int = sauvolaWindow(plane),
        k: Double = SAUVOLA_K,
        r: Double = SAUVOLA_R,
    ): PageGrey {
        val radius = max(1, window / 2)
        val tables = integralPlanes(plane)
        val sum = tables.sum
        val squares = tables.squares
        val stride = tables.stride
        val data = ByteArray(plane.width * plane.height)

        for (y in 0 until plane.height) {
            val top = max(0, y - radius)
            val bottom = min(plane.height - 1, y + radius)
            val topRow = top * stride
            val bottomRow = (bottom + 1) * stride
            val rows = bottom - top + 1
            for (x in 0 until plane.width) {
                val left = max(0, x - radius)
                val right = min(plane.width - 1, x + radius)
                val count = (rows * (right - left + 1)).toDouble()

                val total = sum[bottomRow + right + 1] - sum[bottomRow + left] -
                    sum[topRow + right + 1] + sum[topRow + left]
                val totalSquares = squares[bottomRow + right + 1] - squares[bottomRow + left] -
                    squares[topRow + right + 1] + squares[topRow + left]

                val mean = total / count
                val variance = max(0.0, totalSquares / count - mean * mean)
                val threshold = mean * (1 + k * (sqrt(variance) / r - 1))
                val index = y * plane.width + x
                data[index] = if (plane.at(index) < threshold) 0.toByte() else 255.toByte()
            }
        }
        return PageGrey(data, plane.width, plane.height)
    }

    fun makePlate(plane: PageGrey, corners: List<PagePoint>, options: PagePlateOptions = PagePlateOptions()): PagePlate {
        val size = rectifiedSize(corners, maxEdge = options.maxEdge, aspect = options.aspect)
            ?: return PagePlate.NotASheet
        val rectified = rectifyPlane(plane, corners, size.first, size.second)
            ?: return PagePlate.Collinear
        val finished = if (!options.lineArt) {
            rectified
        } else {
            sauvolaThreshold(
                rectified,
                window = options.window ?: sauvolaWindow(rectified),
                k = options.k,
                r = options.r,
            )
        }
        return PagePlate.Done(finished)
    }

    fun otsuThreshold(plane: PageGrey): Int {
        val histogram = DoubleArray(256)
        for (index in plane.data.indices) histogram[plane.at(index)] += 1.0
        val total = plane.data.size
        if (total == 0) return 128

        var sumAll = 0.0
        for (level in 0 until 256) sumAll += level * histogram[level]

        var backgroundWeight = 0.0
        var backgroundSum = 0.0
        var best = 0
        var bestVariance = -1.0
        for (level in 0 until 256) {
            backgroundWeight += histogram[level]
            if (backgroundWeight == 0.0) continue
            val foregroundWeight = total - backgroundWeight
            if (foregroundWeight == 0.0) break
            backgroundSum += level * histogram[level]
            val backgroundMean = backgroundSum / backgroundWeight
            val foregroundMean = (sumAll - backgroundSum) / foregroundWeight
            val delta = backgroundMean - foregroundMean
            val between = backgroundWeight * foregroundWeight * delta * delta
            if (between > bestVariance) {
                bestVariance = between
                best = level
            }
        }
        return best
    }
}
