package com.designprototype.workshop.ui.designworkshop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import com.designprototype.workshop.data.ExportScale
import com.offlinetracer.export.PhotoScale
import com.offlinetracer.export.TrueScale

object DwPhotoScales {

    private val scales = mutableStateMapOf<String, PhotoScale>()

    fun of(photoId: String): PhotoScale? = if (photoId.isBlank()) null else scales[photoId]

    fun set(photoId: String, scale: PhotoScale?) {
        if (photoId.isBlank()) return
        if (scale == null) scales.remove(photoId) else scales[photoId] = scale
    }
}

private class DwScaleEmission {
    var photoId: String? = null
    var mmPerPx: Double? = null
}

@Composable
internal fun DwPhotoScaleEmitter(photoId: String, scale: PhotoScale?) {
    val last = remember { DwScaleEmission() }
    val mmPerPx = scale?.mmPerPx
    LaunchedEffect(photoId, mmPerPx) {
        if (last.photoId != photoId) {
            last.photoId = photoId
            last.mmPerPx = null
            if (mmPerPx == null) return@LaunchedEffect
        } else if (last.mmPerPx == mmPerPx) {
            return@LaunchedEffect
        }
        last.mmPerPx = mmPerPx
        DwPhotoScales.set(photoId, scale)
    }
}

fun dwTraceResultMmPerPx(photoId: String, result: DwTraceResult): Double? =
    ExportScale.traceWorkingScale(
        scale = DwPhotoScales.of(photoId),
        photoWidth = result.photoWidth,
        photoHeight = result.photoHeight,
        decodedWidth = result.decodedWidth,
        decodedHeight = result.decodedHeight,
        tracedWidth = result.width,
        tracedHeight = result.height,
        rectified = result.rectified,
    )

fun dwTraceSlotMmPerPx(slot: DwTraceExportSlot): Double? = dwTraceResultMmPerPx(slot.photoId, slot.result)

fun dwTraceScaledSvg(
    svg: String,
    geometry: DwTraceGeometry?,
    width: Int,
    height: Int,
    background: Int?,
    mmPerPx: Double?,
): String {
    if (mmPerPx == null || !TrueScale.isScale(mmPerPx) || geometry == null) return svg
    val built = runCatching { dwTraceKotlinDocumentOf(geometry, width, height, background) }.getOrNull()
        ?: return svg
    return dwTraceKotlinSvgOf(built.document, mmPerPx).svg
}
