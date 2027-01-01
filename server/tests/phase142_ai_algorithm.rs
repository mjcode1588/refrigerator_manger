//! Phase 142: AI 추천 알고리즘 1 — 긴급도 점수 재고 정렬(기한 지난 품목 분리), 임박 재료 사용 서버
//! 재계산·메뉴 재정렬, 재료 이름 정규화·동의어·부족 재료 재매칭.

mod ai_support;
mod common;

use std::sync::Arc;

use chrono::Duration;
use rust_decimal::Decimal;
use serde_json::{Value, json};

use ai_support::*;
use common::TestApp;
use fridge_server::ai::agent::*;
use fridge_server::ai::schema::{
    AgentOutput, AvailableIngredient, MenuRecommendationRequest, MissingIngredient, PriceOption,
    RecommendedMenu,
};
use fridge_server::config::Settings;
use fridge_server::params;
use fridge_server::time::{today_kst, utc_now};

fn row(id: i64, name: &str, category: &str, days: Option<i64>) -> InventoryRow {
    InventoryRow {
        id,
        name: name.into(),
        category: category.into(),
        quantity: 1.0,
        unit: "개".into(),
        days_until_expiry: days,
        ..Default::default()
    }
}

fn item(id: i64, name: &str, days: Option<i64>) -> InventoryItem {
    InventoryItem {
        id,
        name: name.into(),
        category: "FRESH".into(),
        quantity: 1.0,
        unit: "개".into(),
        expiry_date: days.map(|d| today_kst() + Duration::days(d)),
        storage_type: Some("FRIDGE".into()),
        ..Default::default()
    }
}

fn avail(name: &str, id: Option<i64>) -> AvailableIngredient {
    AvailableIngredient {
        matched_item_id: id,
        ..AvailableIngredient::named(name)
    }
}

fn online(product: &str, krw: i64) -> PriceOption {
    PriceOption {
        channel: "ONLINE_SHOPPING".into(),
        store_name: "쿠팡".into(),
        product_name: product.into(),
        price_krw: Some(krw),
        price_display: format!("{krw}원"),
        distance_or_delivery: None,
        url: None,
        note: None,
    }
}

fn missing(name: &str, online_krw: Option<i64>) -> MissingIngredient {
    MissingIngredient {
        online_shopping_options: online_krw
            .map(|k| vec![online(name, k)])
            .unwrap_or_default(),
        ..MissingIngredient::named(name)
    }
}

async fn verify(
    out: &AgentOutput,
    inv: &[InventoryRow],
    fridge_only: bool,
    prioritize_expiring: bool,
) -> AgentOutput {
    let settings = Settings::for_tests();
    let yt = FakeYoutube::default();
    verify_and_match_output(
        &settings,
        out,
        inv,
        "서울",
        VerifyOptions {
            exclude_ingredients: &[],
            selected_item_ids: &[],
            fridge_only,
            prioritize_expiring,
            verify_youtube: false,
            youtube: &yt,
        },
    )
    .await
}

fn titles(out: &AgentOutput) -> Vec<&str> {
    out.menus.iter().map(|m| m.title.as_str()).collect()
}

// ===========================================================================
// 1. 긴급도 점수
// ===========================================================================

#[test]
fn urgency_score_table() {
    let cases: [(Option<i64>, bool, Option<&str>, i32); 14] = [
        (Some(-2), false, None, 100),
        (Some(0), false, None, 100),
        (Some(1), false, Some("FRIDGE"), 90),
        (Some(3), false, None, 70),
        (Some(4), false, None, 50),
        (Some(7), false, None, 35),
        (Some(8), false, None, 20),
        (Some(14), false, None, 14),
        (Some(15), false, None, 10),
        (Some(400), false, None, 1),
        (None, false, None, 0),
        (None, true, None, 15),
        (Some(2), true, None, 95),
        (Some(2), false, Some("FREEZER"), 50),
    ];
    for (days, opened, storage, expected) in cases {
        assert_eq!(
            urgency_score(days, opened, storage),
            expected,
            "{days:?} opened={opened} {storage:?}"
        );
    }
    assert_eq!(EXPIRING_SOON_DAYS, 3);
}

#[test]
fn snapshot_sorts_by_urgency_with_opened_bonus_and_freezer_penalty() {
    let items = vec![
        // D-5 (45), 개봉 → 60
        InventoryItem {
            opened_at: Some(today_kst() - Duration::days(1)),
            ..item(1, "우유", Some(5))
        },
        // D-2 (80), 냉동 → 50
        InventoryItem {
            storage_type: Some("FREEZER".into()),
            ..item(2, "냉동 새우", Some(2))
        },
        // D-3 (70)
        item(3, "두부", Some(3)),
        // D-5 (45), 미개봉
        item(4, "애호박", Some(5)),
        // 기한 없음 (0)
        item(5, "소금", None),
        // 기한 지남 (100) — 스냅숏에는 있고 prepare 단계에서 빠진다
        item(6, "요거트", Some(-1)),
        // 같은 점수(70)·같은 일수 → id 순
        item(7, "버섯", Some(3)),
    ];
    let snap = build_inventory_snapshot(&items);
    assert_eq!(
        snap.iter().map(|r| r.id).collect::<Vec<_>>(),
        vec![6, 3, 7, 1, 2, 4, 5]
    );
    assert!(snap.iter().find(|r| r.id == 1).unwrap().opened);

    // 프롬프트 행: urgent·opened 는 참일 때만
    let (_, other) = split_inventory_for_prompt(&snap, &[], 0);
    let by_id = |id: i64| other.iter().find(|r| r["id"] == id).unwrap().clone();
    assert_eq!(by_id(3)["urgent"], true);
    assert!(by_id(3).get("opened").is_none());
    assert_eq!(by_id(1)["opened"], true);
    assert!(by_id(1).get("urgent").is_none());
    assert!(by_id(5).get("urgent").is_none() && by_id(5).get("opened").is_none());
}

#[test]
fn expired_items_are_excluded_unless_selected_and_noticed() {
    let items: Vec<InventoryItem> = vec![
        item(1, "우유", Some(-3)),
        item(2, "요거트", Some(-1)),
        item(3, "두부", Some(1)),
        item(4, "식빵", Some(-2)),
        item(5, "햄", Some(-5)),
        item(6, "계란", Some(0)),
    ];
    let req = MenuRecommendationRequest {
        selected_item_ids: vec![2],
        ..Default::default()
    };
    let prepared = prepare_inventory(&items, &req);
    // 고른 요거트(D+1 지남)는 남기고, 나머지 지난 품목 3개는 뺀다. 오늘까지(D-0)는 남긴다.
    let mut kept: Vec<i64> = prepared.rows.iter().map(|r| r.id).collect();
    kept.sort();
    assert_eq!(kept, vec![2, 3, 6]);
    let mut expired: Vec<i64> = prepared.expired.iter().map(|r| r.id).collect();
    expired.sort();
    assert_eq!(expired, vec![1, 4, 5]);

    assert_eq!(expired_items_notice(&[]), None);
    let one = expired_items_notice(&[row(1, "우유", "DAIRY", Some(-1))]).unwrap();
    assert_eq!(
        one,
        "유통기한이 지난 재료 1개는 추천에서 뺐어요(확인 필요): 우유"
    );
    let many: Vec<InventoryRow> = ["a", "b", "c", "d", "e"]
        .iter()
        .enumerate()
        .map(|(i, n)| row(i as i64, n, "ETC", Some(-1)))
        .collect();
    assert_eq!(
        expired_items_notice(&many).unwrap(),
        "유통기한이 지난 재료 5개는 추천에서 뺐어요(확인 필요): a, b, c, 외 2개"
    );
}

#[test]
fn prioritize_expiring_false_balances_categories_round_robin() {
    let rows = vec![
        row(1, "돼지고기", "MEAT_FISH", Some(1)),
        row(2, "소고기", "MEAT_FISH", Some(2)),
        row(3, "닭고기", "MEAT_FISH", Some(3)),
        row(4, "우유", "DAIRY", Some(4)),
        row(5, "양파", "FRESH", Some(5)),
        row(6, "치즈", "DAIRY", Some(6)),
    ];
    let balanced = balance_by_category(rows);
    assert_eq!(
        balanced.iter().map(|r| r.id).collect::<Vec<_>>(),
        vec![1, 4, 5, 2, 6, 3]
    );

    let items = vec![
        InventoryItem {
            category: "MEAT_FISH".into(),
            ..item(1, "돼지고기", Some(1))
        },
        InventoryItem {
            category: "MEAT_FISH".into(),
            ..item(2, "소고기", Some(2))
        },
        InventoryItem {
            category: "DAIRY".into(),
            ..item(3, "우유", Some(9))
        },
    ];
    let on = prepare_inventory(&items, &MenuRecommendationRequest::default());
    assert_eq!(
        on.rows.iter().map(|r| r.id).collect::<Vec<_>>(),
        vec![1, 2, 3]
    );
    let off = prepare_inventory(
        &items,
        &MenuRecommendationRequest {
            prioritize_expiring: false,
            ..Default::default()
        },
    );
    assert_eq!(
        off.rows.iter().map(|r| r.id).collect::<Vec<_>>(),
        vec![1, 3, 2]
    );
}

// ===========================================================================
// 2. 임박 재료 재계산·메뉴 재정렬
// ===========================================================================

fn inventory_for_sort() -> Vec<InventoryRow> {
    vec![
        row(1, "돼지고기 앞다리살", "MEAT_FISH", Some(0)),
        row(2, "두부", "FRESH", Some(2)),
        row(3, "애호박", "FRESH", Some(3)),
        row(4, "양파", "FRESH", Some(10)),
        row(5, "계란", "DAIRY", None),
    ]
}

#[tokio::test]
async fn used_expiring_items_are_recomputed_and_menus_sorted_by_coverage() {
    let raw = AgentOutput::with_menus(
        "서울",
        vec![
            RecommendedMenu {
                available_ingredients: vec![avail("계란", Some(5)), avail("양파", Some(4))],
                used_expiring_items: vec!["돼지고기".into(), "없는 재료".into()],
                ..RecommendedMenu::new("계란말이", "요약")
            },
            RecommendedMenu {
                available_ingredients: vec![avail("애호박", Some(3))],
                ..RecommendedMenu::new("애호박전", "요약")
            },
            RecommendedMenu {
                available_ingredients: vec![
                    avail("돼지고기", Some(1)),
                    avail("두부", None),
                    avail("두부", Some(2)),
                ],
                used_expiring_items: vec![],
                ..RecommendedMenu::new("두부 제육", "요약")
            },
        ],
    );
    let inv = inventory_for_sort();
    let v = verify(&raw, &inv, false, true).await;
    // 점수: 두부 제육 = 100(D-0) + 80(D-2) = 180, 애호박전 = 70, 계란말이 = 0
    assert_eq!(titles(&v), vec!["두부 제육", "애호박전", "계란말이"]);
    let cases: [(&str, Vec<&str>, i64); 3] = [
        ("두부 제육", vec!["돼지고기 앞다리살", "두부"], 2),
        ("애호박전", vec!["애호박"], 1),
        ("계란말이", vec![], 0),
    ];
    for (title, used, count) in cases {
        let m = v.menus.iter().find(|m| m.title == title).unwrap();
        assert_eq!(m.used_expiring_items, used, "{title}");
        assert_eq!(m.expiring_used_count, Some(count), "{title}");
    }

    // prioritize_expiring=false 면 LLM 순서를 지킨다(값은 그대로 다시 계산)
    let v = verify(&raw, &inv, false, false).await;
    assert_eq!(titles(&v), vec!["계란말이", "애호박전", "두부 제육"]);
    assert_eq!(v.menus[0].used_expiring_items, Vec::<String>::new());
}

#[tokio::test]
async fn selected_item_sort_stays_primary_over_coverage() {
    let inv = inventory_for_sort();
    let raw = AgentOutput::with_menus(
        "서울",
        vec![
            RecommendedMenu {
                available_ingredients: vec![avail("돼지고기", Some(1))],
                ..RecommendedMenu::new("제육", "요약")
            },
            RecommendedMenu {
                available_ingredients: vec![avail("양파", Some(4))],
                ..RecommendedMenu::new("양파볶음", "요약")
            },
        ],
    );
    let settings = Settings::for_tests();
    let yt = FakeYoutube::default();
    let v = verify_and_match_output(
        &settings,
        &raw,
        &inv,
        "서울",
        VerifyOptions {
            exclude_ingredients: &[],
            selected_item_ids: &[4],
            fridge_only: false,
            prioritize_expiring: true,
            verify_youtube: false,
            youtube: &yt,
        },
    )
    .await;
    assert_eq!(titles(&v), vec!["양파볶음", "제육"]);
}

#[test]
fn expiring_used_count_is_optional_in_stored_json() {
    let mut menu = RecommendedMenu::new("메뉴", "요약");
    let out = AgentOutput::with_menus("서울", vec![menu.clone()]);
    let v: Value = serde_json::from_str(&out.to_json_string()).unwrap();
    assert!(v["menus"][0].get("expiring_used_count").is_none());
    menu.expiring_used_count = Some(2);
    let out = AgentOutput::with_menus("서울", vec![menu]);
    let s = out.to_json_string();
    let v: Value = serde_json::from_str(&s).unwrap();
    assert_eq!(v["menus"][0]["expiring_used_count"], 2);
    assert_eq!(
        AgentOutput::from_json_str(&s).unwrap().menus[0].expiring_used_count,
        Some(2)
    );
    assert!(validate_for_storage(&out, None).is_ok());
    // LLM 응답 스키마(OpenAI strict·Gemini)에는 넣지 않는다(서버 계산 필드)
    for schema in [
        include_str!("../src/ai/schemas/openai_response_format.json"),
        include_str!("../src/ai/schemas/gemini_response_schema.expected.json"),
    ] {
        assert!(!schema.contains("expiring_used_count"));
    }
}

// ===========================================================================
// 3. 재료 매칭·부족 재료 재매칭
// ===========================================================================

#[tokio::test]
async fn missing_ingredient_in_fridge_moves_to_owned_and_costs_recompute() {
    let inv = vec![
        row(1, "대파 1단", "FRESH", Some(6)),
        row(2, "양파", "FRESH", Some(9)),
        row(3, "유정란 계란 15구", "DAIRY", Some(2)),
    ];
    let raw = AgentOutput::with_menus(
        "서울",
        vec![
            RecommendedMenu {
                available_ingredients: vec![avail("양파", Some(2))],
                missing_ingredients: vec![
                    missing("파", Some(2000)),
                    missing("달걀", Some(4000)),
                    missing("양파", Some(1500)),
                    missing("두부", Some(1200)),
                ],
                estimated_missing_cost_online_krw: Some(8700),
                estimated_missing_cost_nearby_krw: Some(9900),
                ..RecommendedMenu::new("옮김", "요약")
            },
            RecommendedMenu {
                missing_ingredients: vec![missing("두부", Some(1200))],
                estimated_missing_cost_online_krw: Some(1500),
                ..RecommendedMenu::new("그대로", "요약")
            },
        ],
    );
    let v = verify(&raw, &inv, false, false).await;
    let moved = &v.menus[0];
    let owned: Vec<(&str, Option<i64>)> = moved
        .available_ingredients
        .iter()
        .map(|a| (a.name.as_str(), a.matched_item_id))
        .collect();
    // 파 → 대파(동의어), 달걀 → 유정란 계란(동의어·낱말), 양파 → 이미 보유(중복 추가 안 함)
    assert_eq!(
        owned,
        vec![("양파", Some(2)), ("파", Some(1)), ("달걀", Some(3))]
    );
    assert_eq!(
        moved
            .missing_ingredients
            .iter()
            .map(|m| m.name.as_str())
            .collect::<Vec<_>>(),
        vec!["두부"]
    );
    // Phase 146: 옮긴 재료가 있으면 LLM 합계에서 옮긴 재료(파·달걀·양파)의 최저가를 뺀다
    // (8700 − 7500 = 1200). 옮긴 재료에 가까운 마트 가격이 없으면 LLM 합계 그대로.
    assert_eq!(moved.estimated_missing_cost_online_krw, Some(1200));
    assert_eq!(moved.estimated_missing_cost_nearby_krw, Some(9900));
    assert_eq!(moved.used_expiring_items, vec!["유정란 계란 15구"]);
    // 옮긴 재료가 없으면 LLM 합계 유지(기존 규칙)
    assert_eq!(v.menus[1].estimated_missing_cost_online_krw, Some(1500));
    assert_eq!(v.menus[1].missing_ingredients.len(), 1);
}

#[tokio::test]
async fn llm_matched_id_is_checked_against_names() {
    let inv = vec![
        row(1, "고추장", "SAUCE", None),
        row(2, "청양고추", "FRESH", Some(5)),
        row(3, "양파", "FRESH", Some(5)),
        row(4, "대파", "FRESH", Some(5)),
    ];
    let raw = AgentOutput::with_menus(
        "서울",
        vec![RecommendedMenu {
            available_ingredients: vec![
                // 잘못된 id(고추장) → 이름으로 다시 맞춰 청양고추
                avail("고추", Some(1)),
                // 잘못된 id(양파) → 대파
                avail("파", Some(3)),
                // 맞는 id 는 그대로
                avail("양파", Some(3)),
                // 없는 id·맞는 이름도 없음 → 미매칭
                avail("버터", Some(999)),
            ],
            ..RecommendedMenu::new("볶음", "요약")
        }],
    );
    let v = verify(&raw, &inv, false, true).await;
    let ids: Vec<Option<i64>> = v.menus[0]
        .available_ingredients
        .iter()
        .map(|a| a.matched_item_id)
        .collect();
    // Phase 228: 맞는 품목이 없는 `버터`는 보유로 두지 않고 부족 재료로 옮긴다
    assert_eq!(ids, vec![Some(2), Some(4), Some(3)]);
    let missing: Vec<&str> = v.menus[0]
        .missing_ingredients
        .iter()
        .map(|m| m.name.as_str())
        .collect();
    assert_eq!(missing, vec!["버터"]);
}

#[tokio::test]
async fn fridge_only_rejects_gochu_matched_to_gochujang() {
    let inv = vec![
        row(1, "고추장", "SAUCE", None),
        row(2, "계란", "DAIRY", Some(1)),
    ];
    let raw = AgentOutput::with_menus(
        "서울",
        vec![
            RecommendedMenu {
                available_ingredients: vec![avail("계란", Some(2)), avail("고추", None)],
                ..RecommendedMenu::new("고추 계란볶음", "요약")
            },
            RecommendedMenu {
                available_ingredients: vec![avail("계란", Some(2))],
                missing_ingredients: vec![missing("파", None)],
                ..RecommendedMenu::new("파 계란국", "요약")
            },
            RecommendedMenu {
                available_ingredients: vec![avail("달걀", None)],
                pantry_seasonings: vec!["고추장".into(), "굴소스".into(), "통깨".into()],
                ..RecommendedMenu::new("달걀 고추장 비빔", "요약")
            },
        ],
    );
    let v = verify(&raw, &inv, true, true).await;
    // 고추 ↔ 고추장 은 다른 재료, 파는 냉장고에 없음 → 두 메뉴는 빠진다
    assert_eq!(titles(&v), vec!["달걀 고추장 비빔"]);
    let m = &v.menus[0];
    assert_eq!(m.available_ingredients[0].matched_item_id, Some(2));
    assert_eq!(m.pantry_seasonings, vec!["고추장", "굴소스", "깨(통깨)"]);
    assert_eq!(m.expiring_used_count, Some(1));
}

// ===========================================================================
// 4. API 통합 (가짜 LLM, fast 파이프라인 / stub)
// ===========================================================================

fn live_openai(s: &mut Settings) {
    s.rate_limit_enabled = false;
    s.ai_menu_daily_limit_per_household = 5;
    s.ai_menu_mode = "live".into();
    s.ai_menu_pipeline = "fast".into();
    s.openai_api_key = "sk-test".into();
    s.gemini_api_key = String::new();
    s.daiso_mcp_enabled = false;
    s.youtube_api_key = String::new();
}

async fn freezer_location(app: &TestApp, hh: i64) -> i64 {
    let mut tx = app.state.db.begin().await.unwrap();
    let id = tx
        .scalar_i64(
            "SELECT id FROM storage_locations WHERE household_id = $1 AND storage_type = 'FREEZER'",
            params![hh],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    id
}

async fn add_lot(app: &TestApp, hh: i64, uid: i64, item_id: i64, opened_days_ago: Option<i64>) {
    let now = utc_now();
    exec(
        app,
        "INSERT INTO item_lots (item_id, household_id, quantity, initial_quantity, expiry_date, opened_at, memo, \
         status, created_by, created_at, updated_at) VALUES ($1, $2, $3, $4, $5, $6, $7, 'ACTIVE', $8, $9, $10)",
        params![
            item_id,
            hh,
            Decimal::from(1),
            Decimal::from(1),
            None::<chrono::NaiveDate>,
            opened_days_ago.map(|d| today_kst() - Duration::days(d)),
            None::<String>,
            uid,
            now,
            now
        ],
    )
    .await;
}

#[tokio::test]
async fn live_pipeline_excludes_expired_recomputes_reorders_and_remaps_missing() {
    let mut app = TestApp::with_settings(live_openai).await;
    let (uid, token) = app.seed_user("민지", None).await;
    let hh = app.seed_household(uid, "142집").await;
    let milk = add_item(&app, hh, uid, "상한우유", -2, "DAIRY").await;
    let pork = add_item(&app, hh, uid, "돼지고기 앞다리살", 1, "MEAT_FISH").await;
    let zucchini = add_item(&app, hh, uid, "애호박", 10, "FRESH").await;
    let scallion = add_item(&app, hh, uid, "대파", 30, "FRESH").await;
    let shrimp = add_item(&app, hh, uid, "새우살", 2, "MEAT_FISH").await;
    let kimchi = add_item(&app, hh, uid, "배추김치", 40, "FRESH").await;
    // 새우살은 냉동실, 배추김치는 개봉한 묶음
    let freezer = freezer_location(&app, hh).await;
    exec(
        &app,
        "UPDATE items SET location_id = $1 WHERE id = $2",
        params![freezer, shrimp],
    )
    .await;
    add_lot(&app, hh, uid, kimchi, Some(3)).await;
    add_lot(&app, hh, uid, pork, None).await;

    let output = AgentOutput::with_menus(
        "대한민국",
        vec![
            RecommendedMenu {
                recipe_url: Some("https://www.10000recipe.com/recipe/1".into()),
                available_ingredients: vec![avail("애호박", Some(zucchini))],
                // LLM 이 엉뚱한(기한 지난) 재료를 썼다고 적음 → 서버가 다시 계산
                used_expiring_items: vec!["상한우유".into()],
                ..RecommendedMenu::new("애호박전", "요약")
            },
            RecommendedMenu {
                recipe_url: Some("https://www.10000recipe.com/recipe/2".into()),
                available_ingredients: vec![avail("돼지고기", Some(pork))],
                missing_ingredients: vec![missing("대파", Some(2000)), missing("양파", Some(1500))],
                estimated_missing_cost_online_krw: Some(9999),
                ..RecommendedMenu::new("제육볶음", "요약")
            },
        ],
    );
    let fakes = Arc::new(Fakes::new(output, Some((100, 50, 150))));
    let f2 = fakes.clone();
    reconfigure(&mut app, |_| {}, move |s| f2.services(s));

    let r = app
        .post(
            &menu_url(hh),
            Some(&token),
            json!({"servings": 2, "provider_preference": "openai_bulk"}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    let body = r.json();

    // 프롬프트: 기한 지난 재료는 없고, 긴급도순·urgent/opened 표시
    let calls = fakes.openai.calls();
    let prompt = &calls.last().unwrap().user;
    assert!(!prompt.contains("상한우유"), "{prompt}");
    // Phase 256: 표시 뜻은 재료 줄 설명에만 있다(규칙 줄은 "urgent·opened 표시는 참고용")
    assert!(prompt.contains("urgent=유통기한 3일 이내"), "{prompt}");
    assert!(prompt.contains("\"urgent\": true"), "{prompt}");
    assert!(
        prompt.contains("- urgent·opened 표시는 참고용입니다."),
        "{prompt}"
    );
    let pork_pos = prompt.find("돼지고기 앞다리살").unwrap();
    let shrimp_pos = prompt.find("새우살").unwrap();
    let kimchi_pos = prompt.find("배추김치").unwrap();
    // 돼지고기(D-1, 90) > 새우살(D-2 냉동, 80-30=50) > 배추김치(D-40 개봉, 8+15=23) > 애호박(D-10, 18)
    let zucchini_pos = prompt.find("애호박").unwrap();
    assert!(pork_pos < shrimp_pos && shrimp_pos < kimchi_pos && kimchi_pos < zucchini_pos);
    let pork_row = format!("{{\"id\": {pork}, \"name\": \"돼지고기 앞다리살\"");
    assert!(prompt.contains(&pork_row), "{prompt}");
    assert!(prompt.contains("\"opened\": true"), "{prompt}");
    assert!(!prompt.contains(&format!("\"id\": {milk},")), "{prompt}");

    // 안내
    let notice = body["fallback_notice"].as_str().unwrap();
    assert!(
        notice.contains("유통기한이 지난 재료 1개는 추천에서 뺐어요(확인 필요): 상한우유"),
        "{notice}"
    );

    // 재정렬: 임박 재료(돼지고기 D-1)를 쓴 제육볶음이 앞
    let menus = body["menus"].as_array().unwrap();
    assert_eq!(menus[0]["title"], "제육볶음");
    assert_eq!(
        menus[0]["used_expiring_items"],
        json!(["돼지고기 앞다리살"])
    );
    assert_eq!(menus[0]["expiring_used_count"], 1);
    assert_eq!(menus[1]["title"], "애호박전");
    assert_eq!(menus[1]["used_expiring_items"], json!([]));
    assert_eq!(menus[1]["expiring_used_count"], 0);

    // 부족 재료였던 대파는 냉장고에 있어 보유로 옮기고 합계를 다시 계산
    let owned: Vec<i64> = menus[0]["available_ingredients"]
        .as_array()
        .unwrap()
        .iter()
        .filter_map(|a| a["matched_item_id"].as_i64())
        .collect();
    assert_eq!(owned, vec![pork, scallion]);
    let missing_names: Vec<&str> = menus[0]["missing_ingredients"]
        .as_array()
        .unwrap()
        .iter()
        .map(|m| m["name"].as_str().unwrap())
        .collect();
    assert_eq!(missing_names, vec!["양파"]);
    // Phase 152: 남은 양파에 가격이 있으면 남은 재료 최저가 합 (예전: LLM 합계 9999 − 대파 2000)
    assert_eq!(menus[0]["estimated_missing_cost_online_krw"], 1500);

    // 저장된 상세도 같다
    let id = body["id"].as_i64().unwrap();
    let detail = app
        .get(&format!("{}/{id}", menu_url(hh)), Some(&token))
        .await;
    assert_eq!(detail.json()["menus"], body["menus"]);
}

#[tokio::test]
async fn stub_mode_notices_expired_and_counts_expiring() {
    let app = TestApp::with_settings(|s| {
        s.ai_menu_mode = "stub".into();
        s.rate_limit_enabled = false;
    })
    .await;
    let (uid, token) = app.seed_user("스텁", None).await;
    let hh = app.seed_household(uid, "스텁집").await;
    add_item(&app, hh, uid, "지난두부", -1, "FRESH").await;
    let pork = add_item(&app, hh, uid, "돼지고기", 3, "MEAT_FISH").await;
    let onion = add_item(&app, hh, uid, "양파", 4, "FRESH").await;
    let egg = add_item(&app, hh, uid, "계란", 5, "DAIRY").await;

    let r = app.post(&menu_url(hh), Some(&token), json!({})).await;
    assert_eq!(r.status, 201, "{}", r.text());
    let body = r.json();
    assert_eq!(
        body["fallback_notice"],
        "유통기한이 지난 재료 1개는 추천에서 뺐어요(확인 필요): 지난두부"
    );
    let menu = &body["menus"][0];
    let matched: Vec<i64> = menu["available_ingredients"]
        .as_array()
        .unwrap()
        .iter()
        .filter_map(|a| a["matched_item_id"].as_i64())
        .collect();
    assert_eq!(matched, vec![pork, onion, egg]);
    // Phase 142: 임박 기준 D-3 (이전 stub 은 D-5 라 양파·계란도 들어갔다)
    assert_eq!(menu["used_expiring_items"], json!(["돼지고기"]));
    assert_eq!(menu["expiring_used_count"], 1);
}
