//! AI 오늘의 메뉴 추천 (OpenAI/Gemini 티어드 라우팅, 쿼터, fast 파이프라인).
//!
//! `AiServices` 는 `AppState.ai` 로 공유되며 테스트에서 가짜 LLM / YouTube / 쇼핑 검색 클라이언트를
//! 주입할 수 있다 (`with_*` 빌더). Phase 26 의 Python AI 워커도 `with_py_worker` 로 교체할 수 있다.

pub mod agent;
pub mod llm;
pub mod quota;
pub mod schema;
pub mod shopping;
pub mod tools;
pub mod worker;

use std::collections::HashMap;
use std::sync::Arc;

use crate::config::Settings;
use crate::db::Db;
use crate::error::AppResult;

use self::agent::StubGenerator;
use self::llm::{GeminiApi, HttpGemini, HttpOpenAi, OpenAiChat};
use self::quota::ReservationRegistry;
use self::shopping::{HttpNaverShopping, ShoppingSearchApi};
use self::tools::{HttpYoutube, YoutubeApi};
use self::worker::{HttpPyWorker, PyWorkerApi};

pub struct AiServices {
    pub settings: Arc<Settings>,
    pub http: reqwest::Client,
    pub openai: Arc<dyn OpenAiChat>,
    pub gemini: Arc<dyn GeminiApi>,
    pub youtube: Arc<dyn YoutubeApi>,
    /// 네이버 쇼핑 검색 (부족 재료 쇼핑몰별 가격).
    pub shopping: Arc<dyn ShoppingSearchApi>,
    /// Phase 26: `deepagents` 파이프라인 위임 대상 Python AI 워커.
    pub py_worker: Arc<dyn PyWorkerApi>,
    /// 프로세스 전역 쿼터 예약 (Python `_RESERVATIONS`).
    pub reservations: Arc<ReservationRegistry>,
    /// 가구별 추천 생성 직렬화 락 (일일 한도 검사 + RUNNING 기록 원자화).
    household_locks: std::sync::Mutex<HashMap<i64, Arc<tokio::sync::Mutex<()>>>>,
    /// 테스트용 stub 출력 교체 (Python `_generate_stub_output` monkeypatch).
    pub stub_generator: Option<Arc<StubGenerator>>,
}

impl AiServices {
    pub fn new(settings: Arc<Settings>, http: reqwest::Client) -> Self {
        AiServices {
            openai: Arc::new(HttpOpenAi { http: http.clone() }),
            gemini: Arc::new(HttpGemini { http: http.clone() }),
            youtube: Arc::new(HttpYoutube::new()),
            shopping: Arc::new(HttpNaverShopping { http: http.clone() }),
            py_worker: Arc::new(HttpPyWorker { http: http.clone() }),
            reservations: Arc::new(ReservationRegistry::default()),
            household_locks: std::sync::Mutex::new(HashMap::new()),
            stub_generator: None,
            settings,
            http,
        }
    }

    pub fn with_openai(mut self, openai: Arc<dyn OpenAiChat>) -> Self {
        self.openai = openai;
        self
    }

    pub fn with_gemini(mut self, gemini: Arc<dyn GeminiApi>) -> Self {
        self.gemini = gemini;
        self
    }

    pub fn with_youtube(mut self, youtube: Arc<dyn YoutubeApi>) -> Self {
        self.youtube = youtube;
        self
    }

    pub fn with_shopping(mut self, shopping: Arc<dyn ShoppingSearchApi>) -> Self {
        self.shopping = shopping;
        self
    }

    pub fn with_py_worker(mut self, py_worker: Arc<dyn PyWorkerApi>) -> Self {
        self.py_worker = py_worker;
        self
    }

    pub fn with_stub_generator(mut self, f: Arc<StubGenerator>) -> Self {
        self.stub_generator = Some(f);
        self
    }

    pub fn household_lock(&self, household_id: i64) -> Arc<tokio::sync::Mutex<()>> {
        let mut map = self
            .household_locks
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        map.entry(household_id).or_default().clone()
    }
}

/// Phase 24: AI_USAGE_LOG_RETENTION_DAYS 경과 ai_usage_logs 삭제 (주기 정리 작업에서 호출).
pub async fn cleanup_expired_ai_usage_logs(db: &Db, settings: &Settings) -> AppResult<u64> {
    quota::cleanup_expired_ai_usage_logs_with(db, settings.ai_usage_log_retention_days).await
}
