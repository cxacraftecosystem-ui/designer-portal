# frontend/lib/trace

This folder holds the web half of the trace engine: `engine/` and `worker/`. Next to them is the
portal glue that calls it (`traceClient.ts`, `imageEdit*.ts`, `spawn*Worker.ts`).

The engine is described in `docs/TRACE_ENGINE.md`: its stages, parameters, subjects and styles, and
why the web and Kotlin copies are what they are. Its fingerprint is `trace-engine/MANIFEST.txt`. Any
change here needs the same change in `android/core-*`, and both test suites check them against
`trace-engine/presets.golden.json`.
