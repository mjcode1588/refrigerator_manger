//! Phase 152: Phase 145~150 검토 수정 (서버) — `요리했어요` 동시 첫 기록(고유 위반 → 200),
//! 추천 응답의 `request_conditions`. (부족 재료 합계는 `phase146_langgraph_matching.rs`)

mod ai_support;
mod common;

use std::sync::Arc;

use serde_json::{Value, json};

use ai_support::*;
use common::TestApp;
use fridge_server::ai::agent::InventoryRow;
use fridge_server::ai::schema::{
    AgentOutput, AvailableIngredient, MenuRecommendationRequest, RecommendedMenu, RequestConditions,
};
use fridge_server::params;
use fridge_server::routes::menu_preferences::{NewCookedEvent, insert_cooked_event};
use fridge_server::time::today_kst;

fn stub(_inv: &[InventoryRow], _req: &MenuRecommendationRequest) -> AgentOutput {
    // Phase 261: 지역 인자가 없다 — 샘플이 지역을 적어 내도 서버는 고정 값으로 덮어쓴다
    let region = "서울";
    let menu = |title: &str, owned: &str| RecommendedMenu {
        available_ingredients: vec![AvailableIngredient::named(owned)],
        cook_minutes: Some(30),
        ..RecommendedMenu::new(title, "요약")
    };
    AgentOutput::with_menus(
        region,
        vec![menu("김치찌개", "김치"), menu("계란국", "계란")],
    )
}

async fn stub_app() -> TestApp {
    let mut app = TestApp::with_settings(|s| {
        s.ai_menu_mode = "stub".into();
        s.ai_menu_daily_limit_per_household = 10;
        s.rate_limit_enabled = false;
    })
    .await;
    let generator: Arc<fridge_server::ai::agent::StubGenerator> = Arc::new(stub);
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

fn cooked_url(hh: i64, rid: i64, index: i64) -> String {
    format!("/api/v1/households/{hh}/menu-recommendations/{rid}/menus/{index}/cooked")
}

// ---------------------------------------------------------------------------
// 요리했어요: 고유 위반 → 기존 기록을 200(already_recorded)으로
// ---------------------------------------------------------------------------

#[tokio::test]
async fn cooked_insert_unique_violation_returns_existing_record() {
    let app = stub_app().await;
    let (uid, token) = app.seed_user("민수", None).await;
    let hh = app.seed_household(uid, "우리집").await;
    let (member, _member_token) = app.seed_user("지민", None).await;
    app.seed_member(hh, member).await;
    let rec = recommend(&app, &token, hh, json!({})).await;
    let rid = rec["id"].as_i64().unwrap();

    let r = app.post_empty(&cooked_url(hh, rid, 0), Some(&token)).await;
    assert_eq!(r.status, 201, "{}", r.text());
    let first = r.json();

    // 다른 요청이 "없음"을 본 뒤 먼저 넣은 상황: 같은 키로 넣으면 고유 인덱스 위반
    let mut tx = app.state.db.begin().await.unwrap();
    let key: String = tx
        .fetch_one(
            "SELECT title_key FROM menu_cooked_events WHERE id = $1",
            params![first["id"].as_i64().unwrap()],
        )
        .await
        .unwrap()
        .get("title_key")
        .unwrap();
    tx.commit().await.unwrap();
    let event = NewCookedEvent {
        household_id: hh,
        recommendation_id: rid,
        menu_index: 0,
        menu_title: "김치찌개".into(),
        title_key: key,
        cooked_date: today_kst(),
        cooked_by: member,
    };
    let tx = app.state.db.begin().await.unwrap();
    let (created, resp) = insert_cooked_event(&app.state.db, tx, &event)
        .await
        .expect("unique violation is not a 500");
    assert!(!created);
    assert!(resp.already_recorded);
    assert_eq!(resp.id, first["id"].as_i64().unwrap());
    assert_eq!(resp.cooked_by, Some(uid)); // 처음 기록한 사람 그대로
    assert_eq!(
        count(&app, "SELECT COUNT(*) FROM menu_cooked_events").await,
        1
    );

    // 새 키면 그대로 넣는다(201 경로)
    let tx = app.state.db.begin().await.unwrap();
    let (created, resp) = insert_cooked_event(
        &app.state.db,
        tx,
        &NewCookedEvent {
            title_key: "계란국".into(),
            menu_title: "계란국".into(),
            menu_index: 1,
            ..event
        },
    )
    .await
    .unwrap();
    assert!(created && !resp.already_recorded);
    assert_eq!(resp.cooked_by, Some(member));
    assert_eq!(
        count(&app, "SELECT COUNT(*) FROM menu_cooked_events").await,
        2
    );
}

// ---------------------------------------------------------------------------
// request_conditions
// ---------------------------------------------------------------------------

#[tokio::test]
async fn recommendation_responses_include_request_conditions() {
    let app = stub_app().await;
    let (uid, token) = app.seed_user("민수", None).await;
    let hh = app.seed_household(uid, "우리집").await;
    let rec = recommend(
        &app,
        &token,
        hh,
        json!({"servings": 3, "max_cook_minutes": 20, "prioritize_expiring": false}),
    )
    .await;
    let expected = json!({
        "servings": 3,
        "max_cook_minutes": 20,
        "fridge_only": false,
        "prioritize_expiring": false,
    });
    assert_eq!(rec["request_conditions"], expected);
    let rid = rec["id"].as_i64().unwrap();

    let detail = app
        .get(&format!("{}/{rid}", menu_url(hh)), Some(&token))
        .await;
    assert_eq!(detail.status, 200);
    assert_eq!(detail.json()["request_conditions"], expected);

    let list = app.get(&menu_url(hh), Some(&token)).await;
    assert_eq!(list.status, 200);
    let list = list.json();
    let items = list.as_array().unwrap();
    let item = items.iter().find(|r| r["id"] == rid).unwrap();
    assert_eq!(item["request_conditions"], expected);

    // 기본값 요청: 제한 시간 없음 → null
    let rec2 = recommend(&app, &token, hh, json!({})).await;
    assert_eq!(
        rec2["request_conditions"],
        json!({"servings": 2, "max_cook_minutes": null, "fridge_only": false,
               "prioritize_expiring": true})
    );

    // 저장된 요청을 읽지 못하면 키 자체가 없다
    exec(
        &app,
        "UPDATE menu_recommendations SET request_context_json = $1 WHERE id = $2",
        params!["not json", rid],
    )
    .await;
    let detail = app
        .get(&format!("{}/{rid}", menu_url(hh)), Some(&token))
        .await
        .json();
    assert!(detail.get("request_conditions").is_none(), "{detail}");
}

#[test]
fn request_conditions_parse_stored_context() {
    let full = r#"{"servings": 4, "max_cook_minutes": 15, "fridge_only": true,
        "prioritize_expiring": false, "provider_preference": "auto"}"#;
    assert_eq!(
        RequestConditions::from_context_json(full),
        Some(RequestConditions {
            servings: 4,
            max_cook_minutes: Some(15),
            fridge_only: true,
            prioritize_expiring: false,
        })
    );
    // 예전 기록(키 없음) → 요청 기본값
    assert_eq!(
        RequestConditions::from_context_json(r#"{"servings": 2}"#),
        Some(RequestConditions {
            servings: 2,
            max_cook_minutes: None,
            fridge_only: false,
            prioritize_expiring: true,
        })
    );
    for bad in [
        "",
        "not json",
        "[]",
        "{}",
        r#"{"servings": "2"}"#,
        r#"{"servings": 2, "max_cook_minutes": "20"}"#,
        r#"{"servings": 2, "fridge_only": "yes"}"#,
    ] {
        assert_eq!(RequestConditions::from_context_json(bad), None, "{bad}");
    }
}
