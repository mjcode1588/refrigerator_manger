"""Phase 146: recommendation algorithm as LangGraph nodes in the AI worker.

- pure node functions (no graph, no LLM): urgency, context rules, verify/remap, policy filter,
  rerank, explain — same rules as the Rust server (Phase 142·145);
- shared matching table (`ingredient_rules.json`) and the matcher false-positive fixes;
- the compiled graph with a fake supervisor: node order, single regenerate branch, budget;
- the worker endpoint accepts the extended request (old requests still work).
"""

from __future__ import annotations

import json
from pathlib import Path
from typing import Any

import pytest
from fastapi.testclient import TestClient

from app.core.config import settings
from app.schemas.menu_recommendation import (
    AvailableIngredient,
    MenuRecommendationAgentOutput,
    MissingIngredient,
    RecommendedMenu,
)
from app.services import ingredient_match as im
from app.services import menu_agent
from app.services import menu_graph as mg
from app.worker import TOKEN_HEADER, WORKER_PATH, WorkerRequest, create_app

# Phase 267: 이 파일의 장면(쓸 메뉴가 하나 남음)은 목록의 후보로 채우기 전의 동작을 본다
pytestmark = pytest.mark.usefixtures("no_partial_fill")

RUST_RULES = Path(__file__).resolve().parents[3] / "server" / "src" / "ai" / "ingredient_rules.json"


def _row(
    item_id: int,
    name: str,
    days: int | None,
    *,
    quantity: float = 1.0,
    unit: str = "개",
    category: str = "FRESH",
    opened: bool = False,
    storage_type: str | None = None,
) -> dict[str, Any]:
    return {
        "id": item_id,
        "name": name,
        "category": category,
        "quantity": quantity,
        "unit": unit,
        "days_until_expiry": days,
        "memo": None,
        "opened": opened,
        "storage_type": storage_type,
    }


def _missing(
    name: str, amount: str = "1개", nearby: int | None = None, online: int | None = None
) -> MissingIngredient:
    """Phase 263: 가격 정보를 없앴다 — 셋째·넷째 인자(예전의 마트·온라인 가격)는 쓰지 않는다."""
    del nearby, online
    return MissingIngredient(name=name, required_amount=amount)


def _menu(title: str, **kwargs: Any) -> RecommendedMenu:
    return RecommendedMenu(title=title, summary="요약", **kwargs)


# ---------------------------------------------------------------------------
# Shared matching table & matcher fixes (same tables as the Rust tests)
# ---------------------------------------------------------------------------


def test_rules_json_is_identical_to_rust_copy() -> None:
    if not RUST_RULES.exists():  # pragma: no cover - worker image has no server/ tree
        pytest.skip("server/ tree not available")
    assert json.loads(RUST_RULES.read_text(encoding="utf-8")) == im.load_rules_json()
    assert len(im.rules().pantry_staples) == 16
    assert im.match_pantry_staple("미림") == "맛술"
    assert im.match_pantry_staple("굴소스") == "굴소스"
    assert im.match_pantry_staple("치즈") is None


NON_MATCHES = [
    ("딸기", "딸기 우유"),
    ("사과", "사과 주스"),
    ("우유", "우유 식빵"),
    ("레몬", "레몬 즙"),
    ("토마토", "토마토 소스"),
    ("소고기", "소고기 다시다"),
    ("우유", "딸기 우유"),
    ("딸기 우유", "딸기"),
    ("배추", "양배추"),
    ("양배추", "배추"),
    ("버터", "땅콩버터"),
    ("땅콩버터", "버터"),
    ("우유", "바나나우유"),
    ("우유", "초코우유"),
    ("크림", "아이스크림"),
    ("계란", "구운계란"),
    ("계란", "구운 계란"),
    ("청양고추", "고추"),
    ("간장", "간장게장"),
    ("계란", "계란말이"),
    ("김치", "김치찌개"),
    ("두부", "두부조림"),
    ("치즈", "치즈케이크"),
    ("버터", "버터쿠키"),
    ("새우", "새우깡"),
    ("사과", "사과주스"),
    ("토마토", "토마토소스"),
    ("레몬", "레몬즙"),
    ("우유", "우유식빵"),
    ("소고기", "소고기다시다"),
    # Phase 142 table (still different)
    ("파", "양파"),
    ("고추", "고추장"),
    ("간장", "된장"),
    ("무", "알타리무"),
    ("삼겹살", "돼지고기"),
]

MATCHES = [
    ("계란", "계란", 100),
    ("달걀", "계란", 95),
    ("쪽파", "대파 1단", 95),
    ("두부", "부침두부", 80),
    ("두부", "찌개두부", 80),
    ("돼지고기", "대패삼겹살", 80),
    ("고추", "청양고추", 70),
    ("마늘", "깐마늘", 70),
    ("간장", "진간장", 70),
    ("간장", "양조간장", 70),
    ("김치", "배추김치", 95),  # Phase 163: 김치·배추김치 동의어 묶음
    ("우유", "서울우유", 70),
    ("우유", "서울 우유 1l", 85),
    ("계란", "유정란 계란 15구", 85),
    ("돼지고기", "돼지고기 앞다리살", 85),
    ("치즈", "치즈 슬라이스", 100),
    ("치즈", "치즈큐브", 60),
    ("당근", "당근채", 60),
    ("소고기", "소고기 국거리", 85),
]


@pytest.mark.parametrize(("required", "inventory"), NON_MATCHES)
def test_matcher_false_positives_are_fixed(required: str, inventory: str) -> None:
    assert im.match_score(required, inventory) is None


@pytest.mark.parametrize(("required", "inventory", "score"), MATCHES)
def test_matcher_keeps_good_matches(required: str, inventory: str, score: int) -> None:
    assert im.match_score(required, inventory) == score


def test_normalize_and_llm_id_check_match_rust() -> None:
    assert im.normalize("유정란 계란 15구").full == "유정란계란"
    assert im.normalize("국산 다진 마늘").full == "마늘"
    assert im.normalize("냉동 손질 오징어 300g").full == "오징어"
    assert im.normalize("생강").full == "생강"
    assert im.normalize("생").full == "생"
    assert im.compatible_for_llm_id("소고기", "한우 불고기용")
    assert im.compatible_for_llm_id("애호박", "호박")
    assert not im.compatible_for_llm_id("고추", "고추장")
    assert not im.compatible_for_llm_id("계란", "우유")
    for x, y in im.rules().deny_pairs:
        assert im.is_denied(x, y) and im.is_denied(y, x)


def test_avoid_hit_still_covers_products_made_from_the_ingredient() -> None:
    assert im.avoid_hit("땅콩", "땅콩버터")
    assert im.avoid_hit("새우", "새우깡")
    assert im.avoid_hit("우유", "딸기 우유")
    assert im.avoid_hit("돼지고기", "삼겹살")
    assert not im.avoid_hit("파", "양파")
    assert not im.avoid_hit("버터", "땅콩버터")
    assert not im.avoid_hit("무", "나무젓가락")


def test_amount_parsing() -> None:
    assert im.parse_amount("300g") == (300.0, "g")
    assert im.parse_amount("1/2 개") == (0.5, "개")
    assert im.parse_amount("1.5kg") == (1500.0, "g")
    assert im.parse_amount("약간") is None
    assert im.amount_exceeds_stock("3개", 1.0, "개")
    assert im.amount_exceeds_stock("500g", 0.3, "kg")
    assert not im.amount_exceeds_stock("1개", 1.0, "개")
    assert not im.amount_exceeds_stock("300g", 1.0, "개")


# ---------------------------------------------------------------------------
# prioritize_inventory / build_context
# ---------------------------------------------------------------------------


@pytest.mark.parametrize(
    ("days", "opened", "storage", "score"),
    [
        (0, False, None, 100),
        (-3, False, None, 100),
        (1, False, None, 90),
        (3, False, None, 70),
        (4, False, None, 50),
        (7, False, None, 35),
        (8, False, None, 20),
        (14, False, None, 14),
        (15, False, None, 10),
        (40, True, "FRIDGE", 23),
        (2, False, "freezer", 50),
        (10, False, None, 18),
        (500, False, None, 1),
        (None, False, None, 0),
        (None, True, None, 15),
    ],
)
def test_urgency_score_matches_rust(
    days: int | None, opened: bool, storage: str | None, score: int
) -> None:
    assert mg.urgency_score(days, opened, storage) == score


def test_prioritize_inventory_sorts_drops_expired_and_balances() -> None:
    rows = [
        _row(1, "애호박", 10),
        _row(2, "배추김치", 40, opened=True, category="KIMCHI"),
        _row(3, "새우살", 2, storage_type="FREEZER", category="MEAT"),
        _row(4, "돼지고기 앞다리살", 1, category="MEAT"),
        _row(5, "상한우유", -2, category="DAIRY"),
        _row(6, "지난두부", -1),
    ]
    out = mg.prioritize_inventory(rows, {"selected_item_ids": [6], "prioritize_expiring": True})
    assert [r["id"] for r in out["inventory"]] == [6, 4, 3, 2, 1]
    assert [r["urgency_score"] for r in out["inventory"]] == [100, 90, 50, 23, 18]
    assert out["notices"] == ["유통기한이 지난 재료 1개는 추천에서 뺐어요(확인 필요): 상한우유"]
    balanced = mg.prioritize_inventory(rows, {"prioritize_expiring": False})
    # 종류가 처음 나온 순서대로 한 개씩: MEAT(4) → KIMCHI(2) → FRESH(1) → MEAT(3)
    assert [r["id"] for r in balanced["inventory"]] == [4, 2, 1, 3]
    assert len(balanced["expired"]) == 2


def test_build_context_rules_match_rust_wording() -> None:
    inv = [_row(1, "두부", 1, opened=True), _row(2, "양파", 9)]
    ctx = mg.build_context(
        inv,
        {"selected_item_ids": [2], "exclude_ingredients": ["새우", "땅콩"]},
        recent_menus=["김치찌개", "돼지고기 김치찌개", "계란말이"],
        recently_cooked=["된장국"],
        avoid_ingredients=["새우"],
        max_items=40,
    )
    assert ctx["selected_ids"] == [2]
    assert ctx["selected_inventory"][0]["name"] == "양파"
    assert ctx["other_inventory"] == [
        {
            "id": 1,
            "name": "두부",
            "category": "FRESH",
            "quantity": 1.0,
            "unit": "개",
            "days_until_expiry": 1,
            "urgent": True,
            "opened": True,
        }
    ]
    assert ctx["avoid"] == ["새우", "땅콩"]
    rules = ctx["context_rules"]
    assert (
        '최근 추천한 메뉴(피하기): ["된장국", "김치찌개", "돼지고기 김치찌개", "계란말이"]' in rules
    )
    assert '못 먹는 재료(알레르기·기피, 절대 사용 금지): ["새우", "땅콩"]' in rules
    assert mg.menu_history_prompt_rules([], [], []) == ""


# ---------------------------------------------------------------------------
# verify_and_match / policy_filter / rerank / explain
# ---------------------------------------------------------------------------


def test_verify_remaps_only_confident_matches_without_totals() -> None:
    inv = [
        _row(1, "서울우유", 5),
        _row(2, "유정란 계란 15구", 9, quantity=2.0),
        _row(3, "대파", 4, unit="단"),
        _row(4, "두부", 3, quantity=300.0, unit="g"),
    ]
    raw = MenuRecommendationAgentOutput(
        menus=[
            _menu(
                "찌개",
                missing_ingredients=[
                    _missing("우유", "200ml", 2500, 2400),
                    _missing("계란", "10개", 4000, 3500),
                    _missing("파", "1단", 2000, 1800),
                    _missing("두부", "200g", 1500, None),
                ],
                estimated_missing_cost_nearby_krw=10_000,
                estimated_missing_cost_online_krw=9_000,
            )
        ]
    )
    [cand] = mg.verify_candidates(raw, inv, selected_ids=[], fridge_only=False)
    menu = cand["menu"]
    assert [m.name for m in menu.missing_ingredients] == ["우유", "계란"]
    assert [a.matched_item_id for a in menu.available_ingredients] == [3, 4]
    # Phase 263: 가격 정보를 없앴다 — 합계를 다시 내지 않는다(언제나 None), 가격 후보도 없다
    assert menu.estimated_missing_cost_nearby_krw is None
    assert menu.estimated_missing_cost_online_krw is None
    assert all(
        m.nearby_mart_options == [] and m.online_shopping_options == []
        for m in menu.missing_ingredients
    )


def test_verify_moves_owned_items_and_reports_no_totals() -> None:
    inv = [_row(1, "대파", 4, unit="단"), _row(2, "두부", None, unit="모")]
    raw = MenuRecommendationAgentOutput(
        menus=[
            _menu(
                "국",
                missing_ingredients=[_missing("대파", "1단", 5000), _missing("콩나물", "1봉")],
                estimated_missing_cost_nearby_krw=3_000,
            ),
            _menu(
                "부침",
                missing_ingredients=[_missing("두부", "1모", 1200, 1100)],
                estimated_missing_cost_nearby_krw=1_200,
                estimated_missing_cost_online_krw=1_100,
            ),
        ]
    )
    first, second = mg.verify_candidates(raw, inv, selected_ids=[], fridge_only=False)
    # Phase 263: 옮긴 뒤에도 합계는 없다
    assert [m.name for m in first["menu"].missing_ingredients] == ["콩나물"]
    assert first["menu"].estimated_missing_cost_nearby_krw is None
    assert first["menu"].estimated_missing_cost_online_krw is None
    assert second["menu"].missing_ingredients == []
    assert second["menu"].estimated_missing_cost_nearby_krw is None


def test_verify_rejects_llm_id_with_wrong_name_and_processed_items() -> None:
    inv = [_row(1, "고추장", None), _row(2, "청양고추", 5), _row(3, "딸기 우유", 1)]
    raw = MenuRecommendationAgentOutput(
        menus=[
            _menu(
                "볶음",
                available_ingredients=[
                    AvailableIngredient(name="고추", matched_item_id=1),
                    AvailableIngredient(name="딸기"),
                ],
            )
        ]
    )
    [cand] = mg.verify_candidates(raw, inv, selected_ids=[], fridge_only=False)
    # Phase 228: 맞는 품목이 없는 `딸기`는 보유로 두지 않고 부족 재료로 옮긴다
    assert [a.matched_item_id for a in cand["menu"].available_ingredients] == [2]
    assert [m.name for m in cand["menu"].missing_ingredients] == ["딸기"]


def test_policy_filter_drops_avoid_and_non_fridge_menus() -> None:
    inv = [_row(1, "새우", 1), _row(2, "두부", 2)]
    raw = MenuRecommendationAgentOutput(
        menus=[
            _menu("새우볶음밥", available_ingredients=[AvailableIngredient(name="새우")]),
            _menu("땅콩조림", missing_ingredients=[_missing("땅콩버터")]),
            _menu("두부부침", available_ingredients=[AvailableIngredient(name="두부")]),
            _menu(
                "치즈두부",
                available_ingredients=[
                    AvailableIngredient(name="두부"),
                    AvailableIngredient(name="치즈"),
                ],
            ),
        ]
    )
    cands = mg.verify_candidates(raw, inv, selected_ids=[], fridge_only=True)
    out = mg.policy_filter(cands, inv, avoid=["새우", "땅콩"], fridge_only=True)
    assert [m.title for m in out["kept_menus"]] == ["두부부침"]
    reasons = [(r["title"], r["reason"], r["names"]) for r in out["round_rejections"]]
    assert reasons == [
        ("새우볶음밥", mg.REJECT_AVOID, ["새우"]),
        ("땅콩조림", mg.REJECT_NON_FRIDGE, ["땅콩버터"]),
        ("치즈두부", mg.REJECT_NON_FRIDGE, ["치즈"]),
    ]
    assert mg.excluded_menus_notice(out["avoid_hits"], 1) == (
        "못 먹는 재료(새우)가 들어간 메뉴 1개를 뺐어요"
    )


def test_should_regenerate_rules() -> None:
    rej = [{"title": "x", "reason": mg.REJECT_AVOID, "names": ["새우"]}]
    kw: dict[str, Any] = {"generations": 1, "raw_menu_count": 3, "budget_ok": True}
    assert mg.should_regenerate(kept_count=1, round_rejections=rej, **kw)
    assert not mg.should_regenerate(kept_count=2, round_rejections=rej, **kw)
    # 아무것도 빼지 않았으면(LLM이 1개만 냄) 다시 만들지 않는다
    assert not mg.should_regenerate(kept_count=1, round_rejections=[], **kw)
    assert mg.should_regenerate(
        kept_count=0, round_rejections=[], generations=1, raw_menu_count=0, budget_ok=True
    )
    assert not mg.should_regenerate(kept_count=0, round_rejections=rej, **{**kw, "generations": 2})
    assert not mg.should_regenerate(
        kept_count=0, round_rejections=rej, **{**kw, "budget_ok": False}
    )


def test_rerank_and_explain_match_rust_rules() -> None:
    inv = [
        _row(1, "두부", 1),
        _row(2, "우유", 2),
        _row(3, "계란", 0),
        _row(4, "양파", 20),
    ]
    a = _menu(
        "양파볶음",
        cook_minutes=10,
        available_ingredients=[AvailableIngredient(name="양파", matched_item_id=4)],
    )
    b = _menu(
        "두부계란국",
        available_ingredients=[
            AvailableIngredient(name="두부", matched_item_id=1),
            AvailableIngredient(name="계란", matched_item_id=3),
            AvailableIngredient(name="우유", matched_item_id=2),
        ],
        missing_ingredients=[_missing("대파")],
    )
    c = _menu(
        "김치찌개", available_ingredients=[AvailableIngredient(name="양파", matched_item_id=4)]
    )
    menus, notice = mg.rerank(
        [a, c, b],
        inv,
        selected_ids=[],
        prioritize_expiring=True,
        recent=["돼지고기 김치찌개"],
        cooked=[],
        fallback_notice=None,
    )
    assert [m.title for m in menus] == ["두부계란국", "양파볶음", "김치찌개"]
    assert notice is None
    explained = mg.explain(menus, inv)
    assert explained[0].used_expiring_items == ["두부", "계란", "우유"]
    assert explained[0].expiring_used_count == 3
    assert explained[0].reason_line == "임박 재료 활용 · 계란 D-Day, 두부 D-1 +1"
    assert explained[1].reason_line == "냉장고 재료만 · 10분 요리"
    assert explained[1].expiring_used_count == 0
    for m in explained:
        assert m.reason_line is None or len(m.reason_line) <= 40


def test_rerank_selected_first_and_fallback_notice() -> None:
    inv = [_row(1, "두부", 5), _row(2, "양파", 5)]
    with_sel = _menu("두부조림", used_selected_items=["두부"])
    without = _menu("양파전")
    menus, notice = mg.rerank(
        [without, with_sel],
        inv,
        selected_ids=[1],
        prioritize_expiring=False,
        recent=[],
        cooked=["양파전"],
        fallback_notice=None,
    )
    assert [m.title for m in menus] == ["두부조림", "양파전"]
    assert notice == mg.DEFAULT_FALLBACK_NOTICE


# ---------------------------------------------------------------------------
# Compiled graph with a fake supervisor
# ---------------------------------------------------------------------------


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
        "inventory": [_row(1, "새우", 1), _row(2, "두부", 2), _row(3, "양파", 9)],
        "request_context": {"servings": 2, "fridge_only": False, "prioritize_expiring": True},
        "resolved_region": "서울",
        "preferred_marts": "",
        "recent_menus": ["두부조림"],
        "recently_cooked": [],
        "avoid_ingredients": ["새우"],
        "notices": [],
        "route": None,
        "agent_output": None,
    }
    state.update(overrides)
    return state


def _shrimp_round() -> MenuRecommendationAgentOutput:
    return MenuRecommendationAgentOutput(
        menus=[
            _menu("새우볶음밥", available_ingredients=[AvailableIngredient(name="새우")]),
            _menu("새우전", available_ingredients=[AvailableIngredient(name="새우")]),
            _menu("두부조림", available_ingredients=[AvailableIngredient(name="두부")]),
        ]
    )


def _good_round() -> MenuRecommendationAgentOutput:
    return MenuRecommendationAgentOutput(
        menus=[
            _menu("양파두부국", available_ingredients=[AvailableIngredient(name="양파")]),
            _menu("두부조림", available_ingredients=[AvailableIngredient(name="두부")]),
        ]
    )


def test_graph_nodes_and_regenerate_once_with_feedback() -> None:
    sup = _ScriptedSupervisor([_shrimp_round(), _good_round()])
    compiled = menu_agent.build_menu_graph(sup, recursion_limit=7, verify_youtube=False)
    nodes = set(compiled.get_graph().nodes.keys())
    assert set(mg.GRAPH_NODES) <= nodes
    final = compiled.invoke(_graph_input())
    assert len(sup.prompts) == 2
    assert '못 먹는 재료(알레르기·기피, 절대 사용 금지): ["새우"]' in sup.prompts[0]
    assert "[다시 생성]" not in sup.prompts[0]
    feedback = sup.prompts[1]
    assert "[다시 생성]" in feedback
    assert "- 새우볶음밥: 못 먹는 재료 사용(새우)" in feedback
    assert '이미 고른 메뉴(다시 추천하지 마세요): ["두부조림"]' in feedback
    assert '최근 추천·요리한 메뉴와 겹침(피하기): ["두부조림"]' in feedback
    output: MenuRecommendationAgentOutput = final["agent_output"]
    # 첫 차례의 두부조림 + 새 양파두부국 (두 번째 두부조림은 중복으로 건너뜀), 최근 메뉴는 뒤로
    assert [m.title for m in output.menus] == ["양파두부국", "두부조림"]
    assert output.menus[1].reason_line == "임박 재료 활용 · 두부 D-2 · 냉장고 재료만"
    assert final["notices"] == ["못 먹는 재료(새우)가 들어간 메뉴 2개를 뺐어요"]
    assert final["generations"] == 2
    assert final["route"] is None


def test_graph_regenerates_at_most_once() -> None:
    sup = _ScriptedSupervisor([_shrimp_round()])
    compiled = menu_agent.build_menu_graph(sup, verify_youtube=False)
    final = compiled.invoke(_graph_input())
    assert len(sup.prompts) == 2
    assert [m.title for m in final["agent_output"].menus] == ["두부조림"]


def test_graph_skips_regenerate_without_budget_or_rejections() -> None:
    sup = _ScriptedSupervisor([_shrimp_round()])
    compiled = menu_agent.build_menu_graph(sup, verify_youtube=False, can_regenerate=lambda: False)
    final = compiled.invoke(_graph_input())
    assert len(sup.prompts) == 1
    assert [m.title for m in final["agent_output"].menus] == ["두부조림"]

    single = MenuRecommendationAgentOutput(
        menus=[_menu("양파볶음", available_ingredients=[AvailableIngredient(name="양파")])]
    )
    sup2 = _ScriptedSupervisor([single])
    final2 = menu_agent.build_menu_graph(sup2, verify_youtube=False).invoke(_graph_input())
    assert len(sup2.prompts) == 1
    assert final2["agent_output"].menus[0].reason_line == "냉장고 재료만"


# ---------------------------------------------------------------------------
# Worker endpoint (extended request)
# ---------------------------------------------------------------------------

TOKEN = "worker-token-for-tests-0123456789abcdef"


@pytest.fixture()
def worker(monkeypatch: pytest.MonkeyPatch) -> dict[str, Any]:
    monkeypatch.setattr(settings, "app_env", "local")
    monkeypatch.setattr(settings, "py_ai_worker_token", TOKEN)
    monkeypatch.setattr(settings, "openai_api_key", "sk-test-dummy")
    monkeypatch.setattr(settings, "gemini_api_key", "")
    monkeypatch.setattr(settings, "ai_strict_free_tier_guard", True)
    captured: dict[str, Any] = {"outputs": [_shrimp_round(), _good_round()], "prompts": []}

    class _Sup:
        def invoke(self, payload: dict[str, Any], config: Any = None) -> dict[str, Any]:
            captured["prompts"].append(payload["messages"][0]["content"])
            index = min(len(captured["prompts"]) - 1, len(captured["outputs"]) - 1)
            return {"structured_response": captured["outputs"][index]}

    def fake_build(**kwargs: Any) -> Any:
        captured.update(kwargs)
        return _Sup()

    monkeypatch.setattr(menu_agent, "build_menu_supervisor", fake_build)
    # Phase 148: 감독 에이전트(deep) 등급으로 고정 — 등급 규칙은 test_phase148_worker_route.py
    monkeypatch.setattr(
        mg,
        "decide_route",
        lambda *_a, **_k: mg.Route(mg.TIER_DEEP, "테스트 고정", allowed=(mg.TIER_DEEP,)),
    )
    return captured


def _body(**extra: Any) -> dict[str, Any]:
    body: dict[str, Any] = {
        "inventory": [
            {
                "id": 1,
                "name": "새우",
                "category": "MEAT",
                "quantity": 1.0,
                "unit": "팩",
                "days_until_expiry": 1,
                "memo": None,
                "urgency_score": 90,
                "opened": False,
                "storage_type": "FRIDGE",
            },
            {
                "id": 2,
                "name": "두부",
                "category": "FRESH",
                "quantity": 1.0,
                "unit": "모",
                "days_until_expiry": 2,
                "memo": None,
                "urgency_score": 80,
                "opened": True,
                "storage_type": None,
            },
            {
                "id": 3,
                "name": "양파",
                "category": "FRESH",
                "quantity": 2.0,
                "unit": "개",
                "days_until_expiry": 9,
                "memo": None,
            },
        ],
        "request": {"servings": 2},
        "resolved_region": "서울 마포구",
        "bucket": "openai_bulk",
        "usage_totals": {},
    }
    body.update(extra)
    return body


def test_worker_request_schema_accepts_new_optional_fields() -> None:
    old = WorkerRequest.model_validate(_body())
    assert old.recent_menus == [] and old.avoid_ingredients == []
    assert old.inventory[2].urgency_score is None and old.inventory[2].opened is False
    new = WorkerRequest.model_validate(
        _body(recent_menus=["두부조림"], recently_cooked=["된장국"], avoid_ingredients=["새우"])
    )
    assert new.inventory[1].opened is True and new.inventory[0].storage_type == "FRIDGE"
    with pytest.raises(ValueError):
        WorkerRequest.model_validate(_body(recent_menus=["x"] * 101))


def test_worker_runs_graph_with_history_and_returns_reason_lines(worker: dict[str, Any]) -> None:
    with TestClient(create_app()) as client:
        res = client.post(
            WORKER_PATH,
            json=_body(recent_menus=["두부조림"], avoid_ingredients=["새우"]),
            headers={TOKEN_HEADER: TOKEN},
        )
    assert res.status_code == 200, res.text
    body = res.json()
    assert len(worker["prompts"]) == 2
    menus = body["output"]["menus"]
    assert [m["title"] for m in menus] == ["양파두부국", "두부조림"]
    assert menus[1]["expiring_used_count"] == 1
    assert menus[1]["reason_line"] == "임박 재료 활용 · 두부 D-2 · 냉장고 재료만"
    assert "못 먹는 재료(새우)가 들어간 메뉴 2개를 뺐어요" in body["notices"]
    # opened 표시가 프롬프트 재고 행에 실린다
    assert '"opened": true' in worker["prompts"][0]


def test_worker_old_request_without_history_still_works(worker: dict[str, Any]) -> None:
    worker["outputs"] = [_good_round()]
    with TestClient(create_app()) as client:
        res = client.post(WORKER_PATH, json=_body(), headers={TOKEN_HEADER: TOKEN})
    assert res.status_code == 200, res.text
    # Phase 267: 목록에 없는 제목 검사(재료 두 개 + 요리 낱말)가 `양파두부국` 을 건다. 이 파일은
    # 모자란 자리 채우기를 껐으므로(`no_partial_fill`) 전과 같이 한 번 다시 만들고, 그래도
    # 모자라면 되살린다
    assert len(worker["prompts"]) == 2
    assert "최근 추천한 메뉴(피하기)" not in worker["prompts"][0]
    titles = [m["title"] for m in res.json()["output"]["menus"]]
    assert titles == ["두부조림", "양파두부국"]


def test_phase192_avoid_filter_covers_derived_products_seasonings_and_titles() -> None:
    # 금지 쌍(냉장고 품목으로는 다른 재료)이어도 그 재료로 만든 것은 못 먹는 재료다
    for avoid, name in [
        ("새우", "새우젓"),
        ("두부", "순두부"),
        ("김치", "총각김치"),
        ("멸치", "멸치액젓"),
        ("치즈", "크림치즈"),
        ("오징어", "오징어채"),
    ]:
        assert im.avoid_hit(avoid, name), (avoid, name)
    assert not im.avoid_hit("버터", "땅콩버터")
    assert im.avoid_hit_title("새우", "새우 볶음밥")
    assert not im.avoid_hit_title("파", "양파 볶음")
    assert not im.avoid_hit_title("버터", "땅콩버터 토스트")

    inv = [_row(1, "두부", 2), _row(2, "배추", 3)]
    raw = MenuRecommendationAgentOutput(
        menus=[
            # 기본 양념이 아닌 양념(화면에서는 빠짐)에 못 먹는 재료
            _menu(
                "두부 고소한 무침",
                available_ingredients=[AvailableIngredient(name="두부")],
                pantry_seasonings=["간장", "땅콩버터"],
            ),
            # 부족 재료가 못 먹는 재료로 만든 것
            _menu(
                "배추 겉절이",
                available_ingredients=[AvailableIngredient(name="배추")],
                missing_ingredients=[_missing("새우젓")],
            ),
            # 재료 목록에는 없고 메뉴 이름에만 있음
            _menu("새우볶음밥", available_ingredients=[AvailableIngredient(name="두부")]),
            _menu("두부부침", available_ingredients=[AvailableIngredient(name="두부")]),
        ]
    )
    cands = mg.verify_candidates(raw, inv, selected_ids=[], fridge_only=False)
    out = mg.policy_filter(cands, inv, avoid=["땅콩", "새우"], fridge_only=False)
    assert [m.title for m in out["kept_menus"]] == ["두부부침"]
    assert [(r["title"], r["names"]) for r in out["round_rejections"]] == [
        ("두부 고소한 무침", ["땅콩"]),
        # Phase 256: 제목은 목록의 제목(`배추겉절이`)으로 맞춰진다(띄어쓰기만 다름)
        ("배추겉절이", ["새우"]),
        ("새우볶음밥", ["새우"]),
    ]


def test_phase193_llm_id_does_not_revive_flavoured_or_processed_items() -> None:
    for required, fridge in [
        ("우유", "딸기 우유"),
        ("소고기", "소고기 다시다"),
        ("우유", "바나나맛우유"),
        ("계란", "계란과자"),
        ("토마토", "토마토소스"),
        ("치즈", "치즈케이크"),
    ]:
        assert not im.compatible_for_llm_id(required, fridge), (required, fridge)
    for required, fridge in [("호박", "애호박"), ("우유", "서울우유 1L"), ("두부", "부침용 두부")]:
        assert im.compatible_for_llm_id(required, fridge), (required, fridge)


class _FailingSecondPass(_ScriptedSupervisor):
    def __init__(self, first: MenuRecommendationAgentOutput, error: Exception) -> None:
        super().__init__([first])
        self.error = error

    def invoke(self, payload: dict[str, Any], config: Any = None) -> dict[str, Any]:
        if self.prompts:
            self.prompts.append(payload["messages"][0]["content"])
            raise self.error
        return super().invoke(payload, config)


def test_phase193_failed_regenerate_keeps_the_menus_already_chosen() -> None:
    # 첫 차례에 쓸 만한 메뉴 하나(두부조림)가 남았고, 다시 만들기가 시간 초과로 실패한다
    sup = _FailingSecondPass(_shrimp_round(), TimeoutError("synthesis timed out"))
    final = menu_agent.build_menu_graph(sup, verify_youtube=False).invoke(_graph_input())
    assert len(sup.prompts) == 2
    assert [m.title for m in final["agent_output"].menus] == ["두부조림"]
    assert final["generations"] == 2


def test_phase193_failed_first_pass_still_fails() -> None:
    class _AlwaysFails(_ScriptedSupervisor):
        def invoke(self, payload: dict[str, Any], config: Any = None) -> dict[str, Any]:
            raise TimeoutError("no answer")

    compiled = menu_agent.build_menu_graph(_AlwaysFails([]), verify_youtube=False)
    with pytest.raises(Exception):  # noqa: B017, PT011
        compiled.invoke(_graph_input())


def test_phase195_form_words_safe_pairs_and_titles() -> None:
    # 형태만 다른 보유 재료는 LLM 품목 번호로 인정한다(냉장고 재료만 메뉴가 빠지지 않게)
    for required, fridge in [
        ("참치", "동원 참치 통조림"),
        ("참치", "참치통조림"),
        ("카레", "카레가루"),
        ("카레", "카레 분말"),
        ("옥수수", "옥수수 통조림"),
        ("생강", "생강가루"),
    ]:
        assert im.compatible_for_llm_id(required, fridge), (required, fridge)
    assert not im.compatible_for_llm_id("우유", "딸기 우유")
    assert not im.compatible_for_llm_id("토마토", "토마토소스")
    # 다른 재료(양배추·고추냉이)는 빼지 않고, 사이시옷으로 글자가 달라진 말(고춧가루)은 뺀다
    assert not im.avoid_hit("배추", "양배추")
    assert not im.avoid_hit("고추", "고추냉이")
    assert im.avoid_hit("고추", "고춧가루")
    assert im.avoid_hit("고추", "고추장")
    assert im.avoid_hit("배추", "배추김치")
    # 메뉴 이름에서 재료가 아닌 말
    assert not im.avoid_hit_title("가지", "세 가지 나물 비빔밥")
    assert im.avoid_hit_title("가지", "가지볶음")
    assert not im.avoid_hit_title("오리", "오리엔탈 샐러드")
    assert im.avoid_hit_title("오리", "오리불고기")
    assert not im.avoid_hit_title("감자", "감자탕")
    assert not im.avoid_hit_title("배추", "양배추 볶음")


def test_phase196_avoid_group_words_and_one_character_ingredients() -> None:
    hits = [
        ("유제품", "우유"), ("유제품", "크림치즈"), ("견과류", "호두"), ("갑각류", "칵테일새우"),
        ("해산물", "오징어"), ("게", "꽃게"), ("게", "게맛살"), ("굴", "굴소스"), ("깨", "참깨"),
        ("콩", "두부"), ("콩", "콩나물"), ("밀", "밀가루"), ("밀", "소면"), ("닭", "닭가슴살"),
        ("돼지고기", "베이컨"), ("달걀", "마요네즈"), ("매운 것", "고추장"),
    ]
    for avoid, name in hits:
        assert im.avoid_hit(avoid, name), (avoid, name)
    misses = [
        ("유제품", "두유"), ("유제품", "땅콩버터"), ("게", "계란"), ("굴", "동굴"),
        ("깨", "깻잎"), ("콩", "땅콩"), ("콩", "간장"), ("밀", "쌀국수"), ("해산물", "미역"),
        ("돼지고기", "햄버거"),
    ]
    for avoid, name in misses:
        assert not im.avoid_hit(avoid, name), (avoid, name)
    assert im.avoid_hit_title("닭", "닭갈비")
    assert im.avoid_hit_title("게", "꽃게탕")
    assert not im.avoid_hit_title("게", "계란말이")
    assert im.avoid_hit_title("유제품", "크림 파스타")
    assert im.avoid_terms("새우") == ("새우",)


def test_phase197_nested_groups_added_names_and_safe_pairs() -> None:
    hits = [
        ("조개류", "굴소스"), ("조개류", "생굴"), ("해산물", "굴소스"), ("해산물", "삼치"),
        ("해산물", "꽃게"), ("해물", "오징어"), ("어패류", "바지락"), ("견과류", "잣죽"),
        ("견과", "호두"), ("밀", "빵가루"), ("닭", "찜닭"), ("닭", "닭발"), ("닭고기", "닭육수"),
        ("유제품류", "치즈"), ("매운거", "고추장"), ("깨", "들기름"), ("돼지고기", "부대찌개"),
    ]
    for avoid, name in hits:
        assert im.avoid_hit(avoid, name), (avoid, name)
    misses = [
        ("유제품", "코코넛크림"), ("밀", "쌀라면"), ("갑각류", "가재미구이"),
        ("매운것", "안매운떡볶이"), ("밀", "쌀국수"), ("해산물", "미역"), ("콩", "간장"),
    ]
    for avoid, name in misses:
        assert not im.avoid_hit(avoid, name), (avoid, name)
    for avoid, title in [
        ("해산물", "대구탕"), ("해산물", "조기구이"), ("해산물", "해물파전"),
        ("해산물", "간장게장"), ("밀", "만둣국"), ("닭", "안동찜닭"), ("조개류", "굴국밥"),
    ]:
        assert im.avoid_hit_title(avoid, title), (avoid, title)
    for avoid, title in [
        ("생선", "대구막창"), ("생선", "대구식 납작만두"), ("유제품", "코코넛크림커리"),
        ("매운 것", "안매운 떡볶이"),
    ]:
        assert not im.avoid_hit_title(avoid, title), (avoid, title)


def test_phase197_avoided_staple_seasoning_survives_the_item_limit() -> None:
    # 기본 양념 12개 상한에 잘릴 자리(13번째)에 있는 못 먹는 양념도 확인한다
    seasonings = [
        "소금", "설탕", "간장", "식초", "후추", "식용유", "된장", "고추장", "고춧가루",
        "마늘", "맛술", "올리고당", "참기름",
    ]
    inv = [_row(1, "두부", 2)]
    raw = MenuRecommendationAgentOutput(
        menus=[
            _menu(
                "두부조림",
                available_ingredients=[AvailableIngredient(name="두부")],
                pantry_seasonings=seasonings,
            )
        ]
    )
    cands = mg.verify_candidates(raw, inv, selected_ids=[], fridge_only=False)
    out = mg.policy_filter(cands, inv, avoid=["깨"], fridge_only=False)
    assert out["kept_menus"] == []
    assert out["avoid_hits"] == ["깨"]


def test_phase198_more_group_members() -> None:
    for avoid, name in [
        ("해산물", "가리비"), ("해물", "꼬막"), ("해산물", "쭈꾸미"), ("해산물", "까나리액젓"),
        ("해산물", "명란젓"), ("갑각류", "대하"), ("생선", "가자미"), ("생선", "장어"),
        ("생선", "황태"), ("돼지고기", "보쌈"),
    ]:
        assert im.avoid_hit(avoid, name), (avoid, name)
    assert im.avoid_hit_title("해산물", "가리비찜")
    assert im.avoid_hit_title("돼지고기", "돼지국밥")
    assert not im.avoid_hit("해산물", "미역")
    assert not im.avoid_hit("조개류", "굴비")
