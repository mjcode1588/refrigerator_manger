"""Phase 230: Phase 228 규칙(맞지 않는 "보유 재료" 옮기기·https만 허용)이 만든 부작용 고치기.
(A) LLM이 실제 냉장고 품목을 가리킨 재료는 분명히 다른 재료일 때만 부족 재료로 옮긴다.
(B) 수식어·양이 붙었거나 여러 개를 한 줄에 적은 기본 양념을 알아본다.
(C) 레시피 주소의 http는 https로 바꾼다(가격 후보 주소는 계속 버린다).
(D) 옮긴 부족 재료에는 쇼핑 검색 링크를 넣고, 그것만으로 가격 조사를 하지 않는다.
Rust 쪽 같은 테스트: `server/tests/phase230_ai_menu_fixes.rs`."""

from __future__ import annotations

import logging
from typing import Any

import pytest

from app.schemas.menu_recommendation import (
    AvailableIngredient,
    MenuRecommendationAgentOutput,
    MissingIngredient,
    RecommendedMenu,
)
from app.services import ingredient_match as im
from app.services import menu_agent
from app.services import menu_graph as mg
from app.services.menu_agent import sanitize_recipe_url, sanitize_url
from tests.test_phase148_worker_route import _compile, _Rec, _state

VIDEO_ID = "AbCdEfGhI_-"


def _row(item_id: int, name: str) -> dict[str, Any]:
    return {
        "id": item_id,
        "name": name,
        "category": "FRESH",
        "quantity": 1.0,
        "unit": "개",
        "days_until_expiry": 5,
        "memo": None,
        "opened": False,
        "storage_type": None,
    }


INVENTORY = [
    _row(1, "두부"),
    _row(2, "조선무"),
    _row(3, "고등어"),
    _row(4, "순두부"),
    _row(5, "바나나맛우유"),
]


def _owned(name: str, item_id: int | None, amount: str = "적당량") -> AvailableIngredient:
    return AvailableIngredient(name=name, matched_item_id=item_id, required_amount=amount)


def _priced(name: str, krw: int, url: str | None = None) -> MissingIngredient:
    """Phase 263: 가격 정보를 없앴다 — 예전 모양의 가격 후보를 실어도 읽지 않는다."""
    return MissingIngredient(
        name=name,
        nearby_mart_options=[
            {
                "channel": "NEARBY_MART",
                "store_name": "가게",
                "product_name": "상품",
                "price_krw": krw,
                "price_display": f"{krw}원",
                "url": url,
            }
        ],
    )


def _raw(title: str, **kwargs: Any) -> MenuRecommendationAgentOutput:
    return MenuRecommendationAgentOutput(
        menus=[RecommendedMenu(title=title, summary="요약", **kwargs)]
    )


def _verify(title: str, *, fridge_only: bool = False, **kwargs: Any) -> dict[str, Any]:
    [cand] = mg.verify_candidates(
        _raw(title, **kwargs), INVENTORY, selected_ids=[], fridge_only=fridge_only
    )
    return cand


def _legacy(title: str, **kwargs: Any) -> RecommendedMenu:
    out = menu_agent.verify_and_match_output(
        _raw(title, **kwargs), INVENTORY, verify_youtube=False
    )
    return out.menus[0]


def _owned_pairs(menu: RecommendedMenu) -> list[tuple[str, int | None]]:
    return [(a.name, a.matched_item_id) for a in menu.available_ingredients]


def _missing_names(menu: RecommendedMenu) -> list[str]:
    return [m.name for m in menu.missing_ingredients]


# ---------------------------------------------------------------------------
# A. 실제 품목을 가리킨 재료
# ---------------------------------------------------------------------------


def test_llm_id_denied_table() -> None:
    for required, inventory in [("무", "조선무"), ("생선", "고등어"), ("밥", "쌀")]:
        assert not im.compatible_for_llm_id(required, inventory)
        assert not im.llm_id_denied(required, inventory), (required, inventory)
    # 금지 쌍 · 맛 표현 · 가공품 · 빈 이름
    for required, inventory in [
        ("두부", "순두부"),
        ("우유", "바나나맛우유"),
        ("우유", "딸기 우유"),
        ("", "두부"),
    ]:
        assert im.llm_id_denied(required, inventory), (required, inventory)


def test_valid_id_not_denied_stays_owned_unlinked(caplog: pytest.LogCaptureFixture) -> None:
    with caplog.at_level(logging.INFO, logger=mg.logger.name):
        cand = _verify(
            "무조림",
            available_ingredients=[
                _owned("두부", 1, "1모"),
                _owned("무", 2, "1/2개"),
                _owned("생선", 3, "1마리"),
            ],
        )
    menu = cand["menu"]
    assert _owned_pairs(menu) == [("두부", 1), ("무", None), ("생선", None)]
    unlinked = menu.available_ingredients[1]
    assert unlinked.required_amount == "1/2개"
    assert unlinked.fridge_quantity is None and unlinked.days_until_expiry is None
    assert menu.missing_ingredients == [] and menu.pantry_seasonings == []
    assert any("valid id kept unlinked=2" in r.getMessage() for r in caplog.records)
    # 재료 이름은 로그에 남기지 않는다
    assert all("생선" not in r.getMessage() for r in caplog.records)


def test_valid_id_staple_also_stays_owned() -> None:
    # 실제 품목을 가리킨 기본 양념(`소금` → 조선무)도 금지 쌍이 아니면 보유로 둔다
    menu = _verify("무국", available_ingredients=[_owned("소금", 2)])["menu"]
    assert _owned_pairs(menu) == [("소금", None)]
    assert menu.pantry_seasonings == [] and menu.missing_ingredients == []


def test_null_id_non_staple_still_moves_to_missing() -> None:
    menu = _verify(
        "무조림", available_ingredients=[_owned("두부", 1, "1모"), _owned("무", None, "1/2개")]
    )["menu"]
    assert _owned_pairs(menu) == [("두부", 1)]
    assert _missing_names(menu) == ["무"]


def test_unknown_id_moves_to_missing() -> None:
    menu = _verify(
        "무조림", available_ingredients=[_owned("두부", 1, "1모"), _owned("무", 999, "1/2개")]
    )["menu"]
    assert _owned_pairs(menu) == [("두부", 1)]
    assert _missing_names(menu) == ["무"]


def test_denied_pair_moves_to_missing(caplog: pytest.LogCaptureFixture) -> None:
    with caplog.at_level(logging.INFO, logger=mg.logger.name):
        menu = _verify(
            "우유푸딩",
            available_ingredients=[
                _owned("고등어", 3, "1마리"),
                # 금지 쌍(`두부` ≠ `순두부`) · 맛 표현(`바나나맛우유`)
                _owned("두부", 4, "1모"),
                _owned("우유", 5, "200ml"),
            ],
        )["menu"]
    # `두부`는 이름으로 1번 품목에 맞는다(품목 번호가 틀렸을 뿐)
    assert _owned_pairs(menu) == [("고등어", 3), ("두부", 1)]
    assert _missing_names(menu) == ["우유"]
    assert not any("kept unlinked" in r.getMessage() for r in caplog.records)

    [cand] = mg.verify_candidates(
        _raw("순두부찌개", available_ingredients=[_owned("순두부", 4), _owned("두부", 4)]),
        [_row(4, "순두부")],
        selected_ids=[],
        fridge_only=False,
    )
    assert _owned_pairs(cand["menu"]) == [("순두부", 4)]
    assert _missing_names(cand["menu"]) == ["두부"]


def test_fridge_only_valid_id_not_denied_is_still_a_violation() -> None:
    cand = _verify(
        "무조림",
        fridge_only=True,
        available_ingredients=[_owned("두부", 1, "1모"), _owned("무", 2, "1/2개")],
    )
    assert cand["non_fridge"] == ["무"]
    assert _owned_pairs(cand["menu"]) == [("두부", 1)]


# ---------------------------------------------------------------------------
# B. 수식어·양이 붙은 기본 양념
# ---------------------------------------------------------------------------


def test_match_pantry_staples_table() -> None:
    assert im.match_pantry_staples("소금 약간") == ["소금"]
    assert im.match_pantry_staples("식용유 약간") == ["식용유"]
    assert im.match_pantry_staples("후추 약간") == ["후추"]
    assert im.match_pantry_staples("소금 1/2큰술") == ["소금"]
    assert im.match_pantry_staples("물 500ml") == ["물"]
    assert im.match_pantry_staples("소금, 후추") == ["소금", "후추"]
    assert im.match_pantry_staples("소금·후춧가루 / 꽃소금 약간") == ["소금", "후추"]
    assert im.match_pantry_staples("마늘(다진마늘)") == ["마늘(다진마늘)"]
    assert im.match_pantry_staples("소금, 삼겹살") is None
    assert im.match_pantry_staples("삼겹살") is None
    assert im.match_pantry_staples("소금빵") is None
    assert im.match_pantry_staples(", /") is None
    assert im.match_pantry_staples("") is None
    assert im.match_pantry_staples(None) is None
    # 물은 기본 양념 표에 있어 따로 다루지 않는다
    assert dict(im.rules().pantry_aliases)["물"] == "물"


def test_qualified_staple_moves_to_pantry() -> None:
    menu = _verify(
        "두부구이",
        available_ingredients=[
            _owned("두부", 1, "1모"),
            _owned("소금 약간", None),
            _owned("식용유 약간", 999),
        ],
    )["menu"]
    assert _owned_pairs(menu) == [("두부", 1)]
    assert menu.pantry_seasonings == ["소금", "식용유"]
    assert menu.missing_ingredients == []


def test_listed_staples_all_move_to_pantry() -> None:
    menu = _verify(
        "두부구이",
        available_ingredients=[_owned("두부", 1, "1모"), _owned("소금, 후추", None)],
        pantry_seasonings=["후추"],
    )["menu"]
    assert menu.pantry_seasonings == ["소금", "후추"]
    assert menu.missing_ingredients == []


def test_partly_staple_entry_moves_to_missing_as_one() -> None:
    menu = _verify(
        "두부구이",
        available_ingredients=[_owned("두부", 1, "1모"), _owned("소금, 삼겹살", None, "약간")],
    )["menu"]
    assert menu.pantry_seasonings == []
    assert _missing_names(menu) == ["소금, 삼겹살"]
    assert menu.missing_ingredients[0].required_amount == "약간"


def test_water_with_amount_is_a_staple_not_missing() -> None:
    menu = _verify(
        "두부국", available_ingredients=[_owned("두부", 1, "1모"), _owned("물 500ml", None)]
    )["menu"]
    assert menu.pantry_seasonings == ["물"]
    assert menu.missing_ingredients == []
    assert _owned_pairs(menu) == [("두부", 1)]


def test_qualified_staple_stays_visible_to_the_avoid_check() -> None:
    cand = _verify(
        "두부구이",
        available_ingredients=[_owned("두부", 1, "1모"), _owned("소금, 후추 약간", None)],
    )
    assert cand["extra_names"] == ["소금, 후추 약간"]
    assert mg.excluded_hit(cand["menu"], INVENTORY, ["후추"], cand["extra_names"]) == "후추"


def test_legacy_verify_recognises_qualified_staples() -> None:
    menu = _legacy(
        "두부구이",
        available_ingredients=[
            _owned("두부", 1, "1모"),
            _owned("소금 약간", None),
            _owned("소금, 후추", None),
            _owned("물 500ml", None),
            _owned("소금, 삼겹살", None),
        ],
    )
    assert _owned_pairs(menu) == [("두부", 1)]
    assert menu.pantry_seasonings == ["소금", "후추", "물"]
    assert _missing_names(menu) == ["소금, 삼겹살"]


# ---------------------------------------------------------------------------
# C. 레시피 주소의 http
# ---------------------------------------------------------------------------


def test_sanitize_recipe_url_upgrades_http() -> None:
    assert (
        sanitize_recipe_url(" http://www.10000recipe.com/recipe/1?a=b#c ")
        == "https://www.10000recipe.com/recipe/1?a=b#c"
    )
    assert sanitize_recipe_url("HTTP://example.com/a") == "https://example.com/a"
    assert sanitize_recipe_url("https://example.com/a") == "https://example.com/a"
    assert sanitize_recipe_url("HTTPS://example.com/a") == "HTTPS://example.com/a"
    for bad in ["http://", "http:/example.com", "javascript:alert(1)", "ftp://a.b/c", "", None]:
        assert sanitize_recipe_url(bad) is None, bad
    # 바꾼 주소가 상한(500자)을 넘으면 버린다
    fits = "http://example.com/" + "a" * 480
    assert len(fits) == 499
    assert sanitize_recipe_url(fits) == "https" + fits[4:]
    assert sanitize_recipe_url(fits + "a") is None
    # 검색 출처 주소는 그대로 https만
    assert sanitize_url("http://example.com/a") is None


def test_http_recipe_url_is_upgraded() -> None:
    kwargs: dict[str, Any] = {
        "recipe_url": "http://www.10000recipe.com/recipe/1",
        "available_ingredients": [_owned("두부", 1, "1모")],
        "missing_ingredients": [_priced("양파", 1500, "http://shop.example.com/onion")],
    }
    for menu in (_verify("두부조림", **kwargs)["menu"], _legacy("두부조림", **kwargs)):
        assert menu.recipe_url == "https://www.10000recipe.com/recipe/1"
        # Phase 263: 가격 후보는 없다(주소를 확인할 것도 없다)
        assert menu.missing_ingredients[0].nearby_mart_options == []


def test_http_youtube_recipe_url_still_yields_the_video() -> None:
    kwargs: dict[str, Any] = {
        "recipe_url": f"http://www.youtube.com/watch?v={VIDEO_ID}",
        "available_ingredients": [_owned("두부", 1, "1모")],
    }
    verified = _verify("두부조림", **kwargs)["menu"]
    assert verified.recipe_url == f"https://www.youtube.com/watch?v={VIDEO_ID}"
    [graph_menu] = menu_agent._apply_youtube_verification(
        [verified], verify=True, verifier=lambda _v: (True, "영상 제목")
    )
    legacy_out = menu_agent.verify_and_match_output(
        _raw("두부조림", **kwargs),
        INVENTORY,
        verify_youtube=True,
        youtube_verifier=lambda _v: (True, "영상 제목"),
    )
    for menu in (graph_menu, legacy_out.menus[0]):
        assert menu.youtube_video_id == VIDEO_ID
        assert menu.youtube_url == f"https://www.youtube.com/watch?v={VIDEO_ID}"
        assert menu.recipe_url == f"https://www.youtube.com/watch?v={VIDEO_ID}"


# ---------------------------------------------------------------------------
# D. 옮긴 부족 재료 (Phase 263: 쇼핑 검색 링크·가격 조사를 없앴다)
# ---------------------------------------------------------------------------


def test_moved_entry_gets_no_search_link_and_llm_entries_are_untouched() -> None:
    kwargs: dict[str, Any] = {
        "available_ingredients": [_owned("두부", 1, "1모"), _owned("대파", None, "1대")],
        "missing_ingredients": [_priced("양파", 1500), MissingIngredient(name="버섯")],
    }
    for menu in (_verify("두부찌개", **kwargs)["menu"], _legacy("두부찌개", **kwargs)):
        assert _missing_names(menu) == ["양파", "버섯", "대파"]
        assert menu.missing_ingredients[2].required_amount == "1대"
        # Phase 263: 옮긴 재료에 쇼핑 검색 링크를 넣지 않는다. 가격 후보·합계는 어디에도 없다
        for miss in menu.missing_ingredients:
            assert miss.nearby_mart_options == [] and miss.online_shopping_options == []
        assert menu.estimated_missing_cost_nearby_krw is None
        assert menu.estimated_missing_cost_online_krw is None
        assert "search.shopping.naver.com" not in menu.model_dump_json()


def _graph_menu(missing: list[str]) -> MenuRecommendationAgentOutput:
    return MenuRecommendationAgentOutput(
        menus=[
            RecommendedMenu(
                title="두부조림",
                summary="요약",
                available_ingredients=[_owned("두부", 1, "1모"), _owned("대파", None, "1대")],
                missing_ingredients=[MissingIngredient(name=n) for n in missing],
            ),
            RecommendedMenu(
                title="양파볶음", summary="요약", available_ingredients=[_owned("양파", 2)]
            ),
        ]
    )


@pytest.mark.parametrize("missing", [[], ["간장"]])
def test_graph_moves_entries_and_never_looks_up_prices(missing: list[str]) -> None:
    """Phase 263: 옮겨 온 부족 재료가 있든, LLM 이 준 부족 재료가 있든 가격 조사 단계가 없다."""
    rec = _Rec([_graph_menu(missing)])
    final = _compile(rec, mg.Route("standard", "검색")).invoke(_state())
    assert "price_lookup" not in final["route"]
    assert "price_lookup" not in [n["node"] for n in final["trace"]["nodes"]]
    menu = next(m for m in final["agent_output"].menus if m.title == "두부조림")
    assert _missing_names(menu) == [*missing, "대파"]
    for miss in menu.missing_ingredients:
        assert miss.nearby_mart_options == [] and miss.online_shopping_options == []
    assert menu.estimated_missing_cost_online_krw is None
