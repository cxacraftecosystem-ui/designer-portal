package com.designprototype.workshop.data

import com.offlinetracer.imaging.RgbaImage
import com.offlinetracer.pipeline.CancellationToken
import com.offlinetracer.pipeline.CleanPhoto
import com.offlinetracer.pipeline.CleanPhotoOptions
import com.offlinetracer.pipeline.CleanPhotoReport
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

class CleanPhotoOutcome(val image: RgbaImage, val derivation: JsonObject)

interface CleanPhotoEngine {
    val supportsFlatten: Boolean
    val jpegQuality: Int
    fun clean(image: RgbaImage, evenOutLighting: Boolean, cancel: CancellationToken): CleanPhotoOutcome
}

object CleanPhotoEngines {
    val EVEN_LIGHTING_APPLIED: Boolean = CleanPhoto.CAPABILITIES.evenLighting

    val current: CleanPhotoEngine = EngineCleanPhoto(EVEN_LIGHTING_APPLIED)

    private val reportJson = Json { encodeDefaults = true }

    fun derivationOf(report: CleanPhotoReport): JsonObject =
        CleanPhotoCopy.derivation(reportJson.encodeToJsonElement(CleanPhotoReport.serializer(), report).jsonObject)
}

class EngineCleanPhoto(override val supportsFlatten: Boolean) : CleanPhotoEngine {
    override val jpegQuality: Int = CleanPhoto.JPEG_QUALITY

    override fun clean(image: RgbaImage, evenOutLighting: Boolean, cancel: CancellationToken): CleanPhotoOutcome {
        val result = CleanPhoto.run(image, CleanPhotoOptions(evenLighting = evenOutLighting && supportsFlatten), cancel)
        return CleanPhotoOutcome(result.image, CleanPhotoEngines.derivationOf(result.report))
    }
}
