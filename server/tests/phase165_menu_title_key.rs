//! Phase 165: 이름 키가 비는 메뉴(공백뿐)는 평가(`PUT .../feedback`)·요리 기록(`POST .../cooked`)을
//! 422 `MENU_TITLE_INVALID` 로 거절하고 아무것도 저장하지 않는다.

mod common;

use chrono::Duration;
use serde_json::json;

use common::TestApp;
use fridge_server::ai::schema::{AgentOutput, RecommendedMenu};
use fridge_server::params;
use fridge_server::routes::menu_preferences::{checked_menu_title_key, menu_title_key};
use fridge_server::time::utc_now;

fn menu_url(hh: i64, rid: i64, index: i64, tail: &str) -> String {
    format!("/api/v1/households/{hh}/menu-recommendations/{rid}/menus/{index}/{tail}")
}

/// 메뉴 0: 공백뿐인 이름, 1: 기호뿐인 이름, 2: 보통 이름.
async fn seed_recommendation(app: &TestApp, hh: i64, uid: i64) -> i64 {
    let out = AgentOutput::with_menus(
        "서울",
        vec![
            RecommendedMenu::new("   ", "s"),
            RecommendedMenu::new("!!!", "s"),
            RecommendedMenu::new("제육볶음", "s"),
        ],
    );
    let mut tx = app.state.db.begin().await.unwrap();
    let id = tx
        .insert_returning_id(
            "INSERT INTO menu_recommendations (household_id, requested_by, request_context_json, result_json, \
             model_name, created_at, status) VALUES ($1, $2, $3, $4, $5, $6, $7) RETURNING id",
            params![
                hh,
                uid,
                "{}",
                out.to_json_string(),
                "m",
                utc_now() - Duration::days(10),
                "SUCCEEDED"
            ],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    id
}

async fn count(app: &TestApp, table: &str, hh: i64) -> i64 {
    let mut tx = app.state.db.begin().await.unwrap();
    let n = tx
        .scalar_i64(
            &format!("SELECT COUNT(*) FROM {table} WHERE household_id = $1"),
            params![hh],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    n
}

#[test]
fn title_key_helper_rejects_only_empty_keys() {
    assert_eq!(menu_title_key("  \t ").1, "");
    let err = checked_menu_title_key("   ").unwrap_err();
    assert_eq!(err.code, "MENU_TITLE_INVALID");
    assert_eq!(err.status.as_u16(), 422);
    assert!(checked_menu_title_key("").is_err());
    // 기호뿐이면 정규화 키는 비지만 접은 키로 남는다 (거절하지 않음)
    assert_eq!(checked_menu_title_key("!!!").unwrap().1, "!!!");
    assert_eq!(
        checked_menu_title_key(" 제육 볶음 ").unwrap(),
        ("제육 볶음".to_string(), "제육볶음".to_string())
    );
}

#[tokio::test]
async fn blank_title_feedback_and_cooked_return_422_and_store_nothing() {
    let app = TestApp::new().await;
    let (uid, token) = app.seed_user("민수", None).await;
    let hh = app.seed_household(uid, "우리집").await;
    let rid = seed_recommendation(&app, hh, uid).await;

    for rating in [json!({"rating": "LIKE"}), json!({"rating": null})] {
        let r = app
            .put(&menu_url(hh, rid, 0, "feedback"), Some(&token), rating)
            .await;
        assert_eq!(r.status, 422, "{}", r.text());
        assert_eq!(r.error_code(), "MENU_TITLE_INVALID");
    }
    let r = app
        .post_empty(&menu_url(hh, rid, 0, "cooked"), Some(&token))
        .await;
    assert_eq!(r.status, 422, "{}", r.text());
    assert_eq!(r.error_code(), "MENU_TITLE_INVALID");
    assert_eq!(count(&app, "menu_feedback", hh).await, 0);
    assert_eq!(count(&app, "menu_cooked_events", hh).await, 0);

    // 기호뿐인 이름·보통 이름은 그대로 저장
    for index in [1, 2] {
        let r = app
            .put(
                &menu_url(hh, rid, index, "feedback"),
                Some(&token),
                json!({"rating": "DISLIKE"}),
            )
            .await;
        assert_eq!(r.status, 200, "{}", r.text());
        let r = app
            .post_empty(&menu_url(hh, rid, index, "cooked"), Some(&token))
            .await;
        assert_eq!(r.status, 201, "{}", r.text());
    }
    assert_eq!(count(&app, "menu_feedback", hh).await, 2);
    assert_eq!(count(&app, "menu_cooked_events", hh).await, 2);
}
