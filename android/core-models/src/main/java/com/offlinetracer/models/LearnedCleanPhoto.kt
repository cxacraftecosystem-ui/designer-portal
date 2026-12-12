package com.offlinetracer.models

import com.offlinetracer.imaging.LearnedSpec
import com.offlinetracer.imaging.Noise
import com.offlinetracer.imaging.RgbaImage
import com.offlinetracer.pipeline.CancellationToken
import com.offlinetracer.pipeline.CleanPhoto
import com.offlinetracer.pipeline.CleanPhotoOptions
import com.offlinetracer.pipeline.CleanPhotoReport
import com.offlinetracer.pipeline.DenoiseMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

class LearnedDenoiseRecord(
    val method: String,
    val modelId: String,
    val fileName: String,
    val sha256: String,
    val backend: String,
    val tile: Int,
    val overlap: Int,
    val tiles: Int,
    val firstTileMs: Long,
    val estimateMs: Long,
    val budgetMs: Long,
    val millis: Long,
) {
    fun toJson(): JsonObject = JsonObject(
        linkedMapOf(
            "method" to JsonPrimitive(method),
            "modelId" to JsonPrimitive(modelId),
            "fileName" to JsonPrimitive(fileName),
            "sha256" to JsonPrimitive(sha256),
            "backend" to JsonPrimitive(backend),
            "tile" to JsonPrimitive(tile),
            "overlap" to JsonPrimitive(overlap),
            "tiles" to JsonPrimitive(tiles),
            "firstTileMs" to JsonPrimitive(firstTileMs),
            "estimateMs" to JsonPrimitive(estimateMs),
            "budgetMs" to JsonPrimitive(budgetMs),
            "millis" to JsonPrimitive(millis),
        ),
    )
}

enum class LearnedDenoiseSkipped { BUDGET, UNAVAILABLE }

class LearnedCleanPhotoResult(
    val image: RgbaImage,
    val report: CleanPhotoReport,
    val learnedDenoise: LearnedDenoiseRecord?,
    val learnedDenoiseSkipped: LearnedDenoiseSkipped?,
)

object LearnedCleanPhoto {

    const val BACKEND = "cpu"

    val BUDGET_MS: Long = LearnedSpec.DENOISE_BUDGET_ANDROID_MS.toLong()

    private val reportJson = Json { encodeDefaults = true }

    val BENEFICIAL: Boolean = LearnedSpec.DENOISE_OFFERED

    fun offered(probe: DenoiseProbe?, beneficial: Boolean = BENEFICIAL): Boolean = beneficial && probe != null && probe.withinBudget

    fun probe(width: Int, height: Int, runner: TensorRunner, budgetMs: Long = BUDGET_MS): DenoiseProbe =
        Nafnet.probe(width, height, runner, budgetMs)

    private fun skipped(
        image: RgbaImage,
        options: CleanPhotoOptions,
        cancel: CancellationToken,
        reason: LearnedDenoiseSkipped,
    ): LearnedCleanPhotoResult {
        val classical = CleanPhoto.run(image, options, cancel)
        return LearnedCleanPhotoResult(classical.image, classical.report, null, reason)
    }

    fun run(
        image: RgbaImage,
        runner: TensorRunner?,
        options: CleanPhotoOptions = CleanPhotoOptions(),
        cancel: CancellationToken = CancellationToken(),
        onTile: (Int, Int) -> Unit = { _, _ -> },
        budgetMs: Long = BUDGET_MS,
    ): LearnedCleanPhotoResult {
        if (runner == null) return skipped(image, options, cancel, LearnedDenoiseSkipped.UNAVAILABLE)
        val denoised = try {
            Nafnet.denoise(image, runner, { cancel.throwIfCancelled() }, onTile, budgetMs)
        } catch (over: LearnedBudgetException) {
            return skipped(image, options, cancel, LearnedDenoiseSkipped.BUDGET)
        }
        val before = Noise.estimate(image)
        val finished = CleanPhoto.run(denoised.image, options.copy(mode = DenoiseMode.NONE, deblock = false), cancel)
        val report = finished.report.copy(sigmaYBefore = before.sigmaY, sigmaCb = before.sigmaCb, sigmaCr = before.sigmaCr)
        val record = LearnedDenoiseRecord(
            method = LearnedSpec.DENOISE_METHOD,
            modelId = LearnedSpec.DENOISE_MODEL_ID,
            fileName = LearnedSpec.DENOISE_FILE_NAME,
            sha256 = LearnedSpec.DENOISE_SHA256,
            backend = BACKEND,
            tile = LearnedSpec.DENOISE_TILE,
            overlap = LearnedSpec.DENOISE_OVERLAP,
            tiles = denoised.tiles,
            firstTileMs = Math.round(denoised.firstTileMs),
            estimateMs = Math.round(denoised.estimateMs),
            budgetMs = budgetMs,
            millis = Math.round(denoised.millis),
        )
        return LearnedCleanPhotoResult(finished.image, report, record, null)
    }

    fun reportJson(result: LearnedCleanPhotoResult): JsonObject {
        val fields = LinkedHashMap<String, JsonElement>(
            reportJson.encodeToJsonElement(CleanPhotoReport.serializer(), result.report).jsonObject,
        )
        fields["learnedDenoise"] = result.learnedDenoise?.toJson() ?: JsonNull
        fields["learnedDenoiseSkipped"] = result.learnedDenoiseSkipped?.let { JsonPrimitive(it.name) } ?: JsonNull
        return JsonObject(fields)
    }
}
