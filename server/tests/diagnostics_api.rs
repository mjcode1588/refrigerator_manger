//! `tests/test_diagnostics.py` 포팅.

mod common;

use fridge_server::params;
use fridge_server::services::diagnostics::sanitize_diagnostic_text;
use fridge_server::time::utc_now;
use serde_json::json;

const INBOX_KEY: &str = "inbox_key_1234567890abcdef1234567890";

#[test]
fn sanitize_diagnostic_text_redacts_secrets_and_truncates() {
    let raw = "Authorization: Bearer abc123.def456.ghi789\n\
               jwt=eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.abcDEF1234567890\n\
               {\"password\": \"mySecretPassword!\", \"refresh_token\": \"tok_xyz_999\"}\n\
               key=sk-proj-1234567890abcdef\n\
               contact=family.user@example.com";
    let cleaned = sanitize_diagnostic_text(raw, 2000);
    for secret in [
        "abc123.def456.ghi789",
        "eyJhbGciOiJIUzI1NiJ9",
        "mySecretPassword!",
        "tok_xyz_999",
        "sk-proj-1234567890abcdef",
        "family.user@example.com",
    ] {
        assert!(!cleaned.contains(secret), "{secret} leaked: {cleaned}");
    }
    assert!(cleaned.contains("[REDACTED]"));

    let truncated = sanitize_diagnostic_text(&"A".repeat(500), 100);
    assert!(truncated.chars().count() <= 100);
    assert!(truncated.ends_with("[TRUNCATED]"));
}

#[tokio::test]
async fn diagnostic_reports_create_list_and_auth() {
    let app = common::TestApp::new().await;
    let unauth = app
        .post(
            "/api/v1/diagnostics/reports",
            None,
            json!({"app_version": "0.1.50 (50)", "payload_text": "sample log"}),
        )
        .await;
    assert_eq!(unauth.status, 401);

    let (uid, token) = app.seed_user("진단테스터", None).await;
    let r = app
        .post(
            "/api/v1/diagnostics/reports",
            Some(&token),
            json!({
                "app_version": "0.1.50 (50)",
                "device_model": "SM-S911N",
                "android_version": "15",
                "event_count": 2,
                "summary": "메인 동기화 오류 확인 Bearer topsecret123",
                "payload_text": "GET /items failed\nAuthorization: Bearer topsecret123\nuser@test.com",
            }),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    let created = r.json();
    assert!(created["id"].as_i64().unwrap() > 0);
    let keys: Vec<&String> = created.as_object().unwrap().keys().collect();
    assert_eq!(keys, ["id", "created_at", "expires_at"]);
    let c = chrono::DateTime::parse_from_rfc3339(created["created_at"].as_str().unwrap()).unwrap();
    let e = chrono::DateTime::parse_from_rfc3339(created["expires_at"].as_str().unwrap()).unwrap();
    assert_eq!(e - c, chrono::Duration::days(14));

    let list = app
        .get("/api/v1/diagnostics/reports?limit=10", Some(&token))
        .await;
    assert_eq!(list.status, 200);
    let items = list.json();
    assert_eq!(items.as_array().unwrap().len(), 1);
    let it = &items[0];
    assert_eq!(it["app_version"], "0.1.50 (50)");
    assert_eq!(it["device_model"], "SM-S911N");
    assert_eq!(it["android_version"], "15");
    assert_eq!(it["event_count"], 2);
    assert_eq!(it["user_id"], uid);
    assert_eq!(it["user_nickname"], "진단테스터");
    assert!(
        !it["payload_text"]
            .as_str()
            .unwrap()
            .contains("topsecret123")
    );
    assert!(!it["summary"].as_str().unwrap().contains("topsecret123"));
    assert!(
        !it["payload_text"]
            .as_str()
            .unwrap()
            .contains("user@test.com")
    );
    let keys: Vec<&String> = it.as_object().unwrap().keys().collect();
    assert_eq!(
        keys,
        [
            "id",
            "user_id",
            "user_nickname",
            "app_version",
            "device_model",
            "android_version",
            "event_count",
            "summary",
            "payload_text",
            "created_at",
            "expires_at"
        ]
    );
}

#[tokio::test]
async fn diagnostic_report_validation_and_optional_fields() {
    let app = common::TestApp::with_settings(|s| s.rate_limit_enabled = false).await;
    let (_uid, token) = app.seed_user("검증", None).await;
    let url = "/api/v1/diagnostics/reports";
    for bad in [
        json!({"payload_text": "x"}),
        json!({"app_version": "", "payload_text": "x"}),
        json!({"app_version": "1", "payload_text": ""}),
        json!({"app_version": "1", "payload_text": "x", "event_count": 501}),
        json!({"app_version": "1", "payload_text": "x", "event_count": -1}),
        json!({"app_version": "1".repeat(65), "payload_text": "x"}),
        json!({"app_version": "1", "payload_text": "x", "summary": "s".repeat(301)}),
        json!({"app_version": "1", "payload_text": "x".repeat(65_537)}),
    ] {
        let r = app.post(url, Some(&token), bad.clone()).await;
        assert_eq!(r.status, 422, "{}", r.text());
    }
    // 공백뿐인 로그는 마스킹 후 비어 있으므로 400
    let r = app
        .post(
            url,
            Some(&token),
            json!({"app_version": "1", "payload_text": "   "}),
        )
        .await;
    assert_eq!(r.status, 400);
    assert_eq!(r.error_code(), "EMPTY_DIAGNOSTIC_REPORT");

    let r = app
        .post(
            url,
            Some(&token),
            json!({"app_version": "  0.1.0  ", "device_model": "", "summary": "", "payload_text": "ok"}),
        )
        .await;
    assert_eq!(r.status, 201);
    let items = app.get(url, Some(&token)).await.json();
    assert_eq!(items[0]["app_version"], "0.1.0");
    assert_eq!(items[0]["device_model"], json!(null));
    assert_eq!(items[0]["android_version"], json!(null));
    assert_eq!(items[0]["summary"], json!(null));
    assert_eq!(items[0]["event_count"], 0);

    for bad_q in ["?limit=0", "?limit=51", "?limit=abc"] {
        let r = app.get(&format!("{url}{bad_q}"), Some(&token)).await;
        assert_eq!(r.status, 422, "{bad_q}");
    }
}

#[tokio::test]
async fn expired_diagnostic_reports_auto_cleaned_on_list() {
    let app = common::TestApp::new().await;
    let (_uid, token) = app.seed_user("진단테스터", None).await;
    let r = app
        .post(
            "/api/v1/diagnostics/reports",
            Some(&token),
            json!({"app_version": "0.1.50 (50)", "payload_text": "old expired log"}),
        )
        .await;
    assert_eq!(r.status, 201);
    let id = r.json()["id"].as_i64().unwrap();

    let mut tx = app.state.db.begin().await.unwrap();
    tx.execute(
        "UPDATE diagnostic_reports SET expires_at = $1 WHERE id = $2",
        params![utc_now() - chrono::Duration::hours(1), id],
    )
    .await
    .unwrap();
    tx.commit().await.unwrap();

    let list = app.get("/api/v1/diagnostics/reports", Some(&token)).await;
    assert_eq!(list.status, 200);
    assert_eq!(list.json(), json!([]));
    let mut tx = app.state.db.begin().await.unwrap();
    let n = tx
        .scalar_i64("SELECT COUNT(*) FROM diagnostic_reports", params![])
        .await
        .unwrap();
    tx.commit().await.unwrap();
    assert_eq!(n, 0);
}

#[tokio::test]
async fn inbox_read_key_grants_scoped_read_only_access() {
    let app = common::TestApp::with_settings(|s| s.inbox_read_key = INBOX_KEY.into()).await;
    let (_uid, token) = app.seed_user("진단테스터", None).await;
    let r = app
        .post(
            "/api/v1/diagnostics/reports",
            Some(&token),
            json!({"app_version": "0.1.51 (51)", "payload_text": "scoped key test"}),
        )
        .await;
    assert_eq!(r.status, 201);

    let ok = get_with(&app, INBOX_KEY).await;
    assert_eq!(ok.status, 200);
    assert_eq!(ok.json().as_array().unwrap().len(), 1);

    let bad = get_with(&app, "wrong-key").await;
    assert_eq!(bad.status, 401);
    assert_eq!(bad.error_code(), "INVALID_INBOX_KEY");
}

#[tokio::test]
async fn short_inbox_key_is_never_accepted() {
    let app = common::TestApp::with_settings(|s| s.inbox_read_key = "short-key".into()).await;
    let r = app
        .request(
            axum::http::Method::GET,
            "/api/v1/diagnostics/reports",
            None,
            None,
            &[("x-inbox-key", "short-key")],
        )
        .await;
    assert_eq!(r.status, 401);
}

#[tokio::test]
async fn diagnostic_report_rate_limited() {
    let app = common::TestApp::with_settings(|s| {
        s.rate_limit_enabled = true;
        s.rate_limit_diagnostic_report_per_minute = 2;
    })
    .await;
    let (_uid, token) = app.seed_user("진단", None).await;
    let body = json!({"app_version": "1", "payload_text": "x"});
    let mut statuses = Vec::new();
    for _ in 0..3 {
        statuses.push(
            app.post("/api/v1/diagnostics/reports", Some(&token), body.clone())
                .await
                .status,
        );
    }
    assert_eq!(statuses, [201, 201, 429]);
    // 비인증 요청도 레이트리밋이 먼저 적용된다
    let r = app
        .post("/api/v1/diagnostics/reports", None, body.clone())
        .await;
    assert_eq!(r.status, 429);
}

async fn get_with(app: &common::TestApp, key: &str) -> common::TestResponse {
    app.request(
        axum::http::Method::GET,
        "/api/v1/diagnostics/reports",
        None,
        None,
        &[("x-inbox-key", key)],
    )
    .await
}

/// Phase 71: 진단 리포트·기능 제안은 사용자별 최근 24시간 각 20건까지 (IP 분당 제한과 별개).
#[tokio::test]
async fn daily_submission_limit_per_user_and_kind() {
    use fridge_server::services::diagnostics::DAILY_SUBMISSION_LIMIT;
    // IP 분당 제한과 섞이지 않도록 끈다
    let app = common::TestApp::with_settings(|s| s.rate_limit_enabled = false).await;
    let (uid, token) = app.seed_user("하루한도", None).await;
    let (_other, other_token) = app.seed_user("다른사람", None).await;

    // 한도 직전까지 채운다 (25시간 전 기록은 세지 않음)
    let mut tx = app.state.db.begin().await.unwrap();
    for i in 0..DAILY_SUBMISSION_LIMIT {
        let created = if i == 0 {
            utc_now() - chrono::Duration::hours(25)
        } else {
            utc_now()
        };
        for sql in [
            "INSERT INTO diagnostic_reports (user_id, app_version, event_count, payload_text, created_at, expires_at) \
             VALUES ($1, '1', 0, 'x', $2, $3)",
            "INSERT INTO feature_requests (user_id, category, title, content, status, created_at, updated_at) \
             VALUES ($1, 'FEATURE', 't', 'c', 'OPEN', $2, $3)",
        ] {
            tx.execute(
                sql,
                params![uid, created, utc_now() + chrono::Duration::days(14)],
            )
            .await
            .unwrap();
        }
    }
    tx.commit().await.unwrap();

    let report = json!({"app_version": "1", "payload_text": "x"});
    let idea = json!({"title": "제목", "content": "내용"});
    // 24시간 안 19건 → 20번째는 통과, 21번째는 429
    let r = app
        .post("/api/v1/diagnostics/reports", Some(&token), report.clone())
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    let r = app
        .post("/api/v1/diagnostics/reports", Some(&token), report.clone())
        .await;
    assert_eq!(r.status, 429, "{}", r.text());
    assert_eq!(r.error_code(), "DAILY_SUBMISSION_LIMIT");

    let r = app
        .post("/api/v1/feedback", Some(&token), idea.clone())
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    let r = app
        .post("/api/v1/feedback", Some(&token), idea.clone())
        .await;
    assert_eq!(r.status, 429, "{}", r.text());
    assert_eq!(r.error_code(), "DAILY_SUBMISSION_LIMIT");

    // 다른 사용자는 영향 없음
    let r = app
        .post("/api/v1/diagnostics/reports", Some(&other_token), report)
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    let r = app.post("/api/v1/feedback", Some(&other_token), idea).await;
    assert_eq!(r.status, 201, "{}", r.text());
}
