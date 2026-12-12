package com.offlinetracer.export

import com.offlinetracer.vector.FillRule
import com.offlinetracer.vector.LineCap
import com.offlinetracer.vector.LineJoin
import com.offlinetracer.vector.VecDocument
import com.offlinetracer.vector.VecLayer
import com.offlinetracer.vector.VecPath
import com.offlinetracer.vector.VecPoint
import com.offlinetracer.vector.VecSeg
import com.offlinetracer.vector.VecShape
import java.io.ByteArrayOutputStream
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.abs
import kotlin.math.ceil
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

internal object TrueScaleExport {

    const val TITLE = "Offline Tracer export"

    fun prepare(doc: VecDocument, o: ExportOptions): VecDocument {
        val background = o.background ?: return doc
        return VecDocument(doc.width, doc.height, doc.layers, background)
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

internal object TrueScaleDxf {

    private const val DEFAULT_FLATTEN = 0.25f

    private const val INSUNITS_MILLIMETRES = "4"

    fun write(doc: VecDocument, mm: Double): ByteArray {
        val height = maxOf(1.0, doc.height.toDouble())
        val regionFlatten = (TrueScale.FLATTEN_MM / mm).toFloat()
        val out = ArrayList<String>(1024)

        val layerNames = ArrayList<String>()
        val shapeLayers = ArrayList<List<String>>(doc.layers.size)
        for (li in doc.layers.indices) {
            val names = colourLayerNames(doc.layers[li], dxfName(doc.layers[li].name, li))
            shapeLayers.add(names)
            for (name in names) if (!layerNames.contains(name)) layerNames.add(name)
        }

        pair(out, 0, "SECTION")
        pair(out, 2, "HEADER")
        pair(out, 9, "\$ACADVER")
        pair(out, 1, "AC1009")
        pair(out, 9, "\$INSUNITS")
        pair(out, 70, INSUNITS_MILLIMETRES)
        pair(out, 9, "\$INSBASE")
        pair(out, 10, "0.0")
        pair(out, 20, "0.0")
        pair(out, 30, "0.0")
        pair(out, 9, "\$EXTMIN")
        pair(out, 10, "0.0")
        pair(out, 20, "0.0")
        pair(out, 30, "0.0")
        pair(out, 9, "\$EXTMAX")
        pair(out, 10, num(doc.width.toDouble() * mm))
        pair(out, 20, num(height * mm))
        pair(out, 30, "0.0")
        pair(out, 0, "ENDSEC")

        pair(out, 0, "SECTION")
        pair(out, 2, "TABLES")
        pair(out, 0, "TABLE")
        pair(out, 2, "LAYER")
        pair(out, 70, maxOf(1, layerNames.size).toString())
        if (layerNames.isEmpty()) {
            writeLayerRecord(out, "0")
        } else {
            for (name in layerNames) writeLayerRecord(out, name)
        }
        pair(out, 0, "ENDTAB")
        pair(out, 0, "ENDSEC")

        pair(out, 0, "SECTION")
        pair(out, 2, "ENTITIES")
        for (li in doc.layers.indices) {
            val layer = doc.layers[li]
            if (!layer.visible) continue
            val names = shapeLayers[li]
            for (si in layer.shapes.indices) {
                val shape = layer.shapes[si]
                val pts = shape.path.flatten(if (shape.style.fill != null) regionFlatten else DEFAULT_FLATTEN)
                if (pts.size < 2) continue
                writePolyline(out, names[si], pts, shape.path.closed, height, mm)
            }
        }
        pair(out, 0, "ENDSEC")
        pair(out, 0, "EOF")
        return (out.joinToString("\r\n") + "\r\n").toByteArray(Charsets.UTF_8)
    }

    private fun pair(out: MutableList<String>, code: Int, value: String) {
        out.add(code.toString())
        out.add(value)
    }

    private fun num(v: Double): String = if (!v.isFinite()) "0.0" else JsFormat.toFixed(v, 6)

    private fun writeLayerRecord(out: MutableList<String>, name: String) {
        pair(out, 0, "LAYER")
        pair(out, 2, name)
        pair(out, 70, "0")
        pair(out, 62, "7")
        pair(out, 6, "CONTINUOUS")
    }

    private fun writePolyline(
        out: MutableList<String>,
        layer: String,
        pts: List<VecPoint>,
        closed: Boolean,
        height: Double,
        mm: Double,
    ) {
        pair(out, 0, "POLYLINE")
        pair(out, 8, layer)
        pair(out, 66, "1")
        pair(out, 70, if (closed) "1" else "0")
        pair(out, 10, "0.0")
        pair(out, 20, "0.0")
        pair(out, 30, "0.0")
        for (p in pts) {
            pair(out, 0, "VERTEX")
            pair(out, 8, layer)
            pair(out, 10, num(p.x.toDouble() * mm))
            pair(out, 20, num((height - p.y.toDouble()) * mm))
            pair(out, 30, "0.0")
        }
        pair(out, 0, "SEQEND")
        pair(out, 8, layer)
    }

    private fun hex6(argb: Int): String = Integer.toHexString(argb and 0xFFFFFF).uppercase().padStart(6, '0')

    private fun colourLayerNames(layer: VecLayer, base: String): List<String> {
        val fills = ArrayList<Int>()
        for (shape in layer.shapes) {
            val fill = shape.style.fill
            if (fill != null && !fills.contains(fill)) fills.add(fill)
        }
        val split = fills.size > 1
        val stem = base.take(24)
        return layer.shapes.map { shape ->
            val fill = shape.style.fill
            if (split && fill != null) "${stem}_${hex6(fill)}" else base
        }
    }

    private fun dxfName(name: String, index: Int): String {
        val out = StringBuilder(31)
        val upper = name.uppercase()
        var i = 0
        while (i < upper.length && out.length < 31) {
            val c = upper[i]
            if ((c in 'A'..'Z') || (c in '0'..'9') || c == '$' || c == '-' || c == '_') {
                out.append(c)
            } else if (c == ' ') {
                out.append('_')
            }
            i++
        }
        return if (out.isNotEmpty()) out.toString() else "LAYER$index"
    }
}

internal object TrueScalePdf {

    private const val OPAQUE_KEY = "1.0000,1.0000"

    fun write(doc: VecDocument, mm: Double, includeMetadata: Boolean, title: String = TrueScaleExport.TITLE): ByteArray {
        val width = maxOf(1.0, doc.width.toDouble())
        val height = maxOf(1.0, doc.height.toDouble())
        val ptPerPx = TrueScale.pointsFromMm(mm)
        val pageWidth = TrueScale.pointsFromMm(width * mm)
        val pageHeight = TrueScale.pointsFromMm(height * mm)

        val gsNames = LinkedHashMap<String, String>()
        for (layer in doc.layers) {
            if (!layer.visible) continue
            for (shape in layer.shapes) {
                val key = alphaKey(shape, shape.style.opacity.toDouble() * layer.opacity.toDouble())
                if (key != OPAQUE_KEY && !gsNames.containsKey(key)) gsNames[key] = "GS${gsNames.size}"
            }
        }
        val content = buildContent(doc, gsNames, ptPerPx, pageHeight)
        val contentBytes = content.toByteArray(Charsets.UTF_8)

        val objects = ArrayList<ByteArray>()
        fun push(body: String) {
            objects.add(body.toByteArray(Charsets.UTF_8))
        }

        val catalogNum = 1
        val pagesNum = 2
        val pageNum = 3
        val contentNum = 4
        val firstGsNum = 5
        val infoNum = firstGsNum + gsNames.size

        val gsEntries = ArrayList<String>(gsNames.size)
        for (key in gsNames.keys) {
            val comma = key.indexOf(',')
            gsEntries.add("<< /Type /ExtGState /ca ${key.substring(0, comma)} /CA ${key.substring(comma + 1)} >>")
        }

        val resources = if (gsNames.isNotEmpty()) {
            val refs = ArrayList<String>(gsNames.size)
            var n = firstGsNum
            for (name in gsNames.values) refs.add("/$name ${n++} 0 R")
            "<< /ExtGState << ${refs.joinToString(" ")} >> >>"
        } else {
            "<< >>"
        }

        push("<< /Type /Catalog /Pages $pagesNum 0 R >>")
        push("<< /Type /Pages /Kids [$pageNum 0 R] /Count 1 >>")
        push(
            "<< /Type /Page /Parent $pagesNum 0 R /MediaBox [0 0 ${TrueScaleExport.num(pageWidth)} " +
                "${TrueScaleExport.num(pageHeight)}] /Resources $resources /Contents $contentNum 0 R >>"
        )
        push("<< /Length ${contentBytes.size} >>\nstream\n$content\nendstream")
        for (entry in gsEntries) push(entry)
        if (includeMetadata) {
            push("<< /Title (${pdfString(title)}) /Producer (Offline Tracer) /Creator (Offline Tracer) >>")
        }

        val header = "%PDF-1.4\n"
        val out = ByteArrayOutputStream(contentBytes.size + 1024)
        out.write(header.toByteArray(Charsets.UTF_8))
        val offsets = IntArray(objects.size)
        for (i in objects.indices) {
            offsets[i] = out.size()
            out.write("${i + 1} 0 obj\n".toByteArray(Charsets.UTF_8))
            out.write(objects[i])
            out.write("\nendobj\n".toByteArray(Charsets.UTF_8))
        }
        val xrefOffset = out.size()
        val xref = StringBuilder()
        xref.append("xref\n0 ${objects.size + 1}\n")
        xref.append("0000000000 65535 f \n")
        for (off in offsets) xref.append(off.toString().padStart(10, '0')).append(" 00000 n \n")
        val trailerInfo = if (includeMetadata) " /Info $infoNum 0 R" else ""
        xref.append("trailer\n<< /Size ${objects.size + 1} /Root $catalogNum 0 R$trailerInfo >>\n")
        xref.append("startxref\n$xrefOffset\n%%EOF\n")
        out.write(xref.toString().toByteArray(Charsets.UTF_8))
        return out.toByteArray()
    }

    private fun comp(v: Long): String = TrueScaleExport.num(v.toDouble() / 255.0)

    private fun rgb(argb: Int): String =
        "${comp(((argb ushr 16) and 0xFF).toLong())} ${comp(((argb ushr 8) and 0xFF).toLong())} ${comp((argb and 0xFF).toLong())}"

    private fun pdfString(s: String): String {
        val out = StringBuilder(s.length)
        for (c in s) {
            if (c == '(' || c == ')' || c == '\\') {
                out.append('\\').append(c)
            } else if (c in ' '..'~') {
                out.append(c)
            }
        }
        return out.toString()
    }

    private fun alphaKey(shape: VecShape, opacity: Double): String {
        val fill = shape.style.fill
        val stroke = shape.style.stroke
        val fa = if (fill == null) 1.0 else ((fill ushr 24) and 0xFF) / 255.0
        val sa = if (stroke == null) 1.0 else ((stroke ushr 24) and 0xFF) / 255.0
        return "${JsFormat.toFixed(fa * opacity, 4)},${JsFormat.toFixed(sa * opacity, 4)}"
    }

    private fun paintOperator(shape: VecShape): String {
        val style = shape.style
        val hasFill = style.fill != null
        val hasStroke = style.stroke != null && style.strokeWidth > 0f
        val eo = if (style.fillRule == FillRule.EVENODD) "*" else ""
        val closed = shape.path.closed
        return when {
            hasFill && hasStroke -> if (closed) "b$eo" else "B$eo"
            hasFill -> "f$eo"
            hasStroke -> if (closed) "s" else "S"
            else -> "n"
        }
    }

    private fun buildContent(
        doc: VecDocument,
        gsNames: Map<String, String>,
        ptPerPx: Double,
        pageHeight: Double,
    ): String {
        val parts = ArrayList<String>()
        parts.add("q")
        parts.add(
            "${TrueScaleExport.matrixNum(ptPerPx)} 0 0 ${TrueScaleExport.matrixNum(-ptPerPx)} 0 " +
                "${TrueScaleExport.num(pageHeight)} cm"
        )
        val background = doc.background
        if (background != null) {
            parts.add("${rgb(background)} rg")
            parts.add("0 0 ${TrueScaleExport.num(doc.width)} ${TrueScaleExport.num(doc.height)} re f")
        }
        for (layer in doc.layers) {
            if (!layer.visible) continue
            for (shape in layer.shapes) parts.add(shapeOps(shape, layer.opacity.toDouble(), gsNames))
        }
        parts.add("Q")
        return parts.joinToString("\n")
    }

    private fun shapeOps(shape: VecShape, layerOpacity: Double, gsNames: Map<String, String>): String {
        val style = shape.style
        val opacity = style.opacity.toDouble() * layerOpacity
        val parts = ArrayList<String>()
        parts.add("q")
        val gs = gsNames[alphaKey(shape, opacity)]
        if (gs != null) parts.add("/$gs gs")
        val fill = style.fill
        if (fill != null) parts.add("${rgb(fill)} rg")
        val stroke = style.stroke
        if (stroke != null) {
            parts.add("${rgb(stroke)} RG")
            parts.add("${TrueScaleExport.num(style.strokeWidth)} w")
            parts.add("${TrueScaleExport.capCode(style.cap)} J")
            parts.add("${TrueScaleExport.joinCode(style.join)} j")
            if (style.join == LineJoin.MITER) parts.add("${TrueScaleExport.num(style.miterLimit)} M")
        }
        parts.add(TrueScaleExport.pathParts(shape.path, "m", "l", "c", "h").joinToString("\n"))
        parts.add(paintOperator(shape))
        parts.add("Q")
        return parts.joinToString("\n")
    }
}

internal object TrueScaleEps {

    fun write(doc: VecDocument, mm: Double, includeMetadata: Boolean, title: String = TrueScaleExport.TITLE): ByteArray {
        val width = maxOf(1.0, doc.width.toDouble())
        val height = maxOf(1.0, doc.height.toDouble())
        val ptPerPx = TrueScale.pointsFromMm(mm)
        val pageWidth = TrueScale.pointsFromMm(width * mm)
        val pageHeight = TrueScale.pointsFromMm(height * mm)
        val w = TrueScaleExport.num(pageWidth)
        val h = TrueScaleExport.num(pageHeight)
        val lines = ArrayList<String>()
        lines.add("%!PS-Adobe-3.0 EPSF-3.0")
        lines.add("%%BoundingBox: 0 0 ${boxEdge(pageWidth)} ${boxEdge(pageHeight)}")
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
            "[${TrueScaleExport.matrixNum(ptPerPx)} 0 0 ${TrueScaleExport.matrixNum(-ptPerPx)} 0 $h] concat"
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
        TrueScaleExport.num((v.toLong().toInt() and 0xFF) / 255.0)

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
            lines.add("${TrueScaleExport.num(style.strokeWidth)} setlinewidth")
            lines.add("${TrueScaleExport.capCode(style.cap)} setlinecap")
            lines.add("${TrueScaleExport.joinCode(style.join)} setlinejoin")
            if (style.join == LineJoin.MITER) lines.add("${TrueScaleExport.num(style.miterLimit)} setmiterlimit")
            lines.add("stroke")
        }
    }

    private fun pathOps(path: VecPath): List<String> {
        val parts = ArrayList<String>()
        parts.add("newpath")
        parts.addAll(TrueScaleExport.pathParts(path, "moveto", "lineto", "curveto", "closepath"))
        return parts
    }
}
