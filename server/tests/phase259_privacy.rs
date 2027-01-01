//! Phase 259 — 개인정보 보완 (서버).
//!
//! 1. 메뉴 추천 요청의 좌표(`latitude`·`longitude`)는 받자마자 버린다. 예전 앱이 보내도 422 가 아니고,
//!    보내지 않은 요청과 결과·저장 값·프롬프트가 같다.
//! 2. 구성원 목록은 다른 사람의 이메일을 돌려주지 않는다(`auth_households.rs` 에서도 확인).
//! 3. 부가 정보(EXIF·XMP)가 든 WebP 는 저장하지 않는다.
//! 4. (Phase 261 에서 없앰) 서버 밖으로 나가는 지역 이름을 거친 단위로 줄이던 규칙 — 동네 기능을 없애
//!    지역 이름이 아예 나가지 않는다(`phase261_no_region.rs`).

mod ai_support;
mod common;

use axum::body::Body;
use axum::http::{Method, Request};
use serde_json::{Value, json};

use ai_support::*;
use common::{TestApp, TestResponse};
use fridge_server::ai::schema::{
    AgentOutput, AvailableIngredient, MenuRecommendationRequest, RecommendedMenu,
};
use fridge_server::config::Settings;
use fridge_server::params;
use fridge_server::services::media::{MEDIA_METADATA_ERROR_MESSAGE, resolve_media_path};

fn base(s: &mut Settings) {
    s.rate_limit_enabled = false;
    s.ai_menu_daily_limit_per_household = 20;
}

fn live(s: &mut Settings) {
    base(s);
    s.ai_menu_mode = "live".into();
    s.ai_strict_free_tier_guard = true;
    s.ai_routing_strategy = "auto".into();
    s.openai_api_key = "sk-test".into();
    s.openai_fallback_models = String::new();
}

fn menu(title: &str, owned: &[&str]) -> RecommendedMenu {
    RecommendedMenu {
        cook_minutes: Some(20),
        available_ingredients: owned
            .iter()
            .map(|n| AvailableIngredient {
                required_amount: "1개".into(),
                ..AvailableIngredient::named(n)
            })
            .collect(),
        ..RecommendedMenu::new(title, "요약")
    }
}

fn model_output() -> AgentOutput {
    AgentOutput::with_menus(
        "대한민국",
        vec![
            menu("돼지고기김치찌개", &["돼지고기", "김치"]),
            menu("두부김치", &["두부", "김치"]),
        ],
    )
}

/// 가구(지역 있음/없음) + 품목 → (token, hh)
async fn seed(app: &TestApp, region: Option<&str>) -> (String, i64) {
    let (uid, token) = app.seed_user("지역", None).await;
    let hh = app.seed_household(uid, "지역집").await;
    exec(
        app,
        "UPDATE households SET region_name = $1 WHERE id = $2",
        params![region.map(String::from), hh],
    )
    .await;
    for (name, days, category) in [
        ("돼지고기", 2, "MEAT_FISH"),
        ("김치", 20, "FRESH"),
        ("두부", 3, "FRESH"),
        ("계란", 9, "DAIRY"),
    ] {
        add_item(app, hh, uid, name, days, category).await;
    }
    (token, hh)
}

async fn stored_row(app: &TestApp, id: i64) -> (String, String) {
    let mut tx = app.state.db.begin().await.unwrap();
    let row = tx
        .fetch_one(
            "SELECT result_json, request_context_json FROM menu_recommendations WHERE id = $1",
            params![id],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    (
        row.get("result_json").unwrap(),
        row.get("request_context_json").unwrap(),
    )
}

async fn recommend(app: &TestApp, token: &str, hh: i64, body: Value) -> Value {
    let r = app
        .request(Method::POST, &menu_url(hh), Some(token), Some(body), &[])
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    let response = r.json();
    assert_eq!(response["status"], "SUCCEEDED", "{response}");
    response
}

// ---------------------------------------------------------------------------
// 1. 좌표는 받자마자 버린다
// ---------------------------------------------------------------------------

/// 예전 앱이 보내는 좌표 — 정상 값, 범위 밖 값, 엉뚱한 형식.
fn coordinate_bodies() -> Vec<Value> {
    vec![
        json!({"servings": 2}),
        json!({"servings": 2, "latitude": 37.497_942, "longitude": 127.027_621}),
        json!({"servings": 2, "latitude": "37.497942", "longitude": "127.027621"}),
        json!({"servings": 2, "latitude": 999.5, "longitude": -999.5}),
        json!({"servings": 2, "latitude": "여기", "longitude": [127.0, 37.0]}),
        json!({"servings": 2, "latitude": null, "longitude": null}),
    ]
}

/// 실행마다 달라지는 칸(식별자·시각)을 뺀 응답.
fn comparable(mut response: Value) -> Value {
    let map = response.as_object_mut().unwrap();
    for key in ["id", "created_at", "updated_at", "completed_at"] {
        map.remove(key);
    }
    response
}

#[test]
fn parsed_request_holds_no_coordinates() {
    let plain = MenuRecommendationRequest::from_value(&json!({"servings": 2})).unwrap();
    for body in coordinate_bodies() {
        let parsed = MenuRecommendationRequest::from_value(&body).unwrap();
        assert_eq!(parsed, plain, "{body}");
        let dumped = parsed.to_json();
        assert!(dumped["latitude"].is_null() && dumped["longitude"].is_null());
        assert_eq!(dumped, parsed.to_json_without_coordinates());
        // 디버그 출력(로그에 찍힐 수 있는 모양)에도 좌표 칸이 없다
        let debug = format!("{parsed:?}");
        assert!(
            !debug.contains("latitude") && !debug.contains("37.49"),
            "{debug}"
        );
    }
}

#[tokio::test]
async fn request_with_coordinates_behaves_like_one_without_on_stub() {
    for region in [Some("서울 강남구 역삼동"), None] {
        let mut seen: Option<(Value, String)> = None;
        for body in coordinate_bodies() {
            let app = TestApp::with_settings(|s| {
                base(s);
                s.ai_menu_mode = "stub".into();
            })
            .await;
            let (token, hh) = seed(&app, region).await;
            let response = recommend(&app, &token, hh, body.clone()).await;
            // Phase 261: 가구 지역이 있든 없든 결과의 지역 칸은 고정 값
            assert_eq!(response["resolved_region"], "대한민국", "{body}");
            let (result_json, context_json) =
                stored_row(&app, response["id"].as_i64().unwrap()).await;
            for text in [&response.to_string(), &result_json, &context_json] {
                assert!(!text.to_lowercase().contains("gps"), "{text}");
                assert!(!text.contains("37.49") && !text.contains("999.5"), "{text}");
                assert!(!text.contains("여기"), "{text}");
            }
            let context: Value = serde_json::from_str(&context_json).unwrap();
            assert!(context["latitude"].is_null() && context["longitude"].is_null());
            let now = (comparable(response), context_json);
            match &seen {
                None => seen = Some(now),
                Some(first) => assert_eq!(&now, first, "{body}"),
            }
        }
    }
}

#[tokio::test]
async fn request_with_coordinates_builds_the_same_prompts_on_fast_path() {
    let mut seen: Option<(Vec<String>, Vec<String>)> = None;
    for body in coordinate_bodies() {
        let mut app = TestApp::with_settings(|s| {
            live(s);
            s.ai_menu_pipeline = "fast".into();
            s.gemini_api_key = "gm-test".into();
        })
        .await;
        let fakes = Fakes::new(model_output(), Some((900, 100, 1000)));
        let (openai, gemini) = (fakes.openai.clone(), fakes.gemini.clone());
        reconfigure(&mut app, |_| {}, move |s| fakes.services(s));
        let (token, hh) = seed(&app, Some("서울 강남구 역삼동")).await;
        let response = recommend(&app, &token, hh, body.clone()).await;
        assert_eq!(response["resolved_region"], "대한민국");
        let prompts: Vec<String> = openai
            .calls()
            .iter()
            .map(|c| format!("{}\n---\n{}", c.system, c.user))
            .collect();
        let searches: Vec<String> = gemini.calls().iter().map(|c| c.prompt.clone()).collect();
        // Phase 261: 주변 마트 조회(MCP)는 없다 — 밖으로 나가는 글은 프롬프트와 검색 질의뿐이다
        assert!(!prompts.is_empty() && !searches.is_empty());
        for text in prompts.iter().chain(&searches) {
            assert!(!text.to_lowercase().contains("gps"), "{text}");
            assert!(
                !text.contains("37.49") && !text.contains("127.02"),
                "{text}"
            );
        }
        let now = (prompts, searches);
        match &seen {
            None => seen = Some(now),
            Some(first) => assert_eq!(&now, first, "{body}"),
        }
    }
}

// Phase 261: 동네 기능을 없앴다 — 4절(밖으로 나가는 지역 이름을 거친 단위로 줄이기)의 검사는 없앴다. 이제 지역
// 이름은 어떤 단위로도 밖으로 나가지 않는다(`phase261_no_region.rs`).

// ---------------------------------------------------------------------------
// 2. 구성원 목록
// ---------------------------------------------------------------------------

#[tokio::test]
async fn member_list_does_not_expose_other_members_email() {
    let app = TestApp::with_settings(|s| {
        s.rate_limit_enabled = false;
        s.allow_dev_login = true;
    })
    .await;
    let owner = app.dev_login("주인", "owner@example.com").await;
    let created = app
        .post(
            "/api/v1/households",
            Some(&owner),
            json!({"name": "우리집"}),
        )
        .await;
    assert_eq!(created.status, 201, "{}", created.text());
    let hh = created.json()["id"].as_i64().unwrap();
    let (member_id, member) = app.seed_user("식구", Some("siggu01")).await;
    app.seed_member(hh, member_id).await;

    for token in [&owner, &member] {
        let r = app
            .get(&format!("/api/v1/households/{hh}/members"), Some(token))
            .await;
        assert_eq!(r.status, 200, "{}", r.text());
        let text = r.text();
        assert!(!text.contains("owner@example.com"), "{text}");
        assert!(!text.contains("email"), "{text}");
        // 로그인 아이디도 싣지 않는다(닉네임만)
        assert!(
            !text.contains("username") && !text.contains("siggu01"),
            "{text}"
        );
        let list = r.json();
        let list = list.as_array().unwrap();
        assert_eq!(list.len(), 2);
        for row in list {
            let keys: Vec<&str> = row
                .as_object()
                .unwrap()
                .keys()
                .map(String::as_str)
                .collect();
            assert_eq!(keys, ["user_id", "nickname", "role", "joined_at"]);
        }
    }
    // 본인 이메일은 본인 정보에서 그대로 본다
    let me = app.get("/api/v1/users/me", Some(&owner)).await.json();
    assert_eq!(me["email"], "owner@example.com");
}

// ---------------------------------------------------------------------------
// 3. 사진의 부가 정보
// ---------------------------------------------------------------------------

fn chunk(name: &[u8; 4], body: &[u8]) -> Vec<u8> {
    let mut out = name.to_vec();
    out.extend_from_slice(&(body.len() as u32).to_le_bytes());
    out.extend_from_slice(body);
    if body.len() % 2 == 1 {
        out.push(0);
    }
    out
}

fn webp(chunks: &[Vec<u8>]) -> Vec<u8> {
    let body: Vec<u8> = chunks.concat();
    let mut out = b"RIFF".to_vec();
    out.extend_from_slice(&(body.len() as u32 + 4).to_le_bytes());
    out.extend_from_slice(b"WEBP");
    out.extend_from_slice(&body);
    out
}

async fn put_bytes(app: &TestApp, url: &str, token: &str, bytes: &[u8]) -> TestResponse {
    let request = Request::builder()
        .method(Method::PUT)
        .uri(url)
        .header("content-type", "image/webp")
        .header("authorization", format!("Bearer {token}"))
        .body(Body::from(bytes.to_vec()))
        .unwrap();
    app.request_raw(request).await
}

#[tokio::test]
async fn uploads_with_exif_or_xmp_are_rejected_and_not_stored() {
    let app = TestApp::with_settings(|s| s.rate_limit_enabled = false).await;
    let (uid, token) = app.seed_user("사진", None).await;
    let hh = app.seed_household(uid, "사진집").await;
    let urls = app
        .post(
            &format!("/api/v1/households/{hh}/items/photo-upload-url"),
            Some(&token),
            json!({"detail_size_bytes": 4096, "thumb_size_bytes": 4096}),
        )
        .await;
    assert_eq!(urls.status, 200, "{}", urls.text());
    let urls = urls.json();
    let url = urls["thumb_upload_url"].as_str().unwrap();
    let key = urls["thumb_image_key"].as_str().unwrap();
    let path = resolve_media_path(&app.state.settings, key).unwrap();

    let extended = chunk(b"VP8X", &[0x08, 0, 0, 0, 9, 0, 0, 9, 0, 0]);
    let image = chunk(b"VP8 ", &[1; 20]);
    let exif = chunk(b"EXIF", b"Exif\0\0MM\0*GPSLatitude 37.6912");
    let xmp = chunk(b"XMP ", b"<x:xmpmeta exif:GPSLatitude='37,41.47N'/>");

    // 부가 정보가 든 사진: 잘못된 이미지와 같은 코드, 이유를 알려 주는 문구 — 파일은 남지 않는다
    for tagged in [
        webp(&[extended.clone(), image.clone(), exif.clone()]),
        webp(&[extended.clone(), image.clone(), xmp.clone()]),
        webp(&[extended.clone(), exif.clone(), xmp, image.clone()]),
        webp(&[image.clone(), exif]),
    ] {
        let r = put_bytes(&app, url, &token, &tagged).await;
        assert_eq!(r.status, 400, "{}", r.text());
        assert_eq!(r.error_code(), "INVALID_MEDIA_FORMAT");
        assert_eq!(
            r.json()["error"]["message"],
            MEDIA_METADATA_ERROR_MESSAGE,
            "{}",
            r.text()
        );
        assert!(!path.exists());
    }

    // 깨진 파일: 전과 같은 오류, 멈추지 않는다
    let mut overrun = webp(std::slice::from_ref(&image));
    overrun[16..20].copy_from_slice(&u32::MAX.to_le_bytes());
    let full = webp(&[extended.clone(), image.clone()]);
    for broken in [
        b"RIFF\0\0\0\0WEBP".to_vec(),
        b"RIFF\0\0\0\0WEBPVP8 \0\0".to_vec(),
        webp(&[chunk(b"ICCP", &[1; 4])]),
        overrun,
        full[..full.len() - 7].to_vec(),
    ] {
        let r = put_bytes(&app, url, &token, &broken).await;
        assert_eq!(r.status, 400, "{}", r.text());
        assert_eq!(r.error_code(), "INVALID_MEDIA_FORMAT");
        assert_eq!(
            r.json()["error"]["message"],
            "유효한 WebP 이미지 파일이 아닙니다."
        );
        assert!(!path.exists());
    }

    // 부가 정보가 없는 사진(단순·무손실·확장 형식)은 그대로 저장된다 — 거절된 뒤의 재전송도 된다
    for clean in [
        webp(std::slice::from_ref(&image)),
        webp(&[chunk(b"VP8L", &[0x2f; 9])]),
        webp(&[
            chunk(b"VP8X", &[0x30, 0, 0, 0, 9, 0, 0, 9, 0, 0]),
            chunk(b"ICCP", &[7; 33]),
            chunk(b"ALPH", &[3; 5]),
            image.clone(),
        ]),
    ] {
        let r = put_bytes(&app, url, &token, &clean).await;
        assert_eq!(r.status, 200, "{}", r.text());
        assert_eq!(std::fs::read(&path).unwrap(), clean);
    }
}

// Phase 265: RIFF 머리말이 선언한 끝 뒤에 덧붙은 바이트 — 깨진 파일로 보지 않고, 저장하지 않는다.
// 덧붙은 것이 부가 정보 조각이면 거절한다.
#[tokio::test]
async fn bytes_after_the_declared_riff_size_are_dropped_or_rejected() {
    let app = TestApp::with_settings(|s| s.rate_limit_enabled = false).await;
    let (uid, token) = app.seed_user("사진", None).await;
    let hh = app.seed_household(uid, "사진집").await;
    let urls = app
        .post(
            &format!("/api/v1/households/{hh}/items/photo-upload-url"),
            Some(&token),
            json!({"detail_size_bytes": 4096, "thumb_size_bytes": 4096}),
        )
        .await;
    assert_eq!(urls.status, 200, "{}", urls.text());
    let urls = urls.json();
    let url = urls["thumb_upload_url"].as_str().unwrap();
    let key = urls["thumb_image_key"].as_str().unwrap();
    let path = resolve_media_path(&app.state.settings, key).unwrap();
    let file = webp(&[chunk(b"VP8 ", &[1; 20])]);

    // 선언한 크기 밖에 붙인 부가 정보 조각: 거절, 파일은 남지 않는다
    let tagged = [
        file.clone(),
        chunk(b"EXIF", b"Exif\0\0MM\0*GPSLatitude 37.6912"),
    ]
    .concat();
    let r = put_bytes(&app, url, &token, &tagged).await;
    assert_eq!(r.status, 400, "{}", r.text());
    assert_eq!(r.json()["error"]["message"], MEDIA_METADATA_ERROR_MESSAGE);
    assert!(!path.exists());

    // 조각으로 읽히지 않는 덧붙은 바이트(8바이트 이상): 받고, 선언한 끝까지만 저장한다
    let with_tail = [
        file.clone(),
        b"GPS 37.6912, 126.7654 trailing note".to_vec(),
    ]
    .concat();
    let r = put_bytes(&app, url, &token, &with_tail).await;
    assert_eq!(r.status, 200, "{}", r.text());
    assert_eq!(std::fs::read(&path).unwrap(), file);
    // 내려받는 것도 저장한 그대로(덧붙은 바이트 없음)
    let got = app.get(&format!("/api/v1/media/{key}"), Some(&token)).await;
    assert_eq!(got.status, 200);
    assert_eq!(got.bytes, file);
}
