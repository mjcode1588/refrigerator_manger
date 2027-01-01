"""Tier 1 (Phase 23): pure unit tests for selection, fridge-only verification and YouTube checks."""

from __future__ import annotations

from datetime import datetime, timedelta
from types import SimpleNamespace
from typing import Any

import httpx
import pytest
from pydantic import ValidationError

from app.core.config import settings
from app.core.errors import AppError
from app.schemas.item import KST, ItemCategory
from app.schemas.menu_recommendation import (
    AvailableIngredient,
    MenuRecommendationAgentOutput,
    MenuRecommendationRequest,
    MissingIngredient,
    RecommendedMenu,
)
from app.services import menu_agent
from app.services.menu_agent import (
    BASIC_PANTRY_STAPLES,
    DEFAULT_FALLBACK_NOTICE,
    canonical_youtube_watch_url,
    compact_inventory_for_prompt,
    enrich_menus_with_youtube_search,
    ensure_fridge_only_menus,
    extract_youtube_video_id,
    generate_menu_recommendation,
    match_pantry_staple,
    search_youtube_recipe_video,
    split_inventory_for_prompt,
    verify_and_match_output,
)

# Captured at import time: the autouse conftest fixture replaces the module attribute.
_REAL_FETCH_OEMBED = menu_agent.fetch_youtube_oembed

VID = "AbCdEfGhI_-"  # 11 chars, valid charset
VID2 = "ZyXwVuTsR12"


def _inventory() -> list[dict[str, Any]]:
    return [
        {"id": 1, "name": "삼겹살", "category": "MEAT_FISH", "quantity": 400.0,
         "unit": "g", "days_until_expiry": 1, "memo": None},
        {"id": 2, "name": "배추김치", "category": "FRESH", "quantity": 1.0,
         "unit": "포기", "days_until_expiry": 2, "memo": None},
        {"id": 3, "name": "양파", "category": "FRESH", "quantity": 2.0,
         "unit": "개", "days_until_expiry": 5, "memo": None},
        {"id": 4, "name": "계란", "category": "DAIRY", "quantity": 10.0,
         "unit": "개", "days_until_expiry": 9, "memo": "  "},
    ]


def _menu(**kwargs: Any) -> RecommendedMenu:
    base: dict[str, Any] = {"title": "메뉴", "summary": "요약"}
    base.update(kwargs)
    return RecommendedMenu(**base)


def _output(*menus: RecommendedMenu, **kwargs: Any) -> MenuRecommendationAgentOutput:
    return MenuRecommendationAgentOutput(resolved_region="서울", menus=list(menus), **kwargs)


# ---------------------------------------------------------------------------
# Request schema
# ---------------------------------------------------------------------------


def test_request_selected_item_ids_dedupe_and_defaults() -> None:
    req = MenuRecommendationRequest(selected_item_ids=[5, 3, 5, 3, 9])
    assert req.selected_item_ids == [5, 3, 9]
    assert req.fridge_only is False
    assert MenuRecommendationRequest().selected_item_ids == []
    assert MenuRecommendationRequest(selected_item_ids=None).selected_item_ids == []
    # 31 raw entries that dedupe to <= 30 are accepted
    assert len(MenuRecommendationRequest(selected_item_ids=[1] * 31).selected_item_ids) == 1


@pytest.mark.parametrize(
    "bad",
    [[0], [-1], ["7"], [True], [1.0], list(range(1, 32)), [2**63]],
)
def test_request_selected_item_ids_rejects_invalid(bad: list[Any]) -> None:
    with pytest.raises(ValidationError):
        MenuRecommendationRequest(selected_item_ids=bad)


def test_recommended_menu_drops_malformed_youtube_fields() -> None:
    menu = _menu(youtube_video_id="not-a-valid-id", youtube_title="  제목   공백 ")
    assert menu.youtube_video_id is None
    assert menu.youtube_title == "제목 공백"
    assert _menu(youtube_url="x" * 600).youtube_url is None
    assert _menu(youtube_video_id=VID).youtube_video_id == VID


# ---------------------------------------------------------------------------
# Pantry staples whitelist
# ---------------------------------------------------------------------------


def test_basic_pantry_staples_whitelist_has_exactly_12_entries() -> None:
    assert len(BASIC_PANTRY_STAPLES) == 12
    for staple in BASIC_PANTRY_STAPLES:
        assert match_pantry_staple(staple) == staple


@pytest.mark.parametrize(
    ("name", "expected"),
    [
        ("진간장", "간장"),
        ("다진 마늘", "마늘(다진마늘)"),
        ("마늘", "마늘(다진마늘)"),
        ("후춧가루", "후추"),
        ("소금(약간)", "소금"),
        (" 식용유 ", "식용유"),
        ("굴소스", None),
        ("버터", None),
        ("치즈", None),
        ("생크림", None),
        ("물엿", None),
        ("마늘종", None),
        ("올리고당", None),
        ("", None),
        (None, None),
    ],
)
def test_match_pantry_staple(name: str | None, expected: str | None) -> None:
    assert match_pantry_staple(name) == expected


# ---------------------------------------------------------------------------
# Inventory slicing with selected priority
# ---------------------------------------------------------------------------


def test_split_inventory_always_includes_selected_beyond_limit() -> None:
    inv = [
        {"id": i, "name": f"재료{i}", "category": "FRESH", "quantity": 1.0, "unit": "개",
         "days_until_expiry": i, "memo": None}
        for i in range(1, 41)
    ]
    selected_ids = [40, 39, 38]  # the least urgent ones, would be cut by a plain slice
    selected, other = split_inventory_for_prompt(inv, selected_ids, max_items=5)
    assert [row["id"] for row in selected] == [38, 39, 40]  # expiry order preserved
    assert [row["id"] for row in other] == [1, 2]  # only remaining slots
    many_selected = list(range(1, 11))
    sel_all, other_none = split_inventory_for_prompt(inv, many_selected, max_items=5)
    assert len(sel_all) == 10
    assert other_none == []

    combined = compact_inventory_for_prompt(inv, max_items=5, selected_item_ids=selected_ids)
    assert [row["id"] for row in combined] == [38, 39, 40, 1, 2]
    assert all(row.get("selected") is True for row in combined[:3])
    assert "selected" not in combined[3]
    # legacy behavior unchanged without selection
    assert [row["id"] for row in compact_inventory_for_prompt(inv, max_items=3)] == [1, 2, 3]


# ---------------------------------------------------------------------------
# verify_and_match_output: selected items & fridge_only
# ---------------------------------------------------------------------------


def test_verify_used_selected_items_ordering_and_fallback_notice() -> None:
    raw = _output(
        _menu(
            title="계란말이",
            available_ingredients=[AvailableIngredient(name="계란")],
        ),
        _menu(
            title="김치삼겹볶음",
            available_ingredients=[
                AvailableIngredient(name="삼겹살", matched_item_id=1),
                AvailableIngredient(name="김치"),
            ],
        ),
    )
    verified = verify_and_match_output(
        raw, _inventory(), selected_item_ids=[2, 1, 999]
    )
    assert verified.selected_item_ids == [2, 1]  # unknown id ignored
    assert verified.selected_item_names == ["배추김치", "삼겹살"]
    assert [m.title for m in verified.menus] == ["김치삼겹볶음", "계란말이"]
    assert verified.menus[0].used_selected_items == ["배추김치", "삼겹살"]
    assert verified.menus[1].used_selected_items == []
    assert verified.fallback_notice == DEFAULT_FALLBACK_NOTICE
    assert verified.fridge_only is False

    # all menus use selected items -> no notice; LLM notice is preserved
    only_good = _output(raw.menus[1], fallback_notice="AI가 남긴 안내")
    v2 = verify_and_match_output(only_good, _inventory(), selected_item_ids=[1])
    assert v2.fallback_notice == "AI가 남긴 안내"
    v3 = verify_and_match_output(_output(raw.menus[1]), _inventory(),
                                 selected_item_ids=[1])
    assert v3.fallback_notice is None


def test_verify_fridge_only_strict_whitelist() -> None:
    # Phase 263: 가격 후보는 읽지 않는다(예전 모양의 값이 와도 버린다)
    price = {"channel": "ONLINE_SHOPPING", "store_name": "쿠팡", "product_name": "굴소스",
             "price_krw": 3000, "price_display": "3,000원"}
    raw = _output(
        # OK: fridge items + staple misfiled as missing/available
        _menu(
            title="김치볶음밥",
            available_ingredients=[
                AvailableIngredient(name="배추김치"),
                AvailableIngredient(name="참기름"),
            ],
            missing_ingredients=[MissingIngredient(name="간장"),
                                 MissingIngredient(name="양파")],
            pantry_seasonings=["설탕", "계란"],
            estimated_missing_cost_online_krw=1000,
        ),
        # Dropped: needs oyster sauce (not in fridge, not a staple)
        _menu(
            title="굴소스 볶음",
            available_ingredients=[AvailableIngredient(name="삼겹살")],
            missing_ingredients=[
                MissingIngredient(name="굴소스", category=ItemCategory.ETC,
                                  online_shopping_options=[price])
            ],
        ),
        # Dropped: unmatched main ingredient in available
        _menu(
            title="소고기 무국",
            available_ingredients=[AvailableIngredient(name="소고기"),
                                   AvailableIngredient(name="양파")],
        ),
        # Dropped: only staples, no fridge item
        _menu(title="소금물", available_ingredients=[AvailableIngredient(name="물"),
                                                     AvailableIngredient(name="소금")]),
        # Dropped: non-staple sneaked into pantry_seasonings
        _menu(
            title="버터 계란",
            available_ingredients=[AvailableIngredient(name="계란")],
            pantry_seasonings=["버터"],
        ),
    )
    verified = verify_and_match_output(raw, _inventory(), fridge_only=True)
    assert verified.fridge_only is True
    assert [m.title for m in verified.menus] == ["김치볶음밥"]
    menu = verified.menus[0]
    assert menu.missing_ingredients == []
    assert menu.estimated_missing_cost_nearby_krw is None
    assert menu.estimated_missing_cost_online_krw is None
    assert all(a.matched_item_id is not None for a in menu.available_ingredients)
    assert {a.matched_item_id for a in menu.available_ingredients} == {2, 3, 4}
    assert menu.pantry_seasonings == ["참기름", "설탕", "간장"]


def test_verify_non_fridge_only_keeps_legacy_missing_and_costs() -> None:
    raw = _output(
        _menu(
            available_ingredients=[AvailableIngredient(name="소고기")],
            missing_ingredients=[MissingIngredient(name="굴소스")],
            pantry_seasonings=["진간장", "굴소스"],
            estimated_missing_cost_online_krw=4500,
        )
    )
    verified = verify_and_match_output(raw, _inventory())
    menu = verified.menus[0]
    # Phase 228: 냉장고와 맞지 않는 보유 재료는 부족 재료로 옮긴다
    assert menu.available_ingredients == []
    assert [m.name for m in menu.missing_ingredients] == ["굴소스", "소고기"]
    # Phase 263: 예상 비용은 언제나 None
    assert menu.estimated_missing_cost_online_krw is None
    assert menu.pantry_seasonings == ["간장"]


def test_ensure_fridge_only_menus_raises_422() -> None:
    req = MenuRecommendationRequest(fridge_only=True, selected_item_ids=[3])
    with pytest.raises(AppError) as exc_info:
        ensure_fridge_only_menus(_output(), req)
    assert exc_info.value.status_code == 422
    assert exc_info.value.code == "NO_FRIDGE_ONLY_MENU_FOUND"
    assert exc_info.value.details["quota_consumed"] is False
    # non fridge_only: empty result is not an error
    ensure_fridge_only_menus(_output(), MenuRecommendationRequest())


# ---------------------------------------------------------------------------
# YouTube helpers
# ---------------------------------------------------------------------------


@pytest.mark.parametrize(
    ("url", "expected"),
    [
        (f"https://www.youtube.com/watch?v={VID}", VID),
        (f"https://youtube.com/watch?v={VID}&t=30s", VID),
        (f"https://m.youtube.com/watch?feature=share&v={VID}", VID),
        (f"https://youtu.be/{VID}?si=abc", VID),
        (f"https://www.youtube.com/shorts/{VID}", VID),
        (f"https://www.youtube.com/embed/{VID}?autoplay=1", VID),
        (f"http://www.youtube.com/watch?v={VID}", VID),
        (f"https://www.youtube.com.evil.com/watch?v={VID}", None),
        (f"https://evil.com/watch?v={VID}", None),
        (f"https://youtube-nocookie.com/embed/{VID}", None),
        (f"javascript:alert('{VID}')", None),
        ("https://www.youtube.com/watch?v=short", None),
        ("https://www.youtube.com/watch?v=toolongvideoid123", None),
        ("https://www.youtube.com/results?search_query=김치볶음밥", None),
        (None, None),
    ],
)
def test_extract_youtube_video_id(url: str | None, expected: str | None) -> None:
    assert extract_youtube_video_id(url) == expected


class _FakeResponse:
    def __init__(self, status_code: int, payload: Any = None) -> None:
        self.status_code = status_code
        self._payload = payload

    def json(self) -> Any:
        if isinstance(self._payload, Exception):
            raise self._payload
        return self._payload


def test_fetch_youtube_oembed_status_mapping(monkeypatch: pytest.MonkeyPatch) -> None:
    calls: list[dict[str, Any]] = []
    responses: dict[str, Any] = {}

    def fake_get(url: str, **kwargs: Any) -> Any:
        calls.append({"url": url, **kwargs})
        result = responses["next"]
        if isinstance(result, Exception):
            raise result
        return result

    monkeypatch.setattr(httpx, "get", fake_get)

    responses["next"] = _FakeResponse(200, {"title": "김치볶음밥 황금레시피"})
    assert _REAL_FETCH_OEMBED(VID) == (True, "김치볶음밥 황금레시피")
    assert calls[-1]["url"] == "https://www.youtube.com/oembed"
    assert calls[-1]["params"]["url"] == canonical_youtube_watch_url(VID)
    assert calls[-1]["timeout"] == settings.youtube_timeout_seconds
    assert calls[-1]["follow_redirects"] is False

    for code in (400, 401, 403, 404):
        responses["next"] = _FakeResponse(code)
        assert _REAL_FETCH_OEMBED(VID) == (False, None)
    responses["next"] = _FakeResponse(503)
    assert _REAL_FETCH_OEMBED(VID) == (None, None)
    responses["next"] = httpx.TimeoutException("timed out")
    assert _REAL_FETCH_OEMBED(VID) == (None, None)
    responses["next"] = _FakeResponse(200, ValueError("bad json"))
    assert _REAL_FETCH_OEMBED(VID) == (True, None)

    n_calls = len(calls)
    assert _REAL_FETCH_OEMBED("bad") == (False, None)
    assert len(calls) == n_calls  # invalid id never hits the network


def test_verify_youtube_promotion_hallucination_and_transient() -> None:
    checked: list[str] = []
    existence = {VID: (True, "oEmbed 실제 제목"), VID2: (False, None)}

    def verifier(video_id: str) -> tuple[bool | None, str | None]:
        checked.append(video_id)
        if video_id == "Transient__":
            raise RuntimeError("boom")
        return existence.get(video_id, (None, None))

    raw = _output(
        # recipe_url is a real YouTube video -> promoted, title from oEmbed
        _menu(title="A", recipe_url=f"https://youtu.be/{VID}", youtube_title="LLM 제목"),
        # hallucinated youtube_url -> nulled; hallucinated YouTube recipe_url also nulled
        _menu(
            title="B",
            recipe_url=f"https://www.youtube.com/shorts/{VID2}",
            youtube_url=f"https://www.youtube.com/watch?v={VID2}",
            youtube_title="가짜",
        ),
        # disallowed host -> nulled without network
        _menu(title="C", youtube_url=f"https://evil.example/watch?v={VID}",
              youtube_title="악성"),
        # transient failure (exception) -> conservatively kept
        _menu(title="D", youtube_url="https://www.youtube.com/watch?v=Transient__",
              youtube_title="유지"),
        # allow-listed non-video URL (search page) -> kept as plain link
        _menu(title="E", youtube_url="https://www.youtube.com/results?search_query=x"),
        # bare valid video id from LLM -> canonical URL
        _menu(title="F", youtube_video_id=VID),
    )
    verified = verify_and_match_output(raw, [], youtube_verifier=verifier)
    a, b, c, d, e, f = verified.menus
    assert (a.youtube_video_id, a.youtube_url, a.youtube_title) == (
        VID, canonical_youtube_watch_url(VID), "oEmbed 실제 제목"
    )
    assert a.recipe_url == f"https://youtu.be/{VID}"
    assert (b.youtube_url, b.youtube_video_id, b.youtube_title, b.recipe_url) == (
        None, None, None, None
    )
    assert (c.youtube_url, c.youtube_video_id, c.youtube_title) == (None, None, None)
    assert d.youtube_video_id == "Transient__"
    assert d.youtube_title == "유지"
    assert e.youtube_url == "https://www.youtube.com/results?search_query=x"
    assert e.youtube_video_id is None
    assert f.youtube_url == canonical_youtube_watch_url(VID)
    # each distinct id verified exactly once (deduplicated)
    assert sorted(checked) == sorted({VID, VID2, "Transient__"})


def test_verify_youtube_can_be_disabled(monkeypatch: pytest.MonkeyPatch) -> None:
    calls: list[str] = []

    def verifier(video_id: str) -> tuple[bool | None, str | None]:
        calls.append(video_id)
        return False, None

    raw = _output(_menu(youtube_url=f"https://youtu.be/{VID}"))
    kept = verify_and_match_output(raw, [], verify_youtube=False,
                                   youtube_verifier=verifier)
    assert kept.menus[0].youtube_video_id == VID
    monkeypatch.setattr(settings, "ai_menu_youtube_verify_enabled", False)
    kept2 = verify_and_match_output(raw, [], youtube_verifier=verifier)
    assert kept2.menus[0].youtube_video_id == VID
    assert calls == []


def test_search_youtube_recipe_video_parses_and_handles_errors(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    state: dict[str, Any] = {}

    def fake_get(url: str, **kwargs: Any) -> Any:
        state["url"] = url
        state["params"] = kwargs["params"]
        result = state["next"]
        if isinstance(result, Exception):
            raise result
        return result

    monkeypatch.setattr(httpx, "get", fake_get)
    state["next"] = _FakeResponse(
        200,
        {"items": [{"id": {"videoId": "bad"}},
                   {"id": {"videoId": VID}, "snippet": {"title": "김치찌개 &amp; 꿀팁"}}]},
    )
    assert search_youtube_recipe_video("김치찌개 레시피", api_key="k") == (VID, "김치찌개 & 꿀팁")
    assert state["params"]["q"] == "김치찌개 레시피"
    assert state["params"]["type"] == "video"
    state["next"] = _FakeResponse(403, {})
    assert search_youtube_recipe_video("q", api_key="k") is None
    state["next"] = httpx.ConnectError("down")
    assert search_youtube_recipe_video("q", api_key="k") is None


def test_enrich_menus_with_youtube_search_only_when_key_set(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    queries: list[str] = []

    def fake_search(query: str, *, api_key: str, timeout_seconds: float | None = None) -> Any:
        queries.append(query)
        return VID, "검색된 영상"

    monkeypatch.setattr(menu_agent, "search_youtube_recipe_video", fake_search)
    raw = _output(
        _menu(title="김치찌개"),
        _menu(title="이미 영상", youtube_url=f"https://youtu.be/{VID2}"),
    )
    assert enrich_menus_with_youtube_search(raw) == raw  # no key -> untouched
    assert queries == []

    monkeypatch.setattr(settings, "youtube_api_key", "test-key")
    enriched = enrich_menus_with_youtube_search(raw)
    assert queries == ["김치찌개 레시피"]
    assert enriched.menus[0].youtube_video_id == VID
    assert enriched.menus[0].youtube_title == "검색된 영상"
    assert enriched.menus[1].youtube_url == f"https://youtu.be/{VID2}"


# ---------------------------------------------------------------------------
# Stub mode
# ---------------------------------------------------------------------------


def _items() -> list[SimpleNamespace]:
    today = datetime.now(KST).date()
    rows = [
        (11, "우유", "DAIRY", 0),
        (12, "삼겹살", "MEAT_FISH", 1),
        (13, "양파", "FRESH", 3),
        (14, "두부", "FRESH", 4),
        (15, "애호박", "FRESH", 20),
    ]
    return [
        SimpleNamespace(id=i, name=n, category=c, quantity=1, unit="개",
                        expiry_date=today + timedelta(days=d), memo=None)
        for i, n, c, d in rows
    ]


def test_stub_mode_fridge_only_with_selected_items(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(settings, "ai_menu_mode", "stub")
    hh = SimpleNamespace(region_name="서울 강남구", preferred_marts="이마트")
    output, model_name = generate_menu_recommendation(
        household=hh,
        active_items=_items(),
        request=MenuRecommendationRequest(fridge_only=True, selected_item_ids=[15, 13]),
    )
    assert model_name.endswith("-stub")
    assert output.fridge_only is True
    assert output.selected_item_ids == [15, 13]
    assert output.selected_item_names == ["애호박", "양파"]
    menu = output.menus[0]
    assert menu.missing_ingredients == []
    assert menu.estimated_missing_cost_nearby_krw is None
    assert set(menu.used_selected_items) == {"애호박", "양파"}
    assert {a.matched_item_id for a in menu.available_ingredients} >= {13, 15}
    assert menu.pantry_seasonings
    assert all(match_pantry_staple(p) == p for p in menu.pantry_seasonings)
    assert menu.youtube_video_id is not None


def test_stub_mode_fridge_only_empty_inventory_raises_422(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    monkeypatch.setattr(settings, "ai_menu_mode", "stub")
    hh = SimpleNamespace(region_name=None, preferred_marts=None)
    with pytest.raises(AppError) as exc_info:
        generate_menu_recommendation(
            household=hh,
            active_items=[],
            request=MenuRecommendationRequest(fridge_only=True),
        )
    assert exc_info.value.code == "NO_FRIDGE_ONLY_MENU_FOUND"
