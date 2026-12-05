from datetime import datetime, timedelta

import pytest
from fastapi.testclient import TestClient

from app.core.config import settings
from app.core.rate_limit import RateLimiter
from app.schemas.item import KST


def _setup(client: TestClient, nickname: str, email: str) -> tuple[dict[str, str], int, int]:
    login = client.post(
        "/api/v1/auth/dev-login",
        json={"nickname": nickname, "email": email},
    ).json()
    headers = {"Authorization": f"Bearer {login['access_token']}"}
    hh = client.post(
        "/api/v1/households",
        json={"name": f"{nickname}네 냉장고", "create_default_locations": True},
        headers=headers,
    ).json()
    locs = client.get(
        f"/api/v1/households/{hh['id']}/locations?format=flat",
        headers=headers,
    ).json()
    return headers, hh["id"], locs[0]["id"]


def test_move_shopping_items_to_inventory(client: TestClient) -> None:
    headers, hh_id, loc_id = _setup(client, "입고", "move-p16@example.com")

    s1 = client.post(
        f"/api/v1/households/{hh_id}/shopping-items",
        json={"name": "우유", "category": "DAIRY", "quantity": 2, "unit": "팩", "memo": "저지방"},
        headers=headers,
    ).json()
    s2 = client.post(
        f"/api/v1/households/{hh_id}/shopping-items",
        json={"name": "대파", "category": "FRESH", "quantity": 1, "unit": "단"},
        headers=headers,
    ).json()

    expiry = (datetime.now(KST).date() + timedelta(days=7)).isoformat()
    move_res = client.post(
        f"/api/v1/households/{hh_id}/shopping-items/move-to-inventory",
        json={
            "items": [
                {
                    "shopping_item_id": s1["id"],
                    "location_id": loc_id,
                    "expiry_date": expiry,
                    "expiry_type": "USE_BY",
                },
                {
                    "shopping_item_id": s2["id"],
                    "location_id": loc_id,
                    "expiry_date": None,
                    "expiry_type": "NONE",
                },
            ]
        },
        headers=headers,
    )
    assert move_res.status_code == 201
    data = move_res.json()
    assert data["moved_count"] == 2
    assert len(data["created_item_ids"]) == 2

    # Shopping list should now be empty
    remaining_shopping = client.get(
        f"/api/v1/households/{hh_id}/shopping-items",
        headers=headers,
    ).json()
    assert remaining_shopping == []

    # Inventory should contain both items
    inv_items = client.get(
        f"/api/v1/households/{hh_id}/items",
        headers=headers,
    ).json()
    names = {i["name"] for i in inv_items}
    assert names == {"우유", "대파"}


def test_monthly_item_stats(client: TestClient) -> None:
    headers, hh_id, loc_id = _setup(client, "통계", "stats-p16@example.com")

    def _add(name: str, category: str) -> int:
        res = client.post(
            f"/api/v1/households/{hh_id}/items",
            json={
                "location_id": loc_id,
                "name": name,
                "category": category,
                "quantity": 1,
                "unit": "개",
            },
            headers=headers,
        )
        assert res.status_code == 201
        return res.json()["id"]

    i1 = _add("우유", "DAIRY")
    i2 = _add("계란", "FRESH")
    i3 = _add("시금치", "FRESH")
    i4 = _add("상추", "FRESH")

    for item_id in (i1, i2):
        r = client.post(f"/api/v1/households/{hh_id}/items/{item_id}/consume", headers=headers)
        assert r.status_code == 200
    for item_id in (i3, i4):
        r = client.post(f"/api/v1/households/{hh_id}/items/{item_id}/discard", headers=headers)
        assert r.status_code == 200

    stats_res = client.get(f"/api/v1/households/{hh_id}/items/stats", headers=headers)
    assert stats_res.status_code == 200
    stats = stats_res.json()
    assert stats["consumed_count"] == 2
    assert stats["discarded_count"] == 2
    assert stats["consumption_rate_percent"] == 50
    assert stats["top_discarded_category"] == "FRESH"


def test_refresh_grace_window_avoids_false_positive_revocation(
    client: TestClient, monkeypatch: pytest.MonkeyPatch
) -> None:
    monkeypatch.setattr(settings, "auth_refresh_reuse_grace_seconds", 5)
    login = client.post(
        "/api/v1/auth/dev-login",
        json={"nickname": "grace", "email": "grace-p16@example.com"},
    ).json()
    old_refresh = login["refresh_token"]

    rotated = client.post("/api/v1/auth/refresh", json={"refresh_token": old_refresh})
    assert rotated.status_code == 200
    new_refresh = rotated.json()["refresh_token"]

    # Within 5s grace window: old token returns 401, but new token remains valid
    dup = client.post("/api/v1/auth/refresh", json={"refresh_token": old_refresh})
    assert dup.status_code == 401
    still_ok = client.post("/api/v1/auth/refresh", json={"refresh_token": new_refresh})
    assert still_ok.status_code == 200


def test_rate_limiter_enforces_max_keys_bound() -> None:
    limiter = RateLimiter(window_seconds=60, max_keys=5)
    for i in range(20):
        assert limiter.hit(f"ip-{i}", limit=10) is True
    assert len(limiter._hits) <= 5
