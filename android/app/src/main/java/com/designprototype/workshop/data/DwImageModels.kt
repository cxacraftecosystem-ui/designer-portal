package com.designprototype.workshop.data

const val DW_IMAGE_MODEL_RUNTIME_ABI: String = "arm64-v8a"

enum class DwImageModelRole(val wire: String) {
    EDGE("edge"),

    DENOISE("denoise"),
}

data class DwImageModel(
    val artifactId: String,
    val role: DwImageModelRole,
    val file: DwAsrModelFile,
    val minDeviceClass: DwDeviceClass,
    val requiredAbis: List<String> = emptyList(),
) {
    init {
        require(dwAsrIsBarePathSegment(artifactId)) { "“$artifactId” is not a bare artifact id" }
        require(minDeviceClass != DwDeviceClass.UNMEASURED) { "$artifactId needs a measured minimum device class" }
    }

    val files: List<DwAsrModelFile> get() = listOf(file)
}

val DW_IMAGE_MODEL_TEED: DwImageModel = DwImageModel(
    artifactId = "teed-biped-5-opset17",
    role = DwImageModelRole.EDGE,
    file = DwAsrModelFile(
        fileName = "model.fp32.onnx",
        sha256 = "040cd759d5a59d4718fd69a07bf555c6341e4a54ef39f449847d1526553777be",
        bytes = 254_585L,
    ),
    minDeviceClass = DwDeviceClass.SMALL_4GB,
)

val DW_IMAGE_MODEL_NAFNET: DwImageModel = DwImageModel(
    artifactId = "nafnet-sidd-width32-opset17",
    role = DwImageModelRole.DENOISE,
    file = DwAsrModelFile(
        fileName = "model.fp16.onnx",
        sha256 = "2ebb2a0b6787aac210c26b7e4fa971bf4bfafa29623d076844b75c3f913f3246",
        bytes = 58_852_486L,
    ),
    minDeviceClass = DwDeviceClass.MID_6_TO_8GB,
    requiredAbis = listOf("arm64-v8a"),
)

val DW_IMAGE_MODELS: List<DwImageModel> = listOf(DW_IMAGE_MODEL_TEED, DW_IMAGE_MODEL_NAFNET)

fun dwImageModel(artifactId: String): DwImageModel? = DW_IMAGE_MODELS.firstOrNull { it.artifactId == artifactId }

fun dwImageModelVerdict(row: DwModelArtifactRow?, pinned: DwImageModel): DwAsrManifestVerdict =
    dwModelArtifactVerdict(row, pinned.artifactId, DW_MODEL_ARTIFACT_KIND_IMAGE, pinned.files)

fun dwDeviceClassAtLeast(actual: DwDeviceClass, minimum: DwDeviceClass): Boolean =
    actual != DwDeviceClass.UNMEASURED && actual.ordinal >= minimum.ordinal

fun dwImageModelRefusal(
    model: DwImageModel,
    measurement: DwDeviceMeasurement,
    alreadyHereBytes: Long = 0L,
): DwTierRefusal? {
    val deviceClass = dwDeviceClass(measurement)
    if (deviceClass == DwDeviceClass.UNMEASURED) return DwTierRefusal.FREE_RAM_UNMEASURED
    if (!dwDeviceClassAtLeast(deviceClass, model.minDeviceClass)) return DwTierRefusal.DEVICE_TOO_SMALL
    if (measurement.abis.isEmpty()) return DwTierRefusal.ABI_UNMEASURED
    if (DW_IMAGE_MODEL_RUNTIME_ABI !in measurement.abis) return DwTierRefusal.ABI_NOT_BUILT_FOR
    if (model.requiredAbis.isNotEmpty() && model.requiredAbis.none { it in measurement.abis }) {
        return DwTierRefusal.ABI_NOT_BUILT_FOR
    }
    val free = measurement.freeStorageBytes ?: return DwTierRefusal.FREE_STORAGE_UNMEASURED
    val need = (model.file.bytes - alreadyHereBytes).coerceAtLeast(0L) + DW_MODEL_FREE_STORAGE_MARGIN_BYTES
    if (free < need) return DwTierRefusal.NOT_ENOUGH_FREE_STORAGE
    return null
}

sealed interface DwImageModelOffer {
    val model: DwImageModel

    data class Offered(override val model: DwImageModel, val row: DwModelArtifactRow) : DwImageModelOffer

    data class Refused(override val model: DwImageModel, val refusal: DwTierRefusal) : DwImageModelOffer
}

fun dwImageModelOffers(
    listing: DwModelArtifactListing?,
    measurement: DwDeviceMeasurement,
): List<DwImageModelOffer> {
    val rows = listing?.artifacts.orEmpty().filter { it.kind == DW_MODEL_ARTIFACT_KIND_IMAGE }
    return DW_IMAGE_MODELS.mapNotNull { pinned ->
        val row = rows.firstOrNull { it.artifactId == pinned.artifactId } ?: return@mapNotNull null
        if (dwImageModelVerdict(row, pinned) != DwAsrManifestVerdict.AGREES) return@mapNotNull null
        val refusal = dwImageModelRefusal(pinned, measurement)
        if (refusal == null) DwImageModelOffer.Offered(pinned, row) else DwImageModelOffer.Refused(pinned, refusal)
    }
}
