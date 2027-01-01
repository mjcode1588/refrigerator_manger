"""Tier 3: Deterministic Tool-Calling replay tests for DeepAgents ReAct loop & safety controls."""

from __future__ import annotations

from typing import Any

import pytest
from langchain_core.messages import AIMessage, ToolMessage
from langgraph.errors import GraphRecursionError

from app.schemas.menu_recommendation import MenuRecommendationRequest
from app.services.menu_agent import build_menu_graph, build_menu_supervisor
from tests.ai.conftest import (
    FAKE_SEARCH_UNAVAILABLE,
    FakeToolCallingChatModel,
    make_fake_recipe_search_tool,
    make_sample_agent_output,
)


def test_deepagents_replay_executes_search_tools_and_completes_outer_graph(
    sample_inventory_snapshot: list[dict[str, Any]],
) -> None:
    """Replays a full multi-step ReAct trajectory inside real DeepAgents + outer LangGraph:
    1. Model calls google_recipe_search (twice; Phase 263: 가격 도구는 없다)
    2. Tools execute against the fake search tool and feed ToolMessages back
    3. Model returns structured MenuRecommendationAgentOutput JSON
    4. Outer LangGraph verify_and_match re-matches DB item_id (가격·합계는 만들지 않는다)
    """
    final_output = make_sample_agent_output(matched_item_id=None)

    fake_llm = FakeToolCallingChatModel(
        responses=[
            AIMessage(
                content="",
                tool_calls=[
                    {
                        "name": "google_recipe_search",
                        "args": {"query": "김치찌개"},
                        "id": "call_search_0",
                    },
                    {
                        "name": "google_recipe_search",
                        "args": {"query": "두부조림"},
                        "id": "call_search_1",
                    },
                ],
            ),
            AIMessage(content=final_output.model_dump_json()),
        ]
    )
    search_calls: list[str] = []

    supervisor = build_menu_supervisor(
        llm=fake_llm,
        include_web_search=False,
        recipe_search_tool=make_fake_recipe_search_tool(search_calls),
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

    # Both tool calls were actually run by DeepAgents' ToolNode (parallel order-agnostic)
    # Phase 261: 도구가 밖으로 보내는 것은 요리 이름뿐이다(지역 없음)
    assert sorted(search_calls) == ["김치찌개", "두부조림"]

    # Confirm the second LLM turn received ToolMessage outputs from both tools
    assert len(fake_llm.seen_messages) >= 2
    second_turn_tools = [
        m for m in fake_llm.seen_messages[1] if isinstance(m, ToolMessage)
    ]
    assert len(second_turn_tools) == 2
    assert any("두부조림: https://" in str(m.content) for m in second_turn_tools)

    # Confirm outer LangGraph verify_and_match node ran on the DeepAgents output
    verified = final_state["agent_output"]
    assert verified is not None
    assert verified.menus[0].available_ingredients[0].matched_item_id == 101
    # Phase 263: 가격 후보·예상 비용은 없다
    menu = verified.menus[0]
    assert menu.estimated_missing_cost_nearby_krw is None
    assert menu.estimated_missing_cost_online_krw is None
    assert [m.name for m in menu.missing_ingredients] == ["두부"]
    assert all(
        m.nearby_mart_options == [] and m.online_shopping_options == []
        for m in menu.missing_ingredients
    )


def test_deepagents_replay_continues_gracefully_when_search_is_unavailable(
    sample_inventory_snapshot: list[dict[str, Any]],
) -> None:
    """When the search tool has nothing to offer (검색 한도 소진 등), it returns the fixed
    "unavailable" text and the DeepAgents loop completes without crashing.
    """
    final_output = make_sample_agent_output()
    fake_llm = FakeToolCallingChatModel(
        responses=[
            AIMessage(
                content="",
                tool_calls=[
                    {
                        "name": "google_recipe_search",
                        "args": {"query": "두부조림"},
                        "id": "call_search_fail",
                    }
                ],
            ),
            AIMessage(content=final_output.model_dump_json()),
        ]
    )
    supervisor = build_menu_supervisor(
        llm=fake_llm,
        include_web_search=False,
        recipe_search_tool=make_fake_recipe_search_tool([], fail=True),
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
    assert str(tool_msgs[0].content) == FAKE_SEARCH_UNAVAILABLE
    assert final_state["agent_output"] is not None


def test_deepagents_replay_enforces_recursion_limit_on_runaway_tool_loop(
    sample_inventory_snapshot: list[dict[str, Any]],
) -> None:
    """Ensures a runaway tool-calling loop is halted by recursion_limit."""
    infinite_tool_call = AIMessage(
        content="",
        tool_calls=[
            {
                "name": "google_recipe_search",
                "args": {"query": "두부조림"},
                "id": "call_loop",
            }
        ],
    )
    fake_llm = FakeToolCallingChatModel(responses=[infinite_tool_call])
    supervisor = build_menu_supervisor(
        llm=fake_llm,
        include_web_search=False,
        recipe_search_tool=make_fake_recipe_search_tool([]),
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
