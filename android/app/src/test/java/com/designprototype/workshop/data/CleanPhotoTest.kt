package com.designprototype.workshop.data

import com.offlinetracer.imaging.RgbaImage
import com.offlinetracer.pipeline.CancellationToken
import com.offlinetracer.pipeline.CancelledException
import com.offlinetracer.pipeline.CleanPhoto
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.Random
import kotlin.math.roundToInt

class CleanPhotoTest {
    private val wire = Json { ignoreUnknownKeys = true; explicitNulls = false }

    private fun media(
        id: String,
        derivedFromId: String? = null,
        copies: List<String> = emptyList(),
        type: String = "IMAGE",
        url: String? = "https://example.test/$id.jpg",
        linkedRecordType: String? = "product",
    ) = MediaFileDto(
        id = id,
        originalFilename = "$id.jpg",
        mediaType = type,
        url = url,
        linkedRecordType = linkedRecordType,
        derivedFromId = derivedFromId,
        derivedCopyIds = copies,
    )

    private val outbox = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private fun noisy(width: Int, height: Int): RgbaImage {
        val random = Random(7)
        return RgbaImage(width, height, IntArray(width * height) { i ->
            val v = (96 + (i % width) * 64 / width + random.nextGaussian() * 12).roundToInt().coerceIn(0, 255)
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        })
    }

    @Test
    fun theEngineIsAlwaysPresentAndSendsItsReportAsIs() {
        val engine = CleanPhotoEngines.current
        assertEquals(CleanPhoto.CAPABILITIES.evenLighting, engine.supportsFlatten)
        assertEquals(CleanPhoto.JPEG_QUALITY, engine.jpegQuality)
        val outcome = engine.clean(noisy(48, 40), evenOutLighting = true, cancel = CancellationToken())
        assertEquals(48, outcome.image.width)
        assertEquals(40, outcome.image.height)
        val body = outcome.derivation
        assertEquals("CLEAN_PHOTO", body["method"]!!.jsonPrimitive.content)
        assertTrue("sigmaY_before" in body)
        assertTrue("sigmaY_after" in body)
        assertFalse("sigmaYBefore" in body)
        assertEquals(CleanPhoto.CAPABILITIES.evenLighting, body["flattened"]!!.jsonPrimitive.boolean)
        assertEquals(CleanPhoto.CAPABILITIES.evenLighting, body["params"]!!.jsonObject["evenLighting"]!!.jsonPrimitive.boolean)
        assertEquals(48, body["width"]!!.jsonPrimitive.int)
    }

    @Test
    fun evenLightingReachesTheEngineOnlyOnceApplied() {
        val body = EngineCleanPhoto(supportsFlatten = true)
            .clean(noisy(24, 24), evenOutLighting = true, cancel = CancellationToken()).derivation
        assertTrue(body["params"]!!.jsonObject["evenLighting"]!!.jsonPrimitive.boolean)
    }

    @Test(expected = CancelledException::class)
    fun aCancelledCleanStops() {
        CleanPhotoEngines.current.clean(noisy(16, 16), false, CancellationToken().apply { cancel() })
    }

    @Test
    fun anOutboxEntryFromBeforeCopiesStillDecodes() {
        val stored = """{"id":"e1","type":"$OFFLINE_MEDIA_ONLY","payloadJson":"","label":"Media upload","createdAt":"2026-12-01T00:00:00Z","targetId":"p1",""" +
            """"media":[{"localPath":"/outbox/media/a.jpg","originalFilename":"a.jpg","mimeType":"image/jpeg","mediaType":"IMAGE","linkedType":"product"}]}"""
        val pm = outbox.decodeFromString(PendingEntry.serializer(), stored).media.single()
        assertNull(pm.derivedFromId)
        assertNull(pm.derivation)
        val body = wire.encodeToJsonElement(MediaCompleteRequest.serializer(), completeFor(pm)).jsonObject
        assertFalse("derivedFromId" in body)
        assertFalse("derivation" in body)
    }

    @Test
    fun aQueuedCopyCarriesItsOriginalToTheCompleteBody() {
        val derivation = CleanPhotoEngines.current.clean(noisy(16, 16), false, CancellationToken()).derivation
        val queued = PendingMedia(
            localPath = "/outbox/media/u.jpg",
            originalFilename = "DesignWorkshop_Product_2026-12-11_1100_Cleaned-Photo.jpg",
            mimeType = "image/jpeg",
            mediaType = "IMAGE",
            overrideBaseName = "DesignWorkshop_Product_2026-12-11_1100_Cleaned-Photo",
            processing = emptyList(),
            linkedType = "product",
            derivedFromId = "orig-1",
            derivation = derivation,
        )
        val entry = PendingEntry(
            id = "e2",
            type = OFFLINE_MEDIA_ONLY,
            payloadJson = "",
            label = CleanPhotoCopy.COPY_LABEL,
            media = listOf(queued),
            createdAt = "2026-12-11T05:30:00Z",
            targetId = "p1",
        )
        val back = outbox.decodeFromString(PendingEntry.serializer(), outbox.encodeToString(PendingEntry.serializer(), entry)).media.single()
        assertEquals(queued, back)
        val body = wire.encodeToJsonElement(MediaCompleteRequest.serializer(), completeFor(back)).jsonObject
        assertEquals("orig-1", body["derivedFromId"]!!.jsonPrimitive.content)
        assertEquals(derivation, body["derivation"])
        assertEquals("product", body["linkedRecordType"]!!.jsonPrimitive.content)
        assertEquals("p1", body["linkedRecordId"]!!.jsonPrimitive.content)
    }

    private fun completeFor(pm: PendingMedia) = pendingMediaCompleteRequest(
        pm = pm,
        filename = pm.originalFilename,
        linkedRecordType = pm.linkedType.orEmpty(),
        linkedRecordId = "p1",
        objectKey = "media/u/k/${pm.originalFilename}",
        bucket = null,
        publicUrl = null,
        sizeBytes = 10,
        recordedAt = "2026-12-11T05:30:00Z",
    )

    @Test
    fun aReportWithoutItsMethodGetsOne() {
        val bare = JsonObject(mapOf("engineVersion" to JsonPrimitive("1.1.0")))
        assertEquals("CLEAN_PHOTO", CleanPhotoCopy.derivation(bare)["method"]!!.jsonPrimitive.content)
        val full = JsonObject(mapOf("method" to JsonPrimitive("CLEAN_PHOTO")))
        assertSame(full, CleanPhotoCopy.derivation(full))
    }

    @Test
    fun completeRequestSendsDerivationOnlyForACopy() {
        val plain = MediaCompleteRequest("a.jpg", "IMAGE", "image/jpeg", 10, "k")
        val plainJson = wire.encodeToJsonElement(MediaCompleteRequest.serializer(), plain).jsonObject
        assertFalse("derivedFromId" in plainJson)
        assertFalse("derivation" in plainJson)

        val derivation = CleanPhotoEngines.current.clean(noisy(8, 8), false, CancellationToken()).derivation
        val copy = plain.copy(derivedFromId = "orig-1", derivation = derivation)
        val copyJson = wire.encodeToJsonElement(MediaCompleteRequest.serializer(), copy).jsonObject
        assertEquals("orig-1", copyJson["derivedFromId"]!!.jsonPrimitive.content)
        assertEquals(derivation, copyJson["derivation"])
        assertEquals("IMAGE", copyJson["mediaType"]!!.jsonPrimitive.content)
        assertEquals("image/jpeg", copyJson["mimeType"]!!.jsonPrimitive.content)
    }

    @Test
    fun mediaRowsReadTheDerivedFields() {
        val legacy = wire.decodeFromString(MediaFileDto.serializer(), """{"id":"a","originalFilename":"a.jpg","mediaType":"IMAGE"}""")
        assertNull(legacy.derivedFromId)
        assertNull(legacy.derivation)
        assertEquals(emptyList<String>(), legacy.derivedCopyIds)

        val copy = wire.decodeFromString(
            MediaFileDto.serializer(),
            """{"id":"b","originalFilename":"b.jpg","mediaType":"IMAGE","derivedFromId":"a","derivation":{"method":"CLEAN_PHOTO"},"derivedCopyIds":[]}""",
        )
        assertEquals("a", copy.derivedFromId)
        assertEquals("CLEAN_PHOTO", copy.derivation!!["method"]!!.jsonPrimitive.content)
    }

    @Test
    fun rowsAreLabelled() {
        assertEquals("Cleaned copy", CleanPhotoCopy.rowLabel(media("b", derivedFromId = "a")))
        assertEquals("Has a cleaned copy", CleanPhotoCopy.rowLabel(media("a", copies = listOf("b"))))
        assertEquals("Has a cleaned copy", CleanPhotoCopy.rowLabel(media("a"), savedHere = true))
        assertNull(CleanPhotoCopy.rowLabel(media("a")))
    }

    @Test
    fun aQueuedCopyAttachesToTheOriginalsRecordOrToTheOriginalItself() {
        assertEquals("product" to "p-a", CleanPhotoCopy.queueTarget(media("a").copy(linkedRecordId = "p-a")))
        assertEquals("media" to "loose", CleanPhotoCopy.queueTarget(media("loose", linkedRecordType = null)))
        assertEquals("media" to "blank", CleanPhotoCopy.queueTarget(media("blank", linkedRecordType = " ").copy(linkedRecordId = "")))
    }

    @Test
    fun onlyAnOriginalImageWithAUrlMayBeCleaned() {
        assertTrue(CleanPhotoCopy.mayClean(media("a")))
        assertFalse(CleanPhotoCopy.mayClean(media("b", derivedFromId = "a")))
        assertFalse(CleanPhotoCopy.mayClean(media("v", type = "VIDEO")))
        assertFalse(CleanPhotoCopy.mayClean(media("n", url = null)))
    }

    @Test
    fun copiesSitBesideTheirOriginals() {
        val list = listOf(
            media("c1", derivedFromId = "a"),
            media("x"),
            media("a", copies = listOf("c1", "c2")),
            media("c2", derivedFromId = "a"),
            media("orphan", derivedFromId = "gone"),
        )
        assertEquals(listOf("x", "a", "c1", "c2", "orphan"), CleanPhotoCopy.besideOriginals(list).map { it.id })
        val plain = listOf(media("p"), media("q"))
        assertSame(plain, CleanPhotoCopy.besideOriginals(plain))
    }

    @Test
    fun theCopyIsNamedThroughTheNamingHelper() {
        val at = Instant.parse("2026-12-11T05:30:00Z")
        assertEquals("DesignWorkshop_Product_2026-12-11_1100_Cleaned-Photo.jpg", CleanPhotoCopy.fileName(media("a"), at))
        assertEquals(
            "DesignWorkshop_2026-12-11_1100_Cleaned-Photo.jpg",
            CleanPhotoCopy.fileName(media("a", linkedRecordType = null), at),
        )
    }
}
