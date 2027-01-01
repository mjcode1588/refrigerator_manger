//! Phase 164: 메뉴 평가(좋아요·별로예요) 저장(`PUT .../menus/{index}/feedback`)과 다음 추천 반영,
//! 추천 응답의 메뉴별 `feedback`, 보존 정리(365일), 마이그레이션 0020.

mod ai_support;
mod common;

use std::sync::Arc;

use chrono::Duration;
use serde_json::{Value, json};

use ai_support::*;
use common::TestApp;
use fridge_server::ai::agent::InventoryRow;
use fridge_server::ai::schema::{AgentOutput, MenuRecommendationRequest, RecommendedMenu};
use fridge_server::config::Settings;
use fridge_server::db::DbKind;
use fridge_server::params;
use fridge_server::routes::menu_preferences::load_menu_history;
use fridge_server::services::retention::cleanup_old_menu_feedback;
use fridge_server::time::utc_now;

fn stub_settings(s: &mut Settings) {
    s.ai_menu_mode = "stub".into();
    s.ai_menu_daily_limit_per_household = 20;
    s.rate_limit_enabled = false;
}

fn feedback_url(hh: i64, rid: i64, index: i64) -> String {
    format!("/api/v1/households/{hh}/menu-recommendations/{rid}/menus/{index}/feedback")
}

fn titles(body: &Value) -> Vec<String> {
    body["menus"]
        .as_array()
        .unwrap()
        .iter()
        .map(|m| m["title"].as_str().unwrap().to_string())
        .collect()
}

/// 계란말이(기타) · 김치찌개(국물) · 제육볶음(볶음) · 감자조림(조림)
fn four_menu_stub(_inv: &[InventoryRow], _req: &MenuRecommendationRequest) -> AgentOutput {
    // Phase 261: 지역 인자가 없다 — 샘플이 지역을 적어 내도 서버는 고정 값으로 덮어쓴다
    let region = "서울";
    AgentOutput::with_menus(
        region,
        ["계란말이", "김치찌개", "제육볶음", "감자조림"]
            .iter()
            .map(|t| RecommendedMenu {
                cook_minutes: Some(20),
                ..RecommendedMenu::new(t, "요약")
            })
            .collect(),
    )
}

async fn stub_app() -> TestApp {
    let mut app = TestApp::with_settings(stub_settings).await;
    let generator: Arc<fridge_server::ai::agent::StubGenerator> = Arc::new(four_menu_stub);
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

/// 이전 추천(10일 전, 반복 회피 기간 밖) 하나를 바로 넣는다 — 평가 대상.
async fn seed_old_recommendation(app: &TestApp, hh: i64, uid: i64, status: &str) -> i64 {
    let out = AgentOutput::with_menus(
        "서울",
        vec![
            RecommendedMenu::new("돼지고기 김치찌개", "s"),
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
                status
            ],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    id
}

async fn feedback_rows(app: &TestApp, hh: i64) -> Vec<(String, String)> {
    let mut tx = app.state.db.begin().await.unwrap();
    let rows = tx
        .fetch_all(
            "SELECT title_key, rating FROM menu_feedback WHERE household_id = $1 ORDER BY title_key",
            params![hh],
        )
        .await
        .unwrap()
        .iter()
        .map(|r| {
            (
                r.get::<String>("title_key").unwrap(),
                r.get::<String>("rating").unwrap(),
            )
        })
        .collect();
    tx.commit().await.unwrap();
    rows
}

#[tokio::test]
async fn put_feedback_like_dislike_clear_and_upsert() {
    let app = stub_app().await;
    let (uid, token) = app.seed_user("민수", None).await;
    let hh = app.seed_household(uid, "우리집").await;
    let (member, member_token) = app.seed_user("지민", None).await;
    app.seed_member(hh, member).await;
    let rid = seed_old_recommendation(&app, hh, uid, "SUCCEEDED").await;

    let r = app
        .put(
            &feedback_url(hh, rid, 0),
            Some(&token),
            json!({"rating": "LIKE"}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let body = r.json();
    assert_eq!(body["menu_title"], "돼지고기 김치찌개");
    assert_eq!(body["rating"], "LIKE");
    assert!(body["updated_at"].is_string());
    assert_eq!(
        feedback_rows(&app, hh).await,
        [("돼지고기김치찌개".to_string(), "LIKE".to_string())]
    );

    // 다른 구성원이 같은 메뉴를 별로예요 → 같은 행을 덮어쓴다
    let r = app
        .put(
            &feedback_url(hh, rid, 0),
            Some(&member_token),
            json!({"rating": "DISLIKE"}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    assert_eq!(r.json()["rating"], "DISLIKE");
    assert_eq!(
        feedback_rows(&app, hh).await,
        [("돼지고기김치찌개".to_string(), "DISLIKE".to_string())]
    );

    // 상세·목록 응답의 메뉴별 feedback
    let detail = app
        .get(
            &format!("/api/v1/households/{hh}/menu-recommendations/{rid}"),
            Some(&token),
        )
        .await
        .json();
    assert_eq!(detail["menus"][0]["feedback"], "DISLIKE");
    assert!(detail["menus"][1].get("feedback").is_none());
    let list = app
        .get(
            &format!("/api/v1/households/{hh}/menu-recommendations"),
            Some(&token),
        )
        .await
        .json();
    assert_eq!(list[0]["menus"][0]["feedback"], "DISLIKE");

    // null 은 취소 (행 삭제), 다시 null 이어도 200
    for _ in 0..2 {
        let r = app
            .put(
                &feedback_url(hh, rid, 0),
                Some(&token),
                json!({"rating": null}),
            )
            .await;
        assert_eq!(r.status, 200, "{}", r.text());
        assert_eq!(r.json()["rating"], Value::Null);
    }
    assert!(feedback_rows(&app, hh).await.is_empty());

    // 검증 오류
    for bad in [json!({}), json!({"rating": "LOVE"}), json!({"rating": 1})] {
        let r = app.put(&feedback_url(hh, rid, 1), Some(&token), bad).await;
        assert_eq!(r.status, 422, "{}", r.text());
    }
}

#[tokio::test]
async fn put_feedback_checks_access_status_and_index() {
    let app = stub_app().await;
    let (uid, token) = app.seed_user("민수", None).await;
    let hh = app.seed_household(uid, "우리집").await;
    let (other_uid, other_token) = app.seed_user("남", None).await;
    let other_hh = app.seed_household(other_uid, "남의집").await;
    let rid = seed_old_recommendation(&app, hh, uid, "SUCCEEDED").await;
    let like = json!({"rating": "LIKE"});

    let r = app
        .put(&feedback_url(hh, rid, 2), Some(&token), like.clone())
        .await;
    assert_eq!(r.status, 404);
    assert_eq!(r.error_code(), "MENU_NOT_FOUND");
    let r = app
        .put(&feedback_url(hh, rid + 1000, 0), Some(&token), like.clone())
        .await;
    assert_eq!(r.status, 404);
    assert_eq!(r.error_code(), "MENU_RECOMMENDATION_NOT_FOUND");
    // 다른 가구 경로로 남의 추천 → 404, 구성원이 아닌 가구 → 403, 로그인 없음 → 401
    let r = app
        .put(
            &feedback_url(other_hh, rid, 0),
            Some(&other_token),
            like.clone(),
        )
        .await;
    assert_eq!(r.status, 404);
    let r = app
        .put(&feedback_url(hh, rid, 0), Some(&other_token), like.clone())
        .await;
    assert_eq!(r.status, 403);
    let r = app.put(&feedback_url(hh, rid, 0), None, like.clone()).await;
    assert_eq!(r.status, 401);

    let failed = seed_old_recommendation(&app, hh, uid, "FAILED").await;
    let r = app
        .put(&feedback_url(hh, failed, 0), Some(&token), like.clone())
        .await;
    assert_eq!(r.status, 400);
    assert_eq!(r.error_code(), "MENU_RECOMMENDATION_NOT_SUCCEEDED");
    assert!(feedback_rows(&app, hh).await.is_empty());
}

#[tokio::test]
async fn disliked_menus_go_last_and_liked_types_break_ties() {
    let app = stub_app().await;
    let (uid, token) = app.seed_user("민수", None).await;
    let hh = app.seed_household(uid, "우리집").await;
    let rid = seed_old_recommendation(&app, hh, uid, "SUCCEEDED").await;

    // 기록이 없으면 stub 순서 그대로
    let body = app
        .post(&menu_url(hh), Some(&token), json!({}))
        .await
        .json();
    assert_eq!(
        titles(&body),
        ["계란말이", "김치찌개", "제육볶음", "감자조림"]
    );
    assert!(body["menus"][0].get("feedback").is_none());

    // 별로예요(돼지고기 김치찌개 ↔ 김치찌개 겹침) → 요리했어요보다 더 뒤, 좋아요(제육볶음 → 볶음) → 동점 앞으로
    for (index, rating) in [(0, "DISLIKE"), (1, "LIKE")] {
        let r = app
            .put(
                &feedback_url(hh, rid, index),
                Some(&token),
                json!({ "rating": rating }),
            )
            .await;
        assert_eq!(r.status, 200, "{}", r.text());
    }
    // 다음 추천이 읽는 가구 기록 (워커 요청 `disliked_menus`·`liked_dish_types` 와 같은 값)
    let mut tx = app.state.db.begin().await.unwrap();
    let history = load_menu_history(&mut tx, hh, None).await.unwrap();
    tx.commit().await.unwrap();
    assert_eq!(history.disliked_titles, ["돼지고기 김치찌개"]);
    assert_eq!(
        serde_json::to_value(&history.liked_dish_types).unwrap(),
        json!({"볶음": 1})
    );
    // 오늘 첫 추천의 계란말이(인덱스 0)를 요리했어요 → 등급 2
    let first_today = body["id"].as_i64().unwrap();
    let r = app
        .post_empty(
            &format!("/api/v1/households/{hh}/menu-recommendations/{first_today}/menus/0/cooked"),
            Some(&token),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    let body = app
        .post(&menu_url(hh), Some(&token), json!({}))
        .await
        .json();
    // 모두 최근 추천(등급 1) — 계란말이 요리(2), 김치찌개 별로예요(3). 등급 1 안에서 볶음(좋아요)이 앞
    assert_eq!(
        titles(&body),
        ["제육볶음", "감자조림", "계란말이", "김치찌개"]
    );
    assert_eq!(body["menus"][0]["feedback"], "LIKE");
    // 응답의 feedback 은 같은 이름 키만 (비슷한 이름 `돼지고기 김치찌개` 평가는 정렬에만 쓰임)
    assert!(body["menus"][3].get("feedback").is_none());
}

#[tokio::test]
async fn old_feedback_is_cleaned_after_retention() {
    let app = TestApp::new().await;
    let (uid, _token) = app.seed_user("민수", None).await;
    let hh = app.seed_household(uid, "우리집").await;
    for (days, title) in [(400, "오래된 메뉴"), (364, "남는 메뉴"), (0, "오늘 메뉴")] {
        let at = utc_now() - Duration::days(days);
        exec(
            &app,
            "INSERT INTO menu_feedback (household_id, recommendation_id, menu_index, menu_title, title_key, \
             dish_type, rating, rated_by, created_at, updated_at) VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10)",
            params![
                hh,
                None::<i64>,
                0i64,
                title,
                title.replace(' ', ""),
                None::<String>,
                "LIKE",
                uid,
                at,
                at
            ],
        )
        .await;
    }
    assert_eq!(
        cleanup_old_menu_feedback(&app.state.db, 0).await.unwrap(),
        0
    );
    assert_eq!(
        cleanup_old_menu_feedback(&app.state.db, 365).await.unwrap(),
        1
    );
    let mut tx = app.state.db.begin().await.unwrap();
    let left = tx
        .fetch_all(
            "SELECT menu_title FROM menu_feedback ORDER BY id",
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
async fn migration_0020_creates_table_and_indexes() {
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
        "menu_feedback",
        "ux_menu_feedback_title",
        "ix_menu_feedback_household_updated",
        "ix_menu_feedback_updated_at",
    ] {
        let row = tx.fetch_optional(sql, params![name]).await.unwrap();
        assert!(row.is_some(), "{name} is missing");
    }
    tx.commit().await.unwrap();
}
