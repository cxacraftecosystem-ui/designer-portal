package com.designprototype.workshop.data

import com.offlinetracer.imaging.PageGrey
import com.offlinetracer.imaging.PagePlate
import com.offlinetracer.imaging.PagePlateOptions
import com.offlinetracer.imaging.PagePoint
import com.offlinetracer.imaging.PageRectify

sealed interface DwPlateResult {

    data class Refusal(val reason: String) : DwPlateResult

    data class Plate(
        val plane: GreyPlane,
        val elapsedMs: Long,
    ) : DwPlateResult
}

data class DwPlateOptions(
    val aspect: Double? = null,
    val maxEdge: Int = DwSketchRectify.RECTIFY_MAX_EDGE_PX,
    val lineArt: Boolean = true,
    val window: Int? = null,
    val k: Double = DwSketchRectify.SAUVOLA_K,
    val r: Double = DwSketchRectify.SAUVOLA_R,
)

internal fun GreyPlane.asPageGrey(): PageGrey = PageGrey(data, width, height)

internal fun PageGrey.asGreyPlane(): GreyPlane = GreyPlane(data, width, height)

internal fun DwPoint.asPagePoint(): PagePoint = PagePoint(x, y)

internal fun PagePoint.asDwPoint(): DwPoint = DwPoint(x, y)

object DwSketchRectify {

    const val RECTIFY_MAX_EDGE_PX = PageRectify.RECTIFY_MAX_EDGE_PX

    const val SAUVOLA_K = PageRectify.SAUVOLA_K

    const val SAUVOLA_R = PageRectify.SAUVOLA_R

    const val SAUVOLA_WINDOW_FRACTION = PageRectify.SAUVOLA_WINDOW_FRACTION

    const val SAUVOLA_MIN_WINDOW = PageRectify.SAUVOLA_MIN_WINDOW

    const val OUTSIDE_VALUE = PageRectify.OUTSIDE_VALUE

    fun orderCorners(points: List<DwPoint>): List<DwPoint>? =
        PageRectify.orderCorners(points.map { it.asPagePoint() })?.map { it.asDwPoint() }

    fun rectifiedSize(
        corners: List<DwPoint>,
        maxEdge: Int = RECTIFY_MAX_EDGE_PX,
        aspect: Double? = null,
    ): Pair<Int, Int>? = PageRectify.rectifiedSize(corners.map { it.asPagePoint() }, maxEdge, aspect)

    fun bilinearSample(plane: GreyPlane, x: Double, y: Double, outside: Double = OUTSIDE_VALUE): Double =
        PageRectify.bilinearSample(plane.asPageGrey(), x, y, outside)

    fun rectifyHomography(corners: List<DwPoint>, width: Int, height: Int): DwHomography? =
        PageRectify.rectifyHomography(corners.map { it.asPagePoint() }, width, height)?.let {
            DwHomography(
                it.h11, it.h12, it.h13,
                it.h21, it.h22, it.h23,
                it.h31, it.h32, it.h33,
            )
        }

    fun rectifyPlane(plane: GreyPlane, corners: List<DwPoint>, width: Int, height: Int): GreyPlane? =
        PageRectify.rectifyPlane(plane.asPageGrey(), corners.map { it.asPagePoint() }, width, height)
            ?.asGreyPlane()

    class DwIntegralPlanes(val sum: DoubleArray, val squares: DoubleArray, val stride: Int)

    fun integralPlanes(plane: GreyPlane): DwIntegralPlanes {
        val tables = PageRectify.integralPlanes(plane.asPageGrey())
        return DwIntegralPlanes(tables.sum, tables.squares, tables.stride)
    }

    fun sauvolaWindow(plane: GreyPlane): Int = PageRectify.sauvolaWindow(plane.asPageGrey())

    fun sauvolaThreshold(
        plane: GreyPlane,
        window: Int = sauvolaWindow(plane),
        k: Double = SAUVOLA_K,
        r: Double = SAUVOLA_R,
    ): GreyPlane = PageRectify.sauvolaThreshold(plane.asPageGrey(), window, k, r).asGreyPlane()

    fun makePlate(plane: GreyPlane, corners: List<DwPoint>, options: DwPlateOptions = DwPlateOptions()): DwPlateResult {
        val startedAt = System.nanoTime()
        val plate = PageRectify.makePlate(
            plane.asPageGrey(),
            corners.map { it.asPagePoint() },
            PagePlateOptions(
                aspect = options.aspect,
                maxEdge = options.maxEdge,
                lineArt = options.lineArt,
                window = options.window,
                k = options.k,
                r = options.r,
            ),
        )
        return when (plate) {
            is PagePlate.Done -> DwPlateResult.Plate(
                plate.plane.asGreyPlane(),
                (System.nanoTime() - startedAt) / 1_000_000,
            )
            PagePlate.NotASheet -> DwPlateResult.Refusal(
                "Those marks don't enclose a sheet. Drag handles to the paper's corners."
            )
            PagePlate.Collinear -> DwPlateResult.Refusal(
                "Corners are in a straight line. Move a handle."
            )
        }
    }
}

internal fun dwOtsuThreshold(plane: GreyPlane): Int = PageRectify.otsuThreshold(plane.asPageGrey())
