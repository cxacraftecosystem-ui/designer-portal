package com.offlinetracer.models

import com.offlinetracer.imaging.EdgeModel
import com.offlinetracer.imaging.EdgeModelRegistry
import com.offlinetracer.imaging.GrayF
import com.offlinetracer.imaging.LearnedSpec
import com.offlinetracer.imaging.RgbaImage
import com.offlinetracer.pipeline.EdgeEngine
import com.offlinetracer.pipeline.Pipeline
import com.offlinetracer.pipeline.StageObserver
import com.offlinetracer.pipeline.Styles
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.InflaterInputStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assumptions.assumeTrue

class ModelConformanceTest {

    private val json = Json { ignoreUnknownKeys = true }
    private val engineRoot = File(System.getenv("TRACE_ENGINE_ROOT") ?: fail("TRACE_ENGINE_ROOT is not set"))
    private val modelsDir = File(engineRoot, "conformance/models")
    private val reference: JsonObject = read(File(modelsDir, "reference.json"))
    private val tolerances: JsonObject = read(File(modelsDir, "tolerances.json"))
    private val required = System.getenv("TRACE_MODELS_REQUIRED") == "1"
    private val out: File? = System.getenv("TRACE_MODELS_OUT")?.takeIf { it.isNotBlank() }?.let { File(it).apply { mkdirs() } }

    private fun read(file: File): JsonObject = json.parseToJsonElement(file.readText()).jsonObject

    @AfterTest
    fun clearRegistry() = EdgeModelRegistry.clear()

    private fun model(modelId: String, fileName: String, bytes: Int, sha256: String): ByteArray? {
        val dir = System.getenv("TRACE_MODELS_DIR")?.takeIf { it.isNotBlank() }
        val file = dir?.let { File(File(it, modelId), fileName) }
        if (file == null || !file.isFile) {
            if (required) fail("TRACE_MODELS_REQUIRED=1 but $modelId/$fileName is not under TRACE_MODELS_DIR")
            assumeTrue(false, "TRACE_MODELS_DIR does not hold $modelId/$fileName")
            return null
        }
        val data = file.readBytes()
        assertEquals(bytes, data.size, "$modelId/$fileName size")
        assertEquals(sha256, sha256Hex(data), "$modelId/$fileName SHA-256")
        return data
    }

    private fun teedBytes() = model(LearnedSpec.EDGE_MODEL_ID, LearnedSpec.EDGE_FILE_NAME, LearnedSpec.EDGE_BYTES, LearnedSpec.EDGE_SHA256)!!

    private fun nafnetBytes() =
        model(LearnedSpec.DENOISE_MODEL_ID, LearnedSpec.DENOISE_FILE_NAME, LearnedSpec.DENOISE_BYTES, LearnedSpec.DENOISE_SHA256)!!

    private fun cases(role: String): List<JsonObject> =
        reference["cases"]!!.jsonArray.map { it.jsonObject }.filter { it["model"]!!.jsonPrimitive.content == role }

    @Test
    fun theInputsHashAsThePythonReference() {
        val all = reference["cases"]!!.jsonArray.map { it.jsonObject }
        assertEquals(4, all.size, "reference.json holds two sizes for each model")
        for (case in all) {
            val role = case["model"]!!.jsonPrimitive.content
            val h = case["height"]!!.jsonPrimitive.int
            val w = case["width"]!!.jsonPrimitive.int
            val input = if (role == "edge") teedInput(h, w) else nafnetInput(h, w)
            assertEquals(case["inputSha256"]!!.jsonPrimitive.content, sha256Hex(le(input)), "$role ${h}x$w input digest")
        }
    }

    @Test
    fun teedOnTheJvmMatchesPyTorch() {
        val bytes = teedBytes()
        val limit = tolerances["reference"]!!.jsonObject["edge"]!!.jsonObject
        OrtRunner.teed(bytes).use { runner ->
            for (case in cases("edge")) {
                val h = case["height"]!!.jsonPrimitive.int
                val w = case["width"]!!.jsonPrimitive.int
                val got = runner.run(teedInput(h, w), 3, h, w)
                val dev = deviation(floats(case["reference"]!!.jsonPrimitive.content), got)
                println("JVM vs PyTorch TEED ${h}x$w: max ${dev.first} mean ${dev.second}")
                writeOut("jvm-edge-${h}x$w.f32", le(got))
                assertTrue(dev.first <= limit["maxAbs"]!!.jsonPrimitive.double, "TEED ${h}x$w max abs ${dev.first}")
            }
        }
    }

    @Test
    fun nafnetOnTheJvmMatchesPyTorch() {
        val bytes = nafnetBytes()
        val limit = tolerances["reference"]!!.jsonObject["denoise"]!!.jsonObject
        OrtRunner.nafnet(bytes).use { runner ->
            for (case in cases("denoise")) {
                val h = case["height"]!!.jsonPrimitive.int
                val w = case["width"]!!.jsonPrimitive.int
                val got = runner.run(nafnetInput(h, w), 3, h, w)
                val dev = deviation(floats(case["reference"]!!.jsonPrimitive.content), got)
                println("JVM vs PyTorch NAFNet ${h}x$w: max ${dev.first} mean ${dev.second}")
                writeOut("jvm-denoise-${h}x$w.f32", le(got))
                assertTrue(dev.first <= limit["maxAbs"]!!.jsonPrimitive.double, "NAFNet ${h}x$w max abs ${dev.first}")
                assertTrue(dev.second <= limit["meanAbs"]!!.jsonPrimitive.double, "NAFNet ${h}x$w mean abs ${dev.second}")
            }
        }
    }

    @Test
    fun tilePlansMatchTheCommittedExpectation() {
        val expected = read(File(modelsDir, "tiles.json"))["plans"]!!.jsonArray.map { it.jsonObject }
        assertTrue(expected.isNotEmpty())
        for (want in expected) {
            val plan = Tiles.plan(
                want["width"]!!.jsonPrimitive.int,
                want["height"]!!.jsonPrimitive.int,
                want["tile"]!!.jsonPrimitive.int,
                want["overlap"]!!.jsonPrimitive.int,
                want["multiple"]!!.jsonPrimitive.int,
            )
            val got = planRecord(plan, want)
            assertEquals(want, got, "tile plan ${want["width"]}x${want["height"]} tile ${want["tile"]}")
        }
        println("Tile plans: ${expected.size} plans match tiles.json")
    }

    @Test
    fun aTiledRunAgreesWithOneTile() {
        val tiling = tolerances["tiling"]!!.jsonObject
        val w = tiling["width"]!!.jsonPrimitive.int
        val h = tiling["height"]!!.jsonPrimitive.int
        val tile = tiling["tile"]!!.jsonPrimitive.int
        val overlap = tiling["overlap"]!!.jsonPrimitive.int
        val single = tiling["single"]!!.jsonPrimitive.int
        val teed = teedBytes()
        val nafnet = nafnetBytes()
        val grey = patternGrey(h, w)
        OrtRunner.teed(teed).use { runner ->
            assertTrue(Tiles.plan(w, h, tile, overlap, LearnedSpec.EDGE_MULTIPLE).count > 1, "the tiled run must split the image")
            val whole = Teed.edges(grey, runner, tile = single, overlap = overlap)
            val tiled = Teed.edges(grey, runner, tile = tile, overlap = overlap)
            val dev = deviation(whole.data, tiled.data)
            println("TEED tiled ($tile/$overlap) vs one tile, ${h}x$w: max ${dev.first} mean ${dev.second}")
            writeOut("jvm-edge-tiled-${h}x$w.f32", le(tiled.data))
            val limit = tiling["edge"]!!.jsonObject
            assertTrue(dev.first <= limit["maxAbs"]!!.jsonPrimitive.double, "TEED tiled max ${dev.first}")
            assertTrue(dev.second <= limit["meanAbs"]!!.jsonPrimitive.double, "TEED tiled mean ${dev.second}")
        }
        val image = patternImage(h, w)
        OrtRunner.nafnet(nafnet).use { runner ->
            val whole = Nafnet.denoise(image, runner, tile = single, overlap = overlap).image
            val tiled = Nafnet.denoise(image, runner, tile = tile, overlap = overlap).image
            val dev = levels(whole, tiled)
            val blend = levels(blendedTiles(image, runner, tile, overlap), tiled)
            println("NAFNet tiled ($tile/$overlap) vs one tile, ${h}x$w: max ${dev.first} mean ${dev.second} levels")
            println("NAFNet tiled vs a double-precision blend of the same tiles: max ${blend.first} mean ${blend.second} levels")
            val blendLimit = tiling["denoiseBlendLevels"]!!.jsonObject
            assertTrue(blend.first <= blendLimit["maxAbs"]!!.jsonPrimitive.double, "NAFNet blend max ${blend.first}")
            assertTrue(blend.second <= blendLimit["meanAbs"]!!.jsonPrimitive.double, "NAFNet blend mean ${blend.second}")
            writeOut("jvm-denoise-tiled-${h}x$w.rgba", le(tiled.pixels))
            val limit = tiling["denoiseLevels"]!!.jsonObject
            assertTrue(dev.first <= limit["maxAbs"]!!.jsonPrimitive.double, "NAFNet tiled max ${dev.first}")
            assertTrue(dev.second <= limit["meanAbs"]!!.jsonPrimitive.double, "NAFNet tiled mean ${dev.second}")
        }
    }

    @Test
    fun thePipelineAfterLearnedEdgesIsRecordedForTheWeb() {
        val bytes = teedBytes()
        val ids = tolerances["postEdge"]!!.jsonObject["images"]!!.jsonArray.map { it.jsonPrimitive.content }
        val set = read(File(engineRoot, "bench/set.json"))["images"]!!.jsonArray.map { it.jsonObject }
        val base = Styles.default().params
        val params = base.copy(edge = base.edge.copy(engine = EdgeEngine.MODEL, modelId = LearnedSpec.EDGE_MODEL_ID))
        val records = ArrayList<JsonObject>()
        OrtRunner.teed(bytes).use { runner ->
            for (id in ids) {
                val entry = set.first { it["id"]!!.jsonPrimitive.content == id }
                val image = readImage(File(engineRoot, "bench/${entry["input"]!!.jsonPrimitive.content}"))
                var edgeInput: GrayF? = null
                var edgeMap: GrayF? = null
                val teed = TeedEdgeModel(runner)
                EdgeModelRegistry.register(object : EdgeModel {
                    override val id: String get() = teed.id
                    override val displayName: String get() = teed.displayName
                    override val isAvailable: Boolean get() = true
                    override fun infer(src: GrayF): GrayF {
                        edgeInput = src
                        return teed.infer(src).also { edgeMap = it }
                    }
                })
                val stages = ArrayList<JsonObject>()
                val result = Pipeline.run(image, params, observer = StageObserver { stageId, output ->
                    stages.add(buildJsonObject {
                        put("id", stageId)
                        for ((k, v) in StageSummary.of(output)) put(k, v)
                    })
                })
                val map = edgeMap ?: fail("$id: the pipeline never asked the learned edge model")
                assertTrue(result.notes.any { it.contains(LearnedSpec.EDGE_LABEL) }, "$id: the trace did not use learned edges: ${result.notes}")
                records.add(buildJsonObject {
                    put("id", id)
                    put("input", entry["input"]!!.jsonPrimitive.content)
                    put("width", map.width)
                    put("height", map.height)
                    put("edgeInputSha256", sha256Hex(le(edgeInput!!.data)))
                    put("edgeMapSha256", sha256Hex(le(map.data)))
                    put("edgeMap", Base64.getEncoder().encodeToString(le(map.data)))
                    put("stages", JsonArray(stages))
                    put("notes", JsonArray(result.notes.map { JsonPrimitive(it) }))
                })
                println("Post-EDGE record $id: ${stages.size} stages, edge map ${sha256Hex(le(map.data)).take(16)}")
            }
        }
        writeOut("post-edge.json", json.encodeToString(JsonObject.serializer(), buildJsonObject {
            put("format", "trace-models-post-edge@1")
            put("engine", "kotlin")
            put("modelId", LearnedSpec.EDGE_MODEL_ID)
            put("images", JsonArray(records))
        }).toByteArray(Charsets.UTF_8))
    }

    private fun writeOut(name: String, bytes: ByteArray) {
        out?.let { File(it, name).writeBytes(bytes) }
    }

    private fun readImage(file: File): RgbaImage {
        val raw = InflaterInputStream(file.inputStream()).use { it.readBytes() }
        assertEquals("TRC1", String(raw, 0, 4, Charsets.ISO_8859_1), "${file.name} is not a bench image")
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

    companion object {
        fun pattern(c: Int, y: Int, x: Int): Int = (x * 37 + y * 91 + c * 53 + ((x * y) % 61) * 3) % 256

        fun teedInput(h: Int, w: Int): FloatArray {
            val means = doubleArrayOf(LearnedSpec.EDGE_MEAN_B, LearnedSpec.EDGE_MEAN_G, LearnedSpec.EDGE_MEAN_R)
            return FloatArray(3 * h * w) { i ->
                val c = i / (h * w)
                val y = (i % (h * w)) / w
                val x = i % w
                (pattern(c, y, x).toDouble() - means[c]).toFloat()
            }
        }

        fun nafnetInput(h: Int, w: Int): FloatArray = FloatArray(3 * h * w) { i ->
            val c = i / (h * w)
            val y = (i % (h * w)) / w
            val x = i % w
            (pattern(c, y, x) / 255.0).toFloat()
        }

        fun patternGrey(h: Int, w: Int): GrayF = GrayF(w, h, FloatArray(h * w) { i -> (pattern(0, i / w, i % w) / 255.0).toFloat() })

        fun patternImage(h: Int, w: Int): RgbaImage = RgbaImage(w, h, IntArray(h * w) { i ->
            val y = i / w
            val x = i % w
            (0xff shl 24) or (pattern(0, y, x) shl 16) or (pattern(1, y, x) shl 8) or pattern(2, y, x)
        })

        fun le(values: FloatArray): ByteArray {
            val buffer = ByteBuffer.allocate(values.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            buffer.asFloatBuffer().put(values)
            return buffer.array()
        }

        fun le(values: IntArray): ByteArray {
            val buffer = ByteBuffer.allocate(values.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            buffer.asIntBuffer().put(values)
            return buffer.array()
        }

        fun le(values: DoubleArray): ByteArray {
            val buffer = ByteBuffer.allocate(values.size * 8).order(ByteOrder.LITTLE_ENDIAN)
            buffer.asDoubleBuffer().put(values)
            return buffer.array()
        }

        fun floats(base64: String): FloatArray {
            val buffer = ByteBuffer.wrap(Base64.getDecoder().decode(base64)).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            return FloatArray(buffer.remaining()).also { buffer.get(it) }
        }

        fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

        fun deviation(reference: FloatArray, actual: FloatArray): Pair<Double, Double> {
            assertEquals(reference.size, actual.size, "output length")
            var worst = 0.0
            var sum = 0.0
            for (i in reference.indices) {
                val d = abs(reference[i].toDouble() - actual[i].toDouble())
                worst = max(worst, d)
                sum += d
            }
            return worst to sum / reference.size
        }

        fun levels(a: RgbaImage, b: RgbaImage): Pair<Double, Double> {
            var worst = 0
            var sum = 0.0
            for (i in a.pixels.indices) {
                for (shift in intArrayOf(16, 8, 0)) {
                    val d = abs(((a.pixels[i] ushr shift) and 0xff) - ((b.pixels[i] ushr shift) and 0xff))
                    worst = max(worst, d)
                    sum += d
                }
            }
            return worst.toDouble() to sum / (3.0 * a.pixels.size)
        }

        fun blendedTiles(image: RgbaImage, runner: TensorRunner, tile: Int, overlap: Int): RgbaImage {
            val w = image.width
            val h = image.height
            val plan = Tiles.plan(w, h, tile, overlap, LearnedSpec.DENOISE_MULTIPLE)
            val pw = plan.x.padded
            val ph = plan.y.padded
            val acc = DoubleArray(3 * w * h)
            for (visit in Tiles.visits(plan)) {
                val rgb = runner.run(Nafnet.tileInput(image, visit.x0, visit.y0, pw, ph), 3, ph, pw)
                for (c in 0 until 3) for (ty in 0 until plan.y.size) for (tx in 0 until plan.x.size) {
                    val weight = plan.x.weights[visit.column][tx] * plan.y.weights[visit.row][ty]
                    acc[c * w * h + (visit.y0 + ty) * w + visit.x0 + tx] += rgb[c * pw * ph + ty * pw + tx].toDouble() * weight
                }
            }
            fun byte(v: Double): Int = Math.round(v.coerceIn(0.0, 1.0) * 255.0).toInt()
            return RgbaImage(w, h, IntArray(w * h) { i ->
                (image.pixels[i] and 0xff000000.toInt()) or (byte(acc[i]) shl 16) or (byte(acc[w * h + i]) shl 8) or byte(acc[2 * w * h + i])
            })
        }

        fun planRecord(plan: TilePlan, want: JsonObject): JsonObject {
            val weights = ArrayList<Double>()
            for (axis in listOf(plan.x, plan.y)) for (w in axis.weights) for (v in w) weights.add(v)
            fun axisRecord(axis: TileAxis) = buildJsonObject {
                put("origins", JsonArray(axis.origins.map { JsonPrimitive(it) }))
                put("size", axis.size)
                put("padded", axis.padded)
            }
            return buildJsonObject {
                put("width", want["width"]!!)
                put("height", want["height"]!!)
                put("tile", want["tile"]!!)
                put("overlap", want["overlap"]!!)
                put("multiple", want["multiple"]!!)
                put("count", plan.count)
                put("x", axisRecord(plan.x))
                put("y", axisRecord(plan.y))
                put("weightsSha256", sha256Hex(le(weights.toDoubleArray())))
            }
        }
    }
}
