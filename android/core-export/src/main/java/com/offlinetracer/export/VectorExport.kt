package com.offlinetracer.export

import com.offlinetracer.vector.LineCap
import com.offlinetracer.vector.LineJoin
import com.offlinetracer.vector.VecDocument
import com.offlinetracer.vector.VecPath
import com.offlinetracer.vector.VecSeg
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.abs
import kotlin.math.floor

internal object JsFormat {

    fun toFixed(v: Double, digits: Int): String {
        val magnitude = BigDecimal(abs(v)).setScale(digits, RoundingMode.HALF_UP).toPlainString()
        return if (v < 0.0) "-$magnitude" else magnitude
    }

    fun trimmed(v: Double, digits: Int): String {
        if (!v.isFinite()) return "0"
        var s = toFixed(v, digits)
        if (s.indexOf('.') >= 0) s = s.trimEnd('0').removeSuffix(".")
        return if (s == "-0") "0" else s
    }

    fun round(x: Double): Double {
        if (!x.isFinite()) return x
        val f = floor(x)
        return if (x - f >= 0.5) f + 1.0 else f
    }

    fun string(v: Double): String {
        if (v.isNaN()) return "NaN"
        if (v.isInfinite()) return if (v > 0.0) "Infinity" else "-Infinity"
        if (v == 0.0) return "0"
        val bd = BigDecimal(v.toString()).stripTrailingZeros()
        val a = abs(v)
        if (a >= 1e21 || a < 1e-6) {
            val digits = bd.unscaledValue().abs().toString()
            val exp = digits.length - 1 - bd.scale()
            val mantissa = if (digits.length == 1) digits else digits[0] + "." + digits.substring(1)
            return (if (v < 0.0) "-" else "") + mantissa + "e" + (if (exp >= 0) "+" else "-") + abs(exp)
        }
        return bd.toPlainString()
    }
}

internal object VectorExport {

    const val TITLE = "Offline Tracer export"

    fun prepare(doc: VecDocument, o: ExportOptions): VecDocument {
        val scaled = if (o.scale == 1f || o.trueScaleMmPerPx != null) doc else ExportGeom.scaleDocument(doc, o.scale, o.scale)
        val background = o.background ?: return scaled
        return VecDocument(scaled.width, scaled.height, scaled.layers, background)
    }

    fun num(v: Double): String = JsFormat.trimmed(v, 3)

    fun num(v: Float): String = num(v.toDouble())

    fun matrixNum(v: Double): String = JsFormat.trimmed(v, 6)

    fun capCode(c: LineCap): Int = when (c) {
        LineCap.ROUND -> 1
        LineCap.SQUARE -> 2
        LineCap.BUTT -> 0
    }

    fun joinCode(j: LineJoin): Int = when (j) {
        LineJoin.ROUND -> 1
        LineJoin.BEVEL -> 2
        LineJoin.MITER -> 0
    }

    fun pathParts(path: VecPath, move: String, line: String, curve: String, close: String): List<String> {
        val parts = ArrayList<String>(path.segments.size + 2)
        parts.add("${num(path.start.x)} ${num(path.start.y)} $move")
        var cur = path.start
        for (seg in path.segments) {
            when (seg) {
                is VecSeg.Line -> parts.add("${num(seg.to.x)} ${num(seg.to.y)} $line")
                is VecSeg.Cubic -> parts.add(
                    "${num(seg.c1.x)} ${num(seg.c1.y)} ${num(seg.c2.x)} ${num(seg.c2.y)} " +
                        "${num(seg.to.x)} ${num(seg.to.y)} $curve"
                )
                is VecSeg.Quad -> {
                    val c1x = cur.x.toDouble() + 2.0 / 3.0 * (seg.c.x.toDouble() - cur.x.toDouble())
                    val c1y = cur.y.toDouble() + 2.0 / 3.0 * (seg.c.y.toDouble() - cur.y.toDouble())
                    val c2x = seg.to.x.toDouble() + 2.0 / 3.0 * (seg.c.x.toDouble() - seg.to.x.toDouble())
                    val c2y = seg.to.y.toDouble() + 2.0 / 3.0 * (seg.c.y.toDouble() - seg.to.y.toDouble())
                    parts.add(
                        "${num(c1x)} ${num(c1y)} ${num(c2x)} ${num(c2y)} ${num(seg.to.x)} ${num(seg.to.y)} $curve"
                    )
                }
            }
            cur = seg.to
        }
        if (path.closed) parts.add(close)
        return parts
    }
}
