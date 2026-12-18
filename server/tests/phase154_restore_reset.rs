//! Phase 154 — 다 먹었어요·폐기 되돌리기(`POST .../items/{id}/restore`), 비밀번호 재설정 명령(`reset-password`).

mod common;

use chrono::Duration;
use common::TestApp;
use fridge_server::admin::{ResetPasswordError, reset_password};
use fridge_server::params;
use fridge_server::time::{today_kst, utc_now};
use serde_json::{Value, json};

fn day(n: i64) -> String {
    (today_kst() + Duration::days(n)).to_string()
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

async fn create_two_lot_item(app: &TestApp, t: &str, hh: i64, loc: i64) -> Value {
    let r = app
        .post(
            &format!("/api/v1/households/{hh}/items"),
            Some(t),
            json!({
                "location_id": loc, "name": "우유", "unit": "개", "expiry_type": "USE_BY",
                "lots": [{"quantity": 2, "expiry_date": day(3)}, {"quantity": 1, "expiry_date": day(9)}]
            }),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    r.json()
}

fn item_url(hh: i64, id: i64) -> String {
    format!("/api/v1/households/{hh}/items/{id}")
}

async fn finished_at(app: &TestApp, id: i64) -> Option<chrono::DateTime<chrono::Utc>> {
    let mut tx = app.state.db.begin().await.unwrap();
    let row = tx
        .fetch_one("SELECT finished_at FROM items WHERE id = $1", params![id])
        .await
        .unwrap();
    tx.commit().await.unwrap();
    row.get("finished_at").unwrap()
}

async fn age_last_finish_activity(app: &TestApp, id: i64, hours: i64) {
    let mut tx = app.state.db.begin().await.unwrap();
    tx.execute(
        "UPDATE activity_logs SET created_at = $1 WHERE entity_type = 'ITEM' AND entity_id = $2",
        params![utc_now() - Duration::hours(hours), id],
    )
    .await
    .unwrap();
    tx.commit().await.unwrap();
}

#[tokio::test]
async fn restore_after_consume_brings_back_lots_quantity_and_status() {
    let app = TestApp::new().await;
    let (t, hh, loc) = setup(&app).await;
    let item = create_two_lot_item(&app, &t, hh, loc).await;
    let id = item["id"].as_i64().unwrap();
    let url = item_url(hh, id);

    // 일부 소비(quantity_delta 와 같은 amount)는 그대로 동작
    let partial = app
        .post(&format!("{url}/consume"), Some(&t), json!({"amount": 1}))
        .await;
    assert_eq!(partial.status, 200, "{}", partial.text());
    assert_eq!(partial.json()["quantity"], json!(2.0));
    // 일부만 쓴 ACTIVE 품목은 되돌릴 수 없음
    let r = app.post_empty(&format!("{url}/restore"), Some(&t)).await;
    assert_eq!(r.status, 409);
    assert_eq!(r.error_code(), "ITEM_NOT_RESTORABLE");

    // 다 먹었어요
    let done = app.post_empty(&format!("{url}/consume"), Some(&t)).await;
    assert_eq!(done.status, 200);
    assert_eq!(done.json()["status"], "CONSUMED");
    assert!(finished_at(&app, id).await.is_some());

    let r = app.post_empty(&format!("{url}/restore"), Some(&t)).await;
    assert_eq!(r.status, 200, "{}", r.text());
    let b = r.json();
    assert_eq!(b["status"], "ACTIVE");
    // 마지막 소비(남은 2개)만 되살림 — 앞선 일부 소비 1개는 그대로
    assert_eq!(b["quantity"], json!(2.0));
    assert_eq!(b["lot_count"], 2);
    assert_eq!(lot_qtys(&b), vec![1.0, 1.0]);
    assert_eq!(b["expiry_date"], day(3));
    assert!(finished_at(&app, id).await.is_none());

    // 활동 기록 RESTORED
    let acts = app
        .get(&format!("/api/v1/households/{hh}/activities"), Some(&t))
        .await
        .json();
    assert_eq!(acts["items"][0]["action_type"], "RESTORED");

    // 다시 되돌리기 → 이미 ACTIVE
    let again = app.post_empty(&format!("{url}/restore"), Some(&t)).await;
    assert_eq!(again.status, 409);
    assert_eq!(again.error_code(), "ITEM_NOT_RESTORABLE");

    // 월간 통계에서도 빠진다
    let stats = app
        .get(&format!("/api/v1/households/{hh}/items/stats"), Some(&t))
        .await
        .json();
    assert_eq!(stats["consumed_count"], 0);
}

#[tokio::test]
async fn restore_after_discard_brings_back_discarded_lots() {
    let app = TestApp::new().await;
    let (t, hh, loc) = setup(&app).await;
    let item = create_two_lot_item(&app, &t, hh, loc).await;
    let id = item["id"].as_i64().unwrap();
    let url = item_url(hh, id);
    let d = app.post_empty(&format!("{url}/discard"), Some(&t)).await;
    assert_eq!(d.status, 200);
    assert_eq!(d.json()["status"], "DISCARDED");

    let r = app.post_empty(&format!("{url}/restore"), Some(&t)).await;
    assert_eq!(r.status, 200, "{}", r.text());
    let b = r.json();
    assert_eq!(b["status"], "ACTIVE");
    assert_eq!(b["quantity"], json!(3.0));
    assert_eq!(lot_qtys(&b), vec![2.0, 1.0]);
    let stats = app
        .get(&format!("/api/v1/households/{hh}/items/stats"), Some(&t))
        .await
        .json();
    assert_eq!(stats["discarded_count"], 0);
}

#[tokio::test]
async fn restore_after_last_lot_discard_and_single_lot_consume() {
    let app = TestApp::new().await;
    let (t, hh, loc) = setup(&app).await;
    let item = create_two_lot_item(&app, &t, hh, loc).await;
    let id = item["id"].as_i64().unwrap();
    let url = item_url(hh, id);
    let lots: Vec<i64> = item["lots"]
        .as_array()
        .unwrap()
        .iter()
        .map(|l| l["id"].as_i64().unwrap())
        .collect();
    // 첫 묶음을 묶음 소비로 다 먹고, 마지막 묶음 폐기 → 품목 DISCARDED
    let c = app
        .post_empty(&format!("{url}/lots/{}/consume", lots[0]), Some(&t))
        .await;
    assert_eq!(c.status, 200);
    let d = app
        .post_empty(&format!("{url}/lots/{}/discard", lots[1]), Some(&t))
        .await;
    assert_eq!(d.json()["status"], "DISCARDED");
    let r = app.post_empty(&format!("{url}/restore"), Some(&t)).await;
    assert_eq!(r.status, 200, "{}", r.text());
    // 마지막 폐기 묶음만 되살림
    assert_eq!(lot_qtys(&r.json()), vec![1.0]);
}

#[tokio::test]
async fn restore_rejects_old_finish_other_household_and_legacy_detail() {
    let app = TestApp::new().await;
    let (t, hh, loc) = setup(&app).await;
    let item = create_two_lot_item(&app, &t, hh, loc).await;
    let id = item["id"].as_i64().unwrap();
    let url = item_url(hh, id);
    app.post_empty(&format!("{url}/consume"), Some(&t)).await;

    // 다른 가구 사람: 자기 가구 경로로 → 404, 남의 가구 경로로 → 403
    let (other_uid, other_t) = app.seed_user("남", None).await;
    let other_hh = app.seed_household(other_uid, "남의 집").await;
    let r = app
        .post_empty(
            &format!("{}/restore", item_url(other_hh, id)),
            Some(&other_t),
        )
        .await;
    assert_eq!(r.status, 404);
    assert_eq!(r.error_code(), "ITEM_NOT_FOUND");
    let r = app
        .post_empty(&format!("{url}/restore"), Some(&other_t))
        .await;
    assert_eq!(r.status, 403);
    // 없는 품목
    let r = app
        .post_empty(&format!("{}/restore", item_url(hh, 999_999)), Some(&t))
        .await;
    assert_eq!(r.status, 404);

    // 24시간이 지나면 409
    age_last_finish_activity(&app, id, 25).await;
    let r = app.post_empty(&format!("{url}/restore"), Some(&t)).await;
    assert_eq!(r.status, 409);
    assert_eq!(r.error_code(), "ITEM_NOT_RESTORABLE");

    // 묶음 사용량이 없는 옛 폐기 기록 → 409
    let item2 = create_two_lot_item(&app, &t, hh, loc).await;
    let id2 = item2["id"].as_i64().unwrap();
    app.post_empty(&format!("{}/discard", item_url(hh, id2)), Some(&t))
        .await;
    let mut tx = app.state.db.begin().await.unwrap();
    tx.execute(
        "UPDATE activity_logs SET detail_json = $1 WHERE entity_id = $2 AND action_type = 'DISCARDED'",
        params!["{\"name\": \"우유\"}", id2],
    )
    .await
    .unwrap();
    tx.commit().await.unwrap();
    let r = app
        .post_empty(&format!("{}/restore", item_url(hh, id2)), Some(&t))
        .await;
    assert_eq!(r.status, 409);
    assert_eq!(r.error_code(), "ITEM_NOT_RESTORABLE");
}

#[tokio::test]
async fn restore_is_idempotent_with_key() {
    let app = TestApp::new().await;
    let (t, hh, loc) = setup(&app).await;
    let item = create_two_lot_item(&app, &t, hh, loc).await;
    let id = item["id"].as_i64().unwrap();
    let url = item_url(hh, id);
    app.post_empty(&format!("{url}/consume"), Some(&t)).await;
    let path = format!("{url}/restore");
    let send = || {
        app.request(
            axum::http::Method::POST,
            &path,
            Some(&t),
            None,
            &[("Idempotency-Key", "restore-key-1")],
        )
    };
    let first = send().await;
    assert_eq!(first.status, 200, "{}", first.text());
    let second = send().await;
    assert_eq!(second.status, 200);
    assert_eq!(
        second
            .headers
            .get("idempotent-replayed")
            .and_then(|v| v.to_str().ok()),
        Some("true")
    );
    assert_eq!(first.json(), second.json());
    // 한 번만 되살림
    let restored = app
        .get(&format!("/api/v1/households/{hh}/activities"), Some(&t))
        .await
        .json();
    let n = restored["items"]
        .as_array()
        .unwrap()
        .iter()
        .filter(|a| a["action_type"] == "RESTORED")
        .count();
    assert_eq!(n, 1);
}

// ---------------------------------------------------------------------------
// reset-password

const CODE: &str = "our-home-secret-2026";

#[tokio::test]
async fn reset_password_rehashes_unlocks_and_revokes_tokens() {
    let app = TestApp::with_settings(|s| {
        s.family_registration_code = CODE.into();
        s.rate_limit_enabled = false;
        s.auth_max_failed_attempts = 3;
        s.auth_lockout_minutes = 15;
    })
    .await;
    let reg = app
        .post(
            "/api/v1/auth/register",
            None,
            json!({"username": "mom", "password": "OldPassword!1", "nickname": "엄마", "registration_code": CODE}),
        )
        .await;
    assert_eq!(reg.status, 201, "{}", reg.text());
    let refresh = reg.json()["refresh_token"].as_str().unwrap().to_string();
    // 틀린 비밀번호로 잠금
    for _ in 0..4 {
        app.post(
            "/api/v1/auth/login",
            None,
            json!({"username": "mom", "password": "WrongPass!!"}),
        )
        .await;
    }
    let locked = app
        .post(
            "/api/v1/auth/login",
            None,
            json!({"username": "mom", "password": "OldPassword!1"}),
        )
        .await;
    assert_eq!(locked.status, 429);

    // 규칙 위반·모르는 아이디
    assert!(matches!(
        reset_password(&app.state.db, "mom", "short").await,
        Err(ResetPasswordError::InvalidPassword(_))
    ));
    assert!(matches!(
        reset_password(&app.state.db, "nobody", "NewPassword!2").await,
        Err(ResetPasswordError::UnknownUser)
    ));

    let out = reset_password(&app.state.db, "  MOM ", "NewPassword!2")
        .await
        .unwrap();
    assert_eq!(out.username, "mom");
    assert!(out.revoked_refresh_tokens >= 1);

    // 옛 리프레시 토큰은 못 씀
    let r = app
        .post(
            "/api/v1/auth/refresh",
            None,
            json!({"refresh_token": refresh}),
        )
        .await;
    assert_eq!(r.status, 401);
    // 옛 비밀번호는 안 되고 새 비밀번호는 잠금 없이 바로 됨
    let old = app
        .post(
            "/api/v1/auth/login",
            None,
            json!({"username": "mom", "password": "OldPassword!1"}),
        )
        .await;
    assert_eq!(old.status, 401);
    let new = app
        .post(
            "/api/v1/auth/login",
            None,
            json!({"username": "mom", "password": "NewPassword!2"}),
        )
        .await;
    assert_eq!(new.status, 200, "{}", new.text());
}
