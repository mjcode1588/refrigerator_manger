//! 냉장고 관리(Refrigerator Manager) API 서버 — Rust(Axum + SQLx) 구현.
//!
//! FastAPI(`legacy/fastapi-server`) 와 동일한 REST 계약(경로·JSON·에러 코드)을 제공한다.

#![allow(clippy::result_large_err)]

pub mod admin;
pub mod admin_scrub;
pub mod admin_users;
pub mod ai;
pub mod auth;
pub mod config;
pub mod db;
pub mod error;
pub mod extract;
pub mod idempotency;
pub mod jobs;
pub mod login_guard;
pub mod rate_limit;
pub mod routes;
pub mod security;
pub mod services;
pub mod state;
pub mod text;
pub mod time;

use std::path::PathBuf;
use std::sync::LazyLock;
use std::time::Instant;

use axum::Router;
use axum::extract::{MatchedPath, Request};
use axum::http::{HeaderValue, Method, StatusCode};
use axum::middleware::{self, Next};
use axum::response::{IntoResponse, Redirect, Response};
use regex::Regex;
use serde_json::json;
use tower_http::catch_panic::CatchPanicLayer;
use tower_http::compression::CompressionLayer;
use tower_http::compression::predicate::{NotForContentType, Predicate, SizeAbove};
use tower_http::cors::{AllowHeaders, AllowMethods, AllowOrigin, CorsLayer};
use tracing::Instrument;

use crate::error::{AppError, REQUEST_ID};
use crate::state::AppState;

static SAFE_REQUEST_ID: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"^[A-Za-z0-9._-]{4,64}$").unwrap());

/// Phase 241: 요청 구간(`req`)의 이름. 요청을 처리하며 남기는 모든 로그 줄에 이 구간(요청 id·메서드·경로 틀·
/// 사용자/가구 번호)이 붙는다. 토큰·이름·쿼리 문자열·본문은 넣지 않는다.
pub const REQUEST_SPAN_NAME: &str = "req";

/// Phase 241: 경로 틀을 응답 확장에 실어 바깥의 요청 id 미들웨어로 넘긴다 (바깥에서는 중첩 라우터의
/// `MatchedPath` 가 보이지 않는다).
#[derive(Clone)]
struct MatchedRoute(String);

/// Phase 241: 경로 틀(예: `/api/v1/households/{household_id}/items`)을 요청 구간과 응답 확장에 남긴다.
async fn route_tag_middleware(req: Request, next: Next) -> Response {
    let route = req
        .extensions()
        .get::<MatchedPath>()
        .map(|m| m.as_str().to_string());
    if let Some(route) = &route {
        tracing::Span::current().record("route", route.as_str());
    }
    let mut resp = next.run(req).await;
    if let Some(route) = route {
        resp.extensions_mut().insert(MatchedRoute(route));
    }
    resp
}

/// Phase 241: 요청 구간에 사용자 번호를 남긴다 (숫자만).
pub fn record_span_user_id(user_id: i64) {
    tracing::Span::current().record("user_id", user_id);
}

/// Phase 241: 요청 구간에 가구 번호를 남긴다 (숫자만).
pub fn record_span_household_id(household_id: i64) {
    tracing::Span::current().record("household_id", household_id);
}

/// Phase 241: 요청 한 건을 로그에 남길지 — 400 이상은 항상, 그 밖에는 `slow_ms`(0 이하면 끔) 이상 걸렸을 때.
pub fn should_log_request(status: u16, elapsed_ms: u128, slow_ms: i64) -> bool {
    status >= 400 || (slow_ms > 0 && elapsed_ms >= slow_ms as u128)
}

async fn request_id_middleware(slow_ms: i64, req: Request, next: Next) -> Response {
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
    // Phase 241: 요청 처리 전체를 추적 구간 안에서 돌려, 그사이 남는 모든 로그 줄(DB 오류 등)에 요청 id가 붙게 한다.
    // `route`·`user_id`·`household_id` 는 알게 되는 대로 채운다.
    let span = tracing::info_span!(
        "req",
        id = %req_id,
        method = %method,
        route = tracing::field::Empty,
        user_id = tracing::field::Empty,
        household_id = tracing::field::Empty,
    );
    let started = Instant::now();
    let mut resp = REQUEST_ID
        .scope(req_id.clone(), next.run(req))
        .instrument(span.clone())
        .await;
    let elapsed_ms = started.elapsed().as_millis();
    if let Ok(v) = HeaderValue::from_str(&req_id) {
        resp.headers_mut().insert("X-Request-ID", v);
    }
    let route = resp.extensions_mut().remove::<MatchedRoute>();
    if should_log_request(resp.status().as_u16(), elapsed_ms, slow_ms) {
        // Phase 241: 실제 경로(가구·품목 번호 포함) 대신 경로 틀을 남긴다. 맞는 경로가 없으면 `unmatched`.
        let route = route.as_ref().map_or("unmatched", |r| r.0.as_str());
        span.in_scope(|| {
            tracing::info!(
                "HTTP {} {} -> {} ({}ms) [request_id={}]",
                method,
                route,
                resp.status().as_u16(),
                elapsed_ms,
                req_id
            );
        });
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
    // Phase 241: 경로 틀을 요청 구간·느린 요청 로그에 남긴다 (모든 API 경로의 가장 바깥).
    let api = api
        .merge(routes::health::router())
        .layer(middleware::from_fn(route_tag_middleware));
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
    let slow_request_log_ms = settings.slow_request_log_ms;
    let mut app = app
        .layer(CatchPanicLayer::custom(panic_response))
        .layer(middleware::from_fn(move |req: Request, next: Next| {
            request_id_middleware(slow_request_log_ms, req, next)
        }))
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
