import { ORT_RUNTIME_MODULES, ORT_WASM_BASE, type ImageModelEntry } from "@/lib/trace/models/catalogue";
import { modelBackend, wasmThreads, type DeviceProbe } from "@/lib/trace/models/probe";
import type { TensorRunner } from "@/lib/trace/models/tiles";

type OrtModule = typeof import("onnxruntime-web/wasm");

export type OrtBackend = "webgpu" | "wasm";

export type ImageModelSession = {
  entry: ImageModelEntry;
  backend: OrtBackend;
  ort: OrtModule;
  session: Awaited<ReturnType<OrtModule["InferenceSession"]["create"]>>;
};

export function ortModuleUrl(backend: OrtBackend): string {
  return `${ORT_WASM_BASE}${ORT_RUNTIME_MODULES[backend]}`;
}

function importSelfHosted(url: string): Promise<OrtModule> {
  return import(/* webpackIgnore: true */ /* turbopackIgnore: true */ url) as Promise<OrtModule>;
}

const loaded = new Map<OrtBackend, Promise<OrtModule>>();

export function insideWorker(scope: unknown = globalThis): boolean {
  const workerScope = (globalThis as { WorkerGlobalScope?: abstract new () => unknown }).WorkerGlobalScope;
  return typeof workerScope === "function" && scope instanceof workerScope;
}

export function configureOrt(runtime: OrtModule, wasmBinary: Uint8Array, threads: number): OrtModule {
  runtime.env.wasm.wasmPaths = ORT_WASM_BASE;
  runtime.env.wasm.wasmBinary = wasmBinary;
  runtime.env.wasm.numThreads = threads;
  runtime.env.wasm.proxy = false;
  return runtime;
}

function loadOrt(backend: OrtBackend, probe: DeviceProbe, wasmBinary: Uint8Array): Promise<OrtModule> {
  let ort = loaded.get(backend);
  if (!ort) {
    ort = importSelfHosted(ortModuleUrl(backend)).then((runtime) => configureOrt(runtime, wasmBinary, wasmThreads(probe)));
    loaded.set(backend, ort);
    ort.catch(() => loaded.delete(backend));
  }
  return ort;
}

export async function createImageModelSession(
  entry: ImageModelEntry,
  bytes: Uint8Array,
  probe: DeviceProbe,
  wasmBinary: Uint8Array
): Promise<ImageModelSession> {
  if (!insideWorker()) throw new Error("onnxruntime-web runs only inside the trace worker");
  const backend = modelBackend(entry, probe);
  const ort = await loadOrt(backend, probe, wasmBinary);
  const session = await ort.InferenceSession.create(bytes, {
    executionProviders: backend === "webgpu" ? ["webgpu"] : ["wasm"],
    graphOptimizationLevel: "basic"
  });
  return { entry, backend, ort, session };
}

type RunnableSession = {
  run(feeds: Record<string, unknown>): Promise<Record<string, { data: unknown; dispose?: () => void }>>;
};

type TensorConstructor = new (type: "float32", data: Float32Array, dims: readonly number[]) => { dispose?: () => void };

export function tensorRunner(
  Tensor: TensorConstructor,
  session: RunnableSession,
  inputName: string,
  outputName: string
): TensorRunner {
  return async (input, channels, height, width) => {
    const tensor = new Tensor("float32", input, [1, channels, height, width]);
    const outputs = await session.run({ [inputName]: tensor });
    const value = outputs[outputName];
    if (!value) throw new Error(`the model produced no ${outputName} output`);
    const data = value.data instanceof Float32Array ? value.data : Float32Array.from(value.data as ArrayLike<number>);
    value.dispose?.();
    tensor.dispose?.();
    return data;
  };
}

export function sessionRunner(model: ImageModelSession): TensorRunner {
  return tensorRunner(
    model.ort.Tensor as unknown as TensorConstructor,
    model.session as unknown as RunnableSession,
    model.entry.input.name,
    model.entry.output.name
  );
}
