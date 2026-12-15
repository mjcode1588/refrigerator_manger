//! Phase 90 — 로그인 해시 동시 실행 상한, 잠금 판정 경쟁, 가입 마감 뒤 등록코드 확인.

mod common;

use common::TestApp;
use fridge_server::params;
use serde_json::{Value, json};

const CODE: &str = "our-home-secret-2026";

fn register_body(username: &str, password: &str) -> Value {
    json!({
        "username": username,
        "password": password,
        "nickname": username,
        "registration_code": CODE,
    })
}

async fn app_with_user(f: impl FnOnce(&mut fridge_server::config::Settings)) -> TestApp {
    let app = TestApp::with_settings(|s| {
        s.family_registration_code = CODE.into();
        s.rate_limit_enabled = false;
        s.auth_max_failed_attempts = 5;
        s.auth_lockout_minutes = 15;
        f(s);
    })
    .await;
    let reg = app
        .post(
            "/api/v1/auth/register",
            None,
            register_body("husband", "StrongPassword!1"),
        )
        .await;
    assert_eq!(reg.status, 201, "{}", reg.text());
    app
}

/// 동시에 몰린 틀린 시도도 상한까지만 비밀번호를 검사하고, 나머지는 잠금으로 거절한다.
#[tokio::test]
async fn concurrent_wrong_guesses_are_capped_by_lockout() {
    let app = app_with_user(|s| s.auth_hash_max_concurrency = 4).await;
    let wrong = json!({"username": "husband", "password": "WrongPassword!"});
    let results = futures::future::join_all(
        (0..12).map(|_| app.post("/api/v1/auth/login", None, wrong.clone())),
    )
    .await;
    let unauthorized = results.iter().filter(|r| r.status == 401).count();
    let locked = results
        .iter()
        .filter(|r| r.status == 429 && r.error_code() == "ACCOUNT_LOCKED")
        .count();
    assert_eq!(unauthorized, 5, "검사된 시도는 상한(5)과 같아야 함");
    assert_eq!(locked, 7);

    // 잠긴 뒤 도착한 맞는 비밀번호에도 토큰을 주지 않는다
    let ok_pw = app
        .post(
            "/api/v1/auth/login",
            None,
            json!({"username": "husband", "password": "StrongPassword!1"}),
        )
        .await;
    assert_eq!(ok_pw.status, 429);
    assert_eq!(ok_pw.error_code(), "ACCOUNT_LOCKED");
}

/// 상한 직전까지 틀린 뒤 맞으면 로그인되고, 센 횟수와 잠금이 모두 지워진다.
#[tokio::test]
async fn success_on_last_allowed_attempt_clears_counter_and_lock() {
    let app = app_with_user(|_| {}).await;
    for _ in 0..4 {
        let r = app
            .post(
                "/api/v1/auth/login",
                None,
                json!({"username": "husband", "password": "WrongPassword!"}),
            )
            .await;
        assert_eq!(r.status, 401);
    }
    let ok = app
        .post(
            "/api/v1/auth/login",
            None,
            json!({"username": "husband", "password": "StrongPassword!1"}),
        )
        .await;
    assert_eq!(ok.status, 200, "{}", ok.text());

    let mut tx = app.state.db.begin().await.unwrap();
    let row = tx
        .fetch_one(
            "SELECT failed_login_attempts, locked_until FROM users WHERE username = $1",
            params!["husband"],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    assert_eq!(row.get::<i64>("failed_login_attempts").unwrap(), 0);
    assert!(
        row.get::<Option<chrono::DateTime<chrono::Utc>>>("locked_until")
            .unwrap()
            .is_none()
    );
}

/// 해시 차례를 몇 초 안에 얻지 못하면 503 `AUTH_BUSY` 로 거절한다 (메모리 보호).
#[tokio::test]
async fn hash_concurrency_limit_returns_auth_busy() {
    let app = app_with_user(|s| s.auth_hash_max_concurrency = 1).await;
    let held = app
        .state
        .auth_hash_permits
        .clone()
        .acquire_owned()
        .await
        .unwrap();
    let r = app
        .post(
            "/api/v1/auth/login",
            None,
            json!({"username": "nobody", "password": "WrongPassword!"}),
        )
        .await;
    assert_eq!(r.status, 503);
    assert_eq!(r.error_code(), "AUTH_BUSY");
    // Phase 98: 차례를 못 얻은 실제 계정 로그인은 실패 횟수에 들어가지 않는다
    for _ in 0..6 {
        let r = app
            .post(
                "/api/v1/auth/login",
                None,
                json!({"username": "husband", "password": "StrongPassword!1"}),
            )
            .await;
        assert_eq!(r.error_code(), "AUTH_BUSY");
    }
    let mut tx = app.state.db.begin().await.unwrap();
    let attempts = tx
        .scalar_i64(
            "SELECT failed_login_attempts FROM users WHERE username = 'husband'",
            params![],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    assert_eq!(attempts, 0);
    drop(held);
    let r = app
        .post(
            "/api/v1/auth/login",
            None,
            json!({"username": "husband", "password": "StrongPassword!1"}),
        )
        .await;
    assert_eq!(r.status, 200);
}

/// 가입이 마감되면 등록코드가 틀려도 마감으로 답한다 (코드가 맞는지 드러내지 않음).
#[tokio::test]
async fn closed_registration_does_not_reveal_code_validity() {
    let app = app_with_user(|s| s.max_registered_users = 1).await;
    let r = app
        .post(
            "/api/v1/auth/register",
            None,
            json!({
                "username": "outsider",
                "password": "StrongPassword!3",
                "nickname": "외부인",
                "registration_code": "wrong-code-123456",
            }),
        )
        .await;
    assert_eq!(r.status, 403);
    assert_eq!(r.error_code(), "REGISTRATION_CLOSED");
}
