package com.designprototype.workshop.perf

import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

object Report {
    const val TAG = "PERFBENCH"

    fun arg(name: String, fallback: String = ""): String =
        InstrumentationRegistry.getArguments().getString(name)?.takeIf { it.isNotBlank() } ?: fallback

    val target: String get() = arg("perfTarget", "com.designprototype.workshop")
    val device: String get() = arg("perfDevice", "phone")
    val variant: String get() = arg("perfVariant", "benchmark")

    fun write(name: String, body: JSONObject) {
        body.put("device", device)
        body.put("variant", variant)
        val context = InstrumentationRegistry.getInstrumentation().context
        val dir = File(context.getExternalFilesDir(null), "perf").apply { mkdirs() }
        File(dir, "$name-$device-$variant.json").writeText(body.toString(2))
        val flat = body.toString()
        var start = 0
        var part = 0
        while (start < flat.length) {
            val end = minOf(flat.length, start + 3000)
            Log.i(TAG, "$name-$device-$variant#$part ${flat.substring(start, end)}")
            start = end
            part++
        }
    }

    fun stats(values: List<Double>): JSONObject {
        val out = JSONObject()
        if (values.isEmpty()) return out.put("n", 0)
        val sorted = values.sorted()
        fun pct(p: Double): Double = sorted[((sorted.size - 1) * p).toInt().coerceIn(0, sorted.size - 1)]
        out.put("n", sorted.size)
        out.put("first", values.first())
        out.put("min", sorted.first())
        out.put("p50", pct(0.5))
        out.put("p90", pct(0.9))
        out.put("max", sorted.last())
        out.put("mean", sorted.average())
        out.put("all", JSONArray(values))
        return out
    }

    fun ms(startNanos: Long): Double = (System.nanoTime() - startNanos) / 1_000_000.0
}
