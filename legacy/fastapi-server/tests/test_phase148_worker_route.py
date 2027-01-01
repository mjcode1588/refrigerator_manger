"""Phase 148: LangGraph decision node for cost optimization (Python AI worker).

- `decide_route` rule table, `route_features` from quota statuses;
- Phase 268: 결정 모델(`AI_DECISION_MODE=model`)과 `deep` 등급(DeepAgents 총괄 에이전트)을 지웠다 —
  설정 값은 받되 무시하고(규칙 표만), 모르는 등급은 standard 로 실행한다;
- Phase 263: 가격 정보를 없앴다 — `price_lookup` 가지·가격 조사 함수가 없다(rerank → explain),
  `route` 에 `price_research`·`price_lookup` 이 없다;
- escalation: the single regenerate runs one tier higher, once;
- the shared 20-call cap and the worker response `route` object.
"""

from __future__ import annotations

from typing import Any

import pytest
from fastapi.testclient import TestClient
from langchain_core.messages import AIMessage

from app.core.config import settings
from app.schemas.menu_recommendation import (
    AvailableIngredient,
    MenuRecommendationAgentOutput,
    MissingIngredient,
    RecommendedMenu,
)
from app.services import menu_agent
from app.services import menu_graph as mg
from app.services.ai_quota import (
    BUCKET_GEMINI_FREE,
    BUCKET_OPENAI_BULK,
    TASK_DECISION,
    TASK_ROLES,
)
from app.services.gemini_client import GeminiResult
from app.worker import TOKEN_HEADER, WORKER_PATH, create_app
from tests.graph_helpers import graph_from_supervisor

# Phase 267: 이 파일의 장면(쓸 메뉴가 하나 남음)은 목록의 후보로 채우기 전의 동작을 본다
pytestmark = pytest.mark.usefixtures("no_partial_fill")

TOKEN = "worker-token-for-tests-0123456789abcdef"
HEADERS = {TOKEN_HEADER: TOKEN}


def _features(**overrides: Any) -> mg.RouteFeatures:
    base: dict[str, Any] = {
        "inventory_count": 10,
        "selected_count": 0,
        "urgent_count": 1,
        "fridge_only": False,
        "exec_bucket_state": "AVAILABLE",
        "openai_bulk_state": "AVAILABLE",
        "gemini_requests_remaining": 20,
        "gemini_searches_remaining": 20,
        "seconds_left": 150.0,
    }
    base.update(overrides)
    return mg.RouteFeatures(**base)


# ---------------------------------------------------------------------------
# Rule table
# ---------------------------------------------------------------------------


@pytest.mark.parametrize(
    ("overrides", "tier"),
    [
        # 1. 마감 임박 → lite
        ({"seconds_left": 59.0}, "lite"),
        # 2. 실행 버킷 / openai_bulk 한도 부족 → lite
        ({"exec_bucket_state": "LOW"}, "lite"),
        ({"openai_bulk_state": "EXHAUSTED"}, "lite"),
        # 3. 냉장고 재료만 · 재료 적음 → lite
        ({"fridge_only": True, "inventory_count": 5}, "lite"),
        # 4. 검색 한도 없음 · 재료 적음 → lite
        ({"gemini_searches_remaining": 0, "inventory_count": 4}, "lite"),
        # 5. 그 밖 → standard (Phase 194: 검색·시간이 넉넉해도 deep 은 고르지 않는다)
        ({}, "standard"),
        ({"seconds_left": None}, "standard"),
        ({"seconds_left": 120.0, "inventory_count": 2}, "standard"),
        ({"seconds_left": 119.0}, "standard"),
        ({"gemini_searches_remaining": 1}, "standard"),
        ({"gemini_searches_remaining": 0, "inventory_count": 6}, "standard"),
        ({"fridge_only": True, "inventory_count": 6}, "standard"),
    ],
)
def test_decide_route_rule_table(overrides: dict[str, Any], tier: str) -> None:
    route = mg.decide_route(_features(**overrides))
    assert route.tier == tier
    assert route.decided_by == "rules"
    assert route.reason and len(route.reason) <= 40
    # Phase 263: 가격 조사 여부는 정하지 않는다(그 칸이 없다)
    assert not hasattr(route, "price_research")
    state = route.as_state()
    assert "price_research" not in state and "price_lookup" not in state
    assert "price_lookup" not in mg.public_route(state)


def test_allowed_tiers() -> None:
    # 1·2번 행(마감·한도)은 lite 만 허용한다(다시 만들 때도 올리지 않는다)
    assert mg.decide_route(_features(seconds_left=10.0)).allowed == ("lite",)
    assert mg.decide_route(_features(exec_bucket_state="EXHAUSTED")).allowed == ("lite",)
    assert mg.decide_route(_features()).allowed == ("lite", "standard")
    assert mg.decide_route(_features(gemini_searches_remaining=1)).allowed == ("lite", "standard")
    # Phase 268: 결정 모델이 없다 — 애매함 표시(`borderline`)도 없다
    assert not hasattr(mg.decide_route(_features(inventory_count=4)), "borderline")


def test_route_features_from_statuses() -> None:
    state: dict[str, Any] = {
        "request_context": {"fridge_only": False},
        "inventory": [
            {"id": 1, "name": "두부", "days_until_expiry": 1},
            {"id": 2, "name": "양파", "days_until_expiry": 9},
        ],
        "selected_inventory": [{"id": 1}],
    }
    statuses = {
        BUCKET_OPENAI_BULK: {"status": "LOW"},
        "openai_premium": {"status": "AVAILABLE"},
        BUCKET_GEMINI_FREE: {"status": "AVAILABLE", "requests_remaining": 7,
                             "searches_remaining": 3},
    }
    f = mg.route_features(state, statuses=statuses, exec_bucket="openai_premium",
                          seconds_left=80.0)
    assert (f.inventory_count, f.selected_count, f.urgent_count) == (2, 1, 1)
    assert not f.fridge_only and not hasattr(f, "needs_price")
    assert (f.exec_bucket_state, f.openai_bulk_state) == ("AVAILABLE", "LOW")
    assert (f.gemini_requests_remaining, f.gemini_searches_remaining) == (7, 3)
    exhausted = {**statuses, BUCKET_GEMINI_FREE: {"status": "EXHAUSTED",
                                                  "searches_remaining": 3}}
    f2 = mg.route_features(state, statuses=exhausted, exec_bucket=BUCKET_OPENAI_BULK,
                           seconds_left=None)
    assert f2.gemini_searches_remaining == 0 and f2.exec_bucket_state == "LOW"


# ---------------------------------------------------------------------------
# Phase 268: 결정 모델·deep 등급은 없다
# ---------------------------------------------------------------------------


def test_decision_model_and_deep_tier_are_gone() -> None:
    for name in (
        "decide_route_with_model",
        "decision_prompt",
        "parse_decision_answer",
        "RouteSettings",
        "TIER_DEEP",
        "DECIDED_BY_MODEL",
    ):
        assert not hasattr(mg, name), name
    for name in (
        "ask_decision_model",
        "build_menu_supervisor",
        "build_grounded_search_tool",
        "build_usage_callback",
        "_LazySupervisor",
        "_run_fast_structured_pipeline",
    ):
        assert not hasattr(menu_agent, name), name
    assert mg.DECISION_MODES == ("rules",)
    assert mg.next_tier("lite") == "standard"
    # Phase 194: standard 가 가장 높은 등급이다
    assert mg.next_tier("standard") == "standard"
    assert mg.next_tier("deep") == "standard"
    assert mg.TIER_ORDER == ("lite", "standard")
    # 모르는 등급(지운 deep 등)·경로 없음은 standard 로 실행한다
    assert mg.run_tier({"tier": "deep"}) == "standard"
    assert mg.run_tier(None) == "standard" and mg.run_tier({"tier": "lite"}) == "lite"
    # 사용량 역할 이름은 남는다(옛 기록·Rust 쪽 검사)
    assert TASK_DECISION == "DECISION" and TASK_DECISION in TASK_ROLES


# ---------------------------------------------------------------------------
# Phase 263: 가격 조사 도우미(`missing_price_names`·`apply_price_results`·`daiso_price_options`·
# `parse_grounded_prices`·`lookup_missing_prices`)를 지웠다 — 그 테스트도 없앴다
# ---------------------------------------------------------------------------


def _menu(title: str, **kw: Any) -> RecommendedMenu:
    return RecommendedMenu(title=title, summary="요약", **kw)


# ---------------------------------------------------------------------------
# Compiled graph with fakes (no LLM)
# ---------------------------------------------------------------------------


def _row(i: int, name: str, days: int) -> dict[str, Any]:
    return {"id": i, "name": name, "category": "FRESH", "quantity": 1.0, "unit": "개",
            "days_until_expiry": days}


def _state(**ctx: Any) -> dict[str, Any]:
    return {
        "inventory": [_row(1, "두부", 2), _row(2, "양파", 9), _row(3, "애호박", 4)],
        "request_context": {"servings": 2, "prioritize_expiring": True, **ctx},
        "resolved_region": "서울",
        "preferred_marts": "",
        "notices": [],
        "route": None,
        "agent_output": None,
    }


def _out(*menus: RecommendedMenu) -> MenuRecommendationAgentOutput:
    return MenuRecommendationAgentOutput(menus=list(menus))


def _tofu(missing: list[str] | None = None) -> RecommendedMenu:
    return _menu(
        "두부조림",
        available_ingredients=[AvailableIngredient(name="두부")],
        missing_ingredients=[MissingIngredient(name=n) for n in (missing or [])],
    )


def _onion() -> RecommendedMenu:
    return _menu("양파볶음", available_ingredients=[AvailableIngredient(name="양파")])


class _Rec:
    def __init__(self, outputs: list[MenuRecommendationAgentOutput]) -> None:
        self.outputs = outputs
        self.tiers: list[str] = []
        self.prompts: list[str] = []

    def _next(self) -> MenuRecommendationAgentOutput:
        index = min(len(self.tiers) - 1, len(self.outputs) - 1)
        return self.outputs[index]

    def generate(self, tier: str, build_prompt: Any) -> MenuRecommendationAgentOutput:
        self.tiers.append(tier)
        self.prompts.append(build_prompt(tier != "lite"))
        return self._next()


def _compile(rec: _Rec, route: mg.Route, **kw: Any) -> Any:
    return graph_from_supervisor(
        verify_youtube=False,
        decide=lambda _s: route.as_state(),
        generate_for_tier=rec.generate,
        **kw,
    )


def test_graph_compiles_with_route_node_and_without_a_price_node() -> None:
    rec = _Rec([_out(_tofu(), _onion())])
    compiled = _compile(rec, mg.Route("lite", "간단"))
    nodes = set(compiled.get_graph().nodes.keys())
    assert set(mg.GRAPH_NODES) <= nodes
    assert "route_decision" in nodes
    # Phase 263: 가격 조사 노드가 없다(rerank → explain)
    assert "price_lookup" not in nodes and "price_lookup" not in mg.GRAPH_NODES
    final = compiled.invoke(_state())
    assert rec.tiers == ["lite"]
    # lite: 웹 검색 없는 규칙. 할 일 문장·시스템 프롬프트에 가격 이야기가 없다
    assert any(
        task in rec.prompts[0]
        for task in (
            menu_agent.CANDIDATE_TASK_SENTENCE,
            menu_agent.CANDIDATE_TASK_SENTENCE_STRICT,  # Phase 267: 후보만 고르게 하는 요청
            menu_agent.TASK_SENTENCE_DEFAULT,
        )
    )
    for text in (rec.prompts[0], menu_agent.tier_system_prompt(False),
                 menu_agent.tier_system_prompt(True)):
        for gone in ("가격", "시세", "nearby_mart_options", "online_shopping_options",
                     "estimated_missing_cost"):
            assert gone not in text, gone
    assert "web_search" not in rec.prompts[0]
    assert "price_lookup" not in final["route"]
    assert "price_stats" not in final


@pytest.mark.parametrize("ctx", [{}, {"fridge_only": True}])
def test_missing_ingredients_never_trigger_a_price_step(ctx: dict[str, Any]) -> None:
    """Phase 263: 최종 메뉴에 부족 재료가 있어도 가격 조사 단계가 없다(가격 칸은 비어 있다)."""
    rec = _Rec([_out(_tofu(["대파", "간장"]), _onion(), _menu("국", missing_ingredients=[
        MissingIngredient(name="대파")]))])
    compiled = _compile(rec, mg.Route("standard", "검색"))
    with pytest.raises(TypeError):
        # 가격 조사 콜러블을 받는 인자가 없다
        graph_from_supervisor(
            generate_for_tier=rec.generate, price_lookup=lambda names: ({}, "done")
        )
    final = compiled.invoke(_state(**ctx))
    assert rec.tiers and "price_lookup" not in final["route"]
    for menu in final["agent_output"].menus:
        assert menu.estimated_missing_cost_nearby_krw is None
        assert menu.estimated_missing_cost_online_krw is None
        for miss in menu.missing_ingredients:
            assert miss.nearby_mart_options == [] and miss.online_shopping_options == []
    ran = [n["node"] for n in final["trace"]["nodes"]]
    # Phase 268: 마지막 노드는 링크 찾기(attach_links)
    assert "price_lookup" not in ran and ran[-3:] == ["rerank", "explain", "attach_links"]
    assert "price_lookup" not in final["trace"]


def test_escalation_runs_once_one_tier_higher() -> None:
    # lite 가 메뉴 1개(뺀 메뉴 없음)만 → standard 로 한 번 더, 그 뒤에는 끝
    # Phase 152: 등급 올리기는 허용 등급(allowed) 안에서만 → 세 등급 모두 허용한 경로로 확인
    rec = _Rec([_out(_tofu()), _out(_onion())])
    final = _compile(rec, mg.Route("lite", "간단", allowed=mg.TIER_ORDER)).invoke(_state())
    assert rec.tiers == ["lite", "standard"]
    assert final["route"]["tier"] == "standard"
    assert final["route"]["escalated_from"] == "lite"
    assert {m.title for m in final["agent_output"].menus} == {"두부조림", "양파볶음"}
    assert mg.public_route(final["route"])["escalated_from"] == "lite"

    # 두 번째도 1개 → 더 올리지 않는다(1회 상한)
    rec2 = _Rec([_out(_tofu())])
    final2 = _compile(rec2, mg.Route("standard", "검색", allowed=mg.TIER_ORDER)).invoke(
        _state()
    )
    # Phase 194: standard 위로는 올리지 않는다(뺀 메뉴가 없으면 다시 만들지도 않음)
    assert rec2.tiers == ["standard"]
    assert final2["generations"] == 1


def test_escalation_respects_deadline_and_unknown_tier_runs_as_standard() -> None:
    rec = _Rec([_out(_tofu())])
    final = _compile(
        rec, mg.Route("lite", "간단", allowed=mg.TIER_ORDER), can_escalate=lambda _t: False
    ).invoke(_state())
    # 올릴 수 없고 뺀 메뉴도 없으면 Phase 146 규칙대로 재생성하지 않는다
    assert rec.tiers == ["lite"]
    assert "escalated_from" not in final["route"]

    # Phase 268: 지운 등급(deep)이 경로에 실려 오면 standard 로 생성한다(올리지 않는다)
    rec2 = _Rec([_out(_tofu())])
    final2 = _compile(rec2, mg.Route("deep", "깊게")).invoke(_state())
    assert rec2.tiers == ["standard"]
    assert "escalated_from" not in final2["route"]

    shrimp = _menu("새우전", available_ingredients=[AvailableIngredient(name="새우")])
    rec3 = _Rec([_out(shrimp, _tofu()), _out(_onion())])
    state = {**_state(), "avoid_ingredients": ["새우"]}
    final3 = _compile(rec3, mg.Route("deep", "깊게")).invoke(state)
    assert rec3.tiers == ["standard", "standard"]  # 뺀 메뉴가 있어 재생성, 등급은 그대로
    assert "escalated_from" not in final3["route"]


# ---------------------------------------------------------------------------
# Worker end-to-end (fake LLM seams)
# ---------------------------------------------------------------------------


def _inventory(n: int) -> list[dict[str, Any]]:
    names = ["두부", "양파", "애호박", "감자", "당근", "버섯", "계란", "대파", "배추", "무"]
    return [
        {"id": i + 1, "name": names[i], "category": "FRESH", "quantity": 2.0, "unit": "개",
         "days_until_expiry": 2 + i, "memo": None}
        for i in range(n)
    ]


def _body(n: int = 2, **extra: Any) -> dict[str, Any]:
    body: dict[str, Any] = {
        "inventory": _inventory(n),
        "request": {"servings": 2},
        "resolved_region": "서울 마포구",
        "bucket": "openai_bulk",
        "strict": True,
        "usage_totals": {},
    }
    body.update(extra)
    return body


class _FakeGemini:
    script: list[Any] = []
    calls: list[dict[str, Any]] = []

    def __init__(self, *_a: Any, **kwargs: Any) -> None:
        self.kwargs = kwargs

    def generate(self, prompt: str, *, on_usage: Any = None, **kw: Any) -> GeminiResult:
        _FakeGemini.calls.append({"prompt": prompt, **kw, **self.kwargs})
        item = _FakeGemini.script.pop(0) if _FakeGemini.script else "{}"
        if isinstance(item, Exception):
            raise item
        result = GeminiResult(
            text=item, model_name=self.kwargs.get("model") or "gemini-3.8-flash",
            input_tokens=40, output_tokens=5, total_tokens=45,
            search_calls=1 if kw.get("use_search") else 0, has_usage=True,
        )
        if on_usage is not None:
            on_usage(result)
        return result


@pytest.fixture()
def env(monkeypatch: pytest.MonkeyPatch) -> dict[str, Any]:
    monkeypatch.setattr(settings, "app_env", "local")
    monkeypatch.setattr(settings, "py_ai_worker_token", TOKEN)
    monkeypatch.setattr(settings, "openai_api_key", "sk-test-dummy")
    monkeypatch.setattr(settings, "gemini_api_key", "")
    monkeypatch.setattr(settings, "ai_strict_free_tier_guard", True)
    monkeypatch.setattr(settings, "ai_decision_mode", "rules")
    captured: dict[str, Any] = {"outputs": [_out(_tofu(["대파"]), _onion())], "synth": []}

    def fake_structured(model_name: str, system: str, user: str, *, on_message: Any = None,
                        **limits: Any) -> MenuRecommendationAgentOutput:
        captured["synth"].append({"model": model_name, "system": system, "user": user, **limits})
        if on_message is not None:
            on_message(AIMessage(content="{}", usage_metadata={
                "input_tokens": 900, "output_tokens": 100, "total_tokens": 1000}))
        index = min(len(captured["synth"]) - 1, len(captured["outputs"]) - 1)
        return captured["outputs"][index]

    monkeypatch.setattr(menu_agent, "_invoke_structured_model", fake_structured)
    from app.services import menu_links

    menu_links.LINK_CACHE.clear()
    monkeypatch.setattr(menu_agent, "GeminiClient", _FakeGemini)
    _FakeGemini.script = []
    _FakeGemini.calls = []
    return captured


def _post(body: dict[str, Any]) -> Any:
    with TestClient(create_app()) as client:
        return client.post(WORKER_PATH, json=body, headers=HEADERS)


def _roles(body: dict[str, Any]) -> list[tuple[str, str]]:
    return [(u["provider"], u["task_role"]) for u in body["usage"]]


def test_worker_lite_route_single_synthesis_with_search_links(env: dict[str, Any]) -> None:
    res = _post(_body(2))  # Gemini 미설정 → 검색 0회 · 재고 2개 → lite
    assert res.status_code == 200, res.text
    body = res.json()
    assert body["route"] == {
        "tier": "lite",
        "reason": "검색 한도가 없고 재료가 적어 간단히 생성",
        "decided_by": "rules",
    }  # Phase 263: `price_lookup` 칸이 없다
    assert _roles(body) == [(BUCKET_OPENAI_BULK, "SYNTHESIS")]
    (call,) = env["synth"]
    assert call["max_retries"] == 0 and call["timeout"] <= settings.ai_menu_timeout_seconds
    # Phase 263: 시스템·사용자 프롬프트에 가격 이야기가 없다
    for text in (call["system"], call["user"]):
        for gone in ("가격", "시세", "nearby_mart_options", "online_shopping_options", "비용"):
            assert gone not in text, gone
    menus = body["output"]["menus"]
    tofu = next(m for m in menus if m["title"] == "두부조림")
    # 결정론적 검색 링크는 레시피뿐이다(장보기 검색 링크·가격 후보는 없다)
    assert tofu["recipe_url"].startswith("https://www.10000recipe.com/")
    assert [m["name"] for m in tofu["missing_ingredients"]] == ["대파"]
    assert tofu["missing_ingredients"][0]["online_shopping_options"] == []
    assert tofu["missing_ingredients"][0]["nearby_mart_options"] == []
    assert tofu["estimated_missing_cost_online_krw"] is None
    assert "search.shopping.naver.com" not in res.text


def test_worker_short_deadline_is_lite(env: dict[str, Any]) -> None:
    res = _post(_body(8, deadline_seconds=40))
    assert res.status_code == 200, res.text
    route = res.json()["route"]
    assert route["tier"] == "lite" and "price_lookup" not in route


def test_worker_unknown_pinned_tier_runs_as_standard_without_price_lookup(
    env: dict[str, Any], monkeypatch: pytest.MonkeyPatch
) -> None:
    """Phase 268: 지운 등급(deep)이 경로에 실려 와도 합성 한 번(standard)으로 실행한다. 부족 재료의
    가격은 조사하지 않는다(Phase 263)."""
    assert not hasattr(menu_agent, "DaisoMcpClient")
    env["outputs"] = [_out(_tofu(["레몬", "고수"]), _onion())]
    monkeypatch.setattr(
        mg,
        "decide_route",
        lambda *_a, **_k: mg.Route("deep", "테스트 고정", allowed=("deep",)),
    )
    res = _post(_body(9))
    assert res.status_code == 200, res.text
    body = res.json()
    assert body["route"] == {"tier": "deep", "reason": "테스트 고정", "decided_by": "rules"}
    assert _FakeGemini.calls == []
    assert _roles(body) == [(BUCKET_OPENAI_BULK, "SYNTHESIS")]
    tofu = next(m for m in body["output"]["menus"] if m["title"] == "두부조림")
    assert [m["name"] for m in tofu["missing_ingredients"]] == ["레몬", "고수"]
    for miss in tofu["missing_ingredients"]:
        assert miss["nearby_mart_options"] == [] and miss["online_shopping_options"] == []
    assert tofu["estimated_missing_cost_nearby_krw"] is None
    assert tofu["estimated_missing_cost_online_krw"] is None


def test_worker_standard_route_synthesis_then_link_search(
    env: dict[str, Any], monkeypatch: pytest.MonkeyPatch
) -> None:
    """Phase 268: 후보가 보이는 요청의 standard 등급 — 합성을 먼저 하고(프롬프트에 웹검색 글이
    없다), 고른 메뉴 제목으로 검색을 한 번 해 링크를 붙인다."""
    from app.services import menu_links

    monkeypatch.setattr(settings, "gemini_api_key", "gm-test")
    env["outputs"] = [_out(_tofu(), _onion())]
    _FakeGemini.script = [
        "두부조림 | https://www.10000recipe.com/recipe/1\n"
        "양파볶음 | https://evil.example.com/x | https://www.youtube.com/watch?v=abcdefghijk"
    ]
    res = _post(_body(8))
    assert res.status_code == 200, res.text
    body = res.json()
    assert body["route"]["tier"] == "standard"
    assert _roles(body) == [(BUCKET_OPENAI_BULK, "SYNTHESIS"),
                            (BUCKET_GEMINI_FREE, "RECIPE_RESEARCH")]
    user = env["synth"][0]["user"]
    assert "<<<웹검색 참고 시작>>>" not in user and "웹검색 참고(" not in user
    assert user.endswith(f"- {menu_agent.DATA_ONLY_GUARD}")
    (call,) = _FakeGemini.calls
    titles = [m["title"] for m in body["output"]["menus"]]
    assert call["prompt"] == menu_links.picked_links_prompt(titles)
    assert call["use_search"] is True
    by_title = {m["title"]: m for m in body["output"]["menus"]}
    assert by_title["두부조림"]["recipe_url"] == "https://www.10000recipe.com/recipe/1"
    assert by_title["두부조림"]["recipe_source"] == "만개의레시피"
    # 모르는 호스트의 주소는 붙이지 않는다(검색 페이지 링크 그대로), 유튜브 주소는 영상 칸으로
    assert by_title["양파볶음"]["recipe_url"].startswith(
        "https://www.10000recipe.com/recipe/list.html?q="
    )
    assert by_title["양파볶음"]["youtube_url"] == "https://www.youtube.com/watch?v=abcdefghijk"
    assert body["trace"]["links"] == {
        "searched": 2, "cached": 0, "attached": 1, "skipped_quota": 0,
    }
    ran = [n["node"] for n in body["trace"]["nodes"]]
    assert ran[-2:] == ["explain", "attach_links"]


def test_worker_escalates_lite_to_standard_once(env: dict[str, Any]) -> None:
    env["outputs"] = [_out(_tofu()), _out(_onion())]
    res = _post(_body(2))
    assert res.status_code == 200, res.text
    body = res.json()
    assert body["route"]["tier"] == "standard"
    assert body["route"]["escalated_from"] == "lite"
    assert _roles(body) == [(BUCKET_OPENAI_BULK, "SYNTHESIS")] * 2
    assert len(body["output"]["menus"]) == 2


def test_worker_call_cap_blocks_escalation(
    env: dict[str, Any], monkeypatch: pytest.MonkeyPatch
) -> None:
    monkeypatch.setattr(menu_agent, "MAX_LLM_CALLS_PER_RUN", 1)
    env["outputs"] = [_out(_tofu()), _out(_onion())]
    res = _post(_body(2))
    assert res.status_code == 200, res.text
    body = res.json()
    assert len(env["synth"]) == 1
    assert "escalated_from" not in body["route"]
    assert [m["title"] for m in body["output"]["menus"]] == ["두부조림"]

    monkeypatch.setattr(menu_agent, "MAX_LLM_CALLS_PER_RUN", 0)
    res = _post(_body(2))
    assert res.status_code == 502
    assert res.json()["error"]["code"] == "AI_RECURSION_LIMIT"


def test_worker_ignores_the_decision_model_setting(
    env: dict[str, Any], monkeypatch: pytest.MonkeyPatch, caplog: pytest.LogCaptureFixture
) -> None:
    """Phase 268: `AI_DECISION_MODE=model` 은 받되 무시한다 — 결정 모델을 부르지 않고 규칙 표로
    정한다. 워커를 시작할 때 한 번 알린다."""
    import logging

    monkeypatch.setattr(settings, "ai_decision_mode", "model")
    monkeypatch.setattr(settings, "gemini_api_key", "gm-test")
    env["outputs"] = [_out(_tofu(), _onion())]
    _FakeGemini.script = ['{"tier": "lite"}']
    with caplog.at_level(logging.WARNING, logger="app.worker"):
        res = _post(_body(5))  # 재고 5개 — 예전에는 결정 모델에 묻던 애매한 요청
    assert res.status_code == 200, res.text
    body = res.json()
    assert (body["route"]["tier"], body["route"]["decided_by"]) == ("standard", "rules")
    assert "DECISION" not in [u["task_role"] for u in body["usage"]]
    # Gemini 호출은 고른 뒤 링크 검색 한 번뿐이다(결정 모델 호출이 아니다)
    assert [c.get("use_search") for c in _FakeGemini.calls] == [True]
    warned = [r.getMessage() for r in caplog.records if "AI_DECISION_MODE" in r.getMessage()]
    assert len(warned) == 1 and "ignored" in warned[0]


def test_phase193_search_links_fit_the_url_limit() -> None:
    # Phase 263: 가격 글 읽기(`_price_value`)·다이소 결과 읽기·가격 조사 함수와 그 테스트
    # (Phase 193·195·197·198)를 지웠다. 남은 것은 레시피 검색 링크의 길이 상한이다.
    assert len(menu_agent._recipe_search_link("가" * 200)) <= 500
    for name in ("_price_value", "_pick_price_text", "_shopping_search_link"):
        assert not hasattr(menu_agent, name), name
