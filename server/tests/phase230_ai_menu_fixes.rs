//! Phase 230: Phase 228 규칙(맞지 않는 "보유 재료" 옮기기·https 만 허용)이 만든 부작용 고치기.
//! (A) LLM 이 실제 냉장고 품목을 가리킨 재료는 분명히 다른 재료일 때만 부족 재료로 옮긴다.
//! (B) 수식어·양이 붙었거나 여러 개를 한 줄에 적은 기본 양념을 알아본다.
//! (C) 레시피 주소의 http 는 https 로 바꾼다(가격 후보 주소는 계속 버린다).
//! (D) 옮긴 부족 재료에는 쇼핑 검색 링크를 넣는다(가격이 없어 합계는 그대로).
//! 워커 쪽 같은 테스트: `legacy/fastapi-server/tests/test_phase230_worker.py`.

mod ai_support;
mod common;

use ai_support::FakeYoutube;
use fridge_server::ai::agent::*;
use fridge_server::ai::ingredient_match;
use fridge_server::ai::menu_history::excluded_hit;
use fridge_server::ai::schema::{
    AgentOutput, AvailableIngredient, MissingIngredient, PriceOption, RecommendedMenu,
};
use fridge_server::config::Settings;

const VIDEO_ID: &str = "AbCdEfGhI_-";
const LINK_NOTE: &str = "실시간 검색 없이 제공된 검색 링크";

fn row(id: i64, name: &str) -> InventoryRow {
    InventoryRow {
        id,
        name: name.into(),
        category: "FRESH".into(),
        quantity: 1.0,
        unit: "개".into(),
        days_until_expiry: Some(5),
        ..Default::default()
    }
}

fn inventory() -> Vec<InventoryRow> {
    vec![
        row(1, "두부"),
        row(2, "조선무"),
        row(3, "고등어"),
        row(4, "순두부"),
        row(5, "바나나맛우유"),
    ]
}

fn owned(name: &str, id: Option<i64>, amount: &str) -> AvailableIngredient {
    AvailableIngredient {
        required_amount: amount.into(),
        matched_item_id: id,
        ..AvailableIngredient::named(name)
    }
}

fn priced(name: &str, krw: i64, url: Option<&str>) -> MissingIngredient {
    MissingIngredient {
        nearby_mart_options: vec![PriceOption {
            channel: "NEARBY_MART".into(),
            store_name: "가게".into(),
            product_name: "상품".into(),
            price_krw: Some(krw),
            price_display: format!("{krw}원"),
            distance_or_delivery: None,
            url: url.map(String::from),
            note: None,
        }],
        ..MissingIngredient::named(name)
    }
}

fn output(menu: RecommendedMenu) -> AgentOutput {
    AgentOutput {
        menus: vec![menu],
        ..Default::default()
    }
}

async fn verify_with(
    out: &AgentOutput,
    inv: &[InventoryRow],
    fridge_only: bool,
    excluded: &[String],
) -> AgentOutput {
    let settings = Settings::for_tests();
    let yt = FakeYoutube::default();
    verify_and_match_output(
        &settings,
        out,
        inv,
        "서울",
        VerifyOptions {
            exclude_ingredients: excluded,
            selected_item_ids: &[],
            fridge_only,
            prioritize_expiring: false,
            verify_youtube: false,
            youtube: &yt,
        },
    )
    .await
}

async fn verify(out: &AgentOutput) -> RecommendedMenu {
    verify_with(out, &inventory(), false, &[]).await.menus[0].clone()
}

fn owned_pairs(menu: &RecommendedMenu) -> Vec<(&str, Option<i64>)> {
    menu.available_ingredients
        .iter()
        .map(|a| (a.name.as_str(), a.matched_item_id))
        .collect()
}

fn missing_names(menu: &RecommendedMenu) -> Vec<&str> {
    menu.missing_ingredients
        .iter()
        .map(|m| m.name.as_str())
        .collect()
}

// ===========================================================================
// A. 실제 품목을 가리킨 재료
// ===========================================================================

#[test]
fn llm_id_denied_table() {
    for (required, inv) in [("무", "조선무"), ("생선", "고등어"), ("밥", "쌀")] {
        assert!(!ingredient_match::compatible_for_llm_id(required, inv));
        assert!(
            !ingredient_match::llm_id_denied(required, inv),
            "{required} {inv}"
        );
    }
    // 금지 쌍 · 맛 표현 · 가공품 · 빈 이름
    for (required, inv) in [
        ("두부", "순두부"),
        ("우유", "바나나맛우유"),
        ("우유", "딸기 우유"),
        ("", "두부"),
    ] {
        assert!(
            ingredient_match::llm_id_denied(required, inv),
            "{required} {inv}"
        );
    }
}

#[tokio::test]
async fn valid_id_not_denied_stays_owned_unlinked() {
    let out = output(RecommendedMenu {
        available_ingredients: vec![
            owned("두부", Some(1), "1모"),
            owned("무", Some(2), "1/2개"),
            owned("생선", Some(3), "1마리"),
        ],
        ..RecommendedMenu::new("무조림", "요약")
    });
    let menu = verify(&out).await;
    assert_eq!(
        owned_pairs(&menu),
        [("두부", Some(1)), ("무", None), ("생선", None)]
    );
    let unlinked = &menu.available_ingredients[1];
    assert_eq!(unlinked.required_amount, "1/2개");
    assert!(unlinked.fridge_quantity.is_none() && unlinked.days_until_expiry.is_none());
    assert!(menu.missing_ingredients.is_empty() && menu.pantry_seasonings.is_empty());
    // 저장 전 자체 검증을 통과한다
    assert!(AgentOutput::from_json_str(&output(menu).to_json_string()).is_ok());
}

#[tokio::test]
async fn valid_id_staple_also_stays_owned() {
    // 실제 품목을 가리킨 기본 양념(`소금` → 조선무)도 금지 쌍이 아니면 보유로 둔다
    let out = output(RecommendedMenu {
        available_ingredients: vec![owned("소금", Some(2), "적당량")],
        ..RecommendedMenu::new("무국", "요약")
    });
    let menu = verify(&out).await;
    assert_eq!(owned_pairs(&menu), [("소금", None)]);
    assert!(menu.pantry_seasonings.is_empty() && menu.missing_ingredients.is_empty());
}

#[tokio::test]
async fn null_id_non_staple_still_moves_to_missing() {
    let out = output(RecommendedMenu {
        available_ingredients: vec![owned("두부", Some(1), "1모"), owned("무", None, "1/2개")],
        ..RecommendedMenu::new("무조림", "요약")
    });
    let menu = verify(&out).await;
    assert_eq!(owned_pairs(&menu), [("두부", Some(1))]);
    assert_eq!(missing_names(&menu), ["무"]);
}

#[tokio::test]
async fn unknown_id_moves_to_missing() {
    let out = output(RecommendedMenu {
        available_ingredients: vec![
            owned("두부", Some(1), "1모"),
            owned("무", Some(999), "1/2개"),
        ],
        ..RecommendedMenu::new("무조림", "요약")
    });
    let menu = verify(&out).await;
    assert_eq!(owned_pairs(&menu), [("두부", Some(1))]);
    assert_eq!(missing_names(&menu), ["무"]);
}

#[tokio::test]
async fn denied_pair_moves_to_missing() {
    let out = output(RecommendedMenu {
        available_ingredients: vec![
            owned("고등어", Some(3), "1마리"),
            // 금지 쌍(`두부` ≠ `순두부`) · 맛 표현(`바나나맛우유`)
            owned("두부", Some(4), "1모"),
            owned("우유", Some(5), "200ml"),
        ],
        ..RecommendedMenu::new("우유푸딩", "요약")
    });
    let menu = verify(&out).await;
    // `두부`는 이름으로 1번 품목에 맞는다(품목 번호가 틀렸을 뿐)
    assert_eq!(owned_pairs(&menu), [("고등어", Some(3)), ("두부", Some(1))]);
    assert_eq!(missing_names(&menu), ["우유"]);

    let inv = [row(4, "순두부")];
    let out = output(RecommendedMenu {
        available_ingredients: vec![
            owned("순두부", Some(4), "적당량"),
            owned("두부", Some(4), "적당량"),
        ],
        ..RecommendedMenu::new("순두부찌개", "요약")
    });
    let menu = verify_with(&out, &inv, false, &[]).await.menus[0].clone();
    assert_eq!(owned_pairs(&menu), [("순두부", Some(4))]);
    assert_eq!(missing_names(&menu), ["두부"]);
}

#[tokio::test]
async fn fridge_only_valid_id_not_denied_is_still_a_violation() {
    let out = output(RecommendedMenu {
        available_ingredients: vec![owned("두부", Some(1), "1모"), owned("무", Some(2), "1/2개")],
        ..RecommendedMenu::new("무조림", "요약")
    });
    let v = verify_with(&out, &inventory(), true, &[]).await;
    assert!(v.menus.is_empty());
}

// ===========================================================================
// B. 수식어·양이 붙은 기본 양념
// ===========================================================================

#[test]
fn match_pantry_staples_table() {
    let some = |name: &str| match_pantry_staples(name).unwrap_or_default();
    assert_eq!(some("소금 약간"), ["소금"]);
    assert_eq!(some("식용유 약간"), ["식용유"]);
    assert_eq!(some("후추 약간"), ["후추"]);
    assert_eq!(some("소금 1/2큰술"), ["소금"]);
    assert_eq!(some("물 500ml"), ["물"]);
    assert_eq!(some("소금, 후추"), ["소금", "후추"]);
    assert_eq!(some("소금·후춧가루 / 꽃소금 약간"), ["소금", "후추"]);
    assert_eq!(some("마늘(다진마늘)"), ["마늘(다진마늘)"]);
    for name in ["소금, 삼겹살", "삼겹살", "소금빵", ", /", ""] {
        assert_eq!(match_pantry_staples(name), None, "{name}");
    }
    // 물은 기본 양념 표에 있어 따로 다루지 않는다
    assert_eq!(match_pantry_staple(Some("물")), Some("물"));
}

#[tokio::test]
async fn qualified_staple_moves_to_pantry() {
    let out = output(RecommendedMenu {
        available_ingredients: vec![
            owned("두부", Some(1), "1모"),
            owned("소금 약간", None, "적당량"),
            owned("식용유 약간", Some(999), "적당량"),
        ],
        ..RecommendedMenu::new("두부구이", "요약")
    });
    let menu = verify(&out).await;
    assert_eq!(owned_pairs(&menu), [("두부", Some(1))]);
    assert_eq!(menu.pantry_seasonings, ["소금", "식용유"]);
    assert!(menu.missing_ingredients.is_empty());
}

#[tokio::test]
async fn listed_staples_all_move_to_pantry() {
    let out = output(RecommendedMenu {
        available_ingredients: vec![
            owned("두부", Some(1), "1모"),
            owned("소금, 후추", None, "적당량"),
        ],
        pantry_seasonings: vec!["후추".into()],
        ..RecommendedMenu::new("두부구이", "요약")
    });
    let menu = verify(&out).await;
    assert_eq!(menu.pantry_seasonings, ["소금", "후추"]);
    assert!(menu.missing_ingredients.is_empty());
}

#[tokio::test]
async fn partly_staple_entry_moves_to_missing_as_one() {
    let out = output(RecommendedMenu {
        available_ingredients: vec![
            owned("두부", Some(1), "1모"),
            owned("소금, 삼겹살", None, "약간"),
        ],
        ..RecommendedMenu::new("두부구이", "요약")
    });
    let menu = verify(&out).await;
    assert!(menu.pantry_seasonings.is_empty());
    assert_eq!(missing_names(&menu), ["소금, 삼겹살"]);
    assert_eq!(menu.missing_ingredients[0].required_amount, "약간");
}

#[tokio::test]
async fn water_with_amount_is_a_staple_not_missing() {
    let out = output(RecommendedMenu {
        available_ingredients: vec![
            owned("두부", Some(1), "1모"),
            owned("물 500ml", None, "적당량"),
        ],
        ..RecommendedMenu::new("두부국", "요약")
    });
    let menu = verify(&out).await;
    assert_eq!(menu.pantry_seasonings, ["물"]);
    assert!(menu.missing_ingredients.is_empty());
    assert_eq!(owned_pairs(&menu), [("두부", Some(1))]);
}

#[tokio::test]
async fn qualified_staple_stays_visible_to_the_avoid_check() {
    let inv = inventory();
    let out = output(RecommendedMenu {
        available_ingredients: vec![
            owned("두부", Some(1), "1모"),
            owned("소금, 후추 약간", None, "적당량"),
        ],
        ..RecommendedMenu::new("두부구이", "요약")
    });
    let excluded = vec!["후추".to_string()];
    let v = verify_with(&out, &inv, false, &excluded).await;
    assert_eq!(excluded_hit(&v.menus[0], &inv, &excluded), Some("후추"));
}

// ===========================================================================
// C. 레시피 주소의 http
// ===========================================================================

#[test]
fn sanitize_recipe_url_upgrades_http() {
    let clean = |url: &str| sanitize_recipe_url(Some(url));
    assert_eq!(
        clean(" http://www.10000recipe.com/recipe/1?a=b#c ").as_deref(),
        Some("https://www.10000recipe.com/recipe/1?a=b#c")
    );
    assert_eq!(
        clean("HTTP://example.com/a").as_deref(),
        Some("https://example.com/a")
    );
    assert_eq!(
        clean("https://example.com/a").as_deref(),
        Some("https://example.com/a")
    );
    assert_eq!(
        clean("HTTPS://example.com/a").as_deref(),
        Some("HTTPS://example.com/a")
    );
    for bad in [
        "http://",
        "http:/example.com",
        "javascript:alert(1)",
        "ftp://a.b/c",
        "",
    ] {
        assert_eq!(clean(bad), None, "{bad}");
    }
    assert_eq!(sanitize_recipe_url(None), None);
    // 바꾼 주소가 상한(500자)을 넘으면 버린다
    let fits = format!("http://example.com/{}", "a".repeat(480));
    assert_eq!(fits.len(), 499);
    assert_eq!(clean(&fits), Some(format!("https{}", &fits[4..])));
    assert_eq!(clean(&format!("{fits}a")), None);
    // 가격 후보·검색 출처 주소는 그대로 https 만
    assert_eq!(sanitize_url(Some("http://example.com/a")), None);
}

#[tokio::test]
async fn http_recipe_url_is_upgraded_and_price_url_still_dropped() {
    let out = output(RecommendedMenu {
        recipe_url: Some("http://www.10000recipe.com/recipe/1".into()),
        available_ingredients: vec![owned("두부", Some(1), "1모")],
        missing_ingredients: vec![priced("양파", 1500, Some("http://shop.example.com/onion"))],
        ..RecommendedMenu::new("두부조림", "요약")
    });
    let menu = verify(&out).await;
    assert_eq!(
        menu.recipe_url.as_deref(),
        Some("https://www.10000recipe.com/recipe/1")
    );
    let option = &menu.missing_ingredients[0].nearby_mart_options[0];
    assert_eq!(option.url, None);
    assert_eq!(option.price_krw, Some(1500));
}

#[tokio::test]
async fn http_youtube_recipe_url_still_yields_the_video() {
    let mut settings = Settings::for_tests();
    settings.ai_menu_youtube_verify_enabled = true;
    let yt = FakeYoutube::default();
    yt.set_oembed(|_| (Some(true), Some("영상 제목".into())));
    let out = output(RecommendedMenu {
        recipe_url: Some(format!("http://www.youtube.com/watch?v={VIDEO_ID}")),
        available_ingredients: vec![owned("두부", Some(1), "1모")],
        ..RecommendedMenu::new("두부조림", "요약")
    });
    let v = verify_and_match_output(
        &settings,
        &out,
        &inventory(),
        "서울",
        VerifyOptions {
            exclude_ingredients: &[],
            selected_item_ids: &[],
            fridge_only: false,
            prioritize_expiring: false,
            verify_youtube: true,
            youtube: &yt,
        },
    )
    .await;
    let menu = &v.menus[0];
    let watch = format!("https://www.youtube.com/watch?v={VIDEO_ID}");
    assert_eq!(menu.youtube_video_id.as_deref(), Some(VIDEO_ID));
    assert_eq!(menu.youtube_url.as_deref(), Some(watch.as_str()));
    assert_eq!(menu.recipe_url.as_deref(), Some(watch.as_str()));
}

// ===========================================================================
// D. 옮긴 부족 재료의 검색 링크
// ===========================================================================

#[tokio::test]
async fn moved_entry_gets_search_link_and_llm_entries_are_untouched() {
    let out = output(RecommendedMenu {
        available_ingredients: vec![owned("두부", Some(1), "1모"), owned("대파", None, "1대")],
        missing_ingredients: vec![priced("양파", 1500, None), MissingIngredient::named("버섯")],
        ..RecommendedMenu::new("두부찌개", "요약")
    });
    let menu = verify(&out).await;
    assert_eq!(missing_names(&menu), ["양파", "버섯", "대파"]);
    let moved = &menu.missing_ingredients[2];
    assert!(moved.nearby_mart_options.is_empty());
    assert_eq!(moved.online_shopping_options.len(), 1);
    let link = &moved.online_shopping_options[0];
    assert_eq!(link.channel, "ONLINE_SHOPPING");
    assert_eq!(link.store_name, "네이버쇼핑");
    assert_eq!(link.product_name, "대파");
    assert_eq!(link.price_krw, None);
    assert_eq!(link.price_display, "검색 결과에서 확인");
    assert_eq!(
        link.url.as_deref(),
        Some("https://search.shopping.naver.com/search/all?query=%EB%8C%80%ED%8C%8C")
    );
    assert_eq!(link.note.as_deref(), Some(LINK_NOTE));
    // LLM 이 준 부족 재료는 그대로(가격 없는 `버섯`에 링크를 넣지 않는다)
    assert!(
        menu.missing_ingredients[1]
            .online_shopping_options
            .is_empty()
    );
    assert_eq!(menu.missing_ingredients[0].nearby_mart_options.len(), 1);
    // 링크에는 가격이 없어 합계는 그대로(추가 가격 조사도 없다)
    assert_eq!(menu.estimated_missing_cost_nearby_krw, Some(1500));
    assert_eq!(menu.estimated_missing_cost_online_krw, None);
    assert!(AgentOutput::from_json_str(&output(menu).to_json_string()).is_ok());
}

#[tokio::test]
async fn moved_search_link_matches_the_no_search_fill() {
    // 검색 없이 채우는 링크(`apply_no_search_links`)와 같은 값이라 두 번 넣지 않는다
    let out = output(RecommendedMenu {
        available_ingredients: vec![owned("두부", Some(1), "1모"), owned("대파", None, "1대")],
        missing_ingredients: vec![MissingIngredient::named("버섯")],
        ..RecommendedMenu::new("두부찌개", "요약")
    });
    let verified = verify_with(&out, &inventory(), false, &[]).await;
    let moved_link = verified.menus[0].missing_ingredients[1].online_shopping_options[0].clone();
    let filled = apply_no_search_links(verified, true);
    let missing = &filled.menus[0].missing_ingredients;
    assert_eq!(missing[1].online_shopping_options.len(), 1);
    assert_eq!(missing[0].online_shopping_options.len(), 1);
    let llm_link = &missing[0].online_shopping_options[0];
    assert_eq!(
        (llm_link.store_name.as_str(), llm_link.note.as_deref()),
        (moved_link.store_name.as_str(), moved_link.note.as_deref())
    );
}

// ===========================================================================
// Phase 231: 양·온도·정도 낱말이 붙은 기본 양념 (워커 쪽 같은 테스트: test_phase231_worker.py)
// ===========================================================================

#[test]
fn phase231_qualified_staples_are_recognised() {
    let cases: [(&str, &[&str]); 15] = [
        ("뜨거운 물", &["물"]),
        ("끓는 물", &["물"]),
        ("찬물", &["물"]),
        ("소금 한 꼬집", &["소금"]),
        ("후추 톡톡", &["후추"]),
        ("식용유 적당량", &["식용유"]),
        ("간장 1/2 큰술", &["간장"]),
        ("소금·후추 약간씩", &["소금", "후추"]),
        ("온수", &["물"]),
        ("냉수", &["물"]),
        ("끓는물", &["물"]),
        ("물 2 컵", &["물"]),
        ("미지근한 물 500ML", &["물"]),
        ("다진 마늘 1 큰술", &["마늘(다진마늘)"]),
        ("소금 0.5 작은술", &["소금"]),
    ];
    for (name, want) in cases {
        assert_eq!(match_pantry_staples(name).as_deref(), Some(want), "{name}");
    }
}

#[test]
fn phase231_no_false_positive_staples() {
    for name in [
        "간장게장",
        "간장 게장",
        "소금빵",
        "물만두",
        "물김치",
        "소금물",
        "깨소금",
        "설탕당근",
        "참기름 두른 김",
        "고추장 삼겹살",
        "마늘쫑",
        "마늘 바게트",
        "된장찌개",
        "소금, 삼겹살",
        "물, 라면",
        "닭 1/2마리",
        "간장 치킨",
        "버터 한 조각",
        "소금 후추",
        "한 꼬집",
        "뜨거운",
        "뜨거운 찬",
        "간장 1 게장",
    ] {
        assert_eq!(match_pantry_staples(name), None, "{name}");
    }
    // 버터는 기본 양념이 아니다
    assert_eq!(match_pantry_staple(Some("버터")), None);
}
