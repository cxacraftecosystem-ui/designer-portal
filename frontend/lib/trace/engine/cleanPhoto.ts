import { GrayF, RgbaImage } from './buffers';
import * as Chroma from './chroma';
import * as Color from './color';
import * as Flatten from './flatten';
import * as Noise from './noise';
import { CancellationToken } from './pipeline';
import { DenoiseMode, ENGINE_VERSION, NOISE } from './spec.generated';

export interface CleanPhotoOptions {
  readonly mode?: DenoiseMode;
  readonly strength?: number;
  readonly deblock?: boolean;
  readonly evenLighting?: boolean;
}

export interface CleanPhotoParams {
  readonly mode: string;
  readonly strength: number;
  readonly deblock: boolean;
  readonly evenLighting: boolean;
  readonly appliedMode: string;
  readonly effectiveSigma: number;
}

export interface CleanPhotoReport {
  readonly method: 'CLEAN_PHOTO';
  readonly engineVersion: string;
  readonly params: CleanPhotoParams;
  readonly sigmaY_before: number;
  readonly sigmaY_after: number;
  readonly sigmaCb: number;
  readonly sigmaCr: number;
  readonly blockiness: number;
  readonly deblocked: boolean;
  readonly flattened: boolean;
  readonly width: number;
  readonly height: number;
}

export interface CleanPhotoResult {
  readonly image: RgbaImage;
  readonly report: CleanPhotoReport;
}

export { CLEAN_PHOTO_CAPABILITIES, type CleanPhotoCapabilities } from './cleanPhotoCapabilities';

export const CLEAN_PHOTO_JPEG_QUALITY: number = NOISE.cleanJpegQuality;

export const CLEAN_PHOTO_BYTES_PER_PIXEL: number = NOISE.cleanBytesPerPixel;

const MAX_STRENGTH = 2;

function strengthOf(value: number | undefined): number {
  if (value === undefined || Number.isNaN(value)) return 1;
  return Math.fround(value < 0 ? 0 : value > MAX_STRENGTH ? MAX_STRENGTH : value);
}

function modeOf(value: DenoiseMode | undefined): DenoiseMode {
  return value !== undefined && Object.values(DenoiseMode).includes(value) ? value : DenoiseMode.AUTO;
}

function channel(v: number): number {
  return v < 0 ? 0 : v > 255 ? 255 : v;
}

function cleanBand(
  src: RgbaImage,
  out: Uint32Array,
  top: number,
  bottom: number,
  y0: number,
  y1: number,
  plan: Noise.DenoisePlan,
  deblockSigma: number,
): void {
  const w = src.width;
  const band = new RgbaImage(w, bottom - top, src.pixels.subarray(top * w, bottom * w));
  const original: GrayF = Color.toGray(band);
  let grey = original;
  if (deblockSigma >= 0) grey = Noise.deblock(grey, deblockSigma, 0, top);
  grey = Noise.apply(grey, plan);
  const a = original.data;
  const b = grey.data;
  const px = src.pixels;
  for (let y = y0; y < y1; y++) {
    const row = (y - top) * w;
    const base = y * w;
    for (let x = 0; x < w; x++) {
      const delta = (b[row + x] - a[row + x]) * 255;
      const v = px[base + x];
      const r = channel(Math.round(((v >>> 16) & 0xff) + delta));
      const g = channel(Math.round(((v >>> 8) & 0xff) + delta));
      const bl = channel(Math.round((v & 0xff) + delta));
      out[base + x] = ((v & 0xff000000) | (r << 16) | (g << 8) | bl) >>> 0;
    }
  }
}

export function cleanPhoto(
  image: RgbaImage,
  options: CleanPhotoOptions = {},
  cancel: CancellationToken = new CancellationToken(),
): CleanPhotoResult {
  const mode = modeOf(options.mode);
  const strength = strengthOf(options.strength);
  const deblock = options.deblock ?? true;
  const evenLighting = options.evenLighting ?? false;
  const w = image.width;
  const h = image.height;
  const before = Noise.estimate(image);
  cancel.throwIfCancelled();
  const blockiness = deblock ? Noise.blockiness(image) : 0;
  const deblocked = deblock && Noise.shouldDeblock(blockiness);
  const plan = Noise.plan(mode, strength, before.sigmaY, NOISE.strongMedianRadius);
  let source = image;
  if (Chroma.applies(before.sigmaCb, before.sigmaCr)) {
    source = Chroma.denoiseBands(image, Chroma.radius(before.sigmaCb, before.sigmaCr), NOISE.cleanBandRows, () =>
      cancel.throwIfCancelled(),
    );
  }
  let cleaned = source;
  if (plan.mode !== Noise.PLAN_NONE || deblocked) {
    const out = new Uint32Array(w * h);
    const halo = plan.support + 1;
    const rows = NOISE.cleanBandRows;
    for (let y0 = 0; y0 < h; y0 += rows) {
      cancel.throwIfCancelled();
      const y1 = Math.min(h, y0 + rows);
      cleanBand(
        source,
        out,
        Math.max(0, y0 - halo),
        Math.min(h, y1 + halo),
        y0,
        y1,
        plan,
        deblocked ? before.sigmaY : -1,
      );
    }
    cleaned = new RgbaImage(w, h, out);
  }
  cancel.throwIfCancelled();
  let flattened = false;
  if (evenLighting) {
    const lighting = Flatten.measureRgba(cleaned);
    if (lighting.surface !== null) {
      cleaned = Flatten.evenRgba(cleaned, lighting, cleaned !== image);
      flattened = true;
    }
    cancel.throwIfCancelled();
  }
  const after = cleaned === image ? before : Noise.estimate(cleaned);
  return {
    image: cleaned,
    report: {
      method: 'CLEAN_PHOTO',
      engineVersion: ENGINE_VERSION,
      params: {
        mode: String(mode),
        strength,
        deblock,
        evenLighting,
        appliedMode: plan.mode,
        effectiveSigma: plan.sigma,
      },
      sigmaY_before: before.sigmaY,
      sigmaY_after: after.sigmaY,
      sigmaCb: before.sigmaCb,
      sigmaCr: before.sigmaCr,
      blockiness,
      deblocked,
      flattened,
      width: w,
      height: h,
    },
  };
}
