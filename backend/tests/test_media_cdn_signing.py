import base64
import json
from types import SimpleNamespace
from urllib.parse import parse_qs, unquote, urlsplit

import pytest
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import padding, rsa

from app.services import media_cdn, s3
from app.services.data_explorer import downloads, signing

DOMAIN = "d111111abcdef8.cloudfront.net"
KEY_PAIR_ID = "K2JCJMDEHXQW5F"
OBJECT_KEY = "media/user-the-researcher/0f4c9a/pit loom (1).jpg"
NOW = 1_800_000_000


@pytest.fixture(scope="module")
def key_pair():
    private = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    pem = private.private_bytes(
        serialization.Encoding.PEM,
        serialization.PrivateFormat.PKCS8,
        serialization.NoEncryption(),
    )
    return private.public_key(), base64.b64encode(pem).decode(), pem.decode()


@pytest.fixture
def configure(monkeypatch, key_pair):
    monkeypatch.setattr(media_cdn, "_clock", lambda: NOW)

    def _set(**overrides):
        values = {
            "media_cdn_enabled": True,
            "media_cdn_domain": DOMAIN,
            "media_cdn_key_pair_id": KEY_PAIR_ID,
            "media_cdn_private_key": key_pair[1],
            "aws_s3_bucket": "media-bucket-under-test",
            "aws_s3_endpoint": None,
            "aws_s3_public_base_url": None,
            "aws_region": "ap-south-1",
            "aws_access_key_id": "AKIAIOSFODNN7EXAMPLE",
            "aws_secret_access_key": "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY",
        }
        values.update(overrides)
        stub = SimpleNamespace(**values)
        monkeypatch.setattr(s3, "get_settings", lambda: stub)
        monkeypatch.setattr(media_cdn, "get_settings", lambda: stub)
        signing.forget()
        return stub

    yield _set
    signing.forget()


def _query(url: str) -> dict[str, str]:
    return {name: values[0] for name, values in parse_qs(urlsplit(url).query).items()}


def _sign(object_key: str = OBJECT_KEY, **kwargs) -> str:
    return s3.presign_get_url(
        object_key,
        filename=kwargs.pop("filename", "pit loom.jpg"),
        mime_type=kwargs.pop("mime_type", "image/jpeg"),
        **kwargs,
    )


def test_a_cdn_url_names_the_object_the_key_and_the_same_expiry(configure):
    configure()
    url = _sign()
    parts = urlsplit(url)
    query = _query(url)

    assert parts.scheme == "https"
    assert parts.netloc == DOMAIN
    assert parts.path == "/media/user-the-researcher/0f4c9a/pit%20loom%20%281%29.jpg"
    assert unquote(parts.path).lstrip("/") == OBJECT_KEY
    assert query["Key-Pair-Id"] == KEY_PAIR_ID
    assert query["Expires"] == str(NOW + 900)
    assert query["response-content-type"] == "image/jpeg"
    assert query["response-content-disposition"].startswith("attachment")
    assert not any(name.startswith("X-Amz-") for name in query)


def test_the_lifetime_a_caller_asks_for_is_the_lifetime_signed(configure):
    configure()
    assert _query(_sign(expires_in=21_600))["Expires"] == str(NOW + 21_600)
    assert _query(_sign(expires_in=60, filename="other.jpg"))["Expires"] == str(NOW + 60)


def test_inline_reads_stay_inline(configure):
    configure()
    query = _query(_sign(disposition="inline"))
    assert query["response-content-disposition"].startswith("inline")


def test_the_signature_verifies_against_the_canned_policy(configure, key_pair):
    configure()
    url = _sign()
    resource, _, signed = url.partition("&Expires=")
    query = _query(url)
    policy = json.dumps(
        {
            "Statement": [
                {
                    "Resource": resource,
                    "Condition": {"DateLessThan": {"AWS:EpochTime": int(query["Expires"])}},
                }
            ]
        },
        separators=(",", ":"),
    )
    signature = base64.b64decode(
        query["Signature"].replace("-", "+").replace("_", "=").replace("~", "/")
    )

    key_pair[0].verify(signature, policy.encode(), padding.PKCS1v15(), hashes.SHA1())
    assert signed.startswith(query["Expires"])


def test_a_pem_with_escaped_newlines_signs_the_same_way(configure, key_pair):
    configure(media_cdn_private_key=key_pair[2].replace("\n", "\\n"))
    assert urlsplit(_sign()).netloc == DOMAIN


def test_with_the_switch_off_reads_stay_on_s3(configure):
    configure(media_cdn_enabled=False)
    url = _sign()
    query = _query(url)

    assert "amazonaws.com" in urlsplit(url).netloc
    assert query["X-Amz-Expires"] == "900"
    assert "Key-Pair-Id" not in query


@pytest.mark.parametrize(
    "overrides",
    [
        {"media_cdn_domain": ""},
        {"media_cdn_key_pair_id": None},
        {"media_cdn_private_key": ""},
        {"media_cdn_private_key": "bm90IGEga2V5"},
    ],
)
def test_an_incomplete_cdn_setting_falls_back_to_s3(configure, overrides):
    configure(**overrides)
    assert "amazonaws.com" in urlsplit(_sign()).netloc


@pytest.mark.parametrize(
    "object_key", ["backups/designer-portal/2026-12-12.dump", "tfstate/designer-portal.tfstate"]
)
def test_backups_and_state_are_never_signed_for_the_cdn(configure, object_key):
    configure()
    assert "amazonaws.com" in urlsplit(_sign(object_key)).netloc


def test_turning_the_switch_never_serves_a_url_cached_for_the_other_path(configure):
    configure(media_cdn_enabled=False)
    before = _sign()
    configure()
    after = _sign()

    assert "amazonaws.com" in urlsplit(before).netloc
    assert urlsplit(after).netloc == DOMAIN


def test_a_signed_url_is_reused_for_the_same_window_as_before(configure):
    configure()
    first, window = s3.presign_get_url_aged(
        OBJECT_KEY, filename="pit loom.jpg", mime_type="image/jpeg", expires_in=900
    )
    second, _ = s3.presign_get_url_aged(
        OBJECT_KEY, filename="pit loom.jpg", mime_type="image/jpeg", expires_in=900
    )

    assert first == second
    assert window == signing.reuse_window(900)


def test_a_download_redirects_to_the_cdn_with_the_same_cache_header(configure):
    configure()
    media = SimpleNamespace(
        id="media-1",
        objectKey=OBJECT_KEY,
        mimeType="image/jpeg",
        originalFilename="pit loom.jpg",
        mediaType="IMAGE",
        url=None,
    )

    response = downloads.original_redirect(media)

    assert response.status_code == 307
    assert urlsplit(response.headers["location"]).netloc == DOMAIN
    assert response.headers["cache-control"] == f"private, max-age={signing.reuse_window(900)}"


def test_a_preview_redirects_inline_to_the_cdn(configure):
    configure()
    media = SimpleNamespace(
        id="media-1",
        objectKey=OBJECT_KEY,
        mimeType="image/jpeg",
        originalFilename="pit loom.jpg",
        mediaType="IMAGE",
        url=None,
    )

    response = downloads.preview_redirect(media)
    location = response.headers["location"]

    assert urlsplit(location).netloc == DOMAIN
    assert _query(location)["response-content-disposition"].startswith("inline")
