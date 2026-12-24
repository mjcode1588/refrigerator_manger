//! Phase 177 — 남이 비밀번호를 일부러 틀려 잠가도, 그 계정을 쓰던 주소에서는 로그인할 수 있다.

mod common;

use axum::body::Body;
use axum::extract::ConnectInfo;
use axum::http::{Request, header};
use common::{TestApp, TestResponse};
use serde_json::{Value, json};
use std::net::SocketAddr;

const HOME: &str = "203.0.113.7";
const STRANGER: &str = "198.51.100.9";
const PASSWORD: &str = "password1234";

async fn post_from(app: &TestApp, ip: &str, path: &str, body: Value) -> TestResponse {
    let mut req = Request::post(format!("/api/v1/auth/{path}"))
        .header(header::CONTENT_TYPE, "application/json")
        .body(Body::from(body.to_string()))
        .unwrap();
    let peer: SocketAddr = format!("{ip}:40000").parse().unwrap();
    req.extensions_mut().insert(ConnectInfo(peer));
    app.request_raw(req).await
}

async fn login_from(app: &TestApp, ip: &str, password: &str) -> TestResponse {
    post_from(
        app,
        ip,
        "login",
        json!({"username": "mom", "password": password}),
    )
    .await
}

async fn setup() -> TestApp {
    let app = TestApp::with_settings(|s| {
        s.auth_max_failed_attempts = 3;
        s.family_registration_code = "code-for-test".into();
    })
    .await;
    let r = app
        .post(
            "/api/v1/auth/register",
            None,
            json!({"username": "mom", "password": PASSWORD, "nickname": "엄마",
                   "registration_code": "code-for-test"}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    app
}

async fn lock_from_stranger(app: &TestApp) {
    for _ in 0..3 {
        assert_eq!(
            login_from(app, STRANGER, "wrong-password").await.status,
            401
        );
    }
    assert_eq!(login_from(app, STRANGER, PASSWORD).await.status, 429);
}

#[tokio::test]
async fn stranger_cannot_lock_the_family_out() {
    let app = setup().await;
    assert_eq!(login_from(&app, HOME, PASSWORD).await.status, 200);
    lock_from_stranger(&app).await;
    assert_eq!(login_from(&app, HOME, PASSWORD).await.status, 200);
}

#[tokio::test]
async fn token_refresh_also_marks_the_address_as_known() {
    let app = setup().await;
    let tokens = login_from(&app, "192.0.2.1", PASSWORD).await.json();
    let r = post_from(
        &app,
        HOME,
        "refresh",
        json!({"refresh_token": tokens["refresh_token"]}),
    )
    .await;
    assert_eq!(r.status, 200, "{}", r.text());
    lock_from_stranger(&app).await;
    assert_eq!(login_from(&app, HOME, PASSWORD).await.status, 200);
}

/// 아는 주소라도 무제한으로 추측할 수는 없고, 모르는 주소는 예전과 같이 잠긴다.
#[tokio::test]
async fn known_address_still_has_its_own_limit() {
    let app = setup().await;
    assert_eq!(login_from(&app, HOME, PASSWORD).await.status, 200);
    for _ in 0..3 {
        assert_eq!(login_from(&app, HOME, "wrong-password").await.status, 401);
    }
    let locked = login_from(&app, HOME, PASSWORD).await;
    assert_eq!(locked.status, 429);
    assert_eq!(locked.error_code(), "ACCOUNT_LOCKED");
    // 집에서 틀린 횟수가 다른 곳의 로그인을 막지 않는다
    assert_eq!(login_from(&app, "192.0.2.1", PASSWORD).await.status, 200);
}

/// Phase 181: 쓰던 주소의 잠금·기억은 그때의 비밀번호에 묶인다. 관리자가 재설정하면(다른 프로세스) 바로 로그인된다.
#[tokio::test]
async fn admin_reset_unlocks_a_known_address() {
    let app = setup().await;
    assert_eq!(login_from(&app, HOME, PASSWORD).await.status, 200);
    for _ in 0..3 {
        assert_eq!(login_from(&app, HOME, "wrong-password").await.status, 401);
    }
    assert_eq!(login_from(&app, HOME, PASSWORD).await.status, 429);

    fridge_server::admin::reset_password(&app.state.db, "mom", "brand-new-password")
        .await
        .unwrap();
    assert_eq!(
        login_from(&app, HOME, "brand-new-password").await.status,
        200
    );
}

/// Phase 181: 비밀번호가 바뀌면 예전에 기억한 주소는 모르는 주소가 되어 계정 잠금을 따른다.
#[tokio::test]
async fn password_reset_forgets_known_addresses() {
    let app = setup().await;
    assert_eq!(login_from(&app, HOME, PASSWORD).await.status, 200);
    fridge_server::admin::reset_password(&app.state.db, "mom", "brand-new-password")
        .await
        .unwrap();
    lock_from_stranger(&app).await;
    assert_eq!(
        login_from(&app, HOME, "brand-new-password").await.status,
        429
    );
}

/// Phase 181: 쓰던 주소의 로그인이 남이 건 계정 잠금을 풀어 주지 않는다.
#[tokio::test]
async fn home_login_does_not_clear_a_strangers_lock() {
    let app = setup().await;
    assert_eq!(login_from(&app, HOME, PASSWORD).await.status, 200);
    lock_from_stranger(&app).await;
    assert_eq!(login_from(&app, HOME, PASSWORD).await.status, 200);
    assert_eq!(login_from(&app, STRANGER, PASSWORD).await.status, 429);
}

/// Phase 181: 남이 잠가도 쓰던 주소에서는 비밀번호를 바꿀 수 있다.
#[tokio::test]
async fn known_address_can_change_password_while_locked_by_a_stranger() {
    let app = setup().await;
    let tokens = login_from(&app, HOME, PASSWORD).await.json();
    lock_from_stranger(&app).await;
    let mut req = Request::post("/api/v1/users/me/password")
        .header(header::CONTENT_TYPE, "application/json")
        .header(
            header::AUTHORIZATION,
            format!("Bearer {}", tokens["access_token"].as_str().unwrap()),
        )
        .body(Body::from(
            json!({"current_password": PASSWORD, "new_password": "brand-new-password"}).to_string(),
        ))
        .unwrap();
    let peer: SocketAddr = format!("{HOME}:40000").parse().unwrap();
    req.extensions_mut().insert(ConnectInfo(peer));
    let r = app.request_raw(req).await;
    assert_eq!(r.status, 200, "{}", r.text());
    assert_eq!(
        login_from(&app, HOME, "brand-new-password").await.status,
        200
    );
}

/// Phase 183: 쓰던 주소를 여러 개 만들어도(훔친 토큰으로 갱신) 전체 시도 수는 계정 상한의 3배에서 멈춘다.
#[tokio::test]
async fn known_addresses_share_an_account_wide_ceiling() {
    let app = setup().await;
    let mut tokens = login_from(&app, HOME, PASSWORD).await.json();
    let mut wrong = 0;
    let mut blocked_early = false;
    for i in 0..6 {
        let address = format!("192.0.2.{}", 10 + i);
        let refreshed = post_from(
            &app,
            &address,
            "refresh",
            json!({"refresh_token": tokens["refresh_token"]}),
        )
        .await;
        assert_eq!(refreshed.status, 200, "{}", refreshed.text());
        tokens = refreshed.json();
        for _ in 0..2 {
            match login_from(&app, &address, "wrong-password").await.status {
                401 => wrong += 1,
                429 => blocked_early = true,
                other => panic!("unexpected status {other}"),
            }
        }
    }
    // 주소마다 2번씩(주소 상한 3 미만)만 틀렸는데도 9번(3 × 3)에서 막힌다
    assert_eq!(wrong, 9);
    assert!(blocked_early);
    // 다른 쓰던 주소에서 맞는 비밀번호로도 잠금 시간 동안은 막힌다 (모르는 주소는 계정 잠금만 따른다)
    assert_eq!(login_from(&app, HOME, PASSWORD).await.status, 429);
    assert_eq!(
        login_from(&app, "198.51.100.77", PASSWORD).await.status,
        200
    );
}
