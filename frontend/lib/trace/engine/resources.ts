import { GrayF, Mask, RgbaImage } from './buffers';
import { VecDocument, type VecShape } from './path';
import { CLASSIFIER, RESOURCES } from './spec.generated';

export type FrameKind = 'proxy' | 'source' | 'scaled' | 'working';

export interface FramePixels {
  proxy: number;
  source: number;
  scaled: number;
  working: number;
}

const STAGE_ORDER: readonly string[] = Object.keys(RESOURCES.workingSet.lastReader);
const LAST_READER: Readonly<Record<string, string>> = RESOURCES.workingSet.lastReader;
const FRAMES: Readonly<Record<string, string>> = RESOURCES.workingSet.frames;
const SCRATCH: Readonly<Record<string, Readonly<Record<string, number>>>> = RESOURCES.workingSet.scratch;
const PER_WORKING_PIXEL: Readonly<Record<string, number>> = RESOURCES.memoryModel.perWorkingPixel;
const MEBIBYTE = 1024 * 1024;
const GIBIBYTE = 1024 * MEBIBYTE;

function nodesOf(shapes: readonly VecShape[]): number {
  let n = 0;
  for (const shape of shapes) n += 1 + shape.path.segments.length;
  return n;
}

export function bytesOf(buffer: unknown): number {
  const b = RESOURCES.workingSet.bytes;
  if (buffer instanceof RgbaImage) return b.rgba * buffer.width * buffer.height;
  if (buffer instanceof GrayF) return b.gray * buffer.width * buffer.height;
  if (buffer instanceof Mask) return b.mask * buffer.width * buffer.height;
  if (buffer instanceof VecDocument) {
    let n = 0;
    for (const layer of buffer.layers) n += nodesOf(layer.shapes);
    return b.node * n;
  }
  if (Array.isArray(buffer)) return b.node * nodesOf(buffer as VecShape[]);
  return 0;
}

export function proxyPixels(sourcePixels: number): number {
  return Math.min(sourcePixels, CLASSIFIER.proxyLongEdge * CLASSIFIER.proxyLongEdge);
}

export function scratchBytes(stageId: string, variant: string, frames: FramePixels): number {
  const perPixel = SCRATCH[stageId]?.[variant] ?? 0;
  if (perPixel === 0) return 0;
  return perPixel * frames[(FRAMES[stageId] ?? 'working') as FrameKind];
}

export class WorkingSet {
  private readonly live = new Map<object, { readonly bytes: number; until: number }>();
  private highest = 0;

  get peakBytes(): number {
    return this.highest;
  }

  measure(stageId: string, output: unknown, scratch: number): number {
    const index = STAGE_ORDER.indexOf(stageId);
    if (output !== null && typeof output === 'object') {
      const until = STAGE_ORDER.indexOf(LAST_READER[stageId] ?? stageId);
      const held = this.live.get(output);
      if (held === undefined) this.live.set(output, { bytes: bytesOf(output), until });
      else held.until = Math.max(held.until, until);
    }
    let total = scratch;
    for (const entry of this.live.values()) total += entry.bytes;
    for (const [buffer, entry] of Array.from(this.live.entries())) {
      if (entry.until <= index) this.live.delete(buffer);
    }
    if (total > this.highest) this.highest = total;
    return total;
  }
}

export function workingPixelsFor(width: number, height: number, longEdge: number): number {
  const scale = Math.min(1, longEdge / Math.max(1, width, height));
  if (scale >= 1) return width * height;
  return Math.max(1, Math.round(width * scale)) * Math.max(1, Math.round(height * scale));
}

export function predictPeakBytes(engine: string, sourcePixels: number, workingPixels: number): number {
  const model = RESOURCES.memoryModel;
  const perWorking = PER_WORKING_PIXEL[engine] ?? Math.max(...Object.values(PER_WORKING_PIXEL));
  const transient = Math.max(model.perProxyPixel * proxyPixels(sourcePixels), perWorking * workingPixels);
  return Math.ceil((model.perSourcePixel * sourcePixels + transient) * model.margin);
}

export function megabytes(bytes: number): number {
  return bytes <= 0 ? 0 : Math.round(bytes / MEBIBYTE);
}

export function memoryRefusal(needBytes: number, spareBytes: number): string | null {
  if (needBytes <= spareBytes) return null;
  return RESOURCES.admission.refusal
    .replace('{need}', String(megabytes(needBytes)))
    .replace('{have}', String(megabytes(spareBytes)));
}

export function webBudgetBytes(deviceMemoryGiB: number | undefined): number {
  const a = RESOURCES.admission;
  if (deviceMemoryGiB === undefined || !Number.isFinite(deviceMemoryGiB) || deviceMemoryGiB <= 0) {
    return a.webDefaultBudgetBytes;
  }
  return Math.min(a.webMaxBudgetBytes, Math.floor(deviceMemoryGiB * GIBIBYTE * a.webDeviceMemoryFraction));
}

export function decodeRefusal(width: number, height: number): string | null {
  const d = RESOURCES.decode;
  if (width * height <= d.maxSourcePixels && Math.max(width, height) <= d.maxSourceEdge) return null;
  return d.tooLarge
    .replace('{width}', String(width))
    .replace('{height}', String(height))
    .replace('{edge}', String(d.suggestedLongEdge));
}

export function unreadableSizeSentence(): string {
  return RESOURCES.decode.unreadable;
}
