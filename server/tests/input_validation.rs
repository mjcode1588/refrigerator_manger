//! Phase 50: 서버 입력 검증·로그인 잠금 보완 회귀 테스트.
//! - 수량: 반올림 후 `> 0`, `<= 99,999,999.99` (품목·장보기·묶음 공통), 묶음 합계 상한
//! - `sort_order`: `INTEGER` 범위(`<= 2147483647`)
//! - 품목 검색어 `q`: 100자 상한, `LIKE` 와일드카드 이스케이프
//! - 로그인 잠금 만료 후 첫 실패는 1회로 다시 셈

mod common;

use common::{TestApp, TestResponse};
use fridge_server::params;
use serde_json::{Value, json};

/// (token, household_id, 첫 번째 flat 보관장소 id)
async fn setup(app: &TestApp) -> (String, i64, i64) {
    let (uid, token) = app.seed_user("검증", None).await;
    let hh = app.seed_household(uid, "검증집").await;
    let locs = app
        .get(
            &format!("/api/v1/households/{hh}/locations?format=flat"),
            Some(&token),
        )
        .await
        .json();
    (token, hh, locs[0]["id"].as_i64().unwrap())
}

/// `422` 검증 오류이고 `detail[0]` 의 `type`·`loc` 가 기대값인지 확인.
fn assert_validation(r: &TestResponse, err_type: &str, loc: Value) {
    assert_eq!(r.status, 422, "{}", r.text());
    let body = r.json();
    let d = &body["detail"][0];
    assert_eq!(d["type"], err_type, "{body}");
    assert_eq!(d["loc"], loc, "{body}");
}

#[tokio::test]
async fn test_item_quantity_rounding_and_upper_bound() {
    let app = TestApp::new().await;
    let (t, hh, loc) = setup(&app).await;
    let items = format!("/api/v1/households/{hh}/items");
    let t = Some(t.as_str());

    // 반올림 후 0.00 이 되는 값 → 422
    let r = app
        .post(
            &items,
            t,
            json!({"location_id": loc, "name": "소금", "quantity": 0.004}),
        )
        .await;
    assert_validation(&r, "greater_than", json!(["body", "quantity"]));

    // NUMERIC(10,2) 상한 초과 → 422 (이전에는 PostgreSQL 에서 500)
    let r = app
        .post(
            &items,
            t,
            json!({"location_id": loc, "name": "소금", "quantity": "100000000"}),
        )
        .await;
    assert_validation(&r, "less_than_equal", json!(["body", "quantity"]));

    // 반올림하면 상한을 넘는 값 (99,999,999.995 → 100,000,000.00)
    let r = app
        .post(
            &items,
            t,
            json!({"location_id": loc, "name": "소금", "quantity": "99999999.995"}),
        )
        .await;
    assert_validation(&r, "less_than_equal", json!(["body", "quantity"]));

    // 상한 값 자체는 허용
    let r = app
        .post(
            &items,
            t,
            json!({"location_id": loc, "name": "소금", "quantity": "99999999.99"}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    assert_eq!(r.json()["quantity"], 99999999.99);
    let id = r.json()["id"].as_i64().unwrap();

    // 수정도 같은 기준
    for (q, ty) in [
        (json!(0.004), "greater_than"),
        (json!(-1), "greater_than"),
        (json!("100000000"), "less_than_equal"),
    ] {
        let r = app
            .patch(&format!("{items}/{id}"), t, json!({"quantity": q}))
            .await;
        assert_validation(&r, ty, json!(["body", "quantity"]));
    }
    let r = app
        .patch(&format!("{items}/{id}"), t, json!({"quantity": 3}))
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    assert_eq!(r.json()["quantity"], 3.0);
}

#[tokio::test]
async fn test_lot_quantity_and_total_upper_bound() {
    let app = TestApp::new().await;
    let (t, hh, loc) = setup(&app).await;
    let items = format!("/api/v1/households/{hh}/items");
    let t = Some(t.as_str());

    // 묶음 하나는 범위 안이지만 합계가 상한을 넘으면 → 422
    let r = app
        .post(
            &items,
            t,
            json!({"location_id": loc, "name": "쌀", "lots": [
                {"quantity": "60000000"}, {"quantity": "50000000"}
            ]}),
        )
        .await;
    assert_validation(&r, "less_than_equal", json!(["body", "lots"]));

    // 묶음 하나가 상한 초과 → 해당 원소 위치로 422
    let r = app
        .post(
            &items,
            t,
            json!({"location_id": loc, "name": "쌀", "lots": [
                {"quantity": 1}, {"quantity": "100000000"}
            ]}),
        )
        .await;
    assert_validation(
        &r,
        "less_than_equal",
        json!(["body", "lots", 1, "quantity"]),
    );

    let r = app
        .post(
            &items,
            t,
            json!({"location_id": loc, "name": "쌀", "quantity": "60000000"}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    let item = r.json();
    let id = item["id"].as_i64().unwrap();
    let lot_id = item["lots"][0]["id"].as_i64().unwrap();
    let lots = format!("{items}/{id}/lots");

    // 묶음 추가: 반올림 후 0 / 상한 초과 / 합계 상한 초과 → 422
    let r = app.post(&lots, t, json!({"quantity": 0.001})).await;
    assert_validation(&r, "greater_than", json!(["body", "quantity"]));
    let r = app.post(&lots, t, json!({"quantity": "100000000"})).await;
    assert_validation(&r, "less_than_equal", json!(["body", "quantity"]));
    let r = app.post(&lots, t, json!({"quantity": "50000000"})).await;
    assert_validation(&r, "less_than_equal", json!(["body", "quantity"]));
    let r = app.post(&lots, t, json!({"quantity": "30000000"})).await;
    assert_eq!(r.status, 201, "{}", r.text());
    assert_eq!(r.json()["quantity"], 90000000.0);

    // 묶음 수정: 합계가 상한을 넘으면 422, 넘지 않으면 성공
    let r = app
        .patch(
            &format!("{lots}/{lot_id}"),
            t,
            json!({"quantity": "70000000"}),
        )
        .await;
    assert_validation(&r, "less_than_equal", json!(["body", "quantity"]));
    let r = app
        .patch(&format!("{lots}/{lot_id}"), t, json!({"quantity": 0.004}))
        .await;
    assert_validation(&r, "greater_than", json!(["body", "quantity"]));
    let r = app
        .patch(
            &format!("{lots}/{lot_id}"),
            t,
            json!({"quantity": "69999999.99"}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    assert_eq!(r.json()["quantity"], 99999999.99);
}

#[tokio::test]
async fn test_shopping_quantity_same_rule() {
    let app = TestApp::new().await;
    let (t, hh, _) = setup(&app).await;
    let base = format!("/api/v1/households/{hh}/shopping-items");
    let t = Some(t.as_str());

    let r = app
        .post(&base, t, json!({"name": "우유", "quantity": 0.004}))
        .await;
    assert_validation(&r, "greater_than", json!(["body", "quantity"]));
    let r = app
        .post(&base, t, json!({"name": "우유", "quantity": "100000000"}))
        .await;
    assert_validation(&r, "less_than_equal", json!(["body", "quantity"]));

    let r = app
        .post(&base, t, json!({"name": "우유", "quantity": "1.234"}))
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    // 소수 둘째 자리로 반올림해 저장 (SQLite·PostgreSQL 동일)
    assert_eq!(r.json()["quantity"], 1.23);
    let id = r.json()["id"].as_i64().unwrap();

    let r = app
        .patch(&format!("{base}/{id}"), t, json!({"quantity": 0.001}))
        .await;
    assert_validation(&r, "greater_than", json!(["body", "quantity"]));
    let r = app
        .patch(
            &format!("{base}/{id}"),
            t,
            json!({"quantity": "99999999.995"}),
        )
        .await;
    assert_validation(&r, "less_than_equal", json!(["body", "quantity"]));
    let r = app
        .patch(&format!("{base}/{id}"), t, json!({"quantity": 2}))
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    assert_eq!(r.json()["quantity"], 2.0);
}

#[tokio::test]
async fn test_sort_order_integer_range() {
    let app = TestApp::new().await;
    let (t, hh, loc) = setup(&app).await;
    let t = Some(t.as_str());
    let too_big = i64::from(i32::MAX) + 1;

    // 보관 장소
    let locs = format!("/api/v1/households/{hh}/locations");
    let r = app
        .post(&locs, t, json!({"name": "선반", "sort_order": too_big}))
        .await;
    assert_validation(&r, "less_than_equal", json!(["body", "sort_order"]));
    let r = app
        .post(&locs, t, json!({"name": "선반", "sort_order": -1}))
        .await;
    assert_validation(&r, "greater_than_equal", json!(["body", "sort_order"]));
    let r = app
        .patch(&format!("{locs}/{loc}"), t, json!({"sort_order": too_big}))
        .await;
    assert_validation(&r, "less_than_equal", json!(["body", "sort_order"]));
    let r = app
        .post(&locs, t, json!({"name": "선반", "sort_order": i32::MAX}))
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    assert_eq!(r.json()["sort_order"], i32::MAX);

    // 카테고리
    let cats = format!("/api/v1/households/{hh}/categories");
    let r = app
        .post(&cats, t, json!({"name": "간식", "sort_order": too_big}))
        .await;
    assert_validation(&r, "less_than_equal", json!(["body", "sort_order"]));
    let r = app
        .post(&cats, t, json!({"name": "간식", "sort_order": i32::MAX}))
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    let cat_id = r.json()["id"].as_i64().unwrap();
    let r = app
        .patch(
            &format!("{cats}/{cat_id}"),
            t,
            json!({"sort_order": too_big}),
        )
        .await;
    assert_validation(&r, "less_than_equal", json!(["body", "sort_order"]));
    // 최댓값 다음 자동 순서는 범위 안으로 맞춰짐 (500 아님)
    let r = app.post(&cats, t, json!({"name": "음료2"})).await;
    assert_eq!(r.status, 201, "{}", r.text());
    assert_eq!(r.json()["sort_order"], i32::MAX);
}

#[tokio::test]
async fn test_item_search_escapes_like_wildcards_and_caps_length() {
    let app = TestApp::new().await;
    let (t, hh, loc) = setup(&app).await;
    let items = format!("/api/v1/households/{hh}/items");
    let t = Some(t.as_str());
    for name in ["우유", "할인 50%", "a_b", r"c\d"] {
        let r = app
            .post(&items, t, json!({"location_id": loc, "name": name}))
            .await;
        assert_eq!(r.status, 201, "{}", r.text());
    }
    let names = |r: TestResponse| -> Vec<String> {
        assert_eq!(r.status, 200, "{}", r.text());
        let mut v: Vec<String> = r
            .json()
            .as_array()
            .unwrap()
            .iter()
            .map(|i| i["name"].as_str().unwrap().to_string())
            .collect();
        v.sort();
        v
    };

    // `%`·`_`·`\` 는 글자 그대로 찾는다 (이전에는 q=% 가 모든 품목에 맞음)
    let r = app.get(&format!("{items}?q=%25"), t).await;
    assert_eq!(names(r), vec!["할인 50%"]);
    let r = app.get(&format!("{items}?q=_"), t).await;
    assert_eq!(names(r), vec!["a_b"]);
    let r = app.get(&format!("{items}?q=%5C"), t).await;
    assert_eq!(names(r), vec![r"c\d"]);
    let r = app.get(&format!("{items}?q=%5Cd"), t).await;
    assert_eq!(names(r), vec![r"c\d"]);
    let r = app.get(&format!("{items}?q=%EC%9A%B0"), t).await; // "우"
    assert_eq!(names(r), vec!["우유"]);

    // 100자까지 허용, 101자 → 422
    let ok = "가".repeat(100);
    let r = app.get(&format!("{items}?q={ok}"), t).await;
    assert_eq!(r.status, 200, "{}", r.text());
    let long = "가".repeat(101);
    let r = app.get(&format!("{items}?q={long}"), t).await;
    assert_validation(&r, "string_too_long", json!(["query", "q"]));
}

#[tokio::test]
async fn test_login_failure_after_lock_expiry_counts_from_one() {
    let app = TestApp::with_settings(|s| {
        s.family_registration_code = "our-home-secret-2026".into();
        s.rate_limit_enabled = false;
        s.auth_max_failed_attempts = 5;
        s.auth_lockout_minutes = 15;
    })
    .await;
    let reg = app
        .post(
            "/api/v1/auth/register",
            None,
            json!({
                "username": "wife",
                "password": "StrongPassword!1",
                "nickname": "아내",
                "registration_code": "our-home-secret-2026",
            }),
        )
        .await;
    assert_eq!(reg.status, 201, "{}", reg.text());
    let wrong = json!({"username": "wife", "password": "WrongPassword!"});
    for _ in 0..5 {
        let r = app.post("/api/v1/auth/login", None, wrong.clone()).await;
        assert_eq!(r.status, 401);
    }
    let r = app.post("/api/v1/auth/login", None, wrong.clone()).await;
    assert_eq!(r.error_code(), "ACCOUNT_LOCKED");
    // Phase 111: 남은 잠금 시간(기본 15분)을 문구와 details로 알려 준다
    let body = r.json();
    let secs = body["error"]["details"]["retry_after_seconds"]
        .as_i64()
        .unwrap();
    assert!((14 * 60..=15 * 60).contains(&secs), "{secs}");
    assert!(
        body["error"]["message"]
            .as_str()
            .unwrap()
            .contains("15분 후"),
        "{}",
        body
    );

    // 잠금 만료
    let mut tx = app.state.db.begin().await.unwrap();
    tx.execute(
        "UPDATE users SET locked_until = $1 WHERE username = 'wife'",
        params![fridge_server::time::utc_now() - chrono::Duration::seconds(1)],
    )
    .await
    .unwrap();
    tx.commit().await.unwrap();

    // 만료 후 첫 실패는 1회로 다시 세어 곧바로 잠기지 않는다
    let r = app.post("/api/v1/auth/login", None, wrong.clone()).await;
    assert_eq!(r.status, 401, "{}", r.text());
    let mut tx = app.state.db.begin().await.unwrap();
    let row = tx
        .fetch_one(
            "SELECT failed_login_attempts, locked_until FROM users WHERE username = 'wife'",
            params![],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    assert_eq!(row.get::<i64>("failed_login_attempts").unwrap(), 1);
    assert!(
        row.get::<Option<chrono::DateTime<chrono::Utc>>>("locked_until")
            .unwrap()
            .is_none()
    );
    // 올바른 비밀번호로 로그인 가능
    let ok = app
        .post(
            "/api/v1/auth/login",
            None,
            json!({"username": "wife", "password": "StrongPassword!1"}),
        )
        .await;
    assert_eq!(ok.status, 200, "{}", ok.text());

    // 다시 5회 연속 실패하면 잠긴다
    for _ in 0..5 {
        let r = app.post("/api/v1/auth/login", None, wrong.clone()).await;
        assert_eq!(r.status, 401);
    }
    let r = app.post("/api/v1/auth/login", None, wrong).await;
    assert_eq!(r.error_code(), "ACCOUNT_LOCKED");
}

/// Phase 54: 소비 `amount`·개봉 분할 `quantity` 도 Phase 50 수량 기준(반올림 후 `> 0`, 상한).
#[tokio::test]
async fn test_consume_and_open_amount_same_rule() {
    let app = TestApp::new().await;
    let (t, hh, loc) = setup(&app).await;
    let items = format!("/api/v1/households/{hh}/items");
    let t = Some(t.as_str());
    let r = app
        .post(
            &items,
            t,
            json!({"location_id": loc, "name": "우유", "quantity": 3}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    let item = r.json();
    let id = item["id"].as_i64().unwrap();
    let lot_id = item["lots"][0]["id"].as_i64().unwrap();

    let consume_paths = [
        format!("{items}/{id}/consume"),
        format!("{items}/{id}/lots/{lot_id}/consume"),
    ];
    for path in &consume_paths {
        // 반올림하면 0.00 → 422 (이전에는 0 만큼 소비한 이력이 남았다)
        let r = app.post(path, t, json!({"amount": 0.004})).await;
        assert_validation(&r, "greater_than", json!(["body", "amount"]));
        let r = app.post(path, t, json!({"amount": 0})).await;
        assert_validation(&r, "greater_than", json!(["body", "amount"]));
        // 상한 초과 (반올림 후 포함)
        let r = app.post(path, t, json!({"amount": "99999999.995"})).await;
        assert_validation(&r, "less_than_equal", json!(["body", "amount"]));
    }
    // lot_id 지정 품목 소비도 같은 검증
    let r = app
        .post(
            &consume_paths[0],
            t,
            json!({"lot_id": lot_id, "amount": 0.001}),
        )
        .await;
    assert_validation(&r, "greater_than", json!(["body", "amount"]));

    // 반올림한 값으로 소비 (0.505 → 0.50, ROUND_HALF_EVEN)
    let r = app
        .post(&consume_paths[0], t, json!({"amount": "0.505"}))
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    assert_eq!(r.json()["quantity"], 2.5);

    let open = format!("{items}/{id}/lots/{lot_id}/open");
    let r = app.post(&open, t, json!({"quantity": 0.004})).await;
    assert_validation(&r, "greater_than", json!(["body", "quantity"]));
    let r = app.post(&open, t, json!({"quantity": "100000000"})).await;
    assert_validation(&r, "less_than_equal", json!(["body", "quantity"]));
    // 정상 분할: 1.004 → 1.00 개봉, 1.50 남음
    let r = app.post(&open, t, json!({"quantity": "1.004"})).await;
    assert_eq!(r.status, 200, "{}", r.text());
    let lots = r.json()["lots"].clone();
    let mut qs: Vec<f64> = lots
        .as_array()
        .unwrap()
        .iter()
        .map(|l| l["quantity"].as_f64().unwrap())
        .collect();
    qs.sort_by(f64::total_cmp);
    assert_eq!(qs, vec![1.0, 1.5]);
}
