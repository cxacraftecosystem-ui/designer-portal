package com.offlinetracer.pipeline

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

class PresetsGoldenTest {

    private val json = Json { encodeDefaults = true }

    private val golden: JsonObject by lazy {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        repeat(MAX_WALK_UP) {
            val candidate = File(dir, "trace-engine/presets.golden.json")
            if (candidate.isFile) return@lazy Json.parseToJsonElement(candidate.readText()).jsonObject
            dir = dir?.parentFile
        }
        fail("trace-engine/presets.golden.json was not found above ${System.getProperty("user.dir")}")
    }

    private fun flatten(e: JsonElement, prefix: String, out: MutableMap<String, Any?>) {
        when (e) {
            is JsonObject -> e.keys.sorted().forEach {
                flatten(e.getValue(it), if (prefix.isEmpty()) it else "$prefix.$it", out)
            }
            is JsonArray -> out[prefix] = e.joinToString(",") { it.jsonPrimitive.content }
            JsonNull -> out[prefix] = null
            is JsonPrimitive -> out[prefix] = when {
                e.isString -> e.content
                e.booleanOrNull != null -> e.booleanOrNull
                prefix.endsWith("strokeColor") || prefix.endsWith("background") ->
                    (e.content.toDouble().toLong() and 0xFFFFFFFFL).toDouble()
                else -> e.doubleOrNull
            }
        }
    }

    private fun flat(p: TraceParams): Map<String, Any?> =
        LinkedHashMap<String, Any?>().also { flatten(json.encodeToJsonElement(TraceParams.serializer(), p), "", it) }

    private fun flatGolden(e: JsonElement): Map<String, Any?> =
        LinkedHashMap<String, Any?>().also { flatten(e, "", it) }

    private fun same(a: Any?, b: Any?): Boolean = when {
        a is Double && b is Double -> abs(a - b) <= 1e-5 * max(1.0, abs(b))
        else -> a == b
    }

    private fun compare(where: String, actual: Map<String, Any?>, expected: Map<String, Any?>, out: MutableList<String>) {
        for (key in (actual.keys + expected.keys).toSortedSet()) {
            val a = actual[key]
            val b = expected[key]
            if (key !in actual) out.add("$where.$key: missing in Kotlin, web has $b")
            else if (key !in expected) out.add("$where.$key: missing on the web, Kotlin has $a")
            else if (!same(a, b)) out.add("$where.$key: Kotlin $a, web $b")
        }
    }

    private fun withEveryNumber(e: JsonElement, n: Long): JsonElement = when (e) {
        is JsonObject -> JsonObject(e.mapValues { withEveryNumber(it.value, n) })
        is JsonPrimitive -> if (!e.isString && e.booleanOrNull == null && e.doubleOrNull != null) JsonPrimitive(n) else e
        else -> e
    }

    private fun extreme(n: Long): TraceParams {
        val tree = withEveryNumber(json.encodeToJsonElement(TraceParams.serializer(), TraceParams()), n)
        return json.decodeFromJsonElement(TraceParams.serializer(), tree).sanitized()
    }

    private fun strings(key: String): List<String> = golden.getValue(key).jsonArray.map { it.jsonPrimitive.content }

    @Test
    fun theEnumsAreTheWebsEnumsInTheSameOrder() {
        val enums = golden.getValue("enums").jsonObject
        fun names(k: String) = enums.getValue(k).jsonArray.map { it.jsonPrimitive.content }
        assertEquals(names("AutoMode"), AutoMode.entries.map { it.name })
        assertEquals(names("DenoiseMode"), DenoiseMode.entries.map { it.name })
        assertEquals(names("EdgeEngine"), EdgeEngine.entries.map { it.name })
        assertEquals(names("LightingMode"), LightingMode.entries.map { it.name })
        assertEquals(names("MatteMode"), MatteMode.entries.map { it.name })
        assertEquals(names("ThinningMode"), ThinningMode.entries.map { it.name })
        assertEquals(names("VectorModeParam"), VectorModeParam.entries.map { it.name })
        assertEquals(names("ColourCount"), ColourCount.entries.map { it.name })
    }

    @Test
    fun theLimitsAndKnobsAreTheWebsLimitsAndKnobs() {
        val mine = mapOf<String, Any?>(
            "AUTO_THRESHOLD" to EdgeParams.AUTO_THRESHOLD.toDouble(),
            "DEFAULT_AUTO_MODE" to AutoParams().mode.name,
            "DEFAULT_STYLE_ID" to Limits.DEFAULT_STYLE_ID,
            "MAX_ANGLE" to Limits.MAX_ANGLE.toDouble(),
            "MAX_AREA" to Limits.MAX_AREA.toDouble(),
            "MAX_LENGTH" to Limits.MAX_LENGTH.toDouble(),
            "MAX_RADIUS" to Limits.MAX_RADIUS.toDouble(),
            "MAX_SIGMA" to Limits.MAX_SIGMA.toDouble(),
            "MAX_WORKING_EDGE" to Limits.MAX_WORKING_EDGE.toDouble(),
            "MIN_SIGMA" to Limits.MIN_SIGMA.toDouble(),
            "MIN_WORKING_EDGE" to Limits.MIN_WORKING_EDGE.toDouble(),
            "XDOG_EPSILON_DEFAULT" to Limits.XDOG_EPSILON.toDouble(),
        )
        val out = ArrayList<String>()
        compare("limits", mine, flatGolden(golden.getValue("limits")), out)
        assertTrue(out.isEmpty(), out.joinToString("\n"))
        assertEquals(strings("knobs"), Knobs.ALL)
    }

    @Test
    fun theDefaultsAndEveryRangeAreTheWebs() {
        val out = ArrayList<String>()
        compare("defaults", flat(TraceParams()), flatGolden(golden.getValue("defaults")), out)
        compare("low", flat(extreme(-1_000_000_000L)), flatGolden(golden.getValue("low")), out)
        compare("high", flat(extreme(1_000_000_000L)), flatGolden(golden.getValue("high")), out)
        assertTrue(out.isEmpty(), out.joinToString("\n"))
    }

    @Test
    fun theTwentyStylesAreTheWebsStyles() {
        val expected = golden.getValue("styles").jsonArray.map { it.jsonObject }
        assertEquals(expected.map { it.getValue("id").jsonPrimitive.content }, Styles.ALL.map { it.id })
        assertEquals(strings("styleGroups"), Styles.groups())
        val out = ArrayList<String>()
        for ((style, row) in Styles.ALL.zip(expected)) {
            for (field in listOf("name", "group", "description")) {
                val mine = when (field) {
                    "name" -> style.name
                    "group" -> style.group
                    else -> style.description
                }
                val theirs = row.getValue(field).jsonPrimitive.content
                if (mine != theirs) out.add("${style.id}.$field: Kotlin \"$mine\", web \"$theirs\"")
            }
            compare(style.id, flat(style.params), flatGolden(row.getValue("params")), out)
        }
        assertTrue(out.isEmpty(), out.joinToString("\n"))
    }

    @Test
    fun theTwelveSubjectsAreTheWebsSubjects() {
        val expected = golden.getValue("subjects").jsonArray.map { it.jsonObject }
        assertEquals(expected.map { it.getValue("id").jsonPrimitive.content }, Subjects.ALL.map { it.id })
        val base = Styles.byId(golden.getValue("subjectBaseStyle").jsonPrimitive.content)!!.params
        val out = ArrayList<String>()
        for ((subject, row) in Subjects.ALL.zip(expected)) {
            if (subject.name != row.getValue("name").jsonPrimitive.content) out.add("${subject.id}.name")
            if (subject.hint != row.getValue("hint").jsonPrimitive.content) out.add("${subject.id}.hint")
            compare("${subject.id}@defaults", flat(subject.adjust(TraceParams())), flatGolden(row.getValue("onDefaults")), out)
            compare("${subject.id}@base", flat(subject.adjust(base)), flatGolden(row.getValue("onBase")), out)
        }
        assertTrue(out.isEmpty(), out.joinToString("\n"))
    }

    @Test
    fun aSubjectIsIdempotentAndTheRetiredCarvingIdResolvesToNothing() {
        val start = Styles.byId("woodcut")!!.params
        for (s in Subjects.ALL) {
            val once = s.adjust(start)
            assertEquals(once, s.adjust(once), s.id)
            assertEquals(start.styleId, once.styleId, s.id)
        }
        assertNull(Subjects.byId("carving"))
        assertEquals("Metalwork", Subjects.byId("  metalwork ")?.name)
    }

    @Test
    fun noSubjectChangesWhatTheStyleIsOrABackgroundModeAlreadyChosen() {
        for (styleId in listOf("clean-line", "silhouette", "technical-drawing")) {
            val style = Styles.byId(styleId)!!.params
            val start = style.copy(matte = style.matte.copy(mode = MatteMode.SALIENCY)).sanitized()
            for (s in Subjects.ALL) {
                val after = s.adjust(start)
                val where = "${s.id} on $styleId"
                assertEquals(start.edge.engine, after.edge.engine, where)
                assertEquals(start.output.vectorMode, after.output.vectorMode, where)
                assertEquals(start.output.fillClosed, after.output.fillClosed, where)
                assertEquals(start.styleId, after.styleId, where)
                assertEquals(start.auto, after.auto, where)
                assertEquals(MatteMode.SALIENCY, after.matte.mode, where)
            }
        }
    }

    private companion object {
        const val MAX_WALK_UP = 6
    }
}
