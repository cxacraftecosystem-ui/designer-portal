package com.offlinetracer.models

import com.offlinetracer.imaging.EdgeModelRegistry
import com.offlinetracer.imaging.LearnedSpec
import com.offlinetracer.pipeline.EdgeEngine
import com.offlinetracer.pipeline.EdgeParams

object LearnedEdges {

    private var runner: TensorRunner? = null

    val loaded: Boolean
        @Synchronized get() = runner != null

    fun wanted(edge: EdgeParams): Boolean =
        edge.engine == EdgeEngine.MODEL && edge.modelId == LearnedSpec.EDGE_MODEL_ID

    @Synchronized
    fun load(model: ByteArray) {
        if (runner != null) return
        attach(OrtRunner.teed(model))
    }

    @Synchronized
    fun attach(opened: TensorRunner) {
        unload()
        runner = opened
        EdgeModelRegistry.register(TeedEdgeModel(opened))
    }

    @Synchronized
    fun unload() {
        EdgeModelRegistry.clear()
        val opened = runner
        runner = null
        (opened as? AutoCloseable)?.close()
    }

    @Synchronized
    fun prepare(wanted: Boolean, check: () -> Unit): Boolean {
        val opened = runner ?: return false
        EdgeModelRegistry.clear()
        EdgeModelRegistry.register(if (wanted) TeedEdgeModel(opened, check) else TeedEdgeModel(opened))
        return wanted
    }
}
