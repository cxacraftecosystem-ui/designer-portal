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

    private val PAINTING = SubjectPreset(
        id = "painting",
        name = "Painting",
        hint = "Suppresses canvas weave and brush texture so the drawn forms survive, not the " +
            "surface.",
        adjust = { p ->
            p.copy(
                preprocess = p.preprocess.copy(
                    denoise = DenoiseMode.BILATERAL,
                    denoiseStrength = 0.7f,
                    claheClip = 1.6f,
                ),
                edge = p.edge.copy(
                    flow = p.edge.flow.copy(
                        sigmaM = 4f,
                    ),
                ),
                cleanup = p.cleanup.copy(
                    minBlobArea = 48,
                ),
            ).sanitized()
        },
    )

    private val POTTERY = SubjectPreset(
        id = "pottery",
        name = "Pottery & ceramics",
        hint = "Favours the long continuous profile of a thrown form, ignores glaze speckle, and " +
            "separates away whatever the pot was standing on.",
        adjust = { p ->
            p.copy(
                preprocess = p.preprocess.copy(
                    denoise = DenoiseMode.BILATERAL,
                    denoiseStrength = 0.6f,
                ),
                matte = separateSubject(p.matte),
                edge = p.edge.copy(
                    flow = p.edge.flow.copy(
                        sigmaM = 5f,
                    ),
                ),
                cleanup = p.cleanup.copy(
                    minBlobArea = 64,
                    maxGap = 20,
                    closeRadius = 2,
                ),
            ).sanitized()
        },
    )

    private val TEXTILE = SubjectPreset(
        id = "textile",
        name = "Textile & weaving",
        hint = "Weave is periodic texture, not line work: anisotropic diffusion removes it before " +
            "any edge detector can trace it.",
        adjust = { p ->
            p.copy(
                preprocess = p.preprocess.copy(
                    denoise = DenoiseMode.ANISOTROPIC,
                    denoiseStrength = 0.85f,
                    claheClip = 1.4f,
                ),
                edge = p.edge.copy(
                    sensitivity = 0.4f,
                    flow = p.edge.flow.copy(
                        sigmaM = 5f,
                        tensorSigma = 3f,
                    ),
                ),
                cleanup = p.cleanup.copy(
                    minBlobArea = 160,
                    pruneSpurs = 6,
                ),
            ).sanitized()
        },
    )

    private val JEWELLERY = SubjectPreset(
        id = "jewellery",
        name = "Jewellery & filigree",
        hint = "Keeps the thinnest detail: Laplacian-of-Gaussian crossings, almost no blob removal, " +
            "and the cloth or tray underneath separated away.",
        adjust = { p ->
            p.copy(
                preprocess = p.preprocess.copy(
                    denoise = DenoiseMode.NONE,
                    claheClip = 2.5f,
                ),
                matte = separateSubject(p.matte),
                edge = p.edge.copy(
                    logSigma = 1.1f,
                    logSlope = 0.012f,
                ),
                cleanup = p.cleanup.copy(
                    minBlobArea = 6,
                    closeRadius = 0,
                    pruneSpurs = 2,
                    removeIsolated = false,
                ),
                output = p.output.copy(
                    simplify = 0.5f,
                    strokeWidth = 0.8f,
                    minPathLength = 2f,
                ),
            ).sanitized()
        },
    )

    private val SCULPTURE = SubjectPreset(
        id = "sculpture",
        name = "Sculpture",
        hint = "Form before surface: heavier smoothing, coarse detail, gaps bridged across shadow, " +
            "and the gallery wall behind the piece separated away.",
        adjust = { p ->
            p.copy(
                preprocess = p.preprocess.copy(
                    denoise = DenoiseMode.BILATERAL,
                    denoiseStrength = 0.6f,
                ),
                matte = separateSubject(p.matte),
                edge = p.edge.copy(
                    sensitivity = 0.45f,
                    flow = p.edge.flow.copy(
                        sigmaM = 5f,
                    ),
                ),
                cleanup = p.cleanup.copy(
                    minBlobArea = 120,
                    maxGap = 24,
                    closeRadius = 2,
                ),
                output = p.output.copy(
                    smoothIterations = 2,
                    simplify = 1.6f,
                ),
            ).sanitized()
        },
    )

    private val ARCHITECTURE = SubjectPreset(
        id = "architecture",
        name = "Architecture",
        hint = "Straight-line bias with corners protected and long bridges across mortar joints and " +
            "glazing bars.",
        adjust = { p ->
            p.copy(
                preprocess = p.preprocess.copy(
                    denoise = DenoiseMode.BILATERAL,
                    denoiseStrength = 0.35f,
                ),
                edge = p.edge.copy(
                    blurSigma = 1.4f,
                ),
                cleanup = p.cleanup.copy(
                    minBlobArea = 48,
                    maxGap = 32,
                    maxBridgeAngle = 35f,
                    pruneSpurs = 6,
                ),
                output = p.output.copy(
                    corner = 150f,
                    smoothIterations = 0,
                    simplify = 2f,
                    fitError = 3f,
                ),
            ).sanitized()
        },
    )

    private val LOGO = SubjectPreset(
        id = "logo",
        name = "Logo & flat graphic",
        hint = "Already bi-level: adaptive thresholding recovers the true strokes, where an edge " +
            "detector would trace both sides of every one and double it.",
        adjust = { p ->
            p.copy(
                preprocess = p.preprocess.copy(
                    denoise = DenoiseMode.NONE,
                    claheEnabled = false,
                ),
                edge = p.edge.copy(
                    useSauvola = true,
                    adaptiveRadius = 21,
                ),
                cleanup = p.cleanup.copy(
                    minBlobArea = 24,
                    skeletonize = false,
                    closeRadius = 1,
                ),
                output = p.output.copy(
                    simplify = 1f,
                    fitError = 1.2f,
                ),
            ).sanitized()
        },
    )

    private val SKETCH = SubjectPreset(
        id = "sketch",
        name = "Sketch & drawing",
        hint = "Scanned pencil or ink: no denoise, no local contrast, and the strokes taken as they " +
            "are.",
        adjust = { p ->
            p.copy(
                preprocess = p.preprocess.copy(
                    denoise = DenoiseMode.MEDIAN,
                    medianRadius = 1,
                    claheEnabled = false,
                ),
                edge = p.edge.copy(
                    useSauvola = true,
                    adaptiveRadius = 15,
                    adaptiveC = 0.02f,
                ),
                cleanup = p.cleanup.copy(
                    minBlobArea = 16,
                    pruneSpurs = 3,
                ),
                output = p.output.copy(
                    simplify = 0.8f,
                    modulateWidth = true,
                    widthScale = 0.9f,
                ),
            ).sanitized()
        },
    )

    private val PHOTO = SubjectPreset(
        id = "photo",
        name = "Photograph",
        hint = "A general photograph: sensor noise removed, local contrast raised, coherent lines " +
            "only.",
        adjust = { p ->
            p.copy(
                preprocess = p.preprocess.copy(
                    denoise = DenoiseMode.BILATERAL,
                    denoiseStrength = 0.5f,
                    claheEnabled = true,
                ),
                edge = p.edge.copy(
                    sensitivity = 0.5f,
                ),
                cleanup = p.cleanup.copy(
                    minBlobArea = 32,
                ),
            ).sanitized()
        },
    )

    private val WOOD_CARVING = SubjectPreset(
        id = "wood-carving",
        name = "Wood carving",
        hint = "Grain runs one way and reads as parallel edges, so diffusion flattens it and the " +
            "flow field is refined harder along the cut lines.",
        adjust = { p ->
            p.copy(
                preprocess = p.preprocess.copy(
                    denoise = DenoiseMode.ANISOTROPIC,
                    denoiseStrength = 0.75f,
                    claheClip = 2.5f,
                ),
                edge = p.edge.copy(
                    sensitivity = 0.45f,
                    flow = p.edge.flow.copy(
                        sigmaM = 4.5f,
                        tensorSigma = 2.5f,
                        etfIterations = 5,
                    ),
                ),
                cleanup = p.cleanup.copy(
                    minBlobArea = 60,
                    closeRadius = 2,
                    pruneSpurs = 5,
                ),
                output = p.output.copy(
                    simplify = 1.15f,
                ),
            ).sanitized()
        },
    )

    private val STONE_CARVING = SubjectPreset(
        id = "stone-carving",
        name = "Stone carving",
        hint = "Stone is low in contrast and heavy in surface texture, so local contrast rises, " +
            "small blobs are dropped and gaps are bridged further.",
        adjust = { p ->
            p.copy(
                preprocess = p.preprocess.copy(
                    denoise = DenoiseMode.ANISOTROPIC,
                    denoiseStrength = 0.8f,
                    claheEnabled = true,
                    claheClip = 3f,
                ),
                edge = p.edge.copy(
                    sensitivity = 0.45f,
                    flow = p.edge.flow.copy(
                        sigmaM = 4f,
                        tensorSigma = 2.5f,
                    ),
                ),
                cleanup = p.cleanup.copy(
                    minBlobArea = 100,
                    closeRadius = 2,
                    maxGap = 18,
                    pruneSpurs = 6,
                ),
            ).sanitized()
        },
    )

    private val METALWORK = SubjectPreset(
        id = "metalwork",
        name = "Metalwork",
        hint = "Polished or hammered metal turns every light into a false edge, so highlights are " +
            "pulled down first, and the surface the piece was set on is separated away.",
        adjust = { p ->
            p.copy(
                preprocess = p.preprocess.copy(
                    denoise = DenoiseMode.BILATERAL,
                    denoiseStrength = 0.7f,
                    brightness = -0.1f,
                    gamma = 1.15f,
                    claheClip = 2.4f,
                    unsharpAmount = 0.2f,
                ),
                matte = separateSubject(p.matte),
                edge = p.edge.copy(
                    sensitivity = 0.47f,
                ),
                cleanup = p.cleanup.copy(
                    minBlobArea = 48,
                ),
            ).sanitized()
        },
    )

    val ALL: List<SubjectPreset> = listOf(
        PAINTING,
        POTTERY,
        TEXTILE,
        JEWELLERY,
        SCULPTURE,
        ARCHITECTURE,
        LOGO,
        SKETCH,
        PHOTO,
        WOOD_CARVING,
        STONE_CARVING,
        METALWORK,
    )

    private val index: Map<String, SubjectPreset> =
        LinkedHashMap<String, SubjectPreset>(ALL.size * 2).apply {
            for (s in ALL) put(s.id, s)
        }

    fun byId(id: String): SubjectPreset? = index[id.trim()]

    fun default(): SubjectPreset = index["photo"] ?: ALL[0]

    private const val TEXTURE_COLOUR_SPLIT = 0.12f

    fun suggestFor(profile: Classify.SourceProfile): SubjectPreset =
        when (Classify.kindOf(profile)) {
            Classify.SourceKind.LINE_ART -> SKETCH
            Classify.SourceKind.FLAT_GRAPHIC -> LOGO
            Classify.SourceKind.TEXTURED ->
                if (profile.saturationSpread < TEXTURE_COLOUR_SPLIT) STONE_CARVING else TEXTILE
            Classify.SourceKind.SMOOTH_OBJECT -> POTTERY
            Classify.SourceKind.PHOTOGRAPH, Classify.SourceKind.UNKNOWN -> PHOTO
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
        val p = (v * 100f).roundToInt()
        return if (p < 0) 0 else if (p > 100) 100 else p
    }
}
