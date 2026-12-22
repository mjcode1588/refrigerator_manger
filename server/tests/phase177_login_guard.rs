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
