package com.designprototype.workshop

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtProvider
import ai.onnxruntime.OrtSession
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.designprototype.workshop.data.DW_IMAGE_MODEL_TEED
import com.designprototype.workshop.data.DwAsrVerification
import com.designprototype.workshop.data.dwAsrVerify
import com.offlinetracer.imaging.GrayF
import com.offlinetracer.imaging.LearnedSpec
import com.offlinetracer.imaging.RgbaImage
import com.offlinetracer.models.LearnedEdges
import com.offlinetracer.models.OrtRunner
import com.offlinetracer.models.TeedEdgeModel
import com.offlinetracer.pipeline.EdgeEngine
import com.offlinetracer.pipeline.Pipeline
import com.offlinetracer.pipeline.TraceParams
import java.nio.FloatBuffer
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters

@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class DwTraceOrtProbeTest {
    private val tag = "DWTRACEORT"

    private val assetPath = "trace-models/${DW_IMAGE_MODEL_TEED.artifactId}/${DW_IMAGE_MODEL_TEED.file.fileName}"

    private fun teedBytes(): ByteArray? = runCatching {
        InstrumentationRegistry.getInstrumentation().context.assets.open(assetPath).use { it.readBytes() }
    }.getOrNull()

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun runTeed(env: OrtEnvironment, model: ByteArray) {
        assertEquals(DW_IMAGE_MODEL_TEED.file.bytes, model.size.toLong())
        assertEquals(DwAsrVerification.VERIFIED, dwAsrVerify(DW_IMAGE_MODEL_TEED.file.sha256, sha256(model)))
        val options = OrtSession.SessionOptions().apply {
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
            setIntraOpNumThreads(2)
        }
        val side = 64
        val mean = floatArrayOf(104.007f, 116.669f, 122.679f)
        val input = FloatArray(3 * side * side) { index ->
            val channel = index / (side * side)
            val pixel = index % (side * side)
            val x = pixel % side
            val y = pixel / side
            val value = if ((x / 8 + y / 8) % 2 == 0) 230f else 25f
            value - mean[channel]
        }
        env.createSession(model, options).use { session ->
            OnnxTensor.createTensor(env, FloatBuffer.wrap(input), longArrayOf(1, 3, side.toLong(), side.toLong())).use { tensor ->
                session.run(mapOf(session.inputNames.first() to tensor)).use { result ->
                    val out = result.get(0) as OnnxTensor
                    assertArrayEquals(longArrayOf(1, 1, side.toLong(), side.toLong()), out.info.shape)
                    val values = out.floatBuffer
                    var low = Float.MAX_VALUE
                    var high = -Float.MAX_VALUE
                    while (values.hasRemaining()) {
                        val v = values.get()
                        assertTrue("edge probability $v is not finite", v.isFinite())
                        assertTrue("edge probability $v is outside [0, 1]", v in 0f..1f)
                        low = minOf(low, v)
                        high = maxOf(high, v)
                    }
                    Log.i(tag, "TEED 64x64 ran: probability range $low..$high")
                    assertTrue("a checkerboard produced no edge response", high > low)
                }
            }
        }
    }

    @Test
    fun theReducedRuntimeLoads() {
        OrtEnvironment.getEnvironment()
        val providers = OrtEnvironment.getAvailableProviders()
        Log.i(tag, "providers: $providers")
        assertTrue(OrtProvider.CPU in providers)
    }

    @Test
    fun teedRunsOnASixtyFourPixelSquare() {
        val model = teedBytes()
        assumeTrue("$assetPath is not packed into the test APK", model != null)
        runTeed(OrtEnvironment.getEnvironment(), model!!)
    }

    @Test
    fun sherpaAndTheReducedRuntimeShareOneProcess() {
        val model = teedBytes()
        assumeTrue("$assetPath is not packed into the test APK", model != null)
        val sherpa = runCatching { System.loadLibrary("sherpa-onnx-jni") }
        Log.i(tag, "sherpa-onnx-jni load: ${sherpa.exceptionOrNull() ?: "loaded"}")
        assumeTrue("sherpa-onnx-jni has no build for this ABI", sherpa.isSuccess)
        runTeed(OrtEnvironment.getEnvironment(), model!!)
        System.loadLibrary("sherpa-onnx-jni")
    }

    @Test
    fun teedEdgeModelRunsThroughCoreModels() {
        val model = teedBytes()
        assumeTrue("$assetPath is not packed into the test APK", model != null)
        val width = 96
        val height = 80
        val gray = GrayF(width, height, FloatArray(width * height) { i -> if (((i % width) / 8 + (i / width) / 8) % 2 == 0) 0.9f else 0.1f })
        OrtRunner.teed(model!!, threads = 2).use { runner ->
            val edges = TeedEdgeModel(runner).infer(gray)
            assertEquals(width, edges.width)
            assertEquals(height, edges.height)
            var low = Float.MAX_VALUE
            var high = -Float.MAX_VALUE
            for (v in edges.data) {
                assertTrue("edge value $v is not finite", v.isFinite())
                assertTrue("edge value $v is outside [0, 1]", v >= -1e-4f && v <= 1f + 1e-4f)
                low = minOf(low, v)
                high = maxOf(high, v)
            }
            Log.i(tag, "TeedEdgeModel ${width}x$height through core-models: range $low..$high")
            assertTrue("a checkerboard produced no edge response", high > low)
        }
    }

    @Test
    fun theLearnedEdgesReachThePipeline() {
        val model = teedBytes()
        assumeTrue("$assetPath is not packed into the test APK", model != null)
        LearnedEdges.load(model!!)
        try {
            val width = 160
            val height = 120
            val src = RgbaImage(width, height, IntArray(width * height) { i ->
                if (((i % width) / 16 + (i / width) / 16) % 2 == 0) 0xffe6e6e6.toInt() else 0xff191919.toInt()
            })
            val base = TraceParams()
            val params = base.copy(edge = base.edge.copy(engine = EdgeEngine.MODEL, modelId = LearnedSpec.EDGE_MODEL_ID))
            assertTrue(LearnedEdges.prepare(LearnedEdges.wanted(params.edge)) {})
            val result = Pipeline.run(src, params, classify = false)
            Log.i(tag, "pipeline with learned edges: ${result.notes}")
            assertTrue(
                "the pipeline did not use the learned edges: ${result.notes}",
                result.notes.any { it.contains("Edges came from the \"${LearnedSpec.EDGE_LABEL}\" model") },
            )
        } finally {
            LearnedEdges.unload()
        }
    }
}
