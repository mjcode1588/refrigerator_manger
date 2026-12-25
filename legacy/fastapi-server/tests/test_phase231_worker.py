"""Phase 231: (1) 양·온도·정도 낱말이 붙은 기본 양념을 알아본다(`뜨거운 물`, `소금 한 꼬집`).
(2) 가격 조사 대상 이름이 메뉴 순서에 따라 달라지지 않게 한다.
Rust 쪽 같은 테스트: `server/tests/phase230_ai_menu_fixes.rs` (phase231_*)."""

from __future__ import annotations

import pytest

from app.schemas.menu_recommendation import MissingIngredient, RecommendedMenu
from app.services import ingredient_match as im
from app.services import menu_graph as mg
from app.services.menu_agent import search_link_option

POSITIVE: list[tuple[str, list[str]]] = [
    ("뜨거운 물", ["물"]),
    ("끓는 물", ["물"]),
    ("찬물", ["물"]),
    ("소금 한 꼬집", ["소금"]),
    ("후추 톡톡", ["후추"]),
    ("식용유 적당량", ["식용유"]),
    ("간장 1/2 큰술", ["간장"]),
    ("소금·후추 약간씩", ["소금", "후추"]),
    ("온수", ["물"]),
    ("냉수", ["물"]),
    ("끓는물", ["물"]),
    ("물 2 컵", ["물"]),
    ("미지근한 물 500ML", ["물"]),
    ("다진 마늘 1 큰술", ["마늘(다진마늘)"]),
    ("소금 0.5 작은술", ["소금"]),
]
NEGATIVE = [
    "간장게장",
    "간장 게장",
    "소금빵",
    "물만두",
    "물김치",
    "소금물",
    "깨소금",
    "설탕당근",
    "참기름 두른 김",
    "고추장 삼겹살",
    "마늘쫑",
    "마늘 바게트",
    "된장찌개",
    "소금, 삼겹살",
    "물, 라면",
    "닭 1/2마리",
    "간장 치킨",
    "버터 한 조각",
    "소금 후추",
    "한 꼬집",
    "뜨거운",
    "뜨거운 찬",
    "간장 1 게장",
]


@pytest.mark.parametrize(("name", "want"), POSITIVE)
def test_qualified_staples_are_recognised(name: str, want: list[str]) -> None:
    assert im.match_pantry_staples(name) == want


@pytest.mark.parametrize("name", NEGATIVE)
def test_no_false_positive_staples(name: str) -> None:
    assert im.match_pantry_staples(name) is None


def test_butter_is_not_a_staple() -> None:
    assert im.match_pantry_staple("버터") is None


def test_qualifier_rule() -> None:
    for token in ["2", "1/2", "0.5", "500ml", "500ML", "1/2큰술", "큰술", "한", "반", "찬", "톡톡"]:
        assert im.is_staple_qualifier(token), token
    for token in ["1/2마리", "조각", "게장", "두른", "1/", "", "물", "2.5.1"]:
        assert not im.is_staple_qualifier(token), token


def _menu(title: str, *missing: MissingIngredient) -> RecommendedMenu:
    return RecommendedMenu(title=title, summary="요약", missing_ingredients=list(missing))


def test_missing_price_names_does_not_depend_on_menu_order() -> None:
    moved = MissingIngredient(name="양파", online_shopping_options=[search_link_option("양파")])
    assert mg.is_search_link_only(moved)
    with_moved = _menu("볶음", moved)
    with_llm = _menu("국", MissingIngredient(name="양파"))
    # 옮겨 온 `양파`가 먼저 나와도 LLM이 준 가격 없는 `양파`는 조사 대상
    assert mg.missing_price_names([with_moved, with_llm]) == ["양파"]
    assert mg.missing_price_names([with_llm, with_moved]) == ["양파"]
    assert mg.missing_price_names([with_moved, with_llm], with_moved=True) == ["양파"]
    assert mg.missing_price_names([with_llm, with_moved], with_moved=True) == ["양파"]
    # 옮겨 온 것뿐인 이름은 그대로 빠지고 `with_moved=True`일 때만 뒤에 붙는다
    other = _menu("찜", MissingIngredient(name="버섯"))
    assert mg.missing_price_names([with_moved]) == []
    assert mg.missing_price_names([with_moved, other]) == ["버섯"]
    assert mg.missing_price_names([with_moved, other], with_moved=True) == ["버섯", "양파"]
