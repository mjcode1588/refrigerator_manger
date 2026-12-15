//! `GET /api/v1/health` (DB 헬스체크 + 점검 모드/앱 버전 정보).

use axum::Router;
use axum::extract::State;
use axum::http::StatusCode;
use axum::response::{IntoResponse, Response};
use axum::routing::get;
use serde_json::{Value, json};

use crate::state::AppState;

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
    if let Err(e) = state.db.health_check().await {
        tracing::error!("DB health check failed: {e}");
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
