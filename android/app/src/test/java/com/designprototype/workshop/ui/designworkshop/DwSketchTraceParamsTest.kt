package com.designprototype.workshop.ui.designworkshop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.floor

class DwSketchTraceParamsTest {

    private fun repoFile(path: String): String {
        val file = File("../../$path")
        assertTrue(
            "expected $path at ${file.absolutePath}. This test pins the handset's controls against the " +
                "shared spec; if the tree moved, fix the path rather than delete the assertion.",
            file.exists(),
        )
        return file.readText(Charsets.UTF_8)
    }

    private val spec: JsonObject by lazy {
        Json.parseToJsonElement(repoFile("trace-engine/spec.json")).jsonObject
    }

    private val specFields: List<JsonObject> by lazy {
        spec.getValue("fields").jsonArray.map { it.jsonObject }
    }

    private val surfaced: List<JsonObject> by lazy {
        specFields.filter { it.getValue("control").jsonPrimitive.content != "none" }
    }

    private fun specEntry(key: String): JsonObject =
        surfaced.first { it.getValue("key").jsonPrimitive.content == key }

    private fun JsonObject.text(name: String): String? = this[name]?.jsonPrimitive?.contentOrNull

    private fun JsonObject.number(name: String): Double? = this[name]?.jsonPrimitive?.doubleOrNull

    private fun ts(value: Double): String =
        if (value == floor(value) && abs(value) < 1e9) value.toLong().toString() else value.toString()

    @Test
    fun `the handset draws every setting the spec surfaces and nothing else`() {
        val androidKeys = DW_TRACE_CONTROLS.map { it.key }
        assertEquals(
            "two controls in DW_TRACE_CONTROLS share a key",
            androidKeys.size,
            androidKeys.toSet().size,
        )
        assertEquals(
            "DW_TRACE_PARAM_COUNT must come from the table",
            androidKeys.size,
            DW_TRACE_PARAM_COUNT,
        )
        assertEquals(
            "the handset must draw exactly the settings the spec surfaces; a setting on one client " +
                "only is one whose value the other cannot reproduce",
            surfaced.map { it.getValue("key").jsonPrimitive.content }.toSet(),
            androidKeys.toSet(),
        )
        specFields
            .filter { it.getValue("control").jsonPrimitive.content == "none" }
            .forEach { assertTrue(it.text("hiddenReason").orEmpty().length > 20) }
    }

    @Test
    fun `every label and hint is the spec's own, character for character`() {
        DW_TRACE_CONTROLS.forEach { control ->
            val entry = specEntry(control.key)
            assertEquals("the label for `${control.key}` has drifted", entry.text("label"), control.label)
            assertEquals("the hint for `${control.key}` has drifted", entry.text("help"), control.hint)
            assertEquals("the group for `${control.key}` has drifted", entry.text("uiGroup"), control.group)
        }
    }

    @Test
    fun `every slider bound is the spec's own`() {
        DW_TRACE_SLIDERS.forEach { slider ->
            val entry = specEntry(slider.key)
            assertEquals("`${slider.key}`'s min has drifted", entry.number("uiMin"), slider.min)
            assertEquals("`${slider.key}`'s max has drifted", entry.number("uiMax"), slider.max)
            assertEquals("`${slider.key}`'s step has drifted", entry.number("step"), slider.step)
            assertTrue(ts(slider.min).isNotEmpty())
        }
    }

    @Test
    fun `the trace resolution options sit inside the spec's own slider range`() {
        val entry = specEntry("preprocess.workingLongEdge")
        val low = entry.number("uiMin")!!
        val high = entry.number("uiMax")!!
        DW_TRACE_RESOLUTION.forEach { option ->
            assertTrue(
                "the “${option.label}” resolution (${option.value}) is outside the $low..$high the " +
                    "portal offers, so one client would accept a trace the other refuses",
                option.value in low..high,
            )
            assertTrue(
                "the “${option.label}” resolution must state its cost in the row; a designer cannot " +
                    "discover a two-minute setting by trying it",
                option.note.length > 30,
            )
        }
        assertEquals("Fast, Standard and Detailed — three, not a slider", 3, DW_TRACE_RESOLUTION.size)
    }

    @Test
    fun `every choice offers exactly the spec's selectable options`() {
        DW_TRACE_CHOICES.forEach { choice ->
            val entry = specEntry(choice.key)
            val enumName = entry.text("enum")!!
            val expected = spec.getValue("enums").jsonObject.getValue(enumName).jsonArray
                .map { it.jsonObject }
                .filter { it["selectable"]?.jsonPrimitive?.booleanOrNull != false }
                .map { it.text("value")!! to it.text("label")!! }
            assertEquals(
                "`${choice.key}`'s options have drifted",
                expected,
                choice.options.map { it.value to it.label },
            )
        }
    }

    @Test
    fun `the primary surface is the spec's primary tier, with its handset overrides`() {
        val expected = surfaced
            .filter { (it.text("androidTier") ?: it.text("tier")) == "primary" }
            .map { it.text("key")!! }
        assertEquals(expected.sorted(), DW_TRACE_PRIMARY_KEYS.sorted())
        assertEquals(
            "DW_TRACE_ADVANCED_COUNT must come from the table rather than from anybody's memory",
            DW_TRACE_CONTROLS.count { it.tier == DwTraceTier.ADVANCED },
            DW_TRACE_ADVANCED_COUNT,
        )
        assertEquals(
            "exactly one control belongs to the export step: the background, which is a property of " +
                "the file rather than of the tracing",
            listOf("output.background"),
            DW_TRACE_CONTROLS.filter { it.tier == DwTraceTier.EXPORT }.map { it.key },
        )
    }

    @Test
    fun `travel and value are inverses on every slider`() {
        DW_TRACE_SLIDERS.forEach { slider ->
            listOf(0f, 0.1f, 0.25f, 0.5f, 0.75f, 0.9f, 1f).forEach { t ->
                val value = slider.valueAt(t)
                assertTrue(
                    "`${slider.key}` produced $value at travel $t, outside ${slider.min}..${slider.max}",
                    value >= slider.min - 1e-9 && value <= slider.max + 1e-9,
                )
                val back = slider.fractionOf(value)
                val stepTravel = if (slider.max > slider.min) {
                    (slider.step / (slider.max - slider.min)).toFloat()
                } else {
                    1f
                }
                assertTrue(
                    "`${slider.key}` is not its own inverse at travel $t: $t -> $value -> $back",
                    abs(back - t) <= maxOf(stepTravel * 4f, 0.02f),
                )
            }
        }
    }

    @Test
    fun `the values the presets use are reachable by a thumb`() {
        val blob = DW_TRACE_SLIDERS.first { it.key == "cleanup.minBlobArea" }
        assertEquals(DwTraceScale.SQUARE, blob.scale)
        assertTrue(
            "minBlobArea 6..64 spans ${blob.fractionOf(64.0) - blob.fractionOf(6.0)} of the track; " +
                "on a linear track it is 0.058, which is 19 dp on a 328 dp handset",
            blob.fractionOf(64.0) - blob.fractionOf(6.0) > 0.15f,
        )

        val path = DW_TRACE_SLIDERS.first { it.key == "output.minPathLength" }
        assertEquals(DwTraceScale.SQUARE, path.scale)
        assertTrue(
            "minPathLength 0..40 holds every preset value and must not be the bottom fifth of travel",
            path.fractionOf(40.0) > 0.35f,
        )

        val phi = DW_TRACE_SLIDERS.first { it.key == "edge.xdogPhi" }
        assertEquals(DwTraceScale.LOG, phi.scale)
        assertTrue("a log scale needs a positive minimum", phi.min > 0.0)
        assertTrue(
            "3 — the value this slider's hint names as soft graphite — sits at ${phi.fractionOf(3.0)} " +
                "of the track, which is under 20 dp from the left edge on a 328 dp handset",
            phi.fractionOf(3.0) > 0.3f,
        )
        val stops = listOf(6.0, 20.0, 40.0, 60.0, 120.0, 200.0).map { phi.fractionOf(it) }
        stops.zipWithNext().forEach { (a, b) ->
            assertTrue(
                "two adjacent xdogPhi values land ${abs(b - a)} of the track apart, which is under " +
                    "the ~8 dp a fingertip can distinguish on a 328 dp track",
                b - a > 0.024f,
            )
        }
    }

    @Test
    fun `snapped values have no binary dust on them`() {
        DW_TRACE_SLIDERS.forEach { slider ->
            (0..40).forEach { i ->
                val value = slider.valueAt(i / 40f)
                val text = dwTraceFormatValue(value, slider.step)
                assertTrue(
                    "`${slider.key}` formatted $value as `$text`, which is not a number a readout " +
                        "should show",
                    text.length <= 8,
                )
                assertNotNull(text.toDoubleOrNull())
            }
        }
    }

    @Test
    fun `integer sliders commit whole numbers`() {
        DW_TRACE_SLIDERS.filter { it.integral }.forEach { slider ->
            (0..20).forEach { i ->
                val committed = slider.patch(slider.valueAt(i / 20f))[slider.key]
                val number = (committed as DwTraceValue.Num).value
                assertEquals(
                    "`${slider.key}` committed $number. `sanitizeTraceParams` truncates toward zero " +
                        "for integer leaves (params.ts:167-172), so a fractional value would come " +
                        "back one below the thumb's position.",
                    floor(number),
                    number,
                    0.0,
                )
            }
        }
    }

    @Test
    fun `every mapped category exists in the bundled registry`() {
        val registry = File("src/main/assets/design-workshop-schema.json")
        assertTrue("the bundled registry is missing", registry.exists())
        val text = registry.readText(Charsets.UTF_8)
        DW_TRACE_SUBJECT_FOR_CATEGORY.keys.forEach { category ->
            assertTrue(
                "`$category` is not a PRODUCT_CATEGORY the bundled registry declares, so seeding the " +
                    "subject from it could never fire",
                text.contains("\"value\": \"$category\"") || text.contains("\"value\":\"$category\""),
            )
        }
        assertEquals("sketch", dwTraceSubjectFor(null))
        assertEquals("sketch", dwTraceSubjectFor(""))
        assertEquals("sketch", dwTraceSubjectFor("APPAREL"))
        assertEquals("jewellery", dwTraceSubjectFor("JEWELLERY"))
        assertEquals("textile", dwTraceSubjectFor(" SAREE "))
        assertEquals("wood-carving", dwTraceSubjectFor("DECORATIVE"))
    }

    private val panelSource: String by lazy {
        val file =
            File("src/main/java/com/designprototype/workshop/ui/designworkshop/DwSketchTracePanel.kt")
        assertTrue(
            "expected the trace panel at ${file.absolutePath}. If the file moved, fix the path — do " +
                "not delete these assertions; they are what stops the disclosure quietly losing its " +
                "accessibility wiring.",
            file.exists(),
        )
        file.readText(Charsets.UTF_8)
    }

    private val webPanel: String by lazy {
        repoFile("frontend/components/sketches/upload/SketchTraceField.tsx")
    }

    private fun everyLeaf(): Map<String, DwTraceValue> = DW_TRACE_CONTROLS.associate { control ->
        control.key to when (control) {
            is DwTraceSlider -> DwTraceValue.Num(control.min)
            is DwTraceToggle -> DwTraceValue.Flag(false)
            is DwTraceChoice -> DwTraceValue.Choice(control.options.first().value)
            is DwTraceNumberChoice -> DwTraceValue.Num(control.options.first().value)
        }
    }

    private fun valuesOf(leaves: Map<String, DwTraceValue> = everyLeaf()): DwTraceValues =
        DwTraceValues(leaves, "{}")

    @Test
    fun `the essential set plus the disclosure's set is the whole table`() {
        val primary = DW_TRACE_CONTROLS.filter { it.tier == DwTraceTier.PRIMARY }.map { it.key }
        val advanced = DW_TRACE_CONTROLS.filter { it.tier == DwTraceTier.ADVANCED }.map { it.key }
        val export = DW_TRACE_CONTROLS.filter { it.tier == DwTraceTier.EXPORT }.map { it.key }

        assertEquals(
            "a control cannot be drawn in two places at once",
            emptySet<String>(),
            primary.toSet() intersect advanced.toSet(),
        )
        assertEquals(
            "every control the handset draws must be in exactly one tier, or it is in the table and " +
                "on no screen",
            DW_TRACE_PARAM_COUNT,
            primary.size + advanced.size + export.size,
        )
        assertEquals(
            DW_TRACE_CONTROLS.map { it.key }.toSet(),
            (primary + advanced + export).toSet(),
        )
        assertEquals(
            "the export step owns exactly one control: the background, which is a property of the " +
                "file rather than of the tracing",
            listOf("output.background"),
            export,
        )
        assertEquals(
            "the panel's two parameter surfaces — what it opens with, and what the one disclosure " +
                "reveals — must between them reach every control except the relocated one",
            DW_TRACE_CONTROLS.map { it.key }.toSet() - "output.background",
            (primary + advanced).toSet(),
        )
        assertEquals(DW_TRACE_PRIMARY_KEYS.toSet(), primary.toSet())
    }

    @Test
    fun `every hidden control is reachable through exactly one group heading`() {
        val values = valuesOf()
        val groups = dwTraceAdvancedGroups(values)
        val drawn = groups.flatMap { it.second }.map { it.key }
        val advanced = DW_TRACE_CONTROLS.filter { it.tier == DwTraceTier.ADVANCED }.map { it.key }

        assertEquals("a control is drawn under two headings", drawn.size, drawn.toSet().size)
        assertEquals(
            "the disclosure does not reach every advanced control. A control in the table that no " +
                "heading holds is a setting a designer can never see or reset.",
            advanced.toSet(),
            drawn.toSet(),
        )
        assertEquals(advanced.size, dwTraceAdvancedRevealed(values))
        assertEquals(
            "on a healthy build the rows drawn and the table's own count must agree",
            DW_TRACE_ADVANCED_COUNT,
            dwTraceAdvancedRevealed(values),
        )

        assertTrue(
            "the disclosure invented a heading that is not one of the table's own: " +
                "${groups.map { it.first } - DW_TRACE_GROUPS.toSet()}",
            groups.all { it.first in DW_TRACE_GROUPS },
        )
        assertEquals(
            "the headings must appear in the table's own order, which is the order the panel draws " +
                "the essential rows in too",
            groups.map { it.first }.sortedBy { DW_TRACE_GROUPS.indexOf(it) },
            groups.map { it.first },
        )
        assertTrue("a heading was drawn over nothing", groups.none { it.second.isEmpty() })
        assertFalse(
            "the export group holds no advanced row, so its heading must not appear here",
            "Export" in groups.map { it.first },
        )
    }

    @Test
    fun `both clients call the press the same thing`() {
        assertEquals("Show more options", DW_TRACE_DISCLOSURE_ACTION)
        assertTrue(
            "the portal no longer says “$DW_TRACE_DISCLOSURE_ACTION”. One of the two clients has " +
                "renamed the press, and a designer now has to learn the same disclosure twice.",
            webPanel.contains(DW_TRACE_DISCLOSURE_ACTION),
        )
        assertTrue(
            "the portal no longer prints the open arm of this toggle",
            webPanel.contains("Hide the other "),
        )
        assertTrue(
            "the portal typed a total into its own label instead of deriving it — the failure its " +
                "own header records as claiming twenty-nine while the table held thirty-two",
            webPanel.contains("ADVANCED_COUNT"),
        )

        assertTrue(dwTraceDisclosureLabel(false, 24, 0).startsWith(DW_TRACE_DISCLOSURE_ACTION))
        assertTrue(dwTraceDisclosureLabel(false, 24, 0).endsWith("24 settings"))
        assertTrue(dwTraceDisclosureLabel(false, 24, 3).endsWith("3 changed"))
        assertEquals("Hide the other 24 settings", dwTraceDisclosureLabel(true, 24, 0))
        assertTrue(dwTraceDisclosureLabel(false, 1, 0).endsWith("1 setting"))
        assertEquals("Hide the other 1 setting", dwTraceDisclosureLabel(true, 1, 0))
    }

    @Test
    fun `the disclosure's words and count are derived rather than typed into the panel`() {
        assertFalse(
            "the disclosure's phrase is typed into the panel. It belongs to DW_TRACE_DISCLOSURE_ACTION " +
                "so the parity test above can read one place and settle both clients.",
            panelSource.contains("\"$DW_TRACE_DISCLOSURE_ACTION"),
        )
        assertFalse(
            "the panel still carries the old label; the two clients now name the same press " +
                "differently",
            panelSource.contains("Show everything"),
        )
        assertFalse(
            "the advanced count is written into a string in the panel rather than derived",
            panelSource.contains("$DW_TRACE_ADVANCED_COUNT settings"),
        )
        assertTrue(panelSource.contains("dwTraceDisclosureLabel(open, revealed,"))
        assertTrue(panelSource.contains("dwTraceAdvancedRevealed(values)"))
    }

    @Test
    fun `the toggle counts only the settings the press reveals`() {
        val before = valuesOf()
        val after = valuesOf(
            everyLeaf() +
                ("edge.blurSigma" to DwTraceValue.Num(4.0)) +
                ("output.background" to DwTraceValue.Absent),
        )

        val behind = dwTraceChangedBehindDisclosure(before, after)
        assertEquals("only the advanced tier is behind this press", listOf("Pre-blur"), behind)

        val notOnScreen = dwTraceChangedHiddenLabels(before, after, setOf(DwTraceTier.PRIMARY))
        assertTrue(
            "the sentence must name the export-step control when its card is not composed",
            "White background" in notOnScreen,
        )
        assertFalse(
            "the export step is never behind this press",
            "White background" in behind,
        )
    }

    @Test
    fun `the hidden-changed sentence is the portal's own, and null when nothing moved`() {
        assertNull(
            "an empty list must not render an empty notice box",
            dwTraceHiddenChangedSentence(emptyList()),
        )
        assertEquals(
            "One setting that is not on screen has moved: Pre-blur.",
            dwTraceHiddenChangedSentence(listOf("Pre-blur")),
        )
        assertEquals(
            "2 settings that are not on screen have moved: Pre-blur, Close gaps.",
            dwTraceHiddenChangedSentence(listOf("Pre-blur", "Close gaps")),
        )
        assertTrue(
            "the portal stopped printing this sentence, so the two clients now describe the same " +
                "folded-away change in two different ways",
            webPanel.contains("that is not on screen has moved") &&
                webPanel.contains("that are not on screen have moved"),
        )
    }

    @Test
    fun `the disclosure exposes its state and its action separately`() {
        assertEquals("Collapsed", dwTraceDisclosureState(false))
        assertEquals("Expanded", dwTraceDisclosureState(true))
        assertEquals("show the other 24 settings", dwTraceDisclosureClickLabel(false, 24))
        assertEquals("hide the other 24 settings", dwTraceDisclosureClickLabel(true, 24))
        assertEquals("show the other 1 setting", dwTraceDisclosureClickLabel(false, 1))

        listOf(
            "stateDescription = dwTraceDisclosureState(open)",
            "onClickLabel = dwTraceDisclosureClickLabel(open, revealed)",
            "role = Role.Button,",
            "mergeDescendants = true",
        ).forEach {
            assertTrue(
                "the disclosure no longer passes `$it`. Without it the section is a row of text that " +
                    "happens to respond to a press.",
                panelSource.contains(it),
            )
        }
    }

    @Test
    fun `the expand animation is held at a constant under reduced motion`() {
        assertTrue(
            "the disclosure no longer reads the reduced-motion preference",
            panelSource.contains("LocalAppPreferences.current.reducedMotion"),
        )
        assertTrue(
            "the chevron's tween no longer collapses to zero under reduced motion",
            panelSource.contains("if (stillness) 0 else DW_TRACE_DISCLOSURE_TURN_MS"),
        )
    }

    @Test
    fun `collapsing the disclosure changes no parameter`() {
        val values = valuesOf()
        listOf(
            emptySet<DwTraceTier>(),
            setOf(DwTraceTier.PRIMARY),
            setOf(DwTraceTier.PRIMARY, DwTraceTier.ADVANCED),
            setOf(DwTraceTier.PRIMARY, DwTraceTier.ADVANCED, DwTraceTier.EXPORT),
        ).forEach { visible ->
            assertEquals(
                "opening or closing the disclosure must never look like a parameter moving",
                emptyList<String>(),
                dwTraceChangedHiddenLabels(values, values, visible),
            )
        }
        assertEquals(emptyList<String>(), dwTraceChangedLabels(values, values))
        assertTrue(
            "the disclosure's handler must flip one Boolean and touch nothing else. A tidy-up that " +
                "reset a parameter here would discard tuning a designer cannot see from the button " +
                "they pressed.",
            panelSource.contains("onToggle = { advancedOpen = !advancedOpen },"),
        )
    }
}
