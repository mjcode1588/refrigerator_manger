//! 여러 라우터가 공유하는 도메인 서비스 (FastAPI `app/services/*` 대응).

pub mod activity;
pub mod auth_cleanup;
pub mod categories;
pub mod diagnostics;
pub mod household_lock;
pub mod locations;
pub mod media;
pub mod retention;
