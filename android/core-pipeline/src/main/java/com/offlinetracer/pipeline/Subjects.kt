package com.offlinetracer.pipeline

import com.offlinetracer.imaging.Classify
import kotlin.math.roundToInt

data class SubjectPreset(
    val id: String,
    val name: String,
    val hint: String,
    val adjust: (TraceParams) -> TraceParams,
)

object Subjects {

    private fun separateSubject(m: MatteParams): MatteParams =
        if (m.mode == MatteMode.NONE) m.copy(mode = MatteMode.SUBJECT) else m

    val ALL: List<SubjectPreset> = Spec.SUBJECTS.map { spec ->
        SubjectPreset(
            id = spec.id,
            name = spec.name,
            hint = spec.hint,
            adjust = { p ->
                val set = p.withLeaves(spec.overrides).copy(styleId = p.styleId)
                (if (spec.separatesSubject) set.copy(matte = separateSubject(set.matte)) else set).sanitized()
            },
        )
    }

    private val index: Map<String, SubjectPreset> =
        LinkedHashMap<String, SubjectPreset>(ALL.size * 2).apply {
            for (s in ALL) put(s.id, s)
        }

    fun byId(id: String): SubjectPreset? = index[id.trim()]

    fun default(): SubjectPreset = index[Spec.SUGGEST_PHOTOGRAPH] ?: ALL[0]

    private fun pick(id: String): SubjectPreset = index[id] ?: ALL[0]

    fun suggestFor(profile: Classify.SourceProfile): SubjectPreset =
        when (Classify.kindOf(profile)) {
            Classify.SourceKind.LINE_ART -> pick(Spec.SUGGEST_LINE_ART)
            Classify.SourceKind.FLAT_GRAPHIC -> pick(Spec.SUGGEST_FLAT_GRAPHIC)
            Classify.SourceKind.TEXTURED ->
                if (profile.saturationSpread < Spec.TEXTURE_COLOUR_SPLIT) {
                    pick(Spec.SUGGEST_TEXTURED_GREY)
                } else {
                    pick(Spec.SUGGEST_TEXTURED_COLOUR)
                }
            Classify.SourceKind.SMOOTH_OBJECT -> pick(Spec.SUGGEST_SMOOTH_OBJECT)
            Classify.SourceKind.PHOTOGRAPH, Classify.SourceKind.UNKNOWN -> pick(Spec.SUGGEST_PHOTOGRAPH)
        }
}

data class AutoDecision(
    val params: TraceParams,
    val applied: Boolean,
    val kind: Classify.SourceKind,
    val confidence: Float,
    val subject: SubjectPreset?,
    val notes: List<String>,
)

object Auto {

    fun decide(profile: Classify.SourceProfile?, params: TraceParams): AutoDecision {
        val auto = params.auto
        if (auto.mode == AutoMode.OFF) {
            return AutoDecision(params, false, Classify.SourceKind.UNKNOWN, 0f, null, emptyList())
        }
        if (profile == null) {
            return AutoDecision(
                params, false, Classify.SourceKind.UNKNOWN, 0f, null,
                listOf(
                    "Auto-detection was switched on but this trace did not classify the source, so " +
                        "nothing was detected and no setting was changed."
                ),
            )
        }

        val kind = profile.kind
        val confidence = profile.confidence
        val name = Classify.nameOf(kind)
        val sure = percent(confidence)
        val floor = percent(auto.minConfidence)

        if (auto.subjectId.isNotEmpty()) {
            val chosen = Subjects.byId(auto.subjectId)
            return AutoDecision(
                params, false, kind, confidence, chosen,
                listOf(
                    "Auto-detection read this as $name ($sure% sure) but you had already chosen " +
                        "\"${chosen?.name ?: auto.subjectId}\", so your choice was kept and nothing " +
                        "was changed."
                ),
            )
        }

        if (kind == Classify.SourceKind.UNKNOWN) {
            return AutoDecision(
                params, false, kind, confidence, null,
                listOf(
                    "Auto-detection found nothing in this frame it could classify, so every setting " +
                        "was left exactly as you had it."
                ),
            )
        }
        if (confidence < auto.minConfidence) {
            return AutoDecision(
                params, false, kind, confidence, null,
                listOf(
                    "Auto-detection was not sure enough to act — its best guess was $name at " +
                        "$sure% and it needs $floor% — so every setting was left exactly as you had " +
                        "it. Pick a subject by hand if that guess was right."
                ),
            )
        }

        val subject = Subjects.suggestFor(profile)
        val adjusted = preserveIdentity(params, subject.adjust(params))
        val matted = adjusted.copy(matte = adjusted.matte.copy(mode = matteMode(params, auto, profile)))
        val restored = Knobs.restore(params, matted, auto.handTuned).sanitized()

        val changed = describeChanges(params, restored)
        val kept = auto.handTuned.filter { it in Knobs.ALL }
        val notes = ArrayList<String>(3)
        if (changed.isEmpty()) {
            notes.add(
                "Auto-detection read this as $name ($sure% sure) and chose \"${subject.name}\", " +
                    "which asked for nothing your settings did not already do."
            )
        } else {
            notes.add(
                "Auto-detection read this as $name ($sure% sure) and applied \"${subject.name}\", " +
                    "which changed ${list(changed)}."
            )
        }
        if (kept.isNotEmpty()) {
            notes.add(
                "It left ${list(kept)} exactly as you set ${if (kept.size == 1) "it" else "them"} " +
                    "by hand."
            )
        }
        if (auto.mode == AutoMode.SUGGEST) {
            val preview = ArrayList<String>(notes.size + 1)
            preview.add(
                "Auto-detection is set to suggest only, so nothing below was actually changed."
            )
            preview.addAll(notes)
            return AutoDecision(params, false, kind, confidence, subject, preview)
        }
        return AutoDecision(restored, true, kind, confidence, subject, notes)
    }

    private fun matteMode(
        params: TraceParams,
        auto: AutoParams,
        profile: Classify.SourceProfile,
    ): MatteMode = when {
        params.matte.mode != MatteMode.NONE -> params.matte.mode
        auto.allowMatte && profile.separableSubject -> MatteMode.SUBJECT
        else -> MatteMode.NONE
    }

    private fun preserveIdentity(before: TraceParams, after: TraceParams): TraceParams = after.copy(
        edge = after.edge.copy(engine = before.edge.engine),
        output = after.output.copy(
            vectorMode = before.output.vectorMode,
            fillClosed = before.output.fillClosed,
        ),
        styleId = before.styleId,
        auto = before.auto,
    )

    private fun describeChanges(before: TraceParams, after: TraceParams): List<String> {
        val out = ArrayList<String>(8)
        if (before.preprocess.denoise != after.preprocess.denoise) {
            out.add("the noise filter (${denoiseName(after.preprocess.denoise)})")
        } else if (before.preprocess.denoiseStrength != after.preprocess.denoiseStrength) {
            out.add("the denoising strength")
        }
        if (before.preprocess.claheEnabled != after.preprocess.claheEnabled) {
            out.add(
                if (after.preprocess.claheEnabled) "local contrast, now on" else "local contrast, now off"
            )
        }
        if (before.preprocess.claheClip != after.preprocess.claheClip) out.add("the contrast limit")
        if (before.preprocess.workingLongEdge != after.preprocess.workingLongEdge) {
            out.add("the working resolution (${after.preprocess.workingLongEdge} px)")
        }
        if (before.preprocess.perspectiveCorrect != after.preprocess.perspectiveCorrect) {
            out.add("perspective correction")
        }
        if (before.matte.mode != after.matte.mode) out.add("background separation")
        out.addAll(Knobs.changedBetween(before, after))
        if (before.output.smoothIterations != after.output.smoothIterations) {
            out.add("path smoothing")
        }
        if (before.output.fitError != after.output.fitError) out.add("the curve fitting tolerance")
        if (before.cleanup.closeRadius != after.cleanup.closeRadius ||
            before.cleanup.maxGap != after.cleanup.maxGap
        ) {
            out.add("gap closing")
        }
        if (before.cleanup.pruneSpurs != after.cleanup.pruneSpurs) out.add("spur pruning")
        if (before.cleanup.skeletonize != after.cleanup.skeletonize) out.add("centreline thinning")
        if (before.edge.flow != after.edge.flow) out.add("the flow field")
        return out
    }

    private fun denoiseName(mode: DenoiseMode): String = when (mode) {
        DenoiseMode.AUTO -> "automatic"
        DenoiseMode.NONE -> "off"
        DenoiseMode.BILATERAL -> "bilateral"
        DenoiseMode.MEDIAN -> "median"
        DenoiseMode.ANISOTROPIC -> "anisotropic diffusion"
    }

    private fun list(items: List<String>): String = when (items.size) {
        0 -> "nothing"
        1 -> items[0]
        2 -> "${items[0]} and ${items[1]}"
        else -> items.subList(0, items.size - 1).joinToString(", ") + " and " + items.last()
    }

    private fun percent(v: Float): Int {
        if (!v.isFinite()) return 0
        val p = (v.toDouble() * 100.0).roundToInt()
        return if (p < 0) 0 else if (p > 100) 100 else p
    }
}
