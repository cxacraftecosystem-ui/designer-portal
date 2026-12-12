import argparse
import hashlib
import pathlib
import sys

ROOT = pathlib.Path(__file__).resolve().parents[2]
MANIFEST = ROOT / "trace-engine" / "MANIFEST.txt"
SOURCES = (
    ("frontend/lib/trace/engine", "*.ts"),
    ("frontend/lib/trace/worker", "*.ts"),
    ("android/core-imaging/src/main", "*.kt"),
    ("android/core-vector/src/main", "*.kt"),
    ("android/core-pipeline/src/main", "*.kt"),
    ("android/core-export/src/main", "*.kt"),
    ("trace-engine", "presets.golden.json"),
    ("trace-engine/conformance", "*.json"),
)
EXCLUDED = ("trace-engine/conformance/models/",)


def digest(path: pathlib.Path) -> str:
    return hashlib.sha256(path.read_bytes().replace(b"\r\n", b"\n")).hexdigest()


def render() -> str:
    rows = []
    for base, pattern in SOURCES:
        paths = sorted((ROOT / base).rglob(pattern), key=lambda p: p.relative_to(ROOT).as_posix())
        for path in paths:
            rel = path.relative_to(ROOT).as_posix()
            if rel.startswith(EXCLUDED):
                continue
            rows.append(f"{digest(path)}  {rel}")
    return "\n".join(rows) + "\n"


def main() -> int:
    parser = argparse.ArgumentParser(description="Write or check trace-engine/MANIFEST.txt.")
    parser.add_argument("--check", action="store_true", help="fail if the manifest is stale")
    args = parser.parse_args()
    text = render()
    if args.check:
        current = MANIFEST.read_bytes().decode("utf-8").replace("\r\n", "\n") if MANIFEST.exists() else ""
        if current != text:
            print(
                "trace-engine/MANIFEST.txt is stale: run python scripts/tools/trace_engine_manifest.py",
                file=sys.stderr,
            )
            return 1
        return 0
    MANIFEST.write_bytes(text.encode("utf-8"))
    return 0


if __name__ == "__main__":
    sys.exit(main())
