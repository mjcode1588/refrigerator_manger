//! `GET /api/v1/health` (DB 헬스체크 + 점검 모드/앱 버전 정보).

use std::path::Path;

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

/// releases/latest.json 에서 최신 Android APK 버전 코드/이름만 읽는다.
pub fn read_latest_android_release(releases_dir: &str) -> (Value, Value) {
    let file = Path::new(releases_dir).join("latest.json");
    let empty = (Value::Null, Value::Null);
    let Ok(text) = std::fs::read_to_string(&file) else {
        return empty;
    };
    let Ok(data) = serde_json::from_str::<Value>(&text) else {
        tracing::warn!("Failed to parse {}", file.display());
        return empty;
    };
    let code = match data.get("versionCode") {
        Some(Value::Number(n)) => n.as_i64(),
        Some(Value::String(s)) => s.trim().parse::<i64>().ok(),
        _ => None,
    };
    let Some(code) = code else {
        tracing::warn!("Failed to parse {}", file.display());
        return empty;
    };
    let name = match data.get("versionName") {
        Some(Value::Null) | None => String::new(),
        Some(Value::String(s)) => s.trim().to_string(),
        Some(other) => other.to_string().trim().to_string(),
    };
    (
        json!(code),
        if name.is_empty() {
            Value::Null
        } else {
            json!(name)
        },
    )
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
