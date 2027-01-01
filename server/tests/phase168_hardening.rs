//! Phase 168: 느린 요청·외부 응답 상한.

mod common;

use axum::Json;
use axum::body::Body;
use axum::http::{Request, header};
use axum::routing::post;
use common::TestApp;
use fridge_server::extract::ApiJson;
use fridge_server::routes::auth::PUBLIC_AUTH_MAX_CONCURRENCY;
use serde_json::{Value, json};
use tower::ServiceExt;

/// 로그인 전 경로가 느린 요청으로 가득 차도 이미 로그인한 가족은 계속 쓴다.
#[tokio::test]
async fn stalled_logins_do_not_block_signed_in_users() {
    let app = TestApp::new().await;
    let (token, _hh) = app.seed_owner_household().await;
    let held = app
        .state
        .public_auth_permits
        .clone()
        .acquire_many_owned(PUBLIC_AUTH_MAX_CONCURRENCY as u32)
        .await
        .unwrap();
    let body = json!({"username": "someone", "password": "password1234"});
    let busy = app.post("/api/v1/auth/login", None, body.clone()).await;
    assert_eq!(busy.status, 503, "{}", busy.text());
    assert_eq!(busy.error_code(), "SERVER_BUSY");
    assert_eq!(app.get("/api/v1/users/me", Some(&token)).await.status, 200);

    drop(held);
    assert_eq!(app.post("/api/v1/auth/login", None, body).await.status, 401);
}

#[tokio::test]
async fn login_rejects_oversized_body() {
    let app = TestApp::new().await;
    let r = app
        .post(
            "/api/v1/auth/login",
            None,
            json!({"username": "someone", "password": "x".repeat(20 * 1024)}),
        )
        .await;
    assert_eq!(r.status, 422, "{}", r.text());
    assert!(r.text().contains("json_invalid"), "{}", r.text());
}

/// 끝나지 않는 본문은 제한 시간 뒤 `408` (시계를 멈춰 바로 확인).
#[tokio::test(start_paused = true)]
async fn json_body_that_never_finishes_times_out() {
    let app: axum::Router = axum::Router::new().route(
        "/",
        post(|ApiJson(v): ApiJson<Value>| async move { Json(v) }),
    );
    let stalled = Body::from_stream(futures::stream::pending::<Result<Vec<u8>, std::io::Error>>());
    let res = app
        .oneshot(
            Request::post("/")
                .header(header::CONTENT_TYPE, "application/json")
                .body(stalled)
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(res.status(), 408);
}

// Phase 261: 동네 기능을 없앴다 — 서버의 daiso-mcp 클라이언트를 지워 그 응답 상한·리다이렉트 검사
// (`daiso_response_is_capped_and_redirects_are_not_followed`)도 없앴다. 서버는 daiso-mcp 를 부르지 않는다.
