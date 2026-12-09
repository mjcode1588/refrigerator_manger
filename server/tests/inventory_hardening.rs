//! `tests/test_phase16_features.py::test_monthly_item_stats`,
//! `tests/test_security_hardening.py` (미디어 부분), `tests/test_phase15_hardening.py` (미디어/품목 부분).

mod common;

use axum::body::Body;
use axum::http::{Method, Request};
use common::{TestApp, TestResponse};
use fridge_server::services::media::resolve_media_path;
use serde_json::{Value, json};

const VALID_WEBP: &[u8] = b"RIFF\x1a\x00\x00\x00WEBPVP8 \x0e\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00";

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
               "consumption_rate_percent": null, "top_discarded_category": null})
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
