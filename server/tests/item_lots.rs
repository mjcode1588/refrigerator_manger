//! Phase 36 품목 묶음(로트) — `docs/03-features/06-item-lots.md` 4절 API 계약 검증.

mod common;

use chrono::Duration;
use common::TestApp;
use fridge_server::db::DbKind;
use fridge_server::db::migrate::MIGRATIONS;
use fridge_server::params;
use fridge_server::time::{today_kst, utc_now};
use rust_decimal::Decimal;
use serde_json::{Value, json};

fn day(n: i64) -> String {
    (today_kst() + Duration::days(n)).to_string()
}

fn keys(v: &Value) -> Vec<&str> {
    v.as_object().unwrap().keys().map(String::as_str).collect()
}

fn lot_ids(item: &Value) -> Vec<i64> {
    item["lots"]
        .as_array()
        .unwrap()
        .iter()
        .map(|l| l["id"].as_i64().unwrap())
        .collect()
}

fn lot_qtys(item: &Value) -> Vec<f64> {
    item["lots"]
        .as_array()
        .unwrap()
        .iter()
        .map(|l| l["quantity"].as_f64().unwrap())
        .collect()
}

/// → (token, household_id, 냉장실 location_id)
async fn setup(app: &TestApp) -> (String, i64, i64) {
    let (t, hh) = app.seed_owner_household().await;
    let flat = app
        .get(
            &format!("/api/v1/households/{hh}/locations?format=flat"),
            Some(&t),
        )
        .await
        .json();
    let loc = flat
        .as_array()
        .unwrap()
        .iter()
        .find(|l| l["name"] == "냉장실")
        .unwrap()["id"]
        .as_i64()
        .unwrap();
    (t, hh, loc)
}

async fn latest_activity(app: &TestApp, hh: i64, t: &str) -> Value {
    app.get(&format!("/api/v1/households/{hh}/activities"), Some(t))
        .await
        .json()["items"][0]
        .clone()
}

async fn count_lots(app: &TestApp, item_id: i64, status: Option<&str>) -> i64 {
    let mut tx = app.state.db.begin().await.unwrap();
    let n = match status {
        Some(s) => tx
            .scalar_i64(
                "SELECT COUNT(*) AS n FROM item_lots WHERE item_id = $1 AND status = $2",
                params![item_id, s],
            )
            .await
            .unwrap(),
        None => tx
            .scalar_i64(
                "SELECT COUNT(*) AS n FROM item_lots WHERE item_id = $1",
                params![item_id],
            )
            .await
            .unwrap(),
    };
    tx.commit().await.unwrap();
    n
}

#[tokio::test]
async fn create_with_lots_open_split_consume_fifo_and_discard() {
    let app = TestApp::new().await;
    let (t, hh, loc) = setup(&app).await;
    let t = t.as_str();
    let items = format!("/api/v1/households/{hh}/items");

    // 기한이 다른 묶음 2개로 등록 → 캐시 = 합계·최소 기한, 최상위 quantity/expiry 무시
    let r = app
        .post(
            &items,
            Some(t),
            json!({
                "location_id": loc, "name": "김", "category": "ETC", "unit": "봉",
                "expiry_type": "BEST_BEFORE", "quantity": 99, "expiry_date": day(1),
                "lots": [
                    {"quantity": 1, "expiry_date": day(21), "memo": "  마트 행사분 "},
                    {"quantity": 2, "expiry_date": day(10)}
                ]
            }),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    let gim = r.json();
    let id = gim["id"].as_i64().unwrap();
    assert_eq!(gim["quantity"], json!(3.0));
    assert_eq!(gim["initial_quantity"], json!(3.0));
    assert_eq!(gim["expiry_date"], day(10));
    assert_eq!(gim["lot_count"], 2);
    assert_eq!(lot_qtys(&gim), vec![2.0, 1.0]); // FIFO: 기한 빠른 순
    let lot = &gim["lots"][0];
    assert_eq!(
        keys(lot),
        [
            "id",
            "item_id",
            "quantity",
            "initial_quantity",
            "expiry_date",
            "d_day",
            "expiry_state",
            "opened_at",
            "memo",
            "status",
            "created_at",
            "updated_at"
        ]
    );
    assert_eq!(lot["item_id"], id);
    assert_eq!(lot["d_day"], 10);
    assert_eq!(lot["expiry_state"], "SAFE");
    assert_eq!(lot["opened_at"], Value::Null);
    assert_eq!(lot["status"], "ACTIVE");
    assert_eq!(gim["lots"][1]["memo"], "마트 행사분");
    let [lot_early, lot_late] = [lot_ids(&gim)[0], lot_ids(&gim)[1]];

    // 단일 묶음 품목(lots 미지정)은 기존처럼 묶음 1개
    let milk = app
        .post(
            &items,
            Some(t),
            json!({"location_id": loc, "name": "우유", "quantity": 2, "expiry_date": day(2)}),
        )
        .await
        .json();
    assert_eq!(milk["lot_count"], 1);
    assert_eq!(milk["lots"][0]["quantity"], json!(2.0));
    assert_eq!(milk["lots"][0]["expiry_date"], day(2));
    assert_eq!(milk["lots"][0]["expiry_state"], "EXPIRING_SOON");

    // 목록·임박·상세 모두 lots 포함
    let list = app.get(&items, Some(t)).await.json();
    let listed = list
        .as_array()
        .unwrap()
        .iter()
        .find(|i| i["id"] == id)
        .unwrap();
    assert_eq!(lot_ids(listed), vec![lot_early, lot_late]);
    assert_eq!(
        list.as_array()
            .unwrap()
            .iter()
            .find(|i| i["id"] == milk["id"])
            .unwrap()["lot_count"],
        1
    );
    let expiring = app
        .get(&format!("{items}/expiring?within_days=30"), Some(t))
        .await
        .json();
    assert!(
        expiring
            .as_array()
            .unwrap()
            .iter()
            .any(|i| i["id"] == id && i["lot_count"] == 2)
    );
    let detail = app.get(&format!("{items}/{id}"), Some(t)).await.json();
    assert_eq!(lot_ids(&detail), vec![lot_early, lot_late]);

    // 개봉(분할): 2개 묶음에서 1개 개봉, 개봉 후 기한 3일 → 새 묶음이 FIFO 맨 앞
    let r = app
        .post(
            &format!("{items}/{id}/lots/{lot_early}/open"),
            Some(t),
            json!({"quantity": 1, "expiry_date": day(3)}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let opened = r.json();
    assert_eq!(opened["lot_count"], 3);
    assert_eq!(opened["quantity"], json!(3.0));
    assert_eq!(opened["expiry_date"], day(3));
    let new_lot = opened["lots"][0].clone();
    let new_lot_id = new_lot["id"].as_i64().unwrap();
    assert_ne!(new_lot_id, lot_early);
    assert_eq!(new_lot["opened_at"], today_kst().to_string());
    assert_eq!(new_lot["expiry_date"], day(3));
    assert_eq!(new_lot["initial_quantity"], json!(1.0));
    assert_eq!(lot_ids(&opened), vec![new_lot_id, lot_early, lot_late]);
    assert_eq!(lot_qtys(&opened), vec![1.0, 1.0, 1.0]);
    let act = latest_activity(&app, hh, t).await;
    assert_eq!(act["action_type"], "LOT_OPENED");
    assert_eq!(act["detail"]["lot_id"], lot_early);
    assert_eq!(act["detail"]["new_lot_id"], new_lot_id);
    assert_eq!(act["detail"]["quantity"], json!(1.0));

    // 이미 개봉한 묶음 → 409
    let r = app
        .post_empty(&format!("{items}/{id}/lots/{new_lot_id}/open"), Some(t))
        .await;
    assert_eq!(r.status, 409);
    assert_eq!(r.error_code(), "LOT_ALREADY_OPENED");
    // 묶음 수량보다 많이 개봉 → 422
    let r = app
        .post(
            &format!("{items}/{id}/lots/{lot_late}/open"),
            Some(t),
            json!({"quantity": 5}),
        )
        .await;
    assert_eq!(r.status, 422);

    // 개봉 묶음에서 반 먹음 (묶음 기준 remaining_quantity)
    let r = app
        .post(
            &format!("{items}/{id}/lots/{new_lot_id}/consume"),
            Some(t),
            json!({"remaining_quantity": 0.5}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let b = r.json();
    assert_eq!(b["quantity"], json!(2.5));
    assert_eq!(lot_qtys(&b), vec![0.5, 1.0, 1.0]);
    let act = latest_activity(&app, hh, t).await;
    assert_eq!(act["action_type"], "CONSUMED");
    assert_eq!(act["detail"]["lot_id"], new_lot_id);
    assert_eq!(act["detail"]["consumed"], json!(0.5));
    assert_eq!(act["detail"]["remaining"], json!(2.5));
    // 묶음 기준 remaining 이 묶음 수량보다 크면 422
    let r = app
        .post(
            &format!("{items}/{id}/lots/{new_lot_id}/consume"),
            Some(t),
            json!({"remaining_quantity": 0.9}),
        )
        .await;
    assert_eq!(r.status, 422);
    assert_eq!(r.error_code(), "INVALID_REMAINING_QUANTITY");

    // 품목 단위 소비(묶음 미지정) 1개 → FIFO: 개봉분 0.5 + 다음 묶음 0.5
    let r = app
        .post(
            &format!("{items}/{id}/consume"),
            Some(t),
            json!({"amount": 1, "note": "점심"}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let b = r.json();
    assert_eq!(b["quantity"], json!(1.5));
    assert_eq!(b["status"], "ACTIVE");
    assert_eq!(b["memo"], "점심");
    assert_eq!(lot_ids(&b), vec![lot_early, lot_late]);
    assert_eq!(lot_qtys(&b), vec![0.5, 1.0]);
    assert_eq!(b["expiry_date"], day(10));
    let act = latest_activity(&app, hh, t).await;
    assert_eq!(
        act["detail"],
        json!({"name": "김", "consumed": 1.0, "remaining": 1.5, "unit": "봉", "note": "점심",
        "lots": [
            {"lot_id": new_lot_id, "consumed": 0.5, "remaining": 0.0},
            {"lot_id": lot_early, "consumed": 0.5, "remaining": 0.5}
        ]})
    );
    // 다 먹은 묶음 → 409 LOT_NOT_ACTIVE
    let r = app
        .post_empty(&format!("{items}/{id}/lots/{new_lot_id}/consume"), Some(t))
        .await;
    assert_eq!(r.status, 409);
    assert_eq!(r.error_code(), "LOT_NOT_ACTIVE");
    // 합계보다 큰 remaining → 422
    let r = app
        .post(
            &format!("{items}/{id}/consume"),
            Some(t),
            json!({"remaining_quantity": 2}),
        )
        .await;
    assert_eq!(r.status, 422);
    assert_eq!(r.error_code(), "INVALID_REMAINING_QUANTITY");

    // 품목 소비 lot_id 지정 = 묶음 소비
    let r = app
        .post(
            &format!("{items}/{id}/consume"),
            Some(t),
            json!({"lot_id": lot_late, "amount": 0.25}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    assert_eq!(lot_qtys(&r.json()), vec![0.5, 0.75]);

    // 묶음 폐기 → 남은 묶음 1개, 마지막 묶음 폐기 → 품목 DISCARDED
    let r = app
        .post_empty(&format!("{items}/{id}/lots/{lot_early}/discard"), Some(t))
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let b = r.json();
    assert_eq!(b["status"], "ACTIVE");
    assert_eq!(b["quantity"], json!(0.75));
    assert_eq!(b["expiry_date"], day(21));
    assert_eq!(
        latest_activity(&app, hh, t).await["action_type"],
        "LOT_DISCARDED"
    );
    let r = app
        .post_empty(&format!("{items}/{id}/lots/{lot_late}/discard"), Some(t))
        .await;
    let b = r.json();
    assert_eq!(b["status"], "DISCARDED");
    assert_eq!(b["lots"], json!([]));
    assert_eq!(b["lot_count"], 0);
    let r = app
        .post_empty(&format!("{items}/{id}/lots/{lot_late}/discard"), Some(t))
        .await;
    assert_eq!(r.status, 409);
    assert_eq!(r.error_code(), "LOT_NOT_ACTIVE");

    // 다 쓴 품목에 묶음 추가 → ACTIVE 복귀
    let r = app
        .post(
            &format!("{items}/{id}/lots"),
            Some(t),
            json!({"quantity": 4, "expiry_date": day(30)}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    let b = r.json();
    assert_eq!(b["status"], "ACTIVE");
    assert_eq!(b["quantity"], json!(4.0));
    assert_eq!(b["initial_quantity"], json!(4.0));
    assert_eq!(b["expiry_date"], day(30));
    assert_eq!(b["lot_count"], 1);
    assert_eq!(
        latest_activity(&app, hh, t).await["action_type"],
        "LOT_ADDED"
    );

    // 품목 소비 전량(본문 없음) → 묶음·품목 CONSUMED
    let b = app
        .post_empty(&format!("{items}/{id}/consume"), Some(t))
        .await
        .json();
    assert_eq!(b["status"], "CONSUMED");
    assert_eq!(b["quantity"], json!(0.0));
    assert_eq!(b["lot_count"], 0);
    assert_eq!(count_lots(&app, id, Some("ACTIVE")).await, 0);

    // 품목 폐기: ACTIVE 묶음 전부 DISCARDED, 수량은 그대로(기존 동작)
    let mid = milk["id"].as_i64().unwrap();
    let b = app
        .post_empty(&format!("{items}/{mid}/discard"), Some(t))
        .await
        .json();
    assert_eq!(b["status"], "DISCARDED");
    assert_eq!(b["quantity"], json!(2.0));
    assert_eq!(b["lots"], json!([]));
    assert_eq!(count_lots(&app, mid, Some("DISCARDED")).await, 1);

    // 삭제 → 묶음 CASCADE
    assert!(count_lots(&app, id, None).await > 0);
    let r = app.delete(&format!("{items}/{id}"), Some(t)).await;
    assert_eq!(r.status, 200);
    assert_eq!(count_lots(&app, id, None).await, 0);
}

#[tokio::test]
async fn patch_compat_rules_and_lot_update() {
    let app = TestApp::new().await;
    let (t, hh, loc) = setup(&app).await;
    let t = t.as_str();
    let items = format!("/api/v1/households/{hh}/items");
    let gim = app
        .post(
            &items,
            Some(t),
            json!({
                "location_id": loc, "name": "김", "unit": "봉", "expiry_type": "BEST_BEFORE",
                "lots": [{"quantity": 2, "expiry_date": day(10)}, {"quantity": 1, "expiry_date": day(20)}]
            }),
        )
        .await
        .json();
    let id = gim["id"].as_i64().unwrap();
    let [a, b] = [lot_ids(&gim)[0], lot_ids(&gim)[1]];

    // 묶음 여러 개 + 기한 변경 → 409, 함께 온 다른 필드도 바뀌지 않음
    let r = app
        .patch(
            &format!("{items}/{id}"),
            Some(t),
            json!({"name": "바뀌면 안 됨", "quantity": 1, "expiry_date": day(5)}),
        )
        .await;
    assert_eq!(r.status, 409);
    assert_eq!(r.error_code(), "ITEM_HAS_MULTIPLE_LOTS");
    let r = app
        .patch(
            &format!("{items}/{id}"),
            Some(t),
            json!({"clear_expiry_date": true}),
        )
        .await;
    assert_eq!(r.status, 409);
    let cur = app.get(&format!("{items}/{id}"), Some(t)).await.json();
    assert_eq!(cur["name"], "김");
    assert_eq!(cur["quantity"], json!(3.0));

    // 같은 기한을 그대로 보내면(구버전 앱 전체 필드 전송) 변경이 아니므로 허용
    // 수량 증가 → 가장 최근에 만든 묶음(b)에 더함
    let r = app
        .patch(
            &format!("{items}/{id}"),
            Some(t),
            json!({"name": "조미김", "quantity": 4, "expiry_date": day(10)}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let v = r.json();
    assert_eq!(v["name"], "조미김");
    assert_eq!(v["quantity"], json!(4.0));
    assert_eq!(v["initial_quantity"], json!(4.0));
    assert_eq!(lot_ids(&v), vec![a, b]);
    assert_eq!(lot_qtys(&v), vec![2.0, 2.0]);

    // 수량 감소 → FIFO 차감 (a 2개 전부 + b 0.5)
    let v = app
        .patch(&format!("{items}/{id}"), Some(t), json!({"quantity": 1.5}))
        .await
        .json();
    assert_eq!(v["quantity"], json!(1.5));
    assert_eq!(lot_ids(&v), vec![b]);
    assert_eq!(lot_qtys(&v), vec![1.5]);
    assert_eq!(v["expiry_date"], day(20));
    assert_eq!(v["status"], "ACTIVE");

    // 묶음 1개 → 품목 PATCH 기한·수량이 그 묶음에 반영 (기존과 같은 결과)
    let v = app
        .patch(
            &format!("{items}/{id}"),
            Some(t),
            json!({"quantity": 3, "expiry_date": day(7)}),
        )
        .await
        .json();
    assert_eq!(v["quantity"], json!(3.0));
    assert_eq!(v["expiry_date"], day(7));
    assert_eq!(v["lots"][0]["quantity"], json!(3.0));
    assert_eq!(v["lots"][0]["expiry_date"], day(7));
    let v = app
        .patch(
            &format!("{items}/{id}"),
            Some(t),
            json!({"clear_expiry_date": true}),
        )
        .await
        .json();
    assert_eq!(v["expiry_date"], Value::Null);
    assert_eq!(v["lots"][0]["expiry_date"], Value::Null);

    // 묶음 추가 후 묶음 PATCH
    let v = app
        .post(
            &format!("{items}/{id}/lots"),
            Some(t),
            json!({"quantity": 1, "expiry_date": day(4), "memo": "새로 산 것"}),
        )
        .await
        .json();
    assert_eq!(v["lot_count"], 2);
    assert_eq!(v["quantity"], json!(4.0));
    assert_eq!(v["expiry_date"], day(4));
    let c = lot_ids(&v)[0];
    let r = app
        .patch(
            &format!("{items}/{id}/lots/{c}"),
            Some(t),
            json!({"quantity": 2, "expiry_date": day(15), "opened_at": today_kst().to_string(), "clear_memo": true}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let v = r.json();
    assert_eq!(v["quantity"], json!(5.0));
    assert_eq!(v["expiry_date"], day(15));
    let edited = v["lots"]
        .as_array()
        .unwrap()
        .iter()
        .find(|l| l["id"] == c)
        .unwrap();
    assert_eq!(edited["memo"], Value::Null);
    assert_eq!(edited["opened_at"], today_kst().to_string());
    assert_eq!(edited["initial_quantity"], json!(2.0));
    let act = latest_activity(&app, hh, t).await;
    assert_eq!(act["action_type"], "LOT_UPDATED");
    assert_eq!(act["detail"]["before"]["quantity"], json!(1.0));
    assert_eq!(act["detail"]["after"]["quantity"], json!(2.0));
    assert_eq!(act["detail"]["after"]["memo"], Value::Null);
    assert_eq!(act["detail"]["before"]["memo"], "새로 산 것");

    // clear_opened_at / clear_expiry_date
    let v = app
        .patch(
            &format!("{items}/{id}/lots/{c}"),
            Some(t),
            json!({"clear_opened_at": true, "clear_expiry_date": true}),
        )
        .await
        .json();
    let edited = v["lots"]
        .as_array()
        .unwrap()
        .iter()
        .find(|l| l["id"] == c)
        .unwrap();
    assert_eq!(edited["opened_at"], Value::Null);
    assert_eq!(edited["expiry_date"], Value::Null);
    assert_eq!(v["expiry_date"], Value::Null);

    // 묶음 PATCH 검증
    let r = app
        .patch(
            &format!("{items}/{id}/lots/{c}"),
            Some(t),
            json!({"quantity": 0}),
        )
        .await;
    assert_eq!(r.status, 422);
    let r = app
        .patch(
            &format!("{items}/{id}/lots/{c}"),
            Some(t),
            json!({"opened_at": day(1)}),
        )
        .await;
    assert_eq!(r.status, 422);
    let r = app
        .patch(
            &format!("{items}/{id}/lots/{a}"),
            Some(t),
            json!({"memo": "x"}),
        )
        .await;
    assert_eq!(r.status, 409);
    assert_eq!(r.error_code(), "LOT_NOT_ACTIVE");
}

#[tokio::test]
async fn patch_expiry_type_none_clears_all_lot_expiry() {
    let app = TestApp::new().await;
    let (t, hh, loc) = setup(&app).await;
    let t = t.as_str();
    let items = format!("/api/v1/households/{hh}/items");

    // 묶음 여러 개: NONE 으로 바꾸면 409 없이 모든 ACTIVE 묶음 기한·품목 캐시가 비워짐
    // (함께 온 expiry_date 는 무시, 다른 필드는 반영)
    let multi = app
        .post(
            &items,
            Some(t),
            json!({"location_id": loc, "name": "김", "expiry_type": "BEST_BEFORE",
                   "lots": [{"quantity": 2, "expiry_date": day(10)}, {"quantity": 1, "expiry_date": day(20)}]}),
        )
        .await
        .json();
    let id = multi["id"].as_i64().unwrap();
    let r = app
        .patch(
            &format!("{items}/{id}"),
            Some(t),
            json!({"expiry_type": "NONE", "expiry_date": day(5), "name": "김(무기한)"}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let v = r.json();
    assert_eq!(v["expiry_type"], "NONE");
    assert_eq!(v["name"], "김(무기한)");
    assert_eq!(v["expiry_date"], Value::Null);
    assert_eq!(v["d_day"], Value::Null);
    assert_eq!(v["quantity"], json!(3.0));
    assert_eq!(v["lot_count"], 2);
    for lot in v["lots"].as_array().unwrap() {
        assert_eq!(lot["expiry_date"], Value::Null);
        assert_eq!(lot["expiry_state"], "NONE");
    }
    let mut tx = app.state.db.begin().await.unwrap();
    let with_expiry = tx
        .scalar_i64(
            "SELECT COUNT(*) AS n FROM item_lots WHERE item_id = $1 AND status = 'ACTIVE' AND expiry_date IS NOT NULL",
            params![id],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    assert_eq!(with_expiry, 0);

    // 묶음 1개도 같음
    let single = app
        .post(
            &items,
            Some(t),
            json!({"location_id": loc, "name": "우유", "quantity": 1, "expiry_date": day(3)}),
        )
        .await
        .json();
    let sid = single["id"].as_i64().unwrap();
    let v = app
        .patch(
            &format!("{items}/{sid}"),
            Some(t),
            json!({"expiry_type": "NONE"}),
        )
        .await
        .json();
    assert_eq!(v["expiry_date"], Value::Null);
    assert_eq!(v["lots"][0]["expiry_date"], Value::Null);
    let listed = app
        .get(&format!("{items}/expiring?within_days=30"), Some(t))
        .await
        .json();
    assert!(
        !listed
            .as_array()
            .unwrap()
            .iter()
            .any(|i| i["id"] == id || i["id"] == sid)
    );
}

#[tokio::test]
async fn validation_and_ownership() {
    let app = TestApp::new().await;
    let (t, hh, loc) = setup(&app).await;
    let t = t.as_str();
    let items = format!("/api/v1/households/{hh}/items");
    let base = json!({"location_id": loc, "name": "김", "expiry_type": "BEST_BEFORE"});
    let with = |lots: Value| {
        let mut b = base.clone();
        b["lots"] = lots;
        b
    };

    for (lots, loc_path) in [
        (json!([]), json!(["body", "lots"])),
        (
            json!([{"quantity": 0}]),
            json!(["body", "lots", 0, "quantity"]),
        ),
        (
            json!([{"quantity": 1}, {"expiry_date": day(1)}]),
            json!(["body", "lots", 1, "quantity"]),
        ),
        (
            json!([{"quantity": 1, "opened_at": day(1)}]),
            json!(["body", "lots", 0, "opened_at"]),
        ),
        (
            json!([{"quantity": 1, "memo": "가".repeat(201)}]),
            json!(["body", "lots", 0, "memo"]),
        ),
    ] {
        let r = app.post(&items, Some(t), with(lots.clone())).await;
        assert_eq!(r.status, 422, "{lots} → {}", r.text());
        assert_eq!(r.json()["error"]["detail"][0]["loc"], loc_path, "{lots}");
    }
    let too_many: Vec<Value> = (0..21).map(|_| json!({"quantity": 1})).collect();
    let r = app.post(&items, Some(t), with(json!(too_many))).await;
    assert_eq!(r.status, 422);
    let twenty: Vec<Value> = (0..20).map(|_| json!({"quantity": 1})).collect();
    let r = app.post(&items, Some(t), with(json!(twenty))).await;
    assert_eq!(r.status, 201, "{}", r.text());
    assert_eq!(r.json()["lot_count"], 20);
    assert_eq!(r.json()["quantity"], json!(20.0));

    // expiry_type NONE 인데 묶음 기한 → 422
    let r = app
        .post(
            &items,
            Some(t),
            json!({"location_id": loc, "name": "소금", "expiry_type": "NONE",
                   "lots": [{"quantity": 1, "expiry_date": day(3)}]}),
        )
        .await;
    assert_eq!(r.status, 422);
    let salt = app
        .post(
            &items,
            Some(t),
            json!({"location_id": loc, "name": "소금", "expiry_type": "NONE",
                   "lots": [{"quantity": 1, "opened_at": today_kst().to_string()}, {"quantity": 2}]}),
        )
        .await;
    assert_eq!(salt.status, 201, "{}", salt.text());
    let salt = salt.json();
    let sid = salt["id"].as_i64().unwrap();
    assert_eq!(salt["expiry_date"], Value::Null);
    assert_eq!(salt["lots"][0]["opened_at"], today_kst().to_string());
    let unopened = salt["lots"][1]["id"].as_i64().unwrap();
    // NONE 품목 묶음 추가에 기한 → 422, 개봉 시 기한은 무시
    let r = app
        .post(
            &format!("{items}/{sid}/lots"),
            Some(t),
            json!({"quantity": 1, "expiry_date": day(3)}),
        )
        .await;
    assert_eq!(r.status, 422);
    let r = app
        .post(
            &format!("{items}/{sid}/lots/{unopened}/open"),
            Some(t),
            json!({"expiry_date": day(3)}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let v = r.json();
    assert_eq!(v["expiry_date"], Value::Null);
    // 기본 개봉 수량 = min(1, 묶음 수량) → 2개 묶음이 1+1 로 분할
    assert_eq!(v["lot_count"], 3);
    // 전량 개봉: 묶음 그대로 개봉 상태로 (분할 없음)
    let one_left = v["lots"]
        .as_array()
        .unwrap()
        .iter()
        .find(|l| l["opened_at"].is_null())
        .unwrap()["id"]
        .as_i64()
        .unwrap();
    assert_eq!(one_left, unopened);
    let v = app
        .post_empty(&format!("{items}/{sid}/lots/{one_left}/open"), Some(t))
        .await
        .json();
    assert_eq!(v["lot_count"], 3);
    assert!(
        v["lots"]
            .as_array()
            .unwrap()
            .iter()
            .all(|l| !l["opened_at"].is_null())
    );

    // 다른 품목의 묶음 / 없는 묶음 → 404 LOT_NOT_FOUND
    let other = app
        .post(
            &items,
            Some(t),
            json!({"location_id": loc, "name": "다른 품목"}),
        )
        .await
        .json();
    let other_lot = other["lots"][0]["id"].as_i64().unwrap();
    for path in [
        format!("{items}/{sid}/lots/{other_lot}/consume"),
        format!("{items}/{sid}/lots/999999/discard"),
    ] {
        let r = app.post_empty(&path, Some(t)).await;
        assert_eq!(r.status, 404, "{path}");
        assert_eq!(r.error_code(), "LOT_NOT_FOUND");
    }
    let r = app
        .post(
            &format!("{items}/{sid}/consume"),
            Some(t),
            json!({"lot_id": other_lot}),
        )
        .await;
    assert_eq!(r.status, 404);
    assert_eq!(r.error_code(), "LOT_NOT_FOUND");

    // 다른 가구: 내 가구 경로로 남의 품목 → 404 ITEM_NOT_FOUND, 남의 가구 경로 → 403
    let (uid2, t2) = app.seed_user("남", None).await;
    let hh2 = app.seed_household(uid2, "남의 집").await;
    let r = app
        .post(
            &format!("/api/v1/households/{hh2}/items/{sid}/lots"),
            Some(&t2),
            json!({"quantity": 1}),
        )
        .await;
    assert_eq!(r.status, 404);
    assert_eq!(r.error_code(), "ITEM_NOT_FOUND");
    let r = app
        .post(
            &format!("{items}/{sid}/lots"),
            Some(&t2),
            json!({"quantity": 1}),
        )
        .await;
    assert_eq!(r.status, 403);
    let r = app
        .post(&format!("{items}/{sid}/lots"), None, json!({"quantity": 1}))
        .await;
    assert_eq!(r.status, 401);
}

#[tokio::test]
async fn backfill_sql_and_self_heal_for_items_without_lots() {
    let app = TestApp::new().await;
    let (t, hh, loc) = setup(&app).await;
    let t = t.as_str();
    let uid: i64 = {
        let mut tx = app.state.db.begin().await.unwrap();
        let id = tx
            .scalar_i64(
                "SELECT user_id AS n FROM household_members WHERE household_id = $1",
                params![hh],
            )
            .await
            .unwrap();
        tx.commit().await.unwrap();
        id
    };
    // 마이그레이션 이전(또는 묶음을 모르는 서버)이 만든 품목: 묶음 없이 items 만 존재
    let exp = today_kst() + Duration::days(5);
    let raw_item = |name: &'static str, qty: i64, status: &'static str| {
        let app = &app;
        async move {
            let now = utc_now();
            let mut tx = app.state.db.begin().await.unwrap();
            let id = tx
                .insert_returning_id(
                    "INSERT INTO items (household_id, location_id, name, category, quantity, initial_quantity, unit, \
                     expiry_date, expiry_type, status, memo, created_by, updated_by, created_at, updated_at) \
                     VALUES ($1, $2, $3, 'ETC', $4, $5, '개', $6, 'USE_BY', $7, NULL, $8, $8, $9, $9) RETURNING id",
                    params![hh, loc, name, Decimal::from(qty), Decimal::from(qty + 1), exp, status, uid, now],
                )
                .await
                .unwrap();
            tx.commit().await.unwrap();
            id
        }
    };
    let active = raw_item("백필 대상", 3, "ACTIVE").await;
    let consumed = raw_item("다 먹음", 0, "CONSUMED").await;
    let heal = raw_item("자가 복구", 2, "ACTIVE").await;

    // 0012 백필 INSERT 문을 현재 DB 방언으로 실행 (자가 복구 대상은 제외하려고 먼저 지움)
    let sql = MIGRATIONS
        .iter()
        .find(|m| m.revision == "0012_add_item_lots")
        .map(|m| match app.state.db.kind() {
            DbKind::Postgres => m.postgres,
            DbKind::Sqlite => m.sqlite,
        })
        .unwrap();
    let body: String = sql
        .lines()
        .filter(|l| !l.trim_start().starts_with("--"))
        .collect::<Vec<_>>()
        .join("\n");
    let backfill = body
        .split(';')
        .map(str::trim)
        .find(|s| s.starts_with("INSERT INTO item_lots"))
        .unwrap()
        .replace(
            "FROM items ORDER BY id",
            "FROM items WHERE id IN ($1, $2) ORDER BY id",
        );
    let mut tx = app.state.db.begin().await.unwrap();
    tx.execute(&backfill, params![active, consumed])
        .await
        .unwrap();
    let rows = tx
        .fetch_all(
            "SELECT item_id, quantity, initial_quantity, expiry_date, opened_at, status, created_by \
             FROM item_lots WHERE item_id IN ($1, $2) ORDER BY item_id",
            params![active, consumed],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    assert_eq!(rows.len(), 2);
    let r0 = &rows[0];
    assert_eq!(r0.get::<i64>("item_id").unwrap(), active);
    assert_eq!(r0.get::<Decimal>("quantity").unwrap(), Decimal::from(3));
    assert_eq!(
        r0.get::<Decimal>("initial_quantity").unwrap(),
        Decimal::from(4)
    );
    assert_eq!(
        r0.get::<Option<chrono::NaiveDate>>("expiry_date").unwrap(),
        Some(exp)
    );
    assert_eq!(
        r0.get::<Option<chrono::NaiveDate>>("opened_at").unwrap(),
        None
    );
    assert_eq!(r0.get::<String>("status").unwrap(), "ACTIVE");
    assert_eq!(r0.get::<i64>("created_by").unwrap(), uid);
    assert_eq!(rows[1].get::<String>("status").unwrap(), "CONSUMED");

    let items = format!("/api/v1/households/{hh}/items");
    let v = app.get(&format!("{items}/{active}"), Some(t)).await.json();
    assert_eq!(v["lot_count"], 1);
    assert_eq!(v["lots"][0]["quantity"], json!(3.0));
    let v = app
        .get(&format!("{items}/{consumed}"), Some(t))
        .await
        .json();
    assert_eq!(v["lot_count"], 0);

    // 묶음 없는 ACTIVE 품목: 조회는 빈 lots, 변경 시 품목 캐시로 묶음 1개를 만들어 처리
    let v = app.get(&format!("{items}/{heal}"), Some(t)).await.json();
    assert_eq!(v["lot_count"], 0);
    let v = app
        .post(
            &format!("{items}/{heal}/consume"),
            Some(t),
            json!({"amount": 0.5}),
        )
        .await
        .json();
    assert_eq!(v["quantity"], json!(1.5));
    assert_eq!(v["lot_count"], 1);
    assert_eq!(v["lots"][0]["quantity"], json!(1.5));
    assert_eq!(v["lots"][0]["expiry_date"], exp.to_string());
}

#[tokio::test]
async fn shopping_move_to_inventory_creates_one_lot_per_item() {
    let app = TestApp::new().await;
    let (t, hh, loc) = setup(&app).await;
    let t = t.as_str();
    let s = app
        .post(
            &format!("/api/v1/households/{hh}/shopping-items"),
            Some(t),
            json!({"name": "계란", "quantity": 10, "unit": "개"}),
        )
        .await
        .json();
    let r = app
        .post(
            &format!("/api/v1/households/{hh}/shopping-items/move-to-inventory"),
            Some(t),
            json!({"items": [{"shopping_item_id": s["id"], "location_id": loc,
                              "expiry_date": day(14), "expiry_type": "USE_BY"}]}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    let id = r.json()["created_item_ids"][0].as_i64().unwrap();
    let v = app
        .get(&format!("/api/v1/households/{hh}/items/{id}"), Some(t))
        .await
        .json();
    assert_eq!(v["lot_count"], 1);
    assert_eq!(v["lots"][0]["quantity"], json!(10.0));
    assert_eq!(v["lots"][0]["expiry_date"], day(14));
}
