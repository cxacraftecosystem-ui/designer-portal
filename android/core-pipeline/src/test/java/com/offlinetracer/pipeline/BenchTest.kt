package com.offlinetracer.pipeline

import com.offlinetracer.export.ExportFormat
import com.offlinetracer.export.ExportOptions
import com.offlinetracer.export.SvgExport
import com.offlinetracer.imaging.Classify
import com.offlinetracer.imaging.GrayF
import com.offlinetracer.imaging.Mask
import com.offlinetracer.imaging.RgbaImage
import com.offlinetracer.vector.ColourRegions
import com.offlinetracer.vector.FillRule
import com.offlinetracer.vector.Raster
import com.offlinetracer.vector.VecDocument
import com.offlinetracer.vector.compoundRuns
import com.offlinetracer.vector.VecPath
import com.offlinetracer.vector.VecSeg
import com.offlinetracer.vector.VecShape
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.log10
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
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

class BenchTest {

    private class Bits(val width: Int, val height: Int, val bits: ByteArray)

    private class Traced(val result: TraceResult, val gray: GrayF?, val denoised: GrayF?)

    private val json = Json { prettyPrint = true }
    private val bench: File = benchDir()
    private val set: JsonObject = json.parseToJsonElement(File(bench, "set.json").readText()).jsonObject
    private val margin: Int = set["toleranceMarginPx"]!!.jsonPrimitive.int
    private val out: String = System.getenv("TRACE_BENCH_OUT")?.trim().orEmpty()
    private val corpus: String = System.getenv("TRACE_BENCH_CORPUS")?.trim().orEmpty()
    private val privateDir: String = System.getenv("TRACE_BENCH_PRIVATE")?.trim().orEmpty()
    private val contract: JsonObject =
        json.parseToJsonElement(File(bench.parentFile, "conformance/TOLERANCES.json").readText()).jsonObject["bench"]!!.jsonObject

    @Test
    fun theSyntheticSetIsNoWorseThanTheBaseline() {
        if (corpus.isNotEmpty()) return
        val images = set["images"]!!.jsonArray.map { it.jsonObject }
        val families = images.map { it["family"]!!.jsonPrimitive.content }.distinct()
        val problems = ArrayList<String>()
        for (family in families) {
            val runs = benchFamily(images.filter { it["family"]!!.jsonPrimitive.content == family })
            if (out.isNotEmpty()) {
                write("$ENGINE-$family.json", buildJsonObject {
                    put("format", "trace-bench-runs@1")
                    put("engine", ENGINE)
                    put("family", family)
                    put("runs", JsonObject(runs))
                })
            } else {
                problems.addAll(gate(runs, family))
            }
        }
        assertTrue(problems.isEmpty(), problems.joinToString("\n"))
    }

    @Test
    fun aPrivateCorpusReportsNumbersPerImageHashOnly() {
        if (corpus.isEmpty()) return
        val manifest = json.parseToJsonElement(File(corpus, "corpus.json").readText()).jsonObject
        val entries = manifest["images"]!!.jsonArray.map { it.jsonObject }
        val rows = entries.map { corpusTrace(it) }
        if (out.isNotEmpty()) write("$ENGINE-corpus-trace.json", buildJsonObject {
            put("format", "trace-bench-corpus-trace@1")
            put("engine", ENGINE)
            put("rows", JsonArray(rows))
        })
        assertTrue(entries.isNotEmpty(), "the corpus manifest lists no images")
    }

    private fun corpusTrace(entry: JsonObject): JsonObject {
        val id = entry["id"]!!.jsonPrimitive.content
        val photo = readImage(File(corpus, entry["input"]!!.jsonPrimitive.content))
        val perturbed = readImage(File(corpus, entry["perturbed"]!!.jsonPrimitive.content))
        val base = Styles.default().params
        val chosen = mutableListOf("default" to base)
        val classifier = try {
            val p = Classify.profile(photo)
            val suggested = Subjects.suggestFor(p)
            chosen.add("suggested" to suggested.adjust(base))
            buildJsonObject {
                put("kind", p.kind.name)
                put("confidence", round(p.confidence.toDouble()))
                put("subject", suggested.id)
            }
        } catch (e: Throwable) {
            buildJsonObject { put("error", failure(e)) }
        }
        val runs = LinkedHashMap<String, JsonElement>()
        for ((presetId, params) in chosen) {
            runs[presetId] = try {
                val stages = ArrayList<String>()
                val a = traceOnce(photo, params, stages)
                val raster = rasterise(a.result.document)
                val traceScale = min(1.0, params.preprocess.workingLongEdge.toDouble() / max(photo.width, photo.height))
                var stability: JsonElement = JsonNull
                var perturbedError: JsonElement = JsonNull
                try {
                    val b = traceOnce(perturbed, params)
                    stability = JsonPrimitive(fScore(rasterise(b.result.document, traceScale), rasterise(a.result.document, traceScale)))
                } catch (e: Throwable) {
                    perturbedError = JsonPrimitive(failure(e))
                }
                if (privateDir.isNotEmpty()) writeBits(File(privateDir, ENGINE), presetFile(id, presetId), raster)
                val svg = SvgExport.export(a.result.document, ExportOptions(format = ExportFormat.SVG))
                buildJsonObject {
                    put("stability", stability)
                    put("perturbedError", perturbedError)
                    put("svgSha256", MessageDigest.getInstance("SHA-256").digest(svg).joinToString("") { "%02x".format(it) })
                    put("stageHashes", JsonArray(stages.map { JsonPrimitive(it) }))
                    put("totalMillis", a.result.totalMillis)
                    put("notes", a.result.notes.size)
                    for ((k, v) in efficiency(a.result)) put(k, v)
                }
            } catch (e: Throwable) {
                buildJsonObject { put("error", failure(e)) }
            }
        }
        return buildJsonObject {
            put("id", id)
            put("kind", entry["kind"]!!.jsonPrimitive.content)
            put("width", photo.width)
            put("height", photo.height)
            put("classifier", classifier)
            put("runs", JsonObject(runs))
        }
    }

    private fun failure(e: Throwable): String = "${e.javaClass.simpleName}: ${e.message}"

    private fun presetFile(id: String, preset: String): String = "$id~${preset.replace(Regex("[^A-Za-z0-9-]"), "-")}.bits.z"

    private fun writeBits(dir: File, name: String, raster: Bits) {
        dir.mkdirs()
        val head = ByteArray(12)
        "TRB1".toByteArray(Charsets.ISO_8859_1).copyInto(head)
        for (k in 0 until 4) {
            head[4 + k] = (raster.width ushr (8 * k)).toByte()
            head[8 + k] = (raster.height ushr (8 * k)).toByte()
        }
        val deflater = Deflater(1)
        try {
            DeflaterOutputStream(File(dir, name).outputStream(), deflater).use {
                it.write(head)
                it.write(raster.bits)
            }
        } finally {
            deflater.end()
        }
    }

    private fun benchFamily(images: List<JsonObject>): Map<String, JsonElement> {
        val runs = LinkedHashMap<String, JsonElement>()
        val clean = HashMap<String, Pair<Bits, GrayF?>>()
        for (image in images) {
            val id = image["id"]!!.jsonPrimitive.content
            val variant = image["variant"]!!.jsonPrimitive.content
            val pixels = readImage(File(bench, image["input"]!!.jsonPrimitive.content))
            val truth = readTruth(image)
            for ((presetId, params) in presets()) {
                val traced = traceOnce(pixels, params)
                val raster = rasterise(traced.result.document)
                val reference = clean[presetId]
                if (variant == "clean") clean[presetId] = raster to traced.gray
                val isClean = variant == "clean" || reference == null
                val refGray = reference?.second
                val denoise = !isClean && sameSize(traced.gray, refGray) && sameSize(traced.denoised, refGray)
                runs["$id|$presetId"] = buildJsonObject {
                    put("fidelity", fScore(raster, truth))
                    put("stability", if (isClean) JsonNull else JsonPrimitive(fScore(raster, reference!!.first)))
                    put("psnrIn", if (denoise) JsonPrimitive(psnr(traced.gray!!, refGray!!)) else JsonNull)
                    put("psnrOut", if (denoise) JsonPrimitive(psnr(traced.denoised!!, refGray!!)) else JsonNull)
                    put("ssimIn", if (denoise) JsonPrimitive(ssim(traced.gray!!, refGray!!)) else JsonNull)
                    put("ssimOut", if (denoise) JsonPrimitive(ssim(traced.denoised!!, refGray!!)) else JsonNull)
                    put("regionIoU", JsonNull)
                    put("deltaE", JsonNull)
                    for ((k, v) in efficiency(traced.result)) put(k, v)
                }
            }
            val labelsFile = image["labels"]?.jsonPrimitive?.content
            if (labelsFile != null) {
                val base = Styles.default().params
                val params = base.copy(output = base.output.copy(vectorMode = VectorModeParam.COLOUR_REGIONS))
                val traced = traceOnce(pixels, params)
                val cleanImage = readImage(File(bench, "set/${image["clean"]!!.jsonPrimitive.content}.rgba.z"))
                val fidelity = colourFidelity(traced.result.document, readLabels(File(bench, labelsFile)), cleanImage)
                runs["$id|colour"] = buildJsonObject {
                    for (k in listOf("fidelity", "stability", "psnrIn", "psnrOut", "ssimIn", "ssimOut")) put(k, JsonNull)
                    for ((k, v) in fidelity) put(k, v)
                    for ((k, v) in efficiency(traced.result)) put(k, v)
                }
            }
        }
        return runs
    }

    private fun presets(): List<Pair<String, TraceParams>> {
        val base = Styles.default().params
        return listOf("default" to base) + Subjects.ALL.map { "subject:${it.id}" to it.adjust(base) }
    }

    private fun traceOnce(image: RgbaImage, params: TraceParams, stages: MutableList<String>? = null): Traced {
        var gray: GrayF? = null
        var denoised: GrayF? = null
        val result = Pipeline.run(image, params, observer = StageObserver { id, output ->
            if (id == "grayscale" && output is GrayF) gray = output
            if (id == "denoise" && output is GrayF) denoised = output
            stages?.add("$id:${stageHash(output)}")
        })
        return Traced(result, gray, denoised)
    }

    private fun stageHash(output: Any?): String {
        val parts = java.io.ByteArrayOutputStream()
        fun i32(v: Int) = parts.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
        fun f32(v: Float) = parts.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(v).array())
        fun shapes(list: List<VecPath>) {
            i32(list.size)
            for (p in list) {
                f32(p.start.x)
                f32(p.start.y)
                i32(p.segments.size)
                i32(if (p.closed) 1 else 0)
                for (s in p.segments) {
                    when (s) {
                        is VecSeg.Line -> i32(1)
                        is VecSeg.Cubic -> {
                            i32(3)
                            f32(s.c1.x)
                            f32(s.c1.y)
                            f32(s.c2.x)
                            f32(s.c2.y)
                        }
                        is VecSeg.Quad -> {
                            i32(2)
                            f32(s.c.x)
                            f32(s.c.y)
                        }
                    }
                    f32(s.to.x)
                    f32(s.to.y)
                }
                val w = p.strokeWidths
                i32(w?.size ?: -1)
                if (w != null) for (v in w) f32(v)
            }
        }
        when (output) {
            is RgbaImage -> {
                i32(output.width)
                i32(output.height)
                val b = ByteBuffer.allocate(output.pixels.size * 4).order(ByteOrder.LITTLE_ENDIAN)
                for (v in output.pixels) b.putInt(v)
                parts.write(b.array())
            }
            is GrayF -> {
                i32(output.width)
                i32(output.height)
                val b = ByteBuffer.allocate(output.data.size * 4).order(ByteOrder.LITTLE_ENDIAN)
                for (v in output.data) b.putFloat(v)
                parts.write(b.array())
            }
            is Mask -> {
                i32(output.width)
                i32(output.height)
                parts.write(ByteArray(output.data.size) { if (output.data[it]) 1 else 0 })
            }
            is VecDocument -> shapes(output.layers.flatMap { layer -> layer.shapes.map { it.path } })
            is List<*> -> shapes(output.filterIsInstance<VecShape>().map { it.path })
            else -> i32(-1)
        }
        return MessageDigest.getInstance("SHA-256").digest(parts.toByteArray()).joinToString("") { "%02x".format(it) }.substring(0, 16)
    }

    private fun sameSize(a: GrayF?, b: GrayF?): Boolean =
        a != null && b != null && a.width == b.width && a.height == b.height

    private fun efficiency(result: TraceResult): Map<String, JsonElement> {
        val doc = result.document
        val paths = doc.layers.flatMap { layer -> layer.shapes.map { it.path } }
        var nodes = 0L
        for (p in paths) nodes += 1L + p.segments.size
        return linkedMapOf(
            "nodes" to JsonPrimitive(nodes),
            "paths" to JsonPrimitive(paths.size),
            "svgBytes" to JsonPrimitive(SvgExport.export(doc, ExportOptions(format = ExportFormat.SVG)).size),
            "peakBytes" to JsonPrimitive(result.peakBytes),
            "stagePeakBytes" to JsonObject(result.stages.associate { it.id to JsonPrimitive(it.peakBytes) }),
            "stageMillis" to JsonObject(result.stages.associate { it.id to JsonPrimitive(it.millis) }),
        )
    }

    private fun samples(p: VecPath): DoubleArray {
        val pts = ArrayList<Double>()
        pts.add(p.start.x.toDouble())
        pts.add(p.start.y.toDouble())
        var cx = p.start.x.toDouble()
        var cy = p.start.y.toDouble()
        for (s in p.segments) {
            when (s) {
                is VecSeg.Line -> {
                    pts.add(s.to.x.toDouble())
                    pts.add(s.to.y.toDouble())
                }
                is VecSeg.Cubic -> for (k in 1..CURVE_STEPS) {
                    val t = k.toDouble() / CURVE_STEPS
                    val u = 1 - t
                    pts.add(u * u * u * cx + 3 * u * u * t * s.c1.x + 3 * u * t * t * s.c2.x + t * t * t * s.to.x)
                    pts.add(u * u * u * cy + 3 * u * u * t * s.c1.y + 3 * u * t * t * s.c2.y + t * t * t * s.to.y)
                }
                is VecSeg.Quad -> for (k in 1..CURVE_STEPS) {
                    val t = k.toDouble() / CURVE_STEPS
                    val u = 1 - t
                    pts.add(u * u * cx + 2 * u * t * s.c.x + t * t * s.to.x)
                    pts.add(u * u * cy + 2 * u * t * s.c.y + t * t * s.to.y)
                }
            }
            cx = s.to.x.toDouble()
            cy = s.to.y.toDouble()
        }
        if (p.closed && p.segments.isNotEmpty()) {
            pts.add(p.start.x.toDouble())
            pts.add(p.start.y.toDouble())
        }
        return pts.toDoubleArray()
    }

    private fun rasterise(doc: VecDocument, scale: Double = 1.0): Bits {
        val width = ceil(doc.width.toDouble() * scale).toInt()
        val height = ceil(doc.height.toDouble() * scale).toInt()
        val bits = ByteArray(width * height)
        fun mark(x: Double, y: Double) {
            val px = floor(x).toInt()
            val py = floor(y).toInt()
            if (px in 0 until width && py in 0 until height) bits[py * width + px] = 1
        }
        for (shape in doc.layers.flatMap { it.shapes }) {
            val pts = samples(shape.path)
            if (scale != 1.0) for (k in pts.indices) pts[k] *= scale
            mark(pts[0], pts[1])
            var i = 2
            while (i < pts.size) {
                val x0 = pts[i - 2]
                val y0 = pts[i - 1]
                val steps = max(1, ceil(sqrt((pts[i] - x0) * (pts[i] - x0) + (pts[i + 1] - y0) * (pts[i + 1] - y0)) / RASTER_STEP).toInt())
                for (k in 1..steps) mark(x0 + (pts[i] - x0) * k / steps, y0 + (pts[i + 1] - y0) * k / steps)
                i += 2
            }
        }
        return Bits(width, height, bits)
    }

    private fun within(a: Bits, b: Bits): Double {
        var hit = 0
        var total = 0
        for (y in 0 until a.height) {
            for (x in 0 until a.width) {
                if (a.bits[y * a.width + x].toInt() == 0) continue
                total++
                var found = false
                var dy = -margin
                while (dy <= margin && !found) {
                    val ny = y + dy
                    if (ny in 0 until b.height) {
                        for (dx in -margin..margin) {
                            val nx = x + dx
                            if (nx < 0 || nx >= b.width || dx * dx + dy * dy > margin * margin) continue
                            if (b.bits[ny * b.width + nx].toInt() != 0) {
                                found = true
                                break
                            }
                        }
                    }
                    dy++
                }
                if (found) hit++
            }
        }
        return if (total == 0) -1.0 else hit.toDouble() / total
    }

    private fun fScore(predicted: Bits, truth: Bits): Double {
        if (predicted.width != truth.width || predicted.height != truth.height) return 0.0
        val precision = within(predicted, truth)
        val recall = within(truth, predicted)
        if (precision < 0 && recall < 0) return 1.0
        if (precision <= 0 || recall <= 0) return 0.0
        return round(2 * precision * recall / (precision + recall))
    }

    private fun psnr(a: GrayF, b: GrayF): Double {
        var sq = 0.0
        for (i in a.data.indices) {
            val d = a.data[i].toDouble() - b.data[i].toDouble()
            sq += d * d
        }
        val mse = sq / a.data.size
        return if (mse == 0.0) PSNR_CAP else round(min(PSNR_CAP, 10 * log10(1 / mse)))
    }

    private fun ssim(a: GrayF, b: GrayF): Double {
        val c1 = 0.01 * 0.01
        val c2 = 0.03 * 0.03
        val n = (SSIM_WINDOW * SSIM_WINDOW).toDouble()
        var total = 0.0
        var count = 0
        var y = 0
        while (y + SSIM_WINDOW <= a.height) {
            var x = 0
            while (x + SSIM_WINDOW <= a.width) {
                var sa = 0.0
                var sb = 0.0
                var saa = 0.0
                var sbb = 0.0
                var sab = 0.0
                for (dy in 0 until SSIM_WINDOW) {
                    for (dx in 0 until SSIM_WINDOW) {
                        val i = (y + dy) * a.width + x + dx
                        val va = a.data[i].toDouble()
                        val vb = b.data[i].toDouble()
                        sa += va
                        sb += vb
                        saa += va * va
                        sbb += vb * vb
                        sab += va * vb
                    }
                }
                val ma = sa / n
                val mb = sb / n
                val va = saa / n - ma * ma
                val vb = sbb / n - mb * mb
                val cov = sab / n - ma * mb
                total += (2 * ma * mb + c1) * (2 * cov + c2) / ((ma * ma + mb * mb + c1) * (va + vb + c2))
                count++
                x++
            }
            y++
        }
        return if (count == 0) 1.0 else round(total / count)
    }

    private fun round(v: Double): Double = Math.round(v * 1e6) / 1e6

    private fun gate(runs: Map<String, JsonElement>, family: String): List<String> {
        val file = File(bench, "baseline.json")
        if (!file.isFile) return listOf("trace-engine/bench/baseline.json is missing; run python trace-engine/bench/update_baseline.py")
        val baseline = json.parseToJsonElement(file.readText()).jsonObject
        val tolerance = baseline["tolerance"]!!.jsonObject
        val mine = baseline["engines"]?.jsonObject?.get(ENGINE)?.jsonObject?.get("runs")?.jsonObject ?: JsonObject(emptyMap())
        val problems = ArrayList<String>()
        val keys = mine.keys.filter { it.startsWith("$family-") }
        if (keys.size != runs.size) problems.add("$family: the baseline has ${keys.size} runs and this engine made ${runs.size}")
        for (key in keys) {
            val was = mine[key]!!.jsonObject
            val now = runs[key]?.jsonObject
            if (now == null) {
                problems.add("$key: missing from this run")
                continue
            }
            for (metric in HIGHER_IS_BETTER + LOWER_IS_BETTER) {
                val before = (was[metric] as? JsonPrimitive)?.doubleOrNull ?: continue
                val after = (now[metric] as? JsonPrimitive)?.doubleOrNull
                if (after == null) {
                    problems.add("$key.$metric: was $before, now missing")
                    continue
                }
                val t = tolerance[metric]?.jsonObject
                val slack = (t?.get("abs")?.jsonPrimitive?.doubleOrNull ?: 0.0) +
                    (t?.get("rel")?.jsonPrimitive?.doubleOrNull ?: 0.0) * kotlin.math.abs(before)
                val worse = if (metric in HIGHER_IS_BETTER) before - after else after - before
                if (worse > slack) problems.add("$key.$metric: $before -> $after, worse by more than $slack")
            }
        }
        val theirs = baseline["engines"]?.jsonObject?.get(OTHER)?.jsonObject?.get("runs")?.jsonObject ?: JsonObject(emptyMap())
        problems.addAll(crossEngine(runs, theirs))
        return problems
    }

    private fun crossEngine(runs: Map<String, JsonElement>, theirs: JsonObject): List<String> {
        val problems = ArrayList<String>()
        val exact = contract["exact"]!!.jsonArray.map { it.jsonPrimitive.content }
        val numeric = contract["numeric"]!!.jsonObject
        for ((key, value) in runs) {
            val mine = value.jsonObject
            val other = theirs[key]?.jsonObject
            if (other == null) {
                problems.add("$key: the $OTHER baseline has no such run")
                continue
            }
            for (metric in exact) {
                val a = (mine[metric] as? JsonPrimitive)?.doubleOrNull
                val b = (other[metric] as? JsonPrimitive)?.doubleOrNull
                if (a != b) problems.add("$key.$metric: $ENGINE $a, $OTHER $b")
            }
            for ((metric, t) in numeric) {
                val a = (mine[metric] as? JsonPrimitive)?.doubleOrNull
                val b = (other[metric] as? JsonPrimitive)?.doubleOrNull
                val agree = if (a != null && b != null) {
                    val abs = t.jsonObject["abs"]?.jsonPrimitive?.doubleOrNull ?: 0.0
                    val rel = t.jsonObject["rel"]?.jsonPrimitive?.doubleOrNull ?: 0.0
                    kotlin.math.abs(a - b) <= abs + rel * kotlin.math.abs(b)
                } else {
                    a == b
                }
                if (!agree) problems.add("$key.$metric: $ENGINE $a, $OTHER $b")
            }
        }
        return problems
    }

    private fun write(name: String, body: JsonObject) {
        val dir = File(out).absoluteFile
        dir.mkdirs()
        File(dir, name).writeText(json.encodeToString(JsonObject.serializer(), body) + "\n")
    }

    private fun readLabels(file: File): ByteArray {
        val raw = InflaterInputStream(file.inputStream()).use { it.readBytes() }
        assertEquals("TRM1", String(raw, 0, 4, Charsets.ISO_8859_1), "not a bench label map")
        return raw.copyOfRange(12, raw.size)
    }

    private fun colourFidelity(doc: VecDocument, labels: ByteArray, clean: RgbaImage): Map<String, JsonElement> {
        val w = clean.width
        val h = clean.height
        val painted = IntArray(w * h) { -1 }
        val fills = ArrayList<Int>()
        for (layer in doc.layers) {
            for (run in compoundRuns(layer.shapes)) {
                val fill = run[0].style.fill ?: continue
                var fi = fills.indexOf(fill)
                if (fi < 0) {
                    fi = fills.size
                    fills.add(fill)
                }
                val cover = Raster.fill(run.map { it.path }, w, h, FillRule.EVENODD, 4)
                for (p in 0 until w * h) if (cover.data[p] >= 0.5f) painted[p] = fi
            }
        }
        var truthLabels = 0
        for (v in labels) if (v.toInt() + 1 > truthLabels) truthLabels = v.toInt() + 1
        var iouSum = 0.0
        var present = 0
        for (l in 0 until truthLabels) {
            val overlap = IntArray(fills.size)
            var truthCount = 0
            for (p in labels.indices) {
                if (labels[p].toInt() != l) continue
                truthCount++
                if (painted[p] >= 0) overlap[painted[p]]++
            }
            if (truthCount == 0) continue
            present++
            var best = -1
            for (f in fills.indices) if (best < 0 || overlap[f] > overlap[best]) best = f
            if (best < 0) continue
            var predicted = 0
            for (p in painted.indices) if (painted[p] == best) predicted++
            iouSum += overlap[best].toDouble() / (truthCount + predicted - overlap[best])
        }
        val fillLab = DoubleArray(3 * fills.size)
        for (f in fills.indices) ColourRegions.labOf(fills[f], fillLab, 3 * f)
        val lab = DoubleArray(3)
        var sum = 0.0
        var count = 0
        for (p in painted.indices) {
            val f = painted[p]
            if (f < 0) continue
            ColourRegions.labOf(clean.pixels[p], lab, 0)
            sum += ColourRegions.deltaE00(fillLab[3 * f], fillLab[3 * f + 1], fillLab[3 * f + 2], lab[0], lab[1], lab[2])
            count++
        }
        return linkedMapOf(
            "regionIoU" to (if (present > 0) JsonPrimitive(floor((iouSum / present) * 1e6 + 0.5) / 1e6) else JsonNull),
            "deltaE" to (if (count > 0) JsonPrimitive(floor((sum / count) * 1e6 + 0.5) / 1e6) else JsonNull),
        )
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

    private fun readTruth(image: JsonObject): Bits {
        val raw = InflaterInputStream(File(bench, image["truth"]!!.jsonPrimitive.content).inputStream()).use { it.readBytes() }
        assertEquals("TRM1", String(raw, 0, 4, Charsets.ISO_8859_1), "not a bench truth mask")
        val width = le32(raw, 4)
        val height = le32(raw, 8)
        val ink = ByteArray(width * height) { if (raw[12 + it].toInt() != 0) 1 else 0 }
        if (image["truthKind"]!!.jsonPrimitive.content == "ink") return Bits(width, height, ink)
        val edge = ByteArray(ink.size)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val i = y * width + x
                if (ink[i].toInt() == 0) continue
                val outside = x == 0 || y == 0 || x == width - 1 || y == height - 1 ||
                    ink[i - 1].toInt() == 0 || ink[i + 1].toInt() == 0 ||
                    ink[i - width].toInt() == 0 || ink[i + width].toInt() == 0
                if (outside) edge[i] = 1
            }
        }
        return Bits(width, height, edge)
    }

    private fun le32(b: ByteArray, at: Int): Int =
        (b[at].toInt() and 255) or ((b[at + 1].toInt() and 255) shl 8) or
            ((b[at + 2].toInt() and 255) shl 16) or ((b[at + 3].toInt() and 255) shl 24)

    private fun benchDir(): File {
        var here: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        var levels = 0
        while (here != null && levels <= 6) {
            val candidate = File(here, "trace-engine/bench")
            if (File(candidate, "set.json").isFile) return candidate
            here = here.parentFile
            levels++
        }
        fail("trace-engine/bench/set.json was not found above ${System.getProperty("user.dir")}")
    }

    private companion object {
        const val ENGINE = "kotlin"
        const val OTHER = "web"
        const val CURVE_STEPS = 16
        const val RASTER_STEP = 0.25
        const val SSIM_WINDOW = 7
        const val PSNR_CAP = 99.0
        val HIGHER_IS_BETTER = listOf("fidelity", "stability", "psnrOut", "ssimOut", "regionIoU")
        val LOWER_IS_BETTER = listOf("nodes", "paths", "svgBytes", "peakBytes", "deltaE")
    }
}
