import { Px } from './buffers';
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

function dedupe(pts: readonly VecPoint[]): VecPoint[] {
  const out: VecPoint[] = [];
  for (let i = 0; i < pts.length; i++) {
    const p = pts[i];
    if (out.length === 0) {
      out.push(p);
      continue;
    }
    const q = out[out.length - 1];
    if (p.x !== q.x || p.y !== q.y) out.push(p);
  }
  return out;
}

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

function offsetSide(
  pts: readonly VecPoint[],
  hw: number,
  join: LineJoin,
  miterLimit: number,
  side: number,
): VecPoint[] {
  const n = pts.length;
  const out: VecPoint[] = [];
  const tx = new Float64Array(n);
  const ty = new Float64Array(n);
  for (let i = 0; i < n - 1; i++) {
    const dx = pts[i + 1].x - pts[i].x;
    const dy = pts[i + 1].y - pts[i].y;
    const len = Math.hypot(dx, dy);
    tx[i] = len > 0 ? dx / len : 1;
    ty[i] = len > 0 ? dy / len : 0;
  }
  tx[n - 1] = tx[n - 2];
  ty[n - 1] = ty[n - 2];

  for (let i = 0; i < n; i++) {
    if (i === 0 || i === n - 1) {
      const k = i === 0 ? 0 : n - 2;
      out.push({ x: pts[i].x - side * ty[k] * hw, y: pts[i].y + side * tx[k] * hw });
      continue;
    }
    const t0x = tx[i - 1];
    const t0y = ty[i - 1];
    const t1x = tx[i];
    const t1y = ty[i];
    const ax = pts[i].x - side * t0y * hw;
    const ay = pts[i].y + side * t0x * hw;
    const bx = pts[i].x - side * t1y * hw;
    const by = pts[i].y + side * t1x * hw;
    const cross = t0x * t1y - t0y * t1x;
    const outer = side * cross < 0;
    if (!outer || Math.abs(cross) < 1e-9) {
      out.push({ x: ax, y: ay });
      out.push({ x: bx, y: by });
      continue;
    }
    if (join === LineJoin.MITER) {
      const u = ((bx - ax) * t1y - (by - ay) * t1x) / cross;
      const mx = ax + t0x * u;
      const my = ay + t0y * u;
      const miterLen = Math.hypot(mx - pts[i].x, my - pts[i].y);
      if (miterLen <= miterLimit * hw) {
        out.push({ x: mx, y: my });
        continue;
      }
      out.push({ x: ax, y: ay });
      out.push({ x: bx, y: by });
    } else if (join === LineJoin.ROUND) {
      const a0 = Math.atan2(ay - pts[i].y, ax - pts[i].x);
      const a1 = Math.atan2(by - pts[i].y, bx - pts[i].x);
      let delta = a1 - a0;
      while (delta > Math.PI) delta -= 2 * Math.PI;
      while (delta < -Math.PI) delta += 2 * Math.PI;
      out.push({ x: ax, y: ay });
      pushArc(out, pts[i], hw, a0, delta);
      out.push({ x: bx, y: by });
    } else {
      out.push({ x: ax, y: ay });
      out.push({ x: bx, y: by });
    }
  }
  return out;
}

export function outlineStroke(
  path: VecPath,
  width: number,
  cap: LineCap,
  join: LineJoin,
  miterLimit = 4,
  flatten = DEFAULT_FLATTEN_TOLERANCE,
): VecPath {
  const hw = width / 2;
  if (!(hw > 0)) return new VecPath(path.start, [], true, path.id);
  let pts = dedupe(path.flatten(flatten));
  if (pts.length < 2) return dot(pts.length === 1 ? pts[0] : path.start, hw, cap, path.id);

  let effectiveCap = cap;
  if (path.closed) {
    const a = pts[0];
    const b = pts[pts.length - 1];
    if (a.x !== b.x || a.y !== b.y) pts = pts.concat([a]);
    effectiveCap = LineCap.BUTT;
  }
  if (pts.length < 2) return dot(pts[0], hw, cap, path.id);

  const left = offsetSide(pts, hw, join, miterLimit, 1);
  const right = offsetSide(pts, hw, join, miterLimit, -1);
  const out: VecPoint[] = [];
  for (let i = 0; i < left.length; i++) out.push(left[i]);
  appendCap(out, pts, hw, effectiveCap, false, left, right);
  for (let i = right.length - 1; i >= 0; i--) out.push(right[i]);
  appendCap(out, pts, hw, effectiveCap, true, left, right);
  return polygonToPath(out, path.id);
}

function appendCap(
  out: VecPoint[],
  pts: readonly VecPoint[],
  hw: number,
  cap: LineCap,
  atStart: boolean,
  left: readonly VecPoint[],
  right: readonly VecPoint[],
): void {
  if (cap === LineCap.BUTT) return;
  const n = pts.length;
  const i = atStart ? 0 : n - 1;
  const k = atStart ? 0 : n - 2;
  let dx = pts[k + 1].x - pts[k].x;
  let dy = pts[k + 1].y - pts[k].y;
  const len = Math.hypot(dx, dy);
  if (len === 0) return;
  dx /= len;
  dy /= len;
  const ox = atStart ? -dx : dx;
  const oy = atStart ? -dy : dy;
  const from = atStart ? right[0] : left[left.length - 1];
  const to = atStart ? left[0] : right[right.length - 1];
  if (cap === LineCap.SQUARE) {
    out.push({ x: from.x + ox * hw, y: from.y + oy * hw });
    out.push({ x: to.x + ox * hw, y: to.y + oy * hw });
    return;
  }
  const a0 = Math.atan2(from.y - pts[i].y, from.x - pts[i].x);
  pushArc(out, pts[i], hw, a0, -Math.PI);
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

export function taper(
  widths: Float32Array,
  headFraction: number,
  tailFraction: number,
): Float32Array {
  const n = widths.length;
  const out = new Float32Array(n);
  out.set(widths);
  if (n < 2) return out;
  const head = Px.clamp(headFraction, 0, 0.5);
  const tail = Px.clamp(tailFraction, 0, 0.5);
  const headCount = Math.floor(head * (n - 1));
  const tailCount = Math.floor(tail * (n - 1));
  for (let i = 0; i < headCount; i++) out[i] *= i / headCount;
  for (let i = 0; i < tailCount; i++) {
    const j = n - 1 - i;
    out[j] *= i / tailCount;
  }
  return out;
}

export function smoothWidths(widths: Float32Array, window = 5): Float32Array {
  return movingAverage(widths, window);
}
