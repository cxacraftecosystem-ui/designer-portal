import argparse
import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SPEC = ROOT / "trace-engine" / "spec.json"
GOLDEN = ROOT / "trace-engine" / "presets.golden.json"
TS_OUT = ROOT / "frontend" / "lib" / "trace" / "engine" / "spec.generated.ts"
KT_OUT = (
    ROOT
    / "android"
    / "core-pipeline"
    / "src"
    / "main"
    / "java"
    / "com"
    / "offlinetracer"
    / "pipeline"
    / "SpecGenerated.kt"
)
KT_CLASSIFIER_OUT = (
    ROOT
    / "android"
    / "core-imaging"
    / "src"
    / "main"
    / "java"
    / "com"
    / "offlinetracer"
    / "imaging"
    / "ClassifierSpec.kt"
)
KT_RESOURCES_OUT = (
    ROOT
    / "android"
    / "core-pipeline"
    / "src"
    / "main"
    / "java"
    / "com"
    / "offlinetracer"
    / "pipeline"
    / "ResourceSpec.kt"
)
KT_NOISE_OUT = ROOT / "android" / "core-imaging" / "src" / "main" / "java" / "com" / "offlinetracer" / "imaging" / "NoiseSpec.kt"
KT_COLOUR_OUT = ROOT / "android" / "core-vector" / "src" / "main" / "java" / "com" / "offlinetracer" / "vector" / "ColourSpec.kt"
KT_LEARNED_OUT = ROOT / "android" / "core-imaging" / "src" / "main" / "java" / "com" / "offlinetracer" / "imaging" / "LearnedSpec.kt"
LEARNED_INTS = ("bytes", "tile", "overlap", "multiple", "budgetWebMs", "budgetAndroidMs")
LEARNED_STRINGS = ("option", "label", "method", "modelId", "fileName", "sha256")
LEARNED_BOOLS = ("offered",)
FRAME_KINDS = ("proxy", "source", "scaled", "working")
COLOUR_INTS = ("maxLongEdge", "bilateralRadius", "rangeTableScale", "sampleStride", "seed", "autoStartK", "maxIterations", "majorityPasses")
NOISE_INTS = (
    "gradientBins", "strongMedianRadius", "deblockGrid", "cleanBandRows", "cleanJpegQuality", "cleanBytesPerPixel",
    "chromaDownscale", "chromaRadiusMin", "flattenDownscale", "flattenRadiusMin", "flattenBins", "flattenSurfaceIterations", "flattenSurfaceMinCells",
)
CLASSIFIER_INTS = ("proxyLongEdge", "orientationBins", "flatGraphicMaxColours", "textureRadius")
SOURCE_KINDS = ("UNKNOWN", "LINE_ART", "FLAT_GRAPHIC", "TEXTURED", "SMOOTH_OBJECT", "PHOTOGRAPH")

GROUP_CLASS = {
    "preprocess": "PreprocessParams",
    "matte": "MatteParams",
    "edge.flow": "FlowSettings",
    "edge": "EdgeParams",
    "cleanup": "CleanupParams",
    "output": "OutputParams",
    "auto": "AutoParams",
}
GROUP_MEMBER = {
    "preprocess": "preprocess",
    "matte": "matte",
    "edge": "edge",
    "cleanup": "cleanup",
    "output": "output",
    "auto": "auto",
}
NUMERIC = ("int", "float")
MASK = 0xFFFFFFFF
EXTREME = 1_000_000_000


def fail(message):
    raise SystemExit("trace_engine_spec: " + message)


def norm(value):
    if isinstance(value, float) and value.is_integer():
        return int(value)
    return value


def load_spec():
    with open(SPEC, encoding="utf8") as handle:
        spec = json.load(handle)
    validate(spec)
    return spec


def field_map(spec):
    return {f["key"]: f for f in spec["fields"]}


def check_value(field, value, where):
    kind = field["type"]
    key = field["key"]
    if kind == "bool":
        if not isinstance(value, bool):
            fail(f"{where}: {key} must be true or false")
    elif kind in NUMERIC:
        if isinstance(value, bool) or not isinstance(value, (int, float)):
            fail(f"{where}: {key} must be a number")
        if kind == "int" and int(value) != value:
            fail(f"{where}: {key} must be a whole number")
        auto = field.get("autoBelow") and value < 0
        if not auto and not (field["min"] <= value <= field["max"]):
            fail(f"{where}: {key}={value} is outside {field['min']}..{field['max']}")
    elif kind == "enum":
        names = [o["value"] for o in field_enum(field)]
        if value not in names:
            fail(f"{where}: {key}={value} is not one of {names}")
    elif kind == "string":
        if not isinstance(value, str) or value != value.strip():
            fail(f"{where}: {key} must be a trimmed string")
    elif kind == "argb":
        if not isinstance(value, int) or not 0 <= value <= MASK:
            fail(f"{where}: {key} must be a 32-bit unsigned colour")
    elif kind == "argbOrNull":
        if value is not None and (not isinstance(value, int) or not 0 <= value <= MASK):
            fail(f"{where}: {key} must be a 32-bit unsigned colour or null")
    elif kind == "nameSet":
        if not isinstance(value, list):
            fail(f"{where}: {key} must be a list of names")


ENUMS = {}


def field_enum(field):
    return ENUMS[field["enum"]]


def validate(spec):
    ENUMS.clear()
    ENUMS.update(spec["enums"])
    keys = [f["key"] for f in spec["fields"]]
    if len(set(keys)) != len(keys):
        fail("two fields share a key")
    by_key = {f["key"]: f for f in spec["fields"]}
    for f in spec["fields"]:
        if f["type"] == "enum" and f["enum"] not in spec["enums"]:
            fail(f"{f['key']} names an enum that does not exist")
        if f["type"] in NUMERIC and not f["min"] < f["max"]:
            fail(f"{f['key']} has an empty range")
        check_value(f, f["default"], "default")
        control = f.get("control")
        if control == "none":
            if not f.get("hiddenReason"):
                fail(f"{f['key']} is hidden without a reason")
            continue
        for needed in ("label", "help", "uiGroup", "tier"):
            if not f.get(needed):
                fail(f"{f['key']} has no {needed}")
        if f["uiGroup"] not in spec["uiGroups"]:
            fail(f"{f['key']} is in a group the panel never draws: {f['uiGroup']}")
        if control == "slider":
            lo, hi, step = f["uiMin"], f["uiMax"], f["step"]
            floor = spec["constants"]["AUTO_THRESHOLD"] if f.get("autoBelow") else f["min"]
            if not (floor <= lo < hi <= f["max"]):
                fail(f"{f['key']} slider range {lo}..{hi} is outside the engine range")
            if step <= 0:
                fail(f"{f['key']} has a non-positive step")
    for style in spec["styles"]:
        for key, value in style["overrides"].items():
            if key not in by_key:
                fail(f"style {style['id']} sets unknown {key}")
            check_value(by_key[key], value, "style " + style["id"])
    for subject in spec["subjects"]:
        for key, value in subject["overrides"].items():
            if key not in by_key:
                fail(f"subject {subject['id']} sets unknown {key}")
            check_value(by_key[key], value, "subject " + subject["id"])
    ids = [s["id"] for s in spec["styles"]]
    if len(set(ids)) != len(ids):
        fail("two styles share an id")
    if spec["limits"]["DEFAULT_STYLE_ID"] not in ids:
        fail("the default style does not exist")
    if spec["subjectBaseStyle"] not in ids:
        fail("the subject base style does not exist")
    for group in {s["group"] for s in spec["styles"]}:
        if group not in spec["styleGroups"]:
            fail(f"style group {group} is not listed")
    sub_ids = [s["id"] for s in spec["subjects"]]
    for name, target in spec["suggestions"].items():
        if name != "textureColourSplit" and target not in sub_ids:
            fail(f"suggestion {name} names a subject that does not exist")
    validate_classifier(spec, ids)
    validate_resources(spec)
    validate_noise(spec)
    validate_colour(spec)
    validate_learned(spec)


def validate_colour(spec):
    colour = spec.get("colour")
    if not isinstance(colour, dict):
        fail("the colour section is missing")
    for name in COLOUR_INTS:
        positive_int(colour.get(name), f"colour.{name}")
    for name, value in colour.items():
        if name not in COLOUR_INTS and (isinstance(value, bool) or not isinstance(value, float) or value <= 0):
            fail(f"colour.{name} must be a positive number written with a decimal point")
    if colour["seed"] > 0xFFFFFFFF:
        fail("colour.seed must fit in 32 bits")
    if not 2 <= colour["autoStartK"] <= 16:
        fail("colour.autoStartK must be in 2..16")
    if "COLOUR_REGIONS" not in [o["value"] for o in spec["enums"]["VectorModeParam"]]:
        fail("VectorModeParam must offer COLOUR_REGIONS")


def validate_noise(spec):
    noise = spec.get("noise")
    if not isinstance(noise, dict):
        fail("the noise section is missing")
    if not isinstance(spec.get("engineVersion"), str) or not re.fullmatch(r"\d+\.\d+\.\d+", spec["engineVersion"]):
        fail("engineVersion must be a semantic version")
    for name in NOISE_INTS:
        positive_int(noise.get(name), f"noise.{name}")
    for name, value in noise.items():
        if name not in NOISE_INTS and (not isinstance(value, (int, float)) or value < 0):
            fail(f"noise.{name} must be a non-negative number")
    if not 0 < noise["edgePercentile"] < 1:
        fail("noise.edgePercentile must be in (0, 1)")
    if not noise["noneBelow"] < noise["bilateralBelow"] < noise["anisotropicBelow"]:
        fail("noise mode thresholds must rise: noneBelow < bilateralBelow < anisotropicBelow")
    for stage in ("noise", "chroma", "deblock", "flatten"):
        if stage not in spec["stages"]:
            fail(f"the {stage} stage is missing from the stage list")
    order = spec["stages"]
    if not order.index("crop") < order.index("chroma") < order.index("grayscale"):
        fail("the chroma stage must run after crop and before grayscale")
    if not order.index("denoise") < order.index("flatten") < order.index("contrast"):
        fail("the flatten stage must run after denoise and before contrast")
    if noise["chromaDownscale"] != 2 or noise["flattenDownscale"] < 1:
        fail("noise.chromaDownscale must be 2 and noise.flattenDownscale at least 1")
    if not 0 < noise["flattenPolarityLow"] < noise["flattenPolarityMedian"] < noise["flattenPolarityHigh"] < 1:
        fail("noise.flattenPolarityLow, flattenPolarityMedian and flattenPolarityHigh must rise inside (0, 1)")
    if noise["flattenRadiusDivisor"] <= 0 or noise["flattenTarget"] > 255:
        fail("noise.flattenRadiusDivisor must be positive and noise.flattenTarget at most 255")


def validate_learned(spec):
    learned = spec.get("learned")
    if not isinstance(learned, dict) or set(learned) != {"edge", "denoise"}:
        fail("learned must hold exactly edge and denoise")
    for role, block in learned.items():
        for name, value in block.items():
            where = f"learned.{role}.{name}"
            if name in LEARNED_INTS:
                if not isinstance(value, int) or isinstance(value, bool) or value <= 0:
                    fail(f"{where} must be a positive integer")
            elif name in LEARNED_STRINGS:
                if not isinstance(value, str) or not value:
                    fail(f"{where} must be a non-empty string")
            elif name in LEARNED_BOOLS:
                if not isinstance(value, bool):
                    fail(f"{where} must be true or false")
            elif not isinstance(value, (int, float)) or isinstance(value, bool):
                fail(f"{where} must be a number")
        for name in ("modelId", "fileName", "bytes", "sha256", "tile", "overlap", "multiple", "label"):
            if name not in block:
                fail(f"learned.{role}.{name} is missing")
        if block["tile"] % block["multiple"] != 0:
            fail(f"learned.{role}.tile must be a multiple of learned.{role}.multiple")
        if not 0 < block["overlap"] * 2 < block["tile"]:
            fail(f"learned.{role}.overlap must be under half the tile")
    edge_values = {o["value"] for o in spec["enums"]["EdgeEngine"]}
    if learned["edge"].get("option") not in edge_values:
        fail("learned.edge.option must be an EdgeEngine value")
    for name in ("method", "budgetWebMs", "budgetAndroidMs", "offered"):
        if name not in learned["denoise"]:
            fail(f"learned.denoise.{name} is missing")


def validate_classifier(spec, style_ids):
    classifier = spec.get("classifier")
    if not isinstance(classifier, dict):
        fail("the classifier section is missing")
    styles = classifier.get("styles")
    if not isinstance(styles, dict) or sorted(styles) != sorted(SOURCE_KINDS):
        fail("the classifier must suggest a style for every source kind")
    for kind, style in styles.items():
        if style not in style_ids:
            fail(f"the classifier suggests style {style} for {kind}, which does not exist")
    for name in CLASSIFIER_INTS:
        value = classifier.get(name)
        if not isinstance(value, int) or isinstance(value, bool) or value <= 0:
            fail(f"classifier.{name} must be a positive whole number")
    for name, value in classifier.items():
        if name == "styles" or name in CLASSIFIER_INTS:
            continue
        if not isinstance(value, (int, float)) or isinstance(value, bool) or value < 0:
            fail(f"classifier.{name} must be a non-negative number")


def positive_int(value, where):
    if not isinstance(value, int) or isinstance(value, bool) or value < 0:
        fail(f"{where} must be a non-negative whole number")


def validate_resources(spec):
    res = spec.get("resources")
    if not isinstance(res, dict):
        fail("the resources section is missing")
    decode = res["decode"]
    for name in ("maxSourcePixels", "maxSourceEdge", "suggestedLongEdge", "headerBytes"):
        positive_int(decode.get(name), f"resources.decode.{name}")
    for token in ("{width}", "{height}", "{edge}"):
        if token not in decode["tooLarge"]:
            fail(f"resources.decode.tooLarge must name {token}")
    if decode["suggestedLongEdge"] > decode["maxSourceEdge"]:
        fail("resources.decode.suggestedLongEdge must fit inside maxSourceEdge")
    ws = res["workingSet"]
    stages = spec["stages"]
    for kind in ("rgba", "gray", "mask", "node"):
        positive_int(ws["bytes"].get(kind), f"resources.workingSet.bytes.{kind}")
    if list(ws["lastReader"]) != stages or list(ws["frames"]) != stages:
        fail("resources.workingSet.lastReader and frames must list every stage in order")
    for stage, reader in ws["lastReader"].items():
        if reader not in stages or stages.index(reader) < stages.index(stage):
            fail(f"resources.workingSet.lastReader.{stage} must be a later stage")
    for stage, frame in ws["frames"].items():
        if frame not in FRAME_KINDS:
            fail(f"resources.workingSet.frames.{stage} must be one of {', '.join(FRAME_KINDS)}")
    for stage, variants in ws["scratch"].items():
        if stage not in stages:
            fail(f"resources.workingSet.scratch.{stage} is not a stage")
        for variant, value in variants.items():
            positive_int(value, f"resources.workingSet.scratch.{stage}.{variant}")
    engines = [o["value"] for o in spec["enums"]["EdgeEngine"]]
    model = res["memoryModel"]
    if sorted(model["perWorkingPixel"]) != sorted(engines):
        fail("resources.memoryModel.perWorkingPixel must give every edge engine")
    for engine, value in model["perWorkingPixel"].items():
        positive_int(value, f"resources.memoryModel.perWorkingPixel.{engine}")
    for variant in ws["scratch"]["edge"]:
        if variant not in engines:
            fail(f"resources.workingSet.scratch.edge.{variant} is not an edge engine")
    positive_int(model["perSourcePixel"], "resources.memoryModel.perSourcePixel")
    positive_int(model["perProxyPixel"], "resources.memoryModel.perProxyPixel")
    if not isinstance(model["margin"], (int, float)) or model["margin"] < 1:
        fail("resources.memoryModel.margin must be at least 1")
    adm = res["admission"]
    for token in ("{need}", "{have}"):
        if token not in adm["refusal"]:
            fail(f"resources.admission.refusal must name {token}")
    if not 0 < adm["webDeviceMemoryFraction"] <= 1:
        fail("resources.admission.webDeviceMemoryFraction must be in (0, 1]")


def defaults_flat(spec):
    out = {}
    for f in spec["fields"]:
        out[f["key"]] = f["default"]
    out["styleId"] = spec["limits"]["DEFAULT_STYLE_ID"]
    return out


def leaf_for_golden(field, value):
    if field["type"] == "nameSet":
        return ",".join(value)
    return norm(value)


def golden_flat(spec, flat):
    fields = field_map(spec)
    out = {}
    for key in sorted(flat):
        value = flat[key]
        out[key] = leaf_for_golden(fields[key], value) if key in fields else value
    return out


def style_flat(spec, style):
    flat = defaults_flat(spec)
    flat.update(style["overrides"])
    flat["styleId"] = style["id"]
    return flat


def subject_flat(subject, base):
    flat = dict(base)
    flat.update(subject["overrides"])
    flat["styleId"] = base["styleId"]
    if subject["separatesSubject"] and flat["matte.mode"] == "NONE":
        flat["matte.mode"] = "SUBJECT"
    return flat


def extreme_flat(spec, high):
    flat = defaults_flat(spec)
    for f in spec["fields"]:
        kind = f["type"]
        if kind in NUMERIC:
            if high:
                flat[f["key"]] = f["max"]
            else:
                flat[f["key"]] = spec["constants"]["AUTO_THRESHOLD"] if f.get("autoBelow") else f["min"]
        elif kind == "argb":
            flat[f["key"]] = (EXTREME if high else -EXTREME) & MASK
    return flat


def build_golden(spec):
    styles = {s["id"]: style_flat(spec, s) for s in spec["styles"]}
    base = styles[spec["subjectBaseStyle"]]
    limits = dict(spec["limits"])
    limits.update(spec["constants"])
    return {
        "format": "trace-engine-presets@1",
        "enums": {n: [o["value"] for o in spec["enums"][n]] for n in sorted(spec["enums"])},
        "limits": {k: norm(limits[k]) for k in sorted(limits)},
        "knobs": [k["name"] for k in spec["knobs"]],
        "defaults": golden_flat(spec, defaults_flat(spec)),
        "low": golden_flat(spec, extreme_flat(spec, False)),
        "high": golden_flat(spec, extreme_flat(spec, True)),
        "styleGroups": list(spec["styleGroups"]),
        "styles": [
            {
                "id": s["id"],
                "name": s["name"],
                "group": s["group"],
                "description": s["description"],
                "params": golden_flat(spec, styles[s["id"]]),
            }
            for s in spec["styles"]
        ],
        "subjectBaseStyle": spec["subjectBaseStyle"],
        "subjects": [
            {
                "id": s["id"],
                "name": s["name"],
                "hint": s["hint"],
                "separatesSubject": s["separatesSubject"],
                "onDefaults": golden_flat(spec, subject_flat(s, defaults_flat(spec))),
                "onBase": golden_flat(spec, subject_flat(s, base)),
            }
            for s in spec["subjects"]
        ],
    }


def render_golden(spec):
    return json.dumps(build_golden(spec), indent=2, ensure_ascii=False) + "\n"


def js(value):
    return json.dumps(norm(value), ensure_ascii=False)


def ts_object(value, indent):
    pad = "  " * indent
    if isinstance(value, dict):
        if not value:
            return "{}"
        rows = [f'{pad}  {json.dumps(k, ensure_ascii=False)}: {ts_object(v, indent + 1)},' for k, v in value.items()]
        return "{\n" + "\n".join(rows) + "\n" + pad + "}"
    if isinstance(value, list):
        if not value:
            return "[]"
        if all(not isinstance(v, (dict, list)) for v in value):
            return "[" + ", ".join(js(v) for v in value) + "]"
        rows = [f"{pad}  {ts_object(v, indent + 1)}," for v in value]
        return "[\n" + "\n".join(rows) + "\n" + pad + "]"
    return js(value)


def render_ts(spec):
    out = []
    for name, options in spec["enums"].items():
        out.append(f"export enum {name} {{")
        for o in options:
            out.append(f"  {o['value']} = '{o['value']}',")
        out.append("}\n")
    names = ", ".join(spec["enums"])
    out.append(f"export const ENUM_TABLES: Readonly<Record<string, Readonly<Record<string, string>>>> = {{ {names} }};\n")
    out.append("export interface SpecOption {\n  readonly value: string;\n  readonly label: string;\n  readonly selectable: boolean;\n}\n")
    options = {n: [{"value": o["value"], "label": o["label"], "selectable": o.get("selectable", True)} for o in v] for n, v in spec["enums"].items()}
    out.append("export const ENUM_OPTIONS: Readonly<Record<string, readonly SpecOption[]>> = " + ts_object(options, 0) + ";\n")
    out.append("export const Limits = {")
    for k, v in spec["limits"].items():
        out.append(f"  {k}: {js(v)},")
    out.append("} as const;\n")
    consts = spec["constants"]
    out.append(f"export const AUTO_THRESHOLD = {js(consts['AUTO_THRESHOLD'])};\n")
    out.append(f"export const XDOG_EPSILON_DEFAULT = {js(consts['XDOG_EPSILON_DEFAULT'])};\n")
    out.append(f"export const DEFAULT_AUTO_MODE = AutoMode.{consts['DEFAULT_AUTO_MODE']};\n")
    out.append("export const Knobs = {")
    for k in spec["knobs"]:
        out.append(f"  {k['id']}: {js(k['name'])},")
    out.append("} as const;\n")
    out.append("export const KNOB_NAMES: readonly string[] = [" + ", ".join(js(k["name"]) for k in spec["knobs"]) + "];\n")
    out.append(
        "export type SpecType = 'bool' | 'int' | 'float' | 'enum' | 'string' | 'argb' | 'argbOrNull' | 'nameSet';\n"
        "export type SpecControl = 'slider' | 'toggle' | 'choice' | 'none';\n"
        "export type SpecTier = 'primary' | 'advanced' | 'export';\n"
        "export interface SpecField {\n"
        "  readonly key: string;\n  readonly group: string;\n  readonly name: string;\n"
        "  readonly type: SpecType;\n  readonly enum?: string;\n  readonly default: unknown;\n"
        "  readonly min?: number;\n  readonly max?: number;\n  readonly autoBelow?: boolean;\n"
        "  readonly control: SpecControl;\n  readonly label?: string;\n  readonly help?: string;\n"
        "  readonly uiGroup?: string;\n  readonly tier?: SpecTier;\n  readonly uiMin?: number;\n"
        "  readonly uiMax?: number;\n  readonly step?: number;\n  readonly scale?: 'LINEAR' | 'SQUARE' | 'LOG';\n"
        "  readonly whenOn?: number;\n  readonly hiddenReason?: string;\n}\n"
    )
    fields = []
    for f in spec["fields"]:
        row = {k: v for k, v in f.items() if k != "androidTier"}
        row.setdefault("control", "none")
        fields.append(row)
    out.append("export const SPEC_FIELDS: readonly SpecField[] = " + ts_object(fields, 0) + ";\n")
    out.append("export const SPEC_UI_GROUPS: readonly string[] = " + ts_object(spec["uiGroups"], 0) + ";\n")
    out.append("export const STAGE_IDS: readonly string[] = " + ts_object(spec["stages"], 0) + ";\n")
    out.append("export type SpecLeaf = number | string | boolean | null | readonly string[];\n")
    out.append("export const STYLE_GROUPS: readonly string[] = " + ts_object(spec["styleGroups"], 0) + ";\n")
    out.append(
        "export interface StyleSpec {\n  readonly id: string;\n  readonly name: string;\n  readonly group: string;\n"
        "  readonly description: string;\n  readonly overrides: Readonly<Record<string, SpecLeaf>>;\n}\n"
    )
    out.append("export const STYLE_SPECS: readonly StyleSpec[] = " + ts_object(spec["styles"], 0) + ";\n")
    out.append(
        "export interface SubjectSpec {\n  readonly id: string;\n  readonly name: string;\n  readonly hint: string;\n"
        "  readonly separatesSubject: boolean;\n  readonly overrides: Readonly<Record<string, SpecLeaf>>;\n}\n"
    )
    out.append("export const SUBJECT_SPECS: readonly SubjectSpec[] = " + ts_object(spec["subjects"], 0) + ";\n")
    out.append(f"export const SUBJECT_BASE_STYLE = {js(spec['subjectBaseStyle'])};\n")
    out.append("export const SUGGESTIONS = " + ts_object(spec["suggestions"], 0) + " as const;\n")
    out.append("export const CLASSIFIER = " + ts_object(spec["classifier"], 0) + " as const;\n")
    out.append("export const RESOURCES = " + ts_object(spec["resources"], 0) + " as const;\n")
    out.append("export const NOISE = " + ts_object(spec["noise"], 0) + " as const;\n")
    out.append("export const COLOUR = " + ts_object(spec["colour"], 0) + " as const;\n")
    out.append("export const LEARNED = " + ts_object(spec["learned"], 0) + " as const;\n")
    out.append(f"export const ENGINE_VERSION = {js(spec['engineVersion'])};\n")
    return "\n".join(out)


def kstr(text):
    escaped = text.replace("\\", "\\\\").replace('"', '\\"').replace("$", "\\$").replace("\n", "\\n")
    return '"' + escaped + '"'


def knum(field, value):
    kind = field["type"]
    if kind == "int":
        return str(int(value))
    return kfloat(value)


def kfloat(value):
    text = repr(float(value))
    if text.endswith(".0"):
        text = text[:-2] + ".0"
    return text + "f"


def kdouble(value):
    return repr(float(value))


def kany(value):
    if value is None:
        return "null"
    if isinstance(value, bool):
        return "true" if value else "false"
    if isinstance(value, int):
        return f"{value}L" if abs(value) > 2_000_000_000 else str(value)
    if isinstance(value, float):
        return kdouble(value)
    if isinstance(value, str):
        return kstr(value)
    return "listOf(" + ", ".join(kany(v) for v in value) + ")"


def kdefault(field):
    kind = field["type"]
    value = field["default"]
    if kind == "bool":
        return "true" if value else "false"
    if kind in NUMERIC:
        return knum(field, value)
    if kind == "enum":
        return f"{field['enum']}.{value}"
    if kind == "string":
        return kstr(value)
    if kind == "argb":
        signed = value - (1 << 32) if value >= (1 << 31) else value
        return str(signed)
    if kind == "argbOrNull":
        return "null"
    return "emptySet()"


def ktype(field):
    kind = field["type"]
    return {
        "bool": "Boolean",
        "int": "Int",
        "float": "Float",
        "enum": field.get("enum"),
        "string": "String",
        "argb": "Int",
        "argbOrNull": "Int?",
        "nameSet": "Set<String>",
    }[kind]


def ksanitize(field, spec):
    name = field["name"]
    kind = field["type"]
    if kind == "int":
        return f"Limits.i({name}, {int(field['min'])}, {int(field['max'])})"
    if kind == "float":
        fn = "Limits.a" if field.get("autoBelow") else "Limits.f"
        return f"{fn}({name}, {kfloat(field['min'])}, {kfloat(field['max'])}, {kfloat(field['default'])})"
    if kind == "string":
        return f"{name}.trim()"
    if kind == "nameSet":
        return f"{name}.mapNotNullTo(LinkedHashSet()) {{ it.trim().ifEmpty {{ null }} }}"
    return name


def group_fields(spec, group):
    return [f for f in spec["fields"] if f["group"] == group]


def render_class(spec, group):
    cls = GROUP_CLASS[group]
    rows = []
    sanit = []
    flow_done = False
    members = []
    for f in spec["fields"]:
        if f["group"] == group:
            members.append(("field", f))
        elif group == "edge" and f["group"] == "edge.flow" and not flow_done:
            members.append(("flow", None))
            flow_done = True
    for tag, f in members:
        if tag == "flow":
            rows.append("    val flow: FlowSettings = FlowSettings(),")
            sanit.append("            flow = flow.sanitized(),")
            continue
        rows.append(f"    val {f['name']}: {ktype(f)} = {kdefault(f)},")
        if group == "edge" and f.get("autoBelow"):
            sanit.append(f"            {f['name']} = {'lo' if f['name'].endswith('Low') else 'hi'},")
        else:
            sanit.append(f"            {f['name']} = {ksanitize(f, spec)},")
    lines = ["@Serializable", f"data class {cls}("] + rows + [") {"]
    if group == "edge":
        lo = next(f for f in group_fields(spec, "edge") if f["name"].endswith("Low"))
        hi = next(f for f in group_fields(spec, "edge") if f["name"].endswith("High"))
        lines.append(f"    fun sanitized(): {cls} {{")
        lines.append(f"        var lo = Limits.a({lo['name']}, {kfloat(lo['min'])}, {kfloat(lo['max'])}, AUTO_THRESHOLD)")
        lines.append(f"        var hi = Limits.a({hi['name']}, {kfloat(hi['min'])}, {kfloat(hi['max'])}, AUTO_THRESHOLD)")
        lines.append("        if (lo >= 0f && hi >= 0f && lo > hi) {")
        lines.append("            val t = lo")
        lines.append("            lo = hi")
        lines.append("            hi = t")
        lines.append("        }")
        lines.append(f"        return {cls}(")
        lines += [s.replace("            ", "            ", 1) for s in sanit]
        lines.append("        )")
        lines.append("    }")
        lines.append("")
        lines.append("    companion object {")
        lines.append(f"        const val AUTO_THRESHOLD = {kfloat(spec['constants']['AUTO_THRESHOLD'])}")
        lines.append("    }")
    else:
        lines.append(f"    fun sanitized(): {cls} = {cls}(")
        lines += sanit
        lines.append("    )")
    lines.append("}\n")
    return "\n".join(lines)


def kleaf(field):
    key, name, kind = field["key"], field["name"], field["type"]
    if kind == "bool":
        value = "v as Boolean"
    elif kind == "int":
        value = "(v as Number).toInt()"
    elif kind == "float":
        value = "(v as Number).toFloat()"
    elif kind == "enum":
        value = f"{field['enum']}.valueOf(v as String)"
    elif kind == "string":
        value = "v as String"
    elif kind == "argb":
        value = "(v as Number).toLong().toInt()"
    elif kind == "argbOrNull":
        value = "(v as Number?)?.toLong()?.toInt()"
    else:
        value = "(v as Collection<*>).map { it.toString() }.toSet()"
    group = field["group"]
    if group == "edge.flow":
        return f'            "{key}" -> p.copy(edge = p.edge.copy(flow = p.edge.flow.copy({name} = {value})))'
    member = GROUP_MEMBER[group]
    return f'            "{key}" -> p.copy({member} = p.{member}.copy({name} = {value}))'


def kopt(value):
    return "null" if value is None else value


def render_kt(spec):
    out = ["package com.offlinetracer.pipeline\n", "import kotlinx.serialization.Serializable\n"]
    for name, options in spec["enums"].items():
        out.append("@Serializable")
        out.append(f"enum class {name} {{ " + ", ".join(o["value"] for o in options) + " }\n")
    out.append("object Limits {")
    for k, v in spec["limits"].items():
        if isinstance(v, str):
            out.append(f"    const val {k} = {kstr(v)}")
        elif isinstance(v, float):
            out.append(f"    const val {k} = {kfloat(v)}")
        else:
            out.append(f"    const val {k} = {v}")
    out.append(f"    const val XDOG_EPSILON = {kfloat(spec['constants']['XDOG_EPSILON_DEFAULT'])}\n")
    out.append("    internal fun i(v: Int, lo: Int, hi: Int): Int = if (v < lo) lo else if (v > hi) hi else v\n")
    out.append("    internal fun f(v: Float, lo: Float, hi: Float, fallback: Float): Float =")
    out.append("        if (v.isNaN()) fallback else if (v < lo) lo else if (v > hi) hi else v\n")
    out.append("    internal fun a(v: Float, lo: Float, hi: Float, automatic: Float): Float =")
    out.append("        if (v.isNaN() || v < lo) automatic else if (v > hi) hi else v")
    out.append("}\n")
    out.append("object KnobNames {")
    for k in spec["knobs"]:
        out.append(f"    const val {k['id']} = {kstr(k['name'])}")
    out.append("\n    val ALL: List<String> = listOf(" + ", ".join(k["id"] for k in spec["knobs"]) + ")")
    out.append("}\n")
    for group in ("preprocess", "matte", "edge.flow", "edge", "cleanup", "output", "auto"):
        out.append(render_class(spec, group))
    out.append("internal fun TraceParams.withLeaves(leaves: Map<String, Any?>): TraceParams {")
    out.append("    var p = this")
    out.append("    for ((key, v) in leaves) {")
    out.append("        p = when (key) {")
    for f in spec["fields"]:
        out.append(kleaf(f))
    out.append('            else -> throw IllegalArgumentException("no parameter called $key")')
    out.append("        }")
    out.append("    }")
    out.append("    return p")
    out.append("}\n")
    out.append("data class SpecOption(val value: String, val label: String, val selectable: Boolean)\n")
    out.append(
        "data class SpecField(\n    val key: String,\n    val type: String,\n    val enumName: String?,\n"
        "    val min: Double?,\n    val max: Double?,\n    val control: String,\n    val label: String?,\n"
        "    val help: String?,\n    val uiGroup: String?,\n    val tier: String?,\n    val uiMin: Double?,\n"
        "    val uiMax: Double?,\n    val step: Double?,\n    val scale: String?,\n    val whenOn: Double?,\n"
        "    val hiddenReason: String?,\n)\n"
    )
    out.append("data class SpecStyle(\n    val id: String,\n    val name: String,\n    val group: String,\n    val description: String,\n    val overrides: Map<String, Any?>,\n)\n")
    out.append("data class SpecSubject(\n    val id: String,\n    val name: String,\n    val hint: String,\n    val separatesSubject: Boolean,\n    val overrides: Map<String, Any?>,\n)\n")
    out.append("object Spec {")
    out.append("    val STAGE_IDS: List<String> = listOf(" + ", ".join(kstr(s) for s in spec["stages"]) + ")\n")
    out.append("    val UI_GROUPS: List<String> = listOf(" + ", ".join(kstr(s) for s in spec["uiGroups"]) + ")\n")
    out.append("    val STYLE_GROUPS: List<String> = listOf(" + ", ".join(kstr(s) for s in spec["styleGroups"]) + ")\n")
    out.append("    val ENUM_OPTIONS: Map<String, List<SpecOption>> = mapOf(")
    for name, options in spec["enums"].items():
        rows = ", ".join(f"SpecOption({kstr(o['value'])}, {kstr(o['label'])}, {'true' if o.get('selectable', True) else 'false'})" for o in options)
        out.append(f"        {kstr(name)} to listOf({rows}),")
    out.append("    )\n")
    out.append("    val FIELDS: List<SpecField> = listOf(")
    for f in spec["fields"]:
        def num(key):
            return "null" if f.get(key) is None else kdouble(f[key])

        def text(key):
            return "null" if f.get(key) is None else kstr(f[key])

        out.append(
            f"        SpecField(\n            key = {kstr(f['key'])},\n            type = {kstr(f['type'])},\n"
            f"            enumName = {text('enum')},\n            min = {num('min')},\n            max = {num('max')},\n"
            f"            control = {kstr(f.get('control', 'none'))},\n            label = {text('label')},\n"
            f"            help = {text('help')},\n            uiGroup = {text('uiGroup')},\n            tier = {kstr(f['androidTier']) if f.get('androidTier') else text('tier')},\n"
            f"            uiMin = {num('uiMin')},\n            uiMax = {num('uiMax')},\n            step = {num('step')},\n"
            f"            scale = {text('scale')},\n            whenOn = {num('whenOn')},\n            hiddenReason = {text('hiddenReason')},\n        ),"
        )
    out.append("    )\n")

    def kmap(overrides):
        if not overrides:
            return "emptyMap()"
        return "mapOf(" + ", ".join(f"{kstr(k)} to {kany(v)}" for k, v in overrides.items()) + ")"

    out.append("    val STYLES: List<SpecStyle> = listOf(")
    for s in spec["styles"]:
        out.append(
            f"        SpecStyle(\n            id = {kstr(s['id'])},\n            name = {kstr(s['name'])},\n"
            f"            group = {kstr(s['group'])},\n            description = {kstr(s['description'])},\n"
            f"            overrides = {kmap(s['overrides'])},\n        ),"
        )
    out.append("    )\n")
    out.append("    val SUBJECTS: List<SpecSubject> = listOf(")
    for s in spec["subjects"]:
        out.append(
            f"        SpecSubject(\n            id = {kstr(s['id'])},\n            name = {kstr(s['name'])},\n"
            f"            hint = {kstr(s['hint'])},\n            separatesSubject = {'true' if s['separatesSubject'] else 'false'},\n"
            f"            overrides = {kmap(s['overrides'])},\n        ),"
        )
    out.append("    )\n")
    sg = spec["suggestions"]
    out.append(f"    const val TEXTURE_COLOUR_SPLIT = {kfloat(sg['textureColourSplit'])}")
    for k, v in sg.items():
        if k != "textureColourSplit":
            out.append(f"    const val SUGGEST_{k} = {kstr(v)}")
    out.append(f"    const val SUBJECT_BASE_STYLE = {kstr(spec['subjectBaseStyle'])}")
    out.append("}")
    return "\n".join(out) + "\n"


def kconst(name):
    return re.sub(r"([a-z0-9])([A-Z])", r"\1_\2", name).upper()


def render_kt_classifier(spec):
    classifier = spec["classifier"]
    out = ["package com.offlinetracer.imaging\n", "object ClassifierSpec {"]
    for name, value in classifier.items():
        if name == "styles":
            continue
        if name in CLASSIFIER_INTS:
            out.append(f"    const val {kconst(name)} = {int(value)}")
        else:
            out.append(f"    const val {kconst(name)} = {kdouble(value)}")
    out.append("")
    out.append("    val STYLES: Map<String, String> = mapOf(")
    for kind, style in classifier["styles"].items():
        out.append(f"        {kstr(kind)} to {kstr(style)},")
    out.append("    )")
    out.append("}")
    return "\n".join(out) + "\n"


def render_kt_noise(spec):
    out = ["package com.offlinetracer.imaging\n", "object NoiseSpec {"]
    out.append(f"    const val ENGINE_VERSION = {kstr(spec['engineVersion'])}")
    for name, value in spec["noise"].items():
        if name in NOISE_INTS:
            out.append(f"    const val {kconst(name)} = {int(value)}")
        else:
            out.append(f"    const val {kconst(name)} = {kdouble(value)}")
    out.append("}")
    return "\n".join(out) + "\n"


def render_kt_colour(spec):
    out = ["package com.offlinetracer.vector\n", "object ColourSpec {"]
    for name, value in spec["colour"].items():
        if name in COLOUR_INTS:
            suffix = "L" if int(value) > 0x7FFFFFFF else ""
            out.append(f"    const val {kconst(name)} = {int(value)}{suffix}")
        else:
            out.append(f"    const val {kconst(name)} = {kdouble(value)}")
    out.append("}")
    return "\n".join(out) + "\n"


def render_kt_learned(spec):
    out = ["package com.offlinetracer.imaging\n", "object LearnedSpec {"]
    for role, block in spec["learned"].items():
        prefix = role.upper()
        for name, value in block.items():
            const = f"{prefix}_{kconst(name)}"
            if name in LEARNED_INTS:
                out.append(f"    const val {const} = {int(value)}")
            elif name in LEARNED_STRINGS:
                out.append(f"    const val {const} = {kstr(value)}")
            elif name in LEARNED_BOOLS:
                out.append(f"    const val {const} = {'true' if value else 'false'}")
            else:
                out.append(f"    const val {const} = {kdouble(value)}")
    out.append("}")
    return "\n".join(out) + "\n"


def klong(value):
    return f"{int(value)}L"


def kvalue(value):
    if isinstance(value, str):
        return kstr(value)
    if isinstance(value, float):
        return kdouble(value)
    return klong(value)


def kmap_literal(mapping, render):
    if not mapping:
        return "emptyMap()"
    rows = ", ".join(f"{kstr(k)} to {render(v)}" for k, v in mapping.items())
    return f"mapOf({rows})"


def render_kt_resources(spec):
    res = spec["resources"]
    out = ["package com.offlinetracer.pipeline\n", "object ResourceSpec {"]
    for name, value in res["decode"].items():
        kind = "String" if isinstance(value, str) else "Long"
        out.append(f"    const val {kconst(name)}: {kind} = {kvalue(value)}")
    ws = res["workingSet"]
    for kind, value in ws["bytes"].items():
        out.append(f"    const val {kconst(kind)}_BYTES: Long = {klong(value)}")
    out.append(f"    val LAST_READER: Map<String, String> = {kmap_literal(ws['lastReader'], kstr)}")
    out.append(f"    val FRAMES: Map<String, String> = {kmap_literal(ws['frames'], kstr)}")
    out.append("    val SCRATCH: Map<String, Map<String, Long>> = mapOf(")
    for stage, variants in ws["scratch"].items():
        out.append(f"        {kstr(stage)} to {kmap_literal(variants, klong)},")
    out.append("    )")
    model = res["memoryModel"]
    out.append(f"    const val MODEL_FITTED_ON: String = {kstr(model['fittedOn'])}")
    out.append(f"    const val MODEL_PER_SOURCE_PIXEL: Long = {klong(model['perSourcePixel'])}")
    out.append(f"    const val MODEL_PER_PROXY_PIXEL: Long = {klong(model['perProxyPixel'])}")
    out.append(f"    val MODEL_PER_WORKING_PIXEL: Map<String, Long> = {kmap_literal(model['perWorkingPixel'], klong)}")
    out.append(f"    const val MODEL_MARGIN: Double = {kdouble(model['margin'])}")
    for name, value in res["admission"].items():
        kind = "String" if isinstance(value, str) else ("Double" if isinstance(value, float) else "Long")
        out.append(f"    const val {kconst(name)}: {kind} = {kvalue(value)}")
    out.append("}")
    return "\n".join(out) + "\n"


def outputs(spec):
    ts = render_ts(spec)
    if not ts.endswith("\n"):
        ts += "\n"
    return {
        TS_OUT: ts,
        KT_OUT: render_kt(spec),
        KT_CLASSIFIER_OUT: render_kt_classifier(spec),
        KT_RESOURCES_OUT: render_kt_resources(spec),
        KT_NOISE_OUT: render_kt_noise(spec),
        KT_COLOUR_OUT: render_kt_colour(spec),
        KT_LEARNED_OUT: render_kt_learned(spec),
        GOLDEN: render_golden(spec),
    }


def main():
    parser = argparse.ArgumentParser(description="Generate the trace engine's data files from trace-engine/spec.json")
    parser.add_argument("--check", action="store_true", help="fail when a generated file is stale")
    args = parser.parse_args()
    spec = load_spec()
    stale = []
    for path, text in outputs(spec).items():
        current = path.read_bytes().decode("utf8").replace("\r\n", "\n") if path.exists() else None
        if args.check:
            if current != text:
                stale.append(path.relative_to(ROOT).as_posix())
        elif current != text:
            path.parent.mkdir(parents=True, exist_ok=True)
            with open(path, "w", encoding="utf8", newline="\n") as handle:
                handle.write(text)
            print("wrote", path.relative_to(ROOT).as_posix())
    if stale:
        print("stale generated files:", ", ".join(stale))
        print("run: python scripts/tools/trace_engine_spec.py")
        return 1
    if args.check:
        print("generated files are current")
    return 0


if __name__ == "__main__":
    sys.exit(main())
