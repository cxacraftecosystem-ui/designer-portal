package com.offlinetracer.export

import kotlin.math.ceil
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class EpsWriterTest {

    private fun text(bytes: ByteArray) = String(bytes, Charsets.US_ASCII)

    private fun variants(): List<Pair<String, ByteArray>> = listOf(
        "unscaled" to Exporter.export(Fixtures.document(), null, ExportOptions(ExportFormat.EPS)),
        "scaled" to Exporter.export(Fixtures.document(), null, ExportOptions(ExportFormat.EPS, mmPerPx = 0.25)),
        "bare" to Exporter.export(Fixtures.emptyDocument(), null, ExportOptions(ExportFormat.EPS, includeMetadata = false)),
    )

    @Test
    fun theDscHeaderComesFirstAndCloses() {
        for ((name, bytes) in variants()) {
            assertTrue(bytes.all { it in 0..127 }, "$name is seven-bit")
            val lines = text(bytes).trimEnd('\n').split("\n")
            assertEquals("%!PS-Adobe-3.0 EPSF-3.0", lines[0], name)
            val end = lines.indexOf("%%EndComments")
            assertTrue(end > 0, name)
            for (line in lines.subList(1, end)) assertTrue(line.startsWith("%%"), "$name header line $line")
            for (key in listOf("%%BoundingBox: ", "%%HiResBoundingBox: ", "%%LanguageLevel: ", "%%Pages: 1")) {
                assertEquals(1, lines.subList(1, end).count { it.startsWith(key) }, "$name $key")
            }
            assertTrue(lines.indexOf("%%BeginProlog") > end, name)
            assertTrue(lines.indexOf("%%EndProlog") > lines.indexOf("%%BeginProlog"), name)
            assertTrue(lines.indexOf("%%Page: 1 1") > lines.indexOf("%%EndProlog"), name)
            assertEquals("%%EOF", lines.last(), name)
            assertEquals(lines.count { it == "gsave" }, lines.count { it == "grestore" }, name)
        }
    }

    @Test
    fun theBoundingBoxEnclosesTheHiResBox() {
        for ((name, bytes) in variants()) {
            val eps = text(bytes)
            val box = Regex("%%BoundingBox: (\\S+) (\\S+) (\\S+) (\\S+)\n").find(eps)!!.groupValues.drop(1)
            val hi = Regex("%%HiResBoundingBox: (\\S+) (\\S+) (\\S+) (\\S+)\n").find(eps)!!.groupValues.drop(1)
            for (v in box) assertTrue(Regex("-?\\d+").matches(v), "$name integer box $v")
            assertEquals(listOf("0", "0"), box.take(2), name)
            assertEquals(ceil(hi[2].toDouble()).toLong().toString(), box[2], name)
            assertEquals(ceil(hi[3].toDouble()).toLong().toString(), box[3], name)
        }
        assertTrue(text(variants()[0].second).contains("%%BoundingBox: 0 0 100 50\n%%HiResBoundingBox: 0 0 100 50\n"))
    }

    @Test
    fun theMatrixIsAnArrayForConcat() {
        for ((name, bytes) in variants()) {
            val concat = text(bytes).split("\n").filter { it.endsWith(" concat") }
            assertEquals(1, concat.size, name)
            assertTrue(Regex("\\[\\S+ 0 0 \\S+ 0 \\S+] concat").matches(concat[0]), "$name ${concat[0]}")
        }
        assertTrue(text(variants()[0].second).contains("\n[1 0 0 -1 0 50] concat\n"))
    }

    @Test
    fun everyColourChannelIsOneByteBetweenZeroAndOne() {
        for ((name, bytes) in variants()) {
            for (m in Regex("(\\S+) (\\S+) (\\S+) setrgbcolor").findAll(text(bytes))) {
                for (i in 1..3) assertTrue(m.groupValues[i].toDouble() in 0.0..1.0, "$name ${m.value}")
            }
        }
        assertTrue(text(variants()[0].second).contains("\n0 0 0 setrgbcolor\n"))
    }

    @Test
    fun exportIsByteReproducible() {
        val a = Exporter.export(Fixtures.document(), null, ExportOptions(ExportFormat.EPS))
        val b = Exporter.export(Fixtures.document(), null, ExportOptions(ExportFormat.EPS))
        assertContentEquals(a, b)
    }
}
