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

/// 반복 등급: 0 = 새 메뉴, 1 = 최근 추천과 겹침, 2 = 3일 안에 요리함.
pub fn repeat_rank(title: &str, history: &MenuHistory) -> u8 {
    let key = normalize_title(title);
    let hit = |list: &[String]| {
        list.iter()
            .any(|t| titles_overlap(&key, &normalize_title(t)))
    };
    if hit(&history.cooked_titles) {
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
    if history.recent_titles.is_empty() && history.cooked_titles.is_empty() {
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
    excluded
        .iter()
        .find(|ex| names.iter().any(|n| ingredient_match::avoid_hit(ex, n)))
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
        if let Some(row) = inventory.iter().find(|r| r.id == id)
            && row.is_expiring()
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
    if menu.missing_ingredients.is_empty()
        && menu
            .available_ingredients
            .iter()
            .any(|a| a.matched_item_id.is_some())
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
pub fn build_reason_line(menu: &RecommendedMenu, inventory: &[InventoryRow]) -> Option<String> {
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
    let (kept, notice) = filter_excluded_menus(output.menus.clone(), inventory, excluded);
    let menus = reorder_for_repeats(kept, history)
        .into_iter()
        .map(|mut m| {
            m.reason_line = build_reason_line(&m, inventory);
            m
        })
        .collect();
    (AgentOutput { menus, ..output }, notice)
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
        let (out, notice) = apply_menu_history(
            AgentOutput::with_menus("서울", vec![RecommendedMenu::new("계란국", "s")]),
            &inv,
            &MenuHistory::default(),
            &[],
        );
        assert_eq!(out.menus.len(), 1);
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
}
