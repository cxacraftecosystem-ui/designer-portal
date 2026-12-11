import { ORT_RUNTIME_MODULES, ORT_WASM_BASE, type ImageModelEntry } from "@/lib/trace/models/catalogue";
import { modelBackend, wasmThreads, type DeviceProbe } from "@/lib/trace/models/probe";

type OrtModule = typeof import("onnxruntime-web/wasm");

export type ImageModelSession = {
  entry: ImageModelEntry;
  backend: "webgpu" | "wasm";
  ort: OrtModule;
  session: Awaited<ReturnType<OrtModule["InferenceSession"]["create"]>>;
};

export function ortModuleUrl(backend: "webgpu" | "wasm"): string {
  return `${ORT_WASM_BASE}${ORT_RUNTIME_MODULES[backend]}`;
}

function importSelfHosted(url: string): Promise<OrtModule> {
  return import(/* webpackIgnore: true */ /* turbopackIgnore: true */ url) as Promise<OrtModule>;
}

let loaded: { backend: "webgpu" | "wasm"; ort: Promise<OrtModule> } | null = null;

export function insideWorker(scope: unknown = globalThis): boolean {
  const workerScope = (globalThis as { WorkerGlobalScope?: abstract new () => unknown }).WorkerGlobalScope;
  return typeof workerScope === "function" && scope instanceof workerScope;
}

async function loadOrt(backend: "webgpu" | "wasm", probe: DeviceProbe): Promise<OrtModule> {
  if (loaded && loaded.backend !== backend) {
    throw new Error(`onnxruntime-web is already loaded with the ${loaded.backend} build in this worker`);
  }
  if (!loaded) {
    const ort = importSelfHosted(ortModuleUrl(backend));
    loaded = { backend, ort };
    const runtime = await ort;
    runtime.env.wasm.wasmPaths = ORT_WASM_BASE;
    runtime.env.wasm.numThreads = wasmThreads(probe);
    runtime.env.wasm.proxy = false;
  }
  return loaded.ort;
}

export async function createImageModelSession(
  entry: ImageModelEntry,
  bytes: Uint8Array,
  probe: DeviceProbe
): Promise<ImageModelSession> {
  if (!insideWorker()) throw new Error("onnxruntime-web runs only inside the trace worker");
  const backend = modelBackend(entry, probe);
  const ort = await loadOrt(backend, probe);
  const session = await ort.InferenceSession.create(bytes, {
    executionProviders: backend === "webgpu" ? ["webgpu"] : ["wasm"],
    graphOptimizationLevel: "basic"
  });
  return { entry, backend, ort, session };
}
