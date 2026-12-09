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
pub mod menu_recommendations;
pub mod releases;
pub mod shopping_items;

use axum::Router;

use crate::state::AppState;

pub fn api_router() -> Router<AppState> {
    Router::new()
        .merge(health::router())
        .merge(auth::router())
        .merge(households::router())
        .merge(categories::router())
        .merge(locations::router())
        .merge(items::router())
        .merge(activities::router())
        .merge(media::router())
        .merge(shopping_items::router())
        .merge(menu_recommendations::router())
        .merge(diagnostics::router())
        .merge(feedback::router())
        .merge(releases::router())
}
