import { GrayF, Mask } from './buffers';
import { fitPath } from './bezierFit';
import { Contour, trace as traceContours, traceOuterOnly } from './contourTrace';
import {
  FillRule,
  LineCap,
  LineJoin,
  VecPath,
  VecPoint,
  VecShape,
  vecShape,
  vecStyle,
} from './path';
import { douglasPeucker, removeCollinear } from './simplify';
import {
  DEFAULT_CHAIN_PARAMS,
  chain as chainSkeleton,
  trace as traceSkeleton,
} from './skeletonTrace';
import { chaikin } from './smooth';
import { penOutline } from './strokeStyle';

export enum VectorMode {
  CENTERLINE = 'CENTERLINE',
  OUTLINE = 'OUTLINE',
}

export interface VectorizeParams {
  readonly mode: VectorMode;
  readonly simplifyEpsilon: number;
  readonly fitError: number;
  readonly cornerThresholdDegrees: number;
  readonly smoothIterations: number;
  readonly minPathLength: number;
  readonly strokeWidth: number;
  readonly modulateWidth: boolean;
  readonly widthScale: number;
  readonly minWidth: number;
  readonly maxWidth: number;
  readonly fillRegions: boolean;
  readonly chainStrokes: boolean;
  readonly chainMaxTurnDegrees: number;
  readonly chainTangentSpan: number;
  readonly chainPruneBranch: number;
  readonly chainMaxNodeDegree: number;
}

export const DEFAULT_VECTORIZE_PARAMS: VectorizeParams = {
  mode: VectorMode.CENTERLINE,
  simplifyEpsilon: 1.0,
  fitError: 1.6,
  cornerThresholdDegrees: 135,
  smoothIterations: 1,
  minPathLength: 3,
  strokeWidth: 1.6,
  modulateWidth: false,
  widthScale: 1,
  minWidth: 0.4,
  maxWidth: 12,
  fillRegions: false,
  chainStrokes: true,
  chainMaxTurnDegrees: 55,
  chainTangentSpan: 6,
  chainPruneBranch: 0,
  chainMaxNodeDegree: 4,
};

export function vectorizeParams(over: Partial<VectorizeParams> = {}): VectorizeParams {
  return { ...DEFAULT_VECTORIZE_PARAMS, ...over };
}

function polylineLength(points: readonly VecPoint[], closed: boolean): number {
  let total = 0;
  for (let i = 1; i < points.length; i++) {
    const dx = points[i].x - points[i - 1].x;
    const dy = points[i].y - points[i - 1].y;
    total += Math.sqrt(dx * dx + dy * dy);
  }
  if (closed && points.length > 1) {
    const dx = points[0].x - points[points.length - 1].x;
    const dy = points[0].y - points[points.length - 1].y;
    total += Math.sqrt(dx * dx + dy * dy);
  }
  return total;
}

interface Prepared {
  readonly dense: VecPoint[];
  readonly pts: VecPoint[];
}

function prepare(
  points: readonly VecPoint[],
  closed: boolean,
  params: VectorizeParams,
): Prepared {
  let dense: VecPoint[] = points.slice();
  if (params.smoothIterations > 0 && dense.length >= 3) {
    dense = chaikin(dense, params.smoothIterations, closed);
  }
  let pts = removeCollinear(dense, 0.05);
  if (params.simplifyEpsilon > 0) pts = douglasPeucker(pts, params.simplifyEpsilon);
  return { dense, pts };
}

export interface EdgeField {
  readonly gray: GrayF;
  readonly band: Mask;
}

const PLACE_SPAN = 2;

const PLACE_STEP = 0.5;

const PLACE_STEPS = 16;

const PLACE_MIN_BAND = 2.5;

const PLACE_MIN_CONTRAST = 0.04;

const PLACE_ASYM_LO = 0.5;

const PLACE_ASYM_HI = 0.9;

const PLACE_BORDER = 0.25;

const PLACE_LIGHT = 3;

const PLACE_PAST = 1;

const PLACE_BEFORE = 1.5;

const PIXEL_CENTRE = 0.5;

function bandReach(band: Mask, x: number, y: number, ux: number, uy: number): number {
  for (let k = 1; k <= PLACE_STEPS; k++) {
    const t = k * PLACE_STEP;
    const px = Math.floor(x + ux * t + 0.5);
    const py = Math.floor(y + uy * t + 0.5);
    if (px < 0 || py < 0 || px >= band.width || py >= band.height) return t;
    if (band.data[py * band.width + px] === 0) return t;
  }
  return PLACE_STEPS * PLACE_STEP;
}

function grayAt(gray: GrayF, x: number, y: number): number {
  const x0 = Math.floor(x);
  const y0 = Math.floor(y);
  const tx = x - x0;
  const ty = y - y0;
  const v00 = gray.clamped(x0, y0);
  const v10 = gray.clamped(x0 + 1, y0);
  const v01 = gray.clamped(x0, y0 + 1);
  const v11 = gray.clamped(x0 + 1, y0 + 1);
  const a = v00 + (v10 - v00) * tx;
  const b = v01 + (v11 - v01) * tx;
  return a + (b - a) * ty;
}

function edgeOffset(gray: GrayF, x: number, y: number, ux: number, uy: number, reach: number, mid: number): number {
  let prev = grayAt(gray, x, y);
  if (prev < mid) {
    for (let k = 1; k * PLACE_STEP <= reach + PLACE_PAST; k++) {
      const t = k * PLACE_STEP;
      const v = grayAt(gray, x + ux * t, y + uy * t);
      if (v >= mid) {
        const at = t - PLACE_STEP + (PLACE_STEP * (mid - prev)) / (v - prev);
        return at >= reach - PLACE_BEFORE ? at : reach - PLACE_BORDER;
      }
      prev = v;
    }
  }
  return reach - PLACE_BORDER;
}

export function placeOnEdges(points: readonly VecPoint[], closed: boolean, field: EdgeField): VecPoint[] {
  const n = points.length;
  if (n < 2) return points.slice();
  const shift = new Float64Array(n);
  const nx = new Float64Array(n);
  const ny = new Float64Array(n);
  const cap = PLACE_STEPS * PLACE_STEP;
  for (let i = 0; i < n; i++) {
    const p = points[i];
    const a = closed ? points[(i - PLACE_SPAN + n) % n] : points[Math.max(0, i - PLACE_SPAN)];
    const b = closed ? points[(i + PLACE_SPAN) % n] : points[Math.min(n - 1, i + PLACE_SPAN)];
    const tx = b.x - a.x;
    const ty = b.y - a.y;
    const tl = Math.sqrt(tx * tx + ty * ty);
    if (tl < 1e-6) continue;
    const ux = -ty / tl;
    const uy = tx / tl;
    nx[i] = ux;
    ny[i] = uy;
    const dp = bandReach(field.band, p.x, p.y, ux, uy);
    const dm = bandReach(field.band, p.x, p.y, -ux, -uy);
    if (!(dp + dm > PLACE_MIN_BAND) || dp >= cap || dm >= cap) continue;
    const ip = grayAt(field.gray, p.x + ux * (dp + 1), p.y + uy * (dp + 1));
    const im = grayAt(field.gray, p.x - ux * (dm + 1), p.y - uy * (dm + 1));
    const i0 = grayAt(field.gray, p.x, p.y);
    const contrast = Math.max(ip, im) - i0;
    if (!(contrast > PLACE_MIN_CONTRAST)) continue;
    let f = (Math.abs(ip - im) / contrast - PLACE_ASYM_LO) / (PLACE_ASYM_HI - PLACE_ASYM_LO);
    if (!(f > 0)) continue;
    if (f > 1) f = 1;
    shift[i] = ip > im
      ? f * edgeOffset(field.gray, p.x, p.y, ux, uy, dp, (grayAt(field.gray, p.x + ux * (dp + PLACE_LIGHT), p.y + uy * (dp + PLACE_LIGHT)) + im) / 2)
      : -f * edgeOffset(field.gray, p.x, p.y, -ux, -uy, dm, (grayAt(field.gray, p.x - ux * (dm + PLACE_LIGHT), p.y - uy * (dm + PLACE_LIGHT)) + ip) / 2);
  }
  const out: VecPoint[] = new Array<VecPoint>(n);
  for (let i = 0; i < n; i++) {
    let sum = 0;
    for (let k = -PLACE_SPAN; k <= PLACE_SPAN; k++) {
      const j = closed ? (((i + k) % n) + n) % n : Math.max(0, Math.min(n - 1, i + k));
      sum += shift[j];
    }
    const s = sum / (2 * PLACE_SPAN + 1);
    const p = points[i];
    out[i] = s === 0 ? p : { x: Math.fround(p.x + nx[i] * s), y: Math.fround(p.y + ny[i] * s) };
  }
  return out;
}

function centred(points: readonly VecPoint[]): VecPoint[] {
  const out: VecPoint[] = new Array<VecPoint>(points.length);
  for (let i = 0; i < points.length; i++) {
    out[i] = { x: Math.fround(points[i].x + PIXEL_CENTRE), y: Math.fround(points[i].y + PIXEL_CENTRE) };
  }
  return out;
}

function onCracks(points: readonly VecPoint[]): VecPoint[] {
  const n = points.length;
  const out: VecPoint[] = new Array<VecPoint>(n);
  for (let i = 0; i < n; i++) {
    const p = points[i];
    const a = points[(i - 1 + n) % n];
    const b = points[(i + 1) % n];
    const tx = b.x - a.x;
    const ty = b.y - a.y;
    const tl = Math.sqrt(tx * tx + ty * ty);
    let x = p.x + PIXEL_CENTRE;
    let y = p.y + PIXEL_CENTRE;
    if (tl >= 1e-6) {
      x += (ty / tl) * PIXEL_CENTRE;
      y -= (tx / tl) * PIXEL_CENTRE;
    }
    out[i] = { x: Math.fround(x), y: Math.fround(y) };
  }
  return out;
}

export function run(
  mask: Mask,
  params: VectorizeParams,
  distanceTransform: GrayF | null = null,
  edges: EdgeField | null = null,
): VecShape[] {
  return params.mode === VectorMode.OUTLINE
    ? runOutline(mask, params)
    : runCenterline(mask, params, distanceTransform, edges);
}

export interface RunStats {
  readonly emitted: number;
  readonly dropped: number;
}

let lastStats: RunStats = { emitted: 0, dropped: 0 };

export function lastRunStats(): RunStats {
  return lastStats;
}

function runCenterline(
  mask: Mask,
  params: VectorizeParams,
  dt: GrayF | null,
  edges: EdgeField | null,
): VecShape[] {
  const traced = traceSkeleton(mask);
  const polylines = params.chainStrokes
    ? chainSkeleton(traced, {
        ...DEFAULT_CHAIN_PARAMS,
        maxTurnDegrees: params.chainMaxTurnDegrees,
        tangentSpan: params.chainTangentSpan,
        minBranchLength: params.chainPruneBranch,
        maxNodeDegree: params.chainMaxNodeDegree,
      })
    : traced;
  const out: VecShape[] = [];
  let dropped = 0;
  const scale = Math.fround(params.widthScale);
  const lo = Math.fround(params.minWidth);
  const hi = Math.fround(params.maxWidth);
  const widthAt =
    dt === null
      ? null
      : (x: number, y: number): number => {
          let w = 2 * dt.clamped(Math.floor(x), Math.floor(y)) * scale;
          if (!(w >= lo)) w = lo;
          if (w > hi) w = hi;
          return w;
        };
  const modulate = params.modulateWidth && widthAt !== null;
  const baseStyle = vecStyle({
    stroke: 0xff000000,
    strokeWidth: params.strokeWidth,
    fill: null,
    cap: LineCap.ROUND,
    join: LineJoin.ROUND,
  });
  const outlineStyle = vecStyle({
    stroke: null,
    fill: 0xff000000,
    fillRule: FillRule.NONZERO,
  });

  for (let i = 0; i < polylines.length; i++) {
    const pl = polylines[i];
    if (pl.points.length < 2) {
      dropped++;
      continue;
    }
    if (polylineLength(pl.points, pl.closed) < Math.fround(params.minPathLength)) {
      dropped++;
      continue;
    }
    const placed = edges === null ? pl.points : placeOnEdges(pl.points, pl.closed, edges);
    const { dense, pts } = prepare(centred(placed), pl.closed, params);
    if (pts.length < 2) {
      dropped++;
      continue;
    }
    const fitted = fitPath(pts, params.fitError, pl.closed, params.cornerThresholdDegrees, widthAt, true, false, dense);
    if (fitted.isEmpty()) {
      dropped++;
      continue;
    }
    const path = new VecPath(fitted.start, fitted.segments, fitted.closed, `p${i}`);
    if (!modulate || widthAt === null) {
      out.push(vecShape(path, baseStyle));
      continue;
    }
    const rings = penOutline(
      path,
      widthAt,
      1,
      params.minWidth,
      params.maxWidth,
      params.cornerThresholdDegrees,
    );
    if (rings.length === 0 || rings[0].isEmpty()) {
      out.push(vecShape(path, baseStyle));
      continue;
    }
    for (const ring of rings) out.push(vecShape(ring, outlineStyle));
  }
  lastStats = { emitted: out.length, dropped };
  return out;
}

function orderByRegion(contours: readonly Contour[]): Contour[] {
  const n = contours.length;
  if (n < 2) return contours.slice();
  const holesByLabel = new Map<number, number[]>();
  for (let i = 0; i < n; i++) {
    const c = contours[i];
    if (!c.isHole) continue;
    const list = holesByLabel.get(c.label);
    if (list === undefined) holesByLabel.set(c.label, [i]);
    else list.push(i);
  }
  const out: Contour[] = [];
  const taken = new Uint8Array(n);
  for (let i = 0; i < n; i++) {
    const c = contours[i];
    if (c.isHole) continue;
    out.push(c);
    taken[i] = 1;
    const holes = holesByLabel.get(c.label);
    if (holes === undefined) continue;
    for (const j of holes) {
      if (taken[j] !== 0) continue;
      out.push(contours[j]);
      taken[j] = 1;
    }
  }
  for (let i = 0; i < n; i++) if (taken[i] === 0) out.push(contours[i]);
  return out;
}

function runOutline(mask: Mask, params: VectorizeParams): VecShape[] {
  const contours = orderByRegion(params.fillRegions ? traceOuterOnly(mask) : traceContours(mask));
  const out: VecShape[] = [];
  let dropped = 0;
  const painted = vecStyle({
    stroke: null,
    fill: 0xff000000,
    fillRule: FillRule.NONZERO,
  });
  const stroked = vecStyle({
    stroke: 0xff000000,
    strokeWidth: params.strokeWidth,
    fill: null,
    fillRule: FillRule.EVENODD,
    cap: LineCap.ROUND,
    join: LineJoin.ROUND,
  });
  const style = params.fillRegions ? painted : stroked;
  let holeIndex = 0;
  let lastLabel = Number.NaN;
  for (let i = 0; i < contours.length; i++) {
    const c = contours[i];
    if (c.label !== lastLabel) {
      lastLabel = c.label;
      holeIndex = 0;
    }
    const id = c.isHole ? `r${c.label}h${holeIndex++}` : `r${c.label}`;
    if (c.points.length < 3) {
      dropped++;
      continue;
    }
    if (polylineLength(c.points, true) < Math.fround(params.minPathLength)) {
      dropped++;
      continue;
    }
    const { dense, pts } = prepare(onCracks(c.points), true, params);
    if (pts.length < 3) {
      dropped++;
      continue;
    }
    const fitted = fitPath(pts, params.fitError, true, params.cornerThresholdDegrees, null, true, true, dense);
    if (fitted.isEmpty()) {
      dropped++;
      continue;
    }
    const path = new VecPath(fitted.start, fitted.segments, fitted.closed, id, fitted.strokeWidths);
    out.push(vecShape(path, style));
  }
  lastStats = { emitted: out.length, dropped };
  return out;
}
