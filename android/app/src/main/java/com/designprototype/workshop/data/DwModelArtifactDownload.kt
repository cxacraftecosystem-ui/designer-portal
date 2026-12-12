package com.designprototype.workshop.data

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import okhttp3.OkHttpClient
import okhttp3.Request

private const val DW_MODEL_ARTIFACT_BUFFER = 64 * 1024

const val DW_IMAGE_MODEL_DIR_NAME: String = "image-models"

fun dwResumeStartFrom(partialBytes: Long, expectedBytes: Long, serverAcceptsRanges: Boolean): Long =
    when (dwResumePlan(partialBytes, expectedBytes, serverAcceptsRanges)) {
        DwResumeDecision.RESUME_FROM_PARTIAL -> partialBytes
        DwResumeDecision.START_FRESH, DwResumeDecision.DISCARD_AND_RESTART -> 0L
    }

fun dwResumeStartAfterResponse(statusCode: Int, contentRange: String?, askedFrom: Long): Long =
    if (askedFrom > 0L && dwRangeHonoured(statusCode, dwParseContentRangeStart(contentRange), askedFrom)) {
        askedFrom
    } else {
        0L
    }

fun dwSha256OfFile(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(DW_MODEL_ARTIFACT_BUFFER)
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            digest.update(buffer, 0, read)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

fun dwServerAcceptsRanges(client: OkHttpClient, url: String): Boolean = runCatching {
    client.newCall(Request.Builder().url(url).head().build()).execute().use { response ->
        response.isSuccessful &&
            response.header("Accept-Ranges")?.contains("bytes", ignoreCase = true) == true
    }
}.getOrDefault(false)

class DwModelArtifactSignedOut : IllegalStateException("you were signed out")

suspend fun dwFetchResumable(
    client: OkHttpClient,
    url: String,
    part: File,
    expectedBytes: Long,
    signedOut: () -> Exception = { DwModelArtifactSignedOut() },
    onMoved: suspend (Long) -> Unit = {},
): Long {
    val onDisk = if (part.isFile) part.length() else 0L
    if (onDisk == expectedBytes) return 0L

    val acceptsRanges = onDisk > 0L && dwServerAcceptsRanges(client, url)
    val askedFrom = dwResumeStartFrom(onDisk, expectedBytes, acceptsRanges)
    if (askedFrom == 0L) { val _ = runCatching { part.delete() } }

    val builder = Request.Builder().url(url).get()
    if (askedFrom > 0L) builder.header("Range", "bytes=$askedFrom-")
    client.newCall(builder.build()).execute().use { response ->
        if (response.code == 401) throw signedOut()
        if (!response.isSuccessful) throw IllegalStateException("the file was not available")
        val startFrom = dwResumeStartAfterResponse(response.code, response.header("Content-Range"), askedFrom)
        val body = response.body ?: throw IllegalStateException("no file arrived")

        var written = 0L
        body.byteStream().use { input ->
            FileOutputStream(part, startFrom > 0L).use { output ->
                val buffer = ByteArray(DW_MODEL_ARTIFACT_BUFFER)
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    written += read
                    if (startFrom + written > expectedBytes) {
                        throw IllegalStateException("what arrived was not the expected file")
                    }
                    output.write(buffer, 0, read)
                    onMoved(written)
                }
                output.flush()
                output.fd.sync()
            }
        }
        if (startFrom + written != expectedBytes) {
            throw IllegalStateException("the connection closed before the whole file arrived")
        }
        return written
    }
}

enum class DwImageModelInstallOutcome {
    INSTALLED,

    ALREADY_INSTALLED,

    DIGEST_MISMATCH,
}

fun dwImageModelRoot(context: Context): File = File(context.noBackupFilesDir, DW_IMAGE_MODEL_DIR_NAME)

class DwImageModelStore(private val root: File) {
    fun dirFor(model: DwImageModel): File = File(root, model.artifactId)

    fun fileFor(model: DwImageModel): File = File(dirFor(model), model.file.fileName)

    fun partFor(model: DwImageModel): File = File(dirFor(model), dwPartialFileName(model.file.fileName))

    fun partialBytes(model: DwImageModel): Long = partFor(model).let { if (it.isFile) it.length() else 0L }

    fun installedFile(model: DwImageModel): File? =
        fileFor(model).takeIf { it.isFile && it.length() == model.file.bytes }

    fun verifyInstalled(model: DwImageModel): Boolean {
        val file = installedFile(model) ?: return false
        return dwAsrVerify(model.file.sha256, dwSha256OfFile(file)) == DwAsrVerification.VERIFIED
    }

    fun promote(model: DwImageModel): DwImageModelInstallOutcome {
        val part = partFor(model)
        if (!part.isFile || part.length() != model.file.bytes ||
            dwAsrVerify(model.file.sha256, dwSha256OfFile(part)) != DwAsrVerification.VERIFIED
        ) {
            val _ = runCatching { part.delete() }
            return DwImageModelInstallOutcome.DIGEST_MISMATCH
        }
        val out = fileFor(model)
        val _ = runCatching { out.delete() }
        check(part.renameTo(out)) { "the verified file could not be moved into place" }
        return DwImageModelInstallOutcome.INSTALLED
    }

    fun remove(model: DwImageModel) {
        val _ = runCatching { fileFor(model).delete() }
        val _ = runCatching { partFor(model).delete() }
    }

    suspend fun install(
        client: OkHttpClient,
        apiBaseUrl: String,
        model: DwImageModel,
        onMoved: suspend (Long) -> Unit = {},
    ): DwImageModelInstallOutcome {
        if (verifyInstalled(model)) return DwImageModelInstallOutcome.ALREADY_INSTALLED
        dirFor(model).mkdirs()
        val url = dwModelArtifactFileUrl(apiBaseUrl, model.artifactId, model.file.fileName)
        dwFetchResumable(client, url, partFor(model), model.file.bytes, onMoved = onMoved)
        return promote(model)
    }
}
