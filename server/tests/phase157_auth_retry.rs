//! Phase 157 — 재설정 명령·회전 응답 유실 뒤 전체 로그아웃 방지, 비밀번호 변경 재시도.

mod common;

use chrono::Duration;
use common::TestApp;
use fridge_server::admin::reset_password;
use fridge_server::params;
use fridge_server::time::utc_now;
use serde_json::{Value, json};

const CODE: &str = "our-home-secret-2026";
const PW: &str = "StrongPassword!1";
const NEW_PW: &str = "NewPassword!2";

async fn app() -> TestApp {
    let app = TestApp::with_settings(|s| {
        s.family_registration_code = CODE.into();
        s.rate_limit_enabled = false;
        s.auth_max_failed_attempts = 3;
        s.auth_lockout_minutes = 15;
        s.max_registered_users = 5;
    })
    .await;
    let reg = app
        .post(
            "/api/v1/auth/register",
            None,
            json!({"username": "husband", "password": PW, "nickname": "남편", "registration_code": CODE}),
        )
        .await;
    assert_eq!(reg.status, 201, "{}", reg.text());
    app
}

async fn login(app: &TestApp, password: &str) -> Value {
    let r = app
        .post(
            "/api/v1/auth/login",
            None,
            json!({"username": "husband", "password": password}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    r.json()
}

/// 비밀번호 변경 요청은 로그인한 적 없는 주소에서 보낸다 — 계정 횟수·잠금 경로를 확인하기 위해서다
/// (Phase 181: 로그인한 주소에서는 그 주소의 횟수를 따로 쓴다, `phase177_login_guard.rs`).
async fn change(app: &TestApp, token: &str, current: &str, new: &str) -> common::TestResponse {
    let mut req = axum::http::Request::post("/api/v1/users/me/password")
        .header("content-type", "application/json")
        .header("authorization", format!("Bearer {token}"))
        .body(axum::body::Body::from(
            json!({"current_password": current, "new_password": new}).to_string(),
        ))
        .unwrap();
    let elsewhere: std::net::SocketAddr = "198.51.100.20:40000".parse().unwrap();
    req.extensions_mut()
        .insert(axum::extract::ConnectInfo(elsewhere));
    app.request_raw(req).await
}

async fn refresh(app: &TestApp, refresh_token: &str) -> common::TestResponse {
    app.post(
        "/api/v1/auth/refresh",
        None,
        json!({"refresh_token": refresh_token}),
    )
    .await
}

fn s(v: &Value, k: &str) -> String {
    v[k].as_str().unwrap().to_string()
}

/// 폐기된 토큰을 모두 유예 시간(기본 120초)보다 오래전에 폐기된 것으로 바꾼다.
async fn age_revoked_tokens(app: &TestApp) {
    let mut tx = app.state.db.begin().await.unwrap();
    tx.execute(
        "UPDATE refresh_tokens SET revoked_at = $1 WHERE revoked_at IS NOT NULL",
        params![utc_now() - Duration::hours(1)],
    )
    .await
    .unwrap();
    tx.commit().await.unwrap();
}

async fn scalar(app: &TestApp, sql: &str) -> i64 {
    let mut tx = app.state.db.begin().await.unwrap();
    let n = tx.scalar_i64(sql, params![]).await.unwrap();
    tx.commit().await.unwrap();
    n
}

async fn failed_attempts(app: &TestApp) -> i64 {
    scalar(
        app,
        "SELECT failed_login_attempts FROM users WHERE username = 'husband'",
    )
    .await
}

#[tokio::test]
async fn reset_password_marks_tokens_and_old_device_reuse_is_plain_401() {
    let app = app().await;
    let old_device = login(&app, PW).await;

    let out = reset_password(&app.state.db, "husband", NEW_PW)
        .await
        .unwrap();
    assert!(out.revoked_refresh_tokens >= 1);
    assert_eq!(
        scalar(
            &app,
            "SELECT COUNT(*) FROM refresh_tokens WHERE revoked_at IS NOT NULL AND replaced_by_id = -1",
        )
        .await,
        out.revoked_refresh_tokens as i64,
        "재설정으로 폐기한 토큰은 비밀번호 변경 표시(-1)"
    );

    // 재설정 뒤 새 비밀번호로 로그인한 기기
    let new_device = login(&app, NEW_PW).await;
    age_revoked_tokens(&app).await;

    let r = refresh(&app, &s(&old_device, "refresh_token")).await;
    assert_eq!(r.status, 401);
    assert_eq!(r.error_code(), "INVALID_REFRESH_TOKEN");
    // 새로 로그인한 기기는 끊기지 않는다
    let ok = refresh(&app, &s(&new_device, "refresh_token")).await;
    assert_eq!(ok.status, 200, "{}", ok.text());
}

#[tokio::test]
async fn lost_rotation_whose_successor_was_revoked_by_password_change_is_plain_401() {
    let app = app().await;
    let a = login(&app, PW).await;
    // A 를 회전했지만 앱이 응답(A2)을 받지 못했다
    let a2 = refresh(&app, &s(&a, "refresh_token")).await;
    assert_eq!(a2.status, 200);
    // 다른 기기에서 비밀번호를 바꿈 → A2 도 -1 로 폐기, 그 기기는 새 토큰
    let other = login(&app, PW).await;
    let changed = change(&app, &s(&other, "access_token"), PW, NEW_PW).await;
    assert_eq!(changed.status, 200, "{}", changed.text());
    let fresh = changed.json();
    age_revoked_tokens(&app).await;

    // 유예 뒤 A 재사용: 후속 토큰이 비밀번호 변경으로 폐기됐으므로 전체 폐기 없이 401만
    let r = refresh(&app, &s(&a, "refresh_token")).await;
    assert_eq!(r.status, 401);
    assert_eq!(r.error_code(), "INVALID_REFRESH_TOKEN");
    let ok = refresh(&app, &s(&fresh, "refresh_token")).await;
    assert_eq!(ok.status, 200, "{}", ok.text());
}

#[tokio::test]
async fn lost_rotation_whose_successor_was_revoked_by_cap_is_plain_401() {
    let app = app().await;
    let a = login(&app, PW).await;
    let a2 = refresh(&app, &s(&a, "refresh_token")).await.json();
    let survivor = login(&app, PW).await;
    // A2 를 상한 초과(0)로 폐기된 것으로 만든다
    {
        let mut tx = app.state.db.begin().await.unwrap();
        tx.execute(
            "UPDATE refresh_tokens SET revoked_at = $1, replaced_by_id = 0 \
             WHERE id = (SELECT replaced_by_id FROM refresh_tokens WHERE replaced_by_id > 0)",
            params![utc_now()],
        )
        .await
        .unwrap();
        tx.commit().await.unwrap();
    }
    age_revoked_tokens(&app).await;
    assert_eq!(refresh(&app, &s(&a, "refresh_token")).await.status, 401);
    assert_eq!(refresh(&app, &s(&a2, "refresh_token")).await.status, 401);
    let ok = refresh(&app, &s(&survivor, "refresh_token")).await;
    assert_eq!(ok.status, 200, "{}", ok.text());
}

#[tokio::test]
async fn reuse_with_live_successor_is_still_treated_as_theft() {
    let app = app().await;
    let a = login(&app, PW).await;
    let a2 = refresh(&app, &s(&a, "refresh_token")).await.json();
    let other = login(&app, PW).await;
    age_revoked_tokens(&app).await;

    let r = refresh(&app, &s(&a, "refresh_token")).await;
    assert_eq!(r.status, 401);
    // 후속 토큰이 살아 있었으므로 탈취로 보고 모두 폐기
    assert_eq!(refresh(&app, &s(&a2, "refresh_token")).await.status, 401);
    assert_eq!(refresh(&app, &s(&other, "refresh_token")).await.status, 401);
}

#[tokio::test]
async fn reuse_with_normally_rotated_successor_is_still_treated_as_theft() {
    let app = app().await;
    let a = login(&app, PW).await;
    let a2 = refresh(&app, &s(&a, "refresh_token")).await.json();
    let a3 = refresh(&app, &s(&a2, "refresh_token")).await.json();
    age_revoked_tokens(&app).await;

    assert_eq!(refresh(&app, &s(&a, "refresh_token")).await.status, 401);
    assert_eq!(refresh(&app, &s(&a3, "refresh_token")).await.status, 401);
}

#[tokio::test]
async fn change_password_retry_after_lost_response_succeeds_without_counting() {
    let app = app().await;
    let a = login(&app, PW).await;
    let t = s(&a, "access_token");

    let first = change(&app, &t, PW, NEW_PW).await;
    assert_eq!(first.status, 200, "{}", first.text());
    // 응답이 사라져 같은 내용으로 다시 보냄 → 이미 바뀐 것으로 보고 새 토큰
    let retry = change(&app, &t, PW, NEW_PW).await;
    assert_eq!(retry.status, 200, "{}", retry.text());
    assert_eq!(failed_attempts(&app).await, 0);
    let fresh = retry.json();
    assert_eq!(fresh["token_type"], "bearer");
    let ok = refresh(&app, &s(&fresh, "refresh_token")).await;
    assert_eq!(ok.status, 200, "{}", ok.text());
    // 첫 응답 토큰도 다시 보낸 요청이 폐기하지 않는다
    let first_tokens = first.json();
    assert_eq!(
        refresh(&app, &s(&first_tokens, "refresh_token"))
            .await
            .status,
        200
    );
    // 비밀번호는 한 번만 바뀌었다
    login(&app, NEW_PW).await;

    // 둘 다 틀리면 여전히 실패로 센다
    let wrong = change(&app, &t, "WrongPassword!", "Another!Pass3").await;
    assert_eq!(wrong.status, 400);
    assert_eq!(wrong.error_code(), "INVALID_CURRENT_PASSWORD");
    assert_eq!(failed_attempts(&app).await, 1);
}

#[tokio::test]
async fn locked_account_retry_is_rejected_up_front() {
    let app = app().await;
    let t = s(&login(&app, PW).await, "access_token");
    assert_eq!(change(&app, &t, PW, NEW_PW).await.status, 200);
    for _ in 0..3 {
        let r = change(&app, &t, "WrongPassword!", "Another!Pass3").await;
        assert_eq!(r.error_code(), "INVALID_CURRENT_PASSWORD");
    }
    // 잠긴 뒤에는 재시도(새 비밀번호 일치)도 429, 횟수는 더 늘지 않는다
    let locked = change(&app, &t, PW, NEW_PW).await;
    assert_eq!(locked.status, 429);
    assert_eq!(locked.error_code(), "ACCOUNT_LOCKED");
    assert_eq!(failed_attempts(&app).await, 3);
}
