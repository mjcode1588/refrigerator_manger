//! 주기 정리 작업 (FastAPI lifespan `_periodic_media_cleanup_loop` 대응).

use std::time::Duration;

use crate::state::AppState;

pub async fn run_cleanup_once(state: &AppState) {
    let s = &state.settings;
    match crate::services::media::cleanup_expired_detail_images(
        &state.db,
        s,
        s.media_cleanup_retention_days,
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
    match crate::services::auth_cleanup::cleanup_expired_auth_rows(&state.db).await {
        Ok((tokens, invites)) if tokens + invites > 0 => tracing::info!(
            "Cleaned {tokens} expired refresh token(s) and {invites} expired invite code(s)."
        ),
        Ok(_) => {}
        Err(e) => tracing::error!("Expired auth row cleanup failed: {e}"),
    }
}

/// 운영 환경에서 기동 60초 후 1차 실행, 이후 MEDIA_CLEANUP_INTERVAL_HOURS 마다 실행.
pub fn spawn_periodic_cleanup(state: AppState) -> Option<tokio::task::JoinHandle<()>> {
    if !(state.settings.media_cleanup_enabled && state.settings.is_production()) {
        return None;
    }
    let interval = Duration::from_secs(state.settings.media_cleanup_interval_hours.max(1) * 3600);
    Some(tokio::spawn(async move {
        tokio::time::sleep(Duration::from_secs(60)).await;
        loop {
            run_cleanup_once(&state).await;
            tokio::time::sleep(interval).await;
        }
    }))
}
