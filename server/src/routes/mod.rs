//! API 라우터 (모두 `API_V1_PREFIX` 아래에 마운트).
//!
//! 각 파일은 FastAPI `app/api/routers/<name>.py` 하나에 대응하며 `router()` 를 노출한다.

pub mod activities;
pub mod auth;
pub mod categories;
pub mod diagnostics;
pub mod feedback;
pub mod health;
pub mod households;
pub mod items;
pub mod locations;
pub mod media;
pub mod menu_catalog;
pub mod menu_preferences;
pub mod menu_recommendations;
pub mod releases;
pub mod shopping_items;

use axum::Router;

use crate::state::AppState;

/// `/health` 를 뺀 API 라우터. Phase 129: 동시 요청 상한은 이 라우터에만 걸고 `/health` 는 따로 붙인다
/// (`crate::build_app`).
pub fn api_router(state: &AppState) -> Router<AppState> {
    Router::new()
        .merge(auth::router(state.public_auth_permits.clone()))
        .merge(households::router())
        .merge(categories::router())
        .merge(locations::router())
        .merge(items::router())
        .merge(activities::router())
        .merge(media::router())
        .merge(shopping_items::router())
        .merge(menu_recommendations::router())
        .merge(menu_preferences::router())
        // Phase 270: AI 없이 메뉴 하나 바꾸기·후보 보기·후보에서 직접 고르기
        .merge(menu_catalog::router())
        .merge(diagnostics::router())
        .merge(feedback::router())
        .merge(releases::router())
}
