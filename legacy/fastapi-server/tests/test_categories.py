from fastapi.testclient import TestClient


def _auth_header(client: TestClient, nickname: str) -> dict[str, str]:
    res = client.post("/api/v1/auth/dev-login", json={"nickname": nickname})
    assert res.status_code == 200
    return {"Authorization": f"Bearer {res.json()['access_token']}"}


def test_categories_crud_migration_and_dynamic_validation(client: TestClient) -> None:
    headers = _auth_header(client, "cat_owner")

    hh_res = client.post("/api/v1/households", headers=headers, json={"name": "카테고리 하우스"})
    assert hh_res.status_code == 201
    hh_id = hh_res.json()["id"]

    # 1. 기본 7종 카테고리 자동 시드 확인
    list_res = client.get(f"/api/v1/households/{hh_id}/categories", headers=headers)
    assert list_res.status_code == 200
    cats = list_res.json()
    assert len(cats) == 7
    assert [c["code"] for c in cats] == [
        "FRESH",
        "MEAT_FISH",
        "DAIRY",
        "PROCESSED",
        "BEVERAGE",
        "SAUCE",
        "ETC",
    ]
    assert all(c["is_default"] is True for c in cats)

    # 2. 기본 카테고리 이름/아이콘/색상/정렬 순서 수정
    fresh = cats[0]
    patch_res = client.patch(
        f"/api/v1/households/{hh_id}/categories/{fresh['id']}",
        headers=headers,
        json={"name": "채소/과일", "icon": "nutrition", "color_hex": "#16a34a", "sort_order": 0},
    )
    assert patch_res.status_code == 200
    assert patch_res.json()["name"] == "채소/과일"
    assert patch_res.json()["color_hex"] == "#16A34A"
    assert patch_res.json()["code"] == "FRESH"

    # 3. 커스텀 카테고리 신규 생성 및 중복 이름 차단
    create_res = client.post(
        f"/api/v1/households/{hh_id}/categories",
        headers=headers,
        json={"name": "밀키트", "icon": "takeout_dining", "color_hex": "#ea580c"},
    )
    assert create_res.status_code == 201
    custom_cat = create_res.json()
    assert custom_cat["code"].startswith("CUSTOM_")
    assert custom_cat["is_default"] is False
    assert custom_cat["sort_order"] == 7

    dup_res = client.post(
        f"/api/v1/households/{hh_id}/categories",
        headers=headers,
        json={"name": "밀키트"},
    )
    assert dup_res.status_code == 409
    assert dup_res.json()["error"]["code"] == "CATEGORY_NAME_DUPLICATE"

    # 4. 커스텀 카테고리로 재고 품목 및 장보기 품목 등록 + 필터링
    loc_res = client.get(
        f"/api/v1/households/{hh_id}/locations?format=flat", headers=headers
    )
    loc_id = loc_res.json()[0]["id"]

    item_res = client.post(
        f"/api/v1/households/{hh_id}/items",
        headers=headers,
        json={
            "location_id": loc_id,
            "name": "부대찌개 밀키트",
            "category": custom_cat["code"],
            "quantity": 1,
            "unit": "팩",
        },
    )
    assert item_res.status_code == 201
    item_id = item_res.json()["id"]
    assert item_res.json()["category"] == custom_cat["code"]

    # 존재하지 않는 카테고리 코드 차단
    bad_item_res = client.post(
        f"/api/v1/households/{hh_id}/items",
        headers=headers,
        json={
            "location_id": loc_id,
            "name": "잘못된 품목",
            "category": "NO_SUCH_CATEGORY",
        },
    )
    assert bad_item_res.status_code == 400
    assert bad_item_res.json()["error"]["code"] == "INVALID_CATEGORY"

    # 커스텀 카테고리 필터링 조회
    filtered = client.get(
        f"/api/v1/households/{hh_id}/items?category={custom_cat['code']}",
        headers=headers,
    )
    assert filtered.status_code == 200
    assert len(filtered.json()) == 1
    assert filtered.json()[0]["id"] == item_id

    # 장보기 품목에도 커스텀 카테고리 등록
    shop_res = client.post(
        f"/api/v1/households/{hh_id}/shopping-items",
        headers=headers,
        json={"name": "샤브샤브 밀키트", "category": custom_cat["code"]},
    )
    assert shop_res.status_code == 201
    shop_id = shop_res.json()["id"]
    assert shop_res.json()["category"] == custom_cat["code"]

    bad_shop_res = client.post(
        f"/api/v1/households/{hh_id}/shopping-items",
        headers=headers,
        json={"name": "잘못된 장보기", "category": "INVALID_CODE"},
    )
    assert bad_shop_res.status_code == 400
    assert bad_shop_res.json()["error"]["code"] == "INVALID_CATEGORY"

    # 5. 카테고리 삭제 시 소속 재고/장보기 품목 일괄 이관
    del_res = client.delete(
        f"/api/v1/households/{hh_id}/categories/{custom_cat['id']}?move_to_code=PROCESSED",
        headers=headers,
    )
    assert del_res.status_code == 200
    assert del_res.json()["moved_to_code"] == "PROCESSED"

    moved_item = client.get(
        f"/api/v1/households/{hh_id}/items/{item_id}", headers=headers
    )
    assert moved_item.status_code == 200
    assert moved_item.json()["category"] == "PROCESSED"

    moved_shops = client.get(
        f"/api/v1/households/{hh_id}/shopping-items", headers=headers
    )
    assert moved_shops.status_code == 200
    shop_entry = next(s for s in moved_shops.json() if s["id"] == shop_id)
    assert shop_entry["category"] == "PROCESSED"

    # 6. 마지막 1개 카테고리 삭제 보호 검증
    remaining = client.get(
        f"/api/v1/households/{hh_id}/categories", headers=headers
    ).json()
    for cat in remaining[:-1]:
        r = client.delete(
            f"/api/v1/households/{hh_id}/categories/{cat['id']}", headers=headers
        )
        assert r.status_code == 200

    last_cat = remaining[-1]
    last_del = client.delete(
        f"/api/v1/households/{hh_id}/categories/{last_cat['id']}", headers=headers
    )
    assert last_del.status_code == 400
    assert last_del.json()["error"]["code"] == "LAST_CATEGORY_CANNOT_DELETE"
