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
    // Phase 78: 품목이 이미 폐기됐으므로 품목 상태로 먼저 거절
    assert_eq!(r.error_code(), "ITEM_NOT_ACTIVE");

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
        assert_eq!(r.json()["detail"][0]["loc"], loc_path, "{lots}");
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

// ---------------------------------------------------------------------------
// Phase 38: 장보기 → 재고 이동 시 기존 품목의 묶음으로 합치기 (4.12)

/// 장보기 항목 추가 + 구매 완료 → 장보기 id
async fn buy(app: &TestApp, hh: i64, t: &str, name: &str, qty: i64, unit: &str) -> i64 {
    let body = json!({"name": name, "quantity": qty, "unit": unit});
    buy_with(app, hh, t, body).await
}

async fn buy_with(app: &TestApp, hh: i64, t: &str, body: Value) -> i64 {
    let base = format!("/api/v1/households/{hh}/shopping-items");
    let r = app.post(&base, Some(t), body).await;
    assert_eq!(r.status, 201, "{}", r.text());
    let id = r.json()["id"].as_i64().unwrap();
    let body = json!({"is_purchased": true});
    let r = app.patch(&format!("{base}/{id}"), Some(t), body).await;
    assert_eq!(r.status, 200, "{}", r.text());
    id
}

async fn create_item(app: &TestApp, hh: i64, t: &str, body: Value) -> Value {
    let r = app
        .post(&format!("/api/v1/households/{hh}/items"), Some(t), body)
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    r.json()
}

async fn get_item(app: &TestApp, hh: i64, t: &str, id: i64) -> Value {
    app.get(&format!("/api/v1/households/{hh}/items/{id}"), Some(t))
        .await
        .json()
}

async fn shopping_count(app: &TestApp, hh: i64, t: &str) -> usize {
    app.get(&format!("/api/v1/households/{hh}/shopping-items"), Some(t))
        .await
        .json()
        .as_array()
        .unwrap()
        .len()
}

/// (action_type, entity_id, detail) — 오래된 순
async fn activities(app: &TestApp, hh: i64) -> Vec<(String, i64, Value)> {
    let mut tx = app.state.db.begin().await.unwrap();
    let rows = tx
        .fetch_all(
            "SELECT action_type, entity_id, detail_json FROM activity_logs \
             WHERE household_id = $1 AND entity_type = 'ITEM' ORDER BY id",
            params![hh],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    rows.iter()
        .map(|r| {
            let detail: Option<String> = r.get("detail_json").unwrap();
            (
                r.get::<String>("action_type").unwrap(),
                r.get::<i64>("entity_id").unwrap(),
                detail
                    .map(|d| serde_json::from_str(&d).unwrap())
                    .unwrap_or(Value::Null),
            )
        })
        .collect()
}

fn move_url(hh: i64) -> String {
    format!("/api/v1/households/{hh}/shopping-items/move-to-inventory")
}

#[tokio::test]
async fn move_to_inventory_merges_into_existing_item() {
    let app = TestApp::new().await;
    let (t, hh, loc) = setup(&app).await;
    let t = t.as_str();
    let locations = format!("/api/v1/households/{hh}/locations");
    let body = json!({"name": "팬트리"});
    let r = app.post(&locations, Some(t), body).await;
    assert_eq!(r.status, 201, "{}", r.text());
    let other_loc = r.json()["id"].as_i64().unwrap();

    let gim = create_item(
        &app,
        hh,
        t,
        json!({"location_id": loc, "name": "김", "category": "ETC", "unit": "봉",
               "expiry_type": "BEST_BEFORE", "quantity": 2, "expiry_date": day(10)}),
    )
    .await;
    let gim_id = gim["id"].as_i64().unwrap();
    let before_acts = activities(&app, hh).await.len();

    let body = json!({"name": "김", "quantity": 3, "unit": "봉", "memo": "  행사분 "});
    let s1 = buy_with(&app, hh, t, body).await;
    let s2 = buy(&app, hh, t, "우유", 1, "팩").await;
    let s3 = buy(&app, hh, t, "김", 1, "봉").await;

    // 새 품목 + 같은 품목에 두 번 합치기를 한 요청에 섞는다.
    // location_id(다른 장소)·expiry_type 은 합칠 때 무시된다.
    let r = app
        .post(
            &move_url(hh),
            Some(t),
            json!({"items": [
                {"shopping_item_id": s1, "location_id": other_loc, "expiry_date": day(5),
                 "expiry_type": "USE_BY", "merge_into_item_id": gim_id},
                {"shopping_item_id": s2, "location_id": loc, "expiry_date": day(7),
                 "expiry_type": "USE_BY", "merge_into_item_id": null},
                {"shopping_item_id": s3, "location_id": loc, "merge_into_item_id": gim_id}
            ]}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    let data = r.json();
    let expected = ["moved_count", "created_item_ids", "merged_item_ids"];
    assert_eq!(keys(&data), expected);
    assert_eq!(data["moved_count"], 3);
    assert_eq!(data["merged_item_ids"], json!([gim_id]));
    let created = data["created_item_ids"].as_array().unwrap();
    assert_eq!(created.len(), 1);
    let milk_id = created[0].as_i64().unwrap();
    assert_eq!(shopping_count(&app, hh, t).await, 0);

    // 합계 2+3+1, 가장 빠른 기한, 묶음 3개, 장소·기한 종류 유지
    let v = get_item(&app, hh, t, gim_id).await;
    assert_eq!(v["status"], "ACTIVE");
    assert_eq!(v["quantity"], json!(6.0));
    assert_eq!(v["initial_quantity"], json!(6.0));
    assert_eq!(v["expiry_date"], day(5));
    assert_eq!(v["expiry_type"], "BEST_BEFORE");
    assert_eq!(v["location_id"], loc);
    assert_eq!(v["lot_count"], 3);
    assert_eq!(lot_qtys(&v), vec![3.0, 2.0, 1.0]); // FIFO: 5일, 10일, 기한 없음
    assert_eq!(v["lots"][0]["memo"], "행사분");
    assert_eq!(v["lots"][2]["expiry_date"], Value::Null);
    assert_eq!(v["lots"][2]["memo"], Value::Null);

    let milk = get_item(&app, hh, t, milk_id).await;
    assert_eq!(milk["name"], "우유");
    assert_eq!(milk["lot_count"], 1);

    // 이력: 합친 항목마다 LOT_ADDED(source SHOPPING) + 새 품목 요약 CREATED 1건
    let acts = activities(&app, hh).await;
    let new_acts = &acts[before_acts..];
    let lot_added: Vec<_> = new_acts.iter().filter(|a| a.0 == "LOT_ADDED").collect();
    assert_eq!(lot_added.len(), 2);
    for (a, sid) in lot_added.iter().zip([s1, s3]) {
        assert_eq!(a.1, gim_id);
        assert_eq!(a.2["source"], "SHOPPING");
        assert_eq!(a.2["shopping_item_id"], sid);
        assert_eq!(a.2["reactivated"], false);
        assert_eq!(a.2["unit"], "봉");
    }
    assert_eq!(lot_added[0].2["quantity"], json!(3.0));
    let created_acts: Vec<_> = new_acts.iter().filter(|a| a.0 == "CREATED").collect();
    assert_eq!(created_acts.len(), 1);
    assert_eq!(created_acts[0].1, milk_id);
    assert_eq!(created_acts[0].2["moved_count"], 1);
    assert_eq!(created_acts[0].2["name"], "우유");

    // 합치기만 있는 요청 → 요약 이력 없음
    let s4 = buy(&app, hh, t, "김", 1, "봉").await;
    let n = activities(&app, hh).await.len();
    let r = app
        .post(
            &move_url(hh),
            Some(t),
            json!({"items": [{"shopping_item_id": s4, "location_id": loc,
                              "expiry_date": day(30), "merge_into_item_id": gim_id}]}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    assert_eq!(r.json()["created_item_ids"], json!([]));
    assert_eq!(r.json()["merged_item_ids"], json!([gim_id]));
    assert_eq!(r.json()["moved_count"], 1);
    let acts = activities(&app, hh).await;
    assert_eq!(acts.len(), n + 1);
    assert_eq!(acts[n].0, "LOT_ADDED");
    assert_eq!(get_item(&app, hh, t, gim_id).await["lot_count"], 4);
}

#[tokio::test]
async fn move_to_inventory_merge_reactivates_consumed_item() {
    let app = TestApp::new().await;
    let (t, hh, loc) = setup(&app).await;
    let t = t.as_str();
    let item = create_item(
        &app,
        hh,
        t,
        json!({"location_id": loc, "name": "두부", "unit": "모",
               "expiry_type": "USE_BY", "quantity": 1, "expiry_date": day(3)}),
    )
    .await;
    let id = item["id"].as_i64().unwrap();
    let consume = format!("/api/v1/households/{hh}/items/{id}/consume");
    let r = app.post_empty(&consume, Some(t)).await;
    assert_eq!(r.status, 200, "{}", r.text());
    assert_eq!(r.json()["status"], "CONSUMED");

    let s = buy(&app, hh, t, "두부", 2, "모").await;
    let r = app
        .post(
            &move_url(hh),
            Some(t),
            json!({"items": [{"shopping_item_id": s, "location_id": loc,
                              "expiry_date": day(4), "merge_into_item_id": id}]}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    assert_eq!(r.json()["merged_item_ids"], json!([id]));

    let v = get_item(&app, hh, t, id).await;
    assert_eq!(v["status"], "ACTIVE");
    assert_eq!(v["quantity"], json!(2.0));
    assert_eq!(v["initial_quantity"], json!(2.0));
    assert_eq!(v["expiry_date"], day(4));
    assert_eq!(v["lot_count"], 1);
    let acts = activities(&app, hh).await;
    let last = acts.last().unwrap();
    assert_eq!(last.0, "LOT_ADDED");
    assert_eq!(last.2["reactivated"], true);
    assert_eq!(last.2["source"], "SHOPPING");
}

#[tokio::test]
async fn move_to_inventory_merge_errors_roll_back() {
    let app = TestApp::new().await;
    let (t, hh, loc) = setup(&app).await;
    let t = t.as_str();
    let gim = create_item(
        &app,
        hh,
        t,
        json!({"location_id": loc, "name": "김", "unit": "봉",
               "expiry_type": "BEST_BEFORE", "quantity": 2, "expiry_date": day(10)}),
    )
    .await;
    let gim_id = gim["id"].as_i64().unwrap();
    let salt = create_item(
        &app,
        hh,
        t,
        json!({"location_id": loc, "name": "소금", "unit": "봉", "expiry_type": "NONE"}),
    )
    .await;
    let salt_id = salt["id"].as_i64().unwrap();

    let ok = buy(&app, hh, t, "김", 1, "봉").await;
    let wrong_unit = buy(&app, hh, t, "김", 1, "개").await;

    // 1) 단위 불일치 409 → 앞선 합치기·새 품목까지 전부 롤백
    let r = app
        .post(
            &move_url(hh),
            Some(t),
            json!({"items": [
                {"shopping_item_id": ok, "location_id": loc, "merge_into_item_id": gim_id},
                {"shopping_item_id": wrong_unit, "location_id": loc, "merge_into_item_id": gim_id}
            ]}),
        )
        .await;
    assert_eq!(r.status, 409, "{}", r.text());
    assert_eq!(r.error_code(), "MERGE_UNIT_MISMATCH");
    assert_eq!(shopping_count(&app, hh, t).await, 2);
    let v = get_item(&app, hh, t, gim_id).await;
    assert_eq!(v["lot_count"], 1);
    assert_eq!(v["quantity"], json!(2.0));
    assert_eq!(count_lots(&app, gim_id, None).await, 1);

    // 2) 기한 없는 품목에 기한 → 422 (FastAPI 형식 detail, loc 에 요청 위치)
    let s_salt = buy(&app, hh, t, "소금", 1, "봉").await;
    let r = app
        .post(
            &move_url(hh),
            Some(t),
            json!({"items": [
                {"shopping_item_id": ok, "location_id": loc, "merge_into_item_id": gim_id},
                {"shopping_item_id": s_salt, "location_id": loc, "expiry_date": day(100),
                 "merge_into_item_id": salt_id}
            ]}),
        )
        .await;
    assert_eq!(r.status, 422, "{}", r.text());
    let body = r.json();
    assert_eq!(keys(&body), ["detail"]);
    let loc_path = json!(["body", "items", 1, "expiry_date"]);
    assert_eq!(body["detail"][0]["loc"], loc_path);
    assert_eq!(shopping_count(&app, hh, t).await, 3);
    assert_eq!(get_item(&app, hh, t, gim_id).await["lot_count"], 1);

    // 3) 다른 가구 품목 / 없는 품목 → 404 ITEM_NOT_FOUND
    let (other_uid, other_t) = app.seed_user("남", None).await;
    let other_hh = app.seed_household(other_uid, "남의집").await;
    let flat = format!("/api/v1/households/{other_hh}/locations?format=flat");
    let flat_list = app.get(&flat, Some(&other_t)).await.json();
    let other_loc = flat_list[0]["id"].as_i64().unwrap();
    let foreign = create_item(
        &app,
        other_hh,
        &other_t,
        json!({"location_id": other_loc, "name": "김", "unit": "봉"}),
    )
    .await;
    for target in [foreign["id"].as_i64().unwrap(), 999_999] {
        let r = app
            .post(
                &move_url(hh),
                Some(t),
                json!({"items": [{"shopping_item_id": ok, "location_id": loc,
                                  "merge_into_item_id": target}]}),
            )
            .await;
        assert_eq!(r.status, 404, "{}", r.text());
        assert_eq!(r.error_code(), "ITEM_NOT_FOUND");
    }
    assert_eq!(shopping_count(&app, hh, t).await, 3);
    let foreign_id = foreign["id"].as_i64().unwrap();
    let v = get_item(&app, other_hh, &other_t, foreign_id).await;
    assert_eq!(v["lot_count"], 1);

    // 4) 잘못된 merge_into_item_id 타입 → 422
    let r = app
        .post(
            &move_url(hh),
            Some(t),
            json!({"items": [{"shopping_item_id": ok, "location_id": loc,
                              "merge_into_item_id": "abc"}]}),
        )
        .await;
    assert_eq!(r.status, 422, "{}", r.text());

    // 5) 기한 없는 품목에 기한 없이 합치기 → 성공, expiry_type 은 품목 값(NONE) 유지
    let r = app
        .post(
            &move_url(hh),
            Some(t),
            json!({"items": [{"shopping_item_id": s_salt, "location_id": loc,
                              "expiry_type": "USE_BY", "merge_into_item_id": salt_id}]}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    let v = get_item(&app, hh, t, salt_id).await;
    assert_eq!(v["expiry_type"], "NONE");
    assert_eq!(v["lot_count"], 2);
    assert_eq!(v["expiry_date"], Value::Null);

    // 6) 장보기 단위가 비어 있으면(구 데이터) 단위 검사 통과, 앞뒤 공백은 무시
    let mut tx = app.state.db.begin().await.unwrap();
    let sql = "UPDATE shopping_items SET unit = $1 WHERE id = $2";
    tx.execute(sql, params!["", wrong_unit]).await.unwrap();
    tx.execute(sql, params![" 봉 ", ok]).await.unwrap();
    tx.commit().await.unwrap();
    let r = app
        .post(
            &move_url(hh),
            Some(t),
            json!({"items": [
                {"shopping_item_id": ok, "location_id": loc, "merge_into_item_id": gim_id},
                {"shopping_item_id": wrong_unit, "location_id": loc, "merge_into_item_id": gim_id}
            ]}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    assert_eq!(r.json()["moved_count"], 2);
    assert_eq!(get_item(&app, hh, t, gim_id).await["lot_count"], 3);
    assert_eq!(shopping_count(&app, hh, t).await, 0);
}

/// Phase 78: 끝난 품목은 다시 소비·폐기할 수 없고(통계가 뒤바뀜), 기한 없음 품목에는 기한을 둘 수 없으며,
/// 수량은 반올림한 값으로 저장·비교한다.
#[tokio::test]
async fn finished_items_expiry_none_and_quantity_rounding() {
    let app = TestApp::new().await;
    let (t, hh, loc) = setup(&app).await;
    let t = t.as_str();
    let items = format!("/api/v1/households/{hh}/items");

    // 폐기한 품목을 소비·폐기 → 409, 상태·finished_at 그대로
    let item = create_item(
        &app,
        hh,
        t,
        json!({"location_id": loc, "name": "두부", "quantity": 1, "unit": "모"}),
    )
    .await;
    let id = item["id"].as_i64().unwrap();
    let r = app
        .post_empty(&format!("{items}/{id}/discard"), Some(t))
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let finished_at = {
        let mut tx = app.state.db.begin().await.unwrap();
        let v: String = tx
            .fetch_one(
                "SELECT CAST(finished_at AS TEXT) AS f FROM items WHERE id = $1",
                params![id],
            )
            .await
            .unwrap()
            .get("f")
            .unwrap();
        tx.commit().await.unwrap();
        v
    };
    for path in ["consume", "discard"] {
        let r = app
            .post_empty(&format!("{items}/{id}/{path}"), Some(t))
            .await;
        assert_eq!(r.status, 409, "{path}: {}", r.text());
        assert_eq!(r.error_code(), "ITEM_NOT_ACTIVE");
    }
    let r = app
        .post(
            &format!("{items}/{id}/consume"),
            Some(t),
            json!({"amount": 1}),
        )
        .await;
    assert_eq!(r.status, 409);
    assert_eq!(get_item(&app, hh, t, id).await["status"], "DISCARDED");
    let mut tx = app.state.db.begin().await.unwrap();
    let after: String = tx
        .fetch_one(
            "SELECT CAST(finished_at AS TEXT) AS f FROM items WHERE id = $1",
            params![id],
        )
        .await
        .unwrap()
        .get("f")
        .unwrap();
    tx.commit().await.unwrap();
    assert_eq!(after, finished_at);

    // 끝난 품목에 남은 ACTIVE 묶음(이전 버전이 남긴 것)도 고칠 수 없음
    let item = create_item(
        &app,
        hh,
        t,
        json!({"location_id": loc, "name": "우유", "quantity": 2, "unit": "개"}),
    )
    .await;
    let id2 = item["id"].as_i64().unwrap();
    let lot = lot_ids(&item)[0];
    let mut tx = app.state.db.begin().await.unwrap();
    tx.execute(
        "UPDATE items SET status = 'CONSUMED' WHERE id = $1",
        params![id2],
    )
    .await
    .unwrap();
    tx.commit().await.unwrap();
    for path in ["consume", "discard", "open"] {
        let r = app
            .post_empty(&format!("{items}/{id2}/lots/{lot}/{path}"), Some(t))
            .await;
        assert_eq!(r.status, 409, "{path}: {}", r.text());
        assert_eq!(r.error_code(), "ITEM_NOT_ACTIVE");
    }
    let r = app
        .post(
            &format!("{items}/{id2}/consume"),
            Some(t),
            json!({"lot_id": lot}),
        )
        .await;
    assert_eq!(r.error_code(), "ITEM_NOT_ACTIVE");
    // Phase 191: 끝난 품목의 기한 유형만 바꾸는 것도 막는다(되살리면 `기한 없음`인데 날짜가 남는다).
    // 같은 값을 다시 보내는 것(모든 칸을 보내는 앱)과 다른 칸 수정은 그대로 된다.
    let r = app
        .patch(
            &format!("{items}/{id2}"),
            Some(t),
            json!({"expiry_type": "NONE"}),
        )
        .await;
    assert_eq!(r.status, 409, "{}", r.text());
    assert_eq!(r.error_code(), "ITEM_NOT_ACTIVE");
    let same_type = item["expiry_type"].as_str().unwrap();
    let r = app
        .patch(
            &format!("{items}/{id2}"),
            Some(t),
            json!({"expiry_type": same_type, "memo": "메모만 수정"}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let r = app
        .patch(
            &format!("{items}/{id2}/lots/{lot}"),
            Some(t),
            json!({"memo": "x"}),
        )
        .await;
    assert_eq!(r.status, 409);

    // 기한 없음(NONE): 묶음 없이 등록·PATCH 로 기한을 넣으면 422
    let r = app
        .post(
            &items,
            Some(t),
            json!({"location_id": loc, "name": "소금", "quantity": 1, "unit": "개",
                   "expiry_type": "NONE", "expiry_date": day(3)}),
        )
        .await;
    assert_eq!(r.status, 422, "{}", r.text());
    let salt = create_item(&app, hh, t, json!({"location_id": loc, "name": "소금", "quantity": 1, "unit": "개", "expiry_type": "NONE"})).await;
    let sid = salt["id"].as_i64().unwrap();
    let r = app
        .patch(
            &format!("{items}/{sid}"),
            Some(t),
            json!({"expiry_date": day(3)}),
        )
        .await;
    assert_eq!(r.status, 422, "{}", r.text());
    assert!(get_item(&app, hh, t, sid).await["expiry_date"].is_null());
    // 기한 종류를 바꾸면서 기한을 넣는 것은 허용
    let et = item["expiry_type"].as_str().unwrap().to_string();
    let r = app
        .patch(
            &format!("{items}/{sid}"),
            Some(t),
            json!({"expiry_type": et, "expiry_date": day(3)}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());

    // 수량 반올림: 남은 수량 1.004 는 1.00 으로 보고 허용, PATCH 수량은 반올림 저장
    let item = create_item(
        &app,
        hh,
        t,
        json!({"location_id": loc, "name": "김치", "quantity": 1, "unit": "kg", "memo": "원래 메모"}),
    )
    .await;
    let id3 = item["id"].as_i64().unwrap();
    let lot3 = item["lots"][0]["id"].as_i64().unwrap();
    // Phase 118: 반올림한 소비량이 0 이면 활동·메모·updated_at 을 바꾸지 않는다(품목·묶음 소비 둘 다).
    for url in [
        format!("{items}/{id3}/consume"),
        format!("{items}/{id3}/lots/{lot3}/consume"),
    ] {
        let r = app
            .post(
                &url,
                Some(t),
                json!({"remaining_quantity": "1.004", "note": "덮어쓰면 안 됨"}),
            )
            .await;
        assert_eq!(r.status, 200, "{}", r.text());
        let v = r.json();
        assert_eq!(v["status"], "ACTIVE");
        assert_eq!(v["quantity"], json!(1.0));
        assert_eq!(v["memo"], "원래 메모");
        assert_eq!(v["updated_at"], item["updated_at"]);
    }
    let consumed = activities(&app, hh)
        .await
        .into_iter()
        .filter(|a| a.0 == "CONSUMED" && a.1 == id3)
        .count();
    assert_eq!(consumed, 0, "zero consume must not record CONSUMED");
    assert_eq!(get_item(&app, hh, t, id3).await["memo"], "원래 메모");
    // Phase 136: 예전에는 끝난(폐기) 품목에도 PATCH 수량을 반올림해 저장했지만, 늦게 온 수정이 끝난 품목을
    // `남은 5`처럼 보이게 하므로 이제 `409 ITEM_NOT_ACTIVE` 로 거절한다. 반올림 저장은 사용 중 품목으로 확인한다.
    let r = app
        .patch(
            &format!("{items}/{id}"),
            Some(t),
            json!({"quantity": "5.005"}),
        )
        .await;
    assert_eq!(r.status, 409, "{}", r.text());
    assert_eq!(r.error_code(), "ITEM_NOT_ACTIVE");
    let r = app
        .patch(
            &format!("{items}/{id3}"),
            Some(t),
            json!({"quantity": "5.005"}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let q = r.json()["quantity"].as_f64().unwrap();
    assert!(q == 5.0 || q == 5.01, "rounded to 2 places: {q}");
    let mut tx = app.state.db.begin().await.unwrap();
    let raw: String = tx
        .fetch_one(
            "SELECT CAST(quantity AS TEXT) AS q FROM items WHERE id = $1",
            params![id3],
        )
        .await
        .unwrap()
        .get("q")
        .unwrap();
    tx.commit().await.unwrap();
    assert!(raw == "5.0" || raw == "5" || raw == "5.00", "stored {raw}");
}

/// Phase 118: 묶음 여러 개 품목의 수량을 PATCH 로 줄이면 `UPDATED` 활동에 FIFO 로 차감한 묶음 목록(`lots`)을 남긴다.
#[tokio::test]
async fn patch_lowering_quantity_records_deducted_lots() {
    let app = TestApp::new().await;
    let (t, hh, loc) = setup(&app).await;
    let t = t.as_str();
    let items = format!("/api/v1/households/{hh}/items");
    let item = create_item(
        &app,
        hh,
        t,
        json!({"location_id": loc, "name": "요거트", "unit": "개", "expiry_type": "USE_BY",
               "lots": [{"quantity": 2, "expiry_date": day(3)}, {"quantity": 3, "expiry_date": day(9)}]}),
    )
    .await;
    let id = item["id"].as_i64().unwrap();
    let ids = lot_ids(&item); // FIFO: 3일(2개), 9일(3개)

    let r = app
        .patch(
            &format!("{items}/{id}"),
            Some(t),
            json!({"quantity": "1.5"}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    assert_eq!(r.json()["quantity"], json!(1.5));
    let acts = activities(&app, hh).await;
    let (action, entity, detail) = acts.last().unwrap();
    assert_eq!(action, "UPDATED");
    assert_eq!(*entity, id);
    assert_eq!(detail["quantity"], json!(1.5));
    assert_eq!(
        detail["lots"],
        json!([
            {"lot_id": ids[0], "consumed": 2.0, "remaining": 0.0},
            {"lot_id": ids[1], "consumed": 1.5, "remaining": 1.5}
        ])
    );

    // 수량을 늘리면 차감한 묶음이 없으므로 `lots` 를 넣지 않는다.
    let r = app
        .patch(&format!("{items}/{id}"), Some(t), json!({"quantity": 4}))
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let acts = activities(&app, hh).await;
    let (action, _, detail) = acts.last().unwrap();
    assert_eq!(action, "UPDATED");
    assert!(detail.get("lots").is_none(), "{detail}");

    // 묶음 1개 품목은 묶음 수량을 바로 고치므로 `lots` 없음(기존 형식 그대로).
    let single = create_item(
        &app,
        hh,
        t,
        json!({"location_id": loc, "name": "두유", "quantity": 3, "unit": "팩"}),
    )
    .await;
    let sid = single["id"].as_i64().unwrap();
    let r = app
        .patch(&format!("{items}/{sid}"), Some(t), json!({"quantity": 1}))
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let acts = activities(&app, hh).await;
    let (_, entity, detail) = acts.last().unwrap();
    assert_eq!(*entity, sid);
    assert!(detail.get("lots").is_none(), "{detail}");
}

/// Phase 118: 일부만 개봉해 묶음을 나누면 원래 묶음의 처음 수량도 나눠 간 만큼 줄인다(남은 양 아래로는 안 내려감).
#[tokio::test]
async fn partial_open_split_reduces_original_initial_quantity() {
    let app = TestApp::new().await;
    let (t, hh, loc) = setup(&app).await;
    let t = t.as_str();
    let items = format!("/api/v1/households/{hh}/items");
    let item = create_item(
        &app,
        hh,
        t,
        json!({"location_id": loc, "name": "치즈", "quantity": 5, "unit": "장"}),
    )
    .await;
    let id = item["id"].as_i64().unwrap();
    let lot = item["lots"][0]["id"].as_i64().unwrap();

    // 손대지 않은 묶음 5장 중 2장 개봉 → 원래 3/3, 새 묶음 2/2
    let r = app
        .post(
            &format!("{items}/{id}/lots/{lot}/open"),
            Some(t),
            json!({"quantity": 2}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let v = r.json();
    let orig = v["lots"]
        .as_array()
        .unwrap()
        .iter()
        .find(|l| l["id"] == lot)
        .unwrap()
        .clone();
    assert_eq!(orig["quantity"], json!(3.0));
    assert_eq!(orig["initial_quantity"], json!(3.0));
    let opened = v["lots"]
        .as_array()
        .unwrap()
        .iter()
        .find(|l| l["id"] != lot)
        .unwrap()
        .clone();
    assert_eq!(opened["quantity"], json!(2.0));
    assert_eq!(opened["initial_quantity"], json!(2.0));

    // 일부 먹은 묶음(처음 5, 남은 4)에서 1.5 개봉 → 원래 남은 2.5, 처음 3.5 (먹은 1 은 그대로 보임)
    let item = create_item(
        &app,
        hh,
        t,
        json!({"location_id": loc, "name": "햄", "quantity": 5, "unit": "장"}),
    )
    .await;
    let id = item["id"].as_i64().unwrap();
    let lot = item["lots"][0]["id"].as_i64().unwrap();
    let r = app
        .post(
            &format!("{items}/{id}/lots/{lot}/consume"),
            Some(t),
            json!({"amount": 1}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let r = app
        .post(
            &format!("{items}/{id}/lots/{lot}/open"),
            Some(t),
            json!({"quantity": "1.5"}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let v = r.json();
    let orig = v["lots"]
        .as_array()
        .unwrap()
        .iter()
        .find(|l| l["id"] == lot)
        .unwrap()
        .clone();
    assert_eq!(orig["quantity"], json!(2.5));
    assert_eq!(orig["initial_quantity"], json!(3.5));

    // 처음 수량이 남은 양보다 작아지지 않는다: 처음 수량을 직접 낮춰 둔 묶음(처음 2, 남은 2)에서 1 개봉 → 1/1
    let mut tx = app.state.db.begin().await.unwrap();
    tx.execute(
        "UPDATE item_lots SET quantity = 2, initial_quantity = 2 WHERE id = $1",
        params![lot],
    )
    .await
    .unwrap();
    tx.execute(
        "UPDATE item_lots SET opened_at = NULL WHERE id = $1",
        params![lot],
    )
    .await
    .unwrap();
    tx.commit().await.unwrap();
    let r = app
        .post(
            &format!("{items}/{id}/lots/{lot}/open"),
            Some(t),
            json!({"quantity": 1}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let v = r.json();
    let orig = v["lots"]
        .as_array()
        .unwrap()
        .iter()
        .find(|l| l["id"] == lot)
        .unwrap()
        .clone();
    assert_eq!(orig["quantity"], json!(1.0));
    assert_eq!(orig["initial_quantity"], json!(1.0));
}

/// Phase 118: 합치기로 수량 상한을 넘으면 장보기 입고는 `["body","items",i,"quantity"]`,
/// 묶음 추가는 그대로 `["body","quantity"]` 위치로 알린다.
#[tokio::test]
async fn merge_overflow_reports_request_item_location() {
    let app = TestApp::new().await;
    let (t, hh, loc) = setup(&app).await;
    let t = t.as_str();
    let items = format!("/api/v1/households/{hh}/items");
    let big = create_item(
        &app,
        hh,
        t,
        json!({"location_id": loc, "name": "쌀", "quantity": "99999999", "unit": "g"}),
    )
    .await;
    let big_id = big["id"].as_i64().unwrap();
    let small = buy(&app, hh, t, "물", 1, "병").await;
    let rice = buy(&app, hh, t, "쌀", 5, "g").await;

    let r = app
        .post(
            &move_url(hh),
            Some(t),
            json!({"items": [
                {"shopping_item_id": small, "location_id": loc},
                {"shopping_item_id": rice, "location_id": loc, "merge_into_item_id": big_id}
            ]}),
        )
        .await;
    assert_eq!(r.status, 422, "{}", r.text());
    let body = r.json();
    assert_eq!(
        body["detail"][0]["loc"],
        json!(["body", "items", 1, "quantity"])
    );
    assert_eq!(shopping_count(&app, hh, t).await, 2);
    assert_eq!(get_item(&app, hh, t, big_id).await["lot_count"], 1);

    let r = app
        .post(
            &format!("{items}/{big_id}/lots"),
            Some(t),
            json!({"quantity": 5}),
        )
        .await;
    assert_eq!(r.status, 422, "{}", r.text());
    assert_eq!(r.json()["detail"][0]["loc"], json!(["body", "quantity"]));
}
