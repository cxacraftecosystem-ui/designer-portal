package com.offlinetracer.pipeline

import kotlinx.serialization.Serializable

object Knobs {

    const val EDGE_SENSITIVITY = KnobNames.EDGE_SENSITIVITY
    const val STROKE_WIDTH = KnobNames.STROKE_WIDTH
    const val SIMPLIFY = KnobNames.SIMPLIFY
    const val CORNER = KnobNames.CORNER
    const val MIN_PATH_LENGTH = KnobNames.MIN_PATH_LENGTH
    const val MIN_BLOB_AREA = KnobNames.MIN_BLOB_AREA

    val ALL: List<String> = KnobNames.ALL

    fun restore(user: TraceParams, applied: TraceParams, names: Set<String>): TraceParams {
        if (names.isEmpty()) return applied
        var out = applied
        if (EDGE_SENSITIVITY in names) {
            out = out.copy(edge = out.edge.copy(sensitivity = user.edge.sensitivity))
        }
        if (STROKE_WIDTH in names) {
            out = out.copy(output = out.output.copy(strokeWidth = user.output.strokeWidth))
        }
        if (SIMPLIFY in names) {
            out = out.copy(output = out.output.copy(simplify = user.output.simplify))
        }
        if (CORNER in names) {
            out = out.copy(output = out.output.copy(corner = user.output.corner))
        }
        if (MIN_PATH_LENGTH in names) {
            out = out.copy(output = out.output.copy(minPathLength = user.output.minPathLength))
        }
        if (MIN_BLOB_AREA in names) {
            out = out.copy(cleanup = out.cleanup.copy(minBlobArea = user.cleanup.minBlobArea))
        }
        return out
    }

    fun changedBetween(a: TraceParams, b: TraceParams): List<String> {
        val out = ArrayList<String>(ALL.size)
        if (a.edge.sensitivity != b.edge.sensitivity) out.add(EDGE_SENSITIVITY)
        if (a.output.strokeWidth != b.output.strokeWidth) out.add(STROKE_WIDTH)
        if (a.output.simplify != b.output.simplify) out.add(SIMPLIFY)
        if (a.output.corner != b.output.corner) out.add(CORNER)
        if (a.output.minPathLength != b.output.minPathLength) out.add(MIN_PATH_LENGTH)
        if (a.cleanup.minBlobArea != b.cleanup.minBlobArea) out.add(MIN_BLOB_AREA)
        return out
    }
}

@Serializable
data class TraceParams(
    val preprocess: PreprocessParams = PreprocessParams(),
    val matte: MatteParams = MatteParams(),
    val edge: EdgeParams = EdgeParams(),
    val cleanup: CleanupParams = CleanupParams(),
    val output: OutputParams = OutputParams(),
    val auto: AutoParams = AutoParams(),
    val styleId: String = Limits.DEFAULT_STYLE_ID,
) {
    fun sanitized(): TraceParams = TraceParams(
        preprocess = preprocess.sanitized(),
        matte = matte.sanitized(),
        edge = edge.sanitized(),
        cleanup = cleanup.sanitized(),
        output = output.sanitized(),
        auto = auto.sanitized(),
        styleId = styleId.trim().ifEmpty { Limits.DEFAULT_STYLE_ID },
    )
}
