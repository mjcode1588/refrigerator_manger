"""Tier 2: DeepAgents real assembly, API compatibility, subagents, and StateBackend isolation."""

from __future__ import annotations

from app.services.menu_agent import build_menu_supervisor
from tests.ai.conftest import FakeDaisoMcpClient, FakeToolCallingChatModel


def test_build_menu_supervisor_compiles_with_real_deepagents_and_web_search() -> None:
    """Verifies installed deepagents + StateBackend + subagents + web_search dict tool
    compile without signature or schema errors.
    """
    fake_llm = FakeToolCallingChatModel()
    fake_daiso = FakeDaisoMcpClient()

    supervisor = build_menu_supervisor(
        llm=fake_llm,
        daiso_client=fake_daiso,
        include_web_search=True,
    )

    assert hasattr(supervisor, "invoke")
    assert hasattr(supervisor, "get_graph")
    nodes = set(supervisor.get_graph().nodes.keys())
    # Compiled LangGraph agent from create_deep_agent must contain model + tools nodes
    assert "model" in nodes or "agent" in nodes
    assert "tools" in nodes


def test_build_menu_supervisor_isolates_host_shell_and_binds_daiso_tools() -> None:
    """Verifies StateBackend isolation (no host shell `execute` tool exposed) and
    presence of custom daiso-mcp tools + subagent delegation (`task`).
    """
    fake_llm = FakeToolCallingChatModel()
    fake_daiso = FakeDaisoMcpClient()

    supervisor = build_menu_supervisor(
        llm=fake_llm,
        daiso_client=fake_daiso,
        include_web_search=False,
    )

    # Trigger one minimal turn so bind_tools captures the exact bound tool list
    supervisor.invoke(
        {"messages": [{"role": "user", "content": "테스트"}]},
        config={"recursion_limit": 5},
    )

    tool_names: set[str] = set()
    for bound in fake_llm.bound_tools:
        if isinstance(bound, dict):
            name = bound.get("name") or bound.get("type")
        else:
            name = getattr(bound, "name", None)
        if name:
            tool_names.add(str(name))

    # Phase 261: 지역으로 주변 마트를 찾던 도구는 없다
    assert "lookup_nearby_marts" not in tool_names
    assert "lookup_convenience_store_prices" in tool_names
    assert "task" in tool_names  # DeepAgents subagent delegation tool
    # Host shell execution must NOT be available with StateBackend()
    assert "execute" not in tool_names
