"""Phase 26: Python AI worker (`app.worker`) — token auth, forced bucket, usage snapshot,
error format with `details.usage` (docs/03-features/05-ai-menu-recommendation.md 2.6)."""

from __future__ import annotations

import subprocess
import sys
import time
from pathlib import Path
from typing import Any

import pytest
from fastapi.testclient import TestClient
from langchain_core.messages import AIMessage
from langchain_core.outputs import ChatGeneration, LLMResult

from app.core.config import settings
from app.schemas.menu_recommendation import (
    AvailableIngredient,
    MenuRecommendationAgentOutput,
    RecommendedMenu,
)
from app.services import menu_agent
from app.services.ai_quota import (
    BUCKET_GEMINI_FREE,
    BUCKET_OPENAI_BULK,
    BUCKET_OPENAI_PREMIUM,
    SEARCH_EXHAUSTED_NOTICE,
    period_bounds,
)
from app.services.gemini_client import GeminiResult
from app.worker import (
    SNAPSHOT_MODEL_NAME,
    TOKEN_HEADER,
    WORKER_PATH,
    BucketUsageTotals,
    create_app,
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


def test_local_without_token_skips_auth(
    worker_env: dict[str, Any], monkeypatch: pytest.MonkeyPatch
) -> None:
    monkeypatch.setattr(settings, "py_ai_worker_token", "")
    with TestClient(create_app()) as client:
        res = client.post(WORKER_PATH, json=_payload())
    assert res.status_code == 200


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
    assert set(body) == {"output", "synthesis_model", "usage", "notices"}
    assert body["synthesis_model"] == settings.openai_bulk_model
    assert body["notices"] == []
    output = MenuRecommendationAgentOutput.model_validate(body["output"])
    assert [m.title for m in output.menus] == ["돼지고기 김치찌개"]
    assert output.resolved_region == "서울 마포구"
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
    assert worker_env["daiso_client"] is not None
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
    assert worker_env["max_retries"] == 1
    assert worker_env["timeout"] <= 1


def test_deadline_shrinks_llm_timeout_and_retries(
    worker_client: TestClient, worker_env: dict[str, Any]
) -> None:
    res = worker_client.post(WORKER_PATH, json=_payload(deadline_seconds=30), headers=HEADERS)
    assert res.status_code == 200, res.text
    llm = worker_env["llm"]
    assert llm.max_retries == 1
    assert 0 < llm.request_timeout <= 30


def test_without_deadline_keeps_previous_llm_limits(
    worker_client: TestClient, worker_env: dict[str, Any]
) -> None:
    res = worker_client.post(WORKER_PATH, json=_payload(), headers=HEADERS)
    assert res.status_code == 200, res.text
    llm = worker_env["llm"]
    assert llm.request_timeout == settings.ai_menu_timeout_seconds
    assert llm.max_retries is None  # SDK 기본 재시도(2회) 그대로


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
