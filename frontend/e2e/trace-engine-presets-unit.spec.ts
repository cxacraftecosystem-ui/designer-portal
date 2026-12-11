import { mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";

import { expect, test } from "@playwright/test";

import {
  AUTO_THRESHOLD,
  AutoMode,
  DEFAULT_AUTO_MODE,
  DenoiseMode,
  EdgeEngine,
  KNOB_NAMES,
  Limits,
  MatteMode,
  ThinningMode,
  VectorModeParam,
  XDOG_EPSILON_DEFAULT,
  defaultTraceParams,
  sanitizeTraceParams,
  type TraceParams,
  type TraceParamsInput
} from "@/lib/trace/engine/params";
import * as Styles from "@/lib/trace/engine/styles";
import * as Subjects from "@/lib/trace/engine/subjects";
import { SourceKind, type SourceProfile } from "@/lib/trace/engine/classify";

const GOLDEN = join(__dirname, "..", "..", "trace-engine", "presets.golden.json");
const WRITE = process.env.TRACE_GOLDEN_WRITE === "1";
const SUBJECT_BASE_STYLE = "pencil-sketch";
const EXTREME = 1_000_000_000;

type Leaf = number | string | boolean | null;
type Flat = Record<string, Leaf>;

function flatten(value: unknown, prefix = "", out: Flat = {}): Flat {
  if (Array.isArray(value)) {
    out[prefix] = value.map(String).join(",");
    return out;
  }
  if (value !== null && typeof value === "object") {
    for (const key of Object.keys(value).sort()) {
      flatten((value as Record<string, unknown>)[key], prefix ? `${prefix}.${key}` : key, out);
    }
    return out;
  }
  out[prefix] = value as Leaf;
  return out;
}

function withEveryNumber(value: unknown, n: number): unknown {
  if (typeof value === "number") return n;
  if (Array.isArray(value) || value === null || typeof value !== "object") return value;
  const out: Record<string, unknown> = {};
  for (const [k, v] of Object.entries(value)) out[k] = withEveryNumber(v, n);
  return out;
}

function sorted(flat: Flat): Flat {
  const out: Flat = {};
  for (const key of Object.keys(flat).sort()) out[key] = flat[key];
  return out;
}

function snapshot(): unknown {
  const defaults = defaultTraceParams();
  const base = Styles.byId(SUBJECT_BASE_STYLE)!.params;
  return {
    format: "trace-engine-presets@1",
    enums: {
      AutoMode: Object.values(AutoMode),
      DenoiseMode: Object.values(DenoiseMode),
      EdgeEngine: Object.values(EdgeEngine),
      MatteMode: Object.values(MatteMode),
      ThinningMode: Object.values(ThinningMode),
      VectorModeParam: Object.values(VectorModeParam)
    },
    limits: sorted({ ...Limits, AUTO_THRESHOLD, XDOG_EPSILON_DEFAULT, DEFAULT_AUTO_MODE }),
    knobs: [...KNOB_NAMES],
    defaults: flatten(defaults),
    low: flatten(sanitizeTraceParams(withEveryNumber(defaults, -EXTREME) as TraceParamsInput)),
    high: flatten(sanitizeTraceParams(withEveryNumber(defaults, EXTREME) as TraceParamsInput)),
    styleGroups: Styles.groups(),
    styles: Styles.ALL.map((s) => ({
      id: s.id,
      name: s.name,
      group: s.group,
      description: s.description,
      params: flatten(s.params)
    })),
    subjectBaseStyle: SUBJECT_BASE_STYLE,
    subjects: Subjects.ALL.map((s) => ({
      id: s.id,
      name: s.name,
      hint: s.hint,
      separatesSubject: s.separatesSubject,
      onDefaults: flatten(s.adjust(defaults)),
      onBase: flatten(s.adjust(base))
    }))
  };
}

function profile(kind: SourceKind, saturationSpread: number): SourceProfile {
  return { kind, saturationSpread } as unknown as SourceProfile;
}

test("the shared golden is exactly what this engine produces", () => {
  const now = `${JSON.stringify(snapshot(), null, 2)}\n`;
  if (WRITE) {
    mkdirSync(dirname(GOLDEN), { recursive: true });
    writeFileSync(GOLDEN, now);
  }
  expect(JSON.parse(readFileSync(GOLDEN, "utf8"))).toEqual(JSON.parse(now));
});

test("both engines carry the same twelve subjects, with the carving split and metalwork", () => {
  expect(Subjects.ALL.map((s) => s.id)).toEqual([
    "painting",
    "pottery",
    "textile",
    "jewellery",
    "sculpture",
    "architecture",
    "logo",
    "sketch",
    "photo",
    "wood-carving",
    "stone-carving",
    "metalwork"
  ]);
  expect(Subjects.byId("carving")).toBeNull();
  expect(Subjects.byId("  metalwork ")?.name).toBe("Metalwork");
  expect(Subjects.defaultSubject().id).toBe("photo");
  expect(Subjects.ALL.filter((s) => s.separatesSubject).map((s) => s.id)).toEqual([
    "pottery",
    "jewellery",
    "sculpture",
    "metalwork"
  ]);
});

test("a subject sets absolute values, so choosing it twice is the same as once", () => {
  const start: TraceParams = Styles.byId("woodcut")!.params;
  for (const s of Subjects.ALL) {
    const once = s.adjust(start);
    expect(s.adjust(once), s.id).toEqual(once);
    expect(once.styleId, s.id).toBe(start.styleId);
  }
});

test("textured grey surfaces suggest stone carving and textured colour suggests textile", () => {
  expect(Subjects.suggestFor(profile(SourceKind.TEXTURED, 0.05)).id).toBe("stone-carving");
  expect(Subjects.suggestFor(profile(SourceKind.TEXTURED, 0.4)).id).toBe("textile");
  expect(Subjects.suggestFor(profile(SourceKind.LINE_ART, 0.05)).id).toBe("sketch");
  expect(Subjects.suggestFor(profile(SourceKind.SMOOTH_OBJECT, 0.05)).id).toBe("pottery");
});

test("no subject changes what the style is, or a background mode already chosen", () => {
  for (const styleId of ["clean-line", "silhouette", "technical-drawing"]) {
    const style = Styles.byId(styleId)!.params;
    const start = sanitizeTraceParams({ ...style, matte: { ...style.matte, mode: MatteMode.SALIENCY } });
    for (const s of Subjects.ALL) {
      const after = s.adjust(start);
      expect(after.edge.engine, `${s.id} on ${styleId}`).toBe(start.edge.engine);
      expect(after.output.vectorMode, `${s.id} on ${styleId}`).toBe(start.output.vectorMode);
      expect(after.output.fillClosed, `${s.id} on ${styleId}`).toBe(start.output.fillClosed);
      expect(after.styleId, `${s.id} on ${styleId}`).toBe(start.styleId);
      expect(after.auto, `${s.id} on ${styleId}`).toEqual(start.auto);
      expect(after.matte.mode, `${s.id} on ${styleId}`).toBe(MatteMode.SALIENCY);
    }
  }
});
