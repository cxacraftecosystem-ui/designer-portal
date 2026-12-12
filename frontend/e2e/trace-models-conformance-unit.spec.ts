import { expect, test } from "@playwright/test";
import { createHash } from "node:crypto";
import { existsSync, mkdirSync, readFileSync, writeFileSync } from "node:fs";
import path from "node:path";
import { inflateSync } from "node:zlib";

import { GrayF, Mask, RgbaImage } from "@/lib/trace/engine/buffers";
import { withOverrides, type TraceParamsInput } from "@/lib/trace/engine/params";
import { VecDocument, type VecPath, type VecShape } from "@/lib/trace/engine/path";
import { edgeModelRegistry, run, type StageOutput } from "@/lib/trace/engine/pipeline";
import { EdgeEngine, LEARNED } from "@/lib/trace/engine/spec.generated";
import * as Styles from "@/lib/trace/engine/styles";
import { nafnetDenoise, nafnetTileInput } from "@/lib/trace/models/nafnet";
import { tensorRunner } from "@/lib/trace/models/runtime";
import { teedEdges } from "@/lib/trace/models/teed";
import { planTiles, visitTiles, type TileAxis, type TensorRunner } from "@/lib/trace/models/tiles";

const ENGINE_ROOT = path.resolve(process.cwd(), "..", "trace-engine");
const MODELS = path.join(ENGINE_ROOT, "conformance", "models");
const MODELS_DIR = process.env.TRACE_MODELS_DIR ?? "";
const REQUIRED = process.env.TRACE_MODELS_REQUIRED === "1";
const OUT = process.env.TRACE_MODELS_OUT ?? "";
const WRITE = process.env.TRACE_MODELS_WRITE === "1";
const QUANTILES = [0.01, 0.05, 0.25, 0.5, 0.75, 0.95, 0.99];
const CURVE_STEPS = 16;
const TILE_PLANS = [
  { width: 128, height: 96, tile: 64, overlap: 16, multiple: 8 },
  { width: 128, height: 96, tile: 64, overlap: 16, multiple: 16 },
  { width: 256, height: 192, tile: LEARNED.edge.tile, overlap: LEARNED.edge.overlap, multiple: LEARNED.edge.multiple },
  { width: 256, height: 192, tile: LEARNED.denoise.tile, overlap: LEARNED.denoise.overlap, multiple: LEARNED.denoise.multiple },
  { width: 1000, height: 700, tile: LEARNED.denoise.tile, overlap: LEARNED.denoise.overlap, multiple: LEARNED.denoise.multiple },
  { width: 4200, height: 240, tile: LEARNED.edge.tile, overlap: LEARNED.edge.overlap, multiple: LEARNED.edge.multiple },
  { width: 37, height: 53, tile: LEARNED.edge.tile, overlap: LEARNED.edge.overlap, multiple: LEARNED.edge.multiple },
] as const;

type Role = "edge" | "denoise";
type Deviation = { maxAbs: number; meanAbs: number };
type Limit = { maxAbs: number; meanAbs?: number };
type Summary = Record<string, unknown>;

interface ReferenceCase {
  readonly model: Role;
  readonly height: number;
  readonly width: number;
  readonly inputSha256: string;
  readonly reference: string;
}

interface PostEdgeImage {
  readonly id: string;
  readonly input: string;
  readonly width: number;
  readonly height: number;
  readonly edgeInputSha256: string;
  readonly edgeMapSha256: string;
  readonly edgeMap: string;
  readonly stages: readonly Summary[];
  readonly notes: readonly string[];
}

const reference = JSON.parse(readFileSync(path.join(MODELS, "reference.json"), "utf8")) as { cases: ReferenceCase[] };
const limits = JSON.parse(readFileSync(path.join(MODELS, "tolerances.json"), "utf8")) as {
  reference: Record<Role, Limit>;
  crossRuntime: Record<Role | "denoiseTiledLevels", Limit>;
  tiling: { width: number; height: number; tile: number; overlap: number; single: number; edge: Limit; denoiseLevels: Limit; denoiseBlendLevels: Limit };
  postEdge: { images: string[] };
};
const contract = JSON.parse(readFileSync(path.join(ENGINE_ROOT, "conformance", "TOLERANCES.json"), "utf8")) as {
  exact: readonly string[];
  numeric: Readonly<Record<string, { abs?: number; rel?: number }>>;
};

function pattern(c: number, y: number, x: number): number {
  return (x * 37 + y * 91 + c * 53 + ((x * y) % 61) * 3) % 256;
}

function teedInput(h: number, w: number): Float32Array {
  const means = [LEARNED.edge.meanB, LEARNED.edge.meanG, LEARNED.edge.meanR];
  const out = new Float32Array(3 * h * w);
  for (let c = 0; c < 3; c++) for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) out[(c * h + y) * w + x] = pattern(c, y, x) - means[c];
  return out;
}

function nafnetInput(h: number, w: number): Float32Array {
  const out = new Float32Array(3 * h * w);
  for (let c = 0; c < 3; c++) for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) out[(c * h + y) * w + x] = pattern(c, y, x) / 255;
  return out;
}

function patternGrey(h: number, w: number): GrayF {
  const g = new GrayF(w, h);
  for (let i = 0; i < h * w; i++) g.data[i] = pattern(0, Math.floor(i / w), i % w) / 255;
  return g;
}

function patternImage(h: number, w: number): RgbaImage {
  const px = new Uint32Array(h * w);
  for (let i = 0; i < px.length; i++) {
    const y = Math.floor(i / w);
    const x = i % w;
    px[i] = ((0xff << 24) | (pattern(0, y, x) << 16) | (pattern(1, y, x) << 8) | pattern(2, y, x)) >>> 0;
  }
  return new RgbaImage(w, h, px);
}

function bytesOf(values: Float32Array | Float64Array | Uint32Array): Buffer {
  return Buffer.from(values.buffer, values.byteOffset, values.byteLength);
}

function sha256(bytes: Uint8Array): string {
  return createHash("sha256").update(bytes).digest("hex");
}

function floats(raw: Buffer): Float32Array {
  const copy = new Uint8Array(raw.byteLength);
  copy.set(raw);
  return new Float32Array(copy.buffer);
}

function uint32s(raw: Buffer): Uint32Array {
  const copy = new Uint8Array(raw.byteLength);
  copy.set(raw);
  return new Uint32Array(copy.buffer);
}

function deviation(a: ArrayLike<number>, b: ArrayLike<number>): Deviation {
  expect(b.length, "output length").toBe(a.length);
  let maxAbs = 0;
  let sum = 0;
  for (let i = 0; i < a.length; i++) {
    const d = Math.abs(a[i] - b[i]);
    if (d > maxAbs) maxAbs = d;
    sum += d;
  }
  return { maxAbs, meanAbs: sum / a.length };
}

function levels(a: Uint32Array, b: Uint32Array): Deviation {
  expect(b.length).toBe(a.length);
  let maxAbs = 0;
  let sum = 0;
  for (let i = 0; i < a.length; i++) {
    for (const shift of [16, 8, 0]) {
      const d = Math.abs(((a[i] >>> shift) & 0xff) - ((b[i] >>> shift) & 0xff));
      if (d > maxAbs) maxAbs = d;
      sum += d;
    }
  }
  return { maxAbs, meanAbs: sum / (3 * a.length) };
}

function within(d: Deviation, limit: Limit): boolean {
  return d.maxAbs <= limit.maxAbs && (limit.meanAbs === undefined || d.meanAbs <= limit.meanAbs);
}

function report(name: string, body: unknown): void {
  if (OUT === "") return;
  mkdirSync(OUT, { recursive: true });
  writeFileSync(path.join(OUT, name), `${JSON.stringify(body, null, 2)}\n`);
}

function jvmOutput(name: string): Buffer | null {
  const file = OUT === "" ? "" : path.join(OUT, name);
  if (file !== "" && existsSync(file)) return readFileSync(file);
  if (REQUIRED) throw new Error(`TRACE_MODELS_REQUIRED=1 but the JVM output ${name} is not in TRACE_MODELS_OUT`);
  return null;
}

function modelBytes(role: Role): Uint8Array | null {
  const entry = LEARNED[role];
  const file = MODELS_DIR === "" ? "" : path.join(MODELS_DIR, entry.modelId, entry.fileName);
  if (file === "" || !existsSync(file)) {
    if (REQUIRED) throw new Error(`TRACE_MODELS_REQUIRED=1 but ${entry.modelId}/${entry.fileName} is not under TRACE_MODELS_DIR`);
    return null;
  }
  const bytes = new Uint8Array(readFileSync(file));
  expect(bytes.byteLength, `${entry.modelId} size`).toBe(entry.bytes);
  expect(sha256(bytes), `${entry.modelId} SHA-256`).toBe(entry.sha256);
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

async function blendedTiles(image: RgbaImage, runner: TensorRunner, tile: number, overlap: number): Promise<Uint32Array> {
  const w = image.width;
  const h = image.height;
  const plan = planTiles(w, h, tile, overlap, LEARNED.denoise.multiple);
  const pw = plan.x.padded;
  const ph = plan.y.padded;
  const acc = new Float64Array(3 * w * h);
  for (const visit of visitTiles(plan)) {
    const rgb = await runner(nafnetTileInput(image, visit.x0, visit.y0, pw, ph), 3, ph, pw);
    for (let c = 0; c < 3; c++) {
      for (let ty = 0; ty < plan.y.size; ty++) {
        for (let tx = 0; tx < plan.x.size; tx++) {
          const weight = plan.x.weights[visit.column][tx] * plan.y.weights[visit.row][ty];
          acc[c * w * h + (visit.y0 + ty) * w + visit.x0 + tx] += rgb[c * pw * ph + ty * pw + tx] * weight;
        }
      }
    }
  }
  const byte = (v: number) => Math.round(Math.min(1, Math.max(0, v)) * 255);
  const out = new Uint32Array(w * h);
  for (let i = 0; i < out.length; i++) {
    out[i] = ((image.pixels[i] & 0xff000000) | (byte(acc[i]) << 16) | (byte(acc[w * h + i]) << 8) | byte(acc[2 * w * h + i])) >>> 0;
  }
  return out;
}

function axisRecord(axis: TileAxis): Summary {
  return { origins: [...axis.origins], size: axis.size, padded: axis.padded };
}

function planRecord(c: (typeof TILE_PLANS)[number]): Summary {
  const plan = planTiles(c.width, c.height, c.tile, c.overlap, c.multiple);
  const weights: number[] = [];
  for (const axis of [plan.x, plan.y]) for (const w of axis.weights) weights.push(...w);
  return {
    width: c.width,
    height: c.height,
    tile: c.tile,
    overlap: c.overlap,
    multiple: c.multiple,
    count: plan.count,
    x: axisRecord(plan.x),
    y: axisRecord(plan.y),
    weightsSha256: sha256(bytesOf(Float64Array.from(weights))),
  };
}

function readImage(file: string): RgbaImage {
  const raw = inflateSync(readFileSync(file));
  expect(raw.subarray(0, 4).toString("latin1")).toBe("TRC1");
  const width = raw.readUInt32LE(4);
  const height = raw.readUInt32LE(8);
  const pixels = new Uint32Array(width * height);
  for (let i = 0; i < pixels.length; i++) {
    const o = 12 + 4 * i;
    pixels[i] = ((raw[o + 3] << 24) | (raw[o] << 16) | (raw[o + 1] << 8) | raw[o + 2]) >>> 0;
  }
  return new RgbaImage(width, height, pixels);
}

function moments(values: Float64Array): Summary {
  const n = values.length;
  let sum = 0;
  for (let i = 0; i < n; i++) sum += values[i];
  const mean = sum / n;
  let sq = 0;
  for (let i = 0; i < n; i++) sq += (values[i] - mean) * (values[i] - mean);
  const sorted = Float64Array.from(values).sort();
  return { mean, std: Math.sqrt(sq / n), q: QUANTILES.map((q) => sorted[Math.floor(q * (n - 1))]) };
}

function components(data: Uint8Array, width: number, height: number): number {
  const seen = new Uint8Array(data.length);
  const stack = new Int32Array(data.length);
  let count = 0;
  for (let start = 0; start < data.length; start++) {
    if (data[start] === 0 || seen[start] !== 0) continue;
    count++;
    let top = 0;
    stack[top++] = start;
    seen[start] = 1;
    while (top > 0) {
      const i = stack[--top];
      const x = i % width;
      const y = (i - x) / width;
      for (let dy = -1; dy <= 1; dy++) {
        const ny = y + dy;
        if (ny < 0 || ny >= height) continue;
        for (let dx = -1; dx <= 1; dx++) {
          const nx = x + dx;
          if (nx < 0 || nx >= width) continue;
          const j = ny * width + nx;
          if (data[j] !== 0 && seen[j] === 0) {
            seen[j] = 1;
            stack[top++] = j;
          }
        }
      }
    }
  }
  return count;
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

function geometry(paths: readonly VecPath[]): Summary {
  let nodes = 0;
  let length = 0;
  let minX = Infinity;
  let minY = Infinity;
  let maxX = -Infinity;
  let maxY = -Infinity;
  for (const p of paths) {
    nodes += 1 + p.segments.length;
    const pts = samples(p);
    for (let i = 0; i < pts.length; i += 2) {
      minX = Math.min(minX, pts[i]);
      minY = Math.min(minY, pts[i + 1]);
      maxX = Math.max(maxX, pts[i]);
      maxY = Math.max(maxY, pts[i + 1]);
      if (i >= 2) length += Math.hypot(pts[i] - pts[i - 2], pts[i + 1] - pts[i - 1]);
    }
  }
  const bbox = paths.length === 0 ? [0, 0, 0, 0] : [minX, minY, maxX, maxY];
  return { paths: paths.length, nodes, length, bbox };
}

function summarise(output: StageOutput): Summary {
  if (output === null) return { kind: "none" };
  if (output instanceof RgbaImage) {
    const luma = new Float64Array(output.pixels.length);
    for (let i = 0; i < luma.length; i++) {
      const px = output.pixels[i];
      luma[i] = (((px >>> 16) & 255) + ((px >>> 8) & 255) + (px & 255)) / 765;
    }
    return { kind: "rgba", width: output.width, height: output.height, ...moments(luma) };
  }
  if (output instanceof GrayF) {
    return { kind: "gray", width: output.width, height: output.height, ...moments(Float64Array.from(output.data)) };
  }
  if (output instanceof Mask) {
    const data = Uint8Array.from(output.data, (v) => (v !== 0 ? 1 : 0));
    let count = 0;
    for (let i = 0; i < data.length; i++) count += data[i];
    return {
      kind: "mask",
      width: output.width,
      height: output.height,
      count,
      components: components(data, output.width, output.height),
      hash: createHash("sha256").update(data).digest("hex").slice(0, 16),
    };
  }
  if (output instanceof VecDocument) {
    const shapes = output.layers.flatMap((layer) => [...layer.shapes]);
    return { kind: "document", width: output.width, height: output.height, ...geometry(shapes.map((s) => s.path)) };
  }
  return { kind: "shapes", ...geometry(output.map((s: VecShape) => s.path)) };
}

function compareSummary(where: string, expected: Summary, actual: Summary, problems: string[], drift: Record<string, number>): void {
  for (const key of new Set([...Object.keys(expected), ...Object.keys(actual)])) {
    const e = expected[key];
    const a = actual[key];
    const t = contract.numeric[key];
    if (t !== undefined && !contract.exact.includes(key)) {
      const es = Array.isArray(e) ? (e as number[]) : [e as number];
      const as = Array.isArray(a) ? (a as number[]) : [a as number];
      if (es.length !== as.length || as.some((v) => typeof v !== "number")) {
        problems.push(`${where}.${key}: expected ${JSON.stringify(e)}, got ${JSON.stringify(a)}`);
        continue;
      }
      es.forEach((v, i) => {
        const d = Math.abs(as[i] - v);
        drift[key] = Math.max(drift[key] ?? 0, d);
        if (d > (t.abs ?? 0) + (t.rel ?? 0) * Math.abs(v)) problems.push(`${where}.${key}: expected ${JSON.stringify(e)}, got ${JSON.stringify(a)}`);
      });
    } else if (JSON.stringify(e) !== JSON.stringify(a)) {
      problems.push(`${where}.${key}: expected ${JSON.stringify(e)}, got ${JSON.stringify(a)}`);
    }
  }
}

test.describe.configure({ mode: "serial" });

test("the inputs hash as the Python reference", () => {
  expect(reference.cases.length).toBe(4);
  for (const c of reference.cases) {
    const input = c.model === "edge" ? teedInput(c.height, c.width) : nafnetInput(c.height, c.width);
    expect(sha256(bytesOf(input)), `${c.model} ${c.height}x${c.width}`).toBe(c.inputSha256);
  }
});

test("the tile plans match tiles.json, which the Kotlin runner checks too", () => {
  const plans = TILE_PLANS.map(planRecord);
  const file = path.join(MODELS, "tiles.json");
  if (WRITE) {
    writeFileSync(file, `${JSON.stringify({ format: "trace-models-tiles@1", writer: "frontend/e2e/trace-models-conformance-unit.spec.ts", plans }, null, 2)}\n`);
    return;
  }
  expect(plans).toEqual((JSON.parse(readFileSync(file, "utf8")) as { plans: Summary[] }).plans);
});

for (const role of ["edge", "denoise"] as const) {
  test(`${role}: onnxruntime-web matches PyTorch and the JVM`, async () => {
    test.setTimeout(300_000);
    const bytes = modelBytes(role);
    test.skip(bytes === null, "TRACE_MODELS_DIR does not hold the model");
    const runner = await runnerFor(role, bytes!);
    const rows: Summary[] = [];
    const problems: string[] = [];
    for (const c of reference.cases.filter((r) => r.model === role)) {
      const input = role === "edge" ? teedInput(c.height, c.width) : nafnetInput(c.height, c.width);
      const got = await runner(input, 3, c.height, c.width);
      const vsPyTorch = deviation(floats(Buffer.from(c.reference, "base64")), got);
      const jvm = jvmOutput(`jvm-${role}-${c.height}x${c.width}.f32`);
      const vsJvm = jvm === null ? null : deviation(floats(jvm), got);
      rows.push({ size: `${c.height}x${c.width}`, webVsPyTorch: vsPyTorch, webVsJvm: vsJvm });
      if (!within(vsPyTorch, limits.reference[role])) problems.push(`${role} ${c.height}x${c.width} web vs PyTorch ${JSON.stringify(vsPyTorch)}`);
      if (vsJvm !== null && !within(vsJvm, limits.crossRuntime[role])) problems.push(`${role} ${c.height}x${c.width} web vs JVM ${JSON.stringify(vsJvm)}`);
    }
    console.log(`${role}: ${JSON.stringify(rows)}`);
    report(`web-${role}-conformance.json`, { role, tolerance: limits.reference[role], crossRuntime: limits.crossRuntime[role], rows });
    expect(problems, problems.join("\n")).toEqual([]);
  });
}

test("a tiled run agrees with one tile, and with the JVM's tiled run", async () => {
  test.setTimeout(300_000);
  const teed = modelBytes("edge");
  const nafnet = modelBytes("denoise");
  test.skip(teed === null || nafnet === null, "TRACE_MODELS_DIR does not hold both models");
  const t = limits.tiling;
  expect(planTiles(t.width, t.height, t.tile, t.overlap, LEARNED.edge.multiple).count).toBeGreaterThan(1);
  const edgeRunner = await runnerFor("edge", teed!);
  const grey = patternGrey(t.height, t.width);
  const edgeWhole = await teedEdges(grey, edgeRunner, () => {}, t.single, t.overlap);
  const edgeTiled = await teedEdges(grey, edgeRunner, () => {}, t.tile, t.overlap);
  const edge = deviation(edgeWhole.data, edgeTiled.data);
  const jvmEdge = jvmOutput(`jvm-edge-tiled-${t.height}x${t.width}.f32`);
  const edgeVsJvm = jvmEdge === null ? null : deviation(floats(jvmEdge), edgeTiled.data);
  const denoiseRunner = await runnerFor("denoise", nafnet!);
  const image = patternImage(t.height, t.width);
  const denoiseWhole = (await nafnetDenoise(image, denoiseRunner, { tile: t.single, overlap: t.overlap })).image;
  const denoiseTiled = (await nafnetDenoise(image, denoiseRunner, { tile: t.tile, overlap: t.overlap })).image;
  const denoise = levels(denoiseWhole.pixels, denoiseTiled.pixels);
  const denoiseVsBlend = levels(await blendedTiles(image, denoiseRunner, t.tile, t.overlap), denoiseTiled.pixels);
  const jvmDenoise = jvmOutput(`jvm-denoise-tiled-${t.height}x${t.width}.rgba`);
  const denoiseVsJvm = jvmDenoise === null ? null : levels(uint32s(jvmDenoise), denoiseTiled.pixels);
  const body = { tiling: t, edgeTiledVsWhole: edge, edgeTiledWebVsJvm: edgeVsJvm, denoiseTiledVsWholeLevels: denoise, denoiseTiledVsDoubleBlendLevels: denoiseVsBlend, denoiseTiledWebVsJvmLevels: denoiseVsJvm };
  console.log(`tiling: ${JSON.stringify(body)}`);
  report("web-tiling.json", body);
  expect(within(edge, t.edge), `TEED tiled vs whole ${JSON.stringify(edge)}`).toBe(true);
  expect(within(denoise, t.denoiseLevels), `NAFNet tiled vs whole ${JSON.stringify(denoise)}`).toBe(true);
  expect(within(denoiseVsBlend, t.denoiseBlendLevels), `NAFNet tiled vs a double-precision blend ${JSON.stringify(denoiseVsBlend)}`).toBe(true);
  if (edgeVsJvm !== null) expect(within(edgeVsJvm, limits.crossRuntime.edge), `TEED tiled web vs JVM ${JSON.stringify(edgeVsJvm)}`).toBe(true);
  if (denoiseVsJvm !== null) {
    expect(within(denoiseVsJvm, limits.crossRuntime.denoiseTiledLevels), `NAFNet tiled web vs JVM ${JSON.stringify(denoiseVsJvm)}`).toBe(true);
  }
});

test("given the JVM's learned edge map, every stage after EDGE matches the Kotlin trace", async () => {
  test.setTimeout(600_000);
  const raw = jvmOutput("post-edge.json");
  test.skip(raw === null, "TRACE_MODELS_OUT holds no post-edge.json from the Kotlin runner");
  const recorded = JSON.parse(raw!.toString("utf8")) as { images: PostEdgeImage[] };
  expect(recorded.images.map((i) => i.id)).toEqual(limits.postEdge.images);
  const teed = modelBytes("edge");
  const webTeed = teed === null ? null : await runnerFor("edge", teed);
  const params = withOverrides(Styles.defaultPreset().params, {
    edge: { engine: EdgeEngine.MODEL, modelId: LEARNED.edge.modelId },
  } as TraceParamsInput);
  const problems: string[] = [];
  const rows: Summary[] = [];
  try {
    for (const image of recorded.images) {
      const map = new GrayF(image.width, image.height, floats(Buffer.from(image.edgeMap, "base64")));
      expect(sha256(bytesOf(map.data))).toBe(image.edgeMapSha256);
      let edgeInput: GrayF | null = null;
      edgeModelRegistry.clear();
      edgeModelRegistry.register({
        id: LEARNED.edge.modelId,
        displayName: LEARNED.edge.label,
        isAvailable: true,
        infer: (src: GrayF) => {
          edgeInput = src;
          return Promise.resolve(new GrayF(map.width, map.height, Float32Array.from(map.data)));
        },
      });
      const stages: Summary[] = [];
      const result = await run(readImage(path.join(ENGINE_ROOT, "bench", image.input)), params, undefined, undefined, true, (id, output) => {
        stages.push({ id, ...summarise(output) });
      });
      expect(stages.map((s) => s.id)).toEqual(image.stages.map((s) => s.id));
      const edgeAt = stages.findIndex((s) => s.id === "edge");
      const before: Record<string, number> = {};
      const after: Record<string, number> = {};
      const mismatchesAfter: string[] = [];
      image.stages.forEach((stage, i) => {
        const into = i < edgeAt ? problems : mismatchesAfter;
        compareSummary(`${image.id}.${String(stage.id)}`, stage, stages[i], into, i < edgeAt ? before : after);
      });
      problems.push(...mismatchesAfter);
      const exactAfter = image.stages.slice(edgeAt).every((stage, i) => JSON.stringify(stage) === JSON.stringify(stages[edgeAt + i]));
      if (JSON.stringify(result.notes) !== JSON.stringify(image.notes)) problems.push(`${image.id}.notes: ${JSON.stringify(result.notes)} differ from ${JSON.stringify(image.notes)}`);
      const grey = edgeInput as GrayF | null;
      expect(grey, `${image.id}: the pipeline never asked the edge model`).not.toBeNull();
      const greyIdentical = sha256(bytesOf(grey!.data)) === image.edgeInputSha256;
      let webTeedVsJvm: Deviation | null = null;
      if (webTeed !== null) {
        webTeedVsJvm = deviation(map.data, (await teedEdges(grey!, webTeed)).data);
        if (!within(webTeedVsJvm, limits.crossRuntime.edge)) problems.push(`${image.id}: web TEED vs JVM TEED ${JSON.stringify(webTeedVsJvm)}`);
      }
      rows.push({
        id: image.id,
        stagesAfterEdge: image.stages.length - edgeAt,
        identicalAfterEdge: exactAfter,
        mismatchesAfterEdge: mismatchesAfter.length,
        largestDriftAfterEdge: after,
        largestDriftBeforeEdge: before,
        edgeInputIdentical: greyIdentical,
        webTeedVsJvmOnTheEdgeInput: webTeedVsJvm,
      });
    }
  } finally {
    edgeModelRegistry.clear();
  }
  console.log(`post-EDGE: ${JSON.stringify(rows)}`);
  report("web-post-edge.json", { rows });
  expect(problems, problems.join("\n")).toEqual([]);
});
