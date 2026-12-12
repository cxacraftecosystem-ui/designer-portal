package com.offlinetracer.pipeline

import com.offlinetracer.imaging.RgbaImage
import com.offlinetracer.imaging.Xorshift32
import com.offlinetracer.vector.ColourRegions
import com.offlinetracer.vector.SvgWriter
import java.io.File
import java.util.zip.InflaterInputStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class ColourRegionsTest {

    private val json = Json { ignoreUnknownKeys = true }
    private val root: File = conformanceDir()
    private val fixtures: List<JsonObject> =
        json.parseToJsonElement(File(root, "fixtures.json").readText()).jsonObject["fixtures"]!!.jsonArray.map { it.jsonObject }
            .filter { it["overrides"]!!.jsonObject["output"]?.jsonObject?.get("vectorMode")?.jsonPrimitive?.contentOrNull == "COLOUR_REGIONS" }

    @Test
    fun theConformanceListHoldsTheThreeColourFixtures() {
        assertEquals(listOf("colour-hole", "colour-junction", "colour-photo"), fixtures.map { it["id"]!!.jsonPrimitive.content })
    }

    @Test
    fun everyInternalEdgeIsSharedTwiceWithOppositeOrientationAndTheRegionsTileTheImage() {
        for (fixture in fixtures) {
            val id = fixture["id"]!!.jsonPrimitive.content
            val result = traceFixture(fixture)
            val problems = invariantProblems(result)
            assertTrue(problems.isEmpty(), "$id: ${problems.joinToString("; ")}")
            assertTrue(result.regions.size > 1, "$id has one region")
            assertTrue(result.edges.any { it.left >= 0 && it.right >= 0 }, "$id has no internal edge")
        }
    }

    @Test
    fun theHoleFixtureGivesTheRingAHoleAndTheJunctionFixtureAThreeRegionVertex() {
        val holed = traceFixture(fixtures.first { it["id"]!!.jsonPrimitive.content == "colour-hole" })
        assertTrue(holed.regions.any { it.rings.size > 1 })
        val met = traceFixture(fixtures.first { it["id"]!!.jsonPrimitive.content == "colour-junction" })
        var interior = 0
        var v = 0
        while (v < met.vertices.size) {
            val x = met.vertices[v]
            val y = met.vertices[v + 1]
            if (x > 0 && y > 0 && x < met.width && y < met.height) interior++
            v += 2
        }
        assertTrue(interior > 0)
    }

    @Test
    fun theSvgHoldsOneEvenOddPathPerRegion() {
        val fixture = fixtures.first { it["id"]!!.jsonPrimitive.content == "colour-hole" }
        val image = decodeInput(File(root, fixture["input"]!!.jsonPrimitive.content))
        val result = Pipeline.run(image, params(fixture), classify = false)
        val shapes = result.document.layers[0].shapes
        val svg = SvgWriter.write(result.document)
        val paths = Regex("<path [^>]*>").findAll(svg).map { it.value }.toList()
        assertEquals(shapes.map { it.path.id }.toSet().size, paths.size)
        for (p in paths) assertTrue(p.contains("fill-rule=\"evenodd\""), p)
        assertTrue(result.notes.any { it.startsWith("Colour regions: ") })
    }

    @Test
    fun aManualColourCountCapsThePaletteAndCiede2000MatchesThePublishedPairs() {
        val fixture = fixtures.first { it["id"]!!.jsonPrimitive.content == "colour-photo" }
        val image = decodeInput(File(root, fixture["input"]!!.jsonPrimitive.content))
        val two = ColourRegions.trace(image, ColourRegions.FitParams(2, 1f, 1.6f, 100f, 1), max(image.width, image.height))
        assertEquals(2, two.palette.size)
        assertTrue(abs(ColourRegions.deltaE00(50.0, 2.6772, -79.7751, 50.0, 0.0, -82.7485) - 2.0425) < 1e-4)
        assertTrue(abs(ColourRegions.deltaE00(50.0, 2.5, 0.0, 73.0, 25.0, -18.0) - 27.1492) < 1e-4)
        assertTrue(abs(ColourRegions.deltaE00(2.0776, 0.0795, -1.135, 0.9033, -0.0636, -0.5514) - 0.9082) < 1e-4)
    }

    @Test
    fun theSharedGeneratorIsXorshift32FromTheSpecSeed() {
        val rng = Xorshift32(0x9E3779B9.toInt())
        assertEquals(listOf(1359758873L, 3761132862L, 2075758394L), List(3) { rng.nextUInt() })
    }

    private fun traceFixture(fixture: JsonObject): ColourRegions.Result {
        val image = decodeInput(File(root, fixture["input"]!!.jsonPrimitive.content))
        val o = params(fixture).output
        val colours = if (o.colourCount == ColourCount.AUTO) 0 else o.colourCount.name.substring(1).toInt()
        return ColourRegions.trace(
            image,
            ColourRegions.FitParams(colours, o.simplify, o.fitError, o.corner, o.smoothIterations),
            max(image.width, image.height),
        )
    }

    private fun invariantProblems(result: ColourRegions.Result): List<String> {
        val problems = ArrayList<String>()
        val w = result.width
        val h = result.height
        val edges = result.edges
        val forward = IntArray(edges.size)
        val backward = IntArray(edges.size)
        for (region in result.regions) {
            for (ring in region.rings) {
                for (ref in ring) {
                    val e = edges[ref.edge]
                    val side = if (ref.reversed) e.right else e.left
                    if (side != region.id) problems.add("region ${region.id} references edge ${ref.edge} from the wrong side")
                    if (ref.reversed) backward[ref.edge]++ else forward[ref.edge]++
                }
                val path = ColourRegions.ringPathOf(ring, edges)
                val last = path.segments.last().to
                if (last.x != path.start.x || last.y != path.start.y) problems.add("a ring of region ${region.id} does not close")
            }
        }
        for (e in edges.indices) {
            val internal = edges[e].left >= 0 && edges[e].right >= 0
            if (internal && (forward[e] != 1 || backward[e] != 1)) {
                problems.add("internal edge $e is referenced ${forward[e]} times forward and ${backward[e]} times reversed")
            }
            if (!internal && forward[e] + backward[e] != 1) problems.add("border edge $e is referenced ${forward[e] + backward[e]} times")
        }
        val cover = IntArray(w * h) { -1 }
        val hits = IntArray(w * h)
        for (region in result.regions) {
            val crossings = List(h) { ArrayList<Int>() }
            var area2 = 0L
            for (ring in region.rings) {
                for (ref in ring) {
                    val c = edges[ref.edge].corners
                    area2 += if (ref.reversed) -edges[ref.edge].area2 else edges[ref.edge].area2
                    var i = 0
                    while (i + 3 < c.size) {
                        if (c[i] == c[i + 2]) crossings[minOf(c[i + 1], c[i + 3])].add(c[i])
                        i += 2
                    }
                }
            }
            if (-area2 / 2 != region.area.toLong()) problems.add("region ${region.id} encloses ${-area2 / 2} px by its rings but holds ${region.area}")
            for (y in 0 until h) {
                val xs = crossings[y].sorted()
                var k = 0
                while (k + 1 < xs.size) {
                    for (x in xs[k] until xs[k + 1]) {
                        hits[y * w + x]++
                        cover[y * w + x] = region.id
                    }
                    k += 2
                }
            }
        }
        var wrong = 0
        for (p in 0 until w * h) if (hits[p] != 1 || cover[p] != result.regionOf[p]) wrong++
        if (wrong > 0) problems.add("$wrong pixels are not covered by exactly their own region")
        return problems
    }

    private fun params(fixture: JsonObject): TraceParams {
        val style = Styles.byId(fixture["style"]!!.jsonPrimitive.content) ?: fail("unknown style ${fixture["style"]}")
        val base = json.encodeToJsonElement(TraceParams.serializer(), style.params).jsonObject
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
        assertEquals("TRC1", String(raw, 0, 4, Charsets.ISO_8859_1))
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

    private fun conformanceDir(): File {
        var here: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        var levels = 0
        while (here != null && levels <= 6) {
            val candidate = File(here, "trace-engine/conformance")
            if (File(candidate, "fixtures.json").isFile) return candidate
            here = here.parentFile
            levels++
        }
        fail("trace-engine/conformance/fixtures.json was not found above ${System.getProperty("user.dir")}")
    }
}
