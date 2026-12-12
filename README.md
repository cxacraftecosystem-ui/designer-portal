<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme-kit/assets/hero-dark.svg">
  <img src="docs/readme-kit/assets/hero-light.svg" width="100%" alt="Design Prototype Workshop: capture every stage of a craft design workshop, hear every interview in English, and leave with the finished report">
</picture>

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://readme-typing-svg.demolab.com?font=Plus+Jakarta+Sans&weight=600&size=20&duration=2800&pause=900&color=C090F5&center=true&vCenter=true&width=760&lines=Every+stage+of+a+craft+design+workshop;Interviews+heard%2C+then+read+in+English;The+finished+report%2C+even+offline;One+API+for+web+and+Android">
    <img src="https://readme-typing-svg.demolab.com?font=Plus+Jakarta+Sans&weight=600&size=20&duration=2800&pause=900&color=762CB1&center=true&vCenter=true&width=760&lines=Every+stage+of+a+craft+design+workshop;Interviews+heard%2C+then+read+in+English;The+finished+report%2C+even+offline;One+API+for+web+and+Android" alt="Every stage of a craft design workshop. Interviews heard, then read in English. The finished report, even offline. One API for web and Android.">
  </picture>
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Release-0.0.8-1E1B2E?style=for-the-badge&labelColor=762CB1" alt="Release: 0.0.8">
  <img src="https://img.shields.io/badge/Web-Next.js_16-1E1B2E?style=for-the-badge&labelColor=762CB1" alt="Web: Next.js 16">
  <img src="https://img.shields.io/badge/API-FastAPI_·_Python_3.15-1E1B2E?style=for-the-badge&labelColor=762CB1" alt="API: FastAPI on Python 3.15">
  <img src="https://img.shields.io/badge/Android-Kotlin_+_Compose-1E1B2E?style=for-the-badge&labelColor=762CB1" alt="Android: Kotlin and Compose">
  <img src="https://img.shields.io/badge/AI-Scribe_v3_·_Gemini_3.8_Flash-1E1B2E?style=for-the-badge&labelColor=762CB1" alt="AI: Scribe v3 and Gemini 3.8 Flash">
  <img src="https://github.com/cxacraftecosystem-ui/designer-portal/actions/workflows/checks.yml/badge.svg" alt="Checks">
</p>

**Design Prototype Workshop** is the Ministry of Textiles' record of a craft design and prototype
workshop, built by the AI CoE at IIT Kharagpur. Designers capture every stage on a phone or in the
browser, at Basic, Standard and Advanced tiers; every interview is transcribed, translated into
English and made searchable; and the workshop ends with a finished Word or PDF report, written on the
phone itself when there is no signal.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme-kit/assets/stats-dark.svg">
  <img src="docs/readme-kit/assets/stats-light.svg" width="100%" alt="At a glance: three capture tiers, two clients on one API, two report formats, and the report built offline">
</picture>

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme-kit/assets/divider-dark.svg">
  <img src="docs/readme-kit/assets/divider-light.svg" width="100%" alt="">
</picture>

## Contents

| | |
|---|---|
| [What it does](#what-it-does) | the nine things the portal is for |
| [How it works](#how-it-works) | the workshop flow and the system around it |
| [The AI suite](#the-ai-suite) | transcription, translation, Ask, drafts, quote cards, measurement, on-device models |
| [Transcripts](#transcripts) | the pipeline, the viewer, the upload choice and the admin switches |
| [Questionnaires](#questionnaires) | one engine on four clients, recording chips and filters |
| [Ministry](#ministry) | sanction orders, the annual plan, inspections and exports |
| [Data and exports](#data-and-exports) | the data browser, reports, datasets and the craft master list |
| [Offline and Android](#offline-and-android) | the outbox, the report on the phone, the release line |
| [Server and infrastructure](#server-and-infrastructure) | boxes, blue/green, memory, backups |
| [Security](#security) | roles, two-factor sign-in, consent, Aadhaar behind flags |
| [CI and releases](#ci-and-releases) | what every push proves, and how a release ships |
| [Quick start](#quick-start) | running it from a clone |
| [Documentation](#documentation) | where every question is answered |

## <img src="docs/readme-kit/assets/icons/layers.svg" width="32" align="top" alt="">&nbsp; What it does

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme-kit/assets/cards-dark.svg">
  <img src="docs/readme-kit/assets/cards-light.svg" width="100%" alt="What the portal does: capture, offline, reports, interviews, questionnaires, AI help, data, the Ministry and security">
</picture>

| Area | What a user gets | Read more |
|---|---|---|
| Capture | 22 numbered stages, declared once as data in `backend/app/services/stage_definitions.py`; the capture form, the completeness gate and the report all walk the same declaration | [DESIGN_WORKSHOP.md](docs/DESIGN_WORKSHOP.md) |
| Reports | `ReportDocument` (`backend/app/services/report_model.py`) renders to OOXML and ReportLab on the server and to `DocxWriter` / `PdfWriter` on the phone | [DESIGN_WORKSHOP.md](docs/DESIGN_WORKSHOP.md) |
| Interviews | Scribe v3 transcripts in speaker turns, English by Gemini 3.8 Flash, a karaoke viewer, copy and download in five formats | [TRANSCRIPT_PIPELINE.md](docs/TRANSCRIPT_PIPELINE.md) |
| Questionnaires | the shared engine in `backend/app/questionnaire/`, 92 features tagged on every client in `shared/questionnaire-features.json` | [ARCHITECTURE.md](docs/ARCHITECTURE.md) |
| AI help | Ask, autodraft, refine, summaries, quote cards, glossary, measurement, captions, identity OCR | [AI_FEATURES.md](docs/AI_FEATURES.md) |
| Data | `/data` browser, Excel report, streamed datasets, transcripts in every export | [DATASET_API.md](docs/DATASET_API.md) |
| Ministry | sanction orders, annual plan, inspections, ratings, dashboard, monthly packs | [MINISTRY_EXPORTS.md](docs/MINISTRY_EXPORTS.md) |
| Crafts | the Ministry's master list: 9 categories, their sub-categories and every craft, identical in both portals | [CRAFTS.md](docs/CRAFTS.md) |
| Access | eleven roles, scoped grants, two-factor sign-in, opt-out consent | [PERMISSIONS.md](docs/PERMISSIONS.md) |

## <img src="docs/readme-kit/assets/icons/workflow.svg" width="32" align="top" alt="">&nbsp; How it works

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme-kit/assets/pipeline-dark.svg">
  <img src="docs/readme-kit/assets/pipeline-light.svg" width="100%" alt="How a workshop flows: capture, sync, transcribe, review, report, archive">
</picture>

Both clients talk to one FastAPI service. Media never passes through it: clients upload straight to S3
with presigned URLs, and a separate queue worker does the heavy work (transcription, translation,
measurement, search indexing, e-mail) so the API stays fast.

```mermaid
%%{init: {"theme":"base","fontFamily":"Inter, ui-sans-serif, system-ui, -apple-system, Segoe UI, Roboto, Helvetica, Arial, sans-serif","themeVariables":{"fontSize":"15px","primaryColor":"#F2E9FE","primaryTextColor":"#1E1B2E","primaryBorderColor":"#9148D2","secondaryColor":"#FAEECD","secondaryTextColor":"#1E1B2E","secondaryBorderColor":"#CD9200","tertiaryColor":"#F3F1FA","tertiaryTextColor":"#1E1B2E","tertiaryBorderColor":"#A7A3BC","mainBkg":"#F2E9FE","nodeBorder":"#9148D2","nodeTextColor":"#1E1B2E","lineColor":"#AA69E9","textColor":"#857F9E","edgeLabelBackground":"#F9F5FF","clusterBkg":"#F9F5FF","clusterBorder":"#D6B6FB","titleColor":"#762CB1"}}}%%
flowchart LR
  subgraph Clients
    W["Web<br/>Next.js 16 on Vercel"]
    A["Android<br/>Kotlin + Compose"]
  end
  subgraph AWS["AWS ap-south-1"]
    CF["CloudFront<br/>dual-stack HTTPS"]
    NG["nginx<br/>blue / green"]
    API["API<br/>FastAPI, uvicorn"]
    WK["Queue worker<br/>fieldrepo-queue"]
    S3[("S3<br/>media, backups")]
  end
  PG[("Postgres 17<br/>managed")]
  EL["ElevenLabs<br/>Scribe v3"]
  GM["Gemini<br/>3.8 Flash"]
  W --> CF
  A -->|offline outbox| CF
  CF --> NG --> API
  API --> PG
  WK --> PG
  W -->|presigned PUT| S3
  A -->|presigned PUT| S3
  WK --> S3
  WK -->|audio, consent re-read| EL
  WK -->|text| GM
  classDef accent fill:#762CB1,stroke:#5F1C93,color:#FFFFFF
  classDef gold fill:#FAEECD,stroke:#CD9200,color:#1E1B2E
  class API accent
  class PG,EL,GM gold
```

The stage set is declared once, in `backend/app/services/stage_definitions.py`, against the machinery in
`backend/app/services/stage_schema.py`. Clients fetch `GET /api/design-workshops/schema`, cache it by its
`version`, and draw every stage from it; validation, the completeness gate, the report and the research
export read the same declaration. Answers live as JSON in `DwStageEntry.data`, and a short list of
promoted fields is also written to indexed columns so lists and datasets can filter without scanning.

## <img src="docs/readme-kit/assets/icons/sparkles.svg" width="32" align="top" alt="">&nbsp; The AI suite

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme-kit/assets/cards-ai-dark.svg">
  <img src="docs/readme-kit/assets/cards-ai-light.svg" width="100%" alt="The AI suite: transcription, translation, Ask, drafts, quote cards, glossary, measurement and reading, on-device models, and the budget">
</picture>

**Provider defaults.** Every text job on the deployment's key runs on **Gemini 3.8 Flash** and falls
back to **Gemini 3.7 Flash** when 3.8 answers 404. OpenAI (**GPT-6 Luna**, `gpt-6-luna`) or Anthropic
(**Claude Sonnet 5.5**, `claude-sonnet-5-5`) are used only when an operator sets `AI_TEXT_PROVIDER`, or
when a user runs their own key. Speech-to-text keeps its own ranked chain.

| Capability | Where | Model or engine | Runs |
|---|---|---|---|
| Transcription | queue worker | ElevenLabs Scribe v3, key terms from the craft | server |
| Translation, summary, quotes, craft terms | queue worker | Gemini 3.8 Flash, one structured pass | server |
| Ask this interview | transcript viewer | Gemini 3.8 Flash, answers cite the turns | server |
| Draft answers from a recording | questionnaire, transcript viewer | Gemini 3.8 Flash; drafts wait for approval | server |
| Refine transcript, refine and translate | web and Android | the deployment's text provider | server |
| Quote cards | transcript viewer | rendered image plus audio clip; withdrawn consent blocks it | server |
| Craft glossary | transcript viewer | terms Gemini heard, counted per craft | server |
| Writing help: proofread, expand, summarise, translate | stage fields | the text provider, a daily allowance per person | server |
| Grid measurement, photo captions, identity OCR | product, tool, artisan forms | `GEMINI_MEASUREMENT_MODEL` (Gemini 3.8 Flash, 3.7 on 404) | server |
| Photo geometry, identity OCR | Android | on-device geometry and ML Kit text recognition | phone |
| Dictation | Android | on-device `SpeechRecognizer`, sherpa-onnx omnilingual ASR | phone |
| Stage writing help offline | Android | Gemma 4 E2B / E4B on LiteRT | phone |
| Voice Isolator | admin switch | ElevenLabs audio isolation, off by default | server |

**Guard rails.** The two switches `AI_FEATURES_ENABLED` and `AI_TRANSCRIPT_INSIGHTS_ENABLED` gate every
route (404 while off; both are on in production). Consent is opt-out: no answer sends, a recorded
refusal sends nothing, and it is re-read immediately before every external call. Spend is capped per
portal at **USD 100 a month** (`AppSetting.transcriptMonthlyBudgetUsd`): admins are told at 80 %, and at
100 % transcription pauses and translation waits. A provider's 402 holds the job for 15 minutes without
spending an attempt; a refusal is reported as declined and never retried. Cost and model badges are
shown only to Admin, Master Admin and Ministry Admin.

## <img src="docs/readme-kit/assets/icons/mic.svg" width="32" align="top" alt="">&nbsp; Transcripts

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme-kit/assets/pipeline-transcript-dark.svg">
  <img src="docs/readme-kit/assets/pipeline-transcript-light.svg" width="100%" alt="How a recording becomes an English transcript: upload, consent, Scribe v3, turns, Gemini 3.8 Flash, the viewer">
</picture>

```mermaid
%%{init: {"theme":"base","fontFamily":"Inter, ui-sans-serif, system-ui, -apple-system, Segoe UI, Roboto, Helvetica, Arial, sans-serif","themeVariables":{"fontSize":"15px","primaryColor":"#F2E9FE","primaryTextColor":"#1E1B2E","primaryBorderColor":"#9148D2","lineColor":"#AA69E9","textColor":"#857F9E","noteBkgColor":"#FAEECD","noteTextColor":"#1E1B2E","noteBorderColor":"#CD9200","actorBkg":"#F2E9FE","actorBorder":"#9148D2","actorTextColor":"#1E1B2E","actorLineColor":"#AA69E9","signalColor":"#AA69E9","signalTextColor":"#857F9E","labelBoxBkgColor":"#F2E9FE","labelBoxBorderColor":"#9148D2","labelTextColor":"#1E1B2E","loopTextColor":"#857F9E","activationBkgColor":"#E7D5FE","activationBorderColor":"#9148D2","sequenceNumberColor":"#FFFFFF"}}}%%
sequenceDiagram
  autonumber
  participant C as Client
  participant API
  participant W as Worker
  participant S as Scribe v3
  participant G as Gemini 3.8 Flash
  C->>API: media/complete, transcribe ticked
  API-->>C: MediaFile with the choice stored
  W->>W: consent, budget and pause checked
  W->>S: audio, or a video's first sound track
  S-->>W: words, speakers, timings
  W->>W: TranscriptVersion of turns
  W->>G: turns keyed by id
  G-->>W: English, summary, quotes, terms
  Note over W,G: refusal marks DECLINED, 402 holds 15 minutes
  C->>API: GET /api/transcripts/id
  API-->>C: TranscriptView
```

| The viewer | What it does |
|---|---|
| Tabs | Original, English, Side by side; turns already in English are marked and never sent |
| Karaoke | the playing word lights up; a video's transcript plays in a video player, synced |
| Reading mode | a clean page of turns without the controls |
| Auto-follow | the view keeps the playing turn in sight until you scroll away |
| Marks | mark a moment on the timeline; all-marks toggle, mark bubbles, per-speaker colours |
| Speakers | name each speaker once; it applies to every turn, version and copy |
| Edits | per-turn edit with history; an edited original marks its English out of date |
| Copy and download | original, English or both; Markdown, Word, `.srt`, `.vtt`, with or without timestamps |
| Declined English | an editor types or pastes it (`POST /api/transcripts/{mediaId}/english`); others see a neutral notice |
| Offline | Android keeps opened transcripts for offline reading |

**Upload choice (0.0.10).** Every non-questionnaire upload shows a *Transcribe and translate* box per
audio or video file, off by default, plus one toggle for the batch. The choice is stored on the row
(`transcribeRequested`, `transcribeRequestSource`, `transcribeRequestedAt`) and travels through the
offline outbox. Video is transcribed as its sound only: ffmpeg extracts the first audio track to the
work directory, it is sent, and it is deleted; the stored video never changes. Questionnaire takes have
no box and are always queued.

| Admin switch (Settings, master admin) | Default | Effect |
|---|---|---|
| Transcribe and translate all new videos | off | every new video is queued; the upload box shows pre-ticked and locked |
| Transcribe and translate all new audio | off | the same for audio |
| Transcribe and translate all previously uploaded media | **off (D40)** | the queue worker queues at most 25 at a time, oldest first, inside the budget; turning it on shows files, hours and cost and needs confirmation |
| Voice Isolator | off | cleans audio before it is sent |
| Transcription paused | per portal | the queue selects no transcription job |

## <img src="docs/readme-kit/assets/icons/notebook-pen.svg" width="32" align="top" alt="">&nbsp; Questionnaires

One questionnaire engine (`backend/app/questionnaire/`) serves both portals, byte-identical and copied
from here by `scripts/sync_questionnaire.py`. Every feature is a row in
`shared/questionnaire-features.json` and must be tagged by a test on all four clients (designer web and
Android, Field Repository web and Android), or Checks fails.

```mermaid
%%{init: {"theme":"base","fontFamily":"Inter, ui-sans-serif, system-ui, -apple-system, Segoe UI, Roboto, Helvetica, Arial, sans-serif","themeVariables":{"fontSize":"15px","primaryColor":"#F2E9FE","primaryTextColor":"#1E1B2E","primaryBorderColor":"#9148D2","lineColor":"#AA69E9","textColor":"#857F9E","attributeBackgroundColorOdd":"#FFFFFF","attributeBackgroundColorEven":"#F9F5FF","relationColor":"#AA69E9","relationLabelBackground":"#F9F5FF","relationLabelColor":"#1E1B2E"}}}%%
erDiagram
  FORM ||--o{ SECTION : has
  SECTION ||--o{ QUESTION : asks
  WORKSHOP ||--o{ BINDING : uses
  FORM ||--o{ BINDING : "bound as"
  WORKSHOP ||--o{ SESSION : holds
  SESSION ||--o{ PARTICIPANT : "who was there"
  SESSION ||--o{ TAKE : records
  TAKE ||--o| TRANSCRIPT : "heard as"
  QUESTION ||--o{ ANSWER : "answered by"
  TAKE ||--o{ ANSWER : "proposes"
```

| Family | Features | Highlights |
|---|---:|---|
| A. Forms | 20 | workbook pro-forma and import, author your own, templates, kinds, locks, offline authoring |
| B. Sessions and takes | 40 | join codes and QR, coverage grid, crash-safe recording, resumable upload, revisions, inbox |
| C. Answers | 10 | voice notes, *Use as answer*, AI drafts, rich text, GPS place, merge |
| D. Rules | 4 | three section states, default forms, typed or recorded both count |
| E. Recording chips and filters | 9 | chips for section, form, artisans, dates, workshop, language, duration; tap a chip to filter; filters survive navigation and work offline on Android |
| F. Transcription choice | 7 | per-file box, batch toggle, admin switches, backfill, outbox, takes always queued |
| H, R | 2 | summary edit and regenerate, refine transcript |

## <img src="docs/readme-kit/assets/icons/landmark.svg" width="32" align="top" alt="">&nbsp; Ministry

Ministry and administrative surfaces are **web only** by decision
([DECISION-ministry-surfaces-web-only.md](docs/DECISION-ministry-surfaces-web-only.md)); the designer's own
work is on both clients.

| Surface | Web route | Who |
|---|---|---|
| Ministry dashboard | `/ministry-dashboard` | Ministry Admin and the directorate |
| Sanction orders, import from Excel | `/sanction-orders` | Ministry Admin, admins |
| Annual plan, Excel export | `/annual-plan` | Ministry Admin, admins |
| Workshop approvals and inspections | `/design-workshop-approvals`, `/design-workshop-inspections` | appointed directors and inspectors |
| Design review and ratings | `/design-review` | reviewers |
| Officers and designers registers | `/officers`, `/designers` | Ministry Admin, admins |
| Monthly export packs | `/ministry-exports` | built, **off** until `MINISTRY_EXPORTS_ENABLED` (D8) |
| Weekly digest | `/digest` | e-mailed summary |

## <img src="docs/readme-kit/assets/icons/database.svg" width="32" align="top" alt="">&nbsp; Data and exports

| Export | How | Notes |
|---|---|---|
| Data | `/data`: one search across artisans, tools, crafts, recordings and transcripts; the folder tree; a folder card with *Download folder* and *Report (.xlsx)*; Files, Tables and Transcripts tabs; one downloads tray | sizes before download, multi-select with a sticky bar, previews with the transcript following playback, table search on the server from a cached report, report options, saved views, workshop coverage; zips stream to disk in a background worker and keep going in a hidden tab; removed recordings never ship ([DATA_EXPLORER.md](docs/DATA_EXPLORER.md), [DATA_EXPLORER_WEB.md](docs/DATA_EXPLORER_WEB.md)) |
| Android data browser | *Data* screen: tree first, search on top, one *Download* button | zips run in the background with a notification and Cancel ([Play declaration](docs/ANDROID_BACKGROUND_DOWNLOADS.md)) |
| Data page report | subfolders load their tables, the root on click | 200-row preview searched over every row on the server, a CSV per sheet; the `.xlsx` stays complete; one build at a time, "Busy, retrying in 60 s" on `503` + `Retry-After` (D39) |
| Transcripts | a sheet in every report, `.md` / `.docx` / `.srt` / `.vtt` per recording, or all formats in one zip per recording or per folder | the hand-added English travels with every copy |
| Datasets | `/api/datasets/{name}.ndjson` and `.csv`, streamed, keyset-paged | `X-Dataset-Total` proves completeness; admin credentials only |
| Questionnaires | workbook export, artisan record CSV, corpus export | |
| Ministry packs | monthly registers-only pack | off until D8 |

**Tools across workshops** (0.0.11): a tool linked to several artisans shows under every workshop
those artisans belong to, on every read surface: the data browser, reports and `.xlsx`, the folder
zip, the dataset bundle, the tools filters, both searches and the datasets API. The tool sheet's
**Linked workshops** column names the tool's own workshop and every workshop of its artisans, and
**Artisan** names every linked artisan, both pruned to what the reader may see
([DATA_MODEL.md](docs/DATA_MODEL.md#where-a-linked-tool-shows-up-added-2026-11-04)).

The **craft master list** is the Ministry's Annexure I, seeded by migration `20261104090000_craft_master_list`
from `backend/app/data/craft_master_list.json` (byte-identical in both portals). Pickers read
`GET /crafts/catalogue` (with `ETag`); stage 1 accepts only a craft on the list.

## <img src="docs/readme-kit/assets/icons/wifi-off.svg" width="32" align="top" alt="">&nbsp; Offline and Android

The Android app (`com.designprototype.workshop`, min SDK 26, target SDK 37) keeps working with the radio
off: forms save to an outbox, media is staged, the report is written on the phone, and everything syncs
in order when a signal returns. The web has the same outbox in IndexedDB (`frontend/lib/offline.ts`).

```mermaid
%%{init: {"theme":"base","fontFamily":"Inter, ui-sans-serif, system-ui, -apple-system, Segoe UI, Roboto, Helvetica, Arial, sans-serif","themeVariables":{"fontSize":"15px","primaryColor":"#F2E9FE","primaryTextColor":"#1E1B2E","primaryBorderColor":"#9148D2","lineColor":"#AA69E9","textColor":"#857F9E","transitionColor":"#AA69E9","transitionLabelColor":"#857F9E","stateLabelColor":"#1E1B2E","stateBkg":"#F2E9FE","compositeBackground":"#F9F5FF","compositeTitleBackground":"#F2E9FE"}}}%%
stateDiagram-v2
  [*] --> Queued: saved with no signal
  Queued --> Sending: connection returns
  Sending --> Created: record accepted
  Created --> Uploading: media for the new id
  Uploading --> [*]: entry removed
  Sending --> Queued: unreachable, 5xx, 408, 429
  Sending --> SignIn: 401
  SignIn --> Queued: signed in again
  Sending --> Refused: 4xx, kept for the user
  Uploading --> Uploading: resumes where it stopped
```

| Android | |
|---|---|
| Version | **0.0.8**, versionCode 50 (the line restarted at 0.0.1 on 9 Nov 2026, after 0.0.16; codes keep rising) |
| Toolchain | AGP 9.5.3, Gradle 9.9.4, Kotlin 2.5, JDK 27, Compose, R8 with a 4 GB Gradle heap |
| Network | CloudFront over HTTPS, dual-stack, so IPv6-only mobile networks work |
| Updates | in-app release check against the published APK; `publish-android.yml` refuses a code at or below the live one |
| Parity | everything a designer does is on both clients; ministry and admin surfaces are web only |

## <img src="docs/readme-kit/assets/icons/server.svg" width="32" align="top" alt="">&nbsp; Server and infrastructure

| Piece | Today (read 4 Nov 2026) |
|---|---|
| API box | `designrepo-api`, **t3.medium** (4 GB), Ubuntu 26.04.1, encrypted gp3 |
| Runtime | CPython 3.15.2 from python-build-standalone 20261026; the venv is built on the GitHub runner |
| Processes | `fieldrepo-api@8000` / `@8001` (blue/green behind nginx), `fieldrepo-queue` worker |
| Memory | API 281 MB + query engine 26 MB, worker 186 MB + 23 MB (PSS); 1.1 GB of 3.8 GB used |
| Swap | 2 GB `/swapfile` plus a 4 GB release swap; 46 MB in use |
| Edge | CloudFront in front, origin locked to its prefix list and an `X-Origin-Verify` header |
| Database | managed Postgres 17.11 in ap-south-1; where it runs is recorded once, in [ENVIRONMENT.md](docs/ENVIRONMENT.md) |
| Web | Vercel, Node 26.x |

```mermaid
%%{init: {"theme":"base","fontFamily":"Inter, ui-sans-serif, system-ui, -apple-system, Segoe UI, Roboto, Helvetica, Arial, sans-serif","themeVariables":{"fontSize":"15px","primaryColor":"#F2E9FE","primaryTextColor":"#1E1B2E","primaryBorderColor":"#9148D2","lineColor":"#AA69E9","textColor":"#857F9E","edgeLabelBackground":"#F9F5FF"}}}%%
flowchart LR
  B[[Release built on the runner]] --> U[Unpack beside the live slot]
  U --> S{Idle slot healthy?}
  S -->|yes| N[nginx points at the new slot]
  S -->|no| K[Old slot keeps serving]
  N --> Q[Queue worker restarted]
  Q --> D([Deployed])
  N -.->|blue_green.sh rollback| R[Previous slot]
  classDef accent fill:#762CB1,stroke:#5F1C93,color:#FFFFFF
  class N accent
```

The optimisations that made the box fit, each measured before it shipped:

| Change | Effect |
|---|---|
| Prisma types split: `types.py` becomes a shim, the TypedDicts move to `types.pyi` | `import prisma` 1,434 MiB to 128 MiB; API start 87 s to 14 s |
| `from __future__ import annotations` in the generated client | import on Python 3.14+ from over 17 minutes to seconds |
| Query optimisation (0.0.2) | batched relation loads; idle sweeps once a minute instead of every pass |
| Data page report on click (0.0.9) | one build at a time, `malloc_trim(0)` after each; Field Repository API 295 MB to 166 MB |
| Transcription work directory | `TRANSCRIPTION_WORK_DIR` under the backend, 2048 MB budget, files over 180 minutes swept (D37) |
| Separate queue worker | heavy jobs never share a process with requests |

**Backups.** `backup-db.yml` dumps the public schema nightly to S3 (21:17 UTC), keeps one a week for a
year, and a second run (09:23 UTC) fails unless the dump the schedule says should exist by now is there:
today's IST date once IST is past the 02:47 slot plus six hours of grace, yesterday's before that
(`scripts/ci/backup_freshness.sh`, 0.0.9). The bucket replicates to Hyderabad. `monitor.yml` probes the API,
its readiness and the web sign-in every 15 minutes and opens an issue on an outage.

## <img src="docs/readme-kit/assets/icons/shield-check.svg" width="32" align="top" alt="">&nbsp; Security

Eleven tiers, strictly ordered. Each inherits everything below it, and you act only on someone ranked
strictly below you. Per-user grants (`canManageQuestionnaire`, `canReview`, `canViewProvenance`,
`canDownloadDataset`) lift one capability for a lower tier.

| Tier | Rank | Powers |
| --- | --- | --- |
| `MASTER_ADMIN` | 60 | Reserved for `MASTER_ADMIN_EMAIL`. Everything, plus provider keys, repository settings and app releases. |
| `ADMIN` | 50 | Delete accounts and records, grant capabilities, decide who may sign in, grant workshop access, approve late submissions. |
| `MINISTRY_ADMIN` | 48 | **Not an admin.** Provisions password accounts below it, names a workshop's posts, reviews and rewrites records from Regional Director down. |
| `REGIONAL_DIRECTOR` | 45 | An assistant director's powers, one tier wider. Reads stage data on screen; cannot export it. |
| `ASSISTANT_DIRECTOR` | 42 | First tier that may rewrite a professor's record. Runs a workshop it holds. |
| `PROFESSOR` | 40 | Craft, workshop and questionnaire management, dataset download, editing records of anyone below. |
| `INSPECTOR` | 37 | Inspector / Reviewer: approves, rejects and sends back designers' work. Does not run workshops or sign reports. |
| `DESIGNER` | 35 | Runs workshops and signs the report: the 22 stages, custom sections, AI layers, exports. |
| `RESEARCHER` | 30 | Creates and edits their own records, runs questionnaire interviews. |
| `FIELD_CONTRIBUTOR` | 20 | Populates existing records. Cannot create them. |
| `CROWDSOURCE_VOLUNTEER` | 10 | Default for new Google accounts. Uploads media, answers questionnaires, comments. |

Running a workshop is a set (`DESIGN_WORKSHOP_ROLES`), not a rank floor: a professor outranks a
designer and still cannot run one. Whoever inspects or supervises a workshop never writes it. The full
matrix and the review state machine: [PERMISSIONS.md](docs/PERMISSIONS.md).

| Control | State |
|---|---|
| Two-factor sign-in | TOTP, six-box code entry; the secret is encrypted with `TWO_FACTOR_ENCRYPTION_KEY` (GitHub secret, SSM backup) |
| Sessions | a password change ends every other session; temporary passwords must be changed first |
| Consent | one append-only `Consent` ledger shared by both portals; opt-out, re-read before every send |
| Aadhaar | offline QR / XML and online OTP built **dark**: `AADHAAR_OFFLINE_VERIFICATION_ENABLED` and `AADHAAR_ONLINE_AUTH_ENABLED` are off until the Ministry's AUA approval (D3) |
| Database | the app connects only as Postgres; the provider's Data API is not used |
| Media | SSE on S3, type validated at upload, presigned writes only |
| Edge | CloudFront-only origin, HSTS forced, rate limits keyed on the viewer |

## <img src="docs/readme-kit/assets/icons/git-branch.svg" width="32" align="top" alt="">&nbsp; CI and releases

Every push runs **Checks** (`checks.yml`): backend tests on a migrated Postgres, web typecheck, lint and
unit specs, browser runs of the map, questionnaire, transcript viewer and list navigation, the docs
check, packaging, questionnaire parity across both portals, the unify migration, the deploy scripts and
the **comment stripper**. The codebase carries no comments; `scripts/tools/strip_comments.py --check`
fails a push that adds one. `android-build.yml` and `android-emulator.yml` (API 37) prove the app, and
`readme-check.yml` proves every README asset and diagram.

```mermaid
%%{init: {"theme":"base","fontFamily":"Inter, ui-sans-serif, system-ui, -apple-system, Segoe UI, Roboto, Helvetica, Arial, sans-serif","themeVariables":{"fontSize":"15px","primaryColor":"#F2E9FE","primaryTextColor":"#1E1B2E","primaryBorderColor":"#9148D2","lineColor":"#AA69E9","textColor":"#857F9E","edgeLabelBackground":"#F9F5FF","clusterBkg":"#F9F5FF","clusterBorder":"#D6B6FB","titleColor":"#762CB1"}}}%%
flowchart LR
  F[Feature branches] --> R[release/x.y.z]
  R --> C{Checks, Android build,<br/>emulator, README check}
  C -->|green| M[main, merged locally]
  M --> DB[deploy-backend<br/>blue/green]
  M --> DF[deploy-frontend<br/>Vercel]
  M --> PA[publish-android]
  classDef accent fill:#762CB1,stroke:#5F1C93,color:#FFFFFF
  class C accent
```

One release per platform at a time: everything is batched, checked once and deployed once.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme-kit/assets/timeline-dark.svg">
  <img src="docs/readme-kit/assets/timeline-light.svg" width="100%" alt="Releases: 0.0.4 the transcript pipeline, 0.0.6 the viewer, 0.0.7 latest runtimes, 0.0.9 old transcripts and the Data page, 0.0.10 video and the upload choice, 0.0.11 tools across workshops">
</picture>

| Release | Live | Android code | What shipped |
|---|---|---:|---|
| 0.0.2 | 22 Oct 2026 | 28 | query optimisation, questionnaire phases 1 and 2, author-or-admin form edits |
| 0.0.3 | 23 Oct 2026 | 29 | one shared questionnaire engine, the parity registry, questionnaires v2 switched on |
| 0.0.4 | 31 Oct 2026 | 30 | the Scribe v2 and Gemini 3.8 Flash pipeline: speaker turns, English, summaries, the viewer with karaoke, Ask, autodraft, glossary, quote cards, the budget; recording chips and filters |
| 0.0.5 | 1 Nov 2026 | 31 | name a speaker from a sample, timeline marks, copy and download without timestamps, a parallel translation lane, the Gemini billing hold, the Voice Isolator switch |
| 0.0.6 | 1 Nov 2026 | 32 | clean previews, coverage hover, reading mode, marks, auto-follow, transcripts in the data browser, temp-file fix (D37) |
| 0.0.7 | 1 Nov 2026 | 33 | Python 3.15.2, Node 26, AGP 9.5, Gradle 9.8.2, Next 16.4 |
| 0.0.9 | 3 Nov 2026 | 34 | old transcripts translate (D38), Data page report on click (D39) |
| 0.0.10 | 4 Nov 2026 | 35 | video transcription, the upload choice, admin switches, backfill switch (off, D40), Gemini 3.8 Flash first with GPT-6 Luna and Claude Sonnet 5.5 only when selected, refine on every client, AI suggestions on Android, no comments in code, the README kit |
| 0.0.11 | 4 Nov 2026 | 36 | a tool linked to several artisans shows under every workshop those artisans belong to, on every read surface; web and Android tool rows name every linked artisan |
| 0.0.12 | 5 Nov 2026 | 37 | the data explorer: tree first with search as its toolbar and every download in one place, sizes before a download, multi-select, thumbnails and previews, table search and a CSV per sheet, all transcript formats in one zip, removed recordings never ship, audio as `.mp4` with the original as fallback, downloads that stream and resume |
| 0.0.13 | 5 Nov 2026 | 38 | the data explorer redesign: report queue and options, saved views, new-since-you-looked counts, live report links, waveforms and clear voices, the workshop overview, a transcripts `.docx`, folder counts and sizes, resumable folders, scheduled reports; Android background downloads |
| 0.0.14 | 6 Nov 2026 | 39 | every list reaches its last record on web and Android, with paging where the server stopped short; screens true to their approved design boards; the Data report shows its status filter in its options, with root questionnaires in the report; the Android publish waits for the live backend |
| 0.0.15 | 8–9 Nov 2026 | 40 | Released in stages: the servers and web went live on 8–9 Nov 2026 (shipped then as 0.0.15, 0.0.16 and a final batch), and Android publishes once, as 0.0.15 (builds 40 in DR, 35 in FR); there was no Android publish for 0.0.15 or 0.0.16, and versionCodes 41 and 42 (FR 36 and 37) were never published. Android Data opens on its folders again on every phone and tablet, without flooding the server; links, saved views and locate open what they name, with the real media type and an error tone when they cannot; tablets list subfolders beside the tree; `/data/go/media` JSON names its mediaType; messages show on Data too, Back returns to the folder you were in, cluster results open their workshops, a saved view that cannot be reached says so; the backend reuses one S3 client built under a lock; Search everything clears the jump field, a record outside any folder and new errors scroll into view on tablets, and the completion matrix answers an artisan outside the chosen workshops instead of a 404; thumbnails show whole portrait photos letterboxed in their frames; a search hit with no folder opens its record page, and Open in Data is offered only where the record can be located; each recording gets its own audio player; the expanded audio view opened from a record shows size and length and has Save; the workshop overview Review column reads Approved, Pending or Partly approved with the counts beneath; a partly failed download card is amber, never green; security (sec-0017): sign-in, accounts, roles and roster hardened, one transcript-withholding rule with identity-number probes closed, media served only through short-lived signed URLs with bounded uploads and a private bucket after the cut-over, a main-only release pipeline with pinned SSH host keys, account-bound offline queues and bounded API work, spreadsheet formulas neutralised in CSV; the client address trusts forwarding headers only from a verified proxy, counted in hops; PDF and image measuring and every ffmpeg input are bounded in size, time and protocol; the paid-AI allowance is counted in the database so a restart or the queue worker shares it; expired signed media URLs refresh before display or on error; opening a quick-jump result puts the keyboard away; the Data audio service no longer restarts itself after Android kills the app; Transcripts counts read as loading, never 0; CI cancels superseded runs, skips suites a change cannot affect, shards the slowest jobs and proves each security fix fails without it; a merge undo no longer relinks a record the survivor unlinked, report extras withhold design-workshop rows from readers who may not download them, and an approval refuses AI-layer or custom-section changes made after the report was opened; held workshop drafts from another account can be kept or discarded; workshop templates are built off the event loop; web error pages: not found (Go back, Home), no access (Request access on workshops), session ended (signing in returns to the same page), something went wrong (Try again, Home, reference), app failed to load (Reload), offline and service unavailable (retries on a countdown), and a record whose API answers 401, 403, 404, 5xx or never arrives draws the matching page inside the app shell; migrations `password_issuer_known` and `paid_ai_spend`; photo measurement reads with `gemini-3.5-flash-lite` for now, while photo captions and identity OCR keep `gemini-3.8-flash` under their own `GEMINI_CAPTION_MODEL`; a failed media job no longer lingers once retried: a new job reuses the failed row for the same file and type (keeping the transcription parts already paid for), a completed job removes the failures it supersedes in the same transaction, and every failed list and count leaves superseded rows out; data step: `python scripts/clear_superseded_failed_jobs.py --dry-run`, then without `--dry-run`, once on each box; every Data list sorts by name, date recorded, date added, last modified, size, duration or type, and mixed lists also by workshop, artisan, craft or review status, in order across every page and remembered per person and folder level, on web and Android; Android (fix-0015-android2): system Back from a record opened in top search returns to the search with its query and results and no keyboard; every top-level screen survives process death; notifications, pending counts, the AI verb allowance and the latest release are fetched once per screen change (10 s cache, shared in-flight), form loads collapse for 3 s, and offline polling backs off and resumes when the network returns; the navigation drawer scrolls whole at large text, keeps the name on one line and asks before Push update to all; radio buttons and switches are static like the web's; a video that cannot play says so with Retry, Open in another app and Download; workshop coverage keeps its error on screen with Retry and clears it when the workshop changes; Excel reports stay within the link and formula budgets, come with a companion Transcripts workbook and zip, show dialogue one turn per line with bold speakers and collapse technical columns; QR codes, including issued cards, are valid SVG; workshop coverage works on an empty workshop; no sideways scroll on phones or tablets, plain validation messages, Bengali CSV exports open correctly in Excel, no empty pager, no 0 B downloads and no stray sign-in errors; completion marks are crisp icons; Linked artisans can be searched, with Select all and Clear all; security fixes from code scanning; reports are built by the background worker, so a large download no longer slows the app for everyone else; Excel and the data explorer, as the owner asked after testing 0.0.15. Excel (both portals): the report is one workbook again for the web, Android, packs and e-mails, with no companion file or zip (E1); every data row has a fixed height, only short labels wrap, no cell holds more than 1,000 characters and longer text ends with a link to the full transcript, so Excel opens and scrolls at once (E2); every sheet is a real Excel Table with banded rows, header filters and a frozen header and first column (E3); provenance and technical stamps moved off the record sheets onto one Provenance sheet, and columns are capped in width (E4); transcripts read as dialogue, one turn per row with the speaker in bold and the translation directly under its turn (E5); media download links and a bulk-download link per sheet are kept (E6); the Transcripts sheet has every turn again and Everything every row (E7); every option ticked in the report dialog appears in the file and every unticked one is absent, proved by a matrix test (E8). Data explorer (web and Android): the filters apply to the folder tree and its counts, folder contents, Browse by type, Transcripts and Tables, not only search, and an empty result names the filters with Clear filters (F1); every filter is a searchable multi-select, with a date range on a calendar (F2); a Design workshop filter (F3); a Portal filter lists the other portal's matching records with a portal chip, opened through the cross-portal link (F4); the side panel never overlaps the content at any width or drag position (F5); table cells wrap within a sensible width, rows grow and the table scrolls sideways as a whole (F6); key: value text such as details.txt shows as a Field / Value table (F7); Record type and Has transcript filters on the shared filter bar, replacing search's own (A). Uploads: completing an upload checks that the file reached storage and refuses with a clear error when it did not, and the web and Android apps upload it again (B). From the live audit: stage folders count at their own path, a missing file says so, the report's All records lists design workshops, a Text pill and text previews, 15-minute media links, no transcript request for untranscribed media, quick jump highlights a row only under the pointer, Android rows titled by display name, empty sheets hidden, a narrow tablet stacks its cards, the battery prompt offers Not now and stays in the app, sign-in keeps its e-mail across process death; the search reindex queues only records not already waiting, so it is safe to repeat. Final batch: every Data filter (media type, has transcript, record type, review status, craft, workshop, artisan, recorded by, language, design workshop) now gives the same count to the By design workshop folder rows and tree, the header, the Files tab and the filter's own option count: the walk behind the header, the Files tab and the folder counts prunes exactly as the tree does, a design workshop's tables follow its own workshop, craft, artisans and status and drop out under media-only filters, the counts leave out transcript files (the Transcripts tab counts them), and the Design workshop option counts the tables it holds; DB test `test_data_explorer_dw_counts_db.py`; Android's other-portal results in By media type ask the other portal what the web asks (no `type=media`), so FR lists DR's records again; the report dialog ticks every sheet and every extra by default on web and Android, with an untick sent as the list of ticked extras or `none`, and a report with no options is the complete one again; the design workshop progress sheet is named Design workshop progress, apart from the Design workshops record sheet, in the dialog and the workbook; the Tables tab badge counts the sheets the Tables panel shows, and long sheet names no longer push their counts out of the side list; folder kinds read as words (Design workshop stage, 1 file) on web and Android, including the Android record and search labels; a details.txt title line is the field table's title, not a row keyed -; `/api/media?q=` searches names and captions without case, paged like every list; the top-level Android screen keeps fixed saved-state keys, and the process-death acceptance check waits for the saved state before the kill. No migration. After the deploy, the steps in After the 0.0.15 deploy |
| 0.0.16 | 9 Nov 2026 | 41 | the questionnaire opens again on Android: the sessions screen asked for a battery-prompt label the app did not hold, so Take interview and Questionnaires closed the app on every phone and tablet that had not answered the prompt; the label is there, a release build shows words instead of stopping for any missing label, and a check reads every label a questionnaire screen asks for; the new-session and edit-session place is searched on MapTiler, filled in and pinned, with Pick on map, on web and Android in both portals, saved with the session and pre-filled when it is edited; Android Data gives a details.txt or any text file the whole row on a tablet, so its Save and three-dot actions sit at the card's end with a full touch target. No migration |
| 0.0.1 | 9 Nov 2026 | 42 | the version line restarts at 0.0.1 (after 0.0.16; the earlier 0.0.17 branch was never released and is folded in), with versionCodes still rising (DR 42, FR 37) so every phone updates. Questionnaires: opening any form from Forms no longer closes the app (the form view no longer nests its own scroll inside the Forms tab); the sessions home fills the screen with one scroll, so New session and New form sit above the navigation; the filter sheet no longer jitters when swiped; a session's place uses the artisan record's location card, Captured at included, filled from this device on a new session and pre-filled on edit; the artisan picker lists the chosen workshop's or design workshop's artisans first, with Show from all records; a session carries its crafts, filled from its artisans and editable, shown on the session, its lists and the report (migration `session_crafts`, backfilled); the 4th Craft Toolkit Workshop form is shared with everyone; ticks are the one straight mark everywhere; earlier APKs and server slots are cleared at deploy. Migration `20261213100000_session_crafts` |
| 0.0.2 | 11 Nov 2026 | 44 | the first Android 0.0.2 publish (code 43) was cut from an earlier commit without the cost, key-term and decoder changes, so code 44 republishes the full release; speech-to-text moves to ElevenLabs Scribe v3 (`scribe_v3`) on every surface, with `scribe_v2` as the retry when a request is refused; spend counts USD 0.25 an hour with key terms and USD 0.20 without, and a request carries up to 1,000 key terms; Android players fall back to another decoder when one fails; earlier transcripts keep their Scribe v2 badge, and Android shows the badge the server names |
| 0.0.3 | 13 Nov 2026 | 45 | Android recording fixes: an unsaved clip is deleted only when the researcher discards it (leaving the screen used to delete every unsaved clip); a new take finalises the previous one before it starts, one microphone lock across the app, a microphone permission gate and specific start errors; a stale session edit is refetched and retried instead of a bare 409. Server (live 13 Nov): blank optional text is read as nothing and missing names come from the linked records, so the 0.0.2 app's tool saves no longer return 422; recordings no longer bump the session version; the chosen spoken language is sent to Scribe and the state guess is removed |
| 0.0.4 | 13 Nov 2026 | 46 | Android sends no empty craft, artisan or place name: the tool and product bodies take the name from the catalogue, the picked artisan or nothing, so the server names it from the link; every refusal reaches the person as the server's own sentence, named by field, for 400, 409, 413 and 422 in snackbars, forms and the outbox, never "HTTP 422"; the web forms send no blank optional text and show refusals per field; a spoken-language picker (automatic, mixed, or a named language, suggested from the artisan's or researcher's last choice) on every recording and upload on web and Android, sent to Scribe as `language_code`, with the detected language and an uncertainty flag on the transcript and "Wrong language? Re-transcribe as…", which keeps the old version and re-runs translation and insights; update requests ignore create-only keys; the `request-contract` CI job validates every Android and web request body, filled and with blank optional text, against its backend model; the API box runs `client-refusals.timer`, which reports bursts of client 409, 413 and 422 refusals and staged-clip deletes from the nginx log |
| 0.0.5 | 15 Nov 2026 | 47 | Take interview redesign on web and Android in both portals: Record by (Section or Question) on each session, synced and offline; sections open in place as an accordion under a sticky header with question progress; Record and Upload as an equal pair, with a section dock that becomes the recorder; a multi-file upload dialog that flags and skips files already uploaded; progress counts questions, and a section take answers every question in it; Review with Needs you, Still to ask and Finish; a People row with + Add; the session menu holds Record by, Edit details, Join code and QR and the destructive items; the sessions list has an Open today card with Continue at, and All, Open and Finished pills with server counts; Fill from profile in the question menu; Transcribe only switch (no automatic translation), including changes sent by the 0.0.4 app through the general settings. Migration `20261216100000_session_record_by`, no data step |
| 0.0.6 | 15 Nov 2026 | 48 | Takes play in place: on the session screen, the take sheet and the Read view, on web and Android in both portals, a recorded take opens where it was recorded and plays and reads in the Data explorer's own player, waveform, transcript and states, embedded without its header and nav, one take open at a time with Open full view; a video take opens in the explorer's video stage; an open take stays open and playing when its upload lands, and closes when it leaves the list or Review opens; the explorer's preview, peaks, isolate and transcript routes open to anyone who may read the file; a recording with no speech reads No speech, finished and with no retry, in the transcript view, the data explorer and the data report, and a failed transcription job outranks a QUEUED left on its recording; contributors may fill empty fields and add to multi-value fields on others' records, and the workshop Edit level now edits any field; forms send only the fields that changed and keep their photos when a save is refused; the not-assigned message is checked fresh and gives the real reason; the take sheet's fill-from-recording panel is back; the New session form no longer shifts under a tap; data step: `python scripts/ops/repair_stale_queued_transcripts.py`. No migration |
| 0.0.7 | 17 Nov 2026 | 49 | Whole-session takes on web and Android in both portals: the session screen lists them in their own Whole session block with Record and Upload as an equal pair; uploaded files show at once where they were attached, with progress, Retry and a confirmation when the batch lands; the Upload sheet says whether a duplicate is already in this list, on this device, in this session or in another one named by its title, with Open; the leave prompt says what happens to uploading and failed takes, and the Android background pass reruns for takes queued mid-pass; Attach to is Sections, A question or Whole session, Sections takes several sections starting on the open one, and every whole-session or section take offers Change sections, a version-checked `PATCH /questionnaire/recordings/{id}`, where clearing every section returns it to the whole session; phones and browsers report the recordings they still hold on every request (`X-Install-Id`, `X-Outbox-Pending`, `X-Outbox-Failed`, `X-Outbox-Oldest`), and admins see Phones holding recordings on the admin hub, oldest first; the Recordings list and search sort by Added or Recorded (`sort=added|recorded`); a tool linked to several artisans names every one, head first and once, on its lists, view, search results, report sheets and pickers, is found by any of their names, and its files count once each for the head and every linked artisan in the data report's Completeness sheet, even when the head has no link row; the report summary's bar charts run onto the next page when a questionnaire has more sections than one page holds; TalkBack ignores the New session form until it settles; `GET /api/cross-portal/peer/crafts` gives KalaVigyan every craft, signed, behind `CROSS_PORTAL_CRAFT_FEED_ENABLED` (off by default, pinned from the Actions variable of the same name); Next.js 16.4.6 for advisory GHSA-mfr8-8qww-v76h; a Data search keeps the organise-by folder path (`path=`) in the address. Migrations `20261217100000_recording_added_order`, `20261217200000_device_outbox_report` and `20261217300000_tool_artisan_search_refresh`, which queues the tools' search documents to be rebuilt; no data step |
| 0.0.8 | 19 Nov 2026 | 50 | Field voices for KalaVigyan in both portals: full transcripts and craft images over three signed peer routes (`GET /api/cross-portal/peer/field-voices`, `/field-voices/transcripts` and `/field-voices/images`), scrubbed of contact and identity data down to the legal floor, with tombstones for deletions and withdrawals, a refresh ledger the worker keeps current every 15 minutes, and an admin withdraw route; the `PUBLICATION` consent purpose; off until `CROSS_PORTAL_FIELD_VOICES_ENABLED` and `FIELD_VOICES_RIGHTS_HOLDER` are set and the media key is granted `field-voices/*` (docs/RELEASE.md, Field voices for KalaVigyan); an identity photo awaiting its retention decision shows a PENDING stamp on web. Migration `20261218100000_field_voices`; data step: `python -m app.scripts.refresh_field_voices` on each box once the switch is on. Server and web only: Android is not published with this release and reads `PUBLICATION` as an unknown value until its next build. `android/last-published.json` records 0.0.7 at 49 in DR and 43 in FR. |

## <img src="docs/readme-kit/assets/icons/box.svg" width="32" align="top" alt="">&nbsp; Built with

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://skillicons.dev/icons?i=nextjs,react,ts,tailwind,py,fastapi,postgres,prisma,kotlin,androidstudio,aws,terraform,docker,githubactions,vercel&theme=dark&perline=15">
    <img src="https://skillicons.dev/icons?i=nextjs,react,ts,tailwind,py,fastapi,postgres,prisma,kotlin,androidstudio,aws,terraform,docker,githubactions,vercel&theme=light&perline=15" alt="Next.js, React, TypeScript, Tailwind, Python, FastAPI, Postgres, Prisma, Kotlin, Android, AWS, Terraform, Docker, GitHub Actions, Vercel">
  </picture>
</p>

| Layer | Stack |
|---|---|
| Web | Next.js 16, React 19, Tailwind 4, framer-motion 14, GSAP 3, TypeScript 7 for checks and 6 for tooling |
| API | FastAPI on Python 3.15, prisma-client-py 0.15, ReportLab, ffmpeg |
| Android | Kotlin 2.5, Jetpack Compose, ML Kit, LiteRT, sherpa-onnx |
| Data | Postgres 17, S3 with presigned uploads, CloudFront |
| Delivery | GitHub Actions, Terraform, Vercel, systemd, nginx |

## <img src="docs/readme-kit/assets/icons/terminal.svg" width="32" align="top" alt="">&nbsp; Quick start

1. Start Postgres 17 and S3-compatible storage: `docker compose up -d` (Postgres on `localhost:55432`).
2. Backend, Python 3.15:

   ```sh
   cd backend
   cp .env.example .env
   python -m venv .venv && . .venv/bin/activate
   pip install -r requirements.lock && pip install -e . --no-deps
   python scripts/generate_prisma_client.py
   python -m prisma migrate deploy --schema=prisma/schema.prisma
   python scripts/seed_admin.py
   uvicorn app.main:app --reload --port 8000
   ```

3. Web, Node 26 and npm 12:

   ```sh
   cd frontend
   cp .env.local.example .env.local
   npm install && npm run dev
   ```

4. Android: open `android/` in Android Studio and set `apiBaseUrl=http://10.0.2.2:8000/api/` in
   `android/local.properties` for the emulator.

`scripts/generate_prisma_client.py` is required, not `prisma generate`: it adds the future import and
the `types.pyi` split without which the client takes minutes and gigabytes to import. Migrations are
hand-written and forward-only; never run `prisma migrate dev`. `ADMIN_PASSWORD` has no default and every
seeded password must be changed at first sign-in.

## <img src="docs/readme-kit/assets/icons/book-open.svg" width="32" align="top" alt="">&nbsp; Documentation

| Question | Answer |
|---|---|
| Where do I start? | [docs/README.md](docs/README.md), the index |
| How do the pieces fit? | [ARCHITECTURE.md](docs/ARCHITECTURE.md) |
| What are the stages and the report? | [DESIGN_WORKSHOP.md](docs/DESIGN_WORKSHOP.md) |
| How does a recording become English? | [TRANSCRIPT_PIPELINE.md](docs/TRANSCRIPT_PIPELINE.md) |
| Which AI runs where, and what does it cost? | [AI_FEATURES.md](docs/AI_FEATURES.md) |
| Who may do what? | [PERMISSIONS.md](docs/PERMISSIONS.md) |
| What is stored? | [DATA_MODEL.md](docs/DATA_MODEL.md) |
| Every environment variable? | [ENVIRONMENT.md](docs/ENVIRONMENT.md) |
| How does CI and deployment work? | [CI.md](docs/CI.md), [RELEASE.md](docs/RELEASE.md), [backend/DEPLOY_AWS.md](backend/DEPLOY_AWS.md) |
| How does the box hold up? | [SCALABILITY.md](docs/SCALABILITY.md) |
| How is data protected? | [SECURITY.md](docs/SECURITY.md), [AADHAAR.md](docs/AADHAAR.md) |
| How do I hand it to a designer? | [RESEARCHER_GUIDE.md](docs/RESEARCHER_GUIDE.md), [WALKTHROUGH.md](docs/WALKTHROUGH.md) |
| How many models, routes, tests? | [REPO_FACTS.md](docs/REPO_FACTS.md), generated; no count is written by hand |
| Why is the code the way it is, now that it has no comments? | [INVARIANTS.md](docs/INVARIANTS.md) |
| How is this README built? | [readme-kit/README_STYLE.md](docs/readme-kit/README_STYLE.md) |

## How this document is kept true

This file is the front page. Depth lives in [docs/](docs/README.md), and when the two disagree, `docs/`
wins and this file is the one to fix.

| Claim | Kept true by |
|---|---|
| Links and repository paths | `node docs/tools/check-docs.mjs` resolves them |
| Images, `<picture>` pairs, every mermaid block | `readme-check.yml`: the kit is rebuilt and diffed, every SVG checked, every diagram rendered by mermaid-cli and opened on github.com with Playwright (an error, a raw tag or entity, or a clipped label fails), the page rendered by `gh api markdown` |
| Model names and defaults | `backend/app/services/ai_providers.py` and `backend/app/transcription/transcript/gemini.py` |
| The transcript contract and strings | `shared/transcript-contract.json`, `shared/strings/transcript.json`, pinned by `backend/tests/test_transcript_contract.py` |
| The questionnaire feature counts | `shared/questionnaire-features.json`, checked by `backend/tests/test_questionnaire_feature_parity.py` |
| Counts of models, routes, tests | not stated here; [REPO_FACTS.md](docs/REPO_FACTS.md) is generated |
| The Tier / Rank / Powers table | `backend/tests/test_role_ladder_parity.py` against `ROLE_RANK` in `backend/app/core/deps.py` |
| Box sizes, memory, swap, the Python build | read on the boxes through SSM on 4 Nov 2026; `deploy-backend.yml` pins the Python build |
| The release table | the tags and `android/app/build.gradle.kts` (`appVersionName`, `appVersionCode`) |

**Review triggers:** a release, a provider or model default change, a new top-level directory, a change
to the local commands, or a new workflow.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme-kit/assets/footer-dark.svg">
  <img src="docs/readme-kit/assets/footer-light.svg" width="100%" alt="Made for the people who make things by hand. AI CoE, IIT Kharagpur, Ministry of Textiles.">
</picture>
