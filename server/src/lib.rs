//! 냉장고 관리(Refrigerator Manager) API 서버 — Rust(Axum + SQLx) 구현.
//!
//! FastAPI(`legacy/fastapi-server`) 와 동일한 REST 계약(경로·JSON·에러 코드)을 제공한다.

#![allow(clippy::result_large_err)]

pub mod admin;
pub mod admin_users;
pub mod ai;
pub mod auth;
pub mod config;
pub mod db;
pub mod error;
pub mod extract;
pub mod idempotency;
pub mod jobs;
pub mod rate_limit;
pub mod routes;
pub mod security;
pub mod services;
pub mod state;
pub mod text;
pub mod time;
pub mod unknown_logins;

use std::path::PathBuf;
use std::sync::LazyLock;
use std::time::Instant;

use axum::Router;
use axum::extract::Request;
use axum::http::{HeaderValue, Method, StatusCode};
use axum::middleware::{self, Next};
use axum::response::{IntoResponse, Redirect, Response};
use regex::Regex;
use serde_json::json;
use tower_http::catch_panic::CatchPanicLayer;
use tower_http::compression::CompressionLayer;
use tower_http::compression::predicate::{NotForContentType, Predicate, SizeAbove};
use tower_http::cors::{AllowHeaders, AllowMethods, AllowOrigin, CorsLayer};

use crate::error::{AppError, REQUEST_ID};
use crate::state::AppState;

static SAFE_REQUEST_ID: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"^[A-Za-z0-9._-]{4,64}$").unwrap());

async fn request_id_middleware(req: Request, next: Next) -> Response {
    let incoming = req
        .headers()
        .get("x-request-id")
        .and_then(|v| v.to_str().ok())
        .map(|s| s.trim().to_string())
        .unwrap_or_default();
    let req_id = if SAFE_REQUEST_ID.is_match(&incoming) {
        incoming
    } else {
        uuid::Uuid::new_v4().simple().to_string()[..12].to_string()
    };
    let method = req.method().clone();
    let path = req.uri().path().to_string();
    let started = Instant::now();
    let mut resp = REQUEST_ID.scope(req_id.clone(), next.run(req)).await;
    let elapsed_ms = started.elapsed().as_millis();
    if let Ok(v) = HeaderValue::from_str(&req_id) {
        resp.headers_mut().insert("X-Request-ID", v);
    }
    if resp.status().as_u16() >= 400 || elapsed_ms >= 5000 {
        tracing::info!(
            "HTTP {} {} -> {} ({}ms) [request_id={}]",
            method,
            path,
            resp.status().as_u16(),
            elapsed_ms,
            req_id
        );
    }
    resp
}

async fn not_found() -> Response {
    (
        StatusCode::NOT_FOUND,
        axum::Json(json!({"detail": "Not Found"})),
    )
        .into_response()
}

async fn method_not_allowed() -> Response {
    (
        StatusCode::METHOD_NOT_ALLOWED,
        axum::Json(json!({"detail": "Method Not Allowed"})),
    )
        .into_response()
}

/// Phase 119: 패닉 내용(`&str`·`String`)을 로그에 남긴다. 응답은 지금처럼 일반 500(`Exception`).
pub fn panic_message(err: &(dyn std::any::Any + Send + 'static)) -> String {
    err.downcast_ref::<&str>()
        .map(|s| (*s).to_string())
        .or_else(|| err.downcast_ref::<String>().cloned())
        .unwrap_or_else(|| "unknown panic".to_string())
}

fn panic_response(err: Box<dyn std::any::Any + Send + 'static>) -> Response {
    let msg = panic_message(err.as_ref());
    AppError::internal(format!("handler panicked: {msg}"), "Exception").into_response()
}

/// 점검 모드에서 막을 경로인지: API 경로 중 `/health`·`/releases/*` 는 열어 둔다.
fn is_blocked_during_maintenance(prefix: &str, path: &str) -> bool {
    let Some(rest) = path.strip_prefix(prefix) else {
        return false;
    };
    if !(rest.is_empty() || rest.starts_with('/')) {
        return false;
    }
    let rest = rest.trim_end_matches('/');
    !(rest == "/health" || rest == "/releases" || rest.starts_with("/releases/"))
}

/// Phase 129: 동시 요청 상한을 넘은 요청의 응답 (`503 SERVER_BUSY`, 표준 오류 본문).
pub(crate) async fn server_busy(_err: tower::BoxError) -> Response {
    AppError::new(
        "SERVER_BUSY",
        "지금 요청이 많아 처리하지 못했습니다. 잠시 후 다시 시도해 주세요.",
        503,
    )
    .into_response()
}

/// 설정/DB 가 준비된 상태로 전체 라우터를 조립한다 (테스트에서도 사용).
pub fn build_app(state: AppState) -> Router {
    let settings = state.settings.clone();
    // Phase 137: 생성 경로의 `Idempotency-Key` 처리. 동시 요청 상한 안쪽에 둔다(상한이 먼저 적용).
    let mut api = routes::api_router(&state).layer(middleware::from_fn_with_state(
        state.clone(),
        idempotency::idempotency_middleware,
    ));
    if settings.server_max_concurrent_requests > 0 {
        // Phase 129: 처리 중인 요청이 허가를 모두 쓰고 있으면 기다리지 않고 바로 `503 SERVER_BUSY`.
        // `Router::layer` 는 경로마다 계층을 복제하므로 모든 경로가 함께 쓰는 세마포어를 넘긴다.
        api = api.layer(
            tower::ServiceBuilder::new()
                .layer(axum::error_handling::HandleErrorLayer::new(server_busy))
                .layer(tower::load_shed::LoadShedLayer::new())
                .layer(tower::limit::GlobalConcurrencyLimitLayer::with_semaphore(
                    state.request_permits.clone(),
                )),
        );
    }
    // Phase 129: `/health` 는 동시 요청 상한 밖에 둔다 (과부하 중에도 상태 확인은 응답, DB 확인은 캐시).
    let api = api.merge(routes::health::router());
    let mut app = Router::new()
        .nest(
            &settings.api_v1_prefix,
            api.method_not_allowed_fallback(method_not_allowed),
        )
        .fallback(not_found);

    // Phase 3 웹 기능 실험용 정적 UI (로컬 환경)
    let web_proto_dir = std::env::var("WEB_PROTO_DIR")
        .map(PathBuf::from)
        .unwrap_or_else(|_| PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../web-proto"));
    if settings.app_env == "local" && web_proto_dir.is_dir() {
        app = app
            .nest_service(
                "/web",
                tower_http::services::ServeDir::new(web_proto_dir)
                    .append_index_html_on_directories(true),
            )
            .route(
                "/",
                axum::routing::get(|| async { Redirect::temporary("/web/") }),
            );
    }

    let mut app = app.with_state(state);
    if settings.maintenance_mode {
        // Phase 81: 점검 모드는 앱이 막는 것만으로는 부족하다(오래된 앱·직접 호출). 서버도
        // `/health`·`/releases/*` 외의 API 요청을 `503 MAINTENANCE` 로 거절한다.
        let prefix = settings.api_v1_prefix.trim_end_matches('/').to_string();
        let message = settings
            .maintenance_message
            .as_deref()
            .map(str::trim)
            .filter(|m| !m.is_empty())
            .unwrap_or("서버 점검 중입니다. 잠시 후 다시 시도해 주세요.")
            .to_string();
        app = app.layer(middleware::from_fn(move |req: Request, next: Next| {
            let blocked = is_blocked_during_maintenance(&prefix, req.uri().path());
            let message = message.clone();
            async move {
                if blocked {
                    AppError::new("MAINTENANCE", message, 503).into_response()
                } else {
                    next.run(req).await
                }
            }
        }));
    }
    let mut app = app
        .layer(CatchPanicLayer::custom(panic_response))
        .layer(middleware::from_fn(request_id_middleware))
        .layer(
            CompressionLayer::new().gzip(true).compress_when(
                SizeAbove::new(500)
                    .and(NotForContentType::GRPC)
                    .and(NotForContentType::IMAGES)
                    // Phase 97: 이미 압축된 APK 는 다시 압축하지 않는다 (작은 VM CPU 절약, Content-Length 유지).
                    .and(NotForContentType::const_new(
                        "application/vnd.android.package-archive",
                    )),
            ),
        );

    let origin_list = settings.cors_origins_list();
    // FastAPI(Starlette) 는 `allow_origins=["*"]` + `allow_credentials=True` 일 때 요청 Origin 을
    // 그대로 반사한다. tower-http 의 `AllowOrigin::list` 는 `*` 를 받으면 기동 시 panic 하므로
    // `*` 가 하나라도 있으면 같은 동작인 `mirror_request()` 를 사용한다 (Phase 34).
    // Phase 71: `*`(모든 Origin 반사)일 때는 자격 증명 허용을 보내지 않는다. 인증은 Bearer 토큰이라
    // 쿠키가 필요 없고, 아무 사이트에나 자격 증명 포함 요청을 허락할 이유가 없다.
    let wildcard = origin_list.iter().any(|o| o.trim() == "*");
    let allow_origin = if wildcard {
        Some(AllowOrigin::mirror_request())
    } else {
        let origins: Vec<HeaderValue> = origin_list
            .iter()
            .filter_map(|o| HeaderValue::from_str(o).ok())
            .collect();
        (!origins.is_empty()).then(|| AllowOrigin::list(origins))
    };
    if let Some(allow_origin) = allow_origin {
        app = app.layer(
            CorsLayer::new()
                .allow_origin(allow_origin)
                .allow_credentials(!wildcard)
                .allow_methods(AllowMethods::mirror_request())
                .allow_headers(AllowHeaders::mirror_request())
                .expose_headers([
                    axum::http::header::HeaderName::from_static("x-request-id"),
                    axum::http::header::HeaderName::from_static(
                        idempotency::IDEMPOTENT_REPLAYED_HEADER,
                    ),
                ]),
        );
    }
    let _ = Method::GET;
    app
}

#[cfg(test)]
mod maintenance_tests {
    use super::is_blocked_during_maintenance as blocked;

    #[test]
    fn maintenance_path_rules() {
        assert!(!blocked("/api/v1", "/api/v1/health"));
        assert!(!blocked("/api/v1", "/api/v1/health/"));
        assert!(!blocked("/api/v1", "/api/v1/releases/android/latest"));
        assert!(!blocked("/api/v1", "/api/v1/releases/android/latest.apk"));
        assert!(!blocked("/api/v1", "/web/index.html"));
        assert!(!blocked("/api/v1", "/api/v10/items"));
        assert!(blocked("/api/v1", "/api/v1/auth/login"));
        assert!(blocked("/api/v1", "/api/v1/households/1/items"));
        assert!(blocked("/api/v1", "/api/v1/healthz"));
        assert!(blocked("/api/v1", "/api/v1/releasesx"));
    }
}
