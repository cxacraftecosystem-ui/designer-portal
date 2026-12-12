# AI features — background removal, layer separation, vectorisation, market research, transcript insights

**Status: dormant.** Every capability described here is off by default, and none of the image
dependencies are installed anywhere. The one part of the API that reads the package is the
transcript-insights switch (§11), and with that switch off it draws and sends nothing. A fresh clone with no new
environment variables behaves exactly as it did before this document existed. That is deliberate:
the features were built so they are *ready*, not so they are *running*.

**Who this is for:** whoever later decides to turn one on. It says what each feature does, why you
would want it for craft documentation, what each provider costs in memory and money, and the exact
variables to set. Boot-time and configuration rules for the rest of the backend live in
[ENVIRONMENT.md](ENVIRONMENT.md); the media pipeline these would eventually plug into is
[MEDIA_PIPELINE.md](MEDIA_PIPELINE.md).

**Three of the four capabilities are image operations, and the bulk of this document is about
them.** The fourth — **market research**, which goes and finds what comparable products cost and
who sells them — has its own document, [MARKET_RESEARCH.md](MARKET_RESEARCH.md), because it has a
different provider set, a different legal surface and a provenance problem the image features do
not have. Its variables are listed here in §3 with everything else, so this file stays the single
index of what the package reads. §10 summarises it. **Transcript insights** — a summary, key quotes
and an English translation of each interview transcript — is the fifth, and §11 is its page.

Code: `backend/app/ai_features/`. It is called `ai_features`, not `ai`, because
`backend/app/services/ai.py` is the existing transcription service and the two have nothing to do
with each other.

---

## 1. The capabilities

| Capability | What you get back | Flag |
|---|---|---|
| **Background removal** | One PNG: the subject on transparency | `AI_BACKGROUND_REMOVAL_ENABLED` |
| **Foreground/background separation** | Three PNGs: subject layer, background layer, and the alpha matte between them | `AI_FOREGROUND_SEPARATION_ENABLED` |
| **Image vectorisation** | One SVG traced from the raster | `AI_IMAGE_VECTORISATION_ENABLED` |
| **Market research** | Comparable products: name, seller, price, currency, source URL, retrieval timestamp — see [MARKET_RESEARCH.md](MARKET_RESEARCH.md) | `AI_MARKET_RESEARCH_ENABLED` |
| **Transcript insights** | Per transcript: five English summary lines, key quotes (original + English), an English translation when the source is another language — see §11 | `AI_TRANSCRIPT_INSIGHTS_ENABLED` |

Removal and separation are the same underlying operation — matting — exposed twice on purpose.
Removal is the common case and callers should not have to do their own compositing to get it;
separation is for the case where the background is as interesting as the subject.

### Why these, for this repository

**A product photograph taken in a working workshop is a photograph of a workshop.** Field images
arrive with a loom, a dye vat, a plastic stool and half a doorway behind the object being
documented. For a catalogue plate, a comparison grid, or anything printed, the object has to come
away from that. Background removal does it in one call; separation does it while keeping the
workshop — which for a *research* archive is often the point, because the setting is evidence about
how the craft is practised. The matte is returned separately so a researcher can re-composite
against a neutral card without re-running anything.

**A block-print motif is a shape, not a photograph.** Motifs, stamps, tool profiles and maker's
marks are line art that gets reused at every size: a thumbnail in the browser, a plate in a report,
a laser-cut stencil. Traced to SVG once, the same motif is crisp at any of those. A photograph of a
textile is the wrong input for this — it traces into thousands of paths and a very large file — and
the result's `notes` will tell you when the SVG has come back unusually big.

Neither feature overwrites anything. They take an image and hand back a new one; deciding whether
the derived asset is worth storing beside the original is the caller's problem, not the package's.

---

## 2. Providers, and what each one costs

Seven providers. The three image capabilities have two each, one local and one hosted; market
research has three, described in [MARKET_RESEARCH.md §3](MARKET_RESEARCH.md). `auto` (the default)
picks the first one that is installed and configured.

| Provider | Kind | Capabilities | Needs | Model download | Peak RAM | Latency | Money |
|---|---|---|---|---|---|---|---|
| `remove_bg` | hosted | removal, separation | `REMOVE_BG_API_KEY` (+ Pillow for separation) | none | ~45 MB *(ESTIMATED)* | 2–6 s *(ESTIMATED)* | 1 credit/image *(VENDOR-STATED)* |
| `rembg_local` | local | removal, separation | `rembg`, `onnxruntime`, Pillow | 176 MB | **1,032 MB** *(MEASURED)* | 1.3–2.4 s *(MEASURED)* | free |
| `vtracer_local` | local | vectorisation | `vtracer` | none | 273 MB *(MEASURED)* | 0.25–2.8 s *(MEASURED)* | free |
| `vectorizer_ai` | hosted | vectorisation | `VECTORIZER_AI_API_ID` + `_SECRET` | none | ~45 MB *(ESTIMATED)* | 3–10 s *(ESTIMATED)* | free in `test`, 1 credit in `production` *(VENDOR-STATED)* |
| `local_catalogue` | local | market research | `AI_MARKET_RESEARCH_CATALOGUE_PATH` — **nothing to install** | none | 28 MB *(MEASURED)* | 0.18 s / 5k rows *(MEASURED)* | free |
| `serper_shopping` | hosted | market research | `SERPER_API_KEY` | none | ~20 MB *(ESTIMATED)* | 1–3 s/query *(ESTIMATED)* | 2,500 free *(VENDOR-STATED)*; ~$1.00→$0.30 per 1,000 *(THIRD-PARTY REPORTED)* |
| `serpapi_shopping` | hosted | market research | `SERPAPI_API_KEY` | none | ~20 MB *(ESTIMATED)* | 2–6 s/query *(ESTIMATED)* | 250/month free, $25/1,000 → $275/30,000 *(VENDOR-STATED)* |
| `text_verbs` | hosted | transcript insights | an AI key the text verbs already use (the requester's own, else the deployment's) | none | no audio is loaded | 10–60 s per transcript | per token on the resolved key *(VENDOR-STATED)* |

Every number in those tables is labelled. **MEASURED** means it was run on a machine and the method
is in §7. **ESTIMATED** means somebody reasoned about it — plausible, unverified. **VENDOR-STATED**
means the vendor's own documentation said so and nobody here has an account to check it against.
**THIRD-PARTY REPORTED** is a fourth label, added with the market-research providers: serper's
pricing page could not be read directly, so its per-credit figures came from third-party summaries
and are deliberately *not* labelled vendor-stated, because they are not. The same labels are
attached to the numbers in the code (`ResourceProfile.basis` and the `money` string) and are
printed by the probe, so nothing has to be looked up in a document to be trusted or distrusted
correctly.

### The honest recommendation for the production box

Production is one **t3.medium: 2 burstable vCPU, 4 GiB of RAM** (since 2026-10-10; a t3.micro with
1 GiB when the measurements below were taken), already running the API, the Prisma query engine and the
media queue worker behind nginx behind CloudFront. The local matting figures below still rule it out:
one matte wants most of the queue's 1,100 MB ceiling.

- **Do not run `rembg_local` there.** Measured on a laptop, `import rembg` alone took the process
  from 35 MB to 167 MB, building a U2Net session took it to 564 MB, and a single 1.9-megapixel
  matte peaked it at **1,032 MB** — more than the whole box, before uvicorn is counted. The lite
  model (`u2netp`, a 4.7 MB download instead of 176 MB) is not a rescue: it still peaked at 696 MB
  on the same image, because the full-resolution buffers cost more than the weights do.
- **For background removal and separation on the box as it stands, use `remove_bg`.** It needs no
  new packages for removal (`requests` is already a core dependency), holds nothing resident, and
  the RAM cost is the image in flight.
- **If local matting is genuinely wanted, give it its own machine.** A separate worker instance
  with 2 GiB or more, pulling from the same queue, is the shape that works. That is also where the
  176 MB model download and its ~17 s belong, not on the box serving requests.
- **`vtracer_local` is fine on the box** in the sense that it fits, but it is still 273 MB and
  seconds of CPU per image on two burstable vCPU. Run it from the queue and do not run two at once.

There is no configuration in this package that will make local U2Net fit in 1 GiB. Anybody who
needs it needs a bigger machine, and pretending otherwise in a document would cost somebody an
afternoon and an OOM kill.

### What leaves the building

The hosted providers upload the photograph to a third party. These are images of named artisans'
work, collected under a research agreement, so whether that is allowed is a consent question, not a
technical one — it belongs to whoever holds the agreement. If the answer is no, the options are
local inference on a machine that can take it, or not having the feature.

---

## 3. Environment variables

Read by `backend/app/ai_features/settings.py`, which checks the real environment first and falls
back to `backend/.env` — the same file the rest of the backend uses. **All flags default to off and
`pip install -e .` installs none of the dependencies.**

### Switches

| Variable | Default | Meaning |
|---|---|---|
| `AI_FEATURES_ENABLED` | `false` | Master switch. Everything below is inert while this is off. |
| `AI_BACKGROUND_REMOVAL_ENABLED` | `false` | Capability 2. Needs the master switch too. |
| `AI_FOREGROUND_SEPARATION_ENABLED` | `false` | Capability 1. Needs the master switch too. |
| `AI_IMAGE_VECTORISATION_ENABLED` | `false` | Capability 3. Needs the master switch too. |
| `AI_MARKET_RESEARCH_ENABLED` | `false` | Capability 4. Needs the master switch too. |
| `AI_TRANSCRIPT_INSIGHTS_ENABLED` | `false` | Capability 5 (§11). Needs the master switch too. Off in production; see D7 on the launch list. |

Two levels because the master switch is what an incident responder flips: one variable stops the
whole package without having to work out which of four features is misbehaving.

### Provider choice

| Variable | Default | Values |
|---|---|---|
| `AI_BACKGROUND_REMOVAL_PROVIDER` | `auto` | `auto`, `remove_bg`, `rembg_local` |
| `AI_FOREGROUND_SEPARATION_PROVIDER` | `auto` | `auto`, `remove_bg`, `rembg_local` |
| `AI_IMAGE_VECTORISATION_PROVIDER` | `auto` | `auto`, `vtracer_local`, `vectorizer_ai` |
| `AI_MARKET_RESEARCH_PROVIDER` | `auto` | `auto`, `local_catalogue`, `serper_shopping`, `serpapi_shopping` |
| `AI_TRANSCRIPT_INSIGHTS_PROVIDER` | `auto` | `auto`, `text_verbs` (the only one) |

`auto` prefers **hosted for matting** (the box cannot host U2Net), **local for vectorisation**
(VTracer has no model and no per-image charge) and **local for market research** (a curated price
list costs nothing per query, discloses nothing to anybody, and answers with no signal). An
explicit id is never silently substituted: if you ask for `rembg_local` and it is not installed,
you get an error saying so rather than a remove.bg charge you did not ask for.

### Limits, shared by every capability

| Variable | Default | Meaning |
|---|---|---|
| `AI_FEATURES_MAX_IMAGE_BYTES` | `12582912` (12 MB) | Refused before any decode. Matches remove.bg's own ceiling. |
| `AI_FEATURES_MAX_IMAGE_PIXELS` | `24000000` (24 MP) | Read from the file header, before any pixels are decoded. |
| `AI_FEATURES_TIMEOUT_SECONDS` | `60` | Wall-clock budget for one call, including upload. |

### Local inference

| Variable | Default | Meaning |
|---|---|---|
| `AI_FEATURES_LOCAL_MODEL` | `u2net` | Any model rembg knows: `u2net`, `u2netp`, `isnet-general-use`, … |
| `AI_FEATURES_LOCAL_MODEL_DIR` | unset | Where weights live. Exported as `U2NET_HOME`; defaults to `~/.u2net`. |
| `AI_FEATURES_CACHE_LOCAL_SESSION` | `true` | Keep the ONNX session resident between calls. Turning it off trades ~4 s per call for hundreds of MB back. |

### remove.bg

| Variable | Default | Meaning |
|---|---|---|
| `REMOVE_BG_API_KEY` | unset | **Secret.** The only thing needed to enable hosted removal. |
| `REMOVE_BG_ENDPOINT` | `https://api.remove.bg/v1.0/removebg` | Override for a proxy or a test double. |
| `REMOVE_BG_SIZE` | `auto` | `preview` is documented by the vendor as free at ≤0.25 MP — the setting to use while trying it out. |

### vectorizer.ai

| Variable | Default | Meaning |
|---|---|---|
| `VECTORIZER_AI_API_ID` | unset | **Secret.** Half of a pair; both halves are needed. |
| `VECTORIZER_AI_API_SECRET` | unset | **Secret.** |
| `VECTORIZER_AI_ENDPOINT` | `https://vectorizer.ai/api/v1/vectorize` | Override for a proxy or a test double. |
| `VECTORIZER_AI_MODE` | `test` | `test` is free and watermarked; `production` spends a credit. The default is the free one so a mis-wired experiment cannot run up a bill. |

### VTracer tuning

| Variable | Default | Meaning |
|---|---|---|
| `AI_VECTOR_COLORMODE` | `color` | `color` or `binary`. Use `binary` for a single-colour block print. |
| `AI_VECTOR_FILTER_SPECKLE` | `4` | Discard blobs smaller than this. Raise it when the SVG comes back enormous. |
| `AI_VECTOR_COLOR_PRECISION` | `6` | Bits of colour kept. Lower means fewer, flatter regions. |

### Market research — shared

Full treatment in [MARKET_RESEARCH.md](MARKET_RESEARCH.md); these are the exact names.

| Variable | Default | Meaning |
|---|---|---|
| `AI_MARKET_RESEARCH_MAX_RESULTS` | `20` | Listings per brief, **split across the planned queries** rather than given to each. Raising it costs money per call on a hosted provider. |
| `AI_MARKET_RESEARCH_MAX_QUERIES` | `3` | Queries per brief. Each one is a credit. A brief with no craft, category, materials or place plans exactly one whatever this says. |
| `AI_MARKET_RESEARCH_MIN_INTERVAL_SECONDS` | `1` | Courtesy delay between outbound calls, process-wide, per provider. `0` turns it off. Not rate-limit compliance — the vendor's quota is yours to respect. |
| `AI_MARKET_RESEARCH_CURRENCY` | `INR` | The currency the figures are reported in. Listings in another currency are **excluded and counted, never converted.** |
| `AI_MARKET_RESEARCH_COUNTRY` | `in` | The `gl` parameter both hosted providers take. |
| `AI_MARKET_RESEARCH_LANGUAGE` | `en` | The `hl` parameter both hosted providers take. |
| `AI_MARKET_RESEARCH_USER_AGENT` | identifies this software | Sent on every outbound request. **Override it to add a contact address**, so a vendor has somebody to reach before blocking a shared IP. |

### Market research — the offline provider

| Variable | Default | Meaning |
|---|---|---|
| `AI_MARKET_RESEARCH_CATALOGUE_PATH` | unset | Path to a `.csv`, `.tsv` or `.jsonl` price list with `name`, `seller`, `price`, `currency`, `url` and optionally `updated`. The only thing `local_catalogue` needs — there is nothing to install. |

### Market research — serper.dev

| Variable | Default | Meaning |
|---|---|---|
| `SERPER_API_KEY` | unset | **Secret.** The only thing needed to enable hosted market research. |
| `SERPER_ENDPOINT` | `https://google.serper.dev/shopping` | Override for a proxy or a test double. |

### Market research — SerpApi

| Variable | Default | Meaning |
|---|---|---|
| `SERPAPI_API_KEY` | unset | **Secret**, and it travels in the query string because that is the only place SerpApi accepts it — so a proxy that logs full URLs will log this key. |
| `SERPAPI_ENDPOINT` | `https://serpapi.com/search.json` | Override for a proxy or a test double. |

### Transcript insights

| Variable | Default | Meaning |
|---|---|---|
| `AI_TRANSCRIPT_INSIGHTS_MAX_TRANSLATE_CHARS` | `96000` | How much of a non-English transcript is translated in one run, in 12,000-character chunks. Beyond it the translation is marked PARTIAL. Below `4000`, or unreadable, it falls back to the default with a note in the probe. |

These three are flags, not secrets. When they are switched on they go in the box `backend/.env`
**and** the deploy workflow's env, as every setting does.

---

## 4. Turning one on

Nothing in these recipes affects a process that is already running: the settings are cached, so
restart the API and the queue worker (`bash /home/ubuntu/app/current/backend/deploy/blue_green.sh restart`) after any
change.

### Background removal, hosted — the one that fits on the production box

```bash
# backend/.env
AI_FEATURES_ENABLED=true
AI_BACKGROUND_REMOVAL_ENABLED=true
REMOVE_BG_API_KEY=<key from remove.bg>
REMOVE_BG_SIZE=preview     # free at <=0.25 MP while you are trying it out
```

No `pip install` at all: removal through remove.bg needs only `requests`, which is already a core
dependency. Confirm with the probe (§6), then try one image:

```bash
cd backend
python -c "
from app.ai_features import remove_background
result = remove_background('sample.jpg')
open('cutout.png','wb').write(result.image)
print(result.as_dict())
"
```

### Separation, hosted

```bash
AI_FOREGROUND_SEPARATION_ENABLED=true
```

plus `pip install -e '.[ai]'` — the two layers are composited locally from the alpha remove.bg
returns, and that is Pillow. (Asking the API for a mask separately would be a second credit for
information already in hand.) The probe will say `remove_bg: missing packages: PIL` until you do,
and the call fails before it uploads anything, so a missing Pillow never costs a credit.

### Vectorisation, local

```bash
AI_FEATURES_ENABLED=true
AI_IMAGE_VECTORISATION_ENABLED=true
```

plus `pip install -e '.[ai]'` (which brings `vtracer`). For a single-colour motif, also set
`AI_VECTOR_COLORMODE=binary`.

### Local matting — read §2 first

```bash
AI_FEATURES_ENABLED=true
AI_BACKGROUND_REMOVAL_ENABLED=true
AI_BACKGROUND_REMOVAL_PROVIDER=rembg_local
AI_FEATURES_LOCAL_MODEL_DIR=/var/lib/fieldrepo/models   # must be writable
```

plus `pip install -e '.[ai-local]'` (~400 MB of wheels) and a 176 MB model download on first call.
**Not on the t3.micro.** The first call is slow — import, session build, download — and every call
after it holds the session resident.

### Transcript insights

```bash
AI_FEATURES_ENABLED=true
AI_TRANSCRIPT_INSIGHTS_ENABLED=true
```

Nothing to install, and no new key: it runs on the AI key the text verbs already use. Restart the
API and the queue worker, then queue summaries for the transcripts that already exist — dry run
first, it prints the count and the total characters to estimate the cost:

```bash
cd backend
python -m scripts.backfill_transcript_insights            # dry run
python -m scripts.backfill_transcript_insights --execute  # queue them at the lowest priority
```

---

## 5. Calling it

```python
from app.ai_features import Capability, AiFeatureError, is_available, remove_background

if is_available(Capability.BACKGROUND_REMOVAL):
    try:
        result = remove_background(original_bytes)      # or a path
        upload(result.image, content_type=result.mime_type)
    except AiFeatureError as exc:
        log.warning("keeping the original: %s", exc.message)
```

Three entry points, all with the same shape:

| Function | Returns | Fields |
|---|---|---|
| `remove_background(source)` | `CutoutResult` | `.image` (PNG bytes), `.mime_type`, `.duration_ms`, `.notes` |
| `separate_foreground(source)` | `SeparationResult` | `.foreground`, `.background`, `.matte`, `.duration_ms`, `.notes` |
| `vectorise_image(source)` | `VectorResult` | `.svg` (UTF-8 markup, not a data URL), `.duration_ms`, `.notes` |

`source` is bytes or a path. Each takes optional `provider=` and `settings=` overrides. Every result
has `as_dict()` for persisting beside the asset, and `notes` carries things worth keeping — credits
charged, a matte that had to be resized, an SVG that came back at a megabyte.

**Layer arithmetic.** In a separation, both layers are the original pixels wearing opposite alpha.
Compositing the foreground over the background returns the original exactly where the matte is
fully 0 or 255, and slightly darker in the soft band between — the unavoidable arithmetic of
splitting one image into two straight-alpha layers. That is why the matte is also returned on its
own.

### These belong on the queue, not in a request

A hosted cutout is seconds; a local matte is tens of seconds; CloudFront gives the origin **30 s**
before it returns a 504, and this backend has already been bitten by exactly that on media uploads.
Put these where the media pipeline already puts slow work: enqueue a job, run it on
`fieldrepo-queue`, write the derived asset to S3, record it against the media row. The functions are
written for that — bytes or a path in, bytes plus metadata out, no database access, no globals
beyond one cached model session.

### Failure is always an exception

Nothing returns `None` and nothing returns the original pretending it was processed — silently
writing an untouched photograph back as if it were a cutout is worse than any error. Every failure
is an `AiFeatureError` subclass with a machine-readable `code`, a `remediation` sentence, and
`as_dict()` for a future route.

| Class | `code` | Means | Do |
|---|---|---|---|
| `FeatureDisabled` | `disabled` | The flag is off. **The default state, not an error.** | Nothing. Use the original. |
| `DependencyMissing` | `dependency_missing` | Flag on, package absent | `pip install -e '.[ai]'` (or `.[ai-local]`) |
| `ProviderNotConfigured` | `not_configured` | Flag on, credential absent or rejected | Set the named variable |
| `UnknownProvider` | `unknown_provider` | A provider id that does not exist | Fix the `*_PROVIDER` variable |
| `UnsupportedImageType` | `unsupported_type` | Not a readable PNG/JPEG/WebP | Convert it |
| `ImageTooLarge` | `too_large` | Over the byte or pixel ceiling | Downscale, or raise the ceiling |
| `ProviderTimeout` | `timeout` | The budget ran out | Raise the timeout, or use the queue |
| `ProviderRateLimited` | `rate_limited` | Hosted 429; carries `retry_after` | Retry later, slow the queue |
| `ProviderFailed` | `provider_failed` | Anything else, including out-of-credit | Read the message |

Configuration failures are logged **once per process** — a batch of 925 images with a missing key
writes one line, not 925. Per-image failures are logged per image, because each is about a
different image.

---

## 6. The probe: why is nothing happening?

A dormant feature is indistinguishable from a broken one from the outside, and there are four
candidate explanations: the master flag, the capability flag, a missing package, an unset key. The
probe names which one, without importing a provider or spending a credit.

```bash
cd backend
python -c "from app.ai_features import format_probe; print(format_probe())"
```

On a default installation:

```
AI features: disabled (default)
  [off] background_removal: AI_FEATURES_ENABLED is off - the whole package is dormant
        - remove_bg: unset settings: REMOVE_BG_API_KEY
        - rembg_local: missing packages: rembg, onnxruntime, PIL
  [off] foreground_separation: AI_FEATURES_ENABLED is off - the whole package is dormant
        - remove_bg: missing packages: PIL; unset settings: REMOVE_BG_API_KEY
        - rembg_local: missing packages: rembg, onnxruntime, PIL
  [off] vectorisation: AI_FEATURES_ENABLED is off - the whole package is dormant
        - vtracer_local: missing packages: vtracer
        - vectorizer_ai: unset settings: VECTORIZER_AI_API_ID, VECTORIZER_AI_API_SECRET
  [off] market_research: AI_FEATURES_ENABLED is off - the whole package is dormant
        - local_catalogue: unset settings: AI_MARKET_RESEARCH_CATALOGUE_PATH
        - serper_shopping: unset settings: SERPER_API_KEY
        - serpapi_shopping: unset settings: SERPAPI_API_KEY
  Nothing above runs until AI_FEATURES_ENABLED=true - see docs/AI_FEATURES.md.
```

`probe()` returns the same thing as a JSON-safe dict — flags, per-provider readiness, the limits in
force, every resource profile with its basis, and the *names* (never the values) of the variables
that are set. It is safe to paste into a ticket and safe for a future admin route to return
verbatim.

What it deliberately does not tell you: whether a hosted provider is reachable or a key is valid.
That costs a network round trip and possibly a credit, and a probe that spends money is a probe
nobody runs. "Ready" means installed and configured.

---

## 7. How the measured numbers were measured

Both local providers were actually run, in throwaway virtualenvs, on 2026-07-26. Neither venv was
the backend's, and nothing was installed into the repository's environment.

- **Machine:** Intel i5-10300H (4 cores / 8 threads), Windows 11, CPython 3.12.10.
- **Metric:** `PeakWorkingSetSize` from `GetProcessMemoryInfo` for the whole process, sampled after
  each stage. Linux RSS will differ in detail; the order of magnitude is the point.
- **Input:** a synthetic flat-colour motif generated with stdlib `zlib` — deliberately the *easy*
  case for a tracer. A photograph is harder on both time and output size.

**rembg / U2Net**, 1600×1200 (1.9 MP): 35 MB at rest → 167 MB after `import rembg` → 564 MB after
`new_session("u2net")` → **1,032 MB** after one inference. At 3000×2000 (6 MP) the peak was
1,123 MB. Inference itself was 2.0 s then 1.3 s (warm). Import took 4.9 s; the session took 21.3 s
including the 176 MB model download at ~11 MB/s. With `u2netp` (4.7 MB) at 1.9 MP: 198 MB after the
session, **696 MB** after inference, 0.85 s per image.

**VTracer**, three runs per size: 0.5 MP → 48 MB peak, 253–318 ms; 1.9 MP → 111 MB peak,
723–1,086 ms; 6 MP → 273 MB peak, 2.4–2.8 s. Interpreter baseline 27/35/59 MB respectively;
`import vtracer` added nothing measurable. The 6 MP trace produced a **1.1 MB SVG**.

**One bug found while measuring, and worked around in the code:**
`vtracer.convert_raw_image_to_svg` (the bytes API) segfaulted CPython 3.14.6 with vtracer 0.6.15 on
every input tried, including a 64×64 PNG, while the path-based `convert_image_to_svg_py` returned
correct SVG for the same bytes. On CPython 3.12.10 both worked. A segfault cannot be caught, so the
provider uses the path API and writes a temporary file — negligible next to the trace itself.
vtracer 1.0.0 renamed the path API to `convert_file`, which takes a `Config`; its `clustering`
is `color-cluster` for `AI_VECTOR_COLORMODE=color` and `bw` for `binary`.

The hosted providers were **not** measured: that needs an account, and the calls cost credits. Their
RAM and latency figures are labelled ESTIMATED and their pricing VENDOR-STATED for that reason.
Before enabling either, re-check the vendor's current pricing page.

---

## 8. Tests

```bash
cd backend
./.venv/Scripts/python.exe -m pytest tests/test_ai_features.py tests/test_ai_features_providers.py -q
# market research has its own two files:
./.venv/Scripts/python.exe -m pytest tests/test_market_research.py tests/test_market_research_providers.py -q
```

55 tests for the image capabilities and 134 for market research, and they run **with none of the
optional dependencies installed** — which is the point.
They assert that every module imports on stdlib alone, that a clean interpreter importing
`app.ai_features` loads no `rembg`/`onnxruntime`/`torch`/`numpy`/`PIL`/`vtracer` (checked in a
subprocess, so an unrelated test cannot pollute the result), that the flags default off, and that
calling a disabled or uninstalled capability raises a typed error naming the variable or package
rather than an `ImportError`.

The hosted providers are exercised end to end against a stub placed in `sys.modules` — possible
only because the real import happens inside the function, so the lazy-import rule buys testability
as well as boot time. Every status code they can return is covered: 402 out of credits, 429 with
`Retry-After`, 403 bad key, timeouts, an unreachable host, a 200 that is not an image, and a
response too large to buffer.

What the automated tests cannot cover: a provider actually producing a good cutout. That needs the
dependency installed and, for the hosted pair, an account. §4 has the one-liner to try it by hand.

Both **local** providers were run by hand through the public entry points on 2026-07-26, in the
same throwaway venvs used for the measurements:

- `vectorise_image()` through `vtracer_local` returned 25 KB of real SVG for a 400×300 motif in
  142 ms.
- `remove_background()` and `separate_foreground()` through `rembg_local` (with `u2netp`) returned
  a PNG cutout and three layers at the source resolution — foreground RGBA, background RGBA, matte
  L. The layer invariants were checked pixel by pixel: the foreground's alpha is exactly the matte,
  the background's alpha is exactly its inverse, and the two layers carry identical RGB.

The hosted providers have never been run against the real services. Their request shape follows the
vendors' documentation and is covered by the stub tests; the first person with an account should
expect to spend ten minutes confirming it.

---

## 9. What is deliberately not done

- **No route, no queue job, no UI.** Nothing calls this package. Wiring it into
  `fieldrepo-queue` and storing derived assets is a separate decision with its own storage and
  cost consequences.
- **No fields in `app/core/config.py`.** The package reads its own settings so that a strictly
  optional feature cannot break the file that must never fail to load. When these features are
  turned on for real, the 37 names in `ai_features/settings.py::ENV_VARS` can be moved into
  `Settings` verbatim — the aliases are already the variable names — and `get_ai_settings()`
  changed to read from it. Every other module in the package goes through that one function, so it
  is a one-file change.
- **No entry in `backend/.env.example`.** This document is the reference until somebody enables a
  capability; adding thirty-seven commented-out variables to the template would suggest they are
  expected.
- **No local `potrace` provider.** It is the better tool for pure black-and-white line art, but it
  is an external binary rather than a wheel, and VTracer's `binary` colormode covers the block-print
  case adequately. If the tracing quality on real motifs turns out not to be good enough, potrace
  is the next provider to add: implement the interface in `providers/base.py`, add a descriptor to
  `registry.py`, keep every import inside the method.

---

## 10. Market research, in one page

The fourth capability, and the only one that is not an image operation.
**[MARKET_RESEARCH.md](MARKET_RESEARCH.md) is the document; this is the index entry.**

`research_market(brief)` takes a keyword or a `ResearchBrief` and returns comparable products —
name, seller, price, currency, source URL, retrieval timestamp — merged into the same
`PriceObservation` shape `app/services/market_analysis.py` already consumes, so the existing
distribution and price-band machinery runs on retrieved data unchanged.

Four things to know before reading further:

- **A retrieved price can never be counted as a respondent's.** It is stamped
  `source="RETRIEVED_LISTING"`, which is neither `RESPONDENT` nor `COMPETITOR`, so every existing
  filter in `market_analysis` excludes it with no new code; `assert_surveyed()` raises rather than
  filters if one gets into a surveyed sample. That is the property the whole design is arranged
  around.
- **Almost none of it is agentic.** Query planning, price parsing (including Indian digit grouping),
  currency normalisation, deduplication, outlier rejection and the merge are deterministic and
  unit-tested. The one thing that would genuinely need a model — reading a rambling free-text brief
  — is deliberately not built, because the app already captures craft, category, materials and
  district as controlled vocabularies. MARKET_RESEARCH.md §2 argues it properly.
- **Nothing crawls.** Every provider is a documented commerce API or a local file, which is why
  there is no robots.txt handling: the obligation was designed out rather than complied with.
  MARKET_RESEARCH.md §6 says exactly what an operator agrees to by enabling one.
- **The offline provider is the `auto` default** and needs nothing installed — a CSV price list on
  disk, answered on the device, in a village with no signal.

---

## 11. Transcript insights, in one page

For each transcript — design-workshop recordings and any other recording with one — the queue worker
writes a `TranscriptInsight` row ([DATA_MODEL.md](DATA_MODEL.md)): up to five English summary lines,
up to five key quotes in the speaker's own words with their English, and an English translation of
the whole transcript when it is in another language. Code:
`backend/app/services/transcript_insights.py`, the routes in
`backend/app/api/routes/transcript_insights.py`, the backfill in
`backend/scripts/backfill_transcript_insights.py`. The Field Repository has the same table, routes
and contract; each portal generates its own.

- **When it runs.** A job (`TRANSCRIPT_INSIGHTS`) is queued when a transcription lands COMPLETED with
  text, when an admin's "Transcribe now" does, and when a researcher replaces a transcript — unless
  the summary was edited by a researcher, which is never replaced automatically and shows as stale
  instead. The job is text only: it loads no audio, and it is not held to the processing window or
  the transcription cooldown. While the switch is off, nothing is queued and queued jobs wait.
- **Whose key.** Automatic runs and the backfill use the deployment's key and spend nobody's daily
  allowance. A researcher's Regenerate uses their own key when they have one, and counts one run
  against their daily writing-help allowance (`TRANSCRIPT_INSIGHTS` on `DwAiVerbDailyUsage`) when
  the provider answers: a stored version, or a refusal (key not accepted, request turned down, model
  declined) that closes the job at once. A busy or unreachable provider retries and spends nothing.
  Regenerate on an edited summary while an automatic job is active claims that job for the
  researcher, so it runs on their key instead of being skipped.
- **Consent.** The artisan's recorded answer is checked when Regenerate is pressed and again by the
  worker at the moment of sending (`dictation_consent.INSIGHTS`). Consent is assumed by default
  (owner decision, 2026-10-19): no answer sends, and a recorded refusal sends nothing.
- **Who sees it.** Exactly who may read the transcript: an insight is a copy of it, so a media row is
  encoded for the viewer and, if its transcript does not survive, neither does the insight. The
  uploader or an admin may edit or regenerate it, except a person who inspects or supervises a
  workshop the recording belongs to.
- **Provenance.** Every row carries provider, model, response model, prompt version
  (`transcript-insights/1`) and when it was generated. An edit changes the current row and stamps
  it from the server; the machine's output stays frozen in `generated`, and each regeneration is a
  new version.
- **Invented quotes are dropped.** A quote whose original words are not found in the transcript
  (case and spacing aside) is discarded before it is stored.

| Route | Who | What |
|---|---|---|
| `GET /api/media/{id}/insights` | anyone who may read the transcript | the view, with the full translation |
| `GET /api/media/insights?ids=a,b` | the same, per id; at most 50 | the views without translation text |
| `PATCH /api/media/{id}/insights` | uploader or admin | edit the current version (`version` must match) |
| `POST /api/media/{id}/insights/regenerate` | uploader or admin | queue a new version (202) |

All four answer 404 while the switch is off, and both clients then draw nothing.

---

## How this document is kept true

Most of this page is a statement about CODE — which providers exist, which environment variable turns
each one on, and what happens when one is off — and that half is checkable. The measured numbers are
not, and the split is what this section is for.

| Claim | What checks it | What it cannot check |
|---|---|---|
| The capabilities, the providers, and which variable enables each (§1–§4) | `cd backend && ./.venv/Scripts/python.exe -m pytest tests/test_ai_features.py tests/test_ai_features_providers.py -q` — the suite asserts that every module imports on stdlib alone, that the flags default OFF, and that a disabled or uninstalled capability raises a typed error naming the variable or the package | Whether a provider's own API still behaves as §2 describes. That is a third party's to change |
| The market-research half (§10) | `pytest tests/test_market_research.py tests/test_market_research_providers.py -q` | The same |
| Every repository path named anywhere here | `node docs/tools/check-docs.mjs`, which resolves them | Whether the path still does what the sentence says |
| "Nothing crawls" (§9) | Read the provider list in §2: each is a documented commerce API or a local file | — |

**The measured numbers in §7 are a DATED SNAPSHOT and nothing re-runs them.** They were taken on
2026-07-26, on one named machine, against a synthetic flat-colour motif chosen as the *easy* case.
They are labelled that way in the section itself. Re-measure — do not adjust — if the answer matters
to a decision, and put the new date beside the new figure.

**Re-read this page when** a provider is added to `backend/app/ai_features/providers/`, when a flag in
§3 is renamed, or when either test file above changes shape.


## Release 0.0.10: AI fixes

**Translation of unintelligible speech.** Gemini is told to write `[unclear]` when it cannot make out the original. Before 0.0.10 such an answer was shorter than 30% of the original, so the check that catches summaries rejected it twice and marked the turn FAILED. In the Field Repository on 3 November 2026 this happened to 16 single-turn transcripts made from older text transcripts (Hindi, Gujarati, Kannada, Tamil, Telugu and one with no detected language). Their source text was mostly repetitive or garbled speech-to-text output. From 0.0.10, an English answer that contains `[unclear]` skips the length check and the strict number check. An empty answer, or a short answer with no `[unclear]` marker, still fails. Digits in any Unicode script are read as ASCII digits when numbers are compared (`translate.numbers_in`).

**Models.** `GEMINI_MEASUREMENT_MODEL` defaults to `gemini-3.5-flash-lite` since 0.0.15, an owner choice "for now" recorded in DEFERRED_FOR_LAUNCH.md. Grid measurement moves to `gemini-3.7-flash` when the configured model returns 404. Photo captions and identity OCR read their own setting, `GEMINI_CAPTION_MODEL`, which stays on `gemini-3.8-flash`. `OPENAI_CHAT_MODEL` now defaults to `gpt-6-luna` (GPT-6 Luna). An OpenAI model in the GPT-5, GPT-6 or o-series is sent no `temperature`, because those models accept only the default (`ai_providers.openai_sampling`). A box that sets either variable keeps its own value.

**Refusals.** A Gemini prompt block (`promptFeedback.blockReason`), an empty candidate that finished for a safety reason, or an OpenAI `refusal` is now reported as declined (`ModelDeclined`), not as an empty answer. Text verbs return `REFUSED`, and the user sees that the model declined. They are not asked to try again. Transcript summaries close with `MODEL_DECLINED` and are not retried. Gemini's internal thought parts are never shown as the answer.

**Billing and timeouts.** A provider's HTTP 402 is reported as "the service's credit has run out", not as a refused request. A summary job that hits 402 is held for 15 minutes and spends no attempt, as the Gemini transcript pipeline already does. A timeout is reported as "took too long to answer".

**Refining transcripts without an OpenAI key.** When the deployment has no OpenAI key, refining a transcript runs on the deployment's resolved AI key (Gemini on the designer portal), so the Android Refine action works.

**Summary edit and regenerate on Android (H1).** Both apps now offer the web's Edit and Regenerate under a transcript's summary, gated by the server's `canEdit` and `canRegenerate`. Edit sends `PATCH /media/{id}/insights` with the version read, at most five lines of 400 characters and eight quotes, and the English only when it was opened for editing. Regenerate sends `POST /media/{id}/insights/regenerate` and, over a researcher's edits, asks "Regenerating replaces your edits." (Keep / Replace) before sending `discardEdits: true`. A version conflict, a consent refusal or a used-up allowance shows the server's own sentence. The logic is `data/TranscriptInsightEditing.kt`; the screens are `ui/TranscriptInsightEditor.kt`.

**AI suggestions on Android.** A workshop's stage index opens *AI suggestions* (`ui/designworkshop/DwAiLayersScreen.kt`), the handset's view of the AI layers the web already had: every machine suggestion on the workshop with its decision history (`GET /design-workshops/{id}/ai-layers` and `/ai-layers/decisions`), *Read in full* for one layer, and *Transcripts without a layer*, which registers a workshop transcript as a layer (`POST /design-workshops/{id}/ai-layers`) so it can be accepted for print. The button shows once the workshop is on the server, because suggestions live there. Before the first AI verb of an IST day the app reads `GET /design-workshops/ai-verb-allowance` once, so the remaining allowance it shows is the server's (`DwAiVerbAllowancePreflight` in `data/DwAiLayerReads.kt`). The stage 8 market findings panel falls back to the analysis last saved on the server (`GET /design-workshops/{id}/market-analysis`) when the phone holds no survey rows.

**Text provider (coordinator decision, 4 November 2026).** Every text verb on the deployment's key (proofread, expand, summarise, translate, captions, refine transcript, answer drafts, transcript summaries) runs on Gemini 3.8 Flash and falls back to Gemini 3.7 Flash when 3.8 returns 404 (`ai_providers.post_gemini`, `gemini_models`). An OpenAI or Anthropic deployment key is not used for these jobs, even when it is configured, unless an operator sets `AI_TEXT_PROVIDER=OPENAI` or `AI_TEXT_PROVIDER=ANTHROPIC` in the box `.env`. A user's own key still runs their own choice. When OpenAI is selected, the default model is `gpt-6-luna` (GPT-6 Luna). When Anthropic is selected, the default model is `claude-sonnet-5-5` (Claude Sonnet 5.5). Transcription keeps its own provider order. Prices per million tokens, input / output, as `price_per_mtok` in `ai_providers.py` records them: Gemini 3.8 Flash and 3.7 Flash USD 0.75 / 3.75, GPT-6 Luna USD 0.10 / 0.50 (its published price, set on 4 November 2026), Claude Sonnet 5.5 USD 2.00 / 10.00. On `GET /transcripts/{id}/versions`, cost and badges follow one rule: ADMIN, MASTER_ADMIN and MINISTRY_ADMIN see them, and no one else does.

**Refine transcript on the web (R1).** Under a stored transcript, the uploader and the content admins see Refine transcript and Refine & translate (`components/media/TranscriptRefine.tsx`, `lib/transcriptRefine.ts`, identical in both portals). The cost confirmation, its "Do not remind me again" switch (kept in this browser), the refined Markdown and Approve or Reject match Android. Approve saves through `POST /media/{id}/transcript`. Read-only record pages and held workshops show no control.

## Release 0.0.2: speech-to-text cost

Scribe v3 is billed at ElevenLabs' published batch rate, USD 0.20 an hour, plus USD 0.05 an hour for
keyterm prompting when key terms are sent ([pricing](https://elevenlabs.io/pricing/api)). A request
carries the recording's key terms (at most 1,000, the Scribe v3 limit), so it counts USD 0.25 an hour;
the `scribe_v2` retry sends none and counts USD 0.20. One rule, `chain.hourly_rate` in
`backend/app/transcription/chain.py`, sets the `SttUsage` ledger, the minutes a provider's spend cap
still buys, the monthly budget, the admin cost columns and the backfill estimate. Rows written before
0.0.2 keep the USD 0.22 an hour they were counted at.
