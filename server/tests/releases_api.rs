//! `test_security_hardening.py::test_authenticated_releases_endpoints_and_path_traversal_guard` 포팅
//! + Starlette FileResponse 헤더/Range 동작 검증.

mod common;

use axum::http::Method;
use serde_json::json;
use sha2::{Digest, Sha256};

const APK: &[u8] = b"PK\x03\x04dummy-signed-apk-payload";

fn write_release(dir: &std::path::Path, meta: serde_json::Value) {
    std::fs::create_dir_all(dir).unwrap();
    std::fs::write(dir.join("latest.json"), meta.to_string()).unwrap();
}

#[tokio::test]
async fn authenticated_releases_endpoints_and_path_traversal_guard() {
    let app = common::TestApp::with_settings(|s| {
        s.rate_limit_enabled = true;
        s.rate_limit_release_download_per_minute = 6;
    })
    .await;
    let dir = std::path::PathBuf::from(&app.state.settings.releases_dir);
    std::fs::create_dir_all(&dir).unwrap();
    let sha = hex::encode(Sha256::digest(APK));
    std::fs::write(dir.join("fridge-manager-latest.apk"), APK).unwrap();
    write_release(
        &dir,
        json!({
            "versionName": "0.2.0",
            "versionCode": 25,
            "fileName": "fridge-manager-v0.2.0-b25.apk",
            "latestFileName": "fridge-manager-latest.apk",
            "sha256": sha,
            "sizeBytes": APK.len(),
        }),
    );

    // 1, 2: 비인증 401
    assert_eq!(
        app.get("/api/v1/releases/android/latest", None)
            .await
            .status,
        401
    );
    assert_eq!(
        app.get("/api/v1/releases/android/latest.apk", None)
            .await
            .status,
        401
    );

    let (_uid, token) = app.seed_user("release_user", None).await;

    // 3: 메타데이터
    let meta = app
        .get("/api/v1/releases/android/latest", Some(&token))
        .await;
    assert_eq!(meta.status, 200);
    assert_eq!(
        meta.json(),
        json!({
            "min_android_version_code": 1,
            "latest_android_version_code": 25,
            "latest_android_version_name": "0.2.0",
            "sha256": sha,
            "size_bytes": APK.len(),
            "download_url": "/api/v1/releases/android/latest.apk",
        })
    );
    let keys: Vec<String> = meta.json().as_object().unwrap().keys().cloned().collect();
    assert_eq!(
        keys,
        [
            "min_android_version_code",
            "latest_android_version_code",
            "latest_android_version_name",
            "sha256",
            "size_bytes",
            "download_url"
        ]
    );

    // 4: APK 다운로드
    let apk = app
        .get("/api/v1/releases/android/latest.apk", Some(&token))
        .await;
    assert_eq!(apk.status, 200);
    assert_eq!(apk.bytes, APK);
    let h = &apk.headers;
    assert_eq!(h["cache-control"], "private, no-store");
    assert_eq!(h["x-content-type-options"], "nosniff");
    assert_eq!(h["content-type"], "application/vnd.android.package-archive");
    assert_eq!(
        h["content-disposition"],
        "attachment; filename=\"fridge-manager-latest.apk\""
    );
    assert_eq!(h["accept-ranges"], "bytes");
    assert_eq!(h["content-length"], APK.len().to_string().as_str());
    assert!(h["etag"].to_str().unwrap().starts_with('"'));
    assert!(h["last-modified"].to_str().unwrap().ends_with(" GMT"));

    // 5, 6: Path Traversal 거부
    write_release(
        &dir,
        json!({"versionName": "0.2.1", "versionCode": 26, "latestFileName": "../evil.apk", "sha256": sha}),
    );
    let bad = app
        .get("/api/v1/releases/android/latest", Some(&token))
        .await;
    assert_eq!(bad.status, 200);
    assert_eq!(bad.json()["download_url"], json!(null));
    assert_eq!(bad.json()["latest_android_version_code"], json!(null));
    let r = app
        .get("/api/v1/releases/android/latest.apk", Some(&token))
        .await;
    assert_eq!(r.status, 404);
    assert_eq!(r.error_code(), "RELEASE_NOT_FOUND");

    // 7: 레이트리밋
    let rl = app
        .get("/api/v1/releases/android/latest", Some(&token))
        .await;
    assert_eq!(rl.status, 429);
}

#[tokio::test]
async fn release_metadata_fallbacks_and_range_requests() {
    let app = common::TestApp::with_settings(|s| s.rate_limit_enabled = false).await;
    let (_uid, token) = app.seed_user("release_user", None).await;
    let dir = std::path::PathBuf::from(&app.state.settings.releases_dir);

    // latest.json 없음 → 빈 메타, 다운로드 404
    let r = app
        .get("/api/v1/releases/android/latest", Some(&token))
        .await;
    assert_eq!(r.json()["latest_android_version_code"], json!(null));
    assert_eq!(
        app.get("/api/v1/releases/android/latest.apk", Some(&token))
            .await
            .status,
        404
    );

    // fileName 폴백, 문자열 versionCode, 잘못된 sha → null, sizeBytes 없으면 파일 크기
    std::fs::create_dir_all(&dir).unwrap();
    std::fs::write(dir.join("app-b3.apk"), APK).unwrap();
    write_release(
        &dir,
        json!({"versionCode": "3", "versionName": "", "fileName": "app-b3.apk", "sha256": "xyz"}),
    );
    let r = app
        .get("/api/v1/releases/android/latest", Some(&token))
        .await
        .json();
    assert_eq!(r["latest_android_version_code"], 3);
    assert_eq!(r["latest_android_version_name"], json!(null));
    assert_eq!(r["sha256"], json!(null));
    assert_eq!(r["size_bytes"], APK.len());

    // 파일명에 latest.json 에 적힌 APK 가 없으면 download_url null
    write_release(&dir, json!({"versionCode": 4, "fileName": "missing.apk"}));
    let r = app
        .get("/api/v1/releases/android/latest", Some(&token))
        .await
        .json();
    assert_eq!(r["download_url"], json!(null));
    assert_eq!(r["latest_android_version_code"], json!(null));

    // Range 요청
    write_release(&dir, json!({"versionCode": 3, "fileName": "app-b3.apk"}));
    let r = ranged(&app, &token, "bytes=0-3").await;
    assert_eq!(r.status, 206);
    assert_eq!(r.bytes, &APK[..4]);
    assert_eq!(
        r.headers["content-range"],
        format!("bytes 0-3/{}", APK.len()).as_str()
    );
    assert_eq!(r.headers["content-length"], "4");
    let r = ranged(&app, &token, "bytes=-5").await;
    assert_eq!(r.status, 206);
    assert_eq!(r.bytes, &APK[APK.len() - 5..]);
    let r = ranged(&app, &token, "bytes=1000-").await;
    assert_eq!(r.status, 416);
    assert_eq!(
        r.headers["content-range"],
        format!("bytes */{}", APK.len()).as_str()
    );
    let r = ranged(&app, &token, "chars=0-1").await;
    assert_eq!(r.status, 400);
    let r = ranged(&app, &token, "bytes=0-1,4-5").await;
    assert_eq!(r.status, 206);
    let ct = r.headers["content-type"].to_str().unwrap().to_string();
    assert!(ct.starts_with("multipart/byteranges; boundary="));
    assert_eq!(
        r.headers["content-length"],
        r.bytes.len().to_string().as_str()
    );
    let body = r.text();
    assert!(body.contains("Content-Range: bytes 0-1/"));
    assert!(body.contains("Content-Range: bytes 4-5/"));
    assert!(body.trim_end().ends_with("--"));
}

async fn ranged(app: &common::TestApp, token: &str, range: &str) -> common::TestResponse {
    app.request(
        Method::GET,
        "/api/v1/releases/android/latest.apk",
        Some(token),
        None,
        &[("range", range)],
    )
    .await
}
