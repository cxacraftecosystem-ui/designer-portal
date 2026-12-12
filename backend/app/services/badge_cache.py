import time
from collections import OrderedDict
from collections.abc import Hashable
from typing import Any

TTL_SECONDS = 15

MAX_ENTRIES = 4096

_entries: OrderedDict[str, tuple[float, Hashable, dict[str, Any]]] = OrderedDict()
_epoch = 0


def epoch() -> int:
    return _epoch


def read(user_id: str, entitlement: Hashable) -> dict[str, Any] | None:
    if not user_id:
        return None
    entry = _entries.get(user_id)
    if entry is None:
        return None
    expires_at, held_for, body = entry
    if expires_at <= time.monotonic() or held_for != entitlement:
        _entries.pop(user_id, None)
        return None
    _entries.move_to_end(user_id)
    return body


def store(user_id: str, entitlement: Hashable, body: dict[str, Any], started_at: int) -> None:
    if not user_id or started_at != _epoch:
        return
    _entries[user_id] = (time.monotonic() + TTL_SECONDS, entitlement, body)
    _entries.move_to_end(user_id)
    while len(_entries) > MAX_ENTRIES:
        _entries.popitem(last=False)


def invalidate(user_id: str | None) -> None:
    global _epoch
    _epoch += 1
    if user_id:
        _entries.pop(str(user_id), None)


def clear() -> None:
    global _epoch
    _epoch += 1
    _entries.clear()
