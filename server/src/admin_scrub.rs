//! Phase 258: 운영 명령 — `fridge-server scrub-location-data [--apply]`.
//!
//! Phase 257 전에는 AI 추천의 지역 이름표에 요청한 사람의 좌표가 붙어 저장됐다
//! (`경기도 고양시 탄현동 (GPS 37.6912, 126.7654)` 또는 `GPS (37.6912, 126.7654)`). API 는 읽을 때 좌표를 빼지만
//! DB 에는 남아 있으므로, 이 명령으로 한 번 지운다. 자동으로는 실행하지 않는다.
//!
//! 고치는 곳:
//! - `menu_recommendations.result_json`: `resolved_region`(API 와 같은 [`privacy_safe_region`]) + 그 밖의 문자열
//!   값에 든 이름표(샘플 결과의 매장 이름 `이마트 (… (GPS …))`)
//! - `activity_logs.detail_json`(추천 기록 `MENU_RECOMMENDATION` 만): 같은 방식
//! - `menu_recommendations.request_context_json`: `latitude`·`longitude` 값을 `null` 로
//!
//! 지키는 것:
//! - `--apply` 없이는 세기만 하고 아무것도 쓰지 않는다. 두 번 실행해도 두 번째는 바꿀 것이 없다.
//! - 기본 키 순서로 [`BATCH_ROWS`] 행씩 읽고, 묶음마다 짧은 트랜잭션 하나로 쓴다(문장 제한 시간 안).
//! - 가구 잠금을 잡지 않는다. 대신 `WHERE id = … AND <칸> = <읽은 값>` 으로 써서, 읽은 뒤 다른 곳에서 바뀐 행은
//!   덮어쓰지 않고 건너뛴다. 진행 중(`RUNNING`) 추천은 통째로 건너뛴다.
//! - JSON 으로 읽히지 않는 행은 건드리지 않고 센다. 다시 쓸 때는 원래 저장 형식(간격 없는 형식 또는
//!   `python_json_dumps`)을 그대로 쓴다.
//! - 출력·예시에 좌표 숫자를 그대로 싣지 않는다(`#` 로 가린다).

use std::sync::LazyLock;

use regex::Regex;
use serde_json::Value as Json;

use crate::ai::agent::privacy_safe_region;
use crate::db::Db;
use crate::error::AppResult;
use crate::params;
use crate::services::activity::python_json_dumps;

/// 한 번에 읽고 쓰는 행 수(트랜잭션 하나).
pub const BATCH_ROWS: i64 = 200;
/// 종류마다 보여 주는 예시 수.
pub const MAX_EXAMPLES: usize = 3;
const EXAMPLE_MAX_CHARS: usize = 100;

/// 좌표 한 쌍 — Phase 259 이전 `resolve_region_label` 이 붙이던 `{lat:.4}, {lng:.4}` (소수 넷째 자리, 음수 가능, 쉼표 뒤 한 칸).
const COORD_PAIR: &str = r"-?\d{1,3}\.\d{4}, -?\d{1,3}\.\d{4}";

/// `{지역} (GPS 37.6912, 126.7654)` 의 뒷부분(앞 공백 포함) → 지운다.
static LABEL_WITH_REGION_RE: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(&format!(r"\s*\(GPS {COORD_PAIR}\)")).unwrap());
/// `GPS (37.6912, 126.7654)` (가구 지역 없음) → `대한민국` ([`privacy_safe_region`] 과 같은 결과).
static LABEL_ONLY_RE: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(&format!(r"GPS \({COORD_PAIR}\)")).unwrap());
/// 예시에서 숫자를 가릴 범위([`privacy_safe_region`] 이 지우는 범위와 같다).
static MASK_RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)\(?GPS[^)]*\)?").unwrap());
/// 정리 뒤에도 남은 좌표 꼴(두 이름표 형식과 달라 고치지 않은 것) — 세기만 한다.
static LEFTOVER_RE: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"(?i)GPS[\s:(]*-?\d{1,3}\.\d").unwrap());

/// 고치는 칸.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Target {
    ResultJson,
    RequestContext,
    ActivityDetail,
}

impl Target {
    pub fn table(self) -> &'static str {
        match self {
            Target::ResultJson | Target::RequestContext => "menu_recommendations",
            Target::ActivityDetail => "activity_logs",
        }
    }

    pub fn column(self) -> &'static str {
        match self {
            Target::ResultJson => "result_json",
            Target::RequestContext => "request_context_json",
            Target::ActivityDetail => "detail_json",
        }
    }
}

/// 한 행의 한 칸을 `old` → `new` 로 바꾸려는 계획.
#[derive(Debug, Clone, PartialEq)]
pub struct PlannedChange {
    pub target: Target,
    pub id: i64,
    pub old: String,
    pub new: String,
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
    pub scanned_recommendations: u64,
    pub scanned_activity_logs: u64,
    /// 진행 중(`RUNNING`)이라 건너뛴 추천
    pub skipped_running: u64,
    pub result_json: ColumnReport,
    /// `result_json` 에서 지역 이름(`resolved_region`)을 바꿀 행
    pub result_region_rows: u64,
    /// `result_json` 에서 바꿀 그 밖의 문자열 값(매장 이름 등) 수
    pub result_other_strings: u64,
    pub request_context_json: ColumnReport,
    pub activity_detail_json: ColumnReport,
    /// (종류, 좌표 숫자를 가린 글)
    pub examples: Vec<(&'static str, String)>,
}

impl ScrubReport {
    fn column_mut(&mut self, target: Target) -> &mut ColumnReport {
        match target {
            Target::ResultJson => &mut self.result_json,
            Target::RequestContext => &mut self.request_context_json,
            Target::ActivityDetail => &mut self.activity_detail_json,
        }
    }

    fn add_example(&mut self, kind: &'static str, text: String) {
        if self.examples.iter().filter(|(k, _)| *k == kind).count() < MAX_EXAMPLES {
            self.examples.push((kind, text));
        }
    }

    /// 바꿀 것이 있는 행(칸) 수의 합.
    pub fn total_to_change(&self) -> u64 {
        self.result_json.to_change
            + self.request_context_json.to_change
            + self.activity_detail_json.to_change
    }

    /// 실제로 바꾼 행(칸) 수의 합.
    pub fn total_changed(&self) -> u64 {
        self.result_json.changed
            + self.request_context_json.changed
            + self.activity_detail_json.changed
    }

    /// 사람이 읽는 출력(좌표 숫자는 싣지 않는다).
    pub fn lines(&self) -> Vec<String> {
        let mut out = vec![
            if self.applied {
                "위치 정보 정리: 실행했습니다.".to_string()
            } else {
                "위치 정보 정리: 미리보기(아무것도 바꾸지 않았습니다).".to_string()
            },
            format!(
                "살펴본 행: menu_recommendations {}건, activity_logs(추천 기록) {}건",
                self.scanned_recommendations, self.scanned_activity_logs
            ),
        ];
        let columns = [
            (Target::ResultJson, &self.result_json),
            (Target::RequestContext, &self.request_context_json),
            (Target::ActivityDetail, &self.activity_detail_json),
        ];
        for (target, c) in columns {
            let mut line = format!(
                "- {}.{}: {} {}행",
                target.table(),
                target.column(),
                if self.applied { "바꾼" } else { "바꿀" },
                if self.applied { c.changed } else { c.to_change },
            );
            if target == Target::ResultJson {
                line.push_str(&format!(
                    " (지역 이름 {}행, 그 밖의 문자열 {}개)",
                    self.result_region_rows, self.result_other_strings
                ));
            }
            line.push_str(&format!(", 읽을 수 없는 JSON {}행", c.unparsable));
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
        }
        out.push(format!(
            "- 진행 중(RUNNING)이라 건너뛴 추천: {}건",
            self.skipped_running
        ));
        if !self.examples.is_empty() {
            out.push("예시(좌표 숫자는 # 로 가림):".into());
            for (kind, text) in &self.examples {
                out.push(format!("  [{kind}] {text}"));
            }
        }
        if !self.applied {
            if self.total_to_change() == 0 {
                out.push("바꿀 것이 없습니다.".into());
            } else {
                out.push(
                    "실제로 바꾸려면 먼저 DB 를 백업하세요: BACKUP_TAG=_prescrub bash scripts/backup_db.sh"
                        .into(),
                );
                out.push("그다음 같은 명령 끝에 --apply 를 붙여 실행하세요.".into());
            }
        }
        out
    }
}

/// 예시용: 좌표가 든 부분의 숫자를 `#` 로 가리고 길이를 줄인다.
pub fn mask_coordinates(text: &str) -> String {
    let masked = MASK_RE.replace_all(text, |c: &regex::Captures| {
        c[0].chars()
            .map(|ch| if ch.is_ascii_digit() { '#' } else { ch })
            .collect::<String>()
    });
    crate::ai::schema::truncate_chars(&masked, EXAMPLE_MAX_CHARS)
}

/// 문자열 값 하나에서 두 이름표 형식의 좌표를 뺀다. 바뀌지 않으면 `None`.
pub fn scrub_label_text(text: &str) -> Option<String> {
    if !text.contains("GPS") {
        return None;
    }
    let step = LABEL_WITH_REGION_RE.replace_all(text, "");
    let cleaned = LABEL_ONLY_RE.replace_all(&step, "대한민국");
    (cleaned != text).then(|| cleaned.into_owned())
}

/// JSON 하나를 정리한 결과.
#[derive(Debug, Clone, Default, PartialEq)]
pub struct Scrubbed {
    /// 바뀐 JSON 글(바뀌지 않았으면 `None`)
    pub new: Option<String>,
    /// `resolved_region` 을 바꿨는지
    pub region_changed: bool,
    /// 바꾼 그 밖의 문자열 값 수
    pub other_strings: u64,
    /// 저장 형식을 그대로 되살리지 못했는지
    pub reformatted: bool,
    /// 고치지 않은 좌표 꼴이 남았는지
    pub leftover: bool,
    /// 바꾸기 전 글(가리지 않은 것 — 밖으로 낼 때는 [`mask_coordinates`])
    region_before: Option<String>,
    strings_before: Vec<String>,
}

fn walk_strings(v: &mut Json, out: &mut Scrubbed) {
    match v {
        Json::String(s) => {
            if let Some(new) = scrub_label_text(s) {
                out.strings_before.push(std::mem::replace(s, new));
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

/// 결과·활동 기록 JSON: 맨 위 `resolved_region` 은 [`privacy_safe_region`], 나머지 문자열 값은
/// [`scrub_label_text`]. JSON 으로 읽히지 않으면 `None`.
pub fn scrub_labels_json(raw: &str) -> Option<Scrubbed> {
    let original: Json = serde_json::from_str(raw).ok()?;
    let mut v = original.clone();
    let mut out = Scrubbed::default();
    if let Some(Json::String(region)) = v.get_mut("resolved_region")
        && region.to_lowercase().contains("gps")
    {
        let cleaned = privacy_safe_region(region);
        if cleaned != *region {
            out.region_before = Some(std::mem::replace(region, cleaned));
            out.region_changed = true;
        }
    }
    walk_strings(&mut v, &mut out);
    if v != original {
        let (text, reformatted) = serialize_like(raw, &original, &v);
        // 다시 읽어 같은 값인지 확인한다(아니면 건드리지 않는다)
        if serde_json::from_str::<Json>(&text).ok().as_ref() != Some(&v) {
            return None;
        }
        out.new = Some(text);
        out.reformatted = reformatted;
    }
    Some(out)
}

/// 요청 조건 JSON: 맨 위 `latitude`·`longitude` 값을 `null` 로. JSON 으로 읽히지 않으면 `None`.
pub fn scrub_request_context_json(raw: &str) -> Option<Scrubbed> {
    let original: Json = serde_json::from_str(raw).ok()?;
    let mut v = original.clone();
    let mut out = Scrubbed::default();
    let mut before = Vec::new();
    for key in ["latitude", "longitude"] {
        if let Some(slot) = v.get_mut(key)
            && !slot.is_null()
        {
            before.push(format!("\"{key}\": {}", std::mem::take(slot)));
        }
    }
    if !before.is_empty() {
        let (text, reformatted) = serialize_like(raw, &original, &v);
        if serde_json::from_str::<Json>(&text).ok().as_ref() != Some(&v) {
            return None;
        }
        out.new = Some(text);
        out.reformatted = reformatted;
        // 이 칸은 값 전체가 좌표이므로 숫자를 모두 가린다
        out.strings_before.push(
            before
                .join(", ")
                .chars()
                .map(|ch| if ch.is_ascii_digit() { '#' } else { ch })
                .collect(),
        );
    }
    Some(out)
}

/// 한 칸을 살펴 집계하고, 바꿀 것이 있으면 계획에 넣는다.
fn plan_column(
    target: Target,
    id: i64,
    raw: &str,
    report: &mut ScrubReport,
    changes: &mut Vec<PlannedChange>,
) {
    let scrubbed = match target {
        Target::RequestContext => scrub_request_context_json(raw),
        Target::ResultJson | Target::ActivityDetail => scrub_labels_json(raw),
    };
    let Some(s) = scrubbed else {
        report.column_mut(target).unparsable += 1;
        return;
    };
    if s.leftover {
        report.column_mut(target).leftover += 1;
    }
    let Some(new) = s.new else {
        return;
    };
    let column = report.column_mut(target);
    column.to_change += 1;
    column.reformatted += u64::from(s.reformatted);
    let (region_kind, string_kind) = match target {
        Target::ResultJson => {
            report.result_region_rows += u64::from(s.region_changed);
            report.result_other_strings += s.other_strings;
            (
                "result_json.resolved_region",
                "result_json 안의 문자열(매장 이름 등)",
            )
        }
        Target::ActivityDetail => ("activity_logs.detail_json", "activity_logs.detail_json"),
        Target::RequestContext => ("", "request_context_json"),
    };
    if let Some(before) = &s.region_before {
        report.add_example(
            region_kind,
            format!("id {id}: {}", mask_coordinates(before)),
        );
    }
    for before in &s.strings_before {
        let text = match target {
            // 이미 모두 가린 글
            Target::RequestContext => before.clone(),
            _ => mask_coordinates(before),
        };
        report.add_example(string_kind, format!("id {id}: {text}"));
    }
    changes.push(PlannedChange {
        target,
        id,
        old: raw.to_string(),
        new,
    });
}

/// 한 묶음을 읽어 계획을 세운다(쓰지 않는다).
#[derive(Debug, Clone, Default, PartialEq)]
pub struct BatchPlan {
    /// 이번에 읽은 마지막 id (`None` 이면 더 읽을 행이 없다)
    pub last_id: Option<i64>,
    pub changes: Vec<PlannedChange>,
}

/// `menu_recommendations` 에서 `id > after_id` 인 행을 `limit` 개 읽어 계획을 세운다.
pub async fn plan_recommendations(
    db: &Db,
    after_id: i64,
    limit: i64,
    report: &mut ScrubReport,
) -> AppResult<BatchPlan> {
    let mut tx = db.begin().await?;
    let rows = tx
        .fetch_all(
            "SELECT id, status, result_json, request_context_json FROM menu_recommendations \
             WHERE id > $1 ORDER BY id LIMIT $2",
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

/// `activity_logs` 의 추천 기록에서 `id > after_id` 인 행을 `limit` 개 읽어 계획을 세운다.
pub async fn plan_activity_logs(
    db: &Db,
    after_id: i64,
    limit: i64,
    report: &mut ScrubReport,
) -> AppResult<BatchPlan> {
    let mut tx = db.begin().await?;
    let rows = tx
        .fetch_all(
            "SELECT id, detail_json FROM activity_logs WHERE id > $1 \
             AND entity_type = 'MENU_RECOMMENDATION' AND detail_json IS NOT NULL ORDER BY id LIMIT $2",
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
        };
        let n = tx
            .execute(sql, params![&change.new, change.id, &change.old])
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
    fn masks_every_coordinate_digit() {
        assert_eq!(
            mask_coordinates("1동 (GPS 37.6912, 126.7654)"),
            "1동 (GPS ##.####, ###.####)"
        );
        assert_eq!(
            mask_coordinates("GPS (37.6912, -126.7654)"),
            "GPS (##.####, -###.####)"
        );
    }

    #[test]
    fn keeps_the_stored_format() {
        let v = json!({"resolved_region": "탄현동 (GPS 37.6912, 126.7654)", "menus": [], "n": 1.5});
        for (raw, expected) in [
            (
                v.to_string(),
                r#"{"resolved_region":"탄현동","menus":[],"n":1.5}"#,
            ),
            (
                python_json_dumps(&v),
                r#"{"resolved_region": "탄현동", "menus": [], "n": 1.5}"#,
            ),
        ] {
            let s = scrub_labels_json(&raw).unwrap();
            assert_eq!(s.new.as_deref(), Some(expected));
            assert!(s.region_changed && !s.reformatted && !s.leftover);
            // 두 번째는 바꿀 것이 없다
            assert_eq!(scrub_labels_json(expected).unwrap().new, None);
        }
        assert_eq!(scrub_labels_json("{not json"), None);
        // 한도로 잘린 이름표(닫는 괄호 없음)도 지역 이름에서는 뺀다
        let cut = json!({"resolved_region": "탄현동 (GPS 37.6912, 126.76"}).to_string();
        assert_eq!(
            scrub_labels_json(&cut).unwrap().new.as_deref(),
            Some(r#"{"resolved_region":"탄현동"}"#)
        );
    }

    #[test]
    fn request_context_coordinates_become_null() {
        let raw = r#"{"servings": 2, "latitude": 37.691234, "longitude": 126.765432, "region_override": null}"#;
        let s = scrub_request_context_json(raw).unwrap();
        assert_eq!(
            s.new.as_deref(),
            Some(
                r#"{"servings": 2, "latitude": null, "longitude": null, "region_override": null}"#
            )
        );
        assert_eq!(
            s.strings_before,
            vec![r#""latitude": ##.######, "longitude": ###.######"#]
        );
        let clean = r#"{"servings": 2, "latitude": null, "longitude": null}"#;
        assert_eq!(scrub_request_context_json(clean).unwrap().new, None);
        assert_eq!(scrub_request_context_json("[1, 2]").unwrap().new, None);
    }
}
