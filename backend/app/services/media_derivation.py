from __future__ import annotations

import json
import math
from typing import Any

from app.core.db import db
from prisma import Json

CLEAN_PHOTO = "CLEAN_PHOTO"
METHODS = frozenset({CLEAN_PHOTO})
ORIGIN_KEY = "originalUploadedById"
LINK_FIELDS = (
    "linkedRecordType",
    "linkedRecordId",
    "artisanId",
    "craftId",
    "workshopId",
    "designWorkshopId",
    "productId",
    "toolId",
    "questionnaireInterviewId",
)
UPLOAD_FIELDS = ("derivedFromId", "derivation")
SIGMA_SPELLINGS = {
    "sigmaYBefore": ("sigmaYBefore", "sigmaY_before"),
    "sigmaYAfter": ("sigmaYAfter", "sigmaY_after"),
}
FLAGS = ("flattened", "deblocked")
MEASURES = ("sigmaCb", "sigmaCr", "blockiness", "width", "height")
PARAMS_MAX_BYTES = 8192
ENGINE_VERSION_MAX = 64
DELETE_REFUSAL = "Delete its cleaned copy first."
PROVENANCE_REFUSAL = "A cleaned copy needs its provenance: method, engine version and settings."
ORIGINAL_MISSING = "The original photo was not found."
ORIGINAL_HIDDEN = "You can't open the original photo."
NOT_AN_IMAGE = "Only a photo can have a cleaned copy."
NO_ORIGINAL = "A cleaned copy names its original."


def _refusal(code: int, detail: str) -> Exception:
    from fastapi import HTTPException

    return HTTPException(status_code=code, detail=detail)


def _read(node: Any, key: str) -> Any:
    return node.get(key) if isinstance(node, dict) else getattr(node, key, None)


def derived_origin(derivation: Any) -> str | None:
    if not isinstance(derivation, dict):
        return None
    origin = derivation.get(ORIGIN_KEY)
    return origin if isinstance(origin, str) and origin else None


def _number(value: Any) -> float | None:
    if value is None:
        return None
    if isinstance(value, bool) or not isinstance(value, (int, float)) or not math.isfinite(value):
        raise _refusal(422, PROVENANCE_REFUSAL)
    return float(value)


def checked_derivation(raw: Any) -> dict[str, Any]:
    refused = _refusal(422, PROVENANCE_REFUSAL)
    if not isinstance(raw, dict) or raw.get("method") not in METHODS:
        raise refused
    engine_version = raw.get("engineVersion")
    if not isinstance(engine_version, str) or not engine_version.strip():
        raise refused
    if len(engine_version.strip()) > ENGINE_VERSION_MAX:
        raise refused
    params = raw.get("params")
    if params is None:
        params = {}
    if not isinstance(params, dict):
        raise refused
    try:
        size = len(json.dumps(params, allow_nan=False).encode("utf-8"))
    except TypeError, ValueError:
        raise refused from None
    if size > PARAMS_MAX_BYTES:
        raise refused
    flagged = {key: raw.get(key, False) for key in FLAGS}
    if not all(isinstance(value, bool) for value in flagged.values()):
        raise refused
    checked: dict[str, Any] = {
        "method": raw["method"],
        "engineVersion": engine_version.strip(),
        "params": params,
    }
    for key, spellings in SIGMA_SPELLINGS.items():
        checked[key] = _number(next((raw[s] for s in spellings if raw.get(s) is not None), None))
    checked.update(flagged)
    for key in MEASURES:
        if raw.get(key) is not None:
            checked[key] = _number(raw[key])
    return checked


def _is_image(media_type: Any, mime_type: Any) -> bool:
    kind = str(getattr(media_type, "value", media_type) or "").upper()
    mime = str(mime_type or "").strip().lower()
    return kind == "IMAGE" and mime.startswith("image/")


async def original_for(payload: Any, viewer: Any) -> tuple[Any, dict[str, Any]] | None:
    derived_from_id = _read(payload, "derivedFromId")
    raw = _read(payload, "derivation")
    if not derived_from_id:
        if raw is not None:
            raise _refusal(422, NO_ORIGINAL)
        return None
    derivation = checked_derivation(raw)
    if not _is_image(_read(payload, "mediaType"), _read(payload, "mimeType")):
        raise _refusal(422, NOT_AN_IMAGE)
    original = await db.mediafile.find_unique(where={"id": str(derived_from_id)})
    if original is None or getattr(original, "removedAt", None) is not None:
        raise _refusal(404, ORIGINAL_MISSING)
    from app.services import records

    if not await records.media_readable(viewer, original):
        raise _refusal(403, ORIGINAL_HIDDEN)
    if not _is_image(getattr(original, "mediaType", None), getattr(original, "mimeType", None)):
        raise _refusal(422, NOT_AN_IMAGE)
    derivation[ORIGIN_KEY] = derived_origin(getattr(original, "derivation", None)) or getattr(
        original, "uploadedById", None
    )
    return original, derivation


def with_original_links(payload: Any, original: Any) -> Any:
    fields = type(payload).model_fields
    update = {field: getattr(original, field, None) for field in LINK_FIELDS if field in fields}
    return payload.model_copy(update=update)


def apply(data: dict[str, Any], original: Any, derivation: dict[str, Any]) -> dict[str, Any]:
    for field in LINK_FIELDS:
        if not hasattr(original, field):
            data.pop(field, None)
            continue
        value = getattr(original, field, None)
        if value is None:
            data.pop(field, None)
        else:
            data[field] = value
    data["derivedFromId"] = original.id
    data["derivation"] = Json(derivation)
    return data


async def copy_ids(ids: list[str]) -> dict[str, list[str]]:
    wanted = sorted({str(i) for i in ids if i})
    if not wanted:
        return {}
    copies = await db.mediafile.find_many(
        where={"derivedFromId": {"in": wanted}, "removedAt": None},
        order=[{"createdAt": "desc"}, {"id": "desc"}],
    )
    found: dict[str, list[str]] = {}
    for copy in copies:
        found.setdefault(str(copy.derivedFromId), []).append(str(copy.id))
    return found


async def annotate(rows: list[Any], encoded: list[Any]) -> None:
    pairs = [
        (row, out) for row, out in zip(rows, encoded) if row is not None and isinstance(out, dict)
    ]
    found = await copy_ids([str(getattr(row, "id", "") or "") for row, _ in pairs])
    for row, out in pairs:
        out.setdefault("derivedFromId", getattr(row, "derivedFromId", None))
        out.setdefault("derivation", getattr(row, "derivation", None))
        out["derivedCopyIds"] = found.get(str(getattr(row, "id", "") or ""), [])


async def refuse_delete_with_copies(media_id: str) -> None:
    copy = await db.mediafile.find_first(where={"derivedFromId": media_id})
    if copy is not None:
        raise _refusal(409, DELETE_REFUSAL)
