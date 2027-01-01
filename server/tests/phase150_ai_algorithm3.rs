//! Phase 150: AI 추천 알고리즘 3 — 조리 시간 지키기, 메뉴 종류(`dish_type`) 다양성, 양 부족(`insufficient`),
//! 자주 해 먹는 종류(`cooked_dish_types`). stub·fast·워커 경로 모두 Rust 최종 검증(`apply_menu_algorithm`)을 거친다.

mod ai_support;
mod common;

use std::sync::{Arc, Mutex};

use async_trait::async_trait;
use chrono::Duration;
use serde_json::{Value, json};

use ai_support::*;
use common::TestApp;
use fridge_server::ai::agent::{InventoryRow, amount_insufficient};
use fridge_server::ai::schema::{
    AgentOutput, AvailableIngredient, MenuRecommendationRequest, RecommendedMenu,
};
use fridge_server::ai::worker::{PyWorkerApi, WorkerResult, WorkerSuccess};
use fridge_server::config::Settings;
use fridge_server::params;
use fridge_server::routes::menu_preferences::load_menu_history;
use fridge_server::time::{today_kst, utc_now};

fn stub_settings(s: &mut Settings) {
    s.ai_menu_mode = "stub".into();
    s.ai_menu_daily_limit_per_household = 10;
    s.rate_limit_enabled = false;
}

fn titles(body: &Value) -> Vec<String> {
    body["menus"]
        .as_array()
        .unwrap()
        .iter()
        .map(|m| m["title"].as_str().unwrap().to_string())
        .collect()
}

fn dish_types(body: &Value) -> Vec<String> {
    body["menus"]
        .as_array()
        .unwrap()
        .iter()
        .map(|m| m["dish_type"].as_str().unwrap().to_string())
        .collect()
}

fn owned(name: &str, amount: &str) -> AvailableIngredient {
    AvailableIngredient {
        required_amount: amount.into(),
        ..AvailableIngredient::named(name)
    }
}

fn menu(title: &str, minutes: Option<i64>, owned_names: &[&str]) -> RecommendedMenu {
    RecommendedMenu {
        cook_minutes: minutes,
        available_ingredients: owned_names.iter().map(|n| owned(n, "1개")).collect(),
        ..RecommendedMenu::new(title, "요약")
    }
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

/// 갈비찜(90분) · 김치찌개(20분) · 된장찌개(시간 없음) · 제육볶음(25분) · 계란말이(15분, 계란 3개)
fn mixed_stub(_inv: &[InventoryRow], _req: &MenuRecommendationRequest) -> AgentOutput {
    // Phase 261: 지역 인자가 없다 — 샘플이 지역을 적어 내도 서버는 고정 값으로 덮어쓴다
    let region = "서울";
    let mut eggs = menu("계란말이", Some(15), &[]);
    eggs.available_ingredients = vec![owned("계란", "3개"), owned("대파", "1개")];
    AgentOutput::with_menus(
        region,
        vec![
            menu("갈비찜", Some(90), &["대파"]),
            menu("김치찌개", Some(20), &["대파"]),
            menu("된장찌개", None, &["대파"]),
            menu("제육볶음", Some(25), &["대파"]),
            eggs,
        ],
    )
}

fn long_only_stub(_inv: &[InventoryRow], _req: &MenuRecommendationRequest) -> AgentOutput {
    // Phase 261: 지역 인자가 없다 — 샘플이 지역을 적어 내도 서버는 고정 값으로 덮어쓴다
    let region = "서울";
    AgentOutput::with_menus(region, vec![menu("갈비찜", Some(90), &[])])
}

async fn insert_cooked(app: &TestApp, hh: i64, uid: i64, title: &str, key: &str, days_ago: i64) {
    exec(
        app,
        "INSERT INTO menu_cooked_events (household_id, recommendation_id, menu_index, menu_title, \
         title_key, cooked_date, cooked_by, cooked_at) VALUES ($1, NULL, 0, $2, $3, $4, $5, $6)",
        params![
            hh,
            title,
            key,
            today_kst() - Duration::days(days_ago),
            uid,
            utc_now() - Duration::days(days_ago)
        ],
    )
    .await;
}

// ---------------------------------------------------------------------------
// stub 경로
// ---------------------------------------------------------------------------

#[tokio::test]
async fn long_menus_dropped_with_notice_dish_types_and_diversity() {
    let app = stub_app(mixed_stub).await;
    let (uid, token) = app.seed_user("민수", None).await;
    let hh = app.seed_household(uid, "우리집").await;
    add_item(&app, hh, uid, "대파", 9, "FRESH").await;
    add_item(&app, hh, uid, "계란", 9, "ETC").await; // 1개 보유

    let body = recommend(&app, &token, hh, json!({"max_cook_minutes": 30})).await;
    // 갈비찜(90 > 36, 90 > 40) 빠짐, 시간 없는 된장찌개는 유지.
    // 김치찌개·된장찌개(국물) 다음 같은 등급의 다른 종류(제육볶음)가 둘째로.
    assert_eq!(
        titles(&body),
        ["김치찌개", "제육볶음", "된장찌개", "계란말이"]
    );
    assert_eq!(dish_types(&body), ["국물", "볶음", "국물", "기타"]);
    assert!(
        body["fallback_notice"]
            .as_str()
            .unwrap()
            .contains("조리 시간이 긴 메뉴 1개를 뺐어요"),
        "{}",
        body["fallback_notice"]
    );

    // 양 부족: 계란 3개 필요, 1개 보유 → insufficient true, 대파(1개 필요·1개 보유)는 키 없음
    let eggs = body["menus"]
        .as_array()
        .unwrap()
        .iter()
        .find(|m| m["title"] == "계란말이")
        .unwrap();
    let ings = eggs["available_ingredients"].as_array().unwrap();
    assert_eq!(ings[0]["name"], "계란");
    assert_eq!(ings[0]["insufficient"], true);
    assert!(ings[1].get("insufficient").is_none(), "{}", ings[1]);
    assert_eq!(
        eggs["reason_line"],
        "냉장고 재료만 · 15분 요리 · 양 부족 가능"
    );

    // 저장한 결과를 다시 읽어도 같은 필드
    let r = app
        .get(&format!("{}/{}", menu_url(hh), body["id"]), Some(&token))
        .await;
    assert_eq!(r.json()["menus"], body["menus"]);

    // 조건이 없으면 아무것도 빼지 않음
    let body = recommend(&app, &token, hh, json!({})).await;
    assert_eq!(body["menus"].as_array().unwrap().len(), 5);
}

#[tokio::test]
async fn all_long_menus_follow_no_menu_found() {
    let app = stub_app(long_only_stub).await;
    let (uid, token) = app.seed_user("민수", None).await;
    let hh = app.seed_household(uid, "우리집").await;
    let used_before = status(&app, &token, hh).await["used_today"].clone();
    let r = app
        .post(&menu_url(hh), Some(&token), json!({"max_cook_minutes": 30}))
        .await;
    assert_eq!(r.status, 422, "{}", r.text());
    assert_eq!(r.error_code(), "NO_MENU_FOUND");
    assert_eq!(status(&app, &token, hh).await["used_today"], used_before);
    // 조건 안(90 ≤ 120 × 1.2)이면 그대로
    let body = recommend(&app, &token, hh, json!({"max_cook_minutes": 120})).await;
    assert_eq!(titles(&body), ["갈비찜"]);
}

/// 김치찌개 · 제육볶음 · 감자조림
fn three_kinds_stub(_inv: &[InventoryRow], _req: &MenuRecommendationRequest) -> AgentOutput {
    // Phase 261: 지역 인자가 없다 — 샘플이 지역을 적어 내도 서버는 고정 값으로 덮어쓴다
    let region = "서울";
    AgentOutput::with_menus(
        region,
        vec![
            menu("김치찌개", Some(20), &[]),
            menu("제육볶음", Some(20), &[]),
            menu("감자조림", Some(20), &[]),
        ],
    )
}

#[tokio::test]
async fn cooked_history_loads_sixty_days_and_breaks_ties() {
    let app = stub_app(three_kinds_stub).await;
    let (uid, token) = app.seed_user("민수", None).await;
    let hh = app.seed_household(uid, "우리집").await;
    let (other_uid, _) = app.seed_user("남", None).await;
    let other_hh = app.seed_household(other_uid, "남의집").await;

    let body = recommend(&app, &token, hh, json!({})).await;
    assert_eq!(titles(&body), ["김치찌개", "제육볶음", "감자조림"]);

    // 59일 전 조림 2번, 10일 전 볶음 1번, 61일 전 국물(기간 밖), 계란말이(기타)는 세지 않음, 남의 가구 무시
    insert_cooked(&app, hh, uid, "장조림", "장조림", 59).await;
    insert_cooked(&app, hh, uid, "두부조림", "두부조림", 20).await;
    insert_cooked(&app, hh, uid, "오징어볶음", "오징어볶음", 10).await;
    insert_cooked(&app, hh, uid, "된장찌개", "된장찌개", 61).await;
    insert_cooked(&app, hh, uid, "계란말이", "계란말이", 5).await;
    insert_cooked(&app, other_hh, other_uid, "김치찌개", "김치찌개", 1).await;

    let mut tx = app.state.db.begin().await.unwrap();
    let history = load_menu_history(&mut tx, hh, None).await.unwrap();
    tx.commit().await.unwrap();
    assert_eq!(
        serde_json::to_value(&history.cooked_dish_types).unwrap(),
        json!({"조림": 2, "볶음": 1})
    );

    // 같은 점수(새 메뉴·임박 재료 없음) 안에서 자주 해 먹는 종류 먼저
    let body = recommend(&app, &token, hh, json!({})).await;
    assert_eq!(titles(&body), ["감자조림", "제육볶음", "김치찌개"]);
}

#[tokio::test]
async fn cooked_history_reads_at_most_200_rows() {
    let app = TestApp::new().await;
    let (uid, _) = app.seed_user("민수", None).await;
    let hh = app.seed_household(uid, "우리집").await;
    for i in 0..201 {
        insert_cooked(&app, hh, uid, "김치찌개", &format!("김치찌개{i}"), 1).await;
    }
    let mut tx = app.state.db.begin().await.unwrap();
    let history = load_menu_history(&mut tx, hh, None).await.unwrap();
    tx.commit().await.unwrap();
    assert_eq!(history.cooked_dish_types.get("국물"), Some(&200));
}

#[test]
fn insufficient_amount_table() {
    let table = [
        ("300g", Some(200.0), "g", true),
        ("300g", Some(0.2), "kg", true),
        ("150g", Some(0.2), "kg", false),
        ("1kg", Some(500.0), "g", true),
        ("500ml", Some(1.0), "l", false),
        ("2개", Some(1.0), "개", true),
        ("2개", Some(3.0), "ea", false),
        ("3ea", Some(2.0), "개", true),
        ("1/2개", Some(1.0), "개", false),
        ("2개", Some(1.0), "팩", false),
        ("적당량", Some(0.0), "g", false),
        ("300g", None, "g", false),
    ];
    for (amount, quantity, unit, short) in table {
        assert_eq!(
            amount_insufficient(amount, quantity, unit),
            short,
            "{amount} {quantity:?} {unit}"
        );
    }
}

#[test]
fn old_results_without_new_fields_still_parse() {
    let old = json!({"menus": [{"title": "김치찌개", "summary": "s",
        "available_ingredients": [{"name": "김치"}]}]});
    let out = AgentOutput::from_value(&old).unwrap();
    assert_eq!(out.menus[0].dish_type, None);
    assert_eq!(out.menus[0].available_ingredients[0].insufficient, None);
    let text = out.to_json_string();
    assert!(
        !text.contains("dish_type") && !text.contains("insufficient"),
        "{text}"
    );
    // 워커가 null·false·이상한 값을 보내도 무시
    let worker = json!({"menus": [{"title": "김치찌개", "summary": "s", "dish_type": null,
        "available_ingredients": [{"name": "김치", "insufficient": false},
                                  {"name": "파", "insufficient": "yes"},
                                  {"name": "무", "insufficient": true}]}]});
    let out = AgentOutput::from_value(&worker).unwrap();
    let flags: Vec<_> = out.menus[0]
        .available_ingredients
        .iter()
        .map(|a| a.insufficient)
        .collect();
    assert_eq!(flags, [None, None, Some(true)]);
}

// ---------------------------------------------------------------------------
// 워커 경로 (요청 필드 + Rust 최종 검증)
// ---------------------------------------------------------------------------

struct FakeWorker {
    calls: Mutex<Vec<Value>>,
    output: Value,
}

#[async_trait]
impl PyWorkerApi for FakeWorker {
    async fn run_deepagents(&self, _settings: &Settings, body: &Value) -> WorkerResult {
        self.calls.lock().unwrap().push(body.clone());
        Ok(WorkerSuccess {
            output: self.output.clone(),
            synthesis_model: "worker-model".into(),
            usage: vec![],
            notices: vec![],
            route: None,
            trace: None,
        })
    }
}

fn worker_settings(s: &mut Settings) {
    s.rate_limit_enabled = false;
    s.ai_menu_daily_limit_per_household = 5;
    s.ai_strict_free_tier_guard = true;
    s.ai_routing_strategy = "auto".into();
    s.daiso_mcp_enabled = false;
    s.ai_menu_mode = "live".into();
    s.ai_menu_pipeline = "deepagents".into();
    s.openai_api_key = "sk-test".into();
    s.openai_fallback_models = String::new();
    s.py_ai_worker_url = "http://ai-worker.invalid:8100".into();
    s.py_ai_worker_token = "worker-secret".into();
}

#[tokio::test]
async fn worker_request_carries_cooked_dish_types_and_rust_rechecks() {
    let mut app = TestApp::with_settings(worker_settings).await;
    // 워커가 조리 시간 초과 메뉴를 남기고 잘못된 종류를 붙여도 Rust 가 다시 판단한다
    let mut stale = menu("김치찌개", Some(20), &["대파"]);
    stale.dish_type = Some("샐러드".into());
    let output = AgentOutput::with_menus(
        "서울",
        vec![
            menu("갈비찜", Some(90), &["대파"]),
            stale,
            menu("감자조림", Some(20), &["대파"]),
        ],
    );
    let worker = Arc::new(FakeWorker {
        calls: Mutex::new(vec![]),
        output: serde_json::to_value(&output).unwrap(),
    });
    let w2 = worker.clone();
    reconfigure(
        &mut app,
        |_| {},
        move |s| {
            Fakes::new(AgentOutput::default(), Some((900, 100, 1000)))
                .services(s)
                .with_py_worker(w2)
        },
    );
    let (uid, token) = app.seed_user("워커", None).await;
    let hh = app.seed_household(uid, "워커집").await;
    add_item(&app, hh, uid, "대파", 9, "FRESH").await;
    insert_cooked(&app, hh, uid, "장조림", "장조림", 3).await;
    insert_cooked(&app, hh, uid, "두부조림", "두부조림", 2).await;

    let body = recommend(&app, &token, hh, json!({"max_cook_minutes": 30})).await;
    let calls = worker.calls.lock().unwrap().clone();
    assert_eq!(calls.len(), 1);
    assert_eq!(calls[0]["cooked_dish_types"], json!({"조림": 2}));
    assert_eq!(calls[0]["request"]["max_cook_minutes"], 30);
    assert_eq!(titles(&body), ["감자조림", "김치찌개"]);
    assert_eq!(dish_types(&body), ["조림", "국물"]);
    assert!(
        body["fallback_notice"]
            .as_str()
            .unwrap()
            .contains("조리 시간이 긴 메뉴 1개를 뺐어요")
    );
}

// ---------------------------------------------------------------------------
// fast 경로
// ---------------------------------------------------------------------------

#[tokio::test]
async fn fast_path_applies_the_same_rules() {
    let mut app = TestApp::with_settings(|s| {
        s.rate_limit_enabled = false;
        s.ai_menu_daily_limit_per_household = 5;
        s.ai_menu_mode = "live".into();
        s.ai_menu_pipeline = "fast".into();
        s.openai_api_key = "sk-test".into();
        s.gemini_api_key = String::new();
        s.daiso_mcp_enabled = false;
        s.youtube_api_key = String::new();
    })
    .await;
    let output = AgentOutput::with_menus(
        "대한민국",
        vec![
            menu("된장찌개", Some(20), &["대파"]),
            menu("김치찌개", Some(20), &["대파"]),
            menu("갈비찜", Some(100), &["대파"]),
            menu("두부조림", Some(20), &["대파"]),
        ],
    );
    let fakes = Arc::new(Fakes::new(output, Some((100, 50, 150))));
    let f2 = fakes.clone();
    reconfigure(&mut app, |_| {}, move |s| f2.services(s));
    let (uid, token) = app.seed_user("민수", None).await;
    let hh = app.seed_household(uid, "우리집").await;
    add_item(&app, hh, uid, "대파", 9, "FRESH").await;
    let body = recommend(
        &app,
        &token,
        hh,
        json!({"provider_preference": "openai_bulk", "max_cook_minutes": 60}),
    )
    .await;
    // 갈비찜(100 > 72, 100 > 70) 빠짐, 위 두 국물 다음 두부조림이 둘째로
    assert_eq!(titles(&body), ["된장찌개", "두부조림", "김치찌개"]);
    assert_eq!(dish_types(&body), ["국물", "조림", "국물"]);
    assert!(
        body["fallback_notice"]
            .as_str()
            .unwrap()
            .contains("조리 시간이 긴 메뉴 1개를 뺐어요")
    );
}
