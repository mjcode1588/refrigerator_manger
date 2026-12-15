"""Phase 24 integration tests: /status & /usage contracts, free-quota 429, ai_usage_logs."""

from __future__ import annotations

from datetime import UTC, datetime, timedelta
from typing import Any

import pytest
from fastapi.testclient import TestClient
from langchain_core.messages import AIMessage
from sqlalchemy import Engine, func, select
from sqlalchemy.orm import sessionmaker

from app.core.config import settings
from app.db.models import AiUsageLog, MenuRecommendation
from app.schemas.menu_recommendation import (
    AvailableIngredient,
    MenuRecommendationAgentOutput,
    RecommendedMenu,
)
from app.services import menu_agent
from app.services.ai_quota import cleanup_expired_ai_usage_logs
from app.services.gemini_client import GeminiResult

QUOTA_KEYS = {
    "bucket", "label", "model_name", "configured", "token_limit", "tokens_used",
    "tokens_remaining", "token_usage_percent", "request_limit", "requests_used",
    "requests_remaining", "search_limit", "searches_used", "searches_remaining",
    "status", "resets_at",
}
SUMMARY_KEYS = {
    "total_tokens", "input_tokens", "output_tokens", "search_calls", "models_used", "breakdown"
}
BREAKDOWN_KEYS = {
    "provider", "model_name", "task_role", "request_count", "input_tokens",
    "output_tokens", "total_tokens", "search_calls",
}


def _login(client: TestClient, nickname: str, email: str) -> dict[str, str]:
    tokens = client.post(
        "/api/v1/auth/dev-login", json={"nickname": nickname, "email": email}
    ).json()
    return {"Authorization": f"Bearer {tokens['access_token']}"}


def _household(client: TestClient, headers: dict[str, str], name: str) -> int:
    return client.post(
        "/api/v1/households",
        json={"name": name, "create_default_locations": True},
        headers=headers,
    ).json()["id"]


def _seed(
    engine: Engine,
    *,
    provider: str,
    total_tokens: int,
    household_id: int | None = None,
    recommendation_id: int | None = None,
    model_name: str = "gpt-5.6-luna",
    task_role: str = "SYNTHESIS",
    input_tokens: int = 0,
    output_tokens: int = 0,
    search_calls: int = 0,
    created_at: datetime | None = None,
) -> None:
    session = sessionmaker(bind=engine)()
    try:
        session.add(
            AiUsageLog(
                household_id=household_id,
                recommendation_id=recommendation_id,
                provider=provider,
                model_name=model_name,
                task_role=task_role,
                input_tokens=input_tokens,
                output_tokens=output_tokens,
                total_tokens=total_tokens,
                search_calls=search_calls,
                created_at=created_at or datetime.now(UTC),
            )
        )
        session.commit()
    finally:
        session.close()


def _count_logs(engine: Engine) -> int:
    session = sessionmaker(bind=engine)()
    try:
        return int(session.execute(select(func.count(AiUsageLog.id))).scalar_one())
    finally:
        session.close()


@pytest.fixture()
def base(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(settings, "rate_limit_enabled", False)
    monkeypatch.setattr(settings, "ai_menu_daily_limit_per_household", 1)
    monkeypatch.setattr(settings, "ai_strict_free_tier_guard", True)
    monkeypatch.setattr(settings, "ai_routing_strategy", "auto")
    monkeypatch.setattr(settings, "daiso_mcp_enabled", False)
    monkeypatch.setattr(settings, "openai_fallback_models", "gpt-4.1-mini,gpt-4o-mini")


@pytest.fixture()
def live_keys(monkeypatch: pytest.MonkeyPatch, base: None) -> None:
    monkeypatch.setattr(settings, "ai_menu_mode", "live")
    monkeypatch.setattr(settings, "ai_menu_pipeline", "fast")
    monkeypatch.setattr(settings, "openai_api_key", "sk-test")
    monkeypatch.setattr(settings, "gemini_api_key", "gm-test")


def _menu_output() -> MenuRecommendationAgentOutput:
    return MenuRecommendationAgentOutput(
        resolved_region="대한민국",
        menus=[
            RecommendedMenu(
                title="두부조림",
                summary="간단 반찬",
                recipe_url="https://www.10000recipe.com/recipe/2",
                available_ingredients=[AvailableIngredient(name="두부")],
            )
        ],
    )


def _install_fake_llms(monkeypatch: pytest.MonkeyPatch, *, openai_error: Exception | None = None):
    calls: dict[str, int] = {"openai": 0, "gemini": 0}

    def fake_openai(model_name: str, system_prompt: str, user_prompt: str, *,
                    on_message: Any = None) -> Any:
        calls["openai"] += 1
        if on_message is not None:
            on_message(AIMessage(content="", usage_metadata={
                "input_tokens": 13100, "output_tokens": 3350, "total_tokens": 16450}))
        if openai_error is not None:
            raise openai_error
        return _menu_output()

    class FakeGemini:
        def __init__(self, *a: Any, **k: Any) -> None:
            pass

        def generate(self, prompt: str, *, system_instruction: str | None = None,
                     use_search: bool = False, response_schema: Any = None,
                     on_usage: Any = None, deadline: Any = None) -> GeminiResult:
            calls["gemini"] += 1
            if response_schema is not None:
                from app.services.gemini_client import GeminiError
                raise GeminiError("Gemini HTTP 429", status_code=429, quota_exhausted=True)
            result = GeminiResult(text="검색 결과", model_name="gemini-3.8-flash",
                                  input_tokens=1910, output_tokens=605, total_tokens=2515,
                                  search_calls=1, has_usage=True)
            if on_usage:
                on_usage(result)
            return result

    monkeypatch.setattr(menu_agent, "_invoke_structured_model", fake_openai)
    monkeypatch.setattr(menu_agent, "GeminiClient", FakeGemini)
    return calls


# ---------------------------------------------------------------------------
# /status
# ---------------------------------------------------------------------------


def test_status_extended_fields_unconfigured(
    client: TestClient, base: None, monkeypatch: pytest.MonkeyPatch
) -> None:
    monkeypatch.setattr(settings, "ai_menu_mode", "stub")
    monkeypatch.setattr(settings, "openai_api_key", "")
    headers = _login(client, "상태", "p24-status@example.com")
    hh_id = _household(client, headers, "상태집")
    body = client.get(
        f"/api/v1/households/{hh_id}/menu-recommendations/status", headers=headers
    ).json()
    # legacy fields preserved
    for key in ("ai_menu_mode", "pipeline_mode", "api_key_configured", "daiso_mcp_enabled",
                "daily_limit", "used_today", "remaining_today", "resets_at",
                "today_recommendation_id"):
        assert key in body
    assert body["openai_model"] == "gpt-5.6-luna"
    assert body["fallback_models"] == []  # strict guard drops non-free fallbacks
    assert body["routing_strategy"] == "auto"
    assert body["strict_free_tier_guard"] is True
    assert body["active_providers"] == []
    assert [q["bucket"] for q in body["quotas"]] == ["openai_bulk", "openai_premium", "gemini_free"]
    for q in body["quotas"]:
        assert set(q) == QUOTA_KEYS
        assert q["status"] == "UNCONFIGURED"
    assert "sk-" not in str(body) and "api_key\"" not in str(body)


def test_status_aggregates_server_wide_usage(
    client: TestClient, sqlite_engine: Engine, live_keys: None
) -> None:
    headers = _login(client, "집계", "p24-agg@example.com")
    hh_id = _household(client, headers, "집계집")
    other = _household(client, _login(client, "남", "p24-other@example.com"), "남의집")
    _seed(sqlite_engine, provider="openai_bulk", total_tokens=100_000, household_id=hh_id)
    _seed(sqlite_engine, provider="openai_bulk", total_tokens=84_320, household_id=other)
    _seed(sqlite_engine, provider="openai_premium", total_tokens=205_000,
          model_name="gpt-6-luna")
    _seed(sqlite_engine, provider="gemini_free", total_tokens=30_120, search_calls=4,
          model_name="gemini-3.8-flash", task_role="RECIPE_RESEARCH")
    # yesterday's usage (outside reset period) is ignored
    _seed(sqlite_engine, provider="openai_bulk", total_tokens=999_999,
          created_at=datetime.now(UTC) - timedelta(days=2))

    body = client.get(
        f"/api/v1/households/{hh_id}/menu-recommendations/status", headers=headers
    ).json()
    bulk, premium, gemini = body["quotas"]
    assert bulk["tokens_used"] == 184_320
    assert bulk["tokens_remaining"] == 1_815_680
    assert bulk["token_usage_percent"] == 9.2
    assert bulk["requests_used"] == 2 and bulk["request_limit"] is None
    assert bulk["status"] == "AVAILABLE"
    assert premium["status"] == "LOW" and premium["token_usage_percent"] == 82.0
    assert gemini["requests_used"] == 1 and gemini["requests_remaining"] == 19
    assert gemini["searches_used"] == 4 and gemini["searches_remaining"] == 16
    assert body["active_providers"] == ["openai_bulk", "openai_premium", "gemini_free"]
    assert bulk["resets_at"].endswith("Z") or "+00:00" in bulk["resets_at"]


# ---------------------------------------------------------------------------
# 429 AI_FREE_QUOTA_EXHAUSTED
# ---------------------------------------------------------------------------


def test_pre_check_429_before_reservation_without_quota(
    client: TestClient, sqlite_engine: Engine, live_keys: None, monkeypatch: pytest.MonkeyPatch
) -> None:
    calls = _install_fake_llms(monkeypatch)
    headers = _login(client, "소진", "p24-exhausted@example.com")
    hh_id = _household(client, headers, "소진집")
    _seed(sqlite_engine, provider="openai_bulk", total_tokens=1_900_000)
    for _ in range(18):
        _seed(sqlite_engine, provider="gemini_free", total_tokens=10,
              model_name="gemini-3.8-flash")

    res = client.post(
        f"/api/v1/households/{hh_id}/menu-recommendations",
        json={"servings": 2},
        headers=headers,
    )
    assert res.status_code == 429
    err = res.json()["error"]
    assert err["code"] == "AI_FREE_QUOTA_EXHAUSTED"
    assert set(err["details"]) == {
        "exhausted_buckets", "strict_free_tier_guard", "provider_preference",
        "resets_at", "quota_consumed",
    }
    assert err["details"]["exhausted_buckets"] == ["openai_bulk", "gemini_free"]
    assert err["details"]["quota_consumed"] is False
    assert calls == {"openai": 0, "gemini": 0}
    # no RUNNING record created, daily quota untouched
    listed = client.get(f"/api/v1/households/{hh_id}/menu-recommendations", headers=headers)
    assert listed.json() == []
    st = client.get(
        f"/api/v1/households/{hh_id}/menu-recommendations/status", headers=headers
    ).json()
    assert st["used_today"] == 0 and st["remaining_today"] == 1


def test_check_order_daily_limit_before_free_quota(
    client: TestClient, sqlite_engine: Engine, base: None, monkeypatch: pytest.MonkeyPatch
) -> None:
    monkeypatch.setattr(settings, "ai_menu_mode", "stub")
    headers = _login(client, "순서", "p24-order@example.com")
    hh_id = _household(client, headers, "순서집")
    assert client.post(
        f"/api/v1/households/{hh_id}/menu-recommendations", json={}, headers=headers
    ).status_code == 201

    monkeypatch.setattr(settings, "ai_menu_mode", "live")
    monkeypatch.setattr(settings, "openai_api_key", "sk-test")
    _seed(sqlite_engine, provider="openai_bulk", total_tokens=1_900_000)
    res = client.post(
        f"/api/v1/households/{hh_id}/menu-recommendations", json={}, headers=headers
    )
    assert res.status_code == 429
    assert res.json()["error"]["code"] == "AI_DAILY_LIMIT_REACHED"
    # 400 validation precedes both 429s
    bad = client.post(
        f"/api/v1/households/{hh_id}/menu-recommendations",
        json={"selected_item_ids": [999_999]},
        headers=headers,
    )
    assert bad.status_code == 400


def test_mid_run_exhaustion_marks_failed_without_quota_and_keeps_usage_rows(
    client: TestClient, sqlite_engine: Engine, live_keys: None, monkeypatch: pytest.MonkeyPatch
) -> None:
    _install_fake_llms(
        monkeypatch,
        openai_error=RuntimeError("RateLimitError: Error code: 429 - insufficient_quota"),
    )
    headers = _login(client, "중간소진", "p24-midrun@example.com")
    hh_id = _household(client, headers, "중간집")

    res = client.post(
        f"/api/v1/households/{hh_id}/menu-recommendations", json={}, headers=headers
    )
    assert res.status_code == 429
    assert res.json()["error"]["code"] == "AI_FREE_QUOTA_EXHAUSTED"
    history = client.get(
        f"/api/v1/households/{hh_id}/menu-recommendations", headers=headers
    ).json()
    assert history[0]["status"] == "FAILED"
    assert history[0]["error_code"] == "AI_FREE_QUOTA_EXHAUSTED"
    # usage of calls made before failing is still recorded and summarized
    assert history[0]["usage_summary"]["total_tokens"] > 0
    assert _count_logs(sqlite_engine) >= 3
    st = client.get(
        f"/api/v1/households/{hh_id}/menu-recommendations/status", headers=headers
    ).json()
    assert st["used_today"] == 0

    async_res = client.post(
        f"/api/v1/households/{hh_id}/menu-recommendations?async_mode=true",
        json={},
        headers=headers,
    )
    assert async_res.status_code == 201
    detail = client.get(
        f"/api/v1/households/{hh_id}/menu-recommendations/{async_res.json()['id']}",
        headers=headers,
    ).json()
    assert detail["status"] == "FAILED"
    assert detail["error_code"] == "AI_FREE_QUOTA_EXHAUSTED"


# ---------------------------------------------------------------------------
# Successful live run -> ai_usage_logs -> usage_summary, /usage
# ---------------------------------------------------------------------------


def test_live_run_records_usage_and_exposes_usage_summary_and_usage_endpoint(
    client: TestClient, sqlite_engine: Engine, live_keys: None, monkeypatch: pytest.MonkeyPatch
) -> None:
    _install_fake_llms(monkeypatch)
    headers = _login(client, "엄마", "p24-live@example.com")
    hh_id = _household(client, headers, "라이브집")
    outsider = _login(client, "외부", "p24-outsider@example.com")
    other_hh = _household(client, outsider, "외부집")

    res = client.post(
        f"/api/v1/households/{hh_id}/menu-recommendations",
        json={"servings": 2, "provider_preference": "openai_bulk"},
        headers=headers,
    )
    assert res.status_code == 201, res.text
    body = res.json()
    assert body["model_name"] == "gpt-5.6-luna"
    summary = body["usage_summary"]
    assert set(summary) == SUMMARY_KEYS
    assert summary["models_used"] == ["gemini-3.8-flash", "gpt-5.6-luna"]
    assert summary["search_calls"] == 2
    assert summary["total_tokens"] == 2515 * 2 + 16450
    assert summary["input_tokens"] + summary["output_tokens"] == summary["total_tokens"]
    roles = [(b["provider"], b["task_role"], b["request_count"]) for b in summary["breakdown"]]
    assert roles == [
        ("gemini_free", "RECIPE_RESEARCH", 1),
        ("gemini_free", "PRICE_RESEARCH", 1),
        ("openai_bulk", "SYNTHESIS", 1),
    ]
    for entry in summary["breakdown"]:
        assert set(entry) == BREAKDOWN_KEYS

    detail = client.get(
        f"/api/v1/households/{hh_id}/menu-recommendations/{body['id']}", headers=headers
    ).json()
    assert detail["usage_summary"] == summary

    usage = client.get(
        f"/api/v1/households/{hh_id}/menu-recommendations/usage", headers=headers
    )
    assert usage.status_code == 200
    u = usage.json()
    assert set(u) == {
        "routing_strategy", "strict_free_tier_guard", "quota_reset_timezone",
        "resets_at", "quotas", "recent_runs",
    }
    assert u["quota_reset_timezone"] == "UTC"
    assert [q["bucket"] for q in u["quotas"]] == ["openai_bulk", "openai_premium", "gemini_free"]
    assert u["quotas"][0]["tokens_used"] == 16450
    assert u["quotas"][2]["searches_used"] == 2
    earliest = min(q["resets_at"] for q in u["quotas"])
    assert u["resets_at"] == earliest
    run = u["recent_runs"][0]
    assert set(run) == {
        "recommendation_id", "status", "provider_preference", "requested_by_nickname",
        "created_at", "usage_summary",
    }
    assert run["recommendation_id"] == body["id"]
    assert run["provider_preference"] == "openai_bulk"
    assert run["requested_by_nickname"] == "엄마"
    assert run["usage_summary"]["breakdown"] == summary["breakdown"]

    # household isolation: other household sees no runs but the same server-wide quotas
    other_usage = client.get(
        f"/api/v1/households/{other_hh}/menu-recommendations/usage", headers=outsider
    ).json()
    assert other_usage["recent_runs"] == []
    assert other_usage["quotas"][0]["tokens_used"] == 16450
    forbidden = client.get(
        f"/api/v1/households/{hh_id}/menu-recommendations/usage", headers=outsider
    )
    assert forbidden.status_code == 403


def test_usage_endpoint_limit_validation_and_default_preference(
    client: TestClient, base: None, monkeypatch: pytest.MonkeyPatch
) -> None:
    monkeypatch.setattr(settings, "ai_menu_mode", "stub")
    monkeypatch.setattr(settings, "ai_menu_daily_limit_per_household", 5)
    headers = _login(client, "리밋", "p24-limit@example.com")
    hh_id = _household(client, headers, "리밋집")
    for pref in (None, "gemini_free"):
        payload: dict[str, Any] = {} if pref is None else {"provider_preference": pref}
        assert client.post(
            f"/api/v1/households/{hh_id}/menu-recommendations", json=payload, headers=headers
        ).status_code == 201
    bad_pref = client.post(
        f"/api/v1/households/{hh_id}/menu-recommendations",
        json={"provider_preference": "gpt-6-luna"},
        headers=headers,
    )
    assert bad_pref.status_code == 422

    url = f"/api/v1/households/{hh_id}/menu-recommendations/usage"
    assert client.get(f"{url}?limit=0", headers=headers).status_code == 422
    assert client.get(f"{url}?limit=51", headers=headers).status_code == 422
    runs = client.get(f"{url}?limit=1", headers=headers).json()["recent_runs"]
    assert len(runs) == 1
    runs = client.get(url, headers=headers).json()["recent_runs"]
    assert [r["provider_preference"] for r in runs] == ["gemini_free", "auto"]
    # stub mode has no LLM calls -> zero usage summary
    assert runs[0]["usage_summary"] == {
        "total_tokens": 0, "input_tokens": 0, "output_tokens": 0,
        "search_calls": 0, "models_used": [], "breakdown": [],
    }


def test_legacy_request_context_without_preference_reports_auto(
    client: TestClient, sqlite_engine: Engine, base: None, monkeypatch: pytest.MonkeyPatch
) -> None:
    monkeypatch.setattr(settings, "ai_menu_mode", "stub")
    headers = _login(client, "레거시", "p24-legacy@example.com")
    hh_id = _household(client, headers, "레거시집")
    rec_id = client.post(
        f"/api/v1/households/{hh_id}/menu-recommendations", json={}, headers=headers
    ).json()["id"]
    session = sessionmaker(bind=sqlite_engine)()
    try:
        row = session.get(MenuRecommendation, rec_id)
        assert row is not None
        row.request_context_json = '{"servings": 2}'
        session.commit()
    finally:
        session.close()
    runs = client.get(
        f"/api/v1/households/{hh_id}/menu-recommendations/usage", headers=headers
    ).json()["recent_runs"]
    assert runs[0]["provider_preference"] == "auto"


def test_usage_log_retention_cleanup(sqlite_engine: Engine) -> None:
    _seed(sqlite_engine, provider="openai_bulk", total_tokens=1,
          created_at=datetime.now(UTC) - timedelta(days=91))
    _seed(sqlite_engine, provider="openai_bulk", total_tokens=1)
    session = sessionmaker(bind=sqlite_engine)()
    try:
        assert cleanup_expired_ai_usage_logs(session, retention_days=90) == 1
    finally:
        session.close()
    assert _count_logs(sqlite_engine) == 1
