import { SourceKind, SourceProfile, confidenceOfProfile, kindOf, nameOf } from './classify';
import {
  AutoMode,
  AutoParams,
  DenoiseMode,
  KNOB_NAMES,
  MatteMode,
  TraceParams,
  TraceParamsInput,
  knobsChangedBetween,
  restoreHandTuned,
  sanitizeTraceParams,
  expandLeaves,
  withOverrides,
} from './params';
import { SUBJECT_SPECS, SUGGESTIONS } from './spec.generated';

export interface SubjectPreset {
  readonly id: string;
  readonly name: string;
  readonly hint: string;
  readonly overrides: TraceParamsInput;
  readonly separatesSubject: boolean;
  readonly adjust: (p: TraceParams) => TraceParams;
}

function subject(
  id: string,
  name: string,
  hint: string,
  over: TraceParamsInput,
  separates = false,
): SubjectPreset {
  return {
    id,
    name,
    hint,
    overrides: over,
    separatesSubject: separates,
    adjust: (p: TraceParams): TraceParams => {
      const next = withOverrides(p, { ...over, styleId: p.styleId });
      return separates && next.matte.mode === MatteMode.NONE
        ? withOverrides(next, { matte: { mode: MatteMode.SUBJECT } })
        : next;
    },
  };
}

export const ALL: readonly SubjectPreset[] = SUBJECT_SPECS.map((spec) =>
  subject(spec.id, spec.name, spec.hint, expandLeaves(spec.overrides), spec.separatesSubject),
);

const BY_ID = new Map<string, SubjectPreset>(ALL.map((s) => [s.id, s]));

export function byId(id: string): SubjectPreset | null {
  return BY_ID.get(id.trim()) ?? null;
}

export function defaultSubject(): SubjectPreset {
  return byId('photo') ?? ALL[0];
}

export function suggestFor(profile: SourceProfile): SubjectPreset {
  switch (kindOf(profile)) {
    case SourceKind.LINE_ART:
      return pick(SUGGESTIONS.LINE_ART);
    case SourceKind.FLAT_GRAPHIC:
      return pick(SUGGESTIONS.FLAT_GRAPHIC);
    case SourceKind.TEXTURED:
      return profile.saturationSpread < SUGGESTIONS.textureColourSplit
        ? pick(SUGGESTIONS.TEXTURED_GREY)
        : pick(SUGGESTIONS.TEXTURED_COLOUR);
    case SourceKind.SMOOTH_OBJECT:
      return pick(SUGGESTIONS.SMOOTH_OBJECT);
    default:
      return pick(SUGGESTIONS.PHOTOGRAPH);
  }
}

function pick(id: string): SubjectPreset {
  return byId(id) ?? ALL[0];
}

export interface AutoDecision {
  readonly params: TraceParams;
  readonly applied: boolean;
  readonly kind: SourceKind;
  readonly confidence: number;
  readonly subject: SubjectPreset | null;
  readonly notes: readonly string[];
}

function preserveIdentity(before: TraceParams, after: TraceParams): TraceParams {
  return {
    ...after,
    edge: { ...after.edge, engine: before.edge.engine },
    output: {
      ...after.output,
      vectorMode: before.output.vectorMode,
      fillClosed: before.output.fillClosed,
    },
    auto: before.auto,
    styleId: before.styleId,
  };
}

function matteMode(params: TraceParams, auto: AutoParams, profile: SourceProfile): MatteMode {
  if (params.matte.mode !== MatteMode.NONE) return params.matte.mode;
  if (auto.allowMatte && profile.separableSubject === true) return MatteMode.SUBJECT;
  return MatteMode.NONE;
}

function denoiseName(mode: DenoiseMode): string {
  switch (mode) {
    case DenoiseMode.AUTO:
      return 'automatic';
    case DenoiseMode.NONE:
      return 'off';
    case DenoiseMode.BILATERAL:
      return 'bilateral';
    case DenoiseMode.MEDIAN:
      return 'median';
    default:
      return 'anisotropic diffusion';
  }
}

function describeChanges(before: TraceParams, after: TraceParams): string[] {
  const out: string[] = [];
  if (before.preprocess.denoise !== after.preprocess.denoise) {
    out.push(`the noise filter (${denoiseName(after.preprocess.denoise)})`);
  } else if (before.preprocess.denoiseStrength !== after.preprocess.denoiseStrength) {
    out.push('the denoising strength');
  }
  if (before.preprocess.claheEnabled !== after.preprocess.claheEnabled) {
    out.push(after.preprocess.claheEnabled ? 'local contrast, now on' : 'local contrast, now off');
  }
  if (before.preprocess.claheClip !== after.preprocess.claheClip) out.push('the contrast limit');
  if (before.preprocess.workingLongEdge !== after.preprocess.workingLongEdge) {
    out.push(`the working resolution (${after.preprocess.workingLongEdge} px)`);
  }
  if (before.preprocess.perspectiveCorrect !== after.preprocess.perspectiveCorrect) {
    out.push('perspective correction');
  }
  if (before.matte.mode !== after.matte.mode) out.push('background separation');
  out.push(...knobsChangedBetween(before, after));
  if (before.output.smoothIterations !== after.output.smoothIterations) out.push('path smoothing');
  if (before.output.fitError !== after.output.fitError) out.push('the curve fitting tolerance');
  if (
    before.cleanup.closeRadius !== after.cleanup.closeRadius ||
    before.cleanup.maxGap !== after.cleanup.maxGap
  ) {
    out.push('gap closing');
  }
  if (before.cleanup.pruneSpurs !== after.cleanup.pruneSpurs) out.push('spur pruning');
  if (before.cleanup.skeletonize !== after.cleanup.skeletonize) out.push('centreline thinning');
  const flowKeys = Object.keys(before.edge.flow) as (keyof TraceParams['edge']['flow'])[];
  if (flowKeys.some((k) => before.edge.flow[k] !== after.edge.flow[k])) {
    out.push('the flow field');
  }
  return out;
}

function list(items: readonly string[]): string {
  if (items.length === 0) return 'nothing';
  if (items.length === 1) return items[0];
  if (items.length === 2) return `${items[0]} and ${items[1]}`;
  return `${items.slice(0, -1).join(', ')} and ${items[items.length - 1]}`;
}

function percent(v: number): number {
  if (!Number.isFinite(v)) return 0;
  const p = Math.round(v * 100);
  return p < 0 ? 0 : p > 100 ? 100 : p;
}

export function autoDecide(profile: SourceProfile | null, params: TraceParams): AutoDecision {
  const auto = params.auto;
  if (auto.mode === AutoMode.OFF) {
    return {
      params,
      applied: false,
      kind: SourceKind.UNKNOWN,
      confidence: 0,
      subject: null,
      notes: [],
    };
  }
  if (profile === null) {
    return {
      params,
      applied: false,
      kind: SourceKind.UNKNOWN,
      confidence: 0,
      subject: null,
      notes: [
        'Auto-detection was switched on but this trace did not classify the source, so nothing was ' +
          'detected and no setting was changed.',
      ],
    };
  }

  const kind = profile.kind ?? SourceKind.UNKNOWN;
  const confidence = confidenceOfProfile(profile);
  const name = nameOf(kind);
  const sure = percent(confidence);

  if (auto.subjectId.length > 0) {
    const chosen = byId(auto.subjectId);
    return {
      params,
      applied: false,
      kind,
      confidence,
      subject: chosen,
      notes: [
        `Auto-detection read this as ${name} (${sure}% sure) but you had already chosen ` +
          `"${chosen?.name ?? auto.subjectId}", so your choice was kept and nothing was changed.`,
      ],
    };
  }

  if (kind === SourceKind.UNKNOWN) {
    return {
      params,
      applied: false,
      kind,
      confidence,
      subject: null,
      notes: [
        'Auto-detection found nothing in this frame it could classify, so every setting was left ' +
          'exactly as you had it.',
      ],
    };
  }
  if (confidence < auto.minConfidence) {
    return {
      params,
      applied: false,
      kind,
      confidence,
      subject: null,
      notes: [
        `Auto-detection was not sure enough to act — its best guess was ${name} at ${sure}% and it ` +
          `needs ${percent(auto.minConfidence)}% — so every setting was left exactly as you had it. ` +
          'Pick a subject by hand if that guess was right.',
      ],
    };
  }

  const subject = suggestFor(profile);
  const adjusted = preserveIdentity(params, subject.adjust(params));
  const matted = { ...adjusted, matte: { ...adjusted.matte, mode: matteMode(params, auto, profile) } };
  const restored = sanitizeTraceParams(restoreHandTuned(params, matted, auto.handTuned));

  const changed = describeChanges(params, restored);
  const kept = auto.handTuned.filter((n) => KNOB_NAMES.includes(n));
  const notes: string[] = [];
  notes.push(
    changed.length === 0
      ? `Auto-detection read this as ${name} (${sure}% sure) and chose "${subject.name}", which ` +
          'asked for nothing your settings did not already do.'
      : `Auto-detection read this as ${name} (${sure}% sure) and applied "${subject.name}", which ` +
          `changed ${list(changed)}.`,
  );
  if (kept.length > 0) {
    notes.push(
      `It left ${list(kept)} exactly as you set ${kept.length === 1 ? 'it' : 'them'} by hand.`,
    );
  }
  if (auto.mode === AutoMode.SUGGEST) {
    return {
      params,
      applied: false,
      kind,
      confidence,
      subject,
      notes: [
        'Auto-detection is set to suggest only, so nothing below was actually changed.',
        ...notes,
      ],
    };
  }
  return { params: restored, applied: true, kind, confidence, subject, notes };
}
