//! Phase 24: 멀티 LLM 무료 한도 버킷, 티어드 라우팅, 사용량 기록 (`app/services/ai_quota.py`).
//!
//! 버킷(= `ai_usage_logs.provider`):
//! - `openai_bulk`    : OPENAI_BULK_MODEL — 대량 작업 (SUPERVISOR / SYNTHESIS)
//! - `openai_premium` : OPENAI_PREMIUM_MODEL — 최소 사용 (auto: REPAIR, balanced_premium: SYNTHESIS),
//!   잔여량이 적으면 openai_bulk 로 자동 강등
//! - `gemini_free`    : GEMINI_MODEL (+ GEMINI_FALLBACK_MODELS) — Google Search grounding
//!
//! 사용량은 서버 전체(모든 가구) 합계를 버킷별 리셋 타임존 자정부터 집계한다.
//! "잔여량 확인 → 예상 토큰 예약" 은 프로세스 전역 잠금(`ReservationRegistry`) 아래에서 원자적으로 수행한다.

use std::collections::HashMap;
use std::sync::{Arc, Mutex as StdMutex};

use async_trait::async_trait;
use chrono::{DateTime, Duration, NaiveTime, TimeZone, Utc};
use chrono_tz::Tz;
use serde_json::json;

use crate::ai::schema::{
    AiQuotaBucketStatus, PROVIDER_PREFERENCES, UsageBreakdownEntry, UsageSummary,
};
use crate::config::Settings;
use crate::db::{Db, Tx, Value};
use crate::error::{AppError, AppResult};
use crate::params;
use crate::time::{format_datetime, utc_now};

pub const BUCKET_OPENAI_BULK: &str = "openai_bulk";
pub const BUCKET_OPENAI_PREMIUM: &str = "openai_premium";
pub const BUCKET_GEMINI_FREE: &str = "gemini_free";
pub const BUCKET_ORDER: [&str; 3] = [
    BUCKET_OPENAI_BULK,
    BUCKET_OPENAI_PREMIUM,
    BUCKET_GEMINI_FREE,
];

pub const TASK_SUPERVISOR: &str = "SUPERVISOR";
pub const TASK_RECIPE_RESEARCH: &str = "RECIPE_RESEARCH";
/// Phase 263: 가격 정보를 없앴다 — 이 서버와 새 워커는 이 역할로 호출하지 않는다. 예전에 기록된 사용량 행과
/// 예전 워커가 보고하는 사용량을 검색 역할로 읽기 위해 이름만 남긴다.
pub const TASK_PRICE_RESEARCH: &str = "PRICE_RESEARCH";
pub const TASK_SYNTHESIS: &str = "SYNTHESIS";
pub const TASK_REPAIR: &str = "REPAIR";
/// Phase 148: Python 워커 결정 노드의 선택적 결정 모델 호출(`AI_DECISION_MODE=model`). Rust 는 직접 쓰지 않고
/// 워커가 보고한 사용량을 이 역할로 기록한다.
/// Phase 268: 워커의 결정 모델을 지웠다 — 새 워커는 이 역할로 보고하지 않는다. 예전에 기록된 사용량 행과 예전
/// 워커의 보고를 읽기 위해 이름만 남긴다.
pub const TASK_DECISION: &str = "DECISION";
/// Phase 56: 시간 초과로 실제 사용량을 받지 못한 호출을 예약 추정치로 기록할 때 쓰는 역할.
pub const TASK_TIMEOUT_ESTIMATE: &str = "TIMEOUT_ESTIMATE";

pub const FREE_QUOTA_EXHAUSTED_CODE: &str = "AI_FREE_QUOTA_EXHAUSTED";
pub const FREE_QUOTA_EXHAUSTED_MESSAGE: &str = "오늘 사용할 수 있는 무료 AI 사용량을 모두 사용했습니다. 리셋 이후 다시 시도해 주세요. (오늘 추천 횟수는 차감되지 않았습니다)";
// Phase 263: 가격 정보를 없앴다 — 안내의 `레시피·가격 링크` 에서 `·가격` 을 뺐다(워커와 같은 글)
pub const SEARCH_EXHAUSTED_NOTICE: &str = "오늘 무료 웹검색 한도를 모두 사용해 검색 없이 추천했어요. 레시피 링크는 검색 결과 페이지로 안내해요.";

fn bucket_label(bucket: &str) -> &'static str {
    match bucket {
        BUCKET_OPENAI_BULK => "OpenAI 대량 (무료)",
        BUCKET_OPENAI_PREMIUM => "OpenAI 상위 (무료)",
        _ => "Gemini 무료",
    }
}

fn is_research_role(role: &str) -> bool {
    role == TASK_RECIPE_RESEARCH || role == TASK_PRICE_RESEARCH
}

/// task_role 별 후보 버킷 순서 (전략별 라우팅 테이블).
pub fn routing_table(preference: &str, task_role: &str) -> &'static [&'static str] {
    use BUCKET_GEMINI_FREE as G;
    use BUCKET_OPENAI_BULK as B;
    use BUCKET_OPENAI_PREMIUM as P;
    match (preference, task_role) {
        (_, TASK_RECIPE_RESEARCH) | (_, TASK_PRICE_RESEARCH) => &[G, B],
        (_, TASK_SUPERVISOR) => &[B],
        // Phase 148: 가장 싼 버킷 먼저 (워커 결정 모델과 같은 순서)
        (_, TASK_DECISION) => &[G, B],
        ("gemini_free", TASK_SYNTHESIS) => &[G, B],
        ("balanced_premium", TASK_SYNTHESIS) => &[P, B, G],
        (_, TASK_SYNTHESIS) => &[B, G],
        ("openai_bulk", TASK_REPAIR) => &[B],
        ("gemini_free", TASK_REPAIR) => &[G, B],
        (_, TASK_REPAIR) => &[P, B],
        _ => &[B],
    }
}

// ---------------------------------------------------------------------------
// Bucket configuration & reset periods
// ---------------------------------------------------------------------------

#[derive(Debug, Clone)]
pub struct BucketConfig {
    pub bucket: &'static str,
    pub label: &'static str,
    pub model_name: String,
    pub configured: bool,
    pub token_limit: i64,
    pub request_limit: Option<i64>,
    pub search_limit: i64,
    pub reset_timezone: String,
}

pub fn bucket_config(settings: &Settings, bucket: &str) -> BucketConfig {
    let openai_ok = !settings.openai_api_key.trim().is_empty();
    let gemini_ok = !settings.gemini_api_key.trim().is_empty();
    match bucket {
        BUCKET_OPENAI_BULK => BucketConfig {
            bucket: BUCKET_OPENAI_BULK,
            label: bucket_label(BUCKET_OPENAI_BULK),
            model_name: settings.openai_bulk_model.clone(),
            configured: openai_ok,
            token_limit: settings.openai_bulk_daily_token_limit.max(0),
            request_limit: None,
            // strict 모드는 OpenAI 내장 web_search(호출당 과금 가능)를 쓰지 않는다
            search_limit: 0,
            reset_timezone: settings.openai_quota_reset_timezone.clone(),
        },
        BUCKET_OPENAI_PREMIUM => BucketConfig {
            bucket: BUCKET_OPENAI_PREMIUM,
            label: bucket_label(BUCKET_OPENAI_PREMIUM),
            model_name: settings.openai_premium_model.clone(),
            configured: openai_ok,
            token_limit: settings.openai_premium_daily_token_limit.max(0),
            request_limit: None,
            search_limit: 0,
            reset_timezone: settings.openai_quota_reset_timezone.clone(),
        },
        _ => BucketConfig {
            bucket: BUCKET_GEMINI_FREE,
            label: bucket_label(BUCKET_GEMINI_FREE),
            model_name: settings.gemini_model.clone(),
            configured: gemini_ok,
            token_limit: settings.gemini_daily_token_limit.max(0),
            request_limit: Some(settings.gemini_daily_request_limit.max(0)),
            search_limit: settings.gemini_daily_search_limit.max(0),
            reset_timezone: settings.gemini_quota_reset_timezone.clone(),
        },
    }
}

fn zone(tz_name: &str) -> Tz {
    tz_name.parse::<Tz>().unwrap_or_else(|_| {
        tracing::warn!("Unknown quota reset timezone {tz_name:?}; falling back to UTC");
        chrono_tz::UTC
    })
}

fn local_midnight_utc(tz: Tz, date: chrono::NaiveDate) -> DateTime<Utc> {
    let naive = date.and_time(NaiveTime::MIN);
    match tz.from_local_datetime(&naive) {
        chrono::LocalResult::Single(d) => d.with_timezone(&Utc),
        chrono::LocalResult::Ambiguous(a, _) => a.with_timezone(&Utc),
        // 자정이 DST 로 건너뛰어지는 드문 경우: 1시간 뒤 시각
        chrono::LocalResult::None => tz
            .from_local_datetime(&(naive + Duration::hours(1)))
            .earliest()
            .map(|d| d.with_timezone(&Utc))
            .unwrap_or_else(|| naive.and_utc()),
    }
}

/// (start_utc, next_reset_utc) of the current day in `tz_name` (DST-aware).
pub fn period_bounds(tz_name: &str, now: Option<DateTime<Utc>>) -> (DateTime<Utc>, DateTime<Utc>) {
    let tz = zone(tz_name);
    let current = now.unwrap_or_else(Utc::now).with_timezone(&tz);
    let today = current.date_naive();
    let next = today.succ_opt().unwrap_or(today);
    (local_midnight_utc(tz, today), local_midnight_utc(tz, next))
}

/// OPENAI_FALLBACK_MODELS filtered by the strict free-tier guard (free bucket models only).
pub fn effective_openai_fallback_models(settings: &Settings) -> Vec<String> {
    let models = settings.openai_fallback_models_list();
    if !settings.ai_strict_free_tier_guard {
        return models;
    }
    let free = [
        settings.openai_bulk_model.as_str(),
        settings.openai_premium_model.as_str(),
    ];
    let excluded: Vec<&String> = models
        .iter()
        .filter(|m| !free.contains(&m.as_str()))
        .collect();
    if !excluded.is_empty() {
        tracing::warn!(
            "AI_STRICT_FREE_TIER_GUARD: excluding non-free fallback model(s) {excluded:?}"
        );
    }
    models
        .into_iter()
        .filter(|m| free.contains(&m.as_str()))
        .collect()
}

pub fn resolve_provider_preference(settings: &Settings, value: Option<&str>) -> String {
    if let Some(v) = value
        && PROVIDER_PREFERENCES.contains(&v)
    {
        return v.to_string();
    }
    let default = settings.ai_routing_strategy.trim().to_lowercase();
    if PROVIDER_PREFERENCES.contains(&default.as_str()) {
        default
    } else {
        "auto".into()
    }
}

// ---------------------------------------------------------------------------
// Usage stores
// ---------------------------------------------------------------------------

#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct UsageTotals {
    pub tokens: i64,
    pub requests: i64,
    pub searches: i64,
}

impl UsageTotals {
    pub fn plus(self, o: UsageTotals) -> UsageTotals {
        UsageTotals {
            tokens: self.tokens + o.tokens,
            requests: self.requests + o.requests,
            searches: self.searches + o.searches,
        }
    }
}

#[derive(Debug, Clone, PartialEq)]
pub struct UsageEntry {
    pub id: i64,
    pub provider: String,
    pub model_name: String,
    pub task_role: String,
    pub input_tokens: i64,
    pub output_tokens: i64,
    pub total_tokens: i64,
    pub search_calls: i64,
    pub household_id: Option<i64>,
    pub recommendation_id: Option<i64>,
    pub created_at: DateTime<Utc>,
}

impl UsageEntry {
    pub fn new(provider: &str, model_name: &str, task_role: &str, total_tokens: i64) -> Self {
        UsageEntry {
            id: 0,
            provider: provider.into(),
            model_name: model_name.into(),
            task_role: task_role.into(),
            input_tokens: 0,
            output_tokens: 0,
            total_tokens,
            search_calls: 0,
            household_id: None,
            recommendation_id: None,
            created_at: utc_now(),
        }
    }
}

#[async_trait]
pub trait UsageStore: Send + Sync {
    async fn totals(
        &self,
        bucket: &str,
        start: DateTime<Utc>,
        end: DateTime<Utc>,
    ) -> AppResult<UsageTotals>;
    async fn add(&self, entry: &UsageEntry) -> AppResult<()>;
}

/// 각 LLM 호출을 짧은 별도 트랜잭션으로 즉시 기록한다 (호출자 롤백과 무관하게 보존).
pub struct DbUsageStore {
    pub db: Db,
}

pub async fn totals_in_tx(
    tx: &mut Tx,
    bucket: &str,
    start: DateTime<Utc>,
    end: DateTime<Utc>,
) -> AppResult<UsageTotals> {
    let row = tx
        .fetch_one(
            "SELECT COALESCE(SUM(total_tokens), 0) AS tokens, COUNT(id) AS requests, \
             COALESCE(SUM(search_calls), 0) AS searches FROM ai_usage_logs \
             WHERE provider = $1 AND created_at >= $2 AND created_at < $3",
            params![bucket, start, end],
        )
        .await?;
    Ok(UsageTotals {
        tokens: row.get::<Option<i64>>("tokens")?.unwrap_or(0),
        requests: row.get::<Option<i64>>("requests")?.unwrap_or(0),
        searches: row.get::<Option<i64>>("searches")?.unwrap_or(0),
    })
}

pub async fn insert_usage_log(tx: &mut Tx, e: &UsageEntry) -> AppResult<i64> {
    tx.insert_returning_id(
        "INSERT INTO ai_usage_logs (household_id, recommendation_id, provider, model_name, task_role, \
         input_tokens, output_tokens, total_tokens, search_calls, created_at) \
         VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10) RETURNING id",
        params![
            e.household_id,
            e.recommendation_id,
            crate::ai::schema::truncate_chars(&e.provider, 32),
            crate::ai::schema::truncate_chars(&e.model_name, 64),
            crate::ai::schema::truncate_chars(&e.task_role, 32),
            e.input_tokens,
            e.output_tokens,
            e.total_tokens,
            e.search_calls,
            e.created_at
        ],
    )
    .await
}

#[async_trait]
impl UsageStore for DbUsageStore {
    async fn totals(
        &self,
        bucket: &str,
        start: DateTime<Utc>,
        end: DateTime<Utc>,
    ) -> AppResult<UsageTotals> {
        let mut tx = self.db.begin().await?;
        let t = totals_in_tx(&mut tx, bucket, start, end).await?;
        tx.commit().await?;
        Ok(t)
    }

    async fn add(&self, entry: &UsageEntry) -> AppResult<()> {
        let mut tx = self.db.begin().await?;
        insert_usage_log(&mut tx, entry).await?;
        tx.commit().await
    }
}

/// 테스트 / DB 없는 호출자용 메모리 저장소.
#[derive(Default)]
pub struct MemoryUsageStore {
    pub entries: StdMutex<Vec<UsageEntry>>,
}

impl MemoryUsageStore {
    pub fn new(entries: Vec<UsageEntry>) -> Self {
        MemoryUsageStore {
            entries: StdMutex::new(entries),
        }
    }
    pub fn push(&self, e: UsageEntry) {
        self.entries.lock().unwrap().push(e);
    }
    pub fn snapshot(&self) -> Vec<UsageEntry> {
        self.entries.lock().unwrap().clone()
    }
}

#[async_trait]
impl UsageStore for MemoryUsageStore {
    async fn totals(
        &self,
        bucket: &str,
        start: DateTime<Utc>,
        end: DateTime<Utc>,
    ) -> AppResult<UsageTotals> {
        let entries = self.entries.lock().unwrap();
        let rows: Vec<&UsageEntry> = entries
            .iter()
            .filter(|e| e.provider == bucket && start <= e.created_at && e.created_at < end)
            .collect();
        Ok(UsageTotals {
            tokens: rows.iter().map(|e| e.total_tokens).sum(),
            requests: rows.len() as i64,
            searches: rows.iter().map(|e| e.search_calls).sum(),
        })
    }

    async fn add(&self, entry: &UsageEntry) -> AppResult<()> {
        self.push(entry.clone());
        Ok(())
    }
}

// ---------------------------------------------------------------------------
// Bucket status
// ---------------------------------------------------------------------------

fn safe_threshold(settings: &Settings, limit: i64) -> f64 {
    let margin = settings.ai_quota_safety_margin_percent.clamp(0, 100);
    limit as f64 * (100 - margin) as f64 / 100.0
}

/// Python `round(x, 1)` (정확한 십진 전개 기준 반올림, 동률은 짝수 쪽).
pub fn py_round1(x: f64) -> f64 {
    format!("{x:.1}").parse().unwrap_or(x)
}

pub fn build_bucket_status(
    settings: &Settings,
    cfg: &BucketConfig,
    totals: UsageTotals,
    resets_at: DateTime<Utc>,
) -> AiQuotaBucketStatus {
    let tokens_remaining = (cfg.token_limit - totals.tokens).max(0);
    let raw_percent = if cfg.token_limit > 0 {
        totals.tokens as f64 * 100.0 / cfg.token_limit as f64
    } else {
        100.0
    };
    let percent = py_round1(raw_percent.min(100.0));
    let request_pct = match cfg.request_limit {
        Some(l) if l != 0 => totals.requests as f64 * 100.0 / l as f64,
        _ => 0.0,
    };
    let state = if !cfg.configured {
        "UNCONFIGURED"
    } else if cfg.token_limit <= 0
        || totals.tokens as f64 >= safe_threshold(settings, cfg.token_limit)
        || cfg
            .request_limit
            .is_some_and(|l| l <= 0 || totals.requests as f64 >= safe_threshold(settings, l))
    {
        "EXHAUSTED"
    } else if raw_percent.max(request_pct) >= settings.ai_quota_low_percent as f64 {
        "LOW"
    } else {
        "AVAILABLE"
    };
    AiQuotaBucketStatus {
        bucket: cfg.bucket.into(),
        label: cfg.label.into(),
        model_name: cfg.model_name.clone(),
        configured: cfg.configured,
        token_limit: cfg.token_limit,
        tokens_used: totals.tokens,
        tokens_remaining,
        token_usage_percent: percent,
        request_limit: cfg.request_limit,
        requests_used: totals.requests,
        requests_remaining: cfg.request_limit.map(|l| (l - totals.requests).max(0)),
        search_limit: cfg.search_limit,
        searches_used: totals.searches,
        searches_remaining: (cfg.search_limit - totals.searches).max(0),
        status: state.into(),
        resets_at,
    }
}

/// Bucket statuses in fixed order openai_bulk, openai_premium, gemini_free.
pub async fn get_quota_statuses(
    settings: &Settings,
    store: &dyn UsageStore,
    now: Option<DateTime<Utc>>,
    extra: Option<&HashMap<String, UsageTotals>>,
) -> AppResult<Vec<AiQuotaBucketStatus>> {
    let mut out = Vec::with_capacity(3);
    for bucket in BUCKET_ORDER {
        let cfg = bucket_config(settings, bucket);
        let (start, end) = period_bounds(&cfg.reset_timezone, now);
        let mut totals = store.totals(bucket, start, end).await?;
        if let Some(t) = extra.and_then(|e| e.get(bucket)) {
            totals = totals.plus(*t);
        }
        out.push(build_bucket_status(settings, &cfg, totals, end));
    }
    Ok(out)
}

pub fn active_providers(statuses: &[AiQuotaBucketStatus]) -> Vec<String> {
    statuses
        .iter()
        .filter(|s| s.status == "AVAILABLE" || s.status == "LOW")
        .map(|s| s.bucket.clone())
        .collect()
}

// ---------------------------------------------------------------------------
// Reservations (process-wide lock)
// ---------------------------------------------------------------------------

#[derive(Default)]
struct ReservationState {
    next_id: u64,
    entries: HashMap<u64, (String, UsageTotals)>,
}

/// 프로세스 전역(= `AiServices` 단위) 예약 레지스트리.
#[derive(Default)]
pub struct ReservationRegistry {
    state: tokio::sync::Mutex<ReservationState>,
}

impl ReservationRegistry {
    async fn reserved_totals(&self) -> HashMap<String, UsageTotals> {
        reserved_totals_of(&*self.state.lock().await)
    }

    pub async fn len(&self) -> usize {
        self.state.lock().await.entries.len()
    }

    pub async fn is_empty(&self) -> bool {
        self.len().await == 0
    }
}

fn reserved_totals_of(state: &ReservationState) -> HashMap<String, UsageTotals> {
    let mut out: HashMap<String, UsageTotals> = HashMap::new();
    for (bucket, t) in state.entries.values() {
        let e = out.entry(bucket.clone()).or_default();
        *e = e.plus(*t);
    }
    out
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Reservation {
    pub id: u64,
    pub bucket: String,
    pub with_search: bool,
}

fn estimated_tokens(settings: &Settings) -> i64 {
    settings.ai_menu_estimated_tokens_per_run.max(0)
}

fn premium_allowed(settings: &Settings, s: &AiQuotaBucketStatus) -> bool {
    s.status == "AVAILABLE" && s.tokens_remaining >= settings.ai_premium_min_remaining_tokens
}

fn can_afford(settings: &Settings, s: &AiQuotaBucketStatus, est: i64, strict: bool) -> bool {
    if s.status == "UNCONFIGURED" {
        return false;
    }
    if !strict {
        return s.status != "EXHAUSTED" || s.bucket == BUCKET_OPENAI_BULK;
    }
    if s.status == "EXHAUSTED" {
        return false;
    }
    if safe_threshold(settings, s.token_limit) - (s.tokens_used as f64) < est as f64 {
        return false;
    }
    if let Some(l) = s.request_limit
        && (s.requests_used + 1) as f64 > safe_threshold(settings, l)
    {
        return false;
    }
    true
}

fn search_available_of(s: &AiQuotaBucketStatus) -> bool {
    s.search_limit > 0 && s.searches_used < s.search_limit
}

/// Phase 268: 검색 한도가 적은지 — 고른 요리의 링크 찾기처럼 없어도 되는 검색은 이때 하지 않는다(남은 검색은
/// 후보 없이 메뉴를 찾아야 하는 요청에 남긴다). Gemini 버킷이 `LOW` 이하이거나(토큰·요청 수 기준,
/// `AI_QUOTA_LOW_PERCENT`), 오늘 남은 검색 수가 예비분(`AI_LINK_SEARCH_RESERVE`, 기본 4) 이하면 적다고 본다.
/// 후보가 보이는 요청이 대부분이라 예비분은 비율이 아니라 횟수로 둔다(기본 한도 20회면 전과 같이 16회를 쓴
/// 뒤에 멈춘다).
pub fn search_quota_low(settings: &Settings, s: &AiQuotaBucketStatus) -> bool {
    if s.status != "AVAILABLE" || !search_available_of(s) {
        return true;
    }
    s.search_limit - s.searches_used <= settings.ai_link_search_reserve.max(0)
}

pub type StatusMap = HashMap<String, AiQuotaBucketStatus>;

fn to_map(v: Vec<AiQuotaBucketStatus>) -> StatusMap {
    v.into_iter().map(|s| (s.bucket.clone(), s)).collect()
}

// ---------------------------------------------------------------------------
// Per-run usage context (routing + reservation + recording)
// ---------------------------------------------------------------------------

/// 추천 1회 실행 동안 전달되는 라우팅/기록 파사드.
pub struct AiUsageContext {
    pub settings: Arc<Settings>,
    pub store: Arc<dyn UsageStore>,
    pub reservations: Arc<ReservationRegistry>,
    pub household_id: Option<i64>,
    pub recommendation_id: Option<i64>,
    pub provider_preference: String,
    pub strict: bool,
    pub records: Vec<UsageEntry>,
    pub notices: Vec<String>,
    pub synthesis_model: Option<String>,
    pub search_skipped: bool,
    /// Phase 268: 메뉴를 고르기 전에 검색했는지(후보 없이 만드는 요청). 그랬으면 고른 뒤에 또 검색하지 않는다.
    pub research_before_pick: bool,
    /// Phase 112: 작업 전체 마감. LLM 호출마다 남은 시간으로 제한 시간·재시도 대기를 줄인다.
    pub deadline: Option<tokio::time::Instant>,
    /// Phase 112: OpenAI `429 insufficient_quota` 를 받음 → 이번 실행의 나머지 OpenAI 호출을 건너뜀.
    pub openai_insufficient_quota: bool,
    /// Phase 148: 워커 결정 노드가 고른 실행 등급(`route`, 정리한 값). 워커 결과를 쓴 경우에만 채운다.
    pub worker_route: Option<serde_json::Value>,
    /// Phase 242: 실행 요약(단계·수치·코드만). 복사본을 밖에 두면 작업이 끊겨도 그때까지의 값을 저장할 수 있다.
    pub trace: crate::ai::trace::RunTrace,
    /// Phase 257: 이 요청의 응답 형식(메뉴 맨 앞에 `catalog_title` 을 넣은 것). 합성·수리 호출이 같은 것을
    /// 쓴다. `None` 이면 고정 형식(후보 3개 미만·워커 경로).
    pub catalog_schemas: Option<Arc<crate::ai::llm::CatalogSchemas>>,
    /// Phase 257: 이 요청에서 제공자가 그 응답 형식을 거절해 고정 형식으로 다시 불렀는지(그 형식의 호출이
    /// 시간 초과로 끝난 경우도 같다 — 다시 부르지는 않는다). 그 뒤의 호출(다른
    /// 모델·수리)은 모두 고정 형식을 쓴다(`catalog_schemas` 도 비운다).
    pub catalog_schema_fallback: bool,
    /// Phase 257: 마지막으로 성공한 합성·수리 호출이 `catalog_title` 칸이 있는 형식이었는지. 아니면 결과의 그
    /// 칸을 보지 않는다(Phase 256 과 같은 결과).
    pub catalog_choice_in_output: bool,
    /// Phase 56: 아직 해제되지 않은 예약. 작업이 제한 시간으로 중단되면 이 목록을 정산한다.
    held: std::sync::Mutex<Vec<Reservation>>,
}

/// Phase 68: 실행 컨텍스트가 해제되지 않은 예약을 남긴 채 사라지면(패닉 등) 레지스트리에서 지운다.
/// 메모리 예약은 만료가 없어, 남겨 두면 프로세스 재시작 전까지 버킷 사용량이 부풀어 한도를 막는다.
/// 정상 경로는 `release`·`settle_abandoned_reservations`로 이미 비워 두므로 여기서 할 일이 없다.
impl Drop for AiUsageContext {
    fn drop(&mut self) {
        let held = std::mem::take(
            self.held
                .get_mut()
                .unwrap_or_else(|poisoned| poisoned.into_inner()),
        );
        if held.is_empty() {
            return;
        }
        let ids: Vec<u64> = held.iter().map(|r| r.id).collect();
        tracing::warn!(
            "AI usage context dropped with {} unreleased reservation(s); releasing",
            ids.len()
        );
        if let Ok(mut state) = self.reservations.state.try_lock() {
            for id in &ids {
                state.entries.remove(id);
            }
            return;
        }
        let registry = self.reservations.clone();
        if let Ok(handle) = tokio::runtime::Handle::try_current() {
            handle.spawn(async move {
                let mut state = registry.state.lock().await;
                for id in ids {
                    state.entries.remove(&id);
                }
            });
        }
    }
}

impl AiUsageContext {
    pub fn new(
        settings: Arc<Settings>,
        store: Arc<dyn UsageStore>,
        reservations: Arc<ReservationRegistry>,
        provider_preference: Option<&str>,
    ) -> Self {
        let pref = resolve_provider_preference(&settings, provider_preference);
        let strict = settings.ai_strict_free_tier_guard;
        AiUsageContext {
            settings,
            store,
            reservations,
            household_id: None,
            recommendation_id: None,
            provider_preference: pref,
            strict,
            records: vec![],
            notices: vec![],
            synthesis_model: None,
            search_skipped: false,
            research_before_pick: false,
            deadline: None,
            openai_insufficient_quota: false,
            worker_route: None,
            trace: crate::ai::trace::RunTrace::new(),
            catalog_schemas: None,
            catalog_schema_fallback: false,
            catalog_choice_in_output: false,
            held: std::sync::Mutex::new(Vec::new()),
        }
    }

    pub async fn statuses(&self, include_reservations: bool) -> AppResult<StatusMap> {
        let extra = if include_reservations {
            Some(self.reservations.reserved_totals().await)
        } else {
            None
        };
        Ok(to_map(
            get_quota_statuses(&self.settings, &*self.store, None, extra.as_ref()).await?,
        ))
    }

    /// Ordered, usable candidate buckets for a task role.
    pub async fn route(&self, task_role: &str) -> AppResult<Vec<String>> {
        let statuses = self.statuses(true).await?;
        Ok(self.route_with(task_role, &statuses))
    }

    pub fn route_with(&self, task_role: &str, statuses: &StatusMap) -> Vec<String> {
        let mut ordered: Vec<&str> = Vec::new();
        for &b in routing_table(&self.provider_preference, task_role) {
            let mut bucket = b;
            if bucket == BUCKET_OPENAI_PREMIUM
                && !premium_allowed(&self.settings, &statuses[bucket])
            {
                bucket = BUCKET_OPENAI_BULK; // 상위 모델 자동 강등
            }
            if !ordered.contains(&bucket) {
                ordered.push(bucket);
            }
        }
        let est = estimated_tokens(&self.settings);
        let mut usable: Vec<String> = ordered
            .into_iter()
            .filter(|b| can_afford(&self.settings, &statuses[*b], est, self.strict))
            .map(String::from)
            .collect();
        if usable.is_empty()
            && !self.strict
            && statuses[BUCKET_OPENAI_BULK].configured
            && !is_research_role(task_role)
        {
            usable = vec![BUCKET_OPENAI_BULK.to_string()];
        }
        usable
    }

    pub async fn search_available(&self) -> AppResult<bool> {
        Ok(search_available_of(
            &self.statuses(true).await?[BUCKET_GEMINI_FREE],
        ))
    }

    /// Atomically check remaining quota and reserve the run estimate for one call.
    pub async fn reserve(&self, bucket: &str, with_search: bool) -> AppResult<Option<Reservation>> {
        let est = estimated_tokens(&self.settings);
        let mut state = self.reservations.state.lock().await;
        let extra = reserved_totals_of(&state);
        let statuses =
            to_map(get_quota_statuses(&self.settings, &*self.store, None, Some(&extra)).await?);
        let s = &statuses[bucket];
        if !can_afford(&self.settings, s, est, self.strict) {
            return Ok(None);
        }
        if with_search && !search_available_of(s) {
            return Ok(None);
        }
        state.next_id += 1;
        let id = state.next_id;
        state.entries.insert(
            id,
            (
                bucket.to_string(),
                UsageTotals {
                    tokens: est,
                    requests: 1,
                    searches: with_search as i64,
                },
            ),
        );
        let reservation = Reservation {
            id,
            bucket: bucket.to_string(),
            with_search,
        };
        self.held.lock().unwrap().push(reservation.clone());
        Ok(Some(reservation))
    }

    pub async fn release(&self, reservation: Option<Reservation>) {
        if let Some(r) = reservation {
            self.held.lock().unwrap().retain(|h| h.id != r.id);
            self.reservations.state.lock().await.entries.remove(&r.id);
        }
    }

    /// Phase 56: 시간 초과로 끊겨 실제 사용량을 알 수 없는 호출을 예약 추정치
    /// (`AI_MENU_ESTIMATED_TOKENS_PER_RUN`, 요청 1회, 검색 예약 시 검색 1회)로 기록한다.
    /// 상대 서비스는 이미 토큰을 썼을 수 있으므로 0으로 두지 않고 보수적으로 센다.
    pub async fn record_reservation_estimate(&mut self, reservation: &Reservation) -> UsageEntry {
        let est = estimated_tokens(&self.settings);
        let model = bucket_config(&self.settings, &reservation.bucket).model_name;
        self.record(
            &reservation.bucket,
            &model,
            TASK_TIMEOUT_ESTIMATE,
            0,
            0,
            Some(est),
            reservation.with_search as i64,
        )
        .await
    }

    /// Phase 56: 작업이 제한 시간으로 중단되어 해제되지 못한 예약을 추정치로 기록한 뒤 해제한다.
    /// 메모리 예약은 만료가 없으므로 여기서 정리하지 않으면 재시작 전까지 한도를 계속 막는다.
    pub async fn settle_abandoned_reservations(&mut self) -> usize {
        let held: Vec<Reservation> = std::mem::take(&mut *self.held.lock().unwrap());
        for r in &held {
            self.record_reservation_estimate(r).await;
            self.reservations.state.lock().await.entries.remove(&r.id);
        }
        held.len()
    }

    #[allow(clippy::too_many_arguments)]
    pub async fn record(
        &mut self,
        provider: &str,
        model_name: &str,
        task_role: &str,
        input_tokens: i64,
        output_tokens: i64,
        total_tokens: Option<i64>,
        search_calls: i64,
    ) -> UsageEntry {
        let total = match total_tokens {
            Some(t) if t != 0 => t,
            _ => input_tokens + output_tokens,
        };
        let entry = UsageEntry {
            id: 0,
            provider: provider.into(),
            model_name: model_name.into(),
            task_role: task_role.into(),
            input_tokens: input_tokens.max(0),
            output_tokens: output_tokens.max(0),
            total_tokens: total.max(0),
            search_calls: search_calls.max(0),
            household_id: self.household_id,
            recommendation_id: self.recommendation_id,
            created_at: utc_now(),
        };
        self.records.push(entry.clone());
        // Phase 242: 실행 요약의 LLM 호출 수·검색 횟수
        self.trace.add_llm_call(entry.search_calls);
        if let Err(e) = self.store.add(&entry).await {
            tracing::error!("Failed to persist AI usage log (provider={provider}): {e}");
        }
        entry
    }

    pub fn add_notice(&mut self, text: &str) {
        if !self.notices.iter().any(|n| n == text) {
            self.notices.push(text.to_string());
        }
    }

    pub async fn quota_exhausted_error(&self, task_role: &str) -> AppError {
        let statuses = match self.statuses(false).await {
            Ok(s) => s,
            Err(e) => return e,
        };
        let mut exhausted: Vec<String> = Vec::new();
        for &b in routing_table(&self.provider_preference, task_role) {
            let mut bucket = b;
            if bucket == BUCKET_OPENAI_PREMIUM
                && !premium_allowed(&self.settings, &statuses[bucket])
            {
                bucket = BUCKET_OPENAI_BULK;
            }
            if statuses[bucket].configured && !exhausted.iter().any(|x| x == bucket) {
                exhausted.push(bucket.to_string());
            }
        }
        build_free_quota_exhausted_error(
            &self.settings,
            &exhausted,
            &statuses,
            &self.provider_preference,
        )
    }
}

pub fn build_free_quota_exhausted_error(
    settings: &Settings,
    exhausted_buckets: &[String],
    statuses: &StatusMap,
    provider_preference: &str,
) -> AppError {
    let resets: Vec<DateTime<Utc>> = exhausted_buckets
        .iter()
        .filter_map(|b| statuses.get(b).map(|s| s.resets_at))
        .collect();
    let resets_at = resets
        .into_iter()
        .min()
        .or_else(|| statuses.values().map(|s| s.resets_at).min())
        .unwrap_or_else(utc_now);
    AppError::new(FREE_QUOTA_EXHAUSTED_CODE, FREE_QUOTA_EXHAUSTED_MESSAGE, 429).with_details(
        json!({
            "exhausted_buckets": exhausted_buckets,
            "strict_free_tier_guard": settings.ai_strict_free_tier_guard,
            "provider_preference": provider_preference,
            "resets_at": format_datetime(&resets_at),
            "quota_consumed": false,
        }),
    )
}

/// 선점 전 사전 판정: strict 가드에서 필수 SYNTHESIS 단계를 처리할 버킷이 없으면 429.
/// 설정된 버킷이 하나도 없으면 파이프라인이 AI_NOT_CONFIGURED 를 보고한다.
pub async fn ensure_free_quota_available(
    settings: Arc<Settings>,
    store: Arc<dyn UsageStore>,
    reservations: Arc<ReservationRegistry>,
    provider_preference: Option<&str>,
) -> AppResult<()> {
    if !settings.ai_strict_free_tier_guard {
        return Ok(());
    }
    let mut ctx = AiUsageContext::new(settings, store, reservations, provider_preference);
    ctx.strict = true;
    let statuses = ctx.statuses(true).await?;
    if !routing_table(&ctx.provider_preference, TASK_SYNTHESIS)
        .iter()
        .any(|b| statuses[*b].configured)
    {
        return Ok(());
    }
    if !ctx.route_with(TASK_SYNTHESIS, &statuses).is_empty() {
        return Ok(());
    }
    Err(ctx.quota_exhausted_error(TASK_SYNTHESIS).await)
}

// ---------------------------------------------------------------------------
// Summaries and retention
// ---------------------------------------------------------------------------

/// Group usage rows by (provider, model_name, task_role) in first-call order.
pub fn summarize_entries(entries: &[UsageEntry]) -> UsageSummary {
    let mut ordered: Vec<&UsageEntry> = entries.iter().collect();
    ordered.sort_by_key(|e| (e.created_at, e.id));
    let mut groups: Vec<UsageBreakdownEntry> = Vec::new();
    for e in ordered {
        let idx = groups.iter().position(|g| {
            g.provider == e.provider && g.model_name == e.model_name && g.task_role == e.task_role
        });
        let g = match idx {
            Some(i) => &mut groups[i],
            None => {
                groups.push(UsageBreakdownEntry {
                    provider: e.provider.clone(),
                    model_name: e.model_name.clone(),
                    task_role: e.task_role.clone(),
                    request_count: 0,
                    input_tokens: 0,
                    output_tokens: 0,
                    total_tokens: 0,
                    search_calls: 0,
                });
                groups.last_mut().unwrap()
            }
        };
        g.request_count += 1;
        g.input_tokens += e.input_tokens;
        g.output_tokens += e.output_tokens;
        g.total_tokens += e.total_tokens;
        g.search_calls += e.search_calls;
    }
    let mut models: Vec<String> = groups.iter().map(|g| g.model_name.clone()).collect();
    models.sort();
    models.dedup();
    UsageSummary {
        total_tokens: groups.iter().map(|g| g.total_tokens).sum(),
        input_tokens: groups.iter().map(|g| g.input_tokens).sum(),
        output_tokens: groups.iter().map(|g| g.output_tokens).sum(),
        search_calls: groups.iter().map(|g| g.search_calls).sum(),
        models_used: models,
        breakdown: groups,
        route: None,
    }
}

pub async fn summarize_usage(
    tx: &mut Tx,
    recommendation_ids: &[i64],
) -> AppResult<HashMap<i64, UsageSummary>> {
    let mut ids: Vec<i64> = recommendation_ids.to_vec();
    ids.sort();
    ids.dedup();
    let mut result: HashMap<i64, UsageSummary> =
        ids.iter().map(|i| (*i, UsageSummary::default())).collect();
    if ids.is_empty() {
        return Ok(result);
    }
    let placeholders: Vec<String> = (1..=ids.len()).map(|i| format!("${i}")).collect();
    let sql = format!(
        "SELECT id, household_id, recommendation_id, provider, model_name, task_role, input_tokens, \
         output_tokens, total_tokens, search_calls, created_at FROM ai_usage_logs \
         WHERE recommendation_id IN ({}) ORDER BY created_at, id",
        placeholders.join(", ")
    );
    let params: Vec<Value> = ids.iter().map(|i| Value::from(*i)).collect();
    let rows = tx.fetch_all(&sql, params).await?;
    let mut by_rec: HashMap<i64, Vec<UsageEntry>> = HashMap::new();
    for r in rows {
        let Some(rec) = r.get::<Option<i64>>("recommendation_id")? else {
            continue;
        };
        by_rec.entry(rec).or_default().push(UsageEntry {
            id: r.get("id")?,
            provider: r.get("provider")?,
            model_name: r.get("model_name")?,
            task_role: r.get("task_role")?,
            input_tokens: r.get::<Option<i64>>("input_tokens")?.unwrap_or(0),
            output_tokens: r.get::<Option<i64>>("output_tokens")?.unwrap_or(0),
            total_tokens: r.get::<Option<i64>>("total_tokens")?.unwrap_or(0),
            search_calls: r.get::<Option<i64>>("search_calls")?.unwrap_or(0),
            household_id: r.get("household_id")?,
            recommendation_id: Some(rec),
            created_at: r.get("created_at")?,
        });
    }
    for (rec, rows) in by_rec {
        result.insert(rec, summarize_entries(&rows));
    }
    Ok(result)
}

/// AI_USAGE_LOG_RETENTION_DAYS 경과 행 삭제.
pub async fn cleanup_expired_ai_usage_logs_with(db: &Db, retention_days: i64) -> AppResult<u64> {
    let cutoff = utc_now() - Duration::days(retention_days.max(1));
    let mut tx = db.begin().await?;
    let n = tx
        .execute(
            "DELETE FROM ai_usage_logs WHERE created_at < $1",
            params![cutoff],
        )
        .await?;
    tx.commit().await?;
    Ok(n)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn decision_role_routes_cheapest_bucket_first() {
        for pref in PROVIDER_PREFERENCES {
            assert_eq!(
                routing_table(pref, TASK_DECISION),
                &[BUCKET_GEMINI_FREE, BUCKET_OPENAI_BULK]
            );
        }
        assert!(!is_research_role(TASK_DECISION));
    }

    fn all_keys() -> Settings {
        Settings {
            openai_api_key: "sk-test".into(),
            gemini_api_key: "gm-test".into(),
            ai_strict_free_tier_guard: true,
            ai_routing_strategy: "auto".into(),
            ..Settings::default()
        }
    }

    fn store(tokens: &[(&str, i64)]) -> Arc<MemoryUsageStore> {
        let s = MemoryUsageStore::default();
        for (b, t) in tokens {
            s.push(UsageEntry::new(b, "m", TASK_SYNTHESIS, *t));
        }
        Arc::new(s)
    }

    fn ctx(settings: Settings, store: Arc<MemoryUsageStore>, pref: Option<&str>) -> AiUsageContext {
        AiUsageContext::new(
            Arc::new(settings),
            store,
            Arc::new(ReservationRegistry::default()),
            pref,
        )
    }

    fn utc(y: i32, m: u32, d: u32, h: u32, mi: u32, s: u32) -> DateTime<Utc> {
        Utc.with_ymd_and_hms(y, m, d, h, mi, s).unwrap()
    }

    #[test]
    fn period_bounds_utc_and_los_angeles_dst() {
        let now = utc(2026, 12, 8, 10, 0, 0);
        assert_eq!(
            period_bounds("UTC", Some(now)),
            (utc(2026, 12, 8, 0, 0, 0), utc(2026, 12, 9, 0, 0, 0))
        );
        assert_eq!(
            period_bounds("America/Los_Angeles", Some(now)),
            (utc(2026, 12, 8, 8, 0, 0), utc(2026, 12, 9, 8, 0, 0))
        );
        let edge = utc(2026, 12, 8, 7, 59, 59);
        assert_eq!(
            period_bounds("America/Los_Angeles", Some(edge)).1,
            utc(2026, 12, 8, 8, 0, 0)
        );
        let summer = utc(2026, 7, 1, 12, 0, 0);
        assert_eq!(
            period_bounds("America/Los_Angeles", Some(summer)).1,
            utc(2026, 7, 2, 7, 0, 0)
        );
        assert_eq!(
            period_bounds("Mars/Olympus", Some(now)).1,
            utc(2026, 12, 9, 0, 0, 0)
        );
    }

    #[tokio::test]
    async fn usage_outside_reset_period_is_not_counted() {
        let s = all_keys();
        let mut old = UsageEntry::new(BUCKET_OPENAI_BULK, "m", TASK_SYNTHESIS, 999_999);
        old.created_at = utc_now() - Duration::days(2);
        let st = MemoryUsageStore::new(vec![
            old,
            UsageEntry::new(BUCKET_OPENAI_BULK, "m", TASK_SYNTHESIS, 1000),
        ]);
        let bulk = &get_quota_statuses(&s, &st, None, None).await.unwrap()[0];
        assert_eq!(bulk.tokens_used, 1000);
        assert_eq!(bulk.requests_used, 1);
    }

    #[tokio::test]
    async fn quota_statuses_fixed_order_and_unconfigured() {
        let s = Settings::default();
        let statuses = get_quota_statuses(&s, &MemoryUsageStore::default(), None, None)
            .await
            .unwrap();
        assert_eq!(
            statuses
                .iter()
                .map(|s| s.bucket.as_str())
                .collect::<Vec<_>>(),
            BUCKET_ORDER.to_vec()
        );
        assert!(statuses.iter().all(|s| s.status == "UNCONFIGURED"));
        assert!(active_providers(&statuses).is_empty());
        let (bulk, premium, gemini) = (&statuses[0], &statuses[1], &statuses[2]);
        assert_eq!(
            (bulk.model_name.as_str(), bulk.token_limit),
            ("gpt-5.6-luna", 2_000_000)
        );
        assert_eq!(
            (premium.model_name.as_str(), premium.token_limit),
            ("gpt-6-luna", 250_000)
        );
        assert_eq!(gemini.model_name, "gemini-3.8-flash");
        assert_eq!((bulk.request_limit, bulk.requests_remaining), (None, None));
        assert_eq!((bulk.search_limit, bulk.searches_remaining), (0, 0));
        assert_eq!((gemini.request_limit, gemini.search_limit), (Some(20), 20));
        assert_eq!(bulk.label, "OpenAI 대량 (무료)");
        assert_eq!(premium.label, "OpenAI 상위 (무료)");
        assert_eq!(gemini.label, "Gemini 무료");
    }

    #[tokio::test]
    async fn bucket_status_thresholds() {
        let s = all_keys();
        for (tokens, expected, percent) in [
            (0, "AVAILABLE", 0.0),
            (184_320, "AVAILABLE", 9.2),
            (1_599_999, "AVAILABLE", 80.0),
            (1_600_000, "LOW", 80.0),
            (1_799_999, "LOW", 90.0),
            (1_800_000, "EXHAUSTED", 90.0),
            (2_500_000, "EXHAUSTED", 100.0),
        ] {
            let st = store(&[(BUCKET_OPENAI_BULK, tokens)]);
            let bulk = &get_quota_statuses(&s, &*st, None, None).await.unwrap()[0];
            assert_eq!(bulk.status, expected, "{tokens}");
            assert_eq!(bulk.token_usage_percent, percent);
            assert_eq!(bulk.tokens_remaining, (2_000_000 - tokens).max(0));
        }
    }

    #[tokio::test]
    async fn gemini_request_limit_exhausts_but_search_limit_does_not() {
        let s = all_keys();
        let st = MemoryUsageStore::default();
        for _ in 0..18 {
            st.push(UsageEntry::new(
                BUCKET_GEMINI_FREE,
                "g",
                TASK_RECIPE_RESEARCH,
                10,
            ));
        }
        let g = &get_quota_statuses(&s, &st, None, None).await.unwrap()[2];
        assert_eq!(g.status, "EXHAUSTED");
        assert_eq!(g.requests_remaining, Some(2));
        let mut e = UsageEntry::new(BUCKET_GEMINI_FREE, "g", TASK_RECIPE_RESEARCH, 10);
        e.search_calls = 20;
        let g2 = &get_quota_statuses(&s, &MemoryUsageStore::new(vec![e]), None, None)
            .await
            .unwrap()[2];
        assert_eq!(g2.searches_remaining, 0);
        assert_eq!(g2.status, "AVAILABLE");
    }

    #[tokio::test]
    async fn auto_routing_uses_bulk_for_bulk_work_and_premium_only_for_repair() {
        let c = ctx(all_keys(), store(&[]), Some("auto"));
        assert_eq!(
            c.route(TASK_SUPERVISOR).await.unwrap(),
            vec![BUCKET_OPENAI_BULK]
        );
        assert_eq!(
            c.route(TASK_SYNTHESIS).await.unwrap(),
            vec![BUCKET_OPENAI_BULK, BUCKET_GEMINI_FREE]
        );
        assert_eq!(
            c.route(TASK_RECIPE_RESEARCH).await.unwrap(),
            vec![BUCKET_GEMINI_FREE, BUCKET_OPENAI_BULK]
        );
        assert_eq!(
            c.route(TASK_PRICE_RESEARCH).await.unwrap(),
            vec![BUCKET_GEMINI_FREE, BUCKET_OPENAI_BULK]
        );
        assert_eq!(
            c.route(TASK_REPAIR).await.unwrap(),
            vec![BUCKET_OPENAI_PREMIUM, BUCKET_OPENAI_BULK]
        );
    }

    #[tokio::test]
    async fn provider_preference_routes() {
        for (pref, synthesis, repair) in [
            (
                "openai_bulk",
                vec![BUCKET_OPENAI_BULK, BUCKET_GEMINI_FREE],
                vec![BUCKET_OPENAI_BULK],
            ),
            (
                "gemini_free",
                vec![BUCKET_GEMINI_FREE, BUCKET_OPENAI_BULK],
                vec![BUCKET_GEMINI_FREE, BUCKET_OPENAI_BULK],
            ),
            (
                "balanced_premium",
                vec![
                    BUCKET_OPENAI_PREMIUM,
                    BUCKET_OPENAI_BULK,
                    BUCKET_GEMINI_FREE,
                ],
                vec![BUCKET_OPENAI_PREMIUM, BUCKET_OPENAI_BULK],
            ),
        ] {
            let c = ctx(all_keys(), store(&[]), Some(pref));
            assert_eq!(c.route(TASK_SYNTHESIS).await.unwrap(), synthesis);
            assert_eq!(c.route(TASK_REPAIR).await.unwrap(), repair);
            assert_eq!(
                c.route(TASK_SUPERVISOR).await.unwrap(),
                vec![BUCKET_OPENAI_BULK]
            );
            assert_eq!(
                c.route(TASK_RECIPE_RESEARCH).await.unwrap()[0],
                BUCKET_GEMINI_FREE
            );
        }
    }

    #[tokio::test]
    async fn premium_auto_demoted_to_bulk() {
        for (limit, used) in [(250_000, 205_000), (250_000, 240_000), (100_000, 50_000)] {
            let s = Settings {
                openai_premium_daily_token_limit: limit,
                ..all_keys()
            };
            let c = ctx(
                s,
                store(&[(BUCKET_OPENAI_PREMIUM, used)]),
                Some("balanced_premium"),
            );
            assert_eq!(
                c.route(TASK_SYNTHESIS).await.unwrap(),
                vec![BUCKET_OPENAI_BULK, BUCKET_GEMINI_FREE]
            );
            assert_eq!(
                c.route(TASK_REPAIR).await.unwrap(),
                vec![BUCKET_OPENAI_BULK]
            );
        }
    }

    #[tokio::test]
    async fn exhausted_and_unaffordable_buckets_are_skipped() {
        let c = ctx(all_keys(), store(&[(BUCKET_OPENAI_BULK, 1_800_000)]), None);
        assert_eq!(
            c.route(TASK_SYNTHESIS).await.unwrap(),
            vec![BUCKET_GEMINI_FREE]
        );
        let c2 = ctx(all_keys(), store(&[(BUCKET_OPENAI_BULK, 1_770_000)]), None);
        assert_eq!(
            c2.statuses(true).await.unwrap()[BUCKET_OPENAI_BULK].status,
            "LOW"
        );
        assert_eq!(
            c2.route(TASK_SYNTHESIS).await.unwrap(),
            vec![BUCKET_GEMINI_FREE]
        );
        let s3 = Settings {
            gemini_api_key: "".into(),
            ..all_keys()
        };
        let c3 = ctx(s3, store(&[(BUCKET_OPENAI_BULK, 1_800_000)]), None);
        assert!(c3.route(TASK_SYNTHESIS).await.unwrap().is_empty());
        assert!(c3.route(TASK_RECIPE_RESEARCH).await.unwrap().is_empty());
    }

    #[tokio::test]
    async fn non_strict_guard_keeps_calling_bulk_after_limit() {
        let s = Settings {
            ai_strict_free_tier_guard: false,
            gemini_api_key: "".into(),
            ..all_keys()
        };
        let c = ctx(s, store(&[(BUCKET_OPENAI_BULK, 5_000_000)]), None);
        assert!(!c.strict);
        assert_eq!(
            c.route(TASK_SYNTHESIS).await.unwrap(),
            vec![BUCKET_OPENAI_BULK]
        );
    }

    #[tokio::test]
    async fn concurrent_reservations_never_exceed_safe_limit() {
        let s = Settings {
            openai_bulk_daily_token_limit: 200_000,
            ..all_keys()
        };
        let c = Arc::new(ctx(s, store(&[]), None));
        let mut handles = vec![];
        for _ in 0..10 {
            let c = c.clone();
            handles.push(tokio::spawn(async move {
                c.reserve(BUCKET_OPENAI_BULK, false).await.unwrap()
            }));
        }
        let mut granted = vec![];
        for h in handles {
            if let Some(r) = h.await.unwrap() {
                granted.push(r);
            }
        }
        assert_eq!(granted.len(), 4);
        for r in granted {
            c.release(Some(r)).await;
        }
        assert!(
            c.reserve(BUCKET_OPENAI_BULK, false)
                .await
                .unwrap()
                .is_some()
        );
    }

    #[tokio::test]
    async fn abandoned_reservations_are_recorded_as_estimates_and_released() {
        let st = store(&[]);
        let mut c = ctx(all_keys(), st.clone(), None);
        let kept = c.reserve(BUCKET_OPENAI_BULK, false).await.unwrap();
        let done = c.reserve(BUCKET_GEMINI_FREE, true).await.unwrap();
        c.release(done).await;
        assert_eq!(c.reservations.len().await, 1);
        // 해제되지 못한 예약 1건만 추정치로 기록·해제
        assert_eq!(c.settle_abandoned_reservations().await, 1);
        assert!(c.reservations.is_empty().await);
        let rows = st.snapshot();
        assert_eq!(rows.len(), 1);
        assert_eq!(rows[0].provider, BUCKET_OPENAI_BULK);
        assert_eq!(rows[0].task_role, TASK_TIMEOUT_ESTIMATE);
        assert_eq!(rows[0].total_tokens, 40_000);
        assert_eq!(rows[0].search_calls, 0);
        assert_eq!(c.settle_abandoned_reservations().await, 0);
        drop(kept);
    }

    #[tokio::test]
    async fn dropped_context_releases_held_reservations() {
        // Phase 68: 패닉 등으로 해제 없이 사라진 실행 컨텍스트의 예약이 레지스트리에 남지 않는다
        let c = ctx(all_keys(), store(&[]), None);
        let registry = c.reservations.clone();
        let held = c.reserve(BUCKET_OPENAI_BULK, false).await.unwrap();
        assert!(held.is_some());
        assert_eq!(registry.len().await, 1);
        drop(c);
        assert!(registry.is_empty().await);
    }

    #[tokio::test]
    async fn gemini_search_reservation_respects_search_limit() {
        let s = Settings {
            gemini_daily_search_limit: 1,
            ..all_keys()
        };
        let c = ctx(s, store(&[]), None);
        let first = c.reserve(BUCKET_GEMINI_FREE, true).await.unwrap();
        assert!(first.is_some());
        assert!(c.reserve(BUCKET_GEMINI_FREE, true).await.unwrap().is_none());
        c.release(first).await;
        assert!(c.search_available().await.unwrap());
    }

    #[tokio::test]
    async fn pre_check_raises_429_with_details() {
        let s = Arc::new(all_keys());
        let st = store(&[(BUCKET_OPENAI_BULK, 1_900_000)]);
        for _ in 0..18 {
            st.push(UsageEntry::new(BUCKET_GEMINI_FREE, "g", TASK_SYNTHESIS, 1));
        }
        let err = ensure_free_quota_available(s.clone(), st.clone(), Arc::default(), None)
            .await
            .unwrap_err();
        assert_eq!(err.status.as_u16(), 429);
        assert_eq!(err.code, "AI_FREE_QUOTA_EXHAUSTED");
        assert!(err.message.contains("추천 횟수는 차감되지 않았습니다"));
        let d = &err.details;
        assert_eq!(
            d["exhausted_buckets"],
            json!(["openai_bulk", "gemini_free"])
        );
        assert_eq!(d["strict_free_tier_guard"], json!(true));
        assert_eq!(d["provider_preference"], json!("auto"));
        assert_eq!(d["quota_consumed"], json!(false));
        let statuses = to_map(get_quota_statuses(&s, &*st, None, None).await.unwrap());
        let earliest = statuses["openai_bulk"]
            .resets_at
            .min(statuses["gemini_free"].resets_at);
        assert_eq!(d["resets_at"], json!(format_datetime(&earliest)));
        assert!(d["resets_at"].as_str().unwrap().ends_with('Z'));
    }

    #[tokio::test]
    async fn pre_check_skips_when_nothing_configured_or_not_strict() {
        ensure_free_quota_available(
            Arc::new(Settings::default()),
            store(&[]),
            Arc::default(),
            Some("auto"),
        )
        .await
        .unwrap();
        let s = Settings {
            openai_api_key: "sk-test".into(),
            ai_strict_free_tier_guard: false,
            ..Settings::default()
        };
        ensure_free_quota_available(
            Arc::new(s),
            store(&[(BUCKET_OPENAI_BULK, 9_999_999)]),
            Arc::default(),
            Some("auto"),
        )
        .await
        .unwrap();
    }

    #[test]
    fn strict_guard_filters_non_free_fallback_models() {
        let mut s = Settings {
            openai_fallback_models: "gpt-4.1-mini,gpt-6-luna,gpt-4o".into(),
            ai_strict_free_tier_guard: true,
            ..Settings::default()
        };
        assert_eq!(effective_openai_fallback_models(&s), vec!["gpt-6-luna"]);
        s.ai_strict_free_tier_guard = false;
        assert_eq!(
            effective_openai_fallback_models(&s),
            vec!["gpt-4.1-mini", "gpt-6-luna", "gpt-4o"]
        );
    }

    #[test]
    fn resolve_provider_preference_cases() {
        let mut s = Settings::default();
        assert_eq!(
            resolve_provider_preference(&s, Some("gemini_free")),
            "gemini_free"
        );
        s.ai_routing_strategy = "balanced_premium".into();
        assert_eq!(resolve_provider_preference(&s, None), "balanced_premium");
        s.ai_routing_strategy = "nonsense".into();
        assert_eq!(resolve_provider_preference(&s, None), "auto");
    }

    #[test]
    fn summarize_entries_groups_in_first_call_order() {
        let t0 = utc(2026, 12, 8, 11, 0, 0);
        let mk =
            |p: &str, m: &str, r: &str, i: i64, o: i64, t: i64, sc: i64, secs: i64| UsageEntry {
                input_tokens: i,
                output_tokens: o,
                search_calls: sc,
                created_at: t0 + Duration::seconds(secs),
                ..UsageEntry::new(p, m, r, t)
            };
        let entries = vec![
            mk(
                "openai_bulk",
                "gpt-5.6-luna",
                TASK_SYNTHESIS,
                13100,
                3350,
                16450,
                0,
                5,
            ),
            mk(
                "gemini_free",
                "gemini-3.8-flash",
                TASK_RECIPE_RESEARCH,
                2000,
                600,
                2600,
                1,
                0,
            ),
            mk(
                "gemini_free",
                "gemini-3.8-flash",
                TASK_RECIPE_RESEARCH,
                1820,
                610,
                2430,
                1,
                1,
            ),
        ];
        let s = summarize_entries(&entries);
        assert_eq!(
            (
                s.total_tokens,
                s.input_tokens,
                s.output_tokens,
                s.search_calls
            ),
            (21480, 16920, 4560, 2)
        );
        assert_eq!(s.models_used, vec!["gemini-3.8-flash", "gpt-5.6-luna"]);
        assert_eq!(
            s.breakdown
                .iter()
                .map(|b| (b.task_role.as_str(), b.request_count))
                .collect::<Vec<_>>(),
            vec![(TASK_RECIPE_RESEARCH, 2), (TASK_SYNTHESIS, 1)]
        );
        assert_eq!(s.breakdown[0].total_tokens, 5030);
    }

    #[tokio::test]
    async fn context_record_defaults_total_and_persists() {
        let st = store(&[]);
        let mut c = ctx(all_keys(), st.clone(), None);
        c.household_id = Some(7);
        c.recommendation_id = Some(42);
        let e = c
            .record(
                BUCKET_OPENAI_BULK,
                "gpt-5.6-luna",
                TASK_SYNTHESIS,
                100,
                20,
                None,
                0,
            )
            .await;
        assert_eq!(e.total_tokens, 120);
        let snap = st.snapshot();
        assert_eq!(
            (snap[0].household_id, snap[0].recommendation_id),
            (Some(7), Some(42))
        );
        assert_eq!(
            c.statuses(true).await.unwrap()[BUCKET_OPENAI_BULK].tokens_used,
            120
        );
    }

    #[test]
    fn py_round_matches_python() {
        assert_eq!(py_round1(9.216), 9.2);
        assert_eq!(py_round1(79.99995), 80.0);
        assert_eq!(py_round1(82.0), 82.0);
    }
}
