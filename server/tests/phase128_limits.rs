//! Phase 128 — 장소 개수·깊이, 품목·묶음·카테고리·초대 코드 상한, 끝난 품목 목록 상한.
//!
//! 상한 직전까지는 DB 에 직접 채우고(API 로 2000개를 만들면 느리다) 마지막 몇 건만 API 로 확인한다.

mod common;

use chrono::Duration;
use common::TestApp;
use fridge_server::params;
use fridge_server::routes::categories::MAX_CATEGORIES_PER_HOUSEHOLD;
use fridge_server::routes::households::MAX_ACTIVE_INVITES_PER_HOUSEHOLD;
use fridge_server::routes::items::FINISHED_ITEMS_LIST_LIMIT;
use fridge_server::routes::items::lots::{
    MAX_ACTIVE_ITEMS_PER_HOUSEHOLD, MAX_ACTIVE_LOTS_PER_ITEM, NewLot, insert_lot,
};
use fridge_server::services::locations::{MAX_LOCATION_DEPTH, MAX_LOCATIONS_PER_HOUSEHOLD};
use fridge_server::time::utc_now;
use futures::future::join_all;
use rust_decimal::Decimal;
use serde_json::{Value, json};

async fn scalar(app: &TestApp, sql: &str, id: i64) -> i64 {
    let mut tx = app.state.db.begin().await.unwrap();
    let n = tx.scalar_i64(sql, params![id]).await.unwrap();
    tx.commit().await.unwrap();
    n
}

async fn owner_id(app: &TestApp, hh: i64) -> i64 {
    scalar(
        app,
        "SELECT user_id FROM household_members WHERE household_id = $1",
        hh,
    )
    .await
}

async fn first_location(app: &TestApp, hh: i64) -> i64 {
    scalar(
        app,
        "SELECT MIN(id) FROM storage_locations WHERE household_id = $1",
        hh,
    )
    .await
}

/// 장소 행을 직접 넣는다 → id
async fn insert_location(app: &TestApp, hh: i64, parent: Option<i64>, name: &str) -> i64 {
    let now = utc_now();
    let mut tx = app.state.db.begin().await.unwrap();
    let id = tx
        .insert_returning_id(
            "INSERT INTO storage_locations (household_id, parent_id, name, storage_type, icon, sort_order, created_at, updated_at) \
             VALUES ($1, $2, $3, 'CUSTOM', NULL, 0, $4, $4) RETURNING id",
            params![hh, parent, name, now],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    id
}

/// 품목 `count` 개를 직접 넣는다 (`finished_at` 은 끝난 상태일 때 i 분 전). → id 목록
async fn insert_items(
    app: &TestApp,
    hh: i64,
    loc: i64,
    status: &str,
    count: i64,
    with_lot: bool,
) -> Vec<i64> {
    let uid = owner_id(app, hh).await;
    let now = utc_now();
    let mut ids = Vec::new();
    let mut tx = app.state.db.begin().await.unwrap();
    for i in 0..count {
        let finished = (status != "ACTIVE").then(|| now - Duration::minutes(i));
        let id = tx
            .insert_returning_id(
                "INSERT INTO items (household_id, location_id, name, category, quantity, initial_quantity, unit, \
                 expiry_date, expiry_type, status, memo, created_by, updated_by, created_at, updated_at, finished_at) \
                 VALUES ($1, $2, $3, 'ETC', $4, $4, '개', NULL, 'NONE', $5, NULL, $6, $6, $7, $7, $8) RETURNING id",
                params![
                    hh,
                    loc,
                    format!("{status}{i}"),
                    Decimal::ONE,
                    status,
                    uid,
                    now - Duration::minutes(i),
                    finished
                ],
            )
            .await
            .unwrap();
        if with_lot {
            let lot_id = insert_lot(&mut tx, id, hh, uid, &one_lot(Decimal::ONE))
                .await
                .unwrap();
            if status != "ACTIVE" {
                tx.execute(
                    "UPDATE item_lots SET status = $1 WHERE id = $2",
                    params![status, lot_id],
                )
                .await
                .unwrap();
            }
        }
        ids.push(id);
    }
    tx.commit().await.unwrap();
    ids
}

fn one_lot(q: Decimal) -> NewLot {
    NewLot {
        quantity: q,
        initial_quantity: q,
        expiry_date: None,
        opened_at: None,
        memo: None,
    }
}

async fn add_shopping(app: &TestApp, t: &str, hh: i64, name: &str) -> i64 {
    let r = app
        .post(
            &format!("/api/v1/households/{hh}/shopping-items"),
            Some(t),
            json!({"name": name}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    r.json()["id"].as_i64().unwrap()
}

// ---------------------------------------------------------------------------
// 장소

/// 가구당 장소 200개: 200번째까지 만들고 201번째는 `409 LOCATION_LIMIT_REACHED`.
#[tokio::test]
async fn location_count_limit() {
    let app = TestApp::new().await;
    let (t, hh) = app.seed_owner_household().await;
    let existing = scalar(
        &app,
        "SELECT COUNT(*) FROM storage_locations WHERE household_id = $1",
        hh,
    )
    .await;
    for i in existing..MAX_LOCATIONS_PER_HOUSEHOLD - 1 {
        insert_location(&app, hh, None, &format!("장소{i}")).await;
    }
    let url = format!("/api/v1/households/{hh}/locations");
    let r = app.post(&url, Some(&t), json!({"name": "마지막"})).await;
    assert_eq!(r.status, 201, "{}", r.text());
    let r = app.post(&url, Some(&t), json!({"name": "넘침"})).await;
    assert_eq!(r.status, 409, "{}", r.text());
    assert_eq!(r.error_code(), "LOCATION_LIMIT_REACHED");
    assert!(
        r.json()["error"]["message"]
            .as_str()
            .unwrap()
            .contains("200")
    );
    assert_eq!(
        scalar(
            &app,
            "SELECT COUNT(*) FROM storage_locations WHERE household_id = $1",
            hh
        )
        .await,
        MAX_LOCATIONS_PER_HOUSEHOLD
    );
    // 목록은 그대로 된다
    let r = app.get(&url, Some(&t)).await;
    assert_eq!(r.status, 200);
}

/// 깊이 5단계: 5단계 장소 아래에 만들면 `409 LOCATION_DEPTH_LIMIT`.
#[tokio::test]
async fn location_depth_limit_on_create() {
    let app = TestApp::new().await;
    let (t, hh) = app.seed_owner_household().await;
    let url = format!("/api/v1/households/{hh}/locations");
    let r = app.post(&url, Some(&t), json!({"name": "1단계"})).await;
    assert_eq!(r.status, 201, "{}", r.text());
    let mut parent = r.json()["id"].as_i64().unwrap();
    for level in 2..=MAX_LOCATION_DEPTH {
        let r = app
            .post(
                &url,
                Some(&t),
                json!({"name": format!("{level}단계"), "parent_id": parent}),
            )
            .await;
        assert_eq!(r.status, 201, "{level}: {}", r.text());
        assert_eq!(r.json()["depth"], level - 1);
        parent = r.json()["id"].as_i64().unwrap();
    }
    let r = app
        .post(
            &url,
            Some(&t),
            json!({"name": "6단계", "parent_id": parent}),
        )
        .await;
    assert_eq!(r.status, 409, "{}", r.text());
    assert_eq!(r.error_code(), "LOCATION_DEPTH_LIMIT");
}

/// 부모 변경: 옮기는 하위 트리의 높이까지 더해 5단계를 넘으면 거절. 삭제의 `move` 전략도 같은 규칙.
#[tokio::test]
async fn location_depth_limit_on_move() {
    let app = TestApp::new().await;
    let (t, hh) = app.seed_owner_household().await;
    // a(1) > b(2) > c(3) > d(4)
    let a = insert_location(&app, hh, None, "a").await;
    let b = insert_location(&app, hh, Some(a), "b").await;
    let c = insert_location(&app, hh, Some(b), "c").await;
    let d = insert_location(&app, hh, Some(c), "d").await;
    // x(1) > y(2)
    let x = insert_location(&app, hh, None, "x").await;
    let _y = insert_location(&app, hh, Some(x), "y").await;
    let base = format!("/api/v1/households/{hh}/locations");

    // x 를 d 아래로: x 5단계, y 6단계 → 거절
    let r = app
        .patch(&format!("{base}/{x}"), Some(&t), json!({"parent_id": d}))
        .await;
    assert_eq!(r.status, 409, "{}", r.text());
    assert_eq!(r.error_code(), "LOCATION_DEPTH_LIMIT");
    // 이름만 바꾸는 수정은 그대로
    let r = app
        .patch(&format!("{base}/{x}"), Some(&t), json!({"name": "x2"}))
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    // x 를 c 아래로: x 4단계, y 5단계 → 허용
    let r = app
        .patch(&format!("{base}/{x}"), Some(&t), json!({"parent_id": c}))
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    assert_eq!(r.json()["depth"], 3);

    // 삭제 `move`: x(4단계) 를 지우며 하위 y 를 d(4단계) 아래로 → y 5단계 허용
    // 반대로 c 를 지우며 하위(d, x>y, 높이 2)를 다른 장소 z(4단계) 아래로 → 6단계 거절
    let z = insert_location(&app, hh, Some(d), "z").await; // 5단계
    let r = app
        .delete(
            &format!("{base}/{c}?strategy=move&move_to_location_id={z}"),
            Some(&t),
        )
        .await;
    // z 는 c 의 하위라 원래 규칙(INVALID_MOVE_TARGET)이 먼저
    assert_eq!(r.status, 400, "{}", r.text());
    let p = insert_location(&app, hh, None, "p1").await;
    let p2 = insert_location(&app, hh, Some(p), "p2").await;
    let p3 = insert_location(&app, hh, Some(p2), "p3").await;
    let p4 = insert_location(&app, hh, Some(p3), "p4").await;
    let r = app
        .delete(
            &format!("{base}/{c}?strategy=move&move_to_location_id={p4}"),
            Some(&t),
        )
        .await;
    assert_eq!(r.status, 409, "{}", r.text());
    assert_eq!(r.error_code(), "LOCATION_DEPTH_LIMIT");
    // 최상위로 옮기는 것은 언제나 허용
    let r = app
        .patch(
            &format!("{base}/{x}"),
            Some(&t),
            json!({"change_parent": true, "parent_id": null}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    assert_eq!(r.json()["depth"], 0);
}

/// 상한 전에 만든 깊은 장소(8단계): 목록·이름 수정은 되고, 더 깊게 만드는 생성·이동만 막는다.
#[tokio::test]
async fn legacy_deep_locations_still_work() {
    let app = TestApp::new().await;
    let (t, hh) = app.seed_owner_household().await;
    let mut chain = Vec::new();
    let mut parent = None;
    for i in 1..=8 {
        let id = insert_location(&app, hh, parent, &format!("L{i}")).await;
        chain.push(id);
        parent = Some(id);
    }
    let base = format!("/api/v1/households/{hh}/locations");
    let r = app.get(&format!("{base}?format=flat"), Some(&t)).await;
    assert_eq!(r.status, 200, "{}", r.text());
    let deepest = r
        .json()
        .as_array()
        .unwrap()
        .iter()
        .find(|l| l["id"] == chain[7])
        .cloned()
        .unwrap();
    assert_eq!(deepest["depth"], 7);
    assert_eq!(
        deepest["full_path"],
        "L1 > L2 > L3 > L4 > L5 > L6 > L7 > L8"
    );
    let r = app.get(&base, Some(&t)).await;
    assert_eq!(r.status, 200, "{}", r.text());

    let r = app
        .patch(
            &format!("{base}/{}", chain[7]),
            Some(&t),
            json!({"name": "L8 새 이름"}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    // 더 깊게 만드는 생성은 거절
    let r = app
        .post(
            &base,
            Some(&t),
            json!({"name": "L9", "parent_id": chain[7]}),
        )
        .await;
    assert_eq!(r.status, 409, "{}", r.text());
    assert_eq!(r.error_code(), "LOCATION_DEPTH_LIMIT");
    // 얕아지는 이동(L4 하위 트리를 L1 아래로: 8 → 6단계)은 상한을 넘어도 허용
    let r = app
        .patch(
            &format!("{base}/{}", chain[3]),
            Some(&t),
            json!({"parent_id": chain[0]}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    assert_eq!(r.json()["depth"], 1);
    // 다시 깊어지는 이동(L4 를 L3 아래로: 6 → 8단계)은 거절
    let r = app
        .patch(
            &format!("{base}/{}", chain[3]),
            Some(&t),
            json!({"parent_id": chain[2]}),
        )
        .await;
    assert_eq!(r.status, 409, "{}", r.text());
    assert_eq!(r.error_code(), "LOCATION_DEPTH_LIMIT");
}

// ---------------------------------------------------------------------------
// 품목·묶음

/// 가구당 ACTIVE 품목 2000개: 등록·`냉장고에 넣기`(새 품목·되살리는 합치기)·묶음 추가로 되살리기 모두 상한.
#[tokio::test]
async fn active_item_limit() {
    let app = TestApp::new().await;
    let (t, hh) = app.seed_owner_household().await;
    let loc = first_location(&app, hh).await;
    insert_items(
        &app,
        hh,
        loc,
        "ACTIVE",
        MAX_ACTIVE_ITEMS_PER_HOUSEHOLD - 1,
        false,
    )
    .await;
    let consumed = insert_items(&app, hh, loc, "CONSUMED", 1, true).await[0];
    let items = format!("/api/v1/households/{hh}/items");

    let r = app
        .post(
            &items,
            Some(&t),
            json!({"name": "마지막", "location_id": loc}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    let last_id = r.json()["id"].as_i64().unwrap();
    let r = app
        .post(
            &items,
            Some(&t),
            json!({"name": "넘침", "location_id": loc}),
        )
        .await;
    assert_eq!(r.status, 409, "{}", r.text());
    assert_eq!(r.error_code(), "ITEM_LIMIT_REACHED");
    assert!(
        r.json()["error"]["message"]
            .as_str()
            .unwrap()
            .contains("2000")
    );

    // 다 먹은 품목에 묶음 추가(되살리기)도 상한
    let r = app
        .post(
            &format!("{items}/{consumed}/lots"),
            Some(&t),
            json!({"quantity": 1}),
        )
        .await;
    assert_eq!(r.status, 409, "{}", r.text());
    assert_eq!(r.error_code(), "ITEM_LIMIT_REACHED");

    // ACTIVE 품목에 묶음 추가는 품목 수가 늘지 않아 허용
    let r = app
        .post(
            &format!("{items}/{last_id}/lots"),
            Some(&t),
            json!({"quantity": 1}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());

    // 냉장고에 넣기: 새 품목·다 먹은 품목으로 합치기 모두 거절, 장보기 항목은 그대로
    let s1 = add_shopping(&app, &t, hh, "새 품목").await;
    let s2 = add_shopping(&app, &t, hh, "되살리기").await;
    let move_url = format!("/api/v1/households/{hh}/shopping-items/move-to-inventory");
    let r = app
        .post(
            &move_url,
            Some(&t),
            json!({"items": [{"shopping_item_id": s1, "location_id": loc}]}),
        )
        .await;
    assert_eq!(r.status, 409, "{}", r.text());
    assert_eq!(r.error_code(), "ITEM_LIMIT_REACHED");
    let r = app
        .post(
            &move_url,
            Some(&t),
            json!({"items": [{"shopping_item_id": s2, "location_id": loc, "merge_into_item_id": consumed}]}),
        )
        .await;
    assert_eq!(r.status, 409, "{}", r.text());
    assert_eq!(r.error_code(), "ITEM_LIMIT_REACHED");
    // ACTIVE 품목으로 합치기는 허용
    let r = app
        .post(
            &move_url,
            Some(&t),
            json!({"items": [{"shopping_item_id": s2, "location_id": loc, "merge_into_item_id": last_id}]}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    assert_eq!(
        scalar(
            &app,
            "SELECT COUNT(*) FROM shopping_items WHERE household_id = $1",
            hh
        )
        .await,
        1
    );
    let count_active = "SELECT COUNT(*) FROM items WHERE household_id = $1 AND status = 'ACTIVE'";
    assert_eq!(
        scalar(&app, count_active, hh).await,
        MAX_ACTIVE_ITEMS_PER_HOUSEHOLD
    );

    // 하나를 다 먹으면 다시 넣을 수 있다
    let r = app
        .post_empty(&format!("{items}/{last_id}/consume"), Some(&t))
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let r = app
        .post(
            &move_url,
            Some(&t),
            json!({"items": [{"shopping_item_id": s1, "location_id": loc}]}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    assert_eq!(
        scalar(&app, count_active, hh).await,
        MAX_ACTIVE_ITEMS_PER_HOUSEHOLD
    );
}

/// 품목당 ACTIVE 묶음 50개: 묶음 추가·장보기 합치기·일부 개봉 나누기 모두 `409 LOT_LIMIT_REACHED`.
#[tokio::test]
async fn active_lot_limit() {
    let app = TestApp::new().await;
    let (t, hh) = app.seed_owner_household().await;
    let loc = first_location(&app, hh).await;
    let items = format!("/api/v1/households/{hh}/items");
    let r = app
        .post(
            &items,
            Some(&t),
            json!({"name": "우유", "location_id": loc, "quantity": 2, "expiry_type": "NONE"}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    let id = r.json()["id"].as_i64().unwrap();
    let first_lot = r.json()["lots"][0]["id"].as_i64().unwrap();
    let uid = owner_id(&app, hh).await;
    let mut tx = app.state.db.begin().await.unwrap();
    for _ in 1..MAX_ACTIVE_LOTS_PER_ITEM {
        insert_lot(&mut tx, id, hh, uid, &one_lot(Decimal::ONE))
            .await
            .unwrap();
    }
    tx.commit().await.unwrap();

    let r = app
        .post(
            &format!("{items}/{id}/lots"),
            Some(&t),
            json!({"quantity": 1}),
        )
        .await;
    assert_eq!(r.status, 409, "{}", r.text());
    assert_eq!(r.error_code(), "LOT_LIMIT_REACHED");
    assert!(
        r.json()["error"]["message"]
            .as_str()
            .unwrap()
            .contains("50")
    );

    let s = add_shopping(&app, &t, hh, "우유").await;
    let move_url = format!("/api/v1/households/{hh}/shopping-items/move-to-inventory");
    let body =
        json!({"items": [{"shopping_item_id": s, "location_id": loc, "merge_into_item_id": id}]});
    let r = app.post(&move_url, Some(&t), body.clone()).await;
    assert_eq!(r.status, 409, "{}", r.text());
    assert_eq!(r.error_code(), "LOT_LIMIT_REACHED");

    // 일부 개봉(2개 중 1개)은 묶음을 나누므로 거절, 전부 개봉은 나누지 않아 허용
    let r = app
        .post(
            &format!("{items}/{id}/lots/{first_lot}/open"),
            Some(&t),
            json!({"quantity": 1}),
        )
        .await;
    assert_eq!(r.status, 409, "{}", r.text());
    assert_eq!(r.error_code(), "LOT_LIMIT_REACHED");
    let r = app
        .post(
            &format!("{items}/{id}/lots/{first_lot}/open"),
            Some(&t),
            json!({"quantity": 2}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());

    // 묶음 하나를 버리면 다시 합칠 수 있다
    let r = app
        .post_empty(&format!("{items}/{id}/lots/{first_lot}/discard"), Some(&t))
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let r = app.post(&move_url, Some(&t), body).await;
    assert_eq!(r.status, 201, "{}", r.text());
    assert_eq!(
        scalar(
            &app,
            "SELECT COUNT(*) FROM item_lots WHERE item_id = $1 AND status = 'ACTIVE'",
            id
        )
        .await,
        MAX_ACTIVE_LOTS_PER_ITEM
    );
}

/// 끝난 상태 목록은 끝난 시각 최근 500개만, ACTIVE 목록은 전부.
#[tokio::test]
async fn finished_item_list_is_capped() {
    let app = TestApp::new().await;
    let (t, hh) = app.seed_owner_household().await;
    let loc = first_location(&app, hh).await;
    let consumed = insert_items(
        &app,
        hh,
        loc,
        "CONSUMED",
        FINISHED_ITEMS_LIST_LIMIT + 10,
        false,
    )
    .await;
    insert_items(
        &app,
        hh,
        loc,
        "ACTIVE",
        FINISHED_ITEMS_LIST_LIMIT + 20,
        true,
    )
    .await;
    let items = format!("/api/v1/households/{hh}/items");

    let r = app
        .get(&format!("{items}?status=CONSUMED&sort=recent"), Some(&t))
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let list = r.json();
    let ids: Vec<i64> = list
        .as_array()
        .unwrap()
        .iter()
        .map(|v: &Value| v["id"].as_i64().unwrap())
        .collect();
    assert_eq!(ids.len() as i64, FINISHED_ITEMS_LIST_LIMIT);
    // i 분 전에 끝났으므로 앞쪽(최근) 500개만 남고 가장 오래된 10개는 빠진다
    let expected: Vec<i64> = consumed[..FINISHED_ITEMS_LIST_LIMIT as usize].to_vec();
    let mut got = ids.clone();
    got.sort_unstable();
    let mut want = expected.clone();
    want.sort_unstable();
    assert_eq!(got, want);

    let r = app
        .get(&format!("{items}?status=DISCARDED"), Some(&t))
        .await;
    assert_eq!(r.status, 200);
    assert_eq!(r.json().as_array().unwrap().len(), 0);

    let r = app.get(&items, Some(&t)).await;
    assert_eq!(r.status, 200);
    assert_eq!(
        r.json().as_array().unwrap().len() as i64,
        FINISHED_ITEMS_LIST_LIMIT + 20
    );
}

// ---------------------------------------------------------------------------
// 카테고리·초대 코드

/// 가구당 카테고리 100개(기본 포함): 100번째까지 만들고 그다음은 `409 CATEGORY_LIMIT_REACHED`.
#[tokio::test]
async fn category_limit() {
    let app = TestApp::new().await;
    let (t, hh) = app.seed_owner_household().await;
    let existing = scalar(
        &app,
        "SELECT COUNT(*) FROM household_categories WHERE household_id = $1",
        hh,
    )
    .await;
    assert!(existing > 0, "기본 카테고리가 있어야 한다");
    let now = utc_now();
    let mut tx = app.state.db.begin().await.unwrap();
    for i in existing..MAX_CATEGORIES_PER_HOUSEHOLD - 1 {
        tx.execute(
            "INSERT INTO household_categories (household_id, code, name, icon, color_hex, sort_order, is_default, created_at, updated_at) \
             VALUES ($1, $2, $3, 'label', '#00685F', $4, $5, $6, $6)",
            params![hh, format!("CUSTOM_T{i:05}"), format!("분류{i}"), i, false, now],
        )
        .await
        .unwrap();
    }
    tx.commit().await.unwrap();
    let url = format!("/api/v1/households/{hh}/categories");
    let r = app.post(&url, Some(&t), json!({"name": "마지막"})).await;
    assert_eq!(r.status, 201, "{}", r.text());
    let r = app.post(&url, Some(&t), json!({"name": "넘침"})).await;
    assert_eq!(r.status, 409, "{}", r.text());
    assert_eq!(r.error_code(), "CATEGORY_LIMIT_REACHED");
    assert!(
        r.json()["error"]["message"]
            .as_str()
            .unwrap()
            .contains("100")
    );
}

/// 활성 초대 코드는 가구당 10개: 11번째를 만들면 가장 오래된 활성 코드를 폐기하고 만든다.
/// 만료·다 쓴 코드는 세지 않고 건드리지 않는다.
#[tokio::test]
async fn invite_codes_keep_latest_active() {
    let app = TestApp::with_settings(|s| s.rate_limit_enabled = false).await;
    let (t, hh) = app.seed_owner_household().await;
    let uid = owner_id(&app, hh).await;
    let now = utc_now();
    // 만료된 코드·다 쓴 코드 각 1개
    let mut tx = app.state.db.begin().await.unwrap();
    for (code, expires, used) in [
        ("EXPIRED1", now - Duration::hours(1), 0i64),
        ("USEDUP01", now + Duration::hours(24), 1i64),
    ] {
        tx.execute(
            "INSERT INTO invite_codes (household_id, code, created_by, expires_at, max_uses, used_count, created_at) \
             VALUES ($1, $2, $3, $4, 1, $5, $6)",
            params![hh, code, uid, expires, used, now - Duration::days(1)],
        )
        .await
        .unwrap();
    }
    tx.commit().await.unwrap();

    let url = format!("/api/v1/households/{hh}/invites");
    let mut codes = Vec::new();
    for _ in 0..MAX_ACTIVE_INVITES_PER_HOUSEHOLD + 2 {
        let r = app.post(&url, Some(&t), json!({})).await;
        assert_eq!(r.status, 201, "{}", r.text());
        codes.push(r.json()["code"].as_str().unwrap().to_string());
    }
    let mut tx = app.state.db.begin().await.unwrap();
    let rows = tx
        .fetch_all(
            "SELECT code FROM invite_codes WHERE household_id = $1 ORDER BY id",
            params![hh],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    let left: Vec<String> = rows
        .iter()
        .map(|r| r.get::<String>("code").unwrap())
        .collect();
    let mut expected = vec!["EXPIRED1".to_string(), "USEDUP01".to_string()];
    expected.extend(codes[2..].iter().cloned());
    assert_eq!(left, expected);

    // 폐기된 코드로는 참여할 수 없다(404), 남은 코드는 된다
    let (_, joiner) = app.seed_user("참여자", None).await;
    let r = app
        .post(
            "/api/v1/households/join",
            Some(&joiner),
            json!({"code": codes[0]}),
        )
        .await;
    assert_eq!(r.status, 404, "{}", r.text());
    assert_eq!(r.error_code(), "INVALID_INVITE_CODE");
    let r = app
        .post(
            "/api/v1/households/join",
            Some(&joiner),
            json!({"code": codes[2]}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
}

/// 동시 요청: 상한 1개 전에서 품목 등록 3건·장소 생성 3건을 동시에 보내도 1건만 성공한다
/// (PostgreSQL 에서는 가구 단위 잠금으로 "센 뒤 추가"를 직렬화).
#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
async fn concurrent_creates_respect_limits() {
    let app = TestApp::new().await;
    let (t, hh) = app.seed_owner_household().await;
    let loc = first_location(&app, hh).await;
    insert_items(
        &app,
        hh,
        loc,
        "ACTIVE",
        MAX_ACTIVE_ITEMS_PER_HOUSEHOLD - 1,
        false,
    )
    .await;
    let items = format!("/api/v1/households/{hh}/items");
    let rs = join_all((0..3).map(|i| {
        app.post(
            &items,
            Some(&t),
            json!({"name": format!("동시{i}"), "location_id": loc}),
        )
    }))
    .await;
    let ok = rs.iter().filter(|r| r.status == 201).count();
    assert_eq!(
        ok,
        1,
        "{:?}",
        rs.iter().map(|r| r.text()).collect::<Vec<_>>()
    );
    assert!(
        rs.iter()
            .filter(|r| r.status != 201)
            .all(|r| r.status == 409 && r.error_code() == "ITEM_LIMIT_REACHED")
    );

    let existing = scalar(
        &app,
        "SELECT COUNT(*) FROM storage_locations WHERE household_id = $1",
        hh,
    )
    .await;
    for i in existing..MAX_LOCATIONS_PER_HOUSEHOLD - 1 {
        insert_location(&app, hh, None, &format!("장소{i}")).await;
    }
    let url = format!("/api/v1/households/{hh}/locations");
    let rs =
        join_all((0..3).map(|i| app.post(&url, Some(&t), json!({"name": format!("동시{i}")}))))
            .await;
    assert_eq!(rs.iter().filter(|r| r.status == 201).count(), 1);
    assert_eq!(
        scalar(
            &app,
            "SELECT COUNT(*) FROM storage_locations WHERE household_id = $1",
            hh
        )
        .await,
        MAX_LOCATIONS_PER_HOUSEHOLD
    );
}
