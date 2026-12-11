import { ENUM_OPTIONS, SPEC_FIELDS, SPEC_UI_GROUPS, type SpecField } from "@/lib/trace/engine/spec.generated";
import type { TraceParams, TraceParamsInput } from "@/lib/trace/traceClient";

export const GROUP_SOURCE = "Source";
export const GROUP_SHARPEN = "Sharpening";
export const GROUP_EDGES = "Edges";
export const GROUP_CLEANUP = "Cleanup";
export const GROUP_OUTPUT = "Output";
export const GROUP_EXPORT = "Export";
export const GROUP_AUTO = "Auto-detect";

export const PARAM_GROUPS: readonly string[] = SPEC_UI_GROUPS;

export interface SliderSpec {
  readonly key: string;
  readonly label: string;
  readonly hint: string;
  readonly group: string;
  readonly min: number;
  readonly max: number;
  readonly step: number;
  readonly integral: boolean;
  readonly read: (p: TraceParams) => number;
  readonly patch: (v: number) => TraceParamsInput;
}

export interface ToggleSpec {
  readonly key: string;
  readonly label: string;
  readonly hint: string;
  readonly group: string;
  readonly read: (p: TraceParams) => boolean;
  readonly patch: (v: boolean) => TraceParamsInput;
}

export interface ChoiceOption {
  readonly value: string;
  readonly label: string;
}

export interface ChoiceSpec {
  readonly key: string;
  readonly label: string;
  readonly hint: string;
  readonly group: string;
  readonly options: readonly ChoiceOption[];
  readonly read: (p: TraceParams) => string;
  readonly patch: (v: string) => TraceParamsInput;
}

function readLeaf(p: TraceParams, key: string): unknown {
  let node: unknown = p;
  for (const part of key.split(".")) {
    if (typeof node !== "object" || node === null) return undefined;
    node = (node as Record<string, unknown>)[part];
  }
  return node;
}

function patchLeaf(key: string, value: unknown): TraceParamsInput {
  const parts = key.split(".");
  let out: unknown = value;
  for (let n = parts.length - 1; n >= 0; n--) out = { [parts[n]]: out };
  return out as TraceParamsInput;
}

function surfaced(field: SpecField): boolean {
  return field.control !== "none";
}

function common(field: SpecField) {
  return {
    key: field.key,
    label: field.label as string,
    hint: field.help as string,
    group: field.uiGroup as string
  };
}

function sliderOf(field: SpecField): SliderSpec {
  const integral = field.type === "int";
  return {
    ...common(field),
    min: field.uiMin as number,
    max: field.uiMax as number,
    step: field.step as number,
    integral,
    read: (p) => readLeaf(p, field.key) as number,
    patch: (v) => patchLeaf(field.key, integral ? Math.round(v) : v)
  };
}

function toggleOf(field: SpecField): ToggleSpec {
  if (field.type === "argbOrNull") {
    return {
      ...common(field),
      read: (p) => readLeaf(p, field.key) !== null,
      patch: (v) => patchLeaf(field.key, v ? field.whenOn : null)
    };
  }
  return {
    ...common(field),
    read: (p) => readLeaf(p, field.key) as boolean,
    patch: (v) => patchLeaf(field.key, v)
  };
}

function choiceOf(field: SpecField): ChoiceSpec {
  return {
    ...common(field),
    options: ENUM_OPTIONS[field.enum as string]
      .filter((option) => option.selectable)
      .map((option) => ({ value: option.value, label: option.label })),
    read: (p) => readLeaf(p, field.key) as string,
    patch: (v) => patchLeaf(field.key, v)
  };
}

const SURFACED: readonly SpecField[] = SPEC_FIELDS.filter(surfaced);

export const SLIDERS: readonly SliderSpec[] = SURFACED.filter((f) => f.control === "slider").map(sliderOf);

export const TOGGLES: readonly ToggleSpec[] = SURFACED.filter((f) => f.control === "toggle").map(toggleOf);

export const CHOICES: readonly ChoiceSpec[] = SURFACED.filter((f) => f.control === "choice").map(choiceOf);

export const ESSENTIAL_KEYS: readonly string[] = SURFACED.filter((f) => f.tier !== "advanced").map((f) => f.key);

const ESSENTIAL_SET = new Set(ESSENTIAL_KEYS);

export function isEssential(key: string): boolean {
  return ESSENTIAL_SET.has(key);
}

export const PARAM_COUNT = SLIDERS.length + TOGGLES.length + CHOICES.length;

export const ADVANCED_COUNT =
  SLIDERS.filter((spec) => !isEssential(spec.key)).length +
  TOGGLES.filter((spec) => !isEssential(spec.key)).length +
  CHOICES.filter((spec) => !isEssential(spec.key)).length;

export function mergeParams(base: TraceParams, over: TraceParamsInput): TraceParamsInput {
  return {
    preprocess: { ...base.preprocess, ...over.preprocess },
    matte: { ...base.matte, ...over.matte },
    edge: { ...base.edge, ...over.edge, flow: { ...base.edge.flow, ...over.edge?.flow } },
    cleanup: { ...base.cleanup, ...over.cleanup },
    output: { ...base.output, ...over.output },
    auto: { ...base.auto, ...over.auto },
    styleId: over.styleId ?? base.styleId
  };
}

export function applyParamPatch(
  base: TraceParams,
  over: TraceParamsInput,
  sanitize: (input: TraceParamsInput) => TraceParams
): TraceParams {
  return sanitize(mergeParams(base, over));
}

export function changedLabels(a: TraceParams, b: TraceParams): string[] {
  const out: string[] = [];
  for (const s of SLIDERS) if (s.read(a) !== s.read(b)) out.push(s.label);
  for (const t of TOGGLES) if (t.read(a) !== t.read(b)) out.push(t.label);
  for (const c of CHOICES) if (c.read(a) !== c.read(b)) out.push(c.label);
  return out;
}

export function changedAdvancedLabels(a: TraceParams, b: TraceParams): string[] {
  return changedLabels(a, b).filter((label) => {
    const spec =
      SLIDERS.find((s) => s.label === label) ??
      TOGGLES.find((t) => t.label === label) ??
      CHOICES.find((c) => c.label === label);
    return spec !== undefined && !isEssential(spec.key);
  });
}

export function formatValue(v: number, step: number): string {
  if (!Number.isFinite(v)) return "0";
  if (step >= 1) return String(Math.round(v));
  const decimals = step >= 0.1 ? 1 : step >= 0.01 ? 2 : 3;
  return v.toFixed(decimals);
}

export function overwriteNotice(source: string, before: TraceParams, after: TraceParams): string | null {
  const overwritten = changedLabels(before, after);
  if (overwritten.length === 0) return null;
  const list = overwritten.join(", ");
  return overwritten.length === 1
    ? `${source} changed one setting: ${list}.`
    : `${source} changed ${overwritten.length} settings: ${list}.`;
}

const FLOW_ONLY = "Only the Flow engine reads this.";
const XDOG_FAMILY = "Only the XDoG and Flow engines read this.";

const ENGINE_ONLY: Readonly<Record<string, { readonly engines: readonly string[]; readonly reason: string }>> = {
  "edge.blurSigma": { engines: ["CANNY"], reason: "Only the Canny engine reads this." },
  "edge.cannyLow": { engines: ["CANNY"], reason: "Only the Canny engine reads this." },
  "edge.cannyHigh": { engines: ["CANNY"], reason: "Only the Canny engine reads this." },
  "edge.flow.sigmaM": { engines: ["FDOG"], reason: FLOW_ONLY },
  "edge.flow.tensorSigma": { engines: ["FDOG"], reason: FLOW_ONLY },
  "edge.flow.etfIterations": { engines: ["FDOG"], reason: FLOW_ONLY },
  "edge.flow.etfRadius": { engines: ["FDOG"], reason: FLOW_ONLY },
  "edge.flow.sigmaC": { engines: ["FDOG"], reason: FLOW_ONLY },
  "edge.flow.tau": { engines: ["FDOG"], reason: FLOW_ONLY },
  "edge.flow.fdogIterations": { engines: ["FDOG"], reason: FLOW_ONLY },
  "edge.xdogPhi": { engines: ["XDOG", "FDOG"], reason: XDOG_FAMILY },
  "edge.xdogEpsilon": { engines: ["XDOG", "FDOG"], reason: XDOG_FAMILY },
  "edge.dogSigma": { engines: ["XDOG", "FDOG"], reason: XDOG_FAMILY },
  "edge.dogK": { engines: ["XDOG", "FDOG"], reason: XDOG_FAMILY },
  "edge.dogTau": { engines: ["XDOG", "FDOG"], reason: XDOG_FAMILY },
  "edge.adaptiveRadius": { engines: ["ADAPTIVE"], reason: "Only the Adaptive threshold engine reads this." },
  "edge.adaptiveC": { engines: ["ADAPTIVE"], reason: "Only the Adaptive threshold engine reads this." },
  "edge.useSauvola": { engines: ["ADAPTIVE"], reason: "Only the Adaptive threshold engine reads this." },
  "edge.logSigma": { engines: ["LOG"], reason: "Only the Laplacian engine reads this." },
  "edge.logSlope": { engines: ["LOG"], reason: "Only the Laplacian engine reads this." }
};

const COLOUR_ONLY = "Only colour regions use this.";
const NOT_IN_COLOUR = "Not used by colour regions.";
const COLOUR_UNUSED = new Set([
  "output.strokeWidth",
  "output.modulateWidth",
  "output.widthScale",
  "output.minPathLength",
  "output.fillClosed"
]);

export function colourInactiveReason(key: string, params: TraceParams): string | null {
  const colour = params.output.vectorMode === "COLOUR_REGIONS";
  if (key === "output.colourCount") return colour ? null : COLOUR_ONLY;
  if (!colour) return null;
  return key.startsWith("edge.") || key.startsWith("cleanup.") || COLOUR_UNUSED.has(key) ? NOT_IN_COLOUR : null;
}

export function inactiveReason(key: string, params: TraceParams): string | null {
  const colourReason = colourInactiveReason(key, params);
  if (colourReason !== null || key === "output.colourCount") return colourReason;
  const engine = params.edge.engine;
  const outline = params.output.vectorMode === "OUTLINE";
  const only = ENGINE_ONLY[key];
  if (only !== undefined) return only.engines.includes(engine) ? null : only.reason;
  switch (key) {
    case "preprocess.medianRadius":
      return params.preprocess.denoise === "MEDIAN" ? null : "Only the Median noise filter reads this.";
    case "matte.tolerance":
      return params.matte.mode === "BORDER_FLOOD" ? null : "Only the border-flood matte reads this.";
    case "matte.threshold":
      return params.matte.mode === "SALIENCY" ? null : "Only the salient-subject matte reads this.";
    case "matte.feather":
      return params.matte.mode === "NONE" ? "The background matte is None." : null;
    case "output.widthScale":
      if (outline) return "Outline mode traces the edge of a region, so there is no centre line to vary.";
      return params.output.modulateWidth ? null : "“Pen pressure (variable width)” is off.";
    case "output.modulateWidth":
      return outline ? "Outline mode traces the edge of a region, so there is no centre line to vary." : null;
    case "cleanup.skeletonize":
      return outline ? "Outline mode traces the edge of a region, so nothing is thinned." : null;
    case "cleanup.pruneSpurs":
      if (!params.cleanup.skeletonize) return "“Reduce ink to centrelines” is off, so there is no skeleton to prune.";
      return outline ? "Outline mode traces the edge of a region, so nothing is thinned." : null;
    case "cleanup.maxGap":
      return params.cleanup.bridgeGaps ? null : "“Bridge stroke ends” is off.";
    case "preprocess.claheClip":
      return params.preprocess.claheEnabled ? null : "“Equalise local contrast” is off.";
    case "preprocess.unsharpSigma":
      return params.preprocess.unsharpAmount > 0 ? null : "“Sharpen amount” is 0.";
    case "preprocess.denoiseStrength":
      return params.preprocess.denoise === "NONE" ? "Noise removal is set to None." : null;
    default:
      return null;
  }
}
