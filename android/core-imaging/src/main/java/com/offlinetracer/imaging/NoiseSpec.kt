package com.offlinetracer.imaging

object NoiseSpec {
    const val ENGINE_VERSION = "1.3.0"
    const val EDGE_PERCENTILE = 0.9
    const val GRADIENT_BINS = 2048
    const val NONE_BELOW = 1.5
    const val BILATERAL_BELOW = 6.0
    const val ANISOTROPIC_BELOW = 14.0
    const val BILATERAL_SPACE_BASE = 1.0
    const val BILATERAL_SPACE_PER_SIGMA = 0.25
    const val BILATERAL_RANGE_PER_SIGMA = 2.5
    const val ANISOTROPIC_ITERATIONS_BASE = 4.0
    const val ANISOTROPIC_ITERATIONS_PER_SIGMA = 0.5
    const val ANISOTROPIC_KAPPA_PER_SIGMA = 2.0
    const val STRONG_MEDIAN_RADIUS = 1
    const val STRONG_SIGMA_CAP = 14.0
    const val DEBLOCK_GRID = 8
    const val DEBLOCK_ABOVE = 1.3
    const val DEBLOCK_STEP_PER_SIGMA = 2.5
    const val DEBLOCK_STEP_BASE = 4.0
    const val DESPECKLE_REFERENCE_EDGE = 1024.0
    const val DESPECKLE_NOISE_KNEE = 4.0
    const val DESPECKLE_NOISE_SPAN = 8.0
    const val CLEAN_BAND_ROWS = 256
    const val CLEAN_JPEG_QUALITY = 92
    const val CLEAN_BYTES_PER_PIXEL = 25
    const val CHROMA_SKIP_BELOW = 2.0
    const val CHROMA_DOWNSCALE = 2
    const val CHROMA_RADIUS_MIN = 2
    const val CHROMA_RADIUS_PER_SIGMA = 0.5
    const val CHROMA_EPS = 0.05
    const val FLATTEN_DOWNSCALE = 4
    const val FLATTEN_RADIUS_MIN = 4
    const val FLATTEN_RADIUS_DIVISOR = 40.0
    const val FLATTEN_SIGMA_PER_RADIUS = 0.5
    const val FLATTEN_UNEVEN_ABOVE = 0.12
    const val FLATTEN_FLOOR = 8.0
    const val FLATTEN_TARGET = 235.0
    const val FLATTEN_POLARITY_LOW = 0.05
    const val FLATTEN_POLARITY_HIGH = 0.95
    const val FLATTEN_POLARITY_MEDIAN = 0.5
    const val FLATTEN_BINS = 4096
    const val FLATTEN_SURFACE_ITERATIONS = 8
    const val FLATTEN_SURFACE_TOLERANCE = 6.0
    const val FLATTEN_SURFACE_FIT = 0.9
    const val FLATTEN_SURFACE_MIN_CELLS = 12
}
