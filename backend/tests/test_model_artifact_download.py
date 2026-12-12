import hashlib
import re
from pathlib import Path
from types import SimpleNamespace
from typing import Any

import httpx
import pytest
from fastapi import FastAPI

from app.api.routes import asr_models, model_artifacts
from app.core import deps
from app.services import asr_artifacts
from app.services.asr_artifacts import AsrArtifact, AsrArtifactFile, ImageModelArtifact

IMAGE_BYTES = bytes(range(256)) * 12 + b"\x42\x07"
SPEECH_BYTES = b"speech-model-bytes" * 40


def _sha(payload: bytes) -> str:
    return hashlib.sha256(payload).hexdigest()


IMAGE_ID = "test-edge-model-opset17"
IMAGE_FILE = "model.fp32.onnx"
SPEECH_ID = "test-speech-model-2026-01-01"
SPEECH_FILE = "model.int8.onnx"


def _image_artifact(**overrides: Any) -> ImageModelArtifact:
    fields: dict[str, Any] = {
        "artifact_id": IMAGE_ID,
        "version": "2026-12-12",
        "role": "edge",
        "precision": "fp32",
        "min_device_class": "SMALL_4GB",
        "required_abis": (),
        "web_min_device_memory_gb": 2,
        "web_requires_webgpu": False,
        "licence": "Synthetic row; these bytes are not a model.",
        "upstream_version": "tests/test_model_artifact_download.py",
        "provenance": "Written by this test module.",
        "files": (
            AsrArtifactFile(file_name=IMAGE_FILE, sha256=_sha(IMAGE_BYTES), bytes=len(IMAGE_BYTES)),
        ),
    }
    fields.update(overrides)
    return ImageModelArtifact(**fields)


def _speech_artifact() -> AsrArtifact:
    return AsrArtifact(
        artifact_id=SPEECH_ID,
        version="2026-01-01",
        quantisation="int8",
        languages=("hi-IN",),
        language_note="Synthetic row.",
        upstream_version="tests/test_model_artifact_download.py",
        provenance="Written by this test module.",
        files=(
            AsrArtifactFile(
                file_name=SPEECH_FILE, sha256=_sha(SPEECH_BYTES), bytes=len(SPEECH_BYTES)
            ),
        ),
    )


def _person(role: str = "DESIGNER") -> SimpleNamespace:
    return SimpleNamespace(id=f"user-{role.lower()}", email=f"{role}@example.test", role=role)


@pytest.fixture
def caller() -> dict[str, Any]:
    return {"user": _person("DESIGNER")}


@pytest.fixture
def client(caller: dict[str, Any]) -> httpx.AsyncClient:
    app = FastAPI()
    app.include_router(model_artifacts.router, prefix="/api")
    app.include_router(asr_models.router, prefix="/api")
    app.dependency_overrides[deps.get_current_user] = lambda: caller["user"]
    return httpx.AsyncClient(transport=httpx.ASGITransport(app=app), base_url="http://models.test")


@pytest.fixture
def switch(monkeypatch: pytest.MonkeyPatch) -> dict[str, bool]:
    state = {"on": False}
    monkeypatch.setattr(asr_artifacts, "image_models_enabled", lambda: state["on"])
    return state


@pytest.fixture
def store(monkeypatch: pytest.MonkeyPatch, tmp_path: Path, switch: dict[str, bool]) -> Path:
    root = tmp_path / "models"
    root.mkdir()
    monkeypatch.setattr(asr_artifacts, "store_root", lambda: root)
    monkeypatch.setattr(asr_artifacts, "IMAGE_MODEL_ARTIFACTS", (_image_artifact(),))
    monkeypatch.setattr(asr_artifacts, "ASR_MODEL_ARTIFACTS", (_speech_artifact(),))
    asr_artifacts.clear_digest_cache()
    (root / IMAGE_ID).mkdir()
    (root / IMAGE_ID / IMAGE_FILE).write_bytes(IMAGE_BYTES)
    (root / SPEECH_ID).mkdir()
    (root / SPEECH_ID / SPEECH_FILE).write_bytes(SPEECH_BYTES)
    yield root
    asr_artifacts.clear_digest_cache()


def _url(artifact_id: str = IMAGE_ID, file_name: str = IMAGE_FILE) -> str:
    return f"/api/model-artifacts/{artifact_id}/files/{file_name}"


def _ids(payload: dict[str, Any]) -> list[str]:
    return [a["artifactId"] for a in payload["artifacts"]]


def test_the_two_trace_models_are_pinned_to_the_published_exports():
    rows = {a.artifact_id: a for a in asr_artifacts.IMAGE_MODEL_ARTIFACTS}
    assert set(rows) == {"teed-biped-5-opset17", "nafnet-sidd-width32-opset17", "onnxruntime-web-1.31.1"}
    teed = rows["teed-biped-5-opset17"]
    assert (teed.role, teed.min_device_class, teed.web_requires_webgpu) == (
        "edge",
        "SMALL_4GB",
        False,
    )
    assert [(f.file_name, f.bytes) for f in teed.files] == [("model.fp32.onnx", 254_585)]
    assert (
        teed.files[0].sha256 == "040cd759d5a59d4718fd69a07bf555c6341e4a54ef39f449847d1526553777be"
    )
    nafnet = rows["nafnet-sidd-width32-opset17"]
    assert (nafnet.role, nafnet.min_device_class, nafnet.web_requires_webgpu) == (
        "denoise",
        "MID_6_TO_8GB",
        True,
    )
    assert nafnet.required_abis == ("arm64-v8a",)
    assert [(f.file_name, f.bytes) for f in nafnet.files] == [("model.fp16.onnx", 58_852_486)]
    assert (
        nafnet.files[0].sha256 == "2ebb2a0b6787aac210c26b7e4fa971bf4bfafa29623d076844b75c3f913f3246"
    )
    for row in (teed, nafnet):
        assert row.kind == "image"
        assert "model-artifacts/trace-models-opset17/manifest.json" in row.provenance
        assert "pending" in row.licence
        for spec in row.files:
            assert re.fullmatch(r"[0-9a-f]{64}", spec.sha256)



def test_the_web_runtime_binaries_are_listed_as_one_artifact_beside_the_models():
    rows = {a.artifact_id: a for a in asr_artifacts.IMAGE_MODEL_ARTIFACTS}
    runtime = rows["onnxruntime-web-1.31.1"]
    assert (runtime.kind, runtime.role, runtime.web_requires_webgpu) == ("image", "runtime", False)
    assert [(f.file_name, f.bytes) for f in runtime.files] == [
        ("ort-wasm-simd-threaded.wasm", 14_848_852),
        ("ort-wasm-simd-threaded.asyncify.wasm", 28_747_738),
    ]
    assert [f.sha256 for f in runtime.files] == [
        "4b884c203b0fa48d057be3332c65513ff85aa3c5bddd6946acc0fab7ecda001d",
        "ca319e9539cd0f1e291cf56074760121eaf39650f5dbf84b6e52c07f4b2944ec",
    ]
    assert "MIT" in runtime.licence

@pytest.mark.parametrize(
    "override, message",
    [
        ({"role": "segment"}, "role"),
        ({"min_device_class": "HUGE"}, "device class"),
        ({"licence": "  "}, "licence"),
        ({"artifact_id": "../escape"}, "bare name"),
        ({"web_min_device_memory_gb": 0}, "memory floor"),
        ({"files": ()}, "no files"),
    ],
)
def test_an_image_row_that_is_incomplete_cannot_be_published(override: dict, message: str):
    with pytest.raises(ValueError, match=message):
        _image_artifact(**override)


def test_the_switch_is_a_setting_that_defaults_to_on_and_the_store_falls_back(
    monkeypatch: pytest.MonkeyPatch,
):
    from app.core.config import Settings

    field = Settings.model_fields["trace_image_models_enabled"]
    assert field.alias == "TRACE_IMAGE_MODELS_ENABLED"
    assert field.default is True
    assert Settings.model_fields["model_artifact_dir"].alias == "MODEL_ARTIFACT_DIR"

    def settings(**values: Any) -> None:
        monkeypatch.setattr(asr_artifacts, "get_settings", lambda: SimpleNamespace(**values))

    settings(model_artifact_dir=" /srv/models ", asr_model_dir="/srv/asr")
    assert asr_artifacts.store_root() == Path("/srv/models")
    settings(model_artifact_dir="  ", asr_model_dir="/srv/asr")
    assert asr_artifacts.store_root() == Path("/srv/asr")
    settings(model_artifact_dir=None, asr_model_dir=None)
    assert asr_artifacts.store_root() is None
    settings()
    assert asr_artifacts.image_models_enabled() is True
    settings(trace_image_models_enabled=False)
    assert asr_artifacts.image_models_enabled() is False


@pytest.mark.parametrize(
    ("raw", "enabled"),
    [("true", True), ("1", True), ("false", False), ("0", False), ("off", False)],
)
def test_the_environment_can_turn_the_switch_off(raw: str, enabled: bool):
    from pydantic import TypeAdapter

    from app.core.config import Settings

    field = Settings.model_fields["trace_image_models_enabled"]
    assert TypeAdapter(field.annotation).validate_python(raw) is enabled


async def test_while_dark_the_listing_has_no_image_model(client: httpx.AsyncClient, store: Path):
    async with client as c:
        listing = await c.get("/api/model-artifacts")
    assert listing.status_code == 200
    assert _ids(listing.json()) == [SPEECH_ID]
    assert listing.headers["cache-control"].startswith("no-store")


async def test_while_dark_an_image_model_answers_exactly_like_an_unknown_id(
    client: httpx.AsyncClient, store: Path
):
    async with client as c:
        dark_one = await c.get(f"/api/model-artifacts/{IMAGE_ID}")
        dark_file = await c.get(_url())
        dark_head = await c.head(_url())
        unknown_one = await c.get("/api/model-artifacts/no-such-model")
    assert dark_one.status_code == dark_file.status_code == dark_head.status_code == 404
    assert unknown_one.status_code == 404
    assert dark_one.json()["detail"] == unknown_one.json()["detail"].replace(
        "no-such-model", IMAGE_ID
    )
    assert IMAGE_BYTES[:32] not in dark_file.content


async def test_switched_on_the_image_model_is_listed_with_its_gates(
    client: httpx.AsyncClient, store: Path, switch: dict[str, bool]
):
    switch["on"] = True
    async with client as c:
        listing = await c.get("/api/model-artifacts")
    assert _ids(listing.json()) == [SPEECH_ID, IMAGE_ID]
    row = next(a for a in listing.json()["artifacts"] if a["artifactId"] == IMAGE_ID)
    assert row["kind"] == "image"
    assert row["role"] == "edge"
    assert row["minDeviceClass"] == "SMALL_4GB"
    assert row["requiredAbis"] == []
    assert row["web"] == {"minDeviceMemoryGb": 2, "requiresWebGpu": False}
    assert row["available"] is True
    assert row["totalBytes"] == row["pinnedTotalBytes"] == len(IMAGE_BYTES)
    (entry,) = row["files"]
    assert entry["url"] == _url()
    assert entry["sha256"] == entry["pinnedSha256"] == _sha(IMAGE_BYTES)
    assert entry["bytes"] == entry["pinnedBytes"] == len(IMAGE_BYTES)


async def test_the_speech_route_never_lists_an_image_model(
    client: httpx.AsyncClient, store: Path, switch: dict[str, bool]
):
    switch["on"] = True
    async with client as c:
        speech = await c.get("/api/asr-models")
        wrong_door = await c.get(f"/api/asr-models/{IMAGE_ID}/files/{IMAGE_FILE}")
    assert [a["artifactId"] for a in speech.json()["artifacts"]] == [SPEECH_ID]
    assert "kind" not in speech.json()["artifacts"][0]
    assert wrong_door.status_code == 404


@pytest.mark.parametrize("role", sorted(set(deps.ROLE_RANK) - set(deps.DESIGN_WORKSHOP_ROLES)))
async def test_an_account_outside_workshops_sees_image_models_and_not_speech(
    client: httpx.AsyncClient,
    store: Path,
    switch: dict[str, bool],
    caller: dict[str, Any],
    role: str,
):
    switch["on"] = True
    caller["user"] = _person(role)
    async with client as c:
        listing = await c.get("/api/model-artifacts")
        image = await c.get(_url())
        speech = await c.get(_url(SPEECH_ID, SPEECH_FILE))
    assert _ids(listing.json()) == [IMAGE_ID]
    assert image.status_code == 200 and image.content == IMAGE_BYTES
    assert speech.status_code == 403
    assert SPEECH_BYTES not in speech.content


async def test_a_resume_answers_206_from_exactly_that_offset(
    client: httpx.AsyncClient, store: Path, switch: dict[str, bool]
):
    switch["on"] = True
    start = 1_234
    size = len(IMAGE_BYTES)
    async with client as c:
        whole = await c.get(_url())
        resumed = await c.get(_url(), headers={"Range": f"bytes={start}-"})
        past_end = await c.get(_url(), headers={"Range": f"bytes={size + 5}-"})
    assert whole.status_code == 200
    assert whole.headers["accept-ranges"] == "bytes"
    assert whole.headers["etag"] == f'"{_sha(IMAGE_BYTES)}"'
    assert resumed.status_code == 206
    assert resumed.headers["content-range"] == f"bytes {start}-{size - 1}/{size}"
    assert whole.content[:start] + resumed.content == IMAGE_BYTES
    assert past_end.status_code == 416


async def test_a_head_reports_length_and_digest_without_the_body(
    client: httpx.AsyncClient, store: Path, switch: dict[str, bool]
):
    switch["on"] = True
    async with client as c:
        head = await c.head(_url())
    assert head.status_code == 200
    assert head.content == b""
    assert head.headers["content-length"] == str(len(IMAGE_BYTES))
    assert head.headers["etag"] == f'"{_sha(IMAGE_BYTES)}"'


@pytest.mark.parametrize(
    "tamper, refusal",
    [
        (lambda p: p.write_bytes(IMAGE_BYTES[:-1]), "WRONG_SIZE"),
        (lambda p: p.write_bytes(bytes([IMAGE_BYTES[0] ^ 0xFF]) + IMAGE_BYTES[1:]), "WRONG_DIGEST"),
        (lambda p: p.unlink(), "NOT_ON_DISK"),
    ],
)
async def test_bytes_that_do_not_match_the_pin_are_refused_before_the_body(
    client: httpx.AsyncClient, store: Path, switch: dict[str, bool], tamper: Any, refusal: str
):
    switch["on"] = True
    tamper(store / IMAGE_ID / IMAGE_FILE)
    asr_artifacts.clear_digest_cache()
    async with client as c:
        listing = await c.get("/api/model-artifacts")
        download = await c.get(_url())
        ranged = await c.get(_url(), headers={"Range": "bytes=10-"})
    row = next(a for a in listing.json()["artifacts"] if a["artifactId"] == IMAGE_ID)
    assert row["available"] is False
    assert row["unavailableReason"] == refusal
    assert row["files"][0]["sha256"] is None
    assert row["files"][0]["pinnedSha256"] == _sha(IMAGE_BYTES)
    assert download.status_code == 503
    assert ranged.status_code == 503
    assert "speech" not in download.json()["detail"]


@pytest.mark.parametrize(
    "path",
    [
        f"/api/model-artifacts/{IMAGE_ID}/files/..%2F{SPEECH_ID}%2F{SPEECH_FILE}",
        f"/api/model-artifacts/..%2F{IMAGE_ID}/files/{IMAGE_FILE}",
        f"/api/model-artifacts/{IMAGE_ID}/files/manifest.json",
    ],
)
async def test_a_path_outside_the_pinned_files_is_never_served(
    client: httpx.AsyncClient, store: Path, switch: dict[str, bool], path: str
):
    switch["on"] = True
    (store / IMAGE_ID / "manifest.json").write_text("{}")
    async with client as c:
        response = await c.get(path)
    assert response.status_code == 404
    assert SPEECH_BYTES not in response.content
    assert IMAGE_BYTES[:32] not in response.content


async def test_an_unauthenticated_request_gets_401_and_no_bytes(
    store: Path, switch: dict[str, bool]
):
    switch["on"] = True
    app = FastAPI()
    app.include_router(model_artifacts.router, prefix="/api")
    async with httpx.AsyncClient(
        transport=httpx.ASGITransport(app=app), base_url="http://models.test"
    ) as c:
        listing = await c.get("/api/model-artifacts")
        download = await c.get(_url(), headers={"Range": "bytes=0-9"})
    assert listing.status_code == 401
    assert download.status_code == 401
    assert IMAGE_BYTES[:10] not in download.content
