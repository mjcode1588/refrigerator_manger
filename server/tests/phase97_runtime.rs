//! Phase 97 — APK 응답 압축 제외, JSON 응답은 계속 압축.

mod common;

use axum::http::Method;
use serde_json::json;
use sha2::{Digest, Sha256};

#[tokio::test]
async fn apk_download_is_not_gzipped_but_json_still_is() {
    let app = common::TestApp::new().await;
    let dir = std::path::PathBuf::from(&app.state.settings.releases_dir);
    std::fs::create_dir_all(&dir).unwrap();
    // 압축 기준(500바이트)을 넘는 크기
    let mut apk = b"PK\x03\x04".to_vec();
    apk.extend(std::iter::repeat_n(b'a', 4096));
    std::fs::write(dir.join("fridge-manager-v1-b9.apk"), &apk).unwrap();
    std::fs::write(
        dir.join("latest.json"),
        json!({
            "versionName": "1.0.9",
            "versionCode": 9,
            "fileName": "fridge-manager-v1-b9.apk",
            "sha256": hex::encode(Sha256::digest(&apk)),
            "sizeBytes": apk.len(),
        })
        .to_string(),
    )
    .unwrap();
    let (_uid, token) = app.seed_user("apk_user", None).await;

    let r = app
        .request(
            Method::GET,
            "/api/v1/releases/android/latest.apk",
            Some(&token),
            None,
            &[("accept-encoding", "gzip")],
        )
        .await;
    assert_eq!(r.status, 200);
    assert!(r.headers.get("content-encoding").is_none());
    assert_eq!(
        r.headers["content-length"].to_str().unwrap(),
        apk.len().to_string()
    );

    // 충분히 큰 JSON 응답은 여전히 gzip
    let (token2, hh) = app.seed_owner_household().await;
    for i in 0..30 {
        let r = app
            .post(
                &format!("/api/v1/households/{hh}/shopping-items"),
                Some(&token2),
                json!({"name": format!("장보기 품목 이름 {i}"), "memo": "메모 ".repeat(10)}),
            )
            .await;
        assert_eq!(r.status, 201, "{}", r.text());
    }
    let r = app
        .request(
            Method::GET,
            &format!("/api/v1/households/{hh}/shopping-items"),
            Some(&token2),
            None,
            &[("accept-encoding", "gzip")],
        )
        .await;
    assert_eq!(r.status, 200);
    assert_eq!(r.headers["content-encoding"], "gzip");
}
