//! Phase 116 — AI 부족 재료 장보기 추가에서 AI 가 만든 이름의 줄바꿈·탭은 공백으로 바꿔 저장한다
//! (Phase 109 이후 요청 전체가 `422` 이던 회귀). 직접 입력(`POST /shopping-items`)은 그대로 거절한다.

mod common;

use common::TestApp;
use fridge_server::params;
use serde_json::json;

fn app_settings(s: &mut fridge_server::config::Settings) {
    s.rate_limit_enabled = false;
}

/// 메뉴 추천 기록 한 건을 직접 만든다 (장보기 추가 대상).
async fn insert_recommendation(app: &TestApp, hh: i64) -> i64 {
    let mut tx = app.state.db.begin().await.unwrap();
    let uid = tx
        .scalar_i64(
            "SELECT user_id FROM household_members WHERE household_id = $1 ORDER BY user_id LIMIT 1",
            params![hh],
        )
        .await
        .unwrap();
    let id = tx
        .insert_returning_id(
            "INSERT INTO menu_recommendations (household_id, requested_by, request_context_json, result_json, model_name) \
             VALUES ($1, $2, '{}', '{}', 'stub') RETURNING id",
            params![hh, uid],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    id
}

#[tokio::test]
async fn ai_missing_ingredient_names_with_control_characters_are_sanitized() {
    let app = TestApp::with_settings(app_settings).await;
    let (t, hh) = app.setup_household().await;
    let rec = insert_recommendation(&app, hh).await;
    let url = format!("/api/v1/households/{hh}/menu-recommendations/{rec}/add-to-shopping");

    let r = app
        .post(
            &url,
            Some(&t),
            json!({"items": [
                {"name": "대파\n"},
                {"name": "두부\t\t(부침용)"},
                {"name": "애호박\r\n1개", "memo": "근처 마트\n2,000원"}
            ]}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    assert_eq!(r.json()["added_count"], 3, "{}", r.text());

    let list = app
        .get(&format!("/api/v1/households/{hh}/shopping-items"), Some(&t))
        .await
        .json();
    let mut names: Vec<String> = list
        .as_array()
        .unwrap()
        .iter()
        .map(|i| i["name"].as_str().unwrap().to_string())
        .collect();
    names.sort();
    assert_eq!(names, vec!["대파", "두부 (부침용)", "애호박 1개"]);
    // 여러 줄 메모는 Phase 109 규칙대로 줄바꿈을 유지한다
    let memo = list
        .as_array()
        .unwrap()
        .iter()
        .find(|i| i["name"] == "애호박 1개")
        .unwrap()["memo"]
        .clone();
    assert_eq!(memo, json!("근처 마트\n2,000원"));

    // 바꾼 뒤 이름이 같으면 이미 있는 품목으로 건너뛴다
    let again = app
        .post(&url, Some(&t), json!({"items": [{"name": "대파"}]}))
        .await;
    assert_eq!(again.status, 201, "{}", again.text());
    assert_eq!(again.json()["skipped_names"], json!(["대파"]));

    // 제어 문자만 있는 이름은 빈 값으로 거절
    let empty = app
        .post(&url, Some(&t), json!({"items": [{"name": "\n\t"}]}))
        .await;
    assert_eq!(empty.status, 422, "{}", empty.text());
    assert_eq!(
        empty.json()["detail"][0]["loc"],
        json!(["body", "items", 0, "name"])
    );

    // 단위는 AI 생성 값이 아니므로 그대로 거절, 직접 입력 이름도 그대로 거절
    let unit = app
        .post(
            &url,
            Some(&t),
            json!({"items": [{"name": "양파", "unit": "모\t묶음"}]}),
        )
        .await;
    assert_eq!(unit.status, 422, "{}", unit.text());
    assert_eq!(
        unit.json()["detail"][0]["loc"],
        json!(["body", "items", 0, "unit"])
    );
    let direct = app
        .post(
            &format!("/api/v1/households/{hh}/shopping-items"),
            Some(&t),
            json!({"name": "양\n파"}),
        )
        .await;
    assert_eq!(direct.status, 422, "{}", direct.text());
}
