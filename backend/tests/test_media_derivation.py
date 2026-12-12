import asyncio
import inspect
import math
from types import SimpleNamespace

import pytest
from fastapi import HTTPException

from app.api.routes import media as media_routes
from app.schemas.media import MediaCompleteRequest
from app.services import media_derivation, media_naming, records

GOOD = {
    "method": "CLEAN_PHOTO",
    "engineVersion": "trace-engine 1.4.0",
    "params": {"denoise": "AUTO", "multiplier": 1.0},
    "sigmaYBefore": 7.5,
    "sigmaYAfter": 1.25,
    "flattened": False,
}


class FakeMedia:
    def __init__(self, rows):
        self.rows = rows

    async def find_unique(self, where):
        return next((row for row in self.rows if row.id == where["id"]), None)

    async def find_first(self, where):
        return next(
            (
                row
                for row in self.rows
                if getattr(row, "derivedFromId", None) == where["derivedFromId"]
            ),
            None,
        )

    async def find_many(self, where, order=None):
        wanted = set(where["derivedFromId"]["in"])
        found = [
            row
            for row in self.rows
            if getattr(row, "derivedFromId", None) in wanted
            and getattr(row, "removedAt", None) is None
        ]
        return sorted(found, key=lambda row: (row.createdAt, row.id), reverse=True)


def _row(media_id, **fields):
    base = {
        "id": media_id,
        "mediaType": "IMAGE",
        "mimeType": "image/jpeg",
        "uploadedById": "user-a",
        "removedAt": None,
        "derivedFromId": None,
        "derivation": None,
        "linkedRecordType": "product",
        "linkedRecordId": "product-1",
        "artisanId": "artisan-1",
        "craftId": None,
        "workshopId": "workshop-1",
        "designWorkshopId": None,
        "productId": "product-1",
        "toolId": None,
        "questionnaireInterviewId": None,
        "createdAt": 1,
    }
    base.update(fields)
    return SimpleNamespace(**base)


def _payload(**fields):
    body = {
        "originalFilename": "FieldRepository_Product_2026-12-11_Cleaned-Photo.jpg",
        "mediaType": "IMAGE",
        "mimeType": "image/jpeg",
        "sizeBytes": 2048,
        "objectKey": "media/user-b/0123456789abcdef0123456789abcdef/x.jpg",
        "derivedFromId": "orig",
        "derivation": dict(GOOD),
    }
    body.update(fields)
    return MediaCompleteRequest(**body)


def _use(monkeypatch, rows, readable=True):
    monkeypatch.setattr(media_derivation, "db", SimpleNamespace(mediafile=FakeMedia(rows)))

    async def allow(viewer, row):
        return readable

    monkeypatch.setattr(records, "media_readable", allow)


def _refused(coro):
    with pytest.raises(HTTPException) as caught:
        asyncio.run(coro)
    return caught.value


def test_a_complete_provenance_is_kept_as_sent():
    checked = media_derivation.checked_derivation(GOOD)
    assert checked == {**GOOD, "deblocked": False}


def test_the_engine_report_is_taken_as_the_engine_spells_it():
    report = {
        "method": "CLEAN_PHOTO",
        "engineVersion": "1.1.0",
        "params": {
            "mode": "AUTO",
            "strength": 1,
            "appliedMode": "BILATERAL",
            "effectiveSigma": 4.2,
        },
        "sigmaY_before": 4.2,
        "sigmaY_after": 0.9,
        "sigmaCb": 2.5,
        "sigmaCr": 1.5,
        "blockiness": 1.1,
        "deblocked": False,
        "flattened": False,
        "width": 4000,
        "height": 3000,
    }
    checked = media_derivation.checked_derivation(report)
    assert checked["sigmaYBefore"] == 4.2 and checked["sigmaYAfter"] == 0.9
    assert "sigmaY_before" not in checked and "sigmaY_after" not in checked
    assert (checked["sigmaCb"], checked["width"], checked["deblocked"]) == (2.5, 4000.0, False)
    assert checked["params"] == report["params"]


@pytest.mark.parametrize(
    "change",
    [
        {"method": "SHARPEN"},
        {"method": None},
        {"engineVersion": ""},
        {"engineVersion": "v" * 65},
        {"params": ["not", "an", "object"]},
        {"params": {"blob": "x" * 9000}},
        {"sigmaYBefore": math.nan},
        {"sigmaYAfter": "low"},
        {"sigmaYAfter": True},
        {"flattened": "yes"},
        {"deblocked": "no"},
        {"blockiness": math.inf},
        {"sigmaYBefore": None, "sigmaY_before": "noisy"},
    ],
)
def test_a_provenance_that_does_not_say_how_the_copy_was_made_is_refused(change):
    with pytest.raises(HTTPException) as caught:
        media_derivation.checked_derivation({**GOOD, **change})
    assert caught.value.status_code == 422
    assert caught.value.detail == media_derivation.PROVENANCE_REFUSAL


def test_an_ordinary_upload_names_no_original(monkeypatch):
    _use(monkeypatch, [])
    plain = _payload(derivedFromId=None, derivation=None)
    assert asyncio.run(media_derivation.original_for(plain, SimpleNamespace(id="user-b"))) is None


def test_a_provenance_without_its_original_is_refused(monkeypatch):
    _use(monkeypatch, [])
    refused = _refused(media_derivation.original_for(_payload(derivedFromId=None), None))
    assert (refused.status_code, refused.detail) == (422, media_derivation.NO_ORIGINAL)


def test_a_missing_or_removed_original_is_not_found(monkeypatch):
    _use(monkeypatch, [_row("gone", removedAt="2026-12-01")])
    assert (
        _refused(media_derivation.original_for(_payload(derivedFromId="absent"), None)).status_code
        == 404
    )
    assert (
        _refused(media_derivation.original_for(_payload(derivedFromId="gone"), None)).status_code
        == 404
    )


def test_an_original_the_caller_cannot_open_is_forbidden(monkeypatch):
    _use(monkeypatch, [_row("orig")], readable=False)
    refused = _refused(media_derivation.original_for(_payload(), SimpleNamespace(id="user-b")))
    assert (refused.status_code, refused.detail) == (403, media_derivation.ORIGINAL_HIDDEN)


def test_only_a_photo_has_a_cleaned_copy(monkeypatch):
    _use(monkeypatch, [_row("orig", mediaType="AUDIO", mimeType="audio/mpeg")])
    assert _refused(media_derivation.original_for(_payload(), None)).status_code == 422
    _use(monkeypatch, [_row("orig")])
    video = _payload(mediaType="VIDEO", mimeType="video/mp4")
    assert (
        _refused(media_derivation.original_for(video, None)).detail == media_derivation.NOT_AN_IMAGE
    )


def test_the_copy_remembers_whose_photo_it_was_even_through_a_second_cleaning(monkeypatch):
    first = _row("orig")
    second = _row(
        "copy-1",
        uploadedById="user-b",
        derivedFromId="orig",
        derivation={**GOOD, media_derivation.ORIGIN_KEY: "user-a"},
    )
    _use(monkeypatch, [first, second])
    original, derivation = asyncio.run(media_derivation.original_for(_payload(), None))
    assert original is first and derivation[media_derivation.ORIGIN_KEY] == "user-a"
    _, again = asyncio.run(media_derivation.original_for(_payload(derivedFromId="copy-1"), None))
    assert again[media_derivation.ORIGIN_KEY] == "user-a"


def test_the_copy_takes_the_original_record_links_over_what_the_client_sent():
    original = _row("orig")
    sent = _payload(linkedRecordType="tool", linkedRecordId="tool-9")
    linked = media_derivation.with_original_links(sent, original)
    assert (linked.linkedRecordType, linked.linkedRecordId) == ("product", "product-1")
    data = {"objectKey": sent.objectKey, "toolId": "tool-9", "artisanId": None}
    media_derivation.apply(data, original, dict(GOOD))
    assert data["productId"] == "product-1" and data["workshopId"] == "workshop-1"
    assert data["artisanId"] == "artisan-1" and "toolId" not in data
    assert data["derivedFromId"] == "orig"
    assert getattr(data["derivation"], "data", None) == GOOD


def test_lists_say_which_photos_have_cleaned_copies():
    copies = [
        _row("copy-old", derivedFromId="orig", createdAt=1),
        _row("copy-new", derivedFromId="orig", createdAt=2),
        _row("copy-removed", derivedFromId="orig", createdAt=3, removedAt="2026-12-02"),
    ]
    original = _row("orig", derivedCopies=copies)
    encoded = [
        {"id": "orig", "derivedCopies": [{"id": "copy-old"}]},
        {"id": "copy-new", "derivedFromId": "orig"},
    ]
    media_derivation.annotate([original, copies[1]], encoded)
    assert encoded[0]["derivedCopyIds"] == ["copy-new", "copy-old"]
    assert "derivedCopies" not in encoded[0]
    assert encoded[1]["derivedCopyIds"] == [] and encoded[1]["derivedFromId"] == "orig"


def test_an_original_with_a_cleaned_copy_cannot_be_deleted():
    copy = _row("copy", derivedFromId="orig")
    with pytest.raises(HTTPException) as caught:
        media_derivation.refuse_delete_with_copies(_row("orig", derivedCopies=[copy]))
    assert (caught.value.status_code, caught.value.detail) == (409, media_derivation.DELETE_REFUSAL)
    media_derivation.refuse_delete_with_copies(copy)
    media_derivation.refuse_delete_with_copies(_row("plain", derivedCopies=[]))
    blocked = Exception(
        "Foreign key constraint failed on the field: `MediaFile_derivedFromId_fkey (index)`"
    )
    assert media_derivation.blocked_by_copies(blocked)
    assert not media_derivation.blocked_by_copies(
        Exception("Foreign key constraint failed: `Other_mediaFileId_fkey`")
    )
    assert media_derivation.COPIES == {"derivedCopies": True}


def test_whoever_may_open_the_original_may_open_its_cleaned_copy():
    copy = {
        "uploadedById": "user-b",
        "derivation": {**GOOD, media_derivation.ORIGIN_KEY: "user-a"},
        "productId": "product-1",
    }
    assert records.media_url_allows(records.MediaUrlOwners({"user-a"}), copy)
    assert not records.media_url_allows(records.MediaUrlOwners({"user-c"}), copy)
    scoped = records.MediaUrlOwners({"user-c"}, {"user-a": frozenset({"product-1"})})
    assert records.media_url_allows(scoped, copy)
    elsewhere = records.MediaUrlOwners({"user-c"}, {"user-a": frozenset({"product-2"})})
    assert not records.media_url_allows(elsewhere, copy)


def test_a_cleaned_copy_downloads_as_a_cleaned_photo():
    copy = SimpleNamespace(
        mediaType="IMAGE",
        derivedFromId="orig",
        originalFilename="photo.jpg",
        caption=None,
        linkedRecordType=None,
        questionnaireInterviewId=None,
    )
    assert media_naming._what(copy, 1, None)[0] == "Cleaned-Photo"


def test_completion_resolves_the_original_before_it_writes_anything():
    complete = getattr(media_routes, "_complete_old", None) or media_routes.complete_media_upload
    source = inspect.getsource(complete)
    resolved = source.find("media_derivation.original_for(payload, current_user)")
    assert resolved != -1
    assert (
        resolved
        < source.find("media_derivation.apply(data, *derived)")
        < source.find("db.mediafile.create(")
    )
    assert "*media_derivation.UPLOAD_FIELDS" in source


def test_deleting_media_answers_409_when_a_cleaned_copy_holds_the_original():
    source = inspect.getsource(media_routes.delete_media)
    delete = source.find("db.mediafile.delete(")
    assert delete != -1
    assert (
        delete
        < source.find("except ForeignKeyViolationError")
        < source.find("media_derivation.delete_refusal()")
    )
    assert source.find("media_derivation.blocked_by_copies(exc)") != -1
    assert media_routes.INCLUDE.get("derivedCopies") is True
