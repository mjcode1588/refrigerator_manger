//! 환경 변수 기반 설정 (FastAPI `app/core/config.py` 의 `Settings` 와 동일한 키·기본값).
//!
//! - `.env` 파일(작업 디렉터리)을 먼저 읽고, 실제 환경 변수가 있으면 그것이 우선한다.
//! - 키 이름은 대소문자를 구분하지 않는다(pydantic-settings 와 동일).

use std::collections::{HashMap, HashSet};
use std::str::FromStr;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum DbProvider {
    Sqlite,
    Postgres,
    Supabase,
    Oracle,
}

impl DbProvider {
    pub fn as_str(&self) -> &'static str {
        match self {
            DbProvider::Sqlite => "sqlite",
            DbProvider::Postgres => "postgres",
            DbProvider::Supabase => "supabase",
            DbProvider::Oracle => "oracle",
        }
    }
}

impl FromStr for DbProvider {
    type Err = String;
    fn from_str(s: &str) -> Result<Self, Self::Err> {
        match s.trim().to_ascii_lowercase().as_str() {
            "sqlite" => Ok(DbProvider::Sqlite),
            "postgres" | "postgresql" => Ok(DbProvider::Postgres),
            "supabase" => Ok(DbProvider::Supabase),
            "oracle" => Ok(DbProvider::Oracle),
            other => Err(format!("unknown DB_PROVIDER: {other}")),
        }
    }
}

/// `RUNNING` 으로 이 시간(분) 넘게 남은 AI 메뉴 작업은 비정상 종료로 보고 `FAILED`(`AI_JOB_STALE`) 처리한다.
pub const AI_MENU_STALE_RUNNING_JOB_MINUTES: i64 = 5;
/// Phase 66: 워커 호출 뒤 `fast` 폴백에 남겨 둘 최소 시간(초).
pub const AI_MENU_FAST_FALLBACK_RESERVE_SECONDS: u64 = 90;
/// Phase 66: 보정한 워커 HTTP 제한 시간의 하한(초). 설정값이 더 작으면 설정값을 쓴다.
pub const PY_AI_WORKER_MIN_TIMEOUT_SECONDS: u64 = 10;
/// Phase 66: 워커 마감(`deadline_seconds`)을 HTTP 제한 시간보다 이만큼 짧게 보낸다.
pub const PY_AI_WORKER_DEADLINE_MARGIN_SECONDS: u64 = 5;

/// Phase 166: 공개 저장소(`.env.example`·테스트)에 적혀 있어 누구나 아는 가입 코드.
const PUBLIC_REGISTRATION_CODES: &[&str] = &["our-home-secret-2026"];
/// Phase 168: `compose.prod.yml` 기본 DB 비밀번호 (Postgres 는 외부에 열려 있지 않아 경고만).
const PUBLIC_DB_PASSWORD: &str = "fridge_password";

pub const WEAK_JWT_SECRETS: &[&str] = &[
    "dev-insecure-secret-change-in-production",
    "change-this-to-a-random-64-byte-hex-secret",
    "secret",
    "changeme",
];

macro_rules! settings_struct {
    ($( $field:ident : $ty:ty = $default:expr ),* $(,)?) => {
        #[derive(Debug, Clone)]
        pub struct Settings {
            $( pub $field: $ty, )*
        }

        impl Default for Settings {
            fn default() -> Self {
                Settings { $( $field: $default.into(), )* }
            }
        }

        impl Settings {
            /// 주어진 key→value 맵(대문자 키)으로 기본값을 덮어쓴다.
            pub fn from_map(map: &HashMap<String, String>) -> Result<Self, String> {
                let mut s = Settings::default();
                $(
                    if let Some(raw) = map.get(&stringify!($field).to_ascii_uppercase()) {
                        s.$field = <$ty as ParseSetting>::parse_setting(raw)
                            .map_err(|e| format!("{}: {}", stringify!($field).to_ascii_uppercase(), e))?;
                    }
                )*
                Ok(s)
            }
        }
    };
}

pub trait ParseSetting: Sized {
    fn parse_setting(raw: &str) -> Result<Self, String>;
}

impl ParseSetting for String {
    fn parse_setting(raw: &str) -> Result<Self, String> {
        Ok(raw.to_string())
    }
}
impl ParseSetting for Option<String> {
    fn parse_setting(raw: &str) -> Result<Self, String> {
        if raw.is_empty() {
            Ok(None)
        } else {
            Ok(Some(raw.to_string()))
        }
    }
}
impl ParseSetting for bool {
    fn parse_setting(raw: &str) -> Result<Self, String> {
        match raw.trim().to_ascii_lowercase().as_str() {
            "1" | "true" | "yes" | "on" | "y" | "t" => Ok(true),
            "0" | "false" | "no" | "off" | "n" | "f" | "" => Ok(false),
            other => Err(format!("invalid bool: {other}")),
        }
    }
}
macro_rules! parse_num {
    ($($t:ty),*) => {$(
        impl ParseSetting for $t {
            fn parse_setting(raw: &str) -> Result<Self, String> {
                raw.trim().replace('_', "").parse::<$t>().map_err(|e| e.to_string())
            }
        }
    )*};
}
parse_num!(i64, u64, f64, usize, i32, u32);
impl ParseSetting for DbProvider {
    fn parse_setting(raw: &str) -> Result<Self, String> {
        raw.parse()
    }
}

settings_struct! {
    app_name: String = "Refrigerator Manager API",
    app_env: String = "local",
    api_v1_prefix: String = "/api/v1",
    cors_allow_origins: String = "http://localhost:3000,http://localhost:5173",

    // 다중 DB 설정 (Rust 서버는 sqlite / postgres / supabase 지원)
    db_provider: DbProvider = DbProvider::Sqlite,
    database_url: String = "sqlite:///./local_dev.db",
    db_pool_size: u32 = 5u32,
    db_max_overflow: u32 = 5u32,
    db_echo: bool = false,
    supabase_use_transaction_pooler: bool = false,
    oracle_wallet_dir: Option<String> = None::<String>,
    oracle_wallet_password: Option<String> = None::<String>,

    // JWT
    jwt_secret_key: String = "dev-insecure-secret-change-in-production",
    jwt_algorithm: String = "HS256",
    jwt_access_expire_minutes: i64 = 30i64,
    jwt_refresh_expire_days: i64 = 30i64,

    // 가족 전용 자체 인증 및 체험 로그인
    allow_dev_login: bool = true,
    family_registration_code: String = "",
    max_registered_users: i64 = 2i64,
    auth_max_failed_attempts: i64 = 5i64,
    auth_lockout_minutes: i64 = 15i64,
    auth_refresh_reuse_grace_seconds: i64 = 120i64,
    // Phase 90: scrypt 해시·검증 동시 실행 상한 (한 번에 약 16MiB)
    auth_hash_max_concurrency: usize = 2usize,

    // 점검 모드 및 최소/최신 앱 버전
    maintenance_mode: bool = false,
    maintenance_message: Option<String> = None::<String>,
    min_android_version_code: i64 = 1i64,
    releases_dir: String = "./releases",
    apk_download_path: String = "apk",

    // 품목 이미지 스토리지
    media_storage_dir: String = "./data/media",
    media_public_base_url: String = "",
    media_max_detail_bytes: usize = 500usize * 1024,
    media_max_thumb_bytes: usize = 100usize * 1024,
    media_cleanup_enabled: bool = true,
    media_cleanup_retention_days: i64 = 30i64,
    media_cleanup_interval_hours: u64 = 24u64,
    // Phase 129: 가구당 아직 품목에 쓰이지 않은 유효한 업로드 키 수 상한(사진 1장에 키 2개), 사진 있는 품목 수 상한
    media_max_pending_keys_per_household: i64 = 20i64,
    media_max_photos_per_household: i64 = 2000i64,

    // Phase 129: 보존 기간(일, 0 이하면 지우지 않음) — 활동 기록, 처리 완료(DONE) 의견
    activity_log_retention_days: i64 = 365i64,
    feature_request_retention_days: i64 = 365i64,
    // Phase 137: 생성 요청 중복 방지 키(`Idempotency-Key`) 보존 시간(시간, 0 이하면 지우지 않음)
    idempotency_key_retention_hours: i64 = 24i64,
    // Phase 236: 끝난(SUCCEEDED·FAILED) AI 메뉴 추천 기록 보존 기간(일, 0 이하면 지우지 않음, 최소 30일로 보정)
    // Phase 236: 기본은 꺼짐(0) — 운영 데이터를 지우는 일이라 운영자가 값을 정해 켠다(권장 180)
    menu_recommendation_retention_days: i64 = 0i64,

    // Phase 129: 앱 전체 동시 처리 요청 상한(넘으면 503 SERVER_BUSY, 0이면 끔). `/health` 는 제외
    server_max_concurrent_requests: usize = 64usize,

    // Phase 241: 이 시간(ms) 이상 걸린 요청을 로그에 남긴다 (0 이하면 느린 요청 로그 끔, 400 이상 응답은 항상 남김)
    slow_request_log_ms: i64 = 1500i64,
    // Phase 241: PostgreSQL 연결마다 거는 대기 상한(ms, 0 이하면 걸지 않음) — 문장 실행, 잠금 대기, 트랜잭션 안 유휴
    db_statement_timeout_ms: i64 = 30_000i64,
    db_lock_timeout_ms: i64 = 10_000i64,
    db_idle_in_tx_timeout_ms: i64 = 60_000i64,

    // Rate Limiting
    rate_limit_enabled: bool = true,
    rate_limit_auth_per_minute: usize = 20usize,
    rate_limit_join_per_minute: usize = 10usize,
    rate_limit_ai_menu_per_minute: usize = 5usize,
    rate_limit_media_upload_per_minute: usize = 30usize,
    rate_limit_diagnostic_report_per_minute: usize = 5usize,
    rate_limit_inbox_per_minute: usize = 30usize,
    rate_limit_release_download_per_minute: usize = 10usize,
    // Phase 129: 사진 업로드 주소 발급 (IP당 분당)
    rate_limit_media_upload_url_per_minute: usize = 20usize,
    // Phase 270: AI 없이 하는 메뉴 쓰기(메뉴 하나 바꾸기·후보에서 직접 고르기, IP당 분당)
    rate_limit_menu_catalog_per_minute: usize = 30usize,
    // 프록시 신뢰 대역 (uvicorn --forwarded-allow-ips 대체)
    forwarded_allow_ips: String = "172.16.0.0/12",

    // 진단 리포트 / 인박스
    diagnostic_report_retention_days: i64 = 14i64,
    diagnostic_report_max_chars: usize = 32_768usize,
    inbox_read_key: String = "",
    inbox_admin_usernames: String = "",

    // AI 오늘의 메뉴 추천
    openai_api_key: String = "",
    openai_base_url: String = "https://api.openai.com/v1",
    openai_model: String = "gpt-6-luna",
    openai_fallback_models: String = "gpt-4.1-mini,gpt-4o-mini",
    ai_menu_mode: String = "live",
    ai_menu_pipeline: String = "fast",
    ai_menu_timeout_seconds: u64 = 75u64,
    ai_menu_recursion_limit: i64 = 15i64,
    ai_menu_daily_limit_per_household: i64 = 3i64,
    ai_menu_max_inventory_items: usize = 30usize,
    // Phase 56: 추천 작업 1건 전체 제한 시간(초). 오래된 작업 정리 기준보다 항상 짧게 보정된다.
    ai_menu_job_deadline_seconds: u64 = 240u64,

    // Phase 23 유튜브 검증
    ai_menu_youtube_verify_enabled: bool = true,
    youtube_api_key: String = "",
    youtube_timeout_seconds: f64 = 3.0f64,

    // Phase 24 멀티 LLM 티어드 라우팅
    openai_bulk_model: String = "gpt-5.6-luna",
    openai_bulk_daily_token_limit: i64 = 2_000_000i64,
    openai_premium_model: String = "gpt-6-luna",
    openai_premium_daily_token_limit: i64 = 250_000i64,
    openai_quota_reset_timezone: String = "UTC",
    gemini_api_key: String = "",
    gemini_base_url: String = "https://generativelanguage.googleapis.com/v1beta",
    gemini_model: String = "gemini-3.8-flash",
    gemini_fallback_models: String = "gemini-3.5-flash-lite,gemini-4-hydrogen",
    gemini_daily_token_limit: i64 = 1_000_000i64,
    gemini_daily_request_limit: i64 = 20i64,
    gemini_daily_search_limit: i64 = 20i64,
    // Phase 263: 가격 정보를 없앴다 — 가격 검색 예비분(`AI_PRICE_SEARCH_RESERVE`) 설정을 지웠다.
    // Phase 257: 응답 형식에 `catalog_title`(후보 가운데 하나를 고르는 칸)을 넣을지. 끄면 그 칸도 프롬프트의
    // 그 규칙 한 줄도 없다(Phase 256 과 같다). 제공자가 형식을 거절할 때 끄는 스위치.
    ai_catalog_choice_enabled: bool = true,
    // Phase 267: 쓸 메뉴가 하나만 남았을 때 실제 요리 목록의 후보로 모자란 자리를 채울지(`partial_fill`).
    // 끄면 Phase 252 까지처럼 남은 메뉴만 돌려준다(쓸 메뉴가 하나도 없을 때 대신 만드는 동작은 그대로다).
    ai_catalog_partial_fill_enabled: bool = true,
    gemini_quota_reset_timezone: String = "America/Los_Angeles",
    gemini_timeout_seconds: f64 = 20.0f64,
    gemini_thinking_budget: i64 = 0i64,
    ai_routing_strategy: String = "auto",
    ai_strict_free_tier_guard: bool = true,
    ai_quota_safety_margin_percent: i64 = 10i64,
    ai_quota_low_percent: i64 = 80i64,
    // Phase 268: 고른 요리의 링크 찾기는 오늘 남은 검색 수가 이 수 이하면 하지 않는다(남은 검색은 후보 없이
    // 메뉴를 찾아야 하는 요청에 남긴다). 0 이면 검색 한도가 끝날 때까지 한다.
    ai_link_search_reserve: i64 = 4i64,
    ai_premium_min_remaining_tokens: i64 = 60_000i64,
    ai_menu_estimated_tokens_per_run: i64 = 40_000i64,
    ai_max_output_tokens_per_call: i64 = 4000i64,
    ai_usage_log_retention_days: i64 = 90i64,

    // Phase 26 Python AI 워커 위임 (AI_MENU_PIPELINE=deepagents)
    py_ai_worker_url: String = "",
    py_ai_worker_token: String = "",
    py_ai_worker_timeout_seconds: u64 = 120u64,

    // Phase 263: 가격 정보를 없앴다 — daiso-mcp 는 이 서버도 Python 워커도 부르지 않는다. 설정
    // (`DAISO_MCP_ENABLED`·`DAISO_MCP_BASE_URL`·`DAISO_MCP_TIMEOUT_SECONDS`)을 지웠다. AI 상태 응답의
    // `daiso_mcp_enabled` 칸은 예전 앱이 읽는 칸이라 언제나 `false` 로 남긴다.

    // 서버 바인딩 (uvicorn --host/--port 대체)
    host: String = "0.0.0.0",
    port: u16 = 8000u16,
}

impl ParseSetting for u16 {
    fn parse_setting(raw: &str) -> Result<Self, String> {
        raw.trim().parse::<u16>().map_err(|e| e.to_string())
    }
}

fn split_csv(s: &str) -> Vec<String> {
    s.split(',')
        .map(|x| x.trim())
        .filter(|x| !x.is_empty())
        .map(String::from)
        .collect()
}

impl Settings {
    /// `.env` + 프로세스 환경 변수에서 설정을 읽는다 (환경 변수가 우선).
    pub fn from_env() -> Result<Self, String> {
        let mut map: HashMap<String, String> = HashMap::new();
        if let Ok(iter) = dotenvy::from_filename_iter(".env") {
            for (k, v) in iter.flatten() {
                map.insert(k.to_ascii_uppercase(), v);
            }
        }
        for (k, v) in std::env::vars() {
            map.insert(k.to_ascii_uppercase(), v);
        }
        Self::from_map(&map)
    }

    pub fn openai_fallback_models_list(&self) -> Vec<String> {
        split_csv(&self.openai_fallback_models)
    }

    pub fn gemini_fallback_models_list(&self) -> Vec<String> {
        split_csv(&self.gemini_fallback_models)
    }

    pub fn inbox_admin_usernames_set(&self) -> HashSet<String> {
        split_csv(&self.inbox_admin_usernames)
            .into_iter()
            .map(|u| u.to_lowercase())
            .collect()
    }

    pub fn is_production(&self) -> bool {
        self.app_env.trim().to_lowercase() != "local"
    }

    /// Phase 26: 워커 URL 이 설정되어 있으면 `deepagents` 를 Python 워커에 위임한다.
    /// Phase 56: 추천 작업 전체 제한 시간. `AI_MENU_STALE_RUNNING_JOB_MINUTES` 정리 기준보다
    /// 최소 30초 짧게 보정해, 아직 도는 작업이 정리되어 `FAILED` 로 바뀌는 일이 없게 한다.
    pub fn ai_menu_job_deadline(&self) -> std::time::Duration {
        let max_secs = (AI_MENU_STALE_RUNNING_JOB_MINUTES * 60 - 30) as u64;
        std::time::Duration::from_secs(self.ai_menu_job_deadline_seconds.clamp(1, max_secs))
    }

    /// Phase 66: 워커 HTTP 호출 제한 시간. 작업 전체 제한 시간에서 최소
    /// [`AI_MENU_FAST_FALLBACK_RESERVE_SECONDS`]를 `fast` 폴백 몫으로 남기도록 줄인다
    /// (줄인 상한은 최소 [`PY_AI_WORKER_MIN_TIMEOUT_SECONDS`]). 설정값이 더 작으면 그대로 쓴다.
    pub fn py_ai_worker_timeout(&self) -> std::time::Duration {
        let cap = self
            .ai_menu_job_deadline()
            .as_secs()
            .saturating_sub(AI_MENU_FAST_FALLBACK_RESERVE_SECONDS)
            .max(PY_AI_WORKER_MIN_TIMEOUT_SECONDS);
        std::time::Duration::from_secs(self.py_ai_worker_timeout_seconds.clamp(1, cap))
    }

    /// Phase 66: 워커 요청 본문의 `deadline_seconds`. 워커가 HTTP 제한 시간보다 조금 먼저
    /// (`PY_AI_WORKER_DEADLINE_MARGIN_SECONDS`) 스스로 멈추고 사용량을 담아 응답하도록 한다.
    pub fn py_ai_worker_deadline_seconds(&self) -> u64 {
        self.py_ai_worker_timeout()
            .as_secs()
            .saturating_sub(PY_AI_WORKER_DEADLINE_MARGIN_SECONDS)
            .max(1)
    }

    pub fn py_ai_worker_enabled(&self) -> bool {
        !self.py_ai_worker_url.trim().is_empty()
    }

    /// 실효 AI 파이프라인 (`/status` 의 `pipeline_mode`).
    /// 워커 미설정 상태의 `deepagents` 는 `fast` 로 실행되므로 `fast` 를 반환한다.
    pub fn effective_ai_menu_pipeline(&self) -> String {
        if self
            .ai_menu_pipeline
            .trim()
            .eq_ignore_ascii_case("deepagents")
        {
            if self.py_ai_worker_enabled() {
                "deepagents".into()
            } else {
                "fast".into()
            }
        } else {
            self.ai_menu_pipeline.clone()
        }
    }

    pub fn cors_origins_list(&self) -> Vec<String> {
        split_csv(&self.cors_allow_origins)
    }

    /// Phase 90: 기동은 막지 않지만 운영에서 고쳐야 할 설정 (기동 로그에 경고로 남긴다).
    pub fn production_security_warnings(&self) -> Vec<&'static str> {
        let mut warnings = Vec::new();
        if self.is_production()
            && self.py_ai_worker_enabled()
            && !self.py_ai_worker_token.trim().is_empty()
            && self.py_ai_worker_token.trim().chars().count() < 16
        {
            warnings.push("PY_AI_WORKER_TOKEN이 16자보다 짧습니다(openssl rand -hex 32 권장).");
        }
        if self.is_production() && self.registration_code_is_public() {
            warnings.push(
                "FAMILY_REGISTRATION_CODE가 공개 저장소의 예시 값이라 신규 가입을 껐습니다. 새 값으로 바꾸세요(openssl rand -hex 12).",
            );
        }
        if self.is_production() && self.database_url.contains(PUBLIC_DB_PASSWORD) {
            warnings.push(
                "DATABASE_URL이 공개 저장소의 기본 DB 비밀번호를 씁니다. DB 비밀번호를 바꾸세요(ALTER USER 후 .env 수정).",
            );
        }
        if !self.is_production() && self.database_url.starts_with("postgres") {
            warnings.push(
                "APP_ENV=local인데 PostgreSQL을 씁니다. 운영 서버라면 APP_ENV=production으로 바꾸세요(지금은 운영 보안 검사를 하지 않습니다).",
            );
        }
        // Phase 124: 운영에서 stub이 남아 있으면 실제 추천 대신 고정 메뉴를 돌려준다.
        if self.is_production() && self.ai_menu_mode.trim().eq_ignore_ascii_case("stub") {
            warnings.push(
                "AI_MENU_MODE=stub입니다: AI 메뉴 추천이 고정 메뉴를 돌려줍니다(운영은 live 권장).",
            );
        }
        warnings
    }

    /// Phase 179: `fridge-server check-config` 가 보여 줄 줄들과, 고칠 것이 있는지. 비밀 값은 넣지 않는다.
    pub fn config_report(&self) -> (Vec<String>, bool) {
        let on_off = |on: bool| if on { "켜짐" } else { "꺼짐" };
        let mut lines = vec![
            format!(
                "운영 모드: {}",
                if self.is_production() {
                    "예"
                } else {
                    "아니오(APP_ENV=local)"
                }
            ),
            format!("체험 로그인: {}", on_off(self.allow_dev_login)),
            format!(
                "신규 가입: {} (최대 {}명)",
                on_off(self.usable_registration_code().is_some()),
                self.max_registered_users
            ),
            format!(
                "AI 메뉴 추천: 방식 {}, Python 워커 {}",
                self.effective_ai_menu_pipeline(),
                on_off(self.py_ai_worker_enabled())
            ),
        ];
        let mut problems = Vec::new();
        if let Err(e) = self.validate_production_security() {
            problems.push(e);
        }
        // Phase 181: 운영 모드가 아니면 위 검사를 건너뛴다. APP_ENV 만 바꾸면 서버가 뜨지 않을 문제를 미리 보여 준다.
        if !self.is_production() {
            let as_production = Settings {
                app_env: "production".into(),
                ..self.clone()
            };
            if let Err(e) = as_production.validate_production_security() {
                problems.push(format!(
                    "APP_ENV=production으로 바꾸기 전에 먼저 고쳐야 서버가 뜹니다 — {e}"
                ));
            }
        }
        problems.extend(
            self.production_security_warnings()
                .into_iter()
                .map(String::from),
        );
        let needs_fix = !problems.is_empty();
        if needs_fix {
            lines.extend(problems.into_iter().map(|p| format!("[고칠 것] {p}")));
        } else {
            lines.push("고칠 보안 설정이 없습니다.".into());
        }
        (lines, needs_fix)
    }

    /// Phase 166: 가입에 쓸 수 있는 등록코드. 비어 있거나, 운영에서 공개 저장소에 적힌 예시 값이면
    /// `None`(신규 가입 비활성). 기동을 막으면 배포만으로 서비스가 멈추므로 가입만 끄고 경고한다.
    pub fn usable_registration_code(&self) -> Option<&str> {
        let code = self.family_registration_code.trim();
        if code.is_empty() || (self.is_production() && self.registration_code_is_public()) {
            return None;
        }
        Some(code)
    }

    fn registration_code_is_public(&self) -> bool {
        PUBLIC_REGISTRATION_CODES
            .iter()
            .any(|c| c.eq_ignore_ascii_case(self.family_registration_code.trim()))
    }

    /// 운영 환경(APP_ENV != local)에서 취약한 설정이면 기동을 차단한다 (Fail-Fast).
    pub fn validate_production_security(&self) -> Result<(), String> {
        if !self.is_production() {
            return Ok(());
        }
        let mut problems: Vec<&str> = Vec::new();
        let secret = &self.jwt_secret_key;
        if WEAK_JWT_SECRETS.contains(&secret.as_str())
            || secret.starts_with("dev-insecure")
            || secret.starts_with("change-this")
            || secret.chars().count() < 32
        {
            problems.push("JWT_SECRET_KEY가 기본값이거나 너무 짧습니다(32자 이상 필요).");
        }
        if !matches!(
            self.jwt_algorithm.to_ascii_uppercase().as_str(),
            "HS256" | "HS384" | "HS512"
        ) {
            // Phase 65: 지원하지 않는 값(예: RS256)을 조용히 HS256 으로 처리하지 않는다.
            problems.push("JWT_ALGORITHM은 HS256·HS384·HS512 중 하나여야 합니다.");
        }
        if self.allow_dev_login {
            problems.push("운영 환경에서는 ALLOW_DEV_LOGIN=false 여야 합니다.");
        }
        let reg_code = self.family_registration_code.trim();
        if !reg_code.is_empty() && reg_code.chars().count() < 8 {
            problems.push(
                "FAMILY_REGISTRATION_CODE는 8자 이상이어야 합니다(비워두면 신규 가입 비활성화).",
            );
        }
        if self.py_ai_worker_enabled() && self.py_ai_worker_token.trim().is_empty() {
            problems.push("PY_AI_WORKER_URL을 설정한 경우 PY_AI_WORKER_TOKEN이 필요합니다.");
        }
        // Phase 90: 보호 장치를 끄거나 무력화하는 값은 운영에서 기동을 막는다.
        if !self.rate_limit_enabled {
            problems.push("운영 환경에서는 RATE_LIMIT_ENABLED=true 여야 합니다.");
        }
        if forwarded_allow_ips_trusts_everyone(&self.forwarded_allow_ips) {
            problems.push(
                "FORWARDED_ALLOW_IPS에 모든 주소(*, 0.0.0.0/0, ::/0)를 넣으면 클라이언트가 IP를 속일 수 있습니다.",
            );
        }
        if !(1..=100).contains(&self.auth_max_failed_attempts) {
            problems.push("AUTH_MAX_FAILED_ATTEMPTS는 1~100 사이여야 합니다.");
        }
        if !(1..=1440).contains(&self.auth_lockout_minutes) {
            problems.push("AUTH_LOCKOUT_MINUTES는 1~1440 사이여야 합니다.");
        }
        if !(1..=1440).contains(&self.jwt_access_expire_minutes) {
            problems.push("JWT_ACCESS_EXPIRE_MINUTES는 1~1440 사이여야 합니다.");
        }
        if !(1..=365).contains(&self.jwt_refresh_expire_days) {
            problems.push("JWT_REFRESH_EXPIRE_DAYS는 1~365 사이여야 합니다.");
        }
        if !(1..=16).contains(&self.auth_hash_max_concurrency) {
            problems.push("AUTH_HASH_MAX_CONCURRENCY는 1~16 사이여야 합니다.");
        }
        if problems.is_empty() {
            Ok(())
        } else {
            Err(format!("운영 환경 보안 설정 오류: {}", problems.join(" ")))
        }
    }

    /// 테스트용 기본 설정: 인메모리 SQLite, 레이트리밋/외부 호출 비활성.
    pub fn for_tests() -> Self {
        Settings {
            database_url: "sqlite::memory:".into(),
            ai_menu_mode: "stub".into(),
            ai_menu_youtube_verify_enabled: false,
            // Phase 267: 그 전 Phase 의 테스트는 "메뉴 하나가 남은 장면"으로 다른 동작을 본다 — 모자란 자리를
            // 채우는 동작은 그것을 보는 테스트(`phase267_real_dishes.rs`)가 켠다. 운영 기본값은 켜짐이다.
            ai_catalog_partial_fill_enabled: false,
            media_storage_dir: std::env::temp_dir()
                .join(format!("fridge-media-{}", uuid::Uuid::new_v4().simple()))
                .to_string_lossy()
                .into_owned(),
            ..Settings::default()
        }
    }
}

/// Phase 90: `FORWARDED_ALLOW_IPS` 가 모든 주소를 신뢰하는지 (`*`, 접두 길이 0 대역).
pub fn forwarded_allow_ips_trusts_everyone(value: &str) -> bool {
    value
        .split(',')
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .any(|entry| {
            entry == "*"
                || entry
                    .parse::<ipnet::IpNet>()
                    .is_ok_and(|net| net.prefix_len() == 0)
        })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn env_overrides_defaults() {
        let mut m = HashMap::new();
        m.insert("DB_PROVIDER".to_string(), "postgres".to_string());
        m.insert("ALLOW_DEV_LOGIN".to_string(), "false".to_string());
        m.insert(
            "OPENAI_BULK_DAILY_TOKEN_LIMIT".to_string(),
            "2_000".to_string(),
        );
        let s = Settings::from_map(&m).unwrap();
        assert_eq!(s.db_provider, DbProvider::Postgres);
        assert!(!s.allow_dev_login);
        assert_eq!(s.openai_bulk_daily_token_limit, 2000);
        assert_eq!(s.jwt_access_expire_minutes, 30);
    }

    #[test]
    fn production_validation() {
        let s = Settings {
            app_env: "production".into(),
            ..Settings::default()
        };
        assert!(s.validate_production_security().is_err());
        let ok = Settings {
            app_env: "production".into(),
            allow_dev_login: false,
            jwt_secret_key: "x".repeat(40),
            ..Settings::default()
        };
        assert!(ok.validate_production_security().is_ok());
    }

    #[test]
    fn production_rejects_unsupported_jwt_algorithm() {
        let base = Settings {
            app_env: "production".into(),
            allow_dev_login: false,
            jwt_secret_key: "x".repeat(40),
            ..Settings::default()
        };
        for alg in ["HS256", "hs384", "HS512"] {
            let s = Settings {
                jwt_algorithm: alg.into(),
                ..base.clone()
            };
            assert!(s.validate_production_security().is_ok(), "{alg}");
        }
        for alg in ["RS256", "none", ""] {
            let s = Settings {
                jwt_algorithm: alg.into(),
                ..base.clone()
            };
            let err = s.validate_production_security().unwrap_err();
            assert!(err.contains("JWT_ALGORITHM"), "{alg}: {err}");
        }
    }

    #[test]
    fn production_requires_worker_token_when_url_set() {
        let base = Settings {
            app_env: "production".into(),
            allow_dev_login: false,
            jwt_secret_key: "x".repeat(40),
            py_ai_worker_url: "http://ai-worker:8100".into(),
            ..Settings::default()
        };
        let err = base.validate_production_security().unwrap_err();
        assert!(err.contains("PY_AI_WORKER_TOKEN"), "{err}");
        let ok = Settings {
            py_ai_worker_token: "shared-secret-0123456789".into(),
            ..base.clone()
        };
        assert!(ok.validate_production_security().is_ok());
        // 로컬 환경은 검증하지 않는다
        let local = Settings {
            app_env: "local".into(),
            ..base
        };
        assert!(local.validate_production_security().is_ok());
    }

    #[test]
    fn production_rejects_disabled_guards_and_out_of_range_values() {
        let base = Settings {
            app_env: "production".into(),
            allow_dev_login: false,
            jwt_secret_key: "x".repeat(40),
            ..Settings::default()
        };
        assert!(base.validate_production_security().is_ok());
        let cases: Vec<(&str, Settings)> = vec![
            (
                "RATE_LIMIT_ENABLED",
                Settings {
                    rate_limit_enabled: false,
                    ..base.clone()
                },
            ),
            (
                "FORWARDED_ALLOW_IPS",
                Settings {
                    forwarded_allow_ips: "*".into(),
                    ..base.clone()
                },
            ),
            (
                "FORWARDED_ALLOW_IPS",
                Settings {
                    forwarded_allow_ips: "10.0.0.0/8, 0.0.0.0/0".into(),
                    ..base.clone()
                },
            ),
            (
                "FORWARDED_ALLOW_IPS",
                Settings {
                    forwarded_allow_ips: "::/0".into(),
                    ..base.clone()
                },
            ),
            (
                "AUTH_MAX_FAILED_ATTEMPTS",
                Settings {
                    auth_max_failed_attempts: 0,
                    ..base.clone()
                },
            ),
            (
                "AUTH_MAX_FAILED_ATTEMPTS",
                Settings {
                    auth_max_failed_attempts: 1000,
                    ..base.clone()
                },
            ),
            (
                "AUTH_LOCKOUT_MINUTES",
                Settings {
                    auth_lockout_minutes: 0,
                    ..base.clone()
                },
            ),
            (
                "JWT_ACCESS_EXPIRE_MINUTES",
                Settings {
                    jwt_access_expire_minutes: -1,
                    ..base.clone()
                },
            ),
            (
                "JWT_REFRESH_EXPIRE_DAYS",
                Settings {
                    jwt_refresh_expire_days: 3650,
                    ..base.clone()
                },
            ),
            (
                "AUTH_HASH_MAX_CONCURRENCY",
                Settings {
                    auth_hash_max_concurrency: 0,
                    ..base.clone()
                },
            ),
        ];
        for (name, s) in cases {
            let err = s.validate_production_security().unwrap_err();
            assert!(err.contains(name), "{name}: {err}");
        }
        assert!(!forwarded_allow_ips_trusts_everyone(
            "172.16.0.0/12, 127.0.0.1"
        ));
        // 짧은 워커 토큰은 경고만 (기동은 허용)
        let short = Settings {
            py_ai_worker_url: "http://ai-worker:8100".into(),
            py_ai_worker_token: "short".into(),
            ..base.clone()
        };
        assert!(short.validate_production_security().is_ok());
        assert_eq!(short.production_security_warnings().len(), 1);
        assert!(base.production_security_warnings().is_empty());
    }

    #[test]
    fn warns_about_public_db_password_and_local_mode_on_postgres() {
        let with = |env: &str, url: &str| Settings {
            app_env: env.into(),
            database_url: url.into(),
            ..Settings::default()
        };
        let default_pw = "postgresql://fridge_user:fridge_password@postgres:5432/fridge";
        let own_pw = "postgresql://fridge_user:9f2c1a@postgres:5432/fridge";
        let count = |s: Settings| s.production_security_warnings().len();
        assert_eq!(count(with("production", default_pw)), 1);
        assert_eq!(count(with("production", own_pw)), 0);
        assert_eq!(count(with("local", own_pw)), 1);
        assert_eq!(count(with("local", "sqlite::memory:")), 0);
    }

    #[test]
    fn public_registration_code_only_disables_signup_in_production() {
        let with = |env: &str, code: &str| Settings {
            app_env: env.into(),
            family_registration_code: code.into(),
            jwt_secret_key: "x".repeat(64),
            allow_dev_login: false,
            ..Settings::default()
        };
        let public = with("production", " Our-Home-Secret-2026 ");
        assert_eq!(public.usable_registration_code(), None);
        assert!(public.validate_production_security().is_ok());
        assert_eq!(public.production_security_warnings().len(), 1);
        let own = with("production", "f3a91c27d5b8e604aa17");
        assert_eq!(own.usable_registration_code(), Some("f3a91c27d5b8e604aa17"));
        assert!(own.production_security_warnings().is_empty());
        assert!(
            with("local", "our-home-secret-2026")
                .usable_registration_code()
                .is_some()
        );
        assert_eq!(with("local", "  ").usable_registration_code(), None);
    }

    /// Phase 179: 화면을 그대로 공유해도 되도록 비밀 값이 나오지 않는다.
    #[test]
    fn config_report_lists_problems_without_secrets() {
        let mut s = Settings {
            app_env: "production".into(),
            allow_dev_login: false,
            jwt_secret_key: "jwt-secret-value-0123456789-0123456789".into(),
            family_registration_code: "family-secret-code".into(),
            database_url: "postgresql://fridge_user:db-secret-value@postgres/fridge".into(),
            py_ai_worker_url: "http://ai-worker:8100".into(),
            py_ai_worker_token: "worker-secret-value-0123456789".into(),
            openai_api_key: "sk-secret-value".into(),
            ..Settings::default()
        };
        let (lines, needs_fix) = s.config_report();
        assert!(!needs_fix, "{lines:?}");
        s.allow_dev_login = true;
        s.py_ai_worker_token = "short-secret".into();
        let (bad, needs_fix) = s.config_report();
        assert!(needs_fix);
        assert_eq!(bad.iter().filter(|l| l.starts_with("[고칠 것]")).count(), 2);
        // APP_ENV=local 이면 운영으로 바꿀 때 막힐 문제도 함께 보여 준다
        s.app_env = "local".into();
        let (local, needs_fix) = s.config_report();
        assert!(needs_fix);
        assert!(
            local
                .iter()
                .any(|l| l.contains("바꾸기 전에") && l.contains("ALLOW_DEV_LOGIN"))
        );
        for line in lines.iter().chain(&bad).chain(&local) {
            assert!(!line.contains("secret"), "{line}");
        }
    }

    #[test]
    fn production_warns_when_ai_menu_mode_is_stub() {
        let base = Settings {
            app_env: "production".into(),
            allow_dev_login: false,
            jwt_secret_key: "x".repeat(40),
            ..Settings::default()
        };
        assert!(base.production_security_warnings().is_empty());
        let stub = Settings {
            ai_menu_mode: " Stub ".into(),
            ..base.clone()
        };
        // 기동은 허용하고 경고만 남긴다
        assert!(stub.validate_production_security().is_ok());
        let warnings = stub.production_security_warnings();
        assert_eq!(warnings.len(), 1);
        assert!(warnings[0].contains("AI_MENU_MODE=stub"));
        // 로컬에서는 stub이 정상(테스트·개발 기본값)
        assert!(
            Settings::for_tests()
                .production_security_warnings()
                .is_empty()
        );
    }

    #[test]
    fn py_ai_worker_timeout_leaves_room_for_fast_fallback() {
        let secs = |s: &Settings| s.py_ai_worker_timeout().as_secs();
        // 기본값: 240 - 90 = 150 ≥ 120 → 그대로 120, 워커 마감 115
        let d = Settings::default();
        assert_eq!(secs(&d), 120);
        assert_eq!(d.py_ai_worker_deadline_seconds(), 115);
        // 워커 제한 시간이 작업 전체 제한 시간을 다 쓰면 90초를 남기도록 줄임
        let long = Settings {
            py_ai_worker_timeout_seconds: 600,
            ..Settings::default()
        };
        assert_eq!(secs(&long), 150);
        assert_eq!(long.py_ai_worker_deadline_seconds(), 145);
        let short_job = Settings {
            ai_menu_job_deadline_seconds: 150,
            ..Settings::default()
        };
        assert_eq!(secs(&short_job), 60);
        // 작업 제한 시간이 아주 짧아도 하한 10초
        let tiny_job = Settings {
            ai_menu_job_deadline_seconds: 30,
            ..Settings::default()
        };
        assert_eq!(secs(&tiny_job), 10);
        assert_eq!(tiny_job.py_ai_worker_deadline_seconds(), 5);
        // 설정값이 더 작으면 그대로, 0 은 1초
        let small = Settings {
            py_ai_worker_timeout_seconds: 3,
            ..Settings::default()
        };
        assert_eq!(secs(&small), 3);
        assert_eq!(small.py_ai_worker_deadline_seconds(), 1);
        let zero = Settings {
            py_ai_worker_timeout_seconds: 0,
            ..Settings::default()
        };
        assert_eq!(secs(&zero), 1);
        assert_eq!(zero.py_ai_worker_deadline_seconds(), 1);
    }

    #[test]
    fn ai_menu_job_deadline_stays_below_stale_window() {
        let stale = std::time::Duration::from_secs((AI_MENU_STALE_RUNNING_JOB_MINUTES * 60) as u64);
        let d = Settings::default();
        assert_eq!(
            d.ai_menu_job_deadline(),
            std::time::Duration::from_secs(240)
        );
        assert!(d.ai_menu_job_deadline() < stale);
        let mut m = HashMap::new();
        m.insert(
            "AI_MENU_JOB_DEADLINE_SECONDS".to_string(),
            "3600".to_string(),
        );
        let big = Settings::from_map(&m).unwrap();
        assert_eq!(
            big.ai_menu_job_deadline(),
            std::time::Duration::from_secs(270)
        );
        let zero = Settings {
            ai_menu_job_deadline_seconds: 0,
            ..Settings::default()
        };
        assert_eq!(
            zero.ai_menu_job_deadline(),
            std::time::Duration::from_secs(1)
        );
    }

    #[test]
    fn worker_settings_and_effective_pipeline() {
        let mut m = HashMap::new();
        m.insert("PY_AI_WORKER_URL".to_string(), "http://w:8100".to_string());
        m.insert("PY_AI_WORKER_TOKEN".to_string(), "tok".to_string());
        m.insert("PY_AI_WORKER_TIMEOUT_SECONDS".to_string(), "30".to_string());
        m.insert("AI_MENU_PIPELINE".to_string(), "deepagents".to_string());
        let s = Settings::from_map(&m).unwrap();
        assert_eq!(s.py_ai_worker_timeout_seconds, 30);
        assert_eq!(s.effective_ai_menu_pipeline(), "deepagents");
        let d = Settings::default();
        assert_eq!(d.py_ai_worker_url, "");
        assert_eq!(d.py_ai_worker_token, "");
        assert_eq!(d.py_ai_worker_timeout_seconds, 120);
        assert_eq!(d.effective_ai_menu_pipeline(), "fast");
        let no_worker = Settings {
            ai_menu_pipeline: "deepagents".into(),
            ..Settings::default()
        };
        assert_eq!(no_worker.effective_ai_menu_pipeline(), "fast");
    }
}
