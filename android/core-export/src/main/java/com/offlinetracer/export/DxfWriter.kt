package com.offlinetracer.export

import com.offlinetracer.vector.VecDocument
import com.offlinetracer.vector.VecLayer
import com.offlinetracer.vector.VecPoint

object DxfWriter {

    private const val DEFAULT_FLATTEN = 0.25f

    private const val INSUNITS_MILLIMETRES = "4"

    fun export(source: VecDocument, o: ExportOptions): ByteArray =
        write(VectorExport.prepare(source, o), o.trueScaleMmPerPx)

    fun write(doc: VecDocument, mmPerPx: Double?, flatten: Float = DEFAULT_FLATTEN): ByteArray {
        val height = maxOf(1.0, doc.height.toDouble())
        val mm = if (TrueScale.isScale(mmPerPx)) mmPerPx else null
        val regionFlatten = if (mm == null) flatten else (TrueScale.FLATTEN_MM / mm).toFloat()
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
        if (mm != null) {
            pair(out, 9, "\$INSUNITS")
            pair(out, 70, INSUNITS_MILLIMETRES)
        }
        pair(out, 9, "\$INSBASE")
        pair(out, 10, "0.0")
        pair(out, 20, "0.0")
        pair(out, 30, "0.0")
        pair(out, 9, "\$EXTMIN")
        pair(out, 10, "0.0")
        pair(out, 20, "0.0")
        pair(out, 30, "0.0")
        pair(out, 9, "\$EXTMAX")
        pair(out, 10, num(if (mm == null) doc.width.toDouble() else doc.width.toDouble() * mm))
        pair(out, 20, num(if (mm == null) height else height * mm))
        pair(out, 30, "0.0")
        pair(out, 0, "ENDSEC")

        pair(out, 0, "SECTION")
        pair(out, 2, "TABLES")
        pair(out, 0, "TABLE")
        pair(out, 2, "LTYPE")
        pair(out, 70, "1")
        pair(out, 0, "LTYPE")
        pair(out, 2, "CONTINUOUS")
        pair(out, 70, "0")
        pair(out, 3, "Solid line")
        pair(out, 72, "65")
        pair(out, 73, "0")
        pair(out, 40, "0.0")
        pair(out, 0, "ENDTAB")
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
                val pts = shape.path.flatten(if (shape.style.fill != null) regionFlatten else flatten)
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
        mm: Double?,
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
            pair(out, 10, num(if (mm == null) p.x.toDouble() else p.x.toDouble() * mm))
            pair(out, 20, num(if (mm == null) height - p.y.toDouble() else (height - p.y.toDouble()) * mm))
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
