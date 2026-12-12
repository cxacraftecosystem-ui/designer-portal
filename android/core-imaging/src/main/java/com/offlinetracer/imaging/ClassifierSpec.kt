package com.offlinetracer.imaging

object ClassifierSpec {
    const val PROXY_LONG_EDGE = 512
    const val EDGE_SIGMA = 1.0
    const val ORIENTATION_SIGMA = 1.0
    const val ORIENTATION_BINS = 36
    const val ORIENTATION_FLOOR = 1e-06
    const val LINE_ART_BIMODALITY = 0.75
    const val LINE_ART_DARK_MODE = 0.35
    const val LINE_ART_LIGHT_MODE = 0.65
    const val LINE_ART_STROKE_CONSISTENCY = 0.6
    const val LINE_ART_MAX_COVERAGE = 0.3
    const val HIGH_TEXTURE_EDGE_DENSITY = 0.18
    const val FLAT_GRAPHIC_ENTROPY = 0.72
    const val FLAT_GRAPHIC_MAX_COLOURS = 16
    const val TEXTURE_LOCAL_STDDEV = 0.06
    const val TEXTURE_RADIUS = 3
    const val BLANK_RANGE = 0.00784313725490196
    const val BORDER_BAND_FRACTION = 0.06
    const val RING_SPREAD_FULL = 32.0
    const val RING_TOLERANCE_BASE = 14.0
    const val RING_TOLERANCE_GAIN = 2.5
    const val RING_TOLERANCE_MAX = 96.0
    const val CLEAN_BACKGROUND = 0.62
    const val MIN_SUBJECT_COVERAGE = 0.02
    const val MAX_SUBJECT_COVERAGE = 0.75

    val STYLES: Map<String, String> = mapOf(
        "UNKNOWN" to "clean-line",
        "LINE_ART" to "single-stroke",
        "FLAT_GRAPHIC" to "stencil",
        "TEXTURED" to "minimal",
        "SMOOTH_OBJECT" to "silhouette",
        "PHOTOGRAPH" to "clean-line",
    )
}
