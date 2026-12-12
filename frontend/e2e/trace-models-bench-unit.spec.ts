import { expect, test } from "@playwright/test";
import { createHash } from "node:crypto";
import { existsSync, mkdirSync, readFileSync, writeFileSync } from "node:fs";
import path from "node:path";
import { inflateSync } from "node:zlib";

import { GrayF, RgbaImage } from "@/lib/trace/engine/buffers";
import { cleanPhoto } from "@/lib/trace/engine/cleanPhoto";
import { toGray } from "@/lib/trace/engine/color";
import { withOverrides, type TraceParams, type TraceParamsInput } from "@/lib/trace/engine/params";
import { VecDocument, type VecPath } from "@/lib/trace/engine/path";
import { edgeModelRegistry, run } from "@/lib/trace/engine/pipeline";
import { DenoiseMode, EdgeEngine, LEARNED } from "@/lib/trace/engine/spec.generated";
import * as Styles from "@/lib/trace/engine/styles";
import { nafnetDenoise } from "@/lib/trace/models/nafnet";
import { tensorRunner } from "@/lib/trace/models/runtime";
import { teedEdgeModel } from "@/lib/trace/models/teed";
import type { TensorRunner } from "@/lib/trace/models/tiles";

const BENCH = path.resolve(process.cwd(), "..", "trace-engine", "bench");
const MODELS_DIR = process.env.TRACE_MODELS_DIR ?? "";
const REQUIRED = process.env.TRACE_MODELS_REQUIRED === "1";
const OUT = process.env.TRACE_MODELS_BENCH_OUT ?? "";
const CURVE_STEPS = 16;
const RASTER_STEP = 0.25;
const SSIM_WINDOW = 7;
const PSNR_CAP = 99;

type Role = "edge" | "denoise";
type Row = Record<string, unknown>;

interface BenchImage {
  readonly id: string;
  readonly family: string;
  readonly variant: string;
  readonly noise: { readonly kind: string; readonly amount: number } | null;
  readonly input: string;
  readonly clean: string;
  readonly truth: string;
  readonly truthKind: "ink" | "boundary";
}

interface Bits {
  readonly width: number;
  readonly height: number;
  readonly bits: Uint8Array;
}

const set = JSON.parse(readFileSync(path.join(BENCH, "set.json"), "utf8")) as {
  readonly images: readonly BenchImage[];
  readonly toleranceMarginPx: number;
};
const MARGIN = set.toleranceMarginPx;
const families = Array.from(new Set(set.images.map((i) => i.family)));

function inflate(file: string, magic: string): { width: number; height: number; payload: Buffer } {
  const raw = inflateSync(readFileSync(file));
  expect(raw.subarray(0, 4).toString("latin1")).toBe(magic);
  return { width: raw.readUInt32LE(4), height: raw.readUInt32LE(8), payload: raw.subarray(12) };
}

function readImage(file: string): RgbaImage {
  const { width, height, payload } = inflate(file, "TRC1");
  const pixels = new Uint32Array(width * height);
  for (let i = 0; i < pixels.length; i++) {
    const o = 4 * i;
    pixels[i] = ((payload[o + 3] << 24) | (payload[o] << 16) | (payload[o + 1] << 8) | payload[o + 2]) >>> 0;
  }
  return new RgbaImage(width, height, pixels);
}

function readTruth(image: BenchImage): Bits {
  const { width, height, payload } = inflate(path.join(BENCH, image.truth), "TRM1");
  const ink = new Uint8Array(width * height);
  for (let i = 0; i < ink.length; i++) ink[i] = payload[i] !== 0 ? 1 : 0;
  if (image.truthKind === "ink") return { width, height, bits: ink };
  const edge = new Uint8Array(ink.length);
  for (let y = 0; y < height; y++) {
    for (let x = 0; x < width; x++) {
      const i = y * width + x;
      if (ink[i] === 0) continue;
      const outside =
        x === 0 || y === 0 || x === width - 1 || y === height - 1 ||
        ink[i - 1] === 0 || ink[i + 1] === 0 || ink[i - width] === 0 || ink[i + width] === 0;
      if (outside) edge[i] = 1;
    }
  }
  return { width, height, bits: edge };
}

function samples(p: VecPath): number[] {
  const out = [p.start.x, p.start.y];
  let cx = p.start.x;
  let cy = p.start.y;
  for (const s of p.segments) {
    if (s.kind === "line") {
      out.push(s.to.x, s.to.y);
    } else {
      for (let k = 1; k <= CURVE_STEPS; k++) {
        const t = k / CURVE_STEPS;
        const u = 1 - t;
        if (s.kind === "cubic") {
          out.push(
            u * u * u * cx + 3 * u * u * t * s.c1.x + 3 * u * t * t * s.c2.x + t * t * t * s.to.x,
            u * u * u * cy + 3 * u * u * t * s.c1.y + 3 * u * t * t * s.c2.y + t * t * t * s.to.y,
          );
        } else {
          out.push(u * u * cx + 2 * u * t * s.c.x + t * t * s.to.x, u * u * cy + 2 * u * t * s.c.y + t * t * s.to.y);
        }
      }
    }
    cx = s.to.x;
    cy = s.to.y;
  }
  if (p.closed && p.segments.length > 0) out.push(p.start.x, p.start.y);
  return out;
}

function paths(doc: VecDocument): VecPath[] {
  return doc.layers.flatMap((layer) => layer.shapes.map((s) => s.path));
}

function rasterise(doc: VecDocument): Bits {
  const width = Math.ceil(doc.width);
  const height = Math.ceil(doc.height);
  const bits = new Uint8Array(width * height);
  const mark = (x: number, y: number): void => {
    const px = Math.floor(x);
    const py = Math.floor(y);
    if (px >= 0 && py >= 0 && px < width && py < height) bits[py * width + px] = 1;
  };
  for (const p of paths(doc)) {
    const pts = samples(p);
    mark(pts[0], pts[1]);
    for (let i = 2; i < pts.length; i += 2) {
      const x0 = pts[i - 2];
      const y0 = pts[i - 1];
      const steps = Math.max(1, Math.ceil(Math.hypot(pts[i] - x0, pts[i + 1] - y0) / RASTER_STEP));
      for (let k = 1; k <= steps; k++) mark(x0 + ((pts[i] - x0) * k) / steps, y0 + ((pts[i + 1] - y0) * k) / steps);
    }
  }
  return { width, height, bits };
}

function within(a: Bits, b: Bits): number {
  let hit = 0;
  let total = 0;
  for (let y = 0; y < a.height; y++) {
    for (let x = 0; x < a.width; x++) {
      if (a.bits[y * a.width + x] === 0) continue;
      total++;
      let found = false;
      for (let dy = -MARGIN; dy <= MARGIN && !found; dy++) {
        const ny = y + dy;
        if (ny < 0 || ny >= b.height) continue;
        for (let dx = -MARGIN; dx <= MARGIN; dx++) {
          const nx = x + dx;
          if (nx < 0 || nx >= b.width || dx * dx + dy * dy > MARGIN * MARGIN) continue;
          if (b.bits[ny * b.width + nx] !== 0) {
            found = true;
            break;
          }
        }
      }
      if (found) hit++;
    }
  }
  return total === 0 ? -1 : hit / total;
}

function fScore(predicted: Bits, truth: Bits): number {
  if (predicted.width !== truth.width || predicted.height !== truth.height) return 0;
  const precision = within(predicted, truth);
  const recall = within(truth, predicted);
  if (precision < 0 && recall < 0) return 1;
  if (precision <= 0 || recall <= 0) return 0;
  return round((2 * precision * recall) / (precision + recall));
}

function psnr(a: GrayF, b: GrayF): number {
  let sq = 0;
  for (let i = 0; i < a.data.length; i++) sq += (a.data[i] - b.data[i]) * (a.data[i] - b.data[i]);
  const mse = sq / a.data.length;
  return mse === 0 ? PSNR_CAP : round(Math.min(PSNR_CAP, 10 * Math.log10(1 / mse)));
}

function ssim(a: GrayF, b: GrayF): number {
  const c1 = 0.01 * 0.01;
  const c2 = 0.03 * 0.03;
  const n = SSIM_WINDOW * SSIM_WINDOW;
  let total = 0;
  let count = 0;
  for (let y = 0; y + SSIM_WINDOW <= a.height; y++) {
    for (let x = 0; x + SSIM_WINDOW <= a.width; x++) {
      let sa = 0;
      let sb = 0;
      let saa = 0;
      let sbb = 0;
      let sab = 0;
      for (let dy = 0; dy < SSIM_WINDOW; dy++) {
        for (let dx = 0; dx < SSIM_WINDOW; dx++) {
          const i = (y + dy) * a.width + x + dx;
          const va = a.data[i];
          const vb = b.data[i];
          sa += va;
          sb += vb;
          saa += va * va;
          sbb += vb * vb;
          sab += va * vb;
        }
      }
      const ma = sa / n;
      const mb = sb / n;
      const va = saa / n - ma * ma;
      const vb = sbb / n - mb * mb;
      const cov = sab / n - ma * mb;
      total += ((2 * ma * mb + c1) * (2 * cov + c2)) / ((ma * ma + mb * mb + c1) * (va + vb + c2));
      count++;
    }
  }
  return count === 0 ? 1 : round(total / count);
}

function round(v: number): number {
  return Math.round(v * 1e6) / 1e6;
}

function mean(values: number[]): number | null {
  return values.length === 0 ? null : round(values.reduce((a, b) => a + b, 0) / values.length);
}

function modelBytes(role: Role): Uint8Array | null {
  const entry = LEARNED[role];
  const file = MODELS_DIR === "" ? "" : path.join(MODELS_DIR, entry.modelId, entry.fileName);
  if (file === "" || !existsSync(file)) {
    if (REQUIRED) throw new Error(`TRACE_MODELS_REQUIRED=1 but ${entry.modelId}/${entry.fileName} is not under TRACE_MODELS_DIR`);
    return null;
  }
  const bytes = new Uint8Array(readFileSync(file));
  expect(bytes.byteLength).toBe(entry.bytes);
  expect(createHash("sha256").update(bytes).digest("hex")).toBe(entry.sha256);
  return bytes;
}

type Ort = typeof import("onnxruntime-web");

let ortModule: Promise<Ort> | null = null;

function loadOrt(): Promise<Ort> {
  ortModule ??= import("onnxruntime-web").then((m) => {
    const ort = ((m as unknown as { default?: Ort }).default ?? m) as Ort;
    ort.env.wasm.numThreads = 1;
    return ort;
  });
  return ortModule;
}

async function runnerFor(role: Role, bytes: Uint8Array): Promise<TensorRunner> {
  const ort = await loadOrt();
  const session = await ort.InferenceSession.create(bytes, { executionProviders: ["wasm"], graphOptimizationLevel: "basic" });
  const names = role === "edge" ? ["image_bgr", "edge_probability"] : ["image_rgb", "denoised_rgb"];
  return tensorRunner(
    ort.Tensor as unknown as Parameters<typeof tensorRunner>[0],
    session as unknown as Parameters<typeof tensorRunner>[1],
    names[0],
    names[1],
  );
}

async function traceRaster(image: RgbaImage, params: TraceParams, learned: boolean): Promise<Bits> {
  const result = await run(image, params, undefined, undefined, true);
  const used = result.notes.some((n) => n.startsWith(`Edges came from the "${LEARNED.edge.label}" model`));
  expect(used, `learned edges ${learned ? "were expected" : "were not expected"}: ${result.notes.join(" | ")}`).toBe(learned);
  return rasterise(result.document);
}

function denoiseScores(clean: GrayF, out: RgbaImage): { psnr: number; ssim: number; meanShift: number } {
  const grey = toGray(out);
  let shift = 0;
  for (let i = 0; i < grey.data.length; i++) shift += grey.data[i] - clean.data[i];
  return { psnr: psnr(grey, clean), ssim: ssim(grey, clean), meanShift: round(shift / grey.data.length) };
}

function writeOut(name: string, body: string): void {
  if (OUT === "") return;
  mkdirSync(OUT, { recursive: true });
  writeFileSync(path.join(OUT, name), body);
}

const classicalParams = Styles.defaultPreset().params;
const learnedParams = withOverrides(classicalParams, {
  edge: { engine: EdgeEngine.MODEL, modelId: LEARNED.edge.modelId },
} as TraceParamsInput);

test.describe.configure({ mode: "serial" });

for (const family of families) {
  test(`learned models bench: ${family}`, async () => {
    test.setTimeout(1_800_000);
    const teed = modelBytes("edge");
    const nafnet = modelBytes("denoise");
    test.skip(teed === null || nafnet === null, "TRACE_MODELS_DIR does not hold both models");
    const edgeRunner = await runnerFor("edge", teed!);
    const denoiseRunner = await runnerFor("denoise", nafnet!);
    const images = set.images.filter((i) => i.family === family);
    const cleanEntry = images.find((i) => i.variant === "clean");
    expect(cleanEntry, `${family} has a clean image`).toBeDefined();
    const cleanImage = readImage(path.join(BENCH, cleanEntry!.input));
    const cleanGrey = toGray(cleanImage);
    const rows: Row[] = [];
    const nafnetOnClean = denoiseScores(cleanGrey, (await nafnetDenoise(cleanImage, denoiseRunner)).image);
    try {
      edgeModelRegistry.clear();
      edgeModelRegistry.register(teedEdgeModel(edgeRunner));
      const cleanClassical = await traceRaster(cleanImage, classicalParams, false);
      const cleanLearned = await traceRaster(cleanImage, learnedParams, true);
      for (const image of images) {
        const pixels = readImage(path.join(BENCH, image.input));
        const truth = readTruth(image);
        const isClean = image.variant === "clean";
        const classical = isClean ? cleanClassical : await traceRaster(pixels, classicalParams, false);
        const learned = isClean ? cleanLearned : await traceRaster(pixels, learnedParams, true);
        const row: Row = {
          id: image.id,
          variant: image.variant,
          fidelityClassical: fScore(classical, truth),
          fidelityLearned: fScore(learned, truth),
          stabilityClassical: isClean ? null : fScore(classical, cleanClassical),
          stabilityLearned: isClean ? null : fScore(learned, cleanLearned),
        };
        if (image.noise !== null && image.noise.kind !== "light") {
          const noisy = { psnr: psnr(toGray(pixels), cleanGrey), ssim: ssim(toGray(pixels), cleanGrey) };
          const classicalClean = cleanPhoto(pixels).image;
          const denoised = await nafnetDenoise(pixels, denoiseRunner);
          const learnedClean = cleanPhoto(denoised.image, { mode: DenoiseMode.NONE, deblock: false }).image;
          Object.assign(row, {
            noisy,
            cleanPhotoClassical: denoiseScores(cleanGrey, classicalClean),
            nafnet: denoiseScores(cleanGrey, denoised.image),
            cleanPhotoLearned: denoiseScores(cleanGrey, learnedClean),
            nafnetTiles: denoised.tiles,
            nafnetMillis: Math.round(denoised.millis),
          });
        }
        rows.push(row);
      }
    } finally {
      edgeModelRegistry.clear();
    }
    const noisyRows = rows.filter((r) => r.variant !== "clean");
    const denoiseRows = rows.filter((r) => r.noisy !== undefined);
    const pick = (key: string, field: "psnr" | "ssim" | "meanShift") =>
      mean(denoiseRows.map((r) => (r[key] as { psnr: number; ssim: number; meanShift: number })[field]));
    const summary = {
      family,
      images: rows.length,
      fidelity: { classical: mean(rows.map((r) => r.fidelityClassical as number)), learned: mean(rows.map((r) => r.fidelityLearned as number)) },
      stability: {
        classical: mean(noisyRows.map((r) => r.stabilityClassical as number)),
        learned: mean(noisyRows.map((r) => r.stabilityLearned as number)),
      },
      psnr: { noisy: pick("noisy", "psnr"), classical: pick("cleanPhotoClassical", "psnr"), nafnet: pick("nafnet", "psnr"), learnedCleanPhoto: pick("cleanPhotoLearned", "psnr") },
      ssim: { noisy: pick("noisy", "ssim"), classical: pick("cleanPhotoClassical", "ssim"), nafnet: pick("nafnet", "ssim"), learnedCleanPhoto: pick("cleanPhotoLearned", "ssim") },
      meanShift: { classical: pick("cleanPhotoClassical", "meanShift"), nafnet: pick("nafnet", "meanShift") },
      nafnetOnClean,
      denoiseVariants: denoiseRows.map((r) => r.variant),
      nafnetMillisMean: mean(denoiseRows.map((r) => r.nafnetMillis as number)),
    };
    console.log(`models bench ${family}: ${JSON.stringify(summary)}`);
    writeOut(`web-models-${family}.json`, `${JSON.stringify({ format: "trace-models-bench@1", engine: "web", runtime: "onnxruntime-web wasm, 1 thread", summary, rows }, null, 2)}\n`);
    for (const value of [summary.fidelity.classical, summary.fidelity.learned, summary.psnr.nafnet, summary.ssim.nafnet]) {
      expect(Number.isFinite(value), `${family}: ${JSON.stringify(summary)}`).toBe(true);
    }
  });
}

test("learned models bench: the summary table", () => {
  test.skip(OUT === "", "TRACE_MODELS_BENCH_OUT is not set");
  const summaries = families
    .map((f) => path.join(OUT, `web-models-${f}.json`))
    .filter((file) => existsSync(file))
    .map((file) => (JSON.parse(readFileSync(file, "utf8")) as { summary: Record<string, Record<string, number | null>> & { family: string } }).summary);
  test.skip(summaries.length === 0, "no family ran");
  const lines = [
    "## Learned models bench (web, onnxruntime-web WASM)",
    "",
    "| Family | Fidelity classical | Fidelity learned | Stability classical | Stability learned |",
    "|---|---|---|---|---|",
    ...summaries.map((s) => `| ${s.family} | ${s.fidelity.classical} | ${s.fidelity.learned} | ${s.stability.classical} | ${s.stability.learned} |`),
    "",
    "| Family | PSNR noisy | PSNR Clean photo | PSNR NAFNet | PSNR NAFNet + Clean photo | SSIM noisy | SSIM Clean photo | SSIM NAFNet | SSIM NAFNet + Clean photo |",
    "|---|---|---|---|---|---|---|---|---|",
    ...summaries.map(
      (s) =>
        `| ${s.family} | ${s.psnr.noisy} | ${s.psnr.classical} | ${s.psnr.nafnet} | ${s.psnr.learnedCleanPhoto} | ${s.ssim.noisy} | ${s.ssim.classical} | ${s.ssim.nafnet} | ${s.ssim.learnedCleanPhoto} |`,
    ),
    "",
    "| Family | NAFNet on the clean image: PSNR | SSIM | mean grey shift | mean grey shift on noisy: Clean photo | NAFNet |",
    "|---|---|---|---|---|---|",
    ...summaries.map(
      (s) => `| ${s.family} | ${s.nafnetOnClean.psnr} | ${s.nafnetOnClean.ssim} | ${s.nafnetOnClean.meanShift} | ${s.meanShift.classical} | ${s.meanShift.nafnet} |`,
    ),
    "",
  ];
  writeOut("summary.md", lines.join("\n"));
});
