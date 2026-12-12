from __future__ import annotations

from datetime import UTC, datetime
from typing import Any

from fastapi import APIRouter, Depends, HTTPException, Query
from pydantic import Field

from app.core.db import db
from app.core.deps import get_current_user
from app.schemas.common import APIModel
from app.schemas.notifications import DigestPreferenceUpdate
from app.services import badge_cache, weekly_digest
from app.services.notifications import serialize

router = APIRouter(prefix="/notifications", tags=["notifications"])

MAX_PAGE = 100
MAX_IDS = 500


class MarkReadRequest(APIModel):
    ids: list[str] = Field(default_factory=list, max_length=MAX_IDS)
    all: bool = False


async def unread_total(user_id: str) -> int:
    return await db.notification.count(where={"userId": user_id, "readAt": None})


@router.get("")
async def list_notifications(
    limit: int = Query(30, ge=1, le=MAX_PAGE),
    before: str | None = Query(None, max_length=64),
    unreadOnly: bool = Query(False),
    current_user: Any = Depends(get_current_user),
) -> dict[str, Any]:
    where: dict[str, Any] = {"userId": current_user.id}
    if unreadOnly:
        where["readAt"] = None
    if before:
        anchor = await db.notification.find_first(where={"id": before, "userId": current_user.id})
        if anchor is not None:
            older = {
                "OR": [
                    {"createdAt": {"lt": anchor.createdAt}},
                    {"createdAt": anchor.createdAt, "id": {"lt": anchor.id}},
                ]
            }
            where = {"AND": [where, older]}
    rows = await db.notification.find_many(
        where=where,
        order=[{"createdAt": "desc"}, {"id": "desc"}],
        take=limit + 1,
    )
    return {
        "items": [serialize(row) for row in rows[:limit]],
        "unreadCount": await unread_total(current_user.id),
        "hasMore": len(rows) > limit,
    }


@router.get("/unread-count")
async def unread_count(current_user: Any = Depends(get_current_user)) -> dict[str, int]:
    return {"unreadCount": await unread_total(current_user.id)}


@router.post("/read")
async def mark_read(payload: MarkReadRequest, current_user: Any = Depends(get_current_user)) -> dict[str, int]:
    where: dict[str, Any] = {"userId": current_user.id, "readAt": None}
    if not payload.all:
        ids = [value for value in dict.fromkeys(payload.ids) if value]
        if not ids:
            return {"updated": 0, "unreadCount": await unread_total(current_user.id)}
        where["id"] = {"in": ids}
    updated = await db.notification.update_many(where=where, data={"readAt": datetime.now(UTC)})
    badge_cache.invalidate(current_user.id)
    return {"updated": int(updated or 0), "unreadCount": await unread_total(current_user.id)}



@router.get("/digest")
async def digest_preference(current_user: Any = Depends(get_current_user)) -> dict[str, Any]:
    return await weekly_digest.preference_state(current_user)


@router.put("/digest")
async def save_digest_preference(
    payload: DigestPreferenceUpdate, current_user: Any = Depends(get_current_user)
) -> dict[str, Any]:
    if not await weekly_digest.is_authority(current_user):
        raise HTTPException(status_code=403, detail=weekly_digest.NOT_ELIGIBLE)
    await weekly_digest.set_preference(current_user, payload.enabled)
    return await weekly_digest.preference_state(current_user)


@router.get("/digests/{digest_id}")
async def read_digest(digest_id: str, current_user: Any = Depends(get_current_user)) -> dict[str, Any]:
    row = await db.weeklydigest.find_first(
        where={"id": digest_id, "userId": current_user.id, "status": weekly_digest.DELIVERED}
    )
    if row is None:
        raise HTTPException(status_code=404, detail="Summary not found")
    return weekly_digest.serialize_digest(row)


@router.post("/{notification_id}/read")
async def mark_one_read(notification_id: str, current_user: Any = Depends(get_current_user)) -> dict[str, Any]:
    row = await db.notification.find_first(where={"id": notification_id, "userId": current_user.id})
    if row is None:
        raise HTTPException(status_code=404, detail="Notification not found")
    if row.readAt is None:
        await db.notification.update_many(
            where={"id": row.id, "readAt": None}, data={"readAt": datetime.now(UTC)}
        )
        row = await db.notification.find_unique(where={"id": row.id})
        badge_cache.invalidate(current_user.id)
    return {"item": serialize(row), "unreadCount": await unread_total(current_user.id)}
