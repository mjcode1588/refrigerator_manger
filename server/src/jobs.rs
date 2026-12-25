//! 주기 정리 작업 (FastAPI lifespan `_periodic_media_cleanup_loop` 대응).

use std::time::Duration;

use crate::state::AppState;

/// Phase 97: 보관 일수가 0 이하이면 기준 시각이 지금이 되어 소비·폐기한 품목 사진을 바로 지우므로 최소 1일.
pub fn media_retention_days(configured: i64) -> i64 {
    configured.max(1)
}

pub async fn run_cleanup_once(state: &AppState) {
    let s = &state.settings;
    // Phase 97: `MEDIA_CLEANUP_ENABLED` 는 사진 정리 두 단계만 끈다 (토큰·진단·AI 기록 정리는 계속).
    if s.media_cleanup_enabled {
        match crate::services::media::cleanup_expired_detail_images(
            &state.db,
            s,
            media_retention_days(s.media_cleanup_retention_days),
        )
        .await
        {
            Ok(n) if n > 0 => tracing::info!("Cleaned {n} expired detail media file(s)."),
            Ok(_) => {}
            Err(e) => tracing::error!("Periodic media cleanup failed: {e}"),
        }
        // Phase 62: 발급 후 품목에 쓰이지 않은 업로드 키·파일 정리
        match crate::services::media::cleanup_unclaimed_media_uploads(&state.db, s).await {
            Ok(n) if n > 0 => tracing::info!("Cleaned {n} unclaimed media upload(s)."),
            Ok(_) => {}
            Err(e) => tracing::error!("Unclaimed media upload cleanup failed: {e}"),
        }
    }
    match crate::services::diagnostics::cleanup_expired_diagnostic_reports(&state.db).await {
        Ok(n) if n > 0 => tracing::info!("Cleaned {n} expired diagnostic report(s)."),
        Ok(_) => {}
        Err(e) => tracing::error!("Diagnostic report cleanup failed: {e}"),
    }
    match crate::ai::cleanup_expired_ai_usage_logs(&state.db, s).await {
        Ok(n) if n > 0 => tracing::info!("Cleaned {n} expired AI usage log row(s)."),
        Ok(_) => {}
        Err(e) => tracing::error!("AI usage log cleanup failed: {e}"),
    }
    // Phase 56: 서버 재시작 등으로 RUNNING 에 남은 AI 메뉴 작업을 가구 조회 없이도 정리
    match crate::routes::menu_recommendations::reap_all_stale_running_jobs(&state.db).await {
        Ok(n) if n > 0 => tracing::info!("Marked {n} stale AI menu job(s) FAILED."),
        Ok(_) => {}
        Err(e) => tracing::error!("Stale AI menu job cleanup failed: {e}"),
    }
    // Phase 129: 활동 기록·처리 완료 의견 보존 기간 정리 (0 이하면 끔, 500행씩 나눠 삭제)
    match crate::services::retention::cleanup_old_activity_logs(
        &state.db,
        s.activity_log_retention_days,
    )
    .await
    {
        Ok(n) if n > 0 => tracing::info!("Cleaned {n} old activity log row(s)."),
        Ok(_) => {}
        Err(e) => tracing::error!("Activity log retention cleanup failed: {e}"),
    }
    match crate::services::retention::cleanup_old_done_feature_requests(
        &state.db,
        s.feature_request_retention_days,
    )
    .await
    {
        Ok(n) if n > 0 => tracing::info!("Cleaned {n} old DONE feature request(s)."),
        Ok(_) => {}
        Err(e) => tracing::error!("Feature request retention cleanup failed: {e}"),
    }
    // Phase 145: 180일 지난 `요리했어요` 기록
    match crate::services::retention::cleanup_old_menu_cooked_events(
        &state.db,
        crate::services::retention::MENU_COOKED_RETENTION_DAYS,
    )
    .await
    {
        Ok(n) if n > 0 => tracing::info!("Cleaned {n} old menu cooked event(s)."),
        Ok(_) => {}
        Err(e) => tracing::error!("Menu cooked event retention cleanup failed: {e}"),
    }
    // Phase 164: 365일 지난 메뉴 평가
    match crate::services::retention::cleanup_old_menu_feedback(
        &state.db,
        crate::routes::menu_preferences::MENU_FEEDBACK_RETENTION_DAYS,
    )
    .await
    {
        Ok(n) if n > 0 => tracing::info!("Cleaned {n} old menu feedback row(s)."),
        Ok(_) => {}
        Err(e) => tracing::error!("Menu feedback retention cleanup failed: {e}"),
    }
    // Phase 236: 보존 기간(기본 꺼짐(0), 권장 180)이 지난, 끝난 AI 메뉴 추천 기록 (가구별 최근 50개·좋아요한 메뉴의 추천은 남김)
    match crate::services::retention::cleanup_old_menu_recommendations(
        &state.db,
        s.menu_recommendation_retention_days,
    )
    .await
    {
        Ok(n) if n > 0 => tracing::info!("Cleaned {n} old menu recommendation(s)."),
        Ok(_) => {}
        Err(e) => tracing::error!("Menu recommendation retention cleanup failed: {e}"),
    }
    // Phase 137: 보존 시간이 지난 생성 요청 중복 방지 키 (0 이하면 끔, 500행씩 나눠 삭제)
    match crate::idempotency::cleanup_expired_idempotency_keys(
        &state.db,
        s.idempotency_key_retention_hours,
    )
    .await
    {
        Ok(n) if n > 0 => tracing::info!("Cleaned {n} expired idempotency key(s)."),
        Ok(_) => {}
        Err(e) => tracing::error!("Idempotency key cleanup failed: {e}"),
    }
    match crate::services::auth_cleanup::cleanup_expired_auth_rows(&state.db).await {
        Ok((tokens, invites)) if tokens + invites > 0 => tracing::info!(
            "Cleaned {tokens} expired refresh token(s) and {invites} expired invite code(s)."
        ),
        Ok(_) => {}
        Err(e) => tracing::error!("Expired auth row cleanup failed: {e}"),
    }
}

/// Phase 241: 정리 한 회 전체의 제한 시간.
pub const CLEANUP_PASS_TIMEOUT: Duration = Duration::from_secs(600);

/// Phase 241: 정리 한 회가 끝나지 않은 까닭.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum PassError {
    /// 제한 시간을 넘겨 중단했다.
    TimedOut(Duration),
    /// 작업이 패닉했다.
    Panicked(String),
}

impl std::fmt::Display for PassError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            PassError::TimedOut(limit) => {
                write!(f, "timed out after {}s (pass aborted)", limit.as_secs())
            }
            PassError::Panicked(msg) => write!(f, "panicked: {msg}"),
        }
    }
}

/// Phase 241: `pass` 를 별도 작업으로 돌리고 `limit` 안에 끝나지 않으면 중단(abort)한 뒤 오류를 돌려준다.
/// 별도 작업이라 패닉도 호출한 쪽(정리 반복)을 멈추지 않는다(Phase 97).
pub async fn run_pass_with_timeout<F>(limit: Duration, pass: F) -> Result<(), PassError>
where
    F: std::future::Future<Output = ()> + Send + 'static,
{
    let mut handle = tokio::spawn(pass);
    match tokio::time::timeout(limit, &mut handle).await {
        Ok(Ok(())) => Ok(()),
        Ok(Err(e)) => Err(PassError::Panicked(e.to_string())),
        Err(_) => {
            handle.abort();
            Err(PassError::TimedOut(limit))
        }
    }
}

/// 운영 환경에서 기동 60초 후 1차 실행, 이후 MEDIA_CLEANUP_INTERVAL_HOURS 마다 실행.
pub fn spawn_periodic_cleanup(state: AppState) -> Option<tokio::task::JoinHandle<()>> {
    // Phase 97: 사진 정리 설정과 무관하게 운영에서는 항상 돈다 (사진 단계만 설정을 본다).
    if !state.settings.is_production() {
        return None;
    }
    let interval = Duration::from_secs(state.settings.media_cleanup_interval_hours.max(1) * 3600);
    Some(tokio::spawn(async move {
        tokio::time::sleep(Duration::from_secs(60)).await;
        loop {
            // Phase 97: 회차마다 별도 작업으로 돌려, 한 번의 패닉이 정리 반복 전체를 멈추지 않게 한다.
            // Phase 241: 한 회가 멈춰도(DB 대기 등) 제한 시간 뒤 끊고 다음 회차로 넘어간다.
            let pass_state = state.clone();
            if let Err(e) = run_pass_with_timeout(CLEANUP_PASS_TIMEOUT, async move {
                run_cleanup_once(&pass_state).await
            })
            .await
            {
                tracing::error!("Periodic cleanup pass failed: {e}");
            }
            tokio::time::sleep(interval).await;
        }
    }))
}

#[cfg(test)]
mod tests {
    #[test]
    fn media_retention_days_is_at_least_one() {
        assert_eq!(super::media_retention_days(0), 1);
        assert_eq!(super::media_retention_days(-5), 1);
        assert_eq!(super::media_retention_days(30), 30);
    }
}
