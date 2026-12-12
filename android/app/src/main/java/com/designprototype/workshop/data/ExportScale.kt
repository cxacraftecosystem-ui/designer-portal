package com.designprototype.workshop.data

import com.offlinetracer.export.FrameStep
import com.offlinetracer.export.PhotoScale
import com.offlinetracer.export.ScalePlane
import com.offlinetracer.export.TrueScale

object ExportScale {

    const val NOT_TO_SCALE = "Not to scale"

    fun scaleFromReference(referencePixels: Double, lengthMm: Double): PhotoScale? {
        if (!referencePixels.isFinite() || referencePixels <= 0.0) return null
        if (!lengthMm.isFinite() || lengthMm <= 0.0) return null
        val mmPerPx = lengthMm / referencePixels
        return if (TrueScale.isScale(mmPerPx)) PhotoScale(mmPerPx, ScalePlane.PHOTO) else null
    }

    fun exportSizeLabel(widthPx: Double, heightPx: Double, mmPerPx: Double?): String {
        if (!TrueScale.isScale(mmPerPx) || mmPerPx == null) return NOT_TO_SCALE
        if (!widthPx.isFinite() || !heightPx.isFinite() || widthPx <= 0.0 || heightPx <= 0.0) return NOT_TO_SCALE
        return TrueScale.formatPhysicalSize(TrueScale.physicalSize(widthPx, heightPx, mmPerPx))
    }

    fun traceFrameSteps(
        photoWidth: Int,
        photoHeight: Int,
        decodedWidth: Int,
        decodedHeight: Int,
        tracedWidth: Int,
        tracedHeight: Int,
        rectified: Boolean,
    ): List<FrameStep>? {
        if (photoWidth < 1 || photoHeight < 1 || decodedWidth < 1 || decodedHeight < 1) return null
        val steps = mutableListOf<FrameStep>()
        val decodeFactor = maxOf(decodedWidth, decodedHeight).toDouble() / maxOf(photoWidth, photoHeight).toDouble()
        if (decodeFactor != 1.0) steps += FrameStep.Resize(decodeFactor)
        if (tracedWidth != decodedWidth || tracedHeight != decodedHeight) steps += FrameStep.Crop
        steps += TrueScale.engineSteps(rectified)
        return steps
    }

    fun traceWorkingScale(
        scale: PhotoScale?,
        photoWidth: Int,
        photoHeight: Int,
        decodedWidth: Int,
        decodedHeight: Int,
        tracedWidth: Int,
        tracedHeight: Int,
        rectified: Boolean,
    ): Double? {
        if (scale == null) return null
        val steps = traceFrameSteps(
            photoWidth, photoHeight, decodedWidth, decodedHeight, tracedWidth, tracedHeight, rectified,
        ) ?: return null
        return TrueScale.workingScale(scale, steps)
    }
}
