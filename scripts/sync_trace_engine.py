from __future__ import annotations

import argparse
import hashlib
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
MANIFEST = Path("shared/trace-engine.sha256")
DEFAULT_TARGET = Path("C:/dev/IIT/wt-trace-fr")
SHARED_DIRS = (
    "frontend/lib/trace",
    "android/core-imaging",
    "android/core-vector",
    "android/core-pipeline",
    "android/core-export",
    "android/core-models",
    "trace-engine",
)
SKIPPED_PARTS = {"build", ".gradle", ".kotlin", "__pycache__", "node_modules", ".pytest_cache"}
SHARED_EXTRA = (
    "docs/TRACE_ENGINE.md",
    "docs/fixtures/gradient-blob.json",
    "docs/fixtures/single-pixel.json",
    "docs/fixtures/step-edge.json",
    "scripts/sync_trace_engine.py",
    "scripts/tools/trace_engine_spec.py",
    "scripts/tools/trace_engine_manifest.py",
    "scripts/tools/trace_engine_pairing.py",
    "frontend/e2e/trace-conformance-unit.spec.ts",
    "frontend/e2e/trace-engine-presets-unit.spec.ts",
    "frontend/e2e/trace-engine-unit.spec.ts",
    "frontend/e2e/trace-bench-unit.spec.ts",
    "frontend/e2e/trace-resources-unit.spec.ts",
    "frontend/e2e/trace-models-delivery-unit.spec.ts",
    "frontend/e2e/trace-models-runtime-unit.spec.ts",
    "frontend/e2e/trace-models-conformance-unit.spec.ts",
    "frontend/e2e/trace-models-bench-unit.spec.ts",
    "frontend/e2e/trace-colour-unit.spec.ts",
    "frontend/e2e/trace-exports-unit.spec.ts",
    "backend/tests/test_trace_engine_parity.py",
)


def files_under(root: Path, base: str) -> list[str]:
    return sorted(
        path.relative_to(root).as_posix()
        for path in (root / base).rglob("*")
        if path.is_file() and not SKIPPED_PARTS.intersection(path.relative_to(root / base).parts)
    )


def shared_files(root: Path) -> list[str]:
    listed: list[str] = []
    for base in SHARED_DIRS:
        listed.extend(files_under(root, base))
    return listed + list(SHARED_EXTRA)


def digest(path: Path) -> str:
    return hashlib.sha256(path.read_bytes().replace(b"\r\n", b"\n")).hexdigest()


def manifest_text(root: Path) -> str:
    return "".join(f"{digest(root / rel)}  {rel}\n" for rel in shared_files(root))


def check(root: Path) -> int:
    expected = (root / MANIFEST).read_text(encoding="utf-8").replace("\r\n", "\n")
    if expected != manifest_text(root):
        print("shared/trace-engine.sha256 is out of date; run scripts/sync_trace_engine.py in designer-portal", file=sys.stderr)
        return 1
    print("trace engine manifest OK")
    return 0


def copy_to(target: Path) -> int:
    if target == ROOT:
        print("the target is this checkout", file=sys.stderr)
        return 1
    text = manifest_text(ROOT)
    (ROOT / MANIFEST).write_text(text, encoding="utf-8", newline="\n")
    wanted = set(shared_files(ROOT))
    for base in SHARED_DIRS:
        if (target / base).is_dir():
            for rel in files_under(target, base):
                if rel not in wanted:
                    (target / rel).unlink()
    for rel in shared_files(ROOT):
        destination = target / rel
        destination.parent.mkdir(parents=True, exist_ok=True)
        destination.write_bytes((ROOT / rel).read_bytes())
    (target / MANIFEST).write_text(text, encoding="utf-8", newline="\n")
    if manifest_text(target) != text:
        print("the copy does not match after syncing", file=sys.stderr)
        return 1
    print(f"synced {len(wanted)} files to {target}")
    return 0


def main() -> int:
    parser = argparse.ArgumentParser(prog="sync_trace_engine.py")
    parser.add_argument("--to", type=Path, default=DEFAULT_TARGET)
    parser.add_argument("--check", action="store_true")
    parser.add_argument("--manifest-only", action="store_true")
    args = parser.parse_args()
    if args.check:
        return check(ROOT)
    if args.manifest_only:
        (ROOT / MANIFEST).write_text(manifest_text(ROOT), encoding="utf-8", newline="\n")
        print("manifest rewritten")
        return 0
    return copy_to(args.to.resolve())


if __name__ == "__main__":
    raise SystemExit(main())
