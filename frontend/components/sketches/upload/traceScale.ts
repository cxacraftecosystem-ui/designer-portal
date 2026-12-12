import { engineSteps, workingScale, type FrameStep, type PhotoScale } from "@/lib/trace/engine/trueScale";

export interface DecodedSize {
  readonly width: number;
  readonly height: number;
  readonly sourceWidth: number;
  readonly sourceHeight: number;
}

export interface FramedSize {
  readonly width: number;
  readonly height: number;
  readonly crop: { readonly width: number; readonly height: number };
}

export interface TracedSize {
  readonly width: number;
  readonly height: number;
  readonly rectified: boolean;
}

function longEdge(width: number, height: number): number {
  return Math.max(width, height);
}

export function traceFrameSteps(
  decoded: DecodedSize,
  framed: FramedSize | null,
  rectified: boolean,
  documentWidth: number
): FrameStep[] {
  const steps: FrameStep[] = [];
  const decodeFactor = longEdge(decoded.width, decoded.height) / longEdge(decoded.sourceWidth, decoded.sourceHeight);
  if (decodeFactor !== 1) steps.push({ kind: "resize", factor: decodeFactor });
  let enginePixelsWide = decoded.width;
  if (framed !== null) {
    steps.push({ kind: "crop" });
    if (framed.width !== framed.crop.width) steps.push({ kind: "resize", factor: framed.width / framed.crop.width });
    enginePixelsWide = framed.width;
  }
  steps.push(...engineSteps(rectified));
  if (!rectified && documentWidth !== enginePixelsWide) {
    steps.push({ kind: "resize", factor: documentWidth / enginePixelsWide });
  }
  return steps;
}

export function traceWorkingScale(
  scale: PhotoScale | null,
  decoded: DecodedSize | null,
  framed: FramedSize | null,
  result: TracedSize | null
): number | null {
  if (scale === null || decoded === null || result === null) return null;
  return workingScale(scale, traceFrameSteps(decoded, framed, result.rectified, result.width));
}
