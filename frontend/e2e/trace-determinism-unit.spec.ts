import { expect, test } from "@playwright/test";
import { createHash } from "node:crypto";
import { readFileSync, writeFileSync } from "node:fs";
import path from "node:path";

import { GrayF, RgbaImage } from "@/lib/trace/engine/buffers";
import * as DetMath from "@/lib/trace/engine/detMath";
import { Mat2D } from "@/lib/trace/engine/path";
import { resizeGray, resizeRgba } from "@/lib/trace/engine/resample";

const FIXTURE = path.resolve(process.cwd(), "..", "trace-engine", "conformance", "determinism.json");
const WRITE = process.env.TRACE_DETERMINISM_WRITE === "1";

interface FunctionCase {
  fn: string;
  lo: number;
  hi: number;
  ylo?: number;
  yhi?: number;
  n: number;
  sha256: string;
}

interface ResampleCase {
  kind: "rgba" | "gray";
  w: number;
  h: number;
  sha256: string;
}

interface TransformCase {
  id: string;
  sx: [number, number];
  sy: [number, number];
  tx: number;
  ty: number;
  lo: number;
  hi: number;
  n: number;
  sha256: string;
}

interface Fixture {
  format: string;
  functions: FunctionCase[];
  resample: { width: number; height: number; cases: ResampleCase[] };
  transform: TransformCase[];
}

const UNARY: Record<string, (x: number) => number> = {
  exp: Math.exp,
  log: Math.log,
  log10: Math.log10,
  sin: Math.sin,
  cos: Math.cos,
  tan: Math.tan,
  atan: Math.atan,
  asin: Math.asin,
  acos: Math.acos,
  tanh: Math.tanh,
  sinh: Math.sinh,
  cosh: Math.cosh,
  expm1: Math.expm1,
  log1p: Math.log1p,
  sqrt: Math.sqrt,
  cbrt: DetMath.cbrt,
};

const BINARY: Record<string, (x: number, y: number) => number> = {
  atan2: Math.atan2,
  pow: DetMath.pow,
  hypot: DetMath.hypot,
};

function unit(i: number, salt: number): number {
  return ((Math.imul(i + 1, 0x9e3779b1) ^ Math.imul(salt, 0x85ebca77)) >>> 0) / 4294967296;
}

function sha(buffer: Buffer): string {
  return createHash("sha256").update(buffer).digest("hex");
}

function functionHash(c: FunctionCase): string {
  const out = Buffer.alloc(c.n * 8);
  const unary = UNARY[c.fn];
  const binary = BINARY[c.fn];
  expect(unary !== undefined || binary !== undefined, `unknown function ${c.fn}`).toBe(true);
  for (let i = 0; i < c.n; i++) {
    const x = c.lo + (c.hi - c.lo) * unit(i, 1);
    const y = (c.ylo ?? c.lo) + ((c.yhi ?? c.hi) - (c.ylo ?? c.lo)) * unit(i, 2);
    out.writeDoubleLE(binary !== undefined ? binary(x, y) : unary(x), 8 * i);
  }
  return sha(out);
}

function sourceImage(width: number, height: number): RgbaImage {
  const pixels = new Uint32Array(width * height);
  for (let y = 0; y < height; y++) {
    for (let x = 0; x < width; x++) {
      const r = (x * 37 + y * 11 + ((x * y) % 23)) & 255;
      const g = (x * x + 3 * y * y) & 255;
      const b = ((x ^ y) * 7) & 255;
      const a = 255 - ((x + 2 * y) % 5) * 10;
      pixels[y * width + x] = ((a << 24) | (r << 16) | (g << 8) | b) >>> 0;
    }
  }
  return new RgbaImage(width, height, pixels);
}

function sourceGray(width: number, height: number): GrayF {
  const data = new Float32Array(width * height);
  for (let y = 0; y < height; y++) {
    for (let x = 0; x < width; x++) data[y * width + x] = ((x * 13 + y * 7) % 256) / 255;
  }
  return new GrayF(width, height, data);
}

function resampleHash(width: number, height: number, c: ResampleCase): string {
  if (c.kind === "rgba") {
    const out = resizeRgba(sourceImage(width, height), c.w, c.h);
    const buffer = Buffer.alloc(out.pixels.length * 4);
    for (let i = 0; i < out.pixels.length; i++) buffer.writeUInt32LE(out.pixels[i], 4 * i);
    return sha(buffer);
  }
  const out = resizeGray(sourceGray(width, height), c.w, c.h);
  return sha(Buffer.from(new Float32Array(out.data).buffer));
}

function transformHash(c: TransformCase): string {
  const m = Mat2D.scale(c.sx[0] / c.sx[1], c.sy[0] / c.sy[1]).times(Mat2D.translate(c.tx, c.ty));
  const out = Buffer.alloc(c.n * 8 + 4);
  for (let i = 0; i < c.n; i++) {
    const p = m.apply({
      x: Math.fround(c.lo + (c.hi - c.lo) * unit(i, 3)),
      y: Math.fround(c.lo + (c.hi - c.lo) * unit(i, 4)),
    });
    out.writeFloatLE(p.x, 8 * i);
    out.writeFloatLE(p.y, 8 * i + 4);
  }
  out.writeFloatLE(m.meanScale(), c.n * 8);
  return sha(out);
}

test("determinism: transcendental functions, resampling and transforms match the fixture to the bit", () => {
  const fixture = JSON.parse(readFileSync(FIXTURE, "utf8")) as Fixture;
  expect(fixture.format).toBe("trace-determinism@1");
  const { width, height } = fixture.resample;
  if (WRITE) {
    for (const c of fixture.functions) c.sha256 = functionHash(c);
    for (const c of fixture.resample.cases) c.sha256 = resampleHash(width, height, c);
    for (const c of fixture.transform) c.sha256 = transformHash(c);
    writeFileSync(FIXTURE, JSON.stringify(fixture, null, 1) + "\n");
    return;
  }
  for (const c of fixture.functions) expect(functionHash(c), c.fn).toBe(c.sha256);
  for (const c of fixture.resample.cases) expect(resampleHash(width, height, c), `${c.kind} ${c.w}x${c.h}`).toBe(c.sha256);
  for (const c of fixture.transform) expect(transformHash(c), c.id).toBe(c.sha256);
});
