package com.offlinetracer.pipeline

import com.offlinetracer.imaging.Classify
import com.offlinetracer.imaging.GrayF
import com.offlinetracer.imaging.Mask
import com.offlinetracer.imaging.RgbaImage
import com.offlinetracer.vector.VecDocument
import kotlin.jvm.Volatile
import kotlin.math.max

data class StageResult(val id: String, val label: String, val millis: Long, val peakBytes: Long = 0L)

data class TraceResult(
    val document: VecDocument,
    val preview: Mask,
    val processedGray: GrayF,
    val distanceTransform: GrayF?,
    val stages: List<StageResult>,
    val workingWidth: Int,
    val workingHeight: Int,
    val sourceWidth: Int,
    val sourceHeight: Int,
    val profile: Classify.SourceProfile?,
    val notes: List<String>,
    val cropX: Int = 0,
    val cropY: Int = 0,
    val appliedParams: TraceParams = TraceParams(),
    val autoSubjectId: String = "",
    val peakBytes: Long = 0L,
) {
    val totalMillis: Long
        get() {
            var t = 0L
            for (s in stages) t += s.millis
            return t
        }
}

fun interface ProgressListener {
    fun onProgress(stageId: String, label: String, fraction: Float)
}

class CancellationToken {

    @Volatile
    private var cancelled = false

    fun cancel() {
        cancelled = true
    }

    val isCancelled: Boolean get() = cancelled

    fun throwIfCancelled() {
        if (cancelled) throw CancelledException()
    }
}

fun interface StageObserver {
    fun onStage(stageId: String, output: Any?)
}

class CancelledException : RuntimeException("The trace was cancelled before it finished.")

object Pipeline {

    fun stageIds(): List<String> = Stages.ids()

    fun run(
        src: RgbaImage,
        params: TraceParams,
        progress: ProgressListener? = null,
        cancel: CancellationToken = CancellationToken(),
        classify: Boolean = true,
        observer: StageObserver? = null,
    ): TraceResult {
        val requested = params.sanitized()
        val notes = ArrayList<String>()
        val stages = ArrayList<StageResult>(Stages.ALL.size)
        val stageCount = Stages.ALL.size
        var finished = 0
        val workingSet = WorkingSet()
        val frames = FramePixels(source = src.width.toLong() * src.height.toLong())
        frames.proxy = Resources.proxyPixels(frames.source)

        fun <T> stage(
            id: String,
            view: (T) -> Any? = { it },
            variant: (T) -> String = { "off" },
            body: () -> T,
        ): T {
            val spec = Stages.byId(id) ?: Stage(id, id, false)
            cancel.throwIfCancelled()
            progress?.onProgress(spec.id, spec.label, finished.toFloat() / stageCount)
            val started = System.nanoTime()
            val result = body()
            val millis = (System.nanoTime() - started) / 1_000_000L
            val shown = view(result)
            val peak = workingSet.measure(spec.id, shown, Resources.scratchBytes(spec.id, variant(result), frames))
            stages.add(StageResult(spec.id, spec.label, millis, peak))
            finished++
            progress?.onProgress(spec.id, spec.label, finished.toFloat() / stageCount)
            observer?.onStage(spec.id, shown)
            return result
        }

        var profile: Classify.SourceProfile? = null
        val oriented = stage(Stages.ORIENT, variant = { if (profile != null) "on" else "off" }) {
            if (classify || requested.auto.mode == AutoMode.APPLY) profile = Classify.profile(src)
            StageOps.orient(src, requested.preprocess)
        }

        val decision = Auto.decide(profile, requested)
        notes.addAll(decision.notes)
        val p = decision.params

        val frame = stage(Stages.PERSPECTIVE, variant = { if (it !== oriented) "on" else "off" }) {
            StageOps.perspective(oriented, p.preprocess, notes)
        }
        val scaled = stage(Stages.DOWNSCALE, variant = { if (it !== frame) "on" else "off" }) {
            StageOps.downscale(frame, p.preprocess, notes).also { frames.scaled = it.width.toLong() * it.height.toLong() }
        }
        val matted = stage(Stages.MATTE, variant = { if (it !== scaled) p.matte.mode.name else "off" }) {
            StageOps.matte(scaled, p.matte, notes)
        }
        val crop = stage<StageOps.CropOutcome>(Stages.CROP, { it.image }) {
            StageOps.cropToSubject(matted, p, notes).also { frames.working = it.image.width.toLong() * it.image.height.toLong() }
        }
        val working = crop.image

        val tiled = max(working.width, working.height) > StageOps.TILE_THRESHOLD

        val gray = stage(Stages.GRAYSCALE) { StageOps.grayscale(working, p.preprocess) }
        val denoised = stage(Stages.DENOISE, variant = { if (it !== gray) p.preprocess.denoise.name else "off" }) {
            StageOps.denoise(gray, p.preprocess, tiled, notes, cancel)
        }
        val processedGray = stage(Stages.CONTRAST, variant = { if (it !== denoised) "on" else "off" }) {
            StageOps.contrast(denoised, p.preprocess, cancel)
        }

        val edge = stage<EdgeOutcome>(Stages.EDGE, { it.mask ?: it.response }, { p.edge.engine.name }) {
            StageOps.edges(processedGray, p.edge, notes, cancel)
        }

        val binary = stage(Stages.BINARISE) { StageOps.binarise(edge, p.edge) }
        val cleaned = stage(Stages.MORPHOLOGY, variant = { if (it !== binary) "on" else "off" }) {
            StageOps.morphology(binary, p.cleanup, cancel)
        }
        val filtered = stage(Stages.BLOBS, variant = { if (it !== cleaned) "on" else "off" }) {
            StageOps.blobFilter(cleaned, p.cleanup, notes, cancel)
        }

        val skeletonise = p.output.vectorMode == VectorModeParam.CENTERLINE && p.cleanup.skeletonize
        val thinned = stage(Stages.SKELETON, variant = { if (it !== filtered) "on" else "off" }) {
            if (skeletonise) StageOps.thin(filtered, p.cleanup) else filtered
        }
        val pruned = stage(Stages.PRUNE, variant = { if (it !== thinned) "on" else "off" }) {
            if (skeletonise) StageOps.prune(thinned, p.cleanup) else thinned
        }
        val bridged = stage(Stages.BRIDGE, variant = { if (it !== pruned) "on" else "off" }) {
            StageOps.bridge(pruned, p.cleanup, notes, cancel, skeletonise)
        }

        val dt = stage(Stages.DISTANCE, variant = { if (it != null) "on" else "off" }) {
            if (p.output.modulateWidth) StageOps.distance(filtered) else null
        }

        val traced = stage(Stages.VECTORISE, variant = { "on" }) {
            StageOps.vectorise(bridged, p.output, dt, notes, cancel)
        }
        val styled = stage(Stages.STYLE) { StageOps.style(traced, p.output) }
        val document = stage(Stages.ASSEMBLE) {
            StageOps.assemble(
                styled,
                scaled.width, scaled.height,
                frame.width, frame.height,
                p.output,
                crop.offsetX, crop.offsetY,
            )
        }

        return TraceResult(
            document = document,
            preview = bridged,
            processedGray = processedGray,
            distanceTransform = dt,
            stages = stages.toList(),
            workingWidth = working.width,
            workingHeight = working.height,
            sourceWidth = frame.width,
            sourceHeight = frame.height,
            profile = profile,
            notes = notes.toList(),
            cropX = crop.offsetX,
            cropY = crop.offsetY,
            appliedParams = p,
            autoSubjectId = if (decision.applied) decision.subject?.id ?: "" else "",
            peakBytes = workingSet.peakBytes,
        )
    }

    fun runPreview(
        src: RgbaImage,
        params: TraceParams,
        longEdge: Int = Preview.DEFAULT_LONG_EDGE,
        cancel: CancellationToken = CancellationToken(),
    ): TraceResult = Preview.runPreview(src, params, longEdge, cancel)
}
