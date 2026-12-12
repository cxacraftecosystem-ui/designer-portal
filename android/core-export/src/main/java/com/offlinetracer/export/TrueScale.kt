package com.offlinetracer.export

enum class ScalePlane { PHOTO, RECTIFIED }

data class PhotoScale(val mmPerPx: Double, val plane: ScalePlane)

sealed interface FrameStep {
    data object Crop : FrameStep
    data class Resize(val factor: Double) : FrameStep
    data object Rectify : FrameStep
}

data class PhysicalSize(val widthMm: Double, val heightMm: Double)

object TrueScale {

    const val MM_PER_INCH = 25.4

    const val POINTS_PER_INCH = 72.0

    const val FLATTEN_MM = 0.1

    fun isScale(mmPerPx: Double?): Boolean = mmPerPx != null && mmPerPx.isFinite() && mmPerPx > 0.0

    fun workingScale(scale: PhotoScale?, steps: List<FrameStep>): Double? {
        if (scale == null || !isScale(scale.mmPerPx)) return null
        var from = 0
        if (scale.plane == ScalePlane.RECTIFIED) {
            var last = -1
            for (i in steps.indices) if (steps[i] is FrameStep.Rectify) last = i
            if (last < 0) return null
            from = last + 1
        }
        var mm = scale.mmPerPx
        for (i in from until steps.size) {
            when (val step = steps[i]) {
                is FrameStep.Rectify -> return null
                is FrameStep.Resize -> {
                    if (!step.factor.isFinite() || step.factor <= 0.0) return null
                    mm /= step.factor
                }
                is FrameStep.Crop -> Unit
            }
        }
        return if (isScale(mm)) mm else null
    }

    fun engineSteps(rectified: Boolean): List<FrameStep> =
        if (rectified) listOf(FrameStep.Rectify) else emptyList()

    fun physicalSize(widthPx: Double, heightPx: Double, mmPerPx: Double): PhysicalSize =
        PhysicalSize(widthPx * mmPerPx, heightPx * mmPerPx)

    fun pointsFromMm(mm: Double): Double = mm * POINTS_PER_INCH / MM_PER_INCH

    fun formatPhysicalSize(size: PhysicalSize): String =
        "${sizeLabel(size.widthMm)} × ${sizeLabel(size.heightMm)} mm"

    private fun sizeLabel(mm: Double): String {
        val rounded = if (mm < 10.0) JsFormat.round(mm * 10.0) / 10.0 else JsFormat.round(mm)
        return JsFormat.string(rounded)
    }
}
