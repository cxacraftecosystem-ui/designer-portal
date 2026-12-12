package com.designprototype.workshop.perf

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineOmnilingualAsrCtcModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.WaveReader
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class AsrTimings {
    @Test
    fun asr() {
        val dir = File(Report.arg("perfAsrDir", "/data/local/tmp/dwasr"))
        val out = JSONObject()
        val runs = JSONArray()
        val errors = JSONArray()
        val wavs = File(dir, "wav").listFiles { f -> f.name.endsWith(".wav") }?.sortedBy { it.name }.orEmpty().take(6)
        for (threads in listOf(2, 4)) {
            runCatching {
                val config = OfflineRecognizerConfig(
                    featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80),
                    modelConfig = OfflineModelConfig(
                        omnilingual = OfflineOmnilingualAsrCtcModelConfig(
                            model = File(dir, "model.int8.onnx").absolutePath,
                        ),
                        tokens = File(dir, "tokens.txt").absolutePath,
                        numThreads = threads,
                        debug = false,
                    ),
                )
                val t0 = System.nanoTime()
                val recognizer = OfflineRecognizer(config = config)
                val loadMs = Report.ms(t0)
                val decodes = JSONArray()
                var audioMs = 0.0
                var decodeMs = 0.0
                for (wav in wavs) {
                    val wave = WaveReader.readWave(wav.absolutePath)
                    val duration = if (wave.sampleRate > 0) wave.samples.size * 1000.0 / wave.sampleRate else 0.0
                    val t1 = System.nanoTime()
                    val stream = recognizer.createStream()
                    stream.acceptWaveform(wave.samples, wave.sampleRate)
                    recognizer.decode(stream)
                    recognizer.getResult(stream)
                    val d = Report.ms(t1)
                    stream.release()
                    audioMs += duration
                    decodeMs += d
                    decodes.put(JSONObject().put("wav", wav.name).put("audioMs", duration).put("decodeMs", d).put("rtf", if (duration > 0) d / duration else -1.0))
                }
                recognizer.release()
                runs.put(JSONObject().put("threads", threads).put("loadMs", loadMs).put("audioMs", audioMs).put("decodeMs", decodeMs)
                    .put("rtf", if (audioMs > 0) decodeMs / audioMs else -1.0).put("decodes", decodes))
            }.onFailure { errors.put("threads=$threads: ${it.javaClass.simpleName}: ${it.message}") }
        }
        out.put("modelBytes", File(dir, "model.int8.onnx").length()).put("runs", runs).put("errors", errors)
        Report.write("asr", out)
    }
}
