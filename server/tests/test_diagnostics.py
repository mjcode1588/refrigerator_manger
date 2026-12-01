from fastapi.testclient import TestClient

from app.services.menu_agent import _classify_ai_exception, _scrub_error_hint


def test_request_id_header_on_success_and_error(client: TestClient) -> None:
    res = client.get("/api/v1/health", headers={"X-Request-ID": "trace-abc-123"})
    assert res.status_code == 200
    assert res.headers.get("X-Request-ID") == "trace-abc-123"

    # Unauthenticated request returns AppError JSON with request_id
    err_res = client.get("/api/v1/households", headers={"X-Request-ID": "trace-err-999"})
    assert err_res.status_code == 401
    assert err_res.headers.get("X-Request-ID") == "trace-err-999"
    body = err_res.json()
    assert body["error"]["request_id"] == "trace-err-999"


def test_ai_exception_classification_and_secret_scrubbing() -> None:
    timeout_err = _classify_ai_exception(
        TimeoutError("Read timed out after 75s"),
        stage="deep_research",
        elapsed_ms=75120,
    )
    assert timeout_err.code == "AI_TIMEOUT"
    assert timeout_err.status_code == 504
    assert timeout_err.details["stage"] == "deep_research"
    assert timeout_err.details["elapsed_ms"] == 75120

    auth_err = _classify_ai_exception(
        RuntimeError("AuthenticationError: Invalid API key sk-proj-1234567890abcdef"),
        stage="deep_research",
        elapsed_ms=420,
    )
    assert auth_err.code == "AI_AUTH_ERROR"
    assert auth_err.status_code == 502
    assert "sk-proj-" not in auth_err.details["hint"]
    assert "[REDACTED]" in auth_err.details["hint"]

    model_err = _classify_ai_exception(
        RuntimeError("NotFoundError: The model `gpt-6-luna` does not exist"),
        stage="deep_research",
        elapsed_ms=310,
    )
    assert model_err.code == "AI_MODEL_ERROR"
    assert model_err.status_code == 502

    rate_err = _classify_ai_exception(
        RuntimeError("RateLimitError: 429 You exceeded your current quota"),
        stage="deep_research",
        elapsed_ms=250,
    )
    assert rate_err.code == "AI_RATE_LIMITED"
    assert rate_err.status_code == 429

    assert "[REDACTED]" in _scrub_error_hint(RuntimeError("Bearer secret.jwt.token"))


def test_ai_menu_status_and_async_mode(client: TestClient, monkeypatch) -> None:
    from app.core.config import settings

    monkeypatch.setattr(settings, "ai_menu_mode", "stub")

    login = client.post("/api/v1/auth/dev-login", json={"nickname": "async_tester"})
    headers = {"Authorization": f"Bearer {login.json()['access_token']}"}
    hh = client.post("/api/v1/households", headers=headers, json={"name": "비동기 테스트집"})
    hh_id = hh.json()["id"]

    status_res = client.get(
        f"/api/v1/households/{hh_id}/menu-recommendations/status",
        headers=headers,
    )
    assert status_res.status_code == 200
    st = status_res.json()
    assert st["ai_menu_mode"] == "stub"
    assert "pipeline_mode" in st
    assert isinstance(st["fallback_models"], list)
    assert isinstance(st["api_key_configured"], bool)

    async_res = client.post(
        f"/api/v1/households/{hh_id}/menu-recommendations?async_mode=true",
        headers=headers,
        json={"servings": 2},
    )
    assert async_res.status_code == 201
    rec_id = async_res.json()["id"]

    # TestClient runs BackgroundTasks before returning, so GET immediately sees SUCCEEDED
    poll_res = client.get(
        f"/api/v1/households/{hh_id}/menu-recommendations/{rec_id}",
        headers=headers,
    )
    assert poll_res.status_code == 200
    body = poll_res.json()
    assert body["status"] == "SUCCEEDED"
    assert body["progress_stage"] == "완료"
    assert len(body["menus"]) >= 1


def test_fast_pipeline_falls_back_to_secondary_model(monkeypatch) -> None:
    from app.core.config import settings
    from app.schemas.menu_recommendation import (
        MenuRecommendationAgentOutput,
        MenuRecommendationRequest,
        RecommendedMenu,
    )
    from app.services import menu_agent

    monkeypatch.setattr(settings, "openai_api_key", "sk-test-dummy-key")
    monkeypatch.setattr(settings, "openai_model", "gpt-6-luna")
    monkeypatch.setattr(settings, "openai_fallback_models", "gpt-4.1-mini,gpt-4o-mini")
    monkeypatch.setattr(settings, "daiso_mcp_enabled", False)

    tried: list[str] = []

    def fake_invoke(model_name: str, _sys: str, _usr: str) -> MenuRecommendationAgentOutput:
        tried.append(model_name)
        if model_name == "gpt-6-luna":
            raise RuntimeError("NotFoundError: The model `gpt-6-luna` does not exist")
        return MenuRecommendationAgentOutput(
            resolved_region="서울 강남구",
            menus=[
                RecommendedMenu(
                    title="계란볶음밥",
                    summary="빠르게 만드는 한 그릇",
                    cook_minutes=15,
                )
            ],
        )

    monkeypatch.setattr(menu_agent, "_invoke_structured_model", fake_invoke)

    output, used_model = menu_agent._run_fast_structured_pipeline(
        inventory=[],
        request=MenuRecommendationRequest(servings=2),
        resolved_region="서울 강남구",
        preferred_marts=None,
    )
    assert tried == ["gpt-6-luna", "gpt-4.1-mini"]
    assert used_model == "gpt-4.1-mini"
    assert output.menus[0].title == "계란볶음밥"
