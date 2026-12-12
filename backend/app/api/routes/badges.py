from typing import Any

from fastapi import APIRouter, Depends, Query

from app.api.routes import (
    access,
    design_workshop_inspections,
    notifications,
    preferences,
    sanction_orders,
    tasks,
)
from app.core.deps import (
    can_approve_design_workshops,
    can_manage_access_roster,
    get_current_user,
    get_value,
)
from app.services import badge_cache, design_workshop_approvals as approvals
from app.services.concurrency import gather_reads
from app.services.design_workshop_inspectors import may_hold_an_inspection
from app.services.sanction_orders import can_record_sanction_orders

router = APIRouter(prefix="/badges", tags=["badges"])


async def _withheld() -> None:
    return None


def entitlements(user: Any) -> tuple[bool, bool, bool, bool]:
    return (
        can_manage_access_roster(user),
        can_approve_design_workshops(user),
        may_hold_an_inspection(user),
        can_record_sanction_orders(user),
    )


async def compute_badges(user: Any, allowed: tuple[bool, bool, bool, bool]) -> dict[str, Any]:
    may_see_access, may_approve, may_inspect, may_sanction = allowed
    (
        unread,
        open_tasks,
        pending,
        approval,
        inspection,
        sanction,
        chosen,
    ) = await gather_reads(
        notifications.unread_total(user.id),
        tasks.open_task_total(user),
        access.pending_count_body() if may_see_access else _withheld(),
        approvals.awaiting_counts() if may_approve else _withheld(),
        design_workshop_inspections.awaiting_inspection_body(user) if may_inspect else _withheld(),
        sanction_orders.awaiting_sanction_body() if may_sanction else _withheld(),
        preferences.preferences_body(user),
    )
    return {
        "unreadNotifications": unread,
        "openTasks": open_tasks,
        "pendingAccess": pending,
        "awaitingApproval": approval,
        "awaitingInspection": inspection,
        "awaitingSanction": sanction,
        "preferences": chosen,
    }


@router.get("")
async def read_badges(
    fresh: bool = Query(False),
    current_user: Any = Depends(get_current_user),
) -> dict[str, Any]:
    user_id = str(get_value(current_user, "id") or "")
    allowed = entitlements(current_user)
    if not fresh:
        held = badge_cache.read(user_id, allowed)
        if held is not None:
            return held
    started_at = badge_cache.epoch()
    body = await compute_badges(current_user, allowed)
    badge_cache.store(user_id, allowed, body, started_at)
    return body
