from datetime import UTC, datetime, timedelta
from pathlib import Path

import pytest
from fastapi.testclient import TestClient
from sqlalchemy.orm import Session

from app.core.config import settings
from app.db.models import MenuRecommendation
from app.services.media import resolve_media_path

VALID_WEBP = b"RIFF\x1a\x00\x00\x00WEBPVP8 \x0e\x00\x00\x00" + b"\x00" * 16


def _login_and_create_household(
    client: TestClient, nickname: str, email: str, hh_name: str
) -> tuple[dict[str, str], int, int]:
    login = client.post(
        "/api/v1/auth/dev-login",
        json={"nickname": nickname, "email": email},
    ).json()
    headers = {"Authorization": f"Bearer {login['access_token']}"}
    hh = client.post(
        "/api/v1/households",
        json={"name": hh_name, "create_default_locations": True},
        headers=headers,
    ).json()
    locs = client.get(
        f"/api/v1/households/{hh['id']}/locations?format=flat",
        headers=headers,
    ).json()
    return headers, hh["id"], locs[0]["id"]


def test_cross_household_media_key_injection_is_rejected(
    client: TestClient, tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    monkeypatch.setattr(settings, "media_storage_dir", str(tmp_path))
    headers_a, hh_a, loc_a = _login_and_create_household(client, "A", "a-p15@example.com", "A집")
    headers_b, hh_b, loc_b = _login_and_create_household(client, "B", "b-p15@example.com", "B집")

    # Household A uploads an image
    urls = client.post(
        f"/api/v1/households/{hh_a}/items/photo-upload-url",
        json={"detail_size_bytes": len(VALID_WEBP), "thumb_size_bytes": len(VALID_WEBP)},
        headers=headers_a,
    ).json()
    put_res = client.put(
        urls["detail_upload_url"],
        content=VALID_WEBP,
        headers={**headers_a, "Content-Type": "image/webp"},
    )
    assert put_res.status_code == 200
    a_detail_key = urls["detail_image_key"]
    assert resolve_media_path(a_detail_key).is_file()

    # Household B attempts to attach Household A's media key to B's item -> 400 INVALID_MEDIA_KEY
    bad_create = client.post(
        f"/api/v1/households/{hh_b}/items",
        json={
            "location_id": loc_b,
            "name": "공격 품목",
            "category": "ETC",
            "quantity": 1,
            "unit": "개",
            "detail_image_key": a_detail_key,
        },
        headers=headers_b,
    )
    assert bad_create.status_code == 400
    assert bad_create.json()["error"]["code"] == "INVALID_MEDIA_KEY"
    # Household A's file must remain untouched
    assert resolve_media_path(a_detail_key).is_file()

    # Household A attaches own key, then deletes item -> disk file cleaned up
    created = client.post(
        f"/api/v1/households/{hh_a}/items",
        json={
            "location_id": loc_a,
            "name": "우유",
            "category": "DAIRY",
            "quantity": 1,
            "unit": "팩",
            "detail_image_key": a_detail_key,
        },
        headers=headers_a,
    )
    assert created.status_code == 201
    item_id = created.json()["id"]
    del_res = client.delete(f"/api/v1/households/{hh_a}/items/{item_id}", headers=headers_a)
    assert del_res.status_code == 200
    assert not resolve_media_path(a_detail_key).exists()


def test_cascade_location_delete_cleans_up_media_files(
    client: TestClient, tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    monkeypatch.setattr(settings, "media_storage_dir", str(tmp_path))
    headers, hh_id, _ = _login_and_create_household(client, "C", "c-p15@example.com", "C집")

    sub_loc = client.post(
        f"/api/v1/households/{hh_id}/locations",
        json={"name": "임시 칸", "storage_type": "CUSTOM"},
        headers=headers,
    ).json()

    urls = client.post(
        f"/api/v1/households/{hh_id}/items/photo-upload-url",
        json={"detail_size_bytes": len(VALID_WEBP), "thumb_size_bytes": len(VALID_WEBP)},
        headers=headers,
    ).json()
    client.put(
        urls["detail_upload_url"],
        content=VALID_WEBP,
        headers={**headers, "Content-Type": "image/webp"},
    )
    client.put(
        urls["thumb_upload_url"],
        content=VALID_WEBP,
        headers={**headers, "Content-Type": "image/webp"},
    )

    created = client.post(
        f"/api/v1/households/{hh_id}/items",
        json={
            "location_id": sub_loc["id"],
            "name": "계란",
            "category": "FRESH",
            "quantity": 1,
            "unit": "판",
            "detail_image_key": urls["detail_image_key"],
            "thumb_image_key": urls["thumb_image_key"],
        },
        headers=headers,
    )
    assert created.status_code == 201

    cascade_del = client.delete(
        f"/api/v1/households/{hh_id}/locations/{sub_loc['id']}?strategy=cascade",
        headers=headers,
    )
    assert cascade_del.status_code == 200
    assert not resolve_media_path(urls["detail_image_key"]).exists()
    assert not resolve_media_path(urls["thumb_image_key"]).exists()


def test_clear_memo_consume_error_envelope_and_whitespace_validation(client: TestClient) -> None:
    headers, hh_id, loc_id = _login_and_create_household(client, "D", "d-p15@example.com", "D집")

    # Whitespace-only name rejected with 422
    bad_item = client.post(
        f"/api/v1/households/{hh_id}/items",
        json={"location_id": loc_id, "name": "   ", "category": "ETC", "quantity": 1, "unit": "개"},
        headers=headers,
    )
    assert bad_item.status_code == 422

    # Create item with memo, then clear via clear_memo=True
    item = client.post(
        f"/api/v1/households/{hh_id}/items",
        json={
            "location_id": loc_id,
            "name": "두부",
            "category": "FRESH",
            "quantity": 2,
            "unit": "모",
            "memo": "찌개용",
        },
        headers=headers,
    ).json()
    assert item["memo"] == "찌개용"

    cleared = client.patch(
        f"/api/v1/households/{hh_id}/items/{item['id']}",
        json={"clear_memo": True},
        headers=headers,
    )
    assert cleared.status_code == 200
    assert cleared.json()["memo"] is None

    # consume_item with remaining_quantity > current returns standard AppError envelope
    bad_consume = client.post(
        f"/api/v1/households/{hh_id}/items/{item['id']}/consume",
        json={"remaining_quantity": 99},
        headers=headers,
    )
    assert bad_consume.status_code == 422
    body = bad_consume.json()
    assert body["error"]["code"] == "INVALID_REMAINING_QUANTITY"
    assert body["error"]["request_id"]


def test_stale_running_ai_job_is_reaped_and_unblocks_daily_quota(
    client: TestClient, db_session: Session, monkeypatch: pytest.MonkeyPatch
) -> None:
    monkeypatch.setattr(settings, "ai_menu_mode", "stub")
    monkeypatch.setattr(settings, "ai_menu_daily_limit_per_household", 1)
    headers, hh_id, _ = _login_and_create_household(client, "E", "e-p15@example.com", "E집")

    # Insert a stuck RUNNING job created 10 minutes ago
    stale_rec = MenuRecommendation(
        household_id=hh_id,
        requested_by=1,
        model_name="gpt-6-luna",
        status="RUNNING",
        progress_stage="실행 중",
        request_context_json="{}",
        result_json='{"resolved_region":"대한민국","menus":[]}',
        created_at=datetime.now(UTC) - timedelta(minutes=10),
    )
    db_session.add(stale_rec)
    db_session.commit()
    stale_id = stale_rec.id

    # Checking status should reap the stale RUNNING job and report remaining_today == 1
    st = client.get(
        f"/api/v1/households/{hh_id}/menu-recommendations/status",
        headers=headers,
    )
    assert st.status_code == 200
    assert st.json()["used_today"] == 0
    assert st.json()["remaining_today"] == 1

    db_session.expire_all()
    refreshed = db_session.get(MenuRecommendation, stale_id)
    assert refreshed is not None
    assert refreshed.status == "FAILED"
    assert refreshed.error_code == "AI_JOB_STALE"
