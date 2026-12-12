package com.offlinetracer.pipeline

import com.offlinetracer.imaging.Chroma
import com.offlinetracer.imaging.Color
import com.offlinetracer.imaging.Flatten
import com.offlinetracer.imaging.GrayF
import com.offlinetracer.imaging.Noise
import com.offlinetracer.imaging.NoiseSpec
import com.offlinetracer.imaging.RgbaImage
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.math.max
import kotlin.math.min

data class CleanPhotoOptions(
    val mode: DenoiseMode = DenoiseMode.AUTO,
    val strength: Float = 1f,
    val deblock: Boolean = true,
    val evenLighting: Boolean = false,
)

@Serializable
data class CleanPhotoParams(
    val mode: String,
    val strength: Double,
    val deblock: Boolean,
    val evenLighting: Boolean,
    val appliedMode: String,
    val effectiveSigma: Double,
)

@Serializable
data class CleanPhotoReport(
    val method: String,
    val engineVersion: String,
    val params: CleanPhotoParams,
    @SerialName("sigmaY_before") val sigmaYBefore: Double,
    @SerialName("sigmaY_after") val sigmaYAfter: Double,
    val sigmaCb: Double,
    val sigmaCr: Double,
    val blockiness: Double,
    val deblocked: Boolean,
    val flattened: Boolean,
    val width: Int,
    val height: Int,
)

class CleanPhotoResult(val image: RgbaImage, val report: CleanPhotoReport)

data class CleanPhotoCapabilities(val evenLighting: Boolean)

object CleanPhoto {

    const val METHOD = "CLEAN_PHOTO"
    const val JPEG_QUALITY = NoiseSpec.CLEAN_JPEG_QUALITY
    const val BYTES_PER_PIXEL = NoiseSpec.CLEAN_BYTES_PER_PIXEL
    val CAPABILITIES = CleanPhotoCapabilities(evenLighting = true)

    private const val MAX_STRENGTH = 2f

    private fun strengthOf(value: Float): Float =
        if (value.isNaN()) 1f else if (value < 0f) 0f else if (value > MAX_STRENGTH) MAX_STRENGTH else value

    private fun channel(v: Long): Int = if (v < 0L) 0 else if (v > 255L) 255 else v.toInt()

    private fun cleanBand(
        src: RgbaImage,
        out: IntArray,
        top: Int,
        bottom: Int,
        y0: Int,
        y1: Int,
        plan: Noise.Plan,
        deblockSigma: Double,
    ) {
        val w = src.width
        val band = RgbaImage(w, bottom - top, src.pixels.copyOfRange(top * w, bottom * w))
        val original: GrayF = Color.toGray(band)
        var grey = original
        if (deblockSigma >= 0.0) grey = Noise.deblock(grey, deblockSigma, 0, top)
        grey = Noise.apply(grey, plan)
        val a = original.data
        val b = grey.data
        val px = src.pixels
        for (y in y0 until y1) {
            val row = (y - top) * w
            val base = y * w
            for (x in 0 until w) {
                val delta = (b[row + x].toDouble() - a[row + x].toDouble()) * 255
                val v = px[base + x]
                val r = channel(Math.round(((v ushr 16) and 0xFF) + delta))
                val g = channel(Math.round(((v ushr 8) and 0xFF) + delta))
                val bl = channel(Math.round((v and 0xFF) + delta))
                out[base + x] = (v and -0x1000000) or (r shl 16) or (g shl 8) or bl
            }
        }
    }

    fun run(
        src: RgbaImage,
        options: CleanPhotoOptions = CleanPhotoOptions(),
        cancel: CancellationToken = CancellationToken(),
    ): CleanPhotoResult {
        val strength = strengthOf(options.strength)
        val w = src.width
        val h = src.height
        val before = Noise.estimate(src)
        cancel.throwIfCancelled()
        val blockiness = if (options.deblock) Noise.blockiness(src) else 0.0
        val deblocked = options.deblock && Noise.shouldDeblock(blockiness)
        val plan = Noise.plan(options.mode.name, strength, before.sigmaY, NoiseSpec.STRONG_MEDIAN_RADIUS)
        var source = src
        if (Chroma.applies(before.sigmaCb, before.sigmaCr)) {
            source = Chroma.denoiseBands(src, Chroma.radius(before.sigmaCb, before.sigmaCr), NoiseSpec.CLEAN_BAND_ROWS) {
                cancel.throwIfCancelled()
            }
        }
        var cleaned = source
        if (plan.mode != Noise.PLAN_NONE || deblocked) {
            val out = IntArray(w * h)
            val halo = plan.support + 1
            val rows = NoiseSpec.CLEAN_BAND_ROWS
            var y0 = 0
            while (y0 < h) {
                cancel.throwIfCancelled()
                val y1 = min(h, y0 + rows)
                cleanBand(source, out, max(0, y0 - halo), min(h, y1 + halo), y0, y1, plan, if (deblocked) before.sigmaY else -1.0)
                y0 += rows
            }
            cleaned = RgbaImage(w, h, out)
        }
        cancel.throwIfCancelled()
        var flattened = false
        if (options.evenLighting) {
            val lighting = Flatten.measureRgba(cleaned)
            if (lighting.surface != null) {
                cleaned = Flatten.evenRgba(cleaned, lighting, cleaned !== src)
                flattened = true
            }
            cancel.throwIfCancelled()
        }
        val after = if (cleaned === src) before else Noise.estimate(cleaned)
        return CleanPhotoResult(
            cleaned,
            CleanPhotoReport(
                method = METHOD,
                engineVersion = NoiseSpec.ENGINE_VERSION,
                params = CleanPhotoParams(
                    mode = options.mode.name,
                    strength = strength.toDouble(),
                    deblock = options.deblock,
                    evenLighting = options.evenLighting,
                    appliedMode = plan.mode,
                    effectiveSigma = plan.sigma,
                ),
                sigmaYBefore = before.sigmaY,
                sigmaYAfter = after.sigmaY,
                sigmaCb = before.sigmaCb,
                sigmaCr = before.sigmaCr,
                blockiness = blockiness,
                deblocked = deblocked,
                flattened = flattened,
                width = w,
                height = h,
            ),
        )
    }
}
