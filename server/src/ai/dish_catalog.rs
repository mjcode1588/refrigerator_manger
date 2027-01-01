//! Phase 250: 실제 요리 목록(`dish_catalog.json`)에서 고르기.
//!
//! Phase 249 까지는 "실제로 있는 요리인지"를 모델에 맡겼다(재료 두 개짜리 지어낸 이름은 통과). 여기서는 흔한
//! 가정식 목록을 두고, 모델이 이름을 짓는 대신 목록에서 **고르게** 한다.
//!
//! - [`DISH_CATALOG_JSON`]: `legacy/fastapi-server/app/services/dish_catalog.json` 과 글자 하나까지 같아야
//!   한다(테스트 `dish_catalog_files_are_identical`). 처음 쓸 때 한 번 읽는다([`catalog`]).
//! - [`dish_candidates`]: 냉장고 재료로 만들 수 있는 요리를 LLM 없이 고른다(워커 `menu_graph.dish_candidates`
//!   와 같은 규칙, 공유 표 `tests/fixtures/phase250_cases.json`).
//! - [`candidates_block`]: 생성 프롬프트의 후보 구역 한 줄(Phase 256: 재고 뒤의 독립 구역, 워커와 같은 글).
//! - [`in_catalog`]: 메뉴 제목이 목록의 요리인지 — 재료 나열 제목 검사를 면제하고, 정렬에서 동점일 때(고른
//!   재료 수·임박 재료 점수가 같을 때) 앞에 두고, 실행 요약에 수를 적는 데 쓴다. 목록에 없다는 이유만으로
//!   메뉴를 빼지는 않는다(목록은 유한하다).
//! - 목록의 `not_match`([`vetoed`]): 이름만 비슷한 다른 제품을 재료로 보지 않는다(`돼지고기` ✗ `돼지갈비`,
//!   `새우` ✗ `건새우`). `family`: 거의 같은 요리는 후보에 하나만. `매운` 태그: 못 먹는 재료에 매운 음식이
//!   있으면 뺀다([`avoids_spicy`]).
//!
//! Phase 251:
//! - 후보 점수: 40분을 넘는 요리는 넘는 3분마다 1점을 더 뺀다(최대 9점, 90분을 넘으면 10분마다 1점 더 —
//!   [`dish_minutes_penalty`]). 못 먹는 재료의
//!   `매콤`도 매운 음식으로 보고, `매운탕`이 들어간 낱말은 보지 않는다.
//! - [`catalog_fallback_menus`]: 모델이 낸 메뉴가 모두 실제로 없는 요리 이름에 걸렸을 때, 지어낸 메뉴를 두는
//!   대신 후보(주재료가 모두 냉장고에 있는 것)로 메뉴를 만든다(LLM 호출 없음, 워커와 같은 규칙 — 공유 표
//!   `tests/fixtures/phase251_cases.json`). 부르는 곳은 [`crate::ai::menu_history::apply_menu_algorithm_traced`].
//!   못 먹는 재료가 부재료에라도 걸리는 요리·`별로예요`를 준 메뉴는 만들지 않고, 이유 줄에 `냉장고 재료만`을
//!   쓰지 않으며, 안내 문구는 맨 앞에 둔다.
//! - [`in_catalog`]: 같은 요리의 다른 종류에 쓰는 재료를 앞에 붙인 제목(`김치 참치 계란 볶음밥`)도 그 요리로 본다.

use std::collections::HashMap;
use std::sync::LazyLock;

use serde::{Deserialize, Serialize};

use crate::ai::agent::{InventoryRow, matched_ingredient, recipe_search_link};
use crate::ai::ingredient_match::{self, match_score, title_tokens};
use crate::ai::menu_history::{
    MenuHistory, build_reason_line, normalize_title, repeat_rank, titles_overlap,
    unreal_menu_reason,
};
use crate::ai::schema::{AgentOutput, RecommendedMenu};

/// 실제 요리 목록 원문 (`legacy/fastapi-server/app/services/dish_catalog.json` 과 같아야 함).
pub const DISH_CATALOG_JSON: &str = include_str!("dish_catalog.json");

/// 프롬프트 규칙 한 줄 (워커 `dish_catalog.CANDIDATE_PROMPT_RULE` 과 글자 하나까지 같다).
/// Phase 256: 후보는 규칙 줄이 아니라 재고 바로 뒤의 독립 구역이다. 이 규칙은 "후보에서 고른다"만 말하고,
/// 후보 밖 요리는 조건에 맞는 후보가 2개보다 적을 때만 허용한다.
pub const CANDIDATE_PROMPT_RULE: &str = "- 메뉴는 '실제 요리 후보'에서 고르세요. 요청 조건(원하는 스타일·못 먹는 재료·조리 시간)에 맞는 후보가 2개보다 적을 때만 후보 밖에서 누구나 아는 흔한 요리를 그 평범한 이름으로 보충합니다.";
/// 후보 줄의 머리말 (워커 `dish_catalog.CANDIDATE_BLOCK_HEAD` 와 같은 글).
pub const CANDIDATE_BLOCK_HEAD: &str = "실제 요리 후보(냉장고 재료와 맞는 흔한 요리. 괄호 안은 가진 주재료, '+' 뒤는 사야 하는 재료): ";
/// Phase 256: 사야 하는 재료가 있는 후보가 없을 때의 머리말('+' 설명 없음).
pub const CANDIDATE_BLOCK_HEAD_OWNED_ONLY: &str =
    "실제 요리 후보(냉장고 재료와 맞는 흔한 요리. 괄호 안은 가진 주재료): ";
/// 후보 줄(머리말 포함)의 최대 글자 수 — 넘으면 뒤쪽 후보부터 뺀다.
pub const CANDIDATE_BLOCK_MAX_CHARS: usize = 900;
/// Phase 257: 후보 가운데 하나를 고르는 칸(워커 `dish_catalog.py` 의 같은 이름 상수와 글자 하나까지 같다).
/// 프롬프트에 보인 후보가 [`CATALOG_CHOICE_MIN`] 개 이상일 때만 요청마다 만드는 응답 형식의 메뉴 맨 앞에
/// `catalog_title`(enum: 보인 후보 제목 + [`CATALOG_NOT_IN_LIST`])을 넣는다.
pub const CATALOG_TITLE_FIELD: &str = "catalog_title";
pub const CATALOG_NOT_IN_LIST: &str = "후보에 없음";
pub const CATALOG_CHOICE_MIN: usize = 3;
/// Phase 257: 응답 형식에서 이 칸에 붙이는 설명(고정 문장 — 사용자 글·냉장고 품목 이름은 넣지 않는다).
pub const CATALOG_TITLE_DESCRIPTION: &str =
    "'실제 요리 후보'에서 고른 요리의 이름. 후보 밖에서 보충한 메뉴만 '후보에 없음'.";
/// Phase 257: 이 칸이 응답 형식에 있을 때만 규칙 줄에 넣는다(후보 규칙 바로 뒤).
pub const CATALOG_CHOICE_PROMPT_RULE: &str = "- 각 메뉴의 catalog_title에는 고른 후보의 이름을 그대로 넣고, 후보 밖에서 보충한 메뉴만 \"후보에 없음\"으로 둡니다.";

/// 후보 수.
pub const DISH_CANDIDATE_LIMIT: usize = 12;
/// 맞춰 보는 냉장고 품목 수(사용자가 고른 품목 제외, 긴급도순 앞에서부터).
pub const DISH_CANDIDATE_MAX_ROWS: usize = 60;
/// 점수: 주재료가 모두(또는 하나 빼고) 있는 요리의 기본 점수.
pub const DISH_SCORE_BASE: i64 = 10;
/// 점수: 두 번째부터의 있는 주재료 하나마다.
pub const DISH_SCORE_EXTRA_MAIN: i64 = 4;
/// 점수: 있는 부재료 하나마다([`DISH_SCORE_OPTIONAL_MAX`]개까지).
pub const DISH_SCORE_OPTIONAL: i64 = 3;
pub const DISH_SCORE_OPTIONAL_MAX: usize = 4;
/// 점수: 임박 재료 점수(긴급도 합 ÷ 10)의 상한.
pub const DISH_SCORE_URGENT_MAX: i64 = 20;
/// 점수: 대표 가정식([`DISH_POPULAR_TAG`])이면 더하는 값.
pub const DISH_SCORE_POPULAR: i64 = 8;
pub const DISH_POPULAR_TAG: &str = "대표";
/// 못 먹는 재료에 매운 음식이 있으면 빼는 요리의 태그.
pub const DISH_SPICY_TAG: &str = "매운";
/// 못 먹는 재료(넓힌 낱말 포함)에 이 말이 들어 있으면 매운 음식을 피하는 것으로 본다.
/// Phase 251: `매콤`도 매운 음식으로 본다(`매콤한 음식`).
pub const DISH_SPICY_AVOID_WORDS: [&str; 3] = ["매운", "맵", "매콤"];
/// Phase 251: 이 말이 들어간 낱말은 요리·재료 이름이라 매운 음식을 피하는 것으로 보지 않는다(`매운탕`).
pub const DISH_SPICY_NOT_WORDS: [&str; 1] = ["매운탕"];
/// 점수: 조리 시간 이만큼마다 1점을 뺀다.
pub const DISH_MINUTES_PER_PENALTY: i64 = 20;
/// Phase 251: 조리 시간이 이보다 길면 넘는 시간 [`DISH_LONG_MINUTES_PER_PENALTY`]분마다 1점을 더 뺀다
/// (수육 70분·갈비찜 100분이 20~30분 요리보다 앞에 오지 않게).
pub const DISH_LONG_MINUTES: i64 = 40;
pub const DISH_LONG_MINUTES_PER_PENALTY: i64 = 3;
/// Phase 251: 그렇게 더 빼는 점수의 상한 — 냉장고 재료가 다 있는 육개장(90분)이 후보에서 사라지지 않게.
/// 상한 뒤에는 [`DISH_VERY_LONG_MINUTES`]분을 넘는 [`DISH_VERY_LONG_MINUTES_PER_PENALTY`]분마다 1점만 더
/// 뺀다(갈비찜 100분이 LA갈비구이보다 앞에 오지 않게).
pub const DISH_LONG_PENALTY_MAX: i64 = 9;
pub const DISH_VERY_LONG_MINUTES: i64 = 90;
pub const DISH_VERY_LONG_MINUTES_PER_PENALTY: i64 = 10;
/// Phase 251: 꾸밈 낱말을 넓게 볼 때([`in_catalog`] 둘째 바퀴) 바탕 요리 앞에 붙을 수 있는 낱말 수.
pub const IN_CATALOG_VARIANT_MAX_WORDS: usize = 3;
/// 같은 주재료(첫 번째로 맞은 냉장고 품목)로 시작하는 후보의 최대 수.
pub const DISH_SAME_MAIN_MAX: usize = 2;
/// 같은 종류(`type`) 후보의 최대 수.
pub const DISH_SAME_TYPE_MAX: usize = 3;

/// 목록의 요리 하나.
#[derive(Debug, Deserialize)]
pub struct Dish {
    /// 평범한 이름 (`김치찌개`).
    pub title: String,
    /// 메뉴 종류 — `ingredient_rules.json` 의 `dish_types` 로 제목을 분류한 값과 같다.
    #[serde(rename = "type")]
    pub dish_type: String,
    /// 그 요리를 정하는 주재료 1~3개.
    pub main: Vec<String>,
    /// 흔히 넣는 재료 0~6개.
    #[serde(default)]
    pub optional: Vec<String>,
    /// 보통 걸리는 조리 시간(분).
    pub minutes: i64,
    #[serde(default)]
    pub tags: Vec<String>,
    /// 같은 요리의 다른 이름 (`달걀말이`).
    #[serde(default)]
    pub aliases: Vec<String>,
    /// 거의 같은 요리 묶음(`된장국`·`된장찌개`·`두부찌개`) — 후보에는 묶음마다 하나만.
    #[serde(default)]
    pub family: Option<String>,
    /// 정규화한 제목([`normalize_title`]). 파일에는 없고 읽을 때 채운다.
    #[serde(skip)]
    pub key: String,
}

#[derive(Debug, Deserialize)]
struct RawCatalog {
    dishes: Vec<Dish>,
    #[serde(default)]
    assumed_staples: Vec<String>,
    #[serde(default)]
    alternatives: Vec<(String, Vec<String>)>,
    #[serde(default)]
    not_match: Vec<(String, Vec<String>)>,
    #[serde(default)]
    title_modifiers: Vec<String>,
    #[serde(default)]
    ingredients: Vec<String>,
}

/// 실제 요리 목록.
#[derive(Debug)]
pub struct DishCatalog {
    pub dishes: Vec<Dish>,
    /// 정규화한 제목·다른 이름 → `dishes` 위치 (같은 키는 앞선 요리).
    pub by_key: HashMap<String, usize>,
    /// 긴 키부터(같으면 글자순) — 붙여 쓴 제목에서 바탕 요리를 찾는 순서.
    pub keys_by_length: Vec<(String, usize)>,
    /// 일반 요청에서는 집에 있다고 보는 재료(`밥`). 냉장고 재료 전용에서는 실제로 있어야 한다.
    pub assumed_staples: Vec<String>,
    /// (재료 이름, 냉장고 품목과 맞출 때 함께 써 보는 다른 이름들).
    pub alternatives: Vec<(String, Vec<String>)>,
    /// (재료 이름, 이 말이 들어간 냉장고 품목은 그 재료로 보지 않는다) — `돼지고기` ✗ `갈비`,
    /// `새우` ✗ `건새우`, `토마토` ✗ `소스`.
    pub not_match: Vec<(String, Vec<String>)>,
    /// 제목 앞에 붙어도 같은 요리로 보는 꾸밈말(`매콤`·`얼큰`·`간단`).
    pub title_modifiers: Vec<String>,
    /// 목록에 쓴 재료 이름 전체(오타 확인용).
    pub ingredients: Vec<String>,
}

static CATALOG: LazyLock<DishCatalog> = LazyLock::new(|| {
    let raw: RawCatalog =
        serde_json::from_str(DISH_CATALOG_JSON).expect("dish_catalog.json must be valid");
    let mut dishes = raw.dishes;
    let mut by_key: HashMap<String, usize> = HashMap::new();
    for (index, dish) in dishes.iter_mut().enumerate() {
        dish.key = normalize_title(&dish.title);
        by_key.entry(dish.key.clone()).or_insert(index);
        for alias in &dish.aliases {
            by_key.entry(normalize_title(alias)).or_insert(index);
        }
    }
    let mut keys_by_length: Vec<(String, usize)> =
        by_key.iter().map(|(k, i)| (k.clone(), *i)).collect();
    keys_by_length.sort_by(|a, b| {
        char_len(&b.0)
            .cmp(&char_len(&a.0))
            .then_with(|| a.0.cmp(&b.0))
    });
    DishCatalog {
        dishes,
        by_key,
        keys_by_length,
        assumed_staples: raw.assumed_staples,
        alternatives: raw.alternatives,
        not_match: raw.not_match,
        title_modifiers: raw.title_modifiers,
        ingredients: raw.ingredients,
    }
});

/// 실제 요리 목록 (처음 쓸 때 한 번 읽는다).
pub fn catalog() -> &'static DishCatalog {
    &CATALOG
}

fn char_len(s: &str) -> usize {
    s.chars().count()
}

/// 목록의 재료 이름과, 냉장고 품목과 맞출 때 함께 써 보는 다른 이름(`스파게티면` → `파스타`).
pub fn ingredient_names(name: &str) -> Vec<&str> {
    let mut names = vec![name];
    if let Some((_, alts)) = catalog().alternatives.iter().find(|(n, _)| n == name) {
        names.extend(alts.iter().map(String::as_str));
    }
    names
}

/// Phase 250 (워커 `dish_catalog.vetoed`): 냉장고 품목(`name`, 정규화한 이름 `normalized`)에 그 재료의 제외
/// 낱말(`not_match`)이 들어 있으면 `true` — 그 품목은 이 재료로 맞추지 않는다.
pub fn vetoed(ingredient: &str, name: &str, normalized: &str) -> bool {
    catalog()
        .not_match
        .iter()
        .find(|(n, _)| n == ingredient)
        .is_some_and(|(_, words)| {
            words
                .iter()
                .any(|w| name.contains(w.as_str()) || normalized.contains(w.as_str()))
        })
}

/// Phase 250 (워커 `dish_catalog.ingredient_matches`): 냉장고 품목 이름이 목록의 재료로 맞는지 — 제외 낱말
/// ([`vetoed`])에 걸리지 않고, 재료 이름이나 다른 이름([`ingredient_names`]) 가운데 하나가 [`match_score`] 로
/// 맞는다. [`dish_candidates`] 의 2단계와 같은 규칙(공유 표 `ingredient_matches`).
pub fn ingredient_matches(ingredient: &str, name: &str) -> bool {
    if vetoed(ingredient, name, &ingredient_match::normalize(name).full) {
        return false;
    }
    ingredient_names(ingredient)
        .into_iter()
        .any(|n| match_score(n, name).is_some())
}

/// Phase 250 (워커 `menu_graph.avoids_spicy`): 못 먹는 재료(가구 저장 + 요청 제외 재료)에 매운 음식이 있는지 —
/// 넓힌 낱말([`ingredient_match::avoid_terms`]: `매운것` → 고추·고추장·매운 …) 어느 하나에 `매운`·`맵`이
/// 들어 있으면 `true`. 스타일 글은 보지 않는다.
/// Phase 251: `매콤`도 본다. `매운탕`이 들어간 낱말은 요리·재료 이름이므로 보지 않는다.
pub fn avoids_spicy(avoid: &[String]) -> bool {
    avoid.iter().any(|ex| {
        ingredient_match::avoid_terms(ex).into_iter().any(|term| {
            !DISH_SPICY_NOT_WORDS.iter().any(|w| term.contains(w))
                && DISH_SPICY_AVOID_WORDS.iter().any(|w| term.contains(w))
        })
    })
}

/// Phase 251 (워커 `menu_graph.dish_minutes_penalty`): 조리 시간으로 빼는 점수 — 20분마다 1점, 40분을
/// 넘으면 넘는 3분마다 1점 더([`DISH_LONG_PENALTY_MAX`]점까지), 90분을 넘으면 넘는 10분마다 1점 더(정수
/// 계산). 30분 → 1, 70분(수육) → 3 + 9, 90분(육개장) → 4 + 9, 100분(갈비찜) → 5 + 9 + 1.
pub fn dish_minutes_penalty(minutes: i64) -> i64 {
    minutes / DISH_MINUTES_PER_PENALTY
        + ((minutes - DISH_LONG_MINUTES).max(0) / DISH_LONG_MINUTES_PER_PENALTY)
            .min(DISH_LONG_PENALTY_MAX)
        + (minutes - DISH_VERY_LONG_MINUTES).max(0) / DISH_VERY_LONG_MINUTES_PER_PENALTY
}

/// 제목에서 바탕 요리 앞에 붙은 낱말이 그 요리를 바꾸지 않는지: 꾸밈말(`매콤`), 기본 양념(`간장`),
/// 그 요리의 주재료·부재료(`돼지고기` 김치찌개, `삼겹살` 김치찌개).
fn prefix_ok(dish: &Dish, word: &str) -> bool {
    if word.is_empty() {
        return false;
    }
    if catalog().title_modifiers.iter().any(|m| m == word)
        || ingredient_match::rules()
            .pantry_aliases
            .iter()
            .any(|(a, _)| a == word)
    {
        return true;
    }
    dish_uses(dish, word)
}

/// 낱말이 그 요리의 주재료·부재료(와 `alternatives`)에 맞는지.
fn dish_uses(dish: &Dish, word: &str) -> bool {
    dish.main.iter().chain(dish.optional.iter()).any(|ing| {
        ingredient_names(ing)
            .into_iter()
            .any(|name| match_score(name, word).is_some())
    })
}

/// Phase 251 (워커 `dish_catalog._variant_prefix_ok`): [`prefix_ok`] 를 넓힌 것 — 그 요리의 주재료·부재료가
/// 아니어도, **같은 요리의 다른 종류**(제목이 그 요리 이름으로 끝나는 목록의 요리: 볶음밥 ← 김치볶음밥·
/// 참치볶음밥, 또는 같은 묶음 `family`: 된장국 ← 된장찌개)에 쓰는 재료면 된다. 그대로 먹는 재료(과일·간식·
/// 음료)는 안 된다. 목록의 다른 요리에만 쓰는 재료(`토마토` 된장국, `치즈` 미역국)는 여전히 안 된다.
fn variant_prefix_ok(dish: &Dish, word: &str) -> bool {
    if prefix_ok(dish, word) {
        return true;
    }
    if word.is_empty() || ingredient_match::is_eat_as_is(word, "") {
        return false;
    }
    catalog().dishes.iter().any(|other| {
        !std::ptr::eq(other, dish)
            && (other.key.ends_with(dish.key.as_str())
                || (dish.family.is_some() && other.family == dish.family))
            && dish_uses(other, word)
    })
}

/// Phase 250 (워커 `dish_catalog.in_catalog`): 메뉴 제목이 목록의 요리면 그 바탕 요리 이름, 아니면 `None`.
///
/// 제목 낱말([`title_tokens`])을 앞에서부터 k개 떼고 남은 낱말을 붙인 말이 (가) 목록의 제목·다른 이름과
/// 같거나, (나) 목록의 제목·다른 이름으로 끝나고 그 앞에 붙은 말이 첫 낱말 안에 있으며(`삼겹살김치찌개`)
/// 허용되면 그 요리다. 뗀 낱말은 모두 허용되는 낱말이어야 한다 — 꾸밈말, 기본 양념, **그 요리의**
/// 주재료·부재료(`참치 두부 김치찌개` → 김치찌개). 그 요리에 넣지 않는 재료를 앞에 붙인 제목
/// (`미나리 순두부 달걀찜`)은 목록의 요리가 아니다. k 는 작은 것부터, (가)를 (나)보다 먼저, (나)는 긴 이름부터 본다.
///
/// Phase 251: 위에서 찾지 못하면 한 바퀴 더 돈다 — 앞에 붙은 낱말(붙여 쓴 말 포함
/// [`IN_CATALOG_VARIANT_MAX_WORDS`]개까지)이 같은 요리의 다른 종류에 쓰는 재료여도 된다
/// ([`variant_prefix_ok`]: `김치 참치 계란 볶음밥` → 볶음밥, `바지락 애호박 두부 된장국` → 된장국).
/// 뗀 낱말에 그대로 먹는 재료가 있으면 목록의 요리가 아니다.
pub fn in_catalog(title: &str) -> Option<&'static str> {
    let cat = catalog();
    let tokens = title_tokens(title);
    for wide in [false, true] {
        let ok = |dish: &Dish, word: &str| {
            if wide {
                variant_prefix_ok(dish, word)
            } else {
                prefix_ok(dish, word)
            }
        };
        for k in 0..tokens.len() {
            // Phase 251: 넓게 볼 때는 뗀 낱말이 너무 많거나 그대로 먹는 재료면 그만둔다
            if wide
                && k > 0
                && (k > IN_CATALOG_VARIANT_MAX_WORDS
                    || ingredient_match::is_eat_as_is(&tokens[k - 1], ""))
            {
                break;
            }
            let rest: String = tokens[k..].concat();
            let prefix = &tokens[..k];
            if let Some(&index) = cat.by_key.get(&rest) {
                let dish = &cat.dishes[index];
                if prefix.iter().all(|p| ok(dish, p)) {
                    return Some(dish.title.as_str());
                }
            }
            // 붙여 쓴 말도 낱말 하나로 센다
            if wide && k >= IN_CATALOG_VARIANT_MAX_WORDS {
                continue;
            }
            let rest_len = char_len(&rest);
            let first_len = char_len(&tokens[k]);
            for (key, index) in &cat.keys_by_length {
                let key_len = char_len(key);
                // 붙은 말은 첫 낱말 안에서 끝나야 한다(여러 낱말을 이어 붙여 한 재료로 보지 않는다)
                if key_len < rest_len
                    && rest_len - key_len < first_len
                    && rest.ends_with(key.as_str())
                {
                    let dish = &cat.dishes[*index];
                    let glue = &rest[..rest.len() - key.len()];
                    if ok(dish, glue) && prefix.iter().all(|p| ok(dish, p)) {
                        return Some(dish.title.as_str());
                    }
                }
            }
        }
    }
    None
}

/// Phase 256 (워커 `dish_catalog.snap_title`): 메뉴 제목이 목록의 요리 제목과 띄어쓰기만 다르면 목록의 제목,
/// 아니면 `None`(그대로 둔다). `돼지고기 김치찌개` → `돼지고기김치찌개`.
///
/// 정규화한 제목이 목록의 키와 같고, 공백을 모두 뺀 글자가 그 요리의 **제목**(공백을 뺀 것)과 같을 때만
/// 바꾼다. 다른 이름(`aliases`)·꾸밈말이나 재료를 앞에 붙인 제목([`in_catalog`] 의 나머지 경우)·괄호 글이
/// 붙은 제목은 바꾸지 않는다 — 모델이 쓴 말을 지우지 않는다. 기록·반응 조회는 정규화한 제목으로 하므로
/// 이렇게 바꿔도 같은 메뉴로 찾는다.
pub fn snap_title(title: &str) -> Option<&'static str> {
    let cat = catalog();
    let index = *cat.by_key.get(&normalize_title(title))?;
    let canonical = cat.dishes[index].title.as_str();
    let squeeze = |s: &str| s.split_whitespace().collect::<String>();
    (canonical != title && squeeze(canonical) == squeeze(title)).then_some(canonical)
}

/// 재료 이름과 그 동의어·하위 재료(`돼지고기` ⊃ `삼겹살`)에 나오는 글자. 이 글자를 하나도 갖지 않은 품목
/// 이름은 [`match_score`] 의 어느 규칙으로도 맞지 않으므로(같음·동의어·낱말·포괄·끝·앞 일치 모두 글자를
/// 나눠 가진다) 맞춰 보지 않는다. 워커 `menu_graph._related_chars` 와 같은 규칙.
fn related_chars(name: &str) -> Vec<char> {
    let r = ingredient_match::rules();
    let mut words: Vec<&str> = vec![name];
    let group = r
        .synonym_groups
        .iter()
        .find(|g| g.iter().any(|w| w == name));
    if let Some(g) = group {
        words.extend(g.iter().map(String::as_str));
    }
    let canonical = group.map_or(name, |g| g[0].as_str());
    for (generic, specifics) in &r.generic_groups {
        if generic == canonical {
            words.extend(specifics.iter().map(String::as_str));
        }
    }
    let mut chars: Vec<char> = words.concat().to_lowercase().chars().collect();
    chars.sort_unstable();
    chars.dedup();
    chars
}

/// [`dish_candidates`] 의 조건(요청·가구 기록에서 온다).
#[derive(Debug, Clone, Copy)]
pub struct CandidateOptions<'a> {
    /// 사용자가 고른 품목 (있으면 그 품목을 쓰는 요리가 먼저).
    pub selected_item_ids: &'a [i64],
    /// 냉장고 재료 전용: 주재료가 모두 있어야 한다.
    pub fridge_only: bool,
    /// 요청 `max_cook_minutes` (목록의 조리 시간이 이보다 길면 뺀다).
    pub max_cook_minutes: Option<i64>,
    /// 못 먹는 재료(가구 저장 + 요청).
    pub avoid: &'a [String],
    /// 최근 추천·요리·`별로예요` 기록(반복 등급).
    pub history: &'a MenuHistory,
    /// 요청 `prioritize_expiring` (임박 재료 점수를 더할지).
    pub prioritize_expiring: bool,
}

/// 후보 하나. 워커의 dict 와 같은 키로 직렬화된다(공유 표 비교).
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct DishCandidate {
    pub title: String,
    #[serde(rename = "type")]
    pub dish_type: String,
    pub minutes: i64,
    /// 있는 주재료의 목록 이름(프롬프트에 쓴다 — 냉장고 품목 이름·사용자 글이 아니다).
    pub main: Vec<String>,
    /// 주재료에 맞은 냉장고 품목 이름.
    pub owned_main: Vec<String>,
    /// 부재료에 맞은 냉장고 품목 이름.
    pub owned_optional: Vec<String>,
    /// 모자란 주재료의 목록 이름(냉장고 재료 전용이면 항상 비어 있다).
    pub missing: Vec<String>,
    /// 쓴 품목 가운데 사용자가 고른 품목 수.
    pub uses_selected: usize,
    pub score: i64,
}

/// Phase 251 (워커 `menu_graph.candidate_rows`): 후보를 고를 때 맞춰 보는 품목 — (냉장고에 있는 고른 품목
/// 번호, 품목 목록). 사용자가 고른 품목(먼저) + 그 밖의 품목 앞에서 [`DISH_CANDIDATE_MAX_ROWS`]개. 그대로
/// 먹는 재료(과일·간식·음료)는 사용자가 고른 것만 넣는다. [`dish_candidates`] 와 [`catalog_fallback_menu`] 가
/// 같은 목록을 쓴다(후보의 품목 이름 → 같은 품목).
pub fn candidate_rows<'a>(
    inventory: &'a [InventoryRow],
    selected_item_ids: &[i64],
) -> (Vec<i64>, Vec<&'a InventoryRow>) {
    let mut selected: Vec<i64> = Vec::new();
    for id in selected_item_ids {
        if !selected.contains(id) && inventory.iter().any(|r| r.id == *id) {
            selected.push(*id);
        }
    }
    let mut rows: Vec<&InventoryRow> = selected
        .iter()
        .filter_map(|id| inventory.iter().rev().find(|r| r.id == *id))
        .collect();
    rows.extend(
        inventory
            .iter()
            .filter(|r| !selected.contains(&r.id) && !r.eat_as_is())
            .take(DISH_CANDIDATE_MAX_ROWS),
    );
    (selected, rows)
}

/// Phase 250 (워커 `menu_graph.dish_candidates`): 실제 요리 목록에서 냉장고 재료로 만들 수 있는 요리를
/// LLM 없이 고른다. `inventory` 는 긴급도순([`crate::ai::agent::prepare_inventory`] 결과).
///
/// 1. 맞춰 볼 품목: 사용자가 고른 품목(먼저) + 그 밖의 품목 앞에서 [`DISH_CANDIDATE_MAX_ROWS`]개.
///    그대로 먹는 재료(과일·간식·음료)는 사용자가 고른 것만 넣는다.
/// 2. 재료 맞추기: 목록의 재료 이름(과 `alternatives`)을 [`ingredient_match::best_match_scored`] 로
///    맞춘다(점수가 같으면 앞 품목). 그 재료의 제외 낱말(`not_match`: `돼지고기` ✗ `갈비`)이 들어간 품목은
///    맞춰 보지 않는다([`vetoed`]). 못 먹는 재료에 걸리는 재료(이름이나 맞은 품목)는 쓰지 않는다.
/// 3. 요리마다: 조리 시간이 조건보다 길면(`minutes > max_cook_minutes`) 뺀다. 제목이나 주재료가 못 먹는
///    재료에 걸리면 뺀다. 못 먹는 재료에 매운 음식이 있으면([`avoids_spicy`]) `매운` 태그 요리를 뺀다.
///    주재료가 하나도 냉장고에 없으면 뺀다. 냉장고 재료 전용이면 주재료가 모두 있어야 하고(부재료는 없어도
///    됨), 아니면 주재료 하나까지 모자라도 된다(`missing`) — 단, 첫 번째 주재료(그 요리를 정하는 재료)는
///    냉장고에 있어야 한다(버터만 있다고 오징어버터구이를 권하지 않는다). `assumed_staples`(밥)는 일반
///    요청에서는 있는 것으로 본다. 사용자가 품목을 골랐으면 고른 품목을 쓰는 요리만 남긴다.
/// 4. 점수 = 10 + (있는 주재료 − 1) × 4 + 있는 부재료(최대 4개) × 3 + 임박 재료 점수(쓴 품목 중 임박하고
///    그대로 먹는 재료가 아닌 것의 긴급도 합 ÷ 10, 최대 20 — `prioritize_expiring` 일 때만) + 대표 가정식
///    (`대표` 태그)이면 8 − 조리 시간 ÷ 20 − (Phase 251) 40분을 넘는 시간 ÷ 3(최대 9) − 90분을 넘는 시간 ÷ 10.
/// 5. 순서: 고른 재료를 쓴 수(많은 것 먼저) → 반복 등급([`repeat_rank`]: 새 메뉴 먼저) → 주재료가 모자란
///    요리는 뒤 → 점수 → 정규화한 제목.
/// 6. 앞에서부터 [`DISH_CANDIDATE_LIMIT`]개를 고른다 — 이미 고른 후보와 제목이 겹치거나([`titles_overlap`]:
///    김치찌개 ⊂ 돼지고기김치찌개), 같은 묶음(`family`: 된장국·된장찌개·두부찌개)이거나, 같은 주재료 품목(첫 번째로 맞은 품목)으로 시작하는 후보가 이미
///    [`DISH_SAME_MAIN_MAX`]개거나, 같은 종류가 이미 [`DISH_SAME_TYPE_MAX`]개면 건너뛴다. 그래도 자리가
///    남으면(재료가 적은 냉장고) 뒤의 두 상한 없이 한 번 더 돌아 채운다.
/// 7. 고른 후보를, 5의 앞 세 값이 같은 묶음 안에서 점수순(5의 순서)으로 놓되 바로 앞 후보와 종류가 같으면
///    종류가 다른 다음 후보를 먼저 놓는다 — 찌개만 줄줄이 나오지 않게, 그러면서 점수 높은 요리(불고기·
///    삼겹살구이)가 종류 차례를 기다리느라 뒤로 밀리지 않게.
pub fn dish_candidates(
    inventory: &[InventoryRow],
    opts: &CandidateOptions<'_>,
) -> Vec<DishCandidate> {
    let cat = catalog();
    let avoid = opts.avoid;
    let (selected, rows) = candidate_rows(inventory, opts.selected_item_ids);
    let avoided = |name: &str| avoid.iter().any(|ex| ingredient_match::avoid_hit(ex, name));
    // 빠르게 거르기(결과는 같다): 맞으려면 품목 이름이 재료 이름·동의어·하위 재료와 글자를 하나는 나눠 가져야 한다
    let row_names: Vec<String> = rows.iter().map(|r| r.name.to_lowercase()).collect();
    let normalized: Vec<String> = rows
        .iter()
        .map(|r| ingredient_match::normalize(&r.name).full)
        .collect();
    let no_spicy = avoids_spicy(avoid);
    // 재료 이름 → 맞은 품목의 위치(`rows`), 없거나 못 먹는 재료면 None
    let mut matched: HashMap<&str, Option<usize>> = HashMap::new();
    let mut find = |ingredient: &'static str| -> Option<usize> {
        if let Some(found) = matched.get(ingredient) {
            return *found;
        }
        let mut best: Option<(u8, i64)> = None;
        if !avoided(ingredient) {
            for name in ingredient_names(ingredient) {
                let chars = related_chars(name);
                let found = ingredient_match::best_match_scored(
                    name,
                    rows.iter()
                        .enumerate()
                        .filter(|(i, r)| {
                            row_names[*i].chars().any(|c| chars.contains(&c))
                                && !vetoed(ingredient, &r.name, &normalized[*i])
                        })
                        .map(|(i, r)| (i as i64, r.name.as_str())),
                );
                if let Some(f) = found
                    && best.is_none_or(|b| f.0 > b.0)
                {
                    best = Some(f);
                }
            }
        }
        let index = best
            .map(|(_, i)| i as usize)
            .filter(|i| !avoided(&rows[*i].name));
        matched.insert(ingredient, index);
        index
    };

    // (정렬 키, 후보, 첫 번째로 맞은 주재료 품목 위치, 묶음)
    type Key = (i64, u8, u8, i64, &'static str);
    let mut scored: Vec<(Key, DishCandidate, usize, Option<&'static str>)> = Vec::new();
    for dish in &cat.dishes {
        if opts.max_cook_minutes.is_some_and(|m| dish.minutes > m) {
            continue;
        }
        if avoid.iter().any(|ex| {
            ingredient_match::avoid_hit_title(ex, &dish.title)
                || dish.main.iter().any(|m| ingredient_match::avoid_hit(ex, m))
        }) {
            continue;
        }
        if no_spicy && dish.tags.iter().any(|t| t == DISH_SPICY_TAG) {
            continue;
        }
        let mut used: Vec<usize> = Vec::new();
        let mut main: Vec<String> = Vec::new();
        let mut owned_main: Vec<String> = Vec::new();
        let mut missing: Vec<String> = Vec::new();
        for ingredient in &dish.main {
            match find(ingredient.as_str()) {
                Some(index) => {
                    main.push(ingredient.clone());
                    if !used.contains(&index) {
                        used.push(index);
                        owned_main.push(rows[index].name.clone());
                    }
                }
                None => {
                    if opts.fridge_only || !cat.assumed_staples.contains(ingredient) {
                        missing.push(ingredient.clone());
                    }
                }
            }
        }
        if used.is_empty() || missing.len() > usize::from(!opts.fridge_only) {
            continue;
        }
        // 주재료가 모자라면, 그 요리를 정하는 첫 번째 주재료는 냉장고에 있어야 한다
        if !missing.is_empty() && find(dish.main[0].as_str()).is_none() {
            continue;
        }
        let first_main = used[0];
        let mut owned_optional: Vec<String> = Vec::new();
        for ingredient in &dish.optional {
            if let Some(index) = find(ingredient.as_str())
                && !used.contains(&index)
            {
                used.push(index);
                owned_optional.push(rows[index].name.clone());
            }
        }
        let urgent: i64 = if opts.prioritize_expiring {
            used.iter()
                .map(|i| rows[*i])
                .filter(|r| r.is_expiring() && !r.eat_as_is())
                .map(|r| i64::from(r.urgency().max(1)))
                .sum()
        } else {
            0
        };
        let score = DISH_SCORE_BASE
            + DISH_SCORE_EXTRA_MAIN * (owned_main.len() as i64 - 1)
            + DISH_SCORE_OPTIONAL * owned_optional.len().min(DISH_SCORE_OPTIONAL_MAX) as i64
            + (urgent / 10).min(DISH_SCORE_URGENT_MAX)
            + if dish.tags.iter().any(|t| t == DISH_POPULAR_TAG) {
                DISH_SCORE_POPULAR
            } else {
                0
            }
            // Phase 251: 긴 요리는 더 뺀다
            - dish_minutes_penalty(dish.minutes);
        let uses_selected = used
            .iter()
            .filter(|i| selected.contains(&rows[**i].id))
            .count();
        // 사용자가 품목을 골랐으면 그 품목을 쓰는 요리만 후보다(없으면 후보 없음 — 프롬프트에는 고른 재료
        // 규칙만 남는다)
        if !selected.is_empty() && uses_selected == 0 {
            continue;
        }
        let key: Key = (
            -(uses_selected as i64),
            repeat_rank(&dish.title, opts.history),
            u8::from(!missing.is_empty()),
            -score,
            dish.key.as_str(),
        );
        scored.push((
            key,
            DishCandidate {
                title: dish.title.clone(),
                dish_type: dish.dish_type.clone(),
                minutes: dish.minutes,
                main,
                owned_main,
                owned_optional,
                missing,
                uses_selected,
                score,
            },
            first_main,
            dish.family.as_deref(),
        ));
    }
    scored.sort_by(|a, b| a.0.cmp(&b.0));
    // 6. 앞에서부터 고른다(제목 겹침·같은 주재료·같은 종류 상한)
    let mut picked: Vec<(Key, DishCandidate)> = Vec::new();
    let mut main_counts: HashMap<usize, usize> = HashMap::new();
    let mut type_counts: HashMap<String, usize> = HashMap::new();
    let mut families: Vec<&str> = Vec::new();
    // 첫 바퀴는 상한을 지키고, 자리가 남으면(재료가 적은 냉장고) 둘째 바퀴에서 상한 없이 채운다
    for capped in [true, false] {
        for (key, cand, first_main, family) in &scored {
            if picked.len() >= DISH_CANDIDATE_LIMIT {
                break;
            }
            let over_cap = main_counts.get(first_main).copied().unwrap_or(0) >= DISH_SAME_MAIN_MAX
                || type_counts.get(&cand.dish_type).copied().unwrap_or(0) >= DISH_SAME_TYPE_MAX;
            if picked
                .iter()
                .any(|(other, _)| titles_overlap(key.4, other.4))
                || family.is_some_and(|f| families.contains(&f))
                || (capped && over_cap)
            {
                continue;
            }
            if let Some(f) = family {
                families.push(f);
            }
            *main_counts.entry(*first_main).or_insert(0) += 1;
            *type_counts.entry(cand.dish_type.clone()).or_insert(0) += 1;
            picked.push((*key, cand.clone()));
        }
    }
    picked.sort_by(|a, b| a.0.cmp(&b.0));
    // 7. 묶음(고른 재료 수·반복 등급·모자람) 안에서 점수순을 지키되 같은 종류가 연달아 나오지 않게
    let mut out: Vec<DishCandidate> = Vec::with_capacity(picked.len());
    let mut start = 0;
    while start < picked.len() {
        let tier = |k: &Key| (k.0, k.1, k.2);
        let mut end = start;
        while end < picked.len() && tier(&picked[end].0) == tier(&picked[start].0) {
            end += 1;
        }
        let mut pending: Vec<&DishCandidate> = picked[start..end].iter().map(|(_, c)| c).collect();
        while !pending.is_empty() {
            let last = out.last().map(|c| c.dish_type.clone());
            let pos = pending
                .iter()
                .position(|c| Some(&c.dish_type) != last.as_ref())
                .unwrap_or(0);
            out.push(pending.remove(pos).clone());
        }
        start = end;
    }
    out
}

/// Phase 250 (워커 `dish_catalog.candidates_block`): 후보 한 줄 — `제목(가진 주재료 +사야 하는 재료)` 를
/// 쉼표로 잇는다. 이름은 모두 목록의 말이다(냉장고 품목 이름·사용자 글은 넣지 않는다).
/// [`CANDIDATE_BLOCK_MAX_CHARS`] 를 넘으면 뒤쪽 후보부터 뺀다. 후보가 없으면 빈 글.
pub fn candidates_block(candidates: &[DishCandidate]) -> String {
    let (parts, _titles, has_missing) = shown_candidates(candidates);
    if parts.is_empty() {
        return String::new();
    }
    // Phase 256: 사야 하는 재료가 있는 후보가 하나도 없으면(냉장고 재료 전용은 언제나) '+' 설명을 뺀다
    let head = if has_missing {
        CANDIDATE_BLOCK_HEAD
    } else {
        CANDIDATE_BLOCK_HEAD_OWNED_ONLY
    };
    format!("{head}{}", parts.join(", "))
}

/// Phase 257: 후보 구역에 실제로 실리는 후보 — (`제목(재료)` 조각, 제목, 사야 하는 재료가 있는 후보가 있는지).
/// [`CANDIDATE_BLOCK_MAX_CHARS`] 를 넘으면 뒤쪽 후보부터 뺀다.
fn shown_candidates(candidates: &[DishCandidate]) -> (Vec<String>, Vec<&str>, bool) {
    let mut parts: Vec<String> = Vec::new();
    let mut titles: Vec<&str> = Vec::new();
    let mut has_missing = false;
    let mut size = char_len(CANDIDATE_BLOCK_HEAD);
    for cand in candidates {
        let mut inner = cand.main.join("·");
        let missing = cand.missing.join("·");
        if !missing.is_empty() {
            inner = if inner.is_empty() {
                format!("+{missing}")
            } else {
                format!("{inner} +{missing}")
            };
        }
        let part = format!("{}({inner})", cand.title);
        let extra = char_len(&part) + if parts.is_empty() { 0 } else { 2 };
        if size + extra > CANDIDATE_BLOCK_MAX_CHARS {
            break;
        }
        size += extra;
        has_missing = has_missing || !missing.is_empty();
        parts.push(part);
        titles.push(cand.title.as_str());
    }
    (parts, titles, has_missing)
}

/// Phase 257 (워커 `prompt_candidate_titles`): 후보 구역에 실제로 실린 후보의 제목(실린 순서, 같은 제목은 한 번).
/// 모두 실제 요리 목록의 제목이다(사용자 글이 아니다).
pub fn prompt_candidate_titles(candidates: &[DishCandidate]) -> Vec<&str> {
    let mut out: Vec<&str> = Vec::new();
    for title in shown_candidates(candidates).1 {
        if !out.contains(&title) {
            out.push(title);
        }
    }
    out
}

/// Phase 257 (워커 `catalog_choice_titles`): 응답 형식의 `catalog_title` 에 넣을 후보 제목. 프롬프트에 보인
/// 후보가 [`CATALOG_CHOICE_MIN`] 개보다 적으면 빈 목록(칸을 넣지 않는다).
pub fn catalog_choice_titles(candidates: &[DishCandidate]) -> Vec<&str> {
    let titles = prompt_candidate_titles(candidates);
    if titles.len() >= CATALOG_CHOICE_MIN {
        titles
    } else {
        Vec::new()
    }
}

/// Phase 257 (워커 `catalog_pick_plausible`): 모델이 적은 재료로 보아 그 후보를 고른 것이 맞는지 — 후보의
/// 주재료(프롬프트에 보인 것: 가진 주재료 `main` + 사야 하는 주재료 `missing`, 목록의 이름) 가운데 하나라도
/// 메뉴의 보유 재료·부족 재료 이름 가운데 하나와 맞아야 한다([`ingredient_matches`] — 다른 이름·제외 낱말
/// 포함, `국산 돼지고기 앞다리살`·`순두부 1봉` 같은 꾸밈말·분량이 붙어도 맞는다). 재료를 하나도 적지 않은
/// 메뉴는 맞지 않는 것으로 본다. 지어낸 요리의 재료를 적고 칸만 후보로 고른 메뉴에 후보 제목을 붙이지 않기
/// 위한 검사다.
pub fn catalog_pick_plausible(cand: &DishCandidate, menu: &RecommendedMenu) -> bool {
    let names: Vec<&str> = menu
        .available_ingredients
        .iter()
        .map(|a| a.name.as_str())
        .chain(menu.missing_ingredients.iter().map(|m| m.name.as_str()))
        .collect();
    cand.main
        .iter()
        .chain(cand.missing.iter())
        .any(|main| names.iter().any(|name| ingredient_matches(main, name)))
}

/// Phase 257 (워커 `apply_catalog_choice`): 모델이 고른 `catalog_title` 을 제목에 반영한다. 제목 검사·표기
/// 맞춤보다 먼저 부른다. 돌려주는 값: (후보에서 고른 메뉴 수, 후보 밖 메뉴 수).
///
/// - `catalog_title` 이 `titles`(이 요청의 응답 형식에 넣은 후보) 가운데 하나고(공백만 다른 것 포함) 메뉴의
///   재료가 그 후보와 맞으면([`catalog_pick_plausible`] — `candidates` 에서 그 제목의 후보를 찾는다) 제목을 그
///   후보 제목으로 바꾼다 — 모델이 쓴 `title` 은 쓰지 않는다.
/// - `후보에 없음`·없는 값·목록에 없는 값(형식을 지키지 않은 응답)·재료가 그 후보와 맞지 않는 값이면 모델의
///   제목을 그대로 두고, 뒤의 검사(실제로 없는 요리 이름·순서·대신 채우기)가 전과 같이 본다.
/// - 같은 후보를 두 번 고르면 처음 것이 그 후보다. 뒤의 것은 모델이 쓴 제목이 그 후보 제목과 다르고 겹치지도
///   않으면([`titles_overlap`] — 정규화한 제목) 후보 밖 메뉴로 남기고(제목 그대로), 아니면 뺀다.
/// - `catalog_title` 은 언제나 비운다(저장·응답에 싣지 않는다). `titles` 가 비면(칸을 요구하지 않은 요청) 값을
///   보지 않고 비우기만 하며 수는 모두 0 이다.
pub fn apply_catalog_choice(
    output: &mut AgentOutput,
    titles: &[&str],
    candidates: &[DishCandidate],
) -> (usize, usize) {
    let squeeze = |s: &str| s.split_whitespace().collect::<String>();
    let keys: Vec<String> = titles.iter().map(|t| squeeze(t)).collect();
    let (mut picked, mut not_in_list) = (0usize, 0usize);
    let mut seen: Vec<usize> = Vec::new();
    let mut menus: Vec<RecommendedMenu> = Vec::with_capacity(output.menus.len());
    for mut menu in std::mem::take(&mut output.menus) {
        let choice = menu
            .catalog_title
            .take()
            .map(|raw| squeeze(&raw))
            .and_then(|key| keys.iter().position(|k| *k == key))
            .filter(|index| {
                candidates
                    .iter()
                    .find(|c| c.title == titles[*index])
                    .is_some_and(|c| catalog_pick_plausible(c, &menu))
            });
        match choice {
            Some(index) if seen.contains(&index) => {
                // 처음 고른 메뉴의 제목은 후보 제목으로 바뀌어 있다
                let picked_key = normalize_title(titles[index]);
                let own = normalize_title(&menu.title);
                if own.is_empty() || own == picked_key || titles_overlap(&own, &picked_key) {
                    continue;
                }
                not_in_list += 1;
            }
            Some(index) => {
                seen.push(index);
                picked += 1;
                menu.title = titles[index].to_string();
            }
            None if !titles.is_empty() => not_in_list += 1,
            None => {}
        }
        menus.push(menu);
    }
    output.menus = menus;
    (picked, not_in_list)
}

/// Phase 251: 모델이 낸 메뉴가 모두 실제로 없는 요리 이름에 걸렸을 때, 실제 요리 목록의 후보로 대신 만드는
/// 메뉴 수 (워커 `menu_graph` 의 같은 이름 상수와 같은 값).
pub const CATALOG_FALLBACK_MAX_MENUS: usize = 2;
/// Phase 251: 대신 골랐다는 안내 문구(다른 안내와 같이 `fallback_notice` 로 합쳐져 나간다).
pub const CATALOG_FALLBACK_NOTICE: &str =
    "AI가 알맞은 요리를 찾지 못해, 냉장고 재료로 만들 수 있는 요리를 대신 골랐어요.";
/// Phase 251: 대신 만든 메뉴의 요약 문장 — 머리말 + 가진 주재료의 목록 이름(쉼표) + 꼬리말.
pub const CATALOG_FALLBACK_SUMMARY_HEAD: &str = "냉장고에 있는 재료(";
pub const CATALOG_FALLBACK_SUMMARY_TAIL: &str =
    ")로 만들 수 있는 요리예요. 만드는 법은 레시피 링크에서 확인해 주세요.";
/// Phase 251: 대신 만든 메뉴의 레시피 출처([`crate::ai::agent::apply_no_search_links`] 와 같은 글).
pub const CATALOG_FALLBACK_RECIPE_SOURCE: &str = "만개의레시피 검색";
/// Phase 251: 대신 만든 메뉴의 보유 재료 필요량(스키마 기본값 — 분량은 지어내지 않는다).
pub const CATALOG_FALLBACK_AMOUNT: &str = "적당량";

/// Phase 251 (워커 `menu_graph.is_catalog_fallback_menu`): [`catalog_fallback_menu`] 가 만든 메뉴인지 —
/// 요약이 정해진 머리말·꼬리말이고 레시피 출처가 정해진 글이다. 이유 줄에서 `냉장고 재료만`을 빼는 데 쓴다
/// (워커가 만든 메뉴를 여기서 다시 계산할 때도 같은 결과).
pub fn is_catalog_fallback_menu(menu: &RecommendedMenu) -> bool {
    menu.recipe_source == CATALOG_FALLBACK_RECIPE_SOURCE
        && menu.summary.starts_with(CATALOG_FALLBACK_SUMMARY_HEAD)
        && menu.summary.ends_with(CATALOG_FALLBACK_SUMMARY_TAIL)
}

/// Phase 251 (워커 `menu_graph.catalog_fallback_avoided`): 대신 만드는 메뉴는 모델이 조리법을 다시 보지
/// 않으므로, 못 먹는 재료([`ingredient_match::avoid_hit`] — 가공품 포함: 돼지고기 → 햄·베이컨)가 그 요리의
/// 제목·주재료·**부재료** 어느 하나에라도 걸리면 `true`(부재료가 냉장고에 없어도 — 김밥의 계란). 못 먹는
/// 재료에 매운 음식이 있으면 `매운` 태그 요리도 `true`.
pub fn catalog_fallback_avoided(dish: &Dish, avoid: &[String]) -> bool {
    if avoid.is_empty() {
        return false;
    }
    if avoids_spicy(avoid) && dish.tags.iter().any(|t| t == DISH_SPICY_TAG) {
        return true;
    }
    avoid.iter().any(|ex| {
        ingredient_match::avoid_hit_title(ex, &dish.title)
            || dish
                .main
                .iter()
                .chain(dish.optional.iter())
                .any(|name| ingredient_match::avoid_hit(ex, name))
    })
}

/// Phase 251 (워커 `menu_graph.catalog_fallback_menu`): 실제 요리 목록의 후보 하나로 메뉴를 만든다.
/// 실제로 아는 것만 채운다 — 조리 순서·분량·가격은 지어내지 않는다.
///
/// - 주재료가 모두 냉장고에 있는 후보만(`missing` 없음, 목록의 주재료 수 = 맞은 주재료 수 — 일반 요청에서
///   있다고 치는 `밥`도 실제로 있어야 한다). 아니면 `None`.
/// - 제목·조리 시간 = 목록 값, 종류 = 제목 분류, 난이도 = 스키마 기본값(`보통`).
/// - 요약 = 정해진 문장 + 가진 주재료의 목록 이름.
/// - 보유 재료 = 후보에 맞은 냉장고 품목(주재료, 부재료 순) — 이름은 품목 이름, 필요량은 `적당량`(검증 단계의
///   기본값), 품목 번호·보유량·남은 일수는 품목 값.
/// - 못 먹는 재료(`avoid`)가 그 요리의 제목·주재료·부재료에 걸리면 `None`([`catalog_fallback_avoided`] —
///   부재료가 냉장고에 없어도).
/// - 부족 재료·양념 = 없음. 레시피 = 만개의레시피 검색 링크. 유튜브 = 없음.
/// - 고른 재료·임박 재료·이유 줄은 검증·정책 단계와 같은 계산. 단, 이유 줄에 `냉장고 재료만`은 넣지 않는다
///   (양념·부재료를 적지 않은 메뉴라 그렇게 말할 수 없다 — [`is_catalog_fallback_menu`]).
/// - 만든 메뉴가 실제로 없는 요리 이름 검사에 걸리면(생기지 않아야 한다) `None`.
pub fn catalog_fallback_menu(
    cand: &DishCandidate,
    inventory: &[InventoryRow],
    selected_item_ids: &[i64],
    avoid: &[String],
) -> Option<RecommendedMenu> {
    let cat = catalog();
    let dish = &cat.dishes[*cat.by_key.get(&normalize_title(&cand.title))?];
    if !cand.missing.is_empty() || cand.main.len() != dish.main.len() {
        return None;
    }
    if catalog_fallback_avoided(dish, avoid) {
        return None;
    }
    let (selected, rows) = candidate_rows(inventory, selected_item_ids);
    let mut used: Vec<&InventoryRow> = Vec::new();
    for name in cand.owned_main.iter().chain(&cand.owned_optional) {
        // 후보를 고를 때와 같은 목록에서 같은 이름의 첫 품목(점수가 같으면 앞 품목이 맞았다)
        let row = rows.iter().find(|r| r.name == *name)?;
        if used.iter().all(|u| u.id != row.id) {
            used.push(row);
        }
    }
    if used.is_empty() {
        return None;
    }
    let expiring: Vec<String> = used
        .iter()
        .filter(|r| r.is_expiring())
        .map(|r| r.name.clone())
        .collect();
    let mut menu = RecommendedMenu {
        cook_minutes: Some(dish.minutes),
        recipe_url: Some(recipe_search_link(&dish.title)),
        recipe_source: CATALOG_FALLBACK_RECIPE_SOURCE.into(),
        available_ingredients: used
            .iter()
            .map(|r| matched_ingredient(&r.name, CATALOG_FALLBACK_AMOUNT, r))
            .collect(),
        used_selected_items: selected
            .iter()
            .filter_map(|id| used.iter().find(|r| r.id == *id).map(|r| r.name.clone()))
            .collect(),
        expiring_used_count: Some(expiring.len() as i64),
        used_expiring_items: expiring,
        dish_type: Some(ingredient_match::classify_dish_type(&dish.title).to_string()),
        ..RecommendedMenu::new(
            &dish.title,
            &format!(
                "{CATALOG_FALLBACK_SUMMARY_HEAD}{}{CATALOG_FALLBACK_SUMMARY_TAIL}",
                cand.main.join(", ")
            ),
        )
    };
    if unreal_menu_reason(&menu, inventory, selected_item_ids).is_some() {
        return None;
    }
    menu.reason_line = build_reason_line(&menu, inventory);
    Some(menu)
}

/// Phase 251: [`repeat_rank`] 의 `별로예요` 등급 — 대신 만드는 메뉴에서 뺀다.
pub const REPEAT_RANK_DISLIKED: u8 = 3;

/// Phase 251 (워커 `menu_graph.catalog_fallback_menus`): 후보 순서대로, 주재료가 모두 있는 후보로 메뉴를
/// [`CATALOG_FALLBACK_MAX_MENUS`]개까지 만든다. 둘째부터는 이미 고른 메뉴와 종류가 다른 후보를 먼저 찾고,
/// 없으면 다음 후보를 쓴다. 만들 수 있는 후보가 없으면 빈 목록.
///
/// - 못 먹는 재료(`avoid`)가 제목·주재료·부재료에 걸리는 요리는 만들지 않는다.
/// - `별로예요`를 준 메뉴([`repeat_rank`] 3)는 만들지 않는다 — 그것뿐이면 빈 목록(Phase 249 대로).
/// - 최근에 추천했거나(1) 요리한(2) 메뉴는 새 메뉴(0)가 하나라도 있으면 쓰지 않는다.
pub fn catalog_fallback_menus(
    candidates: &[DishCandidate],
    inventory: &[InventoryRow],
    selected_item_ids: &[i64],
    avoid: &[String],
    history: &MenuHistory,
) -> Vec<RecommendedMenu> {
    let mut built: Vec<(u8, RecommendedMenu)> = Vec::new();
    for cand in candidates {
        let rank = repeat_rank(&cand.title, history);
        if rank >= REPEAT_RANK_DISLIKED {
            continue;
        }
        if let Some(menu) = catalog_fallback_menu(cand, inventory, selected_item_ids, avoid) {
            built.push((rank, menu));
        }
    }
    let any_fresh = built.iter().any(|(rank, _)| *rank == 0);
    let mut pool: Vec<RecommendedMenu> = built
        .into_iter()
        .filter(|(rank, _)| !any_fresh || *rank == 0)
        .map(|(_, menu)| menu)
        .collect();
    let mut picked: Vec<RecommendedMenu> = Vec::new();
    while !pool.is_empty() && picked.len() < CATALOG_FALLBACK_MAX_MENUS {
        let pos = pool
            .iter()
            .position(|m| picked.iter().all(|p| p.dish_type != m.dish_type))
            .unwrap_or(0);
        picked.push(pool.remove(pos));
    }
    picked
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn dish_catalog_files_are_identical() {
        // 워커(`legacy/fastapi-server`)가 같은 표를 쓴다. 두 파일이 달라지면 추천 후보가 서로 달라진다.
        let worker = std::path::Path::new(env!("CARGO_MANIFEST_DIR"))
            .join("../legacy/fastapi-server/app/services/dish_catalog.json");
        let text = std::fs::read_to_string(&worker)
            .unwrap_or_else(|e| panic!("{} 을(를) 읽지 못했습니다: {e}", worker.display()));
        assert_eq!(text, DISH_CATALOG_JSON);
    }

    #[test]
    fn catalog_loads_and_keys_are_unique() {
        let cat = catalog();
        assert!(cat.dishes.len() >= 250, "{}", cat.dishes.len());
        let names: usize = cat.dishes.iter().map(|d| 1 + d.aliases.len()).sum();
        // 제목·다른 이름은 정규화 기준으로 서로 겹치지 않는다
        assert_eq!(cat.by_key.len(), names);
        assert_eq!(cat.keys_by_length.len(), names);
    }
}
