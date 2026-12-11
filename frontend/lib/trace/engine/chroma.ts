import { GrayF, RgbaImage } from './buffers';
import { guidedFilter } from './matte';
import { NOISE } from './spec.generated';

export function applies(sigmaCb: number, sigmaCr: number): boolean {
  return sigmaCb >= NOISE.chromaSkipBelow || sigmaCr >= NOISE.chromaSkipBelow;
}

export function radius(sigmaCb: number, sigmaCr: number): number {
  const s = sigmaCb > sigmaCr ? sigmaCb : sigmaCr;
  const r = Math.round(NOISE.chromaRadiusPerSigma * s);
  return r > NOISE.chromaRadiusMin ? r : NOISE.chromaRadiusMin;
}

export function halo(r: number): number {
  return NOISE.chromaDownscale * (2 * r + 2);
}

function channel(v: number): number {
  const c = Math.round(v);
  return c < 0 ? 0 : c > 255 ? 255 : c;
}

function axis(n: number, half: number): { lo: Int32Array; hi: Int32Array; f: Float64Array } {
  const lo = new Int32Array(n);
  const hi = new Int32Array(n);
  const f = new Float64Array(n);
  const last = half - 1;
  for (let i = 0; i < n; i++) {
    let s = i * 0.5 - 0.25;
    if (s < 0) s = 0;
    if (s > last) s = last;
    const a = Math.floor(s);
    lo[i] = a;
    hi[i] = a < last ? a + 1 : a;
    f[i] = s - a;
  }
  return { lo, hi, f };
}

export function denoise(src: RgbaImage, r: number): RgbaImage {
  const w = src.width;
  const h = src.height;
  const hw = (w + 1) >> 1;
  const hh = (h + 1) >> 1;
  const px = src.pixels;
  const yH = new Float32Array(hw * hh);
  const cbH = new Float32Array(hw * hh);
  const crH = new Float32Array(hw * hh);
  for (let cy = 0; cy < hh; cy++) {
    const y0 = cy * 2;
    const y1 = y0 + 2 < h ? y0 + 2 : h;
    for (let cx = 0; cx < hw; cx++) {
      const x0 = cx * 2;
      const x1 = x0 + 2 < w ? x0 + 2 : w;
      let sy = 0;
      let sb = 0;
      let sr = 0;
      let n = 0;
      for (let y = y0; y < y1; y++) {
        for (let x = x0; x < x1; x++) {
          const v = px[y * w + x];
          const rr = (v >>> 16) & 0xff;
          const gg = (v >>> 8) & 0xff;
          const bb = v & 0xff;
          sy += 0.299 * rr + 0.587 * gg + 0.114 * bb;
          sb += -0.168736 * rr - 0.331264 * gg + 0.5 * bb;
          sr += 0.5 * rr - 0.418688 * gg - 0.081312 * bb;
          n++;
        }
      }
      const k = cy * hw + cx;
      const d = n * 255;
      yH[k] = sy / d;
      cbH[k] = sb / d + 0.5;
      crH[k] = sr / d + 0.5;
    }
  }
  const guide = new GrayF(hw, hh, yH);
  const eps = Math.fround(NOISE.chromaEps * NOISE.chromaEps);
  const cbF = guidedFilter(guide, new GrayF(hw, hh, cbH), r, eps).data;
  const crF = guidedFilter(guide, new GrayF(hw, hh, crH), r, eps).data;
  const xs = axis(w, hw);
  const ys = axis(h, hh);
  const out = new Uint32Array(w * h);
  for (let y = 0; y < h; y++) {
    const ra = ys.lo[y] * hw;
    const rb = ys.hi[y] * hw;
    const fy = ys.f[y];
    for (let x = 0; x < w; x++) {
      const xa = xs.lo[x];
      const xb = xs.hi[x];
      const fx = xs.f[x];
      const cb =
        ((1 - fy) * ((1 - fx) * cbF[ra + xa] + fx * cbF[ra + xb]) +
          fy * ((1 - fx) * cbF[rb + xa] + fx * cbF[rb + xb]) -
          0.5) *
        255;
      const cr =
        ((1 - fy) * ((1 - fx) * crF[ra + xa] + fx * crF[ra + xb]) +
          fy * ((1 - fx) * crF[rb + xa] + fx * crF[rb + xb]) -
          0.5) *
        255;
      const i = y * w + x;
      const v = px[i];
      const lum = 0.299 * ((v >>> 16) & 0xff) + 0.587 * ((v >>> 8) & 0xff) + 0.114 * (v & 0xff);
      const rr = channel(lum + 1.402 * cr);
      const gg = channel(lum - 0.344136 * cb - 0.714136 * cr);
      const bb = channel(lum + 1.772 * cb);
      out[i] = ((v & 0xff000000) | (rr << 16) | (gg << 8) | bb) >>> 0;
    }
  }
  return new RgbaImage(w, h, out);
}

export function denoiseBands(
  src: RgbaImage,
  r: number,
  rows: number,
  checkpoint: () => void,
): RgbaImage {
  const w = src.width;
  const h = src.height;
  const margin = halo(r);
  const out = new Uint32Array(w * h);
  for (let y0 = 0; y0 < h; y0 += rows) {
    checkpoint();
    const y1 = y0 + rows < h ? y0 + rows : h;
    const top = y0 - margin > 0 ? y0 - margin : 0;
    const bottom = y1 + margin < h ? y1 + margin : h;
    const band = denoise(new RgbaImage(w, bottom - top, src.pixels.subarray(top * w, bottom * w)), r);
    out.set(band.pixels.subarray((y0 - top) * w, (y1 - top) * w), y0 * w);
  }
  return new RgbaImage(w, h, out);
}

export function describe(sigmaCb: number, sigmaCr: number): string {
  const s = sigmaCb > sigmaCr ? sigmaCb : sigmaCr;
  return `Colour speckle (about ${Math.round(s)} on 0 to 255) was smoothed out of the colour channels; brightness was left alone.`;
}
