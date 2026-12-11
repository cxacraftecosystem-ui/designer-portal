package com.designprototype.workshop.data

import com.offlinetracer.imaging.RgbaImage
import com.offlinetracer.pipeline.CancellationToken
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method

class CleanPhotoOutcome(val image: RgbaImage, val derivation: JsonObject)

interface CleanPhotoEngine {
    val supportsFlatten: Boolean
    val jpegQuality: Int
    fun clean(image: RgbaImage, evenOutLighting: Boolean, cancel: CancellationToken): CleanPhotoOutcome
}

object CleanPhotoEngines {
    const val ENGINE_CLASS: String = "com.offlinetracer.pipeline.CleanPhoto"

    const val EVEN_LIGHTING_APPLIED: Boolean = false

    val current: CleanPhotoEngine? by lazy { locate(ENGINE_CLASS) }

    private val reportJson = Json { encodeDefaults = true }

    fun locate(
        className: String,
        loader: ClassLoader? = CleanPhotoEngines::class.java.classLoader,
    ): CleanPhotoEngine? = runCatching { bind(Class.forName(className, true, loader)) }.getOrNull()

    fun bind(owner: Class<*>): CleanPhotoEngine? = runCatching {
        val instance = owner.getField("INSTANCE").get(null)
        val run = owner.methods.first { method ->
            method.name == "run" &&
                method.parameterCount == 3 &&
                method.parameterTypes[0].isAssignableFrom(RgbaImage::class.java) &&
                method.parameterTypes[2] == CancellationToken::class.java
        }
        val options = run.parameterTypes[1].getConstructor().newInstance()
        val image = run.returnType.getMethod("getImage").takeIf { RgbaImage::class.java.isAssignableFrom(it.returnType) }
            ?: return null
        val report = run.returnType.getMethod("getReport")
        val companion = report.returnType.getField("Companion").get(null)
        @Suppress("UNCHECKED_CAST")
        val serializer = companion.javaClass.getMethod("serializer").invoke(companion) as KSerializer<Any?>
        val quality = runCatching { owner.getField("JPEG_QUALITY").getInt(null) }.getOrDefault(CleanPhotoCopy.JPEG_QUALITY)
        ReflectedCleanPhoto(instance, run, options, image, report, serializer, quality, reportJson)
    }.getOrNull()
}

private class ReflectedCleanPhoto(
    private val instance: Any?,
    private val run: Method,
    private val options: Any,
    private val image: Method,
    private val report: Method,
    private val serializer: KSerializer<Any?>,
    override val jpegQuality: Int,
    private val json: Json,
) : CleanPhotoEngine {
    override val supportsFlatten: Boolean = CleanPhotoEngines.EVEN_LIGHTING_APPLIED

    override fun clean(image: RgbaImage, evenOutLighting: Boolean, cancel: CancellationToken): CleanPhotoOutcome {
        val result = try {
            run.invoke(instance, image, options, cancel)
        } catch (failure: InvocationTargetException) {
            throw failure.cause ?: failure
        } ?: throw IllegalStateException(CleanPhotoCopy.CLEAN_FAILED)
        val cleaned = this.image.invoke(result) as RgbaImage
        val body = json.encodeToJsonElement(serializer, report.invoke(result)).jsonObject
        return CleanPhotoOutcome(cleaned, CleanPhotoCopy.derivation(body))
    }
}
