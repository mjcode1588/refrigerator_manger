//! 오래된 기록 보존 기간 정리 (Phase 129).
//!
//! 활동 기록(`activity_logs`)과 처리 완료(`DONE`) 의견(`feature_requests`)은 지우지 않으면 영원히 쌓인다.
//! 보존 기간이 지난 행을 `RETENTION_DELETE_BATCH` 개씩 나눠, 묶음마다 따로 커밋하며 지운다
//! (행이 많아도 한 트랜잭션·잠금이 커지지 않게). 두 표를 가리키는 외래 키는 없다.

use chrono::{DateTime, Duration, Utc};

use crate::db::Db;
use crate::error::AppResult;
use crate::params;
use crate::time::utc_now;

/// 한 번에 지우는 행 수.
pub const RETENTION_DELETE_BATCH: i64 = 500;

/// `sql` 은 `$1`(기준 시각)·`$2`(묶음 크기)를 받는 `DELETE ... WHERE id IN (SELECT id ... LIMIT $2)` 문.
async fn delete_in_batches(db: &Db, sql: &str, cutoff: DateTime<Utc>) -> AppResult<u64> {
    let mut total: u64 = 0;
    loop {
        let mut tx = db.begin().await?;
        // Phase 241: 묶음 삭제는 연결의 문장 실행 상한에서 뺀다 (정리 한 회 전체는 `jobs` 의 제한 시간이 막는다).
        tx.disable_statement_timeout().await?;
        let n = tx
            .execute(sql, params![cutoff, RETENTION_DELETE_BATCH])
            .await?;
        tx.commit().await?;
        total += n;
        if n < RETENTION_DELETE_BATCH as u64 {
            return Ok(total);
        }
        tokio::task::yield_now().await;
    }
}

/// 보존 일수가 0 이하이면 `None`(정리하지 않음).
fn cutoff_for(retention_days: i64) -> Option<DateTime<Utc>> {
    (retention_days > 0).then(|| utc_now() - Duration::days(retention_days))
}

/// `retention_days` 보다 오래된 활동 기록을 지운다 (0 이하면 아무것도 하지 않음).
pub async fn cleanup_old_activity_logs(db: &Db, retention_days: i64) -> AppResult<u64> {
    let Some(cutoff) = cutoff_for(retention_days) else {
        return Ok(0);
    };
    delete_in_batches(
        db,
        "DELETE FROM activity_logs WHERE id IN \
         (SELECT id FROM activity_logs WHERE created_at < $1 ORDER BY id LIMIT $2)",
        cutoff,
    )
    .await
}

/// 처리 완료(`DONE`)로 바뀐 뒤(`updated_at`) `retention_days` 가 지난 의견을 지운다
/// (0 이하면 아무것도 하지 않음). `OPEN`·`IN_PROGRESS` 는 기간과 상관없이 남긴다.
pub async fn cleanup_old_done_feature_requests(db: &Db, retention_days: i64) -> AppResult<u64> {
    let Some(cutoff) = cutoff_for(retention_days) else {
        return Ok(0);
    };
    delete_in_batches(
        db,
        "DELETE FROM feature_requests WHERE id IN \
         (SELECT id FROM feature_requests WHERE status = 'DONE' AND updated_at < $1 \
         ORDER BY id LIMIT $2)",
        cutoff,
    )
    .await
}

/// Phase 145: `요리했어요` 기록 보존 일수.
pub const MENU_COOKED_RETENTION_DAYS: i64 = 180;

/// Phase 145: `retention_days` 보다 오래된 `요리했어요` 기록을 지운다 (0 이하면 아무것도 하지 않음).
pub async fn cleanup_old_menu_cooked_events(db: &Db, retention_days: i64) -> AppResult<u64> {
    let Some(cutoff) = cutoff_for(retention_days) else {
        return Ok(0);
    };
    delete_in_batches(
        db,
        "DELETE FROM menu_cooked_events WHERE id IN \
         (SELECT id FROM menu_cooked_events WHERE cooked_at < $1 ORDER BY id LIMIT $2)",
        cutoff,
    )
    .await
}

/// Phase 164: `updated_at` 이 `retention_days` 보다 오래된 메뉴 평가를 지운다 (0 이하면 아무것도 하지 않음).
pub async fn cleanup_old_menu_feedback(db: &Db, retention_days: i64) -> AppResult<u64> {
    let Some(cutoff) = cutoff_for(retention_days) else {
        return Ok(0);
    };
    delete_in_batches(
        db,
        "DELETE FROM menu_feedback WHERE id IN \
         (SELECT id FROM menu_feedback WHERE updated_at < $1 ORDER BY id LIMIT $2)",
        cutoff,
    )
    .await
}

/// Phase 236: 추천 기록 보존 일수 하한. 최근 7일 추천 겹침 방지·하루 한도 계산이 읽는 기간보다 충분히 길게 둔다.
pub const MENU_RECOMMENDATION_MIN_RETENTION_DAYS: i64 = 30;
/// Phase 236: 가구마다 기간과 상관없이 남기는 최근 추천 수 (`GET .../menu-recommendations` 의 `limit` 상한과 같다).
pub const MENU_RECOMMENDATION_KEEP_RECENT_PER_HOUSEHOLD: i64 = 50;

/// Phase 236: 설정한 보존 일수를 실제로 쓰는 값으로 바꾼다 (0 이하는 끔, 그 밖에는 최소 30일).
pub fn menu_recommendation_retention_days(configured: i64) -> i64 {
    if configured <= 0 {
        0
    } else {
        configured.max(MENU_RECOMMENDATION_MIN_RETENTION_DAYS)
    }
}

/// Phase 236: `retention_days` 보다 오래된, 끝난(`SUCCEEDED`·`FAILED`) AI 메뉴 추천 기록을 지운다
/// (0 이하면 아무것도 하지 않음, 그 밖에는 최소 30일). 아래 행은 기간이 지나도 남긴다.
/// - `RUNNING` 등 끝나지 않은 행 (오래 멈춘 작업 정리는 `reap_all_stale_running_jobs` 몫)
/// - 가구의 최근 50개 (앱의 추천 목록·`좋아요한 메뉴`·사용량 화면이 읽는 범위)
/// - `좋아요` 평가(`menu_feedback.rating = 'LIKE'`)가 가리키는 행 (메뉴 내용은 `result_json` 에만 있다)
///
/// 이 표를 가리키는 외래 키(`ai_usage_logs`·`menu_cooked_events`·`menu_feedback` 의 `recommendation_id`)는
/// 모두 `ON DELETE SET NULL` 이라 그쪽 행은 지워지지 않는다.
pub async fn cleanup_old_menu_recommendations(db: &Db, retention_days: i64) -> AppResult<u64> {
    let Some(cutoff) = cutoff_for(menu_recommendation_retention_days(retention_days)) else {
        return Ok(0);
    };
    let sql = format!(
        "DELETE FROM menu_recommendations WHERE id IN \
         (SELECT r.id FROM menu_recommendations r \
         WHERE r.created_at < $1 AND r.status IN ('SUCCEEDED', 'FAILED') \
         AND NOT EXISTS (SELECT 1 FROM menu_feedback f \
         WHERE f.recommendation_id = r.id AND f.rating = 'LIKE') \
         AND (SELECT COUNT(*) FROM (SELECT 1 AS one FROM menu_recommendations n \
         WHERE n.household_id = r.household_id \
         AND (n.created_at > r.created_at OR (n.created_at = r.created_at AND n.id > r.id)) \
         LIMIT {keep}) newer) >= {keep} \
         ORDER BY r.id LIMIT $2)",
        keep = MENU_RECOMMENDATION_KEEP_RECENT_PER_HOUSEHOLD
    );
    delete_in_batches(db, &sql, cutoff).await
}
