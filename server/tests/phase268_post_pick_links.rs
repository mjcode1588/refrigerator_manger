//! Phase 268 — 고른 뒤 링크 찾기.
//!
//! - 후보가 보이는 요청은 메뉴를 고르기 전에 검색하지 않는다. 검증·정책·채우기가 끝난 마지막 메뉴 제목으로
//!   검색을 한 번 하고, 답 글의 주소를 제목에 맞춰 붙인다(모델이 옮겨 적지 않는다).
//! - 검색 질의에는 요리 제목만 있다. 안전하지 않거나 모르는 호스트의 주소는 붙이지 않는다. 줄의 이름 칸이
//!   메뉴의 이름과 같아야 붙인다(이름이 들어 있기만 한 줄은 아니다).
//! - 남은 검색이 예비분(`AI_LINK_SEARCH_RESERVE`) 이하면 건너뛰고(안내 없음), 끝났으면 기존 안내 문구를 남긴다.
//!   남은 시간이 검색 호출을 보낼 만큼 없으면 하지 않는다(진행 안내·`searched` 는 보낸 호출에만).
//! - 목록의 요리에서 찾은 링크는 24시간 기억한다(시계를 바꿔 본다) — 알려진 레시피 사이트의 주소만.
//! - 실제 요리 목록으로 대신 만들거나 채운 메뉴도 링크를 받는다 — 출처 표기(`만개의레시피 검색`)는 그대로
//!   두고 만개의레시피 주소만(앱이 그 표기로 대신 만든 메뉴를 알아본다). 워커가 메뉴 없음(422)으로 답해 대신
//!   만든 메뉴도 같고, 검색이 실패해도 요청은 실패하지 않는다.
//! - 후보 없이 만드는 요청은 전과 같다(고르기 전에 재료 이름으로 검색).
//! - 워커가 만든 결과에는 다시 검색하지 않는다. 샘플(stub) 경로는 검색하지 않는다.
//!
//! 표는 `tests/fixtures/phase268_cases.json` 하나를 워커 테스트
//! (`legacy/fastapi-server/tests/test_phase268_worker.py`)와 같이 읽는다.

mod ai_support;
mod common;

use std::collections::VecDeque;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use async_trait::async_trait;
use serde_json::{Value, json};

use ai_support::*;
use fridge_server::ai::AiServices;
use fridge_server::ai::agent::*;
use fridge_server::ai::dish_catalog::{
    CATALOG_FALLBACK_NOTICE, CATALOG_FALLBACK_RECIPE_SOURCE, is_catalog_fallback_menu,
};
use fridge_server::ai::links::*;
use fridge_server::ai::llm::{
    DEADLINE_RESERVE, GeminiApi, GeminiOutcome, GeminiRequest, GeminiResult, LlmError,
    MIN_CALL_TIMEOUT,
};
use fridge_server::ai::quota::{
    AiUsageContext, BUCKET_GEMINI_FREE, MemoryUsageStore, ReservationRegistry,
    SEARCH_EXHAUSTED_NOTICE, UsageEntry, search_quota_low,
};
use fridge_server::ai::schema::{
    AgentOutput, AiQuotaBucketStatus, AvailableIngredient, MenuRecommendationRequest,
    RecommendedMenu,
};
use fridge_server::ai::trace::TraceOutcome;
use fridge_server::ai::worker::{
    PyWorkerApi, WorkerError, WorkerResult, WorkerSuccess, WorkerUsage,
};
use fridge_server::config::Settings;
use fridge_server::time::{today_kst, utc_now};

const R: &str = "https://www.10000recipe.com/recipe/";
const SEARCH_PAGE: &str = "https://www.10000recipe.com/recipe/list.html?q=";

fn fixture() -> Value {
    serde_json::from_str(include_str!("fixtures/phase268_cases.json")).unwrap()
}

fn strs(v: &Value) -> Vec<String> {
    v.as_array()
        .unwrap()
        .iter()
        .map(|s| s.as_str().unwrap().to_string())
        .collect()
}

// ---------------------------------------------------------------------------
// 공유 표 (워커와 글자 하나까지 같다)
// ---------------------------------------------------------------------------

#[test]
fn strings_numbers_and_hosts_match_the_shared_fixture() {
    let fx = fixture();
    let s = &fx["strings"];
    assert_eq!(PICKED_LINKS_PROMPT_HEAD, s["PICKED_LINKS_PROMPT_HEAD"]);
    assert_eq!(PICKED_LINKS_PROMPT_TAIL, s["PICKED_LINKS_PROMPT_TAIL"]);
    assert_eq!(LINK_SOURCE_10000RECIPE, s["LINK_SOURCE_10000RECIPE"]);
    assert_eq!(LINK_SOURCE_WEB, s["LINK_SOURCE_WEB"]);
    assert_eq!(GROUNDING_REDIRECT_HOST, s["GROUNDING_REDIRECT_HOST"]);
    assert_eq!(s.as_object().unwrap().len(), 5);
    let n = &fx["numbers"];
    assert_eq!(LINK_CACHE_TTL.as_secs(), n["LINK_CACHE_TTL_SECONDS"]);
    assert_eq!(LINK_CACHE_MAX_ENTRIES as u64, n["LINK_CACHE_MAX_ENTRIES"]);
    assert_eq!(LINK_MAX_TITLES as u64, n["LINK_MAX_TITLES"]);
    assert_eq!(LINK_TITLE_MAX_CHARS as u64, n["LINK_TITLE_MAX_CHARS"]);
    assert_eq!(LINK_SEARCH_MIN_SECONDS, n["LINK_SEARCH_MIN_SECONDS"]);
    assert_eq!(n.as_object().unwrap().len(), 5);
    assert_eq!(LINK_RECIPE_HOSTS.to_vec(), strs(&fx["recipe_hosts"]));
    assert_eq!(
        LINK_10000RECIPE_HOSTS.to_vec(),
        strs(&fx["recipe_10000_hosts"])
    );
    assert_eq!(LINK_REJECT_HOSTS.to_vec(), strs(&fx["reject_hosts"]));
    assert_eq!(
        LINK_SEARCH_QUERY_KEYS.to_vec(),
        strs(&fx["search_query_keys"])
    );
    assert_eq!(LINK_NAME_SUFFIXES.to_vec(), strs(&fx["name_suffixes"]));
    // 넓은 꼬리 맞춤(`naver.com`·`tistory.com`·`daum.net`)은 없다
    for broad in ["naver.com", "tistory.com", "daum.net", "cj.co.kr"] {
        assert!(!LINK_RECIPE_HOSTS.contains(&broad), "{broad}");
        assert!(!builtin_recipe_host(broad), "{broad}");
    }
    assert_eq!(LINK_LABEL_WORDS.to_vec(), strs(&fx["label_words"]));
    // 하루·500개
    assert_eq!(LINK_CACHE_TTL, Duration::from_secs(24 * 60 * 60));
    assert_eq!(LINK_CACHE_MAX_ENTRIES, 500);
}

#[test]
fn prompts_match_the_shared_fixture_and_carry_only_titles() {
    let fx = fixture();
    let cases = fx["prompts"].as_array().unwrap();
    assert!(cases.len() >= 5);
    for c in cases {
        let titles = strs(&c["titles"]);
        let refs: Vec<&str> = titles.iter().map(String::as_str).collect();
        let prompt = picked_links_prompt(&refs);
        assert_eq!(prompt, c["expected"].as_str().unwrap());
        assert!(!prompt.contains('\n'));
        let body = prompt
            .strip_prefix(PICKED_LINKS_PROMPT_HEAD)
            .and_then(|p| p.strip_suffix(PICKED_LINKS_PROMPT_TAIL))
            .expect("머리말·꼬리말");
        let names: Vec<String> = refs
            .iter()
            .take(LINK_MAX_TITLES)
            .map(|t| query_title(t))
            .collect();
        assert_eq!(body, names.join(", "));
    }
    for word in ["지역", "동네", "가격", "시세", "냉장고", "재고"] {
        assert!(
            !PICKED_LINKS_PROMPT_HEAD.contains(word) && !PICKED_LINKS_PROMPT_TAIL.contains(word)
        );
    }
}

#[test]
fn link_keys_trusted_hosts_and_labels_match_the_shared_fixture() {
    let fx = fixture();
    for c in fx["link_keys"].as_array().unwrap() {
        let title = c["title"].as_str().unwrap();
        assert_eq!(link_keys(title), strs(&c["keys"]), "{title}");
        assert_eq!(
            cache_key(title).as_deref(),
            c["cache_key"].as_str(),
            "{title}"
        );
    }
    for c in fx["trusted_hosts"].as_array().unwrap() {
        let got = trusted_hosts(&strs(&c["urls"]));
        assert_eq!(got, strs(&c["expected"]));
        assert!(!got.iter().any(|h| LINK_REJECT_HOSTS.contains(&h.as_str())));
    }
    for c in fx["source_labels"].as_array().unwrap() {
        let url = c["url"].as_str().unwrap();
        assert_eq!(
            recipe_source_for(url),
            c["expected"].as_str().unwrap(),
            "{url}"
        );
        assert_eq!(
            is_cacheable_link(url),
            c["cacheable"].as_bool().unwrap(),
            "{url}"
        );
    }
}

/// 찾은 주소를 메뉴에 붙이는 규칙(보통 메뉴·대신 만든 메뉴 × 주소 종류)이 워커와 같다.
#[test]
fn apply_cases_match_the_shared_fixture() {
    let fx = fixture();
    let cases = fx["apply_cases"].as_array().unwrap();
    assert!(cases.len() >= 60);
    let opt = |v: &Value| v.as_str().map(String::from);
    for c in cases {
        let mut menu = RecommendedMenu {
            recipe_url: opt(&c["recipe_url"]),
            recipe_source: CATALOG_FALLBACK_RECIPE_SOURCE.into(),
            youtube_video_id: opt(&c["youtube_video_id"]),
            ..RecommendedMenu::new("김치찌개", c["summary"].as_str().unwrap())
        };
        let was_fallback = is_catalog_fallback_menu(&menu);
        let before = menu.recipe_url.clone();
        let hit = LinkHit {
            recipe_url: opt(&c["hit"]["recipe_url"]),
            youtube_url: opt(&c["hit"]["youtube_url"]),
        };
        let (recipe, youtube) = apply_hit(&mut menu, &hit);
        let got = json!({
            "recipe_url": menu.recipe_url,
            "recipe_source": menu.recipe_source,
            "youtube_url": menu.youtube_url,
            "recipe": recipe,
            "youtube": youtube,
            "needs_link": needs_link(&menu),
            "fallback": is_catalog_fallback_menu(&menu),
        });
        assert_eq!(got, c["expected"], "{c}");
        if was_fallback {
            // 대신 만든 메뉴는 표시를 잃지 않고, 만개의레시피 밖의 주소를 받지 않는다
            assert!(is_catalog_fallback_menu(&menu));
            assert_eq!(menu.recipe_source, CATALOG_FALLBACK_RECIPE_SOURCE);
            assert!(
                menu.recipe_url == before
                    || menu.recipe_url.as_deref().is_some_and(is_10000recipe_url)
            );
            // 워커가 그렇게 보낸 메뉴의 표기도 고치지 않는다
            let mut again = menu.clone();
            relabel_source(&mut again);
            assert_eq!(again.recipe_source, CATALOG_FALLBACK_RECIPE_SOURCE);
        }
    }
}

#[test]
fn match_cases_match_the_shared_fixture() {
    let fx = fixture();
    let cases = fx["match_cases"].as_array().unwrap();
    assert!(cases.len() >= 28);
    for c in cases {
        let name = c["name"].as_str().unwrap();
        let titles = strs(&c["titles"]);
        let refs: Vec<&str> = titles.iter().map(String::as_str).collect();
        assert!(c.get("grounding_titles").is_none(), "{name}");
        let trusted = trusted_hosts(&strs(&c["grounding_urls"]));
        let hits = match_links(&refs, c["text"].as_str().unwrap(), &trusted);
        let got: Vec<Value> = hits
            .iter()
            .map(|h| json!({"recipe_url": h.recipe_url, "youtube_url": h.youtube_url}))
            .collect();
        assert_eq!(Value::Array(got), c["expected"], "{name}");
        // 같은 답이면 언제나 같은 결과다
        assert_eq!(
            match_links(&refs, c["text"].as_str().unwrap(), &trusted),
            hits,
            "{name}"
        );
    }
    // 리뷰에서 찾은 경우: 이름이 들어 있기만 한 줄은 그 메뉴의 줄이 아니다
    let none = json!({"recipe_url": null, "youtube_url": null});
    for name in [
        "longer_unchosen_dish_does_not_attach_to_a_chosen_substring",
        "sundubu_is_not_dubu",
        "longer_dish_with_a_suffix",
        "a_line_naming_two_dishes_attaches_to_neither",
        "redirect_hosts_in_grounding_are_still_rejected",
    ] {
        let case = cases
            .iter()
            .find(|c| c["name"] == name)
            .unwrap_or_else(|| panic!("{name}"));
        assert!(
            case["expected"]
                .as_array()
                .unwrap()
                .iter()
                .all(|h| *h == none),
            "{name}"
        );
    }
}

#[test]
fn quota_low_matches_the_shared_fixture() {
    let fx = fixture();
    let mut s = Settings::for_tests();
    assert_eq!(
        s.ai_link_search_reserve,
        fx["link_search_reserve_default"].as_i64().unwrap()
    );
    assert_eq!(s.ai_link_search_reserve, 4);
    for c in fx["quota_low"].as_array().unwrap() {
        s.ai_link_search_reserve = c["reserve"].as_i64().unwrap();
        let status = AiQuotaBucketStatus {
            bucket: BUCKET_GEMINI_FREE.into(),
            label: String::new(),
            model_name: String::new(),
            configured: true,
            token_limit: 0,
            tokens_used: 0,
            tokens_remaining: 0,
            token_usage_percent: 0.0,
            request_limit: None,
            requests_used: 0,
            requests_remaining: None,
            search_limit: c["search_limit"].as_i64().unwrap(),
            searches_used: c["searches_used"].as_i64().unwrap(),
            searches_remaining: 0,
            status: c["status"].as_str().unwrap().into(),
            resets_at: utc_now(),
        };
        assert_eq!(
            search_quota_low(&s, &status),
            c["expected"].as_bool().unwrap(),
            "{c}"
        );
    }
}

// ---------------------------------------------------------------------------
// 가짜 검색(Gemini): 검색 호출마다 정해 둔 답을 돌려준다
// ---------------------------------------------------------------------------

struct ScriptedGemini {
    /// 검색 호출에 차례로 돌려줄 (답 글, 출처 주소)
    answers: Mutex<VecDeque<(String, Vec<String>)>>,
    searches: Mutex<Vec<String>>,
    output: AgentOutput,
    /// 검색 호출이 실패하는 모양(없으면 성공)
    search_failure: Mutex<Option<SearchFailure>>,
}

#[derive(Clone, Copy)]
enum SearchFailure {
    /// 보냈지만 제공자가 오류로 답함
    Http503,
    /// 마감이 가까워 클라이언트가 보내지 않음
    DeadlineSkipped,
}

impl ScriptedGemini {
    fn new(output: AgentOutput, answers: &[&str]) -> Arc<Self> {
        Arc::new(ScriptedGemini {
            answers: Mutex::new(answers.iter().map(|a| (a.to_string(), vec![])).collect()),
            searches: Mutex::new(vec![]),
            output,
            search_failure: Mutex::new(None),
        })
    }

    fn fail_searches(&self, failure: SearchFailure) {
        *self.search_failure.lock().unwrap() = Some(failure);
    }

    fn searches(&self) -> Vec<String> {
        self.searches.lock().unwrap().clone()
    }

    fn push(&self, text: &str, urls: &[&str]) {
        self.answers.lock().unwrap().push_back((
            text.to_string(),
            urls.iter().map(|t| t.to_string()).collect(),
        ));
    }
}

#[async_trait]
impl GeminiApi for ScriptedGemini {
    async fn generate(&self, _settings: &Settings, req: GeminiRequest<'_>) -> GeminiOutcome {
        let failure = *self.search_failure.lock().unwrap();
        if let (true, Some(failure)) = (req.use_search, failure) {
            self.searches.lock().unwrap().push(req.prompt.to_string());
            return GeminiOutcome {
                usage: None,
                result: Err(match failure {
                    SearchFailure::Http503 => {
                        LlmError::gemini("Gemini HTTP 503 (m)".to_string(), Some(503), false)
                    }
                    SearchFailure::DeadlineSkipped => LlmError::deadline_skipped(true),
                }),
            };
        }
        let (text, urls) = if req.use_search {
            self.searches.lock().unwrap().push(req.prompt.to_string());
            self.answers
                .lock()
                .unwrap()
                .pop_front()
                .unwrap_or_else(|| ("찾지 못했습니다.".into(), vec![]))
        } else {
            (self.output.to_json_string(), vec![])
        };
        let r = GeminiResult {
            text,
            model_name: "gemini-3.8-flash".into(),
            input_tokens: 40,
            output_tokens: 5,
            total_tokens: 45,
            search_calls: i64::from(req.use_search),
            grounding_urls: urls,
            has_usage: true,
            ..Default::default()
        };
        GeminiOutcome {
            usage: Some(r.clone()),
            result: Ok(r),
        }
    }
}

// ---------------------------------------------------------------------------
// helpers
// ---------------------------------------------------------------------------

fn settings(f: impl FnOnce(&mut Settings)) -> Arc<Settings> {
    let mut s = Settings::for_tests();
    s.ai_menu_mode = "live".into();
    s.ai_menu_pipeline = "fast".into();
    s.openai_api_key = "sk-test".into();
    s.gemini_api_key = "gm-test".into();
    s.ai_strict_free_tier_guard = true;
    s.ai_routing_strategy = "auto".into();
    s.gemini_daily_search_limit = 20;
    // 요청 수 한도는 이 테스트의 관심사가 아니다(검색 한도만 본다)
    s.gemini_daily_request_limit = 1000;
    s.ai_link_search_reserve = 4;
    f(&mut s);
    Arc::new(s)
}

fn item(id: i64, name: &str, days: i64) -> InventoryItem {
    InventoryItem {
        id,
        name: name.into(),
        category: "FRESH".into(),
        quantity: 1.0,
        unit: "개".into(),
        expiry_date: Some(today_kst() + chrono::Duration::days(days)),
        memo: None,
        ..Default::default()
    }
}

fn pantry() -> Vec<InventoryItem> {
    vec![
        item(1, "두부", 5),
        item(2, "김치", 20),
        item(3, "계란", 9),
        item(4, "돼지고기", 2),
        item(5, "대파", 5),
        item(6, "밥", 2),
    ]
}

fn owned(title: &str, items: &[(&str, i64)], recipe_url: Option<&str>) -> RecommendedMenu {
    RecommendedMenu {
        recipe_url: recipe_url.map(String::from),
        available_ingredients: items
            .iter()
            .map(|(n, id)| AvailableIngredient {
                matched_item_id: Some(*id),
                ..AvailableIngredient::named(n)
            })
            .collect(),
        ..RecommendedMenu::new(title, "요약")
    }
}

fn two_menus() -> AgentOutput {
    AgentOutput::with_menus(
        "서울",
        vec![
            // 검색 글 없이 모델이 적은 주소는 쓰지 않는다
            owned(
                "두부 김치",
                &[("두부", 1), ("김치", 2)],
                Some("https://www.10000recipe.com/recipe/999"),
            ),
            owned("계란말이", &[("계란", 3)], None),
        ],
    )
}

fn store_with_searches(used: i64) -> Arc<MemoryUsageStore> {
    let store = MemoryUsageStore::default();
    if used > 0 {
        let mut e = UsageEntry::new(
            BUCKET_GEMINI_FREE,
            "gemini-3.8-flash",
            "RECIPE_RESEARCH",
            10,
        );
        e.search_calls = used;
        store.push(e);
    }
    Arc::new(store)
}

struct Run {
    out: AgentOutput,
    ctx: AiUsageContext,
    prompt: String,
}

impl Run {
    fn trace(&self) -> Value {
        serde_json::from_str(&self.ctx.trace.build(&TraceOutcome::default()).unwrap()).unwrap()
    }

    fn roles(&self) -> Vec<(String, i64)> {
        self.ctx
            .records
            .iter()
            .map(|r| (r.task_role.clone(), r.search_calls))
            .collect()
    }

    fn titles(&self) -> Vec<&str> {
        self.out.menus.iter().map(|m| m.title.as_str()).collect()
    }

    fn by_title(&self, title: &str) -> &RecommendedMenu {
        self.out
            .menus
            .iter()
            .find(|m| m.title == title)
            .unwrap_or_else(|| panic!("{title}: {:?}", self.titles()))
    }
}

struct Env {
    s: Arc<Settings>,
    openai: Arc<FakeOpenAi>,
    gemini: Arc<ScriptedGemini>,
    youtube: Arc<FakeYoutube>,
    svc: AiServices,
}

fn env(s: Arc<Settings>, output: AgentOutput, answers: &[&str]) -> Env {
    let openai = Arc::new(FakeOpenAi::new(output.clone(), Some((100, 10, 110))));
    let gemini = ScriptedGemini::new(output, answers);
    let youtube = Arc::new(FakeYoutube::default());
    let svc = AiServices::new(s.clone(), reqwest::Client::new())
        .with_openai(openai.clone())
        .with_gemini(gemini.clone())
        .with_youtube(youtube.clone());
    Env {
        s,
        openai,
        gemini,
        youtube,
        svc,
    }
}

async fn run_with(
    e: &Env,
    items: &[InventoryItem],
    request: &MenuRecommendationRequest,
    used: i64,
) -> Run {
    let mut ctx = AiUsageContext::new(
        e.s.clone(),
        store_with_searches(used),
        Arc::new(ReservationRegistry::default()),
        None,
    );
    let (out, _model) = generate_menu_recommendation(
        &e.svc,
        &HouseholdInfo::default(),
        items,
        request,
        None,
        &mut ctx,
    )
    .await
    .unwrap();
    let prompt = e
        .openai
        .calls()
        .last()
        .map(|c| c.user.clone())
        .unwrap_or_default();
    Run { out, ctx, prompt }
}

// ---------------------------------------------------------------------------
// 고른 뒤 검색
// ---------------------------------------------------------------------------

#[tokio::test]
async fn picks_first_then_searches_once_for_the_final_titles() {
    let s = settings(|_| {});
    let e = env(
        s,
        two_menus(),
        &[&format!(
            "두부김치 | {R}1 | https://www.youtube.com/watch?v=abcdefghijk\n\
             계란말이 | https://evil.example.com/x\n된장찌개 | {R}3"
        )],
    );
    let r = run_with(&e, &pantry(), &MenuRecommendationRequest::default(), 0).await;
    // 합성 한 번 → 검색 한 번(순서대로)
    assert_eq!(
        r.roles(),
        vec![
            ("SYNTHESIS".to_string(), 0),
            ("RECIPE_RESEARCH".to_string(), 1)
        ]
    );
    // 고르기 전에는 검색하지 않는다 — 프롬프트에 웹검색 글·머리말·표시 줄이 없고, 금지 문장이 마지막이다
    assert!(!r.prompt.contains(RESEARCH_BLOCK_START) && !r.prompt.contains("웹검색 참고("));
    assert!(r.prompt.ends_with(&format!("- {DATA_ONLY_GUARD}")));
    assert!(e.openai.calls()[0].system.ends_with(DATA_ONLY_GUARD));
    // 질의: 마지막 메뉴 제목만(띄어 쓴 제목은 목록의 제목으로 맞춘 뒤)
    let searches = e.gemini.searches();
    assert_eq!(searches, vec![picked_links_prompt(&r.titles())]);
    assert!(r.titles().contains(&"두부김치") && r.titles().contains(&"계란말이"));
    for word in ["대파", "밥", "servings", "서울", "지역", "가격"] {
        assert!(!searches[0].contains(word), "{word}: {}", searches[0]);
    }
    // 붙이기: 제목 줄의 주소만. 모델이 적은 주소(…/recipe/999)는 쓰지 않는다
    let tofu = r.by_title("두부김치");
    assert_eq!(tofu.recipe_url.as_deref(), Some(&*format!("{R}1")));
    assert_eq!(tofu.recipe_source, LINK_SOURCE_10000RECIPE);
    assert_eq!(tofu.youtube_video_id.as_deref(), Some("abcdefghijk"));
    // 모르는 호스트의 주소는 붙이지 않는다 — 검색 페이지 링크 그대로
    let egg = r.by_title("계란말이");
    assert!(egg.recipe_url.as_deref().unwrap().starts_with(SEARCH_PAGE));
    assert_eq!(egg.recipe_source, CATALOG_FALLBACK_RECIPE_SOURCE);
    // 목록에 없는 요리(된장찌개)의 주소는 어디에도 붙지 않는다
    assert!(
        r.out
            .menus
            .iter()
            .all(|m| m.recipe_url.as_deref() != Some(&*format!("{R}3")))
    );
    let t = r.trace();
    assert_eq!(
        t["links"],
        json!({"searched": 2, "cached": 0, "attached": 1, "skipped_quota": 0})
    );
    assert_eq!(t["search_calls"], 1);
    assert_eq!(
        t["stages"].as_array().unwrap().last().unwrap()["stage"],
        "attach_links"
    );
    // 요약에는 수치만 있다(제목·주소 없음)
    let text = t.to_string();
    assert!(!text.contains("10000recipe") && !text.contains("두부") && !text.contains("http"));
    assert!(
        r.out
            .fallback_notice
            .as_deref()
            .is_none_or(|n| !n.contains("웹검색"))
    );
}

#[tokio::test]
async fn attached_youtube_links_go_through_the_existing_oembed_check() {
    let s = settings(|s| s.ai_menu_youtube_verify_enabled = true);
    let e = env(
        s,
        two_menus(),
        &[&format!(
            "두부김치 | {R}1 | https://www.youtube.com/watch?v=abcdefghijk\n\
             계란말이 | {R}2 | https://youtu.be/zzzzzzzzzzz"
        )],
    );
    // 하나는 있는 영상, 하나는 없는 영상
    e.youtube.set_oembed(|vid| match vid {
        "abcdefghijk" => (Some(true), Some("두부김치 만들기".into())),
        _ => (Some(false), None),
    });
    let r = run_with(&e, &pantry(), &MenuRecommendationRequest::default(), 0).await;
    let tofu = r.by_title("두부김치");
    assert_eq!(tofu.youtube_video_id.as_deref(), Some("abcdefghijk"));
    assert_eq!(tofu.youtube_title.as_deref(), Some("두부김치 만들기"));
    let egg = r.by_title("계란말이");
    assert_eq!(egg.recipe_url.as_deref(), Some(&*format!("{R}2")));
    assert!(egg.youtube_url.is_none() && egg.youtube_video_id.is_none());
    // 없는 영상은 기억하지 않는다
    assert_eq!(
        e.svc.link_cache.get("계란말이"),
        Some(LinkHit {
            recipe_url: Some(format!("{R}2")),
            youtube_url: None
        })
    );
    assert!(
        e.svc
            .link_cache
            .get("두부김치")
            .unwrap()
            .youtube_url
            .is_some()
    );
}

#[tokio::test]
async fn low_search_quota_skips_the_lookup_and_exhausted_keeps_the_notice() {
    for (used, searched, notice) in [
        (0, true, false),
        (15, true, false),
        (16, false, false),
        (19, false, false),
        (20, false, true),
    ] {
        let e = env(
            settings(|_| {}),
            two_menus(),
            &[&format!("두부김치 | {R}1")],
        );
        let r = run_with(&e, &pantry(), &MenuRecommendationRequest::default(), used).await;
        assert_eq!(
            e.gemini.searches().len(),
            usize::from(searched),
            "used={used}"
        );
        let t = r.trace();
        if searched {
            assert_eq!(r.by_title("두부김치").recipe_url, Some(format!("{R}1")));
            assert_eq!(t["links"]["skipped_quota"], 0);
        } else {
            // 남은 검색이 예비분(4회) 이하면 하지 않는다 — 메뉴는 검색 페이지 링크 그대로
            for m in &r.out.menus {
                assert!(m.recipe_url.as_deref().unwrap().starts_with(SEARCH_PAGE));
                assert_eq!(m.recipe_source, CATALOG_FALLBACK_RECIPE_SOURCE);
            }
            assert_eq!(t["links"]["searched"], 0, "used={used}");
            assert_eq!(
                t["links"]["skipped_quota"],
                r.out.menus.len(),
                "used={used}"
            );
            assert_eq!(r.roles(), vec![("SYNTHESIS".to_string(), 0)]);
            assert!(r.ctx.search_skipped);
        }
        // 안내 문구는 한도가 끝났을 때만(적을 때는 없다)
        let has_notice = r
            .out
            .fallback_notice
            .as_deref()
            .is_some_and(|n| n.contains(SEARCH_EXHAUSTED_NOTICE));
        assert_eq!(
            has_notice, notice,
            "used={used}: {:?}",
            r.out.fallback_notice
        );
        assert_eq!(
            r.ctx.notices.iter().any(|n| n == SEARCH_EXHAUSTED_NOTICE),
            notice
        );
    }
}

#[tokio::test]
async fn cache_hit_avoids_the_second_search_until_it_expires() {
    let base = Instant::now();
    let offset = Arc::new(AtomicU64::new(0));
    let clock = offset.clone();
    let cache = Arc::new(LinkCache::with_clock(move || {
        base + Duration::from_secs(clock.load(Ordering::SeqCst))
    }));
    let s = settings(|_| {});
    let answer = format!("두부김치 | {R}1\n계란말이 | {R}2");
    let mut e = env(s, two_menus(), &[&answer]);
    e.svc = AiServices::new(e.s.clone(), reqwest::Client::new())
        .with_openai(e.openai.clone())
        .with_gemini(e.gemini.clone())
        .with_youtube(e.youtube.clone())
        .with_link_cache(cache.clone());
    let request = MenuRecommendationRequest::default();

    let first = run_with(&e, &pantry(), &request, 0).await;
    assert_eq!(e.gemini.searches().len(), 1);
    assert_eq!(first.trace()["links"]["attached"], 2);
    assert_eq!(cache.len(), 2);

    // 두 번째 요청: 기억해 둔 링크를 쓴다 — 검색하지 않는다(검색 사용량도 없다)
    let second = run_with(&e, &pantry(), &request, 1).await;
    assert_eq!(e.gemini.searches().len(), 1, "다시 검색하지 않는다");
    assert_eq!(second.roles(), vec![("SYNTHESIS".to_string(), 0)]);
    assert_eq!(
        second.by_title("두부김치").recipe_url,
        Some(format!("{R}1"))
    );
    assert_eq!(
        second.by_title("계란말이").recipe_url,
        Some(format!("{R}2"))
    );
    assert_eq!(
        second.trace()["links"],
        json!({"searched": 0, "cached": 2, "attached": 2, "skipped_quota": 0})
    );
    // 검색 한도가 끝난 날에도 기억해 둔 링크는 쓴다(안내 없음 — 검색할 것이 없다)
    let third = run_with(&e, &pantry(), &request, 20).await;
    assert_eq!(third.by_title("두부김치").recipe_url, Some(format!("{R}1")));
    assert!(
        !third
            .ctx
            .notices
            .iter()
            .any(|n| n == SEARCH_EXHAUSTED_NOTICE)
    );

    // 하루가 지나면 다시 검색한다
    offset.store(LINK_CACHE_TTL.as_secs(), Ordering::SeqCst);
    e.gemini.push(&answer, &[]);
    let fourth = run_with(&e, &pantry(), &request, 1).await;
    assert_eq!(e.gemini.searches().len(), 2);
    assert_eq!(fourth.trace()["links"]["searched"], 2);
}

#[tokio::test]
async fn catalog_fallback_and_filled_menus_get_links_too() {
    // 모델의 메뉴가 모두 실제로 없는 요리 이름 → 실제 요리 목록의 후보로 대신 만든다
    let invented = AgentOutput::with_menus(
        "서울",
        vec![owned(
            "김치 두부 계란 대파 볶음탕",
            &[("김치", 2), ("두부", 1), ("계란", 3)],
            None,
        )],
    );
    let probe = env(settings(|_| {}), invented.clone(), &[]);
    let r = run_with(&probe, &pantry(), &MenuRecommendationRequest::default(), 0).await;
    let titles: Vec<String> = r.titles().iter().map(|t| t.to_string()).collect();
    assert!(!titles.is_empty() && r.out.menus.iter().all(is_catalog_fallback_menu));
    assert!(
        r.out
            .fallback_notice
            .as_deref()
            .unwrap()
            .contains(CATALOG_FALLBACK_NOTICE)
    );
    let refs: Vec<&str> = titles.iter().map(String::as_str).collect();
    // 대신 만든 메뉴의 제목으로 검색한다
    assert_eq!(probe.gemini.searches(), vec![picked_links_prompt(&refs)]);

    let answer: String = titles
        .iter()
        .enumerate()
        .map(|(i, t)| format!("{t} | {R}{}\n", i + 10))
        .collect();
    let e = env(settings(|_| {}), invented.clone(), &[&answer]);
    let r = run_with(&e, &pantry(), &MenuRecommendationRequest::default(), 0).await;
    for (i, m) in r.out.menus.iter().enumerate() {
        assert_eq!(m.recipe_url, Some(format!("{R}{}", i + 10)), "{}", m.title);
        // 출처 표기는 그대로 — 앱이 이 표기와 요약 글로 대신 만든 메뉴를 알아본다
        assert_eq!(m.recipe_source, CATALOG_FALLBACK_RECIPE_SOURCE);
        assert!(is_catalog_fallback_menu(m), "{}", m.title);
    }
    assert_eq!(r.trace()["links"]["attached"], titles.len());

    // 만개의레시피 밖의 주소는 대신 만든 메뉴에 붙이지 않는다(검색 페이지 링크 그대로). 유튜브 주소는 붙인다
    let answer: String = titles
        .iter()
        .enumerate()
        .map(|(i, t)| {
            format!("{t} | https://blog.naver.com/a/{i} | https://youtu.be/abcdefghij{i}\n")
        })
        .collect();
    let e = env(settings(|_| {}), invented.clone(), &[&answer]);
    let r = run_with(&e, &pantry(), &MenuRecommendationRequest::default(), 0).await;
    assert_eq!(e.gemini.searches().len(), 1);
    for (i, m) in r.out.menus.iter().enumerate() {
        assert!(m.recipe_url.as_deref().unwrap().starts_with(SEARCH_PAGE));
        assert_eq!(m.recipe_source, CATALOG_FALLBACK_RECIPE_SOURCE);
        assert!(is_catalog_fallback_menu(m));
        assert_eq!(
            m.youtube_video_id.as_deref(),
            Some(&*format!("abcdefghij{i}"))
        );
        // 찾은 주소는 그 요리의 주소로 기억한다(다음 요청이 같은 검색을 되풀이하지 않게)
        let key = cache_key(&m.title).expect("목록의 요리");
        assert_eq!(
            e.svc.link_cache.get(&key).unwrap().recipe_url,
            Some(format!("https://blog.naver.com/a/{i}"))
        );
    }
    assert_eq!(
        r.trace()["links"],
        json!({"searched": titles.len(), "cached": 0, "attached": 0, "skipped_quota": 0})
    );
    // 같은 요청을 또 해도 다시 검색하지 않는다(기억해 둔 것이 있다) — 표시는 그대로
    let again = run_with(&e, &pantry(), &MenuRecommendationRequest::default(), 1).await;
    assert_eq!(e.gemini.searches().len(), 1);
    assert!(again.out.menus.iter().all(is_catalog_fallback_menu));
    assert_eq!(again.trace()["links"]["searched"], 0);

    // 모자란 자리만 채운 메뉴도 같다(모델의 메뉴 하나 + 채운 메뉴)
    let one = AgentOutput::with_menus("서울", vec![owned("계란말이", &[("계란", 3)], None)]);
    let e = env(
        settings(|s| s.ai_catalog_partial_fill_enabled = true),
        one,
        &[],
    );
    let r = run_with(&e, &pantry(), &MenuRecommendationRequest::default(), 0).await;
    assert!(r.out.menus.len() >= 2, "{:?}", r.titles());
    assert_eq!(e.gemini.searches(), vec![picked_links_prompt(&r.titles())]);
    assert_eq!(r.trace()["links"]["searched"], r.out.menus.len());
}

#[tokio::test]
async fn free_generation_path_is_unchanged() {
    // 후보가 3개보다 적은 냉장고: 전과 같이 고르기 전에 재료 이름으로 검색하고 그 글을 프롬프트에 싣는다
    let items = vec![item(1, "미나리", 3), item(2, "샤인머스켓", 7)];
    let output = AgentOutput::with_menus(
        "서울",
        vec![
            owned("미나리무침", &[("미나리", 1)], Some(&format!("{R}5"))),
            owned("미나리전", &[("미나리", 1)], None),
        ],
    );
    let e = env(
        settings(|_| {}),
        output,
        &[&format!("미나리무침 {R}5"), &format!("미나리전 | {R}6")],
    );
    let r = run_with(&e, &items, &MenuRecommendationRequest::default(), 0).await;
    // 검색은 고르기 전 한 번뿐 — 고른 뒤에 또 하지 않는다
    assert_eq!(
        r.roles(),
        vec![
            ("RECIPE_RESEARCH".to_string(), 1),
            ("SYNTHESIS".to_string(), 0)
        ]
    );
    let searches = e.gemini.searches();
    assert_eq!(searches.len(), 1);
    assert!(
        searches[0].starts_with("냉장고 재료(미나리"),
        "{}",
        searches[0]
    );
    assert!(r.prompt.contains(&format!(
        "{RESEARCH_BLOCK_HEADER}\n{RESEARCH_BLOCK_START}\n미나리무침 {R}5"
    )));
    assert_eq!(r.prompt.matches(RESEARCH_BLOCK_START).count(), 1);
    assert_eq!(r.prompt.matches(RESEARCH_BLOCK_END).count(), 1);
    assert!(r.prompt.ends_with(&format!("- {DATA_ONLY_GUARD}")));
    assert!(r.ctx.research_before_pick);
    // 검색 글을 보고 모델이 적은 주소는 그대로, 없는 메뉴는 검색 페이지 링크
    assert_eq!(r.by_title("미나리무침").recipe_url, Some(format!("{R}5")));
    assert!(
        r.by_title("미나리전")
            .recipe_url
            .as_deref()
            .unwrap()
            .starts_with(SEARCH_PAGE)
    );
    assert_eq!(
        r.trace()["links"],
        json!({"searched": 0, "cached": 0, "attached": 0, "skipped_quota": 0})
    );
}

#[tokio::test]
async fn stub_mode_never_searches() {
    let s = settings(|s| s.ai_menu_mode = "stub".into());
    let e = env(s, two_menus(), &[&format!("두부김치 | {R}1")]);
    let r = run_with(&e, &pantry(), &MenuRecommendationRequest::default(), 0).await;
    assert!(e.gemini.searches().is_empty() && e.openai.calls().is_empty());
    assert!(r.trace().get("links").is_none());
    assert!(!r.out.menus.is_empty());
}

// ---------------------------------------------------------------------------
// 워커가 만든 결과: 다시 검색하지 않는다
// ---------------------------------------------------------------------------

struct FakeWorker {
    reply: WorkerResult,
    calls: Mutex<usize>,
}

#[async_trait]
impl PyWorkerApi for FakeWorker {
    async fn run_deepagents(&self, _settings: &Settings, _body: &Value) -> WorkerResult {
        *self.calls.lock().unwrap() += 1;
        self.reply.clone()
    }
}

#[tokio::test]
async fn worker_results_are_not_searched_again_and_fallback_menus_keep_their_label() {
    let s = settings(|s| {
        s.ai_menu_pipeline = "deepagents".into();
        s.py_ai_worker_url = "http://worker.test".into();
    });
    // 워커가 실제 요리 목록으로 대신 만든 메뉴에 만개의레시피 링크를 붙여 보낸 결과(출처 표기는 그대로 온다)
    let probe = env(
        settings(|_| {}),
        AgentOutput::with_menus(
            "서울",
            vec![owned(
                "김치 두부 계란 대파 볶음탕",
                &[("김치", 2), ("두부", 1), ("계란", 3)],
                None,
            )],
        ),
        &[],
    );
    let fallback = run_with(&probe, &pantry(), &MenuRecommendationRequest::default(), 20).await;
    let mut menus = fallback.out.menus.clone();
    assert!(menus.iter().all(is_catalog_fallback_menu));
    menus[0].recipe_url = Some(format!("{R}10"));
    let worker_output = AgentOutput::with_menus("서울", menus.clone());
    let worker = Arc::new(FakeWorker {
        reply: Ok(WorkerSuccess {
            output: serde_json::from_str(&worker_output.to_json_string()).unwrap(),
            synthesis_model: "gpt-5.6-luna".into(),
            usage: vec![WorkerUsage {
                provider: "openai_bulk".into(),
                model_name: "gpt-5.6-luna".into(),
                task_role: "SYNTHESIS".into(),
                input_tokens: 100,
                output_tokens: 10,
                total_tokens: 110,
                search_calls: 0,
            }],
            notices: vec![],
            route: None,
            trace: Some(json!({
                "links": {"searched": 2, "cached": 0, "attached": 1, "skipped_quota": 0}
            })),
        }),
        calls: Mutex::new(0),
    });
    let mut e = env(s, two_menus(), &[&format!("두부김치 | {R}1")]);
    e.svc = AiServices::new(e.s.clone(), reqwest::Client::new())
        .with_openai(e.openai.clone())
        .with_gemini(e.gemini.clone())
        .with_youtube(e.youtube.clone())
        .with_py_worker(worker.clone());
    let r = run_with(&e, &pantry(), &MenuRecommendationRequest::default(), 0).await;
    assert_eq!(*worker.calls.lock().unwrap(), 1);
    // 이 서버는 다시 검색하지 않는다(워커가 이미 찾았다) — LLM 호출도 없다
    assert!(e.gemini.searches().is_empty() && e.openai.calls().is_empty());
    let first = &r.out.menus[0];
    assert_eq!(first.recipe_url, Some(format!("{R}10")));
    // 이유 줄은 대신 만든 메뉴로 다시 만들고(`냉장고 재료만` 없음), 출처 표기는 고치지 않는다 — 앱이 그 표기로
    // 대신 만든 메뉴를 알아본다
    assert_eq!(first.recipe_source, CATALOG_FALLBACK_RECIPE_SOURCE);
    assert!(is_catalog_fallback_menu(first));
    assert!(
        first
            .reason_line
            .as_deref()
            .is_none_or(|l| !l.contains("냉장고 재료만")),
        "{:?}",
        first.reason_line
    );
    // 링크를 못 받은 메뉴는 검색 페이지 링크·표기 그대로
    for m in &r.out.menus[1..] {
        assert!(m.recipe_url.as_deref().unwrap().starts_with(SEARCH_PAGE));
        assert_eq!(m.recipe_source, CATALOG_FALLBACK_RECIPE_SOURCE);
    }
    let t = r.trace();
    assert_eq!(t["pipeline"], "worker");
    // 워커의 수치는 워커 요약에, 이 서버의 수치(검색 0)는 `links` 에 있다
    assert_eq!(t["worker"]["links"]["searched"], 2);
    assert_eq!(t["links"]["searched"], 0);
    assert_eq!(t["search_calls"], 0);

    // 이 서버가 기억해 둔 링크가 있으면 그것은 쓴다(검색 없이)
    if let Some(m) = r.out.menus.get(1) {
        let key = cache_key(&m.title).expect("목록의 요리");
        e.svc.link_cache.put(
            &key,
            &LinkHit {
                recipe_url: Some(format!("{R}77")),
                youtube_url: None,
            },
        );
        let again = run_with(&e, &pantry(), &MenuRecommendationRequest::default(), 0).await;
        assert!(e.gemini.searches().is_empty());
        assert_eq!(again.out.menus[1].recipe_url, Some(format!("{R}77")));
        assert_eq!(
            again.out.menus[1].recipe_source,
            CATALOG_FALLBACK_RECIPE_SOURCE
        );
        assert_eq!(again.trace()["links"]["cached"], 1);
    }
}

/// 워커가 메뉴 없음(422)으로 답한 요청: 이 서버가 실제 요리 목록으로 대신 만들고, 그 메뉴의 링크를 여기서
/// 찾는다 — 대신 만든 메뉴의 규칙(표기 그대로·만개의레시피 주소만)대로. 검색이 실패해도 요청은 실패하지 않는다.
#[tokio::test]
async fn worker_no_menu_fallback_menus_go_through_link_lookup_and_never_fail_on_it() {
    fn no_menu_worker() -> Arc<FakeWorker> {
        let mut details = serde_json::Map::new();
        details.insert("fridge_only".into(), json!(true));
        details.insert("selected_item_ids".into(), json!([]));
        details.insert("quota_consumed".into(), json!(false));
        Arc::new(FakeWorker {
            reply: Err(WorkerError::Status {
                status: 422,
                code: Some(FRIDGE_ONLY_NO_MENU_CODE.into()),
                message: "워커: 냉장고 재료만으로는 만들 수 있는 요리를 찾지 못했어요.".into(),
                details,
                usage: vec![],
            }),
            calls: Mutex::new(0),
        })
    }
    fn worker_env(answers: &[&str]) -> (Env, Arc<FakeWorker>) {
        let s = settings(|s| {
            s.ai_menu_pipeline = "deepagents".into();
            s.py_ai_worker_url = "http://worker.test".into();
        });
        let worker = no_menu_worker();
        let mut e = env(s, two_menus(), answers);
        e.svc = AiServices::new(e.s.clone(), reqwest::Client::new())
            .with_openai(e.openai.clone())
            .with_gemini(e.gemini.clone())
            .with_youtube(e.youtube.clone())
            .with_py_worker(worker.clone());
        (e, worker)
    }
    let request = MenuRecommendationRequest {
        fridge_only: true,
        ..Default::default()
    };

    // 1) 검색이 답하지 않는 경우(찾지 못함): 메뉴는 검색 페이지 링크 그대로
    let (e, worker) = worker_env(&[]);
    let r = run_with(&e, &pantry(), &request, 0).await;
    assert_eq!(*worker.calls.lock().unwrap(), 1);
    assert!(e.openai.calls().is_empty(), "LLM 합성은 없다");
    let titles: Vec<String> = r.titles().iter().map(|t| t.to_string()).collect();
    assert!(!titles.is_empty() && r.out.menus.iter().all(is_catalog_fallback_menu));
    let refs: Vec<&str> = titles.iter().map(String::as_str).collect();
    assert_eq!(e.gemini.searches(), vec![picked_links_prompt(&refs)]);
    let t = r.trace();
    assert_eq!(t["pipeline"], "worker");
    assert_eq!(t["catalog_fallback"]["reason"], "no_menu");
    assert_eq!(t["links"]["searched"], titles.len());
    assert_eq!(t["links"]["attached"], 0);

    // 2) 만개의레시피 주소와 다른 사이트의 주소가 섞인 답: 대신 만든 메뉴의 규칙대로 붙인다
    let answer: String = titles
        .iter()
        .enumerate()
        .map(|(i, t)| match i {
            0 => format!("{t} | {R}{}\n", i + 10),
            _ => format!("{t} | https://blog.naver.com/a/{i}\n"),
        })
        .collect();
    let (e, _) = worker_env(&[&answer]);
    let r = run_with(&e, &pantry(), &request, 0).await;
    assert_eq!(r.titles(), refs);
    for (i, m) in r.out.menus.iter().enumerate() {
        assert_eq!(m.recipe_source, CATALOG_FALLBACK_RECIPE_SOURCE);
        assert!(is_catalog_fallback_menu(m));
        match i {
            0 => assert_eq!(m.recipe_url, Some(format!("{R}10"))),
            _ => assert!(m.recipe_url.as_deref().unwrap().starts_with(SEARCH_PAGE)),
        }
    }
    assert_eq!(r.trace()["links"]["attached"], 1);
    assert_eq!(
        r.roles(),
        vec![("RECIPE_RESEARCH".to_string(), 1)],
        "검색 한 번만 기록된다"
    );

    // 3) 검색이 실패해도(제공자 오류·한도 소진) 요청은 실패하지 않는다 — 메뉴는 그대로 나간다
    let (e, _) = worker_env(&[]);
    e.gemini.fail_searches(SearchFailure::Http503);
    let r = run_with(&e, &pantry(), &request, 0).await;
    assert_eq!(e.gemini.searches().len(), 1);
    assert_eq!(r.titles(), refs);
    for m in &r.out.menus {
        assert!(m.recipe_url.as_deref().unwrap().starts_with(SEARCH_PAGE));
        assert!(is_catalog_fallback_menu(m));
    }
    assert!(r.ctx.search_skipped);
    assert_eq!(r.trace()["links"]["attached"], 0);
    let (e, _) = worker_env(&[]);
    let r = run_with(&e, &pantry(), &request, 20).await;
    assert!(e.gemini.searches().is_empty());
    assert_eq!(r.titles(), refs);
    assert!(
        r.out
            .fallback_notice
            .as_deref()
            .unwrap()
            .contains(SEARCH_EXHAUSTED_NOTICE)
    );
}

// ---------------------------------------------------------------------------
// 남은 시간·진행 안내·`searched` (검색 호출을 실제로 보낸 때만)
// ---------------------------------------------------------------------------

struct Stages(Mutex<Vec<String>>);

#[async_trait]
impl ProgressSink for Stages {
    async fn update(&self, stage: &str) {
        self.0.lock().unwrap().push(stage.into());
    }
}

fn search_page_menus() -> AgentOutput {
    AgentOutput::with_menus(
        "서울",
        ["두부김치", "계란말이"]
            .into_iter()
            .map(|title| RecommendedMenu {
                recipe_url: Some(format!("{SEARCH_PAGE}{title}")),
                recipe_source: CATALOG_FALLBACK_RECIPE_SOURCE.into(),
                ..RecommendedMenu::new(title, "요약")
            })
            .collect(),
    )
}

/// 마지막 단계만 부른다(마감을 넣어 본다).
async fn attach_with_deadline(
    e: &Env,
    seconds_left: Option<u64>,
) -> (AgentOutput, AiUsageContext, Vec<String>) {
    let mut ctx = AiUsageContext::new(
        e.s.clone(),
        store_with_searches(0),
        Arc::new(ReservationRegistry::default()),
        None,
    );
    ctx.deadline = seconds_left.map(|s| tokio::time::Instant::now() + Duration::from_secs(s));
    let stages = Stages(Mutex::new(vec![]));
    let out = attach_recipe_links(
        &e.svc,
        &mut ctx,
        search_page_menus(),
        LinkMode::Search,
        Some(&stages),
    )
    .await;
    let seen = stages.0.lock().unwrap().clone();
    (out, ctx, seen)
}

fn links_of(ctx: &AiUsageContext) -> Value {
    let t: Value =
        serde_json::from_str(&ctx.trace.build(&TraceOutcome::default()).unwrap()).unwrap();
    t["links"].clone()
}

#[tokio::test]
async fn lookup_needs_enough_time_for_the_call_and_reports_only_calls_actually_sent() {
    // 옛 앱은 진행 안내를 그대로 보인다 — 짧고 부드러운 말이다
    assert_eq!(LINK_LOOKUP_PROGRESS, "레시피를 찾아보고 있어요");
    // 검색 호출은 여유 20초 + 최소 5초가 남아야 나간다 — 그보다 적게 남으면 하지 않는다
    let need = (DEADLINE_RESERVE + MIN_CALL_TIMEOUT).as_secs();
    assert_eq!(need, 25);
    assert!(LINK_SEARCH_MIN_SECONDS < need);
    let answer = format!("두부김치 | {R}1\n계란말이 | {R}2");
    for left in [
        3,
        LINK_SEARCH_MIN_SECONDS - 1,
        LINK_SEARCH_MIN_SECONDS + 1,
        need - 2,
    ] {
        let e = env(settings(|_| {}), two_menus(), &[&answer]);
        let (out, ctx, seen) = attach_with_deadline(&e, Some(left)).await;
        // 검색하지 않는다: 호출·진행 안내·`searched`·사용량 기록이 모두 없다
        assert!(e.gemini.searches().is_empty(), "left={left}");
        assert!(seen.is_empty(), "left={left}: {seen:?}");
        assert_eq!(
            links_of(&ctx),
            json!({"searched": 0, "cached": 0, "attached": 0, "skipped_quota": 0}),
            "left={left}"
        );
        assert!(ctx.records.is_empty() && ctx.notices.is_empty());
        for m in &out.menus {
            assert!(m.recipe_url.as_deref().unwrap().starts_with(SEARCH_PAGE));
        }
    }
    // 시간이 넉넉하거나 마감이 없으면 한다 — 진행 안내는 보내기 바로 전에 한 번
    for left in [Some(need + 5), Some(600), None] {
        let e = env(settings(|_| {}), two_menus(), &[&answer]);
        let (out, ctx, seen) = attach_with_deadline(&e, left).await;
        assert_eq!(e.gemini.searches().len(), 1, "left={left:?}");
        assert_eq!(
            seen,
            vec![LINK_LOOKUP_PROGRESS.to_string()],
            "left={left:?}"
        );
        assert_eq!(
            links_of(&ctx),
            json!({"searched": 2, "cached": 0, "attached": 2, "skipped_quota": 0})
        );
        assert_eq!(out.menus[0].recipe_url, Some(format!("{R}1")));
        assert_eq!(out.menus[0].recipe_source, LINK_SOURCE_10000RECIPE);
    }

    // 보냈지만 제공자가 오류로 답한 호출은 센다(메뉴는 그대로)
    let e = env(settings(|_| {}), two_menus(), &[]);
    e.gemini.fail_searches(SearchFailure::Http503);
    let (out, ctx, seen) = attach_with_deadline(&e, None).await;
    assert_eq!(seen.len(), 1);
    assert_eq!(links_of(&ctx)["searched"], 2);
    assert_eq!(links_of(&ctx)["attached"], 0);
    assert!(ctx.search_skipped && out.menus.iter().all(needs_link));
    // 클라이언트가 마감 때문에 보내지 않은 호출은 세지 않는다
    let e = env(settings(|_| {}), two_menus(), &[]);
    e.gemini.fail_searches(SearchFailure::DeadlineSkipped);
    let (_, ctx, _) = attach_with_deadline(&e, None).await;
    assert_eq!(links_of(&ctx)["searched"], 0);
    assert!(ctx.records.is_empty());

    // Gemini 가 설정되지 않았으면 호출도 진행 안내도 없다
    let e = env(
        settings(|s| s.gemini_api_key = String::new()),
        two_menus(),
        &[&answer],
    );
    let (_, ctx, seen) = attach_with_deadline(&e, None).await;
    assert!(e.gemini.searches().is_empty() && seen.is_empty());
    assert_eq!(links_of(&ctx)["searched"], 0);
}

#[tokio::test]
async fn grounding_only_hosts_are_attached_but_never_cached() {
    let e = env(settings(|_| {}), two_menus(), &[]);
    e.gemini.push(
        &format!("두부김치 | https://m.foodsite.co.kr/r/1\n계란말이 | {R}2"),
        &[
            "https://www.foodsite.co.kr/list",
            "https://vertexaisearch.cloud.google.com/grounding-api-redirect/abc",
        ],
    );
    let (out, ctx, _) = attach_with_deadline(&e, None).await;
    assert_eq!(
        out.menus[0].recipe_url.as_deref(),
        Some("https://m.foodsite.co.kr/r/1")
    );
    assert_eq!(out.menus[0].recipe_source, LINK_SOURCE_WEB);
    assert_eq!(out.menus[1].recipe_url, Some(format!("{R}2")));
    assert_eq!(links_of(&ctx)["attached"], 2);
    // 출처 덕분에만 받은 호스트의 주소는 그 요청에만 쓴다
    assert!(e.svc.link_cache.get("두부김치").is_none());
    assert!(e.svc.link_cache.get("계란말이").is_some());
    assert_eq!(e.svc.link_cache.len(), 1);
    // 같은 답이라도 출처에 그 호스트가 없으면 붙지 않는다(출처 제목은 보지 않는다)
    let e = env(settings(|_| {}), two_menus(), &[]);
    e.gemini
        .push("두부김치 | https://m.foodsite.co.kr/r/1", &[]);
    let (out, _, _) = attach_with_deadline(&e, None).await;
    assert!(needs_link(&out.menus[0]));
}
