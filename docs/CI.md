# Continuous integration and delivery

Everything that happens automatically when you push to `main`, why it happens in that order, and
every secret it needs. Sister documents:

- [docs/DEPLOYMENT_VERCEL.md](DEPLOYMENT_VERCEL.md) — the Vercel project itself (env vars, domains).
- [backend/DEPLOY_AWS.md](../backend/DEPLOY_AWS.md) — the EC2/S3/CloudFront side.
- [docs/ENVIRONMENT.md](ENVIRONMENT.md) — every environment variable, per service.

---

> ## ⚠ READ THIS BEFORE YOU SET, COPY OR CHECK A DEPLOY SECRET — 2026-08-22
>
> **This portal and the field repository are two live deployments that share almost every name.**
> Two different EC2 boxes each run systemd units called `fieldrepo` and `fieldrepo-queue`; both
> repositories carry a byte-identical `deploy-backend.yml`; the two Vercel projects sit in the same
> team. **Nothing in a unit name, a workflow file or a hostname distinguishes them.** The only
> things that decide which machine a push touches are the `EC2_HOST`, `EC2_SSH_KEY` and
> `VERCEL_PROJECT_ID` secrets in *this* repository.
>
> A wrong value here does not fail. It **authenticates and succeeds**: `rsync --delete` over another
> product's live `backend/`, its `.env` overwritten, its CORS stripped, `prisma migrate deploy`
> against its database, and a green tick. That box accepts SSH from anywhere, so no security group
> fails it safe.
>
> **This portal's own infrastructure**, read out of
> `infra/terraform/terraform.tfstate.d/designrepo/terraform.tfstate` (the `designrepo` Terraform
> workspace) and `frontend/.vercel/project.json`. That link file has since gone from every checkout;
> a workstation now links through the gitignored root `.env.vercel` (`VERCEL_ORG_ID`,
> `VERCEL_PROJECT_ID`), and CI through the repository secrets. The two Vercel rows were re-checked
> on 2026-10-09 against the live record instead: the deployment `designer-repository.vercel.app`
> serves names `designer-portal` as its repository and carries a run id from this repository's
> pipeline.
>
> | | This portal (`designer-portal`) | The field repository — **never put these here** |
> |---|---|---|
> | API box (Elastic IP) | `13.206.216.18` | `15.207.145.174` |
> | EC2 instance | `i-0e091ca8e6b417b52` | `i-06f177db5c4e3b0af` |
> | SSH key pair / file | `designrepo-deploy` · `infra/terraform/designrepo-deploy.pem` | `fieldrepo-deploy` · `infra/terraform/fieldrepo-deploy.pem` |
> | S3 media bucket | `designrepo-media-626159998512` | `fieldrepo-media-626159998512` |
> | Vercel project | `designer-repository` · `prj_uRYcc64FRwcrkvMDZg9Gp7ZEtCoc` | `field-repository` · `prj_EzXN8hhGKpMciFBrZRdxpcgUUzN0` |
> | Vercel production alias | `designer-repository.vercel.app` | `field-repository.vercel.app` |
> | GitHub repository | `craftecosystem-ui/designer-portal` | not established from this checkout |
> | CloudFront | `d3ekigkotd1xa2.cloudfront.net` (origin id `designrepo-ec2-origin`) | `d2b34i3e92al6i.cloudfront.net` |
>
> **The CloudFront row was blank until 2026-08-23, and the answer was the uncomfortable one.** Two
> distributions were named in this repository; the one written into both clients was the field
> repository's. `d2b34i3e92al6i` answers **404** for `/api/design-workshops` — the same status it
> gives a path that was never defined — while `d3ekigkotd1xa2` answers 401, and `d3ekigkotd1xa2`'s
> CORS allow-list changed the minute this repository's `deploy-backend.yml` ran against `EC2_HOST`.
> The full evidence, and what it cost before it was found, is in
> [ENVIRONMENT.md](ENVIRONMENT.md) §4 under the CloudFront row.
>
> That was not supposed to be answerable from a checkout — the old note here said it needed the AWS
> console, because `infra/terraform/` creates no CloudFront resource. Both halves were true and the
> conclusion still did not follow: the pipeline can be *made* to act and the result observed, which
> is a measurement a checkout can reach. Worth keeping in mind the next time something is filed as
> console-only.
>
> Filling this row arms the sweep on the sibling's distribution as well, which is the point of
> putting it here rather than in prose: `d2b34i3e92al6i.cloudfront.net` is now a value
> `checkSiblingIdentity` reports wherever it appears without saying whose it is.
>
> **What is open is the DISTRIBUTION, not the box.** Until 2026-08-22 the sweep read any mention of
> the field repository's Elastic IP `15.207.145.174` near either distribution hostname as a
> restatement of the question above, and excused it. That was wrong twice over. It excused every
> OTHER inherited value in the same table as well — putting `fieldrepo-media-626159998512` back into
> DEPLOYMENT_VERCEL.md §0 produced no finding at all, because a neighbouring row named a CloudFront
> host. And the IP is not the part in question: the `designrepo` Terraform workspace and
> [ENVIRONMENT.md](ENVIRONMENT.md) §4 both say that box is the field repository's and this portal's
> is `13.206.216.18`. A document pairing that IP with "this portal's backend" is making a false
> claim rather than asking a question, so it is labelled like every other mention: by saying whose
> box it is.
>
> **Until 2026-08-22 the table in §2 below gave the field repository's host AND its key — wrong
> together, which is the combination that authenticates.** The rows are corrected. If a deploy ran
> from this repository before that date, see [§7](#7-2026-08-22--what-a-human-must-check-by-hand)
> before assuming nothing landed on the wrong box.
>
> **`terraform output api_public_ip` answers for whichever workspace is selected**, and the
> selection lives in `infra/terraform/.terraform/environment` — a machine-local, untracked file. On
> a fresh clone there is no workspace and no state at all, so that command cannot answer this
> question for you; run `terraform workspace show` first, and if it does not say `designrepo` the
> number it prints is the other product's.

---

## 1. The pipeline

Three workflows chained into a deploy pipeline, **plus a fourth upstream stage that both deploys now
wait on.** One push to `main` walks the whole chain.

```mermaid
%%{init: {"theme":"base","fontFamily":"Inter, ui-sans-serif, system-ui, -apple-system, Segoe UI, Roboto, Helvetica, Arial, sans-serif","themeVariables":{"fontSize":"15px","primaryColor":"#F2E9FE","primaryTextColor":"#1E1B2E","primaryBorderColor":"#9148D2","secondaryColor":"#FAEECD","secondaryTextColor":"#1E1B2E","secondaryBorderColor":"#CD9200","tertiaryColor":"#F3F1FA","tertiaryTextColor":"#1E1B2E","tertiaryBorderColor":"#A7A3BC","mainBkg":"#F2E9FE","nodeBorder":"#9148D2","nodeTextColor":"#1E1B2E","lineColor":"#AA69E9","textColor":"#857F9E","edgeLabelBackground":"#F9F5FF","clusterBkg":"#F9F5FF","clusterBorder":"#D6B6FB","titleColor":"#762CB1","noteBkgColor":"#FAEECD","noteTextColor":"#1E1B2E","noteBorderColor":"#CD9200","actorBkg":"#F2E9FE","actorBorder":"#9148D2","actorTextColor":"#1E1B2E","actorLineColor":"#AA69E9","signalColor":"#AA69E9","signalTextColor":"#857F9E","labelBoxBkgColor":"#F2E9FE","labelBoxBorderColor":"#9148D2","labelTextColor":"#1E1B2E","loopTextColor":"#857F9E","activationBkgColor":"#E7D5FE","activationBorderColor":"#9148D2","sequenceNumberColor":"#FFFFFF","transitionColor":"#AA69E9","transitionLabelColor":"#857F9E","stateLabelColor":"#1E1B2E","stateBkg":"#F2E9FE","compositeBackground":"#F9F5FF","compositeTitleBackground":"#F2E9FE","attributeBackgroundColorOdd":"#FFFFFF","attributeBackgroundColorEven":"#F9F5FF","relationColor":"#AA69E9","relationLabelBackground":"#F9F5FF","relationLabelColor":"#1E1B2E"}}}%%
flowchart LR
    P([push to main]) --> C["<b>checks.yml</b><br/>Backend tests · Web typecheck,<br/>lint and unit specs · Docs check"]
    P --> B["<b>deploy-backend.yml</b><br/>Deploy backend to EC2"]
    C -.->|polled by<br/>wait-for-checks| B
    B -->|workflow_run:<br/>success only| F["<b>deploy-frontend.yml</b><br/>Deploy frontend to Vercel"]
    C -.->|polled by<br/>wait-for-checks| F
    F -->|workflow_run:<br/>any outcome| A["<b>android-build.yml</b><br/>Android build"]
    A --> R([app-debug.apk artifact])
    PR([pull request]) --> C
```

**The two dotted arrows are new as of 2026-09-03, and they are a WAIT rather than a trigger.** A
GitHub workflow still cannot `needs:` a job in another workflow file — that has not changed and
cannot be worked around. What changed is that each deploy workflow now carries its own
`wait-for-checks` job, which **polls the REST API for the `checks.yml` run at this exact SHA** and
refuses to hand over to its `deploy` job until the gating jobs are green. Before this, a push started
both and the deploy could reach the box before the suite had said anything at all about the commit it
was shipping.

Three properties of that wait are worth knowing before you rely on it:

* **It waits on three named jobs, not on the whole run** — `Backend tests`, `Web typecheck, lint and
  unit specs` and `Docs check`, spelled as a JSON list in each workflow's `GATING_JOBS`. That is
  deliberate: `Backend integration tests` (§1's table below) is advisory and was the slowest job in
  the file (about 13 minutes until 0.0.15 split it into three shards, §1.7), so waiting on the whole
  run would let it gate a deploy by timing out. Adding a job to `checks.yml` does **not** add it to the gate; adding its name to
  `GATING_JOBS` in both deploy workflows does.
* **`workflow_dispatch` skips the wait, and that is the documented emergency override.** Running
  either deploy from the Actions tab ships without polling. The timeout message says so out loud, so
  a person reading a red run at 2 a.m. does not have to find it here.
* **Branch protection is still the only thing that stops a red commit from being MERGED.** These
  waits stop a red commit from being DEPLOYED, which is a different question. Adding the three job
  names as **required status checks** remains repository configuration that exists nowhere in this
  repository. §5 carries the remaining gap at the point a reader is deciding what to trust.

| # | Workflow | File | Trigger | What it does |
|---|---|---|---|---|
| 1 | Deploy backend to EC2 | `.github/workflows/deploy-backend.yml` | `push` to `main` | `wait-for-checks` (§1.1) → rsync into `releases/<sha>-<run_id>.<attempt>` (per deploy ATTEMPT, so a re-run never writes into the tree that is serving) → write that release's `.env` → ship the venv the runner built from `requirements.lock`, Prisma client inside, at the box's own paths (the box runs no `pip`) → `backend/deploy/blue_green.sh release`: `prisma migrate deploy` with the live API still serving → start the release on the idle loopback port → poll its `/health` (ten minutes) → **switch nginx** → stop the old port, **flip the `current` symlink**, restart `fieldrepo-queue`. See §1.2 for the release layout and the rollback command. |
| 2 | Deploy frontend to Vercel | `.github/workflows/deploy-frontend.yml` | `workflow_run` on **1** completing | gate → `wait-for-checks` (§1.1, and it runs exactly where **1**'s copy could not) → `vercel pull` → **assert the pulled env carries what the app needs** (and, since 2026-10-09, *warn* when the project's Node.js Version differs from the build's major or the pulled env holds a database credential) → `vercel build --prod` → **assert those values actually reached the bundle** → `vercel deploy --prebuilt --prod` → `vercel alias set` onto the production alias → smoke-check the alias → **assert the bundle the CDN serves is the one that was verified** |
| 3 | Android build | `.github/workflows/android-build.yml` | `workflow_run` on **2** completing, plus `pull_request` | JDK 25 → `compileDebugKotlin` → `testDebugUnitTest` plus the four `:core-*` engine suites → `lintDebug` (advisory) → `assembleDebug` → upload APK |
| — | Checks | `.github/workflows/checks.yml` | **every** `pull_request`, `push` to `main`, `workflow_dispatch` — **no `paths:` filter, deliberately**; since 0.0.15 a first `Changed areas` job lets a pull request that touches only `android/` skip the database suites and the browser jobs, never the three that gate (§1.7) | Independent jobs. The three that gate: `Backend tests` (whole pytest suite, DSN `ci.invalid` so the database-backed modules skip — and, despite the job's name, a last step that runs `ruff check .` over `backend/` and can fail the build on its own; the dated baseline in `backend/pyproject.toml` is what keeps it green), `Web typecheck, lint and unit specs` (`tsc --noEmit`, `eslint . --max-warnings=0`, `npm run test:unit`), `Docs check` (`node docs/tools/check-docs.mjs`). **`Backend integration tests` is deliberately advisory** — a `pgvector/pgvector:pg17` service container (production's major), `prisma migrate deploy`, then the *whole* suite with a loopback DSN so the database-backed modules that skip in job 1 actually run, split since 0.0.15 into three shards by test file (`Backend integration tests (1 of 3)` to `(3 of 3)`, §1.7). Each shard's last step asserts that `conftest` reported a local database, because a job that silently ran the same DB-less suite would prove nothing while looking green. It is not in `GATING_JOBS` and must not be added to branch protection until somebody has watched a few runs and knows what it costs. `Failing-first proofs` (0.0.15, §1.7) is advisory in the same way. The other ten are just as red when they fail and just as outside `GATING_JOBS`: `Map coverage view in a browser`, `Questionnaire screens in a browser`, `Transcript viewer in a browser` and `Back to the list in a browser` (Playwright specs for that screen in Chromium), `Questionnaire client against a real stack` (the web questionnaire client against a migrated database and the API on the runner), `Container and manifest packaging` (the manifest tree and compose profiles [DOCKER.md](DOCKER.md) describes), `Questionnaire parity (both portals)` (the shared manifests and `shared/questionnaire-features.json` against a checkout of documentation-portal, and `shared/trace-engine.sha256` against the other portal's copy, a warning rather than a failure while the other portal's checkout predates it), `Questionnaire unify migration` (the unify backfill on an empty Postgres), `Deploy scripts` (shellcheck, `backend/deploy/test_blue_green.sh` against stubs, `scripts/ci/test_backup_freshness.sh` against fixed clocks, `scripts/ci/test_peer_checkout.sh` against a local peer that pushes late, moves on or differs, and `scripts/ci/test_await_backend_release.sh` against stubbed deploy runs and `/health`), `Shared-file manifests` (`scripts/sync_data_report.py --check`, `scripts/sync_field_voices.py --check`, `scripts/sync_questionnaire.py --check` and `scripts/sync_trace_engine.py --check`, the same verdict a local run gives) and `Comment stripper` (`scripts/tools/strip_comments.py`: its self-test, a stripped copy that still parses, then `--check`, which fails when any comment is left in code; 0.0.10. Since 0.0.12 a quoted heredoc that feeds a shell, such as `ssh host 'bash -s' <<'REMOTE'` or a `cat <<'REMOTE'` group piped into one, is read as shell code, so its comments are stripped and checked too, while shebangs, `shellcheck` directives, unquoted heredocs and data heredocs stay; `scripts/tools/verify_strip_workflows.py` then runs `bash -n` over every POSIX `run:` script and every such heredoc body, committed and stripped). |

**The other ten workflows in this repository.** Naming them rather than counting them is the rule
this document learned the hard way (§5); at 0.0.11 (2026-11-04) there are **fourteen files** under
`.github/workflows/`, and the four above are the pipeline.

* `.github/workflows/keep-supabase-active.yml` — a nightly cron that pings Postgres so a free-tier
  project at the provider hosting production does not pause. **Dormant from 2026-08-22 to
  2026-09-02** (while production sat on a provider that woke idle compute by itself), **live again
  since**: the two `schedule:` lines are restored and the database secret is set. It asserts nothing
  about the code either way — a red run means the runner could not reach the production database.
  The file's header carried the story until the 0.0.10 comment strip; the provider itself is named in
  `docs/ENVIRONMENT.md` only.
* `.github/workflows/codeql.yml` — code scanning (CodeQL advanced setup, since 2026-10-17):
  Kotlin, JavaScript/TypeScript, Python and the workflows, on every pull request and push to `main`
  and weekly. The Kotlin job compiles `:app` the way `android-build.yml` does, AAR included, which
  is what GitHub's default setup could not do. Results go to the Security tab; it is not a gate.
* `.github/workflows/publish-android.yml` — the release-signed APK publisher. §1.4 carries the
  ordering constraint its request body now imposes on the backend deploy.
* `.github/workflows/backup-db.yml`, `.github/workflows/monitor.yml`,
  `.github/workflows/e2e-live.yml` and `.github/workflows/android-emulator.yml` — all four added
  2026-09-03, all four described in §1.5. None of them is a gate.
* `.github/workflows/google-signin-devices.yml` — drives the Google sign-in button in emulated
  phones and tablets, on a push that touches the sign-in code or by hand (input `target`: `live`, `branch` or
  `both`). Gates nothing.
* `.github/workflows/recover-backend.yml` — run by hand only. Finds the API instance behind the
  deploy security group (or by `EC2_HOST`), reports what it can see of it, and reboots it only when the
  `reboot` input is ticked and SSH is unreachable. Gates nothing.
* `.github/workflows/readme-check.yml` (0.0.10) — on a push or pull request that touches `README.md`,
  a Markdown file under `docs/`, `.claude/skills/**` or the README kit. Rebuilds the kit's SVGs from
  `docs/readme-kit/kit.json` and fails on drift, checks every SVG and image reference, renders every
  mermaid block in mermaid-cli on the mermaid release github.com ships, renders each file through
  `gh api markdown`, and then opens every file with a mermaid block on github.com with Playwright and
  fails on a block GitHub cannot draw, a label that prints an HTML tag or entity raw, or a label wider
  than its box. Screenshots come back as the `github-mermaid` and `readme-preview` artifacts. The rules
  are in [readme-kit/README_STYLE.md](readme-kit/README_STYLE.md). Not in `GATING_JOBS`.

### Why the order is a dependency, not a preference

**Backend before frontend.** The browser calls the FastAPI box **directly**; there is no Next.js
proxy or rewrite in front of it (DEPLOYMENT_VERCEL.md §0). So the bundle Vercel publishes assumes
every endpoint it calls already exists. A single commit routinely adds a page *and* the API route
that page reads — if the Vercel deploy wins that race, the live site spends the gap calling routes
that answer `404`, which users see as empty lists, failed saves and "Failed to fetch" toasts. The
window is not theoretical: the backend deploy **stops the `fieldrepo` service** before running
`prisma migrate deploy`, so there is a real interval where the API is down and a freshly-shipped
frontend would be pointing straight at it. Backend first, frontend second, always.

**Android last, and unconditional.** Stage 3 builds an APK; it deploys nothing. (Getting a build
onto phones is a separate deliberate act — the in-app OTA updater compares `versionCode` against a
*release-signed* APK uploaded by a master admin. Nothing in CI can reach a device.) It is ordered
last only because it is the cheapest and least urgent stage, and running it first would delay the
deploys. It deliberately has **no success gate**: a build gate's inputs are the source tree, not the
state of the servers, so "does the Android app still compile?" is a question you want answered *more*
urgently when a deploy just failed, not less. Gating it would hide a Kotlin compile break behind an
unrelated infrastructure failure.

### What actually runs, per kind of change

The backend workflow has **no `paths:` filter** — it starts on every push to `main` and decides for
itself whether to touch EC2. That is the fix for the obvious `workflow_run` dead-lock: if stage 1
were filtered to `backend/**`, a frontend-only push would never start it, so stage 2 would never be
triggered and the frontend would never ship. Instead, stage 1's `changes` job decides for itself
whether `backend/` needs deploying.

**Stage 1 stopped asking the per-push question too — changed 2026-09-20, and it is the same bug the
next section describes, on the other workflow.** Its `changes` job diffed the **push range** only:
`git diff --name-only ${{ github.event.before }} ${{ github.sha }}`. That measures what *one push*
touched, and the question a deploy has to answer is what has changed since the box was last
**written to**. Those are the same number only when every deploy in between succeeded — and when one
does not, the answer silently goes wrong in the dangerous direction:

| push | `backend/` touched | backend deploy |
|---|---|---|
| `5b2d187` | yes | ❌ failed — Checks red on one test |
| `591a458` | yes | ❌ failed |
| `89ce043` | **no — docs only** | ⏭️ **skipped, run GREEN** |

The box was left three commits behind `main` with every tick green. The first symptom was
`GET /api/ministry-dashboard/designers` answering **404** in production while the identical route
answered 401 from the tree — three new read-only routes that had been merged, tested and released
were simply not there. Nothing in the pipeline was red, and nothing said why.

`changes` now **unions** the push range with `git diff <last commit this workflow actually deployed>
<this commit>`. "Actually deployed" is read from the Actions API: the newest successful run of
`deploy-backend.yml`, *excluding this one*, **whose `deploy` job itself concluded `success`** — a run
that skipped its deploy also concludes `success`, and treating one as deployed would re-open the hole
one level deeper. Anything it cannot determine — API down, first ever deploy, force-pushed history,
`jq` missing — treats every area as changed and **deploys**. A union can only ever turn an area from
false to **true**, so this cannot introduce a skipped deploy; and it stays a real gate, because a
docs-only push with the box already on the tip still skips.

**Stage 2 no longer asks that question — changed 2026-09-17.** It used to read stage 1's push diff
out of a `pipeline-changes` artifact and skip on `frontend=false`. Deploy eligibility was therefore a
pure function of *one push*, and nothing compared it against what was **deployed**: once a
frontend-carrying push was blocked by an unrelated backend failure, every later backend-only push —
*including the push that fixed the backend* — reported `frontend=false` and stage 2 skipped,
permanently. Six consecutive "Deploy frontend to Vercel" runs concluded **success** having published
nothing, production sat on `f4f6740` for two days while `main` moved seven commits ahead, and only a
manual `workflow_dispatch` with `force=true` recovered it. Stage 2's gate now reads the commit the
Vercel **production alias** is serving (`GET /v13/deployments/<project>.vercel.app` →
`meta.deployedCommitSha`, stamped by the deploy step) and diffs it against the commit it would
publish. Anything it cannot determine — API down, first ever deploy, force-pushed history —
**deploys**. The artifact is gone at both ends.

**And a green stage 2 now means one of exactly two things**, with the job summary saying which: it
published, or *there was nothing to publish*. It can no longer mean "it refused to publish work that
is merged and not live" — that case **fails the run**. A backend-only push whose backend deploy
failed still goes green, because it strands nothing. What did **not** change: the `F --> A` edge in
the diagram above is still *any outcome*, so a red stage 2 does not stop the Android build.

| Push touches | 1 · backend deploy | 2 · frontend deploy | 3 · Android build | — · Checks |
|---|---|---|---|---|
| `backend/**` only | **runs**, after Checks is green on that SHA | skipped *only if the live site already serves this tree's `frontend/`* — otherwise it publishes the backlog | runs | **runs** |
| `frontend/**` only | skipped *only if the box already runs this tree's `backend/`* (run still succeeds) | **runs**, after Checks is green on that SHA | runs | **runs** |
| `android/**` only | skipped *only if the box already runs this tree's `backend/`* | skipped *only if the live site already serves this tree's `frontend/`* — otherwise it publishes the backlog | **runs** | **runs** |
| several areas | **runs** | **runs**, after 1 is green *and* Checks is green | runs | **runs** |
| docs only | skipped *only if the box already runs this tree's `backend/`* — otherwise it deploys the backlog | skipped *only if the live site already serves this tree's `frontend/`* — otherwise it publishes the backlog | runs | **runs** |
| backend deploy **fails** | ❌ red | **refuses to deploy**. Green if nothing was stranded; ❌ **red** if `main` carries frontend work the live site is not serving, or if the gate could not find out | still runs | unaffected — it is not in the chain |
| **Checks red** | **refuses to deploy** *if `backend/` was touched* — its wait is scoped to that, so a push that changed no backend file skips the wait and deploys | **refuses to deploy**, whatever changed | still runs — `android-build.yml` chains on `workflow_run` with **no conclusion filter**, deliberately | ❌ red |

The Checks column has no "skipped" cell and that is the design: it has no `paths:` filter, because a
filter is exactly how `android-build.yml` ended up unreachable from a backend pull request. (On a
**pull request** that touches only `android/`, some advisory Checks jobs skip since 0.0.15; the
workflow still starts and the three gating jobs still run. Pushes to `main` run everything. §1.7.) It also
runs on **pull requests with no path filter at all**, which is the gap it was written for. Stages 1
and 2 have no `pull_request` trigger whatever; stage 3 does, but filtered to `android/**` and its own
workflow file — **so before `checks.yml` a pull request touching only `backend/` and `frontend/` ran
nothing**, which is the hole, stated the way `android-build.yml`'s own header stated it (until the
0.0.10 comment strip) rather than as "none of the three run on PRs". **Its result now holds BOTH deploy stages back — corrected
2026-09-03.** This sentence used to read *"Its result does not hold any of the other three back"*, and
that was true until each deploy workflow grew a `wait-for-checks` job (§1.1). What has not changed is
stage 3: `android-build.yml` chains on `workflow_run` with no conclusion filter and has no `needs:`,
so a red Checks does not stop the APK being built — deliberately, because *"does the Android app
still compile?"* is a question you want answered more urgently when something else is broken, not
less. Nor does Checks hold a **merge** back; only branch protection does that, and no workflow file
can prove it. See the note under the pipeline diagram.

Anything the diff cannot be computed for — manual dispatch, the first push of a branch, a force-push
that orphaned the previous head — is treated as "everything changed". The pipeline over-deploys
rather than silently skipping a real change.

### The three assertions stage 2 makes about the environment

Added after a green pipeline shipped a live site nobody could log in to. Each is a separate step,
and each fails the run loudly:

1. **After `vercel pull`** — every variable the app cannot run without is present in the pulled
   environment. A variable typed **Sensitive** in the dashboard is withheld from `vercel pull` by
   design; because the build happens on a GitHub runner rather than on Vercel, Next.js then inlines
   `undefined` and *both the build and the deploy still succeed*.
2. **After `vercel build`** — those values are actually present in the compiled output. The pull
   succeeding does not prove the build consumed them.
3. **After deploy** — the bundle the CDN is serving is the one that was verified. The step fetches
   `/login`, walks its JavaScript chunks, and confirms the API host appears in them.

Assertion 3 is the one that catches a class the other two cannot: a correct build published behind a
stale alias. **It only catches it against the alias this project actually publishes, and until
2026-08-22 it did not**: both it and the smoke check above named `field-repository.vercel.app`, a
site this pipeline has never deployed, so a `--prod` that failed to move *our* alias still found
another product's healthy page and passed. Both now read the alias from the `projectName` that
`vercel pull` writes into `.vercel/project.json`, so the check follows the deploy target instead of
a literal. It deliberately does **not** check `vercel deploy`'s output URL: that URL addresses the
deployment just uploaded and serves the new build whether or not production was ever moved onto it,
which is the one thing this assertion exists to find out. Together they turn "the site is live but nobody can log in" from a support ticket days
later into a red run in five minutes.

**Know the limit of that derivation.** `https://<projectName>.vercel.app` is the domain Vercel
*conventionally* gives a project of that name — it is not a guarantee that the alias is assigned to
it. `.vercel.app` subdomains are globally unique across all of Vercel, so a project whose
conventional domain was already taken gets a suffixed one while the plain name answers for a
stranger's account; the checks would then grade a page nobody here publishes, which is the same
false green as before by a different route. It is right for `designer-repository` today —
`deploy-backend.yml`'s `BACKEND_CORS_ORIGINS` pin corroborates that hostname from a second,
independent place — and the step refuses outright if `vercel pull` ever resolves the project
`field-repository`. The assertion that would need no such argument is `vercel inspect <deployment
url>` after the deploy, checking the alias against the Aliases the platform reports for that
deployment. It is not in the workflow because it cannot be exercised from a checkout with no Vercel
credentials, and an untested hard gate on the production deploy path is a worse failure than the
one it closes. Promote it the next time somebody has the token in hand.

### 1.1 How `wait-for-checks` actually waits

Both deploy workflows carry the same job, and the mechanics matter when you are reading a run that is
sitting still.

It polls `repos/<owner>/<repo>/actions/workflows/checks.yml/runs?head_sha=<sha>` — **the workflow by
FILENAME, never by its display name**, because renaming `name:` at the top of `checks.yml` would
otherwise return an empty list, and an empty list is indistinguishable from "has not started yet". It
prefers a run for that SHA that was **not cancelled**, the `push` run first among those, and falls
back to any run for it, so a re-run or a dispatch of Checks against the same commit is just as good an
answer. (Until 2026-10-09 it preferred the `push` run outright, and a dispatch of Checks on `main`
cancels a push run still in flight, so it graded the cancelled run and ignored the green one.) Sixty
attempts twenty seconds apart is a **twenty-minute budget**, roughly double the measured wall clock
of the three gating jobs; the job's
own `timeout-minutes: 25` sits a hair above it so the loop's error message — which names what it was
still waiting for — is what a reader sees rather than a bare cancellation. The workflow needs
`permissions: actions: read` for this; without it the poll gets a 404 that looks exactly like "not
started yet" and waits out the full twenty minutes before failing.

**When each copy runs.** The backend's is scoped to pushes where `backend/` actually changed
(`needs.changes.outputs.backend == 'true'`) and skips on `workflow_dispatch`. The frontend's runs
only when its gate has already decided to publish and did not record the emergency override — which
is also why the second copy cannot double-red a failure the first already caught: on a push that
touches `backend/`, a red Checks fails the backend's wait, the backend run concludes `failure`, and
the frontend's gate never sets `should_deploy`. The frontend copy runs exactly where the backend's
could not: a push whose backend deploy correctly did nothing and therefore correctly waited for
nothing.

**A cancelled Checks run is not a failed one — since 2026-10-09.** `checks.yml` cancels a run in
progress when a newer push to `main` starts its own, and the poll used to file that under "Checks
failed": two merges a few minutes apart turned the earlier commit's deploy red with a diagnosis that
was not true. A gating job that concluded `cancelled` now gets its own verdict. If `main` has moved
past the SHA, the newer commit's own run ships both, so the wait ends **green** with a *Superseded by
a newer commit* notice and the output `superseded=true`, and nothing is shipped from that run. If the
SHA is still `main`'s tip, nothing newer will ship it, so the wait keeps polling for a re-run or a
dispatch of Checks until the twenty-minute budget runs out, then fails saying *cancelled, not failed*.
A real failure in any gating job still wins over a cancelled one. All four copies (one in each deploy
workflow, here and in `documentation-portal`) carry the same selection, verdict and superseded
branch, byte for byte.

**Both `deploy` jobs name the skip case explicitly** — `success` *or* `skipped` proceeds; `failure`
or `cancelled` does not, and neither does a wait that reported `superseded=true`. A `needs:` on a job
that skipped would otherwise skip the deploy with it, which would turn the emergency override into
"nothing deploys ever". A superseded backend run skips its `deploy` job, so stage 1's `changes` job
never counts it as the commit last deployed.

### 1.2 The release layout on the box, and how to roll back

**This is the runbook to read during an incident.** As of 2026-09-03 the backend no longer deploys
over itself in place.

```
/home/ubuntu/app/releases/<sha>-<run_id>.<attempt>/backend/   one directory per deploy ATTEMPT, its own .venv inside
/home/ubuntu/app/current -> releases/<sha>-<run_id>.<attempt>  the symlink both systemd units point through
```

Each release carries the `.env` it was deployed with, so the `.env` of the release that is currently
serving is never touched by a deploy that may yet fail. **The last three RELEASES are kept** — the
live one, the obvious rollback target, and one more for the case where the obvious target is what
caused the problem. Since 2026-09-17 a directory is not the same thing as a release: directories are
named per deploy ATTEMPT, so a run that failed before the symlink flip leaves one behind that was
never served. Those are not rollback targets and are not counted — the deploy marks a release
`.released` at the moment it flips onto it, the prune keeps the three most recently marked, and it
sweeps unmarked directories separately once they are an hour old. So `ls /home/ubuntu/app/releases`
can show more than three; `ls /home/ubuntu/app/releases/*/.released` is the list you can roll back to.
`current` is never pruned whatever its age or its marker, because a deploy that failed its migration
leaves it pointing at an older release than the newest directories on disk.

**Rollback**, over SSM (there is no standing SSH access to this box — §2 and
[SECURITY.md](SECURITY.md) explain why):

```bash
aws ssm start-session --target i-0e091ca8e6b417b52
ls -lt /home/ubuntu/app/releases            # newest first; the one below `current` is the target
bash /home/ubuntu/app/current/backend/deploy/blue_green.sh rollback <older-release>   # starts it beside the live one, switches when healthy
```

Seconds, no build, no network fetch. **The one thing a flip cannot undo is an applied migration.** If
the release you are rolling back to predates a migration that has run, the old code meets a schema it
was not written for, and the symlink will not save you — that is a restore, not a rollback.
**Never flip back past the Aadhaar fingerprint release once it has saved an artisan**: older code
misses duplicates and starts storing full numbers again. Fix forward instead
([DEPLOY_AWS.md](../backend/DEPLOY_AWS.md), "Aadhaar fingerprint", has the check).

**Each release runs the interpreter it was built with**, so a rollback also needs that interpreter on
the box: `/usr/bin/python3.12` for the releases built before 2026-10-09, the pinned upstream CPython
under `/opt/cpython/` for every release since. Nothing in the deploy removes one a released tree still
uses, and its "Install the pinned CPython on the box" step prints every rollback target's interpreter
on each run and warns about any that would not start ([DEPLOY_AWS.md](../backend/DEPLOY_AWS.md) §3.1).

**Rolling back the web app is a different command, and the obvious one does not work.** Measured
2026-10-09, `designer-repository.vercel.app` was an alias set by hand rather than one of the Vercel
project's domains, and Instant Rollback, `vercel rollback` and `vercel promote` move only the
project's domains. So they left the address users visit on the broken build, and stage 2's own
failure message told the reader to use them until that date. What moves it:

```bash
vercel ls designer-repository --prod                  # the last deployment known to work
vercel alias set <that-deployment-url> designer-repository.vercel.app
```

Then make the next push to `main` the fix or a revert: stage 2's gate compares `main` with what the
alias serves, so any other push publishes the same frontend again.
[DEPLOYMENT_VERCEL.md](DEPLOYMENT_VERCEL.md) §3.1 has the full picture, including the agreed
dashboard change that makes the alias a project domain.

**After any rollback, `--prod` stops moving project domains until a deployment is promoted, which is
why stage 2's `vercel alias set` step must stay** even once that dashboard change is made. An Instant
Rollback, from the dashboard or as `vercel rollback`, turns off auto-assignment of production
domains, so every later `vercel deploy --prod` is staged and the project's domains stay on the
rolled-back build until `vercel promote <url>` or **Undo Rollback** turns it back on. The alias-set
step moves the alias explicitly on every publish, so the site keeps updating through that state; it
is not a no-op once the alias is a project domain (corrected 2026-10-09).

Which is exactly why **a failed `prisma migrate deploy` deliberately does not flip.** The box stays
on the release it was already running, which is code that matches the schema the database actually
has; nothing is left half-deployed, and the run goes red with that sentence in the log. The
migration path also decides its own downtime: `prisma migrate status` is consulted first, and a
deploy with **no pending migration takes the no-downtime path** — flip, then restart, sub-second.
Only a pending migration stops the app first, and it now stops the **queue** as well, because the
queue holds pooler sessions of its own and freeing only uvicorn's leaves the schema engine still
waiting.

**The units are installed as systemd drop-ins, not as replacement unit files.** The step named
"Prepare the release layout and the systemd units" writes
`/etc/systemd/system/fieldrepo{,-queue}.service.d/10-release-layout.conf` (working directory,
`EnvironmentFile`, `ExecStart`, all pointed through `current`) and a second `memory.conf` per unit.
The base units were laid down at first boot by `infra/terraform/user_data.sh` and may carry hand
edits from the months this pipeline could not reach the box; overwriting them wholesale would discard
that silently. Undoing the drop-ins is
`rm -rf /etc/systemd/system/fieldrepo*.service.d && systemctl daemon-reload`. `user_data.sh` has been
updated to bake the same paths and limits into the base units, so a **rebuilt** box matches a
deployed one without this step ever having run; the two are deliberately redundant and are not
allowed to disagree.

**The memory limits, and why they are asymmetric.** The box is a **t3.medium** (4 GiB of RAM and a
2 GiB swap file, Ubuntu 26.04, live since 2026-10-10; read from the AWS console on 2026-11-04). The
limits are the ones set for the **t3.small** (2 GiB) it replaced, kept until they are re-read there. The queue runs ffmpeg and AI transcription. Unbounded, the kernel's OOM killer
picks by badness score, which on this box has meant **uvicorn dying because the queue was hungry**,
with the API then 502-ing for a reason that appears nowhere in its own logs. So `fieldrepo` gets
`MemoryHigh=1000M` and deliberately **no** `MemoryMax`: killing the API to save memory is the outcome
these limits exist to prevent. `fieldrepo-queue` gets `MemoryHigh=1000M` and `MemoryMax=1200M` (since 0.0.15, which builds reports there), because
the queue being killed is recoverable — `Restart=always`, and the job is retried.

**It was a t3.micro with 500M/400M/550M until 2026-09-17, and the day it stopped being one is worth
recording.** A backend deploy failed with the API unable to answer `/health` on its own loopback for
five minutes. The post-mortem step added that same day — the first thing ever to capture the box's
own view of a failed deploy — found it thrashing: 1 GiB in swap, ~14 MB/s paging in *and* out, 85%
iowait, and **steal time 0**, which retired the standing "spent t3 CPU credits" explanation.
`systemctl status fieldrepo` showed uvicorn pinned at its 500M ceiling with 484 MB of the cgroup
swapped out. Released, the same process settled at **634 MB** and started in under 25 seconds
instead of six minutes. uvicorn alone wants ~634 MB, which does not fit in 911 MiB beside the queue
worker, nginx and the kernel — so the ceilings were never sizing the API, they were running it
through swap. The box was resized (`instance_type` in `infra/terraform/main.tf` carries the vmstat
output) and the ceilings raised together; either alone would have made things worse.

The API's figure is now a measurement. **The queue's is not** — 400M was never observed to be hit,
and 800M was simply that arithmetic doubled; 0.0.15 raised it to 1000M for report building. If the queue thrashes on real transcription work, raise
`MemoryHigh` from the memory line in `systemctl status fieldrepo-queue` rather than doubling again.

One more thing the drop-in restates: `Environment=MEDIA_QUEUE_WORKER_ENABLED=false` on `fieldrepo`.
**This paragraph used to claim textual order decides the winner, and that was wrong** (corrected
2026-09-03): systemd collects `Environment=` and `EnvironmentFile=` into two separate lists and
merges the files LAST, whatever the order — `systemd.exec(5)` says so under `EnvironmentFile=` —
so a `.env` that ever gained the variable would beat every `Environment=` line, drop-in or base
unit alike. The restated `false` is documentation and a defence against a unit edit, not a
guarantee. The guarantee is the deploy's refusal step: after writing `.env` on the box, the remote
script greps for `^MEDIA_QUEUE_WORKER_ENABLED=true` and fails the deploy naming the two-drains
incident class, so the one file that CAN override the flag is asserted never to.

### 1.3 The backend dependency lock

`backend/requirements.lock` is the pinned resolution every machine installs from: `checks.yml`'s two
backend jobs, `e2e-live.yml`, and the EC2 deploy alike, all as

```bash
pip install -r requirements.lock
pip install -e . --no-deps
```

`--no-deps` on the editable install is what keeps the lock authoritative — without it pip re-resolves
the project's own declared ranges and can quietly lift a pin. What the lock buys is that CI, the box
and a developer's venv resolve to the **same** versions; before it, three machines each took whatever
the index offered that day, which is how an unpinned transitive dependency turns a green branch red
overnight with no commit behind it.

**It is compiled for Python 3.15 in a Linux container.** 3.15 because the owner's rule is the newest
stable release of everything, production included, and because the Python that resolves the lock
must be the Python that runs it. Since 0.0.7 (2026-11-01) that is 3.15 everywhere: every release venv, built on
the runner, runs on **upstream CPython 3.15.2**, a python-build-standalone build pinned by URL and
SHA-256 and installed on the box root-owned under `/opt/cpython/3.15.2+20261026` (`BOX_PYTHON_*` in
`deploy-backend.yml`, the same four values in `infra/terraform/user_data.sh`, held together by
`backend/tests/test_box_interpreter_pin.py`) — not Ubuntu 26.04's own Python and not the deadsnakes
PPA; `backend/Dockerfile` is on `python:3.15-slim-trixie`; CI's backend jobs and `e2e-live.yml` run
3.15 with `check-latest`, and the backend job warns on any run whose patch differs from the box's pin;
and the lock's header says it was compiled with Python 3.15. `backend/pyproject.toml` requires `>= 3.14` (0.0.8), not `>= 3.15`, only so Dependabot's pip scan, which supports 3.10 to 3.14,
keeps reading `backend/`; ruff targets `py315`. The step from 3.14.8 to 3.15 is in
[RELEASE.md](RELEASE.md) (0.0.7), and the 2026-10-09 reasons it waited are in this file's history.
Linux and not a developer's Windows venv, because a lock compiled there carries that platform's
environment markers: `uvloop` is marker-excluded on Windows and would silently drop out of the
production install. Refresh it deliberately, never as a side effect of something else:

```bash
docker run --rm -v "$PWD/backend:/w" -w /w python:3.15-slim sh -c \
  "pip install -q pip-tools && pip-compile -q --strip-extras --extra dev --upgrade \
   --output-file requirements.lock pyproject.toml"
```

`--upgrade` moves every pin to its newest release, which is what the repository's "latest stable
everywhere" rule asks for; drop it to keep every pin that still satisfies `pyproject.toml` and resolve
only what a range change forces. `python:3.15-slim` suffices while every pin installs without a
compiler; if a future dependency needs a compiler just to report its metadata, use
`python:3.15`, the full image.

Two traps, both already sprung once:

* **`--extra dev`, and NOT `--all-extras`.** The `ai-local` extra pulls `rembg` and `onnxruntime` —
  roughly 400 MB of wheels that `backend/pyproject.toml` explicitly forbids on the API box.
  Measured on the way in on 2026-09-03: `--all-extras` produced a lock carrying `onnxruntime`,
  `rembg`, `numpy` and `scipy`.
* **Use the command above, not the one in the lock's own `pip-compile` header.** The header never
  records `--upgrade`, so it reproduces a compile, not a refresh. (Older pip-tools also wrote
  `--no-index` into it, which passed for real resolves against no index at all; pip-tools 7.6.2,
  which compiled the current lock, no longer does.)

### 1.4 Publishing the Android release — one ordering constraint

`publish-android.yml` posts its release body to `POST /api/app/release`, and as of 2026-09-03 that
body is `{versionCode, versionName, objectKey, url, notes, sizeBytes}`. **The backend carrying
`AppReleasePublishRequest.sizeBytes` must be deployed before the next run of that workflow.** If it
is not, the request is rejected with a 422 and nothing is published — the run fails loudly and
nothing is left half-done, which is the right failure, but it is still a failure a deploy ordering
avoids entirely. See [DATA_MODEL.md](DATA_MODEL.md) for what the column means to a handset.

### 1.5 The four workflows added on 2026-09-03

None of them is a gate, and none of them may be added to branch protection.

**`.github/workflows/backup-db.yml` — nightly database backup.** Daily at 21:17 UTC (02:47 IST; it
was 03:00 UTC until 2026-10-18, and GitHub's late starts put it at 12:45-15:20 IST, inside the field
day), plus manual dispatch. A second schedule, 09:23 UTC, runs only the `freshness` job, which fails
when the newest nightly dump is older than the one that should exist by now, or was written over 26 hours before that dump's deadline, or the newest weekly copy is over 8 days old. "Should exist by now" is today's IST date once IST is past 02:47 plus 6 h of grace, yesterday's before that (2026-11-03: the old "dated today in IST" rule failed a check GitHub started ten hours late, past IST midnight). The rule is `scripts/ci/backup_freshness.sh`, tested against fixed clocks by `scripts/ci/test_backup_freshness.sh` in Checks → Deploy scripts. It installs PostgreSQL client 17 from PGDG — a hard requirement, because `pg_dump` refuses
to dump a server newer than itself and the runner image ships whatever client it was built with —
then `pg_dump --no-owner --no-privileges --schema=public`, gzipped, to:

```
s3://designrepo-media-626159998512/backups/designer-portal/YYYY-MM-DD.sql.gz          (kept 30 days)
s3://designrepo-media-626159998512/backups/designer-portal/weekly/YYYY-Www_YYYY-MM-DD.sql.gz  (first run of each week, kept a year)
```

The date is the India date, so a late start past midnight UTC still gives each night one key.

**Restore:** `aws s3 cp <key> - | gunzip | psql "$TARGET_DSN"`. That is the whole procedure; the dump
carries no ownership or grants precisely so it restores into a fresh instance whose roles do not
exist.

Three things about it are deliberate and easy to undo by accident. **The `backups/` prefix is
private** only because `aws_s3_bucket_policy.media_public_read` grants anonymous `GetObject` on
`media/*` and on nothing else — do not move these objects under `media/`, and never widen that policy
to `/*`. **Retention is not in the workflow**: a job that could expire objects would need delete
rights over the bucket that also holds every photograph in the product, so expiry is an
`aws_s3_bucket_lifecycle_configuration` in `infra/terraform/main.tf`: 30 days for the dated nightly
keys, 365 for `weekly/`. If the
rule is ever removed the job keeps working and the bucket grows forever, which is a cost problem
rather than a data-loss one, and is the right way round. **There is no `|| true` anywhere in the
file**: every step fails the run, and the last step re-reads the uploaded object's metadata from S3
rather than trusting the upload's exit code, with a 100 KB floor asserted both locally and remotely —
because the failure being closed is not "the copy errored" but "the copy succeeded and wrote
nothing".

**`.github/workflows/monitor.yml` — uptime probe.** Every 15 minutes it asserts `/health/ready`
(**not only** `/health`, which deliberately never touches the database and would report 200 through
a total data outage — `/health` is probed too, since 2026-10-17, so an alert tells "the box is down"
apart from "the database is"), that the web app serves `/login` (**not** `/`, which redirects happily
from a build that cannot render anything), and that `/.well-known/assetlinks.json` is served directly
as JSON for `com.designprototype.workshop` with the certificate in `ANDROID_RELEASE_CERT_SHA256` —
when that file breaks, links quietly open in the browser instead of the app. **Since 2026-10-17 a red
run also opens an issue labelled `outage`**, updates that same issue while the outage lasts (a new
comment only when what is failing changes), and comments and closes it on the first all-green run;
the job holds `issues: write` for that and nothing more. The `outage` label is reserved for the
probe: it only edits or closes an issue it opened itself (marked by a hidden `outage-signature`
line), so an issue a person labels `outage` by hand stays open until a person closes it. documentation-portal runs the same file
shape. The readiness check parses the payload with `jq` and fails on
three separate conditions: a non-200, `database` not true, and **`latencyMs >= 2000`**. That last one
is the half that earns its keep — this deployment has a documented history of pool exhaustion whose
first symptom is a probe that still succeeds and takes seconds, and 2000 ms is a ceiling on a healthy
p99, not a target.

**It is explicitly a floor, not the answer.** It runs on GitHub, so a GitHub Actions incident takes
the monitor down together with the ability to notice it is down — and a monitor that is silent both
when everything is fine and when it cannot run at all is a monitor whose silence means nothing.
UptimeRobot's free tier or Better Stack, pointed at
`https://d3ekigkotd1xa2.cloudfront.net/health/ready`, is strictly better and should replace it: an
external checker probes from several regions and can page rather than email. Keep this file when that
lands, or delete it — but do not keep it and believe it is the alerting.

**`.github/workflows/e2e-live.yml` — the live browser suite.** **On demand only**
(`gh workflow run "Live end-to-end suite" --ref <branch>`). It is
[TESTING-E2E-LOCAL.md](TESTING-E2E-LOCAL.md)'s sequence, scripted: compose up, migrate, seed, start
the API, `next build` then `next start`, `npm run test:e2e`. Until it landed, the only machine that
had ever executed the non-`*-unit` specs was one developer laptop. It **must not** be added to branch
protection — the stack takes minutes to stand up before the first assertion, and putting that on
every pull request would triple the cost of a one-line change and go red for reasons unrelated to the
diff. Retries stay at the config's zero, deliberately: a suite run this rarely is exactly the one that
must be believed.

> **It was `cron: 0 4 * * 1` from 2026-09-03 and the schedule was removed 2026-09-21.** All three
> scheduled runs were red and none was acted on: 09-07 hit the 45-minute job timeout and left no
> artifacts behind (`if: failure()` does not fire on a cancellation), and 09-14 and 09-21 both died
> in seconds when `docker compose up` could not pull MinIO — Docker Hub had dropped `minio/minio`,
> fixed by repointing `docker-compose.yml` at quay.io. A weekly run is a signal only if somebody
> reads it; two weeks red on an unrelated registry change says nobody was. The workflow's own header
> carries the full record and lists the two things to fix before any schedule goes back on it.
> **quay.io went the same way by 2026-10-09** (both MinIO images answer 401 to an anonymous pull, and
> upstream MinIO is archived), so the stack now runs `docker.io/pgsty/silo`, a maintained fork of the
> same MinIO source, under the same service name; `docker-compose.yml` records what was checked.

It brings the stack up with a **bare `docker compose up -d`**, which is a dependency on a promise
[DOCKER.md](DOCKER.md) makes and `checks.yml`'s packaging job asserts: a profileless `up` starts
exactly three services — postgres, minio, and the one-shot bucket creator. Adding a fourth service
outside a profile breaks this suite as well as that job. Its header recorded (until the 0.0.10 comment
strip) **two departures from the document it scripts**, both forced by CI rather than chosen: the **host ports are pinned in the job's
`env:`** (`55432` for Postgres, `9010` for MinIO) because 55442 is an override in a gitignored `.env`
on one laptop and a runner has no such file, and it runs **`prisma migrate deploy`**, which the
document does not mention because that laptop's database already had the schema.

**`.github/workflows/android-emulator.yml` — instrumented tests.** `workflow_dispatch` only, and
that is a cost decision rather than a taste. An emulator job needs KVM, boots a system image and
takes fifteen to thirty minutes — an order of magnitude more runner time than everything else here
put together, on a fleet whose entire infrastructure is one t3.small. It runs the instrumented test
classes under `android/app/src/androidTest/` — the ASR engine probes, the device-tier probe, the
language-pack probe, the custom-section store and the stage-authority device tests — which
`android-build.yml` cannot, because that workflow compiles, lints and assembles on a bare runner with
no device attached. The count is in [REPO_FACTS.md](REPO_FACTS.md); the two worth caring about most
are `DwCustomSectionStoreDeviceTest` and `DwStageAuthorityDeviceTest`, because they assert behaviour
that only exists on a real Android runtime and that no JVM unit test can replace.

```bash
gh workflow run "Android instrumented tests" --ref <branch>
```

**Two shards since 0.0.15.** The job is a matrix, `connectedDebugAndroidTest on an emulator (shard 1 of 2)`
and `(shard 2 of 2)`, each on its own emulator. Each passes
`-Pandroid.testInstrumentationRunnerArguments.numShards=2` and `shardIndex` (0 and 1), and
`AndroidJUnitRunner` assigns each test method to exactly one shard by a stable hash of its name, so
every test runs once across the two. Each shard stages the speech model, because the probe that needs
it can land in either, and each runs the "tests ran, none failed" check below on its own report. The
results artifact is `android-instrumented-results-shard-1` and `-shard-2`.

It takes one input, `api-level`, defaulting to **`37.0`** — a string with the minor level, because
the SDK publishes Android 17's platform and system images only as `android-37.0` and the runner
builds both package names from the value verbatim. The emulator is `google_apis` / `x86_64` on a
`Nexus 6` profile with animations disabled, 4 GB of RAM and an 8 GB data partition, and the job runs
`./gradlew :app:connectedDebugAndroidTest` under JDK 25 with an explicit KVM udev step. It fetches and
verifies the sherpa-onnx AAR the same way `android-build.yml` does — until 2026-10-09 it did not, so
no run of it could have compiled — and it stages the speech model `DW_ASR_MODELS` pins at
`/data/local/tmp/dwasr`, digest-checked from the release tarball `DwAsrModel.kt` names, because
`DwAsrEngineProbeTest` fails rather than measure nothing.

**A green run means tests ran, since 2026-10-09.** The workflow's first run that day (37930568222)
went green with nothing executed: the debug APK did not fit the emulator's default data partition,
and AGP 9.4's `connectedDebugAndroidTest` logged the failed install, ended `BUILD SUCCESSFUL` and
wrote a report counting 0 tests. The job now reads that report after the emulator step and fails
when no test executed or one failed, writes the counts to the job summary, and keeps what the probes
printed as `probes-logcat.txt` in the `android-instrumented-results-shard-<n>` artifacts.

The second run (37935344589) failed that check, correctly, and its logcat showed why: SurfaceFlinger
aborting in a loop (`!rcEnc->featureInfo()->hasReadColorBufferDma`), so the install found no package
service. The runner image ships SDK Command-line Tools 12.0, whose avdmanager writes
`target=android-0` for a minor-versioned image such as `android-37.0`; the emulator then boots it as
API 3 without the graphics features Android 17 needs (ReactiveCircus/android-emulator-runner#482).
So the job replaces `cmdline-tools/latest` with 23.0, the newest stable release on 2026-10-09,
refuses an AVD whose `target=` is not the API level asked for, and builds both APKs before the
emulator boots, so the compile does not compete with it for the runner's cores.

The third run (37937482647) was the first to execute the tests: 22 of 24 passed. One failure was a
real defect — Pause and Cancel on a speech-model download let the transfer run on to the end of the
file — fixed in 25ec2cd. The fourth (37939404066) failed the other one, `DwAsrModelTransferProbeTest`'s
speed check: the download meter's window began when the response headers arrived, so a host that
waited three seconds before its first byte read as "3 kB/s · about 6 hr 50 min left". `DwTransferMeter`
now measures the rate from the first byte and keeps the stall clock on the headers (c9d4a34), and the
fifth run (37944158602) passed all 24. As of 2026-10-09 a run on `upgrade/dp-android` is green.

**The R8-shrunk release build was launched on the same emulator before the upgrade was tagged**, by a
temporary `release-smoke` job that lived in this workflow on `upgrade/dp-android` only and was removed
again once it had run green. It built `assembleRelease` with the `debugSignRelease`, `releaseAllAbis`
and loopback `apiBaseUrl` opt-ins `android/app/build.gradle.kts` documents — no secret read — checked
the APK for everything reached by name (manifest classes and their constructors, R8-renamed
`META-INF/services` files, sherpa-onnx's native methods against the library's exports, Credential
Manager's provider, the seven Retrofit interfaces), then drove the app against a local stub: the
sign-in card, set-password links in fragment and query form through the POST-404-GET fallback, a
password sign-in, and the designer profile's https and loopback pictures drawn by Coil. It ran green
three times — 37949869530, 37951774101 and 37953735603, the last on 20c04fe — with no crash, no
R8-shaped exception and no link token in the app's own log lines; its stub, driver and static checks
are in that branch's history at 20c04fe, removed in the commit after. Its last run also put the keyboard
over the designer profile's lowest text box: the window panned the focused box to sit directly above
the keyboard, so `SystemBarsInsetsRoot` leaving the IME inset alone does not hide the box being typed
in on Android 17; the line under it and anything further down stay behind the keyboard until it
closes. Sync, uploads, dictation on ARM, a live camera and Credential Manager were not exercised
shrunk, and stay on the handset checklist.

**It is not wired into branch protection and must not be**: a required check a human has to remember
to trigger is a required check that blocks every pull request forever.

### 1.6 Every action is pinned to a commit SHA

As of 2026-09-03, every `uses:` in every workflow in this repository names a commit SHA with the
human-readable tag in a trailing comment. A version tag is mutable — the owner of an action can
repoint `v4`, and the next deploy then runs different code on the box holding this product's database
credentials, with no change visible in any file here.

**"Every" is literal — verified 2026-09-03 with `grep -n "uses:" .github/workflows/*.yml`, and it now
includes `keep-supabase-active.yml` and `publish-android.yml`, which an earlier note recorded as the
two files still on mutable tags.** `backup-db.yml` and `monitor.yml` have no `uses:` at all: neither
checks the repository out, deliberately.

Three things are *not* pinned and all three are on the record. `deploy-frontend.yml` installs
`vercel@latest` — deliberate, because the CLI must match a platform that changes under it. Every job
that installs with npm installs `npm@12` first (2026-10-09; no Node release ships npm 12 yet), which
follows its major the way `node-version-file`'s `engines.node` of `24.x` does, and is deleted once the
Node that field resolves to brings npm 12 itself. And the Android toolchain under `android/` is pinned
by VERSION, not by digest, with two exceptions: since 2026-10-09 the Gradle wrapper carries a
`distributionSha256Sum`, so a tampered distribution fails the wrapper's own check, and the vendored
sherpa-onnx AAR, which no repository serves, is checked against its SHA-256 and byte size in all three
Android workflows. AGP, Kotlin and every other library resolve by version, with no Gradle
dependency-verification file.

Pinning introduces its own failure mode, which is a pin that rots. `.github/dependabot.yml` is what
closes it: **github-actions weekly** (Monday 04:00 Asia/Kolkata, at most 3 open PRs, `ci` commit
prefix), plus **npm on `/frontend`** and **pip on `/backend`** monthly, minor-and-patch grouped and
majors left individual, plus **gradle on `/android`** monthly since 2026-10-09 (the Kotlin compiler
and its two plugins grouped so they move as one, and the Gradle wrapper bumped with the rest). It
does **not** refresh `backend/requirements.lock` — that is pip-compile
output, so a pip PR moves the range in `pyproject.toml` and the lock has to be recompiled in the same
PR (§1.3). `pip` also ignores **ruff** (minor and major). It used to ignore **bcrypt** entirely, for
passlib's sake; since 2026-10-09 passlib is gone and a bcrypt bump is an ordinary one, gated by
`backend/tests/test_password_hash_compat.py`.

**The pins as of 2026-10-09**, each the latest release, its tag's commit read off the GitHub API on
that day: `actions/checkout` v7.0.1, `actions/setup-python` v7.0.0, `actions/setup-node` v7.1.0,
`actions/setup-java` v6.0.1, `actions/upload-artifact` v7.0.2, `reactivecircus/android-emulator-runner`
v2.38.0, `webfactory/ssh-agent` v0.10.0. checkout v7 refuses to check a FORK's pull request out under
`pull_request_target` or `workflow_run`; the two `workflow_run` workflows here (deploy-frontend.yml,
android-build.yml) only ever chain from pushes and dispatches on this repository, so the guard — which
keys on the triggering run's event being a pull request — never applies to them.

**The runner image is pinned too: `runs-on: ubuntu-26.04` in every job, since 2026-10-09.** It was
`ubuntu-latest`, which GitHub moves to a new Ubuntu on its own schedule (to 26.04 in November 2026), so
the OS under every job could change with no diff here. What 26.04 changes, checked per job: Docker
Compose 5 (e2e-live's `ps --format json` greps still match — measured with Compose 5.5.0), a default
JDK of 25 (the Android jobs set 17 through setup-java), a system Python 3.14 and a cached 3.14.7
(setup-python with `check-latest` installs python.org's newest 3.14 regardless), OpenSSL 3.5 (Prisma's
CLI still fetches its `debian-openssl-3.0.x` engine there, which libssl.so.3 runs), PGDG's
`resolute-pgdg` for backup-db's `postgresql-client-17`, and kubectl/kustomize/AWS CLI/gh/jq still
preinstalled. Moving to the next image is the same one-word change in every job, made deliberately.

**The emulator jobs can borrow the owner's machine.** A picker step runs on `ubuntu-26.04` before them: the
`Pick the runner for the emulator jobs` job in `android-emulator.yml`, and the last step of Design fidelity's
`Changed areas`, so that workflow waits for no extra hosted job. It gives the organisation's self-hosted runner
labelled `vars.EMULATOR_RUNNER` (`iit-fast`: one machine with KVM that runs one job at a time) to one emulator
job of the run, the longest, and only while that runner is online and idle and no other job already waits for
it. Every other emulator job runs on `ubuntu-26.04`, and so does every emulator job when the variable is unset,
when `GH_RUNNER_ADMIN_PAT` is not available to the run, or when the pull request comes from a fork, so nothing
ever queues for the machine. There, `.github/actions/bare-runner` installs what the hosted image ships (JDK 25,
the Android SDK, the emulator's libraries, the AWS CLI) and `.github/actions/bare-runner-cleanup` removes the
containers the job started. Delete the variable to keep every job on GitHub's runners.

---

### 1.7 CI speed: concurrency, path filters, shards and failing-first proofs (0.0.15)

The account is a free GitHub user with about twenty concurrent jobs across both portals, so 0.0.15
cut the runner time a pull request costs without changing what any job tests.

**Concurrency.** Checks, Android build, Design fidelity and CodeQL each have
`concurrency: { group: <workflow>-<ref>, cancel-in-progress: true }`, so a new push to a pull request
cancels the run for the old head. The key is the pull request number, or the ref outside a pull
request (`android-build.yml` uses `github.event.workflow_run.head_branch` for its `workflow_run`
trigger). `android-build.yml` used to key on the head SHA, which never cancelled anything because
every push has a new SHA. The deploy workflows still never cancel (§5).

**Path filters, job by job.** The workflows still start on every pull request; a first `Changed areas`
job diffs the pull request against its base with plain git (`git diff --name-only base...head`, a
blobless full-history checkout) and the other jobs read its output in their `if:`.

| Change | Skips |
|---|---|
| only `android/**` (Checks) | `Backend integration tests` (all shards), `Failing-first proofs`, `Questionnaire unify migration`, `Questionnaire client against a real stack` and the five `… in a browser` jobs |
| nothing under `android/**` and not `design-fidelity.yml` (Design fidelity) | `Android screens at board size`, the only emulator a pull request starts. `Board and build side by side` already treats the Android shots as optional |
| nothing in `android-build.yml`'s `paths:` list (unchanged) | the whole Android build. The list is `android/**`, the workflow file and the backend and frontend files the Kotlin parity tests read |

`android-emulator.yml` runs only by hand, so no change starts it. These are never skipped:
`Backend tests`, `Web typecheck, lint and unit specs` and `Docs check` (the three in `GATING_JOBS`),
plus `Container and manifest packaging`, `Questionnaire parity (both portals)`, `Deploy scripts`,
`Shared-file manifests` and `Comment stripper`. `Backend tests` stays on for Android-only changes
because 39 of its test modules read Kotlin sources under `android/` (contract and parity tests), and
it finishes before the Android build anyway. Pushes to `main`, `workflow_dispatch`, and pull requests
from a `release/*` branch always run everything. If the diff cannot be computed, everything runs.

There is no branch protection on `main` (read 2026-11-08:
`gh api repos/craftecosystem-ui/designer-portal/branches/main/protection` answers 404, and the
repository has no rulesets), so a skipped job cannot leave a required check pending. If protection is
added, require only the three gating jobs, which never skip.

**Shards.** `Backend integration tests` is a three-way matrix. `scripts/ci/pytest_shard.py` lists every
`test_*.py` and `*_test.py` under `backend/tests` as pytest would collect them, sorts the paths, and
gives shard *k* the files whose position modulo 3 is *k−1*. It refuses to run if the three shards do
not partition the list exactly, or if a shard is empty, so every test file runs in exactly one shard.
Each shard keeps the `database: local DSN resolved` assertion. On the run the split was measured on
(42407873141), the suite took 722 s of a 13-minute job, and no single test took more than 38 s. Each
shard should take about 4 minutes of pytest plus about 75 s of setup. The emulator's two shards are
described in §1.5.

**Failing-first proofs.** `backend/tests/failing_first.json` is a JSON array, sorted by `id`, of
`{"id", "tests", "revert", "to"}` entries. `tests` are pytest node ids relative to `backend/`.
`revert` are paths relative to the repository root, and must not include the test files.
`to` is the commit before the fix. The `Failing-first proofs` job checks out the full history, runs
the runner's self-test (`scripts/ci/test_failing_first.py`, with no database), then migrates the same
`pgvector/pgvector:pg17` service as the integration job and runs `scripts/ci/failing_first.py`. For
each entry, the runner:

1. checks out `revert` at `to` (a path that did not exist at `to` is removed);
2. runs the tests, which must **fail**: exit code 1, at least one failed test, and no errors. A
   collection or import error is a runner failure, not proof;
3. restores the paths from `HEAD`;
4. runs the tests again, which must **pass**, with at least one test executed.

It refuses an entry whose paths are identical at `to` and `HEAD`, or that have local changes. It
writes a proven or NOT proven table to the job summary. An entry is proof for the release that adds
it: delete it once that release is on `main`, because an old `to` stops reverting cleanly as the code
around it moves.

## 2. Required repository secrets

**Settings → Secrets and variables → Actions → New repository secret.** Names are case-sensitive.

| Secret | Used by | Where to get the value |
|---|---|---|
| `EC2_HOST` | backend | Elastic IP of **this portal's** API box: `13.206.216.18` (instance `i-0e091ca8e6b417b52`, tagged `designrepo-api`). From the repository: `cd infra/terraform && terraform workspace show` — it must print `designrepo` — then `terraform output api_public_ip`. In the EC2 console pick the instance tagged **`designrepo-api`**, never `fieldrepo-api`: both exist in the same account and region. `15.207.145.174` is the field repository and must never appear here. |
| `EC2_SSH_KEY` | backend | The **entire** private key file for that instance's key pair `designrepo-deploy`, `-----BEGIN…` through `-----END…` inclusive, with the trailing newline: `infra/terraform/designrepo-deploy.pem`. Paste the file contents, not the path. `*.pem` is gitignored — never commit it. The sibling `infra/terraform/fieldrepo-deploy.pem` opens the *other* product's box; pasting it together with the IP above is the pair that deploys successfully onto the wrong machine. |
| `BACKEND_ENV` | backend | The full contents of the production `backend/.env`: `DATABASE_URL`, `JWT_SECRET`, `AWS_*`, `OPENAI_API_KEY`, `GEMINI_API_KEYS`, `ELEVENLABS_*`, `DEEPGRAM_*`, `BACKEND_CORS_ORIGINS`, … Every key and its meaning is in [ENVIRONMENT.md](ENVIRONMENT.md). Easiest source of truth, over an SSM session on the box: `cat /home/ubuntu/app/current/backend/.env` — `current` is the symlink to the live release (§1.2), and each release carries the `.env` it was deployed with, so reading the path without `current/` reads whichever release happens to be there. The workflow pipes the value over the SSH tunnel; it is never on a command line. |
| `VERCEL_TOKEN` | frontend | <https://vercel.com/account/tokens> → **Create Token**. Scope it to the **team that owns `designer-repository`**, not "Personal Account", or the CLI 403s. Set an expiry you will actually remember — the deploy starts failing with `Error: Not authorized` the day it lapses. This is the only genuinely sensitive value of the three Vercel ones. **Measured 2026-10-09 (token metadata, never the value):** the token this repository uses had USER scope and NO expiry, so a leak would give permanent control of every project on the account. Replacing it with a team-scoped, expiring one, then revoking the old one, is an open owner decision; record the expiry date here when it is made. |
| `VERCEL_ORG_ID` | frontend | `team_pcTf4Alb2DCIwq2IZcdu00dS`. Also at Vercel → Team Settings → General → **Team ID**, or in the `.vercel/project.json` that a local `vercel link` writes inside `frontend/` (`orgId`). An identifier, not a credential. Both products live in this one team, so it is the one Vercel value that is the same either way — and therefore the one that cannot warn you. |
| `VERCEL_PROJECT_ID` | frontend | `prj_uRYcc64FRwcrkvMDZg9Gp7ZEtCoc` — Vercel → Project **`designer-repository`** → Settings → General → **Project ID**. CORRECTED 2026-08-23: this row said `design-repository`, and the owner has confirmed the production target is **`designer-repository`** — measured, `designer-repository.vercel.app/login` answers 200 and `design-repository.vercel.app/login` answers 404. A root-path probe returns 200 for both and proves nothing. (Until 2026-10-09 this sentence named `designer-repository` on both sides, which made the evidence a tautology; `deploy-backend.yml`'s CORS comment kept, until the 0.0.10 comment strip, the original measurement.) The id was written by `vercel link`, whose `.vercel/project.json` recorded `projectName: designer-repository`; that file is gone from every checkout. **Corroborated 2026-10-09 against the live record instead:** the deployment the alias serves carries `githubRepo` `designer-portal` and a `deployedRunId` that is one of this repository's runs, which only a correct `VERCEL_PROJECT_ID` can produce. An identifier, not a credential, but it is the **deploy target**: `prj_EzXN8hhGKpMciFBrZRdxpcgUUzN0` is the field repository's project, and publishing there succeeds — it replaces another product's live site with this one's build. `deploy-backend.yml` pins `BACKEND_CORS_ORIGINS` to `designer-repository.vercel.app`, so the correct target is also the only one the API will answer. |
| `SUPABASE_DATABASE_URL` *or* `DATABASE_URL` | keep-alive cron — **live again since 2026-09-02** (dormant 2026-08-22 → 2026-09-02) | A PostgreSQL connection string for the keep-alive ping. `SUPABASE_DATABASE_URL` is **set** (2026-09-02): the provider hosting production today pauses idle free-tier projects, which is the case the cron exists for. The secret holds the session DSN; the script rewrites `:5432 → :6543` itself for a `.pooler.supabase.com` host so the nightly ping lands on the transaction pooler and never occupies a session slot. Unrelated to deploys either way. |

> `.vercel/` is gitignored and is created by `vercel link`, so it is absent from a fresh clone —
> which is why the two rows above name it as a directory `vercel link` produces rather than as a
> repository path.
>
> ~~`field-repository` is the Vercel **project's** name and is deliberately not rebranded: a
> project's name and its production domain are console state, not repository state, and "correcting"
> either here would describe a project that does not exist. `deploy-backend.yml` pins the same host
> in `BACKEND_CORS_ORIGINS` for the same reason, with the full argument next to it.~~
> **STRUCK 2026-08-22 — the argument was sound and the premise was false.** This repository's
> project is `designer-repository` (`frontend/.vercel/project.json`), and `deploy-backend.yml` pins
> `BACKEND_CORS_ORIGINS` to `https://designer-repository.vercel.app,https://designer-repository.vercel.app,http://localhost:3000`
> — it does **not** name `field-repository` anywhere. So the paragraph was defending a
> not-rebranded name that was never this project's name in the first place, and it is what kept the
> wrong project id in the table above and the wrong hostname in three checks in
> `.github/workflows/deploy-frontend.yml`. The general rule it states still holds — console state is
> not repository state — which is why that workflow now **resolves** the production alias from
> `.vercel/project.json` at deploy time instead of writing any hostname down at all.

`GITHUB_TOKEN` is **not** something you create — GitHub injects it per run. Stage 2 uses it only to
read the Checks run and its jobs, and to look up the run that published what is currently
live (`permissions: actions: read`). Until 2026-09-17 it was also used to download stage 1's
change-detection artifact; that artifact no longer exists.

**The Vercel project is deliberately NOT linked to the GitHub repository.** It was, and every push
produced a second, competing build: Vercel's own Git integration cloning the repo and building it
with no knowledge of this pipeline's ordering. Twelve of those failed outright with `No Next.js
version detected`, because the project's Root Directory was unset and Vercel was building the
repository root, whose `package.json` has no `next` in it. Setting Root Directory to `frontend`
fixed the error; `frontend/vercel.json`'s `ignoreCommand` then turned the builds into cancellations
rather than failures — but a cancelled build is still a deployment record and still an email, for
work that was never wanted. So the link is removed outright: `DELETE /v9/projects/{id}/link`.

GitHub Actions is the only publisher, it authenticates with `VERCEL_TOKEN` rather than with the
repository connection, and `vercel deploy --prebuilt` does not need the project to know about GitHub
at all — verified by deploying successfully immediately after unlinking. The cost is that pull
requests no longer get automatic preview deployments; if those are ever wanted back, re-link in the
dashboard and rely on `ignoreCommand` to keep Git builds off `main`.

~~**Until the three Vercel secrets exist, stage 2 skips instead of failing.**~~ **Stage 2 FAILS when
`VERCEL_TOKEN` is missing, and has since 2026-08-23.** Its gate job checks for the secret and, when it
is absent, writes the table above into the run summary, reports `should_deploy=false` and exits 1.
The paragraph that stood here defended the old green skip ("a red X that everyone knows to ignore is
worse than no X at all"). Run 32632590460 is why it went: it published nothing, concluded `success`,
and the owner went looking for UI changes the site had never received. Stage 3 still fires either
way, because `android-build.yml` chains on completion, not success.

> **UNVERIFIED:** which secrets the repository currently holds cannot be read from a checkout. An
> earlier version of this document asserted the set was `BACKEND_ENV`, `DATABASE_URL`, `EC2_HOST` and
> `EC2_SSH_KEY` only; the Vercel project has since been unlinked and deployed successfully through
> the CLI, which is only possible with `VERCEL_TOKEN` present, so that list is stale. Read the real
> one at **Settings → Secrets and variables → Actions**, or `gh secret list`. Do not restate it here
> — the value of this paragraph is the *mechanism*, and the inventory belongs in the console.

The Android workflow needs **no secrets at all**. It produces a debug-signed APK, and debug signing
uses the auto-generated debug keystore. The release key is deliberately not in CI.

### Not GitHub secrets: the `NEXT_PUBLIC_*` values

`NEXT_PUBLIC_API_URL`, `NEXT_PUBLIC_GOOGLE_CLIENT_ID`, `NEXT_PUBLIC_MAPTILER_API_KEY` and friends are
**build-time** variables that live in the Vercel project (Project → Settings → Environment
Variables, DEPLOYMENT_VERCEL.md §2). `vercel pull` fetches them into the runner before
`vercel build`, so the Vercel dashboard stays the single source of truth and you do not maintain the
same value in two places. Change one there and re-run this workflow (or push) to pick it up.

---

## 3. One-time setup

1. **Add the three `VERCEL_*` secrets** above. The other secrets already exist.

2. **Ensure Vercel is not also publishing.** ~~This is not optional and it is the easiest thing to
   miss.~~ **Already done, and done more thoroughly than this step described:** the Vercel project
   has been **unlinked from the GitHub repository** outright (`DELETE /v9/projects/{id}/link`), so
   there is no Git integration left to race the pipeline. See the "deliberately NOT linked"
   paragraph in §2 for why cancelling builds was not enough.

   The belt-and-braces layers behind that should both be in place: `ignoreCommand: "exit 0"` in
   `frontend/vercel.json`, and `gitProviderOptions.createDeployments` disabled at the project level.
   **Measured 2026-10-09, only the first was:** `createDeployments` read `enabled` on
   `designer-repository`. Disabling it is `scripts/vercel-ci-setup.mjs` step 2, or one `PATCH
   /v9/projects/{id}`, and it is part of the dashboard work agreed that day. If the link is ever
   restored for PR previews, those two are what keep Git builds off `main`.

3. **Merge these workflow files to `main`.** `workflow_run` only fires for workflow files that exist
   **on the default branch** — on a feature branch, stages 2 and 3 will not trigger no matter what
   stage 1 does. Stage 3 still builds on pull requests, so PR feedback works before the merge.

4. **First run:** push a no-op commit to `main` (or `workflow_dispatch` the backend workflow) and
   watch all three go green in order before trusting the chain.

---

## 4. Running things by hand

| Goal | How |
|---|---|
| Deploy the backend now | Actions → *Deploy backend to EC2* → **Run workflow**. Manual dispatch always deploys (it skips change detection). Stage 2 does **not** chain off a manual dispatch of stage 1 unless the run completes on `main`. |
| Deploy the frontend now | Actions → *Deploy frontend to Vercel* → **Run workflow**. `force` **defaults to true**, and it now bypasses **two** gates, not one: it deploys regardless of what changed *and* it skips the wait for Checks on that SHA (§1.1). That is the documented emergency override — and because true is the default, the ordinary manual dispatch already takes it. **Untick `force` to get the gated path.** |
| Build the APK now | Actions → *Android build* → **Run workflow**, or open a PR touching `android/**`. |
| Re-deploy after changing a Vercel env var | Re-run *Deploy frontend to Vercel*. `NEXT_PUBLIC_*` values are baked at build time; changing them in the dashboard does nothing until something rebuilds. |
| Get the APK | The run's **Artifacts** section → `app-debug-<sha>`, holding `DesignWorkshop_Android-App_Debug-Build_v<version>.apk`. Debug-signed: sideload-only, and Android will refuse to install it over a release-signed build. |
| Run the Checks suite now | Actions → *Checks* → **Run workflow**. Or locally, which is faster — `PYTHONUTF8=1 python -m pytest -rf --durations=15` from `backend/` (see [QA_AUDIT.md §5](QA_AUDIT.md) — an empty environment does **not** give you the pure core, it gives 70 collection errors) and `./.venv/Scripts/ruff.exe check .` also from `backend/`, because that job lints as well as tests — `check .`, not `check app`, which is narrower than the gate; `npx tsc --noEmit && npx eslint . --max-warnings=0 && npm run test:unit` from `frontend/`; `node docs/tools/check-docs.mjs` from the repo root **on a clean tree**, since `REPO_FACTS.md`'s line counts are read off disk. **`-q` is what this row used to prescribe and it is now the one flag that must not be used** — under `-q` pytest never writes `conftest.pytest_report_header`, so the `database:` sentence saying whether the database-backed modules ran or skipped is absent, and the job's own grep counts it and goes red. **The backend job has a SECOND step that is not in the list above on purpose:** *Prove the database gate on a runner that has only a dotenv* writes `backend/.env` and deletes it again, and it refuses to start if that file already exists. Do not paste it into a terminal on a machine that has real credentials there. |

---

## 5. Known limits, and things that are deliberately not gates

- ~~**The backend test suite is not a gate, and it should be.**~~ **BUILT — 2026-08-20, and not in
  the shape this bullet asked for.** `grep -rn pytest .github/workflows/*.yml` is no longer empty:
  the `Backend tests` job in `checks.yml` runs the whole suite. The bullet asked for "a job running
  `cd backend && python -m pytest -q` that stage 1 `needs:`", and a `needs:` inside
  `deploy-backend.yml` was rejected on purpose — that workflow only fires on `push: main`, so the
  job would never have run on a pull request, which is where the drift it guards against is
  introduced. A separate workflow runs on both. **The rest of what the bullet asked for landed on
  2026-09-03: it now DOES block the deploy.** `deploy-backend.yml` still fires on `push: main`
  independently and still cannot `needs:` across a workflow file — that constraint is real and did
  not change. What closed the race is a `wait-for-checks` job inside each deploy workflow that polls
  the Checks run at the same SHA and refuses to hand over until `Backend tests`, `Web typecheck, lint
  and unit specs` and `Docs check` are green (§1.1). **It does not block a MERGE**, which is a
  different question and still needs branch protection. See §1.
  **The description of the SUITE in the previous version of this bullet was also wrong twice, and
  both corrections are load-bearing.** It first described "294 cases passing in 8.7 s … with **no**
  database fixture, no test client and no secrets" (true on 2026-07-27; `backend/tests/` has since
  grown to the count in [REPO_FACTS.md](REPO_FACTS.md), and ~28 modules import
  `fastapi.testclient.TestClient` and drive real routes against Postgres). It then said "a CI box
  with no `DATABASE_URL` runs the pure core and skips the rest" — **MEASURED, it does not.**
  `app.core.config.Settings` requires `DATABASE_URL`, `JWT_SECRET`, three AWS values and
  `MASTER_ADMIN_EMAIL`, so an environment holding none of them fails to build `Settings` and gives
  **70 collection ERRORS**, collecting 1244 of ~3230 tests — among the casualties
  `test_reference_carry.py`, the entire carry-fidelity suite the workflow exists for. That is why
  the job exports deliberately unusable placeholders including an `.invalid` DSN; the DSN, not the
  absence of one, is what makes the ~28 modules skip. With them it is 2862 passed, 381 skipped, 0
  failed, in four to five minutes. **That "second, larger decision" was taken on 2026-09-03**, and
  not by changing this job: `Backend integration tests` is a separate job in the same file, with a
  `postgres:17` service container (production's major; it was 16 until 2026-10-09) and a loopback DSN, running `prisma migrate deploy` and then the
  whole suite so the modules that skip here actually execute. `Backend tests` is deliberately
  unchanged — it is fast, needs no service, and it is the one that gates. The new job is advisory
  until somebody has watched enough runs to know what it costs; see §1's table. **Its 37 failures
  of 2026-10-01 to 2026-10-09 were not the interpreter's** — the same 37 failed on 3.14.8. pytest
  registered its two async plugins in whatever order site-packages listed them, a runner-image
  update flipped that order, and an anyio test's async fixture then ran on a different event loop
  from its test. PR #24 moved the three modules onto `asyncio.run`, and `backend/pyproject.toml`
  now loads anyio's plugin first (`addopts`), which `backend/tests/conftest.py` enforces at
  startup; [OPEN_FINDINGS.md](OPEN_FINDINGS.md) has the measurement.
- **The Playwright suite is HALF a gate — corrected 2026-08-20.** `checks.yml` runs
  `npm run test:unit`, the `*-unit.spec.ts` selection minus two files excluded by name: pure-function
  specs, no dev server, no browser download, seconds rather than minutes. **No count and no duration
  is written down here, deliberately, and putting one back is the repair to refuse** — Playwright
  prints "N passed" in the step's own log on every run, so a total kept in prose can only ever be
  wrong between edits. This bullet carried "536 tests in about 31 s" long enough for both halves to
  go stale, and a replacement figure was then written here — on the same day, and it is gone again,
  because the number had already moved: `checks.yml`'s `Unit specs` comment recorded **550** for this
  exact selection on 2026-08-20, and running it here on 2026-08-20 with nothing on :3000 gives **564
  passed**. Nobody was wrong; sibling lanes were adding `*-unit.spec.ts` files between the two. That
  is the whole argument for keeping no total in prose, and it is why the two numbers in this sentence
  are the last ones — they are evidence that the figure rots within a day, not a figure to quote.
  Until the 0.0.10 comment strip, `checks.yml`'s `Unit specs` step took the same line in a comment and
  kept one measurement, of the EXCLUSION — what the pattern collects without the two excluded files,
  and how they fail — to justify the exclusion list (`git show v0.0.9:.github/workflows/checks.yml`). **The specs that
  drive a screen are still gated by
  nothing**, and neither is `frontend/scripts/pw-smoke.mjs`. Those need a running app and a
  database, so they remain a genuinely larger job — but the cheap half is no longer an argument for
  postponing it, because the cheap half is done.
- **Android Lint is advisory, and nothing but that flag keeps it so** (as of 2026-10-09). It was made
  advisory because `./gradlew :app:lintDebug` reported *1 error, 44 warnings* and aborted on a
  pre-existing manifest nit (`PermissionImpliesUnsupportedChromeOsHardware`: `CAMERA` with no
  `<uses-feature android:name="android.hardware.camera" android:required="false"/>`). The toolchain
  move of 2026-10-09 brought AGP 9.4's lint and the Compose and lifecycle libraries' own checks, which
  found six more; all seven were fixed in the code, that manifest line among them, and run
  [37929056714](https://github.com/craftecosystem-ui/designer-portal/actions/runs/37929056714)
  measured *0 errors, 99 warnings, 47 hints*. The HTML/XML report is uploaded on every run. Deleting
  `continue-on-error` from the lint step now makes it a real gate — an owner's decision, since a lint
  rule a library adds in a minor release can then block a pull request that touched no Android code.
- ~~**There are no Android tests.**~~ **The Android unit suite is a REAL GATE — corrected
  2026-08-19, and this is the one bullet in §5 that had inverted.** `android/app/src` no longer
  contains only `main/`: there is a unit source set and an instrumented one, with the counts in
  [REPO_FACTS.md](REPO_FACTS.md), which also records that the generated table itself once asserted
  this absence and had never looked. The **Unit tests** step in `android-build.yml` branches on
  whether `app/src/test` holds sources — it now takes the "running them for real" branch, and it
  carries no `continue-on-error`, so a failing Kotlin test fails the workflow. The step's own
  comment, which used to describe the NO-SOURCE case, has been corrected to say so. **Since
  2026-10-09 the step also runs the vendored engine's four suites** (`:core-imaging:test`,
  `:core-vector:test`, `:core-pipeline:test`, `:core-export:test`), so `:core-pipeline`'s
  `ParityTest` — the reason `frontend/lib/trace/**` is in the workflow's `paths:` filter — finally
  runs in CI; before that date nothing in CI ran it. Instrumented tests are still not run here:
  they need an emulator, and `android-emulator.yml` (§1.5) runs them on demand rather than in
  front of every compile.
- ~~**No web typecheck/lint gate of its own.**~~ **BUILT — 2026-08-20.** The `Web typecheck, lint and
  unit specs` job runs `npx tsc --noEmit` and `npx eslint . --max-warnings=0` on every pull request,
  so the answer arrives before the merge rather than as a `next build` failure after the backend has
  already deployed. `--max-warnings=0` is deliberate: this config's warnings are the accessibility
  and hook rules, and a warning nobody fails on is a warning nobody reads. Same correction as the
  backend bullet, and the same date: since 2026-09-03 this job's result **does** hold both deploys
  back, because it is one of the three names in each `wait-for-checks` (§1.1). It still does not hold
  a merge back; only branch protection would.
- **Don't chain a fourth stage.** GitHub caps how deep `workflow_run` chains can go (documented at
  three levels); this pipeline already uses two hops. A fourth stage should be a job with `needs:`
  inside an existing workflow, not another `workflow_run` link.
- **`concurrency.cancel-in-progress` is off for both deploys.** Cancelling a backend run mid-deploy
  can leave `fieldrepo` stopped between the service stop and the migrate, with no restart step left
  to run. Overlapping pushes queue instead. The Android build, the emulator run and the Checks are
  the ones that cancel a run in progress — none of them mutates anything outside the runner — and a
  Checks run cancelled on `main` is read by the deploys' `wait-for-checks` as superseded once `main`
  has moved past its commit, and otherwise as cancelled rather than failed (§1.1).

---

## 6. Troubleshooting

**Stage 2 never starts.** `workflow_run` fires only for workflow files on the **default branch**,
and only for runs whose head branch is `main` (the trigger is filtered to `branches: [main]`). Check
that both files are merged. Also check stage 1 actually *ran* — with change detection it may show a
skipped `deploy` job, which is normal and still triggers stage 2.

**Stage 2 says "Backend deploy concluded 'failure' — refusing to publish the frontend".** Working as
designed. Fix the backend deploy, re-run it, and stage 2 will follow automatically. If you must ship
the frontend anyway, dispatch it manually (§4) and know that the site may call endpoints that are
not there yet.

**`Error: Not authorized` / `Forbidden` from the Vercel CLI.** `VERCEL_TOKEN` expired, was revoked,
or is scoped to a personal account instead of the team that owns the project. Re-issue it (§2).

**`Vercel project Root Directory is '', expected 'frontend'`.** Someone cleared Root Directory in
the dashboard. The workflow fails fast on this on purpose, because the alternative is a confusing
`No Next.js version detected` sixty lines into a build. Restore it: Project → Settings → General →
Root Directory = `frontend`. Every Vercel CLI command in the workflow runs from the **repository
root** precisely because that setting is what points the build at `frontend/`; do not "fix" a
root-directory error by adding `working-directory: frontend`, which makes the CLI look for
`frontend/frontend`.

**`Invalid vercel.json - should NOT have additional property '//'`.** JSON has no comments, and the
Vercel CLI validates the file strictly — but only on `deploy`, not on `build`. A `//` key therefore
survives the whole build and fails at the very last step, after several minutes. Keep
`frontend/vercel.json` to schema keys only and put the prose here.

**Why `frontend/vercel.json` sets `ignoreCommand: "exit 0"`.** It stops Vercel's own Git
integration from building this project. Two publishers for one site is the bug: a Git build starts
the moment `main` moves, which is *before* the backend has deployed and migrated, so the live site
spends that window calling endpoints that answer 404. GitHub Actions is the single publisher and it
waits for the backend. The Ignored Build Step is a Git-integration feature only — `vercel build` and
`vercel deploy --prebuilt` from CI never run it, so this cannot block the pipeline. Git-triggered
deployments are *meant* to be disabled at the project level as well
(`gitProviderOptions.createDeployments`), making this belt and braces. Measured 2026-10-09 they were
not (§3, step 2), so on that date this setting was the only layer behind the removed Git link.

**`npm ci can only install packages when … in sync`.** `frontend/package-lock.json` is stale. Run
`npm install` in `frontend/` with npm 12 and commit the lockfile (DEPLOYMENT_VERCEL.md §7.5).

**`npm warn install-scripts … had install scripts blocked because they are not covered by
allowScripts`.** npm 12, which every job installs with since 2026-10-09, runs a dependency's
`preinstall`, `install` or `postinstall` only when `allowScripts` in `frontend/package.json` approves
it, and skips the rest without failing the install. A new line here is a dependency that has started
shipping one, or an approved one that moved to a version the pinned entry does not name. Read what the
script does, then `npm install-scripts approve <pkg>` (it writes a `pkg@version` entry) or
`npm install-scripts deny <pkg>` from `frontend/`, and commit `package.json`. Never approve `--all`
unread. One such line is expected and stays: `deploy-frontend.yml`'s global `vercel` install reports
esbuild's script blocked, because a global install has no `package.json` to approve it in and the
CLI works without it (measured, and argued on that step).

**`npm warn ERESOLVE overriding peer dependency` for three ESLint plugins.** Expected since
2026-10-09, when ESLint went to 10. `eslint-config-next` 16.4.0 depends on `eslint-plugin-import`,
`eslint-plugin-jsx-a11y` and `eslint-plugin-react`, and their newest releases (2.32.0, 6.10.2 and
7.37.5, true as of 2026-10-09; check `npm view <plugin> peerDependencies`) still declare ESLint
ranges that end at 9. npm installs them anyway and prints three of these blocks; the install does not
fail, and `npx eslint . --max-warnings=0` runs all three under ESLint 10. The blocks go when the
plugins widen their ranges. One that names any other package is new: read it.

**`npm ci` in `frontend/` ends with `5 high severity vulnerabilities`.** Expected, true as of
2026-10-09 (check with `npm audit` from `frontend/`). All five are one chain that only ESLint loads:
`braces` 3.0.3 (GHSA-vfj7-8cjw-p6xm, a stack-exhaustion denial of service with no patched release;
3.0.3 is its newest), through `micromatch` 4.0.8 and `fast-glob` 3.3.1, which `@next/eslint-plugin-next`
16.4.0 pins exactly (fast-glob's newest is 3.3.3, and it still depends on the same `braces`), up to
`eslint-config-next`. Nothing in that chain is in the site or the image's runtime stage; it runs when
ESLint expands file globs. **Do not run the `npm audit fix --force` it suggests**: its only "fix" is
`eslint-config-next@14.2.35`, two majors back from the `16.x` that has to match `next`. The findings
go when `braces` publishes a fixed release or Next drops the `fast-glob` pin. Any other package in that
report is new: read it.

**Two production deployments per push.** Vercel's Git integration has been re-linked. It was removed
outright (§2); if two deployments appear again, that is what happened. Unlink it, or at minimum
restore the Ignored Build Step — see §3.2.

**The deploy is green and the live site cannot log anyone in.** This should now be impossible: the
three assertions in §1 fail the run instead. If it happens anyway, the assertions have a hole and
that hole is the bug — do not just fix the variable. Start at
[DEPLOYMENT_VERCEL.md §2.2](DEPLOYMENT_VERCEL.md).

**Stage 2 is red on "Assert the bundle the CDN is serving is the one that was verified".** That
build is already live. Roll the alias back first, with `vercel alias set` (§1.2, "Rolling back the
web app"), not Instant Rollback. Then make the next push the fix or a revert.

**A deploy run is red on "Wait for Checks on this commit".** Read the error. *Checks failed* means a
gating job is red on that commit: fix it, and the next push ships it. *Checks … was CANCELLED, not
failed* means the Checks run was cancelled while the commit was still `main`'s tip and nothing re-ran
it within twenty minutes: re-run that Checks run (or dispatch Checks on `main`), then re-run the
deploy. A gating job that hits its own `timeout-minutes` also ends as cancelled, so check the job
before blaming a person. *Timed out* means no verdict at all in twenty minutes (§1.1).

**A deploy run is green with a "Superseded by a newer commit on main" notice and nothing shipped.**
Working as designed since 2026-10-09: the Checks run for that commit was cancelled because a newer
push to `main` started its own, and the newer commit's own deploy run ships both (§1.1). Look at that
run, not this one.

**Stage 2 warns about the project's Node.js Version.** Since 2026-10-09 `engines.node` in
`frontend/package.json` decides the major CI, the build and production all run on, and Vercel takes it
over the dashboard setting, so the warning means the dashboard disagrees with the repository. *"Vercel
offers a newer Node major than this build"*: raise `engines.node` (with `@types/node` and
`frontend/Dockerfile`'s `NODE_VERSION`). *"The project's Node.js Version is behind this build"*: raise
the dashboard setting ([DEPLOYMENT_VERCEL.md](DEPLOYMENT_VERCEL.md) §1). *"frontend/package.json names
no Node major"*: put `engines.node` back. Every remedy raises; never lower either side to meet the
other. It is a warning because production runs the build's major either way.

**Stage 2 warns "The frontend project holds database credentials".** A storage integration is
connected to the Vercel project. Disconnect it from the project rather than deleting the variables
one by one, and leave the integration and the store alone ([DEPLOYMENT_VERCEL.md](DEPLOYMENT_VERCEL.md)
§2.3).

**Android build fails on the SDK.** The three Android workflows (and `codeql.yml`'s Kotlin job)
install `platforms;android-37.2` and `build-tools;37.0.0` explicitly because runner images drift. If `compileSdk` or
`buildToolsVersion` in `android/app/build.gradle.kts` moves, update those steps and
`publish-android.yml`'s `BUILD_TOOLS_VERSION` with it. The JDK pin (25) is a separate choice: it is
the JDK that runs Gradle, while the Java 17 bytecode level is set by `compileOptions` and
`jvmTarget` in the build files and does not follow it.

**A deploy fails on the health poll.** The release script starts the new release on the idle loopback
port (8000 or 8001), polls its `/health` for up to ten minutes and dumps `journalctl -u
fieldrepo-api@<port> -n 80` on failure; the old release keeps serving throughout
([backend/DEPLOY_AWS.md](../backend/DEPLOY_AWS.md) §3.2). Read that output first; the usual causes are a
bad `BACKEND_ENV` value and database connection exhaustion — both covered in
[QA_AUDIT.md](QA_AUDIT.md).

Note the path: **`/health`, not `/api/health`.** The health routes are declared on the app rather
than on the API router, so they sit outside the `/api` prefix and `/api/health` 404s. Any monitor
pointed at the `/api` form is measuring a 404, not the service.

---

## 7. 2026-08-22 — what a human must check by hand

Three defects were repaired in the repository on this date. **None of the three can be closed from
the repository**, because each of them, if it ever ran, moved a value into a console this checkout
cannot read. Nothing below was done automatically and nothing below should be: revoking a live
token and rewriting another team's secrets are decisions with an owner.

### 7.1 `scripts/vercel-ci-setup.mjs` sealed this portal's Vercel token into a different repository

`scripts/vercel-ci-setup.mjs` — exposed as `npm run vercel-ci-setup` — carried a hard-coded
`const REPO = "craftecosystem-ui/documentation-portal"`, while `git remote get-url origin` in
this checkout is `craftecosystem-ui/designer-portal`. Its step 3 writes `VERCEL_TOKEN`,
`VERCEL_ORG_ID` and `VERCEL_PROJECT_ID` into `POST /repos/{REPO}/actions/secrets/…`. So every run
put a **live, team-scoped Vercel token** into the Actions secrets of a repository that is not this
one — where any workflow in that repository can read it, and anyone who can push a branch there can
add a workflow that does — and left this repository with no token, which is the state §2's
"stage 2 skips instead of failing" paragraph described (struck: since 2026-08-23 that state fails
the run).

The script now derives the slug from `GITHUB_REPOSITORY` or the `origin` remote, exits non-zero if
neither resolves, prints the repository and Vercel project it is about to touch, and refuses to run
unattended without `--yes`.

**2026-10-09: it ran again.** Until then it read `frontend/.vercel/project.json` unconditionally,
and with that file gone from every checkout it died with ENOENT before printing anything. It now
takes the project from that file or from `VERCEL_ORG_ID` and `VERCEL_PROJECT_ID`, for example
`node --env-file=.env.vercel scripts/vercel-ci-setup.mjs`. It refuses when the two sources name
different projects, or when only one of the two variables is set. It reads the project's name from
the API before printing anything, and refuses the field repository's project by name, as the deploy
workflow does.

**If that script has ever been run, treat the token as exposed.** By hand, in this order:

1. **Revoke it** — Vercel → Account Settings → Tokens → the token used → Delete. Do this first;
   everything else can wait, this cannot.
2. **Issue a replacement**, scoped to the team that owns `designer-repository`, and set it as
   `VERCEL_TOKEN` in **this** repository's Actions secrets. Confirm `VERCEL_PROJECT_ID` is
   `prj_uRYcc64FRwcrkvMDZg9Gp7ZEtCoc` while you are there (§2).
3. **Audit the other repository.** `craftecosystem-ui/documentation-portal` → Settings → Secrets
   and variables → Actions. Delete any `VERCEL_TOKEN`, `VERCEL_ORG_ID` or `VERCEL_PROJECT_ID` that
   this script wrote — but check with that repository's owner first: a secret of the same name may
   legitimately be theirs, and deleting it breaks their pipeline.
4. **Read that repository's Actions log** for runs after the first time this script was used. A
   token in a secret is a token that may already have been used.
5. **Check Vercel's audit log** for deployments and project changes made with the old token.

> **The other product's name survives in one more place, deliberately.** The root
> `package.json`'s `"name"` is still `documentation-portal-root`, and it is NOT a fourth
> undiscovered instance of the bug above — it was found, weighed and left. The package is
> `"private": true`, nothing declares workspaces, nothing resolves it by name, and it is not a
> deploy target; the three fields that a human or a tool actually follows — `repository.url`,
> `bugs.url`, `homepage` — were all corrected to `designer-portal` in the same pass. What keeps it
> from being changed on sight is that `package-lock.json` records the same root name twice and
> `keep-supabase-active.yml` runs `npm ci` from the repository root, so the rename is a two-file
> change and half of it fails CI. Rename both together, in one commit, or not at all.

### 7.2 The documented deploy secrets named the field repository's box and key

§2's table gave `EC2_HOST = 15.207.145.174` together with `infra/terraform/fieldrepo-deploy.pem` —
the other product's Elastic IP and the key that opens it. Wrong *together* is the dangerous
combination, because the deploy then authenticates and completes: rsync `--delete` over
`/home/ubuntu/app/backend/` on a live box, its `.env` replaced, its CORS stripped, and
`prisma migrate deploy` against its database. The rows are corrected and the banner at the top of
this document states the split.

**By hand:** open this repository's `EC2_HOST` and `EC2_SSH_KEY` secrets and confirm they are
`13.206.216.18` and `designrepo-deploy.pem`. If a backend deploy from this repository has ever gone
green, check the field repository's box (`15.207.145.174`) before assuming it was untouched: look at
`/home/ubuntu/app/backend/.env`, its `BACKEND_CORS_ORIGINS` line, and its Prisma migration history.

### 7.3 The frontend deploy smoke-checked another product's site

Three places in `.github/workflows/deploy-frontend.yml` named `field-repository.vercel.app` — the
environment link and both post-deploy assertions — and its header documented
`VERCEL_PROJECT_ID = prj_EzXN8hhGKpMciFBrZRdxpcgUUzN0`, the field repository's project. The alias is
now resolved at runtime from `.vercel/project.json`; the header names this portal's project id.

**By hand:** confirm `VERCEL_PROJECT_ID` in this repository's secrets, and check the Vercel
`field-repository` project's deployment list for builds that came from this pipeline.

---

## How this document is kept true

Everything here describes five YAML files, so almost all of it is mechanically checkable — and the
parts that are not are exactly the parts that were wrong before.

| Claim class | Kept true by |
|---|---|
| The workflows, their triggers and their step order | `.github/workflows/*.yml`. `grep -n "^name:\|^on:\|    - name:" .github/workflows/deploy-frontend.yml` renders the shape of a workflow in one command. **This row said "the three workflows"; then five; at 2026-09-03 there are TEN**, named rather than counted because the count is precisely what goes stale — twice now: `android-build.yml`, `android-emulator.yml`, `backup-db.yml`, `checks.yml`, `deploy-backend.yml`, `deploy-frontend.yml`, `e2e-live.yml`, `keep-supabase-active.yml`, `monitor.yml`, `publish-android.yml`. Re-derive them with `ls .github/workflows/` rather than from this sentence; the same stale count was just repaired in `checks.yml`'s own header, which now NAMES the workflows beside it for exactly this reason ("a count is the one fact in this header that a new file falsifies silently and nobody re-reads"). |
| **"Runs" versus "gates"** | **Not checkable from a checkout, which is why §1 and §5 say it in words rather than leaving it implied.** A workflow file proves a job RUNS; nothing in `.github/` proves it BLOCKS anything, because required status checks live in the repository's branch-protection settings (`gh api repos/:owner/:repo/branches/main/protection`, or the Settings page). A reader who takes a green Checks tick as protection for `main` is wrong today. **The gap this row used to record is CLOSED and the row is kept for the rule, not the complaint:** `checks.yml` landed on 2026-08-20 with a long header about what it stops and no sentence about what it does not, and it now carries one — the `THIS WORKFLOW RUNS. IT DOES NOT, BY ITSELF, GATE ANYTHING` block, which names the two specific things it does not do (block a merge without the three job names set as required checks, and block a deploy, since `deploy-backend.yml` fires on its own `push: main` trigger and the two RACE). **The second of those two is no longer true, as of 2026-09-03**, and the correction is worth stating precisely rather than crossing the sentence out: both deploy workflows now carry a `wait-for-checks` job that polls the Checks run at the same SHA and refuses to hand over to `deploy` unless the three gating jobs are green (§1.1). **The remaining gap, stated so it is not mistaken for closed:** the backend's wait is scoped to pushes that touched `backend/`, so a frontend-only push is gated by the *frontend's* copy of the wait and by nothing in the backend run — and neither wait touches MERGING at all. A red Checks still merges to `main` until branch protection names the three jobs. Whenever a bullet in §5 moves from "not a gate" to built, say which of the two it became — and say it in the workflow as well as here, because a reader who opens the YAML rarely opens this file. |
| The `wait-for-checks` copies (§1.1) | One in each deploy workflow here, and one in each of `documentation-portal`'s. Their run selection, verdict program and `cancelled` branch are byte-identical as of 2026-10-09 and must stay so. `grep -n superseded` over `.github/workflows/deploy-backend.yml` and `.github/workflows/deploy-frontend.yml` finds, in each file, the job's output, the branch that writes it and the `deploy` job's refusal; `grep -n 'select(.conclusion != "cancelled")'` over the same two finds the selection. Fix a defect in one copy, fix it in all four. |
| The secrets **table** (names and purposes) | `grep -ho 'secrets\.[A-Z_]*' .github/workflows/*.yml \| sort -u` lists every secret the workflows read. Anything in that output missing from §2 is undocumented. |
| Which secrets **exist** | **Not checkable from a checkout, and deliberately not stated.** `gh secret list`, or the Actions settings page. A previous version asserted an inventory here and it went stale within days. |
| The §5 non-gates | The absence of a job. A row leaves that list when a workflow gains the step — so re-read §5 against the workflow files, not against memory. **This row is not enough on its own and 2026-08-19 proved it:** the Android bullet went stale not because a workflow changed but because the *tree* did — the step was already there, branching on whether `app/src/test` had sources, and the sources arrived. A non-gate bullet that describes the CODE as well as the workflow has two ways to rot, and only one of them is visible in `.github/`. |
| The measured pytest figure in §5 | **There is no longer a figure to re-date, on purpose.** It said "294 cases passing in 8.7 s" for three weeks after the suite had roughly septupled and grown ~28 `TestClient` modules, and a stale number quoted as the cost of a proposed CI job is worse than no number. §5 points at [REPO_FACTS.md](REPO_FACTS.md), which is generated. If you put a timing back, date it and say which `DATABASE_URL` it ran with — the same command takes seconds with the database modules skipping and minutes with them running. |
| Vercel project settings (Root Directory, Git link, `createDeployments`, Node.js Version, project domains, store connections) | **UNVERIFIED from here** — dashboard state. §3 and §6 say what they must be. At deploy time the workflow **asserts** Root Directory and **warns** on a Node.js Version whose major differs from the build's and on any database credential in the pulled environment; the rest is checked by nothing. The 2026-10-09 measurements quoted in §0, §1.2, §2, §3 and §6 are dated so they can be re-taken: they record what was true, not what is. |
| **§0's identity register** | `docs/tools/check-docs.mjs` (`checkSiblingIdentity`), which reads THIS table and then sweeps every tracked file for the field repository's values: each occurrence must say whose it is within a few lines, or the run reports it. Where a checkout holds the artefacts §0 names, the *this portal* column is corroborated against them — `outputs.api_public_ip` and `outputs.s3_bucket` of the `designrepo` Terraform workspace, `frontend/.vercel/project.json`, and `git remote get-url origin`. So the way to add a fact is to add a ROW: an identity established anywhere else is one the sweep cannot see, and a row that states its value in prose instead of a backticked literal is a row that has quietly left the sweep — both are failures, and the number of sibling values this table yields is pinned in `EXPECTED_SIBLING_VALUES`. **An unlabelled sibling value is a failure wherever it is written**, .kt and .tf and .env.example included, since those are the files that point a deploy at a machine. The nine mentions already in the tree are listed one per line in `SIBLING_ALLOWLIST` and printed as `known` on every run; shrinking that list is the work. Changed 2026-08-22 — until then only `docs/*.md` could fail, so a reintroduced deploy target in a source file produced a green run. |
| The CloudFront row staying empty | Two checks, in both directions. `checkAndroidApiHost` requires ENVIRONMENT.md to carry the open question for exactly as long as the handset default and its infrastructure table disagree; `checkSiblingIdentity` requires §0's CloudFront row to say UNRESOLVED for exactly as long as that question stands, and to stop saying it the moment it is answered. Neither picks a side, and neither will let the question be quietly dropped or quietly outlive its answer. |

**Review triggers:** any change under `.github/workflows/`, `frontend/vercel.json`, or
`infra/terraform/user_data.sh` (which defines the services stage 1 restarts).

**The failure mode to watch for in this document specifically:** it accumulates entries about
console state — a Vercel toggle, a secret, an Ignored Build Step — that nobody can verify from the
repository and everybody assumes is still true. Each such claim is marked **UNVERIFIED**. When one
turns out to be wrong, do not just correct the value: ask whether the claim belongs here at all, or
whether the pipeline should be asserting it at runtime the way §1's three environment assertions now
do.
