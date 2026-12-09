//! `tests/test_categories.py` (장보기 품목 부분은 DB 직접 시드/조회로 대체).

mod common;

use common::TestApp;
use fridge_server::params;
use fridge_server::time::utc_now;
use serde_json::{Value, json};

async fn seed_shopping_item(app: &TestApp, hh: i64, user_id: i64, category: &str) -> i64 {
    let now = utc_now();
    let mut tx = app.state.db.begin().await.unwrap();
    let id = tx
        .insert_returning_id(
            "INSERT INTO shopping_items (household_id, name, category, quantity, unit, is_purchased, \
             created_by, updated_by, created_at, updated_at) \
             VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10) RETURNING id",
            params![
                hh,
                "샤브샤브 밀키트",
                category,
                1.0f64,
                "개",
                false,
                user_id,
                user_id,
                now,
                now
            ],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    id
}

async fn shopping_category(app: &TestApp, id: i64) -> String {
    let mut tx = app.state.db.begin().await.unwrap();
    let r = tx
        .fetch_one(
            "SELECT category FROM shopping_items WHERE id = $1",
            params![id],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    r.get("category").unwrap()
}

#[tokio::test]
async fn categories_crud_migration_and_dynamic_validation() {
    let app = TestApp::new().await;
    let (uid, t) = app.seed_user("cat_owner", None).await;
    // 카테고리 없는 가구에서 목록 조회 시 기본 7종 자동 시드
    let hh = {
        let now = utc_now();
        let mut tx = app.state.db.begin().await.unwrap();
        let hh = tx
            .insert_returning_id(
                "INSERT INTO households (name, created_by, created_at) VALUES ($1, $2, $3) RETURNING id",
                params!["카테고리 하우스", uid, now],
            )
            .await
            .unwrap();
        tx.execute(
            "INSERT INTO household_members (household_id, user_id, role, joined_at) VALUES ($1, $2, 'OWNER', $3)",
            params![hh, uid, now],
        )
        .await
        .unwrap();
        tx.execute(
            "INSERT INTO storage_locations (household_id, name, storage_type, sort_order, created_at, updated_at) \
             VALUES ($1, '냉장실', 'FRIDGE', 0, $2, $3)",
            params![hh, now, now],
        )
        .await
        .unwrap();
        tx.commit().await.unwrap();
        hh
    };
    let t = t.as_str();
    let base = format!("/api/v1/households/{hh}/categories");

    let res = app.get(&base, Some(t)).await;
    assert_eq!(res.status, 200);
    let cats = res.json();
    let codes: Vec<&str> = cats
        .as_array()
        .unwrap()
        .iter()
        .map(|c| c["code"].as_str().unwrap())
        .collect();
    assert_eq!(
        codes,
        [
            "FRESH",
            "MEAT_FISH",
            "DAIRY",
            "PROCESSED",
            "BEVERAGE",
            "SAUCE",
            "ETC"
        ]
    );
    assert!(
        cats.as_array()
            .unwrap()
            .iter()
            .all(|c| c["is_default"] == true)
    );
    let keys: Vec<&str> = cats[0]
        .as_object()
        .unwrap()
        .keys()
        .map(String::as_str)
        .collect();
    assert_eq!(
        keys,
        [
            "id",
            "household_id",
            "code",
            "name",
            "icon",
            "color_hex",
            "sort_order",
            "is_default"
        ]
    );

    let fresh = cats[0].clone();
    let patch = app
        .patch(
            &format!("{base}/{}", fresh["id"]),
            Some(t),
            json!({"name": "채소/과일", "icon": "nutrition", "color_hex": "#16a34a", "sort_order": 0}),
        )
        .await;
    assert_eq!(patch.status, 200, "{}", patch.text());
    let p = patch.json();
    assert_eq!(p["name"], "채소/과일");
    assert_eq!(p["color_hex"], "#16A34A");
    assert_eq!(p["code"], "FRESH");

    // 잘못된 색상 → 422, icon null 로 지우기
    let bad = app
        .patch(
            &format!("{base}/{}", fresh["id"]),
            Some(t),
            json!({"color_hex": "green"}),
        )
        .await;
    assert_eq!(bad.status, 422);
    let cleared = app
        .patch(
            &format!("{base}/{}", fresh["id"]),
            Some(t),
            json!({"icon": null}),
        )
        .await
        .json();
    assert_eq!(cleared["icon"], Value::Null);
    assert_eq!(cleared["color_hex"], "#16A34A");

    let created = app
        .post(
            &base,
            Some(t),
            json!({"name": "밀키트", "icon": "takeout_dining", "color_hex": "#ea580c"}),
        )
        .await;
    assert_eq!(created.status, 201, "{}", created.text());
    let custom = created.json();
    assert!(custom["code"].as_str().unwrap().starts_with("CUSTOM_"));
    assert_eq!(custom["is_default"], false);
    assert_eq!(custom["sort_order"], 7);
    assert_eq!(custom["color_hex"], "#EA580C");

    let defaults = app
        .post(&base, Some(t), json!({"name": "기본값"}))
        .await
        .json();
    assert_eq!(defaults["icon"], "label");
    assert_eq!(defaults["color_hex"], "#00685F");
    assert_eq!(defaults["sort_order"], 8);

    let dup = app.post(&base, Some(t), json!({"name": " 밀키트 "})).await;
    assert_eq!(dup.status, 409);
    assert_eq!(dup.error_code(), "CATEGORY_NAME_DUPLICATE");

    let loc_id = app
        .get(
            &format!("/api/v1/households/{hh}/locations?format=flat"),
            Some(t),
        )
        .await
        .json()[0]["id"]
        .clone();
    let item = app
        .post(
            &format!("/api/v1/households/{hh}/items"),
            Some(t),
            json!({"location_id": loc_id, "name": "부대찌개 밀키트", "category": custom["code"], "quantity": 1, "unit": "팩"}),
        )
        .await;
    assert_eq!(item.status, 201, "{}", item.text());
    let item_id = item.json()["id"].clone();
    assert_eq!(item.json()["category"], custom["code"]);

    let bad_item = app
        .post(
            &format!("/api/v1/households/{hh}/items"),
            Some(t),
            json!({"location_id": loc_id, "name": "잘못된 품목", "category": "NO_SUCH_CATEGORY"}),
        )
        .await;
    assert_eq!(bad_item.status, 400);
    assert_eq!(bad_item.error_code(), "INVALID_CATEGORY");
    assert_eq!(
        bad_item.json()["error"]["message"],
        "존재하지 않는 카테고리 코드입니다: NO_SUCH_CATEGORY"
    );

    let filtered = app
        .get(
            &format!(
                "/api/v1/households/{hh}/items?category={}",
                custom["code"].as_str().unwrap()
            ),
            Some(t),
        )
        .await
        .json();
    assert_eq!(filtered.as_array().unwrap().len(), 1);
    assert_eq!(filtered[0]["id"], item_id);

    let shop_id = seed_shopping_item(&app, hh, uid, custom["code"].as_str().unwrap()).await;

    let bad_move = app
        .delete(
            &format!("{base}/{}?move_to_code=NOPE", custom["id"]),
            Some(t),
        )
        .await;
    assert_eq!(bad_move.status, 400);
    assert_eq!(bad_move.error_code(), "INVALID_MOVE_TARGET");

    let del = app
        .delete(
            &format!("{base}/{}?move_to_code=processed", custom["id"]),
            Some(t),
        )
        .await;
    assert_eq!(del.status, 200, "{}", del.text());
    assert_eq!(
        del.json(),
        json!({"status": "ok", "moved_to_code": "PROCESSED"})
    );

    let moved = app
        .get(&format!("/api/v1/households/{hh}/items/{item_id}"), Some(t))
        .await;
    assert_eq!(moved.status, 200);
    assert_eq!(moved.json()["category"], "PROCESSED");
    assert_eq!(shopping_category(&app, shop_id).await, "PROCESSED");

    let remaining = app.get(&base, Some(t)).await.json();
    let remaining = remaining.as_array().unwrap();
    for cat in &remaining[..remaining.len() - 1] {
        let r = app.delete(&format!("{base}/{}", cat["id"]), Some(t)).await;
        assert_eq!(r.status, 200, "{}", r.text());
    }
    let last = &remaining[remaining.len() - 1];
    let r = app.delete(&format!("{base}/{}", last["id"]), Some(t)).await;
    assert_eq!(r.status, 400);
    assert_eq!(r.error_code(), "LAST_CATEGORY_CANNOT_DELETE");

    let r = app.delete(&format!("{base}/999999"), Some(t)).await;
    assert_eq!(r.status, 404);
    assert_eq!(r.error_code(), "CATEGORY_NOT_FOUND");
}
