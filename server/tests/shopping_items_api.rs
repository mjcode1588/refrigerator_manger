//! `tests/test_shopping_items.py` + 장보기 관련 `test_security_hardening.py` / `test_phase16_features.py`
//! / `test_categories.py` 일부 포팅.

mod common;

use fridge_server::params;
use serde_json::json;

async fn first_location(app: &common::TestApp, hh: i64) -> i64 {
    let mut tx = app.state.db.begin().await.unwrap();
    let id = tx
        .scalar_i64(
            "SELECT id FROM storage_locations WHERE household_id = $1 ORDER BY id LIMIT 1",
            params![hh],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    id
}

#[tokio::test]
async fn shopping_list_shared_purchase_tracking_and_cleanup() {
    let app = common::TestApp::new().await;
    let (minsu_id, minsu) = app.seed_user("민수", None).await;
    let hh = app.seed_household(minsu_id, "우리집").await;
    let (minji_id, minji) = app.seed_user("민지", None).await;
    app.seed_member(hh, minji_id).await;
    let base = format!("/api/v1/households/{hh}/shopping-items");

    // 1. 민수가 두 품목 추가
    let milk = app
        .post(
            &base,
            Some(&minsu),
            json!({"name": "서울우유 1L", "category": "DAIRY", "quantity": 2, "unit": "팩", "memo": "저지방으로"}),
        )
        .await;
    assert_eq!(milk.status, 201, "{}", milk.text());
    let milk = milk.json();
    assert_eq!(milk["is_purchased"], false);
    assert_eq!(milk["purchased_by_nickname"], json!(null));
    assert_eq!(milk["quantity"], json!(2.0));
    assert_eq!(milk["memo"], "저지방으로");
    let keys: Vec<&String> = milk.as_object().unwrap().keys().collect();
    assert_eq!(
        keys,
        [
            "id",
            "household_id",
            "name",
            "category",
            "quantity",
            "unit",
            "memo",
            "is_purchased",
            "purchased_by",
            "purchased_by_nickname",
            "purchased_at",
            "created_by",
            "created_at",
            "updated_at"
        ]
    );

    let eggs = app
        .post(
            &base,
            Some(&minsu),
            json!({"name": "계란 30구", "category": "FRESH", "quantity": 1, "unit": "판"}),
        )
        .await;
    assert_eq!(eggs.status, 201);
    let eggs = eggs.json();

    // 2. 민지가 우유 구매 처리
    let purchased = app
        .patch(
            &format!("{base}/{}", milk["id"]),
            Some(&minji),
            json!({"is_purchased": true}),
        )
        .await;
    assert_eq!(purchased.status, 200, "{}", purchased.text());
    let p = purchased.json();
    assert_eq!(p["is_purchased"], true);
    assert_eq!(p["purchased_by_nickname"], "민지");
    assert_eq!(p["purchased_by"], minji_id);
    assert!(!p["purchased_at"].is_null());

    // 3. 미구매 먼저, 구매완료는 아래
    let listing = app.get(&base, Some(&minsu)).await;
    assert_eq!(listing.status, 200);
    let items = listing.json();
    let ids: Vec<i64> = items
        .as_array()
        .unwrap()
        .iter()
        .map(|i| i["id"].as_i64().unwrap())
        .collect();
    assert_eq!(
        ids,
        [eggs["id"].as_i64().unwrap(), milk["id"].as_i64().unwrap()]
    );
    assert_eq!(items[1]["is_purchased"], true);
    assert_eq!(items[1]["purchased_by_nickname"], "민지");

    // 4. 구매 취소 시 구매자 정보 제거
    let un = app
        .patch(
            &format!("{base}/{}", milk["id"]),
            Some(&minsu),
            json!({"is_purchased": false, "memo": "일반 우유도 괜찮음"}),
        )
        .await;
    assert_eq!(un.status, 200);
    let un = un.json();
    assert_eq!(un["is_purchased"], false);
    assert_eq!(un["purchased_by"], json!(null));
    assert_eq!(un["purchased_by_nickname"], json!(null));
    assert_eq!(un["purchased_at"], json!(null));
    assert_eq!(un["memo"], "일반 우유도 괜찮음");

    // 5. 계란 구매 → 구매완료 일괄 삭제
    let r = app
        .patch(
            &format!("{base}/{}", eggs["id"]),
            Some(&minji),
            json!({"is_purchased": true}),
        )
        .await;
    assert_eq!(r.status, 200);
    let cleared = app
        .post_empty(&format!("{base}/clear-purchased"), Some(&minsu))
        .await;
    assert_eq!(cleared.status, 200);
    assert_eq!(cleared.json(), json!({"deleted_count": 1}));

    let remaining = app.get(&base, Some(&minsu)).await.json();
    assert_eq!(remaining.as_array().unwrap().len(), 1);
    assert_eq!(remaining[0]["id"], milk["id"]);

    // 6. 삭제
    let del = app
        .delete(&format!("{base}/{}", milk["id"]), Some(&minsu))
        .await;
    assert_eq!(del.status, 204);
    assert!(del.bytes.is_empty());
    assert_eq!(app.get(&base, Some(&minsu)).await.json(), json!([]));

    // 활동 로그 기록 확인
    let mut tx = app.state.db.begin().await.unwrap();
    let rows = tx
        .fetch_all(
            "SELECT action_type, detail_json FROM activity_logs WHERE household_id = $1 AND entity_type = 'SHOPPING_ITEM' ORDER BY id",
            params![hh],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    let actions: Vec<String> = rows
        .iter()
        .map(|r| r.get::<String>("action_type").unwrap())
        .collect();
    assert_eq!(
        actions,
        [
            "CREATED",
            "CREATED",
            "PURCHASED",
            "UNPURCHASED",
            "PURCHASED",
            "CLEARED",
            "DELETED"
        ]
    );
    assert_eq!(
        rows[0].get::<String>("detail_json").unwrap(),
        r#"{"name": "서울우유 1L", "quantity": 2.0, "unit": "팩"}"#
    );
    assert_eq!(
        rows[5].get::<String>("detail_json").unwrap(),
        r#"{"deleted_count": 1}"#
    );
}

#[tokio::test]
async fn shopping_list_forbidden_for_non_member() {
    let app = common::TestApp::new().await;
    let (_t, hh) = app.seed_owner_household().await;
    let (_, outsider) = app.seed_user("외부인", None).await;
    let r = app
        .get(
            &format!("/api/v1/households/{hh}/shopping-items"),
            Some(&outsider),
        )
        .await;
    assert_eq!(r.status, 403);
    assert_eq!(r.error_code(), "FORBIDDEN");
    let r = app
        .get(&format!("/api/v1/households/{hh}/shopping-items"), None)
        .await;
    assert_eq!(r.status, 401);
}

#[tokio::test]
async fn shopping_item_missing_returns_404_not_500() {
    let app = common::TestApp::new().await;
    let (token, hh) = app.seed_owner_household().await;
    let r = app
        .patch(
            &format!("/api/v1/households/{hh}/shopping-items/999999"),
            Some(&token),
            json!({"name": "없는품목"}),
        )
        .await;
    assert_eq!(r.status, 404);
    assert_eq!(r.error_code(), "SHOPPING_ITEM_NOT_FOUND");
    let r = app
        .delete(
            &format!("/api/v1/households/{hh}/shopping-items/999999"),
            Some(&token),
        )
        .await;
    assert_eq!(r.status, 404);

    // 다른 가구의 품목도 404
    let (other_uid, other_token) = app.seed_user("남", None).await;
    let other_hh = app.seed_household(other_uid, "남의집").await;
    let item = app
        .post(
            &format!("/api/v1/households/{other_hh}/shopping-items"),
            Some(&other_token),
            json!({"name": "남의 우유"}),
        )
        .await
        .json();
    let r = app
        .patch(
            &format!("/api/v1/households/{hh}/shopping-items/{}", item["id"]),
            Some(&token),
            json!({"name": "탈취"}),
        )
        .await;
    assert_eq!(r.status, 404);
}

#[tokio::test]
async fn shopping_item_validation_and_defaults() {
    let app = common::TestApp::new().await;
    let (token, hh) = app.seed_owner_household().await;
    let base = format!("/api/v1/households/{hh}/shopping-items");

    // 기본값: category ETC, quantity 1, unit 개, 공백 memo → null, category 소문자 정규화
    let r = app
        .post(
            &base,
            Some(&token),
            json!({"name": "  두부  ", "memo": "   "}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    let b = r.json();
    assert_eq!(b["name"], "두부");
    assert_eq!(b["category"], "ETC");
    assert_eq!(b["quantity"], json!(1.0));
    assert_eq!(b["unit"], "개");
    assert_eq!(b["memo"], json!(null));
    let id = b["id"].as_i64().unwrap();

    let r = app
        .post(
            &base,
            Some(&token),
            json!({"name": "콩나물", "category": " dairy ", "quantity": "1.5"}),
        )
        .await;
    assert_eq!(r.status, 201);
    assert_eq!(r.json()["category"], "DAIRY");
    assert_eq!(r.json()["quantity"], json!(1.5));

    for bad in [
        json!({"name": "   "}),
        json!({}),
        json!({"name": "x", "quantity": 0}),
        json!({"name": "x", "quantity": -1}),
        json!({"name": "x", "quantity": "abc"}),
        json!({"name": "x".repeat(151)}),
        json!({"name": "x", "unit": "  "}),
        json!({"name": "x", "memo": "m".repeat(501)}),
        json!({"name": 5}),
        json!([1, 2]),
    ] {
        let r = app.post(&base, Some(&token), bad.clone()).await;
        assert_eq!(r.status, 422, "{bad}: {}", r.text());
        assert!(r.json()["detail"].is_array());
    }

    let r = app
        .post(
            &base,
            Some(&token),
            json!({"name": "x", "category": "INVALID_CODE"}),
        )
        .await;
    assert_eq!(r.status, 400);
    assert_eq!(r.error_code(), "INVALID_CATEGORY");

    // PATCH 검증 / clear_memo / 카테고리 오류
    let item_url = format!("{base}/{id}");
    for bad in [
        json!({"quantity": 0}),
        json!({"name": "  "}),
        json!({"clear_memo": null}),
        json!({"is_purchased": "maybe"}),
    ] {
        let r = app.patch(&item_url, Some(&token), bad.clone()).await;
        assert_eq!(r.status, 422, "{bad}: {}", r.text());
    }
    let r = app
        .patch(&item_url, Some(&token), json!({"category": "nope"}))
        .await;
    assert_eq!(r.status, 400);
    assert_eq!(r.error_code(), "INVALID_CATEGORY");

    let r = app
        .patch(
            &item_url,
            Some(&token),
            json!({"memo": "찌개용", "quantity": 3}),
        )
        .await;
    assert_eq!(r.json()["memo"], "찌개용");
    assert_eq!(r.json()["quantity"], json!(3.0));
    let r = app
        .patch(
            &item_url,
            Some(&token),
            json!({"clear_memo": true, "memo": "무시됨", "category": "fresh"}),
        )
        .await;
    assert_eq!(r.status, 200);
    assert_eq!(r.json()["memo"], json!(null));
    assert_eq!(r.json()["category"], "FRESH");

    // 경로 파라미터 정수 아님 → 422
    let r = app
        .patch(&format!("{base}/abc"), Some(&token), json!({}))
        .await;
    assert_eq!(r.status, 422);

    // 구매완료 품목이 없으면 deleted_count 0 이고 활동 로그 없음
    let r = app
        .post_empty(&format!("{base}/clear-purchased"), Some(&token))
        .await;
    assert_eq!(r.json(), json!({"deleted_count": 0}));
}

#[tokio::test]
async fn move_shopping_items_to_inventory() {
    let app = common::TestApp::new().await;
    let (token, hh) = app.seed_owner_household().await;
    let loc = first_location(&app, hh).await;
    let base = format!("/api/v1/households/{hh}/shopping-items");

    let s1 = app
        .post(
            &base,
            Some(&token),
            json!({"name": "우유", "category": "DAIRY", "quantity": 2, "unit": "팩", "memo": "저지방"}),
        )
        .await
        .json();
    let s2 = app
        .post(
            &base,
            Some(&token),
            json!({"name": "대파", "category": "FRESH", "quantity": 1, "unit": "단"}),
        )
        .await
        .json();

    let expiry = (fridge_server::time::today_kst() + chrono::Duration::days(7)).to_string();
    let r = app
        .post(
            &format!("{base}/move-to-inventory"),
            Some(&token),
            json!({"items": [
                {"shopping_item_id": s1["id"], "location_id": loc, "expiry_date": expiry, "expiry_type": "USE_BY"},
                {"shopping_item_id": s2["id"], "location_id": loc, "expiry_date": null, "expiry_type": "NONE"},
                {"shopping_item_id": s1["id"], "location_id": loc}
            ]}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    let data = r.json();
    assert_eq!(data["moved_count"], 2);
    assert_eq!(data["created_item_ids"].as_array().unwrap().len(), 2);
    let keys: Vec<&String> = data.as_object().unwrap().keys().collect();
    let expected = ["moved_count", "created_item_ids", "merged_item_ids"];
    assert_eq!(keys, expected);
    // Phase 38: 합치기 없는 기존 요청은 빈 배열
    assert_eq!(data["merged_item_ids"], json!([]));

    assert_eq!(app.get(&base, Some(&token)).await.json(), json!([]));

    let mut tx = app.state.db.begin().await.unwrap();
    let rows = tx
        .fetch_all(
            "SELECT name, category, quantity, initial_quantity, unit, expiry_date, expiry_type, status, memo \
             FROM items WHERE household_id = $1 ORDER BY id",
            params![hh],
        )
        .await
        .unwrap();
    let activity = tx
        .fetch_one(
            "SELECT entity_type, entity_id, action_type, detail_json FROM activity_logs \
             WHERE household_id = $1 ORDER BY id DESC LIMIT 1",
            params![hh],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    assert_eq!(rows.len(), 2);
    assert_eq!(rows[0].get::<String>("name").unwrap(), "우유");
    assert_eq!(rows[0].get::<String>("category").unwrap(), "DAIRY");
    assert_eq!(
        rows[0].get::<rust_decimal::Decimal>("quantity").unwrap(),
        rust_decimal::Decimal::from(2)
    );
    assert_eq!(
        rows[0]
            .get::<rust_decimal::Decimal>("initial_quantity")
            .unwrap(),
        rust_decimal::Decimal::from(2)
    );
    assert_eq!(
        rows[0]
            .get::<chrono::NaiveDate>("expiry_date")
            .unwrap()
            .to_string(),
        expiry
    );
    assert_eq!(rows[0].get::<String>("expiry_type").unwrap(), "USE_BY");
    assert_eq!(rows[0].get::<String>("status").unwrap(), "ACTIVE");
    assert_eq!(
        rows[0].get::<Option<String>>("memo").unwrap().as_deref(),
        Some("저지방")
    );
    assert_eq!(rows[1].get::<String>("name").unwrap(), "대파");
    assert_eq!(rows[1].get::<String>("expiry_type").unwrap(), "NONE");
    assert_eq!(
        rows[1]
            .get::<Option<chrono::NaiveDate>>("expiry_date")
            .unwrap(),
        None
    );
    assert_eq!(activity.get::<String>("entity_type").unwrap(), "ITEM");
    assert_eq!(
        activity.get::<i64>("entity_id").unwrap(),
        data["created_item_ids"][0].as_i64().unwrap()
    );
    assert_eq!(
        activity.get::<String>("detail_json").unwrap(),
        r#"{"source": "shopping_list", "moved_count": 2, "name": "우유 외 1건"}"#
    );
}

#[tokio::test]
async fn move_to_inventory_rejects_foreign_location_and_validates() {
    let app = common::TestApp::new().await;
    let (token, hh) = app.seed_owner_household().await;
    let (other_uid, _) = app.seed_user("남", None).await;
    let other_hh = app.seed_household(other_uid, "남의집").await;
    let foreign_loc = first_location(&app, other_hh).await;
    let loc = first_location(&app, hh).await;
    let base = format!("/api/v1/households/{hh}/shopping-items");
    let s = app
        .post(&base, Some(&token), json!({"name": "우유"}))
        .await
        .json();
    let url = format!("{base}/move-to-inventory");

    let r = app
        .post(
            &url,
            Some(&token),
            json!({"items": [{"shopping_item_id": s["id"], "location_id": foreign_loc}]}),
        )
        .await;
    assert_eq!(r.status, 404);
    assert_eq!(r.error_code(), "LOCATION_NOT_FOUND");

    // 없는 장보기 품목 → 404, 앞선 입고도 롤백
    let r = app
        .post(
            &url,
            Some(&token),
            json!({"items": [
                {"shopping_item_id": s["id"], "location_id": loc},
                {"shopping_item_id": 999999, "location_id": loc}
            ]}),
        )
        .await;
    assert_eq!(r.status, 404);
    assert_eq!(r.error_code(), "SHOPPING_ITEM_NOT_FOUND");
    assert_eq!(
        app.get(&base, Some(&token))
            .await
            .json()
            .as_array()
            .unwrap()
            .len(),
        1
    );

    let too_many: Vec<_> = (0..51)
        .map(|_| json!({"shopping_item_id": s["id"], "location_id": loc}))
        .collect();
    for bad in [
        json!({"items": []}),
        json!({}),
        json!({"items": too_many}),
        json!({"items": [{"shopping_item_id": s["id"], "location_id": loc, "expiry_type": "SOON"}]}),
        json!({"items": [{"shopping_item_id": s["id"], "location_id": loc, "expiry_date": "not-a-date"}]}),
        json!({"items": [{"location_id": loc}]}),
    ] {
        let r = app.post(&url, Some(&token), bad.clone()).await;
        assert_eq!(r.status, 422, "{bad}: {}", r.text());
    }

    // 입고 시 카테고리가 사라졌으면 첫 번째 카테고리로 대체
    let mut tx = app.state.db.begin().await.unwrap();
    tx.execute(
        "UPDATE shopping_items SET category = 'GONE' WHERE id = $1",
        params![s["id"].as_i64().unwrap()],
    )
    .await
    .unwrap();
    tx.commit().await.unwrap();
    let r = app
        .post(
            &url,
            Some(&token),
            json!({"items": [{"shopping_item_id": s["id"], "location_id": loc, "expiry_date": "2030-01-01"}]}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    let mut tx = app.state.db.begin().await.unwrap();
    let row = tx
        .fetch_one(
            "SELECT category, expiry_type FROM items WHERE id = $1",
            params![r.json()["created_item_ids"][0].as_i64().unwrap()],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    assert_eq!(row.get::<String>("category").unwrap(), "FRESH");
    assert_eq!(row.get::<String>("expiry_type").unwrap(), "USE_BY");
}

#[tokio::test]
async fn shopping_item_accepts_custom_household_category() {
    let app = common::TestApp::new().await;
    let (token, hh) = app.seed_owner_household().await;
    let now = fridge_server::time::utc_now();
    let mut tx = app.state.db.begin().await.unwrap();
    tx.execute(
        "INSERT INTO household_categories (household_id, code, name, icon, color_hex, sort_order, is_default, created_at, updated_at) \
         VALUES ($1, 'CUSTOM_ABCD1234', '밀키트', NULL, NULL, 7, $2, $3, $4)",
        params![hh, false, now, now],
    )
    .await
    .unwrap();
    tx.commit().await.unwrap();
    let r = app
        .post(
            &format!("/api/v1/households/{hh}/shopping-items"),
            Some(&token),
            json!({"name": "샤브샤브 밀키트", "category": "custom_abcd1234"}),
        )
        .await;
    assert_eq!(r.status, 201);
    assert_eq!(r.json()["category"], "CUSTOM_ABCD1234");
}
