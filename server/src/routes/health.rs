//! `GET /api/v1/health` (DB 헬스체크 + 점검 모드/앱 버전 정보).

use axum::Router;
use axum::extract::State;
use axum::http::StatusCode;
use axum::response::{IntoResponse, Response};
use axum::routing::get;
use serde_json::{Value, json};

use crate::state::AppState;

/// Phase 129: DB 확인 결과를 이 시간 동안 다시 쓴다 (인증 없는 `/health` 폭주가 매번 DB 를 치지 않게).
pub const HEALTH_DB_CACHE_TTL: std::time::Duration = std::time::Duration::from_secs(5);

/// Phase 129: 마지막 DB 확인 시각과 결과. 확인 중에는 잠금을 쥐고 있어, 캐시가 만료된 순간 몰린
/// 요청도 DB 확인은 한 번만 한다.
#[derive(Default)]
pub struct HealthDbCache {
    last: tokio::sync::Mutex<Option<(std::time::Instant, bool)>>,
}

impl HealthDbCache {
    /// 캐시가 유효하면 그 결과, 아니면 `check` 를 실행해 저장한 결과.
    pub async fn get_or_check<F, Fut>(&self, check: F) -> bool
    where
        F: FnOnce() -> Fut,
        Fut: std::future::Future<Output = bool>,
    {
        let mut last = self.last.lock().await;
        if let Some((at, ok)) = *last
            && at.elapsed() < HEALTH_DB_CACHE_TTL
        {
            return ok;
        }
        let ok = check().await;
        *last = Some((std::time::Instant::now(), ok));
        ok
    }
}

pub fn router() -> Router<AppState> {
    Router::new().route("/health", get(health_check))
}

/// 최신 Android APK 버전 코드/이름. Phase 81: `/releases/android/latest` 와 같은 읽기·검사
/// (안전한 파일 이름, 경로 이탈 차단)를 쓰고 APK 파일이 실제로 있을 때만 알려, 앱이 받을 수 없는
/// 업데이트를 띄우지 않게 한다.
pub fn read_latest_android_release(releases_dir: &str) -> (Value, Value) {
    match crate::routes::releases::load_latest_android_release_meta(releases_dir) {
        Some((meta, apk_path)) if apk_path.is_file() => (
            json!(meta.version_code),
            meta.version_name.map_or(Value::Null, |n| json!(n)),
        ),
        _ => (Value::Null, Value::Null),
    }
}

async fn health_check(State(state): State<AppState>) -> Response {
    let provider = state.settings.db_provider.as_str();
    let db_ok = state
        .health_cache
        .get_or_check(|| async {
            match state.db.health_check().await {
                Ok(_) => true,
                Err(e) => {
                    tracing::error!("DB health check failed: {e}");
                    false
                }
            }
        })
        .await;
    if !db_ok {
        return (
            StatusCode::SERVICE_UNAVAILABLE,
            axum::Json(json!({"status": "unhealthy", "db_provider": provider})),
        )
            .into_response();
    }
    let (code, name) = read_latest_android_release(&state.settings.releases_dir);
    axum::Json(json!({
        "status": "healthy",
        "db_provider": provider,
        "maintenance": state.settings.maintenance_mode,
        "maintenance_message": state.settings.maintenance_message,
        "min_android_version_code": state.settings.min_android_version_code,
        "latest_android_version_code": code,
        "latest_android_version_name": name,
    }))
    .into_response()
}
