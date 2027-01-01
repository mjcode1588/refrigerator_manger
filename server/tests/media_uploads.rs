//! Phase 62 — 사진 업로드 키 발급 기록(`media_uploads`)·재사용 방지·미사용 파일 정리.
//!
//! 앱 흐름(키 발급 → detail·thumb 업로드 → 품목 등록·수정)은 그대로 통과하고, 발급되지 않은 키·
//! 다른 사용자·만료·이미 품목에 쓰인 키로의 업로드와 다른 품목이 쓰는 키의 재사용은 거부한다.

mod common;

use axum::body::Body;
use axum::http::{Method, Request};
use common::{TestApp, TestResponse};
use fridge_server::db::DbKind;
use fridge_server::params;
use fridge_server::services::media::{
    cleanup_expired_detail_images, cleanup_unclaimed_media_uploads, generate_item_image_keys,
    resolve_media_path,
};
use serde_json::{Value, json};

// Phase 265: 크기 값이 실제 길이와 맞는 파일로 고쳤다(전에는 선언한 끝 뒤에 2바이트가 더 있었다 — 그런 바이트는
// 이제 저장하지 않으므로, 올린 그대로 저장되는지 보는 테스트에는 크기가 맞는 파일을 쓴다).
const VALID_WEBP: &[u8] = b"RIFF\x1c\x00\x00\x00WEBPVP8 \x10\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00";

async fn put_bytes(app: &TestApp, url: &str, token: &str) -> TestResponse {
    let req = Request::builder()
        .method(Method::PUT)
        .uri(url)
        .header("content-type", "image/webp")
        .header("authorization", format!("Bearer {token}"))
        .body(Body::from(VALID_WEBP.to_vec()))
        .unwrap();
    app.request_raw(req).await
}

async fn put_key(app: &TestApp, key: &str, token: &str) -> TestResponse {
    put_bytes(app, &format!("/api/v1/media/upload/{key}"), token).await
}

/// (token, user_id, household_id, 첫 보관 장소 id)
async fn setup(app: &TestApp, nickname: &str) -> (String, i64, i64, i64) {
    let (uid, token) = app.seed_user(nickname, None).await;
    let hh = app.seed_household(uid, &format!("{nickname}집")).await;
    let locs = app
        .get(
            &format!("/api/v1/households/{hh}/locations?format=flat"),
            Some(&token),
        )
        .await
        .json();
    (token, uid, hh, locs[0]["id"].as_i64().unwrap())
}

/// 키 발급 → (detail_key, thumb_key)
async fn issue(app: &TestApp, hh: i64, token: &str) -> (String, String) {
    let r = app
        .post(
            &format!("/api/v1/households/{hh}/items/photo-upload-url"),
            Some(token),
            json!({"detail_size_bytes": VALID_WEBP.len(), "thumb_size_bytes": VALID_WEBP.len()}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let v = r.json();
    assert_eq!(v["expires_in_seconds"], 300);
    (
        v["detail_image_key"].as_str().unwrap().to_string(),
        v["thumb_image_key"].as_str().unwrap().to_string(),
    )
}

/// 키 발급 + 두 파일 업로드
async fn issue_and_upload(app: &TestApp, hh: i64, token: &str) -> (String, String) {
    let (d, t) = issue(app, hh, token).await;
    for k in [&d, &t] {
        let r = put_key(app, k, token).await;
        assert_eq!(r.status, 200, "{}", r.text());
    }
    (d, t)
}

async fn create_item(app: &TestApp, hh: i64, loc: i64, token: &str, body: Value) -> TestResponse {
    let mut b = json!({"location_id": loc, "name": "사진품목", "quantity": 1});
    for (k, v) in body.as_object().unwrap() {
        b[k] = v.clone();
    }
    app.post(&format!("/api/v1/households/{hh}/items"), Some(token), b)
        .await
}

/// media_uploads 행: Some((claimed_item_id, uploaded 여부))
async fn upload_row(app: &TestApp, key: &str) -> Option<(Option<i64>, bool)> {
    let mut tx = app.state.db.begin().await.unwrap();
    let row = tx
        .fetch_optional(
            "SELECT claimed_item_id, uploaded_at FROM media_uploads WHERE key = $1",
            params![key],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    row.map(|r| {
        let claimed: Option<i64> = r.get("claimed_item_id").unwrap();
        let uploaded: Option<chrono::DateTime<chrono::Utc>> = r.get("uploaded_at").unwrap();
        (claimed, uploaded.is_some())
    })
}

async fn exec(app: &TestApp, sql: &str, p: Vec<fridge_server::db::Value>) {
    let mut tx = app.state.db.begin().await.unwrap();
    tx.execute(sql, p).await.unwrap();
    tx.commit().await.unwrap();
}

fn file_exists(app: &TestApp, key: &str) -> bool {
    resolve_media_path(&app.state.settings, key)
        .unwrap()
        .is_file()
}

#[tokio::test]
async fn app_flow_with_retry_before_claim_then_reupload_rejected() {
    let app = TestApp::new().await;
    let (t, _, hh, loc) = setup(&app, "흐름").await;
    let (d, th) = issue(&app, hh, &t).await;
    assert_eq!(upload_row(&app, &d).await, Some((None, false)));
    assert_eq!(upload_row(&app, &th).await, Some((None, false)));

    // 응답을 못 받은 재시도처럼 같은 사용자가 같은 키로 다시 올려도 된다 (품목 연결 전)
    for _ in 0..2 {
        let r = put_key(&app, &d, &t).await;
        assert_eq!(r.status, 200, "{}", r.text());
        assert_eq!(r.json(), json!({"image_key": d, "status": "uploaded"}));
    }
    assert_eq!(put_key(&app, &th, &t).await.status, 200);
    assert_eq!(upload_row(&app, &d).await, Some((None, true)));

    let r = create_item(
        &app,
        hh,
        loc,
        &t,
        json!({"detail_image_key": d, "thumb_image_key": th}),
    )
    .await;
    assert_eq!(r.status, 201, "{}", r.text());
    let id = r.json()["id"].as_i64().unwrap();
    assert_eq!(upload_row(&app, &d).await, Some((Some(id), true)));
    assert_eq!(upload_row(&app, &th).await, Some((Some(id), true)));

    // 품목에 연결된 뒤에는 덮어쓰기 거부
    let r = put_key(&app, &d, &t).await;
    assert_eq!(r.status, 409);
    assert_eq!(r.error_code(), "MEDIA_ALREADY_UPLOADED");

    // 같은 키를 그대로 보내는 수정은 통과
    let r = app
        .patch(
            &format!("/api/v1/households/{hh}/items/{id}"),
            Some(&t),
            json!({"name": "이름만 변경", "detail_image_key": d, "thumb_image_key": th}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    assert!(file_exists(&app, &d) && file_exists(&app, &th));
    let got = app.get(&format!("/api/v1/media/{d}"), Some(&t)).await;
    assert_eq!(got.status, 200);
}

#[tokio::test]
async fn upload_rejects_unissued_other_user_and_expired_keys() {
    let app = TestApp::with_settings(|s| s.rate_limit_enabled = false).await;
    let (t, _, hh, loc) = setup(&app, "거부").await;
    let (uid2, t2) = app.seed_user("같은집", None).await;
    app.seed_member(hh, uid2).await;

    // 형식은 맞지만 발급되지 않은 키
    let (fake_d, _) = generate_item_image_keys(hh);
    let r = put_key(&app, &fake_d, &t).await;
    assert_eq!(r.status, 404);
    assert_eq!(r.error_code(), "MEDIA_KEY_NOT_ISSUED");
    assert!(!file_exists(&app, &fake_d));
    let r = create_item(&app, hh, loc, &t, json!({"detail_image_key": fake_d})).await;
    assert_eq!(r.status, 400);
    assert_eq!(r.error_code(), "MEDIA_KEY_NOT_ISSUED");

    // 같은 가구의 다른 구성원은 남이 발급받은 키에 올릴 수 없다 (덮어쓰기 방지)
    let (d, th) = issue(&app, hh, &t).await;
    let r = put_key(&app, &d, &t2).await;
    assert_eq!(r.status, 403);
    assert_eq!(r.error_code(), "FORBIDDEN");
    assert!(!file_exists(&app, &d));

    // 업로드 전에는 품목에 연결할 수 없다
    let r = create_item(&app, hh, loc, &t, json!({"detail_image_key": d})).await;
    assert_eq!(r.status, 400);
    assert_eq!(r.error_code(), "MEDIA_NOT_UPLOADED");

    // detail 키를 thumb 칸에 넣을 수 없다
    assert_eq!(put_key(&app, &d, &t).await.status, 200);
    let r = create_item(&app, hh, loc, &t, json!({"thumb_image_key": d})).await;
    assert_eq!(r.status, 400);
    assert_eq!(r.error_code(), "INVALID_MEDIA_KEY");

    // 만료된 키
    let past = chrono::Utc::now() - chrono::Duration::minutes(1);
    exec(
        &app,
        "UPDATE media_uploads SET expires_at = $1 WHERE key = $2",
        params![past, &th],
    )
    .await;
    let r = put_key(&app, &th, &t).await;
    assert_eq!(r.status, 410);
    assert_eq!(r.error_code(), "MEDIA_UPLOAD_EXPIRED");
    assert!(!file_exists(&app, &th));
}

#[tokio::test]
async fn claimed_key_cannot_be_reused_by_another_item() {
    let app = TestApp::new().await;
    let (t, _, hh, loc) = setup(&app, "재사용").await;
    let (d, th) = issue_and_upload(&app, hh, &t).await;
    let a = create_item(
        &app,
        hh,
        loc,
        &t,
        json!({"detail_image_key": d, "thumb_image_key": th}),
    )
    .await;
    assert_eq!(a.status, 201);
    let a_id = a.json()["id"].as_i64().unwrap();

    let r = create_item(
        &app,
        hh,
        loc,
        &t,
        json!({"name": "다른 품목", "detail_image_key": d}),
    )
    .await;
    assert_eq!(r.status, 409);
    assert_eq!(r.error_code(), "MEDIA_KEY_ALREADY_USED");

    let b = create_item(&app, hh, loc, &t, json!({"name": "사진 없는 품목"})).await;
    let b_id = b.json()["id"].as_i64().unwrap();
    let r = app
        .patch(
            &format!("/api/v1/households/{hh}/items/{b_id}"),
            Some(&t),
            json!({"thumb_image_key": th}),
        )
        .await;
    assert_eq!(r.status, 409);
    assert_eq!(r.error_code(), "MEDIA_KEY_ALREADY_USED");

    // 실패한 요청이 A 의 사진을 건드리지 않았다
    assert!(file_exists(&app, &d) && file_exists(&app, &th));
    assert_eq!(upload_row(&app, &d).await, Some((Some(a_id), true)));
    let a_now = app
        .get(&format!("/api/v1/households/{hh}/items/{a_id}"), Some(&t))
        .await
        .json();
    assert_eq!(a_now["detail_image_key"], d.as_str());
    assert_eq!(a_now["thumb_image_key"], th.as_str());
}

#[tokio::test]
async fn replacing_clearing_and_deleting_keep_media_uploads_consistent() {
    let app = TestApp::new().await;
    let (t, _, hh, loc) = setup(&app, "교체").await;
    let (d1, t1) = issue_and_upload(&app, hh, &t).await;
    let id = create_item(
        &app,
        hh,
        loc,
        &t,
        json!({"detail_image_key": d1, "thumb_image_key": t1}),
    )
    .await
    .json()["id"]
        .as_i64()
        .unwrap();
    let item_url = format!("/api/v1/households/{hh}/items/{id}");

    // 사진 교체: 새 키 연결, 이전 키 기록·파일 삭제
    let (d2, t2) = issue_and_upload(&app, hh, &t).await;
    let r = app
        .patch(
            &item_url,
            Some(&t),
            json!({"detail_image_key": d2, "thumb_image_key": t2}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    for k in [&d1, &t1] {
        assert_eq!(upload_row(&app, k).await, None);
        assert!(!file_exists(&app, k));
    }
    for k in [&d2, &t2] {
        assert_eq!(upload_row(&app, k).await, Some((Some(id), true)));
        assert!(file_exists(&app, k));
    }
    // 지워진 이전 키는 다시 쓸 수 없다
    let r = create_item(&app, hh, loc, &t, json!({"detail_image_key": d1})).await;
    assert_eq!(r.error_code(), "MEDIA_KEY_NOT_ISSUED");

    // 사진 삭제
    let r = app
        .patch(&item_url, Some(&t), json!({"clear_images": true}))
        .await;
    assert_eq!(r.status, 200);
    for k in [&d2, &t2] {
        assert_eq!(upload_row(&app, k).await, None);
        assert!(!file_exists(&app, k));
    }

    // 품목 삭제
    let (d3, t3) = issue_and_upload(&app, hh, &t).await;
    let r = app
        .patch(
            &item_url,
            Some(&t),
            json!({"detail_image_key": d3, "thumb_image_key": t3}),
        )
        .await;
    assert_eq!(r.status, 200);
    assert_eq!(app.delete(&item_url, Some(&t)).await.status, 200);
    for k in [&d3, &t3] {
        assert_eq!(upload_row(&app, k).await, None);
        assert!(!file_exists(&app, k));
    }
}

#[tokio::test]
async fn cleanup_removes_unclaimed_expired_uploads_and_keeps_claimed() {
    let app = TestApp::new().await;
    let (t, _, hh, loc) = setup(&app, "정리").await;
    // 품목 등록이 실패해 남은 업로드
    let (orphan_d, orphan_t) = issue_and_upload(&app, hh, &t).await;
    // 발급만 받고 올리지 않은 키
    let (never_d, never_t) = issue(&app, hh, &t).await;
    // 품목에 연결된 키
    let (used_d, used_t) = issue_and_upload(&app, hh, &t).await;
    let r = create_item(
        &app,
        hh,
        loc,
        &t,
        json!({"detail_image_key": used_d, "thumb_image_key": used_t}),
    )
    .await;
    assert_eq!(r.status, 201);
    // 아직 정리 기준(만료 후 24시간)이 지나지 않은 미연결 업로드
    let (fresh_d, fresh_t) = issue_and_upload(&app, hh, &t).await;
    // Phase 141: 기록은 미연결이지만 품목이 detail 또는 thumb 로만 가리키는 키(기록 불일치)는 남긴다
    let (ref_d, stray_t) = issue_and_upload(&app, hh, &t).await;
    let (stray_d, ref_t) = issue_and_upload(&app, hh, &t).await;
    for (col, key) in [("detail_image_key", &ref_d), ("thumb_image_key", &ref_t)] {
        let r = create_item(&app, hh, loc, &t, json!({"name": format!("불일치 {col}")})).await;
        assert_eq!(r.status, 201);
        let id = r.json()["id"].as_i64().unwrap();
        exec(
            &app,
            &format!("UPDATE items SET {col} = $1 WHERE id = $2"),
            params![key, id],
        )
        .await;
    }

    let old = chrono::Utc::now() - chrono::Duration::hours(25);
    exec(
        &app,
        "UPDATE media_uploads SET expires_at = $1 WHERE key NOT IN ($2, $3)",
        params![old, &fresh_d, &fresh_t],
    )
    .await;
    let n = cleanup_unclaimed_media_uploads(&app.state.db, &app.state.settings)
        .await
        .unwrap();
    assert_eq!(n, 6);
    for k in [&orphan_d, &orphan_t, &never_d, &never_t, &stray_t, &stray_d] {
        assert_eq!(upload_row(&app, k).await, None);
        assert!(!file_exists(&app, k));
    }
    for k in [&used_d, &used_t, &fresh_d, &fresh_t, &ref_d, &ref_t] {
        assert!(upload_row(&app, k).await.is_some());
        assert!(file_exists(&app, k));
    }
    let n = cleanup_unclaimed_media_uploads(&app.state.db, &app.state.settings)
        .await
        .unwrap();
    assert_eq!(n, 0);
}

/// 0014 마이그레이션 백필: 기존 품목의 키를 품목에 연결된 키로 기록(같은 키를 여러 품목이 쓰면 id 가
/// 가장 작은 품목). 백필된 키는 그대로 두는 수정은 통과하고, 다시 올리거나 다른 품목이 쓰면 거부된다.
#[tokio::test]
async fn migration_backfills_existing_item_keys_as_claimed() {
    use fridge_server::db::migrate::MIGRATIONS;

    let app = TestApp::new().await;
    let (t, _, hh, loc) = setup(&app, "백필").await;
    let mut ids = Vec::new();
    for name in ["첫째", "둘째", "셋째"] {
        let r = create_item(&app, hh, loc, &t, json!({"name": name})).await;
        ids.push(r.json()["id"].as_i64().unwrap());
    }
    // 마이그레이션 이전 상태: 기록 없이 품목에 키가 들어 있음 (둘째·셋째는 같은 detail 키 공유)
    let (d1, t1) = generate_item_image_keys(hh);
    let (shared, _) = generate_item_image_keys(hh);
    exec(
        &app,
        "UPDATE items SET detail_image_key = $1, thumb_image_key = $2 WHERE id = $3",
        params![&d1, &t1, ids[0]],
    )
    .await;
    exec(
        &app,
        "UPDATE items SET detail_image_key = $1, thumb_image_key = '' WHERE id IN ($2, $3)",
        params![&shared, ids[1], ids[2]],
    )
    .await;
    exec(&app, "DELETE FROM media_uploads", params![]).await;

    let sql = MIGRATIONS
        .iter()
        .find(|m| m.revision == "0014_add_media_uploads")
        .map(|m| match app.state.db.kind() {
            DbKind::Postgres => m.postgres,
            DbKind::Sqlite => m.sqlite,
        })
        .unwrap();
    let body: String = sql
        .lines()
        .filter(|l| !l.trim_start().starts_with("--"))
        .collect::<Vec<_>>()
        .join("\n");
    let inserts: Vec<&str> = body
        .split(';')
        .map(str::trim)
        .filter(|s| s.starts_with("INSERT"))
        .collect();
    assert_eq!(inserts.len(), 1);
    exec(&app, inserts[0], params![]).await;

    assert_eq!(upload_row(&app, &d1).await, Some((Some(ids[0]), true)));
    assert_eq!(upload_row(&app, &t1).await, Some((Some(ids[0]), true)));
    assert_eq!(upload_row(&app, &shared).await, Some((Some(ids[1]), true)));
    assert_eq!(upload_row(&app, "").await, None);

    // 자기 키를 그대로 두는 수정은 통과 (공유 키를 연결받지 못한 셋째도 자기 키는 유지 가능)
    for (id, d) in [(ids[0], &d1), (ids[2], &shared)] {
        let r = app
            .patch(
                &format!("/api/v1/households/{hh}/items/{id}"),
                Some(&t),
                json!({"memo": "수정", "detail_image_key": d}),
            )
            .await;
        assert_eq!(r.status, 200, "{}", r.text());
    }
    let r = put_key(&app, &d1, &t).await;
    assert_eq!(r.status, 409);
    assert_eq!(r.error_code(), "MEDIA_ALREADY_UPLOADED");
    let r = create_item(&app, hh, loc, &t, json!({"detail_image_key": d1})).await;
    assert_eq!(r.status, 409);
    assert_eq!(r.error_code(), "MEDIA_KEY_ALREADY_USED");

    // 셋째를 지워도 둘째가 연결된 공유 파일·기록은 남는다
    std::fs::create_dir_all(
        resolve_media_path(&app.state.settings, &shared)
            .unwrap()
            .parent()
            .unwrap(),
    )
    .unwrap();
    std::fs::write(
        resolve_media_path(&app.state.settings, &shared).unwrap(),
        VALID_WEBP,
    )
    .unwrap();
    let r = app
        .delete(
            &format!("/api/v1/households/{hh}/items/{}", ids[2]),
            Some(&t),
        )
        .await;
    assert_eq!(r.status, 200);
    assert!(file_exists(&app, &shared));
    assert_eq!(upload_row(&app, &shared).await, Some((Some(ids[1]), true)));
}

/// 사진 정리 작업이 대상을 고른 뒤 같은 품목의 사진이 바뀌면, 새 키를 비우거나 파일을 지우지 않는다.
/// 고른 뒤 끼어들기는 PostgreSQL 행 잠금으로만 재현할 수 있다 (SQLite 는 쓰기가 직렬화되어 해당 없음).
#[tokio::test]
async fn detail_cleanup_skips_item_whose_photo_changed_after_select() {
    let app = TestApp::new().await;
    if app.state.db.kind() != DbKind::Postgres {
        return;
    }
    let (t, _, hh, loc) = setup(&app, "정리경합").await;
    let (old_d, _) = issue_and_upload(&app, hh, &t).await;
    let id = create_item(&app, hh, loc, &t, json!({"detail_image_key": old_d}))
        .await
        .json()["id"]
        .as_i64()
        .unwrap();
    let (new_d, _) = issue_and_upload(&app, hh, &t).await;
    let past = chrono::Utc::now() - chrono::Duration::days(60);
    exec(
        &app,
        "UPDATE items SET status = 'CONSUMED', finished_at = $1, updated_at = $1 WHERE id = $2",
        params![past, id],
    )
    .await;

    // 다른 트랜잭션이 품목 행을 잠그고 새 사진으로 바꾸며 다시 ACTIVE 로 (아직 커밋 전)
    let mut other = app.state.db.begin().await.unwrap();
    other
        .execute(
            "UPDATE items SET detail_image_key = $1, status = 'ACTIVE', finished_at = NULL WHERE id = $2",
            params![&new_d, id],
        )
        .await
        .unwrap();
    let db = app.state.db.clone();
    let settings = app.state.settings.clone();
    let cleanup =
        tokio::spawn(async move { cleanup_expired_detail_images(&db, &settings, 30).await });
    // 정리 작업이 이전 키를 읽고 UPDATE 에서 잠금을 기다리게 한다
    tokio::time::sleep(std::time::Duration::from_millis(300)).await;
    other.commit().await.unwrap();
    let cleaned = cleanup.await.unwrap().unwrap();
    assert_eq!(cleaned, 0);

    let got = app
        .get(&format!("/api/v1/households/{hh}/items/{id}"), Some(&t))
        .await
        .json();
    assert_eq!(got["detail_image_key"], new_d.as_str());
    assert!(file_exists(&app, &new_d));
    assert!(file_exists(&app, &old_d));
}

/// Phase 62 보완: 장소 연쇄 삭제는 품목 행을 먼저 잠근 뒤 사진 키 기록을 잠근다. 품목 행을 쥔 채 키 기록을
/// 잠그는 수정·삭제·사진 정리와 반대 순서로 잠그면 PostgreSQL 에서 교착(`40P01` → `500`)한다.
#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
async fn cascade_location_delete_locks_items_before_media_uploads() {
    let app = TestApp::new().await;
    if app.state.db.kind() != DbKind::Postgres {
        return;
    }
    let (t, _, hh, _) = setup(&app, "연쇄").await;
    let base = format!("/api/v1/households/{hh}/locations");
    let r = app.post(&base, Some(&t), json!({"name": "지울 칸"})).await;
    assert_eq!(r.status, 201, "{}", r.text());
    let loc = r.json()["id"].as_i64().unwrap();
    let (d, th) = issue_and_upload(&app, hh, &t).await;
    let r = create_item(
        &app,
        hh,
        loc,
        &t,
        json!({"detail_image_key": d, "thumb_image_key": th}),
    )
    .await;
    assert_eq!(r.status, 201, "{}", r.text());
    let item = r.json()["id"].as_i64().unwrap();

    // 품목 수정처럼: 품목 행을 잡고, 연쇄 삭제가 진행할 틈을 준 뒤 키 기록을 잠근다
    let mut tx = app.state.db.begin().await.unwrap();
    tx.execute(
        "SELECT id FROM items WHERE id = $1 FOR UPDATE",
        params![item],
    )
    .await
    .unwrap();
    let editor = async move {
        tokio::time::sleep(std::time::Duration::from_millis(300)).await;
        let r = tx
            .execute(
                "SELECT key FROM media_uploads WHERE claimed_item_id = $1 ORDER BY key FOR UPDATE",
                params![item],
            )
            .await;
        tx.commit().await.unwrap();
        r
    };
    let del_url = format!("{base}/{loc}?strategy=cascade");
    let (locked, deleted) = tokio::join!(editor, app.delete(&del_url, Some(&t)));
    assert!(locked.is_ok(), "deadlock in editor: {locked:?}");
    assert_eq!(deleted.status, 200, "{}", deleted.text());
    for k in [&d, &th] {
        assert_eq!(upload_row(&app, k).await, None);
    }
}
