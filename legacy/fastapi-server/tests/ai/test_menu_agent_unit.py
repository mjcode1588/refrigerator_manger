"""Tier 1: Pure unit tests for menu_agent helpers and DaisoMcpClient parsing/fallback."""

from __future__ import annotations

from datetime import datetime, timedelta
from types import SimpleNamespace

import httpx
import pytest

from app.schemas.item import KST
from app.schemas.menu_recommendation import NEUTRAL_REGION, MenuRecommendationRequest
from app.services.daiso_mcp_client import DaisoMcpClient
from app.services.menu_agent import (
    build_daiso_tools,
    build_inventory_snapshot,
    sanitize_url,
    verify_and_match_output,
)
from tests.ai.conftest import FakeDaisoMcpClient, make_sample_agent_output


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


def test_verify_and_match_output_rematches_by_name_and_computes_min_costs(
    sample_inventory_snapshot: list[dict],
) -> None:
    raw = make_sample_agent_output(
        resolved_region="서울 강남구 역삼동",
        recipe_url="javascript:evil()",
        matched_item_id=None,
        nearby_url="javascript:bad()",
    )
    verified = verify_and_match_output(raw, sample_inventory_snapshot)

    # Phase 261: 모델·워커가 적어 온 지역은 쓰지 않는다 — 언제나 같은 값
    assert verified.resolved_region == NEUTRAL_REGION
    menu = verified.menus[0]
    assert menu.recipe_url is None
    assert menu.available_ingredients[0].matched_item_id == 101
    assert menu.available_ingredients[0].fridge_quantity == 1.0
    assert menu.available_ingredients[0].days_until_expiry == 1
    assert menu.missing_ingredients[0].nearby_mart_options[0].url is None
    # Nearby min is GS25 (2200) vs E-Mart (3200), Online min is Coupang (1980)
    assert menu.estimated_missing_cost_nearby_krw == 2200
    assert menu.estimated_missing_cost_online_krw == 1980


def test_daiso_mcp_client_parses_json_and_sse_responses() -> None:
    # Phase 124: 클라이언트가 스트리밍으로 읽으므로 전송 계층(MockTransport)으로 응답을 꾸민다.
    def _json(request: httpx.Request) -> httpx.Response:
        return httpx.Response(
            200,
            headers={"content-type": "application/json"},
            json={"jsonrpc": "2.0", "id": 1, "result": {"products": ["두부 300g"]}},
        )

    client = DaisoMcpClient(
        base_url="https://mcp.aka.page",
        timeout_seconds=2.0,
        enabled=True,
        transport=httpx.MockTransport(_json),
    )
    # Phase 261: 지역으로 주변 마트를 찾던 조회(`search_nearby_marts`)는 없다
    assert not hasattr(client, "search_nearby_marts")
    res_json = client.search_convenience_store_products("두부")
    assert res_json["ok"] is True
    assert res_json["fallback"] is False
    assert res_json["data"] == {"products": ["두부 300g"]}

    def _sse(request: httpx.Request) -> httpx.Response:
        payload = '{"jsonrpc":"2.0","id":1,"result":{"products":[{"name":"두부","price":2200}]}}'
        sse_body = f"event: message\ndata: {payload}\n\n"
        return httpx.Response(
            200,
            headers={"content-type": "text/event-stream"},
            text=sse_body,
        )

    client.transport = httpx.MockTransport(_sse)
    res_sse = client.search_convenience_store_products("두부", service="gs25")
    assert res_sse["ok"] is True
    assert res_sse["data"]["products"][0]["price"] == 2200


def test_daiso_tools_enforce_brand_whitelist_and_truncation() -> None:
    fake_client = FakeDaisoMcpClient(large_payload=True)
    tools = {t.name: t for t in build_daiso_tools(fake_client)}

    # Phase 261: 지역을 받는 도구(`lookup_nearby_marts`)는 없고, 남은 도구는 상품 이름만 받는다
    assert set(tools) == {"lookup_convenience_store_prices"}
    assert set(tools["lookup_convenience_store_prices"].args) == {"ingredient", "store_brand"}

    # Unknown store brand must fall back to "gs25"
    price_res = tools["lookup_convenience_store_prices"].invoke(
        {"ingredient": "두부", "store_brand": "unknown_brand"}
    )
    assert len(price_res) <= 2500
    assert fake_client.calls[-1] == (
        "search_convenience_store_products",
        {"ingredient": "두부", "service": "gs25"},
    )
