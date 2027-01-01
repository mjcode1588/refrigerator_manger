//! Phase 268: 고른 요리의 레시피 링크 찾기 (워커 `app/services/menu_links.py` 와 같은 규칙).
//!
//! 전에는 메뉴를 고르기 **전에** 후보 앞쪽 5개 이름으로 검색했다. 모델은 후보 12개에서 2~3개를 고르므로 검색이
//! 고른 요리를 자주 비껴갔고, 링크는 비어 만개의레시피 검색 페이지로 채워졌다. 이제 후보가 보이는 요청은
//! 검색 없이 메뉴를 고르고, 검증·정책·채우기가 끝난 **마지막 메뉴 제목**으로 한 번만 검색한다.
//!
//! 이 파일에는 LLM·네트워크 호출이 없다(호출은 [`crate::ai::agent::attach_recipe_links`]).
//!
//! - 질의([`picked_links_prompt`]): 요리 제목만 싣는다(재고·요청 글·지역은 싣지 않는다).
//! - 답 읽기([`match_links`]): 답 글을 줄마다 읽어 줄의 **이름 칸**(첫 구분 글자·주소 앞의 글)이 메뉴의 이름과
//!   같은 줄(또는 그 제목 아래 줄)의 주소를 그 메뉴에 붙인다. 이름이 들어 있기만 한 줄은 받지 않는다
//!   (`돼지고기김치찌개` 줄은 `김치찌개` 의 줄이 아니다). 모델이 주소를 옮겨 적는 데 기대지 않는다 — 같은
//!   답이면 언제나 같은 결과다.
//! - 주소 검사: 기존 규칙([`sanitize_recipe_url`] — https, 호스트 형식, 500자)에 더해 호스트가 알려진 레시피
//!   사이트([`LINK_RECIPE_HOSTS`] — 정확한 호스트)이거나 그 검색이 실제로 가져온 출처 주소의 호스트여야 한다
//!   (출처 **제목**은 보지 않는다). 443 이 아닌 포트, 돌려보내기 모양(값이 주소인 쿼리), 검색·목록 페이지는
//!   받지 않는다. 유튜브 주소는 영상 칸으로 가고 기존 oEmbed 확인을 받는다.
//! - 실제 요리 목록으로 대신 만든 메뉴([`is_catalog_fallback_menu`])는 출처 표기(`만개의레시피 검색`)를 그대로
//!   둔다 — 앱이 그 표기로 대신 만든 메뉴를 알아본다. 그 메뉴에는 만개의레시피 주소만 붙인다(버튼 글
//!   `만개의레시피에서 레시피 찾기`가 거짓이 되지 않게).
//! - 기억([`LinkCache`]): 목록의 요리 제목 → 찾은 주소(24시간, 500개). 자주 나오는 요리(김치찌개)는 다시
//!   검색하지 않는다. 목록에 없는 제목(사용자 글이 섞일 수 있다), 출처 주소 덕분에만 받은 호스트의 주소는
//!   기억하지 않는다.

use std::collections::HashMap;
use std::sync::{LazyLock, Mutex};
use std::time::{Duration, Instant};

use regex::Regex;

use crate::ai::agent::{extract_youtube_video_id, sanitize_recipe_url, sanitize_url, url_host};
use crate::ai::dish_catalog::{
    CATALOG_FALLBACK_RECIPE_SOURCE, catalog, in_catalog, is_catalog_fallback_menu,
};
use crate::ai::menu_history::normalize_title;
use crate::ai::schema::RecommendedMenu;
use crate::ai::tools::canonical_youtube_watch_url;

/// 찾은 주소를 기억하는 시간.
pub const LINK_CACHE_TTL: Duration = Duration::from_secs(24 * 60 * 60);
/// 기억하는 요리 수 상한(넘으면 가장 오래된 것부터 지운다).
pub const LINK_CACHE_MAX_ENTRIES: usize = 500;
/// 한 번의 검색에 싣는 제목 수 상한(마지막 메뉴는 보통 2~3개다).
pub const LINK_MAX_TITLES: usize = 5;
/// 질의에 싣는 제목 하나의 글자 수 상한.
pub const LINK_TITLE_MAX_CHARS: usize = 40;
/// 남은 시간이 이보다 짧으면 검색하지 않는다(메뉴는 이미 있다 — 링크 때문에 실패시키지 않는다).
pub const LINK_SEARCH_MIN_SECONDS: u64 = 12;

/// 질의 머리말·꼬리말. 요리 제목만 싣는다.
pub const PICKED_LINKS_PROMPT_HEAD: &str = "다음 요리의 레시피 페이지를 찾아 주세요: ";
pub const PICKED_LINKS_PROMPT_TAIL: &str = ". 요리마다 실제 한국어 레시피 페이지 URL(만개의레시피 등) 하나와, 있으면 한국어 유튜브 레시피 영상 URL 하나를 찾아 한 줄에 하나씩 `요리 이름 | 레시피 URL | 유튜브 URL` 형식으로만 답하세요. 목록에 없는 요리는 추가하지 마세요.";

/// 붙인 링크의 출처 표기.
pub const LINK_SOURCE_10000RECIPE: &str = "만개의레시피";
pub const LINK_SOURCE_WEB: &str = "웹 레시피";

/// 알려진 한국어 레시피 사이트 — **정확한 호스트**만(넓은 꼬리 맞춤은 하지 않는다: `naver.com` 으로 끝난다고
/// 받으면 `link.naver.com` 같은 돌려보내기 주소도 들어온다). `*.` 으로 시작하는 항목은 그 앞에 마디가 정확히
/// 하나인 호스트다(`이름.tistory.com` — `www` 는 아니다). 이 밖의 호스트는 그 검색이 실제로 가져온 출처
/// 주소의 호스트일 때만 받는다([`trusted_hosts`]).
pub const LINK_RECIPE_HOSTS: [&str; 19] = [
    "www.10000recipe.com",
    "m.10000recipe.com",
    "10000recipe.com",
    "blog.naver.com",
    "m.blog.naver.com",
    "post.naver.com",
    "m.post.naver.com",
    "terms.naver.com",
    "*.tistory.com",
    "brunch.co.kr",
    "haemukja.com",
    "www.haemukja.com",
    "wtable.co.kr",
    "www.wtable.co.kr",
    "cookpad.com",
    "www.sempio.com",
    "www.ottogi.co.kr",
    "www.cj.co.kr",
    "www.maangchi.com",
];
/// 만개의레시피 호스트(대신 만든 메뉴에는 이 호스트의 주소만 붙인다).
pub const LINK_10000RECIPE_HOSTS: [&str; 3] = [
    "www.10000recipe.com",
    "m.10000recipe.com",
    "10000recipe.com",
];

/// Gemini 검색 출처의 돌려보내기 주소 호스트. 며칠 뒤 만료되는 주소라 결과에 붙이지 않는다.
pub const GROUNDING_REDIRECT_HOST: &str = "vertexaisearch.cloud.google.com";
/// 어떤 경우에도 받지 않는 호스트(돌려보내기 주소) — 검색 출처에 있어도 받지 않는다.
pub const LINK_REJECT_HOSTS: [&str; 3] =
    ["link.naver.com", "cr.naver.com", GROUNDING_REDIRECT_HOST];
/// 검색 페이지의 쿼리 이름(이 이름이 있는 주소는 레시피 페이지가 아니다).
pub const LINK_SEARCH_QUERY_KEYS: [&str; 5] = ["q", "query", "keyword", "search", "search_query"];
/// 이름 칸 끝에 붙어도 같은 요리로 보는 말(정규화한 것): `김치찌개 레시피`, `김치찌개 만드는 법`.
pub const LINK_NAME_SUFFIXES: [&str; 5] = ["레시피", "만드는법", "만들기", "황금레시피", "요리법"];

/// 제목 줄 아래의 주소 줄에 붙는 말(긴 말부터). 주소를 뺀 글이 이 말들뿐인 줄만 바로 앞 메뉴의 줄로 본다 —
/// 다른 글(목록에 없는 요리 이름일 수 있다)이 있으면 어느 메뉴의 줄도 아니다.
pub const LINK_LABEL_WORDS: [&str; 14] = [
    "만개의레시피",
    "youtube",
    "recipe",
    "레시피",
    "유튜브",
    "블로그",
    "video",
    "link",
    "영상",
    "링크",
    "주소",
    "참고",
    "출처",
    "url",
];

const SEARCH_LINK_PREFIX: &str = "https://www.10000recipe.com/recipe/list.html?q=";

/// 주소에 올 수 없는 글자([`crate::ai::agent`] 의 주소 검사와 같은 표)와 글 속 구분 글자에서 끊는다 — 워커와
/// 같은 글자 집합(`\s` 는 언어마다 다르다). 전각·한중일 문장 부호(`｜（）「」『』〈〉《》【】，。、`)에서도
/// 끊는다(`A ｜ 주소｜주소` 는 주소 두 개다).
static URL_RE: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(
        r#"(?i)https?://[^\x00-\x20\x7f-\u{a0}\u{1680}\u{2000}-\u{200f}\u{2028}-\u{202f}\u{205f}-\u{206f}\u{3000}\u{feff}<>"'`|\]\)\\\u{ff5c}\u{ff08}\u{ff09}\u{300c}\u{300d}\u{300e}\u{300f}\u{3008}\u{3009}\u{300a}\u{300b}\u{3010}\u{3011}\u{ff0c}\u{3002}\u{3001}]+"#,
    )
    .unwrap()
});

/// 한 메뉴에 붙일 주소.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct LinkHit {
    pub recipe_url: Option<String>,
    /// 표준 시청 주소(`https://www.youtube.com/watch?v=…`).
    pub youtube_url: Option<String>,
}

impl LinkHit {
    pub fn is_empty(&self) -> bool {
        self.recipe_url.is_none() && self.youtube_url.is_none()
    }
}

/// 질의에 싣는 제목 하나: 공백을 한 칸으로 줄이고 [`LINK_TITLE_MAX_CHARS`]자까지만(줄바꿈·긴 글이 질의에
/// 들어가지 않게).
pub fn query_title(title: &str) -> String {
    title
        .split_whitespace()
        .collect::<Vec<_>>()
        .join(" ")
        .chars()
        .take(LINK_TITLE_MAX_CHARS)
        .collect()
}

/// 고른 요리 제목으로 만든 검색 질의. 제목은 [`LINK_MAX_TITLES`]개까지, 쉼표로 잇는다.
pub fn picked_links_prompt(titles: &[&str]) -> String {
    let names: Vec<String> = titles
        .iter()
        .take(LINK_MAX_TITLES)
        .map(|t| query_title(t))
        .collect();
    format!(
        "{PICKED_LINKS_PROMPT_HEAD}{}{PICKED_LINKS_PROMPT_TAIL}",
        names.join(", ")
    )
}

/// 이 메뉴의 레시피 링크를 찾아야 하는지 — 링크가 없거나 만개의레시피 검색 페이지 링크일 때.
pub fn needs_link(menu: &RecommendedMenu) -> bool {
    match menu.recipe_url.as_deref() {
        None => true,
        Some(url) => {
            menu.recipe_source == CATALOG_FALLBACK_RECIPE_SOURCE
                && url.starts_with(SEARCH_LINK_PREFIX)
        }
    }
}

/// 검색 페이지 링크인지(출처 표기를 고칠 때 쓴다).
pub fn is_search_link(url: &str) -> bool {
    url.starts_with(SEARCH_LINK_PREFIX)
}

/// 알려진 레시피 사이트의 호스트인지([`LINK_RECIPE_HOSTS`] — 정확한 호스트, `*.` 항목은 마디 하나).
pub fn builtin_recipe_host(host: &str) -> bool {
    LINK_RECIPE_HOSTS
        .iter()
        .any(|entry| match entry.strip_prefix('*') {
            Some(tail) => host
                .strip_suffix(tail)
                .is_some_and(|label| !label.is_empty() && !label.contains('.') && label != "www"),
            None => host == *entry,
        })
}

pub fn is_10000recipe_url(url: &str) -> bool {
    url_host(url).is_some_and(|host| LINK_10000RECIPE_HOSTS.contains(&host.as_str()))
}

/// 기억해도 되는 주소인지 — 알려진 레시피 사이트의 주소만(그 검색의 출처에 있었다는 이유로만 받은 호스트의
/// 주소는 그 요청에만 쓴다).
pub fn is_cacheable_link(url: &str) -> bool {
    url_host(url).is_some_and(|host| builtin_recipe_host(&host))
}

/// 붙인 주소의 출처 표기: 만개의레시피 호스트면 `만개의레시피`, 아니면 `웹 레시피`.
pub fn recipe_source_for(url: &str) -> &'static str {
    if is_10000recipe_url(url) {
        LINK_SOURCE_10000RECIPE
    } else {
        LINK_SOURCE_WEB
    }
}

/// 글자·숫자만 남긴 소문자(괄호 글은 지우지 않는다 — 답 글의 `[제목](주소)` 에서 제목을 잃지 않게).
pub fn squash(text: &str) -> String {
    text.to_lowercase()
        .chars()
        .filter(|c| c.is_alphanumeric())
        .collect()
}

/// 답 글에서 이 메뉴를 찾을 때 쓰는 이름들(정규화한 것): 메뉴 제목, 목록의 바탕 요리 제목과 그 다른 이름.
pub fn link_keys(title: &str) -> Vec<String> {
    let mut keys: Vec<String> = Vec::new();
    let mut add = |key: String| {
        if key.chars().count() >= 2 && !keys.contains(&key) {
            keys.push(key);
        }
    };
    add(normalize_title(title));
    if let Some(base) = in_catalog(title) {
        let cat = catalog();
        add(normalize_title(base));
        if let Some(index) = cat.by_key.get(&normalize_title(base)) {
            for alias in &cat.dishes[*index].aliases {
                add(normalize_title(alias));
            }
        }
    }
    keys
}

/// 기억에 쓰는 키: 목록의 요리면 그 바탕 요리의 정규화한 제목, 아니면 `None`(기억하지 않는다).
pub fn cache_key(title: &str) -> Option<String> {
    in_catalog(title).map(normalize_title)
}

/// 앞의 `www.`·`m.` 하나를 뗀 호스트(떼고도 점이 남을 때만).
fn host_base(host: &str) -> &str {
    for prefix in ["www.", "m."] {
        if let Some(rest) = host.strip_prefix(prefix)
            && rest.contains('.')
        {
            return rest;
        }
    }
    host
}

/// 이 검색에서 **더** 받아들이는 호스트: 그 검색이 실제로 가져온 출처 주소의 호스트(앞의 `www.`·`m.` 은 뗀다 —
/// 그 호스트와 `www.`·`m.` 붙인 것만 받는다). 돌려보내기 주소의 호스트는 넣지 않는다. 출처 제목(`web.title`)은
/// 보지 않는다 — 페이지가 정하는 글이라 믿을 수 없다.
pub fn trusted_hosts(grounding_urls: &[String]) -> Vec<String> {
    let mut hosts: Vec<String> = Vec::new();
    for url in grounding_urls {
        if let Some(clean) = sanitize_url(Some(url))
            && let Some(host) = url_host(&clean)
            && !host.is_empty()
            && !LINK_REJECT_HOSTS.contains(&host.as_str())
        {
            let base = host_base(&host).to_string();
            if !hosts.contains(&base) {
                hosts.push(base);
            }
        }
    }
    hosts
}

fn host_trusted(host: &str, trusted: &[String]) -> bool {
    if LINK_REJECT_HOSTS.contains(&host) {
        return false;
    }
    builtin_recipe_host(host) || trusted.iter().any(|t| t == host_base(host))
}

/// 주소의 (권한부, 경로, 쿼리) — `#` 뒤는 버린다.
fn url_parts(url: &str) -> (&str, &str, &str) {
    let rest = url.split_once("://").map(|(_, r)| r).unwrap_or("");
    let rest = rest.split('#').next().unwrap_or("");
    let cut = rest.find(['/', '?']).unwrap_or(rest.len());
    let (netloc, tail) = rest.split_at(cut);
    match tail.split_once('?') {
        Some((path, query)) => (netloc, path, query),
        None => (netloc, tail, ""),
    }
}

/// 쿼리 값이 주소 모양인지(돌려보내기 주소: `?url=https%3A%2F%2F…`).
fn looks_like_url(value: &str) -> bool {
    let mut text = value.to_lowercase();
    for _ in 0..3 {
        text = text.replace("%25", "%");
    }
    let text = text.replace("%3a", ":").replace("%2f", "/");
    text.starts_with("http:")
        || text.starts_with("https:")
        || text.starts_with("//")
        || text.contains("://")
}

/// 레시피 링크로 붙여도 되는 주소 모양인지: 포트는 없거나 443, 만개의레시피는 `/recipe/<숫자>` 만, 그 밖의
/// 사이트는 검색·목록 페이지가 아니고, 값이 주소인 쿼리가 없다.
fn recipe_page_ok(url: &str, host: &str) -> bool {
    let (netloc, path, query) = url_parts(url);
    let hostport = netloc.rsplit('@').next().unwrap_or(netloc);
    if let Some((_, port)) = hostport.split_once(':')
        && port != "443"
    {
        return false;
    }
    if LINK_10000RECIPE_HOSTS.contains(&host) {
        let id = path
            .strip_prefix("/recipe/")
            .map(|rest| rest.strip_suffix('/').unwrap_or(rest));
        if !id.is_some_and(|id| !id.is_empty() && id.bytes().all(|b| b.is_ascii_digit())) {
            return false;
        }
    } else {
        let low = path.to_lowercase();
        if low.contains("/search") || low.contains("list.html") {
            return false;
        }
    }
    query.split(['&', ';']).all(|pair| {
        let (key, value) = pair.split_once('=').unwrap_or((pair, ""));
        !LINK_SEARCH_QUERY_KEYS.contains(&key.to_lowercase().as_str()) && !looks_like_url(value)
    })
}

/// 답 글의 주소 하나를 (레시피 주소, 유튜브 주소) 가운데 하나로 분류한다. 받을 수 없으면 둘 다 `None`.
fn classify_url(raw: &str, trusted: &[String]) -> LinkHit {
    let trimmed = raw.trim_end_matches(['.', ',', ';', ':', '!', '?', '*', '~']);
    if let Some(vid) = extract_youtube_video_id(Some(trimmed)) {
        return LinkHit {
            recipe_url: None,
            youtube_url: Some(canonical_youtube_watch_url(&vid)),
        };
    }
    let Some(url) = sanitize_recipe_url(Some(trimmed)) else {
        return LinkHit::default();
    };
    match url_host(&url) {
        // 유튜브 호스트인데 영상 번호를 읽지 못한 주소(채널·검색)는 레시피 링크로도 쓰지 않는다
        Some(host) if host_trusted(&host, trusted) && recipe_page_ok(&url, &host) => LinkHit {
            recipe_url: Some(url),
            youtube_url: None,
        },
        _ => LinkHit::default(),
    }
}

/// 정규화한 글에서 주소 줄에 붙는 말([`LINK_LABEL_WORDS`])을 뺀 나머지.
fn without_labels(squashed: &str) -> String {
    let mut rest = squashed.to_string();
    for word in LINK_LABEL_WORDS {
        rest = rest.replace(word, "");
    }
    rest
}

/// 이름 칸 앞에서 떼는 글자(공백·표 세로줄·글머리표·머리표) — 워커와 같은 글자 집합.
const LEAD_CHARS: [char; 17] = [
    ' ', '\t', '\u{a0}', '\u{3000}', '|', '\u{ff5c}', '-', '\u{2013}', '\u{2014}', '*', '+',
    '\u{2022}', '\u{b7}', '>', '#', ':', '\u{ff1a}',
];
/// 이름 칸을 끝내는 글자·글(주소의 시작도 끝낸다).
const CELL_END_CHARS: [char; 4] = ['|', '\u{ff5c}', ':', '\u{ff1a}'];
const CELL_END_DASHES: [char; 3] = ['-', '\u{2013}', '\u{2014}'];

/// `start` 에서 시작하는 번호(`1.`·`2)`·`(3)`·`①`·표의 번호 칸 `4 |`)의 끝. 번호가 아니면 `start`.
fn numbering_end(text: &[char], start: usize) -> usize {
    let size = text.len();
    if start >= size {
        return start;
    }
    if ('\u{2460}'..='\u{2473}').contains(&text[start]) {
        return start + 1;
    }
    let paren = text[start] == '(';
    let first = if paren { start + 1 } else { start };
    let mut end = first;
    while end < size && end - first < 3 && text[end].is_ascii_digit() {
        end += 1;
    }
    if end == first {
        return start;
    }
    if paren {
        return if end < size && text[end] == ')' {
            end + 1
        } else {
            start
        };
    }
    if end < size
        && (text[end] == '.' || text[end] == ')')
        && !(end + 1 < size && text[end + 1].is_ascii_digit())
    {
        return end + 1;
    }
    let mut gap = end;
    while gap < size && (text[gap] == ' ' || text[gap] == '\t') {
        gap += 1;
    }
    if gap < size && (text[gap] == '|' || text[gap] == '\u{ff5c}') {
        return gap;
    }
    start
}

/// 줄의 이름 칸: 앞의 글머리표·번호를 떼고, 첫 구분 글자(`|`·`｜`·`:`·` - `)나 주소 앞까지. `url_start` 는
/// 첫 주소가 시작하는 글자 위치.
fn name_cell(text: &[char], url_start: Option<usize>) -> String {
    let size = text.len();
    let mut begin = 0;
    loop {
        while begin < size && LEAD_CHARS.contains(&text[begin]) {
            begin += 1;
        }
        let after = numbering_end(text, begin);
        if after == begin {
            break;
        }
        begin = after;
    }
    let mut end = size;
    if let Some(at) = url_start
        && at >= begin
    {
        end = at;
    }
    if let Some(at) = (begin..end).find(|i| CELL_END_CHARS.contains(&text[*i])) {
        end = at;
    }
    // 양쪽에 빈칸이 있는 줄표(` - `)
    if let Some(at) = (begin..end.saturating_sub(2))
        .find(|i| text[*i] == ' ' && CELL_END_DASHES.contains(&text[*i + 1]) && text[*i + 2] == ' ')
    {
        end = at;
    }
    text[begin..end].iter().collect()
}

fn name_matches(name: &str, key: &str) -> bool {
    name == key
        || name
            .strip_prefix(key)
            .is_some_and(|rest| LINK_NAME_SUFFIXES.contains(&rest))
}

/// 이름 칸이 가리키는 메뉴: 이름이 그 메뉴의 이름 가운데 하나와 **같아야** 한다(들어 있는 것으로는 안 된다).
/// 자기 제목과 같은 메뉴가 먼저고, 없으면 바탕 요리·다른 이름이 같은 첫 메뉴.
fn match_name(names: &[String], keys: &[Vec<String>]) -> Option<usize> {
    let mut first: Option<usize> = None;
    for (index, menu_keys) in keys.iter().enumerate() {
        let position = menu_keys
            .iter()
            .position(|key| names.iter().any(|name| name_matches(name, key)));
        match position {
            Some(0) => return Some(index),
            Some(_) if first.is_none() => first = Some(index),
            _ => {}
        }
    }
    first
}

/// 답 글을 읽어 제목마다 붙일 주소를 돌려준다(`titles` 와 같은 순서·길이).
///
/// 줄마다 **이름 칸**([`name_cell`] — 글머리표·번호를 뗀 뒤 첫 `|`·`｜`·`:`·` - `·주소 앞까지의 글. 주소로
/// 시작하는 줄은 마지막 주소 뒤의 글)을 본다.
/// - 이름 칸(정규화한 것, 괄호 글을 뺀 것)이 어느 메뉴의 이름([`link_keys`])과 같거나 그 이름에 `레시피`·
///   `만드는 법` 같은 말([`LINK_NAME_SUFFIXES`])만 붙은 것이면 그 메뉴의 줄이다. 이름이 들어 있기만 한 줄은
///   아니다 — `돼지고기김치찌개` 줄은 `김치찌개` 의 줄이 아니고 `순두부찌개` 줄은 `두부` 의 줄이 아니다.
/// - 이름 칸이 비었거나 `레시피`·`영상` 같은 말뿐인 줄의 주소는 바로 앞에서 정해진 메뉴의 것이다(제목 줄
///   아래에 주소를 적는 답).
/// - 그 밖의 글이 이름 칸에 있는 줄(목록에 없는 요리일 수 있다)은 어느 메뉴의 줄도 아니고, 그 뒤의 이름 없는
///   줄도 같다.
///
/// 메뉴마다 처음 나온 레시피 주소·유튜브 주소 하나씩만 쓴다.
pub fn match_links(titles: &[&str], text: &str, trusted: &[String]) -> Vec<LinkHit> {
    let keys: Vec<Vec<String>> = titles.iter().map(|t| link_keys(t)).collect();
    let mut hits: Vec<LinkHit> = vec![LinkHit::default(); titles.len()];
    let mut current: Option<usize> = None;
    for line in text.split('\n') {
        let line = line.strip_suffix('\r').unwrap_or(line);
        let urls: Vec<regex::Match> = URL_RE.find_iter(line).collect();
        let chars: Vec<char> = line.chars().collect();
        let url_start = urls.first().map(|m| line[..m.start()].chars().count());
        let mut cell = name_cell(&chars, url_start);
        if let Some(last) = urls.last()
            && squash(&cell).is_empty()
        {
            // 주소로 시작하는 줄: 마지막 주소 뒤의 글이 이름 칸이다
            let rest: Vec<char> = line[last.end()..].chars().collect();
            cell = name_cell(&rest, None);
        }
        let name = squash(&cell);
        let mut names: Vec<String> = Vec::new();
        if !name.is_empty() {
            names.push(name.clone());
        }
        let bare = normalize_title(&cell);
        if !bare.is_empty() && bare != name {
            names.push(bare);
        }
        if let Some(index) = match_name(&names, &keys) {
            current = Some(index);
        } else if !without_labels(&name).is_empty() {
            // 다른 이름이 적힌 줄(목록에 없는 요리일 수 있다) — 앞 메뉴의 줄이 아니다
            current = None;
        }
        let Some(index) = current else { continue };
        for found in &urls {
            let link = classify_url(found.as_str(), trusted);
            let hit = &mut hits[index];
            if hit.recipe_url.is_none() && link.recipe_url.is_some() {
                hit.recipe_url = link.recipe_url;
            }
            if hit.youtube_url.is_none() && link.youtube_url.is_some() {
                hit.youtube_url = link.youtube_url;
            }
        }
    }
    hits
}

/// 찾은 주소를 메뉴에 붙인다. 레시피 링크는 [`needs_link`] 인 메뉴에만, 유튜브 주소는 영상이 없는 메뉴에만
/// 붙인다. (레시피 링크를 붙였는지, 유튜브 주소를 붙였는지)를 돌려준다.
///
/// 실제 요리 목록으로 대신 만든 메뉴([`is_catalog_fallback_menu`] — 바꾸기 **전에** 본다)는 출처 표기
/// (`만개의레시피 검색`)를 그대로 둔다 — 앱이 그 표기와 요약 글로 대신 만든 메뉴를 알아보고 `레시피에서 확인`
/// 표시·안내·`만개의레시피에서 레시피 찾기` 버튼을 보인다. 그 메뉴에는 만개의레시피 주소만 붙인다(버튼 글이
/// 거짓이 되지 않게). 다른 사이트의 주소면 검색 페이지 링크를 그대로 둔다. 그 밖의 메뉴는 출처 표기를 링크에
/// 맞게 바꾼다.
pub fn apply_hit(menu: &mut RecommendedMenu, hit: &LinkHit) -> (bool, bool) {
    let fallback = is_catalog_fallback_menu(menu);
    let mut recipe = false;
    let mut youtube = false;
    if let Some(url) = &hit.recipe_url
        && needs_link(menu)
    {
        if !fallback {
            menu.recipe_url = Some(url.clone());
            menu.recipe_source = recipe_source_for(url).into();
            recipe = true;
        } else if is_10000recipe_url(url) {
            menu.recipe_url = Some(url.clone());
            recipe = true;
        }
    }
    if let Some(url) = &hit.youtube_url
        && menu.youtube_url.is_none()
        && menu.youtube_video_id.is_none()
    {
        menu.youtube_url = Some(url.clone());
        youtube = true;
    }
    (recipe, youtube)
}

/// 워커가 보낸 메뉴의 출처 표기를 맞춘다: 표기가 `만개의레시피 검색`인데 링크가 검색 페이지가 아니면 표기를
/// 링크에 맞게 고친다. 실제 요리 목록으로 대신 만든 메뉴([`is_catalog_fallback_menu`])는 고치지 않는다 —
/// 그 표기가 앱이 대신 만든 메뉴를 알아보는 표시다([`apply_hit`]). 그 밖의 메뉴는 그대로 둔다.
pub fn relabel_source(menu: &mut RecommendedMenu) {
    if is_catalog_fallback_menu(menu) {
        return;
    }
    match menu.recipe_url.as_deref() {
        Some(url)
            if menu.recipe_source == CATALOG_FALLBACK_RECIPE_SOURCE && !is_search_link(url) =>
        {
            menu.recipe_source = recipe_source_for(url).into();
        }
        _ => {}
    }
}

type CacheClock = Box<dyn Fn() -> Instant + Send + Sync>;

/// 목록의 요리 제목 → 찾은 주소를 프로세스 안에서 기억한다([`crate::ai::AiServices`] 에 하나 — 요청 사이에
/// 공유). 요리 제목(목록의 말)과 공개 웹 주소만 담는다 — 가구·재고·요청 글은 담지 않는다. 시계는 테스트에서
/// 바꿀 수 있다.
pub struct LinkCache {
    clock: CacheClock,
    entries: Mutex<HashMap<String, (Instant, LinkHit)>>,
}

impl Default for LinkCache {
    fn default() -> Self {
        Self::with_clock(Instant::now)
    }
}

impl LinkCache {
    pub fn with_clock(clock: impl Fn() -> Instant + Send + Sync + 'static) -> Self {
        LinkCache {
            clock: Box::new(clock),
            entries: Mutex::new(HashMap::new()),
        }
    }

    /// 기억해 둔 주소([`LINK_CACHE_TTL`] 안의 것만). 지난 것은 지운다.
    pub fn get(&self, key: &str) -> Option<LinkHit> {
        let now = (self.clock)();
        let mut map = self.entries.lock().unwrap_or_else(|e| e.into_inner());
        match map.get(key) {
            Some((at, hit)) if now.saturating_duration_since(*at) < LINK_CACHE_TTL => {
                Some(hit.clone())
            }
            Some(_) => {
                map.remove(key);
                None
            }
            None => None,
        }
    }

    /// 찾은 주소를 기억한다(빈 결과는 기억하지 않는다). 상한을 넘으면 지난 것, 그래도 넘으면 가장 오래된
    /// 것부터 지운다.
    pub fn put(&self, key: &str, hit: &LinkHit) {
        if hit.is_empty() {
            return;
        }
        let now = (self.clock)();
        let mut map = self.entries.lock().unwrap_or_else(|e| e.into_inner());
        map.insert(key.to_string(), (now, hit.clone()));
        if map.len() > LINK_CACHE_MAX_ENTRIES {
            map.retain(|_, (at, _)| now.saturating_duration_since(*at) < LINK_CACHE_TTL);
        }
        while map.len() > LINK_CACHE_MAX_ENTRIES {
            let oldest = map
                .iter()
                .min_by(|a, b| a.1.0.cmp(&b.1.0).then_with(|| a.0.cmp(b.0)))
                .map(|(k, _)| k.clone());
            match oldest {
                Some(k) => map.remove(&k),
                None => break,
            };
        }
    }

    pub fn len(&self) -> usize {
        self.entries.lock().unwrap_or_else(|e| e.into_inner()).len()
    }

    pub fn is_empty(&self) -> bool {
        self.len() == 0
    }
}

/// 실행 요약의 `links` 수치(이름·주소는 담지 않는다).
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct LinkCounts {
    /// 검색 질의에 실은 제목 수(검색 호출을 실제로 보낸 때만 센다).
    pub searched: usize,
    /// 기억해 둔 주소가 있던 메뉴 수(그 메뉴는 다시 검색하지 않는다).
    pub cached: usize,
    /// 레시피 링크를 붙인 메뉴 수(검색·기억 합계).
    pub attached: usize,
    /// 남은 검색이 예비분 이하이거나 없어 검색하지 않은 제목 수.
    pub skipped_quota: usize,
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::ai::agent::recipe_search_link;
    use crate::ai::dish_catalog::{CATALOG_FALLBACK_SUMMARY_HEAD, CATALOG_FALLBACK_SUMMARY_TAIL};

    const R: &str = "https://www.10000recipe.com/recipe/";

    fn trusted() -> Vec<String> {
        trusted_hosts(&[])
    }

    fn recipe(hit: &LinkHit) -> Option<&str> {
        hit.recipe_url.as_deref()
    }

    #[test]
    fn prompt_names_only_the_titles() {
        let p = picked_links_prompt(&["김치찌개", "계란말이"]);
        assert!(p.starts_with("다음 요리의 레시피 페이지를 찾아 주세요: 김치찌개, 계란말이. "));
        assert!(p.ends_with("목록에 없는 요리는 추가하지 마세요."));
        let many: Vec<String> = (0..9).map(|i| format!("요리{i}")).collect();
        let refs: Vec<&str> = many.iter().map(String::as_str).collect();
        let p = picked_links_prompt(&refs);
        assert!(p.contains("요리4") && !p.contains("요리5"));
        // 줄바꿈·긴 제목은 질의에 그대로 들어가지 않는다
        let long = format!("김치\n찌개 {}", "가".repeat(80));
        let p = picked_links_prompt(&[&long]);
        assert!(!p.contains('\n') && p.contains("김치 찌개 가"));
        assert_eq!(query_title(&long).chars().count(), LINK_TITLE_MAX_CHARS);
    }

    #[test]
    fn lines_are_matched_to_titles_deterministically() {
        let text = format!(
            "김치찌개 | {R}111 | https://www.youtube.com/watch?v=abcdefghijk\n\
             - [계란말이 레시피](https://m.blog.naver.com/x/222).\n\
             된장찌개 | {R}333"
        );
        let hits = match_links(&["계란말이", "김치찌개"], &text, &trusted());
        assert_eq!(
            hits[1],
            LinkHit {
                recipe_url: Some(format!("{R}111")),
                youtube_url: Some("https://www.youtube.com/watch?v=abcdefghijk".into()),
            }
        );
        assert_eq!(recipe(&hits[0]), Some("https://m.blog.naver.com/x/222"));
        // 목록에 없는 요리(된장찌개)의 주소는 어디에도 붙지 않는다
        assert!(hits.iter().all(|h| recipe(h) != Some(&*format!("{R}333"))));
    }

    #[test]
    fn title_line_then_url_lines_and_aliases() {
        let text = format!(
            "**돼지고기김치찌개**\n* 레시피: {R}1\n**김치찌개**\n* {R}2\n\n영상: https://youtu.be/abcdefghijk"
        );
        let hits = match_links(&["김치찌개", "돼지고기김치찌개"], &text, &trusted());
        assert_eq!(recipe(&hits[0]), Some(&*format!("{R}2")));
        assert!(hits[0].youtube_url.is_some());
        assert_eq!(recipe(&hits[1]), Some(&*format!("{R}1")));
        // 다른 이름(계란말이 ↔ 달걀말이)으로 적힌 줄도 같은 요리다
        let hits = match_links(&["계란말이"], &format!("달걀말이 | {R}9"), &trusted());
        assert!(hits[0].recipe_url.is_some());
    }

    #[test]
    fn a_line_must_name_the_dish_exactly_not_merely_contain_it() {
        // 고르지 않은 더 긴 요리 이름의 줄은 그 안에 든 짧은 이름의 메뉴에 붙지 않는다
        for (titles, text) in [
            (
                vec!["김치찌개", "계란말이"],
                format!("돼지고기김치찌개 | {R}22"),
            ),
            (vec!["된장찌개", "두부"], format!("순두부찌개 | {R}77")),
            (vec!["김치찌개"], format!("참치김치찌개 레시피 | {R}9")),
            (
                vec!["김치찌개", "계란말이"],
                format!("김치찌개와 계란말이 모두: {R}5 {R}6"),
            ),
            (
                vec!["계란찜", "계란말이"],
                format!("계란찜, 계란말이 레시피 모음 {R}3"),
            ),
            (
                vec!["김치찌개"],
                format!("김치찌개는 다음과 같습니다.\n{R}1"),
            ),
            // 다른 요리 줄 뒤의 이름 없는 줄도 붙지 않는다
            (
                vec!["김치찌개"],
                format!("김치찌개\n돼지고기김치찌개\n레시피: {R}4"),
            ),
        ] {
            let hits = match_links(&titles, &text, &trusted());
            assert!(hits.iter().all(LinkHit::is_empty), "{text}: {hits:?}");
        }
        // 이름 칸이 이름과 같거나 `레시피`·`만드는 법` 같은 말만 붙은 줄은 받는다
        for text in [
            format!("김치찌개 | {R}1"),
            format!("김치찌개 레시피 | {R}1"),
            format!("김치찌개 만드는 법: {R}1"),
            format!("- [김치찌개]({R}1)"),
            format!("- [김치찌개 황금레시피 - 만개의레시피]({R}1)."),
            format!("1. **김치찌개** - {R}1"),
            format!("(2) 김치찌개 — {R}1"),
            format!("② 김치찌개 {R}1"),
            format!("| 1. 김치찌개 | {R}1 | - |"),
            format!("| 3 | 김치찌개 | {R}1 |"),
            format!("**김치찌개** (2인분) | {R}1"),
            format!("{R}1 (김치찌개)"),
            format!("김치찌개\n레시피 URL: {R}1"),
            format!("김치 찌개｜{R}1"),
        ] {
            let hits = match_links(&["계란말이", "김치찌개"], &text, &trusted());
            assert_eq!(recipe(&hits[1]), Some(&*format!("{R}1")), "{text}");
            assert!(hits[0].is_empty(), "{text}");
        }
        // 같은 바탕 요리를 가진 두 메뉴: 자기 제목과 같은 메뉴가 먼저다
        let hits = match_links(
            &["참치 김치찌개", "김치찌개"],
            &format!("김치찌개 | {R}1\n참치김치찌개 | {R}2"),
            &trusted(),
        );
        assert_eq!(recipe(&hits[1]), Some(&*format!("{R}1")));
        assert_eq!(recipe(&hits[0]), Some(&*format!("{R}2")));
    }

    #[test]
    fn full_width_and_cjk_punctuation_ends_a_url() {
        let hits = match_links(
            &["김치찌개", "계란말이"],
            &format!(
                "김치찌개 ｜ {R}1｜https://youtu.be/abcdefghijk\n\
                 「계란말이」：{R}2。 （https://youtu.be/zzzzzzzzzzz）、끝"
            ),
            &trusted(),
        );
        assert_eq!(
            hits[0],
            LinkHit {
                recipe_url: Some(format!("{R}1")),
                youtube_url: Some("https://www.youtube.com/watch?v=abcdefghijk".into()),
            }
        );
        assert_eq!(
            hits[1],
            LinkHit {
                recipe_url: Some(format!("{R}2")),
                youtube_url: Some("https://www.youtube.com/watch?v=zzzzzzzzzzz".into()),
            }
        );
        for end in ['｜', '）', '」', '』', '，', '。', '、', '〉', '》', '】'] {
            let hits = match_links(
                &["김치찌개"],
                &format!("김치찌개 | {R}7{end}뒤"),
                &trusted(),
            );
            assert_eq!(recipe(&hits[0]), Some(&*format!("{R}7")), "{end}");
        }
    }

    #[test]
    fn unsafe_and_unknown_host_urls_are_rejected() {
        for url in [
            "http://evil.example.com/x",
            "https://evil.example.com/x",
            "https://10000recipe.com.evil.io/recipe/1",
            "https://user@www.10000recipe.com/recipe/1",
            "https://127.0.0.1/recipe",
            "https://xn--10000recipe-abc.com/recipe/1",
            "javascript://www.10000recipe.com/%0aalert(1)",
            "https://vertexaisearch.cloud.google.com/grounding-api-redirect/abc",
            "https://www.10000recipe.com/recipe/list.html?q=%EA%B9%80",
            "https://www.10000recipe.com/profile/recipe.html",
            "https://www.youtube.com/results?search_query=x",
            // 넓은 꼬리 맞춤은 없다 — 정확한 호스트만
            "https://link.naver.com/bridge?url=https%3A%2F%2Fevil.example",
            "https://cr.naver.com/redirect?u=1",
            "https://search.naver.com/search.naver?query=x",
            "https://evil.naver.com/a",
            "https://tistory.com/a",
            "https://www.tistory.com/a",
            "https://a.b.tistory.com/1",
            "https://sub.brunch.co.kr/@a/1",
            // 443 이 아닌 포트
            "https://www.10000recipe.com:8443/recipe/1",
            "https://blog.naver.com:80/a/1",
            // 값이 주소인 쿼리(돌려보내기 모양)·검색 페이지
            "https://blog.naver.com/go?to=https%3A%2F%2Fevil.example",
            "https://blog.naver.com/go?to=https%253A%252F%252Fevil.example",
            "https://blog.naver.com/a/2?next=//evil.example",
            "https://cook.tistory.com/search/김치찌개",
            "https://blog.naver.com/PostList.naver?q=김치찌개",
        ] {
            let hits = match_links(&["김치찌개"], &format!("김치찌개 | {url}"), &trusted());
            assert_eq!(hits[0], LinkHit::default(), "{url}");
        }
        for url in [
            "https://www.10000recipe.com/recipe/1",
            "https://m.10000recipe.com/recipe/6912345/",
            "https://www.10000recipe.com:443/recipe/55",
            "https://blog.naver.com/user/김치찌개-레시피?x=1#a",
            "https://m.post.naver.com/viewer/postView.naver?volumeNo=1",
            "https://cook.tistory.com/12",
            "https://www.maangchi.com/recipe/kimchi-jjigae",
        ] {
            let hits = match_links(&["김치찌개"], &format!("김치찌개 | {url}"), &trusted());
            assert_eq!(recipe(&hits[0]), Some(url), "{url}");
            assert!(is_cacheable_link(url), "{url}");
        }
        // http 는 https 로 바꿔 받는다(기존 `sanitize_recipe_url` 규칙)
        let hits = match_links(
            &["김치찌개"],
            "김치찌개 | http://www.10000recipe.com/recipe/1",
            &trusted(),
        );
        assert_eq!(
            recipe(&hits[0]),
            Some("https://www.10000recipe.com/recipe/1")
        );
    }

    #[test]
    fn grounding_urls_widen_the_hosts_exactly_and_are_not_cacheable() {
        // 그 검색이 가져온 출처 주소의 호스트(와 `www.`·`m.` 붙인 것)만 더 받는다
        let extra = trusted_hosts(&[
            "https://www.foodsite.co.kr/a".into(),
            "https://vertexaisearch.cloud.google.com/grounding-api-redirect/z".into(),
            "https://link.naver.com/bridge?url=x".into(),
            "http://insecure.example.net/x".into(),
            "not a url".into(),
        ]);
        assert_eq!(extra, vec!["foodsite.co.kr".to_string()]);
        for (url, ok) in [
            ("https://m.foodsite.co.kr/r/1", true),
            ("https://foodsite.co.kr/r/1", true),
            ("https://www.foodsite.co.kr/r/1", true),
            ("https://evil.foodsite.co.kr/r/1", false),
            ("https://foodsite.co.kr.evil.io/r/1", false),
            ("https://www.foodsite.co.kr:8080/r/1", false),
            (
                "https://www.foodsite.co.kr/go?u=https://evil.example",
                false,
            ),
        ] {
            let hits = match_links(&["김치찌개"], &format!("김치찌개 | {url}"), &extra);
            assert_eq!(hits[0].recipe_url.is_some(), ok, "{url}");
            // 출처 덕분에만 받은 호스트의 주소는 기억하지 않는다
            assert!(!is_cacheable_link(url), "{url}");
        }
    }

    #[test]
    fn cache_expires_and_is_bounded_and_keys_are_catalog_titles() {
        use std::sync::Arc;
        use std::sync::atomic::{AtomicU64, Ordering};
        let base = Instant::now();
        let offset = Arc::new(AtomicU64::new(0));
        let clock = offset.clone();
        let cache =
            LinkCache::with_clock(move || base + Duration::from_secs(clock.load(Ordering::SeqCst)));
        let hit = LinkHit {
            recipe_url: Some("https://www.10000recipe.com/recipe/1".into()),
            youtube_url: None,
        };
        cache.put("김치찌개", &LinkHit::default());
        assert!(cache.is_empty(), "빈 결과는 기억하지 않는다");
        cache.put("김치찌개", &hit);
        assert_eq!(cache.get("김치찌개"), Some(hit.clone()));
        offset.store(LINK_CACHE_TTL.as_secs() - 1, Ordering::SeqCst);
        assert!(cache.get("김치찌개").is_some());
        offset.store(LINK_CACHE_TTL.as_secs(), Ordering::SeqCst);
        assert!(cache.get("김치찌개").is_none());
        assert!(cache.is_empty());
        for i in 0..(LINK_CACHE_MAX_ENTRIES + 20) {
            offset.fetch_add(1, Ordering::SeqCst);
            cache.put(&format!("요리{i}"), &hit);
        }
        assert_eq!(cache.len(), LINK_CACHE_MAX_ENTRIES);
        assert!(cache.get("요리0").is_none() && cache.get("요리519").is_some());
        // 목록의 요리만 기억한다(꾸밈말·재료를 붙인 제목은 바탕 요리로)
        assert_eq!(cache_key("김치찌개").as_deref(), Some("김치찌개"));
        assert_eq!(cache_key("참치 두부 김치찌개").as_deref(), Some("김치찌개"));
        assert_eq!(cache_key("우리집 비밀 레시피 볶음"), None);
    }

    fn search_page_menu(summary: &str) -> RecommendedMenu {
        RecommendedMenu {
            recipe_url: Some(recipe_search_link("김치찌개")),
            recipe_source: CATALOG_FALLBACK_RECIPE_SOURCE.into(),
            ..RecommendedMenu::new("김치찌개", summary)
        }
    }

    #[test]
    fn apply_and_relabel() {
        let mut menu = search_page_menu("얼큰한 찌개");
        assert!(needs_link(&menu) && !is_catalog_fallback_menu(&menu));
        let hit = LinkHit {
            recipe_url: Some("https://blog.naver.com/a/1".into()),
            youtube_url: Some("https://www.youtube.com/watch?v=abcdefghijk".into()),
        };
        assert_eq!(apply_hit(&mut menu, &hit), (true, true));
        assert_eq!(menu.recipe_source, LINK_SOURCE_WEB);
        // 워커가 출처 표기를 그대로 두고 링크만 붙여 보낸 보통 메뉴
        menu.recipe_source = CATALOG_FALLBACK_RECIPE_SOURCE.into();
        relabel_source(&mut menu);
        assert_eq!(menu.recipe_source, LINK_SOURCE_WEB);
        assert!(!needs_link(&menu));
        // 이미 링크·영상이 있는 메뉴는 건드리지 않는다
        let other = LinkHit {
            recipe_url: Some("https://www.10000recipe.com/recipe/5".into()),
            youtube_url: Some("https://www.youtube.com/watch?v=zzzzzzzzzzz".into()),
        };
        assert_eq!(apply_hit(&mut menu, &other), (false, false));
        assert_eq!(
            menu.recipe_url.as_deref(),
            Some("https://blog.naver.com/a/1")
        );
        assert_eq!(
            recipe_source_for("https://m.10000recipe.com/recipe/5"),
            LINK_SOURCE_10000RECIPE
        );
        assert_eq!(
            recipe_source_for("https://evil.10000recipe.com/recipe/5"),
            LINK_SOURCE_WEB
        );
    }

    #[test]
    fn catalog_fallback_menus_keep_their_marking() {
        let summary =
            format!("{CATALOG_FALLBACK_SUMMARY_HEAD}김치, 두부{CATALOG_FALLBACK_SUMMARY_TAIL}");
        // 다른 사이트의 주소: 검색 페이지 링크·표기 그대로(유튜브 주소는 붙인다)
        let mut menu = search_page_menu(&summary);
        assert!(is_catalog_fallback_menu(&menu));
        let blog = LinkHit {
            recipe_url: Some("https://blog.naver.com/a/1".into()),
            youtube_url: Some("https://www.youtube.com/watch?v=abcdefghijk".into()),
        };
        assert_eq!(apply_hit(&mut menu, &blog), (false, true));
        assert_eq!(menu.recipe_url, Some(recipe_search_link("김치찌개")));
        assert_eq!(menu.recipe_source, CATALOG_FALLBACK_RECIPE_SOURCE);
        assert!(is_catalog_fallback_menu(&menu) && needs_link(&menu));
        // 만개의레시피 주소: 주소만 바꾸고 표기는 그대로 — 앱이 알아보는 표시가 남는다
        for url in [
            "https://www.10000recipe.com/recipe/5",
            "https://m.10000recipe.com/recipe/5",
        ] {
            let mut menu = search_page_menu(&summary);
            let hit = LinkHit {
                recipe_url: Some(url.into()),
                youtube_url: None,
            };
            assert_eq!(apply_hit(&mut menu, &hit), (true, false));
            assert_eq!(menu.recipe_url.as_deref(), Some(url));
            assert_eq!(menu.recipe_source, CATALOG_FALLBACK_RECIPE_SOURCE);
            assert!(is_catalog_fallback_menu(&menu) && !needs_link(&menu));
            // 워커가 그렇게 보낸 메뉴의 표기도 고치지 않는다
            relabel_source(&mut menu);
            assert_eq!(menu.recipe_source, CATALOG_FALLBACK_RECIPE_SOURCE);
        }
    }
}
