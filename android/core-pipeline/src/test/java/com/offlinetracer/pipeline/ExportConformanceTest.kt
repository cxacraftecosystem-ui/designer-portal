package com.offlinetracer.pipeline

import com.offlinetracer.export.ExportFormat
import com.offlinetracer.export.ExportOptions
import com.offlinetracer.export.Exporter
import com.offlinetracer.export.FrameStep
import com.offlinetracer.export.PhotoScale
import com.offlinetracer.export.ScalePlane
import com.offlinetracer.export.TrueScale
import com.offlinetracer.imaging.RgbaImage
import com.offlinetracer.vector.VecDocument
import java.io.File
import java.security.MessageDigest
import java.util.zip.InflaterInputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

class ExportConformanceTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val root: File = conformanceDir()
    private val spec: JsonObject = json.parseToJsonElement(File(root, EXPORTS_FILE).readText()).jsonObject
    private val documents: JsonObject = spec["documents"]!!.jsonObject
    private val cases: List<JsonObject> = spec["cases"]!!.jsonArray.map { it.jsonObject }
    private val traced: List<JsonObject> = spec["traced"]!!.jsonArray.map { it.jsonObject }
    private val fixtures: List<JsonObject> =
        json.parseToJsonElement(File(root, FIXTURES_FILE).readText()).jsonObject["fixtures"]!!.jsonArray.map { it.jsonObject }
    private val expectedDir: File = System.getenv("TRACE_CONFORMANCE_EXPECTED")?.takeIf { it.isNotBlank() }
        ?.let { File(it).absoluteFile } ?: File(root, "expected")

    @Test
    fun everyCaseWritesTheWebBytesAndPhysicalSize() {
        val expected = json.parseToJsonElement(File(expectedDir, EXPORTS_FILE).readText())
            .jsonObject["sha256"]!!.jsonObject
        val problems = ArrayList<String>()
        var scaled = 0
        var unscaled = 0
        for (c in cases) {
            val id = c["id"]!!.jsonPrimitive.content
            val mm = c["mmPerPx"]?.jsonPrimitive?.doubleOrNull
            val doc = decodeDocument(documents[c["document"]!!.jsonPrimitive.content]!!.jsonObject)
            val bytes = exportAll(doc, mm)
            val physical = c["physical"]?.takeIf { it !is JsonNull }?.jsonObject
            if (physical == null) {
                assertNull(mm, "$id has no physical size, so it must be unscaled")
                unscaled++
                assertUnscaled(id, doc, bytes)
            } else {
                assertNotNull(mm, "$id has a physical size but no scale")
                scaled++
                assertPhysical(id, bytes, physical)
            }
            val wanted = expected[id]?.jsonObject ?: fail("$EXPORTS_FILE in $expectedDir has no hashes for $id")
            for (format in FORMATS) {
                val actual = sha256(bytes.getValue(format))
                val web = wanted[format.name]!!.jsonPrimitive.content
                if (actual != web) problems.add("$id ${format.name}: $actual differs from the web's $web")
            }
        }
        assertTrue(scaled > 0, "$EXPORTS_FILE lists no scaled cases")
        assertTrue(unscaled > 0, "$EXPORTS_FILE lists no unscaled cases")
        if (problems.isNotEmpty()) fail("${problems.size} exports differ from the web:\n" + problems.joinToString("\n"))
    }

    @Test
    fun everyTracedCaseComposesItsScaleThroughTheEnginesOwnFrame() {
        assertTrue(traced.isNotEmpty(), "$EXPORTS_FILE lists no traced cases")
        val runs = HashMap<String, TraceResult>()
        for (t in traced) {
            val id = t["id"]!!.jsonPrimitive.content
            val fixtureId = t["fixture"]!!.jsonPrimitive.content
            val result = runs.getOrPut(fixtureId) {
                val fixture = fixtures.firstOrNull { it["id"]!!.jsonPrimitive.content == fixtureId }
                    ?: fail("$id names the unknown fixture $fixtureId")
                Pipeline.run(
                    decodeInput(File(root, fixture["input"]!!.jsonPrimitive.content)),
                    params(fixture),
                    classify = false,
                )
            }
            assertFalse(result.rectified, "$id rectified")
            val scale = t["scale"]!!.jsonObject
            val photo = PhotoScale(
                scale["mmPerPx"]!!.jsonPrimitive.double,
                ScalePlane.valueOf(scale["plane"]!!.jsonPrimitive.content),
            )
            val steps = t["steps"]!!.jsonArray.map { step(it.jsonObject) }
            val mm = TrueScale.workingScale(photo, steps + TrueScale.engineSteps(result.rectified))
            assertEquals(t["mmPerPx"]?.jsonPrimitive?.doubleOrNull, mm, "$id working scale")
            val bytes = exportAll(result.document, mm)
            val physical = t["physical"]?.takeIf { it !is JsonNull }?.jsonObject
            if (physical != null) {
                assertPhysical(id, bytes, physical)
            } else {
                assertFalse(svgSize(bytes.getValue(ExportFormat.SVG)).first.endsWith("mm"), "$id not to scale")
            }
        }
    }

    private fun assertUnscaled(id: String, doc: VecDocument, bytes: Map<ExportFormat, ByteArray>) {
        assertFalse(svgSize(bytes.getValue(ExportFormat.SVG)).first.endsWith("mm"), "$id SVG not to scale")
        assertNull(dxfUnits(bytes.getValue(ExportFormat.DXF)), "$id DXF has no units")
        for (format in FORMATS) {
            val plain = Exporter.export(doc, null, ExportOptions(format))
            assertContentEquals(plain, bytes.getValue(format), "$id ${format.name} keeps the unscaled bytes")
            for (invalid in INVALID_SCALES) {
                assertContentEquals(
                    plain,
                    Exporter.export(doc, null, ExportOptions(format, mmPerPx = invalid)),
                    "$id ${format.name} treats mmPerPx $invalid as unscaled",
                )
            }
        }
    }

    private fun assertPhysical(id: String, bytes: Map<ExportFormat, ByteArray>, physical: JsonObject) {
        val svg = physical["svg"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(svg[0] to svg[1], svgSize(bytes.getValue(ExportFormat.SVG)), "$id SVG size")
        physical["pdf"]?.jsonPrimitive?.contentOrNull?.let {
            assertEquals(it, pdfMediaBox(bytes.getValue(ExportFormat.PDF)), "$id PDF page")
        }
        physical["eps"]?.jsonPrimitive?.contentOrNull?.let {
            assertEquals(it, epsBoundingBox(bytes.getValue(ExportFormat.EPS)), "$id EPS box")
        }
        physical["dxf"]?.jsonArray?.map { it.jsonPrimitive.content }?.let {
            assertEquals(it[0] to it[1], dxfExtMax(bytes.getValue(ExportFormat.DXF)), "$id DXF extent")
        }
        assertEquals("4", dxfUnits(bytes.getValue(ExportFormat.DXF)), "$id DXF units")
    }

    private fun exportAll(doc: VecDocument, mmPerPx: Double?): Map<ExportFormat, ByteArray> =
        FORMATS.associateWith { Exporter.export(doc, null, ExportOptions(it, mmPerPx = mmPerPx)) }

    private fun text(bytes: ByteArray): String = String(bytes, Charsets.UTF_8)

    private fun svgSize(bytes: ByteArray): Pair<String, String> {
        val m = Regex("<svg [^>]*width=\"([^\"]+)\" height=\"([^\"]+)\"").find(text(bytes)) ?: return "" to ""
        return m.groupValues[1] to m.groupValues[2]
    }

    private fun pdfMediaBox(bytes: ByteArray): String =
        Regex("/MediaBox \\[([^\\]]+)]").find(text(bytes))?.groupValues?.get(1) ?: ""

    private fun epsBoundingBox(bytes: ByteArray): String =
        Regex("%%BoundingBox: ([^\\n]+)").find(text(bytes))?.groupValues?.get(1) ?: ""

    private fun dxfExtMax(bytes: ByteArray): Pair<String, String> {
        val lines = text(bytes).split("\r\n")
        val at = lines.indexOf("\$EXTMAX")
        return if (at < 0) "" to "" else lines[at + 2] to lines[at + 4]
    }

    private fun dxfUnits(bytes: ByteArray): String? {
        val lines = text(bytes).split("\r\n")
        val at = lines.indexOf("\$INSUNITS")
        return if (at < 0) null else lines[at + 2]
    }

    private fun step(o: JsonObject): FrameStep = when (val kind = o["kind"]!!.jsonPrimitive.content) {
        "crop" -> FrameStep.Crop
        "rectify" -> FrameStep.Rectify
        "resize" -> FrameStep.Resize(o["factor"]!!.jsonPrimitive.double)
        else -> fail("unknown frame step $kind")
    }

    private fun decodeDocument(web: JsonObject): VecDocument {
        val project = buildJsonObject {
            put("width", maxOf(1.0, number(web["width"], 1.0)))
            put("height", maxOf(1.0, number(web["height"], 1.0)))
            put("background", colour(web["background"], null))
            put(
                "layers",
                buildJsonArray {
                    web["layers"]?.jsonArray?.forEachIndexed { index, l -> add(layer(l.jsonObject, index)) }
                },
            )
        }
        return ProjectCodec.decodeDocument(project.toString())
    }

    private fun layer(l: JsonObject, index: Int): JsonObject = buildJsonObject {
        put("id", l["id"]?.jsonPrimitive?.contentOrNull ?: "layer$index")
        put("name", l["name"]?.jsonPrimitive?.contentOrNull ?: "Layer ${index + 1}")
        put("visible", l["visible"]?.jsonPrimitive?.booleanOrNull ?: true)
        put("locked", l["locked"]?.jsonPrimitive?.booleanOrNull ?: false)
        put("opacity", number(l["opacity"], 1.0))
        put("shapes", buildJsonArray { l["shapes"]?.jsonArray?.forEach { add(shape(it.jsonObject)) } })
    }

    private fun shape(s: JsonObject): JsonObject {
        val path = s["p"]!!.jsonObject
        val style = s["y"]!!.jsonObject
        val start = path["s"]!!.jsonArray
        val kinds = ArrayList<Int>()
        val coords = ArrayList<Double>()
        for (g in path["g"]?.jsonArray ?: JsonArray(emptyList())) {
            val seg = g.jsonObject
            val p = seg["p"]!!.jsonArray.map { it.jsonPrimitive.double }
            kinds.add(
                when (val k = seg["k"]!!.jsonPrimitive.content) {
                    "L" -> 0
                    "C" -> 1
                    "Q" -> 2
                    else -> fail("unknown segment kind $k")
                }
            )
            coords.addAll(p)
        }
        return buildJsonObject {
            put("startX", start[0].jsonPrimitive.double)
            put("startY", start[1].jsonPrimitive.double)
            put("kinds", buildJsonArray { kinds.forEach { add(JsonPrimitive(it)) } })
            put("coords", buildJsonArray { coords.forEach { add(JsonPrimitive(it)) } })
            put("closed", path["c"]?.jsonPrimitive?.booleanOrNull ?: false)
            put("id", path["i"]?.jsonPrimitive?.contentOrNull ?: "")
            path["w"]?.let { w -> put("widths", w) }
            put("stroke", colour(style["stroke"], 0xFF000000.toInt()))
            put("strokeWidth", number(style["strokeWidth"], 1.5))
            put("fill", colour(style["fill"], null))
            put("fillRule", style["fillRule"]?.jsonPrimitive?.contentOrNull ?: "EVENODD")
            put("cap", style["cap"]?.jsonPrimitive?.contentOrNull ?: "ROUND")
            put("join", style["join"]?.jsonPrimitive?.contentOrNull ?: "ROUND")
            put("miterLimit", number(style["miterLimit"], 4.0))
            put("opacity", number(style["opacity"], 1.0))
        }
    }

    private fun number(e: JsonElement?, fallback: Double): Double =
        (e as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() } ?: fallback

    private fun colour(e: JsonElement?, fallback: Int?): Int? {
        if (e is JsonNull) return null
        val v = (e as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() } ?: return fallback
        return v.toLong().toInt()
    }

    private fun params(fixture: JsonObject): TraceParams {
        val style = Styles.byId(fixture["style"]!!.jsonPrimitive.content)
            ?: fail("unknown style ${fixture["style"]}")
        val styled = fixture["subject"]?.jsonPrimitive?.contentOrNull
            ?.let { (Subjects.byId(it) ?: fail("unknown subject $it")).adjust(style.params) }
            ?: style.params
        val base = json.encodeToJsonElement(TraceParams.serializer(), styled).jsonObject
        return json.decodeFromJsonElement(TraceParams.serializer(), merge(base, fixture["overrides"]!!.jsonObject))
    }

    private fun merge(base: JsonObject, over: JsonObject): JsonObject {
        val out = LinkedHashMap<String, JsonElement>(base)
        for ((k, v) in over) {
            val current = out[k]
            out[k] = if (current is JsonObject && v is JsonObject) merge(current, v) else v
        }
        return JsonObject(out)
    }

    private fun decodeInput(file: File): RgbaImage {
        val raw = InflaterInputStream(file.inputStream()).use { it.readBytes() }
        assertEquals("TRC1", String(raw, 0, 4, Charsets.ISO_8859_1), "${file.name} is not a conformance image")
        val width = le32(raw, 4)
        val height = le32(raw, 8)
        val pixels = IntArray(width * height) {
            val o = 12 + 4 * it
            ((raw[o + 3].toInt() and 255) shl 24) or ((raw[o].toInt() and 255) shl 16) or
                ((raw[o + 1].toInt() and 255) shl 8) or (raw[o + 2].toInt() and 255)
        }
        return RgbaImage(width, height, pixels)
    }

    private fun le32(b: ByteArray, at: Int): Int =
        (b[at].toInt() and 255) or ((b[at + 1].toInt() and 255) shl 8) or
            ((b[at + 2].toInt() and 255) shl 16) or ((b[at + 3].toInt() and 255) shl 24)

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun conformanceDir(): File {
        var here: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        var levels = 0
        while (here != null && levels <= 6) {
            val candidate = File(here, "trace-engine/conformance")
            if (File(candidate, EXPORTS_FILE).isFile) return candidate
            here = here.parentFile
            levels++
        }
        fail("trace-engine/conformance/$EXPORTS_FILE was not found above ${System.getProperty("user.dir")}")
    }

    private companion object {
        const val EXPORTS_FILE = "exports.json"
        const val FIXTURES_FILE = "fixtures.json"
        val FORMATS = listOf(ExportFormat.SVG, ExportFormat.DXF, ExportFormat.PDF, ExportFormat.EPS)
        val INVALID_SCALES = listOf(0.0, -0.25, Double.NaN, Double.POSITIVE_INFINITY)
    }
}
