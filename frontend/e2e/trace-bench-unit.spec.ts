import { expect, test } from "@playwright/test";
import { createHash } from "node:crypto";
import { existsSync, mkdirSync, readFileSync, writeFileSync } from "node:fs";
import path from "node:path";
import { deflateSync, inflateSync } from "node:zlib";

import { GrayF, Mask, RgbaImage } from "@/lib/trace/engine/buffers";
import { withOverrides, type TraceParams, type TraceParamsInput } from "@/lib/trace/engine/params";
import { FillRule, VecDocument, compoundRuns, type VecPath } from "@/lib/trace/engine/path";
import { profile } from "@/lib/trace/engine/classify";
import { cleanPhoto } from "@/lib/trace/engine/cleanPhoto";
import { toGray } from "@/lib/trace/engine/color";
import * as ColourRegions from "@/lib/trace/engine/colourRegions";
import * as Noise from "@/lib/trace/engine/noise";
import { fill as fillPaths } from "@/lib/trace/engine/raster";
import { run, type StageOutput, type TraceResult } from "@/lib/trace/engine/pipeline";
import { workingPixelsFor } from "@/lib/trace/engine/resources";
import { DenoiseMode, EdgeEngine, LEARNED, VectorModeParam } from "@/lib/trace/engine/spec.generated";
import * as Styles from "@/lib/trace/engine/styles";
import * as Subjects from "@/lib/trace/engine/subjects";
import { write as writeSvg } from "@/lib/trace/engine/svgWriter";
import { denoisePlan, nafnetDenoise } from "@/lib/trace/models/nafnet";
import { tensorRunner } from "@/lib/trace/models/runtime";
import type { TensorRunner } from "@/lib/trace/models/tiles";

const ENGINE = "web";
const OTHER = "kotlin";
const BENCH = path.resolve(process.cwd(), "..", "trace-engine", "bench");
const CONFORMANCE = path.resolve(process.cwd(), "..", "trace-engine", "conformance");
const OUT = process.env.TRACE_BENCH_OUT ?? "";
const CORPUS = process.env.TRACE_BENCH_CORPUS ?? "";
const CURVE_STEPS = 16;
const RASTER_STEP = 0.25;
const SSIM_WINDOW = 7;
const PSNR_CAP = 99;
const HIGHER_IS_BETTER = ["fidelity", "stability", "psnrOut", "ssimOut", "regionIoU"] as const;
const LOWER_IS_BETTER = ["nodes", "paths", "svgBytes", "peakBytes", "deltaE"] as const;

interface BenchImage {
  readonly id: string;
  readonly family: string;
  readonly variant: string;
  readonly width: number;
  readonly height: number;
  readonly input: string;
  readonly clean: string;
  readonly truth: string;
  readonly truthKind: "ink" | "boundary";
  readonly labels?: string;
}

interface Preset {
  readonly id: string;
  readonly params: TraceParams;
}

type Run = Record<string, unknown>;

interface Bits {
  readonly width: number;
  readonly height: number;
  readonly bits: Uint8Array;
}

interface Traced {
  readonly result: TraceResult;
  readonly gray: GrayF | null;
  readonly denoised: GrayF | null;
}

const set = JSON.parse(readFileSync(path.join(BENCH, "set.json"), "utf8")) as {
  readonly images: readonly BenchImage[];
  readonly toleranceMarginPx: number;
};
const MARGIN = set.toleranceMarginPx;
const contract = (JSON.parse(readFileSync(path.join(CONFORMANCE, "TOLERANCES.json"), "utf8")) as {
  readonly bench: {
    readonly exact: readonly string[];
    readonly numeric: Readonly<Record<string, { readonly abs?: number; readonly rel?: number }>>;
  };
}).bench;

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

function presets(): Preset[] {
  const base = Styles.defaultPreset().params;
  return [{ id: "default", params: base }, ...Subjects.ALL.map((s) => ({ id: `subject:${s.id}`, params: s.adjust(base) }))];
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

function rasterise(doc: VecDocument, scale = 1): Bits {
  const width = Math.ceil(doc.width * scale);
  const height = Math.ceil(doc.height * scale);
  const bits = new Uint8Array(width * height);
  const mark = (x: number, y: number): void => {
    const px = Math.floor(x);
    const py = Math.floor(y);
    if (px >= 0 && py >= 0 && px < width && py < height) bits[py * width + px] = 1;
  };
  for (const p of paths(doc)) {
    const pts = samples(p);
    if (scale !== 1) for (let k = 0; k < pts.length; k++) pts[k] *= scale;
    mark(pts[0], pts[1]);
    for (let i = 2; i < pts.length; i += 2) {
      const x0 = pts[i - 2];
      const y0 = pts[i - 1];
      const steps = Math.max(1, Math.ceil(Math.sqrt((pts[i] - x0) * (pts[i] - x0) + (pts[i + 1] - y0) * (pts[i + 1] - y0)) / RASTER_STEP));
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

function readLabels(file: string): Uint8Array {
  const { payload } = inflate(file, "TRM1");
  return Uint8Array.from(payload);
}

function colourFidelity(doc: VecDocument, labels: Uint8Array, clean: RgbaImage): Run {
  const w = clean.width;
  const h = clean.height;
  const painted = new Int32Array(w * h).fill(-1);
  const fills: number[] = [];
  for (const layer of doc.layers) {
    for (const run of compoundRuns(layer.shapes)) {
      const fill = run[0].style.fill;
      if (fill === null) continue;
      let fi = fills.indexOf(fill);
      if (fi < 0) {
        fi = fills.length;
        fills.push(fill);
      }
      const cover = fillPaths(run.map((s) => s.path), w, h, FillRule.EVENODD, 4);
      for (let p = 0; p < w * h; p++) if (cover.data[p] >= 0.5) painted[p] = fi;
    }
  }
  let truthLabels = 0;
  for (let p = 0; p < labels.length; p++) if (labels[p] + 1 > truthLabels) truthLabels = labels[p] + 1;
  let iouSum = 0;
  let present = 0;
  for (let l = 0; l < truthLabels; l++) {
    const overlap = new Int32Array(fills.length);
    let truthCount = 0;
    for (let p = 0; p < labels.length; p++) {
      if (labels[p] !== l) continue;
      truthCount++;
      if (painted[p] >= 0) overlap[painted[p]]++;
    }
    if (truthCount === 0) continue;
    present++;
    let best = -1;
    for (let f = 0; f < fills.length; f++) if (best < 0 || overlap[f] > overlap[best]) best = f;
    if (best < 0) continue;
    let predicted = 0;
    for (let p = 0; p < painted.length; p++) if (painted[p] === best) predicted++;
    iouSum += overlap[best] / (truthCount + predicted - overlap[best]);
  }
  const fillLab = new Float64Array(3 * fills.length);
  for (let f = 0; f < fills.length; f++) ColourRegions.labOf(fills[f], fillLab, 3 * f);
  const lab = new Float64Array(3);
  let sum = 0;
  let count = 0;
  for (let p = 0; p < painted.length; p++) {
    const f = painted[p];
    if (f < 0) continue;
    ColourRegions.labOf(clean.pixels[p], lab, 0);
    sum += ColourRegions.deltaE00(fillLab[3 * f], fillLab[3 * f + 1], fillLab[3 * f + 2], lab[0], lab[1], lab[2]);
    count++;
  }
  return {
    regionIoU: present > 0 ? Math.floor((iouSum / present) * 1e6 + 0.5) / 1e6 : null,
    deltaE: count > 0 ? Math.floor((sum / count) * 1e6 + 0.5) / 1e6 : null,
  };
}

function round(v: number): number {
  return Math.round(v * 1e6) / 1e6;
}

async function traceOnce(image: RgbaImage, params: TraceParams, stages?: string[]): Promise<Traced> {
  let gray: GrayF | null = null;
  let denoised: GrayF | null = null;
  const result = await run(image, params, undefined, undefined, true, (id: string, output: StageOutput) => {
    if (id === "grayscale" && output instanceof GrayF) gray = output;
    if (id === "denoise" && output instanceof GrayF) denoised = output;
    if (stages !== undefined) stages.push(`${id}:${stageHash(output)}`);
  });
  return { result, gray, denoised };
}

function stageHash(output: StageOutput): string {
  const parts: Buffer[] = [];
  const i32 = (v: number) => {
    const b = Buffer.alloc(4);
    b.writeInt32LE(v | 0);
    parts.push(b);
  };
  const f32 = (v: number) => {
    const b = Buffer.alloc(4);
    b.writeFloatLE(v);
    parts.push(b);
  };
  const shapes = (list: readonly { path: VecPath }[]) => {
    i32(list.length);
    for (const { path: p } of list) {
      f32(p.start.x);
      f32(p.start.y);
      i32(p.segments.length);
      i32(p.closed ? 1 : 0);
      for (const s of p.segments) {
        if (s.kind === "line") {
          i32(1);
        } else if (s.kind === "cubic") {
          i32(3);
          f32(s.c1.x);
          f32(s.c1.y);
          f32(s.c2.x);
          f32(s.c2.y);
        } else {
          i32(2);
          f32(s.c.x);
          f32(s.c.y);
        }
        f32(s.to.x);
        f32(s.to.y);
      }
      i32(p.strokeWidths === null ? -1 : p.strokeWidths.length);
      if (p.strokeWidths !== null) for (const w of p.strokeWidths) f32(w);
    }
  };
  if (output instanceof RgbaImage) {
    i32(output.width);
    i32(output.height);
    const b = Buffer.alloc(output.pixels.length * 4);
    for (let k = 0; k < output.pixels.length; k++) b.writeUInt32LE(output.pixels[k], 4 * k);
    parts.push(b);
  } else if (output instanceof GrayF) {
    i32(output.width);
    i32(output.height);
    parts.push(Buffer.from(new Float32Array(output.data).buffer));
  } else if (output instanceof Mask) {
    i32(output.width);
    i32(output.height);
    const b = Buffer.alloc(output.data.length);
    for (let k = 0; k < output.data.length; k++) b[k] = output.data[k] ? 1 : 0;
    parts.push(b);
  } else if (output instanceof VecDocument) {
    shapes(output.layers.flatMap((l) => l.shapes));
  } else if (Array.isArray(output)) {
    shapes(output as readonly { path: VecPath }[]);
  } else {
    i32(-1);
  }
  return createHash("sha256").update(Buffer.concat(parts)).digest("hex").slice(0, 16);
}

function sameSize(a: GrayF | null, b: GrayF | null): boolean {
  return a !== null && b !== null && a.width === b.width && a.height === b.height;
}

function efficiency(result: TraceResult): Run {
  const doc = result.document;
  const all = paths(doc);
  let nodes = 0;
  for (const p of all) nodes += 1 + p.segments.length;
  return {
    nodes,
    paths: all.length,
    svgBytes: Buffer.byteLength(writeSvg(doc), "utf8"),
    peakBytes: result.peakBytes,
    stagePeakBytes: Object.fromEntries(result.stages.map((s) => [s.id, s.peakBytes])),
    stageMillis: Object.fromEntries(result.stages.map((s) => [s.id, s.millis])),
  };
}

async function benchFamily(family: string): Promise<Record<string, Run>> {
  const images = set.images.filter((i) => i.family === family);
  const runs: Record<string, Run> = {};
  const clean = new Map<string, { raster: Bits; gray: GrayF | null }>();
  for (const image of images) {
    const pixels = readImage(path.join(BENCH, image.input));
    const truth = readTruth(image);
    for (const preset of presets()) {
      const traced = await traceOnce(pixels, preset.params);
      const raster = rasterise(traced.result.document);
      const reference = clean.get(preset.id);
      if (image.variant === "clean") clean.set(preset.id, { raster, gray: traced.gray });
      const isClean = image.variant === "clean" || reference === undefined;
      const denoise = !isClean && sameSize(traced.gray, reference.gray) && sameSize(traced.denoised, reference.gray);
      runs[`${image.id}|${preset.id}`] = {
        fidelity: fScore(raster, truth),
        stability: isClean ? null : fScore(raster, reference!.raster),
        psnrIn: denoise ? psnr(traced.gray!, reference!.gray!) : null,
        psnrOut: denoise ? psnr(traced.denoised!, reference!.gray!) : null,
        ssimIn: denoise ? ssim(traced.gray!, reference!.gray!) : null,
        ssimOut: denoise ? ssim(traced.denoised!, reference!.gray!) : null,
        regionIoU: null,
        deltaE: null,
        ...efficiency(traced.result),
      };
    }
    if (image.labels !== undefined) {
      const params = withOverrides(Styles.defaultPreset().params, {
        output: { vectorMode: VectorModeParam.COLOUR_REGIONS },
      } as TraceParamsInput);
      const traced = await traceOnce(pixels, params);
      const cleanImage = readImage(path.join(BENCH, "set", `${image.clean}.rgba.z`));
      runs[`${image.id}|colour`] = {
        fidelity: null,
        stability: null,
        psnrIn: null,
        psnrOut: null,
        ssimIn: null,
        ssimOut: null,
        ...colourFidelity(traced.result.document, readLabels(path.join(BENCH, image.labels)), cleanImage),
        ...efficiency(traced.result),
      };
    }
  }
  return runs;
}

async function memorySweep(): Promise<Run[]> {
  const fixtures = (JSON.parse(readFileSync(path.join(CONFORMANCE, "fixtures.json"), "utf8")) as {
    fixtures: { id: string; input: string; style: string; subject: string | null; overrides: TraceParamsInput }[];
  }).fixtures.filter(
    (f) => f.subject === null && (f.overrides as { output?: { vectorMode?: string } }).output?.vectorMode !== VectorModeParam.COLOUR_REGIONS,
  );
  const rows: Run[] = [];
  for (const fixture of fixtures) {
    const image = readImage(path.join(CONFORMANCE, fixture.input));
    const base = withOverrides(Styles.byId(fixture.style)!.params, fixture.overrides);
    for (const engine of Object.values(EdgeEngine)) {
      const params = withOverrides(base, { edge: { engine } } as TraceParamsInput);
      const result = await run(image, params, undefined, undefined, true);
      rows.push({
        fixture: fixture.id,
        engine,
        sourcePixels: image.width * image.height,
        workingPixels: workingPixelsFor(image.width, image.height, params.preprocess.workingLongEdge),
        peakBytes: result.peakBytes,
        stagePeakBytes: Object.fromEntries(result.stages.map((s) => [s.id, s.peakBytes])),
      });
    }
  }
  return rows;
}

function write(name: string, body: unknown): void {
  mkdirSync(OUT, { recursive: true });
  writeFileSync(path.join(OUT, name), `${JSON.stringify(body, null, 2)}\n`);
}

function crossEngine(runs: Record<string, Run>, theirs: Record<string, Run>): string[] {
  const problems: string[] = [];
  for (const [key, mine] of Object.entries(runs)) {
    const other = theirs[key];
    if (other === undefined) {
      problems.push(`${key}: the ${OTHER} baseline has no such run`);
      continue;
    }
    for (const metric of contract.exact) {
      if (mine[metric] !== other[metric]) problems.push(`${key}.${metric}: ${ENGINE} ${mine[metric]}, ${OTHER} ${other[metric]}`);
    }
    for (const [metric, t] of Object.entries(contract.numeric)) {
      const a = mine[metric];
      const b = other[metric];
      const agree =
        typeof a === "number" && typeof b === "number"
          ? Math.abs(a - b) <= (t.abs ?? 0) + (t.rel ?? 0) * Math.abs(a)
          : a === b;
      if (!agree) problems.push(`${key}.${metric}: ${ENGINE} ${a}, ${OTHER} ${b}`);
    }
  }
  return problems;
}

function gate(runs: Record<string, Run>, family: string): string[] {
  const file = path.join(BENCH, "baseline.json");
  if (!existsSync(file)) return ["trace-engine/bench/baseline.json is missing; run python trace-engine/bench/update_baseline.py"];
  const baseline = JSON.parse(readFileSync(file, "utf8")) as {
    tolerance: Record<string, { abs?: number; rel?: number }>;
    engines: Record<string, { runs: Record<string, Run> }>;
  };
  const mine = baseline.engines[ENGINE]?.runs ?? {};
  const problems: string[] = [];
  const keys = Object.keys(mine).filter((k) => k.startsWith(`${family}-`));
  if (keys.length !== Object.keys(runs).length) {
    problems.push(`${family}: the baseline has ${keys.length} runs and this engine made ${Object.keys(runs).length}`);
  }
  for (const key of keys) {
    const was = mine[key];
    const now = runs[key];
    if (now === undefined) {
      problems.push(`${key}: missing from this run`);
      continue;
    }
    for (const metric of [...HIGHER_IS_BETTER, ...LOWER_IS_BETTER]) {
      const before = was[metric];
      const after = now[metric];
      if (typeof before !== "number") continue;
      if (typeof after !== "number") {
        problems.push(`${key}.${metric}: was ${before}, now missing`);
        continue;
      }
      const t = baseline.tolerance[metric] ?? {};
      const slack = (t.abs ?? 0) + (t.rel ?? 0) * Math.abs(before);
      const worse = (HIGHER_IS_BETTER as readonly string[]).includes(metric) ? before - after : after - before;
      if (worse > slack) problems.push(`${key}.${metric}: ${before} -> ${after}, worse by more than ${slack}`);
    }
  }
  problems.push(...crossEngine(runs, baseline.engines[OTHER]?.runs ?? {}));
  return problems;
}

test.describe.configure({ mode: "parallel" });

const families = Array.from(new Set(set.images.map((i) => i.family)));

for (const family of families) {
  test(`bench: ${family}`, async () => {
    test.skip(CORPUS !== "", "a private corpus run measures the corpus only");
    test.setTimeout(900_000);
    const runs = await benchFamily(family);
    if (OUT !== "") {
      write(`${ENGINE}-${family}.json`, { format: "trace-bench-runs@1", engine: ENGINE, family, runs });
      return;
    }
    const problems = gate(runs, family);
    expect(problems, problems.join("\n")).toEqual([]);
  });
}

test("bench: the classifier names the labelled kinds", async () => {
  test.skip(CORPUS !== "", "a private corpus run measures the corpus only");
  test.setTimeout(600_000);
  const doc = JSON.parse(readFileSync(path.join(BENCH, "classifier.json"), "utf8")) as {
    accuracy: Record<string, number>;
    items: { id: string; input: string; kind: string; split: string }[];
  };
  const right: Record<string, number> = {};
  for (const item of doc.items) {
    const kind = profile(readImage(path.resolve(BENCH, "..", item.input))).kind;
    right[item.split] = (right[item.split] ?? 0) + (kind === item.kind ? 1 : 0);
  }
  for (const [split, floor] of Object.entries(doc.accuracy)) expect(right[split] ?? 0, split).toBeGreaterThanOrEqual(floor);
});

test("bench: memory sweep over the conformance fixtures", async () => {
  test.skip(OUT === "" || CORPUS !== "", "the sweep only runs when the baseline is being updated");
  test.setTimeout(900_000);
  write(`${ENGINE}-memory.json`, { format: "trace-bench-memory@1", engine: ENGINE, rows: await memorySweep() });
});

interface CorpusEntry {
  readonly id: string;
  readonly kind: string;
  readonly width: number;
  readonly height: number;
  readonly input: string;
  readonly perturbed: string;
  readonly crop: string;
}

type Ort = typeof import("onnxruntime-web");

const PRIVATE = process.env.TRACE_BENCH_PRIVATE ?? "";
const MODELS_DIR = process.env.TRACE_MODELS_DIR ?? "";
const SHARDS = Math.max(1, Math.floor(Number(process.env.TRACE_BENCH_SHARDS ?? "1")) || 1);
const DETAIL_SIGMA = 2;
const DETAIL_BORDER = 8;
const EDGE_QUANTILE = 0.9;
const FLAT_QUANTILE = 0.4;

function corpusEntries(): CorpusEntry[] {
  if (CORPUS === "") return [];
  return (JSON.parse(readFileSync(path.join(CORPUS, "corpus.json"), "utf8")) as { images: CorpusEntry[] }).images;
}

function failure(err: unknown): string {
  return err instanceof Error ? `${err.name}: ${err.message}` : String(err);
}

function presetFile(id: string, preset: string): string {
  return `${id}~${preset.replace(/[^A-Za-z0-9-]/g, "-")}.bits.z`;
}

function header(magic: string, width: number, height: number): Buffer {
  const head = Buffer.alloc(12);
  head.write(magic, 0, "latin1");
  head.writeUInt32LE(width, 4);
  head.writeUInt32LE(height, 8);
  return head;
}

function writeBits(dir: string, name: string, raster: Bits): void {
  mkdirSync(dir, { recursive: true });
  const body = Buffer.from(raster.bits.buffer, raster.bits.byteOffset, raster.bits.byteLength);
  writeFileSync(path.join(dir, name), deflateSync(Buffer.concat([header("TRB1", raster.width, raster.height), body]), { level: 1 }));
}

function writeRgba(dir: string, name: string, image: RgbaImage): void {
  mkdirSync(dir, { recursive: true });
  const body = Buffer.alloc(4 * image.pixels.length);
  for (let i = 0; i < image.pixels.length; i++) {
    const v = image.pixels[i];
    const o = 4 * i;
    body[o] = (v >>> 16) & 255;
    body[o + 1] = (v >>> 8) & 255;
    body[o + 2] = v & 255;
    body[o + 3] = v >>> 24;
  }
  writeFileSync(path.join(dir, name), deflateSync(Buffer.concat([header("TRC1", image.width, image.height), body]), { level: 1 }));
}

async function corpusTrace(entry: CorpusEntry): Promise<Run> {
  const photo = readImage(path.join(CORPUS, entry.input));
  const perturbed = readImage(path.join(CORPUS, entry.perturbed));
  const base = Styles.defaultPreset().params;
  const chosen: Preset[] = [{ id: "default", params: base }];
  let classifier: Run;
  try {
    const p = profile(photo);
    const suggested = Subjects.suggestFor(p);
    classifier = {
      kind: p.kind ?? null,
      confidence: typeof p.confidence === "number" ? round(p.confidence) : null,
      subject: suggested.id,
    };
    chosen.push({ id: "suggested", params: suggested.adjust(base) });
  } catch (err) {
    classifier = { error: failure(err) };
  }
  const runs: Record<string, Run> = {};
  for (const preset of chosen) {
    try {
      const stages: string[] = [];
      const a = await traceOnce(photo, preset.params, stages);
      const raster = rasterise(a.result.document);
      const traceScale = Math.min(1, preset.params.preprocess.workingLongEdge / Math.max(photo.width, photo.height));
      let stability: number | null = null;
      let perturbedError: string | null = null;
      try {
        const b = await traceOnce(perturbed, preset.params);
        stability = fScore(rasterise(b.result.document, traceScale), rasterise(a.result.document, traceScale));
      } catch (err) {
        perturbedError = failure(err);
      }
      if (PRIVATE !== "") writeBits(path.join(PRIVATE, ENGINE), presetFile(entry.id, preset.id), raster);
      runs[preset.id] = {
        stability,
        perturbedError,
        svgSha256: createHash("sha256").update(writeSvg(a.result.document), "utf8").digest("hex"),
        stageHashes: stages,
        totalMillis: a.result.totalMillis,
        notes: a.result.notes.length,
        ...efficiency(a.result),
      };
    } catch (err) {
      runs[preset.id] = { error: failure(err) };
    }
  }
  return { id: entry.id, kind: entry.kind, width: photo.width, height: photo.height, classifier, runs };
}

function gaussian(src: ArrayLike<number>, w: number, h: number, sigma: number): Float64Array {
  const r = Math.ceil(3 * sigma);
  const kernel = new Float64Array(2 * r + 1);
  let sum = 0;
  for (let i = 0; i <= 2 * r; i++) {
    kernel[i] = Math.exp(-((i - r) * (i - r)) / (2 * sigma * sigma));
    sum += kernel[i];
  }
  for (let i = 0; i <= 2 * r; i++) kernel[i] /= sum;
  const across = new Float64Array(w * h);
  for (let y = 0; y < h; y++) {
    for (let x = 0; x < w; x++) {
      let acc = 0;
      for (let k = -r; k <= r; k++) {
        const sx = x + k < 0 ? 0 : x + k >= w ? w - 1 : x + k;
        acc += kernel[k + r] * src[y * w + sx];
      }
      across[y * w + x] = acc;
    }
  }
  const out = new Float64Array(w * h);
  for (let y = 0; y < h; y++) {
    for (let x = 0; x < w; x++) {
      let acc = 0;
      for (let k = -r; k <= r; k++) {
        const sy = y + k < 0 ? 0 : y + k >= h ? h - 1 : y + k;
        acc += kernel[k + r] * across[sy * w + x];
      }
      out[y * w + x] = acc;
    }
  }
  return out;
}

function sobel(d: ArrayLike<number>, w: number, h: number): Float64Array {
  const out = new Float64Array(w * h);
  for (let y = 1; y < h - 1; y++) {
    for (let x = 1; x < w - 1; x++) {
      const i = y * w + x;
      const gx = d[i - w + 1] + 2 * d[i + 1] + d[i + w + 1] - d[i - w - 1] - 2 * d[i - 1] - d[i + w - 1];
      const gy = d[i + w - 1] + 2 * d[i + w] + d[i + w + 1] - d[i - w - 1] - 2 * d[i - w] - d[i - w + 1];
      out[i] = Math.sqrt(gx * gx + gy * gy);
    }
  }
  return out;
}

function detailScores(original: GrayF, variants: Record<string, GrayF>): Record<string, Run> {
  const w = original.width;
  const h = original.height;
  const structure = sobel(gaussian(original.data, w, h, DETAIL_SIGMA), w, h);
  const inside: number[] = [];
  for (let y = DETAIL_BORDER; y < h - DETAIL_BORDER; y++) for (let x = DETAIL_BORDER; x < w - DETAIL_BORDER; x++) inside.push(y * w + x);
  const sorted = Float64Array.from(inside, (i) => structure[i]).sort();
  const edgeCut = sorted[Math.floor(EDGE_QUANTILE * (sorted.length - 1))];
  const flatCut = sorted[Math.floor(FLAT_QUANTILE * (sorted.length - 1))];
  const base = sobel(original.data, w, h);
  let edgeBase = 0;
  let flatBase = 0;
  for (const i of inside) {
    if (structure[i] >= edgeCut) edgeBase += base[i];
    if (structure[i] <= flatCut) flatBase += base[i] * base[i];
  }
  const out: Record<string, Run> = {};
  for (const [name, variant] of Object.entries(variants)) {
    const s = sobel(variant.data, w, h);
    let edge = 0;
    let flat = 0;
    for (const i of inside) {
      if (structure[i] >= edgeCut) edge += s[i];
      if (structure[i] <= flatCut) flat += s[i] * s[i];
    }
    out[name] = {
      edgeRetention: edgeBase > 0 ? round(edge / edgeBase) : null,
      flatResidual: flatBase > 0 ? round(Math.sqrt(flat / flatBase)) : null,
    };
  }
  return out;
}

function noiseOf(image: RgbaImage): Run {
  const e = Noise.estimate(image);
  return { sigmaY: round(e.sigmaY), sigmaCb: round(e.sigmaCb), sigmaCr: round(e.sigmaCr) };
}

let ortModule: Promise<Ort> | null = null;

async function denoiseRunner(): Promise<TensorRunner> {
  const entry = LEARNED.denoise;
  const bytes = new Uint8Array(readFileSync(path.join(MODELS_DIR, entry.modelId, entry.fileName)));
  expect(bytes.byteLength).toBe(entry.bytes);
  expect(createHash("sha256").update(bytes).digest("hex")).toBe(entry.sha256);
  ortModule ??= import("onnxruntime-web").then((m) => {
    const ort = ((m as unknown as { default?: Ort }).default ?? m) as Ort;
    ort.env.wasm.numThreads = 1;
    return ort;
  });
  const ort = await ortModule;
  const session = await ort.InferenceSession.create(bytes, { executionProviders: ["wasm"], graphOptimizationLevel: "basic" });
  return tensorRunner(
    ort.Tensor as unknown as Parameters<typeof tensorRunner>[0],
    session as unknown as Parameters<typeof tensorRunner>[1],
    "image_rgb",
    "denoised_rgb",
  );
}

async function corpusDenoise(entry: CorpusEntry, runner: TensorRunner): Promise<Run> {
  const crop = readImage(path.join(CORPUS, entry.crop));
  try {
    const classicalStarted = performance.now();
    const classical = cleanPhoto(crop);
    const classicalMillis = performance.now() - classicalStarted;
    const learnedStarted = performance.now();
    const denoised = await nafnetDenoise(crop, runner);
    const learned = cleanPhoto(denoised.image, { mode: DenoiseMode.NONE, deblock: false });
    const learnedMillis = performance.now() - learnedStarted;
    const full = denoisePlan(entry.width, entry.height);
    if (PRIVATE !== "") {
      const dir = path.join(PRIVATE, "denoise");
      writeRgba(dir, `${entry.id}.original.rgba.z`, crop);
      writeRgba(dir, `${entry.id}.classical.rgba.z`, classical.image);
      writeRgba(dir, `${entry.id}.learned.rgba.z`, learned.image);
    }
    return {
      id: entry.id,
      kind: entry.kind,
      cropWidth: crop.width,
      cropHeight: crop.height,
      noise: { original: noiseOf(crop), classical: noiseOf(classical.image), learned: noiseOf(learned.image) },
      detail: detailScores(toGray(crop), { classical: toGray(classical.image), learned: toGray(learned.image) }),
      classical: {
        appliedMode: classical.report.params.appliedMode,
        effectiveSigma: round(classical.report.params.effectiveSigma),
        deblocked: classical.report.deblocked,
        millis: Math.round(classicalMillis),
      },
      learned: {
        tiles: denoised.tiles,
        firstTileMs: Math.round(denoised.firstTileMs),
        millis: Math.round(learnedMillis),
        fullPhotoTiles: full.count,
        fullPhotoEstimateMs: Math.round(denoised.firstTileMs * full.count),
        overWebBudget: denoised.firstTileMs * full.count > LEARNED.denoise.budgetWebMs,
        overAndroidBudget: denoised.firstTileMs * full.count > LEARNED.denoise.budgetAndroidMs,
      },
    };
  } catch (err) {
    return { id: entry.id, kind: entry.kind, error: failure(err) };
  }
}

for (let shard = 0; shard < SHARDS; shard++) {
  test(`bench: private corpus traces, shard ${shard + 1} of ${SHARDS}`, async () => {
    test.skip(CORPUS === "", "no private corpus was given");
    test.setTimeout(10_800_000);
    const entries = corpusEntries().filter((_, i) => i % SHARDS === shard);
    const rows: Run[] = [];
    for (const entry of entries) rows.push(await corpusTrace(entry));
    if (OUT !== "") write(`${ENGINE}-corpus-trace-${shard + 1}.json`, { format: "trace-bench-corpus-trace@1", engine: ENGINE, rows });
    expect(rows.length).toBe(entries.length);
  });

  test(`bench: private corpus denoise, shard ${shard + 1} of ${SHARDS}`, async () => {
    test.skip(CORPUS === "" || MODELS_DIR === "", "the denoise comparison needs the private corpus and the learned denoiser");
    test.setTimeout(10_800_000);
    const entries = corpusEntries().filter((_, i) => i % SHARDS === shard);
    const runner = await denoiseRunner();
    const rows: Run[] = [];
    for (const entry of entries) rows.push(await corpusDenoise(entry, runner));
    if (OUT !== "") write(`${ENGINE}-corpus-denoise-${shard + 1}.json`, { format: "trace-bench-corpus-denoise@1", engine: ENGINE, rows });
    expect(rows.length).toBe(entries.length);
  });
}
