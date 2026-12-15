//! Phase 91 — 문자열 NUL 거절, 장보기 수정 덮어쓰기·삭제 기록, 초대 참여 재확인, 가구·장보기 수 상한.

mod common;

use common::{TestApp, TestResponse};
use fridge_server::params;
use fridge_server::routes::households::MAX_HOUSEHOLDS_PER_USER;
use fridge_server::routes::shopping_items::MAX_SHOPPING_ITEMS_PER_HOUSEHOLD;
use fridge_server::services::household_lock::{HouseholdLockScope, lock_household};
use serde_json::{Value, json};

fn assert_nul_rejected(r: &TestResponse, loc: Value) {
    assert_eq!(r.status, 422, "{}", r.text());
    let body = r.json();
    let d = &body["detail"][0];
    assert_eq!(d["type"], "string_pattern_mismatch", "{body}");
    assert_eq!(d["loc"], loc, "{body}");
}

async fn count(app: &TestApp, sql: &str, id: i64) -> i64 {
    let mut tx = app.state.db.begin().await.unwrap();
    let n = tx.scalar_i64(sql, params![id]).await.unwrap();
    tx.commit().await.unwrap();
    n
}

/// 본문·쿼리 문자열에 NUL(`\u0000`)이 있으면 어느 엔드포인트든 `500` 대신 `422` 이고 저장하지 않는다.
#[tokio::test]
async fn nul_characters_are_rejected_with_422() {
    let app = TestApp::with_settings(|s| s.rate_limit_enabled = false).await;
    let (t, hh) = app.setup_household().await;
    let nul = "우유\u{0}1L";

    let cases: Vec<(String, Value, Value)> = vec![
        (
            format!("/api/v1/households/{hh}/shopping-items"),
            json!({"name": nul}),
            json!(["body", "name"]),
        ),
        (
            format!("/api/v1/households/{hh}/shopping-items"),
            json!({"name": "우유", "memo": nul}),
            json!(["body", "memo"]),
        ),
        (
            format!("/api/v1/households/{hh}/items"),
            json!({"name": nul, "location_id": 1}),
            json!(["body", "name"]),
        ),
        (
            format!("/api/v1/households/{hh}/locations"),
            json!({"name": nul}),
            json!(["body", "name"]),
        ),
        (
            format!("/api/v1/households/{hh}/categories"),
            json!({"name": nul}),
            json!(["body", "name"]),
        ),
        (
            "/api/v1/households".to_string(),
            json!({"name": nul}),
            json!(["body", "name"]),
        ),
        (
            "/api/v1/households/join".to_string(),
            json!({"code": "AB\u{0}CD"}),
            json!(["body", "code"]),
        ),
        (
            "/api/v1/feedback".to_string(),
            json!({"title": "제목", "content": nul}),
            json!(["body", "content"]),
        ),
        (
            "/api/v1/diagnostics/reports".to_string(),
            json!({"app_version": "0.1.91", "payload_text": "ok", "device_model": nul}),
            json!(["body", "device_model"]),
        ),
        (
            "/api/v1/auth/register".to_string(),
            json!({"username": "nul_user", "password": "password123", "nickname": nul, "registration_code": "x"}),
            json!(["body", "nickname"]),
        ),
        // 배열 안·객체 키도 위치를 알려 준다
        (
            format!("/api/v1/households/{hh}/shopping-items/move-to-inventory"),
            json!({"items": [{"shopping_item_id": 1, "location_id": 1, "expiry_type": nul}]}),
            json!(["body", "items", 0, "expiry_type"]),
        ),
    ];
    for (url, body, loc) in cases {
        let r = app.post(&url, Some(&t), body).await;
        assert_nul_rejected(&r, loc);
    }

    let r = app
        .patch("/api/v1/users/me", Some(&t), json!({"nickname": nul}))
        .await;
    assert_nul_rejected(&r, json!(["body", "nickname"]));
    let r = app
        .patch(
            &format!("/api/v1/households/{hh}"),
            Some(&t),
            json!({"name": nul}),
        )
        .await;
    assert_nul_rejected(&r, json!(["body", "name"]));

    let created = app
        .post(
            &format!("/api/v1/households/{hh}/shopping-items"),
            Some(&t),
            json!({"name": "우유"}),
        )
        .await;
    assert_eq!(created.status, 201, "{}", created.text());
    let sid = created.json()["id"].as_i64().unwrap();
    let r = app
        .patch(
            &format!("/api/v1/households/{hh}/shopping-items/{sid}"),
            Some(&t),
            json!({"memo": nul}),
        )
        .await;
    assert_nul_rejected(&r, json!(["body", "memo"]));

    // 쿼리 문자열의 `%00`
    let r = app
        .get(&format!("/api/v1/households/{hh}/items?q=a%00b"), Some(&t))
        .await;
    assert_nul_rejected(&r, json!(["query", "q"]));

    // 실패한 요청은 아무것도 남기지 않는다 (위에서 만든 장보기 1개만)
    assert_eq!(
        count(
            &app,
            "SELECT COUNT(*) FROM shopping_items WHERE household_id = $1",
            hh
        )
        .await,
        1
    );
    let r = app
        .get(&format!("/api/v1/households/{hh}/shopping-items"), Some(&t))
        .await;
    assert_eq!(r.json()[0]["memo"], Value::Null);
}

/// 같은 장보기 항목을 두 번 지우면 두 번째는 `404` 이고 `DELETED` 기록은 하나만 남는다.
#[tokio::test]
async fn deleting_shopping_item_twice_records_once() {
    let app = TestApp::new().await;
    let (t, hh) = app.seed_owner_household().await;
    let r = app
        .post(
            &format!("/api/v1/households/{hh}/shopping-items"),
            Some(&t),
            json!({"name": "두부"}),
        )
        .await;
    assert_eq!(r.status, 201);
    let sid = r.json()["id"].as_i64().unwrap();
    let url = format!("/api/v1/households/{hh}/shopping-items/{sid}");
    assert_eq!(app.delete(&url, Some(&t)).await.status, 204);
    let again = app.delete(&url, Some(&t)).await;
    assert_eq!(again.status, 404, "{}", again.text());
    assert_eq!(again.error_code(), "SHOPPING_ITEM_NOT_FOUND");

    let mut tx = app.state.db.begin().await.unwrap();
    let rows = tx
        .fetch_all(
            "SELECT entity_id, detail_json FROM activity_logs \
             WHERE household_id = $1 AND entity_type = 'SHOPPING_ITEM' AND action_type = 'DELETED'",
            params![hh],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    assert_eq!(rows.len(), 1);
    assert_eq!(rows[0].get::<i64>("entity_id").unwrap(), sid);
    assert!(
        rows[0]
            .get::<String>("detail_json")
            .unwrap()
            .contains("두부")
    );

    // 다른 가구의 항목은 지우지 못하고 기록도 남지 않는다
    let (other_uid, other_t) = app.seed_user("남", None).await;
    let other_hh = app.seed_household(other_uid, "남의 집").await;
    let r = app
        .post(
            &format!("/api/v1/households/{other_hh}/shopping-items"),
            Some(&other_t),
            json!({"name": "남의 우유"}),
        )
        .await;
    let other_sid = r.json()["id"].as_i64().unwrap();
    let r = app
        .delete(
            &format!("/api/v1/households/{hh}/shopping-items/{other_sid}"),
            Some(&t),
        )
        .await;
    assert_eq!(r.status, 404);
    assert_eq!(
        count(
            &app,
            "SELECT COUNT(*) FROM shopping_items WHERE id = $1",
            other_sid
        )
        .await,
        1
    );
}

/// 장보기 수정은 보낸 필드만 바꾸고 다른 사람이 먼저 바꾼 값(구매 체크·메모)을 되돌리지 않는다.
#[tokio::test]
async fn shopping_patch_keeps_other_fields() {
    let app = TestApp::new().await;
    let (t, hh) = app.seed_owner_household().await;
    let r = app
        .post(
            &format!("/api/v1/households/{hh}/shopping-items"),
            Some(&t),
            json!({"name": "계란", "category": "DAIRY", "quantity": 2, "unit": "판", "memo": "큰 것"}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    let sid = r.json()["id"].as_i64().unwrap();
    let url = format!("/api/v1/households/{hh}/shopping-items/{sid}");

    let r = app
        .patch(&url, Some(&t), json!({"is_purchased": true}))
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let r = app.patch(&url, Some(&t), json!({"quantity": 3})).await;
    assert_eq!(r.status, 200, "{}", r.text());
    let body = r.json();
    assert_eq!(body["name"], "계란");
    assert_eq!(body["category"], "DAIRY");
    assert_eq!(body["quantity"], 3.0);
    assert_eq!(body["unit"], "판");
    assert_eq!(body["memo"], "큰 것");
    assert_eq!(body["is_purchased"], true);

    let r = app.patch(&url, Some(&t), json!({"memo": "작은 것"})).await;
    let body = r.json();
    assert_eq!(body["memo"], "작은 것");
    assert_eq!(body["quantity"], 3.0);
    assert_eq!(body["is_purchased"], true);

    // 없는 항목 수정은 `404`
    let r = app
        .patch(
            &format!("/api/v1/households/{hh}/shopping-items/999999"),
            Some(&t),
            json!({"quantity": 1}),
        )
        .await;
    assert_eq!(r.status, 404);
}

/// PostgreSQL: 다른 트랜잭션이 장보기 행을 잠그고 구매 체크를 바꾸는 동안 들어온 수정은 기다렸다가
/// 바뀐 값을 읽어 계산하므로 구매 체크를 되돌리지 않는다. 카테고리 삭제(배타 잠금) 중 수정도 기다린 뒤
/// 옮겨진 카테고리를 본다.
#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
async fn shopping_patch_waits_for_concurrent_writers() {
    let app = TestApp::new().await;
    let (t, hh) = app.seed_owner_household().await;
    let r = app
        .post(
            &format!("/api/v1/households/{hh}/shopping-items"),
            Some(&t),
            json!({"name": "사과", "category": "FRESH"}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    let sid = r.json()["id"].as_i64().unwrap();
    let url = format!("/api/v1/households/{hh}/shopping-items/{sid}");

    // 1) 다른 요청이 행을 바꾸는 중 (PostgreSQL 은 행 잠금, SQLite 는 쓰기 트랜잭션 직렬화)
    let mut holder = app.state.db.begin().await.unwrap();
    holder
        .execute(
            "UPDATE shopping_items SET is_purchased = $1, memo = $2 WHERE id = $3",
            params![true, "먼저 바꿈", sid],
        )
        .await
        .unwrap();
    let patch = app.patch(&url, Some(&t), json!({"quantity": 4}));
    let release = async {
        tokio::time::sleep(std::time::Duration::from_millis(300)).await;
        holder.commit().await.unwrap();
    };
    let (r, ()) = tokio::join!(patch, release);
    assert_eq!(r.status, 200, "{}", r.text());
    let body = r.json();
    assert_eq!(body["quantity"], 4.0);
    assert_eq!(body["is_purchased"], true);
    assert_eq!(body["memo"], "먼저 바꿈");

    // 2) 카테고리 삭제(배타 잠금 + 장보기 카테고리 옮기기) 중 들어온 수정
    let mut holder = app.state.db.begin().await.unwrap();
    lock_household(&mut holder, hh, HouseholdLockScope::Categories)
        .await
        .unwrap();
    holder
        .execute(
            "UPDATE shopping_items SET category = 'ETC' WHERE household_id = $1 AND category = 'FRESH'",
            params![hh],
        )
        .await
        .unwrap();
    holder
        .execute(
            "DELETE FROM household_categories WHERE household_id = $1 AND code = 'FRESH'",
            params![hh],
        )
        .await
        .unwrap();
    let patch = app.patch(&url, Some(&t), json!({"unit": "봉지"}));
    let release = async {
        tokio::time::sleep(std::time::Duration::from_millis(300)).await;
        holder.commit().await.unwrap();
    };
    let (r, ()) = tokio::join!(patch, release);
    assert_eq!(r.status, 200, "{}", r.text());
    assert_eq!(
        r.json()["category"],
        "ETC",
        "삭제된 카테고리를 되살리면 안 됨"
    );
    assert_eq!(r.json()["unit"], "봉지");
}

async fn create_invite(app: &TestApp, owner: &str, hh: i64) -> String {
    let r = app
        .post(
            &format!("/api/v1/households/{hh}/invites"),
            Some(owner),
            json!({}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    r.json()["code"].as_str().unwrap().to_string()
}

/// 참여가 가구 잠금을 기다리는 사이 초대가 지워지면 `404 INVALID_INVITE_CODE`, 만료되면 `INVITE_CODE_EXPIRED`.
#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
async fn join_rechecks_invite_after_lock() {
    let app = TestApp::with_settings(|s| s.rate_limit_enabled = false).await;
    let (owner, hh) = app.seed_owner_household().await;
    let (_uid, joiner) = app.seed_user("참여자", None).await;

    for (sql, status, err_code) in [
        (
            "DELETE FROM invite_codes WHERE household_id = $1",
            404,
            "INVALID_INVITE_CODE",
        ),
        (
            "UPDATE invite_codes SET expires_at = $2 WHERE household_id = $1",
            400,
            "INVITE_CODE_EXPIRED",
        ),
    ] {
        let code = create_invite(&app, &owner, hh).await;
        // 탈퇴·내보내기처럼 구성원 잠금을 잡고 초대를 바꾸는 트랜잭션
        let mut holder = app.state.db.begin().await.unwrap();
        lock_household(&mut holder, hh, HouseholdLockScope::Members)
            .await
            .unwrap();
        let p = if sql.contains("$2") {
            params![
                hh,
                fridge_server::time::utc_now() - chrono::Duration::hours(1)
            ]
        } else {
            params![hh]
        };
        holder.execute(sql, p).await.unwrap();
        let join = app.post(
            "/api/v1/households/join",
            Some(&joiner),
            json!({"code": code}),
        );
        let release = async {
            tokio::time::sleep(std::time::Duration::from_millis(300)).await;
            holder.commit().await.unwrap();
        };
        let (r, ()) = tokio::join!(join, release);
        assert_eq!(r.status, status, "{}", r.text());
        assert_eq!(r.error_code(), err_code);
    }
    assert_eq!(
        count(
            &app,
            "SELECT COUNT(*) FROM household_members WHERE household_id = $1",
            hh
        )
        .await,
        1
    );
}

/// 사용자당 가구(소속) 20개 상한: 생성과 초대 참여 모두 `409 HOUSEHOLD_LIMIT_REACHED`.
#[tokio::test]
async fn household_limit_per_user() {
    let app = TestApp::with_settings(|s| s.rate_limit_enabled = false).await;
    let (uid, t) = app.seed_user("많이", None).await;
    for i in 0..MAX_HOUSEHOLDS_PER_USER {
        let r = app
            .post(
                "/api/v1/households",
                Some(&t),
                json!({"name": format!("집{i}"), "create_default_locations": false}),
            )
            .await;
        assert_eq!(r.status, 201, "{i}: {}", r.text());
    }
    let r = app
        .post("/api/v1/households", Some(&t), json!({"name": "하나 더"}))
        .await;
    assert_eq!(r.status, 409, "{}", r.text());
    assert_eq!(r.error_code(), "HOUSEHOLD_LIMIT_REACHED");

    // 초대 참여도 같은 상한
    let (other_uid, other_t) = app.seed_user("초대자", None).await;
    let other_hh = app.seed_household(other_uid, "초대 집").await;
    let code = create_invite(&app, &other_t, other_hh).await;
    let r = app
        .post("/api/v1/households/join", Some(&t), json!({"code": code}))
        .await;
    assert_eq!(r.status, 409, "{}", r.text());
    assert_eq!(r.error_code(), "HOUSEHOLD_LIMIT_REACHED");
    // 초대 사용 횟수는 늘지 않는다
    let mut tx = app.state.db.begin().await.unwrap();
    let used = tx
        .scalar_i64(
            "SELECT used_count FROM invite_codes WHERE code = $1",
            params![&code],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    assert_eq!(used, 0);
    assert_eq!(
        count(
            &app,
            "SELECT COUNT(*) FROM household_members WHERE user_id = $1",
            uid
        )
        .await,
        MAX_HOUSEHOLDS_PER_USER
    );
}

/// 가구당 장보기 500개 상한: 개별 추가와 부족 재료 일괄 추가 모두 `409 SHOPPING_LIMIT_REACHED`.
#[tokio::test]
async fn shopping_limit_per_household() {
    let app = TestApp::new().await;
    let (t, hh) = app.seed_owner_household().await;
    // 상한 직전까지는 DB 에 직접 채운다 (구매 완료 항목도 센다)
    let mut tx = app.state.db.begin().await.unwrap();
    let uid = tx
        .scalar_i64(
            "SELECT user_id FROM household_members WHERE household_id = $1",
            params![hh],
        )
        .await
        .unwrap();
    let now = fridge_server::time::utc_now();
    for i in 0..MAX_SHOPPING_ITEMS_PER_HOUSEHOLD - 1 {
        tx.execute(
            "INSERT INTO shopping_items (household_id, name, category, quantity, unit, is_purchased, \
             created_by, updated_by, created_at, updated_at) VALUES ($1, $2, 'ETC', 1, '개', $3, $4, $4, $5, $5)",
            params![hh, format!("항목{i}"), i % 2 == 0, uid, now],
        )
        .await
        .unwrap();
    }
    tx.commit().await.unwrap();

    let url = format!("/api/v1/households/{hh}/shopping-items");
    let r = app.post(&url, Some(&t), json!({"name": "마지막"})).await;
    assert_eq!(r.status, 201, "{}", r.text());
    let r = app.post(&url, Some(&t), json!({"name": "넘침"})).await;
    assert_eq!(r.status, 409, "{}", r.text());
    assert_eq!(r.error_code(), "SHOPPING_LIMIT_REACHED");
    assert_eq!(
        count(
            &app,
            "SELECT COUNT(*) FROM shopping_items WHERE household_id = $1",
            hh
        )
        .await,
        MAX_SHOPPING_ITEMS_PER_HOUSEHOLD
    );

    // 정리하면 다시 담을 수 있다
    let r = app
        .post_empty(&format!("{url}/clear-purchased"), Some(&t))
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let r = app.post(&url, Some(&t), json!({"name": "다시"})).await;
    assert_eq!(r.status, 201, "{}", r.text());
}
