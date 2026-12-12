# Environment variables — handover reference

**Who this is for:** a developer picking this project up for the first time. It answers, for every
service, "which variables exist, which ones must I set, what happens if I don't, and which ones are
secrets I must never commit or paste into a ticket".

Read it top to bottom once; after that use it as a lookup table. Deployment click-paths live in
[DEPLOYMENT_VERCEL.md](DEPLOYMENT_VERCEL.md) (web) and
[../backend/DEPLOY_AWS.md](../backend/DEPLOY_AWS.md) (API, storage, CI).

---

## Where each file lives

| File | Loaded by | Committed? | Contains secrets? |
|---|---|---|---|
| `backend/.env` | FastAPI (`pydantic-settings`, `app/core/config.py`) and `backend/scripts/*.py` | **No** (gitignored) | **Yes** — DB URL, JWT secret, AWS keys, AI keys |
| `backend/.env.example` | nothing — template | Yes | No, placeholders only |
| `frontend/.env.local` | `next dev` / `next build` | **No** (gitignored via `*.local`) | No — everything in it ships to the browser |
| `frontend/.env.local.example` | nothing — template for local dev | Yes | No |
| `frontend/.env.example` | nothing — template documenting the production shape | Yes | No |
| `.env.example` (repo root) | nothing — aggregate reference of every variable in the monorepo | Yes | No |
| `android/local.properties` | Gradle | **No** (gitignored) | No |
| Vercel dashboard | the frontend build (via `vercel pull` on the CI runner) | n/a | No — see the "public means public" rule below, and rule 3 on the variable **type** |
| GitHub Actions secrets | `.github/workflows/*` | n/a | **Yes** — at least `BACKEND_ENV`, `EC2_SSH_KEY`, `EC2_HOST`. **This row used to read "no database URL is set", and that is false as of 2026-09-03.** Two now exist for two different jobs: `SUPABASE_DATABASE_URL` (set 2026-09-02, read by the keep-alive) and `DATABASE_URL` (set 2026-09-03, read by `.github/workflows/backup-db.yml` — the nightly `pg_dump`). The undated `gh secret list` quoted in `.github/workflows/keep-supabase-active.yml`'s header read "those three and nothing else"; **that inventory is undated and is now definitively stale**, in two directions at once — it predates the three `VERCEL_*` secrets the Actions table below quotes values for, and it predates both database URLs. Correcting it rather than deleting it, because the rule it teaches is the point: never quote an undated inventory as present-tense evidence. See the note under that table. |
| `backend/.env.production` | nothing in this repository loads it; it is the developer's local copy of what production runs | **No** (gitignored by `.gitignore:23`, `.env.*`) | **Yes** — and it is this repository's authority for which provider hosts the production database. See "The database" below; establish facts about it by **host substring only** |

Setup, in order, for a fresh machine:

```powershell
docker compose up -d                                    # Postgres 17 :55432, object store (Silo) :9000
cd backend;  Copy-Item .env.example .env                # then edit
cd ..\frontend; Copy-Item .env.local.example .env.local # then edit
```

### Three rules that cause most of the confusion

1. **`NEXT_PUBLIC_*` is not private.** Next.js inlines those values into the JavaScript bundle at
   build time. Anyone can read them in devtools, and changing one requires a **rebuild/redeploy** to
   take effect. Never put a real secret behind that prefix.
2. **The backend caches its settings.** `get_settings()` is `@lru_cache`d, so a running uvicorn
   process never notices an edited `.env`. Always restart (`bash /home/ubuntu/app/current/backend/deploy/blue_green.sh restart` on
   the box, or Ctrl-C the dev server) after a change.
3. **Several identifiers here still read `fieldrepo` / `design-workshop`, and that is correct — but
   READ THE NEXT RULE BEFORE ACTING ON IT.** The product was renamed to Design Prototype Workshop;
   the *things* were not. The systemd units (`fieldrepo`, `fieldrepo-queue`) are installed and enabled
   on the API box and are what `deploy-backend.yml` restarts by name; the Vercel project owns the
   production domain. Treat them as opaque identifiers: aligning them with the product name is a
   migration with a cutover, never an edit to a document or a default. See
   `infra/terraform/variables.tf` and `infra/terraform/user_data.sh` for the specific failure each
   rename would cause.

4. **THIS PORTAL HAS ITS OWN INFRASTRUCTURE, AND THE SHARED NAMES ABOVE ARE WHY THAT IS EASY TO MISS.**
   The designer portal was derived from the field repository, so both repositories carry a
   byte-identical `deploy-backend.yml` and a `user_data.sh` that HARDCODES the unit names rather than
   templating them from `var.project`. The consequence is a genuine trap: two different EC2 boxes each
   run services literally called `fieldrepo`, and nothing in a unit name, an nginx site name or a
   workflow file distinguishes them. The only thing that decides which machine a push touches is the
   `EC2_HOST` secret in whichever repository is being pushed.

   Separate infrastructure was provisioned for this portal on 2026-08-16 (terraform
   `-var="project=designrepo"`), and it is separate at every layer that holds data:

   | | Designer portal (this repo) | Field repository |
   |---|---|---|
   | API box | `13.206.216.18` | a different Elastic IP |
   | S3 media bucket | `designrepo-media-626159998512` | `fieldrepo-media-626159998512` |
   | CloudFront | `d3ekigkotd1xa2.cloudfront.net` (origin id `designrepo-ec2-origin`) — confirmed 2026-08-23, see below | its own distribution |
   | SSH key pair | `designrepo-deploy` | its own |
   | Vercel | `designer-repository.vercel.app` | its own project |
   | Google OAuth | its own web + Android clients (see `2696bfb`) | its own |
   | systemd units | **`fieldrepo-api@<port>`, `fieldrepo-queue`** | **`fieldrepo-api@<port>`, `fieldrepo-queue`** (each portal's blue/green change; `fieldrepo` before it) |

   **The last row is the one to remember.** The unit names are identical on both boxes because
   `user_data.sh` and `backend/deploy/blue_green.sh` write `/etc/systemd/system/fieldrepo-api@.service`
   as a literal string; they are shared by hardcoding, not because the two deployments are coupled.
   So `fieldrepo-api@<port>` in `blue_green.sh` is correct here, and correcting it to `designrepo`
   would break this portal's deploy against a unit that does not exist.

   **What must never be done: copying `EC2_HOST`, `EC2_SSH_KEY` or `BACKEND_ENV` between the two
   repositories.** Before 2026-08-16 this portal had no deploy secrets at all and its backend deploy
   had been failing since 8 August on an empty SSH key. Wiring it up by copying the field
   repository's values across would have rsynced this portal's backend over
   `/home/ubuntu/app/backend/` on the field repository's live box, overwritten its `.env`, stopped its
   `fieldrepo` service and run migrations against its database — with a workflow file that looks
   entirely correct while doing it, because every name in it matches. That is not recoverable by a
   revert.

   **RESOLVED 2026-08-23: `d3ekigkotd1xa2.cloudfront.net` is this portal's, and the clients were
   pointed at the field repository's API.** The row above was right, and every other statement of an
   API host in this repository was wrong — including the two literals the clients compile against.
   This block used to hold the open question; what replaced it is the answer and how it was reached,
   because the reasoning is what stops it being re-litigated.

   The question was recorded as needing "a console, not a checkout". It did not. Three measurements
   against the two live distributions settle it, and any of them can be repeated by anybody:

   | probe (the `field-repository` origin below is the FIELD REPOSITORY's alias, quoted on purpose) | `d2b34i3e92al6i` | `d3ekigkotd1xa2` |
   |---|---|---|
   | `GET /api/design-workshops` | **404** — the route does not exist | **401** — exists, refuses anonymously |
   | `GET /api/artisans` | 401 — exists | 401 — exists |
   | `OPTIONS /api/auth/login` with `Origin: https://field-repository.vercel.app` | **200, allowed** | 400 refused |
   | `OPTIONS /api/auth/login` with `Origin: https://designer-repository.vercel.app` | 400 refused | **200, allowed** |

   **The first row alone is conclusive.** Design workshops are this product; the field repository has
   artisans and no workshops. A distribution whose API answers 404 for `/api/design-workshops` — the
   same status it gives a route that was never defined — is not serving this application.

   **The second proof is stronger still, and it is the one the old block said could not exist.**
   `deploy-backend.yml` was run against `EC2_HOST`, and the CORS allow-list behind
   `d3ekigkotd1xa2` changed in the same minute to admit `designer-repository.vercel.app` — an origin
   that appears nowhere except in the commit that had just been pushed. That is a checkout-reachable
   proof of which box this repository's pipeline deploys to: cause it, then observe it. The old block
   concluded "nothing in the repository settles it" from the absence of a CloudFront resource in
   Terraform, which was true and not the same thing as unanswerable.

   The single-witness argument against the row was sound reasoning from what was available and still
   pointed the wrong way. Worth remembering for the next one of these: a count of how many files
   repeat a value measures how thoroughly it was copied, not whether it is true, and here the value
   was copied out of the repository this one was forked from.

   **What this cost, before it was found.** The web frontend's `NEXT_PUBLIC_API_URL` and the
   handset's compiled-in default both addressed the sibling product's API. The browser was saved by
   the very thing that looked like a separate bug — `d2b34i3e92al6i` refuses this portal's origin, so
   every cross-origin call died on its preflight and no data crossed. The handset had no such
   protection: a native HTTP client does not do CORS, so any surviving call was answered by the other
   product's backend.

   **Still outstanding, and it cannot be fixed by a commit:** every APK already on a phone has the
   wrong host compiled in, so a rebuild and re-issue is required. `local.properties`' `apiBaseUrl`
   overrides it for anyone building locally.

5. **In Vercel, every `NEXT_PUBLIC_*` variable must be type `Encrypted`, never `Sensitive`.**
   Sensitive is write-only: Vercel will not return that value to anyone afterwards, including to the
   `vercel pull` our CI runs before it builds. Because the build happens on a GitHub runner rather
   than on Vercel, a sensitive variable simply is not present when Next.js compiles, and Next.js
   inlines `undefined` instead of failing — a green pipeline over a site that cannot log anyone in.
   And it buys nothing even in principle, since rule 1 says the value is published to every visitor
   regardless. Audit it with `vercel env ls production`; the full story is
   [DEPLOYMENT_VERCEL.md §2.2](DEPLOYMENT_VERCEL.md).

---

## The database: what is required, and where it runs today

**These are two different facts, and mixing them is what made a provider migration rewrite thirty
files.** Everything above the line is a property of the application and travels with it. Everything
below the line is a property of one deployment and changes without a code change.

### Requirement — PostgreSQL, and nothing more specific than that

`backend/prisma/schema.prisma` declares `provider = "postgresql"`. Nothing narrower is required:

| | |
|---|---|
| Engine | **PostgreSQL**. Any provider, any host, managed or self-run. |
| Version | 17 — production's major (the managed database) and, since 2026-10-09, what `docker-compose.yml` runs locally (`postgres:17-alpine`) and CI's integration job applies every migration to (`postgres:17`). It was 16 locally and in CI until then. Nothing in the schema needs a version-specific feature. 18 is not supported yet: the pinned prisma-client-py 0.15.0 carries Prisma 5.17 engines that predate it (docs/OPEN_FINDINGS.md). |
| Extensions | **None.** `grep -r "CREATE EXTENSION" backend/prisma/migrations/` returns one hit and it is inside a comment explaining why `pg_trgm` was *not* adopted. A stock server is enough. |
| Connection | One `DATABASE_URL` in libpq/Prisma form. TLS for any non-loopback host — see `DATABASE_REQUIRE_SSL` below. |
| Pooling | The application does not require an external pooler. Prisma opens `DATABASE_CONNECTION_LIMIT` connections per worker; whether those land on a pooler or on the server is the deployment's business. |

So "which provider" is never the answer to "will this run". If a candidate speaks PostgreSQL and
accepts a connection string, it is a candidate. **Requirement text anywhere in this repository —
docs, comments, READMEs — should say PostgreSQL and stop there.**

### Deployment — where it happens to run, stated once

**Production runs on Supabase.** *Recorded 2026-09-02.*

| | |
|---|---|
| Authority | `backend/.env.production` — it names a `supabase.co` host and no other database provider's. That file is the only thing that decides this, and it is gitignored, so **this table is a report of it, never a second source of truth.** |
| How to re-check without reading a secret | `grep -c supabase.co backend/.env.production` → a line count, never a line. That is the whole method: **presence of a host substring**, which is all the evidence this fact needs and the only evidence that can be gathered without handling a credential. Do not open the file, do not paste from it, do not connect with it. (The substring also matches the provider's `*.pooler.supabase.com` pooler hosts, which is what a pooled DSN names.) |
| What else is in there | The same file also names an `amazonaws` host. That is **not a second database**: §8c tests for the `rds.amazonaws.com` substring among its known provider hosts and does not match, so whatever that AWS host is, it is not AWS's managed-PostgreSQL endpoint — it is the S3 media storage documented in the AWS section below. Established the same way as everything else here: by substring, without reading a line. |
| Asserted by | `docs/tools/check-docs.mjs` §8c, which reads that same host substring and nothing else, and fails this run if the sentence above stops matching it. |
| The endpoint, and the two settings that ride on it | The DSN names the provider's IPv4 **session-mode pooler** (`:5432`), with `DATABASE_USE_TRANSACTION_POOLER=false` and an explicit `DATABASE_CONNECTION_LIMIT=5`. Chosen, not defaulted: `prisma migrate deploy` reads the same one URL raw and needs session mode, and the EC2 box has no IPv6 route to the provider's direct endpoint. The budget is two processes × 5 ≤ the session pool's 15 slots, with `deploy-backend.yml`'s stop-app-then-migrate dance covering deploy-time contention. |
| Data API | The provider also serves schema `public` over HTTP by default. These tables carry no RLS (the app connects only through Prisma), so on 2026-09-02 the web-facing roles were revoked outright — schema usage, all table/sequence/function privileges, and the default privileges that would re-grant them to future tables. A table created by any role other than `postgres` must repeat that revocation. |
| Previously | Neon, from 2026-08-22 until 2026-09-02 — frozen read-only at the move as a fallback snapshot, to be decommissioned once the new deployment has soaked. A Vercel Storage store from the same provider (`neon-aero-drum`) was found still connected to the web app's Vercel project on 2026-10-09, injecting database variables nothing reads; disconnecting it from that project is recorded in [DEPLOYMENT_VERCEL.md](DEPLOYMENT_VERCEL.md) §2.3. Whether that store is this fallback was not established, so deleting it waits for that answer and a `pg_dump`. Before that, a different project at today's provider: `backend/.env.supabase.bak` is that era's leftover and is why historical notes throughout these docs name it — see [RESEARCH_NOTES.md](RESEARCH_NOTES.md) and [QA_AUDIT.md](QA_AUDIT.md), where the incidents that shaped today's connection settings were measured. |

**The one place a provider name legitimately appears is the row above.** Everywhere else, if a
sentence names a provider, it is either (a) describing a past incident, in which case it must carry
the date and be written in the past tense, or (b) wrong.

**What the runtime code knows about the provider: nothing, as of 2026-08-22.** Both files that touch
the DSN said so in their own headers until the 0.0.10 comment strip — `backend/app/core/config.py`'s
read "THIS FILE NAMES NO DATABASE PROVIDER, AND MUST NOT LEARN ONE", and `backend/app/core/db.py`'s read
"THIS MODULE KNOWS THAT THE DATABASE IS POSTGRESQL AND NOTHING ELSE ABOUT IT". The rule now lives in
[INVARIANTS.md](INVARIANTS.md) §3. Each of them **used to** know one:
`build_runtime_database_url` matched the host suffix `.pooler.supabase.com` and rewrote `:5432` to
`:6543`, and the pool ceiling rode on that same match — so when the deployment moved, the ceiling
silently stopped applying. Every decision either file makes now turns on **shape** (is the host
loopback or private? — `_is_local_db_host`) or on an explicit setting. That rule survives the
2026-09-02 move: the DSN names that same vendor's pooler again, and the code still treats it as an
opaque remote host — the port, the pooling declaration and the limit are all written into the
deployment's environment, never inferred.

**That is a change in what the settings mean, not just in the code.** `DATABASE_USE_TRANSACTION_POOLER`
is no longer a no-op against an unrecognised host: it applies to **every** remote DSN, so it has to be
set to match the endpoint you actually pointed `DATABASE_URL` at. See its row below, which is the
operator-facing half of this paragraph.

---

## Backend — FastAPI (`backend/.env`)

Source of truth: `backend/app/core/config.py`. "Default" is the value the code uses when the
variable is absent; a blank default means the app **refuses to start** without it.

### Database

| Variable | Required | Default | Secret | Notes |
|---|---|---|---|---|
| `DATABASE_URL` | **Yes** | — | **Yes** | Prisma/PostgreSQL connection string, in libpq form. **Two different consumers read this one name, and on a provider with two endpoints they want different values.** `prisma migrate deploy` reads it *raw* out of `schema.prisma`'s `env("DATABASE_URL")` — never through `Settings` — and needs a connection that supports **SESSION** mode, because it takes advisory locks and runs DDL that transaction pooling cannot hold across statements. The running app reads it through `Settings` and wants the **pooled** endpoint, declared as such with `DATABASE_USE_TRANSACTION_POOLER` below. Which value each process gets is a deployment arrangement, not a code decision: see `backend/app/core/db.py`'s header, and `infra/k8s/base/job-migrate.yaml`, which gives the migration Job the secret's value with no app ConfigMap attached. On a provider with a single endpoint, or a direct server, there is one value and the flag below goes `false`. **Production today runs the one-value arrangement**: the DSN names a session-mode pooler, so migrate and the app share it and the flag is `false` — see "The database" above. |
| `DATABASE_USE_TRANSACTION_POOLER` | No | `true` | No | **A declaration about the endpoint `DATABASE_URL` names — not a router, and it matches no hostname.** True means "this DSN is a transaction-mode pooler", and `build_runtime_database_url` (`backend/app/core/db.py`) adds `pgbouncer=true` so the query engine stops relying on session-pinned named prepared statements that transaction pooling cannot keep. It takes effect on **any remote host**; a loopback/private DSN is returned untouched, and a `pgbouncer` already written into the URL always wins. **Set it `false` when `DATABASE_URL` is a direct, non-pooling endpoint** — including a provider that publishes only one endpoint. Default true because the two mistakes are not symmetric: true-against-direct costs prepared-statement caching, false-against-pooled fails queries under load. It **used to** be a host-suffix rewrite for one vendor's pooler (`.pooler.supabase.com`, `:5432 → :6543`); that was removed on 2026-08-22 and both files' headers record why. **Production sets `false`** (2026-09-02): the DSN names a session-mode endpoint, precisely so `prisma migrate deploy` can read the same URL raw. |
| `DATABASE_CONNECTION_LIMIT` | No | `10` | No | Client connections **per uvicorn worker**. Do not raise to 40: on the Supabase deployment this ran on until 2026-08-22 that tripped a 200-client pooler ceiling (`EMAXCONN`) and crash-looped startup. The *ceiling* was that provider's; the *lesson* — that this number multiplies by every worker, pod and rollout surge — is arithmetic and applies everywhere. **The ceiling is established again as of 2026-09-02** — the same provider's, so the same shape: a per-project client ceiling in the hundreds and a **session pool of ~15 slots**, which is the binding one for today's session-mode DSN; [KUBERNETES.md](KUBERNETES.md)'s arithmetic applies rather than hangs. **Production sets the limit explicitly to `5`**: two processes (uvicorn's single worker plus the queue service) × 5 = 10 steady-state sessions, leaving 5 slots for deploy-time migrate and restart overlap. That also settles finding **A30-11** of [AUDIT-2026-08-30.md](AUDIT-2026-08-30.md) *in the deployment, as it asked*: `DATABASE_USE_TRANSACTION_POOLER=false` stops `pgbouncer=true` being appended, and the limit is an operator's measured choice (Prisma's CPU-derived default on this box is the same 5), not an unevaluated inheritance. The ⚠ for every other deployment stands: a direct DSN with the flag left on its `true` default is silently given `connection_limit=10`, which was only ever evaluated as a reduction against a pooler. |
| `DATABASE_POOL_TIMEOUT` | No | unset → Prisma's own (10 s) | No | Seconds to wait for a pooled connection before the query fails. **Production sets it to `5` (2026-09-03), which closes finding A30-13 of [AUDIT-2026-08-30.md](AUDIT-2026-08-30.md).** The reasoning is the one that finding made: with `DATABASE_CONNECTION_LIMIT=5` a saturated pool is a real state on this box, and Prisma's unset default makes every request queue ten seconds behind it — which is long enough for a caller to have given up, retried, and taken another slot. Five seconds fails the request while there is still a person waiting rather than a pile-up. It is a **wait** ceiling, not a query timeout: a slow statement that already holds a connection is unaffected. |
| `DATABASE_REQUIRE_SSL` | No | unset → automatic | No | Forces `sslmode=require` on/off. Unset means: append it for a **remote** host, leave a loopback/private host alone (docker-compose Postgres ships no certificate). A URL that already carries an `ssl*` parameter always wins. Matters because libpq/Prisma default to `sslmode=prefer`, which silently falls back to plaintext. |

<a id="the-pool-numbers-stated-once"></a>
**The two pool numbers, stated once so code comments can cite a place instead of restating a value.**
The CODE default of `DATABASE_CONNECTION_LIMIT` is **10**; the value the DEPLOYMENT sets is **5**
(2026-09-02). The CODE default of `DATABASE_POOL_TIMEOUT` is **unset** (Prisma's own 10 s); the value
the deployment sets is **5 seconds** (2026-09-03). Several backend comments still assert "the default
is 10" flatly — `backend/app/api/routes/dashboard.py`, `backend/prisma/schema.prisma`,
`backend/app/services/usage.py`, and
[DECISION-usage-consent-default.md](DECISION-usage-consent-default.md) and
[METHODOLOGY-usage-instrumentation.md](METHODOLOGY-usage-instrumentation.md) with them. Each of those
is true about `config.py` and false about production, and the distinction matters wherever the number
is used to reason about concurrency: the arithmetic in [SCALABILITY.md](SCALABILITY.md) §2 that
assumes eight coroutines land in one wave is the arithmetic of a pool of ten, not of five. Cite this
paragraph rather than restating either number.

### Auth

| Variable | Required | Default | Secret | Notes |
|---|---|---|---|---|
| `JWT_SECRET` | **Yes** | — | **Yes** | HMAC key signing every access token. Generate with `python -c "import secrets; print(secrets.token_urlsafe(48))"`. Rotating it logs every user out on web and Android. |
| `JWT_EXPIRES_MINUTES` | No | `10080` (7 days) | No | Access-token lifetime. |
| `JWT_ALGORITHM` | No | `HS256` | No | Only `HS256`/`HS384`/`HS512` are accepted; anything else (notably `none`, or an `RS*`/`ES*` algorithm) makes the app refuse to start. That is the algorithm-confusion guard — see `Settings._normalise_jwt_algorithm`. |
| `ALLOW_WEAK_JWT_SECRET` | No | `false` | No | **Local development only.** Lets the API boot with a short/placeholder `JWT_SECRET` instead of refusing to start (`app/core/security.py::verify_jwt_configuration`). Never set it in a deployed environment — a guessable secret lets anyone mint a master-admin token. |
| `TWO_FACTOR_ENCRYPTION_KEY` | No (yes once two-step is in use) | unset → legacy key derived from `JWT_SECRET`, boot WARNING | **Yes** | 32 random bytes, base64 (`python -c "import base64, secrets; print(base64.b64encode(secrets.token_bytes(32)).decode())"`). Encrypts every stored two-step (TOTP) secret, independently of `JWT_SECRET`, so rotating `JWT_SECRET` no longer locks two-step users out. A malformed value refuses to boot. Production: the GitHub secret of the same name, written to the box `.env` by `deploy-backend.yml` together with `TWO_FACTOR_KEY_REQUIRED=true`. Rotation: put the old value in `TWO_FACTOR_PREVIOUS_KEYS`, set a new one, deploy, run `python -m scripts.reencrypt_two_factor_secrets --apply` on the box, then drop the old one ([SECURITY.md](SECURITY.md) §3.7). |
| `TWO_FACTOR_PREVIOUS_KEYS` | No | unset | **Yes** | Comma-separated earlier values of `TWO_FACTOR_ENCRYPTION_KEY`, still readable during a rotation. GitHub secret of the same name, optional. |
| `TWO_FACTOR_KEY_REQUIRED` | No | `false` | No | `true`: the API refuses to boot when the key is unset and any account has two-step on. The deploy sets it whenever it writes the key. Without it the API still refuses to boot when the key is unset and any stored secret was sealed under a key (`v2:`), since that means the key was lost. |
| `SECRETS_ENCRYPTION_KEY` | No | unset → derived from `JWT_SECRET` | **Yes** | Fernet key encrypting the runtime-editable provider keys stored in `ManagedSecret` (`app/services/managed_secrets.py`). Left unset it is derived deterministically from `JWT_SECRET`, which is why the feature needs no setup — but it also means **rotating `JWT_SECRET` makes every stored secret undecryptable** and each one has to be re-entered in the Settings hub. Set it explicitly *before* you ever rotate. Accepts a Fernet key or any high-entropy passphrase. |

### Authenticated-identity cache

`get_current_user` reads the user row on **every** authenticated request. This cache removes that
read for a few seconds at a time. Unlike everything under `SCALE_*`, it is **on by default**.

**Its justification changed on 2026-09-02 and the paragraph is corrected rather than deleted.** It
used to read *"that read is one cross-region round trip (200–400 ms) before any of the request's real
work starts … the cost it removes is being paid right now"*. The database is now co-located with the
API box and a keyed `find_unique` is **1–2 ms**, so what the cache still buys is **burst dedupe** —
single-flight on one token across a page load's parallel requests — and not latency. That is real and
much smaller. Cutting `AUTH_USER_CACHE_TTL_SECONDS` to 1–2 s, or to 0 with
`AUTH_USER_CACHE_ENABLED=false`, is now a cheaper trade than it was; it was deliberately **not**
changed as a silent constant edit and belongs in the next deployment review. See
[OPEN_FINDINGS.md](OPEN_FINDINGS.md), where that decision is recorded.

Read [SECURITY.md §4.1](SECURITY.md) before changing any of these — the row being cached is the one
authorisation decisions read, so the TTL is a revocation window.

| Variable | Required | Default | Secret | Notes |
|---|---|---|---|---|
| `AUTH_USER_CACHE_ENABLED` | No | `true` | No | `false` restores one query per request. **This is the kill switch**: if the cache is ever suspected of serving a stale role during an incident, this reverts the behaviour with a restart and no deploy. |
| `AUTH_USER_CACHE_TTL_SECONDS` | No | `5.0` | No | Seconds, and deliberately single-digit. Writes *this process* makes invalidate explicitly and have no window at all; the TTL is only the backstop for writes it cannot see — a `psql` session, the seed script, another worker. Every second added here is a second a demoted or deleted account keeps working after such a write. |
| `AUTH_USER_CACHE_MAX_ENTRIES` | No | `512` | No | LRU ceiling. A cached row is the `User` model's scalar columns, order 1 KB, so 512 identities is well under a megabyte on a 1 GiB box. |

### API schema exposure

| Variable | Required | Default | Secret | Notes |
|---|---|---|---|---|
| `BACKEND_EXPOSE_DOCS` | No | **`false`** | No | Serve `/docs`, `/redoc` and `/openapi.json`. FastAPI serves all three to anyone by default; the schema names every route, parameter and model field including admin-only ones. Closed by default because the production `.env` lives in a GitHub secret this repository cannot edit, so a default-on flag would leave them exposed exactly where it matters. Set `true` for local development. See [SECURITY.md §1.4](SECURITY.md). |

### Security response headers

Emitted by `app.main.SecurityHeadersMiddleware`. Defaults are correct for local development.

| Variable | Required | Default | Secret | Notes |
|---|---|---|---|---|
| `SECURITY_HSTS_ENABLED` | No | `true` | No | Emit `Strict-Transport-Security`. `false` removes the header entirely. |
| `SECURITY_HSTS_MAX_AGE` | No | `63072000` (2 years) | No | HSTS `max-age`, in seconds. |
| `SECURITY_FORCE_HSTS` | No | `false` | No | **Set `true` on the EC2 box.** Production is browser →HTTPS→ CloudFront →HTTP→ nginx →HTTP→ uvicorn, and nginx overwrites `X-Forwarded-Proto` with its own scheme, so the app cannot otherwise tell the viewer used TLS and never emits HSTS. |
| `FORWARDED_CLIENT_HOPS` | No | `2` | No | How many proxies of ours append to `X-Forwarded-For` (CloudFront, then nginx). The client address is counted that many entries from the right, and only while each hop is verified: the immediate peer must be in `TRUSTED_PROXY_CIDRS`, and the CloudFront hop must carry `ORIGIN_VERIFY_SECRET`. `1` on a box with only nginx in front. |
| `TRUSTED_PROXY_CIDRS` | No | `127.0.0.1/32,::1/128` | No | Comma-separated networks whose connections may report a client address in `X-Forwarded-For`. The API reads that header only when the socket peer is inside one of them (production: nginx on the same box, so loopback); any other peer is keyed on its own socket address and every forwarded header it sends is ignored. uvicorn runs with `--no-proxy-headers` everywhere, so the socket peer the API sees is the real one. Behind a cluster ingress, list the ingress pod networks (the k8s base config uses the private ranges). |
| `ORIGIN_VERIFY_SECRET` | No | unset | **Yes** | The `X-Origin-Verify` value CloudFront sends to this origin (`deploy-backend.yml` writes it to nginx and to `.env`). When set, the rate limits walk past the CloudFront hop in `X-Forwarded-For` only on a request that carries the matching header; without it they stop at the address nginx saw. Unset: the hop count alone decides. |

### Object storage

| Variable | Required | Default | Secret | Notes |
|---|---|---|---|---|
| `AWS_ACCESS_KEY_ID` | **Yes** | — | Treat as secret | IAM user (or MinIO account) with `PutObject`/`GetObject`/`DeleteObject` on the media bucket. Local MinIO: `minioadmin`. |
| `AWS_SECRET_ACCESS_KEY` | **Yes** | — | **Yes** | Local MinIO: `minioadmin`. |
| `AWS_REGION` | No | `us-east-1` | No | Production: `ap-south-1`. Must match the bucket's region or presigned URLs 403. |
| `AWS_S3_BUCKET` | **Yes** | — | No | Production: `designrepo-media-626159998512` — THIS portal's own bucket, not the field repository's `fieldrepo-media-626159998512`. Local: `design-workshop`. |
| `AWS_S3_ENDPOINT` | No | unset | No | **Set only for MinIO/non-AWS storage** (`http://localhost:9000`). Leave it UNSET on AWS so boto3 signs against the dual-stack regional endpoint — that is what makes uploads work from IPv6-only mobile networks. |
| `AWS_S3_PUBLIC_BASE_URL` | No | unset | No | Base URL used to build readable media links. On AWS use the dual-stack host for THIS portal's bucket: `https://designrepo-media-626159998512.s3.dualstack.ap-south-1.amazonaws.com`. |
| `AWS_S3_SSE_ALGORITHM` | No | `AES256` | No | Server-side encryption requested on uploads the **API** starts (multipart create). `aws:kms` needs a key policy granting the media IAM user. Off-site replication copies SSE-S3 objects only, so an `aws:kms` object is never copied to the off-site bucket (SSE-KMS for the off-site copies is deferred to the production launch: decision D1 in the IIT workspace deferred-for-launch log). Set it **empty** for local MinIO without a KMS backend, which rejects the header outright. Presigned single PUTs cannot carry it — the bucket's default-encryption setting covers those. |

### Offline speech model artifacts

| Variable | Required | Default | Secret | Notes |
|---|---|---|---|---|
| `ASR_MODEL_DIR` | No | **unset** | No | Directory the API reads ASR model files out of, one subdirectory per artifact id. Unset means `/api/asr-models` reports every artifact as unpublished and the byte routes answer **503** — a deployment that has not been given the bytes must say so, never serve a short body. A blank value counts as unset, so `ASR_MODEL_DIR=""` cannot resolve to the process's working directory. A filesystem path rather than an object-storage key **on purpose**: the SHA-256 this endpoint publishes is computed from the file on each change, so there is no stored copy of it to drift, and that is only affordable against a local read. The bytes are not in git (365 MB) — the operator step that places them, and the Kubernetes shapes for it, are in [ASR-MODEL-HOSTING.md](ASR-MODEL-HOSTING.md) §3. |
| `MODEL_ARTIFACT_DIR` | No | **unset** | No | The model store for `/api/model-artifacts`, speech and image alike, same `<artifactId>/<fileName>` layout. Unset or blank falls back to `ASR_MODEL_DIR`, so one directory can hold both kinds. Image artifacts are copied in from `s3://designrepo-media-626159998512/model-artifacts/` and published by rename; see [ASR-MODEL-HOSTING.md](ASR-MODEL-HOSTING.md) §5. |
| `TRACE_IMAGE_MODELS_ENABLED` | No | `false` | No | The switch for the learned trace models (TEED, NAFNet). Off: no listing shows them and their routes answer 404, so no client offers them. Turn it on only after the owner confirms the weight licences, risks R2 and R3 (entry D44 in `C:/dev/IIT/docs/DEFERRED_FOR_LAUNCH.md`, added 2026-12-12). |

### Web origins and CORS

| Variable | Required | Default | Secret | Notes |
|---|---|---|---|---|
| `NEXT_PUBLIC_APP_URL` | **Yes** in production (2026-10-09; this row said "No" until then) | `http://localhost:3000` | No | Public origin of the web app, and **the base of every set-password, invite and sanction link** the API issues (`link_for` in `backend/app/services/credential_links.py`). The default is right only on a laptop: in production a missing or wrong value issues links that open on `localhost` or on an origin `BACKEND_CORS_ORIGINS` refuses, and nothing else fails. Production is `https://designer-repository.vercel.app`, pinned by `.github/workflows/deploy-backend.yml` on every deploy beside the CORS origins, whatever `BACKEND_ENV` says. It must be an origin that list allows. Same name as the frontend variable so one `.env` can feed both, but only this backend copy is read by anything. |
| `APP_ENV` | **Yes** in production (pinned) | `development` | No | `production` turns on the start-up guard in `backend/app/core/config.py` (`verify_app_url_configuration`): the API refuses to boot when `NEXT_PUBLIC_APP_URL` is not https, or points at localhost or a private address. Pinned to `production` by `.github/workflows/deploy-backend.yml` beside the link origin. Leave it unset on a laptop and in CI. |
| `BACKEND_CORS_ORIGINS` | No | `http://localhost:3000` | No | **Comma-separated exact origins** allowed to call the API from a browser. No trailing slash, no path, no wildcard. Every Vercel production/preview/custom domain must be listed or the browser blocks the preflight. Production's value is pinned by `.github/workflows/deploy-backend.yml` (`https://designer-repository.vercel.app,http://localhost:3000`) and overrides `BACKEND_ENV`, so a change goes in that workflow. |

### Identity and roles

| Variable | Required | Default | Secret | Notes |
|---|---|---|---|---|
| `GOOGLE_CLIENT_ID` | No | unset | No | Google **web** OAuth client ID; ID tokens from web and Android are verified against it. Same value as the frontend's `NEXT_PUBLIC_GOOGLE_CLIENT_ID`. Unset ⇒ Google login rejected. |
| `GOOGLE_ANDROID_CLIENT_ID` | No | unset | No | Extra accepted audience if Android tokens arrive with the Android client ID. |
| `MICROSOFT_CLIENT_ID` | No | unset | No | Application (client) ID of the Microsoft Entra app registration. With `MICROSOFT_CLIENT_SECRET` it turns Microsoft sign-in on (`app/services/oidc_sign_in.py`): the clients bring back an authorization code and this server redeems it and verifies the ID token against Microsoft's keys. Either one unset ⇒ every Microsoft sign-in is refused with "not available here". Same value as the frontend's `NEXT_PUBLIC_MICROSOFT_CLIENT_ID` and Android's `microsoftClientId`. |
| `MICROSOFT_CLIENT_SECRET` | With the above | unset | **Yes** | A client secret of that registration (Certificates & secrets). Backend only — never in a client. It expires (24 months at most); a lapsed one turns every Microsoft sign-in into "did not complete" and logs `redemption-refused` with `invalid_client`. |
| `MICROSOFT_TENANT` | No | `common` | No | `common` (work, school and personal accounts), `organizations` (work and school only), `consumers` (personal only) or one tenant's ID. Must match "Supported account types" on the registration, and `NEXT_PUBLIC_MICROSOFT_TENANT` / Android's `microsoftTenant`. A tenant given by domain name is refused (Microsoft sign-in stays off and an ERROR is logged): tokens name their tenant by ID. |
| `YAHOO_CLIENT_ID` | No | unset | No | Client ID (Consumer Key) of the Yahoo app. With `YAHOO_CLIENT_SECRET` it turns Yahoo sign-in on. Same value as `NEXT_PUBLIC_YAHOO_CLIENT_ID` and Android's `yahooClientId`. |
| `YAHOO_CLIENT_SECRET` | With the above | unset | **Yes** | Client Secret (Consumer Secret) of that app. Yahoo's token endpoint accepts nothing but a secret, which is why the code is redeemed here and never on a phone or in a browser. |
| `MASTER_ADMIN_EMAIL` | **Yes** | — | No | Google account permanently at `MASTER_ADMIN` (rank 60). The app will not start without it. It is also the break-glass for the forced password change: the one account the API never holds while it carries `mustChangePassword` (`deps.is_configured_master_admin`, since 2026-10-09) — any other `MASTER_ADMIN` is held like everybody else. **Pointing it at an address that already holds a password account needs `scripts/seed_admin.py` first** (since 2026-10-09): the master's Google sign-in makes an existing account the master's only when it already is one or has no password, and answers anything else with a 409 that names the script ([DOCKER.md](DOCKER.md), [SECURITY.md](SECURITY.md) §3.3). |
| `MASTER_ADMIN_NAME` | No | `Ankit Kumar` | No | Display name for that account. |
| `DEFAULT_SIGNUP_ROLE` | No | `CROWDSOURCE_VOLUNTEER` | No | Tier given to brand-new self-registered Google accounts on the eleven-tier ladder. Set `RESEARCHER` to restore the old open-signup behaviour. |

### Speech-to-text and AI (all optional)

Providers are tried highest-priority-first with automatic failover. With **none** of these set,
uploads still succeed — transcripts and grid measurements simply stay empty.

| Variable | Required | Default | Secret | Notes |
|---|---|---|---|---|
| `ELEVENLABS_API_KEY` | No | unset | **Yes** | Priority 1: ElevenLabs Scribe. Auto language detection, ~1 GB files, no chunking. |
| `ELEVENLABS_STT_MODEL` | No | `scribe_v3` | No | Read the note below before setting it. |
| `DEEPGRAM_API_KEY` | No | unset | **Yes** | Priority 2: Deepgram Nova-3. Handles code-switched Hindi + English. |
| `DEEPGRAM_STT_MODEL` | No | `nova-3` | No | |
| `OPENAI_API_KEY` | No | unset | **Yes** | Primary role is transcript **refinement/translation**; only transcribes when neither dedicated STT key is set (priority 3, Whisper). |
| `OPENAI_TRANSCRIPTION_MODEL` | No | `whisper-1` | No | |
| `OPENAI_CHAT_MODEL` | No | `gpt-6-luna` | No | Rewrites raw transcripts into clean interviewer/interviewee dialogue. |
| `GEMINI_API_KEY` | No | unset | **Yes** | Single legacy key for grid measurement. |
| `GEMINI_API_KEYS` | No | `""` | **Yes** | Any number of comma- or newline-separated keys; the worker rotates and fails over across them. Combined with `GEMINI_API_KEY` and de-duplicated. |
| `GEMINI_MEASUREMENT_MODEL` | No | `gemini-3.5-flash-lite` | No | Grid measurement only (0.0.15, owner's choice for now). A 404 on the configured id falls back to `gemini-3.7-flash` (0.0.10). |
| `GEMINI_CAPTION_MODEL` | No | `gemini-3.8-flash` | No | Photo captions and identity OCR (0.0.15). A 404 on the configured id falls back to `gemini-3.7-flash`. |
| `NEXT_PUBLIC_MAPTILER_API_KEY` | No | unset | No | Read by the backend only so one `.env` can feed both apps; the browser gets it from the frontend build. |

> **`ELEVENLABS_STT_MODEL` defaults to `scribe_v3`** (since 0.0.2, 11 Nov 2026; `scribe_v2` before
> that). Production does not set it, so the code default is what runs. `_elevenlabs_model` in
> `app/services/ai.py` treats the retired `scribe_v1` as "unset", so writing it into a `.env` does
> **not** pin it. `scribe_v2` can still be pinned, and it is the conservative retry when a
> `scribe_v3` request is refused (HTTP 400 or 422): the same audio again, without key terms. A
> transcript keeps the model that made it, so a v2 transcript still reads "Scribe v2".

Provider ordering is a **runtime** setting, not an environment variable: a master admin ranks the
three providers in the Settings hub, stored on `AppSetting`. The default order is generated into
[REPO_FACTS.md](REPO_FACTS.md). A provider whose key is unset is skipped wherever it is ranked, and
keys resolve through the managed-secret layer, so adding one in the UI extends the chain immediately
with no restart. Full semantics: [ARCHITECTURE.md §6](ARCHITECTURE.md).

### Media processing queue

| Variable | Required | Default | Secret | Notes |
|---|---|---|---|---|
| `MEDIA_QUEUE_WORKER_ENABLED` | No | **`false`** (was `true` until 2026-09-03) | No | Whether **uvicorn** also drains the media queue inside itself. Draining there is an explicit dev opt-in — one process, one loop, no systemd unit to run — and nothing else. Production has always run the drain as a separate `fieldrepo-queue` unit (`python -m app.worker`) so ffmpeg and AI work never blocks an HTTP request, and the EC2 unit ships `false` explicitly, so **flipping this default changed nothing on the deployment**; what it changed is the box that starts both without naming the flag, which used to get two drains and two provider bills. Both entry points now also take a **host-wide advisory lock** (`services/media_queue.acquire_queue_worker_lock`), so a second drain refuses to start rather than running quietly beside the first. |
| `MEDIA_QUEUE_INTERVAL_SECONDS` | No | `5.0` | No | Poll interval between queue sweeps. |
| `MEDIA_QUEUE_BATCH_SIZE` | No | `3` | No | Jobs claimed per sweep. |
| `MEDIA_QUEUE_JOB_MAX_ATTEMPTS` | No | `3` | No | Retries before a job is marked failed. Provider throttling (HTTP 429/503) requeues **without** burning an attempt. |

### E-mail (Amazon SES)

Mail is **on exactly when `MAIL_FROM_ADDRESS` is set**. Unset, nothing is queued, `GET /api/preferences/notifications` answers `available: false`, and both clients hide every e-mail control — the Settings switch, "E-mail a password link" on Users — without a sentence about it. Messages are queued as `EmailMessage` rows and sent by the same `fieldrepo-queue` drain as the media queue (`services/email_outbox.py`, `services/mailer.py`); no request ever waits on SES. The SES call uses the `AWS_ACCESS_KEY_ID`/`AWS_SECRET_ACCESS_KEY` above, so that IAM user needs `ses:SendEmail` on the verified identity. What is e-mailed, and what is never written down, is in [SECURITY.md](SECURITY.md) under the password links.

**In-app notices (C25).** Every notice also lands in the person's in-app activity list — the web's bell and `/notifications`, Android's Notifications screen (kept offline, with a local alert after each sync; no push service) — whether or not mail is on. One helper does both: `notify(user, kind, title, body, link, email_kind=…, email_params=…, preference=…)` in `backend/app/services/notifications.py` writes the `Notification` row and queues the e-mail beside it, honouring the e-mail opt-out for the e-mail only. New notices go through it; `email_outbox.enqueue` alone is for a password link and for an address with no account. The list is served by `backend/app/api/routes/notifications.py`, the same four routes on both portals.

| Variable | Required | Default | Secret | Notes |
|---|---|---|---|---|
| `MAIL_FROM_ADDRESS` | No | unset (mail off) | No | The sender, e.g. `no-reply@your-domain`. Must be an SES-verified identity — the address, or its whole domain — in `MAIL_SES_REGION`. |
| `MAIL_FROM_NAME` | No | `Design Prototype Workshop` | No | Display name in the From header. |
| `MAIL_REPLY_TO` | No | unset | No | Where replies go. Unset means the From address. |
| `MAIL_SES_REGION` | No | `ap-south-1` | No | The SES region. Identities and production access are granted per region. |
| `MAIL_SES_CONFIGURATION_SET` | No | unset | No | An SES configuration set, for bounce and complaint event publishing. |
| `MAIL_MAX_ATTEMPTS` | No | `5` | No | Sends per message before it is marked `FAILED`. A throttle or SES fault is retried after 1, 2, 4, 8 … minutes (capped at an hour); a rejected message or an unverified sender fails at once. |
| `MAIL_BATCH_SIZE` | No | `10` | No | Messages sent per queue sweep (`MEDIA_QUEUE_INTERVAL_SECONDS` apart). The SES sandbox allows 1 a second; production access usually 14. |
| `WEEKLY_DIGEST_ENABLED` | No | `true` | No | The Monday 08:00 IST summary for reviewers and officials (`services/weekly_digest.py`), sent in-app and, when mail is on, by e-mail. `false` stops the queue worker sending new ones; the Settings switch and past summaries keep working. Deployed from the Actions **variable** of the same name (`true`/`false`; unset leaves the value `BACKEND_ENV` gives, or the default). |
| `REPORT_SCHEDULES_ENABLED` | No | `true` | No | Scheduled data reports (`services/report_schedules.py`): each saved-view schedule is e-mailed as Excel by the queue worker, only while mail is on. `false` stops new sends; schedules stay and can still be managed. |
| `REPORT_SCHEDULE_ATTACH_MAX_BYTES` | No | `7340032` | No | The largest scheduled workbook sent as an attachment (7 MB, about 9.3 MB once encoded). A larger one is linked to a signed download that only its owner can open. |

**The owner's steps to turn it on** (nothing in this repository creates AWS resources): verify the sending domain (its DKIM records) or the single sender address in SES **ap-south-1**; request SES production access for that region (until then SES delivers only to verified addresses); grant the backend IAM user `ses:SendEmail` on that identity; then add `MAIL_FROM_ADDRESS` (and optionally `MAIL_REPLY_TO`, `MAIL_FROM_NAME`, `MAIL_SES_CONFIGURATION_SET`) to the `BACKEND_ENV` secret and let the next deploy restart both units.

### Ministry export packs

A monthly pack per scheme — an Excel workbook (Summary first, then one sheet per register) and a one- or two-page PDF — built by the `fieldrepo-queue` worker on the 1st, India time, for the month before; stored under `MINISTRY_EXPORTS_PREFIX` in the media bucket and announced by one e-mail per subscribed recipient. Managed on `/ministry-exports` (web only). **Off by default and invisible while off**: every `/api/ministry-exports` route answers 404, the scheduler does nothing and no entry point is drawn. Turn it on only **after** the Terraform apply that adds the `AppMinistryExports` statement and the `expire-ministry-exports` lifecycle rule (`backend/DEPLOY_AWS.md`); before it every build fails at the upload. Like every setting, it goes in the `BACKEND_ENV` secret and the box `.env`. The whole feature is described in [MINISTRY_EXPORTS.md](MINISTRY_EXPORTS.md).

| Variable | Required | Default | Secret | Notes |
|---|---|---|---|---|
| `MINISTRY_EXPORTS_ENABLED` | No | **`false`** | No | The master switch for the scheduler, the routes and the three entry points. |
| `MINISTRY_EXPORTS_RUN_HOUR_IST` | No | `6` | No | The scheduler queues last month's packs at or after this hour on the 1st, India time, and catches up later in the month if the worker was down. |
| `MINISTRY_EXPORTS_PREFIX` | No | `exports/ministry/` | No | Storage prefix. Must stay under `exports/`: `media/` is public-read and `backups/` is put-only for the API key. |
| `MINISTRY_EXPORTS_LINK_SECONDS` | No | `300` | No | Lifetime of one download link, minted per click and logged. |
| `MINISTRY_EXPORTS_MAX_WORKSHOPS` | No | `2000` | No | Workshops per pack. A scheme with more is capped and both files say so. |

### Media upload ceiling

| Variable | Required | Default | Secret | Notes |
|---|---|---|---|---|
| `MEDIA_UPLOAD_MAX_BYTES` | No | `1073741824` (1 GiB) | No | Ceiling on **one uploaded object**. `POST /media/presign` and `POST /media/multipart/create` refuse a declared `sizeBytes` above it before any URL is signed, and `POST /media/complete` re-checks the object's **real** length with `head_object` — the declared number is the client's and always was. **1 GiB and not the 512 MiB it started as**, decided from the corpus rather than from taste: the largest live object in this deployment is 668.44 MiB ([SCALABILITY.md](SCALABILITY.md) §5.1), so a 512 MiB ceiling would refuse a re-upload of a file class the fleet demonstrably produces, and Android's `saveOrQueue` does not queue a 4xx — the refusal would lose the recording rather than retry it. It is also the number `media_queue.MAX_TRANSCRIBE_FETCH_BYTES` uses, so the server will not accept an object it would then refuse to transcribe. **It does not govern `POST /media/transcribe`**, which is admin-only and deliberately uncapped. |

### Signed media reads — the flag that is shipped OFF

| Variable | Required | Default | Secret | Notes |
|---|---|---|---|---|
| `MEDIA_PRESIGNED_READS` | No | **`true`** | No | Serve every media `url` as a short-lived signed URL. The bucket's `media/*` is private from the 0.0.15 cut-over, so `false` breaks every image and recording; see [RELEASE.md](RELEASE.md). |
| `MEDIA_PRESIGNED_READ_TTL_SECONDS` | No | `900` (15 min) | No | How long a signed read URL stays good. Sized for *"a page renders, a person looks at it, a person clicks download"* and **not** for a long-running job — the surfaces that outlive a look sign their own with their own expiry (`/export/dataset` at six hours). `0` or negative reads as off. Leave it at `900` through the runbook; step 4's verification asserts `X-Amz-Expires=900` exactly. |
| `MEDIA_CDN_ENABLED` | No | `false` | No | Serve signed media reads (downloads, previews, thumbnails, recordings, media `url`s) as CloudFront signed URLs on the media distribution instead of S3 presigned URLs. Same expiry, same permission checks. Off, or any of the three below missing or unreadable, means S3 as before: this is the fallback switch. Actions variable. |
| `MEDIA_CDN_DOMAIN` | With the CDN | none | No | The media distribution's domain, terraform output `media_cdn_domain`. Actions variable. |
| `MEDIA_CDN_KEY_PAIR_ID` | With the CDN | none | No | The CloudFront public key id, terraform output `media_cdn_key_pair_id`. Actions variable. |
| `MEDIA_CDN_PRIVATE_KEY` | With the CDN | none | **Yes** | Base64 of the PEM private key that signs media URLs. Actions secret, pinned into the release `.env` by the deploy; readable backup in SSM SecureString `/iit/designer-portal/media-cdn-private-key` (ap-south-1). |

### Optional scaling layer — `SCALE_*` and the read replica

**Every one of these is off or unset by default**, and a fresh clone that sets none of them runs
exactly the code paths it runs today. The package they configure is not imported on the request path
until a route opts in.

They are **not tabulated here**, deliberately: `backend/app/scale/README.md` documents each one — what
it buys, what it costs, how to verify it — and [SCALABILITY.md](SCALABILITY.md) explains when any of
them is the right answer. Duplicating them would create a second place to be wrong.

The names, so this file remains a complete index of what `config.py` reads:

- Response cache: `SCALE_CACHE_ENABLED`, `SCALE_CACHE_BACKEND`, `SCALE_CACHE_TTL_SECONDS`,
  `SCALE_CACHE_MAX_ENTRIES`, `SCALE_CACHE_MAX_BYTES`, `SCALE_CACHE_MAX_ENTRY_BYTES`,
  `SCALE_CACHE_SINGLEFLIGHT_TIMEOUT_SECONDS`
- Redis backend: `SCALE_REDIS_URL`, `SCALE_REDIS_TIMEOUT_SECONDS`
- Rate limiting: `SCALE_RATE_LIMIT_ENABLED`, `SCALE_RATE_LIMIT_REQUESTS`,
  `SCALE_RATE_LIMIT_WINDOW_SECONDS`
- Pagination and counts: `SCALE_KEYSET_PAGINATION_ENABLED`, `SCALE_APPROX_COUNT_ENABLED`,
  `SCALE_APPROX_COUNT_THRESHOLD`
- `DATABASE_READ_REPLICA_URL` — unset by default; a replica connection string for read-only queries.

### Aadhaar verification — two flags, both shipped OFF

Everything Aadhaar sits behind the two flags below. **Off means absent**: every `/api/aadhaar` route
answers `404`, the verification columns are withheld from every payload, and neither client draws a
single element. The method, the compliance choices and the operator runbook are in
[AADHAAR.md](AADHAAR.md).

| Variable | Required | Default | Secret | Notes |
|---|---|---|---|---|
| `AADHAAR_OFFLINE_VERIFICATION_ENABLED` | No | **`false`** | No | The Secure QR and the Paperless Offline e-KYC ZIP. Needs no licence; the UIDAI signing certificates are pinned in `backend/app/data/uidai/`. |
| `AADHAAR_OFFLINE_XML_MAX_AGE_DAYS` | No | `3` | No | Refuse an offline e-KYC file UIDAI generated longer ago than this. `0` = no limit. UIDAI publishes no maximum; 3 days is the RBI KYC Master Direction's rule, adopted here. |
| `AADHAAR_SECURE_QR_MAX_AGE_DAYS` | No | `0` | No | The same for a Secure QR. `0` (the default) accepts any age — a QR is printed on a card that does not expire — and records its date. |
| `AADHAAR_EXTRA_TRUSTED_CERTS` | No | empty | No | Comma-separated PEM/DER paths trusted for the offline signature IN ADDITION to the pinned set: how an operator rotates in UIDAI's next certificate without a deploy. |
| `AADHAAR_ONLINE_AUTH_ENABLED` | No | **`false`** | No | OTP authentication (and e-KYC) as an AUA through an ASA. Needs the Ministry's AUA licence. **With it on, the server refuses to start** unless every required value below is set and the PFX and certificates open. |
| `AADHAAR_ENV` | With online on | `preprod` | No | `preprod` or `prod`; picks the pinned UIDAI encryption and response-signing certificates. |
| `AADHAAR_AUA_CODE` | With online on | — | No | The AUA code UIDAI issued (`ac`). |
| `AADHAAR_SUB_AUA_CODE` | With online on | — | No | `sa`; the AUA code again when there is no sub-AUA. |
| `AADHAAR_AUA_LICENSE_KEY` | With online on | — | **Yes** | `lk`. |
| `AADHAAR_ASA_LICENSE_KEY` | With online on | — | **Yes** | `asalk`, the last segment of every request URL. |
| `AADHAAR_ASA_OTP_URL` | With online on | — | No | The ASA's OTP endpoint up to the version, e.g. `https://<asa>/otp/2.5`. The client appends `/<ac>/<uid[0]>/<uid[1]>/<asalk>`. |
| `AADHAAR_ASA_AUTH_URL` | With online on | — | No | The same for Auth. |
| `AADHAAR_ASA_KYC_URL` | With e-KYC on | — | No | The same for e-KYC. |
| `AADHAAR_AUA_SIGNING_PFX_PATH` | With online on | — | No (the file is) | PKCS#12 holding the AUA's signing key and its Class II/III certificate. On the box, outside the repository, readable only by the service user. |
| `AADHAAR_AUA_SIGNING_PFX_PASSWORD` | With online on | — | **Yes** | |
| `AADHAAR_THROTTLE_SALT` | With online on | — | **Yes** | HMAC key the OTP throttle hashes numbers under, and the OTP-step token is signed with. A long random value; never `JWT_SECRET`. |
| `AADHAAR_UIDAI_ENCRYPTION_CERT_PATH` | No | pinned for `AADHAAR_ENV` | No | Override the pinned UIDAI encryption certificate (when UIDAI rotates it). |
| `AADHAAR_UIDAI_SIGNATURE_CERT_PATH` | No | pinned for `AADHAAR_ENV` | No | An extra UIDAI response-signing certificate. **The pinned 2026 ones expired in April/May 2026 with no published successor** — obtain the current one through the ASA before the smoke test. |
| `AADHAAR_ONLINE_NAME_CHECK` | No | `true` | No | Send the record's name for UIDAI's exact name match with the OTP. |
| `AADHAAR_OTP_CHANNEL` | No | `00` | No | `00` SMS and e-mail, `01` SMS, `02` e-mail. |
| `AADHAAR_ASA_TIMEOUT_SECONDS` | No | `20` | No | |
| `AADHAAR_OTP_LIMIT_PER_USER` | No | `5` | No | OTP requests one account may make per window. |
| `AADHAAR_OTP_LIMIT_PER_UID` | No | `3` | No | OTP requests per Aadhaar number / VID (by salted hash) per window. |
| `AADHAAR_OTP_WINDOW_MINUTES` | No | `60` | No | |
| `AADHAAR_EKYC_ENABLED` | No | `false` | No | Use e-KYC (UIDAI returns the name, year of birth and gender) instead of a yes/no authentication. Needs a KUA licence and the ASA to decrypt the response. |
| `AADHAAR_KUA_LICENSE_KEY` | With e-KYC on | — | **Yes** | |
| `AADHAAR_FINGERPRINT_KEY` | **Yes, to store or match an Aadhaar** | — | **Yes** | HMAC key the artisan register fingerprints Aadhaar numbers under (`app/services/aadhaar_fingerprint.py`): 32 random bytes, base64 (`python -c "import base64,secrets; print(base64.b64encode(secrets.token_bytes(32)).decode())"`). **The same value as the Field Repository's**, so the two registers match. Unset or under 32 characters: any write or lookup carrying an Aadhaar answers 503. Never rotate it without re-entering every number; losing it makes every stored fingerprint unmatchable. Actions secret `AADHAAR_FINGERPRINT_KEY` (pinned onto the box by `deploy-backend.yml`), SSM backup `/iit/shared/aadhaar-fingerprint-key`. |
| `AADHAAR_SIGNING_KMS_KEY_ID` | No | — | No | The HSM option for the AUA signature (Blocker B4): an AWS KMS key, `RSA_2048` / `SIGN_VERIFY`, used instead of the PFX. Needs `AADHAAR_AUA_SIGNING_CERT_PATH`, and `kms:Sign`, `kms:GetPublicKey`, `kms:DescribeKey` for the API's IAM user. Checked at boot. |
| `AADHAAR_AUA_SIGNING_CERT_PATH` | With the KMS key | — | No | The CA-issued certificate for the KMS key's public half (PEM or DER). |
| `AADHAAR_LOG_RETENTION_ENABLED` | No | `true` | No | Regulation 18(3): the queue worker archives Aadhaar log entries older than two years and deletes archives after the archive period, once a day. |
| `AADHAAR_LOG_ARCHIVE_BUCKET` | No | `AWS_S3_BUCKET` | No | Where archives go. The API key needs `s3:PutObject`, `s3:GetObject` and `s3:DeleteObject` on the prefix. |
| `AADHAAR_LOG_ARCHIVE_PREFIX` | No | `aadhaar-log-archive/` | No | Never a prefix the bucket serves publicly (`media/` is public-read). |
| `AADHAAR_LOG_ARCHIVE_KMS_KEY_ID` | No | — | No | SSE-KMS key for archive objects; unset uses SSE-S3 (AES-256). |
| `AADHAAR_LOG_ARCHIVE_YEARS` | No | `5` | No | Years an archive is kept after its newest entry; at least 5 (Regulation 18(3)(b)). |

### Cross-portal artisan identity (C27) — ON in production

One artisan across the two portals. A designer types the Aadhaar or Pehchan number, confirms the
artisan agreed, and the designer portal's server asks the documentation portal's server for the
artisan; the form is filled and the records linked. The documentation portal is the source of truth
for name, local name, gender, date of birth and the Pehchan pair; a linked record is refreshed from
it. The raw Aadhaar number never leaves either server: the designer portal sends the artisan's
Aadhaar fingerprint, `HMAC-SHA256(AADHAAR_FINGERPRINT_KEY, digits)` — the value both registers store
in `Artisan.aadhaarFingerprint` — and the documentation portal compares it with its own column. There
is no separate Aadhaar key for this link. Each server proves itself to the other with
`CROSS_PORTAL_TOKEN` (a bearer on the request, an HMAC of the body on the answer). The documentation
portal answers only for an artisan whose "Share with the Designer Portal" consent is recorded.
Every answer is signed over the request it answers (method, path and a fresh nonce), every lookup,
link, refresh and unlink is written to `CrossPortalAccessLog` on both servers (who asked and which
record, never a number), and one account may make 60 lookups an hour.

**Nothing works until all of it is set on BOTH servers** — the flag, `CROSS_PORTAL_TOKEN` and
`AADHAAR_FINGERPRINT_KEY` (32 characters or more, the same values on the two servers), and `FIELD_REPOSITORY_API_URL` on the designer portal. Anything missing and every `/api/cross-portal/*`
route answers 404 and no client draws anything. Secrets go to the GitHub Actions secrets **and** the
box `.env`; none is created by this repository.

| Variable | Required | Default | Secret | Notes |
|---|---|---|---|---|
| `CROSS_PORTAL_IDENTITY_ENABLED` | No | **`false`** | No | The switch. Off: the feature does not exist. |
| `CROSS_PORTAL_TOKEN` | With the flag on | — | **Yes** | Shared by both servers. Authenticates requests and signs answers. 32+ characters. |
| `AADHAAR_FINGERPRINT_KEY` | With the flag on | — | **Yes** | Not a cross-portal variable: the artisan register's Aadhaar fingerprint key (SSM `/iit/shared/aadhaar-fingerprint-key`, the same value on both servers), which the lookup reuses. Without it the feature stays off. Never rotate it: every stored fingerprint, and so every cross-portal match, depends on it. There is no `AADHAAR_FINGERPRINT_KEY`. |
| `FIELD_REPOSITORY_API_URL` | With the flag on | — | No | The documentation portal's API base up to `/api`, e.g. `https://<docs-api-host>/api`. The designer portal calls it; with cross-portal search on, the Field Repository also calls this portal back at its own `DESIGNER_PORTAL_API_URL`. |

### One search across both portals — ON in production

One index per portal (`SearchDocument`), kept current by database triggers and drained by the queue
worker every 15 seconds; ranked by Postgres full-text and trigram, and by meaning when embeddings
are on. The Field Repository's results arrive over the C27 signed channel for the roles allowed to
see them, and only for records it may share. [SEARCH.md](SEARCH.md) has the whole contract.
Roll out in this order: both backends with every flag off; `UNIFIED_SEARCH_ENABLED` (let the queue
drain); the cross-portal values on both servers, then `CROSS_PORTAL_SEARCH_ENABLED`; embeddings last.

| Variable | Required | Default | Secret | Notes |
|---|---|---|---|---|
| `UNIFIED_SEARCH_ENABLED` | No | **`false`** | No | Opens `GET /api/search/unified` and lets the worker build the index. Off: the route answers 404, clients use `GET /api/search`, and the queue only fills. |
| `SEARCH_EMBEDDINGS_ENABLED` | No | **`false`** | No | The AI flag. Meaning ranking runs only when this is on, the provider has a key (`OPENAI_API_KEY`, or the Gemini keys) and the `embedding` column exists (pgvector). Off: `"mode": "text"` and no provider call. |
| `SEARCH_EMBEDDING_PROVIDER` | No | `openai` | No | `openai` or `gemini`. Gemini's free tier may train on inputs; keep it opt-in. |
| `SEARCH_EMBEDDING_MODEL` | No | `text-embedding-3-small` | No | Asked for 768 dimensions, fixed in code and in the migration. |
| `CROSS_PORTAL_SEARCH_ENABLED` | No | **`false`** | No | Asks the Field Repository and answers its searches (`/api/cross-portal/peer/search*`). Also needs `CROSS_PORTAL_TOKEN`, `AADHAAR_FINGERPRINT_KEY` and `FIELD_REPOSITORY_API_URL`; the Field Repository needs its own flag, the same secrets and `DESIGNER_PORTAL_API_URL`. |

### Artisan QR cards

A printable card per artisan (ID-1 or A6 PDF, or a sheet for a workshop) with a QR that holds a signed,
opaque token and a short code a person can type. On by default, but **nothing is drawn or served
until `ARTISAN_CARD_KEY` is set**: without it every card route answers 404 and
`/api/artisan-cards/status` says `enabled:false`, which hides every card control on both clients.
Until then an artisan keeps its DPW1 code: the edit page, the Android record view and both clients'
Cards & tags roster sheet print it as before.
Resolving a Field Repository card also needs the cross-portal settings above. Secrets go to the GitHub
Actions secrets, the box `.env` and an SSM SecureString backup. After the release is live, issue
cards for existing artisans with `python -m scripts.backfill_artisan_cards --apply` from `backend/`.

| Variable | Required | Default | Secret | Notes |
|---|---|---|---|---|
| `ARTISAN_CARDS_ENABLED` | No | `true` | No | The switch. Off, or no key: every card route answers 404. |
| `ARTISAN_CARD_KEY` | To turn cards on | — | **Yes** | 32 random bytes, base64 (32+ characters). Signs the QR's tag. **A different value on each portal**; the other portal never checks this portal's cards. Losing it stops QR tags verifying; typed codes still resolve. Deployed from the Actions secret of the same name by the "Pin the artisan card key" step; backup SSM `/iit/designer-portal/artisan-card-key`. |
| `ARTISAN_CARD_KEY_VERSION` | No | `1` | No | 1–9. Bump on rotation; new cards are signed under the new key. |
| `ARTISAN_CARD_KEY_PREVIOUS` | No | — | **Yes** | The key before a rotation, so cards signed under `ARTISAN_CARD_KEY_VERSION - 1` still verify. |
| `ARTISAN_CARD_RESOLVE_MISS_LIMIT` | No | `20` | No | Card lookups that matched nobody, per account per 10 minutes, before the next is a 429. |
| `ARTISAN_CARD_ISSUER` | No | `D` | No | The letter this portal's cards carry (`F` on the Field Repository). Never change it. |

### Duplicate artisans — on by default

| Variable | Required | Default | Secret | Notes |
|---|---|---|---|---|
| `ARTISAN_DUPLICATE_HOLD` | No | `true` | No | The hold at save time (`app/services/artisan_duplicates.py`): a create that sends `duplicateAcknowledged` is answered 409 `artisan_possible_duplicate` while a likely duplicate (score 0.75 or more) was not shown to the person saving it. `false` is a kill switch for the hold only; scoring, `POST /api/artisan-duplicates/check` and the admin review screen stay on. The nightly scan and the 30-day merge-snapshot purge run from the queue worker; the Field Repository half of the scan rides the cross-portal settings above and needs nothing new. |

### Cross-portal coverage counts — ON in production

The coverage map (`/map?view=coverage`, ministry readers) has no flag of its own. This one switches on
its "Field Repository" toggle: the designer portal asks the documentation portal for its AGGREGATE
counts per LGD district (`GET /api/cross-portal/peer/coverage` — no names, no ids, no record stubs),
over the same bearer token, signature, nonce and access log as the artisan lookup, and draws them as a
separate row that is never added to its own. It does not need the identity flag or the Aadhaar key.
Unset or unreachable, the map draws this portal's figures and says the other could not be reached.
Secrets go to the GitHub Actions secrets **and** the box `.env`.

| Variable | Required | Default | Secret | Notes |
|---|---|---|---|---|
| `CROSS_PORTAL_COVERAGE_ENABLED` | No | **`false`** | No | Set on BOTH servers. Also needs `CROSS_PORTAL_TOKEN` (above) on both and `FIELD_REPOSITORY_API_URL` here. |
| `FIELD_REPOSITORY_WEB_URL` | No | — | No | The documentation portal's web address, e.g. `https://<docs-domain>`, for the district panel's "Open in Field Repository" link. Unset: no link. |

### Cross-portal craft feed for KalaVigyan — shipped OFF

KalaVigyan reads every craft this portal holds from `GET /api/cross-portal/peer/crafts`: ACTIVE,
LEGACY and MERGED crafts, the categories and sub-categories, the shared codes and the spellings. The
call carries the shared bearer token and a nonce, the answer is signed, and each call is written to
`CrossPortalAccessLog` as `CRAFT_FEED`. The feed holds no personal data, so it needs neither
`CROSS_PORTAL_IDENTITY_ENABLED` nor `AADHAAR_FINGERPRINT_KEY`. Off, or the token missing or shorter
than 32 characters: the route answers 404. What it sends: [CRAFTS.md](CRAFTS.md#the-peer-craft-feed).

| Variable | Required | Default | Secret | Notes |
|---|---|---|---|---|
| `CROSS_PORTAL_CRAFT_FEED_ENABLED` | No | **`false`** | No | The switch. Also needs `CROSS_PORTAL_TOKEN` (above), the value KalaVigyan holds. Set it on BOTH portals; the Field Repository has the same switch. Deployed from the Actions **variable** of the same name by the "Pin the craft feed switch" step (`true`/`false`; unset leaves the value `BACKEND_ENV` gives, or the default). |

### Field voices for KalaVigyan — shipped OFF

KalaVigyan reads this portal's transcripts and craft images from three signed peer routes,
`GET /api/cross-portal/peer/field-voices`, `.../field-voices/transcripts` and `.../field-voices/images`,
with the same bearer token, nonce and signature as the craft feed. Each call writes one
`CrossPortalAccessLog` row (`FIELD_VOICES_STATE`, `FIELD_VOICES_TRANSCRIPTS` or `FIELD_VOICES_IMAGES`).
While the switch is on, the queue worker refreshes the `FieldVoiceItem` ledger every 15 minutes and
stores metadata-free image copies under `field-voices/<sha256>.<ext>` in the media bucket. Off, or
the token missing or shorter than 32 characters: the routes answer 404 and the worker does nothing.
What leaves and how an admin withdraws it: [FIELD_VOICES.md](FIELD_VOICES.md).

| Variable | Required | Default | Secret | Notes |
|---|---|---|---|---|
| `CROSS_PORTAL_FIELD_VOICES_ENABLED` | No | **`false`** | No | The switch. Also needs `CROSS_PORTAL_TOKEN` (above); not the identity switch or the Aadhaar key. Set it on BOTH portals; the Field Repository has the same switch. Deployed from the Actions **variable** of the same name by the "Pin the field voices settings" step (`true`/`false`; unset leaves the value `BACKEND_ENV` gives, or the default). |
| `FIELD_VOICES_RIGHTS_HOLDER` | No | — | No | The rights holder named on every image, at most 200 characters, with no quote, backslash, dollar or backtick. Unset: the images route answers 404 and no copies are made. Deployed from the Actions **variable** of the same name by the same step (unset changes nothing). |

### AI-drafted interview answers (C28) — shipped OFF

| Variable | Required | Default | Secret | Notes |
|---|---|---|---|---|
| `AI_ANSWER_DRAFTS_ENABLED` | No | **`false`** | No | Lets a researcher draft a section's unanswered questions from the interview's transcript. Drafts are inert until a person accepts or edits the section; accepted answers carry `answerOrigin` `MACHINE_SUGGESTED` / `MACHINE_SUGGESTED_EDITED`, are labelled "Machine-suggested" on screen and in every export. Runs on the researcher's own AI key or the deployment's (the keys above). Off: every `/api/questionnaire/*/drafts` route answers 404. |
| `QUESTIONNAIRE_V2` | No | **`false`** | No | The shared questionnaire (UNIFY_2026-10-21.md): sessions, takes, coverage, answers and the inbox under `/api/questionnaire`. While false every v2 route answers 404 (except `GET /api/questionnaire/config`, which says so) and the forms and old routes behave as before. Leave it off until the owner switches designer-portal on. |
| `QUESTIONNAIRE_MIN_ANDROID_VERSION_CODE_FOR_CREATE` | No | unset | No | Once every active Android device runs the new build (`GET /api/admin/app-versions` shows `accountsBelow`), set this to that build's **versionCode**. A session create from a lower `X-App-Version-Code`, or an Android build that sends none, then gets `503` + `Retry-After: 86400` and the update banner; its queued clips are always accepted. The version name is never compared. |
| `QUESTIONNAIRE_MIN_WEB_VERSION_CODE_FOR_CREATE` | No | unset | No | The same for the web, compared with the web's build number. A web request that sends no code is never refused (the page ships with the server). |

### Not read by `config.py`

| Variable | Read by | Required | Default | Secret | Notes |
|---|---|---|---|---|---|
| `ADMIN_EMAIL` | `backend/scripts/seed_admin.py` | No | `admin@example.com` | No | First email/password admin, so you can log in before Google OAuth exists. **Created with a temporary password** (since 2026-10-09): the account carries `mustChangePassword`, and the API answers it `401` with `X-Password-Change-Required: 1` outside the change-password allow-list until it has chosen its own. Re-running the script never touches an existing `ADMIN_EMAIL` account — it resets only the master admin, the `MASTER_ADMIN_EMAIL` account, which is exempt from that refusal. |
| `ADMIN_NAME` | same | No | `Repository Admin` | No | |
| `ADMIN_PASSWORD` | same | Only for the script, which refuses to run without it | — | **Yes** | A shared secret, so it is written as a TEMPORARY password to both seeded accounts and each first sign-in replaces it. Running the script again with a new value resets the master admin's password and ends its sessions; no other account changes. |
| `PROVISION_PASSWORD` | `backend/scripts/provision_account.py` | Only for that script's password mode | — | **Yes** | The password of the one account the operator script creates (from `backend/`: `python -m scripts.provision_account`; a dry run until `--apply`). Read from the environment and from nowhere else — the script takes no flag for it, since a command line lands in shell history — and never printed. The account is created with `mustChangePassword` unless `--no-must-change` is given. Leave it unset for `--google-only`, which refuses to run while it is set: that mode creates no account, only an ACTIVE allow-list row at `--role`, and the person's first Google sign-in creates the account at that tier. Set it for one run and unset it after. [PERMISSIONS.md](PERMISSIONS.md) §1.2. |
| `SUPABASE_REST_URL` | nothing today | No | — | No | **Unused, and staying that way.** Left from the pre-2026-08-22 deployment at today's provider. Nothing in this repository reads any of these three: the application consumes exactly one thing from its database host — the PostgreSQL DSN — and none of the provider's HTTP APIs (whose web-facing roles were revoked outright; see "The database" above). They cost nothing to leave and would cost a reader a search to explain if deleted silently; delete them the next time `backend/.env.example` is revised. |
| `SUPABASE_PUBLISHABLE_KEY` | nothing today | No | — | No | Same. Anon/publishable key. |
| `SUPABASE_SECRET_KEY` | nothing today | No | — | **Yes** | Same. Service-role key; a value from the pre-2026-08-22 project sitting in an old `.env` is that dead project's, not today's — rotate at the provider and remove it wherever found. |

---

## Frontend — Next.js (`frontend/.env.local`, or the Vercel dashboard)

**Six** variables are read by application code, and **all of them are public** (see rule 1 above):
`NEXT_PUBLIC_API_URL`, `NEXT_PUBLIC_GOOGLE_CLIENT_ID`, `NEXT_PUBLIC_MAPTILER_API_KEY`, and since
2026-10-10 `NEXT_PUBLIC_MICROSOFT_CLIENT_ID`, `NEXT_PUBLIC_MICROSOFT_TENANT` and
`NEXT_PUBLIC_YAHOO_CLIENT_ID` (`lib/oidcSignIn.ts`). A seventh,
`NEXT_PUBLIC_APP_URL`, is documented here because the **backend** reads it — no frontend code does.

Re-verify the list rather than trusting it, since a new page can add one at any time:

```bash
grep -rhoP "process\.env\.[A-Z_0-9]+" frontend/app frontend/components frontend/lib \
  frontend/next.config.ts | sort -u
```

As of 2026-07-27 that returns exactly those three plus `NODE_ENV` (in `next.config.ts`). The
Playwright scripts additionally read three `PW_*` variables from the shell, but they are never
bundled.

| Variable | Required | Default in code | Local value | Production value | Secret | Notes |
|---|---|---|---|---|---|---|
| `NEXT_PUBLIC_API_URL` | **Yes** in production | `http://localhost:8000` | `http://localhost:8000` | `https://d3ekigkotd1xa2.cloudfront.net` | No | **ORIGIN ONLY.** `lib/api.ts` appends `/api` itself, so a trailing `/api` or `/` makes every request 404. Must be `https://` in production or the browser blocks it as mixed content. |
| `NEXT_PUBLIC_APP_URL` | No (frontend) | n/a — **no frontend code reads it** | `http://localhost:3000` | your Vercel/custom domain | No | Shares its name with the backend variable so one `.env` can feed both; only the backend (`config.py`) actually reads it. Setting it in Vercel changes nothing today — it is there so the value stays in sync with the backend and with `BACKEND_CORS_ORIGINS`. |
| `NEXT_PUBLIC_GOOGLE_CLIENT_ID` | No | none | blank | Google web client ID | No | Blank hides the Google button and leaves email/password login. Must equal the backend's `GOOGLE_CLIENT_ID`, and the origin must be an "Authorized JavaScript origin" on that client or GSI returns 403. |
| `NEXT_PUBLIC_MAPTILER_API_KEY` | No | none | blank | MapTiler key | No (restrict by domain) | Blank ⇒ the map coordinate picker degrades to manual latitude/longitude entry. Never blocks data entry. |
| `NEXT_PUBLIC_MICROSOFT_CLIENT_ID` | No | none | blank | the Entra app's client ID | No | Blank ⇒ **no** "Continue with Microsoft" button at all. Must equal the backend's `MICROSOFT_CLIENT_ID`, and `https://<this domain>/login/callback` must be a **Web** redirect URI on that registration. Set it only once the backend has the client ID and the secret, or the button signs nobody in. |
| `NEXT_PUBLIC_MICROSOFT_TENANT` | No | `common` | blank | as the backend's `MICROSOFT_TENANT` | No | The tenant segment of the authorize URL. Anything but `common`, `organizations`, `consumers` or a tenant ID hides the Microsoft button. |
| `NEXT_PUBLIC_YAHOO_CLIENT_ID` | No | none | blank | the Yahoo app's client ID | No | Blank ⇒ **no** "Continue with Yahoo" button. Must equal the backend's `YAHOO_CLIENT_ID`; `https://<this domain>/login/callback` must be the app's redirect URI. |

On Vercel the first three must exist as **Encrypted** variables (the three sign-in ones too, once the
owner registers the apps — Production at least, and Preview only if a preview domain is registered as
a redirect URI), on Production, Preview and Development,
and `NEXT_PUBLIC_APP_URL` need not exist there at all, because nothing in the bundle would use it.
~~They do; it is not set.~~ Measured 2026-10-09, the Preview copies of the three were Sensitive and
`NEXT_PUBLIC_APP_URL` was present (Sensitive on Production and Preview). Production was unaffected,
and the inventory and the agreed clean-up are in [DEPLOYMENT_VERCEL.md](DEPLOYMENT_VERCEL.md) §2.
Never re-create any of them as **Sensitive** — see rule 3 above. That mistake does not surface
as a failed build or a failed deploy; it surfaces as a live site that cannot authenticate, days
later, with every error message pointing at Google or the backend instead.

There are no server-side environment variables in the frontend: no server actions, and nothing reads
a non-`NEXT_PUBLIC_` value. There is one route handler, `app/login/callback/route.ts`, the Microsoft
and Yahoo redirect URI: it reads only the request's query and redirects (to `/login` with the answer in
the fragment, or to the Android app's scheme for a `state` the app minted).

`frontend/scripts/pw-smoke.mjs` (a Playwright smoke script, never bundled into the app) reads
`PW_BASE` (default `http://localhost:3000`), `PW_EMAIL` (default `admin@example.com`) and
`PW_PASSWORD` (no default) from the shell.

---

## Android (`android/local.properties`)

Gradle properties, not environment variables — one line, gitignored.

| Property | Required | Default | Secret | Notes |
|---|---|---|---|---|
| `apiBaseUrl` | No | `https://d3ekigkotd1xa2.cloudfront.net/api/` (compiled into `BuildConfig.DEFAULT_API_BASE_URL`) | No | Note this one **does** include the trailing `/api/` — the opposite of the web variable. Emulator: `http://10.0.2.2:8000/api/`. Physical device on your LAN: `http://192.168.1.x:8000/api/`, with the backend started as `--host 0.0.0.0`. |

| `releaseKeystore` | For a **distributable** release | none | No (the path) | Absolute path to the release keystore, which lives **outside this repository**. A relative path is resolved against `android/`. With this absent the release build is unsigned, which is the correct behaviour for a clean checkout and for CI — an unsigned APK fails loudly at install time instead of quietly looking shippable. |
| `releaseKeystorePassword` | With the above | none | **Yes** | Store password. Also the key password unless `releaseKeyPassword` is set. |
| `releaseKeyAlias` | With the above | none | No | `designrepo` for this project's key. |
| `releaseKeyPassword` | No | the store password | **Yes** | Only needed for a keystore whose key uses a different password from the store. |
| `debugSignRelease` | No | `false` | No | Signs a release build with the **debug** keystore for on-device testing. That keystore ships with every Android SDK, so the result is not distributable. **A configured `releaseKeystore` always wins over this flag** — see the ordering comment in `buildTypes.release`, because this flag is the kind a developer sets once and forgets. |

Each also reads from the environment for CI: `ANDROID_RELEASE_KEYSTORE`,
`ANDROID_RELEASE_KEYSTORE_PASSWORD`, `ANDROID_RELEASE_KEY_ALIAS`, `ANDROID_RELEASE_KEY_PASSWORD`.

**Microsoft and Yahoo sign-in** (since 2026-10-10, `data/OidcSignIn.kt`). Public values, compiled
into `BuildConfig`; each provider's button is drawn only when its client ID AND `oidcRedirectUri` are
set. Read from `local.properties` or, for CI, the environment variable named in brackets —
`publish-android.yml` passes the repository **variables** (Settings → Secrets and variables → Actions
→ Variables) of those names.

| Property | Required | Default | Secret | Notes |
|---|---|---|---|---|
| `microsoftClientId` (`MICROSOFT_CLIENT_ID`) | No | blank | No | The backend's `MICROSOFT_CLIENT_ID`. |
| `microsoftTenant` (`MICROSOFT_TENANT`) | No | `common` | No | The backend's `MICROSOFT_TENANT`. |
| `yahooClientId` (`YAHOO_CLIENT_ID`) | No | blank | No | The backend's `YAHOO_CLIENT_ID`. |
| `oidcRedirectUri` (`OIDC_REDIRECT_URI`) | With either | blank | No | The web app's callback, e.g. `https://designer-repository.vercel.app/login/callback` — the same URI the providers hold for the web. The browser tab returns there and the route hands the code to the app on `com.designprototype.workshop.signin://oidc/callback` (AppAuth's receiver, `AndroidManifest.xml`). |

**The signing key is the one secret in this project that cannot be rotated.** Everything else here can
be reissued: a token, a database password, an API key. An Android signing key cannot — Android
identifies an app by its signature, so an update signed with a different key is refused by every
device that has the old one, and the only recovery is for each user to uninstall and reinstall, losing
whatever the outbox had not yet synced. Created 2026-08-23, RSA 4096, valid to 2054, certificate
SHA-256 `c372b4b6275aa2accbcb098af198bae3027eca9a90c08c5df54a4143343bfb49` (a fingerprint is public
information — it is in every copy of the APK). Back up the keystore file and its password somewhere
that survives this laptop.

The Google web client ID is compiled in from `android/app/build.gradle.kts`
(`GOOGLE_WEB_CLIENT_ID`), not supplied via a property.

---

## Local infrastructure (`docker-compose.yml`)

Fixed values, listed so nothing looks mysterious. Change them only if you also change
`backend/.env`.

| Service | Setting | Value |
|---|---|---|
| postgres | `POSTGRES_USER` / `POSTGRES_PASSWORD` / `POSTGRES_DB` | `postgres` / `postgres` / `design_workshop`, published on host port **55432** |
| minio | `MINIO_ROOT_USER` / `MINIO_ROOT_PASSWORD` | `minioadmin` / `minioadmin`, API on **9000**, console on **9001**. The image is Silo (`docker.io/pgsty/silo`), a maintained fork of MinIO, since 2026-10-09; the service keeps its name |
| create-bucket | — | one-shot job creating the public-download bucket `design-workshop` |

---

## Repository automation (GitHub Actions secrets)

Set at **Settings → Secrets and variables → Actions**. Never in a file.

| Secret | Used by | Required | Secret | Notes |
|---|---|---|---|---|
| `EC2_HOST` | `deploy-backend.yml` | Yes | No | Elastic IP of **this portal's** API box: `13.206.216.18` (instance `i-0e091ca8e6b417b52`, tagged `designrepo-api`). `15.207.145.174` is the field repository's box and must never appear here. |
| `EC2_SSH_KEY` | `deploy-backend.yml` | Yes | **Yes** | Private `.pem` contents for **this portal's** key pair `designrepo-deploy` — the file is `infra/terraform/designrepo-deploy.pem`. The sibling `fieldrepo-deploy.pem` opens the *other* product's box, and pasting it together with the *other* IP is the pair that deploys successfully onto the wrong machine. See the banner at the top of [CI.md](CI.md) before you set either of these two. |
| `BACKEND_ENV` | `deploy-backend.yml` | Yes | **Yes** | The **entire** `backend/.env` file. Piped to the box over SSH — never echoed to logs. This is where you edit `BACKEND_CORS_ORIGINS` for production. |
| `DATABASE_URL` | `backup-db.yml` | Yes | **Yes** | Added 2026-09-03. The **session-pooler** DSN for the production database — *not* the transaction pooler, for the same reason migrations need session mode: `pg_dump` holds one connection open across the whole dump and sets session state on it. Read by the nightly backup job and by nothing else; the running application never sees this secret (its DSN arrives inside `BACKEND_ENV`). Its own name is `DATABASE_URL` because that is what `pg_dump` is handed, not because anything shares it. |
| `AWS_BACKUP_ACCESS_KEY_ID` | `backup-db.yml` | Yes | **Yes** | Added 2026-10-17. The `designrepo-backup-writer` IAM user's access key (`aws_iam_user.backup_writer` in `infra/terraform/backups.tf`). It can add a dump under `backups/designer-portal/` and list that prefix; it cannot read, delete or touch `media/`. SSM keeps a copy at `/iit/designer-portal/backup-writer-*`. It replaces `AWS_MEDIA_ACCESS_KEY_ID` / `AWS_MEDIA_SECRET_ACCESS_KEY` (2026-09-03 to 2026-10-17), which held the API's own key. Since 2026-10-17 they hold a copy of the backup-writer key so the workflow still on main keeps working; delete both once this is on main, and never copy them into the box `.env` as the media key (uploads would fail). **Deliberately NOT `AWS_ACCESS_KEY_ID`** — see the row below. |
| `AWS_BACKUP_SECRET_ACCESS_KEY` | same | Yes | **Yes** | The matching secret key. **The reason these two are separate secrets rather than a reuse of `AWS_ACCESS_KEY_ID`/`AWS_SECRET_ACCESS_KEY`:** that pair belongs to `designrepo-ci-sg`, whose inline policy allows exactly two security-group calls on one group ARN and nothing else in the account. It is handed to a deploy step that **opens port 22**, so it is the one credential in this repository that must never be widened; giving it `PutObject` to save a secret would trade the whole point of its narrowness for a copy-paste. |
| `VERCEL_TOKEN` | `deploy-frontend.yml` | Yes | **Yes** | Vercel → Account Settings → Tokens. Must be scoped to the **team** owning `designer-repository`, not a personal account, or the CLI 403s. The only genuinely sensitive one of the three. Absent, stage 2 skips with instructions rather than failing. |
| `VERCEL_ORG_ID` | same | Yes | No | `team_pcTf4Alb2DCIwq2IZcdu00dS`. An identifier, not a credential. Both products live in this one team, so it is the one Vercel value that is the same either way — and therefore the one that cannot warn you. |
| `VERCEL_PROJECT_ID` | same | Yes | No | `prj_uRYcc64FRwcrkvMDZg9Gp7ZEtCoc` — Vercel project **`designer-repository`** — the owner confirmed the production target on 2026-08-23, and `designer-repository.vercel.app/login` answers 200 while `designer-repository.vercel.app/login` answers 404. THE ID ITSELF IS UNVERIFIED against that project: it is what `vercel link` wrote into this checkout's `frontend/.vercel/project.json`, which records `projectName: designer-repository`. An identifier, not a credential, but it is the **deploy target**: `prj_EzXN8hhGKpMciFBrZRdxpcgUUzN0` is the *field repository's* project, and publishing there does not fail — it succeeds, replacing another product's live site with this one's build. Never put that value in this repository. |
| `SUPABASE_KEEPALIVE_URL` / `SUPABASE_DATABASE_URL` | `keep-supabase-active.yml` → `scripts/keep-supabase-active.mjs` | `SUPABASE_DATABASE_URL` is set; the other is an optional override | **Yes** | **Live again as of 2026-09-02** — dormant from 2026-08-22 until then, while the provider of that era suspended idle compute on its own. The provider hosting production today *pauses* a free-tier project after a stretch of inactivity, which is the exact case the nightly ping was built for, so the move restored the two `schedule:` lines and set the secret (the session DSN; the script rewrites the port itself). See [The database](#the-database-what-is-required-and-where-it-runs-today). |
| `SUPABASE_KEEPALIVE_NO_REWRITE` | same | No | No | `"true"` disables the script's `:5432 → :6543` rewrite. Leave it unset: the rewrite matches the `.pooler.supabase.com` host suffix, which is what the secret above names, and the ping belongs on the transaction port where it cannot occupy one of the session pool's 15 slots. **This is the script's own rewrite**; the equivalent in `backend/app/core/db.py` was removed on 2026-08-22 and is deliberately not coming back. |
| `SUPABASE_DB_SSL` | same | No | No | `"false"` disables TLS for the keep-alive connection; any other value keeps SSL on. Leave it unset. |

**The two secret inventories in this document disagreed, and the disagreement is settled.** An
undated `gh secret list` quoted in a workflow header used to be cited here as finding `BACKEND_ENV`,
`EC2_HOST` and `EC2_SSH_KEY` **and nothing else**, which would have meant `deploy-frontend.yml` was
silently skipping on every push. **Re-run 2026-09-02**: eighteen repository secrets exist, including
all three `VERCEL_*` rows above, the five `ANDROID_*` signing secrets, the four `AWS_*` values, and
`SUPABASE_DATABASE_URL` (added that day for the keep-alive). The old inventory was stale, its
"nothing else" clause wrong; the rows in this table stand. **Three more were added on 2026-09-03**
for the nightly backup — `DATABASE_URL`, `AWS_MEDIA_ACCESS_KEY_ID` and `AWS_MEDIA_SECRET_ACCESS_KEY`,
tabulated above — so the 2026-09-02 count is itself now a historical number rather than the current
one. That is the rule working rather than failing: never quote an undated inventory as present-tense
evidence, and date every count you do take — re-run `gh secret list --repo <this repo>` and write the
date beside the answer.

The `NEXT_PUBLIC_*` values are deliberately **not** in this table. They live in the Vercel project
and `vercel pull` fetches them into the runner at build time, so the Environment Variables screen
stays their single source of truth and nobody has to keep the same value correct in two places.

Terraform (`infra/terraform/`) additionally reads `AWS_ACCESS_KEY_ID` / `AWS_SECRET_ACCESS_KEY`
from your shell — use an IAM admin user's key pair, never root keys. `terraform.tfstate` and
`*.tfvars` are gitignored because they contain the generated media access key.

---

## Quick triage

| Symptom | Almost always |
|---|---|
| Green pipeline, live site, and **nobody can log in** — Google says `invalid_client`, password login fails too | A `NEXT_PUBLIC_*` variable in Vercel is typed **Sensitive**, so `vercel pull` never gave it to the build and Next.js inlined `undefined`. Grep the live bundle before touching Google: [DEPLOYMENT_VERCEL.md §2.2.1](DEPLOYMENT_VERCEL.md) |
| Requests go to `http://localhost:8000` from the deployed site | Same cause — `NEXT_PUBLIC_API_URL` never reached the build, so `lib/api.ts`'s local fallback got compiled in |
| Every page loads but all lists are empty and login fails with 404 | `NEXT_PUBLIC_API_URL` has a trailing `/api` or `/` |
| Requests never leave the browser; console says "Mixed Content" | `NEXT_PUBLIC_API_URL` is `http://` on an `https://` page |
| "blocked by CORS policy" but curl works | The origin is missing from `BACKEND_CORS_ORIGINS`, or the backend wasn't restarted |
| Env change in Vercel had no effect | `NEXT_PUBLIC_*` is compiled in — redeploy without the build cache. If a fresh redeploy *still* has no effect, the variable is typed Sensitive and the build never receives it |
| Backend won't start | A required variable is missing: `DATABASE_URL`, `JWT_SECRET`, `AWS_ACCESS_KEY_ID`, `AWS_SECRET_ACCESS_KEY`, `AWS_S3_BUCKET`, `MASTER_ADMIN_EMAIL` |
| `EMAXCONNSESSION` / `EMAXCONN` in the logs | `DATABASE_CONNECTION_LIMIT` raised, or more than one uvicorn worker; keep 1 web worker + the separate queue service |
| Works on Wi-Fi, fails on mobile data | An IPv4-only host slipped in — use the CloudFront and `s3.dualstack.…` hostnames |
| Google button missing, or GSI returns **403** | `NEXT_PUBLIC_GOOGLE_CLIENT_ID` blank, or the origin is not an Authorized JavaScript origin. A **401 `invalid_client`** is a different fault — see the first row |
| Transcripts stay empty | No STT key set (`ELEVENLABS_API_KEY` / `DEEPGRAM_API_KEY` / `OPENAI_API_KEY`), or the queue worker isn't running. Check the Settings hub's provider panel first: it shows which keys are actually resolvable, through the same lookup the chain uses |
| Transcripts are slow but do arrive | Working as designed. Transcription waits for the box to be idle and backs off behind a growing cooldown after a provider 429s — a throttled clip is requeued **without** spending an attempt |
| A provider key was added in the Settings hub and nothing changed | It should take effect immediately with no restart. If it did not, the value is in `.env` rather than `ManagedSecret`, and `.env` is only the fallback — but `.env` needs a restart because `get_settings()` is `@lru_cache`d (rule 2) |
| `/docs` 404s after a deploy | Correct. `BACKEND_EXPOSE_DOCS` defaults to `false`; set it `true` locally |
| A demoted user still has their old privileges | For at most `AUTH_USER_CACHE_TTL_SECONDS` (5 s), and only if the demotion happened in a *different* process — `psql`, the seed script. A demotion through the API invalidates immediately. `AUTH_USER_CACHE_ENABLED=false` removes the window entirely |
| `prisma generate` dies with `UnicodeEncodeError: 'charmap' codec can't encode characters in position …` | **Set `PYTHONUTF8=1`.** See below — this one is worth its own section, because the failure names neither the file nor the cause |
| `prisma generate` dies with `Error: spawn prisma-client-py ENOENT` | The venv's `Scripts` directory is not on `PATH`. The Node CLI spawns the Python generator as a sibling executable, so `python -m prisma` alone is not enough: prepend `backend/.venv/Scripts` to `PATH` for the call |
| A route 500s with `Field does not exist in enclosing type` or `db.<model>` raises `AttributeError` | The generated client is behind `schema.prisma`. Regenerate — and if that fails, it is one of the two rows above |

---

## Regenerating the Prisma client on Windows

**`PYTHONUTF8=1` IS REQUIRED, AND WITHOUT IT REGENERATION IS NOT MERELY AWKWARD — IT IS IMPOSSIBLE.**

```bash
cd backend
PATH="$PWD/.venv/Scripts:$PATH" PYTHONUTF8=1 .venv/Scripts/python.exe scripts/generate_prisma_client.py
```

`scripts/generate_prisma_client.py` runs exactly `prisma generate --schema prisma/schema.prisma` and
then adds `from __future__ import annotations` to the generated `types.py`. That line is what makes
the client importable in seconds on Python 3.14 and later rather than in the ten-plus minutes this
machine used to spend (or a `MemoryError`); [INVARIANTS.md §5](INVARIANTS.md) has the measurements and
the cause. It then
moves the TypedDicts to `types.pyi` (editors and type checkers read it) and leaves a small runtime
`types.py`, which takes ~1.4 GB out of every process that imports the client. A bare
`prisma generate` still works, and gives you the slow, heavy client; `tests/test_import_footprint.py`
fails on it.

`prisma/generator/generator.py` writes the packaged schema with `pathlib.write_text()` and no
`encoding=`, so it encodes at the **locale default** — cp1252 on a standard Windows install.
`prisma/schema.prisma` contains `─` (U+2500) and `▶` (U+25B6) in its comment banners, and cp1252 can
encode neither. Every run dies with a character offset and no mention of the schema, the encoding or
the characters involved.

**Why this is written down rather than left to be rediscovered.** It cost this repository a
**CRITICAL** finding. The client froze at its last successful generation while `schema.prisma` went
on being edited; four models and three columns drifted out of the client; eleven endpoints were dead
on the wire and the AI-verb daily cap could not count at all — and none of it was visible, because a
suite of 2000+ tests that never drives those endpoints against a database stayed green throughout.
A build step that fails only on some machines, for a reason its error message does not name, drifts
silently until something downstream is already broken.

Two things that follow:

* **Do not "fix" the schema by removing the box-drawing characters.** They are in comments that
  explain the model, the next non-ASCII character to arrive would reintroduce this, and the actual
  defect is the missing `encoding=` upstream. `PYTHONUTF8=1` addresses the cause for every character,
  not just the two that happen to be there today.
* **Regenerate with no test run in flight.** It rewrites files inside `site-packages/prisma/` that a
  running `pytest` is importing, which produces an inexplicable red build in somebody else's lane.

**Check it worked** rather than trusting the exit code — compare the schema's models against the
client's classes; they must be equal in number and name:

```bash
python -c "import re; s=set(re.findall(r'^model (\w+)', open('prisma/schema.prisma',encoding='utf-8').read(), re.M)); c=set(re.findall(r'^class (\w+)\(', open('.venv/Lib/site-packages/prisma/models.py',encoding='utf-8').read(), re.M)); print(len(s), len(c), sorted(s-c))"
```

---

## How this document is kept true

There is exactly one source for the backend list: **`backend/app/core/config.py`**. Everything else in
this file is prose about those names. So the maintenance procedure is a set difference, and it takes
one command:

```bash
# Every variable config.py reads. Diff this against the tables above — anything in the output
# that is not in this document is undocumented, and anything documented that is not in the
# output has been deleted from the code.
grep -oP 'alias="\K[A-Z_0-9]+' backend/app/core/config.py | sort
```

| Claim class | Kept true by |
|---|---|
| The backend variable list is complete | The command above. Run it after any change to `config.py`. |
| The frontend variable list is complete | The `grep` in the Frontend section, which is dated. |
| Defaults | The `Field(default=…)` in `config.py`. **One variable reads a value as unset** and is called out in a blockquote: `ELEVENLABS_STT_MODEL`, where the retired `scribe_v1` runs the default. If another such case appears, it needs the same treatment — a table cell cannot express "this value is not what runs". |
| `SCALE_*` and the AI-feature keys | Owned elsewhere: `backend/app/scale/README.md` and [AI_FEATURES.md](AI_FEATURES.md). This file lists the names only, so it stays a complete index without becoming a second source of truth. |
| GitHub Actions secrets | `.github/workflows/*.yml`. `grep -ho 'secrets\.[A-Z_]*' .github/workflows/*.yml \| sort -u` is the equivalent set difference. |
| `VERCEL_PROJECT_ID` / `VERCEL_ORG_ID` | `checkVercelIds` in `docs/tools/check-docs.mjs`, which ties this table's two rows to [CI.md](CI.md) §2 and to `.github/workflows/deploy-frontend.yml`'s header, and confirms them against `frontend/.vercel/project.json` when a checkout has one. Added 2026-08-22 because this table survived the wave that corrected the other three, still handing the reader the *field repository's* project id and calling it harmless. Any *other* `prj_`/`team_` id — a typo, or one copied out of an old dashboard link — is caught by `checkSiblingIdentity`'s shape rule, which runs over every tracked file rather than these three. |
| §4's infrastructure table | `checkSecondRegister` in `docs/tools/check-docs.mjs` compares it row by row with [CI.md](CI.md) §0's register, which is the one place these facts are meant to be established. Rows only this table carries (Google OAuth, the systemd units) are declared there; a new row that is in neither list fails, and so does a filled-in CloudFront cell while the question in §4 is still open. Added 2026-08-22, when the two tables were already disagreeing about CloudFront and inverting this one's S3 row produced no finding at all. |
| Vercel variables | The Vercel dashboard — **UNVERIFIED from this repository**. `vercel env ls production` is the check, and rule 3 (Encrypted, never Sensitive) is the thing it exists to catch. |

**Review triggers:** `backend/app/core/config.py`, `backend/.env.example`, any new `process.env.`
reference under `frontend/`, a new workflow secret, or a script under `backend/scripts/` that reads a
variable of its own — the "Not read by `config.py`" table is the only index of those, and
`grep -n "getenv\|environ\|_ENV = " backend/scripts/*.py` is its set difference.

**Known unverified:** every value stated as a *production* value — the bucket name, the region, the
CloudFront hostname, the Vercel org and project ids — is recorded from a deployment, not read from
code. They are correct as of 2026-07-27 to the extent the deployment has not changed under them.

## Cross-portal search and identity are ON in production (since 5 Nov 2026)

Both boxes run with `UNIFIED_SEARCH_ENABLED=true`, `CROSS_PORTAL_IDENTITY_ENABLED=true`,
`CROSS_PORTAL_SEARCH_ENABLED=true` and `CROSS_PORTAL_COVERAGE_ENABLED=true`, verified end to end with
signed peer calls in both directions. This box also carries the Field Repository's addresses, `FIELD_REPOSITORY_API_URL=https://d2b34i3e92al6i.cloudfront.net/api` and `FIELD_REPOSITORY_WEB_URL=https://field-repository.vercel.app`. `CROSS_PORTAL_TOKEN` is the GitHub
Actions secret `CROSS_PORTAL_TOKEN` (the same value in both repositories) and the SSM SecureString
`/iit/shared/cross-portal-token`. Embeddings stay off.

`deploy-backend.yml` rewrites `.env` from `BACKEND_ENV` on every release, so the step *Pin cross-portal
search and identity* appends these lines afterwards (delete, then `printf`, then a `grep` check, the way
the CORS origins are pinned). The token is piped from the secret over SSH and never appears on a command
line. A release without the `CROSS_PORTAL_TOKEN` secret stops before it boots, rather than switching
the Field Repository off.
