from __future__ import annotations

import asyncio
import enum
from typing import Any

import pytest
from pydantic import BaseModel

from app.services.data_explorer import universe, walk


class Kind(enum.StrEnum):
    IMAGE = "IMAGE"
    AUDIO = "AUDIO"
    PDF = "PDF"


class Row(BaseModel):
    id: str
    mediaType: Kind
    workshopId: str | None = None
    artisanId: str | None = None
    linkedRecordType: str | None = None
    linkedRecordId: str | None = None
    artisan: dict[str, Any] | None = None


ROWS = [
    Row(id="a", mediaType=Kind.IMAGE, workshopId="w1", artisan={"name": "Ravi"}),
    Row(id="b", mediaType=Kind.AUDIO, workshopId="w1", artisanId="r1", artisan={"name": "Ravi"}),
    Row(id="c", mediaType=Kind.PDF, linkedRecordType="workshop", linkedRecordId="w1"),
    Row(id="d", mediaType=Kind.AUDIO, workshopId="w2", linkedRecordType="tool", linkedRecordId="t9"),
]
TEXT = frozenset({"b", "d"})


def picked(where: dict[str, Any]) -> list[str]:
    return [r.id for r in ROWS if universe.matches(r, where, TEXT)]


def test_scalar_equality_null_and_enum_values_match_like_sql() -> None:
    assert picked({"workshopId": "w1"}) == ["a", "b"]
    assert picked({"artisanId": None}) == ["a", "c", "d"]
    assert picked({"mediaType": "AUDIO"}) == ["b", "d"]
    assert picked({"mediaType": {"in": ["PDF", "IMAGE"]}}) == ["a", "c"]
    assert picked({"linkedRecordType": {"in": ["workshop"]}}) == ["c"]
    assert picked({"workshopId": {"equals": "w2"}}) == ["d"]


def test_and_or_and_the_one_supported_not_compose() -> None:
    record = {
        "OR": [
            {"workshopId": "w1"},
            {"AND": [{"linkedRecordType": {"in": ["workshop"]}}, {"linkedRecordId": "w1"}]},
        ]
    }
    assert picked(record) == ["a", "b", "c"]
    assert picked({"AND": [{"artisanId": None}, record]}) == ["a", "c"]
    assert picked({"AND": {"workshopId": "w2"}}) == ["d"]
    assert picked({"NOT": {"transcriptText": None}}) == ["b", "d"]
    assert picked({"AND": []}) == ["a", "b", "c", "d"]
    assert picked({"OR": []}) == []


@pytest.mark.parametrize(
    "where",
    [
        {"artisan": {"is": {"name": "Ravi"}}},
        {"transcriptText": "x"},
        {"workshopId": {"not": "w1"}},
        {"NOT": {"workshopId": "w1"}},
        {"OR": {"workshopId": "w1"}},
        {"workshopId": {"in": [{"x": 1}]}},
        {"unknownColumn": 1},
    ],
)
def test_anything_it_cannot_prove_falls_back_to_the_database(where: dict[str, Any]) -> None:
    with pytest.raises(universe.Unsupported):
        picked(where)


def test_select_keeps_database_order_and_hides_relations_an_unnamed_query_never_loaded() -> None:
    media = universe.Media(rows=ROWS, text_present=TEXT, relations=("artisan",))
    named = universe.select(media, {"workshopId": "w1"}, named=True)
    plain = universe.select(media, {"workshopId": "w1"}, named=False)
    assert [r.id for r in named] == [r.id for r in plain] == ["a", "b"]
    assert named[0].artisan == {"name": "Ravi"}
    assert plain[0].artisan is None
    assert ROWS[0].artisan == {"name": "Ravi"}
    assert named[0] is not ROWS[0]


def test_nested_walks_share_one_memo_and_only_shallow_walks_load_everything() -> None:
    assert walk.is_wide([("", "")])
    assert walk.is_wide([("by-workshop/w1", "")])
    assert not walk.is_wide([("by-workshop/w1/artisans/a1", "")])

    async def scenario() -> None:
        assert not walk.wide()
        outer = walk.begin(wide=True)
        try:
            calls: list[str] = []

            async def load() -> str:
                calls.append("x")
                return "rows"

            assert await walk.memo("k", load) == "rows"
            inner = walk.begin()
            try:
                assert walk.wide()
                assert await walk.memo("k", load) == "rows"
            finally:
                walk.end(inner)
            assert calls == ["x"]
        finally:
            walk.end(outer)
        assert not walk.wide()

    asyncio.run(scenario())
