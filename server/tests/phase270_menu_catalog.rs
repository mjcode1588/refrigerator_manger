//! Phase 270: AI 호출 없이 하는 메뉴 추천 기능.
//!
//! - `POST .../menu-recommendations/{id}/menus/{index}/replace` — 메뉴 하나를 실제 요리 목록의 다른 요리로 바꾼다.
//! - `GET .../menu-recommendations/candidates` — 지금 냉장고로 만들 수 있는 요리 후보.
//! - `POST .../menu-recommendations/from-catalog` — 후보에서 직접 고른 요리로 추천을 만든다.
//!
//! 어느 경로도 AI·검색을 부르지 않고(가짜 제공자의 호출 수 0), AI 가 설정되지 않아도 되며, 하루 AI 추천 횟수에
//! 세지 않는다.

mod ai_support;
mod common;

use std::sync::Arc;

use chrono::Duration;
use serde_json::{Value, json};

use ai_support::*;
use common::TestApp;
use fridge_server::ai::dish_catalog::{CATALOG_FALLBACK_RECIPE_SOURCE, is_catalog_fallback_menu};
use fridge_server::ai::links::{LinkCache, LinkHit, cache_key};
use fridge_server::ai::schema::{AgentOutput, RecommendedMenu};
use fridge_server::config::Settings;
use fridge_server::params;
use fridge_server::time::utc_now;

/// AI 가 설정되지 않은 실제(샘플 아님) 모드 — 이 기능은 그래도 돌아야 한다.
fn unconfigured(s: &mut Settings) {
    s.ai_menu_mode = "live".into();
    s.openai_api_key = String::new();
    s.gemini_api_key = String::new();
    s.ai_menu_daily_limit_per_household = 1;
    s.rate_limit_enabled = false;
}

struct World {
    app: TestApp,
    fakes: Arc<Fakes>,
    token: String,
    uid: i64,
    hh: i64,
}

impl World {
    /// 어느 AI 제공자도 불리지 않았다.
    fn assert_no_ai_calls(&self) {
        assert!(self.fakes.openai.calls().is_empty(), "openai was called");
        assert!(self.fakes.gemini.calls().is_empty(), "gemini was called");
    }
}

async fn world_with(f: impl FnOnce(&mut Settings), cache: Option<Arc<LinkCache>>) -> World {
    let mut app = TestApp::with_settings(unconfigured).await;
    let fakes = Arc::new(Fakes::new(AgentOutput::default(), None));
    let fk = fakes.clone();
    reconfigure(&mut app, f, move |s| {
        let svc = fk.services(s);
        match cache {
            Some(c) => svc.with_link_cache(c),
            None => svc,
        }
    });
    let (uid, token) = app.seed_user("민수", None).await;
    let hh = app.seed_household(uid, "우리집").await;
    World {
        app,
        fakes,
        token,
        uid,
        hh,
    }
}

async fn world() -> World {
    world_with(|_| {}, None).await
}

/// 흔한 재료가 넉넉한 냉장고 (여러 요리 후보가 나온다).
async fn stock(w: &World, hh: i64, uid: i64) {
    for (name, cat) in [
        ("김치", "FRESH"),
        ("돼지고기", "MEAT_FISH"),
        ("두부", "FRESH"),
        ("계란", "FRESH"),
        ("감자", "FRESH"),
        ("양파", "FRESH"),
        ("대파", "FRESH"),
        ("애호박", "FRESH"),
        ("당근", "FRESH"),
        ("밥", "PROCESSED"),
        ("참치캔", "PROCESSED"),
        ("된장", "SAUCE"),
        ("어묵", "PROCESSED"),
        ("콩나물", "FRESH"),
    ] {
        add_item(&w.app, hh, uid, name, 10, cat).await;
    }
}

fn base(hh: i64) -> String {
    format!("/api/v1/households/{hh}/menu-recommendations")
}

fn replace_url(hh: i64, rid: i64, index: i64) -> String {
    format!("{}/{rid}/menus/{index}/replace", base(hh))
}

fn titles(body: &Value) -> Vec<String> {
    body["menus"]
        .as_array()
        .unwrap()
        .iter()
        .map(|m| m["title"].as_str().unwrap().to_string())
        .collect()
}

/// 이 기능 전에 저장된 모양의 추천(`replaced_titles` 없음)을 바로 넣는다. `extra` 는 결과 JSON 에 덧붙일 키.
async fn seed_rec(
    w: &World,
    hh: i64,
    uid: i64,
    menu_titles: &[&str],
    status: &str,
    extra: Value,
) -> i64 {
    let out = AgentOutput::with_menus(
        "대한민국",
        menu_titles
            .iter()
            .map(|t| RecommendedMenu {
                cook_minutes: Some(20),
                ..RecommendedMenu::new(t, "AI 가 만든 요약")
            })
            .collect(),
    );
    let mut v: Value = serde_json::from_str(&out.to_json_string()).unwrap();
    for (k, val) in extra.as_object().unwrap() {
        v[k] = val.clone();
    }
    let mut tx = w.app.state.db.begin().await.unwrap();
    let id = tx
        .insert_returning_id(
            "INSERT INTO menu_recommendations (household_id, requested_by, request_context_json, result_json, \
             model_name, created_at, status) VALUES ($1, $2, $3, $4, $5, $6, $7) RETURNING id",
            params![
                hh,
                uid,
                "{}",
                v.to_string(),
                "gpt-test",
                // 반복 회피 기간(7일) 밖 — 다른 테스트의 후보에 영향을 주지 않게
                utc_now() - Duration::days(10),
                status
            ],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    id
}

async fn stored(w: &World, rid: i64) -> (Value, Option<Value>) {
    let mut tx = w.app.state.db.begin().await.unwrap();
    let r = tx
        .fetch_one(
            "SELECT result_json, trace_json FROM menu_recommendations WHERE id = $1",
            params![rid],
        )
        .await
        .unwrap();
    let result: String = r.get("result_json").unwrap();
    let trace: Option<String> = r.get("trace_json").unwrap();
    tx.commit().await.unwrap();
    (
        serde_json::from_str(&result).unwrap(),
        trace.map(|t| serde_json::from_str(&t).unwrap()),
    )
}

async fn feedback_of(w: &World, hh: i64) -> Vec<(String, String)> {
    let mut tx = w.app.state.db.begin().await.unwrap();
    let rows = tx
        .fetch_all(
            "SELECT menu_title, rating FROM menu_feedback WHERE household_id = $1 ORDER BY id",
            params![hh],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    rows.iter()
        .map(|r| (r.get("menu_title").unwrap(), r.get("rating").unwrap()))
        .collect()
}

// ---------------------------------------------------------------------------
// A. 메뉴 하나 바꾸기
// ---------------------------------------------------------------------------

#[tokio::test]
async fn replace_checks_membership_rows_index_and_status() {
    let w = world().await;
    stock(&w, w.hh, w.uid).await;
    let rid = seed_rec(
        &w,
        w.hh,
        w.uid,
        &["제육볶음", "계란말이"],
        "SUCCEEDED",
        json!({}),
    )
    .await;

    // 로그인하지 않음
    let r = w.app.post_empty(&replace_url(w.hh, rid, 0), None).await;
    assert_eq!(r.status, 401);
    // 다른 가구 사람
    let (other_uid, other_token) = w.app.seed_user("영희", None).await;
    let other_hh = w.app.seed_household(other_uid, "다른집").await;
    let r = w
        .app
        .post_empty(&replace_url(w.hh, rid, 0), Some(&other_token))
        .await;
    assert_eq!(r.status, 403, "{}", r.text());
    // 자기 가구 주소로 남의 추천을 가리킴
    let r = w
        .app
        .post_empty(&replace_url(other_hh, rid, 0), Some(&other_token))
        .await;
    assert_eq!(r.status, 404);
    assert_eq!(r.error_code(), "MENU_RECOMMENDATION_NOT_FOUND");
    // 없는 추천·없는 순번
    let r = w
        .app
        .post_empty(&replace_url(w.hh, 999_999, 0), Some(&w.token))
        .await;
    assert_eq!(r.status, 404);
    for index in [2, -1] {
        let r = w
            .app
            .post_empty(&replace_url(w.hh, rid, index), Some(&w.token))
            .await;
        assert_eq!(r.status, 404, "{}", r.text());
        assert_eq!(r.error_code(), "MENU_NOT_FOUND");
    }
    // 끝나지 않았거나 실패한 추천
    for status in ["RUNNING", "FAILED"] {
        let pending = seed_rec(&w, w.hh, w.uid, &["제육볶음"], status, json!({})).await;
        let r = w
            .app
            .post_empty(&replace_url(w.hh, pending, 0), Some(&w.token))
            .await;
        assert_eq!(r.status, 409, "{}", r.text());
        assert_eq!(r.error_code(), "MENU_RECOMMENDATION_NOT_SUCCEEDED");
    }
    // 아무것도 바뀌지 않았다
    let (result, _) = stored(&w, rid).await;
    assert!(result.get("replaced_titles").is_none());
    w.assert_no_ai_calls();
}

#[tokio::test]
async fn replace_changes_only_that_slot_and_returns_the_get_shape() {
    let w = world().await;
    stock(&w, w.hh, w.uid).await;
    let route = json!({"tier": "worker"});
    let rid = seed_rec(
        &w,
        w.hh,
        w.uid,
        &["제육볶음", "계란말이", "된장찌개"],
        "SUCCEEDED",
        json!({ "route": route }),
    )
    .await;
    let before = w
        .app
        .get(&format!("{}/{rid}", base(w.hh)), Some(&w.token))
        .await
        .json();
    let (stored_before, _) = stored(&w, rid).await;

    let r = w
        .app
        .post_empty(&replace_url(w.hh, rid, 1), Some(&w.token))
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let body = r.json();
    // 단건 조회와 같은 응답
    let after = w
        .app
        .get(&format!("{}/{rid}", base(w.hh)), Some(&w.token))
        .await
        .json();
    assert_eq!(body, after);
    assert_eq!(
        body.as_object().unwrap().keys().collect::<Vec<_>>(),
        before.as_object().unwrap().keys().collect::<Vec<_>>()
    );
    // 다른 메뉴는 글자 하나까지 같다
    for i in [0, 2] {
        assert_eq!(body["menus"][i].to_string(), before["menus"][i].to_string());
    }
    let (stored_after, trace) = stored(&w, rid).await;
    for i in [0, 2] {
        assert_eq!(
            stored_after["menus"][i].to_string(),
            stored_before["menus"][i].to_string()
        );
    }
    assert_eq!(stored_after["route"], stored_before["route"]);
    assert_eq!(stored_after["replaced_titles"], json!(["계란말이"]));
    assert_eq!(stored_after["replace_count"], 1);
    // 실행 요약에는 수치만
    assert_eq!(trace.unwrap(), json!({"replaced": 1}));

    // 바뀐 자리: 실제 요리 목록의 다른 요리(대신 만든 메뉴 모양), 남은 메뉴와 겹치지 않는다
    let new_title = body["menus"][1]["title"].as_str().unwrap();
    assert!(!["제육볶음", "계란말이", "된장찌개"].contains(&new_title));
    let menu = &body["menus"][1];
    assert_eq!(menu["recipe_source"], CATALOG_FALLBACK_RECIPE_SOURCE);
    assert!(
        menu["recipe_url"]
            .as_str()
            .unwrap()
            .starts_with("https://www.10000recipe.com/recipe/list.html?q=")
    );
    assert!(menu["missing_ingredients"].as_array().unwrap().is_empty());
    for ing in menu["available_ingredients"].as_array().unwrap() {
        assert_eq!(ing["required_amount"], "적당량");
    }
    // 바꾼 자리는 옛 메뉴의 평가를 물려받지 않는다
    assert!(menu["feedback"].is_null());
    // 사용자가 바꾼 것이므로 채웠다는 안내는 붙지 않는다
    assert_eq!(body["fallback_notice"], before["fallback_notice"]);
    assert_eq!(body["model_name"], "gpt-test");
    assert_eq!(body["status"], "SUCCEEDED");

    // 바꾼 메뉴를 `별로예요` 로 적지 않는다(오늘만 다른 것을 원한 것일 수 있다)
    assert!(feedback_of(&w, w.hh).await.is_empty());
    // 활동 기록
    let mut tx = w.app.state.db.begin().await.unwrap();
    let act = tx
        .fetch_one(
            "SELECT entity_type, action_type, detail_json FROM activity_logs WHERE household_id = $1 \
             ORDER BY id DESC LIMIT 1",
            params![w.hh],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    assert_eq!(
        act.get::<String>("entity_type").unwrap(),
        "MENU_RECOMMENDATION"
    );
    assert_eq!(act.get::<String>("action_type").unwrap(), "UPDATED");
    let detail: Value =
        serde_json::from_str(&act.get::<Option<String>>("detail_json").unwrap().unwrap()).unwrap();
    assert_eq!(
        detail,
        json!({
            "source": "menu_replace",
            "menu_index": 1,
            "replaced_title": "계란말이",
            "menu_title": new_title,
            "replace_count": 1,
        })
    );
    w.assert_no_ai_calls();
}

#[tokio::test]
async fn repeated_replace_walks_through_different_dishes_until_none_or_cap() {
    let w = world().await;
    stock(&w, w.hh, w.uid).await;
    let rid = seed_rec(
        &w,
        w.hh,
        w.uid,
        &["제육볶음", "카레라이스"],
        "SUCCEEDED",
        json!({}),
    )
    .await;
    let mut seen: Vec<String> = vec!["제육볶음".into()];
    let mut last_error = String::new();
    for _ in 0..12 {
        let r = w
            .app
            .post_empty(&replace_url(w.hh, rid, 0), Some(&w.token))
            .await;
        if r.status != 200 {
            assert_eq!(r.status, 409, "{}", r.text());
            last_error = r.error_code();
            break;
        }
        let now = titles(&r.json());
        assert_eq!(now[1], "카레라이스");
        assert!(!seen.contains(&now[0]), "{} shown again ({seen:?})", now[0]);
        seen.push(now[0].clone());
    }
    assert!(seen.len() >= 3, "{seen:?}");
    assert!(
        ["NO_REPLACEMENT", "MENU_REPLACE_LIMIT_REACHED"].contains(&last_error.as_str()),
        "{last_error}"
    );
    let (result, trace) = stored(&w, rid).await;
    let replaced = result["replaced_titles"].as_array().unwrap().len();
    assert_eq!(replaced, seen.len() - 1);
    assert!(replaced <= 10);
    assert_eq!(trace.unwrap()["replaced"], replaced);
    w.assert_no_ai_calls();
}

#[tokio::test]
async fn replace_is_capped_at_ten_per_recommendation() {
    let w = world().await;
    stock(&w, w.hh, w.uid).await;
    let rid = seed_rec(
        &w,
        w.hh,
        w.uid,
        &["제육볶음", "계란말이"],
        "SUCCEEDED",
        json!({"replaced_titles": ["a", "b"], "replace_count": 10}),
    )
    .await;
    let (before, _) = stored(&w, rid).await;
    let r = w
        .app
        .post_empty(&replace_url(w.hh, rid, 0), Some(&w.token))
        .await;
    assert_eq!(r.status, 409, "{}", r.text());
    assert_eq!(r.error_code(), "MENU_REPLACE_LIMIT_REACHED");
    assert!(
        r.text()
            .contains("이 추천에서는 더 바꿀 수 없어요. 새로 추천받아 주세요.")
    );
    assert_eq!(stored(&w, rid).await.0, before);
    // 9번 바꾼 추천은 한 번 더 된다
    let rid = seed_rec(
        &w,
        w.hh,
        w.uid,
        &["제육볶음", "계란말이"],
        "SUCCEEDED",
        json!({"replace_count": 9}),
    )
    .await;
    let r = w
        .app
        .post_empty(&replace_url(w.hh, rid, 0), Some(&w.token))
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    assert_eq!(stored(&w, rid).await.0["replace_count"], 10);
}

#[tokio::test]
async fn no_replacement_leaves_the_recommendation_unchanged() {
    let w = world().await;
    // 빈 냉장고: 만들 수 있는 요리가 없다
    let rid = seed_rec(
        &w,
        w.hh,
        w.uid,
        &["제육볶음", "계란말이"],
        "SUCCEEDED",
        json!({}),
    )
    .await;
    let before = stored(&w, rid).await;
    let r = w
        .app
        .post_empty(&replace_url(w.hh, rid, 0), Some(&w.token))
        .await;
    assert_eq!(r.status, 409, "{}", r.text());
    assert_eq!(r.error_code(), "NO_REPLACEMENT");
    assert!(r.text().contains("바꿀 만한 다른 요리를 찾지 못했어요."));
    assert_eq!(stored(&w, rid).await, before);
    assert!(feedback_of(&w, w.hh).await.is_empty());
    assert_eq!(
        count(
            &w.app,
            "SELECT COUNT(*) FROM activity_logs WHERE action_type = 'UPDATED'"
        )
        .await,
        0
    );
}

#[tokio::test]
async fn concurrent_replaces_never_lose_an_update() {
    let w = world().await;
    stock(&w, w.hh, w.uid).await;
    let rid = seed_rec(
        &w,
        w.hh,
        w.uid,
        &["제육볶음", "계란말이", "카레라이스"],
        "SUCCEEDED",
        json!({}),
    )
    .await;
    let url0 = replace_url(w.hh, rid, 0);
    let url1 = replace_url(w.hh, rid, 1);
    let (a, b, c) = tokio::join!(
        w.app.post_empty(&url0, Some(&w.token)),
        w.app.post_empty(&url1, Some(&w.token)),
        w.app.post_empty(&url0, Some(&w.token)),
    );
    let mut ok = 0;
    for r in [&a, &b, &c] {
        match r.status {
            200 => ok += 1,
            409 => assert!(
                ["MENU_REPLACE_CONFLICT", "NO_REPLACEMENT"].contains(&r.error_code().as_str()),
                "{}",
                r.text()
            ),
            other => panic!("unexpected {other}: {}", r.text()),
        }
    }
    assert!(ok >= 1);
    let (result, trace) = stored(&w, rid).await;
    // 성공한 수만큼만, 빠짐없이 적혔다
    assert_eq!(result["replace_count"], ok);
    assert_eq!(result["replaced_titles"].as_array().unwrap().len(), ok);
    assert_eq!(trace.unwrap()["replaced"], ok);
    // 지금 보이는 메뉴와 바꿔 내보낸 메뉴는 서로 겹치지 않는다
    let mut all: Vec<String> = result["menus"]
        .as_array()
        .unwrap()
        .iter()
        .map(|m| m["title"].as_str().unwrap().to_string())
        .collect();
    assert_eq!(all.len(), 3);
    assert_eq!(all[2], "카레라이스");
    all.extend(
        result["replaced_titles"]
            .as_array()
            .unwrap()
            .iter()
            .map(|t| t.as_str().unwrap().to_string()),
    );
    let mut unique = all.clone();
    unique.sort();
    unique.dedup();
    assert_eq!(unique.len(), all.len(), "{all:?}");
}

#[tokio::test]
async fn replaced_slot_does_not_inherit_feedback_or_cooked_state() {
    let w = world().await;
    stock(&w, w.hh, w.uid).await;
    let rid = seed_rec(
        &w,
        w.hh,
        w.uid,
        &["제육볶음", "계란말이"],
        "SUCCEEDED",
        json!({}),
    )
    .await;
    let menus = format!("{}/{rid}/menus", base(w.hh));
    // 바꾸기 전에 첫 메뉴를 좋아요·요리했어요로 기록
    let r = w
        .app
        .put(
            &format!("{menus}/0/feedback"),
            Some(&w.token),
            json!({"rating": "LIKE"}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let r = w
        .app
        .post_empty(&format!("{menus}/0/cooked"), Some(&w.token))
        .await;
    assert_eq!(r.status, 201, "{}", r.text());

    let r = w
        .app
        .post_empty(&replace_url(w.hh, rid, 0), Some(&w.token))
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let body = r.json();
    let new_title = body["menus"][0]["title"].as_str().unwrap().to_string();
    assert_ne!(new_title, "제육볶음");
    // 평가는 메뉴 이름에 붙는다 — 새 메뉴는 평가가 없고, 옛 메뉴의 좋아요는 그대로다(별로예요로 덮지 않는다)
    assert!(body["menus"][0]["feedback"].is_null());
    assert_eq!(
        feedback_of(&w, w.hh).await,
        [("제육볶음".to_string(), "LIKE".to_string())]
    );
    // 요리했어요도 메뉴 이름에 붙는다 — 바뀐 자리에서 누르면 새 메뉴로 새 기록이 생긴다
    let r = w
        .app
        .post_empty(&format!("{menus}/0/cooked"), Some(&w.token))
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    assert_eq!(r.json()["menu_title"], new_title.as_str());
    assert_eq!(r.json()["already_recorded"], false);
    // 바뀐 자리의 평가는 새 메뉴에 붙는다
    let r = w
        .app
        .put(
            &format!("{menus}/0/feedback"),
            Some(&w.token),
            json!({"rating": "LIKE"}),
        )
        .await;
    assert_eq!(r.json()["menu_title"], new_title.as_str());
}

#[tokio::test]
async fn replace_uses_the_stored_request_conditions_and_household_rules() {
    let w = world().await;
    stock(&w, w.hh, w.uid).await;
    // 가구가 못 먹는 재료
    let r = w
        .app
        .put(
            &format!("/api/v1/households/{}/menu-preferences", w.hh),
            Some(&w.token),
            json!({"avoid_ingredients": ["김치"]}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let rid = seed_rec(
        &w,
        w.hh,
        w.uid,
        &["제육볶음", "카레라이스"],
        "SUCCEEDED",
        json!({}),
    )
    .await;
    // 저장된 요청 조건: 15분 이하
    exec(
        &w.app,
        "UPDATE menu_recommendations SET request_context_json = $1 WHERE id = $2",
        params![
            json!({"servings": 2, "max_cook_minutes": 15, "fridge_only": true}).to_string(),
            rid
        ],
    )
    .await;
    for _ in 0..10 {
        let r = w
            .app
            .post_empty(&replace_url(w.hh, rid, 0), Some(&w.token))
            .await;
        if r.status != 200 {
            assert_eq!(r.status, 409);
            break;
        }
        let menu = r.json()["menus"][0].clone();
        assert!(menu["cook_minutes"].as_i64().unwrap() <= 15, "{menu}");
        assert!(!menu["title"].as_str().unwrap().contains("김치"), "{menu}");
        for ing in menu["available_ingredients"].as_array().unwrap() {
            assert_ne!(ing["name"], "김치");
        }
    }
}

// ---------------------------------------------------------------------------
// B. 후보 보기·후보에서 직접 고르기
// ---------------------------------------------------------------------------

async fn candidates(w: &World, hh: i64, token: &str, query: &str) -> Vec<Value> {
    let r = w
        .app
        .get(&format!("{}/candidates{query}", base(hh)), Some(token))
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let body = r.json();
    assert_eq!(body.as_object().unwrap().len(), 1);
    body["candidates"].as_array().unwrap().clone()
}

fn names(v: &Value) -> Vec<String> {
    v.as_array()
        .unwrap()
        .iter()
        .map(|s| s.as_str().unwrap().to_string())
        .collect()
}

#[tokio::test]
async fn candidates_respect_conditions_and_household_rules() {
    let w = world().await;
    stock(&w, w.hh, w.uid).await;
    let all = candidates(&w, w.hh, &w.token, "").await;
    assert!(all.len() >= 4, "{all:?}");
    assert!(all.len() <= 12);
    let item_names = [
        "김치",
        "돼지고기",
        "두부",
        "계란",
        "감자",
        "양파",
        "대파",
        "애호박",
        "당근",
        "밥",
        "참치캔",
        "된장",
        "어묵",
        "콩나물",
    ];
    for c in &all {
        assert_eq!(
            c.as_object().unwrap().keys().collect::<Vec<_>>(),
            [
                "title",
                "dish_type",
                "minutes",
                "owned_main",
                "missing_main",
                "owned_optional"
            ]
        );
        assert!(!c["title"].as_str().unwrap().is_empty());
        assert!(c["minutes"].as_i64().unwrap() > 0);
        assert!(!names(&c["owned_main"]).is_empty());
        // 가진 재료 이름은 이 가구의 품목 이름뿐이다
        for n in names(&c["owned_main"])
            .iter()
            .chain(&names(&c["owned_optional"]))
        {
            assert!(item_names.contains(&n.as_str()), "{n}");
        }
    }
    // limit
    assert_eq!(candidates(&w, w.hh, &w.token, "?limit=2").await.len(), 2);
    for bad in [
        "?limit=0",
        "?limit=21",
        "?limit=x",
        "?max_cook_minutes=1",
        "?max_cook_minutes=abc",
        "?fridge_only=maybe",
    ] {
        let r = w
            .app
            .get(&format!("{}/candidates{bad}", base(w.hh)), Some(&w.token))
            .await;
        assert_eq!(r.status, 422, "{bad}: {}", r.text());
    }
    // 조리 시간
    let quick = candidates(&w, w.hh, &w.token, "?max_cook_minutes=15").await;
    assert!(!quick.is_empty());
    assert!(quick.iter().all(|c| c["minutes"].as_i64().unwrap() <= 15));
    // 냉장고 재료 전용: 모자란 주재료가 없다
    let owned = candidates(&w, w.hh, &w.token, "?fridge_only=true").await;
    assert!(!owned.is_empty());
    assert!(
        owned
            .iter()
            .all(|c| c["missing_main"].as_array().unwrap().is_empty())
    );
    // 못 먹는 재료
    let r = w
        .app
        .put(
            &format!("/api/v1/households/{}/menu-preferences", w.hh),
            Some(&w.token),
            json!({"avoid_ingredients": ["김치", "돼지고기"]}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let safe = candidates(&w, w.hh, &w.token, "").await;
    assert!(!safe.is_empty());
    for c in &safe {
        assert!(!c["title"].as_str().unwrap().contains("김치"), "{c}");
        let used: Vec<String> = names(&c["owned_main"])
            .into_iter()
            .chain(names(&c["owned_optional"]))
            .chain(names(&c["missing_main"]))
            .collect();
        assert!(!used.iter().any(|n| n == "김치" || n == "돼지고기"), "{c}");
    }
    // `별로예요` 를 준 메뉴는 나오지 않는다
    let disliked = safe[0]["title"].as_str().unwrap().to_string();
    let rid = seed_rec(&w, w.hh, w.uid, &[&disliked], "SUCCEEDED", json!({})).await;
    let r = w
        .app
        .put(
            &format!("{}/{rid}/menus/0/feedback", base(w.hh)),
            Some(&w.token),
            json!({"rating": "DISLIKE"}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let after = candidates(&w, w.hh, &w.token, "").await;
    assert!(after.iter().all(|c| c["title"] != disliked.as_str()));
    w.assert_no_ai_calls();
}

#[tokio::test]
async fn candidates_never_leak_other_households() {
    let w = world().await;
    stock(&w, w.hh, w.uid).await;
    let (other_uid, other_token) = w.app.seed_user("영희", None).await;
    let other_hh = w.app.seed_household(other_uid, "다른집").await;
    add_item(&w.app, other_hh, other_uid, "고등어", 5, "MEAT_FISH").await;

    // 남의 가구는 볼 수 없다
    let r = w
        .app
        .get(&format!("{}/candidates", base(w.hh)), Some(&other_token))
        .await;
    assert_eq!(r.status, 403);
    let r = w.app.get(&format!("{}/candidates", base(w.hh)), None).await;
    assert_eq!(r.status, 401);
    // 내 후보에는 내 품목만
    let mine = candidates(&w, other_hh, &other_token, "").await;
    for c in &mine {
        for n in names(&c["owned_main"])
            .iter()
            .chain(&names(&c["owned_optional"]))
        {
            assert_eq!(n, "고등어", "{c}");
        }
    }
    let theirs = candidates(&w, w.hh, &w.token, "").await;
    assert!(
        !theirs
            .to_vec()
            .iter()
            .any(|c| c.to_string().contains("고등어"))
    );
    // 빈 냉장고
    let (empty_uid, empty_token) = w.app.seed_user("철수", None).await;
    let empty_hh = w.app.seed_household(empty_uid, "빈집").await;
    assert!(candidates(&w, empty_hh, &empty_token, "").await.is_empty());
}

#[tokio::test]
async fn from_catalog_validates_titles_against_current_candidates() {
    let w = world().await;
    stock(&w, w.hh, w.uid).await;
    let url = format!("{}/from-catalog", base(w.hh));
    let cands = candidates(&w, w.hh, &w.token, "").await;
    let first = cands[0]["title"].as_str().unwrap();
    for body in [
        json!({}),
        json!({"titles": []}),
        json!({"titles": "김치찌개"}),
        json!({"titles": ["a", "b", "c", "d"]}),
        json!({"titles": [first, first]}),
        json!({"titles": [first, "세상에 없는 요리"]}),
        json!({"titles": ["랍스터구이"]}),
        json!({"titles": [first], "max_cook_minutes": 1}),
    ] {
        let r = w.app.post(&url, Some(&w.token), body.clone()).await;
        assert_eq!(r.status, 422, "{body}: {}", r.text());
        // 기존 검증 오류 모양(`detail` 목록)
        assert!(r.json()["detail"].is_array(), "{body}: {}", r.text());
    }
    // 조건이 다르면 후보도 다르다: 오래 걸리는 요리는 15분 조건에서 고를 수 없다
    if let Some(slow) = cands.iter().find(|c| c["minutes"].as_i64().unwrap() > 15) {
        let r = w
            .app
            .post(
                &url,
                Some(&w.token),
                json!({"titles": [slow["title"]], "max_cook_minutes": 15}),
            )
            .await;
        assert_eq!(r.status, 422, "{}", r.text());
    }
    // 남의 가구
    let (_, other_token) = w.app.seed_user("영희", None).await;
    let r = w
        .app
        .post(&url, Some(&other_token), json!({"titles": [first]}))
        .await;
    assert_eq!(r.status, 403);
    assert_eq!(
        count(&w.app, "SELECT COUNT(*) FROM menu_recommendations").await,
        0
    );
    w.assert_no_ai_calls();
}

#[tokio::test]
async fn from_catalog_creates_a_recommendation_without_ai_or_daily_quota() {
    let w = world().await;
    stock(&w, w.hh, w.uid).await;
    let url = format!("{}/from-catalog", base(w.hh));
    let cands = candidates(&w, w.hh, &w.token, "").await;
    // 모자란 재료가 있는 후보 하나(있으면)와 모두 있는 후보 하나
    let complete = cands
        .iter()
        .find(|c| c["missing_main"].as_array().unwrap().is_empty())
        .unwrap();
    let partial = cands
        .iter()
        .find(|c| !c["missing_main"].as_array().unwrap().is_empty());
    let mut picked = vec![complete["title"].as_str().unwrap().to_string()];
    if let Some(p) = partial {
        picked.push(p["title"].as_str().unwrap().to_string());
    }
    let r = w
        .app
        .post(&url, Some(&w.token), json!({ "titles": picked }))
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    let body = r.json();
    let rid = body["id"].as_i64().unwrap();
    assert_eq!(titles(&body), picked);
    assert_eq!(body["model_name"], "catalog");
    assert_eq!(body["status"], "SUCCEEDED");
    assert_eq!(body["requested_by_nickname"], "민수");
    assert!(body["fallback_notice"].is_null());
    assert!(body["error_code"].is_null());
    assert_eq!(body["usage_summary"]["total_tokens"], 0);
    assert_eq!(body["usage_summary"]["search_calls"], 0);
    assert_eq!(body["usage_summary"]["models_used"], json!([]));
    assert_eq!(body["request_conditions"]["fridge_only"], false);
    for (i, menu) in body["menus"].as_array().unwrap().iter().enumerate() {
        assert_eq!(menu["recipe_source"], CATALOG_FALLBACK_RECIPE_SOURCE);
        assert!(menu["recipe_url"].as_str().unwrap().contains("10000recipe"));
        assert!(
            menu["summary"]
                .as_str()
                .unwrap()
                .starts_with("냉장고에 있는 재료(")
        );
        assert!(menu["youtube_url"].is_null());
        for ing in menu["available_ingredients"].as_array().unwrap() {
            assert_eq!(ing["required_amount"], "적당량");
            assert!(ing["matched_item_id"].is_i64());
        }
        // 부족 재료는 후보에서 보인 모자란 주재료 그대로
        let expected = if i == 0 { complete } else { partial.unwrap() };
        let missing: Vec<&str> = menu["missing_ingredients"]
            .as_array()
            .unwrap()
            .iter()
            .map(|m| m["name"].as_str().unwrap())
            .collect();
        assert_eq!(json!(missing), expected["missing_main"]);
    }
    // 저장된 메뉴는 대신 만든 메뉴 모양이다
    let (result, trace) = stored(&w, rid).await;
    let out = AgentOutput::from_json_str(&result.to_string()).unwrap();
    assert!(out.menus.iter().all(is_catalog_fallback_menu));
    let trace = trace.unwrap();
    assert_eq!(trace["pipeline"], "catalog");
    assert!(!trace.to_string().contains(&picked[0]));

    // 단건 조회·목록·사용량 목록에 보인다
    let got = w
        .app
        .get(&format!("{}/{rid}", base(w.hh)), Some(&w.token))
        .await;
    assert_eq!(got.json(), body);
    let list = w.app.get(&base(w.hh), Some(&w.token)).await.json();
    assert_eq!(list[0]["id"], rid);
    assert_eq!(list[0]["menus"], body["menus"]);
    // 부족 재료 장보기 추가
    let r = w
        .app
        .post(
            &format!("{}/{rid}/add-to-shopping", base(w.hh)),
            Some(&w.token),
            json!({"items": [{"name": "두반장", "category": "SAUCE", "quantity": 1, "unit": "개"}]}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    assert_eq!(r.json()["added_count"], 1);
    // 평가·요리했어요·바꾸기도 된다
    let r = w
        .app
        .put(
            &format!("{}/{rid}/menus/0/feedback", base(w.hh)),
            Some(&w.token),
            json!({"rating": "LIKE"}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let r = w
        .app
        .post_empty(&replace_url(w.hh, rid, 0), Some(&w.token))
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    assert_ne!(titles(&r.json())[0], picked[0]);
    assert_eq!(r.json()["model_name"], "catalog");

    // 하루 AI 추천 횟수(1회)는 그대로다
    let st = status(&w.app, &w.token, w.hh).await;
    assert_eq!(st["used_today"], 0);
    assert_eq!(st["remaining_today"], 1);
    assert!(st["today_recommendation_id"].is_null());
    // 활동 기록은 AI 추천과 같은 모양
    let mut tx = w.app.state.db.begin().await.unwrap();
    let act = tx
        .fetch_one(
            "SELECT detail_json FROM activity_logs WHERE household_id = $1 AND action_type = 'CREATED' \
             AND entity_type = 'MENU_RECOMMENDATION'",
            params![w.hh],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    let detail: Value =
        serde_json::from_str(&act.get::<Option<String>>("detail_json").unwrap().unwrap()).unwrap();
    assert_eq!(detail["model_name"], "catalog");
    assert_eq!(detail["menu_titles"], json!(picked));
    // AI·검색은 한 번도 불리지 않았고 사용량 기록도 없다
    w.assert_no_ai_calls();
    assert_eq!(count(&w.app, "SELECT COUNT(*) FROM ai_usage_logs").await, 0);
}

#[tokio::test]
async fn from_catalog_does_not_use_the_daily_ai_limit_in_stub_mode() {
    let w = world_with(|s| s.ai_menu_mode = "stub".into(), None).await;
    stock(&w, w.hh, w.uid).await;
    let url = format!("{}/from-catalog", base(w.hh));
    for _ in 0..2 {
        let cands = candidates(&w, w.hh, &w.token, "").await;
        let r = w
            .app
            .post(&url, Some(&w.token), json!({"titles": [cands[0]["title"]]}))
            .await;
        assert_eq!(r.status, 201, "{}", r.text());
    }
    // 하루 1회인 AI 추천은 아직 쓸 수 있다
    let r = w.app.post(&base(w.hh), Some(&w.token), json!({})).await;
    assert_eq!(r.status, 201, "{}", r.text());
    assert_ne!(r.json()["model_name"], "catalog");
    let st = status(&w.app, &w.token, w.hh).await;
    assert_eq!(st["used_today"], 1);
    assert_eq!(st["today_recommendation_id"], r.json()["id"]);
    // AI 추천을 다 쓴 뒤에도 직접 고르기·바꾸기는 된다
    let r2 = w.app.post(&base(w.hh), Some(&w.token), json!({})).await;
    assert_eq!(r2.status, 429);
    let cands = candidates(&w, w.hh, &w.token, "").await;
    let made = w
        .app
        .post(&url, Some(&w.token), json!({"titles": [cands[0]["title"]]}))
        .await;
    assert_eq!(made.status, 201, "{}", made.text());
    let replaced = w
        .app
        .post_empty(
            &replace_url(w.hh, r.json()["id"].as_i64().unwrap(), 0),
            Some(&w.token),
        )
        .await;
    assert!([200, 409].contains(&replaced.status), "{}", replaced.text());
    assert_eq!(status(&w.app, &w.token, w.hh).await["used_today"], 1);
}

#[tokio::test]
async fn from_catalog_is_capped_per_household_per_day() {
    let w = world().await;
    stock(&w, w.hh, w.uid).await;
    let mut tx = w.app.state.db.begin().await.unwrap();
    for _ in 0..20 {
        tx.execute(
            "INSERT INTO menu_recommendations (household_id, requested_by, request_context_json, result_json, \
             model_name, created_at, status) VALUES ($1, $2, $3, $4, $5, $6, $7)",
            params![w.hh, w.uid, "{}", "{}", "catalog", utc_now(), "SUCCEEDED"],
        )
        .await
        .unwrap();
    }
    tx.commit().await.unwrap();
    let cands = candidates(&w, w.hh, &w.token, "").await;
    let r = w
        .app
        .post(
            &format!("{}/from-catalog", base(w.hh)),
            Some(&w.token),
            json!({"titles": [cands[0]["title"]]}),
        )
        .await;
    assert_eq!(r.status, 429, "{}", r.text());
    assert_eq!(r.error_code(), "CATALOG_DAILY_LIMIT_REACHED");
    assert_eq!(
        count(&w.app, "SELECT COUNT(*) FROM menu_recommendations").await,
        20
    );
    // 다른 가구는 영향을 받지 않는다
    let (other_uid, other_token) = w.app.seed_user("영희", None).await;
    let other_hh = w.app.seed_household(other_uid, "다른집").await;
    stock(&w, other_hh, other_uid).await;
    let cands = candidates(&w, other_hh, &other_token, "").await;
    let r = w
        .app
        .post(
            &format!("{}/from-catalog", base(other_hh)),
            Some(&other_token),
            json!({"titles": [cands[0]["title"]]}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
}

#[tokio::test]
async fn both_posts_replay_with_an_idempotency_key() {
    let w = world().await;
    stock(&w, w.hh, w.uid).await;
    let cands = candidates(&w, w.hh, &w.token, "").await;
    let url = format!("{}/from-catalog", base(w.hh));
    let body = json!({"titles": [cands[0]["title"]]});
    let headers = [("Idempotency-Key", "catalog-abc")];
    let first = w
        .app
        .request(
            axum::http::Method::POST,
            &url,
            Some(&w.token),
            Some(body.clone()),
            &headers,
        )
        .await;
    assert_eq!(first.status, 201, "{}", first.text());
    let again = w
        .app
        .request(
            axum::http::Method::POST,
            &url,
            Some(&w.token),
            Some(body),
            &headers,
        )
        .await;
    assert_eq!(again.status, 201);
    assert_eq!(again.json(), first.json());
    assert_eq!(
        count(&w.app, "SELECT COUNT(*) FROM menu_recommendations").await,
        1
    );

    // 바꾸기: 같은 키로 다시 보내면 한 번만 바뀐다
    let rid = first.json()["id"].as_i64().unwrap();
    let headers = [("Idempotency-Key", "replace-abc")];
    let url = replace_url(w.hh, rid, 0);
    let one = w
        .app
        .request(
            axum::http::Method::POST,
            &url,
            Some(&w.token),
            None,
            &headers,
        )
        .await;
    assert_eq!(one.status, 200, "{}", one.text());
    let two = w
        .app
        .request(
            axum::http::Method::POST,
            &url,
            Some(&w.token),
            None,
            &headers,
        )
        .await;
    assert_eq!(two.json(), one.json());
    assert_eq!(stored(&w, rid).await.0["replace_count"], 1);
}

#[tokio::test]
async fn cached_recipe_links_are_attached_without_searching() {
    let cache = Arc::new(LinkCache::default());
    let w = world_with(|_| {}, Some(cache.clone())).await;
    stock(&w, w.hh, w.uid).await;
    let cands = candidates(&w, w.hh, &w.token, "").await;
    let a = cands[0]["title"].as_str().unwrap().to_string();
    let b = cands[1]["title"].as_str().unwrap().to_string();
    // 만개의레시피 주소는 붙이고, 다른 사이트 주소는 붙이지 않는다(대신 만든 메뉴의 규칙). 유튜브는 붙이지 않는다.
    cache.put(
        &cache_key(&a).unwrap(),
        &LinkHit {
            recipe_url: Some("https://www.10000recipe.com/recipe/6912345".into()),
            youtube_url: Some("https://www.youtube.com/watch?v=abcdefghijk".into()),
        },
    );
    cache.put(
        &cache_key(&b).unwrap(),
        &LinkHit {
            recipe_url: Some("https://www.maangchi.com/recipe/x".into()),
            youtube_url: None,
        },
    );
    let r = w
        .app
        .post(
            &format!("{}/from-catalog", base(w.hh)),
            Some(&w.token),
            json!({"titles": [a, b]}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    let menus = r.json()["menus"].clone();
    assert_eq!(
        menus[0]["recipe_url"],
        "https://www.10000recipe.com/recipe/6912345"
    );
    assert_eq!(menus[0]["recipe_source"], CATALOG_FALLBACK_RECIPE_SOURCE);
    assert!(menus[0]["youtube_url"].is_null());
    assert!(
        menus[1]["recipe_url"]
            .as_str()
            .unwrap()
            .starts_with("https://www.10000recipe.com/recipe/list.html?q=")
    );
    assert_eq!(menus[1]["recipe_source"], CATALOG_FALLBACK_RECIPE_SOURCE);
    w.assert_no_ai_calls();
}

#[tokio::test]
async fn writes_share_their_own_rate_limit_bucket() {
    let w = world_with(
        |s| {
            s.rate_limit_enabled = true;
            s.rate_limit_menu_catalog_per_minute = 2;
            s.rate_limit_ai_menu_per_minute = 1;
        },
        None,
    )
    .await;
    stock(&w, w.hh, w.uid).await;
    let rid = seed_rec(
        &w,
        w.hh,
        w.uid,
        &["제육볶음", "계란말이"],
        "SUCCEEDED",
        json!({}),
    )
    .await;
    let cands = candidates(&w, w.hh, &w.token, "").await;
    let r = w
        .app
        .post_empty(&replace_url(w.hh, rid, 0), Some(&w.token))
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let r = w
        .app
        .post(
            &format!("{}/from-catalog", base(w.hh)),
            Some(&w.token),
            json!({"titles": [cands[0]["title"]]}),
        )
        .await;
    assert!([201, 422].contains(&r.status), "{}", r.text());
    for url in [
        replace_url(w.hh, rid, 0),
        format!("{}/from-catalog", base(w.hh)),
    ] {
        let r = w
            .app
            .post(&url, Some(&w.token), json!({"titles": ["x"]}))
            .await;
        assert_eq!(r.status, 429, "{}", r.text());
        assert_eq!(r.error_code(), "RATE_LIMITED");
    }
    // 후보 조회(읽기)는 이 한도에 걸리지 않는다
    candidates(&w, w.hh, &w.token, "").await;
}
