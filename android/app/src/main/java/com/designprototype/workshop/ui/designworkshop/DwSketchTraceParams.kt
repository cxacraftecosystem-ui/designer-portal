package com.designprototype.workshop.ui.designworkshop

import androidx.compose.runtime.Immutable
import com.offlinetracer.pipeline.Spec
import com.offlinetracer.pipeline.SpecField
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sqrt

val DW_TRACE_GROUPS: List<String> = Spec.UI_GROUPS

enum class DwTraceTier {
    PRIMARY,

    ADVANCED,

    EXPORT,
}

enum class DwTraceScale {
    LINEAR,

    SQUARE,

    LOG,
}

const val DW_TRACE_SCALE_RECHECK: String =
    "grep -o \"minBlobArea: [0-9]*\"   styles.ts subjects.ts | sed 's/.*: //' | sort -n | uniq -c\n" +
        "grep -o \"minPathLength: [0-9]*\" styles.ts subjects.ts | sed 's/.*: //' | sort -n | uniq -c\n" +
        "grep -o \"xdogPhi: [0-9.]*\"      styles.ts             | sort -t' ' -k2 -n | uniq -c"

@Immutable
sealed class DwTraceControl {
    abstract val key: String
    abstract val label: String
    abstract val hint: String
    abstract val group: String
    abstract val tier: DwTraceTier

    open val handsetNote: String? = null
}

@Immutable
class DwTraceSlider(
    override val key: String,
    override val label: String,
    override val hint: String,
    override val group: String,
    override val tier: DwTraceTier,
    val min: Double,
    val max: Double,
    val step: Double,
    val scale: DwTraceScale = DwTraceScale.LINEAR,
    val integral: Boolean = false,
    override val handsetNote: String? = null,
) : DwTraceControl()

@Immutable
class DwTraceToggle(
    override val key: String,
    override val label: String,
    override val hint: String,
    override val group: String,
    override val tier: DwTraceTier,
    override val handsetNote: String? = null,
    val read: (DwTraceValues) -> Boolean? = { it.flag(key) },
    val patch: (Boolean) -> Map<String, DwTraceValue> = { mapOf(key to DwTraceValue.Flag(it)) },
) : DwTraceControl()

@Immutable
data class DwTraceChoiceOption(val value: String, val label: String)

@Immutable
class DwTraceChoice(
    override val key: String,
    override val label: String,
    override val hint: String,
    override val group: String,
    override val tier: DwTraceTier,
    val options: List<DwTraceChoiceOption>,
    override val handsetNote: String? = null,
) : DwTraceControl()

@Immutable
data class DwTraceNumberOption(val value: Double, val label: String, val note: String)

@Immutable
class DwTraceNumberChoice(
    override val key: String,
    override val label: String,
    override val hint: String,
    override val group: String,
    override val tier: DwTraceTier,
    val options: List<DwTraceNumberOption>,
    override val handsetNote: String? = null,
) : DwTraceControl()

fun DwTraceSlider.read(values: DwTraceValues): Double? = values.number(key)

fun DwTraceSlider.patch(value: Double): Map<String, DwTraceValue> {
    val snapped = snap(value)
    val out = if (integral) snapped.roundToLong().toDouble() else snapped
    return mapOf(key to DwTraceValue.Num(out))
}

fun DwTraceChoice.read(values: DwTraceValues): String? = values.choice(key)

fun DwTraceChoice.patch(value: String): Map<String, DwTraceValue> =
    mapOf(key to DwTraceValue.Choice(value))

fun DwTraceNumberChoice.read(values: DwTraceValues): Double? = values.number(key)

fun DwTraceNumberChoice.patch(value: Double): Map<String, DwTraceValue> =
    mapOf(key to DwTraceValue.Num(value.roundToLong().toDouble()))

fun DwTraceSlider.fractionOf(value: Double): Float {
    if (max <= min) return 0f
    val v = value.coerceIn(min, max)
    val t = when (scale) {
        DwTraceScale.LINEAR -> (v - min) / (max - min)
        DwTraceScale.SQUARE -> sqrt((v - min) / (max - min))
        DwTraceScale.LOG -> if (min <= 0.0) 0.0 else ln(v / min) / ln(max / min)
    }
    return t.coerceIn(0.0, 1.0).toFloat()
}

fun DwTraceSlider.valueAt(fraction: Float): Double {
    val t = fraction.toDouble().coerceIn(0.0, 1.0)
    val raw = when (scale) {
        DwTraceScale.LINEAR -> min + (max - min) * t
        DwTraceScale.SQUARE -> min + (max - min) * t * t
        DwTraceScale.LOG -> if (min <= 0.0) min else min * (max / min).pow(t)
    }
    return snap(raw)
}

fun DwTraceSlider.snap(value: Double): Double {
    if (step <= 0.0) return value.coerceIn(min, max)
    val steps = ((value - min) / step).roundToLong()
    val snapped = min + steps * step
    val factor = 10.0.pow(dwTraceDecimals(step))
    return (kotlin.math.round(snapped * factor) / factor).coerceIn(min, max)
}

fun dwTraceDecimals(step: Double): Int = when {
    step >= 1.0 -> 0
    step >= 0.1 -> 1
    else -> 2
}

fun dwTraceFormatValue(value: Double, step: Double): String {
    if (!value.isFinite()) return "0"
    if (step >= 1.0) return value.roundToInt().toString()
    val decimals = dwTraceDecimals(step)
    return String.format(java.util.Locale.ROOT, "%.${decimals}f", value)
}

const val DW_TRACE_OPAQUE_WHITE: Double = 4294967295.0

val DW_TRACE_RESOLUTION: List<DwTraceNumberOption> = listOf(
    DwTraceNumberOption(
        value = 1024.0,
        label = "Fast",
        note = "1024 px. About a quarter of the work of Standard. Fine for a large, boldly drawn sheet.",
    ),
    DwTraceNumberOption(
        value = 2048.0,
        label = "Standard",
        note = "2048 px. The engine's own default, and what the portal uses unless it is told otherwise.",
    ),
    DwTraceNumberOption(
        value = 4096.0,
        label = "Detailed",
        note = "4096 px. Four times the work of Standard, for faint pencil and fine hatching. Slow on a phone.",
    ),
)

private val DW_TRACE_HANDSET_NOTES: Map<String, String> = mapOf(
    "cleanup.minBlobArea" to "This is the courtyard-grit control: a sheet photographed on a table traces the " +
        "table's texture as dust unless something drops it.",
    "preprocess.perspectiveCorrect" to "This is the engine's own automatic search for the sheet. If you have already " +
        "straightened this photograph with “$DW_RECTIFY_CARD_TITLE”, leave " +
        "this off — that plate is square to the page already.",
    "output.background" to "The comparison above always shows the drawing on white so the wipe means " +
        "something. This decides the file only.",
    "edge.engine" to "Flow is the engine's default and by far the slowest on a phone — the spike " +
        "measured it at about six times the others at the same size. The panel says what a change " +
        "here will cost before you run it.",
    "matte.mode" to "The engine's default is None and stays there: a wrong matte deleting half of " +
        "somebody's artwork is the worst failure this can have.",
)

private const val DW_TRACE_RESOLUTION_KEY = "preprocess.workingLongEdge"

private val DW_TRACE_SURFACED: List<SpecField> = Spec.FIELDS.filter { it.control != "none" }

private fun dwTraceTierOf(field: SpecField): DwTraceTier = when (field.tier) {
    "primary" -> DwTraceTier.PRIMARY
    "export" -> DwTraceTier.EXPORT
    else -> DwTraceTier.ADVANCED
}

private fun dwTraceScaleOf(field: SpecField): DwTraceScale = when (field.scale) {
    "SQUARE" -> DwTraceScale.SQUARE
    "LOG" -> DwTraceScale.LOG
    else -> DwTraceScale.LINEAR
}

val DW_TRACE_SLIDERS: List<DwTraceSlider> = DW_TRACE_SURFACED
    .filter { it.control == "slider" && it.key != DW_TRACE_RESOLUTION_KEY }
    .map { field ->
        DwTraceSlider(
            key = field.key,
            label = field.label.orEmpty(),
            hint = field.help.orEmpty(),
            group = field.uiGroup.orEmpty(),
            tier = dwTraceTierOf(field),
            min = field.uiMin ?: 0.0,
            max = field.uiMax ?: 0.0,
            step = field.step ?: 1.0,
            scale = dwTraceScaleOf(field),
            integral = field.type == "int",
            handsetNote = DW_TRACE_HANDSET_NOTES[field.key],
        )
    }

val DW_TRACE_TOGGLES: List<DwTraceToggle> = DW_TRACE_SURFACED
    .filter { it.control == "toggle" }
    .map { field ->
        val common = DwTraceToggle(
            key = field.key,
            label = field.label.orEmpty(),
            hint = field.help.orEmpty(),
            group = field.uiGroup.orEmpty(),
            tier = dwTraceTierOf(field),
            handsetNote = DW_TRACE_HANDSET_NOTES[field.key],
        )
        if (field.type != "argbOrNull") {
            common
        } else {
            DwTraceToggle(
                key = field.key,
                label = field.label.orEmpty(),
                hint = field.help.orEmpty(),
                group = field.uiGroup.orEmpty(),
                tier = dwTraceTierOf(field),
                handsetNote = DW_TRACE_HANDSET_NOTES[field.key],
                read = { it.present(field.key) },
                patch = { on ->
                    mapOf(
                        field.key to
                            if (on) DwTraceValue.Num(field.whenOn ?: 0.0) else DwTraceValue.Absent,
                    )
                },
            )
        }
    }

val DW_TRACE_CHOICES: List<DwTraceChoice> = DW_TRACE_SURFACED
    .filter { it.control == "choice" }
    .map { field ->
        DwTraceChoice(
            key = field.key,
            label = field.label.orEmpty(),
            hint = field.help.orEmpty(),
            group = field.uiGroup.orEmpty(),
            tier = dwTraceTierOf(field),
            options = Spec.ENUM_OPTIONS[field.enumName].orEmpty()
                .filter { it.selectable }
                .map { DwTraceChoiceOption(it.value, it.label) },
            handsetNote = DW_TRACE_HANDSET_NOTES[field.key],
        )
    }

val DW_TRACE_NUMBER_CHOICES: List<DwTraceNumberChoice> = DW_TRACE_SURFACED
    .filter { it.key == DW_TRACE_RESOLUTION_KEY }
    .map { field ->
        DwTraceNumberChoice(
            key = field.key,
            label = field.label.orEmpty(),
            hint = field.help.orEmpty(),
            group = field.uiGroup.orEmpty(),
            tier = dwTraceTierOf(field),
            options = DW_TRACE_RESOLUTION.filter {
                it.value >= (field.uiMin ?: 0.0) && it.value <= (field.uiMax ?: 0.0)
            },
        )
    }

val DW_TRACE_CONTROLS: List<DwTraceControl> = DW_TRACE_GROUPS.flatMap { group ->
    val inGroup: (DwTraceControl) -> Boolean = { it.group == group }
    DW_TRACE_NUMBER_CHOICES.filter(inGroup) +
        DW_TRACE_CHOICES.filter(inGroup) +
        DW_TRACE_SLIDERS.filter(inGroup) +
        DW_TRACE_TOGGLES.filter(inGroup)
}

val DW_TRACE_PARAM_COUNT: Int = DW_TRACE_CONTROLS.size

val DW_TRACE_ADVANCED_COUNT: Int = DW_TRACE_CONTROLS.count { it.tier == DwTraceTier.ADVANCED }

val DW_TRACE_PRIMARY_KEYS: List<String> =
    DW_TRACE_CONTROLS.filter { it.tier == DwTraceTier.PRIMARY }.map { it.key }

const val DW_TRACE_DISCLOSURE_ACTION: String = "Show more options"

private fun dwTraceSettings(count: Int): String = if (count == 1) "1 setting" else "$count settings"

fun dwTraceAdvancedGroups(values: DwTraceValues): List<Pair<String, List<DwTraceControl>>> =
    DW_TRACE_GROUPS.mapNotNull { group ->
        val rows = DW_TRACE_CONTROLS.filter {
            it.group == group && it.tier == DwTraceTier.ADVANCED && it.key in values.keys
        }
        if (rows.isEmpty()) null else group to rows
    }

fun dwTraceAdvancedRevealed(values: DwTraceValues): Int =
    dwTraceAdvancedGroups(values).sumOf { it.second.size }

fun dwTraceDisclosureLabel(open: Boolean, revealed: Int, changedHidden: Int): String = if (open) {
    "Hide the other ${dwTraceSettings(revealed)}"
} else {
    DW_TRACE_DISCLOSURE_ACTION + " · ${dwTraceSettings(revealed)}" +
        (if (changedHidden > 0) " · $changedHidden changed" else "")
}

fun dwTraceDisclosureClickLabel(open: Boolean, revealed: Int): String = if (open) {
    "hide the other ${dwTraceSettings(revealed)}"
} else {
    "show the other ${dwTraceSettings(revealed)}"
}

fun dwTraceDisclosureState(open: Boolean): String = if (open) "Expanded" else "Collapsed"

fun dwTraceDisclosureBlurb(revealed: Int): String =
    "Inside: the ${dwTraceSettings(revealed)} that are not above, under the same headings as the " +
        "portal. Nothing in there is required — the trace runs on what is on screen now."

fun dwTraceHiddenChangedSentence(labels: List<String>): String? = when {
    labels.isEmpty() -> null
    labels.size == 1 -> "One setting that is not on screen has moved: ${labels.first()}."
    else ->
        "${labels.size} settings that are not on screen have moved: ${labels.joinToString(", ")}."
}

fun dwTraceChangedBehindDisclosure(before: DwTraceValues, after: DwTraceValues): List<String> =
    dwTraceChangedHiddenLabels(
        before = before,
        after = after,
        visible = setOf(DwTraceTier.PRIMARY, DwTraceTier.EXPORT),
    )

private val DW_TRACE_COLOUR_UNUSED = setOf(
    "output.strokeWidth",
    "output.modulateWidth",
    "output.widthScale",
    "output.minPathLength",
    "output.fillClosed",
)

fun dwTraceColourInactiveReason(key: String, values: DwTraceValues): String? {
    val mode = values.choice("output.vectorMode")
    val colour = mode == "COLOUR_REGIONS"
    if (key == "output.colourCount") return if (mode == null || colour) null else "Only colour regions use this."
    if (!colour) return null
    return if (key.startsWith("edge.") || key.startsWith("cleanup.") || key in DW_TRACE_COLOUR_UNUSED) {
        "Not used by colour regions."
    } else {
        null
    }
}

fun dwTraceInactiveReason(control: DwTraceControl, values: DwTraceValues): String? {
    val colourReason = dwTraceColourInactiveReason(control.key, values)
    if (colourReason != null || control.key == "output.colourCount") return colourReason
    val engine = values.choice("edge.engine")
    val outline = values.choice("output.vectorMode") == "OUTLINE"
    return when (control.key) {
        "edge.blurSigma", "edge.cannyLow", "edge.cannyHigh" ->
            if (engine != null && engine != "CANNY") "Only the Canny engine reads this." else null
        "edge.flow.sigmaM", "edge.flow.tensorSigma", "edge.flow.etfIterations", "edge.flow.etfRadius",
        "edge.flow.sigmaC", "edge.flow.tau", "edge.flow.fdogIterations",
        ->
            if (engine != null && engine != "FDOG") "Only the Flow engine reads this." else null
        "edge.xdogPhi", "edge.xdogEpsilon", "edge.dogSigma", "edge.dogK", "edge.dogTau" ->
            if (engine != null && engine != "XDOG" && engine != "FDOG") {
                "Only the XDoG and Flow engines read this."
            } else {
                null
            }
        "edge.adaptiveRadius", "edge.adaptiveC", "edge.useSauvola" ->
            if (engine != null && engine != "ADAPTIVE") "Only the Adaptive threshold engine reads this." else null
        "edge.logSigma", "edge.logSlope" ->
            if (engine != null && engine != "LOG") "Only the Laplacian engine reads this." else null
        "preprocess.medianRadius" ->
            values.choice("preprocess.denoise")
                ?.takeIf { it != "MEDIAN" }
                ?.let { "Only the Median noise filter reads this." }
        "matte.tolerance" ->
            values.choice("matte.mode")
                ?.takeIf { it != "BORDER_FLOOD" }
                ?.let { "Only the border-flood matte reads this." }
        "matte.threshold" ->
            values.choice("matte.mode")
                ?.takeIf { it != "SALIENCY" }
                ?.let { "Only the salient-subject matte reads this." }
        "matte.feather" ->
            if (values.choice("matte.mode") == "NONE") "The background matte is None." else null
        "output.widthScale" -> when {
            outline -> "Outline mode traces the edge of a region, so there is no centre line to vary."
            values.flag("output.modulateWidth") == false -> "“Pen pressure (variable width)” is off."
            else -> null
        }
        "output.modulateWidth" ->
            if (outline) "Outline mode traces the edge of a region, so there is no centre line to vary." else null
        "cleanup.skeletonize" ->
            if (outline) "Outline mode traces the edge of a region, so nothing is thinned." else null
        "cleanup.pruneSpurs" -> when {
            values.flag("cleanup.skeletonize") == false ->
                "“Reduce ink to centrelines” is off, so there is no skeleton to prune."
            outline -> "Outline mode traces the edge of a region, so nothing is thinned."
            else -> null
        }
        "cleanup.maxGap" ->
            if (values.flag("cleanup.bridgeGaps") == false) "“Bridge stroke ends” is off." else null
        "preprocess.claheClip" ->
            if (values.flag("preprocess.claheEnabled") == false) {
                "“Equalise local contrast” is off."
            } else {
                null
            }
        "preprocess.unsharpSigma" ->
            values.number("preprocess.unsharpAmount")
                ?.takeIf { it <= 0.0 }
                ?.let { "“Sharpen amount” is 0." }
        "preprocess.denoiseStrength" ->
            if (values.choice("preprocess.denoise") == "NONE") "Noise removal is set to None." else null
        else -> null
    }
}

private fun DwTraceControl.compareValue(values: DwTraceValues): Any? = when (this) {
    is DwTraceSlider -> read(values)
    is DwTraceToggle -> read(values)
    is DwTraceChoice -> read(values)
    is DwTraceNumberChoice -> read(values)
}

fun dwTraceChangedLabels(before: DwTraceValues, after: DwTraceValues): List<String> =
    DW_TRACE_CONTROLS.filter { it.compareValue(before) != it.compareValue(after) }.map { it.label }

fun dwTraceChangedHiddenLabels(
    before: DwTraceValues,
    after: DwTraceValues,
    visible: Set<DwTraceTier>,
): List<String> = DW_TRACE_CONTROLS
    .filter { it.tier !in visible && it.compareValue(before) != it.compareValue(after) }
    .map { it.label }

fun dwTraceOverwriteNotice(
    source: String,
    before: DwTraceValues,
    after: DwTraceValues,
): String? {
    val overwritten = dwTraceChangedLabels(before, after)
    if (overwritten.isEmpty()) return null
    val list = overwritten.joinToString(", ")
    return if (overwritten.size == 1) {
        "$source changed one setting: $list."
    } else {
        "$source changed ${overwritten.size} settings: $list."
    }
}

const val DW_TRACE_DEFAULT_SUBJECT_ID: String = "sketch"

val DW_TRACE_SUBJECT_FOR_CATEGORY: Map<String, String> = mapOf(
    "JEWELLERY" to "jewellery",
    "SAREE" to "textile",
    "DUPATTA_STOLE" to "textile",
    "YARDAGE" to "textile",
    "FLOOR_COVERING" to "textile",
    "TABLE_LINEN" to "textile",
    "DECORATIVE" to "wood-carving",
)

fun dwTraceSubjectFor(category: String?): String =
    DW_TRACE_SUBJECT_FOR_CATEGORY[category?.trim().orEmpty()] ?: DW_TRACE_DEFAULT_SUBJECT_ID
