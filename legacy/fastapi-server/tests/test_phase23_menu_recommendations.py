"""Phase 23 integration tests: selected_item_ids, fridge_only, quota protection, YouTube fields."""

from __future__ import annotations

import json
from datetime import datetime, timedelta
from typing import Any

import pytest
from fastapi.testclient import TestClient
from sqlalchemy import Engine
from sqlalchemy.orm import sessionmaker

from app.core.config import settings
from app.db.models import MenuRecommendation
from app.schemas.item import KST, ItemCategory
from app.schemas.menu_recommendation import (
    AvailableIngredient,
    MenuRecommendationAgentOutput,
    MissingIngredient,
    RecommendedMenu,
)
from app.services import menu_agent


def _login(client: TestClient, nickname: str, email: str) -> dict[str, str]:
    tokens = client.post(
        "/api/v1/auth/dev-login",
        json={"nickname": nickname, "email": email},
    ).json()
    return {"Authorization": f"Bearer {tokens['access_token']}"}


def _create_household(client: TestClient, headers: dict[str, str], name: str) -> int:
    return client.post(
        "/api/v1/households",
        json={"name": name, "create_default_locations": True},
        headers=headers,
    ).json()["id"]


def _add_item(
    client: TestClient,
    headers: dict[str, str],
    hh_id: int,
    name: str,
    *,
    days: int = 3,
    category: str = "FRESH",
) -> dict[str, Any]:
    locations = client.get(f"/api/v1/households/{hh_id}/locations", headers=headers).json()
    res = client.post(
        f"/api/v1/households/{hh_id}/items",
        json={
            "location_id": locations[0]["id"],
            "name": name,
            "category": category,
            "quantity": 1,
            "unit": "개",
            "expiry_date": (datetime.now(KST).date() + timedelta(days=days)).isoformat(),
            "expiry_type": "USE_BY",
        },
        headers=headers,
    )
    assert res.status_code == 201, res.text
    return res.json()


def _status(client: TestClient, headers: dict[str, str], hh_id: int) -> dict[str, Any]:
    return client.get(
        f"/api/v1/households/{hh_id}/menu-recommendations/status",
        headers=headers,
    ).json()


@pytest.fixture()
def stub_mode(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(settings, "ai_menu_mode", "stub")
    monkeypatch.setattr(settings, "openai_model", "gpt-6-luna")
    monkeypatch.setattr(settings, "ai_menu_daily_limit_per_household", 1)
    monkeypatch.setattr(settings, "rate_limit_enabled", False)


def test_selected_items_fridge_only_success_returns_extended_fields(
    client: TestClient,
    stub_mode: None,
) -> None:
    headers = _login(client, "선택유저", "phase23-select@example.com")
    hh_id = _create_household(client, headers, "선택가구")
    pork = _add_item(client, headers, hh_id, "삼겹살", days=2, category="MEAT_FISH")
    kimchi = _add_item(client, headers, hh_id, "배추김치", days=10)
    onion = _add_item(client, headers, hh_id, "양파", days=5)
    _add_item(client, headers, hh_id, "우유", days=1, category="DAIRY")

    res = client.post(
        f"/api/v1/households/{hh_id}/menu-recommendations",
        json={
            "servings": 2,
            # duplicates are removed while preserving order
            "selected_item_ids": [kimchi["id"], pork["id"], kimchi["id"], onion["id"]],
            "fridge_only": True,
        },
        headers=headers,
    )
    assert res.status_code == 201, res.text
    body = res.json()
    assert body["status"] == "SUCCEEDED"
    assert body["fridge_only"] is True
    assert body["selected_item_ids"] == [kimchi["id"], pork["id"], onion["id"]]
    assert body["selected_item_names"] == ["배추김치", "삼겹살", "양파"]
    assert body["fallback_notice"] is None

    menu = body["menus"][0]
    assert menu["missing_ingredients"] == []
    assert menu["estimated_missing_cost_nearby_krw"] is None
    assert menu["estimated_missing_cost_online_krw"] is None
    assert set(menu["used_selected_items"]) == {"배추김치", "삼겹살", "양파"}
    assert menu["pantry_seasonings"]
    assert all(
        ing["matched_item_id"] is not None for ing in menu["available_ingredients"]
    )
    assert menu["youtube_video_id"] == "dQw4w9WgXcQ"
    assert menu["youtube_url"] == "https://www.youtube.com/watch?v=dQw4w9WgXcQ"
    assert menu["youtube_title"]

    # The persisted JSON keeps all Phase 23 fields for list/detail (household sharing)
    detail = client.get(
        f"/api/v1/households/{hh_id}/menu-recommendations/{body['id']}",
        headers=headers,
    ).json()
    assert detail["fridge_only"] is True
    assert detail["selected_item_names"] == ["배추김치", "삼겹살", "양파"]
    assert detail["menus"][0]["used_selected_items"] == menu["used_selected_items"]
    listed = client.get(
        f"/api/v1/households/{hh_id}/menu-recommendations", headers=headers
    ).json()
    assert listed[0]["selected_item_ids"] == body["selected_item_ids"]

    assert _status(client, headers, hh_id)["used_today"] == 1


def test_default_request_keeps_legacy_behavior_without_prices(
    client: TestClient,
    stub_mode: None,
) -> None:
    headers = _login(client, "기본유저", "phase23-default@example.com")
    hh_id = _create_household(client, headers, "기본가구")
    _add_item(client, headers, hh_id, "돼지고기 앞다리살", days=2, category="MEAT_FISH")

    res = client.post(
        f"/api/v1/households/{hh_id}/menu-recommendations",
        json={"servings": 2},
        headers=headers,
    )
    assert res.status_code == 201
    body = res.json()
    assert body["fridge_only"] is False
    assert body["selected_item_ids"] == []
    assert body["selected_item_names"] == []
    menu = body["menus"][0]
    assert menu["missing_ingredients"]
    # Phase 263: 가격 정보를 없앴다 — 예상 비용은 언제나 null, 가격 후보는 빈 목록(키는 남는다)
    assert menu["estimated_missing_cost_online_krw"] is None
    assert menu["estimated_missing_cost_nearby_krw"] is None
    assert all(
        m["nearby_mart_options"] == [] and m["online_shopping_options"] == []
        for m in menu["missing_ingredients"]
    )
    assert menu["used_selected_items"] == []


def test_invalid_selected_items_blocked_before_quota_reservation(
    client: TestClient,
    stub_mode: None,
) -> None:
    owner = _login(client, "주인", "phase23-owner@example.com")
    attacker = _login(client, "타가구", "phase23-attacker@example.com")
    hh_id = _create_household(client, owner, "주인가구")
    other_hh = _create_household(client, attacker, "타가구집")
    mine = _add_item(client, owner, hh_id, "두부", days=3)
    foreign = _add_item(client, attacker, other_hh, "소고기", days=3, category="MEAT_FISH")
    discarded = _add_item(client, owner, hh_id, "상한 우유", days=1, category="DAIRY")
    assert (
        client.post(
            f"/api/v1/households/{hh_id}/items/{discarded['id']}/discard", headers=owner
        ).status_code
        == 200
    )

    invalid_sets = [
        [mine["id"], foreign["id"]],  # other household's item (IDOR)
        [discarded["id"]],  # not ACTIVE
        [mine["id"], 987_654_321],  # non-existent
    ]
    error_bodies = []
    for ids in invalid_sets:
        res = client.post(
            f"/api/v1/households/{hh_id}/menu-recommendations",
            json={"selected_item_ids": ids},
            headers=owner,
        )
        assert res.status_code == 400, res.text
        err = res.json()["error"]
        assert err["code"] == "INVALID_SELECTED_ITEMS"
        error_bodies.append((err["message"], err["details"]))

    # No oracle: foreign / inactive / missing ids produce identical errors
    assert len(set(json.dumps(b, ensure_ascii=False) for b in error_bodies)) == 1

    st = _status(client, owner, hh_id)
    assert st["used_today"] == 0
    assert st["remaining_today"] == 1
    assert (
        client.get(f"/api/v1/households/{hh_id}/menu-recommendations", headers=owner).json()
        == []
    )

    ok = client.post(
        f"/api/v1/households/{hh_id}/menu-recommendations",
        json={"selected_item_ids": [mine["id"]]},
        headers=owner,
    )
    assert ok.status_code == 201
    assert ok.json()["selected_item_names"] == ["두부"]


def test_fridge_only_empty_inventory_returns_400_without_quota(
    client: TestClient,
    stub_mode: None,
) -> None:
    headers = _login(client, "빈냉장고", "phase23-empty@example.com")
    hh_id = _create_household(client, headers, "빈가구")

    res = client.post(
        f"/api/v1/households/{hh_id}/menu-recommendations",
        json={"fridge_only": True},
        headers=headers,
    )
    assert res.status_code == 400
    assert res.json()["error"]["code"] == "EMPTY_FRIDGE_INVENTORY"
    assert _status(client, headers, hh_id)["used_today"] == 0

    # Without fridge_only an empty fridge is still allowed (legacy behavior)
    legacy = client.post(
        f"/api/v1/households/{hh_id}/menu-recommendations",
        json={"fridge_only": False},
        headers=headers,
    )
    assert legacy.status_code == 201


@pytest.mark.parametrize(
    "payload",
    [
        {"selected_item_ids": [0]},
        {"selected_item_ids": [-3]},
        {"selected_item_ids": ["5"]},
        {"selected_item_ids": [True]},
        {"selected_item_ids": [1.5]},
        {"selected_item_ids": list(range(1, 32))},
        {"fridge_only": "maybe"},
    ],
)
def test_request_schema_validation_rejects_bad_selected_ids(
    client: TestClient,
    stub_mode: None,
    payload: dict[str, Any],
) -> None:
    headers = _login(client, "검증유저", "phase23-validate@example.com")
    hh_id = _create_household(client, headers, "검증가구")
    res = client.post(
        f"/api/v1/households/{hh_id}/menu-recommendations",
        json=payload,
        headers=headers,
    )
    assert res.status_code == 422
    assert _status(client, headers, hh_id)["used_today"] == 0


def _unmakeable_stub(*_args: Any, **kwargs: Any) -> MenuRecommendationAgentOutput:
    return MenuRecommendationAgentOutput(
        resolved_region=kwargs.get("resolved_region", "대한민국"),
        menus=[
            RecommendedMenu(
                title="굴소스 볶음",
                summary="굴소스가 꼭 필요한 메뉴",
                available_ingredients=[AvailableIngredient(name="생수", required_amount="1병")],
                missing_ingredients=[
                    MissingIngredient(name="굴소스", category=ItemCategory.ETC)
                ],
            )
        ],
    )


def test_no_fridge_only_menu_found_sync_422_and_async_failed_without_quota(
    client: TestClient,
    stub_mode: None,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    original_stub_output = menu_agent._generate_stub_output
    monkeypatch.setattr("app.services.menu_agent._generate_stub_output", _unmakeable_stub)
    headers = _login(client, "폴백유저", "phase23-fallback@example.com")
    hh_id = _create_household(client, headers, "폴백가구")
    water = _add_item(client, headers, hh_id, "생수", days=100, category="ETC")

    sync_res = client.post(
        f"/api/v1/households/{hh_id}/menu-recommendations",
        json={"fridge_only": True, "selected_item_ids": [water["id"]]},
        headers=headers,
    )
    assert sync_res.status_code == 422
    err = sync_res.json()["error"]
    assert err["code"] == "NO_FRIDGE_ONLY_MENU_FOUND"
    assert err["details"]["quota_consumed"] is False

    history = client.get(
        f"/api/v1/households/{hh_id}/menu-recommendations", headers=headers
    ).json()
    assert history[0]["status"] == "FAILED"
    assert history[0]["error_code"] == "NO_FRIDGE_ONLY_MENU_FOUND"
    assert history[0]["fridge_only"] is True
    assert history[0]["selected_item_names"] == ["생수"]
    assert _status(client, headers, hh_id)["used_today"] == 0

    async_res = client.post(
        f"/api/v1/households/{hh_id}/menu-recommendations?async_mode=true",
        json={"fridge_only": True},
        headers=headers,
    )
    assert async_res.status_code == 201
    detail = client.get(
        f"/api/v1/households/{hh_id}/menu-recommendations/{async_res.json()['id']}",
        headers=headers,
    ).json()
    assert detail["status"] == "FAILED"
    assert detail["error_code"] == "NO_FRIDGE_ONLY_MENU_FOUND"
    assert _status(client, headers, hh_id)["used_today"] == 0

    # Quota is intact: switching to shopping-inclusive recommendation succeeds
    monkeypatch.setattr(
        "app.services.menu_agent._generate_stub_output", original_stub_output
    )
    retry = client.post(
        f"/api/v1/households/{hh_id}/menu-recommendations",
        json={"fridge_only": False},
        headers=headers,
    )
    assert retry.status_code == 201


def test_async_mode_running_record_exposes_selected_context(
    client: TestClient,
    stub_mode: None,
) -> None:
    headers = _login(client, "비동기유저", "phase23-async@example.com")
    hh_id = _create_household(client, headers, "비동기가구")
    egg = _add_item(client, headers, hh_id, "계란", days=4, category="DAIRY")

    res = client.post(
        f"/api/v1/households/{hh_id}/menu-recommendations?async_mode=true",
        json={"selected_item_ids": [egg["id"]], "fridge_only": True},
        headers=headers,
    )
    assert res.status_code == 201
    initial = res.json()
    assert initial["fridge_only"] is True
    assert initial["selected_item_names"] == ["계란"]

    final = client.get(
        f"/api/v1/households/{hh_id}/menu-recommendations/{initial['id']}",
        headers=headers,
    ).json()
    assert final["status"] == "SUCCEEDED"
    assert final["menus"][0]["used_selected_items"] == ["계란"]


def test_legacy_result_json_is_backward_compatible(
    client: TestClient,
    sqlite_engine: Engine,
    stub_mode: None,
) -> None:
    headers = _login(client, "레거시", "phase23-legacy@example.com")
    hh_id = _create_household(client, headers, "레거시가구")
    rec_id = client.post(
        f"/api/v1/households/{hh_id}/menu-recommendations",
        json={"servings": 2},
        headers=headers,
    ).json()["id"]

    legacy_json = json.dumps(
        {
            "resolved_region": "서울",
            "menus": [
                {
                    "title": "옛날 메뉴",
                    "summary": "Phase 22 이전 형식",
                    "recipe_url": "https://www.10000recipe.com/recipe/1",
                    "available_ingredients": [],
                    "missing_ingredients": [],
                }
            ],
        },
        ensure_ascii=False,
    )
    session = sessionmaker(bind=sqlite_engine)()
    try:
        row = session.get(MenuRecommendation, rec_id)
        assert row is not None
        row.result_json = legacy_json
        session.commit()
    finally:
        session.close()

    detail = client.get(
        f"/api/v1/households/{hh_id}/menu-recommendations/{rec_id}", headers=headers
    )
    assert detail.status_code == 200
    body = detail.json()
    assert body["fridge_only"] is False
    assert body["selected_item_ids"] == []
    assert body["fallback_notice"] is None
    menu = body["menus"][0]
    assert menu["youtube_url"] is None
    assert menu["youtube_video_id"] is None
    assert menu["used_selected_items"] == []
    assert menu["pantry_seasonings"] == []
