//! Phase 146: 매칭 오판 수정(낱말·끝·앞 일치), 부족→보유 재매칭 보수화(85 이상·필요량·합계),
//! 공유 매칭 표(`ingredient_rules.json`)와 Python 워커 사본 동일성.

mod ai_support;
mod common;

use ai_support::FakeYoutube;
use fridge_server::ai::agent::*;
use fridge_server::ai::ingredient_match::{INGREDIENT_RULES_JSON, avoid_hit, match_score};
use fridge_server::ai::schema::{
    AgentOutput, AvailableIngredient, MissingIngredient, RecommendedMenu,
};
use fridge_server::config::Settings;

fn row(id: i64, name: &str, quantity: f64, unit: &str, days: Option<i64>) -> InventoryRow {
    InventoryRow {
        id,
        name: name.into(),
        category: "FRESH".into(),
        quantity,
        unit: unit.into(),
        days_until_expiry: days,
        ..Default::default()
    }
}

/// Phase 263: 가격 정보를 없앴다 — 셋째·넷째 인자(예전의 마트·온라인 가격)는 쓰지 않는다.
fn missing(
    name: &str,
    amount: &str,
    _nearby: Option<i64>,
    _online: Option<i64>,
) -> MissingIngredient {
    MissingIngredient {
        required_amount: amount.into(),
        ..MissingIngredient::named(name)
    }
}

/// Phase 263: 예상 비용은 언제나 `null`, 가격 후보는 언제나 빈 목록.
fn assert_no_costs(menu: &RecommendedMenu) {
    let v = serde_json::to_value(menu).unwrap();
    assert!(v["estimated_missing_cost_nearby_krw"].is_null(), "{v}");
    assert!(v["estimated_missing_cost_online_krw"].is_null(), "{v}");
    for miss in v["missing_ingredients"].as_array().unwrap() {
        assert_eq!(miss["nearby_mart_options"], serde_json::json!([]), "{v}");
        assert_eq!(
            miss["online_shopping_options"],
            serde_json::json!([]),
            "{v}"
        );
    }
}

async fn verify(out: &AgentOutput, inv: &[InventoryRow]) -> AgentOutput {
    let settings = Settings::for_tests();
    let yt = FakeYoutube::default();
    verify_and_match_output(
        &settings,
        out,
        inv,
        VerifyOptions {
            exclude_ingredients: &[],
            selected_item_ids: &[],
            fridge_only: false,
            prioritize_expiring: false,
            verify_youtube: false,
            youtube: &yt,
        },
    )
    .await
}

fn names(list: &[MissingIngredient]) -> Vec<&str> {
    list.iter().map(|m| m.name.as_str()).collect()
}

fn owned_ids(list: &[AvailableIngredient]) -> Vec<Option<i64>> {
    list.iter().map(|a| a.matched_item_id).collect()
}

// ===========================================================================
// 1. 매칭 표 (Rust·Python 동일)
// ===========================================================================

#[test]
fn shared_rules_json_matches_python_copy() {
    let python = std::fs::read_to_string(
        std::path::Path::new(env!("CARGO_MANIFEST_DIR"))
            .join("../legacy/fastapi-server/app/services/ingredient_rules.json"),
    )
    .unwrap();
    let a: serde_json::Value = serde_json::from_str(INGREDIENT_RULES_JSON).unwrap();
    let b: serde_json::Value = serde_json::from_str(&python).unwrap();
    assert_eq!(a, b);
    assert_eq!(BASIC_PANTRY_STAPLES.len(), 16);
    assert_eq!(match_pantry_staple(Some("미림")), Some("맛술"));
}

// ===========================================================================
// 2. 매칭 오판 (코드 검토 표)
// ===========================================================================

#[test]
fn reviewed_false_positives_do_not_match() {
    let cases = [
        ("딸기", "딸기 우유"),
        ("사과", "사과 주스"),
        ("우유", "우유 식빵"),
        ("레몬", "레몬 즙"),
        ("토마토", "토마토 소스"),
        ("소고기", "소고기 다시다"),
        ("배추", "양배추"),
        ("양배추", "배추"),
        ("버터", "땅콩버터"),
        ("우유", "바나나우유"),
        ("우유", "초코우유"),
        ("크림", "아이스크림"),
        ("계란", "구운계란"),
        ("간장", "간장게장"),
        ("계란", "계란말이"),
        ("김치", "김치찌개"),
        ("두부", "두부조림"),
        ("치즈", "치즈케이크"),
        ("버터", "버터쿠키"),
        ("새우", "새우깡"),
    ];
    for (req, inv) in cases {
        assert_eq!(match_score(req, inv), None, "{req} vs {inv}");
    }
    let kept = [
        ("두부", "부침두부"),
        ("고추", "청양고추"),
        ("계란", "유정란 계란 15구"),
        ("치즈", "치즈 슬라이스"),
        ("당근", "당근채"),
    ];
    for (req, inv) in kept {
        assert!(match_score(req, inv).is_some(), "{req} vs {inv}");
    }
}

#[test]
fn avoid_ingredients_still_cover_made_from_products() {
    assert!(avoid_hit("땅콩", "땅콩버터"));
    assert!(avoid_hit("우유", "바나나우유"));
    assert!(!avoid_hit("파", "양파"));
}

// ===========================================================================
// 3. 부족 → 보유 재매칭
// ===========================================================================

#[test]
fn amount_parsing_and_stock_check() {
    assert_eq!(parse_amount("300g"), Some((300.0, "g".into())));
    assert_eq!(parse_amount("1/2 개"), Some((0.5, "개".into())));
    assert_eq!(parse_amount("1.5kg"), Some((1500.0, "g".into())));
    assert_eq!(parse_amount("약간"), None);
    assert_eq!(parse_amount("2"), None);
    assert!(amount_exceeds_stock("3개", 1.0, "개"));
    assert!(amount_exceeds_stock("500g", 0.3, "kg"));
    assert!(!amount_exceeds_stock("1개", 1.0, "개"));
    assert!(!amount_exceeds_stock("300g", 1.0, "개"));
    assert!(!amount_exceeds_stock("적당량", 0.0, "개"));
}

#[tokio::test]
async fn remap_only_for_confident_matches_with_enough_stock() {
    let inv = vec![
        row(1, "서울우유", 1.0, "개", Some(5)),
        row(2, "유정란 계란 15구", 2.0, "개", Some(9)),
        row(3, "대파", 1.0, "단", Some(4)),
        row(4, "두부", 300.0, "g", Some(3)),
    ];
    let raw = AgentOutput::with_menus(
        "서울",
        vec![RecommendedMenu {
            missing_ingredients: vec![
                // 70점(끝 일치) → 부족 유지
                missing("우유", "200ml", Some(2500), Some(2400)),
                // 85점이지만 필요량(10개) > 보유(2개) → 부족 유지
                missing("계란", "10개", Some(4000), Some(3500)),
                // 95점(동의어) → 보유로
                missing("파", "1단", Some(2000), Some(1800)),
                // 100점, 같은 단위로 충분 → 보유로
                missing("두부", "200g", Some(1500), None),
            ],
            ..RecommendedMenu::new("찌개", "요약")
        }],
    );
    let v = verify(&raw, &inv).await;
    let m = &v.menus[0];
    assert_eq!(names(&m.missing_ingredients), vec!["우유", "계란"]);
    assert_eq!(owned_ids(&m.available_ingredients), vec![Some(3), Some(4)]);
    // Phase 263: 가격 정보를 없앴다 — 합계는 다시 내지 않는다(언제나 null)
    assert_no_costs(m);
}

#[tokio::test]
async fn remap_moves_owned_items_and_never_reports_costs() {
    // Phase 263: 옮긴 뒤 합계를 다시 내던 규칙(Phase 146·152 `remapped_totals`)을 지웠다 — 부족 재료를 옮기는
    // 동작은 그대로이고 예상 비용은 어떤 경우에도 없다.
    let inv = vec![
        row(1, "대파", 1.0, "단", Some(4)),
        row(2, "두부", 1.0, "모", None),
    ];
    let raw = AgentOutput::with_menus(
        "서울",
        vec![
            RecommendedMenu {
                missing_ingredients: vec![
                    missing("대파", "1단", Some(5000), None),
                    missing("콩나물", "1봉", None, None),
                ],
                ..RecommendedMenu::new("국", "요약")
            },
            RecommendedMenu {
                missing_ingredients: vec![missing("두부", "1모", Some(1200), Some(1100))],
                ..RecommendedMenu::new("부침", "요약")
            },
        ],
    );
    let v = verify(&raw, &inv).await;
    assert_eq!(names(&v.menus[0].missing_ingredients), vec!["콩나물"]);
    assert_no_costs(&v.menus[0]);
    assert!(v.menus[1].missing_ingredients.is_empty());
    assert_no_costs(&v.menus[1]);
}

#[tokio::test]
async fn word_match_does_not_pull_processed_items_into_owned() {
    let inv = vec![
        row(1, "딸기 우유", 1.0, "개", Some(1)),
        row(2, "토마토 소스", 1.0, "병", None),
    ];
    let raw = AgentOutput::with_menus(
        "서울",
        vec![RecommendedMenu {
            available_ingredients: vec![AvailableIngredient::named("토마토")],
            missing_ingredients: vec![missing("딸기", "5개", None, Some(5000))],
            ..RecommendedMenu::new("샐러드", "요약")
        }],
    );
    let v = verify(&raw, &inv).await;
    let m = &v.menus[0];
    // Phase 228: 맞는 품목이 없는 `토마토`는 보유로 두지 않고 부족 재료로 옮긴다
    assert!(m.available_ingredients.is_empty());
    assert_eq!(names(&m.missing_ingredients), vec!["딸기", "토마토"]);
    assert!(m.used_expiring_items.is_empty());
}

/// Phase 192: 기본 양념이 아닌 양념은 결과에서 빠지지만, 못 먹는 재료에 걸리는 것은 남겨 제외 단계가 메뉴를 뺀다.
#[tokio::test]
async fn avoided_non_staple_seasoning_survives_verification() {
    use fridge_server::ai::menu_history::excluded_hit;
    let inv = vec![row(1, "두부", 1.0, "모", None)];
    let mut menu = RecommendedMenu::new("두부 고소한 무침", "s");
    menu.pantry_seasonings = vec!["간장".into(), "땅콩버터".into(), "유자청".into()];
    let output = AgentOutput::with_menus("서울", vec![menu]);
    let excluded = vec!["땅콩".to_string()];
    let settings = Settings::for_tests();
    let yt = FakeYoutube::default();
    let verified = verify_and_match_output(
        &settings,
        &output,
        &inv,
        VerifyOptions {
            exclude_ingredients: &excluded,
            selected_item_ids: &[],
            fridge_only: false,
            prioritize_expiring: true,
            verify_youtube: false,
            youtube: &yt,
        },
    )
    .await;
    let menu = &verified.menus[0];
    // 못 먹는 재료에 걸리는 양념만 남고, 다른 비기본 양념(유자청)은 예전처럼 빠진다
    assert!(menu.pantry_seasonings.iter().any(|s| s == "땅콩버터"));
    assert!(!menu.pantry_seasonings.iter().any(|s| s == "유자청"));
    assert_eq!(
        excluded_hit(menu, &inv, &excluded).map(String::from),
        Some("땅콩".to_string())
    );
}

/// Phase 197: 못 먹는 재료에 걸리는 기본 양념이 양념 12개 상한 뒤(13번째)에 있어도 남아, 메뉴가 빠진다.
#[tokio::test]
async fn avoided_staple_seasoning_survives_the_item_limit() {
    use fridge_server::ai::menu_history::excluded_hit;
    let inv = vec![row(1, "두부", 1.0, "모", None)];
    let mut menu = RecommendedMenu::new("두부조림", "s");
    menu.pantry_seasonings = [
        "소금",
        "설탕",
        "간장",
        "식초",
        "후추",
        "식용유",
        "된장",
        "고추장",
        "고춧가루",
        "마늘",
        "맛술",
        "올리고당",
        "참기름",
    ]
    .iter()
    .map(|s| s.to_string())
    .collect();
    let output = AgentOutput::with_menus("서울", vec![menu]);
    let excluded = vec!["깨".to_string()];
    let settings = Settings::for_tests();
    let yt = FakeYoutube::default();
    let verified = verify_and_match_output(
        &settings,
        &output,
        &inv,
        VerifyOptions {
            exclude_ingredients: &excluded,
            selected_item_ids: &[],
            fridge_only: false,
            prioritize_expiring: true,
            verify_youtube: false,
            youtube: &yt,
        },
    )
    .await;
    assert_eq!(
        excluded_hit(&verified.menus[0], &inv, &excluded).map(String::from),
        Some("깨".to_string())
    );
}
