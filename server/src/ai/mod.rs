//! AI 오늘의 메뉴 추천 (OpenAI/Gemini 티어드 라우팅, 쿼터, fast 파이프라인).
//!
//! 이 모듈은 AI 담당 파트가 채운다. `AiServices` 는 `AppState.ai` 로 공유되며
//! 테스트에서 가짜 LLM 을 주입할 수 있어야 한다.

use std::sync::Arc;

use crate::config::Settings;
use crate::db::Db;
use crate::error::AppResult;

pub struct AiServices {
    pub settings: Arc<Settings>,
    pub http: reqwest::Client,
}

impl AiServices {
    pub fn new(settings: Arc<Settings>, http: reqwest::Client) -> Self {
        AiServices { settings, http }
    }
}

/// Phase 24: AI_USAGE_LOG_RETENTION_DAYS 경과 ai_usage_logs 삭제 (주기 정리 작업에서 호출).
pub async fn cleanup_expired_ai_usage_logs(db: &Db, settings: &Settings) -> AppResult<u64> {
    let _ = (db, settings);
    Ok(0)
}
