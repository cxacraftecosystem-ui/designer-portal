import { GrayF, Mask, RgbaImage } from './buffers';
import { SourceProfile, profile as profileSource } from './classify';
import * as Chroma from './chroma';
import * as Color from './color';
import { curveReport } from './bezierFit';
import * as ColourRegions from './colourRegions';
import * as Components from './components';
import * as Contrast from './contrast';
import * as Denoise from './denoise';
import * as Distance from './distance';
import * as EdgeCanny from './edgeCanny';
import * as EdgeDog from './edgeDog';
import * as EdgeFlow from './edgeFlow';
import * as EdgeLog from './edgeLog';
import * as Flatten from './flatten';
import * as Geometry from './geometry';
import * as Matte from './matte';
import * as Morphology from './morphology';
import * as Noise from './noise';
import type { NoiseReport } from './noise';
import {
  AutoMode,
  EdgeEngine,
  LightingMode,
  MatteMode,
  ThinningMode,
  TraceParams,
  TraceParamsInput,
  VectorModeParam,
  sanitizeTraceParams,
} from './params';
import * as Subject from './subject';
import { autoDecide } from './subjects';
import {
  FillRule,
  LineCap,
  LineJoin,
  Mat2D,
  VecDocument,
  VecLayer,
  VecShape,
  vecStyle,
} from './path';
import * as Resample from './resample';
import { WorkingSet, proxyPixels, scratchBytes, type FramePixels } from './resources';
import * as Thinning from './thinning';
import * as Threshold from './threshold';
import * as Vectorize from './vectorize';
import { COLOUR } from './spec.generated';

export interface StageResult {
  readonly id: string;
  readonly label: string;
  readonly millis: number;
  readonly peakBytes: number;
}

export interface TraceResult {
  readonly document: VecDocument;
  readonly preview: Mask;
  readonly processedGray: GrayF;
  readonly distanceTransform: GrayF | null;
  readonly stages: readonly StageResult[];
  readonly workingWidth: number;
  readonly workingHeight: number;
  readonly cropX: number;
  readonly cropY: number;
  readonly sourceWidth: number;
  readonly sourceHeight: number;
  readonly rectified: boolean;
  readonly profile: SourceProfile | null;
  readonly appliedParams: TraceParams;
  readonly autoSubjectId: string;
  readonly noise: NoiseReport;
  readonly notes: readonly string[];
  readonly totalMillis: number;
  readonly peakBytes: number;
}

export type ProgressListener = (stageId: string, label: string, fraction: number) => void;

export class CancelledError extends Error {
  constructor() {
    super('Trace cancelled');
    this.name = 'CancelledError';
  }
}

export class CancellationToken {
  private cancelled = false;

  cancel(): void {
    this.cancelled = true;
  }

  get isCancelled(): boolean {
    return this.cancelled;
  }

  throwIfCancelled(): void {
    if (this.cancelled) throw new CancelledError();
  }
}

export interface EdgeModel {
  readonly id: string;
  readonly displayName: string;
  readonly isAvailable: boolean;
  infer(src: GrayF): GrayF | Promise<GrayF>;
}

const registeredModels = new Map<string, EdgeModel>();

export const edgeModelRegistry = {
  register(model: EdgeModel): void {
    registeredModels.set(model.id, model);
  },
  available(): EdgeModel[] {
    return Array.from(registeredModels.values()).filter((m) => m.isAvailable);
  },
  byId(id: string): EdgeModel | null {
    return registeredModels.get(id) ?? null;
  },
  clear(): void {
    registeredModels.clear();
  },
} as const;

interface StageSpec {
  readonly id: string;
  readonly label: string;
}

const STAGES: readonly StageSpec[] = [
  { id: 'orient', label: 'Reading orientation' },
  { id: 'perspective', label: 'Correcting perspective' },
  { id: 'downscale', label: 'Scaling to working size' },
  { id: 'noise', label: 'Estimating noise' },
  { id: 'matte', label: 'Separating the background' },
  { id: 'crop', label: 'Cropping to the subject' },
  { id: 'chroma', label: 'Removing colour noise' },
  { id: 'grayscale', label: 'Converting to greyscale' },
  { id: 'deblock', label: 'Softening JPEG blocks' },
  { id: 'denoise', label: 'Removing noise' },
  { id: 'flatten', label: 'Evening out the lighting' },
  { id: 'contrast', label: 'Enhancing local contrast' },
  { id: 'edge', label: 'Detecting edges' },
  { id: 'binarise', label: 'Binarising' },
  { id: 'morphology', label: 'Cleaning up' },
  { id: 'blobs', label: 'Filtering specks' },
  { id: 'skeleton', label: 'Finding centrelines' },
  { id: 'prune', label: 'Pruning spurs' },
  { id: 'bridge', label: 'Bridging gaps' },
  { id: 'distance', label: 'Measuring stroke width' },
  { id: 'vectorise', label: 'Tracing paths' },
  { id: 'style', label: 'Styling strokes' },
  { id: 'assemble', label: 'Assembling the document' },
];

const [
  STAGE_ORIENT,
  STAGE_PERSPECTIVE,
  STAGE_DOWNSCALE,
  STAGE_NOISE,
  STAGE_MATTE,
  STAGE_CROP,
  STAGE_CHROMA,
  STAGE_GRAYSCALE,
  STAGE_DEBLOCK,
  STAGE_DENOISE,
  STAGE_FLATTEN,
  STAGE_CONTRAST,
  STAGE_EDGE,
  STAGE_BINARISE,
  STAGE_MORPHOLOGY,
  STAGE_BLOBS,
  STAGE_SKELETON,
  STAGE_PRUNE,
  STAGE_BRIDGE,
  STAGE_DISTANCE,
  STAGE_VECTORISE,
  STAGE_STYLE,
  STAGE_ASSEMBLE,
] = STAGES;

export function stageIds(): string[] {
  return STAGES.map((s) => s.id);
}

export type StageOutput = RgbaImage | GrayF | Mask | readonly VecShape[] | VecDocument | null;

export type StageObserver = (stageId: string, output: StageOutput) => void;

function yieldToEventLoop(): Promise<void> {
  return new Promise<void>((resolve) => {
    setTimeout(resolve, 0);
  });
}

class RunContext {
  readonly stages: StageResult[] = [];
  readonly notes: string[] = [];
  readonly workingSet = new WorkingSet();
  readonly frames: FramePixels = { proxy: 0, source: 0, scaled: 0, working: 0 };
  private index = 0;
  private startedAt = 0;

  constructor(
    private readonly progress: ProgressListener | undefined,
    private readonly cancel: CancellationToken,
    private readonly observe: StageObserver | undefined,
  ) {}

  async begin(spec: StageSpec): Promise<void> {
    this.cancel.throwIfCancelled();
    await yieldToEventLoop();
    this.cancel.throwIfCancelled();
    this.startedAt = Date.now();
    if (this.progress !== undefined) {
      this.progress(spec.id, spec.label, this.index / STAGES.length);
    }
  }

  end(spec: StageSpec, output: StageOutput, variant = 'off'): void {
    const millis = Date.now() - this.startedAt;
    const peakBytes = this.workingSet.measure(spec.id, output, scratchBytes(spec.id, variant, this.frames));
    this.stages.push({ id: spec.id, label: spec.label, millis, peakBytes });
    this.index++;
    if (this.observe !== undefined) this.observe(spec.id, output);
  }

  note(sentence: string): void {
    this.notes.push(sentence);
  }
}

function inkThreshold(sensitivity: number): number {
  return 0.5 + (sensitivity - 0.5) * 0.6;
}

function sensitivityBias(sensitivity: number): number {
  return 2 - 2 * sensitivity;
}

function describeError(err: unknown): string {
  if (err instanceof Error) return err.message === '' ? err.name : `${err.name}: ${err.message}`;
  return String(err);
}

function plural(n: number, one: string, many: string): string {
  return n === 1 ? `1 ${one}` : `${n} ${many}`;
}

const CROP_PROXY_LONG_EDGE = 512;

const MIN_CROP_EDGE = 64;

const MATTE_ALARM_FRACTION = 0.6;

const MIN_RECTIFIED_EDGE = 8;

function clampInt(v: number, lo: number, hi: number): number {
  return v < lo ? lo : v > hi ? hi : v;
}

function quadEdge(quad: Float32Array, a: number, b: number): number {
  return Math.hypot(quad[b * 2] - quad[a * 2], quad[b * 2 + 1] - quad[a * 2 + 1]);
}

export async function run(
  src: RgbaImage,
  params: TraceParams | TraceParamsInput,
  progress?: ProgressListener,
  cancel: CancellationToken = new CancellationToken(),
  classify = true,
  observe?: StageObserver,
): Promise<TraceResult> {
  const requested = sanitizeTraceParams(params as TraceParamsInput);
  const ctx = new RunContext(progress, cancel, observe);
  const startedAt = Date.now();
  ctx.frames.source = src.width * src.height;
  ctx.frames.proxy = proxyPixels(ctx.frames.source);

  await ctx.begin(STAGE_ORIENT);
  const reported = classify || requested.auto.mode === AutoMode.APPLY;
  const smoothed =
    requested.output.vectorMode !== VectorModeParam.COLOUR_REGIONS &&
    Noise.traceSmoothingRuns(requested.preprocess.denoise, requested.preprocess.denoiseStrength);
  const measuredProfile = reported || smoothed ? profileSource(src) : null;
  const sourceProfile = reported ? measuredProfile : null;
  const decision = autoDecide(sourceProfile, requested);
  for (const note of decision.notes) ctx.note(note);
  const p = decision.params;
  ctx.end(STAGE_ORIENT, src, measuredProfile !== null ? 'on' : 'off');

  await ctx.begin(STAGE_PERSPECTIVE);
  let frame = src;
  if (p.preprocess.perspectiveCorrect) {
    const quad = Geometry.detectDocumentQuad(Color.toGray(src));
    if (quad === null || quad.length !== 8) {
      ctx.note('No page outline was found, so perspective correction was skipped.');
    } else {
      const ordered = Geometry.orderQuad(quad);
      const outW = Math.max(
        MIN_RECTIFIED_EDGE,
        Math.ceil(Math.max(quadEdge(ordered, 0, 1), quadEdge(ordered, 3, 2))),
      );
      const outH = Math.max(
        MIN_RECTIFIED_EDGE,
        Math.ceil(Math.max(quadEdge(ordered, 0, 3), quadEdge(ordered, 1, 2))),
      );
      const dst = Float32Array.from([0, 0, outW - 1, 0, outW - 1, outH - 1, 0, outH - 1]);
      frame = Geometry.warpPerspective(src, Geometry.solveHomography(ordered, dst), outW, outH);
      ctx.note(`Perspective corrected to a ${outW}x${outH} page.`);
    }
  }
  const sourceWidth = frame.width;
  const sourceHeight = frame.height;
  ctx.end(STAGE_PERSPECTIVE, frame, frame !== src ? 'on' : 'off');

  await ctx.begin(STAGE_DOWNSCALE);
  const colourMode = p.output.vectorMode === VectorModeParam.COLOUR_REGIONS;
  const longEdgeTarget = colourMode
    ? Math.min(p.preprocess.workingLongEdge, COLOUR.maxLongEdge)
    : p.preprocess.workingLongEdge;
  const resized = Resample.scaleToLongEdge(frame, longEdgeTarget);
  let working = resized.width === frame.width && resized.height === frame.height ? frame : resized;
  if (working.width !== sourceWidth || working.height !== sourceHeight) {
    ctx.note(
      `Traced at ${working.width}x${working.height} and scaled back to ${sourceWidth}x${sourceHeight}. ` +
        'The vector output is resolution independent, so no detail was lost to the downscale.',
    );
  }
  const uncroppedWidth = working.width;
  const uncroppedHeight = working.height;
  ctx.frames.scaled = working.width * working.height;
  ctx.end(STAGE_DOWNSCALE, working, working !== frame ? 'on' : 'off');

  await ctx.begin(STAGE_NOISE);
  const measured = Noise.estimate(working);
  const blockiness = p.preprocess.deblock && frame === src ? Noise.blockiness(frame) : 0;
  let denoisePlan = Noise.plan(
    p.preprocess.denoise,
    p.preprocess.denoiseStrength,
    measured.sigmaY,
    p.preprocess.medianRadius,
  );
  const deblockApplies =
    p.preprocess.deblock && frame === src && working === frame && Noise.shouldDeblock(blockiness);
  let noise: NoiseReport = {
    sigmaY: measured.sigmaY,
    sigmaCb: measured.sigmaCb,
    sigmaCr: measured.sigmaCr,
    blockiness,
    deblocked: deblockApplies,
    mode: denoisePlan.mode,
    effectiveSigma: denoisePlan.sigma,
  };
  ctx.note(Noise.describe(noise));
  const scaledLongEdge = Math.max(working.width, working.height);
  const q = sanitizeTraceParams({
    ...p,
    cleanup: {
      ...p.cleanup,
      minBlobArea: Noise.effectiveMinBlobArea(p.cleanup.minBlobArea, scaledLongEdge, denoisePlan.sigma),
      closeRadius: Noise.effectiveLength(p.cleanup.closeRadius, scaledLongEdge),
      maxGap: Noise.effectiveLength(p.cleanup.maxGap, scaledLongEdge),
    },
  });
  ctx.end(STAGE_NOISE, null, 'off');

  await ctx.begin(STAGE_MATTE);
  const beforeMatte = working;
  if (p.matte.mode !== MatteMode.NONE) {
    let alpha: GrayF | null = null;
    let which = '';
    if (p.matte.mode === MatteMode.BORDER_FLOOD) {
      alpha = Matte.borderFlood(working, p.matte.tolerance, p.matte.feather);
      which = 'Border flood';
    } else if (p.matte.mode === MatteMode.SALIENCY) {
      alpha = Matte.saliencyMatte(working, p.matte.threshold, p.matte.feather);
      which = 'Saliency';
    } else if (p.matte.mode === MatteMode.SUBJECT) {
      const found = Matte.subjectMatte(working, p.matte.tolerance, p.matte.feather);
      if (found.confident) {
        alpha = found.alpha;
        which = 'Subject';
      } else {
        ctx.note(
          'The subject matte was not sure enough to remove the background, so the whole frame was ' +
            `traced with the background still in it. ${found.reason}`,
        );
      }
    } else {
      ctx.note(
        `Background separation was set to "${String(p.matte.mode)}", which isn't available, ` +
          'so the whole frame was traced.',
      );
    }
    if (alpha !== null) {
      alpha = Matte.holdEdge(alpha);
      let removed = 0;
      for (let i = 0; i < alpha.data.length; i++) if (alpha.data[i] < 0.5) removed++;
      const fraction = removed / alpha.data.length;
      working = Matte.applyMatteRgba(working, alpha, 0xffffffff);
      ctx.note(`${which} matting removed ${Math.round(fraction * 100)}% of the frame.`);
      if (fraction > MATTE_ALARM_FRACTION) {
        ctx.note(
          'That matte removed most of the frame. If part of your artwork is missing, that is where ' +
            'it went, so lower the matte tolerance or turn matting off.',
        );
      }
    }
  }
  if (working !== beforeMatte) {
    const left = Noise.estimate(working).sigmaY;
    denoisePlan = Noise.plan(p.preprocess.denoise, p.preprocess.denoiseStrength, left, p.preprocess.medianRadius);
    noise = { ...noise, mode: denoisePlan.mode, effectiveSigma: denoisePlan.sigma };
    ctx.note(Noise.describeMatted(left, denoisePlan));
  }
  ctx.end(STAGE_MATTE, working, working !== beforeMatte ? String(p.matte.mode) : 'off');

  await ctx.begin(STAGE_CROP);
  let cropX = 0;
  let cropY = 0;
  if (p.auto.mode === AutoMode.APPLY && p.auto.allowCrop) {
    const proxy = Resample.scaleToLongEdge(working, CROP_PROXY_LONG_EDGE);
    const find = Subject.locate(proxy, p.matte.tolerance);
    if (!find.confident) {
      ctx.note(`The working image was not cropped to the subject. ${find.reason}`);
    } else {
      const sxProxy = working.width / proxy.width;
      const syProxy = working.height / proxy.height;
      const x0 = clampInt(Math.floor(find.box.x * sxProxy), 0, working.width - 1);
      const y0 = clampInt(Math.floor(find.box.y * syProxy), 0, working.height - 1);
      const x1 = clampInt(
        Math.ceil((find.box.x + find.box.w) * sxProxy),
        x0 + 1,
        working.width,
      );
      const y1 = clampInt(
        Math.ceil((find.box.y + find.box.h) * syProxy),
        y0 + 1,
        working.height,
      );
      const cw = x1 - x0;
      const ch = y1 - y0;
      if (cw < working.width || ch < working.height) {
        if (cw < MIN_CROP_EDGE || ch < MIN_CROP_EDGE) {
          ctx.note(
            `The detected subject is only ${cw}x${ch} px at the working size, which is too small to ` +
              'trace on its own, so the whole frame was traced instead.',
          );
        } else {
          working = Resample.cropRgba(working, x0, y0, cw, ch);
          cropX = x0;
          cropY = y0;
          ctx.note(
            `Cropped the working image to the detected subject: ${cw}x${ch} px at (${x0}, ${y0}) ` +
              `inside the ${uncroppedWidth}x${uncroppedHeight} frame, so the background no longer ` +
              'pulls the automatic thresholds. The exported coordinates are still in the original ' +
              'frame.',
          );
        }
      }
    }
  }
  const workingWidth = working.width;
  const workingHeight = working.height;
  ctx.frames.working = workingWidth * workingHeight;
  ctx.end(STAGE_CROP, working);

  await ctx.begin(STAGE_CHROMA);
  const chromaApplies = Chroma.applies(noise.sigmaCb, noise.sigmaCr);
  if (chromaApplies) {
    working = Chroma.denoise(working, Chroma.radius(noise.sigmaCb, noise.sigmaCr));
    ctx.note(Chroma.describe(noise.sigmaCb, noise.sigmaCr));
  }
  ctx.end(STAGE_CHROMA, working, chromaApplies ? 'on' : 'off');

  await ctx.begin(STAGE_GRAYSCALE);
  let grey = Color.toGray(working);
  if (p.preprocess.invertInput) grey = Contrast.invert(grey);
  ctx.end(STAGE_GRAYSCALE, grey);

  await ctx.begin(STAGE_DEBLOCK);
  if (deblockApplies) grey = Noise.deblock(grey, measured.sigmaY, cropX, cropY);
  ctx.end(STAGE_DEBLOCK, grey, deblockApplies ? 'on' : 'off');

  await ctx.begin(STAGE_DENOISE);
  const beforeDenoise = grey;
  grey = Noise.apply(grey, denoisePlan);
  ctx.end(STAGE_DENOISE, grey, grey !== beforeDenoise ? Noise.scratchVariant(denoisePlan) : 'off');

  await ctx.begin(STAGE_FLATTEN);
  let flattenVariant = 'off';
  let flattened: Flatten.Lighting | null = null;
  if (p.preprocess.evenLighting !== LightingMode.OFF) {
    const lighting = Flatten.measureGray(grey);
    const forced = p.preprocess.evenLighting === LightingMode.ON;
    flattenVariant = 'measured';
    if (forced || Flatten.uneven(lighting)) {
      grey = Flatten.applyGray(grey, lighting);
      flattened = lighting;
      flattenVariant = 'on';
      ctx.note(Flatten.describe(lighting, forced));
    }
  }
  ctx.end(STAGE_FLATTEN, grey, flattenVariant);

  await ctx.begin(STAGE_CONTRAST);
  const beforeContrast = grey;
  if (!colourMode) {
    grey = Noise.traceSmoothing(
      grey,
      p.preprocess.denoise,
      p.preprocess.denoiseStrength,
      measuredProfile?.kind ?? null,
    );
  }
  if (p.preprocess.claheEnabled) {
    grey = Contrast.clahe(
      grey,
      p.preprocess.claheTiles,
      p.preprocess.claheTiles,
      p.preprocess.claheClip,
    );
  }
  if (p.preprocess.brightness !== 0 || p.preprocess.contrast !== 0) {
    grey = Contrast.brightnessContrast(grey, p.preprocess.brightness, p.preprocess.contrast);
  }
  if (p.preprocess.gamma !== 1) grey = Contrast.gamma(grey, p.preprocess.gamma);
  if (p.preprocess.unsharpAmount > 0) {
    grey = Contrast.unsharpMask(grey, p.preprocess.unsharpSigma, p.preprocess.unsharpAmount);
  }
  const processedGray = grey;
  ctx.end(STAGE_CONTRAST, processedGray, processedGray !== beforeContrast ? 'on' : 'off');

  const sx = uncroppedWidth > 0 ? sourceWidth / uncroppedWidth : 1;
  const sy = uncroppedHeight > 0 ? sourceHeight / uncroppedHeight : 1;
  const m = Mat2D.scale(sx, sy).times(Mat2D.translate(cropX, cropY));
  const widthScale = m.meanScale();
  const { finalMask, dt, styled } = colourMode
    ? await traceColour(ctx, working, p, scaledLongEdge, flattened)
    : await traceLines(
        ctx,
        processedGray,
        p,
        q,
        widthScale,
        measuredProfile?.kind !== 'TEXTURED',
        Noise.effectiveMinBlobArea(p.cleanup.minBlobArea, scaledLongEdge, 0),
      );

  await ctx.begin(STAGE_ASSEMBLE);
  const finalShapes: VecShape[] = new Array<VecShape>(styled.length);
  for (let i = 0; i < styled.length; i++) {
    finalShapes[i] = { path: styled[i].path.transform(m), style: styled[i].style };
  }
  const layer: VecLayer = {
    id: 'trace',
    name: 'Trace',
    shapes: finalShapes,
    visible: true,
    locked: false,
    opacity: 1,
  };
  const traced = new VecDocument(sourceWidth, sourceHeight, [layer], p.output.background);
  ctx.end(STAGE_ASSEMBLE, traced);

  return {
    document: traced,
    preview: finalMask,
    processedGray,
    distanceTransform: dt,
    stages: ctx.stages,
    workingWidth,
    workingHeight,
    cropX,
    cropY,
    sourceWidth,
    sourceHeight,
    rectified: frame !== src,
    profile: sourceProfile,
    appliedParams: p,
    autoSubjectId: decision.applied ? decision.subject?.id ?? '' : '',
    noise,
    notes: ctx.notes,
    totalMillis: Date.now() - startedAt,
    peakBytes: ctx.workingSet.peakBytes,
  };
}

interface TracedShapes {
  readonly finalMask: Mask;
  readonly dt: GrayF | null;
  readonly styled: VecShape[];
}

const LINE_ONLY_STAGES: readonly StageSpec[] = [
  STAGE_EDGE,
  STAGE_BINARISE,
  STAGE_MORPHOLOGY,
  STAGE_BLOBS,
  STAGE_SKELETON,
  STAGE_PRUNE,
  STAGE_BRIDGE,
  STAGE_DISTANCE,
];

async function traceColour(
  ctx: RunContext,
  working: RgbaImage,
  p: TraceParams,
  longEdge: number,
  lighting: Flatten.Lighting | null,
): Promise<TracedShapes> {
  for (const stage of LINE_ONLY_STAGES) {
    await ctx.begin(stage);
    ctx.end(stage, null, 'off');
  }
  await ctx.begin(STAGE_VECTORISE);
  const regions = ColourRegions.trace(
    working,
    {
      colourCount: p.output.colourCount,
      simplify: p.output.simplify,
      fitError: p.output.fitError,
      corner: p.output.corner,
      smoothIterations: p.output.smoothIterations,
    },
    longEdge,
    lighting,
  );
  for (const note of ColourRegions.describe(regions)) ctx.note(note);
  const curves = curveReport(regions.shapes);
  if (curves !== null) ctx.note(curves);
  ctx.end(STAGE_VECTORISE, regions.shapes, 'colour');
  await ctx.begin(STAGE_STYLE);
  const styled = regions.shapes.slice();
  ctx.end(STAGE_STYLE, styled);
  return { finalMask: ColourRegions.boundaryMask(regions), dt: null, styled };
}

async function traceLines(
  ctx: RunContext,
  processedGray: GrayF,
  p: TraceParams,
  q: TraceParams,
  widthScale: number,
  placeEdges: boolean,
  dustFloor: number,
): Promise<TracedShapes> {
  await ctx.begin(STAGE_EDGE);
  const edge = await runEdgeStage(processedGray, p, ctx);
  ctx.end(STAGE_EDGE, edge.mask ?? edge.response, String(p.edge.engine));

  await ctx.begin(STAGE_BINARISE);
  let mask = edge.mask ?? Threshold.fixed(edge.response, edge.threshold, edge.invert);
  ctx.end(STAGE_BINARISE, mask);

  await ctx.begin(STAGE_MORPHOLOGY);
  const beforeMorphology = mask;
  if (q.cleanup.closeRadius > 0) mask = Morphology.close(mask, q.cleanup.closeRadius);
  if (q.cleanup.openRadius > 0) mask = Morphology.open(mask, q.cleanup.openRadius);
  if (q.cleanup.fillHolesUpTo > 0) mask = Components.fillHoles(mask, q.cleanup.fillHolesUpTo);
  ctx.end(STAGE_MORPHOLOGY, mask, mask !== beforeMorphology ? 'on' : 'off');

  await ctx.begin(STAGE_BLOBS);
  const beforeBlobs = mask;
  if (q.cleanup.minBlobArea > 1) {
    const lab = Components.label(mask, 8);
    let droppedBlobs = 0;
    const keep = new Uint8Array(lab.count + 1);
    for (let l = 1; l <= lab.count; l++) {
      const bw = lab.bounds[4 * l + 2] - lab.bounds[4 * l] + 1;
      const bh = lab.bounds[4 * l + 3] - lab.bounds[4 * l + 1] + 1;
      if (lab.area[l] >= q.cleanup.minBlobArea) keep[l] = 1;
      else if (Noise.keepsStroke(lab.area[l], bw > bh ? bw : bh, dustFloor, q.cleanup.minBlobArea)) keep[l] = 1;
      else droppedBlobs++;
    }
    const data = new Uint8Array(mask.size);
    for (let i = 0; i < data.length; i++) {
      const l = lab.labels[i];
      data[i] = l !== 0 && keep[l] !== 0 ? 1 : 0;
    }
    mask = new Mask(mask.width, mask.height, data);
    if (droppedBlobs > 0) {
      ctx.note(
        `Dropped ${plural(droppedBlobs, 'blob', 'blobs')} smaller than ` +
          `${q.cleanup.minBlobArea} px as dust.`,
      );
    }
  }
  if (q.cleanup.removeIsolated) mask = Components.removeIsolated(mask, 1, 8);
  if (q.cleanup.removeBorderTouching) {
    const before = Components.label(mask, 8).count;
    mask = Components.removeBorderTouching(mask);
    const after = Components.label(mask, 8).count;
    if (before !== after) {
      ctx.note(`Removed ${plural(before - after, 'shape', 'shapes')} touching the image border.`);
    }
  }
  if (q.cleanup.keepLargest > 0) {
    const before = Components.label(mask, 8).count;
    if (before > q.cleanup.keepLargest) {
      mask = Components.keepLargest(mask, q.cleanup.keepLargest);
      ctx.note(
        `Kept the ${q.cleanup.keepLargest} largest of ${before} shapes and discarded the rest.`,
      );
    }
  }
  const preSkeletonMask = mask;
  ctx.end(STAGE_BLOBS, mask, mask !== beforeBlobs ? 'on' : 'off');

  const outlineMode = p.output.vectorMode === VectorModeParam.OUTLINE;
  const skeletonize = q.cleanup.skeletonize && !outlineMode;

  await ctx.begin(STAGE_SKELETON);
  const beforeSkeleton = mask;
  if (skeletonize) {
    mask =
      q.cleanup.thinning === ThinningMode.GUO_HALL
        ? Thinning.guoHall(mask)
        : Thinning.zhangSuen(mask);
  }
  ctx.end(STAGE_SKELETON, mask, mask !== beforeSkeleton ? 'on' : 'off');

  await ctx.begin(STAGE_PRUNE);
  const beforePrune = mask;
  if (skeletonize && q.cleanup.pruneSpurs > 0) mask = Thinning.pruneSpurs(mask, q.cleanup.pruneSpurs);
  ctx.end(STAGE_PRUNE, mask, mask !== beforePrune ? 'on' : 'off');

  await ctx.begin(STAGE_BRIDGE);
  const beforeBridge = mask;
  if (q.cleanup.bridgeGaps && q.cleanup.maxGap > 0) {
    if (skeletonize) {
      const before = Thinning.endpoints(mask).length;
      const joined = Thinning.bridgeEndpoints(mask, q.cleanup.maxGap, q.cleanup.maxBridgeAngle);
      if (joined.countTrue() !== mask.countTrue()) mask = joined;
      const after = Thinning.endpoints(mask).length;
      if (after < before) {
        ctx.note(
          `Bridged ${plural(Math.round((before - after) / 2), 'gap', 'gaps')} between stroke ends.`,
        );
      }
    } else {
      const scratch = Thinning.zhangSuen(mask);
      const bridged = Thinning.bridgeEndpoints(
        scratch,
        q.cleanup.maxGap,
        q.cleanup.maxBridgeAngle,
      );
      const added = bridged.subtract(scratch);
      if (added.countTrue() > 0) {
        const thick = Morphology.dilate(added, Math.max(1, q.cleanup.closeRadius));
        mask = mask.or(thick);
        ctx.note('Bridged gaps between region edges so the outlines close.');
      }
    }
  }
  const finalMask = mask;
  ctx.end(STAGE_BRIDGE, finalMask, finalMask !== beforeBridge ? 'on' : 'off');

  await ctx.begin(STAGE_DISTANCE);
  let dt: GrayF | null = null;
  if (!outlineMode) {
    dt = Distance.euclidean(preSkeletonMask, true);
  }
  ctx.end(STAGE_DISTANCE, dt, dt !== null ? 'on' : 'off');

  await ctx.begin(STAGE_VECTORISE);
  const shapes = Vectorize.run(
    finalMask,
    Vectorize.vectorizeParams({
      mode: outlineMode ? Vectorize.VectorMode.OUTLINE : Vectorize.VectorMode.CENTERLINE,
      simplifyEpsilon: p.output.simplify,
      fitError: p.output.fitError,
      cornerThresholdDegrees: p.output.corner,
      smoothIterations: p.output.smoothIterations,
      minPathLength: p.output.minPathLength,
      strokeWidth: p.output.strokeWidth,
      modulateWidth: p.output.modulateWidth,
      widthScale: p.output.widthScale,
      fillRegions: p.output.fillClosed,
    }),
    dt,
    outlineMode || !placeEdges ? null : { gray: processedGray, band: preSkeletonMask },
  );
  const stats = Vectorize.lastRunStats();
  if (stats.dropped > 0) {
    ctx.note(
      `Dropped ${plural(stats.dropped, 'path', 'paths')} shorter than ` +
        `${p.output.minPathLength} px, and kept ${plural(stats.emitted, 'path', 'paths')}.`,
    );
  }
  if (stats.emitted === 0) {
    ctx.note(
      finalMask.countTrue() === 0
        ? 'No ink survived the cleanup stages, so the drawing is empty. Raise the sensitivity or ' +
            'lower the minimum blob area.'
        : 'Ink survived cleanup but no path was long enough to keep, so the drawing is empty. Lower ' +
            'the minimum path length.',
    );
  }
  const curves = curveReport(shapes);
  if (curves !== null) ctx.note(curves);
  ctx.end(STAGE_VECTORISE, shapes, 'on');

  await ctx.begin(STAGE_STYLE);
  const styled: VecShape[] = new Array<VecShape>(shapes.length);
  for (let i = 0; i < shapes.length; i++) {
    const shape = shapes[i];
    const filled = shape.style.fill !== null;
    const style = filled
      ? vecStyle({
          fill: p.output.strokeColor,
          stroke: null,
          fillRule: shape.style.fillRule,
          opacity: 1,
        })
      : vecStyle({
          stroke: p.output.strokeColor,
          strokeWidth: shape.style.strokeWidth * widthScale,
          fill: null,
          cap: LineCap.ROUND,
          join: LineJoin.ROUND,
          opacity: 1,
        });
    const restyled =
      outlineMode && !p.output.fillClosed && filled
        ? vecStyle({
            stroke: p.output.strokeColor,
            strokeWidth: p.output.strokeWidth * widthScale,
            fill: null,
            fillRule: FillRule.EVENODD,
            cap: LineCap.ROUND,
            join: LineJoin.ROUND,
            opacity: 1,
          })
        : style;
    styled[i] = { path: shape.path, style: restyled };
  }
  ctx.end(STAGE_STYLE, styled);
  return { finalMask, dt, styled };
}

interface EdgeOutcome {
  readonly response: GrayF;
  readonly mask: Mask | null;
  readonly threshold: number;
  readonly invert: boolean;
}

function direct(mask: Mask): EdgeOutcome {
  return { response: mask.toGray(), mask, threshold: 0.5, invert: false };
}

async function runEdgeStage(grey: GrayF, p: TraceParams, ctx: RunContext): Promise<EdgeOutcome> {
  const e = p.edge;
  let engine = e.engine;
  if (engine === EdgeEngine.MODEL) {
    const model = e.modelId === '' ? null : edgeModelRegistry.byId(e.modelId);
    let prob: GrayF | null = null;
    if (model === null) {
      ctx.note(
        e.modelId === ''
          ? 'A learned edge model was selected but no model was chosen, so the flow-based FDoG ' +
              'engine ran instead.'
          : `The edge model "${e.modelId}" is not installed on this device, so the flow-based FDoG ` +
              'engine ran instead.',
      );
    } else if (!model.isAvailable) {
      ctx.note(
        `The edge model "${model.displayName}" is installed but not ready to run, so the flow-based ` +
          'FDoG engine ran instead.',
      );
    } else {
      try {
        prob = await model.infer(grey);
      } catch (err) {
        ctx.note(
          `The edge model "${model.displayName}" failed while running (${describeError(err)}), so ` +
            'the flow-based FDoG engine ran instead.',
        );
      }
      if (prob !== null && (prob.width !== grey.width || prob.height !== grey.height)) {
        ctx.note(
          `The edge model "${model.displayName}" returned a ${prob.width}x${prob.height} map for a ` +
            `${grey.width}x${grey.height} image, so its result was discarded and the flow-based ` +
            'FDoG engine ran instead.',
        );
        prob = null;
      }
    }
    if (model !== null && prob !== null) {
      ctx.note(`Edges came from the "${model.displayName}" model.`);
      return { response: prob, mask: null, threshold: 1 - inkThreshold(e.sensitivity), invert: false };
    }
    engine = EdgeEngine.FDOG;
  }
  switch (engine) {
    case EdgeEngine.CANNY: {
      if (e.cannyLow < 0 || e.cannyHigh < 0) {
        return direct(
          EdgeCanny.detectAuto(grey, e.blurSigma, Math.max(0.02, 0.66 * Math.fround(e.sensitivity))),
        );
      }
      return direct(EdgeCanny.detect(grey, e.blurSigma, e.cannyLow, e.cannyHigh));
    }
    case EdgeEngine.XDOG: {
      const density = EdgeDog.xdog(
        grey,
        e.dogSigma,
        e.dogK,
        e.dogTau,
        e.xdogEpsilon,
        e.xdogPhi,
      );
      return { response: density, mask: null, threshold: inkThreshold(e.sensitivity), invert: true };
    }
    case EdgeEngine.ADAPTIVE: {
      if (e.useSauvola) {
        const k = Math.max(0.02, Math.min(0.5, 0.5 - 0.6 * e.sensitivity));
        return direct(Threshold.sauvola(grey, e.adaptiveRadius, k, true));
      }
      return direct(
        Threshold.adaptiveMean(
          grey,
          e.adaptiveRadius,
          e.adaptiveC * sensitivityBias(e.sensitivity),
          true,
        ),
      );
    }
    case EdgeEngine.LOG: {
      return direct(
        EdgeLog.detect(grey, e.logSigma, e.logSlope * sensitivityBias(e.sensitivity)),
      );
    }
    default: {
      const field = EdgeFlow.refineEtf(
        EdgeFlow.structureTensorFlow(grey, e.flow.tensorSigma),
        e.flow.etfIterations,
        e.flow.etfRadius,
      );
      const density = EdgeFlow.fdog(
        grey,
        field,
        e.flow.sigmaC,
        e.flow.sigmaM,
        e.flow.tau,
        e.flow.fdogIterations,
        e.xdogEpsilon,
        e.xdogPhi,
      );
      return { response: density, mask: null, threshold: inkThreshold(e.sensitivity), invert: true };
    }
  }
}

export async function runPreview(
  src: RgbaImage,
  params: TraceParams | TraceParamsInput,
  longEdge = 720,
  cancel: CancellationToken = new CancellationToken(),
): Promise<TraceResult> {
  const base = sanitizeTraceParams(params as TraceParamsInput);
  const preview = sanitizeTraceParams({
    ...base,
    preprocess: { ...base.preprocess, workingLongEdge: longEdge },
  });
  const result = await run(src, preview, undefined, cancel, false);
  return {
    ...result,
    notes: [
      `Preview at ${result.workingWidth}x${result.workingHeight}. The full-resolution trace may find ` +
        'more detail.',
      ...result.notes,
    ],
  };
}
