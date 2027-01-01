//! Phase 242: 추천 한 번의 실행 요약(`menu_recommendations.trace_json`).
//!
//! "추천이 이상했어" 라는 말을 들었을 때 운영자가 그 추천이 어떤 길로 만들어졌는지(fast / 워커),
//! 워커에서 fast 로 대체됐는지와 그 사유 코드, 단계별 걸린 시간, 검증·정책으로 빠진 메뉴 수,
//! 보낸 재고 수를 볼 수 있게 남긴다.
//!
//! **수치와 정해진 코드만** 담는다. 품목·메뉴 이름, 사용자 글(스타일·제외 재료), URL, 모델 출력은 넣지 않는다
//! (Phase 119 규칙). 워커가 준 `trace` 는 [`validate_worker_trace`] 를 통과한 것만 그대로 싣는다.
//! 요약을 만들거나 저장하다 실패해도 추천 자체는 실패하지 않는다([`RunTrace::build`] 는 `None` 을 돌려줄 뿐).
//!
//! Phase 249: 실제로 없는 요리 이름으로 걸린 메뉴가 있었던 실행에는 선택 키 `unreal_dish {dropped, kept}` 가
//! 생긴다([`RunTrace::set_unreal_dish`]). 워커 요약에는 사유 코드 `unreal_dish`(`rejections`)와 선택 키
//! `dropped.unreal`·`fallback.unreal_kept` 가 같은 뜻으로 들어온다(모두 [`validate_worker_trace`] 통과).
//!
//! Phase 251: 모두 걸려 실제 요리 목록의 후보로 대신 만든 실행에는 `unreal_dish.catalog_fallback`(만든 수)이
//! 생긴다([`RunTrace::set_catalog_fallback`]). 워커 요약에는 `fallback.catalog_fallback`(true)로 들어온다.
//!
//! Phase 252: 실제 요리 목록의 후보로 대신 만든 실행에는(사유와 관계없이) 선택 키
//! `catalog_fallback {menus, reason}` 이 생긴다. `reason` 은 `all_unreal`(모두 실제로 없는 요리 이름 —
//! `unreal_dish.catalog_fallback` 도 예전대로 남는다) 또는 `no_menu`(못 먹는 재료·조리 시간·검증·빈 모델
//! 출력으로 메뉴 0개). 워커 요약에는 `fallback.catalog_fallback_reason`(같은 코드)으로 들어온다.

use std::sync::{Arc, Mutex, MutexGuard};
use std::time::Instant;

use serde_json::{Map, Value, json};

/// Phase 242: 요약 형식 버전(`v`).
pub const TRACE_VERSION: i64 = 1;
/// Phase 242: 기록하는 단계 수 상한. 넘은 수는 `stages_dropped` 로만 남긴다.
pub const TRACE_MAX_STAGES: usize = 30;
/// Phase 242: 저장하는 `trace_json` 전체 크기 상한(바이트).
pub const TRACE_MAX_BYTES: usize = 8192;
/// Phase 242: 워커 `trace` 를 다시 직렬화한 크기 상한(바이트).
pub const WORKER_TRACE_MAX_BYTES: usize = 4096;
/// Phase 242: 워커 `trace` 의 중첩 깊이 상한(최상위 객체가 1).
pub const WORKER_TRACE_MAX_DEPTH: usize = 4;
/// Phase 242: 워커 `trace` 의 객체·배열 하나에 들어갈 수 있는 항목 수 상한.
pub const WORKER_TRACE_MAX_ENTRIES: usize = 60;
/// Phase 242: 코드 문자열(단계 이름·사유 코드·워커 `trace` 의 문자열과 키) 최대 길이.
pub const TRACE_CODE_MAX_CHARS: usize = 40;
/// Phase 242: 요청 id 최대 길이(`SAFE_REQUEST_ID` 와 같음).
const REQUEST_ID_MAX_CHARS: usize = 64;

/// Phase 242: 실행 경로 코드(`pipeline`).
pub const PIPELINE_STUB: &str = "stub";
pub const PIPELINE_FAST: &str = "fast";
pub const PIPELINE_WORKER: &str = "worker";

/// Phase 242: 워커 → fast 대체 사유 코드(`worker_fallback.reason_code`). 사유 원문(로그 전용)은 저장하지 않는다.
pub const FALLBACK_WORKER_NOT_CONFIGURED: &str = "WORKER_NOT_CONFIGURED";
pub const FALLBACK_WORKER_TIMEOUT: &str = "WORKER_TIMEOUT";
pub const FALLBACK_WORKER_CONNECTION_ERROR: &str = "WORKER_CONNECTION_ERROR";
pub const FALLBACK_WORKER_INVALID_RESPONSE: &str = "WORKER_INVALID_RESPONSE";
pub const FALLBACK_WORKER_OUTPUT_INVALID: &str = "WORKER_OUTPUT_INVALID";
pub const FALLBACK_WORKER_NO_MENUS: &str = "WORKER_NO_MENUS";

// Phase 263: 가격 정보를 없앴다 — 가격 검색을 건너뛴 사유 코드(`PRICE_SKIP_SEARCH_RESERVE`)와 실행 요약의
// `price_research_skipped` 키를 지웠다.

fn is_code_char(c: char) -> bool {
    c.is_ascii_alphanumeric() || matches!(c, '_' | '.' | ':' | '-')
}

/// Phase 242: `^[A-Za-z0-9_.:-]{1,40}$`
pub fn is_trace_code(s: &str) -> bool {
    !s.is_empty() && s.len() <= TRACE_CODE_MAX_CHARS && s.chars().all(is_code_char)
}

/// Phase 242: 코드 문자열로 만든다(허용 밖 글자는 `_`, 40자까지, 비면 `unknown`).
/// 서버가 정한 이름(단계 이름·오류 코드)에만 쓴다. 사용자 글·워커 글에는 쓰지 않는다(검사해서 버린다).
pub fn sanitize_code(s: &str) -> String {
    let out: String = s
        .chars()
        .take(TRACE_CODE_MAX_CHARS)
        .map(|c| if is_code_char(c) { c } else { '_' })
        .collect();
    if out.is_empty() {
        "unknown".into()
    } else {
        out
    }
}

/// Phase 242: 요청 id 는 미들웨어가 이미 `^[A-Za-z0-9._-]{4,64}$` 로 걸렀지만, 저장 전에 한 번 더 본다.
fn sanitize_request_id(id: Option<&str>) -> Option<String> {
    let id = id?.trim();
    let ok = (4..=REQUEST_ID_MAX_CHARS).contains(&id.len())
        && id
            .chars()
            .all(|c| c.is_ascii_alphanumeric() || matches!(c, '.' | '_' | '-'));
    ok.then(|| id.to_string())
}

fn worker_value_ok(v: &Value, depth: usize) -> bool {
    match v {
        Value::Null | Value::Bool(_) | Value::Number(_) => true,
        Value::String(s) => is_trace_code(s),
        Value::Array(items) => {
            depth < WORKER_TRACE_MAX_DEPTH
                && items.len() <= WORKER_TRACE_MAX_ENTRIES
                && items.iter().all(|i| worker_value_ok(i, depth + 1))
        }
        Value::Object(map) => {
            depth < WORKER_TRACE_MAX_DEPTH
                && map.len() <= WORKER_TRACE_MAX_ENTRIES
                && map
                    .iter()
                    .all(|(k, i)| is_trace_code(k) && worker_value_ok(i, depth + 1))
        }
    }
}

/// Phase 242: 워커 응답 `trace` 검사. 통과하면 그대로(복사) 돌려주고, 아니면 통째로 버린다(`None`).
///
/// 받아들이는 것: JSON 객체, 다시 직렬화한 크기 4096바이트 이하, 깊이 4 이하(최상위 객체 = 1),
/// 객체·배열마다 항목 60개 이하, 값은 숫자·불리언·null·`^[A-Za-z0-9_.:-]{1,40}$` 문자열만(키도 같은 규칙).
/// 한글·공백·URL(`/`)·긴 문자열이 하나라도 있으면 버린다 — 이름·사용자 글·주소가 섞여 들어오지 않게.
pub fn validate_worker_trace(v: &Value) -> Option<Value> {
    if !v.is_object() || !worker_value_ok(v, 0) {
        return None;
    }
    let size = serde_json::to_string(v).ok()?.len();
    (size <= WORKER_TRACE_MAX_BYTES).then(|| v.clone())
}

#[derive(Default)]
struct TraceState {
    pipeline: Option<&'static str>,
    fallback: Option<Value>,
    /// (단계 이름, 시작 시각 — 실행 시작부터의 ms)
    stages: Vec<(String, u64)>,
    stages_dropped: u64,
    inventory_total: Option<usize>,
    inventory_sent: Option<usize>,
    expired_excluded: Option<usize>,
    selected_items: Option<usize>,
    menus_generated: Option<usize>,
    dropped_cap: usize,
    dropped_verification: usize,
    dropped_policy: usize,
    llm_calls: u64,
    search_calls: u64,
    worker: Option<Value>,
    worker_dropped: bool,
    /// Phase 249: 실제로 없는 요리 이름으로 (뺀 수, 걸렸지만 다른 메뉴가 모자라 둔 수)
    unreal_dish: (usize, usize),
    /// Phase 267: 세부 사유별로 걸린 수([`crate::ai::ingredient_match::UNREAL_KINDS`] 순서)
    unreal_kinds: [usize; 4],
    /// Phase 251: 모두 걸려 실제 요리 목록의 후보로 대신 만든 메뉴 수
    catalog_fallback: usize,
    /// Phase 252: 대신 만든 사유 코드(`all_unreal`·`no_menu`, 대신 만들지 않았으면 없음)
    catalog_fallback_reason: Option<&'static str>,
    /// Phase 250: 실제 요리 목록에서 고른 후보 수 (이 서버가 고른 경로: fast. 워커는 자기 요약에 적는다)
    catalog_candidates: Option<usize>,
    /// Phase 250: 돌려준 메뉴 가운데 (목록의 요리 수, 목록 밖 요리 수)
    catalog_menus: Option<(usize, usize)>,
    /// Phase 257: 응답 형식의 `catalog_title` 로 (후보에서 고른 메뉴 수, 후보 밖 메뉴 수) — 그 칸을 요구한
    /// 실행에서만 있다
    catalog_choice: Option<(usize, usize)>,
    /// Phase 257: 제공자가 요청마다 만든 응답 형식을 거절해 고정 형식으로 다시 부른 실행인지
    catalog_schema_fallback: bool,
    /// Phase 268: 고른 요리의 링크 찾기 수치(그 단계가 링크가 필요한 메뉴를 본 실행에만 있다)
    links: Option<crate::ai::links::LinkCounts>,
}

/// Phase 242: 추천 한 번의 실행 요약을 모으는 손잡이. 복사본은 같은 상태를 가리킨다 — 작업이 제한 시간으로
/// 끊기거나 패닉해 `AiUsageContext` 가 사라져도, 밖에 둔 복사본으로 그때까지의 단계를 저장할 수 있다.
/// 잠금은 값을 적는 동안만 잡고 `.await` 를 넘기지 않는다.
#[derive(Clone)]
pub struct RunTrace {
    started: Instant,
    state: Arc<Mutex<TraceState>>,
}

impl Default for RunTrace {
    fn default() -> Self {
        Self::new()
    }
}

/// Phase 242: 저장 시점에 정해지는 값.
#[derive(Debug, Default, Clone, Copy)]
pub struct TraceOutcome<'a> {
    pub request_id: Option<&'a str>,
    /// 성공했을 때 저장한 메뉴 수.
    pub menus_returned: Option<usize>,
    /// 실패했을 때 저장하는 오류 코드(`menu_recommendations.error_code` 와 같은 값).
    pub error_code: Option<&'a str>,
}

impl RunTrace {
    pub fn new() -> Self {
        RunTrace {
            started: Instant::now(),
            state: Arc::new(Mutex::new(TraceState::default())),
        }
    }

    /// 패닉으로 잠금이 오염돼도 그때까지 모은 값은 쓴다.
    fn lock(&self) -> MutexGuard<'_, TraceState> {
        self.state.lock().unwrap_or_else(|p| p.into_inner())
    }

    fn elapsed_ms(&self) -> u64 {
        u64::try_from(self.started.elapsed().as_millis()).unwrap_or(u64::MAX)
    }

    /// 단계 시작. 앞 단계는 여기서 끝난 것으로 본다.
    pub fn stage(&self, name: &str) {
        let at = self.elapsed_ms();
        let mut s = self.lock();
        if s.stages.len() >= TRACE_MAX_STAGES {
            s.stages_dropped += 1;
        } else {
            s.stages.push((sanitize_code(name), at));
        }
    }

    pub fn set_pipeline(&self, pipeline: &'static str) {
        self.lock().pipeline = Some(pipeline);
    }

    /// 워커 → fast 대체. `reason_code` 는 코드만(원문은 넣지 않는다). `http_status` 는 워커가 오류 응답을 줬을 때.
    pub fn set_worker_fallback(&self, reason_code: &str, http_status: Option<u16>) {
        let mut v = json!({"reason_code": sanitize_code(reason_code)});
        if let Some(status) = http_status {
            v["http_status"] = json!(status);
        }
        let mut s = self.lock();
        s.fallback = Some(v);
        // 워커가 남긴 값은 대체된 실행의 것이 아니다
        s.worker = None;
        s.worker_dropped = false;
        s.menus_generated = None;
        s.dropped_cap = 0;
        s.dropped_verification = 0;
        s.dropped_policy = 0;
        s.unreal_dish = (0, 0);
        s.unreal_kinds = [0; 4];
        s.catalog_fallback = 0;
        s.catalog_fallback_reason = None;
    }

    /// 재고 수: 가구의 활성 품목 전체, 기한이 지나 뺀 수, 사용자가 고른 품목 수.
    pub fn set_inventory(&self, total: usize, expired_excluded: usize, selected_items: usize) {
        let mut s = self.lock();
        s.inventory_total = Some(total);
        s.expired_excluded = Some(expired_excluded);
        s.selected_items = Some(selected_items);
    }

    /// 모델(프롬프트)·워커 요청에 실제로 실은 품목 수.
    pub fn set_inventory_sent(&self, n: usize) {
        self.lock().inventory_sent = Some(n);
    }

    /// 모델·워커가 만든 메뉴 수와 개수 상한·검증으로 빠진 수.
    pub fn set_generated(&self, generated: usize, after_cap: usize, after_verification: usize) {
        let mut s = self.lock();
        s.menus_generated = Some(generated);
        s.dropped_cap = generated.saturating_sub(after_cap);
        s.dropped_verification = after_cap.saturating_sub(after_verification);
    }

    /// 정책(조리 시간·제외 재료·반복 회피·다양성 등, `apply_menu_algorithm`)으로 빠진 수.
    pub fn set_policy_dropped(&self, before: usize, after: usize) {
        self.lock().dropped_policy = before.saturating_sub(after);
    }

    /// Phase 249: 정책 단계에서 실제로 없는 요리 이름(`unreal_dish`)으로 뺀 수와, 걸렸지만 다른 메뉴가
    /// 모자라 그대로 둔(다시 넣은) 수. 둘 중 하나라도 있을 때만 요약에 `unreal_dish {dropped, kept}` 가 생긴다.
    /// 뺀 수는 `dropped.policy` 에도 들어 있다. 워커 요약(`worker`)은 같은 일을 `rejections.unreal_dish`·
    /// `dropped.unreal`·`fallback.unreal_kept` 로 따로 적는다.
    pub fn set_unreal_dish(&self, dropped: usize, kept: usize) {
        self.lock().unreal_dish = (dropped, kept);
    }

    /// Phase 267: 실제로 없는 요리 이름에 걸린 메뉴의 세부 사유별 수([`crate::ai::ingredient_match::UNREAL_KINDS`]
    /// 순서: `as_is`·`ingredient_list`·`ingredient_pair`·`foreign_prefix`). 사유 코드 자체는 `unreal_dish` 하나고,
    /// 요약의 `unreal_dish.kinds` 에 0이 아닌 것만 `{코드: 수}` 로 남는다(워커 요약은 `dropped.unreal_kinds`).
    pub fn set_unreal_kinds(&self, kinds: [usize; 4]) {
        self.lock().unreal_kinds = kinds;
    }

    /// Phase 251: 모델이 낸 메뉴가 모두 실제로 없는 요리 이름에 걸려, 실제 요리 목록의 후보로 대신 만든 메뉴 수.
    /// 0보다 클 때만 요약의 `unreal_dish` 에 `catalog_fallback`(수)이 생긴다. 워커 요약(`worker`)은 같은 일을
    /// `fallback.catalog_fallback`(true)로 적는다.
    ///
    /// Phase 252: `reason` 은 대신 만든 사유 코드(`all_unreal`·`no_menu`). 만든 수가 0보다 크면 요약에
    /// `catalog_fallback {menus, reason}` 이 생긴다(걸린 메뉴가 없던 `no_menu` 실행에는 `unreal_dish` 가 없다).
    pub fn set_catalog_fallback(&self, n: usize, reason: Option<&'static str>) {
        let mut s = self.lock();
        s.catalog_fallback = n;
        s.catalog_fallback_reason = if n > 0 { reason } else { None };
    }

    /// Phase 250: 실제 요리 목록에서 고른 후보 수(fast 경로).
    pub fn set_catalog_candidates(&self, n: usize) {
        self.lock().catalog_candidates = Some(n);
    }

    /// Phase 250: 돌려주는 메뉴 가운데 실제 요리 목록의 요리 수·목록 밖 요리 수. 정책 단계까지 간 실행에만
    /// 요약에 `catalog {candidates, in_catalog, off_catalog}` 가 생긴다(`candidates` 는 이 서버가 후보를 고른
    /// 경로에서만 숫자, 아니면 null — 워커 요약 `worker.catalog.candidates` 참고). 수치만 담는다.
    pub fn set_catalog_menus(&self, in_catalog: usize, off_catalog: usize) {
        self.lock().catalog_menus = Some((in_catalog, off_catalog));
    }

    /// Phase 257: 응답 형식에 `catalog_title` 칸을 넣은 실행에서, 제목을 그 칸의 후보로 정한 메뉴 수(`picked`)와
    /// `후보에 없음`이거나 값이 없던·목록에 없던 메뉴 수(`not_in_list`). 요약의 `catalog` 에 같은 이름의 키가
    /// 생긴다(워커 요약 `worker.catalog.picked`·`not_in_list` 와 같은 뜻). 수치만 담는다.
    pub fn set_catalog_choice(&self, picked: usize, not_in_list: usize) {
        self.lock().catalog_choice = Some((picked, not_in_list));
    }

    /// Phase 257: 제공자가 `catalog_title` 칸이 있는 응답 형식을 거절해(HTTP 400·422) 고정 형식으로 다시 불렀거나, 그
    /// 형식의 호출이 시간 초과로 끝나 남은 호출을 고정 형식으로 부른 실행. 요약의 `catalog.schema_fallback`(true)로 남는다 — 일어난 실행에만 있는 선택 키.
    pub fn set_catalog_schema_fallback(&self) {
        self.lock().catalog_schema_fallback = true;
    }

    /// Phase 268: 고른 요리의 링크 찾기 수치. 요약에 `links {searched, cached, attached, skipped_quota}` 가
    /// 생긴다(수치만 — 제목·주소는 담지 않는다). 워커가 한 링크 찾기는 워커 요약 `worker.links` 에 있다.
    pub fn set_links(&self, counts: crate::ai::links::LinkCounts) {
        self.lock().links = Some(counts);
    }

    /// LLM 호출 1건(사용량 기록 1건)과 그 호출의 웹 검색 횟수.
    pub fn add_llm_call(&self, search_calls: i64) {
        let mut s = self.lock();
        s.llm_calls += 1;
        s.search_calls += u64::try_from(search_calls).unwrap_or(0);
    }

    /// 워커 응답의 `trace`(없으면 `None`). 검사를 통과하지 못하면 버리고 버렸다는 표시만 남긴다.
    pub fn set_worker_trace(&self, raw: Option<&Value>) {
        let Some(raw) = raw else { return };
        let checked = validate_worker_trace(raw);
        if checked.is_none() {
            tracing::warn!("AI worker trace dropped (failed validation)");
        }
        // Phase 263: 가격 정보를 없앴다 — 예전 워커가 보내는 가격 조사 수치(`price_lookup`)는 남기지 않는다
        let checked = checked.map(|mut v| {
            if let Some(o) = v.as_object_mut() {
                o.remove("price_lookup");
            }
            v
        });
        let mut s = self.lock();
        s.worker_dropped = checked.is_none();
        s.worker = checked;
    }

    fn to_value(&self, outcome: &TraceOutcome<'_>) -> Value {
        let total_ms = self.elapsed_ms();
        let s = self.lock();
        let stages: Vec<Value> = s
            .stages
            .iter()
            .enumerate()
            .map(|(i, (name, at))| {
                let end = s.stages.get(i + 1).map(|n| n.1).unwrap_or(total_ms);
                json!({"stage": name, "ms": end.saturating_sub(*at)})
            })
            .collect();
        let mut o = Map::new();
        o.insert("v".into(), json!(TRACE_VERSION));
        o.insert(
            "request_id".into(),
            json!(sanitize_request_id(outcome.request_id)),
        );
        o.insert("pipeline".into(), json!(s.pipeline));
        o.insert(
            "worker_fallback".into(),
            s.fallback.clone().unwrap_or(Value::Null),
        );
        o.insert("stages".into(), Value::Array(stages));
        if s.stages_dropped > 0 {
            o.insert("stages_dropped".into(), json!(s.stages_dropped));
        }
        o.insert("total_ms".into(), json!(total_ms));
        o.insert("inventory_total".into(), json!(s.inventory_total));
        o.insert("inventory_sent".into(), json!(s.inventory_sent));
        o.insert("expired_excluded".into(), json!(s.expired_excluded));
        o.insert("selected_items".into(), json!(s.selected_items));
        o.insert("menus_generated".into(), json!(s.menus_generated));
        o.insert("menus_returned".into(), json!(outcome.menus_returned));
        o.insert(
            "dropped".into(),
            json!({
                "cap": s.dropped_cap,
                "verification": s.dropped_verification,
                "policy": s.dropped_policy,
            }),
        );
        o.insert("llm_calls".into(), json!(s.llm_calls));
        o.insert("search_calls".into(), json!(s.search_calls));
        o.insert("worker".into(), s.worker.clone().unwrap_or(Value::Null));
        if s.worker_dropped {
            o.insert("worker_trace_dropped".into(), json!(true));
        }
        // Phase 249: 선택 키(걸린 메뉴가 있었던 실행에만 있음)
        if s.unreal_dish != (0, 0) {
            let mut unreal = json!({"dropped": s.unreal_dish.0, "kept": s.unreal_dish.1});
            // Phase 251: 선택 키(실제 요리 목록의 후보로 대신 만든 실행에만 있음)
            if s.catalog_fallback > 0 {
                unreal["catalog_fallback"] = json!(s.catalog_fallback);
            }
            // Phase 267: 선택 키 — 세부 사유별 수(0이 아닌 것만)
            let kinds: Map<String, Value> = crate::ai::ingredient_match::UNREAL_KINDS
                .iter()
                .zip(s.unreal_kinds)
                .filter(|(_, n)| *n > 0)
                .map(|(kind, n)| ((*kind).to_string(), json!(n)))
                .collect();
            if !kinds.is_empty() {
                unreal["kinds"] = Value::Object(kinds);
            }
            o.insert("unreal_dish".into(), unreal);
        }
        // Phase 252: 선택 키(대신 만든 실행에만 있음) — 만든 수와 사유 코드
        if s.catalog_fallback > 0 {
            o.insert(
                "catalog_fallback".into(),
                json!({
                    "menus": s.catalog_fallback,
                    "reason": s.catalog_fallback_reason.map(sanitize_code),
                }),
            );
        }
        // Phase 250: 선택 키(정책 단계까지 간 실행에만 있음)
        if let Some((listed, unlisted)) = s.catalog_menus {
            let mut catalog = json!({
                "candidates": s.catalog_candidates,
                "in_catalog": listed,
                "off_catalog": unlisted,
            });
            // Phase 257: 선택 키(응답 형식에 `catalog_title` 칸을 넣은 실행에만 있음)
            if let Some((picked, not_in_list)) = s.catalog_choice {
                catalog["picked"] = json!(picked);
                catalog["not_in_list"] = json!(not_in_list);
            }
            // Phase 257: 선택 키(제공자가 그 형식을 거절해 고정 형식으로 다시 부른 실행에만 있음)
            if s.catalog_schema_fallback {
                catalog["schema_fallback"] = json!(true);
            }
            o.insert("catalog".into(), catalog);
        } else if s.catalog_schema_fallback {
            // Phase 257: 정책 단계 전에 끝난 실행(실패 등)에서도 남긴다
            o.insert("catalog".into(), json!({"schema_fallback": true}));
        }
        // Phase 268: 선택 키(링크 찾기 단계가 링크가 필요한 메뉴를 본 실행에만 있음)
        if let Some(l) = s.links {
            o.insert(
                "links".into(),
                json!({
                    "searched": l.searched,
                    "cached": l.cached,
                    "attached": l.attached,
                    "skipped_quota": l.skipped_quota,
                }),
            );
        }
        if let Some(code) = outcome.error_code {
            o.insert("error_code".into(), json!(sanitize_code(code)));
        }
        Value::Object(o)
    }

    /// 저장할 `trace_json`. 8 KB 를 넘으면 선택 항목(워커 요약 → 단계 목록)을 빼서 맞춘다.
    /// 어떤 이유로든 만들지 못하면 경고만 남기고 `None`(추천은 그대로 진행).
    pub fn build(&self, outcome: &TraceOutcome<'_>) -> Option<String> {
        let build = || -> Option<String> {
            let mut v = self.to_value(outcome);
            let mut text = serde_json::to_string(&v).ok()?;
            if text.len() > TRACE_MAX_BYTES {
                if v["worker"].is_object() {
                    v["worker"] = Value::Null;
                    v["worker_trace_dropped"] = json!(true);
                }
                text = serde_json::to_string(&v).ok()?;
            }
            if text.len() > TRACE_MAX_BYTES {
                let n = v["stages"].as_array().map(Vec::len).unwrap_or(0) as u64
                    + v["stages_dropped"].as_u64().unwrap_or(0);
                v["stages"] = json!([]);
                v["stages_dropped"] = json!(n);
                text = serde_json::to_string(&v).ok()?;
            }
            (text.len() <= TRACE_MAX_BYTES).then_some(text)
        };
        // 요약은 선택 사항: 만들다 패닉해도 추천을 실패시키지 않는다
        let built = std::panic::catch_unwind(std::panic::AssertUnwindSafe(build))
            .ok()
            .flatten();
        if built.is_none() {
            tracing::warn!("AI run trace could not be built; storing none");
        }
        built
    }
}

impl std::fmt::Debug for RunTrace {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str("RunTrace")
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn code_rule_matches_spec() {
        assert!(is_trace_code("build_context"));
        assert!(is_trace_code("synthesis:gpt-4o-mini"));
        assert!(is_trace_code(&"a".repeat(40)));
        assert!(!is_trace_code(&"a".repeat(41)));
        assert!(!is_trace_code(""));
        assert!(!is_trace_code("두부"));
        assert!(!is_trace_code("https://example.com/x"));
        assert!(!is_trace_code("two words"));
        assert_eq!(sanitize_code("실패 code/1"), "___code_1");
        assert_eq!(sanitize_code(""), "unknown");
    }

    #[test]
    fn worker_trace_accepts_counts_and_codes_only() {
        let ok = json!({
            "nodes": [{"node": "build_context", "ms": 3}, {"node": "generate", "ms": 1200.5}],
            "total_ms": 1210,
            "rejections": {"non_fridge": 1},
            "price_lookup": {"requested": 2, "found": 1, "sources": {"ONLINE": 1}},
            "fallback": {"regenerate_failed": false, "fallback_notice": true},
            "route": {"tier": "standard", "decided_by": "rules", "limit": null},
        });
        assert_eq!(validate_worker_trace(&ok), Some(ok.clone()));

        for bad in [
            json!([1, 2]),
            json!("x"),
            json!({"menu": "두부조림"}),
            json!({"url": "https://example.com/a"}),
            json!({"note": "two words"}),
            json!({"한글키": 1}),
            json!({"s": "x".repeat(41)}),
            // 깊이 5
            json!({"a": {"b": {"c": {"d": {"e": 1}}}}}),
            json!({"a": {"b": {"c": [[1]]}}}),
            json!({"list": (0..61).collect::<Vec<i32>>()}),
        ] {
            assert_eq!(validate_worker_trace(&bad), None, "{bad}");
        }
        // 깊이 4 는 허용
        assert!(validate_worker_trace(&json!({"a": {"b": {"c": {"d": 1}}}})).is_some());
        assert!(validate_worker_trace(&json!({"a": (0..60).collect::<Vec<i32>>()})).is_some());
        // 항목마다 규칙은 지키지만 전체가 4096바이트를 넘는다
        let mut big = Map::new();
        for i in 0..60 {
            let inner: Map<String, Value> = (0..60)
                .map(|j| (format!("k{j:02}"), json!("v".repeat(40))))
                .collect();
            big.insert(format!("o{i:02}"), Value::Object(inner));
        }
        assert_eq!(validate_worker_trace(&Value::Object(big)), None);
    }

    #[test]
    fn build_reports_stages_counts_and_caps() {
        let t = RunTrace::new();
        t.set_pipeline(PIPELINE_FAST);
        t.set_inventory(7, 1, 2);
        t.set_inventory_sent(6);
        for i in 0..(TRACE_MAX_STAGES + 5) {
            t.stage(&format!("stage {i}"));
        }
        t.set_generated(6, 5, 4);
        t.set_policy_dropped(4, 3);
        t.add_llm_call(2);
        t.add_llm_call(-1);
        let text = t
            .build(&TraceOutcome {
                request_id: Some("abc123def456"),
                menus_returned: Some(3),
                error_code: None,
            })
            .unwrap();
        assert!(text.len() <= TRACE_MAX_BYTES);
        let v: Value = serde_json::from_str(&text).unwrap();
        assert_eq!(v["v"], 1);
        assert_eq!(v["request_id"], "abc123def456");
        assert_eq!(v["pipeline"], "fast");
        assert_eq!(v["worker_fallback"], Value::Null);
        assert_eq!(v["stages"].as_array().unwrap().len(), TRACE_MAX_STAGES);
        assert_eq!(v["stages"][0]["stage"], "stage_0");
        assert_eq!(v["stages_dropped"], 5);
        assert_eq!(v["inventory_total"], 7);
        assert_eq!(v["inventory_sent"], 6);
        assert_eq!(v["expired_excluded"], 1);
        assert_eq!(v["selected_items"], 2);
        assert_eq!(v["menus_generated"], 6);
        assert_eq!(v["menus_returned"], 3);
        assert_eq!(
            v["dropped"],
            json!({"cap": 1, "verification": 1, "policy": 1})
        );
        assert_eq!(v["llm_calls"], 2);
        assert_eq!(v["search_calls"], 2);
        assert_eq!(v["worker"], Value::Null);
        assert!(v.get("worker_trace_dropped").is_none());
        assert!(v.get("error_code").is_none());
    }

    #[test]
    fn build_never_stores_unsafe_request_id_or_error_text() {
        let t = RunTrace::new();
        let text = t
            .build(&TraceOutcome {
                request_id: Some("두부 id"),
                menus_returned: None,
                error_code: Some("AI TIMEOUT 두부"),
            })
            .unwrap();
        let v: Value = serde_json::from_str(&text).unwrap();
        assert_eq!(v["request_id"], Value::Null);
        assert_eq!(v["error_code"], "AI_TIMEOUT___");
        assert!(!text.contains("두부"));
    }

    #[test]
    fn fallback_clears_worker_values_and_poisoned_lock_still_builds() {
        let t = RunTrace::new();
        t.set_pipeline(PIPELINE_WORKER);
        t.set_worker_trace(Some(&json!({"menus": 2})));
        t.set_generated(3, 3, 1);
        t.set_worker_fallback(FALLBACK_WORKER_NO_MENUS, Some(503));
        t.set_pipeline(PIPELINE_FAST);
        // 잠금을 잡은 채 패닉 → 오염
        let t2 = t.clone();
        let _ = std::thread::spawn(move || {
            let _guard = t2.state.lock().unwrap();
            panic!("poison");
        })
        .join();
        let v: Value = serde_json::from_str(&t.build(&TraceOutcome::default()).unwrap()).unwrap();
        assert_eq!(
            v["worker_fallback"],
            json!({"reason_code": "WORKER_NO_MENUS", "http_status": 503})
        );
        assert_eq!(v["pipeline"], "fast");
        assert_eq!(v["worker"], Value::Null);
        assert_eq!(v["menus_generated"], Value::Null);
    }

    #[test]
    fn hostile_worker_trace_is_marked_dropped() {
        let t = RunTrace::new();
        t.set_worker_trace(Some(&json!({"item": "유기농 두부"})));
        let text = t.build(&TraceOutcome::default()).unwrap();
        let v: Value = serde_json::from_str(&text).unwrap();
        assert_eq!(v["worker"], Value::Null);
        assert_eq!(v["worker_trace_dropped"], true);
        assert!(!text.contains("두부"));
    }
}
