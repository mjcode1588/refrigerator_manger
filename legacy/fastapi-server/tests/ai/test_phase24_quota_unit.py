"""Tier 1 (Phase 24): free-tier buckets, reset periods, tiered routing, demotion and guard."""

from __future__ import annotations

import threading
from datetime import UTC, datetime, timedelta

import pytest
from pydantic import ValidationError

from app.core.config import settings
from app.core.errors import AppError
from app.schemas.menu_recommendation import MenuRecommendationRequest
from app.services import ai_quota
from app.services.ai_quota import (
    BUCKET_GEMINI_FREE,
    BUCKET_OPENAI_BULK,
    BUCKET_OPENAI_PREMIUM,
    TASK_PRICE_RESEARCH,
    TASK_RECIPE_RESEARCH,
    TASK_REPAIR,
    TASK_SUPERVISOR,
    TASK_SYNTHESIS,
    AiUsageContext,
    MemoryUsageStore,
    UsageEntry,
    active_providers,
    effective_openai_fallback_models,
    ensure_free_quota_available,
    get_quota_statuses,
    period_bounds,
    resolve_provider_preference,
    summarize_entries,
)


@pytest.fixture()
def all_keys(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(settings, "openai_api_key", "sk-test")
    monkeypatch.setattr(settings, "gemini_api_key", "gm-test")
    monkeypatch.setattr(settings, "ai_strict_free_tier_guard", True)
    monkeypatch.setattr(settings, "ai_routing_strategy", "auto")


def _store(**tokens_by_bucket: int) -> MemoryUsageStore:
    store = MemoryUsageStore()
    for bucket, tokens in tokens_by_bucket.items():
        store.add(UsageEntry(provider=bucket, model_name="m", task_role=TASK_SYNTHESIS,
                             total_tokens=tokens))
    return store


# ---------------------------------------------------------------------------
# Reset periods
# ---------------------------------------------------------------------------


def test_period_bounds_utc_and_los_angeles_dst() -> None:
    now = datetime(2026, 12, 8, 10, 0, tzinfo=UTC)
    assert period_bounds("UTC", now) == (
        datetime(2026, 12, 8, tzinfo=UTC),
        datetime(2026, 12, 9, tzinfo=UTC),
    )
    # PST (UTC-8): local midnight = 08:00Z
    assert period_bounds("America/Los_Angeles", now) == (
        datetime(2026, 12, 8, 8, tzinfo=UTC),
        datetime(2026, 12, 9, 8, tzinfo=UTC),
    )
    # one second before LA midnight still belongs to the previous LA day
    edge = datetime(2026, 12, 8, 7, 59, 59, tzinfo=UTC)
    assert period_bounds("America/Los_Angeles", edge)[1] == datetime(2026, 12, 8, 8, tzinfo=UTC)
    # PDT (UTC-7) in summer
    summer = datetime(2026, 7, 1, 12, tzinfo=UTC)
    assert period_bounds("America/Los_Angeles", summer)[1] == datetime(2026, 7, 2, 7, tzinfo=UTC)
    # invalid timezone falls back to UTC
    assert period_bounds("Mars/Olympus", now)[1] == datetime(2026, 12, 9, tzinfo=UTC)


def test_usage_outside_reset_period_is_not_counted(all_keys: None) -> None:
    now = datetime.now(UTC)
    store = MemoryUsageStore(
        [
            UsageEntry(provider=BUCKET_OPENAI_BULK, model_name="m", task_role=TASK_SYNTHESIS,
                       total_tokens=999_999, created_at=now - timedelta(days=2)),
            UsageEntry(provider=BUCKET_OPENAI_BULK, model_name="m", task_role=TASK_SYNTHESIS,
                       total_tokens=1_000, created_at=now),
        ]
    )
    bulk = get_quota_statuses(store)[0]
    assert bulk.tokens_used == 1_000
    assert bulk.requests_used == 1


# ---------------------------------------------------------------------------
# Bucket status
# ---------------------------------------------------------------------------


def test_quota_statuses_fixed_order_and_unconfigured(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(settings, "openai_api_key", "")
    statuses = get_quota_statuses(MemoryUsageStore())
    assert [s.bucket for s in statuses] == [
        BUCKET_OPENAI_BULK, BUCKET_OPENAI_PREMIUM, BUCKET_GEMINI_FREE
    ]
    assert all(s.status == "UNCONFIGURED" for s in statuses)
    assert active_providers(statuses) == []
    bulk, premium, gemini = statuses
    assert (bulk.model_name, bulk.token_limit) == ("gpt-5.6-luna", 2_000_000)
    assert (premium.model_name, premium.token_limit) == ("gpt-6-luna", 250_000)
    assert gemini.model_name == "gemini-3.8-flash"
    assert bulk.request_limit is None and bulk.requests_remaining is None
    assert bulk.search_limit == 0 and bulk.searches_remaining == 0
    assert gemini.request_limit == 20 and gemini.search_limit == 20
    assert bulk.label == "OpenAI 대량 (무료)"
    assert premium.label == "OpenAI 상위 (무료)"
    assert gemini.label == "Gemini 무료"


@pytest.mark.parametrize(
    ("tokens", "expected", "percent"),
    [
        (0, "AVAILABLE", 0.0),
        (184_320, "AVAILABLE", 9.2),
        (1_599_999, "AVAILABLE", 80.0),  # 79.99995% rounds to 80.0 but < LOW threshold
        (1_600_000, "LOW", 80.0),
        (1_799_999, "LOW", 90.0),
        (1_800_000, "EXHAUSTED", 90.0),  # safety margin 10%
        (2_500_000, "EXHAUSTED", 100.0),
    ],
)
def test_bucket_status_thresholds(
    all_keys: None, tokens: int, expected: str, percent: float
) -> None:
    bulk = get_quota_statuses(_store(openai_bulk=tokens))[0]
    assert bulk.status == expected
    assert bulk.token_usage_percent == percent
    assert bulk.tokens_remaining == max(0, 2_000_000 - tokens)


def test_gemini_request_limit_exhausts_but_search_limit_does_not(all_keys: None) -> None:
    store = MemoryUsageStore()
    for _ in range(18):  # 18 >= 20 * 90%
        store.add(UsageEntry(provider=BUCKET_GEMINI_FREE, model_name="g",
                             task_role=TASK_RECIPE_RESEARCH, total_tokens=10))
    gemini = get_quota_statuses(store)[2]
    assert gemini.status == "EXHAUSTED"
    assert gemini.requests_remaining == 2

    store2 = MemoryUsageStore(
        [UsageEntry(provider=BUCKET_GEMINI_FREE, model_name="g", task_role=TASK_RECIPE_RESEARCH,
                    total_tokens=10, search_calls=20)]
    )
    gemini2 = get_quota_statuses(store2)[2]
    assert gemini2.searches_remaining == 0
    assert gemini2.status == "AVAILABLE"  # search exhaustion alone never EXHAUSTED


# ---------------------------------------------------------------------------
# Routing table & demotion
# ---------------------------------------------------------------------------


def test_auto_routing_uses_bulk_for_bulk_work_and_premium_only_for_repair(
    all_keys: None,
) -> None:
    ctx = AiUsageContext(store=MemoryUsageStore(), provider_preference="auto")
    assert ctx.route(TASK_SUPERVISOR) == [BUCKET_OPENAI_BULK]
    assert ctx.route(TASK_SYNTHESIS) == [BUCKET_OPENAI_BULK, BUCKET_GEMINI_FREE]
    assert ctx.route(TASK_RECIPE_RESEARCH) == [BUCKET_GEMINI_FREE, BUCKET_OPENAI_BULK]
    assert ctx.route(TASK_PRICE_RESEARCH) == [BUCKET_GEMINI_FREE, BUCKET_OPENAI_BULK]
    assert ctx.route(TASK_REPAIR) == [BUCKET_OPENAI_PREMIUM, BUCKET_OPENAI_BULK]
    for role in (TASK_SUPERVISOR, TASK_SYNTHESIS, TASK_RECIPE_RESEARCH, TASK_PRICE_RESEARCH):
        assert BUCKET_OPENAI_PREMIUM not in ctx.route(role)


@pytest.mark.parametrize(
    ("pref", "synthesis", "repair"),
    [
        ("openai_bulk", [BUCKET_OPENAI_BULK, BUCKET_GEMINI_FREE], [BUCKET_OPENAI_BULK]),
        ("gemini_free", [BUCKET_GEMINI_FREE, BUCKET_OPENAI_BULK],
         [BUCKET_GEMINI_FREE, BUCKET_OPENAI_BULK]),
        ("balanced_premium",
         [BUCKET_OPENAI_PREMIUM, BUCKET_OPENAI_BULK, BUCKET_GEMINI_FREE],
         [BUCKET_OPENAI_PREMIUM, BUCKET_OPENAI_BULK]),
    ],
)
def test_provider_preference_routes(
    all_keys: None, pref: str, synthesis: list[str], repair: list[str]
) -> None:
    ctx = AiUsageContext(store=MemoryUsageStore(), provider_preference=pref)
    assert ctx.route(TASK_SYNTHESIS) == synthesis
    assert ctx.route(TASK_REPAIR) == repair
    assert ctx.route(TASK_SUPERVISOR) == [BUCKET_OPENAI_BULK]
    assert ctx.route(TASK_RECIPE_RESEARCH)[0] == BUCKET_GEMINI_FREE


@pytest.mark.parametrize(
    ("premium_limit", "premium_used"),
    [
        (250_000, 205_000),  # LOW (82%)
        (250_000, 240_000),  # EXHAUSTED
        (100_000, 50_000),   # AVAILABLE but remaining 50k < AI_PREMIUM_MIN_REMAINING_TOKENS
    ],
)
def test_premium_auto_demoted_to_bulk(
    all_keys: None,
    monkeypatch: pytest.MonkeyPatch,
    premium_limit: int,
    premium_used: int,
) -> None:
    monkeypatch.setattr(settings, "openai_premium_daily_token_limit", premium_limit)
    ctx = AiUsageContext(store=_store(openai_premium=premium_used),
                         provider_preference="balanced_premium")
    assert ctx.route(TASK_SYNTHESIS) == [BUCKET_OPENAI_BULK, BUCKET_GEMINI_FREE]
    assert ctx.route(TASK_REPAIR) == [BUCKET_OPENAI_BULK]


def test_exhausted_and_unaffordable_buckets_are_skipped(
    all_keys: None, monkeypatch: pytest.MonkeyPatch
) -> None:
    ctx = AiUsageContext(store=_store(openai_bulk=1_800_000))
    assert ctx.route(TASK_SYNTHESIS) == [BUCKET_GEMINI_FREE]
    # LOW but (threshold - used) = 30k < 40k estimate -> cannot afford a run
    ctx2 = AiUsageContext(store=_store(openai_bulk=1_770_000))
    assert ctx2.statuses()[BUCKET_OPENAI_BULK].status == "LOW"
    assert ctx2.route(TASK_SYNTHESIS) == [BUCKET_GEMINI_FREE]
    # Unconfigured Gemini is never a candidate
    monkeypatch.setattr(settings, "gemini_api_key", "")
    ctx3 = AiUsageContext(store=_store(openai_bulk=1_800_000))
    assert ctx3.route(TASK_SYNTHESIS) == []
    assert ctx3.route(TASK_RECIPE_RESEARCH) == []


def test_non_strict_guard_keeps_calling_bulk_after_limit(
    all_keys: None, monkeypatch: pytest.MonkeyPatch
) -> None:
    monkeypatch.setattr(settings, "ai_strict_free_tier_guard", False)
    monkeypatch.setattr(settings, "gemini_api_key", "")
    ctx = AiUsageContext(store=_store(openai_bulk=5_000_000))
    assert ctx.strict is False
    assert ctx.route(TASK_SYNTHESIS) == [BUCKET_OPENAI_BULK]


# ---------------------------------------------------------------------------
# Reservations under a process-wide lock
# ---------------------------------------------------------------------------


def test_concurrent_reservations_never_exceed_safe_limit(
    all_keys: None, monkeypatch: pytest.MonkeyPatch
) -> None:
    monkeypatch.setattr(settings, "openai_bulk_daily_token_limit", 200_000)  # safe 180k
    ctx = AiUsageContext(store=MemoryUsageStore())
    results: list[object] = []
    barrier = threading.Barrier(10)

    def worker() -> None:
        barrier.wait()
        results.append(ctx.reserve(BUCKET_OPENAI_BULK))

    threads = [threading.Thread(target=worker) for _ in range(10)]
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    granted = [r for r in results if r is not None]
    assert len(granted) == 4  # 4 x 40k = 160k <= 180k, 5th would need 200k
    for r in granted:
        ctx.release(r)  # type: ignore[arg-type]
    assert ctx.reserve(BUCKET_OPENAI_BULK) is not None


def test_gemini_search_reservation_respects_search_limit(
    all_keys: None, monkeypatch: pytest.MonkeyPatch
) -> None:
    monkeypatch.setattr(settings, "gemini_daily_search_limit", 1)
    ctx = AiUsageContext(store=MemoryUsageStore())
    first = ctx.reserve(BUCKET_GEMINI_FREE, with_search=True)
    assert first is not None
    assert ctx.reserve(BUCKET_GEMINI_FREE, with_search=True) is None
    ctx.release(first)
    assert ctx.search_available() is True


# ---------------------------------------------------------------------------
# Strict guard pre-check & helpers
# ---------------------------------------------------------------------------


def test_pre_check_raises_429_with_details(all_keys: None) -> None:
    store = _store(openai_bulk=1_900_000)
    for _ in range(18):
        store.add(UsageEntry(provider=BUCKET_GEMINI_FREE, model_name="g",
                             task_role=TASK_SYNTHESIS, total_tokens=1))
    with pytest.raises(AppError) as exc_info:
        ensure_free_quota_available(store, None)
    err = exc_info.value
    assert err.status_code == 429
    assert err.code == "AI_FREE_QUOTA_EXHAUSTED"
    assert "추천 횟수는 차감되지 않았습니다" in err.message
    d = err.details
    assert d["exhausted_buckets"] == ["openai_bulk", "gemini_free"]
    assert d["strict_free_tier_guard"] is True
    assert d["provider_preference"] == "auto"
    assert d["quota_consumed"] is False
    statuses = {s.bucket: s for s in get_quota_statuses(store)}
    earliest = min(statuses["openai_bulk"].resets_at, statuses["gemini_free"].resets_at)
    assert d["resets_at"] == earliest.isoformat().replace("+00:00", "Z")


def test_pre_check_skips_when_nothing_configured_or_not_strict(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    monkeypatch.setattr(settings, "openai_api_key", "")
    monkeypatch.setattr(settings, "gemini_api_key", "")
    ensure_free_quota_available(MemoryUsageStore(), "auto")  # AI_NOT_CONFIGURED path later
    monkeypatch.setattr(settings, "openai_api_key", "sk-test")
    monkeypatch.setattr(settings, "ai_strict_free_tier_guard", False)
    ensure_free_quota_available(_store(openai_bulk=9_999_999), "auto")


def test_strict_guard_filters_non_free_fallback_models(
    monkeypatch: pytest.MonkeyPatch, caplog: pytest.LogCaptureFixture
) -> None:
    monkeypatch.setattr(settings, "openai_fallback_models", "gpt-4.1-mini,gpt-6-luna,gpt-4o")
    monkeypatch.setattr(settings, "ai_strict_free_tier_guard", True)
    with caplog.at_level("WARNING", logger=ai_quota.logger.name):
        assert effective_openai_fallback_models() == ["gpt-6-luna"]
    assert "gpt-4.1-mini" in caplog.text
    monkeypatch.setattr(settings, "ai_strict_free_tier_guard", False)
    assert effective_openai_fallback_models() == ["gpt-4.1-mini", "gpt-6-luna", "gpt-4o"]


def test_resolve_provider_preference_and_request_validation(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    assert resolve_provider_preference("gemini_free") == "gemini_free"
    monkeypatch.setattr(settings, "ai_routing_strategy", "balanced_premium")
    assert resolve_provider_preference(None) == "balanced_premium"
    monkeypatch.setattr(settings, "ai_routing_strategy", "nonsense")
    assert resolve_provider_preference(None) == "auto"
    assert MenuRecommendationRequest().provider_preference is None
    assert MenuRecommendationRequest(provider_preference="openai_bulk").provider_preference == (
        "openai_bulk"
    )
    with pytest.raises(ValidationError):
        MenuRecommendationRequest(provider_preference="gpt-6-luna")


def test_summarize_entries_groups_in_first_call_order() -> None:
    t0 = datetime(2026, 12, 8, 11, tzinfo=UTC)
    entries = [
        UsageEntry(provider="openai_bulk", model_name="gpt-5.6-luna", task_role=TASK_SYNTHESIS,
                   input_tokens=13100, output_tokens=3350, total_tokens=16450,
                   created_at=t0 + timedelta(seconds=5)),
        UsageEntry(provider="gemini_free", model_name="gemini-3.8-flash",
                   task_role=TASK_RECIPE_RESEARCH, input_tokens=2000, output_tokens=600,
                   total_tokens=2600, search_calls=1, created_at=t0),
        UsageEntry(provider="gemini_free", model_name="gemini-3.8-flash",
                   task_role=TASK_RECIPE_RESEARCH, input_tokens=1820, output_tokens=610,
                   total_tokens=2430, search_calls=1, created_at=t0 + timedelta(seconds=1)),
    ]
    summary = summarize_entries(entries)
    assert summary.total_tokens == 21480
    assert summary.input_tokens == 16920
    assert summary.output_tokens == 4560
    assert summary.search_calls == 2
    assert summary.models_used == ["gemini-3.8-flash", "gpt-5.6-luna"]
    assert [(b.task_role, b.request_count) for b in summary.breakdown] == [
        (TASK_RECIPE_RESEARCH, 2), (TASK_SYNTHESIS, 1)
    ]
    assert summary.breakdown[0].total_tokens == 5030


def test_context_record_defaults_total_and_persists(all_keys: None) -> None:
    store = MemoryUsageStore()
    ctx = AiUsageContext(store=store, household_id=7, recommendation_id=42)
    entry = ctx.record(provider=BUCKET_OPENAI_BULK, model_name="gpt-5.6-luna",
                       task_role=TASK_SYNTHESIS, input_tokens=100, output_tokens=20)
    assert entry.total_tokens == 120
    assert store.entries[0].household_id == 7
    assert store.entries[0].recommendation_id == 42
    assert ctx.statuses()[BUCKET_OPENAI_BULK].tokens_used == 120
