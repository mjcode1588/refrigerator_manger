//! Phase 141 — 끝난 품목 목록·월별 통계 식 인덱스, AI 진행 중 작업 부분 인덱스(마이그레이션 0018).
//!
//! 인덱스가 만들어졌는지(SQLite `sqlite_master`, PostgreSQL `pg_indexes`)와, 쿼리 식이 인덱스 식과
//! 글자 그대로 같아 실제로 쓰일 수 있는지(실행 계획)를 확인한다.

mod common;

use common::TestApp;
use fridge_server::db::DbKind;
use fridge_server::params;

const NEW_INDEXES: [&str; 2] = [
    "ix_items_household_status_finished",
    "ix_menu_recommendations_running",
];

/// 끝난 품목 목록(`src/routes/items.rs`)과 같은 모양의 쿼리.
const FINISHED_LIST_SQL: &str = "SELECT id FROM items WHERE household_id = $1 AND status = $2 \
     ORDER BY COALESCE(finished_at, updated_at) DESC, id DESC LIMIT 500";

/// 월별 통계(`src/routes/items.rs`)와 같은 모양의 쿼리 (상태 하나로 좁혀 식 범위 사용을 본다).
const MONTH_STATS_SQL: &str = "SELECT status, category FROM items WHERE household_id = $1 \
     AND status = 'CONSUMED' \
     AND COALESCE(finished_at, updated_at) >= $2 AND COALESCE(finished_at, updated_at) < $3";

async fn plan_lines(app: &TestApp, sql: &str, p: Vec<fridge_server::db::Value>) -> Vec<String> {
    let mut tx = app.state.db.begin().await.unwrap();
    let rows = match tx.kind() {
        DbKind::Sqlite => {
            let rows = tx
                .fetch_all(&format!("EXPLAIN QUERY PLAN {sql}"), p)
                .await
                .unwrap();
            rows.iter()
                .map(|r| r.get::<String>("detail").unwrap())
                .collect()
        }
        DbKind::Postgres => {
            // 작은 테스트 표에서는 순차 읽기가 더 싸게 잡히므로 끄고, 인덱스를 쓸 수 있는지만 본다.
            tx.execute("SET LOCAL enable_seqscan = off", params![])
                .await
                .unwrap();
            tx.execute("SET LOCAL enable_bitmapscan = off", params![])
                .await
                .unwrap();
            let rows = tx.fetch_all(&format!("EXPLAIN {sql}"), p).await.unwrap();
            rows.iter()
                .map(|r| r.get::<String>("QUERY PLAN").unwrap())
                .collect()
        }
    };
    tx.commit().await.unwrap();
    rows
}

#[tokio::test]
async fn migration_0018_creates_new_indexes() {
    let app = TestApp::new().await;
    let mut tx = app.state.db.begin().await.unwrap();
    let sql = match tx.kind() {
        DbKind::Sqlite => "SELECT name FROM sqlite_master WHERE type = 'index' AND name = $1",
        DbKind::Postgres => "SELECT indexname AS name FROM pg_indexes WHERE indexname = $1",
    };
    for name in NEW_INDEXES {
        let row = tx.fetch_optional(sql, params![name]).await.unwrap();
        assert!(row.is_some(), "index {name} is missing");
    }
    // 부분 인덱스 조건이 들어갔는지
    let def_sql = match tx.kind() {
        DbKind::Sqlite => "SELECT sql AS def FROM sqlite_master WHERE name = $1",
        DbKind::Postgres => "SELECT indexdef AS def FROM pg_indexes WHERE indexname = $1",
    };
    let def: String = tx
        .fetch_one(def_sql, params!["ix_menu_recommendations_running"])
        .await
        .unwrap()
        .get("def")
        .unwrap();
    assert!(def.contains("RUNNING"), "{def}");
    tx.commit().await.unwrap();
}

#[tokio::test]
async fn finished_list_and_month_stats_queries_can_use_finished_index() {
    let app = TestApp::new().await;
    let (_t, hh) = app.setup_household().await;
    let start = chrono::Utc::now() - chrono::Duration::days(30);
    let end = chrono::Utc::now();

    let list = plan_lines(&app, FINISHED_LIST_SQL, params![hh, "CONSUMED"]).await;
    let joined = list.join("\n");
    assert!(
        joined.contains("ix_items_household_status_finished"),
        "finished list plan does not use the index:\n{joined}"
    );
    // 식이 같으면 인덱스 순서로 읽어 따로 정렬하지 않는다
    assert!(
        !joined.contains("TEMP B-TREE") && !joined.contains("Sort"),
        "finished list plan sorts separately:\n{joined}"
    );

    let stats = plan_lines(&app, MONTH_STATS_SQL, params![hh, start, end]).await;
    let joined = stats.join("\n");
    assert!(
        joined.contains("ix_items_household_status_finished"),
        "month stats plan does not use the index:\n{joined}"
    );
}
