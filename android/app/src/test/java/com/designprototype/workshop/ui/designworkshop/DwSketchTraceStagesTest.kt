package com.designprototype.workshop.ui.designworkshop

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DwSketchTraceStagesTest {

    private fun vendored(path: String): String {
        val file = File("../../frontend/lib/trace/$path")
        assertTrue(
            "expected the vendored engine at ${file.absolutePath}. This test pins the handset's copy " +
                "of two of its tables; if the tree moved, fix the path — do not delete the assertion, " +
                "because a silent copy of an engine's contract is how a progress bar starts lying and " +
                "a hand-tuned value starts being overwritten.",
            file.exists(),
        )
        return file.readText(Charsets.UTF_8)
    }

    @Test
    fun `the twenty-three stages are the engine's own, in the engine's own order`() {
        val pipeline = vendored("engine/pipeline.ts")
        val declared = Regex("\\{ id: '([a-z]+)', label: '([^']+)' }")
            .findAll(pipeline)
            .map { DwTraceStage(it.groupValues[1], it.groupValues[2]) }
            .toList()

        assertEquals(
            "the vendored pipeline should declare twenty-three stages; it declares ${declared.size}. If a " +
                "newer upstream copy added one, decide here what the progress bar does about it — the " +
                "surface keys its rows on these ids (`pipeline.ts:210`).",
            23,
            declared.size,
        )
        assertEquals(
            "DW_TRACE_STAGES has drifted from `pipeline.ts`'s STAGES table",
            declared,
            DW_TRACE_STAGES,
        )
        assertEquals(23, DW_TRACE_STAGE_COUNT)
        assertEquals(
            "the stage ids must be unique; the weights are keyed by them",
            DW_TRACE_STAGES.size,
            DW_TRACE_STAGES.map { it.id }.toSet().size,
        )
        DW_TRACE_SLOW_STAGE_IDS.forEach { id ->
            assertTrue("`$id` is named as a slow stage but is not a stage", dwTraceStageIndex(id) >= 0)
        }
    }

    @Test
    fun `the progress sentence names the stage and its position`() {
        assertEquals(
            "Detecting edges. Stage 13 of 23.",
            dwTraceProgressSentence(DwTraceProgress("edge", "Detecting edges", 0.5f)),
        )
        assertEquals(
            "a stage this build has never heard of is described by the engine's own label alone, " +
                "rather than by a position that would be wrong",
            "Doing something new",
            dwTraceProgressSentence(DwTraceProgress("brand-new", "Doing something new", 0.5f)),
        )
    }

    @Test
    fun `the unweighted bar is the engine's own stage count`() {
        val weights = DwTraceProgressWeights.Unweighted
        assertFalse("nothing has been measured yet, and the panel says so", weights.measured)
        assertEquals(0f, weights.fractionAt("orient", 0f), 1e-6f)
        assertEquals(12f / 23f, weights.fractionAt("edge", 0f), 1e-6f)
        assertEquals(22f / 23f, weights.fractionAt("assemble", 0f), 1e-6f)
        assertTrue(
            "the engine's fraction never reaches 1.0 — the last event is 0.917 and then the result " +
                "arrives, so the surface has to snap to complete rather than wait for a full bar",
            weights.fractionAt("assemble", 0f) < 1f,
        )
    }

    @Test
    fun `a measured bar puts the long stage where the work is`() {
        val timings = listOf(
            DwTraceStageTiming("orient", "Reading orientation", 200L),
            DwTraceStageTiming("perspective", "Correcting perspective", 0L),
            DwTraceStageTiming("downscale", "Scaling to working size", 0L),
            DwTraceStageTiming("noise", "Estimating noise", 0L),
            DwTraceStageTiming("matte", "Separating the background", 0L),
            DwTraceStageTiming("crop", "Cropping to the subject", 0L),
            DwTraceStageTiming("chroma", "Removing colour noise", 0L),
            DwTraceStageTiming("grayscale", "Converting to greyscale", 30L),
            DwTraceStageTiming("deblock", "Softening JPEG blocks", 0L),
            DwTraceStageTiming("denoise", "Removing noise", 400L),
            DwTraceStageTiming("flatten", "Evening out the lighting", 0L),
            DwTraceStageTiming("contrast", "Enhancing local contrast", 300L),
            DwTraceStageTiming("edge", "Detecting edges", 13037L),
            DwTraceStageTiming("binarise", "Binarising", 0L),
            DwTraceStageTiming("morphology", "Cleaning up", 250L),
            DwTraceStageTiming("blobs", "Filtering specks", 250L),
            DwTraceStageTiming("skeleton", "Finding centrelines", 600L),
            DwTraceStageTiming("prune", "Pruning spurs", 0L),
            DwTraceStageTiming("bridge", "Bridging gaps", 0L),
            DwTraceStageTiming("distance", "Measuring stroke width", 0L),
            DwTraceStageTiming("vectorise", "Tracing paths", 1500L),
            DwTraceStageTiming("style", "Styling strokes", 0L),
            DwTraceStageTiming("assemble", "Assembling the document", 88L),
        )
        val weights = DwTraceProgressWeights.from(timings)
        assertTrue("these weights came from a real run", weights.measured)

        val edge = weights.fractionAt("edge", 0f)
        assertTrue(
            "unweighted, `edge` begins at 0.5 and the bar then stalls there for most of the trace; " +
                "weighted it must begin much earlier, because almost everything is still to come",
            edge < 0.09f,
        )
        val vectorise = weights.fractionAt("vectorise", 0f)
        assertTrue("`vectorise` begins after `edge` finishes", vectorise > 0.8f)
        var previous = -1f
        DW_TRACE_STAGES.forEach { stage ->
            val at = weights.fractionAt(stage.id, 0f)
            assertTrue("the weighted bar went backwards at `${stage.id}`", at >= previous)
            previous = at
        }
    }

    @Test
    fun `empty or zero timings fall back rather than dividing by nothing`() {
        assertFalse(DwTraceProgressWeights.from(emptyList()).measured)
        assertFalse(
            DwTraceProgressWeights.from(
                listOf(DwTraceStageTiming("orient", "Reading orientation", 0L)),
            ).measured,
        )
        assertEquals(
            "an unknown stage falls back to the fraction the engine itself sent",
            0.42f,
            DwTraceProgressWeights.from(emptyList()).fractionAt("nonesuch", 0.42f),
            1e-6f,
        )
    }

    @Test
    fun `the six protected knob names are the engine's own`() {
        val declared = Json.parseToJsonElement(File("../../trace-engine/spec.json").readText(Charsets.UTF_8))
            .jsonObject.getValue("knobs").jsonArray
            .associate { it.jsonObject.getValue("id").jsonPrimitive.content to it.jsonObject.getValue("name").jsonPrimitive.content }
        assertEquals(
            "the engine should protect six knobs; it protects ${declared.size}",
            6,
            declared.size,
        )
        assertEquals(
            "DW_TRACE_KNOBS has drifted from `params.ts`'s Knobs table. A wrong string here is not a " +
                "compile error and not a runtime error — it is auto-detection silently overwriting a " +
                "value a designer set by hand.",
            declared,
            DW_TRACE_KNOBS,
        )
        assertEquals(declared.values.toList(), DW_TRACE_KNOB_NAMES)
    }

    @Test
    fun `every protected knob maps onto a control the panel draws`() {
        val keys = DW_TRACE_CONTROLS.map { it.key }.toSet()
        DW_TRACE_KNOB_NAMES.forEach { name ->
            val key = DW_TRACE_KNOB_KEY_FOR_NAME[name]
            assertNotNull("no control key is mapped for the protected knob `$name`", key)
            assertTrue(
                "`$name` maps to `$key`, which no control on this panel draws",
                keys.any { it == key },
            )
        }
        assertEquals(
            "the mapping must cover every protected knob and nothing else",
            DW_TRACE_KNOB_NAMES.toSet(),
            DW_TRACE_KNOB_KEY_FOR_NAME.keys,
        )
    }

    @Test
    fun `a control the pipeline is not reading says so`() {
        val pipeline = vendored("engine/pipeline.ts")
        assertTrue(
            "`pipeline.ts` no longer computes `skeletonize && !outlineMode`, so the outline-mode " +
                "sentence may no longer be true",
            pipeline.contains("q.cleanup.skeletonize && !outlineMode"),
        )
        assertTrue(
            "the denoise plan no longer reads `medianRadius`, so the sentence that only the Median " +
                "filter reads it may no longer be true",
            pipeline.contains("p.preprocess.medianRadius,"),
        )

        val outline = values(
            "output.vectorMode" to DwTraceValue.Choice("OUTLINE"),
            "cleanup.skeletonize" to DwTraceValue.Flag(true),
        )
        val skeletonize = DW_TRACE_TOGGLES.first { it.key == "cleanup.skeletonize" }
        assertTrue(
            "outline mode traces region boundaries, so the thinning toggle does nothing",
            dwTraceInactiveReason(skeletonize, outline) != null,
        )

        val median = values(
            "preprocess.denoise" to DwTraceValue.Choice("MEDIAN"),
            "preprocess.denoiseStrength" to DwTraceValue.Num(0.5),
        )
        val strength = DW_TRACE_SLIDERS.first { it.key == "preprocess.denoiseStrength" }
        assertEquals(
            "a pinned median takes its follow-up bilateral from the measured noise times this strength",
            null,
            dwTraceInactiveReason(strength, median),
        )
        val none = values("preprocess.denoise" to DwTraceValue.Choice("NONE"))
        assertEquals("Noise removal is set to None.", dwTraceInactiveReason(strength, none))

        val bilateral = values(
            "preprocess.denoise" to DwTraceValue.Choice("BILATERAL"),
            "preprocess.denoiseStrength" to DwTraceValue.Num(0.5),
        )
        assertEquals(
            "the bilateral filter does read the strength, so there is nothing to say",
            null,
            dwTraceInactiveReason(strength, bilateral),
        )

        val flow = values("edge.engine" to DwTraceValue.Choice("FDOG"))
        val blur = DW_TRACE_SLIDERS.first { it.key == "edge.blurSigma" }
        assertTrue("only Canny reads the pre-blur", dwTraceInactiveReason(blur, flow) != null)
        val canny = values("edge.engine" to DwTraceValue.Choice("CANNY"))
        assertEquals(null, dwTraceInactiveReason(blur, canny))
    }

    @Test
    fun `an empty tree produces no false claims`() {
        val empty = values()
        DW_TRACE_CONTROLS.forEach { control ->
            assertEquals(
                "`${control.key}` claimed to be inactive on a tree that says nothing at all. The " +
                    "absence of a leaf is not evidence that a filter is off.",
                null,
                dwTraceInactiveReason(control, empty),
            )
        }
    }

    @Test
    fun `the flow engine is barred with a remedy rather than substituted`() {
        val able = DwTraceAvailability(
            maxWorkingLongEdge = 2048,
            fdogMaxWorkingLongEdge = 1024,
            measuredOn = "a test",
        )
        val flowAtFull = values(
            "edge.engine" to DwTraceValue.Choice("FDOG"),
            "preprocess.workingLongEdge" to DwTraceValue.Num(2048.0),
        )
        val refusal = dwTraceCostRefusal(flowAtFull, able)
        assertTrue("the flow engine at 2048 px must be refused on a device capped at 1024", refusal != null)
        assertTrue(
            "a refusal without a remedy teaches a designer the feature is broken",
            refusal!!.contains("lower the trace resolution") || refusal.contains("different edge engine"),
        )
        assertTrue(
            "the refusal must say the portal will agree with whichever choice is made, or a designer " +
                "will reasonably assume the two clients now differ",
            refusal.contains("portal"),
        )

        val adaptiveAtFull = values(
            "edge.engine" to DwTraceValue.Choice("ADAPTIVE"),
            "preprocess.workingLongEdge" to DwTraceValue.Num(2048.0),
        )
        assertEquals(
            "every engine but flow clears the bar at this device's measured ceiling",
            null,
            dwTraceCostRefusal(adaptiveAtFull, able),
        )

        val tooBig = values(
            "edge.engine" to DwTraceValue.Choice("ADAPTIVE"),
            "preprocess.workingLongEdge" to DwTraceValue.Num(4096.0),
        )
        assertTrue(
            "a resolution above the device's measured ceiling is refused whatever the engine",
            dwTraceCostRefusal(tooBig, able) != null,
        )

        val atTheCeiling = values(
            "edge.engine" to DwTraceValue.Choice("FDOG"),
            "preprocess.workingLongEdge" to DwTraceValue.Num(1024.0),
        )
        assertEquals(
            "the flow ceiling is inclusive; refusing at exactly the measured limit would make the " +
                "number the panel prints unreachable",
            null,
            dwTraceCostRefusal(atTheCeiling, able),
        )
    }

    @Test
    fun `durations read as sentences`() {
        assertEquals("820 milliseconds", dwTraceSeconds(820L))
        assertEquals("16.7 seconds", dwTraceSeconds(16655L))
        assertEquals("1.0 seconds", dwTraceSeconds(1000L))
    }

    private fun values(vararg leaves: Pair<String, DwTraceValue>): DwTraceValues =
        DwTraceValues(leaves.toMap(), wire = "{}")
}
