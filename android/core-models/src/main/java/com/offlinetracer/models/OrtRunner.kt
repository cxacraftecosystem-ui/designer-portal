package com.offlinetracer.models

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer

class OrtRunner(
    model: ByteArray,
    private val inputName: String,
    private val outputName: String,
    threads: Int = 0,
) : TensorRunner, AutoCloseable {

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()

    private val session: OrtSession = OrtSession.SessionOptions().use { options ->
        options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
        if (threads > 0) options.setIntraOpNumThreads(threads)
        env.createSession(model, options)
    }

    @Synchronized
    override fun run(input: FloatArray, channels: Int, height: Int, width: Int): FloatArray {
        val shape = longArrayOf(1, channels.toLong(), height.toLong(), width.toLong())
        OnnxTensor.createTensor(env, FloatBuffer.wrap(input), shape).use { tensor ->
            session.run(mapOf(inputName to tensor)).use { result ->
                val value = result.get(outputName).orElseThrow { IllegalStateException("the model produced no $outputName output") }
                val buffer = (value as OnnxTensor).floatBuffer
                val out = FloatArray(buffer.remaining())
                buffer.get(out)
                return out
            }
        }
    }

    override fun close() {
        session.close()
    }

    companion object {
        const val TEED_INPUT = "image_bgr"
        const val TEED_OUTPUT = "edge_probability"
        const val NAFNET_INPUT = "image_rgb"
        const val NAFNET_OUTPUT = "denoised_rgb"

        fun teed(model: ByteArray, threads: Int = 0): OrtRunner = OrtRunner(model, TEED_INPUT, TEED_OUTPUT, threads)

        fun nafnet(model: ByteArray, threads: Int = 0): OrtRunner = OrtRunner(model, NAFNET_INPUT, NAFNET_OUTPUT, threads)
    }
}
