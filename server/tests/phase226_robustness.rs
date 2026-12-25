//! Phase 226 — 월별 통계 DB 집계(동률 규칙·이름 상한), 활동 기록 품목별 인덱스(마이그레이션 0021),
//! 소비 요청 중복 방지 키.

mod common;

use axum::http::Method;
use common::{TestApp, TestResponse};
use fridge_server::db::DbKind;
use fridge_server::params;
use serde_json::{Value, json};

/// → (token, household_id, 첫 번째 flat 보관장소 id)
async fn setup(app: &TestApp) -> (String, i64, i64) {
    let (t, hh) = app.seed_owner_household().await;
    let locs = app
        .get(
            &format!("/api/v1/households/{hh}/locations?format=flat"),
            Some(&t),
        )
        .await
        .json();
    let loc = locs[0]["id"].as_i64().unwrap();
    (t, hh, loc)
}

async fn create_item(app: &TestApp, t: &str, hh: i64, body: Value) -> Value {
    let r = app
        .post(&format!("/api/v1/households/{hh}/items"), Some(t), body)
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    r.json()
}

async fn create_and_discard(app: &TestApp, t: &str, hh: i64, loc: i64, name: &str, cat: &str) {
    let item = create_item(
        app,
        t,
        hh,
        json!({"location_id": loc, "name": name, "category": cat, "quantity": 1, "unit": "개"}),
    )
    .await;
    let id = item["id"].as_i64().unwrap();
    let r = app
        .post_empty(
            &format!("/api/v1/households/{hh}/items/{id}/discard"),
            Some(t),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
}

async fn stats(app: &TestApp, t: &str, hh: i64) -> Value {
    let r = app
        .get(&format!("/api/v1/households/{hh}/items/stats"), Some(t))
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    r.json()
}

// ---------------------------------------------------------------------------
// 월별 통계

/// 폐기 개수가 같은 카테고리가 둘이면 먼저 등록한 품목(가장 작은 id)이 있는 쪽 — 이름순도, 마지막 등록순도 아니다.
#[tokio::test]
async fn monthly_stats_tie_goes_to_category_seen_first() {
    let app = TestApp::new().await;
    let (t, hh, loc) = setup(&app).await;
    for (name, cat) in [
        ("시금치", "FRESH"),
        ("우유", "DAIRY"),
        ("치즈", "DAIRY"),
        ("상추", "FRESH"),
    ] {
        create_and_discard(&app, &t, hh, loc, name, cat).await;
    }
    let s = stats(&app, &t, hh).await;
    assert_eq!(s["consumed_count"], 0);
    assert_eq!(s["discarded_count"], 4);
    assert_eq!(s["consumption_rate_percent"], 0);
    assert_eq!(s["top_discarded_category"], "FRESH");
    // 이름은 최근에 등록한 것부터
    let names: Vec<&str> = s["discarded_items"]
        .as_array()
        .unwrap()
        .iter()
        .map(|n| n["name"].as_str().unwrap())
        .collect();
    assert_eq!(names, ["상추", "치즈", "우유", "시금치"]);
    assert_eq!(s["discarded_items"][1]["category"], "DAIRY");

    // 한쪽이 더 많아지면 동률 규칙과 상관없이 그쪽
    create_and_discard(&app, &t, hh, loc, "요거트", "DAIRY").await;
    let s = stats(&app, &t, hh).await;
    assert_eq!(s["discarded_count"], 5);
    assert_eq!(s["top_discarded_category"], "DAIRY");
}

/// 폐기 품목이 이름 상한(30)을 넘어도 개수는 그대로 세고, 이름만 최근 30개로 자른다.
#[tokio::test]
async fn monthly_stats_counts_all_but_caps_discarded_names() {
    let app = TestApp::new().await;
    let (t, hh, loc) = setup(&app).await;
    for i in 1..=33 {
        create_and_discard(&app, &t, hh, loc, &format!("품목{i:02}"), "FRESH").await;
    }
    let consumed = create_item(
        &app,
        &t,
        hh,
        json!({"location_id": loc, "name": "우유", "category": "DAIRY", "quantity": 1, "unit": "개"}),
    )
    .await;
    let r = app
        .post_empty(
            &format!(
                "/api/v1/households/{hh}/items/{}/consume",
                consumed["id"].as_i64().unwrap()
            ),
            Some(&t),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());

    let s = stats(&app, &t, hh).await;
    assert_eq!(s["consumed_count"], 1);
    assert_eq!(s["discarded_count"], 33);
    assert_eq!(s["consumption_rate_percent"], 3);
    assert_eq!(s["top_discarded_category"], "FRESH");
    let names = s["discarded_items"].as_array().unwrap();
    assert_eq!(names.len(), 30);
    assert_eq!(names[0]["name"], "품목33");
    assert_eq!(names[29]["name"], "품목04");
}

// ---------------------------------------------------------------------------
// 활동 기록 품목별 인덱스

/// 품목 기록 조회(`src/routes/activities.rs`, `src/routes/items/restore.rs`)와 같은 모양의 쿼리.
const ITEM_ACTIVITY_SQL: &str = "SELECT id FROM activity_logs WHERE household_id = $1 \
     AND entity_type = 'ITEM' AND entity_id = $2 ORDER BY id DESC LIMIT 50";

#[tokio::test]
async fn migration_0021_creates_activity_entity_index_and_query_uses_it() {
    let app = TestApp::new().await;
    let (_t, hh, _loc) = setup(&app).await;
    let mut tx = app.state.db.begin().await.unwrap();
    let sql = match tx.kind() {
        DbKind::Sqlite => "SELECT name FROM sqlite_master WHERE type = 'index' AND name = $1",
        DbKind::Postgres => "SELECT indexname AS name FROM pg_indexes WHERE indexname = $1",
    };
    let row = tx
        .fetch_optional(sql, params!["ix_activity_logs_entity"])
        .await
        .unwrap();
    assert!(row.is_some(), "ix_activity_logs_entity is missing");

    let plan: Vec<String> = match tx.kind() {
        DbKind::Sqlite => tx
            .fetch_all(
                &format!("EXPLAIN QUERY PLAN {ITEM_ACTIVITY_SQL}"),
                params![hh, 1_i64],
            )
            .await
            .unwrap()
            .iter()
            .map(|r| r.get::<String>("detail").unwrap())
            .collect(),
        DbKind::Postgres => {
            // 작은 테스트 표에서는 순차 읽기가 더 싸게 잡히므로 끄고, 인덱스를 쓸 수 있는지만 본다.
            tx.execute("SET LOCAL enable_seqscan = off", params![])
                .await
                .unwrap();
            tx.execute("SET LOCAL enable_bitmapscan = off", params![])
                .await
                .unwrap();
            tx.fetch_all(&format!("EXPLAIN {ITEM_ACTIVITY_SQL}"), params![hh, 1_i64])
                .await
                .unwrap()
                .iter()
                .map(|r| r.get::<String>("QUERY PLAN").unwrap())
                .collect()
        }
    };
    tx.commit().await.unwrap();
    let joined = plan.join("\n");
    assert!(
        joined.contains("ix_activity_logs_entity"),
        "item activity plan does not use the index:\n{joined}"
    );
    assert!(
        !joined.contains("TEMP B-TREE") && !joined.contains("Sort"),
        "item activity plan sorts separately:\n{joined}"
    );
    assert_eq!(
        fridge_server::db::migrate::head_revision(),
        // Phase 242: 0022 추천 실행 요약 열
        "0022_add_menu_rec_trace"
    );
}

// ---------------------------------------------------------------------------
// 소비 중복 방지 키

async fn post_key(
    app: &TestApp,
    path: &str,
    token: &str,
    body: Value,
    key: Option<&str>,
) -> TestResponse {
    let headers: Vec<(&str, &str)> = key.map(|k| ("Idempotency-Key", k)).into_iter().collect();
    app.request(Method::POST, path, Some(token), Some(body), &headers)
        .await
}

async fn item_quantity(app: &TestApp, t: &str, hh: i64, id: i64) -> f64 {
    let r = app
        .get(&format!("/api/v1/households/{hh}/items/{id}"), Some(t))
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    r.json()["quantity"].as_f64().unwrap()
}

async fn consumed_activity_count(app: &TestApp, t: &str, hh: i64, id: i64) -> usize {
    let r = app
        .get(
            &format!("/api/v1/households/{hh}/activities?item_id={id}"),
            Some(t),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    r.json()["items"]
        .as_array()
        .unwrap()
        .iter()
        .filter(|a| a["action_type"] != "CREATED")
        .count()
}

fn assert_replay(first: &TestResponse, again: &TestResponse) {
    assert_eq!(again.status, first.status, "{}", again.text());
    assert_eq!(again.bytes, first.bytes);
    assert_eq!(again.headers.get("idempotent-replayed").unwrap(), "true");
    assert!(first.headers.get("idempotent-replayed").is_none());
}

#[tokio::test]
async fn consume_with_key_deducts_once() {
    let app = TestApp::new().await;
    let (t, hh, loc) = setup(&app).await;
    let item = create_item(
        &app,
        &t,
        hh,
        json!({"location_id": loc, "name": "우유", "quantity": 5, "unit": "개"}),
    )
    .await;
    let id = item["id"].as_i64().unwrap();
    let path = format!("/api/v1/households/{hh}/items/{id}/consume");

    // 같은 키 + 같은 본문 → 저장한 응답을 그대로, 수량은 한 번만 빠진다
    let first = post_key(&app, &path, &t, json!({"amount": 1}), Some("consume-1")).await;
    assert_eq!(first.status, 200, "{}", first.text());
    let again = post_key(&app, &path, &t, json!({"amount": 1}), Some("consume-1")).await;
    assert_replay(&first, &again);
    assert_eq!(item_quantity(&app, &t, hh, id).await, 4.0);
    assert_eq!(consumed_activity_count(&app, &t, hh, id).await, 1);

    // 같은 키 + 다른 본문 → 거절, 수량 그대로
    let r = post_key(&app, &path, &t, json!({"amount": 2}), Some("consume-1")).await;
    assert_eq!(r.status, 422, "{}", r.text());
    assert_eq!(r.error_code(), "IDEMPOTENCY_KEY_REUSED");
    assert_eq!(item_quantity(&app, &t, hh, id).await, 4.0);

    // 새 키는 새 요청
    let r = post_key(&app, &path, &t, json!({"amount": 1}), Some("consume-2")).await;
    assert_eq!(r.status, 200, "{}", r.text());
    assert!(r.headers.get("idempotent-replayed").is_none());
    assert_eq!(item_quantity(&app, &t, hh, id).await, 3.0);

    // 키가 없으면 지금과 같이 보낼 때마다 빠진다
    for expected in [2.0, 1.0] {
        let r = post_key(&app, &path, &t, json!({"amount": 1}), None).await;
        assert_eq!(r.status, 200, "{}", r.text());
        assert!(r.headers.get("idempotent-replayed").is_none());
        assert_eq!(item_quantity(&app, &t, hh, id).await, expected);
    }
}

#[tokio::test]
async fn lot_consume_with_key_deducts_once() {
    let app = TestApp::new().await;
    let (t, hh, loc) = setup(&app).await;
    let item = create_item(
        &app,
        &t,
        hh,
        json!({
            "location_id": loc, "name": "계란", "unit": "개",
            "lots": [{"quantity": 4}, {"quantity": 2}]
        }),
    )
    .await;
    let id = item["id"].as_i64().unwrap();
    let lot_id = item["lots"][0]["id"].as_i64().unwrap();
    let path = format!("/api/v1/households/{hh}/items/{id}/lots/{lot_id}/consume");

    let first = post_key(&app, &path, &t, json!({"amount": 1}), Some("lot-1")).await;
    assert_eq!(first.status, 200, "{}", first.text());
    let again = post_key(&app, &path, &t, json!({"amount": 1}), Some("lot-1")).await;
    assert_replay(&first, &again);
    assert_eq!(item_quantity(&app, &t, hh, id).await, 5.0);

    let r = post_key(&app, &path, &t, json!({"amount": 3}), Some("lot-1")).await;
    assert_eq!(r.status, 422, "{}", r.text());
    assert_eq!(r.error_code(), "IDEMPOTENCY_KEY_REUSED");

    // 같은 키라도 다른 경로 틀(품목 기준 소비)은 범위가 달라 따로 처리된다
    let item_path = format!("/api/v1/households/{hh}/items/{id}/consume");
    let r = post_key(&app, &item_path, &t, json!({"amount": 1}), Some("lot-1")).await;
    assert_eq!(r.status, 200, "{}", r.text());
    assert!(r.headers.get("idempotent-replayed").is_none());
    assert_eq!(item_quantity(&app, &t, hh, id).await, 4.0);

    let r = post_key(&app, &path, &t, json!({"amount": 1}), None).await;
    assert_eq!(r.status, 200, "{}", r.text());
    assert_eq!(item_quantity(&app, &t, hh, id).await, 3.0);
}
