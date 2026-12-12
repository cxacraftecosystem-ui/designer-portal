# Docker

Containers for local development: the two application images, and the profile-gated Compose
stack that runs them next to PostgreSQL 17, an S3-compatible object store (Silo, a maintained fork of
MinIO — the service is still called `minio`) and (optionally) Redis 8.

Production does **not** use any of this. The API runs from a systemd unit on a single EC2
t3.medium (since 2026-10-10) behind nginx behind CloudFront (`docs/ARCHITECTURE.md`), and the web app is built by
Vercel's own pipeline (`docs/DEPLOYMENT_VERCEL.md`). These images exist so the whole stack can be
brought up on one machine, and so there is a tested answer ready the day either of those two
hosts has to change.

---

## The one rule

**`backend/.env` is the production environment. It must never reach a container.**

It is not a template — it is the live configuration, holding the production database URL, the real JWT
signing secret, and the AWS keys for the bucket with every researcher's uploaded media. A
container started on those values would be reading and writing real records from a sandbox nobody
is monitoring.

```bash
docker compose run --rm --env-file backend/.env api      # never
docker compose --env-file backend/.env up                # never
```

Three things stand in the way. Know all three, because a guard you cannot name is one you will
eventually work around:

| # | Guard | Catches |
|---|-------|---------|
| 1 | `.dockerignore` excludes `**/.env` from the build context | A `COPY` baking credentials into an image layer, where `docker history` would show them |
| 2 | `docker/backend/entrypoint.sh` parses `DATABASE_URL` before `uvicorn` is exec'd and refuses a remote host | Exactly the two commands above |
| 3 | Compose passes only the variables named in `docker-compose.yml` | A stray value in an unintended file silently joining the environment |

Guard 2 is the one that actually stops the accident, and it refuses rather than warns — a warning
scrolls past. Its escape hatch (`ALLOW_REMOTE_DATABASE=yes-i-mean-it`) is deliberately something
you have to type out, and it exists for one case: a read-only look at a remote *staging* database.
If you ever use it, leave `MEDIA_QUEUE_WORKER_ENABLED=false`, or a second worker starts draining
the live media queue in parallel with the real one.

Local values live in `.env.docker.example`.

---

## Profiles

The default is a contract. `docker compose up` starts what it has always started, and it does not
build an image or run a Redis you did not ask for.

| Command | Services |
|---|---|
| `docker compose up` | `postgres`, `minio`, `create-bucket` |
| `docker compose --profile api up` | ... + `api` |
| `docker compose --profile web up` | ... + `api`, `web` |
| `docker compose --profile cache up` | ... + `redis` |
| `docker compose --profile full up` | everything that runs |
| `docker compose --profile migrate run --rm migrate` | one-shot; see [Running it](#running-it) |

Profiles compose, so `--profile api --profile cache` is the API next to a Redis.

`api` belongs to the `web` profile as well as its own. That is not a convenience: Compose treats a
`depends_on` pointing at a service no active profile enabled as a hard configuration error, so
`--profile web` on its own would refuse to start at all. Sharing the profile makes it mean "the
web app, and the thing it talks to".

To confirm the default has not drifted:

```bash
docker compose config --services            # postgres, minio, create-bucket. Nothing else.
```

### Startup order

`depends_on` conditions, so the stack settles instead of racing:

```
postgres  (healthy: pg_isready)  ─┐
minio     (healthy: mcli ready)  ─┼─→ api (healthy: /health) ──→ web
create-bucket (exited 0)         ─┘
```

`create-bucket` is waited on with `service_completed_successfully`, not `service_started` — MinIO
being healthy says nothing about whether the bucket exists, and the first media write would 404
against a bucket that does not.

`web` waits for the API to be **healthy**, not merely started: server components render on the
first request, and an API still spawning its Prisma engine turns that into an error page.

Nothing waits on `redis`. That is deliberate, and it is the subject of the next section.

---

## Redis is inert

`--profile cache` starts a Redis. On its own, that changes nothing.

The optional scale layer under `backend/app/scale` is off by default. With no new variables set,
the API never opens a socket to Redis, never imports a Redis client, and declares no dependency on
the container. A `depends_on: redis` would have made the API's startup contingent on an optional
component — the exact coupling the flag design exists to prevent — so there isn't one.

To actually use it, set all three together (they are commented out in `.env.docker.example`):

```bash
SCALE_CACHE_ENABLED=true
SCALE_CACHE_BACKEND=redis
SCALE_REDIS_URL=redis://redis:6379/0
```

A backend of `redis` with no URL, or a URL with the cache switched off, is a configuration that
looks enabled and is not. If the flags are on and Redis is unreachable, the API logs it once and
serves from its in-process fallback rather than erroring.

The URL depends on where you are standing: `redis://redis:6379/0` from inside the compose network,
`redis://localhost:56379/0` from a shell on your machine. The published port follows the same
convention as PostgreSQL's `55432` — offset so it cannot collide with a Redis you already run.

The container holds no volume. A cache with a volume invites being treated as a store of record.
It is capped at 128 MB with `allkeys-lru`, and RDB/AOF persistence is switched off: the
fork-to-snapshot briefly doubles the resident set, which is the one behaviour a 1 GiB production
box cannot absorb, so it is not rehearsed here either.

---

## The images

Both build **from the repository root**, not from their own directory — the backend image needs
`docker/backend/entrypoint.sh` as well as `backend/`, and Docker only reads the `.dockerignore` at
the root of the context. There is one, at the root, governing both builds.

```bash
docker build -f backend/Dockerfile  -t design-workshop-backend:local  .
docker build -f frontend/Dockerfile -t design-workshop-frontend:local .
```

Both are multi-stage and both run as a non-root user. Neither final image contains a compiler,
a package manager's build toolchain, or the source of the stage that produced it.

### Backend

Three stages on `python:3.15.3-slim-trixie` (Debian 13, `PYTHON_VERSION=3.15.3`): `builder` (pip, a C toolchain), `prisma`
(adds Node.js), `runtime` (neither). Node is copied from the official `node:26.15.0-trixie-slim` image — the
major the EC2 box's Prisma CLI runs on — together with `libatomic1`, which Node 26 links against and
trixie-slim lacks; it used to be Debian's own `nodejs` package (18 on bookworm), long past end of
life.

The `prisma` stage is what makes the image work at all, and it is the part worth understanding
before changing anything. `prisma-client-py` ships **no generated code** — the `prisma` package on
PyPI is a generator, and `from prisma import Prisma` raises *"Client hasn't been generated yet"*
until `prisma generate` has written the models into `site-packages/prisma/`. That generator is a
Node program. So Node has to exist somewhere, and this stage is the somewhere; it is discarded
afterwards. At run time the client talks to a standalone **Rust** query engine, not to Node, which
is why the runtime image needs the engine binary and not a JavaScript runtime.

Two details in that stage exist to stop the image being subtly broken rather than obviously so:

- `PRISMA_BINARY_CACHE_DIR` and `PRISMA_HOME_DIR` are pinned **in the build stage**. Left at their
  defaults the engine lands under `$HOME/.cache`, and `$HOME` differs between the root user that
  builds and the unprivileged user that runs — so the engine would be re-downloaded on first
  request, inside a container with no compiler, no guaranteed network and no write access to that
  path.
- The client is generated by `backend/scripts/generate_prisma_client.py`, which adds `from __future__
  import annotations` to the generated `types.py` (without it, importing the client on Python 3.14 and
  later takes many minutes) and then moves its ~180,000 TypedDicts to `types.pyi`, leaving a small runtime
  `types.py`: the declarations cost every importing process ~1.4 GB and nothing at run time reads
  them ([INVARIANTS.md §5](INVARIANTS.md) has the measurements).
- The stage ends with `python -c "from prisma import Prisma"`. A generation failure becomes a
  build failure there, rather than a container that starts and 500s on its first query.
- Only the query engine crosses into the runtime stage. `prisma py fetch` leaves an **81 MB npm
  tree** behind — the CLI, its JavaScript build output, the schema engine, and the same 18 MB Rust
  binary stored twice under two package names. Copying that wholesale would ship Node's payload
  into an image with no Node to run it. The build locates the one binary (by search, not by a
  literal path — the filename carries the platform triple, so a base-image bump to a different
  OpenSSL would silently break a hard-coded one), proves it executes standalone with `--version`,
  and the runtime points `PRISMA_QUERY_ENGINE_BINARY` at it. That variable is checked *first* by
  `prisma-client-py`, ahead of the working directory, the generated client's embedded paths and
  the binary cache — and a wrong path raises `BinaryNotFoundError` naming it, rather than
  attempting the silent re-download an unpinned cache directory invites.

Dependencies are installed from `backend/requirements.lock` — the same pins CI and the EC2 box
install (until 2026-10-09 it read `pyproject.toml`'s ranges and could resolve different versions on
any given day). The lock carries the `dev` extra, as the box's install does, so the image weighs what
the box weighs; the `ai`, `ai-local` and `cache` extras are not in it. It installs the *dependencies*
rather than the project, because `pip install .`
would also copy an `app` package into site-packages without
`app/data/questionnaire_questions.json` — which is not declared as package data — and the
questionnaire seed would fail at run time. The source is copied in as a plain directory instead,
which cannot lose a file.

`ffmpeg` is **not** installed by default. It costs ~180 MB and nothing on the request path needs
it: `pydub` is imported lazily inside the two functions that convert audio, and both degrade with
a clear message when it is absent. For local transcription work:

```bash
docker compose build --build-arg INSTALL_FFMPEG=true api
```

The `HEALTHCHECK` probes **`/health`**, not `/api/health`. The health routes are registered
directly on the FastAPI app, outside the router carrying the `/api` prefix, and nginx proxies `/`
straight through in production — `/api/health` has never existed and returns 404. Probing it would
mark a perfectly healthy container unhealthy forever. `/health` is also the right choice over
`/health/ready`: it answers "is this process serving?" without touching the database, whereas
`/health/ready` 503s whenever the DB is unreachable. A container is not broken because PostgreSQL
is still starting, and marking it unhealthy would take the API down instead of letting the
built-in watchdog reconnect. Point an uptime monitor at `/health/ready`; point Docker at
`/health`. The probe uses `urllib` rather than `curl`, which would be 4 MB of image existing
solely to answer it.

The command is `--workers 1`, always. `--workers 2` puts a supervisor in front of uvicorn that
SIGKILLs a worker failing to answer its ping; on a CPU-starved box a slow request starved that
ping, the worker died mid-flight, and its Prisma query engine was orphaned rather than reaped.
Enough orphans exhausted the connection pooler and every database call started returning 500 while
`/health` stayed green. Scale with replicas, never with `--workers`.

There is no `restart:` policy on the service. The entrypoint's job is to refuse loudly, and a
restart loop would scroll that refusal off the screen every few seconds. A container that stays
dead is one whose logs you read.

### Frontend

Three stages on `node:24-alpine` (the major `engines.node` in `frontend/package.json` names): `deps`
(npm 12, then `npm ci` against the lockfile alone), `builder`, `runtime`. npm 12 is installed over the
image's own npm 11 because it is what every workflow builds with, and it runs a dependency's install
script only when `allowScripts` in `frontend/package.json` approves it; npm 11 would run them all.

`output: "standalone"` is switched on **in the Dockerfile**, not in `next.config.ts`. Vercel's
build errors out when it is set, and Vercel is the real deployment target — so the container turns
it on for the container build only, by rewriting `next.config.ts` into a wrapper that re-exports
the committed config with the one field added. Every redirect, header and image-host rule stays in
force and there is exactly one place they are maintained; a second full config would drift the
moment somebody added a security header to the real one.

Standalone output is what keeps the runtime stage thin: `.next/standalone` contains the server plus
a traced copy of only the `node_modules` actually reached at run time, so the runtime never runs
`npm install` and never carries the build's full dependency tree. It runs `node server.js` —
`next start` is not available, because the Next CLI is not part of the traced bundle.

`NEXT_PUBLIC_*` values are **inlined into the JavaScript bundle at build time**. They are not read
from the container's environment at run time, so putting them in Compose's `environment:` block
would do nothing at all. They arrive as build args, which means changing the API URL requires
`--build`, not a restart. They default to `localhost` rather than to a service name because the
code that reads them executes in the **browser**, which is outside the compose network and cannot
resolve `api`.

Compose interpolates those build args from the same `API_HOST_PORT` / `WEB_HOST_PORT` variables
the `ports:` mappings use, so the bundle always points at the port actually published.

---

## Configuration

Everything is `${VAR:-default}` interpolation, and every default is a working local one. **The
stack runs correctly with no `.env` file at all.**

```bash
cp .env.docker.example .env     # only if you need to override something
```

Compose reads `.env` from the repository root automatically. It is gitignored.

Two defaults intentionally disagree with the application's own:

- `MEDIA_QUEUE_WORKER_ENABLED=false` (the app defaults to `true`). The queue drains real
  transcription and media jobs; opt in when you are testing it.
- `SECURITY_HSTS_ENABLED=false`. Over plain `http://`, HSTS would teach your browser to refuse
  `http://localhost` for two years — for every project on the machine, not just this one.

`AWS_S3_SSE_ALGORITHM` is hard-coded empty rather than made configurable: MinIO has no KMS backend
and rejects the SSE header outright, so a non-empty value fails every API-initiated multipart
upload and there is no correct alternative for this stack.

Note that `pydantic-settings` also reads a `.env` from the process working directory. In the
container that is `/app`, and no `.env` is ever there — but if you bind-mount `backend/` over it,
one would be. Environment variables take precedence over the file, and the entrypoint requires
`DATABASE_URL` to be set in the real environment before it will start at all, so a mounted file
cannot quietly win. Do not rely on that; do not mount it.

### Ports

| Service | Host | Container | Why not the obvious number |
|---|---|---|---|
| api | 8000 | 8000 | Matches `NEXT_PUBLIC_API_URL` everywhere in the repo |
| web | 3000 | 3000 | |
| postgres | **55432** | 5432 | Dodges a locally installed PostgreSQL |
| minio | 9000 / 9001 | 9000 / 9001 | |
| redis | **56379** | 6379 | Same reasoning as PostgreSQL |

`API_HOST_PORT` and `WEB_HOST_PORT` override the first two. Because they also feed the web image's
build args, changing `API_HOST_PORT` needs `--build`.

---

## Running it

```bash
docker compose --profile full up --build

docker compose ps
docker compose logs -f api
curl -s http://localhost:8000/health          # {"status":"ok"}
curl -s http://localhost:8000/health/ready    # adds latencyMs; 503 if the DB is not answering
```

The database starts **empty**. Migrations are not run automatically, and nothing in `up` will run
them: a container that silently migrates is a container that will one day silently migrate the
wrong thing.

```bash
docker compose --profile migrate run --rm migrate       # prisma migrate deploy
docker compose exec -e ADMIN_PASSWORD='<choose one>' api python scripts/seed_admin.py
docker compose exec api python scripts/seed_questionnaire.py
```

`seed_admin.py` refuses to run without `ADMIN_PASSWORD`; it seeds `MASTER_ADMIN_EMAIL` as the
master admin, plus `ADMIN_EMAIL` as a plain admin when the two differ.

**Every password it writes is temporary** (since 2026-10-09). A value typed into an `-e` flag or a
`.env` file is a shared secret, so both seeded accounts carry `mustChangePassword`: the first sign-in
asks for a new password, and until the `ADMIN_EMAIL` account has chosen its own the API answers it
`401` with `X-Password-Change-Required: 1` on everything outside the short allow-list the
change-password screen needs. The account at `MASTER_ADMIN_EMAIL` is the break-glass and is exempt
from that refusal; the screens still ask it. **Re-running the script resets the master admin and
nobody else** — a new temporary password, the flag raised again, and its live sessions ended — and
prints a line saying it left an existing `ADMIN_EMAIL` account alone, where it used to overwrite that
account's password and role.

**Pointing `MASTER_ADMIN_EMAIL` at an address that already has a password account needs this script
first** (since 2026-10-09) — a handover to a colleague who already signs in with a password, say. The
master's Google sign-in makes the account at that address the master admin only when it already is
one or holds no password; any other holds a password that whoever chose it still knows, so the
sign-in answers `409` naming `scripts/seed_admin.py`, changes nothing, and logs the account's id and
role at ERROR. Run the script with the new address in `MASTER_ADMIN_EMAIL`: it takes that account over
— a new temporary password, `MASTER_ADMIN`, every session the old password opened ended — and the
next Google sign-in then finds a master admin. An address with no account yet, or with one that has
no password (a Google sign-in made it), needs nothing ([SECURITY.md](SECURITY.md) §3.3).

Any other account is made with the operator script, which calls the same code as `POST /api/users`
as the existing account `--actor-email` names, and refuses what that route would refuse it:

```bash
read -rs PROVISION_PASSWORD && export PROVISION_PASSWORD     # typed, not echoed
docker compose exec -e PROVISION_PASSWORD api python -m scripts.provision_account \
  --email person@example.org --name "A Person" --role DESIGNER --actor-email you@example.org
# a dry run: it prints what it WOULD do and writes nothing. Re-run with --apply to write.
unset PROVISION_PASSWORD
```

The password comes from `PROVISION_PASSWORD` and from nowhere else — the script has no flag for it,
because a command line lands in shell history and the process table — and `-e PROVISION_PASSWORD`
with no `=` hands the container the host's value without putting it on this command line either.
`--actor-email` must name an account the API would let do this: a provisioner (Ministry Admin and
above), admitted on the allow-list, and not itself waiting to replace a temporary password — so the
seeded `ADMIN_EMAIL` account can act only once it has signed in and chosen its own password, and the
master admin can act straight away. The new account carries `mustChangePassword` unless
`--no-must-change` is given. With `--google-only` (and `PROVISION_PASSWORD` unset) it creates **no**
account: it writes an ACTIVE allow-list row at `--role`, and the person's first Google sign-in
creates the account at that tier — an Admin-only act, as it is on the access screen.
[PERMISSIONS.md](PERMISSIONS.md) §1.2 has the rules both scripts obey.

Note that the migration runs in its **own** container, not via `exec api`. `prisma migrate` is a
Node program, and the runtime image has no Node — that is the whole point of the three-stage
build. The `migrate` service is built from the Dockerfile's `prisma` stage, which has the CLI, the
schema, and the same entrypoint guard as the API.

That stage weighs **1.49 GB**, against 408 MB for the API. This is the trade, stated plainly: the
build toolchain, Node, npm and the full engine cache are what a migration needs and what a serving
container must not carry. Compose only builds it when you name the profile, so it never
materialises for anyone who does not migrate — and `docker image rm design-workshop-migrate:local`
reclaims it afterwards.

`--profile migrate` is deliberately **not** part of `--profile full`. `full` brings up the running
stack; folding a one-shot migration job into it would re-run migrations on every `up`.

The seeds are plain Python and do run under `exec api`.

### Teardown

```bash
docker compose --profile full down     # stop; keep volumes
docker compose --profile full down -v  # also delete the database and the object-store bucket
```

`down` without a profile flag leaves profile-gated containers running. Use the same profile you
brought the stack up with, or `--profile full`, which stops everything.

### Matching the production memory ceiling

Production is a 1 GiB box. Nothing here enforces that, because an OOM kill mid-debug is a bad
trade for a dev machine — but when you want to reproduce one:

```bash
docker compose --profile api run --rm --memory=512m --memory-swap=512m api
```

---

## Troubleshooting

**`REFUSING TO START ... DATABASE_URL points at a REMOTE host`** — working as designed. You passed
production configuration to a container. Read the first section.

**`database files are incompatible with server` from `postgres`, after pulling the 2026-10-09
change** — your `postgres_data` volume was initialised by PostgreSQL 16 and the stack now runs 17
(production's major), which cannot open it. Keep the data by dumping it with 16 first, or start over:

```bash
# Keep it: dump with the OLD image (check out the commit before this change, or pin it by hand)
docker compose exec postgres pg_dumpall -U postgres > local-pg16.sql
# Then, on this change: drop only the database volume, start 17 on a fresh one, restore
docker compose rm -sf postgres
docker volume rm <project>_postgres_data        # `docker volume ls` shows the exact name
docker compose up -d postgres
docker compose exec -T postgres psql -U postgres < local-pg16.sql
# Or start over: the same two removal commands, `docker compose up -d`, then from backend/
#   python -m prisma migrate deploy && python -u scripts/seed_test_accounts.py
```

Remove only the postgres volume: `docker compose down -v` would delete the object-store volume (your
local media) as well.

**The object store will not start on an old `minio_data` volume** — the stack moved from MinIO's
2024 image (no longer pullable) to Silo, a maintained fork of the same code, which upgrades MinIO's
on-disk format in place as MinIO's own releases did. If yours does not, local media is disposable:
`docker compose rm -sf minio && docker volume rm <project>_minio_data && docker compose up -d`.

**`ports are not available: ... bind: address already in use` on 3000 or 8000** — you already have
`npm run dev` or `uvicorn` running on the host. That is the common case, not an edge case:

```bash
WEB_HOST_PORT=3100 docker compose --profile full up -d --build
```

`--build` is needed for `API_HOST_PORT`, which is inlined into the web bundle; `WEB_HOST_PORT`
alone also feeds the bundle's `NEXT_PUBLIC_APP_URL`, which nothing reads, so a rebuild there is
optional. Put the value in `.env` to stop retyping it.

**`service "web" depends on undefined service "api"`** — a profile was removed from `api` in
`docker-compose.yml`. It has to remain a member of every profile that enables something depending
on it.

**`ModuleNotFoundError: No module named 'app'` running a script** — the image sets
`PYTHONPATH=/app` for exactly this. If you see it, you are on an image built before that was added;
rebuild, or prefix the command with `-e PYTHONPATH=/app`.

**Web app loads, every API call fails CORS** — `BACKEND_CORS_ORIGINS` must list the exact origin
the browser used, including the port. If you changed `WEB_HOST_PORT`, change this too.

**Uploads succeed, media never renders** — `AWS_S3_ENDPOINT` and `AWS_S3_PUBLIC_BASE_URL` are the
same value. The first is signed from inside the network (`http://minio:9000`); the second is what
a browser fetches (`http://localhost:9000/...`), and a browser cannot resolve `minio`.

**`Client hasn't been generated yet`** — the `prisma` build stage did not run or its output was
not copied. It should be impossible: that stage ends with an import check that fails the build.
Rebuild without cache.

**The API container is `unhealthy` but the app responds** — check the probe path is `/health`.
`/api/health` returns 404 and would keep it unhealthy forever.

## How this document is kept true

The compose file and the two Dockerfiles are the source; everything above is prose about them. Three
commands are the set difference, and none of them needs a cluster or a running daemon to be useful:

```bash
# 1. The promise this document makes about the DEFAULT stack: a bare `up` starts three services and
#    everything added since sits behind a profile. If this prints five, the promise is broken.
docker compose config --services | sort

# 2. Every service that builds, and the Dockerfile it builds from. Diff against the tables above.
grep -n 'dockerfile:' docker-compose.yml

# 3. Every variable the API container is handed, which is the list this document's environment
#    table has to match.
docker compose config | sed -n '/^  api:/,/^  [a-z]/p' | grep -oE '^      [A-Z_0-9]+:' | tr -d ' :'
```

| Claim class | Kept true by |
|---|---|
| The default stack is three services | `docker compose config --services`, run by the **Container and manifest packaging** job in `.github/workflows/checks.yml` on every push. Added 2026-08-24. **A second consumer of that promise arrived 2026-09-03:** `.github/workflows/e2e-live.yml` runs a bare `docker compose up -d` and expects exactly postgres, minio and the one-shot bucket creator — so a fourth service outside a profile breaks that browser suite as well as the packaging job. The packaging job is the one that catches it on every push; since the browser suite became **manual-only on 2026-09-21** (it was weekly until then), a break there surfaces whenever somebody next triggers it, which may be months later. |
| The compose file parses, and every `dockerfile:` path exists | The same job's `docker compose config --quiet` step. A `dockerfile:` pointing at a deleted path is otherwise invisible until somebody runs `--profile api up`. |
| Both images actually build | The same job, **on a manual run only** (`gh workflow run Checks`). Two image builds per push is CI time nobody asked for, and nothing deploys these images. |
| Environment defaults | `docker-compose.yml`'s `${VAR:-default}` interpolation, and `backend/app/core/config.py` behind it. [ENVIRONMENT.md](ENVIRONMENT.md) is the index of the names. |
| The refusal-to-boot guard | `docker/backend/entrypoint.sh`. It classifies a database host by SHAPE, not by provider name — see the note in `PROVIDER_ALLOWLIST` in `docs/tools/check-docs.mjs` about the two stale vendor mentions its header carried until the 0.0.10 comment strip. |
| What the two account scripts write | The scripts themselves, `backend/scripts/seed_admin.py` and `backend/scripts/provision_account.py` (comment-free since 0.0.10), and the tests that pin them: `test_the_seed_script_resets_only_the_master_admin_and_every_password_it_writes_is_temporary` in `backend/tests/test_auth_identity_and_password_links.py`, and the script's cases at the foot of `backend/tests/test_account_provisioning.py` — `test_the_script_*`, `test_the_password_comes_from_the_environment_and_is_never_echoed` and `test_google_only_*`. Why a handover onto an existing password account needs `seed_admin.py` first is `_refuse_to_promote_a_password_account` in `backend/app/api/routes/auth.py`, pinned by `test_the_masters_google_sign_in_promotes_no_account_somebody_else_holds_a_password_to` in the same identity test file. This document repeats only what an operator needs at the prompt. |
| The bucket and database names must not be renamed | Stated at length in `docker-compose.yml` beside each one. Both are `initdb`/`mc mb` facts: renaming either asks an already-initialised volume for something that was never created. Nothing automated can catch this — it is a comment because it has to be. |
