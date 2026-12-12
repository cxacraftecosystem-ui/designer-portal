import { expect, test } from "@playwright/test";
import { readFileSync } from "node:fs";
import path from "node:path";
import { inflateSync } from "node:zlib";

import { GrayF, RgbaImage } from "@/lib/trace/engine/buffers";
import * as Chroma from "@/lib/trace/engine/chroma";
import { CLEAN_PHOTO_CAPABILITIES, cleanPhoto } from "@/lib/trace/engine/cleanPhoto";
import * as Flatten from "@/lib/trace/engine/flatten";
import { CLEAN_PHOTO_CAPABILITIES as CLIENT_CAPABILITIES } from "@/lib/trace/cleanPhotoClient";
import * as Color from "@/lib/trace/engine/color";
import * as Denoise from "@/lib/trace/engine/denoise";
import * as Noise from "@/lib/trace/engine/noise";
import { Xorshift32 } from "@/lib/trace/engine/random";
import { DenoiseMode, ENGINE_VERSION, NOISE } from "@/lib/trace/engine/spec.generated";

function xorshift(seed: number): () => number {
  const rng = new Xorshift32(seed);
  return () => rng.next();
}

function gaussian(next: () => number): number {
  const u = Math.max(next(), 1e-12);
  const v = next();
  return Math.sqrt(-2 * Math.log(u)) * Math.cos(2 * Math.PI * v);
}

function grey(w: number, h: number, sigma: number, seed = 0x9e3779b9): RgbaImage {
  const next = xorshift(seed);
  const img = new RgbaImage(w, h);
  for (let y = 0; y < h; y++) {
    for (let x = 0; x < w; x++) {
      const base = 96 + ((x * 64) / w) + (y % 40 < 20 ? 0 : 40);
      const v = Math.max(0, Math.min(255, Math.round(base + sigma * gaussian(next))));
      img.pixels[y * w + x] = ((0xff << 24) | (v << 16) | (v << 8) | v) >>> 0;
    }
  }
  return img;
}

function blocky(w: number, h: number): RgbaImage {
  const img = new RgbaImage(w, h);
  for (let y = 0; y < h; y++) {
    for (let x = 0; x < w; x++) {
      const v = 100 + (((x >> 3) * 7 + (y >> 3) * 13) % 9) * 3;
      img.pixels[y * w + x] = ((0xff << 24) | (v << 16) | (v << 8) | v) >>> 0;
    }
  }
  return img;
}

test("the estimate reads zero on a flat image and close to the added sigma on a noisy one", () => {
  expect(Noise.estimate(grey(96, 64, 0)).sigmaY).toBeLessThan(0.5);
  for (const sigma of [5, 10, 20]) {
    const e = Noise.estimate(grey(160, 120, sigma));
    expect(Math.abs(e.sigmaY - sigma) / sigma).toBeLessThan(0.15);
    expect(e.sigmaCb).toBeLessThan(1);
    expect(e.sigmaCr).toBeLessThan(1);
  }
});

test("the mode table follows the spec rows, a pinned mode takes its strength from sigma and never a heavier rung", () => {
  expect(Noise.plan(DenoiseMode.AUTO, 1, 1.4, 1).mode).toBe(Noise.PLAN_NONE);
  const bilateral = Noise.plan(DenoiseMode.AUTO, 1, 3, 1);
  expect(bilateral.mode).toBe(Noise.PLAN_BILATERAL);
  expect(bilateral.sigmaSpace).toBe(1.75);
  expect(bilateral.sigmaRange).toBe(7.5 / 255);
  const aniso = Noise.plan(DenoiseMode.AUTO, 1, 10, 1);
  expect(aniso.mode).toBe(Noise.PLAN_ANISOTROPIC);
  expect(aniso.iterations).toBe(9);
  expect(aniso.kappa).toBe(Math.fround(20 / 255));
  const strong = Noise.plan(DenoiseMode.AUTO, 1, 20, 3);
  expect(strong.mode).toBe(Noise.PLAN_MEDIAN_BILATERAL);
  expect(strong.medianRadius).toBe(NOISE.strongMedianRadius);
  expect(strong.sigmaSpace).toBe(1 + 6 / 4);
  expect(strong.sigmaRange).toBe((2.5 * 14) / 255);
  expect(Noise.plan(DenoiseMode.AUTO, 2, 3, 1).mode).toBe(Noise.PLAN_ANISOTROPIC);
  expect(Noise.plan(DenoiseMode.AUTO, 0, 30, 1).mode).toBe(Noise.PLAN_NONE);
  expect(Noise.plan(DenoiseMode.NONE, 1, 30, 1).mode).toBe(Noise.PLAN_NONE);
  expect(Noise.plan(DenoiseMode.BILATERAL, 1, 20, 1).sigma).toBe(20);
  expect(Noise.plan(DenoiseMode.BILATERAL, 1, 20, 1).sigmaSpace).toBe(1 + 6 / 4);
  expect(Noise.plan(DenoiseMode.BILATERAL, 1, 5, 1).sigmaSpace).toBe(1 + 5 / 4);
  expect(Noise.plan(DenoiseMode.MEDIAN, 1, 20, 2).mode).toBe(Noise.PLAN_MEDIAN_BILATERAL);
  expect(Noise.plan(DenoiseMode.MEDIAN, 1, 3, 2).mode).toBe(Noise.PLAN_BILATERAL);
  expect(Noise.plan(DenoiseMode.MEDIAN, 1, 10, 2).mode).toBe(Noise.PLAN_ANISOTROPIC);
  expect(Noise.plan(DenoiseMode.ANISOTROPIC, 1, 3, 2).mode).toBe(Noise.PLAN_BILATERAL);
  expect(Noise.plan(DenoiseMode.MEDIAN, 1, 1, 2).mode).toBe(Noise.PLAN_NONE);
});

test("trace smoothing runs the spec's bilateral at the preset multiplier and skips a pinned none or a zero multiplier", () => {
  const src = new GrayF(24, 24);
  for (let y = 0; y < 24; y++) for (let x = 0; x < 24; x++) src.data[y * 24 + x] = 0.4 + (0.2 * ((x * 7 + y * 13) % 17)) / 16;
  expect(Noise.traceSmoothing(src, DenoiseMode.NONE, 1)).toBe(src);
  expect(Noise.traceSmoothing(src, DenoiseMode.AUTO, 0)).toBe(src);
  const m = Math.fround(1.4);
  const expected = Denoise.bilateral(
    src,
    NOISE.traceSmoothSpaceBase + NOISE.traceSmoothSpacePerStrength * m,
    NOISE.traceSmoothRangeBase + NOISE.traceSmoothRangePerStrength * m,
  );
  const out = Noise.traceSmoothing(src, DenoiseMode.AUTO, 1.4);
  expect(Array.from(out.data)).toEqual(Array.from(expected.data));
  let before = 0;
  let after = 0;
  for (let y = 0; y < 24; y++)
    for (let x = 1; x < 24; x++) {
      before += Math.abs(src.data[y * 24 + x] - src.data[y * 24 + x - 1]);
      after += Math.abs(out.data[y * 24 + x] - out.data[y * 24 + x - 1]);
    }
  expect(after).toBeLessThan(before);
});

test("trace smoothing keeps a narrow range on a flat graphic and the full filter on every other class", () => {
  const src = new GrayF(24, 24);
  for (let y = 0; y < 24; y++) for (let x = 0; x < 24; x++) src.data[y * 24 + x] = 0.4 + (0.2 * ((x * 7 + y * 13) % 17)) / 16;
  const m = Math.fround(1.4);
  const flat = Denoise.bilateral(
    src,
    NOISE.traceSmoothSpaceBase + NOISE.traceSmoothFlatSpacePerStrength * m,
    NOISE.traceSmoothRangeBase + NOISE.traceSmoothFlatRangePerStrength * m,
  );
  expect(Array.from(Noise.traceSmoothing(src, DenoiseMode.AUTO, 1.4, "FLAT_GRAPHIC").data)).toEqual(Array.from(flat.data));
  const full = Array.from(Noise.traceSmoothing(src, DenoiseMode.AUTO, 1.4).data);
  for (const kind of ["LINE_ART", "TEXTURED", "SMOOTH_OBJECT", "PHOTOGRAPH", "UNKNOWN"]) {
    expect(Array.from(Noise.traceSmoothing(src, DenoiseMode.AUTO, 1.4, kind).data)).toEqual(full);
  }
  expect(Noise.traceSmoothing(src, DenoiseMode.NONE, 1.4, "FLAT_GRAPHIC")).toBe(src);
  expect(NOISE.traceSmoothFlatRangePerStrength).toBeLessThan(NOISE.traceSmoothRangePerStrength);
  expect(Noise.traceSmoothingRuns(DenoiseMode.NONE, 1)).toBe(false);
  expect(Noise.traceSmoothingRuns(DenoiseMode.AUTO, 0)).toBe(false);
  expect(Noise.traceSmoothingRuns(DenoiseMode.BILATERAL, 0.7)).toBe(true);
});

test("blockiness finds an 8-pixel grid and deblocking softens only small steps on it", () => {
  expect(Noise.blockiness(blocky(64, 48))).toBeGreaterThan(NOISE.deblockAbove);
  expect(Noise.blockiness(grey(64, 36, 6))).toBeLessThan(NOISE.deblockAbove);
  const g = Color.toGray(blocky(32, 16));
  const out = Noise.deblock(g, 20, 0, 0);
  expect(Noise.deblock(g, 0, 0, 0).data[7]).toBe(g.data[7]);
  const p = g.data[7];
  const q = g.data[8];
  expect(out.data[7]).toBeCloseTo((3 * p + q) / 4, 6);
  expect(out.data[8]).toBeCloseTo((p + 3 * q) / 4, 6);
  expect(out.data[3]).toBe(g.data[3]);
});

test("despeckle sizes scale up with the working size, never below the preset, and with noise above the knee", () => {
  expect(Noise.effectiveMinBlobArea(24, 2048, 0)).toBe(96);
  expect(Noise.effectiveMinBlobArea(24, 1024, 12)).toBe(48);
  expect(Noise.effectiveMinBlobArea(24, 1024, 4)).toBe(24);
  expect(Noise.effectiveLength(12, 512)).toBe(12);
  expect(Noise.effectiveLength(1, 300)).toBe(1);
  expect(Noise.effectiveMinBlobArea(16, 256, 0)).toBe(16);
});

test("a blob above the noise-free dust size and four noise-scaled dust sides long is a stroke, not dust", () => {
  expect(Noise.keepsStroke(194, 106, 160, 440)).toBe(true);
  expect(Noise.keepsStroke(194, 83, 160, 440)).toBe(false);
  expect(Noise.keepsStroke(160, 84, 160, 440)).toBe(true);
  expect(Noise.keepsStroke(159, 300, 160, 440)).toBe(false);
});

test("cleanPhoto lowers the noise, leaves a clean photo alone and reports provenance", () => {
  const noisy = grey(80, 600, 10);
  const { image, report } = cleanPhoto(noisy);
  expect(report.method).toBe("CLEAN_PHOTO");
  expect(report.engineVersion).toBe(ENGINE_VERSION);
  expect(report.params.mode).toBe("AUTO");
  expect(report.params.appliedMode).toBe(Noise.PLAN_ANISOTROPIC);
  expect(report.sigmaY_after).toBeLessThan(report.sigmaY_before / 2);
  expect(report.flattened).toBe(false);
  expect([report.width, report.height]).toEqual([80, 600]);
  const plan = Noise.plan(DenoiseMode.AUTO, 1, report.sigmaY_before, 1);
  const whole = Noise.apply(Color.toGray(noisy), plan);
  const original = Color.toGray(noisy);
  for (const i of [0, 80 * 255 + 7, 80 * 256 + 40, 80 * 599 + 79]) {
    const expected = Math.max(0, Math.min(255, Math.round((noisy.pixels[i] & 0xff) + (whole.data[i] - original.data[i]) * 255)));
    expect(image.pixels[i] & 0xff).toBe(expected);
  }
  const clean = grey(64, 48, 0);
  const untouched = cleanPhoto(clean, { deblock: false });
  expect(untouched.report.params.appliedMode).toBe(Noise.PLAN_NONE);
  expect(untouched.image).toBe(clean);
  expect(Object.keys(report)).toEqual([
    "method",
    "engineVersion",
    "params",
    "sigmaY_before",
    "sigmaY_after",
    "sigmaCb",
    "sigmaCr",
    "blockiness",
    "deblocked",
    "flattened",
    "width",
    "height",
  ]);
});

function colourNoise(w: number, h: number, sigma: number): RgbaImage {
  const next = xorshift(0x9e3779b9);
  const img = new RgbaImage(w, h);
  const base = [176, 120, 72];
  for (let i = 0; i < w * h; i++) {
    const c = base.map((b) => Math.max(0, Math.min(255, Math.round(b + sigma * gaussian(next)))));
    img.pixels[i] = ((0xff << 24) | (c[0] << 16) | (c[1] << 8) | c[2]) >>> 0;
  }
  return img;
}

function luma(v: number): number {
  return 0.299 * ((v >>> 16) & 0xff) + 0.587 * ((v >>> 8) & 0xff) + 0.114 * (v & 0xff);
}

function gradientPage(w: number, h: number, lightOnDark: boolean): GrayF {
  const g = new GrayF(w, h);
  for (let y = 0; y < h; y++) {
    for (let x = 0; x < w; x++) {
      const paper = 150 + (90 * x) / (w - 1);
      const ink = x % 37 === 5 || y % 41 === 9;
      const v = lightOnDark ? (ink ? 230 : 255 - paper) : ink ? 40 : paper;
      g.data[y * w + x] = v / 255;
    }
  }
  return g;
}

test("colour noise is smoothed out of Cb and Cr and brightness is kept", () => {
  const noisy = colourNoise(96, 80, 9);
  const before = Noise.estimate(noisy);
  expect(Chroma.applies(before.sigmaCb, before.sigmaCr)).toBe(true);
  const r = Chroma.radius(before.sigmaCb, before.sigmaCr);
  expect(Chroma.halo(r)).toBe(2 * (2 * r + 2));
  const out = Chroma.denoise(noisy, r);
  const after = Noise.estimate(out);
  expect(after.sigmaCb).toBeLessThan(before.sigmaCb / 2);
  expect(after.sigmaCr).toBeLessThan(before.sigmaCr / 2);
  let worst = 0;
  for (let i = 0; i < noisy.pixels.length; i++) worst = Math.max(worst, Math.abs(luma(out.pixels[i]) - luma(noisy.pixels[i])));
  expect(worst).toBeLessThan(3);
  expect(Chroma.denoiseBands(noisy, r, 32, () => undefined).width).toBe(96);
  expect(Chroma.applies(1.9, 1.9)).toBe(false);
});

test("an unevenly lit page is flattened and an even one is left alone", () => {
  const page = gradientPage(240, 160, false);
  const lighting = Flatten.measureGray(page);
  expect(lighting.lightOnDark).toBe(false);
  expect(Flatten.uneven(lighting)).toBe(true);
  const flat = Flatten.applyGray(page, lighting);
  expect(Math.abs(flat.data[80 * 240 + 20] * 255 - flat.data[80 * 240 + 230] * 255)).toBeLessThan(12);
  expect(Flatten.measureGray(gradientPage(240, 160, true)).lightOnDark).toBe(true);
  const even = new GrayF(120, 90);
  even.data.fill(0.9);
  expect(Flatten.uneven(Flatten.measureGray(even))).toBe(false);
});

test("cleanPhoto announces even lighting and reports when it ran", () => {
  expect(CLEAN_PHOTO_CAPABILITIES.evenLighting).toBe(true);
  expect(CLIENT_CAPABILITIES).toBe(CLEAN_PHOTO_CAPABILITIES);
  const noisy = colourNoise(64, 48, 9);
  expect(cleanPhoto(noisy, { deblock: false }).report.flattened).toBe(false);
  const even = cleanPhoto(noisy, { deblock: false, evenLighting: true });
  expect(even.report.flattened).toBe(true);
  expect(even.report.params.evenLighting).toBe(true);
});

function conformanceInput(id: string): RgbaImage {
  const raw = inflateSync(readFileSync(path.resolve(process.cwd(), "..", "trace-engine", "conformance", "inputs", `${id}.rgba.z`)));
  const width = raw.readUInt32LE(4);
  const height = raw.readUInt32LE(8);
  const pixels = new Uint32Array(width * height);
  for (let i = 0; i < pixels.length; i++) {
    const o = 12 + 4 * i;
    pixels[i] = ((raw[o + 3] << 24) | (raw[o] << 16) | (raw[o + 1] << 8) | raw[o + 2]) >>> 0;
  }
  return new RgbaImage(width, height, pixels);
}

test("the lighting fixtures sit where their descriptions say", () => {
  const below = Flatten.measureGray(Color.toGray(conformanceInput("uneven-just-below")));
  expect(below.lightOnDark).toBe(false);
  expect(below.unevenness).toBeGreaterThan(0.08);
  expect(below.unevenness).toBeLessThan(NOISE.flattenUnevenAbove);
  const gradient = Flatten.measureGray(Color.toGray(conformanceInput("uneven-gradient")));
  expect(gradient.lightOnDark).toBe(false);
  expect(Flatten.uneven(gradient)).toBe(true);
  const dark = Flatten.measureGray(Color.toGray(conformanceInput("light-on-dark")));
  expect(dark.lightOnDark).toBe(true);
  expect(Flatten.uneven(dark)).toBe(true);
});
