//! Phase 83 — 카테고리 확인 공유 잠금, 월별 통계 오래된 달, 사진 저장 원자성, 업로드 오류 구분.

mod common;

use axum::body::Body;
use axum::http::{Method, Request};
use common::TestApp;
use fridge_server::db::DbKind;
use fridge_server::params;
use fridge_server::services::categories::validate_category_code;
use serde_json::json;

// Phase 265: 크기 값이 실제 길이와 맞는 파일로 고쳤다(전에는 선언한 끝 뒤에 2바이트가 더 있었다 — 그런 바이트는
// 이제 저장하지 않으므로, 올린 그대로 저장되는지 보는 테스트에는 크기가 맞는 파일을 쓴다).
const VALID_WEBP: &[u8] = b"RIFF\x1c\x00\x00\x00WEBPVP8 \x10\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00";

/// 서울 시간대 역사상 1일 자정이 없거나 두 번인 달도 `500` 없이 계산한다.
#[tokio::test]
async fn monthly_stats_handles_historic_kst_transitions() {
    let app = TestApp::new().await;
    let (token, hh) = app.seed_owner_household().await;
    for month in [
        "1908-04", "1911-12", "1948-06", "1950-04", "1960-05", "2026-12",
    ] {
        let r = app
            .get(
                &format!("/api/v1/households/{hh}/items/stats?month={month}"),
                Some(&token),
            )
            .await;
        assert_eq!(r.status, 200, "{month}: {}", r.text());
        assert_eq!(r.json()["month"], month);
    }
}

async fn issue_detail_key(app: &TestApp, hh: i64, token: &str) -> String {
    let r = app
        .post(
            &format!("/api/v1/households/{hh}/items/photo-upload-url"),
            Some(token),
            json!({"detail_size_bytes": VALID_WEBP.len(), "thumb_size_bytes": VALID_WEBP.len()}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    r.json()["detail_image_key"].as_str().unwrap().to_string()
}

fn put_request(key: &str, token: &str, body: Body) -> Request<Body> {
    Request::builder()
        .method(Method::PUT)
        .uri(format!("/api/v1/media/upload/{key}"))
        .header("content-type", "image/webp")
        .header("authorization", format!("Bearer {token}"))
        .body(body)
        .unwrap()
}

/// 재업로드는 임시 파일에 쓴 뒤 이름을 바꿔 교체하고 임시 파일을 남기지 않는다.
/// 본문 읽기 오류(연결 끊김 등)는 크기 초과(`413`)가 아니라 `400 MEDIA_UPLOAD_INCOMPLETE`.
#[tokio::test]
async fn media_upload_is_atomic_and_body_errors_are_not_413() {
    let app = TestApp::new().await;
    let (token, hh) = app.seed_owner_household().await;
    let key = issue_detail_key(&app, hh, &token).await;

    for _ in 0..2 {
        let r = app
            .request_raw(put_request(&key, &token, Body::from(VALID_WEBP.to_vec())))
            .await;
        assert_eq!(r.status, 200, "{}", r.text());
    }
    let path =
        fridge_server::services::media::resolve_media_path(&app.state.settings, &key).unwrap();
    assert_eq!(std::fs::read(&path).unwrap(), VALID_WEBP);
    let leftovers: Vec<String> = std::fs::read_dir(path.parent().unwrap())
        .unwrap()
        .filter_map(|e| e.ok())
        .map(|e| e.file_name().to_string_lossy().into_owned())
        .filter(|n| n.contains(".tmp-"))
        .collect();
    assert!(leftovers.is_empty(), "{leftovers:?}");

    let stream = futures::stream::iter(vec![
        Ok::<_, std::io::Error>(axum::body::Bytes::from_static(b"RIFF")),
        Err(std::io::Error::new(
            std::io::ErrorKind::ConnectionReset,
            "client went away",
        )),
    ]);
    let r = app
        .request_raw(put_request(&key, &token, Body::from_stream(stream)))
        .await;
    assert_eq!(r.status, 400, "{}", r.text());
    assert_eq!(r.error_code(), "MEDIA_UPLOAD_INCOMPLETE");
    // 실패한 재업로드는 이전 파일을 건드리지 않는다.
    assert_eq!(std::fs::read(&path).unwrap(), VALID_WEBP);

    let big = vec![0u8; app.state.settings.media_max_detail_bytes + 10];
    let r = app
        .request_raw(put_request(&key, &token, Body::from(big)))
        .await;
    assert_eq!(r.status, 413, "{}", r.text());
    assert_eq!(r.error_code(), "MEDIA_FILE_TOO_LARGE");
}

/// PostgreSQL: 카테고리 코드를 확인한 트랜잭션은 커밋 전까지 카테고리 배타 잠금(생성·수정·삭제)을 막는다.
/// 삭제 쪽 일괄 변경이 아직 커밋하지 않은 품목을 못 보고 없는 코드가 남던 경합을 막는다.
#[tokio::test]
async fn category_validation_blocks_category_delete_until_commit() {
    let app = TestApp::new().await;
    let (_token, hh) = app.seed_owner_household().await;
    let mut a = app.state.db.begin().await.unwrap();
    assert_eq!(
        validate_category_code(&mut a, hh, " dairy ").await.unwrap(),
        "DAIRY"
    );
    if a.kind() != DbKind::Postgres {
        // SQLite 는 BEGIN IMMEDIATE 로 쓰기 트랜잭션이 이미 직렬화된다.
        a.commit().await.unwrap();
        return;
    }
    let try_exclusive =
        "SELECT pg_try_advisory_xact_lock(CAST($1 AS INTEGER), CAST($2 AS INTEGER)) AS ok";
    let mut b = app.state.db.begin().await.unwrap();
    let ok: bool = b
        .fetch_one(try_exclusive, params![0x4643_3031i32, hh as i32])
        .await
        .unwrap()
        .get("ok")
        .unwrap();
    assert!(!ok, "카테고리 확인 중에는 배타 잠금을 잡을 수 없어야 한다");
    b.commit().await.unwrap();
    a.commit().await.unwrap();

    let mut c = app.state.db.begin().await.unwrap();
    let ok: bool = c
        .fetch_one(try_exclusive, params![0x4643_3031i32, hh as i32])
        .await
        .unwrap()
        .get("ok")
        .unwrap();
    assert!(ok);
    c.commit().await.unwrap();
}
