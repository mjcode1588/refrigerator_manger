"""Tier 2: Real LangGraph StateGraph compilation, node transitions, parsing, and error handling."""

from __future__ import annotations

from types import SimpleNamespace
from typing import Any

import pytest
from langchain_core.messages import AIMessage

from app.core.config import settings
from app.core.errors import AppError
from app.schemas.menu_recommendation import (
    MenuRecommendationAgentOutput,
    MenuRecommendationRequest,
)
from app.services.menu_agent import (
    build_menu_graph,
    generate_menu_recommendation,
    parse_supervisor_result,
)
from tests.ai.conftest import make_sample_agent_output


class _StubSupervisor:
    """Minimal Runnable-compatible stub to test the outer LangGraph StateGraph."""

    def __init__(self, response: dict[str, Any] | Exception) -> None:
        self.response = response
        self.invocations: list[tuple[dict[str, Any], dict[str, Any] | None]] = []

    def invoke(
        self,
        payload: dict[str, Any],
        config: dict[str, Any] | None = None,
    ) -> dict[str, Any]:
        self.invocations.append((payload, config))
        if isinstance(self.response, Exception):
            raise self.response
        return self.response


def test_langgraph_stategraph_executes_all_nodes_and_verifies_output(
    sample_inventory_snapshot: list[dict[str, Any]],
) -> None:
    raw_output = make_sample_agent_output(
        recipe_url="javascript:xss()",
        matched_item_id=None,
    )
    stub_supervisor = _StubSupervisor({"structured_response": raw_output})
    compiled = build_menu_graph(stub_supervisor, recursion_limit=11)

    # Verify expected nodes exist in the compiled LangGraph topology (Phase 146 node split)
    graph_nodes = set(compiled.get_graph().nodes.keys())
    assert {
        "prioritize_inventory",
        "build_context",
        "generate",
        "verify_and_match",
        "policy_filter",
        "rerank",
        "explain",
    }.issubset(graph_nodes)

    final_state = compiled.invoke(
        {
            "inventory": sample_inventory_snapshot,
            "request_context": MenuRecommendationRequest(servings=2).model_dump(mode="json"),
            "resolved_region": "서울 강남구 역삼동",
            "preferred_marts": "이마트,쿠팡",
            "agent_output": None,
        }
    )

    # Confirm supervisor received prompt + recursion_limit config
    assert len(stub_supervisor.invocations) == 1
    payload, config = stub_supervisor.invocations[0]
    # Phase 261: 동네 기능을 없앴다 — 상태에 지역이 실려 와도 프롬프트에는 없다
    assert "서울 강남구 역삼동" not in payload["messages"][0]["content"]
    assert "기준 지역" not in payload["messages"][0]["content"]
    assert "돼지고기 앞다리살" in payload["messages"][0]["content"]
    assert config == {"recursion_limit": 11}

    # Confirm verify_and_match node sanitized URL and re-matched DB item_id
    output: MenuRecommendationAgentOutput = final_state["agent_output"]
    assert output.menus[0].recipe_url is None
    assert output.menus[0].available_ingredients[0].matched_item_id == 101
    # Phase 263: 가격 후보·예상 비용은 만들지 않는다
    assert output.menus[0].estimated_missing_cost_nearby_krw is None
    assert output.menus[0].missing_ingredients[0].nearby_mart_options == []
    assert output.menus[0].estimated_missing_cost_online_krw is None


def test_parse_supervisor_result_handles_all_four_response_formats() -> None:
    sample = make_sample_agent_output()

    # 1. Pydantic model instance
    parsed_model = parse_supervisor_result({"structured_response": sample})
    assert parsed_model.menus[0].title == sample.menus[0].title

    # 2. Dict structured_response
    parsed_dict = parse_supervisor_result(
        {"structured_response": sample.model_dump(mode="json")}
    )
    assert parsed_dict.resolved_region == sample.resolved_region

    # 3. Fallback JSON string in messages[-1].content
    parsed_str = parse_supervisor_result(
        {"messages": [AIMessage(content=sample.model_dump_json())]}
    )
    assert parsed_str.menus[0].recipe_source == "만개의레시피"

    # 4. Fallback OpenAI Responses API multipart list[dict] content
    parsed_parts = parse_supervisor_result(
        {
            "messages": [
                AIMessage(
                    content=[
                        {"type": "text", "text": sample.model_dump_json()},
                    ]
                )
            ]
        }
    )
    assert len(parsed_parts.menus) == 1


def test_parse_supervisor_result_raises_on_invalid_or_empty_payload() -> None:
    with pytest.raises(ValueError):
        parse_supervisor_result({"messages": []})
    with pytest.raises(ValueError):
        parse_supervisor_result({"messages": [AIMessage(content="not-valid-json")]})


def test_live_mode_missing_api_key_raises_503(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(settings, "ai_menu_mode", "live")
    monkeypatch.setattr(settings, "openai_api_key", "")

    hh = SimpleNamespace(region_name="서울 강남구", preferred_marts="이마트")
    with pytest.raises(AppError) as exc_info:
        generate_menu_recommendation(
            household=hh,
            active_items=[],
            request=MenuRecommendationRequest(),
        )
    assert exc_info.value.status_code == 503
    assert exc_info.value.code == "AI_NOT_CONFIGURED"


def test_live_mode_unexpected_runtime_error_maps_to_502(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    monkeypatch.setattr(settings, "ai_menu_mode", "live")
    monkeypatch.setattr(settings, "ai_menu_pipeline", "fast")
    monkeypatch.setattr(settings, "openai_api_key", "sk-test-dummy")

    def _boom(*_args: Any, **_kwargs: Any) -> Any:
        raise RuntimeError("simulated graph failure")

    monkeypatch.setattr("app.services.menu_agent._invoke_structured_model", _boom)

    hh = SimpleNamespace(region_name="서울 강남구", preferred_marts="이마트")
    with pytest.raises(AppError) as exc_info:
        generate_menu_recommendation(
            household=hh,
            active_items=[],
            request=MenuRecommendationRequest(),
        )
    assert exc_info.value.status_code == 502
    assert exc_info.value.code == "AI_RECOMMENDATION_FAILED"
