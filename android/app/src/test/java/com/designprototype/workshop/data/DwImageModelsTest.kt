package com.designprototype.workshop.data

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DwImageModelsTest {
    private val mib = 1024L * 1024L

    private fun measured(
        ramMib: Long?,
        freeStorage: Long? = 8L * 1024L * mib,
        abis: List<String> = listOf("arm64-v8a", "armeabi-v7a"),
        lowRam: Boolean? = false,
    ) = DwDeviceMeasurement(
        totalRamBytes = ramMib?.let { it * mib },
        lowRamDevice = lowRam,
        freeStorageBytes = freeStorage,
        abis = abis,
    )

    private fun file(model: DwImageModel, bytes: Long = model.file.bytes, sha: String = model.file.sha256) =
        DwAsrManifestFile(
            fileName = model.file.fileName,
            url = "/api/${dwModelArtifactFilePath(model.artifactId, model.file.fileName)}",
            bytes = bytes,
            sha256 = sha,
            available = true,
        )

    private fun row(model: DwImageModel, files: List<DwAsrManifestFile> = listOf(file(model)), kind: String = "image") =
        DwModelArtifactRow(
            artifactId = model.artifactId,
            kind = kind,
            role = model.role.wire,
            minDeviceClass = model.minDeviceClass.name,
            requiredAbis = model.requiredAbis,
            available = true,
            totalBytes = model.file.bytes,
            files = files,
        )

    @Test
    fun theCatalogueHoldsTheTwoPinnedExports() {
        assertEquals(listOf("teed-biped-5-opset17", "nafnet-sidd-width32-opset17"), DW_IMAGE_MODELS.map { it.artifactId })
        assertEquals("model.fp32.onnx", DW_IMAGE_MODEL_TEED.file.fileName)
        assertEquals(254_585L, DW_IMAGE_MODEL_TEED.file.bytes)
        assertEquals("model.fp16.onnx", DW_IMAGE_MODEL_NAFNET.file.fileName)
        assertEquals(58_852_486L, DW_IMAGE_MODEL_NAFNET.file.bytes)
        assertEquals(DwDeviceClass.SMALL_4GB, DW_IMAGE_MODEL_TEED.minDeviceClass)
        assertEquals(DwDeviceClass.MID_6_TO_8GB, DW_IMAGE_MODEL_NAFNET.minDeviceClass)
        assertEquals(listOf("arm64-v8a"), DW_IMAGE_MODEL_NAFNET.requiredAbis)
        assertEquals(DW_IMAGE_MODEL_NAFNET, dwImageModel("nafnet-sidd-width32-opset17"))
        assertNull(dwImageModel("nafnet"))
    }

    @Test
    fun theRoutePathsAreBareSegmentsUnderModelArtifacts() {
        assertEquals(
            "model-artifacts/teed-biped-5-opset17/files/model.fp32.onnx",
            dwModelArtifactFilePath("teed-biped-5-opset17", "model.fp32.onnx"),
        )
        assertEquals(
            "https://api.example/api/model-artifacts/teed-biped-5-opset17/files/model.fp32.onnx",
            dwModelArtifactFileUrl("https://api.example/api/", "teed-biped-5-opset17", "model.fp32.onnx"),
        )
        assertTrue(runCatching { dwModelArtifactFilePath("..", "model.fp32.onnx") }.isFailure)
        assertTrue(runCatching { dwModelArtifactFilePath("teed", "a/b.onnx") }.isFailure)
    }

    @Test
    fun theListingParsesWithUnknownFieldsIgnored() {
        val body = """
            {"artifacts":[{"artifactId":"teed-biped-5-opset17","kind":"image","role":"edge",
              "minDeviceClass":"SMALL_4GB","requiredAbis":[],"web":{"minDeviceMemoryGb":2,"requiresWebGpu":false},
              "available":true,"totalBytes":254585,
              "files":[{"fileName":"model.fp32.onnx","url":"/api/model-artifacts/teed-biped-5-opset17/files/model.fp32.onnx",
                "mediaType":"application/octet-stream","bytes":254585,
                "sha256":"040cd759d5a59d4718fd69a07bf555c6341e4a54ef39f449847d1526553777be","available":true}]}]}
        """.trimIndent()
        val listing = ApiClient.json.decodeFromString(DwModelArtifactListing.serializer(), body)
        val only = listing.artifacts.single()
        assertEquals("image", only.kind)
        assertEquals("edge", only.role)
        assertEquals("SMALL_4GB", only.minDeviceClass)
        assertEquals(254_585L, only.files.single().bytes)
        assertEquals(DwAsrManifestVerdict.AGREES, dwImageModelVerdict(only, DW_IMAGE_MODEL_TEED))
    }

    @Test
    fun theListingMustAgreeWithThePinOnSizeAndDigest() {
        val teed = DW_IMAGE_MODEL_TEED
        assertEquals(DwAsrManifestVerdict.AGREES, dwImageModelVerdict(row(teed), teed))
        assertEquals(DwAsrManifestVerdict.DISAGREES_ON_SIZE, dwImageModelVerdict(row(teed, listOf(file(teed, bytes = 1L))), teed))
        assertEquals(
            DwAsrManifestVerdict.DISAGREES_ON_DIGEST,
            dwImageModelVerdict(row(teed, listOf(file(teed, sha = "0".repeat(64)))), teed),
        )
        assertEquals(DwAsrManifestVerdict.NOT_PUBLISHED, dwImageModelVerdict(row(teed, listOf(file(teed, sha = ""))), teed))
        assertEquals(DwAsrManifestVerdict.FILE_MISSING, dwImageModelVerdict(row(teed, emptyList()), teed))
        assertEquals(DwAsrManifestVerdict.ARTIFACT_ABSENT, dwImageModelVerdict(row(teed, kind = "speech"), teed))
        assertEquals(DwAsrManifestVerdict.ARTIFACT_ABSENT, dwImageModelVerdict(null, teed))
        assertEquals(DwAsrManifestVerdict.NOT_PUBLISHED, dwImageModelVerdict(row(teed).copy(available = false), teed))
    }

    @Test
    fun nothingIsOfferedWhileTheServerListsNoImageModels() {
        val phone = measured(ramMib = 12_000)
        assertTrue(dwImageModelOffers(null, phone).isEmpty())
        assertTrue(dwImageModelOffers(DwModelArtifactListing(), phone).isEmpty())
        val speechOnly = DwModelArtifactListing(listOf(DwModelArtifactRow(artifactId = "speech", kind = "speech", available = true)))
        assertTrue(dwImageModelOffers(speechOnly, phone).isEmpty())
        val tampered = DwModelArtifactListing(listOf(row(DW_IMAGE_MODEL_TEED, listOf(file(DW_IMAGE_MODEL_TEED, bytes = 7L)))))
        assertTrue(dwImageModelOffers(tampered, phone).isEmpty())
    }

    @Test
    fun theTierGateFollowsTheDeviceClass() {
        val listing = DwModelArtifactListing(listOf(row(DW_IMAGE_MODEL_TEED), row(DW_IMAGE_MODEL_NAFNET)))
        fun offered(measurement: DwDeviceMeasurement) =
            dwImageModelOffers(listing, measurement).filterIsInstance<DwImageModelOffer.Offered>().map { it.model.artifactId }

        assertEquals(emptyList<String>(), offered(measured(ramMib = null)))
        assertEquals(emptyList<String>(), offered(measured(ramMib = 2_000)))
        assertEquals(emptyList<String>(), offered(measured(ramMib = 6_000, lowRam = true)))
        assertEquals(listOf("teed-biped-5-opset17"), offered(measured(ramMib = 4_000)))
        assertEquals(listOf("teed-biped-5-opset17", "nafnet-sidd-width32-opset17"), offered(measured(ramMib = 8_000)))
        assertEquals(listOf("teed-biped-5-opset17", "nafnet-sidd-width32-opset17"), offered(measured(ramMib = 12_000)))

        assertEquals(DwTierRefusal.FREE_RAM_UNMEASURED, dwImageModelRefusal(DW_IMAGE_MODEL_TEED, measured(ramMib = null)))
        assertEquals(DwTierRefusal.DEVICE_TOO_SMALL, dwImageModelRefusal(DW_IMAGE_MODEL_TEED, measured(ramMib = 2_000)))
        assertEquals(DwTierRefusal.DEVICE_TOO_SMALL, dwImageModelRefusal(DW_IMAGE_MODEL_NAFNET, measured(ramMib = 4_000)))
    }

    @Test
    fun bothNeedArm64AndRoom() {
        val big = measured(ramMib = 12_000)
        assertEquals(DwTierRefusal.ABI_NOT_BUILT_FOR, dwImageModelRefusal(DW_IMAGE_MODEL_NAFNET, big.copy(abis = listOf("armeabi-v7a"))))
        assertEquals(DwTierRefusal.ABI_UNMEASURED, dwImageModelRefusal(DW_IMAGE_MODEL_NAFNET, big.copy(abis = emptyList())))
        assertEquals("arm64-v8a", DW_IMAGE_MODEL_RUNTIME_ABI)
        assertEquals(DwTierRefusal.ABI_NOT_BUILT_FOR, dwImageModelRefusal(DW_IMAGE_MODEL_TEED, big.copy(abis = listOf("armeabi-v7a", "armeabi"))))
        assertEquals(DwTierRefusal.ABI_NOT_BUILT_FOR, dwImageModelRefusal(DW_IMAGE_MODEL_TEED, big.copy(abis = listOf("x86_64", "x86"))))
        assertEquals(DwTierRefusal.ABI_UNMEASURED, dwImageModelRefusal(DW_IMAGE_MODEL_TEED, big.copy(abis = emptyList())))
        assertNull(dwImageModelRefusal(DW_IMAGE_MODEL_TEED, big.copy(abis = listOf("arm64-v8a"))))
        assertEquals(DwTierRefusal.FREE_STORAGE_UNMEASURED, dwImageModelRefusal(DW_IMAGE_MODEL_TEED, big.copy(freeStorageBytes = null)))
        val tight = DW_MODEL_FREE_STORAGE_MARGIN_BYTES + DW_IMAGE_MODEL_NAFNET.file.bytes - 1L
        assertEquals(DwTierRefusal.NOT_ENOUGH_FREE_STORAGE, dwImageModelRefusal(DW_IMAGE_MODEL_NAFNET, big.copy(freeStorageBytes = tight)))
        assertNull(dwImageModelRefusal(DW_IMAGE_MODEL_NAFNET, big.copy(freeStorageBytes = tight), alreadyHereBytes = 1L))
        val refused = dwImageModelOffers(DwModelArtifactListing(listOf(row(DW_IMAGE_MODEL_NAFNET))), big.copy(freeStorageBytes = 0L))
        assertEquals(DwTierRefusal.NOT_ENOUGH_FREE_STORAGE, (refused.single() as DwImageModelOffer.Refused).refusal)
    }

    @Test
    fun resumeContinuesOnlyOnAnHonouredRange() {
        assertEquals(0L, dwResumeStartFrom(0L, 100L, serverAcceptsRanges = true))
        assertEquals(40L, dwResumeStartFrom(40L, 100L, serverAcceptsRanges = true))
        assertEquals(0L, dwResumeStartFrom(40L, 100L, serverAcceptsRanges = false))
        assertEquals(0L, dwResumeStartFrom(100L, 100L, serverAcceptsRanges = true))
        assertEquals(0L, dwResumeStartFrom(140L, 100L, serverAcceptsRanges = true))

        assertEquals(40L, dwResumeStartAfterResponse(206, "bytes 40-99/100", askedFrom = 40L))
        assertEquals(0L, dwResumeStartAfterResponse(200, null, askedFrom = 40L))
        assertEquals(0L, dwResumeStartAfterResponse(206, "bytes 0-99/100", askedFrom = 40L))
        assertEquals(0L, dwResumeStartAfterResponse(206, null, askedFrom = 40L))
        assertEquals(0L, dwResumeStartAfterResponse(200, null, askedFrom = 0L))
    }

    @Test
    fun theDigestIsTheSha256OfTheBytes() {
        val dir = Files.createTempDirectory("dw-image-digest").toFile()
        try {
            val abc = File(dir, "abc.bin").apply { writeText("abc") }
            assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", dwSha256OfFile(abc))
            val empty = File(dir, "empty.bin").apply { writeBytes(ByteArray(0)) }
            assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", dwSha256OfFile(empty))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun onlyAVerifiedPartIsPromoted() {
        val root = Files.createTempDirectory("dw-image-store").toFile()
        try {
            val payload = "abc".toByteArray()
            val model = DW_IMAGE_MODEL_TEED.copy(
                file = DwAsrModelFile(
                    fileName = "model.fp32.onnx",
                    sha256 = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                    bytes = payload.size.toLong(),
                ),
            )
            val store = DwImageModelStore(root)
            store.dirFor(model).mkdirs()

            store.partFor(model).writeBytes("abd".toByteArray())
            assertEquals(DwImageModelInstallOutcome.DIGEST_MISMATCH, store.promote(model))
            assertFalse(store.partFor(model).exists())
            assertNull(store.installedFile(model))

            store.partFor(model).writeBytes("ab".toByteArray())
            assertEquals(2L, store.partialBytes(model))
            assertEquals(DwImageModelInstallOutcome.DIGEST_MISMATCH, store.promote(model))

            store.partFor(model).writeBytes(payload)
            assertEquals(DwImageModelInstallOutcome.INSTALLED, store.promote(model))
            assertTrue(store.verifyInstalled(model))
            assertEquals(
                DwImageModelInstallOutcome.ALREADY_INSTALLED,
                runBlocking { store.install(okhttp3.OkHttpClient(), "http://127.0.0.1:9/api/", model) },
            )

            store.fileFor(model).writeBytes("abd".toByteArray())
            assertFalse(store.verifyInstalled(model))
            store.remove(model)
            assertNull(store.installedFile(model))
        } finally {
            root.deleteRecursively()
        }
    }
}
