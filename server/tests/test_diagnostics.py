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
