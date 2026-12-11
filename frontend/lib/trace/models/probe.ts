import type { ImageModelEntry } from "@/lib/trace/models/catalogue";

export type DeviceProbe = {
  wasm: boolean;
  webGpu: boolean;
  deviceMemoryGb: number | null;
  crossOriginIsolated: boolean;
  hardwareConcurrency: number | null;
};

export type ModelGateRefusal = "NO_WASM" | "NO_WEBGPU" | "LOW_MEMORY";

type GpuLike = { requestAdapter(): Promise<unknown> };

type ProbeScope = {
  WebAssembly?: unknown;
  crossOriginIsolated?: boolean;
  navigator?: { gpu?: GpuLike; deviceMemory?: unknown; hardwareConcurrency?: unknown };
};

const MAX_THREADS = 4;

function positiveNumber(value: unknown): number | null {
  return typeof value === "number" && Number.isFinite(value) && value > 0 ? value : null;
}

export async function probeDevice(scope: ProbeScope = globalThis as unknown as ProbeScope): Promise<DeviceProbe> {
  const nav = scope.navigator;
  let webGpu = false;
  if (nav?.gpu && typeof nav.gpu.requestAdapter === "function") {
    try {
      webGpu = (await nav.gpu.requestAdapter()) != null;
    } catch {
      webGpu = false;
    }
  }
  return {
    wasm: typeof scope.WebAssembly === "object" && scope.WebAssembly !== null,
    webGpu,
    deviceMemoryGb: positiveNumber(nav?.deviceMemory),
    crossOriginIsolated: scope.crossOriginIsolated === true,
    hardwareConcurrency: positiveNumber(nav?.hardwareConcurrency)
  };
}

export function wasmThreads(probe: DeviceProbe): number {
  if (!probe.crossOriginIsolated) return 1;
  const cores = probe.hardwareConcurrency ?? 1;
  return Math.max(1, Math.min(MAX_THREADS, Math.floor(cores) - 1));
}

export function modelGateRefusal(entry: ImageModelEntry, probe: DeviceProbe): ModelGateRefusal | null {
  if (!probe.wasm) return "NO_WASM";
  if (entry.web.requiresWebGpu && !probe.webGpu) return "NO_WEBGPU";
  if (probe.deviceMemoryGb !== null && probe.deviceMemoryGb < entry.web.minDeviceMemoryGb) return "LOW_MEMORY";
  return null;
}

export function modelBackend(entry: ImageModelEntry, probe: DeviceProbe): "webgpu" | "wasm" {
  return entry.web.requiresWebGpu || (entry.web.prefersWebGpu && probe.webGpu) ? "webgpu" : "wasm";
}
