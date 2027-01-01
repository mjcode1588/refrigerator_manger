"""Shared fixtures and deterministic Fake LLM helpers for LangGraph + DeepAgents tests."""

from __future__ import annotations

from collections.abc import Sequence
from typing import Any

import pytest
from langchain_core.language_models.chat_models import BaseChatModel
from langchain_core.messages import AIMessage, BaseMessage
from langchain_core.outputs import ChatGeneration, ChatResult
from langchain_core.runnables import Runnable
from pydantic import ConfigDict, Field

from app.schemas.item import ItemCategory
from app.schemas.menu_recommendation import (
    AvailableIngredient,
    MenuRecommendationAgentOutput,
    MissingIngredient,
    RecommendedMenu,
)


class FakeToolCallingChatModel(BaseChatModel):
    """Deterministic BaseChatModel that supports bind_tools (including dict server tools)
    and yields a scripted sequence of AIMessages for DeepAgents replay tests.
    """

    model_config = ConfigDict(arbitrary_types_allowed=True)

    responses: list[AIMessage] = Field(default_factory=list)
    call_index: int = 0
    seen_messages: list[list[BaseMessage]] = Field(default_factory=list)
    bound_tools: list[Any] = Field(default_factory=list)

    @property
    def _llm_type(self) -> str:
        return "fake-tool-calling-chat-model"

    def _generate(
        self,
        messages: list[BaseMessage],
        stop: list[str] | None = None,
        run_manager: Any = None,
        **kwargs: Any,
    ) -> ChatResult:
        self.seen_messages.append(list(messages))
        if not self.responses:
            msg = AIMessage(content="{}")
        else:
            idx = min(self.call_index, len(self.responses) - 1)
            msg = self.responses[idx]
        self.call_index += 1
        return ChatResult(generations=[ChatGeneration(message=msg)])

    def bind_tools(
        self,
        tools: Sequence[Any],
        *,
        tool_choice: Any = None,
        **kwargs: Any,
    ) -> Runnable[Any, AIMessage]:
        self.bound_tools = list(tools)
        return self


# Phase 263: 가격 정보를 없앴다 — daiso-mcp 클라이언트가 없어 가짜(`FakeDaisoMcpClient`)도 없다.
# DeepAgents 도구 호출을 되짚는 테스트는 레시피 검색 도구의 가짜를 쓴다.
FAKE_SEARCH_UNAVAILABLE = "웹검색을 사용할 수 없습니다. 검색 없이 지식 기반으로 진행하세요."


def make_fake_recipe_search_tool(calls: list[str], *, fail: bool = False) -> Any:
    """`menu_agent.build_grounded_search_tool` 이 만드는 도구와 같은 이름·인자의 가짜."""
    from langchain_core.tools import tool

    @tool
    def google_recipe_search(query: str) -> str:
        """Google 검색(Gemini Grounding)으로 실존 한국어 레시피·유튜브 영상 URL을 찾습니다."""
        calls.append(query)
        if fail:
            return FAKE_SEARCH_UNAVAILABLE
        return f"{query}: https://www.10000recipe.com/recipe/6873683"

    return google_recipe_search


def make_sample_agent_output(
    *,
    resolved_region: str = "서울 강남구 역삼동",
    recipe_url: str = "https://www.10000recipe.com/recipe/6873683",
    matched_item_id: int | None = 101,
) -> MenuRecommendationAgentOutput:
    return MenuRecommendationAgentOutput(
        resolved_region=resolved_region,
        menus=[
            RecommendedMenu(
                title="돼지고기 김치찌개",
                summary="유통기한 임박 돼지고기와 김치를 활용한 얼큰한 찌개",
                cook_minutes=25,
                difficulty="쉬움",
                recipe_url=recipe_url,
                recipe_source="만개의레시피",
                used_expiring_items=["돼지고기 앞다리살"],
                available_ingredients=[
                    AvailableIngredient(
                        name="돼지고기 앞다리살",
                        required_amount="300g",
                        matched_item_id=matched_item_id,
                    )
                ],
                missing_ingredients=[
                    MissingIngredient(
                        name="두부",
                        required_amount="1모",
                        category=ItemCategory.FRESH,
                        # Phase 263: 가격 후보는 없다(부족 재료는 이름·필요량·분류만)
                    )
                ],
            )
        ],
    )


@pytest.fixture()
def sample_inventory_snapshot() -> list[dict[str, Any]]:
    return [
        {
            "id": 101,
            "name": "돼지고기 앞다리살",
            "category": "MEAT_FISH",
            "quantity": 1.0,
            "unit": "팩",
            "days_until_expiry": 1,
            "memo": "냉장실 1칸",
        },
        {
            "id": 102,
            "name": "배추김치",
            "category": "FRESH",
            "quantity": 0.5,
            "unit": "포기",
            "days_until_expiry": 7,
            "memo": None,
        },
    ]
