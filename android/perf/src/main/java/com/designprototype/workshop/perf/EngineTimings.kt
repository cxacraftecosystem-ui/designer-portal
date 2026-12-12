package com.designprototype.workshop.perf

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.offlinetracer.imaging.RgbaImage
import com.offlinetracer.pipeline.CleanPhoto
import com.offlinetracer.pipeline.CleanPhotoOptions
import com.offlinetracer.pipeline.EdgeEngine
import com.offlinetracer.pipeline.EdgeParams
import com.offlinetracer.pipeline.OutputParams
import com.offlinetracer.pipeline.Pipeline
import com.offlinetracer.pipeline.TraceParams
import com.offlinetracer.pipeline.VectorModeParam
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.random.Random

@RunWith(AndroidJUnit4::class)
class EngineTimings {

    private fun argb(r: Int, g: Int, b: Int): Int =
        (0xFF shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)

    private fun sketch(width: Int, height: Int, seed: Int): RgbaImage {
        val rnd = Random(seed)
        val px = IntArray(width * height)
        val cx = width * 0.5
        val cy = height * 0.5
        val ring = height / 14.0
        for (y in 0 until height) {
            for (x in 0 until width) {
                val light = 205.0 + 35.0 * x / width - 30.0 * y / height
                val dx = x - cx
                val dy = y - cy
                val r = sqrt(dx * dx + dy * dy)
                var ink = 0.0
                if (abs((r % ring) - ring / 2) < 3.0 && r < height * 0.45) ink = 150.0
                if (abs((x + y) % (width / 7)) < 4) ink = 140.0
                if (abs(x - width / 3) < 3 || abs(y - height / 4) < 3) ink = 160.0
                val v = light - ink + rnd.nextDouble(-10.0, 10.0)
                px[y * width + x] = argb((v + 4).toInt(), v.toInt(), (v - 8).toInt())
            }
        }
        return RgbaImage(width, height, px)
    }

    private fun motif(width: Int, height: Int, seed: Int): RgbaImage {
        val rnd = Random(seed)
        val px = IntArray(width * height)
        val palette = listOf(intArrayOf(176, 42, 48), intArrayOf(30, 70, 140), intArrayOf(222, 170, 40), intArrayOf(235, 228, 210), intArrayOf(20, 20, 24))
        val cell = height / 6
        for (y in 0 until height) {
            for (x in 0 until width) {
                val cxp = (x / cell)
                val cyp = (y / cell)
                val lx = x % cell - cell / 2
                val ly = y % cell - cell / 2
                val inside = abs(lx) + abs(ly) < cell * 0.38
                val dot = lx * lx + ly * ly < (cell * 0.12) * (cell * 0.12)
                val c = when {
                    dot -> palette[4]
                    inside -> palette[(cxp + cyp) % 3]
                    else -> palette[3]
                }
                val n = rnd.nextInt(-9, 10)
                px[y * width + x] = argb(c[0] + n, c[1] + n, c[2] + n)
            }
        }
        return RgbaImage(width, height, px)
    }

    private fun toBitmap(image: RgbaImage): Bitmap =
        Bitmap.createBitmap(image.pixels, image.width, image.height, Bitmap.Config.ARGB_8888)

    private fun stagesJson(stages: List<com.offlinetracer.pipeline.StageResult>): JSONArray {
        val arr = JSONArray()
        for (s in stages) arr.put(JSONObject().put("id", s.id).put("label", s.label).put("ms", s.millis).put("peakBytes", s.peakBytes))
        return arr
    }

    private fun traceCase(name: String, image: RgbaImage, params: TraceParams, runs: Int): JSONObject {
        val walls = ArrayList<Double>()
        val perStage = LinkedHashMap<String, MutableList<Double>>()
        var first: JSONArray? = null
        var last: JSONArray? = null
        var peak = 0L
        var working = ""
        for (i in 0 until runs) {
            System.gc()
            val t0 = System.nanoTime()
            val result = Pipeline.run(image, params)
            walls += Report.ms(t0)
            val js = stagesJson(result.stages)
            if (i == 0) first = js
            last = js
            peak = maxOf(peak, result.peakBytes)
            working = "${result.workingWidth}x${result.workingHeight}"
            if (i > 0) for (s in result.stages) perStage.getOrPut(s.id) { ArrayList() } += s.millis.toDouble()
        }
        val warm = JSONObject()
        for ((id, values) in perStage) warm.put(id, Report.stats(values).optDouble("p50"))
        return JSONObject()
            .put("case", name)
            .put("source", "${image.width}x${image.height}")
            .put("working", working)
            .put("wallMs", Report.stats(walls))
            .put("firstRunStages", first)
            .put("lastRunStages", last)
            .put("warmStageMedianMs", warm)
            .put("peakBytes", peak)
    }

    @Test
    fun engine() {
        val out = JSONObject()
        val cases = JSONArray()
        val errors = JSONArray()
        val runs = Report.arg("perfEngineRuns", "4").toInt()
        val sketch12 = sketch(4000, 3000, 7)
        val motif12 = motif(4000, 3000, 11)
        val sketch3 = sketch(2000, 1500, 5)
        val plans = listOf<Triple<String, RgbaImage, TraceParams>>(
            Triple("trace-default-fdog-centreline-12mp", sketch12, TraceParams()),
            Triple("trace-canny-centreline-12mp", sketch12, TraceParams(edge = EdgeParams(engine = EdgeEngine.CANNY))),
            Triple("trace-outline-12mp", sketch12, TraceParams(output = OutputParams(vectorMode = VectorModeParam.OUTLINE))),
            Triple("trace-colour-regions-12mp", motif12, TraceParams(output = OutputParams(vectorMode = VectorModeParam.COLOUR_REGIONS))),
            Triple("trace-default-fdog-centreline-3mp", sketch3, TraceParams()),
        )
        for ((name, image, params) in plans) {
            runCatching { cases.put(traceCase(name, image, params, runs)) }
                .onFailure { errors.put("$name: ${it.javaClass.simpleName}: ${it.message}") }
        }
        val clean = JSONArray()
        for ((name, options) in listOf(
            "clean-photo-auto-12mp" to CleanPhotoOptions(),
            "clean-photo-auto-even-lighting-12mp" to CleanPhotoOptions(evenLighting = true),
        )) {
            runCatching {
                val walls = ArrayList<Double>()
                for (i in 0 until runs) {
                    System.gc()
                    val t0 = System.nanoTime()
                    CleanPhoto.run(sketch12, options)
                    walls += Report.ms(t0)
                }
                clean.put(JSONObject().put("case", name).put("source", "4000x3000").put("wallMs", Report.stats(walls)))
            }.onFailure { errors.put("$name: ${it.javaClass.simpleName}: ${it.message}") }
        }
        val decode = JSONObject()
        runCatching {
            val bytes = ByteArrayOutputStream().also { toBitmap(sketch12).compress(Bitmap.CompressFormat.JPEG, 92, it) }.toByteArray()
            val full = ArrayList<Double>()
            val sampled = ArrayList<Double>()
            for (i in 0 until runs) {
                val t0 = System.nanoTime()
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                val ints = IntArray(bmp.width * bmp.height)
                bmp.getPixels(ints, 0, bmp.width, 0, 0, bmp.width, bmp.height)
                full += Report.ms(t0)
                bmp.recycle()
                val t1 = System.nanoTime()
                val small = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = 2 })
                val ints2 = IntArray(small.width * small.height)
                small.getPixels(ints2, 0, small.width, 0, 0, small.width, small.height)
                sampled += Report.ms(t1)
                small.recycle()
            }
            decode.put("jpegBytes", bytes.size).put("decodeFull12mpMs", Report.stats(full)).put("decodeSample2Ms", Report.stats(sampled))
        }.onFailure { errors.put("decode: ${it.javaClass.simpleName}: ${it.message}") }
        out.put("trace", cases).put("cleanPhoto", clean).put("decode", decode).put("errors", errors)
        out.put("cpus", Runtime.getRuntime().availableProcessors()).put("maxHeapMb", Runtime.getRuntime().maxMemory() / 1048576)
        Report.write("engine", out)
    }
}
