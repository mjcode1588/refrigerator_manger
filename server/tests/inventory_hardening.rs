//! `tests/test_phase16_features.py::test_monthly_item_stats`,
//! `tests/test_security_hardening.py` (미디어 부분), `tests/test_phase15_hardening.py` (미디어/품목 부분).

mod common;

use axum::body::Body;
use axum::http::{Method, Request};
use common::{TestApp, TestResponse};
use fridge_server::services::media::resolve_media_path;
use serde_json::{Value, json};

// Phase 265: 크기 값이 실제 길이와 맞는 파일로 고쳤다(전에는 선언한 끝 뒤에 2바이트가 더 있었다 — 그런 바이트는
// 이제 저장하지 않으므로, 올린 그대로 저장되는지 보는 테스트에는 크기가 맞는 파일을 쓴다).
const VALID_WEBP: &[u8] = b"RIFF\x1c\x00\x00\x00WEBPVP8 \x10\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00";

async fn put_bytes(app: &TestApp, url: &str, token: Option<&str>, bytes: &[u8]) -> TestResponse {
    let mut b = Request::builder()
        .method(Method::PUT)
        .uri(url)
        .header("content-type", "image/webp");
    if let Some(t) = token {
        b = b.header("authorization", format!("Bearer {t}"));
    }
    app.request_raw(b.body(Body::from(bytes.to_vec())).unwrap())
        .await
}

/// (token, household_id, 첫 번째 flat 보관장소 id)
async fn setup(app: &TestApp, nickname: &str) -> (String, i64, i64) {
    let (uid, token) = app.seed_user(nickname, None).await;
    let hh = app.seed_household(uid, &format!("{nickname}집")).await;
    let locs = app
        .get(
            &format!("/api/v1/households/{hh}/locations?format=flat"),
            Some(&token),
        )
        .await
        .json();
    (token, hh, locs[0]["id"].as_i64().unwrap())
}

async fn upload_urls(app: &TestApp, hh: i64, token: &str) -> Value {
    let r = app
        .post(
            &format!("/api/v1/households/{hh}/items/photo-upload-url"),
            Some(token),
            json!({"detail_size_bytes": VALID_WEBP.len(), "thumb_size_bytes": VALID_WEBP.len()}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    r.json()
}

#[tokio::test]
async fn monthly_item_stats() {
    let app = TestApp::new().await;
    let (t, hh, loc) = setup(&app, "통계").await;
    let t = t.as_str();
    let mut ids = Vec::new();
    for (name, cat) in [
        ("우유", "DAIRY"),
        ("계란", "FRESH"),
        ("시금치", "FRESH"),
        ("상추", "FRESH"),
    ] {
        let r = app
            .post(
                &format!("/api/v1/households/{hh}/items"),
                Some(t),
                json!({"location_id": loc, "name": name, "category": cat, "quantity": 1, "unit": "개"}),
            )
            .await;
        assert_eq!(r.status, 201);
        ids.push(r.json()["id"].as_i64().unwrap());
    }
    for id in &ids[..2] {
        let r = app
            .post_empty(
                &format!("/api/v1/households/{hh}/items/{id}/consume"),
                Some(t),
            )
            .await;
        assert_eq!(r.status, 200);
    }
    for id in &ids[2..] {
        let r = app
            .post_empty(
                &format!("/api/v1/households/{hh}/items/{id}/discard"),
                Some(t),
            )
            .await;
        assert_eq!(r.status, 200);
    }
    let stats = app
        .get(&format!("/api/v1/households/{hh}/items/stats"), Some(t))
        .await;
    assert_eq!(stats.status, 200);
    let s = stats.json();
    assert_eq!(s["consumed_count"], 2);
    assert_eq!(s["discarded_count"], 2);
    assert_eq!(s["consumption_rate_percent"], 50);
    assert_eq!(s["top_discarded_category"], "FRESH");
    assert_eq!(s["month"].as_str().unwrap().len(), 7);
    // Phase 212: 폐기한 품목 이름도 같은 집계에서 나온다(최근에 등록한 것부터)
    let names = s["discarded_items"].as_array().unwrap();
    assert_eq!(names.len(), 2);
    assert!(
        names
            .iter()
            .all(|n| n["name"].is_string() && n["category"].is_string())
    );

    let empty = app
        .get(
            &format!("/api/v1/households/{hh}/items/stats?month=2001-01"),
            Some(t),
        )
        .await
        .json();
    assert_eq!(
        empty,
        json!({"month": "2001-01", "consumed_count": 0, "discarded_count": 0,
               "consumption_rate_percent": null, "top_discarded_category": null,
               "discarded_items": []})
    );
    let bad = app
        .get(
            &format!("/api/v1/households/{hh}/items/stats?month=2001-13"),
            Some(t),
        )
        .await;
    assert_eq!(bad.status, 400);
    assert_eq!(bad.error_code(), "INVALID_MONTH");
    let bad = app
        .get(
            &format!("/api/v1/households/{hh}/items/stats?month=2001-1"),
            Some(t),
        )
        .await;
    assert_eq!(bad.status, 422);
}

#[tokio::test]
async fn media_requires_auth_and_household_membership() {
    let app = TestApp::with_settings(|s| s.rate_limit_enabled = false).await;
    let (alice, alice_hh, _) = setup(&app, "alice_media").await;
    let (bob, _, _) = setup(&app, "bob_media").await;
    let urls = upload_urls(&app, alice_hh, &alice).await;
    let thumb_url = urls["thumb_upload_url"].as_str().unwrap();

    let r = put_bytes(&app, thumb_url, Some(&bob), VALID_WEBP).await;
    assert_eq!(r.status, 403);
    let r = put_bytes(&app, thumb_url, None, VALID_WEBP).await;
    assert_eq!(r.status, 401);

    let r = put_bytes(&app, thumb_url, Some(&alice), b"<html>not a webp</html>").await;
    assert_eq!(r.status, 400);
    assert_eq!(r.error_code(), "INVALID_MEDIA_FORMAT");

    let r = put_bytes(
        &app,
        "/api/v1/media/upload/arbitrary/path.webp",
        Some(&alice),
        VALID_WEBP,
    )
    .await;
    assert_eq!(r.status, 400);
    assert_eq!(r.error_code(), "INVALID_MEDIA_KEY");

    let r = put_bytes(&app, thumb_url, Some(&alice), VALID_WEBP).await;
    assert_eq!(r.status, 200);

    let media_url = format!(
        "/api/v1/media/{}",
        urls["thumb_image_key"].as_str().unwrap()
    );
    assert_eq!(app.get(&media_url, None).await.status, 401);
    assert_eq!(app.get(&media_url, Some(&bob)).await.status, 403);
    let ok = app.get(&media_url, Some(&alice)).await;
    assert_eq!(ok.status, 200);
    assert_eq!(ok.bytes, VALID_WEBP);
    assert!(
        ok.headers["cache-control"]
            .to_str()
            .unwrap()
            .contains("private")
    );

    // 경로 탈출/형식 위반 키
    let r = app
        .get("/api/v1/media/households/1/../../etc/passwd", Some(&alice))
        .await;
    assert_eq!(r.status, 400);
    assert_eq!(r.error_code(), "INVALID_MEDIA_KEY");
    let r = app
        .get(
            &format!(
                "/api/v1/media/upload/{}",
                urls["thumb_image_key"].as_str().unwrap()
            ),
            Some(&alice),
        )
        .await;
    assert_eq!(r.status, 400);
}

#[tokio::test]
async fn media_upload_rate_limit() {
    let app = TestApp::with_settings(|s| {
        s.rate_limit_enabled = true;
        s.rate_limit_media_upload_per_minute = 2;
    })
    .await;
    let (t, hh, _) = setup(&app, "rl_media").await;
    let urls = upload_urls(&app, hh, &t).await;
    let mut statuses = Vec::new();
    for _ in 0..3 {
        statuses.push(
            put_bytes(
                &app,
                urls["thumb_upload_url"].as_str().unwrap(),
                Some(&t),
                VALID_WEBP,
            )
            .await
            .status,
        );
    }
    assert_eq!(statuses, [200, 200, 429]);
}

#[tokio::test]
async fn cross_household_media_key_injection_is_rejected() {
    let app = TestApp::new().await;
    let settings = app.state.settings.clone();
    let (ta, hh_a, loc_a) = setup(&app, "A").await;
    let (tb, _hh_b, loc_b) = setup(&app, "B").await;
    let hh_b = _hh_b;

    let urls = upload_urls(&app, hh_a, &ta).await;
    let r = put_bytes(
        &app,
        urls["detail_upload_url"].as_str().unwrap(),
        Some(&ta),
        VALID_WEBP,
    )
    .await;
    assert_eq!(r.status, 200);
    let key = urls["detail_image_key"].as_str().unwrap();
    assert!(resolve_media_path(&settings, key).unwrap().is_file());

    let bad = app
        .post(
            &format!("/api/v1/households/{hh_b}/items"),
            Some(&tb),
            json!({"location_id": loc_b, "name": "공격 품목", "category": "ETC", "quantity": 1,
                   "unit": "개", "detail_image_key": key}),
        )
        .await;
    assert_eq!(bad.status, 400);
    assert_eq!(bad.error_code(), "INVALID_MEDIA_KEY");
    assert!(resolve_media_path(&settings, key).unwrap().is_file());

    let created = app
        .post(
            &format!("/api/v1/households/{hh_a}/items"),
            Some(&ta),
            json!({"location_id": loc_a, "name": "우유", "category": "DAIRY", "quantity": 1,
                   "unit": "팩", "detail_image_key": key}),
        )
        .await;
    assert_eq!(created.status, 201);
    let id = created.json()["id"].clone();
    let del = app
        .delete(&format!("/api/v1/households/{hh_a}/items/{id}"), Some(&ta))
        .await;
    assert_eq!(del.status, 200);
    assert!(!resolve_media_path(&settings, key).unwrap().exists());
}

#[tokio::test]
async fn cascade_location_delete_cleans_up_media_files() {
    let app = TestApp::new().await;
    let settings = app.state.settings.clone();
    let (t, hh, _) = setup(&app, "C").await;
    let sub = app
        .post(
            &format!("/api/v1/households/{hh}/locations"),
            Some(&t),
            json!({"name": "임시 칸", "storage_type": "CUSTOM"}),
        )
        .await
        .json();
    let child = app
        .post(
            &format!("/api/v1/households/{hh}/locations"),
            Some(&t),
            json!({"name": "하위 칸", "parent_id": sub["id"]}),
        )
        .await
        .json();
    let urls = upload_urls(&app, hh, &t).await;
    for k in ["detail_upload_url", "thumb_upload_url"] {
        let r = put_bytes(&app, urls[k].as_str().unwrap(), Some(&t), VALID_WEBP).await;
        assert_eq!(r.status, 200);
    }
    let created = app
        .post(
            &format!("/api/v1/households/{hh}/items"),
            Some(&t),
            json!({"location_id": child["id"], "name": "계란", "category": "FRESH", "quantity": 1,
                   "unit": "판", "detail_image_key": urls["detail_image_key"],
                   "thumb_image_key": urls["thumb_image_key"]}),
        )
        .await;
    assert_eq!(created.status, 201);

    let r = app
        .delete(
            &format!(
                "/api/v1/households/{hh}/locations/{}?strategy=cascade",
                sub["id"]
            ),
            Some(&t),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    for k in ["detail_image_key", "thumb_image_key"] {
        assert!(
            !resolve_media_path(&settings, urls[k].as_str().unwrap())
                .unwrap()
                .exists()
        );
    }
    let flat = app
        .get(
            &format!("/api/v1/households/{hh}/locations?format=flat"),
            Some(&t),
        )
        .await
        .json();
    assert!(
        flat.as_array()
            .unwrap()
            .iter()
            .all(|l| l["id"] != sub["id"] && l["id"] != child["id"])
    );
    let items = app
        .get(&format!("/api/v1/households/{hh}/items"), Some(&t))
        .await
        .json();
    assert_eq!(items, json!([]));
}

#[tokio::test]
async fn clear_memo_consume_error_envelope_and_whitespace_validation() {
    let app = TestApp::new().await;
    let (t, hh, loc) = setup(&app, "D").await;
    let items = format!("/api/v1/households/{hh}/items");

    let bad = app
        .post(
            &items,
            Some(&t),
            json!({"location_id": loc, "name": "   ", "category": "ETC", "quantity": 1, "unit": "개"}),
        )
        .await;
    assert_eq!(bad.status, 422);
    let bad = app
        .post(
            &items,
            Some(&t),
            json!({"location_id": loc, "name": "x", "quantity": 0}),
        )
        .await;
    assert_eq!(bad.status, 422);

    let item = app
        .post(
            &items,
            Some(&t),
            json!({"location_id": loc, "name": "두부", "category": "FRESH", "quantity": 2,
                   "unit": "모", "memo": "찌개용"}),
        )
        .await
        .json();
    assert_eq!(item["memo"], "찌개용");

    let cleared = app
        .patch(
            &format!("{items}/{}", item["id"]),
            Some(&t),
            json!({"clear_memo": true}),
        )
        .await;
    assert_eq!(cleared.status, 200);
    assert_eq!(cleared.json()["memo"], Value::Null);

    let bad_consume = app
        .post(
            &format!("{items}/{}/consume", item["id"]),
            Some(&t),
            json!({"remaining_quantity": 99}),
        )
        .await;
    assert_eq!(bad_consume.status, 422);
    let body = bad_consume.json();
    assert_eq!(body["error"]["code"], "INVALID_REMAINING_QUANTITY");
    assert!(body["error"]["request_id"].as_str().is_some());
}

/// 월별 통계 조회 결과 (consumed, discarded).
async fn stats_counts(app: &TestApp, hh: i64, t: &str, month: Option<&str>) -> (i64, i64) {
    let q = month.map(|m| format!("?month={m}")).unwrap_or_default();
    let r = app
        .get(&format!("/api/v1/households/{hh}/items/stats{q}"), Some(t))
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let s = r.json();
    (
        s["consumed_count"].as_i64().unwrap(),
        s["discarded_count"].as_i64().unwrap(),
    )
}

async fn item_finished_at(app: &TestApp, id: i64) -> Option<chrono::DateTime<chrono::Utc>> {
    let mut tx = app.state.db.begin().await.unwrap();
    let row = tx
        .fetch_one(
            "SELECT finished_at FROM items WHERE id = $1",
            fridge_server::params![id],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    row.get("finished_at").unwrap()
}

/// Phase 54: 월별 통계는 `finished_at`(소비·폐기 시각) 기준 — 사진 정리·카테고리 삭제·
/// 보관 장소 이동·완료 품목 수정으로 `updated_at` 이 바뀌어도 과거 달 통계가 옮겨지지 않는다.
#[tokio::test]
async fn monthly_stats_use_finished_at_not_updated_at() {
    let app = TestApp::new().await;
    let (t, hh, loc) = setup(&app, "통계기준").await;
    let t = t.as_str();
    let base = format!("/api/v1/households/{hh}");

    let tmp_loc = app
        .post(
            &format!("{base}/locations"),
            Some(t),
            json!({"name": "임시 선반"}),
        )
        .await;
    assert_eq!(tmp_loc.status, 201, "{}", tmp_loc.text());
    let tmp_loc = tmp_loc.json()["id"].as_i64().unwrap();

    let mut ids = Vec::new();
    for (name, cat) in [("간장", "SAUCE"), ("우유", "DAIRY"), ("고추장", "SAUCE")] {
        let r = app
            .post(
                &format!("{base}/items"),
                Some(t),
                json!({"location_id": tmp_loc, "name": name, "category": cat, "quantity": 1}),
            )
            .await;
        assert_eq!(r.status, 201, "{}", r.text());
        ids.push(r.json()["id"].as_i64().unwrap());
    }
    assert_eq!(item_finished_at(&app, ids[0]).await, None);
    for (id, action) in [
        (ids[0], "consume"),
        (ids[1], "discard"),
        (ids[2], "consume"),
    ] {
        let r = app
            .post_empty(&format!("{base}/items/{id}/{action}"), Some(t))
            .await;
        assert_eq!(r.status, 200, "{}", r.text());
        assert!(item_finished_at(&app, id).await.is_some());
    }
    assert_eq!(stats_counts(&app, hh, t, None).await, (2, 1));

    // 2001-03 에 소비·폐기된 것으로 되돌리고, 사진 정리 대상이 되도록 detail 이미지 키를 붙인다.
    let past = chrono::DateTime::parse_from_rfc3339("2001-03-15T12:00:00+09:00")
        .unwrap()
        .with_timezone(&chrono::Utc);
    let (detail_key, _) = fridge_server::services::media::generate_item_image_keys(hh);
    {
        let mut tx = app.state.db.begin().await.unwrap();
        for id in &ids {
            tx.execute(
                "UPDATE items SET updated_at = $1, finished_at = $1, detail_image_key = $2 WHERE id = $3",
                fridge_server::params![past, &detail_key, *id],
            )
            .await
            .unwrap();
        }
        tx.commit().await.unwrap();
    }
    assert_eq!(stats_counts(&app, hh, t, Some("2001-03")).await, (2, 1));
    assert_eq!(stats_counts(&app, hh, t, None).await, (0, 0));

    // 1) 사진 정리 작업 (updated_at 갱신)
    let cleaned = fridge_server::services::media::cleanup_expired_detail_images(
        &app.state.db,
        &app.state.settings,
        30,
    )
    .await
    .unwrap();
    assert_eq!(cleaned, 3);
    // 2) 카테고리 삭제 → 품목 카테고리 이관 (updated_at 갱신)
    let cats = app.get(&format!("{base}/categories"), Some(t)).await.json();
    let sauce = cats
        .as_array()
        .unwrap()
        .iter()
        .find(|c| c["code"] == "SAUCE")
        .unwrap()["id"]
        .as_i64()
        .unwrap();
    let r = app
        .delete(&format!("{base}/categories/{sauce}"), Some(t))
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    // 3) 보관 장소 삭제 strategy=move (updated_at 갱신)
    let r = app
        .delete(
            &format!("{base}/locations/{tmp_loc}?strategy=move&move_to_location_id={loc}"),
            Some(t),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    // 4) 완료된 품목 수정 (updated_at 갱신, 상태 그대로)
    let r = app
        .patch(
            &format!("{base}/items/{}", ids[1]),
            Some(t),
            json!({"memo": "나중에 메모"}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());

    // updated_at 은 이번 달로 바뀌었지만 통계는 그대로
    {
        let mut tx = app.state.db.begin().await.unwrap();
        let n = tx
            .scalar_i64(
                "SELECT COUNT(*) AS n FROM items WHERE household_id = $1 AND updated_at > $2",
                fridge_server::params![hh, past],
            )
            .await
            .unwrap();
        tx.commit().await.unwrap();
        assert_eq!(n, 3);
    }
    assert_eq!(stats_counts(&app, hh, t, Some("2001-03")).await, (2, 1));
    assert_eq!(stats_counts(&app, hh, t, None).await, (0, 0));
    assert_eq!(item_finished_at(&app, ids[1]).await, Some(past));

    // 다시 ACTIVE 로 되돌리면(묶음 추가) finished_at 이 지워지고, 다시 소비하면 이번 달로 기록
    let r = app
        .post(
            &format!("{base}/items/{}/lots", ids[0]),
            Some(t),
            json!({"quantity": 1}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    assert_eq!(r.json()["status"], "ACTIVE");
    assert_eq!(item_finished_at(&app, ids[0]).await, None);
    assert_eq!(stats_counts(&app, hh, t, Some("2001-03")).await, (1, 1));
    let r = app
        .post_empty(&format!("{base}/items/{}/consume", ids[0]), Some(t))
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    assert_eq!(stats_counts(&app, hh, t, None).await, (1, 0));
}

/// Phase 54: 0013 마이그레이션 백필 — 활동 기록의 마지막 소비·폐기 시각, 없으면 updated_at.
#[tokio::test]
async fn finished_at_backfill_prefers_activity_log() {
    use fridge_server::db::DbKind;
    use fridge_server::db::migrate::MIGRATIONS;

    let app = TestApp::new().await;
    let (t, hh, loc) = setup(&app, "백필").await;
    let t = t.as_str();
    let base = format!("/api/v1/households/{hh}");
    let mut ids = Vec::new();
    for name in ["로그 있음", "로그 없음", "남은 것"] {
        let r = app
            .post(
                &format!("{base}/items"),
                Some(t),
                json!({"location_id": loc, "name": name, "quantity": 1}),
            )
            .await;
        ids.push(r.json()["id"].as_i64().unwrap());
    }
    for id in &ids[..2] {
        let r = app
            .post_empty(&format!("{base}/items/{id}/consume"), Some(t))
            .await;
        assert_eq!(r.status, 200);
    }
    let logged = chrono::DateTime::parse_from_rfc3339("2001-03-15T12:00:00+09:00")
        .unwrap()
        .with_timezone(&chrono::Utc);
    let bumped = chrono::DateTime::parse_from_rfc3339("2001-05-01T12:00:00+09:00")
        .unwrap()
        .with_timezone(&chrono::Utc);
    let mut tx = app.state.db.begin().await.unwrap();
    // 마이그레이션 이전 상태: finished_at 없음, updated_at 은 나중 작업으로 밀림
    tx.execute(
        "UPDATE items SET finished_at = NULL, updated_at = $1 WHERE household_id = $2",
        fridge_server::params![bumped, hh],
    )
    .await
    .unwrap();
    tx.execute(
        "UPDATE activity_logs SET created_at = $1 WHERE entity_type = 'ITEM' AND entity_id = $2",
        fridge_server::params![logged, ids[0]],
    )
    .await
    .unwrap();
    tx.execute(
        "DELETE FROM activity_logs WHERE entity_type = 'ITEM' AND entity_id = $1",
        fridge_server::params![ids[1]],
    )
    .await
    .unwrap();
    let sql = MIGRATIONS
        .iter()
        .find(|m| m.revision == "0013_add_item_finished_at")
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
    for stmt in body
        .split(';')
        .map(str::trim)
        .filter(|s| s.starts_with("UPDATE"))
    {
        tx.execute(stmt, fridge_server::params![]).await.unwrap();
    }
    tx.commit().await.unwrap();

    assert_eq!(item_finished_at(&app, ids[0]).await, Some(logged));
    assert_eq!(item_finished_at(&app, ids[1]).await, Some(bumped));
    assert_eq!(item_finished_at(&app, ids[2]).await, None);
    assert_eq!(stats_counts(&app, hh, t, Some("2001-03")).await, (1, 0));
    assert_eq!(stats_counts(&app, hh, t, Some("2001-05")).await, (1, 0));
}

/// Phase 56: 사진 정리는 DB 커밋 뒤 파일을 지운다. DB 갱신이 실패하면 파일·키가 그대로 남고,
/// 성공하면 키 비움과 파일 삭제가 함께 반영된다.
#[tokio::test]
async fn media_cleanup_keeps_files_when_db_update_fails() {
    use fridge_server::db::DbKind;

    let app = TestApp::new().await;
    let settings = app.state.settings.clone();
    let (t, hh, loc) = setup(&app, "정리").await;
    let urls = upload_urls(&app, hh, &t).await;
    let r = put_bytes(
        &app,
        urls["detail_upload_url"].as_str().unwrap(),
        Some(&t),
        VALID_WEBP,
    )
    .await;
    assert_eq!(r.status, 200);
    let created = app
        .post(
            &format!("/api/v1/households/{hh}/items"),
            Some(&t),
            json!({"location_id": loc, "name": "사진품목", "category": "FRESH", "quantity": 1,
                   "unit": "개", "detail_image_key": urls["detail_image_key"]}),
        )
        .await;
    assert_eq!(created.status, 201, "{}", created.text());
    let id = created.json()["id"].as_i64().unwrap();
    let past = chrono::Utc::now() - chrono::Duration::days(60);
    let detail_path =
        resolve_media_path(&settings, urls["detail_image_key"].as_str().unwrap()).unwrap();
    assert!(detail_path.exists());

    let kind = app.state.db.kind();
    let mut tx = app.state.db.begin().await.unwrap();
    tx.execute(
        "UPDATE items SET status = 'CONSUMED', finished_at = $1, updated_at = $1 WHERE id = $2",
        fridge_server::params![past, id],
    )
    .await
    .unwrap();
    // 사진 정리의 UPDATE 를 실패시키는 트리거
    let ddl: &[&str] = if kind == DbKind::Postgres {
        &[
            "CREATE FUNCTION block_media_cleanup() RETURNS trigger AS $$ BEGIN RAISE EXCEPTION 'blocked'; END $$ LANGUAGE plpgsql",
            "CREATE TRIGGER block_media_cleanup BEFORE UPDATE OF detail_image_key ON items \
             FOR EACH ROW EXECUTE FUNCTION block_media_cleanup()",
        ]
    } else {
        &[
            "CREATE TRIGGER block_media_cleanup BEFORE UPDATE OF detail_image_key ON items \
           BEGIN SELECT RAISE(ABORT, 'blocked'); END",
        ]
    };
    for sql in ddl {
        tx.execute(sql, vec![]).await.unwrap();
    }
    tx.commit().await.unwrap();

    let key_of = |app: &TestApp| {
        let db = app.state.db.clone();
        async move {
            let mut tx = db.begin().await.unwrap();
            let row = tx
                .fetch_one(
                    "SELECT detail_image_key FROM items WHERE id = $1",
                    fridge_server::params![id],
                )
                .await
                .unwrap();
            let k: Option<String> = row.get("detail_image_key").unwrap();
            tx.commit().await.unwrap();
            k
        }
    };

    let failed =
        fridge_server::services::media::cleanup_expired_detail_images(&app.state.db, &settings, 30)
            .await;
    assert!(failed.is_err(), "DB 갱신 실패가 전달되어야 함");
    assert!(detail_path.exists(), "커밋 실패 시 파일은 남아야 함");
    assert_eq!(
        key_of(&app).await.as_deref(),
        urls["detail_image_key"].as_str()
    );

    let mut tx = app.state.db.begin().await.unwrap();
    tx.execute(
        if kind == DbKind::Postgres {
            "DROP TRIGGER block_media_cleanup ON items"
        } else {
            "DROP TRIGGER block_media_cleanup"
        },
        vec![],
    )
    .await
    .unwrap();
    tx.commit().await.unwrap();

    let cleaned =
        fridge_server::services::media::cleanup_expired_detail_images(&app.state.db, &settings, 30)
            .await
            .unwrap();
    assert_eq!(cleaned, 1);
    assert!(!detail_path.exists());
    assert_eq!(key_of(&app).await, None);
}

async fn activity_count(app: &TestApp, hh: i64) -> i64 {
    let mut tx = app.state.db.begin().await.unwrap();
    let n = tx
        .scalar_i64(
            "SELECT COUNT(*) FROM activity_logs WHERE household_id = $1",
            fridge_server::params![hh],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    n
}

/// Phase 60: 내용이 같은 `PATCH` 는 활동 기록을 남기지 않는다 (보관 장소·카테고리·장보기).
#[tokio::test]
async fn noop_patch_does_not_record_activity() {
    let app = TestApp::new().await;
    let (t, hh, loc) = setup(&app, "기록").await;

    // 보관 장소: 같은 이름·같은 상위(change_parent 로 현재 상위 그대로)
    let locs = format!("/api/v1/households/{hh}/locations");
    let current = app
        .get(&format!("{locs}?format=flat"), Some(&t))
        .await
        .json()[0]
        .clone();
    let before = activity_count(&app, hh).await;
    let r = app
        .patch(
            &format!("{locs}/{loc}"),
            Some(&t),
            json!({"name": current["name"], "change_parent": true, "parent_id": current["parent_id"],
                   "sort_order": current["sort_order"]}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    assert_eq!(activity_count(&app, hh).await, before);
    // 실제로 바뀌면 기록된다
    let r = app
        .patch(
            &format!("{locs}/{loc}"),
            Some(&t),
            json!({"name": "새 이름"}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    assert_eq!(activity_count(&app, hh).await, before + 1);

    // 카테고리
    let cats = format!("/api/v1/households/{hh}/categories");
    let cat = app.get(&cats, Some(&t)).await.json()[0].clone();
    let cat_id = cat["id"].as_i64().unwrap();
    let before = activity_count(&app, hh).await;
    let r = app
        .patch(
            &format!("{cats}/{cat_id}"),
            Some(&t),
            json!({"name": cat["name"], "icon": cat["icon"], "color_hex": cat["color_hex"],
                   "sort_order": cat["sort_order"]}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    assert_eq!(activity_count(&app, hh).await, before);
    let r = app
        .patch(
            &format!("{cats}/{cat_id}"),
            Some(&t),
            json!({"name": "바뀐 이름"}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    assert_eq!(activity_count(&app, hh).await, before + 1);

    // 장보기: 같은 값, 이미 구매 안 함 상태에서 is_purchased=false
    let shop = format!("/api/v1/households/{hh}/shopping-items");
    let s = app
        .post(
            &shop,
            Some(&t),
            json!({"name": "우유", "category": "DAIRY", "quantity": 2, "unit": "팩"}),
        )
        .await;
    assert_eq!(s.status, 201, "{}", s.text());
    let sid = s.json()["id"].as_i64().unwrap();
    let before = activity_count(&app, hh).await;
    let r = app
        .patch(
            &format!("{shop}/{sid}"),
            Some(&t),
            json!({"name": "우유", "quantity": 2, "unit": "팩", "is_purchased": false}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    assert_eq!(activity_count(&app, hh).await, before);
    let r = app
        .patch(
            &format!("{shop}/{sid}"),
            Some(&t),
            json!({"is_purchased": true}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    assert_eq!(r.json()["is_purchased"], json!(true));
    assert_eq!(activity_count(&app, hh).await, before + 1);
}
