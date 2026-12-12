package com.offlinetracer.pipeline

import com.offlinetracer.imaging.Classify
import com.offlinetracer.imaging.GrayF
import com.offlinetracer.imaging.Mask
import com.offlinetracer.imaging.Noise
import com.offlinetracer.imaging.RgbaImage
import com.offlinetracer.vector.Vectorize
import com.offlinetracer.vector.BezierFit
import com.offlinetracer.vector.ColourRegions
import com.offlinetracer.vector.ColourSpec
import com.offlinetracer.vector.VecDocument
import com.offlinetracer.vector.VecShape
import kotlin.jvm.Volatile
import kotlin.math.max
import kotlin.math.min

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
    val noise: Noise.Report = Noise.Report(0.0, 0.0, 0.0, 0.0, false, Noise.PLAN_NONE, 0.0),
    val rectified: Boolean = false,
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
        var measured: Classify.SourceProfile? = null
        val oriented = stage(Stages.ORIENT, variant = { if (measured != null) "on" else "off" }) {
            val reported = classify || requested.auto.mode == AutoMode.APPLY
            val smoothed = requested.output.vectorMode != VectorModeParam.COLOUR_REGIONS &&
                Noise.traceSmoothingRuns(requested.preprocess.denoise.name, requested.preprocess.denoiseStrength)
            if (reported || smoothed) measured = Classify.profile(src)
            if (reported) profile = measured
            StageOps.orient(src, requested.preprocess)
        }

        val decision = Auto.decide(profile, requested)
        notes.addAll(decision.notes)
        val p = decision.params

        val frame = stage(Stages.PERSPECTIVE, variant = { if (it !== oriented) "on" else "off" }) {
            StageOps.perspective(oriented, p.preprocess, notes)
        }
        val colourMode = p.output.vectorMode == VectorModeParam.COLOUR_REGIONS
        val downscaleParams = if (colourMode) p.preprocess.copy(workingLongEdge = min(p.preprocess.workingLongEdge, ColourSpec.MAX_LONG_EDGE)) else p.preprocess
        val scaled = stage(Stages.DOWNSCALE, variant = { if (it !== frame) "on" else "off" }) {
            StageOps.downscale(frame, downscaleParams, notes).also { frames.scaled = it.width.toLong() * it.height.toLong() }
        }
        val noiseOutcome = stage<Pipeline.NoiseOutcome>(Stages.NOISE, { null }) {
            val measured = Noise.estimate(scaled)
            val gridSource = frame === oriented
            val blockiness = if (p.preprocess.deblock && gridSource) Noise.blockiness(frame) else 0.0
            val plan = Noise.plan(p.preprocess.denoise.name, p.preprocess.denoiseStrength, measured.sigmaY, p.preprocess.medianRadius)
            val deblocks = p.preprocess.deblock && gridSource && scaled === frame && Noise.shouldDeblock(blockiness)
            val report = Noise.Report(
                measured.sigmaY, measured.sigmaCb, measured.sigmaCr, blockiness, deblocks, plan.mode, plan.sigma,
            )
            notes.add(Noise.describe(report))
            val longEdge = max(scaled.width, scaled.height)
            val cleanup = p.cleanup.copy(
                minBlobArea = Noise.effectiveMinBlobArea(p.cleanup.minBlobArea, longEdge, plan.sigma),
                closeRadius = Noise.effectiveLength(p.cleanup.closeRadius, longEdge),
                maxGap = Noise.effectiveLength(p.cleanup.maxGap, longEdge),
            )
            NoiseOutcome(measured, plan, report, p.copy(cleanup = cleanup).sanitized().cleanup)
        }
        val matted = stage(Stages.MATTE, variant = { if (it !== scaled) p.matte.mode.name else "off" }) {
            StageOps.matte(scaled, p.matte, notes)
        }
        val denoisePlan = if (matted !== scaled) {
            val left = Noise.estimate(matted).sigmaY
            Noise.plan(p.preprocess.denoise.name, p.preprocess.denoiseStrength, left, p.preprocess.medianRadius).also {
                notes.add(Noise.describeMatted(left, it))
            }
        } else {
            noiseOutcome.plan
        }
        val noiseReport = noiseOutcome.report.copy(mode = denoisePlan.mode, effectiveSigma = denoisePlan.sigma)
        val crop = stage<StageOps.CropOutcome>(Stages.CROP, { it.image }) {
            StageOps.cropToSubject(matted, p, notes).also { frames.working = it.image.width.toLong() * it.image.height.toLong() }
        }
        val cropped = crop.image

        val tiled = max(cropped.width, cropped.height) > StageOps.TILE_THRESHOLD

        val working = stage(Stages.CHROMA, variant = { if (it !== cropped) "on" else "off" }) {
            StageOps.chroma(cropped, noiseReport, tiled, notes)
        }
        val gray = stage(Stages.GRAYSCALE) { StageOps.grayscale(working, p.preprocess) }
        val deblocked = stage(Stages.DEBLOCK, variant = { if (it !== gray) "on" else "off" }) {
            StageOps.deblock(gray, noiseOutcome.measured.sigmaY, noiseReport.deblocked, crop.offsetX, crop.offsetY)
        }
        val denoised = stage(Stages.DENOISE, variant = { if (it !== deblocked) Noise.scratchVariant(denoisePlan) else "off" }) {
            StageOps.denoise(deblocked, denoisePlan, tiled, cancel)
        }
        val flattenOutcome = stage<StageOps.FlattenOutcome>(Stages.FLATTEN, { it.image }, { it.variant }) {
            StageOps.flatten(denoised, p.preprocess.evenLighting, notes)
        }
        val flattened = flattenOutcome.image
        val cleanupParams = noiseOutcome.cleanup
        val processedGray = stage(Stages.CONTRAST, variant = { if (it !== flattened) "on" else "off" }) {
            StageOps.contrast(flattened, p.preprocess, !colourMode, measured?.kind?.name, cancel)
        }

        val shaped: TracedShapes = if (colourMode) {
            for (id in LINE_ONLY_STAGES) stage<Any?>(id) { null }
            val regions = stage(Stages.VECTORISE, view = { it.shapes }, variant = { "colour" }) {
                ColourRegions.trace(
                    working,
                    ColourRegions.FitParams(
                        colours = if (p.output.colourCount == ColourCount.AUTO) 0 else p.output.colourCount.name.substring(1).toInt(),
                        simplify = p.output.simplify,
                        fitError = p.output.fitError,
                        corner = p.output.corner,
                        smoothIterations = p.output.smoothIterations,
                    ),
                    max(scaled.width, scaled.height),
                    flattenOutcome.lighting,
                ).also {
                    notes.addAll(ColourRegions.describe(it))
                    BezierFit.curveReport(it.shapes)?.let { n -> notes.add(n) }
                }
            }
            val styled = stage(Stages.STYLE) { ArrayList(regions.shapes) }
            TracedShapes(ColourRegions.boundaryMask(regions), null, styled)
        } else {
            val edge = stage<EdgeOutcome>(Stages.EDGE, { it.mask ?: it.response }, { p.edge.engine.name }) {
                StageOps.edges(processedGray, p.edge, notes, cancel)
            }

            val binary = stage(Stages.BINARISE) { StageOps.binarise(edge, p.edge) }
            val cleaned = stage(Stages.MORPHOLOGY, variant = { if (it !== binary) "on" else "off" }) {
                StageOps.morphology(binary, cleanupParams, cancel)
            }
            val filtered = stage(Stages.BLOBS, variant = { if (it !== cleaned) "on" else "off" }) {
                StageOps.blobFilter(
                    cleaned,
                    cleanupParams,
                    notes,
                    cancel,
                    Noise.effectiveMinBlobArea(p.cleanup.minBlobArea, max(scaled.width, scaled.height), 0.0),
                )
            }

            val skeletonise = p.output.vectorMode == VectorModeParam.CENTERLINE && p.cleanup.skeletonize
            val thinned = stage(Stages.SKELETON, variant = { if (it !== filtered) "on" else "off" }) {
                if (skeletonise) StageOps.thin(filtered, cleanupParams) else filtered
            }
            val pruned = stage(Stages.PRUNE, variant = { if (it !== thinned) "on" else "off" }) {
                if (skeletonise) StageOps.prune(thinned, cleanupParams) else thinned
            }
            val bridged = stage(Stages.BRIDGE, variant = { if (it !== pruned) "on" else "off" }) {
                StageOps.bridge(pruned, cleanupParams, notes, cancel, skeletonise)
            }

            val dt = stage(Stages.DISTANCE, variant = { if (it != null) "on" else "off" }) {
                if (p.output.vectorMode != VectorModeParam.OUTLINE) StageOps.distance(filtered) else null
            }

            val traced = stage(Stages.VECTORISE, variant = { "on" }) {
                val edges = if (measured?.kind?.name == "TEXTURED") null else Vectorize.EdgeField(processedGray, filtered)
                StageOps.vectorise(bridged, p.output, dt, notes, cancel, edges)
            }
            val styled = stage(Stages.STYLE) { StageOps.style(traced, p.output) }
            TracedShapes(bridged, dt, styled)
        }
        val document = stage(Stages.ASSEMBLE) {
            StageOps.assemble(
                shaped.styled,
                scaled.width, scaled.height,
                frame.width, frame.height,
                p.output,
                crop.offsetX, crop.offsetY,
            )
        }

        return TraceResult(
            document = document,
            preview = shaped.preview,
            processedGray = processedGray,
            distanceTransform = shaped.dt,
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
            noise = noiseReport,
            rectified = frame !== oriented,
        )
    }

    private class TracedShapes(val preview: Mask, val dt: GrayF?, val styled: List<VecShape>)

    private val LINE_ONLY_STAGES = listOf(
        Stages.EDGE, Stages.BINARISE, Stages.MORPHOLOGY, Stages.BLOBS, Stages.SKELETON, Stages.PRUNE, Stages.BRIDGE, Stages.DISTANCE,
    )

    class NoiseOutcome(val measured: Noise.Estimate, val plan: Noise.Plan, val report: Noise.Report, val cleanup: CleanupParams)

    fun cleanPhoto(
        src: RgbaImage,
        options: CleanPhotoOptions = CleanPhotoOptions(),
        cancel: CancellationToken = CancellationToken(),
    ): CleanPhotoResult = CleanPhoto.run(src, options, cancel)

    fun runPreview(
        src: RgbaImage,
        params: TraceParams,
        longEdge: Int = Preview.DEFAULT_LONG_EDGE,
        cancel: CancellationToken = CancellationToken(),
    ): TraceResult = Preview.runPreview(src, params, longEdge, cancel)
}
