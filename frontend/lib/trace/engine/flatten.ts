import { GrayF, RgbaImage } from './buffers';
import { gaussianBlur } from './convolve';
import { NOISE } from './spec.generated';

export interface Lighting {
  readonly width: number;
  readonly height: number;
  readonly lightOnDark: boolean;
  readonly radius: number;
  readonly unevenness: number;
  readonly fit: number;
  readonly background: GrayF;
  readonly surface: Float64Array | null;
}

interface Surface {
  readonly coef: Float64Array | null;
  readonly unevenness: number;
  readonly fit: number;
}

const SURFACE_TERMS = 6;
const SINGULAR = 1e-12;

function binOf(v: number, bins: number): number {
  const b = Math.floor(v * (bins / 256));
  return b < 0 ? 0 : b >= bins ? bins - 1 : b;
}

function percentile(hist: Float64Array, total: number, p: number): number {
  const bins = hist.length;
  const target = p * total;
  let cum = 0;
  for (let i = 0; i < bins; i++) {
    cum += hist[i];
    if (cum >= target) return (i + 0.5) * (256 / bins);
  }
  return (bins - 0.5) * (256 / bins);
}

function lightOnDark(hist: Float64Array, total: number): boolean {
  const low = percentile(hist, total, NOISE.flattenPolarityLow);
  const middle = percentile(hist, total, NOISE.flattenPolarityMedian);
  const high = percentile(hist, total, NOISE.flattenPolarityHigh);
  return middle - low < high - middle;
}

export function radiusFor(width: number, height: number): number {
  const short = width < height ? width : height;
  const r = Math.round(short / NOISE.flattenDownscale / NOISE.flattenRadiusDivisor);
  return r > NOISE.flattenRadiusMin ? r : NOISE.flattenRadiusMin;
}

function extremeLine(line: Float32Array, n: number, r: number, max: boolean, g: Float32Array, s: Float32Array, out: Float32Array): void {
  const k = 2 * r + 1;
  const padded = Math.ceil((n + 2 * r) / k) * k;
  const fill = max ? -Infinity : Infinity;
  for (let i = 0; i < padded; i++) {
    const j = i - r;
    const v = j >= 0 && j < n ? line[j] : fill;
    if (i % k === 0) g[i] = v;
    else {
      const prev = g[i - 1];
      g[i] = max ? (v > prev ? v : prev) : v < prev ? v : prev;
    }
  }
  for (let i = padded - 1; i >= 0; i--) {
    const j = i - r;
    const v = j >= 0 && j < n ? line[j] : fill;
    if ((i + 1) % k === 0) s[i] = v;
    else {
      const next = s[i + 1];
      s[i] = max ? (v > next ? v : next) : v < next ? v : next;
    }
  }
  for (let j = 0; j < n; j++) {
    const a = s[j];
    const b = g[j + 2 * r];
    out[j] = max ? (a > b ? a : b) : a < b ? a : b;
  }
}

function extreme(src: Float32Array, w: number, h: number, r: number, max: boolean): Float32Array {
  const longest = w > h ? w : h;
  const k = 2 * r + 1;
  const size = Math.ceil((longest + 2 * r) / k) * k;
  const g = new Float32Array(size);
  const s = new Float32Array(size);
  const line = new Float32Array(longest);
  const res = new Float32Array(longest);
  const rows = new Float32Array(w * h);
  for (let y = 0; y < h; y++) {
    for (let x = 0; x < w; x++) line[x] = src[y * w + x];
    extremeLine(line, w, r, max, g, s, res);
    for (let x = 0; x < w; x++) rows[y * w + x] = res[x];
  }
  const out = new Float32Array(w * h);
  for (let x = 0; x < w; x++) {
    for (let y = 0; y < h; y++) line[y] = rows[y * w + x];
    extremeLine(line, h, r, max, g, s, res);
    for (let y = 0; y < h; y++) out[y * w + x] = res[y];
  }
  return out;
}

function backgroundOf(quarter: Float32Array, qw: number, qh: number, r: number, darkBackground: boolean): GrayF {
  const first = extreme(quarter, qw, qh, r, !darkBackground);
  const second = extreme(first, qw, qh, r, darkBackground);
  return gaussianBlur(new GrayF(qw, qh, second), r * NOISE.flattenSigmaPerRadius);
}

function axis(n: number, q: number): { lo: Int32Array; hi: Int32Array; f: Float64Array } {
  const f = NOISE.flattenDownscale;
  const lo = new Int32Array(n);
  const hi = new Int32Array(n);
  const t = new Float64Array(n);
  const last = q - 1;
  for (let i = 0; i < n; i++) {
    let s = (i + 0.5) / f - 0.5;
    if (s < 0) s = 0;
    if (s > last) s = last;
    const a = Math.floor(s);
    lo[i] = a;
    hi[i] = a < last ? a + 1 : a;
    t[i] = s - a;
  }
  return { lo, hi, f: t };
}

function terms(u: number, v: number, out: Float64Array): void {
  out[0] = 1;
  out[1] = u;
  out[2] = v;
  out[3] = u * u;
  out[4] = u * v;
  out[5] = v * v;
}

export function surfaceAt(c: Float64Array, u: number, v: number): number {
  return c[0] + c[1] * u + c[2] * v + c[3] * (u * u) + c[4] * (u * v) + c[5] * (v * v);
}

function solve(q: Float32Array, qw: number, qh: number, keep: Uint8Array, out: Float64Array): boolean {
  const n = SURFACE_TERMS;
  const a = new Float64Array(n * n);
  const b = new Float64Array(n);
  const phi = new Float64Array(n);
  for (let cy = 0; cy < qh; cy++) {
    const v = (cy + 0.5) / qh - 0.5;
    for (let cx = 0; cx < qw; cx++) {
      const i = cy * qw + cx;
      if (keep[i] === 0) continue;
      terms((cx + 0.5) / qw - 0.5, v, phi);
      const value = q[i];
      for (let r = 0; r < n; r++) {
        b[r] += phi[r] * value;
        for (let c = 0; c < n; c++) a[r * n + c] += phi[r] * phi[c];
      }
    }
  }
  for (let k = 0; k < n; k++) {
    let p = k;
    for (let r = k + 1; r < n; r++) if (Math.abs(a[r * n + k]) > Math.abs(a[p * n + k])) p = r;
    if (Math.abs(a[p * n + k]) < SINGULAR) return false;
    if (p !== k) {
      for (let c = 0; c < n; c++) {
        const t = a[k * n + c];
        a[k * n + c] = a[p * n + c];
        a[p * n + c] = t;
      }
      const t = b[k];
      b[k] = b[p];
      b[p] = t;
    }
    for (let r = k + 1; r < n; r++) {
      const f = a[r * n + k] / a[k * n + k];
      for (let c = k; c < n; c++) a[r * n + c] -= f * a[k * n + c];
      b[r] -= f * b[k];
    }
  }
  for (let k = n - 1; k >= 0; k--) {
    let v = b[k];
    for (let c = k + 1; c < n; c++) v -= a[k * n + c] * out[c];
    out[k] = v / a[k * n + k];
  }
  return true;
}

function surfaceOf(background: GrayF, dark: boolean): Surface {
  const qw = background.width;
  const qh = background.height;
  const q = background.data;
  const cells = qw * qh;
  if (cells < NOISE.flattenSurfaceMinCells) return { coef: null, unevenness: 0, fit: 0 };
  const keep = new Uint8Array(cells).fill(1);
  const coef = new Float64Array(SURFACE_TERMS);
  for (let it = 0; it <= NOISE.flattenSurfaceIterations; it++) {
    if (!solve(q, qw, qh, keep, coef)) return { coef: null, unevenness: 0, fit: 0 };
    if (it === NOISE.flattenSurfaceIterations) break;
    const tolerance = it === 0 ? 0 : NOISE.flattenSurfaceTolerance;
    let kept = 0;
    for (let cy = 0; cy < qh; cy++) {
      const v = (cy + 0.5) / qh - 0.5;
      for (let cx = 0; cx < qw; cx++) {
        const i = cy * qw + cx;
        const r = q[i] - surfaceAt(coef, (cx + 0.5) / qw - 0.5, v);
        const above = dark ? -r : r;
        keep[i] = above >= -tolerance ? 1 : 0;
        kept += keep[i];
      }
    }
    if (kept < NOISE.flattenSurfaceMinCells) return { coef: null, unevenness: 0, fit: 0 };
  }
  const hist = new Float64Array(NOISE.flattenBins);
  let kept = 0;
  let mean = 0;
  for (let i = 0; i < cells; i++) {
    if (keep[i] === 0) continue;
    kept++;
    mean += q[i];
  }
  mean /= kept;
  let residual = 0;
  let spread = 0;
  for (let cy = 0; cy < qh; cy++) {
    const v = (cy + 0.5) / qh - 0.5;
    for (let cx = 0; cx < qw; cx++) {
      const i = cy * qw + cx;
      if (keep[i] === 0) continue;
      const s = surfaceAt(coef, (cx + 0.5) / qw - 0.5, v);
      hist[binOf(s, NOISE.flattenBins)] += 1;
      const r = q[i] - s;
      const d = q[i] - mean;
      residual += r * r;
      spread += d * d;
    }
  }
  const low = percentile(hist, kept, NOISE.flattenPolarityLow);
  const high = percentile(hist, kept, NOISE.flattenPolarityHigh);
  return {
    coef,
    unevenness: (high - low) / (high > 1 ? high : 1),
    fit: spread > SINGULAR ? 1 - residual / spread : 1,
  };
}

export class BackgroundRows {
  private readonly xs: { lo: Int32Array; hi: Int32Array; f: Float64Array };
  private readonly ys: { lo: Int32Array; hi: Int32Array; f: Float64Array };
  private readonly mix: Float64Array;
  private readonly us: Float64Array;
  readonly row: Float64Array;

  constructor(private readonly l: Lighting) {
    const b = l.background;
    this.xs = axis(l.width, b.width);
    this.ys = axis(l.height, b.height);
    this.mix = new Float64Array(b.width);
    this.row = new Float64Array(l.width);
    this.us = new Float64Array(l.width);
    const span = NOISE.flattenDownscale * b.width;
    for (let x = 0; x < l.width; x++) this.us[x] = (x + 0.5) / span - 0.5;
  }

  fill(y: number): Float64Array {
    const b = this.l.background;
    const q = b.data;
    const qw = b.width;
    const a = this.ys.lo[y] * qw;
    const c = this.ys.hi[y] * qw;
    const fy = this.ys.f[y];
    for (let x = 0; x < qw; x++) this.mix[x] = (1 - fy) * q[a + x] + fy * q[c + x];
    const xs = this.xs;
    for (let x = 0; x < this.l.width; x++) {
      const fx = xs.f[x];
      this.row[x] = (1 - fx) * this.mix[xs.lo[x]] + fx * this.mix[xs.hi[x]];
    }
    const coef = this.l.surface;
    if (coef !== null) {
      const v = (y + 0.5) / (NOISE.flattenDownscale * b.height) - 0.5;
      const dark = this.l.lightOnDark;
      for (let x = 0; x < this.l.width; x++) {
        const s = surfaceAt(coef, this.us[x], v);
        const r = this.row[x];
        this.row[x] = dark ? (s < r ? s : r) : s > r ? s : r;
      }
    }
    return this.row;
  }
}

function measure(width: number, height: number, quarter: Float32Array, hist: Float64Array): Lighting {
  const f = NOISE.flattenDownscale;
  const qw = Math.floor((width + f - 1) / f);
  const qh = Math.floor((height + f - 1) / f);
  const total = width * height;
  const dark = lightOnDark(hist, total);
  const radius = radiusFor(width, height);
  const background = backgroundOf(quarter, qw, qh, radius, dark);
  const surface = surfaceOf(background, dark);
  return {
    width,
    height,
    lightOnDark: dark,
    radius,
    unevenness: surface.unevenness,
    fit: surface.fit,
    background,
    surface: surface.coef,
  };
}

export function measureGray(src: GrayF): Lighting {
  const w = src.width;
  const h = src.height;
  const f = NOISE.flattenDownscale;
  const qw = Math.floor((w + f - 1) / f);
  const qh = Math.floor((h + f - 1) / f);
  const d = src.data;
  const hist = new Float64Array(NOISE.flattenBins);
  for (let i = 0; i < d.length; i++) hist[binOf(d[i] * 255, NOISE.flattenBins)] += 1;
  const quarter = new Float32Array(qw * qh);
  for (let cy = 0; cy < qh; cy++) {
    const y0 = cy * f;
    const y1 = y0 + f < h ? y0 + f : h;
    for (let cx = 0; cx < qw; cx++) {
      const x0 = cx * f;
      const x1 = x0 + f < w ? x0 + f : w;
      let s = 0;
      for (let y = y0; y < y1; y++) for (let x = x0; x < x1; x++) s += d[y * w + x];
      quarter[cy * qw + cx] = (s * 255) / ((y1 - y0) * (x1 - x0));
    }
  }
  return measure(w, h, quarter, hist);
}

function luma(v: number): number {
  return 0.299 * ((v >>> 16) & 0xff) + 0.587 * ((v >>> 8) & 0xff) + 0.114 * (v & 0xff);
}

export function measureRgba(src: RgbaImage): Lighting {
  const w = src.width;
  const h = src.height;
  const f = NOISE.flattenDownscale;
  const qw = Math.floor((w + f - 1) / f);
  const qh = Math.floor((h + f - 1) / f);
  const px = src.pixels;
  const hist = new Float64Array(NOISE.flattenBins);
  for (let i = 0; i < px.length; i++) hist[binOf(luma(px[i]), NOISE.flattenBins)] += 1;
  const quarter = new Float32Array(qw * qh);
  for (let cy = 0; cy < qh; cy++) {
    const y0 = cy * f;
    const y1 = y0 + f < h ? y0 + f : h;
    for (let cx = 0; cx < qw; cx++) {
      const x0 = cx * f;
      const x1 = x0 + f < w ? x0 + f : w;
      let s = 0;
      for (let y = y0; y < y1; y++) for (let x = x0; x < x1; x++) s += luma(px[y * w + x]);
      quarter[cy * qw + cx] = s / ((y1 - y0) * (x1 - x0));
    }
  }
  return measure(w, h, quarter, hist);
}

export function uneven(l: Lighting): boolean {
  return l.unevenness > NOISE.flattenUnevenAbove && l.fit >= NOISE.flattenSurfaceFit;
}

function level(v: number, b: number, dark: boolean): number {
  const floor = NOISE.flattenFloor;
  const o = dark
    ? 255 - ((255 - v) / (255 - b > floor ? 255 - b : floor)) * NOISE.flattenTarget
    : (v / (b > floor ? b : floor)) * NOISE.flattenTarget;
  return o < 0 ? 0 : o > 255 ? 255 : o;
}

export function applyGray(src: GrayF, l: Lighting): GrayF {
  const w = src.width;
  const d = src.data;
  const out = new Float32Array(d.length);
  const rows = new BackgroundRows(l);
  for (let y = 0; y < src.height; y++) {
    const row = rows.fill(y);
    const base = y * w;
    for (let x = 0; x < w; x++) out[base + x] = level(d[base + x] * 255, row[x], l.lightOnDark) / 255;
  }
  return new GrayF(w, src.height, out);
}

export function evenRgba(src: RgbaImage, l: Lighting, inPlace: boolean): RgbaImage {
  const coef = l.surface;
  if (coef === null) return src;
  const qw = l.background.width;
  const qh = l.background.height;
  const floor = NOISE.flattenFloor;
  let sum = 0;
  for (let cy = 0; cy < qh; cy++) {
    const v = (cy + 0.5) / qh - 0.5;
    for (let cx = 0; cx < qw; cx++) {
      const s = surfaceAt(coef, (cx + 0.5) / qw - 0.5, v);
      sum += s > floor ? s : floor;
    }
  }
  const mean = sum / (qw * qh);
  const low = NOISE.cleanLightingGainMin;
  const high = NOISE.cleanLightingGainMax;
  const w = src.width;
  const px = src.pixels;
  const out = inPlace ? px : new Uint32Array(px.length);
  const us = new Float64Array(w);
  const span = NOISE.flattenDownscale * qw;
  for (let x = 0; x < w; x++) us[x] = (x + 0.5) / span - 0.5;
  const tall = NOISE.flattenDownscale * qh;
  for (let y = 0; y < src.height; y++) {
    const v = (y + 0.5) / tall - 0.5;
    const base = y * w;
    for (let x = 0; x < w; x++) {
      const s = surfaceAt(coef, us[x], v);
      const raw = mean / (s > floor ? s : floor);
      const gain = raw < low ? low : raw > high ? high : raw;
      const p = px[base + x];
      const r = (p >>> 16) & 0xff;
      const g = (p >>> 8) & 0xff;
      const b = p & 0xff;
      const top = r > g ? (r > b ? r : b) : g > b ? g : b;
      const k = top * gain > 255 ? 255 / top : gain;
      out[base + x] = ((p & 0xff000000) | (Math.round(r * k) << 16) | (Math.round(g * k) << 8) | Math.round(b * k)) >>> 0;
    }
  }
  return inPlace ? src : new RgbaImage(w, src.height, out);
}

export function describe(l: Lighting, forced: boolean): string {
  const percent = Math.round(l.unevenness * 100);
  const ground = l.lightOnDark ? 'dark' : 'light';
  return forced
    ? `The lighting was evened out across the ${ground} background, as the setting asks (it varied by ${percent}%).`
    : `The lighting across the ${ground} background varied by ${percent}%, so it was evened out before tracing.`;
}
