//! `app/api/routers/menu_recommendations.py` 포팅.

use std::collections::{HashMap, HashSet};
use std::panic::AssertUnwindSafe;
use std::sync::Arc;

use axum::extract::{FromRequestParts, RawQuery, State};
use axum::http::StatusCode;
use axum::http::request::Parts;
use axum::response::{IntoResponse, Response};
use axum::routing::{get, post};
use axum::{Json, Router};
use chrono::{DateTime, Duration, TimeZone, Utc};
use futures::FutureExt;
use rust_decimal::Decimal;
use rust_decimal::prelude::ToPrimitive;
use serde_json::{Value, json};
use tracing::Instrument;

use crate::ai::agent::{
    HouseholdInfo, InventoryItem, ProgressSink, generate_menu_recommendation, scrub_error_hint,
    validate_for_storage,
};
use crate::ai::quota::{
    AiUsageContext, DbUsageStore, UsageStore, active_providers, effective_openai_fallback_models,
    ensure_free_quota_available, get_quota_statuses, resolve_provider_preference, summarize_usage,
};
use crate::ai::schema::{
    AddMissingToShoppingResponse, AgentOutput, AiMenuStatusResponse, AiQuotaBucketStatus,
    AiUsageResponse, AiUsageRun, MenuRecommendationRequest, MenuRecommendationResponse,
    NEUTRAL_REGION, RequestConditions, ResponseMenu, UsageSummary, parse_add_to_shopping,
    truncate_chars,
};
use crate::ai::trace::{RunTrace, TraceOutcome};
use crate::auth::HouseholdMember;
use crate::config::AI_MENU_STALE_RUNNING_JOB_MINUTES;
use crate::db::{Db, DbKind, Row, Tx};
use crate::error::{AppError, AppResult, ErrorKind, REQUEST_ID, current_request_id};
use crate::extract::{ApiJson, ApiPath, ClientIp};
use crate::params;
use crate::rate_limit::Bucket;
use crate::routes::menu_preferences::{load_feedback_ratings, load_menu_history, menu_title_key};
use crate::services::activity::{python_json_dumps, record_activity};
use crate::services::categories::{lock_categories_shared, validate_category_code};
use crate::services::household_lock::{HouseholdLockScope, lock_household};
use crate::state::AppState;
use crate::time::{KST, utc_now};

const COUNTED_STATUSES_SQL: &str = "('RUNNING', 'SUCCEEDED')";
// Phase 242: `trace_json`(운영자 전용 실행 요약)은 여기에 넣지 않는다 — 앱이 받는 목록·상세 응답은 그대로다.
pub(super) const REC_COLUMNS: &str = "id, household_id, requested_by, request_context_json, result_json, model_name, \
     created_at, status, progress_stage, error_code, error_message";

pub fn router() -> Router<AppState> {
    let base = "/households/{household_id}/menu-recommendations";
    Router::new()
        .route(&format!("{base}/status"), get(get_ai_menu_status))
        .route(&format!("{base}/usage"), get(get_ai_usage))
        .route(
            base,
            post(create_menu_recommendation).get(list_menu_recommendations),
        )
        .route(
            &format!("{base}/{{recommendation_id}}"),
            get(get_menu_recommendation),
        )
        .route(
            &format!("{base}/{{recommendation_id}}/add-to-shopping"),
            post(add_missing_ingredients_to_shopping),
        )
}

// ---------------------------------------------------------------------------
// Extractors / query parsing
// ---------------------------------------------------------------------------

/// `Depends(limit_ai_menu)` — 인증/구성원 확인보다 먼저 실행된다.
pub struct AiMenuRateLimit;

impl FromRequestParts<AppState> for AiMenuRateLimit {
    type Rejection = AppError;

    async fn from_request_parts(
        parts: &mut Parts,
        state: &AppState,
    ) -> Result<Self, Self::Rejection> {
        let Ok(ClientIp(ip)) = ClientIp::from_request_parts(parts, state).await;
        state.check_rate_limit(Bucket::AiMenu, &ip)?;
        Ok(AiMenuRateLimit)
    }
}

pub(super) fn query_map(raw: &Option<String>) -> HashMap<String, String> {
    let mut out = HashMap::new();
    if let Some(q) = raw {
        for pair in q.split('&').filter(|p| !p.is_empty()) {
            let (k, v) = pair.split_once('=').unwrap_or((pair, ""));
            let dec = |s: &str| {
                urlencoding::decode(&s.replace('+', " "))
                    .map(|c| c.into_owned())
                    .unwrap_or_else(|_| s.to_string())
            };
            out.insert(dec(k), dec(v));
        }
    }
    out
}

/// `Query(default=.., ge=1, le=50)` 정수.
pub(super) fn query_limit(q: &HashMap<String, String>, default: i64, max: i64) -> AppResult<i64> {
    let Some(raw) = q.get("limit") else {
        return Ok(default);
    };
    let v: i64 = raw.trim().parse().map_err(|_| {
        AppError::validation_typed(
            &["query", "limit"],
            "int_parsing",
            "Input should be a valid integer, unable to parse string as an integer",
        )
    })?;
    if v < 1 {
        return Err(AppError::validation_typed(
            &["query", "limit"],
            "greater_than_equal",
            "Input should be greater than or equal to 1",
        ));
    }
    if v > max {
        return Err(AppError::validation_typed(
            &["query", "limit"],
            "less_than_equal",
            format!("Input should be less than or equal to {max}"),
        ));
    }
    Ok(v)
}

/// Pydantic lax bool 파싱.
pub(super) fn query_bool(q: &HashMap<String, String>, key: &str) -> AppResult<bool> {
    let Some(raw) = q.get(key) else {
        return Ok(false);
    };
    match raw.trim().to_lowercase().as_str() {
        "1" | "true" | "t" | "yes" | "y" | "on" => Ok(true),
        "0" | "false" | "f" | "no" | "n" | "off" => Ok(false),
        _ => Err(AppError::validation_typed(
            &["query", key],
            "bool_parsing",
            "Input should be a valid boolean, unable to interpret input",
        )),
    }
}

pub(super) fn created(v: impl serde::Serialize) -> Response {
    (StatusCode::CREATED, Json(v)).into_response()
}

// ---------------------------------------------------------------------------
// Helpers
// ---------------------------------------------------------------------------

pub(super) struct RecRow {
    pub(super) id: i64,
    pub(super) household_id: i64,
    pub(super) requested_by: i64,
    pub(super) request_context_json: String,
    pub(super) result_json: String,
    pub(super) model_name: String,
    pub(super) created_at: DateTime<Utc>,
    pub(super) status: Option<String>,
    pub(super) progress_stage: Option<String>,
    pub(super) error_code: Option<String>,
    pub(super) error_message: Option<String>,
}

impl RecRow {
    pub(super) fn from_row(r: &Row) -> AppResult<Self> {
        Ok(RecRow {
            id: r.get("id")?,
            household_id: r.get("household_id")?,
            requested_by: r.get("requested_by")?,
            request_context_json: r.get("request_context_json")?,
            result_json: r.get("result_json")?,
            model_name: r.get("model_name")?,
            created_at: r.get("created_at")?,
            status: r.get("status")?,
            progress_stage: r.get("progress_stage")?,
            error_code: r.get("error_code")?,
            error_message: r.get("error_message")?,
        })
    }

    pub(super) fn status(&self) -> String {
        self.status
            .clone()
            .filter(|s| !s.is_empty())
            .unwrap_or_else(|| "SUCCEEDED".into())
    }
}

/// Phase 148: 저장 결과 JSON 에 워커 실행 등급(`route`)을 메타데이터 키로 덧붙인다. 마이그레이션 없이
/// `result_json` 에 두며, `AgentOutput` 파서는 모르는 키를 무시한다.
fn result_json_with_route(output: &AgentOutput, route: Option<&Value>) -> String {
    let Some(route) = route else {
        return output.to_json_string();
    };
    let mut v: Value = serde_json::to_value(output).expect("serialize agent output");
    if let Some(o) = v.as_object_mut() {
        o.insert("route".into(), route.clone());
    }
    v.to_string()
}

/// Phase 148: 저장 결과의 `route`(다시 정리). 없거나 형식이 틀리면 `None`.
fn stored_route(result_json: &str) -> Option<Value> {
    let v: Value = serde_json::from_str(result_json).ok()?;
    crate::ai::worker::parse_route(v.get("route"))
}

fn usage_with_route(usage: Option<UsageSummary>, row: &RecRow) -> UsageSummary {
    let mut usage = usage.unwrap_or_default();
    usage.route = stored_route(&row.result_json);
    usage
}

/// Phase 164: 응답할 추천들의 메뉴 이름 키에 대한 가구 평가 {title_key: rating}.
pub(super) async fn load_feedback_for_rows(
    tx: &mut Tx,
    household_id: i64,
    rows: &[&RecRow],
) -> AppResult<HashMap<String, String>> {
    let mut keys: Vec<String> = Vec::new();
    for row in rows {
        if let Ok(out) = AgentOutput::from_json_str(&row.result_json) {
            keys.extend(out.menus.iter().map(|m| menu_title_key(&m.title).1));
        }
    }
    load_feedback_ratings(tx, household_id, keys).await
}

pub(super) fn to_response(
    row: &RecRow,
    nickname: Option<String>,
    usage: Option<UsageSummary>,
    feedback: &HashMap<String, String>,
) -> MenuRecommendationResponse {
    let parsed = AgentOutput::from_json_str(&row.result_json)
        .unwrap_or_else(|_| AgentOutput::with_menus(NEUTRAL_REGION, vec![]));
    let menus = parsed
        .menus
        .into_iter()
        .map(|menu| ResponseMenu {
            feedback: feedback.get(&menu_title_key(&menu.title).1).cloned(),
            menu,
        })
        .collect();
    MenuRecommendationResponse {
        id: row.id,
        household_id: row.household_id,
        requested_by_nickname: nickname,
        shared_from_other_member: false,
        model_name: row.model_name.clone(),
        status: row.status(),
        progress_stage: row.progress_stage.clone(),
        error_code: row.error_code.clone(),
        error_message: row.error_message.clone(),
        // Phase 261: 동네 기능을 없앴다 — 예전에 저장된 결과의 지역 이름(좌표가 붙은 것 포함)도 싣지 않고
        // 언제나 같은 값을 돌려준다(저장된 행은 건드리지 않는다).
        resolved_region: NEUTRAL_REGION.into(),
        fridge_only: parsed.fridge_only,
        selected_item_ids: parsed.selected_item_ids,
        selected_item_names: parsed.selected_item_names,
        fallback_notice: parsed.fallback_notice,
        menus,
        usage_summary: usage_with_route(usage, row),
        created_at: row.created_at,
        request_conditions: RequestConditions::from_context_json(&row.request_context_json),
    }
}

/// Phase 24 이전 레코드는 기본 전략 auto 로 표시.
fn stored_provider_preference(row: &RecRow) -> String {
    let ctx: Value = serde_json::from_str(if row.request_context_json.is_empty() {
        "{}"
    } else {
        &row.request_context_json
    })
    .unwrap_or(Value::Null);
    match ctx.get("provider_preference") {
        Some(Value::String(s)) if !s.is_empty() => s.clone(),
        _ => "auto".into(),
    }
}

pub(super) async fn load_nicknames(
    tx: &mut Tx,
    rows: &[RecRow],
) -> AppResult<HashMap<i64, String>> {
    let mut ids: Vec<i64> = rows.iter().map(|r| r.requested_by).collect();
    ids.sort();
    ids.dedup();
    if ids.is_empty() {
        return Ok(HashMap::new());
    }
    let ph: Vec<String> = (1..=ids.len()).map(|i| format!("${i}")).collect();
    let sql = format!(
        "SELECT id, nickname FROM users WHERE id IN ({})",
        ph.join(", ")
    );
    let params = ids.iter().map(|i| crate::db::Value::from(*i)).collect();
    let mut out = HashMap::new();
    for r in tx.fetch_all(&sql, params).await? {
        out.insert(r.get::<i64>("id")?, r.get::<String>("nickname")?);
    }
    Ok(out)
}

pub(super) fn kst_today_bounds_utc() -> (DateTime<Utc>, DateTime<Utc>) {
    let now_kst = utc_now().with_timezone(&KST);
    let start = KST
        .from_local_datetime(&now_kst.date_naive().and_hms_opt(0, 0, 0).unwrap())
        .single()
        .unwrap();
    let end = start + Duration::days(1);
    (start.with_timezone(&Utc), end.with_timezone(&Utc))
}

/// `AI_MENU_STALE_RUNNING_JOB_MINUTES` 넘게 `RUNNING` 으로 남은 작업을 `FAILED`(`AI_JOB_STALE`)로 바꾼다.
/// `household_id` 가 `None` 이면 모든 가구 대상(주기 정리 작업). 바뀐 행 수를 반환한다.
async fn reap_stale_running_jobs_in(tx: &mut Tx, household_id: Option<i64>) -> AppResult<u64> {
    let cutoff = utc_now() - Duration::minutes(AI_MENU_STALE_RUNNING_JOB_MINUTES);
    let mut sql = String::from(
        "UPDATE menu_recommendations SET status = 'FAILED', progress_stage = $1, error_code = $2, error_message = $3 \
         WHERE status = 'RUNNING' AND created_at < $4",
    );
    let mut params = params![
        "시간 초과",
        "AI_JOB_STALE",
        "이전 추천 작업이 비정상 종료되어 자동 정리되었습니다. 다시 시도해 주세요.",
        cutoff
    ];
    if let Some(hh) = household_id {
        sql.push_str(" AND household_id = $5");
        params.push(crate::db::Value::from(hh));
    }
    tx.execute(&sql, params).await
}

async fn reap_stale_running_jobs(tx: &mut Tx, household_id: i64) -> AppResult<()> {
    reap_stale_running_jobs_in(tx, Some(household_id)).await?;
    Ok(())
}

/// Phase 85: 서버가 시작될 때 `RUNNING` 으로 남은 작업을 모두 `FAILED`(`AI_JOB_STALE`)로 바꾼다.
///
/// 작업은 서버 프로세스 메모리에서만 돌므로(단일 인스턴스) 시작 시점의 `RUNNING` 은 모두 이전 프로세스가
/// 끝내지 못한 작업이다. 배포로 끊긴 작업을 앱이 260초 동안 기다리거나 일일 한도에 세던 문제를 막는다.
pub async fn fail_interrupted_jobs_on_startup(db: &Db) -> AppResult<u64> {
    let mut tx = db.begin().await?;
    let n = tx
        .execute(
            "UPDATE menu_recommendations SET status = 'FAILED', progress_stage = $1, error_code = $2, error_message = $3 \
             WHERE status = 'RUNNING'",
            params![
                "중단",
                "AI_JOB_STALE",
                "서버가 다시 시작되어 추천 작업이 중단되었습니다. 다시 시도해 주세요."
            ],
        )
        .await?;
    tx.commit().await?;
    Ok(n)
}

/// Phase 56: 서버 재시작 등으로 `RUNNING` 으로 남은 작업을 모든 가구에서 정리한다 (주기 정리 작업용).
pub async fn reap_all_stale_running_jobs(db: &Db) -> AppResult<u64> {
    let mut tx = db.begin().await?;
    let n = reap_stale_running_jobs_in(&mut tx, None).await?;
    tx.commit().await?;
    Ok(n)
}

/// Phase 137: 진행 중 작업을 다시 돌려줄 때 붙이는 응답 머리글.
pub const REUSED_JOB_HEADER: &str = "ai-job-reused";

/// Phase 137: 오래된 `RUNNING` 을 먼저 정리한 뒤, 가구의 `AI_MENU_STALE_RUNNING_JOB_MINUTES` 안에 만든
/// 가장 최근 `RUNNING` 작업을 찾는다.
async fn find_reusable_running_job(tx: &mut Tx, household_id: i64) -> AppResult<Option<RecRow>> {
    reap_stale_running_jobs(tx, household_id).await?;
    let cutoff = utc_now() - Duration::minutes(AI_MENU_STALE_RUNNING_JOB_MINUTES);
    tx.fetch_optional(
        &format!(
            "SELECT {REC_COLUMNS} FROM menu_recommendations \
             WHERE household_id = $1 AND status = 'RUNNING' AND created_at >= $2 \
             ORDER BY created_at DESC, id DESC LIMIT 1"
        ),
        params![household_id, cutoff],
    )
    .await?
    .as_ref()
    .map(RecRow::from_row)
    .transpose()
}

struct DailyUsage {
    daily_limit: i64,
    used_today: i64,
    remaining_today: i64,
    resets_at: DateTime<Utc>,
    today_recommendation_id: Option<i64>,
}

async fn get_daily_usage(
    tx: &mut Tx,
    settings: &crate::config::Settings,
    household_id: i64,
) -> AppResult<DailyUsage> {
    reap_stale_running_jobs(tx, household_id).await?;
    let (start, end) = kst_today_bounds_utc();
    let rows = tx
        .fetch_all(
            &format!(
                "SELECT id FROM menu_recommendations WHERE household_id = $1 AND created_at >= $2 AND created_at < $3 \
                 AND status IN {COUNTED_STATUSES_SQL} AND model_name <> $4 ORDER BY created_at DESC, id DESC"
            ),
            // Phase 270: 후보에서 직접 골라 만든 추천(AI 호출 없음)은 하루 AI 추천 횟수에 세지 않는다
            params![
                household_id,
                start,
                end,
                crate::routes::menu_catalog::CATALOG_MODEL_NAME
            ],
        )
        .await?;
    let daily_limit = settings.ai_menu_daily_limit_per_household.max(0);
    let used_today = rows.len() as i64;
    let remaining_today = if daily_limit > 0 {
        (daily_limit - used_today).max(0)
    } else {
        999
    };
    let today_recommendation_id = match rows.first() {
        Some(r) => Some(r.get::<i64>("id")?),
        None => None,
    };
    Ok(DailyUsage {
        daily_limit,
        used_today,
        remaining_today,
        resets_at: end,
        today_recommendation_id,
    })
}

fn daily_limit_error(u: &DailyUsage) -> AppError {
    AppError::new(
        "AI_DAILY_LIMIT_REACHED",
        format!(
            "오늘의 AI 메뉴 추천은 하루 {}회만 이용할 수 있습니다. 내일 0시(KST)에 초기화되며, 오늘 받은 추천 결과를 가족과 함께 확인해 주세요.",
            u.daily_limit
        ),
        429,
    )
    .with_details(json!({
        "daily_limit": u.daily_limit,
        "used_today": u.used_today,
        "remaining_today": u.remaining_today,
        // Python datetime.isoformat() (UTC aware)
        "resets_at": u.resets_at.format("%Y-%m-%dT%H:%M:%S+00:00").to_string(),
        "today_recommendation_id": u.today_recommendation_id,
    }))
}

pub(super) async fn get_recommendation_or_404(
    tx: &mut Tx,
    household_id: i64,
    recommendation_id: i64,
) -> AppResult<RecRow> {
    let row = tx
        .fetch_optional(
            &format!("SELECT {REC_COLUMNS} FROM menu_recommendations WHERE id = $1"),
            params![recommendation_id],
        )
        .await?;
    match row {
        Some(r) => {
            let rec = RecRow::from_row(&r)?;
            if rec.household_id != household_id {
                return Err(not_found());
            }
            Ok(rec)
        }
        None => Err(not_found()),
    }
}

fn not_found() -> AppError {
    AppError::new(
        "MENU_RECOMMENDATION_NOT_FOUND",
        "메뉴 추천 기록을 찾을 수 없습니다.",
        404,
    )
}

/// Validate selected_item_ids / fridge_only BEFORE reserving the daily quota.
async fn validate_phase23_inputs(
    tx: &mut Tx,
    household_id: i64,
    payload: &MenuRecommendationRequest,
) -> AppResult<Vec<String>> {
    let ids = &payload.selected_item_ids;
    let mut names = Vec::new();
    if !ids.is_empty() {
        let ph: Vec<String> = (0..ids.len()).map(|i| format!("${}", i + 2)).collect();
        let sql = format!(
            "SELECT id, name FROM items WHERE household_id = $1 AND status = 'ACTIVE' AND id IN ({})",
            ph.join(", ")
        );
        let mut params = params![household_id];
        params.extend(ids.iter().map(|i| crate::db::Value::from(*i)));
        let mut by_id: HashMap<i64, String> = HashMap::new();
        for r in tx.fetch_all(&sql, params).await? {
            by_id.insert(r.get("id")?, r.get("name")?);
        }
        if by_id.len() != ids.len() {
            return Err(AppError::new(
                "INVALID_SELECTED_ITEMS",
                "선택한 식재료 중 현재 냉장고에서 사용할 수 없는 항목이 있습니다. 식재료 목록을 새로고침한 뒤 다시 선택해 주세요.",
                400,
            ));
        }
        names = ids.iter().map(|i| by_id[i].clone()).collect();
    }
    if payload.fridge_only && ids.is_empty() {
        let has_active = tx
            .fetch_optional(
                "SELECT id FROM items WHERE household_id = $1 AND status = 'ACTIVE' LIMIT 1",
                params![household_id],
            )
            .await?;
        if has_active.is_none() {
            return Err(AppError::new(
                "EMPTY_FRIDGE_INVENTORY",
                "냉장고에 보유 중인 식재료가 없어 냉장고 재료 전용 추천을 할 수 없습니다. 식재료를 먼저 등록하거나 장보기 포함 추천을 이용해 주세요.",
                400,
            ));
        }
    }
    Ok(names)
}

async fn load_household(
    tx: &mut Tx,
    household_id: i64,
    for_update: bool,
) -> AppResult<HouseholdInfo> {
    let lock = if for_update && tx.kind() == DbKind::Postgres {
        " FOR UPDATE"
    } else {
        ""
    };
    tx.fetch_optional(
        // Phase 261: 가구 지역·단골 마트 열은 읽지 않는다(가구가 있는지 확인하고 행을 잠그기만 한다)
        &format!("SELECT id FROM households WHERE id = $1{lock}"),
        params![household_id],
    )
    .await?
    .ok_or_else(|| AppError::new("NOT_FOUND", "가구를 찾을 수 없습니다.", 404))?;
    Ok(HouseholdInfo {
        history: Default::default(),
    })
}

pub(super) async fn load_active_items(
    tx: &mut Tx,
    household_id: i64,
) -> AppResult<Vec<InventoryItem>> {
    let rows = tx
        .fetch_all(
            // Phase 142: 긴급도 점수용 개봉일(ACTIVE 묶음 중 가장 이른 값)·보관 장소 유형
            "SELECT i.id, i.name, i.category, i.quantity, i.unit, i.expiry_date, i.memo, \
             sl.storage_type AS storage_type, \
             (SELECT MIN(l.opened_at) FROM item_lots l \
              WHERE l.item_id = i.id AND l.status = 'ACTIVE') AS opened_at \
             FROM items i LEFT JOIN storage_locations sl ON sl.id = i.location_id \
             WHERE i.household_id = $1 AND i.status = 'ACTIVE' ORDER BY i.id",
            params![household_id],
        )
        .await?;
    rows.iter()
        .map(|r| {
            Ok(InventoryItem {
                id: r.get("id")?,
                name: r.get("name")?,
                category: r.get("category")?,
                quantity: r.get::<Decimal>("quantity")?.to_f64().unwrap_or(0.0),
                unit: r.get("unit")?,
                expiry_date: r.get("expiry_date")?,
                memo: r.get("memo")?,
                opened_at: r.get("opened_at")?,
                storage_type: r.get("storage_type")?,
            })
        })
        .collect()
}

// ---------------------------------------------------------------------------
// Job execution
// ---------------------------------------------------------------------------

struct DbProgress {
    state: AppState,
    recommendation_id: i64,
}

#[async_trait::async_trait]
impl ProgressSink for DbProgress {
    async fn update(&self, stage: &str) {
        let r: AppResult<()> = async {
            let mut tx = self.state.db.begin().await?;
            tx.execute(
                // Phase 85: 끝난(정리·성공·실패) 작업의 단계는 늦은 진행 알림이 덮어쓰지 않는다.
                "UPDATE menu_recommendations SET progress_stage = $1 WHERE id = $2 AND status = 'RUNNING'",
                params![truncate_chars(stage, 100), self.recommendation_id],
            )
            .await?;
            tx.commit().await
        }
        .await;
        if let Err(e) = r {
            tracing::warn!(
                "progress update failed (id={}): {}",
                self.recommendation_id,
                e.message
            );
        }
    }
}

/// Phase 119: AI 작업을 요청 id 범위(`REQUEST_ID`)와 `ai_job` 추적 구간(추천 id·요청 id) 안에서 실행한다.
/// `tokio::spawn`은 task-local을 물려받지 않으므로 띄우기 전에 요청 id를 잡아 둔다.
fn spawn_ai_job<F>(recommendation_id: i64, job: F) -> tokio::task::JoinHandle<F::Output>
where
    F: std::future::Future + Send + 'static,
    F::Output: Send + 'static,
{
    let request_id = current_request_id();
    // Phase 241: 이 구간은 만들 때의 요청 구간(`req`)을 부모로 삼으므로 요청이 끝난 뒤에도 로그 줄에 요청 구간이 함께 붙는다.
    let span = tracing::info_span!(
        "ai_job",
        recommendation_id,
        request_id = request_id.as_deref().unwrap_or("-")
    );
    match request_id {
        Some(id) => tokio::spawn(REQUEST_ID.scope(id, job).instrument(span)),
        None => tokio::spawn(job.instrument(span)),
    }
}

/// Phase 119: 동기 요청이 돌려주는 AI 오류에서 공급자 원문(`hint`)·예외 타입·모델 이름을 뺀다.
/// 비동기 작업(Phase 85)·워커 경로(Phase 86)와 같은 규칙이며, 원문은 `mark_failed`가 가려서 로그에 남긴다.
pub fn client_facing_ai_error(mut err: AppError) -> AppError {
    if matches!(err.kind, ErrorKind::App) {
        for key in ["hint", "error_type", "model"] {
            err.details.remove(key);
        }
    }
    err
}

async fn mark_failed(
    state: &AppState,
    recommendation_id: i64,
    err: &AppError,
    trace: &RunTrace,
    request_id: Option<&str>,
) {
    let (code, message) = match &err.kind {
        ErrorKind::Internal { error_type } => (
            "AI_RECOMMENDATION_FAILED".to_string(),
            format!("오늘의 메뉴 추천 중 오류가 발생했습니다 ({error_type})."),
        ),
        _ => {
            // Phase 85: AI 제공자 오류 원문(가린 키 일부·요청 내용 등)은 가구 구성원 모두가 보는 저장
            // 메시지에 붙이지 않고 서버 로그에만 남긴다.
            if let Some(hint) = err.details.get("hint").filter(|h| match h {
                Value::Null => false,
                Value::String(s) => !s.is_empty(),
                _ => true,
            }) {
                let hint = match hint {
                    Value::String(s) => s.clone(),
                    other => other.to_string(),
                };
                tracing::warn!(
                    "AI menu job {recommendation_id} failed ({}): {}",
                    err.code,
                    scrub_error_hint(&hint, 500)
                );
            }
            (truncate_chars(&err.code, 64), err.message.clone())
        }
    };
    // Phase 242: 실패한 실행의 요약(어느 단계까지 갔는지·오류 코드)을 같은 문장으로 저장한다.
    // 만들지 못하면 NULL 로 두고 실패 기록은 그대로 한다.
    let trace_json = trace.build(&TraceOutcome {
        request_id,
        menus_returned: None,
        error_code: Some(&code),
    });
    let r: AppResult<u64> = async {
        let mut tx = state.db.begin().await?;
        // Phase 56: 이미 끝난(정리·성공) 작업은 덮어쓰지 않는다.
        let n = tx
            .execute(
                "UPDATE menu_recommendations SET status = 'FAILED', progress_stage = $1, error_code = $2, error_message = $3, \
                 trace_json = $4 WHERE id = $5 AND status = 'RUNNING'",
                params![
                    "실패",
                    code.clone(),
                    truncate_chars(&message, 500),
                    trace_json,
                    recommendation_id
                ],
            )
            .await?;
        tx.commit().await?;
        Ok(n)
    }
    .await;
    if let Ok(0) = r {
        tracing::warn!(
            "menu recommendation {recommendation_id} is no longer RUNNING; FAILED ({code}) not recorded"
        );
    }
    if let Err(e) = r {
        tracing::error!(
            "failed to mark menu recommendation {recommendation_id} FAILED: {}",
            e.message
        );
    }
}

fn job_deadline_error(deadline: std::time::Duration) -> AppError {
    AppError::new(
        "AI_TIMEOUT",
        format!(
            "AI 메뉴 추천이 제한 시간({}초) 안에 끝나지 않았습니다. 잠시 후 다시 시도해 주세요.",
            deadline.as_secs()
        ),
        504,
    )
}

fn job_stale_error() -> AppError {
    AppError::new(
        "AI_JOB_STALE",
        "이전 추천 작업이 비정상 종료되어 자동 정리되었습니다. 다시 시도해 주세요.",
        504,
    )
}

/// 파이프라인 실행 + SUCCEEDED 기록 (+ 활동 로그). 실패 시 FAILED 로 기록하고 에러 반환.
/// LLM 호출 동안에는 트랜잭션을 열어 두지 않는다.
async fn execute_recommendation(
    state: &AppState,
    recommendation_id: i64,
    household_id: i64,
    user_id: i64,
    payload: &MenuRecommendationRequest,
    progress: Option<&dyn ProgressSink>,
) -> AppResult<()> {
    // Phase 85: 제한 시간은 가구·품목을 읽기 전(DB 연결 대기 포함)부터 센다. 오래된 작업 정리 기준(5분)을
    // 넘겨 끝난 뒤 결과를 쓰려는 일이 없게 한다.
    let job_started = std::time::Instant::now();
    // Phase 242: 실행 요약(운영자 전용). 작업 밖에 두어 제한 시간·패닉으로 끊겨도 그때까지의 단계를 저장한다.
    let trace = RunTrace::new();
    let request_id = current_request_id();
    let job = async {
        trace.stage("load_context");
        let mut tx = state.db.begin().await?;
        let mut household = load_household(&mut tx, household_id, false).await?;
        let items = load_active_items(&mut tx, household_id).await?;
        // Phase 145: 최근 추천·요리 기록과 가구 못 먹는 재료
        household.history =
            load_menu_history(&mut tx, household_id, Some(recommendation_id)).await?;
        tx.commit().await?;

        let store: Arc<dyn UsageStore> = Arc::new(DbUsageStore {
            db: state.db.clone(),
        });
        let mut ctx = AiUsageContext::new(
            state.settings.clone(),
            store,
            state.ai.reservations.clone(),
            payload.provider_preference.as_deref(),
        );
        ctx.household_id = Some(household_id);
        ctx.recommendation_id = Some(recommendation_id);
        ctx.trace = trace.clone();
        // Phase 56: 생성 전체를 오래된 작업 정리 기준보다 짧은 제한 시간으로 감싼다.
        let deadline = state.settings.ai_menu_job_deadline();
        let remaining = deadline.saturating_sub(job_started.elapsed());
        // Phase 112: LLM 호출이 남은 시간 안에서 제한 시간·재시도 대기를 줄이도록 마감을 넘긴다.
        ctx.deadline = Some(tokio::time::Instant::now() + remaining);
        let generated = tokio::time::timeout(
            remaining,
            generate_menu_recommendation(
                &state.ai, &household, &items, payload, progress, &mut ctx,
            ),
        )
        .await;
        let (output, model_name) = match generated {
            Ok(r) => r?,
            Err(_) => {
                let settled = ctx.settle_abandoned_reservations().await;
                tracing::warn!(
                    "AI menu job {recommendation_id} exceeded {}s deadline; {settled} in-flight reservation(s) recorded as estimates",
                    deadline.as_secs()
                );
                return Err(job_deadline_error(deadline));
            }
        };

        // Phase 112: 다시 읽을 수 없는 결과는 저장하지 않고 실패로 기록한다(빈 메뉴로 보이며 한도 차감 방지).
        validate_for_storage(&output, Some(recommendation_id))?;
        // Phase 112: `model_name` 열은 VARCHAR(64) — 워커가 준 긴 이름에 PG 가 거절했다.
        let model_name = truncate_chars(&model_name, 64);
        // Phase 242: 결과와 같은 문장으로 실행 요약을 저장한다(만들지 못하면 NULL — 추천은 그대로 성공).
        let trace_json = trace.build(&TraceOutcome {
            request_id: request_id.as_deref(),
            menus_returned: Some(output.menus.len()),
            error_code: None,
        });

        let mut tx = state.db.begin().await?;
        let updated = tx
            .execute(
                "UPDATE menu_recommendations SET result_json = $1, model_name = $2, status = 'SUCCEEDED', \
                 progress_stage = $3, error_code = NULL, error_message = NULL, trace_json = $4 \
                 WHERE id = $5 AND status = 'RUNNING'",
                params![
                    result_json_with_route(&output, ctx.worker_route.as_ref()),
                    model_name.clone(),
                    "완료",
                    trace_json,
                    recommendation_id
                ],
            )
            .await?;
        if updated == 0 {
            // 이미 정리(FAILED)된 작업: 결과·활동 기록을 남기지 않는다 (일일 한도 이중 차감 방지).
            tx.rollback().await?;
            tracing::warn!(
                "menu recommendation {recommendation_id} is no longer RUNNING; result discarded"
            );
            return Err(job_stale_error());
        }
        let titles: Vec<&str> = output.menus.iter().map(|m| m.title.as_str()).collect();
        record_activity(
            &mut tx,
            household_id,
            user_id,
            "MENU_RECOMMENDATION",
            recommendation_id,
            "CREATED",
            Some(json!({
                "model_name": model_name,
                "menu_titles": titles,
                // Phase 261: 활동 기록에도 지역 이름을 남기지 않는다(키는 예전 기록과 모양을 맞추려고 둔다)
                "resolved_region": NEUTRAL_REGION,
                "fridge_only": output.fridge_only,
                "selected_item_count": output.selected_item_ids.len(),
                "provider_preference": payload.provider_preference,
            })),
        )
        .await?;
        tx.commit().await
    };
    // Phase 68: 파이프라인이 패닉해도 작업을 `RUNNING`으로 남기지 않고 `FAILED`로 기록한다
    // (비동기 작업은 패닉하면 그대로 사라지고, 동기 요청은 `500`만 돌려주던 문제). 사용량 예약은
    // `AiUsageContext`가 사라질 때 해제된다.
    let result: AppResult<()> = match AssertUnwindSafe(job).catch_unwind().await {
        Ok(r) => r,
        Err(panic) => {
            let what = crate::panic_message(panic.as_ref());
            Err(AppError::internal(
                format!("AI menu job {recommendation_id} panicked: {what}"),
                "Panic",
            ))
        }
    };
    // Phase 119: 내부 오류(패닉 포함)는 `AppError::internal`이 만들 때 이미 기록하므로 다시 남기지 않는다.
    if let Err(e) = &result {
        mark_failed(state, recommendation_id, e, &trace, request_id.as_deref()).await;
    }
    result
}

// ---------------------------------------------------------------------------
// Handlers
// ---------------------------------------------------------------------------

async fn get_ai_menu_status(
    State(state): State<AppState>,
    member: HouseholdMember,
) -> AppResult<Response> {
    let settings = state.settings.clone();
    let mut tx = state.db.begin().await?;
    let u = get_daily_usage(&mut tx, &settings, member.household_id).await?;
    tx.commit().await?;
    let store = DbUsageStore {
        db: state.db.clone(),
    };
    let quotas = get_quota_statuses(&settings, &store, None, None).await?;
    Ok(Json(AiMenuStatusResponse {
        ai_menu_mode: settings.ai_menu_mode.clone(),
        pipeline_mode: settings.effective_ai_menu_pipeline(),
        openai_model: settings.openai_bulk_model.clone(),
        fallback_models: effective_openai_fallback_models(&settings),
        api_key_configured: !settings.openai_api_key.trim().is_empty(),
        // Phase 263: 가격 정보를 없앴다 — daiso-mcp 를 쓰지 않는다. 예전 앱이 읽는 칸이라 언제나 `false`
        daiso_mcp_enabled: false,
        daily_limit: u.daily_limit,
        used_today: u.used_today,
        remaining_today: u.remaining_today,
        resets_at: Some(u.resets_at),
        today_recommendation_id: u.today_recommendation_id,
        routing_strategy: resolve_provider_preference(&settings, None),
        strict_free_tier_guard: settings.ai_strict_free_tier_guard,
        active_providers: active_providers(&quotas),
        quotas,
    })
    .into_response())
}

/// Phase 104: 가장 빠른 초기화 시각은 쓸 수 있는 칸(설정됨·한도 > 0)만 봅니다.
/// 설정 안 된 칸이나 한도 0으로 끈 칸의 초기화 시각(예: OpenAI UTC 자정 = 09:00 KST)을
/// 보여 주면 실제 초기화(예: Gemini 17:00 KST)와 어긋납니다. 쓸 수 있는 칸이 없으면 전체 중 최솟값.
fn earliest_usable_reset(quotas: &[AiQuotaBucketStatus]) -> Option<DateTime<Utc>> {
    quotas
        .iter()
        .filter(|q| q.configured && q.token_limit > 0)
        .map(|q| q.resets_at)
        .min()
        .or_else(|| quotas.iter().map(|q| q.resets_at).min())
}

async fn get_ai_usage(
    State(state): State<AppState>,
    member: HouseholdMember,
    RawQuery(raw): RawQuery,
) -> AppResult<Response> {
    let limit = query_limit(&query_map(&raw), 10, 50)?;
    let settings = state.settings.clone();
    let store = DbUsageStore {
        db: state.db.clone(),
    };
    let quotas = get_quota_statuses(&settings, &store, None, None).await?;
    let mut tx = state.db.begin().await?;
    let rows = list_rows(&mut tx, member.household_id, limit).await?;
    let ids: Vec<i64> = rows.iter().map(|r| r.id).collect();
    let summaries = summarize_usage(&mut tx, &ids).await?;
    let nicknames = load_nicknames(&mut tx, &rows).await?;
    tx.commit().await?;
    let resets_at = earliest_usable_reset(&quotas).unwrap_or_else(utc_now);
    Ok(Json(AiUsageResponse {
        routing_strategy: resolve_provider_preference(&settings, None),
        strict_free_tier_guard: settings.ai_strict_free_tier_guard,
        quota_reset_timezone: settings.openai_quota_reset_timezone.clone(),
        resets_at,
        quotas,
        recent_runs: rows
            .iter()
            .map(|row| AiUsageRun {
                recommendation_id: row.id,
                status: row.status(),
                provider_preference: stored_provider_preference(row),
                requested_by_nickname: nicknames.get(&row.requested_by).cloned(),
                created_at: row.created_at,
                usage_summary: usage_with_route(summaries.get(&row.id).cloned(), row),
            })
            .collect(),
    })
    .into_response())
}

async fn list_rows(tx: &mut Tx, household_id: i64, limit: i64) -> AppResult<Vec<RecRow>> {
    tx.fetch_all(
        &format!(
            "SELECT {REC_COLUMNS} FROM menu_recommendations WHERE household_id = $1 \
             ORDER BY created_at DESC, id DESC LIMIT $2"
        ),
        params![household_id, limit],
    )
    .await?
    .iter()
    .map(RecRow::from_row)
    .collect()
}

async fn create_menu_recommendation(
    _rl: AiMenuRateLimit,
    State(state): State<AppState>,
    member: HouseholdMember,
    RawQuery(raw): RawQuery,
    ApiJson(body): ApiJson<Value>,
) -> AppResult<Response> {
    let async_mode = query_bool(&query_map(&raw), "async_mode")?;
    let mut payload = MenuRecommendationRequest::parse_body(&body)?;
    // Phase 259: 요청 본문은 여기서 버린다. 예전 앱이 보낸 좌표(`latitude`·`longitude`)는 `payload` 로 옮겨지지
    // 않으므로 이 뒤로는 메모리에도 남지 않는다(로그·작업·워커 요청·DB 어디에도 가지 않는다).
    drop(body);
    let settings = state.settings.clone();
    let household_id = member.household_id;
    let user_id = member.user.id;

    // Phase 23: 일일 한도(RUNNING) 선점 전에 선택 재료·빈 냉장고 검증 → 실패 시 한도 미차감
    let mut tx = state.db.begin().await?;
    let selected_names = validate_phase23_inputs(&mut tx, household_id, &payload).await?;
    tx.commit().await?;
    // Phase 24: 미지정 시 서버 기본 전략으로 확정해 request_context_json 에 함께 저장
    payload.provider_preference = Some(resolve_provider_preference(
        &settings,
        payload.provider_preference.as_deref(),
    ));

    let lock = state.ai.household_lock(household_id);
    let record_id;
    let record_row;
    {
        let _guard = lock.lock().await;
        let mut tx = state.db.begin().await?;
        load_household(&mut tx, household_id, false).await?;
        // Phase 137: 비동기 요청이 시간 초과된 뒤 다시 누르면 진행 중 작업이 하나 더 생겨 하루 횟수를 두 번
        // 썼다 → 같은 가구에 오래되지 않은 `RUNNING` 작업이 있으면 새로 만들지 않고 그 작업을 돌려준다.
        if async_mode
            && let Some(running) = find_reusable_running_job(&mut tx, household_id).await?
        {
            let nickname = load_nicknames(&mut tx, std::slice::from_ref(&running))
                .await?
                .remove(&running.requested_by);
            tx.commit().await?;
            let mut body = to_response(&running, nickname, None, &HashMap::new());
            // Phase 186: 다른 가족의 진행 중 추천을 돌려줄 때는 앱이 `조건이 반영되지 않았다`고 알릴 수 있게 표시한다
            body.shared_from_other_member = running.requested_by != user_id;
            let mut resp = created(body);
            resp.headers_mut().insert(
                REUSED_JOB_HEADER,
                axum::http::HeaderValue::from_static("true"),
            );
            return Ok(resp);
        }
        let usage = get_daily_usage(&mut tx, &settings, household_id).await?;
        tx.commit().await?;
        if usage.daily_limit > 0 && usage.used_today >= usage.daily_limit {
            return Err(daily_limit_error(&usage));
        }

        // Phase 24: 무료 한도 사전 판정 (RUNNING 선점 전, 레코드 미생성·일일 한도 미차감)
        if settings.ai_menu_mode.trim().to_lowercase() != "stub" {
            ensure_free_quota_available(
                settings.clone(),
                Arc::new(DbUsageStore {
                    db: state.db.clone(),
                }),
                state.ai.reservations.clone(),
                payload.provider_preference.as_deref(),
            )
            .await?;
        }

        // 가구 행 잠금(PG) 후 한도 재확인 + RUNNING 선점 (다중 프로세스 대비)
        let mut tx = state.db.begin().await?;
        // Phase 261: 가구 값은 쓰지 않는다(지역·단골 마트를 읽지 않는다) — 행 잠금만 한다
        load_household(&mut tx, household_id, true).await?;
        let usage = get_daily_usage(&mut tx, &settings, household_id).await?;
        if usage.daily_limit > 0 && usage.used_today >= usage.daily_limit {
            tx.rollback().await?;
            return Err(daily_limit_error(&usage));
        }
        // Phase 261: 동네 기능을 없앴다 — 진행 중 자리 결과에도 지역 이름을 저장하지 않는다
        let empty_output = AgentOutput {
            fridge_only: payload.fridge_only,
            selected_item_ids: payload.selected_item_ids.clone(),
            selected_item_names: selected_names,
            ..AgentOutput::with_menus(NEUTRAL_REGION, vec![])
        };
        let now = utc_now();
        record_id = tx
            .insert_returning_id(
                "INSERT INTO menu_recommendations (household_id, requested_by, request_context_json, result_json, \
                 model_name, created_at, status, progress_stage) VALUES ($1, $2, $3, $4, $5, $6, $7, $8) RETURNING id",
                params![
                    household_id,
                    user_id,
                    // Phase 258: 좌표는 저장하지 않는다(키는 그대로, 값은 null). 작업은 저장된 조건을 다시
                    // 읽지 않고 메모리의 `payload` 로 돌며, 좌표는 지역 이름표를 만드는 데만 쓰인다.
                    python_json_dumps(&payload.to_json_without_coordinates()),
                    empty_output.to_json_string(),
                    truncate_chars(&settings.openai_bulk_model, 64),
                    now,
                    "RUNNING",
                    "냉장고 재료 분석 중..."
                ],
            )
            .await?;
        let row = tx
            .fetch_one(
                &format!("SELECT {REC_COLUMNS} FROM menu_recommendations WHERE id = $1"),
                params![record_id],
            )
            .await?;
        record_row = RecRow::from_row(&row)?;
        tx.commit().await?;
    }
    let nickname = Some(member.user.nickname.clone());

    if async_mode {
        let job_state = state.clone();
        let job_payload = payload.clone();
        let job = async move {
            let progress = DbProgress {
                state: job_state.clone(),
                recommendation_id: record_id,
            };
            let _ = execute_recommendation(
                &job_state,
                record_id,
                household_id,
                user_id,
                &job_payload,
                Some(&progress),
            )
            .await;
        };
        spawn_ai_job(record_id, job);
        return Ok(created(to_response(
            &record_row,
            nickname,
            None,
            &HashMap::new(),
        )));
    }

    // Phase 85: 동기 요청도 작업을 따로 실행하고 결과를 기다린다. 연결이 끊겨 핸들러가 취소돼도 작업은
    // 끝까지 돌아 `SUCCEEDED`/`FAILED` 를 기록한다(전에는 `RUNNING` 으로 남았다).
    let job_state = state.clone();
    let job_payload = payload.clone();
    let job = async move {
        execute_recommendation(
            &job_state,
            record_id,
            household_id,
            user_id,
            &job_payload,
            None,
        )
        .await
    };
    let job = spawn_ai_job(record_id, job);
    match job.await {
        Ok(r) => r.map_err(client_facing_ai_error)?,
        Err(e) => {
            return Err(AppError::internal(
                format!("AI menu job {record_id} task failed: {e}"),
                "JoinError",
            ));
        }
    }
    let mut tx = state.db.begin().await?;
    let rec = get_recommendation_or_404(&mut tx, household_id, record_id).await?;
    let summary = summarize_usage(&mut tx, &[record_id])
        .await?
        .remove(&record_id);
    let feedback = load_feedback_for_rows(&mut tx, household_id, &[&rec]).await?;
    tx.commit().await?;
    Ok(created(to_response(&rec, nickname, summary, &feedback)))
}

async fn list_menu_recommendations(
    State(state): State<AppState>,
    member: HouseholdMember,
    RawQuery(raw): RawQuery,
) -> AppResult<Response> {
    let limit = query_limit(&query_map(&raw), 20, 50)?;
    let mut tx = state.db.begin().await?;
    // Phase 85: 앱이 확인하는 목록·단건 조회에서도 오래 멈춘 작업을 정리한다.
    reap_stale_running_jobs(&mut tx, member.household_id).await?;
    let rows = list_rows(&mut tx, member.household_id, limit).await?;
    let nicknames = load_nicknames(&mut tx, &rows).await?;
    let ids: Vec<i64> = rows.iter().map(|r| r.id).collect();
    let mut summaries = summarize_usage(&mut tx, &ids).await?;
    let refs: Vec<&RecRow> = rows.iter().collect();
    let feedback = load_feedback_for_rows(&mut tx, member.household_id, &refs).await?;
    tx.commit().await?;
    let out: Vec<MenuRecommendationResponse> = rows
        .iter()
        .map(|r| {
            to_response(
                r,
                nicknames.get(&r.requested_by).cloned(),
                summaries.remove(&r.id),
                &feedback,
            )
        })
        .collect();
    Ok(Json(out).into_response())
}

async fn get_menu_recommendation(
    State(state): State<AppState>,
    member: HouseholdMember,
    ApiPath((_hh, recommendation_id)): ApiPath<(i64, i64)>,
) -> AppResult<Response> {
    let mut tx = state.db.begin().await?;
    reap_stale_running_jobs(&mut tx, member.household_id).await?;
    let row = get_recommendation_or_404(&mut tx, member.household_id, recommendation_id).await?;
    let nickname = load_nicknames(&mut tx, std::slice::from_ref(&row))
        .await?
        .remove(&row.requested_by);
    let summary = summarize_usage(&mut tx, &[row.id]).await?.remove(&row.id);
    let feedback = load_feedback_for_rows(&mut tx, member.household_id, &[&row]).await?;
    tx.commit().await?;
    Ok(Json(to_response(&row, nickname, summary, &feedback)).into_response())
}

async fn add_missing_ingredients_to_shopping(
    State(state): State<AppState>,
    member: HouseholdMember,
    ApiPath((_hh, recommendation_id)): ApiPath<(i64, i64)>,
    ApiJson(body): ApiJson<Value>,
) -> AppResult<Response> {
    let entries = parse_add_to_shopping(&body)?;
    let household_id = member.household_id;
    let user_id = member.user.id;
    let mut tx = state.db.begin().await?;
    let rec = get_recommendation_or_404(&mut tx, household_id, recommendation_id).await?;
    // Phase 83: 카테고리 공유 잠금 → `Shopping` 잠금 순 (카테고리 삭제와 직렬화)
    let fallback_categories = lock_categories_shared(&mut tx, household_id).await?;
    let fallback_code = fallback_categories
        .first()
        .map(|c| c.code.clone())
        .unwrap_or_else(|| "ETC".into());

    // 같은 가구의 동시 요청(두 번 누름·재시도)이 서로의 미커밋 추가를 못 보고 둘 다 넣지 않도록 직렬화
    lock_household(&mut tx, household_id, HouseholdLockScope::Shopping).await?;
    let mut seen: HashSet<String> = tx
        .fetch_all(
            "SELECT name FROM shopping_items WHERE household_id = $1 AND is_purchased = $2",
            params![household_id, false],
        )
        .await?
        .iter()
        .map(|r| r.get::<String>("name").map(|n| shopping_name_key(&n)))
        .collect::<AppResult<_>>()?;

    let mut created_ids: Vec<i64> = Vec::new();
    let mut added_names: Vec<&str> = Vec::new();
    let mut skipped_names: Vec<String> = Vec::new();
    for entry in &entries {
        if !seen.insert(shopping_name_key(&entry.name)) {
            skipped_names.push(entry.name.clone());
            continue;
        }
        // Phase 91: 가구당 장보기 항목 수 상한 (`Shopping` 잠금 안에서 확인, 넘으면 전체 롤백 `409`)
        crate::routes::shopping_items::ensure_shopping_capacity(&mut tx, household_id, 1).await?;
        let category = match validate_category_code(&mut tx, household_id, &entry.category).await {
            Ok(c) => c,
            Err(e) if matches!(e.kind, ErrorKind::App) => fallback_code.clone(),
            Err(e) => return Err(e),
        };
        let now = utc_now();
        let id = tx
            .insert_returning_id(
                "INSERT INTO shopping_items (household_id, name, category, quantity, unit, memo, is_purchased, \
                 purchased_by, purchased_at, created_by, updated_by, created_at, updated_at) \
                 VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10, $11, $12, $13) RETURNING id",
                params![
                    household_id,
                    entry.name.clone(),
                    category,
                    entry.quantity,
                    entry.unit.clone(),
                    entry.memo.clone(),
                    false,
                    None::<i64>,
                    None::<DateTime<Utc>>,
                    user_id,
                    user_id,
                    now,
                    now
                ],
            )
            .await?;
        created_ids.push(id);
        added_names.push(entry.name.as_str());
    }
    if created_ids.is_empty() {
        // 모두 이미 담겨 있으면 아무것도 바꾸지 않았으므로 활동 기록도 남기지 않는다
        tx.commit().await?;
        return Ok(created(AddMissingToShoppingResponse {
            added_count: 0,
            shopping_item_ids: created_ids,
            skipped_names,
        }));
    }
    let names = added_names;
    record_activity(
        &mut tx,
        household_id,
        user_id,
        "SHOPPING_ITEM",
        rec.id,
        "CREATED",
        Some(json!({
            "source": "menu_recommendation",
            "recommendation_id": rec.id,
            "added_count": created_ids.len(),
            "names": names,
        })),
    )
    .await?;
    tx.commit().await?;
    Ok(created(AddMissingToShoppingResponse {
        added_count: created_ids.len() as i64,
        shopping_item_ids: created_ids,
        skipped_names,
    }))
}

/// 장보기 이름 비교 키: 정규화(Phase 109: 형식 문자 제거·NFC·앞뒤 공백 제거)·소문자.
/// 정규화 전에 저장된 NFD 이름도 같은 키가 된다.
fn shopping_name_key(name: &str) -> String {
    crate::text::fold_key(name)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn bucket(configured: bool, token_limit: i64, hour: u32) -> AiQuotaBucketStatus {
        AiQuotaBucketStatus {
            bucket: "b".into(),
            label: "b".into(),
            model_name: "m".into(),
            configured,
            token_limit,
            tokens_used: 0,
            tokens_remaining: token_limit,
            token_usage_percent: 0.0,
            request_limit: None,
            requests_used: 0,
            requests_remaining: None,
            search_limit: 0,
            searches_used: 0,
            searches_remaining: 0,
            status: if configured {
                "AVAILABLE"
            } else {
                "UNCONFIGURED"
            }
            .into(),
            resets_at: Utc.with_ymd_and_hms(2026, 12, 16, hour, 0, 0).unwrap(),
        }
    }

    #[test]
    fn earliest_reset_skips_unconfigured_and_disabled_buckets() {
        // OpenAI 미설정(UTC 0시) · 한도 0(UTC 0시) · Gemini(UTC 8시 = 17:00 KST)
        let quotas = vec![
            bucket(false, 100, 0),
            bucket(true, 0, 0),
            bucket(true, 100, 8),
        ];
        assert_eq!(
            earliest_usable_reset(&quotas),
            Some(Utc.with_ymd_and_hms(2026, 12, 16, 8, 0, 0).unwrap())
        );
    }

    #[test]
    fn earliest_reset_falls_back_to_all_buckets() {
        let quotas = vec![bucket(false, 100, 3), bucket(true, 0, 1)];
        assert_eq!(
            earliest_usable_reset(&quotas),
            Some(Utc.with_ymd_and_hms(2026, 12, 16, 1, 0, 0).unwrap())
        );
        assert_eq!(earliest_usable_reset(&[]), None);
    }
}
