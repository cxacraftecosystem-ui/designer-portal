import { expect, test } from "@playwright/test";
import { createHash } from "node:crypto";
import { existsSync, mkdirSync, readFileSync, writeFileSync } from "node:fs";
import path from "node:path";
import { deflateSync, inflateSync } from "node:zlib";

import { GrayF, Mask, RgbaImage } from "@/lib/trace/engine/buffers";
import { withOverrides, type TraceParamsInput } from "@/lib/trace/engine/params";
import { SourceKind, confidenceOfProfile, type SourceProfile } from "@/lib/trace/engine/classify";
import { VecDocument, type VecPath, type VecShape } from "@/lib/trace/engine/path";
import { run, stageIds, type StageOutput } from "@/lib/trace/engine/pipeline";
import { outlineStroke } from "@/lib/trace/engine/strokeStyle";
import * as Styles from "@/lib/trace/engine/styles";
import * as Subjects from "@/lib/trace/engine/subjects";

const CONFORMANCE = path.resolve(process.cwd(), "..", "trace-engine", "conformance");
const FIXTURES_FILE = path.join(CONFORMANCE, "fixtures.json");
const TOLERANCES_FILE = path.join(CONFORMANCE, "TOLERANCES.json");
const WRITE_TO = process.env.TRACE_CONFORMANCE_WRITE ?? "";
const EXPECTED_DIR =
  WRITE_TO === "" || WRITE_TO === "1"
    ? path.join(CONFORMANCE, "expected")
    : path.resolve(process.cwd(), WRITE_TO);
const QUANTILES = [0.01, 0.05, 0.25, 0.5, 0.75, 0.95, 0.99];
const CURVE_STEPS = 16;
const RASTER_STEP = 0.25;

interface Fixture {
  readonly id: string;
  readonly width: number;
  readonly height: number;
  readonly input: string;
  readonly style: string;
  readonly subject: string | null;
  readonly overrides: TraceParamsInput;
}

interface Tolerance {
  readonly abs?: number;
  readonly rel?: number;
}

interface Tolerances {
  readonly exact: readonly string[];
  readonly numeric: Readonly<Record<string, Tolerance>>;
  readonly raster: { readonly minIoU: number };
}

type Summary = Record<string, unknown>;

interface Raster {
  readonly width: number;
  readonly height: number;
  readonly bits: string;
}

interface Expectation {
  readonly format: string;
  readonly id: string;
  readonly stageIds: readonly string[];
  readonly stages: readonly Summary[];
  readonly raster: Raster;
  readonly notes: readonly string[];
  readonly classifier: Summary | null;
  readonly outline: Summary;
}

const fixtures = (JSON.parse(readFileSync(FIXTURES_FILE, "utf8")) as { fixtures: Fixture[] }).fixtures;
const tolerances = JSON.parse(readFileSync(TOLERANCES_FILE, "utf8")) as Tolerances;

function decodeInput(fixture: Fixture): RgbaImage {
  const raw = inflateSync(readFileSync(path.join(CONFORMANCE, fixture.input)));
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
  return {
    mean,
    std: Math.sqrt(sq / n),
    q: QUANTILES.map((q) => sorted[Math.floor(q * (n - 1))]),
  };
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
          out.push(
            u * u * cx + 2 * u * t * s.c.x + t * t * s.to.x,
            u * u * cy + 2 * u * t * s.c.y + t * t * s.to.y,
          );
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

function outlineSummary(doc: VecDocument): Summary {
  const outlines: VecPath[] = [];
  for (const shape of documentShapes(doc)) {
    const style = shape.style;
    if (style.stroke === null || !(style.strokeWidth > 0)) continue;
    const outline = outlineStroke(shape.path, style.strokeWidth, style.cap, style.join, style.miterLimit);
    if (!outline.isEmpty()) outlines.push(outline);
  }
  return { kind: "outline", ...geometry(outlines) };
}

function classifierRecord(profile: SourceProfile | null): Summary | null {
  if (profile === null) return null;
  return {
    kind: profile.kind ?? SourceKind.UNKNOWN,
    confidence: Math.round(confidenceOfProfile(profile) * 1000) / 1000,
    subject: Subjects.suggestFor(profile).id,
  };
}

function documentShapes(doc: VecDocument): VecShape[] {
  return doc.layers.flatMap((layer) => [...layer.shapes]);
}

function rasterise(doc: VecDocument): { width: number; height: number; bits: Uint8Array } {
  const width = Math.ceil(doc.width);
  const height = Math.ceil(doc.height);
  const bits = new Uint8Array(width * height);
  const mark = (x: number, y: number): void => {
    const px = Math.floor(x);
    const py = Math.floor(y);
    if (px >= 0 && py >= 0 && px < width && py < height) bits[py * width + px] = 1;
  };
  for (const shape of documentShapes(doc)) {
    const pts = samples(shape.path);
    mark(pts[0], pts[1]);
    for (let i = 2; i < pts.length; i += 2) {
      const x0 = pts[i - 2];
      const y0 = pts[i - 1];
      const steps = Math.max(1, Math.ceil(Math.hypot(pts[i] - x0, pts[i + 1] - y0) / RASTER_STEP));
      for (let k = 1; k <= steps; k++) {
        mark(x0 + ((pts[i] - x0) * k) / steps, y0 + ((pts[i + 1] - y0) * k) / steps);
      }
    }
  }
  return { width, height, bits };
}

function packRaster(r: { width: number; height: number; bits: Uint8Array }): Raster {
  const packed = new Uint8Array(Math.ceil(r.bits.length / 8));
  for (let i = 0; i < r.bits.length; i++) if (r.bits[i] !== 0) packed[i >> 3] |= 0x80 >> (i & 7);
  return { width: r.width, height: r.height, bits: deflateSync(packed, { level: 9 }).toString("base64") };
}

function unpackRaster(r: Raster): Uint8Array {
  const packed = inflateSync(Buffer.from(r.bits, "base64"));
  const bits = new Uint8Array(r.width * r.height);
  for (let i = 0; i < bits.length; i++) bits[i] = (packed[i >> 3] >> (7 - (i & 7))) & 1;
  return bits;
}

function dilate(bits: Uint8Array, width: number, height: number): Uint8Array {
  const out = new Uint8Array(bits.length);
  for (let y = 0; y < height; y++) {
    for (let x = 0; x < width; x++) {
      if (bits[y * width + x] === 0) continue;
      for (let dy = -1; dy <= 1; dy++) {
        for (let dx = -1; dx <= 1; dx++) {
          const nx = x + dx;
          const ny = y + dy;
          if (nx >= 0 && ny >= 0 && nx < width && ny < height) out[ny * width + nx] = 1;
        }
      }
    }
  }
  return out;
}

function iou(expected: Raster, actual: Raster): number {
  if (expected.width !== actual.width || expected.height !== actual.height) return 0;
  const a = dilate(unpackRaster(expected), expected.width, expected.height);
  const b = dilate(unpackRaster(actual), actual.width, actual.height);
  let inter = 0;
  let union = 0;
  for (let i = 0; i < a.length; i++) {
    if (a[i] !== 0 && b[i] !== 0) inter++;
    if (a[i] !== 0 || b[i] !== 0) union++;
  }
  return union === 0 ? 1 : inter / union;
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
    return { kind: "document", width: output.width, height: output.height, ...geometry(documentShapes(output).map((s) => s.path)) };
  }
  return { kind: "shapes", ...geometry(output.map((s: VecShape) => s.path)) };
}

function withinTolerance(key: string, expected: number, actual: number): boolean {
  const t = tolerances.numeric[key] ?? {};
  return Math.abs(actual - expected) <= (t.abs ?? 0) + (t.rel ?? 0) * Math.abs(expected);
}

function compareSummary(where: string, expected: Summary, actual: Summary, problems: string[]): void {
  const keys = new Set([...Object.keys(expected), ...Object.keys(actual)]);
  for (const key of keys) {
    const e = expected[key];
    const a = actual[key];
    if (key in tolerances.numeric && !tolerances.exact.includes(key)) {
      const es = Array.isArray(e) ? (e as number[]) : [e as number];
      const as = Array.isArray(a) ? (a as number[]) : [a as number];
      const ok =
        es.length === as.length &&
        es.every((v, i) => typeof as[i] === "number" && withinTolerance(key, v, as[i]));
      if (!ok) problems.push(`${where}.${key}: expected ${JSON.stringify(e)}, got ${JSON.stringify(a)}`);
    } else if (JSON.stringify(e) !== JSON.stringify(a)) {
      problems.push(`${where}.${key}: expected ${JSON.stringify(e)}, got ${JSON.stringify(a)}`);
    }
  }
}

async function trace(fixture: Fixture): Promise<Expectation> {
  const style = Styles.byId(fixture.style);
  expect(style, `style ${fixture.style}`).not.toBeNull();
  const subject = fixture.subject === null ? null : Subjects.byId(fixture.subject);
  expect(fixture.subject === null || subject !== null, `subject ${fixture.subject}`).toBe(true);
  const params = withOverrides(subject === null ? style!.params : subject.adjust(style!.params), fixture.overrides);
  const stages: Summary[] = [];
  const result = await run(decodeInput(fixture), params, undefined, undefined, true, (id, output) => {
    stages.push({ id, ...summarise(output) });
  });
  result.stages.forEach((stage, i) => {
    stages[i] = { ...stages[i], peakBytes: stage.peakBytes };
  });
  return {
    format: "trace-conformance-expected@1",
    id: fixture.id,
    stageIds: stageIds(),
    stages,
    raster: packRaster(rasterise(result.document)),
    notes: result.notes,
    classifier: classifierRecord(result.profile),
    outline: outlineSummary(result.document),
  };
}

test.describe.configure({ mode: "parallel" });

test("the fixture list, the inputs and the expectations agree", () => {
  expect(fixtures.length).toBeGreaterThan(0);
  expect(new Set(fixtures.map((f) => f.id)).size).toBe(fixtures.length);
  for (const fixture of fixtures) {
    expect(existsSync(path.join(CONFORMANCE, fixture.input)), fixture.input).toBe(true);
    const image = decodeInput(fixture);
    expect([image.width, image.height]).toEqual([fixture.width, fixture.height]);
    if (WRITE_TO === "") {
      const file = path.join(EXPECTED_DIR, `${fixture.id}.json`);
      expect(existsSync(file), `${file} is missing`).toBe(true);
      const expected = JSON.parse(readFileSync(file, "utf8")) as Expectation;
      expect(expected.stageIds).toEqual(stageIds());
    }
  }
});

for (const fixture of fixtures) {
  test(`conformance: ${fixture.id}`, async () => {
    test.setTimeout(300_000);
    const actual = await trace(fixture);
    const file = path.join(EXPECTED_DIR, `${fixture.id}.json`);
    if (WRITE_TO !== "") {
      mkdirSync(EXPECTED_DIR, { recursive: true });
      writeFileSync(file, `${JSON.stringify(actual, null, 2)}\n`);
      return;
    }
    const expected = JSON.parse(readFileSync(file, "utf8")) as Expectation;
    const problems: string[] = [];
    expect(actual.stageIds).toEqual(expected.stageIds);
    expect(actual.stages.map((s) => s.id)).toEqual(expected.stages.map((s) => s.id));
    expected.stages.forEach((stage, i) => compareSummary(`${fixture.id}.${String(stage.id)}`, stage, actual.stages[i], problems));
    if (JSON.stringify(actual.notes) !== JSON.stringify(expected.notes)) {
      problems.push(`${fixture.id}.notes: ${JSON.stringify(actual.notes)} differ from ${JSON.stringify(expected.notes)}`);
    }
    if (JSON.stringify(actual.classifier) !== JSON.stringify(expected.classifier)) {
      problems.push(`${fixture.id}.classifier: ${JSON.stringify(actual.classifier)} differs from ${JSON.stringify(expected.classifier)}`);
    }
    compareSummary(`${fixture.id}.outline`, expected.outline, actual.outline, problems);
    const overlap = iou(expected.raster, actual.raster);
    if (overlap < tolerances.raster.minIoU) {
      problems.push(`${fixture.id}.raster: IoU ${overlap.toFixed(4)} is below ${tolerances.raster.minIoU}`);
    }
    expect(problems, problems.join("\n")).toEqual([]);
  });
}
