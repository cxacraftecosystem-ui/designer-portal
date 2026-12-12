from __future__ import annotations

import base64
import binascii
import time
from dataclasses import dataclass
from datetime import UTC, datetime
from functools import lru_cache
from typing import Any
from urllib.parse import quote

from app.core.config import get_settings

NEVER_SERVED = ("backups/", "tfstate/")

_clock = time.time


@dataclass(frozen=True, slots=True, eq=False)
class Edge:
    domain: str
    key_pair_id: str
    private_key: Any

    @property
    def marker(self) -> tuple[str, str]:
        return (self.domain, self.key_pair_id)


def _pem(raw: str) -> bytes:
    text = raw.strip()
    if text.startswith("-----BEGIN"):
        return text.replace("\\n", "\n").encode()
    try:
        return base64.b64decode(text, validate=True)
    except (binascii.Error, ValueError):
        return b""


@lru_cache(maxsize=2)
def _load_key(raw: str) -> Any:
    from cryptography.hazmat.primitives import serialization

    pem = _pem(raw)
    if not pem:
        return None
    try:
        return serialization.load_pem_private_key(pem, password=None)
    except (TypeError, ValueError):
        return None


def _domain(raw: Any) -> str:
    text = str(raw or "").strip()
    for scheme in ("https://", "http://"):
        text = text.removeprefix(scheme)
    return text.strip("/")


def edge(settings: Any = None) -> Edge | None:
    settings = get_settings() if settings is None else settings
    if not getattr(settings, "media_cdn_enabled", False):
        return None
    domain = _domain(getattr(settings, "media_cdn_domain", None))
    key_pair_id = str(getattr(settings, "media_cdn_key_pair_id", None) or "").strip()
    raw = str(getattr(settings, "media_cdn_private_key", None) or "")
    if not domain or not key_pair_id or not raw.strip():
        return None
    private_key = _load_key(raw)
    if private_key is None:
        return None
    return Edge(domain, key_pair_id, private_key)


def serves(object_key: Any) -> bool:
    key = str(object_key or "").lstrip("/")
    return bool(key) and not key.startswith(NEVER_SERVED)


def edge_for(object_key: Any, settings: Any = None) -> Edge | None:
    return edge(settings) if serves(object_key) else None


def resource_url(domain: str, object_key: str, *, mime_type: str, disposition: str) -> str:
    path = quote(str(object_key).lstrip("/"), safe="/-_.~")
    query = "&".join(
        f"{name}={quote(value, safe='-_.~')}"
        for name, value in (
            ("response-content-disposition", disposition),
            ("response-content-type", mime_type),
        )
    )
    return f"https://{domain}/{path}?{query}"


def signed_url(
    target: Edge,
    object_key: str,
    *,
    mime_type: str,
    disposition: str,
    expires_in: int,
) -> str:
    from botocore.signers import CloudFrontSigner
    from cryptography.hazmat.primitives import hashes
    from cryptography.hazmat.primitives.asymmetric import padding

    expires_at = datetime.fromtimestamp(int(_clock()) + int(expires_in), UTC)

    def rsa_signer(message: bytes) -> bytes:
        return target.private_key.sign(message, padding.PKCS1v15(), hashes.SHA1())

    url = resource_url(target.domain, object_key, mime_type=mime_type, disposition=disposition)
    return CloudFrontSigner(target.key_pair_id, rsa_signer).generate_presigned_url(
        url, date_less_than=expires_at
    )
