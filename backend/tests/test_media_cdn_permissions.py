import base64
import json
from types import SimpleNamespace
from urllib.parse import urlsplit

import pytest
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import rsa

from app.core import config
from app.services import media_cdn, records, s3
from app.services.data_explorer import signing

DOMAIN = "d222222abcdef8.cloudfront.net"
UPLOADER = "user-who-uploaded-the-photo"
STRANGER = "user-with-no-grant-at-all"
OBJECT_KEY = f"media/{UPLOADER}/0a1b2c3d4e5f/pit-loom-photo-1.jpg"
STORED = f"https://media-bucket.s3.ap-south-1.amazonaws.com/{OBJECT_KEY}"


def _user(user_id: str) -> SimpleNamespace:
    return SimpleNamespace(id=user_id, role="RESEARCHER", canDownloadDataset=False)


def _node() -> dict:
    return {
        "id": "media-1",
        "originalFilename": "pit-loom.jpg",
        "mediaType": "IMAGE",
        "mimeType": "image/jpeg",
        "uploadedById": UPLOADER,
        "objectKey": OBJECT_KEY,
        "url": STORED,
    }


@pytest.fixture
def cdn_on(monkeypatch):
    private = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    pem = private.private_bytes(
        serialization.Encoding.PEM,
        serialization.PrivateFormat.PKCS8,
        serialization.NoEncryption(),
    )
    settings = SimpleNamespace(
        media_cdn_enabled=True,
        media_cdn_domain=DOMAIN,
        media_cdn_key_pair_id="K3EXAMPLEKEYID",
        media_cdn_private_key=base64.b64encode(pem).decode(),
        media_presigned_reads=True,
        media_presigned_read_ttl_seconds=900,
        aws_s3_bucket="media-bucket-under-test",
        aws_s3_endpoint=None,
        aws_s3_public_base_url=None,
        aws_region="ap-south-1",
        aws_access_key_id="AKIAIOSFODNN7EXAMPLE",
        aws_secret_access_key="wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY",
        aws_s3_sse_algorithm="AES256",
    )
    monkeypatch.setattr(config, "get_settings", lambda: settings)
    monkeypatch.setattr(s3, "get_settings", lambda: settings)
    monkeypatch.setattr(media_cdn, "get_settings", lambda: settings)
    signing.forget()
    yield settings
    signing.forget()


def test_an_entitled_reader_gets_a_cdn_url(cdn_on):
    out = records.public_encode(_node(), _user(UPLOADER))

    assert urlsplit(out["url"]).netloc == DOMAIN
    assert "Key-Pair-Id=" in out["url"]


def test_a_withheld_node_never_gets_a_cdn_url(cdn_on):
    out = records.public_encode(_node(), _user(STRANGER))

    assert DOMAIN not in json.dumps(out)
    assert "objectKey" not in out
