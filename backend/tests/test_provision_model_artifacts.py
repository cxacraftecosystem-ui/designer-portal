import hashlib
import io
from pathlib import Path

import pytest

from app.scripts import provision_model_artifacts as provisioning
from app.scripts.provision_model_artifacts import (
    HEADROOM_BYTES,
    PlannedFile,
    ProvisioningRefused,
    env_values,
    install_file,
    main,
    parse_urls,
    planned_files,
    provision,
    resolve_store_root,
    wanted_files,
)
from app.services.asr_artifacts import IMAGE_MODEL_ARTIFACTS

GOOD = b"learned model bytes" * 64
OTHER = b"runtime binary bytes" * 32


def _planned(artifact_id: str, file_name: str, body: bytes) -> PlannedFile:
    return PlannedFile(artifact_id, file_name, hashlib.sha256(body).hexdigest(), len(body))


PLAN = (_planned("teed-test", "model.fp32.onnx", GOOD), _planned("ort-test", "ort.wasm", OTHER))
BODIES = {PLAN[0].key: GOOD, PLAN[1].key: OTHER}
URLS = {planned.key: f"https://bucket.example/{planned.key}?signed" for planned in PLAN}
PLENTY = 1 << 40


class Store:
    def __init__(self, bodies: dict[str, bytes]):
        self.bodies = bodies
        self.fetched: list[str] = []

    def fetch(self, url: str, destination: Path) -> None:
        key = url.removeprefix("https://bucket.example/").removesuffix("?signed")
        self.fetched.append(key)
        destination.write_bytes(self.bodies[key])


def _provision(root: Path, store: Store, *, free: int = PLENTY) -> list[str]:
    return provision(root, PLAN, URLS, fetch=store.fetch, free_bytes=lambda _: free)


def test_the_plan_is_every_pinned_image_file_except_the_withheld_denoiser():
    plan = planned_files()
    pinned = [
        (a.artifact_id, f.file_name, f.sha256, f.bytes)
        for a in IMAGE_MODEL_ARTIFACTS
        if a.role != "denoise"
        for f in a.files
    ]
    assert [(p.artifact_id, p.file_name, p.sha256, p.bytes) for p in plan] == pinned
    assert [p.key for p in plan] == [
        "model-artifacts/teed-biped-5-opset17/model.fp32.onnx",
        "model-artifacts/onnxruntime-web-1.31.1/ort-wasm-simd-threaded.wasm",
        "model-artifacts/onnxruntime-web-1.31.1/ort-wasm-simd-threaded.asyncify.wasm",
    ]
    assert sum(p.bytes for p in plan) == 43_851_175
    assert any(a.role == "denoise" for a in IMAGE_MODEL_ARTIFACTS)


def test_the_store_root_follows_the_api_and_a_missing_one_is_pinned(tmp_path: Path):
    env = tmp_path / ".env"
    env.write_text("DATABASE_URL=x\nMODEL_ARTIFACT_DIR=\" /srv/models \"\nASR_MODEL_DIR=/srv/asr\n")
    assert resolve_store_root(env) == Path("/srv/models")
    env.write_text("MODEL_ARTIFACT_DIR=\nASR_MODEL_DIR='/srv/asr'\n")
    assert resolve_store_root(env) == Path("/srv/asr")
    env.write_text("DATABASE_URL=x\nMODEL_ARTIFACT_DIR=   \n")
    assert resolve_store_root(env, default=tmp_path / "store") == tmp_path / "store"
    pinned = {"DATABASE_URL": "x", "MODEL_ARTIFACT_DIR": str(tmp_path / "store")}
    assert env_values(env.read_text()) == pinned
    assert env.read_text().count("MODEL_ARTIFACT_DIR=") == 1


def test_files_are_fetched_verified_and_published_by_rename(tmp_path: Path):
    store = Store(BODIES)
    report = _provision(tmp_path, store)
    assert store.fetched == [PLAN[0].key, PLAN[1].key]
    assert (tmp_path / "teed-test" / "model.fp32.onnx").read_bytes() == GOOD
    assert (tmp_path / "ort-test" / "ort.wasm").read_bytes() == OTHER
    names = sorted(p.name for p in tmp_path.rglob("*"))
    assert names == ["model.fp32.onnx", "ort-test", "ort.wasm", "teed-test"]
    assert all(": installed (" in line for line in report)


def test_a_second_run_skips_every_file_whose_digest_matches(tmp_path: Path):
    _provision(tmp_path, Store(BODIES))
    store = Store(BODIES)
    report = _provision(tmp_path, store)
    assert store.fetched == []
    assert all(": already in place (" in line for line in report)


def test_a_file_with_the_right_length_and_the_wrong_bytes_is_fetched_again(tmp_path: Path):
    _provision(tmp_path, Store(BODIES))
    live = tmp_path / "teed-test" / "model.fp32.onnx"
    live.write_bytes(bytes(len(GOOD)))
    assert wanted_files(tmp_path, PLAN) == (PLAN[0],)
    store = Store(BODIES)
    _provision(tmp_path, store)
    assert store.fetched == [PLAN[0].key]
    assert live.read_bytes() == GOOD


@pytest.mark.parametrize(
    "body",
    [GOOD[:-1], bytes([GOOD[0] ^ 0xFF]) + GOOD[1:]],
    ids=["WRONG_SIZE", "WRONG_DIGEST"],
)
def test_fetched_bytes_that_do_not_match_the_pin_are_refused_and_never_go_live(
    tmp_path: Path, body: bytes
):
    live = tmp_path / "teed-test" / "model.fp32.onnx"
    live.parent.mkdir()
    live.write_bytes(b"what was there before")
    with pytest.raises(ProvisioningRefused, match="the pin is"):
        install_file(tmp_path, PLAN[0], URLS[PLAN[0].key], Store({PLAN[0].key: body}).fetch)
    assert live.read_bytes() == b"what was there before"
    assert [p.name for p in live.parent.iterdir()] == ["model.fp32.onnx"]


def test_a_refused_file_stops_the_run_before_the_next_one(tmp_path: Path):
    store = Store({PLAN[0].key: GOOD[:10], PLAN[1].key: OTHER})
    with pytest.raises(ProvisioningRefused):
        _provision(tmp_path, store)
    assert store.fetched == [PLAN[0].key]
    assert not (tmp_path / "teed-test" / "model.fp32.onnx").exists()


def test_a_wanted_file_without_a_download_address_is_refused(tmp_path: Path):
    one = {PLAN[0].key: URLS[PLAN[0].key]}
    with pytest.raises(ProvisioningRefused, match="no download address"):
        provision(tmp_path, PLAN, one, fetch=Store(BODIES).fetch, free_bytes=lambda _: PLENTY)


def test_too_little_disk_is_refused_before_anything_is_fetched(tmp_path: Path):
    store = Store(BODIES)
    with pytest.raises(ProvisioningRefused, match="bytes free"):
        _provision(tmp_path, store, free=len(GOOD) + len(OTHER) + HEADROOM_BYTES - 1)
    assert store.fetched == []


def test_download_lines_must_name_a_model_key_and_an_https_address():
    assert parse_urls([f"{PLAN[0].key} https://x/y\n", "\n"]) == {PLAN[0].key: "https://x/y"}
    bad_lines = (
        "../etc/passwd https://x",
        f"{PLAN[0].key} http://x",
        "model-artifacts/a/../b https://x",
    )
    for bad in bad_lines:
        with pytest.raises(ProvisioningRefused):
            parse_urls([bad])


def test_the_command_line_plans_then_installs_and_exits_1_on_a_mismatch(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch, capsys: pytest.CaptureFixture[str]
):
    monkeypatch.setattr(provisioning, "planned_files", lambda: PLAN)
    env = tmp_path / ".env"
    env.write_text(f"MODEL_ARTIFACT_DIR={tmp_path / 'store'}\n")
    assert main(["plan", "--env-file", str(env)]) == 0
    assert capsys.readouterr().out.split() == [p.key for p in PLAN]
    lines = io.StringIO("".join(f"{key} {url}\n" for key, url in URLS.items()))
    install = ["install", "--env-file", str(env)]
    tampered = Store({PLAN[0].key: GOOD, PLAN[1].key: OTHER[::-1]})
    assert main(install, stdin=lines, fetch=tampered.fetch, free_bytes=lambda _: PLENTY) == 1
    assert "model files refused" in capsys.readouterr().err
    assert not (tmp_path / "store" / "ort-test" / "ort.wasm").exists()
    lines.seek(0)
    assert main(install, stdin=lines, fetch=Store(BODIES).fetch, free_bytes=lambda _: PLENTY) == 0
    assert "?signed" not in capsys.readouterr().out
    assert main(["plan", "--env-file", str(env)]) == 0
    assert capsys.readouterr().out == ""


DEPLOY = Path(__file__).resolve().parents[2] / ".github" / "workflows" / "deploy-backend.yml"


@pytest.mark.skipif(not DEPLOY.exists(), reason="the deploy workflow is not in this checkout")
def test_the_release_deploy_turns_the_models_on_and_provisions_their_files_before_the_switch():
    text = DEPLOY.read_text(encoding="utf-8")
    pin = text.index("      - name: Pin the learned trace models switch")
    fetch = text.index("      - name: Provision the learned model files")
    switch = text.index("      - name: Migrate, start the new release beside the live one")
    assert pin < fetch < switch
    pin_step, fetch_step = text[pin:fetch], text[fetch:switch]
    assert "TRACE_IMAGE_MODELS_ENABLED: ${{ vars.TRACE_IMAGE_MODELS_ENABLED }}" in pin_step
    assert '"") flag=true ;;' in pin_step
    assert "printf 'TRACE_IMAGE_MODELS_ENABLED=%s" in pin_step
    assert "if: env.TRACE_IMAGE_MODELS_FLAG == 'true'" in fetch_step
    assert "secrets.MODEL_ARTIFACTS_READ_AWS_ACCESS_KEY_ID" in fetch_step
    assert "-m app.scripts.provision_model_artifacts" in fetch_step
    assert '"$provision plan --env-file .env"' in fetch_step
    assert '"$provision install --env-file .env"' in fetch_step
    assert "aws s3 presign" in fetch_step
    assert "aws s3 cp" not in fetch_step
