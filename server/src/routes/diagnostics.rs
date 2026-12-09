//! `app/api/routers/diagnostics.py` 포팅.

use axum::Router;

use crate::state::AppState;

pub fn router() -> Router<AppState> {
    Router::new()
}
