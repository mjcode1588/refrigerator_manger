"""Phase 223 worker fixes: recipe research reuse on regenerate, lenient LLM scalars,
fridge-only prompt rules."""

from __future__ import annotations

import inspect
from typing import Any

import pytest
from pydantic import ValidationError

from app.schemas.menu_recommendation import (
    MenuRecommendationAgentOutput,
    MissingIngredient,
    RecommendedMenu,
)
from app.services import menu_agent
from app.services import menu_graph as mg
from app.services.ingredient_match import rules as ingredient_rules
from app.services.menu_agent import (
    MIN_REGENERATE_SECONDS,
    URGENCY_PROMPT_RULE,
    RecipeResearchCache,
    _phase23_prompt_rules,
)
from tests.graph_helpers import graph_from_supervisor

# ---------------------------------------------------------------------------
# 1. recipe research cache / regenerate gate
# ---------------------------------------------------------------------------


def test_research_runs_once_across_two_standard_generations() -> None:
    cache = RecipeResearchCache()
    calls: list[int] = []

    def research() -> str | None:
        calls.append(1)
        return "레시피 목록"

    assert cache.fetch(research) == "레시피 목록"
    assert cache.fetch(research) == "레시피 목록"
    assert len(calls) == 1


@pytest.mark.parametrize("failed", [None, ""])
def test_failed_or_empty_research_is_retried(failed: str | None) -> None:
    cache = RecipeResearchCache()
    results: list[str | None] = [failed, "두 번째 결과"]
    calls: list[int] = []

    def research() -> str | None:
        calls.append(1)
        return results[len(calls) - 1]

    assert cache.fetch(research) == failed
    assert cache.fetch(research) == "두 번째 결과"
    assert cache.fetch(research) == "두 번째 결과"
    assert len(calls) == 2


def test_regenerate_gate_with_and_without_cached_research() -> None:
    escalate = mg.ESCALATE_MIN_SECONDS[mg.TIER_STANDARD]
    assert escalate > MIN_REGENERATE_SECONDS
    cache = RecipeResearchCache()
    # 아직 생성 전 / lite 뒤: 기존 기준
    assert cache.regenerate_min_seconds(True) == MIN_REGENERATE_SECONDS
    cache.last_tier = mg.TIER_LITE
    assert cache.regenerate_min_seconds(True) == MIN_REGENERATE_SECONDS
    # standard 뒤, 검색 결과 없음: 검색 시간까지 필요
    cache.last_tier = mg.TIER_STANDARD
    assert cache.regenerate_min_seconds(True) == escalate
    # 검색을 쓸 수 없으면 다시 검색하지 않으므로 기존 기준
    assert cache.regenerate_min_seconds(False) == MIN_REGENERATE_SECONDS
    # 검색 결과가 있으면 기존 기준
    cache.fetch(lambda: "결과")
    assert cache.regenerate_min_seconds(True) == MIN_REGENERATE_SECONDS


def test_live_graph_closures_use_the_research_cache() -> None:
    source = inspect.getsource(menu_agent.run_menu_graph)
    assert "research_cache = RecipeResearchCache()" in source
    # Phase 256: 질의(후보 요리 이름으로 만들 수 있다)를 함께 넘겨, 같은 질의일 때만 다시 쓴다
    assert "research_cache.fetch(lambda: run_recipe_research(query), query)" in source
    assert "research_cache.regenerate_min_seconds(" in source
    assert "research_cache.last_tier = tier" in source


# ---------------------------------------------------------------------------
# 2. lenient scalars
# ---------------------------------------------------------------------------


def _menu(**overrides: Any) -> dict[str, Any]:
    return {"title": "두부조림", "summary": "간단한 두부조림", **overrides}


def _option(**overrides: Any) -> dict[str, Any]:
    return {
        "channel": "NEARBY_MART",
        "store_name": "이마트",
        "product_name": "대파 1단",
        "price_display": "2,980원",
        **overrides,
    }


@pytest.mark.parametrize("value", [0, -5, 301, 100000, "삼십분", 12.5, True, [30]])
def test_bad_cook_minutes_becomes_none(value: Any) -> None:
    assert RecommendedMenu.model_validate(_menu(cook_minutes=value)).cook_minutes is None


@pytest.mark.parametrize(("value", "expected"), [(1, 1), (300, 300), ("25", 25), (20.0, 20)])
def test_valid_cook_minutes_kept(value: Any, expected: int) -> None:
    assert RecommendedMenu.model_validate(_menu(cook_minutes=value)).cook_minutes == expected


def test_overlong_text_fields_are_truncated() -> None:
    menu = RecommendedMenu.model_validate(
        _menu(
            title="  " + "가" * 200,
            summary="  " + "나" * 500 + "  ",
            difficulty="다" * 50,
            recipe_source="라" * 100,
        )
    )
    assert menu.title == "가" * 150
    assert menu.summary == "나" * 400
    assert menu.difficulty == "다" * 30
    assert menu.recipe_source == "라" * 80


def test_overlong_recipe_url_dropped_and_normal_kept() -> None:
    long_url = "https://example.com/" + "a" * 500
    assert RecommendedMenu.model_validate(_menu(recipe_url=long_url)).recipe_url is None
    ok = RecommendedMenu.model_validate(_menu(recipe_url=" https://example.com/r "))
    assert ok.recipe_url == "https://example.com/r"


def test_price_options_of_any_shape_are_dropped() -> None:
    """Phase 263: 가격 후보는 읽지 않는다 — 쓸 수 있는 후보든 아니든, 형식이 틀렸든 모두 버린다
    (Phase 223 에서는 가게 이름·가격 표시가 빈 후보만 뺐다)."""
    miss = MissingIngredient.model_validate(
        {
            "name": "대파",
            "nearby_mart_options": [
                _option(price_display=""),
                _option(store_name="   "),
                _option(),
            ],
            "online_shopping_options": [
                _option(channel="ONLINE_SHOPPING", price_display=None),
            ],
        }
    )
    assert miss.nearby_mart_options == []
    assert miss.online_shopping_options == []
    for junk in ("목록이 아님", 7, None, [1, "x", {"channel": "SOMEWHERE"}]):
        odd = MissingIngredient.model_validate(
            {"name": "대파", "nearby_mart_options": junk, "online_shopping_options": junk}
        )
        assert odd.nearby_mart_options == [] and odd.online_shopping_options == []
    menu = RecommendedMenu.model_validate(
        _menu(estimated_missing_cost_nearby_krw=-1, estimated_missing_cost_online_krw="많음")
    )
    assert menu.estimated_missing_cost_nearby_krw is None
    assert menu.estimated_missing_cost_online_krw is None


def test_one_bad_scalar_no_longer_fails_the_whole_output() -> None:
    output = MenuRecommendationAgentOutput.model_validate(
        {
            "menus": [
                _menu(
                    cook_minutes=0,
                    summary="요" * 401,
                    missing_ingredients=[
                        {"name": "대파", "nearby_mart_options": [_option(price_display="")]}
                    ],
                ),
                _menu(title="된장찌개"),
            ]
        }
    )
    assert len(output.menus) == 2
    assert output.menus[0].cook_minutes is None
    assert len(output.menus[0].summary) == 400
    assert output.menus[0].missing_ingredients[0].nearby_mart_options == []


@pytest.mark.parametrize(
    "payload",
    [
        {"summary": "제목 없음"},
        {"title": "   ", "summary": "빈 제목"},
        {"title": "두부조림", "summary": "  "},
        # Phase 263: 가격 칸의 잘못된 값은 더는 실패가 아니다(읽지 않는다) — 위 테스트
        _menu(missing_ingredients=[{"required_amount": "1단"}]),
        _menu(missing_ingredients=[{"name": "대파", "category": "MOON"}]),
    ],
)
def test_genuinely_invalid_payload_still_fails(payload: dict[str, Any]) -> None:
    with pytest.raises(ValidationError):
        RecommendedMenu.model_validate(payload)


# ---------------------------------------------------------------------------
# 3. fridge-only prompt rules
# ---------------------------------------------------------------------------


def test_fridge_only_rule_does_not_forbid_a_pantry_staple() -> None:
    staples = ingredient_rules().pantry_staples
    assert "굴소스" in staples
    text = _phase23_prompt_rules(
        fridge_only=True,
        has_selected=False,
        web_search=False,
        staples_text=", ".join(staples),
    )
    # Phase 256: 사용자 쪽 규칙은 한 줄(금지 예시 목록은 없앴다 — 자세한 설명은 시스템
    # 프롬프트에만).
    # 기본 양념 목록에는 굴소스가 그대로 있고, 시스템 프롬프트도 같은 16개를 쓴다.
    assert "기본 양념 외 재료(" not in text
    listed = text.split("기본 양념(", 1)[1].split(")만 씁니다", 1)[0]
    assert listed == ", ".join(staples) and "굴소스" in listed and len(staples) == 16
    for system in (menu_agent.fast_system_prompt(True), menu_agent.tier_system_prompt(True)):
        assert f"기본 양념({listed})만으로" in system
    # 인자를 주지 않아도 같은 목록이다(옛 12개 목록을 쓰지 않는다)
    assert _phase23_prompt_rules(fridge_only=True, has_selected=False, web_search=False) == text


def test_urgency_rule_sits_between_fridge_only_and_youtube_rules() -> None:
    lines = _phase23_prompt_rules(
        fridge_only=True, has_selected=True, web_search=True, urgency_rule=True
    ).split("\n")
    # Phase 228: 마지막 줄은 자료 속 지시 금지 문장
    # Phase 256: 줄 수·줄 번호 대신 순서를 본다 — 실제 요리 규칙 → 웹검색 요리 규칙 → 고른 재료 →
    # 냉장고 재료 전용 → 임박·개봉(후보 없는 글) → 링크 → 금지 문장. 후보가 있으면 후보용 임박 규칙.
    def at(prefix: str) -> int:
        return next(i for i, line in enumerate(lines) if line.startswith(prefix))

    order = [
        at(menu_agent.REAL_DISH_PROMPT_RULE),
        at(menu_agent.RESEARCH_DISH_RULE),
        at(menu_agent.SELECTED_PROMPT_RULE),
        at(menu_agent.FRIDGE_ONLY_PROMPT_RULE_HEAD),
        at(menu_agent.URGENCY_PROMPT_RULE_NO_CANDIDATES),
        at(menu_agent.URL_PROMPT_RULE),
        at("- 재고 이름·메모"),
    ]
    assert order == sorted(order) and order[-1] == len(lines) - 1
    assert URGENCY_PROMPT_RULE not in lines
    with_candidates = _phase23_prompt_rules(
        fridge_only=True, has_selected=True, web_search=True, urgency_rule=True,
        has_candidates=True,
    ).split("\n")
    assert URGENCY_PROMPT_RULE in with_candidates
    assert "urgent·opened 표시는 참고용" in URGENCY_PROMPT_RULE
    assert "유통기한이 지난 재료" not in URGENCY_PROMPT_RULE
    assert sum("youtube_url" in line for line in lines) == 1


def test_urgency_rule_is_on_for_the_graph_prompt_only() -> None:
    # 빠른 경로 재료 줄에는 urgent/opened 표시가 없어 기본값은 끈다
    plain = _phase23_prompt_rules(fridge_only=True, has_selected=False, web_search=False)
    assert URGENCY_PROMPT_RULE not in plain
    assert menu_agent.URGENCY_PROMPT_RULE_NO_CANDIDATES not in plain
    captured: list[str] = []

    class _Supervisor:
        def invoke(self, payload: dict[str, Any], config: Any = None) -> Any:
            captured.append(payload["messages"][0]["content"])
            raise RuntimeError("stop after the prompt")

    from tests.test_phase148_worker_route import _state

    graph = graph_from_supervisor(_Supervisor(), verify_youtube=False)
    with pytest.raises(RuntimeError):
        graph.invoke(_state())
    # Phase 256: 후보가 있으면 후보용, 없으면 후보 없는 임박 규칙 — 둘 중 하나가 꼭 들어간다
    assert captured and (
        (URGENCY_PROMPT_RULE in captured[0])
        != (menu_agent.URGENCY_PROMPT_RULE_NO_CANDIDATES in captured[0])
    )
