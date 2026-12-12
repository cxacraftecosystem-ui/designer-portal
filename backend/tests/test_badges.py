from __future__ import annotations

import asyncio
import itertools
import json
import pathlib
import sys
from datetime import UTC, datetime
from types import SimpleNamespace
from typing import Any

import httpx
import pytest
from fastapi import FastAPI

from app.api.router import api_router
from app.api.routes import tasks as task_routes
from app.core import db as core_db, deps
from app.services import badge_cache, sanction_orders

ROOT = pathlib.Path(__file__).resolve().parents[2]
CONTRACT = json.loads((ROOT / "shared" / "badges-contract.json").read_text(encoding="utf-8"))
BADGES = CONTRACT["path"]
FRESH = f"{BADGES}?{CONTRACT['freshParameter']}={CONTRACT['freshValue']}"
MOMENT = datetime(2026, 12, 12, 9, tzinfo=UTC)

GUARDED_MEMBERS = (
    ("pendingAccess", "/api/access/roster/pending-count"),
    ("awaitingApproval", "/api/design-workshop-approvals/awaiting-count"),
    ("awaitingInspection", "/api/design-workshop-inspections/awaiting-count"),
    ("awaitingSanction", "/api/sanction-orders/awaiting-count"),
)
OPEN_TASKS = "/api/tasks?view=assigned&status=OPEN&pageSize=1&withDerived=false"
ROLES = tuple(deps.ROLE_RANK)
SANCTIONS_AWAITING = 4
_IDS = itertools.count(1)

_CURRENT: dict[str, Any] = {"user": None}


def _build_app(*, signed_in: bool) -> FastAPI:
    application = FastAPI()
    application.include_router(api_router)
    if signed_in:
        application.dependency_overrides[deps.get_current_user] = lambda: _CURRENT["user"]
    return application


_APP = _build_app(signed_in=True)
_GATED_APP = _build_app(signed_in=False)


def _call(
    method: str,
    path: str,
    body: dict[str, Any] | None = None,
    *,
    application: FastAPI = _APP,
    headers: dict[str, str] | None = None,
) -> httpx.Response:
    async def run() -> httpx.Response:
        transport = httpx.ASGITransport(app=application)
        async with httpx.AsyncClient(transport=transport, base_url="http://badges.test") as client:
            return await client.request(method, path, json=body, headers=headers)

    return asyncio.run(run())


def _matches(row: Any, where: dict[str, Any]) -> bool:
    for key, expected in where.items():
        if key == "AND":
            if not all(_matches(row, part) for part in expected):
                return False
            continue
        actual = getattr(row, key, None)
        if isinstance(expected, dict) and "some" in expected:
            if not any(_matches(item, expected["some"]) for item in actual or []):
                return False
            continue
        if isinstance(expected, dict):
            if "in" in expected and actual not in expected["in"]:
                return False
            if "gt" in expected and (actual is None or not actual > expected["gt"]):
                return False
            continue
        if actual != expected:
            return False
    return True


class _Table:
    def __init__(self, *rows: Any) -> None:
        self.rows: list[Any] = list(rows)

    async def count(self, where: dict[str, Any] | None = None, **_: Any) -> int:
        return sum(1 for row in self.rows if _matches(row, where or {}))

    async def find_many(self, where: dict[str, Any] | None = None, **_: Any) -> list[Any]:
        return [row for row in self.rows if _matches(row, where or {})]

    async def find_first(self, where: dict[str, Any] | None = None, **_: Any) -> Any:
        return next((row for row in self.rows if _matches(row, where or {})), None)

    async def find_unique(self, where: dict[str, Any], **_: Any) -> Any:
        return next((row for row in self.rows if _matches(row, where)), None)

    async def update_many(self, where: dict[str, Any], data: dict[str, Any]) -> int:
        hits = [row for row in self.rows if _matches(row, where)]
        for row in hits:
            vars(row).update(data)
        return len(hits)

    async def upsert(self, where: dict[str, Any], data: dict[str, Any]) -> Any:
        row = await self.find_unique(where=where)
        if row is None:
            fields = {key: value for key, value in data["create"].items() if key != "user"}
            row = SimpleNamespace(id=f"pref-{next(_IDS)}", updatedAt=MOMENT, **where, **fields)
            self.rows.append(row)
        else:
            vars(row).update(data["update"])
        return row


def _install(monkeypatch: pytest.MonkeyPatch, fake: Any) -> None:
    real = core_db.db
    monkeypatch.setattr(core_db, "db", fake)
    for module in list(sys.modules.values()):
        if getattr(module, "__name__", "").startswith("app.") and getattr(module, "db", None) is real:
            monkeypatch.setattr(module, "db", fake)


def _user_id(role: str) -> str:
    return f"user-{role.lower()}"


def _as(role: str, user_id: str | None = None) -> SimpleNamespace:
    person = user_id or _user_id(role)
    caller = SimpleNamespace(
        id=person,
        email=f"{person}@example.org",
        name=person.title(),
        role=role,
        canManageQuestionnaire=False,
        canReview=False,
        canDownloadDataset=False,
        mustChangePassword=False,
        passwordHash=None,
    )
    _CURRENT["user"] = caller
    return caller


def _notice(user_id: str, *, read: bool = False) -> SimpleNamespace:
    return SimpleNamespace(
        id=f"n{next(_IDS):04d}",
        userId=user_id,
        kind="TASK_SENT_BACK",
        title="A notice",
        body=None,
        link="/tasks",
        emailMessageId=None,
        readAt=MOMENT if read else None,
        createdAt=MOMENT,
    )


def _task(user_id: str, task_status: str) -> SimpleNamespace:
    return SimpleNamespace(id=f"t{next(_IDS):04d}", assigneeId=user_id, status=task_status)


def _workshop(workshop_id: str, stage: str, rounds: int, people: list[str]) -> SimpleNamespace:
    return SimpleNamespace(
        id=workshop_id,
        status=stage,
        submissionRound=rounds,
        deletedAt=None,
        inspectors=[SimpleNamespace(userId=person) for person in people],
    )


@pytest.fixture
def world(monkeypatch: pytest.MonkeyPatch) -> Any:
    people = [_user_id(role) for role in ROLES]
    fake = SimpleNamespace(
        notification=_Table(),
        assignedtask=_Table(),
        accessroster=_Table(
            *(
                SimpleNamespace(id=f"r{index}", status=standing)
                for index, standing in enumerate(("PENDING", "PENDING", "PENDING", "ACTIVE"))
            )
        ),
        designworkshop=_Table(
            _workshop("w1", "PRE_SUBMISSION", 1, people),
            _workshop("w2", "PRE_SUBMISSION", 2, people),
            _workshop("w3", "APPROVED", 1, people),
            _workshop("w4", "PRE_SUBMISSION", 0, people),
        ),
        dwinspectionfeedback=_Table(
            SimpleNamespace(actorId=_user_id("MASTER_ADMIN"), designWorkshopId="w1", round=1)
        ),
        userpreference=_Table(
            SimpleNamespace(
                id="pref-master",
                userId=_user_id("MASTER_ADMIN"),
                updatedAt=MOMENT,
                theme="dark",
                reducedMotion=True,
                largerText=False,
                highContrast=False,
            )
        ),
    )
    for index, person in enumerate(people):
        fake.notification.rows.extend(_notice(person) for _ in range(index + 1))
        fake.notification.rows.append(_notice(person, read=True))
        fake.assignedtask.rows.extend([_task(person, "OPEN"), _task(person, "DONE")])
    _install(monkeypatch, fake)

    async def no_rows(*_args: Any, **_kwargs: Any) -> list[Any]:
        return []

    async def sanctions_awaiting() -> int:
        return SANCTIONS_AWAITING

    clock = [1000.0]
    fake.clock = clock
    monkeypatch.setattr(badge_cache, "time", SimpleNamespace(monotonic=lambda: clock[0]))
    monkeypatch.setattr(task_routes, "serialize_tasks", no_rows)
    monkeypatch.setattr(sanction_orders, "awaiting_count", sanctions_awaiting)
    badge_cache.clear()
    yield fake
    badge_cache.clear()
    _CURRENT["user"] = None


def _badges(path: str = BADGES) -> dict[str, Any]:
    answer = _call("GET", path)
    assert answer.status_code == 200, answer.text
    return answer.json()


def test_the_route_is_the_contracts_and_needs_a_signed_in_caller() -> None:
    found = [route for route in api_router.routes if getattr(route, "path", None) == BADGES]
    assert len(found) == 1
    route = found[0]
    assert CONTRACT["method"] in route.methods
    names = [dep.call.__name__ for dep in route.dependant.dependencies if dep.call is not None]
    assert "get_current_user" in names
    assert CONTRACT["ttlSeconds"] == badge_cache.TTL_SECONDS
    assert ("GET", BADGES) not in deps.PASSWORD_CHANGE_ALLOWED_ROUTES


@pytest.mark.parametrize("role", ROLES)
def test_each_member_is_its_old_body_exactly_when_its_guard_admits_the_caller(
    world: Any, role: str
) -> None:
    _as(role)
    body = _badges(FRESH)
    assert list(body) == CONTRACT["keys"]
    for member, path in GUARDED_MEMBERS:
        old = _call("GET", path)
        if old.status_code == 200:
            assert body[member] == old.json(), (role, member)
        else:
            assert old.status_code == 403, (role, path, old.text)
            assert body[member] is None, (role, member)
    unread = _call("GET", "/api/notifications/unread-count").json()["unreadCount"]
    assert body["unreadNotifications"] == unread
    assert body["openTasks"] == _call("GET", OPEN_TASKS).json()["total"]
    assert body["preferences"] == _call("GET", "/api/preferences/me").json()


def test_an_entitled_caller_gets_every_member(world: Any) -> None:
    _as("MASTER_ADMIN")
    body = _badges()
    assert list(body) == CONTRACT["keys"]
    assert body["unreadNotifications"] == len(ROLES)
    assert body["openTasks"] == 1
    assert body["pendingAccess"] == _call("GET", "/api/access/roster/pending-count").json()
    assert body["pendingAccess"]["pending"] == 3
    assert body["awaitingApproval"] == {"awaiting": 2, "toHandOn": 1}
    assert body["awaitingInspection"] == {"awaiting": 1}
    assert body["awaitingSanction"] == {"awaiting": SANCTIONS_AWAITING}
    assert body["preferences"]["theme"] == "dark"
    assert body["preferences"] == _call("GET", "/api/preferences/me").json()


def test_an_unentitled_caller_gets_null_members_and_no_refusal(world: Any) -> None:
    _as("RESEARCHER")
    body = _badges()
    assert list(body) == CONTRACT["keys"]
    assert [body[member] for member, _ in GUARDED_MEMBERS] == [None] * len(GUARDED_MEMBERS)
    for _, path in GUARDED_MEMBERS:
        assert _call("GET", path).status_code == 403, path
    assert body["unreadNotifications"] == ROLES.index("RESEARCHER") + 1
    assert body["openTasks"] == 1
    assert body["preferences"] == {}


def test_the_answer_is_held_for_the_ttl_and_fresh_bypasses_and_refreshes_it(world: Any) -> None:
    clock = world.clock
    caller = _as("RESEARCHER")
    first = _badges()["unreadNotifications"]
    world.notification.rows.append(_notice(caller.id))
    assert _badges()["unreadNotifications"] == first
    assert _badges(FRESH)["unreadNotifications"] == first + 1
    world.notification.rows.append(_notice(caller.id))
    assert _badges()["unreadNotifications"] == first + 1
    clock[0] += CONTRACT["ttlSeconds"] - 0.5
    assert _badges()["unreadNotifications"] == first + 1
    clock[0] += 1
    assert _badges()["unreadNotifications"] == first + 2


def test_one_callers_answer_never_serves_another(world: Any) -> None:
    world.notification.rows.extend([_notice("asha"), _notice("asha"), _notice("bina")])
    _as("MASTER_ADMIN", "asha")
    asha = _badges()
    assert asha["unreadNotifications"] == 2
    assert asha["pendingAccess"] is not None and asha["awaitingApproval"] is not None
    _as("RESEARCHER", "bina")
    bina = _badges()
    assert bina["unreadNotifications"] == 1
    assert [bina[member] for member, _ in GUARDED_MEMBERS] == [None] * len(GUARDED_MEMBERS)
    _as("MASTER_ADMIN", "asha")
    assert _badges() == asha


def test_a_held_answer_is_not_reused_once_the_callers_role_stops_admitting_a_member(
    world: Any,
) -> None:
    _as("MASTER_ADMIN", "asha")
    assert _badges()["pendingAccess"] is not None
    _as("RESEARCHER", "asha")
    demoted = _badges()
    assert [demoted[member] for member, _ in GUARDED_MEMBERS] == [None] * len(GUARDED_MEMBERS)


def test_marking_notices_read_drops_only_the_callers_held_answer(world: Any) -> None:
    one, two = _notice("asha"), _notice("asha")
    world.notification.rows.extend([one, two, _notice("bina")])
    _as("RESEARCHER", "bina")
    assert _badges()["unreadNotifications"] == 1
    world.notification.rows.append(_notice("bina"))
    _as("RESEARCHER", "asha")
    assert _badges()["unreadNotifications"] == 2
    assert _call("POST", f"/api/notifications/{one.id}/read").status_code == 200
    assert _badges()["unreadNotifications"] == 1
    assert _call("POST", "/api/notifications/read", {"all": True}).status_code == 200
    assert _badges()["unreadNotifications"] == 0
    _as("RESEARCHER", "bina")
    assert _badges()["unreadNotifications"] == 1


def test_saving_preferences_drops_the_callers_held_answer(world: Any) -> None:
    _as("RESEARCHER", "asha")
    assert _badges()["preferences"] == {}
    saved = _call(
        "PUT",
        "/api/preferences/me",
        {"theme": "dark", "reducedMotion": False, "largerText": True, "highContrast": False},
    )
    assert saved.status_code == 200, saved.text
    held = _badges()["preferences"]
    assert held == saved.json() == _call("GET", "/api/preferences/me").json()
    assert held["theme"] == "dark" and held["largerText"] is True


def test_a_caller_who_owes_a_password_change_is_refused_like_any_other_route(
    world: Any, monkeypatch: pytest.MonkeyPatch
) -> None:
    flagged = _as("ADMIN", "flagged")
    flagged.mustChangePassword = True
    flagged.passwordHash = "a-password-hash"

    async def bearer(_credentials: Any, *, allowed_scopes: frozenset[str]) -> Any:
        return flagged

    monkeypatch.setattr(deps, "_user_from_bearer", bearer)
    refused = _call(
        "GET", BADGES, application=_GATED_APP, headers={"Authorization": "Bearer a-token"}
    )
    assert refused.status_code == 401, refused.text
    assert refused.headers.get(deps.PASSWORD_CHANGE_REQUIRED_HEADER) == "1"
    assert refused.json() == {"detail": deps.PASSWORD_CHANGE_REQUIRED_DETAIL}
