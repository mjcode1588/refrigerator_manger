"""Phase 164: menu feedback (좋아요·별로예요) in the worker LangGraph nodes.

Same rules as the Rust `menu_history` final step:
- `build_context`: prompt rule `- 싫어한 메뉴(피하기): [...]` from `disliked_menus`;
- `rerank`: disliked menus get repeat rank 3 (behind menus cooked within 3 days);
  `liked_dish_types` add `LIKED_DISH_TYPE_WEIGHT` per like to the cooked-type tie-break;
- worker request optional fields `disliked_menus`, `liked_dish_types`.
"""

from __future__ import annotations

import re
from pathlib import Path
from typing import Any

import pytest

from app.schemas.menu_recommendation import (
    AvailableIngredient,
    MenuRecommendationAgentOutput,
    RecommendedMenu,
)
from app.services import menu_graph as mg
from app.worker import WorkerRequest
from tests.graph_helpers import graph_from_supervisor

RUST_HISTORY = Path(__file__).resolve().parents[3] / "server" / "src" / "ai" / "menu_history.rs"


def _menu(title: str, **kwargs: Any) -> RecommendedMenu:
    return RecommendedMenu(title=title, summary="요약", **kwargs)


def _titles(menus: list[RecommendedMenu]) -> list[str]:
    return [m.title for m in menus]


def _rerank(menus: list[RecommendedMenu], **kw: Any) -> list[RecommendedMenu]:
    args: dict[str, Any] = {
        "selected_ids": [],
        "prioritize_expiring": True,
        "recent": [],
        "cooked": [],
        "fallback_notice": None,
    }
    args.update(kw)
    ordered, _ = mg.rerank(menus, [], **args)
    return ordered


def _rust_const(name: str) -> int:
    m = re.search(rf"pub const {name}: \w+ = (\d+);", RUST_HISTORY.read_text(encoding="utf-8"))
    assert m, name
    return int(m.group(1))


def test_constants_match_rust() -> None:
    assert mg.LIKED_DISH_TYPE_WEIGHT == _rust_const("LIKED_DISH_TYPE_WEIGHT")
    assert mg.DISLIKED_MENU_MAX_TITLES == _rust_const("DISLIKED_MENU_MAX_TITLES")


def test_repeat_rank_disliked_is_three() -> None:
    assert mg.repeat_rank("김치찌개", [], [], ["돼지고기 김치찌개"]) == 3
    assert mg.repeat_rank("김치찌개", ["김치찌개"], ["김치찌개"], ["김치찌개"]) == 3
    assert mg.repeat_rank("김치찌개", [], ["김치찌개"], []) == 2
    assert mg.repeat_rank("김치찌개", [], [], None) == 0


def test_rerank_puts_disliked_behind_cooked() -> None:
    menus = [_menu("김치찌개"), _menu("계란말이"), _menu("두부조림"), _menu("감자볶음")]
    out = _rerank(
        menus,
        recent=["감자볶음"],
        cooked=["두부 조림"],
        disliked=["돼지고기 김치찌개"],
    )
    # Rust `phase164_disliked_menus_go_behind_cooked_menus` 와 같은 결과
    assert _titles(out) == ["계란말이", "감자볶음", "두부조림", "김치찌개"]
    # 별로예요만 있어도 정렬
    out = _rerank([_menu("계란말이"), _menu("감자볶음")], disliked=["계란말이"])
    assert _titles(out) == ["감자볶음", "계란말이"]


def test_rerank_liked_dish_types_break_ties() -> None:
    menus = lambda: [_menu("김치찌개"), _menu("제육볶음"), _menu("감자조림")]  # noqa: E731
    out = _rerank(menus(), liked_dish_types={"볶음": 1})
    assert _titles(out) == ["제육볶음", "김치찌개", "감자조림"]
    # 요리 3번(조림) < 요리 1번 + 좋아요 2개(볶음 1 + 4 = 5)
    assert mg.dish_type_score("볶음", {"조림": 3, "볶음": 1}, {"볶음": 2}) == 5
    out = _rerank(menus(), cooked_dish_types={"조림": 3, "볶음": 1}, liked_dish_types={"볶음": 2})
    assert _titles(out)[0] == "제육볶음"
    # 반복 등급(별로예요)이 먼저
    out = _rerank(menus(), liked_dish_types={"볶음": 5}, disliked=["제육볶음"])
    assert _titles(out)[2] == "제육볶음"
    # 평가가 없으면 그대로
    assert _titles(_rerank(menus())) == ["김치찌개", "제육볶음", "감자조림"]


def test_prompt_rule_lists_disliked_menus_like_rust() -> None:
    rules = mg.menu_history_prompt_rules([], [], [], ["오이무침", "오이 무침"])
    assert rules == (
        '- 싫어한 메뉴(피하기): ["오이무침"] — 가족이 별로라고 한 메뉴예요. '
        "같은 메뉴나 이름만 조금 다른 비슷한 메뉴는 추천하지 마세요."
    )
    rust = RUST_HISTORY.read_text(encoding="utf-8")
    assert (
        "- 싫어한 메뉴(피하기): {} — 가족이 별로라고 한 메뉴예요. "
        "같은 메뉴나 이름만 조금 다른 비슷한 메뉴는 추천하지 마세요." in rust
    )
    # 없으면 규칙 없음, 기존 규칙 사이(최근 추천 다음, 못 먹는 재료 앞)
    assert mg.menu_history_prompt_rules([], [], [], []) == ""
    both = mg.menu_history_prompt_rules(["감자볶음"], [], ["땅콩"], ["오이무침"]).split("\n")
    assert [line.split(":")[0] for line in both] == [
        "- 최근 추천한 메뉴(피하기)",
        "- 싫어한 메뉴(피하기)",
        "- 못 먹는 재료(알레르기·기피, 절대 사용 금지)",
    ]


def test_build_context_uses_disliked_menus() -> None:
    ctx = mg.build_context(
        [],
        {},
        recent_menus=[],
        recently_cooked=[],
        avoid_ingredients=[],
        max_items=10,
        disliked_menus=["오이무침"],
    )
    assert "싫어한 메뉴(피하기)" in ctx["context_rules"]


class _ScriptedSupervisor:
    def __init__(self, output: MenuRecommendationAgentOutput) -> None:
        self.output = output
        self.prompts: list[str] = []

    def invoke(self, payload: dict[str, Any], config: Any = None) -> dict[str, Any]:
        self.prompts.append(payload["messages"][0]["content"])
        return {"structured_response": self.output}


def _row(item_id: int, name: str) -> dict[str, Any]:
    return {
        "id": item_id,
        "name": name,
        "category": "FRESH",
        "quantity": 1.0,
        "unit": "개",
        "days_until_expiry": 9,
        "memo": None,
        "opened": False,
        "storage_type": None,
    }


def test_graph_prompt_and_rerank_use_feedback() -> None:
    avail = [AvailableIngredient(name="김치")]
    out = MenuRecommendationAgentOutput(
        menus=[
            _menu("김치찌개", cook_minutes=20, available_ingredients=avail),
            _menu("김치전", cook_minutes=20, available_ingredients=avail),
            _menu("김치볶음밥", cook_minutes=20, available_ingredients=avail),
        ]
    )
    sup = _ScriptedSupervisor(out)
    compiled = graph_from_supervisor(sup, verify_youtube=False)
    final = compiled.invoke(
        {
            "inventory": [_row(1, "김치")],
            "request_context": {"servings": 2, "fridge_only": False, "prioritize_expiring": True},
            "resolved_region": "서울",
            "preferred_marts": "",
            "recent_menus": [],
            "recently_cooked": [],
            "avoid_ingredients": [],
            "disliked_menus": ["김치찌개"],
            "liked_dish_types": {"밥": 1},
            "notices": [],
            "route": None,
            "agent_output": None,
        }
    )
    assert '- 싫어한 메뉴(피하기): ["김치찌개"]' in sup.prompts[0]
    titles = _titles(final["agent_output"].menus)
    assert titles[0] == "김치볶음밥"
    assert titles[-1] == "김치찌개"


def _body(**extra: Any) -> dict[str, Any]:
    body: dict[str, Any] = {
        "inventory": [],
        "request": {"servings": 2},
        "resolved_region": "서울",
        "bucket": "openai_bulk",
        "usage_totals": {},
    }
    body.update(extra)
    return body


def test_worker_request_feedback_fields_optional() -> None:
    req = WorkerRequest.model_validate(_body())
    assert req.disliked_menus == []
    assert req.liked_dish_types == {}
    req = WorkerRequest.model_validate(
        _body(disliked_menus=["오이무침"], liked_dish_types={"볶음": 2})
    )
    assert req.disliked_menus == ["오이무침"]
    assert req.liked_dish_types == {"볶음": 2}
    with pytest.raises(ValueError):
        WorkerRequest.model_validate(_body(liked_dish_types={"볶음": -1}))
    with pytest.raises(ValueError):
        WorkerRequest.model_validate(_body(disliked_menus=["x"] * 101))
