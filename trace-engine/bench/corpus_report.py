import argparse
import json
import pathlib
import statistics
import sys
import zlib
from collections import Counter, defaultdict
from importlib import metadata

import numpy as np

HERE = pathlib.Path(__file__).resolve().parent
KINDS_ALL = "all"
VARIANTS = ("original", "classical", "learned")
EXACT = ("nodes", "paths", "svgBytes", "peakBytes", "svgSha256")


def load_rows(out, pattern):
    rows = []
    for file in sorted(out.glob(pattern)):
        rows.extend(json.loads(file.read_text(encoding="utf8"))["rows"])
    return rows


def unpack(path, magic):
    raw = zlib.decompress(path.read_bytes())
    if raw[:4] != magic:
        raise ValueError(f"{path.name} is not a {magic.decode()} file")
    width = int.from_bytes(raw[4:8], "little")
    height = int.from_bytes(raw[8:12], "little")
    return width, height, raw[12:]


def read_bits(path):
    width, height, body = unpack(path, b"TRB1")
    return np.frombuffer(body, dtype=np.uint8, count=width * height).reshape(height, width) != 0


def read_bgr(path):
    width, height, body = unpack(path, b"TRC1")
    rgba = np.frombuffer(body, dtype=np.uint8, count=4 * width * height).reshape(height, width, 4)
    return np.ascontiguousarray(rgba[:, :, 2::-1])


def within(a, b, margin):
    total = int(a.sum())
    if total == 0:
        return -1.0
    h, w = b.shape
    grown = np.zeros_like(b)
    for dy in range(-margin, margin + 1):
        for dx in range(-margin, margin + 1):
            if dx * dx + dy * dy > margin * margin:
                continue
            ty = slice(max(0, -dy), min(h, h - dy))
            sy = slice(max(0, dy), min(h, h + dy))
            tx = slice(max(0, -dx), min(w, w - dx))
            sx = slice(max(0, dx), min(w, w + dx))
            grown[ty, tx] |= b[sy, sx]
    return float(np.logical_and(a, grown).sum()) / total


def f_score(predicted, truth, margin):
    if predicted.shape != truth.shape:
        return 0.0
    precision = within(predicted, truth, margin)
    recall = within(truth, predicted, margin)
    if precision < 0 and recall < 0:
        return 1.0
    if precision <= 0 or recall <= 0:
        return 0.0
    return round(2 * precision * recall / (precision + recall), 6)


def summary(values):
    values = [v for v in values if isinstance(v, (int, float)) and not isinstance(v, bool)]
    if not values:
        return {"n": 0, "mean": None, "median": None, "min": None, "max": None}
    return {
        "n": len(values),
        "mean": round(statistics.fmean(values), 6),
        "median": round(statistics.median(values), 6),
        "min": round(min(values), 6),
        "max": round(max(values), 6),
    }


def by_kind(rows):
    groups = defaultdict(list)
    for row in rows:
        groups[row["kind"]].append(row)
        groups[KINDS_ALL].append(row)
    return dict(sorted(groups.items(), key=lambda kv: (kv[0] == KINDS_ALL, kv[0])))


def trace_aggregates(rows):
    out = {}
    for kind, group in by_kind(rows).items():
        presets = sorted({p for r in group for p in r["runs"]})
        per_preset = {}
        for preset in presets:
            runs = [r["runs"][preset] for r in group if preset in r["runs"] and "error" not in r["runs"][preset]]
            per_preset[preset] = {
                key: summary([run.get(key) for run in runs])
                for key in ("stability", "totalMillis", "peakBytes", "nodes", "paths", "svgBytes")
            }
        default = [r["runs"]["default"] for r in group if "error" not in r["runs"].get("default", {"error": 1})]
        stages = sorted({s for run in default for s in run.get("stageMillis", {})}, key=lambda s: -statistics.fmean([run["stageMillis"].get(s, 0) for run in default]))
        out[kind] = {
            "images": len(group),
            "classifierKind": dict(Counter(str(r["classifier"].get("kind", "error")) for r in group).most_common()),
            "classifierSubject": dict(Counter(str(r["classifier"].get("subject", "error")) for r in group).most_common()),
            "presets": per_preset,
            "stageMillisDefault": {s: summary([run["stageMillis"].get(s) for run in default]) for s in stages},
            "stagePeakBytesDefault": {s: summary([run["stagePeakBytes"].get(s) for run in default]) for s in stages},
        }
    return out


def failures(engine, rows):
    found = []
    for row in rows:
        if "error" in row["classifier"]:
            found.append({"engine": engine, "id": row["id"], "kind": row["kind"], "preset": "classifier", "error": row["classifier"]["error"]})
        for preset, run in row["runs"].items():
            for key in ("error", "perturbedError"):
                if run.get(key):
                    found.append({"engine": engine, "id": row["id"], "kind": row["kind"], "preset": preset, "stage": key, "error": run[key]})
    return found


def cross_engine(web, kotlin, private, margin):
    theirs = {r["id"]: r for r in kotlin}
    rows = []
    for mine in web:
        other = theirs.get(mine["id"])
        if other is None:
            continue
        classifier_same = mine["classifier"].get("kind") == other["classifier"].get("kind") and mine["classifier"].get("subject") == other["classifier"].get("subject")
        for preset, a in mine["runs"].items():
            b = other["runs"].get(preset)
            if b is None or "error" in a or "error" in b:
                continue
            row = {"id": mine["id"], "kind": mine["kind"], "preset": preset, "classifierSame": classifier_same}
            for key in EXACT:
                row[f"{key}Same"] = a.get(key) == b.get(key)
            sa, sb = a.get("stability"), b.get("stability")
            row["stabilityDelta"] = round(abs(sa - sb), 6) if isinstance(sa, (int, float)) and isinstance(sb, (int, float)) else None
            name = f"{mine['id']}~{''.join(c if c.isalnum() or c == '-' else '-' for c in preset)}.bits.z"
            wf, kf = private / "web" / name, private / "kotlin" / name
            row["rasterF"] = f_score(read_bits(wf), read_bits(kf), margin) if wf.is_file() and kf.is_file() else None
            rows.append(row)
    out = {}
    for kind, group in by_kind(rows).items():
        n = len(group)
        out[kind] = {
            "runs": n,
            "classifierSame": sum(r["classifierSame"] for r in group),
            **{f"{key}Same": sum(r[f"{key}Same"] for r in group) for key in EXACT},
            "stabilityDelta": summary([r["stabilityDelta"] for r in group]),
            "rasterF": summary([r["rasterF"] for r in group]),
        }
    return out, rows


def brisque(rows, private, model, ranges):
    import cv2

    for row in rows:
        if "error" in row:
            continue
        scores = {}
        for variant in VARIANTS:
            file = private / "denoise" / f"{row['id']}.{variant}.rgba.z"
            scores[variant] = round(float(cv2.quality.QualityBRISQUE_compute(read_bgr(file), str(model), str(ranges))[0]), 4) if file.is_file() else None
        row["brisque"] = scores


def denoise_aggregates(rows):
    out = {}
    ok = [r for r in rows if "error" not in r]
    for kind, group in by_kind(ok).items():
        entry = {"images": len(group)}
        for variant in VARIANTS:
            entry[f"sigmaY.{variant}"] = summary([r["noise"][variant]["sigmaY"] for r in group])
            entry[f"sigmaChroma.{variant}"] = summary([(r["noise"][variant]["sigmaCb"] + r["noise"][variant]["sigmaCr"]) / 2 for r in group])
            entry[f"brisque.{variant}"] = summary([r.get("brisque", {}).get(variant) for r in group])
        for variant in ("classical", "learned"):
            entry[f"edgeRetention.{variant}"] = summary([r["detail"][variant]["edgeRetention"] for r in group])
            entry[f"flatResidual.{variant}"] = summary([r["detail"][variant]["flatResidual"] for r in group])
        entry["millis.classical"] = summary([r["classical"]["millis"] for r in group])
        entry["millis.learned"] = summary([r["learned"]["millis"] for r in group])
        entry["firstTileMs"] = summary([r["learned"]["firstTileMs"] for r in group])
        entry["fullPhotoTiles"] = summary([r["learned"]["fullPhotoTiles"] for r in group])
        entry["fullPhotoEstimateMs"] = summary([r["learned"]["fullPhotoEstimateMs"] for r in group])
        entry["overWebBudget"] = sum(bool(r["learned"]["overWebBudget"]) for r in group)
        entry["overAndroidBudget"] = sum(bool(r["learned"]["overAndroidBudget"]) for r in group)
        entry["classicalAppliedMode"] = dict(Counter(r["classical"]["appliedMode"] for r in group).most_common())
        wins = Counter()
        for r in group:
            c, l = r["detail"]["classical"], r["detail"]["learned"]
            if c["edgeRetention"] is not None and l["edgeRetention"] is not None:
                wins["learnedKeepsMoreEdge"] += l["edgeRetention"] > c["edgeRetention"]
            if c["flatResidual"] is not None and l["flatResidual"] is not None:
                wins["learnedLeavesLessFlatNoise"] += l["flatResidual"] < c["flatResidual"]
            wins["learnedLowerSigmaY"] += r["noise"]["learned"]["sigmaY"] < r["noise"]["classical"]["sigmaY"]
            b = r.get("brisque", {})
            if isinstance(b.get("learned"), float) and isinstance(b.get("classical"), float):
                wins["learnedBetterBrisque"] += b["learned"] < b["classical"]
            if all(isinstance(b.get(v), float) for v in VARIANTS):
                wins["classicalBetterThanOriginalBrisque"] += b["classical"] < b["original"]
                wins["learnedBetterThanOriginalBrisque"] += b["learned"] < b["original"]
        entry["wins"] = dict(wins)
        out[kind] = entry
    return out


def fmt(v, digits=3):
    if v is None:
        return "-"
    if isinstance(v, float):
        return f"{v:.{digits}f}"
    return str(v)


def markdown(report):
    lines = ["# Private real-photo benchmark", ""]
    lines.append(f"Images: {report['images']}; perturbation: {json.dumps(report['perturbation'])}; denoise crop {report['crop']} px at native resolution.")
    lines.append("")
    for engine in ("web", "kotlin"):
        agg = report["trace"].get(engine)
        if not agg:
            continue
        lines += [f"## {engine}: stability and efficiency", "", "| kind | preset | n | stability mean | median | min | ms median | ms max | peak MB median | peak MB max | nodes median | paths median | SVG kB median |", "|---|---|---|---|---|---|---|---|---|---|---|---|---|"]
        for kind, k in agg.items():
            for preset, p in k["presets"].items():
                lines.append(
                    f"| {kind} | {preset} | {p['stability']['n']} | {fmt(p['stability']['mean'])} | {fmt(p['stability']['median'])} | {fmt(p['stability']['min'])} | "
                    f"{fmt(p['totalMillis']['median'], 0)} | {fmt(p['totalMillis']['max'], 0)} | {fmt((p['peakBytes']['median'] or 0) / 1e6, 0)} | {fmt((p['peakBytes']['max'] or 0) / 1e6, 0)} | "
                    f"{fmt(p['nodes']['median'], 0)} | {fmt(p['paths']['median'], 0)} | {fmt((p['svgBytes']['median'] or 0) / 1e3, 0)} |"
                )
        lines += ["", f"Classifier ({engine}):", ""]
        for kind, k in agg.items():
            lines.append(f"- {kind}: kinds {k['classifierKind']}; subjects {k['classifierSubject']}")
        lines += ["", f"Stage ms, default preset ({engine}, all images, mean, slowest first):", ""]
        stages = agg[KINDS_ALL]["stageMillisDefault"]
        lines.append(", ".join(f"{s} {fmt(v['mean'], 0)}" for s, v in list(stages.items())[:12]))
        lines.append("")
    if report.get("crossEngine"):
        lines += ["## Cross-engine agreement", "", "| kind | runs | classifier same | SVG bytes identical | nodes same | paths same | peak same | stability delta max | raster F mean | raster F min |", "|---|---|---|---|---|---|---|---|---|---|"]
        for kind, c in report["crossEngine"].items():
            lines.append(f"| {kind} | {c['runs']} | {c['classifierSame']} | {c['svgSha256Same']} | {c['nodesSame']} | {c['pathsSame']} | {c['peakBytesSame']} | {fmt(c['stabilityDelta']['max'], 4)} | {fmt(c['rasterF']['mean'], 4)} | {fmt(c['rasterF']['min'], 4)} |")
        lines.append("")
    if report.get("denoise"):
        lines += ["## Denoiser: classical Clean photo vs NAFNet (web, fp16, tiled 256/32)", "", "| kind | n | sigmaY orig | classical | learned | edge kept classical | learned | flat residual classical | learned | BRISQUE orig | classical | learned | ms classical | ms learned |", "|---|---|---|---|---|---|---|---|---|---|---|---|---|---|"]
        for kind, d in report["denoise"].items():
            lines.append(
                f"| {kind} | {d['images']} | {fmt(d['sigmaY.original']['mean'], 5)} | {fmt(d['sigmaY.classical']['mean'], 5)} | {fmt(d['sigmaY.learned']['mean'], 5)} | "
                f"{fmt(d['edgeRetention.classical']['mean'])} | {fmt(d['edgeRetention.learned']['mean'])} | {fmt(d['flatResidual.classical']['mean'])} | {fmt(d['flatResidual.learned']['mean'])} | "
                f"{fmt(d['brisque.original']['mean'], 2)} | {fmt(d['brisque.classical']['mean'], 2)} | {fmt(d['brisque.learned']['mean'], 2)} | {fmt(d['millis.classical']['median'], 0)} | {fmt(d['millis.learned']['median'], 0)} |"
            )
        lines += ["", "Wins per kind (count of images):", ""]
        for kind, d in report["denoise"].items():
            lines.append(f"- {kind}: {d['wins']}; full-photo tiles median {fmt(d['fullPhotoTiles']['median'], 0)}, over web budget {d['overWebBudget']}, over Android budget {d['overAndroidBudget']}")
        lines.append("")
    lines += ["## Failures", ""]
    if report["failures"]:
        for f in report["failures"]:
            lines.append(f"- {f['engine']} {f['id']} ({f['kind']}) {f['preset']} {f.get('stage', '')}: {f['error']}")
    else:
        lines.append("None.")
    lines += ["", f"BRISQUE: {report['brisqueImplementation']}", ""]
    return "\n".join(lines) + "\n"


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--out", required=True)
    parser.add_argument("--private", required=True)
    parser.add_argument("--corpus", required=True)
    parser.add_argument("--brisque-model", required=True)
    parser.add_argument("--brisque-range", required=True)
    args = parser.parse_args()
    out = pathlib.Path(args.out)
    private = pathlib.Path(args.private)
    corpus = json.loads((pathlib.Path(args.corpus) / "corpus.json").read_text(encoding="utf8"))
    margin = json.loads((HERE / "set.json").read_text(encoding="utf8"))["toleranceMarginPx"]
    web = load_rows(out, "web-corpus-trace-*.json")
    kotlin = load_rows(out, "kotlin-corpus-trace.json")
    denoise = load_rows(out, "web-corpus-denoise-*.json")
    brisque(denoise, private, pathlib.Path(args.brisque_model), pathlib.Path(args.brisque_range))
    cross, cross_rows = cross_engine(web, kotlin, private, margin)
    try:
        dist = metadata.metadata("opencv-contrib-python-headless")
        implementation = f"OpenCV contrib quality module, opencv-contrib-python-headless {dist['Version']}, licence {dist.get('License-Expression') or dist.get('License') or 'Apache 2.0'}"
    except metadata.PackageNotFoundError:
        implementation = "unavailable"
    report = {
        "format": "trace-bench-corpus-report@1",
        "images": len(corpus["images"]),
        "kinds": dict(Counter(e["kind"] for e in corpus["images"])),
        "perturbation": corpus.get("perturbation"),
        "crop": corpus.get("crop"),
        "brisqueImplementation": implementation,
        "trace": {"web": trace_aggregates(web), "kotlin": trace_aggregates(kotlin)},
        "crossEngine": cross,
        "denoise": denoise_aggregates(denoise),
        "failures": failures("web", web) + failures("kotlin", kotlin) + [
            {"engine": "web", "id": r["id"], "kind": r["kind"], "preset": "denoise", "error": r["error"]} for r in denoise if "error" in r
        ],
        "perImage": {"denoise": denoise, "crossEngine": cross_rows},
    }
    (out / "corpus-report.json").write_text(json.dumps(report, indent=1) + "\n", encoding="utf8")
    text = markdown(report)
    (out / "corpus-report.md").write_text(text, encoding="utf8")
    print(text)
    return 0


if __name__ == "__main__":
    sys.exit(main())
