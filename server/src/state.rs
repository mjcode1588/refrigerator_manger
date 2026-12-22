//! 애플리케이션 공유 상태.

use std::sync::Arc;

use crate::config::Settings;
use crate::db::Db;
use crate::error::AppResult;
use crate::rate_limit::{self, Bucket, RateLimiter};

#[derive(Clone)]
pub struct AppState {
    pub settings: Arc<Settings>,
    pub db: Db,
    pub rate_limiter: Arc<RateLimiter>,
    /// 외부 HTTP 호출(OpenAI/Gemini/YouTube/daiso-mcp)용 공유 클라이언트
    pub http: reqwest::Client,
    /// AI 메뉴 추천 서비스 (LLM 클라이언트·쿼터 예약 등, 테스트에서 교체 가능)
    pub ai: Arc<crate::ai::AiServices>,
    /// Phase 90: 비밀번호 해시·검증 동시 실행 상한 (`AUTH_HASH_MAX_CONCURRENCY`)
    pub auth_hash_permits: Arc<tokio::sync::Semaphore>,
    /// Phase 129: 앱 전체 동시 처리 요청 상한 (`SERVER_MAX_CONCURRENT_REQUESTS`, `/health` 제외)
    pub request_permits: Arc<tokio::sync::Semaphore>,
    /// Phase 168: 로그인 전 인증 경로만의 동시 처리 상한 (`PUBLIC_AUTH_MAX_CONCURRENCY`)
    pub public_auth_permits: Arc<tokio::sync::Semaphore>,
    /// Phase 174: 없는 아이디의 로그인 실패 횟수·잠금 (메모리)
    pub unknown_logins: Arc<crate::login_guard::LoginAttempts>,
    /// Phase 177: 계정별로 최근 로그인한 주소와, 그 주소에서 온 로그인 실패 횟수 (메모리)
    pub known_addresses: Arc<crate::login_guard::KnownAddresses>,
    pub known_address_logins: Arc<crate::login_guard::LoginAttempts>,
    /// Phase 129: `/health` 의 DB 확인 결과 캐시
    pub health_cache: Arc<crate::routes::health::HealthDbCache>,
}

impl AppState {
    pub fn new(settings: Settings, db: Db) -> Self {
        let settings = Arc::new(settings);
        let http = reqwest::Client::builder()
            .user_agent("refrigerator-manager-server")
            .build()
            .expect("reqwest client");
        let ai = Arc::new(crate::ai::AiServices::new(settings.clone(), http.clone()));
        let auth_hash_permits = Arc::new(tokio::sync::Semaphore::new(
            settings.auth_hash_max_concurrency.max(1),
        ));
        let request_permits = Arc::new(tokio::sync::Semaphore::new(
            settings
                .server_max_concurrent_requests
                .min(tokio::sync::Semaphore::MAX_PERMITS),
        ));
        AppState {
            auth_hash_permits,
            request_permits,
            unknown_logins: Arc::default(),
            known_addresses: Arc::default(),
            known_address_logins: Arc::default(),
            public_auth_permits: Arc::new(tokio::sync::Semaphore::new(
                crate::routes::auth::PUBLIC_AUTH_MAX_CONCURRENCY,
            )),
            health_cache: Arc::default(),
            settings,
            db,
            rate_limiter: Arc::new(RateLimiter::default()),
            http,
            ai,
        }
    }

    pub fn check_rate_limit(&self, bucket: Bucket, client_ip: &str) -> AppResult<()> {
        rate_limit::check(&self.rate_limiter, &self.settings, bucket, client_ip)
    }
}
