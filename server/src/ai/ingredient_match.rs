//! Phase 142: 재료 이름 정규화·동의어·경계 있는 부분 일치 (AI 추천 결과의 냉장고 재매칭).
//!
//! 이전에는 공백만 뺀 이름을 양방향 부분 문자열로 맞춰 `파↔양파`·`고추↔고추장`이 잘못 연결되고,
//! `계란/달걀` 같은 동의어를 몰랐다. 여기서는 보수적으로 맞춘다.
//!
//! Phase 146: 표(수식어·동의어·포괄 관계·금지 쌍·가공품 낱말·맛 접두어·허용 꼬리·기본 양념)는
//! `ingredient_rules.json` 하나로 옮겨 Python 워커(`legacy/fastapi-server/app/services/ingredient_rules.json`,
//! 같은 내용)와 함께 쓴다. 띄어쓴 가공품·맛 접두어·가공 꼬리 오판을 고쳤다.
//!
//! 점수(높을수록 확실, `None` = 다른 재료):
//! - 100: 정규화한 이름이 같음
//! - 95: 동의어 대표 이름이 같음 (`계란=달걀`, `소고기=쇠고기`, `파=대파=쪽파=실파` …)
//! - (금지 쌍이면 여기서 `None`: `파/양파`, `고추/고추장`, `배추/양배추`, `버터/땅콩버터` …)
//! - 85: 한쪽 이름의 낱말(띄어쓰기 단위) 하나가 다른 쪽 전체와 같음 (`계란` ↔ `유정란 계란 15구`).
//!   단, 그 낱말 뒤에 가공품 낱말(`우유`·`주스`·`소스`·`즙`·`식빵`·`다시다` …)이 있거나 앞에 맛 접두어
//!   (`딸기`·`바나나`·`구운` …)가 있거나 다른 낱말이 금지 쌍이면 아님 (`딸기` ↔ `딸기 우유`)
//! - 80: 상위 재료가 하위 재료를 포함 (`돼지고기` ⊃ `삼겹살`·`목살` …, 필요한 쪽이 상위일 때만)
//! - 70: 필요한 재료(짧은 쪽, 2글자 이상)가 냉장고 품목 이름의 끝과 같고 앞에 붙은 말이 맛·복합 접두어가
//!   아님 (`두부` ↔ `부침두부`, `고추` ↔ `청양고추`; `우유` ↔ `바나나우유`·`계란` ↔ `구운계란`은 아님)
//! - 60: 짧은 쪽(2글자 이상)이 긴 쪽의 앞과 같고 나머지가 허용 꼬리(`슬라이스`·`채`·`큐브`·`다짐` …)
//!
//! Phase 150: 같은 표에 메뉴 종류 규칙(`dish_types`)을 더했다 ([`classify_dish_type`]).

use std::sync::LazyLock;

use regex::Regex;
use serde::Deserialize;

/// 공유 매칭 표 원문 (`legacy/fastapi-server/app/services/ingredient_rules.json` 과 같아야 함).
pub const INGREDIENT_RULES_JSON: &str = include_str!("ingredient_rules.json");

/// Phase 146: 공유 매칭 표.
#[derive(Debug, Deserialize)]
pub struct IngredientRules {
    /// 낱말 전체가 이 값이면 버리는 수식어.
    pub modifier_tokens: Vec<String>,
    /// 낱말 앞에 붙어 있으면 떼는 수식어 (나머지가 2글자 이상일 때만; `생강`의 `생`처럼 한 글자는 떼지 않음).
    pub modifier_prefixes: Vec<String>,
    /// 같은 재료로 보는 묶음 (첫 값이 대표 이름).
    pub synonym_groups: Vec<Vec<String>>,
    /// (상위 재료, 하위 재료들): 필요한 재료가 상위면 냉장고의 하위 재료로 맞춘다 (반대 방향은 맞추지 않음).
    pub generic_groups: Vec<(String, Vec<String>)>,
    /// 금지 쌍 (x, y): 한쪽이 x를 품고 y는 품지 않으며 다른 쪽이 y를 품으면 다른 재료다.
    pub deny_pairs: Vec<(String, String)>,
    /// 낱말 일치에서 맞은 낱말 뒤에 오면 가공품으로 보는 낱말 (같을 때만).
    pub processed_words: Vec<String>,
    /// 맛·복합 접두어: 낱말 일치에서 맞은 낱말 앞 낱말, 끝 일치에서 앞에 붙은 말.
    pub flavour_prefixes: Vec<String>,
    /// 앞부분 일치에서 허용하는 나머지 (같을 때만).
    pub prefix_allowed_tails: Vec<String>,
    /// 아이디 확인용 느슨한 일치에서 공통 부분으로 치지 않는 흔한 2글자.
    pub generic_bigrams: Vec<String>,
    /// 기본 양념 정식 이름 (Phase 142: 16종).
    pub pantry_staples: Vec<String>,
    /// (정규화한 표기, 정식 이름).
    pub pantry_aliases: Vec<(String, String)>,
    /// Phase 150: 메뉴 종류 규칙 (표 순서 = 동점일 때 우선순위).
    pub dish_types: Vec<DishTypeRule>,
    /// Phase 150: 어느 규칙에도 맞지 않는 메뉴 종류 (`기타`).
    pub dish_type_other: String,
    /// Phase 196: 못 먹는 재료 묶음 말·한 글자 재료 → 구체적인 이름들 (못 먹는 재료 확인에만 쓴다).
    #[serde(default)]
    pub avoid_groups: Vec<(String, Vec<String>)>,
    /// Phase 249: 그대로 먹는 재료(과일·간식·음료·디저트) 표.
    #[serde(default)]
    pub eat_as_is: EatAsIsRules,
}

/// Phase 249: 그대로 먹는 재료 표 (`ingredient_rules.json` 의 `eat_as_is`).
#[derive(Debug, Deserialize, Default)]
pub struct EatAsIsRules {
    /// 이 분류(`BEVERAGE`)의 품목은 그대로 먹는 재료로 본다.
    pub categories: Vec<String>,
    /// 위 분류여도 요리에 쓰는 이름(마지막 낱말이 이 말로 끝남: `우유`·`육수`·`맛술`).
    pub category_exceptions: Vec<String>,
    /// 그대로 먹는 재료 이름 (마지막 낱말·전체가 같거나, 2글자 이상이면 마지막 낱말이 이 말로 끝남).
    pub names: Vec<String>,
    /// 이 말로 시작하면 그대로 먹는 재료가 아니다 (`배추`·`감자`·`사과식초`).
    pub not_names: Vec<String>,
    /// Phase 249: 이 말과 같으면 그대로 먹는 재료가 아니다 (`포도주` — `포도주스` 는 그대로 먹는 재료).
    #[serde(default)]
    pub not_exact: Vec<String>,
    /// 요리에도 쓰는 이름 — 제목 검사에서는 뺀다 (`사과`·`배`·`맥주`).
    pub cook_ok_names: Vec<String>,
    /// 조리법·요리 낱말 (제목 낱말의 끝. 한 글자는 마지막 낱말에서만).
    pub dish_words: Vec<String>,
    /// 요리 낱말로 치지 않는 낱말 (`설탕`).
    pub dish_word_exceptions: Vec<String>,
    /// 그대로 먹는 재료가 들어가도 실제로 있는 요리 (정규화한 제목에 들어 있으면 통과).
    pub title_allow: Vec<String>,
    /// Phase 249: 제목의 재료 수를 셀 때 빼는 소스 이름 (`마요네즈`·`케첩` — 분류를 모르는 부족 재료여도 뺀다).
    #[serde(default)]
    pub sauce_names: Vec<String>,
    /// Phase 267: `not_names` 보다 먼저 보는 이름(같을 때만) — `감자칩`(감자로 시작하지만 과자).
    #[serde(default)]
    pub exact_names: Vec<String>,
}

/// Phase 150: 메뉴 종류 규칙 하나.
#[derive(Debug, Deserialize)]
pub struct DishTypeRule {
    /// 종류 이름 (`국물`·`볶음`·`밥` …).
    #[serde(rename = "type")]
    pub dish_type: String,
    /// 정규화한 메뉴 이름이 이 낱말로 끝나야 맞음 (`국`·`탕`·`면`·`밥`·`전`처럼 한 글자는 끝에서만).
    pub suffixes: Vec<String>,
    /// 이름 어디에 있어도 맞음 (`볶음`·`찌개`·`덮밥` …).
    pub contains: Vec<String>,
}

static RULES: LazyLock<IngredientRules> = LazyLock::new(|| {
    serde_json::from_str(INGREDIENT_RULES_JSON).expect("ingredient_rules.json must be valid")
});

/// 공유 매칭 표 (처음 쓸 때 한 번 읽는다).
pub fn rules() -> &'static IngredientRules {
    &RULES
}

fn has(list: &[String], s: &str) -> bool {
    list.iter().any(|x| x == s)
}

static BRACKET_RE: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"\([^)]*\)|\[[^\]]*\]|\{[^}]*\}").unwrap());
static SEPARATOR_RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"[,/·+&_\-~:;]").unwrap());
static TRAILING_QTY_RE: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(
        r"\d[\d.,/]*(kg|g|ml|l|개입|개|구|모|팩|봉지|봉|단|근|마리|인분|입|캔|병|알|쪽|컵|큰술|작은술)?$",
    )
    .unwrap()
});

/// 정규화한 이름: 낱말 목록과 공백 없이 이은 전체.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct NormalizedName {
    pub tokens: Vec<String>,
    pub full: String,
}

fn strip_token(token: &str) -> Option<String> {
    let t = TRAILING_QTY_RE.replace(token, "").to_string();
    if t.is_empty() || t.chars().next().is_some_and(|c| c.is_ascii_digit()) {
        return None;
    }
    let r = rules();
    if has(&r.modifier_tokens, &t) {
        return None;
    }
    for p in &r.modifier_prefixes {
        if let Some(rest) = t.strip_prefix(p.as_str())
            && rest.chars().count() >= 2
        {
            return Some(rest.to_string());
        }
    }
    Some(t)
}

/// 소문자, 괄호 내용 제거, 수량(`15구`·`300g`)·수식어(`국산`·`다진`·`냉동`·`손질`·`깐` …) 제거, 공백 제거.
pub fn normalize(name: &str) -> NormalizedName {
    let lower = name.to_lowercase();
    let no_brackets = BRACKET_RE.replace_all(&lower, " ");
    let spaced = SEPARATOR_RE.replace_all(&no_brackets, " ");
    let tokens: Vec<String> = spaced.split_whitespace().filter_map(strip_token).collect();
    let full = if tokens.is_empty() {
        // 수식어만 있는 이름(`생`)은 원래 글자로 맞춘다.
        spaced.split_whitespace().collect::<String>()
    } else {
        tokens.concat()
    };
    NormalizedName { tokens, full }
}

/// 동의어 묶음의 대표 이름 (없으면 그대로).
pub fn canonical(word: &str) -> &str {
    rules()
        .synonym_groups
        .iter()
        .find(|g| has(g, word))
        .map(|g| g[0].as_str())
        .unwrap_or(word)
}

fn synonyms_of(word: &str) -> Vec<&str> {
    match rules().synonym_groups.iter().find(|g| has(g, word)) {
        Some(g) => g.iter().map(String::as_str).collect(),
        None => vec![word],
    }
}

/// 금지 쌍에 걸리면 `true` (서로 다른 재료).
pub fn is_denied(a: &str, b: &str) -> bool {
    rules().deny_pairs.iter().any(|(x, y)| {
        let only_x = |s: &str| s.contains(x.as_str()) && !s.contains(y.as_str());
        (only_x(a) && b.contains(y.as_str())) || (only_x(b) && a.contains(y.as_str()))
    })
}

fn char_len(s: &str) -> usize {
    s.chars().count()
}

/// 맛·복합 접두어 낱말인지 (같거나, 2글자 이상 접두어로 시작: `딸기맛`).
fn is_flavour_word(word: &str) -> bool {
    rules()
        .flavour_prefixes
        .iter()
        .any(|w| word == w || (char_len(w) >= 2 && word.starts_with(w.as_str())))
}

/// 끝 일치에서 앞에 붙은 말이 맛·복합 접두어인지 (같거나, 2글자 이상 접두어로 시작·끝남).
fn is_blocked_extra(extra: &str) -> bool {
    rules().flavour_prefixes.iter().any(|w| {
        extra == w
            || (char_len(w) >= 2 && (extra.starts_with(w.as_str()) || extra.ends_with(w.as_str())))
    })
}

/// 85점 낱말 일치: 여러 낱말 이름 `multi` 의 낱말 하나가 `single` 전체와 같고, 그 낱말 뒤에 가공품 낱말·앞에
/// 맛 접두어·다른 낱말에 금지 쌍이 없을 때.
fn word_match(multi: &NormalizedName, single: &str) -> bool {
    if multi.tokens.len() < 2 {
        return false;
    }
    let target = canonical(single);
    let r = rules();
    multi.tokens.iter().enumerate().any(|(k, t)| {
        canonical(t) == target
            && !multi.tokens[k + 1..]
                .iter()
                .any(|o| has(&r.processed_words, o))
            && !multi.tokens[..k].iter().any(|o| is_flavour_word(o))
            && !multi
                .tokens
                .iter()
                .enumerate()
                .any(|(j, o)| j != k && is_denied(single, o))
    })
}

fn generic_covers(required: &str, inventory: &NormalizedName) -> bool {
    let req = canonical(required);
    rules().generic_groups.iter().any(|(generic, specifics)| {
        generic == req
            && specifics.iter().any(|s| {
                inventory.full.ends_with(s.as_str())
                    || inventory.tokens.iter().any(|t| t.ends_with(s.as_str()))
            })
    })
}

/// 70점 끝 일치: 필요한 재료가 짧은 쪽이고, 냉장고 품목 이름이 그 이름(또는 동의어, 2글자 이상)으로 끝나며
/// 앞에 붙은 말이 맛·복합 접두어가 아님.
fn suffix_match(required: &str, inventory: &str) -> bool {
    if char_len(required) >= char_len(inventory) {
        return false;
    }
    synonyms_of(required).into_iter().any(|s| {
        char_len(s) >= 2
            && inventory
                .strip_suffix(s)
                .is_some_and(|extra| !is_blocked_extra(extra))
    })
}

/// 60점 앞부분 일치: 짧은 쪽(2글자 이상)이 긴 쪽의 앞과 같고 나머지가 허용 꼬리.
fn prefix_match(a: &str, b: &str) -> bool {
    let (short, long) = if char_len(a) <= char_len(b) {
        (a, b)
    } else {
        (b, a)
    };
    if char_len(short) < 2 {
        return false;
    }
    match long.strip_prefix(short) {
        Some(rest) if !rest.is_empty() => has(&rules().prefix_allowed_tails, rest),
        _ => false,
    }
}

/// 필요한 재료 이름과 냉장고 품목 이름의 일치 점수 (`None` = 다른 재료). 모듈 설명의 점수 표 참고.
pub fn match_score(required: &str, inventory: &str) -> Option<u8> {
    let r = normalize(required);
    let i = normalize(inventory);
    if r.full.is_empty() || i.full.is_empty() {
        return None;
    }
    if r.full == i.full {
        return Some(100);
    }
    if canonical(&r.full) == canonical(&i.full) {
        return Some(95);
    }
    if is_denied(&r.full, &i.full) {
        return None;
    }
    if word_match(&i, &r.full) || word_match(&r, &i.full) {
        return Some(85);
    }
    if generic_covers(&r.full, &i) {
        return Some(80);
    }
    if suffix_match(&r.full, &i.full) {
        return Some(70);
    }
    if prefix_match(&r.full, &i.full) {
        return Some(60);
    }
    None
}

/// Phase 146: 못 먹는 재료 확인 — 점수가 있거나, 못 먹는 재료(2글자 이상, 동의어 포함)를 이름이 품고 금지 쌍이
/// 아니면 `true` (`땅콩` ↔ `땅콩버터`, `새우` ↔ `새우깡`). 매칭 오판 수정으로 앞·끝 일치가 좁아져도 "이 재료로
/// 만든 재료"는 계속 뺀다.
pub fn avoid_hit(avoid: &str, name: &str) -> bool {
    let n = normalize(name).full;
    avoid_terms(avoid).into_iter().any(|term| {
        let a = normalize(term).full;
        // 예외 쌍: 못 먹는 말을 품지만 다른 음식이다 (`국수` ↔ `쌀국수`)
        let words = synonyms_of(&a);
        if AVOID_SAFE_PAIRS
            .iter()
            .any(|(x, y)| words.contains(x) && n.contains(y))
        {
            return false;
        }
        match_score(term, name).is_some() || avoid_contains(&a, &n)
    })
}

/// Phase 196: 못 먹는 재료와, 그것이 묶음 말(`유제품` → 우유·치즈·버터…)이거나 포함 규칙을 쓸 수 없는 한 글자
/// 재료(`게` → 꽃게·게살·게장…)일 때 가리키는 이름들. 정리·동의어 맞춤 뒤 비교한다.
pub fn avoid_terms(avoid: &str) -> Vec<&str> {
    let mut terms = vec![avoid];
    let Some(members) = avoid_group_members(avoid) else {
        return terms;
    };
    // Phase 197: 묶음 안의 이름이 다른 묶음의 이름이면 한 번 더 넓힌다(`해산물` → `생선` → 고등어…)
    for name in members {
        let nested = avoid_group_members(name).map(Vec::as_slice).unwrap_or(&[]);
        for term in std::iter::once(name).chain(nested) {
            if !terms.contains(&term.as_str()) {
                terms.push(term.as_str());
            }
        }
    }
    terms
}

fn avoid_group_members(word: &str) -> Option<&'static Vec<String>> {
    let full = normalize(word).full;
    let key = canonical(&full);
    if key.is_empty() {
        return None;
    }
    rules()
        .avoid_groups
        .iter()
        .find(|(group, _)| canonical(&normalize(group).full) == key)
        .map(|(_, names)| names)
}

/// Phase 192: 못 먹는 말을 품지만 그 재료로 만든 것은 아닌 이름 (`버터` ↔ `땅콩버터`).
/// Phase 195: `배추` ↔ `양배추`(다른 채소), `고추` ↔ `고추냉이`(와사비).
pub const AVOID_SAFE_PAIRS: [(&str, &str); 10] = [
    ("버터", "땅콩버터"),
    ("배추", "양배추"),
    ("고추", "고추냉이"),
    // Phase 196: `밀` 을 피할 때 넓히는 `국수` 에 쌀국수는 넣지 않는다
    ("국수", "쌀국수"),
    // Phase 197: 묶음 말을 넓힌 이름이 다른 음식 이름에 들어 있는 경우
    ("라면", "쌀라면"),
    ("크림", "코코넛크림"),
    ("가재", "가재미"),
    ("대구", "대구막창"),
    ("대구", "대구식"),
    ("매운", "안매운"),
];
/// Phase 195: 사이시옷으로 글자가 달라지는 말 (`고추` → `고춧가루`).
pub const AVOID_SPELLING_VARIANTS: [(&str, &str); 2] = [("고춧", "고추"), ("만둣", "만두")];
/// Phase 195: 형태만 다른 같은 재료 (`참치 통조림`, `카레가루`) — LLM 품목 번호 확인에서 막지 않는다.
pub const LLM_ID_FORM_WORDS: [&str; 3] = ["통조림", "가루", "분말"];

/// Phase 195: 메뉴 이름에서 재료가 아닌 말 (`세 가지 나물`, `오리엔탈 샐러드`, `감자탕`).
static TITLE_NON_INGREDIENT_RE: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?:한|두|세|네|몇|여러|[0-9]+)\s*가지|오리엔탈|오리지널|감자탕").unwrap()
});

/// Phase 192: `text`(정리된 이름, 공백 없음)가 못 먹는 재료나 동의어(2글자 이상)를 품는지. 금지 쌍은 보지 않는다 —
/// 금지 쌍은 냉장고 품목으로 서로 다르다는 뜻(`새우` ≠ `새우젓`)이지, 그 재료를 피하는 사람에게 안전하다는 뜻이 아니다.
pub fn avoid_contains(avoid: &str, text: &str) -> bool {
    if avoid.is_empty() || text.is_empty() {
        return false;
    }
    let mut text = text.to_string();
    for (variant, plain) in AVOID_SPELLING_VARIANTS {
        text = text.replace(variant, plain);
    }
    let text = text.as_str();
    synonyms_of(avoid).into_iter().any(|s| {
        char_len(s) >= 2
            && text.contains(s)
            && !AVOID_SAFE_PAIRS
                .iter()
                .any(|(x, y)| s == *x && text.contains(y))
    })
}

/// Phase 192: 메뉴 이름이 못 먹는 재료를 가리킨다 (`새우볶음밥`).
pub fn avoid_hit_title(avoid: &str, title: &str) -> bool {
    let cleaned = TITLE_NON_INGREDIENT_RE.replace_all(title, " ");
    let compact: String = cleaned.split_whitespace().collect();
    avoid_terms(avoid)
        .into_iter()
        .any(|term| avoid_contains(&normalize(term).full, &compact))
}

/// LLM 이 준 `matched_item_id` 확인용 느슨한 일치: 점수가 있거나, 금지 쌍이 아니면서 흔한 말(`고기` 등)이
/// 아닌 2글자 이상을 함께 품는다. LLM 은 냉장고 목록을 보고 골랐으므로 이름 맞추기보다 조금 너그럽다.
/// Phase 193: 냉장고 품목 이름이 필요한 말을 품고는 있지만 맛 표현이거나 가공품인 경우(`딸기 우유`,
/// `소고기 다시다`, `바나나맛우유`, `계란과자`). 이름만으로 맞출 때 이미 막는 것들이라, LLM 이 준 id 로
/// 되살리지 않는다.
fn llm_id_blocked(required: &str, inventory: &NormalizedName) -> bool {
    let target = canonical(required);
    let processed = &rules().processed_words;
    let full_only = [inventory.full.clone()];
    let tokens: &[String] = if inventory.tokens.is_empty() {
        &full_only
    } else {
        &inventory.tokens
    };
    let is_form = |t: &str| LLM_ID_FORM_WORDS.contains(&t);
    if tokens.iter().any(|t| canonical(t) == target) && !word_match(inventory, required) {
        // 형태 말만 뒤따르면(`참치 통조림`) 같은 재료다
        let mut others = tokens.iter().filter(|t| canonical(t) != target).peekable();
        if others.peek().is_some() && others.all(|t| is_form(t)) {
            return false;
        }
        return tokens.len() >= 2;
    }
    tokens.iter().any(|token| {
        synonyms_of(required).into_iter().any(|s| {
            if char_len(s) < 2 || s == token {
                return false;
            }
            let flavoured = token.strip_suffix(s).is_some_and(is_blocked_extra);
            let processed_product = token
                .strip_prefix(s)
                .is_some_and(|rest| has(processed, rest) && !is_form(rest));
            flavoured || processed_product
        })
    })
}

/// Phase 230: LLM 이 준 `matched_item_id` 의 품목이 필요한 재료와 "분명히 다른 재료"인지.
/// 금지 쌍([`is_denied`])이거나 맛 표현·가공품([`llm_id_blocked`])이면 `true` (이름이 비어도 `true`).
/// `false` 는 "같다고 확인되지는 않았지만 막을 근거도 없음"(`무` ↔ `조선무`, `생선` ↔ `고등어`)이다.
/// 워커 `ingredient_match.llm_id_denied` 와 같은 규칙.
pub fn llm_id_denied(required: &str, inventory: &str) -> bool {
    let r = normalize(required).full;
    let i = normalize(inventory);
    r.is_empty() || i.full.is_empty() || is_denied(&r, &i.full) || llm_id_blocked(&r, &i)
}

pub fn compatible_for_llm_id(required: &str, inventory: &str) -> bool {
    if match_score(required, inventory).is_some() {
        return true;
    }
    let r = normalize(required).full;
    let i_norm = normalize(inventory);
    let i = i_norm.full.clone();
    if r.is_empty() || i.is_empty() || is_denied(&r, &i) || llm_id_blocked(&r, &i_norm) {
        return false;
    }
    let chars: Vec<char> = r.chars().collect();
    chars.windows(2).any(|w| {
        let bigram: String = w.iter().collect();
        !has(&rules().generic_bigrams, &bigram) && i.contains(&bigram)
    })
}

/// 필요한 재료 이름에 가장 잘 맞는 냉장고 품목 (점수, id). 점수가 같으면 앞(긴급도순) 품목.
pub fn best_match_scored<'a, I>(required: &str, candidates: I) -> Option<(u8, i64)>
where
    I: IntoIterator<Item = (i64, &'a str)>,
{
    let mut best: Option<(u8, i64)> = None;
    for (id, name) in candidates {
        if let Some(score) = match_score(required, name)
            && best.is_none_or(|(b, _)| score > b)
        {
            best = Some((score, id));
        }
    }
    best
}

/// 필요한 재료 이름에 가장 잘 맞는 냉장고 품목 id. 점수가 같으면 앞(긴급도순) 품목.
pub fn best_match<'a, I>(required: &str, candidates: I) -> Option<i64>
where
    I: IntoIterator<Item = (i64, &'a str)>,
{
    best_match_scored(required, candidates).map(|(_, id)| id)
}

/// Phase 150: 메뉴 이름 → 메뉴 종류. 정규화한 이름([`crate::ai::menu_history::normalize_title`])에서 표의 낱말
/// (`suffixes` 는 이름 끝에서만, `contains` 는 어디서나) 중 가장 뒤에서 끝나는 것을 고르고, 같으면 긴 낱말,
/// 그다음 앞선 규칙. 없으면 `기타`. (`김치볶음밥` → 밥, `제육볶음` → 볶음, `된장찌개` → 국물, `탕수육` → 기타)
pub fn classify_dish_type(title: &str) -> &'static str {
    let r = rules();
    let key = crate::ai::menu_history::normalize_title(title);
    let key_len = char_len(&key);
    let mut best: Option<((usize, usize, i64), &'static str)> = None;
    if key.is_empty() {
        return r.dish_type_other.as_str();
    }
    for (index, rule) in r.dish_types.iter().enumerate() {
        let rank = -(index as i64);
        let mut cands: Vec<(usize, usize, i64)> = Vec::new();
        for kw in rule.suffixes.iter().filter(|k| !k.is_empty()) {
            if key.ends_with(kw.as_str()) {
                cands.push((key_len, char_len(kw), rank));
            }
        }
        for kw in rule.contains.iter().filter(|k| !k.is_empty()) {
            if let Some(pos) = key.rfind(kw.as_str()) {
                cands.push((char_len(&key[..pos]) + char_len(kw), char_len(kw), rank));
            }
        }
        for cand in cands {
            if best.is_none_or(|(b, _)| cand > b) {
                best = Some((cand, rule.dish_type.as_str()));
            }
        }
    }
    best.map_or(r.dish_type_other.as_str(), |(_, t)| t)
}

// ---------------------------------------------------------------------------
// Phase 249: 그대로 먹는 재료 · 실제로 없는 요리 이름 (워커 `ingredient_match.py` 와 같은 규칙)
// ---------------------------------------------------------------------------

/// Phase 249: 거른 사유 — 그대로 먹는 재료(과일·간식·음료)에 조리법을 붙인 제목.
pub const UNREAL_AS_IS: &str = "as_is";
/// Phase 249: 거른 사유 — 재료 이름 3개 이상을 늘어놓고 요리 낱말을 붙인 제목.
pub const UNREAL_INGREDIENT_LIST: &str = "ingredient_list";
/// Phase 249: 제목에 재료가 이만큼 이상 나열되면 재료 나열 제목으로 본다.
pub const INGREDIENT_LIST_MIN: usize = 3;
/// Phase 267: 실제 요리 목록에 없는 제목에만 거는 사유(워커 `ingredient_match.py` 의 같은 이름 상수) —
/// 재료 두 개에 요리 낱말을 붙인 제목.
pub const UNREAL_INGREDIENT_PAIR: &str = "ingredient_pair";
/// Phase 267: 목록의 요리 앞에 그 요리에 넣지 않는 재료를 붙인 제목.
pub const UNREAL_FOREIGN_PREFIX: &str = "foreign_prefix";
/// Phase 267: 목록에 없는 제목은 재료가 이만큼 이상 나열되면 건다.
pub const INGREDIENT_PAIR_MIN: usize = 2;
/// Phase 267: 다른 메뉴가 모자라고 목록의 후보로도 채울 수 없을 때 되살릴 수 있는 사유(덜 심한 쪽).
pub const UNREAL_RESTORABLE: [&str; 3] = [
    UNREAL_INGREDIENT_LIST,
    UNREAL_INGREDIENT_PAIR,
    UNREAL_FOREIGN_PREFIX,
];
/// Phase 267: 세부 사유 전체(실행 요약에 수를 적는 순서).
pub const UNREAL_KINDS: [&str; 4] = [
    UNREAL_AS_IS,
    UNREAL_INGREDIENT_LIST,
    UNREAL_INGREDIENT_PAIR,
    UNREAL_FOREIGN_PREFIX,
];

/// Phase 249: 그대로 먹는 재료(과일·간식·음료·디저트)인지. 냉장고에서 빼지는 않고, 임박 재료 우선
/// 대상에서 빼고 프롬프트에 `as_is` 로 표시하는 데 쓴다.
///
/// - 마지막 낱말이나 전체가 `not_names`(배추·감자·사과식초·포도씨유 …)로 시작하거나 `not_exact`(포도주)와
///   같으면 아니다.
/// - 마지막 낱말(또는 전체)이 `names` 와 같거나, 2글자 이상 이름으로 끝나면 맞다(`청포도`·`오렌지주스`).
///   한 글자 이름(`배`·`감`·`귤`)은 같을 때만.
/// - 분류가 `categories`(BEVERAGE)면 맞다. 단, 마지막 낱말이 `category_exceptions`(우유·육수·맛술 …)로
///   끝나고 전체가 맛 접두어(`딸기`·`바나나` …)로 시작하지 않으면 요리 재료로 본다.
pub fn is_eat_as_is(name: &str, category: &str) -> bool {
    let r = rules();
    let e = &r.eat_as_is;
    let nn = normalize(name);
    let Some(last) = nn.tokens.last() else {
        return false;
    };
    // Phase 267: `not_names`(감자 …)로 시작해도 그대로 먹는 이름(`감자칩`)
    if has(&e.exact_names, last) || has(&e.exact_names, &nn.full) {
        return true;
    }
    if e.not_names
        .iter()
        .any(|x| last.starts_with(x.as_str()) || nn.full.starts_with(x.as_str()))
        || has(&e.not_exact, last)
        || has(&e.not_exact, &nn.full)
    {
        return false;
    }
    if e.names
        .iter()
        .any(|n| last == n || nn.full == *n || (char_len(n) >= 2 && last.ends_with(n.as_str())))
    {
        return true;
    }
    let cat = category.trim();
    if !e.categories.iter().any(|c| c.eq_ignore_ascii_case(cat)) {
        return false;
    }
    let flavoured = r
        .flavour_prefixes
        .iter()
        .any(|p| char_len(p) >= 2 && nn.full.starts_with(p.as_str()));
    let exception = e
        .category_exceptions
        .iter()
        .any(|x| last.ends_with(x.as_str()));
    !(exception && !flavoured)
}

/// Phase 249: 제목 낱말 — 소문자, 괄호 내용 제거, 글자·숫자가 아닌 곳에서 나눈다.
pub fn title_tokens(title: &str) -> Vec<String> {
    let lower = title.to_lowercase();
    let no_brackets = BRACKET_RE.replace_all(&lower, " ");
    no_brackets
        .split(|c: char| !c.is_alphanumeric())
        .filter(|t| !t.is_empty())
        .map(str::to_string)
        .collect()
}

/// Phase 249: 제목에 조리법·요리 낱말이 있는지. 두 글자 이상 낱말은 어느 낱말 끝에서나, 한 글자
/// (`전`·`국`·`탕`·`찜`·`죽`)는 마지막 낱말 끝에서만 본다. `설탕` 같은 예외 낱말은 건너뛴다.
pub fn has_dish_word(tokens: &[String]) -> bool {
    has_dish_word_skipping(tokens, &[])
}

/// Phase 249: [`has_dish_word`] 와 같되 `skip` 에 있는 낱말은 요리 낱말로 치지 않는다 — 재료 이름이
/// 요리 낱말로 끝날 뿐인 낱말(`콩나물`·`숙주나물`)을 건너뛰는 데 쓴다.
pub fn has_dish_word_skipping(tokens: &[String], skip: &[String]) -> bool {
    let e = &rules().eat_as_is;
    tokens.iter().enumerate().any(|(i, t)| {
        !has(&e.dish_word_exceptions, t)
            && !has(skip, t)
            && e.dish_words.iter().any(|w| {
                !w.is_empty()
                    && t.ends_with(w.as_str())
                    && (char_len(w) >= 2 || i + 1 == tokens.len())
            })
    })
}

fn as_is_name_in_token(token: &str, name: &str) -> bool {
    if token == name {
        return true;
    }
    match char_len(name) {
        0 => false,
        1 => token
            .strip_prefix(name)
            .is_some_and(|rest| has(&rules().eat_as_is.dish_words, rest)),
        2 => token.starts_with(name) || token.ends_with(name),
        _ => token.contains(name),
    }
}

/// Phase 249 (C1): 그대로 먹는 재료에 조리법을 붙인 제목인지 (`샤인머스켓 미나리 오리엔탈 무침`).
/// 요리에도 쓰는 이름(`cook_ok_names`)은 보지 않고, `title_allow`(과일샐러드·수박화채 …)는 통과시킨다.
pub fn title_uses_eat_as_is(title: &str) -> bool {
    let e = &rules().eat_as_is;
    let key = crate::ai::menu_history::normalize_title(title);
    if e.title_allow
        .iter()
        .any(|a| !a.is_empty() && key.contains(a.as_str()))
    {
        return false;
    }
    let tokens = title_tokens(title);
    if !has_dish_word(&tokens) {
        return false;
    }
    tokens.iter().any(|t| {
        !e.not_names.iter().any(|x| t.starts_with(x.as_str()))
            && !has(&e.not_exact, t)
            && e.names
                .iter()
                .filter(|n| !has(&e.cook_ok_names, n))
                .any(|n| as_is_name_in_token(t, n))
    })
}

/// Phase 267 (워커 `title_has_as_is_token`): 제목 낱말에 그대로 먹는 재료가 있는지 — [`title_uses_eat_as_is`]
/// 에서 요리 낱말이 있어야 한다는 조건만 뺀 것(`샤인머스켓 샐러드`). 실제 요리 목록에 없는 제목에만 쓴다.
pub fn title_has_as_is_token(title: &str) -> bool {
    if title_allowed(title) {
        return false;
    }
    let e = &rules().eat_as_is;
    title_tokens(title).iter().any(|t| {
        has(&e.exact_names, t)
            || (!e.not_names.iter().any(|x| t.starts_with(x.as_str()))
                && !has(&e.not_exact, t)
                && e.names
                    .iter()
                    .filter(|n| !has(&e.cook_ok_names, n))
                    .any(|n| as_is_name_in_token(t, n)))
    })
}

/// Phase 267 (워커 `title_allowed`): 정규화한 제목에 `title_allow`(그대로 먹는 재료가 들어가도 실제로 있는
/// 요리: 과일샐러드·파인애플볶음밥)의 말이 들어 있는지.
pub fn title_allowed(title: &str) -> bool {
    let key = crate::ai::menu_history::normalize_title(title);
    rules()
        .eat_as_is
        .title_allow
        .iter()
        .any(|a| !a.is_empty() && key.contains(a.as_str()))
}

/// Phase 267 (워커 `has_dish_form`): 제목이 요리 꼴인지 — 요리 낱말([`has_dish_word_skipping`])이 있거나,
/// 마지막 낱말(재료 이름과 같은 낱말 `skip` 은 제외)이 메뉴 종류 표로 분류된다(`파스타`·`그라탕`·`샐러드`).
pub fn has_dish_form(tokens: &[String], skip: &[String]) -> bool {
    if has_dish_word_skipping(tokens, skip) {
        return true;
    }
    match tokens.last() {
        Some(last) if !has(skip, last) => {
            classify_dish_type(last) != rules().dish_type_other.as_str()
        }
        _ => false,
    }
}

/// Phase 249 (C2): 제목에 나열된 서로 다른 재료 수. `names` 는 그 메뉴의 재료 이름(보유·부족 재료와 맞춘
/// 냉장고 품목 이름). 기본 양념(`pantry_aliases`)·소스 이름(`sauce_names`)과 한 글자 이름은 세지 않는다.
///
/// 재료마다 (가) 정규화한 이름·낱말·동의어(2글자 이상) 중 가장 긴 것이 정규화한 제목에 들어 있으면 그 말을,
/// (나) 없으면 제목 낱말(2글자 이상) 중 가장 긴 것이 재료 이름의 앞이나 끝이면 그 낱말을 한 번 센다.
/// 센 말이 다른 센 말 안에 들어 있으면(`버섯` ⊂ `느타리버섯`) 하나로 친다.
pub fn title_ingredient_count(title: &str, names: &[&str]) -> usize {
    title_ingredient_count_with(title, names, &[])
}

/// Phase 267 (워커 `title_ingredient_count` 의 `exact_single`): [`title_ingredient_count`] 와 같되, 한 글자
/// 이름(`김`)도 `exact_single`(냉장고 품목의 정규화한 이름)에 있고 제목 낱말이 그 이름이거나 그 이름 + 요리
/// 낱말(`김말이`)이면 센다.
pub fn title_ingredient_count_with(title: &str, names: &[&str], exact_single: &[String]) -> usize {
    let r = rules();
    let key = crate::ai::menu_history::normalize_title(title);
    let all_tokens = title_tokens(title);
    let mut tokens = all_tokens.clone();
    tokens.retain(|t| char_len(t) >= 2);
    tokens.sort_by_key(|t| std::cmp::Reverse(char_len(t)));
    let mut spans: Vec<String> = Vec::new();
    for name in names {
        let nn = normalize(name);
        if char_len(&nn.full) == 1
            && has(exact_single, &nn.full)
            && !spans.contains(&nn.full)
            && all_tokens.iter().any(|t| {
                *t == nn.full
                    || t.strip_prefix(nn.full.as_str())
                        .is_some_and(|rest| has(&r.eat_as_is.dish_words, rest))
            })
        {
            spans.push(nn.full);
            continue;
        }
        if char_len(&nn.full) < 2
            || r.pantry_aliases.iter().any(|(a, _)| *a == nn.full)
            || has(&r.eat_as_is.sauce_names, &nn.full)
        {
            continue;
        }
        let mut keys: Vec<&str> = vec![nn.full.as_str()];
        keys.extend(nn.tokens.iter().map(String::as_str));
        keys.extend(synonyms_of(&nn.full));
        for t in &nn.tokens {
            keys.extend(synonyms_of(t));
        }
        keys.retain(|k| char_len(k) >= 2);
        keys.sort_by_key(|k| std::cmp::Reverse(char_len(k)));
        let span = keys
            .iter()
            .find(|k| key.contains(**k))
            .map(|k| k.to_string())
            .or_else(|| {
                tokens
                    .iter()
                    .find(|t| nn.full.starts_with(t.as_str()) || nn.full.ends_with(t.as_str()))
                    .cloned()
            });
        if let Some(span) = span
            && !spans.contains(&span)
        {
            spans.push(span);
        }
    }
    spans
        .iter()
        .filter(|s| !spans.iter().any(|o| o != *s && o.contains(s.as_str())))
        .count()
}

/// Phase 249: 실제로 없는 요리로 보이는 제목이면 사유([`UNREAL_AS_IS`]·[`UNREAL_INGREDIENT_LIST`]),
/// 아니면 `None`. `check_as_is=false` 면 C1(그대로 먹는 재료 + 조리법)을 보지 않는다 — 사용자가 그 재료를
/// 직접 골랐을 때. 재료 나열(C2)을 볼 때는 재료 이름과 같은 제목 낱말을 요리 낱말로 치지 않는다
/// (`콩나물 김치 라면` 의 `콩나물` 은 `나물` 요리가 아니다).
pub fn unreal_title_reason(
    title: &str,
    ingredient_names: &[&str],
    check_as_is: bool,
) -> Option<&'static str> {
    if check_as_is && title_uses_eat_as_is(title) {
        return Some(UNREAL_AS_IS);
    }
    let mut skip: Vec<String> = Vec::new();
    for name in ingredient_names {
        let nn = normalize(name);
        skip.push(nn.full);
        skip.extend(nn.tokens);
    }
    if has_dish_word_skipping(&title_tokens(title), &skip)
        && title_ingredient_count(title, ingredient_names) >= INGREDIENT_LIST_MIN
    {
        return Some(UNREAL_INGREDIENT_LIST);
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn normalize_strips_parentheses_quantities_and_modifiers() {
        let cases = [
            ("유정란 계란 15구", "유정란계란"),
            ("마늘(다진마늘)", "마늘"),
            ("국산 다진 마늘", "마늘"),
            ("냉동 손질 오징어 300g", "오징어"),
            ("깐마늘", "깐마늘"),
            ("다진마늘", "마늘"),
            ("생강", "생강"),
            ("두부 1모", "두부"),
            ("우유1l", "우유"),
            ("Cheese 슬라이스", "cheese"),
            ("생", "생"),
        ];
        for (raw, full) in cases {
            assert_eq!(normalize(raw).full, full, "{raw}");
        }
    }

    #[test]
    fn match_score_table() {
        let cases: [(&str, &str, Option<u8>); 34] = [
            ("계란", "계란", Some(100)),
            ("달걀", "계란", Some(95)),
            ("쇠고기", "소고기", Some(95)),
            ("파", "대파", Some(95)),
            ("쪽파", "대파 1단", Some(95)),
            ("계란", "유정란 계란 15구", Some(85)),
            ("달걀", "유정란 계란", Some(85)),
            ("돼지고기", "삼겹살", Some(80)),
            ("돼지고기", "대패삼겹살", Some(80)),
            ("닭고기", "닭가슴살 1kg", Some(80)),
            ("두부", "부침두부", Some(80)),
            ("고추", "청양고추", Some(70)),
            ("마늘", "깐마늘", Some(70)),
            ("간장", "진간장", Some(70)),
            ("돼지고기", "돼지고기 앞다리살", Some(85)),
            ("김치", "배추김치", Some(95)), // Phase 163: 동의어 묶음
            ("우유", "서울우유", Some(70)),
            ("양파", "양파", Some(100)),
            // 금지 쌍
            ("파", "양파", None),
            ("대파", "양파", None),
            ("파", "파프리카", None),
            ("고추", "고추장", None),
            ("고추", "고춧가루", None),
            ("청양고추", "고추장", None),
            ("간장", "된장", None),
            ("마늘", "마늘종", None),
            ("배추", "배추김치", None),
            // 경계 규칙: 한 글자는 부분 일치하지 않음, 가공품 꼬리
            ("무", "알타리무", None),
            ("레몬", "레몬즙", None),
            ("감자", "감자전분", None),
            // 하위 → 상위는 맞추지 않음
            ("삼겹살", "돼지고기", None),
            ("소고기", "돼지고기", None),
            ("우유", "두유", None),
            ("", "계란", None),
        ];
        for (req, inv, expected) in cases {
            assert_eq!(match_score(req, inv), expected, "{req} vs {inv}");
        }
    }

    #[test]
    fn best_match_prefers_higher_score_then_order() {
        let inv = [(1, "양파"), (2, "대파"), (3, "쪽파")];
        assert_eq!(best_match("파", inv), Some(2));
        let inv = [(1, "고추장"), (2, "청양고추")];
        assert_eq!(best_match("고추", inv), Some(2));
        let inv = [(1, "고추장")];
        assert_eq!(best_match("고추", inv), None);
        let inv = [(5, "부침두부"), (6, "두부")];
        assert_eq!(best_match("두부", inv), Some(6));
    }

    #[test]
    fn llm_id_check_is_looser_but_respects_deny_pairs() {
        assert!(compatible_for_llm_id("소고기", "한우 불고기용"));
        assert!(compatible_for_llm_id("김치", "묵은지 김치"));
        assert!(compatible_for_llm_id("애호박", "호박"));
        assert!(!compatible_for_llm_id("고추", "고추장"));
        assert!(!compatible_for_llm_id("파", "양파"));
        assert!(!compatible_for_llm_id("소고기", "돼지고기"));
        assert!(!compatible_for_llm_id("계란", "우유"));
    }

    #[test]
    fn deny_rule_is_symmetric() {
        for (x, y) in &rules().deny_pairs {
            assert!(is_denied(x, y), "{x}/{y}");
            assert!(is_denied(y, x), "{y}/{x}");
            assert!(!is_denied(y, y), "{y}/{y}");
        }
    }

    /// Phase 146: 코드 검토에서 나온 오판 (필요한 재료, 냉장고 품목) — 모두 다른 재료.
    pub(crate) const PHASE146_NON_MATCHES: [(&str, &str); 30] = [
        // 1. 띄어쓴 가공품 (낱말 일치 85)
        ("딸기", "딸기 우유"),
        ("사과", "사과 주스"),
        ("우유", "우유 식빵"),
        ("레몬", "레몬 즙"),
        ("토마토", "토마토 소스"),
        ("소고기", "소고기 다시다"),
        ("우유", "딸기 우유"),
        ("딸기 우유", "딸기"),
        // 2. 끝 일치 70 (양방향·맛 접두어)
        ("배추", "양배추"),
        ("양배추", "배추"),
        ("버터", "땅콩버터"),
        ("땅콩버터", "버터"),
        ("우유", "바나나우유"),
        ("우유", "초코우유"),
        ("크림", "아이스크림"),
        ("계란", "구운계란"),
        ("계란", "구운 계란"),
        ("청양고추", "고추"),
        // 3. 앞부분 일치 60 (허용 꼬리만)
        ("간장", "간장게장"),
        ("계란", "계란말이"),
        ("김치", "김치찌개"),
        ("두부", "두부조림"),
        ("치즈", "치즈케이크"),
        ("버터", "버터쿠키"),
        ("새우", "새우깡"),
        ("사과", "사과주스"),
        ("토마토", "토마토소스"),
        ("레몬", "레몬즙"),
        ("우유", "우유식빵"),
        ("소고기", "소고기다시다"),
    ];

    /// Phase 146: 계속 맞아야 하는 쌍 (필요한 재료, 냉장고 품목, 점수).
    pub(crate) const PHASE146_MATCHES: [(&str, &str, u8); 14] = [
        ("두부", "부침두부", 80),
        ("두부", "찌개두부", 80),
        ("고추", "청양고추", 70),
        ("마늘", "깐마늘", 70),
        ("간장", "진간장", 70),
        ("간장", "양조간장", 70),
        ("우유", "서울우유", 70),
        ("우유", "서울 우유 1l", 85),
        ("계란", "유정란 계란 15구", 85),
        ("돼지고기", "돼지고기 앞다리살", 85),
        ("치즈", "치즈 슬라이스", 100),
        ("치즈", "치즈큐브", 60),
        ("당근", "당근채", 60),
        ("소고기", "소고기 국거리", 85),
    ];

    #[test]
    fn phase146_false_positives_are_fixed() {
        for (req, inv) in PHASE146_NON_MATCHES {
            assert_eq!(match_score(req, inv), None, "{req} vs {inv}");
        }
        for (req, inv, score) in PHASE146_MATCHES {
            assert_eq!(match_score(req, inv), Some(score), "{req} vs {inv}");
        }
    }

    #[test]
    fn avoid_hit_still_covers_products_made_from_the_ingredient() {
        assert!(avoid_hit("땅콩", "땅콩버터"));
        assert!(avoid_hit("새우", "새우깡"));
        assert!(avoid_hit("우유", "딸기 우유"));
        assert!(avoid_hit("계란", "계란말이"));
        assert!(avoid_hit("돼지고기", "삼겹살"));
        assert!(!avoid_hit("파", "양파"));
        assert!(!avoid_hit("간장", "된장"));
        // Phase 192: 금지 쌍(냉장고 품목으로는 다른 재료)이어도 그 재료로 만든 것은 못 먹는 재료다
        for (avoid, name) in [
            ("새우", "새우젓"),
            ("두부", "순두부"),
            ("김치", "총각김치"),
            ("멸치", "멸치액젓"),
            ("치즈", "크림치즈"),
            ("오징어", "오징어채"),
        ] {
            assert!(avoid_hit(avoid, name), "{avoid} / {name}");
        }
        assert!(!avoid_hit("버터", "땅콩버터"));
        assert!(avoid_hit_title("새우", "새우 볶음밥"));
        assert!(!avoid_hit_title("파", "양파 볶음"));
        assert!(!avoid_hit_title("버터", "땅콩버터 토스트"));
        // Phase 193: LLM 이 준 id 로도 맛 표현·가공품은 같은 재료로 보지 않는다
        for (required, fridge) in [
            ("우유", "딸기 우유"),
            ("소고기", "소고기 다시다"),
            ("우유", "바나나맛우유"),
            ("계란", "계란과자"),
            ("토마토", "토마토소스"),
            ("치즈", "치즈케이크"),
        ] {
            assert!(
                !compatible_for_llm_id(required, fridge),
                "{required} / {fridge}"
            );
        }
        // Phase 195: 형태만 다른 보유 재료는 인정, 다른 재료는 빼지 않음, 메뉴 이름의 재료가 아닌 말
        for (required, fridge) in [
            ("참치", "동원 참치 통조림"),
            ("참치", "참치통조림"),
            ("카레", "카레가루"),
            ("카레", "카레 분말"),
            ("옥수수", "옥수수 통조림"),
            ("생강", "생강가루"),
        ] {
            assert!(
                compatible_for_llm_id(required, fridge),
                "{required} / {fridge}"
            );
        }
        assert!(!avoid_hit("배추", "양배추"));
        assert!(!avoid_hit("고추", "고추냉이"));
        assert!(avoid_hit("고추", "고춧가루"));
        assert!(avoid_hit("고추", "고추장"));
        assert!(avoid_hit("배추", "배추김치"));
        assert!(!avoid_hit_title("가지", "세 가지 나물 비빔밥"));
        assert!(avoid_hit_title("가지", "가지볶음"));
        assert!(!avoid_hit_title("오리", "오리엔탈 샐러드"));
        assert!(avoid_hit_title("오리", "오리불고기"));
        assert!(!avoid_hit_title("감자", "감자탕"));
        assert!(!avoid_hit_title("배추", "양배추 볶음"));
        // Phase 196: 묶음 말과 한 글자 재료를 구체적인 이름으로 넓혀 확인한다
        for (avoid, name) in [
            ("유제품", "우유"),
            ("유제품", "크림치즈"),
            ("견과류", "호두"),
            ("갑각류", "칵테일새우"),
            ("해산물", "오징어"),
            ("게", "꽃게"),
            ("게", "게맛살"),
            ("굴", "굴소스"),
            ("깨", "참깨"),
            ("콩", "두부"),
            ("콩", "콩나물"),
            ("밀", "밀가루"),
            ("밀", "소면"),
            ("닭", "닭가슴살"),
            ("돼지고기", "베이컨"),
            ("달걀", "마요네즈"),
            ("매운 것", "고추장"),
        ] {
            assert!(avoid_hit(avoid, name), "{avoid} / {name}");
        }
        for (avoid, name) in [
            ("유제품", "두유"),
            ("유제품", "땅콩버터"),
            ("게", "계란"),
            ("굴", "동굴"),
            ("깨", "깻잎"),
            ("콩", "땅콩"),
            ("콩", "간장"),
            ("밀", "쌀국수"),
            ("해산물", "미역"),
            ("돼지고기", "햄버거"),
        ] {
            assert!(!avoid_hit(avoid, name), "{avoid} / {name}");
        }
        assert!(avoid_hit_title("닭", "닭갈비"));
        assert!(avoid_hit_title("게", "꽃게탕"));
        assert!(!avoid_hit_title("게", "계란말이"));
        assert!(avoid_hit_title("유제품", "크림 파스타"));
        // Phase 197: 묶음 안의 묶음(해산물 → 생선·굴·게), 추가한 이름, 예외 쌍
        for (avoid, name) in [
            ("조개류", "굴소스"),
            ("해산물", "굴소스"),
            ("해산물", "삼치"),
            ("해산물", "꽃게"),
            ("해물", "오징어"),
            ("어패류", "바지락"),
            ("견과류", "잣죽"),
            ("밀", "빵가루"),
            ("닭", "찜닭"),
            ("닭고기", "닭육수"),
            ("유제품류", "치즈"),
            ("매운거", "고추장"),
            ("깨", "들기름"),
        ] {
            assert!(avoid_hit(avoid, name), "{avoid} / {name}");
        }
        for (avoid, name) in [
            ("유제품", "코코넛크림"),
            ("밀", "쌀라면"),
            ("갑각류", "가재미구이"),
            ("매운것", "안매운떡볶이"),
        ] {
            assert!(!avoid_hit(avoid, name), "{avoid} / {name}");
        }
        for (avoid, title) in [
            ("해산물", "대구탕"),
            ("해산물", "간장게장"),
            ("해산물", "해물파전"),
            ("밀", "만둣국"),
            ("닭", "안동찜닭"),
            ("조개류", "굴국밥"),
        ] {
            assert!(avoid_hit_title(avoid, title), "{avoid} / {title}");
        }
        assert!(!avoid_hit_title("생선", "대구막창"));
        assert!(!avoid_hit_title("유제품", "코코넛크림커리"));
        assert!(!avoid_hit_title("매운 것", "안매운 떡볶이"));
        // Phase 198: 추가한 이름과 묶음 안의 조개류
        for (avoid, name) in [
            ("해산물", "가리비"),
            ("해물", "꼬막"),
            ("해산물", "쭈꾸미"),
            ("해산물", "까나리액젓"),
            ("갑각류", "대하"),
            ("생선", "가자미"),
            ("생선", "황태"),
            ("돼지고기", "보쌈"),
        ] {
            assert!(avoid_hit(avoid, name), "{avoid} / {name}");
        }
        assert!(avoid_hit_title("해산물", "가리비찜"));
        assert!(!avoid_hit("해산물", "미역"));
        assert!(!avoid_hit("조개류", "굴비"));
        for (required, fridge) in [
            ("호박", "애호박"),
            ("우유", "서울우유 1L"),
            ("두부", "부침용 두부"),
        ] {
            assert!(
                compatible_for_llm_id(required, fridge),
                "{required} / {fridge}"
            );
        }
        assert!(!avoid_hit("버터", "땅콩버터"));
        assert!(!avoid_hit("무", "나무젓가락"));
    }

    #[test]
    fn best_match_scored_reports_score() {
        let inv = [(1, "서울우유"), (2, "우유")];
        assert_eq!(best_match_scored("우유", inv), Some((100, 2)));
        assert_eq!(best_match_scored("우유", [(1, "서울우유")]), Some((70, 1)));
        assert_eq!(best_match_scored("우유", [(1, "바나나우유")]), None);
    }

    #[test]
    fn rules_table_loads_with_expected_sizes() {
        let r = rules();
        assert_eq!(r.pantry_staples.len(), 16);
        assert_eq!(r.pantry_aliases.len(), 50); // Phase 163: 별칭 11개 추가, Phase 231: 물 별칭 4개
        assert!(r.deny_pairs.len() >= 19);
        for (_, canon) in &r.pantry_aliases {
            assert!(r.pantry_staples.contains(canon), "{canon}");
        }
    }

    /// Phase 146: Rust 표와 Python 워커 표가 같은 내용인지 (파싱한 JSON 비교).
    #[test]
    fn ingredient_rules_files_are_identical() {
        let root = std::path::Path::new(env!("CARGO_MANIFEST_DIR"));
        let rust: serde_json::Value = serde_json::from_str(
            &std::fs::read_to_string(root.join("src/ai/ingredient_rules.json")).unwrap(),
        )
        .unwrap();
        let python: serde_json::Value = serde_json::from_str(
            &std::fs::read_to_string(
                root.join("../legacy/fastapi-server/app/services/ingredient_rules.json"),
            )
            .unwrap(),
        )
        .unwrap();
        assert_eq!(rust, python);
        assert_eq!(
            rust,
            serde_json::from_str::<serde_json::Value>(INGREDIENT_RULES_JSON).unwrap()
        );
    }

    /// Phase 150: 메뉴 종류 표 (Python `DISH_TYPE_TABLE` 와 같은 표).
    #[test]
    fn dish_type_table() {
        let table = [
            ("김치볶음밥", "밥"),
            ("제육볶음", "볶음"),
            ("된장찌개", "국물"),
            ("돼지고기 김치찌개(2인분)", "국물"),
            ("콩나물국", "국물"),
            ("콩나물국밥", "국물"),
            ("닭볶음탕", "국물"),
            ("버섯전골", "국물"),
            ("양송이 수프", "국물"),
            ("감자조림", "조림"),
            ("고등어구이", "구이"),
            ("소고기 스테이크", "구이"),
            ("시금치나물", "무침/나물"),
            ("오이무침", "무침/나물"),
            ("배추겉절이", "무침/나물"),
            ("잔치국수", "면"),
            ("토마토 파스타", "면"),
            ("볶음우동", "면"),
            ("물냉면", "면"),
            ("볶음면", "면"),
            ("제육볶음 덮밥", "밥"),
            ("참치김밥", "밥"),
            ("전복죽", "밥"),
            ("버섯리조또", "밥"),
            ("오므라이스", "밥"),
            ("콩나물밥", "밥"),
            ("김치전", "전"),
            ("부추부침개", "전"),
            ("닭가슴살 샐러드", "샐러드"),
            ("계란말이", "기타"),
            ("탕수육", "기타"),
            ("", "기타"),
        ];
        for (title, kind) in table {
            assert_eq!(classify_dish_type(title), kind, "{title}");
        }
        let kinds: Vec<&str> = rules()
            .dish_types
            .iter()
            .map(|d| d.dish_type.as_str())
            .collect();
        assert_eq!(
            kinds,
            [
                "국물",
                "볶음",
                "구이",
                "조림",
                "무침/나물",
                "면",
                "밥",
                "전",
                "샐러드",
                // Phase 250: `맛탕`(고구마맛탕)은 국물(탕)이 아니다
                "기타"
            ]
        );
        assert_eq!(rules().dish_type_other, "기타");
        assert_eq!(classify_dish_type("고구마맛탕"), "기타");
        assert_eq!(classify_dish_type("꽃게탕"), "국물");
    }
}
