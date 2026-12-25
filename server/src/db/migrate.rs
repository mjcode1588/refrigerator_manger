//! 스키마 마이그레이션 실행기.
//!
//! 기존 Alembic 리비전 체인(`alembic_version` 테이블)을 그대로 이어받는다.
//! - 신규 DB: 0001 → 최신까지 순서대로 적용
//! - FastAPI 서버가 쓰던 DB: `alembic_version.version_num` 다음 리비전부터 적용
//!   (이미 최신이면 아무것도 하지 않음 → 기존 운영 DB 무중단 전환)
//!
//! 새 마이그레이션은 `migrations/{postgres,sqlite}/NNNN_name.sql` 두 파일을 추가하고
//! 아래 `MIGRATIONS` 목록 끝에 등록한다.

use crate::db::{Db, DbKind};
use crate::error::AppResult;
use crate::params;

pub struct Migration {
    pub revision: &'static str,
    pub postgres: &'static str,
    pub sqlite: &'static str,
}

macro_rules! migration {
    ($rev:literal) => {
        Migration {
            revision: $rev,
            postgres: include_str!(concat!("../../migrations/postgres/", $rev, ".sql")),
            sqlite: include_str!(concat!("../../migrations/sqlite/", $rev, ".sql")),
        }
    };
}

pub const MIGRATIONS: &[Migration] = &[
    migration!("0001_initial_schema"),
    migration!("0002_add_item_initial_quantity"),
    migration!("0003_add_item_image_keys"),
    migration!("0004_add_user_credentials"),
    migration!("0005_add_shopping_items"),
    migration!("0006_add_menu_recommendations"),
    migration!("0007_add_household_categories"),
    migration!("0008_add_menu_job_status"),
    migration!("0009_add_diagnostic_reports"),
    migration!("0010_add_feature_requests"),
    migration!("0011_add_ai_usage_logs"),
    migration!("0012_add_item_lots"),
    migration!("0013_add_item_finished_at"),
    migration!("0014_add_media_uploads"),
    migration!("0015_add_activity_household_ix"),
    migration!("0016_add_refresh_replaced_by"),
    migration!("0017_add_idempotency_keys"),
    migration!("0018_add_items_finished_ix"),
    migration!("0019_add_menu_prefs_cooked"),
    migration!("0020_add_menu_feedback"),
    // Phase 226: 활동 기록 품목별 조회 인덱스
    migration!("0021_add_activity_entity_ix"),
    // Phase 242: 추천 실행 요약(운영자 전용) 열
    migration!("0022_add_menu_rec_trace"),
];

/// Phase 97: 마이그레이션 직렬화용 PostgreSQL advisory lock 키 (임의의 고정값).
pub const MIGRATION_ADVISORY_LOCK_KEY: i64 = 0x6672_6964_6765_0002;

pub fn head_revision() -> &'static str {
    MIGRATIONS.last().map(|m| m.revision).unwrap_or("")
}

fn split_statements(sql: &str) -> Vec<String> {
    let body: String = sql
        .lines()
        .filter(|l| !l.trim_start().starts_with("--"))
        .collect::<Vec<_>>()
        .join("\n");
    body.split(';')
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
        .collect()
}

/// 현재 `alembic_version` 리비전 (없으면 None).
pub async fn current_revision(db: &Db) -> AppResult<Option<String>> {
    let mut tx = db.begin().await?;
    tx.execute(
        "CREATE TABLE IF NOT EXISTS alembic_version (version_num VARCHAR(32) NOT NULL, \
         CONSTRAINT alembic_version_pkc PRIMARY KEY (version_num))",
        params![],
    )
    .await?;
    let row = tx
        .fetch_optional("SELECT version_num FROM alembic_version", params![])
        .await?;
    tx.commit().await?;
    row.map(|r| r.get::<String>("version_num")).transpose()
}

/// 미적용 리비전을 순서대로 적용하고 적용된 리비전 목록을 반환한다.
pub async fn run(db: &Db) -> anyhow::Result<Vec<&'static str>> {
    let current = current_revision(db).await?;
    let start = match &current {
        None => 0,
        Some(rev) => match MIGRATIONS.iter().position(|m| m.revision == rev) {
            Some(i) => i + 1,
            None => anyhow::bail!(
                "알 수 없는 alembic_version 리비전입니다: {rev} (이 서버가 아는 최신: {})",
                head_revision()
            ),
        },
    };
    let mut applied = Vec::new();
    let mut prev = current.clone();
    for m in &MIGRATIONS[start..] {
        let sql = match db.kind() {
            DbKind::Postgres => m.postgres,
            DbKind::Sqlite => m.sqlite,
        };
        let mut tx = db.begin().await?;
        if db.kind() == DbKind::Postgres {
            // Phase 97: `migrate` 명령과 서버 기동이 동시에 돌아도 한쪽만 적용하고, 백업 등이 테이블을
            // 잡고 있으면 끝없이 기다리지 않고 실패해 기동 재시도(최대 5회)로 넘긴다.
            // Phase 241: 연결마다 걸린 대기 상한(`DB_STATEMENT_TIMEOUT_MS`·`DB_LOCK_TIMEOUT_MS`)이 오래 걸리는
            // 마이그레이션이나 다른 프로세스의 마이그레이션을 기다리는 것을 끊지 않게 이 트랜잭션에서만 끈다.
            // (표 잠금 대기는 바로 아래에서 전처럼 10초로 다시 건다.)
            tx.execute("SET LOCAL statement_timeout = 0", params![])
                .await?;
            tx.execute("SET LOCAL lock_timeout = 0", params![]).await?;
            tx.execute(
                "SELECT pg_advisory_xact_lock($1)",
                params![MIGRATION_ADVISORY_LOCK_KEY],
            )
            .await?;
            tx.execute("SET LOCAL lock_timeout = '10s'", params![])
                .await?;
        }
        // 잠금을 얻은 뒤 버전을 다시 확인한다 (다른 프로세스가 먼저 적용했으면 다시 시작하게 실패).
        let now = tx
            .fetch_optional("SELECT version_num FROM alembic_version", params![])
            .await?
            .map(|r| r.get::<String>("version_num"))
            .transpose()?;
        if now != prev {
            anyhow::bail!(
                "alembic_version 이 적용 중에 바뀌었습니다({prev:?} → {now:?}). 다시 시도합니다."
            );
        }
        for stmt in split_statements(sql) {
            tx.execute(&stmt, params![]).await.map_err(|e| {
                anyhow::anyhow!(
                    "migration {} failed: {e}\n--- statement ---\n{stmt}",
                    m.revision
                )
            })?;
        }
        match &prev {
            None => {
                tx.execute(
                    "INSERT INTO alembic_version (version_num) VALUES ($1)",
                    params![m.revision],
                )
                .await?;
            }
            Some(p) => {
                let updated = tx
                    .execute(
                        "UPDATE alembic_version SET version_num = $1 WHERE version_num = $2",
                        params![m.revision, p.as_str()],
                    )
                    .await?;
                if updated != 1 {
                    anyhow::bail!(
                        "migration {}: alembic_version 갱신 행 수가 {updated} 입니다(1 이어야 함).",
                        m.revision
                    );
                }
            }
        }
        tx.commit().await?;
        tracing::info!("Applied migration {}", m.revision);
        prev = Some(m.revision.to_string());
        applied.push(m.revision);
    }
    Ok(applied)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::config::Settings;

    #[test]
    fn revision_names_fit_alembic_version_column() {
        // Phase 70: `alembic_version.version_num` 은 VARCHAR(32). SQLite 는 길이를 검사하지 않아
        // 긴 이름은 PostgreSQL(운영)에서만 마이그레이션 실패로 드러난다.
        for m in MIGRATIONS {
            assert!(
                m.revision.len() <= 32,
                "{} is {} chars (max 32)",
                m.revision,
                m.revision.len()
            );
        }
    }

    #[tokio::test]
    async fn migrates_fresh_sqlite_to_head_and_is_idempotent() {
        let s = Settings {
            database_url: "sqlite::memory:".into(),
            ..Settings::default()
        };
        let db = Db::connect(&s).await.unwrap();
        let applied = run(&db).await.unwrap();
        assert_eq!(applied.len(), MIGRATIONS.len());
        assert_eq!(
            current_revision(&db).await.unwrap().as_deref(),
            Some(head_revision())
        );
        assert!(run(&db).await.unwrap().is_empty());
    }
}
