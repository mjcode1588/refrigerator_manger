//! `app/api/routers/menu_recommendations.py` 포팅.

use axum::Router;

use crate::state::AppState;

pub fn router() -> Router<AppState> {
    Router::new()
}
