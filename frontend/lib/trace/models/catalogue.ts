export type ImageModelRole = "edge" | "denoise";

export type ImageModelEntry = {
  artifactId: string;
  fileName: string;
  bytes: number;
  sha256: string;
  role: ImageModelRole;
  opset: number;
  input: { name: string; layout: string };
  output: { name: string; layout: string };
  web: { minDeviceMemoryGb: number; requiresWebGpu: boolean; prefersWebGpu: boolean };
};

export const ORT_WEB_VERSION = "1.31.1";

export const ORT_WASM_BASE = `/ort/${ORT_WEB_VERSION}/`;

export const ORT_RUNTIME_MODULES = {
  wasm: "ort.wasm.min.mjs",
  webgpu: "ort.webgpu.min.mjs"
} as const;

export const ORT_WASM_FILES = [
  ORT_RUNTIME_MODULES.wasm,
  ORT_RUNTIME_MODULES.webgpu,
  "ort-wasm-simd-threaded.mjs",
  "ort-wasm-simd-threaded.wasm",
  "ort-wasm-simd-threaded.asyncify.mjs",
  "ort-wasm-simd-threaded.asyncify.wasm"
] as const;

export const IMAGE_MODELS: readonly ImageModelEntry[] = [
  {
    artifactId: "teed-biped-5-opset17",
    fileName: "model.fp32.onnx",
    bytes: 254_585,
    sha256: "040cd759d5a59d4718fd69a07bf555c6341e4a54ef39f449847d1526553777be",
    role: "edge",
    opset: 17,
    input: { name: "image_bgr", layout: "1x3xHxW float32 BGR 0-255 minus mean (104.007, 116.669, 122.679), H and W multiples of 8" },
    output: { name: "edge_probability", layout: "1x1xHxW float32 0-1" },
    web: { minDeviceMemoryGb: 2, requiresWebGpu: false, prefersWebGpu: false }
  },
  {
    artifactId: "nafnet-sidd-width32-opset17",
    fileName: "model.fp16.onnx",
    bytes: 58_852_486,
    sha256: "2ebb2a0b6787aac210c26b7e4fa971bf4bfafa29623d076844b75c3f913f3246",
    role: "denoise",
    opset: 17,
    input: { name: "image_rgb", layout: "1x3xTxT float32 RGB 0-1, T a multiple of 16" },
    output: { name: "denoised_rgb", layout: "1x3xTxT float32 RGB 0-1" },
    web: { minDeviceMemoryGb: 8, requiresWebGpu: true, prefersWebGpu: true }
  }
];

export function imageModel(artifactId: string): ImageModelEntry | undefined {
  return IMAGE_MODELS.find((entry) => entry.artifactId === artifactId);
}
