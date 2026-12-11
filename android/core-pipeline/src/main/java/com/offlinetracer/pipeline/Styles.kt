package com.offlinetracer.pipeline

data class StylePreset(
    val id: String,
    val name: String,
    val description: String,
    val group: String,
    val params: TraceParams,
)

object Styles {

    const val GROUP_LINE_ART = "Line art"
    const val GROUP_DRAWING = "Drawing"
    const val GROUP_TECHNICAL = "Technical"
    const val GROUP_PRINT = "Print & relief"
    const val GROUP_MAKING = "Making"

    private val CLEAN_LINE = StylePreset(
        id = "clean-line",
        name = "Clean line",
        description = "Even-weight coherent contour line with texture suppressed. The default, and the " +
            "safest choice for a photograph of an object.",
        group = GROUP_LINE_ART,
        params = TraceParams(
            styleId = "clean-line",
        ),
    )

    private val PENCIL_SKETCH = StylePreset(
        id = "pencil-sketch",
        name = "Pencil sketch",
        description = "Soft graphite feel: XDoG at a low phi, extra smoothing, and gentle width modulation " +
            "from the distance transform.",
        group = GROUP_DRAWING,
        params = TraceParams(
            preprocess = PreprocessParams(
                denoiseStrength = 0.4f,
            ),
            edge = EdgeParams(
                engine = EdgeEngine.XDOG,
                dogSigma = 1.2f,
                xdogEpsilon = 0.19f,
                xdogPhi = 6f,
            ),
            cleanup = CleanupParams(
                minBlobArea = 16,
                pruneSpurs = 3,
            ),
            output = OutputParams(
                simplify = 0.8f,
                smoothIterations = 2,
                strokeWidth = 1.2f,
                modulateWidth = true,
                widthScale = 0.8f,
            ),
            styleId = "pencil-sketch",
        ),
    )

    private val TECHNICAL_DRAWING = StylePreset(
        id = "technical-drawing",
        name = "Technical drawing",
        description = "Uniform hairline with corners protected and smoothing switched off, from Canny " +
            "edges.",
        group = GROUP_TECHNICAL,
        params = TraceParams(
            edge = EdgeParams(
                engine = EdgeEngine.CANNY,
                blurSigma = 1.4f,
                cannyLow = 0.004f,
                cannyHigh = 0.012f,
            ),
            cleanup = CleanupParams(
                pruneSpurs = 3,
            ),
            output = OutputParams(
                simplify = 0.6f,
                fitError = 0.9f,
                corner = 140f,
                smoothIterations = 0,
                strokeWidth = 0.8f,
            ),
            styleId = "technical-drawing",
        ),
    )

    private val BLUEPRINT = StylePreset(
        id = "blueprint",
        name = "Blueprint",
        description = "The technical line inverted: pale strokes on a deep blue ground.",
        group = GROUP_TECHNICAL,
        params = TraceParams(
            edge = EdgeParams(
                engine = EdgeEngine.CANNY,
                blurSigma = 1.4f,
                cannyLow = 0.004f,
                cannyHigh = 0.012f,
            ),
            cleanup = CleanupParams(
                pruneSpurs = 3,
            ),
            output = OutputParams(
                simplify = 0.6f,
                fitError = 0.9f,
                corner = 140f,
                smoothIterations = 0,
                strokeWidth = 0.9f,
                strokeColor = 0xFFDCE8FF.toInt(),
                background = 0xFF0B2A4A.toInt(),
            ),
            styleId = "blueprint",
        ),
    )

    private val TATTOO_OUTLINE = StylePreset(
        id = "tattoo-outline",
        name = "Tattoo outline",
        description = "Bold closed outlines with heavy simplification. Small detail is dropped.",
        group = GROUP_DRAWING,
        params = TraceParams(
            edge = EdgeParams(
                engine = EdgeEngine.XDOG,
                dogSigma = 1.4f,
                xdogPhi = 40f,
            ),
            cleanup = CleanupParams(
                minBlobArea = 120,
                closeRadius = 2,
                skeletonize = false,
                fillHolesUpTo = 64,
            ),
            output = OutputParams(
                vectorMode = VectorModeParam.OUTLINE,
                simplify = 2.4f,
                fitError = 2.4f,
                strokeWidth = 2.6f,
                minPathLength = 12f,
                fillClosed = true,
            ),
            styleId = "tattoo-outline",
        ),
    )

    private val MANDALA = StylePreset(
        id = "mandala",
        name = "Mandala",
        description = "Keeps fine radial detail: Laplacian-of-Gaussian thin lines with blob removal almost " +
            "off.",
        group = GROUP_PRINT,
        params = TraceParams(
            edge = EdgeParams(
                engine = EdgeEngine.LOG,
                logSigma = 1.1f,
                logSlope = 0.01f,
            ),
            cleanup = CleanupParams(
                minBlobArea = 8,
                removeIsolated = false,
                closeRadius = 0,
                pruneSpurs = 2,
            ),
            output = OutputParams(
                simplify = 0.5f,
                strokeWidth = 1f,
                minPathLength = 6f,
            ),
            styleId = "mandala",
        ),
    )

    private val COMIC = StylePreset(
        id = "comic",
        name = "Comic",
        description = "Hard XDoG lines with filled black masses.",
        group = GROUP_DRAWING,
        params = TraceParams(
            edge = EdgeParams(
                engine = EdgeEngine.XDOG,
                xdogEpsilon = 0.185f,
                xdogPhi = 120f,
            ),
            cleanup = CleanupParams(
                minBlobArea = 40,
                closeRadius = 2,
                skeletonize = false,
                fillHolesUpTo = 32,
            ),
            output = OutputParams(
                vectorMode = VectorModeParam.OUTLINE,
                simplify = 1.4f,
                fitError = 1.8f,
                strokeWidth = 1.8f,
                fillClosed = true,
            ),
            styleId = "comic",
        ),
    )

    private val ARCHITECTURAL = StylePreset(
        id = "architectural",
        name = "Architectural",
        description = "Straight-line bias, aggressive corner preservation and long gap bridging.",
        group = GROUP_TECHNICAL,
        params = TraceParams(
            edge = EdgeParams(
                engine = EdgeEngine.CANNY,
                blurSigma = 1.4f,
                cannyLow = 0.004f,
                cannyHigh = 0.012f,
            ),
            cleanup = CleanupParams(
                minBlobArea = 48,
                maxGap = 28,
                maxBridgeAngle = 35f,
                pruneSpurs = 6,
            ),
            output = OutputParams(
                simplify = 2f,
                fitError = 3f,
                corner = 150f,
                smoothIterations = 0,
                strokeWidth = 1.2f,
            ),
            styleId = "architectural",
        ),
    )

    private val CONTINUOUS_LINE = StylePreset(
        id = "continuous-line",
        name = "Continuous line",
        description = "One long path where possible: stroke ends joined as far as they will go, and the " +
            "largest shape only.",
        group = GROUP_LINE_ART,
        params = TraceParams(
            edge = EdgeParams(
                flow = FlowSettings(
                    sigmaM = 6f,
                ),
            ),
            cleanup = CleanupParams(
                minBlobArea = 64,
                maxGap = 48,
                maxBridgeAngle = 90f,
                pruneSpurs = 8,
                keepLargest = 1,
            ),
            output = OutputParams(
                simplify = 1.6f,
                smoothIterations = 2,
                minPathLength = 24f,
            ),
            styleId = "continuous-line",
        ),
    )

    private val SINGLE_STROKE = StylePreset(
        id = "single-stroke",
        name = "Single stroke",
        description = "Pen-plotter output: one pass per stroke, uniform width, no fills, tiny paths " +
            "dropped.",
        group = GROUP_LINE_ART,
        params = TraceParams(
            edge = EdgeParams(
                engine = EdgeEngine.ADAPTIVE,
                adaptiveC = 0.03f,
            ),
            cleanup = CleanupParams(
                minBlobArea = 32,
                pruneSpurs = 5,
            ),
            output = OutputParams(
                simplify = 1.2f,
                strokeWidth = 1f,
                minPathLength = 8f,
            ),
            styleId = "single-stroke",
        ),
    )

    private val CALLIGRAPHY = StylePreset(
        id = "calligraphy",
        name = "Calligraphy",
        description = "Thick-and-thin from the distance transform, with tapered ends.",
        group = GROUP_DRAWING,
        params = TraceParams(
            edge = EdgeParams(
                flow = FlowSettings(
                    sigmaM = 4f,
                ),
            ),
            output = OutputParams(
                simplify = 0.8f,
                smoothIterations = 2,
                strokeWidth = 2f,
                modulateWidth = true,
                widthScale = 1.2f,
            ),
            styleId = "calligraphy",
        ),
    )

    private val WOODCUT = StylePreset(
        id = "woodcut",
        name = "Woodcut",
        description = "High-contrast chunky shapes with thick outlines.",
        group = GROUP_PRINT,
        params = TraceParams(
            preprocess = PreprocessParams(
                claheClip = 3f,
                contrast = 0.45f,
            ),
            edge = EdgeParams(
                engine = EdgeEngine.XDOG,
                dogSigma = 1.8f,
                xdogEpsilon = 0.183f,
                xdogPhi = 200f,
            ),
            cleanup = CleanupParams(
                minBlobArea = 150,
                closeRadius = 3,
                openRadius = 1,
                skeletonize = false,
                fillHolesUpTo = 128,
            ),
            output = OutputParams(
                vectorMode = VectorModeParam.OUTLINE,
                simplify = 2.8f,
                fitError = 3.2f,
                strokeWidth = 3f,
                minPathLength = 16f,
                fillClosed = true,
            ),
            styleId = "woodcut",
        ),
    )

    private val STENCIL = StylePreset(
        id = "stencil",
        name = "Stencil",
        description = "Closed regions with small holes filled and gaps bridged, so the cut stays in one " +
            "piece.",
        group = GROUP_MAKING,
        params = TraceParams(
            edge = EdgeParams(
                engine = EdgeEngine.ADAPTIVE,
                adaptiveRadius = 21,
            ),
            cleanup = CleanupParams(
                minBlobArea = 200,
                closeRadius = 3,
                maxGap = 20,
                skeletonize = false,
                fillHolesUpTo = 256,
            ),
            output = OutputParams(
                vectorMode = VectorModeParam.OUTLINE,
                simplify = 2f,
                fitError = 2.4f,
                minPathLength = 20f,
            ),
            styleId = "stencil",
        ),
    )

    private val SILHOUETTE = StylePreset(
        id = "silhouette",
        name = "Silhouette",
        description = "Filled solid, largest components only, no interior detail.",
        group = GROUP_MAKING,
        params = TraceParams(
            edge = EdgeParams(
                engine = EdgeEngine.ADAPTIVE,
                adaptiveRadius = 31,
                adaptiveC = 0.01f,
            ),
            cleanup = CleanupParams(
                minBlobArea = 400,
                closeRadius = 4,
                skeletonize = false,
                fillHolesUpTo = 67108864,
                keepLargest = 3,
            ),
            output = OutputParams(
                vectorMode = VectorModeParam.OUTLINE,
                simplify = 2.4f,
                fitError = 2.8f,
                minPathLength = 24f,
                fillClosed = true,
            ),
            styleId = "silhouette",
        ),
    )

    private val ENGRAVING = StylePreset(
        id = "engraving",
        name = "Engraving",
        description = "Fine dense line work: high sensitivity, minimal blob removal, thin uniform strokes.",
        group = GROUP_PRINT,
        params = TraceParams(
            edge = EdgeParams(
                sensitivity = 0.75f,
                xdogEpsilon = 0.138f,
                flow = FlowSettings(
                    sigmaC = 0.8f,
                    sigmaM = 2f,
                ),
            ),
            cleanup = CleanupParams(
                minBlobArea = 6,
                closeRadius = 0,
                pruneSpurs = 2,
            ),
            output = OutputParams(
                simplify = 0.5f,
                fitError = 1f,
                smoothIterations = 0,
                strokeWidth = 0.7f,
                minPathLength = 6f,
            ),
            styleId = "engraving",
        ),
    )

    private val COLOURING_BOOK = StylePreset(
        id = "colouring-book",
        name = "Colouring book",
        description = "Closed regions with every gap bridged, so a bucket fill cannot leak.",
        group = GROUP_MAKING,
        params = TraceParams(
            edge = EdgeParams(
                sensitivity = 0.45f,
            ),
            cleanup = CleanupParams(
                minBlobArea = 64,
                closeRadius = 2,
                maxGap = 24,
                maxBridgeAngle = 80f,
                skeletonize = false,
            ),
            output = OutputParams(
                vectorMode = VectorModeParam.OUTLINE,
                simplify = 1.6f,
                fitError = 2f,
                minPathLength = 10f,
            ),
            styleId = "colouring-book",
        ),
    )

    private val EMBROIDERY = StylePreset(
        id = "embroidery",
        name = "Embroidery",
        description = "Heavily simplified centrelines with short paths dropped, so no stitch is shorter " +
            "than a needle.",
        group = GROUP_MAKING,
        params = TraceParams(
            edge = EdgeParams(
                sensitivity = 0.45f,
            ),
            cleanup = CleanupParams(
                minBlobArea = 120,
                maxGap = 16,
                pruneSpurs = 8,
            ),
            output = OutputParams(
                simplify = 3f,
                fitError = 3.5f,
                smoothIterations = 2,
                strokeWidth = 1.4f,
                minPathLength = 24f,
            ),
            styleId = "embroidery",
        ),
    )

    private val LASER_CUT = StylePreset(
        id = "laser-cut",
        name = "Laser cut",
        description = "Closed paths only and hairline strokes, with no open geometry a cutter would refuse.",
        group = GROUP_MAKING,
        params = TraceParams(
            edge = EdgeParams(
                engine = EdgeEngine.ADAPTIVE,
                adaptiveRadius = 25,
            ),
            cleanup = CleanupParams(
                minBlobArea = 250,
                closeRadius = 3,
                maxGap = 16,
                skeletonize = false,
                fillHolesUpTo = 512,
            ),
            output = OutputParams(
                vectorMode = VectorModeParam.OUTLINE,
                simplify = 1.6f,
                fitError = 2f,
                strokeWidth = 0.25f,
                minPathLength = 16f,
            ),
            styleId = "laser-cut",
        ),
    )

    private val CRAFT_PATTERN = StylePreset(
        id = "craft-pattern",
        name = "Craft pattern",
        description = "Mid-simplification outlines sized for transfer printing.",
        group = GROUP_MAKING,
        params = TraceParams(
            edge = EdgeParams(
                engine = EdgeEngine.XDOG,
                xdogPhi = 60f,
            ),
            cleanup = CleanupParams(
                minBlobArea = 100,
                closeRadius = 2,
                skeletonize = false,
                fillHolesUpTo = 64,
            ),
            output = OutputParams(
                vectorMode = VectorModeParam.OUTLINE,
                simplify = 1.8f,
                fitError = 2.2f,
                minPathLength = 12f,
            ),
            styleId = "craft-pattern",
        ),
    )

    private val MINIMAL = StylePreset(
        id = "minimal",
        name = "Minimal",
        description = "Extreme simplification: the fewest paths that still read as the subject.",
        group = GROUP_LINE_ART,
        params = TraceParams(
            edge = EdgeParams(
                sensitivity = 0.35f,
                xdogEpsilon = 0.064f,
                flow = FlowSettings(
                    sigmaM = 5f,
                ),
            ),
            cleanup = CleanupParams(
                minBlobArea = 300,
                closeRadius = 2,
                maxGap = 24,
                pruneSpurs = 10,
            ),
            output = OutputParams(
                simplify = 4f,
                fitError = 5f,
                smoothIterations = 2,
                strokeWidth = 2f,
                minPathLength = 40f,
            ),
            styleId = "minimal",
        ),
    )

    val ALL: List<StylePreset> = listOf(
        CLEAN_LINE,
        PENCIL_SKETCH,
        TECHNICAL_DRAWING,
        BLUEPRINT,
        TATTOO_OUTLINE,
        MANDALA,
        COMIC,
        ARCHITECTURAL,
        CONTINUOUS_LINE,
        SINGLE_STROKE,
        CALLIGRAPHY,
        WOODCUT,
        STENCIL,
        SILHOUETTE,
        ENGRAVING,
        COLOURING_BOOK,
        EMBROIDERY,
        LASER_CUT,
        CRAFT_PATTERN,
        MINIMAL,
    )

    private val index: Map<String, StylePreset> = LinkedHashMap<String, StylePreset>(ALL.size * 2).apply {
        for (s in ALL) put(s.id, s)
    }

    fun byId(id: String): StylePreset? = index[id.trim()]

    fun default(): StylePreset = index[Limits.DEFAULT_STYLE_ID] ?: ALL[0]

    fun groups(): List<String> {
        val out = ArrayList<String>(4)
        for (s in ALL) if (!out.contains(s.group)) out.add(s.group)
        return out
    }

    fun inGroup(group: String): List<StylePreset> {
        val out = ArrayList<StylePreset>(ALL.size)
        for (s in ALL) if (s.group == group) out.add(s)
        return out
    }
}
