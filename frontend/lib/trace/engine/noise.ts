import { GrayF, RgbaImage } from './buffers';
import * as Denoise from './denoise';
import { DenoiseMode, NOISE } from './spec.generated';

export interface NoiseEstimate {
  readonly sigmaY: number;
  readonly sigmaCb: number;
  readonly sigmaCr: number;
}

export interface DenoisePlan {
  readonly mode: string;
  readonly sigma: number;
  readonly sigmaSpace: number;
  readonly sigmaRange: number;
  readonly iterations: number;
  readonly kappa: number;
  readonly medianRadius: number;
  readonly support: number;
}

export interface NoiseReport {
  readonly sigmaY: number;
  readonly sigmaCb: number;
  readonly sigmaCr: number;
  readonly blockiness: number;
  readonly deblocked: boolean;
  readonly mode: string;
  readonly effectiveSigma: number;
}

const SQRT_HALF_PI = Math.sqrt(Math.PI / 2);

const WITHIN_FLOOR = 1e-6;

export const PLAN_NONE = 'NONE';
export const PLAN_BILATERAL = 'BILATERAL';
export const PLAN_ANISOTROPIC = 'ANISOTROPIC';
export const PLAN_MEDIAN_BILATERAL = 'MEDIAN_BILATERAL';

function fillRows(
  px: Uint32Array,
  w: number,
  y: number,
  yRow: Float64Array,
  cbRow: Float64Array | null,
  crRow: Float64Array | null,
): void {
  const base = y * w;
  for (let x = 0; x < w; x++) {
    const v = px[base + x];
    const r = (v >>> 16) & 0xff;
    const g = (v >>> 8) & 0xff;
    const b = v & 0xff;
    yRow[x] = 0.299 * r + 0.587 * g + 0.114 * b;
    if (cbRow !== null && crRow !== null) {
      cbRow[x] = -0.168736 * r - 0.331264 * g + 0.5 * b;
      crRow[x] = 0.5 * r - 0.418688 * g - 0.081312 * b;
    }
  }
}

function sobelBin(a: Float64Array, b: Float64Array, c: Float64Array, x: number, bins: number): number {
  const gx = a[x + 1] + 2 * b[x + 1] + c[x + 1] - (a[x - 1] + 2 * b[x - 1] + c[x - 1]);
  const gy = c[x - 1] + 2 * c[x] + c[x + 1] - (a[x - 1] + 2 * a[x] + a[x + 1]);
  const bin = Math.floor(Math.sqrt(gx * gx + gy * gy));
  return bin < bins - 1 ? bin : bins - 1;
}

function laplace(a: Float64Array, b: Float64Array, c: Float64Array, x: number): number {
  const v = a[x - 1] + a[x + 1] + c[x - 1] + c[x + 1] - 2 * (a[x] + b[x - 1] + b[x + 1] + c[x]) + 4 * b[x];
  return v < 0 ? -v : v;
}

export function estimate(src: RgbaImage): NoiseEstimate {
  const w = src.width;
  const h = src.height;
  if (w < 3 || h < 3) return { sigmaY: 0, sigmaCb: 0, sigmaCr: 0 };
  const px = src.pixels;
  const bins = NOISE.gradientBins;
  const hist = new Float64Array(bins);
  let ya = new Float64Array(w);
  let yb = new Float64Array(w);
  let yc = new Float64Array(w);
  fillRows(px, w, 0, ya, null, null);
  fillRows(px, w, 1, yb, null, null);
  for (let y = 1; y < h - 1; y++) {
    fillRows(px, w, y + 1, yc, null, null);
    for (let x = 1; x < w - 1; x++) hist[sobelBin(ya, yb, yc, x, bins)] += 1;
    const t = ya;
    ya = yb;
    yb = yc;
    yc = t;
  }
  const total = (w - 2) * (h - 2);
  const target = NOISE.edgePercentile * total;
  let cut = bins - 1;
  let cum = 0;
  for (let i = 0; i < bins; i++) {
    cum += hist[i];
    if (cum >= target) {
      cut = i;
      break;
    }
  }
  const rows: Float64Array[] = [];
  for (let i = 0; i < 9; i++) rows.push(new Float64Array(w));
  let [aY, aB, aR, bY, bB, bR, cY, cB, cR] = rows;
  fillRows(px, w, 0, aY, aB, aR);
  fillRows(px, w, 1, bY, bB, bR);
  let sumY = 0;
  let sumB = 0;
  let sumR = 0;
  let n = 0;
  for (let y = 1; y < h - 1; y++) {
    fillRows(px, w, y + 1, cY, cB, cR);
    for (let x = 1; x < w - 1; x++) {
      if (sobelBin(aY, bY, cY, x, bins) > cut) continue;
      sumY += laplace(aY, bY, cY, x);
      sumB += laplace(aB, bB, cB, x);
      sumR += laplace(aR, bR, cR, x);
      n++;
    }
    [aY, aB, aR, bY, bB, bR, cY, cB, cR] = [bY, bB, bR, cY, cB, cR, aY, aB, aR];
  }
  if (n === 0) return { sigmaY: 0, sigmaCb: 0, sigmaCr: 0 };
  const scale = 6 * n;
  return {
    sigmaY: (SQRT_HALF_PI * sumY) / scale,
    sigmaCb: (SQRT_HALF_PI * sumB) / scale,
    sigmaCr: (SQRT_HALF_PI * sumR) / scale,
  };
}

export function blockiness(src: RgbaImage): number {
  const w = src.width;
  const h = src.height;
  const grid = NOISE.deblockGrid;
  const px = src.pixels;
  let prev = new Float64Array(w);
  let cur = new Float64Array(w);
  let sb = 0;
  let nb = 0;
  let sw = 0;
  let nw = 0;
  for (let y = 0; y < h; y++) {
    fillRows(px, w, y, cur, null, null);
    for (let x = 1; x < w; x++) {
      const d = Math.abs(cur[x] - cur[x - 1]);
      if (x % grid === 0) {
        sb += d;
        nb++;
      } else {
        sw += d;
        nw++;
      }
    }
    if (y > 0) {
      const boundary = y % grid === 0;
      for (let x = 0; x < w; x++) {
        const d = Math.abs(cur[x] - prev[x]);
        if (boundary) {
          sb += d;
          nb++;
        } else {
          sw += d;
          nw++;
        }
      }
    }
    const t = prev;
    prev = cur;
    cur = t;
  }
  if (nb === 0 || nw === 0 || sb === 0) return 0;
  const within = sw / nw;
  return sb / nb / (within > WITHIN_FLOOR ? within : WITHIN_FLOOR);
}

export function shouldDeblock(blockinessValue: number): boolean {
  return blockinessValue > NOISE.deblockAbove;
}

export function deblock(src: GrayF, sigmaY: number, offsetX: number, offsetY: number): GrayF {
  const w = src.width;
  const h = src.height;
  const grid = NOISE.deblockGrid;
  const limit = NOISE.deblockStepPerSigma * sigmaY + NOISE.deblockStepBase;
  const out = src.data.slice();
  for (let x = 1; x < w; x++) {
    if ((x + offsetX) % grid !== 0) continue;
    for (let y = 0; y < h; y++) {
      const i = y * w + x;
      const p = out[i - 1];
      const q = out[i];
      if (Math.abs(p - q) * 255 < limit) {
        out[i - 1] = (3 * p + q) / 4;
        out[i] = (p + 3 * q) / 4;
      }
    }
  }
  for (let y = 1; y < h; y++) {
    if ((y + offsetY) % grid !== 0) continue;
    const row = y * w;
    for (let x = 0; x < w; x++) {
      const p = out[row - w + x];
      const q = out[row + x];
      if (Math.abs(p - q) * 255 < limit) {
        out[row - w + x] = (3 * p + q) / 4;
        out[row + x] = (p + 3 * q) / 4;
      }
    }
  }
  return new GrayF(w, h, out);
}

function bilateralSupport(sigmaSpace: number): number {
  return Math.max(1, Math.ceil(2 * sigmaSpace));
}

function withBilateral(mode: string, s: number, f: number, medianRadius: number): DenoisePlan {
  const spaceSigma = f < NOISE.bilateralBelow ? f : NOISE.bilateralBelow;
  const sigmaSpace = NOISE.bilateralSpaceBase + NOISE.bilateralSpacePerSigma * spaceSigma;
  const sigmaRange = (NOISE.bilateralRangePerSigma * f) / 255;
  return {
    mode,
    sigma: s,
    sigmaSpace,
    sigmaRange,
    iterations: 0,
    kappa: 0,
    medianRadius,
    support: medianRadius + bilateralSupport(sigmaSpace),
  };
}

function withAnisotropic(s: number, f: number): DenoisePlan {
  const iterations = Math.round(NOISE.anisotropicIterationsBase + NOISE.anisotropicIterationsPerSigma * f);
  return {
    mode: PLAN_ANISOTROPIC,
    sigma: s,
    sigmaSpace: 0,
    sigmaRange: 0,
    iterations,
    kappa: Math.fround((NOISE.anisotropicKappaPerSigma * f) / 255),
    medianRadius: 0,
    support: iterations,
  };
}

function none(s: number): DenoisePlan {
  return {
    mode: PLAN_NONE,
    sigma: s,
    sigmaSpace: 0,
    sigmaRange: 0,
    iterations: 0,
    kappa: 0,
    medianRadius: 0,
    support: 0,
  };
}

export function effectiveSigma(multiplier: number, sigmaY: number): number {
  return Math.fround(multiplier) * sigmaY;
}

function autoRung(s: number): number {
  return s < NOISE.noneBelow ? 0 : s < NOISE.bilateralBelow ? 1 : s < NOISE.anisotropicBelow ? 2 : 3;
}

function pinnedRung(mode: DenoiseMode): number {
  switch (mode) {
    case DenoiseMode.NONE:
      return 0;
    case DenoiseMode.BILATERAL:
      return 1;
    case DenoiseMode.ANISOTROPIC:
      return 2;
    case DenoiseMode.MEDIAN:
      return 3;
    default:
      return -1;
  }
}

export function plan(pinned: DenoiseMode, multiplier: number, sigmaY: number, medianRadius: number): DenoisePlan {
  const s = effectiveSigma(multiplier, sigmaY);
  const mode = pinnedRung(pinned) > autoRung(s) ? DenoiseMode.AUTO : pinned;
  if (mode === DenoiseMode.NONE || s < NOISE.noneBelow) return none(s);
  const capped = s < NOISE.strongSigmaCap ? s : NOISE.strongSigmaCap;
  switch (mode) {
    case DenoiseMode.BILATERAL:
      return withBilateral(PLAN_BILATERAL, s, capped, 0);
    case DenoiseMode.ANISOTROPIC:
      return withAnisotropic(s, capped);
    case DenoiseMode.MEDIAN:
      return medianRadius > 0
        ? withBilateral(PLAN_MEDIAN_BILATERAL, s, capped, medianRadius)
        : withBilateral(PLAN_BILATERAL, s, capped, 0);
    default:
      break;
  }
  if (s < NOISE.bilateralBelow) return withBilateral(PLAN_BILATERAL, s, s, 0);
  if (s < NOISE.anisotropicBelow) return withAnisotropic(s, s);
  return withBilateral(PLAN_MEDIAN_BILATERAL, s, capped, NOISE.strongMedianRadius);
}

export function traceSmoothingRuns(pinned: DenoiseMode, multiplier: number): boolean {
  return pinned !== DenoiseMode.NONE && Math.fround(multiplier) > 0;
}

export function traceSmoothing(src: GrayF, pinned: DenoiseMode, multiplier: number, kind: string | null = null): GrayF {
  const m = Math.fround(multiplier);
  if (pinned === DenoiseMode.NONE || m <= 0) return src;
  const flat = kind === 'FLAT_GRAPHIC';
  const spacePerStrength = flat ? NOISE.traceSmoothFlatSpacePerStrength : NOISE.traceSmoothSpacePerStrength;
  const rangePerStrength = flat ? NOISE.traceSmoothFlatRangePerStrength : NOISE.traceSmoothRangePerStrength;
  const sigmaSpace = NOISE.traceSmoothSpaceBase + spacePerStrength * m;
  const sigmaRange = NOISE.traceSmoothRangeBase + rangePerStrength * m;
  return Denoise.bilateral(src, sigmaSpace, sigmaRange);
}

export function apply(src: GrayF, p: DenoisePlan): GrayF {
  switch (p.mode) {
    case PLAN_BILATERAL:
      return Denoise.bilateral(src, p.sigmaSpace, p.sigmaRange);
    case PLAN_ANISOTROPIC:
      return Denoise.anisotropicDiffusion(src, p.iterations, p.kappa);
    case PLAN_MEDIAN_BILATERAL:
      return Denoise.bilateral(Denoise.median(src, p.medianRadius), p.sigmaSpace, p.sigmaRange);
    default:
      return src;
  }
}

export function scratchVariant(p: DenoisePlan): string {
  return p.mode === PLAN_NONE ? 'off' : p.mode;
}

export function despeckleFactor(workingLongEdge: number): number {
  const k = workingLongEdge / NOISE.despeckleReferenceEdge;
  return k > 1 ? k : 1;
}

export function effectiveMinBlobArea(minBlobArea: number, workingLongEdge: number, s: number): number {
  const k = despeckleFactor(workingLongEdge);
  const excess = s > NOISE.despeckleNoiseKnee ? s - NOISE.despeckleNoiseKnee : 0;
  return Math.round(minBlobArea * (k * k) * (1 + excess / NOISE.despeckleNoiseSpan));
}

export function keepsStroke(area: number, longSide: number, floor: number, minBlobArea: number): boolean {
  const sides = NOISE.despeckleLineSides;
  return area >= floor && longSide * longSide >= sides * sides * minBlobArea;
}

export function effectiveLength(length: number, workingLongEdge: number): number {
  return Math.round(length * despeckleFactor(workingLongEdge));
}

function tenths(v: number): string {
  const t = Math.round(v * 10);
  return `${Math.floor(t / 10)}.${t % 10}`;
}

function filterPhrase(mode: string): string {
  return mode === PLAN_NONE
    ? 'so no smoothing was needed'
    : mode === PLAN_BILATERAL
      ? 'so it was smoothed with an edge-keeping bilateral filter'
      : mode === PLAN_ANISOTROPIC
        ? 'so it was smoothed with anisotropic diffusion'
        : 'so specks were taken out with a median filter and the rest smoothed with a bilateral filter';
}

export function describeMatted(sigmaY: number, p: DenoisePlan): string {
  return `The matte left noise ${tenths(sigmaY)} on what remains (effective ${tenths(p.sigma)}), ${filterPhrase(p.mode)}.`;
}

export function describe(report: NoiseReport): string {
  const sigma = tenths(report.sigmaY);
  const filter = filterPhrase(report.mode);
  const blocks = report.deblocked ? ' JPEG block edges were softened first.' : '';
  return `Measured noise ${sigma} on 0 to 255 (effective ${tenths(report.effectiveSigma)}), ${filter}.${blocks}`;
}
