//! Phase 258 — 좌표를 저장하지 않는다 + 옛 기록의 좌표를 지우는 운영 명령(`scrub-location-data`).
//!
//! 1. 좌표를 보낸 추천 요청: 추천 행의 어느 칸에도, 활동 기록에도 좌표·`GPS` 가 없다. 작업은 메모리의 요청으로
//!    돌므로 지역 이름은 전과 같다(비동기 작업·재시작 정리 포함).
//! 2. `scrub-location-data`: 미리보기는 세기만 하고, `--apply` 는 정해진 값만 지운다(다른 내용은 그대로). 두 번째
//!    실행은 바꿀 것이 없고, 읽은 뒤 바뀐 행·진행 중인 행·읽을 수 없는 행은 건드리지 않는다.
//!    Phase 263: 지우는 종류가 늘었다 — 가구의 동네·단골 마트(`households.region_name`·`preferred_marts` → NULL),
//!    옛 추천 결과의 가격 정보(가격 후보 → `[]`, 예상 비용 → `null`, `route.price_lookup` 삭제)와 지역 이름
//!    (`resolved_region` → `대한민국`), 요청 조건의 직접 적은 지역(`region_override` → `null`), 추천 활동 기록의
//!    지역 이름. 출력에는 좌표·지역 이름·가게 이름·단골 마트 글이 없다(글자 수·개수만).

mod ai_support;
mod common;

use axum::http::Method;
use regex::Regex;
use serde_json::{Value, json};

use ai_support::*;
use common::TestApp;
use fridge_server::admin_scrub::{
    ScrubReport, Target, apply_changes, plan_activity_logs, plan_households, plan_recommendations,
    scrub_location_data, scrub_location_data_with,
};
use fridge_server::ai::schema::AgentOutput;
use fridge_server::config::Settings;
use fridge_server::params;
use fridge_server::services::activity::python_json_dumps;
use fridge_server::time::utc_now;

const REGION: &str = "경기도 고양시 탄현동";
const LABEL: &str = "경기도 고양시 탄현동 (GPS 37.6912, 126.7654)";
const LABEL_ONLY: &str = "GPS (37.6912, 126.7654)";

/// 글 어디에도 좌표·`GPS` 가 없어야 한다.
fn assert_no_coordinates(what: &str, text: &str) {
    assert!(!text.to_lowercase().contains("gps"), "{what}: {text}");
    assert_no_coordinate_digits(what, text);
}

/// 좌표 숫자가 없어야 한다(`GPS` 글자는 있어도 된다 — 가린 예시).
fn assert_no_coordinate_digits(what: &str, text: &str) {
    // 시각의 초(`12:00:37.69…`)와 헷갈리지 않게 앞 글자가 숫자·`:` 가 아닌 것만 본다
    let coordinate = Regex::new(r"(^|[^0-9:])(37\.69|126\.76)").unwrap();
    assert!(!coordinate.is_match(text), "{what}: {text}");
}

fn base(s: &mut Settings) {
    s.rate_limit_enabled = false;
    s.ai_menu_daily_limit_per_household = 20;
}

/// 가구(지역 있음/없음) + 품목 → (token, hh, uid)
async fn seed(app: &TestApp, region: Option<&str>) -> (String, i64, i64) {
    let (uid, token) = app.seed_user("좌표", None).await;
    let hh = app.seed_household(uid, "좌표집").await;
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
    ] {
        add_item(app, hh, uid, name, days, category).await;
    }
    (token, hh, uid)
}

/// 추천 행의 모든 칸을 글로 이어 붙인 것(어느 칸에도 좌표가 없는지 보려고).
async fn whole_recommendation_row(app: &TestApp, id: i64) -> String {
    let mut tx = app.state.db.begin().await.unwrap();
    let row = tx
        .fetch_one(
            "SELECT * FROM menu_recommendations WHERE id = $1",
            params![id],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    let names: Vec<String> = row.columns().map(String::from).collect();
    assert!(names.iter().any(|n| n == "request_context_json"));
    assert!(names.iter().any(|n| n == "trace_json"));
    names
        .iter()
        .map(|name| format!("{name}={:?}", row.raw(name).unwrap()))
        .collect::<Vec<_>>()
        .join("\n")
}

async fn text_of(app: &TestApp, sql: &str, id: i64) -> String {
    let mut tx = app.state.db.begin().await.unwrap();
    let row = tx.fetch_one(sql, params![id]).await.unwrap();
    tx.commit().await.unwrap();
    row.get("v").unwrap()
}

async fn result_json(app: &TestApp, id: i64) -> String {
    text_of(
        app,
        "SELECT result_json AS v FROM menu_recommendations WHERE id = $1",
        id,
    )
    .await
}

async fn context_json(app: &TestApp, id: i64) -> String {
    text_of(
        app,
        "SELECT request_context_json AS v FROM menu_recommendations WHERE id = $1",
        id,
    )
    .await
}

async fn detail_json(app: &TestApp, id: i64) -> String {
    text_of(
        app,
        "SELECT detail_json AS v FROM activity_logs WHERE id = $1",
        id,
    )
    .await
}

// ---------------------------------------------------------------------------
// 1. 좌표를 저장하지 않는다
// ---------------------------------------------------------------------------

#[tokio::test]
async fn request_with_coordinates_stores_no_coordinates_anywhere() {
    for region in [Some(REGION), None] {
        let app = TestApp::with_settings(base).await;
        let (token, hh, _) = seed(&app, region).await;
        let r = app
            .request(
                Method::POST,
                &menu_url(hh),
                Some(&token),
                Some(json!({"servings": 3, "max_cook_minutes": 25, "latitude": 37.691_234, "longitude": 126.765_432})),
                &[],
            )
            .await;
        assert_eq!(r.status, 201, "{}", r.text());
        let response = r.json();
        assert_eq!(response["status"], "SUCCEEDED");
        // Phase 261: 동네 기능을 없앴다 — 가구 지역이 있든 없든 지역 칸은 고정 값
        assert_eq!(response["resolved_region"], "대한민국");
        assert!(!r.text().contains("탄현"), "{}", r.text());
        // 요청 조건은 그대로 돌려준다(저장된 조건에서 읽는다)
        assert_eq!(response["request_conditions"]["servings"], 3);
        assert_eq!(response["request_conditions"]["max_cook_minutes"], 25);
        assert_no_coordinates("response", &r.text());
        let id = response["id"].as_i64().unwrap();

        let row = whole_recommendation_row(&app, id).await;
        assert_no_coordinates("menu_recommendations row", &row);
        let context: Value = serde_json::from_str(&context_json(&app, id).await).unwrap();
        // 키는 그대로, 좌표 값만 null
        assert_eq!(
            context,
            json!({
                "servings": 3, "max_cook_minutes": 25, "style_preference": null,
                "exclude_ingredients": [], "prioritize_expiring": true, "selected_item_ids": [],
                "fridge_only": false, "provider_preference": "auto", "latitude": null,
                "longitude": null, "region_override": null,
            })
        );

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
            assert_no_coordinates("activity log", &detail.unwrap_or_default());
        }
        // 새로 저장한 추천·활동 기록에는 정리할 것이 없다(조건 검색에 걸리는 행도 없다). 이 테스트가 DB 에 직접
        // 넣어 둔 가구 지역만 정리 대상이다(Phase 263).
        let report = scrub_location_data(&app.state.db, false).await.unwrap();
        assert_eq!(report.scanned_recommendations, 0, "{report:?}");
        assert_eq!(report.scanned_activity_logs, 0, "{report:?}");
        assert_eq!(
            report.total_to_change(),
            u64::from(region.is_some()),
            "{report:?}"
        );
        assert_eq!(
            report.household_region.to_change,
            u64::from(region.is_some())
        );
    }
}

#[tokio::test]
async fn async_job_and_restart_cleanup_work_without_stored_coordinates() {
    let app = TestApp::with_settings(base).await;
    let (token, hh, _) = seed(&app, Some(REGION)).await;
    let r = app
        .request(
            Method::POST,
            &format!("{}?async_mode=true", menu_url(hh)),
            Some(&token),
            Some(json!({"servings": 2, "latitude": 37.691_234, "longitude": 126.765_432})),
            &[],
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    assert_no_coordinates("async response", &r.text());
    let id = r.json()["id"].as_i64().unwrap();
    // 진행 중 자리 행에도 좌표가 없다
    assert_no_coordinates("running row context", &context_json(&app, id).await);
    let url = format!("{}/{id}", menu_url(hh));
    let mut done = Value::Null;
    for _ in 0..200 {
        let got = app.get(&url, Some(&token)).await;
        assert_eq!(got.status, 200);
        done = got.json();
        if done["status"] != "RUNNING" {
            break;
        }
        tokio::time::sleep(std::time::Duration::from_millis(25)).await;
    }
    assert_eq!(done["status"], "SUCCEEDED", "{done}");
    // Phase 261: 지역 칸은 고정 값(가구 지역을 읽지 않는다)
    assert_eq!(done["resolved_region"], "대한민국");
    assert_no_coordinates("finished row", &whole_recommendation_row(&app, id).await);

    // 재시작 정리: 진행 중으로 남은 행을 실패로 바꾼다(저장된 조건을 다시 읽어 돌리지 않는다)
    exec(
        &app,
        "UPDATE menu_recommendations SET status = 'RUNNING' WHERE id = $1",
        params![id],
    )
    .await;
    let n = fridge_server::routes::menu_recommendations::fail_interrupted_jobs_on_startup(
        &app.state.db,
    )
    .await
    .unwrap();
    assert_eq!(n, 1);
    let got = app.get(&url, Some(&token)).await.json();
    assert_eq!(got["status"], "FAILED");
    assert_eq!(got["request_conditions"]["servings"], 2);
}

// ---------------------------------------------------------------------------
// 2. 옛 기록 정리 (Phase 263: 동네·단골 마트, 가격 정보, 지역 이름까지)
// ---------------------------------------------------------------------------

const MARTS: &str = "이마트 탄현점,쿠팡";
const OVERRIDE: &str = "일산서구 탄현동";
/// 출력·정리된 행 어디에도 남으면 안 되는 글(지역·가게·지점·가격 후보의 칸 이름·가격 표시).
const PERSONAL: [&str; 11] = [
    "탄현",
    "고양",
    "일산",
    "이마트",
    "쿠팡",
    "GS25",
    "해운대",
    "price_krw",
    "store_name",
    "2,980원",
    "3,100원",
];

fn assert_no_personal_text(what: &str, text: &str) {
    for word in PERSONAL {
        assert!(!text.contains(word), "{what}: `{word}` in {text}");
    }
    assert_no_coordinate_digits(what, text);
}

/// 옛 결과 꼴(지역 이름표 + 매장 이름·가격 후보 + 예상 비용 + 가격 조사 상태).
fn old_result(label: &str) -> Value {
    json!({
        "resolved_region": label,
        "fridge_only": false,
        "selected_item_ids": [3, 1],
        "selected_item_names": [],
        "fallback_notice": null,
        "menus": [{
            "title": "김치찌개",
            "summary": "얼큰한 찌개",
            "cook_minutes": 20,
            "score": 0.5,
            "missing_ingredients": [
                {
                    "name": "대파 1.5단",
                    "required_amount": "1단",
                    "category": "FRESH",
                    "nearby_mart_options": [
                        {"channel": "NEARBY_MART", "store_name": format!("이마트 ({label})"),
                         "product_name": "흙대파", "price_krw": 2980, "price_display": "2,980원", "note": null},
                        {"channel": "CONVENIENCE_STORE", "store_name": "GS25", "product_name": "대파",
                         "price_krw": 2200, "price_display": "2,200원"},
                    ],
                    "online_shopping_options": [
                        {"channel": "ONLINE_SHOPPING", "store_name": "쿠팡", "product_name": "대파 500g",
                         "price_krw": 3100, "price_display": "3,100원", "url": "https://example.com/a?b=37.5"},
                    ],
                },
                {"name": "두부", "required_amount": "1모", "category": "FRESH",
                 "nearby_mart_options": [], "online_shopping_options": []},
            ],
            "estimated_missing_cost_nearby_krw": 2200,
            "estimated_missing_cost_online_krw": 3100,
        }],
        "route": {"tier": "standard", "reason": "레시피 검색 후 생성", "decided_by": "rules", "price_lookup": "done"},
    })
}

/// [`old_result`] 를 정리한 뒤의 꼴(다른 내용은 그대로).
fn scrubbed_result() -> Value {
    json!({
        "resolved_region": "대한민국",
        "fridge_only": false,
        "selected_item_ids": [3, 1],
        "selected_item_names": [],
        "fallback_notice": null,
        "menus": [{
            "title": "김치찌개",
            "summary": "얼큰한 찌개",
            "cook_minutes": 20,
            "score": 0.5,
            "missing_ingredients": [
                {"name": "대파 1.5단", "required_amount": "1단", "category": "FRESH",
                 "nearby_mart_options": [], "online_shopping_options": []},
                {"name": "두부", "required_amount": "1모", "category": "FRESH",
                 "nearby_mart_options": [], "online_shopping_options": []},
            ],
            "estimated_missing_cost_nearby_krw": null,
            "estimated_missing_cost_online_krw": null,
        }],
        "route": {"tier": "standard", "reason": "레시피 검색 후 생성", "decided_by": "rules"},
    })
}

fn old_context(with_coordinates: bool, region_override: Option<&str>) -> Value {
    json!({
        "servings": 2, "max_cook_minutes": null, "style_preference": null, "exclude_ingredients": ["오이"],
        "prioritize_expiring": true, "selected_item_ids": [], "fridge_only": false,
        "provider_preference": "auto",
        "latitude": if with_coordinates { json!(37.691_234) } else { Value::Null },
        "longitude": if with_coordinates { json!(126.765_432) } else { Value::Null },
        "region_override": region_override,
    })
}

async fn insert_rec(
    app: &TestApp,
    hh: i64,
    uid: i64,
    context: &str,
    result: &str,
    status: Option<&str>,
) -> i64 {
    let mut tx = app.state.db.begin().await.unwrap();
    let id = tx
        .insert_returning_id(
            "INSERT INTO menu_recommendations (household_id, requested_by, request_context_json, result_json, \
             model_name, created_at, status, progress_stage) VALUES ($1, $2, $3, $4, $5, $6, $7, $8) RETURNING id",
            params![hh, uid, context, result, "stub", utc_now(), status.map(String::from), "완료"],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    id
}

async fn insert_log(app: &TestApp, hh: i64, uid: i64, entity_type: &str, detail: &str) -> i64 {
    let mut tx = app.state.db.begin().await.unwrap();
    let id = tx
        .insert_returning_id(
            "INSERT INTO activity_logs (household_id, actor_user_id, entity_type, entity_id, action_type, \
             detail_json, created_at) VALUES ($1, $2, $3, $4, $5, $6, $7) RETURNING id",
            params![hh, uid, entity_type, 1i64, "CREATED", detail, utc_now()],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    id
}

async fn household_settings(app: &TestApp, hh: i64) -> (Option<String>, Option<String>) {
    let mut tx = app.state.db.begin().await.unwrap();
    let row = tx
        .fetch_one(
            "SELECT region_name, preferred_marts FROM households WHERE id = $1",
            params![hh],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    (
        row.get("region_name").unwrap(),
        row.get("preferred_marts").unwrap(),
    )
}

struct Seeded {
    token: String,
    /// 동네 + 단골 마트가 있는 가구(추천 행들의 가구)
    hh: i64,
    /// 단골 마트만 있는 가구
    marts_only: i64,
    /// 두 칸 모두 없는 가구
    plain: i64,
    /// 지역 있는 이름표 + 가격 + 좌표·직접 적은 지역 (간격 없는 형식 결과)
    labelled: i64,
    /// 좌표만 있는 이름표 (실패한 추천의 자리 결과)
    label_only: i64,
    /// 지역은 이미 `대한민국` 이고 가격만 남은 결과 (`python_json_dumps` 형식)
    priced: i64,
    /// 지금 서버가 쓰는 꼴(정리할 것이 없다)
    clean: i64,
    unparsable: i64,
    running: i64,
    /// 좌표 이름표가 든 추천 활동 기록
    log: i64,
    /// 지역 이름만 든 추천 활동 기록
    region_log: i64,
    clean_log: i64,
    other_log: i64,
}

async fn seed_old_rows(app: &TestApp) -> Seeded {
    let (token, hh, uid) = seed(app, Some(REGION)).await;
    exec(
        app,
        "UPDATE households SET preferred_marts = $1 WHERE id = $2",
        params![MARTS, hh],
    )
    .await;
    let marts_only = app.seed_household(uid, "마트만").await;
    exec(
        app,
        "UPDATE households SET preferred_marts = $1 WHERE id = $2",
        params!["GS25", marts_only],
    )
    .await;
    let plain = app.seed_household(uid, "빈집").await;

    let with_coords = python_json_dumps(&old_context(true, Some(OVERRIDE)));
    let without = python_json_dumps(&old_context(false, None));
    let labelled = insert_rec(
        app,
        hh,
        uid,
        &with_coords,
        &old_result(LABEL).to_string(),
        Some("SUCCEEDED"),
    )
    .await;
    let label_only = insert_rec(
        app,
        hh,
        uid,
        &without,
        &json!({"resolved_region": LABEL_ONLY, "fridge_only": false, "selected_item_ids": [],
                "selected_item_names": [], "fallback_notice": null, "menus": []})
        .to_string(),
        Some("FAILED"),
    )
    .await;
    let priced = insert_rec(
        app,
        hh,
        uid,
        &without,
        &python_json_dumps(&old_result("대한민국")),
        Some("SUCCEEDED"),
    )
    .await;
    // 지금 서버가 쓰는 꼴: 가격 칸은 빈 목록·null, 지역은 고정 값
    let clean_output = AgentOutput::from_value(&scrubbed_result()).unwrap();
    let clean = insert_rec(
        app,
        hh,
        uid,
        &without,
        &clean_output.to_json_string(),
        Some("SUCCEEDED"),
    )
    .await;
    let unparsable = insert_rec(
        app,
        hh,
        uid,
        "{\"latitude\": 37.691234, oops",
        &format!("{{\"resolved_region\": \"{LABEL}\", oops"),
        Some("FAILED"),
    )
    .await;
    let running = insert_rec(
        app,
        hh,
        uid,
        &with_coords,
        &old_result(LABEL).to_string(),
        Some("RUNNING"),
    )
    .await;
    let log = insert_log(
        app,
        hh,
        uid,
        "MENU_RECOMMENDATION",
        &python_json_dumps(&json!({
            "model_name": "stub", "menu_titles": ["김치찌개"], "resolved_region": LABEL,
            "fridge_only": false, "selected_item_count": 0, "provider_preference": "auto",
        })),
    )
    .await;
    let region_log = insert_log(
        app,
        hh,
        uid,
        "MENU_RECOMMENDATION",
        &python_json_dumps(&json!({"model_name": "stub", "resolved_region": REGION})),
    )
    .await;
    let clean_log = insert_log(
        app,
        hh,
        uid,
        "MENU_RECOMMENDATION",
        &python_json_dumps(&json!({"model_name": "stub", "resolved_region": "대한민국"})),
    )
    .await;
    // 추천 기록이 아닌 활동 기록은 살펴보지 않는다
    let other_log = insert_log(
        app,
        hh,
        uid,
        "ITEM",
        &python_json_dumps(&json!({"name": format!("메모 {LABEL}")})),
    )
    .await;
    Seeded {
        token,
        hh,
        marts_only,
        plain,
        labelled,
        label_only,
        priced,
        clean,
        unparsable,
        running,
        log,
        region_log,
        clean_log,
        other_log,
    }
}

/// 정리 대상 칸을 모두 그대로 읽는다(바뀌지 않았는지 비교용).
async fn snapshot(app: &TestApp) -> Vec<String> {
    let mut tx = app.state.db.begin().await.unwrap();
    let mut out = Vec::new();
    for row in tx
        .fetch_all(
            "SELECT id, region_name, preferred_marts FROM households ORDER BY id",
            params![],
        )
        .await
        .unwrap()
    {
        out.push(format!(
            "household {} {:?} {:?}",
            row.get::<i64>("id").unwrap(),
            row.get::<Option<String>>("region_name").unwrap(),
            row.get::<Option<String>>("preferred_marts").unwrap(),
        ));
    }
    for row in tx
        .fetch_all(
            "SELECT id, result_json, request_context_json, status FROM menu_recommendations ORDER BY id",
            params![],
        )
        .await
        .unwrap()
    {
        out.push(format!(
            "rec {} {} {} {:?}",
            row.get::<i64>("id").unwrap(),
            row.get::<String>("result_json").unwrap(),
            row.get::<String>("request_context_json").unwrap(),
            row.get::<Option<String>>("status").unwrap(),
        ));
    }
    for row in tx
        .fetch_all(
            "SELECT id, detail_json FROM activity_logs ORDER BY id",
            params![],
        )
        .await
        .unwrap()
    {
        out.push(format!(
            "log {} {:?}",
            row.get::<i64>("id").unwrap(),
            row.get::<Option<String>>("detail_json").unwrap(),
        ));
    }
    tx.commit().await.unwrap();
    out
}

/// [`seed_old_rows`] 뒤의 종류별 개수.
fn assert_counts(report: &ScrubReport) {
    // 조건 검색에 걸린 행만 읽는다: 깨끗한 추천·깨끗한 활동 기록·설정 없는 가구는 읽지도 않는다
    assert_eq!(report.scanned_households, 2);
    assert_eq!(report.scanned_recommendations, 5);
    assert_eq!(report.scanned_activity_logs, 2);
    assert_eq!(report.skipped_running, 1);
    // 가구 설정
    assert_eq!(report.household_region.to_change, 1);
    assert_eq!(report.household_marts.to_change, 2);
    // 추천 결과: labelled(지역·가격·문자열), label_only(지역), priced(가격)
    assert_eq!(report.result_json.to_change, 3);
    assert_eq!(report.result_region_rows, 2);
    assert_eq!(report.result_price_rows, 2);
    assert_eq!(report.result_price_options, 6);
    assert_eq!(report.result_cost_fields, 4);
    // 가격 후보를 비운 뒤라 좌표가 든 문자열(매장 이름)은 따로 남지 않는다
    assert_eq!(report.result_other_strings, 0);
    assert_eq!(report.result_json.unparsable, 1);
    // 요청 조건: labelled(좌표 + 직접 적은 지역)
    assert_eq!(report.request_context_json.to_change, 1);
    assert_eq!(report.request_coordinate_rows, 1);
    assert_eq!(report.request_region_rows, 1);
    assert_eq!(report.request_context_json.unparsable, 1);
    // 활동 기록: 이름표 + 지역 이름
    assert_eq!(report.activity_detail_json.to_change, 2);
    assert_eq!(report.activity_region_rows, 2);
    assert_eq!(report.activity_detail_json.unparsable, 0);
    assert_eq!(report.total_to_change(), 9);
    for target in Target::ALL {
        let c = report.column(target);
        assert_eq!((c.reformatted, c.leftover), (0, 0), "{target:?}");
    }
}

#[tokio::test]
async fn dry_run_counts_per_category_and_prints_no_personal_text() {
    let app = TestApp::new().await;
    seed_old_rows(&app).await;
    let before = snapshot(&app).await;
    for _ in 0..2 {
        let report = scrub_location_data(&app.state.db, false).await.unwrap();
        assert!(!report.applied);
        assert_counts(&report);
        assert_eq!(report.total_changed(), 0);
        // 아무것도 쓰지 않았다
        assert_eq!(snapshot(&app).await, before);
        let output = report.lines().join("\n");
        assert!(output.contains("미리보기"), "{output}");
        for line in [
            "- households.region_name: 바꿀 1행",
            "- households.preferred_marts: 바꿀 2행",
            "- menu_recommendations.result_json: 바꿀 3행 (지역 이름 2행, 가격 정보 2행 — 가격 후보 6개·예상 비용 4칸, 좌표가 든 그 밖의 문자열 0개), 읽을 수 없는 JSON 1행",
            "- menu_recommendations.request_context_json: 바꿀 1행 (좌표 1행, 직접 적은 지역 1행), 읽을 수 없는 JSON 1행",
            "- activity_logs.detail_json: 바꿀 2행 (지역 이름 2행), 읽을 수 없는 JSON 0행",
            "- 진행 중(RUNNING)이라 건너뛴 추천: 1건",
            "BACKUP_TAG=_prescrub bash scripts/backup_db.sh",
            "--apply",
        ] {
            assert!(output.contains(line), "`{line}` not in\n{output}");
        }
        // 예시: 글자 수·개수만(지역 이름·단골 마트·가게 이름·좌표·가격을 그대로 싣지 않는다)
        let label_chars = LABEL.chars().count();
        for example in [
            "동네 값 (11자), 단골 마트 값 (10자)".to_string(),
            "단골 마트 값 (4자)".to_string(),
            format!("지역 이름 ({label_chars}자), 가격 후보 3개, 예상 비용 2칸"),
            "직접 적은 지역 (8자), 좌표 2칸".to_string(),
        ] {
            assert!(output.contains(&example), "`{example}` not in\n{output}");
        }
        assert_no_personal_text("dry-run output", &output);
        assert!(!output.to_lowercase().contains("gps"), "{output}");
        assert!(report.examples.len() <= 4 * fridge_server::admin_scrub::MAX_EXAMPLES);
    }
}

#[tokio::test]
async fn apply_cleans_exactly_the_listed_values_and_is_idempotent() {
    let app = TestApp::new().await;
    let ids = seed_old_rows(&app).await;
    let before = snapshot(&app).await;
    // 정리 전의 API 응답(읽는 길은 이미 가격·지역을 비워 돌려준다)
    let list_url = format!("{}?limit=50", menu_url(ids.hh));
    let api_before = app.get(&list_url, Some(&ids.token)).await;
    assert_eq!(api_before.status, 200, "{}", api_before.text());
    assert_no_personal_text("API before scrub", &api_before.text());

    // 묶음 크기 2: 여러 묶음에 걸쳐도 같은 결과
    let report = scrub_location_data_with(&app.state.db, true, 2)
        .await
        .unwrap();
    assert!(report.applied);
    assert_counts(&report);
    assert_eq!(report.household_region.changed, 1);
    assert_eq!(report.household_marts.changed, 2);
    assert_eq!(report.result_json.changed, 3);
    assert_eq!(report.request_context_json.changed, 1);
    assert_eq!(report.activity_detail_json.changed, 2);
    assert_eq!(report.total_changed(), 9);
    for target in Target::ALL {
        assert_eq!(report.column(target).skipped_changed, 0, "{target:?}");
    }
    let output = report.lines().join("\n");
    assert!(output.contains("실행했습니다"), "{output}");
    assert_no_personal_text("apply output", &output);

    // 가구 설정: 값이 있던 칸만 NULL 로
    assert_eq!(household_settings(&app, ids.hh).await, (None, None));
    assert_eq!(household_settings(&app, ids.marts_only).await, (None, None));
    assert_eq!(household_settings(&app, ids.plain).await, (None, None));

    // 추천 결과: 지역·가격만 바뀌고 다른 내용·저장 형식은 그대로
    assert_eq!(
        result_json(&app, ids.labelled).await,
        scrubbed_result().to_string()
    );
    assert_eq!(
        result_json(&app, ids.priced).await,
        python_json_dumps(&scrubbed_result())
    );
    assert_eq!(
        result_json(&app, ids.label_only).await,
        json!({"resolved_region": "대한민국", "fridge_only": false, "selected_item_ids": [],
               "selected_item_names": [], "fallback_notice": null, "menus": []})
        .to_string()
    );
    // 요청 조건: 좌표·직접 적은 지역만 null (형식 그대로)
    assert_eq!(
        context_json(&app, ids.labelled).await,
        python_json_dumps(&old_context(false, None))
    );
    // 활동 기록
    assert_eq!(
        detail_json(&app, ids.log).await,
        python_json_dumps(&json!({
            "model_name": "stub", "menu_titles": ["김치찌개"], "resolved_region": "대한민국",
            "fridge_only": false, "selected_item_count": 0, "provider_preference": "auto",
        }))
    );
    assert_eq!(
        detail_json(&app, ids.region_log).await,
        python_json_dumps(&json!({"model_name": "stub", "resolved_region": "대한민국"}))
    );

    // 건드리지 않은 행: 깨끗한 행, 읽을 수 없는 행, 진행 중인 행, 추천이 아닌 활동 기록
    let after = snapshot(&app).await;
    assert_eq!(after.len(), before.len());
    let untouched = |id: i64, kind: &str| {
        let prefix = format!("{kind} {id} ");
        let find = |rows: &[String]| rows.iter().find(|r| r.starts_with(&prefix)).cloned();
        assert_eq!(find(&after), find(&before), "{kind} {id}");
    };
    for id in [ids.clean, ids.unparsable, ids.running] {
        untouched(id, "rec");
    }
    for id in [ids.clean_log, ids.other_log] {
        untouched(id, "log");
    }
    // 정리한 행에는 지역·가게·가격·좌표가 남지 않았다
    for id in [ids.labelled, ids.label_only, ids.priced] {
        let row = whole_recommendation_row(&app, id).await;
        assert_no_personal_text("scrubbed row", &row);
        assert_no_coordinates("scrubbed row", &row);
    }

    // 정리한 값은 API 가 돌려주던 값과 같다 — 응답이 글자 하나 달라지지 않는다
    let api_after = app.get(&list_url, Some(&ids.token)).await;
    assert_eq!(api_after.text(), api_before.text());

    // 두 번째·세 번째 실행: 바꿀 것이 없다(조건 검색에는 읽을 수 없는 행·진행 중인 행만 걸린다)
    for apply in [true, false, true] {
        let again = scrub_location_data_with(&app.state.db, apply, 2)
            .await
            .unwrap();
        assert_eq!(again.total_to_change(), 0, "{again:?}");
        assert_eq!(again.total_changed(), 0);
        assert_eq!(again.scanned_households, 0);
        assert_eq!(again.scanned_recommendations, 2);
        assert_eq!(again.scanned_activity_logs, 0);
        assert_eq!(again.skipped_running, 1);
        assert_eq!(again.result_json.unparsable, 1);
        assert!(again.examples.is_empty());
        assert!(again.lines().join("\n").contains("바꿀 것이 없습니다."));
        assert_eq!(snapshot(&app).await, after);
    }
}

#[tokio::test]
async fn rows_changed_between_read_and_write_are_skipped_not_clobbered() {
    let app = TestApp::new().await;
    let ids = seed_old_rows(&app).await;
    let mut report = ScrubReport {
        applied: true,
        ..Default::default()
    };
    let household_plan = plan_households(&app.state.db, 0, 200, &mut report)
        .await
        .unwrap();
    assert_eq!(household_plan.changes.len(), 3);
    let plan = plan_recommendations(&app.state.db, 0, 200, &mut report)
        .await
        .unwrap();
    assert_eq!(plan.changes.len(), 4);
    let log_plan = plan_activity_logs(&app.state.db, 0, 200, &mut report)
        .await
        .unwrap();
    assert_eq!(log_plan.changes.len(), 2);
    assert!(
        log_plan
            .changes
            .iter()
            .all(|c| c.target == Target::ActivityDetail)
    );

    // 읽은 뒤: 가구의 동네가 바뀌고(예전 서버가 아직 돌고 있을 때), 한 행의 결과가 바뀌고, 다른 행은 진행 중이
    // 되고, 활동 기록도 바뀐다
    exec(
        &app,
        "UPDATE households SET region_name = $1 WHERE id = $2",
        params!["부산 해운대구", ids.hh],
    )
    .await;
    let rewritten = json!({"resolved_region": "부산 해운대구", "menus": []}).to_string();
    exec(
        &app,
        "UPDATE menu_recommendations SET result_json = $1 WHERE id = $2",
        params![&rewritten, ids.labelled],
    )
    .await;
    exec(
        &app,
        "UPDATE menu_recommendations SET status = 'RUNNING' WHERE id = $1",
        params![ids.label_only],
    )
    .await;
    let new_detail = "{\"resolved_region\": \"부산 해운대구\"}";
    exec(
        &app,
        "UPDATE activity_logs SET detail_json = $1 WHERE id = $2",
        params![new_detail, ids.log],
    )
    .await;

    for changes in [&household_plan.changes, &plan.changes, &log_plan.changes] {
        apply_changes(&app.state.db, changes, &mut report)
            .await
            .unwrap();
    }
    // 가구: 바뀐 동네는 쓰지 않았고(다음 실행이 지운다), 단골 마트 둘은 지웠다
    assert_eq!(report.household_region.changed, 0);
    assert_eq!(report.household_region.skipped_changed, 1);
    assert_eq!(report.household_marts.changed, 2);
    assert_eq!(
        household_settings(&app, ids.hh).await,
        (Some("부산 해운대구".to_string()), None)
    );
    // 결과: 바뀐 행·진행 중이 된 행은 쓰지 않았고, 가격만 남아 있던 행은 썼다
    assert_eq!(report.result_json.changed, 1);
    assert_eq!(report.result_json.skipped_changed, 2);
    assert_eq!(report.request_context_json.changed, 1);
    assert_eq!(report.request_context_json.skipped_changed, 0);
    assert_eq!(report.activity_detail_json.changed, 1);
    assert_eq!(report.activity_detail_json.skipped_changed, 1);
    assert_eq!(result_json(&app, ids.labelled).await, rewritten);
    assert!(result_json(&app, ids.label_only).await.contains(LABEL_ONLY));
    assert_eq!(detail_json(&app, ids.log).await, new_detail);
    assert_no_coordinates("context", &context_json(&app, ids.labelled).await);
    let output = report.lines().join("\n");
    assert!(output.contains("그사이 바뀌어 건너뜀 2행"), "{output}");
    assert_no_personal_text("output", &output);

    // 다음 실행이 남은 것을 마저 지운다(진행 중인 행만 남는다)
    let next = scrub_location_data(&app.state.db, true).await.unwrap();
    assert_eq!(next.household_region.changed, 1);
    assert_eq!(next.result_json.changed, 1);
    assert_eq!(next.activity_detail_json.changed, 1);
    assert_eq!(next.skipped_running, 2);
    assert_eq!(household_settings(&app, ids.hh).await, (None, None));
    assert_no_personal_text("rewritten row", &result_json(&app, ids.labelled).await);
}

#[tokio::test]
async fn clean_database_costs_one_filtered_query_per_table_and_changes_nothing() {
    // 지금 서버가 만든 기록만 있는 DB: 조건 검색에 걸리는 행이 없어 한 행도 읽지 않는다
    let app = TestApp::with_settings(base).await;
    let (token, hh, _) = seed(&app, None).await;
    for body in [
        json!({"servings": 2}),
        json!({"servings": 3, "fridge_only": true}),
        json!({"servings": 2, "latitude": 37.691_234, "longitude": 126.765_432, "region_override": "탄현동"}),
    ] {
        let r = app.post(&menu_url(hh), Some(&token), body).await;
        assert_eq!(r.status, 201, "{}", r.text());
    }
    let before = snapshot(&app).await;
    assert!(before.iter().filter(|r| r.starts_with("rec ")).count() >= 3);
    assert!(before.iter().any(|r| r.starts_with("log ")));
    for apply in [false, true] {
        let report = scrub_location_data(&app.state.db, apply).await.unwrap();
        assert_eq!(
            (
                report.scanned_households,
                report.scanned_recommendations,
                report.scanned_activity_logs
            ),
            (0, 0, 0),
            "{report:?}"
        );
        assert_eq!(report.total_to_change(), 0);
        assert_eq!(report.total_changed(), 0);
        let output = report.lines().join("\n");
        assert!(output.contains("바꿀 것이 없습니다."), "{output}");
        assert!(!output.contains("backup_db.sh"), "{output}");
        assert_eq!(snapshot(&app).await, before);
    }
}

#[tokio::test]
async fn odd_formats_are_kept_valid_and_reported() {
    let app = TestApp::new().await;
    let (_, hh, uid) = seed(&app, None).await;
    // 옛 서버가 쓴 형식(숫자 표기·간격이 다름) + 이름표 형식과 다른 좌표 꼴 + 목록이 아닌 가격 칸
    let odd = format!(
        "{{ \"resolved_region\": \"{LABEL}\",\n  \"n\": 1.50, \"note\": \"GPS: 37.69, 126.76 근처\", \"memo\": \"창고 ({LABEL})\",\n  \"menus\": [ {{ \"title\": \"국\", \"missing_ingredients\": [ {{ \"name\": \"무\", \"nearby_mart_options\": \"이마트\", \"online_shopping_options\": [ ] }} ] }} ] }}"
    );
    let id = insert_rec(&app, hh, uid, "[]", &odd, Some("SUCCEEDED")).await;
    let report = scrub_location_data(&app.state.db, true).await.unwrap();
    assert_eq!(report.result_json.changed, 1);
    assert_eq!(report.result_json.reformatted, 1);
    assert_eq!(report.result_json.leftover, 1);
    assert_eq!(report.result_other_strings, 1);
    assert_eq!(report.result_price_options, 1);
    assert_eq!(report.request_context_json.to_change, 0);
    let stored: Value = serde_json::from_str(&result_json(&app, id).await).unwrap();
    assert_eq!(
        stored,
        json!({"resolved_region": "대한민국", "n": 1.5, "note": "GPS: 37.69, 126.76 근처",
               "memo": format!("창고 ({REGION})"),
               "menus": [{"title": "국", "missing_ingredients": [
                   {"name": "무", "nearby_mart_options": [], "online_shopping_options": []}]}]})
    );
    let output = report.lines().join("\n");
    assert!(
        output.contains("고치지 않은 좌표 꼴이 남은 행 1"),
        "{output}"
    );
    assert!(output.contains("표기가 바뀔 수 있는 행 1"), "{output}");
    // 두 번째 실행은 바꿀 것이 없다(고치지 않은 좌표 꼴이 든 행은 계속 걸리지만 그대로 둔다)
    let again = scrub_location_data(&app.state.db, true).await.unwrap();
    assert_eq!(again.total_to_change(), 0);
    assert_eq!(again.result_json.leftover, 1);
}

// ---------------------------------------------------------------------------
// 3. Phase 265: 옛 검색 한도 안내 문구(가격 링크 언급) → 지금 문구
// ---------------------------------------------------------------------------

#[tokio::test]
async fn old_search_notice_is_rewritten_counted_and_idempotent() {
    use fridge_server::admin_scrub::{OLD_NOTICE_MARKER, OLD_SEARCH_EXHAUSTED_NOTICES};
    use fridge_server::ai::quota::SEARCH_EXHAUSTED_NOTICE;

    let old_notice = OLD_SEARCH_EXHAUSTED_NOTICES[0];
    let result = |notice: &str| {
        json!({"resolved_region": "대한민국", "fridge_only": false, "selected_item_ids": [],
               "selected_item_names": [], "fallback_notice": notice,
               "menus": [{"title": "김치찌개", "summary": "얼큰한 찌개", "missing_ingredients": [],
                          "estimated_missing_cost_nearby_krw": null, "estimated_missing_cost_online_krw": null}]})
    };
    let app = TestApp::new().await;
    let (_, hh, uid) = seed(&app, None).await;
    let context = python_json_dumps(&old_context(false, None));
    // 옛 문구만(간격 없는 형식), 다른 안내와 이어 붙은 옛 문구(`python_json_dumps` 형식)
    let compact = insert_rec(
        &app,
        hh,
        uid,
        &context,
        &result(old_notice).to_string(),
        Some("SUCCEEDED"),
    )
    .await;
    let merged_old = format!("고른 재료가 부족해 다른 재료도 썼어요. {old_notice}");
    let merged = insert_rec(
        &app,
        hh,
        uid,
        &context,
        &python_json_dumps(&result(&merged_old)),
        Some("FAILED"),
    )
    .await;
    // 지금 문구(정리할 것이 없다 — 조건 검색에도 걸리지 않는다)
    let current = insert_rec(
        &app,
        hh,
        uid,
        &context,
        &result(SEARCH_EXHAUSTED_NOTICE).to_string(),
        Some("SUCCEEDED"),
    )
    .await;
    // 같은 글이 아닌 비슷한 글(조건 검색에는 걸리지만 그대로 둔다), 진행 중인 행
    let similar = insert_rec(
        &app,
        hh,
        uid,
        &context,
        &result("레시피·가격 링크는 참고만 하세요.").to_string(),
        Some("SUCCEEDED"),
    )
    .await;
    let running = insert_rec(
        &app,
        hh,
        uid,
        &context,
        &result(old_notice).to_string(),
        Some("RUNNING"),
    )
    .await;
    let before = snapshot(&app).await;

    // 미리보기: 세기만
    let preview = scrub_location_data(&app.state.db, false).await.unwrap();
    assert_eq!(preview.scanned_recommendations, 4, "{preview:?}");
    assert_eq!(preview.skipped_running, 1);
    assert_eq!(preview.result_json.to_change, 2);
    assert_eq!(preview.result_notice_rows, 2);
    assert_eq!(
        (preview.result_region_rows, preview.result_price_rows),
        (0, 0)
    );
    assert_eq!(preview.total_to_change(), 2);
    let output = preview.lines().join("\n");
    assert!(
        output.contains("옛 검색 한도 안내 문구(가격 링크 언급)를 지금 문구로 바꿀 행: 2"),
        "{output}"
    );
    assert!(output.contains("backup_db.sh"), "{output}");
    assert!(!output.contains("바꿀 것이 없습니다."), "{output}");
    assert_eq!(snapshot(&app).await, before);

    // 적용: 그 글만 바뀌고 저장 형식·다른 내용은 그대로
    let report = scrub_location_data_with(&app.state.db, true, 1)
        .await
        .unwrap();
    assert_eq!(report.result_json.changed, 2);
    assert_eq!(report.result_notice_rows, 2);
    assert!(report.lines().join("\n").contains("지금 문구로 바꾼 행: 2"));
    assert_eq!(
        result_json(&app, compact).await,
        result(SEARCH_EXHAUSTED_NOTICE).to_string()
    );
    assert_eq!(
        result_json(&app, merged).await,
        python_json_dumps(&result(&format!(
            "고른 재료가 부족해 다른 재료도 썼어요. {SEARCH_EXHAUSTED_NOTICE}"
        )))
    );
    for id in [compact, merged] {
        assert!(!result_json(&app, id).await.contains(OLD_NOTICE_MARKER));
    }
    let after = snapshot(&app).await;
    for id in [current, similar, running] {
        let prefix = format!("rec {id} ");
        let find = |rows: &[String]| rows.iter().find(|r| r.starts_with(&prefix)).cloned();
        assert_eq!(find(&after), find(&before), "rec {id}");
    }

    // 다시 실행: 바꿀 것이 없다(비슷한 글·진행 중인 행만 조건 검색에 걸린다)
    for apply in [true, false] {
        let again = scrub_location_data(&app.state.db, apply).await.unwrap();
        assert_eq!(again.total_to_change(), 0, "{again:?}");
        assert_eq!(again.result_notice_rows, 0);
        assert_eq!(again.scanned_recommendations, 2);
        let output = again.lines().join("\n");
        assert!(output.contains("바꿀 것이 없습니다."), "{output}");
        assert!(!output.contains("옛 검색 한도 안내 문구"), "{output}");
        assert_eq!(snapshot(&app).await, after);
    }
}

/// Phase 265: 중복 방지 키 표에는 동네·단골 마트·가격 글이 든 응답이 저장되지 않는다 — 정리 도구가 그 표를
/// 건드리지 않아도 되는 근거. 저장 경로가 늘어 이 테스트가 깨지면 정리 도구도 같이 본다.
#[test]
fn idempotency_cache_never_stores_location_or_recommendation_responses() {
    use fridge_server::idempotency::IDEMPOTENT_ROUTES;
    for route in IDEMPOTENT_ROUTES {
        assert!(!route.contains("location-settings"), "{route}");
        assert!(
            !route.ends_with("/menu-recommendations")
                && !route.ends_with("/menu-recommendations/jobs"),
            "{route}"
        );
        // 가구 자체(동네·단골 마트 칸이 든 응답)를 만드는·고치는 경로도 없다
        assert!(route.starts_with("/households/{household_id}/"), "{route}");
    }
    // Phase 270: 메뉴 하나 바꾸기·후보에서 직접 고르기(추천 응답 — 지역·가격 글은 Phase 261·263 부터 없다)
    assert_eq!(IDEMPOTENT_ROUTES.len(), 11);
}
