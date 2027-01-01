"""Phase 249: 실제로 없는 요리 추천 막기 (워커 LangGraph 노드).

- `build_context`: 그대로 먹는 재료(과일·간식·음료)를 요리 재료 뒤로 보내고 `urgent` 대신
  `as_is`로 표시한다(임박 재료 우선 대상에서 뺀다).
- 프롬프트: 실제로 있는 요리·평범한 이름, 임박 재료는 어울릴 때만.
- `policy_filter`: 사유 코드 `unreal_dish`(C1 그대로 먹는 재료 + 조리법, C2 재료 3개 이상
  나열)로 빼 두고, 다시 만들어도 쓸 메뉴가 없으면 `rerank`가 되살린다(0개로 끝내지 않는다).

표는 `server/tests/fixtures/phase249_cases.json` 하나를 Rust 테스트
(`server/tests/phase249_unreal_dish.rs`)와 같이 읽는다. 한쪽만 고치면 그쪽 테스트가 깨진다.
"""

from __future__ import annotations

import json
from pathlib import Path
from typing import Any

import pytest

from app.schemas.menu_recommendation import (
    AvailableIngredient,
    MenuRecommendationAgentOutput,
    MenuRecommendationRequest,
    RecommendedMenu,
)
from app.services import dish_catalog as dc
from app.services import ingredient_match as im
from app.services import menu_agent
from app.services import menu_graph as mg

_SERVER = Path(__file__).resolve().parents[3] / "server"
CASES: dict[str, Any] = json.loads(
    (_SERVER / "tests" / "fixtures" / "phase249_cases.json").read_text(encoding="utf-8")
)


def _rows(key: str, at_least: int) -> list[Any]:
    rows = CASES[key]
    assert len(rows) >= at_least, f"{key}: {len(rows)}"
    return rows


def _row(item_id: int, name: str, category: str, days: int | None) -> dict[str, Any]:
    return {
        "id": item_id,
        "name": name,
        "category": category,
        "quantity": 1.0,
        "unit": "개",
        "days_until_expiry": days,
        "memo": None,
        "opened": False,
        "storage_type": None,
    }


def _menu(title: str, owned: list[tuple[str, int | None]] | None = None) -> RecommendedMenu:
    return RecommendedMenu(
        title=title,
        summary="요약",
        available_ingredients=[
            AvailableIngredient(name=n, matched_item_id=i) for n, i in owned or []
        ],
    )


def _cand(menu: RecommendedMenu) -> dict[str, Any]:
    return {"menu": menu, "non_fridge": [], "has_fridge_item": True}


def _inventory() -> list[dict[str, Any]]:
    """신고 화면과 같은 재고: 임박한 샤인머스켓·요거트·주스와 요리 재료."""
    return [
        _row(1, "샤인머스켓", "FRESH", 0),
        _row(2, "미나리", "FRESH", 1),
        _row(3, "딸기 요거트", "DAIRY", 1),
        _row(4, "순두부", "FRESH", 2),
        _row(5, "오렌지주스", "BEVERAGE", 2),
        _row(6, "느타리버섯", "FRESH", 5),
        _row(7, "우유", "BEVERAGE", 3),
    ]


# ---------------------------------------------------------------------------
# 공유 표
# ---------------------------------------------------------------------------


def test_rules_table_is_the_same_file_as_rust() -> None:
    rust = (_SERVER / "src" / "ai" / "ingredient_rules.json").read_bytes()
    assert im.RULES_PATH.read_bytes() == rust
    e = im.rules().eat_as_is
    assert "샤인머스켓" in e.names and "BEVERAGE" in e.categories
    assert "배추" in e.not_names and "과일샐러드" in e.title_allow


def test_eat_as_is_matches_the_shared_fixture() -> None:
    for name, category, expected in _rows("eat_as_is", 90):
        assert im.is_eat_as_is(name, category) is expected, (name, category)
    assert im.is_eat_as_is(None, None) is False


def _check_title_cases(key: str, at_least: int) -> None:
    for case in _rows(key, at_least):
        got = im.unreal_title_reason(case["title"], case["ingredients"], case["check_as_is"])
        assert got == case["expect"], case["title"]


def test_complaint_titles_match_the_shared_fixture() -> None:
    _check_title_cases("complaints", 6)
    # 신고된 여섯 제목 가운데 다섯은 규칙으로 걸리고, 재료 두 개 + 된장찌개는 통과(프롬프트에 맡김)
    assert sum(1 for c in CASES["complaints"] if c["expect"] is not None) == 5


def test_real_dishes_pass_the_shared_fixture() -> None:
    _check_title_cases("real_dishes", 50)
    assert all(c["expect"] is None for c in CASES["real_dishes"])


def test_unreal_dishes_match_the_shared_fixture() -> None:
    _check_title_cases("unreal_dishes", 14)


def test_title_helpers_match_the_shared_fixture() -> None:
    for title, names, count in _rows("ingredient_count", 9):
        assert im.title_ingredient_count(title, names) == count, title
    for title, tokens in _rows("title_tokens", 4):
        assert im.title_tokens(title) == tokens, title
    for title, expected in _rows("dish_word", 12):
        assert im.has_dish_word(im.title_tokens(title)) is expected, title


def test_prompt_sentences_match_the_shared_fixture() -> None:
    p = CASES["prompts"]
    assert menu_agent.URGENCY_PROMPT_RULE == p["URGENCY_PROMPT_RULE"]
    assert menu_agent.REAL_DISH_PROMPT_RULE == p["REAL_DISH_PROMPT_RULE"]
    assert menu_agent.AS_IS_PROMPT_RULE == p["AS_IS_PROMPT_RULE"]
    assert menu_agent.RESEARCH_DISH_RULE == p["RESEARCH_DISH_RULE"]
    assert menu_agent.REAL_DISH_SYSTEM_RULE == p["REAL_DISH_SYSTEM_RULE"]
    assert mg.AS_IS_LEGEND == p["AS_IS_LEGEND"]
    assert menu_agent.AS_IS_LEGEND == mg.AS_IS_LEGEND
    # Phase 256: 후보가 3개보다 적으면 전과 같은 질의(후보 이름 질의는 `phase256_cases.json`)
    assert menu_agent.recipe_research_prompt("가, 나", True) == p["recipe_research_prompt"]
    assert menu_agent.recipe_research_prompt("가, 나", True, ["a", "b"]) == (
        p["recipe_research_prompt"]
    )


# ---------------------------------------------------------------------------
# 프롬프트 (A) · 재고 다듬기 (B)
# ---------------------------------------------------------------------------


def test_prompt_rules_ask_for_real_dishes_and_make_expiring_optional() -> None:
    for fridge_only, has_selected, web in [
        (False, False, False),
        (True, False, False),
        (False, True, True),
        (True, True, True),
    ]:
        # Phase 256: 후보가 없을 때의 규칙 — 실제 요리 규칙(맨 앞) → (검색 글이 있으면) 웹검색 요리
        # 규칙 → … → 임박·개봉 규칙(후보 없는 글) → as_is 규칙(그런 재료가 있을 때만).
        # 줄 번호 대신 순서를 본다.
        for has_as_is in (False, True):
            rules = menu_agent._phase23_prompt_rules(
                fridge_only=fridge_only,
                has_selected=has_selected,
                web_search=web,
                urgency_rule=True,
                has_as_is=has_as_is,
            )
            lines = rules.split("\n")
            assert lines[0] == menu_agent.REAL_DISH_PROMPT_RULE
            assert (lines[1] == menu_agent.RESEARCH_DISH_RULE) is web
            assert (menu_agent.RESEARCH_DISH_RULE in lines) is web
            urgency = lines.index(menu_agent.URGENCY_PROMPT_RULE_NO_CANDIDATES)
            assert menu_agent.URGENCY_PROMPT_RULE not in lines
            assert (menu_agent.AS_IS_PROMPT_RULE in lines) is has_as_is
            if has_as_is:
                assert lines[urgency + 1] == menu_agent.AS_IS_PROMPT_RULE
            assert lines[-1] == f"- {menu_agent.DATA_ONLY_GUARD}"
            assert "재료를 우선 활용하는 메뉴를 앞에" not in rules
    # 긴급도 표시가 없는 옛 빠른 경로에도 실제 요리 규칙은 들어간다
    plain = menu_agent._phase23_prompt_rules(
        fridge_only=False, has_selected=False, web_search=False
    )
    assert menu_agent.REAL_DISH_PROMPT_RULE in plain
    # Phase 256: 임박·개봉 표시는 참고용(의무 아님)이고, 어떤 문장에도 예시 낱말이 없다
    for rule in (menu_agent.URGENCY_PROMPT_RULE, menu_agent.URGENCY_PROMPT_RULE_NO_CANDIDATES):
        assert "참고용" in rule
        assert rule.endswith("없으면 쓰지 않습니다. 쓰지 않아도 괜찮습니다.")
    assert "레시피 사이트에 그 이름으로 올라 있는 흔한 가정식만" in menu_agent.REAL_DISH_PROMPT_RULE
    assert "요리 재료로 쓰지 않습니다" in menu_agent.AS_IS_PROMPT_RULE
    for text in (
        menu_agent.REAL_DISH_PROMPT_RULE,
        menu_agent.AS_IS_PROMPT_RULE,
        menu_agent.URGENCY_PROMPT_RULE,
        menu_agent.REAL_DISH_SYSTEM_RULE,
        mg.AS_IS_LEGEND,
        mg.UNREAL_RETRY_FEEDBACK,
    ):
        for word in ("샤인머스켓", "요거트", "주스", "과자", "계란말이", "제육볶음", "예시"):
            assert word not in text, text


def test_system_prompts_carry_the_real_dish_rule_before_the_guard() -> None:
    tail = f"{menu_agent.REAL_DISH_SYSTEM_RULE}\n{menu_agent.DATA_ONLY_GUARD}"
    prompts = [
        menu_agent.fast_system_prompt(False),
        menu_agent.fast_system_prompt(True),
        menu_agent.tier_system_prompt(False),
        menu_agent.tier_system_prompt(True),
    ]
    for prompt in prompts:
        assert prompt.endswith(tail), prompt
        assert "실제로 있는 흔한 가정식" in prompt
        assert "최대한 활용" not in prompt


def test_build_context_moves_eat_as_is_items_last_without_the_urgent_mark() -> None:
    state = mg.prioritize_inventory(_inventory(), {"prioritize_expiring": True})
    ctx = mg.build_context(
        state["inventory"],
        {"prioritize_expiring": True},
        recent_menus=[],
        recently_cooked=[],
        avoid_ingredients=[],
        max_items=0,
    )
    other = ctx["other_inventory"]
    assert [r["name"] for r in other] == [
        "미나리",
        "순두부",
        "우유",
        "느타리버섯",
        "샤인머스켓",
        "딸기 요거트",
        "오렌지주스",
    ]
    for r in other:
        as_is = r["name"] in ("샤인머스켓", "딸기 요거트", "오렌지주스")
        assert ("as_is" in r) is as_is, r
        # 그대로 먹는 재료에는 urgent 를 싣지 않는다(임박 재료 우선 대상에서 뺀다)
        assert not (as_is and "urgent" in r), r
    assert other[0]["urgent"] is True
    assert other[2]["urgent"] is True  # 우유(D-3)는 요리 재료

    # 품목 수 상한에 걸리면 그대로 먹는 재료가 먼저 잘린다
    cut = mg.build_context(
        state["inventory"],
        {},
        recent_menus=[],
        recently_cooked=[],
        avoid_ingredients=[],
        max_items=4,
    )
    assert all("as_is" not in r for r in cut["other_inventory"])

    # 사용자가 고른 품목은 표시하지 않고 urgent 를 그대로 싣는다
    picked = mg.build_context(
        state["inventory"],
        {"selected_item_ids": [1]},
        recent_menus=[],
        recently_cooked=[],
        avoid_ingredients=[],
        max_items=0,
    )
    assert picked["selected_inventory"][0]["name"] == "샤인머스켓"
    assert "as_is" not in picked["selected_inventory"][0]
    assert picked["selected_inventory"][0]["urgent"] is True


def test_generate_prompt_explains_as_is_and_keeps_the_rules() -> None:
    state = mg.prioritize_inventory(_inventory(), {})
    ctx = mg.build_context(
        state["inventory"],
        {},
        recent_menus=[],
        recently_cooked=[],
        avoid_ingredients=[],
        max_items=0,
    )
    # Phase 256: 규칙은 상태로 만든다(as_is 재료가 재고에 있으니 설명·규칙이 들어간다)
    state: Any = {"request_context": {}, "resolved_region": "서울", **ctx}
    prompt = mg.build_generate_prompt(state)
    assert mg.AS_IS_LEGEND in prompt
    assert '"as_is": true' in prompt
    assert menu_agent.REAL_DISH_PROMPT_RULE in prompt
    assert menu_agent.AS_IS_PROMPT_RULE in prompt
    assert menu_agent.RESEARCH_DISH_RULE in prompt
    assert prompt.endswith(f"- {menu_agent.DATA_ONLY_GUARD}")
    # 그런 재료가 상한에서 잘려 재고에 없으면 설명도 규칙도 없다
    state = {**state, "other_inventory": [r for r in ctx["other_inventory"] if "as_is" not in r]}
    prompt = mg.build_generate_prompt(state)
    assert "as_is" not in prompt
    # 후보가 있으면 실제 요리·웹검색 요리 규칙 대신 후보 규칙 하나만 남는다
    state = {**state, "dish_candidates": [{"title": "미나리무침", "main": ["미나리"]}]}
    prompt = mg.build_generate_prompt(state)
    assert menu_agent.REAL_DISH_PROMPT_RULE not in prompt
    assert menu_agent.RESEARCH_DISH_RULE not in prompt
    assert menu_agent.URGENCY_PROMPT_RULE in prompt


def test_research_query_leaves_out_eat_as_is_items() -> None:
    inv = _inventory()
    assert menu_agent.research_names([], inv) == "미나리, 순두부, 느타리버섯, 우유"
    # 고른 품목은 넣는다
    assert menu_agent.research_names(inv[:1], inv[1:]) == (
        "샤인머스켓, 미나리, 순두부, 느타리버섯, 우유"
    )
    many = [_row(100 + i, f"재료{i}", "FRESH", None) for i in range(20)]
    assert len(menu_agent.research_names([], many).split(", ")) == 15
    # 그대로 먹는 재료뿐이면 빼지 않은 이름을 쓴다(질의가 `냉장고 재료()로…`가 되지 않게)
    fruit_only = [_row(1, "샤인머스켓", "FRESH", 0), _row(5, "오렌지주스", "BEVERAGE", 2)]
    assert menu_agent.research_names([], fruit_only) == "샤인머스켓, 오렌지주스"
    query = menu_agent.recipe_research_prompt("미나리, 순두부", False)
    assert "실제로 흔히 해 먹는" in query and "재료를 모두 쓸 필요는 없고" in query
    assert "기본 양념 외" not in query


# ---------------------------------------------------------------------------
# 정책 단계 (C)
# ---------------------------------------------------------------------------


def _complaint_menus() -> list[RecommendedMenu]:
    return [
        _menu("샤인머스켓 미나리 오리엔탈 무침", [("샤인머스켓", 1), ("미나리", 2)]),
        _menu("미나리 순두부 달걀찜", [("미나리", 2), ("순두부", 4), ("달걀", None)]),
        _menu("순두부찌개", [("순두부", 4), ("느타리버섯", 6)]),
    ]


def test_policy_filter_holds_unreal_menus_with_the_new_reason() -> None:
    inv = _inventory()
    out = mg.policy_filter(
        [_cand(m) for m in _complaint_menus()], inv, avoid=[], fridge_only=False
    )
    assert [m.title for m in out["kept_menus"]] == ["순두부찌개"]
    assert out["round_rejections"] == [
        {
            "title": "샤인머스켓 미나리 오리엔탈 무침",
            "reason": mg.REJECT_UNREAL,
            "names": [],
            "kind": im.UNREAL_AS_IS,
        },
        {
            "title": "미나리 순두부 달걀찜",
            "reason": mg.REJECT_UNREAL,
            "names": [],
            "kind": im.UNREAL_INGREDIENT_LIST,
        },
    ]
    assert [h["menu"].title for h in out["unreal_held"]] == [
        "샤인머스켓 미나리 오리엔탈 무침",
        "미나리 순두부 달걀찜",
    ]
    assert mg.REJECT_UNREAL == "unreal_dish"
    assert mg.REJECT_UNREAL.isascii() and len(mg.REJECT_UNREAL) <= 40

    # 사용자가 그대로 먹는 재료를 골랐으면 C1 은 보지 않는다
    picked = mg.policy_filter(
        [_cand(_complaint_menus()[0])], inv, avoid=[], fridge_only=False, selected_ids=[1]
    )
    assert len(picked["kept_menus"]) == 1 and picked["round_rejections"] == []


def test_restore_keeps_ingredient_list_titles_else_the_first_menu() -> None:
    a = {"menu": _menu("샤인머스켓 무침"), "kind": im.UNREAL_AS_IS}
    b = {"menu": _menu("미나리 순두부 달걀찜"), "kind": im.UNREAL_INGREDIENT_LIST}
    c = {"menu": _menu("딸기 계란말이"), "kind": im.UNREAL_AS_IS}
    assert [m.title for m in mg.restore_unreal_held([a, b, c])] == ["미나리 순두부 달걀찜"]
    assert [m.title for m in mg.restore_unreal_held([a, c])] == ["샤인머스켓 무침"]
    assert mg.restore_unreal_held([]) == []


def test_restore_fills_up_to_two_and_caps_all_flagged_at_three() -> None:
    def listed(title: str, round_no: int) -> dict[str, Any]:
        return {"menu": _menu(title), "kind": im.UNREAL_INGREDIENT_LIST, "round": round_no}

    fruit = {"menu": _menu("샤인머스켓 무침"), "kind": im.UNREAL_AS_IS, "round": 0}
    real = [_menu("순두부찌개"), _menu("미나리무침")]
    first = [listed(f"미나리 순두부 달걀 {w}", 0) for w in ("찜", "국", "전")]
    second = [listed(f"느타리버섯 당근 양파 {w}", 1) for w in ("볶음", "조림", "전")]

    def titles(held: list[dict[str, Any]], kept: list[RecommendedMenu]) -> list[str]:
        return [m.title for m in mg.restore_unreal_held(held, kept)]

    # 실제 요리가 2개 이상이면 되살리지 않는다
    assert titles([fruit, *first], real) == []
    # 1개뿐이면 재료 나열 제목 하나로 2개를 채운다(as_is 는 되살리지 않는다)
    assert titles([fruit, *first], real[:1]) == ["미나리 순두부 달걀 찜"]
    assert titles([fruit], real[:1]) == []
    # 이미 남아 있는 제목은 다시 넣지 않는다
    assert titles([listed("순두부 찌개", 0), *first], real[:1]) == ["미나리 순두부 달걀 찜"]
    # 모두 걸렸으면 마지막 차례 것부터 3개까지만(두 차례 6개를 모두 되살리지 않는다)
    assert titles([*first, *second], []) == [
        "느타리버섯 당근 양파 볶음",
        "느타리버섯 당근 양파 조림",
        "느타리버섯 당근 양파 전",
    ]
    assert titles([*first, *second[:1]], []) == [
        "느타리버섯 당근 양파 볶음",
        "미나리 순두부 달걀 찜",
        "미나리 순두부 달걀 국",
    ]
    # 같은 제목은 한 번만
    assert titles([first[0], listed("미나리 순두부 달걀 찜", 1)], []) == ["미나리 순두부 달걀 찜"]
    # 그대로 먹는 재료 제목뿐이면 마지막 차례의 첫 메뉴 하나
    late = {"menu": _menu("딸기 계란말이"), "kind": im.UNREAL_AS_IS, "round": 1}
    assert titles([fruit, late], []) == ["딸기 계란말이"]


def test_sauce_items_do_not_count_as_listed_ingredients() -> None:
    inv = [*_inventory(), _row(8, "쌈장", "SAUCE", None), _row(9, "애호박", "FRESH", 4)]
    menu = _menu("순두부 애호박 쌈장찌개", [("순두부", 4), ("애호박", 9), ("쌈장", 8)])
    by_id = {r["id"]: r for r in inv}
    # 양념 분류 품목(쌈장)은 세지 않아 재료 나열(3개 이상)이 아니다
    assert im.unreal_title_reason(menu.title, mg.unreal_check_names(menu, by_id), True) is None
    # Phase 267: 목록에 없는 제목은 재료 두 개 + 요리 낱말이면 건다(양념은 여전히 세지 않는다)
    assert mg.unreal_menu_reason(menu, inv, []) == im.UNREAL_INGREDIENT_PAIR
    inv[7]["category"] = "ETC"
    assert mg.unreal_menu_reason(menu, inv, []) == im.UNREAL_INGREDIENT_LIST


def test_eat_as_is_items_earn_no_expiring_credit() -> None:
    inv = _inventory()
    fruit = _menu("과일샐러드", [("샤인머스켓", 1)])
    namul = _menu("미나리무침", [("미나리", 2), ("샤인머스켓", 1)])
    assert mg.build_reason_line(fruit, inv) == "냉장고 재료만"
    assert mg.build_reason_line(namul, inv) == "임박 재료 활용 · 미나리 D-1 · 냉장고 재료만"
    # 재정렬 점수에도 넣지 않는다: 샤인머스켓(D-0)만 쓴 메뉴가 미나리(D-1) 메뉴를 앞서지 못한다
    menus, _ = mg.rerank(
        [fruit, namul],
        inv,
        selected_ids=[],
        prioritize_expiring=True,
        recent=[],
        cooked=[],
        fallback_notice=None,
    )
    assert [m.title for m in menus] == ["미나리무침", "과일샐러드"]


def test_regenerate_feedback_names_the_reason_and_asks_for_real_dishes() -> None:
    text = mg.regenerate_feedback(
        [
            {"title": "샤인머스켓 무침", "reason": mg.REJECT_UNREAL, "kind": im.UNREAL_AS_IS},
            {
                "title": "미나리 순두부 달걀찜",
                "reason": mg.REJECT_UNREAL,
                "kind": im.UNREAL_INGREDIENT_LIST,
            },
        ],
        [],
        [],
    )
    # Phase 256: 지어낸 제목은 되풀이하지 않고 수만 적는다. 남은 후보가 없으면 안내 줄을 붙인다.
    assert "샤인머스켓" not in text and "달걀찜" not in text
    assert "\n- 실제 요리 이름이 아닌 메뉴 2개를 뺐어요.\n" in text
    assert text.endswith(mg.UNREAL_RETRY_FEEDBACK)
    # 남은 후보가 있으면 그 이름을 잇고, 안내 줄은 붙이지 않는다
    with_candidates = mg.regenerate_feedback(
        [{"title": "샤인머스켓 무침", "reason": mg.REJECT_UNREAL, "kind": im.UNREAL_AS_IS}],
        ["순두부찌개"],
        [],
        candidate_titles=["미나리무침", "계란말이"],
    )
    assert (
        "- 실제 요리 이름이 아닌 메뉴 1개를 뺐어요. 남은 후보에서 고르세요: 미나리무침, 계란말이"
        in with_candidates.split("\n")
    )
    assert "샤인머스켓" not in with_candidates
    assert mg.UNREAL_RETRY_FEEDBACK not in with_candidates
    # 다른 사유뿐이면 안내 줄을 붙이지 않는다
    other = mg.regenerate_feedback(
        [{"title": "새우전", "reason": mg.REJECT_AVOID, "names": ["새우"]}], [], []
    )
    assert mg.UNREAL_RETRY_FEEDBACK not in other
    # 다른 사유는 전과 같이 제목을 적는다
    assert "- 새우전: 못 먹는 재료 사용(새우)" in other


def test_stub_titles_pass_the_filter() -> None:
    inv = _inventory()
    for fridge_only in (False, True):
        out = menu_agent._generate_stub_output(
            inv, MenuRecommendationRequest(fridge_only=fridge_only)
        )
        for menu in out.menus:
            assert mg.unreal_menu_reason(menu, inv, []) is None, menu.title


# ---------------------------------------------------------------------------
# 그래프 (가짜 생성기)
# ---------------------------------------------------------------------------


class _ScriptedSupervisor:
    def __init__(self, outputs: list[MenuRecommendationAgentOutput | Exception]) -> None:
        self.outputs = outputs
        self.prompts: list[str] = []

    def invoke(self, payload: dict[str, Any], config: Any = None) -> dict[str, Any]:
        self.prompts.append(payload["messages"][0]["content"])
        index = min(len(self.prompts) - 1, len(self.outputs) - 1)
        out = self.outputs[index]
        if isinstance(out, Exception):
            raise out
        return {"structured_response": out}


def _graph_input(**overrides: Any) -> dict[str, Any]:
    state: dict[str, Any] = {
        "inventory": _inventory(),
        "request_context": {"servings": 2, "fridge_only": False, "prioritize_expiring": True},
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


def _named(title: str, names: list[str]) -> RecommendedMenu:
    return _menu(title, [(n, None) for n in names])


def _unreal_round() -> MenuRecommendationAgentOutput:
    return MenuRecommendationAgentOutput(
        menus=[
            _named("샤인머스켓 미나리 오리엔탈 무침", ["샤인머스켓", "미나리"]),
            _named("미나리 순두부 달걀찜", ["미나리", "순두부", "달걀"]),
        ]
    )


def _real_round() -> MenuRecommendationAgentOutput:
    return MenuRecommendationAgentOutput(
        menus=[
            _named("순두부찌개", ["순두부", "느타리버섯"]),
            _named("미나리무침", ["미나리"]),
        ]
    )


def test_graph_regenerates_with_feedback_and_returns_real_dishes() -> None:
    sup = _ScriptedSupervisor([_unreal_round(), _real_round()])
    final = menu_agent.build_menu_graph(sup, verify_youtube=False).invoke(_graph_input())
    assert len(sup.prompts) == 2
    first, second = sup.prompts
    # 첫 프롬프트: 후보에서 고르라는 규칙(Phase 256: 후보가 있으면 실제 요리 규칙은 뺀다)과 as_is
    # 표시, 임박·개봉 표시는 참고용
    # Phase 267: 조건이 없고 후보가 4개 이상이면 후보 밖에서 보충한다는 말이 없는 규칙·문장이다
    assert dc.CANDIDATE_PROMPT_RULE_STRICT in first
    assert menu_agent.CANDIDATE_TASK_SENTENCE_STRICT in first
    assert dc.CANDIDATE_PROMPT_RULE not in first and "보충" not in first
    assert menu_agent.REAL_DISH_PROMPT_RULE not in first
    assert menu_agent.URGENCY_PROMPT_RULE in first
    # Phase 267: 후보가 보이면 그대로 먹는 재료(샤인머스켓)는 프롬프트 재고에 싣지 않는다 — 그
    # 규칙 줄도 없다. 후보에 쓰이는 품목은 그대로 실린다.
    assert "샤인머스켓" not in first and menu_agent.AS_IS_PROMPT_RULE not in first
    assert '"name": "미나리"' in first
    assert "[다시 생성]" not in first
    # 다시 만들 때(Phase 256): 지어낸 제목은 되풀이하지 않는다 — 수와 남은 후보만 적고, 그 안내는
    # 프롬프트의 맨 끝(자료 속 지시 금지 문장 뒤)에 온다
    assert "오리엔탈" not in second and "달걀찜" not in second
    feedback = second.split(f"- {menu_agent.DATA_ONLY_GUARD}\n\n", 1)[1]
    assert feedback.startswith("[다시 생성]")
    assert "- 실제 요리 이름이 아닌 메뉴 2개를 뺐어요. 남은 후보에서 고르세요: " in feedback
    assert "순두부찌개" in feedback.split("남은 후보에서 고르세요: ", 1)[1]
    assert second.startswith(first)
    output: MenuRecommendationAgentOutput = final["agent_output"]
    assert sorted(m.title for m in output.menus) == ["미나리무침", "순두부찌개"]
    assert final["notices"] == []
    assert output.fallback_notice is None
    assert final["unreal_kept"] == 0
    trace = final["trace"]
    assert trace["rejections"] == {mg.REJECT_UNREAL: 2}
    assert trace["dropped"]["unreal"] == 2
    assert "unreal_kept" not in trace["fallback"]
    assert trace["generations"] == 2 and trace["menus"] == 2


def test_graph_never_ends_with_zero_menus_because_of_this_filter(monkeypatch: Any) -> None:
    # Phase 251: 실제 요리 목록에 만들 수 있는 후보가 있으면 걸린 메뉴 대신 그 후보로 메뉴를
    # 만든다(`test_phase251_worker.py`). 여기서는 후보가 없을 때의 Phase 249 동작을 본다.
    monkeypatch.setattr(mg, "state_dish_candidates", lambda state: [])
    # 두 번 모두 없는 요리만 나오면(다시 만들기는 한 번뿐) 재료 나열 제목을 되살린다
    sup = _ScriptedSupervisor([_unreal_round()])
    final = menu_agent.build_menu_graph(sup, verify_youtube=False).invoke(_graph_input())
    assert len(sup.prompts) == 2
    output: MenuRecommendationAgentOutput = final["agent_output"]
    # 제목은 바꾸지 않고, 같은 제목은 한 번만
    assert [m.title for m in output.menus] == ["미나리 순두부 달걀찜"]
    assert final["unreal_kept"] == 1
    trace = final["trace"]
    assert trace["rejections"] == {mg.REJECT_UNREAL: 4}
    assert trace["fallback"]["unreal_kept"] == final["unreal_kept"]
    assert trace["menus"] == len(output.menus)

    # 다시 만들 수 없어도(시간·호출 상한) 0개로 끝내지 않는다
    only_fruit = MenuRecommendationAgentOutput(
        menus=[_named("샤인머스켓 미나리 오리엔탈 무침", ["샤인머스켓", "미나리"])]
    )
    sup2 = _ScriptedSupervisor([only_fruit])
    final2 = menu_agent.build_menu_graph(
        sup2, verify_youtube=False, can_regenerate=lambda: False
    ).invoke(_graph_input())
    assert len(sup2.prompts) == 1
    kept = final2["agent_output"].menus
    assert [m.title for m in kept] == ["샤인머스켓 미나리 오리엔탈 무침"]
    # 그대로 먹는 재료(샤인머스켓 D-0)는 임박 재료 활용 이유로 내세우지 않는다
    assert kept[0].reason_line == "임박 재료 활용 · 미나리 D-1 · 냉장고 재료만"


def test_graph_keeps_real_menus_and_drops_the_unreal_one_without_a_retry() -> None:
    mixed = MenuRecommendationAgentOutput(
        menus=[*_unreal_round().menus[:1], *_real_round().menus]
    )
    sup = _ScriptedSupervisor([mixed])
    final = menu_agent.build_menu_graph(sup, verify_youtube=False).invoke(_graph_input())
    assert len(sup.prompts) == 1
    assert sorted(m.title for m in final["agent_output"].menus) == ["미나리무침", "순두부찌개"]
    assert final["trace"]["rejections"] == {mg.REJECT_UNREAL: 1}


def test_graph_keeps_held_menus_when_the_regenerate_call_fails(monkeypatch: Any) -> None:
    # Phase 251: 실제 요리 목록에 만들 수 있는 후보가 있으면 걸린 메뉴 대신 그 후보로 메뉴를
    # 만든다(`test_phase251_worker.py`). 여기서는 후보가 없을 때의 Phase 249 동작을 본다.
    monkeypatch.setattr(mg, "state_dish_candidates", lambda state: [])
    # 첫 차례가 모두 걸렸고(쓸 메뉴 0개) 다시 만들기가 실패해도(시간 초과 등) 걸러 둔 메뉴로
    # 끝낸다 — 이 규칙이 없던 때에 성공하던 실행이 실패로 바뀌지 않는다.
    sup = _ScriptedSupervisor([_unreal_round(), TimeoutError("regenerate timed out")])
    final = menu_agent.build_menu_graph(sup, verify_youtube=False).invoke(_graph_input())
    assert len(sup.prompts) == 2
    output: MenuRecommendationAgentOutput = final["agent_output"]
    assert [m.title for m in output.menus] == ["미나리 순두부 달걀찜"]
    assert final["unreal_kept"] == 1
    trace = final["trace"]
    assert trace["fallback"]["regenerate_failed"] is True
    assert trace["fallback"]["unreal_kept"] == 1
    assert trace["rejections"] == {mg.REJECT_UNREAL: 2}
    assert trace["menus"] == 1

    # 그대로 먹는 재료 제목뿐이어도 첫 메뉴 하나로 끝낸다
    only_fruit = MenuRecommendationAgentOutput(
        menus=[_named("샤인머스켓 미나리 오리엔탈 무침", ["샤인머스켓", "미나리"])]
    )
    sup2 = _ScriptedSupervisor([only_fruit, TimeoutError("regenerate timed out")])
    final2 = menu_agent.build_menu_graph(sup2, verify_youtube=False).invoke(_graph_input())
    assert [m.title for m in final2["agent_output"].menus] == ["샤인머스켓 미나리 오리엔탈 무침"]

    # 첫 호출이 실패하면(걸러 둔 메뉴도 없음) 그대로 실패한다
    sup3 = _ScriptedSupervisor([TimeoutError("first call timed out")])
    with pytest.raises(TimeoutError):
        menu_agent.build_menu_graph(sup3, verify_youtube=False).invoke(_graph_input())


def test_graph_fills_up_to_two_menus_with_an_ingredient_list_title(monkeypatch: Any) -> None:
    # Phase 251: 실제 요리 목록에 만들 수 있는 후보가 있으면 걸린 메뉴 대신 그 후보로 메뉴를
    # 만든다(`test_phase251_worker.py`). 여기서는 후보가 없을 때의 Phase 249 동작을 본다.
    monkeypatch.setattr(mg, "state_dish_candidates", lambda state: [])
    # 실제 요리 1개 + 걸린 메뉴 2개: 다시 만들어도 새 메뉴가 없으면 재료 나열 제목 하나를 되살려
    # 2개로 끝낸다(as_is 제목은 되살리지 않는다). 3개가 1개로 줄지 않는다.
    mixed = MenuRecommendationAgentOutput(menus=[*_unreal_round().menus, _real_round().menus[0]])
    sup = _ScriptedSupervisor([mixed])
    final = menu_agent.build_menu_graph(sup, verify_youtube=False).invoke(_graph_input())
    # (a) 걸리지 않은 메뉴가 모자라면 먼저 한 번 다시 만든다. Phase 267 에서도 목록의 후보로 채울 수
    # 없으면(여기서는 후보가 없다) 전과 같다 — 다시 만들고, 그래도 모자라면 되살린다
    assert len(sup.prompts) == 2
    titles = sorted(m.title for m in final["agent_output"].menus)
    assert titles == ["미나리 순두부 달걀찜", "순두부찌개"]
    assert final["unreal_kept"] == 1
    assert final["trace"]["fallback"]["unreal_kept"] == 1

    # 두 차례 모두 재료 나열 제목뿐이면 마지막 차례 것부터 3개까지만 되살린다
    first = MenuRecommendationAgentOutput(
        menus=[
            _named(f"미나리 순두부 달걀 {w}", ["미나리", "순두부", "달걀"])
            for w in ("찜", "국", "전")
        ]
    )
    second = MenuRecommendationAgentOutput(
        menus=[
            _named(f"느타리버섯 당근 양파 {w}", ["느타리버섯", "당근", "양파"])
            for w in ("볶음", "조림", "전")
        ]
    )
    sup2 = _ScriptedSupervisor([first, second])
    final2 = menu_agent.build_menu_graph(sup2, verify_youtube=False).invoke(_graph_input())
    assert sorted(m.title for m in final2["agent_output"].menus) == [
        "느타리버섯 당근 양파 볶음",
        "느타리버섯 당근 양파 전",
        "느타리버섯 당근 양파 조림",
    ]
    assert final2["unreal_kept"] == 3
    assert final2["trace"]["rejections"] == {mg.REJECT_UNREAL: 6}
