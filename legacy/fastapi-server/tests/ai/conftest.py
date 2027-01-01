"""Shared fixtures for the LangGraph menu graph tests."""

from __future__ import annotations

from typing import Any

import pytest

from app.schemas.item import ItemCategory
from app.schemas.menu_recommendation import (
    AvailableIngredient,
    MenuRecommendationAgentOutput,
    MissingIngredient,
    RecommendedMenu,
)

# Phase 268: DeepAgents 총괄 에이전트를 되짚던 가짜 모델(`FakeToolCallingChatModel`)과 검색 도구
# 대역은 지웠다 — 그 에이전트가 없다. 그래프 테스트는 `tests/graph_helpers.py` 의 도우미를 쓴다.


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
