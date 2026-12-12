from __future__ import annotations

import hashlib
import importlib.util
import os
from pathlib import Path

import pytest

REPO = Path(__file__).resolve().parents[2]
MANIFEST = REPO / "shared" / "trace-engine.sha256"
SYNC = "`python scripts/sync_trace_engine.py --to ../documentation-portal` from designer-portal"


def _sync_module():
    spec = importlib.util.spec_from_file_location("sync_trace_engine", REPO / "scripts" / "sync_trace_engine.py")
    assert spec is not None and spec.loader is not None
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def _digest(path: Path) -> str:
    return hashlib.sha256(path.read_bytes().replace(b"\r\n", b"\n")).hexdigest()


def _entries() -> list[tuple[str, str]]:
    lines = MANIFEST.read_text(encoding="utf-8").replace("\r\n", "\n").splitlines()
    return [tuple(line.split("  ", 1)) for line in lines if line.strip()]  # type: ignore[misc]


def test_every_shared_file_matches_the_manifest() -> None:
    drifted = [rel for digest, rel in _entries() if not (REPO / rel).is_file() or _digest(REPO / rel) != digest]
    assert not drifted, f"{drifted} differ from shared/trace-engine.sha256. Edit designer-portal's copy and run {SYNC}."


def test_every_engine_file_is_listed() -> None:
    listed = {rel for _, rel in _entries()}
    on_disk = set(_sync_module().shared_files(REPO))
    assert on_disk == listed, f"unlisted: {sorted(on_disk - listed)}; listed but missing: {sorted(listed - on_disk)}"


def test_the_spec_and_the_engine_manifest_are_shared() -> None:
    listed = {rel for _, rel in _entries()}
    assert "trace-engine/MANIFEST.txt" in listed
    assert "trace-engine/spec.json" in listed


def _sibling() -> Path | None:
    here_is_designer = (REPO / "android" / "app" / "src" / "main" / "java" / "com" / "designprototype").is_dir()
    other = "documentation-portal" if here_is_designer else "designer-portal"
    for candidate in (
        os.environ.get("CROSS_PORTAL_PEER_REPO", "").strip(),
        os.environ.get("SIBLING_REPO", "").strip(),
        str(REPO.parent / other),
    ):
        if candidate and (Path(candidate) / "shared" / "trace-engine.sha256").is_file():
            return Path(candidate)
    return None


def test_the_manifest_is_the_other_portals() -> None:
    sibling = _sibling()
    if sibling is None:
        pytest.skip("no checkout of the other portal with shared/trace-engine.sha256 beside this one")
    theirs = (sibling / "shared" / "trace-engine.sha256").read_bytes().replace(b"\r\n", b"\n")
    assert MANIFEST.read_bytes().replace(b"\r\n", b"\n") == theirs, (
        f"shared/trace-engine.sha256 differs between the portals; run {SYNC}."
    )
