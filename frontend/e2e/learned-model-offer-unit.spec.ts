import { readFileSync } from "node:fs";
import { join } from "node:path";

import { expect, test } from "@playwright/test";

import {
  LEARNED_EDGE_ENGINE,
  denoiseEstimateLine,
  denoiseOffered,
  edgeEngineOptions,
  edgeEngineValue,
  learnedDenoiseProvenance,
  learnedDenoiseRecord,
  learnedEdgePatch,
  learnedEdgeProvenance,
  learnedOffer,
  learnedPercent,
  learnedSizeLine
} from "@/components/sketches/upload/learnedModels";
import { defaultTraceParams } from "@/lib/trace/engine/params";
import { LEARNED } from "@/lib/trace/engine/spec.generated";
import { IMAGE_MODELS, ORT_RUNTIME_BINARIES, type ArtifactFile } from "@/lib/trace/models/catalogue";
import { parseModelListing } from "@/lib/trace/models/manifest";
import type { DeviceProbe } from "@/lib/trace/models/probe";

const FRONTEND = join(__dirname, "..");
const DEFAULT_PARAMS = defaultTraceParams();
const TEED = IMAGE_MODELS.find((entry) => entry.role === "edge")!;
const NAFNET = IMAGE_MODELS.find((entry) => entry.role === "denoise")!;

const LAPTOP: DeviceProbe = { wasm: true, webGpu: false, deviceMemoryGb: 8, crossOriginIsolated: false, hardwareConcurrency: 8 };
const HIGH_TIER: DeviceProbe = { ...LAPTOP, webGpu: true, deviceMemoryGb: 8 };

const BASE_OPTIONS = [
  { value: "FDOG", label: "Flow (long coherent strokes)" },
  { value: "CANNY", label: "Canny" }
];

function row(files: readonly ArtifactFile[], kind: string | null = "image") {
  return {
    artifactId: files[0].artifactId,
    kind,
    available: true,
    files: files.map((file) => ({
      fileName: file.fileName,
      url: `/api/model-artifacts/${file.artifactId}/files/${file.fileName}`,
      bytes: file.bytes,
      sha256: file.sha256,
      available: true
    }))
  };
}

const RUNTIME = [ORT_RUNTIME_BINARIES.wasm, ORT_RUNTIME_BINARIES.webgpu];

function listing(...rows: unknown[]) {
  return parseModelListing({ artifacts: rows });
}

const SWITCH_ON = listing(row([TEED]), row([NAFNET]), row(RUNTIME));

test("with the switch off the listing names no image model, so neither model is offered and the edge choice is unchanged", () => {
  for (const off of [listing(), parseModelListing([]), parseModelListing({ artifacts: [] }), parseModelListing(null)]) {
    expect(learnedOffer("edge", off, LAPTOP)).toBeNull();
    expect(learnedOffer("denoise", off, HIGH_TIER, true)).toBeNull();
  }
  expect(edgeEngineOptions(BASE_OPTIONS, null, false)).toEqual(BASE_OPTIONS);
  expect(edgeEngineOptions([...BASE_OPTIONS, { value: LEARNED_EDGE_ENGINE, label: LEARNED.edge.label }], null, true)).toEqual(BASE_OPTIONS);
  expect(learnedOffer("edge", null, LAPTOP)).toBeNull();
  expect(learnedOffer("edge", SWITCH_ON, null)).toBeNull();
});

test("a model is offered only when every file of its download is listed with the pinned size and digest", () => {
  expect(learnedOffer("edge", listing(row([TEED])), LAPTOP)).toBeNull();
  expect(learnedOffer("edge", listing(row([TEED]), row([ORT_RUNTIME_BINARIES.webgpu])), LAPTOP)).toBeNull();
  const wrongDigest = { ...TEED, sha256: "0".repeat(64) };
  expect(learnedOffer("edge", listing(row([wrongDigest]), row(RUNTIME)), LAPTOP)).toBeNull();
  const wrongSize = { ...ORT_RUNTIME_BINARIES.wasm, bytes: ORT_RUNTIME_BINARIES.wasm.bytes - 1 };
  expect(learnedOffer("edge", listing(row([TEED]), row([wrongSize])), LAPTOP)).toBeNull();
  expect(learnedOffer("edge", listing(row([TEED], "speech"), row(RUNTIME)), LAPTOP)).toBeNull();
});

test("a device the gate refuses is offered nothing", () => {
  expect(learnedOffer("edge", SWITCH_ON, { ...LAPTOP, wasm: false })).toBeNull();
  expect(learnedOffer("edge", SWITCH_ON, { ...LAPTOP, deviceMemoryGb: 1 })).toBeNull();
  expect(learnedOffer("denoise", SWITCH_ON, LAPTOP, true)).toBeNull();
  expect(learnedOffer("denoise", SWITCH_ON, { ...HIGH_TIER, deviceMemoryGb: 4 }, true)).toBeNull();
  expect(learnedOffer("denoise", SWITCH_ON, { ...HIGH_TIER, deviceMemoryGb: null }, true)).not.toBeNull();
});

test("both learned models are offered by default, and the spec can still withdraw the denoiser", () => {
  expect(LEARNED.denoise.offered).toBe(true);
  expect(learnedOffer("denoise", SWITCH_ON, HIGH_TIER)).not.toBeNull();
  expect(learnedOffer("denoise", SWITCH_ON, HIGH_TIER, false)).toBeNull();
  expect(learnedOffer("edge", SWITCH_ON, LAPTOP)).not.toBeNull();
});

test("the server switch is the kill switch: a listing without the image rows offers nothing", () => {
  const switchedOff = listing();
  expect(learnedOffer("edge", switchedOff, LAPTOP)).toBeNull();
  expect(learnedOffer("denoise", switchedOff, HIGH_TIER)).toBeNull();
  expect(learnedOffer("denoise", listing(row([TEED]), row(RUNTIME)), HIGH_TIER)).toBeNull();
});

test("an offered model shows its label and the whole download size, and becomes a choice once stored", () => {
  const edge = learnedOffer("edge", SWITCH_ON, LAPTOP)!;
  expect(edge.label).toBe("Learned (motifs; weaker on texture)");
  expect(edge.bytes).toBe(TEED.bytes + ORT_RUNTIME_BINARIES.wasm.bytes);
  expect(edge.files.map((file) => file.url)).toEqual([
    `/api/model-artifacts/${TEED.artifactId}/files/${TEED.fileName}`,
    `/api/model-artifacts/${ORT_RUNTIME_BINARIES.wasm.artifactId}/files/${ORT_RUNTIME_BINARIES.wasm.fileName}`
  ]);
  expect(learnedSizeLine(edge, null, false)).toBe("14.4 MB download");
  expect(learnedSizeLine(edge, { received: 7_550_000, total: edge.bytes }, false)).toBe("7.2 MB of 14.4 MB");
  expect(learnedSizeLine(edge, null, true)).toBe("Stopped · 14.4 MB");
  expect(learnedPercent({ received: 50, total: 200 })).toBe(25);
  expect(learnedPercent(null)).toBe(0);

  expect(edgeEngineOptions(BASE_OPTIONS, edge, false)).toEqual(BASE_OPTIONS);
  expect(edgeEngineOptions(BASE_OPTIONS, edge, true)).toEqual([...BASE_OPTIONS, { value: "MODEL", label: "Learned (motifs; weaker on texture)" }]);
  expect(learnedEdgePatch()).toEqual({ edge: { engine: "MODEL", modelId: "teed-biped-5-opset17" } });

  const chosen = { ...DEFAULT_PARAMS, edge: { ...DEFAULT_PARAMS.edge, engine: "MODEL", modelId: LEARNED.edge.modelId } } as typeof DEFAULT_PARAMS;
  expect(edgeEngineValue(chosen, edge, true)).toBe("MODEL");
  expect(edgeEngineValue(chosen, null, false)).toBe("FDOG");

  const denoise = learnedOffer("denoise", SWITCH_ON, HIGH_TIER)!;
  expect(denoise.label).toBe("Learned denoise (camera noise)");
  expect(denoise.bytes).toBe(NAFNET.bytes + ORT_RUNTIME_BINARIES.webgpu.bytes);
});

test("Learned denoise is offered only once stored and only when the time-budget probe passes", () => {
  const denoise = learnedOffer("denoise", SWITCH_ON, HIGH_TIER)!;
  const within = { tiles: 12, firstTileMs: 800, estimateMs: 9600, budgetMs: LEARNED.denoise.budgetWebMs, withinBudget: true };
  const over = { ...within, estimateMs: 31_000, withinBudget: false };
  expect(denoiseOffered(denoise, true, within)).toBe(true);
  expect(denoiseOffered(denoise, true, over)).toBe(false);
  expect(denoiseOffered(denoise, true, null)).toBe(false);
  expect(denoiseOffered(denoise, false, within)).toBe(false);
  expect(denoiseOffered(null, true, within)).toBe(false);
  expect(denoiseOffered(learnedOffer("edge", SWITCH_ON, LAPTOP), true, within)).toBe(false);
  expect(denoiseEstimateLine(within)).toBe("About 10 s on this device");
});

test("the provenance names the learned model and its digest, and only when it ran", () => {
  const report = {
    learnedDenoise: {
      method: LEARNED.denoise.method,
      modelId: LEARNED.denoise.modelId,
      fileName: LEARNED.denoise.fileName,
      sha256: LEARNED.denoise.sha256,
      backend: "webgpu"
    }
  };
  expect(learnedDenoiseRecord(report)).toEqual({
    method: "NAFNET_SIDD_WIDTH32",
    modelId: "nafnet-sidd-width32-opset17",
    sha256: LEARNED.denoise.sha256,
    backend: "webgpu"
  });
  expect(learnedDenoiseProvenance(report)).toBe(
    `Learned denoise (camera noise): NAFNET_SIDD_WIDTH32, nafnet-sidd-width32-opset17, SHA-256 ${LEARNED.denoise.sha256}.`
  );
  expect(learnedDenoiseRecord({ learnedDenoise: null })).toBeNull();
  expect(learnedDenoiseProvenance({})).toBe("");

  const learned = { ...DEFAULT_PARAMS, edge: { ...DEFAULT_PARAMS.edge, engine: "MODEL", modelId: LEARNED.edge.modelId } } as typeof DEFAULT_PARAMS;
  expect(learnedEdgeProvenance({ appliedParams: learned, notes: [] })).toBe(
    ` Edges: Learned edges, teed-biped-5-opset17, SHA-256 ${LEARNED.edge.sha256}.`
  );
  const fellBack = `The edge model "${LEARNED.edge.modelId}" is not installed on this device, so the flow-based FDoG engine ran instead.`;
  expect(learnedEdgeProvenance({ appliedParams: learned, notes: [fellBack] })).toBe("");
  expect(learnedEdgeProvenance({ appliedParams: DEFAULT_PARAMS, notes: [] })).toBe("");
});

test("the page-side learned-model files never reach the model runtime and say nothing about a missing feature", () => {
  const files = [
    "components/sketches/upload/learnedModels.ts",
    "components/sketches/upload/useLearnedModel.ts",
    "components/sketches/upload/LearnedModelDownload.tsx",
    "components/media/learnedClean.ts",
    "components/media/LearnedDenoiseOption.tsx"
  ];
  for (const file of files) {
    const source = readFileSync(join(FRONTEND, file), "utf8");
    expect(source, file).not.toMatch(/models\/(runtime|learned)["']/);
    expect(source, file).not.toMatch(/onnxruntime-web/);
    expect(source, file).not.toMatch(/not available|coming soon|not built|no endpoint|not yet/i);
  }
  const client = readFileSync(join(FRONTEND, "components/media/learnedClean.ts"), "utf8");
  expect(client).not.toMatch(/^import [^t].*spawnTraceWorker/m);
  expect(client).toContain('await import("@/lib/trace/spawnTraceWorker")');
});
