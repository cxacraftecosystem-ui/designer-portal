import { GrayF, Px, RgbaImage } from './buffers';
import { gaussianBlur, gradients } from './convolve';
import { resizeGray } from './resample';
import { median } from './threshold';
import * as DetMath from './detMath';

export function rotate90(src: RgbaImage, quarterTurns: number): RgbaImage {
  const t = ((quarterTurns % 4) + 4) % 4;
  if (t === 0) return src.copy();
  const w = src.width;
  const h = src.height;
  const px = src.pixels;
  if (t === 2) {
    const out = new Uint32Array(w * h);
    for (let i = 0, j = w * h - 1; i < px.length; i++, j--) out[j] = px[i];
    return new RgbaImage(w, h, out);
  }
  const ow = h;
  const oh = w;
  const out = new Uint32Array(w * h);
  for (let y = 0; y < h; y++) {
    const row = y * w;
    for (let x = 0; x < w; x++) {
      const ox = t === 1 ? h - 1 - y : y;
      const oy = t === 1 ? x : w - 1 - x;
      out[oy * ow + ox] = px[row + x];
    }
  }
  return new RgbaImage(ow, oh, out);
}

export function flip(src: RgbaImage, horizontal: boolean, vertical: boolean): RgbaImage {
  if (!horizontal && !vertical) return src.copy();
  const w = src.width;
  const h = src.height;
  const px = src.pixels;
  const out = new Uint32Array(w * h);
  for (let y = 0; y < h; y++) {
    const sy = vertical ? h - 1 - y : y;
    const srow = sy * w;
    const drow = y * w;
    for (let x = 0; x < w; x++) {
      out[drow + x] = px[srow + (horizontal ? w - 1 - x : x)];
    }
  }
  return new RgbaImage(w, h, out);
}

export function solveHomography(
  srcQuad: Float32Array | number[],
  dstQuad: Float32Array | number[],
): Float64Array {
  const a = new Float64Array(8 * 9);
  for (let i = 0; i < 4; i++) {
    const sx = srcQuad[i * 2];
    const sy = srcQuad[i * 2 + 1];
    const dx = dstQuad[i * 2];
    const dy = dstQuad[i * 2 + 1];
    const r0 = (i * 2) * 9;
    a[r0] = sx;
    a[r0 + 1] = sy;
    a[r0 + 2] = 1;
    a[r0 + 6] = -sx * dx;
    a[r0 + 7] = -sy * dx;
    a[r0 + 8] = dx;
    const r1 = (i * 2 + 1) * 9;
    a[r1 + 3] = sx;
    a[r1 + 4] = sy;
    a[r1 + 5] = 1;
    a[r1 + 6] = -sx * dy;
    a[r1 + 7] = -sy * dy;
    a[r1 + 8] = dy;
  }
  const h = new Float64Array(9);
  h[8] = 1;
  for (let col = 0; col < 8; col++) {
    let pivot = col;
    let best = Math.abs(a[col * 9 + col]);
    for (let r = col + 1; r < 8; r++) {
      const v = Math.abs(a[r * 9 + col]);
      if (v > best) {
        best = v;
        pivot = r;
      }
    }
    if (best < 1e-12) {
      h[0] = 1;
      h[1] = 0;
      h[2] = 0;
      h[3] = 0;
      h[4] = 1;
      h[5] = 0;
      h[6] = 0;
      h[7] = 0;
      return h;
    }
    if (pivot !== col) {
      for (let c = 0; c < 9; c++) {
        const t = a[col * 9 + c];
        a[col * 9 + c] = a[pivot * 9 + c];
        a[pivot * 9 + c] = t;
      }
    }
    const inv = 1 / a[col * 9 + col];
    for (let c = col; c < 9; c++) a[col * 9 + c] *= inv;
    for (let r = 0; r < 8; r++) {
      if (r === col) continue;
      const f = a[r * 9 + col];
      if (f === 0) continue;
      for (let c = col; c < 9; c++) a[r * 9 + c] -= f * a[col * 9 + c];
    }
  }
  for (let i = 0; i < 8; i++) h[i] = a[i * 9 + 8];
  return h;
}

function invert3x3(m: Float64Array): Float64Array | null {
  const a = m[0];
  const b = m[1];
  const c = m[2];
  const d = m[3];
  const e = m[4];
  const f = m[5];
  const g = m[6];
  const hh = m[7];
  const i = m[8];
  const det = a * (e * i - f * hh) - b * (d * i - f * g) + c * (d * hh - e * g);
  if (!(Math.abs(det) > 1e-15)) return null;
  const inv = 1 / det;
  const out = new Float64Array(9);
  out[0] = (e * i - f * hh) * inv;
  out[1] = (c * hh - b * i) * inv;
  out[2] = (b * f - c * e) * inv;
  out[3] = (f * g - d * i) * inv;
  out[4] = (a * i - c * g) * inv;
  out[5] = (c * d - a * f) * inv;
  out[6] = (d * hh - e * g) * inv;
  out[7] = (b * g - a * hh) * inv;
  out[8] = (a * e - b * d) * inv;
  return out;
}

export function warpPerspective(
  src: RgbaImage,
  h: Float64Array,
  outW: number,
  outH: number,
): RgbaImage {
  const ow = Math.max(1, outW | 0);
  const oh = Math.max(1, outH | 0);
  const inv = invert3x3(h);
  const out = new Uint32Array(ow * oh);
  if (inv === null) return new RgbaImage(ow, oh, out);
  const sw = src.width;
  const sh = src.height;
  const px = src.pixels;
  for (let y = 0; y < oh; y++) {
    const row = y * ow;
    for (let x = 0; x < ow; x++) {
      const wz = inv[6] * x + inv[7] * y + inv[8];
      if (wz === 0) continue;
      const sx = (inv[0] * x + inv[1] * y + inv[2]) / wz;
      const sy = (inv[3] * x + inv[4] * y + inv[5]) / wz;
      if (sx < -0.5 || sy < -0.5 || sx > sw - 0.5 || sy > sh - 0.5) continue;
      out[row + x] = sampleBilinearArgb(px, sw, sh, sx, sy);
    }
  }
  return new RgbaImage(ow, oh, out);
}

function sampleBilinearArgb(
  px: Uint32Array,
  w: number,
  h: number,
  fx: number,
  fy: number,
): number {
  const x0 = Math.floor(fx);
  const y0 = Math.floor(fy);
  const tx = fx - x0;
  const ty = fy - y0;
  const xa = Px.clampInt(x0, 0, w - 1);
  const xb = Px.clampInt(x0 + 1, 0, w - 1);
  const ya = Px.clampInt(y0, 0, h - 1);
  const yb = Px.clampInt(y0 + 1, 0, h - 1);
  const p00 = px[ya * w + xa];
  const p10 = px[ya * w + xb];
  const p01 = px[yb * w + xa];
  const p11 = px[yb * w + xb];
  let packed = 0;
  for (let shift = 0; shift < 32; shift += 8) {
    const c00 = (p00 >>> shift) & 0xff;
    const c10 = (p10 >>> shift) & 0xff;
    const c01 = (p01 >>> shift) & 0xff;
    const c11 = (p11 >>> shift) & 0xff;
    const a = c00 + (c10 - c00) * tx;
    const b = c01 + (c11 - c01) * tx;
    packed |= Px.clampInt(Math.round(a + (b - a) * ty), 0, 255) << shift;
  }
  return packed >>> 0;
}

export function orderQuad(quad: Float32Array | number[]): Float32Array {
  const out = new Float32Array(8);
  if (quad.length !== 8) {
    for (let i = 0; i < Math.min(8, quad.length); i++) out[i] = quad[i];
    return out;
  }
  let cx = 0;
  let cy = 0;
  for (let i = 0; i < 4; i++) {
    cx += quad[i * 2];
    cy += quad[i * 2 + 1];
  }
  cx *= 0.25;
  cy *= 0.25;
  const angle = new Float64Array(4);
  for (let i = 0; i < 4; i++) angle[i] = Math.atan2(quad[i * 2 + 1] - cy, quad[i * 2] - cx);
  const order = [0, 1, 2, 3];
  for (let i = 1; i < 4; i++) {
    const key = order[i];
    let j = i - 1;
    while (j >= 0 && angle[order[j]] > angle[key]) {
      order[j + 1] = order[j];
      j--;
    }
    order[j + 1] = key;
  }
  let first = 0;
  let best = Infinity;
  for (let i = 0; i < 4; i++) {
    const s = quad[order[i] * 2] + quad[order[i] * 2 + 1];
    if (s < best) {
      best = s;
      first = i;
    }
  }
  for (let i = 0; i < 4; i++) {
    const k = order[(first + i) % 4];
    out[i * 2] = quad[k * 2];
    out[i * 2 + 1] = quad[k * 2 + 1];
  }
  return out;
}

const QUAD_PROXY = 256;
const QUAD_MIN_AREA_FRACTION = 0.2;
const QUAD_SIDE_BAND = 8;
const QUAD_SIDE_MARGIN = 0.15;
const QUAD_SIDE_MIN_PIXELS = 8;
const QUAD_CORNER_SHIFT = 16;

export function detectDocumentQuad(src: GrayF): Float32Array | null {
  const longEdge = Math.max(src.width, src.height);
  const scale = longEdge > QUAD_PROXY ? QUAD_PROXY / longEdge : 1;
  const pw = Math.max(8, Math.round(src.width * scale));
  const ph = Math.max(8, Math.round(src.height * scale));
  const proxy = resizeGray(src, pw, ph);
  const mag = gradients(gaussianBlur(proxy, 1.2)).magnitude();
  const t = median(mag) * 3 + 1e-4;

  const xs: number[] = [];
  const ys: number[] = [];
  for (let y = 0; y < ph; y++) {
    const row = y * pw;
    for (let x = 0; x < pw; x++) {
      if (mag.data[row + x] > t) {
        xs.push(x);
        ys.push(y);
      }
    }
  }
  if (xs.length < 4) return null;
  const hull = convexHull(xs, ys);
  if (hull.length < 8) return null;
  const quad = reduceToQuad(hull);
  if (quad === null) return null;
  const area = Math.abs(shoelace(quad));
  if (area < QUAD_MIN_AREA_FRACTION * pw * ph) return null;
  const corners = refineQuad(quad, mag, t);
  const sx = src.width / pw;
  const sy = src.height / ph;
  const full = new Float32Array(8);
  for (let i = 0; i < 4; i++) {
    full[i * 2] = (corners[i * 2] + 0.5) * sx - 0.5;
    full[i * 2 + 1] = (corners[i * 2 + 1] + 0.5) * sy - 0.5;
  }
  return orderQuad(full);
}

function refineQuad(quad: Float32Array, mag: GrayF, t: number): Float64Array {
  const lines = new Float64Array(16);
  for (let k = 0; k < 4; k++) {
    const ax = quad[k * 2];
    const ay = quad[k * 2 + 1];
    const bx = quad[((k + 1) % 4) * 2];
    const by = quad[((k + 1) % 4) * 2 + 1];
    if (!fitSide(ax, ay, bx, by, mag, t, lines, k * 4)) {
      lines[k * 4] = ax;
      lines[k * 4 + 1] = ay;
      lines[k * 4 + 2] = bx - ax;
      lines[k * 4 + 3] = by - ay;
    }
  }
  const out = new Float64Array(8);
  for (let k = 0; k < 4; k++) {
    const p = ((k + 3) % 4) * 4;
    const c = k * 4;
    const cross = lines[p + 2] * lines[c + 3] - lines[p + 3] * lines[c + 2];
    let x = quad[k * 2];
    let y = quad[k * 2 + 1];
    if (Math.abs(cross) > 1e-9) {
      const s =
        ((lines[c] - lines[p]) * lines[c + 3] - (lines[c + 1] - lines[p + 1]) * lines[c + 2]) / cross;
      const ix = lines[p] + s * lines[p + 2];
      const iy = lines[p + 1] + s * lines[p + 3];
      if (DetMath.hypot(ix - x, iy - y) <= QUAD_CORNER_SHIFT) {
        x = ix;
        y = iy;
      }
    }
    out[k * 2] = x;
    out[k * 2 + 1] = y;
  }
  return out;
}

function fitSide(
  ax: number,
  ay: number,
  bx: number,
  by: number,
  mag: GrayF,
  t: number,
  out: Float64Array,
  at: number,
): boolean {
  const len = DetMath.hypot(bx - ax, by - ay);
  if (len < 1) return false;
  const ux = (bx - ax) / len;
  const uy = (by - ay) / len;
  const w = mag.width;
  const x0 = Math.max(0, Math.floor(Math.min(ax, bx) - QUAD_SIDE_BAND));
  const x1 = Math.min(w - 1, Math.ceil(Math.max(ax, bx) + QUAD_SIDE_BAND));
  const y0 = Math.max(0, Math.floor(Math.min(ay, by) - QUAD_SIDE_BAND));
  const y1 = Math.min(mag.height - 1, Math.ceil(Math.max(ay, by) + QUAD_SIDE_BAND));
  const d = mag.data;
  let sw = 0;
  let sx = 0;
  let sy = 0;
  let sxx = 0;
  let sxy = 0;
  let syy = 0;
  let count = 0;
  for (let y = y0; y <= y1; y++) {
    for (let x = x0; x <= x1; x++) {
      const m = d[y * w + x];
      if (!(m > t)) continue;
      const rx = x - ax;
      const ry = y - ay;
      const along = (rx * ux + ry * uy) / len;
      if (along < QUAD_SIDE_MARGIN || along > 1 - QUAD_SIDE_MARGIN) continue;
      if (Math.abs(ry * ux - rx * uy) > QUAD_SIDE_BAND) continue;
      sw += m;
      sx += m * x;
      sy += m * y;
      sxx += m * x * x;
      sxy += m * x * y;
      syy += m * y * y;
      count++;
    }
  }
  if (count < QUAD_SIDE_MIN_PIXELS || !(sw > 0)) return false;
  const mx = sx / sw;
  const my = sy / sw;
  const angle = 0.5 * Math.atan2(2 * (sxy / sw - mx * my), sxx / sw - mx * mx - (syy / sw - my * my));
  out[at] = mx;
  out[at + 1] = my;
  out[at + 2] = Math.cos(angle);
  out[at + 3] = Math.sin(angle);
  return true;
}

function convexHull(xs: number[], ys: number[]): Float64Array {
  const n = xs.length;
  const order: number[] = new Array<number>(n);
  for (let i = 0; i < n; i++) order[i] = i;
  order.sort((a, b) => xs[a] - xs[b] || ys[a] - ys[b]);

  const lower: number[] = [];
  for (let k = 0; k < n; k++) {
    const i = order[k];
    while (lower.length >= 2 && chainCross(xs, ys, lower[lower.length - 2], lower[lower.length - 1], i) <= 0) {
      lower.pop();
    }
    lower.push(i);
  }
  const upper: number[] = [];
  for (let k = n - 1; k >= 0; k--) {
    const i = order[k];
    while (upper.length >= 2 && chainCross(xs, ys, upper[upper.length - 2], upper[upper.length - 1], i) <= 0) {
      upper.pop();
    }
    upper.push(i);
  }
  const total = lower.length - 1 + upper.length - 1;
  if (total < 3) return new Float64Array(0);
  const hull = new Float64Array(total * 2);
  let w = 0;
  for (let k = 0; k < lower.length - 1; k++) {
    hull[w++] = xs[lower[k]];
    hull[w++] = ys[lower[k]];
  }
  for (let k = 0; k < upper.length - 1; k++) {
    hull[w++] = xs[upper[k]];
    hull[w++] = ys[upper[k]];
  }
  return hull;
}

function chainCross(xs: number[], ys: number[], a: number, b: number, c: number): number {
  return (xs[b] - xs[a]) * (ys[c] - ys[a]) - (ys[b] - ys[a]) * (xs[c] - xs[a]);
}

function shoelace(p: Float32Array | Float64Array): number {
  let s = 0;
  const n = p.length / 2;
  for (let i = 0; i < n; i++) {
    const j = (i + 1) % n;
    s += p[i * 2] * p[j * 2 + 1] - p[j * 2] * p[i * 2 + 1];
  }
  return s * 0.5;
}

function reduceToQuad(hull: Float64Array): Float32Array | null {
  let pts = Array.from(hull);
  let guard = 0;
  while (pts.length > 8 && guard++ < 4096) {
    let bestIdx = -1;
    let bestCost = Infinity;
    const n = pts.length / 2;
    for (let i = 0; i < n; i++) {
      const p = ((i - 1 + n) % n) * 2;
      const c = i * 2;
      const q = ((i + 1) % n) * 2;
      const cost = Math.abs(
        (pts[c] - pts[p]) * (pts[q + 1] - pts[p + 1]) -
          (pts[c + 1] - pts[p + 1]) * (pts[q] - pts[p]),
      );
      if (cost < bestCost) {
        bestCost = cost;
        bestIdx = i;
      }
    }
    if (bestIdx < 0) break;
    pts = pts.slice(0, bestIdx * 2).concat(pts.slice(bestIdx * 2 + 2));
  }
  if (pts.length < 8) return null;
  return Float32Array.from(pts.slice(0, 8));
}

export function rotate(src: RgbaImage, degrees: number, expand = true): RgbaImage {
  const rad = (degrees * Math.PI) / 180;
  const cos = Math.cos(rad);
  const sin = Math.sin(rad);
  const sw = src.width;
  const sh = src.height;
  let ow = sw;
  let oh = sh;
  if (expand) {
    ow = Math.max(1, Math.ceil(Math.abs(sw * cos) + Math.abs(sh * sin)));
    oh = Math.max(1, Math.ceil(Math.abs(sw * sin) + Math.abs(sh * cos)));
  }
  const out = new Uint32Array(ow * oh);
  const cx = sw * 0.5;
  const cy = sh * 0.5;
  const ocx = ow * 0.5;
  const ocy = oh * 0.5;
  const px = src.pixels;
  for (let y = 0; y < oh; y++) {
    const dy = y + 0.5 - ocy;
    const row = y * ow;
    for (let x = 0; x < ow; x++) {
      const dx = x + 0.5 - ocx;
      const sx = cos * dx + sin * dy + cx - 0.5;
      const sy = -sin * dx + cos * dy + cy - 0.5;
      if (sx < -0.5 || sy < -0.5 || sx > sw - 0.5 || sy > sh - 0.5) continue;
      out[row + x] = sampleBilinearArgb(px, sw, sh, sx, sy);
    }
  }
  return new RgbaImage(ow, oh, out);
}
