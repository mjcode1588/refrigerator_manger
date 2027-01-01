//! Phase 145: AI 추천 알고리즘 2 — 최근 메뉴 반복 회피, 서버가 만든 추천 이유(`reason_line`),
//! 가구 못 먹는 재료 저장·강제 제외, `요리했어요` 기록.

mod ai_support;
mod common;

use std::sync::Arc;

use axum::http::Method;
use chrono::Duration;
use serde_json::{Value, json};

use ai_support::*;
use common::TestApp;
use fridge_server::ai::agent::InventoryRow;
use fridge_server::ai::schema::{
    AgentOutput, AvailableIngredient, MenuRecommendationRequest, MissingIngredient, RecommendedMenu,
};
use fridge_server::config::Settings;
use fridge_server::db::DbKind;
use fridge_server::params;
use fridge_server::services::retention::cleanup_old_menu_cooked_events;
use fridge_server::time::{today_kst, utc_now};

fn stub_settings(s: &mut Settings) {
    s.ai_menu_mode = "stub".into();
    s.ai_menu_daily_limit_per_household = 10;
    s.rate_limit_enabled = false;
}

fn prefs_url(hh: i64) -> String {
    format!("/api/v1/households/{hh}/menu-preferences")
}

fn cooked_url(hh: i64, rid: i64, index: i64) -> String {
    format!("/api/v1/households/{hh}/menu-recommendations/{rid}/menus/{index}/cooked")
}

fn titles(body: &Value) -> Vec<String> {
    body["menus"]
        .as_array()
        .unwrap()
        .iter()
        .map(|m| m["title"].as_str().unwrap().to_string())
        .collect()
}

fn menu(title: &str, owned: &[&str], missing: &[&str]) -> RecommendedMenu {
    RecommendedMenu {
        available_ingredients: owned
            .iter()
            .map(|n| AvailableIngredient::named(n))
            .collect(),
        missing_ingredients: missing
            .iter()
            .map(|n| MissingIngredient::named(n))
            .collect(),
        cook_minutes: Some(30),
        ..RecommendedMenu::new(title, "요약")
    }
}

/// 새우볶음밥(새우) · 김치찌개(김치, 부족: 대파) · 계란국(계란)
fn three_menu_stub(_inv: &[InventoryRow], _req: &MenuRecommendationRequest) -> AgentOutput {
    // Phase 261: 지역 인자가 없다 — 샘플이 지역을 적어 내도 서버는 고정 값으로 덮어쓴다
    let region = "서울";
    AgentOutput::with_menus(
        region,
        vec![
            menu("새우볶음밥", &["새우"], &[]),
            menu("돼지고기 김치찌개", &["김치"], &["대파"]),
            menu("계란국", &["계란"], &[]),
        ],
    )
}

// Phase 261: 지역 이름·단골 마트 인자가 없다
type StubFn = fn(&[InventoryRow], &MenuRecommendationRequest) -> AgentOutput;

async fn stub_app(generator: StubFn) -> TestApp {
    let mut app = TestApp::with_settings(stub_settings).await;
    let generator: Arc<fridge_server::ai::agent::StubGenerator> = Arc::new(generator);
    reconfigure(
        &mut app,
        |_| {},
        move |s| {
            Fakes::new(AgentOutput::default(), None)
                .services(s)
                .with_stub_generator(generator)
        },
    );
    app
}

async fn recommend(app: &TestApp, token: &str, hh: i64, body: Value) -> Value {
    let r = app.post(&menu_url(hh), Some(token), body).await;
    assert_eq!(r.status, 201, "{}", r.text());
    r.json()
}

// ---------------------------------------------------------------------------
// 못 먹는 재료 설정 API
// ---------------------------------------------------------------------------

#[tokio::test]
async fn menu_preferences_get_put_validation_and_membership() {
    let app = TestApp::new().await;
    let (owner, owner_token) = app.seed_user("민수", None).await;
    let hh = app.seed_household(owner, "우리집").await;
    let (member, member_token) = app.seed_user("지민", None).await;
    app.seed_member(hh, member).await;
    let (_other, other_token) = app.seed_user("남", None).await;

    // 행이 없으면 빈 목록
    let r = app.get(&prefs_url(hh), Some(&member_token)).await;
    assert_eq!(r.status, 200, "{}", r.text());
    assert_eq!(
        r.json(),
        json!({"avoid_ingredients": [], "updated_at": null})
    );

    // 정리: 앞뒤 공백·빈 값·대소문자 무시 중복
    let r = app
        .put(
            &prefs_url(hh),
            Some(&member_token),
            json!({"avoid_ingredients": [" 새우 ", "", "Peanut", "peanut", "오이", "새우"]}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let body = r.json();
    assert_eq!(body["avoid_ingredients"], json!(["새우", "Peanut", "오이"]));
    assert!(body["updated_at"].is_string());

    // 다른 구성원(방장)도 읽고 바꿀 수 있음, 덮어쓰기
    let r = app.get(&prefs_url(hh), Some(&owner_token)).await;
    assert_eq!(
        r.json()["avoid_ingredients"],
        json!(["새우", "Peanut", "오이"])
    );
    let r = app
        .put(
            &prefs_url(hh),
            Some(&owner_token),
            json!({"avoid_ingredients": ["땅콩"]}),
        )
        .await;
    assert_eq!(r.status, 200);
    assert_eq!(r.json()["avoid_ingredients"], json!(["땅콩"]));
    let mut tx = app.state.db.begin().await.unwrap();
    let updated_by = tx
        .scalar_i64(
            "SELECT updated_by FROM household_menu_preferences WHERE household_id = $1",
            params![hh],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    assert_eq!(updated_by, owner);

    // 검증 오류: 422 VALIDATION_ERROR
    let too_many: Vec<String> = (0..21).map(|i| format!("재료{i}")).collect();
    for (bad, loc) in [
        (json!({}), json!(["body", "avoid_ingredients"])),
        (
            json!({"avoid_ingredients": "새우"}),
            json!(["body", "avoid_ingredients"]),
        ),
        (
            json!({"avoid_ingredients": [1]}),
            json!(["body", "avoid_ingredients", 0]),
        ),
        (
            json!({"avoid_ingredients": ["ok", "가".repeat(51)]}),
            json!(["body", "avoid_ingredients", 1]),
        ),
        (
            json!({"avoid_ingredients": ["a\nb"]}),
            json!(["body", "avoid_ingredients", 0]),
        ),
        (
            json!({ "avoid_ingredients": too_many }),
            json!(["body", "avoid_ingredients"]),
        ),
    ] {
        let r = app
            .put(&prefs_url(hh), Some(&member_token), bad.clone())
            .await;
        assert_eq!(r.status, 422, "{bad}: {}", r.text());
        assert_eq!(r.json()["detail"][0]["loc"], loc, "{bad}");
    }
    // 실패한 요청은 저장값을 바꾸지 않음
    let r = app.get(&prefs_url(hh), Some(&member_token)).await;
    assert_eq!(r.json()["avoid_ingredients"], json!(["땅콩"]));
    // 빈 목록으로 지우기
    let r = app
        .put(
            &prefs_url(hh),
            Some(&member_token),
            json!({"avoid_ingredients": []}),
        )
        .await;
    assert_eq!(r.json()["avoid_ingredients"], json!([]));

    // 구성원이 아니면 403, 토큰이 없으면 401
    let r = app.get(&prefs_url(hh), Some(&other_token)).await;
    assert_eq!(r.status, 403);
    let r = app
        .put(
            &prefs_url(hh),
            Some(&other_token),
            json!({"avoid_ingredients": ["x"]}),
        )
        .await;
    assert_eq!(r.status, 403);
    let r = app.get(&prefs_url(hh), None).await;
    assert_eq!(r.status, 401);
}

// ---------------------------------------------------------------------------
// 추천: 못 먹는 재료 제외, 반복 회피, 이유 줄
// ---------------------------------------------------------------------------

#[tokio::test]
async fn saved_and_requested_exclusions_drop_menus_with_notice() {
    let app = stub_app(three_menu_stub).await;
    let (uid, token) = app.seed_user("민수", None).await;
    let hh = app.seed_household(uid, "우리집").await;
    add_item(&app, hh, uid, "냉동 새우살", 20, "MEAT_FISH").await;
    add_item(&app, hh, uid, "배추김치", 20, "ETC").await;

    // 가구 저장: 새우 (냉장고 품목 `냉동 새우살` 로 맞춤) / 요청: 파 (부족 재료 대파와 동의어)
    let r = app
        .put(
            &prefs_url(hh),
            Some(&token),
            json!({"avoid_ingredients": ["새우"]}),
        )
        .await;
    assert_eq!(r.status, 200);
    let body = recommend(&app, &token, hh, json!({"exclude_ingredients": ["파"]})).await;
    assert_eq!(titles(&body), ["계란국"]);
    let notice = body["fallback_notice"].as_str().unwrap();
    assert!(
        notice.contains("못 먹는 재료(새우, 파)가 들어간 메뉴 2개를 뺐어요"),
        "{notice}"
    );
    // 저장한 요청 조건은 원래 요청 그대로
    let mut tx = app.state.db.begin().await.unwrap();
    let ctx: String = tx
        .fetch_one(
            "SELECT request_context_json FROM menu_recommendations WHERE id = $1",
            params![body["id"].as_i64().unwrap()],
        )
        .await
        .unwrap()
        .get("request_context_json")
        .unwrap();
    tx.commit().await.unwrap();
    assert!(ctx.contains("\"exclude_ingredients\": [\"파\"]"), "{ctx}");

    // 금지 쌍은 제외하지 않음: 양파 ≠ 파
    let r = app
        .put(
            &prefs_url(hh),
            Some(&token),
            json!({"avoid_ingredients": ["양파"]}),
        )
        .await;
    assert_eq!(r.status, 200);
    let body = recommend(&app, &token, hh, json!({})).await;
    assert_eq!(body["menus"].as_array().unwrap().len(), 3);

    // 모두 빠지면 기존 `메뉴 없음` 처리 (422, 한도 미차감)
    let r = app
        .put(
            &prefs_url(hh),
            Some(&token),
            json!({"avoid_ingredients": ["새우", "김치", "계란"]}),
        )
        .await;
    assert_eq!(r.status, 200);
    let used_before = status(&app, &token, hh).await["used_today"]
        .as_i64()
        .unwrap();
    let r = app.post(&menu_url(hh), Some(&token), json!({})).await;
    assert_eq!(r.status, 422, "{}", r.text());
    assert_eq!(r.error_code(), "NO_MENU_FOUND");
    assert_eq!(status(&app, &token, hh).await["used_today"], used_before);
}

/// 김치찌개 · 계란국 · 감자볶음
fn repeat_stub(_inv: &[InventoryRow], _req: &MenuRecommendationRequest) -> AgentOutput {
    // Phase 261: 지역 인자가 없다 — 샘플이 지역을 적어 내도 서버는 고정 값으로 덮어쓴다
    let region = "서울";
    AgentOutput::with_menus(
        region,
        vec![
            menu("김치찌개", &["김치"], &[]),
            menu("계란국", &["계란"], &[]),
            menu("감자볶음", &["감자"], &[]),
        ],
    )
}

#[tokio::test]
async fn recent_menus_move_back_and_cooked_menus_further() {
    let app = stub_app(repeat_stub).await;
    let (uid, token) = app.seed_user("민수", None).await;
    let hh = app.seed_household(uid, "우리집").await;
    // 이전 추천(6일 전 성공): 돼지고기 김치찌개 — 겹침(포함). 8일 전 감자볶음은 기간 밖. 실패한 추천은 보지 않음.
    for (days, status, title) in [
        (6, "SUCCEEDED", "돼지고기 김치찌개"),
        (8, "SUCCEEDED", "감자볶음"),
        (1, "FAILED", "계란국"),
    ] {
        let out = AgentOutput::with_menus("서울", vec![RecommendedMenu::new(title, "s")]);
        exec(
            &app,
            "INSERT INTO menu_recommendations (household_id, requested_by, request_context_json, result_json, \
             model_name, created_at, status) VALUES ($1, $2, $3, $4, $5, $6, $7)",
            params![
                hh,
                uid,
                "{}",
                out.to_json_string(),
                "m",
                utc_now() - Duration::days(days),
                status
            ],
        )
        .await;
    }
    let body = recommend(&app, &token, hh, json!({})).await;
    assert_eq!(titles(&body), ["계란국", "감자볶음", "김치찌개"]);
    let first_id = body["id"].as_i64().unwrap();

    // 방금 추천한 메뉴가 모두 최근 추천 → 모두 겹치면 반복 등급으로는 그대로 (Phase 142 순서).
    // Phase 150: 위 두 메뉴가 모두 국물이라 같은 등급의 다른 종류(감자볶음)가 둘째로 올라온다.
    let body = recommend(&app, &token, hh, json!({})).await;
    assert_eq!(titles(&body), ["김치찌개", "감자볶음", "계란국"]);

    // 계란국(인덱스 0)을 요리했어요 → 3일 안 요리한 메뉴는 다른 반복 메뉴보다 뒤로
    let r = app
        .post_empty(&cooked_url(hh, first_id, 0), Some(&token))
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    let body = recommend(&app, &token, hh, json!({})).await;
    assert_eq!(titles(&body), ["김치찌개", "감자볶음", "계란국"]);
}

#[tokio::test]
async fn reason_line_is_built_by_server() {
    let app = stub_app(repeat_stub).await;
    let (uid, token) = app.seed_user("민수", None).await;
    let hh = app.seed_household(uid, "우리집").await;
    add_item(&app, hh, uid, "배추김치", 1, "ETC").await;
    add_item(&app, hh, uid, "계란", 0, "ETC").await;
    let potato = add_item(&app, hh, uid, "감자", 30, "FRESH").await;
    let body = recommend(&app, &token, hh, json!({"selected_item_ids": [potato]})).await;
    let menus = body["menus"].as_array().unwrap();
    let line = |title: &str| {
        menus
            .iter()
            .find(|m| m["title"] == title)
            .unwrap()
            .get("reason_line")
            .cloned()
    };
    assert_eq!(
        line("감자볶음"),
        Some(json!("고른 재료 사용 · 감자 · 냉장고 재료만"))
    );
    assert_eq!(
        line("김치찌개"),
        Some(json!("임박 재료 활용 · 배추김치 D-1 · 냉장고 재료만"))
    );
    assert_eq!(
        line("계란국"),
        Some(json!("임박 재료 활용 · 계란 D-Day · 냉장고 재료만"))
    );
    // 저장한 결과를 다시 읽어도 그대로
    let r = app
        .get(&format!("{}/{}", menu_url(hh), body["id"]), Some(&token))
        .await;
    assert_eq!(r.json()["menus"], body["menus"]);
}

fn live_openai(s: &mut Settings) {
    s.rate_limit_enabled = false;
    s.ai_menu_daily_limit_per_household = 5;
    s.ai_menu_mode = "live".into();
    s.ai_menu_pipeline = "fast".into();
    s.openai_api_key = "sk-test".into();
    s.gemini_api_key = String::new();
    s.daiso_mcp_enabled = false;
    s.youtube_api_key = String::new();
}

#[tokio::test]
async fn fast_prompt_lists_recent_menus_and_avoid_ingredients() {
    let mut app = TestApp::with_settings(live_openai).await;
    let (uid, token) = app.seed_user("민수", None).await;
    let hh = app.seed_household(uid, "우리집").await;
    add_item(&app, hh, uid, "계란", 5, "ETC").await;
    let output = AgentOutput::with_menus(
        "대한민국",
        vec![
            menu("된장찌개", &["계란"], &[]),
            menu("계란말이", &["계란"], &[]),
        ],
    );
    let fakes = Arc::new(Fakes::new(output, Some((100, 50, 150))));
    let f2 = fakes.clone();
    reconfigure(&mut app, |_| {}, move |s| f2.services(s));
    let r = app
        .put(
            &prefs_url(hh),
            Some(&token),
            json!({"avoid_ingredients": ["땅콩"]}),
        )
        .await;
    assert_eq!(r.status, 200);

    let first = recommend(
        &app,
        &token,
        hh,
        json!({"provider_preference": "openai_bulk"}),
    )
    .await;
    assert_eq!(titles(&first), ["된장찌개", "계란말이"]);
    let prompt = fakes.openai.calls().last().unwrap().user.clone();
    assert!(!prompt.contains("최근 추천한 메뉴(피하기)"), "{prompt}");
    assert!(
        prompt.contains("못 먹는 재료(알레르기·기피, 절대 사용 금지): [\"땅콩\"]"),
        "{prompt}"
    );
    // 요청 조건 JSON 에도 가구 저장 재료가 합쳐져 들어감
    assert!(
        prompt.contains("\"exclude_ingredients\": [\"땅콩\"]"),
        "{prompt}"
    );

    let second = recommend(
        &app,
        &token,
        hh,
        json!({"provider_preference": "openai_bulk", "exclude_ingredients": ["오이"]}),
    )
    .await;
    let prompt = fakes.openai.calls().last().unwrap().user.clone();
    assert!(
        prompt.contains("최근 추천한 메뉴(피하기): [\"된장찌개\", \"계란말이\"]"),
        "{prompt}"
    );
    assert!(
        prompt.contains("\"exclude_ingredients\": [\"땅콩\", \"오이\"]"),
        "{prompt}"
    );
    // 반복이 모두 겹치면 그대로
    assert_eq!(titles(&second), ["된장찌개", "계란말이"]);
}

// ---------------------------------------------------------------------------
// 요리했어요 기록
// ---------------------------------------------------------------------------

#[tokio::test]
async fn cooked_endpoint_is_daily_idempotent_and_checks_access() {
    let app = stub_app(repeat_stub).await;
    let (uid, token) = app.seed_user("민수", None).await;
    let hh = app.seed_household(uid, "우리집").await;
    let (member, member_token) = app.seed_user("지민", None).await;
    app.seed_member(hh, member).await;
    let (other_uid, other_token) = app.seed_user("남", None).await;
    let other_hh = app.seed_household(other_uid, "남의집").await;

    let rec = recommend(&app, &token, hh, json!({})).await;
    let rid = rec["id"].as_i64().unwrap();

    let r = app.post_empty(&cooked_url(hh, rid, 1), Some(&token)).await;
    assert_eq!(r.status, 201, "{}", r.text());
    let first = r.json();
    assert_eq!(first["household_id"], hh);
    assert_eq!(first["recommendation_id"], rid);
    assert_eq!(first["menu_index"], 1);
    // Phase 150: 김치찌개·계란국(국물) 다음 감자볶음(볶음)이 둘째로 올라온다.
    assert_eq!(first["menu_title"], "감자볶음");
    assert_eq!(first["cooked_by"], uid);
    assert_eq!(first["cooked_by_nickname"], "민수");
    assert_eq!(first["already_recorded"], false);
    assert!(first["cooked_at"].is_string());

    // 같은 날 같은 메뉴(다른 구성원이 눌러도) → 처음 기록을 200 으로
    let r = app
        .post_empty(&cooked_url(hh, rid, 1), Some(&member_token))
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let again = r.json();
    assert_eq!(again["id"], first["id"]);
    assert_eq!(again["already_recorded"], true);
    assert_eq!(again["cooked_by"], uid);

    // 다른 메뉴는 새 기록
    let r = app.post_empty(&cooked_url(hh, rid, 0), Some(&token)).await;
    assert_eq!(r.status, 201);
    let mut tx = app.state.db.begin().await.unwrap();
    let n = tx
        .scalar_i64(
            "SELECT COUNT(*) FROM menu_cooked_events WHERE household_id = $1",
            params![hh],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    assert_eq!(n, 2);

    // 없는 메뉴 번호
    let r = app.post_empty(&cooked_url(hh, rid, 3), Some(&token)).await;
    assert_eq!(r.status, 404);
    assert_eq!(r.error_code(), "MENU_NOT_FOUND");
    let r = app.post_empty(&cooked_url(hh, rid, -1), Some(&token)).await;
    assert_eq!(r.status, 404);
    let r = app
        .post_empty(
            &format!("/api/v1/households/{hh}/menu-recommendations/{rid}/menus/x/cooked"),
            Some(&token),
        )
        .await;
    assert_eq!(r.status, 422);
    // 없는 추천, 다른 가구 추천, 구성원이 아님
    let r = app
        .post_empty(&cooked_url(hh, rid + 1000, 0), Some(&token))
        .await;
    assert_eq!(r.status, 404);
    assert_eq!(r.error_code(), "MENU_RECOMMENDATION_NOT_FOUND");
    let r = app
        .post_empty(&cooked_url(other_hh, rid, 0), Some(&other_token))
        .await;
    assert_eq!(r.status, 404);
    assert_eq!(r.error_code(), "MENU_RECOMMENDATION_NOT_FOUND");
    let r = app
        .post_empty(&cooked_url(hh, rid, 0), Some(&other_token))
        .await;
    assert_eq!(r.status, 403);
    let r = app.post_empty(&cooked_url(hh, rid, 0), None).await;
    assert_eq!(r.status, 401);

    // 완료되지 않은 추천
    exec(
        &app,
        "UPDATE menu_recommendations SET status = 'FAILED' WHERE id = $1",
        params![rid],
    )
    .await;
    let r = app.post_empty(&cooked_url(hh, rid, 2), Some(&token)).await;
    assert_eq!(r.status, 400);
    assert_eq!(r.error_code(), "MENU_RECOMMENDATION_NOT_SUCCEEDED");
}

#[tokio::test]
async fn cooked_endpoint_supports_idempotency_key() {
    let app = stub_app(repeat_stub).await;
    let (uid, token) = app.seed_user("민수", None).await;
    let hh = app.seed_household(uid, "우리집").await;
    let rid = recommend(&app, &token, hh, json!({})).await["id"]
        .as_i64()
        .unwrap();
    let url = cooked_url(hh, rid, 2);
    let headers = [("Idempotency-Key", "cooked-abc")];
    let first = app
        .request(Method::POST, &url, Some(&token), None, &headers)
        .await;
    assert_eq!(first.status, 201, "{}", first.text());
    let again = app
        .request(Method::POST, &url, Some(&token), None, &headers)
        .await;
    assert_eq!(again.status, 201);
    assert_eq!(again.bytes, first.bytes);
    assert_eq!(again.headers.get("idempotent-replayed").unwrap(), "true");
}

#[tokio::test]
async fn old_cooked_events_are_cleaned_after_retention() {
    let app = TestApp::new().await;
    let (uid, _token) = app.seed_user("민수", None).await;
    let hh = app.seed_household(uid, "우리집").await;
    for (days, title) in [(200, "오래된 메뉴"), (179, "남는 메뉴"), (0, "오늘 메뉴")] {
        exec(
            &app,
            "INSERT INTO menu_cooked_events (household_id, recommendation_id, menu_index, menu_title, title_key, \
             cooked_date, cooked_by, cooked_at) VALUES ($1, $2, $3, $4, $5, $6, $7, $8)",
            params![
                hh,
                None::<i64>,
                0i64,
                title,
                title.replace(' ', ""),
                today_kst() - Duration::days(days),
                uid,
                utc_now() - Duration::days(days)
            ],
        )
        .await;
    }
    assert_eq!(
        cleanup_old_menu_cooked_events(&app.state.db, 0)
            .await
            .unwrap(),
        0
    );
    assert_eq!(
        cleanup_old_menu_cooked_events(&app.state.db, 180)
            .await
            .unwrap(),
        1
    );
    let mut tx = app.state.db.begin().await.unwrap();
    let left = tx
        .fetch_all(
            "SELECT menu_title FROM menu_cooked_events ORDER BY id",
            params![],
        )
        .await
        .unwrap()
        .iter()
        .map(|r| r.get::<String>("menu_title").unwrap())
        .collect::<Vec<_>>();
    tx.commit().await.unwrap();
    assert_eq!(left, ["남는 메뉴", "오늘 메뉴"]);
}

#[tokio::test]
async fn migration_0019_creates_tables_and_indexes() {
    let app = TestApp::new().await;
    let mut tx = app.state.db.begin().await.unwrap();
    let sql = match tx.kind() {
        DbKind::Sqlite => "SELECT name FROM sqlite_master WHERE name = $1",
        DbKind::Postgres => {
            "SELECT tablename AS name FROM pg_tables WHERE tablename = $1 \
             UNION SELECT indexname AS name FROM pg_indexes WHERE indexname = $1"
        }
    };
    for name in [
        "household_menu_preferences",
        "menu_cooked_events",
        "ux_menu_cooked_events_daily",
        "ix_menu_cooked_events_household_cooked",
        "ix_menu_cooked_events_cooked_at",
    ] {
        let row = tx.fetch_optional(sql, params![name]).await.unwrap();
        assert!(row.is_some(), "{name} is missing");
    }
    tx.commit().await.unwrap();
    assert_eq!(
        fridge_server::db::migrate::head_revision(),
        // Phase 242: 0022 추천 실행 요약 열
        "0022_add_menu_rec_trace"
    );
}
