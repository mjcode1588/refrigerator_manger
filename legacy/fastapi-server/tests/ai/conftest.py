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
    PriceOption,
    RecommendedMenu,
)
from app.services.daiso_mcp_client import DaisoMcpClient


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


class FakeDaisoMcpClient(DaisoMcpClient):
    """In-memory DaisoMcpClient stub for deterministic tool execution & fallback tests."""

    def __init__(self, *, fail: bool = False, large_payload: bool = False) -> None:
        super().__init__(base_url="https://fake.mcp.local", timeout_seconds=1.0, enabled=True)
        self.fail = fail
        self.large_payload = large_payload
        self.calls: list[tuple[str, dict[str, Any]]] = []

    def search_nearby_marts(self, region: str) -> dict[str, Any]:
        self.calls.append(("search_nearby_marts", {"region": region}))
        if self.fail:
            return {"ok": False, "fallback": True, "reason": "simulated_timeout", "data": []}
        if self.large_payload:
            return {"ok": True, "fallback": False, "data": [{"name": "이마트 " + ("가" * 4000)}]}
        return {
            "ok": True,
            "fallback": False,
            "data": [{"name": "이마트 역삼점", "address": f"{region} 인근"}],
        }

    def search_convenience_store_products(
        self,
        ingredient: str,
        service: str = "gs25",
    ) -> dict[str, Any]:
        self.calls.append(
            ("search_convenience_store_products", {"ingredient": ingredient, "service": service})
        )
        if self.fail:
            return {"ok": False, "fallback": True, "reason": "simulated_500", "data": []}
        return {
            "ok": True,
            "fallback": False,
            "data": [{"brand": service, "product": f"{ingredient} 300g", "price": 2200}],
        }


def make_sample_agent_output(
    *,
    resolved_region: str = "서울 강남구 역삼동",
    recipe_url: str = "https://www.10000recipe.com/recipe/6873683",
    matched_item_id: int | None = 101,
    nearby_url: str | None = "https://emart.ssg.com/search.ssg?query=%EB%91%90%EB%B6%80",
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
                        nearby_mart_options=[
                            PriceOption(
                                channel="NEARBY_MART",
                                store_name="이마트 역삼점",
                                product_name="찌개두부 300g",
                                price_krw=3200,
                                price_display="3,200원",
                                url=nearby_url,
                            ),
                            PriceOption(
                                channel="CONVENIENCE_STORE",
                                store_name="GS25",
                                product_name="두부 290g",
                                price_krw=2200,
                                price_display="2,200원",
                                url=None,
                            ),
                        ],
                        online_shopping_options=[
                            PriceOption(
                                channel="ONLINE_SHOPPING",
                                store_name="쿠팡",
                                product_name="곰곰 찌개두부 300g",
                                price_krw=1980,
                                price_display="1,980원",
                                url="https://www.coupang.com/np/search?q=%EB%91%90%EB%B6%80",
                            )
                        ],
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
