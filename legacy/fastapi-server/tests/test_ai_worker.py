"""Phase 26: Python AI worker (`app.worker`) — token auth, forced bucket, usage snapshot,
error format with `details.usage` (docs/03-features/05-ai-menu-recommendation.md 2.6)."""

from __future__ import annotations

import logging
import os
import subprocess
import sys
import time
from pathlib import Path
from typing import Any

import httpx
import pytest
from fastapi.testclient import TestClient
from langchain_core.messages import AIMessage
from langchain_core.outputs import ChatGeneration, LLMResult

from app.core.config import settings
from app.schemas.menu_recommendation import (
    AvailableIngredient,
    MenuRecommendationAgentOutput,
    MissingIngredient,
    RecommendedMenu,
)
from app.services import menu_agent, menu_graph
from app.services.ai_quota import (
    BUCKET_GEMINI_FREE,
    BUCKET_OPENAI_BULK,
    BUCKET_OPENAI_PREMIUM,
    DEADLINE_CALL_BUFFER_SECONDS,
    MIN_CALL_TIMEOUT_SECONDS,
    SEARCH_EXHAUSTED_NOTICE,
    AiUsageContext,
    MemoryUsageStore,
    WorkerDeadlineExceeded,
    deadline_call_timeout,
    period_bounds,
)
from app.services.daiso_mcp_client import DaisoMcpClient
from app.services.gemini_client import GeminiClient, GeminiError, GeminiResult
from app.worker import (
    REQUEST_ID_HEADER,
    SNAPSHOT_MODEL_NAME,
    TOKEN_HEADER,
    WORKER_PATH,
    BucketUsageTotals,
    WorkerRequest,
    create_app,
    is_loopback_host,
    run_deepagents,
    seed_usage_store,
)

TOKEN = "worker-token-for-tests-0123456789abcdef"
HEADERS = {TOKEN_HEADER: TOKEN}


def _inventory() -> list[dict[str, Any]]:
    return [
        {"id": 101, "name": "돼지고기 앞다리살", "category": "MEAT_FISH", "quantity": 1.0,
         "unit": "팩", "days_until_expiry": 1, "memo": None},
        {"id": 102, "name": "배추김치", "category": "FRESH", "quantity": 0.5,
         "unit": "포기", "days_until_expiry": 7, "memo": "냉장실"},
    ]


def _agent_output() -> MenuRecommendationAgentOutput:
    return MenuRecommendationAgentOutput(
        resolved_region="서울 마포구",
        menus=[
            RecommendedMenu(
                title="돼지고기 김치찌개",
                summary="얼큰한 찌개",
                recipe_url="https://www.10000recipe.com/recipe/1",
                youtube_url="https://www.youtube.com/watch?v=dQw4w9WgXcQ",
                available_ingredients=[
                    AvailableIngredient(name="돼지고기 앞다리살", matched_item_id=101),
                    AvailableIngredient(name="배추김치", matched_item_id=102),
                ],
            )
        ],
    )


def _payload(**overrides: Any) -> dict[str, Any]:
    body: dict[str, Any] = {
        "inventory": _inventory(),
        "request": {"servings": 2, "fridge_only": False},
        "resolved_region": "서울 마포구",
        "preferred_marts": "이마트,GS25",
        "bucket": "openai_bulk",
        "provider_preference": "auto",
        "strict": True,
        "usage_totals": {
            "openai_bulk": {"tokens": 0, "requests": 0, "searches": 0},
            "openai_premium": {"tokens": 0, "requests": 0, "searches": 0},
            "gemini_free": {"tokens": 0, "requests": 0, "searches": 0},
        },
        "household_id": 1,
        "recommendation_id": 10,
    }
    body.update(overrides)
    return body


def _llm_end(llm: Any, total: int = 3500) -> None:
    """Simulate one SUPERVISOR LLM call through the usage callback attached to ChatOpenAI."""
    message = AIMessage(
        content="ok",
        usage_metadata={"input_tokens": total - 500, "output_tokens": 500, "total_tokens": total},
    )
    llm.callbacks[0].on_llm_end(LLMResult(generations=[[ChatGeneration(message=message)]]))


class _Supervisor:
    def __init__(self, captured: dict[str, Any], action: Any = None) -> None:
        self.captured = captured
        self.action = action

    def invoke(self, payload: dict[str, Any], config: Any = None) -> Any:
        self.captured["prompt"] = payload["messages"][0]["content"]
        _llm_end(self.captured["llm"])
        if self.action is not None:
            self.action(self.captured)
        return {"structured_response": _agent_output()}


def _pinned_deep_route(*_a: Any, **_k: Any) -> menu_graph.Route:
    return menu_graph.Route(
        menu_graph.TIER_DEEP, "테스트 고정", price_research=True, allowed=(menu_graph.TIER_DEEP,)
    )


@pytest.fixture()
def worker_env(monkeypatch: pytest.MonkeyPatch) -> dict[str, Any]:
    monkeypatch.setattr(settings, "app_env", "local")
    monkeypatch.setattr(settings, "py_ai_worker_token", TOKEN)
    monkeypatch.setattr(settings, "openai_api_key", "sk-test-dummy")
    monkeypatch.setattr(settings, "gemini_api_key", "")
    monkeypatch.setattr(settings, "daiso_mcp_enabled", False)
    monkeypatch.setattr(settings, "ai_strict_free_tier_guard", True)
    monkeypatch.setattr(settings, "ai_menu_youtube_verify_enabled", True)
    captured: dict[str, Any] = {"action": None}

    def fake_build(**kwargs: Any) -> Any:
        captured.update(kwargs)
        return _Supervisor(captured, captured["action"])

    monkeypatch.setattr(menu_agent, "build_menu_supervisor", fake_build)
    # Phase 148: 이 파일은 deep(DeepAgents 감독 에이전트) 등급 경로를 검사한다 — 결정 규칙은
    # tests/test_phase148_worker_route.py
    monkeypatch.setattr(menu_graph, "decide_route", _pinned_deep_route)

    def no_oembed(*_a: Any, **_k: Any) -> Any:
        raise AssertionError("worker must not call YouTube oEmbed")

    monkeypatch.setattr(menu_agent, "fetch_youtube_oembed", no_oembed)
    return captured


@pytest.fixture()
def worker_client(worker_env: dict[str, Any]) -> TestClient:
    with TestClient(create_app()) as client:
        yield client


# ---------------------------------------------------------------------------
# Health & token auth
# ---------------------------------------------------------------------------


def test_healthz_without_token(worker_client: TestClient) -> None:
    res = worker_client.get("/healthz")
    assert res.status_code == 200
    assert res.json() == {"status": "ok"}


@pytest.mark.parametrize("headers", [{}, {TOKEN_HEADER: "wrong"}, {TOKEN_HEADER: ""}])
def test_wrong_or_missing_token_is_401(
    worker_client: TestClient, worker_env: dict[str, Any], headers: dict[str, str]
) -> None:
    res = worker_client.post(WORKER_PATH, json=_payload(), headers=headers)
    assert res.status_code == 401
    assert res.json()["error"]["code"] == "WORKER_UNAUTHORIZED"
    assert "llm" not in worker_env  # pipeline never started


def test_token_checked_before_body_validation(worker_client: TestClient) -> None:
    res = worker_client.post(WORKER_PATH, content=b"not-json", headers={TOKEN_HEADER: "x"})
    assert res.status_code == 401


def test_production_without_token_fails_startup_and_rejects(
    worker_env: dict[str, Any], monkeypatch: pytest.MonkeyPatch
) -> None:
    monkeypatch.setattr(settings, "py_ai_worker_token", "  ")
    monkeypatch.setattr(settings, "app_env", "production")
    with pytest.raises(RuntimeError, match="PY_AI_WORKER_TOKEN"):
        with TestClient(create_app()):
            pass
    # lifespan 미실행(설정이 런타임에 비워진 경우)에도 모든 요청 거부
    res = TestClient(create_app()).post(WORKER_PATH, json=_payload())
    assert res.status_code == 503
    assert res.json()["error"]["code"] == "WORKER_TOKEN_NOT_CONFIGURED"


@pytest.mark.parametrize("host", ["127.0.0.1", "127.0.0.2", "::1", "localhost"])
def test_local_without_token_accepts_loopback_clients(
    worker_env: dict[str, Any], monkeypatch: pytest.MonkeyPatch, host: str
) -> None:
    monkeypatch.setattr(settings, "py_ai_worker_token", "")
    with TestClient(create_app(), client=(host, 50000)) as client:
        res = client.post(WORKER_PATH, json=_payload())
    assert res.status_code == 200, res.text


@pytest.mark.parametrize("host", ["testclient", "192.168.0.5", "172.18.0.3", "10.0.0.1"])
def test_local_without_token_rejects_non_loopback_clients(
    worker_env: dict[str, Any], monkeypatch: pytest.MonkeyPatch, host: str
) -> None:
    """Phase 87: 토큰이 없으면 로컬에서도 루프백 요청만 허용(같은 네트워크의 다른 기기 차단)."""
    monkeypatch.setattr(settings, "py_ai_worker_token", "")
    with TestClient(create_app(), client=(host, 50000)) as client:
        res = client.post(WORKER_PATH, json=_payload())
    assert res.status_code == 401
    error = res.json()["error"]
    assert error["code"] == "WORKER_UNAUTHORIZED"
    assert error["details"]["usage"] == []
    assert "llm" not in worker_env


def test_is_loopback_host() -> None:
    for host in ("127.0.0.1", "127.1.2.3", "::1", "[::1]", "::ffff:127.0.0.1", "LOCALHOST"):
        assert is_loopback_host(host), host
    for host in (None, "", "testclient", "0.0.0.0", "192.168.1.1", "::ffff:10.0.0.1",
                 "localhost.example.com"):
        assert not is_loopback_host(host), host


def test_token_still_required_from_loopback_when_configured(worker_env: dict[str, Any]) -> None:
    with TestClient(create_app(), client=("127.0.0.1", 50000)) as client:
        res = client.post(WORKER_PATH, json=_payload())
    assert res.status_code == 401


def test_validation_error_uses_error_format(worker_client: TestClient) -> None:
    res = worker_client.post(WORKER_PATH, json=_payload(bucket="unknown"), headers=HEADERS)
    assert res.status_code == 422
    error = res.json()["error"]
    assert error["code"] == "VALIDATION_ERROR"
    assert error["details"]["errors"]


# ---------------------------------------------------------------------------
# Happy path & forced bucket
# ---------------------------------------------------------------------------


def test_success_returns_output_usage_and_synthesis_model(
    worker_client: TestClient, worker_env: dict[str, Any]
) -> None:
    res = worker_client.post(
        WORKER_PATH,
        json=_payload(request={"servings": 2, "latitude": 37.55, "longitude": 126.9}),
        headers=HEADERS,
    )
    assert res.status_code == 200, res.text
    body = res.json()
    # Phase 241: 실행 요약 `trace`(수치만, 선택 항목)가 응답에 더해졌다
    assert set(body) == {"output", "synthesis_model", "usage", "notices", "route", "trace"}
    assert body["route"] == {
        "tier": "deep", "reason": "테스트 고정", "decided_by": "rules", "price_lookup": "none"
    }
    assert body["synthesis_model"] == settings.openai_bulk_model
    assert body["notices"] == []
    output = MenuRecommendationAgentOutput.model_validate(body["output"])
    # Phase 256: 목록의 요리 제목과 띄어쓰기만 다른 제목은 목록의 제목으로 맞춘다
    assert [m.title for m in output.menus] == ["돼지고기김치찌개"]
    # Phase 261: 요청·모델이 지역을 실어 와도 결과의 지역 칸은 고정 값
    assert output.resolved_region == "대한민국"
    # verify_and_match 는 수행하되 oEmbed 네트워크 검증은 생략 (no_oembed 가 호출되지 않음)
    assert output.menus[0].youtube_video_id == "dQw4w9WgXcQ"
    assert body["usage"] == [
        {
            "provider": BUCKET_OPENAI_BULK,
            "model_name": settings.openai_bulk_model,
            "task_role": "SUPERVISOR",
            "input_tokens": 3000,
            "output_tokens": 500,
            "total_tokens": 3500,
            "search_calls": 0,
        }
    ]
    assert worker_env["include_web_search"] is False  # strict
    # Phase 148: deep 도 가격 조사는 미리 하지 않는다(price_lookup 노드가 나중에)
    assert worker_env["daiso_client"] is None
    assert worker_env["enable_price_research"] is False
    assert worker_env["fridge_only"] is False
    assert "37.55" not in worker_env["prompt"]  # privacy-safe prompt


@pytest.mark.parametrize("bucket", [BUCKET_OPENAI_BULK, BUCKET_OPENAI_PREMIUM])
def test_forced_bucket_is_used_even_when_worker_view_is_exhausted(
    worker_client: TestClient, worker_env: dict[str, Any], bucket: str
) -> None:
    exhausted = {
        BUCKET_OPENAI_BULK: {"tokens": settings.openai_bulk_daily_token_limit, "requests": 5},
        BUCKET_OPENAI_PREMIUM: {
            "tokens": settings.openai_premium_daily_token_limit, "requests": 5
        },
    }
    res = worker_client.post(
        WORKER_PATH,
        json=_payload(bucket=bucket, usage_totals=exhausted, provider_preference="auto"),
        headers=HEADERS,
    )
    assert res.status_code == 200, res.text
    bucket_model = (
        settings.openai_bulk_model if bucket == BUCKET_OPENAI_BULK
        else settings.openai_premium_model
    )
    assert worker_env["llm"].model_name == bucket_model
    body = res.json()
    assert body["synthesis_model"] == bucket_model
    assert [u["provider"] for u in body["usage"]] == [bucket]


def test_gemini_bucket_cannot_run_supervisor(
    worker_client: TestClient, worker_env: dict[str, Any]
) -> None:
    res = worker_client.post(WORKER_PATH, json=_payload(bucket="gemini_free"), headers=HEADERS)
    assert res.status_code == 400
    error = res.json()["error"]
    assert error["code"] == "AI_INVALID_BUCKET"
    assert error["details"]["usage"] == []
    assert "llm" not in worker_env


def test_fridge_only_skips_price_research(
    worker_client: TestClient, worker_env: dict[str, Any]
) -> None:
    res = worker_client.post(
        WORKER_PATH,
        json=_payload(request={"fridge_only": True, "selected_item_ids": [101]}),
        headers=HEADERS,
    )
    assert res.status_code == 200, res.text
    assert worker_env["enable_price_research"] is False
    assert worker_env["daiso_client"] is None
    assert res.json()["output"]["fridge_only"] is True


# ---------------------------------------------------------------------------
# usage_totals seeding (internal guard / Gemini search decision)
# ---------------------------------------------------------------------------


def test_seed_usage_store_matches_rust_totals() -> None:
    store = seed_usage_store(
        {
            BUCKET_GEMINI_FREE: BucketUsageTotals(tokens=1234, requests=3, searches=2),
            BUCKET_OPENAI_BULK: BucketUsageTotals(tokens=99, requests=0, searches=0),
            BUCKET_OPENAI_PREMIUM: BucketUsageTotals(),
        }
    )
    start, end = period_bounds(settings.gemini_quota_reset_timezone)
    totals = store.totals(BUCKET_GEMINI_FREE, start, end)
    assert (totals.tokens, totals.requests, totals.searches) == (1234, 3, 2)
    bulk = store.totals(BUCKET_OPENAI_BULK, *period_bounds(settings.openai_quota_reset_timezone))
    assert bulk.tokens == 99 and bulk.requests == 1  # conservative: tokens need one row
    assert all(e.model_name == SNAPSHOT_MODEL_NAME for e in store.entries)


class _FakeGemini:
    calls: list[str] = []

    def __init__(self, *_a: Any, **_k: Any) -> None:
        pass

    def generate(self, prompt: str, *, on_usage: Any = None, **_k: Any) -> GeminiResult:
        _FakeGemini.calls.append(prompt)
        result = GeminiResult(
            text="김치찌개 레시피", model_name="gemini-3.8-flash", input_tokens=100,
            output_tokens=50, total_tokens=150, search_calls=1,
            grounding_urls=["https://www.10000recipe.com/recipe/9"], has_usage=True,
        )
        if on_usage is not None:
            on_usage(result)
        return result


def _call_recipe_tool(captured: dict[str, Any]) -> None:
    captured["tool_result"] = captured["recipe_search_tool"].invoke({"query": "김치찌개"})


@pytest.mark.parametrize("searches_used", [0, "limit"])
def test_usage_totals_seed_drives_gemini_search_decision(
    worker_client: TestClient,
    worker_env: dict[str, Any],
    monkeypatch: pytest.MonkeyPatch,
    searches_used: Any,
) -> None:
    monkeypatch.setattr(settings, "gemini_api_key", "gm-test")
    monkeypatch.setattr(menu_agent, "GeminiClient", _FakeGemini)
    _FakeGemini.calls = []
    worker_env["action"] = _call_recipe_tool
    used = settings.gemini_daily_search_limit if searches_used == "limit" else 0
    res = worker_client.post(
        WORKER_PATH,
        json=_payload(
            usage_totals={
                # 요청 수는 여유, 검색 수만 Rust 누적치 기준으로 소진 여부가 갈린다
                "gemini_free": {"tokens": 1000, "requests": 1, "searches": used},
            }
        ),
        headers=HEADERS,
    )
    assert res.status_code == 200, res.text
    body = res.json()
    providers = [(u["provider"], u["task_role"], u["search_calls"]) for u in body["usage"]]
    if used == 0:
        assert len(_FakeGemini.calls) == 1
        assert providers == [
            (BUCKET_OPENAI_BULK, "SUPERVISOR", 0),
            (BUCKET_GEMINI_FREE, "RECIPE_RESEARCH", 1),
        ]
        assert body["notices"] == []
    else:
        # Rust 누적치로 무료 검색 한도 소진 → Gemini 미호출, 안내 문구만 반환
        assert _FakeGemini.calls == []
        assert providers == [(BUCKET_OPENAI_BULK, "SUPERVISOR", 0)]
        assert body["notices"] == [SEARCH_EXHAUSTED_NOTICE]
    # 시드(합성) 엔트리는 응답 usage 에 포함되지 않는다
    assert all(u["model_name"] != SNAPSHOT_MODEL_NAME for u in body["usage"])


# ---------------------------------------------------------------------------
# Errors: AppError / classified exceptions with details.usage
# ---------------------------------------------------------------------------


def test_not_configured_app_error(
    worker_client: TestClient, monkeypatch: pytest.MonkeyPatch
) -> None:
    monkeypatch.setattr(settings, "openai_api_key", "")
    res = worker_client.post(WORKER_PATH, json=_payload(), headers=HEADERS)
    assert res.status_code == 503
    error = res.json()["error"]
    assert error["code"] == "AI_NOT_CONFIGURED"
    assert error["details"]["stage"] == "config_check"
    assert error["details"]["usage"] == []


@pytest.mark.parametrize(
    ("exc", "status_code", "code"),
    [
        (TimeoutError("Request timed out"), 504, "AI_TIMEOUT"),
        (RuntimeError("AuthenticationError: invalid api key"), 502, "AI_AUTH_ERROR"),
        (RuntimeError("boom"), 502, "AI_RECOMMENDATION_FAILED"),
    ],
)
def test_exception_is_classified_and_consumed_usage_returned(
    worker_client: TestClient,
    worker_env: dict[str, Any],
    exc: Exception,
    status_code: int,
    code: str,
) -> None:
    def fail(_captured: dict[str, Any]) -> None:
        raise exc

    worker_env["action"] = fail
    res = worker_client.post(WORKER_PATH, json=_payload(), headers=HEADERS)
    assert res.status_code == status_code
    error = res.json()["error"]
    assert error["code"] == code
    assert error["details"]["stage"] == "deep_research"
    assert error["details"]["usage"] == [
        {
            "provider": BUCKET_OPENAI_BULK,
            "model_name": settings.openai_bulk_model,
            "task_role": "SUPERVISOR",
            "input_tokens": 3000,
            "output_tokens": 500,
            "total_tokens": 3500,
            "search_calls": 0,
        }
    ]


# ---------------------------------------------------------------------------
# Phase 66: per-request deadline (`deadline_seconds`)
# ---------------------------------------------------------------------------


def _supervisor_usage_entry() -> dict[str, Any]:
    return {
        "provider": BUCKET_OPENAI_BULK,
        "model_name": settings.openai_bulk_model,
        "task_role": "SUPERVISOR",
        "input_tokens": 3000,
        "output_tokens": 500,
        "total_tokens": 3500,
        "search_calls": 0,
    }


def test_deadline_stops_search_tool_and_returns_timeout_with_usage(
    worker_client: TestClient,
    worker_env: dict[str, Any],
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    monkeypatch.setattr(settings, "gemini_api_key", "gm-test")
    monkeypatch.setattr(menu_agent, "GeminiClient", _FakeGemini)
    _FakeGemini.calls = []

    def slow_then_search(captured: dict[str, Any]) -> None:
        time.sleep(1.2)  # 마감(1초)을 넘긴 뒤 검색 도구 호출
        _call_recipe_tool(captured)
        captured["after_search"] = True

    worker_env["action"] = slow_then_search
    res = worker_client.post(WORKER_PATH, json=_payload(deadline_seconds=1), headers=HEADERS)
    assert res.status_code == 504, res.text
    error = res.json()["error"]
    assert error["code"] == "AI_TIMEOUT"
    assert error["details"]["stage"] == "deep_research"
    assert error["details"]["usage"] == [_supervisor_usage_entry()]
    # 마감 뒤에는 검색(Gemini)을 호출하지 않고 파이프라인이 멈춘다
    assert _FakeGemini.calls == []
    assert "after_search" not in worker_env


def test_deadline_stops_next_llm_call_before_network(
    worker_client: TestClient,
    worker_env: dict[str, Any],
) -> None:
    def slow_then_llm(captured: dict[str, Any]) -> None:
        llm = captured["llm"]
        captured["max_retries"] = llm.max_retries
        captured["timeout"] = llm.request_timeout
        time.sleep(1.2)
        # 시작 콜백에서 마감 초과로 멈추므로 실제 OpenAI 요청은 나가지 않는다
        llm.invoke("다음 단계")
        captured["after_llm"] = True

    worker_env["action"] = slow_then_llm
    res = worker_client.post(WORKER_PATH, json=_payload(deadline_seconds=1), headers=HEADERS)
    assert res.status_code == 504, res.text
    error = res.json()["error"]
    assert error["code"] == "AI_TIMEOUT"
    assert error["details"]["usage"] == [_supervisor_usage_entry()]
    assert "after_llm" not in worker_env
    assert worker_env["max_retries"] == 0
    assert worker_env["timeout"] <= 1


def test_deadline_shrinks_llm_timeout_and_disables_retries(
    worker_client: TestClient, worker_env: dict[str, Any]
) -> None:
    res = worker_client.post(WORKER_PATH, json=_payload(deadline_seconds=30), headers=HEADERS)
    assert res.status_code == 200, res.text
    llm = worker_env["llm"]
    # Phase 87: SDK 재시도 0회 + 여유 → 호출 하나가 남은 시간을 넘지 않는다
    assert llm.max_retries == 0
    assert 0 < llm.request_timeout <= 30 - DEADLINE_CALL_BUFFER_SECONDS


def test_deadline_call_timeout_leaves_buffer() -> None:
    assert deadline_call_timeout(75.0, None) == 75.0
    assert deadline_call_timeout(75.0, 200.0) == 75.0
    assert deadline_call_timeout(75.0, 30.0) == pytest.approx(30.0 - DEADLINE_CALL_BUFFER_SECONDS)
    assert deadline_call_timeout(75.0, 1.0) == MIN_CALL_TIMEOUT_SECONDS


def test_callback_shrinks_timeout_with_buffer_before_each_call() -> None:
    ctx = AiUsageContext(store=MemoryUsageStore())
    ctx.deadline = time.monotonic() + 10
    callback = menu_agent.build_usage_callback(
        ctx, bucket=BUCKET_OPENAI_BULK, model_name="m", task_role="SUPERVISOR"
    )

    class _Root:
        def __init__(self) -> None:
            self.timeouts: list[float] = []

        def with_options(self, *, timeout: float) -> _Root:
            self.timeouts.append(timeout)
            return self

    class _Llm:
        root_client = _Root()

    callback.llm = _Llm()
    callback.base_timeout = 75.0
    callback.on_llm_start({}, ["p"])
    (timeout,) = _Llm.root_client.timeouts
    assert timeout <= 10 - DEADLINE_CALL_BUFFER_SECONDS
    ctx.deadline = time.monotonic() - 0.01
    with pytest.raises(WorkerDeadlineExceeded):
        callback.on_llm_start({}, ["p"])


def test_without_deadline_uses_default_deadline(
    worker_client: TestClient, worker_env: dict[str, Any]
) -> None:
    """Phase 124: 마감 없이 오면 기본 마감(2 × AI_MENU_TIMEOUT_SECONDS)을 쓴다 — 호출당 제한은
    설정값 그대로(남은 시간이 더 길다), 마감이 있는 요청과 같이 SDK 재시도는 0회."""
    res = worker_client.post(WORKER_PATH, json=_payload(), headers=HEADERS)
    assert res.status_code == 200, res.text
    llm = worker_env["llm"]
    assert llm.request_timeout == settings.ai_menu_timeout_seconds
    assert llm.max_retries == 0


@pytest.mark.parametrize("value", [0, -1, "x"])
def test_invalid_deadline_is_validation_error(worker_client: TestClient, value: Any) -> None:
    res = worker_client.post(WORKER_PATH, json=_payload(deadline_seconds=value), headers=HEADERS)
    assert res.status_code == 422
    assert res.json()["error"]["code"] == "VALIDATION_ERROR"


# ---------------------------------------------------------------------------
# Import isolation: no DB engine / JWT / Alembic
# ---------------------------------------------------------------------------


def test_worker_import_does_not_load_db_engine_or_jwt() -> None:
    code = (
        "import sys, app.worker\n"
        "bad = [m for m in ('app.db.session', 'app.db.engine', 'app.core.security', 'jwt',"
        " 'alembic', 'app.main', 'langgraph', 'langchain_openai') if m in sys.modules]\n"
        "print(','.join(bad))\n"
    )
    result = subprocess.run(
        [sys.executable, "-c", code],
        cwd=Path(__file__).resolve().parents[1],
        capture_output=True,
        text=True,
        timeout=120,
        check=True,
    )
    assert result.stdout.strip() == ""


# --- Phase 67: 인증 오류 판별 -------------------------------------------------------


def _openai_status_error(cls: type[Exception], status: int) -> Exception:
    import httpx

    request = httpx.Request("POST", "https://api.openai.com/v1/responses")
    response = httpx.Response(status, request=request)
    return cls("error", response=response, body=None)  # type: ignore[call-arg]


def test_is_auth_error_prefers_known_exception_types() -> None:
    import openai
    from pydantic import BaseModel, ValidationError

    from app.services.gemini_client import GeminiError

    assert menu_agent._is_auth_error(_openai_status_error(openai.AuthenticationError, 401))
    assert menu_agent._is_auth_error(_openai_status_error(openai.PermissionDeniedError, 403))
    # 다른 HTTP 오류는 메시지와 관계없이 인증 오류가 아니다
    assert not menu_agent._is_auth_error(_openai_status_error(openai.BadRequestError, 400))
    # 감싼 예외도 원인을 따라가 판별
    try:
        try:
            raise _openai_status_error(openai.AuthenticationError, 401)
        except Exception as inner:
            raise RuntimeError("wrapped") from inner
    except RuntimeError as wrapped:
        assert menu_agent._is_auth_error(wrapped)
    # Gemini 오류는 다음 버킷으로 넘어가도록 인증 오류로 보지 않는다
    assert not menu_agent._is_auth_error(GeminiError("Gemini HTTP 401", status_code=401))

    # LLM 출력 검증 오류는 출력에 'api key'·'unauthorized'가 섞여도 인증 오류가 아니다
    class Menu(BaseModel):
        title: int

    try:
        Menu.model_validate({"title": "unauthorized api key 김치찌개"})
    except ValidationError as exc:
        assert not menu_agent._is_auth_error(exc)
    assert not menu_agent._is_auth_error(
        menu_agent.StructuredOutputError("authentication failed?", raw_text="api key")
    )
    # 알 수 없는 예외는 예전처럼 문자열로 판별
    assert menu_agent._is_auth_error(RuntimeError("AuthenticationError: invalid api key"))
    assert not menu_agent._is_auth_error(RuntimeError("boom"))


# ---------------------------------------------------------------------------
# Phase 87: Gemini·다이소 제한 시간, 동시 실행 제한, 본문 크기, 요청 시각 기준 마감
# ---------------------------------------------------------------------------


class _Resp:
    def __init__(self, status_code: int, payload: dict[str, Any] | None = None) -> None:
        self.status_code = status_code
        self._payload = payload or {}

    def json(self) -> dict[str, Any]:
        return self._payload


class _GeminiHttp:
    """Fake httpx.Client recording the timeout of every attempt."""

    def __init__(self, statuses: list[int], on_post: Any = None) -> None:
        self.statuses = statuses
        self.timeouts: list[float] = []
        self.on_post = on_post

    def post(self, url: str, *, json: Any, headers: Any, timeout: float) -> _Resp:
        self.timeouts.append(timeout)
        if self.on_post is not None:
            self.on_post()
        code = self.statuses.pop(0)
        if code == 200:
            return _Resp(200, {
                "candidates": [{"content": {"parts": [{"text": "ok"}]}}],
                "usageMetadata": {"promptTokenCount": 1, "candidatesTokenCount": 1},
            })
        return _Resp(code)


def _gemini(http: _GeminiHttp) -> GeminiClient:
    return GeminiClient(
        api_key="gm-test", model="m1", fallback_models=["m2"], timeout_seconds=20.0,
        http_client=http,  # type: ignore[arg-type]
    )


def test_gemini_timeout_is_bounded_by_deadline() -> None:
    ctx = AiUsageContext(store=MemoryUsageStore())
    ctx.deadline = time.monotonic() + 5
    http = _GeminiHttp([200])
    _gemini(http).generate("q", deadline=ctx)
    (timeout,) = http.timeouts
    assert 0 < timeout <= 5 - DEADLINE_CALL_BUFFER_SECONDS


def test_gemini_without_deadline_keeps_configured_timeout() -> None:
    http = _GeminiHttp([400, 200])
    _gemini(http).generate("q", deadline=AiUsageContext(store=MemoryUsageStore()))
    assert http.timeouts == [20.0, 20.0]


def test_gemini_rechecks_deadline_between_attempts() -> None:
    ctx = AiUsageContext(store=MemoryUsageStore())
    ctx.deadline = time.monotonic() + 60

    def expire() -> None:
        ctx.deadline = time.monotonic() - 0.01  # 첫 시도 중 마감이 지남

    # 400(사고 설정 거부) 재시도와 429 대체 모델 모두 새 시도 전에 마감을 다시 확인한다
    for statuses in ([400, 200], [429, 200]):
        ctx.deadline = time.monotonic() + 60
        http = _GeminiHttp(list(statuses), on_post=expire)
        with pytest.raises(WorkerDeadlineExceeded):
            _gemini(http).generate("q", deadline=ctx)
        assert len(http.timeouts) == 1


def test_gemini_deadline_already_passed_makes_no_request() -> None:
    ctx = AiUsageContext(store=MemoryUsageStore())
    ctx.deadline = time.monotonic() - 1
    http = _GeminiHttp([200])
    with pytest.raises(WorkerDeadlineExceeded):
        _gemini(http).generate("q", deadline=ctx)
    assert http.timeouts == []
    # 마감 예외는 GeminiError로 바뀌지 않는다(검색 생략이 아니라 파이프라인 중단)
    assert not issubclass(WorkerDeadlineExceeded, GeminiError)


def test_daiso_timeout_is_bounded_by_deadline(monkeypatch: pytest.MonkeyPatch) -> None:
    import app.services.daiso_mcp_client as daiso_module

    seen: list[float] = []

    class _Client:
        def __init__(self, *, timeout: float) -> None:
            seen.append(timeout)

        def __enter__(self) -> _Client:
            raise RuntimeError("offline")

        def __exit__(self, *_a: Any) -> None:
            return None

    monkeypatch.setattr(daiso_module.httpx, "Client", _Client)
    ctx = AiUsageContext(store=MemoryUsageStore())
    ctx.deadline = time.monotonic() + 3
    client = DaisoMcpClient(timeout_seconds=5.0, enabled=True, deadline=ctx)
    result = client.search_convenience_store_products("두부")
    assert result["fallback"] is True
    assert 0 < seen[0] <= 3 - DEADLINE_CALL_BUFFER_SECONDS

    ctx.deadline = time.monotonic() - 0.01
    with pytest.raises(WorkerDeadlineExceeded):
        client.search_convenience_store_products("두부")
    assert len(seen) == 1  # 마감 뒤에는 요청을 보내지 않는다

    # 마감이 없으면 설정값 그대로
    DaisoMcpClient(timeout_seconds=5.0, enabled=True).search_convenience_store_products("두부")
    assert seen[-1] == 5.0


def test_worker_passes_deadline_to_daiso_client(
    worker_client: TestClient, worker_env: dict[str, Any], monkeypatch: pytest.MonkeyPatch
) -> None:
    """Phase 148: 다이소는 가격 조사 노드(price_lookup)에서만 쓰고, 그 클라이언트도 워커 마감을
    받는다."""
    monkeypatch.setattr(settings, "daiso_mcp_enabled", True)
    made: list[DaisoMcpClient] = []

    class _Daiso(DaisoMcpClient):
        def __init__(self, *a: Any, **k: Any) -> None:
            super().__init__(*a, **k)
            made.append(self)

        def search_convenience_store_products(self, ingredient: str, service: str = "gs25"):
            return {"ok": True, "fallback": False, "data": {"products": []}}

    monkeypatch.setattr(menu_agent, "DaisoMcpClient", _Daiso)

    output = _agent_output()
    output.menus[0].missing_ingredients = [MissingIngredient(name="두부")]

    class _Sup(_Supervisor):
        def invoke(self, payload: dict[str, Any], config: Any = None) -> Any:
            super().invoke(payload, config)
            return {"structured_response": output}

    def build(**kw: Any) -> Any:
        worker_env.update(kw)
        return _Sup(worker_env)

    monkeypatch.setattr(menu_agent, "build_menu_supervisor", build)
    res = worker_client.post(WORKER_PATH, json=_payload(deadline_seconds=30), headers=HEADERS)
    assert res.status_code == 200, res.text
    assert worker_env["daiso_client"] is None  # 감독 에이전트에는 다이소 도구 없음
    assert len(made) == 1 and made[0].deadline is not None
    assert res.json()["route"]["price_lookup"] == "done"


def test_busy_worker_returns_503_worker_busy(
    worker_env: dict[str, Any], monkeypatch: pytest.MonkeyPatch
) -> None:
    import threading

    monkeypatch.setattr(settings, "py_ai_worker_max_concurrency", 1)
    started = threading.Event()
    release = threading.Event()

    def block(_captured: dict[str, Any]) -> None:
        started.set()
        assert release.wait(10)

    worker_env["action"] = block
    results: dict[str, Any] = {}
    with TestClient(create_app()) as client:

        def first() -> None:
            results["first"] = client.post(WORKER_PATH, json=_payload(), headers=HEADERS)

        thread = threading.Thread(target=first)
        thread.start()
        try:
            assert started.wait(10)
            busy = client.post(WORKER_PATH, json=_payload(), headers=HEADERS)
        finally:
            release.set()
            thread.join(10)
        assert busy.status_code == 503
        assert busy.json() == {
            "error": {
                "code": "WORKER_BUSY",
                "message": busy.json()["error"]["message"],
                "details": {"max_concurrency": 1, "usage": []},
            }
        }
        assert results["first"].status_code == 200
        # 슬롯이 풀리면 다음 요청은 다시 실행된다
        worker_env["action"] = None
        again = client.post(WORKER_PATH, json=_payload(), headers=HEADERS)
        assert again.status_code == 200


def test_unauthenticated_request_is_401_even_when_busy(
    worker_env: dict[str, Any], monkeypatch: pytest.MonkeyPatch
) -> None:
    monkeypatch.setattr(settings, "py_ai_worker_max_concurrency", 1)
    app = create_app()
    assert app.state.max_concurrency == 1
    with TestClient(app) as client:
        res = client.post(WORKER_PATH, json=_payload())
    assert res.status_code == 401


def test_content_length_over_limit_is_413_before_reading_body(
    worker_client: TestClient, worker_env: dict[str, Any], monkeypatch: pytest.MonkeyPatch
) -> None:
    monkeypatch.setattr(settings, "py_ai_worker_max_body_bytes", 2048)
    res = worker_client.post(
        WORKER_PATH, content=b"x" * 4096,
        headers={**HEADERS, "Content-Type": "application/json"},
    )
    assert res.status_code == 413
    error = res.json()["error"]
    assert error["code"] == "PAYLOAD_TOO_LARGE"
    assert error["details"] == {"max_bytes": 2048, "usage": []}
    assert "llm" not in worker_env


def test_streamed_body_over_limit_is_413(
    worker_client: TestClient, worker_env: dict[str, Any], monkeypatch: pytest.MonkeyPatch
) -> None:
    monkeypatch.setattr(settings, "py_ai_worker_max_body_bytes", 2048)

    def chunks() -> Any:
        for _ in range(4):
            yield b"x" * 1024

    # 제너레이터 본문은 Content-Length 없이 chunked로 전송된다
    res = worker_client.post(WORKER_PATH, content=chunks(), headers=HEADERS)
    assert res.status_code == 413
    assert res.json()["error"]["code"] == "PAYLOAD_TOO_LARGE"
    assert "llm" not in worker_env


def test_default_body_limit_is_2mb_and_normal_payload_passes(
    worker_client: TestClient,
) -> None:
    assert settings.py_ai_worker_max_body_bytes == 2 * 1024 * 1024
    assert settings.py_ai_worker_max_concurrency == 1
    res = worker_client.post(WORKER_PATH, json=_payload(), headers=HEADERS)
    assert res.status_code == 200


def test_invalid_content_length_is_400(worker_client: TestClient) -> None:
    res = worker_client.post(
        WORKER_PATH, content=b"{}", headers={**HEADERS, "Content-Length": "abc"}
    )
    assert res.status_code == 400
    assert res.json()["error"]["details"]["usage"] == []


def test_deadline_counts_from_request_receipt(worker_env: dict[str, Any]) -> None:
    """Phase 87: 스레드 대기·본문 읽기에 쓴 시간도 마감에 포함된다."""
    payload = WorkerRequest.model_validate(_payload(deadline_seconds=1))
    res = run_deepagents(payload, received_at=time.monotonic() - 1.5)
    assert res.status_code == 504
    assert b"AI_TIMEOUT" in res.body


# ---------------------------------------------------------------------------
# Phase 119: request id in worker logs, logging config
# ---------------------------------------------------------------------------


def test_request_id_header_is_included_in_failure_logs(
    worker_client: TestClient,
    worker_env: dict[str, Any],
    caplog: pytest.LogCaptureFixture,
) -> None:
    def fail(_captured: dict[str, Any]) -> None:
        raise RuntimeError("boom")

    worker_env["action"] = fail
    with caplog.at_level(logging.WARNING, logger="app.worker"):
        res = worker_client.post(
            WORKER_PATH,
            json=_payload(),
            headers={**HEADERS, REQUEST_ID_HEADER: "req-p119-worker"},
        )
        assert res.status_code >= 400
        # 규칙에 맞지 않는 요청 id는 `-`로 남긴다(로그 위조 방지).
        worker_client.post(
            WORKER_PATH,
            json=_payload(),
            headers={**HEADERS, REQUEST_ID_HEADER: "bad id\nforged"},
        )
    lines = [r.getMessage() for r in caplog.records if r.name == "app.worker"]
    assert any("[request_id=req-p119-worker]" in line for line in lines), lines
    assert any("[request_id=-]" in line for line in lines), lines
    assert not any("forged" in line for line in lines), lines


def test_worker_module_configures_logging() -> None:
    """`app.worker`를 불러오면 루트 로거에 처리기가 있다(직접 실행한 프로세스에서 확인)."""
    code = (
        "import logging, app.worker; "
        "root = logging.getLogger(); "
        "assert root.handlers, 'no handler'; "
        "assert root.level == logging.DEBUG, root.level"
    )
    env = {**os.environ, "LOG_LEVEL": "debug", "AI_MENU_MODE": "stub"}
    subprocess.run(
        [sys.executable, "-c", code],
        check=True,
        cwd=Path(__file__).resolve().parents[1],
        env=env,
    )


# ---------------------------------------------------------------------------
# Phase 124: daiso total time/size limit, per-run LLM call cap, default deadline,
# failure logs without tracebacks, client disconnect while reading the body
# ---------------------------------------------------------------------------


class _TrickleStream(httpx.SyncByteStream):
    """Streamed response body: `count` chunks of `size` bytes, `delay` seconds apart."""

    def __init__(self, *, count: int, size: int, delay: float = 0.0) -> None:
        self.count = count
        self.size = size
        self.delay = delay
        self.sent = 0

    def __iter__(self) -> Any:
        for _ in range(self.count):
            if self.delay:
                time.sleep(self.delay)
            self.sent += 1
            yield b" " * self.size


def _daiso_with_stream(
    stream: _TrickleStream, *, timeout_seconds: float = 5.0, deadline: Any = None
) -> DaisoMcpClient:
    def handler(_request: httpx.Request) -> httpx.Response:
        return httpx.Response(200, headers={"content-type": "application/json"}, stream=stream)

    return DaisoMcpClient(
        timeout_seconds=timeout_seconds,
        enabled=True,
        deadline=deadline,
        transport=httpx.MockTransport(handler),
    )


def test_daiso_response_over_size_limit_falls_back_without_reading_all() -> None:
    from app.services.daiso_mcp_client import MAX_RESPONSE_BYTES

    assert MAX_RESPONSE_BYTES == 256 * 1024
    stream = _TrickleStream(count=100, size=16 * 1024)  # 1.6MB
    result = _daiso_with_stream(stream).search_convenience_store_products("두부")
    assert result["ok"] is False
    assert result["fallback"] is True
    assert result["data"] == []
    assert "exceeded" in result["reason"]
    # 상한(256KB)을 넘는 순간 멈춘다 — 본문 전체를 읽지 않음
    assert stream.sent <= MAX_RESPONSE_BYTES // (16 * 1024) + 1


def test_daiso_trickling_response_stops_at_total_timeout() -> None:
    stream = _TrickleStream(count=50, size=10, delay=0.05)  # 약 2.5초 동안 조금씩
    started = time.monotonic()
    client = _daiso_with_stream(stream, timeout_seconds=0.3)
    result = client.search_convenience_store_products("두부")
    elapsed = time.monotonic() - started
    assert result["fallback"] is True
    assert "total timeout" in result["reason"]
    assert elapsed < 1.5
    assert stream.sent < 50


def test_daiso_total_timeout_is_capped_by_worker_deadline() -> None:
    ctx = AiUsageContext(store=MemoryUsageStore())
    # 남은 2초 - 여유 1.5초 → 이 호출의 전체 제한은 0.5초(설정값 5초보다 짧음)
    ctx.deadline = time.monotonic() + 2.0
    stream = _TrickleStream(count=60, size=10, delay=0.05)
    started = time.monotonic()
    client = _daiso_with_stream(stream, timeout_seconds=5.0, deadline=ctx)
    result = client.search_convenience_store_products("두부")
    assert result["fallback"] is True
    assert time.monotonic() - started < 1.5


def test_daiso_small_streamed_response_is_parsed() -> None:
    def handler(_request: httpx.Request) -> httpx.Response:
        return httpx.Response(200, json={"result": {"products": ["두부"]}})

    client = DaisoMcpClient(
        timeout_seconds=2.0, enabled=True, transport=httpx.MockTransport(handler)
    )
    result = client.search_convenience_store_products("두부")
    assert result == {"ok": True, "fallback": False, "data": {"products": ["두부"]}}


def test_callback_stops_after_max_llm_calls_per_run() -> None:
    assert menu_agent.MAX_LLM_CALLS_PER_RUN == 20
    callback = menu_agent.build_usage_callback(
        AiUsageContext(store=MemoryUsageStore()),
        bucket=BUCKET_OPENAI_BULK,
        model_name="m",
        task_role="SUPERVISOR",
    )
    for _ in range(menu_agent.MAX_LLM_CALLS_PER_RUN):
        callback.on_llm_start({}, ["p"])
    with pytest.raises(menu_agent.LlmCallLimitExceeded) as info:
        callback.on_chat_model_start({}, [[]])
    classified = menu_agent._classify_ai_exception(info.value, stage="deep_research", elapsed_ms=1)
    assert classified.code == "AI_RECURSION_LIMIT"


def test_llm_call_cap_returns_recursion_limit_with_actual_model(
    worker_client: TestClient,
    worker_env: dict[str, Any],
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    # 상한 0 → 다음 LLM 호출은 시작 콜백에서 멈추고 실제 OpenAI 요청은 나가지 않는다
    monkeypatch.setattr(menu_agent, "MAX_LLM_CALLS_PER_RUN", 0)

    def call_llm(captured: dict[str, Any]) -> None:
        captured["llm"].invoke("다음 단계")
        captured["after_llm"] = True

    worker_env["action"] = call_llm
    res = worker_client.post(WORKER_PATH, json=_payload(), headers=HEADERS)
    assert res.status_code == 502, res.text
    error = res.json()["error"]
    assert error["code"] == "AI_RECURSION_LIMIT"
    # 진단 모델 이름은 이 실행이 실제로 쓴 버킷(openai_bulk)의 모델
    assert error["details"]["model"] == settings.openai_bulk_model
    assert error["details"]["usage"] == [_supervisor_usage_entry()]
    assert "after_llm" not in worker_env


def test_default_deadline_applies_when_request_has_none(worker_env: dict[str, Any]) -> None:
    from app.worker import default_deadline_seconds

    assert default_deadline_seconds() == 2 * settings.ai_menu_timeout_seconds
    payload = WorkerRequest.model_validate(_payload())
    assert payload.deadline_seconds is None
    res = run_deepagents(
        payload, received_at=time.monotonic() - default_deadline_seconds() - 1
    )
    assert res.status_code == 504
    assert b"AI_TIMEOUT" in res.body


def test_failure_log_has_type_and_scrubbed_hint_without_traceback(
    worker_client: TestClient,
    worker_env: dict[str, Any],
    caplog: pytest.LogCaptureFixture,
) -> None:
    def fail(_captured: dict[str, Any]) -> None:
        raise RuntimeError("bad output sk-abcdefghijklmnop")

    worker_env["action"] = fail
    with caplog.at_level(logging.INFO, logger="app.worker"):
        res = worker_client.post(WORKER_PATH, json=_payload(), headers=HEADERS)
    assert res.status_code == 502
    records = [r for r in caplog.records if r.name == "app.worker"]
    failure = next(r for r in records if "pipeline failed" in r.getMessage())
    assert "RuntimeError" in failure.getMessage()
    assert "[REDACTED]" in failure.getMessage()
    assert "sk-abcdefghijklmnop" not in failure.getMessage()
    assert failure.exc_info is None

    caplog.clear()
    with caplog.at_level(logging.DEBUG, logger="app.worker"):
        worker_client.post(WORKER_PATH, json=_payload(), headers=HEADERS)
    failure = next(
        r for r in caplog.records if r.name == "app.worker" and "pipeline failed" in r.getMessage()
    )
    assert failure.exc_info is not None



def test_failure_log_omits_model_output_for_output_validation_errors(
    worker_client: TestClient,
    worker_env: dict[str, Any],
    caplog: pytest.LogCaptureFixture,
) -> None:
    """Phase 126: 출력 검증 계열 예외는 요약(모델 출력 포함 가능) 없이 종류만 남긴다."""

    def fail(_captured: dict[str, Any]) -> None:
        raise ValueError("input_value='김치찌개 비밀메뉴'")

    worker_env["action"] = fail
    with caplog.at_level(logging.INFO, logger="app.worker"):
        worker_client.post(WORKER_PATH, json=_payload(), headers=HEADERS)
    failure = next(
        r for r in caplog.records if r.name == "app.worker" and "pipeline failed" in r.getMessage()
    )
    assert "ValueError" in failure.getMessage()
    assert "김치찌개" not in failure.getMessage()

def test_client_disconnect_while_reading_body_is_quiet_and_releases_slot(
    worker_env: dict[str, Any],
    monkeypatch: pytest.MonkeyPatch,
    caplog: pytest.LogCaptureFixture,
) -> None:
    import asyncio

    monkeypatch.setattr(settings, "py_ai_worker_max_concurrency", 1)
    app = create_app()
    messages = [
        {"type": "http.request", "body": b'{"inventory": [', "more_body": True},
        {"type": "http.disconnect"},
    ]
    sent: list[dict[str, Any]] = []

    async def receive() -> dict[str, Any]:
        return messages.pop(0)

    async def send(message: dict[str, Any]) -> None:
        sent.append(message)

    scope = {
        "type": "http",
        "asgi": {"version": "3.0"},
        "http_version": "1.1",
        "method": "POST",
        "scheme": "http",
        "path": WORKER_PATH,
        "raw_path": WORKER_PATH.encode(),
        "query_string": b"",
        "root_path": "",
        "headers": [
            (TOKEN_HEADER.lower().encode(), TOKEN.encode()),
            (b"content-type", b"application/json"),
            (b"transfer-encoding", b"chunked"),
        ],
        "client": ("127.0.0.1", 50000),
        "server": ("127.0.0.1", 8100),
    }
    with caplog.at_level(logging.DEBUG):
        asyncio.run(app(scope, receive, send))
    start = next(m for m in sent if m["type"] == "http.response.start")
    assert start["status"] == 499
    assert not [r for r in caplog.records if r.levelno >= logging.ERROR]
    assert "llm" not in worker_env
    # 슬롯(동시 실행 1개)이 풀려 다음 요청은 정상 실행된다
    with TestClient(app) as client:
        res = client.post(WORKER_PATH, json=_payload(), headers=HEADERS)
    assert res.status_code == 200, res.text
