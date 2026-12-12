package com.offlinetracer.pipeline

import com.offlinetracer.imaging.DetMath
import com.offlinetracer.imaging.GrayF
import com.offlinetracer.imaging.Resample
import com.offlinetracer.imaging.RgbaImage
import com.offlinetracer.vector.Mat2D
import com.offlinetracer.vector.VecPoint
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.fail
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class DeterminismTest {

    private val fixture: JsonObject = Json.parseToJsonElement(File(conformanceDir(), "determinism.json").readText()).jsonObject

    @Test
    fun transcendentalFunctionsMatchTheWebEngineToTheBit() {
        assertEquals("trace-determinism@1", fixture["format"]!!.jsonPrimitive.content)
        for (c in fixture["functions"]!!.jsonArray.map { it.jsonObject }) {
            val fn = c["fn"]!!.jsonPrimitive.content
            val lo = c["lo"]!!.jsonPrimitive.double
            val hi = c["hi"]!!.jsonPrimitive.double
            val ylo = c["ylo"]?.jsonPrimitive?.doubleOrNull ?: lo
            val yhi = c["yhi"]?.jsonPrimitive?.doubleOrNull ?: hi
            val n = c["n"]!!.jsonPrimitive.int
            val out = ByteBuffer.allocate(n * 8).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until n) {
                val x = lo + (hi - lo) * unit(i, 1)
                val y = ylo + (yhi - ylo) * unit(i, 2)
                out.putDouble(evaluate(fn, x, y))
            }
            assertEquals(c["sha256"]!!.jsonPrimitive.content, sha(out.array()), fn)
        }
    }

    @Test
    fun resamplingMatchesTheWebEngineToTheBit() {
        val r = fixture["resample"]!!.jsonObject
        val width = r["width"]!!.jsonPrimitive.int
        val height = r["height"]!!.jsonPrimitive.int
        for (c in r["cases"]!!.jsonArray.map { it.jsonObject }) {
            val kind = c["kind"]!!.jsonPrimitive.content
            val w = c["w"]!!.jsonPrimitive.int
            val h = c["h"]!!.jsonPrimitive.int
            val bytes = if (kind == "rgba") {
                val out = Resample.resize(sourceImage(width, height), w, h)
                val b = ByteBuffer.allocate(out.pixels.size * 4).order(ByteOrder.LITTLE_ENDIAN)
                for (v in out.pixels) b.putInt(v)
                b.array()
            } else {
                val out = Resample.resize(sourceGray(width, height), w, h)
                val b = ByteBuffer.allocate(out.data.size * 4).order(ByteOrder.LITTLE_ENDIAN)
                for (v in out.data) b.putFloat(v)
                b.array()
            }
            assertEquals(c["sha256"]!!.jsonPrimitive.content, sha(bytes), "$kind ${w}x$h")
        }
    }

    @Test
    fun transformsMatchTheWebEngineToTheBit() {
        for (c in fixture["transform"]!!.jsonArray.map { it.jsonObject }) {
            val sx = c["sx"]!!.jsonArray.map { it.jsonPrimitive.double }
            val sy = c["sy"]!!.jsonArray.map { it.jsonPrimitive.double }
            val lo = c["lo"]!!.jsonPrimitive.double
            val hi = c["hi"]!!.jsonPrimitive.double
            val n = c["n"]!!.jsonPrimitive.int
            val m = Mat2D.scale((sx[0] / sx[1]).toFloat(), (sy[0] / sy[1]).toFloat()) *
                Mat2D.translate(c["tx"]!!.jsonPrimitive.double.toFloat(), c["ty"]!!.jsonPrimitive.double.toFloat())
            val out = ByteBuffer.allocate(n * 8 + 4).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until n) {
                val p = m.apply(VecPoint((lo + (hi - lo) * unit(i, 3)).toFloat(), (lo + (hi - lo) * unit(i, 4)).toFloat()))
                out.putFloat(p.x)
                out.putFloat(p.y)
            }
            out.putFloat(m.meanScale())
            assertEquals(c["sha256"]!!.jsonPrimitive.content, sha(out.array()), c["id"]!!.jsonPrimitive.content)
        }
    }

    private fun evaluate(fn: String, x: Double, y: Double): Double = when (fn) {
        "exp" -> StrictMath.exp(x)
        "log" -> StrictMath.log(x)
        "log10" -> StrictMath.log10(x)
        "sin" -> StrictMath.sin(x)
        "cos" -> StrictMath.cos(x)
        "tan" -> StrictMath.tan(x)
        "atan" -> StrictMath.atan(x)
        "asin" -> StrictMath.asin(x)
        "acos" -> StrictMath.acos(x)
        "tanh" -> StrictMath.tanh(x)
        "sinh" -> StrictMath.sinh(x)
        "cosh" -> StrictMath.cosh(x)
        "expm1" -> StrictMath.expm1(x)
        "log1p" -> StrictMath.log1p(x)
        "sqrt" -> StrictMath.sqrt(x)
        "cbrt" -> DetMath.cbrt(x)
        "atan2" -> StrictMath.atan2(x, y)
        "pow" -> DetMath.pow(x, y)
        "hypot" -> DetMath.hypot(x, y)
        else -> fail("unknown function $fn")
    }

    private fun unit(i: Int, salt: Int): Double {
        val h = ((i + 1) * 0x9E3779B1.toInt()) xor (salt * 0x85EBCA77.toInt())
        return (h.toLong() and 0xFFFFFFFFL).toDouble() / 4294967296.0
    }

    private fun sourceImage(width: Int, height: Int): RgbaImage {
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val r = (x * 37 + y * 11 + (x * y) % 23) and 255
                val g = (x * x + 3 * y * y) and 255
                val b = ((x xor y) * 7) and 255
                val a = 255 - ((x + 2 * y) % 5) * 10
                pixels[y * width + x] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return RgbaImage(width, height, pixels)
    }

    private fun sourceGray(width: Int, height: Int): GrayF {
        val data = FloatArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) data[y * width + x] = (((x * 13 + y * 7) % 256) / 255.0).toFloat()
        }
        return GrayF(width, height, data)
    }

    private fun sha(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun conformanceDir(): File {
        var here: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        var levels = 0
        while (here != null && levels <= 6) {
            val candidate = File(here, "trace-engine/conformance")
            if (File(candidate, "determinism.json").isFile) return candidate
            here = here.parentFile
            levels++
        }
        fail("trace-engine/conformance/determinism.json was not found above ${System.getProperty("user.dir")}")
    }
}
