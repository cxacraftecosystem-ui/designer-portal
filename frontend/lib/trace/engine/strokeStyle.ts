import {
  DEFAULT_FLATTEN_TOLERANCE,
  LineCap,
  LineJoin,
  VecPath,
  VecPoint,
  VecSeg,
} from './path';
import { movingAverage } from './smooth';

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
      const l = Math.hypot(pts[i].x - p.x, pts[i].y - p.y);
      if (l > 0) {
        ax = -(pts[i].y - p.y) / l;
        ay = (pts[i].x - p.x) / l;
      }
    }
    if (hasNext) {
      const q = pts[(i + 1) % n];
      const l = Math.hypot(q.x - pts[i].x, q.y - pts[i].y);
      if (l > 0) {
        bx = -(q.y - pts[i].y) / l;
        by = (q.x - pts[i].x) / l;
      }
    }
    const sx = ax + bx;
    const sy = ay + by;
    const l = Math.hypot(sx, sy);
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
  const len = Math.hypot(dx, dy);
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

export function smoothWidths(widths: Float32Array, window = 5): Float32Array {
  return movingAverage(widths, window);
}
