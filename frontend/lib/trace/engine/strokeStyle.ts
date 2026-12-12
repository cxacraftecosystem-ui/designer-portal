import {
  DEFAULT_FLATTEN_TOLERANCE,
  LineCap,
  LineJoin,
  VecPath,
  VecPoint,
  VecSeg,
} from './path';
import { fitPath } from './bezierFit';
import { douglasPeucker } from './simplify';

const ARC_STEP = 0.3;

const DOT_SEGMENTS = 16;

const RIBBON_MITER_LIMIT = 2;

function polygonToPath(pts: readonly VecPoint[], id: string): VecPath {
  if (pts.length === 0) return new VecPath({ x: 0, y: 0 }, [], true, id);
  const segs = [];
  for (let i = 1; i < pts.length; i++) segs.push(VecSeg.line(pts[i]));
  return new VecPath(pts[0], segs, true, id);
}

function dot(centre: VecPoint, hw: number, cap: LineCap, id: string): VecPath {
  if (cap === LineCap.BUTT) return new VecPath(centre, [], true, id);
  const pts: VecPoint[] = [];
  if (cap === LineCap.SQUARE) {
    pts.push({ x: centre.x - hw, y: centre.y - hw });
    pts.push({ x: centre.x + hw, y: centre.y - hw });
    pts.push({ x: centre.x + hw, y: centre.y + hw });
    pts.push({ x: centre.x - hw, y: centre.y + hw });
  } else {
    for (let i = 0; i < DOT_SEGMENTS; i++) {
      const a = (i / DOT_SEGMENTS) * Math.PI * 2;
      pts.push({ x: centre.x + hw * Math.cos(a), y: centre.y + hw * Math.sin(a) });
    }
  }
  return polygonToPath(pts, id);
}

function pushArc(
  out: VecPoint[],
  c: VecPoint,
  r: number,
  a0: number,
  delta: number,
): void {
  const steps = Math.max(1, Math.ceil(Math.abs(delta) / ARC_STEP));
  for (let i = 1; i < steps; i++) {
    const a = a0 + (delta * i) / steps;
    out.push({ x: c.x + r * Math.cos(a), y: c.y + r * Math.sin(a) });
  }
}

const OUTLINE_EPS = 1e-6;

const OUTLINE_MAX_ARC_STEPS = 64;

function outlineEmpty(path: VecPath): VecPath {
  return new VecPath(path.start, [], true, path.id);
}

function cleanOutline(points: readonly VecPoint[]): VecPoint[] {
  const out: VecPoint[] = [];
  for (const p of points) {
    if (!Number.isFinite(p.x) || !Number.isFinite(p.y)) continue;
    if (out.length > 0) {
      const q = out[out.length - 1];
      if (Math.abs(p.x - q.x) <= OUTLINE_EPS && Math.abs(p.y - q.y) <= OUTLINE_EPS) continue;
    }
    out.push(p);
  }
  if (out.length > 1) {
    const a = out[0];
    const b = out[out.length - 1];
    if (Math.abs(a.x - b.x) <= OUTLINE_EPS && Math.abs(a.y - b.y) <= OUTLINE_EPS) out.pop();
  }
  return out;
}

function outlinePolygon(points: readonly VecPoint[], path: VecPath): VecPath {
  const clean = cleanOutline(points);
  if (clean.length < 3) return outlineEmpty(path);
  return polygonToPath(clean, path.id);
}

function signedArea(points: readonly VecPoint[]): number {
  let area = 0;
  for (let i = 0, j = points.length - 1; i < points.length; j = i++) {
    area += points[j].x * points[i].y - points[i].x * points[j].y;
  }
  return area * 0.5;
}

function sagArc(
  out: VecPoint[],
  cx: number,
  cy: number,
  r: number,
  a1: number,
  delta: number,
  err: number,
): void {
  if (Math.abs(delta) < 1e-6 || r <= 0) return;
  let sag = err / r;
  if (sag < 1e-4) sag = 1e-4;
  if (sag > 0.5) sag = 0.5;
  const maxStep = 2 * Math.acos(1 - sag);
  let steps = Math.ceil(Math.abs(delta) / maxStep);
  if (steps < 1) steps = 1;
  if (steps > OUTLINE_MAX_ARC_STEPS) steps = OUTLINE_MAX_ARC_STEPS;
  for (let i = 1; i < steps; i++) {
    const a = a1 + (delta * i) / steps;
    out.push({ x: cx + r * Math.cos(a), y: cy + r * Math.sin(a) });
  }
}

function outlineJoin(
  out: VecPoint[],
  v: VecPoint,
  half: number,
  prev: number,
  next: number,
  dx: Float64Array,
  dy: Float64Array,
  join: LineJoin,
  miterLimit: number,
  err: number,
): void {
  const cross = dx[prev] * dy[next] - dy[prev] * dx[next];
  if (cross > 0) return;
  const nPrevX = -dy[prev];
  const nPrevY = dx[prev];
  const nNextX = -dy[next];
  const nNextY = dx[next];
  if (join === LineJoin.MITER) {
    const s = (1 + (dx[prev] * dx[next] + dy[prev] * dy[next])) * 0.5;
    if (s <= 1e-12) return;
    const ratio = 1 / Math.sqrt(s);
    if (!Number.isFinite(ratio) || ratio > miterLimit) return;
    let mx = nPrevX + nNextX;
    let my = nPrevY + nNextY;
    const ml = Math.sqrt(mx * mx + my * my);
    if (ml < OUTLINE_EPS) return;
    mx /= ml;
    my /= ml;
    out.push({ x: v.x + mx * half * ratio, y: v.y + my * half * ratio });
  } else if (join === LineJoin.ROUND) {
    const a1 = Math.atan2(nPrevY, nPrevX);
    const a2 = Math.atan2(nNextY, nNextX);
    let delta = a2 - a1;
    while (delta > Math.PI) delta -= 2 * Math.PI;
    while (delta < -Math.PI) delta += 2 * Math.PI;
    sagArc(out, v.x, v.y, half, a1, delta, err);
  }
}

function outlineSide(
  pts: readonly VecPoint[],
  half: number,
  join: LineJoin,
  miterLimit: number,
  err: number,
  ring: boolean,
): VecPoint[] {
  const n = pts.length;
  const segCount = ring ? n : n - 1;
  const out: VecPoint[] = [];
  if (segCount < 1) return out;
  const dx = new Float64Array(segCount);
  const dy = new Float64Array(segCount);
  for (let i = 0; i < segCount; i++) {
    const a = pts[i];
    const b = pts[(i + 1) % n];
    let ex = b.x - a.x;
    let ey = b.y - a.y;
    const len = Math.sqrt(ex * ex + ey * ey);
    if (len < OUTLINE_EPS) {
      ex = 1;
      ey = 0;
    } else {
      ex /= len;
      ey /= len;
    }
    dx[i] = ex;
    dy[i] = ey;
  }
  for (let i = 0; i < segCount; i++) {
    const a = pts[i];
    const b = pts[(i + 1) % n];
    const nx = -dy[i];
    const ny = dx[i];
    out.push({ x: a.x + nx * half, y: a.y + ny * half });
    out.push({ x: b.x + nx * half, y: b.y + ny * half });
    if (ring || i < segCount - 1) {
      outlineJoin(out, b, half, i, (i + 1) % segCount, dx, dy, join, miterLimit, err);
    }
  }
  return out;
}

function outlineCap(
  out: VecPoint[],
  tip: VecPoint,
  prev: VecPoint,
  half: number,
  cap: LineCap,
  err: number,
  fallbackX: number,
): void {
  let dx = tip.x - prev.x;
  let dy = tip.y - prev.y;
  let len = Math.sqrt(dx * dx + dy * dy);
  if (len < OUTLINE_EPS) {
    dx = fallbackX;
    dy = 0;
    len = 1;
  }
  const ux = dx / len;
  const uy = dy / len;
  const nx = -uy;
  const ny = ux;
  if (cap === LineCap.SQUARE) {
    out.push({ x: tip.x + nx * half + ux * half, y: tip.y + ny * half + uy * half });
    out.push({ x: tip.x - nx * half + ux * half, y: tip.y - ny * half + uy * half });
  } else if (cap === LineCap.ROUND) {
    sagArc(out, tip.x, tip.y, half, Math.atan2(ny, nx), -Math.PI, err);
  }
}

function outlineDot(c: VecPoint, half: number, cap: LineCap, err: number, path: VecPath): VecPath {
  if (cap === LineCap.ROUND) {
    const pts: VecPoint[] = [{ x: c.x + half, y: c.y }];
    sagArc(pts, c.x, c.y, half, 0, 2 * Math.PI, err);
    return outlinePolygon(pts, path);
  }
  if (cap === LineCap.SQUARE) {
    return outlinePolygon(
      [
        { x: c.x - half, y: c.y - half },
        { x: c.x + half, y: c.y - half },
        { x: c.x + half, y: c.y + half },
        { x: c.x - half, y: c.y + half },
      ],
      path,
    );
  }
  return outlineEmpty(path);
}

export function outlineStroke(
  path: VecPath,
  width: number,
  cap: LineCap,
  join: LineJoin,
  miterLimit = 4,
  flatten = DEFAULT_FLATTEN_TOLERANCE,
): VecPath {
  const err = flatten > 1e-4 && Number.isFinite(flatten) ? flatten : DEFAULT_FLATTEN_TOLERANCE;
  const half = width * 0.5;
  if (!Number.isFinite(half) || half <= 0) return outlineEmpty(path);
  const pts = cleanOutline(path.flatten(err));
  if (pts.length < 2) return outlineDot(pts.length === 0 ? path.start : pts[0], half, cap, err, path);
  const limit = Number.isFinite(miterLimit) && miterLimit >= 1 ? miterLimit : 1;
  const reversed = pts.slice().reverse();

  if (path.closed && pts.length >= 3) {
    const a = outlineSide(pts, half, join, limit, err, true);
    const b = outlineSide(reversed, half, join, limit, err, true);
    if (a.length < 3 || b.length < 3) return outlineEmpty(path);
    const aOuter = Math.abs(signedArea(a)) >= Math.abs(signedArea(b));
    const outer = aOuter ? a : b;
    const inner = aOuter ? b : a;
    const ring: VecPoint[] = [];
    for (const p of outer) ring.push(p);
    ring.push(outer[0]);
    for (const p of inner) ring.push(p);
    ring.push(inner[0]);
    return outlinePolygon(ring, path);
  }

  const n = pts.length;
  const left = outlineSide(pts, half, join, limit, err, false);
  const right = outlineSide(reversed, half, join, limit, err, false);
  if (left.length === 0 || right.length === 0) return outlineEmpty(path);
  const out: VecPoint[] = [];
  for (const p of left) out.push(p);
  outlineCap(out, pts[n - 1], pts[n - 2], half, cap, err, 1);
  for (const p of right) out.push(p);
  outlineCap(out, pts[0], pts[1], half, cap, err, -1);
  return outlinePolygon(out, path);
}

export function variableWidthOutline(
  path: VecPath,
  widths: Float32Array,
  cap: LineCap,
): VecPath {
  const { pts, hw } = sampleRibbon(path, widths);
  const n = pts.length;
  if (n < 2 || widths.length === 0) {
    return dot(n > 0 ? pts[0] : path.start, n > 0 ? hw[0] : 0, cap, path.id);
  }
  const ring = path.closed && n >= 3;
  const left: VecPoint[] = new Array<VecPoint>(n);
  const right: VecPoint[] = new Array<VecPoint>(n);
  let px = 1;
  let py = 0;
  for (let i = 0; i < n; i++) {
    const hasPrev = ring || i > 0;
    const hasNext = ring || i < n - 1;
    let ax = 0;
    let ay = 0;
    let bx = 0;
    let by = 0;
    if (hasPrev) {
      const p = pts[(i - 1 + n) % n];
      const ex = pts[i].x - p.x;
      const ey = pts[i].y - p.y;
      const l = Math.sqrt(ex * ex + ey * ey);
      if (l > 0) {
        ax = -(pts[i].y - p.y) / l;
        ay = (pts[i].x - p.x) / l;
      }
    }
    if (hasNext) {
      const q = pts[(i + 1) % n];
      const ex = q.x - pts[i].x;
      const ey = q.y - pts[i].y;
      const l = Math.sqrt(ex * ex + ey * ey);
      if (l > 0) {
        bx = -(q.y - pts[i].y) / l;
        by = (q.x - pts[i].x) / l;
      }
    }
    const sx = ax + bx;
    const sy = ay + by;
    const l = Math.sqrt(sx * sx + sy * sy);
    let scale = 1;
    if (l > 1e-9) {
      px = sx / l;
      py = sy / l;
      if (hasPrev && hasNext) {
        const c = px * bx + py * by;
        scale = c > 1 / RIBBON_MITER_LIMIT ? 1 / c : RIBBON_MITER_LIMIT;
      }
    } else if (hasPrev && (ax !== 0 || ay !== 0)) {
      px = ax;
      py = ay;
    }
    const r = hw[i] * scale;
    left[i] = { x: pts[i].x + px * r, y: pts[i].y + py * r };
    right[i] = { x: pts[i].x - px * r, y: pts[i].y - py * r };
  }
  const out: VecPoint[] = [];
  if (ring) {
    for (let i = 0; i < n; i++) out.push(left[i]);
    out.push(left[0], right[0]);
    for (let i = n - 1; i >= 0; i--) out.push(right[i]);
    return polygonToPath(out, path.id);
  }
  for (let i = 0; i < n; i++) out.push(left[i]);
  appendVariableCap(out, pts, hw, cap, false, left, right);
  for (let i = n - 1; i >= 0; i--) out.push(right[i]);
  appendVariableCap(out, pts, hw, cap, true, left, right);
  return polygonToPath(out, path.id);
}

function sampleRibbon(
  path: VecPath,
  widths: Float32Array,
): { pts: VecPoint[]; hw: number[] } {
  const pts: VecPoint[] = [path.start];
  const at: number[] = [0];
  let from = path.start;
  for (let k = 0; k < path.segments.length; k++) {
    const seg = path.segments[k];
    const flat = new VecPath(from, [seg]).flatten();
    const m = flat.length - 1;
    for (let j = 1; j <= m; j++) {
      const p = flat[j];
      const q = pts[pts.length - 1];
      if (p.x === q.x && p.y === q.y) continue;
      pts.push(p);
      at.push(k + j / m);
    }
    from = seg.to;
  }
  if (path.closed && pts.length > 1) {
    const a = pts[0];
    const b = pts[pts.length - 1];
    if (a.x === b.x && a.y === b.y) {
      pts.pop();
      at.pop();
    }
  }
  const hw = new Array<number>(pts.length);
  for (let i = 0; i < pts.length; i++) hw[i] = widthAt(widths, at[i]) / 2;
  return { pts, hw };
}

function widthAt(widths: Float32Array, u: number): number {
  const last = widths.length - 1;
  if (last < 0) return 0;
  const i0 = Math.min(last, Math.floor(u));
  const i1 = Math.min(last, i0 + 1);
  const w = widths[i0] + (widths[i1] - widths[i0]) * (u - i0);
  return w > 0 ? w : 0;
}

function appendVariableCap(
  out: VecPoint[],
  pts: readonly VecPoint[],
  hw: readonly number[],
  cap: LineCap,
  atStart: boolean,
  left: readonly VecPoint[],
  right: readonly VecPoint[],
): void {
  if (cap === LineCap.BUTT) return;
  const n = pts.length;
  const i = atStart ? 0 : n - 1;
  const r = hw[i];
  if (!(r > 0)) return;
  const k = atStart ? 0 : n - 2;
  let dx = pts[k + 1].x - pts[k].x;
  let dy = pts[k + 1].y - pts[k].y;
  const len = Math.sqrt(dx * dx + dy * dy);
  if (len === 0) return;
  dx /= len;
  dy /= len;
  const ox = atStart ? -dx : dx;
  const oy = atStart ? -dy : dy;
  const from = atStart ? right[0] : left[n - 1];
  const to = atStart ? left[0] : right[n - 1];
  if (cap === LineCap.SQUARE) {
    out.push({ x: from.x + ox * r, y: from.y + oy * r });
    out.push({ x: to.x + ox * r, y: to.y + oy * r });
    return;
  }
  const a0 = Math.atan2(from.y - pts[i].y, from.x - pts[i].x);
  pushArc(out, pts[i], r, a0, -Math.PI);
}

const GAUSS5 = [1, 4, 6, 4, 1];

const PEN_STEP = 1;

const PEN_ARC_MIN = 1e-6;

const PEN_DUP_SQ = 1e-12;

const PEN_LOOP_AREA = 4;

const PEN_MIN_SPLIT = 8;

const PEN_CAP_REACH = 1;

const PEN_LINE_TOLERANCE = 0.25;

const PEN_FLAT_STEPS = 16;

const PEN_FLAT_DUP = 1e-9;

export function smoothWidths(widths: Float32Array, closed = false): Float32Array {
  const n = widths.length;
  const out = new Float32Array(n);
  for (let i = 0; i < n; i++) {
    let acc = 0;
    for (let k = -2; k <= 2; k++) {
      let j = i + k;
      if (closed) j = ((j % n) + n) % n;
      else j = j < 0 ? 0 : j > n - 1 ? n - 1 : j;
      acc += GAUSS5[k + 2] * widths[j];
    }
    out[i] = acc / 16;
  }
  return out;
}

export function penOutline(
  path: VecPath,
  widthAt: (x: number, y: number) => number,
  widthScale: number,
  minWidth: number,
  maxWidth: number,
  cornerThresholdDegrees: number,
): VecPath[] {
  const xs: number[] = [];
  const ys: number[] = [];
  let cx = path.start.x;
  let cy = path.start.y;
  xs.push(cx);
  ys.push(cy);
  for (const seg of path.segments) {
    if (seg.kind === 'line') {
      const m = penSteps(span(cx, cy, seg.to.x, seg.to.y));
      for (let j = 1; j <= m; j++) {
        const t = j / m;
        penSample(xs, ys, cx + (seg.to.x - cx) * t, cy + (seg.to.y - cy) * t);
      }
    } else if (seg.kind === 'quad') {
      const m = penSteps(span(cx, cy, seg.c.x, seg.c.y) + span(seg.c.x, seg.c.y, seg.to.x, seg.to.y));
      for (let j = 1; j <= m; j++) {
        const t = j / m;
        const mt = 1 - t;
        penSample(
          xs, ys,
          mt * mt * cx + 2 * mt * t * seg.c.x + t * t * seg.to.x,
          mt * mt * cy + 2 * mt * t * seg.c.y + t * t * seg.to.y,
        );
      }
    } else {
      const m = penSteps(
        span(cx, cy, seg.c1.x, seg.c1.y) +
          span(seg.c1.x, seg.c1.y, seg.c2.x, seg.c2.y) +
          span(seg.c2.x, seg.c2.y, seg.to.x, seg.to.y),
      );
      for (let j = 1; j <= m; j++) {
        const t = j / m;
        const mt = 1 - t;
        penSample(
          xs, ys,
          mt * mt * mt * cx + 3 * mt * mt * t * seg.c1.x + 3 * mt * t * t * seg.c2.x + t * t * t * seg.to.x,
          mt * mt * mt * cy + 3 * mt * mt * t * seg.c1.y + 3 * mt * t * t * seg.c2.y + t * t * t * seg.to.y,
        );
      }
    }
    cx = seg.to.x;
    cy = seg.to.y;
  }
  const ring = path.closed;
  if (ring && xs.length > 1) {
    const dx = xs[xs.length - 1] - xs[0];
    const dy = ys[ys.length - 1] - ys[0];
    if (dx * dx + dy * dy < PEN_DUP_SQ) {
      xs.pop();
      ys.pop();
    }
  }
  const n = xs.length;
  if (n < 2 || (ring && n < 3)) return [];

  const scale = Math.fround(widthScale);
  const lo = Math.fround(minWidth);
  const hi = Math.fround(maxWidth);
  const raw = new Float32Array(n);
  for (let i = 0; i < n; i++) {
    let w = widthAt(xs[i], ys[i]) * scale;
    if (!(w >= lo)) w = lo;
    if (w > hi) w = hi;
    raw[i] = w;
  }
  const widths = smoothWidths(raw, ring);

  const nx = new Float64Array(n);
  const ny = new Float64Array(n);
  let ux = 0;
  let uy = 1;
  for (let i = 0; i < n; i++) {
    const prev = ring ? (i - 1 + n) % n : i > 0 ? i - 1 : 0;
    const next = ring ? (i + 1) % n : i < n - 1 ? i + 1 : n - 1;
    const tx = xs[next] - xs[prev];
    const ty = ys[next] - ys[prev];
    const tl = Math.sqrt(tx * tx + ty * ty);
    if (tl >= PEN_ARC_MIN) {
      ux = -ty / tl;
      uy = tx / tl;
    }
    nx[i] = ux;
    ny[i] = uy;
  }

  let sum = 0;
  let widest = 0;
  for (let i = 0; i < n; i++) {
    sum += widths[i];
    if (widths[i] > widest) widest = widths[i];
  }
  const mean = sum / n;
  const meanAt = (): number => mean;
  const limit = PEN_LOOP_AREA * widest * widest;

  if (ring) {
    const left: VecPoint[] = [];
    const inner: VecPoint[] = [];
    for (let i = 0; i < n; i++) left.push(penSide(xs, ys, nx, ny, widths, i, 1));
    for (let i = n - 1; i >= 0; i--) inner.push(penSide(xs, ys, nx, ny, widths, i, -1));
    const a = untangle(left, limit);
    const b = untangle(inner, limit);
    if (a !== null && b !== null) {
      return [penRing(a, cornerThresholdDegrees, meanAt, path.id), penRing(b, cornerThresholdDegrees, meanAt, path.id)];
    }
    xs.push(xs[0]);
    ys.push(ys[0]);
    const wide = new Float32Array(n + 1);
    wide.set(widths);
    wide[n] = widths[0];
    const ex = Float64Array.from([...nx, nx[0]]);
    const ey = Float64Array.from([...ny, ny[0]]);
    const half = n >> 1;
    const rings: VecPoint[][] = [];
    openOutlines(xs, ys, ex, ey, wide, 0, half, limit, rings);
    openOutlines(xs, ys, ex, ey, wide, half, n, limit, rings);
    return rings.map((r) => penRing(r, cornerThresholdDegrees, meanAt, path.id));
  }

  const rings: VecPoint[][] = [];
  openOutlines(xs, ys, nx, ny, widths, 0, n - 1, limit, rings);
  return rings.map((r) => penRing(r, cornerThresholdDegrees, meanAt, path.id));
}

function penSide(
  xs: readonly number[],
  ys: readonly number[],
  nx: Float64Array,
  ny: Float64Array,
  widths: Float32Array,
  i: number,
  side: number,
): VecPoint {
  const h = (side * widths[i]) / 2;
  return { x: Math.fround(xs[i] + nx[i] * h), y: Math.fround(ys[i] + ny[i] * h) };
}

function capNormal(xs: readonly number[], ys: readonly number[], end: number, toward: number, stop: number, reach: number): number[] | null {
  const r2 = reach * reach;
  let j = end;
  while (j !== stop) {
    j += toward;
    const dx = xs[j] - xs[end];
    const dy = ys[j] - ys[end];
    if (dx * dx + dy * dy >= r2) break;
  }
  const tx = (xs[end] - xs[j]) * -toward;
  const ty = (ys[end] - ys[j]) * -toward;
  const tl = Math.sqrt(tx * tx + ty * ty);
  if (tl < PEN_ARC_MIN) return null;
  return [-ty / tl, tx / tl];
}

function openRing(
  xs: readonly number[],
  ys: readonly number[],
  nx: Float64Array,
  ny: Float64Array,
  widths: Float32Array,
  lo: number,
  hi: number,
): VecPoint[] {
  const head = capNormal(xs, ys, lo, 1, hi, Math.max(PEN_CAP_REACH, widths[lo]));
  const tail = capNormal(xs, ys, hi, -1, lo, Math.max(PEN_CAP_REACH, widths[hi]));
  const hx = head === null ? nx[lo] : head[0];
  const hy = head === null ? ny[lo] : head[1];
  const tx = tail === null ? nx[hi] : tail[0];
  const ty = tail === null ? ny[hi] : tail[1];
  const out: VecPoint[] = [];
  for (let i = lo; i <= hi; i++) {
    const h = widths[i] / 2;
    const ux = i === lo ? hx : i === hi ? tx : nx[i];
    const uy = i === lo ? hy : i === hi ? ty : ny[i];
    out.push({ x: Math.fround(xs[i] + ux * h), y: Math.fround(ys[i] + uy * h) });
  }
  penCap(out, xs[hi], ys[hi], tx, ty, ty, -tx, widths[hi] / 2);
  for (let i = hi; i >= lo; i--) {
    const h = widths[i] / 2;
    const ux = i === lo ? hx : i === hi ? tx : nx[i];
    const uy = i === lo ? hy : i === hi ? ty : ny[i];
    out.push({ x: Math.fround(xs[i] - ux * h), y: Math.fround(ys[i] - uy * h) });
  }
  penCap(out, xs[lo], ys[lo], -hx, -hy, -hy, hx, widths[lo] / 2);
  return out;
}

function openOutlines(
  xs: readonly number[],
  ys: readonly number[],
  nx: Float64Array,
  ny: Float64Array,
  widths: Float32Array,
  lo: number,
  hi: number,
  limit: number,
  out: VecPoint[][],
): void {
  const small = hi - lo < PEN_MIN_SPLIT;
  const simple = untangle(openRing(xs, ys, nx, ny, widths, lo, hi), small ? Number.POSITIVE_INFINITY : limit);
  if (simple !== null) {
    if (simple.length >= 3) out.push(simple);
    return;
  }
  const mid = (lo + hi) >> 1;
  openOutlines(xs, ys, nx, ny, widths, lo, mid, limit, out);
  openOutlines(xs, ys, nx, ny, widths, mid, hi, limit, out);
}

function cross3(ax: number, ay: number, bx: number, by: number, cx: number, cy: number): number {
  return (bx - ax) * (cy - ay) - (by - ay) * (cx - ax);
}

export function firstCrossing(ring: readonly VecPoint[], from: number): number[] | null {
  const m = ring.length;
  for (let i = from; i < m; i++) {
    const a = ring[i];
    const b = ring[(i + 1) % m];
    const minX = Math.min(a.x, b.x);
    const maxX = Math.max(a.x, b.x);
    const minY = Math.min(a.y, b.y);
    const maxY = Math.max(a.y, b.y);
    const last = i === 0 ? m - 2 : m - 1;
    for (let j = i + 2; j <= last; j++) {
      const c = ring[j];
      const d = ring[(j + 1) % m];
      if (Math.max(c.x, d.x) < minX || Math.min(c.x, d.x) > maxX) continue;
      if (Math.max(c.y, d.y) < minY || Math.min(c.y, d.y) > maxY) continue;
      const d1 = cross3(a.x, a.y, b.x, b.y, c.x, c.y);
      const d2 = cross3(a.x, a.y, b.x, b.y, d.x, d.y);
      if (!((d1 > 0 && d2 < 0) || (d1 < 0 && d2 > 0))) continue;
      const d3 = cross3(c.x, c.y, d.x, d.y, a.x, a.y);
      const d4 = cross3(c.x, c.y, d.x, d.y, b.x, b.y);
      if (!((d3 > 0 && d4 < 0) || (d3 < 0 && d4 > 0))) continue;
      const t = d3 / (d3 - d4);
      return [i, j, a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t];
    }
  }
  return null;
}

function loopArea(x: number, y: number, pts: readonly VecPoint[]): number {
  let s = 0;
  let px = x;
  let py = y;
  for (let k = 0; k < pts.length; k++) {
    s += px * pts[k].y - pts[k].x * py;
    px = pts[k].x;
    py = pts[k].y;
  }
  s += px * y - x * py;
  return Math.abs(s) / 2;
}

export function untangle(points: VecPoint[], limit: number): VecPoint[] | null {
  let ring = points;
  let from = 0;
  for (;;) {
    if (ring.length < 4) return ring;
    const hit = firstCrossing(ring, from);
    if (hit === null) return ring;
    const i = hit[0];
    const j = hit[1];
    const cut: VecPoint = { x: Math.fround(hit[2]), y: Math.fround(hit[3]) };
    const inner = ring.slice(i + 1, j + 1);
    const outer = ring.slice(j + 1).concat(ring.slice(0, i + 1));
    const areaIn = loopArea(cut.x, cut.y, inner);
    const areaOut = loopArea(cut.x, cut.y, outer);
    if (areaIn <= areaOut) {
      if (areaIn > limit) return null;
      ring = ring.slice(0, i + 1).concat([cut], ring.slice(j + 1));
      from = i;
    } else {
      if (areaOut > limit) return null;
      ring = [cut].concat(inner);
      from = 0;
    }
  }
}

function penRing(
  points: readonly VecPoint[],
  cornerThresholdDegrees: number,
  widthAt: (x: number, y: number) => number,
  id: string,
): VecPath {
  const fitted = fitPath(points, 0, true, cornerThresholdDegrees, widthAt, false);
  if (firstCrossing(flattenRing(fitted), 0) === null) return new VecPath(fitted.start, fitted.segments, true, id);
  let lines: readonly VecPoint[] = douglasPeucker(points, PEN_LINE_TOLERANCE);
  if (lines.length < 3 || firstCrossing(lines, 0) !== null) lines = points;
  const segs: VecSeg[] = [];
  for (let i = 1; i < lines.length; i++) segs.push(VecSeg.line(lines[i]));
  segs.push(VecSeg.line(lines[0]));
  return new VecPath(lines[0], segs, true, id);
}

export function flattenRing(path: VecPath): VecPoint[] {
  const out: VecPoint[] = [path.start];
  let cx = path.start.x;
  let cy = path.start.y;
  const push = (x: number, y: number): void => {
    const last = out[out.length - 1];
    const fx = Math.fround(x);
    const fy = Math.fround(y);
    if (Math.abs(last.x - fx) <= PEN_FLAT_DUP && Math.abs(last.y - fy) <= PEN_FLAT_DUP) return;
    out.push({ x: fx, y: fy });
  };
  for (const s of path.segments) {
    for (let k = 1; k <= PEN_FLAT_STEPS; k++) {
      const t = k / PEN_FLAT_STEPS;
      const u = 1 - t;
      if (s.kind === 'line') push(cx + (s.to.x - cx) * t, cy + (s.to.y - cy) * t);
      else if (s.kind === 'cubic')
        push(
          u * u * u * cx + 3 * u * u * t * s.c1.x + 3 * u * t * t * s.c2.x + t * t * t * s.to.x,
          u * u * u * cy + 3 * u * u * t * s.c1.y + 3 * u * t * t * s.c2.y + t * t * t * s.to.y,
        );
      else push(u * u * cx + 2 * u * t * s.c.x + t * t * s.to.x, u * u * cy + 2 * u * t * s.c.y + t * t * s.to.y);
    }
    cx = s.to.x;
    cy = s.to.y;
  }
  if (out.length > 1) {
    const a = out[0];
    const b = out[out.length - 1];
    if (Math.abs(a.x - b.x) <= PEN_FLAT_DUP && Math.abs(a.y - b.y) <= PEN_FLAT_DUP) out.pop();
  }
  return out;
}

function penCap(
  out: VecPoint[],
  px: number,
  py: number,
  ax: number,
  ay: number,
  bx: number,
  by: number,
  r: number,
): void {
  if (!(r > PEN_ARC_MIN)) return;
  const m = penSteps((Math.PI / 2) * r);
  for (let j = 1; j < m; j++) {
    const u = j / m;
    const d = 1 + u * u;
    const c = (1 - u * u) / d;
    const s = (2 * u) / d;
    out.push({ x: Math.fround(px + r * (ax * c + bx * s)), y: Math.fround(py + r * (ay * c + by * s)) });
  }
  for (let j = 0; j < m; j++) {
    const u = j / m;
    const d = 1 + u * u;
    const c = (1 - u * u) / d;
    const s = (2 * u) / d;
    out.push({ x: Math.fround(px + r * (bx * c - ax * s)), y: Math.fround(py + r * (by * c - ay * s)) });
  }
}

function span(ax: number, ay: number, bx: number, by: number): number {
  const dx = bx - ax;
  const dy = by - ay;
  return Math.sqrt(dx * dx + dy * dy);
}

function penSteps(length: number): number {
  const m = Math.ceil(length / PEN_STEP);
  return m > 1 ? m : 1;
}

function penSample(xs: number[], ys: number[], x: number, y: number): void {
  const dx = x - xs[xs.length - 1];
  const dy = y - ys[ys.length - 1];
  if (dx * dx + dy * dy < PEN_DUP_SQ) return;
  xs.push(x);
  ys.push(y);
}
