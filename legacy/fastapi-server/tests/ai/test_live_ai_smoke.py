"""Tier 4: Live AI smoke & quality evaluation tests (real OpenAI + LangGraph + DeepAgents).

Skipped by default in CI. Run manually with:
    cd server && uv run --extra dev pytest tests/ai/test_live_ai_smoke.py --run-live-ai -v -s
"""

from __future__ import annotations

import re
import time
from datetime import datetime, timedelta
from types import SimpleNamespace

import pytest

from app.core.config import settings
from app.schemas.item import KST
from app.schemas.menu_recommendation import MenuRecommendationRequest
from app.services.menu_agent import generate_menu_recommendation

_KOREAN_RE = re.compile(r"[가-힣]")


@pytest.mark.live_ai
def test_live_langgraph_deepagents_smoke_and_quality(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    if not settings.openai_api_key.strip():
        pytest.skip("OPENAI_API_KEY is not configured in environment/.env.")

    monkeypatch.setattr(settings, "ai_menu_mode", "live")
    today = datetime.now(KST).date()

    household = SimpleNamespace(
        region_name="서울 강남구 역삼동",
        preferred_marts="이마트,쿠팡",
    )
    active_items = [
        SimpleNamespace(
            id=101,
            name="돼지고기 앞다리살",
            category="MEAT_FISH",
            quantity=1,
            unit="팩",
            expiry_date=today + timedelta(days=1),
            memo="유통기한 임박",
        ),
        SimpleNamespace(
            id=102,
            name="배추김치",
            category="FRESH",
            quantity=1,
            unit="포기",
            expiry_date=today + timedelta(days=7),
            memo=None,
        ),
        SimpleNamespace(
            id=103,
            name="계란",
            category="DAIRY",
            quantity=6,
            unit="개",
            expiry_date=today + timedelta(days=3),
            memo=None,
        ),
    ]

    started = time.monotonic()
    output, model_name = generate_menu_recommendation(
        household=household,
        active_items=active_items,
        request=MenuRecommendationRequest(
            servings=2,
            max_cook_minutes=30,
            style_preference="한식 집밥",
            prioritize_expiring=True,
        ),
    )
    elapsed = time.monotonic() - started

    assert model_name == settings.openai_model
    assert elapsed <= settings.ai_menu_timeout_seconds + 15
    assert 1 <= len(output.menus) <= 4

    # Quality assertions: Korean text, expiring fridge item match, valid recipe URL, price channels
    assert any(_KOREAN_RE.search(menu.title) for menu in output.menus)
    matched_ids = {
        ing.matched_item_id
        for menu in output.menus
        for ing in menu.available_ingredients
        if ing.matched_item_id is not None
    }
    assert matched_ids & {101, 102, 103}, "At least one fridge item should be matched by DB id."

    assert any(
        menu.recipe_url and menu.recipe_url.startswith(("http://", "https://"))
        for menu in output.menus
    ), "At least one menu should include a valid http(s) recipe URL."

    all_missing = [m for menu in output.menus for m in menu.missing_ingredients]
    if all_missing:
        assert any(m.nearby_mart_options for m in all_missing)
        assert any(m.online_shopping_options for m in all_missing)
