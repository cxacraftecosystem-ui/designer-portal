import {
  AUTO_THRESHOLD,
  AutoMode,
  ColourCount,
  DEFAULT_AUTO_MODE,
  DenoiseMode,
  EdgeEngine,
  ENUM_TABLES,
  KNOB_NAMES,
  Knobs,
  Limits,
  LightingMode,
  MatteMode,
  SPEC_FIELDS,
  ThinningMode,
  VectorModeParam,
  XDOG_EPSILON_DEFAULT,
  type SpecField,
} from './spec.generated';

export {
  AUTO_THRESHOLD,
  AutoMode,
  ColourCount,
  DEFAULT_AUTO_MODE,
  DenoiseMode,
  EdgeEngine,
  KNOB_NAMES,
  Knobs,
  Limits,
  LightingMode,
  MatteMode,
  ThinningMode,
  VectorModeParam,
  XDOG_EPSILON_DEFAULT,
};

function f(v: unknown, lo: number, hi: number, fallback: number): number {
  if (typeof v !== 'number' || !Number.isFinite(v)) return fallback;
  return v < lo ? lo : v > hi ? hi : v;
}

function i(v: unknown, lo: number, hi: number, fallback: number): number {
  if (typeof v !== 'number' || !Number.isFinite(v)) return fallback;
  const t = Math.trunc(v);
  return t < lo ? lo : t > hi ? hi : t;
}

function bool(v: unknown, fallback: boolean): boolean {
  return typeof v === 'boolean' ? v : fallback;
}

function enumOf<T extends Record<string, string>>(
  table: T,
  v: unknown,
  fallback: T[keyof T],
): T[keyof T] {
  if (typeof v === 'string' && Object.prototype.hasOwnProperty.call(table, v)) {
    return table[v] as T[keyof T];
  }
  return fallback;
}

function colour(v: unknown, fallback: number): number {
  if (typeof v !== 'number' || !Number.isFinite(v)) return fallback;
  return Math.trunc(v) >>> 0;
}

function nullableColour(v: unknown, fallback: number | null): number | null {
  if (v === null) return null;
  if (typeof v !== 'number' || !Number.isFinite(v)) return fallback;
  return Math.trunc(v) >>> 0;
}

function text(v: unknown, fallback: string): string {
  return typeof v === 'string' ? v.trim() : fallback;
}

export interface PreprocessParams {
  readonly autoOrient: boolean;
  readonly perspectiveCorrect: boolean;
  readonly workingLongEdge: number;
  readonly denoise: DenoiseMode;
  readonly denoiseStrength: number;
  readonly deblock: boolean;
  readonly medianRadius: number;
  readonly evenLighting: LightingMode;
  readonly claheEnabled: boolean;
  readonly claheClip: number;
  readonly claheTiles: number;
  readonly brightness: number;
  readonly contrast: number;
  readonly gamma: number;
  readonly unsharpAmount: number;
  readonly unsharpSigma: number;
  readonly invertInput: boolean;
}

export interface MatteParams {
  readonly mode: MatteMode;
  readonly tolerance: number;
  readonly feather: number;
  readonly threshold: number;
}

export interface FlowSettings {
  readonly tensorSigma: number;
  readonly etfIterations: number;
  readonly etfRadius: number;
  readonly sigmaC: number;
  readonly sigmaM: number;
  readonly tau: number;
  readonly fdogIterations: number;
}

export interface EdgeParams {
  readonly engine: EdgeEngine;
  readonly sensitivity: number;
  readonly blurSigma: number;
  readonly cannyLow: number;
  readonly cannyHigh: number;
  readonly dogSigma: number;
  readonly dogK: number;
  readonly dogTau: number;
  readonly xdogEpsilon: number;
  readonly xdogPhi: number;
  readonly flow: FlowSettings;
  readonly adaptiveRadius: number;
  readonly adaptiveC: number;
  readonly useSauvola: boolean;
  readonly logSigma: number;
  readonly logSlope: number;
  readonly modelId: string;
}

export interface CleanupParams {
  readonly minBlobArea: number;
  readonly removeIsolated: boolean;
  readonly closeRadius: number;
  readonly openRadius: number;
  readonly bridgeGaps: boolean;
  readonly maxGap: number;
  readonly maxBridgeAngle: number;
  readonly skeletonize: boolean;
  readonly thinning: ThinningMode;
  readonly pruneSpurs: number;
  readonly fillHolesUpTo: number;
  readonly keepLargest: number;
  readonly removeBorderTouching: boolean;
}

export interface OutputParams {
  readonly vectorMode: VectorModeParam;
  readonly colourCount: ColourCount;
  readonly simplify: number;
  readonly fitError: number;
  readonly corner: number;
  readonly smoothIterations: number;
  readonly strokeWidth: number;
  readonly modulateWidth: boolean;
  readonly widthScale: number;
  readonly minPathLength: number;
  readonly strokeColor: number;
  readonly background: number | null;
  readonly fillClosed: boolean;
}

export interface AutoParams {
  readonly mode: AutoMode;
  readonly subjectId: string;
  readonly handTuned: readonly string[];
  readonly minConfidence: number;
  readonly allowMatte: boolean;
  readonly allowCrop: boolean;
}

export interface TraceParams {
  readonly preprocess: PreprocessParams;
  readonly matte: MatteParams;
  readonly edge: EdgeParams;
  readonly cleanup: CleanupParams;
  readonly output: OutputParams;
  readonly auto: AutoParams;
  readonly styleId: string;
}

export type PreprocessParamsInput = Partial<PreprocessParams>;
export type MatteParamsInput = Partial<MatteParams>;
export type FlowSettingsInput = Partial<FlowSettings>;
export type EdgeParamsInput = Partial<Omit<EdgeParams, 'flow'>> & { flow?: FlowSettingsInput };
export type CleanupParamsInput = Partial<CleanupParams>;
export type OutputParamsInput = Partial<OutputParams>;
export type AutoParamsInput = Partial<AutoParams>;
export interface TraceParamsInput {
  preprocess?: PreprocessParamsInput;
  matte?: MatteParamsInput;
  edge?: EdgeParamsInput;
  cleanup?: CleanupParamsInput;
  output?: OutputParamsInput;
  auto?: AutoParamsInput;
  styleId?: string;
}

const FIELDS_BY_GROUP = new Map<string, SpecField[]>();
for (const field of SPEC_FIELDS) {
  const list = FIELDS_BY_GROUP.get(field.group);
  if (list === undefined) FIELDS_BY_GROUP.set(field.group, [field]);
  else list.push(field);
}

function fieldsOf(group: string): readonly SpecField[] {
  return FIELDS_BY_GROUP.get(group) ?? [];
}

function defaultsOf(group: string): Record<string, unknown> {
  const out: Record<string, unknown> = {};
  for (const field of fieldsOf(group)) out[field.name] = field.type === 'nameSet' ? [] : field.default;
  return out;
}

function nameSet(v: unknown): string[] {
  const seen = new Set<string>();
  for (const name of Array.isArray(v) ? v : []) {
    if (typeof name !== 'string') continue;
    const t = name.trim();
    if (t.length > 0) seen.add(t);
  }
  return Array.from(seen);
}

function leaf(field: SpecField, v: unknown): unknown {
  const lo = field.min ?? 0;
  const hi = field.max ?? 0;
  switch (field.type) {
    case 'bool':
      return bool(v, field.default as boolean);
    case 'int':
      return i(v, lo, hi, field.default as number);
    case 'float':
      if (field.autoBelow === true) {
        if (typeof v !== 'number' || !Number.isFinite(v) || v < lo) return field.default;
        return v > hi ? hi : v;
      }
      return f(v, lo, hi, field.default as number);
    case 'enum':
      return enumOf(ENUM_TABLES[field.enum as string], v, field.default as string);
    case 'string':
      return text(v, field.default as string);
    case 'argb':
      return colour(v, field.default as number);
    case 'argbOrNull':
      return nullableColour(v, field.default as number | null);
    default:
      return nameSet(v);
  }
}

function sanitizeGroup(group: string, input: object): Record<string, unknown> {
  const raw = input as Record<string, unknown>;
  const out: Record<string, unknown> = {};
  for (const field of fieldsOf(group)) out[field.name] = leaf(field, raw[field.name]);
  return out;
}

export function defaultPreprocessParams(): PreprocessParams {
  return defaultsOf('preprocess') as unknown as PreprocessParams;
}

export function sanitizePreprocessParams(p: PreprocessParamsInput = {}): PreprocessParams {
  return sanitizeGroup('preprocess', p) as unknown as PreprocessParams;
}

export function defaultMatteParams(): MatteParams {
  return defaultsOf('matte') as unknown as MatteParams;
}

export function sanitizeMatteParams(p: MatteParamsInput = {}): MatteParams {
  return sanitizeGroup('matte', p) as unknown as MatteParams;
}

export function defaultFlowSettings(): FlowSettings {
  return defaultsOf('edge.flow') as unknown as FlowSettings;
}

export function sanitizeFlowSettings(p: FlowSettingsInput = {}): FlowSettings {
  return sanitizeGroup('edge.flow', p) as unknown as FlowSettings;
}

export function defaultEdgeParams(): EdgeParams {
  return { ...defaultsOf('edge'), flow: defaultFlowSettings() } as unknown as EdgeParams;
}

export function sanitizeEdgeParams(p: EdgeParamsInput = {}): EdgeParams {
  const out = sanitizeGroup('edge', p) as Record<string, unknown>;
  let lo = out.cannyLow as number;
  let hi = out.cannyHigh as number;
  if (lo >= 0 && hi >= 0 && lo > hi) {
    const t = lo;
    lo = hi;
    hi = t;
  }
  return { ...out, cannyLow: lo, cannyHigh: hi, flow: sanitizeFlowSettings(p.flow) } as unknown as EdgeParams;
}

export function defaultCleanupParams(): CleanupParams {
  return defaultsOf('cleanup') as unknown as CleanupParams;
}

export function sanitizeCleanupParams(p: CleanupParamsInput = {}): CleanupParams {
  return sanitizeGroup('cleanup', p) as unknown as CleanupParams;
}

export function defaultOutputParams(): OutputParams {
  return defaultsOf('output') as unknown as OutputParams;
}

export function sanitizeOutputParams(p: OutputParamsInput = {}): OutputParams {
  return sanitizeGroup('output', p) as unknown as OutputParams;
}

export function defaultAutoParams(): AutoParams {
  return defaultsOf('auto') as unknown as AutoParams;
}

export function sanitizeAutoParams(p: AutoParamsInput = {}): AutoParams {
  return sanitizeGroup('auto', p) as unknown as AutoParams;
}

export function restoreHandTuned(
  user: TraceParams,
  applied: TraceParams,
  names: readonly string[],
): TraceParams {
  if (names.length === 0) return applied;
  const set = new Set(names);
  const edge = set.has(Knobs.EDGE_SENSITIVITY)
    ? { ...applied.edge, sensitivity: user.edge.sensitivity }
    : applied.edge;
  const cleanup = set.has(Knobs.MIN_BLOB_AREA)
    ? { ...applied.cleanup, minBlobArea: user.cleanup.minBlobArea }
    : applied.cleanup;
  const output = {
    ...applied.output,
    strokeWidth: set.has(Knobs.STROKE_WIDTH) ? user.output.strokeWidth : applied.output.strokeWidth,
    simplify: set.has(Knobs.SIMPLIFY) ? user.output.simplify : applied.output.simplify,
    corner: set.has(Knobs.CORNER) ? user.output.corner : applied.output.corner,
    minPathLength: set.has(Knobs.MIN_PATH_LENGTH)
      ? user.output.minPathLength
      : applied.output.minPathLength,
  };
  return { ...applied, edge, cleanup, output };
}

export function knobsChangedBetween(a: TraceParams, b: TraceParams): string[] {
  const out: string[] = [];
  if (a.edge.sensitivity !== b.edge.sensitivity) out.push(Knobs.EDGE_SENSITIVITY);
  if (a.output.strokeWidth !== b.output.strokeWidth) out.push(Knobs.STROKE_WIDTH);
  if (a.output.simplify !== b.output.simplify) out.push(Knobs.SIMPLIFY);
  if (a.output.corner !== b.output.corner) out.push(Knobs.CORNER);
  if (a.output.minPathLength !== b.output.minPathLength) out.push(Knobs.MIN_PATH_LENGTH);
  if (a.cleanup.minBlobArea !== b.cleanup.minBlobArea) out.push(Knobs.MIN_BLOB_AREA);
  return out;
}

export function defaultTraceParams(): TraceParams {
  return {
    preprocess: defaultPreprocessParams(),
    matte: defaultMatteParams(),
    edge: defaultEdgeParams(),
    cleanup: defaultCleanupParams(),
    output: defaultOutputParams(),
    auto: defaultAutoParams(),
    styleId: Limits.DEFAULT_STYLE_ID,
  };
}

export function sanitizeTraceParams(p: TraceParamsInput = {}): TraceParams {
  const styleId = text(p.styleId, Limits.DEFAULT_STYLE_ID);
  return {
    preprocess: sanitizePreprocessParams(p.preprocess),
    matte: sanitizeMatteParams(p.matte),
    edge: sanitizeEdgeParams(p.edge),
    cleanup: sanitizeCleanupParams(p.cleanup),
    output: sanitizeOutputParams(p.output),
    auto: sanitizeAutoParams(p.auto),
    styleId: styleId.length === 0 ? Limits.DEFAULT_STYLE_ID : styleId,
  };
}

export function withOverrides(base: TraceParams, over: TraceParamsInput): TraceParams {
  return sanitizeTraceParams({
    preprocess: { ...base.preprocess, ...over.preprocess },
    matte: { ...base.matte, ...over.matte },
    edge: { ...base.edge, ...over.edge, flow: { ...base.edge.flow, ...over.edge?.flow } },
    cleanup: { ...base.cleanup, ...over.cleanup },
    output: { ...base.output, ...over.output },
    auto: { ...base.auto, ...over.auto },
    styleId: over.styleId ?? base.styleId,
  });
}

export function expandLeaves(flat: Readonly<Record<string, unknown>>): TraceParamsInput {
  const root: Record<string, unknown> = {};
  for (const [key, value] of Object.entries(flat)) {
    const parts = key.split('.');
    let node = root;
    for (let n = 0; n < parts.length - 1; n++) {
      const next = node[parts[n]];
      if (typeof next === 'object' && next !== null) {
        node = next as Record<string, unknown>;
      } else {
        const made: Record<string, unknown> = {};
        node[parts[n]] = made;
        node = made;
      }
    }
    node[parts[parts.length - 1]] = value;
  }
  return root as TraceParamsInput;
}
