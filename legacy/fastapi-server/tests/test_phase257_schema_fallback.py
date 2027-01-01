"""Phase 257: 요청마다 만든 응답 형식(`catalog_title`)을 제공자가 거절할 때의 안전장치 (워커).

- 끄는 스위치 `AI_CATALOG_CHOICE_ENABLED=false`: 그 칸도 프롬프트의 그 규칙 한 줄도 없다
  (Phase 256 과 같다).
- 그 형식으로 부른 호출이 HTTP 400·422 등(요청 자체를 거절)으로 실패하면 같은 모델을 고정 형식 +
  그 규칙 줄을 뺀 프롬프트로 한 번 다시 부른다. 그 실행의 남은 호출(다른 모델·수리·다시 생성)도
  고정 형식이다. 다시 부르는 호출도 마감·호출 상한을 지킨다.
- 다시 부른 호출이 받아들여지면 그 제공자를 30분 동안 기억해 다음 요청부터는 처음부터 고정
  형식으로 간다.
- 시간 초과·5xx·429·인증 오류는 해당하지 않는다(기존 처리 그대로).
- 실행 요약 `catalog.schema_fallback`(true, 일어난 실행에만).
- `llm.bind(response_format=…)` 호출은 고정 형식 길(`with_structured_output`)과 요청 본문이
  `response_format` 만 다르고, 거절·빈 답·길이 초과를 같은 길로 넘긴다.

실제 제공자 호출은 없다(실제 langchain-openai + httpx.MockTransport, 또는 대역). Rust 쪽 같은 검사는
`server/tests/phase257_schema_fallback.rs`.
"""

from __future__ import annotations

import json
import logging
from collections.abc import Callable, Iterator
from typing import Any

import httpx
import openai
import pytest
from fastapi.testclient import TestClient
from langchain_core.messages import AIMessage

from app.core.config import Settings, settings
from app.schemas.menu_recommendation import MenuRecommendationAgentOutput
from app.services import dish_catalog as dc
from app.services import menu_agent as ma
from app.services import menu_graph as mg
from app.services.ai_quota import BUCKET_GEMINI_FREE, AiUsageContext, MemoryUsageStore
from app.services.gemini_client import GeminiError, GeminiResult, to_gemini_schema
from app.worker import TOKEN_HEADER, WORKER_PATH, create_app
from tests.test_phase257_worker import (
    COMPLAINT,
    FAST,
    FIELD,
    P256,
    TOKEN,
    _assert_counts_only,
    _completion,
    _dumps,
    _fast_prompt,
    _ids,
    _owned,
    _worker_body,
)

RULE = dc.CATALOG_CHOICE_PROMPT_RULE
BULK = "openai_bulk"


class _Clock:
    """손으로 돌리는 시계."""

    def __init__(self) -> None:
        self.now = 1000.0

    def __call__(self) -> float:
        return self.now

    def advance(self, seconds: float) -> None:
        self.now += seconds


@pytest.fixture(autouse=True)
def clock(monkeypatch: pytest.MonkeyPatch) -> Iterator[_Clock]:
    """거절 기억은 프로세스 전역이다 — 테스트마다 지우고, 시계는 손으로 돌린다."""
    fake = _Clock()
    ma.reset_catalog_schema_rejections()
    monkeypatch.setattr(ma, "_catalog_schema_clock", fake)
    yield fake
    ma.reset_catalog_schema_rejections()


def _ctx() -> AiUsageContext:
    return AiUsageContext(store=MemoryUsageStore(), strict=True)


def _status_error(status: int, message: str = "bad") -> openai.APIStatusError:
    """OpenAI SDK 가 그 상태에서 올리는 예외(실제 클래스)."""
    classes: dict[int, type[openai.APIStatusError]] = {
        400: openai.BadRequestError,
        401: openai.AuthenticationError,
        403: openai.PermissionDeniedError,
        404: openai.NotFoundError,
        409: openai.ConflictError,
        422: openai.UnprocessableEntityError,
        429: openai.RateLimitError,
    }
    cls = classes.get(status, openai.InternalServerError)
    response = httpx.Response(
        status, request=httpx.Request("POST", "https://api.openai.com/v1/chat/completions")
    )
    return cls(message, response=response, body={"message": message})


def _rule_lines(prompt: str) -> int:
    # Phase 267: 후보만 고르게 하는 요청의 규칙 줄(`후보에 없음` 이야기가 없다)도 같은 줄로 센다
    lines = prompt.split("\n")
    return lines.count(RULE) + lines.count(dc.CATALOG_CHOICE_PROMPT_RULE_STRICT)


# ---------------------------------------------------------------------------
# 설정
# ---------------------------------------------------------------------------


def test_kill_switch_setting_defaults_to_on_and_reads_the_env(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    assert Settings.model_fields["ai_catalog_choice_enabled"].default is True
    monkeypatch.setenv("AI_CATALOG_CHOICE_ENABLED", "false")
    assert Settings(_env_file=None).ai_catalog_choice_enabled is False
    monkeypatch.delenv("AI_CATALOG_CHOICE_ENABLED")
    assert Settings(_env_file=None).ai_catalog_choice_enabled is True


# ---------------------------------------------------------------------------
# 오류 분류
# ---------------------------------------------------------------------------


def test_only_request_rejections_count_as_schema_rejections() -> None:
    assert ma.CATALOG_SCHEMA_REJECT_WINDOW_SECONDS == 1800
    # Phase 257: 요청 자체를 거절한 것으로 보는 상태는 400(OpenAI invalid_request_error·Gemini
    # INVALID_ARGUMENT)과 422 뿐이다
    assert ma.SCHEMA_REJECTION_STATUSES == frozenset({400, 422})
    for status in (400, 422):
        assert ma.schema_rejection_status(_status_error(status)) == status
        assert ma.schema_rejection_status(GeminiError("Gemini HTTP", status_code=status)) == status
    # 그 밖의 4xx(없어진 모델 404 등)·인증·시간 초과·한도·5xx 는 아니다(기존 처리 그대로)
    for status in (401, 403, 404, 405, 408, 409, 410, 413, 429, 500, 502, 503, 529):
        assert ma.schema_rejection_status(_status_error(status)) is None, status
        gemini = GeminiError("Gemini HTTP", status_code=status, quota_exhausted=status == 429)
        assert ma.schema_rejection_status(gemini) is None, status
    request = httpx.Request("POST", "https://api.openai.com/v1/chat/completions")
    others: list[BaseException] = [
        openai.APITimeoutError(request=request),
        openai.APIConnectionError(request=request),
        httpx.ReadTimeout("timeout"),
        ma.WorkerDeadlineExceeded("deadline"),
        ma.LlmCallLimitExceeded(20),
        ma.StructuredOutputError("bad", "{}"),
        GeminiError("Gemini network error (ReadTimeout)"),
        GeminiError("Gemini returned an empty candidate", status_code=200),
        ValueError("status_code 400 in text only"),
    ]
    for exc in others:
        assert ma.schema_rejection_status(exc) is None, exc
    # langchain-openai 가 400 을 감싼 예외(원인 사슬)도 400 으로 읽는다
    try:
        try:
            raise _status_error(400, "Invalid schema for response_format")
        except openai.BadRequestError as inner:
            raise RuntimeError("wrapped") from inner
    except RuntimeError as wrapped:
        assert ma.schema_rejection_status(wrapped) == 400

    # 고정 형식으로 다시 부른 결과가 "형식이 문제였다"를 확인해 주는 경우
    assert ma.static_retry_confirms_schema_rejection(None)
    assert ma.static_retry_confirms_schema_rejection(ma.StructuredOutputError("bad", "{}"))
    assert ma.static_retry_confirms_schema_rejection(
        GeminiError("Gemini returned an empty candidate", status_code=200)
    )
    for exc in (
        _status_error(400),
        _status_error(500),
        _status_error(429),
        openai.APITimeoutError(request=request),
        ma.WorkerDeadlineExceeded("deadline"),
        GeminiError("Gemini HTTP 400", status_code=400),
    ):
        assert not ma.static_retry_confirms_schema_rejection(exc), exc


def test_window_remembers_a_provider_for_thirty_minutes(
    clock: _Clock, caplog: pytest.LogCaptureFixture
) -> None:
    openai_name, gemini_name = ma.SCHEMA_PROVIDER_OPENAI, ma.SCHEMA_PROVIDER_GEMINI
    assert not ma.catalog_schema_suppressed(openai_name)
    with caplog.at_level(logging.WARNING, logger=ma.logger.name):
        assert ma.note_catalog_schema_rejected(openai_name, 400) is True
        assert ma.catalog_schema_suppressed(openai_name)
        assert not ma.catalog_schema_suppressed(gemini_name)  # 제공자마다 따로
        # 기억하는 동안 다시 알려도 시각은 바뀌지 않는다(경고도 한 번)
        clock.advance(20 * 60)
        assert ma.note_catalog_schema_rejected(openai_name, 400) is False
    warnings = [r for r in caplog.records if "catalog_title response schema rejected" in r.message]
    assert len(warnings) == 1
    assert "openai" in warnings[0].getMessage() and "HTTP 400" in warnings[0].getMessage()
    clock.advance(10 * 60 - 1)
    assert ma.catalog_schema_suppressed(openai_name)
    clock.advance(1)
    assert not ma.catalog_schema_suppressed(openai_name)
    assert ma.note_catalog_schema_rejected(openai_name, 422) is True


# ---------------------------------------------------------------------------
# 프롬프트: 규칙 줄을 뺀 것은 Phase 256 프롬프트와 글자 하나까지 같다
# ---------------------------------------------------------------------------


def test_stripping_the_rule_line_gives_the_phase256_prompt() -> None:
    stripped = 0
    assert len(P256["fast_prompts"]) >= 30
    for case in P256["fast_prompts"]:
        name = case["name"]
        phase256 = case["expected"]
        # 끄는 스위치: 칸이 없는 프롬프트는 Phase 256 프롬프트 그대로
        assert _fast_prompt(case, False) == phase256, name
        with_rule = _fast_prompt(case, True)
        if dc.catalog_choice_titles(case["candidates"]):
            stripped += 1
            assert _rule_lines(with_rule) == 1, name
            assert with_rule != phase256
        assert ma.strip_catalog_choice_rule(with_rule) == phase256, name
        assert ma.strip_catalog_choice_rule(phase256) == phase256, name
    assert stripped >= 11
    repair = "다음 출력은 지정된 JSON 스키마(MenuRecommendationAgentOutput) 검증에 실패했습니다."
    assert ma.strip_catalog_choice_rule(repair) == repair
    # 사용자 자료에 같은 글이 섞여 있어도 규칙 구역(끝쪽)의 한 줄만 뺀다
    tricky = f"메모\n{RULE}\n재고\n- 후보 규칙\n{RULE}\n- 마지막 줄"
    assert ma.strip_catalog_choice_rule(tricky) == f"메모\n{RULE}\n재고\n- 후보 규칙\n- 마지막 줄"
    # 그래프가 만드는 프롬프트(다시 생성 안내가 뒤에 붙는 것 포함)도 같다
    assert FAST  # 공유 표를 읽었다


# ---------------------------------------------------------------------------
# 실제 langchain-openai 를 거친 요청 본문 (item 3)
# ---------------------------------------------------------------------------


def _mock_openai(
    monkeypatch: pytest.MonkeyPatch,
    respond: Callable[[dict[str, Any]], httpx.Response],
) -> list[dict[str, Any]]:
    """실제 langchain-openai 가 보내는 HTTP 요청을 잡는다(요청 본문 목록을 돌려준다)."""
    import langchain_openai

    bodies: list[dict[str, Any]] = []

    def handler(request: httpx.Request) -> httpx.Response:
        body = json.loads(request.content)
        bodies.append(body)
        return respond(body)

    real = langchain_openai.ChatOpenAI

    def build(**kwargs: Any) -> Any:
        return real(http_client=httpx.Client(transport=httpx.MockTransport(handler)), **kwargs)

    monkeypatch.setattr(langchain_openai, "ChatOpenAI", build)
    monkeypatch.setattr(settings, "openai_api_key", "sk-test-dummy")
    return bodies


_GOOD = {"fallback_notice": None, "menus": [{"title": "두부김치", "summary": "요약"}]}
_INVALID_SCHEMA_BODY = {
    "error": {
        "message": "Invalid schema for response_format 'MenuRecommendationAgentOutput': ...",
        "type": "invalid_request_error",
        "param": "response_format",
        "code": None,
    }
}


def _has_choice(body: dict[str, Any]) -> bool:
    return FIELD in _dumps(body.get("response_format"))


def test_bound_call_and_static_call_differ_only_in_response_format(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    """`llm.bind(response_format=…)` 길과 `with_structured_output` 길의 요청 본문은
    `response_format` 만 다르다(모델·메시지·`max_completion_tokens`·온도 등 나머지는 같다)."""
    bodies = _mock_openai(monkeypatch, lambda _b: httpx.Response(200, json=_completion(_GOOD)))
    seen: list[Any] = []
    limits = {"timeout": 12.0, "max_retries": 0}
    ma._invoke_structured_model(
        "gpt-test", "시스템", "사용자", on_message=seen.append, catalog_titles=COMPLAINT, **limits
    )
    ma._invoke_structured_model("gpt-test", "시스템", "사용자", on_message=seen.append, **limits)
    assert len(bodies) == 2 and len(seen) == 2  # 사용량 콜백은 호출마다 한 번
    bound, static = bodies
    assert _dumps(bound["response_format"]) == _dumps(ma.openai_response_format_for(COMPLAINT))
    assert _dumps(static["response_format"]) == _dumps(ma._openai_strict_response_format())
    assert bound["response_format"]["type"] == "json_schema"
    assert bound["response_format"]["json_schema"]["strict"] is True
    assert set(bound) == set(static)
    differing = sorted(k for k in bound if _dumps(bound[k]) != _dumps(static[k]))
    assert differing == ["response_format"]
    # 출력 토큰 상한은 두 길 모두 설정값이다
    token_keys = [k for k in bound if k in ("max_tokens", "max_completion_tokens")]
    assert token_keys and all(
        bound[k] == settings.ai_max_output_tokens_per_call for k in token_keys
    )
    assert "stream" not in bound or bound["stream"] is False


def test_refusal_empty_and_length_are_handled_like_the_static_path(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    def completion(content: str | None, finish: str = "stop", refusal: str | None = None) -> Any:
        payload = _completion(content or "")
        payload["choices"][0]["finish_reason"] = finish
        payload["choices"][0]["message"]["content"] = content
        if refusal is not None:
            payload["choices"][0]["message"]["refusal"] = refusal
        return payload

    cases: dict[str, Any] = {
        "refusal": completion(None, refusal="I can't help with that."),
        "empty": completion(""),
        "not_json": completion("메뉴를 만들 수 없습니다"),
        "length": completion('{"menus": [{"title": "두부', finish="length"),
        "content_filter": completion("", finish="content_filter"),
    }
    current: list[Any] = [None]
    _mock_openai(monkeypatch, lambda _b: httpx.Response(200, json=current[0]))
    for name, payload in cases.items():
        current[0] = payload
        outcomes: list[tuple[str, int]] = []
        for titles in (COMPLAINT, None):
            seen: list[Any] = []
            kwargs: dict[str, Any] = {"catalog_titles": titles} if titles else {}
            with pytest.raises(Exception) as caught:  # noqa: PT011 - 두 길의 예외 종류를 비교한다
                ma._invoke_structured_model(
                    "gpt-test", "s", "u", on_message=seen.append, max_retries=0, **kwargs
                )
            outcomes.append((type(caught.value).__name__, len(seen)))
        bound, static = outcomes
        if name in ("refusal", "empty", "not_json"):
            # 요청마다 만든 형식 길: 형식 검증 실패(수리 대상), 사용량은 한 번 기록
            assert bound == ("StructuredOutputError", 1), (name, outcomes)
        if name in ("length", "content_filter"):
            # 길이 초과·내용 차단은 두 길 모두 OpenAI SDK 가 같은 예외로 올린다
            assert bound == static, (name, outcomes)
            assert bound[0] in ("LengthFinishReasonError", "ContentFilterFinishReasonError"), name
        if name in ("refusal", "empty"):
            # 고정 형식 길도 같다(`with_structured_output` 의 parsing_error → 수리 대상)
            assert static == ("StructuredOutputError", 1), (name, outcomes)
        if name == "not_json":
            # 고정 형식 길은 OpenAI SDK 가 답을 읽다가 pydantic ValidationError 를 올린다(사용량
            # 기록 없음·다음 모델로). 요청마다 만든 형식 길은 사용량을 기록하고 수리로 넘긴다.
            assert static[0] in ("ValidationError", "StructuredOutputError"), outcomes
        # 어느 경우든 형식이 거절된 것으로 보지 않는다(HTTP 상태가 없다)
        assert ma.schema_rejection_status(caught.value) is None, name


def test_refusal_and_length_do_not_count_as_schema_rejections(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    payload = _completion('{"menus": [{"title": "두부')
    payload["choices"][0]["finish_reason"] = "length"
    bodies = _mock_openai(monkeypatch, lambda _b: httpx.Response(200, json=payload))
    monkeypatch.setattr(ma, "_openai_model_chain", lambda _b: [(BULK, "gpt-test")])
    ctx = _ctx()
    with pytest.raises(Exception) as caught:  # noqa: PT011
        ma._call_bucket(
            ctx, BULK, ma.TASK_SYNTHESIS, "s", "u", max_retries=0, catalog_titles=COMPLAINT
        )
    assert type(caught.value).__name__ == "LengthFinishReasonError"
    assert len(bodies) == 1 and _has_choice(bodies[0])
    assert ctx.catalog_schema_fallback is False
    assert not ma.catalog_schema_suppressed(ma.SCHEMA_PROVIDER_OPENAI)


def test_real_400_on_the_per_request_schema_retries_once_with_the_static_schema(
    monkeypatch: pytest.MonkeyPatch, caplog: pytest.LogCaptureFixture
) -> None:
    """실제 langchain-openai → OpenAI SDK 길로 400(invalid_request_error)을 받는다."""

    def respond(body: dict[str, Any]) -> httpx.Response:
        if _has_choice(body):
            return httpx.Response(400, json=_INVALID_SCHEMA_BODY)
        return httpx.Response(200, json=_completion(_GOOD))

    bodies = _mock_openai(monkeypatch, respond)
    monkeypatch.setattr(ma, "_openai_model_chain", lambda _b: [(BULK, "gpt-a"), (BULK, "gpt-b")])
    case = FAST["audit_normal_research"]
    assert dc.catalog_choice_titles(case["candidates"])
    prompt = _fast_prompt(case, True)
    titles = dc.catalog_choice_titles(case["candidates"])
    ctx = _ctx()
    with caplog.at_level(logging.INFO, logger=ma.logger.name), pytest.warns(UserWarning):
        out, model = ma._call_bucket(
            ctx, BULK, ma.TASK_SYNTHESIS, "시스템", prompt, max_retries=0, catalog_titles=titles
        )
    assert model == "gpt-a"  # 같은 모델
    assert out.menus[0].title == "두부김치"
    assert len(bodies) == 2
    first, second = bodies
    assert first["model"] == second["model"] == "gpt-a"
    assert _has_choice(first) and not _has_choice(second)
    assert _dumps(second["response_format"]) == _dumps(ma._openai_strict_response_format())
    # 프롬프트: 그 규칙 한 줄만 빠진다 = Phase 256 프롬프트
    assert _rule_lines(first["messages"][1]["content"]) == 1
    assert second["messages"][1]["content"] == case["expected"]
    assert first["messages"][0] == second["messages"][0]
    differing = sorted(k for k in first if _dumps(first[k]) != _dumps(second[k]))
    assert differing == ["messages", "response_format"]
    # 사용량: 답이 온 호출 한 번만, 추정치 없음
    assert [(r.model_name, r.task_role, r.total_tokens) for r in ctx.records] == [
        ("gpt-a", ma.TASK_SYNTHESIS, 57)
    ]
    assert ctx.catalog_schema_fallback is True and ctx.catalog_choice_in_output is False
    assert ma.catalog_schema_suppressed(ma.SCHEMA_PROVIDER_OPENAI)
    assert not ma.catalog_schema_suppressed(ma.SCHEMA_PROVIDER_GEMINI)
    # 로그: 경고 한 줄(제공자·상태만 — 프롬프트·형식 내용 없음)
    warnings = [r.getMessage() for r in caplog.records if r.levelno == logging.WARNING]
    assert len(warnings) == 1, warnings
    assert "openai" in warnings[0] and "HTTP 400" in warnings[0]
    log_text = "\n".join(r.getMessage() for r in caplog.records)
    assert COMPLAINT[0] not in log_text and "json_schema" not in log_text

    # 같은 실행의 다음 호출(수리 등)과 다음 요청은 처음부터 고정 형식이다
    ma._call_bucket(
        ctx, BULK, ma.TASK_REPAIR, "시스템", "수리", max_retries=0, catalog_titles=titles
    )
    ma._call_bucket(
        _ctx(), BULK, ma.TASK_SYNTHESIS, "시스템", prompt, max_retries=0, catalog_titles=titles
    )
    assert len(bodies) == 4
    assert not _has_choice(bodies[2]) and not _has_choice(bodies[3])
    assert bodies[3]["messages"][1]["content"] == case["expected"]


@pytest.mark.parametrize("status", [429, 500, 503, 401])
def test_real_429_5xx_and_auth_errors_do_not_trigger_the_fallback(
    monkeypatch: pytest.MonkeyPatch, status: int
) -> None:
    bodies = _mock_openai(
        monkeypatch,
        lambda _b: httpx.Response(status, json={"error": {"message": "nope", "type": "x"}}),
    )
    monkeypatch.setattr(ma, "_openai_model_chain", lambda _b: [(BULK, "gpt-a"), (BULK, "gpt-b")])
    ctx = _ctx()
    with pytest.raises(openai.APIStatusError) as caught:
        ma._call_bucket(
            ctx, BULK, ma.TASK_SYNTHESIS, "s", "u", max_retries=0, catalog_titles=COMPLAINT
        )
    assert caught.value.status_code == status
    # 전과 같이: 인증 오류는 바로 끝, 나머지는 다음 모델 — 모두 그 형식 그대로
    assert [b["model"] for b in bodies] == (["gpt-a"] if status == 401 else ["gpt-a", "gpt-b"])
    assert all(_has_choice(b) for b in bodies)
    assert ctx.catalog_schema_fallback is False
    assert not ma.catalog_schema_suppressed(ma.SCHEMA_PROVIDER_OPENAI)
    assert ctx.records == []


def test_a_timeout_on_the_per_request_schema_uses_the_static_schema_for_the_rest(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    # Phase 257: 그 형식으로 부른 호출이 시간 초과로 끝나면(처음 보는 형식은 제공자가 준비하는 데
    # 오래 걸릴 수 있다) 같은 모델을 바로 다시 부르지 않고, 다음 시도부터 고정 형식과 규칙 줄을 뺀
    # 프롬프트를 쓴다. 제공자를 기억하지는 않는다(30분 창 없음).
    def respond(_body: dict[str, Any]) -> httpx.Response:
        raise httpx.ReadTimeout("timed out")

    bodies = _mock_openai(monkeypatch, respond)
    monkeypatch.setattr(ma, "_openai_model_chain", lambda _b: [(BULK, "gpt-a"), (BULK, "gpt-b")])
    ctx = _ctx()
    user = f"앞\n- 후보 규칙\n{RULE}\n- 끝"
    with pytest.raises(openai.APITimeoutError):
        ma._call_bucket(
            ctx, BULK, ma.TASK_SYNTHESIS, "s", user, max_retries=0, catalog_titles=COMPLAINT
        )
    assert [b["model"] for b in bodies] == ["gpt-a", "gpt-b"]
    assert [_has_choice(b) for b in bodies] == [True, False]
    assert [_rule_lines(b["messages"][-1]["content"]) for b in bodies] == [1, 0]
    assert ctx.catalog_schema_fallback is True
    assert not ma.catalog_schema_suppressed(ma.SCHEMA_PROVIDER_OPENAI)
    # 이 실행의 다음 호출(다른 버킷·수리·다시 생성)도 고정 형식이다
    assert ma._active_catalog_titles(ctx, ma.SCHEMA_PROVIDER_GEMINI, COMPLAINT) == []
    # 다음 요청(새 실행)은 다시 그 형식으로 부른다
    assert ma._active_catalog_titles(_ctx(), ma.SCHEMA_PROVIDER_OPENAI, COMPLAINT) == COMPLAINT


def test_timeout_classification() -> None:
    request = httpx.Request("POST", "https://api.openai.com/v1/chat/completions")
    for exc in (
        openai.APITimeoutError(request=request),
        httpx.ReadTimeout("timeout"),
        TimeoutError("timed out"),
        GeminiError("Gemini network error (ReadTimeout)"),
    ):
        assert ma.is_provider_call_timeout(exc), exc
    # 작업 전체 마감·호출 상한·연결 오류·HTTP 오류·형식 검증 실패는 아니다
    for other in (
        ma.WorkerDeadlineExceeded("deadline"),
        ma.LlmCallLimitExceeded(20),
        openai.APIConnectionError(request=request),
        GeminiError("Gemini network error (ConnectError)"),
        GeminiError("Gemini HTTP 504", status_code=504),
        _status_error(408),
        _status_error(500),
        ma.StructuredOutputError("bad", "{}"),
    ):
        assert not ma.is_provider_call_timeout(other), other


def test_a_timeout_after_the_static_fallback_changes_nothing(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    # 고정 형식으로 부른 호출의 시간 초과는 표시를 바꾸지 않는다(그 형식 탓이 아니다)
    model = _Model(None, [openai.APITimeoutError(request=httpx.Request("POST", "https://x"))])
    ctx = _bucket_env(monkeypatch, model)
    out, used = ma._call_bucket(ctx, BULK, ma.TASK_SYNTHESIS, "s", "u")
    assert (out, used) == (model.good, "gpt-b")
    assert ctx.catalog_schema_fallback is False


def test_gemini_timeout_on_the_per_request_schema_marks_the_run(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    seen: list[bool] = []

    def generate(self: Any, prompt: str, **kwargs: Any) -> GeminiResult:
        seen.append(FIELD in _dumps(kwargs["response_schema"]))
        raise GeminiError("Gemini network error (ReadTimeout)")

    monkeypatch.setattr(ma.GeminiClient, "generate", generate)
    ctx = _ctx()
    with pytest.raises(GeminiError):
        ma._call_bucket(
            ctx, BUCKET_GEMINI_FREE, ma.TASK_SYNTHESIS, "s", "u", catalog_titles=COMPLAINT
        )
    # 바로 다시 부르지 않는다(한 번만) — 다음 호출부터 고정 형식
    assert seen == [True]
    assert ctx.catalog_schema_fallback is True
    assert not ma.catalog_schema_suppressed(ma.SCHEMA_PROVIDER_GEMINI)
    with pytest.raises(GeminiError):
        ma._call_bucket(
            ctx, BUCKET_GEMINI_FREE, ma.TASK_SYNTHESIS, "s", "u", catalog_titles=COMPLAINT
        )
    assert seen == [True, False]


def test_a_successful_answer_with_a_malformed_choice_is_tolerated(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    """답은 왔는데 `catalog_title` 값이 이상하면(글이 아님·빈 글) 전체 실패가 아니라
    "고르지 않음"으로 본다."""
    current: list[Any] = [None]
    bodies = _mock_openai(
        monkeypatch, lambda _b: httpx.Response(200, json=_completion(current[0]))
    )
    for bad in (5, ["두부김치"], {"a": 1}, "", None, True):
        current[0] = {
            "fallback_notice": None,
            "menus": [{"catalog_title": bad, "title": "두부김치", "summary": "요약"}],
        }
        bodies.clear()
        seen: list[Any] = []
        out = ma._invoke_structured_model(
            "gpt-test", "s", "u", on_message=seen.append, catalog_titles=COMPLAINT
        )
        assert len(bodies) == 1 and len(seen) == 1
        assert out.menus[0].catalog_title is None, bad
        applied, picked, not_in_list = dc.apply_catalog_choice(out, COMPLAINT)
        assert applied.menus[0].title == "두부김치"
        assert (picked, not_in_list) == (0, 1)


# ---------------------------------------------------------------------------
# `_call_bucket`·`_synthesize_on_bucket` (대역 모델)
# ---------------------------------------------------------------------------


class _Model:
    """`_invoke_structured_model` 대역: 요청마다 만든 형식으로 부르면 `on_catalog` 를 올린다."""

    def __init__(
        self,
        on_catalog: BaseException | None,
        static: list[MenuRecommendationAgentOutput | BaseException] | None = None,
    ) -> None:
        self.on_catalog = on_catalog
        self.static = list(static or [])
        self.calls: list[tuple[str, str, list[str] | None]] = []
        self.good = MenuRecommendationAgentOutput(
            menus=[
                _owned("두부김치", _ids(["두부", "김치"])),
                _owned("돼지고기김치찌개", _ids(["돼지고기", "김치"])),
            ]
        )
        self.chosen = MenuRecommendationAgentOutput(
            menus=[
                _owned("지어낸 이름", _ids(["두부", "김치"]), catalog_title="두부김치"),
                _owned(
                    "또 지어낸 이름", _ids(["돼지고기", "김치"]), catalog_title="돼지고기김치찌개"
                ),
            ]
        )

    def __call__(
        self, model_name: str, system: str, user: str, *, on_message: Any = None, **kwargs: Any
    ) -> MenuRecommendationAgentOutput:
        titles = kwargs.get("catalog_titles")
        self.calls.append((model_name, user, titles))
        step: MenuRecommendationAgentOutput | BaseException
        if titles:
            step = self.on_catalog if self.on_catalog is not None else self.chosen
        else:
            step = self.static.pop(0) if self.static else self.good
        # 응답(2xx)을 받은 호출만 사용량이 있다
        if on_message is not None and (
            not isinstance(step, BaseException) or isinstance(step, ma.StructuredOutputError)
        ):
            on_message(
                AIMessage(
                    content="{}",
                    usage_metadata={"input_tokens": 9, "output_tokens": 1, "total_tokens": 10},
                )
            )
        if isinstance(step, BaseException):
            raise step
        return step

    @property
    def shape(self) -> list[tuple[str, bool]]:
        return [(model, bool(titles)) for model, _user, titles in self.calls]


def _bucket_env(
    monkeypatch: pytest.MonkeyPatch, model: _Model, chain: list[str] | None = None
) -> AiUsageContext:
    monkeypatch.setattr(ma, "_invoke_structured_model", model)
    monkeypatch.setattr(
        ma, "_openai_model_chain", lambda _b: [(BULK, m) for m in (chain or ["gpt-a", "gpt-b"])]
    )
    ctx = _ctx()
    monkeypatch.setattr(ctx, "route", lambda _role: [BULK])
    monkeypatch.setattr(ctx, "reserve", lambda bucket: object())
    monkeypatch.setattr(ctx, "release", lambda _r: None)
    return ctx


def test_repair_and_other_models_use_the_static_schema_after_a_rejection(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    # 다시 부른 호출이 형식 검증에 실패 → 수리 호출도 고정 형식이다
    model = _Model(_status_error(400), [ma.StructuredOutputError("bad", '{"menus": 1}')])
    ctx = _bucket_env(monkeypatch, model)
    counted: list[int] = []
    out, _used = ma._synthesize_on_bucket(
        ctx, BULK, "s", f"앞\n- 후보 규칙\n{RULE}\n- 끝", lambda: counted.append(1), COMPLAINT
    )
    assert out == model.good
    assert model.shape == [("gpt-a", True), ("gpt-a", False), ("gpt-a", False)]
    assert model.calls[1][1] == "앞\n- 후보 규칙\n- 끝"
    assert model.calls[2][1].startswith("다음 출력은 지정된 JSON 스키마")
    # 호출 상한: 실제로 보낸 호출마다 한 번씩 센다(거절된 호출 + 다시 부른 호출 + 수리)
    assert len(counted) == 3
    # 사용량: 답이 온 두 호출(검증 실패한 합성 + 수리)
    assert [r.task_role for r in ctx.records] == [ma.TASK_SYNTHESIS, ma.TASK_REPAIR]
    # 형식 검증 실패(2xx)는 요청이 받아들여진 것 → 기억한다
    assert ma.catalog_schema_suppressed(ma.SCHEMA_PROVIDER_OPENAI)
    assert ctx.catalog_schema_fallback is True

    # 다시 부른 호출이 5xx → 다음 모델도 고정 형식. 형식 탓인지 확인되지 않았으므로 기억하지는
    # 않는다
    ma.reset_catalog_schema_rejections()
    model = _Model(_status_error(400), [_status_error(500)])
    ctx = _bucket_env(monkeypatch, model)
    out, used = ma._synthesize_on_bucket(ctx, BULK, "s", "u", lambda: None, COMPLAINT)
    assert (out, used) == (model.good, "gpt-b")
    assert model.shape == [("gpt-a", True), ("gpt-a", False), ("gpt-b", False)]
    assert not ma.catalog_schema_suppressed(ma.SCHEMA_PROVIDER_OPENAI)
    assert ctx.catalog_schema_fallback is True
    assert len(ctx.records) == 1


def test_a_rejection_that_is_not_about_the_schema_does_not_open_the_window(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    # 고정 형식도 같은 400(다른 요청 문제) → 형식 탓이 아니다: 기억하지 않고, 모델마다 한 번만
    # 다시 부른다
    model = _Model(_status_error(400), [_status_error(400)])
    ctx = _bucket_env(monkeypatch, model)
    out, used = ma._synthesize_on_bucket(ctx, BULK, "s", "u", lambda: None, COMPLAINT)
    assert used == "gpt-b" and out == model.good
    assert model.shape == [("gpt-a", True), ("gpt-a", False), ("gpt-b", False)]
    assert not ma.catalog_schema_suppressed(ma.SCHEMA_PROVIDER_OPENAI)


@pytest.mark.parametrize("status", [404, 409, 413])
def test_other_4xx_follow_the_existing_handling(
    monkeypatch: pytest.MonkeyPatch, status: int
) -> None:
    # Phase 257: 없어진 모델(404) 등 그 밖의 4xx 는 형식 거절이 아니다 — 고정 형식으로 다시 부르지
    # 않고 전과 같이 다음 모델로 넘어간다(그 형식 그대로)
    model = _Model(_status_error(status))
    ctx = _bucket_env(monkeypatch, model)
    with pytest.raises(openai.APIStatusError) as caught:
        ma._call_bucket(ctx, BULK, ma.TASK_SYNTHESIS, "s", "u", catalog_titles=COMPLAINT)
    assert caught.value.status_code == status
    assert model.shape == [("gpt-a", True), ("gpt-b", True)]
    assert ctx.catalog_schema_fallback is False
    assert not ma.catalog_schema_suppressed(ma.SCHEMA_PROVIDER_OPENAI)


def test_the_retry_respects_the_call_cap_and_the_deadline(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    # 호출 상한에 닿으면 다시 부르지 않고 전과 같이 상한 오류로 끝난다
    model = _Model(_status_error(400))
    ctx = _bucket_env(monkeypatch, model)
    counted: list[int] = []

    def count_call() -> None:
        counted.append(1)
        if len(counted) > 1:
            raise ma.LlmCallLimitExceeded(1)

    with pytest.raises(ma.LlmCallLimitExceeded):
        ma._synthesize_on_bucket(ctx, BULK, "s", "u", count_call, COMPLAINT)
    assert model.shape == [("gpt-a", True)]
    assert ctx.records == []
    assert not ma.catalog_schema_suppressed(ma.SCHEMA_PROVIDER_OPENAI)

    # 마감이 가까우면 다시 부르지 않는다(보내기 전에 멈춘다)
    model = _Model(_status_error(400))
    ctx = _bucket_env(monkeypatch, model)
    remaining = iter([100.0, 100.0, 1.0, 1.0, 1.0, 1.0])
    monkeypatch.setattr(ctx, "remaining_seconds", lambda: next(remaining, 1.0))
    with pytest.raises(ma.WorkerDeadlineExceeded):
        ma._synthesize_on_bucket(ctx, BULK, "s", "u", lambda: None, COMPLAINT)
    assert model.shape == [("gpt-a", True)]
    assert not ma.catalog_schema_suppressed(ma.SCHEMA_PROVIDER_OPENAI)


def test_gemini_invalid_argument_retries_once_with_the_static_schema(
    monkeypatch: pytest.MonkeyPatch, clock: _Clock
) -> None:
    seen: list[tuple[str, bool]] = []
    reject: list[GeminiError | None] = [
        GeminiError("Gemini HTTP 400 (gemini-test)", status_code=400)
    ]

    def generate(self: Any, prompt: str, **kwargs: Any) -> GeminiResult:
        with_choice = FIELD in _dumps(kwargs["response_schema"])
        seen.append((prompt, with_choice))
        if with_choice and reject[0] is not None:
            raise reject[0]
        if not with_choice:
            assert kwargs["response_schema"] == to_gemini_schema(MenuRecommendationAgentOutput)
        result = GeminiResult(
            text=_dumps(_GOOD), model_name="gemini-test", total_tokens=20, has_usage=True
        )
        kwargs["on_usage"](result)
        return result

    monkeypatch.setattr(ma.GeminiClient, "generate", generate)
    ctx = _ctx()
    counted: list[int] = []
    gate = ma.deadline_attempt_gate(ctx, lambda: counted.append(1), "synthesis")
    prompt = f"앞\n- 후보 규칙\n{RULE}\n- 끝"
    out, model = ma._call_bucket(
        ctx,
        BUCKET_GEMINI_FREE,
        ma.TASK_SYNTHESIS,
        "s",
        prompt,
        attempt_gate=gate,
        catalog_titles=COMPLAINT,
    )
    assert model == "gemini-test" and out.menus[0].title == "두부김치"
    assert seen == [(prompt, True), ("앞\n- 후보 규칙\n- 끝", False)]
    assert len(counted) == 2  # 다시 부른 호출도 호출 상한에 센다
    assert len(ctx.records) == 1  # 사용량은 답이 온 호출 한 번
    assert ctx.catalog_schema_fallback is True and ctx.catalog_choice_in_output is False
    assert ma.catalog_schema_suppressed(ma.SCHEMA_PROVIDER_GEMINI)
    assert not ma.catalog_schema_suppressed(ma.SCHEMA_PROVIDER_OPENAI)

    # 다음 요청: 처음부터 고정 형식, 30분이 지나면 다시 그 형식
    ma._call_bucket(
        _ctx(), BUCKET_GEMINI_FREE, ma.TASK_SYNTHESIS, "s", prompt, catalog_titles=COMPLAINT
    )
    assert seen[2] == ("앞\n- 후보 규칙\n- 끝", False)
    clock.advance(ma.CATALOG_SCHEMA_REJECT_WINDOW_SECONDS)
    reject[0] = None
    fresh = _ctx()
    ma._call_bucket(
        fresh, BUCKET_GEMINI_FREE, ma.TASK_SYNTHESIS, "s", prompt, catalog_titles=COMPLAINT
    )
    assert seen[3] == (prompt, True)
    assert fresh.catalog_choice_in_output is True and fresh.catalog_schema_fallback is False

    # 429·503·404·연결 오류는 해당하지 않는다(시간 초과는 따로 — 이 실행만 고정 형식으로 간다)
    for error in (
        GeminiError("Gemini HTTP 429", status_code=429, quota_exhausted=True),
        GeminiError("Gemini HTTP 503", status_code=503),
        GeminiError("Gemini HTTP 404", status_code=404),
        GeminiError("Gemini network error (ConnectError)"),
    ):
        reject[0] = error
        before = len(seen)
        ctx = _ctx()
        with pytest.raises(GeminiError):
            ma._call_bucket(
                ctx, BUCKET_GEMINI_FREE, ma.TASK_SYNTHESIS, "s", prompt, catalog_titles=COMPLAINT
            )
        assert len(seen) == before + 1 and seen[-1][1] is True
        assert ctx.catalog_schema_fallback is False
        assert not ma.catalog_schema_suppressed(ma.SCHEMA_PROVIDER_GEMINI)


# ---------------------------------------------------------------------------
# 워커 끝에서 끝까지
# ---------------------------------------------------------------------------


def _run_worker(
    monkeypatch: pytest.MonkeyPatch, model: _Model, tier: str = mg.TIER_LITE
) -> dict[str, Any]:
    monkeypatch.setattr(settings, "app_env", "local")
    monkeypatch.setattr(settings, "py_ai_worker_token", TOKEN)
    monkeypatch.setattr(settings, "openai_api_key", "sk-test-dummy")
    monkeypatch.setattr(settings, "gemini_api_key", "")
    monkeypatch.setattr(ma, "_invoke_structured_model", model)
    monkeypatch.setattr(ma, "_openai_model_chain", lambda _b: [(BULK, "gpt-a"), (BULK, "gpt-b")])
    monkeypatch.setattr(
        mg,
        "decide_route",
        lambda *_a, **_k: mg.Route(tier, "테스트 고정", allowed=(tier,)),
    )
    with TestClient(create_app()) as client:
        res = client.post(WORKER_PATH, json=_worker_body(), headers={TOKEN_HEADER: TOKEN})
    assert res.status_code == 200, res.text
    return res.json()


def _menu_titles(data: dict[str, Any]) -> list[str]:
    return sorted(m["title"] for m in data["output"]["menus"])


def test_worker_kill_switch_off_is_the_phase256_behaviour(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    # 켠 실행(기본값): 그 형식 + 규칙 줄
    on = _Model(None)
    data_on = _run_worker(monkeypatch, on)
    assert on.shape == [("gpt-a", True)]
    assert _rule_lines(on.calls[0][1]) == 1
    assert data_on["trace"]["catalog"]["picked"] == 2
    assert "schema_fallback" not in data_on["trace"]["catalog"]

    # 끈 실행: 형식 인자도 규칙 줄도 없다(거절할 형식이 없으니 다시 부를 일도 없다)
    monkeypatch.setattr(settings, "ai_catalog_choice_enabled", False)
    off = _Model(_status_error(400))
    data_off = _run_worker(monkeypatch, off)
    assert off.shape == [("gpt-a", False)]
    assert off.calls[0][2] is None
    assert _rule_lines(off.calls[0][1]) == 0 and FIELD not in off.calls[0][1]
    assert off.calls[0][1] == ma.strip_catalog_choice_rule(on.calls[0][1])
    assert _menu_titles(data_off) == ["돼지고기김치찌개", "두부김치"]
    catalog = data_off["trace"]["catalog"]
    assert "picked" not in catalog and "not_in_list" not in catalog
    assert "schema_fallback" not in catalog
    assert len(data_off["usage"]) == 1


def test_worker_rejected_schema_gives_a_normal_phase256_result(
    monkeypatch: pytest.MonkeyPatch, clock: _Clock
) -> None:
    model = _Model(_status_error(400))
    data = _run_worker(monkeypatch, model)
    # 같은 모델: 그 형식 + 규칙 줄 → 고정 형식 + 규칙 줄 없음
    assert model.shape == [("gpt-a", True), ("gpt-a", False)]
    assert model.calls[1][2] is None
    assert _rule_lines(model.calls[0][1]) == 1 and _rule_lines(model.calls[1][1]) == 0
    assert model.calls[1][1] == ma.strip_catalog_choice_rule(model.calls[0][1])
    # 실행 요약: 표시만(고르는 칸의 수치는 없다), 수·코드뿐
    catalog = data["trace"]["catalog"]
    assert catalog["schema_fallback"] is True
    assert "picked" not in catalog and "not_in_list" not in catalog
    assert catalog["in_catalog"] == 2
    _assert_counts_only(data["trace"])
    # 사용량: 답이 온 호출 한 번
    assert len(data["usage"]) == 1
    assert FIELD not in _dumps(data["output"])

    # 끈 실행(Phase 256 동작)과 프롬프트·결과가 같다
    ma.reset_catalog_schema_rejections()
    monkeypatch.setattr(settings, "ai_catalog_choice_enabled", False)
    off = _Model(None)
    data_off = _run_worker(monkeypatch, off)
    assert model.calls[1][1] == off.calls[0][1]
    assert data["output"] == data_off["output"]
    assert data["notices"] == data_off["notices"]
    monkeypatch.setattr(settings, "ai_catalog_choice_enabled", True)

    # 다음 요청(29분 뒤): 처음부터 고정 형식 한 번 — 거절된 호출을 다시 보내지 않는다
    ma.note_catalog_schema_rejected(ma.SCHEMA_PROVIDER_OPENAI, 400)
    clock.advance(29 * 60)
    second = _Model(_status_error(400))
    data_second = _run_worker(monkeypatch, second)
    assert second.shape == [("gpt-a", False)]
    assert second.calls[0][1] == model.calls[1][1]
    assert data_second["output"] == data["output"]
    assert "schema_fallback" not in data_second["trace"]["catalog"]
    assert "picked" not in data_second["trace"]["catalog"]

    # 31분 뒤: 다시 그 형식으로 부른다. 제공자가 이제 받아들이면 고르는 칸이 쓰인다
    clock.advance(2 * 60)
    third = _Model(None)
    data_third = _run_worker(monkeypatch, third)
    assert third.shape == [("gpt-a", True)]
    assert data_third["trace"]["catalog"]["picked"] == 2
    assert "schema_fallback" not in data_third["trace"]["catalog"]
    assert _menu_titles(data_third) == ["돼지고기김치찌개", "두부김치"]


def test_worker_regeneration_after_a_rejection_uses_the_static_schema(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    """거절된 뒤의 다시 생성(지어낸 이름만 나와 한 번 더 만드는 차례)도 고정 형식이다."""
    from app.schemas.menu_recommendation import AvailableIngredient, RecommendedMenu

    invented = MenuRecommendationAgentOutput(
        menus=[
            RecommendedMenu(
                title=title,
                summary="요약",
                available_ingredients=[AvailableIngredient(name=n) for n in names],
            )
            for title, names in (
                ("샤인머스켓 미나리 오리엔탈 무침", ["샤인머스켓", "미나리"]),
                ("샤인머스켓 베이컨대파 크림치즈 김말이", ["샤인머스켓", "베이컨", "대파"]),
            )
        ]
    )
    model = _Model(_status_error(400), [invented])
    data = _run_worker(monkeypatch, model)
    assert model.shape == [("gpt-a", True), ("gpt-a", False), ("gpt-a", False)]
    assert "실제 요리 이름이 아닌 메뉴 2개를 뺐어요." in model.calls[2][1]
    assert _rule_lines(model.calls[2][1]) == 0
    assert _menu_titles(data) == ["돼지고기김치찌개", "두부김치"]
    assert data["trace"]["catalog"]["schema_fallback"] is True
    assert "picked" not in data["trace"]["catalog"]
    assert len(data["usage"]) == 2


@pytest.mark.parametrize("status", [429, 500])
def test_worker_429_and_5xx_keep_the_per_request_schema(
    monkeypatch: pytest.MonkeyPatch, status: int
) -> None:
    model = _Model(None)
    errors: list[BaseException] = [_status_error(status)]
    real_call = model.__call__

    def flaky(*args: Any, **kwargs: Any) -> MenuRecommendationAgentOutput:
        if errors:
            model.calls.append((args[0], args[2], kwargs.get("catalog_titles")))
            raise errors.pop(0)
        return real_call(*args, **kwargs)

    monkeypatch.setattr(settings, "app_env", "local")
    data = _run_worker(monkeypatch, flaky)  # type: ignore[arg-type]
    # 전과 같이 다음 모델로 넘어가고, 그 형식 그대로다
    assert model.shape == [("gpt-a", True), ("gpt-b", True)]
    assert data["trace"]["catalog"]["picked"] == 2
    assert "schema_fallback" not in data["trace"]["catalog"]
    assert not ma.catalog_schema_suppressed(ma.SCHEMA_PROVIDER_OPENAI)


class _Scripted:
    """`_invoke_structured_model` 대역: 호출 순서대로 대본을 따른다(받은 형식을 적는다)."""

    def __init__(self, steps: list[MenuRecommendationAgentOutput | BaseException]) -> None:
        self.steps = list(steps)
        self.calls: list[tuple[str, str, list[str] | None]] = []

    def __call__(
        self, model_name: str, system: str, user: str, *, on_message: Any = None, **kwargs: Any
    ) -> MenuRecommendationAgentOutput:
        self.calls.append((model_name, user, kwargs.get("catalog_titles")))
        step = self.steps.pop(0)
        if isinstance(step, BaseException):
            raise step
        if on_message is not None:
            on_message(
                AIMessage(
                    content="{}",
                    usage_metadata={"input_tokens": 9, "output_tokens": 1, "total_tokens": 10},
                )
            )
        return step

    @property
    def shape(self) -> list[tuple[str, bool]]:
        return [(model, bool(titles)) for model, _user, titles in self.calls]


def _invented(with_choice: bool) -> MenuRecommendationAgentOutput:
    from app.schemas.menu_recommendation import AvailableIngredient, RecommendedMenu

    extra = {"catalog_title": dc.CATALOG_NOT_IN_LIST} if with_choice else {}
    return MenuRecommendationAgentOutput(
        menus=[
            RecommendedMenu(
                title=title,
                summary="요약",
                available_ingredients=[AvailableIngredient(name=n) for n in names],
                **extra,
            )
            for title, names in (
                ("샤인머스켓 미나리 오리엔탈 무침", ["샤인머스켓", "미나리"]),
                ("샤인머스켓 베이컨대파 크림치즈 김말이", ["샤인머스켓", "베이컨", "대파"]),
            )
        ]
    )


def test_worker_timeout_on_the_per_request_schema_finishes_on_the_static_schema(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    """Phase 257: 그 형식의 호출이 시간 초과로 끝나면 다음 모델은 고정 형식으로 부른다(같은 모델을
    바로 다시 부르지 않는다). 결과는 고르는 칸을 요구하지 않은 실행과 같다."""
    good = _Model(None).good
    timeout = openai.APITimeoutError(request=httpx.Request("POST", "https://api.openai.com/v1"))
    model = _Scripted([timeout, good])
    data = _run_worker(monkeypatch, model)  # type: ignore[arg-type]
    assert model.shape == [("gpt-a", True), ("gpt-b", False)]
    assert _rule_lines(model.calls[0][1]) == 1 and _rule_lines(model.calls[1][1]) == 0
    assert model.calls[1][1] == ma.strip_catalog_choice_rule(model.calls[0][1])
    assert _menu_titles(data) == ["돼지고기김치찌개", "두부김치"]
    catalog = data["trace"]["catalog"]
    assert catalog["schema_fallback"] is True
    assert "picked" not in catalog and "not_in_list" not in catalog
    # 제공자를 기억하지는 않는다 — 다음 요청은 다시 그 형식으로 부른다
    assert not ma.catalog_schema_suppressed(ma.SCHEMA_PROVIDER_OPENAI)
    again = _Scripted([_Model(None).chosen])
    data_again = _run_worker(monkeypatch, again)  # type: ignore[arg-type]
    assert again.shape == [("gpt-a", True)]
    assert data_again["trace"]["catalog"]["picked"] == 2


def test_worker_counts_the_choice_only_for_generations_that_asked_for_it(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    """Phase 257: 첫 차례는 그 칸이 있는 형식(지어낸 이름 2개 → 후보 밖 2), 다시 생성한 차례는 고정
    형식(그 형식의 호출이 시간 초과 → 다음 모델은 고정 형식)이면, 다시 생성한 차례의 메뉴는 후보
    밖으로 세지 않는다(전에는 `catalog_choice` 가 True 로 남아 2개가 더 세어졌다)."""
    good = _Model(None).good
    timeout = openai.APITimeoutError(request=httpx.Request("POST", "https://api.openai.com/v1"))
    model = _Scripted([_invented(True), timeout, good])
    data = _run_worker(monkeypatch, model)  # type: ignore[arg-type]
    assert model.shape == [("gpt-a", True), ("gpt-a", True), ("gpt-b", False)]
    assert "실제 요리 이름이 아닌 메뉴 2개를 뺐어요." in model.calls[1][1]
    assert _menu_titles(data) == ["돼지고기김치찌개", "두부김치"]
    catalog = data["trace"]["catalog"]
    assert catalog["picked"] == 0
    assert catalog["not_in_list"] == 2  # 첫 차례의 2개뿐이다
    assert catalog["schema_fallback"] is True

    # 두 차례 모두 그 형식이면 전과 같이 차례마다 더한다
    both = _Scripted([_invented(True), _Model(None).chosen])
    data_both = _run_worker(monkeypatch, both)  # type: ignore[arg-type]
    assert both.shape == [("gpt-a", True), ("gpt-a", True)]
    assert data_both["trace"]["catalog"]["picked"] == 2
    assert data_both["trace"]["catalog"]["not_in_list"] == 2
    assert "schema_fallback" not in data_both["trace"]["catalog"]
