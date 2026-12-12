import { CubicSeg, VecPath, VecPoint, VecSeg, VecShape } from './path';
import { detectCorners } from './simplify';

const DUP_EPS = 1e-7;

const NEWTON_ITERATIONS = 4;

const MAX_ALPHA_RATIO = 10;

interface Frame {
  readonly first: number;
  readonly last: number;
  readonly t1x: number;
  readonly t1y: number;
  readonly t2x: number;
  readonly t2y: number;
  readonly depth: number;
}

interface Poly {
  readonly xs: Float64Array;
  readonly ys: Float64Array;
  readonly n: number;
}

export function fit(points: readonly VecPoint[], error: number, maxDepth = 24): CubicSeg[] {
  return fitInternal(points, error, maxDepth, null);
}

function fitInternal(
  points: readonly VecPoint[],
  error: number,
  maxDepth: number,
  overrideTangents: Float64Array | null,
): CubicSeg[] {
  const poly = toPoly(points);
  const n = poly.n;
  const out: CubicSeg[] = [];
  if (n < 2) return out;
  const xs = poly.xs;
  const ys = poly.ys;

  let t1x: number;
  let t1y: number;
  let t2x: number;
  let t2y: number;
  if (overrideTangents !== null && overrideTangents.length >= 4) {
    t1x = overrideTangents[0];
    t1y = overrideTangents[1];
    t2x = overrideTangents[2];
    t2y = overrideTangents[3];
  } else {
    const tan = new Float64Array(4);
    const third = n > 2;
    endpointTangent(
      xs[0], ys[0], xs[1], ys[1],
      third ? xs[2] : 0, third ? ys[2] : 0, third, tan, 0,
    );
    endpointTangent(
      xs[n - 1], ys[n - 1], xs[n - 2], ys[n - 2],
      third ? xs[n - 3] : 0, third ? ys[n - 3] : 0, third, tan, 2,
    );
    t1x = tan[0];
    t1y = tan[1];
    t2x = tan[2];
    t2y = tan[3];
  }

  const err = error > 0 && Number.isFinite(error) ? Math.fround(error) : 1e-9;
  const cap = maxDepth < 0 ? 0 : maxDepth > 64 ? 64 : maxDepth;

  const stack: Frame[] = [{ first: 0, last: n - 1, t1x, t1y, t2x, t2y, depth: 0 }];
  const splitOut = new Int32Array(1);

  while (stack.length > 0) {
    const task = stack.pop() as Frame;
    const first = task.first;
    const last = task.last;
    const count = last - first + 1;

    if (count < 2) continue;

    if (count === 2) {
      const dist = distance(xs[first], ys[first], xs[last], ys[last]) / 3;
      emit(
        out,
        xs[first] + task.t1x * dist, ys[first] + task.t1y * dist,
        xs[last] + task.t2x * dist, ys[last] + task.t2y * dist,
        xs[last], ys[last],
      );
      continue;
    }

    const u = chordLengthParameterize(xs, ys, first, last);
    let bez = generateBezier(xs, ys, first, last, u, task.t1x, task.t1y, task.t2x, task.t2y);
    let maxErr = computeMaxError(xs, ys, first, last, bez, u, splitOut, false);

    if (maxErr < err) {
      emit(out, bez[2], bez[3], bez[4], bez[5], bez[6], bez[7]);
      continue;
    }

    let previousErr = maxErr;
    for (let i = 0; i < NEWTON_ITERATIONS; i++) {
      reparameterize(xs, ys, first, last, u, bez);
      bez = generateBezier(xs, ys, first, last, u, task.t1x, task.t1y, task.t2x, task.t2y);
      maxErr = computeMaxError(xs, ys, first, last, bez, u, splitOut, false);
      if (maxErr < err) break;
      if (maxErr >= previousErr) break;
      previousErr = maxErr;
    }
    if (maxErr < err) {
      emit(out, bez[2], bez[3], bez[4], bez[5], bez[6], bez[7]);
      continue;
    }

    if (task.depth >= cap) {
      for (let i = first; i < last; i++) {
        const ax = xs[i];
        const ay = ys[i];
        const bx = xs[i + 1];
        const by = ys[i + 1];
        emit(
          out,
          ax + (bx - ax) / 3, ay + (by - ay) / 3,
          ax + ((bx - ax) * 2) / 3, ay + ((by - ay) * 2) / 3,
          bx, by,
        );
      }
      continue;
    }

    let split = splitOut[0];
    if (split <= first) split = first + 1;
    if (split >= last) split = last - 1;

    let cx = xs[split - 1] - xs[split + 1];
    let cy = ys[split - 1] - ys[split + 1];
    let clen = Math.sqrt(cx * cx + cy * cy);
    if (clen < DUP_EPS) {
      cx = xs[split] - xs[split - 1];
      cy = ys[split] - ys[split - 1];
      clen = Math.sqrt(cx * cx + cy * cy);
      if (clen < DUP_EPS) {
        cx = 1;
        cy = 0;
        clen = 1;
      }
    }
    cx /= clen;
    cy /= clen;

    stack.push({
      first: split, last, t1x: -cx, t1y: -cy, t2x: task.t2x, t2y: task.t2y, depth: task.depth + 1,
    });
    stack.push({
      first, last: split, t1x: task.t1x, t1y: task.t1y, t2x: cx, t2y: cy, depth: task.depth + 1,
    });
  }
  return out;
}

export type WidthAt = (x: number, y: number) => number;

const CONTOUR_WIDTH = 2;

const EPS_FLOOR = 0.5;

const EPS_PER_WIDTH = 0.15;

const WINDOW_PER_WIDTH = 0.6;

const MIN_WINDOW = 3;

const MAX_DEPTH = 24;

const JOIN_EPS = 1e-9;

interface Piece {
  readonly first: number;
  readonly last: number;
  readonly t1x: number;
  readonly t1y: number;
  readonly t2x: number;
  readonly t2y: number;
  readonly b: Float64Array;
}

export function fitPath(
  points: readonly VecPoint[],
  error: number,
  closed: boolean,
  cornerThresholdDegrees = 135,
  widthAt: WidthAt | null = null,
  floorFromError = true,
  widthWindows = true,
  dense: readonly VecPoint[] | null = null,
): VecPath {
  const clean = dedupe(points, closed);
  if (clean.length === 0) return new VecPath({ x: 0, y: 0 }, [], closed);
  if (clean.length === 1) return new VecPath(clean[0], [], closed);
  if (clean.length === 2) {
    return new VecPath(clean[0], fit(clean, error), false);
  }

  const n = clean.length;
  const widths = new Float64Array(n + 1);
  const windows = new Int32Array(n);
  for (let i = 0; i < n; i++) {
    const w = widthAt === null ? CONTOUR_WIDTH : widthAt(clean[i].x, clean[i].y);
    widths[i] = w > 0 && Number.isFinite(w) ? w : 0;
    windows[i] = widthWindows ? Math.max(MIN_WINDOW, Math.floor(WINDOW_PER_WIDTH * widths[i] + 0.5)) : MIN_WINDOW;
  }
  const floor = floorFromError && error > 0 && Number.isFinite(error) ? Math.fround(error) : 0;
  const candidates = detectCorners(clean, cornerThresholdDegrees, MIN_WINDOW, closed, windows);
  const corners = normaliseCorners(
    dense === null ? candidates : confirmCorners(candidates, clean, dense, widths, closed, cornerThresholdDegrees),
    n,
    closed,
  );

  if (!closed) {
    const segs: CubicSeg[] = [];
    let from = 0;
    for (let i = 0; i < corners.length; i++) {
      const c = corners[i];
      if (c <= from || c >= n - 1) continue;
      emitPieces(segs, fitRun(clean, widths, from, c, floor, null), false);
      from = c;
    }
    emitPieces(segs, fitRun(clean, widths, from, n - 1, floor, null), false);
    return new VecPath(clean[0], segs, false);
  }

  if (corners.length === 0) {
    const run = clean.slice();
    run.push(clean[0]);
    widths[n] = widths[0];
    const t = seamTangent(clean);
    const segs: CubicSeg[] = [];
    emitPieces(segs, fitRun(run, widths, 0, n, floor, Float64Array.of(t[0], t[1], -t[0], -t[1])), true);
    return new VecPath(clean[0], segs, true);
  }

  const pivot = corners[0];
  const rotated: VecPoint[] = [];
  const rotatedWidths = new Float64Array(n + 1);
  for (let i = 0; i < n; i++) {
    rotated.push(clean[(pivot + i) % n]);
    rotatedWidths[i] = widths[(pivot + i) % n];
  }
  rotated.push(clean[pivot]);
  rotatedWidths[n] = widths[pivot];

  const segs: CubicSeg[] = [];
  let from = 0;
  for (let k = 1; k < corners.length; k++) {
    const c = corners[k] - pivot;
    if (c <= from || c >= n) continue;
    emitPieces(segs, fitRun(rotated, rotatedWidths, from, c, floor, null), false);
    from = c;
  }
  emitPieces(segs, fitRun(rotated, rotatedWidths, from, n, floor, null), false);
  return new VecPath(rotated[0], segs, true);
}

export function curveReport(shapes: readonly VecShape[]): string | null {
  const paths = shapes.length;
  if (paths === 0) return null;
  let nodes = 0;
  for (let i = 0; i < paths; i++) nodes += 1 + shapes[i].path.segments.length;
  const tenths = Math.floor((20 * nodes + paths) / (2 * paths));
  const whole = Math.floor(tenths / 10);
  return (
    `Fitted ${paths} ${paths === 1 ? 'path' : 'paths'} with ${nodes} nodes, ` +
    `${whole}.${tenths - whole * 10} nodes per path.`
  );
}

function fitRun(
  points: readonly VecPoint[],
  widths: Float64Array,
  from: number,
  to: number,
  floor: number,
  override: Float64Array | null,
): Piece[] {
  let sum = 0;
  for (let i = from; i <= to; i++) sum += widths[i];
  const w = sum / (to - from + 1);
  const eps = Math.max(EPS_FLOOR, Math.max(EPS_PER_WIDTH * w, floor));
  const err2 = eps * eps;
  const poly = toPoly(points.slice(from, to + 1));
  const pieces = fitPieces(poly, err2, override);
  mergePieces(poly, pieces, err2);
  for (let j = 1; j < pieces.length; j++) alignJoin(pieces[j - 1].b, pieces[j].b);
  return pieces;
}

function emitPieces(into: CubicSeg[], pieces: readonly Piece[], seam: boolean): void {
  if (seam && pieces.length > 0) alignJoin(pieces[pieces.length - 1].b, pieces[0].b);
  for (let i = 0; i < pieces.length; i++) {
    const b = pieces[i].b;
    emit(into, b[2], b[3], b[4], b[5], b[6], b[7]);
  }
}

function alignJoin(a: Float64Array, b: Float64Array): void {
  const px = a[6];
  const py = a[7];
  const ax = px - a[4];
  const ay = py - a[5];
  const bx = b[2] - px;
  const by = b[3] - py;
  const la = Math.sqrt(ax * ax + ay * ay);
  const lb = Math.sqrt(bx * bx + by * by);
  if (la < JOIN_EPS || lb < JOIN_EPS) return;
  let tx = ax / la + bx / lb;
  let ty = ay / la + by / lb;
  const lt = Math.sqrt(tx * tx + ty * ty);
  if (lt < JOIN_EPS) return;
  tx /= lt;
  ty /= lt;
  a[4] = px - tx * la;
  a[5] = py - ty * la;
  b[2] = px + tx * lb;
  b[3] = py + ty * lb;
}

function fitPieces(poly: Poly, err2: number, override: Float64Array | null): Piece[] {
  const n = poly.n;
  const out: Piece[] = [];
  if (n < 2) return out;
  const xs = poly.xs;
  const ys = poly.ys;

  let t1x: number;
  let t1y: number;
  let t2x: number;
  let t2y: number;
  if (override !== null && override.length >= 4) {
    t1x = override[0];
    t1y = override[1];
    t2x = override[2];
    t2y = override[3];
  } else {
    const tan = new Float64Array(4);
    const third = n > 2;
    endpointTangent(
      xs[0], ys[0], xs[1], ys[1],
      third ? xs[2] : 0, third ? ys[2] : 0, third, tan, 0,
    );
    endpointTangent(
      xs[n - 1], ys[n - 1], xs[n - 2], ys[n - 2],
      third ? xs[n - 3] : 0, third ? ys[n - 3] : 0, third, tan, 2,
    );
    t1x = tan[0];
    t1y = tan[1];
    t2x = tan[2];
    t2y = tan[3];
  }

  const stack: Frame[] = [{ first: 0, last: n - 1, t1x, t1y, t2x, t2y, depth: 0 }];
  const splitOut = new Int32Array(1);

  while (stack.length > 0) {
    const task = stack.pop() as Frame;
    const first = task.first;
    const last = task.last;
    const count = last - first + 1;

    if (count < 2) continue;

    if (count === 2) {
      const dist = distance(xs[first], ys[first], xs[last], ys[last]) / 3;
      out.push({
        first, last, t1x: task.t1x, t1y: task.t1y, t2x: task.t2x, t2y: task.t2y,
        b: Float64Array.of(
          xs[first], ys[first],
          xs[first] + task.t1x * dist, ys[first] + task.t1y * dist,
          xs[last] + task.t2x * dist, ys[last] + task.t2y * dist,
          xs[last], ys[last],
        ),
      });
      continue;
    }

    const u = chordLengthParameterize(xs, ys, first, last);
    let bez = generateBezier(xs, ys, first, last, u, task.t1x, task.t1y, task.t2x, task.t2y);
    let maxErr = computeMaxError(xs, ys, first, last, bez, u, splitOut, true);

    if (maxErr > err2) {
      let previousErr = maxErr;
      for (let i = 0; i < NEWTON_ITERATIONS; i++) {
        reparameterize(xs, ys, first, last, u, bez);
        bez = generateBezier(xs, ys, first, last, u, task.t1x, task.t1y, task.t2x, task.t2y);
        maxErr = computeMaxError(xs, ys, first, last, bez, u, splitOut, true);
        if (maxErr <= err2) break;
        if (maxErr >= previousErr) break;
        previousErr = maxErr;
      }
    }
    if (maxErr <= err2) {
      out.push({ first, last, t1x: task.t1x, t1y: task.t1y, t2x: task.t2x, t2y: task.t2y, b: bez });
      continue;
    }

    if (task.depth >= MAX_DEPTH) {
      for (let i = first; i < last; i++) {
        const ax = xs[i];
        const ay = ys[i];
        const bx = xs[i + 1];
        const by = ys[i + 1];
        let tx = bx - ax;
        let ty = by - ay;
        const tl = Math.sqrt(tx * tx + ty * ty);
        if (tl < DUP_EPS) {
          tx = 1;
          ty = 0;
        } else {
          tx /= tl;
          ty /= tl;
        }
        out.push({
          first: i, last: i + 1, t1x: tx, t1y: ty, t2x: -tx, t2y: -ty,
          b: Float64Array.of(
            ax, ay,
            ax + (bx - ax) / 3, ay + (by - ay) / 3,
            ax + ((bx - ax) * 2) / 3, ay + ((by - ay) * 2) / 3,
            bx, by,
          ),
        });
      }
      continue;
    }

    let split = splitOut[0];
    if (split <= first) split = first + 1;
    if (split >= last) split = last - 1;

    let cx = xs[split - 1] - xs[split + 1];
    let cy = ys[split - 1] - ys[split + 1];
    let clen = Math.sqrt(cx * cx + cy * cy);
    if (clen < DUP_EPS) {
      cx = xs[split] - xs[split - 1];
      cy = ys[split] - ys[split - 1];
      clen = Math.sqrt(cx * cx + cy * cy);
      if (clen < DUP_EPS) {
        cx = 1;
        cy = 0;
        clen = 1;
      }
    }
    cx /= clen;
    cy /= clen;

    stack.push({
      first: split, last, t1x: -cx, t1y: -cy, t2x: task.t2x, t2y: task.t2y, depth: task.depth + 1,
    });
    stack.push({
      first, last: split, t1x: task.t1x, t1y: task.t1y, t2x: cx, t2y: cy, depth: task.depth + 1,
    });
  }
  return out;
}

function mergePieces(poly: Poly, pieces: Piece[], err2: number): void {
  const xs = poly.xs;
  const ys = poly.ys;
  const splitOut = new Int32Array(1);
  let i = 0;
  while (i < pieces.length - 1) {
    const a = pieces[i];
    const c = pieces[i + 1];
    const first = a.first;
    const last = c.last;
    const u = chordLengthParameterize(xs, ys, first, last);
    let bez = generateBezier(xs, ys, first, last, u, a.t1x, a.t1y, c.t2x, c.t2y);
    let maxErr = computeMaxError(xs, ys, first, last, bez, u, splitOut, true);
    if (maxErr > err2) {
      let previousErr = maxErr;
      for (let k = 0; k < NEWTON_ITERATIONS; k++) {
        reparameterize(xs, ys, first, last, u, bez);
        bez = generateBezier(xs, ys, first, last, u, a.t1x, a.t1y, c.t2x, c.t2y);
        maxErr = computeMaxError(xs, ys, first, last, bez, u, splitOut, true);
        if (maxErr <= err2) break;
        if (maxErr >= previousErr) break;
        previousErr = maxErr;
      }
    }
    if (maxErr <= err2) {
      pieces.splice(i, 2, { first, last, t1x: a.t1x, t1y: a.t1y, t2x: c.t2x, t2y: c.t2y, b: bez });
    } else {
      i++;
    }
  }
}

function pushAll(into: CubicSeg[], more: readonly CubicSeg[]): void {
  for (let i = 0; i < more.length; i++) into.push(more[i]);
}

function generateBezier(
  xs: Float64Array,
  ys: Float64Array,
  first: number,
  last: number,
  u: Float64Array,
  t1x: number,
  t1y: number,
  t2x: number,
  t2y: number,
): Float64Array {
  const count = last - first + 1;
  const px0 = xs[first];
  const py0 = ys[first];
  const px3 = xs[last];
  const py3 = ys[last];

  let c00 = 0;
  let c01 = 0;
  let c11 = 0;
  let xr0 = 0;
  let xr1 = 0;

  for (let i = 0; i < count; i++) {
    const ui = u[i];
    const omu = 1 - ui;
    const b0 = omu * omu * omu;
    const b1 = 3 * ui * omu * omu;
    const b2 = 3 * ui * ui * omu;
    const b3 = ui * ui * ui;

    const a0x = t1x * b1;
    const a0y = t1y * b1;
    const a1x = t2x * b2;
    const a1y = t2y * b2;

    c00 += a0x * a0x + a0y * a0y;
    c01 += a0x * a1x + a0y * a1y;
    c11 += a1x * a1x + a1y * a1y;

    const tmpx = xs[first + i] - (px0 * (b0 + b1) + px3 * (b2 + b3));
    const tmpy = ys[first + i] - (py0 * (b0 + b1) + py3 * (b2 + b3));
    xr0 += a0x * tmpx + a0y * tmpy;
    xr1 += a1x * tmpx + a1y * tmpy;
  }

  const det = c00 * c11 - c01 * c01;
  let alphaL: number;
  let alphaR: number;
  if (Math.abs(det) > 1e-12 * (1 + Math.abs(c00 * c11) + Math.abs(c01 * c01))) {
    alphaL = (xr0 * c11 - xr1 * c01) / det;
    alphaR = (c00 * xr1 - c01 * xr0) / det;
  } else {
    alphaL = NaN;
    alphaR = NaN;
  }

  let refLen = distance(px0, py0, px3, py3);
  if (refLen < DUP_EPS) {
    let acc = 0;
    for (let i = first; i < last; i++) acc += distance(xs[i], ys[i], xs[i + 1], ys[i + 1]);
    refLen = acc > DUP_EPS ? acc : 1;
  }

  const minAlpha = 1e-6 * refLen;
  const maxAlpha = MAX_ALPHA_RATIO * refLen;
  if (
    !Number.isFinite(alphaL) ||
    !Number.isFinite(alphaR) ||
    alphaL < minAlpha ||
    alphaR < minAlpha ||
    alphaL > maxAlpha ||
    alphaR > maxAlpha
  ) {
    const d = refLen / 3;
    alphaL = d;
    alphaR = d;
  }

  return Float64Array.of(
    px0, py0,
    px0 + t1x * alphaL, py0 + t1y * alphaL,
    px3 + t2x * alphaR, py3 + t2y * alphaR,
    px3, py3,
  );
}

function chordLengthParameterize(
  xs: Float64Array,
  ys: Float64Array,
  first: number,
  last: number,
): Float64Array {
  const count = last - first + 1;
  const u = new Float64Array(count);
  for (let i = 1; i < count; i++) {
    u[i] = u[i - 1] + distance(xs[first + i - 1], ys[first + i - 1], xs[first + i], ys[first + i]);
  }
  const total = u[count - 1];
  if (total < DUP_EPS) {
    for (let i = 0; i < count; i++) u[i] = i / (count - 1);
  } else {
    for (let i = 1; i < count; i++) u[i] /= total;
    u[count - 1] = 1;
  }
  return u;
}

function endpointTangent(
  x0: number, y0: number,
  x1: number, y1: number,
  x2: number, y2: number,
  hasThird: boolean,
  out: Float64Array,
  offset: number,
): void {
  let cx = x1 - x0;
  let cy = y1 - y0;
  let clen = Math.sqrt(cx * cx + cy * cy);
  if (clen < DUP_EPS) {
    cx = 1;
    cy = 0;
    clen = 1;
  }
  cx /= clen;
  cy /= clen;

  if (hasThird) {
    const hx = (-3 * x0 + 4 * x1 - x2) * 0.5;
    const hy = (-3 * y0 + 4 * y1 - y2) * 0.5;
    const hlen = Math.sqrt(hx * hx + hy * hy);
    if (hlen >= DUP_EPS) {
      const ux = hx / hlen;
      const uy = hy / hlen;
      if (ux * cx + uy * cy > 0) {
        out[offset] = ux;
        out[offset + 1] = uy;
        return;
      }
    }
  }
  out[offset] = cx;
  out[offset + 1] = cy;
}

function reparameterize(
  xs: Float64Array,
  ys: Float64Array,
  first: number,
  last: number,
  u: Float64Array,
  bez: Float64Array,
): void {
  const count = last - first + 1;
  for (let i = 0; i < count; i++) {
    u[i] = newtonStep(bez, xs[first + i], ys[first + i], u[i]);
  }
  u[0] = 0;
  u[count - 1] = 1;
}

function newtonStep(b: Float64Array, px: number, py: number, u: number): number {
  const omu = 1 - u;
  const b0 = omu * omu * omu;
  const b1 = 3 * u * omu * omu;
  const b2 = 3 * u * u * omu;
  const b3 = u * u * u;
  const qx = b[0] * b0 + b[2] * b1 + b[4] * b2 + b[6] * b3;
  const qy = b[1] * b0 + b[3] * b1 + b[5] * b2 + b[7] * b3;

  const d0x = 3 * (b[2] - b[0]);
  const d0y = 3 * (b[3] - b[1]);
  const d1x = 3 * (b[4] - b[2]);
  const d1y = 3 * (b[5] - b[3]);
  const d2x = 3 * (b[6] - b[4]);
  const d2y = 3 * (b[7] - b[5]);
  const e0x = 2 * (d1x - d0x);
  const e0y = 2 * (d1y - d0y);
  const e1x = 2 * (d2x - d1x);
  const e1y = 2 * (d2y - d1y);

  const q1x = d0x * omu * omu + d1x * 2 * u * omu + d2x * u * u;
  const q1y = d0y * omu * omu + d1y * 2 * u * omu + d2y * u * u;
  const q2x = e0x * omu + e1x * u;
  const q2y = e0y * omu + e1y * u;

  const dx = qx - px;
  const dy = qy - py;
  const numerator = dx * q1x + dy * q1y;
  const denominator = q1x * q1x + q1y * q1y + dx * q2x + dy * q2y;
  if (Math.abs(denominator) < 1e-12) return u;
  const next = u - numerator / denominator;
  if (!Number.isFinite(next)) return u;
  return next < 0 ? 0 : next > 1 ? 1 : next;
}

function computeMaxError(
  xs: Float64Array,
  ys: Float64Array,
  first: number,
  last: number,
  b: Float64Array,
  u: Float64Array,
  splitOut: Int32Array,
  between: boolean,
): number {
  let maxDist = 0;
  splitOut[0] = (first + last) >> 1;
  for (let i = first + 1; i < last; i++) {
    const ui = u[i - first];
    const omu = 1 - ui;
    const b0 = omu * omu * omu;
    const b1 = 3 * ui * omu * omu;
    const b2 = 3 * ui * ui * omu;
    const b3 = ui * ui * ui;
    const qx = b[0] * b0 + b[2] * b1 + b[4] * b2 + b[6] * b3;
    const qy = b[1] * b0 + b[3] * b1 + b[5] * b2 + b[7] * b3;
    const dx = qx - xs[i];
    const dy = qy - ys[i];
    const d = dx * dx + dy * dy;
    if (d > maxDist) {
      maxDist = d;
      splitOut[0] = i;
    }
  }
  if (between) {
    for (let i = first; i < last; i++) {
      const um = (u[i - first] + u[i + 1 - first]) * 0.5;
      const omu = 1 - um;
      const b0 = omu * omu * omu;
      const b1 = 3 * um * omu * omu;
      const b2 = 3 * um * um * omu;
      const b3 = um * um * um;
      const qx = b[0] * b0 + b[2] * b1 + b[4] * b2 + b[6] * b3;
      const qy = b[1] * b0 + b[3] * b1 + b[5] * b2 + b[7] * b3;
      const ex = xs[i + 1] - xs[i];
      const ey = ys[i + 1] - ys[i];
      const l2 = ex * ex + ey * ey;
      let t = l2 > 0 ? ((qx - xs[i]) * ex + (qy - ys[i]) * ey) / l2 : 0;
      if (t < 0) t = 0;
      if (t > 1) t = 1;
      const dx = qx - (xs[i] + ex * t);
      const dy = qy - (ys[i] + ey * t);
      const d = dx * dx + dy * dy;
      if (d > maxDist) {
        maxDist = d;
        splitOut[0] = i + 1 < last ? i + 1 : i;
      }
    }
  }
  return maxDist;
}

function emit(
  out: CubicSeg[],
  c1x: number, c1y: number,
  c2x: number, c2y: number,
  ex: number, ey: number,
): void {
  out.push(
    VecSeg.cubic(
      { x: Math.fround(c1x), y: Math.fround(c1y) },
      { x: Math.fround(c2x), y: Math.fround(c2y) },
      { x: Math.fround(ex), y: Math.fround(ey) },
    ),
  );
}

function distance(ax: number, ay: number, bx: number, by: number): number {
  const dx = bx - ax;
  const dy = by - ay;
  return Math.sqrt(dx * dx + dy * dy);
}

function toPoly(points: readonly VecPoint[]): Poly {
  const cap = points.length;
  const xs = new Float64Array(cap > 0 ? cap : 1);
  const ys = new Float64Array(cap > 0 ? cap : 1);
  let m = 0;
  for (let i = 0; i < cap; i++) {
    const p = points[i];
    const x = p.x;
    const y = p.y;
    if (!Number.isFinite(x) || !Number.isFinite(y)) continue;
    if (m > 0 && Math.abs(x - xs[m - 1]) <= DUP_EPS && Math.abs(y - ys[m - 1]) <= DUP_EPS) continue;
    xs[m] = x;
    ys[m] = y;
    m++;
  }
  return { xs, ys, n: m };
}

function confirmCorners(
  corners: Int32Array,
  clean: readonly VecPoint[],
  dense: readonly VecPoint[],
  widths: Float64Array,
  closed: boolean,
  thresholdDegrees: number,
): Int32Array {
  const m = dense.length;
  if (corners.length === 0 || m < 3) return corners;
  const cosT = Math.cos((Math.fround(thresholdDegrees) * Math.PI) / 180);
  const out: number[] = [];
  let from = 0;
  for (let k = 0; k < corners.length; k++) {
    const c = corners[k];
    const p = clean[c];
    let at = -1;
    for (let s = from; s < m; s++) {
      if (dense[s].x === p.x && dense[s].y === p.y) {
        at = s;
        break;
      }
    }
    if (at < 0) {
      out.push(c);
      continue;
    }
    from = at;
    const arm = Math.max(MIN_WINDOW, Math.floor(WINDOW_PER_WIDTH * widths[c] + 0.5));
    const a = armEnd(dense, at, -1, arm, closed);
    const b = armEnd(dense, at, 1, arm, closed);
    const ax = a[0] - p.x;
    const ay = a[1] - p.y;
    const bx = b[0] - p.x;
    const by = b[1] - p.y;
    const la = Math.sqrt(ax * ax + ay * ay);
    const lb = Math.sqrt(bx * bx + by * by);
    if (la < 1e-9 || lb < 1e-9 || (ax * bx + ay * by) / (la * lb) > cosT) out.push(c);
  }
  return Int32Array.from(out);
}

function armEnd(dense: readonly VecPoint[], at: number, dir: number, length: number, closed: boolean): number[] {
  const m = dense.length;
  let acc = 0;
  let i = at;
  for (let step = 0; step < m - 1; step++) {
    let next = i + dir;
    if (closed) next = (next + m) % m;
    else if (next < 0 || next >= m) break;
    const ax = dense[i].x;
    const ay = dense[i].y;
    const dx = dense[next].x - ax;
    const dy = dense[next].y - ay;
    const seg = Math.sqrt(dx * dx + dy * dy);
    if (acc + seg >= length) {
      const t = seg > 0 ? (length - acc) / seg : 0;
      return [ax + dx * t, ay + dy * t];
    }
    acc += seg;
    i = next;
  }
  return [dense[i].x, dense[i].y];
}

function dedupe(points: readonly VecPoint[], closed: boolean): VecPoint[] {
  const out: VecPoint[] = [];
  for (let i = 0; i < points.length; i++) {
    const p = points[i];
    if (!Number.isFinite(p.x) || !Number.isFinite(p.y)) continue;
    if (out.length > 0) {
      const q = out[out.length - 1];
      if (Math.abs(p.x - q.x) <= 1e-6 && Math.abs(p.y - q.y) <= 1e-6) continue;
    }
    out.push(p);
  }
  if (closed && out.length > 1) {
    const a = out[0];
    const b = out[out.length - 1];
    if (Math.abs(a.x - b.x) <= 1e-6 && Math.abs(a.y - b.y) <= 1e-6) out.pop();
  }
  return out;
}

function normaliseCorners(corners: Int32Array, n: number, closed: boolean): number[] {
  const out: number[] = [];
  if (corners.length === 0) return out;
  const sorted = Array.from(corners).sort((a, b) => a - b);
  const lo = closed ? 0 : 1;
  const hi = closed ? n - 1 : n - 2;
  for (let i = 0; i < sorted.length; i++) {
    const c = sorted[i];
    if (c < lo || c > hi) continue;
    if (out.length > 0 && out[out.length - 1] === c) continue;
    out.push(c);
  }
  return out;
}

function seamTangent(pts: readonly VecPoint[]): Float64Array {
  const n = pts.length;
  let ax = pts[0].x - pts[n - 1].x;
  let ay = pts[0].y - pts[n - 1].y;
  let la = Math.sqrt(ax * ax + ay * ay);
  if (la < DUP_EPS) {
    ax = 1;
    ay = 0;
    la = 1;
  }
  let bx = pts[1].x - pts[0].x;
  let by = pts[1].y - pts[0].y;
  let lb = Math.sqrt(bx * bx + by * by);
  if (lb < DUP_EPS) {
    bx = 1;
    by = 0;
    lb = 1;
  }
  let tx = ax / la + bx / lb;
  let ty = ay / la + by / lb;
  let lt = Math.sqrt(tx * tx + ty * ty);
  if (lt < DUP_EPS) {
    tx = bx / lb;
    ty = by / lb;
    lt = 1;
  }
  return Float64Array.of(tx / lt, ty / lt);
}
