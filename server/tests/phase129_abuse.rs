//! Phase 129 — 남용 방지 2: 사진 업로드 할당량, 정리 작업 확대(활동·의견), 동시 요청 상한·상태 확인 캐시,
//! 리프레시 토큰 상한.

mod common;

use std::sync::Arc;
use std::sync::atomic::{AtomicUsize, Ordering};

use axum::body::Body;
use axum::http::{Method, Request};
use chrono::Duration;
use common::{TestApp, TestResponse};
use fridge_server::params;
use fridge_server::routes::auth::MAX_LIVE_REFRESH_TOKENS_PER_USER;
use fridge_server::routes::health::HealthDbCache;
use fridge_server::services::media::{
    MEDIA_UPLOAD_CLEANUP_BATCH, cleanup_unclaimed_media_uploads, generate_item_image_keys,
};
use fridge_server::services::retention::{
    RETENTION_DELETE_BATCH, cleanup_old_activity_logs, cleanup_old_done_feature_requests,
};
use fridge_server::time::utc_now;
use serde_json::json;

// Phase 265: 크기 값이 실제 길이와 맞는 파일로 고쳤다(전에는 선언한 끝 뒤에 2바이트가 더 있었다 — 그런 바이트는
// 이제 저장하지 않으므로, 올린 그대로 저장되는지 보는 테스트에는 크기가 맞는 파일을 쓴다).
const VALID_WEBP: &[u8] = b"RIFF\x1c\x00\x00\x00WEBPVP8 \x10\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00";

async fn issue(app: &TestApp, hh: i64, token: &str) -> TestResponse {
    app.post(
        &format!("/api/v1/households/{hh}/items/photo-upload-url"),
        Some(token),
        json!({"detail_size_bytes": VALID_WEBP.len(), "thumb_size_bytes": VALID_WEBP.len()}),
    )
    .await
}

async fn put_key(app: &TestApp, key: &str, token: &str) -> TestResponse {
    let req = Request::builder()
        .method(Method::PUT)
        .uri(format!("/api/v1/media/upload/{key}"))
        .header("content-type", "image/webp")
        .header("authorization", format!("Bearer {token}"))
        .body(Body::from(VALID_WEBP.to_vec()))
        .unwrap();
    app.request_raw(req).await
}

async fn exec(app: &TestApp, sql: &str, p: Vec<fridge_server::db::Value>) -> u64 {
    let mut tx = app.state.db.begin().await.unwrap();
    let n = tx.execute(sql, p).await.unwrap();
    tx.commit().await.unwrap();
    n
}

async fn count(app: &TestApp, sql: &str, p: Vec<fridge_server::db::Value>) -> i64 {
    let mut tx = app.state.db.begin().await.unwrap();
    let n: i64 = tx.fetch_one(sql, p).await.unwrap().get("n").unwrap();
    tx.commit().await.unwrap();
    n
}

// ---------------------------------------------------------------------------
// 1. 사진 업로드 할당량

#[tokio::test]
async fn photo_upload_url_is_rate_limited_per_ip() {
    let app = TestApp::with_settings(|s| {
        s.rate_limit_enabled = true;
        s.rate_limit_media_upload_url_per_minute = 2;
    })
    .await;
    let (token, hh) = app.seed_owner_household().await;
    assert_eq!(issue(&app, hh, &token).await.status, 200);
    assert_eq!(issue(&app, hh, &token).await.status, 200);
    let r = issue(&app, hh, &token).await;
    assert_eq!(r.status, 429, "{}", r.text());
    assert_eq!(r.error_code(), "RATE_LIMITED");
}

#[tokio::test]
async fn pending_upload_keys_are_capped_per_household() {
    let app = TestApp::with_settings(|s| s.rate_limit_enabled = false).await;
    let (token, hh) = app.seed_owner_household().await;
    // 기본 상한 20개 = 사진 10장 분(키 2개씩)
    for _ in 0..10 {
        let r = issue(&app, hh, &token).await;
        assert_eq!(r.status, 200, "{}", r.text());
    }
    let r = issue(&app, hh, &token).await;
    assert_eq!(r.status, 409, "{}", r.text());
    assert_eq!(r.error_code(), "MEDIA_UPLOAD_LIMIT_REACHED");
    assert_eq!(
        count(
            &app,
            "SELECT COUNT(*) AS n FROM media_uploads WHERE household_id = $1",
            params![hh]
        )
        .await,
        20
    );

    // 다른 가구는 영향 없음
    let (uid2, token2) = app.seed_user("다른집", None).await;
    let hh2 = app.seed_household(uid2, "다른집").await;
    assert_eq!(issue(&app, hh2, &token2).await.status, 200);

    // 만료된 키는 세지 않는다
    exec(
        &app,
        "UPDATE media_uploads SET expires_at = $1 WHERE household_id = $2",
        params![utc_now() - Duration::seconds(1), hh],
    )
    .await;
    assert_eq!(issue(&app, hh, &token).await.status, 200);
}

#[tokio::test]
async fn claimed_keys_do_not_count_as_pending_and_stored_photos_are_capped() {
    let app = TestApp::with_settings(|s| {
        s.rate_limit_enabled = false;
        s.media_max_pending_keys_per_household = 4;
        s.media_max_photos_per_household = 2;
    })
    .await;
    let (token, hh) = app.seed_owner_household().await;
    let locs = app
        .get(
            &format!("/api/v1/households/{hh}/locations?format=flat"),
            Some(&token),
        )
        .await
        .json();
    let loc = locs[0]["id"].as_i64().unwrap();
    for i in 0..2 {
        let v = issue(&app, hh, &token).await.json();
        let d = v["detail_image_key"].as_str().unwrap().to_string();
        let t = v["thumb_image_key"].as_str().unwrap().to_string();
        for k in [&d, &t] {
            assert_eq!(put_key(&app, k, &token).await.status, 200);
        }
        let r = app
            .post(
                &format!("/api/v1/households/{hh}/items"),
                Some(&token),
                json!({"location_id": loc, "name": format!("사진{i}"), "quantity": 1,
                       "detail_image_key": d, "thumb_image_key": t}),
            )
            .await;
        assert_eq!(r.status, 201, "{}", r.text());
    }
    // 품목에 쓰인 키 4개는 미사용 상한(4)에 들지 않지만, 사진 있는 품목이 2개라 저장 상한에 걸린다.
    let r = issue(&app, hh, &token).await;
    assert_eq!(r.status, 409, "{}", r.text());
    assert_eq!(r.error_code(), "MEDIA_QUOTA_EXCEEDED");
    assert!(
        r.json()["error"]["message"]
            .as_str()
            .unwrap()
            .contains("2장")
    );

    // 사진을 지우면 다시 발급된다
    exec(
        &app,
        "UPDATE items SET detail_image_key = NULL, thumb_image_key = NULL WHERE household_id = $1 \
         AND name = $2",
        params![hh, "사진0"],
    )
    .await;
    assert_eq!(issue(&app, hh, &token).await.status, 200);

    // Phase 135: 끝난(소비·폐기) 품목의 사진은 세지 않는다 — 다시 2장이 된 뒤 하나를 소비 처리하면 발급
    exec(
        &app,
        "UPDATE items SET detail_image_key = thumb_image_key WHERE household_id = $1 AND name = $2",
        params![hh, "사진1"],
    )
    .await;
    exec(
        &app,
        "UPDATE items SET thumb_image_key = 'x' WHERE household_id = $1 AND name = $2",
        params![hh, "사진0"],
    )
    .await;
    assert_eq!(
        issue(&app, hh, &token).await.error_code(),
        "MEDIA_QUOTA_EXCEEDED"
    );
    exec(
        &app,
        "UPDATE items SET status = 'CONSUMED' WHERE household_id = $1 AND name = $2",
        params![hh, "사진0"],
    )
    .await;
    assert_eq!(issue(&app, hh, &token).await.status, 200);
}

#[tokio::test]
async fn unclaimed_upload_cleanup_runs_in_batches() {
    let app = TestApp::new().await;
    let (uid, hh) = {
        let (uid, _t) = app.seed_user("정리", None).await;
        (uid, app.seed_household(uid, "정리집").await)
    };
    let total = MEDIA_UPLOAD_CLEANUP_BATCH * 2 + 7;
    let old = utc_now() - Duration::days(3);
    {
        let mut tx = app.state.db.begin().await.unwrap();
        for _ in 0..total {
            let (d, _) = generate_item_image_keys(hh);
            tx.execute(
                "INSERT INTO media_uploads (key, household_id, issued_by, issued_at, expires_at) \
                 VALUES ($1, $2, $3, $4, $5)",
                params![&d, hh, uid, old, old],
            )
            .await
            .unwrap();
        }
        // 아직 유예 안의 키는 남는다 (품목에 쓰인 키는 Phase 62 테스트가 본다)
        let (recent, _) = generate_item_image_keys(hh);
        tx.execute(
            "INSERT INTO media_uploads (key, household_id, issued_by, issued_at, expires_at) \
             VALUES ($1, $2, $3, $4, $5)",
            params![&recent, hh, uid, utc_now(), utc_now()],
        )
        .await
        .unwrap();
        tx.commit().await.unwrap();
    }
    let n = cleanup_unclaimed_media_uploads(&app.state.db, &app.state.settings)
        .await
        .unwrap();
    assert_eq!(n as i64, total);
    assert_eq!(
        count(&app, "SELECT COUNT(*) AS n FROM media_uploads", params![]).await,
        1
    );
}

// ---------------------------------------------------------------------------
// 2. 정리 작업 확대

#[tokio::test]
async fn old_activity_logs_and_done_feedback_are_deleted_in_batches() {
    let app = TestApp::new().await;
    let (uid, _t) = app.seed_user("보존", None).await;
    let hh = app.seed_household(uid, "보존집").await;
    let old = utc_now() - Duration::days(400);
    let recent = utc_now() - Duration::days(10);
    let old_rows = RETENTION_DELETE_BATCH * 2 + 3;
    {
        let mut tx = app.state.db.begin().await.unwrap();
        for i in 0..(old_rows + 5) {
            let at = if i < old_rows { old } else { recent };
            tx.execute(
                "INSERT INTO activity_logs (household_id, actor_user_id, entity_type, entity_id, \
                 action_type, detail_json, created_at) VALUES ($1, $2, 'ITEM', 1, 'CREATE', NULL, $3)",
                params![hh, uid, at],
            )
            .await
            .unwrap();
        }
        for (status, at) in [
            ("DONE", old),
            ("DONE", old),
            ("DONE", recent),
            ("OPEN", old),
            ("IN_PROGRESS", old),
        ] {
            tx.execute(
                "INSERT INTO feature_requests (user_id, category, title, content, status, app_version, \
                 created_at, updated_at) VALUES ($1, 'FEATURE', '제목', '내용', $2, NULL, $3, $4)",
                params![uid, status, at, at],
            )
            .await
            .unwrap();
        }
        tx.commit().await.unwrap();
    }

    // 0 이하면 끔
    assert_eq!(
        cleanup_old_activity_logs(&app.state.db, 0).await.unwrap(),
        0
    );
    assert_eq!(
        cleanup_old_done_feature_requests(&app.state.db, -1)
            .await
            .unwrap(),
        0
    );

    assert_eq!(
        cleanup_old_activity_logs(&app.state.db, 365).await.unwrap() as i64,
        old_rows
    );
    assert_eq!(
        count(&app, "SELECT COUNT(*) AS n FROM activity_logs", params![]).await,
        5
    );
    assert_eq!(
        cleanup_old_done_feature_requests(&app.state.db, 365)
            .await
            .unwrap(),
        2
    );
    assert_eq!(
        count(
            &app,
            "SELECT COUNT(*) AS n FROM feature_requests",
            params![]
        )
        .await,
        3
    );
    // 활동 목록은 남은 기록으로 그대로 동작한다
    let token = fridge_server::security::create_access_token(&app.state.settings, uid);
    let r = app
        .get(&format!("/api/v1/households/{hh}/activities"), Some(&token))
        .await;
    assert_eq!(r.status, 200, "{}", r.text());

    // 주기 작업에서도 설정 값으로 돈다 (남은 것은 모두 기간 안)
    fridge_server::jobs::run_cleanup_once(&app.state).await;
    assert_eq!(
        count(&app, "SELECT COUNT(*) AS n FROM activity_logs", params![]).await,
        5
    );
}

// ---------------------------------------------------------------------------
// 3. 동시 요청 상한·상태 확인

#[tokio::test]
async fn concurrency_limit_sheds_with_server_busy_but_health_stays_open() {
    let app = TestApp::with_settings(|s| s.server_max_concurrent_requests = 2).await;
    let (token, _hh) = app.seed_owner_household().await;
    assert_eq!(app.get("/api/v1/users/me", Some(&token)).await.status, 200);

    // 처리 중인 요청 2개가 허가를 쥐고 있는 상황
    let held = app
        .state
        .request_permits
        .clone()
        .acquire_many_owned(2)
        .await
        .unwrap();
    let r = app.get("/api/v1/users/me", Some(&token)).await;
    assert_eq!(r.status, 503, "{}", r.text());
    assert_eq!(r.error_code(), "SERVER_BUSY");
    assert!(
        r.json()["error"]["message"]
            .as_str()
            .unwrap()
            .contains("잠시 후")
    );
    assert!(r.headers.get("x-request-id").is_some());
    let h = app.get("/api/v1/health", None).await;
    assert_eq!(h.status, 200);
    assert_eq!(h.json()["status"], "healthy");

    drop(held);
    assert_eq!(app.get("/api/v1/users/me", Some(&token)).await.status, 200);
}

#[tokio::test]
async fn concurrency_limit_zero_disables_it() {
    let app = TestApp::with_settings(|s| s.server_max_concurrent_requests = 0).await;
    let (token, _hh) = app.seed_owner_household().await;
    assert_eq!(app.state.request_permits.available_permits(), 0);
    assert_eq!(app.get("/api/v1/users/me", Some(&token)).await.status, 200);
}

#[tokio::test]
async fn health_db_check_is_cached() {
    let cache = HealthDbCache::default();
    let calls = Arc::new(AtomicUsize::new(0));
    for _ in 0..5 {
        let c = calls.clone();
        let ok = cache
            .get_or_check(|| async move {
                c.fetch_add(1, Ordering::SeqCst);
                true
            })
            .await;
        assert!(ok);
    }
    assert_eq!(calls.load(Ordering::SeqCst), 1);

    // 앱에서도: 한 번 확인한 뒤 DB 가 닫혀도 캐시 시간 동안은 같은 응답 모양으로 healthy
    let app = TestApp::new().await;
    let first = app.get("/api/v1/health", None).await;
    assert_eq!(first.status, 200);
    app.state.db.close().await;
    let second = app.get("/api/v1/health", None).await;
    assert_eq!(second.status, 200);
    assert_eq!(second.json(), first.json());
}

// ---------------------------------------------------------------------------
// 4. 리프레시 토큰 상한

#[tokio::test]
async fn live_refresh_tokens_are_capped_without_mass_revocation_on_old_device() {
    let app = TestApp::with_settings(|s| {
        s.rate_limit_enabled = false;
        // 유예 시간이 지난 재사용과 같은 조건 (상한 폐기 토큰은 그래도 전체 폐기를 일으키지 않아야 함)
        s.auth_refresh_reuse_grace_seconds = 0;
    })
    .await;
    let mut refresh = Vec::new();
    for _ in 0..(MAX_LIVE_REFRESH_TOKENS_PER_USER + 2) {
        let r = app
            .post(
                "/api/v1/auth/dev-login",
                None,
                json!({"nickname": "기기많음", "email": null}),
            )
            .await;
        assert_eq!(r.status, 200, "{}", r.text());
        refresh.push(r.json()["refresh_token"].as_str().unwrap().to_string());
    }
    let live = count(
        &app,
        "SELECT COUNT(*) AS n FROM refresh_tokens WHERE revoked_at IS NULL",
        params![],
    )
    .await;
    assert_eq!(live, MAX_LIVE_REFRESH_TOKENS_PER_USER);

    // 가장 오래된 기기가 나중에 토큰을 보내면 401만 — 다른 기기 토큰은 그대로 살아 있다
    let r = app
        .post(
            "/api/v1/auth/refresh",
            None,
            json!({"refresh_token": refresh[0]}),
        )
        .await;
    assert_eq!(r.status, 401, "{}", r.text());
    let live = count(
        &app,
        "SELECT COUNT(*) AS n FROM refresh_tokens WHERE revoked_at IS NULL",
        params![],
    )
    .await;
    assert_eq!(live, MAX_LIVE_REFRESH_TOKENS_PER_USER);

    // 회전도 상한을 지킨다 (이전 토큰 폐기 + 새 토큰 → 개수 그대로), 최신 토큰은 정상 회전
    let latest = refresh.last().unwrap();
    let r = app
        .post(
            "/api/v1/auth/refresh",
            None,
            json!({"refresh_token": latest}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let rotated = r.json()["refresh_token"].as_str().unwrap().to_string();
    assert_eq!(
        count(
            &app,
            "SELECT COUNT(*) AS n FROM refresh_tokens WHERE revoked_at IS NULL",
            params![],
        )
        .await,
        MAX_LIVE_REFRESH_TOKENS_PER_USER
    );

    // 회전으로 폐기된 토큰의 재사용(유예 밖)은 지금처럼 탈취 의심 → 전체 폐기
    let r = app
        .post(
            "/api/v1/auth/refresh",
            None,
            json!({"refresh_token": latest}),
        )
        .await;
    assert_eq!(r.status, 401);
    assert_eq!(
        count(
            &app,
            "SELECT COUNT(*) AS n FROM refresh_tokens WHERE revoked_at IS NULL",
            params![],
        )
        .await,
        0
    );
    let r = app
        .post(
            "/api/v1/auth/refresh",
            None,
            json!({"refresh_token": rotated}),
        )
        .await;
    assert_eq!(r.status, 401);
}
