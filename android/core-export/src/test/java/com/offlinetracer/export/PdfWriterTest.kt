package com.offlinetracer.export

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PdfWriterTest {

    private fun text(bytes: ByteArray) = String(bytes, Charsets.ISO_8859_1)

    private fun variants(): List<Pair<String, ByteArray>> = listOf(
        "unscaled" to Exporter.export(Fixtures.document(), null, ExportOptions(ExportFormat.PDF)),
        "scaled" to Exporter.export(Fixtures.document(), null, ExportOptions(ExportFormat.PDF, mmPerPx = 0.25)),
        "bare" to Exporter.export(Fixtures.emptyDocument(), null, ExportOptions(ExportFormat.PDF, includeMetadata = false)),
    )

    @Test
    fun everyXrefEntryIsTwentyBytesAndPointsAtItsObject() {
        for ((name, bytes) in variants()) {
            val pdf = text(bytes)
            assertTrue(pdf.startsWith("%PDF-1.4\n"), name)
            assertTrue(pdf.endsWith("%%EOF\n"), name)
            val startxref = Regex("startxref\n(\\d+)\n%%EOF\n$").find(pdf)!!.groupValues[1].toInt()
            assertTrue(pdf.startsWith("xref\n", startxref), "$name startxref")
            val header = Regex("xref\n0 (\\d+)\n").find(pdf, startxref)!!
            val count = header.groupValues[1].toInt()
            val table = header.range.last + 1
            assertEquals("0000000000 65535 f \n", pdf.substring(table, table + 20), name)
            for (n in 1 until count) {
                val entry = pdf.substring(table + 20 * n, table + 20 * n + 20)
                assertTrue(Regex("\\d{10} 00000 n \n").matches(entry), "$name entry $n: $entry")
                val offset = entry.substring(0, 10).toInt()
                assertTrue(pdf.startsWith("$n 0 obj\n", offset), "$name object $n at $offset")
            }
            assertTrue(pdf.startsWith("trailer\n<< /Size $count /Root 1 0 R", table + 20 * count), name)
        }
    }

    @Test
    fun theStreamLengthCountsTheContentBytes() {
        for ((name, bytes) in variants()) {
            val pdf = text(bytes)
            val m = Regex("<< /Length (\\d+) >>\nstream\n").find(pdf)!!
            val start = m.range.last + 1
            val length = m.groupValues[1].toInt()
            assertTrue(pdf.startsWith("\nendstream", start + length), name)
        }
    }

    @Test
    fun everyColourChannelIsOneByteBetweenZeroAndOne() {
        for ((name, bytes) in variants()) {
            for (m in Regex("(\\S+) (\\S+) (\\S+) (rg|RG)\n").findAll(text(bytes))) {
                for (i in 1..3) {
                    val v = m.groupValues[i].toDouble()
                    assertTrue(v in 0.0..1.0, "$name ${m.value}")
                }
            }
        }
        val pdf = text(variants()[0].second)
        assertTrue(pdf.contains("\n0 0 0 RG\n"), pdf)
        assertTrue(pdf.contains("\n0.8 0.2 0.133 rg\n"), pdf)
    }

    @Test
    fun theUnscaledPageIsOnePointAPixelAndFlipsY() {
        val pdf = text(variants()[0].second)
        assertTrue(pdf.contains("/MediaBox [0 0 100 50]"), pdf)
        assertTrue(pdf.contains("stream\nq\n1 0 0 -1 0 50 cm\n"), pdf)
        assertTrue(pdf.contains("/Info "), pdf)
        assertFalse(text(variants()[2].second).contains("/Info "))
    }

    @Test
    fun exportIsByteReproducible() {
        val a = Exporter.export(Fixtures.document(), null, ExportOptions(ExportFormat.PDF))
        val b = Exporter.export(Fixtures.document(), null, ExportOptions(ExportFormat.PDF))
        assertContentEquals(a, b)
    }
}
