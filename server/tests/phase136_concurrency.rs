//! Phase 136 두 기기 동시 수정 — 수량 `quantity_delta`, 끝난 품목 수량·기한 수정 거절, 위치 설정 부분 수정.

mod common;

use chrono::Duration;
use common::TestApp;
use fridge_server::params;
use fridge_server::time::today_kst;
use serde_json::{Value, json};

fn day(n: i64) -> String {
    (today_kst() + Duration::days(n)).to_string()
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

async fn create_item(app: &TestApp, hh: i64, t: &str, body: Value) -> Value {
    let r = app
        .post(&format!("/api/v1/households/{hh}/items"), Some(t), body)
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    r.json()
}

fn lot_ids(item: &Value) -> Vec<i64> {
    item["lots"]
        .as_array()
        .unwrap()
        .iter()
        .map(|l| l["id"].as_i64().unwrap())
        .collect()
}

fn lot_qty(item: &Value, lot_id: i64) -> f64 {
    item["lots"]
        .as_array()
        .unwrap()
        .iter()
        .find(|l| l["id"].as_i64() == Some(lot_id))
        .map(|l| l["quantity"].as_f64().unwrap())
        .unwrap_or(0.0)
}

/// 품목 활동 (action_type, entity_id, detail)
async fn item_activities(app: &TestApp, hh: i64) -> Vec<(String, i64, Value)> {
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

/// 다른 가족이 먼저 1개를 소비한 뒤 이 기기의 `−`(차이 −1)는 서버의 지금 수량에서 뺀다
/// (예전 절대값 전송은 기기의 오래된 3에서 계산한 2를 보내 소비가 사라졌다).
#[tokio::test]
async fn delta_minus_one_after_other_consume() {
    let app = TestApp::new().await;
    let (t, hh, loc) = setup(&app).await;
    let t = t.as_str();
    let items = format!("/api/v1/households/{hh}/items");
    let item = create_item(
        &app,
        hh,
        t,
        json!({"location_id": loc, "name": "우유", "quantity": 3, "unit": "개"}),
    )
    .await;
    let id = item["id"].as_i64().unwrap();
    let r = app
        .post(
            &format!("{items}/{id}/consume"),
            Some(t),
            json!({"amount": 1}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    assert_eq!(r.json()["quantity"], json!(2.0));

    let r = app
        .patch(
            &format!("{items}/{id}"),
            Some(t),
            json!({"quantity_delta": -1}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let v = r.json();
    assert_eq!(v["quantity"], json!(1.0));
    assert_eq!(v["status"], "ACTIVE");
    let (action, entity, detail) = item_activities(&app, hh).await.pop().unwrap();
    assert_eq!(action, "UPDATED");
    assert_eq!(entity, id);
    assert_eq!(detail["quantity"], json!(1.0));

    // 소수 차이는 둘째 자리로 반올림
    let r = app
        .patch(
            &format!("{items}/{id}"),
            Some(t),
            json!({"quantity_delta": "0.505"}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let q = r.json()["quantity"].as_f64().unwrap();
    assert!(q == 1.5 || q == 1.51, "rounded: {q}");
}

/// 묶음 여러 개: `+1` 은 가장 최근 묶음에, `−1` 은 FIFO 로 차감하고 `UPDATED` 에 `lots` 를 남긴다(Phase 118 형식).
#[tokio::test]
async fn delta_with_multiple_lots() {
    let app = TestApp::new().await;
    let (t, hh, loc) = setup(&app).await;
    let t = t.as_str();
    let items = format!("/api/v1/households/{hh}/items");
    let item = create_item(
        &app,
        hh,
        t,
        json!({"location_id": loc, "name": "요거트", "unit": "개", "expiry_type": "USE_BY",
               "lots": [{"quantity": 1, "expiry_date": day(3)}, {"quantity": 2, "expiry_date": day(9)}]}),
    )
    .await;
    let id = item["id"].as_i64().unwrap();
    let ids = lot_ids(&item);
    let newest = *ids.iter().max().unwrap();
    let oldest_fifo = ids[0]; // FIFO: 3일 묶음 먼저

    // 다른 가족이 묶음을 하나 더 추가 → 이 기기의 `+1` 은 그 최신 묶음에 더해진다
    let r = app
        .post(
            &format!("{items}/{id}/lots"),
            Some(t),
            json!({"quantity": 1, "expiry_date": day(20)}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    let added = lot_ids(&r.json()).into_iter().max().unwrap();
    assert!(added > newest);

    let r = app
        .patch(
            &format!("{items}/{id}"),
            Some(t),
            json!({"quantity_delta": 1}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let v = r.json();
    assert_eq!(v["quantity"], json!(5.0));
    assert_eq!(lot_qty(&v, added), 2.0);
    assert_eq!(lot_qty(&v, newest), 2.0);
    let (action, _, detail) = item_activities(&app, hh).await.pop().unwrap();
    assert_eq!(action, "UPDATED");
    assert!(detail.get("lots").is_none(), "{detail}");

    let r = app
        .patch(
            &format!("{items}/{id}"),
            Some(t),
            json!({"quantity_delta": -1}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let v = r.json();
    assert_eq!(v["quantity"], json!(4.0));
    assert!(
        !lot_ids(&v).contains(&oldest_fifo),
        "FIFO lot consumed: {v}"
    );
    let (action, _, detail) = item_activities(&app, hh).await.pop().unwrap();
    assert_eq!(action, "UPDATED");
    assert_eq!(
        detail["lots"],
        json!([{"lot_id": oldest_fifo, "consumed": 1.0, "remaining": 0.0}])
    );
}

/// `quantity` 와 함께 보내거나, 0 이거나, 결과가 0 이하이면 `422`(아무것도 바꾸지 않음).
#[tokio::test]
async fn delta_validation() {
    let app = TestApp::new().await;
    let (t, hh, loc) = setup(&app).await;
    let t = t.as_str();
    let items = format!("/api/v1/households/{hh}/items");
    let item = create_item(
        &app,
        hh,
        t,
        json!({"location_id": loc, "name": "두부", "quantity": 1, "unit": "모"}),
    )
    .await;
    let id = item["id"].as_i64().unwrap();
    let url = format!("{items}/{id}");

    let r = app
        .patch(&url, Some(t), json!({"quantity": 2, "quantity_delta": 1}))
        .await;
    assert_eq!(r.status, 422, "{}", r.text());
    assert_eq!(r.json()["detail"][0]["loc"], json!(["body"]));

    for zero in [json!(0), json!("0.004")] {
        let r = app
            .patch(&url, Some(t), json!({"quantity_delta": zero}))
            .await;
        assert_eq!(r.status, 422, "{}", r.text());
        assert_eq!(
            r.json()["detail"][0]["loc"],
            json!(["body", "quantity_delta"])
        );
    }

    for delta in [json!(-1), json!(-2)] {
        let r = app
            .patch(
                &url,
                Some(t),
                json!({"quantity_delta": delta, "name": "바뀌면 안 됨"}),
            )
            .await;
        assert_eq!(r.status, 422, "{}", r.text());
        assert_eq!(r.error_code(), "INVALID_QUANTITY_DELTA");
    }
    let v = app.get(&url, Some(t)).await.json();
    assert_eq!(v["quantity"], json!(1.0));
    assert_eq!(v["name"], "두부");
    assert_eq!(v["status"], "ACTIVE");
}

/// 다 먹은 품목: 수량·차이·기한 변경은 `409 ITEM_NOT_ACTIVE`, 이름·메모 수정은 그대로 된다.
#[tokio::test]
async fn finished_item_rejects_quantity_and_expiry() {
    let app = TestApp::new().await;
    let (t, hh, loc) = setup(&app).await;
    let t = t.as_str();
    let items = format!("/api/v1/households/{hh}/items");
    let item = create_item(
        &app,
        hh,
        t,
        json!({"location_id": loc, "name": "계란", "quantity": 2, "unit": "개",
               "expiry_type": "USE_BY", "expiry_date": day(5)}),
    )
    .await;
    let id = item["id"].as_i64().unwrap();
    let url = format!("{items}/{id}");
    let r = app.post_empty(&format!("{url}/consume"), Some(t)).await;
    assert_eq!(r.status, 200, "{}", r.text());
    assert_eq!(r.json()["status"], "CONSUMED");
    let before = item_activities(&app, hh).await.len();

    for body in [
        json!({"quantity": 2}),
        json!({"quantity_delta": 1}),
        json!({"expiry_date": day(9)}),
        json!({"clear_expiry_date": true}),
        json!({"quantity": 2, "name": "바뀌면 안 됨"}),
    ] {
        let r = app.patch(&url, Some(t), body.clone()).await;
        assert_eq!(r.status, 409, "{body}: {}", r.text());
        assert_eq!(r.error_code(), "ITEM_NOT_ACTIVE");
    }
    assert_eq!(item_activities(&app, hh).await.len(), before);
    let v = app.get(&url, Some(t)).await.json();
    assert_eq!(v["name"], "계란");
    assert_eq!(v["status"], "CONSUMED");

    let r = app
        .patch(
            &url,
            Some(t),
            json!({"name": "유정란", "memo": "다음엔 10구"}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let v = r.json();
    assert_eq!(v["name"], "유정란");
    assert_eq!(v["memo"], "다음엔 10구");
    assert_eq!(v["status"], "CONSUMED");
}

/// `partial: true` 면 보낸 칸만 바꾸고(빠진·null 칸은 그대로, 빈 값은 지움), 없으면 이전처럼 두 칸을 함께 덮는다.
#[tokio::test]
async fn location_settings_partial_update() {
    let app = TestApp::new().await;
    let (t, hh) = app.seed_owner_household().await;
    let t = t.as_str();
    let url = format!("/api/v1/households/{hh}/location-settings");
    let r = app
        .patch(
            &url,
            Some(t),
            json!({"region_name": "서울 마포구", "preferred_marts": "이마트"}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());

    // 다른 가족이 마트만 바꿈 → 지역은 그대로
    let r = app
        .patch(
            &url,
            Some(t),
            json!({"partial": true, "preferred_marts": "쿠팡"}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    assert_eq!(r.json()["region_name"], "서울 마포구");
    assert_eq!(r.json()["preferred_marts"], "쿠팡");

    // 지역만 바꾸고 마트는 null(그대로)
    let r = app
        .patch(
            &url,
            Some(t),
            json!({"partial": true, "region_name": " 부산 해운대구 ", "preferred_marts": null}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    assert_eq!(r.json()["region_name"], "부산 해운대구");
    assert_eq!(r.json()["preferred_marts"], "쿠팡");

    // 빈 값은 지움
    let r = app
        .patch(
            &url,
            Some(t),
            json!({"partial": true, "preferred_marts": ""}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    assert_eq!(r.json()["region_name"], "부산 해운대구");
    assert_eq!(r.json()["preferred_marts"], Value::Null);

    // 아무 칸도 없으면 바뀌지 않음
    let r = app.patch(&url, Some(t), json!({"partial": true})).await;
    assert_eq!(r.status, 200, "{}", r.text());
    assert_eq!(r.json()["region_name"], "부산 해운대구");

    // 구버전 앱(partial 없음): 두 칸을 함께 덮고 빠진 칸은 지운다
    let r = app
        .patch(&url, Some(t), json!({"preferred_marts": "홈플러스"}))
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    assert_eq!(r.json()["region_name"], Value::Null);
    assert_eq!(r.json()["preferred_marts"], "홈플러스");
}
