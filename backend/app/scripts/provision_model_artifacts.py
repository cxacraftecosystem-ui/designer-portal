import argparse
import hashlib
import os
import re
import shutil
import ssl
import sys
import urllib.request
from collections.abc import Callable, Iterable, Mapping
from dataclasses import dataclass
from pathlib import Path

from app.services.asr_artifacts import IMAGE_MODEL_ARTIFACTS

__all__ = [
    "DEFAULT_STORE_ROOT",
    "HEADROOM_BYTES",
    "PINNED_STORE_KEY",
    "STORE_KEYS",
    "WITHHELD_ROLES",
    "PlannedFile",
    "ProvisioningRefused",
    "env_values",
    "file_digest",
    "install_file",
    "is_in_place",
    "main",
    "parse_urls",
    "pin_env_value",
    "planned_files",
    "provision",
    "resolve_store_root",
    "wanted_files",
]

DEFAULT_STORE_ROOT = Path("/home/ubuntu/app/model-artifacts")
STORE_KEYS = ("MODEL_ARTIFACT_DIR", "ASR_MODEL_DIR")
PINNED_STORE_KEY = "MODEL_ARTIFACT_DIR"
WITHHELD_ROLES = frozenset({"denoise"})
KEY_PREFIX = "model-artifacts"
HEADROOM_BYTES = 1 << 30
CHUNK_BYTES = 1 << 20
FETCH_TIMEOUT_SECONDS = 120
_KEY_SHAPE = re.compile(r"^model-artifacts/[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$")

Fetch = Callable[[str, Path], None]
FreeBytes = Callable[[Path], int]


class ProvisioningRefused(Exception):
    pass


@dataclass(frozen=True)
class PlannedFile:
    artifact_id: str
    file_name: str
    sha256: str
    bytes: int

    @property
    def key(self) -> str:
        return f"{KEY_PREFIX}/{self.artifact_id}/{self.file_name}"

    def path(self, root: Path) -> Path:
        return root / self.artifact_id / self.file_name


def planned_files(artifacts: Iterable = IMAGE_MODEL_ARTIFACTS) -> tuple[PlannedFile, ...]:
    return tuple(
        PlannedFile(artifact.artifact_id, entry.file_name, entry.sha256, entry.bytes)
        for artifact in artifacts
        if artifact.role not in WITHHELD_ROLES
        for entry in artifact.files
    )


def env_values(text: str) -> dict[str, str]:
    values: dict[str, str] = {}
    for line in text.splitlines():
        stripped = line.strip()
        if not stripped or stripped.startswith("#") or "=" not in stripped:
            continue
        key, _, raw = stripped.partition("=")
        key = key.strip().removeprefix("export ").strip()
        value = raw.strip()
        if len(value) >= 2 and value[0] == value[-1] and value[0] in "\"'":
            value = value[1:-1]
        values[key] = value.strip()
    return values


def pin_env_value(env_file: Path, key: str, value: str) -> None:
    text = env_file.read_text(encoding="utf-8") if env_file.exists() else ""
    kept = [line for line in text.splitlines() if not line.startswith(f"{key}=")]
    kept.append(f"{key}={value}")
    with env_file.open("w", encoding="utf-8") as handle:
        handle.write("\n".join(kept) + "\n")


def resolve_store_root(
    env_file: Path,
    *,
    keys: tuple[str, ...] = STORE_KEYS,
    default: Path = DEFAULT_STORE_ROOT,
) -> Path:
    env = env_values(env_file.read_text(encoding="utf-8")) if env_file.exists() else {}
    for key in keys:
        configured = env.get(key, "").strip()
        if configured:
            return Path(configured)
    pin_env_value(env_file, PINNED_STORE_KEY, str(default))
    return default


def file_digest(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(CHUNK_BYTES), b""):
            digest.update(chunk)
    return digest.hexdigest()


def is_in_place(root: Path, planned: PlannedFile) -> bool:
    path = planned.path(root)
    try:
        if not path.is_file() or path.stat().st_size != planned.bytes:
            return False
        return file_digest(path) == planned.sha256
    except OSError:
        return False


def wanted_files(root: Path, plan: Iterable[PlannedFile]) -> tuple[PlannedFile, ...]:
    return tuple(planned for planned in plan if not is_in_place(root, planned))


def _existing_ancestor(path: Path) -> Path:
    for candidate in (path, *path.parents):
        if candidate.exists():
            return candidate
    return path


def _check_room(root: Path, wanted: tuple[PlannedFile, ...], free_bytes: FreeBytes) -> None:
    needed = sum(planned.bytes for planned in wanted)
    if needed == 0:
        return
    free = free_bytes(_existing_ancestor(root))
    if free < needed + HEADROOM_BYTES:
        raise ProvisioningRefused(
            f"{free} bytes free under {root}; the model files need {needed} "
            f"plus {HEADROOM_BYTES} spare."
        )


def _fsync_dir(directory: Path) -> None:
    try:
        descriptor = os.open(directory, os.O_RDONLY)
    except OSError:
        return
    try:
        os.fsync(descriptor)
    except OSError:
        pass
    finally:
        os.close(descriptor)


def install_file(root: Path, planned: PlannedFile, url: str, fetch: Fetch) -> None:
    final = planned.path(root)
    final.parent.mkdir(parents=True, exist_ok=True)
    staged = final.with_name(f".{final.name}.staged")
    try:
        staged.unlink(missing_ok=True)
        fetch(url, staged)
        size = staged.stat().st_size
        if size != planned.bytes:
            raise ProvisioningRefused(
                f"{planned.key}: fetched {size} bytes, the pin is {planned.bytes}."
            )
        digest = file_digest(staged)
        if digest != planned.sha256:
            raise ProvisioningRefused(
                f"{planned.key}: fetched SHA-256 {digest}, the pin is {planned.sha256}."
            )
        staged.chmod(0o644)
        os.replace(staged, final)
        _fsync_dir(final.parent)
    finally:
        staged.unlink(missing_ok=True)


def provision(
    root: Path,
    plan: Iterable[PlannedFile],
    urls: Mapping[str, str],
    *,
    fetch: Fetch,
    free_bytes: FreeBytes,
) -> list[str]:
    plan = tuple(plan)
    wanted = wanted_files(root, plan)
    unsigned = [planned.key for planned in wanted if planned.key not in urls]
    if unsigned:
        raise ProvisioningRefused(f"no download address for {', '.join(unsigned)}.")
    _check_room(root, wanted, free_bytes)
    for planned in wanted:
        install_file(root, planned, urls[planned.key], fetch)
    left = wanted_files(root, plan)
    if left:
        names = ", ".join(planned.key for planned in left)
        raise ProvisioningRefused(f"still not in place: {names}.")
    fetched = {planned.key for planned in wanted}
    return [_report_line(planned, planned.key in fetched) for planned in plan]


def _report_line(planned: PlannedFile, fetched: bool) -> str:
    state = "installed" if fetched else "already in place"
    return f"{planned.key}: {state} ({planned.bytes} bytes, SHA-256 {planned.sha256})"


def parse_urls(lines: Iterable[str]) -> dict[str, str]:
    urls: dict[str, str] = {}
    for line in lines:
        stripped = line.strip()
        if not stripped:
            continue
        key, _, url = stripped.partition(" ")
        if not _KEY_SHAPE.match(key) or not url.startswith("https://"):
            raise ProvisioningRefused(
                "a download line is not '<model-artifacts key> <https address>'."
            )
        urls[key] = url.strip()
    return urls


def _tls_context() -> ssl.SSLContext:
    try:
        import certifi

        return ssl.create_default_context(cafile=certifi.where())
    except ImportError:
        return ssl.create_default_context()


def fetch_url(url: str, destination: Path) -> None:
    context = _tls_context()
    with (
        urllib.request.urlopen(url, timeout=FETCH_TIMEOUT_SECONDS, context=context) as response,
        destination.open("wb") as handle,
    ):
        shutil.copyfileobj(response, handle, CHUNK_BYTES)
        handle.flush()
        os.fsync(handle.fileno())


def _free_bytes(path: Path) -> int:
    return shutil.disk_usage(path).free


def main(
    argv: list[str] | None = None,
    *,
    stdin: Iterable[str] | None = None,
    fetch: Fetch = fetch_url,
    free_bytes: FreeBytes = _free_bytes,
) -> int:
    parser = argparse.ArgumentParser(prog="provision_model_artifacts")
    parser.add_argument("command", choices=("plan", "install"))
    parser.add_argument("--env-file", type=Path, required=True)
    parser.add_argument("--default-root", type=Path, default=DEFAULT_STORE_ROOT)
    args = parser.parse_args(argv)
    root = resolve_store_root(args.env_file, default=args.default_root)
    plan = planned_files()
    try:
        if args.command == "plan":
            for planned in wanted_files(root, plan):
                print(planned.key)
            return 0
        urls = parse_urls(stdin if stdin is not None else sys.stdin)
        for line in provision(root, plan, urls, fetch=fetch, free_bytes=free_bytes):
            print(line)
        return 0
    except (ProvisioningRefused, OSError) as refusal:
        print(f"model files refused: {refusal}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
