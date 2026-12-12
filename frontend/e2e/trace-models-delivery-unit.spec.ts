import { createHash } from "node:crypto";
import { existsSync, readFileSync, statSync } from "node:fs";
import { join } from "node:path";

import { expect, test } from "@playwright/test";

import { IMAGE_MODELS, ORT_RUNTIME_BINARIES, ORT_WASM_BASE, ORT_WASM_FILES, ORT_WEB_VERSION, type ImageModelEntry } from "@/lib/trace/models/catalogue";
import {
  ModelDownloadError,
  completeName,
  downloadImageModel,
  memoryModelStore,
  parseContentRangeStart,
  partialName,
  sha256Hex
} from "@/lib/trace/models/download";
import { offeredImageModels, parseModelListing } from "@/lib/trace/models/manifest";
import { modelBackend, modelGateRefusal, probeDevice, wasmThreads, type DeviceProbe } from "@/lib/trace/models/probe";
import { createImageModelSession, insideWorker, ortModuleUrl } from "@/lib/trace/models/runtime";

const FRONTEND = join(__dirname, "..");
const TEED = IMAGE_MODELS.find((entry) => entry.role === "edge")!;
const NAFNET = IMAGE_MODELS.find((entry) => entry.role === "denoise")!;

const PAYLOAD = Uint8Array.from({ length: 1000 }, (_, i) => (i * 37 + 11) % 251);
const ENTRY: ImageModelEntry = {
  ...TEED,
  artifactId: "fixture-model",
  bytes: PAYLOAD.byteLength,
  sha256: createHash("sha256").update(PAYLOAD).digest("hex")
};

function listingRow(entry: ImageModelEntry, overrides: Record<string, unknown> = {}, file: Record<string, unknown> = {}) {
  return {
    artifactId: entry.artifactId,
    kind: "image",
    available: true,
    files: [
      {
        fileName: entry.fileName,
        url: `/api/model-artifacts/${entry.artifactId}/files/${entry.fileName}`,
        bytes: entry.bytes,
        sha256: entry.sha256,
        available: true,
        ...file
      }
    ],
    ...overrides
  };
}

type Behaviour = "range" | "ignore-range" | "wrong-start" | "corrupt" | "cut" | "missing" | "too-long";

function server(behaviours: Behaviour[]) {
  const seen: (string | null)[] = [];
  const fetchFake = async (_url: string, init?: RequestInit): Promise<Response> => {
    const range = new Headers(init?.headers).get("Range");
    seen.push(range);
    const behaviour = behaviours[Math.min(seen.length - 1, behaviours.length - 1)];
    if (behaviour === "missing") return new Response("gone", { status: 404 });
    if (behaviour === "corrupt") {
      const bad = PAYLOAD.slice();
      bad[500] ^= 0xff;
      return new Response(bad, { status: 200 });
    }
    if (behaviour === "too-long") return new Response(new Uint8Array(PAYLOAD.byteLength + 10), { status: 200 });
    if (behaviour === "cut") {
      let pulls = 0;
      const stream = new ReadableStream<Uint8Array>({
        pull(controller) {
          pulls += 1;
          if (pulls === 1) controller.enqueue(PAYLOAD.slice(0, 600));
          else controller.error(new TypeError("network lost"));
        }
      });
      return new Response(stream, { status: 200 });
    }
    const start = range ? Number(/bytes=(\d+)-/.exec(range)![1]) : 0;
    if (!range || behaviour === "ignore-range") return new Response(PAYLOAD, { status: 200 });
    if (behaviour === "wrong-start") {
      return new Response(PAYLOAD, { status: 206, headers: { "Content-Range": `bytes 0-999/1000` } });
    }
    return new Response(PAYLOAD.slice(start), {
      status: 206,
      headers: { "Content-Range": `bytes ${start}-${PAYLOAD.byteLength - 1}/${PAYLOAD.byteLength}` }
    });
  };
  return { fetchFake, seen };
}

async function seeded(bytes: number) {
  const store = memoryModelStore();
  await store.append(partialName(ENTRY), PAYLOAD.slice(0, bytes));
  return store;
}

test("the catalogue pins both trace models with full digests, real sizes and the exported tensor names", () => {
  expect(IMAGE_MODELS.map((entry) => `${entry.artifactId}/${entry.fileName}`)).toEqual([
    "teed-biped-5-opset17/model.fp32.onnx",
    "nafnet-sidd-width32-opset17/model.fp16.onnx"
  ]);
  for (const entry of IMAGE_MODELS) {
    expect(entry.sha256).toMatch(/^[0-9a-f]{64}$/);
    expect(entry.bytes).toBeGreaterThan(0);
    expect(entry.opset).toBe(17);
  }
  expect(TEED.input.name).toBe("image_bgr");
  expect(TEED.output.name).toBe("edge_probability");
  expect(NAFNET.input.name).toBe("image_rgb");
  expect(NAFNET.output.name).toBe("denoised_rgb");
});

test("the listing parser keeps well-formed rows and drops everything else", () => {
  const parsed = parseModelListing({
    artifacts: [
      listingRow(TEED),
      listingRow(TEED),
      listingRow(NAFNET, { available: false }),
      listingRow(NAFNET, { artifactId: "../escape" }),
      listingRow(NAFNET, {}, { sha256: "abc" }),
      listingRow(NAFNET, {}, { bytes: -1 }),
      listingRow(NAFNET, {}, { fileName: "a/b.onnx" }),
      { artifactId: "no-files", files: "none" },
      null,
      "row"
    ]
  });
  expect(parsed.map((row) => row.artifactId)).toEqual([TEED.artifactId]);
  expect(parseModelListing([listingRow(NAFNET)]).map((row) => row.artifactId)).toEqual([NAFNET.artifactId]);
  for (const garbage of [null, undefined, "text", 3, { artifacts: "x" }]) expect(parseModelListing(garbage)).toEqual([]);
});

test("a listed model is offered only when its kind, size and digest all match the pinned entry", () => {
  const offered = offeredImageModels(parseModelListing({ artifacts: [listingRow(TEED), listingRow(NAFNET)] }));
  expect(offered.map((row) => row.entry.artifactId)).toEqual([TEED.artifactId, NAFNET.artifactId]);
  expect(offered[0].url).toBe(`/api/model-artifacts/${TEED.artifactId}/files/${TEED.fileName}`);

  const wrongDigest = listingRow(TEED, {}, { sha256: "0".repeat(64) });
  const wrongSize = listingRow(NAFNET, {}, { bytes: NAFNET.bytes + 1 });
  expect(offeredImageModels(parseModelListing([wrongDigest, wrongSize]))).toEqual([]);
  expect(offeredImageModels(parseModelListing([listingRow(TEED, { kind: "speech" })]))).toEqual([]);
  expect(offeredImageModels(parseModelListing([listingRow(TEED, { kind: undefined })]))).toHaveLength(1);
  expect(offeredImageModels(parseModelListing({ artifacts: [] }))).toEqual([]);
});

test("Content-Range starts are read strictly", () => {
  expect(parseContentRangeStart("bytes 400-999/1000")).toBe(400);
  expect(parseContentRangeStart("bytes 0-0/*")).toBe(0);
  for (const bad of [null, "", "bytes */1000", "bytes 9-1/10", "items 0-1/2", "bytes=0-1/2"]) {
    expect(parseContentRangeStart(bad)).toBeNull();
  }
});

test("a fresh download is digest-checked and committed under its complete name", async () => {
  const store = memoryModelStore();
  const { fetchFake, seen } = server(["range"]);
  const bytes = await downloadImageModel({ entry: ENTRY, url: "/m", store, fetch: fetchFake, flushBytes: 128 });
  expect(await sha256Hex(bytes)).toBe(ENTRY.sha256);
  expect(seen).toEqual([null]);
  expect(await store.size(partialName(ENTRY))).toBe(0);
  expect(await store.size(completeName(ENTRY))).toBe(ENTRY.bytes);

  const again = server(["missing"]);
  const cached = await downloadImageModel({ entry: ENTRY, url: "/m", store, fetch: again.fetchFake });
  expect(cached).toEqual(PAYLOAD);
  expect(again.seen, "a verified complete file is not fetched again").toEqual([]);
});

test("a stored partial resumes with a Range request and continues on a matching 206", async () => {
  const store = await seeded(400);
  const { fetchFake, seen } = server(["range"]);
  const bytes = await downloadImageModel({ entry: ENTRY, url: "/m", store, fetch: fetchFake, flushBytes: 64 });
  expect(seen).toEqual(["bytes=400-"]);
  expect(bytes).toEqual(PAYLOAD);
});

test("a 200 answer to a Range request restarts from the first byte", async () => {
  const store = await seeded(400);
  const { fetchFake, seen } = server(["ignore-range"]);
  const bytes = await downloadImageModel({ entry: ENTRY, url: "/m", store, fetch: fetchFake });
  expect(seen).toEqual(["bytes=400-"]);
  expect(bytes).toEqual(PAYLOAD);
});

test("a 206 whose Content-Range starts elsewhere is discarded and the download restarts without a range", async () => {
  const store = await seeded(400);
  const { fetchFake, seen } = server(["wrong-start", "range"]);
  const bytes = await downloadImageModel({ entry: ENTRY, url: "/m", store, fetch: fetchFake });
  expect(seen).toEqual(["bytes=400-", null]);
  expect(bytes).toEqual(PAYLOAD);
});

test("bytes that do not hash to the pinned digest are discarded, never committed", async () => {
  const store = memoryModelStore();
  const { fetchFake } = server(["corrupt"]);
  const failure = await downloadImageModel({ entry: ENTRY, url: "/m", store, fetch: fetchFake }).catch((e) => e);
  expect(failure).toBeInstanceOf(ModelDownloadError);
  expect((failure as ModelDownloadError).reason).toBe("DIGEST");
  expect(await store.size(partialName(ENTRY))).toBe(0);
  expect(await store.size(completeName(ENTRY))).toBe(0);
});

test("a cut connection keeps what arrived, and the next attempt resumes from there", async () => {
  const store = memoryModelStore();
  const first = server(["cut"]);
  await expect(downloadImageModel({ entry: ENTRY, url: "/m", store, fetch: first.fetchFake, flushBytes: 100 })).rejects.toThrow(
    "network lost"
  );
  expect(await store.size(partialName(ENTRY))).toBe(600);

  const second = server(["range"]);
  const bytes = await downloadImageModel({ entry: ENTRY, url: "/m", store, fetch: second.fetchFake });
  expect(second.seen).toEqual(["bytes=600-"]);
  expect(bytes).toEqual(PAYLOAD);
});

test("an error status and an oversized body are refused", async () => {
  const missing = await downloadImageModel({ entry: ENTRY, url: "/m", store: memoryModelStore(), fetch: server(["missing"]).fetchFake }).catch((e) => e);
  expect((missing as ModelDownloadError).reason).toBe("HTTP");
  expect((missing as ModelDownloadError).status).toBe(404);

  const store = memoryModelStore();
  const long = await downloadImageModel({ entry: ENTRY, url: "/m", store, fetch: server(["too-long"]).fetchFake }).catch((e) => e);
  expect((long as ModelDownloadError).reason).toBe("TOO_LONG");
  expect(await store.size(partialName(ENTRY))).toBe(0);
});

test("the probe reads WebGPU, device memory, isolation and cores without trusting odd values", async () => {
  const adapter = { requestAdapter: async () => ({}) };
  const probe = await probeDevice({
    WebAssembly: {},
    crossOriginIsolated: true,
    navigator: { gpu: adapter, deviceMemory: 8, hardwareConcurrency: 8 }
  });
  expect(probe).toEqual({ wasm: true, webGpu: true, deviceMemoryGb: 8, crossOriginIsolated: true, hardwareConcurrency: 8 });

  const none = await probeDevice({ navigator: { gpu: { requestAdapter: async () => null }, deviceMemory: "8" } });
  expect(none).toEqual({ wasm: false, webGpu: false, deviceMemoryGb: null, crossOriginIsolated: false, hardwareConcurrency: null });

  const throwing = await probeDevice({ WebAssembly: {}, navigator: { gpu: { requestAdapter: async () => Promise.reject(new Error("x")) } } });
  expect(throwing.webGpu).toBe(false);
});

test("the tier gates: TEED needs WebAssembly and 2 GB when memory is reported; NAFNet needs WebGPU and 8 GB", () => {
  const base: DeviceProbe = { wasm: true, webGpu: false, deviceMemoryGb: null, crossOriginIsolated: false, hardwareConcurrency: 4 };
  expect(modelGateRefusal(TEED, base)).toBeNull();
  expect(modelGateRefusal(TEED, { ...base, deviceMemoryGb: 1 })).toBe("LOW_MEMORY");
  expect(modelGateRefusal(TEED, { ...base, wasm: false })).toBe("NO_WASM");
  expect(modelGateRefusal(NAFNET, base)).toBe("NO_WEBGPU");
  expect(modelGateRefusal(NAFNET, { ...base, webGpu: true, deviceMemoryGb: 4 })).toBe("LOW_MEMORY");
  expect(modelGateRefusal(NAFNET, { ...base, webGpu: true, deviceMemoryGb: 8 })).toBeNull();
  expect(modelGateRefusal(NAFNET, { ...base, webGpu: true })).toBeNull();

  expect(wasmThreads(base)).toBe(1);
  expect(wasmThreads({ ...base, crossOriginIsolated: true, hardwareConcurrency: 8 })).toBe(4);
  expect(wasmThreads({ ...base, crossOriginIsolated: true, hardwareConcurrency: 2 })).toBe(1);

  expect(modelBackend(TEED, { ...base, webGpu: true })).toBe("wasm");
  expect(modelBackend(NAFNET, { ...base, webGpu: true })).toBe("webgpu");
});

test("the runtime refuses to start outside a worker", async () => {
  expect(insideWorker()).toBe(false);
  const probe: DeviceProbe = { wasm: true, webGpu: false, deviceMemoryGb: 8, crossOriginIsolated: false, hardwareConcurrency: 4 };
  await expect(createImageModelSession(TEED, new Uint8Array(1), probe, new Uint8Array(1))).rejects.toThrow("only inside the trace worker");
});

test("the self-hosted runtime path, the copy inside next.config.ts and the pinned package agree", () => {
  const pkg = JSON.parse(readFileSync(join(FRONTEND, "package.json"), "utf8"));
  expect(pkg.dependencies["onnxruntime-web"]).toBe(ORT_WEB_VERSION);
  expect(ORT_WASM_BASE).toBe(`/ort/${ORT_WEB_VERSION}/`);
  expect(ortModuleUrl("wasm")).toBe(`/ort/${ORT_WEB_VERSION}/ort.wasm.min.mjs`);
  expect(ortModuleUrl("webgpu")).toBe(`/ort/${ORT_WEB_VERSION}/ort.webgpu.min.mjs`);
  expect(pkg.scripts.build).toBe("next build");
  expect(pkg.scripts.dev).toBe("next dev");
  expect(JSON.parse(readFileSync(join(FRONTEND, "vercel.json"), "utf8")).buildCommand).toBe("next build");

  const config = readFileSync(join(FRONTEND, "next.config.ts"), "utf8");
  for (const name of ORT_WASM_FILES) expect(config).toContain(`"${name}"`);
  expect(config, "a .wasm binary is copied into public/ort and uploaded with every deploy").not.toMatch(/"[^"]+\.wasm"/);
  for (const binary of Object.values(ORT_RUNTIME_BINARIES)) {
    expect(binary.artifactId).toBe(`onnxruntime-web-${ORT_WEB_VERSION}`);
    const shipped = join(FRONTEND, "node_modules", "onnxruntime-web", "dist", binary.fileName);
    if (existsSync(shipped)) expect(statSync(shipped).size, `${binary.fileName} pinned size`).toBe(binary.bytes);
  }
  expect(config).toContain("if (phase === PHASE_PRODUCTION_BUILD || phase === PHASE_DEVELOPMENT_SERVER) copyOrtRuntime();");
  expect(config).toContain('source: "/ort/:path*"');
  expect(readFileSync(join(FRONTEND, ".gitignore"), "utf8")).toMatch(/^public\/ort\/$/m);

  const sw = join(FRONTEND, "public", "sw.js");
  if (existsSync(sw)) {
    const worker = readFileSync(sw, "utf8");
    expect(worker).toMatch(/ASSET_PREFIXES = \[[^\]]*"\/ort\/"/);
    expect(worker, "the service worker precaches on install").not.toMatch(/addEventListener\("install"[^}]*(addAll|cache\.add|caches\.open)/);
  }
});
