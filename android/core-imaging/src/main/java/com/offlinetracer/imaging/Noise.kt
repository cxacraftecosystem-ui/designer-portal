package com.offlinetracer.imaging

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sqrt

object Noise {

    data class Estimate(val sigmaY: Double, val sigmaCb: Double, val sigmaCr: Double)

    data class Plan(
        val mode: String,
        val sigma: Double,
        val sigmaSpace: Double,
        val sigmaRange: Double,
        val iterations: Int,
        val kappa: Float,
        val medianRadius: Int,
        val support: Int,
    )

    data class Report(
        val sigmaY: Double,
        val sigmaCb: Double,
        val sigmaCr: Double,
        val blockiness: Double,
        val deblocked: Boolean,
        val mode: String,
        val effectiveSigma: Double,
    )

    const val PLAN_NONE = "NONE"
    const val PLAN_BILATERAL = "BILATERAL"
    const val PLAN_ANISOTROPIC = "ANISOTROPIC"
    const val PLAN_MEDIAN_BILATERAL = "MEDIAN_BILATERAL"

    private val SQRT_HALF_PI = sqrt(Math.PI / 2)

    private const val WITHIN_FLOOR = 1e-6

    private fun fillRows(px: IntArray, w: Int, y: Int, yRow: DoubleArray, cbRow: DoubleArray?, crRow: DoubleArray?) {
        val base = y * w
        for (x in 0 until w) {
            val v = px[base + x]
            val r = (v ushr 16) and 0xFF
            val g = (v ushr 8) and 0xFF
            val b = v and 0xFF
            yRow[x] = 0.299 * r + 0.587 * g + 0.114 * b
            if (cbRow != null && crRow != null) {
                cbRow[x] = -0.168736 * r - 0.331264 * g + 0.5 * b
                crRow[x] = 0.5 * r - 0.418688 * g - 0.081312 * b
            }
        }
    }

    private fun sobelBin(a: DoubleArray, b: DoubleArray, c: DoubleArray, x: Int, bins: Int): Int {
        val gx = a[x + 1] + 2 * b[x + 1] + c[x + 1] - (a[x - 1] + 2 * b[x - 1] + c[x - 1])
        val gy = c[x - 1] + 2 * c[x] + c[x + 1] - (a[x - 1] + 2 * a[x] + a[x + 1])
        val bin = floor(sqrt(gx * gx + gy * gy))
        return if (bin < bins - 1) bin.toInt() else bins - 1
    }

    private fun laplace(a: DoubleArray, b: DoubleArray, c: DoubleArray, x: Int): Double {
        val v = a[x - 1] + a[x + 1] + c[x - 1] + c[x + 1] - 2 * (a[x] + b[x - 1] + b[x + 1] + c[x]) + 4 * b[x]
        return if (v < 0) -v else v
    }

    fun estimate(src: RgbaImage): Estimate {
        val w = src.width
        val h = src.height
        if (w < 3 || h < 3) return Estimate(0.0, 0.0, 0.0)
        val px = src.pixels
        val bins = NoiseSpec.GRADIENT_BINS
        val hist = DoubleArray(bins)
        var ya = DoubleArray(w)
        var yb = DoubleArray(w)
        var yc = DoubleArray(w)
        fillRows(px, w, 0, ya, null, null)
        fillRows(px, w, 1, yb, null, null)
        for (y in 1 until h - 1) {
            fillRows(px, w, y + 1, yc, null, null)
            for (x in 1 until w - 1) hist[sobelBin(ya, yb, yc, x, bins)] += 1.0
            val t = ya
            ya = yb
            yb = yc
            yc = t
        }
        val total = (w - 2).toDouble() * (h - 2).toDouble()
        val target = NoiseSpec.EDGE_PERCENTILE * total
        var cut = bins - 1
        var cum = 0.0
        for (i in 0 until bins) {
            cum += hist[i]
            if (cum >= target) {
                cut = i
                break
            }
        }
        var aY = DoubleArray(w)
        var aB = DoubleArray(w)
        var aR = DoubleArray(w)
        var bY = DoubleArray(w)
        var bB = DoubleArray(w)
        var bR = DoubleArray(w)
        var cY = DoubleArray(w)
        var cB = DoubleArray(w)
        var cR = DoubleArray(w)
        fillRows(px, w, 0, aY, aB, aR)
        fillRows(px, w, 1, bY, bB, bR)
        var sumY = 0.0
        var sumB = 0.0
        var sumR = 0.0
        var n = 0L
        for (y in 1 until h - 1) {
            fillRows(px, w, y + 1, cY, cB, cR)
            for (x in 1 until w - 1) {
                if (sobelBin(aY, bY, cY, x, bins) > cut) continue
                sumY += laplace(aY, bY, cY, x)
                sumB += laplace(aB, bB, cB, x)
                sumR += laplace(aR, bR, cR, x)
                n++
            }
            val tY = aY
            val tB = aB
            val tR = aR
            aY = bY
            aB = bB
            aR = bR
            bY = cY
            bB = cB
            bR = cR
            cY = tY
            cB = tB
            cR = tR
        }
        if (n == 0L) return Estimate(0.0, 0.0, 0.0)
        val scale = 6.0 * n
        return Estimate(SQRT_HALF_PI * sumY / scale, SQRT_HALF_PI * sumB / scale, SQRT_HALF_PI * sumR / scale)
    }

    fun blockiness(src: RgbaImage): Double {
        val w = src.width
        val h = src.height
        val grid = NoiseSpec.DEBLOCK_GRID
        val px = src.pixels
        var prev = DoubleArray(w)
        var cur = DoubleArray(w)
        var sb = 0.0
        var nb = 0L
        var sw = 0.0
        var nw = 0L
        for (y in 0 until h) {
            fillRows(px, w, y, cur, null, null)
            for (x in 1 until w) {
                val d = abs(cur[x] - cur[x - 1])
                if (x % grid == 0) {
                    sb += d
                    nb++
                } else {
                    sw += d
                    nw++
                }
            }
            if (y > 0) {
                val boundary = y % grid == 0
                for (x in 0 until w) {
                    val d = abs(cur[x] - prev[x])
                    if (boundary) {
                        sb += d
                        nb++
                    } else {
                        sw += d
                        nw++
                    }
                }
            }
            val t = prev
            prev = cur
            cur = t
        }
        if (nb == 0L || nw == 0L || sb == 0.0) return 0.0
        val within = sw / nw
        return sb / nb / (if (within > WITHIN_FLOOR) within else WITHIN_FLOOR)
    }

    fun shouldDeblock(blockiness: Double): Boolean = blockiness > NoiseSpec.DEBLOCK_ABOVE

    fun deblock(src: GrayF, sigmaY: Double, offsetX: Int, offsetY: Int): GrayF {
        val w = src.width
        val h = src.height
        val grid = NoiseSpec.DEBLOCK_GRID
        val limit = NoiseSpec.DEBLOCK_STEP_PER_SIGMA * sigmaY + NoiseSpec.DEBLOCK_STEP_BASE
        val out = src.data.copyOf()
        for (x in 1 until w) {
            if ((x + offsetX) % grid != 0) continue
            for (y in 0 until h) {
                val i = y * w + x
                val p = out[i - 1].toDouble()
                val q = out[i].toDouble()
                if (abs(p - q) * 255 < limit) {
                    out[i - 1] = ((3 * p + q) / 4).toFloat()
                    out[i] = ((p + 3 * q) / 4).toFloat()
                }
            }
        }
        for (y in 1 until h) {
            if ((y + offsetY) % grid != 0) continue
            val row = y * w
            for (x in 0 until w) {
                val p = out[row - w + x].toDouble()
                val q = out[row + x].toDouble()
                if (abs(p - q) * 255 < limit) {
                    out[row - w + x] = ((3 * p + q) / 4).toFloat()
                    out[row + x] = ((p + 3 * q) / 4).toFloat()
                }
            }
        }
        return GrayF(w, h, out)
    }

    private fun bilateralSupport(sigmaSpace: Double): Int = max(1, ceil(2 * sigmaSpace).toInt())

    private fun withBilateral(mode: String, s: Double, f: Double, medianRadius: Int): Plan {
        val spaceSigma = if (f < NoiseSpec.BILATERAL_BELOW) f else NoiseSpec.BILATERAL_BELOW
        val sigmaSpace = NoiseSpec.BILATERAL_SPACE_BASE + NoiseSpec.BILATERAL_SPACE_PER_SIGMA * spaceSigma
        val sigmaRange = NoiseSpec.BILATERAL_RANGE_PER_SIGMA * f / 255
        return Plan(mode, s, sigmaSpace, sigmaRange, 0, 0f, medianRadius, medianRadius + bilateralSupport(sigmaSpace))
    }

    private fun withAnisotropic(s: Double, f: Double): Plan {
        val iterations = Math.round(NoiseSpec.ANISOTROPIC_ITERATIONS_BASE + NoiseSpec.ANISOTROPIC_ITERATIONS_PER_SIGMA * f).toInt()
        val kappa = (NoiseSpec.ANISOTROPIC_KAPPA_PER_SIGMA * f / 255).toFloat()
        return Plan(PLAN_ANISOTROPIC, s, 0.0, 0.0, iterations, kappa, 0, iterations)
    }

    private fun none(s: Double): Plan = Plan(PLAN_NONE, s, 0.0, 0.0, 0, 0f, 0, 0)

    fun effectiveSigma(multiplier: Float, sigmaY: Double): Double = multiplier.toDouble() * sigmaY

    private fun autoRung(s: Double): Int =
        if (s < NoiseSpec.NONE_BELOW) 0 else if (s < NoiseSpec.BILATERAL_BELOW) 1 else if (s < NoiseSpec.ANISOTROPIC_BELOW) 2 else 3

    private fun pinnedRung(mode: String): Int = when (mode) {
        "NONE" -> 0
        "BILATERAL" -> 1
        "ANISOTROPIC" -> 2
        "MEDIAN" -> 3
        else -> -1
    }

    fun plan(pinned: String, multiplier: Float, sigmaY: Double, medianRadius: Int): Plan {
        val s = effectiveSigma(multiplier, sigmaY)
        val mode = if (pinnedRung(pinned) > autoRung(s)) "AUTO" else pinned
        if (mode == "NONE" || s < NoiseSpec.NONE_BELOW) return none(s)
        val capped = if (s < NoiseSpec.STRONG_SIGMA_CAP) s else NoiseSpec.STRONG_SIGMA_CAP
        when (mode) {
            "BILATERAL" -> return withBilateral(PLAN_BILATERAL, s, capped, 0)
            "ANISOTROPIC" -> return withAnisotropic(s, capped)
            "MEDIAN" -> return if (medianRadius > 0) {
                withBilateral(PLAN_MEDIAN_BILATERAL, s, capped, medianRadius)
            } else {
                withBilateral(PLAN_BILATERAL, s, capped, 0)
            }
        }
        if (s < NoiseSpec.BILATERAL_BELOW) return withBilateral(PLAN_BILATERAL, s, s, 0)
        if (s < NoiseSpec.ANISOTROPIC_BELOW) return withAnisotropic(s, s)
        return withBilateral(PLAN_MEDIAN_BILATERAL, s, capped, NoiseSpec.STRONG_MEDIAN_RADIUS)
    }

    fun traceSmoothingRuns(pinned: String, multiplier: Float): Boolean = pinned != "NONE" && multiplier.toDouble() > 0.0

    fun traceSmoothing(src: GrayF, pinned: String, multiplier: Float, kind: String? = null): GrayF {
        val m = multiplier.toDouble()
        if (pinned == "NONE" || m <= 0.0) return src
        val flat = kind == "FLAT_GRAPHIC"
        val spacePerStrength = if (flat) NoiseSpec.TRACE_SMOOTH_FLAT_SPACE_PER_STRENGTH else NoiseSpec.TRACE_SMOOTH_SPACE_PER_STRENGTH
        val rangePerStrength = if (flat) NoiseSpec.TRACE_SMOOTH_FLAT_RANGE_PER_STRENGTH else NoiseSpec.TRACE_SMOOTH_RANGE_PER_STRENGTH
        val sigmaSpace = NoiseSpec.TRACE_SMOOTH_SPACE_BASE + spacePerStrength * m
        val sigmaRange = NoiseSpec.TRACE_SMOOTH_RANGE_BASE + rangePerStrength * m
        return Denoise.bilateral(src, sigmaSpace, sigmaRange)
    }

    fun apply(src: GrayF, p: Plan, checkpoint: (() -> Unit)? = null): GrayF = when (p.mode) {
        PLAN_BILATERAL -> Denoise.bilateral(src, p.sigmaSpace, p.sigmaRange)
        PLAN_ANISOTROPIC -> {
            var cur = src
            var done = 0
            while (done < p.iterations) {
                checkpoint?.invoke()
                val step = if (p.iterations - done > 2) 2 else p.iterations - done
                cur = Denoise.anisotropicDiffusion(cur, step, p.kappa)
                done += step
            }
            if (p.iterations <= 0 || p.kappa <= 0f) src.copy() else cur
        }
        PLAN_MEDIAN_BILATERAL -> Denoise.bilateral(Denoise.median(src, p.medianRadius), p.sigmaSpace, p.sigmaRange)
        else -> src
    }

    fun scratchVariant(p: Plan): String = if (p.mode == PLAN_NONE) "off" else p.mode

    fun despeckleFactor(workingLongEdge: Int): Double {
        val k = workingLongEdge / NoiseSpec.DESPECKLE_REFERENCE_EDGE
        return if (k > 1.0) k else 1.0
    }

    fun keepsStroke(area: Int, longSide: Int, floor: Int, minBlobArea: Int): Boolean {
        val sides = NoiseSpec.DESPECKLE_LINE_SIDES
        return area >= floor && longSide.toDouble() * longSide >= sides * sides * minBlobArea
    }

    fun effectiveMinBlobArea(minBlobArea: Int, workingLongEdge: Int, s: Double): Int {
        val k = despeckleFactor(workingLongEdge)
        val excess = if (s > NoiseSpec.DESPECKLE_NOISE_KNEE) s - NoiseSpec.DESPECKLE_NOISE_KNEE else 0.0
        val v = Math.round(minBlobArea * (k * k) * (1 + excess / NoiseSpec.DESPECKLE_NOISE_SPAN))
        return if (v > Int.MAX_VALUE) Int.MAX_VALUE else v.toInt()
    }

    fun effectiveLength(length: Int, workingLongEdge: Int): Int {
        val v = Math.round(length * despeckleFactor(workingLongEdge))
        return if (v > Int.MAX_VALUE) Int.MAX_VALUE else v.toInt()
    }

    private fun tenths(v: Double): String {
        val t = Math.round(v * 10)
        return "${Math.floorDiv(t, 10L)}.${Math.floorMod(t, 10L)}"
    }

    private fun filterPhrase(mode: String): String = when (mode) {
        PLAN_NONE -> "so no smoothing was needed"
        PLAN_BILATERAL -> "so it was smoothed with an edge-keeping bilateral filter"
        PLAN_ANISOTROPIC -> "so it was smoothed with anisotropic diffusion"
        else -> "so specks were taken out with a median filter and the rest smoothed with a bilateral filter"
    }

    fun describeMatted(sigmaY: Double, p: Plan): String =
        "The matte left noise ${tenths(sigmaY)} on what remains (effective ${tenths(p.sigma)}), ${filterPhrase(p.mode)}."

    fun describe(report: Report): String {
        val filter = filterPhrase(report.mode)
        val blocks = if (report.deblocked) " JPEG block edges were softened first." else ""
        return "Measured noise ${tenths(report.sigmaY)} on 0 to 255 (effective ${tenths(report.effectiveSigma)}), $filter.$blocks"
    }
}
