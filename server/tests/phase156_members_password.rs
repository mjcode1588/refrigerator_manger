//! Phase 156 — 앱에서 비밀번호 바꾸기(`POST /users/me/password`), 구성원 관리 권한(내보내기·방장 넘기기·나가기).

mod common;

use chrono::Duration;
use common::TestApp;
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

async fn login(app: &TestApp, password: &str) -> common::TestResponse {
    app.post(
        "/api/v1/auth/login",
        None,
        json!({"username": "husband", "password": password}),
    )
    .await
}

async fn change(app: &TestApp, token: &str, current: &str, new: &str) -> common::TestResponse {
    app.post(
        "/api/v1/users/me/password",
        Some(token),
        json!({"current_password": current, "new_password": new}),
    )
    .await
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

async fn failed_attempts(app: &TestApp) -> i64 {
    let mut tx = app.state.db.begin().await.unwrap();
    let n = tx
        .scalar_i64(
            "SELECT failed_login_attempts FROM users WHERE username = $1",
            params!["husband"],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    n
}

#[tokio::test]
async fn change_password_revokes_other_devices_and_returns_new_pair() {
    let app = app().await;
    let a = login(&app, PW).await.json();
    let b = login(&app, PW).await.json();

    let r = change(&app, &s(&a, "access_token"), PW, NEW_PW).await;
    assert_eq!(r.status, 200, "{}", r.text());
    let fresh = r.json();
    // 로그인과 같은 모양
    assert_eq!(fresh["token_type"], "bearer");
    assert!(fresh["expires_in"].as_i64().unwrap() > 0);
    assert_eq!(fresh["user"]["nickname"], "남편");
    assert!(!s(&fresh, "access_token").is_empty());

    // 다른 기기(B)와 이 기기(A)의 예전 리프레시 토큰은 모두 폐기
    let rb = refresh(&app, &s(&b, "refresh_token")).await;
    assert_eq!(rb.status, 401);
    assert_eq!(rb.error_code(), "INVALID_REFRESH_TOKEN");
    // 유예 시간이 지난 뒤 다시 보내도 탈취로 보지 않아 새 토큰은 살아 있다
    {
        let mut tx = app.state.db.begin().await.unwrap();
        tx.execute(
            "UPDATE refresh_tokens SET revoked_at = $1 WHERE revoked_at IS NOT NULL",
            params![utc_now() - Duration::hours(1)],
        )
        .await
        .unwrap();
        tx.commit().await.unwrap();
    }
    assert_eq!(refresh(&app, &s(&a, "refresh_token")).await.status, 401);
    assert_eq!(refresh(&app, &s(&b, "refresh_token")).await.status, 401);

    // 새 토큰 쌍은 동작
    let me = app
        .get("/api/v1/users/me", Some(&s(&fresh, "access_token")))
        .await;
    assert_eq!(me.status, 200);
    let rotated = refresh(&app, &s(&fresh, "refresh_token")).await;
    assert_eq!(rotated.status, 200, "{}", rotated.text());

    // 예전 비밀번호로는 로그인 안 되고 새 비밀번호로는 된다
    assert_eq!(login(&app, PW).await.status, 401);
    assert_eq!(login(&app, NEW_PW).await.status, 200);
}

#[tokio::test]
async fn wrong_current_password_counts_toward_lockout() {
    let app = app().await;
    let a = login(&app, PW).await.json();
    let t = s(&a, "access_token");

    let r = change(&app, &t, "WrongPassword!", NEW_PW).await;
    assert_eq!(r.status, 400, "401 이면 앱이 토큰 만료로 본다");
    assert_eq!(r.error_code(), "INVALID_CURRENT_PASSWORD");
    assert_eq!(failed_attempts(&app).await, 1);

    // 맞는 비밀번호로 바꾸면 실패 횟수를 지운다
    let ok = change(&app, &t, PW, NEW_PW).await;
    assert_eq!(ok.status, 200, "{}", ok.text());
    assert_eq!(failed_attempts(&app).await, 0);

    // 로그인과 같은 상한(3)에서 잠기고, 잠기면 로그인도 막힌다
    let t2 = s(&ok.json(), "access_token");
    for _ in 0..3 {
        let r = change(&app, &t2, "WrongPassword!", "Another!Pass3").await;
        assert_eq!(r.error_code(), "INVALID_CURRENT_PASSWORD");
    }
    let locked = change(&app, &t2, NEW_PW, "Another!Pass3").await;
    assert_eq!(locked.status, 429);
    assert_eq!(locked.error_code(), "ACCOUNT_LOCKED");
    // Phase 177: 모르는 주소의 로그인은 막히고, 방금 로그인한 주소는 자기 횟수로 따로 센다
    let mut req = axum::http::Request::post("/api/v1/auth/login")
        .header("content-type", "application/json")
        .body(axum::body::Body::from(
            json!({"username": "husband", "password": NEW_PW}).to_string(),
        ))
        .unwrap();
    let stranger: std::net::SocketAddr = "198.51.100.9:40000".parse().unwrap();
    req.extensions_mut()
        .insert(axum::extract::ConnectInfo(stranger));
    assert_eq!(app.request_raw(req).await.error_code(), "ACCOUNT_LOCKED");
    for _ in 0..3 {
        assert_eq!(login(&app, "WrongPassword!").await.status, 401);
    }
    assert_eq!(login(&app, NEW_PW).await.error_code(), "ACCOUNT_LOCKED");
}

#[tokio::test]
async fn new_password_rules_and_same_password_are_rejected_without_counting() {
    let app = app().await;
    let t = s(&login(&app, PW).await.json(), "access_token");

    let short = change(&app, &t, PW, "short").await;
    assert_eq!(short.status, 422);
    let long = change(&app, &t, PW, &"가".repeat(129)).await;
    assert_eq!(long.status, 422);
    let blank = change(&app, &t, PW, "          ").await;
    assert_eq!(blank.status, 400);
    assert_eq!(blank.error_code(), "INVALID_PASSWORD");
    let same = change(&app, &t, PW, PW).await;
    assert_eq!(same.status, 400);
    assert_eq!(same.error_code(), "PASSWORD_UNCHANGED");
    let empty_current = change(&app, &t, "", NEW_PW).await;
    assert_eq!(empty_current.status, 422);
    assert_eq!(failed_attempts(&app).await, 0);

    // 로그인 없이 · 비밀번호 없는(체험) 계정
    let anon = app
        .post(
            "/api/v1/users/me/password",
            None,
            json!({"current_password": PW, "new_password": NEW_PW}),
        )
        .await;
    assert_eq!(anon.status, 401);
    let dev = app.dev_login("체험", "dev@example.com").await;
    let r = change(&app, &dev, PW, NEW_PW).await;
    assert_eq!(r.status, 400);
    assert_eq!(r.error_code(), "PASSWORD_NOT_SET");

    // 바뀌지 않았다
    assert_eq!(login(&app, PW).await.status, 200);
}

fn members_url(hh: i64, uid: i64) -> String {
    format!("/api/v1/households/{hh}/members/{uid}")
}

#[tokio::test]
async fn only_owner_removes_or_transfers_and_anyone_can_leave() {
    let app = TestApp::new().await;
    let (owner_id, owner_t) = app.seed_user("민수", None).await;
    let hh = app.seed_household(owner_id, "우리집").await;
    let (mom_id, mom_t) = app.seed_user("엄마", None).await;
    let (kid_id, kid_t) = app.seed_user("아이", None).await;
    app.seed_member(hh, mom_id).await;
    app.seed_member(hh, kid_id).await;

    // 구성원은 다른 구성원을 내보내거나 방장을 넘길 수 없다
    let r = app.delete(&members_url(hh, kid_id), Some(&mom_t)).await;
    assert_eq!(r.status, 403);
    let r = app
        .patch(
            &members_url(hh, kid_id),
            Some(&mom_t),
            json!({"role": "OWNER"}),
        )
        .await;
    assert_eq!(r.status, 403);
    let r = app.delete(&members_url(hh, owner_id), Some(&mom_t)).await;
    assert_eq!(r.status, 403);

    // 마지막 방장은 구성원이 남아 있으면 나갈 수 없다
    let r = app.delete(&members_url(hh, owner_id), Some(&owner_t)).await;
    assert_eq!(r.status, 400);
    assert_eq!(r.error_code(), "LAST_OWNER_CANNOT_LEAVE");

    // 구성원 스스로 나가기
    let r = app.delete(&members_url(hh, kid_id), Some(&kid_t)).await;
    assert_eq!(r.status, 200, "{}", r.text());
    let r = app
        .get(&format!("/api/v1/households/{hh}/members"), Some(&kid_t))
        .await;
    assert_eq!(r.status, 403);

    // 방장 넘기기: 대상은 OWNER, 요청자는 MEMBER
    let r = app
        .patch(
            &members_url(hh, mom_id),
            Some(&owner_t),
            json!({"role": "OWNER"}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let roles: Vec<(i64, String)> = r
        .json()
        .as_array()
        .unwrap()
        .iter()
        .map(|m| (m["user_id"].as_i64().unwrap(), s(m, "role")))
        .collect();
    assert!(roles.contains(&(mom_id, "OWNER".into())));
    assert!(roles.contains(&(owner_id, "MEMBER".into())));

    // 이제 예전 방장은 내보낼 수 없고, 새 방장은 내보낼 수 있다
    let (new_id, _new_t) = app.seed_user("동생", None).await;
    app.seed_member(hh, new_id).await;
    let r = app.delete(&members_url(hh, new_id), Some(&owner_t)).await;
    assert_eq!(r.status, 403);
    let r = app.delete(&members_url(hh, new_id), Some(&mom_t)).await;
    assert_eq!(r.status, 200, "{}", r.text());

    // 예전 방장은 이제 나갈 수 있다
    let r = app.delete(&members_url(hh, owner_id), Some(&owner_t)).await;
    assert_eq!(r.status, 200, "{}", r.text());
    let list = app
        .get(&format!("/api/v1/households/{hh}/members"), Some(&mom_t))
        .await
        .json();
    assert_eq!(list.as_array().unwrap().len(), 1);
}
