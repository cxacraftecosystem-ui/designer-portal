import os
import pathlib
import shutil
import subprocess
import sys
import tempfile

HERE = pathlib.Path(__file__).resolve().parent
ROOT = HERE.parents[1]
EXPECTED = HERE / "expected"


def main():
    staging = pathlib.Path(tempfile.mkdtemp(prefix="trace-conformance-"))
    try:
        npx = "npx.cmd" if os.name == "nt" else "npx"
        web = subprocess.run(
            [npx, "playwright", "test", "e2e/trace-conformance-unit.spec.ts", "e2e/trace-exports-unit.spec.ts"],
            cwd=ROOT / "frontend",
            env=dict(os.environ, TRACE_CONFORMANCE_WRITE=str(staging)),
        )
        if web.returncode != 0 or not any(staging.glob("*.json")):
            print("The web engine did not write new expectations, so expected/ was left unchanged.")
            return 1
        gradlew = str(ROOT / "android" / ("gradlew.bat" if os.name == "nt" else "gradlew"))
        kotlin = subprocess.run(
            [gradlew, ":core-pipeline:test", "--rerun", "--tests", "com.offlinetracer.pipeline.ConformanceTest",
             "--tests", "com.offlinetracer.pipeline.ExportConformanceTest",
             "-Dorg.gradle.jvmargs=-Xmx1g", "--console=plain"],
            cwd=ROOT / "android",
            env=dict(os.environ, TRACE_CONFORMANCE_EXPECTED=str(staging)),
        )
        if kotlin.returncode != 0:
            print("The Kotlin runner fails on the new expectations, so expected/ was left unchanged.")
            print("Make the Kotlin engine agree with the web engine, or record the drift, then run this again.")
            return 1
        shutil.rmtree(EXPECTED, ignore_errors=True)
        EXPECTED.mkdir(parents=True)
        for file in sorted(staging.glob("*.json")):
            shutil.copyfile(file, EXPECTED / file.name)
        print(f"Wrote {len(list(EXPECTED.glob('*.json')))} expectations, which both engines meet.")
        return 0
    finally:
        shutil.rmtree(staging, ignore_errors=True)


if __name__ == "__main__":
    sys.exit(main())
