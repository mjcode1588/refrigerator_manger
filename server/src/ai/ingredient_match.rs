//! Phase 142: 재료 이름 정규화·동의어·경계 있는 부분 일치 (AI 추천 결과의 냉장고 재매칭).
//!
//! 이전에는 공백만 뺀 이름을 양방향 부분 문자열로 맞춰 `파↔양파`·`고추↔고추장`이 잘못 연결되고,
//! `계란/달걀` 같은 동의어를 몰랐다. 여기서는 보수적으로 맞춘다.
//!
//! 점수(높을수록 확실, `None` = 다른 재료):
//! - 100: 정규화한 이름이 같음
//! - 95: 동의어 대표 이름이 같음 (`계란=달걀`, `소고기=쇠고기`, `파=대파=쪽파=실파` …)
//! - (금지 쌍이면 여기서 `None`: `파/양파`, `고추/고추장`, `간장/된장`, `마늘/마늘종` …)
//! - 85: 한쪽 이름의 낱말(띄어쓰기 단위) 하나가 다른 쪽 전체와 같음 (`계란` ↔ `유정란 계란 15구`)
//! - 80: 상위 재료가 하위 재료를 포함 (`돼지고기` ⊃ `삼겹살`·`목살` …, 필요한 쪽이 상위일 때만)
//! - 70: 짧은 쪽(2글자 이상)이 긴 쪽의 끝과 같음 (`두부` ↔ `부침두부`, `고추` ↔ `청양고추`)
//! - 60: 짧은 쪽(2글자 이상)이 긴 쪽의 앞과 같고 나머지가 가공품 꼬리(`장`·`가루`·`즙`…)가 아님

use std::sync::LazyLock;

use regex::Regex;

/// 낱말 전체가 이 값이면 버리는 수식어.
const MODIFIER_TOKENS: [&str; 30] = [
    "국산",
    "국내산",
    "수입",
    "수입산",
    "미국산",
    "호주산",
    "다진",
    "다진것",
    "냉동",
    "냉장",
    "생",
    "손질",
    "손질된",
    "깐",
    "슬라이스",
    "채썬",
    "썬",
    "데친",
    "삶은",
    "볶은",
    "신선",
    "신선한",
    "유기농",
    "무농약",
    "친환경",
    "햇",
    "통",
    "간",
    "다짐",
    "약간",
];

/// 낱말 앞에 붙어 있으면 떼는 수식어 (나머지가 2글자 이상일 때만; `생강`의 `생`처럼 한 글자는 떼지 않음).
const MODIFIER_PREFIXES: [&str; 12] = [
    "국산",
    "국내산",
    "수입산",
    "다진",
    "냉동",
    "냉장",
    "손질",
    "슬라이스",
    "유기농",
    "무농약",
    "친환경",
    "채썬",
];

/// 같은 재료로 보는 묶음 (첫 값이 대표 이름).
const SYNONYM_GROUPS: [&[&str]; 7] = [
    &["계란", "달걀"],
    &["소고기", "쇠고기"],
    &["파", "대파", "쪽파", "실파"],
    &["돼지고기", "돈육"],
    &["닭고기", "닭"],
    &["고춧가루", "고추가루"],
    &["후추", "후춧가루"],
];

/// (상위 재료, 하위 재료들): 필요한 재료가 상위면 냉장고의 하위 재료로 맞춘다 (반대 방향은 맞추지 않음).
const GENERIC_GROUPS: [(&str, &[&str]); 4] = [
    (
        "돼지고기",
        &["삼겹살", "목살", "앞다리살", "뒷다리살", "항정살", "한돈"],
    ),
    ("소고기", &["한우", "차돌박이"]),
    (
        "닭고기",
        &["닭가슴살", "닭다리", "닭다리살", "닭봉", "닭날개", "닭안심"],
    ),
    ("두부", &["부침두부", "찌개두부"]),
];

/// 금지 쌍 (x, y): 한쪽이 x를 품고 y는 품지 않으며 다른 쪽이 y를 품으면 다른 재료다.
pub const DENY_PAIRS: [(&str, &str); 16] = [
    ("파", "양파"),
    ("파", "파프리카"),
    ("고추", "고추장"),
    ("고추", "고춧가루"),
    ("고추", "고추가루"),
    ("고추", "고추기름"),
    ("고추", "고추냉이"),
    ("간장", "된장"),
    ("간장", "고추장"),
    ("마늘", "마늘종"),
    ("배추", "배추김치"),
    ("감자", "감자전분"),
    ("오이", "오이지"),
    ("멸치", "멸치액젓"),
    ("새우", "새우젓"),
    ("참치", "참치액"),
];

/// 앞부분 일치에서 나머지가 이것으로 시작하면 가공품(다른 재료)으로 본다 (`고추`+`장`, `레몬`+`즙`).
const PROCESSED_TAILS: [&str; 20] = [
    "장", "가루", "소스", "즙", "액", "젓", "분말", "김치", "기름", "청", "잼", "전분", "종",
    "식초", "식빵", "맛", "칩", "과자", "지", "엿",
];

/// 아이디 확인용 느슨한 일치에서 공통 부분으로 치지 않는 흔한 2글자.
const GENERIC_BIGRAMS: [&str; 6] = ["고기", "가루", "소스", "기름", "김치", "양념"];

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
    if MODIFIER_TOKENS.contains(&t.as_str()) {
        return None;
    }
    for p in MODIFIER_PREFIXES {
        if let Some(rest) = t.strip_prefix(p)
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
    SYNONYM_GROUPS
        .iter()
        .find(|g| g.contains(&word))
        .map(|g| g[0])
        .unwrap_or(word)
}

fn synonyms_of(word: &str) -> Vec<&str> {
    match SYNONYM_GROUPS.iter().find(|g| g.contains(&word)) {
        Some(g) => g.to_vec(),
        None => vec![word],
    }
}

/// 금지 쌍에 걸리면 `true` (서로 다른 재료).
pub fn is_denied(a: &str, b: &str) -> bool {
    DENY_PAIRS.iter().any(|(x, y)| {
        let only_x = |s: &str| s.contains(x) && !s.contains(y);
        (only_x(a) && b.contains(y)) || (only_x(b) && a.contains(y))
    })
}

fn char_len(s: &str) -> usize {
    s.chars().count()
}

fn generic_covers(required: &str, inventory: &NormalizedName) -> bool {
    let req = canonical(required);
    GENERIC_GROUPS.iter().any(|(generic, specifics)| {
        *generic == req
            && specifics.iter().any(|s| {
                inventory.full.ends_with(s) || inventory.tokens.iter().any(|t| t.ends_with(s))
            })
    })
}

fn suffix_match(a: &str, b: &str) -> bool {
    let (short, long) = if char_len(a) <= char_len(b) {
        (a, b)
    } else {
        (b, a)
    };
    synonyms_of(short)
        .into_iter()
        .any(|s| char_len(s) >= 2 && long.ends_with(s))
}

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
        Some(rest) if !rest.is_empty() => !PROCESSED_TAILS.iter().any(|t| rest.starts_with(t)),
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
    let r_canon = canonical(&r.full);
    let i_canon = canonical(&i.full);
    if (i.tokens.len() > 1 && i.tokens.iter().any(|t| canonical(t) == r_canon))
        || (r.tokens.len() > 1 && r.tokens.iter().any(|t| canonical(t) == i_canon))
    {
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

/// LLM 이 준 `matched_item_id` 확인용 느슨한 일치: 점수가 있거나, 금지 쌍이 아니면서 흔한 말(`고기` 등)이
/// 아닌 2글자 이상을 함께 품는다. LLM 은 냉장고 목록을 보고 골랐으므로 이름 맞추기보다 조금 너그럽다.
pub fn compatible_for_llm_id(required: &str, inventory: &str) -> bool {
    if match_score(required, inventory).is_some() {
        return true;
    }
    let r = normalize(required).full;
    let i = normalize(inventory).full;
    if r.is_empty() || i.is_empty() || is_denied(&r, &i) {
        return false;
    }
    let chars: Vec<char> = r.chars().collect();
    chars.windows(2).any(|w| {
        let bigram: String = w.iter().collect();
        !GENERIC_BIGRAMS.contains(&bigram.as_str()) && i.contains(&bigram)
    })
}

/// 필요한 재료 이름에 가장 잘 맞는 냉장고 품목 id. 점수가 같으면 앞(긴급도순) 품목.
pub fn best_match<'a, I>(required: &str, candidates: I) -> Option<i64>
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
    best.map(|(_, id)| id)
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
            ("김치", "배추김치", Some(70)),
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
        for (x, y) in DENY_PAIRS {
            assert!(is_denied(x, y), "{x}/{y}");
            assert!(is_denied(y, x), "{y}/{x}");
            assert!(!is_denied(y, y), "{y}/{y}");
        }
    }
}
