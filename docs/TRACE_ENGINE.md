# The trace engine

One engine, written twice: TypeScript for the web and Kotlin for Android. Both portals use it, and
both copies must stay feature-for-feature equal. This file is the engine's single description.
Code carries no comments, so the reasons for its choices live here.

| Language | Where | Runs on |
|---|---|---|
| TypeScript | `frontend/lib/trace/engine/`, `frontend/lib/trace/worker/` | a Web Worker; typed arrays throughout |
| Kotlin | `android/core-imaging`, `core-vector`, `core-pipeline`, `core-export` (package `com.offlinetracer.*`) | the handset; `Parallel` and `Accel` for row-parallel work |

The portal glue sits outside the engine and may differ between portals: `traceClient.ts`,
`imageEdit*.ts` and `spawn*Worker.ts` on the web, `DwTraceKotlin*.kt` and `DwSketchTrace*.kt` on Android.

## Stages

`stageIds()` names the stages each copy reports progress for.

| Web (12) | Android (finer) |
|---|---|
| prepare: orient, perspective, scale to working size | orient, perspective, downscale |
| matte, crop | grayscale, denoise, contrast |
| gray, denoise, contrast | matte, crop |
| edge | edge, binarise |
| cleanup | morphology, blobs, bridge |
| skeleton | skeleton, prune |
| distance, vectorize, document | distance, vectorize, document |

The two copies don't yet run matte and crop in the same order. See "Still open" below.

## Parameters

Seven groups. Names, types, defaults and ranges are the same in both copies, and the golden checks them.
A value outside its range is clamped. A value that isn't a finite number (NaN in Kotlin; NaN, Infinity
or a non-number on the web) falls back to the default. Integers are truncated on the web. Kotlin
already holds them as `Int`.

| Group | Parameter | Type | Default | Range |
|---|---|---|---|---|
| preprocess | autoOrient | bool | true | |
| | perspectiveCorrect | bool | false | |
| | workingLongEdge | int | 2048 | 256–8192 |
| | denoise | NONE, BILATERAL, MEDIAN, ANISOTROPIC | BILATERAL | |
| | denoiseStrength | float | 0.5 | 0–1 |
| | medianRadius | int | 1 | 0–32 |
| | claheEnabled | bool | true | |
| | claheClip | float | 2 | 1–16 |
| | claheTiles | int | 8 | 1–64 |
| | brightness, contrast | float | 0 | −1–1 |
| | gamma | float | 1 | 0.05–10 |
| | unsharpAmount | float | 0 | 0–5 |
| | unsharpSigma | float | 1.5 | 0.05–32 |
| | invertInput | bool | false | |
| matte | mode | NONE, BORDER_FLOOD, SALIENCY, SUBJECT | NONE | |
| | tolerance | float | 0.18 | 0–1 |
| | feather | float | 1.5 | 0–32 |
| | threshold | float | 0.5 | 0–1 |
| edge | engine | CANNY, XDOG, FDOG, ADAPTIVE, LOG, MODEL | FDOG | |
| | sensitivity | float | 0.5 | 0–1 |
| | blurSigma | float | 1.2 | 0.05–16 |
| | cannyLow, cannyHigh | float | −1 (automatic) | 0–1; negative means automatic; swapped if low > high |
| | dogSigma | float | 1 | 0.05–16 |
| | dogK | float | 1.6 | 1.05–8 |
| | dogTau | float | 0.98 | 0–0.999 |
| | xdogEpsilon | float | 0.08 | −2–2 |
| | xdogPhi | float | 20 | 0.1–500 |
| | adaptiveRadius | int | 15 | 1–256 |
| | adaptiveC | float | 0.02 | −1–1 |
| | useSauvola | bool | true | |
| | logSigma | float | 1.4 | 0.05–16 |
| | logSlope | float | 0.02 | 0–1 |
| | modelId | string | "" | trimmed |
| edge.flow | tensorSigma | float | 2 | 0.05–16 |
| | etfIterations | int | 3 | 0–16 |
| | etfRadius | int | 5 | 1–32 |
| | sigmaC | float | 1 | 0.05–16 |
| | sigmaM | float | 3 | 0.05–32 |
| | tau | float | 0.99 | 0–0.999 |
| | fdogIterations | int | 3 | 1–16 |
| cleanup | minBlobArea | int | 24 | 0–67,108,864 |
| | removeIsolated | bool | true | |
| | closeRadius, openRadius | int | 1, 0 | 0–64 |
| | bridgeGaps | bool | true | |
| | maxGap | int | 12 | 0–1024 |
| | maxBridgeAngle | float | 60 | 0–180 |
| | skeletonize | bool | true | |
| | thinning | ZHANG_SUEN, GUO_HALL | ZHANG_SUEN | |
| | pruneSpurs | int | 4 | 0–256 |
| | fillHolesUpTo | int | 0 | 0–67,108,864 |
| | keepLargest | int | 0 | 0–65,536 |
| | removeBorderTouching | bool | false | |
| output | vectorMode | CENTERLINE, OUTLINE | CENTERLINE | |
| | simplify | float | 1 | 0–64 |
| | fitError | float | 1.6 | 0.01–64 |
| | corner | float | 100 | 0–180 |
| | smoothIterations | int | 1 | 0–8 |
| | strokeWidth | float | 1.6 | 0.01–64 |
| | modulateWidth | bool | false | |
| | widthScale | float | 1 | 0.01–16 |
| | minPathLength | float | 3 | 0–8192 |
| | strokeColor | ARGB | 0xFF000000 | 32-bit; the web stores it unsigned, Kotlin as `Int` |
| | background | ARGB or null | null | |
| | fillClosed | bool | false | |
| auto | mode | OFF, SUGGEST, APPLY | SUGGEST | |
| | subjectId | string | "" | trimmed |
| | handTuned | knob names | empty | trimmed, de-duplicated |
| | minConfidence | float | 0.55 | 0.05–1 |
| | allowMatte, allowCrop | bool | true | |
| — | styleId | string | clean-line | blank means clean-line |

The constants are the same on both sides. The web exports them from `params.ts` and Kotlin keeps them
in `Limits` and its companions:
MIN_WORKING_EDGE 256, MAX_WORKING_EDGE 8192, MIN_SIGMA 0.05, MAX_SIGMA 32, MAX_RADIUS 256,
MAX_AREA 67,108,864, MAX_ANGLE 180, MAX_LENGTH 8192, DEFAULT_STYLE_ID `clean-line`, XDOG epsilon
0.08 (`XDOG_EPSILON_DEFAULT` on the web, `Limits.XDOG_EPSILON` in Kotlin), AUTO_THRESHOLD −1
(`EdgeParams.AUTO_THRESHOLD` in Kotlin), DEFAULT_AUTO_MODE SUGGEST (the `AutoParams` default in
Kotlin). The six hand-tuned knobs are edge sensitivity, stroke width, simplify, corner threshold,
minimum path length and minimum blob area (`Knobs`; `KNOB_NAMES` on the web, `Knobs.ALL` in Kotlin).

## Styles

There are 20 styles in five groups. A style is a whole parameter tree: the defaults plus its own
overrides.

| Group | Styles |
|---|---|
| Line art | clean-line, continuous-line, single-stroke, minimal |
| Drawing | pencil-sketch, tattoo-outline, comic, calligraphy |
| Technical | technical-drawing, blueprint, architectural |
| Print & relief | mandala, woodcut, engraving |
| Making | stencil, silhouette, colouring-book, embroidery, laser-cut, craft-pattern |

Every value of every style is in `trace-engine/presets.golden.json`.

## Subjects

There are 12 subjects (materials). A subject sets fixed values on top of whatever is already chosen.
Choosing a subject twice is the same as choosing it once. It never changes what the style is: the edge
engine, the vector mode, the fill, the style id and the auto block stay as they were. Four subjects ask
for the subject matte when no background mode is set yet: pottery, jewellery, sculpture and metalwork.

| id | Name |
|---|---|
| painting | Painting |
| pottery | Pottery & ceramics |
| textile | Textile & weaving |
| jewellery | Jewellery & filigree |
| sculpture | Sculpture |
| architecture | Architecture |
| logo | Logo & flat graphic |
| sketch | Sketch & drawing |
| photo | Photograph (the default subject) |
| wood-carving | Wood carving |
| stone-carving | Stone carving |
| metalwork | Metalwork |

Auto-detection suggests a subject: sketch for line art, logo for a flat graphic, stone-carving for a
grey textured surface, textile for a colourful one, pottery for a smooth object and photo for anything
else. Its note lists everything it changed, including the contrast limit, perspective correction,
centreline thinning and any flow-field setting. Neither engine knows the retired id `carving`. The
Android adapter refuses it and names Wood carving and Stone carving. The design workshop's DECORATIVE
category starts on wood-carving.

## One spec as data

`trace-engine/spec.json` is the only place that says what a parameter, a limit, a style or a subject
is. Everything that lists them is generated from it by `python scripts/tools/trace_engine_spec.py`
(Python standard library only):

| Output | Holds |
|---|---|
| `frontend/lib/trace/engine/spec.generated.ts` | the enums, `Limits`, the constants, the knob names, every field with its default, range and label, the 20 styles, the 12 subjects and the suggestion rules |
| `android/core-pipeline/src/main/java/com/offlinetracer/pipeline/SpecGenerated.kt` | the same, plus the seven parameter data classes with their defaults and `sanitized()` |
| `trace-engine/presets.golden.json` | the golden both test suites check, now computed from the spec instead of from the web engine |

The generated files carry no header, because the code carries no comments. Their provenance is this
section. `python scripts/tools/trace_engine_spec.py --check` fails when any of the three is stale, and the
"Docs check" job in `checks.yml` runs it.

What the spec holds:

- `enums`: each enum's values, each with the label the settings screens show and whether it can be chosen
  (`MODEL` and `SUBJECT` cannot).
- `limits` and `constants`: the shared numeric limits, the automatic-threshold marker and the default
  auto mode. A float written `32.0` is a float in Kotlin and `32` an integer.
- `knobs`: the six hand-tuned knob names. The code that restores them stays hand-written.
- `fields`: one row per parameter. Engine facts are `key`, `type`, `default`, `min`, `max`. Settings-screen
  facts are `control` (slider, toggle, choice or none), `label`, `help`, `uiGroup`, `tier` (primary,
  advanced or export), `uiMin`, `uiMax`, `step` and `scale`. A slider's `uiMin` and `uiMax` may be
  narrower than the engine's range, never wider. `autoBelow` marks a threshold where a negative value
  means automatic. A field with `control` none says why in `hiddenReason`.
- `uiGroups`, `styleGroups`, `styles` and `subjects`. A style or subject lists only the values it
  overrides, by dotted key. The generator rejects an unknown key, a value outside its range and an
  unknown enum value.
- `suggestions`: which subject auto-detection picks for each kind of source, and the colour-spread
  threshold that separates grey from coloured texture.
- `stages`: left empty. Lane A1c fills it and the generator already emits it as `STAGE_IDS` in the
  TypeScript and `Spec.STAGE_IDS` in the Kotlin.

### What both settings screens show

Both screens are built from the spec's surfaced fields, so they list the same 69 settings with the same
labels, hints, groups and slider ranges, and offer the same choices. The web builds its table in
`traceParamTable.ts`; Android builds its controls in `DwSketchTraceParams.kt`. The groups are Source,
Sharpening, Edges, Cleanup, Output, Export and Auto-detect.

Four fields are not on either screen, each with its reason in the spec: `edge.modelId`,
`output.strokeColor`, `auto.subjectId` and `auto.handTuned`. The style sets the stroke colour and there
is no free colour control yet.

Presentation that stays per platform, on purpose:

- `output.strokeWidth` is a primary control on the web and an advanced one on Android (`androidTier`),
  because Android's panel leads with the controls that change the trace.
- The trace resolution is a slider on the web and three stops (Fast, Standard, Detailed) on Android, each
  inside the spec's slider range.
- Slider `scale` (linear, square, log) is used by Android's thumb mapping and ignored by the web.
- The sentences saying why a setting is inactive, and the handset notes, are written in each client.

### How to change a parameter, style or material

1. Edit `trace-engine/spec.json`. A new parameter needs a row in `fields`, in the position it should have
   in the data class, and the engine code that reads it. A new style or subject needs only a row in
   `styles` or `subjects`; a new subject is also an id the suggestion rules may name.
2. Run `python scripts/tools/trace_engine_spec.py`. It validates the spec, then rewrites the three
   outputs.
3. Run `python scripts/tools/trace_engine_manifest.py`, recapture the parity records with
   `TRACE_PARITY_CAPTURE=1 npx playwright test e2e/trace-parity-unit.spec.ts` in `frontend`, and commit the
   spec and all outputs together.

Never edit a generated file by hand; the next run overwrites it and `--check` fails until it matches.

## How the two copies are held together

- `trace-engine/presets.golden.json` is generated from `trace-engine/spec.json`. It holds the enums, constants,
  knobs, defaults, every parameter clamped low and high (so every range is pinned), all 20 styles in
  full, and all 12 subjects applied both to the defaults and to `pencil-sketch`.
  `frontend/e2e/trace-engine-presets-unit.spec.ts` checks that the web still produces it, and
  `android/core-pipeline/src/test/java/com/offlinetracer/pipeline/PresetsGoldenTest.kt` checks the Kotlin against it. Kotlin floats
  are compared with a relative tolerance of 1e-5.
- To regenerate it after a deliberate change, edit the spec and run the generator. The web spec still
  checks that the web engine produces exactly what the golden holds.
- The pixel-level parity harness (`frontend/e2e/trace-parity-unit.spec.ts` with the reference records
  in `frontend/e2e/fixtures/trace-parity/`) is unchanged, apart from the manifest it fingerprints.

## Manifest

The two vendoring manifests, UPSTREAM-MANIFEST.txt beside the web engine and
UPSTREAM-MANIFEST-KOTLIN.txt under android, are replaced by one: `trace-engine/MANIFEST.txt`. It holds the
SHA-256 of every engine file in both languages and of the golden. Line endings are normalised to LF
before hashing, so a Windows checkout and CI agree. Write it with
`python scripts/tools/trace_engine_manifest.py` and verify it with `--check`. Its own SHA-256 is the
`engineManifestSha256` that every parity record carries. Recapture the records after an engine change
with `TRACE_PARITY_CAPTURE=1 npx playwright test e2e/trace-parity-unit.spec.ts`.

## Reconciliation decisions (2026-12-11)

There were four copies: web and Kotlin in each portal.

1. **Web, designer-portal vs documentation-portal.** No behaviour differed. Ten user-facing sentences
   differed: two style descriptions, one pipeline note and seven client-wrapper messages. The engine
   keeps designer-portal's wording, which uses plain words ("stroke ends joined" where the other copy
   says "endpoint bridging"). Each portal's tests pin its own client-wrapper wording, so the
   documentation-portal adopts it when the engine is shared.
2. **Kotlin, designer-portal vs documentation-portal.** The copies differed only in line endings, plus
   `-Xjdk-release=17` in designer-portal's four `build.gradle.kts`. That flag is kept, because it pins
   the JDK API surface to the target the modules declare.
3. **Parameters.** The two languages already agreed on every name, type, default, range and constant.
   Kotlin's `Limits` is now public, as the web's is, and the web now exports `XDOG_EPSILON_DEFAULT`.
4. **The subject model.** The web's model is kept: each subject sets fixed values, so choosing one
   twice is the same as once. Kotlin's subjects scaled the current values instead, so a second tap
   moved them again, and the Android picker had to warn that "tapping again compounds".
5. **The subject list** is the union of both: Kotlin's wood carving, stone carving and metalwork, and
   no combined "Wood & stone carving". The values for the three came from the Kotlin adjustments
   applied to the defaults and rounded, and wood and stone keep the web carving's anisotropic diffusion
   against grain and tool marks. The nine shared subjects take the web's names, hints and values.
6. **A subject never changes what the style is.** On the web, choosing a subject could switch the edge
   engine and the vector mode, for example Logo turning a centreline style into filled outlines. Kotlin
   tested that a subject never does, and so did the web's own auto-detection and the Android adapter.
   The engine, vector mode and fill are removed from the subject tables, and both test suites check it.
7. **Styles.** The web's groups, names, descriptions and values are kept, because they are the newer
   engine's and the portal shows them. Kotlin's groups (Drawing, Print & relief, Fabrication,
   Education) are gone. Kotlin's `Styles.kt` and the subject tables were generated from the web's
   presets, so the two can't differ by a slip of transcription.
8. **Auto-detection.** A grey textured surface suggests stone carving, as Kotlin did. The change note
   is the union of both lists. `Subjects.byId` trims its argument in both copies, and the web gains
   `defaultSubject()` (photo) to match Kotlin's `Subjects.default()`.
9. **Kept platform-specific on purpose.** Kotlin has `Batch`, `Preview`, `TilingPlan`, `Tiling`,
   `Accel` and `Parallel` for the handset's memory and cores, and separate BMP and TIFF encoders. The
   web has the worker protocol and `exportFormats.ts`. Neither adds a parameter or changes a result.

## Still open

- **Stage order.** The web separates the background and crops before greyscale, denoise and contrast.
  Kotlin does those three first, then matte and crop. The order changes the numbers, so it needs the
  conformance suite and its tolerances before one order is chosen. This is lane A1c's work.
- **Double-precision accumulation.** Kotlin holds parameters as `Float`, and the web computes in doubles.
  Measure with the conformance fixtures which Kotlin sums need to accumulate in `Double`. Don't change them by guesswork.
- **The documentation-portal** still runs its own copies. Lane B1 shares this engine with it.

## How this document is kept true

- Two tests check the parameter table, the constants, the style groups and the subject list: the web
  spec checks them against `trace-engine/presets.golden.json`, and `PresetsGoldenTest` checks the
  Kotlin against the same file. A change to either engine that isn't made to both fails one of them.
- `python scripts/tools/trace_engine_manifest.py --check` fails when an engine file changes and the
  manifest isn't rewritten. The parity records then name a different engine, and the parity spec
  fails until they are recaptured.
- A change of behaviour comes with a new entry under "Reconciliation decisions" or "Still open", in
  the same commit.
