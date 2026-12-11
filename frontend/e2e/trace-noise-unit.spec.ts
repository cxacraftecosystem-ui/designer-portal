import { expect, test } from "@playwright/test";

import { RgbaImage } from "@/lib/trace/engine/buffers";
import { cleanPhoto } from "@/lib/trace/engine/cleanPhoto";
import * as Color from "@/lib/trace/engine/color";
import * as Noise from "@/lib/trace/engine/noise";
import { DenoiseMode, ENGINE_VERSION, NOISE } from "@/lib/trace/engine/spec.generated";

function xorshift(seed: number): () => number {
  let s = seed >>> 0;
  return () => {
    s ^= s << 13;
    s >>>= 0;
    s ^= s >>> 17;
    s ^= s << 5;
    s >>>= 0;
    return s / 4294967296;
  };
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

test("the mode table follows the spec rows and a pinned mode still takes its strength from sigma", () => {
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
  expect(strong.sigmaSpace).toBe(1 + 14 / 4);
  expect(Noise.plan(DenoiseMode.AUTO, 2, 3, 1).mode).toBe(Noise.PLAN_ANISOTROPIC);
  expect(Noise.plan(DenoiseMode.AUTO, 0, 30, 1).mode).toBe(Noise.PLAN_NONE);
  expect(Noise.plan(DenoiseMode.NONE, 1, 30, 1).mode).toBe(Noise.PLAN_NONE);
  expect(Noise.plan(DenoiseMode.BILATERAL, 1, 20, 1).sigma).toBe(20);
  expect(Noise.plan(DenoiseMode.BILATERAL, 1, 20, 1).sigmaSpace).toBe(1 + 14 / 4);
  expect(Noise.plan(DenoiseMode.MEDIAN, 1, 3, 2).mode).toBe(Noise.PLAN_MEDIAN_BILATERAL);
  expect(Noise.plan(DenoiseMode.MEDIAN, 1, 1, 2).mode).toBe(Noise.PLAN_NONE);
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

test("despeckle sizes scale with the working size and with noise above the knee", () => {
  expect(Noise.effectiveMinBlobArea(24, 2048, 0)).toBe(96);
  expect(Noise.effectiveMinBlobArea(24, 1024, 12)).toBe(48);
  expect(Noise.effectiveMinBlobArea(24, 1024, 4)).toBe(24);
  expect(Noise.effectiveLength(12, 512)).toBe(6);
  expect(Noise.effectiveLength(1, 300)).toBe(0);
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
