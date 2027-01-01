//! Phase 258 — 좌표를 저장하지 않는다 + 옛 기록의 좌표를 지우는 운영 명령(`scrub-location-data`).
//!
//! 1. 좌표를 보낸 추천 요청: 추천 행의 어느 칸에도, 활동 기록에도 좌표·`GPS` 가 없다. 작업은 메모리의 요청으로
//!    돌므로 지역 이름은 전과 같다(비동기 작업·재시작 정리 포함).
//! 2. `scrub-location-data`: 미리보기는 세기만 하고, `--apply` 는 좌표만 지운다(다른 내용은 그대로). 두 번째 실행은
//!    바꿀 것이 없고, 읽은 뒤 바뀐 행·진행 중인 행·읽을 수 없는 행은 건드리지 않는다.

mod ai_support;
mod common;

use axum::http::Method;
use regex::Regex;
use serde_json::{Value, json};

use ai_support::*;
use common::TestApp;
use fridge_server::admin_scrub::{
    ScrubReport, Target, apply_changes, plan_activity_logs, plan_recommendations,
    scrub_location_data, scrub_location_data_with,
};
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
    s.daiso_mcp_enabled = false;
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
        // 새로 저장한 기록에는 정리할 것이 없다
        let report = scrub_location_data(&app.state.db, false).await.unwrap();
        assert_eq!(report.total_to_change(), 0, "{report:?}");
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
// 2. 옛 기록 정리
// ---------------------------------------------------------------------------

/// 옛 결과 꼴(지역 이름표 + 샘플 매장 이름).
fn old_result(label: &str) -> Value {
    json!({
        "resolved_region": label,
        "fridge_only": false,
        "selected_item_ids": [3, 1],
        "menus": [{
            "title": "김치찌개",
            "cook_minutes": 20,
            "score": 0.5,
            "missing_ingredients": [{
                "name": "대파 1.5단",
                "nearby_mart_options": [
                    {"store_name": format!("이마트 ({label})"), "price_krw": 2980, "note": null},
                ],
                "online_shopping_options": [
                    {"store_name": "쿠팡", "price_krw": 3100, "url": "https://example.com/a?b=37.5"},
                ],
            }],
        }],
        "route": {"tier": "fast"},
    })
}

fn old_context(with_coordinates: bool) -> Value {
    json!({
        "servings": 2, "max_cook_minutes": null, "style_preference": null, "exclude_ingredients": ["오이"],
        "prioritize_expiring": true, "selected_item_ids": [], "fridge_only": false,
        "provider_preference": "auto",
        "latitude": if with_coordinates { json!(37.691_234) } else { Value::Null },
        "longitude": if with_coordinates { json!(126.765_432) } else { Value::Null },
        "region_override": null,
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

struct Seeded {
    /// 지역 있는 이름표 + 매장 이름 + 좌표 조건 (간격 없는 형식 결과)
    labelled: i64,
    /// 좌표만 있는 이름표 (실패한 추천의 자리 결과)
    label_only: i64,
    clean: i64,
    unparsable: i64,
    running: i64,
    log: i64,
    clean_log: i64,
    other_log: i64,
}

async fn seed_old_rows(app: &TestApp) -> Seeded {
    let (_, hh, uid) = seed(app, Some(REGION)).await;
    let with_coords = python_json_dumps(&old_context(true));
    let without = python_json_dumps(&old_context(false));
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
        &old_result(LABEL_ONLY).to_string(),
        Some("FAILED"),
    )
    .await;
    let clean = insert_rec(
        app,
        hh,
        uid,
        &without,
        &old_result(REGION).to_string(),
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
    let clean_log = insert_log(
        app,
        hh,
        uid,
        "MENU_RECOMMENDATION",
        &python_json_dumps(&json!({"model_name": "stub", "resolved_region": REGION})),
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
        labelled,
        label_only,
        clean,
        unparsable,
        running,
        log,
        clean_log,
        other_log,
    }
}

/// 모든 행의 세 칸을 그대로 읽는다(바뀌지 않았는지 비교용).
async fn snapshot(app: &TestApp) -> Vec<String> {
    let mut tx = app.state.db.begin().await.unwrap();
    let mut out = Vec::new();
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

fn assert_counts(report: &ScrubReport) {
    assert_eq!(report.scanned_recommendations, 5);
    assert_eq!(report.scanned_activity_logs, 2);
    assert_eq!(report.skipped_running, 1);
    assert_eq!(report.result_json.to_change, 2);
    assert_eq!(report.result_region_rows, 2);
    assert_eq!(report.result_other_strings, 2);
    assert_eq!(report.result_json.unparsable, 1);
    assert_eq!(report.request_context_json.to_change, 1);
    assert_eq!(report.request_context_json.unparsable, 1);
    assert_eq!(report.activity_detail_json.to_change, 1);
    assert_eq!(report.activity_detail_json.unparsable, 0);
    assert_eq!(report.total_to_change(), 4);
    for column in [
        &report.result_json,
        &report.request_context_json,
        &report.activity_detail_json,
    ] {
        assert_eq!(column.reformatted, 0);
        assert_eq!(column.leftover, 0);
    }
}

#[tokio::test]
async fn dry_run_counts_and_masks_without_writing() {
    let app = TestApp::new().await;
    let ids = seed_old_rows(&app).await;
    let before = snapshot(&app).await;

    let report = scrub_location_data(&app.state.db, false).await.unwrap();
    assert!(!report.applied);
    assert_counts(&report);
    assert_eq!(report.total_changed(), 0);
    assert_eq!(snapshot(&app).await, before, "dry run must not write");

    let output = report.lines().join("\n");
    assert_no_coordinate_digits("dry-run output", &output);
    assert!(output.contains("미리보기"), "{output}");
    assert!(
        output.contains("menu_recommendations.result_json: 바꿀 2행 (지역 이름 2행, 그 밖의 문자열 2개), 읽을 수 없는 JSON 1행"),
        "{output}"
    );
    assert!(
        output
            .contains("menu_recommendations.request_context_json: 바꿀 1행, 읽을 수 없는 JSON 1행"),
        "{output}"
    );
    assert!(
        output.contains("activity_logs.detail_json: 바꿀 1행, 읽을 수 없는 JSON 0행"),
        "{output}"
    );
    assert!(
        output.contains("진행 중(RUNNING)이라 건너뛴 추천: 1건"),
        "{output}"
    );
    // 가린 예시
    assert!(
        output.contains(&format!(
            "[result_json.resolved_region] id {}: {REGION} (GPS ##.####, ###.####)",
            ids.labelled
        )),
        "{output}"
    );
    assert!(
        output.contains(&format!(
            "[result_json.resolved_region] id {}: GPS (##.####, ###.####)",
            ids.label_only
        )),
        "{output}"
    );
    assert!(
        output.contains(&format!(
            "id {}: 이마트 ({REGION} (GPS ##.####, ###.####))",
            ids.labelled
        )),
        "{output}"
    );
    assert!(
        output.contains(&format!(
            "[request_context_json] id {}: \"latitude\": ##.######, \"longitude\": ###.######",
            ids.labelled
        )),
        "{output}"
    );
    assert!(
        output.contains(&format!(
            "[activity_logs.detail_json] id {}: {REGION} (GPS ##.####, ###.####)",
            ids.log
        )),
        "{output}"
    );
    assert!(
        output.contains("BACKUP_TAG=_prescrub bash scripts/backup_db.sh"),
        "{output}"
    );
    assert!(output.contains("--apply"), "{output}");
}

#[tokio::test]
async fn apply_cleans_exactly_the_coordinates_and_is_idempotent() {
    let app = TestApp::new().await;
    let ids = seed_old_rows(&app).await;
    let before = snapshot(&app).await;

    // 묶음 크기 2: 여러 묶음에 걸쳐도 같다
    let report = scrub_location_data_with(&app.state.db, true, 2)
        .await
        .unwrap();
    assert!(report.applied);
    assert_counts(&report);
    assert_eq!(report.result_json.changed, 2);
    assert_eq!(report.request_context_json.changed, 1);
    assert_eq!(report.activity_detail_json.changed, 1);
    assert_eq!(report.total_changed(), 4);
    assert_eq!(report.result_json.skipped_changed, 0);
    let output = report.lines().join("\n");
    assert_no_coordinate_digits("apply output", &output);
    assert!(
        output.contains("menu_recommendations.result_json: 바꾼 2행"),
        "{output}"
    );
    assert!(output.contains("그사이 바뀌어 건너뜀 0행"), "{output}");

    // 지역 있는 이름표: 지역 이름·매장 이름에서 좌표만 빠지고 나머지는 글자까지 같다(간격 없는 형식 그대로)
    let mut expected = old_result(REGION);
    assert_eq!(result_json(&app, ids.labelled).await, expected.to_string());
    assert_eq!(
        expected["menus"][0]["missing_ingredients"][0]["nearby_mart_options"][0]["store_name"],
        format!("이마트 ({REGION})")
    );
    // 좌표만 있던 이름표 → `대한민국`
    expected = old_result("대한민국");
    assert_eq!(
        result_json(&app, ids.label_only).await,
        expected.to_string()
    );
    // 요청 조건: 좌표 값만 null (저장 형식 그대로)
    assert_eq!(
        context_json(&app, ids.labelled).await,
        python_json_dumps(&old_context(false))
    );
    // 활동 기록
    assert_eq!(
        serde_json::from_str::<Value>(&detail_json(&app, ids.log).await).unwrap(),
        json!({
            "model_name": "stub", "menu_titles": ["김치찌개"], "resolved_region": REGION,
            "fridge_only": false, "selected_item_count": 0, "provider_preference": "auto",
        })
    );

    // 건드리지 않은 행: 깨끗한 행·읽을 수 없는 행·진행 중인 행·추천 기록이 아닌 활동 기록
    let after = snapshot(&app).await;
    assert_eq!(after.len(), before.len());
    let untouched = [
        format!("rec {} ", ids.clean),
        format!("rec {} ", ids.unparsable),
        format!("rec {} ", ids.running),
        format!("log {} ", ids.clean_log),
        format!("log {} ", ids.other_log),
    ];
    let mut changed_rows = 0;
    for (old, new) in before.iter().zip(&after) {
        if untouched.iter().any(|prefix| old.starts_with(prefix)) {
            assert_eq!(old, new);
        } else {
            assert_ne!(old, new);
            assert_no_coordinates("cleaned row", new);
            changed_rows += 1;
        }
    }
    assert_eq!(changed_rows, 3);
    assert!(result_json(&app, ids.running).await.contains(LABEL));
    assert!(context_json(&app, ids.running).await.contains("37.691234"));

    // 두 번째 실행: 바꿀 것이 없다
    for apply in [false, true] {
        let again = scrub_location_data(&app.state.db, apply).await.unwrap();
        assert_eq!(again.total_to_change(), 0, "{again:?}");
        assert_eq!(again.total_changed(), 0);
        assert_eq!(again.skipped_running, 1);
        assert_eq!(again.result_json.unparsable, 1);
        assert!(again.examples.is_empty());
        if !apply {
            assert!(again.lines().join("\n").contains("바꿀 것이 없습니다."));
        }
    }
    assert_eq!(snapshot(&app).await, after);

    // API 로 읽어도 전과 같은 지역 이름이다
    // (진행 중이던 행이 끝난 뒤 다시 실행하면 그 행도 정리된다)
    exec(
        &app,
        "UPDATE menu_recommendations SET status = 'FAILED' WHERE id = $1",
        params![ids.running],
    )
    .await;
    let last = scrub_location_data(&app.state.db, true).await.unwrap();
    assert_eq!(last.skipped_running, 0);
    assert_eq!(last.result_json.changed, 1);
    assert_eq!(last.request_context_json.changed, 1);
    assert_no_coordinates("finished row", &result_json(&app, ids.running).await);
    assert_no_coordinates("finished row", &context_json(&app, ids.running).await);
}

#[tokio::test]
async fn rows_changed_between_read_and_write_are_skipped_not_clobbered() {
    let app = TestApp::new().await;
    let ids = seed_old_rows(&app).await;
    let mut report = ScrubReport {
        applied: true,
        ..Default::default()
    };
    let plan = plan_recommendations(&app.state.db, 0, 200, &mut report)
        .await
        .unwrap();
    assert_eq!(plan.changes.len(), 3);
    let log_plan = plan_activity_logs(&app.state.db, 0, 200, &mut report)
        .await
        .unwrap();
    assert_eq!(log_plan.changes.len(), 1);
    assert_eq!(log_plan.changes[0].target, Target::ActivityDetail);

    // 읽은 뒤: 한 행의 결과가 바뀌고, 다른 행은 진행 중이 되고, 활동 기록도 바뀐다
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

    apply_changes(&app.state.db, &plan.changes, &mut report)
        .await
        .unwrap();
    apply_changes(&app.state.db, &log_plan.changes, &mut report)
        .await
        .unwrap();
    // 결과 두 행은 쓰지 않았고(바뀜·진행 중), 요청 조건 한 행만 썼다
    assert_eq!(report.result_json.changed, 0);
    assert_eq!(report.result_json.skipped_changed, 2);
    assert_eq!(report.request_context_json.changed, 1);
    assert_eq!(report.request_context_json.skipped_changed, 0);
    assert_eq!(report.activity_detail_json.changed, 0);
    assert_eq!(report.activity_detail_json.skipped_changed, 1);
    assert_eq!(result_json(&app, ids.labelled).await, rewritten);
    assert!(result_json(&app, ids.label_only).await.contains(LABEL_ONLY));
    assert_eq!(detail_json(&app, ids.log).await, new_detail);
    assert_no_coordinates("context", &context_json(&app, ids.labelled).await);
    let output = report.lines().join("\n");
    assert!(output.contains("그사이 바뀌어 건너뜀 2행"), "{output}");
    assert_no_coordinate_digits("output", &output);
}

#[tokio::test]
async fn odd_formats_are_kept_valid_and_reported() {
    let app = TestApp::new().await;
    let (_, hh, uid) = seed(&app, Some(REGION)).await;
    // 옛 서버가 쓴 형식(숫자 표기·간격이 다름) + 이름표 형식과 다른 좌표 꼴
    let odd = format!(
        "{{ \"resolved_region\": \"{LABEL}\",\n  \"n\": 1.50, \"note\": \"GPS: 37.69, 126.76 근처\" }}"
    );
    let id = insert_rec(&app, hh, uid, "[]", &odd, Some("SUCCEEDED")).await;
    let report = scrub_location_data(&app.state.db, true).await.unwrap();
    assert_eq!(report.result_json.changed, 1);
    assert_eq!(report.result_json.reformatted, 1);
    assert_eq!(report.result_json.leftover, 1);
    assert_eq!(report.request_context_json.to_change, 0);
    let stored: Value = serde_json::from_str(&result_json(&app, id).await).unwrap();
    assert_eq!(
        stored,
        json!({"resolved_region": REGION, "n": 1.5, "note": "GPS: 37.69, 126.76 근처"})
    );
    let output = report.lines().join("\n");
    assert!(
        output.contains("고치지 않은 좌표 꼴이 남은 행 1"),
        "{output}"
    );
    assert!(output.contains("표기가 바뀔 수 있는 행 1"), "{output}");
}
