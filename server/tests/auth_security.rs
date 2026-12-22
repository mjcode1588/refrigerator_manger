//! `tests/test_security_hardening.py` / `test_phase16_features.py` / `test_db_and_health.py` 의
//! auth·households·rate-limit·운영 설정 관련 부분 포팅.

mod common;

use std::time::Duration;

use common::TestApp;
use fridge_server::config::Settings;
use fridge_server::params;
use fridge_server::rate_limit::RateLimiter;
use serde_json::{Value, json};

const CODE: &str = "our-home-secret-2026";

async fn login(app: &TestApp, nickname: &str) -> Value {
    let r = app
        .post(
            "/api/v1/auth/dev-login",
            None,
            json!({"nickname": nickname}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    r.json()
}

fn register_body(username: &str, password: &str, nickname: &str, code: &str) -> Value {
    json!({
        "username": username,
        "password": password,
        "nickname": nickname,
        "registration_code": code,
    })
}

#[test]
fn test_production_rejects_weak_settings() {
    let prod = |f: &dyn Fn(&mut Settings)| {
        let mut s = Settings {
            app_env: "production".into(),
            ..Settings::default()
        };
        f(&mut s);
        s.validate_production_security()
    };
    assert!(prod(&|s| s.allow_dev_login = false).is_err());
    assert!(
        prod(&|s| {
            s.jwt_secret_key = "x".repeat(64);
            s.allow_dev_login = true;
        })
        .is_err()
    );
    assert!(
        prod(&|s| {
            s.jwt_secret_key = "x".repeat(64);
            s.allow_dev_login = false;
            s.family_registration_code = "short".into();
        })
        .is_err()
    );
    assert!(
        prod(&|s| {
            s.jwt_secret_key = "x".repeat(64);
            s.allow_dev_login = false;
        })
        .is_ok()
    );
    assert!(
        prod(&|s| {
            s.jwt_secret_key = "x".repeat(64);
            s.allow_dev_login = false;
            s.family_registration_code = CODE.into();
        })
        .is_ok()
    );
    let local = Settings {
        app_env: "local".into(),
        ..Settings::default()
    };
    assert!(local.validate_production_security().is_ok());
}

#[tokio::test]
async fn test_refresh_reuse_revokes_all_tokens() {
    // 유예 시간 0: 회전된 토큰 재사용은 바로 탈취 의심 (유예 안 재시도는 Phase 76 테스트)
    let app = TestApp::with_settings(|s| s.auth_refresh_reuse_grace_seconds = 0).await;
    let tokens = login(&app, "reuse").await;
    let old = tokens["refresh_token"].as_str().unwrap();
    let rotated = app
        .post("/api/v1/auth/refresh", None, json!({"refresh_token": old}))
        .await;
    assert_eq!(rotated.status, 200);
    let new = rotated.json()["refresh_token"]
        .as_str()
        .unwrap()
        .to_string();

    // 폐기된 토큰 재사용 -> 401 및 활성 토큰 전체 폐기
    let reuse = app
        .post("/api/v1/auth/refresh", None, json!({"refresh_token": old}))
        .await;
    assert_eq!(reuse.status, 401);
    let after = app
        .post("/api/v1/auth/refresh", None, json!({"refresh_token": new}))
        .await;
    assert_eq!(after.status, 401);
}

#[tokio::test]
async fn test_refresh_grace_window_avoids_false_positive_revocation() {
    let app = TestApp::with_settings(|s| s.auth_refresh_reuse_grace_seconds = 5).await;
    let tokens = login(&app, "grace").await;
    let old = tokens["refresh_token"].as_str().unwrap();
    let rotated = app
        .post("/api/v1/auth/refresh", None, json!({"refresh_token": old}))
        .await;
    assert_eq!(rotated.status, 200);
    let new = rotated.json()["refresh_token"]
        .as_str()
        .unwrap()
        .to_string();
    let still_ok = app
        .post("/api/v1/auth/refresh", None, json!({"refresh_token": new}))
        .await;
    assert_eq!(still_ok.status, 200);
    let newest = still_ok.json()["refresh_token"]
        .as_str()
        .unwrap()
        .to_string();

    // 후속 토큰을 이미 쓴 뒤 유예 시간 내 옛 토큰 재사용: 401 이지만 최신 토큰은 유지
    let dup = app
        .post("/api/v1/auth/refresh", None, json!({"refresh_token": old}))
        .await;
    assert_eq!(dup.status, 401);
    let alive = app
        .post(
            "/api/v1/auth/refresh",
            None,
            json!({"refresh_token": newest}),
        )
        .await;
    assert_eq!(alive.status, 200);
}

/// Phase 76: 회전 응답을 받지 못한 앱이 같은 토큰을 유예 시간 안에 다시 보내면 새 토큰을 받고,
/// 후속 토큰도 그대로 살아 있다(모든 기기 로그아웃 없음).
#[tokio::test]
async fn test_refresh_retry_after_lost_response_reissues_tokens() {
    let app = TestApp::with_settings(|s| {
        s.rate_limit_enabled = false;
        s.auth_refresh_reuse_grace_seconds = 120;
    })
    .await;
    let tokens = login(&app, "lost_response").await;
    let other_device = login(&app, "lost_response").await;
    let r1 = tokens["refresh_token"].as_str().unwrap().to_string();
    let lost = app
        .post("/api/v1/auth/refresh", None, json!({"refresh_token": r1}))
        .await;
    assert_eq!(lost.status, 200);
    let r2 = lost.json()["refresh_token"].as_str().unwrap().to_string();

    // 응답 유실 → 같은 R1 재전송: 새 토큰 발급
    let retry = app
        .post("/api/v1/auth/refresh", None, json!({"refresh_token": r1}))
        .await;
    assert_eq!(retry.status, 200, "{}", retry.text());
    let r3 = retry.json()["refresh_token"].as_str().unwrap().to_string();
    assert_ne!(r3, r2);
    let access = retry.json()["access_token"].as_str().unwrap().to_string();
    assert_eq!(app.get("/api/v1/users/me", Some(&access)).await.status, 200);

    // 재발급 토큰·다른 기기 토큰 모두 정상 회전
    let next = app
        .post("/api/v1/auth/refresh", None, json!({"refresh_token": r3}))
        .await;
    assert_eq!(next.status, 200);
    let other = app
        .post(
            "/api/v1/auth/refresh",
            None,
            json!({"refresh_token": other_device["refresh_token"]}),
        )
        .await;
    assert_eq!(other.status, 200);
}

/// Phase 76: 재발급은 회전으로 폐기된 토큰에만. 로그아웃한 토큰, 유예 시간이 지난 토큰은 재발급하지 않는다.
#[tokio::test]
async fn test_refresh_retry_is_not_allowed_after_logout_or_grace() {
    let app = TestApp::with_settings(|s| {
        s.rate_limit_enabled = false;
        s.auth_refresh_reuse_grace_seconds = 120;
    })
    .await;

    // 로그아웃한 토큰은 유예 시간 안이어도 재발급 없음
    let tokens = login(&app, "logged_out").await;
    let r = tokens["refresh_token"].as_str().unwrap().to_string();
    let access = tokens["access_token"].as_str().unwrap().to_string();
    let out = app
        .post(
            "/api/v1/auth/logout",
            Some(&access),
            json!({"refresh_token": r}),
        )
        .await;
    assert_eq!(out.status, 200, "{}", out.text());
    let again = app
        .post("/api/v1/auth/refresh", None, json!({"refresh_token": r}))
        .await;
    assert_eq!(again.status, 401);

    // 후속 토큰을 로그아웃으로 폐기했으면 옛 토큰 재시도도 거부
    let tokens = login(&app, "successor_out").await;
    let r1 = tokens["refresh_token"].as_str().unwrap().to_string();
    let rotated = app
        .post("/api/v1/auth/refresh", None, json!({"refresh_token": r1}))
        .await;
    let r2 = rotated.json()["refresh_token"]
        .as_str()
        .unwrap()
        .to_string();
    let a2 = rotated.json()["access_token"].as_str().unwrap().to_string();
    let out = app
        .post(
            "/api/v1/auth/logout",
            Some(&a2),
            json!({"refresh_token": r2}),
        )
        .await;
    assert_eq!(out.status, 200);
    let retry = app
        .post("/api/v1/auth/refresh", None, json!({"refresh_token": r1}))
        .await;
    assert_eq!(retry.status, 401);

    // 유예 시간이 지난 재사용은 탈취 의심으로 모든 토큰 폐기
    let tokens = login(&app, "too_late").await;
    let keep = login(&app, "too_late").await;
    let r1 = tokens["refresh_token"].as_str().unwrap().to_string();
    let rotated = app
        .post("/api/v1/auth/refresh", None, json!({"refresh_token": r1}))
        .await;
    assert_eq!(rotated.status, 200);
    let mut tx = app.state.db.begin().await.unwrap();
    tx.execute(
        "UPDATE refresh_tokens SET revoked_at = $1 WHERE revoked_at IS NOT NULL",
        params![chrono::Utc::now() - chrono::Duration::seconds(600)],
    )
    .await
    .unwrap();
    tx.commit().await.unwrap();
    let late = app
        .post("/api/v1/auth/refresh", None, json!({"refresh_token": r1}))
        .await;
    assert_eq!(late.status, 401);
    let other = app
        .post(
            "/api/v1/auth/refresh",
            None,
            json!({"refresh_token": keep["refresh_token"]}),
        )
        .await;
    assert_eq!(other.status, 401, "all of the user's tokens are revoked");
}

#[tokio::test]
async fn test_logout_rejects_other_users_refresh_token() {
    let app = TestApp::new().await;
    let a = login(&app, "alice").await;
    let b = login(&app, "bob").await;
    let res = app
        .post(
            "/api/v1/auth/logout",
            b["access_token"].as_str(),
            json!({"refresh_token": a["refresh_token"]}),
        )
        .await;
    assert_eq!(res.status, 403);
    assert_eq!(res.error_code(), "FORBIDDEN");
    assert_eq!(
        res.json()["error"]["message"],
        "본인의 리프레시 토큰이 아닙니다."
    );
    // Alice 의 토큰은 그대로 유효
    let ok = app
        .post(
            "/api/v1/auth/refresh",
            None,
            json!({"refresh_token": a["refresh_token"]}),
        )
        .await;
    assert_eq!(ok.status, 200);
}

#[tokio::test]
async fn test_auth_rate_limit_returns_429() {
    let app = TestApp::with_settings(|s| s.rate_limit_auth_per_minute = 3).await;
    let mut codes = Vec::new();
    for i in 0..5 {
        codes.push(
            app.post(
                "/api/v1/auth/dev-login",
                None,
                json!({"nickname": format!("u{i}")}),
            )
            .await
            .status,
        );
    }
    assert_eq!(codes, vec![200, 200, 200, 429, 429]);
    let r = app
        .post("/api/v1/auth/login", None, json!({"username": "x"}))
        .await;
    // 레이트리밋은 본문 검증보다 먼저 적용된다 (FastAPI dependencies 순서)
    assert_eq!(r.status, 429);
    assert_eq!(r.error_code(), "RATE_LIMITED");
}

#[tokio::test]
async fn test_invite_code_cannot_exceed_max_uses() {
    let app = TestApp::new().await;
    let owner = login(&app, "owner").await;
    let ot = owner["access_token"].as_str();
    let hh = app
        .post("/api/v1/households", ot, json!({"name": "우리집"}))
        .await
        .json();
    let invite = app
        .post(
            &format!("/api/v1/households/{}/invites", hh["id"]),
            ot,
            json!({"max_uses": 1}),
        )
        .await;
    assert!(matches!(invite.status, 200 | 201), "{}", invite.text());
    let code = invite.json()["code"].as_str().unwrap().to_string();

    let first = login(&app, "joiner1").await;
    let second = login(&app, "joiner2").await;
    let r1 = app
        .post(
            "/api/v1/households/join",
            first["access_token"].as_str(),
            json!({"code": code}),
        )
        .await;
    let r2 = app
        .post(
            "/api/v1/households/join",
            second["access_token"].as_str(),
            json!({"code": code}),
        )
        .await;
    assert_eq!(r1.status, 200, "{}", r1.text());
    assert_eq!(r2.status, 400);
    assert_eq!(r2.error_code(), "INVITE_CODE_EXHAUSTED");
}

#[tokio::test]
async fn test_social_endpoints_removed() {
    let app = TestApp::new().await;
    assert_eq!(
        app.post("/api/v1/auth/social/google", None, json!({"id_token": "x"}))
            .await
            .status,
        404
    );
    assert_eq!(
        app.post(
            "/api/v1/auth/social/kakao",
            None,
            json!({"access_token": "x"})
        )
        .await
        .status,
        404
    );
}

#[tokio::test]
async fn test_family_registration_code_and_two_user_cap() {
    let app = TestApp::with_settings(|s| s.family_registration_code = String::new()).await;
    let disabled = app
        .post(
            "/api/v1/auth/register",
            None,
            register_body("husband", "StrongPassword!1", "남편", "any-code"),
        )
        .await;
    assert_eq!(disabled.status, 403);
    assert_eq!(disabled.error_code(), "REGISTRATION_DISABLED");

    let app = TestApp::with_settings(|s| {
        s.family_registration_code = CODE.into();
        s.max_registered_users = 2;
    })
    .await;
    let wrong = app
        .post(
            "/api/v1/auth/register",
            None,
            register_body("husband", "StrongPassword!1", "남편", "wrong-code"),
        )
        .await;
    assert_eq!(wrong.status, 403);
    assert_eq!(wrong.error_code(), "INVALID_REGISTRATION_CODE");

    let r1 = app
        .post(
            "/api/v1/auth/register",
            None,
            register_body("husband", "StrongPassword!1", "남편", CODE),
        )
        .await;
    assert_eq!(r1.status, 201, "{}", r1.text());

    let dup = app
        .post(
            "/api/v1/auth/register",
            None,
            register_body("HUSBAND", "StrongPassword!1", "남편", CODE),
        )
        .await;
    assert_eq!(dup.status, 409);
    assert_eq!(dup.error_code(), "USERNAME_ALREADY_EXISTS");

    let r2 = app
        .post(
            "/api/v1/auth/register",
            None,
            register_body("wife", "StrongPassword!2", "아내", CODE),
        )
        .await;
    assert_eq!(r2.status, 201, "{}", r2.text());

    // 3번째 외부인 가입은 올바른 등록코드여도 자동 차단
    let r3 = app
        .post(
            "/api/v1/auth/register",
            None,
            register_body("outsider", "StrongPassword!3", "외부인", CODE),
        )
        .await;
    assert_eq!(r3.status, 403);
    assert_eq!(r3.error_code(), "REGISTRATION_CLOSED");
}

#[tokio::test]
async fn test_login_lockout_after_five_failures() {
    let app = TestApp::with_settings(|s| {
        s.family_registration_code = CODE.into();
        s.rate_limit_enabled = false;
        s.auth_max_failed_attempts = 5;
        s.auth_lockout_minutes = 15;
    })
    .await;
    let reg = app
        .post(
            "/api/v1/auth/register",
            None,
            register_body("husband", "StrongPassword!1", "남편", CODE),
        )
        .await;
    assert_eq!(reg.status, 201);
    for _ in 0..5 {
        let r = app
            .post(
                "/api/v1/auth/login",
                None,
                json!({"username": "husband", "password": "WrongPassword!"}),
            )
            .await;
        assert_eq!(r.status, 401);
    }
    // 5회 실패 후 올바른 비밀번호를 입력해도 잠금 유지
    let locked = app
        .post(
            "/api/v1/auth/login",
            None,
            json!({"username": "husband", "password": "StrongPassword!1"}),
        )
        .await;
    assert_eq!(locked.status, 429);
    assert_eq!(locked.error_code(), "ACCOUNT_LOCKED");

    // 잠금 시간이 지나면 다시 로그인 가능하고 카운터가 초기화된다
    let mut tx = app.state.db.begin().await.unwrap();
    tx.execute(
        "UPDATE users SET locked_until = $1",
        params![fridge_server::time::utc_now() - chrono::Duration::seconds(1)],
    )
    .await
    .unwrap();
    tx.commit().await.unwrap();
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
            "SELECT failed_login_attempts, locked_until FROM users WHERE username = 'husband'",
            params![],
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

#[tokio::test]
async fn test_docs_disabled_in_production() {
    let app = TestApp::with_settings(|s| {
        s.app_env = "production".into();
        s.jwt_secret_key = "x".repeat(64);
        s.allow_dev_login = false;
        s.family_registration_code = CODE.into();
    })
    .await;
    assert_eq!(app.get("/docs", None).await.status, 404);
    assert_eq!(app.get("/redoc", None).await.status, 404);
    assert_eq!(app.get("/api/v1/openapi.json", None).await.status, 404);
}

#[tokio::test]
async fn test_refresh_token_atomic_update_concurrent_requests() {
    let app = TestApp::with_settings(|s| {
        s.rate_limit_enabled = false;
        s.auth_refresh_reuse_grace_seconds = 0;
    })
    .await;
    let tokens = login(&app, "race_refresh").await;
    let raw = tokens["refresh_token"].as_str().unwrap().to_string();
    let body = json!({"refresh_token": raw});
    let (r1, r2) = tokio::join!(
        app.post("/api/v1/auth/refresh", None, body.clone()),
        app.post("/api/v1/auth/refresh", None, body.clone()),
    );
    let mut codes = vec![r1.status, r2.status];
    codes.sort();
    assert_eq!(codes, vec![200, 401]);
}

#[test]
fn test_rate_limiter_pruning_and_max_keys_bound() {
    // test_media_upload_rate_limit_and_pruning 앞부분: 만료 키 자동 정리
    let limiter = RateLimiter::new(Duration::from_secs(0), 2);
    assert!(limiter.hit("k1", 5));
    std::thread::sleep(Duration::from_millis(2));
    assert!(limiter.hit("k2", 5));
    std::thread::sleep(Duration::from_millis(2));
    assert!(limiter.hit("k3", 5));
    assert!(limiter.len() <= 2);

    // test_rate_limiter_enforces_max_keys_bound
    let limiter = RateLimiter::new(Duration::from_secs(60), 5);
    for i in 0..20 {
        assert!(limiter.hit(&format!("ip-{i}"), 10));
    }
    assert!(limiter.len() <= 5);
}

#[tokio::test]
async fn test_all_tables_created_and_tree_crud_works() {
    let app = TestApp::new().await;
    let mut tx = app.state.db.begin().await.unwrap();
    for table in [
        "users",
        "social_accounts",
        "refresh_tokens",
        "households",
        "household_members",
        "invite_codes",
        "storage_locations",
        "items",
        "activity_logs",
    ] {
        tx.scalar_i64(&format!("SELECT COUNT(*) FROM {table}"), params![])
            .await
            .unwrap_or_else(|e| panic!("{table}: {e:?}"));
    }
    tx.commit().await.unwrap();
    // users → households → members → 장소 트리 → items → activity 는 시드 헬퍼로 검증
    let (_t, hh) = app.seed_owner_household().await;
    assert!(hh > 0);
}

// ---------------------------------------------------------------------------
// Phase 48: 만료된 리프레시 토큰·초대 코드 정리
// ---------------------------------------------------------------------------

async fn scalar(app: &TestApp, sql: &str) -> i64 {
    let mut tx = app.state.db.begin().await.unwrap();
    let n = tx.scalar_i64(sql, params![]).await.unwrap();
    tx.commit().await.unwrap();
    n
}

#[tokio::test]
async fn test_cleanup_removes_only_long_expired_refresh_tokens() {
    use fridge_server::services::auth_cleanup::cleanup_expired_auth_rows;
    let app = TestApp::new().await;
    let now = fridge_server::time::utc_now();

    // 로그인 3번 → 토큰 3개: 하나는 8일 전 만료(삭제 대상), 하나는 1일 전 만료(유예 기간 안), 하나는 유효
    let old = login(&app, "cleanup-user").await;
    let recent = login(&app, "cleanup-user").await;
    let valid = login(&app, "cleanup-user").await;
    for (tokens, days) in [(&old, 8), (&recent, 1)] {
        let hash = fridge_server::security::hash_token(tokens["refresh_token"].as_str().unwrap());
        let mut tx = app.state.db.begin().await.unwrap();
        let n = tx
            .execute(
                "UPDATE refresh_tokens SET expires_at = $1 WHERE token_hash = $2",
                params![now - chrono::Duration::days(days), hash],
            )
            .await
            .unwrap();
        tx.commit().await.unwrap();
        assert_eq!(n, 1);
    }

    let (tokens, invites) = cleanup_expired_auth_rows(&app.state.db).await.unwrap();
    assert_eq!((tokens, invites), (1, 0));
    assert_eq!(
        scalar(&app, "SELECT COUNT(*) AS n FROM refresh_tokens").await,
        2
    );

    // 유효한 토큰은 그대로 갱신된다
    let r = app
        .post(
            "/api/v1/auth/refresh",
            None,
            json!({"refresh_token": valid["refresh_token"]}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    // 지워진 토큰은 만료 토큰과 같은 응답을 받는다
    let r = app
        .post(
            "/api/v1/auth/refresh",
            None,
            json!({"refresh_token": old["refresh_token"]}),
        )
        .await;
    assert_eq!(r.status, 401, "{}", r.text());

    // 다시 돌려도 더 지울 것이 없다
    assert_eq!(
        cleanup_expired_auth_rows(&app.state.db).await.unwrap(),
        (0, 0)
    );
}

#[tokio::test]
async fn test_cleanup_keeps_revoked_but_unexpired_refresh_tokens() {
    use fridge_server::services::auth_cleanup::cleanup_expired_auth_rows;
    let app = TestApp::new().await;
    let tokens = login(&app, "rotate-user").await;
    // 갱신하면 이전 토큰은 폐기 표시만 되고 남는다 (재사용 탐지용)
    let r = app
        .post(
            "/api/v1/auth/refresh",
            None,
            json!({"refresh_token": tokens["refresh_token"]}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    assert_eq!(
        scalar(
            &app,
            "SELECT COUNT(*) AS n FROM refresh_tokens WHERE revoked_at IS NOT NULL"
        )
        .await,
        1
    );

    assert_eq!(
        cleanup_expired_auth_rows(&app.state.db).await.unwrap(),
        (0, 0)
    );
    assert_eq!(
        scalar(&app, "SELECT COUNT(*) AS n FROM refresh_tokens").await,
        2
    );
}

#[tokio::test]
async fn test_cleanup_removes_only_long_expired_invite_codes() {
    use fridge_server::services::auth_cleanup::cleanup_expired_auth_rows;
    let app = TestApp::new().await;
    let (token, household_id) = app.setup_household().await;
    let mut codes = Vec::new();
    for _ in 0..3 {
        let invite = app
            .post(
                &format!("/api/v1/households/{household_id}/invites"),
                Some(&token),
                json!({}),
            )
            .await;
        assert!(matches!(invite.status, 200 | 201), "{}", invite.text());
        codes.push(invite.json()["code"].as_str().unwrap().to_string());
    }
    let now = fridge_server::time::utc_now();
    for (code, days) in [(&codes[0], 8), (&codes[1], 1)] {
        let mut tx = app.state.db.begin().await.unwrap();
        tx.execute(
            "UPDATE invite_codes SET expires_at = $1 WHERE code = $2",
            params![now - chrono::Duration::days(days), code.as_str()],
        )
        .await
        .unwrap();
        tx.commit().await.unwrap();
    }

    let (_, invites) = cleanup_expired_auth_rows(&app.state.db).await.unwrap();
    assert_eq!(invites, 1);
    assert_eq!(
        scalar(&app, "SELECT COUNT(*) AS n FROM invite_codes").await,
        2
    );
    assert_eq!(
        scalar(&app, "SELECT COUNT(*) AS n FROM households").await,
        1
    );
}

/// Phase 65: 폐기된 토큰 재사용 처리는 진행 중인(미커밋) 회전이 끝난 뒤 새 토큰까지 폐기한다.
#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
async fn test_refresh_reuse_waits_for_in_flight_rotation() {
    use fridge_server::services::household_lock::lock_user_refresh_tokens;
    // 유예 시간 0: 재사용 처리가 진행 중인 회전을 기다린 뒤 새 토큰까지 폐기하는지 본다
    let app = TestApp::with_settings(|s| s.auth_refresh_reuse_grace_seconds = 0).await;
    if app.state.db.kind() != fridge_server::db::DbKind::Postgres {
        return;
    }
    let tokens = login(&app, "inflight").await;
    let old = tokens["refresh_token"].as_str().unwrap().to_string();
    let rotated = app
        .post("/api/v1/auth/refresh", None, json!({"refresh_token": old}))
        .await;
    assert_eq!(rotated.status, 200, "{}", rotated.text());
    let user_id = scalar(
        &app,
        "SELECT user_id AS n FROM refresh_tokens ORDER BY id DESC LIMIT 1",
    )
    .await;

    // 회전처럼: 사용자 잠금을 잡고 새 토큰을 넣은 채 잠시 커밋하지 않는다
    let raw = fridge_server::security::generate_refresh_token();
    let now = fridge_server::time::utc_now();
    let mut tx = app.state.db.begin().await.unwrap();
    lock_user_refresh_tokens(&mut tx, user_id).await.unwrap();
    tx.execute(
        "INSERT INTO refresh_tokens (user_id, token_hash, expires_at, revoked_at, created_at) \
         VALUES ($1, $2, $3, $4, $5)",
        params![
            user_id,
            fridge_server::security::hash_token(&raw),
            now + chrono::Duration::days(30),
            None::<chrono::DateTime<chrono::Utc>>,
            now
        ],
    )
    .await
    .unwrap();
    let rotation = async move {
        tokio::time::sleep(Duration::from_millis(300)).await;
        tx.commit().await.unwrap();
    };
    let ((), reuse) = tokio::join!(
        rotation,
        app.post("/api/v1/auth/refresh", None, json!({"refresh_token": old}))
    );
    assert_eq!(reuse.status, 401, "{}", reuse.text());
    // 재사용 처리가 회전 커밋을 기다렸으므로 그 사이 발급된 토큰도 폐기됐다
    let r = app
        .post("/api/v1/auth/refresh", None, json!({"refresh_token": raw}))
        .await;
    assert_eq!(r.status, 401, "{}", r.text());
}

/// Phase 166: 공개 저장소에 적힌 예시 가입 코드는 운영에서 가입에 쓸 수 없다(기동은 막지 않음).
#[tokio::test]
async fn test_public_example_registration_code_is_refused_in_production() {
    let body = json!({
        "username": "stranger", "password": "password1234",
        "nickname": "모르는사람", "registration_code": CODE
    });
    let configure = |code: &'static str| {
        move |s: &mut Settings| {
            s.app_env = "production".into();
            s.jwt_secret_key = "x".repeat(64);
            s.allow_dev_login = false;
            s.rate_limit_enabled = true;
            s.family_registration_code = code.into();
        }
    };
    let app = TestApp::with_settings(configure(CODE)).await;
    let res = app.post("/api/v1/auth/register", None, body.clone()).await;
    assert_eq!(res.status, 403);
    assert_eq!(res.error_code(), "REGISTRATION_DISABLED");

    // 직접 만든 코드는 그대로 가입된다
    let app = TestApp::with_settings(configure("f3a91c27d5b8e604aa17")).await;
    let mut own = body;
    own["registration_code"] = json!("f3a91c27d5b8e604aa17");
    let res = app.post("/api/v1/auth/register", None, own).await;
    assert_eq!(res.status, 201);
}
