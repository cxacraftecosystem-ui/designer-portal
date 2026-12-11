export interface TraceStage {
  readonly id: string;
  readonly label: string;
}

export const TRACE_STAGES: readonly TraceStage[] = [
  { id: "orient", label: "Reading orientation" },
  { id: "perspective", label: "Correcting perspective" },
  { id: "downscale", label: "Scaling to working size" },
  { id: "noise", label: "Estimating noise" },
  { id: "matte", label: "Separating the background" },
  { id: "crop", label: "Cropping to the subject" },
  { id: "chroma", label: "Removing colour noise" },
  { id: "grayscale", label: "Converting to greyscale" },
  { id: "deblock", label: "Softening JPEG blocks" },
  { id: "denoise", label: "Removing noise" },
  { id: "flatten", label: "Evening out the lighting" },
  { id: "contrast", label: "Enhancing local contrast" },
  { id: "edge", label: "Detecting edges" },
  { id: "binarise", label: "Binarising" },
  { id: "morphology", label: "Cleaning up" },
  { id: "blobs", label: "Filtering specks" },
  { id: "skeleton", label: "Finding centrelines" },
  { id: "prune", label: "Pruning spurs" },
  { id: "bridge", label: "Bridging gaps" },
  { id: "distance", label: "Measuring stroke width" },
  { id: "vectorise", label: "Tracing paths" },
  { id: "style", label: "Styling strokes" },
  { id: "assemble", label: "Assembling the document" }
];

export const TRACE_STAGE_COUNT = TRACE_STAGES.length;

export function traceStageIndex(stageId: string): number {
  return TRACE_STAGES.findIndex((stage) => stage.id === stageId);
}

export function traceProgressSentence(stageId: string, label: string): string {
  const index = traceStageIndex(stageId);
  if (index < 0) return label;
  return `${label}. Stage ${index + 1} of ${TRACE_STAGE_COUNT}.`;
}

export interface ProgressWeights {
  readonly startFractions: Readonly<Record<string, number>>;
  readonly measured: boolean;
}

export const UNWEIGHTED: ProgressWeights = {
  startFractions: Object.fromEntries(TRACE_STAGES.map((stage, index) => [stage.id, index / TRACE_STAGE_COUNT])),
  measured: false
};

export function progressWeights(timings: readonly { id: string; millis: number }[]): ProgressWeights {
  let total = 0;
  for (const timing of timings) total += Number.isFinite(timing.millis) ? Math.max(0, timing.millis) : 0;
  if (timings.length === 0 || total <= 0) return UNWEIGHTED;
  const startFractions: Record<string, number> = {};
  let elapsed = 0;
  for (const timing of timings) {
    startFractions[timing.id] = elapsed / total;
    elapsed += Number.isFinite(timing.millis) ? Math.max(0, timing.millis) : 0;
  }
  return { startFractions, measured: true };
}

export function fractionAt(weights: ProgressWeights, stageId: string, engineFraction: number): number {
  const known = weights.startFractions[stageId];
  const value = typeof known === "number" ? known : engineFraction;
  if (!Number.isFinite(value)) return 0;
  return Math.min(1, Math.max(0, value));
}

export const PROGRESS_UNMEASURED_NOTE =
  "The bar counts stages, not time, until this browser has finished one trace.";
