package com.designprototype.workshop.perf

import androidx.test.ext.junit.runners.AndroidJUnit4
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class NetworkTimings {

    private class Marks : EventListener() {
        var start = 0L
        var headersSent = 0L
        var firstByte = 0L
        var end = 0L
        var bytes = 0L
        override fun callStart(call: Call) { start = System.nanoTime() }
        override fun requestHeadersEnd(call: Call, request: Request) { headersSent = System.nanoTime() }
        override fun responseHeadersStart(call: Call) { firstByte = System.nanoTime() }
        override fun responseBodyEnd(call: Call, byteCount: Long) { bytes = byteCount }
        override fun callEnd(call: Call) { end = System.nanoTime() }
    }

    @Test
    fun network() {
        val base = Report.arg("perfApi", "http://127.0.0.1:8000/api/")
        val token = Report.arg("perfToken")
        val runs = Report.arg("perfNetworkRuns", "6").toInt()
        val marks = ArrayList<Marks>()
        val client = OkHttpClient.Builder()
            .eventListenerFactory { Marks().also { marks += it } }
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
        fun get(path: String): Pair<String, Marks?> {
            val req = Request.Builder().url(base + path).header("Authorization", "Bearer $token").build()
            val body = client.newCall(req).execute().use { "${it.code}|" + it.body.string() }
            return body to marks.lastOrNull()
        }
        val first = runCatching { get("artisans?page=1&pageSize=100").first }.getOrDefault("")
        val id = Regex("\"id\"[ ]*:[ ]*\"([^\"]+)\"").find(first)?.groupValues?.get(1) ?: "missing"
        val paths = listOf(
            "me",
            "artisans?page=1&pageSize=100",
            "artisans/$id",
            "search?q=Meera",
            "search/unified?q=Meera&limit=5",
            "data/tree",
            "questionnaire/sessions",
            "design-workshops",
            "app/release/latest",
        )
        val rows = JSONArray()
        for (path in paths) {
            val total = ArrayList<Double>()
            val ttfb = ArrayList<Double>()
            val body = ArrayList<Double>()
            var status = ""
            var bytes = 0L
            for (i in 0 until runs) {
                runCatching {
                    val (text, m) = get(path)
                    status = text.substringBefore('|')
                    if (m != null) {
                        total += (m.end - m.start) / 1e6
                        ttfb += (m.firstByte - m.headersSent) / 1e6
                        body += (m.end - m.firstByte) / 1e6
                        bytes = m.bytes
                    }
                }.onFailure { status = "error ${it.javaClass.simpleName}" }
            }
            rows.put(JSONObject().put("path", path).put("status", status).put("bytes", bytes)
                .put("totalMs", Report.stats(total)).put("serverWaitMs", Report.stats(ttfb)).put("bodyMs", Report.stats(body)))
        }
        Report.write("network", JSONObject().put("base", base).put("calls", rows))
    }
}
