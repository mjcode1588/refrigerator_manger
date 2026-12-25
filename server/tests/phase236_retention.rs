//! Phase 236: 끝난 AI 메뉴 추천 기록(`menu_recommendations`) 보존 정리.
//! 기간이 지난 `SUCCEEDED`·`FAILED` 만 지우고, 끝나지 않은 행·가구의 최근 50개·`좋아요` 평가가 가리키는 행은 남긴다.

mod common;

use chrono::Duration;

use common::TestApp;
use fridge_server::config::Settings;
use fridge_server::params;
use fridge_server::services::retention::{
    MENU_RECOMMENDATION_KEEP_RECENT_PER_HOUSEHOLD, RETENTION_DELETE_BATCH,
    cleanup_old_menu_recommendations, menu_recommendation_retention_days,
};
use fridge_server::time::utc_now;

/// (며칠 전, 몇 분 더 전, 상태, model_name 표식) 행들을 한 트랜잭션으로 넣는다.
async fn insert_recs(app: &TestApp, hh: i64, uid: i64, rows: &[(i64, i64, &str, String)]) {
    let mut tx = app.state.db.begin().await.unwrap();
    for (days, minutes, status, tag) in rows {
        tx.execute(
            "INSERT INTO menu_recommendations (household_id, requested_by, request_context_json, result_json, \
             model_name, created_at, status) VALUES ($1, $2, $3, $4, $5, $6, $7)",
            params![
                hh,
                uid,
                "{}",
                "{}",
                tag.clone(),
                utc_now() - Duration::days(*days) - Duration::minutes(*minutes),
                *status
            ],
        )
        .await
        .unwrap();
    }
    tx.commit().await.unwrap();
}

/// 가구의 최근 50개 자리를 채우는 오늘 추천.
async fn fill_recent_window(app: &TestApp, hh: i64, uid: i64) {
    let rows: Vec<(i64, i64, &str, String)> = (0..MENU_RECOMMENDATION_KEEP_RECENT_PER_HOUSEHOLD)
        .map(|i| (0, i, "SUCCEEDED", format!("recent-{i}")))
        .collect();
    insert_recs(app, hh, uid, &rows).await;
}

async fn rec_id(app: &TestApp, hh: i64, tag: &str) -> i64 {
    let mut tx = app.state.db.begin().await.unwrap();
    let id = tx
        .scalar_i64(
            "SELECT id FROM menu_recommendations WHERE household_id = $1 AND model_name = $2",
            params![hh, tag],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    id
}

/// 가구에 남은 행 표식 (`recent-*` 제외, 이름순).
async fn left_tags(app: &TestApp, hh: i64) -> Vec<String> {
    let mut tx = app.state.db.begin().await.unwrap();
    let out = tx
        .fetch_all(
            "SELECT model_name FROM menu_recommendations WHERE household_id = $1 \
             AND model_name NOT LIKE 'recent-%' ORDER BY model_name",
            params![hh],
        )
        .await
        .unwrap()
        .iter()
        .map(|r| r.get::<String>("model_name").unwrap())
        .collect();
    tx.commit().await.unwrap();
    out
}

async fn count_recs(app: &TestApp, hh: i64) -> i64 {
    let mut tx = app.state.db.begin().await.unwrap();
    let n = tx
        .scalar_i64(
            "SELECT COUNT(*) FROM menu_recommendations WHERE household_id = $1",
            params![hh],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    n
}

async fn insert_feedback(app: &TestApp, hh: i64, uid: i64, rid: i64, title: &str, rating: &str) {
    let now = utc_now();
    let mut tx = app.state.db.begin().await.unwrap();
    tx.execute(
        "INSERT INTO menu_feedback (household_id, recommendation_id, menu_index, menu_title, title_key, \
         dish_type, rating, rated_by, created_at, updated_at) VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10)",
        params![
            hh,
            rid,
            0i64,
            title,
            title,
            None::<String>,
            rating,
            uid,
            now,
            now
        ],
    )
    .await
    .unwrap();
    tx.commit().await.unwrap();
}

/// 평가 행의 (rating, recommendation_id) — 제목순.
async fn feedback_rows(app: &TestApp, hh: i64) -> Vec<(String, Option<i64>)> {
    let mut tx = app.state.db.begin().await.unwrap();
    let out = tx
        .fetch_all(
            "SELECT rating, recommendation_id FROM menu_feedback WHERE household_id = $1 ORDER BY menu_title",
            params![hh],
        )
        .await
        .unwrap()
        .iter()
        .map(|r| {
            (
                r.get::<String>("rating").unwrap(),
                r.get::<Option<i64>>("recommendation_id").unwrap(),
            )
        })
        .collect();
    tx.commit().await.unwrap();
    out
}

#[test]
fn default_is_off_and_minimum_is_30() {
    assert_eq!(Settings::default().menu_recommendation_retention_days, 0);
    assert_eq!(menu_recommendation_retention_days(0), 0);
    assert_eq!(menu_recommendation_retention_days(-3), 0);
    assert_eq!(menu_recommendation_retention_days(1), 30);
    assert_eq!(menu_recommendation_retention_days(30), 30);
    assert_eq!(menu_recommendation_retention_days(180), 180);
}

#[tokio::test]
async fn old_terminal_rows_are_deleted_and_others_kept() {
    let app = TestApp::new().await;
    let (uid, _token) = app.seed_user("민수", None).await;
    let hh = app.seed_household(uid, "우리집").await;
    fill_recent_window(&app, hh, uid).await;
    insert_recs(
        &app,
        hh,
        uid,
        &[
            (200, 0, "SUCCEEDED", "old-succeeded".into()),
            (200, 1, "FAILED", "old-failed".into()),
            (200, 2, "RUNNING", "old-running".into()),
            (179, 0, "SUCCEEDED", "in-retention".into()),
            (179, 1, "FAILED", "in-retention-failed".into()),
        ],
    )
    .await;

    // 0 이하면 끔
    assert_eq!(
        cleanup_old_menu_recommendations(&app.state.db, 0)
            .await
            .unwrap(),
        0
    );
    assert_eq!(
        cleanup_old_menu_recommendations(&app.state.db, 180)
            .await
            .unwrap(),
        2
    );
    assert_eq!(
        left_tags(&app, hh).await,
        ["in-retention", "in-retention-failed", "old-running"]
    );
    assert_eq!(
        count_recs(&app, hh).await,
        MENU_RECOMMENDATION_KEEP_RECENT_PER_HOUSEHOLD + 3
    );
    // 다시 돌려도 더 지우지 않는다
    assert_eq!(
        cleanup_old_menu_recommendations(&app.state.db, 180)
            .await
            .unwrap(),
        0
    );
}

#[tokio::test]
async fn rows_with_like_feedback_are_kept_and_references_survive() {
    let app = TestApp::new().await;
    let (uid, _token) = app.seed_user("민수", None).await;
    let hh = app.seed_household(uid, "우리집").await;
    fill_recent_window(&app, hh, uid).await;
    insert_recs(
        &app,
        hh,
        uid,
        &[
            (300, 0, "SUCCEEDED", "old-liked".into()),
            (300, 1, "SUCCEEDED", "old-disliked".into()),
            (300, 2, "SUCCEEDED", "old-cooked".into()),
        ],
    )
    .await;
    let liked = rec_id(&app, hh, "old-liked").await;
    let disliked = rec_id(&app, hh, "old-disliked").await;
    let cooked = rec_id(&app, hh, "old-cooked").await;
    insert_feedback(&app, hh, uid, liked, "가-좋아요", "LIKE").await;
    insert_feedback(&app, hh, uid, disliked, "나-별로예요", "DISLIKE").await;
    let now = utc_now();
    let mut tx = app.state.db.begin().await.unwrap();
    tx.execute(
        "INSERT INTO menu_cooked_events (household_id, recommendation_id, menu_index, menu_title, title_key, \
         cooked_date, cooked_by, cooked_at) VALUES ($1, $2, $3, $4, $5, $6, $7, $8)",
        params![
            hh,
            cooked,
            0i64,
            "계란말이",
            "계란말이",
            now.date_naive(),
            uid,
            now
        ],
    )
    .await
    .unwrap();
    tx.execute(
        "INSERT INTO ai_usage_logs (household_id, recommendation_id, provider, model_name, task_role, created_at) \
         VALUES ($1, $2, $3, $4, $5, $6)",
        params![hh, cooked, "openai", "m", "decision", now],
    )
    .await
    .unwrap();
    tx.commit().await.unwrap();

    assert_eq!(
        cleanup_old_menu_recommendations(&app.state.db, 180)
            .await
            .unwrap(),
        2
    );
    assert_eq!(left_tags(&app, hh).await, ["old-liked"]);
    // 평가·요리 기록·사용량 기록은 남고, 지워진 추천을 가리키던 값만 NULL
    assert_eq!(
        feedback_rows(&app, hh).await,
        [
            ("LIKE".to_string(), Some(liked)),
            ("DISLIKE".to_string(), None)
        ]
    );
    let mut tx = app.state.db.begin().await.unwrap();
    for table in ["menu_cooked_events", "ai_usage_logs"] {
        let row = tx
            .fetch_one(
                &format!(
                    "SELECT COUNT(*) AS n, COUNT(recommendation_id) AS linked FROM {table} WHERE household_id = $1"
                ),
                params![hh],
            )
            .await
            .unwrap();
        assert_eq!(row.get::<i64>("n").unwrap(), 1, "{table}");
        assert_eq!(row.get::<i64>("linked").unwrap(), 0, "{table}");
    }
    tx.commit().await.unwrap();

    // 좋아요를 취소(행 삭제)하면 다음 정리에서 지워진다
    let mut tx = app.state.db.begin().await.unwrap();
    tx.execute(
        "DELETE FROM menu_feedback WHERE household_id = $1 AND rating = 'LIKE'",
        params![hh],
    )
    .await
    .unwrap();
    tx.commit().await.unwrap();
    assert_eq!(
        cleanup_old_menu_recommendations(&app.state.db, 180)
            .await
            .unwrap(),
        1
    );
    assert!(left_tags(&app, hh).await.is_empty());
}

#[tokio::test]
async fn newest_fifty_per_household_are_kept_regardless_of_age() {
    let app = TestApp::new().await;
    let (uid, _token) = app.seed_user("민수", None).await;
    let quiet = app.seed_household(uid, "가끔 쓰는 집").await;
    let busy = app.seed_household(uid, "자주 쓰던 집").await;
    // 가끔 쓰는 집: 오래된 기록 3개뿐 → 목록에 보이는 범위라 모두 남는다
    insert_recs(
        &app,
        quiet,
        uid,
        &[
            (400, 0, "SUCCEEDED", "q-0".into()),
            (300, 0, "FAILED", "q-1".into()),
            (200, 0, "SUCCEEDED", "q-2".into()),
        ],
    )
    .await;
    // 자주 쓰던 집: 모두 오래된 53개 → 가장 오래된 3개만 지운다 (다른 가구의 행은 세지 않는다)
    let rows: Vec<(i64, i64, &str, String)> = (0..53)
        .map(|i| (200 + i, 0, "SUCCEEDED", format!("b-{i:02}")))
        .collect();
    insert_recs(&app, busy, uid, &rows).await;

    assert_eq!(
        cleanup_old_menu_recommendations(&app.state.db, 180)
            .await
            .unwrap(),
        3
    );
    assert_eq!(left_tags(&app, quiet).await, ["q-0", "q-1", "q-2"]);
    let left = left_tags(&app, busy).await;
    assert_eq!(left.len(), 50);
    assert_eq!(left.first().map(String::as_str), Some("b-00"));
    assert_eq!(left.last().map(String::as_str), Some("b-49"));
}

#[tokio::test]
async fn retention_below_minimum_is_raised_to_thirty_days() {
    let app = TestApp::new().await;
    let (uid, _token) = app.seed_user("민수", None).await;
    let hh = app.seed_household(uid, "우리집").await;
    fill_recent_window(&app, hh, uid).await;
    insert_recs(
        &app,
        hh,
        uid,
        &[
            (8, 0, "SUCCEEDED", "d08".into()),
            (29, 0, "SUCCEEDED", "d29".into()),
            (31, 0, "SUCCEEDED", "d31".into()),
        ],
    )
    .await;
    assert_eq!(
        cleanup_old_menu_recommendations(&app.state.db, 1)
            .await
            .unwrap(),
        1
    );
    assert_eq!(left_tags(&app, hh).await, ["d08", "d29"]);
}

#[tokio::test]
async fn more_than_one_batch_is_deleted_in_one_run() {
    let app = TestApp::new().await;
    let (uid, _token) = app.seed_user("민수", None).await;
    let hh = app.seed_household(uid, "우리집").await;
    fill_recent_window(&app, hh, uid).await;
    let extra = RETENTION_DELETE_BATCH + 7;
    let rows: Vec<(i64, i64, &str, String)> = (0..extra)
        .map(|i| (200, i, "SUCCEEDED", format!("old-{i}")))
        .collect();
    insert_recs(&app, hh, uid, &rows).await;
    assert_eq!(
        cleanup_old_menu_recommendations(&app.state.db, 180)
            .await
            .unwrap(),
        extra as u64
    );
    assert_eq!(
        count_recs(&app, hh).await,
        MENU_RECOMMENDATION_KEEP_RECENT_PER_HOUSEHOLD
    );
}
