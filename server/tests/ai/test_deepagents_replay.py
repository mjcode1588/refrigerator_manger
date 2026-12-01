"""Tier 3: Deterministic Tool-Calling replay tests for DeepAgents ReAct loop & safety controls."""

from __future__ import annotations

import json
from typing import Any

import pytest
from langchain_core.messages import AIMessage, ToolMessage
from langgraph.errors import GraphRecursionError

from app.schemas.menu_recommendation import MenuRecommendationRequest
from app.services.menu_agent import build_menu_graph, build_menu_supervisor
from tests.ai.conftest import (
    FakeDaisoMcpClient,
    FakeToolCallingChatModel,
    make_sample_agent_output,
)


def test_deepagents_replay_executes_daiso_tools_and_completes_outer_graph(
    sample_inventory_snapshot: list[dict[str, Any]],
) -> None:
    """Replays a full multi-step ReAct trajectory inside real DeepAgents + outer LangGraph:
    1. Model calls lookup_nearby_marts + lookup_convenience_store_prices
    2. Tools execute against FakeDaisoMcpClient and feed ToolMessages back
    3. Model returns structured MenuRecommendationAgentOutput JSON
    4. Outer LangGraph verify_and_match re-matches DB item_id and computes totals
    """
    final_output = make_sample_agent_output(matched_item_id=None)

    fake_llm = FakeToolCallingChatModel(
        responses=[
            AIMessage(
                content="",
                tool_calls=[
                    {
                        "name": "lookup_nearby_marts",
                        "args": {"region": "서울 강남구 역삼동"},
                        "id": "call_mart_1",
                    },
                    {
                        "name": "lookup_convenience_store_prices",
                        "args": {"ingredient": "두부", "store_brand": "gs25"},
                        "id": "call_cvs_1",
                    },
                ],
            ),
            AIMessage(content=final_output.model_dump_json()),
        ]
    )
    fake_daiso = FakeDaisoMcpClient(fail=False)

    supervisor = build_menu_supervisor(
        llm=fake_llm,
        daiso_client=fake_daiso,
        include_web_search=False,
    )
    compiled = build_menu_graph(supervisor, recursion_limit=10)

    final_state = compiled.invoke(
        {
            "inventory": sample_inventory_snapshot,
            "request_context": MenuRecommendationRequest(servings=2).model_dump(mode="json"),
            "resolved_region": "서울 강남구 역삼동",
            "preferred_marts": "이마트",
            "agent_output": None,
        }
    )

    # Both daiso-mcp tools were actually invoked by DeepAgents' ToolNode (parallel order-agnostic)
    called_methods = [name for name, _ in fake_daiso.calls]
    assert len(called_methods) == 2
    assert set(called_methods) == {"search_nearby_marts", "search_convenience_store_products"}

    # Confirm the second LLM turn received ToolMessage outputs from both tools
    assert len(fake_llm.seen_messages) >= 2
    second_turn_tools = [
        m for m in fake_llm.seen_messages[1] if isinstance(m, ToolMessage)
    ]
    assert len(second_turn_tools) == 2
    assert any("이마트 역삼점" in str(m.content) for m in second_turn_tools)

    # Confirm outer LangGraph verify_and_match node ran on the DeepAgents output
    verified = final_state["agent_output"]
    assert verified is not None
    assert verified.menus[0].available_ingredients[0].matched_item_id == 101
    assert verified.menus[0].estimated_missing_cost_nearby_krw == 2200


def test_deepagents_replay_continues_gracefully_when_daiso_mcp_fails(
    sample_inventory_snapshot: list[dict[str, Any]],
) -> None:
    """When daiso-mcp fails (fallback=True), the tool returns structured fallback JSON
    and the DeepAgents loop completes without crashing.
    """
    final_output = make_sample_agent_output()
    fake_llm = FakeToolCallingChatModel(
        responses=[
            AIMessage(
                content="",
                tool_calls=[
                    {
                        "name": "lookup_nearby_marts",
                        "args": {"region": "서울 강남구"},
                        "id": "call_mart_fail",
                    }
                ],
            ),
            AIMessage(content=final_output.model_dump_json()),
        ]
    )
    fake_daiso = FakeDaisoMcpClient(fail=True)

    supervisor = build_menu_supervisor(
        llm=fake_llm,
        daiso_client=fake_daiso,
        include_web_search=False,
    )
    compiled = build_menu_graph(supervisor, recursion_limit=10)

    final_state = compiled.invoke(
        {
            "inventory": sample_inventory_snapshot,
            "request_context": MenuRecommendationRequest().model_dump(mode="json"),
            "resolved_region": "서울 강남구",
            "preferred_marts": "",
            "agent_output": None,
        }
    )

    tool_msgs = [m for m in fake_llm.seen_messages[1] if isinstance(m, ToolMessage)]
    assert len(tool_msgs) == 1
    parsed_tool_payload = json.loads(str(tool_msgs[0].content))
    assert parsed_tool_payload["ok"] is False
    assert parsed_tool_payload["fallback"] is True
    assert final_state["agent_output"] is not None


def test_deepagents_replay_enforces_recursion_limit_on_runaway_tool_loop(
    sample_inventory_snapshot: list[dict[str, Any]],
) -> None:
    """Ensures a runaway tool-calling loop is halted by recursion_limit."""
    infinite_tool_call = AIMessage(
        content="",
        tool_calls=[
            {
                "name": "lookup_nearby_marts",
                "args": {"region": "서울"},
                "id": "call_loop",
            }
        ],
    )
    fake_llm = FakeToolCallingChatModel(responses=[infinite_tool_call])
    fake_daiso = FakeDaisoMcpClient(fail=False)

    supervisor = build_menu_supervisor(
        llm=fake_llm,
        daiso_client=fake_daiso,
        include_web_search=False,
    )
    compiled = build_menu_graph(supervisor, recursion_limit=4)

    with pytest.raises(GraphRecursionError):
        compiled.invoke(
            {
                "inventory": sample_inventory_snapshot,
                "request_context": MenuRecommendationRequest().model_dump(mode="json"),
                "resolved_region": "서울",
                "preferred_marts": "",
                "agent_output": None,
            }
        )
