import argparse
import json
import pathlib
import re
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parents[2]
CONFORMANCE = ROOT / "trace-engine" / "conformance"
WEB_PIPELINE = ROOT / "frontend" / "lib" / "trace" / "engine" / "pipeline.ts"
KOTLIN_STAGES = ROOT / "android" / "core-pipeline" / "src" / "main" / "java" / "com" / "offlinetracer" / "pipeline" / "Stages.kt"
RUNNERS = {
    "web conformance runner": ROOT / "frontend" / "e2e" / "trace-conformance-unit.spec.ts",
    "Kotlin conformance runner": ROOT / "android" / "core-pipeline" / "src" / "test" / "java" / "com" / "offlinetracer" / "pipeline" / "ConformanceTest.kt",
}
GOLDEN_RUNNERS = {
    "web presets golden spec": ROOT / "frontend" / "e2e" / "trace-engine-presets-unit.spec.ts",
    "Kotlin presets golden test": ROOT / "android" / "core-pipeline" / "src" / "test" / "java" / "com" / "offlinetracer" / "pipeline" / "PresetsGoldenTest.kt",
}
EXPORT_RUNNERS = {
    "web export runner": ROOT / "frontend" / "e2e" / "trace-exports-unit.spec.ts",
    "Kotlin export runner": ROOT / "android" / "core-pipeline" / "src" / "test" / "java" / "com" / "offlinetracer" / "pipeline" / "ExportConformanceTest.kt",
}
EXPORT_CASES = "exports"
CLEAN_PHOTO_CASES = "clean-photo"
SKIP_MARKERS = ("test.skip", "test.fixme", "describe.skip", "@Ignore", "@Disabled")
CONTRACT_PATHS = ("trace-engine/conformance/", "trace-engine/presets.golden.json")


def web_stage_ids():
    text = WEB_PIPELINE.read_text(encoding="utf-8")
    return re.findall(r"\{ id: '([a-z]+)', label: '[^']+' \}", text)


def kotlin_stage_ids():
    text = KOTLIN_STAGES.read_text(encoding="utf-8")
    constants = dict(re.findall(r'const val ([A-Z_]+) = "([a-z]+)"', text))
    block = text[text.index("val ALL: List<Stage> = listOf("):]
    block = block[: block.index("\n    )")]
    return [constants[name] for name in re.findall(r"Stage\(([A-Z_]+), \"", block)]


def check_runner(label, path, needles, problems):
    if not path.is_file():
        problems.append(f"the {label} ({path.relative_to(ROOT).as_posix()}) is missing")
        return
    text = path.read_text(encoding="utf-8")
    for needle in needles:
        if needle not in text:
            problems.append(f"the {label} does not read {needle}")
    for marker in SKIP_MARKERS:
        if marker in text:
            problems.append(f"the {label} skips tests ({marker})")


def changed_contract_files(base):
    if not base:
        return None
    if subprocess.run(["git", "cat-file", "-e", f"{base}^{{commit}}"], cwd=ROOT, capture_output=True).returncode != 0:
        subprocess.run(["git", "fetch", "--no-tags", "--depth=1", "origin", base], cwd=ROOT, capture_output=True)
    diff = subprocess.run(["git", "diff", "--name-only", f"{base}...HEAD"], cwd=ROOT, capture_output=True, text=True)
    if diff.returncode != 0:
        diff = subprocess.run(["git", "diff", "--name-only", base, "HEAD"], cwd=ROOT, capture_output=True, text=True)
    if diff.returncode != 0:
        print(f"warning: could not diff against {base}; the ratchet on known drift was not checked")
        return None
    return [line for line in diff.stdout.splitlines() if line.startswith(CONTRACT_PATHS)]


def base_known_drift(base):
    shown = subprocess.run(["git", "show", f"{base}:trace-engine/conformance/TOLERANCES.json"], cwd=ROOT, capture_output=True, text=True)
    if shown.returncode != 0:
        return None
    return {(d["fixture"], d["from"]) for d in json.loads(shown.stdout).get("knownDrift", [])}


def main():
    parser = argparse.ArgumentParser(description="Fail when the two trace engines' conformance runners are not paired.")
    parser.add_argument("--base", default="", help="the pull request base commit, for the known-drift ratchet")
    args = parser.parse_args()
    problems = []

    for label, path in RUNNERS.items():
        check_runner(label, path, ("fixtures.json", "TOLERANCES.json"), problems)
    for label, path in GOLDEN_RUNNERS.items():
        check_runner(label, path, ("presets.golden.json",), problems)

    web_ids = web_stage_ids()
    kotlin_ids = kotlin_stage_ids()
    if not web_ids or web_ids != kotlin_ids:
        problems.append(f"the stage lists differ: web {web_ids}, Kotlin {kotlin_ids}")
    spec_ids = json.loads((ROOT / "trace-engine" / "spec.json").read_text(encoding="utf-8"))["stages"]
    if spec_ids != web_ids:
        problems.append(f"trace-engine/spec.json lists stages {spec_ids}, but the engines run {web_ids}")

    fixtures = json.loads((CONFORMANCE / "fixtures.json").read_text(encoding="utf-8"))["fixtures"]
    ids = [f["id"] for f in fixtures]
    if len(set(ids)) != len(ids):
        problems.append("fixtures.json repeats a fixture id")
    expected_dir = CONFORMANCE / "expected"
    for fixture in fixtures:
        for key in ("input", "truth"):
            if not (CONFORMANCE / fixture[key]).is_file():
                problems.append(f"{fixture['id']}: {fixture[key]} is missing")
        expected = expected_dir / f"{fixture['id']}.json"
        if not expected.is_file():
            problems.append(f"{fixture['id']}: expected/{expected.name} is missing")
            continue
        record = json.loads(expected.read_text(encoding="utf-8"))
        if record.get("stageIds") != web_ids:
            problems.append(f"{fixture['id']}: the expectation was written for other stages; regenerate it")
        if [s["id"] for s in record.get("stages", [])] != web_ids:
            problems.append(f"{fixture['id']}: the expectation does not summarise every stage")
    for label, path in EXPORT_RUNNERS.items():
        check_runner(label, path, ["exports.json"], problems)
    if not (CONFORMANCE / f"{EXPORT_CASES}.json").is_file() or not (expected_dir / f"{EXPORT_CASES}.json").is_file():
        problems.append(f"{EXPORT_CASES}.json and expected/{EXPORT_CASES}.json must both exist")
    for label, path in RUNNERS.items():
        check_runner(label, path, [f"{CLEAN_PHOTO_CASES}.json"], problems)
    clean_cases = json.loads((CONFORMANCE / "fixtures.json").read_text(encoding="utf-8")).get("cleanPhoto", [])
    for case in clean_cases:
        for key in ("input", "evenlyLit"):
            if not (CONFORMANCE / case[key]).is_file():
                problems.append(f"{case['id']}: {case[key]} is missing")
    clean_expected = expected_dir / f"{CLEAN_PHOTO_CASES}.json"
    if not clean_expected.is_file():
        problems.append(f"expected/{CLEAN_PHOTO_CASES}.json is missing")
    elif sorted(json.loads(clean_expected.read_text(encoding="utf-8")).get("cases", {})) != sorted(c["id"] for c in clean_cases):
        problems.append(f"expected/{CLEAN_PHOTO_CASES}.json does not cover the cleanPhoto cases in fixtures.json; regenerate it")
    for extra in sorted(set(p.stem for p in expected_dir.glob("*.json")) - set(ids) - {EXPORT_CASES, CLEAN_PHOTO_CASES}):
        problems.append(f"expected/{extra}.json has no fixture")

    tolerances = json.loads((CONFORMANCE / "TOLERANCES.json").read_text(encoding="utf-8"))
    drift = {(d["fixture"], d["from"]) for d in tolerances.get("knownDrift", [])}
    for fixture, stage in sorted(drift):
        if fixture not in ids or stage not in web_ids:
            problems.append(f"knownDrift names {fixture} from {stage}, which is not a fixture and stage")

    changed = changed_contract_files(args.base)
    if changed:
        print("This change touches the engine contract:")
        for path in changed:
            print(f"  {path}")
        before = base_known_drift(args.base)
        if before is not None:
            for fixture, stage in sorted(drift - before):
                problems.append(f"knownDrift gained {fixture} from {stage}; drift may only be removed, never added")

    inputs = subprocess.run([sys.executable, str(CONFORMANCE / "generate_inputs.py"), "--check"], cwd=ROOT, capture_output=True, text=True)
    if inputs.returncode != 0:
        problems.append("the conformance inputs differ from their generator: " + inputs.stdout.strip())

    for problem in problems:
        print(problem)
    if problems:
        print("See docs/TRACE_ENGINE.md, 'Changing engine behaviour safely'.")
        return 1
    print(f"Both runners are present and replay all {len(ids)} fixtures through the same {len(web_ids)} stages.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
