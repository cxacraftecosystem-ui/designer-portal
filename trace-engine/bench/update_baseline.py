import argparse
import json
import math
import os
import pathlib
import shutil
import subprocess
import sys
import tempfile

HERE = pathlib.Path(__file__).resolve().parent
ROOT = HERE.parents[1]
BASELINE = HERE / "baseline.json"
SPEC = ROOT / "trace-engine" / "spec.json"
CONTRACT = ROOT / "trace-engine" / "conformance" / "TOLERANCES.json"
ENGINES = ("web", "kotlin")
GATED = ("fidelity", "stability", "psnrIn", "psnrOut", "ssimIn", "ssimOut", "regionIoU", "deltaE", "nodes", "paths", "svgBytes", "peakBytes")
TOLERANCE = {
    "fidelity": {"abs": 0.01},
    "stability": {"abs": 0.01},
    "psnrOut": {"abs": 0.05},
    "ssimOut": {"abs": 0.002},
    "regionIoU": {"abs": 0.01},
    "deltaE": {"abs": 0.05},
    "nodes": {"rel": 0.02},
    "paths": {"rel": 0.02},
    "svgBytes": {"rel": 0.02},
    "peakBytes": {"rel": 0.0},
}
NON_ORIENT = "orient"


def run_web(staging):
    npx = "npx.cmd" if os.name == "nt" else "npx"
    return subprocess.run(
        [npx, "playwright", "test", "e2e/trace-bench-unit.spec.ts"],
        cwd=ROOT / "frontend",
        env=dict(os.environ, TRACE_BENCH_OUT=str(staging)),
    ).returncode


def run_kotlin(staging):
    gradlew = str(ROOT / "android" / ("gradlew.bat" if os.name == "nt" else "gradlew"))
    return subprocess.run(
        [gradlew, ":core-pipeline:test", "--rerun", "--tests", "com.offlinetracer.pipeline.BenchTest",
         "-Dorg.gradle.jvmargs=-Xmx1g", "--console=plain"],
        cwd=ROOT / "android",
        env=dict(os.environ, TRACE_BENCH_OUT=str(staging)),
    ).returncode


def cross_engine(engines):
    contract = json.loads(CONTRACT.read_text(encoding="utf8"))["bench"]
    exact = contract["exact"]
    numeric = contract["numeric"]
    web = engines.get("web", {}).get("runs", {})
    kotlin = engines.get("kotlin", {}).get("runs", {})
    problems = []
    for key in sorted(set(web) | set(kotlin)):
        if key not in web or key not in kotlin:
            problems.append(f"{key}: only the {'web' if key in web else 'kotlin'} engine ran it")
            continue
        a = web[key]
        b = kotlin[key]
        for metric in exact:
            if a.get(metric) != b.get(metric):
                problems.append(f"{key}.{metric}: web {a.get(metric)}, kotlin {b.get(metric)}")
        for metric, t in numeric.items():
            x = a.get(metric)
            y = b.get(metric)
            if x is None or y is None:
                if x != y:
                    problems.append(f"{key}.{metric}: web {x}, kotlin {y}")
                continue
            if abs(x - y) > t.get("abs", 0) + t.get("rel", 0) * abs(x):
                problems.append(f"{key}.{metric}: web {x}, kotlin {y}")
    return problems


def mean(values):
    values = [v for v in values if isinstance(v, (int, float))]
    return None if not values else round(sum(values) / len(values), 4)


def summarise(runs):
    families = {}
    for key, run in runs.items():
        image, preset = key.split("|", 1)
        family = image.split("-", 1)[0]
        families.setdefault(family, []).append(run)
    out = {}
    for family, rows in sorted(families.items()):
        out[family] = {metric: mean([r.get(metric) for r in rows]) for metric in GATED}
        out[family]["runs"] = len(rows)
    return out


def load_engine(staging, engine):
    runs = {}
    for file in sorted(staging.glob(f"{engine}-*.json")):
        body = json.loads(file.read_text(encoding="utf8"))
        if "runs" in body:
            for key, run in body["runs"].items():
                runs[key] = {metric: run.get(metric) for metric in GATED}
    return runs


def fit(rows):
    spec = json.loads(SPEC.read_text(encoding="utf8"))
    proxy_edge = spec["classifier"]["proxyLongEdge"]
    per_source = spec["resources"]["memoryModel"]["perSourcePixel"]
    per_proxy = 0
    per_working = {}
    for row in rows:
        source = row["sourcePixels"]
        proxy = min(source, proxy_edge * proxy_edge)
        for stage, peak in row["stagePeakBytes"].items():
            rest = peak - per_source * source
            if stage == NON_ORIENT:
                per_proxy = max(per_proxy, math.ceil(rest / proxy))
            else:
                ratio = math.ceil(rest / row["workingPixels"])
                per_working[row["engine"]] = max(per_working.get(row["engine"], 0), ratio)
    return per_proxy, per_working


def dump(value, indent=0):
    pad = "  " * indent
    if isinstance(value, dict):
        if not value:
            return "{}"
        rows = [f"{pad}  {json.dumps(k, ensure_ascii=False)}: {dump(v, indent + 1)}" for k, v in value.items()]
        return "{\n" + ",\n".join(rows) + "\n" + pad + "}"
    if isinstance(value, list):
        if not value:
            return "[]"
        if all(not isinstance(v, (dict, list)) for v in value):
            return "[" + ", ".join(json.dumps(v, ensure_ascii=False) for v in value) + "]"
        rows = [f"{pad}  {dump(v, indent + 1)}" for v in value]
        return "[\n" + ",\n".join(rows) + "\n" + pad + "]"
    return json.dumps(value, ensure_ascii=False)


def apply_fit(per_proxy, per_working, fitted_on):
    raw = SPEC.read_text(encoding="utf8").replace("\r\n", "\n")
    spec = json.loads(raw)
    model = spec["resources"]["memoryModel"]
    model["fittedOn"] = fitted_on
    model["perProxyPixel"] = per_proxy
    model["perWorkingPixel"] = {engine: per_working.get(engine, 0) for engine in model["perWorkingPixel"]}
    marker = '\n  "resources": '
    start = raw.rindex(marker)
    after = raw.find('\n  "', start + len(marker))
    tail = "," + raw[after:] if after >= 0 else "\n}\n"
    text = raw[:start] + marker + dump(spec["resources"], 1) + tail
    if json.loads(text) != spec:
        raise SystemExit("the refitted spec.json does not round-trip")
    SPEC.write_text(text, encoding="utf8", newline="\n")


def check():
    if not BASELINE.exists():
        print("trace-engine/bench/baseline.json is missing; run python trace-engine/bench/update_baseline.py")
        return 1
    baseline = json.loads(BASELINE.read_text(encoding="utf8"))
    spec = json.loads(SPEC.read_text(encoding="utf8"))
    model = spec["resources"]["memoryModel"]
    per_proxy, per_working = fit(baseline["memorySweep"])
    problems = []
    if model["perProxyPixel"] != per_proxy:
        problems.append(f"memoryModel.perProxyPixel is {model['perProxyPixel']}, the fit gives {per_proxy}")
    for engine, value in per_working.items():
        if model["perWorkingPixel"].get(engine) != value:
            problems.append(f"memoryModel.perWorkingPixel.{engine} is {model['perWorkingPixel'].get(engine)}, the fit gives {value}")
    for engine in ENGINES:
        if not baseline["engines"].get(engine, {}).get("runs"):
            problems.append(f"the baseline has no runs for the {engine} engine")
    problems.extend(cross_engine(baseline["engines"]))
    for problem in problems:
        print(problem)
    if problems:
        print("Run python trace-engine/bench/update_baseline.py and commit the baseline with spec.json.")
        return 1
    print("The memory model matches the fit of the committed sweep, and both engines have a baseline that agrees run for run.")
    return 0


def main():
    parser = argparse.ArgumentParser(description="Rewrite trace-engine/bench/baseline.json and refit the memory model.")
    parser.add_argument("--check", action="store_true", help="fail when spec.json's memory model is not the fit of the baseline sweep")
    args = parser.parse_args()
    if args.check:
        return check()
    staging = pathlib.Path(tempfile.mkdtemp(prefix="trace-bench-"))
    try:
        if run_web(staging) != 0 or not any(staging.glob("web-*.json")):
            print("The web bench did not finish, so the baseline was left unchanged.")
            return 1
        if run_kotlin(staging) != 0 or not any(staging.glob("kotlin-*.json")):
            print("The Kotlin bench did not finish, so the baseline was left unchanged.")
            return 1
        sweep = json.loads((staging / "web-memory.json").read_text(encoding="utf8"))["rows"]
        engines = {}
        for engine in ENGINES:
            runs = load_engine(staging, engine)
            engines[engine] = {"summary": summarise(runs), "runs": dict(sorted(runs.items()))}
        differences = cross_engine(engines)
        if differences:
            for problem in differences:
                print(problem)
            print(f"{len(differences)} metrics differ between the engines, so the baseline was left unchanged.")
            print("Make the engines agree under the bench block of trace-engine/conformance/TOLERANCES.json, then run this again.")
            return 1
        baseline = {
            "format": "trace-bench-baseline@1",
            "set": "trace-engine/bench/set.json",
            "tolerance": TOLERANCE,
            "engines": engines,
            "memorySweep": sweep,
        }
        BASELINE.write_text(json.dumps(baseline, indent=1) + "\n", encoding="utf8", newline="\n")
        per_proxy, per_working = fit(sweep)
        fixtures = sorted({row["fixture"] for row in sweep})
        apply_fit(per_proxy, per_working, f"{len(fixtures)} conformance fixtures x {len(per_working)} edge engines, upper envelope")
        subprocess.run([sys.executable, str(ROOT / "scripts" / "tools" / "trace_engine_spec.py")], check=True)
        for engine in ENGINES:
            for family, row in engines[engine]["summary"].items():
                print(engine, family, json.dumps(row))
        print("memory model: per proxy pixel", per_proxy, "per working pixel", json.dumps(per_working))
        return 0
    finally:
        shutil.rmtree(staging, ignore_errors=True)


if __name__ == "__main__":
    sys.exit(main())
