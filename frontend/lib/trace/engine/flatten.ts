import { GrayF, RgbaImage } from './buffers';
import { gaussianBlur } from './convolve';
import { NOISE } from './spec.generated';

export interface Lighting {
  readonly width: number;
  readonly height: number;
  readonly lightOnDark: boolean;
  readonly radius: number;
  readonly unevenness: number;
  readonly background: GrayF;
}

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

class Rows {
  private readonly xs: { lo: Int32Array; hi: Int32Array; f: Float64Array };
  private readonly ys: { lo: Int32Array; hi: Int32Array; f: Float64Array };
  private readonly mix: Float64Array;
  readonly row: Float64Array;

  constructor(private readonly l: Lighting) {
    const b = l.background;
    this.xs = axis(l.width, b.width);
    this.ys = axis(l.height, b.height);
    this.mix = new Float64Array(b.width);
    this.row = new Float64Array(l.width);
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
  const partial: Lighting = { width, height, lightOnDark: dark, radius, unevenness: 0, background };
  const rows = new Rows(partial);
  const bh = new Float64Array(NOISE.flattenBins);
  for (let y = 0; y < height; y++) {
    const row = rows.fill(y);
    for (let x = 0; x < width; x++) bh[binOf(row[x], NOISE.flattenBins)] += 1;
  }
  const low = percentile(bh, total, NOISE.flattenPolarityLow);
  const high = percentile(bh, total, NOISE.flattenPolarityHigh);
  return { ...partial, unevenness: (high - low) / (high > 1 ? high : 1) };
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
  return l.unevenness > NOISE.flattenUnevenAbove;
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
  const rows = new Rows(l);
  for (let y = 0; y < src.height; y++) {
    const row = rows.fill(y);
    const base = y * w;
    for (let x = 0; x < w; x++) out[base + x] = level(d[base + x] * 255, row[x], l.lightOnDark) / 255;
  }
  return new GrayF(w, src.height, out);
}

export function applyRgba(src: RgbaImage, l: Lighting, inPlace: boolean): RgbaImage {
  const w = src.width;
  const px = src.pixels;
  const out = inPlace ? px : new Uint32Array(px.length);
  const rows = new Rows(l);
  const dark = l.lightOnDark;
  for (let y = 0; y < src.height; y++) {
    const row = rows.fill(y);
    const base = y * w;
    for (let x = 0; x < w; x++) {
      const v = px[base + x];
      const b = row[x];
      const r = Math.round(level((v >>> 16) & 0xff, b, dark));
      const g = Math.round(level((v >>> 8) & 0xff, b, dark));
      const bl = Math.round(level(v & 0xff, b, dark));
      out[base + x] = ((v & 0xff000000) | (r << 16) | (g << 8) | bl) >>> 0;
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
