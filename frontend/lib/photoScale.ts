import { formatPhysicalSize, isScale, physicalSize, type PhotoScale } from "@/lib/trace/engine/trueScale";

export type { PhotoScale };

export const NOT_TO_SCALE = "Not to scale";

export function scaleFromReference(referencePixels: number, lengthMm: number): PhotoScale | null {
  if (!Number.isFinite(referencePixels) || referencePixels <= 0) return null;
  if (!Number.isFinite(lengthMm) || lengthMm <= 0) return null;
  const mmPerPx = lengthMm / referencePixels;
  return isScale(mmPerPx) ? { mmPerPx, plane: "PHOTO" } : null;
}

export function exportSizeLabel(widthPx: number, heightPx: number, mmPerPx: number | null): string {
  if (!isScale(mmPerPx)) return NOT_TO_SCALE;
  if (!Number.isFinite(widthPx) || !Number.isFinite(heightPx) || widthPx <= 0 || heightPx <= 0) return NOT_TO_SCALE;
  return formatPhysicalSize(physicalSize(widthPx, heightPx, mmPerPx));
}
