"""Phase 148: LangGraph decision node for cost optimization (Python AI worker).

- `decide_route` rule table, `route_features` from quota statuses;
- optional decision model (`AI_DECISION_MODE=model`): borderline only, any failure / invalid
  answer / timeout → rule route, usage recorded as task_role `DECISION`;
- deferred `price_lookup` branch (taken / skipped), `apply_price_results` totals;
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
    PriceOption,
    RecommendedMenu,
)
from app.services import menu_agent
from app.services import menu_graph as mg
from app.services.ai_quota import (
    BUCKET_GEMINI_FREE,
    BUCKET_OPENAI_BULK,
    TASK_DECISION,
    TASK_ROLES,
    AiUsageContext,
    MemoryUsageStore,
)
from app.services.gemini_client import GeminiError, GeminiResult
from app.worker import TOKEN_HEADER, WORKER_PATH, create_app

TOKEN = "worker-token-for-tests-0123456789abcdef"
HEADERS = {TOKEN_HEADER: TOKEN}


def _features(**overrides: Any) -> mg.RouteFeatures:
    base: dict[str, Any] = {
        "inventory_count": 10,
        "selected_count": 0,
        "urgent_count": 1,
        "fridge_only": False,
        "needs_price": True,
        "exec_bucket_state": "AVAILABLE",
        "openai_bulk_state": "AVAILABLE",
        "gemini_requests_remaining": 20,
        "gemini_searches_remaining": 20,
        "seconds_left": 150.0,
    }
    base.update(overrides)
    if base["fridge_only"]:
        base["needs_price"] = False
    return mg.RouteFeatures(**base)


# ---------------------------------------------------------------------------
# Rule table
# ---------------------------------------------------------------------------


@pytest.mark.parametrize(
    ("overrides", "tier", "price_research"),
    [
        # 1. 마감 임박 → lite, 가격 조사 없음
        ({"seconds_left": 59.0}, "lite", False),
        # 2. 실행 버킷 / openai_bulk 한도 부족 → lite
        ({"exec_bucket_state": "LOW"}, "lite", True),
        ({"openai_bulk_state": "EXHAUSTED"}, "lite", True),
        # 3. 냉장고 재료만 · 재료 적음 → lite
        ({"fridge_only": True, "inventory_count": 5}, "lite", False),
        # 4. 검색 한도 없음 · 재료 적음 → lite
        ({"gemini_searches_remaining": 0, "inventory_count": 4}, "lite", True),
        # 5. 그 밖 → standard (Phase 194: 가격 비교·검색·시간이 넉넉해도 deep 은 고르지 않는다)
        ({}, "standard", True),
        ({"seconds_left": None}, "standard", True),
        ({"seconds_left": 120.0, "inventory_count": 2}, "standard", True),
        ({"seconds_left": 119.0}, "standard", True),
        ({"gemini_searches_remaining": 1}, "standard", True),
        ({"gemini_searches_remaining": 0, "inventory_count": 6}, "standard", True),
        ({"fridge_only": True, "inventory_count": 6}, "standard", False),
    ],
)
def test_decide_route_rule_table(
    overrides: dict[str, Any], tier: str, price_research: bool
) -> None:
    route = mg.decide_route(_features(**overrides), mg.RouteSettings())
    assert route.tier == tier
    assert route.decided_by == "rules"
    assert route.price_research is price_research
    assert route.reason and len(route.reason) <= 40


def test_borderline_and_allowed_tiers() -> None:
    # 1·2번 행(마감·한도)은 강제 — 결정 모델을 묻지 않는다
    assert mg.decide_route(_features(seconds_left=10.0)).allowed == ("lite",)
    assert not mg.decide_route(_features(exec_bucket_state="EXHAUSTED")).borderline
    # 재고 3~7개만 애매함
    assert [mg.decide_route(_features(inventory_count=n)).borderline for n in (2, 3, 7, 8)] == [
        False, True, True, False
    ]
    assert mg.decide_route(_features()).allowed == ("lite", "standard")
    assert mg.decide_route(_features(gemini_searches_remaining=1)).allowed == ("lite", "standard")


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
    assert f.needs_price and not f.fridge_only
    assert (f.exec_bucket_state, f.openai_bulk_state) == ("AVAILABLE", "LOW")
    assert (f.gemini_requests_remaining, f.gemini_searches_remaining) == (7, 3)
    exhausted = {**statuses, BUCKET_GEMINI_FREE: {"status": "EXHAUSTED",
                                                  "searches_remaining": 3}}
    f2 = mg.route_features(state, statuses=exhausted, exec_bucket=BUCKET_OPENAI_BULK,
                           seconds_left=None)
    assert f2.gemini_searches_remaining == 0 and f2.exec_bucket_state == "LOW"


# ---------------------------------------------------------------------------
# Decision model (pure)
# ---------------------------------------------------------------------------


def test_decision_model_only_when_borderline_and_falls_back() -> None:
    model = mg.RouteSettings(decision_mode="model")
    asked: list[tuple[str, ...]] = []

    def ask(_f: mg.RouteFeatures, allowed: tuple[str, ...]) -> str | None:
        asked.append(allowed)
        return "lite"

    # 애매하지 않음(재고 10개) → 묻지 않음
    assert mg.decide_route_with_model(_features(), model, ask).decided_by == "rules"
    # rules 모드 → 묻지 않음
    assert mg.decide_route_with_model(_features(inventory_count=4), mg.RouteSettings(), ask)\
        .decided_by == "rules"
    assert asked == []
    chosen = mg.decide_route_with_model(_features(inventory_count=4), model, ask)
    assert (chosen.tier, chosen.decided_by, chosen.price_research) == ("lite", "model", True)
    assert asked == [("lite", "standard")]

    def invalid(_f: mg.RouteFeatures, _a: tuple[str, ...]) -> str | None:
        return "ultra"

    def boom(_f: mg.RouteFeatures, _a: tuple[str, ...]) -> str | None:
        raise TimeoutError("decision timed out")

    for bad in (invalid, boom, lambda _f, _a: None):
        route = mg.decide_route_with_model(_features(inventory_count=4), model, bad)
        assert (route.tier, route.decided_by) == ("standard", "rules")
        assert "결정 모델 실패" in route.reason
    # deep 이 허용되지 않으면 모델이 deep 을 골라도 규칙 결과
    no_deep = mg.decide_route_with_model(
        _features(inventory_count=4, gemini_searches_remaining=1), model, lambda _f, _a: "deep"
    )
    assert (no_deep.tier, no_deep.decided_by) == ("standard", "rules")


def test_decision_prompt_is_small_and_answer_parsing() -> None:
    prompt = mg.decision_prompt(_features(), ("lite", "standard"))
    assert len(prompt) <= mg.DECISION_PROMPT_MAX_CHARS
    assert '"allowed": ["lite", "standard"]' in prompt
    allowed = ("lite", "standard")
    assert mg.parse_decision_answer('{"tier": "standard"}', allowed) == "standard"
    assert mg.parse_decision_answer('답: {"tier":"LITE"} 입니다', allowed) == "lite"
    assert mg.parse_decision_answer('{"tier": "deep"}', allowed) is None
    assert mg.parse_decision_answer("lite", allowed) is None
    assert mg.parse_decision_answer("", allowed) is None
    assert mg.next_tier("lite") == "standard"
    # Phase 194: standard 가 가장 높은 등급이다
    assert mg.next_tier("standard") == "standard"
    assert mg.next_tier("deep") == "standard"
    assert mg.TIER_ORDER == ("lite", "standard")
    assert TASK_DECISION == "DECISION" and TASK_DECISION in TASK_ROLES


# ---------------------------------------------------------------------------
# price_lookup helpers
# ---------------------------------------------------------------------------


def _opt(channel: str, price: int | None, store: str = "가게") -> PriceOption:
    return PriceOption(
        channel=channel,  # type: ignore[arg-type]
        store_name=store,
        product_name="x",
        price_krw=price,
        price_display="가격",
    )


def _menu(title: str, **kw: Any) -> RecommendedMenu:
    return RecommendedMenu(title=title, summary="요약", **kw)


def test_missing_price_names_dedupes_caps_and_skips_priced() -> None:
    menus = [
        _menu("a", missing_ingredients=[
            MissingIngredient(name="대파"),
            MissingIngredient(name="두부", online_shopping_options=[_opt("ONLINE_SHOPPING", 1500)]),
        ]),
        _menu("b", missing_ingredients=[MissingIngredient(name=" 대 파 "),
                                        MissingIngredient(name="양파")]),
    ]
    assert mg.missing_price_names(menus) == ["대파", "양파"]
    many = [_menu("c", missing_ingredients=[MissingIngredient(name=f"재료{i}") for i in range(12)])]
    assert len(mg.missing_price_names(many)) == mg.PRICE_LOOKUP_MAX_ITEMS == 8


def test_apply_price_results_fills_empty_lists_and_recomputes_totals() -> None:
    menu = _menu(
        "찌개",
        missing_ingredients=[MissingIngredient(name="대파"), MissingIngredient(name="두부")],
        estimated_missing_cost_nearby_krw=None,
        estimated_missing_cost_online_krw=9999,
    )
    results = {
        "대파": [_opt("CONVENIENCE_STORE", 2000), _opt("NEARBY_MART", 1800)],
        "두부": [_opt("ONLINE_SHOPPING", 1200, "쿠팡")],
    }
    (out,) = mg.apply_price_results([menu], results)
    assert [o.price_krw for o in out.missing_ingredients[0].nearby_mart_options] == [2000, 1800]
    assert out.missing_ingredients[1].online_shopping_options[0].store_name == "쿠팡"
    assert out.estimated_missing_cost_nearby_krw == 1800
    assert out.estimated_missing_cost_online_krw == 1200
    assert mg.apply_price_results([menu], {}) == [menu]


def test_daiso_and_grounded_price_parsers() -> None:
    daiso = {
        "ok": True,
        "fallback": False,
        "data": {"content": [{"type": "text", "text": (
            '{"products": [{"name": "국산 대파 1단", "price": "2,900"},'
            ' {"name": "대파라면", "price": 1500}, {"name": "양파", "price": 990}]}'
        )}]},
    }
    opts = menu_agent.daiso_price_options("대파", daiso)
    # Phase 193: 이름에 글자만 들어 있는 다른 상품(`대파라면`)은 붙이지 않는다
    assert [(o.channel, o.price_krw) for o in opts] == [("CONVENIENCE_STORE", 2900)]
    assert menu_agent.daiso_price_options("대파", {"fallback": True, "data": []}) == []

    text = (
        "대파 | 이마트 | 2,480원 | https://emart.example/p/1\n"
        "- 두부 | 쿠팡 | 1,290원 | javascript:alert(1)\n"
        "설명 줄\n"
        "양파 | 컬리 | 가격 모름 | -\n"
        "출처 URL: https://x.example"
    )
    parsed = menu_agent.parse_grounded_prices(text, ["대파", "두부", "양파"])
    assert set(parsed) == {"대파", "두부"}
    assert parsed["대파"][0].channel == "NEARBY_MART"
    assert parsed["대파"][0].url == "https://emart.example/p/1"
    online = parsed["두부"][0]
    assert online.channel == "ONLINE_SHOPPING" and online.price_krw == 1290
    assert online.url is not None and online.url.startswith("https://search.shopping.naver.com/")


def test_lookup_without_sources_is_skipped(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(settings, "daiso_mcp_enabled", False)
    monkeypatch.setattr(settings, "gemini_api_key", "")
    calls: list[int] = []
    results, status = menu_agent.lookup_missing_prices(
        AiUsageContext(store=MemoryUsageStore()), ["대파"], "서울", lambda: calls.append(1)
    )
    assert (results, status, calls) == ({}, "skipped", [])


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
        self.lookups: list[list[str]] = []

    def supervisor(self) -> Any:
        rec = self

        class _Sup:
            def invoke(self, payload: dict[str, Any], config: Any = None) -> dict[str, Any]:
                rec.tiers.append("deep")
                rec.prompts.append(payload["messages"][0]["content"])
                return {"structured_response": rec._next()}

        return _Sup()

    def _next(self) -> MenuRecommendationAgentOutput:
        index = min(len(self.tiers) - 1, len(self.outputs) - 1)
        return self.outputs[index]

    def generate(self, tier: str, build_prompt: Any) -> MenuRecommendationAgentOutput:
        self.tiers.append(tier)
        self.prompts.append(build_prompt(tier != "lite"))
        return self._next()

    def lookup(self, names: list[str]) -> tuple[dict[str, list[PriceOption]], str]:
        self.lookups.append(names)
        return {mg.price_key(n): [_opt("ONLINE_SHOPPING", 1000 + i)] for i, n in
                enumerate(names)}, "done"


def _compile(rec: _Rec, route: mg.Route, **kw: Any) -> Any:
    return menu_agent.build_menu_graph(
        rec.supervisor(),
        verify_youtube=False,
        decide=lambda _s: route.as_state(),
        generate_for_tier=rec.generate,
        price_lookup=rec.lookup,
        **kw,
    )


def test_graph_compiles_with_route_and_price_nodes() -> None:
    rec = _Rec([_out(_tofu(), _onion())])
    compiled = _compile(rec, mg.Route("lite", "간단", price_research=True))
    nodes = set(compiled.get_graph().nodes.keys())
    assert set(mg.GRAPH_NODES) <= nodes
    assert {"route_decision", "price_lookup"} <= nodes
    final = compiled.invoke(_state())
    assert rec.tiers == ["lite"]
    # lite: 웹 검색 없는 규칙, 가격은 비워 두라는 문구
    # Phase 256: 실제 요리 후보가 있으면 할 일 문장은 "후보에서 고른다"이고, 가격을 비워 두라는 말은
    # 시스템 프롬프트(규칙 2)에만 있다. 후보가 없으면 전과 같이 할 일 문장에도 있다.
    assert (menu_agent.CANDIDATE_TASK_SENTENCE in rec.prompts[0]) or (
        "가격은 메뉴를 고른 뒤 따로 조사합니다" in rec.prompts[0]
    )
    assert "가격은 따로 조사합니다" in menu_agent.tier_system_prompt(False)
    assert "web_search" not in rec.prompts[0]
    assert final["route"]["price_lookup"] == "none"  # 부족 재료 없음
    assert rec.lookups == []


def test_price_lookup_branch_taken_for_missing_ingredients() -> None:
    rec = _Rec([_out(_tofu(["대파", "간장"]), _onion(), _menu("국", missing_ingredients=[
        MissingIngredient(name="대파")]))])
    final = _compile(rec, mg.Route("standard", "검색", price_research=True)).invoke(_state())
    assert rec.lookups == [["대파", "간장"]]  # 최종 메뉴의 부족 재료만, 중복 제거
    menu = next(m for m in final["agent_output"].menus if m.title == "두부조림")
    assert menu.missing_ingredients[0].online_shopping_options[0].price_krw == 1000
    assert menu.estimated_missing_cost_online_krw == 1000 + 1001  # 대파 + 간장 최저가 합
    assert final["route"]["price_lookup"] == "done"


@pytest.mark.parametrize(
    ("route", "ctx"),
    [
        (mg.Route("standard", "검색", price_research=False), {}),
        (mg.Route("standard", "검색", price_research=True), {"fridge_only": True}),
    ],
)
def test_price_lookup_branch_skipped(route: mg.Route, ctx: dict[str, Any]) -> None:
    rec = _Rec([_out(_tofu(["대파"]), _onion())])
    final = _compile(rec, route).invoke(_state(**ctx))
    assert rec.lookups == []
    assert final["route"]["price_lookup"] == "none"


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


def test_escalation_respects_deadline_and_deep_stays_deep() -> None:
    rec = _Rec([_out(_tofu())])
    final = _compile(
        rec, mg.Route("lite", "간단", allowed=mg.TIER_ORDER), can_escalate=lambda _t: False
    ).invoke(_state())
    # 올릴 수 없고 뺀 메뉴도 없으면 Phase 146 규칙대로 재생성하지 않는다
    assert rec.tiers == ["lite"]
    assert "escalated_from" not in final["route"]

    rec2 = _Rec([_out(_tofu())])
    final2 = _compile(rec2, mg.Route("deep", "깊게")).invoke(_state())
    assert rec2.tiers == ["deep"]  # deep 은 더 올릴 등급이 없고 뺀 메뉴도 없음
    assert "escalated_from" not in final2["route"]

    shrimp = _menu("새우전", available_ingredients=[AvailableIngredient(name="새우")])
    rec3 = _Rec([_out(shrimp, _tofu()), _out(_onion())])
    state = {**_state(), "avoid_ingredients": ["새우"]}
    final3 = _compile(rec3, mg.Route("deep", "깊게")).invoke(state)
    assert rec3.tiers == ["deep", "deep"]  # 뺀 메뉴가 있어 재생성, 등급은 deep 그대로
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
    monkeypatch.setattr(settings, "daiso_mcp_enabled", False)
    monkeypatch.setattr(settings, "ai_strict_free_tier_guard", True)
    monkeypatch.setattr(settings, "ai_decision_mode", "rules")
    captured: dict[str, Any] = {
        "outputs": [_out(_tofu(["대파"]), _onion())], "synth": [], "supervisor_built": 0,
    }

    def fake_structured(model_name: str, system: str, user: str, *, on_message: Any = None,
                        **limits: Any) -> MenuRecommendationAgentOutput:
        captured["synth"].append({"model": model_name, "system": system, "user": user, **limits})
        if on_message is not None:
            on_message(AIMessage(content="{}", usage_metadata={
                "input_tokens": 900, "output_tokens": 100, "total_tokens": 1000}))
        index = min(len(captured["synth"]) - 1, len(captured["outputs"]) - 1)
        return captured["outputs"][index]

    def fake_build(**kw: Any) -> Any:
        captured["supervisor_built"] += 1
        captured.update(kw)

        class _Sup:
            def invoke(self, payload: dict[str, Any], config: Any = None) -> dict[str, Any]:
                return {"structured_response": captured["outputs"][0]}

        return _Sup()

    monkeypatch.setattr(menu_agent, "_invoke_structured_model", fake_structured)
    monkeypatch.setattr(menu_agent, "build_menu_supervisor", fake_build)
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
        "price_lookup": "skipped",  # 다이소·Gemini 모두 쓸 수 없음
    }
    assert _roles(body) == [(BUCKET_OPENAI_BULK, "SYNTHESIS")]
    assert env["supervisor_built"] == 0
    (call,) = env["synth"]
    assert call["max_retries"] == 0 and call["timeout"] <= settings.ai_menu_timeout_seconds
    assert "가격은 따로 조사합니다" in call["system"]
    menus = body["output"]["menus"]
    tofu = next(m for m in menus if m["title"] == "두부조림")
    # 결정론적 검색 링크(레시피·장보기)
    assert tofu["recipe_url"].startswith("https://www.10000recipe.com/")
    assert tofu["missing_ingredients"][0]["online_shopping_options"][0]["url"].startswith(
        "https://search.shopping.naver.com/"
    )


def test_worker_short_deadline_is_lite_without_price_lookup(env: dict[str, Any]) -> None:
    res = _post(_body(8, deadline_seconds=40))
    assert res.status_code == 200, res.text
    route = res.json()["route"]
    assert (route["tier"], route["price_lookup"]) == ("lite", "none")


def test_worker_deep_route_defers_prices_to_lookup(
    env: dict[str, Any], monkeypatch: pytest.MonkeyPatch
) -> None:
    monkeypatch.setattr(settings, "gemini_api_key", "gm-test")
    monkeypatch.setattr(settings, "daiso_mcp_enabled", True)

    class _Daiso:
        def __init__(self, **kw: Any) -> None:
            env["daiso_deadline"] = kw.get("deadline")

        def search_convenience_store_products(self, name: str, service: str = "gs25") -> Any:
            return {"ok": True, "fallback": False,
                    "data": {"products": [{"name": f"{name} 한 단", "price": 2500}]}}

    monkeypatch.setattr(menu_agent, "DaisoMcpClient", _Daiso)
    env["outputs"] = [_out(_tofu(["레몬", "고수"]), _onion())]

    class _DaisoMiss(_Daiso):
        def search_convenience_store_products(self, name: str, service: str = "gs25") -> Any:
            if name == "고수":
                return {"ok": True, "fallback": False, "data": {"products": []}}
            return super().search_convenience_store_products(name, service)

    monkeypatch.setattr(menu_agent, "DaisoMcpClient", _DaisoMiss)
    _FakeGemini.script = ["고수 | 쿠팡 | 1,990원 | https://www.coupang.com/vp/1"]
    # Phase 194: 규칙은 deep 을 고르지 않으므로 이 경로(감독자 + 가격 조회 미루기)는
    # 경로를 고정해 확인한다
    monkeypatch.setattr(
        mg,
        "decide_route",
        lambda *_a, **_k: mg.Route("deep", "테스트 고정", price_research=True, allowed=("deep",)),
    )
    res = _post(_body(9))
    assert res.status_code == 200, res.text
    body = res.json()
    assert body["route"]["tier"] == "deep"
    assert body["route"]["price_lookup"] == "done"
    assert env["enable_price_research"] is False and env["daiso_client"] is None
    assert env["fridge_only"] is False
    assert env["daiso_deadline"] is not None
    # 다이소(무료)로 찾은 레몬은 Gemini 에 묻지 않고, 나머지(고수)만 검색 1회
    (search,) = _FakeGemini.calls
    assert search["use_search"] is True and "고수" in search["prompt"] and "레몬" not in \
        search["prompt"]
    assert _roles(body) == [(BUCKET_GEMINI_FREE, "PRICE_RESEARCH")]
    tofu = next(m for m in body["output"]["menus"] if m["title"] == "두부조림")
    by_name = {m["name"]: m for m in tofu["missing_ingredients"]}
    assert by_name["레몬"]["nearby_mart_options"][0]["price_krw"] == 2500
    assert by_name["고수"]["online_shopping_options"][0]["price_krw"] == 1990
    assert tofu["estimated_missing_cost_nearby_krw"] == 2500
    assert tofu["estimated_missing_cost_online_krw"] == 1990


def test_worker_standard_route_recipe_research_then_synthesis(
    env: dict[str, Any], monkeypatch: pytest.MonkeyPatch
) -> None:
    monkeypatch.setattr(settings, "gemini_api_key", "gm-test")
    env["outputs"] = [_out(_tofu(), _onion())]
    _FakeGemini.script = ["두부조림 https://www.10000recipe.com/recipe/1"]
    # 검색 1회만 남음 → deep 불가 → standard
    res = _post(_body(8, usage_totals={"gemini_free": {"tokens": 0, "requests": 0,
                                                        "searches": 19}}))
    assert res.status_code == 200, res.text
    body = res.json()
    assert body["route"]["tier"] == "standard"
    assert _roles(body) == [(BUCKET_GEMINI_FREE, "RECIPE_RESEARCH"),
                            (BUCKET_OPENAI_BULK, "SYNTHESIS")]
    user = env["synth"][0]["user"]
    # Phase 228: 웹검색 참고 글은 시작·끝 표시 안에 있다
    # Phase 256: 그 구역은 프롬프트 끝이 아니라 재고 뒤·할 일 문장 앞에 있고(후보가 있으면 후보 구역
    # 앞, 머리말도 후보용), 프롬프트는 자료 속 지시 금지 문장으로 끝난다
    block = (
        "<<<웹검색 참고 시작>>>\n"
        "두부조림 https://www.10000recipe.com/recipe/1\n<<<웹검색 참고 끝>>>\n\n"
    )
    headers = (
        menu_agent.RESEARCH_BLOCK_HEADER,
        menu_agent.RESEARCH_BLOCK_HEADER_CANDIDATES,
    )
    assert sum(f"{h}\n{block}" in user for h in headers) == 1, user
    assert user.count("<<<웹검색 참고 시작>>>") == 1 and user.count("<<<웹검색 참고 끝>>>") == 1
    assert user.index("현재 냉장고 보유 식재료") < user.index(block) < user.index("\n- ")
    assert user.endswith(f"- {menu_agent.DATA_ONLY_GUARD}")
    assert env["supervisor_built"] == 0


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


def test_worker_model_mode_gemini_decision_recorded(
    env: dict[str, Any], monkeypatch: pytest.MonkeyPatch
) -> None:
    monkeypatch.setattr(settings, "ai_decision_mode", "model")
    monkeypatch.setattr(settings, "gemini_api_key", "gm-test")
    monkeypatch.setattr(settings, "gemini_fallback_models", "gemini-3.5-flash-lite")
    env["outputs"] = [_out(_tofu(), _onion())]
    _FakeGemini.script = ['{"tier": "lite"}']
    res = _post(_body(5))  # 재고 5개 → 애매함, 규칙은 deep
    assert res.status_code == 200, res.text
    body = res.json()
    assert body["route"]["tier"] == "lite"
    assert body["route"]["decided_by"] == "model"
    assert _roles(body) == [(BUCKET_GEMINI_FREE, "DECISION"), (BUCKET_OPENAI_BULK, "SYNTHESIS")]
    decision = body["usage"][0]
    assert decision["model_name"] == "gemini-3.5-flash-lite"
    (call,) = _FakeGemini.calls
    assert call["max_output_tokens"] == menu_agent.DECISION_MAX_OUTPUT_TOKENS
    assert call["timeout_seconds"] <= menu_agent.DECISION_TIMEOUT_SECONDS
    assert call["response_schema"]["properties"]["tier"]["enum"] == ["lite", "standard"]
    assert len(call["prompt"]) <= mg.DECISION_PROMPT_MAX_CHARS
    assert "두부" not in call["prompt"]  # 재료 이름은 보내지 않는다


@pytest.mark.parametrize(
    "answer",
    ['{"tier": "ultra"}', "몰라요", GeminiError("Gemini HTTP 503"), TimeoutError("slow")],
)
def test_worker_model_mode_failure_falls_back_to_rules(
    env: dict[str, Any], monkeypatch: pytest.MonkeyPatch, answer: Any
) -> None:
    monkeypatch.setattr(settings, "ai_decision_mode", "model")
    monkeypatch.setattr(settings, "gemini_api_key", "gm-test")
    env["outputs"] = [_out(_tofu(), _onion())]
    _FakeGemini.script = [answer]
    res = _post(_body(4, usage_totals={"gemini_free": {"tokens": 0, "requests": 0,
                                                        "searches": 19}}))
    assert res.status_code == 200, res.text
    body = res.json()
    route = body["route"]
    assert (route["tier"], route["decided_by"]) == ("standard", "rules")
    assert "결정 모델 실패" in route["reason"]
    roles = _roles(body)
    if isinstance(answer, str):
        # 이상한 답이어도 호출 사용량은 DECISION 으로 남는다
        assert roles[0] == (BUCKET_GEMINI_FREE, "DECISION")
    else:
        assert (BUCKET_GEMINI_FREE, "DECISION") not in roles
    assert roles[-1] == (BUCKET_OPENAI_BULK, "SYNTHESIS")


def test_worker_model_mode_uses_openai_bulk_when_gemini_requests_are_low(
    env: dict[str, Any], monkeypatch: pytest.MonkeyPatch
) -> None:
    import langchain_openai

    monkeypatch.setattr(settings, "ai_decision_mode", "model")
    seen: dict[str, Any] = {}

    class _Chat:
        def __init__(self, **kw: Any) -> None:
            seen.update(kw)

        def invoke(self, _messages: Any) -> AIMessage:
            return AIMessage(content='{"tier": "standard"}', usage_metadata={
                "input_tokens": 50, "output_tokens": 8, "total_tokens": 58})

    monkeypatch.setattr(langchain_openai, "ChatOpenAI", _Chat)
    env["outputs"] = [_out(_tofu(), _onion())]
    res = _post(_body(4))  # Gemini 미설정 → 결정 모델은 openai_bulk, 규칙은 lite
    assert res.status_code == 200, res.text
    body = res.json()
    assert (body["route"]["tier"], body["route"]["decided_by"]) == ("standard", "model")
    assert body["usage"][0] == {
        "provider": BUCKET_OPENAI_BULK, "model_name": settings.openai_bulk_model,
        "task_role": "DECISION", "input_tokens": 50, "output_tokens": 8, "total_tokens": 58,
        "search_calls": 0,
    }
    assert seen["max_tokens"] == menu_agent.DECISION_MAX_OUTPUT_TOKENS
    assert seen["max_retries"] == 0 and seen["timeout"] <= menu_agent.DECISION_TIMEOUT_SECONDS


def test_worker_model_mode_respects_strict_guard_and_short_deadline(
    env: dict[str, Any], monkeypatch: pytest.MonkeyPatch
) -> None:
    monkeypatch.setattr(settings, "ai_decision_mode", "model")
    monkeypatch.setattr(settings, "gemini_api_key", "gm-test")
    env["outputs"] = [_out(_tofu(), _onion())]
    # Gemini 남은 요청 4회(< 5) · openai_bulk 한도 소진(strict) → 결정 모델 호출 없음
    totals = {
        "gemini_free": {"tokens": 0, "requests": 16, "searches": 19},
        "openai_bulk": {"tokens": settings.openai_bulk_daily_token_limit, "requests": 1},
    }
    res = _post(_body(4, usage_totals=totals))
    assert res.status_code == 200, res.text
    assert "DECISION" not in [u["task_role"] for u in res.json()["usage"]]
    assert _FakeGemini.calls == []
    # 마감까지 시간이 적으면(결정 모델 몫 없음) 묻지 않는다
    res2 = _post(_body(4, deadline_seconds=60.5))
    assert res2.status_code == 200, res2.text
    assert "DECISION" not in [u["task_role"] for u in res2.json()["usage"]]


def test_phase193_price_matching_and_parsing() -> None:
    def daiso(*products: tuple[str, int]) -> dict:
        import json as _json

        text = _json.dumps({"products": [{"name": n, "price": p} for n, p in products]})
        content = [{"type": "text", "text": text}]
        return {"ok": True, "fallback": False, "data": {"content": content}}

    milk = menu_agent.daiso_price_options(
        "우유", daiso(("빙그레 바나나맛우유 240ml", 1800), ("서울우유 1L", 3200))
    )
    assert [o.price_krw for o in milk] == [3200]
    assert menu_agent.daiso_price_options("계란", daiso(("계란샌드위치", 2900))) == []
    assert menu_agent.daiso_price_options("파", daiso(("파워에이드 600ml", 2000))) == []

    # `원` 바로 앞 숫자가 가격
    assert menu_agent._price_value("100g당 2,480원") == 2480
    assert menu_agent._price_value("1+1 4,500원") == 4500
    assert menu_agent._price_value("500g 3980") == 3980
    assert menu_agent._price_value("2,900") == 2900
    assert menu_agent._price_value("가격 모름") is None

    # 여러 이름이 들어 있으면 가장 긴 이름으로, 500자를 넘는 주소는 버린다
    long_url = "https://cr.shopping.naver.com/adcr.nhn?x=" + "a" * 520
    text = (
        "순두부 (350g) | 쿠팡 | 1,500원 | https://coupang.example/1\n"
        "고추장 500g | 홈플러스 | 6,900원 | -\n"
        f"대파 | 네이버쇼핑 | 2,480원 | {long_url}\n"
    )
    parsed = menu_agent.parse_grounded_prices(text, ["두부", "순두부", "고추", "고추장", "대파"])
    assert set(parsed) == {"순두부", "고추장", "대파"}
    assert parsed["대파"][0].url is not None and len(parsed["대파"][0].url) <= 500
    assert parsed["대파"][0].url.startswith("https://search.shopping.naver.com/")
    # 긴 이름으로 만든 검색 링크도 500자를 넘지 않는다
    assert len(menu_agent._shopping_search_link("가" * 200)) <= 500
    assert len(menu_agent._recipe_search_link("가" * 200)) <= 500


def test_phase193_price_lookup_error_does_not_fail_the_run(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(settings, "daiso_mcp_enabled", True)
    monkeypatch.setattr(settings, "gemini_api_key", "")

    class Boom:
        def __init__(self, **_: object) -> None:
            pass

        def search_convenience_store_products(self, *_: object, **__: object) -> dict:
            raise ValueError("unexpected shape")

    monkeypatch.setattr(menu_agent, "DaisoMcpClient", Boom)
    results, status = menu_agent.lookup_missing_prices(
        AiUsageContext(store=MemoryUsageStore()), ["대파"], "서울", lambda: None
    )
    assert results == {} and status == "done"


def test_phase195_price_text_picks_the_item_price() -> None:
    cases = {
        "2,480원 (100g당 248원)": 2480,
        "9,900원(배송비 3,000원)": 9900,
        "15,800원 (정가 19,800원)": 15800,
        "정가 19,800원 → 15,800원": 15800,
        "₩2,480 / 500g": 2480,
        "2,980 (1.5L)": 2980,
        "2480 KRW (500g)": 2480,
        "100g당 2,480원": 2480,
        "1+1 4,500원": 4500,
        "1+1 4500": 4500,
        "500g 3980": 3980,
        "0원": None,
    }
    for text, expected in cases.items():
        assert menu_agent._price_value(text) == expected, text
    # `)` 로 붙인 상표는 띄어서 본다
    data = {"content": [{"type": "text", "text": (
        '{"products": [{"name": "서울)체다슬라이스치즈", "price": 3900}]}'
    )}]}
    cheese = menu_agent.daiso_price_options("치즈", {"ok": True, "fallback": False, "data": data})
    assert [o.price_krw for o in cheese] == [3900]


def test_phase197_sale_price_multiplier_and_bracketed_names() -> None:
    cases = {
        "판매가 3,500원 할인가 2,900원": 2900,
        "4,980원 → 3,980원": 3980,
        "정상가 3,000원 2,400원": 2400,
        "소비자가 5,000원 판매가 4,000원": 4000,
        "500ml x 2 3,000": 3000,
        "300g*2 6,900": 6900,
        "12개입 3,980원": 3980,
        "2,480원 (100g당 248원)": 2480,
    }
    for text, expected in cases.items():
        assert menu_agent._price_value(text) == expected, text

    def options(name: str, product: str) -> list[int]:
        import json as _json

        text = _json.dumps({"products": [{"name": product, "price": 3000}]})
        data = {"content": [{"type": "text", "text": text}]}
        found = menu_agent.daiso_price_options(name, {"ok": True, "fallback": False, "data": data})
        return [o.price_krw for o in found]

    # 짝이 맞는 괄호가 있는 평범한 상품 이름은 그대로 맞는다
    assert options("우유", "서울우유(1L)") == [3000]
    assert options("두부", "풀무원 두부(부침용) 300g") == [3000]
    assert options("양파", "양파(국산)") == [3000]
    assert options("우유", "서울)우유 1L") == [3000]
    assert options("우유", "빙그레)바나나맛우유") == []


def test_phase198_price_arrow_unit_price_and_spaced_thousands() -> None:
    cases = {
        "3,980원 (100g당 398원 → 298원)": 3980,
        "3,500원 → 2,900원 → 2,500원": 2500,
        "판매가 3,500원 할인가: 2,900원": 2900,
        "(할인가) 2,900원": 2900,
        "4,980원 → 3,980원": 3980,
        "3 000": 3000,
        "12 500": 12500,
        "별점 5 리뷰 1234 가격 3000": 3000,
        "500ml x 2 3,000": 3000,
        "₩2,480 / 500g": 2480,
        "2,480원 (100g당 248원)": 2480,
        "2개 → 3,000원": 3000,
    }
    for text, expected in cases.items():
        assert menu_agent._price_value(text) == expected, text
