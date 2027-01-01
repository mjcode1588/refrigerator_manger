//! Phase 259 — 개인정보 보완 (서버).
//!
//! 1. 메뉴 추천 요청의 좌표(`latitude`·`longitude`)는 받자마자 버린다. 예전 앱이 보내도 422 가 아니고,
//!    보내지 않은 요청과 결과·저장 값·프롬프트가 같다.
//! 2. 구성원 목록은 다른 사람의 이메일을 돌려주지 않는다(`auth_households.rs` 에서도 확인).
//! 3. 부가 정보(EXIF·XMP)가 든 WebP 는 저장하지 않는다.
//! 4. 서버 밖(마트 조회·검색 질의·프롬프트·워커)으로 나가는 지역 이름은 거친 단위로 줄인다. 저장 값과
//!    앱에 보여 주는 이름표는 그대로다.

mod ai_support;
mod common;

use std::sync::{Arc, Mutex};

use async_trait::async_trait;
use axum::body::Body;
use axum::http::{Method, Request};
use serde_json::{Value, json};

use ai_support::*;
use common::{TestApp, TestResponse};
use fridge_server::ai::agent::{
    HouseholdInfo, coarse_region_for_third_parties, price_research_prompt, resolve_region_label,
    result_region_label,
};
use fridge_server::ai::schema::{
    AgentOutput, AvailableIngredient, MenuRecommendationRequest, RecommendedMenu,
};
use fridge_server::ai::worker::{PyWorkerApi, WorkerResult, WorkerSuccess, WorkerUsage};
use fridge_server::config::Settings;
use fridge_server::params;
use fridge_server::services::media::{MEDIA_METADATA_ERROR_MESSAGE, resolve_media_path};

/// 지역 칸에 집 주소를 통째로 적은 가구.
const FULL_ADDRESS: &str = "경기도 고양시 일산서구 탄현동 123-4 201호";
const COARSE: &str = "경기도 고양시 일산서구";
/// 밖으로 나가는 글에 있으면 안 되는 토막.
const FINE_PARTS: [&str; 3] = ["탄현동", "123-4", "201호"];

fn base(s: &mut Settings) {
    s.rate_limit_enabled = false;
    s.ai_menu_daily_limit_per_household = 20;
    s.daiso_mcp_enabled = false;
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

struct FakeWorker {
    calls: Mutex<Vec<Value>>,
}

#[async_trait]
impl PyWorkerApi for FakeWorker {
    async fn run_deepagents(&self, _settings: &Settings, body: &Value) -> WorkerResult {
        self.calls.lock().unwrap().push(body.clone());
        Ok(WorkerSuccess {
            output: serde_json::to_value(model_output()).unwrap(),
            synthesis_model: "worker-model".into(),
            usage: vec![WorkerUsage {
                provider: "openai_bulk".into(),
                model_name: "worker-model".into(),
                task_role: "SUPERVISOR".into(),
                input_tokens: 90,
                output_tokens: 10,
                total_tokens: 100,
                search_calls: 0,
            }],
            notices: vec![],
            route: None,
            trace: None,
        })
    }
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

fn assert_coarse_only(what: &str, text: &str) {
    for part in FINE_PARTS {
        assert!(!text.contains(part), "{what} 에 `{part}`: {text}");
    }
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
    // 이름표: 가구 지역 또는 직접 적은 지역, 없으면 `대한민국`
    let household = HouseholdInfo {
        region_name: Some("서울 강남구".into()),
        ..Default::default()
    };
    assert_eq!(resolve_region_label(&household, &plain), "서울 강남구");
    assert_eq!(result_region_label(&household, &plain), "서울 강남구");
    assert_eq!(
        resolve_region_label(&HouseholdInfo::default(), &plain),
        "대한민국"
    );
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
            assert_eq!(
                response["resolved_region"],
                region.unwrap_or("대한민국"),
                "{body}"
            );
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
    let mut seen: Option<(Vec<String>, Vec<String>, Vec<String>)> = None;
    for body in coordinate_bodies() {
        let mut app = TestApp::with_settings(|s| {
            live(s);
            s.ai_menu_pipeline = "fast".into();
            s.gemini_api_key = "gm-test".into();
            s.daiso_mcp_enabled = true;
        })
        .await;
        let fakes = Fakes::new(model_output(), Some((900, 100, 1000)));
        let (openai, gemini, daiso) = (
            fakes.openai.clone(),
            fakes.gemini.clone(),
            fakes.daiso.clone(),
        );
        reconfigure(&mut app, |_| {}, move |s| fakes.services(s));
        let (token, hh) = seed(&app, Some("서울 강남구 역삼동")).await;
        let response = recommend(&app, &token, hh, body.clone()).await;
        assert_eq!(response["resolved_region"], "서울 강남구 역삼동");
        let prompts: Vec<String> = openai
            .calls()
            .iter()
            .map(|c| format!("{}\n---\n{}", c.system, c.user))
            .collect();
        let searches: Vec<String> = gemini.calls().iter().map(|c| c.prompt.clone()).collect();
        let marts = daiso.mart_calls.lock().unwrap().clone();
        assert!(!prompts.is_empty() && !searches.is_empty() && !marts.is_empty());
        for text in prompts.iter().chain(&searches).chain(&marts) {
            assert!(!text.to_lowercase().contains("gps"), "{text}");
            assert!(
                !text.contains("37.49") && !text.contains("127.02"),
                "{text}"
            );
        }
        let now = (prompts, searches, marts);
        match &seen {
            None => seen = Some(now),
            Some(first) => assert_eq!(&now, first, "{body}"),
        }
    }
}

// ---------------------------------------------------------------------------
// 4. 밖으로 나가는 지역 이름
// ---------------------------------------------------------------------------

#[test]
fn coarse_region_keeps_three_tokens_without_digits() {
    for (typed, sent) in [
        (FULL_ADDRESS, COARSE),
        ("고양시 탄현동", "고양시 탄현동"),
        ("서울", "서울"),
        ("서울 강남구 역삼동", "서울 강남구 역삼동"),
        (
            "서울특별시 강남구 역삼동 푸른아파트",
            "서울특별시 강남구 역삼동",
        ),
        // 도로명 주소: 건물 번호·층은 빠진다
        ("서울 강남구 테헤란로 152 3층", "서울 강남구 테헤란로"),
        // 숫자가 든 토막은 어디에 있어도 빠진다(번지·동호수·우편번호·전각 숫자)
        ("06236 서울 강남구 역삼동", "서울 강남구 역삼동"),
        ("101동 1204호 부산 해운대구", "부산 해운대구"),
        ("서울 종로3가", "서울"),
        ("고양시 １２３번지", "고양시"),
        // 공백 정리
        ("  경기도\t고양시   일산서구  ", COARSE),
        // 남는 것이 없으면 나라 이름
        ("", "대한민국"),
        ("   ", "대한민국"),
        ("123-4 201호", "대한민국"),
        ("대한민국", "대한민국"),
    ] {
        assert_eq!(coarse_region_for_third_parties(typed), sent, "{typed:?}");
        // 이미 줄인 값은 다시 줄여도 같다
        assert_eq!(coarse_region_for_third_parties(sent), sent);
    }
    // 가격 검색 질의는 받은 지역을 그대로 쓴다 — 부르는 쪽이 줄인 값을 넘긴다
    let query = price_research_prompt(&coarse_region_for_third_parties(FULL_ADDRESS), "두부");
    assert!(query.contains(&format!("지역 '{COARSE}'")), "{query}");
    assert_coarse_only("price query", &query);
}

#[tokio::test]
async fn fast_path_sends_only_the_coarse_region_out() {
    // (가구 지역, 요청에 직접 적은 지역)
    for (household_region, typed) in [
        (Some(FULL_ADDRESS), None),
        (Some("서울 강남구"), Some(FULL_ADDRESS)),
    ] {
        let mut app = TestApp::with_settings(|s| {
            live(s);
            s.ai_menu_pipeline = "fast".into();
            s.gemini_api_key = "gm-test".into();
            s.daiso_mcp_enabled = true;
        })
        .await;
        let fakes = Fakes::new(model_output(), Some((900, 100, 1000)));
        let (openai, gemini, daiso) = (
            fakes.openai.clone(),
            fakes.gemini.clone(),
            fakes.daiso.clone(),
        );
        reconfigure(&mut app, |_| {}, move |s| fakes.services(s));
        let (token, hh) = seed(&app, household_region).await;
        let mut body = json!({"servings": 2});
        if let Some(t) = typed {
            body["region_override"] = json!(t);
        }
        let response = recommend(&app, &token, hh, body).await;

        // 앱에 보여 주는 이름표·저장 값은 적은 그대로
        assert_eq!(response["resolved_region"], FULL_ADDRESS);
        let (result_json, context_json) = stored_row(&app, response["id"].as_i64().unwrap()).await;
        let result: Value = serde_json::from_str(&result_json).unwrap();
        assert_eq!(result["resolved_region"], FULL_ADDRESS);
        let context: Value = serde_json::from_str(&context_json).unwrap();
        assert_eq!(context["region_override"], json!(typed));

        // 마트 조회(MCP)
        assert_eq!(*daiso.mart_calls.lock().unwrap(), vec![COARSE.to_string()]);
        // 검색 질의(Gemini)
        let searches = gemini.calls();
        assert!(!searches.is_empty());
        for call in &searches {
            assert_coarse_only("gemini prompt", &call.prompt);
        }
        assert!(
            searches
                .iter()
                .any(|c| c.prompt.contains(&format!("지역 '{COARSE}'"))),
            "{searches:?}"
        );
        // 메뉴를 만드는 프롬프트
        let calls = openai.calls();
        assert!(!calls.is_empty());
        for call in &calls {
            assert_coarse_only("system prompt", &call.system);
            assert_coarse_only("user prompt", &call.user);
            assert!(
                call.user.contains(&format!("기준 지역: {COARSE}\n")),
                "{}",
                call.user
            );
        }
    }
}

#[tokio::test]
async fn worker_receives_only_the_coarse_region() {
    for (household_region, typed) in [
        (Some(FULL_ADDRESS), None),
        (None, Some(FULL_ADDRESS)),
        (Some("고양시 탄현동"), None),
    ] {
        let mut app = TestApp::with_settings(|s| {
            live(s);
            s.ai_menu_pipeline = "deepagents".into();
            s.py_ai_worker_url = "http://ai-worker.invalid:8100".into();
            s.py_ai_worker_token = "worker-secret".into();
        })
        .await;
        let worker = Arc::new(FakeWorker {
            calls: Mutex::new(vec![]),
        });
        let for_app = worker.clone();
        reconfigure(
            &mut app,
            |_| {},
            move |s| {
                Fakes::new(AgentOutput::default(), Some((900, 100, 1000)))
                    .services(s)
                    .with_py_worker(for_app)
            },
        );
        let (token, hh) = seed(&app, household_region).await;
        let mut body = json!({"servings": 2});
        if let Some(t) = typed {
            body["region_override"] = json!(t);
        }
        let response = recommend(&app, &token, hh, body).await;
        let shown = typed.or(household_region).unwrap();
        assert_eq!(response["resolved_region"], shown);

        let calls = worker.calls.lock().unwrap().clone();
        assert_eq!(calls.len(), 1);
        let sent = coarse_region_for_third_parties(shown);
        assert_eq!(calls[0]["resolved_region"], sent);
        assert_eq!(
            calls[0]["request"]["region_override"],
            json!(typed.map(coarse_region_for_third_parties))
        );
        if shown == FULL_ADDRESS {
            assert_eq!(sent, COARSE);
            assert_coarse_only("worker request", &calls[0].to_string());
        } else {
            // 이미 거친 이름은 그대로 간다
            assert_eq!(sent, shown);
        }
        assert!(calls[0]["request"]["latitude"].is_null());
        assert!(calls[0]["request"]["longitude"].is_null());
    }
}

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
