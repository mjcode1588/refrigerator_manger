"""Tier 2/3 (Phase 23): LangGraph/DeepAgents assembly & replay, Fast pipeline prompt routing."""

from __future__ import annotations

from types import SimpleNamespace
from typing import Any

import pytest

from app.core.config import settings
from app.core.errors import AppError
from app.schemas.menu_recommendation import (
    AvailableIngredient,
    MenuRecommendationAgentOutput,
    MenuRecommendationRequest,
    MissingIngredient,
    RecommendedMenu,
)
from app.services import menu_agent
from app.services.menu_agent import generate_menu_recommendation
from tests.graph_helpers import graph_from_supervisor

# Phase 267: 이 파일의 장면(쓸 메뉴가 하나 남음)은 목록의 후보로 채우기 전의 동작을 본다
pytestmark = pytest.mark.usefixtures("no_partial_fill")

VID = "AbCdEfGhI_-"


def _fridge_only_output() -> MenuRecommendationAgentOutput:
    return MenuRecommendationAgentOutput(
        resolved_region="서울 강남구 역삼동",
        menus=[
            RecommendedMenu(
                title="김치 삼겹살 볶음",
                summary="냉장고 재료만으로 만드는 볶음",
                recipe_url=f"https://www.youtube.com/watch?v={VID}",
                available_ingredients=[
                    AvailableIngredient(name="돼지고기 앞다리살", matched_item_id=101),
                    AvailableIngredient(name="배추김치", matched_item_id=102),
                    AvailableIngredient(name="식용유"),
                ],
                missing_ingredients=[MissingIngredient(name="후추")],
            ),
            RecommendedMenu(
                title="버터 김치볶음밥",
                summary="버터가 필요한 메뉴",
                available_ingredients=[AvailableIngredient(name="배추김치")],
                missing_ingredients=[MissingIngredient(name="버터")],
            ),
        ],
    )


class _StubSupervisor:
    def __init__(self, response: dict[str, Any]) -> None:
        self.response = response
        self.prompts: list[str] = []

    def invoke(self, payload: dict[str, Any], config: dict[str, Any] | None = None) -> Any:
        self.prompts.append(payload["messages"][0]["content"])
        return self.response


# ---------------------------------------------------------------------------
# Tier 2: outer LangGraph with Phase 23 context
# ---------------------------------------------------------------------------


def test_langgraph_load_inventory_splits_selected_and_verify_enforces_fridge_only(
    sample_inventory_snapshot: list[dict[str, Any]],
) -> None:
    stub = _StubSupervisor({"structured_response": _fridge_only_output()})
    compiled = graph_from_supervisor(stub, recursion_limit=7)
    request = MenuRecommendationRequest(fridge_only=True, selected_item_ids=[102])

    final_state = compiled.invoke(
        {
            "inventory": sample_inventory_snapshot,
            "request_context": request.model_dump(mode="json"),
            "resolved_region": "서울 강남구 역삼동",
            "preferred_marts": "이마트,쿠팡",
            "agent_output": None,
        }
    )

    assert [row["id"] for row in final_state["selected_inventory"]] == [102]
    assert [row["id"] for row in final_state["other_inventory"]] == [101]

    prompt = stub.prompts[0]
    assert "selected_inventory" in prompt
    assert "other_inventory" in prompt
    # Phase 256: 냉장고 재료 전용 규칙은 짧은 한 줄(자세한 설명은 시스템 프롬프트). 할 일 문장은
    # 실제 요리 후보가 있으면 "후보에서 고른다", 없으면 전과 같은 글(가격 조사는 생략)
    assert menu_agent.FRIDGE_ONLY_PROMPT_RULE_HEAD in prompt
    assert menu_agent.FRIDGE_ONLY_PROMPT_RULE_TAIL in prompt
    assert "선호 마트" not in prompt  # price comparison context removed
    # Phase 263: 할 일 문장에 가격 이야기가 없다
    assert (menu_agent.CANDIDATE_TASK_SENTENCE in prompt) or (
        menu_agent.TASK_SENTENCE_FRIDGE_ONLY in prompt
    )
    assert "가격" not in prompt
    assert prompt.endswith(f"- {menu_agent.DATA_ONLY_GUARD}")

    output: MenuRecommendationAgentOutput = final_state["agent_output"]
    assert output.fridge_only is True
    assert output.selected_item_names == ["배추김치"]
    assert [m.title for m in output.menus] == ["김치 삼겹살 볶음"]  # butter menu dropped
    menu = output.menus[0]
    assert menu.missing_ingredients == []
    assert menu.pantry_seasonings == ["식용유", "후추"]
    assert menu.used_selected_items == ["배추김치"]
    # recipe_url YouTube video promoted (oEmbed blocked in tests -> transient -> kept)
    assert menu.youtube_video_id == VID


def test_langgraph_legacy_context_without_phase23_keys_still_works(
    sample_inventory_snapshot: list[dict[str, Any]],
) -> None:
    stub = _StubSupervisor({"structured_response": _fridge_only_output()})
    compiled = graph_from_supervisor(stub, recursion_limit=7)
    final_state = compiled.invoke(
        {
            "inventory": sample_inventory_snapshot,
            "request_context": {"servings": 2},  # e.g. pre-Phase-23 context
            "resolved_region": "서울",
            "preferred_marts": "",
            "agent_output": None,
        }
    )
    output: MenuRecommendationAgentOutput = final_state["agent_output"]
    assert output.fridge_only is False
    assert len(output.menus) == 2  # no fridge-only filtering
    # Phase 261: 지역·선호 마트 줄이 없다(상태에 실려 와도)
    assert stub.prompts[0].startswith("요청 조건: ")
    assert "선호 마트" not in stub.prompts[0] and "기준 지역" not in stub.prompts[0]


# ---------------------------------------------------------------------------
# Phase 268: DeepAgents 총괄 에이전트(조립·되짚기 테스트)는 지웠다 — 살아 있는 추천은 그래프 하나다
# ---------------------------------------------------------------------------


def test_no_fridge_menu_from_the_graph_raises_422(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    monkeypatch.setattr(settings, "ai_menu_mode", "live")
    monkeypatch.setattr(settings, "ai_menu_pipeline", "deepagents")
    monkeypatch.setattr(settings, "openai_api_key", "sk-test-dummy")
    captured: dict[str, Any] = {}

    def fake_deep(**kwargs: Any) -> MenuRecommendationAgentOutput:
        captured.update(kwargs)
        return MenuRecommendationAgentOutput(resolved_region="서울", fridge_only=True, menus=[])

    monkeypatch.setattr(menu_agent, "run_menu_graph", fake_deep)
    # Phase 268: 옛 빠른 추천(후보 없이 한 번에 만들던 경로)은 없다 — 넘어갈 곳이 없다
    assert not hasattr(menu_agent, "_run_fast_structured_pipeline")

    with pytest.raises(AppError) as exc_info:
        generate_menu_recommendation(
            household=SimpleNamespace(region_name="서울", preferred_marts=None),
            active_items=[],
            request=MenuRecommendationRequest(fridge_only=True),
        )
    assert exc_info.value.code == "NO_FRIDGE_ONLY_MENU_FOUND"
    assert exc_info.value.status_code == 422
    assert captured["request"].fridge_only is True


# ---------------------------------------------------------------------------
# Tier 2: Fast structured pipeline routing
# ---------------------------------------------------------------------------


def _items() -> list[SimpleNamespace]:
    from datetime import datetime, timedelta

    from app.schemas.item import KST

    today = datetime.now(KST).date()
    return [
        SimpleNamespace(id=101, name="돼지고기 앞다리살", category="MEAT_FISH", quantity=1,
                        unit="팩", expiry_date=today + timedelta(days=1), memo=None),
        SimpleNamespace(id=102, name="배추김치", category="FRESH", quantity=1,
                        unit="포기", expiry_date=today + timedelta(days=7), memo=None),
    ]


@pytest.fixture()
def fast_live(monkeypatch: pytest.MonkeyPatch) -> dict[str, Any]:
    monkeypatch.setattr(settings, "ai_menu_mode", "live")
    monkeypatch.setattr(settings, "ai_menu_pipeline", "fast")
    monkeypatch.setattr(settings, "openai_api_key", "sk-test-dummy")
    monkeypatch.setattr(settings, "openai_fallback_models", "gpt-4.1-mini")
    state: dict[str, Any] = {"llm_calls": [], "mart_calls": [], "output": None}

    def fake_invoke(
        model_name: str, system_prompt: str, user_prompt: str, **_kwargs: Any
    ) -> Any:
        state["llm_calls"].append((model_name, system_prompt, user_prompt))
        return state["output"]

    # Phase 263: daiso-mcp 클라이언트가 없다(부를 것이 없으므로 `mart_calls` 는 언제나 비어 있다)
    monkeypatch.setattr(menu_agent, "_invoke_structured_model", fake_invoke)
    assert not hasattr(menu_agent, "DaisoMcpClient")
    return state


def test_fast_pipeline_fridge_only_skips_mart_prefetch_and_uses_dedicated_prompt(
    fast_live: dict[str, Any],
) -> None:
    fast_live["output"] = _fridge_only_output()
    stages: list[str] = []
    output, model_name = generate_menu_recommendation(
        household=SimpleNamespace(region_name="서울", preferred_marts="이마트"),
        active_items=_items(),
        request=MenuRecommendationRequest(fridge_only=True, selected_item_ids=[102]),
        progress_callback=stages.append,
    )
    assert fast_live["mart_calls"] == []
    # Phase 268: 살아 있는 추천은 그래프를 거친다 — 버터 메뉴가 빠져 쓸 메뉴가 하나뿐이면 한 번 다시
    # 만든다(빠진 사유를 안내에 싣는다)
    assert len(fast_live["llm_calls"]) == 2
    assert "[다시 생성] 이전 답에서 아래 메뉴를 뺐어요." in fast_live["llm_calls"][1][2]
    _, system_prompt, user_prompt = fast_live["llm_calls"][0]
    assert "냉장고 재료 전용 모드" in system_prompt
    assert "online_shopping_options" not in system_prompt
    assert "선호 마트" not in user_prompt
    assert "주변 마트 조회 참고" not in user_prompt
    assert "selected_inventory" in user_prompt
    assert not any("주변 마트" in s for s in stages)
    assert model_name == settings.openai_bulk_model
    assert output.fridge_only is True
    assert [m.title for m in output.menus] == ["김치 삼겹살 볶음"]


def test_fast_pipeline_default_no_longer_prefetches_marts(fast_live: dict[str, Any]) -> None:
    """Phase 261: 동네 기능을 없앴다 — 가구에 지역·단골 마트가 있고 요청이 `region_override` 를
    실어 와도 주변 마트 조회(MCP)를 하지 않고, 프롬프트에 지역·마트 줄이 없다."""
    fast_live["output"] = _fridge_only_output()
    stages: list[str] = []
    output, _ = generate_menu_recommendation(
        household=SimpleNamespace(
            region_name="서울 강남구 역삼동", preferred_marts="킴스클럽 강남점"
        ),
        active_items=_items(),
        request=MenuRecommendationRequest(region_override="부산 해운대구"),
        progress_callback=stages.append,
    )
    assert fast_live["mart_calls"] == []
    assert not any("주변 마트" in s for s in stages)
    _, system_prompt, user_prompt = fast_live["llm_calls"][0]
    # Phase 263: 가격을 채우라는 규칙이 없다
    for gone in ("online_shopping_options", "nearby_mart_options", "가격", "시세"):
        assert gone not in system_prompt, gone
        assert gone not in user_prompt, gone
    assert user_prompt.startswith("요청 조건: ")
    for text in (system_prompt, user_prompt):
        for word in (
            "기준 지역", "선호 마트", "주변", "역삼", "강남", "서울", "부산", "해운대", "대한민국",
            "킴스클럽",
        ):
            assert word not in text, word
    assert output.resolved_region == "대한민국"
    assert len(output.menus) == 2


def test_fridge_only_without_a_usable_model_menu_falls_back_to_catalog_menus(
    fast_live: dict[str, Any], monkeypatch: pytest.MonkeyPatch
) -> None:
    """Phase 268: 옛 빠른 추천은 쓸 메뉴가 없으면 바로 422 였다. 이제는 그래프의 안전장치가
    언제나 적용된다 — 모델의 메뉴가 모두 빠지면 한 번 다시 만들고, 그래도 없으면 실제 요리 목록의
    후보(냉장고 재료로 만들 수 있는 것)로 대신 만든다. 만들 후보도 없을 때만 422 다."""
    from app.services import menu_graph

    fast_live["output"] = MenuRecommendationAgentOutput(
        menus=[_fridge_only_output().menus[1]]  # butter menu only -> filtered out
    )
    output, _ = generate_menu_recommendation(
        household=SimpleNamespace(region_name="서울", preferred_marts=None),
        active_items=_items(),
        request=MenuRecommendationRequest(fridge_only=True),
    )
    assert len(fast_live["llm_calls"]) == 2  # 한 번만 다시 만든다(모델 대체 재시도 없음)
    assert output.menus and all(menu_graph.is_catalog_fallback_menu(m) for m in output.menus)
    assert all(not m.missing_ingredients for m in output.menus)
    assert menu_graph.CATALOG_FALLBACK_NOTICE in (output.fallback_notice or "")

    # 후보를 만들 수 없는 냉장고(그대로 먹는 재료뿐)면 전과 같이 422
    fast_live["llm_calls"].clear()
    fruit = [
        SimpleNamespace(id=201, name="샤인머스켓", category="FRESH", quantity=1, unit="송이",
                        expiry_date=None, memo=None),
    ]
    with pytest.raises(AppError) as exc_info:
        generate_menu_recommendation(
            household=SimpleNamespace(region_name="서울", preferred_marts=None),
            active_items=fruit,
            request=MenuRecommendationRequest(fridge_only=True),
        )
    assert exc_info.value.code == "NO_FRIDGE_ONLY_MENU_FOUND"


def test_fast_pipeline_youtube_api_enrichment_and_oembed_verification(
    fast_live: dict[str, Any],
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    fast_live["output"] = MenuRecommendationAgentOutput(
        menus=[
            RecommendedMenu(
                title="김치찌개",
                summary="얼큰",
                available_ingredients=[AvailableIngredient(name="배추김치")],
            )
        ]
    )
    monkeypatch.setattr(settings, "youtube_api_key", "yt-test-key")
    searched: list[str] = []

    def fake_search(query: str, *, api_key: str, timeout_seconds: float | None = None) -> Any:
        searched.append(query)
        assert api_key == "yt-test-key"
        return VID, "API 검색 제목"

    monkeypatch.setattr(menu_agent, "search_youtube_recipe_video", fake_search)
    monkeypatch.setattr(
        menu_agent, "fetch_youtube_oembed", lambda vid, timeout_seconds=None: (True, "실제 제목")
    )
    output, _ = generate_menu_recommendation(
        household=SimpleNamespace(region_name="서울", preferred_marts=None),
        active_items=_items(),
        request=MenuRecommendationRequest(),
    )
    assert searched == ["김치찌개 레시피"]
    menu = output.menus[0]
    assert menu.youtube_video_id == VID
    assert menu.youtube_url == f"https://www.youtube.com/watch?v={VID}"
    assert menu.youtube_title == "실제 제목"

    # Hallucinated (oEmbed 404) video from the API/LLM is removed
    monkeypatch.setattr(
        menu_agent, "fetch_youtube_oembed", lambda vid, timeout_seconds=None: (False, None)
    )
    output2, _ = generate_menu_recommendation(
        household=SimpleNamespace(region_name="서울", preferred_marts=None),
        active_items=_items(),
        request=MenuRecommendationRequest(),
    )
    assert output2.menus[0].youtube_video_id is None
    assert output2.menus[0].youtube_url is None
