mod common;

use serde_json::json;

#[tokio::test]
async fn health_reports_db_and_release_info() {
    let app = common::TestApp::new().await;
    let r = app.get("/api/v1/health", None).await;
    assert_eq!(r.status, 200);
    let body = r.json();
    assert_eq!(body["status"], "healthy");
    assert_eq!(body["db_provider"], app.state.settings.db_provider.as_str());
    assert_eq!(body["maintenance"], false);
    assert_eq!(body["latest_android_version_code"], json!(null));
    assert!(r.headers.get("x-request-id").is_some());

    std::fs::create_dir_all(&app.state.settings.releases_dir).unwrap();
    std::fs::write(
        std::path::Path::new(&app.state.settings.releases_dir).join("latest.json"),
        r#"{"versionCode": 7, "versionName": "1.0.7"}"#,
    )
    .unwrap();
    let body = app.get("/api/v1/health", None).await.json();
    assert_eq!(body["latest_android_version_code"], 7);
    assert_eq!(body["latest_android_version_name"], "1.0.7");
}

#[tokio::test]
async fn unknown_route_is_fastapi_style_404_and_request_id_is_echoed() {
    let app = common::TestApp::new().await;
    let r = app
        .request(
            axum::http::Method::GET,
            "/api/v1/nope",
            None,
            None,
            &[("x-request-id", "abc-1234")],
        )
        .await;
    assert_eq!(r.status, 404);
    assert_eq!(r.json(), json!({"detail": "Not Found"}));
    assert_eq!(r.headers["x-request-id"], "abc-1234");
}

#[tokio::test]
async fn seed_helpers_work() {
    let app = common::TestApp::new().await;
    let (_token, hh) = app.seed_owner_household().await;
    assert!(hh > 0);
}
