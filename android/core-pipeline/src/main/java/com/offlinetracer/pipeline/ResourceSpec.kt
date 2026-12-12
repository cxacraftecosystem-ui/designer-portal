package com.offlinetracer.pipeline

object ResourceSpec {
    const val MAX_SOURCE_PIXELS: Long = 100000000L
    const val MAX_SOURCE_EDGE: Long = 32768L
    const val SUGGESTED_LONG_EDGE: Long = 8000L
    const val HEADER_BYTES: Long = 262144L
    const val TOO_LARGE: String = "This image is {width} x {height} pixels, more than the tracer opens safely. Save a copy no larger than {edge} px on the long side and trace that."
    const val UNREADABLE: String = "The size of this image could not be read before opening it, so it was not traced. Save it as JPEG or PNG and try again."
    const val RGBA_BYTES: Long = 4L
    const val GRAY_BYTES: Long = 4L
    const val MASK_BYTES: Long = 1L
    const val NODE_BYTES: Long = 32L
    val LAST_READER: Map<String, String> = mapOf("orient" to "assemble", "perspective" to "downscale", "downscale" to "crop", "noise" to "noise", "matte" to "crop", "crop" to "chroma", "chroma" to "grayscale", "grayscale" to "denoise", "deblock" to "denoise", "denoise" to "flatten", "flatten" to "contrast", "contrast" to "assemble", "edge" to "binarise", "binarise" to "morphology", "morphology" to "blobs", "blobs" to "distance", "skeleton" to "prune", "prune" to "bridge", "bridge" to "assemble", "distance" to "assemble", "vectorise" to "style", "style" to "assemble", "assemble" to "assemble")
    val FRAMES: Map<String, String> = mapOf("orient" to "proxy", "perspective" to "source", "downscale" to "scaled", "noise" to "scaled", "matte" to "scaled", "crop" to "scaled", "chroma" to "working", "grayscale" to "working", "deblock" to "working", "denoise" to "working", "flatten" to "working", "contrast" to "working", "edge" to "working", "binarise" to "working", "morphology" to "working", "blobs" to "working", "skeleton" to "working", "prune" to "working", "bridge" to "working", "distance" to "working", "vectorise" to "working", "style" to "working", "assemble" to "working")
    val SCRATCH: Map<String, Map<String, Long>> = mapOf(
        "orient" to mapOf("on" to 44L),
        "perspective" to mapOf("on" to 16L),
        "downscale" to mapOf("on" to 16L),
        "matte" to mapOf("BORDER_FLOOD" to 12L, "SALIENCY" to 36L, "SUBJECT" to 36L),
        "denoise" to mapOf("BILATERAL" to 8L, "MEDIAN" to 8L, "ANISOTROPIC" to 20L, "MEDIAN_BILATERAL" to 12L),
        "chroma" to mapOf("on" to 14L),
        "flatten" to mapOf("measured" to 1L, "on" to 1L),
        "contrast" to mapOf("on" to 8L),
        "edge" to mapOf("CANNY" to 24L, "XDOG" to 16L, "FDOG" to 48L, "LOG" to 9L, "ADAPTIVE" to 17L, "MODEL" to 48L),
        "morphology" to mapOf("on" to 2L),
        "blobs" to mapOf("on" to 5L),
        "skeleton" to mapOf("on" to 5L),
        "prune" to mapOf("on" to 5L),
        "bridge" to mapOf("on" to 13L),
        "distance" to mapOf("on" to 12L),
        "vectorise" to mapOf("on" to 5L, "colour" to 88L),
    )
    const val MODEL_FITTED_ON: String = "30 conformance fixtures x 6 edge engines, upper envelope"
    const val MODEL_PER_SOURCE_PIXEL: Long = 4L
    const val MODEL_PER_PROXY_PIXEL: Long = 44L
    val MODEL_PER_WORKING_PIXEL: Map<String, Long> = mapOf("CANNY" to 40L, "ADAPTIVE" to 40L, "LOG" to 40L, "FDOG" to 56L, "XDOG" to 40L, "MODEL" to 56L)
    const val MODEL_MARGIN: Double = 1.5
    const val ANDROID_RESERVE_BYTES: Long = 33554432L
    const val ANDROID_RESULT_BYTES: Long = 25165824L
    const val ANDROID_BITMAP_BYTES_PER_PIXEL: Long = 4L
    const val WEB_DEVICE_MEMORY_FRACTION: Double = 0.25
    const val WEB_DEFAULT_BUDGET_BYTES: Long = 1073741824L
    const val WEB_MAX_BUDGET_BYTES: Long = 2147483648L
    const val REFUSAL: String = "This trace needs about {need} MB of memory and this device has about {have} MB free, so it was not started. Lower the trace resolution, choose another edge engine, or close other apps and tabs."
}
