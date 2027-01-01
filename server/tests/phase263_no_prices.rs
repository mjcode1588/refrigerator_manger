//! Phase 263 — AI 메뉴 추천의 가격 정보 삭제, 저장된 동네·단골 마트 삭제 (서버).
//!
//! 가격:
//! 1. 새 추천: 응답·저장 결과·활동 기록 어디에도 가게 이름·가격이 없다. 예전 앱이 읽는 칸은 키만 남는다
//!    (`nearby_mart_options`·`online_shopping_options` = `[]`, `estimated_missing_cost_*` = `null`,
//!    AI 상태의 `daiso_mcp_enabled` = `false`).
//! 2. 예전에 저장된 행: API 는 가격 칸을 비워 돌려주고(`route.price_lookup` 도 뺀다), 저장된 행은 읽기만 한다
//!    (지우는 것은 `scrub-location-data --apply` — `phase258_location_scrub.rs`).
//! 3. 부족 재료를 장보기에 담는 기능은 가격 없이 그대로 된다.
//! 4. 예전 워커가 가격을 실어 보내도 서버는 버린다(`ai_py_worker.rs` 에서도 확인).
//!
//! 동네·단골 마트:
//! 5. 가구 응답의 두 칸은 DB 에 값이 남아 있어도 언제나 `null` 이다.
//! 6. 예전 앱의 `PATCH …/location-settings` 는 성공(200)하지만 아무것도 저장하지 않는다
//!    (`phase261_no_region.rs`·`phase136_concurrency.rs`·`auth_households.rs` 에서도 확인).

mod ai_support;
mod common;

use serde_json::{Value, json};

use ai_support::*;
use common::TestApp;
use fridge_server::ai::llm::{MENU_OUTPUT_GEMINI_SCHEMA, OPENAI_RESPONSE_FORMAT};
use fridge_server::ai::schema::AgentOutput;
use fridge_server::config::Settings;
use fridge_server::params;

const REGION: &str = "경기도 고양시 탄현동";
const MARTS: &str = "이마트 탄현점,쿠팡";
/// 응답에 나오면 안 되는 글(가게·지점·지역·가격 후보의 칸 이름).
const GONE: [&str; 9] = [
    "이마트",
    "쿠팡",
    "GS25",
    "탄현",
    "고양",
    "price_krw",
    "store_name",
    "price_display",
    "2,980원",
];

fn base(s: &mut Settings) {
    s.rate_limit_enabled = false;
    s.ai_menu_daily_limit_per_household = 20;
    s.ai_menu_mode = "stub".into();
}

fn assert_nothing_gone(what: &str, text: &str) {
    for word in GONE {
        assert!(!text.contains(word), "{what}: `{word}` in {text}");
    }
}

async fn seed(app: &TestApp) -> (String, i64, i64) {
    let (uid, token) = app.seed_user("가격", None).await;
    let hh = app.seed_household(uid, "가격집").await;
    for (name, days, category) in [("돼지고기", 2, "MEAT_FISH"), ("김치", 20, "FRESH")] {
        add_item(app, hh, uid, name, days, category).await;
    }
    (token, hh, uid)
}

async fn stored_result(app: &TestApp, id: i64) -> String {
    let mut tx = app.state.db.begin().await.unwrap();
    let row = tx
        .fetch_one(
            "SELECT result_json FROM menu_recommendations WHERE id = $1",
            params![id],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    row.get("result_json").unwrap()
}

/// 예전 앱의 DTO(`MissingIngredientDto`·`RecommendedMenuDto`)가 읽는 모양인지: 목록 칸은 `null` 이 아닌 목록,
/// 예상 비용은 `null`.
fn assert_old_app_shape(menu: &Value) {
    let menu_keys = menu.as_object().unwrap();
    for key in [
        "estimated_missing_cost_nearby_krw",
        "estimated_missing_cost_online_krw",
    ] {
        assert!(menu_keys.contains_key(key), "{key}: {menu}");
        assert_eq!(menu[key], Value::Null, "{key}");
    }
    for miss in menu["missing_ingredients"].as_array().unwrap() {
        for key in ["nearby_mart_options", "online_shopping_options"] {
            assert_eq!(miss[key], json!([]), "{key}: {miss}");
        }
        assert!(miss["name"].is_string() && miss["required_amount"].is_string());
        assert!(miss["category"].is_string());
    }
}

#[tokio::test]
async fn new_recommendation_has_no_prices_anywhere_and_keeps_the_old_keys() {
    let app = TestApp::with_settings(base).await;
    let (token, hh, _) = seed(&app).await;
    let r = app
        .post(&menu_url(hh), Some(&token), json!({"servings": 2}))
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    let body = r.json();
    let menus = body["menus"].as_array().unwrap();
    assert!(!menus.is_empty());
    let mut missing = 0;
    for menu in menus {
        assert_old_app_shape(menu);
        missing += menu["missing_ingredients"].as_array().unwrap().len();
    }
    // 샘플 결과에는 부족 재료가 있다(이름·필요량·분류만)
    assert!(missing > 0, "{body}");
    assert_nothing_gone("response", &r.text());

    let id = body["id"].as_i64().unwrap();
    let stored = stored_result(&app, id).await;
    assert_nothing_gone("stored result", &stored);
    assert!(stored.contains(r#""nearby_mart_options":[],"online_shopping_options":[]"#));
    assert!(stored.contains(
        r#""estimated_missing_cost_nearby_krw":null,"estimated_missing_cost_online_krw":null"#
    ));
    // 목록·상세도 같다
    for url in [menu_url(hh), format!("{}/{id}", menu_url(hh))] {
        let got = app.get(&url, Some(&token)).await;
        assert_eq!(got.status, 200);
        assert_nothing_gone(&url, &got.text());
    }
    // 활동 기록에도 없다
    let mut tx = app.state.db.begin().await.unwrap();
    let logs = tx
        .fetch_all(
            "SELECT detail_json FROM activity_logs WHERE household_id = $1",
            params![hh],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    assert!(!logs.is_empty());
    for log in &logs {
        let detail: Option<String> = log.get("detail_json").unwrap();
        assert_nothing_gone("activity log", &detail.unwrap_or_default());
    }
}

#[tokio::test]
async fn status_reports_daiso_mcp_off_and_keeps_the_key() {
    let app = TestApp::with_settings(base).await;
    let (token, hh, _) = seed(&app).await;
    let r = app
        .get(&format!("{}/status", menu_url(hh)), Some(&token))
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    // 예전 앱이 읽는 칸이라 키는 남고 값은 언제나 false (daiso-mcp 를 부르는 곳이 없다)
    assert_eq!(r.json()["daiso_mcp_enabled"], json!(false));
}

#[tokio::test]
async fn rows_stored_with_prices_are_read_without_them_and_left_untouched() {
    let app = TestApp::with_settings(base).await;
    let (token, hh, _) = seed(&app).await;
    let r = app.post(&menu_url(hh), Some(&token), json!({})).await;
    assert_eq!(r.status, 201, "{}", r.text());
    let id = r.json()["id"].as_i64().unwrap();
    // 전 버전이 저장한 꼴로 바꾼다: 가격 후보·예상 비용·가격 조사 상태
    let mut old: Value = serde_json::from_str(&stored_result(&app, id).await).unwrap();
    old["resolved_region"] = json!(REGION);
    old["route"] = json!({"tier": "standard", "reason": "레시피 검색 후 생성", "decided_by": "rules",
                          "price_lookup": "done"});
    let menu = &mut old["menus"][0];
    menu["estimated_missing_cost_nearby_krw"] = json!(2980);
    menu["estimated_missing_cost_online_krw"] = json!(3100);
    menu["missing_ingredients"] = json!([{
        "name": "대파", "required_amount": "1단", "category": "FRESH",
        "nearby_mart_options": [
            {"channel": "NEARBY_MART", "store_name": "이마트 탄현점", "product_name": "흙대파",
             "price_krw": 2980, "price_display": "2,980원", "distance_or_delivery": "도보 5분",
             "url": "https://emart.ssg.com/search.ssg?query=x", "note": null},
            {"channel": "CONVENIENCE_STORE", "store_name": "GS25", "product_name": "대파",
             "price_krw": 2200, "price_display": "2,200원"},
        ],
        "online_shopping_options": [
            {"channel": "ONLINE_SHOPPING", "store_name": "쿠팡", "product_name": "대파 500g",
             "price_krw": 3100, "price_display": "3,100원"},
        ],
    }]);
    let old_text = old.to_string();
    exec(
        &app,
        "UPDATE menu_recommendations SET result_json = $1 WHERE id = $2",
        params![&old_text, id],
    )
    .await;

    for url in [menu_url(hh), format!("{}/{id}", menu_url(hh))] {
        let got = app.get(&url, Some(&token)).await;
        assert_eq!(got.status, 200, "{}", got.text());
        assert_nothing_gone(&url, &got.text());
        let body = got.json();
        let rec = if body.is_array() { &body[0] } else { &body };
        assert_eq!(rec["resolved_region"], "대한민국");
        let menu = &rec["menus"][0];
        assert_old_app_shape(menu);
        // 부족 재료 자체(이름·필요량·분류)는 그대로 돌려준다
        assert_eq!(menu["missing_ingredients"][0]["name"], "대파");
        assert_eq!(menu["missing_ingredients"][0]["required_amount"], "1단");
        // 실행 등급은 돌려주되 가격 조사 상태는 뺀다
        assert_eq!(
            rec["usage_summary"]["route"],
            json!({"tier": "standard", "reason": "레시피 검색 후 생성", "decided_by": "rules"})
        );
    }
    // 읽기만 한다 — 저장된 행은 글자 하나 그대로다
    assert_eq!(stored_result(&app, id).await, old_text);

    // 그 추천의 부족 재료를 장보기에 담는 것은 가격 없이 그대로 된다
    let add = app
        .post(
            &format!("{}/{id}/add-to-shopping", menu_url(hh)),
            Some(&token),
            json!({"items": [{"name": "대파", "category": "FRESH", "quantity": 1, "unit": "단"}]}),
        )
        .await;
    assert_eq!(add.status, 201, "{}", add.text());
    assert_eq!(add.json()["added_count"], 1);
    let shopping = app
        .get(
            &format!("/api/v1/households/{hh}/shopping-items"),
            Some(&token),
        )
        .await;
    assert_eq!(shopping.status, 200, "{}", shopping.text());
    assert!(shopping.text().contains("대파"), "{}", shopping.text());
}

#[test]
fn stored_rows_of_any_old_shape_parse_to_the_same_neutral_price_fields() {
    // 가격 칸이 없거나(아주 옛 행), 형식이 틀렸거나, 값이 있어도 읽은 결과는 같다
    let base = json!({"title": "김치찌개", "summary": "요약"});
    let with = |missing: Value, nearby: Value, online: Value| {
        let mut menu = base.clone();
        menu["missing_ingredients"] = missing;
        menu["estimated_missing_cost_nearby_krw"] = nearby;
        menu["estimated_missing_cost_online_krw"] = online;
        json!({"resolved_region": "탄현동", "menus": [menu]})
    };
    let expected = AgentOutput::from_value(&json!({"menus": [{
        "title": "김치찌개", "summary": "요약", "missing_ingredients": [{"name": "두부"}]
    }]}))
    .unwrap();
    for old in [
        with(json!([{"name": "두부"}]), Value::Null, Value::Null),
        with(
            json!([{"name": "두부", "nearby_mart_options": [{"store_name": "이마트", "price_krw": 1}],
                    "online_shopping_options": [{"bad": true}]}]),
            json!(1980),
            json!(-3),
        ),
        with(
            json!([{"name": "두부", "nearby_mart_options": "x", "online_shopping_options": 7}]),
            json!("비쌈"),
            json!([1]),
        ),
    ] {
        let parsed = AgentOutput::from_value(&old).unwrap();
        assert_eq!(parsed.menus, expected.menus, "{old}");
        let text = parsed.to_json_string();
        assert!(!text.contains("이마트") && !text.contains("1980"), "{text}");
    }
}

#[test]
fn llm_schemas_ask_for_no_price_fields() {
    // 모델에게 가격을 묻지 않는다(출력 토큰 절약) — 부족 재료는 이름·필요량·분류만
    let openai = OPENAI_RESPONSE_FORMAT.to_string();
    let gemini = MENU_OUTPUT_GEMINI_SCHEMA.to_string();
    for gone in [
        "nearby_mart_options",
        "online_shopping_options",
        "estimated_missing_cost",
        "PriceOption",
        "price_krw",
        "store_name",
        "NEARBY_MART",
    ] {
        assert!(!openai.contains(gone), "openai: {gone}");
        assert!(!gemini.contains(gone), "gemini: {gone}");
    }
    let missing = &OPENAI_RESPONSE_FORMAT["json_schema"]["schema"]["$defs"]["MissingIngredient"];
    assert_eq!(
        missing["required"],
        json!(["name", "required_amount", "category"])
    );
    assert_eq!(missing["additionalProperties"], json!(false));
}

#[tokio::test]
async fn household_responses_never_return_the_stored_region_or_marts() {
    let app = TestApp::with_settings(base).await;
    let (token, hh, _) = seed(&app).await;
    // 지우기 전의 DB: 값이 남아 있다
    exec(
        &app,
        "UPDATE households SET region_name = $1, preferred_marts = $2 WHERE id = $3",
        params![REGION, MARTS, hh],
    )
    .await;
    let list = app.get("/api/v1/households", Some(&token)).await;
    assert_eq!(list.status, 200, "{}", list.text());
    let first = &list.json()[0];
    // 예전·새 앱의 DTO 모두 두 칸을 `String? = null` 로 읽는다 — 키는 남고 값은 null
    for key in ["region_name", "preferred_marts"] {
        assert!(first.as_object().unwrap().contains_key(key), "{key}");
        assert_eq!(first[key], Value::Null, "{key}");
    }
    assert_nothing_gone("GET households", &list.text());
    let renamed = app
        .patch(
            &format!("/api/v1/households/{hh}"),
            Some(&token),
            json!({"name": "새이름"}),
        )
        .await;
    assert_eq!(renamed.status, 200, "{}", renamed.text());
    assert_nothing_gone("PATCH household", &renamed.text());

    // 예전 앱의 설정 저장: 성공하지만 저장하지 않는다(DB 의 옛 값도 건드리지 않는다 — 지우는 것은 정리 명령)
    let patched = app
        .patch(
            &format!("/api/v1/households/{hh}/location-settings"),
            Some(&token),
            json!({"region_name": "부산 해운대구", "preferred_marts": "홈플러스", "partial": true}),
        )
        .await;
    assert_eq!(patched.status, 200, "{}", patched.text());
    assert_eq!(patched.json()["id"], hh);
    assert_eq!(patched.json()["region_name"], Value::Null);
    assert_eq!(patched.json()["preferred_marts"], Value::Null);
    assert!(!patched.text().contains("해운대") && !patched.text().contains("홈플러스"));
    let mut tx = app.state.db.begin().await.unwrap();
    let row = tx
        .fetch_one(
            "SELECT region_name, preferred_marts FROM households WHERE id = $1",
            params![hh],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    assert_eq!(
        row.get::<Option<String>>("region_name").unwrap().as_deref(),
        Some(REGION)
    );
    assert_eq!(
        row.get::<Option<String>>("preferred_marts")
            .unwrap()
            .as_deref(),
        Some(MARTS)
    );
    // 형식이 틀린 요청은 전과 같이 422 (아무것도 저장하지 않아도 검사는 한다)
    let bad = app
        .patch(
            &format!("/api/v1/households/{hh}/location-settings"),
            Some(&token),
            json!({"region_name": "x".repeat(101)}),
        )
        .await;
    assert_eq!(bad.status, 422, "{}", bad.text());
}
