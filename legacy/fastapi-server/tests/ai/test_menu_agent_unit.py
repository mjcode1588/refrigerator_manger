"""Tier 1: Pure unit tests for menu_agent helpers."""

from __future__ import annotations

from datetime import datetime, timedelta
from types import SimpleNamespace

import pytest

from app.schemas.item import KST
from app.schemas.menu_recommendation import NEUTRAL_REGION, MenuRecommendationRequest
from app.services.menu_agent import (
    build_inventory_snapshot,
    sanitize_url,
    verify_and_match_output,
)
from tests.ai.conftest import make_sample_agent_output


def test_build_inventory_snapshot_sorts_expiring_soonest_and_none_last() -> None:
    today = datetime.now(KST).date()
    items = [
        SimpleNamespace(
            id=3,
            name="소금",
            category="SEASONING",
            quantity=1,
            unit="통",
            expiry_date=None,
            memo=None,
        ),
        SimpleNamespace(
            id=2,
            name="배추김치",
            category="FRESH",
            quantity=1,
            unit="포기",
            expiry_date=today + timedelta(days=10),
            memo=None,
        ),
        SimpleNamespace(
            id=1,
            name="돼지고기",
            category="MEAT_FISH",
            quantity=2,
            unit="팩",
            expiry_date=today + timedelta(days=1),
            memo="냉장실",
        ),
        SimpleNamespace(
            id=4,
            name="우유",
            category="DAIRY",
            quantity=1,
            unit="개",
            expiry_date=today - timedelta(days=1),
            memo=None,
        ),
    ]

    snapshot = build_inventory_snapshot(items)
    assert [row["id"] for row in snapshot] == [4, 1, 2, 3]
    assert snapshot[0]["days_until_expiry"] == -1
    assert snapshot[-1]["days_until_expiry"] is None


def test_region_override_is_accepted_but_never_read() -> None:
    """Phase 261: 동네 기능을 없앴다 — 예전 앱이 보내는 `region_override` 는 어떤 값이든 받고
    (422 아님) 읽지 않는다(값은 항상 None). 지역 이름표를 만드는 함수도 없다."""
    import app.services.menu_agent as ma

    for value in ("부산 해운대구", "가" * 5000, 12, ["x"], {"a": 1}, ""):
        request = MenuRecommendationRequest.model_validate({"region_override": value})
        assert request.region_override is None
        assert request.model_dump(mode="json")["region_override"] is None
    assert MenuRecommendationRequest(region_override="부산").region_override is None
    for name in ("resolve_region_label", "result_region_label", "privacy_safe_region"):
        assert not hasattr(ma, name)
    assert NEUTRAL_REGION == "대한민국"


@pytest.mark.parametrize(
    ("raw_url", "expected"),
    [
        ("https://www.10000recipe.com/recipe/1", "https://www.10000recipe.com/recipe/1"),
        # Phase 228: http는 버리고 https만 남긴다
        ("  http://example.com/item?id=1  ", None),
        ("  https://example.com/item?id=1  ", "https://example.com/item?id=1"),
        ("HTTPS://example.com/a", "HTTPS://example.com/a"),
        ("javascript:alert(1)", None),
        ("data:text/html,<script>alert(1)</script>", None),
        ("ftp://files.example.com/a.txt", None),
        ("https://", None),
        ("", None),
        (None, None),
    ],
)
def test_sanitize_url_blocks_unsafe_schemes(raw_url: str | None, expected: str | None) -> None:
    assert sanitize_url(raw_url) == expected


def test_verify_and_match_output_rematches_by_name_and_returns_no_prices(
    sample_inventory_snapshot: list[dict],
) -> None:
    raw = make_sample_agent_output(
        resolved_region="서울 강남구 역삼동",
        recipe_url="javascript:evil()",
        matched_item_id=None,
    )
    verified = verify_and_match_output(raw, sample_inventory_snapshot)

    # Phase 261: 모델·워커가 적어 온 지역은 쓰지 않는다 — 언제나 같은 값
    assert verified.resolved_region == NEUTRAL_REGION
    menu = verified.menus[0]
    assert menu.recipe_url is None
    assert menu.available_ingredients[0].matched_item_id == 101
    assert menu.available_ingredients[0].fridge_quantity == 1.0
    assert menu.available_ingredients[0].days_until_expiry == 1
    # Phase 263: 가격 후보·예상 비용은 만들지 않는다(키는 남고 값은 빈 목록·None)
    assert menu.missing_ingredients[0].name == "두부"
    assert menu.missing_ingredients[0].nearby_mart_options == []
    assert menu.missing_ingredients[0].online_shopping_options == []
    assert menu.estimated_missing_cost_nearby_krw is None
    assert menu.estimated_missing_cost_online_krw is None


def test_daiso_mcp_client_and_price_helpers_are_gone() -> None:
    """Phase 263: 가격 정보를 없앴다 — daiso-mcp 클라이언트·도구·설정과 가격 조사 함수가 없다."""
    import importlib.util

    from app.core.config import Settings
    from app.services import menu_agent, menu_graph

    assert importlib.util.find_spec("app.services.daiso_mcp_client") is None
    for name in (
        "build_daiso_tools",
        "DaisoMcpClient",
        "lookup_missing_prices",
        "daiso_price_options",
        "parse_grounded_prices",
        "price_research_prompt",
        "search_link_option",
        "TASK_SENTENCE_WITH_PRICES",
        "TASK_SENTENCE_DEFER_PRICES",
        "RESEARCH_PRICE_BLOCK_HEADER",
    ):
        assert not hasattr(menu_agent, name), name
    for name in (
        "NODE_PRICE_LOOKUP",
        "verify_price_options",
        "remapped_totals",
        "fill_moved_search_links",
        "apply_price_results",
        "missing_price_names",
    ):
        assert not hasattr(menu_graph, name), name
    assert "price_lookup" not in menu_graph.GRAPH_NODES
    assert not any(field.startswith("daiso") for field in Settings.model_fields)
