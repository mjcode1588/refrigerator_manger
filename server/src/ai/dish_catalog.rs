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
use crate::ai::schema::{AgentOutput, MissingIngredient, RecommendedMenu};

/// 실제 요리 목록 원문 (`legacy/fastapi-server/app/services/dish_catalog.json` 과 같아야 함).
pub const DISH_CATALOG_JSON: &str = include_str!("dish_catalog.json");

/// 프롬프트 규칙 한 줄 (워커 `dish_catalog.CANDIDATE_PROMPT_RULE` 과 글자 하나까지 같다).
/// Phase 256: 후보는 규칙 줄이 아니라 재고 바로 뒤의 독립 구역이다. 이 규칙은 "후보에서 고른다"만 말하고,
/// 후보 밖 요리는 조건에 맞는 후보가 2개보다 적을 때만 허용한다.
pub const CANDIDATE_PROMPT_RULE: &str = "- 메뉴는 '실제 요리 후보'에서 고르세요. 요청 조건(원하는 스타일·못 먹는 재료·조리 시간)에 맞는 후보가 2개보다 적을 때만 후보 밖에서 누구나 아는 흔한 요리를 그 평범한 이름으로 보충합니다.";
/// Phase 267: 후보만 고르게 하는 요청([`candidates_only`])의 같은 규칙 — 후보 밖에서 보충한다는 말이 없다
/// (그 말이 지어낸 요리의 빌미였다). 모자라면 서버가 후보로 채운다.
pub const CANDIDATE_PROMPT_RULE_STRICT: &str = "- 메뉴는 '실제 요리 후보'에서만 고르세요.";
/// 후보 줄의 머리말 (워커 `dish_catalog.CANDIDATE_BLOCK_HEAD` 와 같은 글).
/// Phase 267: 후보 줄에 조리 시간과 가진 부재료도 적는다(모델이 그럴듯한 재료를 적게).
pub const CANDIDATE_BLOCK_HEAD: &str = "실제 요리 후보(냉장고 재료와 맞는 흔한 요리. [ ] 안은 조리 시간, 괄호 안은 가진 주재료, '부재료:' 뒤는 가진 부재료, '+' 뒤는 사야 하는 재료): ";
/// Phase 256: 사야 하는 재료가 있는 후보가 없을 때의 머리말('+' 설명 없음).
pub const CANDIDATE_BLOCK_HEAD_OWNED_ONLY: &str = "실제 요리 후보(냉장고 재료와 맞는 흔한 요리. [ ] 안은 조리 시간, 괄호 안은 가진 주재료, '부재료:' 뒤는 가진 부재료): ";
/// Phase 267: 후보 줄의 조각 — `제목[20분](주재료 | 부재료: 달걀·대파)`.
pub const CANDIDATE_MINUTES_UNIT: &str = "분";
pub const CANDIDATE_OPTIONAL_HEAD: &str = " | 부재료: ";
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
/// Phase 267: 후보만 고르게 하는 요청([`candidates_only`]) — 응답 형식의 `catalog_title` 에 `후보에 없음` 값이
/// 없고, 설명·규칙 줄에도 그 말이 없다.
pub const CATALOG_TITLE_DESCRIPTION_STRICT: &str = "'실제 요리 후보'에서 고른 요리의 이름.";
pub const CATALOG_CHOICE_PROMPT_RULE_STRICT: &str =
    "- 각 메뉴의 catalog_title에는 고른 후보의 이름을 그대로 넣습니다.";
/// Phase 267: 후보만 고르게 하는 데 필요한 보인 후보 수.
pub const CANDIDATES_ONLY_MIN: usize = 4;
/// Phase 267: 실제 요리 목록의 후보로 모자란 자리만 채웠을 때의 안내 문구(워커
/// `dish_catalog.CATALOG_PARTIAL_FILL_NOTICE`).
pub const CATALOG_PARTIAL_FILL_NOTICE: &str =
    "알맞은 요리가 부족해, 냉장고 재료로 만들 수 있는 요리를 하나 더 골랐어요.";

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
/// Phase 267: 4 → 3 (부재료가 많이 맞는 곁들임 요리가 주재료 요리를 앞서지 않게).
pub const DISH_SCORE_OPTIONAL_MAX: usize = 3;
/// Phase 267: 첫 주재료가 고기·생선·해산물(품목 분류 [`DISH_PROTEIN_CATEGORY`] 이거나 목록의 `protein` 재료)
/// 이면 더하는 점수 — 끼니가 되는 요리를 앞에 둔다.
/// Phase 267 보완: 6 → 4 (대표 가정식 점수를 올리면서 같이 낮췄다).
pub const DISH_SCORE_PROTEIN: i64 = 4;
pub const DISH_PROTEIN_CATEGORY: &str = "MEAT_FISH";
/// Phase 267: 가진 주재료 가운데 유통기한이 오늘·내일([`DISH_URGENT_MAIN_DAYS`] 일 이하)인 품목이 있으면
/// 더하는 점수. 임박 재료 점수는 주재료 품목만 센다(부재료로 조금 쓰는 것은 세지 않는다).
pub const DISH_SCORE_URGENT_MAIN: i64 = 6;
pub const DISH_URGENT_MAIN_DAYS: i64 = 1;
/// Phase 267: 곁들이는 반찬([`DISH_SIDE_TAG`] 태그)은, 반찬이 아닌 후보가 [`DISH_SIDE_MIN_OTHERS`] 개 이상이면
/// 이만큼 점수를 뺀다.
pub const DISH_SIDE_TAG: &str = "반찬";
pub const DISH_SCORE_SIDE_PENALTY: i64 = 6;
pub const DISH_SIDE_MIN_OTHERS: usize = 5;
/// 점수: 임박 재료 점수(긴급도 합 ÷ 10)의 상한.
pub const DISH_SCORE_URGENT_MAX: i64 = 20;
/// 점수: 대표 가정식([`DISH_POPULAR_TAG`])이면 더하는 값.
/// Phase 267 보완: 8 → 12 (김치볶음밥·떡국·카레라이스 같은 대표 가정식이 부재료만 많이 맞는 요리 뒤로 밀려
/// 후보 12개에 들지 못했다).
pub const DISH_SCORE_POPULAR: i64 = 12;
pub const DISH_POPULAR_TAG: &str = "대표";
/// Phase 267 보완: 조리 시간이 [`DISH_SLOW_MINUTES`] 분 이상인 요리는 이만큼 더 뺀다 — 사용자가 조리 시간
/// 조건을 그 이상으로 직접 주었을 때(`max_cook_minutes >= DISH_SLOW_MINUTES`)는 빼지 않는다.
pub const DISH_SLOW_MINUTES: i64 = 40;
pub const DISH_SCORE_SLOW_PENALTY: i64 = 4;
/// Phase 267 보완: 원하는 스타일 글에 맞는 요리([`style_match_count`])에 맞은 줄마다 더하는 점수
/// ([`DISH_STYLE_MAX_MATCHES`] 줄까지) — 거르지 않고 앞에 둔다.
pub const DISH_SCORE_STYLE: i64 = 10;
pub const DISH_STYLE_MAX_MATCHES: usize = 2;
/// Phase 267 보완: 후보에 넣는 고기·생선 요리의 최소 수(그런 요리가 있을 때) — 점수순으로 고른 후보에 이보다
/// 적으면 고기·생선 요리를 이 수까지 먼저 고른다.
pub const DISH_PROTEIN_MIN: usize = 3;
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
/// Phase 267: 같은 주재료 상한까지 풀어서 채우는 후보 수 — 상한을 지킨 후보가 이보다 적을 때만(계란·김치뿐인
/// 냉장고) 그 수까지 채운다.
pub const DISH_UNCAPPED_MIN: usize = 6;
/// Phase 267: 가운데 낀 낱말 하나를 빼고 보는([`in_catalog`] 셋째 단계) 제목의 낱말 수.
pub const IN_CATALOG_MIDDLE_MIN_WORDS: usize = 3;
pub const IN_CATALOG_MIDDLE_MAX_WORDS: usize = 6;
/// Phase 267: 자리를 옮겨 보는([`in_catalog`] 마지막 단계) 재료 낱말의 최소 글자 수.
pub const IN_CATALOG_MOVE_MIN_CHARS: usize = 2;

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
    /// Phase 267: 품목 이름에 이 말이 들어 있으면 이 요리의 주재료로 보지 않는다(불고기 ✗ 다짐육).
    #[serde(default)]
    pub cut_not: Vec<String>,
    /// Phase 267: 점수가 같으면 이 말이 들어간 품목을 먼저 맞춘다(불고기 ← 불고기용).
    #[serde(default)]
    pub cut_prefer: Vec<String>,
    /// Phase 267: 고기·생선 주재료(`protein`)로 맞추는 품목 이름에 이 말 가운데 하나가 있어야 한다
    /// (동그랑땡·떡갈비 ← 다짐육 — 통삼겹·앞다리살은 아니다).
    #[serde(default)]
    pub cut_need: Vec<String>,
}

/// Phase 267 (워커 `StyleKeyword`): 원하는 스타일 글의 낱말 → 그 스타일에 맞는 요리. `words` 가운데 하나가
/// 글(공백을 뺀 소문자)에 들어 있고 `unless` 는 하나도 없으면 이 줄이 켜진다. 요리는 `types`(종류)·`tags`·
/// `title`(제목에 든 말)·`main`(주재료)·`max_minutes`(조리 시간 이하) 가운데 하나라도 맞고 `not_tags` 의 태그가
/// 없으면 맞는다(조건이 `not_tags` 뿐이면 그 태그가 없는 요리 모두).
#[derive(Debug, Deserialize)]
pub struct StyleKeyword {
    pub words: Vec<String>,
    #[serde(default)]
    pub unless: Vec<String>,
    #[serde(default)]
    pub types: Vec<String>,
    #[serde(default)]
    pub tags: Vec<String>,
    #[serde(default)]
    pub title: Vec<String>,
    #[serde(default)]
    pub main: Vec<String>,
    #[serde(default)]
    pub max_minutes: Option<i64>,
    #[serde(default)]
    pub not_tags: Vec<String>,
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
    // Phase 267
    #[serde(default)]
    family_max: Vec<(String, usize)>,
    #[serde(default)]
    protein: Vec<String>,
    #[serde(default)]
    prepared: Vec<(String, String)>,
    #[serde(default)]
    prepared_words: Vec<String>,
    #[serde(default)]
    prepared_not: Vec<String>,
    #[serde(default)]
    made_prefixes: Vec<String>,
    #[serde(default)]
    known_dishes: Vec<String>,
    #[serde(default)]
    prepared_not_suffixes: Vec<String>,
    #[serde(default)]
    prepared_not_after: Vec<String>,
    #[serde(default)]
    variant_addins: Vec<(String, Vec<String>)>,
    #[serde(default)]
    style_negations: Vec<String>,
    #[serde(default)]
    style_keywords: Vec<StyleKeyword>,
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
    /// Phase 267: (묶음 이름, 후보에 넣는 최대 수) — 없으면 1.
    pub family_max: Vec<(String, usize)>,
    /// Phase 267: 고기·생선·해산물 재료(첫 주재료가 이 재료면 후보 점수를 더한다).
    pub protein: Vec<String>,
    /// Phase 267: (품목 이름에 들어 있는 말, 요리 위치) — 익히기만 하면 되는 제품.
    pub prepared: Vec<(String, usize)>,
    /// Phase 267: 이 말을 뺀 품목 이름이 요리 제목·다른 이름과 같으면 그 요리의 제품이다(밀키트).
    pub prepared_words: Vec<String>,
    /// Phase 267: 이 말이 들어간 품목은 제품으로 보지 않는다(소스·가루).
    pub prepared_not: Vec<String>,
    /// Phase 267: 이미 만든 요리인지 볼 때 품목 이름 앞에서 떼는 말(남은).
    pub made_prefixes: Vec<String>,
    /// Phase 267: 이름만 둔 실제 요리 — 원래 이름과 정규화한 제목.
    pub known_dishes: Vec<String>,
    pub known_keys: Vec<String>,
    /// Phase 267: 품목 이름이 이 말로 끝나면 제품이 아니다(`불고기 양념`), 제품 낱말 바로 뒤에 이 말이 오면 그
    /// 제품이 아니다(`떡갈비맛 소시지`).
    pub prepared_not_suffixes: Vec<String>,
    pub prepared_not_after: Vec<String>,
    /// Phase 267: (재료 낱말, 요리 종류들) — 그 종류의 요리에 더 넣어도 같은 요리로 보는 재료(`치즈` 라면·
    /// `김치` 칼국수 — `치즈` 미역국은 아니다).
    pub variant_addins: Vec<(String, Vec<String>)>,
    /// Phase 267: 붙여 쓴 제목에서 하나를 빼거나 옮겨 보는 재료 낱말 — 목록의 재료 이름·다른 이름·
    /// `variant_addins` 의 낱말. 한 글자 낱말은 재료 이름(`무`·`김`·`굴`)과 `variant_addins` 만. 긴 낱말부터
    /// (같으면 글자순).
    pub variant_words: Vec<String>,
    /// Phase 267: 스타일 글에 이 말이 있으면(빼고·말고·싫) 어느 줄도 켜지 않는다.
    pub style_negations: Vec<String>,
    /// Phase 267: 원하는 스타일 글의 낱말 → 그 스타일에 맞는 요리(후보 점수에 더한다).
    pub style_keywords: Vec<StyleKeyword>,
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
    // Phase 267
    let prepared: Vec<(String, usize)> = raw
        .prepared
        .into_iter()
        .map(|(word, title)| {
            let index = *by_key
                .get(&normalize_title(&title))
                .unwrap_or_else(|| panic!("dish_catalog.json prepared: unknown dish {title}"));
            (word, index)
        })
        .collect();
    let known_keys: Vec<String> = raw
        .known_dishes
        .iter()
        .map(|t| normalize_title(t))
        .collect();
    // Phase 267: 붙여 쓴 제목에서 빼 보는 재료 낱말(재료 이름·두 글자 이상의 다른 이름·더 넣는 재료)
    let mut variant_words: Vec<String> = raw.ingredients.clone();
    variant_words.extend(raw.variant_addins.iter().map(|(word, _)| word.clone()));
    for (_, alts) in &raw.alternatives {
        variant_words.extend(alts.iter().filter(|alt| char_len(alt) >= 2).cloned());
    }
    variant_words.sort_by(|a, b| char_len(b).cmp(&char_len(a)).then_with(|| a.cmp(b)));
    variant_words.dedup();
    DishCatalog {
        dishes,
        by_key,
        keys_by_length,
        assumed_staples: raw.assumed_staples,
        alternatives: raw.alternatives,
        not_match: raw.not_match,
        title_modifiers: raw.title_modifiers,
        ingredients: raw.ingredients,
        family_max: raw.family_max,
        protein: raw.protein,
        prepared,
        prepared_words: raw.prepared_words,
        prepared_not: raw.prepared_not,
        made_prefixes: raw.made_prefixes,
        known_dishes: raw.known_dishes,
        known_keys,
        prepared_not_suffixes: raw.prepared_not_suffixes,
        prepared_not_after: raw.prepared_not_after,
        variant_addins: raw.variant_addins,
        variant_words,
        style_negations: raw.style_negations,
        style_keywords: raw.style_keywords,
    }
});

/// 실제 요리 목록 (처음 쓸 때 한 번 읽는다).
pub fn catalog() -> &'static DishCatalog {
    &CATALOG
}

fn char_len(s: &str) -> usize {
    s.chars().count()
}

/// Phase 267 (워커 `family_limit`): 그 묶음에서 후보에 넣는 최대 수(`family_max`, 없으면 1).
pub fn family_limit(family: Option<&str>) -> usize {
    family
        .and_then(|f| catalog().family_max.iter().find(|(name, _)| name == f))
        .map_or(1, |(_, limit)| (*limit).max(1))
}

/// Phase 267 (워커 `prepared_dish_index`): 냉장고 품목이 익히기만 하면 되는 제품이면 그 요리의 위치, 아니면
/// `None`. 품목 이름에서 글자·숫자만 남긴 말([`normalize_title`])에 (가) `prepared` 의 말이 들어 있거나
/// (`양념 불고기` → 불고기, `떡갈비`), (나) `prepared_words`(밀키트)가 들어 있고 그 말을 뺀 나머지가 요리
/// 제목·다른 이름과 같으면(`닭갈비 밀키트` → 닭갈비) 그 요리다. `prepared_not`(소스·가루·과자·라면·만두·
/// 볶음밥·버거·피자)이 들어간 품목, `prepared_not_suffixes`(양념)로 끝나는 품목(`불고기 양념` — `양념 불고기` 는
/// 제품)은 아니다. 제품 낱말 바로 뒤에 `prepared_not_after`(맛)가 오면 그 낱말은 건너뛴다(`떡갈비맛 소시지`).
pub fn prepared_dish_index(name: &str) -> Option<usize> {
    let cat = catalog();
    let key = normalize_title(name);
    if key.is_empty()
        || cat.prepared_not.iter().any(|w| key.contains(w.as_str()))
        || cat
            .prepared_not_suffixes
            .iter()
            .any(|w| key.ends_with(w.as_str()))
    {
        return None;
    }
    for (word, index) in &cat.prepared {
        let Some(start) = key.find(word.as_str()) else {
            continue;
        };
        let tail = &key[start + word.len()..];
        if cat
            .prepared_not_after
            .iter()
            .any(|w| tail.starts_with(w.as_str()))
        {
            continue;
        }
        return Some(*index);
    }
    cat.prepared_words
        .iter()
        .filter(|w| key.contains(w.as_str()))
        .find_map(|w| cat.by_key.get(&key.replace(w.as_str(), "")).copied())
}

/// Phase 267 (워커 `made_prefixed`): 품목 이름이 `made_prefixes`(남은·먹다남은)로 시작하고 그 뒤의 이름이 요리
/// 제목·다른 이름과 같은지(`남은 카레`·`남은 불고기`) — 이미 만든 요리라 다른 요리의 날재료로 맞추지 않는다
/// (`남은 치킨`·`남은 밥` 은 요리 제목이 아니라 재료로 쓴다).
pub fn made_prefixed(name: &str) -> bool {
    let cat = catalog();
    let key = normalize_title(name);
    cat.made_prefixes.iter().any(|prefix| {
        key.strip_prefix(prefix.as_str())
            .is_some_and(|rest| !rest.is_empty() && cat.by_key.contains_key(rest))
    })
}

/// Phase 267 (워커 `style_entries`): 원하는 스타일 글에서 켜진 `style_keywords` 줄(표의 순서). 글은 소문자로
/// 바꾸고 공백을 모두 뺀 뒤 낱말이 들어 있는지만 본다(글 자체는 어디에도 싣지 않는다). 글이 없거나 맞는 낱말이
/// 없으면 빈 목록. 글에 `style_negations`(빼고·말고·싫)의 말이 있으면 무엇을 빼 달라는 글일 수 있어 빈 목록이다
/// (점수를 더하지 않을 뿐, 글은 모델이 읽는다).
pub fn style_entries(style_preference: Option<&str>) -> Vec<&'static StyleKeyword> {
    let cat = catalog();
    let text: String = style_preference
        .unwrap_or("")
        .to_lowercase()
        .split_whitespace()
        .collect();
    if text.is_empty()
        || cat
            .style_negations
            .iter()
            .any(|w| text.contains(w.as_str()))
    {
        return Vec::new();
    }
    cat.style_keywords
        .iter()
        .filter(|entry| {
            entry.words.iter().any(|w| text.contains(w.as_str()))
                && !entry.unless.iter().any(|w| text.contains(w.as_str()))
        })
        .collect()
}

/// Phase 267 (워커 `style_matches`): 요리가 그 스타일 줄에 맞는지([`StyleKeyword`] 설명).
pub fn style_matches(entry: &StyleKeyword, dish: &Dish) -> bool {
    if entry.not_tags.iter().any(|tag| dish.tags.contains(tag)) {
        return false;
    }
    let conditions = !entry.types.is_empty()
        || !entry.tags.is_empty()
        || !entry.title.is_empty()
        || !entry.main.is_empty()
        || entry.max_minutes.is_some();
    if !conditions {
        return !entry.not_tags.is_empty();
    }
    entry.types.contains(&dish.dish_type)
        || entry.tags.iter().any(|tag| dish.tags.contains(tag))
        || entry
            .title
            .iter()
            .any(|word| dish.title.contains(word.as_str()))
        || dish.main.iter().any(|m| entry.main.contains(m))
        || entry.max_minutes.is_some_and(|m| dish.minutes <= m)
}

/// Phase 267 (워커 `style_match_count`): 켜진 스타일 줄 가운데 그 요리가 맞는 줄의 수.
pub fn style_match_count(entries: &[&StyleKeyword], dish: &Dish) -> usize {
    entries
        .iter()
        .filter(|entry| style_matches(entry, dish))
        .count()
}

/// Phase 267 (워커 `made_dish_index`): 냉장고 품목 이름이 요리 제목·다른 이름과 같으면(앞의 `made_prefixes` —
/// `남은` — 는 떼고 본다) 그 요리의 위치. 이미 만들어 둔 요리(`계란말이`·`된장찌개`)라 같은 요리를 후보로
/// 권하지 않는 데 쓴다.
pub fn made_dish_index(name: &str) -> Option<usize> {
    let cat = catalog();
    let key = normalize_title(name);
    if key.is_empty() {
        return None;
    }
    let rest = cat
        .made_prefixes
        .iter()
        .find_map(|p| key.strip_prefix(p.as_str()).filter(|rest| !rest.is_empty()))
        .unwrap_or(key.as_str());
    cat.by_key.get(rest).copied()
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
/// Phase 267: `=` 로 시작하는 낱말은 품목의 정규화한 이름(이나 이름)이 그 뒤의 말과 **같을** 때만 건다
/// (`중화면` ✗ `짜장면` — `짜장면사리` 는 맞는다).
pub fn vetoed(ingredient: &str, name: &str, normalized: &str) -> bool {
    catalog()
        .not_match
        .iter()
        .find(|(n, _)| n == ingredient)
        .is_some_and(|(_, words)| {
            words.iter().any(|w| match w.strip_prefix('=') {
                Some(exact) => normalized == exact || name == exact,
                None => name.contains(w.as_str()) || normalized.contains(w.as_str()),
            })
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

/// Phase 267 (워커 `_addin_ok`): 낱말이 그 요리 종류에 더 넣어도 같은 요리로 보는 재료인지(`variant_addins`:
/// `치즈` 라면·`김치` 칼국수·`콩나물` 라면).
fn addin_ok(dish: &Dish, word: &str) -> bool {
    catalog()
        .variant_addins
        .iter()
        .find(|(w, _)| w == word)
        .is_some_and(|(_, types)| types.contains(&dish.dish_type))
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
    // Phase 267: 묶음은 "거의 같은 요리"(후보에 하나만 넣는 묶음)일 때만 본다 — 계란 요리처럼 여러 개를 넣는
    // 묶음(`family_max` > 1)은 서로 다른 요리다
    let shares_family = dish.family.is_some() && family_limit(dish.family.as_deref()) == 1;
    catalog().dishes.iter().any(|other| {
        !std::ptr::eq(other, dish)
            && (other.key.ends_with(dish.key.as_str())
                || (shares_family && other.family == dish.family))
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
    // Phase 267: 가운데 낀 낱말 하나(`참치 김치 두부 찌개` → 참치김치찌개) — 첫 낱말과 마지막 낱말이 아닌 낱말
    // 하나를 뺀 나머지를 붙인 말이 목록의 제목·다른 이름과 같고, 뺀 낱말이 **그 요리의** 꾸밈말·기본 양념·
    // 주재료·부재료([`prefix_ok`])면 그 요리다. 둘 이상은 빼지 않는다(`느타리버섯 당근 양파 볶음` 은 여전히
    // 재료 나열이다). 앞에서부터 뗀 경우는 위에서 이미 봤다.
    let count = tokens.len();
    if (IN_CATALOG_MIDDLE_MIN_WORDS..=IN_CATALOG_MIDDLE_MAX_WORDS).contains(&count) {
        for removed in 1..count - 1 {
            let rest: String = tokens
                .iter()
                .enumerate()
                .filter(|(i, _)| *i != removed)
                .map(|(_, t)| t.as_str())
                .collect();
            if let Some(&index) = cat.by_key.get(&rest) {
                let dish = &cat.dishes[index];
                if prefix_ok(dish, &tokens[removed]) {
                    return Some(dish.title.as_str());
                }
            }
        }
    }
    // Phase 267: 붙여 쓴 제목에서 재료 낱말 하나(`variant_words`)를 뺀 나머지가 목록의 제목·다른 이름과 같고,
    // 뺀 낱말이 **그 요리의** 주재료·부재료이거나([`prefix_ok`]) 그 요리 종류에 더 넣는 재료([`addin_ok`])면 그
    // 요리다 — `김치치즈전` → 김치전, `고등어무조림` → 고등어조림, `콩나물라면` → 라면. 그대로 먹는 재료는 빼
    // 보지 않는다. 긴 낱말부터, 앞자리부터 본다.
    let key: String = tokens.concat();
    if key.is_empty() {
        return None;
    }
    for word in &cat.variant_words {
        for (start, _) in overlapping_indices(&key, word) {
            let rest = format!("{}{}", &key[..start], &key[start + word.len()..]);
            if let Some(&index) = cat.by_key.get(&rest) {
                let dish = &cat.dishes[index];
                if !ingredient_match::is_eat_as_is(word, "")
                    && (prefix_ok(dish, word) || addin_ok(dish, word))
                {
                    return Some(dish.title.as_str());
                }
            }
        }
    }
    // Phase 267: 재료 낱말 하나의 자리만 다른 제목(`달걀 토마토 볶음` = 토마토달걀볶음) — 두 글자 이상 재료 낱말
    // 하나를 다른 자리로 옮긴 말이 목록의 제목·다른 이름과 같으면 그 요리다.
    for word in &cat.variant_words {
        if char_len(word) < IN_CATALOG_MOVE_MIN_CHARS {
            break;
        }
        for (start, _) in overlapping_indices(&key, word) {
            let rest = format!("{}{}", &key[..start], &key[start + word.len()..]);
            let positions = rest
                .char_indices()
                .map(|(pos, _)| pos)
                .chain(std::iter::once(rest.len()));
            for pos in positions {
                if pos == start {
                    continue;
                }
                let moved = format!("{}{}{}", &rest[..pos], word, &rest[pos..]);
                if let Some(&index) = cat.by_key.get(&moved) {
                    return Some(cat.dishes[index].title.as_str());
                }
            }
        }
    }
    None
}

/// 글 안에서 낱말이 나오는 자리 모두(겹치는 자리 포함 — 워커의 `str.find(word, start + 1)` 과 같은 순서).
fn overlapping_indices<'a>(text: &'a str, word: &'a str) -> impl Iterator<Item = (usize, &'a str)> {
    text.char_indices()
        .filter(move |(pos, _)| text[*pos..].starts_with(word))
        .map(move |(pos, _)| (pos, word))
}

/// Phase 267 (워커 `known_dish`): 제목이 이름만 둔 실제 요리(`known_dishes`)인지 — 정규화한 제목이 같거나,
/// 앞의 꾸밈말(`title_modifiers`)을 뗀 나머지를 붙인 말이 같다(`얼큰한 마라탕`).
pub fn known_dish(title: &str) -> bool {
    let cat = catalog();
    let tokens = title_tokens(title);
    let known = |from: usize| {
        let key: String = tokens[from..].concat();
        cat.known_keys.contains(&key)
    };
    if known(0) {
        return true;
    }
    let mut k = 0;
    while k + 1 < tokens.len() && cat.title_modifiers.iter().any(|m| *m == tokens[k]) {
        k += 1;
        if known(k) {
            return true;
        }
    }
    false
}

/// Phase 267: 제목 낱말이 재료인지 — 그대로 먹는 재료이거나, 냉장고 품목과 맞거나([`match_score`]), 목록의
/// 재료로 맞는다([`ingredient_matches`]).
fn ingredient_word(word: &str, inventory_names: &[&str]) -> bool {
    ingredient_match::is_eat_as_is(word, "")
        || inventory_names
            .iter()
            .any(|name| match_score(word, name).is_some())
        || catalog()
            .ingredients
            .iter()
            .any(|ingredient| ingredient_matches(ingredient, word))
}

/// Phase 267 (워커 `foreign_prefix`): 제목이 목록의 요리 이름(제목·다른 이름)으로 끝나는데 그 앞에 붙은 낱말
/// (띄어 쓴 낱말이나 첫 낱말 안에 붙여 쓴 말) 가운데 **재료인데**([`ingredient_word`]) 그 요리의 다른 종류에도
/// 쓰지 않는([`variant_prefix_ok`] 가 아닌) 말이 있는지 — `토마토 된장찌개`. [`in_catalog`] 와 같은 순서로 찾은
/// 첫 바탕 요리만 본다. 재료가 아닌 낱말(`우리집`·`스페셜`)은 걸지 않는다.
pub fn foreign_prefix(title: &str, inventory_names: &[&str]) -> bool {
    let cat = catalog();
    let tokens = title_tokens(title);
    let foreign = |dish: &Dish, words: &[&str]| {
        words
            .iter()
            .any(|w| !variant_prefix_ok(dish, w) && ingredient_word(w, inventory_names))
    };
    for k in 0..tokens.len() {
        let rest: String = tokens[k..].concat();
        let mut words: Vec<&str> = tokens[..k].iter().map(String::as_str).collect();
        if k > 0
            && let Some(&index) = cat.by_key.get(&rest)
        {
            return foreign(&cat.dishes[index], &words);
        }
        let rest_len = char_len(&rest);
        let first_len = char_len(&tokens[k]);
        for (key, index) in &cat.keys_by_length {
            let key_len = char_len(key);
            if key_len < rest_len && rest_len - key_len < first_len && rest.ends_with(key.as_str())
            {
                words.push(&rest[..rest.len() - key.len()]);
                return foreign(&cat.dishes[*index], &words);
            }
        }
    }
    false
}

/// Phase 267 (워커 `off_catalog_reason`): 실제 요리 목록에 없는 제목([`in_catalog`] 가 `None`)에만 거는 검사 —
/// 사유 코드 또는 `None`. `names` 는 그 메뉴의 재료 이름([`crate::ai::menu_history::unreal_check_names`]),
/// `inventory_names` 는 냉장고 품목 이름(양념 분류 제외).
///
/// - 이름만 둔 실제 요리([`known_dish`]: 마라탕·닭한마리)와 `title_allow` 의 요리(과일샐러드·파인애플볶음밥)는
///   걸지 않는다.
/// - `as_is`: 제목 낱말에 그대로 먹는 재료가 있다(요리 낱말이 없어도 — `샤인머스켓 샐러드`). `title_allow` 는
///   통과, `check_as_is=false`(사용자가 그런 재료를 직접 고름)면 보지 않는다.
/// - `ingredient_pair`: 제목이 요리 꼴이고([`ingredient_match::has_dish_form`]) 제목에 나열된 재료가
///   [`ingredient_match::INGREDIENT_PAIR_MIN`] 개 이상이다 — 메뉴의 재료와 냉장고 품목 이름으로 세고, 한 글자
///   이름(`김`)도 냉장고 품목 이름과 같으면 센다(`크림치즈 김말이`·`미나리 순두부찜`).
/// - `foreign_prefix`: 목록의 요리 앞에 그 요리에 넣지 않는 재료를 붙였다(`토마토 된장찌개`).
pub fn off_catalog_reason(
    title: &str,
    names: &[&str],
    inventory_names: &[&str],
    check_as_is: bool,
) -> Option<&'static str> {
    if normalize_title(title).is_empty()
        || known_dish(title)
        || ingredient_match::title_allowed(title)
    {
        return None;
    }
    if check_as_is && ingredient_match::title_has_as_is_token(title) {
        return Some(ingredient_match::UNREAL_AS_IS);
    }
    let mut every: Vec<&str> = names
        .iter()
        .chain(inventory_names.iter())
        .copied()
        .collect();
    if !check_as_is {
        // 사용자가 그대로 먹는 재료를 직접 골랐으면 그 재료는 나열된 재료로 세지 않는다(그 재료를 쓰는 메뉴를
        // 막지 않는다 — Phase 249 의 C1 면제와 같은 뜻)
        every.retain(|name| !ingredient_match::is_eat_as_is(name, ""));
    }
    let mut skip: Vec<String> = Vec::new();
    for name in &every {
        let nn = ingredient_match::normalize(name);
        skip.push(nn.full);
        skip.extend(nn.tokens);
    }
    let single: Vec<String> = inventory_names
        .iter()
        .map(|name| ingredient_match::normalize(name).full)
        .collect();
    if ingredient_match::has_dish_form(&title_tokens(title), &skip)
        && ingredient_match::title_ingredient_count_with(title, &every, &single)
            >= ingredient_match::INGREDIENT_PAIR_MIN
    {
        return Some(ingredient_match::UNREAL_INGREDIENT_PAIR);
    }
    if foreign_prefix(title, inventory_names) {
        return Some(ingredient_match::UNREAL_FOREIGN_PREFIX);
    }
    None
}

/// Phase 267 (워커 `candidates_only`): 후보 밖에서 보충하라는 말을 프롬프트·응답 형식에서 모두 빼는 요청인지 —
/// 프롬프트에 보인 후보가 [`CANDIDATES_ONLY_MIN`] 개 이상이고, 원하는 스타일·못 먹는 재료(가구 저장 + 요청)·
/// 조리 시간·사용자가 고른 재료가 모두 없다. 조건이 있으면 후보가 조건에 맞지 않을 수 있어 전과 같이 보충을
/// 허용한다.
pub fn candidates_only(
    candidates: &[DishCandidate],
    style_preference: Option<&str>,
    has_avoid: bool,
    max_cook_minutes: Option<i64>,
    has_selected: bool,
) -> bool {
    if style_preference.is_some_and(|s| !s.trim().is_empty())
        || has_avoid
        || has_selected
        || max_cook_minutes.is_some()
    {
        return false;
    }
    prompt_candidate_titles(candidates).len() >= CANDIDATES_ONLY_MIN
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
    /// Phase 267 보완: 요청 `style_preference` — 글의 낱말에 맞는 요리의 점수를 더한다([`style_entries`]).
    pub style_preference: Option<&'a str>,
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
    /// Phase 267: 가진 부재료의 목록 이름(후보 줄에 적는다 — `owned_optional` 과 같은 순서).
    pub optional: Vec<String>,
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
///
/// Phase 267 에서 바뀐 것(워커 `menu_graph.dish_candidates` 와 같다):
/// - 2: 요리의 `cut_not`(불고기 ✗ 다짐·국거리)이 들어간 품목은 그 요리의 주재료로 맞추지 않고, 점수가 같으면
///   `cut_prefer`(불고기 ← 불고기용)가 들어간 품목을 먼저 맞춘다.
/// - 3: 익히기만 하면 되는 제품([`prepared_dish_index`]: 양념 불고기·떡갈비·닭갈비 밀키트)이 있으면 그 품목
///   하나로 그 요리의 주재료가 모두 있다고 본다. 이미 만들어 둔 요리([`made_dish_index`]: 계란말이·된장찌개)가
///   품목으로 있으면 그 요리는 후보에서 뺀다.
/// - 4: 부재료는 최대 3개까지 세고, 임박 재료 점수는 주재료 품목만 센다. 가진 주재료에 오늘·내일까지인
///   품목이 있으면 +6, 첫 주재료가 고기·생선·해산물이면 +6, 반찬(`반찬` 태그)은 반찬이 아닌 후보가 5개
///   이상이면 −6.
/// - 5: 점수가 같으면 주재료가 실제로 모두 맞은 요리(집에 있다고 친 밥 없이) → 대표 가정식 → 짧은 제목 →
///   정규화한 제목.
/// - 6: 묶음은 `family_max` 개까지(계란 요리 3개, 없으면 1개). 같은 종류 상한만 푼 둘째 바퀴 뒤에, 같은 주재료
///   상한까지 푼 셋째 바퀴는 후보가 [`DISH_UNCAPPED_MIN`] 개가 될 때까지만 돈다.
/// - 결과에 `optional`(가진 부재료의 목록 이름 — 후보 줄에 적는다)이 생겼다.
///
/// Phase 267 보완:
/// - 2: 요리의 `cut_need`(동그랑땡·떡갈비 ← 다짐·다진)는 고기·생선 주재료(`protein`)를 맞출 때 그 말 가운데
///   하나가 품목 이름에 있어야 한다(통삼겹·앞다리살로 동그랑땡을 권하지 않는다). 이미 만든 요리에 `남은` 을 붙인
///   품목(`남은 카레` — [`made_prefixed`])은 날재료로 맞추지 않는다.
/// - 4: 대표 가정식 +12(8 에서), 고기·생선 +4(6 에서), 조리 시간이 40분 이상이면 −4(사용자가 조리 시간을 40분
///   이상으로 직접 주었으면 빼지 않는다), 원하는 스타일 글(`style_preference`)의 낱말에 맞는 요리는 맞은 줄마다
///   +10(두 줄까지 — `style_keywords`).
/// - 6: 고른 후보에 고기·생선 요리가 [`DISH_PROTEIN_MIN`] 개보다 적으면, 고기·생선 요리(새 메뉴이고 주재료가 모두
///   있는 것, 주재료 품목마다 하나씩)를 그 수까지 먼저 고르고 다시 채운다.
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
    let style = style_entries(opts.style_preference);
    let slow_penalty = !opts
        .max_cook_minutes
        .is_some_and(|m| m >= DISH_SLOW_MINUTES);
    // Phase 267: `남은 카레`·`남은 불고기`(이미 만든 요리)는 다른 요리의 날재료로 맞추지 않는다
    let leftover: Vec<bool> = rows.iter().map(|r| made_prefixed(&r.name)).collect();
    // (재료 이름, 자르는 말이 있는 요리의 위치) → 맞은 품목의 위치(`rows`), 없거나 못 먹는 재료면 None.
    // Phase 267: 요리의 `cut_not` 이 들어간 품목은 맞춰 보지 않고, 점수가 같으면 `cut_prefer` 가 들어간 품목을
    // 먼저 맞춘다(둘 다 그 요리의 주재료를 맞출 때만 쓴다 — `cuts` 가 그 요리다).
    let is_protein = |ingredient: &str| cat.protein.iter().any(|p| p == ingredient);
    let mut matched: HashMap<(&str, Option<usize>), Option<usize>> = HashMap::new();
    let mut find = |ingredient: &'static str, cuts: Option<usize>| -> Option<usize> {
        // `cut_need` 는 고기·생선 재료(`protein`)에만 건다
        let needs = |i: usize| !cat.dishes[i].cut_need.is_empty() && is_protein(ingredient);
        let cuts = cuts.filter(|i| {
            !cat.dishes[*i].cut_not.is_empty() || !cat.dishes[*i].cut_prefer.is_empty() || needs(*i)
        });
        if let Some(found) = matched.get(&(ingredient, cuts)) {
            return *found;
        }
        let empty: Vec<String> = Vec::new();
        let (cut_not, cut_prefer) = cuts.map_or((&empty, &empty), |i| {
            (&cat.dishes[i].cut_not, &cat.dishes[i].cut_prefer)
        });
        let cut_need = cuts
            .filter(|i| needs(*i))
            .map_or(&empty, |i| &cat.dishes[i].cut_need);
        // (점수, 먼저 맞출 품목인지, 위치) — 다른 이름끼리는 (점수, 먼저 맞출 품목인지)가 더 클 때만 바꾼다
        // (같으면 앞 이름), 한 이름 안에서는 같으면 앞 품목
        let mut best: Option<(u8, bool, usize)> = None;
        if !avoided(ingredient) {
            for name in ingredient_names(ingredient) {
                let chars = related_chars(name);
                let mut found: Option<(u8, bool, usize)> = None;
                for (i, r) in rows.iter().enumerate() {
                    if !row_names[i].chars().any(|c| chars.contains(&c))
                        || vetoed(ingredient, &r.name, &normalized[i])
                        || leftover[i]
                        || cut_not.iter().any(|w| r.name.contains(w.as_str()))
                        || (!cut_need.is_empty()
                            && !cut_need.iter().any(|w| r.name.contains(w.as_str())))
                    {
                        continue;
                    }
                    let Some(score) = match_score(name, &r.name) else {
                        continue;
                    };
                    let prefer = cut_prefer.iter().any(|w| r.name.contains(w.as_str()));
                    if found.is_none_or(|f| (score, prefer) > (f.0, f.1)) {
                        found = Some((score, prefer, i));
                    }
                }
                if let Some(f) = found
                    && best.is_none_or(|b| (f.0, f.1) > (b.0, b.1))
                {
                    best = Some(f);
                }
            }
        }
        let index = best.map(|(_, _, i)| i).filter(|i| !avoided(&rows[*i].name));
        matched.insert((ingredient, cuts), index);
        index
    };
    // Phase 267: 익히기만 하면 되는 제품(`양념 불고기`·`떡갈비`·`닭갈비 밀키트`) → 그 요리(앞 품목 먼저),
    // 이미 만들어 둔 요리(`계란말이`·`된장찌개`) → 그 요리의 품목 위치들
    let mut prepared: HashMap<usize, usize> = HashMap::new();
    let mut made: HashMap<usize, Vec<usize>> = HashMap::new();
    for (i, r) in rows.iter().enumerate() {
        if let Some(dish_index) = prepared_dish_index(&r.name)
            && !avoided(&r.name)
        {
            prepared.entry(dish_index).or_insert(i);
        }
        if let Some(dish_index) = made_dish_index(&r.name) {
            made.entry(dish_index).or_default().push(i);
        }
    }

    // (후보, 첫 번째로 맞은 주재료 품목 위치, 요리, 반복 등급, 고기·생선 요리인지)
    let mut found_dishes: Vec<(DishCandidate, usize, &'static Dish, u8, bool)> = Vec::new();
    for (dish_index, dish) in cat.dishes.iter().enumerate() {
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
        if let Some(&product) = prepared.get(&dish_index) {
            // Phase 267: 제품 하나로 그 요리의 주재료가 모두 있다고 본다
            used.push(product);
            main = dish.main.clone();
            owned_main.push(rows[product].name.clone());
        } else {
            for ingredient in &dish.main {
                match find(ingredient.as_str(), Some(dish_index)) {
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
            if !missing.is_empty() && find(dish.main[0].as_str(), Some(dish_index)).is_none() {
                continue;
            }
        }
        // Phase 267: 이미 만들어 둔 그 요리가 냉장고에 있으면(그 품목을 이 요리의 주재료로 쓰는 경우가 아니면)
        // 같은 요리를 또 권하지 않는다
        if made
            .get(&dish_index)
            .is_some_and(|items| !items.iter().any(|i| used.contains(i)))
        {
            continue;
        }
        let first_main = used[0];
        let main_rows = used.clone();
        let mut owned_optional: Vec<String> = Vec::new();
        let mut optional: Vec<String> = Vec::new();
        for ingredient in &dish.optional {
            if let Some(index) = find(ingredient.as_str(), None)
                && !used.contains(&index)
            {
                used.push(index);
                owned_optional.push(rows[index].name.clone());
                optional.push(ingredient.clone());
            }
        }
        // Phase 267: 임박 재료 점수는 주재료 품목만 센다. 오늘·내일까지인 주재료가 있으면 점수를 더한다.
        let (mut urgent, mut urgent_main) = (0i64, 0i64);
        if opts.prioritize_expiring {
            let cooking = || {
                main_rows
                    .iter()
                    .map(|i| rows[*i])
                    .filter(|r| !r.eat_as_is())
            };
            urgent = cooking()
                .filter(|r| r.is_expiring())
                .map(|r| i64::from(r.urgency().max(1)))
                .sum();
            if cooking().any(|r| {
                r.days_until_expiry
                    .is_some_and(|d| d <= DISH_URGENT_MAIN_DAYS)
            }) {
                urgent_main = DISH_SCORE_URGENT_MAIN;
            }
        }
        let protein = rows[first_main]
            .category
            .trim()
            .eq_ignore_ascii_case(DISH_PROTEIN_CATEGORY)
            || cat.protein.contains(&main[0]);
        let popular = dish.tags.iter().any(|t| t == DISH_POPULAR_TAG);
        let score = DISH_SCORE_BASE
            + DISH_SCORE_EXTRA_MAIN * (owned_main.len() as i64 - 1)
            + DISH_SCORE_OPTIONAL * owned_optional.len().min(DISH_SCORE_OPTIONAL_MAX) as i64
            + (urgent / 10).min(DISH_SCORE_URGENT_MAX)
            // Phase 267
            + urgent_main
            + if popular { DISH_SCORE_POPULAR } else { 0 }
            // Phase 267
            + if protein { DISH_SCORE_PROTEIN } else { 0 }
            // Phase 251: 긴 요리는 더 뺀다
            - dish_minutes_penalty(dish.minutes)
            // Phase 267 보완: 40분 이상이면 더 뺀다, 원하는 스타일에 맞으면 더한다
            - if slow_penalty && dish.minutes >= DISH_SLOW_MINUTES {
                DISH_SCORE_SLOW_PENALTY
            } else {
                0
            }
            + DISH_SCORE_STYLE * style_match_count(&style, dish).min(DISH_STYLE_MAX_MATCHES) as i64;
        let uses_selected = used
            .iter()
            .filter(|i| selected.contains(&rows[**i].id))
            .count();
        // 사용자가 품목을 골랐으면 그 품목을 쓰는 요리만 후보다(없으면 후보 없음 — 프롬프트에는 고른 재료
        // 규칙만 남는다)
        if !selected.is_empty() && uses_selected == 0 {
            continue;
        }
        found_dishes.push((
            DishCandidate {
                title: dish.title.clone(),
                dish_type: dish.dish_type.clone(),
                minutes: dish.minutes,
                main,
                optional,
                owned_main,
                owned_optional,
                missing,
                uses_selected,
                score,
            },
            first_main,
            dish,
            repeat_rank(&dish.title, opts.history),
            protein,
        ));
    }
    // Phase 267: 반찬이 아닌 후보가 충분하면 반찬의 점수를 뺀다
    let is_side = |dish: &Dish| dish.tags.iter().any(|t| t == DISH_SIDE_TAG);
    let others = found_dishes.iter().filter(|f| !is_side(f.2)).count();
    // (정렬 키, 후보, 첫 번째로 맞은 주재료 품목 위치, 묶음, 고기·생선 요리인지)
    // 키: −고른 재료 수, 반복 등급, 주재료 모자람, −점수, 집에 있다고 친 재료(밥)에 기댐, 대표 아님, 제목 길이,
    // 정규화한 제목
    type Key = (i64, u8, u8, i64, u8, u8, usize, &'static str);
    type Scored = (Key, DishCandidate, usize, Option<&'static str>, bool);
    let mut scored: Vec<Scored> = Vec::new();
    for (mut cand, first_main, dish, rank, protein) in found_dishes {
        if others >= DISH_SIDE_MIN_OTHERS && is_side(dish) {
            cand.score -= DISH_SCORE_SIDE_PENALTY;
        }
        // Phase 267: 점수가 같으면 주재료가 실제로 모두 맞은 요리(집에 있다고 친 밥 없이) → 대표 가정식 →
        // 짧은 제목 → 정규화한 제목
        let key: Key = (
            -(cand.uses_selected as i64),
            rank,
            u8::from(!cand.missing.is_empty()),
            -cand.score,
            u8::from(cand.main.len() + cand.missing.len() < dish.main.len()),
            u8::from(!dish.tags.iter().any(|t| t == DISH_POPULAR_TAG)),
            char_len(&dish.key),
            dish.key.as_str(),
        );
        scored.push((key, cand, first_main, dish.family.as_deref(), protein));
    }
    // 상한(같은 주재료 품목·같은 종류)은 점수순으로 놓은 뒤에 센다 — 주재료 품목마다 점수가 높은 두 요리가 남는다
    scored.sort_by(|a, b| a.0.cmp(&b.0));
    // 6. 앞에서부터 고른다(제목 겹침·묶음·같은 주재료·같은 종류 상한). `protein_first` 가 0 보다 크면 맨 먼저
    // 고기·생선 요리(새 메뉴이고 주재료가 모두 있는 것)를 그 수까지 고른다 — 이때는 주재료 품목마다 하나씩만
    // (소고기 요리만 셋이 되지 않게).
    let select = |protein_first: usize| -> Vec<(Key, DishCandidate, bool)> {
        let mut picked: Vec<(Key, DishCandidate, bool)> = Vec::new();
        let mut main_counts: HashMap<usize, usize> = HashMap::new();
        let mut type_counts: HashMap<&str, usize> = HashMap::new();
        let mut family_counts: HashMap<&str, usize> = HashMap::new();
        // 첫 바퀴(고기·생선 먼저)는 `protein_first` 가 있을 때만 돈다. 다음 바퀴는 상한을 모두 지키고, 자리가
        // 남으면(재료가 적은 냉장고) 같은 종류 상한 없이 채운다. Phase 267: 같은 주재료 상한은 마지막 바퀴에서만
        // 풀고, 그때는 [`DISH_UNCAPPED_MIN`] 개까지만 채운다(계란 요리만 열 개가 되지 않게).
        for (main_max, cap_type, target, only_protein) in [
            (Some(1), true, DISH_CANDIDATE_LIMIT.min(protein_first), true),
            (Some(DISH_SAME_MAIN_MAX), true, DISH_CANDIDATE_LIMIT, false),
            (Some(DISH_SAME_MAIN_MAX), false, DISH_CANDIDATE_LIMIT, false),
            (
                None,
                false,
                DISH_CANDIDATE_LIMIT.min(DISH_UNCAPPED_MIN),
                false,
            ),
        ] {
            for (key, cand, first_main, family, protein) in &scored {
                if picked.len() >= target {
                    break;
                }
                if only_protein && !(*protein && key.1 == 0 && key.2 == 0) {
                    continue;
                }
                if picked
                    .iter()
                    .any(|(other, _, _)| titles_overlap(key.7, other.7))
                    // Phase 267: 묶음마다 `family_max` 개까지(없으면 하나)
                    || family.is_some_and(|f| {
                        family_counts.get(f).copied().unwrap_or(0) >= family_limit(Some(f))
                    })
                    || main_max.is_some_and(|max| {
                        main_counts.get(first_main).copied().unwrap_or(0) >= max
                    })
                    || (cap_type
                        && type_counts.get(cand.dish_type.as_str()).copied().unwrap_or(0)
                            >= DISH_SAME_TYPE_MAX)
                {
                    continue;
                }
                if let Some(f) = family {
                    *family_counts.entry(*f).or_insert(0) += 1;
                }
                *main_counts.entry(*first_main).or_insert(0) += 1;
                *type_counts.entry(cand.dish_type.as_str()).or_insert(0) += 1;
                picked.push((*key, cand.clone(), *protein));
            }
        }
        picked
    };
    let mut chosen = select(0);
    // Phase 267 보완: 고른 후보에 고기·생선 요리가 [`DISH_PROTEIN_MIN`] 개보다 적으면, 고기·생선 요리를 그 수까지
    // 먼저 고르고 다시 채운다(재료가 많은 냉장고에서 끼니가 되는 요리가 밀려나지 않게)
    if chosen.iter().filter(|(_, _, protein)| *protein).count() < DISH_PROTEIN_MIN {
        chosen = select(DISH_PROTEIN_MIN);
    }
    let mut picked: Vec<(Key, DishCandidate)> = chosen
        .into_iter()
        .map(|(key, cand, _)| (key, cand))
        .collect();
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
/// Phase 267: 먼저 가진 부재료까지 적어 보고, 상한을 넘으면 부재료를 모두 빼고 다시 만든다(그래도 넘으면 전과
/// 같이 뒤쪽 후보부터 뺀다).
fn shown_candidates(candidates: &[DishCandidate]) -> (Vec<String>, Vec<&str>, bool) {
    let full: Vec<String> = candidates.iter().map(|c| candidate_part(c, true)).collect();
    let full_size = char_len(CANDIDATE_BLOCK_HEAD)
        + full.iter().map(|p| char_len(p)).sum::<usize>()
        + 2 * full.len().saturating_sub(1);
    if full_size <= CANDIDATE_BLOCK_MAX_CHARS {
        return (
            full,
            candidates.iter().map(|c| c.title.as_str()).collect(),
            candidates.iter().any(|c| !c.missing.is_empty()),
        );
    }
    let mut parts: Vec<String> = Vec::new();
    let mut titles: Vec<&str> = Vec::new();
    let mut has_missing = false;
    let mut size = char_len(CANDIDATE_BLOCK_HEAD);
    for cand in candidates {
        let part = candidate_part(cand, false);
        let extra = char_len(&part) + if parts.is_empty() { 0 } else { 2 };
        if size + extra > CANDIDATE_BLOCK_MAX_CHARS {
            break;
        }
        size += extra;
        has_missing = has_missing || !cand.missing.is_empty();
        parts.push(part);
        titles.push(cand.title.as_str());
    }
    (parts, titles, has_missing)
}

/// Phase 267 (워커 `candidate_part`): 후보 줄의 한 조각 — `제목[20분](주재료 +사야 하는 재료 | 부재료: 달걀·대파)`.
/// 이름은 모두 목록의 말이다.
///
/// 가진 주재료가 집에 있다고 치는 재료(`assumed_staples`: 밥)뿐이면 그 자리에 가진 부재료의 첫 번째를 적는다
/// (`볶음밥(계란 | 부재료: 대파)` — `볶음밥(밥)` 은 모델에 아무것도 알려 주지 않는다). 가진 부재료가 없으면
/// 그대로 둔다.
pub fn candidate_part(cand: &DishCandidate, with_optional: bool) -> String {
    let staples = &catalog().assumed_staples;
    let mut main: &[String] = &cand.main;
    let mut optional: &[String] = &cand.optional;
    if !main.is_empty() && !optional.is_empty() && main.iter().all(|m| staples.contains(m)) {
        main = &cand.optional[..1];
        optional = &cand.optional[1..];
    }
    let mut inner = main.join("·");
    let missing = cand.missing.join("·");
    if !missing.is_empty() {
        inner = if inner.is_empty() {
            format!("+{missing}")
        } else {
            format!("{inner} +{missing}")
        };
    }
    if with_optional && !optional.is_empty() {
        inner = format!("{inner}{CANDIDATE_OPTIONAL_HEAD}{}", optional.join("·"));
    }
    format!(
        "{}[{}{CANDIDATE_MINUTES_UNIT}]({inner})",
        cand.title, cand.minutes
    )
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
    catalog_menu(cand, inventory, selected_item_ids, avoid, false)
}

/// Phase 270: 사용자가 후보에서 직접 고른 요리로 메뉴를 만든다. [`catalog_fallback_menu`] 와 같은 모양이되,
/// 모자란 주재료가 있어도 만든다 — 목록의 주재료 가운데 냉장고에 없는 것(일반 요청에서 있다고 치는 `밥` 포함)을
/// 부족 재료(이름 = 목록 이름, 필요량 = `적당량`)로 적는다. 그 밖의 규칙(못 먹는 재료·실제로 없는 요리 이름
/// 검사)은 같다.
pub fn catalog_picked_menu(
    cand: &DishCandidate,
    inventory: &[InventoryRow],
    selected_item_ids: &[i64],
    avoid: &[String],
) -> Option<RecommendedMenu> {
    catalog_menu(cand, inventory, selected_item_ids, avoid, true)
}

fn catalog_menu(
    cand: &DishCandidate,
    inventory: &[InventoryRow],
    selected_item_ids: &[i64],
    avoid: &[String],
    allow_missing: bool,
) -> Option<RecommendedMenu> {
    let cat = catalog();
    let dish = &cat.dishes[*cat.by_key.get(&normalize_title(&cand.title))?];
    let complete = cand.missing.is_empty() && cand.main.len() == dish.main.len();
    if !complete && !allow_missing {
        return None;
    }
    // Phase 270: 모자란 주재료(목록 이름) — 주재료가 모두 있으면 비어 있다
    let missing: Vec<MissingIngredient> = if complete {
        Vec::new()
    } else {
        dish.main
            .iter()
            .filter(|name| !cand.main.contains(name))
            .map(|name| MissingIngredient {
                required_amount: CATALOG_FALLBACK_AMOUNT.into(),
                ..MissingIngredient::named(name)
            })
            .collect()
    };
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
        missing_ingredients: missing,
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
/// Phase 267 보완 (워커 `CATALOG_FALLBACK_STAPLE_MAX_MINUTES`): 대신 만드는 메뉴로 먼저 고르는 대표 가정식의
/// 조리 시간 상한.
pub const CATALOG_FALLBACK_STAPLE_MAX_MINUTES: i64 = 30;

/// Phase 267 보완 (워커 `catalog_fallback_staple`): 대신 만든 메뉴가 금방 만드는 대표 가정식인지 — 목록의 그
/// 요리에 `대표` 태그가 있고 조리 시간이 [`CATALOG_FALLBACK_STAPLE_MAX_MINUTES`] 분 이하다. 모델 없이 내놓는
/// 메뉴는 누구나 아는 요리부터 고른다.
pub fn catalog_fallback_staple(menu: &RecommendedMenu) -> bool {
    let cat = catalog();
    cat.by_key
        .get(&normalize_title(&menu.title))
        .map(|i| &cat.dishes[*i])
        .is_some_and(|dish| {
            dish.tags.iter().any(|t| t == DISH_POPULAR_TAG)
                && dish.minutes <= CATALOG_FALLBACK_STAPLE_MAX_MINUTES
        })
}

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
    catalog_fill_menus(
        candidates,
        inventory,
        selected_item_ids,
        avoid,
        history,
        &[],
        CATALOG_FALLBACK_MAX_MENUS,
    )
}

/// Phase 267 (워커 `menu_graph.catalog_fallback_menus` 의 `kept`·`limit`): [`catalog_fallback_menus`] 와 같은
/// 규칙으로 `limit` 개까지 만들되, `kept`(이미 고른 메뉴 — 모자란 자리만 채울 때)와 제목이 겹치거나
/// ([`titles_overlap`]) 같은 묶음(`family` — 그 묶음의 상한 [`family_limit`] 까지)인 후보는 쓰지 않고, 종류도
/// `kept` 와 다른 후보를 먼저 찾는다.
/// Phase 267 보완: 종류가 다른 후보 가운데 금방 만드는 대표 가정식([`catalog_fallback_staple`] — `대표` 태그,
/// 30분 이하)을 먼저 고른다(첫 메뉴 포함).
pub fn catalog_fill_menus(
    candidates: &[DishCandidate],
    inventory: &[InventoryRow],
    selected_item_ids: &[i64],
    avoid: &[String],
    history: &MenuHistory,
    kept: &[RecommendedMenu],
    limit: usize,
) -> Vec<RecommendedMenu> {
    let cat = catalog();
    let family_of = |key: &str| {
        cat.by_key
            .get(key)
            .and_then(|i| cat.dishes[*i].family.as_deref())
    };
    let kept_keys: Vec<String> = kept.iter().map(|m| normalize_title(&m.title)).collect();
    let mut family_counts: HashMap<&str, usize> = HashMap::new();
    for menu in kept {
        if let Some(family) = in_catalog(&menu.title).and_then(|t| family_of(&normalize_title(t))) {
            *family_counts.entry(family).or_insert(0) += 1;
        }
    }
    let mut built: Vec<(u8, RecommendedMenu)> = Vec::new();
    for cand in candidates {
        if !kept.is_empty() {
            let key = normalize_title(&cand.title);
            if kept_keys.iter().any(|k| titles_overlap(&key, k)) {
                continue;
            }
            if family_of(&key).is_some_and(|f| {
                family_counts.get(f).copied().unwrap_or(0) >= family_limit(Some(f))
            }) {
                continue;
            }
        }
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
    let kept_types: Vec<Option<String>> = kept
        .iter()
        .map(|m| {
            Some(
                m.dish_type
                    .clone()
                    .unwrap_or_else(|| ingredient_match::classify_dish_type(&m.title).to_string()),
            )
        })
        .collect();
    let mut picked: Vec<RecommendedMenu> = Vec::new();
    while !pool.is_empty() && picked.len() < limit {
        // Phase 267 보완: 종류가 다른 후보 가운데 금방 만드는 대표 가정식([`catalog_fallback_staple`])을 먼저
        // 찾고, 없으면 종류가 다른 첫 후보, 그것도 없으면 첫 후보
        let fresh_type = |m: &RecommendedMenu| {
            !kept_types.contains(&m.dish_type) && picked.iter().all(|p| p.dish_type != m.dish_type)
        };
        let pos = pool
            .iter()
            .position(|m| fresh_type(m) && catalog_fallback_staple(m))
            .or_else(|| pool.iter().position(fresh_type))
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
        // Phase 267: 이름만 둔 실제 요리는 목록의 제목·다른 이름과 겹치지 않는다
        assert!(cat.known_keys.iter().all(|k| !cat.by_key.contains_key(k)));
        let names: usize = cat.dishes.iter().map(|d| 1 + d.aliases.len()).sum();
        // 제목·다른 이름은 정규화 기준으로 서로 겹치지 않는다
        assert_eq!(cat.by_key.len(), names);
        assert_eq!(cat.keys_by_length.len(), names);
    }
}
