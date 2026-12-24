"""Phase 152: Phase 145~150 review fixes (Python AI worker).

- every model attempt of a `lite`/`standard` synthesis (fallback chain included) re-checks the
  deadline, gets a timeout from the remaining time, runs with no SDK retries and counts toward
  the run's 20-call cap; REPAIR inside the worker graph is bounded the same way;
- the regenerate escalation stays inside decide_route's `allowed` tiers and never lifts a
  `lite` chosen for quota / deadline reasons;
- missing→owned remap totals: remaining items' min prices when they have prices.
"""

from __future__ import annotations

from typing import Any

import pytest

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
    DEADLINE_CALL_BUFFER_SECONDS,
    AiUsageContext,
    MemoryUsageStore,
    WorkerDeadlineExceeded,
)
from app.services.menu_agent import (
    MAX_LLM_CALLS_PER_RUN,
    LlmCallLimitExceeded,
    StructuredOutputError,
)
from tests.test_phase148_worker_route import _compile, _features, _onion, _out, _Rec, _state, _tofu

CHAIN = [("openai_bulk", "m-1"), ("openai_bulk", "m-2"), ("openai_premium", "m-3")]


class _Clock:
    """Fake remaining-time source (seconds left until the worker deadline)."""

    def __init__(self, left: float | None) -> None:
        self.left = left

    def __call__(self) -> float | None:
        return self.left


def _ctx(left: float | None) -> tuple[AiUsageContext, _Clock]:
    ctx = AiUsageContext(store=MemoryUsageStore(), strict=True)
    clock = _Clock(left)
    ctx.remaining_seconds = clock  # type: ignore[method-assign]
    return ctx, clock


class _Counter:
    def __init__(self, start: int = 0) -> None:
        self.count = start

    def __call__(self) -> None:
        if self.count >= MAX_LLM_CALLS_PER_RUN:
            raise LlmCallLimitExceeded(MAX_LLM_CALLS_PER_RUN)
        self.count += 1


def _good() -> MenuRecommendationAgentOutput:
    return MenuRecommendationAgentOutput(menus=[RecommendedMenu(title="두부조림", summary="s")])


@pytest.fixture()
def chain(monkeypatch: pytest.MonkeyPatch) -> list[dict[str, Any]]:
    monkeypatch.setattr(menu_agent, "_openai_model_chain", lambda _bucket: list(CHAIN))
    return []


def _fake(
    monkeypatch: pytest.MonkeyPatch,
    calls: list[dict[str, Any]],
    script: list[Any],
    clock: _Clock | None = None,
    spend: float = 0.0,
) -> None:
    """Scripted `_invoke_structured_model`: each item is an output or an exception; `spend`
    seconds of the fake clock pass per attempt."""

    def fake(model_name: str, system: str, user: str, *, on_message: Any = None,
             **limits: Any) -> MenuRecommendationAgentOutput:
        calls.append({"model": model_name, "user": user, **limits})
        if clock is not None and clock.left is not None:
            clock.left -= spend
        item = script.pop(0) if script else _good()
        if isinstance(item, Exception):
            raise item
        return item

    monkeypatch.setattr(menu_agent, "_invoke_structured_model", fake)


# ---------------------------------------------------------------------------
# per-attempt deadline / timeout / call count
# ---------------------------------------------------------------------------


def test_each_fallback_attempt_recomputes_timeout_and_counts(
    monkeypatch: pytest.MonkeyPatch, chain: list[dict[str, Any]]
) -> None:
    monkeypatch.setattr(menu_agent.settings, "ai_menu_timeout_seconds", 40)
    ctx, clock = _ctx(50.0)
    counter = _Counter()
    # 첫 모델이 제한 시간을 다 쓰고 실패 → 두 번째 모델은 남은 시간으로 다시 계산
    _fake(monkeypatch, chain, [TimeoutError("slow"), _good()], clock, spend=38.0)
    out, model = menu_agent._synthesize_on_bucket(ctx, "openai_bulk", "sys", "user", counter)
    assert model == "m-2" and out.menus[0].title == "두부조림"
    assert [c["model"] for c in chain] == ["m-1", "m-2"]
    assert counter.count == 2  # 모델 시도마다 1회
    assert all(c["max_retries"] == 0 for c in chain)
    assert chain[0]["timeout"] == 40  # min(기본 40, 50 − 1.5)
    assert chain[1]["timeout"] == pytest.approx(12.0 - DEADLINE_CALL_BUFFER_SECONDS)


def test_attempt_skipped_when_deadline_too_close(
    monkeypatch: pytest.MonkeyPatch, chain: list[dict[str, Any]]
) -> None:
    ctx, clock = _ctx(30.0)
    counter = _Counter()
    # 첫 시도 뒤 1.8초만 남음 → 여유(1.5초) 빼면 최소 제한 시간(0.5초) 미만 → 다음 모델 시도 없음
    _fake(monkeypatch, chain, [TimeoutError("slow"), _good()], clock, spend=28.2)
    with pytest.raises(WorkerDeadlineExceeded):
        menu_agent._synthesize_on_bucket(ctx, "openai_bulk", "sys", "user", counter)
    assert [c["model"] for c in chain] == ["m-1"]
    assert counter.count == 1


def test_attempts_stop_at_the_run_call_cap(
    monkeypatch: pytest.MonkeyPatch, chain: list[dict[str, Any]]
) -> None:
    ctx, _clock = _ctx(100.0)
    counter = _Counter(start=MAX_LLM_CALLS_PER_RUN - 1)  # 한 번만 더 부를 수 있음
    _fake(monkeypatch, chain, [TimeoutError("slow"), _good()])
    with pytest.raises(LlmCallLimitExceeded):
        menu_agent._synthesize_on_bucket(ctx, "openai_bulk", "sys", "user", counter)
    assert [c["model"] for c in chain] == ["m-1"]
    assert counter.count == MAX_LLM_CALLS_PER_RUN


def test_repair_is_deadline_bounded_and_counted(
    monkeypatch: pytest.MonkeyPatch, chain: list[dict[str, Any]]
) -> None:
    monkeypatch.setattr(menu_agent.settings, "ai_menu_timeout_seconds", 40)
    ctx, clock = _ctx(60.0)
    monkeypatch.setattr(ctx, "route", lambda _role: ["openai_premium", "openai_bulk"])
    monkeypatch.setattr(ctx, "reserve", lambda bucket: object())
    monkeypatch.setattr(ctx, "release", lambda _r: None)
    counter = _Counter()
    # 합성: 형식 오류 → 수리: 모델마다 시간 초과, 시도마다 10초씩 흐름
    script: list[Any] = [StructuredOutputError("bad", "{raw")] + [TimeoutError("t")] * 9
    _fake(monkeypatch, chain, script, clock, spend=10.0)
    with pytest.raises(WorkerDeadlineExceeded):
        menu_agent._synthesize_on_bucket(ctx, "openai_bulk", "sys", "user", counter)
    repairs = chain[1:]
    # 남은 시간 50 → 40 → 30 → 20 → 10 → 0(시도 없음): 수리 5회, 모두 마감 안 제한 시간·재시도 0회
    assert len(repairs) == 5
    assert counter.count == 1 + len(repairs)
    assert all(c["max_retries"] == 0 for c in repairs)
    assert [c["timeout"] for c in repairs] == pytest.approx(
        [40, 40 - DEADLINE_CALL_BUFFER_SECONDS, 30 - DEADLINE_CALL_BUFFER_SECONDS,
         20 - DEADLINE_CALL_BUFFER_SECONDS, 10 - DEADLINE_CALL_BUFFER_SECONDS]
    )


def test_repair_success_after_structured_error(
    monkeypatch: pytest.MonkeyPatch, chain: list[dict[str, Any]]
) -> None:
    ctx, _clock = _ctx(100.0)
    monkeypatch.setattr(ctx, "route", lambda _role: ["openai_premium"])
    monkeypatch.setattr(ctx, "reserve", lambda bucket: object())
    monkeypatch.setattr(ctx, "release", lambda _r: None)
    counter = _Counter()
    _fake(monkeypatch, chain, [StructuredOutputError("bad", "{raw"), _good()])
    out, model = menu_agent._synthesize_on_bucket(ctx, "openai_bulk", "sys", "user", counter)
    assert model == "m-1" and out.menus
    assert counter.count == 2
    assert "스키마" in chain[1]["user"] and chain[1]["max_retries"] == 0


def test_legacy_call_bucket_without_gate_is_unchanged(
    monkeypatch: pytest.MonkeyPatch, chain: list[dict[str, Any]]
) -> None:
    ctx, _clock = _ctx(None)
    _fake(monkeypatch, chain, [TimeoutError("a"), TimeoutError("b"), _good()])
    _out_, model = menu_agent._call_bucket(ctx, "openai_bulk", "SYNTHESIS", "s", "u")
    assert model == "m-3"
    # 관문이 없으면 제한 시간·재시도 인자를 넘기지 않는다(SDK 기본, 빠른 경로 그대로)
    assert all("timeout" not in c and "max_retries" not in c for c in chain)


def test_worker_graph_without_deadline_still_counts_each_attempt(
    monkeypatch: pytest.MonkeyPatch, chain: list[dict[str, Any]]
) -> None:
    monkeypatch.setattr(menu_agent.settings, "ai_menu_timeout_seconds", 45)
    ctx, _clock = _ctx(None)
    counter = _Counter()
    _fake(monkeypatch, chain, [TimeoutError("a"), TimeoutError("b"), _good()])
    _o, model = menu_agent._synthesize_on_bucket(ctx, "openai_bulk", "sys", "user", counter)
    assert model == "m-3" and counter.count == 3
    assert [(c["timeout"], c["max_retries"]) for c in chain] == [(45, 0)] * 3


# ---------------------------------------------------------------------------
# escalation limits (decision table)
# ---------------------------------------------------------------------------


@pytest.mark.parametrize(
    ("overrides", "tier", "limit", "target"),
    [
        # 1: 마감 < 60초 → lite(deadline_short), 올리지 않음
        ({"seconds_left": 50.0}, "lite", mg.LIMIT_DEADLINE_SHORT, None),
        # 2: 한도 부족 → lite(quota_short), 올리지 않음
        ({"openai_bulk_state": "LOW"}, "lite", mg.LIMIT_QUOTA_SHORT, None),
        ({"exec_bucket_state": "EXHAUSTED"}, "lite", mg.LIMIT_QUOTA_SHORT, None),
        # 3: 냉장고만·재료 적음 → lite → standard 까지만
        ({"fridge_only": True, "inventory_count": 3}, "lite", None, "standard"),
        # 냉장고만·재료 많음 → standard, deep 은 허용 밖
        ({"fridge_only": True}, "standard", None, None),
        # 4: 검색 한도 없음·재료 적음 → lite → standard (deep 은 허용 밖)
        ({"gemini_searches_remaining": 0, "inventory_count": 4}, "lite", None, "standard"),
        # 6: 검색 1회만 → standard, deep 은 허용 밖
        ({"gemini_searches_remaining": 1}, "standard", None, None),
        # 6: 시간 < 120초 → standard, deep 은 허용 밖
        ({"seconds_left": 100.0}, "standard", None, None),
    ],
)
def test_escalation_stays_inside_decision_table(
    overrides: dict[str, Any], tier: str, limit: str | None, target: str | None
) -> None:
    route = mg.decide_route(_features(**overrides))
    state = route.as_state()
    assert (state["tier"], state["limit"]) == (tier, limit)
    assert state["allowed"] == list(route.allowed)
    assert mg.escalation_target_for(state) == target
    # 내부 필드는 워커 응답 route 에 나가지 않는다
    assert "allowed" not in mg.public_route(state) and "limit" not in mg.public_route(state)


def test_escalation_to_deep_only_when_allowed_and_deadline_ok() -> None:
    # Phase 194: 조건이 넉넉해도 standard 까지만 고르고, 그 위로는 올리지 않는다
    route = mg.decide_route(_features())
    assert route.tier == "standard" and route.allowed == mg.TIER_ORDER == ("lite", "standard")
    lite = {**route.as_state(), "tier": "lite"}
    standard = {**route.as_state(), "tier": "standard"}
    assert mg.escalation_target_for(lite) == "standard"
    assert mg.escalation_target_for(lite, can_escalate=lambda _t: False) is None
    assert mg.escalation_target_for(standard) is None
    assert mg.escalation_target_for({**lite, "escalated_from": "lite"}) is None
    # 경로를 직접 deep 으로 지정한 실행도 그대로 둔다
    assert mg.escalation_target_for({**route.as_state(), "tier": "deep"}) is None


def test_graph_never_escalates_quota_short_lite() -> None:
    route = mg.decide_route(_features(openai_bulk_state="LOW"))
    rec = _Rec([_out(_tofu())])  # 메뉴 1개(뺀 메뉴 없음) — 예전에는 standard 로 올렸다
    final = _compile(rec, route).invoke(_state())
    assert rec.tiers == ["lite"]
    assert "escalated_from" not in final["route"]


def test_graph_fridge_only_never_escalates_to_deep() -> None:
    route = mg.decide_route(_features(fridge_only=True))  # standard, deep 허용 밖
    rec = _Rec([_out(_tofu())])
    _compile(rec, route).invoke(_state(fridge_only=True))
    assert rec.tiers == ["standard"]

    lite = mg.decide_route(_features(fridge_only=True, inventory_count=3))
    rec2 = _Rec([_out(_tofu()), _out(_onion())])
    final2 = _compile(rec2, lite).invoke(_state(fridge_only=True))
    assert rec2.tiers == ["lite", "standard"]
    assert final2["route"]["escalated_from"] == "lite"


# ---------------------------------------------------------------------------
# remap totals
# ---------------------------------------------------------------------------


def _missing(name: str, amount: str, nearby: int | None, online: int | None = None) -> Any:
    def opts(channel: str, krw: int | None) -> list[PriceOption]:
        if krw is None:
            return []
        return [PriceOption(channel=channel, store_name="가게", product_name="상품",
                            price_krw=krw, price_display=f"{krw}원")]

    return MissingIngredient(
        name=name,
        required_amount=amount,
        nearby_mart_options=opts("NEARBY_MART", nearby),
        online_shopping_options=opts("ONLINE_SHOPPING", online),
    )


def test_remap_totals_use_remaining_prices_when_present() -> None:
    inv = [{"id": 1, "name": "두부", "category": "FRESH", "quantity": 300.0, "unit": "g",
            "days_until_expiry": 3, "memo": None}]
    raw = MenuRecommendationAgentOutput(menus=[RecommendedMenu(
        title="두부조림",
        summary="s",
        available_ingredients=[AvailableIngredient(name="간장")],
        missing_ingredients=[_missing("두부", "200g", 3500), _missing("대파", "1단", 1500)],
        estimated_missing_cost_nearby_krw=3000,
        estimated_missing_cost_online_krw=2000,
    )])
    [cand] = mg.verify_candidates(raw, inv, selected_ids=[], fridge_only=False)
    menu = cand["menu"]
    assert [m.name for m in menu.missing_ingredients] == ["대파"]
    # 예전: max(3000 − 3500, 0) = 0 → 남은 대파 최저가 1500
    assert menu.estimated_missing_cost_nearby_krw == 1500
    # 남은 재료에 온라인 가격이 없으면 LLM 합계 − 옮긴 재료(온라인 가격 없음) = 2000
    assert menu.estimated_missing_cost_online_krw == 2000


def test_remapped_totals_helper_cases() -> None:
    menu = RecommendedMenu(title="t", summary="s", estimated_missing_cost_nearby_krw=3000,
                           estimated_missing_cost_online_krw=None)
    moved = [_missing("두부", "1모", 3500, 900)]
    rest_priced = [_missing("대파", "1단", 1500, 1400)]
    rest_unpriced = [_missing("콩나물", "1봉", None)]
    assert mg.remapped_totals(menu, moved, rest_priced, 1500, 1400) == (1500, 1400)
    assert mg.remapped_totals(menu, moved, rest_unpriced, None, None) == (0, None)
    assert mg.remapped_totals(menu, moved, [], None, None) == (None, None)
    assert mg.remapped_totals(menu, [], rest_priced, 1500, 1400) == (3000, 1400)
