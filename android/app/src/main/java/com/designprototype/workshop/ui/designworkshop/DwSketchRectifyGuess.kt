package com.designprototype.workshop.ui.designworkshop

import com.designprototype.workshop.data.DwPoint
import com.designprototype.workshop.data.GreyPlane
import com.designprototype.workshop.data.asDwPoint
import com.designprototype.workshop.data.asPageGrey
import com.designprototype.workshop.data.asPagePoint
import com.offlinetracer.imaging.PageCornerGuess

internal data class DwCornerGuess(
    val corners: List<DwPoint>,
    val fill: Double,
    val frameShare: Double,
    val edgeSupport: Double,
)

internal const val DW_GUESS_EDGE_PX = PageCornerGuess.GUESS_EDGE_PX

internal const val DW_GUESS_MIN_FILL = PageCornerGuess.MIN_FILL

internal const val DW_GUESS_MIN_FRAME_SHARE = PageCornerGuess.MIN_FRAME_SHARE

internal const val DW_GUESS_MIN_EDGE_SUPPORT = PageCornerGuess.MIN_EDGE_SUPPORT

internal const val DW_GUESS_MIN_CONTRAST = PageCornerGuess.MIN_CONTRAST

internal const val DW_GUESS_CLOSE_FRACTION = PageCornerGuess.CLOSE_FRACTION

internal const val DW_EDGE_SAMPLES = PageCornerGuess.EDGE_SAMPLES

internal fun dwEdgeSupport(
    corners: List<DwPoint>,
    bright: ByteArray,
    width: Int,
    height: Int,
    samples: Int = DW_EDGE_SAMPLES,
): Double = PageCornerGuess.edgeSupport(corners.map { it.asPagePoint() }, bright, width, height, samples)

internal fun dwGuessSheetCorners(plane: GreyPlane): DwCornerGuess? {
    val found = PageCornerGuess.guess(plane.asPageGrey()) ?: return null
    return DwCornerGuess(
        corners = found.corners.map { it.asDwPoint() },
        fill = found.fill,
        frameShare = found.frameShare,
        edgeSupport = found.edgeSupport,
    )
}
