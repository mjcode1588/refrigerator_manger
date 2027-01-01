//! Phase 258: 운영 명령 — `fridge-server scrub-location-data [--apply]`.
//!
//! Phase 257 전에는 AI 추천의 지역 이름표에 요청한 사람의 좌표가 붙어 저장됐다
//! (`경기도 고양시 탄현동 (GPS 37.6912, 126.7654)` 또는 `GPS (37.6912, 126.7654)`). API 는 읽을 때 좌표를 빼지만
//! DB 에는 남아 있으므로, 이 명령으로 지운다.
//!
//! Phase 263: 동네·단골 마트 설정과 AI 추천의 가격 정보를 지우기로 했다. 이 명령이 그 값도 지운다 — 옛 행에
//! 가게 이름·지점·지역 글이 남지 않는다. 배포할 때마다 상태 확인 뒤에 실행해도 되도록(바꿀 것이 없으면 표마다
//! 조건 검색 한 번으로 끝난다) 만들었다.
//!
//! 고치는 곳:
//! - `households.region_name`·`households.preferred_marts`: 값이 있으면 `NULL` 로(두 칸 모두 `NULL` 을 받는
//!   칸이고, API 는 두 칸을 언제나 `null` 로 돌려준다)
//! - `menu_recommendations.result_json`:
//!   - `resolved_region` → [`NEUTRAL_REGION`] (API 가 돌려주는 값)
//!   - 메뉴의 부족 재료마다 가격 후보 목록(`nearby_mart_options`·`online_shopping_options`) → `[]`,
//!     메뉴의 예상 비용(`estimated_missing_cost_nearby_krw`·`estimated_missing_cost_online_krw`) → `null`
//!     (API 가 돌려주는 값과 같다)
//!   - `route.price_lookup` 키 삭제(API 도 돌려주지 않는다)
//!   - 그 밖의 문자열 값에 든 좌표 이름표
//!   - Phase 265: `fallback_notice` 에 든 옛 검색 한도 안내([`OLD_SEARCH_EXHAUSTED_NOTICES`] — `레시피·가격 링크`)
//!     → 지금 문구([`SEARCH_EXHAUSTED_NOTICE`])
//! - `activity_logs.detail_json`(추천 기록 `MENU_RECOMMENDATION` 만): `resolved_region` → [`NEUTRAL_REGION`],
//!   그 밖의 문자열 값에 든 좌표 이름표
//! - `menu_recommendations.request_context_json`: `latitude`·`longitude`·`region_override` 값을 `null` 로
//!
//! 지키는 것:
//! - `--apply` 없이는 세기만 하고 아무것도 쓰지 않는다. 두 번 실행해도 두 번째는 바꿀 것이 없다.
//! - 바꿀 것이 있을 만한 행만 DB 가 골라 준다(`WHERE` 조건 — [`RESULT_SUSPECT_SQL`] 등). 깨끗한 DB 에서는 표마다
//!   조건 검색 한 번(행을 가져오지 않음)으로 끝난다. 조건은 넉넉하게 잡는다(고칠 것이 없는 행이 걸릴 수는 있어도
//!   고칠 행이 빠지지는 않는다).
//! - 기본 키 순서로 [`BATCH_ROWS`] 행씩 읽고, 묶음마다 짧은 트랜잭션 하나로 쓴다(문장 제한 시간 안).
//! - 가구 잠금을 잡지 않는다. 대신 `WHERE id = … AND <칸> = <읽은 값>` 으로 써서, 읽은 뒤 다른 곳에서 바뀐 행은
//!   덮어쓰지 않고 건너뛴다(다음 실행 때 다시 본다). 진행 중(`RUNNING`) 추천은 통째로 건너뛴다. API 가 요청을
//!   받는 중에 실행해도 된다.
//! - JSON 으로 읽히지 않는 행은 건드리지 않고 센다. 다시 쓸 때는 원래 저장 형식(간격 없는 형식 또는
//!   `python_json_dumps`)을 그대로 쓴다.
//! - 출력·예시에 좌표·지역 이름·가게 이름·단골 마트 글을 싣지 않는다(글자 수와 개수만 적는다).
//!
//! Phase 265: 중복 방지 키 표(`idempotency_keys`)는 건드리지 않는다. 응답을 저장하는 경로
//! (`idempotency::IDEMPOTENT_ROUTES`)는 품목·묶음·소비·되돌리기·장보기·보관 장소·`요리했어요` 의 `POST` 뿐이고,
//! 동네·단골 마트 설정(`PATCH …/location-settings`)과 추천 결과(가격·지역 글)는 저장하지 않는다 — 지울 것이 없다.
//! Phase 270: 메뉴 하나 바꾸기·후보에서 직접 고르기의 `POST` 도 응답(추천 결과)을 저장한다 — 그 응답에는 Phase
//! 261·263 부터 지역·가격 글이 없으므로(지역 칸은 고정 값, 가격 칸은 빈 값) 여전히 지울 것이 없다.

use std::sync::LazyLock;

use regex::Regex;
use serde_json::Value as Json;

use crate::ai::quota::SEARCH_EXHAUSTED_NOTICE;
use crate::ai::schema::NEUTRAL_REGION;
use crate::db::Db;
use crate::error::AppResult;
use crate::params;
use crate::services::activity::python_json_dumps;

/// 한 번에 읽고 쓰는 행 수(트랜잭션 하나).
pub const BATCH_ROWS: i64 = 200;
/// 종류마다 보여 주는 예시 수.
pub const MAX_EXAMPLES: usize = 3;

/// 좌표 한 쌍 — Phase 259 이전 `resolve_region_label` 이 붙이던 `{lat:.4}, {lng:.4}` (소수 넷째 자리, 음수 가능, 쉼표 뒤 한 칸).
const COORD_PAIR: &str = r"-?\d{1,3}\.\d{4}, -?\d{1,3}\.\d{4}";

/// `{지역} (GPS 37.6912, 126.7654)` 의 뒷부분(앞 공백 포함) → 지운다.
static LABEL_WITH_REGION_RE: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(&format!(r"\s*\(GPS {COORD_PAIR}\)")).unwrap());
/// `GPS (37.6912, 126.7654)` (가구 지역 없음) → `대한민국`.
static LABEL_ONLY_RE: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(&format!(r"GPS \({COORD_PAIR}\)")).unwrap());
/// 정리 뒤에도 남은 좌표 꼴(두 이름표 형식과 달라 고치지 않은 것) — 세기만 한다.
static LEFTOVER_RE: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"(?i)GPS[\s:(]*-?\d{1,3}\.\d").unwrap());

/// 가격 후보 목록 키(부족 재료마다).
const PRICE_OPTION_KEYS: [&str; 2] = ["nearby_mart_options", "online_shopping_options"];
/// 예상 비용 키(메뉴마다).
const COST_KEYS: [&str; 2] = [
    "estimated_missing_cost_nearby_krw",
    "estimated_missing_cost_online_krw",
];
/// Phase 265: 가격 정보를 없애기 전(Phase 263 이전)의 검색 한도 안내 문구 — Rust 서버와 Python 워커가 같은 글을
/// 썼다. 다른 안내와 한 칸 띄어 이어 붙여 저장되기도 하므로 `fallback_notice` 안의 이 글(토씨 하나 다르지 않은
/// 것)만 [`SEARCH_EXHAUSTED_NOTICE`] 로 바꾼다.
pub const OLD_SEARCH_EXHAUSTED_NOTICES: [&str; 1] = [
    "오늘 무료 웹검색 한도를 모두 사용해 검색 없이 추천했어요. 레시피·가격 링크는 검색 결과 페이지로 안내해요.",
];
/// 옛 안내 문구에만 있는 말(행을 고르는 조건·테스트용).
pub const OLD_NOTICE_MARKER: &str = "레시피·가격 링크";
/// 요청 조건에서 `null` 로 바꾸는 키.
const CONTEXT_KEYS: [&str; 3] = ["latitude", "longitude", "region_override"];

/// `<column>` 에서, 이미 정리된 꼴(`"키":<값>` — 간격 없는 형식과 `python_json_dumps` 형식)을 뺀 글을 만드는 SQL.
fn strip_clean_sql(column: &str, keys: &[&str], clean_value: &str) -> String {
    let mut expr = column.to_string();
    for key in keys {
        for sep in [":", ": "] {
            expr = format!("REPLACE({expr}, '\"{key}\"{sep}{clean_value}', '')");
        }
    }
    expr
}

/// `<column>` 의 `resolved_region` 이 [`NEUTRAL_REGION`] 이 아닌지(키가 없으면 해당 없음).
fn region_suspect_sql(column: &str) -> String {
    format!(
        "({column} LIKE '%\"resolved_region\"%' AND {column} NOT LIKE '%\"resolved_region\":\"{NEUTRAL_REGION}\"%' \
         AND {column} NOT LIKE '%\"resolved_region\": \"{NEUTRAL_REGION}\"%')"
    )
}

/// 추천 결과(`result_json`)에 바꿀 것이 있을 만한 행: 좌표 글, 중립 값이 아닌 지역, `price_lookup`, 비어 있지 않은
/// 가격 후보 목록, `null` 이 아닌 예상 비용. (정리된 꼴을 모두 지운 뒤에도 그 키가 남아 있으면 정리되지 않은 것이다.)
/// Phase 265: 옛 안내 문구의 말([`OLD_NOTICE_MARKER`])이 든 행도 고른다(두 저장 형식 모두 한글을 그대로 쓴다).
///
/// 좌표 글은 대문자 `GPS` 로 찾는다 — 좌표 이름표를 지우는 규칙([`scrub_label_text`])이 보는 글자와 같다
/// (`LOWER(…)` 로 대소문자를 가리지 않게 하면 PostgreSQL 에서 이 조건 하나가 나머지를 모두 합친 것만큼 느리다).
/// 비용(개발 장비, 결과 하나 7 KB 기준): 깨끗한 행 하나에 약 65 µs — 1,000행 0.07초, 10,000행 0.7초. 글 안을
/// 찾는 조건이라 색인은 쓰지 못하고 표 전체를 한 번 읽는다(행 수에 비례).
pub static RESULT_SUSPECT_SQL: LazyLock<String> = LazyLock::new(|| {
    let options = strip_clean_sql("result_json", &PRICE_OPTION_KEYS, "[]");
    let costs = strip_clean_sql("result_json", &COST_KEYS, "null");
    format!(
        "(result_json LIKE '%GPS%' OR {region} OR result_json LIKE '%price_lookup%' \
         OR result_json LIKE '%{OLD_NOTICE_MARKER}%' \
         OR {options} LIKE '%mart_options\"%' OR {options} LIKE '%shopping_options\"%' \
         OR {costs} LIKE '%estimated_missing_cost%')",
        region = region_suspect_sql("result_json"),
    )
});

/// 요청 조건(`request_context_json`)에 바꿀 것이 있을 만한 행: `null` 이 아닌 좌표·직접 적은 지역.
pub static CONTEXT_SUSPECT_SQL: LazyLock<String> = LazyLock::new(|| {
    let stripped = strip_clean_sql("request_context_json", &CONTEXT_KEYS, "null");
    format!(
        "({stripped} LIKE '%\"latitude\"%' OR {stripped} LIKE '%\"longitude\"%' \
         OR {stripped} LIKE '%\"region_override\"%')"
    )
});

/// 추천 활동 기록(`detail_json`)에 바꿀 것이 있을 만한 행: 좌표 글, 중립 값이 아닌 지역.
pub static ACTIVITY_SUSPECT_SQL: LazyLock<String> = LazyLock::new(|| {
    format!(
        "(detail_json LIKE '%GPS%' OR {})",
        region_suspect_sql("detail_json")
    )
});

/// 고치는 칸.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Target {
    ResultJson,
    RequestContext,
    ActivityDetail,
    /// Phase 263: `households.region_name`
    HouseholdRegion,
    /// Phase 263: `households.preferred_marts`
    HouseholdMarts,
}

impl Target {
    pub const ALL: [Target; 5] = [
        Target::HouseholdRegion,
        Target::HouseholdMarts,
        Target::ResultJson,
        Target::RequestContext,
        Target::ActivityDetail,
    ];

    pub fn table(self) -> &'static str {
        match self {
            Target::ResultJson | Target::RequestContext => "menu_recommendations",
            Target::ActivityDetail => "activity_logs",
            Target::HouseholdRegion | Target::HouseholdMarts => "households",
        }
    }

    pub fn column(self) -> &'static str {
        match self {
            Target::ResultJson => "result_json",
            Target::RequestContext => "request_context_json",
            Target::ActivityDetail => "detail_json",
            Target::HouseholdRegion => "region_name",
            Target::HouseholdMarts => "preferred_marts",
        }
    }
}

/// 한 행의 한 칸을 `old` → `new` 로 바꾸려는 계획. `new` 가 `None` 이면 `NULL` 로 바꾼다(가구 설정).
#[derive(Debug, Clone, PartialEq)]
pub struct PlannedChange {
    pub target: Target,
    pub id: i64,
    pub old: String,
    pub new: Option<String>,
}

/// 칸 하나의 집계.
#[derive(Debug, Clone, Default, PartialEq)]
pub struct ColumnReport {
    /// 바꿀 것이 있는 행
    pub to_change: u64,
    /// 실제로 바꾼 행(`--apply`)
    pub changed: u64,
    /// JSON 으로 읽히지 않아 건드리지 않은 행
    pub unparsable: u64,
    /// 읽은 뒤 다른 곳에서 바뀌어(또는 진행 중이 되어) 쓰지 않은 행
    pub skipped_changed: u64,
    /// 저장 형식이 두 형식과 달라 간격·숫자 표기가 달라질 수 있는 행(내용은 같다)
    pub reformatted: u64,
    /// 두 이름표 형식과 달라 고치지 않은 좌표 꼴 문자열이 남은 행
    pub leftover: u64,
}

#[derive(Debug, Clone, Default, PartialEq)]
pub struct ScrubReport {
    pub applied: bool,
    /// 조건 검색에 걸려 읽은 행 수(바꿀 것이 있을 만한 행)
    pub scanned_recommendations: u64,
    pub scanned_activity_logs: u64,
    pub scanned_households: u64,
    /// 진행 중(`RUNNING`)이라 건너뛴 추천
    pub skipped_running: u64,
    /// Phase 263: `households.region_name`
    pub household_region: ColumnReport,
    /// Phase 263: `households.preferred_marts`
    pub household_marts: ColumnReport,
    pub result_json: ColumnReport,
    /// `result_json` 에서 지역 이름(`resolved_region`)을 바꿀 행
    pub result_region_rows: u64,
    /// Phase 263: `result_json` 에서 가격 정보(가격 후보·예상 비용·`price_lookup`)를 비울 행
    pub result_price_rows: u64,
    /// Phase 263: 비울 가격 후보 수(모든 행의 합)
    pub result_price_options: u64,
    /// Phase 263: `null` 로 바꿀 예상 비용 칸 수(모든 행의 합)
    pub result_cost_fields: u64,
    /// `result_json` 에서 바꿀 그 밖의 문자열 값(좌표 이름표) 수
    pub result_other_strings: u64,
    /// Phase 265: `result_json` 에서 옛 검색 한도 안내 문구를 지금 문구로 바꿀 행
    pub result_notice_rows: u64,
    pub request_context_json: ColumnReport,
    /// 요청 조건에서 좌표를 지울 행
    pub request_coordinate_rows: u64,
    /// Phase 263: 요청 조건에서 직접 적은 지역(`region_override`)을 지울 행
    pub request_region_rows: u64,
    pub activity_detail_json: ColumnReport,
    /// Phase 263: 활동 기록에서 지역 이름을 바꿀 행
    pub activity_region_rows: u64,
    /// (종류, 글자 수·개수만 적은 글 — 저장된 글은 싣지 않는다)
    pub examples: Vec<(&'static str, String)>,
}

impl ScrubReport {
    pub fn column(&self, target: Target) -> &ColumnReport {
        match target {
            Target::ResultJson => &self.result_json,
            Target::RequestContext => &self.request_context_json,
            Target::ActivityDetail => &self.activity_detail_json,
            Target::HouseholdRegion => &self.household_region,
            Target::HouseholdMarts => &self.household_marts,
        }
    }

    fn column_mut(&mut self, target: Target) -> &mut ColumnReport {
        match target {
            Target::ResultJson => &mut self.result_json,
            Target::RequestContext => &mut self.request_context_json,
            Target::ActivityDetail => &mut self.activity_detail_json,
            Target::HouseholdRegion => &mut self.household_region,
            Target::HouseholdMarts => &mut self.household_marts,
        }
    }

    fn add_example(&mut self, kind: &'static str, text: String) {
        if self.examples.iter().filter(|(k, _)| *k == kind).count() < MAX_EXAMPLES {
            self.examples.push((kind, text));
        }
    }

    /// 바꿀 것이 있는 행(칸) 수의 합.
    pub fn total_to_change(&self) -> u64 {
        Target::ALL.iter().map(|t| self.column(*t).to_change).sum()
    }

    /// 실제로 바꾼 행(칸) 수의 합.
    pub fn total_changed(&self) -> u64 {
        Target::ALL.iter().map(|t| self.column(*t).changed).sum()
    }

    /// 사람이 읽는 출력(좌표·지역 이름·가게 이름은 싣지 않는다 — 개수와 글자 수만).
    pub fn lines(&self) -> Vec<String> {
        let mut out = vec![
            if self.applied {
                "위치·가격 정보 정리: 실행했습니다.".to_string()
            } else {
                "위치·가격 정보 정리: 미리보기(아무것도 바꾸지 않았습니다).".to_string()
            },
            format!(
                "바꿀 것이 있을 만해 읽은 행: households {}건, menu_recommendations {}건, activity_logs(추천 기록) {}건",
                self.scanned_households, self.scanned_recommendations, self.scanned_activity_logs
            ),
        ];
        for target in Target::ALL {
            let c = self.column(target);
            let mut line = format!(
                "- {}.{}: {} {}행",
                target.table(),
                target.column(),
                if self.applied { "바꾼" } else { "바꿀" },
                if self.applied { c.changed } else { c.to_change },
            );
            match target {
                Target::ResultJson => line.push_str(&format!(
                    " (지역 이름 {}행, 가격 정보 {}행 — 가격 후보 {}개·예상 비용 {}칸, 좌표가 든 그 밖의 문자열 {}개)",
                    self.result_region_rows,
                    self.result_price_rows,
                    self.result_price_options,
                    self.result_cost_fields,
                    self.result_other_strings
                )),
                Target::RequestContext => line.push_str(&format!(
                    " (좌표 {}행, 직접 적은 지역 {}행)",
                    self.request_coordinate_rows, self.request_region_rows
                )),
                Target::ActivityDetail => {
                    line.push_str(&format!(" (지역 이름 {}행)", self.activity_region_rows))
                }
                Target::HouseholdRegion | Target::HouseholdMarts => {}
            }
            if !matches!(target, Target::HouseholdRegion | Target::HouseholdMarts) {
                line.push_str(&format!(", 읽을 수 없는 JSON {}행", c.unparsable));
            }
            if self.applied {
                line.push_str(&format!(", 그사이 바뀌어 건너뜀 {}행", c.skipped_changed));
            }
            if c.reformatted > 0 {
                line.push_str(&format!(
                    ", 저장 형식이 달라 간격·숫자 표기가 바뀔 수 있는 행 {}",
                    c.reformatted
                ));
            }
            if c.leftover > 0 {
                line.push_str(&format!(
                    ", 형식이 달라 고치지 않은 좌표 꼴이 남은 행 {}",
                    c.leftover
                ));
            }
            out.push(line);
            // Phase 265: 있을 때만 적는다(없으면 출력은 전과 같다)
            if target == Target::ResultJson && self.result_notice_rows > 0 {
                out.push(format!(
                    "  · 옛 검색 한도 안내 문구(가격 링크 언급)를 지금 문구로 {} 행: {}",
                    if self.applied { "바꾼" } else { "바꿀" },
                    self.result_notice_rows
                ));
            }
        }
        out.push(format!(
            "- 진행 중(RUNNING)이라 건너뛴 추천: {}건",
            self.skipped_running
        ));
        if !self.examples.is_empty() {
            out.push("예시(저장된 글은 싣지 않고 글자 수·개수만 적음):".into());
            for (kind, text) in &self.examples {
                out.push(format!("  [{kind}] {text}"));
            }
        }
        if self.total_to_change() == 0 {
            out.push("바꿀 것이 없습니다.".into());
        } else if !self.applied {
            out.push(
                "실제로 바꾸려면 먼저 DB 를 백업하세요: BACKUP_TAG=_prescrub bash scripts/backup_db.sh"
                    .into(),
            );
            out.push("그다음 같은 명령 끝에 --apply 를 붙여 실행하세요.".into());
        }
        out
    }
}

/// 예시용: 글 내용 대신 글자 수만 적는다(`동네 값 (7자)`).
pub fn masked_length(what: &str, text: &str) -> String {
    format!("{what} ({}자)", text.chars().count())
}

/// 문자열 값 하나에서 두 이름표 형식의 좌표를 뺀다. 바뀌지 않으면 `None`.
pub fn scrub_label_text(text: &str) -> Option<String> {
    if !text.contains("GPS") {
        return None;
    }
    let step = LABEL_WITH_REGION_RE.replace_all(text, "");
    let cleaned = LABEL_ONLY_RE.replace_all(&step, NEUTRAL_REGION);
    (cleaned != text).then(|| cleaned.into_owned())
}

/// JSON 하나를 정리한 결과.
#[derive(Debug, Clone, Default, PartialEq)]
pub struct Scrubbed {
    /// 바뀐 JSON 글(바뀌지 않았으면 `None`)
    pub new: Option<String>,
    /// `resolved_region`(요청 조건에서는 `region_override`)을 바꿨는지
    pub region_changed: bool,
    /// 비운 가격 후보 수
    pub price_options: u64,
    /// `null` 로 바꾼 예상 비용 칸 수
    pub cost_fields: u64,
    /// `route.price_lookup` 을 지웠는지
    pub price_lookup_removed: bool,
    /// `null` 로 바꾼 좌표 칸 수(요청 조건)
    pub coordinate_fields: u64,
    /// 바꾼 그 밖의 문자열 값(좌표 이름표) 수
    pub other_strings: u64,
    /// Phase 265: 옛 검색 한도 안내 문구를 지금 문구로 바꿨는지
    pub notice_changed: bool,
    /// 저장 형식을 그대로 되살리지 못했는지
    pub reformatted: bool,
    /// 고치지 않은 좌표 꼴이 남았는지
    pub leftover: bool,
    /// 예시에 쓸 글(글자 수·개수만 — 저장된 글은 담지 않는다)
    pub notes: Vec<String>,
}

impl Scrubbed {
    /// 가격 정보를 하나라도 비웠는지.
    pub fn price_changed(&self) -> bool {
        self.price_options > 0 || self.cost_fields > 0 || self.price_lookup_removed
    }
}

fn walk_strings(v: &mut Json, out: &mut Scrubbed) {
    match v {
        Json::String(s) => {
            if let Some(new) = scrub_label_text(s) {
                out.notes.push(masked_length("좌표가 든 글", s));
                *s = new;
                out.other_strings += 1;
            }
            if LEFTOVER_RE.is_match(s) {
                out.leftover = true;
            }
        }
        Json::Array(a) => a.iter_mut().for_each(|x| walk_strings(x, out)),
        Json::Object(o) => o.values_mut().for_each(|x| walk_strings(x, out)),
        _ => {}
    }
}

/// 바뀐 값을 원래 저장 형식으로 다시 쓴다 → (글, 형식을 되살리지 못했는지).
fn serialize_like(original: &str, parsed_original: &Json, new: &Json) -> (String, bool) {
    if parsed_original.to_string().as_str() == original {
        return (new.to_string(), false);
    }
    if python_json_dumps(parsed_original) == original {
        return (python_json_dumps(new), false);
    }
    // 두 형식 어느 쪽으로도 원문이 되살아나지 않는다(옛 서버가 쓴 숫자 표기 등) — 가까운 쪽으로 쓴다
    if original.contains("\": ") {
        (python_json_dumps(new), true)
    } else {
        (new.to_string(), true)
    }
}

/// 맨 위 `resolved_region` 이 [`NEUTRAL_REGION`] 이 아니면 그 값으로 바꾼다(키가 없으면 그대로).
fn neutralize_region(v: &mut Json, out: &mut Scrubbed) {
    let Some(slot) = v.get_mut("resolved_region") else {
        return;
    };
    if slot.as_str() == Some(NEUTRAL_REGION) {
        return;
    }
    out.notes.push(match slot.as_str() {
        Some(text) => masked_length("지역 이름", text),
        None => "지역 이름 (글이 아닌 값)".into(),
    });
    *slot = Json::String(NEUTRAL_REGION.into());
    out.region_changed = true;
}

/// Phase 263: 추천 결과의 가격 정보를 API 가 돌려주는 값으로 비운다 — 부족 재료의 가격 후보 목록은 `[]`,
/// 메뉴의 예상 비용은 `null`, `route.price_lookup` 은 삭제. 키가 없으면 만들지 않는다.
fn empty_price_data(v: &mut Json, out: &mut Scrubbed) {
    if let Some(Json::Array(menus)) = v.get_mut("menus") {
        for menu in menus.iter_mut() {
            for key in COST_KEYS {
                if let Some(slot) = menu.get_mut(key)
                    && !slot.is_null()
                {
                    *slot = Json::Null;
                    out.cost_fields += 1;
                }
            }
            let Some(Json::Array(missing)) = menu.get_mut("missing_ingredients") else {
                continue;
            };
            for miss in missing.iter_mut() {
                for key in PRICE_OPTION_KEYS {
                    let Some(slot) = miss.get_mut(key) else {
                        continue;
                    };
                    match slot {
                        Json::Array(a) if a.is_empty() => {}
                        Json::Array(a) => {
                            out.price_options += a.len() as u64;
                            a.clear();
                        }
                        // 목록이 아닌 값(옛 형식 오류)도 빈 목록으로 — 예전 앱은 이 칸을 목록으로만 읽는다
                        _ => {
                            out.price_options += 1;
                            *slot = Json::Array(Vec::new());
                        }
                    }
                }
            }
        }
    }
    if let Some(Json::Object(route)) = v.get_mut("route")
        && route.remove("price_lookup").is_some()
    {
        out.price_lookup_removed = true;
    }
    if out.price_changed() {
        out.notes.push(format!(
            "가격 후보 {}개, 예상 비용 {}칸",
            out.price_options, out.cost_fields
        ));
    }
}

/// Phase 265: 맨 위 `fallback_notice` 에 든 옛 검색 한도 안내 문구([`OLD_SEARCH_EXHAUSTED_NOTICES`])를 지금 문구로
/// 바꾼다. 같은 글만 바꾸고(다른 안내와 이어 붙은 글에서는 그 부분만), 지금 문구에는 옛 글이 없어 두 번째는
/// 바꿀 것이 없다.
fn rewrite_old_notice(v: &mut Json, out: &mut Scrubbed) {
    let Some(Json::String(notice)) = v.get_mut("fallback_notice") else {
        return;
    };
    if !notice.contains(OLD_NOTICE_MARKER) {
        return;
    }
    let mut new = notice.clone();
    for old in OLD_SEARCH_EXHAUSTED_NOTICES {
        new = new.replace(old, SEARCH_EXHAUSTED_NOTICE);
    }
    if new != *notice {
        *notice = new;
        out.notice_changed = true;
        out.notes.push("옛 검색 한도 안내 문구".into());
    }
}

/// 바뀐 값이 있으면 원래 형식으로 다시 쓴다. 다시 읽어 같은 값이 아니면 건드리지 않는다(`None`).
fn finish(raw: &str, original: &Json, v: Json, mut out: Scrubbed) -> Option<Scrubbed> {
    if v != *original {
        let (text, reformatted) = serialize_like(raw, original, &v);
        if serde_json::from_str::<Json>(&text).ok().as_ref() != Some(&v) {
            return None;
        }
        out.new = Some(text);
        out.reformatted = reformatted;
    }
    Some(out)
}

/// 추천 결과 JSON: 지역 이름 → [`NEUTRAL_REGION`], 가격 정보 비움, 나머지 문자열 값의 좌표 이름표 삭제.
/// JSON 으로 읽히지 않으면 `None`.
pub fn scrub_result_json(raw: &str) -> Option<Scrubbed> {
    let original: Json = serde_json::from_str(raw).ok()?;
    let mut v = original.clone();
    let mut out = Scrubbed::default();
    neutralize_region(&mut v, &mut out);
    empty_price_data(&mut v, &mut out);
    rewrite_old_notice(&mut v, &mut out);
    walk_strings(&mut v, &mut out);
    finish(raw, &original, v, out)
}

/// 추천 활동 기록 JSON: 지역 이름 → [`NEUTRAL_REGION`], 나머지 문자열 값의 좌표 이름표 삭제.
/// JSON 으로 읽히지 않으면 `None`.
pub fn scrub_activity_json(raw: &str) -> Option<Scrubbed> {
    let original: Json = serde_json::from_str(raw).ok()?;
    let mut v = original.clone();
    let mut out = Scrubbed::default();
    neutralize_region(&mut v, &mut out);
    walk_strings(&mut v, &mut out);
    finish(raw, &original, v, out)
}

/// 요청 조건 JSON: 맨 위 `latitude`·`longitude`·`region_override` 값을 `null` 로. JSON 으로 읽히지 않으면 `None`.
pub fn scrub_request_context_json(raw: &str) -> Option<Scrubbed> {
    let original: Json = serde_json::from_str(raw).ok()?;
    let mut v = original.clone();
    let mut out = Scrubbed::default();
    for key in CONTEXT_KEYS {
        let Some(slot) = v.get_mut(key) else { continue };
        if slot.is_null() {
            continue;
        }
        if key == "region_override" {
            out.region_changed = true;
            out.notes.push(match slot.as_str() {
                Some(text) => masked_length("직접 적은 지역", text),
                None => "직접 적은 지역 (글이 아닌 값)".into(),
            });
        } else {
            out.coordinate_fields += 1;
        }
        *slot = Json::Null;
    }
    if out.coordinate_fields > 0 {
        out.notes.push(format!("좌표 {}칸", out.coordinate_fields));
    }
    finish(raw, &original, v, out)
}

/// 한 칸을 살펴 집계하고, 바꿀 것이 있으면 계획에 넣는다.
fn plan_column(
    target: Target,
    id: i64,
    raw: &str,
    report: &mut ScrubReport,
    changes: &mut Vec<PlannedChange>,
) {
    let (scrubbed, kind) = match target {
        Target::RequestContext => (
            scrub_request_context_json(raw),
            "menu_recommendations.request_context_json",
        ),
        Target::ResultJson => (scrub_result_json(raw), "menu_recommendations.result_json"),
        Target::ActivityDetail => (scrub_activity_json(raw), "activity_logs.detail_json"),
        Target::HouseholdRegion | Target::HouseholdMarts => return,
    };
    let Some(s) = scrubbed else {
        report.column_mut(target).unparsable += 1;
        return;
    };
    if s.leftover {
        report.column_mut(target).leftover += 1;
    }
    let Some(new) = s.new.clone() else {
        return;
    };
    let column = report.column_mut(target);
    column.to_change += 1;
    column.reformatted += u64::from(s.reformatted);
    match target {
        Target::ResultJson => {
            report.result_region_rows += u64::from(s.region_changed);
            report.result_price_rows += u64::from(s.price_changed());
            report.result_price_options += s.price_options;
            report.result_cost_fields += s.cost_fields;
            report.result_other_strings += s.other_strings;
            report.result_notice_rows += u64::from(s.notice_changed);
        }
        Target::ActivityDetail => report.activity_region_rows += u64::from(s.region_changed),
        Target::RequestContext => {
            report.request_region_rows += u64::from(s.region_changed);
            report.request_coordinate_rows += u64::from(s.coordinate_fields > 0);
        }
        Target::HouseholdRegion | Target::HouseholdMarts => {}
    }
    if !s.notes.is_empty() {
        report.add_example(kind, format!("id {id}: {}", s.notes.join(", ")));
    }
    changes.push(PlannedChange {
        target,
        id,
        old: raw.to_string(),
        new: Some(new),
    });
}

/// 한 묶음을 읽어 계획을 세운다(쓰지 않는다).
#[derive(Debug, Clone, Default, PartialEq)]
pub struct BatchPlan {
    /// 이번에 읽은 마지막 id (`None` 이면 더 읽을 행이 없다)
    pub last_id: Option<i64>,
    pub changes: Vec<PlannedChange>,
}

/// Phase 263: `households` 에서 동네·단골 마트 값이 있는 행(`id > after_id`)을 `limit` 개 읽어 계획을 세운다.
pub async fn plan_households(
    db: &Db,
    after_id: i64,
    limit: i64,
    report: &mut ScrubReport,
) -> AppResult<BatchPlan> {
    let mut tx = db.begin().await?;
    let rows = tx
        .fetch_all(
            "SELECT id, region_name, preferred_marts FROM households WHERE id > $1 \
             AND (region_name IS NOT NULL OR preferred_marts IS NOT NULL) ORDER BY id LIMIT $2",
            params![after_id, limit],
        )
        .await?;
    tx.commit().await?;
    let mut plan = BatchPlan::default();
    for row in &rows {
        let id: i64 = row.get("id")?;
        plan.last_id = Some(id);
        report.scanned_households += 1;
        let mut notes = Vec::new();
        let columns = [
            (Target::HouseholdRegion, "동네 값"),
            (Target::HouseholdMarts, "단골 마트 값"),
        ];
        for (target, what) in columns {
            let Some(old) = row.get::<Option<String>>(target.column())? else {
                continue;
            };
            report.column_mut(target).to_change += 1;
            notes.push(masked_length(what, &old));
            plan.changes.push(PlannedChange {
                target,
                id,
                old,
                new: None,
            });
        }
        report.add_example("households", format!("id {id}: {}", notes.join(", ")));
    }
    Ok(plan)
}

/// `menu_recommendations` 에서 바꿀 것이 있을 만한 행(`id > after_id`)을 `limit` 개 읽어 계획을 세운다.
pub async fn plan_recommendations(
    db: &Db,
    after_id: i64,
    limit: i64,
    report: &mut ScrubReport,
) -> AppResult<BatchPlan> {
    let mut tx = db.begin().await?;
    let rows = tx
        .fetch_all(
            &format!(
                "SELECT id, status, result_json, request_context_json FROM menu_recommendations \
                 WHERE id > $1 AND ({} OR {}) ORDER BY id LIMIT $2",
                *RESULT_SUSPECT_SQL, *CONTEXT_SUSPECT_SQL
            ),
            params![after_id, limit],
        )
        .await?;
    tx.commit().await?;
    let mut plan = BatchPlan::default();
    for row in &rows {
        let id: i64 = row.get("id")?;
        plan.last_id = Some(id);
        report.scanned_recommendations += 1;
        if row.get::<String>("status")? == "RUNNING" {
            report.skipped_running += 1;
            continue;
        }
        let result_json: String = row.get("result_json")?;
        plan_column(
            Target::ResultJson,
            id,
            &result_json,
            report,
            &mut plan.changes,
        );
        let context: String = row.get("request_context_json")?;
        plan_column(
            Target::RequestContext,
            id,
            &context,
            report,
            &mut plan.changes,
        );
    }
    Ok(plan)
}

/// `activity_logs` 의 추천 기록에서 바꿀 것이 있을 만한 행(`id > after_id`)을 `limit` 개 읽어 계획을 세운다.
pub async fn plan_activity_logs(
    db: &Db,
    after_id: i64,
    limit: i64,
    report: &mut ScrubReport,
) -> AppResult<BatchPlan> {
    let mut tx = db.begin().await?;
    let rows = tx
        .fetch_all(
            &format!(
                "SELECT id, detail_json FROM activity_logs WHERE id > $1 \
                 AND entity_type = 'MENU_RECOMMENDATION' AND detail_json IS NOT NULL AND {} \
                 ORDER BY id LIMIT $2",
                *ACTIVITY_SUSPECT_SQL
            ),
            params![after_id, limit],
        )
        .await?;
    tx.commit().await?;
    let mut plan = BatchPlan::default();
    for row in &rows {
        let id: i64 = row.get("id")?;
        plan.last_id = Some(id);
        report.scanned_activity_logs += 1;
        let detail: String = row.get("detail_json")?;
        plan_column(
            Target::ActivityDetail,
            id,
            &detail,
            report,
            &mut plan.changes,
        );
    }
    Ok(plan)
}

/// 계획한 변경을 트랜잭션 하나로 쓴다. 읽은 값과 지금 값이 다르면(또는 추천이 진행 중이면) 쓰지 않고 센다.
pub async fn apply_changes(
    db: &Db,
    changes: &[PlannedChange],
    report: &mut ScrubReport,
) -> AppResult<()> {
    if changes.is_empty() {
        return Ok(());
    }
    let mut tx = db.begin().await?;
    let mut outcomes = Vec::with_capacity(changes.len());
    for change in changes {
        let sql = match change.target {
            Target::ResultJson => {
                "UPDATE menu_recommendations SET result_json = $1 WHERE id = $2 AND result_json = $3 \
                 AND status <> 'RUNNING'"
            }
            Target::RequestContext => {
                "UPDATE menu_recommendations SET request_context_json = $1 WHERE id = $2 \
                 AND request_context_json = $3 AND status <> 'RUNNING'"
            }
            Target::ActivityDetail => {
                "UPDATE activity_logs SET detail_json = $1 WHERE id = $2 AND detail_json = $3"
            }
            Target::HouseholdRegion => {
                "UPDATE households SET region_name = $1 WHERE id = $2 AND region_name = $3"
            }
            Target::HouseholdMarts => {
                "UPDATE households SET preferred_marts = $1 WHERE id = $2 AND preferred_marts = $3"
            }
        };
        let n = tx
            .execute(sql, params![change.new.clone(), change.id, &change.old])
            .await?;
        outcomes.push((change.target, n > 0));
    }
    tx.commit().await?;
    // 커밋한 뒤에 센다(실패해 되돌린 묶음을 바꾼 것으로 세지 않게)
    for (target, written) in outcomes {
        let column = report.column_mut(target);
        if written {
            column.changed += 1;
        } else {
            column.skipped_changed += 1;
        }
    }
    Ok(())
}

/// 전체 실행. `apply` 가 거짓이면 세기만 한다.
pub async fn scrub_location_data(db: &Db, apply: bool) -> AppResult<ScrubReport> {
    scrub_location_data_with(db, apply, BATCH_ROWS).await
}

/// [`scrub_location_data`] 와 같고 묶음 크기만 정한다(테스트용).
pub async fn scrub_location_data_with(
    db: &Db,
    apply: bool,
    batch_rows: i64,
) -> AppResult<ScrubReport> {
    let batch_rows = batch_rows.max(1);
    let mut report = ScrubReport {
        applied: apply,
        ..Default::default()
    };
    // 읽은 마지막 id 뒤로만 나아가므로, 쓰지 못한 행(그사이 바뀜·진행 중·읽을 수 없음)이 조건에 계속 걸려도 같은
    // 행을 다시 읽지 않는다(끝난다).
    let mut after_id = 0;
    loop {
        let plan = plan_households(db, after_id, batch_rows, &mut report).await?;
        let Some(last) = plan.last_id else { break };
        if apply {
            apply_changes(db, &plan.changes, &mut report).await?;
        }
        after_id = last;
    }
    let mut after_id = 0;
    loop {
        let plan = plan_recommendations(db, after_id, batch_rows, &mut report).await?;
        let Some(last) = plan.last_id else { break };
        if apply {
            apply_changes(db, &plan.changes, &mut report).await?;
        }
        after_id = last;
    }
    let mut after_id = 0;
    loop {
        let plan = plan_activity_logs(db, after_id, batch_rows, &mut report).await?;
        let Some(last) = plan.last_id else { break };
        if apply {
            apply_changes(db, &plan.changes, &mut report).await?;
        }
        after_id = last;
    }
    Ok(report)
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn scrubs_exactly_the_two_label_forms() {
        assert_eq!(
            scrub_label_text("이마트 (경기도 고양시 탄현동 (GPS 37.6912, 126.7654))").as_deref(),
            Some("이마트 (경기도 고양시 탄현동)")
        );
        assert_eq!(
            scrub_label_text("이마트 (GPS (-33.8688, 151.2093))").as_deref(),
            Some("이마트 (대한민국)")
        );
        // 이름표 형식이 아닌 글은 건드리지 않는다
        for untouched in [
            "GPS 수신기 2개",
            "우유 (1.5L, 2.0L)",
            "탄현동 (GPS 37.69, 126.76)",
            "탄현동 (gps 37.6912, 126.7654)",
        ] {
            assert_eq!(scrub_label_text(untouched), None, "{untouched}");
        }
    }

    #[test]
    fn examples_carry_lengths_only() {
        assert_eq!(masked_length("동네 값", "고양시 탄현동"), "동네 값 (7자)");
        let raw = json!({"resolved_region": "탄현동 (GPS 37.6912, 126.7654)", "menus": [{
            "estimated_missing_cost_nearby_krw": 2980,
            "missing_ingredients": [{"name": "대파", "nearby_mart_options": [{"store_name": "이마트 탄현점"}]}]
        }]})
        .to_string();
        let s = scrub_result_json(&raw).unwrap();
        let notes = s.notes.join(" / ");
        assert_eq!(notes, "지역 이름 (27자) / 가격 후보 1개, 예상 비용 1칸");
        for secret in ["탄현", "37.69", "126.76", "이마트", "2980"] {
            assert!(!notes.contains(secret), "{notes}");
        }
    }

    #[test]
    fn keeps_the_stored_format() {
        let v = json!({"resolved_region": "탄현동 (GPS 37.6912, 126.7654)", "menus": [], "n": 1.5});
        for (raw, expected) in [
            (
                v.to_string(),
                r#"{"resolved_region":"대한민국","menus":[],"n":1.5}"#,
            ),
            (
                python_json_dumps(&v),
                r#"{"resolved_region": "대한민국", "menus": [], "n": 1.5}"#,
            ),
        ] {
            let s = scrub_result_json(&raw).unwrap();
            assert_eq!(s.new.as_deref(), Some(expected));
            assert!(s.region_changed && !s.reformatted && !s.leftover);
            // 두 번째는 바꿀 것이 없다
            assert_eq!(scrub_result_json(expected).unwrap().new, None);
        }
        assert_eq!(scrub_result_json("{not json"), None);
    }

    #[test]
    fn price_data_becomes_what_the_api_returns() {
        let raw = json!({
            "resolved_region": "대한민국",
            "menus": [{
                "title": "김치찌개",
                "missing_ingredients": [
                    {"name": "두부", "nearby_mart_options": [{"store_name": "이마트 탄현점", "price_krw": 1980}, {"store_name": "GS25"}],
                     "online_shopping_options": [{"store_name": "쿠팡", "url": "https://example.com"}]},
                    {"name": "대파", "nearby_mart_options": [], "online_shopping_options": "x"},
                    {"name": "무"},
                ],
                "estimated_missing_cost_nearby_krw": 1980,
                "estimated_missing_cost_online_krw": null,
            }],
            "route": {"tier": "standard", "price_lookup": "done"},
        });
        let s = scrub_result_json(&raw.to_string()).unwrap();
        assert_eq!((s.price_options, s.cost_fields), (4, 1));
        assert!(s.price_lookup_removed && s.price_changed() && !s.region_changed);
        let new: Json = serde_json::from_str(s.new.as_deref().unwrap()).unwrap();
        assert_eq!(
            new,
            json!({
                "resolved_region": "대한민국",
                "menus": [{
                    "title": "김치찌개",
                    "missing_ingredients": [
                        {"name": "두부", "nearby_mart_options": [], "online_shopping_options": []},
                        {"name": "대파", "nearby_mart_options": [], "online_shopping_options": []},
                        {"name": "무"},
                    ],
                    "estimated_missing_cost_nearby_krw": null,
                    "estimated_missing_cost_online_krw": null,
                }],
                "route": {"tier": "standard"},
            })
        );
        // 두 번째는 바꿀 것이 없다
        assert_eq!(
            scrub_result_json(s.new.as_deref().unwrap()).unwrap().new,
            None
        );
    }

    #[test]
    fn activity_detail_region_becomes_neutral() {
        let raw = r#"{"model_name": "stub", "menu_titles": ["김치찌개"], "resolved_region": "고양시 탄현동", "fridge_only": false}"#;
        let s = scrub_activity_json(raw).unwrap();
        assert_eq!(
            s.new.as_deref(),
            Some(
                r#"{"model_name": "stub", "menu_titles": ["김치찌개"], "resolved_region": "대한민국", "fridge_only": false}"#
            )
        );
        assert_eq!(s.notes, vec!["지역 이름 (7자)"]);
        // 지역 칸이 없는 기록은 그대로
        assert_eq!(
            scrub_activity_json(r#"{"source": "menu_recommendation"}"#)
                .unwrap()
                .new,
            None
        );
    }

    #[test]
    fn request_context_coordinates_and_region_become_null() {
        let raw = r#"{"servings": 2, "latitude": 37.691234, "longitude": 126.765432, "region_override": "탄현동"}"#;
        let s = scrub_request_context_json(raw).unwrap();
        assert_eq!(
            s.new.as_deref(),
            Some(
                r#"{"servings": 2, "latitude": null, "longitude": null, "region_override": null}"#
            )
        );
        assert_eq!(s.notes, vec!["직접 적은 지역 (3자)", "좌표 2칸"]);
        assert!(s.region_changed);
        assert_eq!(s.coordinate_fields, 2);
        let clean = r#"{"servings": 2, "latitude": null, "longitude": null}"#;
        assert_eq!(scrub_request_context_json(clean).unwrap().new, None);
        assert_eq!(scrub_request_context_json("[1, 2]").unwrap().new, None);
    }

    // Phase 265: 옛 검색 한도 안내 문구(가격 링크 언급) → 지금 문구
    #[test]
    fn old_search_notice_becomes_the_current_wording() {
        let old = OLD_SEARCH_EXHAUSTED_NOTICES[0];
        assert!(old.contains(OLD_NOTICE_MARKER));
        assert!(!SEARCH_EXHAUSTED_NOTICE.contains(OLD_NOTICE_MARKER));
        assert_eq!(
            old.replace("레시피·가격 링크", "레시피 링크"),
            SEARCH_EXHAUSTED_NOTICE
        );
        for (stored, expected) in [
            (old.to_string(), SEARCH_EXHAUSTED_NOTICE.to_string()),
            // 다른 안내와 이어 붙은 글: 그 부분만
            (
                format!("고른 재료로는 부족했어요. {old}"),
                format!("고른 재료로는 부족했어요. {SEARCH_EXHAUSTED_NOTICE}"),
            ),
        ] {
            let v = json!({"resolved_region": "대한민국", "fallback_notice": stored, "menus": []});
            for raw in [v.to_string(), python_json_dumps(&v)] {
                let s = scrub_result_json(&raw).unwrap();
                assert!(s.notice_changed && !s.region_changed && !s.price_changed());
                assert_eq!(s.notes, vec!["옛 검색 한도 안내 문구"]);
                let new: Json = serde_json::from_str(s.new.as_deref().unwrap()).unwrap();
                assert_eq!(new["fallback_notice"], expected.as_str());
                // 두 번째는 바꿀 것이 없다
                let again = scrub_result_json(s.new.as_deref().unwrap()).unwrap();
                assert_eq!((again.new, again.notice_changed), (None, false));
            }
        }
        // 같은 글이 아니면(모델이 쓴 비슷한 글, 다른 칸) 건드리지 않는다
        for v in [
            json!({"fallback_notice": "레시피·가격 링크는 참고만 하세요.", "menus": []}),
            json!({"fallback_notice": null, "menus": [{"summary": old}]}),
            json!({"fallback_notice": SEARCH_EXHAUSTED_NOTICE, "menus": []}),
        ] {
            let s = scrub_result_json(&v.to_string()).unwrap();
            assert_eq!((s.new, s.notice_changed), (None, false), "{v}");
        }
    }
}
