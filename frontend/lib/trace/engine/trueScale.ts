export type ScalePlane = 'PHOTO' | 'RECTIFIED';

export interface PhotoScale {
  readonly mmPerPx: number;
  readonly plane: ScalePlane;
}

export type FrameStep =
  | { readonly kind: 'crop' }
  | { readonly kind: 'resize'; readonly factor: number }
  | { readonly kind: 'rectify' };

export interface PhysicalSize {
  readonly widthMm: number;
  readonly heightMm: number;
}

export const MM_PER_INCH = 25.4;

export const POINTS_PER_INCH = 72;

export const TRUE_SCALE_FLATTEN_MM = 0.1;

export function isScale(mmPerPx: number | null | undefined): mmPerPx is number {
  return typeof mmPerPx === 'number' && Number.isFinite(mmPerPx) && mmPerPx > 0;
}

export function workingScale(scale: PhotoScale | null, steps: readonly FrameStep[]): number | null {
  if (scale === null || !isScale(scale.mmPerPx)) return null;
  let from = 0;
  if (scale.plane === 'RECTIFIED') {
    let last = -1;
    for (let i = 0; i < steps.length; i++) if (steps[i].kind === 'rectify') last = i;
    if (last < 0) return null;
    from = last + 1;
  }
  let mm = scale.mmPerPx;
  for (let i = from; i < steps.length; i++) {
    const step = steps[i];
    if (step.kind === 'rectify') return null;
    if (step.kind === 'resize') {
      if (!Number.isFinite(step.factor) || step.factor <= 0) return null;
      mm = mm / step.factor;
    }
  }
  return isScale(mm) ? mm : null;
}

export function engineSteps(rectified: boolean): FrameStep[] {
  return rectified ? [{ kind: 'rectify' }] : [];
}

export function physicalSize(widthPx: number, heightPx: number, mmPerPx: number): PhysicalSize {
  return { widthMm: widthPx * mmPerPx, heightMm: heightPx * mmPerPx };
}

export function pointsFromMm(mm: number): number {
  return (mm * POINTS_PER_INCH) / MM_PER_INCH;
}

function sizeLabel(mm: number): string {
  const rounded = mm < 10 ? Math.round(mm * 10) / 10 : Math.round(mm);
  return String(rounded);
}

export function formatPhysicalSize(size: PhysicalSize): string {
  return `${sizeLabel(size.widthMm)} × ${sizeLabel(size.heightMm)} mm`;
}
