from __future__ import annotations

import argparse
import asyncio
import hashlib
import json
import statistics
import sys
import time
from collections.abc import Awaitable, Callable
from dataclasses import dataclass
from pathlib import Path
from typing import Any

VOLATILE = frozenset({"generatedAt", "expiresAt", "signedUrl", "requestId", "serverTime", "elapsedMs"})
BATCH_IDS = ",".join(f"pm-{n}" for n in range(1, 51))
FIELD_VOICES_TOKEN = "perf-bench-cross-portal-token-0123456789"


@dataclass(frozen=True)
class Call:
    name: str
    method: str
    path: str
    body: Any = None


CALLS = (
    Call("GET /api/data/transcripts/list (root)", "GET", "/api/data/transcripts/list?path="),
    Call("GET /api/data/transcripts/list (workshop)", "GET", "/api/data/transcripts/list?path=by-workshop/pw-1"),
    Call("GET /api/data/transcripts/list (search)", "GET", "/api/data/transcripts/list?path=&q=kiln%20glaze"),
    Call("GET /api/data/overview", "GET", "/api/data/overview?path=by-workshop/pw-1"),
    Call("GET /api/data/stats (root)", "GET", "/api/data/stats?path="),
    Call("GET /api/data/stats (workshop)", "GET", "/api/data/stats?path=by-workshop/pw-1"),
    Call("POST /api/data/stats", "POST", "/api/data/stats", {"paths": ["by-workshop/pw-1", "by-type/audios"]}),
    Call("POST /api/data/manifest", "POST", "/api/data/manifest", {"paths": ["by-workshop"]}),
    Call("GET /api/data/filters", "GET", "/api/data/filters"),
    Call("GET /api/data/tree (by-workshop)", "GET", "/api/data/tree?path=by-workshop"),
    Call("GET /api/data/tree (workshop)", "GET", "/api/data/tree?path=by-workshop/pw-1"),
    Call("GET /api/data/report/sheets", "GET", "/api/data/report/sheets?path=by-workshop/pw-1"),
    Call("GET /api/transcripts/:id (1,900 turns)", "GET", "/api/transcripts/pm-10"),
    Call("GET /api/transcripts/batch (50)", "GET", f"/api/transcripts/batch?ids={BATCH_IDS}"),
    Call("GET /api/crafts", "GET", "/api/crafts?pageSize=100"),
    Call("GET /api/crafts (search)", "GET", "/api/crafts?search=raft%201&pageSize=100"),
    Call("GET /api/crafts/catalogue", "GET", "/api/crafts/catalogue"),
    Call("GET /api/artisans", "GET", "/api/artisans"),
    Call("GET /api/artisans/:id/record", "GET", "/api/artisans/pa-1/record"),
    Call("GET /api/workshops", "GET", "/api/workshops"),
)


def stable(value: Any) -> Any:
    if isinstance(value, dict):
        return {k: stable(v) for k, v in sorted(value.items()) if k not in VOLATILE}
    if isinstance(value, list):
        return [stable(v) for v in value]
    return value


def fingerprint(payload: Any) -> str:
    text = json.dumps(stable(payload), sort_keys=True, ensure_ascii=False, default=str)
    return hashlib.sha256(text.encode("utf-8")).hexdigest()[:16]


def summary(samples: list[float]) -> dict[str, float]:
    ordered = sorted(samples)
    p95_index = min(len(ordered) - 1, max(0, round(0.95 * len(ordered)) - 1))
    return {"p50": round(statistics.median(ordered), 1), "p95": round(ordered[p95_index], 1)}


async def timed(run: Callable[[], Awaitable[Any]], repeats: int) -> tuple[list[float], Any]:
    result = await run()
    samples: list[float] = []
    for _ in range(repeats):
        started = time.perf_counter()
        result = await run()
        samples.append((time.perf_counter() - started) * 1000)
    return samples, result


async def http_calls(client: Any, repeats: int) -> dict[str, Any]:
    out: dict[str, Any] = {}
    for call in CALLS:
        async def run(call: Call = call) -> Any:
            return await client.request(call.method, call.path, json=call.body)

        samples, response = await timed(run, repeats)
        entry: dict[str, Any] = {"status": response.status_code, "kb": round(len(response.content) / 1024, 1)}
        if response.status_code == 200:
            entry.update(summary(samples))
            try:
                entry["hash"] = fingerprint(response.json())
            except ValueError:
                entry["hash"] = hashlib.sha256(response.content).hexdigest()[:16]
        out[call.name] = entry
        print(call.name, json.dumps(entry), flush=True)
    return out


async def field_voice_calls(db: Any, repeats: int) -> dict[str, Any]:
    from app.services import field_voices_portal
    from app.services.field_voices import gone, pages

    async def sweep() -> Any:
        return await gone.gone_pass(db, field_voices_portal)

    async def state() -> Any:
        await gone.gone_pass(db, field_voices_portal)
        return await pages.state(db, portal="bench", token=FIELD_VOICES_TOKEN, images_enabled=True)

    async def first_page() -> Any:
        return await pages.page(db, portal="bench", token=FIELD_VOICES_TOKEN, stream="transcripts", view=None, cursor=None)

    out: dict[str, Any] = {}
    for name, run in (
        ("field voices: gone pass", sweep),
        ("GET /api/cross-portal/peer/field-voices (state)", state),
        ("GET /api/cross-portal/peer/field-voices/transcripts (page)", first_page),
    ):
        samples, result = await timed(run, repeats)
        out[name] = {"status": 200, **summary(samples), "hash": fingerprint(result)}
        print(name, json.dumps(out[name]), flush=True)
    return out


async def raw_round_trip(db: Any) -> dict[str, float]:
    samples, _ = await timed(lambda: db.query_raw("SELECT 1 AS one"), 30)
    return summary(samples)


async def measure(repeats: int) -> dict[str, Any]:
    import httpx
    from fastapi import FastAPI

    from app.api.router import api_router
    from app.core import deps
    from app.core.db import db

    await db.connect()
    try:
        admin = await db.user.find_unique(where={"id": "pu-1"})
        if admin is None:
            raise SystemExit("seed the database first: user pu-1 is missing")
        app = FastAPI()
        app.include_router(api_router)
        for dependency in ("get_current_user", "require_dataset_downloader", "require_admin", "require_master_admin"):
            if hasattr(deps, dependency):
                app.dependency_overrides[getattr(deps, dependency)] = lambda: admin
        transport = httpx.ASGITransport(app=app)
        results: dict[str, Any] = {"selectOne": await raw_round_trip(db)}
        async with httpx.AsyncClient(transport=transport, base_url="http://bench", timeout=600) as client:
            results["calls"] = await http_calls(client, repeats)
        results["calls"].update(await field_voice_calls(db, repeats))
        return results
    finally:
        await db.disconnect()


def compare(base: dict[str, Any], head: dict[str, Any]) -> tuple[str, list[str]]:
    lines = [
        f"Raw `SELECT 1` round trip: base p50 {base['selectOne']['p50']} ms, head p50 {head['selectOne']['p50']} ms.",
        "",
        "| Endpoint | Before p50 / p95 ms | After p50 / p95 ms | × (p50) | Same output |",
        "|---|---|---|---|---|",
    ]
    differ: list[str] = []
    for name, after in head["calls"].items():
        before = base["calls"].get(name, {})
        if after.get("status") != 200 or before.get("status") != 200:
            lines.append(f"| {name} | status {before.get('status')} | status {after.get('status')} | — | — |")
            continue
        same = before.get("hash") == after.get("hash")
        if not same:
            differ.append(name)
        ratio = before["p50"] / after["p50"] if after["p50"] else float("inf")
        lines.append(
            f"| {name} | {before['p50']} / {before['p95']} | {after['p50']} / {after['p95']} | "
            f"{ratio:.1f}× | {'yes' if same else 'NO'} |"
        )
    return "\n".join(lines), differ


def main() -> None:
    parser = argparse.ArgumentParser(description="Time the hot endpoints in-process against a seeded database.")
    sub = parser.add_subparsers(dest="command", required=True)
    run = sub.add_parser("run")
    run.add_argument("--out", type=Path, required=True)
    run.add_argument("--repeats", type=int, default=7)
    diff = sub.add_parser("compare")
    diff.add_argument("base", type=Path)
    diff.add_argument("head", type=Path)
    diff.add_argument("--markdown", type=Path, required=True)
    args = parser.parse_args()
    if args.command == "run":
        results = asyncio.run(measure(args.repeats))
        args.out.write_text(json.dumps(results, indent=2), encoding="utf-8")
        return
    table, differ = compare(
        json.loads(args.base.read_text(encoding="utf-8")), json.loads(args.head.read_text(encoding="utf-8"))
    )
    args.markdown.write_text(table + "\n", encoding="utf-8")
    print(table)
    if differ:
        print("output changed for: " + ", ".join(differ), file=sys.stderr)
        sys.exit(1)


if __name__ == "__main__":
    main()
