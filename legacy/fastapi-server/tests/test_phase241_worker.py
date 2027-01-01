"""Phase 241 (Python AI worker):

1. 사용량 기록 — 요청을 보낸 뒤 시간 초과 등으로 사용량을 받지 못한 호출은 예약 추정치로
   기록한다(Rust `call_bucket`·`grounded_research` 와 같은 규칙). 보내지 못한 오류는 세지 않는다.
   OpenAI `insufficient_quota` 는 남은 모델을 건너뛴다.
2. 실행 요약 `trace` — 노드별 시간·수치만 담아 워커 응답에 더하고, 요약 한 줄을 INFO 로 남긴다.
"""

from __future__ import annotations

import json
import logging
from typing import Any

import httpx
import openai
import pytest
from langchain_core.messages import AIMessage

from app.core.config import settings
from app.schemas.menu_recommendation import MenuRecommendationAgentOutput, RecommendedMenu
from app.services import menu_agent
from app.services import menu_graph as mg
from app.services.ai_quota import (
    BUCKET_GEMINI_FREE,
    BUCKET_OPENAI_BULK,
    TASK_RECIPE_RESEARCH,
    TASK_ROLES,
    TASK_SYNTHESIS,
    TASK_TIMEOUT_ESTIMATE,
    AiUsageContext,
    MemoryUsageStore,
    WorkerDeadlineExceeded,
    bucket_configs,
)
from app.services.gemini_client import GeminiError, GeminiResult
from app.services.menu_agent import LlmCallLimitExceeded
from tests.test_phase148_worker_route import (
    _body,
    _compile,
    _onion,
    _out,
    _post,
    _Rec,
    _state,
    _tofu,
    env,  # noqa: F401 - pytest fixture
)

# Phase 267: 이 파일의 장면(쓸 메뉴가 하나 남음)은 목록의 후보로 채우기 전의 동작을 본다
pytestmark = pytest.mark.usefixtures("no_partial_fill")

CHAIN = [("openai_bulk", "m-1"), ("openai_bulk", "m-2"), ("openai_premium", "m-3")]
REQUEST = httpx.Request("POST", "https://api.openai.com/v1/chat/completions")
USAGE_KEYS = {
    "provider", "model_name", "task_role", "input_tokens", "output_tokens", "total_tokens",
    "search_calls",
}


def _good() -> MenuRecommendationAgentOutput:
    return MenuRecommendationAgentOutput(menus=[RecommendedMenu(title="두부조림", summary="s")])


def _ctx() -> AiUsageContext:
    return AiUsageContext(store=MemoryUsageStore(), strict=True)


def _caused(exc: Exception, cause: Exception) -> Exception:
    exc.__cause__ = cause
    return exc


def _status_error(status: int, code: str) -> openai.APIStatusError:
    response = httpx.Response(status, request=REQUEST)
    cls = openai.RateLimitError if status == 429 else openai.InternalServerError
    return cls(f"Error code: {status}", response=response, body={"code": code, "type": code})


def _script(
    monkeypatch: pytest.MonkeyPatch, script: list[Any], *, usage: bool = False
) -> list[str]:
    """`_invoke_structured_model` 대역: 항목이 예외면 던지고, 아니면 결과를 돌려준다."""
    calls: list[str] = []

    def fake(model_name: str, system: str, user: str, *, on_message: Any = None,
             **_limits: Any) -> MenuRecommendationAgentOutput:
        calls.append(model_name)
        item = script.pop(0) if script else _good()
        if isinstance(item, Exception):
            raise item
        if usage and on_message is not None:
            on_message(AIMessage(content="{}", usage_metadata={
                "input_tokens": 900, "output_tokens": 100, "total_tokens": 1000}))
        return item

    monkeypatch.setattr(menu_agent, "_invoke_structured_model", fake)
    monkeypatch.setattr(menu_agent, "_openai_model_chain", lambda _bucket: list(CHAIN))
    return calls


def _entries(ctx: AiUsageContext) -> list[tuple[str, str, str, int, int, int, int]]:
    return [
        (e.provider, e.model_name, e.task_role, e.input_tokens, e.output_tokens,
         e.total_tokens, e.search_calls)
        for e in ctx.records
    ]


def _estimate(bucket: str, search_calls: int = 0) -> tuple[str, str, str, int, int, int, int]:
    return (
        bucket,
        bucket_configs()[bucket].model_name,
        "TIMEOUT_ESTIMATE",
        0,
        0,
        settings.ai_menu_estimated_tokens_per_run,
        search_calls,
    )


# ---------------------------------------------------------------------------
# 1. 사용량 추정치 기록
# ---------------------------------------------------------------------------


def test_estimate_task_role_matches_rust_and_is_not_a_call_role() -> None:
    assert TASK_TIMEOUT_ESTIMATE == "TIMEOUT_ESTIMATE"
    assert TASK_TIMEOUT_ESTIMATE not in TASK_ROLES
    assert settings.ai_menu_estimated_tokens_per_run > 0


@pytest.mark.parametrize(
    "timeout_exc",
    [
        openai.APITimeoutError(request=REQUEST),
        _caused(openai.APITimeoutError(request=REQUEST), httpx.ReadTimeout("read")),
        TimeoutError("slow"),
        _caused(openai.APIConnectionError(request=REQUEST), httpx.RemoteProtocolError("cut")),
    ],
)
def test_timeout_records_one_estimate_then_tries_next_model(
    monkeypatch: pytest.MonkeyPatch, timeout_exc: Exception
) -> None:
    ctx = _ctx()
    calls = _script(monkeypatch, [timeout_exc, _good()])
    out, model = menu_agent._call_bucket(ctx, BUCKET_OPENAI_BULK, TASK_SYNTHESIS, "sys", "user")
    assert model == "m-2" and out.menus[0].title == "두부조림"
    assert calls == ["m-1", "m-2"]
    # 예약한 버킷·그 버킷의 기본 모델, 입력·출력 0, 합계 = 실행당 추정 토큰, 검색 0
    assert _entries(ctx) == [_estimate(BUCKET_OPENAI_BULK)]


def test_estimate_follows_real_usage_and_is_recorded_once_per_bucket_call(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    ctx = _ctx()
    # 두 모델이 연달아 시간 초과 → 추정치는 버킷 호출당 한 번(Rust: 예약당 한 번)
    calls = _script(monkeypatch, [TimeoutError("a"), TimeoutError("b"), _good()], usage=True)
    _out_, model = menu_agent._call_bucket(ctx, BUCKET_OPENAI_BULK, TASK_SYNTHESIS, "s", "u")
    assert model == "m-3" and calls == ["m-1", "m-2", "m-3"]
    assert _entries(ctx) == [
        ("openai_premium", "m-3", "SYNTHESIS", 900, 100, 1000, 0),
        _estimate(BUCKET_OPENAI_BULK),
    ]


def test_estimate_recorded_when_every_model_times_out(monkeypatch: pytest.MonkeyPatch) -> None:
    ctx = _ctx()
    _script(monkeypatch, [TimeoutError("a"), TimeoutError("b"), TimeoutError("c")])
    with pytest.raises(TimeoutError):
        menu_agent._call_bucket(ctx, BUCKET_OPENAI_BULK, TASK_SYNTHESIS, "s", "u")
    assert _entries(ctx) == [_estimate(BUCKET_OPENAI_BULK)]


@pytest.mark.parametrize(
    "pre_send_exc",
    [
        # 연결 실패(거부·연결 시간 초과)
        _caused(openai.APIConnectionError(request=REQUEST), httpx.ConnectError("refused")),
        _caused(openai.APITimeoutError(request=REQUEST), httpx.ConnectTimeout("connect")),
        openai.APIConnectionError(request=REQUEST),
        # 설정 없음·보내기 전 검증
        openai.OpenAIError("The api_key client option must be set"),
        ValueError("bad request before send"),
        RuntimeError("boom"),
        # 응답을 받은 오류(4xx·5xx)는 토큰을 쓰지 않았다
        _status_error(500, "server_error"),
        _status_error(429, "rate_limit_exceeded"),
    ],
)
def test_pre_send_and_status_errors_record_nothing(
    monkeypatch: pytest.MonkeyPatch, pre_send_exc: Exception
) -> None:
    ctx = _ctx()
    calls = _script(monkeypatch, [pre_send_exc, _good()])
    _o, model = menu_agent._call_bucket(ctx, BUCKET_OPENAI_BULK, TASK_SYNTHESIS, "s", "u")
    assert model == "m-2" and calls == ["m-1", "m-2"]
    assert ctx.records == []


@pytest.mark.parametrize(
    ("exc", "expected"),
    [
        (WorkerDeadlineExceeded("worker deadline too close"), False),  # 보내지 않고 건너뜀
        (LlmCallLimitExceeded(20), False),
        (GeminiError("GEMINI_API_KEY is not configured"), False),
        (GeminiError("Gemini network error (ConnectError)"), False),
        (GeminiError("Gemini network error (ConnectTimeout)"), False),
        (GeminiError("Gemini HTTP 503 (m)", status_code=503), False),
        (GeminiError("Gemini HTTP 429 (m)", status_code=429, quota_exhausted=True), False),
        (GeminiError("Gemini network error (ReadTimeout)"), True),
        (GeminiError("Gemini network error (BodyReadError)"), True),
        (GeminiError("Gemini network error (RemoteProtocolError)"), True),
        (GeminiError("Gemini returned non-JSON response", status_code=200), True),
        (menu_agent.StructuredOutputError("parse failed", "raw"), False),
    ],
)
def test_may_have_consumed_rule(exc: Exception, expected: bool) -> None:
    assert menu_agent._may_have_consumed(exc) is expected


class _Gemini:
    """`GeminiClient` 대역: 스크립트 항목이 예외면 던진다(사용량을 먼저 보고할 수도 있다)."""

    script: list[Any] = []
    report_usage_before_error = False

    def __init__(self, *_a: Any, **_kw: Any) -> None:
        pass

    def generate(self, prompt: str, *, on_usage: Any = None, **kw: Any) -> GeminiResult:
        item = _Gemini.script.pop(0)
        result = GeminiResult(
            text=item if isinstance(item, str) else "", model_name="gemini-test",
            input_tokens=40, output_tokens=5, total_tokens=45,
            search_calls=1 if kw.get("use_search") else 0, has_usage=True,
        )
        if isinstance(item, Exception):
            if _Gemini.report_usage_before_error and on_usage is not None:
                on_usage(result)
            raise item
        if on_usage is not None:
            on_usage(result)
        return result


@pytest.fixture()
def gemini(monkeypatch: pytest.MonkeyPatch) -> type[_Gemini]:
    monkeypatch.setattr(settings, "gemini_api_key", "gm-test")
    monkeypatch.setattr(menu_agent, "GeminiClient", _Gemini)
    _Gemini.script = []
    _Gemini.report_usage_before_error = False
    return _Gemini


def test_grounded_search_timeout_counts_the_search(gemini: type[_Gemini]) -> None:
    ctx = _ctx()
    gemini.script = [GeminiError("Gemini network error (ReadTimeout)")]
    assert menu_agent.grounded_research(ctx, TASK_RECIPE_RESEARCH, "질의") is None
    assert ctx.search_skipped is True
    # 검색 예약이었으므로 검색 1회 + 추정 토큰
    assert _entries(ctx) == [_estimate(BUCKET_GEMINI_FREE, search_calls=1)]
    assert ctx.statuses()[BUCKET_GEMINI_FREE].searches_used == 1


@pytest.mark.parametrize(
    "exc",
    [
        GeminiError("Gemini network error (ConnectError)"),
        GeminiError("GEMINI_API_KEY is not configured"),
        GeminiError("Gemini HTTP 429 (m)", status_code=429, quota_exhausted=True),
    ],
)
def test_grounded_search_unsent_error_is_not_counted(
    gemini: type[_Gemini], exc: GeminiError
) -> None:
    ctx = _ctx()
    gemini.script = [exc]
    assert menu_agent.grounded_research(ctx, TASK_RECIPE_RESEARCH, "질의") is None
    assert ctx.records == []


def test_grounded_search_error_with_reported_usage_is_not_estimated_twice(
    gemini: type[_Gemini],
) -> None:
    ctx = _ctx()
    gemini.report_usage_before_error = True
    gemini.script = [GeminiError("Gemini returned an empty candidate", status_code=200)]
    assert menu_agent.grounded_research(ctx, TASK_RECIPE_RESEARCH, "질의") is None
    assert _entries(ctx) == [
        (BUCKET_GEMINI_FREE, "gemini-test", "RECIPE_RESEARCH", 40, 5, 45, 1)
    ]


def test_gemini_structured_timeout_records_estimate(gemini: type[_Gemini]) -> None:
    ctx = _ctx()
    gemini.script = [GeminiError("Gemini network error (ReadTimeout)")]
    with pytest.raises(GeminiError):
        menu_agent._call_bucket(ctx, BUCKET_GEMINI_FREE, TASK_SYNTHESIS, "s", "u")
    assert _entries(ctx) == [_estimate(BUCKET_GEMINI_FREE)]


def test_insufficient_quota_stops_the_model_chain(monkeypatch: pytest.MonkeyPatch) -> None:
    ctx = _ctx()
    calls = _script(monkeypatch, [_status_error(429, "insufficient_quota"), _good()])
    with pytest.raises(openai.RateLimitError):
        menu_agent._call_bucket(ctx, BUCKET_OPENAI_BULK, TASK_SYNTHESIS, "s", "u")
    assert calls == ["m-1"]  # 뒤 모델은 부르지 않는다
    assert ctx.openai_insufficient_quota is True
    assert ctx.records == []  # 429 는 토큰을 쓰지 않았다
    assert menu_agent._skip_openai_bucket(ctx, "openai_premium") is True
    assert menu_agent._skip_openai_bucket(ctx, BUCKET_GEMINI_FREE) is False


def test_plain_rate_limit_still_tries_the_next_model(monkeypatch: pytest.MonkeyPatch) -> None:
    ctx = _ctx()
    calls = _script(monkeypatch, [_status_error(429, "rate_limit_exceeded"), _good()])
    _o, model = menu_agent._call_bucket(ctx, BUCKET_OPENAI_BULK, TASK_SYNTHESIS, "s", "u")
    assert model == "m-2" and calls == ["m-1", "m-2"]
    assert ctx.openai_insufficient_quota is False


def test_insufficient_quota_skips_other_openai_buckets_in_routing(
    monkeypatch: pytest.MonkeyPatch, gemini: type[_Gemini]
) -> None:
    monkeypatch.setattr(settings, "openai_api_key", "sk-test-dummy")
    ctx = AiUsageContext(store=MemoryUsageStore(), strict=True, provider_preference="openai")
    calls = _script(monkeypatch, [_status_error(429, "insufficient_quota")])
    monkeypatch.setattr(
        ctx, "route", lambda _role: ["openai_premium", BUCKET_OPENAI_BULK, BUCKET_GEMINI_FREE]
    )
    gemini.script = ['{"menus": [{"title": "두부조림", "summary": "s"}]}']
    out, model = menu_agent.synthesize_with_routing(ctx, "s", "u")
    assert calls == ["m-1"]  # 다음 OpenAI 버킷은 건너뛰고 Gemini 로
    assert model == "gemini-test" and out.menus[0].title == "두부조림"


def test_worker_response_reports_estimate_in_the_existing_usage_schema(
    env: dict[str, Any],  # noqa: F811
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    calls = _script(
        monkeypatch, [openai.APITimeoutError(request=REQUEST), _out(_tofu(), _onion())],
        usage=True,
    )
    res = _post(_body(2))
    assert res.status_code == 200, res.text
    usage = res.json()["usage"]
    assert calls == ["m-1", "m-2"]
    assert all(set(u) == USAGE_KEYS for u in usage)  # 계약에 새 항목 없음
    assert usage == [
        {"provider": "openai_bulk", "model_name": "m-2", "task_role": "SYNTHESIS",
         "input_tokens": 900, "output_tokens": 100, "total_tokens": 1000, "search_calls": 0},
        {"provider": "openai_bulk",
         "model_name": bucket_configs()[BUCKET_OPENAI_BULK].model_name,
         "task_role": "TIMEOUT_ESTIMATE", "input_tokens": 0, "output_tokens": 0,
         "total_tokens": settings.ai_menu_estimated_tokens_per_run, "search_calls": 0},
    ]


# ---------------------------------------------------------------------------
# 2. 실행 요약(trace)
# ---------------------------------------------------------------------------

TRACE_KEYS = {
    # Phase 263: 가격 조사 수치(`price_lookup`)는 없앴다
    "nodes", "total_ms", "generations", "menus", "rejections", "dropped",
    "fallback", "route", "research", "llm_calls",
    "catalog",  # Phase 250: 실제 요리 목록 {candidates, in_catalog, off_catalog}
    # Phase 268: 고른 뒤 링크 찾기 {searched, cached, attached, skipped_quota}
    "links",
}
# Phase 250: build_context 다음에 candidate_dishes 노드가 생겼다
SIMPLE_NODES = [
    "prioritize_inventory", "build_context", "candidate_dishes", "route_decision", "generate",
    "verify_and_match", "policy_filter", "rerank", "explain",
    "attach_links",  # Phase 268: 마지막 노드
]
# 요약에 나오면 안 되는 글: 재료·메뉴 이름, 지역, 사유 문장, URL
FORBIDDEN = ["두부", "양파", "대파", "조림", "볶음", "서울", "마포", "간단히", "http", "요약"]


def _trace_lines(caplog: pytest.LogCaptureFixture) -> list[str]:
    return [r.getMessage() for r in caplog.records
            if r.getMessage().startswith("menu_graph trace request_id=")]


def test_worker_trace_for_a_simple_run(
    env: dict[str, Any],  # noqa: F811
    caplog: pytest.LogCaptureFixture,
) -> None:
    caplog.set_level(logging.INFO, logger="app.worker")
    from fastapi.testclient import TestClient

    from app.worker import WORKER_PATH, create_app
    from tests.test_phase148_worker_route import HEADERS

    with TestClient(create_app()) as client:
        res = client.post(
            WORKER_PATH, json=_body(2), headers={**HEADERS, "X-Request-ID": "req-241-abc"}
        )
    assert res.status_code == 200, res.text
    body = res.json()
    trace = body["trace"]
    assert set(trace) == TRACE_KEYS
    assert [n["node"] for n in trace["nodes"]] == SIMPLE_NODES
    assert all(set(n) == {"node", "ms"} and isinstance(n["ms"], int) and n["ms"] >= 0
               for n in trace["nodes"])
    assert isinstance(trace["total_ms"], int) and trace["total_ms"] >= 0
    assert trace["generations"] == 1 and trace["menus"] == 2
    assert trace["rejections"] == {}
    assert trace["dropped"] == {"avoid": 0, "cook_time": 0, "fridge_only": 0, "verification": 0}
    assert trace["research"] == {"recipe_cache_hit": False, "searches": 0}
    assert trace["llm_calls"] == 1
    assert "price_lookup" not in trace
    # Phase 268: lite 등급은 검색하지 않는다(기억해 둔 링크도 없다)
    assert trace["links"] == {"searched": 0, "cached": 0, "attached": 0, "skipped_quota": 0}
    assert trace["route"] == {"tier": "lite", "decided_by": "rules"}
    assert trace["fallback"] == {
        "regenerate_failed": False, "fallback_notice": False, "search_skipped": False,
    }
    # 수치만: 재료·메뉴 이름, 지역, 사유 문장, URL 이 없다
    text = json.dumps(trace, ensure_ascii=False)
    assert not [word for word in FORBIDDEN if word in text]
    assert len(text.encode("utf-8")) < 1024
    # 요약 한 줄은 요청당 한 번, 요청 번호와 함께
    (line,) = _trace_lines(caplog)
    assert line.startswith("menu_graph trace request_id=req-241-abc total_ms=")
    assert "nodes=prioritize_inventory:" in line and ",generate:" in line
    assert "generations=1 rejections=0 menus=2 llm_calls=1 tier=lite" in line
    assert not [word for word in FORBIDDEN if word in line]


def test_worker_trace_for_a_regenerate_run(env: dict[str, Any]) -> None:  # noqa: F811
    env["outputs"] = [_out(_tofu()), _out(_onion())]
    res = _post(_body(2))
    assert res.status_code == 200, res.text
    trace = res.json()["trace"]
    names = [n["node"] for n in trace["nodes"]]
    loop = ["generate", "verify_and_match", "policy_filter"]
    assert names == [
        "prioritize_inventory", "build_context", "candidate_dishes", "route_decision", *loop,
        *loop, "rerank", "explain", "attach_links",
    ]
    assert trace["generations"] == 2 and trace["llm_calls"] == 2
    assert trace["route"] == {"tier": "standard", "decided_by": "rules", "escalated_from": "lite"}
    assert not [w for w in FORBIDDEN if w in json.dumps(trace, ensure_ascii=False)]


def test_trace_failure_does_not_fail_the_run(
    env: dict[str, Any],  # noqa: F811
    monkeypatch: pytest.MonkeyPatch,
    caplog: pytest.LogCaptureFixture,
) -> None:
    caplog.set_level(logging.INFO)

    def boom(_state: Any) -> dict[str, Any]:
        raise RuntimeError("trace builder broke")

    monkeypatch.setattr(mg, "build_trace", boom)
    res = _post(_body(2))
    assert res.status_code == 200, res.text
    body = res.json()
    assert "trace" not in body
    assert len(body["output"]["menus"]) == 2 and body["route"]["tier"] == "lite"
    assert _trace_lines(caplog) == []


def test_trace_enrichment_failure_does_not_fail_the_run(
    env: dict[str, Any],  # noqa: F811
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    def boom(*_a: Any, **_kw: Any) -> dict[str, Any]:
        raise RuntimeError("finish broke")

    monkeypatch.setattr(mg, "finish_trace", boom)
    res = _post(_body(2))
    assert res.status_code == 200, res.text
    assert "trace" not in res.json()


def test_oversized_or_unserialisable_trace_is_left_out() -> None:
    from app import worker

    assert worker._response_trace(None, "-") is None
    assert worker._response_trace({"nodes": [], "x": object()}, "-") is None
    assert worker._response_trace({"nodes": [], "pad": "x" * worker.MAX_TRACE_BYTES}, "-") is None


def test_graph_trace_counts_rejections_without_names_and_has_no_price_step() -> None:
    # 냉장고 재료만: 냉장고에 없는 재료(대파)가 든 메뉴는 빠진다 → 사유 코드별 수만 남는다
    rec = _Rec([_out(_tofu(["대파"]), _onion()), _out(_onion())])
    final = _compile(rec, mg.Route("standard", "검색")).invoke(_state(fridge_only=True))
    trace = final["trace"]
    assert trace["rejections"] == {"non_fridge_ingredient": 1}
    assert trace["dropped"]["fridge_only"] == 1
    assert trace["generations"] == 2
    assert not [w for w in FORBIDDEN if w in json.dumps(trace, ensure_ascii=False)]

    rec2 = _Rec([_out(_tofu(["대파", "간장"]), _onion())])
    final2 = _compile(rec2, mg.Route("standard", "검색")).invoke(_state())
    trace2 = final2["trace"]
    # Phase 263: 부족 재료가 있어도 가격 조사 단계·수치가 없다
    assert "price_lookup" not in trace2
    assert "price_lookup" not in [n["node"] for n in trace2["nodes"]]
    assert "간장" not in json.dumps(trace2, ensure_ascii=False)


def test_build_trace_is_counts_only_for_hostile_state() -> None:
    state = {
        "trace_meta": {"nodes": [{"node": "generate", "ms": 5}], "verify_dropped": 2},
        "generations": 2,
        "kept_menus": [object()],
        "rejections": [
            {"title": "두부조림", "reason": "avoid_ingredient", "names": ["두부"]},
            {"title": "양파볶음", "reason": "cook_time_over", "names": []},
            {"title": "x", "reason": "두부를 넣은 사유 문장"},
        ],
        "avoid_dropped": 1,
        "cook_dropped": 1,
        "fallback_notice": "양파가 부족해요",
        "regenerate_failed": True,
        "price_stats": {"requested": 3, "found": 1, "sources": {"두부 가게": 4, "NEARBY_MART": 1}},
        "route": {"tier": "두부", "reason": "양파 사유", "decided_by": "rules",
                  "escalated_from": "lite", "limit": "quota_short"},
    }
    trace = mg.build_trace(state)
    assert trace["rejections"] == {"avoid_ingredient": 1, "cook_time_over": 1, "other": 1}
    assert trace["dropped"] == {"avoid": 1, "cook_time": 1, "fridge_only": 0, "verification": 2}
    # Phase 263: 상태에 옛 가격 조사 수치(`price_stats`)가 있어도 요약에 싣지 않는다
    assert "price_lookup" not in trace
    assert trace["route"] == {
        "tier": None, "decided_by": "rules", "escalated_from": "lite", "limit": "quota_short",
    }
    assert trace["fallback"] == {"regenerate_failed": True, "fallback_notice": True}
    # Phase 250: 제목이 없는 값은 목록 밖으로 센다(수치만)
    assert trace["catalog"] == {"candidates": 0, "in_catalog": 0, "off_catalog": 1}
    assert trace["total_ms"] == 5
    assert not [w for w in ("두부", "양파") if w in json.dumps(trace, ensure_ascii=False)]


def test_node_list_is_capped_and_trace_stays_small() -> None:
    node = mg._timed_node("generate", lambda _s: {"generations": 1})
    state: dict[str, Any] = {}
    for _ in range(mg.TRACE_MAX_NODES + 7):
        state = {**state, **node(state)}  # type: ignore[arg-type]
    assert len(state["trace_meta"]["nodes"]) == mg.TRACE_MAX_NODES == 40
    trace = mg.finish_trace(
        mg.build_trace(state), llm_calls=20, searches=3, recipe_cache_hit=True,
        search_skipped=True,
    )
    assert len(trace["nodes"]) == 40 and trace["nodes_dropped"] == 7
    assert trace["research"] == {"recipe_cache_hit": True, "searches": 3}
    assert len(json.dumps(trace).encode("utf-8")) < 4096


def test_timed_node_failure_in_trace_bookkeeping_keeps_the_node_result() -> None:
    node = mg._timed_node("explain", lambda _s: {"agent_output": "ok"}, last=True)
    # trace_meta 가 깨져 있어도(목록이 아님) 노드 결과는 그대로
    out = node({"trace_meta": {"nodes": 5}})  # type: ignore[typeddict-item]
    assert out["agent_output"] == "ok" and "trace" not in out
