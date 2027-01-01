//! Phase 145: AI 추천 알고리즘 2 — 최근 메뉴 반복 회피, 서버가 만든 추천 이유(`reason_line`),
//! 가구 못 먹는 재료 강제 제외.
//!
//! 검증(`verify_and_match_output`)을 마친 결과에 아래 순서로 적용한다([`apply_menu_history`]).
//!
//! 1. 못 먹는 재료(가구 저장 + 요청 `exclude_ingredients`)가 보유·부족 재료·양념 중 하나라도 맞는 메뉴를 뺀다.
//!    맞추기는 Phase 142 재료 매칭([`ingredient_match::match_score`]: 같음·동의어·상위→하위·끝/앞 일치,
//!    금지 쌍은 다른 재료)에 Phase 146 포함 확인([`ingredient_match::avoid_hit`]: 2글자 이상 못 먹는 재료를
//!    이름이 품으면 — `땅콩` ↔ `땅콩버터`)을 더한다. 냉장고 품목에 맞춘 재료는 품목 이름도 함께 본다.
//! 2. 최근 7일 추천 메뉴와 이름이 같거나 한쪽이 다른 쪽을 품는(짧은 쪽 2글자 이상) 메뉴는 뒤로,
//!    3일 안에 `요리했어요` 기록한 메뉴는 그보다 더 뒤로 보낸다(안정 정렬 — 같은 등급 안에서는 Phase 142
//!    순서 유지, 모두 같은 등급이면 그대로).
//! 3. 메뉴마다 이유 한 줄: 임박 재료 활용 → 고른 재료 사용 → 냉장고 재료만 → 짧은 조리 시간 중 앞선 것 1~2개.
//!
//! Phase 150 (AI 추천 알고리즘 3, Python 워커 LangGraph `policy_filter`·`rerank`·`explain` 과 같은 규칙,
//! [`apply_menu_algorithm`]):
//! - 조리 시간 지키기: 요청 `max_cook_minutes` = M, 메뉴 `cook_minutes` = C 가 C > M × 1.2 그리고 C > M + 10
//!   이면 뺀다(조리 시간 없으면 유지, 안내 `조리 시간이 긴 메뉴 N개를 뺐어요`). 모두 빠지면 기존 메뉴 0개 처리.
//! - 메뉴 종류(`dish_type`, 공유 표 [`ingredient_match::classify_dish_type`])를 붙이고, 반복 회피 정렬 뒤
//!   최근 60일 자주 해 먹는 종류(`cooked_dish_types`)를 마지막 동점 처리로, 위 두 메뉴가 같은 종류면 같은
//!   반복 등급·같은 고른 재료 수의 다른 종류 메뉴 하나를 둘째로 올린다.
//! - 양 부족(`insufficient`) 보유 재료가 있으면 이유 줄 끝에 `양 부족 가능`(40자 안일 때만).
//!
//! Phase 164 (메뉴 평가 반영, 워커 LangGraph `build_context`·`rerank` 와 같은 규칙):
//! - 최근 60일 `별로예요` 메뉴(최대 50개)와 이름이 겹치면 반복 등급 3(3일 안에 요리한 메뉴보다 뒤),
//!   프롬프트에 `싫어한 메뉴(피하기)` 규칙.
//! - 최근 180일 `좋아요` 메뉴 종류는 자주 해 먹는 종류 동점 처리 횟수에 평가 하나당
//!   [`LIKED_DISH_TYPE_WEIGHT`]만큼 더한다.
//!
//! Phase 249 (실제로 없는 요리 막기, 워커 LangGraph `build_context`·`policy_filter`·`rerank` 와 같은 규칙):
//! - 그대로 먹는 재료(과일·간식·음료, [`ingredient_match::is_eat_as_is`])는 임박 재료 점수·이유 줄에 넣지 않는다.
//! - 조리 시간 제외 다음에 실제로 없는 요리 이름을 거른다([`filter_unreal_menus`]): 그대로 먹는 재료에 조리법을
//!   붙인 제목(`샤인머스켓 … 무침`)과 재료 3개 이상을 늘어놓은 제목. 걸린 메뉴는 빼되, 남은 메뉴가 2개보다
//!   적으면 재료 나열 제목을 2개까지 다시 넣고, 모두 걸렸으면 재료 나열 제목을 3개까지(없으면 첫 메뉴 하나)
//!   둔다(이 단계로 메뉴 0개가 되지 않는다). 제목은 바꾸지 않고 안내 문구도 없다. 수는 실행 요약
//!   `unreal_dish {dropped, kept}` 에 남는다.
//!
//! Phase 251 (지어낸 메뉴만 남지 않게, 워커 `rerank` 노드와 같은 규칙):
//! - 걸리지 않은 메뉴가 하나도 없으면(모두 걸림), 걸린 메뉴를 두는 대신 실제 요리 목록의 후보(주재료가 모두
//!   냉장고에 있는 것)로 메뉴를 2개까지 만든다([`catalog_fallback`], LLM 호출 없음). 안내 문구
//!   ([`crate::ai::dish_catalog::CATALOG_FALLBACK_NOTICE`])가 나가고 실행 요약에 `unreal_dish.catalog_fallback`
//!   (만든 수)이 남는다. 만들 수 있는 후보가 없으면 Phase 249 그대로다.
//!
//! Phase 252 (메뉴가 하나도 없을 때도, 워커 `rerank` 노드와 같은 규칙):
//! - 못 먹는 재료·조리 시간·검증으로 메뉴가 모두 빠졌거나 모델이 메뉴를 하나도 내지 않아 최종 메뉴가 0개가
//!   될 때도 같은 방법([`catalog_fallback`])으로 실제 요리 목록의 후보에서 메뉴를 만든다(같은 안내 문구).
//!   만들 수 있는 후보가 없으면 기존 `NO_MENU_FOUND`·`NO_FRIDGE_ONLY_MENU_FOUND` 오류 그대로다.
//!   사유는 실행 요약 `catalog_fallback {menus, reason}` 에 남는다([`catalog_fallback_reason`]:
//!   `all_unreal` = 모두 지어낸 이름, `no_menu` = 메뉴 0개).

use std::collections::BTreeMap;
use std::sync::LazyLock;

use regex::Regex;
use serde_json::Value;

use crate::ai::agent::InventoryRow;
use crate::ai::ingredient_match;
use crate::ai::schema::{AgentOutput, REASON_LINE_MAX_CHARS, RecommendedMenu, truncate_chars};
use crate::services::activity::python_json_dumps;

/// 반복 회피에 쓰는 최근 추천 기간(일).
pub const RECENT_MENU_DAYS: i64 = 7;
/// 프롬프트·반복 회피에 쓰는 최근 메뉴 이름 수 상한.
pub const RECENT_MENU_MAX_TITLES: usize = 15;
/// `요리했어요` 기록을 더 강하게 뒤로 보내는 기간(일).
pub const COOKED_STRONG_DAYS: i64 = 3;
/// 가구 못 먹는 재료 수 상한.
pub const MAX_AVOID_INGREDIENTS: usize = 20;
/// 못 먹는 재료 이름 길이 상한.
pub const AVOID_INGREDIENT_MAX_CHARS: usize = 50;
/// 이 시간(분) 이하면 이유 줄에 `N분 요리`.
pub const SHORT_COOK_MINUTES: i64 = 15;
/// Phase 150: 자주 해 먹는 종류를 셀 때 보는 `요리했어요` 기록 기간(일).
pub const COOKED_DISH_TYPE_DAYS: i64 = 60;
/// Phase 150: 자주 해 먹는 종류를 셀 때 읽는 기록 수 상한.
pub const COOKED_DISH_TYPE_MAX_ROWS: i64 = 200;
/// Phase 164: `별로예요` 메뉴를 피하는 기간(일).
pub const DISLIKED_MENU_DAYS: i64 = 60;
/// Phase 164: 읽는 `별로예요` 메뉴 이름 수 상한.
pub const DISLIKED_MENU_MAX_TITLES: usize = 50;
/// Phase 164: `좋아요` 메뉴 종류를 셀 때 보는 기간(일).
pub const LIKED_DISH_TYPE_DAYS: i64 = 180;
/// Phase 164: `좋아요` 메뉴 종류를 셀 때 읽는 평가 수 상한.
pub const LIKED_DISH_TYPE_MAX_ROWS: i64 = 200;
/// Phase 164: `좋아요` 하나가 자주 해 먹는 종류 동점 처리 횟수에 더하는 값.
pub const LIKED_DISH_TYPE_WEIGHT: i64 = 2;
/// Phase 150: 조리 시간 초과 기준 C > M × 12/10 (그리고 C > M + 10).
const COOK_TIME_RATIO_TENTHS: i64 = 12;
const COOK_TIME_MARGIN_MINUTES: i64 = 10;
/// Phase 150: 양 부족 이유 조각 (가장 낮은 순위).
pub const INSUFFICIENT_REASON: &str = "양 부족 가능";
/// 프롬프트에 넣는 메뉴 이름 길이 상한.
const PROMPT_TITLE_MAX_CHARS: usize = 40;

/// 추천 때 쓰는 가구 기록.
#[derive(Debug, Clone, Default, PartialEq)]
pub struct MenuHistory {
    /// 최근 7일 성공 추천의 메뉴 이름 (최근 것부터, 정규화 이름 기준 중복 없음, 최대 15개)
    pub recent_titles: Vec<String>,
    /// 최근 3일 `요리했어요` 기록 메뉴 이름 (최근 것부터)
    pub cooked_titles: Vec<String>,
    /// 가구에 저장한 못 먹는 재료
    pub avoid_ingredients: Vec<String>,
    /// Phase 150: 최근 60일 `요리했어요` 기록(최대 200개)의 메뉴 종류별 횟수 (`기타` 제외)
    pub cooked_dish_types: BTreeMap<String, i64>,
    /// Phase 164: 최근 60일 `별로예요` 메뉴 이름 (최근 것부터, 최대 50개)
    pub disliked_titles: Vec<String>,
    /// Phase 164: 최근 180일 `좋아요` 메뉴의 종류별 평가 수 (`기타` 제외)
    pub liked_dish_types: BTreeMap<String, i64>,
}

impl MenuHistory {
    /// Phase 164: 동점 처리에 쓰는 종류 점수 = 요리 횟수 + 좋아요 수 × [`LIKED_DISH_TYPE_WEIGHT`].
    pub fn dish_type_score(&self, dish_type: &str) -> i64 {
        let cooked = self
            .cooked_dish_types
            .get(dish_type)
            .copied()
            .unwrap_or(0)
            .max(0);
        let liked = self
            .liked_dish_types
            .get(dish_type)
            .copied()
            .unwrap_or(0)
            .max(0);
        cooked.saturating_add(liked.saturating_mul(LIKED_DISH_TYPE_WEIGHT))
    }
}

/// Phase 150: 메뉴 이름들을 종류별로 센다 (`기타` 는 세지 않음).
pub fn count_dish_types<'a, I>(titles: I) -> BTreeMap<String, i64>
where
    I: IntoIterator<Item = &'a str>,
{
    let other = ingredient_match::rules().dish_type_other.as_str();
    let mut counts: BTreeMap<String, i64> = BTreeMap::new();
    for t in titles {
        let kind = ingredient_match::classify_dish_type(t);
        if kind != other {
            *counts.entry(kind.to_string()).or_insert(0) += 1;
        }
    }
    counts
}

static BRACKET_RE: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"\([^)]*\)|\[[^\]]*\]|\{[^}]*\}").unwrap());

/// 메뉴 이름 비교 키: 소문자, 괄호 내용 제거, 글자·숫자만 남김 (`돼지고기 김치찌개(2인분)` → `돼지고기김치찌개`).
pub fn normalize_title(title: &str) -> String {
    let lower = title.to_lowercase();
    BRACKET_RE
        .replace_all(&lower, " ")
        .chars()
        .filter(|c| c.is_alphanumeric())
        .collect()
}

/// 정규화한 두 이름이 같거나, 한쪽(2글자 이상)이 다른 쪽에 들어 있으면 같은 메뉴로 본다.
pub fn titles_overlap(a: &str, b: &str) -> bool {
    if a.is_empty() || b.is_empty() {
        return false;
    }
    if a == b {
        return true;
    }
    let (short, long) = if a.chars().count() <= b.chars().count() {
        (a, b)
    } else {
        (b, a)
    };
    short.chars().count() >= 2 && long.contains(short)
}

/// 정규화 이름 기준으로 중복을 빼며 순서대로 최대 `max` 개.
pub fn dedupe_titles<'a, I>(titles: I, max: usize) -> Vec<String>
where
    I: IntoIterator<Item = &'a str>,
{
    let mut keys: Vec<String> = Vec::new();
    let mut out: Vec<String> = Vec::new();
    for t in titles {
        let t = t.trim();
        let key = normalize_title(t);
        if key.is_empty() || keys.contains(&key) {
            continue;
        }
        keys.push(key);
        out.push(t.to_string());
        if out.len() >= max {
            break;
        }
    }
    out
}

/// 반복 등급: 0 = 새 메뉴, 1 = 최근 추천과 겹침, 2 = 3일 안에 요리함, 3 = 최근 60일 `별로예요`(Phase 164).
pub fn repeat_rank(title: &str, history: &MenuHistory) -> u8 {
    let key = normalize_title(title);
    let hit = |list: &[String]| {
        list.iter()
            .any(|t| titles_overlap(&key, &normalize_title(t)))
    };
    if hit(&history.disliked_titles) {
        3
    } else if hit(&history.cooked_titles) {
        2
    } else if hit(&history.recent_titles) {
        1
    } else {
        0
    }
}

/// 반복 메뉴를 뒤로 (안정 정렬). 모두 같은 등급이면 순서가 바뀌지 않는다.
pub fn reorder_for_repeats(
    menus: Vec<RecommendedMenu>,
    history: &MenuHistory,
) -> Vec<RecommendedMenu> {
    if history.recent_titles.is_empty()
        && history.cooked_titles.is_empty()
        && history.disliked_titles.is_empty()
    {
        return menus;
    }
    let mut ranked: Vec<(u8, RecommendedMenu)> = menus
        .into_iter()
        .map(|m| (repeat_rank(&m.title, history), m))
        .collect();
    ranked.sort_by_key(|(rank, _)| *rank);
    ranked.into_iter().map(|(_, m)| m).collect()
}

/// 가구 저장 재료를 앞에, 요청 재료를 뒤에 두고 대소문자·정규화 기준 중복과 빈 값을 뺀다.
pub fn merge_avoid_ingredients(saved: &[String], requested: &[String]) -> Vec<String> {
    let mut keys: Vec<String> = Vec::new();
    let mut out: Vec<String> = Vec::new();
    for raw in saved.iter().chain(requested.iter()) {
        let name = crate::text::normalize_text(raw);
        let key = crate::text::fold_key(&name);
        if key.is_empty() || keys.contains(&key) {
            continue;
        }
        keys.push(key);
        out.push(name);
    }
    out
}

/// 메뉴에 들어간 못 먹는 재료(첫 번째로 맞은 제외 이름). 보유 재료(맞춘 냉장고 품목 이름 포함)·부족 재료·양념을 본다.
pub fn excluded_hit<'a>(
    menu: &RecommendedMenu,
    inventory: &[InventoryRow],
    excluded: &'a [String],
) -> Option<&'a str> {
    if excluded.is_empty() {
        return None;
    }
    let mut names: Vec<&str> = Vec::new();
    for a in &menu.available_ingredients {
        names.push(a.name.as_str());
        if let Some(row) = a
            .matched_item_id
            .and_then(|id| inventory.iter().find(|r| r.id == id))
        {
            names.push(row.name.as_str());
        }
    }
    names.extend(menu.missing_ingredients.iter().map(|m| m.name.as_str()));
    names.extend(menu.pantry_seasonings.iter().map(String::as_str));
    // Phase 192: 메뉴 이름도 본다(재료 목록에 빠져 있어도 `새우볶음밥`은 뺀다)
    excluded
        .iter()
        .find(|ex| {
            names.iter().any(|n| ingredient_match::avoid_hit(ex, n))
                || ingredient_match::avoid_hit_title(ex, &menu.title)
        })
        .map(String::as_str)
}

/// 뺀 메뉴 안내: `못 먹는 재료(새우, 땅콩)가 들어간 메뉴 2개를 뺐어요` (재료 이름은 3개까지, 각 20자).
pub fn excluded_menus_notice(hit_names: &[String], dropped: usize) -> Option<String> {
    if dropped == 0 {
        return None;
    }
    let mut names: Vec<String> = hit_names
        .iter()
        .take(3)
        .map(|n| truncate_chars(n, 20))
        .collect();
    if hit_names.len() > 3 {
        names.push(format!("외 {}개", hit_names.len() - 3));
    }
    Some(format!(
        "못 먹는 재료({})가 들어간 메뉴 {dropped}개를 뺐어요",
        names.join(", ")
    ))
}

fn d_label(days: i64) -> String {
    match days {
        0 => "D-Day".into(),
        d if d > 0 => format!("D-{d}"),
        d => format!("D+{}", -d),
    }
}

/// `이름1, 이름2 +N` (이름은 `take` 개까지, 각 `name_max` 자).
fn name_list(names: &[String], take: usize, name_max: usize) -> String {
    let shown: Vec<String> = names
        .iter()
        .take(take)
        .map(|n| truncate_chars(n.trim(), name_max))
        .collect();
    let mut s = shown.join(", ");
    if names.len() > take {
        s.push_str(&format!(" +{}", names.len() - take));
    }
    s
}

/// 이유 줄 조각을 앞선 순서대로. 각 조각은 이름 수를 줄여 가며 `REASON_LINE_MAX_CHARS` 안으로 맞춘 후보들.
fn reason_parts(menu: &RecommendedMenu, inventory: &[InventoryRow]) -> Vec<Vec<String>> {
    let mut parts: Vec<Vec<String>> = Vec::new();

    // 1. 임박 재료 활용 (실제로 맞춘 냉장고 품목, 남은 일수 적은 순)
    let mut expiring: Vec<&InventoryRow> = Vec::new();
    for id in menu
        .available_ingredients
        .iter()
        .filter_map(|a| a.matched_item_id)
    {
        // Phase 249: 그대로 먹는 재료(과일·간식·음료)는 임박 재료 활용으로 내세우지 않는다
        if let Some(row) = inventory.iter().find(|r| r.id == id)
            && row.is_expiring()
            && !row.eat_as_is()
            && expiring.iter().all(|e| e.id != row.id)
        {
            expiring.push(row);
        }
    }
    expiring.sort_by_key(|r| r.days_until_expiry.unwrap_or(i64::MAX));
    if !expiring.is_empty() {
        let labeled: Vec<String> = expiring
            .iter()
            .map(|r| {
                format!(
                    "{} {}",
                    truncate_chars(r.name.trim(), 10),
                    d_label(r.days_until_expiry.unwrap_or(0))
                )
            })
            .collect();
        parts.push(
            [2, 1]
                .iter()
                .map(|k| format!("임박 재료 활용 · {}", name_list(&labeled, *k, 20)))
                .collect(),
        );
    }

    // 2. 고른 재료 사용
    if !menu.used_selected_items.is_empty() {
        parts.push(
            [2, 1]
                .iter()
                .map(|k| {
                    format!(
                        "고른 재료 사용 · {}",
                        name_list(&menu.used_selected_items, *k, 10)
                    )
                })
                .collect(),
        );
    }

    // 3. 냉장고 재료만 (부족 재료 없음, 냉장고 품목 하나 이상)
    // Phase 251: 실제 요리 목록으로 대신 만든 메뉴는 양념·부재료를 적지 않으므로 말하지 않는다
    if menu.missing_ingredients.is_empty()
        && menu
            .available_ingredients
            .iter()
            .any(|a| a.matched_item_id.is_some())
        && !crate::ai::dish_catalog::is_catalog_fallback_menu(menu)
    {
        parts.push(vec!["냉장고 재료만".into()]);
    }

    // 4. 짧은 조리 시간
    if let Some(m) = menu.cook_minutes.filter(|m| *m <= SHORT_COOK_MINUTES) {
        parts.push(vec![format!("{m}분 요리")]);
    }
    parts
}

/// 메뉴의 추천 이유 한 줄 (없으면 `None`). 앞선 조각 1~2개를 ` · ` 로 잇고 40자를 넘지 않게 한다.
/// Phase 150: 양 부족 보유 재료가 있으면 끝에 `양 부족 가능`을 붙인다(40자 안일 때만, 이유가 없으면 그것만).
pub fn build_reason_line(menu: &RecommendedMenu, inventory: &[InventoryRow]) -> Option<String> {
    let fits = |s: &str| s.chars().count() <= REASON_LINE_MAX_CHARS;
    let line = base_reason_line(menu, inventory);
    if menu
        .available_ingredients
        .iter()
        .any(|a| a.insufficient == Some(true))
    {
        match &line {
            None => return Some(INSUFFICIENT_REASON.to_string()),
            Some(l) => {
                let with = format!("{l} · {INSUFFICIENT_REASON}");
                if fits(&with) {
                    return Some(with);
                }
            }
        }
    }
    line
}

fn base_reason_line(menu: &RecommendedMenu, inventory: &[InventoryRow]) -> Option<String> {
    let fits = |s: &str| s.chars().count() <= REASON_LINE_MAX_CHARS;
    let parts = reason_parts(menu, inventory);
    let first = parts.first()?;
    // 첫 조각은 자세한 것부터: (자세한 첫 조각 + 둘째 조각) → 자세한 첫 조각만 → 짧은 첫 조각 + 둘째 …
    for a in first {
        if let Some(second) = parts.get(1)
            && let Some(b) = second.iter().find(|b| fits(&format!("{a} · {b}")))
        {
            return Some(format!("{a} · {b}"));
        }
        if fits(a) {
            return Some(a.clone());
        }
    }
    Some(truncate_chars(first.last()?, REASON_LINE_MAX_CHARS))
}

/// 검증한 결과에 못 먹는 재료 제외 → 반복 회피 정렬 → 이유 줄을 적용한다. 뺀 메뉴가 있으면 안내 문구도 돌려준다.
/// 모두 빠지면 메뉴 0개가 되어 기존 `NO_MENU_FOUND`·`NO_FRIDGE_ONLY_MENU_FOUND` 처리로 이어진다.
pub fn apply_menu_history(
    output: AgentOutput,
    inventory: &[InventoryRow],
    history: &MenuHistory,
    excluded: &[String],
) -> (AgentOutput, Option<String>) {
    let (out, notices) = apply_menu_algorithm(
        output,
        inventory,
        history,
        excluded,
        &MenuAlgorithmOptions::default(),
    );
    (out, notices.into_iter().next())
}

/// Phase 150: 요청에서 오는 알고리즘 조건.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct MenuAlgorithmOptions {
    /// 요청 `max_cook_minutes` (없으면 조리 시간으로 빼지 않음)
    pub max_cook_minutes: Option<i64>,
    /// 요청 `prioritize_expiring` (자주 해 먹는 종류 동점 처리에서 임박 재료 점수를 키로 쓸지)
    pub prioritize_expiring: bool,
    /// Phase 267 보완: 요청 `style_preference` — 모자란 자리를 채울 후보를 고를 때 생성 프롬프트의 후보와 같은
    /// 점수([`crate::ai::dish_catalog::style_entries`])를 쓴다.
    pub style_preference: Option<String>,
}

impl Default for MenuAlgorithmOptions {
    fn default() -> Self {
        MenuAlgorithmOptions {
            max_cook_minutes: None,
            prioritize_expiring: true,
            style_preference: None,
        }
    }
}

/// Phase 145 + 150: 못 먹는 재료 제외 → 조리 시간 초과 제외 → 메뉴 종류 → 반복 회피 정렬 → 자주 해 먹는
/// 종류 동점 처리 → 위 두 메뉴 종류 다양성 → 이유 줄. 안내 문구는 제외 순서대로(못 먹는 재료, 조리 시간).
/// 모두 빠지면 메뉴 0개가 되어 기존 `NO_MENU_FOUND`·`NO_FRIDGE_ONLY_MENU_FOUND` 처리로 이어진다.
/// Phase 249: 조리 시간 제외 다음에 실제로 없는 요리 이름을 거른다([`filter_unreal_menus`], 안내 문구 없음).
pub fn apply_menu_algorithm(
    output: AgentOutput,
    inventory: &[InventoryRow],
    history: &MenuHistory,
    excluded: &[String],
    opts: &MenuAlgorithmOptions,
) -> (AgentOutput, Vec<String>) {
    let (out, notices, _, _) =
        apply_menu_algorithm_traced(output, inventory, history, excluded, opts);
    (out, notices)
}

/// Phase 249: [`apply_menu_algorithm`] + 실제로 없는 요리 이름으로 거른 수(실행 요약용).
/// Phase 251: 넷째 값은 실제 요리 목록의 후보로 대신 만든 메뉴 수([`catalog_fill`], 없으면 0).
pub fn apply_menu_algorithm_traced(
    output: AgentOutput,
    inventory: &[InventoryRow],
    history: &MenuHistory,
    excluded: &[String],
    opts: &MenuAlgorithmOptions,
) -> (AgentOutput, Vec<String>, UnrealStats, usize) {
    let o = apply_menu_algorithm_detailed(output, inventory, history, excluded, opts, true);
    (o.output, o.notices, o.unreal, o.catalog_fallback)
}

/// Phase 267: [`apply_menu_algorithm_detailed`] 의 결과.
#[derive(Debug, Clone)]
pub struct MenuAlgorithmOutcome {
    pub output: AgentOutput,
    /// 안내 문구(제외 순서대로 — 목록의 후보로 대신 만들었거나 채웠으면 그 안내가 맨 앞)
    pub notices: Vec<String>,
    pub unreal: UnrealStats,
    /// 실제 요리 목록의 후보로 대신 만든(채운) 메뉴 수(없으면 0)
    pub catalog_fallback: usize,
    /// 쓸 메뉴가 남아 있어 모자란 자리만 채웠는지(`partial_fill`)
    pub partial_fill: bool,
    /// 세부 사유별로 걸린 메뉴 수([`ingredient_match::UNREAL_KINDS`] 순서 — 그대로 둔 메뉴 포함)
    pub unreal_kinds: [usize; 4],
}

/// Phase 267: [`apply_menu_algorithm_traced`] + 모자란 자리만 채웠는지·세부 사유별 수(실행 요약용).
/// `partial_fill_enabled`(설정 `AI_CATALOG_PARTIAL_FILL_ENABLED`, 기본 켜짐)가 꺼져 있으면 쓸 메뉴가 하나라도
/// 남았을 때는 목록의 후보로 채우지 않는다(Phase 252 까지의 동작 — 모자라면 지어낸 제목을 되살린다).
pub fn apply_menu_algorithm_detailed(
    output: AgentOutput,
    inventory: &[InventoryRow],
    history: &MenuHistory,
    excluded: &[String],
    opts: &MenuAlgorithmOptions,
    partial_fill_enabled: bool,
) -> MenuAlgorithmOutcome {
    let mut notices: Vec<String> = Vec::new();
    let (kept, notice) = filter_excluded_menus(output.menus.clone(), inventory, excluded);
    notices.extend(notice);
    let (kept, notice) = filter_long_cook_menus(kept, opts.max_cook_minutes);
    notices.extend(notice);
    // Phase 249: 실제로 없는 요리 이름(그대로 먹는 재료 + 조리법, 재료 3개 이상 나열)
    // Phase 267: 목록에 없는 제목은 더 엄격하게 본다([`unreal_menu_reason`]). 걸리지 않은 메뉴가 2개보다 적으면
    // (하나만 남았을 때도) 먼저 실제 요리 목록의 후보로 모자란 자리를 채우고([`catalog_fill`]), 지어낸 제목은
    // 그렇게 채울 후보가 하나도 없을 때만 되살린다([`filter_unreal_menus`] 의 2·3단계).
    let reasons: Vec<Option<&'static str>> = kept
        .iter()
        .map(|m| unreal_menu_reason(m, inventory, &output.selected_item_ids))
        .collect();
    let flagged = reasons.iter().filter(|r| r.is_some()).count();
    let unflagged: Vec<RecommendedMenu> = kept
        .iter()
        .zip(&reasons)
        .filter(|(_, r)| r.is_none())
        .map(|(m, _)| m.clone())
        .collect();
    let mut output = output;
    let filled = if unflagged.is_empty() || partial_fill_enabled {
        catalog_fill(
            &unflagged, flagged, &output, inventory, history, excluded, opts,
        )
    } else {
        Vec::new()
    };
    let partial_fill = !filled.is_empty() && !unflagged.is_empty();
    let (kept, unreal, fallback) = if filled.is_empty() {
        // 채울 후보가 없다: Phase 249 대로(재료 나열 제목을 되살려 채운다)
        let (kept, unreal) = filter_unreal_menus(kept, inventory, &output.selected_item_ids);
        (kept, unreal, 0)
    } else {
        let stats = UnrealStats {
            dropped: flagged,
            kept: 0,
        };
        let count = filled.len();
        let notice = if partial_fill {
            crate::ai::dish_catalog::CATALOG_PARTIAL_FILL_NOTICE
        } else {
            // 모델이 쓴 안내 문구는 빠진 메뉴에 대한 글이다
            output.fallback_notice = None;
            crate::ai::dish_catalog::CATALOG_FALLBACK_NOTICE
        };
        // 안내 문구는 맨 앞에 둔다 — 합친 글이 300자에서 잘려도 남는다.
        // Phase 267 보완: 같은 안내가 이미 있으면(워커가 채우고 보낸 안내 문구 안, 앞선 안내) 한 번만 싣는다
        let already = notices.iter().any(|n| n == notice)
            || output
                .fallback_notice
                .as_deref()
                .is_some_and(|text| text.contains(notice));
        if !already {
            notices.insert(0, notice.to_string());
        }
        let mut menus = unflagged;
        menus.extend(filled);
        // 채운 메뉴를 남은 메뉴와 같은 기준으로 놓는다(검증 단계의 순서: 고른 재료 수 → 목록의 요리 → 임박 재료
        // 점수). 워커 `rerank` 가 채운 뒤에 하는 정렬과 같다 — 모두 바꾼 경우에도 같다.
        menus.sort_by_cached_key(|m| {
            (
                std::cmp::Reverse(m.used_selected_items.len()),
                off_catalog_rank(&m.title),
                std::cmp::Reverse(if opts.prioritize_expiring {
                    expiring_coverage(m, inventory)
                } else {
                    0
                }),
            )
        });
        (menus, stats, count)
    };
    let typed: Vec<RecommendedMenu> = kept
        .into_iter()
        .map(|mut m| {
            m.dish_type = Some(ingredient_match::classify_dish_type(&m.title).to_string());
            m
        })
        .collect();
    let ordered = reorder_for_repeats(typed, history);
    let ordered = cooked_type_tiebreak(ordered, inventory, history, opts.prioritize_expiring);
    let menus = diversify_top_two(ordered, history)
        .into_iter()
        .map(|mut m| {
            m.reason_line = build_reason_line(&m, inventory);
            m
        })
        .collect();
    MenuAlgorithmOutcome {
        output: AgentOutput { menus, ..output },
        notices,
        unreal,
        catalog_fallback: fallback,
        partial_fill,
        unreal_kinds: unreal_kind_counts(&reasons),
    }
}

/// Phase 251 (워커 `rerank` 노드의 같은 단계): 걸리지 않은 메뉴가 하나도 없으면(모두 실제로 없는 요리 이름),
/// 지어낸 메뉴를 두는 대신 실제 요리 목록의 후보(주재료가 모두 냉장고에 있는 것)로 만든 메뉴를 돌려준다.
/// LLM 호출은 없다. 만들 수 있는 후보가 없으면(사용자가 고른 재료를 쓰는 후보가 없을 때 포함) 빈 목록 —
/// Phase 249 결과를 그대로 쓴다. 후보는 요청 조건(고른 재료·냉장고 재료 전용·조리 시간·못 먹는 재료·기록)으로
/// 다시 고른다. 워커가 이미 대신 만든 메뉴는 걸리지 않으므로 여기서 다시 만들지 않는다.
///
/// Phase 252: 걸린 메뉴가 없어도 쓸 메뉴가 하나도 없으면(못 먹는 재료·조리 시간·검증으로 모두 빠졌거나 모델이
/// 메뉴를 내지 않음) 같은 방법으로 만든다. 후보가 없으면 빈 목록 — 호출한 쪽의 메뉴 0개 오류 그대로.
///
/// Phase 267 (워커 `state_fill_menus`): 쓸 메뉴(`unflagged` — 걸리지 않은 메뉴)가 [`UNREAL_FILL_MIN`] 개보다
/// 적으면(하나만 남았을 때도) 모자란 수만큼 만든다. 남은 메뉴와 제목이 겹치거나 같은 묶음인 후보는 쓰지 않는다
/// ([`crate::ai::dish_catalog::catalog_fill_menus`]). `flagged` 는 걸린 메뉴 수(로그용).
pub fn catalog_fill(
    unflagged: &[RecommendedMenu],
    flagged: usize,
    output: &AgentOutput,
    inventory: &[InventoryRow],
    history: &MenuHistory,
    excluded: &[String],
    opts: &MenuAlgorithmOptions,
) -> Vec<RecommendedMenu> {
    use crate::ai::dish_catalog::{CandidateOptions, catalog_fill_menus, dish_candidates};
    if unflagged.len() >= UNREAL_FILL_MIN {
        return Vec::new();
    }
    let candidates = dish_candidates(
        inventory,
        &CandidateOptions {
            selected_item_ids: &output.selected_item_ids,
            fridge_only: output.fridge_only,
            max_cook_minutes: opts.max_cook_minutes,
            avoid: excluded,
            history,
            prioritize_expiring: opts.prioritize_expiring,
            style_preference: opts.style_preference.as_deref(),
        },
    );
    // 못 먹는 재료가 부재료에 걸리는 요리·`별로예요`를 준 메뉴는 만들지 않는다
    let built = catalog_fill_menus(
        &candidates,
        inventory,
        &output.selected_item_ids,
        excluded,
        history,
        unflagged,
        UNREAL_FILL_MIN - unflagged.len(),
    );
    if !built.is_empty() {
        // 메뉴 이름(가구 재고 기반)은 로그에 남기지 않는다.
        tracing::info!(
            "catalog fallback: {flagged} menu(s) flagged, {} kept; {} catalog menu(s) added",
            unflagged.len(),
            built.len()
        );
    }
    built
}

/// Phase 267: 세부 사유별로 걸린 메뉴 수([`ingredient_match::UNREAL_KINDS`] 순서).
pub fn unreal_kind_counts(reasons: &[Option<&'static str>]) -> [usize; 4] {
    let mut counts = [0usize; 4];
    for reason in reasons.iter().flatten() {
        if let Some(i) = ingredient_match::UNREAL_KINDS
            .iter()
            .position(|k| k == reason)
        {
            counts[i] += 1;
        }
    }
    counts
}

/// Phase 252: 실제 요리 목록의 후보로 대신 만든 사유 코드(실행 요약 `catalog_fallback.reason`).
pub const CATALOG_FALLBACK_REASON_ALL_UNREAL: &str = "all_unreal";
pub const CATALOG_FALLBACK_REASON_NO_MENU: &str = "no_menu";
/// Phase 267: 쓸 메뉴가 하나는 있어 모자란 자리만 목록의 후보로 채웠다.
pub const CATALOG_FALLBACK_REASON_PARTIAL_FILL: &str = "partial_fill";

/// Phase 267 (워커 `catalog_fallback_reason` 의 `kept`): [`catalog_fallback_reason`] + 모자란 자리만 채운 경우 —
/// 쓸 메뉴가 남아 있어 모자란 자리만 채웠으면(`partial`) `partial_fill`.
pub fn catalog_fill_reason(
    unreal: &UnrealStats,
    built: usize,
    partial: bool,
) -> Option<&'static str> {
    if built > 0 && partial {
        Some(CATALOG_FALLBACK_REASON_PARTIAL_FILL)
    } else {
        catalog_fallback_reason(unreal, built)
    }
}

/// Phase 252 (워커 `menu_graph.catalog_fallback_reason`): [`apply_menu_algorithm_traced`] 가 돌려준 걸린 수와
/// 대신 만든 메뉴 수에서 사유 코드를 정한다. 대신 만들지 않았으면 `None`, 걸린 메뉴가 있었으면
/// `all_unreal`(모두 실제로 없는 요리 이름), 없었으면 `no_menu`(다른 이유로 메뉴 0개).
/// 실제로 없는 요리 이름 검사는 메뉴를 0개로 만들지 않으므로 두 경우는 겹치지 않는다.
pub fn catalog_fallback_reason(unreal: &UnrealStats, built: usize) -> Option<&'static str> {
    if built == 0 {
        None
    } else if unreal.dropped + unreal.kept > 0 {
        Some(CATALOG_FALLBACK_REASON_ALL_UNREAL)
    } else {
        Some(CATALOG_FALLBACK_REASON_NO_MENU)
    }
}

/// Phase 249: 실제로 없는 요리 이름으로 거른 결과 수.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct UnrealStats {
    /// 뺀 메뉴 수
    pub dropped: usize,
    /// 걸렸지만 다른 메뉴가 모자라 그대로 둔(다시 넣은) 메뉴 수
    pub kept: usize,
}

/// Phase 249: 제목 검사에 쓰는 메뉴의 재료 이름 — 보유 재료(맞춘 냉장고 품목 이름 포함)와 부족 재료.
/// 양념 분류(`SAUCE`) 품목과 맞춘 재료는 뺀다(`된장찌개`·`굴소스볶음` 은 재료 나열이 아니다).
/// 기본 양념은 [`ingredient_match::title_ingredient_count`] 가 뺀다.
pub fn unreal_check_names<'a>(
    menu: &'a RecommendedMenu,
    inventory: &'a [InventoryRow],
) -> Vec<&'a str> {
    let mut names: Vec<&str> = Vec::new();
    for a in &menu.available_ingredients {
        let row = a
            .matched_item_id
            .and_then(|id| inventory.iter().find(|r| r.id == id));
        if row.is_some_and(|r| r.category.trim().eq_ignore_ascii_case("SAUCE")) {
            continue;
        }
        names.push(a.name.as_str());
        if let Some(r) = row {
            names.push(r.name.as_str());
        }
    }
    names.extend(menu.missing_ingredients.iter().map(|m| m.name.as_str()));
    names
}

/// Phase 249: 메뉴가 실제로 없는 요리 이름으로 보이면 그 사유. 사용자가 그대로 먹는 재료를 직접 골랐으면
/// (`selected_item_ids`) 그 재료에 조리법을 붙인 제목 검사(C1)는 하지 않는다.
pub fn unreal_menu_reason(
    menu: &RecommendedMenu,
    inventory: &[InventoryRow],
    selected_item_ids: &[i64],
) -> Option<&'static str> {
    let check_as_is = !inventory
        .iter()
        .any(|r| selected_item_ids.contains(&r.id) && r.eat_as_is());
    let names = unreal_check_names(menu, inventory);
    let reason = ingredient_match::unreal_title_reason(&menu.title, &names, check_as_is);
    // Phase 250: 목록의 요리(`참치 두부 김치찌개` → 김치찌개)는 재료 나열 제목으로 보지 않는다.
    // 그대로 먹는 재료에 조리법을 붙인 제목(`as_is`)은 그대로 건다.
    let listed = crate::ai::dish_catalog::in_catalog(&menu.title).is_some();
    if reason == Some(ingredient_match::UNREAL_INGREDIENT_LIST) && listed {
        return None;
    }
    // Phase 267: 목록에 없는 제목은 더 엄격하게 본다(재료 두 개 + 요리 꼴, 목록의 요리 앞에 그 요리에 넣지 않는
    // 재료, 그대로 먹는 재료가 든 제목 — [`crate::ai::dish_catalog::off_catalog_reason`])
    if reason.is_none() && !listed {
        return crate::ai::dish_catalog::off_catalog_reason(
            &menu.title,
            &names,
            &unreal_inventory_names(inventory),
            check_as_is,
        );
    }
    reason
}

/// Phase 267 (워커 `unreal_inventory_names`): 목록 밖 제목 검사에 쓰는 냉장고 품목 이름 — 양념 분류(`SAUCE`)
/// 품목은 뺀다([`unreal_check_names`] 와 같은 기준).
pub fn unreal_inventory_names(inventory: &[InventoryRow]) -> Vec<&str> {
    inventory
        .iter()
        .filter(|r| !r.category.trim().eq_ignore_ascii_case("SAUCE"))
        .map(|r| r.name.as_str())
        .collect()
}

/// Phase 249: 걸리지 않은 메뉴가 이보다 적으면 재료 나열 제목(덜 심한 쪽)을 다시 넣어 채운다.
pub const UNREAL_FILL_MIN: usize = 2;
/// Phase 249: 모두 걸렸을 때 그대로 두는 재료 나열 제목의 최대 수.
pub const UNREAL_ALL_FLAGGED_MAX: usize = 3;

/// Phase 249: 실제로 없는 요리 이름의 메뉴를 뺀다(워커 `policy_filter` + `restore_unreal_held` 와 같은 규칙).
/// 제목은 바꾸지 않고 표시도 하지 않는다. 이 단계 때문에 메뉴가 0개가 되지는 않는다.
///
/// 1. 걸린 메뉴를 모두 뺀다.
/// 2. 남은 메뉴가 [`UNREAL_FILL_MIN`]개보다 적으면 재료 나열 제목(`ingredient_list`)을 원래 순서대로
///    다시 넣어 그 수까지 채운다 — 빠른 추천은 다시 만들 수 없어 3개가 1개로 줄지 않게. 그대로 먹는 재료에
///    조리법을 붙인 제목(`as_is`)은 다시 넣지 않는다.
/// 3. 모두 걸렸으면 재료 나열 제목을 [`UNREAL_ALL_FLAGGED_MAX`]개까지 두고, 그것도 없으면 첫 메뉴 하나만 둔다.
///
/// 다시 넣은(걸렸지만 둔) 메뉴는 `dropped` 가 아니라 `kept` 에 센다.
pub fn filter_unreal_menus(
    menus: Vec<RecommendedMenu>,
    inventory: &[InventoryRow],
    selected_item_ids: &[i64],
) -> (Vec<RecommendedMenu>, UnrealStats) {
    let reasons: Vec<Option<&'static str>> = menus
        .iter()
        .map(|m| unreal_menu_reason(m, inventory, selected_item_ids))
        .collect();
    let flagged = reasons.iter().filter(|r| r.is_some()).count();
    if flagged == 0 {
        return (menus, UnrealStats::default());
    }
    let unflagged = reasons.len() - flagged;
    let mut keep: Vec<bool> = reasons.iter().map(Option::is_none).collect();
    let target = if unflagged == 0 {
        UNREAL_ALL_FLAGGED_MAX
    } else {
        UNREAL_FILL_MIN
    };
    let mut count = unflagged;
    for (k, r) in keep.iter_mut().zip(&reasons) {
        if count >= target {
            break;
        }
        // Phase 267: 목록 밖 제목에 거는 덜 심한 사유(재료 두 개·다른 요리의 재료)도 되살릴 수 있다
        if r.is_some_and(|kind| ingredient_match::UNREAL_RESTORABLE.contains(&kind)) {
            *k = true;
            count += 1;
        }
    }
    if count == 0 {
        keep[0] = true;
        count = 1;
    }
    let kept: Vec<RecommendedMenu> = menus
        .into_iter()
        .zip(&keep)
        .filter_map(|(m, k)| k.then_some(m))
        .collect();
    let stats = UnrealStats {
        dropped: reasons.len() - count,
        kept: count - unflagged,
    };
    // 메뉴 이름(가구 재고 기반)은 로그에 남기지 않는다.
    tracing::info!(
        "unreal dish: dropped {} menu(s), kept {} flagged",
        stats.dropped,
        stats.kept
    );
    (kept, stats)
}

/// Phase 150: 조리 시간이 조건보다 분명히 긴지 — C > M × 1.2 그리고 C > M + 10. 둘 중 하나라도 없으면 `false`.
pub fn cook_time_exceeds(cook_minutes: Option<i64>, max_cook_minutes: Option<i64>) -> bool {
    match (cook_minutes, max_cook_minutes) {
        // Phase 243: i128 로 계산 — 포화 곱셈은 아주 큰 값에서 양쪽이 같이 i64::MAX 로 눌려
        // `false` 가 됐다(워커는 정수 크기 제한이 없어 `true`).
        (Some(c), Some(m)) => {
            let (c, m) = (i128::from(c), i128::from(m));
            c * 10 > m * i128::from(COOK_TIME_RATIO_TENTHS)
                && c > m + i128::from(COOK_TIME_MARGIN_MINUTES)
        }
        _ => false,
    }
}

/// Phase 150: `조리 시간이 긴 메뉴 N개를 뺐어요`.
pub fn long_cook_notice(dropped: usize) -> Option<String> {
    (dropped > 0).then(|| format!("조리 시간이 긴 메뉴 {dropped}개를 뺐어요"))
}

/// Phase 150: 조리 시간이 조건보다 분명히 긴 메뉴를 빼고, 뺀 메뉴가 있으면 안내 문구를 돌려준다.
pub fn filter_long_cook_menus(
    menus: Vec<RecommendedMenu>,
    max_cook_minutes: Option<i64>,
) -> (Vec<RecommendedMenu>, Option<String>) {
    let before = menus.len();
    let kept: Vec<RecommendedMenu> = menus
        .into_iter()
        .filter(|m| !cook_time_exceeds(m.cook_minutes, max_cook_minutes))
        .collect();
    let dropped = before - kept.len();
    if dropped > 0 {
        tracing::info!("cook time: dropped {dropped} menu(s)");
    }
    (kept, long_cook_notice(dropped))
}

/// Phase 150: 메뉴가 쓴 임박 냉장고 품목의 긴급도 합 (Phase 142 `expiring_coverage` 와 같은 값).
fn expiring_coverage(menu: &RecommendedMenu, inventory: &[InventoryRow]) -> i64 {
    let mut seen: Vec<i64> = Vec::new();
    let mut total = 0i64;
    for id in menu
        .available_ingredients
        .iter()
        .filter_map(|a| a.matched_item_id)
    {
        if seen.contains(&id) {
            continue;
        }
        // Phase 249: 그대로 먹는 재료는 점수에 넣지 않는다(억지로 넣은 메뉴가 앞에 오지 않게)
        if let Some(row) = inventory.iter().rev().find(|r| r.id == id)
            && row.is_expiring()
            && !row.eat_as_is()
        {
            seen.push(id);
            total += i64::from(row.urgency().max(1));
        }
    }
    total
}

/// Phase 250: 정렬 키 — 실제 요리 목록의 요리면 0, 아니면 1(목록의 요리가 앞).
pub fn off_catalog_rank(title: &str) -> u8 {
    u8::from(crate::ai::dish_catalog::in_catalog(title).is_none())
}

fn menu_dish_type(menu: &RecommendedMenu) -> &str {
    menu.dish_type
        .as_deref()
        .unwrap_or_else(|| ingredient_match::classify_dish_type(&menu.title))
}

/// Phase 250: 고른 재료 수·임박 재료 점수 다음에 실제 요리 목록 여부([`off_catalog_rank`])를 본다.
/// Phase 150: 같은 (반복 등급, 고른 재료 수, 임박 재료 점수 — `prioritize_expiring` 일 때만) 안에서 최근 60일
/// 자주 해 먹는 종류를 조금 앞으로 (안정 정렬, 기록이 없으면 그대로).
pub fn cooked_type_tiebreak(
    menus: Vec<RecommendedMenu>,
    inventory: &[InventoryRow],
    history: &MenuHistory,
    prioritize_expiring: bool,
) -> Vec<RecommendedMenu> {
    if history.cooked_dish_types.is_empty() && history.liked_dish_types.is_empty() {
        return menus;
    }
    // (반복 등급, −고른 재료 수, 목록 밖, −임박 점수, −종류 점수)
    // Phase 267: 목록 밖 요리는 임박 재료 점수보다 먼저 본다(뒤로)
    type TieKey = (u8, i64, u8, i64, i64);
    let mut keyed: Vec<(TieKey, RecommendedMenu)> = menus
        .into_iter()
        .map(|m| {
            let count = history.dish_type_score(menu_dish_type(&m));
            let coverage = if prioritize_expiring {
                expiring_coverage(&m, inventory)
            } else {
                0
            };
            (
                (
                    repeat_rank(&m.title, history),
                    -(m.used_selected_items.len() as i64),
                    // Phase 250: 실제 요리 목록의 요리가 앞
                    off_catalog_rank(&m.title),
                    -coverage,
                    -count,
                ),
                m,
            )
        })
        .collect();
    keyed.sort_by_key(|(k, _)| *k);
    keyed.into_iter().map(|(_, m)| m).collect()
}

/// Phase 150: 위 두 메뉴가 같은 종류(`기타` 제외)면, 둘째 메뉴와 반복 등급·고른 재료 수가 같은 뒤쪽의 다른 종류
/// 메뉴 첫 번째를 둘째 자리로 올린다(앞선 규칙 우선, 없으면 그대로).
pub fn diversify_top_two(
    mut menus: Vec<RecommendedMenu>,
    history: &MenuHistory,
) -> Vec<RecommendedMenu> {
    if menus.len() < 3 {
        return menus;
    }
    let other = ingredient_match::rules().dish_type_other.as_str();
    let first = menu_dish_type(&menus[0]).to_string();
    if first == other || menu_dish_type(&menus[1]) != first {
        return menus;
    }
    let rank = repeat_rank(&menus[1].title, history);
    let selected = menus[1].used_selected_items.len();
    if let Some(j) = (2..menus.len()).find(|&j| {
        menu_dish_type(&menus[j]) != first
            && repeat_rank(&menus[j].title, history) == rank
            && menus[j].used_selected_items.len() == selected
    }) {
        let m = menus.remove(j);
        menus.insert(1, m);
    }
    menus
}

/// 못 먹는 재료가 들어간 메뉴를 빼고, 뺀 메뉴가 있으면 안내 문구를 돌려준다.
pub fn filter_excluded_menus(
    menus: Vec<RecommendedMenu>,
    inventory: &[InventoryRow],
    excluded: &[String],
) -> (Vec<RecommendedMenu>, Option<String>) {
    let mut kept: Vec<RecommendedMenu> = Vec::new();
    let mut hit_names: Vec<String> = Vec::new();
    let mut dropped = 0usize;
    for menu in menus {
        match excluded_hit(&menu, inventory, excluded) {
            Some(name) => {
                dropped += 1;
                if !hit_names.iter().any(|h| h == name) {
                    hit_names.push(name.to_string());
                }
            }
            None => kept.push(menu),
        }
    }
    if dropped > 0 {
        // 메뉴 이름(가구 재고 기반)은 로그에 남기지 않는다.
        tracing::info!("excluded ingredients: dropped {dropped} menu(s)");
    }
    (kept, excluded_menus_notice(&hit_names, dropped))
}

/// 프롬프트에 넣는 피할 메뉴 이름: 최근 추천 + 최근 요리(중복 없이 15개, 각 40자).
pub fn prompt_avoid_titles(history: &MenuHistory) -> Vec<String> {
    dedupe_titles(
        history
            .cooked_titles
            .iter()
            .chain(history.recent_titles.iter())
            .map(String::as_str),
        RECENT_MENU_MAX_TITLES,
    )
    .into_iter()
    .map(|t| truncate_chars(&t, PROMPT_TITLE_MAX_CHARS))
    .collect()
}

/// Phase 164: 프롬프트에 넣는 `별로예요` 메뉴 이름 (중복 없이 15개, 각 40자).
pub fn prompt_disliked_titles(history: &MenuHistory) -> Vec<String> {
    dedupe_titles(
        history.disliked_titles.iter().map(String::as_str),
        RECENT_MENU_MAX_TITLES,
    )
    .into_iter()
    .map(|t| truncate_chars(&t, PROMPT_TITLE_MAX_CHARS))
    .collect()
}

/// 프롬프트 추가 규칙 (없으면 빈 문자열). 이름은 JSON 배열로 넣어 따옴표 안에 둔다.
pub fn menu_history_prompt_rules(history: &MenuHistory, excluded: &[String]) -> String {
    let mut rules: Vec<String> = Vec::new();
    let titles = prompt_avoid_titles(history);
    if !titles.is_empty() {
        rules.push(format!(
            "- 최근 추천한 메뉴(피하기): {} — 같은 메뉴나 이름만 조금 다른 비슷한 메뉴는 추천하지 말고 다른 메뉴를 고르세요.",
            python_json_dumps(&Value::from(titles))
        ));
    }
    let disliked = prompt_disliked_titles(history);
    if !disliked.is_empty() {
        rules.push(format!(
            "- 싫어한 메뉴(피하기): {} — 가족이 별로라고 한 메뉴예요. 같은 메뉴나 이름만 조금 다른 비슷한 메뉴는 추천하지 마세요.",
            python_json_dumps(&Value::from(disliked))
        ));
    }
    if !excluded.is_empty() {
        rules.push(format!(
            "- 못 먹는 재료(알레르기·기피, 절대 사용 금지): {} — 이 재료나 이 재료로 만든 재료가 보유 재료·부족 재료·양념 어디에든 들어가는 메뉴는 추천하지 마세요.",
            python_json_dumps(&Value::from(excluded.to_vec()))
        ));
    }
    rules.join("\n")
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::ai::schema::{AvailableIngredient, MissingIngredient};

    fn row(id: i64, name: &str, days: Option<i64>) -> InventoryRow {
        InventoryRow {
            id,
            name: name.into(),
            category: "ETC".into(),
            quantity: 1.0,
            unit: "개".into(),
            days_until_expiry: days,
            ..Default::default()
        }
    }

    fn avail(name: &str, id: Option<i64>) -> AvailableIngredient {
        AvailableIngredient {
            matched_item_id: id,
            ..AvailableIngredient::named(name)
        }
    }

    fn titles(menus: &[RecommendedMenu]) -> Vec<&str> {
        menus.iter().map(|m| m.title.as_str()).collect()
    }

    #[test]
    fn normalize_and_overlap() {
        assert_eq!(
            normalize_title("돼지고기 김치찌개 (2인분)"),
            "돼지고기김치찌개"
        );
        assert_eq!(normalize_title("Kimchi-Jjigae!"), "kimchijjigae");
        assert!(titles_overlap("김치찌개", "돼지고기김치찌개"));
        assert!(titles_overlap("돼지고기김치찌개", "김치찌개"));
        assert!(titles_overlap("계란말이", "계란말이"));
        assert!(!titles_overlap("국", "된장국"));
        assert!(!titles_overlap("", "된장국"));
        assert!(!titles_overlap("된장찌개", "김치찌개"));
    }

    #[test]
    fn reorder_moves_repeats_back_and_cooked_further() {
        let menus = vec![
            RecommendedMenu::new("김치찌개", "s"),
            RecommendedMenu::new("계란말이", "s"),
            RecommendedMenu::new("두부조림", "s"),
            RecommendedMenu::new("감자볶음", "s"),
        ];
        let history = MenuHistory {
            recent_titles: vec!["돼지고기 김치찌개".into(), "두부 조림".into()],
            cooked_titles: vec!["김치찌개".into()],
            ..Default::default()
        };
        let out = reorder_for_repeats(menus, &history);
        assert_eq!(
            titles(&out),
            ["계란말이", "감자볶음", "두부조림", "김치찌개"]
        );
    }

    #[test]
    fn reorder_keeps_order_when_all_repeat_or_no_history() {
        let menus = vec![
            RecommendedMenu::new("김치찌개", "s"),
            RecommendedMenu::new("계란말이", "s"),
        ];
        let all = MenuHistory {
            recent_titles: vec!["계란말이".into(), "김치찌개".into()],
            ..Default::default()
        };
        assert_eq!(
            titles(&reorder_for_repeats(menus.clone(), &all)),
            ["김치찌개", "계란말이"]
        );
        assert_eq!(
            titles(&reorder_for_repeats(menus, &MenuHistory::default())),
            ["김치찌개", "계란말이"]
        );
    }

    #[test]
    fn merge_avoid_ingredients_dedupes_case_insensitively() {
        let merged = merge_avoid_ingredients(
            &["새우".into(), "Peanut".into()],
            &[" peanut ".into(), "".into(), "오이".into(), "새우".into()],
        );
        assert_eq!(merged, ["새우", "Peanut", "오이"]);
    }

    #[test]
    fn exclusion_uses_ingredient_matching_and_deny_pairs() {
        let inv = [row(1, "대패삼겹살", Some(5)), row(2, "고추장", None)];
        let mut menu = RecommendedMenu::new("제육볶음", "s");
        menu.available_ingredients = vec![avail("돼지고기", Some(1)), avail("고추장", Some(2))];
        menu.pantry_seasonings = vec!["간장".into()];
        menu.missing_ingredients = vec![MissingIngredient::named("청양고추")];
        let ex = |names: &[&str]| -> Vec<String> { names.iter().map(|s| s.to_string()).collect() };
        // 상위 재료 → 하위 품목 이름, 냉장고 품목 이름으로 확인
        assert_eq!(
            excluded_hit(&menu, &inv, &ex(&["돼지고기"])),
            Some("돼지고기")
        );
        assert_eq!(excluded_hit(&menu, &inv, &ex(&["삼겹살"])), Some("삼겹살"));
        // 끝 일치(고추 ↔ 청양고추), 양념
        assert_eq!(excluded_hit(&menu, &inv, &ex(&["고추"])), Some("고추"));
        assert_eq!(excluded_hit(&menu, &inv, &ex(&["간장"])), Some("간장"));
        // Phase 192: 그 재료로 만든 것(금지 쌍이어도)과 메뉴 이름
        menu.missing_ingredients = vec![MissingIngredient::named("새우젓")];
        assert_eq!(excluded_hit(&menu, &inv, &ex(&["새우"])), Some("새우"));
        assert_eq!(excluded_hit(&menu, &inv, &ex(&["제육"])), Some("제육"));
        // 금지 쌍: 파 ≠ 양파, 된장 ≠ 간장
        menu.missing_ingredients = vec![MissingIngredient::named("양파")];
        assert_eq!(excluded_hit(&menu, &inv, &ex(&["파", "된장"])), None);
        assert_eq!(excluded_hit(&menu, &inv, &[]), None);
    }

    #[test]
    fn apply_drops_excluded_menus_with_notice() {
        let inv = [row(1, "새우", Some(1))];
        let mut shrimp = RecommendedMenu::new("새우볶음밥", "s");
        shrimp.available_ingredients = vec![avail("새우", Some(1))];
        let mut peanut = RecommendedMenu::new("땅콩조림", "s");
        peanut.missing_ingredients = vec![MissingIngredient::named("땅콩")];
        let plain = RecommendedMenu::new("계란국", "s");
        let output = AgentOutput::with_menus("서울", vec![shrimp, peanut, plain]);
        let (out, notice) = apply_menu_history(
            output,
            &inv,
            &MenuHistory::default(),
            &["새우".into(), "땅콩".into()],
        );
        assert_eq!(titles(&out.menus), ["계란국"]);
        assert_eq!(
            notice.as_deref(),
            Some("못 먹는 재료(새우, 땅콩)가 들어간 메뉴 2개를 뺐어요")
        );
        // Phase 267: 메뉴가 하나뿐이면 목록의 후보로 하나를 채우므로(안내 문구가 붙는다) 둘을 준다
        let (out, notice) = apply_menu_history(
            AgentOutput::with_menus(
                "서울",
                vec![
                    RecommendedMenu::new("계란국", "s"),
                    RecommendedMenu::new("새우볶음밥", "s"),
                ],
            ),
            &inv,
            &MenuHistory::default(),
            &[],
        );
        assert_eq!(out.menus.len(), 2);
        assert!(notice.is_none());
    }

    #[test]
    fn reason_line_priority_and_format() {
        let inv = [
            row(1, "두부", Some(1)),
            row(2, "우유", Some(2)),
            row(3, "계란", Some(0)),
            row(4, "감자", Some(30)),
        ];
        let mut menu = RecommendedMenu::new("m", "s");
        menu.available_ingredients = vec![
            avail("우유", Some(2)),
            avail("두부", Some(1)),
            avail("감자", Some(4)),
        ];
        menu.used_selected_items = vec!["감자".into()];
        menu.cook_minutes = Some(10);
        assert_eq!(
            build_reason_line(&menu, &inv).as_deref(),
            Some("임박 재료 활용 · 두부 D-1, 우유 D-2")
        );
        menu.available_ingredients.truncate(1);
        assert_eq!(
            build_reason_line(&menu, &inv).as_deref(),
            Some("임박 재료 활용 · 우유 D-2 · 고른 재료 사용 · 감자")
        );
        menu.available_ingredients.push(avail("두부", Some(1)));
        // 세 개 이상이면 +N, D-Day
        menu.available_ingredients.push(avail("계란", Some(3)));
        let line = build_reason_line(&menu, &inv).unwrap();
        assert!(
            line.starts_with("임박 재료 활용 · 계란 D-Day, 두부 D-1 +1"),
            "{line}"
        );
        assert!(line.chars().count() <= REASON_LINE_MAX_CHARS, "{line}");

        // 임박·고른 재료가 없으면 냉장고 재료만 · 짧은 조리
        let mut simple = RecommendedMenu::new("m", "s");
        simple.available_ingredients = vec![avail("감자", Some(4))];
        simple.cook_minutes = Some(15);
        assert_eq!(
            build_reason_line(&simple, &inv).as_deref(),
            Some("냉장고 재료만 · 15분 요리")
        );
        simple.missing_ingredients = vec![MissingIngredient::named("양파")];
        assert_eq!(
            build_reason_line(&simple, &inv).as_deref(),
            Some("15분 요리")
        );
        simple.cook_minutes = Some(16);
        assert_eq!(build_reason_line(&simple, &inv), None);
    }

    #[test]
    fn reason_line_never_exceeds_limit() {
        let inv = [
            row(1, "아주아주긴이름의유기농두부한모", Some(1)),
            row(2, "아주아주긴이름의서울우유한팩", Some(-2)),
        ];
        let mut menu = RecommendedMenu::new("m", "s");
        menu.available_ingredients = vec![avail("두부", Some(1)), avail("우유", Some(2))];
        menu.used_selected_items = vec!["아주아주긴이름의유기농두부한모".into()];
        let line = build_reason_line(&menu, &inv).unwrap();
        assert!(line.chars().count() <= REASON_LINE_MAX_CHARS, "{line}");
        assert!(line.contains("D+2"), "{line}");
    }

    #[test]
    fn prompt_rules_list_recent_titles_and_exclusions() {
        let history = MenuHistory {
            recent_titles: vec![
                "김치찌개".into(),
                "돼지고기 김치찌개".into(),
                "계란말이".into(),
            ],
            cooked_titles: vec!["된장국".into()],
            ..Default::default()
        };
        let rules = menu_history_prompt_rules(&history, &["새우".into()]);
        assert!(rules.contains("최근 추천한 메뉴(피하기): [\"된장국\", \"김치찌개\", \"돼지고기 김치찌개\", \"계란말이\"]"), "{rules}");
        assert!(
            rules.contains("못 먹는 재료(알레르기·기피, 절대 사용 금지): [\"새우\"]"),
            "{rules}"
        );
        assert_eq!(menu_history_prompt_rules(&MenuHistory::default(), &[]), "");
    }

    // -----------------------------------------------------------------------
    // Phase 150
    // -----------------------------------------------------------------------

    fn named(title: &str) -> RecommendedMenu {
        RecommendedMenu::new(title, "요약")
    }

    fn cooking(title: &str, minutes: Option<i64>) -> RecommendedMenu {
        RecommendedMenu {
            cook_minutes: minutes,
            ..named(title)
        }
    }

    fn algo(
        menus: Vec<RecommendedMenu>,
        inv: &[InventoryRow],
        history: &MenuHistory,
        max_cook: Option<i64>,
    ) -> (AgentOutput, Vec<String>) {
        apply_menu_algorithm(
            AgentOutput::with_menus("서울", menus),
            inv,
            history,
            &[],
            &MenuAlgorithmOptions {
                max_cook_minutes: max_cook,
                prioritize_expiring: true,
                style_preference: None,
            },
        )
    }

    #[test]
    fn cook_time_rule_table() {
        let table = [
            (Some(60), Some(30), true),
            (Some(41), Some(30), true),
            (Some(40), Some(30), false),
            (Some(36), Some(30), false),
            (Some(30), Some(30), false),
            (Some(20), Some(10), false),
            (Some(21), Some(10), true),
            (Some(72), Some(60), false),
            (Some(73), Some(60), true),
            (Some(300), Some(240), true),
            (None, Some(30), false),
            (Some(90), None, false),
        ];
        for (c, m, dropped) in table {
            assert_eq!(cook_time_exceeds(c, m), dropped, "{c:?} {m:?}");
        }
        assert_eq!(
            long_cook_notice(2).as_deref(),
            Some("조리 시간이 긴 메뉴 2개를 뺐어요")
        );
        assert_eq!(long_cook_notice(0), None);
    }

    #[test]
    fn long_menus_are_dropped_after_exclusions_with_notices_in_order() {
        let menus = vec![
            cooking("갈비찜", Some(90)),
            cooking("새우볶음", Some(10)),
            cooking("두부조림", Some(25)),
            cooking("계란말이", None),
        ];
        let excluded = vec!["새우".to_string()];
        let mut menus = menus;
        menus[1].available_ingredients = vec![avail("새우", None)];
        let (out, notices) = apply_menu_algorithm(
            AgentOutput::with_menus("서울", menus),
            &[],
            &MenuHistory::default(),
            &excluded,
            &MenuAlgorithmOptions {
                max_cook_minutes: Some(30),
                prioritize_expiring: true,
                style_preference: None,
            },
        );
        assert_eq!(titles(&out.menus), ["두부조림", "계란말이"]);
        assert_eq!(
            notices,
            [
                "못 먹는 재료(새우)가 들어간 메뉴 1개를 뺐어요",
                "조리 시간이 긴 메뉴 1개를 뺐어요"
            ]
        );
        // 모두 빠지면 메뉴 0개 (기존 NO_MENU_FOUND 처리로 이어짐)
        let (out, notices) = algo(
            vec![cooking("갈비찜", Some(90))],
            &[],
            &MenuHistory::default(),
            Some(30),
        );
        assert!(out.menus.is_empty());
        assert_eq!(notices, ["조리 시간이 긴 메뉴 1개를 뺐어요"]);
    }

    #[test]
    fn dish_type_is_set_and_top_two_get_diversified() {
        let (out, _) = algo(
            vec![
                named("김치찌개"),
                named("된장찌개"),
                named("제육볶음"),
                named("감자조림"),
            ],
            &[],
            &MenuHistory::default(),
            None,
        );
        assert_eq!(
            titles(&out.menus),
            ["김치찌개", "제육볶음", "된장찌개", "감자조림"]
        );
        let kinds: Vec<_> = out
            .menus
            .iter()
            .map(|m| m.dish_type.as_deref().unwrap())
            .collect();
        assert_eq!(kinds, ["국물", "볶음", "국물", "조림"]);

        // 기타끼리는 같은 종류로 보지 않음
        let (out, _) = algo(
            vec![named("계란말이"), named("계란찜"), named("김치찌개")],
            &[],
            &MenuHistory::default(),
            None,
        );
        assert_eq!(titles(&out.menus), ["계란말이", "계란찜", "김치찌개"]);

        // 다른 종류가 반복 등급이 다르면 올리지 않음, 같으면 올림
        let menus = || vec![named("김치찌개"), named("된장찌개"), named("제육볶음")];
        let history = MenuHistory {
            recent_titles: vec!["제육볶음".into()],
            ..Default::default()
        };
        let (out, _) = algo(menus(), &[], &history, None);
        assert_eq!(titles(&out.menus), ["김치찌개", "된장찌개", "제육볶음"]);
        let history = MenuHistory {
            recent_titles: vec!["김치찌개".into(), "된장찌개".into(), "제육볶음".into()],
            ..Default::default()
        };
        let (out, _) = algo(menus(), &[], &history, None);
        assert_eq!(titles(&out.menus), ["김치찌개", "제육볶음", "된장찌개"]);

        // 고른 재료 수가 다르면 올리지 않음 (앞선 규칙 우선)
        let mut picked = menus();
        picked[0].used_selected_items = vec!["김치".into()];
        picked[1].used_selected_items = vec!["두부".into()];
        let (out, _) = algo(picked, &[], &MenuHistory::default(), None);
        assert_eq!(titles(&out.menus), ["김치찌개", "된장찌개", "제육볶음"]);
    }

    #[test]
    fn cooked_dish_types_only_break_ties() {
        let menus = || vec![named("김치찌개"), named("제육볶음"), named("감자조림")];
        let cooked: BTreeMap<String, i64> = [("조림".to_string(), 5), ("볶음".to_string(), 2)]
            .into_iter()
            .collect();
        let history = MenuHistory {
            cooked_dish_types: cooked.clone(),
            ..Default::default()
        };
        let (out, _) = algo(menus(), &[], &history, None);
        assert_eq!(titles(&out.menus), ["감자조림", "제육볶음", "김치찌개"]);

        // 반복 등급이 먼저
        let history = MenuHistory {
            recent_titles: vec!["감자조림".into()],
            cooked_dish_types: cooked.clone(),
            ..Default::default()
        };
        let (out, _) = algo(menus(), &[], &history, None);
        assert_eq!(titles(&out.menus), ["제육볶음", "김치찌개", "감자조림"]);

        // 임박 재료 점수가 먼저 (prioritize_expiring)
        let inv = [row(1, "두부", Some(1))];
        let mut with_tofu = menus();
        with_tofu.push(RecommendedMenu {
            available_ingredients: vec![avail("두부", Some(1))],
            ..named("두부찌개")
        });
        // 검증 단계가 이미 임박 재료 순으로 정렬했다고 보고 두부찌개를 맨 앞에 둔다
        with_tofu.rotate_right(1);
        let history = MenuHistory {
            cooked_dish_types: cooked,
            ..Default::default()
        };
        let (out, _) = algo(with_tofu, &inv, &history, None);
        assert_eq!(out.menus[0].title, "두부찌개");
        assert_eq!(out.menus[1].title, "감자조림");

        // 기록이 없으면 그대로
        let (out, _) = algo(menus(), &[], &MenuHistory::default(), None);
        assert_eq!(titles(&out.menus), ["김치찌개", "제육볶음", "감자조림"]);
    }

    #[test]
    fn phase164_disliked_menus_go_behind_cooked_menus() {
        let menus = vec![
            named("김치찌개"),
            named("계란말이"),
            named("두부조림"),
            named("감자볶음"),
        ];
        let history = MenuHistory {
            recent_titles: vec!["감자볶음".into()],
            cooked_titles: vec!["두부 조림".into()],
            disliked_titles: vec!["돼지고기 김치찌개".into()],
            ..Default::default()
        };
        assert_eq!(repeat_rank("김치찌개", &history), 3);
        assert_eq!(repeat_rank("두부조림", &history), 2);
        let (out, _) = algo(menus, &[], &history, None);
        assert_eq!(
            titles(&out.menus),
            ["계란말이", "감자볶음", "두부조림", "김치찌개"]
        );

        // 별로예요만 있어도 뒤로 (다른 기록이 없어도 정렬)
        let only = MenuHistory {
            disliked_titles: vec!["계란말이".into()],
            ..Default::default()
        };
        let out = reorder_for_repeats(vec![named("계란말이"), named("감자볶음")], &only);
        assert_eq!(titles(&out), ["감자볶음", "계란말이"]);
    }

    #[test]
    fn phase164_liked_dish_types_add_to_tiebreak() {
        let menus = || vec![named("김치찌개"), named("제육볶음"), named("감자조림")];
        // 좋아요만: 볶음 좋아요 1개 → 점수 2
        let history = MenuHistory {
            liked_dish_types: [("볶음".to_string(), 1)].into_iter().collect(),
            ..Default::default()
        };
        let (out, _) = algo(menus(), &[], &history, None);
        assert_eq!(titles(&out.menus), ["제육볶음", "김치찌개", "감자조림"]);

        // 요리 3번(조림) < 요리 1번 + 좋아요 2개(볶음, 1 + 4 = 5)
        let history = MenuHistory {
            cooked_dish_types: [("조림".to_string(), 3), ("볶음".to_string(), 1)]
                .into_iter()
                .collect(),
            liked_dish_types: [("볶음".to_string(), 2)].into_iter().collect(),
            ..Default::default()
        };
        assert_eq!(history.dish_type_score("볶음"), 5);
        let (out, _) = algo(menus(), &[], &history, None);
        assert_eq!(titles(&out.menus)[0], "제육볶음");

        // 반복 등급(별로예요)이 먼저
        let history = MenuHistory {
            liked_dish_types: [("볶음".to_string(), 5)].into_iter().collect(),
            disliked_titles: vec!["제육볶음".into()],
            ..Default::default()
        };
        let (out, _) = algo(menus(), &[], &history, None);
        assert_eq!(titles(&out.menus)[2], "제육볶음");
    }

    #[test]
    fn phase164_prompt_rule_lists_disliked_menus() {
        let history = MenuHistory {
            disliked_titles: vec!["오이무침".into(), "오이 무침".into()],
            ..Default::default()
        };
        let rules = menu_history_prompt_rules(&history, &[]);
        assert!(
            rules.starts_with("- 싫어한 메뉴(피하기): [\"오이무침\"]"),
            "{rules}"
        );
    }

    #[test]
    fn count_dish_types_skips_other() {
        let counts = count_dish_types(["김치찌개", "된장찌개", "제육볶음", "계란말이"]);
        assert_eq!(counts.get("국물"), Some(&2));
        assert_eq!(counts.get("볶음"), Some(&1));
        assert_eq!(counts.get("기타"), None);
    }

    #[test]
    fn insufficient_reason_part_is_lowest_priority() {
        let inv = [row(1, "돼지고기", Some(9)), row(2, "양파", Some(9))];
        let mut menu = RecommendedMenu {
            cook_minutes: Some(15),
            available_ingredients: vec![
                AvailableIngredient {
                    insufficient: Some(true),
                    ..avail("돼지고기", Some(1))
                },
                avail("양파", Some(2)),
            ],
            ..named("제육볶음")
        };
        assert_eq!(
            build_reason_line(&menu, &inv).as_deref(),
            Some("냉장고 재료만 · 15분 요리 · 양 부족 가능")
        );
        menu.available_ingredients[0].insufficient = None;
        assert_eq!(
            build_reason_line(&menu, &inv).as_deref(),
            Some("냉장고 재료만 · 15분 요리")
        );
        // 다른 이유가 없으면 양 부족 가능만
        let bare = RecommendedMenu {
            available_ingredients: vec![AvailableIngredient {
                insufficient: Some(true),
                ..AvailableIngredient::named("x")
            }],
            ..named("무언가")
        };
        assert_eq!(
            build_reason_line(&bare, &inv).as_deref(),
            Some(INSUFFICIENT_REASON)
        );
        // 40자를 넘으면 붙이지 않음
        let long_inv: Vec<InventoryRow> = (1..=3)
            .map(|i| row(i, &format!("아주긴재료이름{i}"), Some(1)))
            .collect();
        let long_menu = RecommendedMenu {
            used_selected_items: vec!["선택재료하나".into(), "선택재료둘".into()],
            available_ingredients: (1..=3)
                .map(|i| AvailableIngredient {
                    insufficient: Some(true),
                    ..avail(&format!("아주긴재료이름{i}"), Some(i))
                })
                .collect(),
            ..named("긴 메뉴")
        };
        let line = build_reason_line(&long_menu, &long_inv).unwrap();
        assert!(!line.contains(INSUFFICIENT_REASON), "{line}");
        assert!(line.chars().count() <= REASON_LINE_MAX_CHARS, "{line}");
    }
}
