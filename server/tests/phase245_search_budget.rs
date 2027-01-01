//! Phase 245 — fast 경로의 웹검색 횟수.
//!
//! Phase 263: 가격 정보를 없앴다. 가격 검색과 그 검색을 건너뛸지 정하던 예비분 규칙(`AI_PRICE_SEARCH_RESERVE`,
//! 실행 요약 `price_research_skipped`)이 없다. 이 파일은 이제 다음을 확인한다:
//! - fast 경로의 웹검색은 남은 횟수와 상관없이 **레시피 검색 한 번**뿐이다(요청마다 검색 1회 절약).
//! - 가격 단계·가격 구역·가격 사용량 역할이 어디에도 없다.
//! - 한도를 다 썼으면 검색 없이 진행하고 소진 안내를 붙인다(그대로).

mod ai_support;
mod common;

use std::sync::Arc;

use serde_json::Value;

use ai_support::*;
use fridge_server::ai::agent::*;
use fridge_server::ai::quota::{
    AiUsageContext, BUCKET_GEMINI_FREE, MemoryUsageStore, ReservationRegistry,
    SEARCH_EXHAUSTED_NOTICE, TASK_RECIPE_RESEARCH, UsageEntry,
};
use fridge_server::ai::schema::{
    AgentOutput, AvailableIngredient, MenuRecommendationRequest, MissingIngredient, RecommendedMenu,
};
use fridge_server::ai::trace::TraceOutcome;
use fridge_server::config::Settings;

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
    // 요청 수 한도는 이 테스트의 관심사가 아니다
    s.gemini_daily_request_limit = 1000;
    f(&mut s);
    Arc::new(s)
}

/// 오늘 이미 쓴 웹검색 `used` 회를 가진 저장소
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

fn output() -> AgentOutput {
    AgentOutput::with_menus(
        "서울",
        vec![RecommendedMenu {
            recipe_url: Some("https://www.10000recipe.com/recipe/1".into()),
            available_ingredients: vec![AvailableIngredient {
                matched_item_id: Some(102),
                ..AvailableIngredient::named("배추김치")
            }],
            missing_ingredients: vec![MissingIngredient::named("두부")],
            ..RecommendedMenu::new("김치찌개", "얼큰한 한 끼")
        }],
    )
}

fn items() -> Vec<InventoryItem> {
    vec![InventoryItem {
        id: 102,
        name: "배추김치".into(),
        category: "FRESH".into(),
        quantity: 1.0,
        unit: "포기".into(),
        expiry_date: None,
        memo: None,
        ..Default::default()
    }]
}

struct Run {
    out: AgentOutput,
    fakes: Fakes,
    ctx: AiUsageContext,
    store: Arc<MemoryUsageStore>,
    seeded: i64,
}

impl Run {
    /// Gemini 웹검색 호출 수(가짜가 받은 것)
    fn search_calls(&self) -> usize {
        self.fakes
            .gemini
            .calls()
            .iter()
            .filter(|c| c.search)
            .count()
    }

    /// 이번 실행이 기록한 검색 횟수
    fn recorded_searches(&self) -> i64 {
        self.ctx.records.iter().map(|r| r.search_calls).sum()
    }

    /// 저장소에 쌓인 검색 횟수 중 이번 실행 몫
    fn stored_searches(&self) -> i64 {
        let total: i64 = self.store.snapshot().iter().map(|e| e.search_calls).sum();
        total - self.seeded
    }

    fn research_roles(&self) -> Vec<String> {
        self.ctx
            .records
            .iter()
            .filter(|r| r.provider == BUCKET_GEMINI_FREE)
            .map(|r| r.task_role.clone())
            .collect()
    }

    fn trace(&self) -> Value {
        let text = self.ctx.trace.build(&TraceOutcome::default()).unwrap();
        serde_json::from_str(&text).unwrap()
    }

    fn stages(&self) -> Vec<String> {
        self.trace()["stages"]
            .as_array()
            .unwrap()
            .iter()
            .map(|s| s["stage"].as_str().unwrap().to_string())
            .collect()
    }

    fn synthesis_prompt(&self) -> String {
        self.fakes.openai.calls().last().unwrap().user.clone()
    }
}

async fn run(s: &Arc<Settings>, used: i64, fridge_only: bool) -> Run {
    let mut model_output = output();
    if fridge_only {
        // 냉장고 재료 전용은 부족한 재료가 있는 메뉴를 받지 않는다
        model_output.menus[0].missing_ingredients.clear();
    }
    let fakes = Fakes::new(model_output, Some((100, 10, 110)));
    let svc = fakes.services(s.clone());
    let store = store_with_searches(used);
    let mut ctx = AiUsageContext::new(
        s.clone(),
        store.clone(),
        Arc::new(ReservationRegistry::default()),
        None,
    );
    let request = MenuRecommendationRequest {
        fridge_only,
        ..Default::default()
    };
    let household = HouseholdInfo::default();
    let (out, _model) =
        generate_menu_recommendation(&svc, &household, &items(), &request, None, &mut ctx)
            .await
            .unwrap();
    Run {
        out,
        fakes,
        ctx,
        store,
        seeded: used,
    }
}

// ---------------------------------------------------------------------------
// tests
// ---------------------------------------------------------------------------

fn assert_no_price_step(r: &Run) {
    assert!(r.trace().get("price_research_skipped").is_none());
    assert!(!r.stages().contains(&"price_research".to_string()));
    assert!(
        !r.research_roles()
            .iter()
            .any(|role| role == "PRICE_RESEARCH")
    );
    let prompt = r.synthesis_prompt();
    assert!(!prompt.contains("웹검색 참고(가격)"), "{prompt}");
    for call in r.fakes.gemini.calls() {
        for gone in ["시세", "가격", "쿠팡"] {
            assert!(!call.prompt.contains(gone), "{gone}: {}", call.prompt);
        }
    }
    // 결과의 가격 칸은 비어 있다(쇼핑 검색 링크도 넣지 않는다)
    let text = r.out.to_json_string();
    assert!(!text.contains("search.shopping.naver.com"), "{text}");
    assert!(!text.contains("price_krw"), "{text}");
}

/// 남은 횟수가 넉넉하면 검색은 한 번뿐이다(예전: 레시피·가격 두 번).
/// Phase 268: 후보가 보이는 요청이라 그 한 번은 메뉴를 고른 **뒤** — 마지막 메뉴 제목으로 링크를 찾는 검색이다.
#[tokio::test]
async fn plenty_of_budget_still_searches_once() {
    let s = settings(|_| {});
    let r = run(&s, 0, false).await;
    assert_eq!(r.search_calls(), 1);
    let query = r.fakes.gemini.calls()[0].prompt.clone();
    assert!(
        query.starts_with("다음 요리의 레시피 페이지를 찾아 주세요: "),
        "{query}"
    );
    assert_eq!(r.recorded_searches(), 1);
    assert_eq!(r.stored_searches(), 1);
    assert_eq!(r.research_roles(), vec![TASK_RECIPE_RESEARCH]);
    assert_eq!(r.trace()["search_calls"], 1);
    assert!(!r.stages().contains(&"recipe_research".to_string()));
    assert_eq!(r.stages().last().map(String::as_str), Some("attach_links"));
    let prompt = r.synthesis_prompt();
    // 고르기 전에는 검색하지 않는다 — 프롬프트에 웹검색 글이 없다
    assert!(!prompt.contains(RESEARCH_BLOCK_START), "{prompt}");
    assert!(!prompt.contains("웹검색 참고("), "{prompt}");
    assert_no_price_step(&r);
    assert!(!r.out.menus.is_empty());
    // 검색 글 없이 모델이 적은 주소는 쓰지 않는다. 가짜 검색 답에 주소가 없으니 검색 페이지 링크다.
    for m in &r.out.menus {
        assert!(
            m.recipe_url
                .as_deref()
                .unwrap()
                .starts_with("https://www.10000recipe.com/recipe/list.html?q="),
            "{:?}",
            m.recipe_url
        );
    }
    let t = r.trace();
    assert_eq!(t["links"]["searched"], r.out.menus.len());
    assert_eq!(t["links"]["attached"], 0);
    assert_eq!(t["links"]["skipped_quota"], 0);
}

/// 예전 예비분 경계(남은 8·7회)에서도 똑같이 한 번 검색한다.
/// Phase 268: 남은 검색이 예비분(`AI_LINK_SEARCH_RESERVE`, 기본 4회) 이하면 고른 뒤 검색을 하지 않는다(안내 없음) — 남은
/// 검색은 후보 없이 메뉴를 찾아야 하는 요청에 남긴다.
#[tokio::test]
async fn old_reserve_boundaries_make_no_difference() {
    let s = settings(|_| {});
    for used in [11, 12, 15] {
        let r = run(&s, used, false).await;
        assert_eq!(r.search_calls(), 1, "used={used}");
        assert_eq!(r.recorded_searches(), 1, "used={used}");
        assert_eq!(r.stored_searches(), 1, "used={used}");
        assert_no_price_step(&r);
        assert!(!r.ctx.notices.iter().any(|n| n == SEARCH_EXHAUSTED_NOTICE));
    }
    for used in [16, 18, 19] {
        let r = run(&s, used, false).await;
        assert_eq!(r.search_calls(), 0, "used={used}");
        assert_eq!(r.recorded_searches(), 0, "used={used}");
        assert!(!r.ctx.notices.iter().any(|n| n == SEARCH_EXHAUSTED_NOTICE));
        let t = r.trace();
        assert_eq!(t["links"]["searched"], 0, "used={used}");
        assert_eq!(
            t["links"]["skipped_quota"],
            r.out.menus.len(),
            "used={used}"
        );
        assert!(
            r.out
                .fallback_notice
                .as_deref()
                .is_none_or(|n| !n.contains("웹검색"))
        );
    }
}

/// 냉장고 재료 전용도 같다: 검색 한 번.
#[tokio::test]
async fn fridge_only_searches_once_too() {
    let s = settings(|_| {});
    for used in [0, 12] {
        let r = run(&s, used, true).await;
        assert_eq!(r.search_calls(), 1, "used={used}");
        assert_eq!(r.recorded_searches(), 1);
        assert_eq!(r.research_roles(), vec![TASK_RECIPE_RESEARCH]);
        assert_no_price_step(&r);
    }
}

/// 한도를 이미 다 썼으면 검색 0회 + 소진 안내(그대로).
#[tokio::test]
async fn exhausted_budget_keeps_existing_behaviour() {
    let s = settings(|_| {});
    let r = run(&s, 20, false).await;
    assert_eq!(r.search_calls(), 0);
    assert_eq!(r.recorded_searches(), 0);
    assert!(r.ctx.notices.iter().any(|n| n == SEARCH_EXHAUSTED_NOTICE));
    // Phase 268: 고른 뒤에 생긴 안내도 결과에 실린다
    assert!(
        r.out
            .fallback_notice
            .as_deref()
            .unwrap_or("")
            .contains("무료 웹검색 한도")
    );
    assert_eq!(r.trace()["links"]["skipped_quota"], r.out.menus.len());
    assert_no_price_step(&r);
    assert!(!r.out.menus.is_empty());
}
