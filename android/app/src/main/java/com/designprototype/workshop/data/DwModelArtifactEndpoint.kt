package com.designprototype.workshop.data

import kotlinx.serialization.Serializable
import retrofit2.http.GET
import retrofit2.http.Path

const val DW_MODEL_ARTIFACT_ENDPOINT_PREFIX: String = "model-artifacts"

const val DW_MODEL_ARTIFACT_KIND_IMAGE: String = "image"

const val DW_MODEL_ARTIFACT_KIND_SPEECH: String = "speech"

fun dwModelArtifactManifestPath(artifactId: String): String =
    "$DW_MODEL_ARTIFACT_ENDPOINT_PREFIX/${requireBare(artifactId, "artifact id")}"

fun dwModelArtifactFilePath(artifactId: String, fileName: String): String =
    "${dwModelArtifactManifestPath(artifactId)}/files/${requireBare(fileName, "file name")}"

fun dwModelArtifactFileUrl(apiBaseUrl: String, artifactId: String, fileName: String): String =
    dwAsrModelEndpointUrl(apiBaseUrl, dwModelArtifactFilePath(artifactId, fileName))

@Serializable
data class DwModelArtifactRow(
    val artifactId: String = "",
    val kind: String = "",
    val role: String? = null,
    val version: String = "",
    val minDeviceClass: String? = null,
    val requiredAbis: List<String> = emptyList(),
    val available: Boolean = false,
    val unavailableReason: String? = null,
    val detail: String? = null,
    val totalBytes: Long? = null,
    val files: List<DwAsrManifestFile> = emptyList(),
)

@Serializable
data class DwModelArtifactListing(
    val artifacts: List<DwModelArtifactRow> = emptyList(),
)

interface DwModelArtifactEndpointApi {
    @GET(DW_MODEL_ARTIFACT_ENDPOINT_PREFIX)
    suspend fun modelArtifacts(): DwModelArtifactListing

    @GET("$DW_MODEL_ARTIFACT_ENDPOINT_PREFIX/{artifactId}")
    suspend fun modelArtifact(@Path("artifactId") artifactId: String): DwModelArtifactRow
}

fun dwModelArtifactVerdict(
    row: DwModelArtifactRow?,
    artifactId: String,
    kind: String,
    pinnedFiles: List<DwAsrModelFile>,
): DwAsrManifestVerdict {
    if (row == null) return DwAsrManifestVerdict.ARTIFACT_ABSENT
    if (row.artifactId != artifactId || row.kind != kind) return DwAsrManifestVerdict.ARTIFACT_ABSENT
    if (!row.available) return DwAsrManifestVerdict.NOT_PUBLISHED
    val published = row.files.associateBy { it.fileName }
    pinnedFiles.forEach { want ->
        val got = published[want.fileName] ?: return DwAsrManifestVerdict.FILE_MISSING
        if (!got.available) return DwAsrManifestVerdict.NOT_PUBLISHED
        val bytes = got.bytes ?: return DwAsrManifestVerdict.NOT_PUBLISHED
        val digest = got.sha256?.trim().orEmpty()
        if (digest.isEmpty()) return DwAsrManifestVerdict.NOT_PUBLISHED
        if (bytes != want.bytes) return DwAsrManifestVerdict.DISAGREES_ON_SIZE
        if (dwAsrVerify(want.sha256, digest) != DwAsrVerification.VERIFIED) {
            return DwAsrManifestVerdict.DISAGREES_ON_DIGEST
        }
    }
    return DwAsrManifestVerdict.AGREES
}
