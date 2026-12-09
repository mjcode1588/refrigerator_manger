//! `tests/test_feedback.py` + `test_security_hardening.py::test_inbox_access_separation_and_rate_limit` 포팅.

mod common;

use axum::http::Method;
use fridge_server::state::AppState;
use serde_json::{Value, json};

const INBOX_KEY: &str = "inbox_key_1234567890abcdef1234567890";

fn key_headers() -> [(&'static str, &'static str); 1] {
    [("x-inbox-key", INBOX_KEY)]
}

async fn with_key(
    app: &common::TestApp,
    method: Method,
    path: &str,
    body: Option<Value>,
) -> common::TestResponse {
    app.request(method, path, None, body, &key_headers()).await
}

/// 같은 DB 를 공유하면서 설정만 바꾼 새 앱 (Python 의 monkeypatch(settings, ...) 대응, 레이트리미터는 초기화)
fn reconfigure(
    app: &common::TestApp,
    f: impl FnOnce(&mut fridge_server::config::Settings),
) -> common::TestApp {
    let mut settings = (*app.state.settings).clone();
    f(&mut settings);
    let state = AppState::new(settings, app.state.db.clone());
    common::TestApp::from_state(state, tempfile::tempdir().unwrap())
}

#[tokio::test]
async fn feedback_crud_masking_and_status_filter() {
    let app = common::TestApp::new().await;
    let r = app
        .post(
            "/api/v1/feedback",
            None,
            json!({"category": "FEATURE", "title": "테스트", "content": "내용"}),
        )
        .await;
    assert_eq!(r.status, 401);

    let (uid, token) = app.seed_user("피드백테스터", None).await;
    let r = app
        .post(
            "/api/v1/feedback",
            Some(&token),
            json!({
                "category": "FEATURE",
                "title": "바코드 스캔 추가",
                "content": "우유 살 때 바코드로 바로 등록하고 싶어요 Bearer secret999",
                "app_version": "0.1.51 (51)",
            }),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    let created = r.json();
    let fid = created["id"].as_i64().unwrap();
    assert_eq!(created["status"], "OPEN");
    assert_eq!(created["user_id"], uid);
    assert_eq!(created["user_nickname"], "피드백테스터");
    assert_eq!(created["app_version"], "0.1.51 (51)");
    assert!(!created["content"].as_str().unwrap().contains("secret999"));
    let keys: Vec<&String> = created.as_object().unwrap().keys().collect();
    assert_eq!(
        keys,
        [
            "id",
            "user_id",
            "user_nickname",
            "category",
            "title",
            "content",
            "status",
            "app_version",
            "created_at",
            "updated_at"
        ]
    );

    let open = app.get("/api/v1/feedback?status=OPEN", Some(&token)).await;
    assert_eq!(open.status, 200);
    assert_eq!(open.json().as_array().unwrap().len(), 1);

    let p = app
        .patch(
            &format!("/api/v1/feedback/{fid}"),
            Some(&token),
            json!({"status": "DONE"}),
        )
        .await;
    assert_eq!(p.status, 200);
    assert_eq!(p.json()["status"], "DONE");
    assert_eq!(p.json()["user_nickname"], "피드백테스터");

    assert_eq!(
        app.get("/api/v1/feedback?status=OPEN", Some(&token))
            .await
            .json(),
        json!([])
    );
    assert_eq!(
        app.get("/api/v1/feedback?status=DONE", Some(&token))
            .await
            .json()
            .as_array()
            .unwrap()
            .len(),
        1
    );

    let (_, other) = app.seed_user("다른구성원", None).await;
    let r = app
        .delete(&format!("/api/v1/feedback/{fid}"), Some(&other))
        .await;
    assert_eq!(r.status, 403);
    assert_eq!(r.error_code(), "FORBIDDEN");

    let r = app
        .delete(&format!("/api/v1/feedback/{fid}"), Some(&token))
        .await;
    assert_eq!(r.status, 204);
    assert_eq!(
        app.get("/api/v1/feedback", Some(&token)).await.json(),
        json!([])
    );
    let r = app
        .delete(&format!("/api/v1/feedback/{fid}"), Some(&token))
        .await;
    assert_eq!(r.status, 404);
    assert_eq!(r.error_code(), "FEEDBACK_NOT_FOUND");
}

#[tokio::test]
async fn feedback_validation() {
    let app = common::TestApp::with_settings(|s| s.rate_limit_enabled = false).await;
    let (_uid, token) = app.seed_user("검증", None).await;
    for bad in [
        json!({"title": "t"}),
        json!({"content": "c"}),
        json!({"title": "", "content": "c"}),
        json!({"title": "t", "content": "c", "category": "OTHER"}),
        json!({"title": "t".repeat(121), "content": "c"}),
        json!({"title": "t", "content": "c".repeat(4001)}),
        json!({"title": "t", "content": "c", "app_version": "v".repeat(65)}),
    ] {
        let r = app
            .post("/api/v1/feedback", Some(&token), bad.clone())
            .await;
        assert_eq!(r.status, 422, "{bad}: {}", r.text());
    }
    let r = app
        .post(
            "/api/v1/feedback",
            Some(&token),
            json!({"title": "   ", "content": "c"}),
        )
        .await;
    assert_eq!(r.status, 400);
    assert_eq!(r.error_code(), "INVALID_FEEDBACK");

    // category 기본값 FEATURE, 빈 app_version → null
    let r = app
        .post(
            "/api/v1/feedback",
            Some(&token),
            json!({"title": " 제목 ", "content": "내용", "app_version": ""}),
        )
        .await;
    assert_eq!(r.status, 201);
    let b = r.json();
    assert_eq!(b["category"], "FEATURE");
    assert_eq!(b["title"], "제목");
    assert_eq!(b["app_version"], json!(null));
    let fid = b["id"].as_i64().unwrap();

    for q in ["?status=CLOSED", "?limit=0", "?limit=101", "?limit=x"] {
        let r = app.get(&format!("/api/v1/feedback{q}"), Some(&token)).await;
        assert_eq!(r.status, 422, "{q}");
    }
    let r = app
        .patch(
            &format!("/api/v1/feedback/{fid}"),
            Some(&token),
            json!({"status": "CLOSED"}),
        )
        .await;
    assert_eq!(r.status, 422);
    let r = app
        .patch(
            "/api/v1/feedback/999999",
            Some(&token),
            json!({"status": "DONE"}),
        )
        .await;
    assert_eq!(r.status, 404);
    assert_eq!(r.error_code(), "FEEDBACK_NOT_FOUND");

    // 같은 상태로 변경하면 updated_at 은 그대로
    let before = app.get("/api/v1/feedback", Some(&token)).await.json()[0].clone();
    let after = app
        .patch(
            &format!("/api/v1/feedback/{fid}"),
            Some(&token),
            json!({"status": "OPEN"}),
        )
        .await
        .json();
    assert_eq!(before["updated_at"], after["updated_at"]);
    let changed = app
        .patch(
            &format!("/api/v1/feedback/{fid}"),
            Some(&token),
            json!({"status": "IN_PROGRESS"}),
        )
        .await
        .json();
    assert_eq!(changed["status"], "IN_PROGRESS");
    assert_eq!(changed["created_at"], before["created_at"]);
}

#[tokio::test]
async fn feedback_inbox_key_can_read_and_mark_done_but_cannot_delete() {
    let app = common::TestApp::with_settings(|s| s.inbox_read_key = INBOX_KEY.into()).await;
    let (_uid, token) = app.seed_user("피드백테스터", None).await;
    let created = app
        .post(
            "/api/v1/feedback",
            Some(&token),
            json!({"category": "UI", "title": "다크모드", "content": "밤에 눈부셔요"}),
        )
        .await
        .json();
    let fid = created["id"].as_i64().unwrap();

    let list = with_key(&app, Method::GET, "/api/v1/feedback?status=OPEN", None).await;
    assert_eq!(list.json().as_array().unwrap().len(), 1);
    let p = with_key(
        &app,
        Method::PATCH,
        &format!("/api/v1/feedback/{fid}"),
        Some(json!({"status": "DONE"})),
    )
    .await;
    assert_eq!(p.status, 200);
    assert_eq!(p.json()["status"], "DONE");

    let d = with_key(
        &app,
        Method::DELETE,
        &format!("/api/v1/feedback/{fid}"),
        None,
    )
    .await;
    assert_eq!(d.status, 401);
}

#[tokio::test]
async fn inbox_access_separation_and_rate_limit() {
    let app = common::TestApp::with_settings(|s| {
        s.inbox_read_key = INBOX_KEY.into();
        s.inbox_admin_usernames = String::new();
        s.rate_limit_enabled = false;
    })
    .await;
    let (_alice_id, alice) = app.seed_user("앨리스", Some("alice_op")).await;
    let (_bob_id, bob) = app.seed_user("밥", Some("bob_user")).await;

    for (tok, text) in [(&alice, "alice diagnostic"), (&bob, "bob diagnostic")] {
        let r = app
            .post(
                "/api/v1/diagnostics/reports",
                Some(tok),
                json!({"app_version": "0.1.60", "payload_text": text}),
            )
            .await;
        assert_eq!(r.status, 201);
    }
    let alice_fb = app
        .post(
            "/api/v1/feedback",
            Some(&alice),
            json!({"category": "FEATURE", "title": "앨리스 메모", "content": "내용 A"}),
        )
        .await
        .json()["id"]
        .as_i64()
        .unwrap();
    let bob_fb = app
        .post(
            "/api/v1/feedback",
            Some(&bob),
            json!({"category": "BUG", "title": "밥 메모", "content": "내용 B"}),
        )
        .await
        .json()["id"]
        .as_i64()
        .unwrap();

    // 일반 사용자는 본인 것만
    let bob_diags = app
        .get("/api/v1/diagnostics/reports", Some(&bob))
        .await
        .json();
    assert_eq!(bob_diags.as_array().unwrap().len(), 1);
    assert_eq!(bob_diags[0]["payload_text"], "bob diagnostic");
    let bob_fbs = app.get("/api/v1/feedback", Some(&bob)).await.json();
    let ids: Vec<i64> = bob_fbs
        .as_array()
        .unwrap()
        .iter()
        .map(|f| f["id"].as_i64().unwrap())
        .collect();
    assert_eq!(ids, [bob_fb]);

    let r = app
        .patch(
            &format!("/api/v1/feedback/{alice_fb}"),
            Some(&bob),
            json!({"status": "DONE"}),
        )
        .await;
    assert_eq!(r.status, 403);
    assert_eq!(r.error_code(), "FORBIDDEN");

    // X-Inbox-Key 는 전체 조회 + 타인 항목 상태 변경 가능
    let r = with_key(&app, Method::GET, "/api/v1/diagnostics/reports", None).await;
    assert_eq!(r.json().as_array().unwrap().len(), 2);
    let r = with_key(&app, Method::GET, "/api/v1/feedback", None).await;
    assert_eq!(r.json().as_array().unwrap().len(), 2);
    let r = with_key(
        &app,
        Method::PATCH,
        &format!("/api/v1/feedback/{alice_fb}"),
        Some(json!({"status": "IN_PROGRESS"})),
    )
    .await;
    assert_eq!(r.status, 200);

    // INBOX_ADMIN_USERNAMES 운영자 계정은 JWT 로도 전체 조회·상태 변경
    let app2 = reconfigure(&app, |s| s.inbox_admin_usernames = "Alice_OP".into());
    assert_eq!(
        app2.get("/api/v1/diagnostics/reports", Some(&alice))
            .await
            .json()
            .as_array()
            .unwrap()
            .len(),
        2
    );
    assert_eq!(
        app2.get("/api/v1/feedback", Some(&alice))
            .await
            .json()
            .as_array()
            .unwrap()
            .len(),
        2
    );
    let r = app2
        .patch(
            &format!("/api/v1/feedback/{bob_fb}"),
            Some(&alice),
            json!({"status": "DONE"}),
        )
        .await;
    assert_eq!(r.status, 200);
    // bob 은 여전히 본인 것만
    assert_eq!(
        app2.get("/api/v1/feedback", Some(&bob))
            .await
            .json()
            .as_array()
            .unwrap()
            .len(),
        1
    );

    // 인박스 레이트리밋 (진단·피드백 공용 버킷)
    let app3 = reconfigure(&app2, |s| {
        s.rate_limit_enabled = true;
        s.rate_limit_inbox_per_minute = 2;
    });
    assert_eq!(
        with_key(&app3, Method::GET, "/api/v1/diagnostics/reports", None)
            .await
            .status,
        200
    );
    assert_eq!(
        with_key(&app3, Method::GET, "/api/v1/feedback", None)
            .await
            .status,
        200
    );
    let r = with_key(&app3, Method::GET, "/api/v1/diagnostics/reports", None).await;
    assert_eq!(r.status, 429);
    assert_eq!(r.error_code(), "RATE_LIMITED");
}
