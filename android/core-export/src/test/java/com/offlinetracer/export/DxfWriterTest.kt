package com.offlinetracer.export

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DxfWriterTest {

    private fun pairs(bytes: ByteArray): List<Pair<Int, String>> {
        val text = String(bytes, Charsets.US_ASCII)
        assertTrue(text.endsWith("\r\n"))
        val lines = text.removeSuffix("\r\n").split("\r\n")
        assertEquals(0, lines.size % 2, "a group code without a value")
        return lines.chunked(2).map { (code, value) ->
            assertTrue(Regex("\\d{1,4}").matches(code), "group code $code")
            code.toInt() to value
        }
    }

    private fun variants(): List<Pair<String, ByteArray>> = listOf(
        "unscaled" to Exporter.export(Fixtures.document(), null, ExportOptions(ExportFormat.DXF)),
        "scaled" to Exporter.export(Fixtures.document(), null, ExportOptions(ExportFormat.DXF, mmPerPx = 0.25)),
        "empty" to Exporter.export(Fixtures.emptyDocument(), null, ExportOptions(ExportFormat.DXF)),
    )

    @Test
    fun sectionsTablesAndPolylinesAreBalanced() {
        for ((name, bytes) in variants()) {
            val p = pairs(bytes)
            assertEquals(0 to "EOF", p.last(), name)
            val sections = ArrayList<String>()
            var open: String? = null
            var table: String? = null
            var polyline = false
            for (i in p.indices) {
                val (code, value) = p[i]
                if (code != 0) continue
                when (value) {
                    "SECTION" -> {
                        assertNull(open, "$name nested section")
                        assertEquals(2, p[i + 1].first, name)
                        open = p[i + 1].second
                        sections.add(open)
                    }
                    "ENDSEC" -> {
                        assertTrue(open != null && table == null && !polyline, "$name ENDSEC")
                        open = null
                    }
                    "TABLE" -> {
                        assertEquals("TABLES", open, name)
                        table = p[i + 1].second
                    }
                    "ENDTAB" -> table = null
                    "POLYLINE" -> polyline = true
                    "VERTEX" -> assertTrue(polyline, "$name stray VERTEX")
                    "SEQEND" -> polyline = false
                }
            }
            assertNull(open, name)
            assertEquals(listOf("HEADER", "TABLES", "ENTITIES"), sections, name)
        }
    }

    @Test
    fun everyLinetypeALayerNamesIsDefined() {
        for ((name, bytes) in variants()) {
            val p = pairs(bytes)
            val defined = HashSet<String>()
            val used = HashSet<String>()
            for (i in p.indices) {
                if (p[i] == (0 to "LTYPE")) defined.add(p[i + 1].second)
                if (p[i] == (0 to "LAYER")) {
                    var j = i + 1
                    while (p[j].first != 0) {
                        if (p[j].first == 6) used.add(p[j].second)
                        j++
                    }
                }
            }
            assertTrue(used.isNotEmpty(), name)
            assertTrue(defined.containsAll(used), "$name uses $used, defines $defined")
        }
    }

    @Test
    fun unitsAreMillimetresOnlyUnderAScale() {
        val unscaled = pairs(variants()[0].second)
        assertTrue(unscaled.none { it == (9 to "\$INSUNITS") })
        val at = unscaled.indexOf(9 to "\$EXTMAX")
        assertEquals(listOf(10 to "100.000000", 20 to "50.000000"), unscaled.subList(at + 1, at + 3))
        val scaled = pairs(variants()[1].second)
        val units = scaled.indexOf(9 to "\$INSUNITS")
        assertEquals(70 to "4", scaled[units + 1])
        val max = scaled.indexOf(9 to "\$EXTMAX")
        assertEquals(listOf(10 to "25.000000", 20 to "12.500000"), scaled.subList(max + 1, max + 3))
    }

    @Test
    fun exportIsByteReproducible() {
        val a = Exporter.export(Fixtures.document(), null, ExportOptions(ExportFormat.DXF))
        val b = Exporter.export(Fixtures.document(), null, ExportOptions(ExportFormat.DXF))
        assertContentEquals(a, b)
    }
}
