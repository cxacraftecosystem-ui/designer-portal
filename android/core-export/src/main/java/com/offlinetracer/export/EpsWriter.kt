package com.offlinetracer.export

import com.offlinetracer.vector.FillRule
import com.offlinetracer.vector.LineJoin
import com.offlinetracer.vector.VecDocument
import com.offlinetracer.vector.VecPath
import com.offlinetracer.vector.VecShape
import kotlin.math.ceil

object EpsWriter {

    fun export(doc: VecDocument, o: ExportOptions): ByteArray =
        write(VectorExport.prepare(doc, o), o.trueScaleMmPerPx, o.includeMetadata)

    fun write(
        doc: VecDocument,
        mmPerPx: Double?,
        includeMetadata: Boolean,
        title: String = VectorExport.TITLE,
    ): ByteArray {
        val width = maxOf(1.0, doc.width.toDouble())
        val height = maxOf(1.0, doc.height.toDouble())
        val mm = if (TrueScale.isScale(mmPerPx)) mmPerPx else null
        val ptPerPx = if (mm == null) null else TrueScale.pointsFromMm(mm)
        val pageWidth = if (mm == null) width else TrueScale.pointsFromMm(width * mm)
        val pageHeight = if (mm == null) height else TrueScale.pointsFromMm(height * mm)
        val w = VectorExport.num(pageWidth)
        val h = VectorExport.num(pageHeight)
        val lines = ArrayList<String>()
        lines.add("%!PS-Adobe-3.0 EPSF-3.0")
        lines.add(
            if (mm == null) {
                "%%BoundingBox: 0 0 ${JsFormat.string(ceil(width))} ${JsFormat.string(ceil(height))}"
            } else {
                "%%BoundingBox: 0 0 ${boxEdge(pageWidth)} ${boxEdge(pageHeight)}"
            }
        )
        lines.add("%%HiResBoundingBox: 0 0 $w $h")
        if (includeMetadata) {
            lines.add("%%Creator: Offline Tracer")
            lines.add("%%Title: ${psComment(title)}")
            lines.add("%%Note: PostScript has no alpha channel; translucent paint was composited on export.")
        }
        lines.add("%%LanguageLevel: 3")
        lines.add("%%Pages: 1")
        lines.add("%%EndComments")
        lines.add("%%BeginProlog")
        lines.add("/OTsave save def")
        lines.add("%%EndProlog")
        lines.add("%%Page: 1 1")
        lines.add("gsave")
        val background = doc.background
        if (background != null) {
            lines.add(flatten(background, 1.0, null))
            lines.add("newpath 0 0 moveto $w 0 lineto $w $h lineto 0 $h lineto closepath fill")
        }
        lines.add(
            if (ptPerPx == null) {
                "[1 0 0 -1 0 ${VectorExport.num(height)}] concat"
            } else {
                "[${VectorExport.matrixNum(ptPerPx)} 0 0 ${VectorExport.matrixNum(-ptPerPx)} 0 $h] concat"
            }
        )
        for (layer in doc.layers) {
            if (!layer.visible) continue
            for (shape in layer.shapes) shapeOps(lines, shape, layer.opacity.toDouble(), background)
        }
        lines.add("grestore")
        lines.add("showpage")
        lines.add("OTsave restore")
        lines.add("%%EOF")
        return (lines.joinToString("\n") + "\n").toByteArray(Charsets.UTF_8)
    }

    private fun boxEdge(v: Double): String = JsFormat.string(ceil(JsFormat.round(v * 1000.0) / 1000.0))

    private fun comp(v: Double): String =
        VectorExport.num((v.toLong().toInt() and 0xFF) / 255.0)

    private fun psComment(s: String): String {
        val out = StringBuilder(s.length)
        for (c in s) if (c in ' '..'~') out.append(c)
        return out.toString()
    }

    private fun flatten(argb: Int, opacity: Double, background: Int?): String {
        val a = ((argb ushr 24) and 0xFF) / 255.0 * opacity
        val bg = background ?: -1
        val br = (bg ushr 16) and 0xFF
        val bgg = (bg ushr 8) and 0xFF
        val bb = bg and 0xFF
        val r = ((argb ushr 16) and 0xFF) * a + br * (1.0 - a)
        val g = ((argb ushr 8) and 0xFF) * a + bgg * (1.0 - a)
        val b = (argb and 0xFF) * a + bb * (1.0 - a)
        return "${comp(JsFormat.round(r))} ${comp(JsFormat.round(g))} ${comp(JsFormat.round(b))} setrgbcolor"
    }

    private fun shapeOps(lines: MutableList<String>, shape: VecShape, layerOpacity: Double, background: Int?) {
        val style = shape.style
        val opacity = style.opacity.toDouble() * layerOpacity
        val fill = style.fill
        val stroke = style.stroke
        val hasFill = fill != null
        val hasStroke = stroke != null && style.strokeWidth > 0f
        if (!hasFill && !hasStroke) return
        val fillOp = if (style.fillRule == FillRule.EVENODD) "eofill" else "fill"
        if (fill != null && hasStroke) {
            lines.add("gsave")
            lines.addAll(pathOps(shape.path))
            lines.add(flatten(fill, opacity, background))
            lines.add(fillOp)
            lines.add("grestore")
        } else if (fill != null) {
            lines.addAll(pathOps(shape.path))
            lines.add(flatten(fill, opacity, background))
            lines.add(fillOp)
            return
        }
        if (stroke != null && hasStroke) {
            lines.addAll(pathOps(shape.path))
            lines.add(flatten(stroke, opacity, background))
            lines.add("${VectorExport.num(style.strokeWidth)} setlinewidth")
            lines.add("${VectorExport.capCode(style.cap)} setlinecap")
            lines.add("${VectorExport.joinCode(style.join)} setlinejoin")
            if (style.join == LineJoin.MITER) lines.add("${VectorExport.num(style.miterLimit)} setmiterlimit")
            lines.add("stroke")
        }
    }

    private fun pathOps(path: VecPath): List<String> {
        val parts = ArrayList<String>()
        parts.add("newpath")
        parts.addAll(VectorExport.pathParts(path, "moveto", "lineto", "curveto", "closepath"))
        return parts
    }
}
