//! AI 메뉴 에이전트 헬퍼 / fast 파이프라인 / 티어드 라우팅 테스트 (네트워크 없음).
//!
//! 포팅 대상: `tests/ai/test_menu_agent_unit.py`, `tests/ai/test_phase23_menu_agent_unit.py`,
//! `tests/ai/test_phase23_pipeline.py` (fast 부분), `tests/ai/test_phase24_routing_pipeline.py`
//! (fast 부분), `tests/test_menu_recommendations.py` 의 순수 단위 테스트.

mod ai_support;
mod common;

use std::collections::BTreeSet;
use std::sync::{Arc, Mutex};

use async_trait::async_trait;
use chrono::Duration;
use serde_json::json;

use ai_support::*;
use fridge_server::ai::agent::*;
use fridge_server::ai::llm::LlmError;
use fridge_server::ai::quota::{
    AiUsageContext, BUCKET_GEMINI_FREE, BUCKET_OPENAI_BULK, BUCKET_OPENAI_PREMIUM,
    MemoryUsageStore, ReservationRegistry, UsageEntry, UsageStore,
};
use fridge_server::ai::schema::{
    AgentOutput, AvailableIngredient, MenuRecommendationRequest, MissingIngredient, PriceOption,
    RecommendedMenu,
};
use fridge_server::ai::tools::{HttpYoutube, YoutubeApi, canonical_youtube_watch_url};
use fridge_server::config::Settings;
use fridge_server::error::AppResult;
use fridge_server::time::today_kst;

const VID: &str = "AbCdEfGhI_-";
const VID2: &str = "ZyXwVuTsR12";

fn settings_with(f: impl FnOnce(&mut Settings)) -> Arc<Settings> {
    let mut s = Settings::for_tests();
    f(&mut s);
    Arc::new(s)
}

fn row(
    id: i64,
    name: &str,
    category: &str,
    quantity: f64,
    unit: &str,
    days: Option<i64>,
    memo: Option<&str>,
) -> InventoryRow {
    InventoryRow {
        id,
        name: name.into(),
        category: category.into(),
        quantity,
        unit: unit.into(),
        days_until_expiry: days,
        memo: memo.map(String::from),
    }
}

fn item(id: i64, name: &str, category: &str, unit: &str, days: Option<i64>) -> InventoryItem {
    InventoryItem {
        id,
        name: name.into(),
        category: category.into(),
        quantity: 1.0,
        unit: unit.into(),
        expiry_date: days.map(|d| today_kst() + Duration::days(d)),
        memo: None,
    }
}

fn menu(title: &str) -> RecommendedMenu {
    RecommendedMenu::new(title, "요약")
}

fn avail(name: &str, id: Option<i64>) -> AvailableIngredient {
    AvailableIngredient {
        matched_item_id: id,
        ..AvailableIngredient::named(name)
    }
}

fn output(region: &str, menus: Vec<RecommendedMenu>) -> AgentOutput {
    AgentOutput::with_menus(region, menus)
}

fn price(store: &str, product: &str, krw: i64, url: Option<&str>) -> PriceOption {
    PriceOption {
        channel: "ONLINE_SHOPPING".into(),
        store_name: store.into(),
        product_name: product.into(),
        price_krw: Some(krw),
        price_display: format!("{krw}원"),
        distance_or_delivery: None,
        url: url.map(String::from),
        note: None,
    }
}

async fn verify(
    settings: &Settings,
    out: &AgentOutput,
    inv: &[InventoryRow],
    region: &str,
    selected: &[i64],
    fridge_only: bool,
    youtube: &dyn YoutubeApi,
) -> AgentOutput {
    verify_and_match_output(
        settings,
        out,
        inv,
        region,
        VerifyOptions {
            selected_item_ids: selected,
            fridge_only,
            verify_youtube: true,
            youtube,
        },
    )
    .await
}

fn ids(rows: &[serde_json::Value]) -> Vec<i64> {
    rows.iter().map(|r| r["id"].as_i64().unwrap()).collect()
}

// ===========================================================================
// test_menu_recommendations.py (unit parts) / test_menu_agent_unit.py
// ===========================================================================

#[test]
fn sanitize_url_blocks_unsafe_schemes() {
    let cases: [(Option<&str>, Option<&str>); 10] = [
        (
            Some("https://www.10000recipe.com/recipe/1"),
            Some("https://www.10000recipe.com/recipe/1"),
        ),
        (
            Some("  http://example.com/item?id=1  "),
            Some("http://example.com/item?id=1"),
        ),
        (Some("javascript:alert(1)"), None),
        (Some("data:text/html,<script>alert(1)</script>"), None),
        (Some("data:text/html,hi"), None),
        (Some("ftp://files.example.com/a.txt"), None),
        (Some("https://"), None),
        (Some("   "), None),
        (Some(""), None),
        (None, None),
    ];
    for (raw, expected) in cases {
        assert_eq!(sanitize_url(raw).as_deref(), expected, "{raw:?}");
    }
}

#[tokio::test]
async fn url_sanitization_and_inventory_rematching() {
    let s = settings_with(|_| {});
    let yt = FakeYoutube::default();
    let raw = output(
        "서울 송파구",
        vec![RecommendedMenu {
            recipe_url: Some("javascript:evil()".into()),
            available_ingredients: vec![AvailableIngredient {
                required_amount: "3개".into(),
                ..AvailableIngredient::named("계란")
            }],
            missing_ingredients: vec![MissingIngredient {
                required_amount: "1/3개".into(),
                category: "FRESH".into(),
                online_shopping_options: vec![
                    price("SSG.COM", "당근 500g", 2500, Some("javascript:bad()")),
                    price(
                        "쿠팡",
                        "당근 500g",
                        2100,
                        Some("https://www.coupang.com/np/search?q=carrot"),
                    ),
                ],
                ..MissingIngredient::named("당근")
            }],
            ..RecommendedMenu::new("계란말이", "간단 반찬")
        }],
    );
    let inv = vec![row(
        77,
        "유정란 계란 15구",
        "DAIRY",
        10.0,
        "개",
        Some(3),
        None,
    )];
    let v = verify(&s, &raw, &inv, "서울 송파구", &[], false, &yt).await;
    let m = &v.menus[0];
    assert_eq!(m.recipe_url, None);
    assert_eq!(m.available_ingredients[0].matched_item_id, Some(77));
    assert_eq!(m.available_ingredients[0].fridge_quantity, Some(10.0));
    // 가격 오름차순 정렬: 쿠팡(2,100) → SSG.COM(2,500, 위험 URL 제거)
    let opts = &m.missing_ingredients[0].online_shopping_options;
    assert_eq!(opts[0].store_name, "쿠팡");
    assert_eq!(
        opts[0].url.as_deref(),
        Some("https://www.coupang.com/np/search?q=carrot")
    );
    assert_eq!(opts[1].store_name, "SSG.COM");
    assert_eq!(opts[1].url, None);
    assert_eq!(m.estimated_missing_cost_online_krw, Some(2100));
}

#[test]
fn compact_inventory_for_prompt_trims_and_strips_empty_memo() {
    let memo_long: Vec<String> = (1..10).map(|i| format!("메모{i}").repeat(30)).collect();
    let rows: Vec<InventoryRow> = (1..10)
        .map(|i| {
            let memo = if i % 2 == 0 {
                Some("   ")
            } else {
                Some(memo_long[(i - 1) as usize].as_str())
            };
            row(i, &format!("식재료{i}"), "FRESH", 1.0, "개", Some(i), memo)
        })
        .collect();
    let c = compact_inventory_for_prompt(&rows, 3, &[]);
    assert_eq!(c.len(), 3);
    assert!(c[0]["memo"].as_str().unwrap().chars().count() <= 80);
    assert!(c[1].get("memo").is_none());
    // 키 순서 (Python dict)
    let keys: Vec<&str> = c[0]
        .as_object()
        .unwrap()
        .keys()
        .map(String::as_str)
        .collect();
    assert_eq!(
        keys,
        vec![
            "id",
            "name",
            "category",
            "quantity",
            "unit",
            "days_until_expiry",
            "memo"
        ]
    );
}

#[test]
fn build_inventory_snapshot_sorts_expiring_soonest_and_none_last() {
    let items = vec![
        item(3, "소금", "SEASONING", "통", None),
        item(2, "배추김치", "FRESH", "포기", Some(10)),
        InventoryItem {
            quantity: 2.0,
            memo: Some("냉장실".into()),
            ..item(1, "돼지고기", "MEAT_FISH", "팩", Some(1))
        },
        item(4, "우유", "DAIRY", "개", Some(-1)),
    ];
    let snap = build_inventory_snapshot(&items);
    assert_eq!(
        snap.iter().map(|r| r.id).collect::<Vec<_>>(),
        vec![4, 1, 2, 3]
    );
    assert_eq!(snap[0].days_until_expiry, Some(-1));
    assert_eq!(snap[3].days_until_expiry, None);
}

fn sample_agent_output(
    region: &str,
    recipe_url: &str,
    matched: Option<i64>,
    ssg_url: Option<&str>,
) -> AgentOutput {
    output(
        region,
        vec![RecommendedMenu {
            cook_minutes: Some(25),
            difficulty: "쉬움".into(),
            recipe_url: Some(recipe_url.into()),
            recipe_source: "만개의레시피".into(),
            used_expiring_items: vec!["돼지고기 앞다리살".into()],
            available_ingredients: vec![AvailableIngredient {
                required_amount: "300g".into(),
                matched_item_id: matched,
                ..AvailableIngredient::named("돼지고기 앞다리살")
            }],
            missing_ingredients: vec![MissingIngredient {
                required_amount: "1모".into(),
                category: "FRESH".into(),
                online_shopping_options: vec![
                    price("SSG.COM", "찌개두부 300g", 3200, ssg_url),
                    price("컬리", "찌개두부 300g", 2200, None),
                    price(
                        "쿠팡",
                        "찌개두부 300g",
                        1980,
                        Some("https://www.coupang.com/np/search?q=%EB%91%90%EB%B6%80"),
                    ),
                ],
                ..MissingIngredient::named("두부")
            }],
            ..RecommendedMenu::new(
                "돼지고기 김치찌개",
                "유통기한 임박 돼지고기와 김치를 활용한 얼큰한 찌개",
            )
        }],
    )
}

fn sample_inventory_snapshot() -> Vec<InventoryRow> {
    vec![
        row(
            101,
            "돼지고기 앞다리살",
            "MEAT_FISH",
            1.0,
            "팩",
            Some(1),
            Some("냉장실 1칸"),
        ),
        row(102, "배추김치", "FRESH", 0.5, "포기", Some(7), None),
    ]
}

#[tokio::test]
async fn verify_and_match_output_rematches_by_name_and_computes_min_costs() {
    let s = settings_with(|_| {});
    let raw = sample_agent_output("", "javascript:evil()", None, Some("javascript:bad()"));
    let v = verify(
        &s,
        &raw,
        &sample_inventory_snapshot(),
        "서울 강남구 역삼동",
        &[],
        false,
        &FakeYoutube::default(),
    )
    .await;
    assert_eq!(v.resolved_region, "서울 강남구 역삼동");
    let m = &v.menus[0];
    assert_eq!(m.recipe_url, None);
    assert_eq!(m.available_ingredients[0].matched_item_id, Some(101));
    assert_eq!(m.available_ingredients[0].fridge_quantity, Some(1.0));
    assert_eq!(m.available_ingredients[0].days_until_expiry, Some(1));
    let opts = &m.missing_ingredients[0].online_shopping_options;
    assert_eq!(
        opts.iter()
            .map(|o| o.store_name.as_str())
            .collect::<Vec<_>>(),
        vec!["쿠팡", "컬리", "SSG.COM"]
    );
    assert!(opts.iter().all(|o| o.channel == "ONLINE_SHOPPING"));
    assert_eq!(opts[2].url, None);
    assert_eq!(m.estimated_missing_cost_online_krw, Some(1980));
}

// ===========================================================================
// test_phase23_menu_agent_unit.py
// ===========================================================================

fn inventory23() -> Vec<InventoryRow> {
    vec![
        row(1, "삼겹살", "MEAT_FISH", 400.0, "g", Some(1), None),
        row(2, "배추김치", "FRESH", 1.0, "포기", Some(2), None),
        row(3, "양파", "FRESH", 2.0, "개", Some(5), None),
        row(4, "계란", "DAIRY", 10.0, "개", Some(9), Some("  ")),
    ]
}

#[test]
fn basic_pantry_staples_whitelist_has_exactly_12_entries() {
    assert_eq!(BASIC_PANTRY_STAPLES.len(), 12);
    for s in BASIC_PANTRY_STAPLES {
        assert_eq!(match_pantry_staple(Some(s)), Some(s));
    }
}

#[test]
fn match_pantry_staple_cases() {
    let cases: [(Option<&str>, Option<&str>); 15] = [
        (Some("진간장"), Some("간장")),
        (Some("다진 마늘"), Some("마늘(다진마늘)")),
        (Some("마늘"), Some("마늘(다진마늘)")),
        (Some("후춧가루"), Some("후추")),
        (Some("소금(약간)"), Some("소금")),
        (Some(" 식용유 "), Some("식용유")),
        (Some("굴소스"), None),
        (Some("버터"), None),
        (Some("치즈"), None),
        (Some("생크림"), None),
        (Some("물엿"), None),
        (Some("마늘종"), None),
        (Some("올리고당"), None),
        (Some(""), None),
        (None, None),
    ];
    for (name, expected) in cases {
        assert_eq!(match_pantry_staple(name), expected, "{name:?}");
    }
}

#[test]
fn split_inventory_always_includes_selected_beyond_limit() {
    let inv: Vec<InventoryRow> = (1..41)
        .map(|i| row(i, &format!("재료{i}"), "FRESH", 1.0, "개", Some(i), None))
        .collect();
    let selected_ids = [40, 39, 38];
    let (sel, other) = split_inventory_for_prompt(&inv, &selected_ids, 5);
    assert_eq!(ids(&sel), vec![38, 39, 40]);
    assert_eq!(ids(&other), vec![1, 2]);
    let many: Vec<i64> = (1..11).collect();
    let (sel_all, other_none) = split_inventory_for_prompt(&inv, &many, 5);
    assert_eq!(sel_all.len(), 10);
    assert!(other_none.is_empty());

    let combined = compact_inventory_for_prompt(&inv, 5, &selected_ids);
    assert_eq!(ids(&combined), vec![38, 39, 40, 1, 2]);
    assert!(combined[..3].iter().all(|r| r["selected"] == true));
    assert!(combined[3].get("selected").is_none());
    assert_eq!(
        ids(&compact_inventory_for_prompt(&inv, 3, &[])),
        vec![1, 2, 3]
    );
}

#[tokio::test]
async fn verify_used_selected_items_ordering_and_fallback_notice() {
    let s = settings_with(|_| {});
    let yt = FakeYoutube::default();
    let good = RecommendedMenu {
        available_ingredients: vec![avail("삼겹살", Some(1)), avail("김치", None)],
        ..menu("김치삼겹볶음")
    };
    let raw = output(
        "서울",
        vec![
            RecommendedMenu {
                available_ingredients: vec![avail("계란", None)],
                ..menu("계란말이")
            },
            good.clone(),
        ],
    );
    let v = verify(&s, &raw, &inventory23(), "서울", &[2, 1, 999], false, &yt).await;
    assert_eq!(v.selected_item_ids, vec![2, 1]);
    assert_eq!(v.selected_item_names, vec!["배추김치", "삼겹살"]);
    assert_eq!(
        v.menus.iter().map(|m| m.title.as_str()).collect::<Vec<_>>(),
        vec!["김치삼겹볶음", "계란말이"]
    );
    assert_eq!(v.menus[0].used_selected_items, vec!["배추김치", "삼겹살"]);
    assert!(v.menus[1].used_selected_items.is_empty());
    assert_eq!(v.fallback_notice.as_deref(), Some(DEFAULT_FALLBACK_NOTICE));
    assert!(!v.fridge_only);

    let only_good = AgentOutput {
        fallback_notice: Some("AI가 남긴 안내".into()),
        ..output("서울", vec![good.clone()])
    };
    let v2 = verify(&s, &only_good, &inventory23(), "서울", &[1], false, &yt).await;
    assert_eq!(v2.fallback_notice.as_deref(), Some("AI가 남긴 안내"));
    let v3 = verify(
        &s,
        &output("서울", vec![good]),
        &inventory23(),
        "서울",
        &[1],
        false,
        &yt,
    )
    .await;
    assert_eq!(v3.fallback_notice, None);
}

#[tokio::test]
async fn verify_fridge_only_strict_whitelist() {
    let s = settings_with(|_| {});
    let mut oyster = MissingIngredient::named("굴소스");
    oyster.category = "ETC".into();
    oyster.online_shopping_options = vec![price("쿠팡", "굴소스", 3000, None)];
    let raw = output(
        "서울",
        vec![
            RecommendedMenu {
                available_ingredients: vec![avail("배추김치", None), avail("참기름", None)],
                missing_ingredients: vec![
                    MissingIngredient::named("간장"),
                    MissingIngredient::named("양파"),
                ],
                pantry_seasonings: vec!["설탕".into(), "계란".into()],
                estimated_missing_cost_online_krw: Some(1000),
                ..menu("김치볶음밥")
            },
            RecommendedMenu {
                available_ingredients: vec![avail("삼겹살", None)],
                missing_ingredients: vec![oyster],
                ..menu("굴소스 볶음")
            },
            RecommendedMenu {
                available_ingredients: vec![avail("소고기", None), avail("양파", None)],
                ..menu("소고기 무국")
            },
            RecommendedMenu {
                available_ingredients: vec![avail("물", None), avail("소금", None)],
                ..menu("소금물")
            },
            RecommendedMenu {
                available_ingredients: vec![avail("계란", None)],
                pantry_seasonings: vec!["버터".into()],
                ..menu("버터 계란")
            },
        ],
    );
    let v = verify(
        &s,
        &raw,
        &inventory23(),
        "서울",
        &[],
        true,
        &FakeYoutube::default(),
    )
    .await;
    assert!(v.fridge_only);
    assert_eq!(
        v.menus.iter().map(|m| m.title.as_str()).collect::<Vec<_>>(),
        vec!["김치볶음밥"]
    );
    let m = &v.menus[0];
    assert!(m.missing_ingredients.is_empty());
    assert_eq!(m.estimated_missing_cost_online_krw, None);
    assert!(
        m.available_ingredients
            .iter()
            .all(|a| a.matched_item_id.is_some())
    );
    let matched: BTreeSet<i64> = m
        .available_ingredients
        .iter()
        .filter_map(|a| a.matched_item_id)
        .collect();
    assert_eq!(matched, BTreeSet::from([2, 3, 4]));
    assert_eq!(m.pantry_seasonings, vec!["참기름", "설탕", "간장"]);
}

#[tokio::test]
async fn verify_non_fridge_only_keeps_legacy_missing_and_costs() {
    let s = settings_with(|_| {});
    let raw = output(
        "서울",
        vec![RecommendedMenu {
            available_ingredients: vec![avail("소고기", None)],
            missing_ingredients: vec![MissingIngredient::named("굴소스")],
            pantry_seasonings: vec!["진간장".into(), "굴소스".into()],
            estimated_missing_cost_online_krw: Some(4500),
            ..menu("메뉴")
        }],
    );
    let v = verify(
        &s,
        &raw,
        &inventory23(),
        "서울",
        &[],
        false,
        &FakeYoutube::default(),
    )
    .await;
    let m = &v.menus[0];
    assert_eq!(m.available_ingredients[0].matched_item_id, None);
    assert_eq!(
        m.missing_ingredients
            .iter()
            .map(|x| x.name.as_str())
            .collect::<Vec<_>>(),
        vec!["굴소스"]
    );
    assert_eq!(m.estimated_missing_cost_online_krw, Some(4500));
    assert_eq!(m.pantry_seasonings, vec!["간장"]);
}

#[test]
fn ensure_fridge_only_menus_raises_422() {
    let req = MenuRecommendationRequest {
        fridge_only: true,
        selected_item_ids: vec![3],
        ..Default::default()
    };
    let err = ensure_fridge_only_menus(&output("서울", vec![]), &req).unwrap_err();
    assert_eq!(err.status.as_u16(), 422);
    assert_eq!(err.code, "NO_FRIDGE_ONLY_MENU_FOUND");
    assert_eq!(err.details["quota_consumed"], false);
    assert_eq!(err.details["selected_item_ids"], json!([3]));
    assert!(
        ensure_fridge_only_menus(
            &output("서울", vec![]),
            &MenuRecommendationRequest::default()
        )
        .is_ok()
    );
}

#[test]
fn extract_youtube_video_id_cases() {
    let cases: Vec<(Option<String>, Option<&str>)> = vec![
        (
            Some(format!("https://www.youtube.com/watch?v={VID}")),
            Some(VID),
        ),
        (
            Some(format!("https://youtube.com/watch?v={VID}&t=30s")),
            Some(VID),
        ),
        (
            Some(format!("https://m.youtube.com/watch?feature=share&v={VID}")),
            Some(VID),
        ),
        (Some(format!("https://youtu.be/{VID}?si=abc")), Some(VID)),
        (
            Some(format!("https://www.youtube.com/shorts/{VID}")),
            Some(VID),
        ),
        (
            Some(format!("https://www.youtube.com/embed/{VID}?autoplay=1")),
            Some(VID),
        ),
        (
            Some(format!("http://www.youtube.com/watch?v={VID}")),
            Some(VID),
        ),
        (
            Some(format!("https://www.youtube.com.evil.com/watch?v={VID}")),
            None,
        ),
        (Some(format!("https://evil.com/watch?v={VID}")), None),
        (
            Some(format!("https://youtube-nocookie.com/embed/{VID}")),
            None,
        ),
        (Some(format!("javascript:alert('{VID}')")), None),
        (Some("https://www.youtube.com/watch?v=short".into()), None),
        (
            Some("https://www.youtube.com/watch?v=toolongvideoid123".into()),
            None,
        ),
        (
            Some("https://www.youtube.com/results?search_query=김치볶음밥".into()),
            None,
        ),
        (None, None),
    ];
    for (url, expected) in cases {
        assert_eq!(
            extract_youtube_video_id(url.as_deref()).as_deref(),
            expected,
            "{url:?}"
        );
    }
}

fn http_youtube(base: &str) -> HttpYoutube {
    HttpYoutube {
        http: local_http(),
        oembed_endpoint: format!("{base}/oembed"),
        search_endpoint: format!("{base}/youtube/v3/search"),
    }
}

#[tokio::test]
async fn fetch_youtube_oembed_status_mapping() {
    let script: Arc<Mutex<MockReply>> = Arc::new(Mutex::new(None));
    let sc = script.clone();
    let server = MockServer::start(move |_r, _n| sc.lock().unwrap().clone()).await;
    let yt = http_youtube(&server.base);
    let s = settings_with(|s| s.youtube_timeout_seconds = 0.3);
    let set = |r: MockReply| *script.lock().unwrap() = r;

    set(Some((
        200,
        "application/json",
        json!({"title": "김치볶음밥 황금레시피"}).to_string(),
    )));
    assert_eq!(
        yt.oembed(&s, VID).await,
        (Some(true), Some("김치볶음밥 황금레시피".into()))
    );
    let req = server.requests().pop().unwrap();
    assert_eq!(req.path, "/oembed");
    assert_eq!(
        req.query_param("url").unwrap(),
        canonical_youtube_watch_url(VID)
    );
    assert_eq!(req.query_param("format").unwrap(), "json");

    for code in [400, 401, 403, 404] {
        set(Some((code, "application/json", "{}".into())));
        assert_eq!(yt.oembed(&s, VID).await, (Some(false), None), "{code}");
    }
    set(Some((503, "application/json", "{}".into())));
    assert_eq!(yt.oembed(&s, VID).await, (None, None));
    set(Some((302, "text/html", String::new())));
    assert_eq!(yt.oembed(&s, VID).await, (None, None)); // redirects are not followed
    set(None); // timeout
    assert_eq!(yt.oembed(&s, VID).await, (None, None));
    set(Some((200, "application/json", "not json".into())));
    assert_eq!(yt.oembed(&s, VID).await, (Some(true), None));

    let n = server.requests().len();
    assert_eq!(yt.oembed(&s, "bad").await, (Some(false), None));
    assert_eq!(server.requests().len(), n); // invalid id never hits the network
}

#[tokio::test]
async fn verify_youtube_promotion_hallucination_and_transient() {
    let s = settings_with(|s| s.ai_menu_youtube_verify_enabled = true);
    let yt = FakeYoutube::default();
    yt.set_oembed(|v| match v {
        VID => (Some(true), Some("oEmbed 실제 제목".into())),
        VID2 => (Some(false), None),
        _ => (None, None), // transient
    });
    let raw = output(
        "서울",
        vec![
            RecommendedMenu {
                recipe_url: Some(format!("https://youtu.be/{VID}")),
                youtube_title: Some("LLM 제목".into()),
                ..menu("A")
            },
            RecommendedMenu {
                recipe_url: Some(format!("https://www.youtube.com/shorts/{VID2}")),
                youtube_url: Some(format!("https://www.youtube.com/watch?v={VID2}")),
                youtube_title: Some("가짜".into()),
                ..menu("B")
            },
            RecommendedMenu {
                youtube_url: Some(format!("https://evil.example/watch?v={VID}")),
                youtube_title: Some("악성".into()),
                ..menu("C")
            },
            RecommendedMenu {
                youtube_url: Some("https://www.youtube.com/watch?v=Transient__".into()),
                youtube_title: Some("유지".into()),
                ..menu("D")
            },
            RecommendedMenu {
                youtube_url: Some("https://www.youtube.com/results?search_query=x".into()),
                ..menu("E")
            },
            RecommendedMenu {
                youtube_video_id: Some(VID.into()),
                ..menu("F")
            },
        ],
    );
    let v = verify(&s, &raw, &[], "서울", &[], false, &yt).await;
    let [a, b, c, d, e, f] = &v.menus[..] else {
        panic!("expected 6 menus")
    };
    assert_eq!(
        (
            a.youtube_video_id.as_deref(),
            a.youtube_url.clone(),
            a.youtube_title.as_deref()
        ),
        (
            Some(VID),
            Some(canonical_youtube_watch_url(VID)),
            Some("oEmbed 실제 제목")
        )
    );
    assert_eq!(a.recipe_url, Some(format!("https://youtu.be/{VID}")));
    assert_eq!(
        (
            &b.youtube_url,
            &b.youtube_video_id,
            &b.youtube_title,
            &b.recipe_url
        ),
        (&None, &None, &None, &None)
    );
    assert_eq!(
        (&c.youtube_url, &c.youtube_video_id, &c.youtube_title),
        (&None, &None, &None)
    );
    assert_eq!(d.youtube_video_id.as_deref(), Some("Transient__"));
    assert_eq!(d.youtube_title.as_deref(), Some("유지"));
    assert_eq!(
        e.youtube_url.as_deref(),
        Some("https://www.youtube.com/results?search_query=x")
    );
    assert_eq!(e.youtube_video_id, None);
    assert_eq!(f.youtube_url, Some(canonical_youtube_watch_url(VID)));
    let mut checked = yt.oembed_calls.lock().unwrap().clone();
    checked.sort();
    let mut expected = vec![VID.to_string(), VID2.to_string(), "Transient__".to_string()];
    expected.sort();
    assert_eq!(checked, expected);
}

#[tokio::test]
async fn verify_youtube_can_be_disabled() {
    let yt = FakeYoutube::default();
    yt.set_oembed(|_| (Some(false), None));
    let raw = output(
        "서울",
        vec![RecommendedMenu {
            youtube_url: Some(format!("https://youtu.be/{VID}")),
            ..menu("메뉴")
        }],
    );
    let on = settings_with(|s| s.ai_menu_youtube_verify_enabled = true);
    let kept = verify_and_match_output(
        &on,
        &raw,
        &[],
        "서울",
        VerifyOptions {
            selected_item_ids: &[],
            fridge_only: false,
            verify_youtube: false,
            youtube: &yt,
        },
    )
    .await;
    assert_eq!(kept.menus[0].youtube_video_id.as_deref(), Some(VID));
    let off = settings_with(|s| s.ai_menu_youtube_verify_enabled = false);
    let kept2 = verify(&off, &raw, &[], "서울", &[], false, &yt).await;
    assert_eq!(kept2.menus[0].youtube_video_id.as_deref(), Some(VID));
    assert!(yt.oembed_calls.lock().unwrap().is_empty());
}

#[tokio::test]
async fn search_youtube_recipe_video_parses_and_handles_errors() {
    let script: Arc<Mutex<MockReply>> = Arc::new(Mutex::new(None));
    let sc = script.clone();
    let server = MockServer::start(move |_r, _n| sc.lock().unwrap().clone()).await;
    let yt = http_youtube(&server.base);
    let s = settings_with(|s| s.youtube_timeout_seconds = 0.5);
    *script.lock().unwrap() = Some((
        200,
        "application/json",
        json!({"items": [{"id": {"videoId": "bad"}}, {"id": {"videoId": VID}, "snippet": {"title": "김치찌개 &amp; 꿀팁"}}]})
            .to_string(),
    ));
    assert_eq!(
        yt.search(&s, "김치찌개 레시피", "k").await,
        Some((VID.to_string(), Some("김치찌개 & 꿀팁".to_string())))
    );
    let req = server.requests().pop().unwrap();
    assert_eq!(req.query_param("q").unwrap(), "김치찌개 레시피");
    assert_eq!(req.query_param("type").unwrap(), "video");
    assert_eq!(req.query_param("key").unwrap(), "k");
    *script.lock().unwrap() = Some((403, "application/json", "{}".into()));
    assert_eq!(yt.search(&s, "q", "k").await, None);
    // connection error
    let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
    let closed = format!("http://{}", listener.local_addr().unwrap());
    drop(listener);
    assert_eq!(http_youtube(&closed).search(&s, "q", "k").await, None);
}

#[tokio::test]
async fn enrich_menus_with_youtube_search_only_when_key_set() {
    let yt = FakeYoutube::default();
    yt.set_search(|_q, _k| Some((VID.into(), Some("검색된 영상".into()))));
    let raw = output(
        "서울",
        vec![
            menu("김치찌개"),
            RecommendedMenu {
                youtube_url: Some(format!("https://youtu.be/{VID2}")),
                ..menu("이미 영상")
            },
        ],
    );
    let no_key = settings_with(|s| s.youtube_api_key = String::new());
    assert_eq!(
        enrich_menus_with_youtube_search(&no_key, &yt, raw.clone()).await,
        raw
    );
    assert!(yt.search_calls.lock().unwrap().is_empty());

    let with_key = settings_with(|s| s.youtube_api_key = "test-key".into());
    let enriched = enrich_menus_with_youtube_search(&with_key, &yt, raw).await;
    assert_eq!(
        *yt.search_calls.lock().unwrap(),
        vec!["김치찌개 레시피".to_string()]
    );
    assert_eq!(enriched.menus[0].youtube_video_id.as_deref(), Some(VID));
    assert_eq!(
        enriched.menus[0].youtube_title.as_deref(),
        Some("검색된 영상")
    );
    assert_eq!(
        enriched.menus[1].youtube_url,
        Some(format!("https://youtu.be/{VID2}"))
    );
}

// ---------------------------------------------------------------------------
// Stub mode
// ---------------------------------------------------------------------------

fn stub_items() -> Vec<InventoryItem> {
    [
        (11, "우유", "DAIRY", 0),
        (12, "삼겹살", "MEAT_FISH", 1),
        (13, "양파", "FRESH", 3),
        (14, "두부", "FRESH", 4),
        (15, "애호박", "FRESH", 20),
    ]
    .into_iter()
    .map(|(i, n, c, d)| item(i, n, c, "개", Some(d)))
    .collect()
}

fn ctx_for(
    settings: &Arc<Settings>,
    store: Arc<dyn UsageStore>,
    pref: Option<&str>,
) -> AiUsageContext {
    AiUsageContext::new(
        settings.clone(),
        store,
        Arc::new(ReservationRegistry::default()),
        pref,
    )
}

async fn generate(
    svc: &fridge_server::ai::AiServices,
    settings: &Arc<Settings>,
    items: &[InventoryItem],
    request: &MenuRecommendationRequest,
    progress: Option<&dyn ProgressSink>,
    ctx: &mut AiUsageContext,
) -> AppResult<(AgentOutput, String)> {
    assert!(Arc::ptr_eq(settings, &ctx.settings));
    generate_menu_recommendation(svc, items, request, progress, ctx).await
}

#[tokio::test]
async fn stub_mode_fridge_only_with_selected_items() {
    let s = settings_with(|s| s.ai_menu_mode = "stub".into());
    let fakes = Fakes::new(AgentOutput::default(), None);
    let svc = fakes.services(s.clone());
    let req = MenuRecommendationRequest {
        fridge_only: true,
        selected_item_ids: vec![15, 13],
        ..Default::default()
    };
    let mut ctx = ctx_for(&s, Arc::new(MemoryUsageStore::default()), None);
    let (out, model) = generate(&svc, &s, &stub_items(), &req, None, &mut ctx)
        .await
        .unwrap();
    assert!(model.ends_with("-stub"));
    assert_eq!(model, format!("{}-stub", s.openai_model));
    assert!(out.fridge_only);
    assert_eq!(out.selected_item_ids, vec![15, 13]);
    assert_eq!(out.selected_item_names, vec!["애호박", "양파"]);
    let m = &out.menus[0];
    assert!(m.missing_ingredients.is_empty());
    assert_eq!(m.estimated_missing_cost_online_krw, None);
    let used: BTreeSet<&str> = m.used_selected_items.iter().map(String::as_str).collect();
    assert_eq!(used, BTreeSet::from(["애호박", "양파"]));
    let matched: BTreeSet<i64> = m
        .available_ingredients
        .iter()
        .filter_map(|a| a.matched_item_id)
        .collect();
    assert!(matched.is_superset(&BTreeSet::from([13, 15])));
    assert!(!m.pantry_seasonings.is_empty());
    assert!(
        m.pantry_seasonings
            .iter()
            .all(|p| match_pantry_staple(Some(p)) == Some(p.as_str()))
    );
    assert!(m.youtube_video_id.is_some());
    assert!(fakes.openai.calls().is_empty() && fakes.gemini.calls().is_empty());
    assert!(fakes.youtube.oembed_calls.lock().unwrap().is_empty());
}

#[tokio::test]
async fn stub_mode_fridge_only_empty_inventory_raises_422() {
    let s = settings_with(|s| s.ai_menu_mode = "stub".into());
    let svc = Fakes::new(AgentOutput::default(), None).services(s.clone());
    let req = MenuRecommendationRequest {
        fridge_only: true,
        ..Default::default()
    };
    let mut ctx = ctx_for(&s, Arc::new(MemoryUsageStore::default()), None);
    let err = generate(&svc, &s, &[], &req, None, &mut ctx)
        .await
        .unwrap_err();
    assert_eq!(err.code, "NO_FRIDGE_ONLY_MENU_FOUND");
}

// ===========================================================================
// test_phase23_pipeline.py — fast structured pipeline (DeepAgents parts not ported)
// ===========================================================================

fn fridge_only_output() -> AgentOutput {
    output(
        "서울 강남구 역삼동",
        vec![
            RecommendedMenu {
                recipe_url: Some(format!("https://www.youtube.com/watch?v={VID}")),
                available_ingredients: vec![
                    avail("돼지고기 앞다리살", Some(101)),
                    avail("배추김치", Some(102)),
                    avail("식용유", None),
                ],
                missing_ingredients: vec![MissingIngredient::named("후추")],
                ..RecommendedMenu::new("김치 삼겹살 볶음", "냉장고 재료만으로 만드는 볶음")
            },
            RecommendedMenu {
                available_ingredients: vec![avail("배추김치", None)],
                missing_ingredients: vec![MissingIngredient::named("버터")],
                ..RecommendedMenu::new("버터 김치볶음밥", "버터가 필요한 메뉴")
            },
        ],
    )
}

fn pipeline_items() -> Vec<InventoryItem> {
    vec![
        item(101, "돼지고기 앞다리살", "MEAT_FISH", "팩", Some(1)),
        item(102, "배추김치", "FRESH", "포기", Some(7)),
    ]
}

#[derive(Default)]
struct Stages(Mutex<Vec<String>>);

#[async_trait]
impl ProgressSink for Stages {
    async fn update(&self, stage: &str) {
        self.0.lock().unwrap().push(stage.into());
    }
}

fn fast_live_settings(f: impl FnOnce(&mut Settings)) -> Arc<Settings> {
    settings_with(|s| {
        s.ai_menu_mode = "live".into();
        s.ai_menu_pipeline = "fast".into();
        s.openai_api_key = "sk-test-dummy".into();
        s.openai_fallback_models = "gpt-4.1-mini".into();
        f(s);
    })
}

#[tokio::test]
async fn fast_pipeline_fridge_only_uses_dedicated_prompt() {
    let s = fast_live_settings(|_| {});
    let fakes = Fakes::new(fridge_only_output(), None);
    let svc = fakes.services(s.clone());
    let stages = Stages::default();
    let req = MenuRecommendationRequest {
        fridge_only: true,
        selected_item_ids: vec![102],
        ..Default::default()
    };
    let mut ctx = ctx_for(&s, Arc::new(MemoryUsageStore::default()), None);
    let (out, model) = generate(&svc, &s, &pipeline_items(), &req, Some(&stages), &mut ctx)
        .await
        .unwrap();
    let calls = fakes.openai.calls();
    assert_eq!(calls.len(), 1);
    assert!(calls[0].system.contains("냉장고 재료 전용 모드"));
    assert!(!calls[0].system.contains("online_shopping_options"));
    assert!(calls[0].user.contains("selected_inventory"));
    let stages = stages.0.lock().unwrap().clone();
    assert!(!stages.iter().any(|s| s.contains("주변 마트")));
    assert_eq!(stages[0], "냉장고 재료 전용 모드: 가격 비교 단계 생략");
    assert_eq!(model, s.openai_bulk_model);
    assert!(out.fridge_only);
    assert_eq!(
        out.menus
            .iter()
            .map(|m| m.title.as_str())
            .collect::<Vec<_>>(),
        vec!["김치 삼겹살 볶음"]
    );
    let m = &out.menus[0];
    assert!(m.missing_ingredients.is_empty());
    assert_eq!(m.pantry_seasonings, vec!["식용유", "후추"]);
    assert_eq!(m.used_selected_items, vec!["배추김치"]);
    // recipe_url 의 YouTube 영상이 승격 (oEmbed 일시 장애 → 유지)
    assert_eq!(m.youtube_video_id.as_deref(), Some(VID));
}

#[tokio::test]
async fn fast_pipeline_default_compares_online_mall_prices_only() {
    let s = fast_live_settings(|_| {});
    let fakes = Fakes::new(fridge_only_output(), None);
    let svc = fakes.services(s.clone());
    let mut ctx = ctx_for(&s, Arc::new(MemoryUsageStore::default()), None);
    let (out, _) = generate(
        &svc,
        &s,
        &pipeline_items(),
        &MenuRecommendationRequest::default(),
        None,
        &mut ctx,
    )
    .await
    .unwrap();
    let calls = fakes.openai.calls();
    assert!(calls[0].system.contains("online_shopping_options"));
    assert!(calls[0].system.contains("같은 규격"));
    assert!(!calls[0].system.contains("nearby_mart_options"));
    // 주변 마트·지역 정보는 더 이상 프롬프트에 들어가지 않는다
    for c in &calls {
        assert!(!c.user.contains("선호 마트") && !c.user.contains("기준 지역"));
    }
    assert_eq!(out.menus.len(), 2);
}

#[tokio::test]
async fn fast_pipeline_fridge_only_no_menu_raises_422_once() {
    let s = fast_live_settings(|_| {});
    let only_butter =
        AgentOutput::with_menus("대한민국", vec![fridge_only_output().menus[1].clone()]);
    let fakes = Fakes::new(only_butter, None);
    let svc = fakes.services(s.clone());
    let req = MenuRecommendationRequest {
        fridge_only: true,
        ..Default::default()
    };
    let mut ctx = ctx_for(&s, Arc::new(MemoryUsageStore::default()), None);
    let err = generate(&svc, &s, &pipeline_items(), &req, None, &mut ctx)
        .await
        .unwrap_err();
    assert_eq!(err.code, "NO_FRIDGE_ONLY_MENU_FOUND");
    assert_eq!(fakes.openai.calls().len(), 1);
}

#[tokio::test]
async fn fast_pipeline_youtube_api_enrichment_and_oembed_verification() {
    let s = fast_live_settings(|s| {
        s.youtube_api_key = "yt-test-key".into();
        s.ai_menu_youtube_verify_enabled = true;
    });
    let out = AgentOutput::with_menus(
        "대한민국",
        vec![RecommendedMenu {
            available_ingredients: vec![avail("배추김치", None)],
            ..RecommendedMenu::new("김치찌개", "얼큰")
        }],
    );
    let fakes = Fakes::new(out, None);
    fakes.youtube.set_search(|_q, key| {
        assert_eq!(key, "yt-test-key");
        Some((VID.into(), Some("API 검색 제목".into())))
    });
    fakes
        .youtube
        .set_oembed(|_| (Some(true), Some("실제 제목".into())));
    let svc = fakes.services(s.clone());
    let mut ctx = ctx_for(&s, Arc::new(MemoryUsageStore::default()), None);
    let req = MenuRecommendationRequest::default();
    let (o, _) = generate(&svc, &s, &pipeline_items(), &req, None, &mut ctx)
        .await
        .unwrap();
    assert_eq!(
        *fakes.youtube.search_calls.lock().unwrap(),
        vec!["김치찌개 레시피".to_string()]
    );
    let m = &o.menus[0];
    assert_eq!(m.youtube_video_id.as_deref(), Some(VID));
    assert_eq!(
        m.youtube_url,
        Some(format!("https://www.youtube.com/watch?v={VID}"))
    );
    assert_eq!(m.youtube_title.as_deref(), Some("실제 제목"));

    fakes.youtube.set_oembed(|_| (Some(false), None));
    let mut ctx = ctx_for(&s, Arc::new(MemoryUsageStore::default()), None);
    let (o2, _) = generate(&svc, &s, &pipeline_items(), &req, None, &mut ctx)
        .await
        .unwrap();
    assert_eq!(o2.menus[0].youtube_video_id, None);
    assert_eq!(o2.menus[0].youtube_url, None);
}

#[tokio::test]
async fn deepagents_pipeline_setting_runs_fast_pipeline() {
    let s = fast_live_settings(|s| s.ai_menu_pipeline = "deepagents".into());
    let fakes = Fakes::new(fridge_only_output(), None);
    let svc = fakes.services(s.clone());
    let mut ctx = ctx_for(&s, Arc::new(MemoryUsageStore::default()), None);
    let req = MenuRecommendationRequest {
        fridge_only: true,
        ..Default::default()
    };
    let (out, model) = generate(&svc, &s, &pipeline_items(), &req, None, &mut ctx)
        .await
        .unwrap();
    assert_eq!(model, s.openai_bulk_model);
    assert_eq!(out.menus.len(), 1);
    assert_eq!(fakes.openai.calls().len(), 1);
}

// ===========================================================================
// test_phase24_routing_pipeline.py — fast pipeline routing (DeepAgents parts not ported)
// ===========================================================================

fn routing_output(recipe_url: Option<&str>) -> AgentOutput {
    let mut tofu = MissingIngredient::named("두부");
    tofu.category = "FRESH".into();
    output(
        "서울 강남구 역삼동",
        vec![RecommendedMenu {
            recipe_url: recipe_url.map(String::from),
            available_ingredients: vec![
                avail("돼지고기 앞다리살", Some(101)),
                avail("배추김치", Some(102)),
            ],
            missing_ingredients: vec![tofu],
            ..RecommendedMenu::new("돼지고기 김치찌개", "얼큰한 찌개")
        }],
    )
}

fn routing_settings(f: impl FnOnce(&mut Settings)) -> Arc<Settings> {
    settings_with(|s| {
        s.ai_menu_mode = "live".into();
        s.ai_menu_pipeline = "fast".into();
        s.openai_api_key = "sk-test".into();
        s.gemini_api_key = "gm-test".into();
        s.ai_strict_free_tier_guard = true;
        f(s);
    })
}

fn routing_fakes() -> Fakes {
    Fakes::new(
        routing_output(Some("https://www.10000recipe.com/recipe/1")),
        Some((1000, 200, 1200)),
    )
}

fn roles(ctx: &AiUsageContext) -> Vec<(String, String, String, i64)> {
    ctx.records
        .iter()
        .map(|r| {
            (
                r.provider.clone(),
                r.model_name.clone(),
                r.task_role.clone(),
                r.search_calls,
            )
        })
        .collect()
}

fn store(entries: Vec<UsageEntry>) -> Arc<dyn UsageStore> {
    Arc::new(MemoryUsageStore::new(entries))
}

fn entry(provider: &str, model: &str, role: &str, total: i64, search: i64) -> UsageEntry {
    UsageEntry {
        search_calls: search,
        ..UsageEntry::new(provider, model, role, total)
    }
}

async fn run_routing(
    fakes: &Fakes,
    s: &Arc<Settings>,
    store: Arc<dyn UsageStore>,
    pref: Option<&str>,
    req: MenuRecommendationRequest,
) -> (AppResult<(AgentOutput, String)>, AiUsageContext) {
    let svc = fakes.services(s.clone());
    let mut ctx = ctx_for(s, store, pref);
    let r = generate(&svc, s, &pipeline_items(), &req, None, &mut ctx).await;
    (r, ctx)
}

#[tokio::test]
async fn auto_research_on_gemini_grounding_and_synthesis_on_bulk() {
    let s = routing_settings(|_| {});
    let fakes = routing_fakes();
    let req = MenuRecommendationRequest::default();
    let (r, ctx) = run_routing(&fakes, &s, store(vec![]), None, req).await;
    let (out, model) = r.unwrap();
    assert_eq!(model, "gpt-5.6-luna");
    assert_eq!(ctx.synthesis_model.as_deref(), Some("gpt-5.6-luna"));
    let t = |a: &str, b: &str, c: &str, d: i64| (a.to_string(), b.to_string(), c.to_string(), d);
    assert_eq!(
        roles(&ctx),
        vec![
            t(BUCKET_GEMINI_FREE, "gemini-3.8-flash", "RECIPE_RESEARCH", 1),
            t(BUCKET_GEMINI_FREE, "gemini-3.8-flash", "PRICE_RESEARCH", 1),
            t(BUCKET_OPENAI_BULK, "gpt-5.6-luna", "SYNTHESIS", 0),
        ]
    );
    assert_eq!(fakes.openai.models(), vec!["gpt-5.6-luna"]);
    let user = fakes.openai.calls()[0].user.clone();
    assert!(user.contains("웹검색 참고(레시피·영상)"));
    assert!(user.contains("김치찌개 황금레시피"));
    assert!(user.contains("출처 URL: https://www.10000recipe.com/recipe/6873683"));
    let mut prompts = vec![user];
    prompts.extend(fakes.gemini.calls().into_iter().map(|c| c.prompt));
    for p in prompts {
        assert!(!p.contains("GPS") && !p.contains("주변 마트"), "{p}");
    }
    assert_eq!(
        out.menus[0].recipe_url.as_deref(),
        Some("https://www.10000recipe.com/recipe/1")
    );
}

#[tokio::test]
async fn fridge_only_skips_price_research() {
    let s = routing_settings(|_| {});
    let fakes = routing_fakes();
    let mut o = routing_output(Some("https://www.10000recipe.com/recipe/1"));
    o.menus[0].missing_ingredients.clear();
    fakes.openai.set_output(o);
    let req = MenuRecommendationRequest {
        fridge_only: true,
        ..Default::default()
    };
    let (r, ctx) = run_routing(&fakes, &s, store(vec![]), None, req).await;
    r.unwrap();
    let tr: Vec<&str> = ctx.records.iter().map(|r| r.task_role.as_str()).collect();
    assert_eq!(tr, vec!["RECIPE_RESEARCH", "SYNTHESIS"]);
}

#[tokio::test]
async fn search_exhausted_proceeds_without_search_with_notice_and_links() {
    let s = routing_settings(|_| {});
    let fakes = routing_fakes();
    fakes.openai.set_output(routing_output(None));
    let st = store(vec![entry(
        BUCKET_GEMINI_FREE,
        "gemini-3.8-flash",
        "RECIPE_RESEARCH",
        100,
        20,
    )]);
    let (r, _ctx) = run_routing(&fakes, &s, st, None, MenuRecommendationRequest::default()).await;
    let (out, model) = r.unwrap();
    assert!(fakes.gemini.calls().is_empty());
    assert_eq!(model, "gpt-5.6-luna");
    assert!(
        out.fallback_notice
            .as_deref()
            .unwrap_or("")
            .contains("무료 웹검색 한도")
    );
    let m = &out.menus[0];
    assert!(
        m.recipe_url
            .as_deref()
            .unwrap()
            .starts_with("https://www.10000recipe.com/recipe/list.html?q=")
    );
    let online = &m.missing_ingredients[0].online_shopping_options;
    assert!(
        online[0]
            .url
            .as_deref()
            .unwrap()
            .starts_with("https://search.shopping.naver.com/search/all")
    );
}

#[tokio::test]
async fn gemini_free_preference_synthesizes_on_gemini() {
    let s = routing_settings(|_| {});
    let fakes = routing_fakes();
    let req = MenuRecommendationRequest {
        provider_preference: Some("gemini_free".into()),
        ..Default::default()
    };
    let (r, ctx) = run_routing(&fakes, &s, store(vec![]), Some("gemini_free"), req).await;
    assert_eq!(r.unwrap().1, "gemini-3.8-flash");
    assert!(fakes.openai.calls().is_empty());
    let last = fakes.gemini.calls().pop().unwrap();
    assert!(last.schema);
    assert!(!last.search);
    let rec = ctx.records.last().unwrap();
    assert_eq!(rec.task_role, "SYNTHESIS");
    assert_eq!(rec.provider, BUCKET_GEMINI_FREE);
}

#[tokio::test]
async fn gemini_fallback_model_usage_recorded_with_actual_model() {
    let s = routing_settings(|_| {});
    let fakes = routing_fakes();
    *fakes.gemini.model.lock().unwrap() = "gemini-3.5-flash-lite".into();
    let (r, ctx) = run_routing(
        &fakes,
        &s,
        store(vec![]),
        Some("gemini_free"),
        MenuRecommendationRequest::default(),
    )
    .await;
    assert_eq!(r.unwrap().1, "gemini-3.5-flash-lite");
    assert!(ctx.records.iter().all(|r| r.provider == BUCKET_GEMINI_FREE));
    assert!(
        ctx.records
            .iter()
            .all(|r| r.model_name == "gemini-3.5-flash-lite")
    );
}

#[tokio::test]
async fn balanced_premium_uses_gpt6_and_demotes_when_low() {
    let s = routing_settings(|_| {});
    let fakes = routing_fakes();
    let (r, ctx) = run_routing(
        &fakes,
        &s,
        store(vec![]),
        Some("balanced_premium"),
        MenuRecommendationRequest::default(),
    )
    .await;
    assert_eq!(r.unwrap().1, "gpt-6-luna");
    assert_eq!(ctx.records.last().unwrap().provider, BUCKET_OPENAI_PREMIUM);

    let low = store(vec![entry(
        BUCKET_OPENAI_PREMIUM,
        "gpt-6-luna",
        "SYNTHESIS",
        205_000,
        0,
    )]);
    let (r2, ctx2) = run_routing(
        &fakes,
        &s,
        low,
        Some("balanced_premium"),
        MenuRecommendationRequest::default(),
    )
    .await;
    assert_eq!(r2.unwrap().1, "gpt-5.6-luna");
    assert_eq!(ctx2.records.last().unwrap().provider, BUCKET_OPENAI_BULK);
    assert!(
        ctx2.records
            .iter()
            .all(|r| r.provider != BUCKET_OPENAI_PREMIUM)
    );
}

#[tokio::test]
async fn schema_failure_repaired_once_by_premium_then_bulk_when_low() {
    let s = routing_settings(|_| {});
    let fakes = routing_fakes();
    fakes
        .openai
        .push(Err(LlmError::structured("bad", "{broken json")));
    let (r, ctx) = run_routing(
        &fakes,
        &s,
        store(vec![]),
        None,
        MenuRecommendationRequest::default(),
    )
    .await;
    let (_, model) = r.unwrap();
    assert_eq!(fakes.openai.models(), vec!["gpt-5.6-luna", "gpt-6-luna"]);
    assert!(fakes.openai.calls()[1].user.contains("{broken json"));
    let pr: Vec<(String, String)> = ctx
        .records
        .iter()
        .map(|r| (r.provider.clone(), r.task_role.clone()))
        .collect();
    assert_eq!(
        pr[pr.len() - 2..].to_vec(),
        vec![
            (BUCKET_OPENAI_BULK.to_string(), "SYNTHESIS".to_string()),
            (BUCKET_OPENAI_PREMIUM.to_string(), "REPAIR".to_string()),
        ]
    );
    assert_eq!(model, "gpt-5.6-luna");

    fakes.openai.calls.lock().unwrap().clear();
    fakes
        .openai
        .push(Err(LlmError::structured("bad", "{broken")));
    let low = store(vec![entry(
        BUCKET_OPENAI_PREMIUM,
        "gpt-6-luna",
        "REPAIR",
        240_000,
        0,
    )]);
    let (r2, ctx2) = run_routing(&fakes, &s, low, None, MenuRecommendationRequest::default()).await;
    r2.unwrap();
    assert_eq!(fakes.openai.models(), vec!["gpt-5.6-luna", "gpt-5.6-luna"]);
    let last = ctx2.records.last().unwrap();
    assert_eq!(last.task_role, "REPAIR");
    assert_eq!(last.provider, BUCKET_OPENAI_BULK);
}

#[tokio::test]
async fn bulk_exhausted_in_store_falls_back_to_gemini_synthesis() {
    let s = routing_settings(|_| {});
    let fakes = routing_fakes();
    let st = store(vec![entry(
        BUCKET_OPENAI_BULK,
        "gpt-5.6-luna",
        "SYNTHESIS",
        1_850_000,
        0,
    )]);
    let (r, _) = run_routing(&fakes, &s, st, None, MenuRecommendationRequest::default()).await;
    assert_eq!(r.unwrap().1, "gemini-3.8-flash");
    assert!(fakes.openai.calls().is_empty());
}

#[tokio::test]
async fn mid_run_quota_exhaustion_raises_free_quota_429() {
    let s = routing_settings(|_| {});
    let fakes = routing_fakes();
    fakes.openai.push(Err(LlmError::new(
        "RuntimeError",
        "RateLimitError: Error code: 429 - insufficient_quota",
    )));
    *fakes.gemini.synthesis_error.lock().unwrap() =
        Some(LlmError::gemini("Gemini HTTP 429", Some(429), true));
    let (r, ctx) = run_routing(
        &fakes,
        &s,
        store(vec![]),
        None,
        MenuRecommendationRequest::default(),
    )
    .await;
    let err = r.unwrap_err();
    assert_eq!(err.code, "AI_FREE_QUOTA_EXHAUSTED");
    assert_eq!(err.status.as_u16(), 429);
    assert_eq!(err.details["quota_consumed"], false);
    assert!(ctx.records.iter().any(|r| r.provider == BUCKET_OPENAI_BULK));
}

#[tokio::test]
async fn no_synthesis_candidate_raises_free_quota_429() {
    let s = routing_settings(|s| s.gemini_api_key = String::new());
    let fakes = routing_fakes();
    let st = store(vec![entry(
        BUCKET_OPENAI_BULK,
        "gpt-5.6-luna",
        "SYNTHESIS",
        1_900_000,
        0,
    )]);
    let (r, _) = run_routing(&fakes, &s, st, None, MenuRecommendationRequest::default()).await;
    let err = r.unwrap_err();
    assert_eq!(err.code, "AI_FREE_QUOTA_EXHAUSTED");
    assert_eq!(err.details["exhausted_buckets"], json!(["openai_bulk"]));
    assert!(fakes.openai.calls().is_empty());
}

#[tokio::test]
async fn gemini_only_configuration_runs_without_openai() {
    let s = routing_settings(|s| s.openai_api_key = String::new());
    let fakes = routing_fakes();
    let (r, _) = run_routing(
        &fakes,
        &s,
        store(vec![]),
        None,
        MenuRecommendationRequest::default(),
    )
    .await;
    assert_eq!(r.unwrap().1, "gemini-3.8-flash");
    assert!(fakes.openai.calls().is_empty());
}

#[tokio::test]
async fn non_quota_llm_errors_are_classified() {
    // _classify_ai_exception: 인증 오류는 즉시 502 AI_AUTH_ERROR (다음 버킷 시도 없음)
    let s = routing_settings(|s| s.gemini_api_key = String::new());
    let fakes = routing_fakes();
    fakes.openai.push(Err(LlmError::new(
        "OpenAIAuthenticationError",
        "Error code: 401 - Incorrect API key provided: sk-abcdefghijkl",
    )));
    let (r, _) = run_routing(
        &fakes,
        &s,
        store(vec![]),
        None,
        MenuRecommendationRequest::default(),
    )
    .await;
    let err = r.unwrap_err();
    assert_eq!(err.code, "AI_AUTH_ERROR");
    assert_eq!(err.status.as_u16(), 502);
    assert_eq!(err.details["stage"], "synthesis:gpt-5.6-luna");
    assert_eq!(err.details["error_type"], "OpenAIAuthenticationError");
    let hint = err.details["hint"].as_str().unwrap();
    assert!(hint.contains("[REDACTED]") && !hint.contains("sk-abcdefghijkl"));
    assert_eq!(fakes.openai.calls().len(), 1);

    let fakes = routing_fakes();
    for _ in 0..3 {
        fakes
            .openai
            .push(Err(LlmError::new("ReadTimeout", "Request timed out.")));
    }
    let (r, _) = run_routing(
        &fakes,
        &s,
        store(vec![]),
        None,
        MenuRecommendationRequest::default(),
    )
    .await;
    let err = r.unwrap_err();
    assert_eq!(err.code, "AI_TIMEOUT");
    assert_eq!(err.status.as_u16(), 504);
}

#[test]
fn no_search_links() {
    let out = apply_no_search_links(routing_output(None), false);
    assert_eq!(out.menus[0].recipe_source, "만개의레시피 검색");
    assert!(
        out.menus[0].missing_ingredients[0]
            .online_shopping_options
            .is_empty()
    );
    let out = apply_no_search_links(routing_output(None), true);
    assert_eq!(
        out.menus[0].missing_ingredients[0].online_shopping_options[0]
            .url
            .as_deref(),
        Some("https://search.shopping.naver.com/search/all?query=%EB%91%90%EB%B6%80")
    );
}

// ===========================================================================
// 네이버 쇼핑 검색 API 연동
// ===========================================================================

fn naver_settings(f: impl FnOnce(&mut Settings)) -> Arc<Settings> {
    routing_settings(|s| {
        s.naver_client_id = "naver-id".into();
        s.naver_client_secret = "naver-secret".into();
        f(s);
    })
}

fn naver_mall_items(_q: &str) -> Result<Vec<fridge_server::ai::shopping::ShopItem>, String> {
    Ok(vec![
        shop_item("<b>국산콩</b> 찌개두부 300g", "컬리", 2690),
        shop_item("국산콩 찌개두부 300g", "쿠팡", 1980),
        shop_item("국산콩 찌개두부 300g 2입", "쿠팡", 3500), // 같은 몰의 덜 관련된 상품
        shop_item("국산콩 찌개두부 300g", "SSG.COM", 2480),
    ])
}

#[tokio::test]
async fn naver_shopping_replaces_prices_with_real_mall_prices_and_skips_price_research() {
    let s = naver_settings(|_| {});
    let fakes = routing_fakes();
    // LLM 이 정한 비교 규격이 검색어가 되고, LLM 가격은 실제 값으로 교체된다
    let mut o = routing_output(Some("https://www.10000recipe.com/recipe/1"));
    o.menus[0].missing_ingredients[0].online_shopping_options =
        vec![price("AI추정몰", "국산콩 찌개두부 300g", 999, None)];
    o.menus[0].estimated_missing_cost_online_krw = Some(999);
    fakes.openai.set_output(o);
    fakes.shopping.set(naver_mall_items);
    let (r, ctx) = run_routing(
        &fakes,
        &s,
        store(vec![]),
        None,
        MenuRecommendationRequest::default(),
    )
    .await;
    let (out, _) = r.unwrap();

    assert_eq!(fakes.shopping.queries(), vec!["국산콩 찌개두부 300g"]);
    let tr: Vec<&str> = ctx.records.iter().map(|r| r.task_role.as_str()).collect();
    assert!(!tr.contains(&"PRICE_RESEARCH"), "{tr:?}");
    let m = &out.menus[0];
    let opts = &m.missing_ingredients[0].online_shopping_options;
    assert_eq!(
        opts.iter()
            .map(|o| o.store_name.as_str())
            .collect::<Vec<_>>(),
        vec!["쿠팡", "SSG.COM", "컬리"]
    );
    assert_eq!(opts[0].product_name, "국산콩 찌개두부 300g");
    assert_eq!(opts[0].price_display, "1,980원");
    assert_eq!(opts[0].note.as_deref(), Some("네이버 쇼핑 검색 기준"));
    assert!(opts[0].url.as_deref().unwrap().starts_with("https://"));
    // 합계는 LLM 추정(999)이 아니라 실제 최저가
    assert_eq!(m.estimated_missing_cost_online_krw, Some(1980));
    assert_eq!(out.fallback_notice, None);
}

#[tokio::test]
async fn naver_shopping_failure_keeps_llm_prices_with_notice() {
    let s = naver_settings(|_| {});
    let fakes = routing_fakes();
    let mut o = routing_output(Some("https://www.10000recipe.com/recipe/1"));
    o.menus[0].missing_ingredients[0].online_shopping_options =
        vec![price("쿠팡", "두부 300g", 2100, None)];
    fakes.openai.set_output(o);
    fakes
        .shopping
        .set(|_| Err("naver shopping search HTTP 429".into()));
    let (r, _) = run_routing(
        &fakes,
        &s,
        store(vec![]),
        None,
        MenuRecommendationRequest::default(),
    )
    .await;
    let (out, _) = r.unwrap();
    let opts = &out.menus[0].missing_ingredients[0].online_shopping_options;
    assert_eq!(opts.len(), 1);
    assert_eq!(opts[0].store_name, "쿠팡");
    assert_eq!(out.menus[0].estimated_missing_cost_online_krw, Some(2100));
    assert!(
        out.fallback_notice
            .as_deref()
            .unwrap()
            .contains("실시간 쇼핑몰 가격 조회에 실패")
    );
}

#[tokio::test]
async fn naver_shopping_not_called_when_disabled_or_fridge_only() {
    // 키 미설정: 기존대로 Gemini 가격 웹검색 사용
    let s = routing_settings(|_| {});
    let fakes = routing_fakes();
    fakes.shopping.set(naver_mall_items);
    let (r, ctx) = run_routing(
        &fakes,
        &s,
        store(vec![]),
        None,
        MenuRecommendationRequest::default(),
    )
    .await;
    r.unwrap();
    assert!(fakes.shopping.queries().is_empty());
    assert!(ctx.records.iter().any(|r| r.task_role == "PRICE_RESEARCH"));

    // 냉장고 재료 전용: 조회 안 함
    let s = naver_settings(|_| {});
    let fakes = routing_fakes();
    let mut o = routing_output(Some("https://www.10000recipe.com/recipe/1"));
    o.menus[0].missing_ingredients.clear();
    fakes.openai.set_output(o);
    fakes.shopping.set(naver_mall_items);
    let req = MenuRecommendationRequest {
        fridge_only: true,
        ..Default::default()
    };
    let (r, _) = run_routing(&fakes, &s, store(vec![]), None, req).await;
    r.unwrap();
    assert!(fakes.shopping.queries().is_empty());
}

#[tokio::test]
async fn naver_shopping_http_client_sends_auth_headers_and_parses_items() {
    use fridge_server::ai::shopping::{HttpNaverShopping, ShoppingSearchApi};
    let server = MockServer::start(|req, _n| {
        if req
            .headers
            .get("x-naver-client-id")
            .map(|v| v.to_str().unwrap())
            != Some("naver-id")
        {
            return Some((401, "application/json", r#"{"errorCode":"024"}"#.into()));
        }
        Some((
            200,
            "application/json",
            json!({"items": [
                {"title": "<b>대파</b> 1단", "link": "https://smartstore.naver.com/x/1",
                 "lprice": "2690", "hprice": "", "mallName": "네이버쇼핑몰A", "productType": "2"},
                {"title": "대파 1단", "link": "https://www.coupang.com/vp/products/1",
                 "lprice": "2980", "mallName": "쿠팡", "productType": "3"}
            ]})
            .to_string(),
        ))
    })
    .await;
    let s = settings_with(|s| {
        s.naver_client_id = "naver-id".into();
        s.naver_client_secret = "naver-secret".into();
        s.naver_shopping_url = format!("{}/v1/search/shop.json", server.base);
        s.naver_shopping_display = 30;
    });
    let api = HttpNaverShopping { http: local_http() };
    let items = api.search(&s, "대파 1단").await.unwrap();
    assert_eq!(items.len(), 2);
    assert_eq!(items[0].lprice, Some(2690));
    assert_eq!(items[0].mall_name, "네이버쇼핑몰A");
    assert_eq!(items[1].product_type, Some(3));
    let req = &server.requests()[0];
    assert_eq!(req.path, "/v1/search/shop.json");
    assert_eq!(req.query_param("query").as_deref(), Some("대파 1단"));
    assert_eq!(req.query_param("display").as_deref(), Some("30"));
    assert_eq!(req.query_param("sort").as_deref(), Some("sim"));
    assert_eq!(
        req.query_param("exclude").as_deref(),
        Some("used:rental:cbshop")
    );
    assert_eq!(req.headers["x-naver-client-secret"], "naver-secret");

    // 인증 실패: 오류 메시지에 키가 들어가지 않는다
    let bad = settings_with(|x| {
        x.naver_client_id = "wrong-id".into();
        x.naver_client_secret = "naver-secret".into();
        x.naver_shopping_url = format!("{}/v1/search/shop.json", server.base);
    });
    let err = api.search(&bad, "대파").await.unwrap_err();
    assert_eq!(err, "naver shopping search HTTP 401");
    assert!(!err.contains("secret") && !err.contains("wrong-id"));
}
