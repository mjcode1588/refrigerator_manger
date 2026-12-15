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

    let dir = std::path::Path::new(&app.state.settings.releases_dir);
    std::fs::create_dir_all(dir).unwrap();
    // Phase 81: `/releases` 가 내려줄 수 없는 버전(파일 이름 없음·안전하지 않음·APK 없음)은 알리지 않는다.
    for meta in [
        r#"{"versionCode": 7, "versionName": "1.0.7"}"#,
        r#"{"versionCode": 7, "versionName": "1.0.7", "fileName": "../x.apk"}"#,
        r#"{"versionCode": 7, "versionName": "1.0.7", "fileName": "app-7.apk"}"#,
    ] {
        std::fs::write(dir.join("latest.json"), meta).unwrap();
        let body = app.get("/api/v1/health", None).await.json();
        assert_eq!(body["latest_android_version_code"], json!(null), "{meta}");
        assert_eq!(body["latest_android_version_name"], json!(null), "{meta}");
    }
    std::fs::write(dir.join("app-7.apk"), b"apk").unwrap();
    // Phase 95: 0·음수·32비트 범위를 넘는 versionCode 는 알리지 않는다.
    for code in ["0", "-3", "3000000000", "true"] {
        std::fs::write(
            dir.join("latest.json"),
            format!(
                r#"{{"versionCode": {code}, "versionName": "1.0.7", "fileName": "app-7.apk"}}"#
            ),
        )
        .unwrap();
        let body = app.get("/api/v1/health", None).await.json();
        assert_eq!(body["latest_android_version_code"], json!(null), "{code}");
        let r = app.get("/api/v1/releases/android/latest", None).await;
        assert_ne!(r.status, 200, "{code}");
    }
    std::fs::write(
        dir.join("latest.json"),
        r#"{"versionCode": 7, "versionName": "1.0.7", "fileName": "app-7.apk"}"#,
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

/// Phase 34: 운영 `.env` 의 `CORS_ALLOW_ORIGINS=*` 로 기동 시 panic 하던 회귀 방지.
/// 요청 Origin 을 반사하되, Phase 71 부터 `*` 일 때는 credentials 를 허용하지 않는다.
#[tokio::test]
async fn cors_wildcard_origin_mirrors_request_origin_without_panic() {
    let app = common::TestApp::with_settings(|s| {
        s.cors_allow_origins = "*".to_string();
    })
    .await;
    let r = app
        .request(
            axum::http::Method::GET,
            "/api/v1/health",
            None,
            None,
            &[("origin", "https://example.app")],
        )
        .await;
    assert_eq!(r.status, 200);
    assert_eq!(
        r.headers["access-control-allow-origin"],
        "https://example.app"
    );
    assert!(
        !r.headers.contains_key("access-control-allow-credentials"),
        "{:?}",
        r.headers
    );
}

#[tokio::test]
async fn cors_explicit_list_only_allows_listed_origins() {
    let app = common::TestApp::with_settings(|s| {
        s.cors_allow_origins = "https://a.example, https://b.example".to_string();
    })
    .await;
    let ok = app
        .request(
            axum::http::Method::GET,
            "/api/v1/health",
            None,
            None,
            &[("origin", "https://b.example")],
        )
        .await;
    assert_eq!(
        ok.headers["access-control-allow-origin"],
        "https://b.example"
    );
    assert_eq!(ok.headers["access-control-allow-credentials"], "true");
    let denied = app
        .request(
            axum::http::Method::GET,
            "/api/v1/health",
            None,
            None,
            &[("origin", "https://evil.example")],
        )
        .await;
    assert!(denied.headers.get("access-control-allow-origin").is_none());
}

/// Phase 81: 점검 모드에서는 `/health`·`/releases/*` 외의 API 를 `503 MAINTENANCE` 로 거절한다.
#[tokio::test]
async fn maintenance_mode_blocks_api_except_health_and_releases() {
    let app = common::TestApp::with_settings(|s| {
        s.maintenance_mode = true;
        s.maintenance_message = Some("  밤 10시까지 점검합니다.  ".to_string());
    })
    .await;
    let health = app.get("/api/v1/health", None).await;
    assert_eq!(health.status, 200);
    assert_eq!(health.json()["maintenance"], true);

    let release = app.get("/api/v1/releases/android/latest", None).await;
    assert_ne!(release.status, 503, "{}", release.text());

    let login = app
        .post(
            "/api/v1/auth/login",
            None,
            json!({"username": "a", "password": "b"}),
        )
        .await;
    assert_eq!(login.status, 503, "{}", login.text());
    assert_eq!(login.error_code(), "MAINTENANCE");
    assert!(
        login.text().contains("밤 10시까지 점검합니다."),
        "{}",
        login.text()
    );
    assert!(login.headers.get("x-request-id").is_some());

    let items = app.get("/api/v1/households/1/items", None).await;
    assert_eq!(items.status, 503);
}
