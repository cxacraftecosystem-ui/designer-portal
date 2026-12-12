from __future__ import annotations

import enum
from collections.abc import Awaitable, Callable
from dataclasses import dataclass
from typing import Any

from app.services.data_explorer import slim

__all__ = ["Media", "Unsupported", "matches", "select"]

NOT_NULL_TEXT_SQL = (
    'SELECT "id" FROM "MediaFile" WHERE "id" = ANY($1::text[]) AND "transcriptText" IS NOT NULL'
)
CHUNK = 500
SCALARS = (str, int, bool)


class Unsupported(ValueError):
    pass


@dataclass(frozen=True)
class Media:
    rows: list[Any]
    text_present: frozenset[str]
    relations: tuple[str, ...]


def _plain(value: Any) -> Any:
    return value.value if isinstance(value, enum.Enum) else value


def _fields(row: Any) -> dict[str, Any]:
    return type(row).model_fields


def _field_matches(row: Any, key: str, wanted: Any) -> bool:
    if key in slim.HEAVY_COLUMNS or key not in _fields(row):
        raise Unsupported(key)
    actual = _plain(getattr(row, key, None))
    if wanted is None:
        return actual is None
    if isinstance(wanted, dict):
        if set(wanted) == {"in"} and isinstance(wanted["in"], list | tuple):
            choices = list(wanted["in"])
            if not all(isinstance(c, SCALARS) for c in choices):
                raise Unsupported(key)
            return actual is not None and actual in choices
        if set(wanted) == {"equals"} and isinstance(wanted["equals"], SCALARS):
            return actual is not None and actual == wanted["equals"]
        raise Unsupported(key)
    if isinstance(wanted, SCALARS):
        return actual is not None and actual == wanted
    raise Unsupported(key)


def _negated(row: Any, clause: Any, text_present: frozenset[str]) -> bool:
    if clause == {"transcriptText": None}:
        return str(row.id) in text_present
    raise Unsupported("NOT")


def matches(row: Any, where: dict[str, Any], text_present: frozenset[str]) -> bool:
    if not isinstance(where, dict):
        raise Unsupported(type(where).__name__)
    for key, value in where.items():
        if key == "AND":
            parts = value if isinstance(value, list) else [value]
            if not all(matches(row, part, text_present) for part in parts):
                return False
        elif key == "OR":
            if not isinstance(value, list):
                raise Unsupported("OR")
            if not any(matches(row, part, text_present) for part in value):
                return False
        elif key == "NOT":
            if not _negated(row, value, text_present):
                return False
        elif not _field_matches(row, key, value):
            return False
    return True


async def _text_present(ids: list[str]) -> frozenset[str]:
    from app.core.db import db

    found: set[str] = set()
    for start in range(0, len(ids), CHUNK):
        rows = await db.query_raw(NOT_NULL_TEXT_SQL, ids[start : start + CHUNK])
        found |= {str(r["id"]) for r in rows}
    return frozenset(found)


async def load(fetch: Callable[[], Awaitable[list[Any]]], relations: tuple[str, ...]) -> Media:
    rows = list(await fetch())
    present = await _text_present([str(r.id) for r in rows])
    return Media(rows=rows, text_present=present, relations=relations)


def select(media: Media, where: dict[str, Any], *, named: bool) -> list[Any]:
    picked = [row for row in media.rows if matches(row, where, media.text_present)]
    cleared = () if named else media.relations
    return [slim.detached_copy(row, cleared) for row in picked]
