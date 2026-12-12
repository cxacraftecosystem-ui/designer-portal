import { Mask, RgbaImage } from './buffers';
import { fitPath } from './bezierFit';
import { FillRule, VecPath, VecPoint, VecSeg, VecShape, vecStyle } from './path';
import { Xorshift32 } from './random';
import { douglasPeucker, removeCollinear } from './simplify';
import { chaikin } from './smooth';
import * as Flatten from './flatten';
import { COLOUR, ColourCount, NOISE } from './spec.generated';
import * as DetMath from './detMath';

export interface ColourFitParams {
  readonly colourCount: ColourCount;
  readonly simplify: number;
  readonly fitError: number;
  readonly corner: number;
  readonly smoothIterations: number;
}

export interface PlanarEdge {
  readonly start: number;
  readonly end: number;
  readonly left: number;
  readonly right: number;
  readonly closed: boolean;
  readonly firstDir: number;
  readonly lastDir: number;
  readonly corners: Int32Array;
  readonly area2: number;
  readonly path: VecPath;
}

export interface EdgeRef {
  readonly edge: number;
  readonly reversed: boolean;
}

export interface PlanarRegion {
  readonly id: number;
  readonly label: number;
  readonly area: number;
  readonly enclosed: number;
  readonly rings: readonly (readonly EdgeRef[])[];
}

export interface ColourRegionsResult {
  readonly width: number;
  readonly height: number;
  readonly paletteLab: Float64Array;
  readonly palette: readonly number[];
  readonly automatic: boolean;
  readonly labels: Uint8Array;
  readonly regionOf: Int32Array;
  readonly vertices: Int32Array;
  readonly edges: readonly PlanarEdge[];
  readonly regions: readonly PlanarRegion[];
  readonly order: Int32Array;
  readonly shapes: readonly VecShape[];
  readonly minRegionArea: number;
  readonly merged: number;
  readonly coloursUsed: number;
}

const COLLINEAR_TOLERANCE = 0.05;
const POW25_7 = 6103515625;
const DEG = 180 / Math.PI;
const RAD = Math.PI / 180;
const XN = 0.95047;
const YN = 1.0;
const ZN = 1.08883;
const LAB_DELTA = 6 / 29;
const LAB_T0 = LAB_DELTA * LAB_DELTA * LAB_DELTA;
const LAB_M = 1 / (3 * LAB_DELTA * LAB_DELTA);
const LAB_OFFSET = 4 / 29;
const DX = [1, 0, -1, 0];
const DY = [0, 1, 0, -1];

const LINEAR: Float64Array = (() => {
  const t = new Float64Array(256);
  for (let i = 0; i < 256; i++) {
    const c = i / 255;
    t[i] = snap(c <= 0.04045 ? c / 12.92 : DetMath.pow((c + 0.055) / 1.055, 2.4));
  }
  return t;
})();

export function snap(v: number): number {
  return Math.floor(v * COLOUR.snapScale + 0.5) / COLOUR.snapScale;
}

function labF(t: number): number {
  return t > LAB_T0 ? DetMath.cbrt(t) : LAB_M * t + LAB_OFFSET;
}

function labFInverse(f: number): number {
  return f > LAB_DELTA ? f * f * f : (f - LAB_OFFSET) / LAB_M;
}

export function labOf(argb: number, out: Float64Array, o: number): void {
  const rl = LINEAR[(argb >>> 16) & 0xff];
  const gl = LINEAR[(argb >>> 8) & 0xff];
  const bl = LINEAR[argb & 0xff];
  const x = 0.4124564 * rl + 0.3575761 * gl + 0.1804375 * bl;
  const y = 0.2126729 * rl + 0.7151522 * gl + 0.072175 * bl;
  const z = 0.0193339 * rl + 0.119192 * gl + 0.9503041 * bl;
  const fx = labF(x / XN);
  const fy = labF(y / YN);
  const fz = labF(z / ZN);
  out[o] = snap(116 * fy - 16);
  out[o + 1] = snap(500 * (fx - fy));
  out[o + 2] = snap(200 * (fy - fz));
}

function channelByte(l: number): number {
  const c = l <= 0 ? 0 : l >= 1 ? 1 : l <= 0.0031308 ? 12.92 * l : 1.055 * DetMath.pow(l, 1 / 2.4) - 0.055;
  const v = Math.floor(c * 255 + 0.5);
  return v < 0 ? 0 : v > 255 ? 255 : v;
}

export function argbOfLab(l: number, a: number, b: number): number {
  const fy = (l + 16) / 116;
  const fx = fy + a / 500;
  const fz = fy - b / 200;
  const x = XN * labFInverse(fx);
  const y = YN * labFInverse(fy);
  const z = ZN * labFInverse(fz);
  const rl = 3.2404542 * x - 1.5371385 * y - 0.4985314 * z;
  const gl = -0.969266 * x + 1.8760108 * y + 0.041556 * z;
  const bl = 0.0556434 * x - 0.2040259 * y + 1.0572252 * z;
  return (0xff000000 | (channelByte(rl) << 16) | (channelByte(gl) << 8) | channelByte(bl)) >>> 0;
}

function pow7(v: number): number {
  const v2 = v * v;
  const v3 = v2 * v;
  return v3 * v3 * v;
}

function hueDegrees(b: number, a: number): number {
  if (b === 0 && a === 0) return 0;
  const h = Math.atan2(b, a) * DEG;
  return h < 0 ? h + 360 : h;
}

export function deltaE00(l1: number, a1: number, b1: number, l2: number, a2: number, b2: number): number {
  const c1 = Math.sqrt(a1 * a1 + b1 * b1);
  const c2 = Math.sqrt(a2 * a2 + b2 * b2);
  const cBar7 = pow7((c1 + c2) / 2);
  const g = 0.5 * (1 - Math.sqrt(cBar7 / (cBar7 + POW25_7)));
  const a1p = (1 + g) * a1;
  const a2p = (1 + g) * a2;
  const c1p = Math.sqrt(a1p * a1p + b1 * b1);
  const c2p = Math.sqrt(a2p * a2p + b2 * b2);
  const h1p = hueDegrees(b1, a1p);
  const h2p = hueDegrees(b2, a2p);
  const dLp = l2 - l1;
  const dCp = c2p - c1p;
  const chroma = c1p * c2p;
  let dhp = 0;
  if (chroma !== 0) {
    dhp = h2p - h1p;
    if (dhp > 180) dhp -= 360;
    else if (dhp < -180) dhp += 360;
  }
  const dHp = 2 * Math.sqrt(chroma) * Math.sin((dhp / 2) * RAD);
  const lBar = (l1 + l2) / 2;
  const cBarP = (c1p + c2p) / 2;
  let hBar: number;
  if (chroma === 0) hBar = h1p + h2p;
  else if (Math.abs(h1p - h2p) <= 180) hBar = (h1p + h2p) / 2;
  else if (h1p + h2p < 360) hBar = (h1p + h2p + 360) / 2;
  else hBar = (h1p + h2p - 360) / 2;
  const t =
    1 -
    0.17 * Math.cos((hBar - 30) * RAD) +
    0.24 * Math.cos(2 * hBar * RAD) +
    0.32 * Math.cos((3 * hBar + 6) * RAD) -
    0.2 * Math.cos((4 * hBar - 63) * RAD);
  const q = (hBar - 275) / 25;
  const dTheta = 30 * Math.exp(-(q * q));
  const cBarP7 = pow7(cBarP);
  const rc = 2 * Math.sqrt(cBarP7 / (cBarP7 + POW25_7));
  const lm = (lBar - 50) * (lBar - 50);
  const sl = 1 + (0.015 * lm) / Math.sqrt(20 + lm);
  const sc = 1 + 0.045 * cBarP;
  const sh = 1 + 0.015 * cBarP * t;
  const rt = -Math.sin(2 * dTheta * RAD) * rc;
  const tl = dLp / sl;
  const tc = dCp / sc;
  const th = dHp / sh;
  const sum = tl * tl + tc * tc + th * th + rt * tc * th;
  return snap(Math.sqrt(sum > 0 ? sum : 0));
}

export function toLab(src: RgbaImage): Float64Array {
  const n = src.width * src.height;
  const out = new Float64Array(3 * n);
  for (let i = 0; i < n; i++) labOf(src.pixels[i], out, 3 * i);
  return out;
}

export function bilateral(lab: Float64Array, w: number, h: number): Float64Array {
  const r = COLOUR.bilateralRadius;
  const ss = COLOUR.bilateralSigmaSpace;
  const sr = COLOUR.bilateralSigmaRange;
  const side = 2 * r + 1;
  const spatial = new Float64Array(side * side);
  for (let dy = -r; dy <= r; dy++) {
    for (let dx = -r; dx <= r; dx++) {
      spatial[(dy + r) * side + dx + r] = snap(Math.exp(-(dx * dx + dy * dy) / (2 * ss * ss)));
    }
  }
  const scale = COLOUR.rangeTableScale;
  const cutoff = COLOUR.rangeCutoffSigmas * sr;
  const cutoff2 = cutoff * cutoff;
  const size = Math.ceil(cutoff2 * scale);
  const range = new Float64Array(size);
  for (let i = 0; i < size; i++) range[i] = snap(Math.exp(-((i + 0.5) / scale) / (2 * sr * sr)));
  const out = new Float64Array(lab.length);
  for (let y = 0; y < h; y++) {
    const y0 = y - r < 0 ? 0 : y - r;
    const y1 = y + r > h - 1 ? h - 1 : y + r;
    for (let x = 0; x < w; x++) {
      const x0 = x - r < 0 ? 0 : x - r;
      const x1 = x + r > w - 1 ? w - 1 : x + r;
      const p = 3 * (y * w + x);
      const lp = lab[p];
      const ap = lab[p + 1];
      const bp = lab[p + 2];
      let sw = 0;
      let sl = 0;
      let sa = 0;
      let sb = 0;
      for (let yy = y0; yy <= y1; yy++) {
        const krow = (yy - y + r) * side - x + r;
        for (let xx = x0; xx <= x1; xx++) {
          const q = 3 * (yy * w + xx);
          const dl = lab[q] - lp;
          const da = lab[q + 1] - ap;
          const db = lab[q + 2] - bp;
          const d2 = dl * dl + da * da + db * db;
          if (d2 >= cutoff2) continue;
          const wt = spatial[krow + xx] * range[Math.floor(d2 * scale)];
          sw += wt;
          sl += wt * lab[q];
          sa += wt * lab[q + 1];
          sb += wt * lab[q + 2];
        }
      }
      out[p] = sl / sw;
      out[p + 1] = sa / sw;
      out[p + 2] = sb / sw;
    }
  }
  return out;
}

function nearest(lab: Float64Array, p: number, cents: Float64Array, k: number): number {
  let best = 0;
  let bestD = Infinity;
  for (let c = 0; c < k; c++) {
    const dl = lab[p] - cents[3 * c];
    const da = lab[p + 1] - cents[3 * c + 1];
    const db = lab[p + 2] - cents[3 * c + 2];
    const d = dl * dl + da * da + db * db;
    if (d < bestD) {
      bestD = d;
      best = c;
    }
  }
  return best;
}

function seedCentroids(samples: Float64Array, count: number, k: number, cents: Float64Array): number {
  const rng = new Xorshift32(COLOUR.seed);
  const first = Math.floor(rng.next() * count);
  cents[0] = samples[3 * first];
  cents[1] = samples[3 * first + 1];
  cents[2] = samples[3 * first + 2];
  const d2 = new Float64Array(count);
  for (let s = 0; s < count; s++) {
    const dl = samples[3 * s] - cents[0];
    const da = samples[3 * s + 1] - cents[1];
    const db = samples[3 * s + 2] - cents[2];
    d2[s] = dl * dl + da * da + db * db;
  }
  let chosen = 1;
  while (chosen < k) {
    let total = 0;
    for (let s = 0; s < count; s++) total += d2[s];
    if (!(total > 0)) break;
    const target = rng.next() * total;
    let acc = 0;
    let pick = -1;
    for (let s = 0; s < count; s++) {
      acc += d2[s];
      if (acc > target && d2[s] > 0) {
        pick = s;
        break;
      }
    }
    if (pick < 0) {
      for (let s = count - 1; s >= 0; s--) {
        if (d2[s] > 0) {
          pick = s;
          break;
        }
      }
    }
    const c = chosen;
    cents[3 * c] = samples[3 * pick];
    cents[3 * c + 1] = samples[3 * pick + 1];
    cents[3 * c + 2] = samples[3 * pick + 2];
    chosen++;
    for (let s = 0; s < count; s++) {
      const dl = samples[3 * s] - cents[3 * c];
      const da = samples[3 * s + 1] - cents[3 * c + 1];
      const db = samples[3 * s + 2] - cents[3 * c + 2];
      const d = dl * dl + da * da + db * db;
      if (d < d2[s]) d2[s] = d;
    }
  }
  return chosen;
}

function lloyd(samples: Float64Array, count: number, cents: Float64Array, k: number): void {
  for (let iter = 0; iter < COLOUR.maxIterations; iter++) {
    const sums = new Float64Array(3 * k);
    const counts = new Int32Array(k);
    for (let s = 0; s < count; s++) {
      const c = nearest(samples, 3 * s, cents, k);
      sums[3 * c] += samples[3 * s];
      sums[3 * c + 1] += samples[3 * s + 1];
      sums[3 * c + 2] += samples[3 * s + 2];
      counts[c]++;
    }
    let maxMove = 0;
    for (let c = 0; c < k; c++) {
      if (counts[c] === 0) continue;
      const nl = sums[3 * c] / counts[c];
      const na = sums[3 * c + 1] / counts[c];
      const nb = sums[3 * c + 2] / counts[c];
      const dl = nl - cents[3 * c];
      const da = na - cents[3 * c + 1];
      const db = nb - cents[3 * c + 2];
      const move = Math.sqrt(dl * dl + da * da + db * db);
      if (move > maxMove) maxMove = move;
      cents[3 * c] = nl;
      cents[3 * c + 1] = na;
      cents[3 * c + 2] = nb;
    }
    if (maxMove <= COLOUR.moveBelow) break;
  }
}

function memberCounts(samples: Float64Array, count: number, cents: Float64Array, k: number): Float64Array {
  const counts = new Float64Array(k);
  for (let s = 0; s < count; s++) counts[nearest(samples, 3 * s, cents, k)] += 1;
  return counts;
}

function mergeAlike(cents: Float64Array, weights: Float64Array, k: number): number {
  let n = k;
  while (n > 1) {
    let bi = -1;
    let bj = -1;
    let bestD = Infinity;
    for (let i = 0; i < n; i++) {
      for (let j = i + 1; j < n; j++) {
        const d = deltaE00(cents[3 * i], cents[3 * i + 1], cents[3 * i + 2], cents[3 * j], cents[3 * j + 1], cents[3 * j + 2]);
        if (d < bestD) {
          bestD = d;
          bi = i;
          bj = j;
        }
      }
    }
    if (!(bestD < COLOUR.mergeBelow)) break;
    const wi = weights[bi];
    const wj = weights[bj];
    const total = wi + wj;
    for (let ch = 0; ch < 3; ch++) {
      cents[3 * bi + ch] =
        total > 0 ? (cents[3 * bi + ch] * wi + cents[3 * bj + ch] * wj) / total : (cents[3 * bi + ch] + cents[3 * bj + ch]) / 2;
    }
    weights[bi] = total;
    for (let j = bj; j < n - 1; j++) {
      cents[3 * j] = cents[3 * j + 3];
      cents[3 * j + 1] = cents[3 * j + 4];
      cents[3 * j + 2] = cents[3 * j + 5];
      weights[j] = weights[j + 1];
    }
    n--;
  }
  return n;
}

export function requestedColours(count: ColourCount): number {
  return count === ColourCount.AUTO ? 0 : Number(String(count).slice(1));
}

export function palette(lab: Float64Array, n: number, count: ColourCount): { cents: Float64Array; k: number } {
  const stride = COLOUR.sampleStride;
  const samplesCount = Math.floor((n + stride - 1) / stride);
  const samples = new Float64Array(3 * samplesCount);
  for (let s = 0; s < samplesCount; s++) {
    const p = 3 * s * stride;
    samples[3 * s] = lab[p];
    samples[3 * s + 1] = lab[p + 1];
    samples[3 * s + 2] = lab[p + 2];
  }
  const requested = requestedColours(count);
  const cents = new Float64Array(3 * 16);
  let k = seedCentroids(samples, samplesCount, requested > 0 ? requested : COLOUR.autoStartK, cents);
  lloyd(samples, samplesCount, cents, k);
  if (requested === 0) {
    const merged = mergeAlike(cents, memberCounts(samples, samplesCount, cents, k), k);
    if (merged !== k) {
      k = merged;
      lloyd(samples, samplesCount, cents, k);
    }
  }
  return { cents: cents.slice(0, 3 * k), k };
}

export function majority(labels: Uint8Array, w: number, h: number, k: number): Uint8Array {
  const out = new Uint8Array(labels.length);
  const counts = new Int32Array(k);
  for (let y = 0; y < h; y++) {
    const y0 = y > 0 ? y - 1 : 0;
    const y1 = y < h - 1 ? y + 1 : h - 1;
    for (let x = 0; x < w; x++) {
      const x0 = x > 0 ? x - 1 : 0;
      const x1 = x < w - 1 ? x + 1 : w - 1;
      counts.fill(0);
      for (let yy = y0; yy <= y1; yy++) {
        for (let xx = x0; xx <= x1; xx++) counts[labels[yy * w + xx]]++;
      }
      const p = y * w + x;
      let best = labels[p];
      let bestCount = counts[best];
      for (let c = 0; c < k; c++) {
        if (counts[c] > bestCount) {
          best = c;
          bestCount = counts[c];
        }
      }
      out[p] = best;
    }
  }
  return out;
}

interface Components {
  readonly id: Int32Array;
  readonly count: number;
  readonly area: Int32Array;
  readonly label: Uint8Array;
}

export function components(labels: Uint8Array, w: number, h: number): Components {
  const n = w * h;
  const id = new Int32Array(n).fill(-1);
  const areaAll = new Int32Array(n);
  const labelAll = new Uint8Array(n);
  const stack = new Int32Array(n);
  let count = 0;
  for (let p = 0; p < n; p++) {
    if (id[p] >= 0) continue;
    const r = count++;
    const lab = labels[p];
    labelAll[r] = lab;
    let sp = 0;
    stack[sp++] = p;
    id[p] = r;
    let area = 0;
    while (sp > 0) {
      const q = stack[--sp];
      area++;
      const qx = q % w;
      if (qx > 0 && id[q - 1] < 0 && labels[q - 1] === lab) {
        id[q - 1] = r;
        stack[sp++] = q - 1;
      }
      if (qx < w - 1 && id[q + 1] < 0 && labels[q + 1] === lab) {
        id[q + 1] = r;
        stack[sp++] = q + 1;
      }
      if (q >= w && id[q - w] < 0 && labels[q - w] === lab) {
        id[q - w] = r;
        stack[sp++] = q - w;
      }
      if (q + w < n && id[q + w] < 0 && labels[q + w] === lab) {
        id[q + w] = r;
        stack[sp++] = q + w;
      }
    }
    areaAll[r] = area;
  }
  return { id, count, area: areaAll.slice(0, count), label: labelAll.slice(0, count) };
}

export function minRegionArea(longEdge: number): number {
  const s = longEdge / COLOUR.minRegionReferenceEdge;
  return Math.floor(COLOUR.minRegionBase * s * s + 0.5);
}

export function mergeSmall(labels: Uint8Array, w: number, h: number, minArea: number, cents: Float64Array): number {
  if (minArea <= 1) return 0;
  const comp = components(labels, w, h);
  const r = comp.count;
  const parent = new Int32Array(r);
  for (let i = 0; i < r; i++) parent[i] = i;
  const area = comp.area;
  const label = comp.label;
  const lists: (number[] | null)[] = new Array<number[] | null>(r).fill(null);
  for (let i = 0; i < r; i++) if (area[i] < minArea) lists[i] = [];
  const id = comp.id;
  for (let y = 0; y < h; y++) {
    for (let x = 0; x < w; x++) {
      const p = y * w + x;
      const a = id[p];
      if (x + 1 < w) {
        const b = id[p + 1];
        if (a !== b) {
          lists[a]?.push(b);
          lists[b]?.push(a);
        }
      }
      if (y + 1 < h) {
        const b = id[p + w];
        if (a !== b) {
          lists[a]?.push(b);
          lists[b]?.push(a);
        }
      }
    }
  }
  const find = (v: number): number => {
    let x = v;
    while (parent[x] !== x) {
      parent[x] = parent[parent[x]];
      x = parent[x];
    }
    return x;
  };
  const buckets: number[][] = [];
  for (let a = 0; a < minArea; a++) buckets.push([]);
  for (let i = 0; i < r; i++) if (area[i] < minArea) buckets[area[i]].push(i);
  const stamp = new Int32Array(r).fill(-1);
  let merged = 0;
  for (let a = 1; a < minArea; a++) {
    const bucket = buckets[a];
    for (let bi = 0; bi < bucket.length; bi++) {
      const s = bucket[bi];
      if (parent[s] !== s || area[s] !== a) continue;
      const own = lists[s] ?? [];
      const uniq: number[] = [];
      for (const x of own) {
        const n = find(x);
        if (n === s || stamp[n] === s) continue;
        stamp[n] = s;
        uniq.push(n);
      }
      lists[s] = uniq;
      if (uniq.length === 0) continue;
      const ls = 3 * label[s];
      let t = -1;
      let bestD = Infinity;
      for (const n of uniq) {
        const ln = 3 * label[n];
        const d = deltaE00(cents[ls], cents[ls + 1], cents[ls + 2], cents[ln], cents[ln + 1], cents[ln + 2]);
        if (t < 0 || d < bestD || (d === bestD && (area[n] > area[t] || (area[n] === area[t] && n < t)))) {
          bestD = d;
          t = n;
        }
      }
      parent[s] = t;
      area[t] += area[s];
      merged++;
      const fused: number[] = [s];
      for (const n of uniq) {
        if (n !== t && label[n] === label[t]) {
          parent[n] = t;
          area[t] += area[n];
          fused.push(n);
        }
      }
      if (area[t] < minArea) {
        const into = lists[t] ?? [];
        for (const f of fused) {
          const from = lists[f];
          if (from !== null) for (const v of from) into.push(v);
        }
        lists[t] = into;
        buckets[area[t]].push(t);
      }
      for (const f of fused) lists[f] = null;
    }
  }
  for (let p = 0; p < labels.length; p++) labels[p] = label[find(id[p])];
  return merged;
}

interface MapBuild {
  readonly vertices: Int32Array;
  readonly edges: PlanarEdge[];
}

function buildEdges(regionOf: Int32Array, w: number, h: number, params: ColourFitParams): MapBuild {
  const w1 = w + 1;
  const reg = (x: number, y: number): number => (x < 0 || y < 0 || x >= w || y >= h ? -1 : regionOf[y * w + x]);
  const hcCount = w * (h + 1);
  const hc = new Uint8Array(hcCount);
  const vc = new Uint8Array(w1 * h);
  for (let y = 0; y <= h; y++) for (let x = 0; x < w; x++) if (reg(x, y - 1) !== reg(x, y)) hc[y * w + x] = 1;
  for (let y = 0; y < h; y++) for (let x = 0; x <= w; x++) if (reg(x - 1, y) !== reg(x, y)) vc[y * w1 + x] = 1;
  const has = (x: number, y: number, d: number): boolean => {
    if (d === 0) return x < w && hc[y * w + x] !== 0;
    if (d === 1) return y < h && vc[y * w1 + x] !== 0;
    if (d === 2) return x > 0 && hc[y * w + x - 1] !== 0;
    return y > 0 && vc[(y - 1) * w1 + x] !== 0;
  };
  const crack = (x: number, y: number, d: number): number => {
    if (d === 0) return y * w + x;
    if (d === 2) return y * w + x - 1;
    if (d === 1) return hcCount + y * w1 + x;
    return hcCount + (y - 1) * w1 + x;
  };
  const leftOf = (x: number, y: number, d: number): number =>
    d === 0 ? reg(x, y - 1) : d === 1 ? reg(x, y) : d === 2 ? reg(x - 1, y) : reg(x - 1, y - 1);
  const rightOf = (x: number, y: number, d: number): number =>
    d === 0 ? reg(x, y) : d === 1 ? reg(x - 1, y) : d === 2 ? reg(x - 1, y - 1) : reg(x, y - 1);
  const used = new Uint8Array(hcCount + w1 * h);
  const vertexOf = new Int32Array(w1 * (h + 1)).fill(-1);
  const verts: number[] = [];
  for (let y = 0; y <= h; y++) {
    for (let x = 0; x <= w; x++) {
      let degree = 0;
      for (let d = 0; d < 4; d++) if (has(x, y, d)) degree++;
      const corner = (x === 0 || x === w) && (y === 0 || y === h);
      if (degree >= 3 || corner) {
        vertexOf[y * w1 + x] = verts.length / 2;
        verts.push(x, y);
      }
    }
  }
  const edges: PlanarEdge[] = [];
  const trace = (sx: number, sy: number, d: number, closed: boolean): void => {
    const pts: number[] = [sx, sy];
    let cx = sx;
    let cy = sy;
    let dir = d;
    const left = leftOf(sx, sy, d);
    const right = rightOf(sx, sy, d);
    for (;;) {
      used[crack(cx, cy, dir)] = 1;
      cx += DX[dir];
      cy += DY[dir];
      pts.push(cx, cy);
      if (vertexOf[cy * w1 + cx] >= 0) break;
      const back = (dir + 2) & 3;
      for (let nd = 0; nd < 4; nd++) {
        if (nd !== back && has(cx, cy, nd)) {
          dir = nd;
          break;
        }
      }
    }
    const corners = Int32Array.from(pts);
    let area2 = 0;
    for (let i = 0; i + 3 < corners.length; i += 2) area2 += corners[i] * corners[i + 3] - corners[i + 2] * corners[i + 1];
    edges.push({
      start: vertexOf[sy * w1 + sx],
      end: vertexOf[cy * w1 + cx],
      left,
      right,
      closed,
      firstDir: d,
      lastDir: dir,
      corners,
      area2,
      path: fitEdge(corners, closed, params),
    });
  };
  const fixed = verts.length / 2;
  for (let v = 0; v < fixed; v++) {
    const x = verts[2 * v];
    const y = verts[2 * v + 1];
    for (let d = 0; d < 4; d++) if (has(x, y, d) && used[crack(x, y, d)] === 0) trace(x, y, d, false);
  }
  for (let y = 0; y <= h; y++) {
    for (let x = 0; x <= w; x++) {
      for (let d = 0; d < 4; d++) {
        if (!has(x, y, d) || used[crack(x, y, d)] !== 0) continue;
        if (vertexOf[y * w1 + x] < 0) {
          vertexOf[y * w1 + x] = verts.length / 2;
          verts.push(x, y);
        }
        trace(x, y, d, true);
      }
    }
  }
  return { vertices: Int32Array.from(verts), edges };
}

function fitEdge(corners: Int32Array, closed: boolean, params: ColourFitParams): VecPath {
  const count = closed ? corners.length / 2 - 1 : corners.length / 2;
  let pts: VecPoint[] = new Array<VecPoint>(count);
  for (let i = 0; i < count; i++) pts[i] = { x: corners[2 * i], y: corners[2 * i + 1] };
  if (params.smoothIterations > 0 && pts.length >= 3) pts = chaikin(pts, params.smoothIterations, closed);
  const dense = pts;
  pts = removeCollinear(pts, COLLINEAR_TOLERANCE);
  if (params.simplify > 0) pts = douglasPeucker(pts, params.simplify);
  return fitPath(pts, params.fitError, closed && pts.length >= 3, params.corner, null, true, true, dense);
}

function startOf(e: PlanarEdge, reversed: boolean): number {
  return reversed ? e.end : e.start;
}

function endOf(e: PlanarEdge, reversed: boolean): number {
  return reversed ? e.start : e.end;
}

function leaving(e: PlanarEdge, reversed: boolean): number {
  return reversed ? (e.lastDir + 2) & 3 : e.firstDir;
}

function arriving(e: PlanarEdge, reversed: boolean): number {
  return reversed ? (e.firstDir + 2) & 3 : e.lastDir;
}

function assembleRings(refs: readonly EdgeRef[], edges: readonly PlanarEdge[]): EdgeRef[][] {
  const byStart = new Map<number, number[]>();
  for (let i = 0; i < refs.length; i++) {
    const v = startOf(edges[refs[i].edge], refs[i].reversed);
    const list = byStart.get(v);
    if (list === undefined) byStart.set(v, [i]);
    else list.push(i);
  }
  const taken = new Uint8Array(refs.length);
  const rings: EdgeRef[][] = [];
  for (let i = 0; i < refs.length; i++) {
    if (taken[i] !== 0) continue;
    taken[i] = 1;
    const ring: EdgeRef[] = [refs[i]];
    const home = startOf(edges[refs[i].edge], refs[i].reversed);
    let cur = i;
    for (;;) {
      const e = edges[refs[cur].edge];
      const v = endOf(e, refs[cur].reversed);
      const din = arriving(e, refs[cur].reversed);
      let next = -1;
      let rank = 5;
      for (const j of byStart.get(v) ?? []) {
        if (taken[j] !== 0) continue;
        const out = leaving(edges[refs[j].edge], refs[j].reversed);
        const r = (out - din + 5) & 3;
        if (r < rank) {
          rank = r;
          next = j;
        }
      }
      if (v === home) {
        const out = leaving(edges[refs[i].edge], refs[i].reversed);
        const r = (out - din + 5) & 3;
        if (next < 0 || r < rank) break;
      }
      if (next < 0) break;
      taken[next] = 1;
      ring.push(refs[next]);
      cur = next;
    }
    rings.push(ring);
  }
  return rings;
}

function ringArea2(ring: readonly EdgeRef[], edges: readonly PlanarEdge[]): number {
  let a = 0;
  for (const ref of ring) a += ref.reversed ? -edges[ref.edge].area2 : edges[ref.edge].area2;
  return a;
}

function ringPath(ring: readonly EdgeRef[], edges: readonly PlanarEdge[], reversedCache: (VecPath | null)[], id: string): VecPath {
  const segs: VecSeg[] = [];
  let start: VecPoint | null = null;
  for (const ref of ring) {
    let path = edges[ref.edge].path;
    if (ref.reversed) {
      let cached = reversedCache[ref.edge];
      if (cached === null) {
        cached = path.reversed();
        reversedCache[ref.edge] = cached;
      }
      path = cached;
    }
    if (start === null) start = path.start;
    for (const s of path.segments) segs.push(s);
  }
  return new VecPath(start ?? { x: 0, y: 0 }, segs, true, id);
}

function greyLightness(v: number): number {
  const c = (v < 0 ? 0 : v > 255 ? 255 : v) / 255;
  return snap(116 * labF(snap(c <= 0.04045 ? c / 12.92 : DetMath.pow((c + 0.055) / 1.055, 2.4))) - 16);
}

export function evenLightness(lab: Float64Array, w: number, h: number, l: Flatten.Lighting): void {
  const rows = new Flatten.BackgroundRows(l);
  const dark = l.lightOnDark;
  const target = greyLightness(dark ? 255 - NOISE.flattenTarget : NOISE.flattenTarget);
  const floor = greyLightness(dark ? 255 - NOISE.flattenFloor : NOISE.flattenFloor);
  for (let y = 0; y < h; y++) {
    const row = rows.fill(y);
    for (let x = 0; x < w; x++) {
      const i = 3 * (y * w + x);
      const ground = greyLightness(row[x]);
      const v = lab[i];
      const o = dark
        ? 100 - ((100 - v) / (100 - ground > 100 - floor ? 100 - ground : 100 - floor)) * (100 - target)
        : (v / (ground > floor ? ground : floor)) * target;
      lab[i] = snap(o < 0 ? 0 : o > 100 ? 100 : o);
    }
  }
}

export function trace(
  src: RgbaImage,
  params: ColourFitParams,
  longEdge: number,
  lighting: Flatten.Lighting | null = null,
): ColourRegionsResult {
  const w = src.width;
  const h = src.height;
  const n = w * h;
  const lab = toLab(src);
  if (lighting !== null) evenLightness(lab, w, h, lighting);
  const smooth = bilateral(lab, w, h);
  const { cents, k } = palette(smooth, n, params.colourCount);
  let labels: Uint8Array = new Uint8Array(n);
  for (let p = 0; p < n; p++) labels[p] = nearest(smooth, 3 * p, cents, k);
  for (let pass = 0; pass < COLOUR.majorityPasses; pass++) labels = majority(labels, w, h, k);
  const minArea = minRegionArea(longEdge);
  const merged = mergeSmall(labels, w, h, minArea, cents);
  const comp = components(labels, w, h);
  const built = buildEdges(comp.id, w, h, params);
  const edges = built.edges;
  const refsOf: EdgeRef[][] = [];
  for (let r = 0; r < comp.count; r++) refsOf.push([]);
  for (let e = 0; e < edges.length; e++) {
    if (edges[e].left >= 0) refsOf[edges[e].left].push({ edge: e, reversed: false });
    if (edges[e].right >= 0) refsOf[edges[e].right].push({ edge: e, reversed: true });
  }
  const regions: PlanarRegion[] = [];
  for (let r = 0; r < comp.count; r++) {
    const rings = assembleRings(refsOf[r], edges);
    let outer = 0;
    for (let i = 1; i < rings.length; i++) if (ringArea2(rings[i], edges) < ringArea2(rings[outer], edges)) outer = i;
    const ordered = rings.length > 0 ? [rings[outer], ...rings.filter((_, i) => i !== outer)] : rings;
    const enclosed = rings.length > 0 ? -ringArea2(rings[outer], edges) / 2 : 0;
    regions.push({ id: r, label: comp.label[r], area: comp.area[r], enclosed, rings: ordered });
  }
  const orderList: number[] = [];
  for (let r = 0; r < comp.count; r++) orderList.push(r);
  orderList.sort((a, b) => (regions[b].enclosed !== regions[a].enclosed ? regions[b].enclosed - regions[a].enclosed : a - b));
  const colours: number[] = [];
  for (let c = 0; c < k; c++) colours.push(argbOfLab(cents[3 * c], cents[3 * c + 1], cents[3 * c + 2]));
  const reversedCache: (VecPath | null)[] = new Array<VecPath | null>(edges.length).fill(null);
  const shapes: VecShape[] = [];
  const usedColours = new Uint8Array(k);
  for (const r of orderList) {
    const region = regions[r];
    usedColours[region.label] = 1;
    const style = vecStyle({ fill: colours[region.label], stroke: null, fillRule: FillRule.EVENODD, opacity: 1 });
    for (const ring of region.rings) {
      shapes.push({ path: ringPath(ring, edges, reversedCache, `r${r}`), style });
    }
  }
  let coloursUsed = 0;
  for (let c = 0; c < k; c++) coloursUsed += usedColours[c];
  return {
    width: w,
    height: h,
    paletteLab: cents,
    palette: colours,
    automatic: params.colourCount === ColourCount.AUTO,
    labels,
    regionOf: comp.id,
    vertices: built.vertices,
    edges,
    regions,
    order: Int32Array.from(orderList),
    shapes,
    minRegionArea: minArea,
    merged,
    coloursUsed,
  };
}

export function boundaryMask(result: ColourRegionsResult): Mask {
  const w = result.width;
  const h = result.height;
  const id = result.regionOf;
  const data = new Uint8Array(w * h);
  for (let y = 0; y < h; y++) {
    for (let x = 0; x < w; x++) {
      const p = y * w + x;
      const r = id[p];
      if ((x > 0 && id[p - 1] !== r) || (x + 1 < w && id[p + 1] !== r) || (y > 0 && id[p - w] !== r) || (y + 1 < h && id[p + w] !== r)) {
        data[p] = 1;
      }
    }
  }
  return new Mask(w, h, data);
}

export function describe(result: ColourRegionsResult): string[] {
  const notes: string[] = [];
  const colours = result.coloursUsed === 1 ? '1 colour' : `${result.coloursUsed} colours`;
  const how = result.automatic ? 'chosen automatically' : 'as set';
  const regions = result.regions.length === 1 ? '1 region' : `${result.regions.length} regions`;
  const borders = result.edges.length === 1 ? '1 border' : `${result.edges.length} borders`;
  notes.push(`Colour regions: ${colours} (${how}), ${regions} and ${borders}, each border traced once and shared by the regions on either side.`);
  if (result.merged > 0) {
    const merged = result.merged === 1 ? '1 region' : `${result.merged} regions`;
    notes.push(`Merged ${merged} smaller than ${result.minRegionArea} px into the neighbour closest in colour.`);
  }
  return notes;
}

export function ringPathOf(ring: readonly EdgeRef[], edges: readonly PlanarEdge[]): VecPath {
  return ringPath(ring, edges, new Array<VecPath | null>(edges.length).fill(null), '');
}
