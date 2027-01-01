//! Phase 245 — fast 경로의 웹검색 예비분(`AI_PRICE_SEARCH_RESERVE`).
//!
//! 오늘 남은 Gemini 웹검색 횟수가 예비분보다 적으면 가격 검색을 건너뛰고 레시피 검색에만 쓴다.
//! - 남은 횟수가 넉넉하면 지금처럼 두 번 검색한다.
//! - 건너뛰어도 추천은 성공하고, 검색 사용량은 1회만 기록되며, 실행 요약에 사유 코드가 남는다.
//! - 예비분 0 은 규칙을 끈다. 냉장고 재료 전용·한도 소진은 그대로다.

mod ai_support;
mod common;

use std::sync::Arc;

use serde_json::Value;

use ai_support::*;
use fridge_server::ai::agent::*;
use fridge_server::ai::quota::{
    AiUsageContext, BUCKET_GEMINI_FREE, MemoryUsageStore, ReservationRegistry,
    SEARCH_EXHAUSTED_NOTICE, TASK_PRICE_RESEARCH, TASK_RECIPE_RESEARCH, UsageEntry,
};
use fridge_server::ai::schema::{
    AgentOutput, AvailableIngredient, MenuRecommendationRequest, MissingIngredient, RecommendedMenu,
};
use fridge_server::ai::trace::{PRICE_SKIP_SEARCH_RESERVE, TraceOutcome};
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
    s.daiso_mcp_enabled = false;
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
    let household = HouseholdInfo {
        region_name: Some("서울 마포구".into()),
        preferred_marts: None,
        ..Default::default()
    };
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

#[test]
fn reserve_defaults_to_eight() {
    assert_eq!(Settings::default().ai_price_search_reserve, 8);
}

/// 남은 횟수가 예비분 이상이면 지금처럼 레시피·가격 두 번 검색한다.
#[tokio::test]
async fn budget_above_reserve_runs_both_searches() {
    let s = settings(|_| {});
    let r = run(&s, 0, false).await;
    assert_eq!(r.search_calls(), 2);
    assert_eq!(r.recorded_searches(), 2);
    assert_eq!(r.stored_searches(), 2);
    assert_eq!(
        r.research_roles(),
        vec![TASK_RECIPE_RESEARCH, TASK_PRICE_RESEARCH]
    );
    assert!(r.stages().contains(&"price_research".to_string()));
    assert!(r.trace().get("price_research_skipped").is_none());
    assert!(r.synthesis_prompt().contains("웹검색 참고(가격)"));
    assert_eq!(r.out.menus.len(), 1);
}

/// 경계: 레시피 검색 뒤 남은 횟수가 예비분과 같으면(8) 아직 건너뛰지 않는다.
#[tokio::test]
async fn budget_equal_to_reserve_still_runs_both() {
    let s = settings(|_| {});
    // 11회 사용 + 이번 레시피 1회 = 12 → 남은 8
    let r = run(&s, 11, false).await;
    assert_eq!(r.search_calls(), 2);
    assert_eq!(r.recorded_searches(), 2);
    assert!(r.trace().get("price_research_skipped").is_none());
}

/// 남은 횟수가 예비분보다 적으면 레시피 검색만 하고, 추천은 성공하며, 검색은 1회만 기록된다.
#[tokio::test]
async fn budget_below_reserve_skips_price_search() {
    let s = settings(|_| {});
    // 12회 사용 + 이번 레시피 1회 = 13 → 남은 7 < 8
    let r = run(&s, 12, false).await;
    assert_eq!(r.search_calls(), 1, "레시피 검색만");
    let calls = r.fakes.gemini.calls();
    assert!(calls[0].prompt.contains("레시피 URL"));
    assert_eq!(r.recorded_searches(), 1);
    assert_eq!(r.stored_searches(), 1);
    assert_eq!(r.research_roles(), vec![TASK_RECIPE_RESEARCH]);

    // 요약: 사유 코드만, 가격 단계 없음, 검색 수 1
    let t = r.trace();
    assert_eq!(t["price_research_skipped"], PRICE_SKIP_SEARCH_RESERVE);
    assert_eq!(t["price_research_skipped"], "search_reserve");
    assert_eq!(t["search_calls"], 1);
    let stages = r.stages();
    assert!(stages.contains(&"recipe_research".to_string()));
    assert!(!stages.contains(&"price_research".to_string()));

    // 합성 프롬프트: 레시피 검색 글은 있고 가격 검색 글은 없다
    let prompt = r.synthesis_prompt();
    // Phase 256: 레시피 구역의 머리말은 실제 요리 후보가 있으면 후보용 글이다(둘 중 하나가 꼭 있다)
    assert!(
        prompt.contains(RESEARCH_BLOCK_HEADER) ^ prompt.contains(RESEARCH_BLOCK_HEADER_CANDIDATES),
        "{prompt}"
    );
    assert_eq!(prompt.matches(RESEARCH_BLOCK_START).count(), 1);
    assert!(!prompt.contains("웹검색 참고(가격)"));

    // 결과: 모델이 준 레시피 링크는 그대로, 빈 가격 칸은 검색 링크로 채움(가격 검색 실패 때와 같음)
    assert_eq!(r.out.menus.len(), 1);
    let m = &r.out.menus[0];
    assert_eq!(
        m.recipe_url.as_deref(),
        Some("https://www.10000recipe.com/recipe/1")
    );
    assert!(
        m.missing_ingredients
            .iter()
            .all(|x| !x.online_shopping_options.is_empty())
    );
    // 한도 소진 안내는 붙지 않는다
    assert!(!r.ctx.notices.iter().any(|n| n == SEARCH_EXHAUSTED_NOTICE));
}

/// 예비분 0 = 규칙 끔: 남은 횟수가 적어도 두 번 검색한다.
#[tokio::test]
async fn reserve_zero_disables_the_rule() {
    let s = settings(|s| s.ai_price_search_reserve = 0);
    let r = run(&s, 12, false).await;
    assert_eq!(r.search_calls(), 2);
    assert_eq!(r.recorded_searches(), 2);
    assert!(r.trace().get("price_research_skipped").is_none());

    // 마지막 2회도 그대로 쓴다
    let r = run(&s, 18, false).await;
    assert_eq!(r.search_calls(), 2);
    assert_eq!(r.stored_searches(), 2);
}

/// 냉장고 재료 전용은 원래 가격 검색이 없다: 남은 횟수와 상관없이 그대로다.
#[tokio::test]
async fn fridge_only_is_unchanged() {
    let s = settings(|_| {});
    for used in [0, 12] {
        let r = run(&s, used, true).await;
        assert_eq!(r.search_calls(), 1, "used={used}");
        assert_eq!(r.recorded_searches(), 1);
        assert_eq!(r.research_roles(), vec![TASK_RECIPE_RESEARCH]);
        assert!(r.trace().get("price_research_skipped").is_none());
        assert!(!r.stages().contains(&"price_research".to_string()));
    }
}

/// 한도를 이미 다 썼으면 원래 길 그대로(검색 0회 + 소진 안내), 예비분 표시는 남기지 않는다.
#[tokio::test]
async fn exhausted_budget_keeps_existing_behaviour() {
    let s = settings(|_| {});
    let r = run(&s, 20, false).await;
    assert_eq!(r.search_calls(), 0);
    assert_eq!(r.recorded_searches(), 0);
    assert!(r.ctx.notices.iter().any(|n| n == SEARCH_EXHAUSTED_NOTICE));
    assert!(r.trace().get("price_research_skipped").is_none());
    assert!(r.stages().contains(&"price_research".to_string()));
    assert_eq!(r.out.menus.len(), 1);
}

/// 마지막 1회: 레시피 검색이 쓰고, 가격 검색은 소진으로 원래 길을 탄다(남은 0 → 예비분 규칙 아님).
#[tokio::test]
async fn last_search_goes_to_recipe() {
    let s = settings(|_| {});
    let r = run(&s, 19, false).await;
    assert_eq!(r.search_calls(), 1);
    assert_eq!(r.research_roles(), vec![TASK_RECIPE_RESEARCH]);
    assert!(r.trace().get("price_research_skipped").is_none());
}
