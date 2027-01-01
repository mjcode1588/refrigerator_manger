"""Phase 150: AI recommendation algorithm 3 in the worker LangGraph nodes.

- `policy_filter`: menus clearly longer than `max_cook_minutes` are dropped (C > M × 1.2 and
  C > M + 10, no cook time → kept) with a regenerate reason and the notice;
- shared `dish_types` table (`ingredient_rules.json`, same file as the Rust copy) and
  `classify_dish_type`;
- `rerank`: `dish_type`, `cooked_dish_types` tie-breaker, top-two diversity swap;
- `verify_and_match`: `insufficient: true` on short owned ingredients, `양 부족 가능` reason part;
- regenerate feedback (`조리 시간`, `다른 종류도 섞어 주세요`) and the worker request field.
"""

from __future__ import annotations

import json
from pathlib import Path
from typing import Any

import pytest

from app.schemas.menu_recommendation import (
    AvailableIngredient,
    MenuRecommendationAgentOutput,
    RecommendedMenu,
)
from app.services import ingredient_match as im
from app.services import menu_graph as mg
from app.worker import WorkerRequest
from tests.graph_helpers import graph_from_supervisor

# Phase 267: 이 파일의 장면(쓸 메뉴가 하나 남음)은 목록의 후보로 채우기 전의 동작을 본다
pytestmark = pytest.mark.usefixtures("no_partial_fill")

RUST_RULES = Path(__file__).resolve().parents[3] / "server" / "src" / "ai"


def _row(
    item_id: int, name: str, days: int | None, *, quantity: float = 1.0, unit: str = "개"
) -> dict[str, Any]:
    return {
        "id": item_id,
        "name": name,
        "category": "FRESH",
        "quantity": quantity,
        "unit": unit,
        "days_until_expiry": days,
        "memo": None,
        "opened": False,
        "storage_type": None,
    }


def _menu(title: str, **kwargs: Any) -> RecommendedMenu:
    return RecommendedMenu(title=title, summary="요약", **kwargs)


def _titles(menus: list[RecommendedMenu]) -> list[str]:
    return [m.title for m in menus]


# ---------------------------------------------------------------------------
# 조리 시간 지키기
# ---------------------------------------------------------------------------


@pytest.mark.parametrize(
    ("cook", "limit", "dropped"),
    [
        (60, 30, True),  # 60 > 36 and 60 > 40
        (41, 30, True),
        (40, 30, False),  # 40 > 36 but not > 40
        (36, 30, False),
        (30, 30, False),
        (20, 10, False),  # 20 > 12 but not > 20
        (21, 10, True),
        (72, 60, False),  # 72 > 70 but not > 72
        (73, 60, True),
        (300, 240, True),
        (None, 30, False),  # 조리 시간 없음 → 유지
        (90, None, False),  # 조건 없음 → 유지
    ],
)
def test_cook_time_rule_table(cook: int | None, limit: int | None, dropped: bool) -> None:
    assert mg.cook_time_exceeds(cook, limit) is dropped


def test_policy_filter_drops_long_menus_with_reason_and_counts() -> None:
    inv = [_row(1, "두부", 2)]
    cands = [
        {
            "menu": _menu(title, cook_minutes=minutes),
            "non_fridge": [],
            "has_fridge_item": True,
        }
        for title, minutes in [("갈비찜", 90), ("두부조림", 25), ("계란말이", None)]
    ]
    out = mg.policy_filter(cands, inv, avoid=[], fridge_only=False, max_cook_minutes=30)
    assert _titles(out["kept_menus"]) == ["두부조림", "계란말이"]
    assert out["cook_dropped"] == 1
    assert out["round_rejections"] == [
        {
            "title": "갈비찜",
            "reason": mg.REJECT_COOK_TIME,
            "names": [],
            "cook_minutes": 90,
            "max_cook_minutes": 30,
        }
    ]
    no_limit = mg.policy_filter(cands, inv, avoid=[], fridge_only=False)
    assert len(no_limit["kept_menus"]) == 3 and no_limit["cook_dropped"] == 0
    assert mg.long_cook_notice(1) == "조리 시간이 긴 메뉴 1개를 뺐어요"
    assert mg.long_cook_notice(0) is None


# ---------------------------------------------------------------------------
# 메뉴 종류 표
# ---------------------------------------------------------------------------

DISH_TYPE_TABLE = [
    ("김치볶음밥", "밥"),
    ("제육볶음", "볶음"),
    ("된장찌개", "국물"),
    ("돼지고기 김치찌개(2인분)", "국물"),
    ("콩나물국", "국물"),
    ("콩나물국밥", "국물"),
    ("닭볶음탕", "국물"),
    ("버섯전골", "국물"),
    ("양송이 수프", "국물"),
    ("감자조림", "조림"),
    ("고등어구이", "구이"),
    ("소고기 스테이크", "구이"),
    ("시금치나물", "무침/나물"),
    ("오이무침", "무침/나물"),
    ("배추겉절이", "무침/나물"),
    ("잔치국수", "면"),
    ("토마토 파스타", "면"),
    ("볶음우동", "면"),
    ("물냉면", "면"),
    ("볶음면", "면"),
    ("제육볶음 덮밥", "밥"),
    ("참치김밥", "밥"),
    ("전복죽", "밥"),
    ("버섯리조또", "밥"),
    ("오므라이스", "밥"),
    ("콩나물밥", "밥"),
    ("김치전", "전"),
    ("부추부침개", "전"),
    ("닭가슴살 샐러드", "샐러드"),
    ("계란말이", "기타"),
    ("탕수육", "기타"),
    ("", "기타"),
]


@pytest.mark.parametrize(("title", "dish_type"), DISH_TYPE_TABLE)
def test_dish_type_table(title: str, dish_type: str) -> None:
    assert im.classify_dish_type(title) == dish_type


def test_dish_type_table_lives_in_the_shared_json() -> None:
    py = json.loads(im.RULES_PATH.read_text(encoding="utf-8"))
    rust = json.loads((RUST_RULES / "ingredient_rules.json").read_text(encoding="utf-8"))
    assert py == rust
    assert [d["type"] for d in py["dish_types"]] == [
        "국물", "볶음", "구이", "조림", "무침/나물", "면", "밥", "전", "샐러드",
        "기타",  # Phase 250: `맛탕`(고구마맛탕)은 국물(탕)이 아니다
    ]
    assert im.classify_dish_type("고구마맛탕") == "기타"
    assert im.classify_dish_type("꽃게탕") == "국물"
    assert py["dish_type_other"] == "기타"
    assert im.classify_dish_type(None) == "기타"


# ---------------------------------------------------------------------------
# rerank: 종류 다양성, 자주 해 먹는 종류
# ---------------------------------------------------------------------------


def _rerank(menus: list[RecommendedMenu], **kw: Any) -> list[RecommendedMenu]:
    args: dict[str, Any] = {
        "selected_ids": [],
        "prioritize_expiring": True,
        "recent": [],
        "cooked": [],
        "fallback_notice": None,
    }
    args.update(kw)
    inventory = args.pop("inventory", [])
    ordered, _ = mg.rerank(menus, inventory, **args)
    return ordered


def test_rerank_sets_dish_type_and_moves_other_type_to_second() -> None:
    menus = [_menu("김치찌개"), _menu("된장찌개"), _menu("제육볶음"), _menu("감자조림")]
    out = _rerank(menus)
    assert _titles(out) == ["김치찌개", "제육볶음", "된장찌개", "감자조림"]
    assert [m.dish_type for m in out] == ["국물", "볶음", "국물", "조림"]
    # 위 두 메뉴가 이미 다르면 그대로
    assert _titles(_rerank([_menu("김치찌개"), _menu("제육볶음"), _menu("된장찌개")])) == [
        "김치찌개",
        "제육볶음",
        "된장찌개",
    ]
    # 기타끼리는 같은 종류로 보지 않음
    assert _titles(_rerank([_menu("계란말이"), _menu("계란찜"), _menu("김치찌개")])) == [
        "계란말이",
        "계란찜",
        "김치찌개",
    ]


def test_diversity_respects_repeat_rank_and_selected_items() -> None:
    menus = [_menu("김치찌개"), _menu("된장찌개"), _menu("제육볶음")]
    # 다른 종류(제육볶음)가 최근 추천과 겹치면(반복 등급이 다르면) 올리지 않음
    assert _titles(_rerank(menus, recent=["제육볶음"])) == ["김치찌개", "된장찌개", "제육볶음"]
    # 둘째와 같은 반복 등급이면 올림 (모두 최근 추천)
    assert _titles(_rerank(menus, recent=["김치찌개", "된장찌개", "제육볶음"])) == [
        "김치찌개",
        "제육볶음",
        "된장찌개",
    ]
    # 고른 재료를 쓴 메뉴가 앞(앞선 규칙 우선): 고른 재료 수가 다르면 올리지 않음
    picked = [
        _menu("김치찌개", used_selected_items=["김치"]),
        _menu("된장찌개", used_selected_items=["두부"]),
        _menu("제육볶음"),
    ]
    assert _titles(_rerank(picked)) == ["김치찌개", "된장찌개", "제육볶음"]


def test_cooked_dish_types_are_only_a_tie_breaker() -> None:
    menus = [_menu("김치찌개"), _menu("제육볶음"), _menu("감자조림")]
    cooked_types = {"조림": 5, "볶음": 2}
    assert _titles(_rerank(menus, cooked_dish_types=cooked_types)) == [
        "감자조림",
        "제육볶음",
        "김치찌개",
    ]
    # 반복 등급이 먼저: 최근 추천과 겹친 감자조림은 그대로 뒤
    assert _titles(_rerank(menus, recent=["감자조림"], cooked_dish_types=cooked_types)) == [
        "제육볶음",
        "김치찌개",
        "감자조림",
    ]
    # 임박 재료 점수가 먼저
    inv = [_row(1, "두부", 1)]
    tofu = _menu(
        "두부찌개", available_ingredients=[AvailableIngredient(name="두부", matched_item_id=1)]
    )
    out = _rerank([*menus, tofu], inventory=inv, cooked_dish_types=cooked_types)
    assert _titles(out)[0] == "두부찌개"
    # 기록이 없으면 그대로
    assert _titles(_rerank(menus)) == ["김치찌개", "제육볶음", "감자조림"]


# ---------------------------------------------------------------------------
# 양 부족 표시
# ---------------------------------------------------------------------------


@pytest.mark.parametrize(
    ("amount", "quantity", "unit", "short"),
    [
        ("300g", 200.0, "g", True),
        ("300g", 0.2, "kg", True),
        ("150g", 0.2, "kg", False),
        ("1kg", 500.0, "g", True),
        ("500ml", 1.0, "l", False),
        ("2개", 1.0, "개", True),
        ("2개", 3.0, "ea", False),
        ("3ea", 2.0, "개", True),
        ("1/2개", 1.0, "개", False),
        ("2개", 1.0, "팩", False),  # 다른 단위 → 모름
        ("적당량", 0.0, "g", False),
        ("300g", None, "g", False),  # 보유량 모름
    ],
)
def test_insufficient_amount_table(
    amount: str, quantity: float | None, unit: str, short: bool
) -> None:
    assert im.amount_insufficient(amount, quantity, unit) is short


def test_verify_marks_insufficient_and_reason_line_appends_part() -> None:
    inv = [_row(1, "돼지고기", 9, quantity=200.0, unit="g"), _row(2, "양파", 9, quantity=3.0)]
    raw = MenuRecommendationAgentOutput(
        menus=[
            _menu(
                "제육볶음",
                cook_minutes=15,
                available_ingredients=[
                    AvailableIngredient(name="돼지고기", required_amount="300g"),
                    AvailableIngredient(name="양파", required_amount="1개"),
                ],
            )
        ]
    )
    cands = mg.verify_candidates(raw, inv, selected_ids=[], fridge_only=False)
    menu = cands[0]["menu"]
    assert [a.insufficient for a in menu.available_ingredients] == [True, None]
    dumped = menu.model_dump(mode="json")["available_ingredients"]
    assert dumped[0]["insufficient"] is True and dumped[1]["insufficient"] is None
    # 부족 재료 없음 + 15분 → 기존 이유 줄 뒤에 양 부족 가능 (40자 안)
    assert mg.build_reason_line(menu, inv) == "냉장고 재료만 · 15분 요리 · 양 부족 가능"
    # 다른 이유가 없으면 양 부족 가능만
    bare = _menu(
        "무언가",
        available_ingredients=[AvailableIngredient(name="x", insufficient=True)],
        missing_ingredients=[],
    )
    assert mg.build_reason_line(bare, inv) == "양 부족 가능"
    # 40자를 넘으면 붙이지 않음
    long_inv = [_row(i, f"아주긴재료이름{i}", 1) for i in range(1, 4)]
    long_menu = _menu(
        "긴 메뉴",
        used_selected_items=["선택재료하나", "선택재료둘"],
        available_ingredients=[
            AvailableIngredient(name=f"아주긴재료이름{i}", matched_item_id=i, insufficient=True)
            for i in range(1, 4)
        ],
    )
    line = mg.build_reason_line(long_menu, long_inv)
    assert line is not None and mg.INSUFFICIENT_REASON not in line
    assert len(line) <= 40
    # 임박 재료 점수·개수는 그대로
    assert mg.explain([long_menu], long_inv)[0].expiring_used_count == 3


def test_insufficient_field_is_optional_and_only_true() -> None:
    assert AvailableIngredient(name="a", insufficient=False).insufficient is None
    assert AvailableIngredient(name="a", insufficient="yes").insufficient is None  # type: ignore[arg-type]
    assert AvailableIngredient.model_validate({"name": "a"}).insufficient is None
    schema = json.dumps(MenuRecommendationAgentOutput.model_json_schema())
    assert "insufficient" not in schema and "dish_type" not in schema
    assert _menu("x", dish_type="  국물  ").dish_type == "국물"
    assert _menu("x", dish_type=3).dish_type is None  # type: ignore[arg-type]


# ---------------------------------------------------------------------------
# 재생성 피드백 · 그래프
# ---------------------------------------------------------------------------


def test_regenerate_feedback_text() -> None:
    text = mg.regenerate_feedback(
        [
            {
                "title": "갈비찜",
                "reason": mg.REJECT_COOK_TIME,
                "names": [],
                "cook_minutes": 90,
                "max_cook_minutes": 30,
            }
        ],
        [],
        [],
        same_dish_type="국물",
    )
    assert "- 갈비찜: 조리 시간이 조건보다 김(90분, 조건 30분 이내)" in text
    assert text.endswith("- 메뉴 종류가 모두 국물이에요: 다른 종류도 섞어 주세요")
    assert "다른 종류도 섞어 주세요" not in mg.regenerate_feedback([], [], [])


def test_same_dish_type_needs_three_known_menus() -> None:
    soups = [_menu("김치찌개"), _menu("된장찌개"), _menu("미역국")]
    assert mg.same_dish_type(soups) == "국물"
    assert mg.same_dish_type(soups[:2]) is None
    assert mg.same_dish_type([*soups, _menu("제육볶음")]) is None
    assert mg.same_dish_type([_menu("계란말이"), _menu("계란찜"), _menu("토스트")]) is None


class _ScriptedSupervisor:
    def __init__(self, outputs: list[MenuRecommendationAgentOutput]) -> None:
        self.outputs = outputs
        self.prompts: list[str] = []

    def invoke(self, payload: dict[str, Any], config: Any = None) -> dict[str, Any]:
        self.prompts.append(payload["messages"][0]["content"])
        index = min(len(self.prompts) - 1, len(self.outputs) - 1)
        return {"structured_response": self.outputs[index]}


def _graph_input(**overrides: Any) -> dict[str, Any]:
    state: dict[str, Any] = {
        "inventory": [_row(1, "두부", 2), _row(2, "김치", 9), _row(3, "돼지고기", 9)],
        "request_context": {
            "servings": 2,
            "fridge_only": False,
            "prioritize_expiring": True,
            "max_cook_minutes": 30,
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
    state.update(overrides)
    return state


def _avail(name: str) -> list[AvailableIngredient]:
    return [AvailableIngredient(name=name)]


def test_graph_regenerates_with_cook_time_and_mix_feedback() -> None:
    first = MenuRecommendationAgentOutput(
        menus=[
            _menu("김치찌개", cook_minutes=60, available_ingredients=_avail("김치")),
            _menu("돼지고기 짜글이찌개", cook_minutes=70, available_ingredients=_avail("돼지고기")),
            _menu("두부찌개", cook_minutes=20, available_ingredients=_avail("두부")),
        ]
    )
    second = MenuRecommendationAgentOutput(
        menus=[
            _menu("두부조림", cook_minutes=20, available_ingredients=_avail("두부")),
            _menu("김치전", cook_minutes=15, available_ingredients=_avail("김치")),
        ]
    )
    sup = _ScriptedSupervisor([first, second])
    compiled = graph_from_supervisor(sup, verify_youtube=False)
    final = compiled.invoke(_graph_input(cooked_dish_types={"전": 3}))
    assert len(sup.prompts) == 2
    feedback = sup.prompts[1]
    assert "- 김치찌개: 조리 시간이 조건보다 김(60분, 조건 30분 이내)" in feedback
    assert "다른 종류도 섞어 주세요" in feedback
    output: MenuRecommendationAgentOutput = final["agent_output"]
    # 임박 두부(D-2)를 쓴 두 메뉴가 앞, 그 안에서는 순서 유지; 김치전은 뒤
    assert _titles(output.menus) == ["두부찌개", "두부조림", "김치전"]
    assert [m.dish_type for m in output.menus] == ["국물", "조림", "전"]
    assert "조리 시간이 긴 메뉴 2개를 뺐어요" in final["notices"]


def test_graph_mix_feedback_alone_does_not_trigger_regenerate() -> None:
    soups = MenuRecommendationAgentOutput(
        menus=[
            _menu("김치찌개", cook_minutes=20, available_ingredients=_avail("김치")),
            _menu("두부찌개", cook_minutes=20, available_ingredients=_avail("두부")),
            _menu("돼지고기 김치찌개", cook_minutes=25, available_ingredients=_avail("돼지고기")),
        ]
    )
    sup = _ScriptedSupervisor([soups])
    compiled = graph_from_supervisor(sup, verify_youtube=False)
    final = compiled.invoke(_graph_input())
    assert len(sup.prompts) == 1
    assert final["same_dish_type"] == "국물"
    assert all(m.dish_type == "국물" for m in final["agent_output"].menus)
    assert not any("조리 시간" in n for n in final["notices"])


# ---------------------------------------------------------------------------
# 워커 요청
# ---------------------------------------------------------------------------


def _body(**extra: Any) -> dict[str, Any]:
    body: dict[str, Any] = {
        "inventory": [],
        "request": {"servings": 2, "max_cook_minutes": 30},
        "resolved_region": "서울",
        "bucket": "openai_bulk",
        "usage_totals": {},
    }
    body.update(extra)
    return body


def test_worker_request_cooked_dish_types_optional() -> None:
    assert WorkerRequest.model_validate(_body()).cooked_dish_types == {}
    req = WorkerRequest.model_validate(_body(cooked_dish_types={"국물": 3, "볶음": 1}))
    assert req.cooked_dish_types == {"국물": 3, "볶음": 1}
    assert req.request.max_cook_minutes == 30
    with pytest.raises(ValueError):
        WorkerRequest.model_validate(_body(cooked_dish_types={"국물": -1}))
    with pytest.raises(ValueError):
        WorkerRequest.model_validate(_body(cooked_dish_types={f"t{i}": 1 for i in range(51)}))
