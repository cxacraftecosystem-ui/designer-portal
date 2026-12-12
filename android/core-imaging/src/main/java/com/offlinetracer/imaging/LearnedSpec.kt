package com.offlinetracer.imaging

object LearnedSpec {
    const val EDGE_OPTION = "MODEL"
    const val EDGE_LABEL = "Learned edges"
    const val EDGE_MODEL_ID = "teed-biped-5-opset17"
    const val EDGE_FILE_NAME = "model.fp32.onnx"
    const val EDGE_BYTES = 254585
    const val EDGE_SHA256 = "040cd759d5a59d4718fd69a07bf555c6341e4a54ef39f449847d1526553777be"
    const val EDGE_TILE = 512
    const val EDGE_OVERLAP = 32
    const val EDGE_MULTIPLE = 8
    const val EDGE_MEAN_B = 104.007
    const val EDGE_MEAN_G = 116.669
    const val EDGE_MEAN_R = 122.679
    const val DENOISE_LABEL = "Learned denoise (camera noise)"
    const val DENOISE_METHOD = "NAFNET_SIDD_WIDTH32"
    const val DENOISE_MODEL_ID = "nafnet-sidd-width32-opset17"
    const val DENOISE_FILE_NAME = "model.fp16.onnx"
    const val DENOISE_BYTES = 58852486
    const val DENOISE_SHA256 = "2ebb2a0b6787aac210c26b7e4fa971bf4bfafa29623d076844b75c3f913f3246"
    const val DENOISE_TILE = 256
    const val DENOISE_OVERLAP = 32
    const val DENOISE_MULTIPLE = 16
    const val DENOISE_BUDGET_WEB_MS = 20000
    const val DENOISE_BUDGET_ANDROID_MS = 30000
    const val DENOISE_OFFERED = true
}
