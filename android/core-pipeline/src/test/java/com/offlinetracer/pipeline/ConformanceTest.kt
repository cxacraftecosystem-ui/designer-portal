package com.offlinetracer.pipeline

import com.offlinetracer.imaging.Classify
import com.offlinetracer.imaging.GrayF
import com.offlinetracer.imaging.Mask
import com.offlinetracer.imaging.RgbaImage
import com.offlinetracer.vector.VecDocument
import com.offlinetracer.vector.VecPath
import com.offlinetracer.vector.VecSeg
import com.offlinetracer.vector.StrokeStyle
import com.offlinetracer.vector.VecShape
import java.io.File
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.InflaterInputStream
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

class ConformanceTest {

    private val KINK_COS = 0.9993908270190958

    private val INSET_REACH = 4

    private val INSET_BAND = 3.0

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val root: File = conformanceDir()
    private val fixtures: List<JsonObject> =
        json.parseToJsonElement(File(root, FIXTURES_FILE).readText()).jsonObject["fixtures"]!!.jsonArray.map { it.jsonObject }
    private val tolerances: JsonObject = json.parseToJsonElement(File(root, TOLERANCES_FILE).readText()).jsonObject
    private val exact: Set<String> = tolerances["exact"]!!.jsonArray.map { it.jsonPrimitive.content }.toSet()
    private val numeric: JsonObject = tolerances["numeric"]!!.jsonObject
    private val minIoU: Double = tolerances["raster"]!!.jsonObject["minIoU"]!!.jsonPrimitive.double
    private val expectedDir: File = System.getenv("TRACE_CONFORMANCE_EXPECTED")?.takeIf { it.isNotBlank() }
        ?.let { File(it).absoluteFile } ?: File(root, "expected")

    @Test
    fun everyFixtureHasAnExpectationForThisEnginesStages() {
        assertTrue(fixtures.isNotEmpty(), "fixtures.json lists no fixtures")
        for (fixture in fixtures) {
            val id = fixture["id"]!!.jsonPrimitive.content
            val file = File(expectedDir, "$id.json")
            assertTrue(file.isFile, "${file.path} is missing")
            val expected = json.parseToJsonElement(file.readText()).jsonObject
            assertEquals(Pipeline.stageIds(), expected["stageIds"]!!.jsonArray.map { it.jsonPrimitive.content }, id)
        }
    }

    @Test
    fun everyFixtureTracesWithinTheToleranceContract() {
        val problems = ArrayList<String>()
        val drift = LinkedHashMap<String, Pair<Double, String>>()
        val knownDrift = tolerances["knownDrift"]?.jsonArray?.associate {
            it.jsonObject["fixture"]!!.jsonPrimitive.content to it.jsonObject["from"]!!.jsonPrimitive.content
        } ?: emptyMap()
        for (fixture in fixtures) {
            val id = fixture["id"]!!.jsonPrimitive.content
            val expected = json.parseToJsonElement(File(expectedDir, "$id.json").readText()).jsonObject
            val stages = ArrayList<Pair<String, JsonObject>>()
            val result = Pipeline.run(
                decodeInput(File(root, fixture["input"]!!.jsonPrimitive.content)),
                params(fixture),
                observer = StageObserver { stageId, output -> stages.add(stageId to summarise(output)) },
            )
            problems.addAll(fixtureChecks(fixture, result.document))
            val expectedStages = expected["stages"]!!.jsonArray.map { it.jsonObject }
            if (expectedStages.map { it["id"]!!.jsonPrimitive.content } != stages.map { it.first }) {
                problems.add("$id: stage ids ${stages.map { it.first }} differ from ${expectedStages.map { it["id"] }}")
                continue
            }
            val from = knownDrift[id]?.let { f -> expectedStages.indexOfFirst { it["id"]!!.jsonPrimitive.content == f } } ?: -1
            val drifted = ArrayList<String>()
            for ((index, stage) in expectedStages.withIndex()) {
                val where = "$id.${stage["id"]!!.jsonPrimitive.content}"
                val actual = buildJsonObject {
                    put("id", stages[index].first)
                    for ((k, v) in stages[index].second) put(k, v)
                    put("peakBytes", result.stages[index].peakBytes)
                }
                if (from in 0..index) {
                    compare(where, stage, actual, drifted, LinkedHashMap())
                } else {
                    compare(where, stage, actual, problems, drift)
                }
            }
            val expectedNotes = expected["notes"]?.jsonArray?.map { it.jsonPrimitive.content }
            val notes = result.notes
            if (from < 0 && expectedNotes != notes) {
                problems.add("$id.notes: $notes differ from $expectedNotes")
            }
            if (from < 0) {
                val classifier = classifierRecord(result.profile)
                val wanted = expected["classifier"] ?: JsonNull
                if (wanted is JsonObject && classifier is JsonObject) {
                    compare("$id.classifier", wanted, classifier, problems, LinkedHashMap())
                } else if (wanted != classifier) {
                    problems.add("$id.classifier: $classifier differs from $wanted")
                }
                compare("$id.outline", expected["outline"]!!.jsonObject, outlineSummary(result.document), problems, drift)
            }
            val overlap = iou(expected["raster"]!!.jsonObject, result.document)
            if (from >= 0) {
                if (drifted.isEmpty() && overlap >= minIoU) {
                    problems.add("$id conforms now, so remove its knownDrift entry from TOLERANCES.json")
                } else {
                    println("Known drift in $id from ${knownDrift[id]}: ${drifted.size} fields, raster IoU $overlap")
                }
                continue
            }
            val key = "raster.iou"
            if (1.0 - overlap > (drift[key]?.first ?: -1.0)) drift[key] = (1.0 - overlap) to id
            if (overlap < minIoU) problems.add("$id.raster: IoU ${"%.4f".format(overlap)} is below $minIoU")
        }
        println("Conformance drift, largest deviation per field:")
        for ((key, value) in drift) println("  $key ${value.first} at ${value.second}")
        if (problems.isNotEmpty()) fail("${problems.size} conformance problems:\n" + problems.joinToString("\n"))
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

    private fun compare(
        where: String,
        expected: JsonObject,
        actual: JsonObject,
        problems: MutableList<String>,
        drift: MutableMap<String, Pair<Double, String>>,
    ) {
        for (key in expected.keys + actual.keys) {
            val e = expected[key] ?: JsonNull
            val a = actual[key] ?: JsonNull
            val tolerance = numeric[key]?.jsonObject
            if (tolerance != null && key !in exact) {
                val es = values(e)
                val av = values(a)
                if (es == null || av == null || es.size != av.size) {
                    problems.add("$where.$key: expected $e, got $a")
                    continue
                }
                val absTol = tolerance["abs"]?.jsonPrimitive?.double ?: 0.0
                val relTol = tolerance["rel"]?.jsonPrimitive?.double ?: 0.0
                var worst = 0.0
                for (i in es.indices) {
                    val d = abs(av[i] - es[i])
                    worst = max(worst, d)
                    if (d > absTol + relTol * abs(es[i])) {
                        problems.add("$where.$key: expected $e, got $a")
                        break
                    }
                }
                if (worst > (drift[key]?.first ?: -1.0)) drift[key] = worst to where
            } else if (!sameValue(e, a)) {
                problems.add("$where.$key: expected $e, got $a")
            }
        }
    }

    private fun values(e: JsonElement): DoubleArray? = when (e) {
        is JsonArray -> DoubleArray(e.size) { e[it].jsonPrimitive.doubleOrNull ?: return null }
        is JsonPrimitive -> e.doubleOrNull?.let { doubleArrayOf(it) }
        else -> null
    }

    private fun sameValue(e: JsonElement, a: JsonElement): Boolean {
        if (e is JsonPrimitive && a is JsonPrimitive && !e.isString && !a.isString) {
            val x = e.doubleOrNull
            val y = a.doubleOrNull
            if (x != null && y != null) return x == y
        }
        if (e is JsonArray && a is JsonArray) {
            return e.size == a.size && e.indices.all { sameValue(e[it], a[it]) }
        }
        return e == a
    }

    private fun summarise(output: Any?): JsonObject = when (output) {
        null -> buildJsonObject { put("kind", "none") }
        is RgbaImage -> {
            val luma = DoubleArray(output.pixels.size) {
                val px = output.pixels[it]
                (((px ushr 16) and 255) + ((px ushr 8) and 255) + (px and 255)) / 765.0
            }
            moments("rgba", output.width, output.height, luma)
        }
        is GrayF -> moments("gray", output.width, output.height, DoubleArray(output.data.size) { output.data[it].toDouble() })
        is Mask -> {
            val bytes = ByteArray(output.data.size) { if (output.data[it]) 1 else 0 }
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            buildJsonObject {
                put("kind", "mask")
                put("width", output.width)
                put("height", output.height)
                put("count", bytes.count { it.toInt() != 0 })
                put("components", components(bytes, output.width, output.height))
                put("hash", digest.joinToString("") { "%02x".format(it) }.substring(0, 16))
            }
        }
        is VecDocument -> {
            val g = geometry(output.layers.flatMap { it.shapes }.map { it.path })
            buildJsonObject {
                put("kind", "document")
                put("width", output.width.toDouble())
                put("height", output.height.toDouble())
                for ((k, v) in g) put(k, v)
            }
        }
        is List<*> -> {
            val g = geometry(output.filterIsInstance<VecShape>().map { it.path })
            buildJsonObject {
                put("kind", "shapes")
                for ((k, v) in g) put(k, v)
            }
        }
        else -> fail("a stage produced ${output::class.simpleName}, which the conformance summary does not know")
    }

    private fun moments(kind: String, width: Int, height: Int, values: DoubleArray): JsonObject {
        val n = values.size
        var sum = 0.0
        for (v in values) sum += v
        val mean = sum / n
        var sq = 0.0
        for (v in values) sq += (v - mean) * (v - mean)
        val sorted = values.copyOf()
        sorted.sort()
        return buildJsonObject {
            put("kind", kind)
            put("width", width)
            put("height", height)
            put("mean", mean)
            put("std", sqrt(sq / n))
            put("q", JsonArray(QUANTILES.map { JsonPrimitive(sorted[floor(it * (n - 1)).toInt()]) }))
        }
    }

    private fun components(data: ByteArray, width: Int, height: Int): Int {
        val seen = BooleanArray(data.size)
        val stack = IntArray(data.size)
        var count = 0
        for (start in data.indices) {
            if (data[start].toInt() == 0 || seen[start]) continue
            count++
            var top = 0
            stack[top++] = start
            seen[start] = true
            while (top > 0) {
                val i = stack[--top]
                val x = i % width
                val y = i / width
                for (dy in -1..1) {
                    val ny = y + dy
                    if (ny < 0 || ny >= height) continue
                    for (dx in -1..1) {
                        val nx = x + dx
                        if (nx < 0 || nx >= width) continue
                        val j = ny * width + nx
                        if (data[j].toInt() != 0 && !seen[j]) {
                            seen[j] = true
                            stack[top++] = j
                        }
                    }
                }
            }
        }
        return count
    }

    private fun samples(p: VecPath): DoubleArray {
        val out = ArrayList<Double>()
        out.add(p.start.x.toDouble())
        out.add(p.start.y.toDouble())
        var cx = p.start.x.toDouble()
        var cy = p.start.y.toDouble()
        for (s in p.segments) {
            when (s) {
                is VecSeg.Line -> {
                    out.add(s.to.x.toDouble())
                    out.add(s.to.y.toDouble())
                }
                is VecSeg.Cubic -> for (k in 1..CURVE_STEPS) {
                    val t = k.toDouble() / CURVE_STEPS
                    val u = 1 - t
                    out.add(u * u * u * cx + 3 * u * u * t * s.c1.x + 3 * u * t * t * s.c2.x + t * t * t * s.to.x)
                    out.add(u * u * u * cy + 3 * u * u * t * s.c1.y + 3 * u * t * t * s.c2.y + t * t * t * s.to.y)
                }
                is VecSeg.Quad -> for (k in 1..CURVE_STEPS) {
                    val t = k.toDouble() / CURVE_STEPS
                    val u = 1 - t
                    out.add(u * u * cx + 2 * u * t * s.c.x + t * t * s.to.x)
                    out.add(u * u * cy + 2 * u * t * s.c.y + t * t * s.to.y)
                }
            }
            cx = s.to.x.toDouble()
            cy = s.to.y.toDouble()
        }
        if (p.closed && p.segments.isNotEmpty()) {
            out.add(p.start.x.toDouble())
            out.add(p.start.y.toDouble())
        }
        return out.toDoubleArray()
    }

    private fun geometry(paths: List<VecPath>): Map<String, JsonElement> {
        var nodes = 0
        var length = 0.0
        var minX = Double.POSITIVE_INFINITY
        var minY = Double.POSITIVE_INFINITY
        var maxX = Double.NEGATIVE_INFINITY
        var maxY = Double.NEGATIVE_INFINITY
        for (path in paths) {
            nodes += 1 + path.segments.size
            val pts = samples(path)
            var i = 0
            while (i < pts.size) {
                minX = min(minX, pts[i])
                minY = min(minY, pts[i + 1])
                maxX = max(maxX, pts[i])
                maxY = max(maxY, pts[i + 1])
                if (i >= 2) length += hypot(pts[i] - pts[i - 2], pts[i + 1] - pts[i - 1])
                i += 2
            }
        }
        val bbox = if (paths.isEmpty()) listOf(0.0, 0.0, 0.0, 0.0) else listOf(minX, minY, maxX, maxY)
        return linkedMapOf(
            "paths" to JsonPrimitive(paths.size),
            "nodes" to JsonPrimitive(nodes),
            "length" to JsonPrimitive(length),
            "bbox" to JsonArray(bbox.map { JsonPrimitive(it) }),
        )
    }

    private fun outlineSummary(doc: VecDocument): JsonObject {
        val outlines = ArrayList<VecPath>()
        for (shape in doc.layers.flatMap { it.shapes }) {
            val style = shape.style
            if (style.stroke == null || !(style.strokeWidth > 0f)) continue
            val outline = StrokeStyle.outlineStroke(shape.path, style.strokeWidth, style.cap, style.join, style.miterLimit)
            if (outline.segments.isNotEmpty()) outlines.add(outline)
        }
        return buildJsonObject {
            put("kind", "outline")
            for ((k, v) in geometry(outlines)) put(k, v)
        }
    }

    private fun classifierRecord(profile: Classify.SourceProfile?): JsonElement {
        if (profile == null) return JsonNull
        return buildJsonObject {
            put("kind", profile.kind.name)
            put("confidence", Math.round(profile.confidence.toDouble() * 1000.0) / 1000.0)
            put("subject", Subjects.suggestFor(profile).id)
        }
    }

    private fun rasterise(doc: VecDocument, width: Int, height: Int): ByteArray {
        val bits = ByteArray(width * height)
        fun mark(x: Double, y: Double) {
            val px = floor(x).toInt()
            val py = floor(y).toInt()
            if (px in 0 until width && py in 0 until height) bits[py * width + px] = 1
        }
        for (shape in doc.layers.flatMap { it.shapes }) {
            val pts = samples(shape.path)
            mark(pts[0], pts[1])
            var i = 2
            while (i < pts.size) {
                val x0 = pts[i - 2]
                val y0 = pts[i - 1]
                val steps = max(1, ceil(hypot(pts[i] - x0, pts[i + 1] - y0) / RASTER_STEP).toInt())
                for (k in 1..steps) mark(x0 + (pts[i] - x0) * k / steps, y0 + (pts[i + 1] - y0) * k / steps)
                i += 2
            }
        }
        return bits
    }

    private fun dilate(bits: ByteArray, width: Int, height: Int): BooleanArray {
        val out = BooleanArray(bits.size)
        for (y in 0 until height) for (x in 0 until width) {
            if (bits[y * width + x].toInt() == 0) continue
            for (dy in -1..1) for (dx in -1..1) {
                val nx = x + dx
                val ny = y + dy
                if (nx in 0 until width && ny in 0 until height) out[ny * width + nx] = true
            }
        }
        return out
    }

    private fun iou(expected: JsonObject, doc: VecDocument): Double {
        val width = expected["width"]!!.jsonPrimitive.int
        val height = expected["height"]!!.jsonPrimitive.int
        if (width != ceil(doc.width.toDouble()).toInt() || height != ceil(doc.height.toDouble()).toInt()) return 0.0
        val packed = InflaterInputStream(Base64.getDecoder().decode(expected["bits"]!!.jsonPrimitive.content).inputStream()).readBytes()
        val want = ByteArray(width * height) { ((packed[it shr 3].toInt() shr (7 - (it and 7))) and 1).toByte() }
        val a = dilate(want, width, height)
        val b = dilate(rasterise(doc, width, height), width, height)
        var inter = 0
        var union = 0
        for (i in a.indices) {
            if (a[i] && b[i]) inter++
            if (a[i] || b[i]) union++
        }
        return if (union == 0) 1.0 else inter.toDouble() / union
    }

    private fun kinks(p: VecPath): Int {
        val segs = p.segments
        val n = segs.size
        if (n == 0) return 0
        val ins = DoubleArray(2 * n)
        val outs = DoubleArray(2 * n)
        var px = p.start.x.toDouble()
        var py = p.start.y.toDouble()
        for ((k, s) in segs.withIndex()) {
            when (s) {
                is VecSeg.Cubic -> {
                    ins[2 * k] = s.c1.x - px
                    ins[2 * k + 1] = s.c1.y - py
                    outs[2 * k] = s.to.x.toDouble() - s.c2.x
                    outs[2 * k + 1] = s.to.y.toDouble() - s.c2.y
                }
                is VecSeg.Quad -> {
                    ins[2 * k] = s.c.x - px
                    ins[2 * k + 1] = s.c.y - py
                    outs[2 * k] = s.to.x.toDouble() - s.c.x
                    outs[2 * k + 1] = s.to.y.toDouble() - s.c.y
                }
                is VecSeg.Line -> {
                    ins[2 * k] = s.to.x - px
                    ins[2 * k + 1] = s.to.y - py
                    outs[2 * k] = s.to.x - px
                    outs[2 * k + 1] = s.to.y - py
                }
            }
            px = s.to.x.toDouble()
            py = s.to.y.toDouble()
        }
        var count = 0
        val joins = if (p.closed) n else n - 1
        for (k in 0 until joins) {
            val m = (k + 1) % n
            val ax = outs[2 * k]
            val ay = outs[2 * k + 1]
            val bx = ins[2 * m]
            val by = ins[2 * m + 1]
            val la = sqrt(ax * ax + ay * ay)
            val lb = sqrt(bx * bx + by * by)
            if (la < 1e-9 || lb < 1e-9) continue
            if ((ax * bx + ay * by) / (la * lb) < KINK_COS) count++
        }
        return count
    }

    private fun insetPx(doc: VecDocument, truth: ByteArray, w: Int, h: Int): Double {
        fun at(x: Int, y: Int): Int = if (x < 0 || y < 0 || x >= w || y >= h) 0 else truth[y * w + x].toInt()
        var sum = 0.0
        var count = 0
        for (layer in doc.layers) {
            for (shape in layer.shapes) {
                for (q in StrokeStyle.flattenRing(shape.path)) {
                    val qx = q.x.toDouble()
                    val qy = q.y.toDouble()
                    val cx = floor(qx).toInt()
                    val cy = floor(qy).toInt()
                    val inside = at(cx, cy)
                    var best = Double.POSITIVE_INFINITY
                    for (y in cy - INSET_REACH..cy + INSET_REACH) {
                        for (x in cx - INSET_REACH..cx + INSET_REACH) {
                            if (at(x, y) == inside) continue
                            val dx = max(max(x - qx, 0.0), qx - (x + 1))
                            val dy = max(max(y - qy, 0.0), qy - (y + 1))
                            val d = sqrt(dx * dx + dy * dy)
                            if (d < best) best = d
                        }
                    }
                    if (best > INSET_BAND) continue
                    sum += if (inside != 0) -best else best
                    count++
                }
            }
        }
        return if (count == 0) Double.NaN else sum / count
    }

    private fun fixtureChecks(fixture: JsonObject, doc: VecDocument): List<String> {
        val want = fixture["expect"]?.jsonObject ?: return emptyList()
        val id = fixture["id"]!!.jsonPrimitive.content
        val problems = ArrayList<String>()
        var k = 0
        var crossing = 0
        for (layer in doc.layers) {
            for (shape in layer.shapes) {
                k += kinks(shape.path)
                if (shape.style.fill != null && shape.path.closed && StrokeStyle.firstCrossing(StrokeStyle.flattenRing(shape.path), 0) != null) crossing++
            }
        }
        want["maxKinks"]?.jsonPrimitive?.int?.let { if (k > it) problems.add("$id: $k corners, expected at most $it") }
        want["minKinks"]?.jsonPrimitive?.int?.let { if (k < it) problems.add("$id: $k corners, expected at least $it") }
        want["selfCrossings"]?.jsonPrimitive?.int?.let { if (crossing != it) problems.add("$id: $crossing self-crossing outlines, expected $it") }
        want["insetPx"]?.jsonPrimitive?.double?.let { limit ->
            val raw = InflaterInputStream(File(root, fixture["truth"]!!.jsonPrimitive.content).inputStream()).use { it.readBytes() }
            assertEquals("TRM1", String(raw, 0, 4, Charsets.ISO_8859_1), "$id truth is not a conformance mask")
            val w = le32(raw, 4)
            val h = le32(raw, 8)
            val inset = insetPx(doc, raw.copyOfRange(12, 12 + w * h), w, h)
            if (!(abs(inset) <= limit)) problems.add("$id: traced edges sit $inset px from the true edge, expected within $limit")
        }
        return problems
    }

    @Test
    fun cleanPhotoEvensOutTheLightingAndKeepsTheColours() {
        val cases = json.parseToJsonElement(File(root, FIXTURES_FILE).readText()).jsonObject["cleanPhoto"]!!.jsonArray
            .map { it.jsonObject }
        assertTrue(cases.isNotEmpty(), "fixtures.json lists no clean photo cases")
        val expected = json.parseToJsonElement(File(expectedDir, "clean-photo.json").readText()).jsonObject["cases"]!!.jsonObject
        assertEquals(cases.map { it["id"]!!.jsonPrimitive.content }, expected.keys.toList())
        val problems = ArrayList<String>()
        for (c in cases) {
            val id = c["id"]!!.jsonPrimitive.content
            val limits = c["limits"]!!.jsonObject
            val input = decodeInput(File(root, c["input"]!!.jsonPrimitive.content))
            val even = decodeInput(File(root, c["evenlyLit"]!!.jsonPrimitive.content))
            val evenLighting = c["options"]!!.jsonObject["evenLighting"]?.jsonPrimitive?.content == "true"
            val result = CleanPhoto.run(input, CleanPhotoOptions(evenLighting = evenLighting))
            val out = result.image
            var lumaIn = 0.0
            var lumaOut = 0.0
            var hue = 0.0
            var hued = 0
            var saturation = 0.0
            var lit = 0
            for (i in input.pixels.indices) {
                lumaIn += lumaOf(input.pixels[i])
                lumaOut += lumaOf(out.pixels[i])
                val a = hsvOf(input.pixels[i])
                val b = hsvOf(out.pixels[i])
                if (a[2] < 0.08) continue
                saturation += abs(b[1] - a[1])
                lit++
                if (a[1] < 0.2) continue
                val turn = abs(b[0] - a[0])
                hue += if (turn > 180) 360 - turn else turn
                hued++
            }
            val actual = mapOf(
                "luminanceChange" to (lumaOut - lumaIn) / lumaIn,
                "hueDegrees" to if (hued == 0) 0.0 else hue / hued,
                "saturation" to if (lit == 0) 0.0 else saturation / lit,
                "inputGradient" to lightingGradient(input, even),
                "residualGradient" to lightingGradient(out, even),
            )
            if (!result.report.flattened) problems.add("$id: even lighting did not run")
            if (abs(actual.getValue("luminanceChange")) > limits["luminance"]!!.jsonPrimitive.double) problems.add("$id: mean luminance moved")
            if (actual.getValue("hueDegrees") > limits["hueDegrees"]!!.jsonPrimitive.double) problems.add("$id: hue moved")
            if (actual.getValue("saturation") > limits["saturation"]!!.jsonPrimitive.double) problems.add("$id: saturation moved")
            if (actual.getValue("residualGradient") > limits["residualGradient"]!!.jsonPrimitive.double) problems.add("$id: the gradient stayed")
            val want = expected[id]!!.jsonObject
            if (rgbaSha(out) != want["sha256"]!!.jsonPrimitive.content) problems.add("$id: the cleaned pixels differ from the web engine's")
            for ((key, value) in actual) {
                val other = want[key]!!.jsonPrimitive.double
                if (abs(value - other) > 1e-9) problems.add("$id.$key: $value against the web engine's $other")
            }
        }
        assertTrue(problems.isEmpty(), problems.joinToString("\n"))
    }

    private fun lumaOf(p: Int): Double =
        0.299 * ((p ushr 16) and 0xFF) + 0.587 * ((p ushr 8) and 0xFF) + 0.114 * (p and 0xFF)

    private fun hsvOf(p: Int): DoubleArray {
        val r = (p ushr 16) and 0xFF
        val g = (p ushr 8) and 0xFF
        val b = p and 0xFF
        val max = if (r > g) (if (r > b) r else b) else if (g > b) g else b
        val min = if (r < g) (if (r < b) r else b) else if (g < b) g else b
        val d = (max - min).toDouble()
        var h = 0.0
        if (d > 0) {
            h = if (max == r) ((g - b) / d) % 6 else if (max == g) (b - r) / d + 2 else (r - g) / d + 4
            h *= 60
            if (h < 0) h += 360
        }
        return doubleArrayOf(h, if (max == 0) 0.0 else d / max, max / 255.0)
    }

    private fun lightingGradient(image: RgbaImage, even: RgbaImage): Double {
        val w = image.width
        val h = image.height
        val ratios = ArrayList<Double>()
        for (by in 0 until 4) {
            for (bx in 0 until 4) {
                var lit = 0.0
                var flat = 0.0
                for (y in (by * h) / 4 until ((by + 1) * h) / 4) {
                    for (x in (bx * w) / 4 until ((bx + 1) * w) / 4) {
                        lit += lumaOf(image.pixels[y * w + x])
                        flat += lumaOf(even.pixels[y * w + x])
                    }
                }
                ratios.add(lit / flat)
            }
        }
        var sum = 0.0
        var low = ratios[0]
        var high = ratios[0]
        for (q in ratios) {
            sum += q
            if (q < low) low = q
            if (q > high) high = q
        }
        return (high - low) / (sum / ratios.size)
    }

    private fun rgbaSha(image: RgbaImage): String {
        val bytes = ByteArray(image.pixels.size * 4)
        for (i in image.pixels.indices) {
            val p = image.pixels[i]
            bytes[4 * i] = (p ushr 16).toByte()
            bytes[4 * i + 1] = (p ushr 8).toByte()
            bytes[4 * i + 2] = p.toByte()
            bytes[4 * i + 3] = (p ushr 24).toByte()
        }
        return MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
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

    private fun conformanceDir(): File {
        var here: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        var levels = 0
        while (here != null && levels <= 6) {
            val candidate = File(here, "trace-engine/conformance")
            if (File(candidate, FIXTURES_FILE).isFile) return candidate
            here = here.parentFile
            levels++
        }
        fail("trace-engine/conformance/$FIXTURES_FILE was not found above ${System.getProperty("user.dir")}")
    }

    private companion object {
        const val FIXTURES_FILE = "fixtures.json"
        const val TOLERANCES_FILE = "TOLERANCES.json"
        const val CURVE_STEPS = 16
        const val RASTER_STEP = 0.25
        val QUANTILES = listOf(0.01, 0.05, 0.25, 0.5, 0.75, 0.95, 0.99)
    }
}
