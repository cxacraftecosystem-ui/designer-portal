package com.offlinetracer.export

import com.offlinetracer.vector.FillRule
import com.offlinetracer.vector.LineJoin
import com.offlinetracer.vector.VecDocument
import com.offlinetracer.vector.VecShape
import java.io.ByteArrayOutputStream

object PdfWriter {

    private const val OPAQUE_KEY = "1.0000,1.0000"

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

        val gsNames = LinkedHashMap<String, String>()
        for (layer in doc.layers) {
            if (!layer.visible) continue
            for (shape in layer.shapes) {
                val key = alphaKey(shape, shape.style.opacity.toDouble() * layer.opacity.toDouble())
                if (key != OPAQUE_KEY && !gsNames.containsKey(key)) gsNames[key] = "GS${gsNames.size}"
            }
        }
        val content = buildContent(doc, height, gsNames, ptPerPx, pageHeight)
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
            "<< /Type /Page /Parent $pagesNum 0 R /MediaBox [0 0 ${VectorExport.num(pageWidth)} " +
                "${VectorExport.num(pageHeight)}] /Resources $resources /Contents $contentNum 0 R >>"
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

    private fun comp(v: Int): String = VectorExport.num(v.toDouble() / 255.0)

    private fun rgb(argb: Int): String =
        "${comp((argb ushr 16) and 0xFF)} ${comp((argb ushr 8) and 0xFF)} ${comp(argb and 0xFF)}"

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
        height: Double,
        gsNames: Map<String, String>,
        ptPerPx: Double?,
        pageHeight: Double,
    ): String {
        val parts = ArrayList<String>()
        parts.add("q")
        parts.add(
            if (ptPerPx == null) {
                "1 0 0 -1 0 ${VectorExport.num(height)} cm"
            } else {
                "${VectorExport.matrixNum(ptPerPx)} 0 0 ${VectorExport.matrixNum(-ptPerPx)} 0 " +
                    "${VectorExport.num(pageHeight)} cm"
            }
        )
        val background = doc.background
        if (background != null) {
            parts.add("${rgb(background)} rg")
            parts.add("0 0 ${VectorExport.num(doc.width)} ${VectorExport.num(doc.height)} re f")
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
            parts.add("${VectorExport.num(style.strokeWidth)} w")
            parts.add("${VectorExport.capCode(style.cap)} J")
            parts.add("${VectorExport.joinCode(style.join)} j")
            if (style.join == LineJoin.MITER) parts.add("${VectorExport.num(style.miterLimit)} M")
        }
        parts.add(VectorExport.pathParts(shape.path, "m", "l", "c", "h").joinToString("\n"))
        parts.add(paintOperator(shape))
        parts.add("Q")
        return parts.joinToString("\n")
    }
}
