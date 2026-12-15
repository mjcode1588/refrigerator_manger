//! FastAPI ↔ Rust 차등 비교(scripts/parity_check.py)에서 발견된 불일치 회귀 테스트.
mod common;

use axum::body::Body;
use axum::http::Request;
use serde_json::json;

#[tokio::test]
async fn array_body_is_rejected_like_pydantic() {
    let app = common::TestApp::new().await;
    let (token, _) = app.seed_owner_household().await;
    let r = app
        .post("/api/v1/households", Some(&token), json!(["배열집", false]))
        .await;
    assert_eq!(r.status, 422, "{}", r.text());
}

#[tokio::test]
async fn health_parses_version_code_like_python_int() {
    let app = common::TestApp::new().await;
    let dir = std::path::Path::new(&app.state.settings.releases_dir);
    std::fs::create_dir_all(dir).unwrap();
    std::fs::write(dir.join("app-14.apk"), b"apk").unwrap();
    std::fs::write(
        dir.join("latest.json"),
        r#"{"versionCode": 14.0, "versionName": 1.5, "fileName": "app-14.apk"}"#,
    )
    .unwrap();
    let body = app.get("/api/v1/health", None).await.json();
    assert_eq!(body["latest_android_version_code"], 14);
    assert_eq!(body["latest_android_version_name"], "1.5");
}

#[tokio::test]
async fn apk_download_with_gzip_does_not_panic() {
    let app = common::TestApp::new().await;
    let (token, _) = app.seed_owner_household().await;
    let dir = std::path::Path::new(&app.state.settings.releases_dir);
    std::fs::create_dir_all(dir).unwrap();
    let apk = vec![7u8; 200_000];
    std::fs::write(dir.join("app-release.apk"), &apk).unwrap();
    std::fs::write(
        dir.join("latest.json"),
        r#"{"versionCode": 3, "versionName": "1.0.3", "fileName": "app-release.apk"}"#,
    )
    .unwrap();
    let req = Request::get("/api/v1/releases/android/latest.apk")
        .header("authorization", format!("Bearer {token}"))
        .header("accept-encoding", "gzip")
        .body(Body::empty())
        .unwrap();
    let r = app.request_raw(req).await;
    assert_eq!(r.status, 200);
    assert!(!r.bytes.is_empty());
}
