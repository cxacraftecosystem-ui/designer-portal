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

Both copies run the same 19 stages in the same order, under the same ids and labels. `stageIds()` on
the web and `Stages.ALL` in Kotlin both list them, and so do the progress tables
(`traceStages.ts` beside each portal's web trace panel, `DW_TRACE_STAGES` in designer-portal's Android app and `TraceStages.kt` in documentation-portal's).

| # | id | What it does | Output |
|---|---|---|---|
| 1 | orient | profile the source for auto-detection; orientation is already applied at decode | colour image |
| 2 | perspective | find the page outline and rectify it at full resolution | colour image |
| 3 | downscale | fit the long edge to `workingLongEdge` | colour image |
| 4 | matte | separate the background on colour and composite it onto white | colour image |
| 5 | crop | crop to the detected subject when auto-detection applies | colour image |
| 6 | grayscale | luminance, inverted when asked | grey |
| 7 | denoise | bilateral, median or anisotropic diffusion | grey |
| 8 | contrast | Trace smoothing (line modes), then CLAHE, brightness and contrast, gamma, unsharp mask | grey |
| 9 | edge | the edge engine's response, or its mask for Canny, adaptive and LoG | grey or mask |
| 10 | binarise | the ink threshold from the sensitivity | mask |
| 11 | morphology | close, open, fill small holes | mask |
| 12 | blobs | drop small blobs, isolated pixels, border-touching shapes, keep the largest | mask |
| 13 | skeleton | thin to centrelines (centreline mode) | mask |
| 14 | prune | remove spurs (centreline mode) | mask |
| 15 | bridge | join facing stroke ends; in outline mode, close region outlines | mask |
| 16 | distance | distance transform of the blob stage's mask, when widths are modulated | grey or nothing |
| 17 | vectorise | trace, simplify and fit paths; width-modulated strokes become filled ribbons | shapes |
| 18 | style | the user's colour and stroke on every shape | shapes |
| 19 | assemble | scale and offset into the source frame | document |

Kotlin may tile the grayscale, denoise and morphology stages on large frames (`Tiling`, `TilingPlan`);
the tiles overlap by each filter's support, so the result is the whole-frame result. The web never
tiles.

### Why this order

Before 2026-12-11 the web separated the background and cropped before greyscale, denoise and
contrast, and Kotlin did those three first and matted the contrast-enhanced grey. The web also
rectified perspective after downscaling, and Kotlin bridged gaps before thinning.

- **Matte and crop before greyscale.** Matting needs colour: a subject and backdrop of equal
  luminance are only separable by hue. Matting first also means denoise, CLAHE and the automatic
  thresholds see only the subject. Measured on the two conformance fixtures with a matte, with the
  same engine and only the order changed, against the generator's ground truth (edge F-score, 2 px):

  | Fixture | Matte first (P / R / F) | Matte after contrast (P / R / F) |
  |---|---|---|
  | flat-motif-matte (border flood) | 0.520 / 0.994 / **0.683** | 0.496 / 0.994 / 0.662 |
  | object-on-backdrop (subject matte) | 0.764 / 1.000 / **0.866** | 0.754 / 1.000 / 0.860 |

  Matte first wins on both: recall is the same and precision is higher, because CLAHE no longer
  turns backdrop texture into edges.
- **Perspective before downscale** (Kotlin's order). The page is rectified from the full-resolution
  photograph, not from a downscaled copy, and the document's frame is the rectified page.
- **Bridge after prune** (the web's order). Gaps are joined on the final skeleton, so a bridge is
  never thinned away again.
- **Finer stages.** The web reported 12 stages and Kotlin 19. The finer list is kept, because each
  stage's output is a checkpoint the conformance suite compares, and a continuous stage (edge) is
  separate from the discrete decision that follows it (binarise).

### One behaviour per stage

The stages also had different contents. Kotlin now does what the web does, so the web's
expectations hold for both: bilateral strength maps to sigma 1 + 3s and range 0.05 + 0.25s, anisotropic
diffusion runs max(1, round(14s)) steps with kappa 0.12, brightness and contrast come before gamma,
automatic Canny uses max(0.02, 0.66s), Sauvola's k is 0.5 − 0.6s clamped to 0.02–0.5, XDoG and FDoG
binarise at 0.5 + 0.6(s − 0.5) instead of Otsu with hysteresis, small blobs go before isolated pixels,
the distance transform reads the blob stage's mask, paths shorter than the minimum are judged on the
traced polyline before fitting, stroke widths read the nearest distance pixel, and the style stage
fills exactly the shapes the vectoriser filled. The notes each copy writes still differ in wording.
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
| output | vectorMode | CENTERLINE, OUTLINE, COLOUR_REGIONS | CENTERLINE | |
| | colourCount | AUTO, K2 … K16 | AUTO | |
| | simplify | float | 1 | 0–64 |
| | fitError | float | 1.6 | 0.01–64 |
| | corner | float | 135 | 0–180 |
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
is no free colour control yet (2026-12-12).

The edge engine choice gains one option the spec alone does not list (2026-12-12): "Learned edges"
appears on both screens only when `/api/model-artifacts` offers TEED and its runtime with their pinned
digests and the device passes the gate. Until the files are stored the screens show a one-tap download
with its size and progress; afterwards the choice sets `edge.engine` to `MODEL` and `edge.modelId` to
the TEED id. With the switch off nothing about it appears (see "Learned models in the engine and the
apps").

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
   `TRACE_PARITY_CAPTURE=1 npx playwright test e2e/trace-parity-unit.spec.ts` in designer-portal's `frontend`, and commit the
   spec and all outputs together.
4. Run `python scripts/sync_trace_engine.py --to <documentation-portal checkout>` and commit the copy
   there too (see [Shared by both portals](#shared-by-both-portals)).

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
- The conformance suite (below) replays 17 generated fixtures and 14 subject-preset cases through
  both engines, stage by stage, under one tolerance contract.
- designer-portal's pixel-level parity harness (`e2e/trace-parity-unit.spec.ts` with the reference records
  in `e2e/fixtures/trace-parity/`, both under its `frontend`) is unchanged, apart from the manifest it fingerprints.

## The conformance suite

`trace-engine/conformance/` holds a contract both engines must meet.

- **Inputs.** `generate_inputs.py` (Python standard library only) draws 17 fixtures: a line drawing
  clean, with Gaussian noise at sigma 5, 10 and 20 and with 3% salt and pepper; one-pixel strokes;
  flat-colour shapes, on their own and on a card on green cloth; a pot on a graded backdrop; a sketch
  on wood grain; a sketch on a paper gradient; 8x8 DCT blocking; a vignette with side shading; a 12x9
  cross; a 4200x240 frieze that makes Kotlin tile; a sketch with dust and a border frame through every
  cleanup filter; and a page photographed at an angle. Each fixture also gets a ground-truth ink mask
  for benchmarks. `fixtures.json` names each fixture's style, overrides and the SHA-256 of its pixels,
  and `--check` regenerates everything in memory and compares.
- **Subject cases.** A fixture may name a subject preset, which is applied to its style before its
  overrides. 11 cases trace existing inputs with a preset and 3 trace benchmark images, chosen on
  2026-12-11 to cover the parameter paths that only the presets reach (below).
- **Expectations.** `expected/<id>.json` is written from the web engine. It summarises every stage:
  dimensions, mean, standard deviation and seven quantiles for colour (luminance) and grey stages;
  ink count, 8-connected components and a hash of every mask; path count, node count, total length and
  bounding box for shapes and the document. It also holds the document rasterised at its own size, so
  the runners can compare an IoU (both rasters dilated by one pixel).
- **The tolerance contract**, `TOLERANCES.json`. Dimensions, ink counts, component counts, mask
  hashes, path counts and node counts must match exactly. Means within 1e-5, standard deviations
  within 2e-5, quantiles within 5e-5, path lengths within 1e-3 + 1e-5 of the length, bounding boxes
  within 1e-3 px, and the rasters' IoU at least 0.999. The largest measured drift on 2026-12-11 was
  5.1e-6 (a CLAHE quantile), 2.1e-6 (an edge standard deviation) and none at all in geometry.
- **Notes.** Each expectation also holds the notes the web engine wrote, and both runners require the
  same notes word for word, the "Auto-detection" notes included.
- **Classifier.** Each expectation holds the auto-detection result: the class, the confidence rounded
  to 0.001 and the subject it suggests. Both runners require all three exactly.
- **Outline.** Each expectation holds the constant-width outline (`outlineStroke`) of every stroked
  shape in the document, drawn with the shape's own width, cap, join and miter limit, as the PNG
  rasteriser draws it. Path and node counts must match exactly; lengths and bounding boxes are held
  to the same tolerances as the document.
- **Known drift.** `knownDrift` names a fixture and the first stage where the engines are known to
  differ, with the reason. The Kotlin runner compares that fixture up to the stage and fails if the
  drift has gone, so a fixed entry must be removed. `trace_engine_pairing.py --base` fails a pull
  request that adds an entry. The list is empty: both entries were cleared on 2026-12-11 (below).
- **Runners.** `frontend/e2e/trace-conformance-unit.spec.ts` (in `npm run test:unit`) and
  `android/core-pipeline/src/test/java/com/offlinetracer/pipeline/ConformanceTest.kt` (in
  `:core-pipeline:test`) each replay every fixture through their engine's `run`, with a stage
  observer, summarise each stage the same way and compare against the expectations under the
  contract. The Kotlin runner prints the largest deviation per field.

## Clearing the known drift (2026-12-11)

**The width-modulated ribbon (`jpeg-blocking`, from `vectorise`).** The two languages built the
ribbon with different algorithms. The web flattened every curve and offset the flattened points;
Kotlin offset the anchors only and joined them with miters, so node counts and outlines differed.
Kotlin now runs the web's algorithm (`StrokeStyle.variableWidthOutline`, computed in `Double`), and
three defects in it are fixed in both languages:

- The widths belong to the anchors, but the web spread them evenly over the flattened points, so a
  long curve next to a short line took its neighbour's width. Each flattened point now takes the
  width of its own place between two anchors.
- A closed stroke was outlined as an open one: the closing stretch was dropped and round caps were
  drawn at the seam. A closed stroke is now a ring with a hole, with no caps.
- At a corner the offset was the half width along the bisector, which pinched the ribbon to
  `cos(angle / 2)` of its width. The offset is now scaled by `1 / cos(angle / 2)`, up to twice the
  half width.

**The page detector (`perspective-page`, from `perspective`).** The two languages ran different
detectors: the web took the convex hull of every strong gradient on a 256 px proxy and dropped hull
corners until four were left; Kotlin ran Canny at full size, kept the largest edge component and
simplified its hull. Both cut the page's corners, so both pages came out short (the true page is
261x194). Both languages now run one detector (`Geometry.detectDocumentQuad`):

1. the proxy, gradient threshold, hull and four-corner reduction from the web, which is far cheaper
   on a 12 MP handset photo than a full-size Canny;
2. each side refitted as a line through the gradient pixels within 8 proxy px of it, weighted by
   gradient strength and leaving out the 15% nearest each corner, and the corners placed where the
   lines meet (a corner moves at most 16 proxy px; otherwise the hull corner stays);
3. corners mapped back to the photo through pixel centres, `(p + 0.5) * scale - 0.5`, where the web
   had multiplied by the scale and shifted every corner by up to half a proxy pixel times the scale;
4. Kotlin's corner order, by angle around the centre from the corner nearest the origin, which never
   names one corner twice on a rotated page. The web's sum and difference rule could.

The web's `warpPerspective` also sampled half a pixel off: it mapped pixel centres through a
homography built on pixel indices. It now maps indices, as Kotlin did. Both engines now rectify
`perspective-page` to 261x194, the true page.

**Notes.** Each event now writes one sentence in both languages. The web's wording was kept, except
where Kotlin said more: an empty drawing says whether no ink survived cleanup or no path was long
enough, and a learned edge model that is missing, not ready, failing or the wrong size says which.
Kotlin now also says which model drew the edges. Three Kotlin-only notes are gone: the tiling note
(tiling is internal and changes no result), the skeleton note in outline mode (the settings screen
already says it), and a note about an engine swap that cannot happen.

## One classifier and one stroke outline (2026-12-11)

Three differences were left after the drift was cleared. None remains.

**Auto-detection.** `classify.ts` and `Classify.kt` computed different features from the same photo:
Canny at sigma 1.0 on the web and 1.2 in Kotlin, orientation from blurred Scharr gradients on the web
and from unblurred gradients above half the mean magnitude in Kotlin, the Otsu class means exactly on
the web and from a 256-bin histogram in Kotlin, and a flat-graphic rule that needed low saturation on
the web but not "not high texture" in Kotlin. The class scores and the confidence formula were already
the same. Over the 17 fixtures the two gave the same class every time and were right 9 times out of
17, but Kotlin was more confident when both were wrong (uneven-light 73% against 41%, gradient-sketch
69% against 60%). With the default 55% floor, Kotlin would apply a wrong subject on three fixtures
and the web on two. Both now run one profile:

- Features, from a 512 px proxy: Otsu separability; the means of the two Otsu classes, computed
  exactly; the share of pixels Canny marks at sigma 1.0; the orientation entropy of Scharr gradients
  after a Gaussian blur at sigma 1.0, weighted by magnitude in 36 bins; the standard deviation of HSV
  saturation; the 4-bit palette size and the share of its four largest bins; the border ring's
  uniformity and the share of pixels unlike it; the stroke-width consistency from the distance
  transform; and the share of pixels whose 7x7 standard deviation exceeds 0.06. The blur and the
  gradients for the entropy are computed inside the classifier, in double precision, so the two
  languages cannot differ through their image libraries.
- Flags: line art needs separability above 0.75, a dark class below 0.35, a light class above 0.65
  and stroke consistency of at least 0.6. High texture is an edge share above 0.18. A flat graphic is
  neither of those, with orientation entropy below 0.72 and at most 16 colours. The web's saturation
  cap is gone: it refused a colourful logo, and saturation already chooses between the stone and
  textile subjects.
- Scores and decision: unchanged. Each class is a weighted sum of ramps over the features, the flags
  set floors (line art 0.9, texture and flat graphic 0.75) and the highest score wins, photograph
  winning a tie.
- Confidence: 0.55 x the winning score + 0.45 x (winning - runner-up) / winning, published as a
  32-bit float in both languages, so a whole-percent note and the minimum-confidence test see the
  same number. Kotlin's percentages are rounded in double, as the web's are.
- The suggested style is a style id from the spec (single-stroke, stencil, minimal, silhouette or
  clean-line). Kotlin used to answer with a sentence naming presets that no longer exist, so the
  Android runtime now passes the id on as the web does.

The thresholds, the proxy size, the sigmas, the ring constants and the suggested styles are the
`classifier` section of `trace-engine/spec.json`. The generator writes them to `CLASSIFIER` in
`spec.generated.ts` and to `ClassifierSpec.kt` in core-imaging, which `Classify.kt` reads; core-imaging
cannot see the pipeline's `SpecGenerated.kt`. The score weights stay in code, identical in both
languages, and the classifier records in the conformance expectations hold them in place.

**`outlineStroke`.** The web closed a ring with butt caps and no join where it closed, stepped arcs
every 0.3 rad and rejoined the two sides into one polygon. Kotlin built a ring with a join at every
corner, the seam included, stepped arcs by the flattening tolerance and used the half-angle miter
test. Kotlin's algorithm is kept in both languages and computed in double precision, with two
details from the web: a single point with a square cap draws a square, and the outline keeps the
path's id. The web rasteriser also draws width-modulated paths with `variableWidthOutline`, as the
Kotlin rasteriser did.

**`taper`** was called by nothing in either language and is deleted from both.

## Double-precision accumulation

Measured, not guessed. With a zero tolerance, the first conformance run showed float drift of
3.0e-7 starting at the denoise stage of every fixture, growing to 5.8e-6 after CLAHE, and one XDoG
pixel on `texture-wood` that binarised differently. Kotlin's bilateral filter rounded the
range-table index and summed the weights and values in `Float`, and the web does all three in
double precision. The bilateral filter now does the same in Kotlin (`Denoise.bilateral`), and the
bilateral sigmas are computed in double. Denoise drift fell to 1.7e-9 and the XDoG pixel agrees. The
separable convolution and Canny followed later (see "Automatic Canny on clean photos"). The remaining drift (CLAHE, up to 5.1e-6) is well inside the contract and
changes no discrete decision on any fixture.

## Clearing the preset drift (2026-12-11)

The benchmark found 28 of its 312 runs where the two engines gave different node or path counts,
almost all under the jewellery, metalwork and architecture subject presets, which no conformance
fixture used. Each run was replayed as a conformance case, so the first stage that differed showed
where to look. There were six causes. In each, the language with the weaker behaviour moved.

- **A loop through a junction (architecture, 4 runs).** When the skeleton walk left a junction and
  came back to it, the web kept the junction twice, at both ends of the closed loop. Kotlin kept it
  once, as every other closed loop does. Under architecture's simplify 2 with no smoothing, a
  three-pixel loop collapsed to nothing on the web and to a short stub in Kotlin. The web's
  `skeletonTrace.trace` now drops the repeated point.
- **The contrast stage (metalwork 9, jewellery 11, wood and stone carving).** Five differences, each
  small, all fed CLAHE's 256 bins, where one pixel moving bin changes a whole tile:
  - Kotlin's `Px.toByte255` multiplied by 255 in `Float`, which rounds some values to exactly half a
    level. It now multiplies in `Double`, as the web does.
  - Kotlin interpolated the CLAHE tiles in `Float`. It now uses `Double`.
  - The web did not clamp the unsharp mask, so sharpened values ran below 0 and above 1. Both clamp
    to 0..1, as Kotlin did.
  - Brightness and contrast used two formulas. Both now stretch about mid-grey and then shift by the
    brightness, so brightness never scales with contrast, and both clamp contrast to 0.999.
  - Gamma, brightness, contrast, the unsharp amount and the CLAHE clip came from 64-bit numbers on
    the web and 32-bit ones in Kotlin. The web now rounds each to 32 bits first (`Math.fround`), as
    `convolve.ts` and `edgeDog.ts` already did, and both compute in `Double`.
- **The bilateral sigmas (pottery, sculpture).** The web derived them from the 64-bit denoise
  strength. It now rounds the strength to 32 bits first, and Kotlin builds the weight tables with
  `StrictMath.exp`, so both denoise outputs are now identical to the bit.
- **Background compositing (every preset that separates the subject).** The web blended each
  channel with the background. Kotlin composited with "over" in `Float`. Both now composite with
  "over" in `Double`, which also handles a source pixel that is not opaque.
- **Curve flattening (jewellery outlines).** Kotlin subdivided cubics in `Float`. It now subdivides in
  `Double`, and the web rounds each flattened point to 32 bits, so both flatten a path to identical
  points.
- **The speck filter's working set (jewellery).** When no blob was small enough to drop, the web
  returned the mask unchanged, so its working set left out the labelling scratch that had been
  used. The web now builds the filtered mask whenever the filter runs, as Kotlin does.

The rule this adds to the double-precision rule above: a parameter enters arithmetic as its 32-bit
value, the arithmetic runs in `Double`, and only the result is stored in 32 bits.

**Conformance now covers the presets.** A fixture can name a subject, which is applied to its style
before its overrides. `generate_inputs.py` adds two kinds of case:

- 11 fixture by subject cases on the existing inputs (`SUBJECT_CASES`, ids such as
  `texture-wood@metalwork`). They cover every parameter path above: no denoise with a 0.8 px stroke,
  brightness, gamma and unsharp masking, CLAHE clips of 2.4, 2.5 and 3, anisotropic diffusion with
  flow refinement, the subject matte, and simplify 2 without smoothing.
- 3 cases on benchmark images (`BENCH_CASES`, ids such as `bench-texture-poisson@architecture`),
  for the three causes that need a particular image: the loop through a junction, a pixel on a
  rounding edge under the subject matte, and anisotropic diffusion into the flow field.

Against the engines as they were, 8 of the 14 cases failed. The suite is now 31 cases, and both
engines meet every one.

**The benchmark compares the engines.** `TOLERANCES.json` has a `bench` block: nodes, paths and the
peak working set must match exactly, fidelity and stability within 0.001, PSNR within 1e-4 dB and
SSIM within 1e-5. SVG bytes were compared per engine only until 2026-12-12, because the two writers
formatted numbers differently; they now write the same bytes and are compared exactly. Three gates use it:

- Each runner compares every run with the other engine's run in the committed baseline: the web in
  Checks, Kotlin in the Android build.
- `update_baseline.py` refuses to write a baseline where the engines differ.
- `update_baseline.py --check`, run in Checks, fails when the committed baseline's engines differ.

All 312 runs now agree. The largest differences left are 8.3e-4 in fidelity (`motif-jpeg-70` under
the sketch preset), 3.9e-5 in stability and 1e-5 dB in PSNR, and SSIM agrees exactly.

## Adaptive noise removal and Clean photo (2026-12-11)

Two stages join the pipeline: `noise` after `downscale` and `deblock` before `denoise` (21 stages). Every threshold lives in the `noise` block of `trace-engine/spec.json`; the generator writes it to `NOISE` (TypeScript) and `NoiseSpec` (Kotlin).

- Noise estimate: Immerkaer's Laplacian-difference kernel on Y, Cb and Cr (BT.601, full range), skipping pixels whose Sobel magnitude on Y is above the 90th percentile; sigma = sqrt(pi/2) * sum|I*N| / (6 * count), in 0..255 units, computed in double over rolling rows. The trace runs it on the working-size frame and reports `TraceResult.noise` (sigmaY, sigmaCb, sigmaCr, blockiness, deblocked, mode, effectiveSigma) plus one note.
- Automatic strength: `preprocess.denoise` defaults to `AUTO`; `preprocess.denoiseStrength` is a multiplier m (0..2, default 1; preset values were doubled so their intent is kept). With s = m * sigmaY: s < 1.5 none; s < 6 bilateral (sigmaSpace 1 + s/4, sigmaRange 2.5s/255); s < 14 anisotropic (round(4 + s/2) iterations, kappa 2s/255); otherwise median radius 1 then bilateral with s capped at 14. A pinned mode does nothing below 1.5 and otherwise takes its parameters from s capped at 14; a pinned median is followed by the bilateral.
- JPEG deblocking (`preprocess.deblock`, default on): blockiness b = mean step across the 8-pixel grid / mean step inside blocks, on Y of the source frame. When b > 1.3 and the working frame still carries the source grid (no perspective, no resize), each grid pair (p, q) with |p - q| < 2.5 sigmaY + 4 becomes ((3p + q)/4, (p + 3q)/4), columns first, then rows, offset by the crop.
- Adaptive despeckle: with L the working long edge, minBlobArea becomes round(minBlobArea (L/1024)^2 (1 + max(0, s - 4)/8)); closeRadius and maxGap scale by L/1024. `appliedParams` keeps the nominal values. The Android preview no longer scales these three itself.

### cleanPhoto (the entry point lane P1c codes against)

TypeScript, `frontend/lib/trace/engine/cleanPhoto.ts`, also exported from `engine/index.ts`:

```ts
cleanPhoto(image: RgbaImage, options?: CleanPhotoOptions, cancel?: CancellationToken): CleanPhotoResult
CleanPhotoOptions { mode?: DenoiseMode (AUTO); strength?: number (1, 0..2); deblock?: boolean (true); evenLighting?: boolean (false, applied by a later lane) }
CleanPhotoResult { image: RgbaImage; report: CleanPhotoReport }
CleanPhotoReport { method: "CLEAN_PHOTO"; engineVersion; params: { mode, strength, deblock, evenLighting, appliedMode, effectiveSigma }; sigmaY_before; sigmaY_after; sigmaCb; sigmaCr; blockiness; deblocked; flattened; width; height }
CLEAN_PHOTO_JPEG_QUALITY = 92
```

The web client `frontend/lib/trace/cleanPhotoClient.ts` must be loaded with `await import()`; it runs the engine in the trace worker (one worker per call): `cleanPhotoFile(file: Blob, options?, signal?): Promise<{ blob (image/jpeg, q92), report, width, height }>` and `cleanPhotoPixels(image: TransferableImage, options?, signal?): Promise<{ image, report }>`. It refuses with `TraceRefusedError` (decode cap, or `noise.cleanBytesPerPixel` x pixels over the memory budget) and rejects with `TraceCancelledError` or `TraceUnavailableError`.

Kotlin, core-pipeline: `Pipeline.cleanPhoto(src: RgbaImage, options: CleanPhotoOptions = CleanPhotoOptions(), cancel: CancellationToken = CancellationToken()): CleanPhotoResult` (same as `CleanPhoto.run`), `CleanPhotoOptions(mode = DenoiseMode.AUTO, strength = 1f, deblock = true, evenLighting = false)`, `CleanPhotoResult(image, report)`, `CleanPhoto.JPEG_QUALITY = 92`. `CleanPhotoReport` is `@Serializable` and encodes to the same keys as the web report (`sigmaY_before`, `sigmaY_after` through `@SerialName`).

The photo is processed at full resolution in bands of `noise.cleanBandRows` rows with a halo of the filter support plus one, so the result equals the whole-frame filter. Only Y changes: each channel moves by 255 (Y' - Y), which keeps Cb and Cr.

### Automatic Canny on clean photos

Auto leaves a clean photo unfiltered, and the `thin-strokes` fixture then found 3707 edge pixels on the web and 3429 in Kotlin. Every buffer up to `contrast` was identical. The first one that differed was Canny's own Gaussian pre-blur: 14867 pixels were one ulp apart. Kotlin's `Convolve.separable` summed in `Float`, and the web's `gaussianKernel` used the 64-bit sigma and rounded each tap twice. On a clean photo the median gradient falls in the bottom histogram bin, so the automatic high threshold is about 2.8e-4. Non-maximum suppression then keeps ridges at the noise floor, where a one-ulp difference decides a tie. The old default bilateral filter had hidden this.

Every Canny step now follows the arithmetic rule in both languages:

- `gaussianKernel` is `gaussianKernelDouble` (sigma entered as 32 bits), rounded once, and the web's `gaussianBlur` compares the 32-bit sigma.
- `separable` sums in `Double`.
- The gradient magnitude is a square root in `Double`.
- Non-maximum suppression and `subpixelRidge` take the direction and both bilinear samples in `Double`, and skip only a zero gradient.
- The median (`Threshold.medianDouble`) and the automatic thresholds are computed in `Double`, and the sensitivity, `max(0.02, 0.66 x sensitivity)`, is passed on as a `Double`.

Every Canny buffer on `thin-strokes` is now bit-identical. The same blur also serves contrast, the DoG, flow and LoG edge engines, geometry, matting and thresholding, so the benchmark rechecked every preset. That run found one more instance of the same cause. On `motif-clean` under the pottery, sculpture, metalwork and jewellery subjects, one matte pixel differed, and PSNR moved by 1.4e-4 dB, against a tolerance of 1e-4. Kotlin's `boxBlur`, which feeds the guided filter, took the difference between the entering and leaving samples in `Float` before it added that difference to its `Double` sum. It now takes the difference in `Double`, and the matte is bit-identical.

### Curve corners on colour loops

After the Chaikin fix, the colour bench still differed on one run: `motif-gauss-10|colour` had 7772 nodes on the web and 7778 in Kotlin. A dump of every edge showed all 2530 fitter inputs were bit-identical, and only two fits differed: edges 1820 and 1909, 2 segments on the web and 3 and 4 in Kotlin. Both are open loops of five points whose first and last points coincide. In `detectCorners`, both arms of every interior point then reach the same point, so every cosine is exactly 1, and non-maximum suppression breaks the tie on the last ulp. The web normalised each arm with `Math.hypot` and took the dot product, which scored the three points 1+e, 1-e and 1. Kotlin divided the dot product by `la x lb` with `sqrt`, which scored them 1+e, 1+e and 1. So each engine picked a different set of corners. `Math.hypot` is not correctly rounded, and its last ulp can differ between JavaScript engines.

The shared vectoriser now follows the arithmetic rule throughout:

- `detectCorners` computes the cosine in both languages as `(ax bx + ay by) / (la lb)`, with `sqrt`. Kotlin subtracts the coordinates in `Double` there and in the arm search.
- Douglas-Peucker and collinear removal use one formula in both languages. A point splits or stays when `cross^2 > tol^2 len^2`. When the chord is shorter than 1e-6 (`len^2 < 1e-12`), the test is the squared distance from the anchor. Kotlin used to keep every such point, and it subtracted in `Float`.
- The web takes `fitError`, the corner threshold, the simplify epsilon, the collinear tolerance and `minPathLength` as their 32-bit values. Chaikin stores 32-bit points, as Kotlin does.
- In Kotlin, `fitPath`'s de-duplication and seam tangent subtract in `Double`.
- `polylineLength` and `VecPath.length` use `sqrt` in `Double` in both languages, never `hypot`.
- Kotlin's `smoothWidths` (variable-width strokes) and the Gaussian contour smoothing used to accumulate in `Float`. They now accumulate in `Double` and store the result in 32 bits.

All 2530 edges now fit identically, and all 320 benchmark runs then in the set agree. Two line runs moved, and no node or path count changed. On `texture-jpeg-30` under wood carving, the web's fidelity went from 0.502533 to 0.502705 and its stability from 0.931174 to 0.931042, which is exactly Kotlin's figures; its SVG grew by 3 bytes. On `texture-jpeg-30` under sketch, Kotlin's SVG shrank by 3 bytes. After the merge with colour noise removal and even lighting, the fix changes none of the 390 line runs in that baseline.

## Colour regions (2026-12-12)

`output.vectorMode` gains `COLOUR_REGIONS`: flat-colour vectorisation in which neighbouring regions share one border. `output.colourCount` (enum `ColourCount`: `AUTO`, `K2` … `K16`) sets the palette size. Every constant lives in the `colour` block of `trace-engine/spec.json`; the generator writes it to `COLOUR` (TypeScript) and `ColourSpec` (Kotlin, core-vector). The code is `colourRegions.ts` and `ColourRegions.kt`, written line for line alike.

- **Stages.** Colour mode adds no stage. The colour work reads the RGB image that `chroma` has cleaned; `flatten` changes only the grey image, so it does not touch the fills. In colour mode `downscale` caps the long edge at `colour.maxLongEdge` (1600), the grey stages run as before, `edge` to `distance` emit nothing (variant `off`), `vectorise` does all of the colour work (variant `colour`, `resources.workingSet.scratch.vectorise.colour` bytes per working pixel), `style` keeps each region's fill, and `assemble` places the regions in the source frame. `preview` is the mask of pixels beside a border.
- **Colour.** sRGB bytes go through a 256-entry linear table, the sRGB to XYZ matrix and CIELAB with the D65 white, all in double; L, a and b are snapped to a grid of 2^-20 (`colour.snapScale`) so that a one-ulp difference between `Math.cbrt` and `StrictMath.cbrt` cannot reach a decision. Kotlin uses `StrictMath` for every transcendental function. CIEDE2000 follows Sharma, Wu and Dalal (2005) and is snapped the same way; the unit tests check three of their published pairs.
- **Smoothing.** A joint bilateral filter on L, a and b: sigmaSpace 2, radius 4, sigmaRange 6 on the Lab distance, a range table of 16 entries per unit of squared distance up to 4 sigmaRange, weights and sums in double.
- **Palette.** k-means++ on every 4th pixel, seeded by `Xorshift32(colour.seed)`, the engine's one seeded generator (`random.ts`, core-imaging `Xorshift32.kt`; the noise tests use it too). The first centre is sample floor(u x n); each next one is the first sample whose running sum of squared distances exceeds u x total. Lloyd runs at most 12 iterations and stops when no centre moved more than 0.5. Auto starts at 12, then merges the closest pair by CIEDE2000 (first pair in scan order on a tie, weighted by member count) while it is below 6, and runs Lloyd again. A manual count runs Lloyd once. Nearest centre is Euclidean in Lab, the lower index on a tie.
- **Labels.** Each pixel takes its nearest centre. A 3x3 majority filter runs twice: a pixel keeps its label when it ties for the most votes, otherwise the lowest label with the most votes wins. Regions are 4-connected components numbered in raster order of their first pixel. Regions smaller than minRegionArea = round(24 (L/1024)^2), L the working long edge, are merged smallest area first (raster order within an area) into the neighbour with the smallest CIEDE2000 to their colour, then the larger neighbour, then the lower region number; neighbours of the same colour that the merge joins become one region, and merging repeats until none is smaller.
- **Planar map.** Borders are crack edges between pixel corners, with the outside of the image as a region of its own. A corner is a vertex where three or more cracks meet, or at an image corner, so a border edge is always straight. Edges are traced from the vertices in raster order, east, south, west, north; a closed border with no vertex starts at its first corner in raster order. Each edge is smoothed, simplified and fitted once with the engine's existing fitter (Chaikin, collinear removal, Douglas-Peucker, `fitPath`) and stored once with the regions on its left and right. A region's rings are its edges, forward where it lies on the left and reversed where it lies on the right, joined at each vertex by the sharpest left turn; the outer ring has negative shoelace area in image coordinates and comes first.
- **Output.** One path per region, filled with the centre's sRGB hex under even-odd: the region's rings are consecutive shapes sharing the path id `r<region>`, and `compoundRuns` joins them, so both SVG writers and the web export (the worker carries `runStart`) write one `<path>` per region. Regions are drawn largest enclosed area first, so a renderer that fills each ring on its own still paints the right picture. DXF splits a layer holding more than one fill into one layer per colour (`<LAYER>_<RRGGBB>`), each ring a closed polyline flattened at 0.25 px. PDF and EPS write the shapes as for the other modes.
- **Invariant.** `trace-colour-unit.spec.ts` and `ColourRegionsTest.kt` check on the three colour fixtures (`colour-hole`, `colour-junction`, `colour-photo`) that every internal edge is referenced exactly twice with opposite orientation and every border edge once, that each ring closes, that each region's rings enclose exactly its pixel count, and that a scanline fill of the crack rings covers every pixel exactly once, by its own region.
- **Bench.** The motif family is also traced in colour mode (`<image>|colour`, 10 runs per engine) against a truth label map (`set/motif.labels.z`, written by the conformance canvas). `regionIoU` is the mean over truth labels of the IoU with the fill colour that overlaps it most; `deltaE` is the mean CIEDE2000 between each painted pixel's fill and the clean image. Both rasterise the document at working size with the engine's own even-odd fill. Over the 10 runs, both engines give a mean region IoU of 0.8946, a mean fill difference of 3.924 (CIEDE2000), 191.8 nodes and 31.2 paths. Colour noise removal does most of that work. Before it joined, the 8 runs then in the set gave 0.8501, 3.927, 6148.9 nodes and 899.3 paths, and gauss-10 alone gave 7778 nodes against 319 now. The weakest run was `motif-light-gradient` (IoU 0.8414, fill difference 13.72) while even lighting flattened only the grey image; see "Quality tuning" for the Lab normalisation that followed.
- **Chaikin.** The first colour bench found one run whose node count differed (motif-gauss-10, 7772 against 7778). Kotlin's open-polyline Chaikin dropped the cut points next to each end, the web's keeps them; a dump of every edge showed the two point lists differ on every open edge. Kotlin now keeps both cuts and computes each one as a weighted sum in double, as the web does, on open and closed polylines alike. The two fits that still differed after this were a corner tie (see "Curve corners on colour loops").
- **Not yet.** The memory model is fitted per edge engine and has no colour-mode row. The memory sweep leaves the three colour fixtures out, because their colour scratch (88 bytes per working pixel) would raise every edge engine's fit from 40 or 56 to 93. Admission still predicts from the uncapped working edge. True-scale DXF (0.1 mm) waits for the true-scale lane. Each edge is fitted once by the 2.2 fitter (see "Curves, pen pressure and compact SVG").

## Colour noise removal and even lighting (2026-12-12)

Two more stages join the pipeline: `chroma` after `crop` and `flatten` after `denoise` (23 stages, engine 1.2.0). Their constants are in the `noise` block of `trace-engine/spec.json` (`chroma*` and `flatten*`). Both follow the arithmetic rule: parameters enter as 32-bit values, sums, filters and percentiles run in double, and only results are stored in 32 bits.

**Colour noise (`chroma`, `Chroma` in both languages).** It is skipped when sigmaCb and sigmaCr, measured by `noise`, are both below 2. Otherwise:

- Y, Cb and Cr (BT.601, full range, in 0..1 with Cb and Cr offset by 0.5) are box-averaged over 2x2 cells.
- Cb and Cr each go through the existing guided filter (`Matte.guidedFilter`), guided by the half-size Y, with r = max(2, round(max(sigmaCb, sigmaCr) / 2)) and eps = 0.05^2.
- They are upsampled bilinearly (centres at x/2 - 0.25) and recomposed with the original Y, rounded per channel. Brightness moves only by that rounding.
- The stage is tile-local. Its halo is 2r + 2 half-size cells, so 2(2r + 2) pixels, which is even, so a tile keeps the 2x2 grid of the whole frame. The Kotlin engine runs it through `TilingPlan.runRgba` above the tiling threshold. Clean photo runs it in bands of `cleanBandRows` with the same halo.

**Even lighting (`flatten`, `Flatten` in both languages).** The setting is `preprocess.evenLighting` ("Even out lighting", enum `LightingMode`: Auto, On, Off; default Auto).

- Off skips the stage.
- Otherwise the background B is estimated. Y is box-averaged over 4x4 cells. Then a separable van Herk/Gil-Werman closing (max, then min) with rb = max(4, round(shortSide / 4 / 40)) is applied, or an opening for light-on-dark content. A Gaussian blur with sigma rb/2 follows, and B is upsampled bilinearly, one row at a time and never stored at full size.
- Polarity: the image is light-on-dark when the median is nearer the 5th percentile of Y than the 95th, that is P50 - P5 < P95 - P50. The longer tail holds the minority, which is the content. A midpoint test against mid-grey called a vignetted page light-on-dark; the tail test reads every fixture correctly.
- Percentiles use a 4096-bin histogram over 0..256 and take the centre of the first bin whose running count reaches p x n.
- u = (P95(B) - P5(B)) / max(P95(B), 1). Auto flattens when u > 0.12; On always does.
- Output: Y' = clamp(Y / max(B, 8) x 235). For light-on-dark content the same formula runs on the inverse, Y' = 255 - clamp((255 - Y) / max(255 - B, 8) x 235), so the ground becomes 20 and the light strokes keep their contrast.
- The stage is global (`isTileLocal = false`), so `TilingPlan` never tiles it, and it runs on the whole working image.
- When it flattens, the run gets one note with u as a percentage.

**Clean photo.** `cleanPhoto` now runs colour noise removal (subject to the skip rule) before luma denoising, and flattens when `evenLighting` is true. Flattening multiplies each channel by the same factor as Y, which keeps the hue. `report.flattened` is true exactly when flattening ran. The signature is unchanged. The apps can tell the option is live from `CLEAN_PHOTO_CAPABILITIES = { evenLighting: true }`, exported by `engine/cleanPhoto.ts`, `engine/index.ts` and `cleanPhotoClient.ts`; the value lives in the dependency-free `engine/cleanPhotoCapabilities.ts`, so the client chunk stays small. In Kotlin it is `CleanPhoto.CAPABILITIES.evenLighting`. `noise.cleanBytesPerPixel` rises from 20 to 25: 4 for the colour-cleaned copy and 1 for the quarter-size background.

**Working set.** The `chroma` scratch is 14 bytes per working pixel: the three half-size planes, the guided filter's ten planes and one filtered plane, each a quarter of a pixel at 4 bytes. The `flatten` scratch is 1 byte per working pixel, for four quarter-size planes at a sixteenth of a pixel each. Its output is counted when it flattens. `crop` is now last read by `chroma`, and `denoise` by `flatten`.

**The flow engine had to agree to the bit.** Auto flattens the flat-colour motif: its large shapes are wider than the closing, so u is 0.65. Flattening leaves wide, nearly uniform regions, where the structure tensor and edge tangent flow decide ties at the noise floor. The first benchmark run then found 11 metrics that differed between the engines, all on `motif-*` under the logo subject (clean-line FDoG with no denoise and no CLAHE). `motif-clean` traced 2 paths on the web and 1 in Kotlin. The case is now `bench-motif-clean@logo` in conformance, and hashing every buffer found the cause in Kotlin's `EdgeFlow`:

- The gradient magnitude was a `Float` square root, normalised by a `Float` reciprocal of a maximum taken over rounded values. Both are now `Double`, with the maximum over the unrounded magnitudes, as on the web.
- The tangent came from a different eigenvector rule, the larger of two candidates. It now uses the web's rule: (b, lmin - a) when |b| > 1e-12, otherwise the axis.
- The flow refinement weighted neighbours with `exp(2m) / (exp(2m) + exp(2m0))` in `Float` and summed in `Float`. It now uses the web's `(1 + tanh(m - m0)) / 2` (`StrictMath.tanh`, the fdlibm function V8 also ports), sums in `Double`, and stops at a length of 1e-20.

Mathematically each pair is the same function. After the change, the tensor, the flow field and the FDoG output on that image are bit-identical. The web engine did not change, so its earlier benchmark numbers stand.

**Fixtures.** `motif-colour-noise` adds Cb/Cr-only noise (sigma 8) to the flat motif. `uneven-gradient` has dark lines under light falling to half across the page. `light-on-dark` has light lines on a dark ground that brightens to the right. `uneven-just-below` loses a tenth of the light, so u is under 0.12 and Auto leaves it alone; `trace-noise-unit` checks that u. The benchmark adds `chroma-10` (Cb/Cr noise, sigma 10) and `light-gradient` (light falling to half) to each family.

**Benchmark (390 runs, both engines agree on every one).** PSNR and SSIM are taken at `denoise`, before `flatten`, so even lighting moves only stability, fidelity and the vector counts. Means over the 312 runs that existed before, then the new variants:

| Family | PSNR out | SSIM out | Stability | Fidelity | Runs losing PSNR |
|---|---|---|---|---|---|
| lines, before | 35.056 | 0.9546 | 0.9130 | 0.8479 | 9 of 104 |
| lines, after | 35.053 | 0.9546 | 0.9092 | 0.8466 | 9 of 104 |
| motif, before | 39.366 | 0.9447 | 0.7473 | 0.5218 | 0 |
| motif, after | 39.362 | 0.9449 | 0.8297 | 0.5241 | 0 |
| texture, before | 36.431 | 0.9562 | 0.8546 | 0.4420 | 0 |
| texture, after | 36.429 | 0.9562 | 0.8585 | 0.4447 | 0 |
| lines-chroma-10 | 38.335 (in 36.087) | 0.9850 | 0.9562 | 0.8636 | 1 of 13 |
| motif-chroma-10 | 41.387 (in 41.050) | 0.9819 | 0.9205 | 0.6212 | 0 |
| texture-chroma-10 | 57.239 (in 57.239) | 0.9995 | 0.9624 | 0.4637 | 0 |
| lines-light-gradient | 11.063 | 0.9114 | 0.9505 | 0.8613 | 0 |
| motif-light-gradient | 14.999 | 0.9265 | 0.8906 | 0.5656 | 0 |
| texture-light-gradient | 16.410 | 0.9045 | 0.8638 | 0.4594 | 0 |

The 9 runs that lose PSNR are the same 9 as before, and each loses no more: lines-gauss-10 under metalwork goes from -3.765 to -3.754 dB, and the jpeg runs under sketch are unchanged. Lines stability fell by 0.0038 and lines fidelity by 0.0013, because colour noise removal now runs on the noisy line variants and moves the grey image by rounding. Single runs moved further where Auto flattens a motif. The largest drops are fidelity -0.18 on motif-gauss-10 under sculpture and stability -0.27 on motif-jpeg-50 under logo. That is the auto trigger at work on flat colour, which the tuning lane owns. The memory sweep's fit did not move (44 per proxy pixel; 40 or 56 per working pixel), so the memory model's constants stand.

## Quality tuning: noise, even lighting and the classifier (2026-12-12)

Engine 1.3.0. Every rule below is the same in both languages and every constant is in `trace-engine/spec.json`.

**Why runs lost PSNR.** Ten runs lost PSNR at denoise. Seven were the three subject presets that separate the subject and also denoise (metalwork, pottery, sculpture) on low-noise line art. Painting runs the same filter as metalwork (bilateral at 1.4 times the noise) and gains 5.7 dB on `lines-gauss-10`; metalwork lost 3.75 dB. The difference is the matte: it replaces the background with white before denoising, so the input already scores 41.6 dB and the only noise left sits on the strokes, while the plan still followed the noise measured on the whole frame. Smoothing 1 to 2 px antialiased strokes at that strength costs more than it removes. The other three were the sketch preset, whose pinned 3x3 median erased thin strokes at s = 2 to 5 (`lines-chroma-10` lost 6.7 dB). Doubling the preset multipliers was not the cause: with the multiplier capped at 1 the matte runs still lost 0.4 to 0.7 dB.

- **A pin never runs a heavier rung than the noise justifies.** With NONE < BILATERAL < ANISOTROPIC < MEDIAN, a pinned mode heavier than the Auto rung for s is replaced by the Auto rung (`Noise.plan`).
- **The matte re-measures.** When a matte replaced part of the frame, sigmaY is measured again on the matted frame and the luma plan is made from it. The trace notes it ("The matte left noise ... on what remains") and `noise.mode` and `noise.effectiveSigma` report the plan that ran.
- **Cleanup never shrinks below the preset.** The despeckle scale is max(1, L/1024): specks and noise-broken strokes are pixel-sized at any resolution, and below 1024 px the scaled values had switched speck removal, closing and bridging off (a 256 px image kept a sixteenth of the speck area).

**Even lighting: a smooth illumination surface.** Auto flattening fired on every flat-colour motif (u 0.63 to 0.67) and on half the wood textures (u 0.119 to 0.127 against 0.12, so the clean image was left alone and its noisy copies were flattened). Shapes wider than the closing window survive the closing and drag B. Illumination is smooth across the paper and shapes are not, so `Flatten` now fits a quadratic surface S to B on the quarter grid and keeps only the cells at paper level: the first fit uses every cell and keeps those on or above S (below S for light-on-dark), and 8 more fits keep the cells within 6 grey levels of S (`noise.flattenSurface*`). u is measured on S over the kept cells, and Auto also needs the surface to explain B there (R^2 at least 0.9), which keeps three flat regions that fill a frame from passing as a gradient. The divisor becomes max(B, S) (min for light-on-dark), so a shape darker than the paper keeps its own lightness. Measured u: motifs and textures 0.01 to 0.02, the light-gradient variants and the lighting fixtures 0.20 to 0.61, `uneven-just-below` 0.088.

**Colour regions under uneven light.** When flattening applies, `ColourRegions.evenLightness` normalises L in Lab before the bilateral and the palette, with the same surface: L' = L x L(235) / max(L(max(B, S)), L(8)), mirrored about 100 for light-on-dark; a and b are untouched. `motif-light-gradient` in colour goes from IoU 0.8414 and dE00 13.72 to 0.8797 and 5.93 (colour means over the 10 runs: IoU 0.8946 to 0.8984, dE00 3.924 to 3.145).

**The classifier reads the content, not the capture.** Before it measures anything, the 512 px proxy goes through the engine's own Auto steps: colour noise removal when it applies, luma noise removal at the measured noise, even lighting when the Auto trigger fires (each channel moved by the luma change), and inversion when the ground is darker than the content. Three scores changed, each for a reason that is not about one fixture: line art leaves most of the page bare (the line-art flag needs a subject coverage of at most 0.3, `classifier.lineArtMaxCoverage`, and the score fades from 0.25 to 0.45); a textured surface is low in bimodality, high in orientation entropy and busy in local contrast (the old score leaned on Canny edge density, which mostly measured noise); a flat graphic is bimodal rather than low in orientation entropy, which curved motifs never are; a smooth object is shaded, so its score fades as the palette gets flat. High texture now also needs bimodality at or below 0.75.

`trace-engine/bench/classifier.json` labels 60 inputs (the 30 benchmark images and 30 conformance inputs). An item is held out when the first hex digit of sha256 of its id is 0 to 4; the rule and the labels were fixed before tuning, and tuning read only the training items. Before: 25 of 43 training items and 6 of 17 held-out items right. After: 40 of 43 and 16 of 17. The three training items still wrong are a flat motif on a card lying on green cloth (the cloth is not a clean ground), a page photographed on a dark table (classified before it is rectified) and the 12x9 cross. The held-out set shares drawings with the training set (the same line drawing under other noise), so the held-out figure is optimistic for real photos. `trace-bench-unit` holds both figures.

**Benchmark (400 runs, both engines agree on every one).**

| Family (runs) | Version | PSNR out | SSIM out | Stability | Fidelity | Runs losing PSNR |
|---|---|---|---|---|---|---|
| lines, 312 Phase 0 runs | Phase 0 | 32.233 | 0.9561 | 0.9263 | 0.8493 | 40 of 91 |
| lines, 312 Phase 0 runs | 3c0d17a2 | 35.053 | 0.9546 | 0.9092 | 0.8466 | 9 of 91 |
| lines, 312 Phase 0 runs | P1d | 35.482 | 0.9538 | 0.9248 | 0.8521 | 0 of 91 |
| lines, all line-mode runs | 3c0d17a2 | 32.752 | 0.9532 | 0.9190 | 0.8498 | 10 of 117 |
| lines, all line-mode runs | P1d | 33.180 | 0.9526 | 0.9333 | 0.8549 | 0 of 117 |
| motif, 312 Phase 0 runs | Phase 0 | 37.109 | 0.9397 | 0.7581 | 0.4255 | 31 of 91 |
| motif, 312 Phase 0 runs | 3c0d17a2 | 39.362 | 0.9449 | 0.8297 | 0.5241 | 0 of 91 |
| motif, 312 Phase 0 runs | P1d | 39.289 | 0.9419 | 0.7247 | 0.5049 | 0 of 91 |
| motif, all line-mode runs | 3c0d17a2 | 36.880 | 0.9470 | 0.8465 | 0.5379 | 0 of 117 |
| motif, all line-mode runs | P1d | 36.823 | 0.9446 | 0.7334 | 0.5209 | 0 of 117 |
| texture, 312 Phase 0 runs | Phase 0 | 33.414 | 0.9561 | 0.8876 | 0.4812 | 43 of 91 |
| texture, 312 Phase 0 runs | 3c0d17a2 | 36.429 | 0.9562 | 0.8585 | 0.4447 | 0 of 91 |
| texture, 312 Phase 0 runs | P1d | 36.498 | 0.9565 | 0.8594 | 0.4677 | 0 of 91 |
| texture, all line-mode runs | 3c0d17a2 | 36.517 | 0.9553 | 0.8706 | 0.4480 | 0 of 117 |
| texture, all line-mode runs | P1d | 36.571 | 0.9555 | 0.8718 | 0.4698 | 0 of 117 |

No run loses PSNR now (10 before). Lines are back within tolerance of Phase 0 on every metric. Motif stability and fidelity fall from the 3c0d17a2 figures because motifs are no longer flattened: the old trigger divided every flat-colour motif by a background its own shapes had dragged, which happened to calm the traces. Motif stability is 0.7247 against Phase 0's 0.7581, and texture stability 0.8594 against 0.8876 and texture fidelity 0.4677 against 0.4812 remain short of Phase 0 (see "Still open"). SSIM on `lines-jpeg-30` is 0.9678 (Phase 0 0.9859): the noise estimate reads 1.3 on that image, because JPEG ringing sits beside the strokes, where the estimator skips pixels, so Auto leaves it alone; on `texture-gauss-20` it is 0.8858 (Phase 0 0.9018).

## Trace smoothing and the Phase 0 gate (2026-12-12)

Engine 1.4.0. In the line modes, the contrast stage now starts with one edge-preserving bilateral filter on every image, whatever its noise: sigmaSpace = 1 + 1.05 m and sigmaRange = 0.05 + 0.0875 m (0..1 units), with m the preset's noise multiplier (`Noise.traceSmoothing`, constants `noise.traceSmooth*`). It is skipped when the preset pins denoise to none or m is 0, and in colour regions, which smooth in Lab themselves. Noise removal is unchanged: the denoise stage still runs the adaptive plan, and Clean photo never runs this filter.

**Why.** Phase 0 ran one fixed bilateral (sigmaSpace 1 + 3s, sigmaRange 0.05 + 0.25s, s = m/2) on every image, the clean reference included. Run in place of the adaptive plan on today's engine, that filter reproduces Phase 0 on every family (lines stability 0.9329, motif 0.7686, texture 0.8897, texture fidelity 0.4990), so the remaining gap was the smoothing of the clean image, not the noisy one. Doing it inside noise removal costs PSNR: Phase 0's filter there loses PSNR in 182 of the 400 runs. The new filter is 0.7 of Phase 0's: at 0.5 motif stability stays at 0.7465, and at 1.0 motif fidelity falls to 0.4110.

**What was measured and rejected** (web bench, 312 Phase 0 runs):

- A sigma floor in the trace plan, s = m max(sigmaY, 2): motif stability 0.7406, texture stability down to 0.8575, texture fidelity down to 0.4635, and 23 runs lose PSNR. The noisy inputs do not all measure above the floor: `texture-chroma-10` measures 0.29 against `texture-clean`'s 0.28 (its luma is the clean luma), so it lost 5.2 to 9.8 dB, and the light-gradient and JPEG variants measure 0.07 to 0.5. No rule on the luma estimate can smooth the clean image and spare those. A floor only in the plan made after a matte: motif stability 0.7422 and three `motif-jpeg-70` runs lose 0.03 to 0.18 dB.
- A ringing-aware estimate for JPEG. `lines-jpeg-30` has blockiness 1.17, under the 1.3 threshold, so a function of b never fires there, and b is no JPEG signal on flat art (`motif-clean` 2.57, `motif-gauss-10` 1.18). The noise measured in a 1 or 2 px band beside the excluded edges is 7.85 on `lines-clean` and 8.08 on `lines-jpeg-30`: antialiased stroke shoulders dominate it.
- Noise measured on the subject only after a matte: motif stability 0.7419 and fidelity 0.5197, but 12 line-drawing runs under metalwork, pottery and sculpture lose PSNR again (up to 11 dB), the loss the matted-frame estimate was added to stop. With a matte floor of 2 as well: motif stability 0.7570, the same 12 losses plus 3.
- The rung at sigma 20 on textures. `texture-gauss-20` measures 13.3, so Auto runs anisotropic diffusion; moving the median-plus-bilateral rung down to 12 lowers its SSIM from 0.8858 to 0.8816 and texture stability to 0.8562, so the current rung is the better one.
- Scaling the estimate (1.25 and 1.5 times sigmaY): texture stability falls to 0.8548 and 0.8511. On a flat field the estimator reads 0.995 to 1.009 of the true sigma for sigma 2 to 20, so the bench's 0.67 ratio is white clipping, not estimator bias. Scaling by 0.75 is worse on every family.

**Benchmark (400 runs).**

| Family (runs) | Version | PSNR out | SSIM out | Stability | Fidelity | Runs losing PSNR |
|---|---|---|---|---|---|---|
| lines, 312 Phase 0 runs | Phase 0 | 32.233 | 0.9561 | 0.9263 | 0.8493 | 40 of 91 |
| lines, 312 Phase 0 runs | 1.3.0 | 35.482 | 0.9538 | 0.9248 | 0.8521 | 0 of 91 |
| lines, 312 Phase 0 runs | 1.4.0 | 35.482 | 0.9538 | 0.9290 | 0.8522 | 0 of 91 |
| lines, all line-mode runs | 1.3.0 | 33.180 | 0.9526 | 0.9333 | 0.8549 | 0 of 117 |
| lines, all line-mode runs | 1.4.0 | 33.180 | 0.9526 | 0.9363 | 0.8537 | 0 of 117 |
| motif, 312 Phase 0 runs | Phase 0 | 37.109 | 0.9397 | 0.7581 | 0.4255 | 31 of 91 |
| motif, 312 Phase 0 runs | 1.3.0 | 39.289 | 0.9419 | 0.7247 | 0.5049 | 0 of 91 |
| motif, 312 Phase 0 runs | 1.4.0 | 39.289 | 0.9419 | 0.7602 | 0.4550 | 0 of 91 |
| motif, all line-mode runs | 1.3.0 | 36.823 | 0.9446 | 0.7334 | 0.5209 | 0 of 117 |
| motif, all line-mode runs | 1.4.0 | 36.823 | 0.9446 | 0.7681 | 0.4713 | 0 of 117 |
| texture, 312 Phase 0 runs | Phase 0 | 33.414 | 0.9561 | 0.8876 | 0.4812 | 43 of 91 |
| texture, 312 Phase 0 runs | 1.3.0 | 36.498 | 0.9565 | 0.8594 | 0.4677 | 0 of 91 |
| texture, 312 Phase 0 runs | 1.4.0 | 36.498 | 0.9565 | 0.8826 | 0.5025 | 0 of 91 |
| texture, all line-mode runs | 1.3.0 | 36.571 | 0.9555 | 0.8718 | 0.4698 | 0 of 117 |
| texture, all line-mode runs | 1.4.0 | 36.571 | 0.9555 | 0.8908 | 0.5016 | 0 of 117 |

Every family now meets Phase 0 within its 0.01 tolerance on stability and fidelity, and lines and motifs are above it on both. Texture stability is 0.005 under Phase 0, inside the tolerance. No run loses PSNR. Colour regions do not run the filter (IoU 0.8984, dE00 3.145, unchanged), and the classifier does not trace, so its figures are unchanged. PSNR and SSIM are read at the denoise stage, before this filter, so they do not move. Motif fidelity is 0.4550, above Phase 0's 0.4255 but under 1.3.0's 0.5049: the filter's range merges flat shapes of close grey, which is why it is 0.7 of Phase 0's and not 1.0. SSIM on `lines-jpeg-30` (0.9678, Phase 0 0.9859) and `texture-gauss-20` (0.8858, Phase 0 0.9018) stays where it was (see "Still open").

## Curves, pen pressure and compact SVG (2026-12-12)

Phase 2 sections 2.2, 2.3 and 2.5, in both languages, line for line alike. Each formula is written the same way in `bezierFit.ts` / `BezierFit.kt`, `strokeStyle.ts` / `StrokeStyle.kt`, `svgPathData.ts` / `SvgPathData.kt` and `svgWriter.ts` / `SvgWriter.kt`. Parameters enter as their 32-bit values, the arithmetic is in double, and only points are stored in 32 bits. No step uses `Math.hypot` or a transcendental function whose last bit can differ between JavaScript engines and the JVM: corner thresholds use `StrictMath.cos` in Kotlin (fdlibm, as V8's `Math.cos`), and round caps use the rational parametrisation of the circle, so they need no sine or cosine at all.

### Curve fitting (`fitPath`, 2.2)

- **Local width.** Every fitted point has a width w. On centre lines it is the width the pen would draw there, `clamp(2 DT(round x, round y) · widthScale, 0.4, 12)`, so the distance stage now runs whenever the output mode is centre lines, not only when pen pressure is on. Contours and colour-region edges use w = 2.
- **Corners.** A point is a corner when the line turns by more than 180° minus `output.corner` across a window of `max(3, floor(0.6 w + 0.5))` samples on each side (`Simplify.detectCorners` takes a window per point; a closed ring caps it at a third of its points). Pen-pressure outlines are sampled every pixel, so there the window grows with the stroke. Centre lines and contours are fitted on Douglas-Peucker vertices several pixels apart, where 0.6 w vertices span far more than 0.6 w pixels: measured on the bench, that window smoothed real corners away (motif fidelity -0.020, stability -0.023 against the old fitter), so those fits keep the 3-sample window, the specification's minimum (`widthWindows = false`). `output.corner` now defaults to 135, which is the specification's 45° turn; the technical styles keep 140 and 150. Non-maximum suppression keeps a corner unless a neighbour inside its own window scores strictly higher, so two neighbours with exactly equal scores both stay.
- **Tolerance.** Each run between corners is fitted to `eps = max(0.5, 0.15 w̄, fitError)` px, where w̄ is the mean width of the run's points. `output.fitError` is now a distance in pixels, as its help text always said; it was compared against a squared distance before, so the old default of 1.6 meant 1.26 px. Pen-pressure outlines use the specification's `max(0.5, 0.15 w̄)` alone.
- **Fit.** Schneider's method as before (chord-length parameters, four Newton steps, split at the worst point with a shared centre tangent, straight thirds past depth 24), with `<=` against eps².
- **Error between the points.** Schneider measures the error only at the points, and Douglas-Peucker leaves them several pixels apart, so a long cubic could pass every point and still bulge far from the line between two of them. On the 4x disc preview one cubic spanned 170 degrees of the rim and strayed 2.4 working px from its points' polyline with eps 1.6, so the traced top edge sat 8.0 source px outside the drawn disc. `computeMaxError` now also evaluates the curve at each interval's parameter midpoint, (u_i + u_{i+1}) / 2, and takes the squared distance to that interval's chord, clamped to its ends; when that is the worst error, the split falls on the interval's far end (its near end when the far end is the last point). `fitPath` uses it in the fit and in the node merge; the plain `fit` keeps the error at the points alone, so a cubic refitted to its own dense samples at a tiny tolerance is not cut at every sample. The disc preview's top edge is now 1.1 source px inside the drawn disc, and the preview test keeps its 8 px bound.
- **Node reduction.** Adjacent cubics of a run are merged left to right: the pair is refitted as one cubic over all their points, with the first cubic's start tangent and the second's end tangent, and replaced when the refit error stays at or below eps². The merged cubic is then tried against the next one. Ties do not arise: the scan order alone decides.
- **G1.** At every join inside a run, and at the seam of a closed ring with no corner, both handles are turned to the normalised average of their two directions, keeping their lengths. A join with a zero-length handle, or with handles pointing exactly opposite, is left alone. Corners keep their kink.
- **Report.** The vectorise stage adds a note in both engines: "Fitted N paths with M nodes, X.Y nodes per path." X.Y is rounded half up with integer arithmetic.
- **Colour regions.** Each planar-map edge is still fitted exactly once and stored once (contour width 2), so neighbouring regions share the same curve; `trace-colour-unit.spec.ts` and `ColourRegionsTest.kt` check that invariant unchanged.

### Pen pressure (`penOutline`, 2.3)

`output.modulateWidth` is the style option, relabelled "Pen pressure (variable width)" in the spec (no new key, so both settings screens and every key count stay as they were). It is off by default and on in the Pencil sketch and Calligraphy styles and the Sketch subject. It applies to centre lines only, and both settings screens grey it out in outline and colour modes.

- The fitted centre line is sampled at most 1 px apart: each segment is split into `ceil(L)` equal parameter steps, L its control-polygon length.
- w(t) = `clamp(2 DT · widthScale, 0.4, 12)` at each sample, stored in 32 bits, then smoothed by `StrokeStyle.smoothWidths`, now a 5-tap binomial Gaussian (1 4 6 4 1)/16, clamped at open ends and wrapped on rings.
- Each sample is offset by w/2 along the normal of its central difference (the previous normal is kept where the difference vanishes). An open stroke becomes one ring, left side forward, a round cap, the right side backward and a round cap; each cap is two quarter circles of `ceil(πr/2)` steps from (1 - u²)/(1 + u²) and 2u/(1 + u²). A closed stroke becomes two rings that share the path id, so the nonzero rule leaves the hole open.
- Each ring is fitted by `fitPath` with w̄ the mean smoothed width.
- The web preview draws them as filled paths. The Android preview plate now draws the rings of one id as one path (`DwTraceGeometry.runStart`), as the web preview already did, so a closed stroke keeps its hole.

### Compact SVG (2.5)

Both writers were rewritten to write the same bytes.

- Coordinates are quantised once, `q = round(v · 10^p)` in double, with p = 1 (0.1 px) by default. `SvgOptions.mmPerPx` is the hook for true scale: when it is set, p is the smallest number of decimals whose step is at most 0.01 mm.
- Paths use relative commands (`M` first, then `m`, `c`, `l`, `q`, `z`). Each relative value is the difference of two quantised integers, so rounding never accumulates, and each number is written from the integer: the shortest decimal of the rounded value, no exponent, no trailing zeros, never "-0". A number starting with a minus sign needs no space before it, and a repeated command is not written again.
- Consecutive stroke-only paths with the same style (opaque stroke, opacity 1, no width array) are merged into one `<path>`; the rings of one compound path (same id) are merged as before. Filled paths are not merged by style, because merging two filled paths can change what their overlap paints.
- Defaults are left out: `stroke="none"`, `fill-rule="nonzero"`, a butt cap, a miter join and a miter limit of 4. Colours are lowercase hex. Layers with nothing to draw are dropped, so no empty `<g>` is written. An id is written only when every path in the run has the same one.
- `ExportOptions.precision` defaults to 1 in both languages.

### Fixtures and results

Three conformance fixtures cover it: `brush-stroke` (two strokes that swell and thin, traced in the Calligraphy style as filled outlines), `corners-curves` (a star and a zigzag beside an ellipse and a gentle wave) and `tight-turns` (five-pixel hairpins, a tightening spiral and a fine sawtooth). `regenerate.py` wrote 48 expectations, which both engines meet.

The benchmark (400 runs per engine, means per family; before is the quality-tuning baseline at 139fc8c1, after is this change merged onto it):

| Engine | Family | Nodes | Paths | SVG bytes | Fidelity | Stability |
|---|---|---|---|---|---|---|
| web | lines | 232.0 -> 151.7 | 57.7 -> 57.7 | 10,693 -> 2,959 | 0.8549 -> 0.8799 | 0.9333 -> 0.9555 |
| web | motif | 206.8 -> 147.3 | 55.8 -> 55.9 | 10,099 -> 2,834 | 0.5209 -> 0.5784 | 0.7334 -> 0.8614 |
| web | texture | 789.4 -> 459.4 | 174.8 -> 174.8 | 32,560 -> 8,224 | 0.4698 -> 0.4810 | 0.8718 -> 0.8852 |
| web | colour | 182.7 -> 198.5 | 30.3 -> 30.3 | 7,509 -> 5,656 | IoU 0.8984 -> 0.9709 | dE 3.145 -> 1.058 |
| kotlin | lines | 232.0 -> 151.7 | 57.7 -> 57.7 | 11,150 -> 2,959 | 0.8549 -> 0.8799 | 0.9333 -> 0.9555 |
| kotlin | motif | 206.8 -> 147.3 | 55.8 -> 55.9 | 10,562 -> 2,834 | 0.5209 -> 0.5784 | 0.7334 -> 0.8614 |
| kotlin | texture | 789.4 -> 459.4 | 174.8 -> 174.8 | 34,054 -> 8,224 | 0.4698 -> 0.4810 | 0.8718 -> 0.8852 |
| kotlin | colour | 182.7 -> 198.5 | 30.3 -> 30.3 | 7,113 -> 5,656 | IoU 0.8984 -> 0.9709 | dE 3.145 -> 1.058 |

Both engines agree on every run: nodes, paths, SVG bytes and peak bytes are identical on all 400, and four runs differ by 0.000001 dB in output PSNR, inside the contract's 0.0001. Nodes fall by about a third to two fifths, mostly from node reduction and the tolerance read as pixels, and SVG bytes by about three quarters, mostly from relative commands at 0.1 px and merged strokes. Most of the quality gain is the error measured between the points: on the merged tree it alone moves colour IoU from 0.8997 to 0.9709, motif stability from 0.7219 to 0.8614 and lines fidelity from 0.8526 to 0.8799, for 1 to 3 percent more nodes.

Single runs still lose against 139fc8c1. The largest fidelity drops are on flat motifs under pottery and jewellery (`motif-jpeg-30` under pottery -0.103, `motif-light-gradient` under jewellery -0.088): there the traced contour sits 1.5 to 2 px inside the drawn shapes, and the old fits bulged 2 to 3 px outside their points, which happened to land on the true edge; the new fits stay on the contour. The largest stability drop is `texture-light-gradient` under Sketch (-0.057), from pen outlines at tight turns (see "Still open").

## Engine 1.5.0: trace smoothing with the new curves (2026-12-12)

Engine 1.5.0 is 1.4.0's trace smoothing and the curve fitting, pen pressure and compact SVG above, together; no rule changed in either. Both engines agree on all 400 runs: nodes, paths, SVG bytes and peak bytes are identical, and four runs differ by 0.000001 dB in output PSNR, inside the contract's 0.0001. `regenerate.py` wrote 48 expectations, which both engines meet, and the memory model stands (44 per proxy pixel; 40 or 56 per working pixel).

| Family (runs) | Version | PSNR out | SSIM out | Stability | Fidelity | Runs losing PSNR | Nodes | SVG bytes |
|---|---|---|---|---|---|---|---|---|
| lines, 312 Phase 0 runs | Phase 0 | 32.233 | 0.9561 | 0.9263 | 0.8493 | 40 of 91 | 252.2 | 11,230 |
| lines, 312 Phase 0 runs | 1.3.0 | 35.482 | 0.9538 | 0.9248 | 0.8521 | 0 of 91 | 239.8 | 11,256 |
| lines, 312 Phase 0 runs | 1.5.0 | 35.482 | 0.9538 | 0.9497 | 0.8797 | 0 of 91 | 147.3 | 2,858 |
| motif, 312 Phase 0 runs | Phase 0 | 37.109 | 0.9397 | 0.7581 | 0.4255 | 31 of 91 | 278.8 | 11,619 |
| motif, 312 Phase 0 runs | 1.3.0 | 39.289 | 0.9419 | 0.7247 | 0.5049 | 0 of 91 | 221.1 | 11,211 |
| motif, 312 Phase 0 runs | 1.5.0 | 39.289 | 0.9419 | 0.8522 | 0.4943 | 0 of 91 | 134.8 | 2,592 |
| texture, 312 Phase 0 runs | Phase 0 | 33.414 | 0.9561 | 0.8876 | 0.4812 | 43 of 91 | 935.6 | 33,851 |
| texture, 312 Phase 0 runs | 1.3.0 | 36.498 | 0.9565 | 0.8594 | 0.4677 | 0 of 91 | 815.4 | 33,668 |
| texture, 312 Phase 0 runs | 1.5.0 | 36.498 | 0.9565 | 0.8966 | 0.5154 | 0 of 91 | 405.7 | 7,045 |

SVG bytes are the web writer's; the Kotlin writer writes the same bytes since the compact SVG. Colour regions do not run the trace smoothing, so they keep the curves figures: IoU 0.9709, dE00 1.058, 198.5 nodes, 5,656 bytes. Over all line-mode runs (117 noisy of 130 per family), 1.5.0 reads lines stability 0.9566 and fidelity 0.8812, motif 0.8622 and 0.5078, texture 0.9044 and 0.5144.

Every family meets Phase 0 within 0.01 on stability and fidelity, and is above it on both; texture stability moves from 0.005 under Phase 0 to 0.009 over it, and no run loses PSNR. On lines and textures the two changes add up: texture stability is 0.8966 against 0.8826 with the smoothing alone and 0.8730 with the curves alone, and texture fidelity 0.5154 against 0.5025 and 0.4788.

On motifs they do not. With the old fitter the smoothing gave motif stability +0.036 for fidelity -0.050; with the new fitter it gives +0.005 (0.8468 to 0.8522) for fidelity -0.065 (0.5589 to 0.4943), so motif fidelity ends 0.011 under 1.3.0 (0.013 over all line-mode runs) and 40 motif runs lose more than 0.05 fidelity against 1.3.0. The loss follows the subjects whose presets smooth hardest: painting 0.7877 to 0.6339, stone carving 0.6764 to 0.5305, textile 0.7072 to 0.5769, wood carving 0.6979 to 0.5794, metalwork 0.4406 to 0.3416 (curves alone to 1.5.0); the smoothing merges flat shapes of close grey before the fitter sees them, and the new fitter, which no longer bulges past its points, no longer covers part of that loss. Single motif runs also lose stability against the curves alone, most on Poisson and sigma 20 noise under metalwork, sculpture and pottery (`motif-poisson` under metalwork -0.405). Two line runs under architecture lose stability against 1.3.0 (`lines-gauss-5` -0.126, `lines-gauss-20` -0.110), and `texture-light-gradient` under Sketch loses 0.097 (pen outlines at tight turns, see "Still open").

## Trace smoothing on flat graphics (2026-12-12)

Engine 1.6.0. The trace smoothing of 1.4.0 now depends on what the source is, as the classifier measures it: when `Classify.profile` names the source a flat graphic, the filter is sigmaSpace = 1 + 1.5 m and sigmaRange = 0.05, Phase 0's spatial term with the range held at its base (`noise.traceSmoothFlatSpacePerStrength` 1.5, `noise.traceSmoothFlatRangePerStrength` 0). Line art, textured surfaces, smooth objects, photographs and unknown sources keep the 1.4.0 filter bit for bit. `Noise.traceSmoothing` takes the class name in both engines.

The class comes from the ORIENT stage. It is now computed whenever the requested parameters will run the smoothing (a line mode, denoise not pinned to none, a multiplier above 0), also when the caller asked for no classification: previews and batch traces classify too, so a preview is smoothed as its full trace will be. Auto-detection is not told about that profile, so its notes and decisions are unchanged, and the ORIENT stage reports `on` whenever the classifier ran, so the working-set estimate counts it. The classifier works on a 512 px proxy: about 130 to 150 ms on a 12 MP source on the web.

**Why.** With the corner-aware fitter the smoothing cost motifs 0.065 fidelity for 0.005 stability (see "Engine 1.5.0"). The range term is the cause: at m = 1.4 the 1.4.0 range is 0.1725, 44 grey levels, and it blends a flat shape into a paper of close grey before the edge stage. `motif-poisson` under metalwork shows it plainly: the noisy frame is not matted (the subject matte is not sure enough, with or without smoothing), and the filter erased its light triangle, so its stability against the matted clean trace fell to 0.528 (0.933 without the filter). Now the triangle is traced and the run reads 0.944. Holding the range at 0.05 keeps those edges while the spatial term still flattens the noise inside the shapes.

**What was measured** (web bench, 312 Phase 0 runs, motif stability / fidelity):

| Filter on motifs | Stability | Fidelity |
|---|---|---|
| none (the curves alone) | 0.8468 | 0.5589 |
| 1.4.0 filter at 0.15, 0.2, 0.3, 0.5 of Phase 0 | 0.8663, 0.8676, 0.8640, 0.8554 | 0.5583, 0.5489, 0.5409, 0.5379 |
| 1.4.0 filter (0.7 of Phase 0), engine 1.5.0 | 0.8522 | 0.4943 |
| range 0.05, space at 0.3 and 0.7 of Phase 0 | 0.8709, 0.8842 | 0.5722, 0.6044 |
| range 0.05 + 0.00375 m, space 0.7 | 0.8823 | 0.5980 |
| **range 0.05, Phase 0's space (chosen)** | **0.8907** | **0.6170** |
| range 0.05, space 1.5 times Phase 0's | 0.8975 | 0.6287 |

The wider space reads a little higher, but its window at m = 1.7 is 21 px instead of 17 (1.5 times the work) and its worst single run is worse (`motif-chroma-10`, default style, fidelity -0.151 against 1.5.0; -0.075 with the chosen filter). Lines and textures were swept too. The 1.4.0 filter at 0, 0.3, 0.5, 0.7, 0.85 and 1.0 of Phase 0 reads lines 0.9482 / 0.8772, 0.9481 / 0.8786, 0.9472 / 0.8785, 0.9497 / 0.8797, 0.9481 / 0.8800 and 0.9483 / 0.8803, textures 0.8730 / 0.4788, 0.8903 / 0.4958, 0.8910 / 0.5063, 0.8966 / 0.5154, 0.8963 / 0.5202 and 0.8970 / 0.5232, so 0.7 stays. The range held at its base on lines and textures gives lines 0.9514 / 0.8793 but textures 0.8675 / 0.4752: wood grain is low-contrast texture, and the wide range is what flattens it. One rule for every source is therefore worse than one per class. On the bench the classifier names all 10 line images line art, all 10 motifs flat graphics and all 10 textures textured surfaces, noisy variants included.

**Benchmark.**

| Family (runs) | Version | PSNR out | SSIM out | Stability | Fidelity | Runs losing PSNR | Nodes | SVG bytes |
|---|---|---|---|---|---|---|---|---|
| lines, 312 Phase 0 runs | Phase 0 | 32.233 | 0.9561 | 0.9263 | 0.8493 | 40 of 91 | 252.2 | 11,230 |
| lines, 312 Phase 0 runs | 1.3.0 | 35.482 | 0.9538 | 0.9248 | 0.8521 | 0 of 91 | 239.8 | 11,256 |
| lines, 312 Phase 0 runs | 1.5.0 and 1.6.0 | 35.482 | 0.9538 | 0.9497 | 0.8797 | 0 of 91 | 147.3 | 2,858 |
| motif, 312 Phase 0 runs | Phase 0 | 37.109 | 0.9397 | 0.7581 | 0.4255 | 31 of 91 | 278.8 | 11,619 |
| motif, 312 Phase 0 runs | 1.3.0 | 39.289 | 0.9419 | 0.7247 | 0.5049 | 0 of 91 | 221.1 | 11,211 |
| motif, 312 Phase 0 runs | 1.5.0 | 39.289 | 0.9419 | 0.8522 | 0.4943 | 0 of 91 | 134.8 | 2,592 |
| motif, 312 Phase 0 runs | 1.6.0 | 39.289 | 0.9419 | 0.8907 | 0.6170 | 0 of 91 | 147.8 | 2,830 |
| texture, 312 Phase 0 runs | Phase 0 | 33.414 | 0.9561 | 0.8876 | 0.4812 | 43 of 91 | 935.6 | 33,851 |
| texture, 312 Phase 0 runs | 1.3.0 | 36.498 | 0.9565 | 0.8594 | 0.4677 | 0 of 91 | 815.4 | 33,668 |
| texture, 312 Phase 0 runs | 1.5.0 and 1.6.0 | 36.498 | 0.9565 | 0.8966 | 0.5154 | 0 of 91 | 405.7 | 7,045 |

Over all line-mode runs, motifs read 0.8961 / 0.6222 (1.5.0 0.8622 / 0.5078); lines and textures are unchanged. Every motif subject gains fidelity over 1.5.0 (painting 0.6315 to 0.8026, stone carving 0.5328 to 0.7618, textile 0.5711 to 0.7567, wood carving 0.5715 to 0.7502, metalwork 0.3345 to 0.6191), and motif fidelity is now above the curves alone (0.5589) as well as 1.3.0. PSNR and SSIM are read before this filter and do not move, no run loses PSNR, and colour regions do not run the filter. Against 1.5.0, 11 single runs lose more than 0.05, all motifs and none by more than 0.075 (most under architecture, whose m of 0.7 gives the narrowest space); against 1.3.0, 10 runs lose more than 0.05, where 1.5.0 had 49.

The other worst runs of 1.5.0 are not the smoothing's to fix. `lines-gauss-5` and `lines-gauss-20` under architecture (-0.126 and -0.110 against 1.3.0) both lose to their clean reference: on the smoothed clean drawing the right apex of the M is not found as a corner, the fit splits there, and the G1 join turns both handles to their average, so the apex is rounded and both legs bulge 3 to 4 px off a correct skeleton (see "Still open"). `texture-light-gradient` under Sketch (-0.097) is the pen outlines at tight turns, already in "Still open".

## Edges on the true edge, corners on the dense line, simple pen outlines (2026-12-12)

Three defects from "Still open", fixed in both languages with one formula each.

### Where the inset came from

Measured on the bench's flat motif as the mean signed distance from every traced sample (16 per segment) to the drawn shapes, negative inside. Before the fix the traced lines sat 2.0 px inside under the default style and 2.6 to 3.2 px inside under pottery, sculpture, metalwork, jewellery, wood carving and stone carving. Three causes, found stage by stage:

- **The edge band.** FDoG, XDoG and Sauvola mark ink on the dark side of an edge, so the edge of a flat shape becomes a band three to five pixels wide lying inside the shape. The band starts at the edge, its pixels average 1.98 to 2.20 px inside, and the skeleton runs down its middle, 2.2 to 3.3 px inside. Morphology, the blob filter, bridging and the distance stage moved nothing measurable.
- **The subject matte.** Its alpha is a per-pixel classification refined by a guided filter, so a partly covered edge pixel gets an alpha well under its coverage, and compositing it onto white lightens the edge. Under pottery that alone put the line a further 0.47 px inside.
- **Pixel coordinates.** Centre lines and contours wrote pixel index i as coordinate i, half a pixel up and left of the pixel's centre, while colour regions trace crack edges where pixel i covers [i, i+1), which is how SVG and the bench's rasteriser read a coordinate.

### The fix

- **Edge placement** (`Vectorize.placeOnEdges`, centre lines only). Each skeleton point takes its normal from the chord over two samples either side (clamped at open ends, wrapped on rings). From the point, 0.5 px steps along each side find where the blob-stage mask ends, d+ and d-, at most 8 px. A band no wider than 2.5 px stays where it is: Canny and LoG edges are already on the edge. The processed grey is read bilinearly, in double, at d+ + 1 and d- + 1 beyond each side and at the point. Unless the lighter side is more than 0.04 above the point, nothing moves. The asymmetry |I+ - I-| / (max(I+, I-) - I0) ramps a weight from 0 at 0.5 to 1 at 0.9, so a stroke with paper on both sides keeps its centre and a one-sided band moves fully. The point moves toward the lighter side (toward +normal when I+ > I-, otherwise toward -normal; equal sides have asymmetry 0) by the weight times the distance to the mid grey between the dark side and the light level 3 px past the band, found by linear interpolation between the 0.5 px samples. If the mid grey is not reached within the band plus 3 px, the band's own border, d - 0.25, is used.
- **Pixel centres.** Centre-line points are written at i + 0.5. Outline-mode contours sit on crack edges: i + 0.5 plus 0.5 px along the outward normal of the chord through the two neighbours. Outer contours run clockwise and holes anticlockwise, so the ink is always on the same side. Widths read the distance transform at floor(x), which is exactly the old round(x) of the unshifted point.
- **The matte keeps the edge.** `Matte.holdEdge` takes the 3x3 maximum of the alpha, clamped at the frame, before compositing, so a partly covered edge pixel keeps its own colour and only pixels a full pixel clear of the subject turn white. The "matting removed N%" note counts the held alpha.

Mean signed distance from the traced samples to the drawn motif, in px (negative inside), before (1.5.0, clean motif) and after:

| Subject | Before, clean | After, clean | After, sigma 10 | After, light gradient |
|---|---|---|---|---|
| default | -2.00 | -0.09 | -0.23 | -0.22 |
| painting | -2.28 | -0.32 | -0.14 | -0.26 |
| pottery | -3.00 | 0.02 | -0.11 | 0.19 |
| textile | -2.42 | -0.03 | -0.11 | -0.10 |
| jewellery | -2.84 | 0.14 | -0.80 | 0.17 |
| sculpture | -3.01 | -0.14 | -0.18 | 0.11 |
| architecture | -2.27 | -0.23 | -0.11 | -0.03 |
| logo | -1.19 | -0.23 | 0.78 | no paths |
| sketch | -1.45 | -0.05 | -0.01 | -0.02 |
| photo | -2.00 | -0.09 | -0.22 | -0.22 |
| wood carving | -2.57 | -0.46 | -0.88 | -0.47 |
| stone carving | -2.81 | -0.57 | -0.44 | -0.71 |
| metalwork | -3.16 | -0.25 | -0.49 | -0.24 |

Outline-mode contours with filled regions read 0.00 px on the clean motif. Colour regions already traced crack edges and are unchanged in convention; their corners are confirmed as below.

### Corners confirmed on the dense line

`detectCorners` still finds candidates on the Douglas-Peucker vertices with the 3-sample window. There, vertices about 20 degrees of arc apart made a circle turn 60 degrees across the window, so the disc preview had four kinks. `fitPath` now takes the dense polyline it was simplified from (after Chaikin, before collinear removal and simplification) and keeps a candidate only when the dense line also turns by more than the threshold across arms of max(3, floor(0.6 w + 0.5)) px of arc length on each side. That is the specification's window measured in pixels, as it was meant. Each arm ends at the point that far along the polyline, interpolated within a segment, clamped at an open end and wrapped on a ring. A candidate is found in the dense line by exact coordinates, scanning forward, since simplification keeps a subsequence. A candidate that cannot be found, or whose arm has zero length, is kept. The rule applies to centre lines, contours and colour-region edges; pen outlines are sampled every pixel already and keep their width windows.

Corners (joins whose tangents differ by more than 2 degrees), 1.5.0 -> now: the 4x disc preview 4 -> 0, `corners-curves` 4 -> 0 (all four were 12 to 37 degree kinks on the ellipse and the wave; the star and the zigzag break into separate strokes at their sharp corners, 50 paths before and after; 1 since 1.7.0, the star's right tip), `tight-turns` 16 -> 10 (the eight meander hairpins stay; the kinks of 3 to 25 degrees on the smooth spiral go), and the new `gentle-curves` 0.

### Simple pen outlines

- **Cap direction.** Each round cap faces along the chord from the end sample to the first sample at least max(1, w) px away, not along the last 1 px step, so a hook shorter than the stroke is wide no longer turns the cap.
- **Untangling.** Every outline ring is made simple before it is fitted. The first proper crossing in scan order (edge i ascending, then edge j) splits the ring into two loops. The loop with the smaller area is cut out and replaced by the crossing point (stored in 32 bits); on equal areas the loop that does not hold the ring's first point goes. The scan resumes at edge i. A crossing is proper when both pairs of orientations have strictly opposite signs; touching is not crossing.
- **Strokes that cross themselves.** A loop larger than 4 w_max^2 is not a swallowtail but a stroke crossing itself, and cutting it would delete real ink. That stroke is split at its middle sample and each half is outlined on its own, recursively, down to 8 samples, below which any loop is cut. A closed stroke whose rings cannot be untangled that way is outlined as two open halves.
- **Fitting.** The fitted ring is flattened at 16 points per segment, stored in 32 bits, and tested the same way. If the fit crosses itself (two sides closer than the fit tolerance), the ring is written as lines through the outline simplified at 0.25 px, and if that crosses too, through the untangled outline itself.

Self-crossing pen outlines (flattened at 16 points per segment), 1.5.0 -> now: `brush-stroke` 1 of 33 rings -> 0, `texture-light-gradient` under Sketch 10 of 152 -> 0, `texture-clean` under Sketch 8 of 118 -> 0, `lines-clean` under Sketch 3 of 24 -> 0, and the new `pen-hooks` 0 of 20.

### Fixtures

`generate_inputs.py` adds three fixtures and an `expect` block that both conformance runners check: `motif-edges` (the flat motif as centre lines with the subject matte, traced edges within 0.5 px of the drawn edge, measured as above against the filled truth), `gentle-curves` (two discs and an ellipse as filled outlines, no corners) and `pen-hooks` (four strokes ending in hooks of radius 2.5 to 7 px and a wavering stroke with pen pressure, no self-crossing outline). `corners-curves` must fit its ellipse and wave with no corner and keep at most one corner in all (its star and zigzag break into separate strokes at their sharp corners, which the expectation's path count holds; since 1.7.0 the star's right tip, where the stroke does not break, is that one real corner, see "Engine 1.7.0"), `tight-turns` must keep at least eight corners (its hairpins) and `brush-stroke` must have no self-crossing outline. A corner here is a join whose tangents differ by more than 2 degrees. `regenerate.py` wrote 51 expectations, which both engines meet. Both unit suites also trace one hooked stroke and assert a simple outline whose cap stays within the stroke's width of the hook (`trace-engine-unit.spec.ts`, `VectorizeTest.kt`).

### Results

The benchmark, 400 runs per engine, means over every line-mode run of a family (130 each) and the 10 colour runs; before is engine 1.5.0 (56902124). Both engines agree on every run: nodes, paths, SVG bytes and peak bytes are identical on all 400.

| Family | Nodes | Paths | SVG bytes | Fidelity | Stability |
|---|---|---|---|---|---|
| lines | 139.5 -> 140.3 | 52.1 -> 54.3 | 2,740 -> 2,780 | 0.8812 -> 0.8899 | 0.9566 -> 0.9576 |
| motif | 123.9 -> 125.7 | 46.6 -> 47.5 | 2,447 -> 2,701 | 0.5078 -> 0.8283 | 0.8622 -> 0.8731 |
| texture | 398.2 -> 410.2 | 157.5 -> 157.5 | 6,965 -> 7,827 | 0.5144 -> 0.5075 | 0.9044 -> 0.8918 |
| colour | 198.5 -> 196.1 | 30.3 -> 30.3 | 5,656 -> 5,589 | IoU 0.9709 -> 0.9712 | dE00 1.058 -> 1.053 |

Motif fidelity rises by 0.32: the traced edges now lie on the truth ring instead of 1.5 to 3 px inside it, which was at or past the benchmark's 2 px margin (`motif-jpeg-30` under metalwork +0.81, `motif-clean` under metalwork +0.77). Lines gain a little, mostly where wide strokes trace as two one-sided bands. Texture is the one family that loses: fidelity -0.007 and stability -0.013 (see "Still open"); its SVG grows 12% because pen outlines under Sketch now break at untangled cusps and some rings are written as lines. A first version moved every point independently and searched up to 3 px past the band: motif stability fell to 0.7918, because noisy bands sent single points several pixels out. Bounding the mid-grey crossing to between 1.5 px inside and 1 px outside the band's border, leaving bands that reach the 8 px search limit alone, and averaging the signed moves over five samples restored it. The largest single-run losses are `motif-gauss-5` under architecture (stability -0.104) and `lines-jpeg-70` under architecture (fidelity -0.058).

## Engine 1.7.0: flat-graphic smoothing with edges on the true edge (2026-12-12)

Engine 1.7.0 joins the two sections above and makes two changes of its own, in both languages.

**Edges are not placed on textured sources.** When the classifier names the source a textured surface, centre lines keep their skeleton (at pixel centres) and `Vectorize.placeOnEdges` is not run. The class is the one the trace smoothing already uses (see "Trace smoothing on flat graphics"), so no extra work is done; where no class was measured, edges are placed. Wood grain has soft, periodic edges with no flat shape on either side, and noise moves the mid-grey crossing more than it moves the band's skeleton. With placement, texture stability over the Phase 0 runs was 0.8821, 0.0055 under Phase 0; without it it is 0.8967, and every subject is back at or above 1.5.0. Averaging the shifts over 9 or 15 samples instead of 5 gave 0.8838 and 0.8840, and the 1.4.0 smoothing at Phase 0's strength on textures 0.8837, so neither was taken.

**Corners are confirmed before they are thinned.** `detectCorners` marks every Douglas-Peucker vertex that turns past the threshold and then keeps only the sharpest within its window. Since "Corners confirmed on the dense line" the dense check ran after that thinning, so a sharper but false neighbour could win the window, be rejected on the dense line, and leave nothing. That is how the right apex of the M on `lines-clean` under architecture (160.5, 32.5) was lost: the open stroke had six vertices, the vertex at (140.33, 63.37), with a 6 px arm to the stroke's end, scored sharper and won, and the dense line rejected it. Now each marked vertex is confirmed on the dense line first, and the sharpest confirmed vertex in each window is kept (a `confirm` predicate on `detectCorners`, the same arms and threshold). The clean trace keeps the apex with the same handles as the noisy ones, and `lines-gauss-5` and `lines-gauss-20` under architecture read stability 0.976 and 0.957 (0.874 and 0.864 in 1.5.0, 0.911 and 0.897 with Q2 alone). `corners-curves` now keeps one corner, the star's right tip at (112.6, 68.1), where the stroke does not break; its expectation allows one.

**The flat-graphic smoothing was swept again** on the new geometry (web, 312 Phase 0 runs, motif stability / fidelity). With the range held at its base, the spatial term at 0.7, 1.0 and 1.5 of Phase 0 reads 0.8917 / 0.8731, 0.8954 / 0.8747 and 0.8965 / 0.8770; with the 1.5.0 range (0.05 + 0.0875 m) it reads 0.8610 / 0.8177, 0.8730 / 0.8084 and 0.8844 / 0.7964. The 1.5 spatial term gained 0.007 / 0.012 on the old geometry and gains 0.001 / 0.002 now, still for 1.5 times the filter work, so the constants stay.

Benchmark, both engines (SVG bytes are the web writer's; the Kotlin writer writes the same bytes):

| Family (runs) | Version | PSNR out | SSIM out | Stability | Fidelity | Runs losing PSNR | Nodes | SVG bytes |
|---|---|---|---|---|---|---|---|---|
| lines, 312 Phase 0 runs | Phase 0 | 32.233 | 0.9561 | 0.9263 | 0.8493 | 40 of 91 | 252.2 | 11,230 |
| lines, 312 Phase 0 runs | 1.5.0 | 35.482 | 0.9538 | 0.9497 | 0.8797 | 0 of 91 | 147.3 | 2,858 |
| lines, 312 Phase 0 runs | 1.6.0 (Q1 alone) | 35.482 | 0.9538 | 0.9497 | 0.8797 | 0 of 91 | 147.3 | 2,858 |
| lines, 312 Phase 0 runs | Q2 alone | 35.343 | 0.9540 | 0.9512 | 0.8877 | 0 of 91 | 149.1 | 2,914 |
| lines, 312 Phase 0 runs | 1.7.0 | 35.343 | 0.9540 | 0.9540 | 0.8890 | 0 of 91 | 149.4 | 2,941 |
| motif, 312 Phase 0 runs | Phase 0 | 37.109 | 0.9397 | 0.7581 | 0.4255 | 31 of 91 | 278.8 | 11,619 |
| motif, 312 Phase 0 runs | 1.5.0 | 39.289 | 0.9419 | 0.8522 | 0.4943 | 0 of 91 | 134.8 | 2,592 |
| motif, 312 Phase 0 runs | 1.6.0 (Q1 alone) | 39.289 | 0.9419 | 0.8907 | 0.6170 | 0 of 91 | 147.8 | 2,830 |
| motif, 312 Phase 0 runs | Q2 alone | 39.324 | 0.9423 | 0.8610 | 0.8177 | 0 of 91 | 136.0 | 2,858 |
| motif, 312 Phase 0 runs | 1.7.0 | 39.324 | 0.9423 | 0.8987 | 0.8793 | 0 of 91 | 149.6 | 3,149 |
| texture, 312 Phase 0 runs | Phase 0 | 33.414 | 0.9561 | 0.8876 | 0.4812 | 43 of 91 | 935.6 | 33,851 |
| texture, 312 Phase 0 runs | 1.5.0 | 36.498 | 0.9565 | 0.8966 | 0.5154 | 0 of 91 | 405.7 | 7,045 |
| texture, 312 Phase 0 runs | 1.6.0 (Q1 alone) | 36.498 | 0.9565 | 0.8966 | 0.5154 | 0 of 91 | 405.7 | 7,045 |
| texture, 312 Phase 0 runs | Q2 alone | 36.498 | 0.9565 | 0.8821 | 0.5092 | 0 of 91 | 417.0 | 7,924 |
| texture, 312 Phase 0 runs | 1.7.0 | 36.498 | 0.9565 | 0.8967 | 0.5183 | 0 of 91 | 396.9 | 6,814 |

Over all line-mode runs, 1.7.0 reads lines 0.9597 / 0.8915, motifs 0.9042 / 0.8812 and textures 0.9046 / 0.5171 (stability / fidelity; 1.5.0 0.9566 / 0.8812, 0.8622 / 0.5078, 0.9044 / 0.5144). Colour regions read IoU 0.9712 and dE00 1.052, 195.5 nodes and 5,577 bytes (1.5.0 0.9709, 1.058, 198.5, 5,656). No run loses PSNR. Against 1.5.0, 4 single runs lose more than 0.05, all motif stability: `motif-jpeg-50` and `motif-jpeg-70` under architecture (-0.107, -0.090), `motif-chroma-10` under architecture (-0.080) and `motif-gauss-20` under textile (-0.077); see "Still open".

Mean signed distance from the traced edges to the drawn edges on the `motif-edges` fixture, in px (negative inside): default 0.00, painting -0.04, pottery -0.02, textile -0.07, jewellery 0.08, sculpture -0.07, architecture -0.15, logo -0.11, sketch -0.06, photo 0.00, wood carving -0.15, stone carving -0.06, metalwork 0.07. Corners on the fixtures: `corners-curves` 1, `gentle-curves` 0, `tight-turns` 12; self-crossing pen outlines: `brush-stroke` 0, `pen-hooks` 0.

## Engine 1.7.1: corners kept on sparse simplified lines (2026-12-12)

Engine 1.7.0 recorded one regression: under architecture, `motif-jpeg-50` and `motif-jpeg-70` read stability 0.872 and 0.888, against 0.997 and 0.995 with Q2 alone, and four motif runs fell more than 0.05 below 1.5.0. The recorded cause was JPEG ringing that the flat-graphic smoothing leaves and edge placement reads. Rasterising the clean and the noisy traces showed otherwise.

**The cause.** The loss was in the clean reference trace, not in the JPEG traces. With edge placement switched off, 1.7.0 still read 0.892 and 0.899, and after the flat-graphic smoothing the grey beside the edges ripples by at most 2 of 255. On the clean motif, the smoothed skeleton of the rectangle is so straight that Douglas-Peucker (simplify 2 under architecture) leaves six vertices on the closed ring. `detectCorners` caps a closed ring's window at n / 3 vertices, here 2, so each vertex's arms reach two vertices away, 70 px and more, and the per-window thinning compares neighbours one vertex apart. The bottom-right corner (score 0.757) suppressed the top-right corner (0.729) 73 px away, although the dense line confirmed both. The fit then split at the top-right corner without a corner, the G1 join averaged the two handles to the diagonal, and both the right side and the top edge bulged 8 to 12 px off the rectangle. The JPEG traces kept more vertices and kept the corner. `motif-chroma-10` under architecture lost the same corner.

**The rule** (`detectCorners`, both languages). Where the corners are confirmed on the dense line, a sharper marked vertex suppresses another only when the arc length between them along the simplified points is less than the base window (3) times the vertex's dense arm, 3 x max(3, floor(0.6 w + 0.5)) px. Corners further apart are different corners and both stay. The arc length sums the chords between consecutive vertices in double with `sqrt`, never `hypot`. Callers without a dense line (pen outlines) are unchanged. One arm (3 px at the narrowest) was measured first: it gave the same motif gains but `tight-turns` 18 corners instead of 12 and `brush-stroke` 60 instead of 62, and two arms gave `tight-turns` 13; three arms leave every fixture's corner count as it was.

**Edge placement options, measured and not taken** (web, motif runs; stability and fidelity over the Phase 0 runs; stability of `motif-gauss-20` under textile, `motif-jpeg-50` and `motif-jpeg-70` under architecture, `motif-poisson` under textile), all on top of the corner rule:

| Option | Motif stability / fidelity | Four runs |
|---|---|---|
| None (1.7.1) | 0.9021 / 0.8861 | 0.923, 0.955, 0.971, 0.970 |
| Dark and light levels as medians over 3 px | 0.9016 / 0.8859 | 0.923, 0.941, 0.960, 0.970 |
| Monotone profile check (drop over 0.1 of the contrast), band border instead | 0.9022 / 0.8859 | unchanged |
| Monotone profile check, no move | 0.8998 / 0.8848 | unchanged |
| 5-tap mean over measured samples only | 0.9033 / 0.8869 | 0.922, 0.990, 0.993, 0.977 |
| No placement | | 0.915, 0.980, 0.985, 0.983 |

The last placement option restores the JPEG runs, but it moves every sample next to a measured one fully: line stability and fidelity fall 0.003, nodes rise 7% and `corners-curves` gains a corner, so it was not taken. The residual on `motif-jpeg-50` under architecture (0.955 against 0.979 in 1.5.0) is at the triangle's lower right corner: the junction samples are not placed (their band reaches the search limit or has no contrast) while their neighbours move 1.5 px, and architecture's fit tolerance of 3 px then picks a different vertex there on the clean and the noisy trace.

Benchmark, web, 1.7.0 -> 1.7.1 (312 Phase 0 runs; colour over its 10 runs):

| Family | Stability | Fidelity | PSNR out | Runs losing PSNR | Nodes | SVG bytes |
|---|---|---|---|---|---|---|
| lines | 0.9540 -> 0.9538 | 0.8890 -> 0.8890 | 35.343 -> 35.343 | 0 -> 0 of 91 | 149.4 -> 149.6 | 2,941 -> 2,944 |
| motif | 0.8987 -> 0.9021 | 0.8793 -> 0.8861 | 39.324 -> 39.324 | 0 -> 0 of 91 | 149.6 -> 149.7 | 3,149 -> 3,151 |
| texture | 0.8967 -> 0.8966 | 0.5183 -> 0.5182 | 36.498 -> 36.498 | 0 -> 0 of 91 | 396.9 -> 397.2 | 6,814 -> 6,819 |
| colour | IoU 0.9712 -> 0.9712 | dE00 1.0521 -> 1.0512 | | | 195.5 -> 195.5 | 5,577 -> 5,575 |

Over all line-mode runs: lines 0.9597 / 0.8915 -> 0.9596 / 0.8914, motifs 0.9042 / 0.8812 -> 0.9089 / 0.8894, textures 0.9046 / 0.5171 -> 0.9046 / 0.5170. 135 runs change; the largest single loss against 1.7.0 is `texture-gauss-20` under architecture, stability -0.007. `motif-jpeg-50`, `motif-jpeg-70` and `motif-chroma-10` under architecture read 0.955, 0.971 and 1.000 (0.872, 0.888 and 0.904 in 1.7.0). Both engines agree on all 400 runs: nodes, paths, SVG bytes and peak bytes are identical, and the largest score difference is 1e-6 dB of PSNR out.

The 10 largest single-run losses against 1.5.0, before (1.7.0) and after (1.7.1):

| 1.7.0 | 1.7.1 |
|---|---|
| `motif-jpeg-50` architecture, stability -0.107 | `motif-gauss-20` textile, stability -0.077 |
| `motif-jpeg-70` architecture, stability -0.090 | `motif-poisson` textile, stability -0.030 |
| `motif-chroma-10` architecture, stability -0.080 | `motif-jpeg-50` architecture, stability -0.025 |
| `motif-gauss-20` textile, stability -0.077 | `lines-light-gradient` logo, stability -0.022 |
| `motif-gauss-20` architecture, stability -0.042 | `motif-gauss-10` textile, stability -0.019 |
| `motif-poisson` textile, stability -0.030 | `lines-gauss-20` sculpture, stability -0.018 |
| `lines-light-gradient` logo, stability -0.022 | `motif-jpeg-30` jewellery, stability -0.016 |
| `motif-gauss-10` textile, stability -0.019 | `lines-gauss-20` logo, stability -0.016 |
| `lines-gauss-20` sculpture, stability -0.018 | `motif-poisson` jewellery, stability -0.014 |
| `motif-jpeg-30` jewellery, stability -0.016 | `lines-jpeg-50` default, stability -0.013 |

Runs more than 0.05 below 1.5.0: 4 -> 1.

Mean signed distance from the traced edges to the drawn edges on the `motif-edges` fixture (its clean-line style with each subject), in px, 1.7.0 -> 1.7.1: default 0.033 -> 0.033, painting 0.039 -> 0.039, pottery -0.019 -> -0.019, textile -0.111 -> -0.111, jewellery 0.077 -> 0.077, sculpture -0.067 -> -0.067, architecture 0.049 -> -0.002, sketch 0.019 -> 0.019, photo 0.033 -> 0.033, wood carving -0.074 -> -0.074, stone carving 0.027 -> 0.027, metalwork 0.066 -> 0.066; logo traces no paths in either. Corners on the fixtures are unchanged: `corners-curves` 1, `gentle-curves` 0, `tight-turns` 12, `pen-hooks` 30, `brush-stroke` 62; self-crossing pen outlines 0. Only `motif-edges` under architecture keeps more of its shapes' corners, 8 instead of 5.

## Engine 1.7.2: the last open benchmark items (2026-12-12)

Engine 1.7.2 closes two of the four items 1.7.1 left open and measures the other two. Both changes are in both languages, written the same way.

**A pinned bilateral keeps the spatial sigma of the bilateral rung.** `texture-gauss-20` read SSIM 0.8858 against Phase 0's 0.9018. The Auto rung was not the cause: the subjects that run Auto there (default, sketch, textile, wood and stone carving) read 0.978, above Phase 0. The loss was in the subjects that pin BILATERAL (architecture 0.872, painting, metalwork, pottery and sculpture 0.909, photo 0.906; Phase 0 0.95 to 0.96). Their measured noise lies above Auto's bilateral rung (s >= 6), and the rung's spatial term, sigmaSpace = 1 + s/4, kept growing with it, to 3.3 to 4.5 px, which blurs the texture. Now the spatial term stops at the top of the rung: sigmaSpace = 1 + min(f, `noise.bilateralBelow`)/4, at most 2.5 px, and the range, 2.5 f / 255, still grows with the noise. That matches the measured behaviour of the bilateral filter (Zhang and Gunturk, 2008): the best spatial sigma hardly depends on the noise level, and the best range sigma is proportional to it. Auto's own bilateral rung (s < 6) is unchanged, and so is the median-plus-bilateral rung's median. A cap at s = 4 (2 px) was measured too: `texture-gauss-20` 0.9039, but line SSIM fell 0.0025 and motif SSIM 0.0033, so the rung's own top was kept.

**A long blob is a stroke, not dust.** `motif-gauss-20` under textile read stability 0.923 (1.000 in 1.5.0). Rasterised, the noisy trace lost the triangle's base. The base edge reaches the BLOBS stage intact, but as its own component (194 px, about 106 px long), and the noise term of the dust size (1.6) had raised textile's 160 px to 510 px (effective noise 21.5), so it was dropped as dust. The dust size grows with the noise because noise specks grow in area; a stroke broken off by the noise grows in length. Now, in both engines, a blob under the noise-scaled size A is kept when its area is at least the noise-free size (the same formula with s = 0) and the long side L of its bounding box satisfies L^2 >= 16 A, that is, it is at least four sides of a square of the noise-scaled dust area long (`Noise.keepsStroke`, constant `noise.despeckleLineSides` 4; integer arithmetic, exact in both languages). When the noise did not raise the dust size, nothing changes. Measured with one, three, four and six sides: one side (L^2 >= A) restored the run but kept noise worms under logo and textile, and four runs fell more than 0.05 below 1.5.0; three and four sides restored it with no such run, and four changed fewer other runs; six sides did not restore it.

**Measured and not taken: interpolating unmeasured shifts.** Under architecture, `motif-jpeg-50` read 0.955 (0.979 in 1.5.0), and 1.7.1 put it down to junction samples that edge placement cannot measure while their neighbours move. Their shift was interpolated from the measured samples along the path (by arc length, `sqrt` of the chords in double): with a sample whose sides are symmetric counted as measured at zero, motif stability rose 0.0010 and fidelity 0.0016, but the run moved only to 0.956, and the pen outlines changed: `brush-stroke` 62 corners became 79 (60 with interior gaps only, 79 with gaps of at most five samples) and `motif-edges` under sketch 89 became 134. Counting symmetric samples as unmeasured lowered line stability 0.0057. Rasterised, the remaining difference on `motif-jpeg-50` lies along whole sides, the rectangle's right and bottom edges and the triangle's base 1.5 to 2 px apart between the clean and the JPEG trace, not at the junction. Edge placement is unchanged.

**Measured and not taken: a JPEG estimate from the pixels.** On `lines-jpeg-30` the luma estimate reads 1.3, under Auto's first rung, because the ringing sits beside the strokes. A quantisation step can be recovered from decoded pixels: in each 8x8 block the DCT coefficients of a JPEG lie on multiples of the step (the largest q with 12 mean(r^2)/q^2 < 0.25 over coefficients of at least q/2). It finds the bench's JPEG tables on every motif and texture variant (in R, G and B, which the bench quantises separately; in Y on real JPEG files) and never on a clean or noisy one, but not on `lines-jpeg-30`: every block with a stroke rings past 255 on white paper and is clipped, and the unclipped blocks hold no coefficient that large. The tables in the file itself would settle it, but they would have to be carried from the web and Android decoders to the engine, and only when the decode was neither resized nor rotated (see "Still open").

Benchmark (web; 312 Phase 0 runs per family, and all 130 line-mode runs of each family):

| Family (runs) | Version | PSNR out | SSIM out | Stability | Fidelity | Runs losing PSNR | Nodes | SVG bytes |
|---|---|---|---|---|---|---|---|---|
| lines, 312 Phase 0 runs | 1.7.1 | 35.343 | 0.9540 | 0.9538 | 0.8890 | 0 of 91 | 149.6 | 2,944 |
| lines, 312 Phase 0 runs | 1.7.2 | 35.362 | 0.9530 | 0.9537 | 0.8887 | 0 of 91 | 149.8 | 2,947 |
| motif, 312 Phase 0 runs | 1.7.1 | 39.324 | 0.9423 | 0.9021 | 0.8861 | 0 of 91 | 149.7 | 3,151 |
| motif, 312 Phase 0 runs | 1.7.2 | 39.326 | 0.9411 | 0.9066 | 0.8897 | 0 of 91 | 149.5 | 3,149 |
| texture, 312 Phase 0 runs | 1.7.1 | 36.498 | 0.9565 | 0.8966 | 0.5182 | 0 of 91 | 397.2 | 6,819 |
| texture, 312 Phase 0 runs | 1.7.2 | 36.906 | 0.9613 | 0.8989 | 0.5175 | 0 of 91 | 397.4 | 6,818 |
| lines, all 130 line-mode runs | 1.7.1 | 33.117 | 0.9530 | 0.9596 | 0.8914 | 0 of 117 | 140.9 | 2,808 |
| lines, all 130 line-mode runs | 1.7.2 | 33.131 | 0.9522 | 0.9595 | 0.8912 | 0 of 117 | 141.1 | 2,810 |
| motif, all 130 line-mode runs | 1.7.1 | 36.860 | 0.9450 | 0.9089 | 0.8894 | 0 of 117 | 137.4 | 2,953 |
| motif, all 130 line-mode runs | 1.7.2 | 36.861 | 0.9441 | 0.9124 | 0.8922 | 0 of 117 | 137.2 | 2,951 |
| texture, all 130 line-mode runs | 1.7.1 | 36.571 | 0.9555 | 0.9046 | 0.5170 | 0 of 117 | 390.9 | 6,749 |
| texture, all 130 line-mode runs | 1.7.2 | 36.888 | 0.9592 | 0.9064 | 0.5164 | 0 of 117 | 391.1 | 6,748 |

Colour regions do not run either rule: IoU 0.9712, dE00 1.0512, 195.5 nodes, 5,575 bytes, unchanged. No run loses PSNR. 50 runs change; the largest single losses against 1.7.1 are stability on `lines-poisson` under architecture (-0.024) and fidelity on `texture-gauss-20` under painting (-0.020) and `lines-gauss-20` under architecture (-0.016). No run is more than 0.05 below 1.5.0 (one in 1.7.1). Line SSIM falls 0.0010 and motif SSIM 0.0012: under architecture, photo and painting the narrower bilateral leaves a little more noise on `lines-gauss-20`, `lines-poisson`, `motif-gauss-20` and `motif-poisson` (at most -0.011 on one run), and PSNR rises on lines by 0.019 dB. Both engines agree on all 400 runs: nodes, paths, SVG bytes and peak bytes are identical, and the largest score difference is 1e-6. `regenerate.py` wrote 52 expectations, which both engines meet; two moved, `line-gauss-20@metalwork` and `bench-texture-poisson@architecture`, both from the capped spatial sigma.

Per variant, 1.7.1 -> 1.7.2 (means over the 13 line-mode presets; one value where nothing moved):

| Variant | PSNR out | SSIM out | Stability | Fidelity | Nodes | SVG bytes |
|---|---|---|---|---|---|---|
| `lines-chroma-10` | 39.542 | 0.9870 | 0.9862 | 0.9019 | 104.7 | 2,250 |
| `lines-clean` | - | - | - | 0.9031 | 110.3 | 2,323 |
| `lines-gauss-10` | 39.390 -> 39.419 | 0.9669 -> 0.9668 | 0.9721 | 0.8992 -> 0.8995 | 112.6 -> 112.7 | 2,361 |
| `lines-gauss-20` | 28.850 -> 28.901 | 0.9011 -> 0.8979 | 0.9148 -> 0.9145 | 0.8458 -> 0.8439 | 244.5 -> 244.8 | 4,542 -> 4,545 |
| `lines-gauss-5` | 44.935 | 0.9865 | 0.9771 | 0.9010 | 109.1 | 2,292 |
| `lines-jpeg-30` | 32.467 | 0.9668 | 0.9648 | 0.9057 | 137.7 | 2,673 |
| `lines-jpeg-50` | 35.099 | 0.9774 | 0.9784 | 0.9048 | 122.2 | 2,474 |
| `lines-jpeg-70` | 38.147 | 0.9858 | 0.9771 | 0.9017 | 114.5 | 2,352 |
| `lines-light-gradient` | 11.106 | 0.9122 | 0.9732 | 0.9006 | 107.6 | 2,282 |
| `lines-poisson` | 28.515 -> 28.562 | 0.8932 -> 0.8895 | 0.8925 -> 0.8917 | 0.8504 -> 0.8501 | 245.5 -> 247.0 | 4,532 -> 4,553 |
| `motif-chroma-10` | 41.540 | 0.9846 | 0.9679 | 0.9124 | 86.5 | 2,137 |
| `motif-clean` | - | - | - | 0.9146 | 96.9 | 2,292 |
| `motif-gauss-10` | 40.313 -> 40.340 | 0.9376 -> 0.9374 | 0.8694 -> 0.8695 | 0.8699 | 145.4 -> 143.5 | 3,116 -> 3,086 |
| `motif-gauss-20` | 31.308 -> 31.299 | 0.8537 -> 0.8494 | 0.8123 -> 0.8345 | 0.8245 -> 0.8481 | 275.9 -> 277.4 | 5,086 -> 5,120 |
| `motif-gauss-5` | 46.555 | 0.9767 | 0.9277 | 0.8828 | 116.6 | 2,660 |
| `motif-jpeg-30` | 39.750 | 0.9853 | 0.9758 | 0.9155 | 87.4 | 2,132 |
| `motif-jpeg-50` | 41.854 | 0.9909 | 0.9742 | 0.9141 | 86.1 | 2,174 |
| `motif-jpeg-70` | 44.287 | 0.9943 | 0.9173 | 0.9169 | 86.1 | 2,174 |
| `motif-light-gradient` | 14.929 | 0.9246 | 0.8975 | 0.8927 | 89.5 | 2,187 |
| `motif-poisson` | 31.202 -> 31.199 | 0.8575 -> 0.8537 | 0.8382 -> 0.8469 | 0.8506 -> 0.8555 | 303.2 -> 301.6 | 5,576 -> 5,551 |
| `texture-chroma-10` | 57.239 | 0.9995 | 0.9760 | 0.5182 | 355.0 | 6,208 |
| `texture-clean` | - | - | - | 0.5185 | 355.7 | 6,254 |
| `texture-gauss-10` | 36.081 -> 36.553 | 0.9545 -> 0.9581 | 0.8802 -> 0.8842 | 0.5116 -> 0.5112 | 419.7 -> 416.7 | 7,075 -> 7,040 |
| `texture-gauss-20` | 31.151 -> 32.298 | 0.8858 -> 0.9031 | 0.8372 -> 0.8455 | 0.5180 -> 0.5137 | 486.5 | 7,968 -> 7,942 |
| `texture-gauss-5` | 40.417 | 0.9801 | 0.9232 -> 0.9239 | 0.5154 -> 0.5148 | 369.5 -> 369.6 | 6,487 -> 6,489 |
| `texture-jpeg-30` | 36.151 | 0.9814 | 0.9196 | 0.5198 | 386.6 | 6,821 |
| `texture-jpeg-50` | 38.168 | 0.9881 | 0.9298 | 0.5216 | 359.9 | 6,361 |
| `texture-jpeg-70` | 40.841 | 0.9928 | 0.9382 | 0.5194 | 360.8 | 6,299 |
| `texture-light-gradient` | 16.410 | 0.9045 | 0.8894 | 0.5062 | 376.5 | 6,726 |
| `texture-poisson` | 32.680 -> 33.914 | 0.9124 -> 0.9254 | 0.8478 -> 0.8512 | 0.5216 -> 0.5207 | 439.2 -> 443.6 | 7,287 -> 7,335 |

The four single runs, 1.7.1 -> 1.7.2: SSIM of `lines-jpeg-30` 0.9668 -> 0.9668 (Phase 0 0.9859) and `texture-gauss-20` 0.8858 -> 0.9031 (Phase 0 0.9018); stability / fidelity of `motif-gauss-20` under textile 0.923 / 0.921 -> 0.973 / 0.995 and `motif-jpeg-50` under architecture 0.955 / 0.995 -> 0.955 / 0.995.

Corners on the fixtures are unchanged (`corners-curves` 1, `gentle-curves` 0, `tight-turns` 12, `pen-hooks` 30, `brush-stroke` 62; self-crossing pen outlines 0), and so is the inset on `motif-edges` under every subject (the clean fixture measures no noise, so neither rule runs).

`update_baseline.py` rewrote `spec.json` from the `resources` block to the end, so since the `learned` block followed it, every refit failed its own round-trip check. It now keeps the keys after `resources` as they are.

## True-scale export (2.4, 2026-12-12)

A trace can be written at its real size when the photo it came from was measured. `trueScale.ts` and `TrueScale.kt` hold the rule; the writers take one number, `mmPerPx`, in millimetres per working pixel.

### The scale and the plane it was measured in

- A measurement gives `PhotoScale { mmPerPx, plane }`. `PHOTO` means millimetres per pixel of the photo as measured; `RECTIFIED` means millimetres per pixel of a perspective-rectified frame.
- The way from the measured photo to the working pixels is a list of `FrameStep`s in order: `crop` (crops and quarter turns move pixels without resizing them), `resize(factor)` (output pixels per input pixel, for example the app's decode cap), and `rectify` (a perspective warp, in the app or the engine's own PERSPECTIVE stage).
- `workingScale(scale, steps)` walks the list. A `resize` divides the scale by its factor. A `rectify` refuses a `PHOTO` scale, because a homography stretches each part of the photo by a different amount, so one number measured on the photo is wrong almost everywhere on the rectified frame. A `RECTIFIED` scale is valid only in the plane made by the last `rectify` step: the steps before it are skipped, and without such a step it is refused. A refused scale is `null` and the export is not to scale.
- `engineSteps(result.rectified)` appends the engine's own part. `TraceResult.rectified` is true when PERSPECTIVE changed the frame. The engine's DOWNSCALE needs no step: ASSEMBLE scales the paths back to the frame, so the document is already in the pixels the scale refers to.
- With no valid scale, `mmPerPx` is `null` and the writers keep the working pixels: the SVG has no `mm` size, PDF and EPS draw 1 px as 1 pt, and the DXF has no `$INSUNITS`.

### What each writer does with it

- SVG: `width` and `height` are `svgNumber(px · mmPerPx, 2)` followed by `mm`; the viewBox stays in working pixels; coordinates go through the 2.5 hook, so their step is at most 0.01 mm.
- DXF: `$INSUNITS` is 4 (millimetres), `$EXTMAX` and every vertex are multiplied by `mmPerPx`, and filled shapes (colour regions) are flattened at 0.1 mm, that is `0.1 / mmPerPx` working pixels. Strokes keep the pixel tolerance.
- PDF and EPS: the page is `pointsFromMm(px · mmPerPx)` with 1 mm = 72/25.4 pt, and the drawing is scaled into it by `k = pointsFromMm(mmPerPx)`, written to 6 decimals so the drawing fills the page to well under 0.01 mm. The EPS `%%BoundingBox` is the page rounded to 3 decimals and then up.
- `ExportOptions.mmPerPx` carries it. Under a scale, `ExportOptions.scale` does not apply to vector exports, because the scale already fixes the physical size; `width` and `height` size raster exports only, in both engines.

### Export fixes (2026-12-12)

- **PDF colours.** The web PDF writer did not mask each channel to a byte, so opaque black was written as `256 65536 16777216 RG` and readers clamped it to white: black line art was invisible on a white page. This dated from 2026-08-23. Every channel is now masked, scaled or not.
- **EPS matrix.** The unscaled EPS wrote `1 0 0 -1 0 h concat`; `concat` takes an array, so a strict interpreter stopped there. It now writes `[1 0 0 -1 0 h] concat`, as the scaled path does.
- **DXF linetype.** Every layer names the `CONTINUOUS` linetype, and the TABLES section had no LTYPE table to define it. The LTYPE table now comes before the LAYER table, as R12 lists them.
- **Kotlin writers.** The unscaled Kotlin PDF, EPS and DXF writers were separate implementations: the page was sized at `ExportOptions.dpi` (300 by default, so 1 px was 0.24 pt), and the DXF converted pixels to millimetres at that dpi and declared `$INSUNITS` 4, a size nobody had measured. `PdfWriter`, `EpsWriter` and `DxfWriter` are now the ports of the web writers for both paths (`VectorExport.prepare` applies `scale` and `background` as `prepareVectorDoc` does), so an unscaled export is the same file on the web and on Android.

### Conformance

- `trace-engine/conformance/exports.json` holds two documents in the project format (line art with lines, cubics and a quad; colour regions with a compound path), six export cases, and three traced cases that compose a scale through the steps above. The physical sizes are written by hand: for example 160 × 120 px at 1.3125 mm/px must give `width="210mm"`, MediaBox `0 0 595.276 446.457`, BoundingBox `0 0 596 447` and `$EXTMAX` 210.000000, 157.500000.
- `expected/exports.json` records the sha256 of every format for every case. Both runners (`e2e/trace-exports-unit.spec.ts` and `ExportConformanceTest`) check all of them, scaled and unscaled, and the physical sizes, so the two engines write the same bytes for every vector format.
- `e2e/trace-exports-unit.spec.ts` and `PdfWriterTest`, `EpsWriterTest` and `DxfWriterTest` also check the structure of every file: each PDF xref entry is 20 bytes and points at its object, `startxref` points at the table and the stream `/Length` counts the content; the EPS DSC header comes first and closes, the `%%BoundingBox` is the `%%HiResBoundingBox` rounded up, the matrix is an array and `gsave` and `grestore` balance; the DXF is code and value pairs, its sections, tables and polylines close, and every linetype a layer names is defined. Every colour channel in PDF and EPS lies between 0 and 1.
- Fixture coordinates are dyadic, so Float and double hold the same values, and the true-scale arithmetic is done in double in the same order in both languages.
- `regenerate.py` runs both runners.

## Changing engine behaviour safely

1. Change both engines in the same pull request.
2. Run `python trace-engine/conformance/regenerate.py`. It writes new expectations from the web
   engine into a temporary folder, runs the Kotlin runner against them
   (`TRACE_CONFORMANCE_EXPECTED`), and replaces `expected/` only if Kotlin passes. If Kotlin fails,
   nothing is written. Make Kotlin agree first.
3. Run `python scripts/tools/trace_engine_manifest.py` and recapture the parity records. The
   manifest fingerprints the conformance files as well as the engines.
4. A new fixture goes into `FIXTURE_LIST` in `generate_inputs.py`. Run it, then regenerate.
5. Record the decision in this file. Never widen a tolerance or add known drift to make a change
   pass; the pairing check refuses new drift.

CI enforces this. Any change under `trace-engine/**`, `frontend/lib/trace/**` or `android/**` starts
the Android build, which runs the Kotlin runner, and Checks runs on every pull request, with the
manifest check, the pairing check and the web runner. `scripts/tools/trace_engine_pairing.py` fails
when either runner is missing, skips tests or doesn't read the fixture list and the contract, when the
two stage lists differ, when a fixture has no input or expectation or an expectation was written for
other stages, when the inputs no longer match their generator, and when a pull request adds known
drift.

## Shared by both portals

designer-portal holds the one engine. documentation-portal (the Field Repository) runs a byte-for-byte
copy of it, made by `python scripts/sync_trace_engine.py --to <documentation-portal checkout>` run from
designer-portal. Nobody edits the copy: a change is made in designer-portal and synced.

The copy covers:

| Part | Paths |
|---|---|
| Web engine and worker | `frontend/lib/trace/**`, including the client glue `traceClient.ts`, `imageEdit.ts`, `imageEdit.worker.ts` and `imageEditClient.ts` |
| Kotlin engine and its tests | `android/core-imaging`, `android/core-vector`, `android/core-pipeline`, `android/core-export` (sources, tests and `build.gradle.kts`) |
| Spec, golden and conformance | `trace-engine/**` (spec, presets golden, `MANIFEST.txt`, fixtures, expectations, tolerances, generators) and `docs/fixtures/*.json`, which the Kotlin parity test reads |
| Tools | `scripts/tools/trace_engine_spec.py`, `trace_engine_manifest.py`, `trace_engine_pairing.py` and `scripts/sync_trace_engine.py` itself |
| Web runners | `frontend/e2e/trace-conformance-unit.spec.ts`, `trace-engine-presets-unit.spec.ts`, `trace-engine-unit.spec.ts` |
| Parity test and this document | `backend/tests/test_trace_engine_parity.py`, `docs/TRACE_ENGINE.md` |

The client glue is shared too. The two portals' copies differed only in seven user-facing sentences,
each pinned by that portal's tests; designer-portal's wording was kept and documentation-portal's tests
now expect it.

`shared/trace-engine.sha256` pins every copied file by SHA-256 (line endings normalised to LF) and is
identical in both repositories. The sync rewrites it in both, deletes files under the shared directories
that designer-portal doesn't have, and checks the copy against it before returning. It can be run again
at any time; the engine will keep changing, and the last sync happens at release.

Drift fails CI in both repositories:

- `Shared-file manifests` runs `scripts/sync_trace_engine.py --check`, which fails when a listed file
  differs, is missing, or a new file appears under a shared directory.
- `backend/tests/test_trace_engine_parity.py` checks the same in the backend suite and, in
  `Questionnaire parity (both portals)`, compares the manifest with the other portal's checkout.
  `scripts/ci/peer_checkout.sh` already fails when a file under `shared/` differs from the peer's, so
  the parity step only warns when the peer's checkout has no manifest yet (a pull request into a
  feature branch is compared with the other portal's `main`).
- Both repositories run the manifest and pairing checks, the generated-file check, both conformance
  runners and the presets golden in their Checks and Android build workflows.

Each portal keeps its own screens. Both read the generated spec, so every setting appears on all four
clients with the same labels, groups and ranges:

| | designer-portal | documentation-portal |
|---|---|---|
| Web settings and stages, under `frontend` | `components/sketches/upload/traceParamTable.ts`, `traceStages.ts` | `components/trace/traceParamTable.ts`, `traceStages.ts`, `TracePanel.tsx` |
| Android settings and stages, under the app's `ui` package | `designworkshop/DwSketchTraceParams.kt`, `DwSketchTraceStages.kt`, `DwTraceKotlinPresets.kt` | `trace/TraceEngineParams.kt`, `TraceStages.kt`, `TracePresets.kt`, `TraceEnginePresets.kt` |

### Page straightening

Straightening a photographed sheet is engine code in `com.offlinetracer.imaging`, so both Android apps
run one copy:

- `PageCornerGuess.guess(PageGrey)` finds the sheet's four corners on a small preview, or returns
  nothing when the bright region doesn't fill its quad, is too small, lacks edge support or contrast.
- `PageRectify` orders the corners, solves the homography, warps the plane to the sheet's size
  (`rectifyPlane`) and, for designer-portal's plate, binarises it with Sauvola (`makePlate`, which
  answers `Done`, `NotASheet` or `Collinear`).

The engine holds no user-facing wording. designer-portal's sketch rectify field keeps its own types and
sentences: `DwSketchRectify` and `dwGuessSheetCorners` convert to the engine's types and delegate, with
behaviour unchanged (the engine tests repeat the app tests' numbers). documentation-portal's Android
trace crop panel offers "Straighten the page": the engine guesses the corners on the preview, the
straightened page replaces the photograph for the crop and the trace, "Undo straightening" returns to
the original, and the trace notes record the straightened size. The pipeline's own `perspective` stage
is separate and unchanged.

## Manifest

The two vendoring manifests, UPSTREAM-MANIFEST.txt beside the web engine and
UPSTREAM-MANIFEST-KOTLIN.txt under android, are replaced by one: `trace-engine/MANIFEST.txt`. It holds the
SHA-256 of every engine file in both languages, of the golden and of the conformance fixtures,
expectations and tolerances. Line endings are normalised to LF
before hashing, so a Windows checkout and CI agree. Write it with
`python scripts/tools/trace_engine_manifest.py` and verify it with `--check`. Its own SHA-256 is the
`engineManifestSha256` that every parity record carries. Recapture the records after an engine change
with `TRACE_PARITY_CAPTURE=1 npx playwright test e2e/trace-parity-unit.spec.ts` in designer-portal's `frontend`.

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

## Safety limits, memory and the benchmark (2026-12-11)

Every number in this section lives in the `resources` section of `trace-engine/spec.json`. The
generator writes it into `RESOURCES` in `spec.generated.ts` and into `ResourceSpec.kt` in
core-pipeline. Both engines read it through `engine/resources.ts` and `Resources.kt`, which hold the
same functions under the same names.

### Pixel cap at decode time

The security review (F3) found that the pixel cap was applied only after a full-resolution decode.
Both apps now read the image's size from its header and refuse an oversized image before anything is
decoded.

- **Web.** `frontend/lib/trace/imageDecode.ts` reads the first `decode.headerBytes` (256 KB) of the
  file. It reads the size of a JPEG (with the EXIF orientation applied), PNG, GIF, BMP, WebP, HEIC or
  AVIF image (the HEIC and AVIF size comes from the `ispe` and `irot` boxes). `decodeAtWorkingSize`
  refuses an image that is over the cap. It then calls `createImageBitmap` with `resizeWidth` and
  `resizeHeight`, so the browser decodes straight to the working size. Both portals' `decodeToPixels`
  call it. When the header can't be read, the image is refused with `decode.unreadable`.
- **Android.** Both apps' decode code (`dwTraceDecodeForTrace` in designer-portal's
  `DwSketchTrace.kt` and `traceDecodeForTrace` in documentation-portal's `TraceImageDecode.kt`) first
  reads the bounds. It refuses an image that is over the cap, then decodes with `inSampleSize`.
- **The cap** is 100,000,000 pixels (`decode.maxSourcePixels`) or 32,768 px on either side
  (`decode.maxSourceEdge`). The refusal names the image's size and asks for a copy no larger than
  8,000 px on the long side (`decode.tooLarge`, `decode.suggestedLongEdge`). `decodeRefusal(width,
  height)` builds that sentence in both languages.

### Working-set accounting

Both pipelines count the large buffers that each stage holds at once, using one set of rules:

- **What a buffer costs.** An RGBA image is 4 bytes a pixel, a grey image 4 and a mask 1. Vector
  output costs 32 bytes a node (`workingSet.bytes`).
- **How long a buffer lives.** A stage's output is held until its last reader (`workingSet.lastReader`).
  The source is held for the whole run, the frame until downscale, and the processed grey and the final
  mask until assemble. The live set is keyed by object identity, so a stage that returns its input
  adds nothing.
- **Scratch.** Each stage adds bytes per pixel of its frame (`workingSet.scratch`, keyed by stage and by
  variant: the edge engine, the denoise mode, the matte mode, or `on`). The frame is one of four
  (`workingSet.frames`): the classifier proxy, the source, the scaled image or the working image. Scratch
  counts only when the stage did some work.
- **Stage peak.** A stage's peak is the bytes still live after its output is added, plus its scratch.
  `StageResult.peakBytes` records it for every stage and `TraceResult.peakBytes` records the largest.

This is a model of the canonical pipeline, not a heap measurement. It is deterministic, and the
conformance runners compare `peakBytes` exactly, stage by stage, on all 17 fixtures. To make the two
languages hold the same buffers, one change was needed: the web bridge stage now keeps its input mask
when bridging adds no pixel, as Kotlin already did. No output changed.

### Timing

Both engines record the elapsed milliseconds of every stage (`StageResult.millis`). The worker passes
`millis` and `peakBytes` to the client. The conformance records never include timings, because they are
measurements and not part of the contract. The bench reports them and does not gate on them.

### The memory model and its fit

Admission predicts a run's peak before it starts, from the source pixels S, the working pixels W (the
source scaled to `workingLongEdge`) and the edge engine:

    peak = margin x (4 x S + max(perProxyPixel x min(S, 512 x 512), perWorkingPixel[engine] x W))

| Term | Value | Fitted from |
|---|---|---|
| perSourcePixel | 4 | the source image, held for the whole run |
| perProxyPixel | 44 | the orient stage (classifier) over its 512 px proxy |
| perWorkingPixel | CANNY 40, ADAPTIVE 40, LOG 40, XDOG 40, FDOG 56, MODEL 56 | every other stage |
| margin | 1.5 | allowance for the runtime above the logical bytes |

The fit is the upper envelope over a sweep of 17 conformance fixtures by 6 edge engines (102 runs):
for each engine, the largest `(stagePeak - 4 x S) / W` over every stage except orient, rounded up. So
every fixture's accounted peak is at or below the model before the margin. MODEL falls back to FDOG
when no model is installed, so it carries FDOG's figure. The sweep is stored in `baseline.json`
(`memorySweep`), and `update_baseline.py --check` fails CI when `spec.json` is not its fit. The model
replaces the guessed 152/51/42/40 bytes per pixel. For example, a 1600 x 1200 trace was 317 MB on
CANNY and 112 MB on FDOG under the old figures. It is now about 121 MB on CANNY and 165 MB on FDOG,
before the Android additions below.

- **Android** (both apps) refuses when bitmap + model + result does not fit into the heap minus the
  reserve. The bitmap is 4 bytes a source pixel (`admission.androidBitmapBytesPerPixel`), the result
  is 24 MiB and the reserve is 32 MiB (`admission.androidResultBytes`, `admission.androidReserveBytes`).
- **Web** (both portals, in the shared `Tracer.trace`) refuses before posting to the worker. The budget
  is `navigator.deviceMemory` x 0.25, capped at 2 GiB. A browser that doesn't report `deviceMemory`
  gets the conservative default of 1 GiB. `admissionRefusal(width, height, params)` is exported for
  the UI.
- **Wording.** Both clients use one sentence (`admission.refusal`): "This trace needs about {need} MB
  of memory and this device has about {have} MB free, so it was not started. Lower the trace
  resolution, choose another edge engine, or close other apps and tabs."

### Benchmark harness (trace-engine/bench)

- **Set.** `generate.py` is standard-library Python and reuses the conformance generator. It writes 24
  images and 3 truth masks to `set/` (2.5 MB) and the list to `set.json`. There are three families
  (line drawing, flat-colour motif, wood texture with a drawing on it), each clean, with Gaussian noise
  (sigma 5, 10 and 20), with Poisson noise, and JPEG-like at quality 30, 50 and 70 (an 8x8 DCT with the
  standard luminance table). Run `--check` to regenerate the set and compare it with the committed one.
- **Runners.** The web runner is `frontend/e2e/trace-bench-unit.spec.ts` and the Kotlin one is
  `android/core-pipeline/src/test/java/com/offlinetracer/pipeline/BenchTest.kt`. They trace every
  image with the default style and with the 12 subject presets, which makes 312 runs per engine.
- **Metrics.**
  - Fidelity is the edge F-score at 2 px between the rasterised trace and the truth (the ink for
    drawings, the boundary of the ink for motifs).
  - Stability is the same F-score between the traces of the clean and the noisy image.
  - PSNR and SSIM (7 x 7 window) compare the noisy image's grey and denoised stages with the clean
    image's grey, as `psnrIn` / `psnrOut` and `ssimIn` / `ssimOut`.
  - Efficiency is the nodes, paths, SVG bytes, the peak working set, and the peak and milliseconds of
    every stage.
- **Baseline and gate.** `baseline.json` holds every deterministic metric per run for each engine,
  plus the memory sweep.
  - Each runner fails when a metric gets worse by more than its tolerance. The tolerances are 0.01
    for fidelity and stability, 0.05 dB for PSNR, 0.002 for SSIM, 2 % for nodes, paths and bytes, and
    0 % for the peak working set.
  - A change that is better passes. Timings are never gated.
  - Each runner also compares every run with the other engine's run in the baseline, under the
    `bench` block of `TOLERANCES.json`: nodes, paths, SVG bytes and peak bytes exactly, the scores within a
    small tolerance. A drift between the engines fails, even when neither got worse.
  - The web gate runs with the unit specs (Checks). The Kotlin gate runs in `:core-pipeline:test`
    (Android build). The Checks step also runs `generate.py --check` and `update_baseline.py --check`,
    which fails when the committed baseline's two engines differ.
  - Both portals run all of these.
- **Updating the baseline.** Run `python trace-engine/bench/update_baseline.py` from designer-portal.
  It runs both runners, refuses to go on if they differ, rewrites `baseline.json`, refits the memory
  model into `spec.json` and regenerates `spec.generated.ts` and `ResourceSpec.kt`. Commit all of
  them in the same change as the behaviour change that moved them, then sync to documentation-portal.

Baseline means per family (312 runs per engine, 104 per family):

| Engine | Family | Fidelity | Stability | PSNR in -> out | SSIM in -> out | Nodes | SVG bytes | Peak bytes |
|---|---|---|---|---|---|---|---|---|
| web | lines | 0.849 | 0.926 | 33.04 -> 32.23 | 0.810 -> 0.956 | 252.2 | 11,230 | 2,949,120 |
| web | motif | 0.426 | 0.758 | 35.10 -> 37.11 | 0.761 -> 0.940 | 278.8 | 11,619 | 3,168,000 |
| web | texture | 0.481 | 0.888 | 33.93 -> 33.41 | 0.863 -> 0.956 | 935.6 | 33,851 | 3,932,160 |
| kotlin | lines | 0.849 | 0.926 | 33.04 -> 32.23 | 0.810 -> 0.956 | 252.2 | 11,705 | 2,949,120 |
| kotlin | motif | 0.426 | 0.758 | 35.10 -> 37.11 | 0.761 -> 0.940 | 278.8 | 12,112 | 3,168,000 |
| kotlin | texture | 0.481 | 0.888 | 33.93 -> 33.41 | 0.863 -> 0.956 | 935.6 | 35,254 | 3,932,160 |

What the bench found:

- **Denoising.** On line drawings and textures, the denoise stage lowers PSNR, although SSIM rises
  everywhere. Fidelity on motifs and textures is low because the default style traces centre lines,
  not region boundaries. Both are Phase 1 and Phase 2 inputs.
- **Drift outside the fixtures.** 28 of the 312 runs differed between the engines in node or path
  count, mostly under the jewellery (11), metalwork (9) and architecture (4) subject presets. The
  causes are fixed (see "Clearing the preset drift"), and the benchmark now fails on any difference.
- **SVG size.** Both SVG writers write the same bytes since 2026-12-12, so SVG bytes are compared
  across the engines exactly.

### Private corpus (designer-portal only)

The designer-portal workflow `trace-bench-private.yml` runs only when dispatched. It takes three inputs: the
bucket (required, and never written into the repository), the prefix (default `trace-bench/v1/`) and
the region.

1. With `AWS_BACKUP_ACCESS_KEY_ID` and `AWS_BACKUP_SECRET_ACCESS_KEY`, it syncs the prefix into the
   runner's temporary directory, outside the workspace.
2. `prepare_corpus.py` uses Pillow in a throwaway virtual environment. It turns each photo into a
   numbered file at 768 px and adds a twin with sigma 10 noise. The original names are dropped.
3. Both runners measure the corpus. Without ground truth, they report stability and efficiency only.
4. The corpus is deleted, and only the aggregate files (`web-corpus.json`, `kotlin-corpus.json`) are
   uploaded, as the `trace-bench-private` artifact.

No step prints a file name, the job uses no cache, and nothing is committed. The corpus itself is
populated separately.

## Still open

- **Classifier accuracy.** 40 of 43 training items and 16 of 17 held-out items (see "Quality tuning"). The labelled set has no ordinary photographs, so the photograph class is untested.
- **SSIM on `lines-jpeg-30`.** 0.9668 against Phase 0's 0.9859. The JPEG ringing sits beside the strokes, where the noise estimator skips pixels, so it reads 1.3 and Auto leaves the image alone; neither blockiness (1.17) nor a band beside the edges separates it from clean line art, and the quantisation lattice cannot be read from the pixels of line art on white paper (see "Engine 1.7.2"). The JPEG's own quantisation tables would settle it, but they would have to travel from the web and Android decoders to the engine as decode metadata, and only for a decode that was neither resized nor rotated. (`texture-gauss-20`, the other variant, reads 0.9031 since 1.7.2.)
- **Edges under heavy smoothing.** Under wood carving and stone carving the traced motif edges still sit 0.46 and 0.57 px inside the drawn shapes on the clean motif (0.88 px under wood carving at sigma 10), and noisy motifs under jewellery, which has no denoise, 0.80 px; every other subject is within 0.32 px clean (see "Edges on the true edge").
- **`motif-jpeg-50` under architecture.** Stability 0.955 against 0.979 in 1.5.0. Rasterised, the clean and the JPEG traces lie 1.5 to 2 px apart along whole sides (the rectangle's right and bottom edges, the triangle's base), not at the junction 1.7.1 named; interpolating the shift of unmeasured samples moved it to 0.956 and changed the pen-outline corners, so it was not taken (see "Engine 1.7.2"). `motif-gauss-20` under textile, the one run more than 0.05 below 1.5.0 in 1.7.1, reads 0.973 since 1.7.2.
- **Browser decode.** `createImageBitmap` with a resize can still allocate the full image inside some
  browsers. The header cap bounds how large that allocation can be, but not every browser avoids it.
## How this document is kept true

- Two tests check the parameter table, the constants, the style groups and the subject list: the web
  spec checks them against `trace-engine/presets.golden.json`, and `PresetsGoldenTest` checks the
  Kotlin against the same file. A change to either engine that isn't made to both fails one of them.
- The conformance runners hold both engines to the same expectations, and
  `scripts/tools/trace_engine_pairing.py` holds the runners, the stage lists and the known drift to
  each other. Both run in CI.
- `python scripts/tools/trace_engine_manifest.py --check` fails when an engine file changes and the
  manifest isn't rewritten. The parity records then name a different engine, and the parity spec
  fails until they are recaptured.
- The bench runners hold both engines to `trace-engine/bench/baseline.json`, and `update_baseline.py
  --check` holds the memory model in `spec.json` to the baseline's sweep.
- A change of behaviour comes with a new entry under "Reconciliation decisions" or "Still open", in
  the same commit.

## Learned models: runtime and delivery (Phase 3 groundwork, 2026-12-12)

The learned models are delivered and loaded beside the engine, never inside it. Nothing in the web engine (`frontend/lib/trace/engine`), the four Kotlin engine modules or the Python reference (`trace-engine`) names a model or a runtime.

### Exports
- designer-portal's `trace-models-export.yml` workflow exports TEED (`checkpoints/BIPED/5/5_model.pth`, SHA-256 `0322caf7…`) and NAFNet-SIDD-width32 (SHA-256 `89c70e80…`) to ONNX opset 17. Both checkpoints are hash-checked before `torch.load(weights_only=True)`.
- Each export is compared in onnxruntime (CPU, basic optimisation) with PyTorch on fixed inputs, and the run fails outside tolerance.
- The files, a manifest (bytes, SHA-256, opset, tensor names and shapes, source hash, licence note) and the operator config go to `s3://designrepo-media-626159998512/model-artifacts/<artifactId>/<fileName>`. The manifest is `model-artifacts/trace-models-opset17/manifest.json`.
- Both checkpoints are mirrored under `model-artifacts/<model>-source/`, so the pinned hashes stay reproducible if Google Drive changes.

| Artifact | File | Bytes | SHA-256 |
|---|---|---|---|
| `teed-biped-5-opset17` | `model.fp32.onnx` | 254,585 | `040cd759d5a59d4718fd69a07bf555c6341e4a54ef39f449847d1526553777be` |
| `nafnet-sidd-width32-opset17` | `model.fp16.onnx` (FP16-stored weights, FP32 compute) | 58,852,486 | `2ebb2a0b6787aac210c26b7e4fa971bf4bfafa29623d076844b75c3f913f3246` |
| `nafnet-sidd-width32-opset17` | `model.fp32.onnx` | 117,101,466 | `0ab10fb8151ba322de8e750c57991e188ed1781459a71277b73640dddafd30e7` |
| `nafnet-sidd-width32-opset17` | `model.int8.onnx` (dynamic, QUInt8) | 30,657,404 | `f42c034d08b57be5374292ad070e1aee58cd19b21a1bf80f509fb86aeb4868d2` |

The clients offer the first two. The INT8 file lost 0.04 dB PSNR on the fixed synthetic tile, inside the 0.3 dB rule. But that tile is out of distribution for SIDD: the model gains only 0.01 dB on it. The INT8 verdict therefore waits for a real-photo tile.

### Android runtime
- designer-portal's `trace-ort-android.yml` workflow builds onnxruntime 1.32.0 from source:
  - only the operators in `required-operators.config` (generated from the exported models), with ONNX-format loading kept;
  - ABIs arm64-v8a, armeabi-v7a and x86_64.
- The apps package only arm64-v8a for release. `packaging.jniLibs` drops the armeabi-v7a libraries from every build. A release-only variant filter drops x86_64, which debug builds keep for the emulator tests.
- It publishes `model-artifacts/onnxruntime-android-reduced-1.32.0/onnxruntime-android-reduced-1.32.0.aar`, with a JSON beside it holding sizes, the release-APK delta and the sherpa-onnx check.
- Every Android workflow fetches the AAR the way designer-portal fetches sherpa-onnx: `scripts/ci/fetch_trace_runtime.sh` pins its size and SHA-256, reads it with the `MODEL_ARTIFACTS_READ_AWS_*` key, and writes it to the gitignored `android/app/libs/`, where `implementation(":onnxruntime-android-reduced-1.32.0@aar")` picks it up.
- Sessions must use `OptLevel.BASIC_OPT`. Higher levels add fused contrib operators that the reduced build does not contain.
- **sherpa-onnx and ONNX Runtime in one process.** The workflow compares the two AARs and records the result in the AAR's JSON.
  - sherpa-onnx 1.13.8 is the static-link build. For arm64-v8a, armeabi-v7a and x86_64 it ships only `libsherpa-onnx-jni.so`, which exports no `Ort*` symbols, so no library name clashes and no symbol is shared.
  - For 32-bit x86 only, sherpa ships its own `libonnxruntime.so`. The reduced AAR has no x86 build, so that copy never meets ours. The gate offers learned models only where `Build.SUPPORTED_ABIS` lists arm64-v8a; everywhere else the classical engine stays.
  - Android loads each JNI library with `RTLD_LOCAL`, so `libonnxruntime4j_jni.so` resolves `OrtGetApiBase` from its own `DT_NEEDED` `libonnxruntime.so`.
  - The workflow fails if the two AARs ever ship a library under the same ABI path. The instrumented test `DwTraceOrtProbeTest.sherpaAndTheReducedRuntimeShareOneProcess` runs first in its process (name order), so sherpa loads before ONNX Runtime does and TEED runs after both. The other two tests then use the runtime in the same process.
- Sizes (run 48870812405): the AAR is 14,974,950 B, against 59,335,382 B for the stock 1.32.0 AAR. `libonnxruntime.so` plus the JNI library comes to 13,086,544 B (arm64-v8a), 8,466,416 B (armeabi-v7a) and 13,687,096 B (x86_64). The release-APK delta is at most 21,702,361 B: both release ABIs stored uncompressed, plus 149,401 B of classes before R8. AGP's native strip can only lower it. The stock AAR would add about 62 MB.

### Web runtime
- `onnxruntime-web` 1.31.1 is the latest on npm; 1.32.x has not been published there. No bundler sees it. `frontend/lib/trace/models/runtime.ts` names it only as a type and, inside a worker, imports `ort.wasm.min.mjs` or `ort.webgpu.min.mjs` from `/ort/1.31.1/` at run time. The package's default entry points would make Next emit both WASM files (about 44 MB) into `.next/static/media`. `frontend/e2e/trace-models-runtime-unit.spec.ts` enforces this.
- The runtime is self-hosted in two parts (2026-12-12). Whenever Next builds or starts its dev server, `frontend/next.config.ts` copies only the four small loader modules (`ort.wasm.min.mjs`, `ort.webgpu.min.mjs`, `ort-wasm-simd-threaded.mjs`, `ort-wasm-simd-threaded.asyncify.mjs`, about 200 KB) to `/ort/1.31.1/`. The two WASM binaries (14,848,852 B for the CPU build, 28,747,738 B for the WebGPU build) are model artifacts instead: `onnxruntime-web-1.31.1` in `model-artifacts/`, listed beside the models behind the same switch, downloaded through the digest-checked route into the same OPFS store, and handed to ONNX Runtime as `env.wasm.wasmBinary` inside the worker. So no deploy uploads them, and once fetched they work offline from the store. The loader folder is long-cached and gitignored; designer-portal's service worker caches it on first request and precaches nothing.
- There is no third-party CDN at runtime. Neither portal is cross-origin isolated, so the WASM runs on one thread.

### Delivery and the dark switch
- `/api/model-artifacts` generalises the speech-model route, with the same size and SHA-256 check before the first byte and Range resume. It is served from `MODEL_ARTIFACT_DIR`, which falls back to `ASR_MODEL_DIR` in designer-portal.
- Clients offer a model only if the listing has it, its size and digest match their pin, and the device passes the gate:
  - Android: `dwDeviceClass`. TEED needs `SMALL_4GB`; NAFNet needs `MID_6_TO_8GB`. Both need arm64-v8a, the only ABI the apps package the runtime for.
  - Web: a probe. TEED needs WebAssembly and at least 2 GB where `deviceMemory` is reported. NAFNet needs a WebGPU adapter and at least 8 GB where reported.
- `TRACE_IMAGE_MODELS_ENABLED` (backend, default off) keeps both models out of every listing and answers 404 for them. Turn it on only after the owner confirms the weight licences (PHASE3_MODELS.md R2 and R3). While it is off, no screen shows anything about these models.

## Learned models in the engine and the apps (2026-12-12)

Lane P3-engine wires the two models into both engines and all four apps. The classical engines stay the
default and the fallback everywhere.

### One spec block

`trace-engine/spec.json` has a `learned` block, emitted as `LEARNED` in `spec.generated.ts` and as
`LearnedSpec` in `core-imaging`:

| | Edges (TEED) | Denoise (NAFNet-SIDD-width32) |
|---|---|---|
| Label | Learned edges (the `MODEL` engine) | Learned denoise (Clean photo only) |
| Artifact | `teed-biped-5-opset17/model.fp32.onnx` | `nafnet-sidd-width32-opset17/model.fp16.onnx` |
| Tile, overlap, multiple | 512, 32, 8 | 256, 32, 16 |
| Time budget | none | 20 s on the web, 30 s on Android |

`MODEL` stays `selectable: false` in the enum: no screen lists it from the spec alone. A screen adds
the "Learned edges" choice only when the listing offers the model with its pinned digest, the device
passes the gate and the file is downloaded; choosing it sets `edge.engine` to `MODEL` and
`edge.modelId` to the TEED id.

### The engine stays pure

- The engines keep the `EdgeModel` interface and registry. The TypeScript `infer` may now return a
  Promise and the web EDGE stage awaits it, because onnxruntime-web runs asynchronously; the Kotlin
  `infer` stays synchronous. Neither engine imports a runtime.
- The runtime-specific code lives beside the engine: `frontend/lib/trace/models/` on the web (`tiles.ts`,
  `teed.ts`, `nafnet.ts`, the worker-only `learned.ts` and `runtime.ts`, and the page-safe `offer.ts`)
  and the Kotlin module `android/core-models` (`Tiles`, `Teed`/`TeedEdgeModel`, `Nafnet`, `OrtRunner`).
  `core-models` is synced like the engine modules, so both apps run byte-identical code. It compiles
  against the ONNX Runtime JVM jar (`compileOnly`, same 1.32.0 API) and the apps supply the classes from
  the reduced AAR; its tests run on the JVM jar.
- If the model is missing, not ready, throws, or returns the wrong size, the EDGE stage writes a note and
  runs FDoG, as before.

### Tiling

Both languages share one plan. An axis no longer than the tile is one tile, padded to the multiple by
repeating the last row or column. A longer axis gets origins every `tile - overlap` pixels, with the last
tile flush with the far edge. Each tile's weight along an axis ramps linearly over `overlap` pixels at
every edge it shares with a neighbour (`(t + 0.5) / overlap`), and the weights are divided by their sum
at each pixel, so they add up to one whatever the overlap. A pixel's weight is the product of its two
axis weights, so the normaliser is separable and no weight image is held. The arithmetic rule applies:
weights and products in double, results stored as 32-bit floats. The denoiser accumulates one band of
tile rows at a time and flushes the rows no later tile can reach, so a 12 MP photo needs a few MB of
accumulator, not three full-size float planes.

- TEED input: grey x 255 minus the BIPED mean per channel (B, G, R), in double, stored 32-bit.
- NAFNet input: each channel / 255; output clamped to 0..1, x 255, rounded half up; alpha is kept.

### The denoiser's time budget

The denoiser is offered only on the high tier (web: WebGPU and 8 GB where reported; Android:
`MID_6_TO_8GB` and arm64-v8a) and only when a probe passes: one tile is timed and multiplied by the
photo's tile count. The run times its first real tile again and, if the estimate is over budget, stops
and runs the classical Clean photo instead (`learnedDenoiseSkipped: BUDGET`). A learned run is NAFNet
followed by the classical Clean photo with denoise `NONE` and no deblocking, so even lighting still
applies. The report keeps the noise figures of the original photo and adds `learnedDenoise`: method
`NAFNET_SIDD_WIDTH32`, model id, file, SHA-256, backend, tiles, the first tile's time, the estimate,
the budget and the elapsed time. That record goes into the provenance report.

The "Learned denoise" option, its download card, the probe and the tile progress sit beside "Even out
lighting" on the Clean photo screens of all four apps (`CleanPhotoPanel` with
`components/media/LearnedDenoiseOption.tsx` on the web, `DwCleanPhotoDialog` with `DwLearnedDenoiseOption`
and its documentation-portal twins on Android). While `learned.denoise.offered` is false the screens mount
nothing for it: no listing request, no probe, no row (`learnedDenoiseMounted`,
`CleanPhotoCopy.offersLearnedDenoise`). A learned copy keeps its `learnedDenoise` record in its provenance
under `params.learnedDenoise`, since the server keeps only the classical report's fields at the top level.

### Web worker flow

- Before every trace the worker checks the params. For `MODEL` with the TEED id it opens (once) an
  onnxruntime-web session from the OPFS store, after checking the model's and the WASM binary's sizes and
  digests, and registers the tiled TEED model with the request's cancellation check.
- `clean` with `learned: true` runs the learned Clean photo and posts `clean-progress` per tile;
  `probe-denoise` answers `denoise-probe`.
- Each backend gets its own ONNX Runtime module: TEED runs on the CPU build, NAFNet on the WebGPU build.
- Main-thread code never imports `runtime.ts` or `learned.ts`; `trace-models-runtime-unit.spec.ts`
  enforces it.

### Operator note

`model-artifacts/onnxruntime-web-1.31.1/` (published by designer-portal's `trace-ort-web.yml`, run
48893432944 on 2026-12-12) must be synced into each API's `MODEL_ARTIFACT_DIR` beside the two model
directories before the switch is turned on, or the web offers neither model (every file of a download
must be listed).

## Learned models: conformance and benchmark (2026-12-12)

TEED and NAFNet are held to PyTorch on every runtime that ships them, and the engine after the EDGE stage is held to itself across the two languages. Everything in this section was measured on 2026-12-12.

### Inputs and the reference
- Two fixed inputs, 64x64 and 96x128, come from one integer formula that Python, TypeScript and Kotlin all compute exactly: `v(c,y,x) = (37x + 91y + 53c + 3((x*y) mod 61)) mod 256`.
  - TEED gets `float32(v - mean[c])`, computed in double, with channels in B, G, R order and the means from `spec.json`'s `learned.edge` block.
  - NAFNet gets `float32(v / 255)` with channels in R, G, B order.
- Each runner checks the SHA-256 of its input tensor (float32 little-endian, NCHW) against the reference before it compares any output.
- designer-portal's trace-models-reference workflow (run 48893743252, 2026-12-12) loads the export builders, runs PyTorch fp32 on both inputs and writes `trace-engine/conformance/models/reference.json`. The toolchain is torch 2.15.0+cpu, onnxruntime 1.32.0, numpy 2.5.5 and Python 3.13.18. The file holds the PyTorch outputs as base64 float32 and Python onnxruntime's deviation from them. It does not re-export or republish any model.
- `tolerances.json` beside it holds every tolerance below, and `tiles.json` holds seven tile plans: their origins, sizes and padding, with a SHA-256 over the weights as float64. Both runners read these two files.

### Runners
- **JVM.** `ModelConformanceTest` in `:core-models:test` runs both models through `OrtRunner` (onnxruntime 1.32.0 for the JVM). It reads the models from `TRACE_MODELS_DIR/<artifactId>/<fileName>` after checking their size and digest, and writes its raw outputs to `TRACE_MODELS_OUT`. Without the models the test is skipped; with `TRACE_MODELS_REQUIRED=1` it fails instead. The Android build runs it without models, so it is skipped there.
- **Web.** `frontend/e2e/trace-models-conformance-unit.spec.ts` runs onnxruntime-web 1.31.1 in Node, on the WASM backend with one thread and basic optimisation, as the product does. It runs through the product's own `tensorRunner`, `teedEdges` and `nafnetDenoise`. When `TRACE_MODELS_OUT` holds the JVM outputs it compares the two runtimes directly. Without models only the input-digest and tile-plan tests run, and those run in Checks.
- **CI.** `.github/workflows/trace-models-conformance.yml` (both portals) runs on pull requests that touch `lib/trace`, `core-models`, `trace-engine`, the two specs or itself. It fetches both models with the read-only key and checks their pinned size and SHA-256. It then runs the JVM tests, the web spec and the bench with `TRACE_MODELS_REQUIRED=1`, writes the tables to the job summary and uploads the reports.

### Tolerances and why
- **TEED, max abs 2e-3** against PyTorch and between runtimes. This is the export contract. The model is fp32 everywhere, so the only differences come from operator order and fused kernels.
- **NAFNet, max abs 2/255 and mean abs 0.25/255** against PyTorch and between runtimes. The shipped file stores its weights in FP16, so it is compared with the fp32 PyTorch model. One 8-bit level is 1/255, so the output may move by at most two levels at any pixel and by a quarter of a level on average.
- **Tiled NAFNet, web against JVM, at most 1 level** (mean 0.01). Both runtimes round the same blended floats to bytes, so a value that sits on a half level can round either way.
- **Tiling against one tile** (tile 64, overlap 16 on the 96x128 input, six tiles against one): TEED max 0.45, mean 0.02; NAFNet 128 levels max, 24 mean. These limits only catch gross breakage, for the reasons under Tiling.
- **Tiled NAFNet against an independent double-precision blend of the same tiles: at most 1 level.** This check holds the tiling code itself.

### Observed deviations (2026-12-12)

Max abs / mean abs, from the trace-models-reference run (48893743252) and the conformance runs on 2026-12-12 (designer-portal 48896770892, documentation-portal 48896762875). The web numbers were identical in both runs. The JVM numbers moved in the seventh decimal between runners, and where they differed the table gives the range.

| Pair | TEED 64x64 | TEED 96x128 | NAFNet 64x64 | NAFNet 96x128 |
|---|---|---|---|---|
| Python onnxruntime 1.32.0 vs PyTorch | 1.13e-6 / 1.36e-7 | 1.67e-6 / 1.52e-7 | 5.74e-4 / 1.00e-4 | 2.99e-3 / 5.14e-4 |
| JVM onnxruntime 1.32.0 (Linux x64) vs PyTorch | 1.13e-6 / 1.35e-7 | 1.67e-6 / 1.52e-7 | 5.73e-4 to 5.74e-4 / 1.00e-4 | 2.99e-3 / 5.14e-4 |
| onnxruntime-web 1.31.1 (WASM, Node) vs PyTorch | 1.19e-6 / 1.46e-7 | 2.15e-6 / 1.61e-7 | 5.74e-4 / 1.00e-4 | 2.99e-3 / 5.14e-4 |
| web vs JVM | 1.19e-6 to 1.43e-6 / 1.3e-7 | 2.26e-6 / 1.35e-7 | 5.96e-7 to 8.34e-7 / 1.1e-7 | 3.76e-6 / 3.67e-7 |

- TEED is about 1,000 times inside its 2e-3 tolerance on every pair.
- All of NAFNet's distance from PyTorch comes from the FP16-stored weights. The three runtimes agree with each other to within 4e-6, yet each sits up to 2.99e-3 from PyTorch, which is 0.76 of an 8-bit level (mean 0.13 of a level). The tolerance is 2 levels max and 0.25 of a level mean.
- On the Linux runners the JVM matched Python onnxruntime 1.32.0 to the last bit on TEED. On a Windows x64 laptop (2026-12-12) the JVM numbers differed from Linux only in the seventh decimal.

### Tiling (2026-12-12)

- **Plans.** The seven plans in `tiles.json` come out identical in TypeScript and Kotlin, down to the SHA-256 of their float64 weights. The plans cover the two default tiles at 256x192 and at 1000x700, a 4200x240 frieze, a 37x53 image that needs padding, and the 64/16 test plans.
- **TEED.** Six tiles (64 px, overlap 16) against one tile on the 96x128 grey pattern: max 0.383, mean 0.0115, the same on both runtimes. The tiled maps of the two runtimes agree to 1.9e-6.
- **NAFNet.** The same split moves the output by up to 102 levels (mean 16.6). That is the model, not the blend. NAFNet's channel attention averages over the whole tile in every block, so a 64-px tile of a noise-like pattern sees different statistics from the whole image. The shipped tile is 256 px with a 32 px overlap (2026-12-12), and this pattern is a worst case.
- **The blend.** Against an independent double-precision blend of the same tiles, the tiled NAFNet output differs by 0 levels on both runtimes. The two runtimes' tiled outputs differ by at most 1 level (mean 5.4e-5 levels).
- **Bug fixed (2026-12-12).** Before this check, `nafnetDenoise` and `Nafnet.denoise` flushed a finished band with the plane size of the rows being flushed instead of the band's own. Whenever an image needed more than one row of tiles, the green and blue of every band flushed before the last came from the wrong rows. Both languages are fixed, and the blend check above holds them.

### After EDGE, both engines agree given the same edge map (2026-12-12)

- **Kotlin side.** The Kotlin test registers the real TEED (onnxruntime on the JVM) as the edge model. It traces `lines-clean`, `motif-clean` and `texture-clean` from the bench set (256x192, default style, `edge.engine` MODEL with the TEED model id). For each image it records the EDGE stage's map, every stage summary and the notes.
- **Web side.** The web spec registers an edge model that returns exactly that map, runs the web pipeline on the same image and compares every stage under `TOLERANCES.json`.
- **Result, both portals.** Across the 11 stages from EDGE to assemble, all three images had 0 mismatches. Mask hashes, ink counts, components, path and node counts and the notes are identical word for word. Every float field drifted by 0, except the total path length on `lines-clean` and `motif-clean`, which drifted by 2.3e-13 px; that comes from the summaries' own `hypot`, and the contract allows 1e-3. `texture-clean` matched to the last byte of its summary.
- **Before EDGE too.** The grey image the engine handed to the edge model had the same SHA-256 in both engines on all three images. On that grey, web TEED and JVM TEED agree to 2.4e-6.
- **Conclusion.** Given identical edge maps, the rest of the pipeline is identical across the two languages, so the only cross-runtime difference a learned trace can carry is the runtime's own deviation in the table above.

### Benchmark: learned against classical (2026-12-12)

`frontend/e2e/trace-models-bench-unit.spec.ts` runs over `trace-engine/bench/set.json`: three families, 256x192, 10 images each. It traces each image with the default style twice: once with classical edges (FDoG) and once with learned edges (TEED through onnxruntime-web). It uses the bench's metric definitions: fidelity is the edge F-score at 2 px against the truth, and stability is the F-score between the clean and the noisy traces. For denoising, it compares classical Clean photo (`cleanPhoto` with its defaults) with NAFNet: alone, and followed by Clean photo with the denoiser off, as the learned Clean photo runs. It covers the 8 noise variants per family (Gaussian 5, 10 and 20, Poisson, JPEG 30, 50 and 70, chroma 10) and measures PSNR and SSIM (7x7) on grey against the clean image. Both conformance runs gave identical tables (2026-12-12).

| Family | Fidelity, classical | Fidelity, learned | Stability, classical | Stability, learned |
|---|---|---|---|---|
| lines | 0.948 | 0.938 | 0.954 | 0.985 |
| motif | 0.636 | 0.738 | 0.797 | 0.756 |
| texture | 0.510 | 0.436 | 0.945 | 0.946 |

| Family | PSNR noisy | PSNR Clean photo | PSNR NAFNet | PSNR NAFNet + Clean photo | SSIM noisy | SSIM Clean photo | SSIM NAFNet |
|---|---|---|---|---|---|---|---|
| lines | 33.56 | 37.92 | 26.46 | 26.46 | 0.814 | 0.980 | 0.964 |
| motif | 37.32 | 43.46 | 34.23 | 34.23 | 0.776 | 0.984 | 0.972 |
| texture | 37.04 | 40.38 | 32.50 | 32.50 | 0.880 | 0.987 | 0.961 |

What it says, as of 2026-12-12:
- **Learned edges.**
  - Fidelity: learned edges beat the classical default only on motifs (+0.103). They lose on line drawings (-0.010) and on wood texture (-0.074).
  - Stability: they are better on line drawings (+0.031), level on texture (+0.001) and worse on motifs (-0.042).
- **NAFNet.**
  - It does not beat classical Clean photo in PSNR or SSIM on any family.
  - Its PSNR is below that of the noisy input itself on every family: 3.1 to 7.1 dB lower.
  - Run on the clean images, it scores only 25.9 dB (lines), 34.8 dB (motif) and 33.7 dB (texture) against them, so it rewrites clean synthetic content (thin strokes and flat colour edges) rather than only removing noise. The mean grey level moves by less than 0.007, so this is not a brightness shift.
  - The SIDD camera-noise training set is out of distribution for this procedural set, as the export's own sigma-25 check also showed (2026-12-12). Real photographs are the open test.
- **Time.** One 256x192 NAFNet tile took 1.3 to 1.8 s on one WASM thread on a CI runner (2026-12-12).

#### The NAFNet result is the model, not the pipeline (checked 2026-12-12)

designer-portal's "Trace models denoise check" workflow runs the upstream NAFNet code at `2b4af71e` with its own `LayerNormFunction` and the original checkpoint in PyTorch, next to the shipped `model.fp16.onnx` in onnxruntime 1.32.0. It covers the 27 bench images and three natural photos (`skimage.data` astronaut, coffee and chelsea, used only in CI) with Gaussian 5, 10 and 20 and JPEG 30, 50 and 70.
- **The pipeline is right.** PyTorch and ORT, both untiled, differ by at most 0.13 of a level wherever both pad the same way. The bench's own web numbers match the Python ORT numbers to 0.01 dB.
  - Upstream pads with zeros to a multiple of 16; the apps repeat the edge pixel. On sizes that need padding (motif, coffee, chelsea), the two differ by up to 54 levels near the border, and the PSNR moves either way, by up to 1.9 dB.
  - RGB order is right: BGR scores 0.3 to 1.9 dB lower.
- **The bench ran one tile.** The images are 256x192, smaller than the 256 px tile, so tiling never touched the bench numbers. The TLC model (NAFNetLocal, local pooling over a 384 px window) equals the global one at this size.
- **Tiling on photos is fine.** Against TLC run untiled, the 256/32 tiling is 0.4 to 1.3 levels off on average, and it scores 0.0 to 0.5 dB above untiled global pooling. Wider overlap (64, 96, 128) gains at most 0.08 dB and costs 17 to 50% more tiles, so 256/32 stays. The 102-level spread above comes from 64 px tiles on a synthetic pattern.
- **What NAFNet does.** It softens and lightens hard strokes: 99.9% of its error on the clean line image lies within 2 px of an edge. On clean natural photos it scores only 31.7 to 35.4 dB, so it removes real detail as well as noise. It beats the noisy input only at Gaussian 10 and above, Poisson, and on photos. It never beats classical Clean photo on any bench image, by 4.8 to 17 dB. The likely cause is the domain gap: SIDD is real sensor noise, and the bench is synthetic noise on graphics.

| Family | Variant | Noisy | Clean photo | PyTorch untiled | ORT untiled | ORT tiled 256/32 |
|---|---|---|---|---|---|---|
| lines | clean | — | — | 25.94 / 0.974 | 25.94 / 0.974 | 25.94 / 0.974 |
| lines | gauss-5 | 37.77 / 0.889 | 45.70 / 0.995 | 26.30 / 0.967 | 26.30 / 0.967 | 26.30 / 0.967 |
| lines | gauss-10 | 32.42 / 0.726 | 40.93 / 0.990 | 28.09 / 0.970 | 28.10 / 0.970 | 28.10 / 0.970 |
| lines | gauss-20 | 27.32 / 0.535 | 33.48 / 0.978 | 26.47 / 0.954 | 26.47 / 0.954 | 26.47 / 0.954 |
| lines | jpeg-30 / 50 / 70 | 31.34 / 33.62 / 36.32 | 31.34 / 34.01 / 37.02 | 25.45 / 25.74 / 25.84 | 25.45 / 25.74 / 25.84 | 25.45 / 25.74 / 25.84 |
| motif | clean | — | — | 34.05 / 0.978 | 34.79 / 0.982 | 34.79 / 0.982 |
| motif | gauss-5 | 37.63 / 0.863 | 49.32 / 0.993 | 34.65 / 0.977 | 34.74 / 0.979 | 34.74 / 0.979 |
| motif | gauss-10 | 31.67 / 0.631 | 44.53 / 0.986 | 36.47 / 0.973 | 36.10 / 0.972 | 36.10 / 0.972 |
| motif | gauss-20 | 26.06 / 0.361 | 38.58 / 0.968 | 33.12 / 0.961 | 31.21 / 0.961 | 31.21 / 0.961 |
| motif | jpeg-30 / 50 / 70 | 39.43 / 41.75 / 44.51 | 39.45 / 41.79 / 44.58 | 33.68 / 33.76 / 33.80 | 34.27 / 34.41 / 34.49 | 34.27 / 34.41 / 34.49 |
| texture | clean | — | — | 33.75 / 0.990 | 33.75 / 0.990 | 33.75 / 0.990 |
| texture | gauss-5 | 37.66 / 0.951 | 41.12 / 0.984 | 33.61 / 0.983 | 33.61 / 0.983 | 33.61 / 0.983 |
| texture | gauss-10 | 31.59 / 0.837 | 39.52 / 0.989 | 33.43 / 0.956 | 33.44 / 0.956 | 33.44 / 0.956 |
| texture | gauss-20 | 25.64 / 0.607 | 33.79 / 0.978 | 29.38 / 0.903 | 29.38 / 0.903 | 29.38 / 0.903 |
| texture | jpeg-30 / 50 / 70 | 36.12 / 38.17 / 40.84 | 36.15 / 38.17 / 40.84 | 32.78 / 33.13 / 33.39 | 32.78 / 33.13 / 33.40 | 32.78 / 33.13 / 33.40 |

Each cell gives PSNR in dB / SSIM, measured on grey against the clean image. The JPEG rows give PSNR only.

| Photo | Variant | Noisy | PyTorch untiled | PyTorch TLC | ORT tiled 256/32 |
|---|---|---|---|---|---|
| astronaut 512x512 | clean | — | 33.97 | 34.14 | 34.46 |
| astronaut 512x512 | gauss-10 | 31.93 | 32.97 | 32.98 | 32.91 |
| astronaut 512x512 | gauss-20 | 26.05 | 28.75 | 28.91 | 28.85 |
| coffee 600x400 | gauss-20 | 25.98 | 29.22 | 29.15 | 29.21 |
| chelsea 451x300 | gauss-10 | 31.64 | 34.77 | 34.77 | 35.01 |

**Offer decision (2026-12-12): built, not offered.** `learned.denoise.offered` in `spec.json` is `false`. While it is false, `learnedOffer("denoise", …)` returns nothing on the web, and `dwLearnedDenoiseStep` and `learnedDenoiseStep` return nothing on Android. No download card, probe or option appears, even when the server lists the model and the device passes the gate. Set it to `true` only after a benchmark run marks the denoiser as beneficial.

**At release, real photos decide.** The private corpus (`s3://designrepo-media-626159998512/trace-bench/v1/`) can be read only by a workflow on `main`. Add a job to the private bench workflow that runs the denoise check's ORT path (tiled 256/32) and classical Clean photo on every corpus photo. Real photos have no clean reference, so score each one three ways:
- edge F-score stability between the photo and a re-shot of it;
- noise measured in flat regions before and after;
- a blind side-by-side.

Flip the flag only if NAFNet wins on most photos with no loss of stroke detail.
