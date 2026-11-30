from datetime import date, timedelta

import httpx
import pytest
from fastapi.testclient import TestClient

from app.core.config import settings
from app.schemas.item import ItemCategory
from app.schemas.menu_recommendation import (
    AvailableIngredient,
    MenuRecommendationAgentOutput,
    MissingIngredient,
    PriceOption,
    RecommendedMenu,
)
from app.services.daiso_mcp_client import DaisoMcpClient
from app.services.menu_agent import sanitize_url, verify_and_match_output


def _login_user(client: TestClient, nickname: str, email: str) -> dict[str, str]:
    tokens = client.post(
        "/api/v1/auth/dev-login",
        json={"nickname": nickname, "email": email},
    ).json()
    return {"Authorization": f"Bearer {tokens['access_token']}"}


def test_menu_recommendation_end_to_end_and_shopping_integration(
    client: TestClient,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    monkeypatch.setattr(settings, "ai_menu_mode", "stub")
    monkeypatch.setattr(settings, "openai_model", "gpt-6-luna")

    headers = _login_user(client, "민수", "minsu-menu@example.com")
    hh = client.post(
        "/api/v1/households",
        json={"name": "우리집", "create_default_locations": True},
        headers=headers,
    ).json()
    hh_id = hh["id"]

    # 1. Update household location settings
    loc_res = client.patch(
        f"/api/v1/households/{hh_id}/location-settings",
        json={
            "region_name": "서울 강남구 역삼동",
            "preferred_marts": "이마트,홈플러스,쿠팡",
        },
        headers=headers,
    )
    assert loc_res.status_code == 200
    assert loc_res.json()["region_name"] == "서울 강남구 역삼동"
    assert loc_res.json()["preferred_marts"] == "이마트,홈플러스,쿠팡"

    # 2. Add expiring fridge items
    locations = client.get(f"/api/v1/households/{hh_id}/locations", headers=headers).json()
    location_id = locations[0]["id"]
    pork = client.post(
        f"/api/v1/households/{hh_id}/items",
        json={
            "location_id": location_id,
            "name": "돼지고기 앞다리살",
            "category": "MEAT_FISH",
            "quantity": 1,
            "unit": "팩",
            "expiry_date": (date.today() + timedelta(days=2)).isoformat(),
            "expiry_type": "USE_BY",
        },
        headers=headers,
    ).json()
    kimchi = client.post(
        f"/api/v1/households/{hh_id}/items",
        json={
            "location_id": location_id,
            "name": "배추김치",
            "category": "FRESH",
            "quantity": 1,
            "unit": "포기",
            "expiry_date": (date.today() + timedelta(days=10)).isoformat(),
            "expiry_type": "BEST_BEFORE",
        },
        headers=headers,
    ).json()

    # 3. Generate menu recommendation
    rec_res = client.post(
        f"/api/v1/households/{hh_id}/menu-recommendations",
        json={
            "servings": 2,
            "max_cook_minutes": 30,
            "style_preference": "얼큰한 한식",
            "prioritize_expiring": True,
        },
        headers=headers,
    )
    assert rec_res.status_code == 201
    rec = rec_res.json()
    assert rec["model_name"] == "gpt-6-luna-stub"
    assert rec["resolved_region"] == "서울 강남구 역삼동"
    assert len(rec["menus"]) >= 1

    menu = rec["menus"][0]
    assert menu["recipe_url"].startswith("https://")
    matched_ids = {ing["matched_item_id"] for ing in menu["available_ingredients"]}
    assert pork["id"] in matched_ids
    assert kimchi["id"] in matched_ids

    # Verify both nearby mart/convenience store AND online shopping options exist
    missing = menu["missing_ingredients"]
    assert len(missing) >= 1
    assert any(
        opt["channel"] == "NEARBY_MART" for opt in missing[0]["nearby_mart_options"]
    )
    assert any(
        opt["channel"] == "CONVENIENCE_STORE" for opt in missing[0]["nearby_mart_options"]
    )
    assert any(
        opt["channel"] == "ONLINE_SHOPPING" for opt in missing[0]["online_shopping_options"]
    )
    assert menu["estimated_missing_cost_nearby_krw"] is not None
    assert menu["estimated_missing_cost_online_krw"] is not None

    # 4. List & retrieve history
    history = client.get(
        f"/api/v1/households/{hh_id}/menu-recommendations",
        headers=headers,
    )
    assert history.status_code == 200
    assert len(history.json()) == 1
    assert history.json()[0]["id"] == rec["id"]

    detail = client.get(
        f"/api/v1/households/{hh_id}/menu-recommendations/{rec['id']}",
        headers=headers,
    )
    assert detail.status_code == 200
    assert detail.json()["id"] == rec["id"]

    # 5. Cross-household access is forbidden
    outsider_headers = _login_user(client, "외부인", "outsider-menu@example.com")
    forbidden = client.get(
        f"/api/v1/households/{hh_id}/menu-recommendations",
        headers=outsider_headers,
    )
    assert forbidden.status_code == 403

    # 6. Add missing ingredients to Phase 6 shopping list
    add_res = client.post(
        f"/api/v1/households/{hh_id}/menu-recommendations/{rec['id']}/add-to-shopping",
        json={
            "items": [
                {
                    "name": "두부 1모",
                    "category": "FRESH",
                    "quantity": 1,
                    "unit": "모",
                    "memo": "쿠팡 1,980원 / GS25 2,200원",
                },
                {
                    "name": "대파",
                    "category": "FRESH",
                    "quantity": 1,
                    "unit": "단",
                    "memo": "이마트 약 2,980원",
                },
            ]
        },
        headers=headers,
    )
    assert add_res.status_code == 201
    assert add_res.json()["added_count"] == 2

    shopping_list = client.get(
        f"/api/v1/households/{hh_id}/shopping-items",
        headers=headers,
    ).json()
    names = {item["name"] for item in shopping_list}
    assert {"두부 1모", "대파"}.issubset(names)


def test_url_sanitization_and_inventory_rematching() -> None:
    assert sanitize_url("https://www.10000recipe.com/recipe/1") == "https://www.10000recipe.com/recipe/1"
    assert sanitize_url("javascript:alert(1)") is None
    assert sanitize_url("data:text/html,hi") is None
    assert sanitize_url("   ") is None

    raw = MenuRecommendationAgentOutput(
        resolved_region="서울 송파구",
        menus=[
            RecommendedMenu(
                title="계란말이",
                summary="간단 반찬",
                recipe_url="javascript:evil()",
                available_ingredients=[
                    AvailableIngredient(name="계란", required_amount="3개"),
                ],
                missing_ingredients=[
                    MissingIngredient(
                        name="당근",
                        required_amount="1/3개",
                        category=ItemCategory.FRESH,
                        nearby_mart_options=[
                            PriceOption(
                                channel="NEARBY_MART",
                                store_name="이마트",
                                product_name="당근 1봉",
                                price_krw=2500,
                                price_display="2,500원",
                                url="javascript:bad()",
                            )
                        ],
                        online_shopping_options=[
                            PriceOption(
                                channel="ONLINE_SHOPPING",
                                store_name="쿠팡",
                                product_name="당근 500g",
                                price_krw=2100,
                                price_display="2,100원",
                                url="https://www.coupang.com/np/search?q=carrot",
                            )
                        ],
                    )
                ],
            )
        ],
    )
    inventory = [
        {
            "id": 77,
            "name": "유정란 계란 15구",
            "category": "DAIRY",
            "quantity": 10.0,
            "unit": "개",
            "days_until_expiry": 3,
            "memo": None,
        }
    ]
    verified = verify_and_match_output(raw, inventory, "서울 송파구")
    menu = verified.menus[0]
    assert menu.recipe_url is None
    assert menu.available_ingredients[0].matched_item_id == 77
    assert menu.available_ingredients[0].fridge_quantity == 10.0
    assert menu.missing_ingredients[0].nearby_mart_options[0].url is None
    assert (
        menu.missing_ingredients[0].online_shopping_options[0].url
        == "https://www.coupang.com/np/search?q=carrot"
    )
    assert menu.estimated_missing_cost_nearby_krw == 2500
    assert menu.estimated_missing_cost_online_krw == 2100


def test_daiso_mcp_client_graceful_fallback_on_timeout(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    def _raise_timeout(*args, **kwargs):
        raise httpx.TimeoutException("timed out")

    monkeypatch.setattr(httpx.Client, "post", _raise_timeout)
    client = DaisoMcpClient(base_url="https://mcp.aka.page", timeout_seconds=1.0, enabled=True)
    result = client.search_nearby_marts("서울 강남구")
    assert result["ok"] is False
    assert result["fallback"] is True

    disabled = DaisoMcpClient(enabled=False)
    res_disabled = disabled.search_convenience_store_products("두부")
    assert res_disabled["ok"] is False
    assert res_disabled["reason"] == "daiso_mcp_disabled"


def test_menu_recommendation_rate_limit(
    client: TestClient,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    monkeypatch.setattr(settings, "ai_menu_mode", "stub")
    monkeypatch.setattr(settings, "rate_limit_enabled", True)
    monkeypatch.setattr(settings, "rate_limit_ai_menu_per_minute", 2)

    headers = _login_user(client, "한도테스트", "ratelimit-menu@example.com")
    hh = client.post(
        "/api/v1/households",
        json={"name": "테스트가구", "create_default_locations": False},
        headers=headers,
    ).json()
    hh_id = hh["id"]

    for _ in range(2):
        res = client.post(
            f"/api/v1/households/{hh_id}/menu-recommendations",
            json={"servings": 2},
            headers=headers,
        )
        assert res.status_code == 201

    blocked = client.post(
        f"/api/v1/households/{hh_id}/menu-recommendations",
        json={"servings": 2},
        headers=headers,
    )
    assert blocked.status_code == 429
    assert blocked.json()["error"]["code"] == "RATE_LIMITED"
