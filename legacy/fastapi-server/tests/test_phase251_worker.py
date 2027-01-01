"""Phase 251: 후보 다듬기와, 지어낸 메뉴만 남았을 때 실제 요리 목록으로 대신 만들기 (워커).

- 후보 점수: 긴 요리(수육·보쌈·갈비찜)가 20~30분 요리보다 앞에 오지 않는다.
  `not_match`·`alternatives`·`family`·`매운` 태그 손질, 못 먹는 재료의 `매콤`.
- `catalog_fallback_menus`: 모델이 낸 메뉴가 모두 실제로 없는 요리 이름에 걸리면(다시 만든
  뒤에도), 걸린 메뉴를 되살리는 대신 후보(주재료가 모두 냉장고에 있는 것)로 메뉴를 만든다.

표는 `server/tests/fixtures/phase251_cases.json` 하나를 Rust 테스트
(`server/tests/phase251_catalog_fallback.rs`)와 같이 읽는다. 한쪽만 고치면 그쪽 테스트가 깨진다.
"""

from __future__ import annotations

import json
import re
from pathlib import Path
from typing import Any

import pytest
from fastapi.testclient import TestClient
from langchain_core.messages import AIMessage
from langchain_core.outputs import ChatGeneration, LLMResult

from app.core.config import settings
from app.schemas.menu_recommendation import (
    AvailableIngredient,
    MenuRecommendationAgentOutput,
    RecommendedMenu,
)
from app.services import dish_catalog as dc
from app.services import ingredient_match as im
from app.services import menu_agent
from app.services import menu_graph as mg
from app.worker import TOKEN_HEADER, WORKER_PATH, create_app

_SERVER = Path(__file__).resolve().parents[3] / "server"
_FIXTURES = _SERVER / "tests" / "fixtures"
CASES: dict[str, Any] = json.loads((_FIXTURES / "phase251_cases.json").read_text(encoding="utf-8"))

# 신고 화면에서 모델이 지어낸 세 제목(모두 실제로 없는 요리 이름에 걸린다)
INVENTED = [
    ("샤인머스켓 미나리 오리엔탈 무침", ["샤인머스켓", "미나리"]),
    ("샤인머스켓 베이컨대파 크림치즈 김말이", ["샤인머스켓", "베이컨", "대파", "크림치즈", "김"]),
    ("사골 토마토 느타리 채소전골", ["사골곰탕", "토마토", "느타리버섯", "양파", "대파"]),
]


def _inventory(key: str) -> list[dict[str, Any]]:
    """공유 표의 냉장고(긴급도순 — Rust 는 `sort_by_urgency` 로 같은 순서를 만든다)."""
    rows = [{**r, "quantity": 1.0, "unit": "개", "memo": None} for r in CASES["inventories"][key]]
    return mg.sort_by_urgency(rows)


def _candidates(case: dict[str, Any]) -> list[dict[str, Any]]:
    o = case["options"]
    return mg.dish_candidates(
        _inventory(case["inventory"]),
        selected_ids=o["selected_ids"],
        fridge_only=o["fridge_only"],
        max_cook_minutes=o["max_cook_minutes"],
        avoid=o["avoid"],
        recent=o["recent"],
        cooked=o["cooked"],
        disliked=o["disliked"],
        prioritize_expiring=o["prioritize_expiring"],
    )


def _fallback(case: dict[str, Any]) -> list[RecommendedMenu]:
    o = case["options"]
    return mg.catalog_fallback_menus(
        _candidates(case),
        _inventory(case["inventory"]),
        o["selected_ids"],
        avoid=o["avoid"],
        recent=o["recent"],
        cooked=o["cooked"],
        disliked=o["disliked"],
    )


def _strip_nulls(value: Any) -> Any:
    """Rust 는 없는 선택 값(`insufficient` 등)을 싣지 않는다 — null 인 값은 빼고 비교한다."""
    if isinstance(value, dict):
        return {k: _strip_nulls(v) for k, v in value.items() if v is not None}
    if isinstance(value, list):
        return [_strip_nulls(v) for v in value]
    return value


def _titles(items: list[Any]) -> list[str]:
    return [c["title"] if isinstance(c, dict) else c.title for c in items]


def _named(title: str, names: list[str]) -> RecommendedMenu:
    return RecommendedMenu(
        title=title,
        summary="요약",
        available_ingredients=[AvailableIngredient(name=n) for n in names],
    )


def _invented() -> MenuRecommendationAgentOutput:
    return MenuRecommendationAgentOutput(menus=[_named(t, names) for t, names in INVENTED])


# ---------------------------------------------------------------------------
# A. 후보 다듬기 (공유 표)
# ---------------------------------------------------------------------------


def test_json_copies_are_identical() -> None:
    for name in ("dish_catalog.json", "ingredient_rules.json"):
        rust = (_SERVER / "src" / "ai" / name).read_bytes()
        assert (dc.CATALOG_PATH.parent / name).read_bytes() == rust, name


def test_strings_match_the_shared_fixture() -> None:
    s = CASES["strings"]
    assert mg.CATALOG_FALLBACK_NOTICE == s["notice"]
    assert mg.CATALOG_FALLBACK_SUMMARY_HEAD == s["summary_head"]
    assert mg.CATALOG_FALLBACK_SUMMARY_TAIL == s["summary_tail"]
    assert mg.CATALOG_FALLBACK_RECIPE_SOURCE == s["recipe_source"]
    assert mg.CATALOG_FALLBACK_AMOUNT == s["amount"]
    assert mg.CATALOG_FALLBACK_MAX_MENUS == s["max_menus"]
    # 검색 없이 채우는 레시피 링크와 같은 출처 글, 스키마 기본값과 같은 필요량
    assert AvailableIngredient(name="x").required_amount == s["amount"]


def test_minutes_penalty_matches_the_shared_fixture() -> None:
    rows = CASES["minutes_penalty"]
    assert len(rows) >= 15
    for minutes, penalty in rows:
        assert mg.dish_minutes_penalty(minutes) == penalty, minutes
    # 40분까지는 예전과 같고(20분마다 1점), 그 뒤로는 더 가파르다
    assert [mg.dish_minutes_penalty(m) for m in (20, 30, 40)] == [1, 1, 2]
    assert mg.dish_minutes_penalty(70) - mg.dish_minutes_penalty(25) >= 10


def test_avoids_spicy_matches_the_shared_fixture() -> None:
    rows = CASES["avoids_spicy"]
    table = {tuple(avoid): expected for avoid, expected in rows}
    for avoid, expected in rows:
        assert mg.avoids_spicy(avoid) is expected, avoid
    assert table[("매콤한 음식",)] is True
    assert table[("매운탕",)] is False  # 요리·재료 이름
    for phrase in ("매운것", "안 매운 것", "맵지 않게"):
        assert table[(phrase,)] is True


def test_catalog_nits_match_the_shared_fixture() -> None:
    by_title = {d.title: d for d in dc.catalog().dishes}
    for row in CASES["dishes"]:
        d = by_title[row["title"]]
        assert d.minutes == row["minutes"], d.title
        assert list(d.main) == row["main"], d.title
        assert list(d.tags) == row["tags"], d.title
        assert d.family == row["family"], d.title
    assert "매운" in by_title["황태구이"].tags and "매운" in by_title["도토리묵무침"].tags
    assert by_title["녹두전"].minutes == 60
    assert by_title["크림리조또"].main == ("버섯", "우유", "밥")
    assert {by_title[t].family for t in ("라면", "계란라면", "김치라면", "떡라면")} == {"라면"}
    assert {by_title[t].family for t in ("군만두", "찐만두", "물만두")} == {"만두"}
    assert by_title["비빔만두"].family is None and by_title["만둣국"].family is None


def test_ingredient_matches_follow_the_shared_fixture() -> None:
    rows = CASES["ingredient_matches"]
    assert len(rows) >= 35
    for ingredient, name, expected in rows:
        assert dc.ingredient_matches(ingredient, name) is expected, (ingredient, name)
    table = {(i, n): e for i, n, e in rows}
    for name in ("돈등심", "돈안심", "돈까스", "돈가스"):
        assert table[("소고기", name)] is False
    for name in ("피넛버터", "아몬드버터", "버터와플"):
        assert table[("버터", name)] is False
    assert table[("감자", "돼지감자")] is False
    for name in ("안성탕면", "너구리", "진라면", "신라면", "삼양라면", "진라면 매운맛"):
        assert table[("라면", name)] is True
    # 컵라면은 봉지 라면 요리의 재료로 보지 않는다(기존 `컵` 제외 낱말과 같은 뜻)
    assert table[("라면", "육개장 사발면")] is False
    assert table[("김치", "맛김치")] and table[("새우", "대하")]
    assert table[("황태", "북어포")] and table[("황태", "먹태")]
    assert table[("고등어", "고등어통조림")]


def test_candidates_match_the_shared_fixture() -> None:
    cases = CASES["candidate_cases"]
    assert len(cases) >= 10
    for case in cases:
        name = case["name"]
        got = _candidates(case)
        assert got == case["expect"], name
        assert dc.candidates_block(got) == case["block"], name
        titles = _titles(got)
        assert set(case["include"]) <= set(titles), name
        assert not set(case["exclude"]) & set(titles), name
        for first, second in case["order"]:
            assert first in titles, (name, first)
            if second in titles:
                assert titles.index(first) < titles.index(second), (name, first, second)
        if "one_of" in case:
            assert len([t for t in titles if t in case["one_of"]]) == 1, name
        if "any_of" in case:
            assert set(case["any_of"]) & set(titles), name


def test_long_dishes_no_longer_lead_the_candidates() -> None:
    by_name = {c["name"]: c for c in CASES["candidate_cases"]}
    for name in ("long_dishes_go_after_quick_ones", "long_dishes_go_after_quick_ones_fridge_only"):
        titles = _titles(_candidates(by_name[name]))
        # Phase 267: 첫 후보는 불고기(같은 점수면 짧은 제목)이고, 제육볶음·제육덮밥은 같은 묶음이라
        # 하나만 남는다
        assert titles[0] == "불고기", name
        long_ones = [t for t in titles if t in ("수육", "보쌈")]
        assert long_ones, name
        pork = [t for t in titles if t in ("제육볶음", "제육덮밥", "돼지불고기")]
        assert len(pork) == 1, name
        for quick in ("삼겹살구이", "불고기", pork[0]):
            assert titles.index(quick) < titles.index(long_ones[0]), (name, quick)
    ribs = _titles(_candidates(by_name["grilled_ribs_before_braised_ribs"]))
    assert ribs.index("LA갈비구이") < ribs.index("갈비찜")


def test_long_classics_stay_when_the_fridge_fully_supports_them() -> None:
    # 더 빼는 점수에는 상한이 있다 — 재료가 다 있는 육개장(90분)은 후보에서 사라지지 않는다
    assert mg.DISH_LONG_PENALTY_MAX == 9
    assert [mg.dish_minutes_penalty(m) for m in (70, 90, 100)] == [12, 13, 15]
    by_name = {c["name"]: c for c in CASES["candidate_cases"]}
    for name in (
        "classic_fridge_keeps_a_long_classic",
        "classic_fridge_keeps_a_long_classic_fridge_only",
    ):
        titles = _titles(_candidates(by_name[name]))
        assert len(titles) == mg.DISH_CANDIDATE_LIMIT
        assert {"육개장", "갈비찜"} & set(titles), name


def test_avoided_optional_row_is_not_listed_as_owned() -> None:
    # 후보(프롬프트 참고용)는 남지만(모델이 조리법을 맞춘다), 못 먹는 부재료 품목은 가진 재료로
    # 적지 않는다
    case = next(
        c
        for c in CASES["candidate_cases"]
        if c["name"] == "avoided_optional_is_not_listed_as_owned"
    )
    gimbap = next(c for c in _candidates(case) if c["title"] == "김밥")
    assert "계란" not in [*gimbap["owned_main"], *gimbap["owned_optional"]]
    assert gimbap["owned_optional"]


def test_in_catalog_variant_titles_match_the_shared_fixture() -> None:
    rows = CASES["in_catalog"]
    assert len(rows) >= 100
    for title, expected in rows:
        assert dc.in_catalog(title) == expected, title
    table = dict((t, e) for t, e in rows)
    # 같은 요리의 다른 종류에 쓰는 재료를 앞에 붙인 제목은 그 요리다
    assert table["김치 참치 계란 볶음밥"] == "볶음밥"
    assert table["바지락 애호박 두부 된장국"] == "된장국"
    assert table["참치 계란 김밥"] == "김밥"
    # 신고 제목과 지어낸 제목은 여전히 목록의 요리가 아니다
    for title in (
        "샤인머스켓 미나리 오리엔탈 무침",
        "샤인머스켓 베이컨대파 크림치즈 김말이",
        "사골 토마토 느타리 채소전골",
        "사골 토마토 느타리 버섯전골",
        "미나리 순두부 달걀찜",
        "토마토 된장국",
        "치즈 미역국",
        "우유 김치찌개",
        "샤인머스켓 김치 참치 볶음밥",
        "김치 참치 계란 햄 볶음밥",  # 앞에 붙은 낱말은 3개까지
    ):
        assert table[title] is None, title
    assert sum(1 for _, e in rows if e is None) >= 75
    # 재료 나열 검사 면제도 따라온다(그대로 먹는 재료 제목은 그대로 걸린다)
    listed = _named("김치 참치 계란 볶음밥", ["김치", "참치", "계란", "밥"])
    assert im.unreal_title_reason(listed.title, ["김치", "참치", "계란", "밥"], True) == (
        im.UNREAL_INGREDIENT_LIST
    )
    assert mg.unreal_menu_reason(listed, [], []) is None
    fruit = _named("샤인머스켓 김치 참치 볶음밥", ["샤인머스켓", "김치", "참치", "밥"])
    assert mg.unreal_menu_reason(fruit, [], []) == im.UNREAL_AS_IS


# ---------------------------------------------------------------------------
# B. 실제 요리 목록으로 대신 만들기 — 순수 함수 (공유 표)
# ---------------------------------------------------------------------------


def test_fallback_menus_match_the_shared_fixture() -> None:
    cases = CASES["fallback_cases"]
    assert len(cases) >= 12
    for case in cases:
        got = [_strip_nulls(m.model_dump()) for m in _fallback(case)]
        assert got == case["menus"], case["name"]
        assert len(got) <= mg.CATALOG_FALLBACK_MAX_MENUS


def test_fallback_menus_hold_only_what_we_know() -> None:
    by_title = {d.title: d for d in dc.catalog().dishes}
    built_any = 0
    for case in CASES["fallback_cases"]:
        name = case["name"]
        o = case["options"]
        inventory = _inventory(case["inventory"])
        by_id = {r["id"]: r for r in inventory}
        candidates = {c["title"]: c for c in _candidates(case)}
        menus = _fallback(case)
        built_any += len(menus)
        # 종류가 다른 후보가 있으면 서로 다른 종류를 고른다
        if len(menus) == 2 and len({c["type"] for c in candidates.values()}) > 1:
            assert menus[0].dish_type != menus[1].dish_type, name
        for menu in menus:
            dish = by_title[menu.title]
            cand = candidates[menu.title]
            # 목록의 값만: 제목·조리 시간·종류, 난이도는 스키마 기본값
            assert menu.cook_minutes == dish.minutes and menu.dish_type == dish.type, name
            assert menu.difficulty == "보통"
            assert menu.summary == (
                f"{mg.CATALOG_FALLBACK_SUMMARY_HEAD}{', '.join(cand['main'])}"
                f"{mg.CATALOG_FALLBACK_SUMMARY_TAIL}"
            )
            # 주재료가 모두 냉장고에 있는 후보만(있다고 치는 밥도 실제로 있어야 한다)
            assert not cand["missing"] and len(cand["main"]) == len(dish.main), name
            # 재료는 모두 실제 냉장고 품목(이름·번호·보유량 그대로), 분량은 지어내지 않는다
            assert menu.available_ingredients, name
            for a in menu.available_ingredients:
                row = by_id[a.matched_item_id]
                assert a.name == row["name"] and a.required_amount == "적당량", name
                assert a.fridge_quantity == row["quantity"] and a.fridge_unit == row["unit"]
                assert a.days_until_expiry == row["days_until_expiry"] and a.insufficient is None
                # 그대로 먹는 재료는 사용자가 고른 것만
                assert not mg.row_eat_as_is(row) or row["id"] in o["selected_ids"], name
            ids = [a.matched_item_id for a in menu.available_ingredients]
            assert len(ids) == len(set(ids)), name
            owned = [*cand["owned_main"], *cand["owned_optional"]]
            assert [a.name for a in menu.available_ingredients] == owned, name
            # 부족 재료·양념·가격·유튜브는 비운다
            assert menu.missing_ingredients == [] and menu.pantry_seasonings == []
            assert menu.estimated_missing_cost_nearby_krw is None
            assert menu.estimated_missing_cost_online_krw is None
            assert menu.youtube_url is None and menu.youtube_video_id is None
            assert menu.youtube_title is None
            # 레시피는 검색 링크(주소 검사를 그대로 통과한다)
            assert menu.recipe_source == "만개의레시피 검색"
            assert menu.recipe_url == menu_agent._recipe_search_link(menu.title)
            assert menu_agent.sanitize_recipe_url(menu.recipe_url) == menu.recipe_url
            assert menu.recipe_url.startswith("https://www.10000recipe.com/recipe/list.html?q=")
            # 실제로 없는 요리 이름 검사를 통과하고, 목록의 요리다
            names = mg.unreal_check_names(menu, by_id)
            assert im.unreal_title_reason(menu.title, names, True) is None, name
            assert mg.unreal_menu_reason(menu, inventory, o["selected_ids"]) is None, name
            assert dc.in_catalog(menu.title) == menu.title
            # 조건을 지킨다: 조리 시간·못 먹는 재료·고른 재료
            assert not mg.cook_time_exceeds(menu.cook_minutes, o["max_cook_minutes"]), name
            assert mg.excluded_hit(menu, inventory, o["avoid"]) is None, name
            if o["selected_ids"]:
                assert menu.used_selected_items, name
            # 스키마 검증(다시 읽어도 같다)
            assert RecommendedMenu.model_validate(menu.model_dump()) == menu
    assert built_any >= 15


def test_fallback_menus_pass_the_verification_and_policy_steps_unchanged() -> None:
    for case in CASES["fallback_cases"]:
        name = case["name"]
        o = case["options"]
        inventory = _inventory(case["inventory"])
        menus = _fallback(case)
        if not menus:
            continue
        for fridge_only in (o["fridge_only"], True):
            # 검증 단계: 모든 재료가 냉장고 품목과 맞고(냉장고 재료 전용에서도) 그대로 남는다
            verified = mg.verify_candidates(
                MenuRecommendationAgentOutput(menus=menus),
                inventory,
                selected_ids=o["selected_ids"],
                fridge_only=fridge_only,
            )
            assert [c["non_fridge"] for c in verified] == [[] for _ in menus], name
            assert all(c["has_fridge_item"] for c in verified), name
            for cand, menu in zip(verified, menus, strict=True):
                again: RecommendedMenu = cand["menu"]
                assert again.available_ingredients == menu.available_ingredients, name
                assert again.missing_ingredients == [] and again.pantry_seasonings == []
                assert again.used_selected_items == menu.used_selected_items, name
                assert again.recipe_url == menu.recipe_url
            # 정책 단계: 하나도 빠지지 않는다
            out = mg.policy_filter(
                verified,
                inventory,
                avoid=o["avoid"],
                fridge_only=fridge_only,
                max_cook_minutes=o["max_cook_minutes"],
                selected_ids=o["selected_ids"],
            )
            assert _titles(out["kept_menus"]) == _titles(menus), name
            assert out["round_rejections"] == [] and out["unreal_held"] == []
        # 설명 단계가 다시 계산해도 임박 재료·이유 줄이 같다
        assert mg.explain(menus, inventory) == menus, name


def test_fallback_needs_a_complete_candidate() -> None:
    by_name = {c["name"]: c for c in CASES["fallback_cases"]}
    # 후보가 없으면 만들지 않는다
    assert _fallback(by_name["as_is_only_has_no_candidate"]) == []
    assert _fallback(by_name["complaint_selected_eat_as_is_has_no_candidate"]) == []
    # 후보는 있지만 밥이 냉장고에 없으면(일반 요청에서만 있다고 친다) 만들지 않는다
    rice = by_name["only_incomplete_candidates_rice_is_not_in_the_fridge"]
    assert _titles(_candidates(rice)) and _fallback(rice) == []
    # 계란 하나: 밥이 필요한 계란볶음밥·계란밥은 건너뛴다
    egg = _titles(_fallback(by_name["one_egg_rice_is_not_assumed"]))
    assert egg and not {"계란볶음밥", "계란밥"} & set(egg)
    # 주재료가 모자란 후보(`missing`)는 쓰지 않는다
    inventory = _inventory("complaint")
    for cand in mg.dish_candidates(inventory, limit=40):
        menu = mg.catalog_fallback_menu(cand, inventory, [])
        if cand["missing"]:
            assert menu is None, cand["title"]
    # 목록에 없는 제목·없는 품목 이름은 만들지 않는다
    base = _candidates(by_name["complaint_normal"])[0]
    assert mg.catalog_fallback_menu({**base, "title": "없는 요리"}, inventory, []) is None
    assert mg.catalog_fallback_menu({**base, "owned_main": ["없는 품목"]}, inventory, []) is None
    # 같은 이름의 품목이 둘이면 후보를 고를 때 맞은 앞(임박) 품목을 쓴다
    tofu = _fallback(by_name["same_name_rows_use_the_first_row"])
    assert [a.matched_item_id for a in tofu[0].available_ingredients if a.name == "두부"] == [2]


def test_fallback_skips_dishes_with_an_avoided_optional_ingredient() -> None:
    by_name = {c["name"]: c for c in CASES["fallback_cases"]}
    by_title = {d.title: d for d in dc.catalog().dishes}
    assert "계란" in by_title["김밥"].optional and "햄" in by_title["김밥"].optional
    # Phase 267 보완: 대신 만드는 메뉴는 금방 만드는 대표 가정식(30분 이하)을 먼저 고른다 —
    # 김밥(40분)은 첫 메뉴가 아니지만, 못 먹는 재료가 없으면 만들 수는 있다
    plain = by_name["gimbap_without_avoid"]
    gimbap = next(c for c in _candidates(plain) if c["title"] == "김밥")
    assert mg.catalog_fallback_menu(gimbap, _inventory(plain["inventory"]), [], []) is not None
    first = _fallback(plain)[0]
    assert mg.catalog_fallback_staple(first) and first.cook_minutes <= 30
    for name in (
        "avoided_optional_egg_blocks_gimbap",
        "avoided_optional_egg_blocks_gimbap_even_with_egg_in_the_fridge",
        "avoided_pork_blocks_dishes_with_ham_optional",  # 가공품: 돼지고기 → 햄
    ):
        case = by_name[name]
        # 후보(프롬프트 참고용)에는 남아 있지만 대신 만들지는 않는다
        assert "김밥" in _titles(_candidates(case)), name
        menus = _fallback(case)
        assert menus and "김밥" not in _titles(menus), name
        for menu in menus:
            dish = by_title[menu.title]
            for ex in case["options"]["avoid"]:
                assert not any(im.avoid_hit(ex, n) for n in (*dish.main, *dish.optional)), name
    # 한 요리만 봐도 같다
    assert mg.catalog_fallback_avoided(by_title["김밥"], ["계란"])
    assert mg.catalog_fallback_avoided(by_title["김밥"], ["돼지고기"])
    assert not mg.catalog_fallback_avoided(by_title["김밥"], ["새우"])
    assert not mg.catalog_fallback_avoided(by_title["김밥"], [])
    # 매운 음식을 피하면 `매운` 태그 요리는 만들지 않는다
    assert mg.catalog_fallback_avoided(by_title["김치찌개"], ["매운것"])
    for name in ("avoided_spicy_blocks_spicy_dishes", "avoided_spicy_ramen"):
        menus = _fallback(by_name[name])
        assert menus and all("매운" not in by_title[m.title].tags for m in menus), name


def test_fallback_skips_disliked_and_recent_dishes() -> None:
    by_name = {c["name"]: c for c in CASES["fallback_cases"]}
    assert _titles(_fallback(by_name["pork_and_beef"]))[0] == "불고기"  # Phase 267: 점수 변경
    # `별로예요`를 준 메뉴는 만들지 않는다 — 그것뿐이면 대신 만들지 않는다(Phase 249 대로)
    assert "삼겹살구이" not in _titles(_fallback(by_name["disliked_dish_is_skipped"]))
    assert _fallback(by_name["only_disliked_dish_means_no_fallback"]) == []
    # 최근 추천·요리한 메뉴는 새 메뉴가 있으면 쓰지 않고, 그것뿐이면 쓴다
    fresh = _titles(_fallback(by_name["recent_and_cooked_are_skipped_when_a_new_dish_remains"]))
    assert len(fresh) == 2 and not {"삼겹살구이", "제육볶음"} & set(fresh)
    assert _titles(_fallback(by_name["only_recent_dish_is_still_used"])) == ["알리오올리오"]
    assert _titles(_fallback(by_name["only_cooked_dish_is_still_used"])) == ["알리오올리오"]


def test_fallback_reason_line_never_says_fridge_only() -> None:
    built = 0
    for case in CASES["fallback_cases"]:
        inventory = _inventory(case["inventory"])
        for menu in _fallback(case):
            built += 1
            assert mg.is_catalog_fallback_menu(menu)
            assert "냉장고 재료만" not in (menu.reason_line or ""), case["name"]
            # 설명 단계가 다시 계산해도 같다
            assert mg.build_reason_line(menu, inventory) == menu.reason_line
    assert built >= 30
    by_name = {c["name"]: c for c in CASES["fallback_cases"]}
    # 소고기 하나로 만든 불고기(30분): 내세울 이유가 없으면 이유 줄은 없다
    beef = _fallback(by_name["beef_only_reason_line_does_not_say_fridge_only"])
    assert beef[0].title == "불고기" and beef[0].reason_line is None
    # 모델이 만든 같은 재료의 메뉴는 예전 그대로다
    inventory = _inventory("beef_only")
    plain = beef[0].model_copy(update={"summary": "요약"})
    assert not mg.is_catalog_fallback_menu(plain)
    assert mg.build_reason_line(plain, inventory) == "냉장고 재료만"


def test_fallback_notice_goes_first_and_survives_truncation() -> None:
    long = ["가" * 120 + ".", "나" * 120 + ".", "다" * 120 + "."]
    out = MenuRecommendationAgentOutput(menus=[_named("김치찌개", ["김치"])])
    merged = menu_agent._merge_notices(out, [*long, mg.CATALOG_FALLBACK_NOTICE]).fallback_notice
    assert merged is not None and len(merged) == 300
    assert merged.startswith(mg.CATALOG_FALLBACK_NOTICE + " " + long[0])
    # 모델의 안내 글이 있어도 맨 앞이다
    noted = out.model_copy(update={"fallback_notice": "라" * 200})
    merged = menu_agent._merge_notices(noted, [long[0], mg.CATALOG_FALLBACK_NOTICE]).fallback_notice
    assert merged is not None and merged.startswith(mg.CATALOG_FALLBACK_NOTICE)
    # 대신 고르지 않은 실행은 예전 순서 그대로
    merged = menu_agent._merge_notices(noted, ["안내 하나."]).fallback_notice
    assert merged == "라" * 200 + " 안내 하나."


def test_graph_puts_the_fallback_notice_before_earlier_notices() -> None:
    state = _graph_input("complaint")
    state["notices"] = ["먼저 쌓인 안내."]
    sup = _ScriptedSupervisor([_invented()])
    final = menu_agent.build_menu_graph(sup, verify_youtube=False).invoke(state)
    assert final["notices"][0] == mg.CATALOG_FALLBACK_NOTICE
    assert "먼저 쌓인 안내." in final["notices"][1:]


def test_graph_fallback_respects_avoided_optional_and_disliked() -> None:
    # 계란을 못 먹는 가구: 김밥(부재료 계란)은 대신 만들지 않는다
    state = _graph_input("gimbap")
    state["avoid_ingredients"] = ["계란"]
    sup = _ScriptedSupervisor([_invented()])
    final = menu_agent.build_menu_graph(sup, verify_youtube=False).invoke(state)
    titles = _titles(final["agent_output"].menus)
    assert titles and "김밥" not in titles and final["catalog_fallback"] == len(titles)
    # `별로예요`를 준 메뉴뿐이면 대신 만들지 않고 Phase 249 대로 끝낸다
    state = _graph_input("spaghetti_only", fridge_only=True)
    state["disliked_menus"] = ["알리오올리오"]
    sup = _ScriptedSupervisor([_invented()])
    final = menu_agent.build_menu_graph(sup, verify_youtube=False).invoke(state)
    assert "알리오올리오" not in _titles(final["agent_output"].menus)
    assert not final.get("catalog_fallback")
    assert mg.CATALOG_FALLBACK_NOTICE not in final["notices"]


def test_selected_items_are_used_by_the_fallback_menus() -> None:
    by_name = {c["name"]: c for c in CASES["fallback_cases"]}
    minari = _fallback(by_name["complaint_selected_minari"])
    assert minari and all(m.used_selected_items == ["미나리"] for m in minari)
    assert all("고른 재료 사용" in (m.reason_line or "") for m in minari)
    two = _fallback(by_name["complaint_selected_two"])
    assert two and all(m.used_selected_items for m in two)


# ---------------------------------------------------------------------------
# B. 그래프: 다시 만들기 → 채우기 → 실제 요리 목록으로 대신 만들기
# ---------------------------------------------------------------------------


class _ScriptedSupervisor:
    def __init__(self, outputs: list[MenuRecommendationAgentOutput | Exception]) -> None:
        self.outputs = outputs
        self.prompts: list[str] = []

    def invoke(self, payload: dict[str, Any], config: Any = None) -> dict[str, Any]:
        self.prompts.append(payload["messages"][0]["content"])
        out = self.outputs[min(len(self.prompts) - 1, len(self.outputs) - 1)]
        if isinstance(out, Exception):
            raise out
        return {"structured_response": out}


def _graph_input(key: str, **context: Any) -> dict[str, Any]:
    return {
        "inventory": [dict(r) for r in _inventory(key)],
        "request_context": {
            "servings": 2,
            "fridge_only": False,
            "prioritize_expiring": True,
            **context,
        },
        "resolved_region": "서울",
        "preferred_marts": "",
        "recent_menus": [],
        "recently_cooked": [],
        "avoid_ingredients": [],
        "notices": [],
        "route": None,
        "agent_output": None,
    }


def _run(
    outputs: list[MenuRecommendationAgentOutput | Exception], key: str, **context: Any
) -> tuple[dict[str, Any], _ScriptedSupervisor]:
    sup = _ScriptedSupervisor(outputs)
    final = menu_agent.build_menu_graph(sup, verify_youtube=False).invoke(
        _graph_input(key, **context)
    )
    return final, sup


_TRACE_TEXT = re.compile(r"^[A-Za-z0-9_.:-]{1,40}$")


def _assert_counts_only(value: Any) -> None:
    """Rust `validate_worker_trace` 와 같은 규칙: 숫자·불리언·null·짧은 코드 문자열만."""
    if isinstance(value, dict):
        for k, v in value.items():
            assert _TRACE_TEXT.match(k), k
            _assert_counts_only(v)
    elif isinstance(value, list):
        for v in value:
            _assert_counts_only(v)
    elif isinstance(value, str):
        assert _TRACE_TEXT.match(value), value
    else:
        assert value is None or isinstance(value, (bool, int, float))


def test_graph_replaces_all_flagged_menus_with_catalog_dishes() -> None:
    by_name = {c["name"]: c for c in CASES["fallback_cases"]}
    final, sup = _run([_invented()], "complaint")
    # 먼저 한 번 다시 만든다(주된 처방) — 그래도 모두 걸리면 목록의 후보로 대신 만든다
    assert len(sup.prompts) == 2 and "[다시 생성]" in sup.prompts[1]
    output: MenuRecommendationAgentOutput = final["agent_output"]
    titles = _titles(output.menus)
    assert sorted(titles) == sorted(_titles(by_name["complaint_normal"]["menus"]))
    # Phase 267: 후보 점수 변경. 보완: 통고기(`돼지고기`)로는 동그랑땡을 권하지 않는다(다짐육이어야
    # 한다)
    assert sorted(titles) == ["돼지고기김치찌개", "제육볶음"]
    # 지어낸 제목은 하나도 남지 않는다
    assert not {t for t, _ in INVENTED} & set(titles)
    assert all(dc.in_catalog(t) == t for t in titles)
    # 메뉴 내용은 순수 함수 결과와 같다(순서만 정렬 단계가 정한다)
    expected = {m["title"]: m for m in by_name["complaint_normal"]["menus"]}
    for menu in output.menus:
        assert _strip_nulls(menu.model_dump()) == expected[menu.title]
    # 안내는 `notices` 로 나가고(Rust 가 `fallback_notice` 로 합친다), 모델의 안내 글은 없다
    assert final["notices"] == [mg.CATALOG_FALLBACK_NOTICE]
    assert output.fallback_notice is None
    assert final["catalog_fallback"] == 2 and final["unreal_kept"] == 0
    trace = final["trace"]
    assert trace["fallback"]["catalog_fallback"] is True
    assert "unreal_kept" not in trace["fallback"]
    assert trace["rejections"] == {mg.REJECT_UNREAL: 6} and trace["dropped"]["unreal"] == 6
    assert trace["menus"] == 2 and trace["generations"] == 2
    assert trace["catalog"] == {"candidates": 12, "in_catalog": 2, "off_catalog": 0}
    # 수치·코드만 담는다(Rust `validate_worker_trace` 가 받는 모양)
    _assert_counts_only(trace)
    assert len(json.dumps(trace)) < 4096


def test_graph_drops_the_model_notice_with_the_invented_menus() -> None:
    raw = _invented().model_copy(update={"fallback_notice": "샤인머스켓으로 골랐어요."})
    final, _ = _run([raw], "complaint")
    assert final["agent_output"].fallback_notice is None
    assert final["notices"] == [mg.CATALOG_FALLBACK_NOTICE]


def test_graph_without_complete_candidates_keeps_the_phase249_outcome() -> None:
    # 후보가 없는 냉장고(그대로 먹는 재료뿐): 걸린 메뉴 가운데 첫 메뉴 하나로 끝낸다
    fruit = MenuRecommendationAgentOutput(
        menus=[_named("샤인머스켓 요거트 무침", ["샤인머스켓", "딸기 요거트"])]
    )
    final, sup = _run([fruit], "as_is_only")
    assert len(sup.prompts) == 2
    assert final["dish_candidates"] == []
    assert _titles(final["agent_output"].menus) == ["샤인머스켓 요거트 무침"]
    assert final["notices"] == [] and final["catalog_fallback"] == 0
    assert final["unreal_kept"] == 1
    assert "catalog_fallback" not in final["trace"]["fallback"]
    assert final["trace"]["fallback"]["unreal_kept"] == 1

    # 후보는 있지만 주재료가 모두 있는 것이 없다(밥이 없음): 재료 나열 제목을 되살린다
    listed = MenuRecommendationAgentOutput(
        menus=[_named("카레 감자 당근 양파 볶음", ["카레가루", "감자", "당근", "양파"])]
    )
    final2, _ = _run([listed], "curry_powder_only")
    assert final2["dish_candidates"] and final2["catalog_fallback"] == 0
    assert _titles(final2["agent_output"].menus) == ["카레 감자 당근 양파 볶음"]
    assert final2["notices"] == [] and final2["unreal_kept"] == 1


def test_graph_fills_the_missing_slot_when_one_real_menu_remains() -> None:
    # Phase 267: 걸리지 않은 메뉴가 하나 남았으면 지어낸 제목을 되살리지 않고 목록의 후보로 모자란
    # 자리 하나를 채운다. 뺀 이유가 실제로 없는 요리 이름뿐이라 다시 만들지도 않는다(LLM 호출 1회).
    mixed = MenuRecommendationAgentOutput(
        menus=[
            _named("샤인머스켓 미나리 오리엔탈 무침", ["샤인머스켓", "미나리"]),
            _named("미나리 순두부 달걀찜", ["미나리", "순두부", "달걀"]),
            _named("순두부찌개", ["순두부", "달걀"]),
        ]
    )
    final, sup = _run([mixed], "complaint")
    assert len(sup.prompts) == 1
    titles = _titles(final["agent_output"].menus)
    assert len(titles) == 2 and "순두부찌개" in titles
    assert "미나리 순두부 달걀찜" not in titles
    filled = next(m for m in final["agent_output"].menus if m.title != "순두부찌개")
    # 채운 메뉴는 목록의 후보로 만든 것이고, 남은 메뉴와 종류가 다르다
    assert mg.is_catalog_fallback_menu(filled) and dc.in_catalog(filled.title) == filled.title
    assert filled.title in _titles(final["dish_candidates"])
    assert filled.dish_type != "국물"
    assert final["catalog_fallback"] == 1 and final["unreal_kept"] == 0
    assert final["catalog_fallback_reason"] == mg.CATALOG_FALLBACK_REASON_PARTIAL_FILL
    assert final["notices"] == [dc.CATALOG_PARTIAL_FILL_NOTICE]
    fallback = final["trace"]["fallback"]
    assert fallback["catalog_fallback"] is True
    assert fallback["catalog_fallback_reason"] == "partial_fill"
    assert fallback["catalog_fallback_menus"] == 1
    assert final["trace"]["dropped"]["unreal_kinds"] == {"as_is": 1, "ingredient_list": 1}
    _assert_counts_only(final["trace"])

    # 다시 만든 차례가 실제 요리를 내면 그것을 쓴다(대신 만들지 않는다)
    real = MenuRecommendationAgentOutput(
        menus=[_named("순두부찌개", ["순두부"]), _named("미나리무침", ["미나리"])]
    )
    final2, _ = _run([_invented(), real], "complaint")
    assert sorted(_titles(final2["agent_output"].menus)) == ["미나리무침", "순두부찌개"]
    assert final2["catalog_fallback"] == 0 and final2["notices"] == []


def test_graph_fridge_only_fallback_uses_fridge_rows_only() -> None:
    final, _ = _run([_invented()], "complaint", fridge_only=True)
    output: MenuRecommendationAgentOutput = final["agent_output"]
    assert output.fridge_only is True and len(output.menus) == 2
    ids = {r["id"] for r in _inventory("complaint")}
    for menu in output.menus:
        assert menu.missing_ingredients == [] and menu.pantry_seasonings == []
        assert menu.available_ingredients
        assert all(a.matched_item_id in ids for a in menu.available_ingredients)
    assert final["notices"] == [mg.CATALOG_FALLBACK_NOTICE]
    # 냉장고 재료 전용 검사(기존 함수)를 그대로 통과한다
    menu_agent.ensure_fridge_only_menus(
        output, menu_agent.MenuRecommendationRequest(fridge_only=True)
    )


def test_graph_selected_item_fallback_uses_it_or_keeps_phase249() -> None:
    # 미나리(2)를 골랐다: 대신 만든 메뉴는 미나리를 쓴다
    listed = MenuRecommendationAgentOutput(
        menus=[_named("미나리 순두부 달걀찜", ["미나리", "순두부", "달걀"])]
    )
    final, _ = _run([listed], "complaint", selected_item_ids=[2])
    output: MenuRecommendationAgentOutput = final["agent_output"]
    assert _titles(output.menus) and final["catalog_fallback"] == len(output.menus)
    assert all(m.used_selected_items == ["미나리"] for m in output.menus)
    assert output.fallback_notice is None
    assert final["notices"] == [mg.CATALOG_FALLBACK_NOTICE]

    # 샤인머스켓(1)을 골랐다: 그것을 쓰는 후보가 없으므로 Phase 249 그대로(걸린 메뉴를 둔다)
    final2, _ = _run([listed], "complaint", selected_item_ids=[1])
    assert final2["dish_candidates"] == [] and final2["catalog_fallback"] == 0
    assert _titles(final2["agent_output"].menus) == ["미나리 순두부 달걀찜"]
    assert mg.CATALOG_FALLBACK_NOTICE not in final2["notices"]


def test_graph_respects_cook_time_and_avoid_in_the_fallback() -> None:
    state = _graph_input("complaint", max_cook_minutes=15)
    state["avoid_ingredients"] = ["돼지고기", "매운것"]
    sup = _ScriptedSupervisor([_invented()])
    final = menu_agent.build_menu_graph(sup, verify_youtube=False).invoke(state)
    menus = final["agent_output"].menus
    assert menus and final["catalog_fallback"] == len(menus)
    by_title = {d.title: d for d in dc.catalog().dishes}
    for menu in menus:
        assert menu.cook_minutes is not None and menu.cook_minutes <= 15
        assert "매운" not in by_title[menu.title].tags
        assert all("돼지고기" not in a.name for a in menu.available_ingredients)


def test_graph_falls_back_when_the_regenerate_call_fails() -> None:
    # 첫 차례가 모두 걸렸고 다시 만들기가 실패해도(시간 초과 등) 목록의 후보로 끝낸다
    final, sup = _run([_invented(), TimeoutError("regenerate timed out")], "complaint")
    assert len(sup.prompts) == 2
    assert sorted(_titles(final["agent_output"].menus)) == ["돼지고기김치찌개", "제육볶음"]
    trace = final["trace"]
    assert trace["fallback"]["regenerate_failed"] is True
    assert trace["fallback"]["catalog_fallback"] is True
    assert trace["rejections"] == {mg.REJECT_UNREAL: 3}

    # 다시 만들 수 없을 때(시간·호출 상한)도 같다 — LLM 호출은 늘지 않는다
    sup2 = _ScriptedSupervisor([_invented()])
    final2 = menu_agent.build_menu_graph(
        sup2, verify_youtube=False, can_regenerate=lambda: False
    ).invoke(_graph_input("complaint"))
    assert len(sup2.prompts) == 1
    assert sorted(_titles(final2["agent_output"].menus)) == ["돼지고기김치찌개", "제육볶음"]


def test_graph_survives_a_failing_fallback_builder(monkeypatch: pytest.MonkeyPatch) -> None:
    # 대신 만들기가 실패해도 추천은 Phase 249 결과로 끝난다
    def boom(*_a: Any, **_k: Any) -> Any:
        raise RuntimeError("catalog broken")

    monkeypatch.setattr(mg, "catalog_fallback_menus", boom)
    final, _ = _run([_invented()], "complaint")
    assert _titles(final["agent_output"].menus) == ["사골 토마토 느타리 채소전골"]
    assert final["catalog_fallback"] == 0 and final["notices"] == []


# ---------------------------------------------------------------------------
# B. 워커 응답까지
# ---------------------------------------------------------------------------

TOKEN = "worker-token-for-tests-0123456789abcdef"


class _WorkerSupervisor:
    def __init__(self, captured: dict[str, Any]) -> None:
        self.captured = captured

    def invoke(self, payload: dict[str, Any], config: Any = None) -> Any:
        self.captured["calls"] = self.captured.get("calls", 0) + 1
        message = AIMessage(
            content="ok",
            usage_metadata={"input_tokens": 100, "output_tokens": 50, "total_tokens": 150},
        )
        self.captured["llm"].callbacks[0].on_llm_end(
            LLMResult(generations=[[ChatGeneration(message=message)]])
        )
        return {"structured_response": _invented()}


def test_worker_response_carries_the_catalog_menus_notice_and_trace_marker(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    monkeypatch.setattr(settings, "app_env", "local")
    monkeypatch.setattr(settings, "py_ai_worker_token", TOKEN)
    monkeypatch.setattr(settings, "openai_api_key", "sk-test-dummy")
    monkeypatch.setattr(settings, "gemini_api_key", "")
    captured: dict[str, Any] = {}

    def fake_build(**kwargs: Any) -> Any:
        captured.update(kwargs)
        return _WorkerSupervisor(captured)

    monkeypatch.setattr(menu_agent, "build_menu_supervisor", fake_build)
    monkeypatch.setattr(
        mg,
        "decide_route",
        lambda *_a, **_k: mg.Route(
            mg.TIER_DEEP, "테스트 고정", allowed=(mg.TIER_DEEP,)
        ),
    )
    body = {
        "inventory": [
            {
                k: v
                for k, v in row.items()
                if k in ("id", "name", "category", "quantity", "unit", "days_until_expiry", "memo")
            }
            for row in _inventory("complaint")
        ],
        "request": {"servings": 2, "fridge_only": False},
        "resolved_region": "서울 마포구",
        "preferred_marts": "",
        "bucket": "openai_bulk",
        "provider_preference": "auto",
        "strict": True,
        "usage_totals": {
            b: {"tokens": 0, "requests": 0, "searches": 0}
            for b in ("openai_bulk", "openai_premium", "gemini_free")
        },
        "household_id": 1,
        "recommendation_id": 10,
    }
    with TestClient(create_app()) as client:
        res = client.post(WORKER_PATH, json=body, headers={TOKEN_HEADER: TOKEN})
    assert res.status_code == 200, res.text
    data = res.json()
    assert captured["calls"] == 2  # 생성 + 다시 만들기, 그 밖의 LLM 호출은 없다
    output = MenuRecommendationAgentOutput.model_validate(data["output"])
    assert sorted(_titles(output.menus)) == ["돼지고기김치찌개", "제육볶음"]
    assert data["notices"] == [mg.CATALOG_FALLBACK_NOTICE]
    assert output.fallback_notice is None
    assert data["trace"]["fallback"]["catalog_fallback"] is True
    _assert_counts_only(data["trace"])
    for menu in output.menus:
        assert menu.recipe_source == "만개의레시피 검색"
        assert menu.missing_ingredients == [] and menu.youtube_url is None
        assert all(a.required_amount == "적당량" for a in menu.available_ingredients)
