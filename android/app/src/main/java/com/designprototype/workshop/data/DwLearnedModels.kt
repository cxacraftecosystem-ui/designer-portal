package com.designprototype.workshop.data

import com.offlinetracer.models.DenoiseProbe
import com.offlinetracer.models.LearnedCleanPhoto

enum class DwLearnedStep {
    DOWNLOAD,

    DOWNLOADING,

    READY,
}

fun dwLearnedOfferedIds(
    listing: DwModelArtifactListing?,
    remembered: Set<String>,
    measurement: DwDeviceMeasurement,
    installedIds: Set<String> = emptySet(),
): Set<String> {
    if (listing != null) {
        return dwImageModelOffers(listing, measurement)
            .filterIsInstance<DwImageModelOffer.Offered>()
            .map { it.model.artifactId }
            .toSet()
    }
    return DW_IMAGE_MODELS
        .filter { it.artifactId in remembered }
        .filter { model ->
            val here = if (model.artifactId in installedIds) model.file.bytes else 0L
            dwImageModelRefusal(model, measurement, alreadyHereBytes = here) == null
        }
        .map { it.artifactId }
        .toSet()
}

fun dwLearnedStep(offered: Boolean, installed: Boolean, downloading: Boolean): DwLearnedStep? = when {
    !offered -> null
    installed -> DwLearnedStep.READY
    downloading -> DwLearnedStep.DOWNLOADING
    else -> DwLearnedStep.DOWNLOAD
}

fun dwLearnedEdgesShouldLoad(offered: Boolean, installed: Boolean): Boolean = offered && installed

fun dwLearnedDenoiseStep(
    offered: Boolean,
    installed: Boolean,
    downloading: Boolean,
    probe: DenoiseProbe?,
    beneficial: Boolean = LearnedCleanPhoto.BENEFICIAL,
): DwLearnedStep? {
    if (!beneficial) return null
    val step = dwLearnedStep(offered, installed, downloading) ?: return null
    if (step != DwLearnedStep.READY) return step
    return if (LearnedCleanPhoto.offered(probe, beneficial)) DwLearnedStep.READY else null
}

fun dwLearnedProgress(received: Long, total: Long): Float =
    if (total <= 0L) 0f else (received.toDouble() / total.toDouble()).coerceIn(0.0, 1.0).toFloat()

fun dwLearnedDownloadLine(received: Long, total: Long): String =
    "${dwBytesLabel(received)} of ${dwBytesLabel(total)}"

fun dwLearnedTileLine(done: Int, total: Int): String = "Tile $done of $total"
