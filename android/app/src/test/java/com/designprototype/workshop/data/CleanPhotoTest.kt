package com.designprototype.workshop.data

import com.offlinetracer.imaging.RgbaImage
import com.offlinetracer.pipeline.CancellationToken
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

data class FakeCleanOptions(val strength: Float = 1f, val deblock: Boolean = true, val evenLighting: Boolean = false)

@Serializable
data class FakeCleanParams(val strength: Double, val evenLighting: Boolean)

@Serializable
data class FakeCleanReport(
    val method: String = "CLEAN_PHOTO",
    val engineVersion: String,
    val params: FakeCleanParams,
    @SerialName("sigmaY_before") val sigmaYBefore: Double,
    @SerialName("sigmaY_after") val sigmaYAfter: Double,
    val flattened: Boolean,
)

class FakeCleanResult(val image: RgbaImage, val report: FakeCleanReport)

object FakeCleanPhoto {
    const val JPEG_QUALITY: Int = 91
    var lastOptions: FakeCleanOptions? = null
    var lastCancel: CancellationToken? = null

    fun run(
        src: RgbaImage,
        options: FakeCleanOptions = FakeCleanOptions(),
        cancel: CancellationToken = CancellationToken(),
    ): FakeCleanResult {
        lastOptions = options
        lastCancel = cancel
        val out = RgbaImage(src.width, src.height, IntArray(src.pixels.size) { 0xFF808080.toInt() })
        return FakeCleanResult(
            out,
            FakeCleanReport(
                engineVersion = "1.1.0",
                params = FakeCleanParams(options.strength.toDouble(), options.evenLighting),
                sigmaYBefore = 6.5,
                sigmaYAfter = 1.25,
                flattened = false,
            ),
        )
    }
}

object FakeImageOnlyCleanPhoto {
    fun run(src: RgbaImage, options: FakeCleanOptions, cancel: CancellationToken): RgbaImage = src
}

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

    @Test
    fun theAdapterRunsTheEngineAndSendsItsReportAsIs() {
        val engine = CleanPhotoEngines.bind(FakeCleanPhoto::class.java)
        assertNotNull(engine)
        engine!!
        assertFalse(engine.supportsFlatten)
        assertEquals(91, engine.jpegQuality)
        val cancel = CancellationToken()
        val outcome = engine.clean(RgbaImage(2, 1, intArrayOf(0, 0)), evenOutLighting = true, cancel = cancel)
        assertEquals(FakeCleanOptions(), FakeCleanPhoto.lastOptions)
        assertSame(cancel, FakeCleanPhoto.lastCancel)
        assertEquals(2, outcome.image.width)
        assertEquals(0xFF808080.toInt(), outcome.image.pixels[0])
        val body = outcome.derivation
        assertEquals("CLEAN_PHOTO", body["method"]!!.jsonPrimitive.content)
        assertEquals("1.1.0", body["engineVersion"]!!.jsonPrimitive.content)
        assertEquals(6.5, body["sigmaY_before"]!!.jsonPrimitive.double, 0.0)
        assertEquals(1.25, body["sigmaY_after"]!!.jsonPrimitive.double, 0.0)
        assertFalse(body["flattened"]!!.jsonPrimitive.boolean)
        assertFalse(body["params"]!!.jsonObject["evenLighting"]!!.jsonPrimitive.boolean)
    }

    @Test
    fun theAdapterStaysAbsentWithoutTheEngine() {
        assertNull(CleanPhotoEngines.bind(FakeImageOnlyCleanPhoto::class.java))
        assertNull(CleanPhotoEngines.bind(String::class.java))
        assertNull(CleanPhotoEngines.locate("com.offlinetracer.pipeline.NoSuchCleanPhoto"))
        assertNotNull(CleanPhotoEngines.locate(FakeCleanPhoto::class.java.name))
    }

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

        val derivation = CleanPhotoEngines.bind(FakeCleanPhoto::class.java)!!
            .clean(RgbaImage(1, 1, intArrayOf(0)), false, CancellationToken()).derivation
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
