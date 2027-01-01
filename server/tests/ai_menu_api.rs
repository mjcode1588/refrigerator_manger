//! AI 오늘의 메뉴 추천 API 통합 테스트.
//!
//! 포팅 대상: `tests/test_menu_recommendations.py`, `tests/test_phase23_menu_recommendations.py`,
//! `tests/test_phase24_menu_api.py`.

mod ai_support;
mod common;

use std::collections::BTreeSet;
use std::sync::Arc;

use chrono::Duration;
use serde_json::{Value, json};

use ai_support::*;
use common::TestApp;
use fridge_server::ai::llm::LlmError;
use fridge_server::ai::schema::{
    AgentOutput, AvailableIngredient, MissingIngredient, RecommendedMenu,
};
use fridge_server::config::Settings;
use fridge_server::params;
use fridge_server::time::utc_now;

fn stub_settings(s: &mut Settings) {
    s.ai_menu_mode = "stub".into();
    s.openai_model = "gpt-6-luna".into();
    s.ai_menu_daily_limit_per_household = 1;
    s.rate_limit_enabled = false;
}

async fn new_user_household(app: &TestApp, nickname: &str, hh_name: &str) -> (i64, String, i64) {
    let (uid, token) = app.seed_user(nickname, None).await;
    let hh = app.seed_household(uid, hh_name).await;
    (uid, token, hh)
}

fn keys(v: &Value) -> BTreeSet<String> {
    v.as_object().unwrap().keys().cloned().collect()
}

fn set(items: &[&str]) -> BTreeSet<String> {
    items.iter().map(|s| s.to_string()).collect()
}

// ===========================================================================
// test_menu_recommendations.py
// ===========================================================================

#[tokio::test]
async fn menu_recommendation_end_to_end_and_shopping_integration() {
    let app = TestApp::with_settings(|s| {
        s.ai_menu_mode = "stub".into();
        s.openai_model = "gpt-6-luna".into();
        s.rate_limit_enabled = false;
    })
    .await;
    let (uid, token, hh) = new_user_household(&app, "민수", "우리집").await;
    exec(
        &app,
        "UPDATE households SET region_name = $1, preferred_marts = $2 WHERE id = $3",
        params!["서울 강남구 역삼동", "이마트,홈플러스,쿠팡", hh],
    )
    .await;
    let pork = insert_item(
        &app,
        hh,
        uid,
        "돼지고기 앞다리살",
        "MEAT_FISH",
        "팩",
        Some(2),
        "ACTIVE",
    )
    .await;
    let kimchi = insert_item(
        &app,
        hh,
        uid,
        "배추김치",
        "FRESH",
        "포기",
        Some(10),
        "ACTIVE",
    )
    .await;

    let r = app
        .post(
            &menu_url(hh),
            Some(&token),
            json!({"servings": 2, "max_cook_minutes": 30, "style_preference": "얼큰한 한식", "prioritize_expiring": true}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    let rec = r.json();
    assert_eq!(rec["model_name"], "gpt-6-luna-stub");
    // Phase 261: 동네 기능을 없앴다 — 가구 지역·단골 마트가 저장돼 있어도 결과에 없다
    assert_eq!(rec["resolved_region"], "대한민국");
    for gone in ["역삼", "강남", "홈플러스", "주변"] {
        assert!(!r.text().contains(gone), "{gone}: {}", r.text());
    }
    assert_eq!(rec["status"], "SUCCEEDED");
    assert_eq!(rec["progress_stage"], "완료");
    assert_eq!(rec["requested_by_nickname"], "민수");
    // 응답 필드 순서 (Pydantic MenuRecommendationResponse)
    let order: Vec<&str> = rec
        .as_object()
        .unwrap()
        .keys()
        .map(String::as_str)
        .collect();
    assert_eq!(
        order,
        vec![
            "id",
            "household_id",
            "requested_by_nickname",
            "model_name",
            "status",
            "progress_stage",
            "error_code",
            "error_message",
            "resolved_region",
            "fridge_only",
            "selected_item_ids",
            "selected_item_names",
            "fallback_notice",
            "menus",
            "usage_summary",
            "created_at",
            // Phase 152: 요청 조건(맨 뒤)
            "request_conditions"
        ]
    );
    let menus = rec["menus"].as_array().unwrap();
    assert!(!menus.is_empty());
    let menu = &menus[0];
    assert!(menu["recipe_url"].as_str().unwrap().starts_with("https://"));
    // Phase 250: stub 은 실제 요리 목록의 첫 후보를 고른다. 후보가 없을 때만 예전 샘플 제목
    // (`냉장고 털이 돼지고기 김치찌개`)을 쓴다.
    // Phase 267: 첫 주재료가 고기인 요리에 점수를 더해 첫 후보는 제육볶음이다(그 전에는 돼지고기김치찌개)
    assert_eq!(menu["title"], "제육볶음 (얼큰한 한식)");
    let matched: Vec<i64> = menu["available_ingredients"]
        .as_array()
        .unwrap()
        .iter()
        .filter_map(|i| i["matched_item_id"].as_i64())
        .collect();
    // (제육볶음은 김치를 쓰지 않는다 — 맞은 품목은 돼지고기다)
    assert!(matched.contains(&pork) && !matched.contains(&kimchi));
    let missing = menu["missing_ingredients"].as_array().unwrap();
    assert!(!missing.is_empty());
    // Phase 263: 가격 정보를 없앴다 — 부족 재료는 이름·필요량·분류만 있고, 예전 앱이 읽는 가격 칸은 키만 남아
    // 빈 목록·null 이다(가게 이름·가격이 응답 어디에도 없다)
    assert_eq!(missing[0]["name"], "두부 1모");
    assert_eq!(missing[0]["category"], "FRESH");
    for miss in missing {
        assert_eq!(miss["nearby_mart_options"], json!([]));
        assert_eq!(miss["online_shopping_options"], json!([]));
    }
    assert_eq!(menu["estimated_missing_cost_nearby_krw"], Value::Null);
    assert_eq!(menu["estimated_missing_cost_online_krw"], Value::Null);
    for gone in ["이마트", "쿠팡", "price_krw", "store_name", "원\""] {
        assert!(!r.text().contains(gone), "{gone}: {}", r.text());
    }

    // 목록 / 상세
    let history = app.get(&menu_url(hh), Some(&token)).await;
    assert_eq!(history.status, 200);
    assert_eq!(history.json().as_array().unwrap().len(), 1);
    assert_eq!(history.json()[0]["id"], rec["id"]);
    let id = rec["id"].as_i64().unwrap();
    let detail = app
        .get(&format!("{}/{id}", menu_url(hh)), Some(&token))
        .await;
    assert_eq!(detail.status, 200);
    assert_eq!(detail.json(), rec);

    // 다른 가구 사용자는 403
    let (_, outsider) = app.seed_user("외부인", None).await;
    let forbidden = app.get(&menu_url(hh), Some(&outsider)).await;
    assert_eq!(forbidden.status, 403);

    // 활동 로그
    let detail_json: String = {
        let mut tx = app.state.db.begin().await.unwrap();
        let row = tx
            .fetch_one(
                "SELECT detail_json FROM activity_logs WHERE entity_type = 'MENU_RECOMMENDATION' AND entity_id = $1",
                params![id],
            )
            .await
            .unwrap();
        tx.commit().await.unwrap();
        row.get("detail_json").unwrap()
    };
    let detail_v: Value = serde_json::from_str(&detail_json).unwrap();
    assert_eq!(
        detail_v,
        json!({
            "model_name": "gpt-6-luna-stub",
            "menu_titles": ["제육볶음 (얼큰한 한식)"],
            // Phase 261: 활동 기록에도 지역 이름을 남기지 않는다
            "resolved_region": "대한민국",
            "fridge_only": false,
            "selected_item_count": 0,
            "provider_preference": "auto"
        })
    );

    // 부족 재료 → 장보기 목록
    let add = app
        .post(
            &format!("{}/{id}/add-to-shopping", menu_url(hh)),
            Some(&token),
            json!({"items": [
                {"name": "두부 1모", "category": "FRESH", "quantity": 1, "unit": "모", "memo": "쿠팡 1,980원 / GS25 2,200원"},
                {"name": "대파", "category": "FRESH", "quantity": 1, "unit": "단", "memo": "이마트 약 2,980원"}
            ]}),
        )
        .await;
    assert_eq!(add.status, 201, "{}", add.text());
    assert_eq!(add.json()["added_count"], 2);
    assert_eq!(add.json()["shopping_item_ids"].as_array().unwrap().len(), 2);
    let mut tx = app.state.db.begin().await.unwrap();
    let rows = tx
        .fetch_all(
            "SELECT name, category, is_purchased FROM shopping_items WHERE household_id = $1 ORDER BY id",
            params![hh],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    let names: Vec<String> = rows.iter().map(|r| r.get("name").unwrap()).collect();
    assert_eq!(names, vec!["두부 1모", "대파"]);
    assert_eq!(rows[0].get::<String>("category").unwrap(), "FRESH");
    assert!(!rows[0].get::<bool>("is_purchased").unwrap());

    // Phase 73: 다시 누르면 아직 사지 않은 같은 이름(공백·대소문자 무시)과 요청 안 중복은 건너뜀
    let again = app
        .post(
            &format!("{}/{id}/add-to-shopping", menu_url(hh)),
            Some(&token),
            json!({"items": [
                {"name": " 두부 1모 ", "category": "FRESH"},
                {"name": "Tofu", "category": "FRESH"},
                {"name": "tofu", "category": "FRESH"}
            ]}),
        )
        .await;
    assert_eq!(again.status, 201, "{}", again.text());
    assert_eq!(again.json()["added_count"], 1);
    assert_eq!(again.json()["skipped_names"], json!(["두부 1모", "tofu"]));
    // 모두 이미 있으면 0개, 활동 기록도 남기지 않음
    let before = shopping_activity_count(&app, hh).await;
    let none = app
        .post(
            &format!("{}/{id}/add-to-shopping", menu_url(hh)),
            Some(&token),
            json!({"items": [{"name": "대파", "category": "FRESH"}]}),
        )
        .await;
    assert_eq!(none.status, 201, "{}", none.text());
    assert_eq!(none.json()["added_count"], 0);
    assert_eq!(none.json()["shopping_item_ids"], json!([]));
    assert_eq!(shopping_activity_count(&app, hh).await, before);
    // 이미 산 항목은 막지 않음
    exec(
        &app,
        "UPDATE shopping_items SET is_purchased = $1 WHERE household_id = $2 AND name = '대파'",
        params![true, hh],
    )
    .await;
    let rebuy = app
        .post(
            &format!("{}/{id}/add-to-shopping", menu_url(hh)),
            Some(&token),
            json!({"items": [{"name": "대파", "category": "FRESH"}]}),
        )
        .await;
    assert_eq!(rebuy.json()["added_count"], 1, "{}", rebuy.text());
    // 동시에 두 번 보내도 한 번만 들어감
    let url = format!("{}/{id}/add-to-shopping", menu_url(hh));
    let body = json!({"items": [{"name": "애호박", "category": "FRESH"}]});
    let (a, b) = tokio::join!(
        app.post(&url, Some(&token), body.clone()),
        app.post(&url, Some(&token), body.clone())
    );
    assert_eq!(
        (a.status, b.status),
        (201, 201),
        "{} / {}",
        a.text(),
        b.text()
    );
    let total =
        a.json()["added_count"].as_i64().unwrap() + b.json()["added_count"].as_i64().unwrap();
    assert_eq!(total, 1);

    // ItemCategory 가 아닌 값은 422, 가구에 없는 카테고리는 첫 카테고리로 대체
    let bad = app
        .post(
            &format!("{}/{id}/add-to-shopping", menu_url(hh)),
            Some(&token),
            json!({"items": [{"name": "굴소스", "category": "CUSTOM_NOPE"}]}),
        )
        .await;
    assert_eq!(bad.status, 422);
    assert_eq!(
        bad.json()["detail"][0]["loc"],
        json!(["body", "items", 0, "category"])
    );
    exec(
        &app,
        "DELETE FROM household_categories WHERE household_id = $1 AND code = 'SAUCE'",
        params![hh],
    )
    .await;
    let add2 = app
        .post(
            &format!("{}/{id}/add-to-shopping", menu_url(hh)),
            Some(&token),
            json!({"items": [{"name": "굴소스", "category": "SAUCE"}]}),
        )
        .await;
    assert_eq!(add2.status, 201, "{}", add2.text());
    let mut tx = app.state.db.begin().await.unwrap();
    let cat: String = tx
        .fetch_one(
            "SELECT category FROM shopping_items WHERE name = '굴소스'",
            params![],
        )
        .await
        .unwrap()
        .get("category")
        .unwrap();
    tx.commit().await.unwrap();
    assert_eq!(cat, "FRESH");
    // 다른 가구 경로로는 404
    let (_, other_token, other_hh) = new_user_household(&app, "남", "남의집").await;
    let nf = app
        .get(&format!("{}/{id}", menu_url(other_hh)), Some(&other_token))
        .await;
    assert_eq!(nf.status, 404);
    assert_eq!(nf.error_code(), "MENU_RECOMMENDATION_NOT_FOUND");
}

#[tokio::test]
async fn menu_recommendation_rate_limit() {
    let app = TestApp::with_settings(|s| {
        s.ai_menu_mode = "stub".into();
        s.rate_limit_enabled = true;
        s.rate_limit_ai_menu_per_minute = 2;
        s.ai_menu_daily_limit_per_household = 10;
    })
    .await;
    let (_, token, hh) = new_user_household(&app, "한도테스트", "테스트가구").await;
    for _ in 0..2 {
        let r = app
            .post(&menu_url(hh), Some(&token), json!({"servings": 2}))
            .await;
        assert_eq!(r.status, 201, "{}", r.text());
    }
    let blocked = app
        .post(&menu_url(hh), Some(&token), json!({"servings": 2}))
        .await;
    assert_eq!(blocked.status, 429);
    assert_eq!(blocked.error_code(), "RATE_LIMITED");
}

#[tokio::test]
async fn menu_recommendation_daily_limit_and_household_sharing() {
    let app = TestApp::with_settings(stub_settings).await;
    let (a_id, user_a) = app.seed_user("유저A", None).await;
    let (b_id, user_b) = app.seed_user("유저B", None).await;
    let hh = app.seed_household(a_id, "부부냉장고").await;
    app.seed_member(hh, b_id).await;

    let st = status(&app, &user_a, hh).await;
    assert_eq!(st["daily_limit"], 1);
    assert_eq!(st["used_today"], 0);
    assert_eq!(st["remaining_today"], 1);
    assert_eq!(st["today_recommendation_id"], Value::Null);
    assert!(st["resets_at"].is_string());

    let r = app
        .post(&menu_url(hh), Some(&user_a), json!({"servings": 2}))
        .await;
    assert_eq!(r.status, 201);
    let rec = r.json();
    assert_eq!(rec["requested_by_nickname"], "유저A");

    let st = status(&app, &user_b, hh).await;
    assert_eq!(st["used_today"], 1);
    assert_eq!(st["remaining_today"], 0);
    assert_eq!(st["today_recommendation_id"], rec["id"]);

    let shared = app.get(&menu_url(hh), Some(&user_b)).await.json();
    assert_eq!(shared.as_array().unwrap().len(), 1);
    assert_eq!(shared[0]["id"], rec["id"]);
    assert_eq!(shared[0]["requested_by_nickname"], "유저A");

    let blocked = app
        .post(&menu_url(hh), Some(&user_b), json!({"servings": 2}))
        .await;
    assert_eq!(blocked.status, 429);
    let err = &blocked.json()["error"];
    assert_eq!(err["code"], "AI_DAILY_LIMIT_REACHED");
    assert_eq!(
        err["message"],
        "오늘의 AI 메뉴 추천은 하루 1회만 이용할 수 있습니다. 내일 0시(KST)에 초기화되며, 오늘 받은 추천 결과를 가족과 함께 확인해 주세요."
    );
    let d = &err["details"];
    assert_eq!(d["daily_limit"], 1);
    assert_eq!(d["used_today"], 1);
    assert_eq!(d["remaining_today"], 0);
    assert_eq!(d["today_recommendation_id"], rec["id"]);
    assert!(
        d["resets_at"]
            .as_str()
            .unwrap()
            .ends_with("T15:00:00+00:00")
    );
}

#[tokio::test]
async fn menu_recommendation_failed_does_not_consume_daily_quota() {
    let mut app = TestApp::with_settings(|s| {
        s.ai_menu_daily_limit_per_household = 1;
        s.ai_menu_mode = "live".into();
        s.openai_api_key = String::new();
        s.gemini_api_key = String::new();
        s.rate_limit_enabled = false;
    })
    .await;
    let (_, token, hh) = new_user_household(&app, "재시도유저", "재시도가구").await;

    let r = app
        .post(
            &format!("{}?async_mode=true", menu_url(hh)),
            Some(&token),
            json!({"servings": 2}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    assert_eq!(r.json()["status"], "RUNNING");
    assert_eq!(r.json()["model_name"], "gpt-5.6-luna");
    let id = r.json()["id"].as_i64().unwrap();
    let detail = wait_job(&app, &token, hh, id).await;
    assert_eq!(detail["status"], "FAILED");
    assert_eq!(detail["error_code"], "AI_NOT_CONFIGURED");
    assert_eq!(detail["progress_stage"], "실패");

    let st = status(&app, &token, hh).await;
    assert_eq!(st["used_today"], 0);
    assert_eq!(st["remaining_today"], 1);

    // 동기 요청은 503 AI_NOT_CONFIGURED
    let sync = app
        .post(&menu_url(hh), Some(&token), json!({"servings": 2}))
        .await;
    assert_eq!(sync.status, 503);
    assert_eq!(sync.error_code(), "AI_NOT_CONFIGURED");

    reconfigure_plain(&mut app, |s| s.ai_menu_mode = "stub".into());
    let retry = app
        .post(&menu_url(hh), Some(&token), json!({"servings": 2}))
        .await;
    assert_eq!(retry.status, 201);
}

#[tokio::test]
async fn stale_running_jobs_are_reaped_and_do_not_consume_quota() {
    let app = TestApp::with_settings(stub_settings).await;
    let (uid, token, hh) = new_user_household(&app, "오래된작업", "작업집").await;
    exec(
        &app,
        "INSERT INTO menu_recommendations (household_id, requested_by, request_context_json, result_json, model_name, \
         created_at, status, progress_stage) VALUES ($1, $2, '{}', '{}', 'gpt-5.6-luna', $3, 'RUNNING', '분석 중')",
        params![hh, uid, utc_now() - Duration::minutes(6)],
    )
    .await;
    let st = status(&app, &token, hh).await;
    assert_eq!(st["used_today"], 0);
    let list = app.get(&menu_url(hh), Some(&token)).await.json();
    assert_eq!(list[0]["status"], "FAILED");
    assert_eq!(list[0]["error_code"], "AI_JOB_STALE");
    assert_eq!(list[0]["progress_stage"], "시간 초과");
    // 결과 JSON 이 비정상이면 빈 결과로 표시
    assert_eq!(list[0]["resolved_region"], "대한민국");
    assert_eq!(list[0]["menus"], json!([]));
}

// ===========================================================================
// test_phase23_menu_recommendations.py
// ===========================================================================

#[tokio::test]
async fn selected_items_fridge_only_success_returns_extended_fields() {
    let app = TestApp::with_settings(stub_settings).await;
    let (uid, token, hh) = new_user_household(&app, "선택유저", "선택가구").await;
    let pork = add_item(&app, hh, uid, "삼겹살", 2, "MEAT_FISH").await;
    let kimchi = add_item(&app, hh, uid, "배추김치", 10, "FRESH").await;
    let onion = add_item(&app, hh, uid, "양파", 5, "FRESH").await;
    add_item(&app, hh, uid, "우유", 1, "DAIRY").await;

    let r = app
        .post(
            &menu_url(hh),
            Some(&token),
            json!({"servings": 2, "selected_item_ids": [kimchi, pork, kimchi, onion], "fridge_only": true}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    let body = r.json();
    assert_eq!(body["status"], "SUCCEEDED");
    assert_eq!(body["fridge_only"], true);
    assert_eq!(body["selected_item_ids"], json!([kimchi, pork, onion]));
    assert_eq!(
        body["selected_item_names"],
        json!(["배추김치", "삼겹살", "양파"])
    );
    assert_eq!(body["fallback_notice"], Value::Null);
    let menu = &body["menus"][0];
    assert_eq!(menu["missing_ingredients"], json!([]));
    assert_eq!(menu["estimated_missing_cost_nearby_krw"], Value::Null);
    assert_eq!(menu["estimated_missing_cost_online_krw"], Value::Null);
    let used: BTreeSet<String> = menu["used_selected_items"]
        .as_array()
        .unwrap()
        .iter()
        .map(|v| v.as_str().unwrap().to_string())
        .collect();
    assert_eq!(used, set(&["배추김치", "삼겹살", "양파"]));
    assert!(!menu["pantry_seasonings"].as_array().unwrap().is_empty());
    assert!(
        menu["available_ingredients"]
            .as_array()
            .unwrap()
            .iter()
            .all(|i| !i["matched_item_id"].is_null())
    );
    assert_eq!(menu["youtube_video_id"], "dQw4w9WgXcQ");
    assert_eq!(
        menu["youtube_url"],
        "https://www.youtube.com/watch?v=dQw4w9WgXcQ"
    );
    assert!(menu["youtube_title"].is_string());

    let id = body["id"].as_i64().unwrap();
    let detail = app
        .get(&format!("{}/{id}", menu_url(hh)), Some(&token))
        .await
        .json();
    assert_eq!(detail["fridge_only"], true);
    assert_eq!(
        detail["selected_item_names"],
        json!(["배추김치", "삼겹살", "양파"])
    );
    assert_eq!(
        detail["menus"][0]["used_selected_items"],
        menu["used_selected_items"]
    );
    let listed = app.get(&menu_url(hh), Some(&token)).await.json();
    assert_eq!(listed[0]["selected_item_ids"], body["selected_item_ids"]);
    assert_eq!(status(&app, &token, hh).await["used_today"], 1);

    // request_context_json 은 model_dump(mode="json") 순서 그대로 저장
    let mut tx = app.state.db.begin().await.unwrap();
    let row = tx
        .fetch_one(
            "SELECT request_context_json FROM menu_recommendations WHERE id = $1",
            params![id],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    assert_eq!(
        row.get::<String>("request_context_json").unwrap(),
        format!(
            "{{\"servings\": 2, \"max_cook_minutes\": null, \"style_preference\": null, \"exclude_ingredients\": [], \
             \"prioritize_expiring\": true, \"selected_item_ids\": [{kimchi}, {pork}, {onion}], \"fridge_only\": true, \
             \"provider_preference\": \"auto\", \"latitude\": null, \"longitude\": null, \"region_override\": null}}"
        )
    );
}

#[tokio::test]
async fn default_request_keeps_legacy_behavior_without_prices() {
    let app = TestApp::with_settings(stub_settings).await;
    let (uid, token, hh) = new_user_household(&app, "기본유저", "기본가구").await;
    add_item(&app, hh, uid, "돼지고기 앞다리살", 2, "MEAT_FISH").await;
    let r = app
        .post(&menu_url(hh), Some(&token), json!({"servings": 2}))
        .await;
    assert_eq!(r.status, 201);
    let body = r.json();
    assert_eq!(body["fridge_only"], false);
    assert_eq!(body["selected_item_ids"], json!([]));
    assert_eq!(body["selected_item_names"], json!([]));
    let menu = &body["menus"][0];
    assert!(!menu["missing_ingredients"].as_array().unwrap().is_empty());
    // Phase 263: 예상 비용은 언제나 null
    assert!(menu["estimated_missing_cost_online_krw"].is_null());
    assert!(menu["estimated_missing_cost_nearby_krw"].is_null());
    assert_eq!(menu["used_selected_items"], json!([]));
}

#[tokio::test]
async fn invalid_selected_items_blocked_before_quota_reservation() {
    let app = TestApp::with_settings(stub_settings).await;
    let (owner_id, owner, hh) = new_user_household(&app, "주인", "주인가구").await;
    let (att_id, _attacker, other_hh) = new_user_household(&app, "타가구", "타가구집").await;
    let mine = add_item(&app, hh, owner_id, "두부", 3, "FRESH").await;
    let foreign = add_item(&app, other_hh, att_id, "소고기", 3, "MEAT_FISH").await;
    let discarded = insert_item(
        &app,
        hh,
        owner_id,
        "상한 우유",
        "DAIRY",
        "개",
        Some(1),
        "DISCARDED",
    )
    .await;

    let mut bodies = vec![];
    for ids in [
        vec![mine, foreign],
        vec![discarded],
        vec![mine, 987_654_321],
    ] {
        let r = app
            .post(
                &menu_url(hh),
                Some(&owner),
                json!({"selected_item_ids": ids}),
            )
            .await;
        assert_eq!(r.status, 400, "{}", r.text());
        let err = r.json()["error"].clone();
        assert_eq!(err["code"], "INVALID_SELECTED_ITEMS");
        bodies.push((err["message"].clone(), err["details"].clone()));
    }
    assert!(bodies.windows(2).all(|w| w[0] == w[1]));
    assert_eq!(
        bodies[0].0,
        "선택한 식재료 중 현재 냉장고에서 사용할 수 없는 항목이 있습니다. 식재료 목록을 새로고침한 뒤 다시 선택해 주세요."
    );
    let st = status(&app, &owner, hh).await;
    assert_eq!(st["used_today"], 0);
    assert_eq!(st["remaining_today"], 1);
    assert_eq!(app.get(&menu_url(hh), Some(&owner)).await.json(), json!([]));

    let ok = app
        .post(
            &menu_url(hh),
            Some(&owner),
            json!({"selected_item_ids": [mine]}),
        )
        .await;
    assert_eq!(ok.status, 201);
    assert_eq!(ok.json()["selected_item_names"], json!(["두부"]));
}

#[tokio::test]
async fn fridge_only_empty_inventory_returns_400_without_quota() {
    let app = TestApp::with_settings(stub_settings).await;
    let (_, token, hh) = new_user_household(&app, "빈냉장고", "빈가구").await;
    let r = app
        .post(&menu_url(hh), Some(&token), json!({"fridge_only": true}))
        .await;
    assert_eq!(r.status, 400);
    assert_eq!(r.error_code(), "EMPTY_FRIDGE_INVENTORY");
    assert_eq!(status(&app, &token, hh).await["used_today"], 0);
    let legacy = app
        .post(&menu_url(hh), Some(&token), json!({"fridge_only": false}))
        .await;
    assert_eq!(legacy.status, 201);
}

#[tokio::test]
async fn request_schema_validation_rejects_bad_selected_ids() {
    let app = TestApp::with_settings(stub_settings).await;
    let (_, token, hh) = new_user_household(&app, "검증유저", "검증가구").await;
    let payloads = vec![
        json!({"selected_item_ids": [0]}),
        json!({"selected_item_ids": [-3]}),
        json!({"selected_item_ids": ["5"]}),
        json!({"selected_item_ids": [true]}),
        json!({"selected_item_ids": [1.5]}),
        json!({"selected_item_ids": (1..32).collect::<Vec<i64>>()}),
        json!({"fridge_only": "maybe"}),
        json!({"provider_preference": "gpt-6-luna"}),
    ];
    for p in payloads {
        let r = app.post(&menu_url(hh), Some(&token), p.clone()).await;
        assert_eq!(r.status, 422, "{p}: {}", r.text());
        assert!(r.json()["detail"].is_array(), "{}", r.text());
        assert_eq!(status(&app, &token, hh).await["used_today"], 0);
    }
    // 잘못된 쿼리 / 본문 없음
    let r = app
        .post(
            &format!("{}?async_mode=maybe", menu_url(hh)),
            Some(&token),
            json!({}),
        )
        .await;
    assert_eq!(r.status, 422);
    assert_eq!(r.json()["detail"][0]["loc"], json!(["query", "async_mode"]));
    let r = app.post_empty(&menu_url(hh), Some(&token)).await;
    assert_eq!(r.status, 422);
}

fn unmakeable_stub(
    _inv: &[fridge_server::ai::agent::InventoryRow],
    _req: &fridge_server::ai::schema::MenuRecommendationRequest,
) -> AgentOutput {
    // Phase 261: 지역 인자가 없다 — 샘플이 지역을 적어 내도 서버는 고정 값으로 덮어쓴다
    let region = "서울";
    // Phase 142: 굴소스가 기본 양념이 되어 기본 양념 밖 재료를 버터로 바꿈
    let mut missing = MissingIngredient::named("버터");
    missing.category = "ETC".into();
    AgentOutput::with_menus(
        region,
        vec![RecommendedMenu {
            available_ingredients: vec![AvailableIngredient {
                required_amount: "1병".into(),
                ..AvailableIngredient::named("생수")
            }],
            missing_ingredients: vec![missing],
            ..RecommendedMenu::new("버터 볶음", "버터가 꼭 필요한 메뉴")
        }],
    )
}

#[tokio::test]
async fn no_fridge_only_menu_found_sync_422_and_async_failed_without_quota() {
    let mut app = TestApp::with_settings(stub_settings).await;
    reconfigure(
        &mut app,
        |_| {},
        |s| {
            Fakes::new(AgentOutput::default(), None)
                .services(s)
                .with_stub_generator(Arc::new(unmakeable_stub))
        },
    );
    let (uid, token, hh) = new_user_household(&app, "폴백유저", "폴백가구").await;
    let water = add_item(&app, hh, uid, "생수", 100, "ETC").await;

    let r = app
        .post(
            &menu_url(hh),
            Some(&token),
            json!({"fridge_only": true, "selected_item_ids": [water]}),
        )
        .await;
    assert_eq!(r.status, 422, "{}", r.text());
    let err = &r.json()["error"];
    assert_eq!(err["code"], "NO_FRIDGE_ONLY_MENU_FOUND");
    assert_eq!(
        err["details"],
        json!({"fridge_only": true, "selected_item_ids": [water], "quota_consumed": false})
    );
    let history = app.get(&menu_url(hh), Some(&token)).await.json();
    assert_eq!(history[0]["status"], "FAILED");
    assert_eq!(history[0]["error_code"], "NO_FRIDGE_ONLY_MENU_FOUND");
    assert_eq!(history[0]["fridge_only"], true);
    assert_eq!(history[0]["selected_item_names"], json!(["생수"]));
    assert_eq!(history[0]["error_message"], err["message"]);
    assert_eq!(status(&app, &token, hh).await["used_today"], 0);

    let r = app
        .post(
            &format!("{}?async_mode=true", menu_url(hh)),
            Some(&token),
            json!({"fridge_only": true}),
        )
        .await;
    assert_eq!(r.status, 201);
    let detail = wait_job(&app, &token, hh, r.json()["id"].as_i64().unwrap()).await;
    assert_eq!(detail["status"], "FAILED");
    assert_eq!(detail["error_code"], "NO_FRIDGE_ONLY_MENU_FOUND");
    assert_eq!(status(&app, &token, hh).await["used_today"], 0);

    reconfigure_plain(&mut app, |_| {});
    let retry = app
        .post(&menu_url(hh), Some(&token), json!({"fridge_only": false}))
        .await;
    assert_eq!(retry.status, 201);
}

fn empty_stub(
    _inv: &[fridge_server::ai::agent::InventoryRow],
    _req: &fridge_server::ai::schema::MenuRecommendationRequest,
) -> AgentOutput {
    // Phase 261: 지역 인자가 없다 — 샘플이 지역을 적어 내도 서버는 고정 값으로 덮어쓴다
    let region = "서울";
    AgentOutput::with_menus(region, vec![])
}

/// Phase 115: 일반 요청의 최종 메뉴가 0개면 냉장고 전용과 같은 규칙 — 동기 422, 비동기 FAILED,
/// 둘 다 `NO_MENU_FOUND`이며 오늘 횟수를 쓰지 않는다.
#[tokio::test]
async fn no_menu_found_sync_422_and_async_failed_without_quota() {
    let mut app = TestApp::with_settings(stub_settings).await;
    reconfigure(
        &mut app,
        |_| {},
        |s| {
            Fakes::new(AgentOutput::default(), None)
                .services(s)
                .with_stub_generator(Arc::new(empty_stub))
        },
    );
    let (uid, token, hh) = new_user_household(&app, "빈결과유저", "빈결과가구").await;
    add_item(&app, hh, uid, "양파", 2, "VEGETABLE").await;

    let r = app.post(&menu_url(hh), Some(&token), json!({})).await;
    assert_eq!(r.status, 422, "{}", r.text());
    let err = &r.json()["error"];
    assert_eq!(err["code"], "NO_MENU_FOUND");
    assert_eq!(
        err["details"],
        json!({"fridge_only": false, "quota_consumed": false})
    );
    let history = app.get(&menu_url(hh), Some(&token)).await.json();
    assert_eq!(history[0]["status"], "FAILED");
    assert_eq!(history[0]["error_code"], "NO_MENU_FOUND");
    assert_eq!(history[0]["error_message"], err["message"]);
    assert_eq!(status(&app, &token, hh).await["used_today"], 0);

    let r = app
        .post(
            &format!("{}?async_mode=true", menu_url(hh)),
            Some(&token),
            json!({}),
        )
        .await;
    assert_eq!(r.status, 201);
    let detail = wait_job(&app, &token, hh, r.json()["id"].as_i64().unwrap()).await;
    assert_eq!(detail["status"], "FAILED");
    assert_eq!(detail["error_code"], "NO_MENU_FOUND");
    assert_eq!(status(&app, &token, hh).await["used_today"], 0);

    reconfigure_plain(&mut app, |_| {});
    let retry = app.post(&menu_url(hh), Some(&token), json!({})).await;
    assert_eq!(retry.status, 201, "{}", retry.text());
}

fn panicking_stub(
    _inv: &[fridge_server::ai::agent::InventoryRow],
    _req: &fridge_server::ai::schema::MenuRecommendationRequest,
) -> AgentOutput {
    panic!("stub pipeline exploded");
}

/// Phase 68: 파이프라인이 패닉해도 작업이 `RUNNING`으로 남지 않고 `FAILED`로 기록되며 오늘 횟수에 잡히지 않는다.
#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn pipeline_panic_marks_job_failed_sync_and_async() {
    let mut app = TestApp::with_settings(stub_settings).await;
    reconfigure(
        &mut app,
        |_| {},
        |s| {
            Fakes::new(AgentOutput::default(), None)
                .services(s)
                .with_stub_generator(Arc::new(panicking_stub))
        },
    );
    let (_, token, hh) = new_user_household(&app, "패닉유저", "패닉가구").await;

    let r = app
        .post(&menu_url(hh), Some(&token), json!({"servings": 2}))
        .await;
    assert_eq!(r.status, 500, "{}", r.text());
    let history = app.get(&menu_url(hh), Some(&token)).await.json();
    assert_eq!(history[0]["status"], "FAILED");
    assert_eq!(history[0]["error_code"], "AI_RECOMMENDATION_FAILED");

    let r = app
        .post(
            &format!("{}?async_mode=true", menu_url(hh)),
            Some(&token),
            json!({"servings": 2}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    let detail = wait_job(&app, &token, hh, r.json()["id"].as_i64().unwrap()).await;
    assert_eq!(detail["status"], "FAILED");
    assert_eq!(detail["error_code"], "AI_RECOMMENDATION_FAILED");
    assert_eq!(status(&app, &token, hh).await["used_today"], 0);
}

#[tokio::test]
async fn async_mode_running_record_exposes_selected_context() {
    let app = TestApp::with_settings(stub_settings).await;
    let (uid, token, hh) = new_user_household(&app, "비동기유저", "비동기가구").await;
    let egg = add_item(&app, hh, uid, "계란", 4, "DAIRY").await;
    let r = app
        .post(
            &format!("{}?async_mode=true", menu_url(hh)),
            Some(&token),
            json!({"selected_item_ids": [egg], "fridge_only": true}),
        )
        .await;
    assert_eq!(r.status, 201);
    let initial = r.json();
    assert_eq!(initial["status"], "RUNNING");
    assert_eq!(initial["progress_stage"], "냉장고 재료 분석 중...");
    assert_eq!(initial["fridge_only"], true);
    assert_eq!(initial["selected_item_names"], json!(["계란"]));
    assert_eq!(initial["menus"], json!([]));
    let final_ = wait_job(&app, &token, hh, initial["id"].as_i64().unwrap()).await;
    assert_eq!(final_["status"], "SUCCEEDED");
    assert_eq!(final_["menus"][0]["used_selected_items"], json!(["계란"]));
    // RUNNING 상태도 일일 한도를 차감한다
    assert_eq!(status(&app, &token, hh).await["used_today"], 1);
}

#[tokio::test]
async fn legacy_result_json_is_backward_compatible() {
    let app = TestApp::with_settings(stub_settings).await;
    let (_, token, hh) = new_user_household(&app, "레거시", "레거시가구").await;
    let id = app
        .post(&menu_url(hh), Some(&token), json!({"servings": 2}))
        .await
        .json()["id"]
        .as_i64()
        .unwrap();
    let legacy = json!({
        "resolved_region": "서울",
        "menus": [{
            "title": "옛날 메뉴",
            "summary": "Phase 22 이전 형식",
            "recipe_url": "https://www.10000recipe.com/recipe/1",
            "available_ingredients": [],
            "missing_ingredients": []
        }]
    });
    exec(
        &app,
        "UPDATE menu_recommendations SET result_json = $1 WHERE id = $2",
        params![legacy.to_string(), id],
    )
    .await;
    let r = app
        .get(&format!("{}/{id}", menu_url(hh)), Some(&token))
        .await;
    assert_eq!(r.status, 200);
    let body = r.json();
    assert_eq!(body["fridge_only"], false);
    assert_eq!(body["selected_item_ids"], json!([]));
    assert_eq!(body["fallback_notice"], Value::Null);
    let menu = &body["menus"][0];
    assert_eq!(menu["youtube_url"], Value::Null);
    assert_eq!(menu["youtube_video_id"], Value::Null);
    assert_eq!(menu["used_selected_items"], json!([]));
    assert_eq!(menu["pantry_seasonings"], json!([]));
}

// ===========================================================================
// test_phase24_menu_api.py
// ===========================================================================

const QUOTA_KEYS: &[&str] = &[
    "bucket",
    "label",
    "model_name",
    "configured",
    "token_limit",
    "tokens_used",
    "tokens_remaining",
    "token_usage_percent",
    "request_limit",
    "requests_used",
    "requests_remaining",
    "search_limit",
    "searches_used",
    "searches_remaining",
    "status",
    "resets_at",
];
const SUMMARY_KEYS: &[&str] = &[
    "total_tokens",
    "input_tokens",
    "output_tokens",
    "search_calls",
    "models_used",
    "breakdown",
];
const BREAKDOWN_KEYS: &[&str] = &[
    "provider",
    "model_name",
    "task_role",
    "request_count",
    "input_tokens",
    "output_tokens",
    "total_tokens",
    "search_calls",
];

fn base(s: &mut Settings) {
    s.rate_limit_enabled = false;
    s.ai_menu_daily_limit_per_household = 1;
    s.ai_strict_free_tier_guard = true;
    s.ai_routing_strategy = "auto".into();
    s.openai_fallback_models = "gpt-4.1-mini,gpt-4o-mini".into();
}

fn live_keys(s: &mut Settings) {
    base(s);
    s.ai_menu_mode = "live".into();
    s.ai_menu_pipeline = "fast".into();
    s.openai_api_key = "sk-test".into();
    s.gemini_api_key = "gm-test".into();
}

fn phase24_menu_output() -> AgentOutput {
    AgentOutput::with_menus(
        "대한민국",
        vec![RecommendedMenu {
            recipe_url: Some("https://www.10000recipe.com/recipe/2".into()),
            available_ingredients: vec![AvailableIngredient::named("두부")],
            ..RecommendedMenu::new("두부조림", "간단 반찬")
        }],
    )
}

/// `_install_fake_llms`
fn install_fake_llms(app: &mut TestApp, openai_error: Option<LlmError>) -> Arc<Fakes> {
    let mut fakes = Fakes::new(phase24_menu_output(), Some((13100, 3350, 16450)));
    let mut gemini = fridge_server_fake_gemini();
    gemini.output = std::sync::Mutex::new(phase24_menu_output());
    fakes.gemini = Arc::new(gemini);
    if let Some(e) = openai_error {
        let mut o = FakeOpenAi::new(phase24_menu_output(), Some((13100, 3350, 16450)));
        o.error = Some(e);
        fakes.openai = Arc::new(o);
    }
    let fakes = Arc::new(fakes);
    let f2 = fakes.clone();
    reconfigure(app, |_| {}, move |s| f2.services(s));
    fakes
}

fn fridge_server_fake_gemini() -> FakeGemini {
    let mut g = FakeGemini::new(AgentOutput::default());
    g.search_text = "검색 결과".into();
    g.usage = (1910, 605, 2515);
    g.grounding_urls = vec![];
    *g.synthesis_error.get_mut().unwrap() =
        Some(LlmError::gemini("Gemini HTTP 429", Some(429), true));
    g
}

#[tokio::test]
async fn status_extended_fields_unconfigured() {
    let app = TestApp::with_settings(|s| {
        base(s);
        s.ai_menu_mode = "stub".into();
        s.openai_api_key = String::new();
    })
    .await;
    let (_, token, hh) = new_user_household(&app, "상태", "상태집").await;
    let body = status(&app, &token, hh).await;
    let order: Vec<&str> = body
        .as_object()
        .unwrap()
        .keys()
        .map(String::as_str)
        .collect();
    assert_eq!(
        order,
        vec![
            "ai_menu_mode",
            "pipeline_mode",
            "openai_model",
            "fallback_models",
            "api_key_configured",
            "daiso_mcp_enabled",
            "daily_limit",
            "used_today",
            "remaining_today",
            "resets_at",
            "today_recommendation_id",
            "routing_strategy",
            "strict_free_tier_guard",
            "active_providers",
            "quotas"
        ]
    );
    assert_eq!(body["ai_menu_mode"], "stub");
    assert_eq!(body["pipeline_mode"], "fast");
    assert_eq!(body["api_key_configured"], false);
    assert_eq!(body["openai_model"], "gpt-5.6-luna");
    assert_eq!(body["fallback_models"], json!([]));
    assert_eq!(body["routing_strategy"], "auto");
    assert_eq!(body["strict_free_tier_guard"], true);
    assert_eq!(body["active_providers"], json!([]));
    let buckets: Vec<&str> = body["quotas"]
        .as_array()
        .unwrap()
        .iter()
        .map(|q| q["bucket"].as_str().unwrap())
        .collect();
    assert_eq!(
        buckets,
        vec!["openai_bulk", "openai_premium", "gemini_free"]
    );
    for q in body["quotas"].as_array().unwrap() {
        assert_eq!(keys(q), set(QUOTA_KEYS));
        assert_eq!(q["status"], "UNCONFIGURED");
    }
    let s = body.to_string();
    assert!(!s.contains("sk-") && !s.contains("api_key\""));
}

#[tokio::test]
async fn status_aggregates_server_wide_usage() {
    let app = TestApp::with_settings(live_keys).await;
    let (_, token, hh) = new_user_household(&app, "집계", "집계집").await;
    let (_, _, other) = new_user_household(&app, "남", "남의집").await;
    seed_usage(
        &app,
        "openai_bulk",
        100_000,
        Some(hh),
        "gpt-5.6-luna",
        "SYNTHESIS",
        0,
        None,
    )
    .await;
    seed_usage(
        &app,
        "openai_bulk",
        84_320,
        Some(other),
        "gpt-5.6-luna",
        "SYNTHESIS",
        0,
        None,
    )
    .await;
    seed_usage(
        &app,
        "openai_premium",
        205_000,
        None,
        "gpt-6-luna",
        "SYNTHESIS",
        0,
        None,
    )
    .await;
    seed_usage(
        &app,
        "gemini_free",
        30_120,
        None,
        "gemini-3.8-flash",
        "RECIPE_RESEARCH",
        4,
        None,
    )
    .await;
    seed_usage(
        &app,
        "openai_bulk",
        999_999,
        None,
        "gpt-5.6-luna",
        "SYNTHESIS",
        0,
        Some(utc_now() - Duration::days(2)),
    )
    .await;

    let body = status(&app, &token, hh).await;
    let (bulk, premium, gemini) = (&body["quotas"][0], &body["quotas"][1], &body["quotas"][2]);
    assert_eq!(bulk["tokens_used"], 184_320);
    assert_eq!(bulk["tokens_remaining"], 1_815_680);
    assert_eq!(bulk["token_usage_percent"], 9.2);
    assert_eq!(bulk["requests_used"], 2);
    assert_eq!(bulk["request_limit"], Value::Null);
    assert_eq!(bulk["status"], "AVAILABLE");
    assert_eq!(premium["status"], "LOW");
    assert_eq!(premium["token_usage_percent"], 82.0);
    assert_eq!(gemini["requests_used"], 1);
    assert_eq!(gemini["requests_remaining"], 19);
    assert_eq!(gemini["searches_used"], 4);
    assert_eq!(gemini["searches_remaining"], 16);
    assert_eq!(
        body["active_providers"],
        json!(["openai_bulk", "openai_premium", "gemini_free"])
    );
    let r = bulk["resets_at"].as_str().unwrap();
    assert!(r.ends_with('Z') || r.contains("+00:00"));
}

#[tokio::test]
async fn pre_check_429_before_reservation_without_quota() {
    let mut app = TestApp::with_settings(live_keys).await;
    let fakes = install_fake_llms(&mut app, None);
    let (_, token, hh) = new_user_household(&app, "소진", "소진집").await;
    seed_tokens(&app, "openai_bulk", 1_900_000).await;
    for _ in 0..18 {
        seed_usage(
            &app,
            "gemini_free",
            10,
            None,
            "gemini-3.8-flash",
            "SYNTHESIS",
            0,
            None,
        )
        .await;
    }
    let r = app
        .post(&menu_url(hh), Some(&token), json!({"servings": 2}))
        .await;
    assert_eq!(r.status, 429, "{}", r.text());
    let err = &r.json()["error"];
    assert_eq!(err["code"], "AI_FREE_QUOTA_EXHAUSTED");
    assert_eq!(
        keys(&err["details"]),
        set(&[
            "exhausted_buckets",
            "strict_free_tier_guard",
            "provider_preference",
            "resets_at",
            "quota_consumed"
        ])
    );
    assert_eq!(
        err["details"]["exhausted_buckets"],
        json!(["openai_bulk", "gemini_free"])
    );
    assert_eq!(err["details"]["quota_consumed"], false);
    assert!(fakes.openai.calls().is_empty());
    assert!(fakes.gemini.calls().is_empty());
    assert_eq!(app.get(&menu_url(hh), Some(&token)).await.json(), json!([]));
    let st = status(&app, &token, hh).await;
    assert_eq!(st["used_today"], 0);
    assert_eq!(st["remaining_today"], 1);
}

#[tokio::test]
async fn check_order_daily_limit_before_free_quota() {
    let mut app = TestApp::with_settings(|s| {
        base(s);
        s.ai_menu_mode = "stub".into();
    })
    .await;
    let (_, token, hh) = new_user_household(&app, "순서", "순서집").await;
    assert_eq!(
        app.post(&menu_url(hh), Some(&token), json!({}))
            .await
            .status,
        201
    );
    reconfigure_plain(&mut app, |s| {
        s.ai_menu_mode = "live".into();
        s.openai_api_key = "sk-test".into();
    });
    seed_tokens(&app, "openai_bulk", 1_900_000).await;
    let r = app.post(&menu_url(hh), Some(&token), json!({})).await;
    assert_eq!(r.status, 429);
    assert_eq!(r.error_code(), "AI_DAILY_LIMIT_REACHED");
    let bad = app
        .post(
            &menu_url(hh),
            Some(&token),
            json!({"selected_item_ids": [999_999]}),
        )
        .await;
    assert_eq!(bad.status, 400);
}

#[tokio::test]
async fn mid_run_exhaustion_marks_failed_without_quota_and_keeps_usage_rows() {
    let mut app = TestApp::with_settings(live_keys).await;
    install_fake_llms(
        &mut app,
        Some(LlmError::new(
            "RuntimeError",
            "RateLimitError: Error code: 429 - insufficient_quota",
        )),
    );
    let (_, token, hh) = new_user_household(&app, "중간소진", "중간집").await;
    let r = app.post(&menu_url(hh), Some(&token), json!({})).await;
    assert_eq!(r.status, 429, "{}", r.text());
    assert_eq!(r.error_code(), "AI_FREE_QUOTA_EXHAUSTED");
    let history = app.get(&menu_url(hh), Some(&token)).await.json();
    assert_eq!(history[0]["status"], "FAILED");
    assert_eq!(history[0]["error_code"], "AI_FREE_QUOTA_EXHAUSTED");
    assert!(
        history[0]["usage_summary"]["total_tokens"]
            .as_i64()
            .unwrap()
            > 0
    );
    // Phase 263: 가격 검색이 없어 사용량 행이 하나 줄었다(레시피 검색 + 실패한 합성 호출)
    assert!(count(&app, "SELECT COUNT(*) FROM ai_usage_logs").await >= 2);
    assert_eq!(status(&app, &token, hh).await["used_today"], 0);

    let r = app
        .post(
            &format!("{}?async_mode=true", menu_url(hh)),
            Some(&token),
            json!({}),
        )
        .await;
    assert_eq!(r.status, 201);
    let detail = wait_job(&app, &token, hh, r.json()["id"].as_i64().unwrap()).await;
    assert_eq!(detail["status"], "FAILED");
    assert_eq!(detail["error_code"], "AI_FREE_QUOTA_EXHAUSTED");
}

#[tokio::test]
async fn live_run_records_usage_and_exposes_usage_summary_and_usage_endpoint() {
    let mut app = TestApp::with_settings(live_keys).await;
    install_fake_llms(&mut app, None);
    let (_, token, hh) = new_user_household(&app, "엄마", "라이브집").await;
    let (_, outsider, other_hh) = new_user_household(&app, "외부", "외부집").await;

    let r = app
        .post(
            &menu_url(hh),
            Some(&token),
            json!({"servings": 2, "provider_preference": "openai_bulk"}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    let body = r.json();
    assert_eq!(body["model_name"], "gpt-5.6-luna");
    let summary = &body["usage_summary"];
    assert_eq!(keys(summary), set(SUMMARY_KEYS));
    assert_eq!(
        summary["models_used"],
        json!(["gemini-3.8-flash", "gpt-5.6-luna"])
    );
    // Phase 263: 검색은 레시피 검색 한 번(가격 검색 없음)
    assert_eq!(summary["search_calls"], 1);
    assert_eq!(summary["total_tokens"], 2515 + 16450);
    assert_eq!(
        summary["input_tokens"].as_i64().unwrap() + summary["output_tokens"].as_i64().unwrap(),
        summary["total_tokens"].as_i64().unwrap()
    );
    let roles: Vec<(String, String, i64)> = summary["breakdown"]
        .as_array()
        .unwrap()
        .iter()
        .map(|b| {
            (
                b["provider"].as_str().unwrap().to_string(),
                b["task_role"].as_str().unwrap().to_string(),
                b["request_count"].as_i64().unwrap(),
            )
        })
        .collect();
    assert_eq!(
        roles,
        vec![
            // Phase 263: 가격 검색이 없다
            ("gemini_free".to_string(), "RECIPE_RESEARCH".to_string(), 1),
            ("openai_bulk".to_string(), "SYNTHESIS".to_string(), 1),
        ]
    );
    for e in summary["breakdown"].as_array().unwrap() {
        assert_eq!(keys(e), set(BREAKDOWN_KEYS));
    }
    let id = body["id"].as_i64().unwrap();
    let detail = app
        .get(&format!("{}/{id}", menu_url(hh)), Some(&token))
        .await
        .json();
    assert_eq!(&detail["usage_summary"], summary);

    let usage = app
        .get(&format!("{}/usage", menu_url(hh)), Some(&token))
        .await;
    assert_eq!(usage.status, 200);
    let u = usage.json();
    let order: Vec<&str> = u.as_object().unwrap().keys().map(String::as_str).collect();
    assert_eq!(
        order,
        vec![
            "routing_strategy",
            "strict_free_tier_guard",
            "quota_reset_timezone",
            "resets_at",
            "quotas",
            "recent_runs"
        ]
    );
    assert_eq!(u["quota_reset_timezone"], "UTC");
    assert_eq!(u["quotas"][0]["tokens_used"], 16450);
    assert_eq!(u["quotas"][2]["searches_used"], 1);
    let earliest = u["quotas"]
        .as_array()
        .unwrap()
        .iter()
        .map(|q| q["resets_at"].as_str().unwrap().to_string())
        .min()
        .unwrap();
    assert_eq!(u["resets_at"], earliest);
    let run = &u["recent_runs"][0];
    let order: Vec<&str> = run
        .as_object()
        .unwrap()
        .keys()
        .map(String::as_str)
        .collect();
    assert_eq!(
        order,
        vec![
            "recommendation_id",
            "status",
            "provider_preference",
            "requested_by_nickname",
            "created_at",
            "usage_summary"
        ]
    );
    assert_eq!(run["recommendation_id"], id);
    assert_eq!(run["provider_preference"], "openai_bulk");
    assert_eq!(run["requested_by_nickname"], "엄마");
    assert_eq!(run["usage_summary"]["breakdown"], summary["breakdown"]);

    let other = app
        .get(&format!("{}/usage", menu_url(other_hh)), Some(&outsider))
        .await
        .json();
    assert_eq!(other["recent_runs"], json!([]));
    assert_eq!(other["quotas"][0]["tokens_used"], 16450);
    let forbidden = app
        .get(&format!("{}/usage", menu_url(hh)), Some(&outsider))
        .await;
    assert_eq!(forbidden.status, 403);

    // ai_usage_logs 에 가구/추천 ID 가 기록된다
    let n = count(
        &app,
        &format!("SELECT COUNT(*) FROM ai_usage_logs WHERE household_id = {hh} AND recommendation_id = {id}"),
    )
    .await;
    // Phase 263: 레시피 검색 + 합성 = 2건(가격 검색 없음)
    assert_eq!(n, 2);
}

#[tokio::test]
async fn usage_endpoint_limit_validation_and_default_preference() {
    let app = TestApp::with_settings(|s| {
        base(s);
        s.ai_menu_mode = "stub".into();
        s.ai_menu_daily_limit_per_household = 5;
    })
    .await;
    let (_, token, hh) = new_user_household(&app, "리밋", "리밋집").await;
    for payload in [json!({}), json!({"provider_preference": "gemini_free"})] {
        assert_eq!(
            app.post(&menu_url(hh), Some(&token), payload).await.status,
            201
        );
    }
    let bad = app
        .post(
            &menu_url(hh),
            Some(&token),
            json!({"provider_preference": "gpt-6-luna"}),
        )
        .await;
    assert_eq!(bad.status, 422);

    let url = format!("{}/usage", menu_url(hh));
    for q in ["limit=0", "limit=51", "limit=abc"] {
        let r = app.get(&format!("{url}?{q}"), Some(&token)).await;
        assert_eq!(r.status, 422, "{q}");
        assert_eq!(r.json()["detail"][0]["loc"], json!(["query", "limit"]));
    }
    let runs = app
        .get(&format!("{url}?limit=1"), Some(&token))
        .await
        .json()["recent_runs"]
        .clone();
    assert_eq!(runs.as_array().unwrap().len(), 1);
    let runs = app.get(&url, Some(&token)).await.json()["recent_runs"].clone();
    let prefs: Vec<&str> = runs
        .as_array()
        .unwrap()
        .iter()
        .map(|r| r["provider_preference"].as_str().unwrap())
        .collect();
    assert_eq!(prefs, vec!["gemini_free", "auto"]);
    assert_eq!(
        runs[0]["usage_summary"],
        json!({"total_tokens": 0, "input_tokens": 0, "output_tokens": 0, "search_calls": 0, "models_used": [], "breakdown": []})
    );
    // 목록 limit 검증도 동일
    assert_eq!(
        app.get(&format!("{}?limit=0", menu_url(hh)), Some(&token))
            .await
            .status,
        422
    );
    let one = app
        .get(&format!("{}?limit=1", menu_url(hh)), Some(&token))
        .await
        .json();
    assert_eq!(one.as_array().unwrap().len(), 1);
}

#[tokio::test]
async fn legacy_request_context_without_preference_reports_auto() {
    let app = TestApp::with_settings(|s| {
        base(s);
        s.ai_menu_mode = "stub".into();
    })
    .await;
    let (_, token, hh) = new_user_household(&app, "레거시", "레거시집").await;
    let id = app
        .post(&menu_url(hh), Some(&token), json!({}))
        .await
        .json()["id"]
        .as_i64()
        .unwrap();
    exec(
        &app,
        "UPDATE menu_recommendations SET request_context_json = $1 WHERE id = $2",
        params!["{\"servings\": 2}", id],
    )
    .await;
    let runs = app
        .get(&format!("{}/usage", menu_url(hh)), Some(&token))
        .await
        .json()["recent_runs"]
        .clone();
    assert_eq!(runs[0]["provider_preference"], "auto");
}

#[tokio::test]
async fn usage_log_retention_cleanup() {
    let app = TestApp::with_settings(|s| s.ai_usage_log_retention_days = 90).await;
    seed_usage(
        &app,
        "openai_bulk",
        1,
        None,
        "gpt-5.6-luna",
        "SYNTHESIS",
        0,
        Some(utc_now() - Duration::days(91)),
    )
    .await;
    seed_tokens(&app, "openai_bulk", 1).await;
    let removed =
        fridge_server::ai::cleanup_expired_ai_usage_logs(&app.state.db, &app.state.settings)
            .await
            .unwrap();
    assert_eq!(removed, 1);
    assert_eq!(count(&app, "SELECT COUNT(*) FROM ai_usage_logs").await, 1);
}

// ===========================================================================
// Phase 56: 작업 전체 제한 시간·덮어쓰기 방지·주기 정리
// ===========================================================================

#[tokio::test]
async fn job_deadline_marks_failed_ai_timeout_and_settles_reservations() {
    let mut app = TestApp::with_settings(|s| {
        live_keys(s);
        s.ai_menu_job_deadline_seconds = 1;
    })
    .await;
    let fakes = install_fake_llms(&mut app, None);
    *fakes.openai.delay.lock().unwrap() = Some(std::time::Duration::from_secs(3));
    let (_, token, hh) = new_user_household(&app, "느림", "느린집").await;

    let r = app.post(&menu_url(hh), Some(&token), json!({})).await;
    assert_eq!(r.status, 504, "{}", r.text());
    assert_eq!(r.error_code(), "AI_TIMEOUT");
    let history = app.get(&menu_url(hh), Some(&token)).await.json();
    assert_eq!(history[0]["status"], "FAILED");
    assert_eq!(history[0]["error_code"], "AI_TIMEOUT");
    assert_eq!(history[0]["progress_stage"], "실패");
    // FAILED 는 일일 한도에서 빼고, 진행 중이던 호출의 예약은 추정치로 기록 후 해제
    assert_eq!(status(&app, &token, hh).await["used_today"], 0);
    assert!(app.state.ai.reservations.is_empty().await);
    assert_eq!(
        count(
            &app,
            "SELECT COUNT(*) FROM ai_usage_logs WHERE task_role = 'TIMEOUT_ESTIMATE'"
        )
        .await,
        1
    );

    // 느린 호출이 끝났을 시점에도 결과가 기록되지 않는다
    tokio::time::sleep(std::time::Duration::from_millis(2500)).await;
    let history = app.get(&menu_url(hh), Some(&token)).await.json();
    assert_eq!(history[0]["status"], "FAILED");
    assert_eq!(history[0]["menus"], json!([]));
    assert_eq!(
        count(
            &app,
            "SELECT COUNT(*) FROM activity_logs WHERE entity_type = 'MENU_RECOMMENDATION'"
        )
        .await,
        0
    );
}

#[tokio::test]
async fn late_success_does_not_overwrite_reaped_job() {
    let mut app = TestApp::with_settings(live_keys).await;
    let fakes = install_fake_llms(&mut app, None);
    let gate = Arc::new(tokio::sync::Semaphore::new(0));
    *fakes.openai.gate.lock().unwrap() = Some(gate.clone());
    let (_, token, hh) = new_user_household(&app, "늦은성공", "늦은집").await;

    let url = menu_url(hh);
    let request = app.post(&url, Some(&token), json!({}));
    let reap = async {
        for _ in 0..500 {
            if !fakes.openai.calls().is_empty() {
                break;
            }
            tokio::time::sleep(std::time::Duration::from_millis(10)).await;
        }
        assert!(
            !fakes.openai.calls().is_empty(),
            "LLM 호출 대기 중이어야 함"
        );
        // 작업이 오래된 것처럼 만들고 실제 정리 경로(상태 조회)로 FAILED 처리
        exec(
            &app,
            "UPDATE menu_recommendations SET created_at = $1 WHERE household_id = $2",
            params![utc_now() - Duration::minutes(6), hh],
        )
        .await;
        assert_eq!(status(&app, &token, hh).await["used_today"], 0);
        gate.add_permits(100);
    };
    let (r, ()) = tokio::join!(request, reap);
    assert_eq!(r.status, 504, "{}", r.text());
    assert_eq!(r.error_code(), "AI_JOB_STALE");

    let history = app.get(&menu_url(hh), Some(&token)).await.json();
    assert_eq!(history[0]["status"], "FAILED");
    assert_eq!(history[0]["error_code"], "AI_JOB_STALE");
    assert_eq!(history[0]["menus"], json!([]));
    assert_eq!(
        count(
            &app,
            "SELECT COUNT(*) FROM activity_logs WHERE entity_type = 'MENU_RECOMMENDATION'"
        )
        .await,
        0
    );
    assert_eq!(status(&app, &token, hh).await["used_today"], 0);
}

#[tokio::test]
async fn periodic_cleanup_reaps_stale_running_jobs_for_all_households() {
    let app = TestApp::with_settings(stub_settings).await;
    let (uid1, _, hh1) = new_user_household(&app, "정리1", "정리집1").await;
    let (uid2, _, hh2) = new_user_household(&app, "정리2", "정리집2").await;
    for (hh, uid, minutes) in [(hh1, uid1, 6), (hh2, uid2, 30), (hh1, uid1, 1)] {
        exec(
            &app,
            "INSERT INTO menu_recommendations (household_id, requested_by, request_context_json, result_json, model_name, \
             created_at, status, progress_stage) VALUES ($1, $2, '{}', '{}', 'gpt-5.6-luna', $3, 'RUNNING', '분석 중')",
            params![hh, uid, utc_now() - Duration::minutes(minutes)],
        )
        .await;
    }
    fridge_server::jobs::run_cleanup_once(&app.state).await;
    assert_eq!(
        count(
            &app,
            "SELECT COUNT(*) FROM menu_recommendations WHERE status = 'FAILED' AND error_code = 'AI_JOB_STALE'"
        )
        .await,
        2
    );
    assert_eq!(
        count(
            &app,
            "SELECT COUNT(*) FROM menu_recommendations WHERE status = 'RUNNING'"
        )
        .await,
        1
    );
}

async fn shopping_activity_count(app: &TestApp, hh: i64) -> i64 {
    let mut tx = app.state.db.begin().await.unwrap();
    let n: i64 = tx
        .fetch_one(
            "SELECT COUNT(*) AS n FROM activity_logs WHERE household_id = $1 AND entity_type = 'SHOPPING_ITEM'",
            params![hh],
        )
        .await
        .unwrap()
        .get("n")
        .unwrap();
    tx.commit().await.unwrap();
    n
}

/// Phase 85: 서버 시작 때 남은 `RUNNING` 은 나이와 상관없이 모두 `FAILED`(`AI_JOB_STALE`),
/// 앱이 확인하는 단건 조회도 오래된 작업을 정리한다.
#[tokio::test]
async fn interrupted_jobs_failed_on_startup_and_detail_reaps_stale() {
    let app = TestApp::with_settings(stub_settings).await;
    let (uid, token, hh) = new_user_household(&app, "재시작", "재시작집").await;
    let insert = "INSERT INTO menu_recommendations (household_id, requested_by, request_context_json, result_json, model_name, \
         created_at, status, progress_stage) VALUES ($1, $2, '{}', '{}', 'gpt-5.6-luna', $3, $4, '분석 중')";
    for minutes in [1, 30] {
        exec(
            &app,
            insert,
            params![hh, uid, utc_now() - Duration::minutes(minutes), "RUNNING"],
        )
        .await;
    }
    exec(
        &app,
        insert,
        params![hh, uid, utc_now() - Duration::minutes(2), "SUCCEEDED"],
    )
    .await;
    let n = fridge_server::routes::menu_recommendations::fail_interrupted_jobs_on_startup(
        &app.state.db,
    )
    .await
    .unwrap();
    assert_eq!(n, 2);
    assert_eq!(
        count(
            &app,
            "SELECT COUNT(*) FROM menu_recommendations WHERE status = 'FAILED' AND error_code = 'AI_JOB_STALE' AND progress_stage = '중단'"
        )
        .await,
        2
    );
    assert_eq!(
        count(
            &app,
            "SELECT COUNT(*) FROM menu_recommendations WHERE status = 'SUCCEEDED'"
        )
        .await,
        1
    );

    exec(
        &app,
        insert,
        params![hh, uid, utc_now() - Duration::minutes(6), "RUNNING"],
    )
    .await;
    let id = count(
        &app,
        "SELECT MAX(id) FROM menu_recommendations WHERE status = 'RUNNING'",
    )
    .await;
    let detail = app
        .get(&format!("{}/{id}", menu_url(hh)), Some(&token))
        .await
        .json();
    assert_eq!(detail["status"], "FAILED");
    assert_eq!(detail["error_code"], "AI_JOB_STALE");
}

/// Phase 85: 실패 작업에 저장되는 메시지에는 AI 제공자 오류 원문(hint)을 붙이지 않는다.
#[tokio::test]
async fn failed_job_message_omits_provider_error_text() {
    let mut app = TestApp::with_settings(live_keys).await;
    install_fake_llms(
        &mut app,
        Some(LlmError::new(
            "BadRequestError",
            "Error code: 400 - Invalid schema for response_format secret-detail-xyz",
        )),
    );
    let (_, token, hh) = new_user_household(&app, "원문", "원문집").await;
    let r = app
        .post(
            &format!("{}?async_mode=true", menu_url(hh)),
            Some(&token),
            json!({"provider_preference": "openai_bulk"}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    let detail = wait_job(&app, &token, hh, r.json()["id"].as_i64().unwrap()).await;
    assert_eq!(detail["status"], "FAILED", "{detail}");
    let msg = detail["error_message"].as_str().unwrap_or_default();
    assert!(!msg.contains("secret-detail-xyz"), "{msg}");
}

/// Phase 119: 동기 요청의 AI 실패 응답에도 공급자 오류 원문(`hint`)·예외 타입·모델 이름을 싣지 않는다.
#[tokio::test]
async fn sync_failure_response_omits_provider_error_text() {
    let mut app = TestApp::with_settings(live_keys).await;
    install_fake_llms(
        &mut app,
        Some(LlmError::new(
            "OpenAIAuthenticationError",
            "Error code: 401 - Incorrect API key provided: sk-proj-****abcd secret-detail-xyz",
        )),
    );
    let (_, token, hh) = new_user_household(&app, "동기원문", "동기원문집").await;
    let r = app
        .post(
            &menu_url(hh),
            Some(&token),
            json!({"provider_preference": "openai_bulk"}),
        )
        .await;
    assert_eq!(r.status, 502, "{}", r.text());
    let err = &r.json()["error"];
    assert_eq!(err["code"], "AI_AUTH_ERROR");
    let details = err["details"].as_object().unwrap();
    for key in ["hint", "error_type", "model"] {
        assert!(!details.contains_key(key), "{key}: {details:?}");
    }
    assert!(details.contains_key("stage"), "{details:?}");
    let text = r.text();
    assert!(!text.contains("secret-detail-xyz"), "{text}");
    assert!(!text.contains("abcd"), "{text}");
    let history = app.get(&menu_url(hh), Some(&token)).await.json();
    assert_eq!(history[0]["status"], "FAILED");
    assert_eq!(history[0]["error_code"], "AI_AUTH_ERROR");
}
