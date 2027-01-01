//! Phase 272: 순번으로 가리키는 메뉴 동작(평가·요리했어요·메뉴 바꾸기)의 선택 확인값 `expected_title`.
//!
//! Phase 270 부터 추천의 같은 순번 메뉴가 바뀔 수 있다. 오래된 화면을 든 클라이언트가 다른 요리를
//! 평가·기록·바꾸지 않게, 보낸 이름이 지금 그 순번의 이름과 다르면 409 `MENU_CHANGED` 로 거절하고 아무것도
//! 바꾸지 않는다. 보내지 않으면(옛 앱) 예전과 똑같이 동작한다.

mod ai_support;
mod common;

use std::sync::Arc;

use axum::body::Body;
use axum::http::{Method, Request};
use chrono::Duration;
use serde_json::{Value, json};

use ai_support::*;
use common::{TestApp, TestResponse};
use fridge_server::ai::links::LinkCache;
use fridge_server::ai::schema::{AgentOutput, RecommendedMenu};
use fridge_server::config::Settings;
use fridge_server::params;
use fridge_server::time::utc_now;

const MENU_CHANGED_MESSAGE: &str = "메뉴가 바뀌었어요. 화면을 새로 불러올게요.";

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

fn menu_url(hh: i64, rid: i64, index: i64, action: &str) -> String {
    format!("{}/{rid}/menus/{index}/{action}", base(hh))
}

/// `Content-Type` 없이 날 본문을 보낸다.
async fn post_raw(
    w: &World,
    url: &str,
    body: &'static str,
    headers: &[(&str, &str)],
) -> TestResponse {
    let mut b = Request::builder()
        .method(Method::POST)
        .uri(url)
        .header("authorization", format!("Bearer {}", w.token));
    for (k, v) in headers {
        b = b.header(*k, *v);
    }
    w.app.request_raw(b.body(Body::from(body)).unwrap()).await
}

fn assert_menu_changed(r: &TestResponse) {
    assert_eq!(r.status, 409, "{}", r.text());
    assert_eq!(r.error_code(), "MENU_CHANGED", "{}", r.text());
    assert_eq!(r.json()["error"]["message"], MENU_CHANGED_MESSAGE);
}

async fn cooked_count(w: &World) -> i64 {
    count(&w.app, "SELECT COUNT(*) FROM menu_cooked_events").await
}

async fn seeded(w: &World, titles: &[&str]) -> i64 {
    seed_rec(w, w.hh, w.uid, titles, "SUCCEEDED", json!({})).await
}

#[tokio::test]
async fn feedback_checks_expected_title() {
    let w = world().await;
    let rid = seeded(&w, &["제육볶음", "Kimchi Stew (2인분)"]).await;
    let url0 = menu_url(w.hh, rid, 0, "feedback");
    let url1 = menu_url(w.hh, rid, 1, "feedback");

    // 다른 이름 → 409, 평가가 생기지 않는다
    let r = w
        .app
        .put(
            &url0,
            Some(&w.token),
            json!({"rating": "LIKE", "expected_title": "계란말이"}),
        )
        .await;
    assert_menu_changed(&r);
    assert!(feedback_of(&w, w.hh).await.is_empty());

    // 같은 이름 → 기록
    let r = w
        .app
        .put(
            &url0,
            Some(&w.token),
            json!({"rating": "LIKE", "expected_title": "제육볶음"}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    assert_eq!(r.json()["menu_title"], "제육볶음");
    // 다른 이름으로는 바꾸지도 지우지도 못한다
    for rating in [json!("DISLIKE"), Value::Null] {
        let r = w
            .app
            .put(
                &url0,
                Some(&w.token),
                json!({"rating": rating, "expected_title": "된장찌개"}),
            )
            .await;
        assert_menu_changed(&r);
    }
    assert_eq!(
        feedback_of(&w, w.hh).await,
        [("제육볶음".to_string(), "LIKE".to_string())]
    );

    // 이름 키 기준 비교: 공백·대소문자·괄호 안 내용은 무시한다
    for expected in ["  제육 볶음 ", "제육볶음(1인분)"] {
        let r = w
            .app
            .put(
                &url0,
                Some(&w.token),
                json!({"rating": "DISLIKE", "expected_title": expected}),
            )
            .await;
        assert_eq!(r.status, 200, "{expected}: {}", r.text());
    }
    let r = w
        .app
        .put(
            &url1,
            Some(&w.token),
            json!({"rating": "LIKE", "expected_title": " kimchi  STEW "}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());

    // 없음·null·빈 문자열 → 예전처럼 확인하지 않는다
    for body in [
        json!({"rating": "LIKE"}),
        json!({"rating": "LIKE", "expected_title": null}),
        json!({"rating": "LIKE", "expected_title": ""}),
        json!({"rating": "LIKE", "expected_title": "   "}),
    ] {
        let r = w.app.put(&url0, Some(&w.token), body.clone()).await;
        assert_eq!(r.status, 200, "{body}: {}", r.text());
    }

    // 모양 검증: 문자열 아님·150자 초과·줄바꿈 → 422, 평가는 그대로
    let before = feedback_of(&w, w.hh).await;
    for bad in [
        json!(1),
        json!(["제육볶음"]),
        json!("가".repeat(151)),
        json!("제육\n볶음"),
    ] {
        let r = w
            .app
            .put(
                &url0,
                Some(&w.token),
                json!({"rating": "DISLIKE", "expected_title": bad}),
            )
            .await;
        assert_eq!(r.status, 422, "{bad}: {}", r.text());
        assert!(r.json()["detail"].is_array());
    }
    assert_eq!(feedback_of(&w, w.hh).await, before);
}

#[tokio::test]
async fn cooked_checks_expected_title_and_keeps_old_body_forms() {
    let w = world().await;
    let rid = seeded(
        &w,
        &["제육볶음", "Kimchi Stew (2인분)", "계란말이", "된장찌개"],
    )
    .await;
    let url0 = menu_url(w.hh, rid, 0, "cooked");

    // 다른 이름 → 409, 기록이 생기지 않는다
    let r = w
        .app
        .post(&url0, Some(&w.token), json!({"expected_title": "계란말이"}))
        .await;
    assert_menu_changed(&r);
    assert_eq!(cooked_count(&w).await, 0);

    // 모양 검증 → 422, 기록 없음
    for bad in [json!(1), json!("가".repeat(151)), json!("제육\t볶음")] {
        let r = w
            .app
            .post(&url0, Some(&w.token), json!({"expected_title": bad}))
            .await;
        assert_eq!(r.status, 422, "{bad}: {}", r.text());
    }
    assert_eq!(cooked_count(&w).await, 0);

    // 같은 이름 → 201, 다시 보내면 같은 날 기록 그대로(200)
    let r = w
        .app
        .post(&url0, Some(&w.token), json!({"expected_title": "제육볶음"}))
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    assert_eq!(r.json()["menu_title"], "제육볶음");
    let r = w
        .app
        .post(
            &url0,
            Some(&w.token),
            json!({"expected_title": " 제육 볶음 "}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    assert_eq!(r.json()["already_recorded"], true);
    // 이미 기록한 날에도 다른 이름이면 거절
    let r = w
        .app
        .post(&url0, Some(&w.token), json!({"expected_title": "계란말이"}))
        .await;
    assert_menu_changed(&r);

    // 대소문자·공백·괄호
    let r = w
        .app
        .post(
            &menu_url(w.hh, rid, 1, "cooked"),
            Some(&w.token),
            json!({"expected_title": "KIMCHI stew"}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    assert_eq!(cooked_count(&w).await, 2);

    // 예전 모양: 본문 없음 / 빈 객체 / `Content-Type` 없는 본문 / JSON 아닌 본문 / 다른 키 → 확인 없이 기록
    let r = w
        .app
        .post_empty(&menu_url(w.hh, rid, 2, "cooked"), Some(&w.token))
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    let url3 = menu_url(w.hh, rid, 3, "cooked");
    let r = post_raw(&w, &url3, "", &[]).await;
    assert_eq!(r.status, 201, "{}", r.text());
    for (body, headers) in [
        ("{}", &[("content-type", "application/json")][..]),
        (
            "{\"other\": 1, \"expected_title\": null}",
            &[("content-type", "application/json")][..],
        ),
        ("{\"expected_title\": \"\"}", &[][..]),
        ("not json", &[("content-type", "text/plain")][..]),
        ("[1, 2]", &[][..]),
        ("   ", &[][..]),
    ] {
        let r = post_raw(&w, &url3, body, headers).await;
        assert_eq!(r.status, 200, "{body}: {}", r.text());
        assert_eq!(r.json()["already_recorded"], true);
    }
    // `Content-Type` 이 없어도 확인값은 읽는다
    let r = post_raw(&w, &url3, "{\"expected_title\": \"된장찌개\"}", &[]).await;
    assert_eq!(r.status, 200, "{}", r.text());
    let r = post_raw(&w, &url3, "{\"expected_title\": \"제육볶음\"}", &[]).await;
    assert_menu_changed(&r);
    assert_eq!(cooked_count(&w).await, 4);
}

#[tokio::test]
async fn replace_checks_expected_title_and_changes_nothing_on_mismatch() {
    let w = world().await;
    stock(&w, w.hh, w.uid).await;
    let rid = seeded(&w, &["제육볶음", "계란말이"]).await;
    let url0 = replace_url(w.hh, rid, 0);
    let before = stored(&w, rid).await;
    let activity = count(&w.app, "SELECT COUNT(*) FROM activity_logs").await;

    // 다른 이름 → 409, 행·바꾼 횟수·활동 기록 그대로
    let r = w
        .app
        .post(&url0, Some(&w.token), json!({"expected_title": "계란말이"}))
        .await;
    assert_menu_changed(&r);
    for bad in [json!(1), json!("가".repeat(151)), json!("제육\n볶음")] {
        let r = w
            .app
            .post(&url0, Some(&w.token), json!({"expected_title": bad}))
            .await;
        assert_eq!(r.status, 422, "{bad}: {}", r.text());
    }
    assert_eq!(stored(&w, rid).await, before);
    assert!(before.0.get("replace_count").is_none());
    assert_eq!(
        count(&w.app, "SELECT COUNT(*) FROM activity_logs").await,
        activity
    );

    // 같은 이름(공백·괄호 무시) → 바뀐다
    let r = w
        .app
        .post(
            &url0,
            Some(&w.token),
            json!({"expected_title": " 제육 볶음 (2인분)"}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let new_title = titles(&r.json())[0].clone();
    assert_ne!(new_title, "제육볶음");
    assert_eq!(stored(&w, rid).await.0["replace_count"], 1);

    // 바뀐 뒤: 옛 이름은 세 동작 모두 거절, 새 이름은 통과
    let after = stored(&w, rid).await;
    let old = json!({"expected_title": "제육볶음"});
    let r = w.app.post(&url0, Some(&w.token), old.clone()).await;
    assert_menu_changed(&r);
    let r = w
        .app
        .post(&menu_url(w.hh, rid, 0, "cooked"), Some(&w.token), old)
        .await;
    assert_menu_changed(&r);
    let r = w
        .app
        .put(
            &menu_url(w.hh, rid, 0, "feedback"),
            Some(&w.token),
            json!({"rating": "DISLIKE", "expected_title": "제육볶음"}),
        )
        .await;
    assert_menu_changed(&r);
    assert_eq!(stored(&w, rid).await, after);
    assert_eq!(cooked_count(&w).await, 0);
    assert!(feedback_of(&w, w.hh).await.is_empty());

    let new = json!({"expected_title": new_title});
    let r = w
        .app
        .post(
            &menu_url(w.hh, rid, 0, "cooked"),
            Some(&w.token),
            new.clone(),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    assert_eq!(r.json()["menu_title"], new_title.as_str());
    let r = w
        .app
        .put(
            &menu_url(w.hh, rid, 0, "feedback"),
            Some(&w.token),
            json!({"rating": "LIKE", "expected_title": new_title}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    assert_eq!(r.json()["menu_title"], new_title.as_str());
    let r = w.app.post(&url0, Some(&w.token), new).await;
    assert_eq!(r.status, 200, "{}", r.text());
    assert_ne!(titles(&r.json())[0], new_title);
    assert_eq!(stored(&w, rid).await.0["replace_count"], 2);

    // 예전 모양: 본문 없음 / 빈 객체 / `Content-Type` 없는 빈 확인값 → 확인 없이 바뀐다
    let r = w.app.post_empty(&url0, Some(&w.token)).await;
    assert_eq!(r.status, 200, "{}", r.text());
    let r = w.app.post(&url0, Some(&w.token), json!({})).await;
    assert_eq!(r.status, 200, "{}", r.text());
    let r = post_raw(&w, &url0, "{\"expected_title\": \"\"}", &[]).await;
    assert_eq!(r.status, 200, "{}", r.text());
    assert_eq!(stored(&w, rid).await.0["replace_count"], 5);
    w.assert_no_ai_calls();
}

#[tokio::test]
async fn mismatch_is_reported_before_the_replace_cap_and_after_index_checks() {
    let w = world().await;
    stock(&w, w.hh, w.uid).await;
    let rid = seed_rec(
        &w,
        w.hh,
        w.uid,
        &["제육볶음"],
        "SUCCEEDED",
        json!({"replace_count": 10}),
    )
    .await;
    // 한도가 찬 추천이라도 화면이 낡았으면 먼저 새로 불러오게 한다
    let r = w
        .app
        .post(
            &replace_url(w.hh, rid, 0),
            Some(&w.token),
            json!({"expected_title": "계란말이"}),
        )
        .await;
    assert_menu_changed(&r);
    let r = w
        .app
        .post(
            &replace_url(w.hh, rid, 0),
            Some(&w.token),
            json!({"expected_title": "제육볶음"}),
        )
        .await;
    assert_eq!(r.error_code(), "MENU_REPLACE_LIMIT_REACHED", "{}", r.text());
    // 없는 순번·끝나지 않은 추천은 예전 오류 그대로
    for action in ["replace", "cooked"] {
        let r = w
            .app
            .post(
                &menu_url(w.hh, rid, 5, action),
                Some(&w.token),
                json!({"expected_title": "제육볶음"}),
            )
            .await;
        assert_eq!(r.error_code(), "MENU_NOT_FOUND", "{action}: {}", r.text());
    }
    let pending = seed_rec(&w, w.hh, w.uid, &["제육볶음"], "PENDING", json!({})).await;
    let r = w
        .app
        .post(
            &replace_url(w.hh, pending, 0),
            Some(&w.token),
            json!({"expected_title": "계란말이"}),
        )
        .await;
    assert_eq!(r.status, 409);
    assert_eq!(r.error_code(), "MENU_RECOMMENDATION_NOT_SUCCEEDED");
    // Phase 272: 말투
    assert_eq!(
        r.json()["error"]["message"],
        "완료된 추천의 메뉴만 바꿀 수 있어요."
    );
    // 남의 가구는 확인값과 상관없이 403
    let (_, other_token) = w.app.seed_user("영희", None).await;
    let r = w
        .app
        .post(
            &replace_url(w.hh, rid, 0),
            Some(&other_token),
            json!({"expected_title": "계란말이"}),
        )
        .await;
    assert_eq!(r.status, 403);
}

#[tokio::test]
async fn idempotent_replay_works_with_the_optional_body() {
    let w = world().await;
    stock(&w, w.hh, w.uid).await;
    let rid = seeded(&w, &["제육볶음", "계란말이"]).await;
    let url = replace_url(w.hh, rid, 0);
    let body = json!({"expected_title": "제육볶음"});
    let headers = [("Idempotency-Key", "replace-272")];
    let one = w
        .app
        .request(
            Method::POST,
            &url,
            Some(&w.token),
            Some(body.clone()),
            &headers,
        )
        .await;
    assert_eq!(one.status, 200, "{}", one.text());
    // 같은 키·같은 본문: 이제 그 자리 이름이 달라졌어도 첫 응답을 그대로 돌려준다(다시 바꾸지 않는다)
    let two = w
        .app
        .request(
            Method::POST,
            &url,
            Some(&w.token),
            Some(body.clone()),
            &headers,
        )
        .await;
    assert_eq!(two.status, 200, "{}", two.text());
    assert_eq!(two.json(), one.json());
    assert_eq!(stored(&w, rid).await.0["replace_count"], 1);
    // 키 없이 같은 본문을 다시 보내면 낡은 화면으로 본다
    let r = w.app.post(&url, Some(&w.token), body).await;
    assert_menu_changed(&r);

    // 요리했어요도 같은 키·같은 본문이면 첫 응답(201)을 돌려준다
    let url = menu_url(w.hh, rid, 1, "cooked");
    let body = json!({"expected_title": "계란말이"});
    let headers = [("Idempotency-Key", "cooked-272")];
    let one = w
        .app
        .request(
            Method::POST,
            &url,
            Some(&w.token),
            Some(body.clone()),
            &headers,
        )
        .await;
    assert_eq!(one.status, 201, "{}", one.text());
    let two = w
        .app
        .request(Method::POST, &url, Some(&w.token), Some(body), &headers)
        .await;
    assert_eq!(two.status, 201, "{}", two.text());
    assert_eq!(two.json(), one.json());
    assert_eq!(cooked_count(&w).await, 1);
}

#[tokio::test]
async fn from_catalog_messages_use_the_friendly_tone() {
    let w = world().await;
    stock(&w, w.hh, w.uid).await;
    let url = format!("{}/from-catalog", base(w.hh));
    let r = w
        .app
        .get(&format!("{}/candidates", base(w.hh)), Some(&w.token))
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let text = r.text();
    let first = text
        .split("\"title\":\"")
        .nth(1)
        .unwrap()
        .split('"')
        .next()
        .unwrap();
    let r = w
        .app
        .post(&url, Some(&w.token), json!({"titles": [first, first]}))
        .await;
    assert_eq!(r.status, 422);
    assert!(
        r.text().contains("같은 요리를 두 번 고를 수 없어요."),
        "{}",
        r.text()
    );
    let r = w
        .app
        .post(
            &url,
            Some(&w.token),
            json!({"titles": ["세상에 없는 요리"]}),
        )
        .await;
    assert_eq!(r.status, 422);
    assert!(
        r.text().contains(
            "지금 냉장고로 만들 수 있는 요리 후보에 없는 이름이에요. 후보를 새로 불러온 뒤 다시 골라 주세요."
        ),
        "{}",
        r.text()
    );
}
