//! Phase 137 — 시간 초과 뒤 다시 시도해도 한 번만: 생성 요청 중복 방지 키(`Idempotency-Key`),
//! AI 추천 진행 중 작업 재사용.

mod common;

use axum::http::Method;
use chrono::Duration;
use common::{TestApp, TestResponse};
use fridge_server::idempotency::{IDEMPOTENCY_CLEANUP_BATCH, cleanup_expired_idempotency_keys};
use fridge_server::params;
use fridge_server::time::utc_now;
use serde_json::{Value, json};
use sha2::{Digest, Sha256};

async fn post_key(app: &TestApp, path: &str, token: &str, body: Value, key: &str) -> TestResponse {
    app.request(
        Method::POST,
        path,
        Some(token),
        Some(body),
        &[("Idempotency-Key", key)],
    )
    .await
}

async fn exec(app: &TestApp, sql: &str, p: Vec<fridge_server::db::Value>) -> u64 {
    let mut tx = app.state.db.begin().await.unwrap();
    let n = tx.execute(sql, p).await.unwrap();
    tx.commit().await.unwrap();
    n
}

async fn count(app: &TestApp, sql: &str, p: Vec<fridge_server::db::Value>) -> i64 {
    let mut tx = app.state.db.begin().await.unwrap();
    let n = tx.scalar_i64(sql, p).await.unwrap();
    tx.commit().await.unwrap();
    n
}

async fn key_rows(app: &TestApp) -> i64 {
    count(app, "SELECT COUNT(*) FROM idempotency_keys", params![]).await
}

async fn item_count(app: &TestApp, hh: i64) -> i64 {
    count(
        app,
        "SELECT COUNT(*) FROM items WHERE household_id = $1",
        params![hh],
    )
    .await
}

fn assert_replay(first: &TestResponse, again: &TestResponse) {
    assert_eq!(again.status, first.status, "{}", again.text());
    assert_eq!(again.bytes, first.bytes);
    assert_eq!(
        again.headers.get("content-type"),
        first.headers.get("content-type")
    );
    assert_eq!(again.headers.get("idempotent-replayed").unwrap(), "true");
    assert!(first.headers.get("idempotent-replayed").is_none());
}

fn with_loc(mut v: Value, loc: i64) -> Value {
    v["location_id"] = json!(loc);
    v
}

async fn first_location(app: &TestApp, hh: i64) -> i64 {
    count(
        app,
        "SELECT MIN(id) FROM storage_locations WHERE household_id = $1",
        params![hh],
    )
    .await
}

fn hash(path: &str, body: &Value) -> String {
    let mut h = Sha256::new();
    h.update(path.as_bytes());
    h.update(b"\n");
    h.update(body.to_string().as_bytes());
    hex::encode(h.finalize())
}

#[tokio::test]
async fn same_key_creates_once_and_replays_on_all_target_routes() {
    let app = TestApp::new().await;
    let (t, hh) = app.setup_household().await;
    let loc = first_location(&app, hh).await;
    let items = format!("/api/v1/households/{hh}/items");
    let before = item_count(&app, hh).await;

    // 품목 등록
    let body = with_loc(json!({"name": "우유", "quantity": 2, "unit": "개"}), loc);
    let first = post_key(&app, &items, &t, body.clone(), "item-1").await;
    assert_eq!(first.status, 201, "{}", first.text());
    let again = post_key(&app, &items, &t, body.clone(), "item-1").await;
    assert_replay(&first, &again);
    assert_eq!(item_count(&app, hh).await, before + 1);
    let item_id = first.json()["id"].as_i64().unwrap();

    // 묶음 추가
    let lots = format!("{items}/{item_id}/lots");
    let lot_body = json!({"quantity": 3});
    let first = post_key(&app, &lots, &t, lot_body.clone(), "lot-1").await;
    assert_eq!(first.status, 201, "{}", first.text());
    let again = post_key(&app, &lots, &t, lot_body.clone(), "lot-1").await;
    assert_replay(&first, &again);
    let lot_count = |v: &Value| v["lot_count"].as_i64().unwrap();
    let detail = app
        .get(&format!("{items}/{item_id}"), Some(&t))
        .await
        .json();
    assert_eq!(lot_count(&detail), 2);

    // 묶음 일부 개봉(분할)
    let lot_id = detail["lots"]
        .as_array()
        .unwrap()
        .iter()
        .find(|l| l["quantity"] == json!(3.0))
        .unwrap()["id"]
        .as_i64()
        .unwrap();
    let open = format!("{items}/{item_id}/lots/{lot_id}/open");
    let first = post_key(&app, &open, &t, json!({"quantity": 1}), "open-1").await;
    assert_eq!(first.status, 200, "{}", first.text());
    let again = post_key(&app, &open, &t, json!({"quantity": 1}), "open-1").await;
    assert_replay(&first, &again);
    let detail = app
        .get(&format!("{items}/{item_id}"), Some(&t))
        .await
        .json();
    assert_eq!(lot_count(&detail), 3);

    // 장보기 추가
    let shopping = format!("/api/v1/households/{hh}/shopping-items");
    let first = post_key(&app, &shopping, &t, json!({"name": "두부"}), "shop-1").await;
    assert_eq!(first.status, 201, "{}", first.text());
    let again = post_key(&app, &shopping, &t, json!({"name": "두부"}), "shop-1").await;
    assert_replay(&first, &again);
    let list = app.get(&shopping, Some(&t)).await.json();
    assert_eq!(list.as_array().unwrap().len(), 1);

    // 장소 추가
    let locations = format!("/api/v1/households/{hh}/locations");
    let loc_body = json!({"name": "김치냉장고", "storage_type": "FRIDGE"});
    let loc_before = count(
        &app,
        "SELECT COUNT(*) FROM storage_locations WHERE household_id = $1",
        params![hh],
    )
    .await;
    let first = post_key(&app, &locations, &t, loc_body.clone(), "loc-1").await;
    assert_eq!(first.status, 201, "{}", first.text());
    let again = post_key(&app, &locations, &t, loc_body.clone(), "loc-1").await;
    assert_replay(&first, &again);
    let loc_after = count(
        &app,
        "SELECT COUNT(*) FROM storage_locations WHERE household_id = $1",
        params![hh],
    )
    .await;
    assert_eq!(loc_after, loc_before + 1);

    // 같은 키라도 경로(범위)가 다르면 따로 — 키 5개 저장
    assert_eq!(key_rows(&app).await, 5);
    let r = post_key(&app, &shopping, &t, json!({"name": "콩나물"}), "item-1").await;
    assert_eq!(r.status, 201, "{}", r.text());
    assert!(r.headers.get("idempotent-replayed").is_none());
}

#[tokio::test]
async fn different_request_with_same_key_is_rejected() {
    let app = TestApp::new().await;
    let (t, hh) = app.setup_household().await;
    let loc = first_location(&app, hh).await;
    let items = format!("/api/v1/households/{hh}/items");
    let r = post_key(
        &app,
        &items,
        &t,
        with_loc(json!({"name": "우유", "quantity": 1}), loc),
        "k",
    )
    .await;
    assert_eq!(r.status, 201);
    let before = item_count(&app, hh).await;
    let r = post_key(
        &app,
        &items,
        &t,
        with_loc(json!({"name": "우유", "quantity": 2}), loc),
        "k",
    )
    .await;
    assert_eq!(r.status, 422, "{}", r.text());
    assert_eq!(r.error_code(), "IDEMPOTENCY_KEY_REUSED");
    assert_eq!(item_count(&app, hh).await, before);

    // 같은 본문이라도 다른 가구 경로면 다른 요청
    let other = app
        .post(
            "/api/v1/households",
            Some(&t),
            json!({"name": "본가", "create_default_locations": true}),
        )
        .await
        .json()["id"]
        .as_i64()
        .unwrap();
    let r = post_key(
        &app,
        &format!("/api/v1/households/{other}/items"),
        &t,
        json!({"name": "우유", "quantity": 1}),
        "k",
    )
    .await;
    assert_eq!(r.status, 422);
    assert_eq!(r.error_code(), "IDEMPOTENCY_KEY_REUSED");

    // 다른 사용자는 같은 키를 따로 씀
    let (_, t2) = app.seed_user("지수", None).await;
    let hh2 = app
        .post(
            "/api/v1/households",
            Some(&t2),
            json!({"name": "지수네", "create_default_locations": true}),
        )
        .await
        .json()["id"]
        .as_i64()
        .unwrap();
    let loc2 = first_location(&app, hh2).await;
    let r = post_key(
        &app,
        &format!("/api/v1/households/{hh2}/items"),
        &t2,
        with_loc(json!({"name": "우유", "quantity": 1}), loc2),
        "k",
    )
    .await;
    assert_eq!(r.status, 201, "{}", r.text());
    assert!(r.headers.get("idempotent-replayed").is_none());
}

#[tokio::test]
async fn without_header_or_auth_behaviour_is_unchanged() {
    let app = TestApp::new().await;
    let (t, hh) = app.setup_household().await;
    let loc = first_location(&app, hh).await;
    let items = format!("/api/v1/households/{hh}/items");
    let before = item_count(&app, hh).await;
    for _ in 0..2 {
        let r = app
            .post(&items, Some(&t), with_loc(json!({"name": "계란"}), loc))
            .await;
        assert_eq!(r.status, 201);
        assert!(r.headers.get("idempotent-replayed").is_none());
    }
    assert_eq!(item_count(&app, hh).await, before + 2);
    assert_eq!(key_rows(&app).await, 0);

    // 토큰 없이 키만 → 지금처럼 401, 키 저장 없음
    let r = app
        .request(
            Method::POST,
            &items,
            None,
            Some(json!({"name": "계란"})),
            &[("Idempotency-Key", "abc")],
        )
        .await;
    assert_eq!(r.status, 401);
    assert_eq!(key_rows(&app).await, 0);

    // 대상이 아닌 경로·메서드는 키를 무시 (잘못된 키여도)
    let r = app
        .request(
            Method::GET,
            &items,
            Some(&t),
            None,
            &[("Idempotency-Key", "bad key!")],
        )
        .await;
    assert_eq!(r.status, 200);
    let r = app
        .request(
            Method::POST,
            &format!("{items}/photo-upload-url"),
            Some(&t),
            Some(json!({"detail_size_bytes": 10, "thumb_size_bytes": 10})),
            &[("Idempotency-Key", "bad key!")],
        )
        .await;
    assert_ne!(r.status, 422, "{}", r.text());
    assert_eq!(key_rows(&app).await, 0);
}

#[tokio::test]
async fn invalid_key_is_422() {
    let app = TestApp::new().await;
    let (t, hh) = app.setup_household().await;
    let loc = first_location(&app, hh).await;
    let items = format!("/api/v1/households/{hh}/items");
    let before = item_count(&app, hh).await;
    let long = "a".repeat(129);
    for key in ["bad key", "a.b", "a/b", long.as_str()] {
        let r = post_key(&app, &items, &t, json!({"name": "계란"}), key).await;
        assert_eq!(r.status, 422, "{key}: {}", r.text());
        assert_eq!(
            r.json()["detail"][0]["loc"],
            json!(["header", "Idempotency-Key"])
        );
    }
    assert_eq!(item_count(&app, hh).await, before);
    let max = "Z".repeat(128);
    let r = post_key(
        &app,
        &items,
        &t,
        with_loc(json!({"name": "계란"}), loc),
        &max,
    )
    .await;
    assert_eq!(r.status, 201);
}

#[tokio::test]
async fn failed_first_request_can_be_retried_with_same_key() {
    let app = TestApp::new().await;
    let (t, hh) = app.setup_household().await;
    let loc = first_location(&app, hh).await;
    let items = format!("/api/v1/households/{hh}/items");
    let before = item_count(&app, hh).await;
    let r = post_key(&app, &items, &t, json!({"quantity": 1}), "retry-1").await;
    assert_eq!(r.status, 422, "{}", r.text());
    assert_eq!(key_rows(&app).await, 0);
    let fixed = with_loc(json!({"name": "두유", "quantity": 1}), loc);
    let first = post_key(&app, &items, &t, fixed.clone(), "retry-1").await;
    assert_eq!(first.status, 201, "{}", first.text());
    assert!(first.headers.get("idempotent-replayed").is_none());
    let again = post_key(&app, &items, &t, fixed, "retry-1").await;
    assert_replay(&first, &again);
    assert_eq!(item_count(&app, hh).await, before + 1);

    // 업무 오류(404)도 저장하지 않음
    let r = post_key(
        &app,
        &format!("{items}/999999/lots"),
        &t,
        json!({"quantity": 1}),
        "missing",
    )
    .await;
    assert_eq!(r.status, 404);
    assert_eq!(key_rows(&app).await, 1);
}

#[tokio::test]
async fn pending_key_returns_in_progress_and_abandoned_key_reexecutes() {
    let app = TestApp::new().await;
    let (t, hh) = app.setup_household().await;
    let loc = first_location(&app, hh).await;
    let uid = count(&app, "SELECT MIN(id) FROM users", params![]).await;
    let items = format!("/api/v1/households/{hh}/items");
    let body = with_loc(json!({"name": "치즈"}), loc);
    let scope = "POST /households/{household_id}/items";
    exec(
        &app,
        "INSERT INTO idempotency_keys (user_id, scope, idempotency_key, request_hash, created_at) \
         VALUES ($1, $2, $3, $4, $5)",
        params![uid, scope, "pending", hash(&items, &body), utc_now()],
    )
    .await;
    let before = item_count(&app, hh).await;
    let r = post_key(&app, &items, &t, body.clone(), "pending").await;
    assert_eq!(r.status, 409, "{}", r.text());
    assert_eq!(r.error_code(), "IDEMPOTENCY_IN_PROGRESS");
    // 처리 중이어도 본문이 다르면 422
    let r = post_key(
        &app,
        &items,
        &t,
        with_loc(json!({"name": "버터"}), loc),
        "pending",
    )
    .await;
    assert_eq!(r.status, 422);
    assert_eq!(r.error_code(), "IDEMPOTENCY_KEY_REUSED");
    assert_eq!(item_count(&app, hh).await, before);

    // 처리 중으로 5분 넘게 남은 행은 비정상 종료로 보고 다시 실행
    exec(
        &app,
        "UPDATE idempotency_keys SET created_at = $1",
        params![utc_now() - Duration::minutes(10)],
    )
    .await;
    let first = post_key(&app, &items, &t, body.clone(), "pending").await;
    assert_eq!(first.status, 201, "{}", first.text());
    let again = post_key(&app, &items, &t, body, "pending").await;
    assert_replay(&first, &again);
    assert_eq!(item_count(&app, hh).await, before + 1);
    assert_eq!(key_rows(&app).await, 1);
}

#[tokio::test]
async fn expired_keys_are_cleaned_and_not_replayed() {
    let app = TestApp::new().await;
    let (t, hh) = app.setup_household().await;
    let loc = first_location(&app, hh).await;
    let items = format!("/api/v1/households/{hh}/items");
    let body = with_loc(json!({"name": "요거트"}), loc);
    let r = post_key(&app, &items, &t, body.clone(), "old").await;
    assert_eq!(r.status, 201);
    let before = item_count(&app, hh).await;

    // 보존 시간(24시간)이 지나면 다시 오는 같은 키는 새 요청
    exec(
        &app,
        "UPDATE idempotency_keys SET created_at = $1",
        params![utc_now() - Duration::hours(25)],
    )
    .await;
    let r = post_key(&app, &items, &t, body.clone(), "old").await;
    assert_eq!(r.status, 201);
    assert!(r.headers.get("idempotent-replayed").is_none());
    assert_eq!(item_count(&app, hh).await, before + 1);
    assert_eq!(key_rows(&app).await, 1);

    // 정리: 오래된 행만 묶음으로 삭제
    let uid = count(&app, "SELECT MIN(id) FROM users", params![]).await;
    let old = utc_now() - Duration::hours(30);
    let n_old = IDEMPOTENCY_CLEANUP_BATCH + 3;
    for i in 0..n_old {
        exec(
            &app,
            "INSERT INTO idempotency_keys (user_id, scope, idempotency_key, request_hash, status_code, \
             response_body, created_at, completed_at) VALUES ($1, 'POST /x', $2, 'h', 201, '{}', $3, $3)",
            params![uid, format!("k{i}"), old],
        )
        .await;
    }
    assert_eq!(
        cleanup_expired_idempotency_keys(&app.state.db, 0)
            .await
            .unwrap(),
        0
    );
    assert_eq!(key_rows(&app).await, n_old + 1);
    let n = cleanup_expired_idempotency_keys(&app.state.db, 24)
        .await
        .unwrap();
    assert_eq!(n, n_old as u64);
    assert_eq!(key_rows(&app).await, 1);

    // 주기 정리 작업에도 포함 (설정 기본 24시간)
    assert_eq!(app.state.settings.idempotency_key_retention_hours, 24);
    exec(
        &app,
        "UPDATE idempotency_keys SET created_at = $1",
        params![old],
    )
    .await;
    fridge_server::jobs::run_cleanup_once(&app.state).await;
    assert_eq!(key_rows(&app).await, 0);
}

// ---------------------------------------------------------------------------
// AI 추천 진행 중 작업 재사용

fn ai_settings(s: &mut fridge_server::config::Settings) {
    s.ai_menu_mode = "stub".into();
    s.ai_menu_daily_limit_per_household = 1;
    s.rate_limit_enabled = false;
}

async fn insert_running(app: &TestApp, hh: i64, uid: i64, minutes_ago: i64) -> i64 {
    let mut tx = app.state.db.begin().await.unwrap();
    let id = tx
        .insert_returning_id(
            "INSERT INTO menu_recommendations (household_id, requested_by, request_context_json, result_json, \
             model_name, created_at, status, progress_stage) \
             VALUES ($1, $2, '{}', '{}', 'gpt-5.6-luna', $3, 'RUNNING', '분석 중') RETURNING id",
            params![hh, uid, utc_now() - Duration::minutes(minutes_ago)],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    id
}

#[tokio::test]
async fn ai_recommendation_reuses_running_job_without_counting_twice() {
    let app = TestApp::with_settings(ai_settings).await;
    let (uid, t) = app.seed_user("민지", None).await;
    let hh = app.seed_household(uid, "민지네").await;
    let url = format!("/api/v1/households/{hh}/menu-recommendations");
    let running = insert_running(&app, hh, uid, 1).await;

    let r = app
        .post(&format!("{url}?async_mode=true"), Some(&t), json!({}))
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    assert_eq!(r.headers.get("ai-job-reused").unwrap(), "true");
    let v = r.json();
    assert_eq!(v["id"], running);
    assert_eq!(v["status"], "RUNNING");
    // Phase 186: 본인이 다시 보낸 요청이면 표시가 없다
    assert!(v.get("shared_from_other_member").is_none());
    assert_eq!(v["requested_by_nickname"], "민지");
    assert!(v.get("menus").is_some() && v.get("usage_summary").is_some());
    let jobs = count(
        &app,
        "SELECT COUNT(*) FROM menu_recommendations WHERE household_id = $1",
        params![hh],
    )
    .await;
    assert_eq!(jobs, 1);
    let st = app.get(&format!("{url}/status"), Some(&t)).await.json();
    assert_eq!(st["used_today"], 1);

    // 다른 가구의 진행 중 작업은 재사용하지 않음
    let (uid2, t2) = app.seed_user("현우", None).await;
    let hh2 = app.seed_household(uid2, "현우네").await;
    let r = app
        .post(
            &format!("/api/v1/households/{hh2}/menu-recommendations?async_mode=true"),
            Some(&t2),
            json!({}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    assert!(r.headers.get("ai-job-reused").is_none());
    assert_ne!(r.json()["id"], running);
}

#[tokio::test]
async fn ai_recommendation_stale_running_job_is_not_reused() {
    let app = TestApp::with_settings(ai_settings).await;
    let (uid, t) = app.seed_user("서연", None).await;
    let hh = app.seed_household(uid, "서연네").await;
    let url = format!("/api/v1/households/{hh}/menu-recommendations");
    let stale = insert_running(&app, hh, uid, 6).await;
    let r = app
        .post(&format!("{url}?async_mode=true"), Some(&t), json!({}))
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    assert!(r.headers.get("ai-job-reused").is_none());
    let v = r.json();
    assert_ne!(v["id"], stale);
    let stale_status = count(
        &app,
        "SELECT COUNT(*) FROM menu_recommendations WHERE id = $1 AND status = 'FAILED'",
        params![stale],
    )
    .await;
    assert_eq!(stale_status, 1);

    // 동기 요청은 재사용하지 않음(지금과 같음): 방금 만든 작업이 끝난 뒤 하루 한도 1회 → 429
    for _ in 0..100 {
        let d = app
            .get(&format!("{url}/{}", v["id"]), Some(&t))
            .await
            .json();
        if d["status"] != "RUNNING" {
            break;
        }
        tokio::time::sleep(std::time::Duration::from_millis(50)).await;
    }
    let r = app.post(&url, Some(&t), json!({})).await;
    assert_eq!(r.status, 429, "{}", r.text());
}

#[tokio::test]
async fn concurrent_duplicates_create_one_item() {
    let app = TestApp::new().await;
    let (t, hh) = app.setup_household().await;
    let loc = first_location(&app, hh).await;
    let items = format!("/api/v1/households/{hh}/items");
    let before = item_count(&app, hh).await;
    let body = with_loc(json!({"name": "동시 우유"}), loc);
    let reqs = (0..4).map(|_| post_key(&app, &items, &t, body.clone(), "same"));
    let results = futures::future::join_all(reqs).await;
    for r in &results {
        assert!(r.status == 201 || r.status == 409, "{}", r.text());
        if r.status == 409 {
            assert_eq!(r.error_code(), "IDEMPOTENCY_IN_PROGRESS");
        }
    }
    assert!(results.iter().any(|r| r.status == 201));
    assert_eq!(item_count(&app, hh).await, before + 1);
}

/// Phase 186: 다른 가족이 진행 중인 추천을 대신 받으면 응답에 표시한다(이번 요청의 조건은 쓰이지 않았음).
#[tokio::test]
async fn reusing_another_members_running_job_is_marked() {
    let app = TestApp::with_settings(ai_settings).await;
    let (uid, _t) = app.seed_user("민지", None).await;
    let hh = app.seed_household(uid, "민지네").await;
    let (partner, partner_token) = app.seed_user("준호", None).await;
    app.seed_member(hh, partner).await;
    let running = insert_running(&app, hh, uid, 1).await;

    let r = app
        .post(
            &format!("/api/v1/households/{hh}/menu-recommendations?async_mode=true"),
            Some(&partner_token),
            json!({"servings": 4}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    assert_eq!(r.headers.get("ai-job-reused").unwrap(), "true");
    let v = r.json();
    assert_eq!(v["id"], running);
    assert_eq!(v["shared_from_other_member"], true);
}
