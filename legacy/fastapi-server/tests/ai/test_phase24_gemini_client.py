"""Tier 1 (Phase 24): httpx Gemini REST client — grounding, JSON schema, usage, fallbacks."""

from __future__ import annotations

import json
from collections.abc import Callable
from typing import Any

import httpx
import pytest

from app.schemas.menu_recommendation import MenuRecommendationAgentOutput
from app.services.gemini_client import (
    GeminiClient,
    GeminiError,
    GeminiResult,
    to_gemini_schema,
)

API_KEY = "gm-secret-key"


def _ok_payload(text: str = "결과", *, grounded: bool = False) -> dict[str, Any]:
    candidate: dict[str, Any] = {
        "content": {
            "parts": [
                {"text": "내부 사고", "thought": True},
                {"text": text},
            ]
        }
    }
    if grounded:
        candidate["groundingMetadata"] = {
            "webSearchQueries": ["김치찌개 레시피", "김치찌개 유튜브", "김치찌개 레시피"],
            "groundingChunks": [
                {"web": {"uri": "https://www.10000recipe.com/recipe/1", "title": "만개"}},
                {"web": {"uri": "https://www.youtube.com/watch?v=AbCdEfGhI_-"}},
            ],
        }
    return {
        "candidates": [candidate],
        "usageMetadata": {
            "promptTokenCount": 1200,
            "candidatesTokenCount": 300,
            "thoughtsTokenCount": 50,
            "totalTokenCount": 1550,
        },
    }


class _Recorder:
    def __init__(self, responder: Callable[[httpx.Request, int], httpx.Response]) -> None:
        self.requests: list[httpx.Request] = []
        self.responder = responder

    def __call__(self, request: httpx.Request) -> httpx.Response:
        self.requests.append(request)
        return self.responder(request, len(self.requests))

    def bodies(self) -> list[dict[str, Any]]:
        return [json.loads(r.content) for r in self.requests]

    def models(self) -> list[str]:
        return [r.url.path.rsplit("/", 1)[-1].split(":")[0] for r in self.requests]


def _client(recorder: _Recorder, **kwargs: Any) -> GeminiClient:
    return GeminiClient(
        api_key=API_KEY,
        model="gemini-3.8-flash",
        fallback_models=kwargs.pop(
            "fallback_models", ["gemini-3.5-flash-lite", "gemini-4-hydrogen"]
        ),
        thinking_budget=0,
        max_output_tokens=4000,
        http_client=httpx.Client(transport=httpx.MockTransport(recorder)),
        **kwargs,
    )


def test_grounded_search_request_and_usage_mapping() -> None:
    payload = _ok_payload("검색 요약", grounded=True)
    rec = _Recorder(lambda req, n: httpx.Response(200, json=payload))
    usages: list[GeminiResult] = []
    result = _client(rec).generate(
        "김치찌개 레시피 찾아줘", use_search=True, on_usage=usages.append
    )

    req = rec.requests[0]
    assert req.method == "POST"
    assert str(req.url) == (
        "https://generativelanguage.googleapis.com/v1beta/models/"
        "gemini-3.8-flash:generateContent"
    )
    assert req.headers["x-goog-api-key"] == API_KEY
    assert API_KEY not in str(req.url)  # key never in URL query
    body = rec.bodies()[0]
    assert body["tools"] == [{"google_search": {}}]
    assert "responseSchema" not in body["generationConfig"]
    assert "responseMimeType" not in body["generationConfig"]
    assert body["generationConfig"]["thinkingConfig"] == {"thinkingBudget": 0}
    assert body["generationConfig"]["maxOutputTokens"] == 4000

    assert result.text == "검색 요약"  # thought parts excluded
    assert result.model_name == "gemini-3.8-flash"
    assert (result.input_tokens, result.output_tokens, result.total_tokens) == (1200, 350, 1550)
    assert result.search_calls == 1
    assert result.web_search_queries == ["김치찌개 레시피", "김치찌개 유튜브"]
    assert result.grounding_urls == [
        "https://www.10000recipe.com/recipe/1",
        "https://www.youtube.com/watch?v=AbCdEfGhI_-",
    ]
    assert usages == [result]


def test_json_mode_uses_response_schema_without_search_tool() -> None:
    sample = MenuRecommendationAgentOutput(resolved_region="서울").model_dump_json()
    rec = _Recorder(lambda req, n: httpx.Response(200, json=_ok_payload(sample)))
    schema = to_gemini_schema(MenuRecommendationAgentOutput)
    result = _client(rec).generate("합성", system_instruction="규칙", response_schema=schema)
    body = rec.bodies()[0]
    assert "tools" not in body
    assert body["generationConfig"]["responseMimeType"] == "application/json"
    assert body["generationConfig"]["responseSchema"] == schema
    assert body["systemInstruction"] == {"parts": [{"text": "규칙"}]}
    assert result.search_calls == 0
    parsed = MenuRecommendationAgentOutput.model_validate(result.parse_json())
    assert parsed.resolved_region == "서울"


def test_search_and_schema_cannot_be_combined() -> None:
    rec = _Recorder(lambda req, n: httpx.Response(200, json=_ok_payload()))
    with pytest.raises(ValueError):
        _client(rec).generate("x", use_search=True, response_schema={"type": "OBJECT"})
    assert rec.requests == []


@pytest.mark.parametrize("failing_status", [429, 503, 404])
def test_fallback_models_tried_in_order(failing_status: int) -> None:
    def responder(req: httpx.Request, n: int) -> httpx.Response:
        if n == 1:
            return httpx.Response(failing_status, json={"error": {"message": "quota"}})
        return httpx.Response(200, json=_ok_payload("폴백 결과"))

    rec = _Recorder(responder)
    usages: list[GeminiResult] = []
    result = _client(rec).generate("x", on_usage=usages.append)
    assert rec.models() == ["gemini-3.8-flash", "gemini-3.5-flash-lite"]
    assert result.model_name == "gemini-3.5-flash-lite"  # actual model recorded
    assert usages[0].model_name == "gemini-3.5-flash-lite"


def test_all_models_rate_limited_raises_quota_error() -> None:
    rec = _Recorder(lambda req, n: httpx.Response(429, json={}))
    with pytest.raises(GeminiError) as exc_info:
        _client(rec).generate("x")
    assert exc_info.value.quota_exhausted is True
    assert exc_info.value.status_code == 429
    assert rec.models() == ["gemini-3.8-flash", "gemini-3.5-flash-lite", "gemini-4-hydrogen"]
    assert API_KEY not in str(exc_info.value)


def test_empty_fallback_list_does_not_retry_other_models() -> None:
    rec = _Recorder(lambda req, n: httpx.Response(429, json={}))
    with pytest.raises(GeminiError):
        _client(rec, fallback_models=[]).generate("x")
    assert rec.models() == ["gemini-3.8-flash"]


def test_non_fallback_server_error_stops_immediately() -> None:
    rec = _Recorder(lambda req, n: httpx.Response(500, json={}))
    with pytest.raises(GeminiError) as exc_info:
        _client(rec).generate("x")
    assert exc_info.value.quota_exhausted is False
    assert len(rec.requests) == 1


def test_thinking_config_rejected_retries_once_without_it() -> None:
    def responder(req: httpx.Request, n: int) -> httpx.Response:
        body = json.loads(req.content)
        if "thinkingConfig" in body["generationConfig"]:
            return httpx.Response(400, json={"error": {"message": "thinking not supported"}})
        return httpx.Response(200, json=_ok_payload("ok"))

    rec = _Recorder(responder)
    result = _client(rec).generate("x")
    assert result.text == "ok"
    bodies = rec.bodies()
    assert len(bodies) == 2
    assert "thinkingConfig" in bodies[0]["generationConfig"]
    assert "thinkingConfig" not in bodies[1]["generationConfig"]
    assert rec.models() == ["gemini-3.8-flash", "gemini-3.8-flash"]


def test_empty_candidate_still_reports_usage_then_errors() -> None:
    payload = _ok_payload("")
    payload["candidates"][0]["content"]["parts"] = []
    rec = _Recorder(lambda req, n: httpx.Response(200, json=payload))
    usages: list[GeminiResult] = []
    with pytest.raises(GeminiError):
        _client(rec).generate("x", on_usage=usages.append)
    assert len(usages) == 1 and usages[0].total_tokens == 1550


def test_network_error_and_unconfigured_key() -> None:
    def boom(req: httpx.Request, n: int) -> httpx.Response:
        raise httpx.ConnectError("down")

    with pytest.raises(GeminiError) as exc_info:
        _client(_Recorder(boom)).generate("x")
    assert exc_info.value.status_code is None
    with pytest.raises(GeminiError):
        GeminiClient(api_key="").generate("x")


def test_missing_total_token_count_falls_back_to_sum() -> None:
    payload = _ok_payload("ok")
    payload["usageMetadata"] = {"promptTokenCount": 10, "candidatesTokenCount": 5}
    rec = _Recorder(lambda req, n: httpx.Response(200, json=payload))
    result = _client(rec).generate("x")
    assert result.total_tokens == 15


def test_to_gemini_schema_inlines_refs_and_nullable() -> None:
    schema = to_gemini_schema(MenuRecommendationAgentOutput)
    dumped = json.dumps(schema)
    assert "$ref" not in dumped and "$defs" not in dumped
    assert '"default"' not in dumped and '"maxLength"' not in dumped
    assert schema["type"] == "OBJECT"
    assert "title" not in schema  # schema keyword dropped (property names are kept)
    menu = schema["properties"]["menus"]["items"]
    assert menu["type"] == "OBJECT"
    assert "title" not in menu
    assert menu["properties"]["title"]["type"] == "STRING"
    assert menu["properties"]["youtube_url"] == {"type": "STRING", "nullable": True}
    # Phase 263: 가격 칸은 응답 형식에 없다(부족 재료는 이름·필요량·분류만)
    missing = menu["properties"]["missing_ingredients"]["items"]
    assert list(missing["properties"]) == ["name", "required_amount", "category"]
    for gone in ("nearby_mart_options", "online_shopping_options", "estimated_missing_cost",
                 "price_krw", "store_name"):
        assert gone not in dumped, gone
