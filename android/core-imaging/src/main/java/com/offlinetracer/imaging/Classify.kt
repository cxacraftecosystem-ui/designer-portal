package com.offlinetracer.imaging

import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

object Classify {

    enum class SourceKind { UNKNOWN, LINE_ART, FLAT_GRAPHIC, TEXTURED, SMOOTH_OBJECT, PHOTOGRAPH }

    data class ClassScores(
        val lineArt: Float = 0f,
        val flatGraphic: Float = 0f,
        val textured: Float = 0f,
        val smoothObject: Float = 0f,
        val photograph: Float = 0f,
    ) {
        fun of(kind: SourceKind): Float = when (kind) {
            SourceKind.LINE_ART -> lineArt
            SourceKind.FLAT_GRAPHIC -> flatGraphic
            SourceKind.TEXTURED -> textured
            SourceKind.SMOOTH_OBJECT -> smoothObject
            SourceKind.PHOTOGRAPH -> photograph
            SourceKind.UNKNOWN -> 0f
        }
    }

    data class SourceProfile(
        val bimodality: Float,
        val edgeDensity: Float,
        val orientationEntropy: Float,
        val saturationSpread: Float,
        val isLineArt: Boolean,
        val isHighTexture: Boolean,
        val isFlatGraphic: Boolean,
        val suggestion: String,
        val backgroundUniformity: Float = 0f,
        val subjectCoverage: Float = 0f,
        val strokeWidthPx: Float = 0f,
        val strokeWidthConsistency: Float = 0f,
        val colourCount: Int = 0,
        val paletteFlatness: Float = 0f,
        val orientationConcentration: Float = 0f,
        val dominantOrientation: Float = 0f,
        val textureEnergy: Float = 0f,
        val separableSubject: Boolean = false,
        val scores: ClassScores = ClassScores(),
        val kind: SourceKind = SourceKind.UNKNOWN,
        val confidence: Float = 0f,
    )

    data class FigureGround(val backgroundUniformity: Float, val coverage: Float)

    const val PROXY_LONG_EDGE = ClassifierSpec.PROXY_LONG_EDGE

    fun suggestedStyle(kind: SourceKind): String =
        ClassifierSpec.STYLES[kind.name] ?: ClassifierSpec.STYLES.getValue(SourceKind.UNKNOWN.name)

    private class Content(val rgb: RgbaImage, val gray: GrayF)

    private fun channel(v: Int, delta: Double): Int {
        val o = Math.floor(v + delta + 0.5).toInt()
        return if (o < 0) 0 else if (o > 255) 255 else o
    }

    private fun contentOf(proxy: RgbaImage): Content {
        val measured = Noise.estimate(proxy)
        val rgb = if (Chroma.applies(measured.sigmaCb, measured.sigmaCr)) {
            Chroma.denoise(proxy, Chroma.radius(measured.sigmaCb, measured.sigmaCr))
        } else {
            proxy
        }
        val before = Color.toGray(rgb)
        val denoised = Noise.apply(before, Noise.plan("AUTO", 1f, measured.sigmaY, 0))
        val lighting = Flatten.measureGray(denoised)
        val even = if (Flatten.uneven(lighting)) Flatten.applyGray(denoised, lighting) else denoised
        var out = rgb
        if (even !== before) {
            val px = rgb.pixels
            val moved = IntArray(px.size)
            val a = before.data
            val b = even.data
            for (i in px.indices) {
                val v = px[i]
                val delta = (b[i].toDouble() - a[i].toDouble()) * 255.0
                moved[i] = (v and 0xFF000000.toInt()) or
                    (channel((v ushr 16) and 0xFF, delta) shl 16) or
                    (channel((v ushr 8) and 0xFF, delta) shl 8) or
                    channel(v and 0xFF, delta)
            }
            out = RgbaImage(rgb.width, rgb.height, moved)
        }
        if (!lighting.lightOnDark) return Content(out, even)
        val inverted = FloatArray(even.data.size)
        for (i in inverted.indices) inverted[i] = 1f - even.data[i]
        return Content(out, GrayF(even.width, even.height, inverted))
    }

    fun profile(src: RgbaImage): SourceProfile {
        val content = contentOf(Resample.scaleToLongEdge(src, PROXY_LONG_EDGE))
        val proxy = content.rgb
        val gray = content.gray

        val bimodality = clamp01(Threshold.otsuSeparability(gray).toDouble())
        val threshold = Threshold.otsu(gray)
        val modes = classMeans(gray, threshold)
        val edges = EdgeCanny.detectAuto(gray, ClassifierSpec.EDGE_SIGMA.toFloat())
        val edgeDensity = edges.countTrue().toDouble() / edges.size.toDouble()
        val orientation = orientationStats(gray)
        val saturationSpread = saturationSpread(proxy)
        val palette = palette(proxy)
        val ground = ground(proxy)
        val strokes = strokeStats(gray, threshold)
        val texture = textureEnergy(gray)

        val isLineArt = bimodality > ClassifierSpec.LINE_ART_BIMODALITY &&
            modes.low < ClassifierSpec.LINE_ART_DARK_MODE &&
            modes.high > ClassifierSpec.LINE_ART_LIGHT_MODE &&
            strokes.consistency >= ClassifierSpec.LINE_ART_STROKE_CONSISTENCY &&
            ground.coverage <= ClassifierSpec.LINE_ART_MAX_COVERAGE
        val isHighTexture = edgeDensity > ClassifierSpec.HIGH_TEXTURE_EDGE_DENSITY && bimodality <= ClassifierSpec.LINE_ART_BIMODALITY
        val isFlatGraphic = !isLineArt &&
            !isHighTexture &&
            orientation.entropy < ClassifierSpec.FLAT_GRAPHIC_ENTROPY &&
            palette.count <= ClassifierSpec.FLAT_GRAPHIC_MAX_COLOURS

        val separableSubject = ground.uniformity >= ClassifierSpec.CLEAN_BACKGROUND &&
            ground.coverage >= ClassifierSpec.MIN_SUBJECT_COVERAGE &&
            ground.coverage <= ClassifierSpec.MAX_SUBJECT_COVERAGE

        val range = gray.range()
        val blank = range.second.toDouble() - range.first.toDouble() < ClassifierSpec.BLANK_RANGE

        var kind = SourceKind.UNKNOWN
        var scores = DoubleArray(SCORED.size)
        var confidence = 0.0
        if (!blank) {
            scores = score(
                bimodality = bimodality,
                modeSplit = modes.high - modes.low,
                edgeDensity = edgeDensity,
                orientationEntropy = orientation.entropy,
                colourCount = palette.count,
                paletteFlatness = palette.flatness,
                backgroundUniformity = ground.uniformity,
                subjectCoverage = ground.coverage,
                strokeConsistency = strokes.consistency,
                textureEnergy = texture,
                isLineArt = isLineArt,
                isHighTexture = isHighTexture,
                isFlatGraphic = isFlatGraphic,
            )
            kind = winner(scores)
            confidence = confidenceOf(scores, kind)
        }

        return SourceProfile(
            bimodality = bimodality.toFloat(),
            edgeDensity = edgeDensity.toFloat(),
            orientationEntropy = orientation.entropy.toFloat(),
            saturationSpread = saturationSpread.toFloat(),
            isLineArt = isLineArt,
            isHighTexture = isHighTexture,
            isFlatGraphic = isFlatGraphic,
            suggestion = suggestedStyle(kind),
            backgroundUniformity = ground.uniformity.toFloat(),
            subjectCoverage = ground.coverage.toFloat(),
            strokeWidthPx = strokes.meanWidth.toFloat(),
            strokeWidthConsistency = strokes.consistency.toFloat(),
            colourCount = palette.count,
            paletteFlatness = palette.flatness.toFloat(),
            orientationConcentration = orientation.concentration.toFloat(),
            dominantOrientation = orientation.dominant.toFloat(),
            textureEnergy = texture.toFloat(),
            separableSubject = !blank && separableSubject,
            scores = ClassScores(
                lineArt = scores[LINE_ART].toFloat(),
                flatGraphic = scores[FLAT_GRAPHIC].toFloat(),
                textured = scores[TEXTURED].toFloat(),
                smoothObject = scores[SMOOTH_OBJECT].toFloat(),
                photograph = scores[PHOTOGRAPH].toFloat(),
            ),
            kind = kind,
            confidence = confidence.toFloat(),
        )
    }

    fun kindOf(profile: SourceProfile): SourceKind {
        if (profile.kind != SourceKind.UNKNOWN) return profile.kind
        return when {
            profile.isLineArt -> SourceKind.LINE_ART
            profile.isFlatGraphic -> SourceKind.FLAT_GRAPHIC
            profile.isHighTexture -> SourceKind.TEXTURED
            else -> SourceKind.PHOTOGRAPH
        }
    }

    fun nameOf(kind: SourceKind): String = when (kind) {
        SourceKind.UNKNOWN -> "unclassified"
        SourceKind.LINE_ART -> "line art"
        SourceKind.FLAT_GRAPHIC -> "flat graphic"
        SourceKind.TEXTURED -> "textured surface"
        SourceKind.SMOOTH_OBJECT -> "object on a clean background"
        SourceKind.PHOTOGRAPH -> "photograph"
    }

    fun figureGround(src: RgbaImage): FigureGround {
        val g = ground(src)
        return FigureGround(g.uniformity.toFloat(), g.coverage.toFloat())
    }

    private class Ground(val uniformity: Double, val coverage: Double)

    private fun ground(src: RgbaImage): Ground {
        val w = src.width
        val h = src.height
        val n = w * h
        val px = src.pixels
        val band = max(1, (min(w, h) * ClassifierSpec.BORDER_BAND_FRACTION).roundToInt())

        var sumR = 0.0
        var sumG = 0.0
        var sumB = 0.0
        var sumRR = 0.0
        var sumGG = 0.0
        var sumBB = 0.0
        var ring = 0L
        for (y in 0 until h) {
            val edgeRow = y < band || y >= h - band
            val row = y * w
            var x = 0
            while (x < w) {
                if (!edgeRow && x == band && w - band > band) {
                    x = w - band
                    continue
                }
                val p = px[row + x]
                val r = ((p ushr 16) and 0xFF).toDouble()
                val g = ((p ushr 8) and 0xFF).toDouble()
                val b = (p and 0xFF).toDouble()
                sumR += r
                sumG += g
                sumB += b
                sumRR += r * r
                sumGG += g * g
                sumBB += b * b
                ring++
                x++
            }
        }
        if (ring <= 0L) return Ground(0.0, 0.0)

        val inv = 1.0 / ring
        val mR = sumR * inv
        val mG = sumG * inv
        val mB = sumB * inv
        val vR = max(0.0, sumRR * inv - mR * mR)
        val vG = max(0.0, sumGG * inv - mG * mG)
        val vB = max(0.0, sumBB * inv - mB * mB)
        val sd = sqrt((vR + vG + vB) / 3.0)
        val uniformity = clamp01(1.0 - sd / ClassifierSpec.RING_SPREAD_FULL)
        val tolerance = min(
            ClassifierSpec.RING_TOLERANCE_MAX,
            ClassifierSpec.RING_TOLERANCE_BASE + ClassifierSpec.RING_TOLERANCE_GAIN * sd,
        )
        val tolSq = tolerance * tolerance

        var subject = 0
        for (i in 0 until n) {
            val p = px[i]
            if (((p ushr 24) and 0xFF) < 128) continue
            val dr = ((p ushr 16) and 0xFF) - mR
            val dg = ((p ushr 8) and 0xFF) - mG
            val db = (p and 0xFF) - mB
            if (dr * dr + dg * dg + db * db > tolSq) subject++
        }
        return Ground(uniformity, if (n > 0) subject.toDouble() / n.toDouble() else 0.0)
    }

    private class Modes(val low: Double, val high: Double)

    private fun classMeans(gray: GrayF, t: Float): Modes {
        val d = gray.data
        var lowSum = 0.0
        var lowN = 0
        var highSum = 0.0
        var highN = 0
        for (v in d) {
            if (v <= t) {
                lowSum += v.toDouble()
                lowN++
            } else {
                highSum += v.toDouble()
                highN++
            }
        }
        return Modes(
            low = if (lowN > 0) lowSum / lowN else 0.0,
            high = if (highN > 0) highSum / highN else 1.0,
        )
    }

    private class OrientationStats(
        val entropy: Double,
        val concentration: Double,
        val dominant: Double,
    )

    private fun orientationGradients(src: GrayF): Pair<DoubleArray, DoubleArray> {
        val w = src.width
        val h = src.height
        val d = src.data
        val sigma = ClassifierSpec.ORIENTATION_SIGMA
        val radius = max(1, ceil(3 * sigma).toInt())
        val kernel = DoubleArray(2 * radius + 1)
        var weight = 0.0
        for (k in -radius..radius) {
            val v = exp(-(k * k).toDouble() / (2 * sigma * sigma))
            kernel[k + radius] = v
            weight += v
        }
        for (k in kernel.indices) kernel[k] /= weight
        val across = DoubleArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                var acc = 0.0
                for (k in -radius..radius) {
                    val xx = min(w - 1, max(0, x + k))
                    acc += kernel[k + radius] * d[y * w + xx]
                }
                across[y * w + x] = acc
            }
        }
        val blurred = DoubleArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                var acc = 0.0
                for (k in -radius..radius) {
                    val yy = min(h - 1, max(0, y + k))
                    acc += kernel[k + radius] * across[yy * w + x]
                }
                blurred[y * w + x] = acc
            }
        }
        val gx = DoubleArray(w * h)
        val gy = DoubleArray(w * h)
        for (y in 0 until h) {
            val up = max(0, y - 1) * w
            val row = y * w
            val down = min(h - 1, y + 1) * w
            for (x in 0 until w) {
                val left = max(0, x - 1)
                val right = min(w - 1, x + 1)
                gx[row + x] = (
                    3 * (blurred[up + right] - blurred[up + left]) +
                        10 * (blurred[row + right] - blurred[row + left]) +
                        3 * (blurred[down + right] - blurred[down + left])
                    ) / 32
                gy[row + x] = (
                    3 * (blurred[down + left] - blurred[up + left]) +
                        10 * (blurred[down + x] - blurred[up + x]) +
                        3 * (blurred[down + right] - blurred[up + right])
                    ) / 32
            }
        }
        return Pair(gx, gy)
    }

    private fun orientationStats(gray: GrayF): OrientationStats {
        val bins = ClassifierSpec.ORIENTATION_BINS
        val (gx, gy) = orientationGradients(gray)
        val hist = DoubleArray(bins)
        var total = 0.0
        for (i in gx.indices) {
            val a = gx[i]
            val b = gy[i]
            val m = sqrt(a * a + b * b)
            if (m <= ClassifierSpec.ORIENTATION_FLOOR) continue
            var ang = atan2(b, a)
            if (ang < 0.0) ang += Math.PI
            if (ang >= Math.PI) ang -= Math.PI
            var bin = (ang / Math.PI * bins).toInt()
            if (bin >= bins) bin = bins - 1
            hist[bin] += m
            total += m
        }
        if (total <= 0.0) return OrientationStats(0.0, 0.0, 0.0)

        var entropy = 0.0
        for (i in 0 until bins) {
            val p = hist[i] / total
            if (p > 0.0) entropy -= p * ln(p)
        }

        var bestBin = 0
        var bestMass = -1.0
        for (b in 0 until bins) {
            val prev = hist[(b + bins - 1) % bins]
            val next = hist[(b + 1) % bins]
            val mass = prev + hist[b] + next
            if (mass > bestMass) {
                bestMass = mass
                bestBin = b
            }
        }
        return OrientationStats(
            entropy = clamp01(entropy / ln(bins.toDouble())),
            concentration = clamp01(bestMass / total),
            dominant = (bestBin + 0.5) / bins * Math.PI,
        )
    }

    private fun saturationSpread(src: RgbaImage): Double {
        val p = src.pixels
        val n = p.size
        if (n == 0) return 0.0
        val values = DoubleArray(n)
        var sum = 0.0
        for (i in 0 until n) {
            val v = p[i]
            val r = (v ushr 16) and 0xFF
            val g = (v ushr 8) and 0xFF
            val b = v and 0xFF
            val hi = max(r, max(g, b))
            val lo = min(r, min(g, b))
            val s = if (hi == 0) 0.0 else (hi - lo).toDouble() / hi.toDouble()
            values[i] = s
            sum += s
        }
        val mean = sum / n
        var acc = 0.0
        for (i in 0 until n) {
            val d = values[i] - mean
            acc += d * d
        }
        val variance = acc / n
        return if (variance > 0.0) sqrt(variance) else 0.0
    }

    private class Palette(val count: Int, val flatness: Double)

    private fun palette(src: RgbaImage): Palette {
        val counts = IntArray(4096)
        val p = src.pixels
        for (i in p.indices) {
            val px = p[i]
            val r = (px ushr 20) and 0xF
            val g = (px ushr 12) and 0xF
            val b = (px ushr 4) and 0xF
            counts[(r shl 8) or (g shl 4) or b]++
        }
        val minCount = maxOf(1, (p.size / 500))
        var used = 0
        var t0 = 0
        var t1 = 0
        var t2 = 0
        var t3 = 0
        for (i in counts.indices) {
            val c = counts[i]
            if (c >= minCount) used++
            if (c > t0) {
                t3 = t2; t2 = t1; t1 = t0; t0 = c
            } else if (c > t1) {
                t3 = t2; t2 = t1; t1 = c
            } else if (c > t2) {
                t3 = t2; t2 = c
            } else if (c > t3) {
                t3 = c
            }
        }
        val flatness = if (p.isEmpty()) 0.0 else clamp01((t0 + t1 + t2 + t3).toDouble() / p.size.toDouble())
        return Palette(used, flatness)
    }

    private class StrokeStats(val meanWidth: Double, val consistency: Double)

    private fun strokeStats(gray: GrayF, threshold: Float): StrokeStats {
        val ink = Threshold.fixed(gray, threshold, invert = true)
        val on = ink.countTrue()
        if (on == 0 || on == ink.size) return StrokeStats(0.0, 0.0)

        val dt = Distance.euclidean(ink, insideForeground = true)
        val w = dt.width
        val h = dt.height
        var sum = 0.0
        var sumSq = 0.0
        var count = 0L
        for (y in 0 until h) {
            for (x in 0 until w) {
                val v = dt[x, y]
                if (v <= 0f) continue
                if (v < dt.clamped(x - 1, y) || v < dt.clamped(x + 1, y)) continue
                if (v < dt.clamped(x, y - 1) || v < dt.clamped(x, y + 1)) continue
                val width = 2.0 * v
                sum += width
                sumSq += width * width
                count++
            }
        }
        if (count <= 0L) return StrokeStats(0.0, 0.0)
        val mean = sum / count
        if (mean <= 0.0) return StrokeStats(0.0, 0.0)
        val variance = max(0.0, sumSq / count - mean * mean)
        return StrokeStats(mean, clamp01(1.0 - sqrt(variance) / mean))
    }

    private fun textureEnergy(gray: GrayF): Double {
        val w = gray.width
        val h = gray.height
        val n = w * h
        if (n <= 0) return 0.0
        val squares = GrayF(w, h)
        val sd = gray.data
        val qd = squares.data
        for (i in 0 until n) qd[i] = sd[i] * sd[i]
        val satV = Convolve.summedAreaTable(gray)
        val satQ = Convolve.summedAreaTable(squares)

        val varianceFloor = ClassifierSpec.TEXTURE_LOCAL_STDDEV * ClassifierSpec.TEXTURE_LOCAL_STDDEV
        val radius = ClassifierSpec.TEXTURE_RADIUS
        var textured = 0
        for (y in 0 until h) {
            val y0 = max(0, y - radius)
            val y1 = min(h - 1, y + radius)
            for (x in 0 until w) {
                val x0 = max(0, x - radius)
                val x1 = min(w - 1, x + radius)
                val area = ((x1 - x0 + 1).toLong() * (y1 - y0 + 1).toLong()).toDouble()
                val mean = Convolve.rectSum(satV, w, h, x0, y0, x1, y1) / area
                val meanSq = Convolve.rectSum(satQ, w, h, x0, y0, x1, y1) / area
                if (meanSq - mean * mean > varianceFloor) textured++
            }
        }
        return clamp01(textured.toDouble() / n.toDouble())
    }

    private fun ramp(v: Double, lo: Double, hi: Double): Double {
        if (hi <= lo) return if (v >= hi) 1.0 else 0.0
        return clamp01((v - lo) / (hi - lo))
    }

    @Suppress("LongParameterList")
    private fun score(
        bimodality: Double,
        modeSplit: Double,
        edgeDensity: Double,
        orientationEntropy: Double,
        colourCount: Int,
        paletteFlatness: Double,
        backgroundUniformity: Double,
        subjectCoverage: Double,
        strokeConsistency: Double,
        textureEnergy: Double,
        isLineArt: Boolean,
        isHighTexture: Boolean,
        isFlatGraphic: Boolean,
    ): DoubleArray {
        var lineArt = (
            0.25 * ramp(bimodality, 0.55, 0.85) +
                0.22 * ramp(modeSplit, 0.25, 0.6) +
                0.35 * strokeConsistency +
                0.18 * ramp(paletteFlatness, 0.45, 0.95)
            ) * (1 - ramp(subjectCoverage, 0.25, 0.45))

        var flatGraphic = 0.3 * (1 - ramp(colourCount.toDouble(), 4.0, 40.0)) +
            0.3 * ramp(paletteFlatness, 0.4, 0.9) +
            0.2 * (1 - ramp(textureEnergy, 0.1, 0.45)) +
            0.2 * ramp(bimodality, 0.7, 0.9)

        var textured = 0.35 * (1 - ramp(bimodality, 0.65, 0.85)) +
            0.35 * ramp(orientationEntropy, 0.85, 0.95) +
            0.3 * ramp(textureEnergy, 0.1, 0.3)

        val isolated = ramp(subjectCoverage, 0.02, 0.1) * (1 - ramp(subjectCoverage, 0.7, 0.95))
        val smoothObject = ramp(backgroundUniformity, 0.55, 0.9) * (
            0.35 * isolated +
                0.2 * (1 - ramp(textureEnergy, 0.12, 0.45)) +
                0.2 * (1 - ramp(edgeDensity, 0.08, 0.25)) +
                0.25 * (1 - ramp(paletteFlatness, 0.35, 0.85))
            ) * (1 - ramp(paletteFlatness, 0.6, 0.9))

        val clutter = 0.5 * (1 - backgroundUniformity) + 0.5 * ramp(edgeDensity, 0.05, 0.18)
        val photograph = 0.45 + 0.3 * clamp01(clutter)

        if (isLineArt) lineArt = max(lineArt, 0.9)
        if (isHighTexture) textured = max(textured, 0.75)
        if (isFlatGraphic) flatGraphic = max(flatGraphic, 0.75)
        if (isLineArt) flatGraphic = min(flatGraphic, 0.35)

        val out = DoubleArray(SCORED.size)
        out[LINE_ART] = clamp01(lineArt)
        out[FLAT_GRAPHIC] = clamp01(flatGraphic)
        out[TEXTURED] = clamp01(textured)
        out[SMOOTH_OBJECT] = clamp01(smoothObject)
        out[PHOTOGRAPH] = clamp01(photograph)
        return out
    }

    private fun winner(s: DoubleArray): SourceKind {
        var best = SourceKind.PHOTOGRAPH
        var bestScore = s[PHOTOGRAPH]
        if (s[SMOOTH_OBJECT] > bestScore) {
            best = SourceKind.SMOOTH_OBJECT
            bestScore = s[SMOOTH_OBJECT]
        }
        if (s[TEXTURED] > bestScore) {
            best = SourceKind.TEXTURED
            bestScore = s[TEXTURED]
        }
        if (s[FLAT_GRAPHIC] > bestScore) {
            best = SourceKind.FLAT_GRAPHIC
            bestScore = s[FLAT_GRAPHIC]
        }
        if (s[LINE_ART] > bestScore) best = SourceKind.LINE_ART
        return best
    }

    private fun confidenceOf(s: DoubleArray, kind: SourceKind): Double {
        val index = SCORED.indexOf(kind)
        if (index < 0) return 0.0
        val top = s[index]
        if (top <= 0.0) return 0.0
        var second = 0.0
        for (i in SCORED.indices) {
            if (i == index) continue
            if (s[i] > second) second = s[i]
        }
        return clamp01(0.55 * top + 0.45 * clamp01((top - second) / top))
    }

    private val SCORED = listOf(
        SourceKind.LINE_ART,
        SourceKind.FLAT_GRAPHIC,
        SourceKind.TEXTURED,
        SourceKind.SMOOTH_OBJECT,
        SourceKind.PHOTOGRAPH,
    )
    private const val LINE_ART = 0
    private const val FLAT_GRAPHIC = 1
    private const val TEXTURED = 2
    private const val SMOOTH_OBJECT = 3
    private const val PHOTOGRAPH = 4

    private fun clamp01(v: Double): Double = if (!v.isFinite()) 0.0 else if (v < 0.0) 0.0 else if (v > 1.0) 1.0 else v
}
