from __future__ import annotations

import argparse
import asyncio
import json
from dataclasses import dataclass, field
from typing import Any

COLUMNS_SQL = (
    "SELECT column_name, is_nullable, column_default, data_type, udt_name "
    "FROM information_schema.columns WHERE table_schema = 'public' AND table_name = $1"
)
FOREIGN_KEYS_SQL = (
    "SELECT kcu.column_name AS col, ccu.table_name AS ref FROM information_schema.table_constraints tc "
    "JOIN information_schema.key_column_usage kcu ON kcu.constraint_name = tc.constraint_name "
    "AND kcu.table_schema = tc.table_schema "
    "JOIN information_schema.constraint_column_usage ccu ON ccu.constraint_name = tc.constraint_name "
    "AND ccu.table_schema = tc.table_schema "
    "WHERE tc.constraint_type = 'FOREIGN KEY' AND tc.table_schema = 'public' AND tc.table_name = $1"
)
ENUM_SQL = (
    "SELECT e.enumlabel AS label FROM pg_enum e JOIN pg_type t ON t.oid = e.enumtypid "
    "WHERE t.typname = $1 ORDER BY e.enumsortorder"
)
STAMP = "(timestamp '2026-01-01 00:00:00' + g * interval '1 second')"
TRANSCRIPT_TEXT = "repeat('the potter shapes the clay on the wheel and talks about the kiln ', 300)"
TURN_TEXT = "repeat('we fire the pots twice before the glaze ', 3)"
BIG_TRANSCRIPTS = 12
BIG_TURNS = 1900
SMALL_TURNS = 20


@dataclass(frozen=True)
class Enum:
    label: str


@dataclass(frozen=True)
class Rows:
    table: str
    count: int
    values: dict[str, Any]
    where: str | None = None


@dataclass
class Seeder:
    db: Any
    created_parents: set[str] = field(default_factory=set)
    skipped: list[str] = field(default_factory=list)

    async def columns(self, table: str) -> dict[str, dict[str, Any]]:
        return {str(r["column_name"]): dict(r) for r in await self.db.query_raw(COLUMNS_SQL, table)}

    async def enum_value(self, udt: str, wanted: str | None) -> str:
        labels = [str(r["label"]) for r in await self.db.query_raw(ENUM_SQL, udt)]
        if not labels:
            raise ValueError(f"enum {udt} has no labels")
        return wanted if wanted in labels else labels[0]

    async def filler(self, table: str, name: str, info: dict[str, Any]) -> str:
        kind = str(info["data_type"])
        if kind == "USER-DEFINED":
            label = await self.enum_value(str(info["udt_name"]), None)
            return f"'{label}'::\"{info['udt_name']}\""
        if kind in ("text", "character varying", "character"):
            return f"'{name}-' || g"
        if kind in ("integer", "bigint", "smallint", "numeric", "double precision", "real"):
            return "0"
        if kind == "boolean":
            return "false"
        if kind.startswith("timestamp") or kind == "date":
            return STAMP
        if kind in ("json", "jsonb"):
            return "'{}'::jsonb"
        if kind == "ARRAY":
            return "'{}'"
        if kind == "uuid":
            return "gen_random_uuid()"
        if kind == "bytea":
            return "''::bytea"
        raise ValueError(f"{table}.{name}: no synthetic value for type {kind}")

    async def parent(self, table: str) -> str:
        ident = f"auto-{table}"
        if table not in self.created_parents:
            self.created_parents.add(table)
            await self.insert(Rows(table, 1, {"id": f"'{ident}'"}))
        return f"'{ident}'"

    async def expression(self, info: dict[str, Any], value: Any) -> str:
        if isinstance(value, Enum):
            label = await self.enum_value(str(info["udt_name"]), value.label)
            return f"'{label}'::\"{info['udt_name']}\""
        text = str(value)
        if str(info["data_type"]) == "USER-DEFINED":
            return f"({text})::\"{info['udt_name']}\""
        return text

    async def insert(self, rows: Rows) -> int:
        columns = await self.columns(rows.table)
        if not columns:
            self.skipped.append(rows.table)
            return 0
        refs = {str(r["col"]): str(r["ref"]) for r in await self.db.query_raw(FOREIGN_KEYS_SQL, rows.table)}
        chosen: dict[str, str] = {}
        for name, value in rows.values.items():
            if name in columns and value is not None:
                chosen[name] = await self.expression(columns[name], value)
        for name, info in columns.items():
            if name in chosen or info["is_nullable"] == "YES" or info["column_default"] is not None:
                continue
            if name in refs and refs[name] != rows.table:
                chosen[name] = await self.parent(refs[name])
                continue
            chosen[name] = await self.filler(rows.table, name, info)
        names = ", ".join(f'"{n}"' for n in chosen)
        exprs = ", ".join(chosen.values())
        where = f" WHERE {rows.where}" if rows.where else ""
        sql = (
            f'INSERT INTO "{rows.table}" ({names}) SELECT {exprs} FROM generate_series(1, {rows.count}) g{where} '
            "ON CONFLICT DO NOTHING"
        )
        return int(await self.db.execute_raw(sql))


def plan() -> list[Rows]:
    media_kind = (
        "CASE WHEN g % 10 IN (0, 1) THEN 'AUDIO' WHEN g % 10 = 2 THEN 'VIDEO' "
        "WHEN g % 10 = 3 THEN 'PDF' ELSE 'IMAGE' END"
    )
    payload = (
        "jsonb_build_object('mediaId', 'pm-' || (g * 3), 'session', jsonb_build_object('id', 'pi-' || (g % 100 + 1)), "
        "'workshop', jsonb_build_object('id', 'pw-' || (g % 6 + 1), 'kind', 'WORKSHOP'), "
        "'people', jsonb_build_array(jsonb_build_object('id', 'pa-' || (g % 45 + 1), 'mergedIds', jsonb_build_array())), "
        "'text', repeat('a field voice line ', 80))"
    )
    return [
        Rows("User", 40, {
            "id": "'pu-' || g", "email": "'perf-' || g || '@example.org'", "name": "'Perf user ' || g",
            "role": "CASE WHEN g = 1 THEN 'ADMIN' ELSE 'RESEARCHER' END", "isActive": "true",
        }),
        Rows("Workshop", 6, {"id": "'pw-' || g", "title": "'Workshop ' || g", "createdById": "'pu-1'",
                             "status": Enum("APPROVED"), "createdAt": STAMP}),
        Rows("Craft", 455, {"id": "'pc-' || g", "name": "'Craft ' || g", "slug": "'craft-' || g",
                            "status": Enum("ACTIVE"), "description": "repeat('craft ', 40)"}),
        Rows("Artisan", 45, {
            "id": "'pa-' || g", "name": "'Artisan ' || g", "place": "'Village ' || g", "createdById": "'pu-' || (g % 40 + 1)",
            "workshopId": "'pw-' || (g % 6 + 1)", "craftId": "'pc-' || g", "status": Enum("APPROVED"), "createdAt": STAMP,
        }),
        Rows("WorkshopArtisan", 45, {"workshopId": "'pw-' || (g % 6 + 1)", "artisanId": "'pa-' || g"}),
        Rows("ToolDocumentation", 182, {
            "id": "'pt-' || g", "craftName": "'Craft ' || g", "place": "'Village'", "artisanName": "'Artisan'",
            "toolkitName": "'Tool ' || g", "artisanId": "'pa-' || (g % 45 + 1)", "workshopId": "'pw-' || ((g % 45 + 1) % 6 + 1)",
            "craftId": "'pc-' || (g % 455 + 1)", "createdById": "'pu-' || (g % 40 + 1)", "status": Enum("APPROVED"),
            "createdAt": STAMP,
        }),
        Rows("ToolArtisan", 277, {"id": "'pta-' || g", "toolId": "'pt-' || (g % 182 + 1)",
                                  "artisanId": "'pa-' || ((g * 7) % 45 + 1)"}),
        Rows("MediaFile", 1405, {
            "id": "'pm-' || g", "originalFilename": "'clip-' || g || '.bin'", "mediaType": media_kind,
            "mimeType": "'application/octet-stream'", "sizeBytes": "g * 1000", "bucket": "'perf'", "objectKey": "'perf/' || g",
            "status": Enum("APPROVED"), "workshopId": "'pw-' || (g % 6 + 1)",
            "artisanId": "CASE WHEN g % 3 = 0 THEN 'pa-' || (g % 45 + 1) END",
            "toolId": "CASE WHEN g % 5 = 1 THEN 'pt-' || (g % 182 + 1) END",
            "craftId": "CASE WHEN g % 7 = 0 THEN 'pc-' || (g % 455 + 1) END",
            "uploadedById": "'pu-' || (g % 40 + 1)",
            "transcriptText": f"CASE WHEN g % 10 IN (0, 1, 2) THEN {TRANSCRIPT_TEXT} END",
            "transcriptStatus": "CASE WHEN g % 10 IN (0, 1, 2) THEN 'COMPLETED' END",
            "createdAt": STAMP, "recordedAt": STAMP,
        }),
        Rows("TranscriptVersion", 1405, {
            "id": "'pv-' || g", "mediaFileId": "'pm-' || g", "version": "1",
            "turnCount": f"CASE WHEN g % 10 = 0 AND g <= {BIG_TRANSCRIPTS * 10} THEN {BIG_TURNS} ELSE {SMALL_TURNS} END",
            "speakerCount": "2", "translationStatus": "'DONE'", "languages": "ARRAY['en']", "durationMs": "600000",
            "createdAt": STAMP,
        }, where="g % 10 IN (0, 1, 2)"),
        Rows("TranscriptTurn", BIG_TRANSCRIPTS * BIG_TURNS, {
            "id": "'ptb-' || g", "versionId": f"'pv-' || (((g - 1) / {BIG_TURNS} + 1) * 10)",
            "mediaFileId": f"'pm-' || (((g - 1) / {BIG_TURNS} + 1) * 10)", "position": f"(g - 1) % {BIG_TURNS}",
            "speakerKey": "'S' || (g % 2)", "startMs": f"((g - 1) % {BIG_TURNS}) * 1000",
            "endMs": f"((g - 1) % {BIG_TURNS}) * 1000 + 900", "language": "'en'", "machineText": TURN_TEXT,
            "machineEnglish": TURN_TEXT, "translationStatus": "'DONE'",
        }),
        Rows("TranscriptTurn", 1405 * SMALL_TURNS, {
            "id": "'pts-' || g", "versionId": f"'pv-' || ((g - 1) / {SMALL_TURNS} + 1)",
            "mediaFileId": f"'pm-' || ((g - 1) / {SMALL_TURNS} + 1)", "position": f"(g - 1) % {SMALL_TURNS}",
            "speakerKey": "'S' || (g % 2)", "startMs": f"((g - 1) % {SMALL_TURNS}) * 1000",
            "endMs": f"((g - 1) % {SMALL_TURNS}) * 1000 + 900", "language": "'en'", "machineText": TURN_TEXT,
            "translationStatus": "'DONE'",
        }, where=(
            f"((g - 1) / {SMALL_TURNS} + 1) % 10 IN (1, 2) OR (((g - 1) / {SMALL_TURNS} + 1) % 10 = 0 "
            f"AND ((g - 1) / {SMALL_TURNS} + 1) > {BIG_TRANSCRIPTS * 10})"
        )),
        Rows("QuestionnaireInterview", 100, {
            "id": "'pi-' || g", "title": "'Session ' || g", "createdById": "'pu-' || (g % 40 + 1)",
            "workshopId": "'pw-' || (g % 6 + 1)", "status": Enum("APPROVED"), "createdAt": STAMP,
        }),
        Rows("QuestionnaireRecording", 468, {
            "id": "'pr-' || g", "mediaFileId": "'pm-' || (g * 3)", "clientClipKey": "'clip-' || g", "capturedAt": STAMP,
            "rosterCount": "1", "recordedById": "'pu-1'", "changeSeq": "g", "version": "1",
            "replacesRecordingId": "CASE WHEN g % 5 = 0 THEN 'pr-' || (g - 1) END",
            "removedAt": f"CASE WHEN (g + 1) % 5 = 0 THEN {STAMP} END", "createdAt": STAMP,
        }),
        Rows("MediaProcessingJob", 1843, {
            "id": "'pj-' || g", "mediaFileId": "'pm-' || (g % 1405 + 1)",
            "jobType": "CASE WHEN g % 2 = 0 THEN 'TRANSCRIPTION' ELSE 'TRANSCRIPT_INSIGHTS' END",
            "status": Enum("COMPLETED"), "priority": "0", "attempts": "1", "maxAttempts": "3", "runAfter": STAMP,
            "result": "jsonb_build_object('text', repeat('r', 15000))", "createdAt": STAMP,
        }),
        Rows("FieldVoiceItem", 1114, {
            "stream": "CASE WHEN g % 4 = 0 THEN 'images' ELSE 'transcripts' END", "itemId": "'pm-' || (g * 3 % 1405 + 1)",
            "state": "CASE WHEN g % 10 = 0 THEN 'GONE' ELSE 'LIVE' END", "revision": "md5(g::text)",
            "payload": payload, "subjects": "'{}'::jsonb", "updatedAt": STAMP,
        }),
    ]


async def seed(db: Any) -> dict[str, Any]:
    seeder = Seeder(db)
    counts: dict[str, int] = {}
    for rows in plan():
        try:
            counts[rows.table] = counts.get(rows.table, 0) + await seeder.insert(rows)
        except Exception as exc:
            raise RuntimeError(f"seeding {rows.table} failed: {exc}") from exc
    return {"inserted": counts, "skippedTables": seeder.skipped, "parents": sorted(seeder.created_parents)}


async def main() -> None:
    from prisma import Prisma

    parser = argparse.ArgumentParser(description="Fill the database with production-scale synthetic rows.")
    parser.parse_args()
    db = Prisma()
    await db.connect()
    try:
        print(json.dumps(await seed(db), indent=2))
    finally:
        await db.disconnect()


if __name__ == "__main__":
    asyncio.run(main())
