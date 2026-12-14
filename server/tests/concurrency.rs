//! Phase 51·60 — 같은 대상에 대한 동시 요청 안전성.
//!
//! Phase 60: 보관 장소 `restrict` 삭제와 품목 등록, 서로 반대 방향 상위 장소 이동, 같은 이름 카테고리
//! 동시 생성.
//!
//! Phase 63: 순서가 다른 여러 항목 `냉장고에 넣기`, 카테고리 삭제 vs `냉장고에 넣기`, 품목 이동 vs 장소 연쇄 삭제
//! (잠금 순서가 엇갈리면 PostgreSQL `40P01` → `500`), 잠금 만료 뒤 동시 로그인 실패 카운트.
//!
//! 요청을 `join_all` 로 동시에 보낸다. PostgreSQL(`TEST_PG_URL`)에서는 각 요청이 풀의 다른 연결에서
//! READ COMMITTED 트랜잭션으로 실행되므로, 품목 행 잠금·장보기 행 삭제 확인·가입 advisory lock 이
//! 없으면 실패한다. SQLite 에서는 `BEGIN IMMEDIATE` 로 직렬화되므로 같은 결과가 나와야 한다.

mod common;

use common::{TestApp, TestResponse};
use fridge_server::params;
use futures::future::join_all;
use serde_json::{Value, json};

const CODE: &str = "our-home-secret-2026";

async fn first_location(app: &TestApp, hh: i64) -> i64 {
    let mut tx = app.state.db.begin().await.unwrap();
    let id = tx
        .scalar_i64(
            "SELECT id FROM storage_locations WHERE household_id = $1 ORDER BY id LIMIT 1",
            params![hh],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    id
}

async fn count(app: &TestApp, sql: &str, hh: i64) -> i64 {
    let mut tx = app.state.db.begin().await.unwrap();
    let n = tx.scalar_i64(sql, params![hh]).await.unwrap();
    tx.commit().await.unwrap();
    n
}

/// 수량 5 품목 → (token, household_id, item_id, items 경로)
async fn item_with_quantity(app: &TestApp, lots: Option<Value>) -> (String, i64, i64, String) {
    let (t, hh) = app.seed_owner_household().await;
    let loc = first_location(app, hh).await;
    let items = format!("/api/v1/households/{hh}/items");
    let mut body = json!({
        "location_id": loc, "name": "계란", "category": "ETC", "unit": "개", "quantity": 5,
    });
    if let Some(l) = lots {
        body["lots"] = l;
    }
    let r = app.post(&items, Some(&t), body).await;
    assert_eq!(r.status, 201, "{}", r.text());
    let id = r.json()["id"].as_i64().unwrap();
    (t, hh, id, items)
}

fn statuses(rs: &[TestResponse]) -> Vec<u16> {
    let mut s: Vec<u16> = rs.iter().map(|r| r.status).collect();
    s.sort_unstable();
    s
}

/// 경합이 매번 겹치지는 않으므로 여러 번 반복해 잠금이 없을 때 실패할 확률을 높인다.
const ROUNDS: usize = 5;

#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
async fn concurrent_item_consumes_are_serialized() {
    let app = TestApp::new().await;
    let (t, _hh, first_id, items) = item_with_quantity(&app, None).await;
    let mut ids = vec![first_id];
    let loc = app
        .get(&format!("{items}/{first_id}"), Some(&t))
        .await
        .json()["location_id"]
        .clone();
    for _ in 1..ROUNDS {
        let body = json!({"location_id": loc, "name": "계란", "category": "ETC", "unit": "개", "quantity": 5});
        let r = app.post(&items, Some(&t), body).await;
        assert_eq!(r.status, 201, "{}", r.text());
        ids.push(r.json()["id"].as_i64().unwrap());
    }

    for id in ids {
        let url = format!("{items}/{id}/consume");
        // 5개 중 2개씩 동시에 두 번 → 1개 남아야 한다 (잠금이 없으면 둘 다 3을 씀)
        let rs = join_all((0..2).map(|_| app.post(&url, Some(&t), json!({"amount": 2})))).await;
        assert_eq!(
            statuses(&rs),
            vec![200, 200],
            "{:?}",
            rs.iter().map(TestResponse::text).collect::<Vec<_>>()
        );
        let item = app.get(&format!("{items}/{id}"), Some(&t)).await.json();
        assert_eq!(item["quantity"], json!(1.0));
        assert_eq!(item["lots"][0]["quantity"], json!(1.0));
    }
}

#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
async fn concurrent_lot_consumes_are_serialized() {
    let app = TestApp::new().await;
    let (t, _hh, id, items) =
        item_with_quantity(&app, Some(json!([{"quantity": 3}, {"quantity": 3}]))).await;
    let item = app.get(&format!("{items}/{id}"), Some(&t)).await.json();
    assert_eq!(item["quantity"], json!(6.0));
    // FIFO 는 첫 묶음부터 쓰므로 묶음 지정 소비는 두 번째 묶음을 대상으로 한다 (각 묶음 3 → 1)
    let lot_id = item["lots"][1]["id"].as_i64().unwrap();
    let lot_url = format!("{items}/{id}/lots/{lot_id}/consume");
    let item_url = format!("{items}/{id}/consume");

    // 묶음 소비 1개 ×2 + 품목 FIFO 소비 1개 ×2 를 동시에 → 6 - 4 = 2
    let mut futs = Vec::new();
    for _ in 0..2 {
        futs.push(app.post(&lot_url, Some(&t), json!({"amount": 1})));
        futs.push(app.post(&item_url, Some(&t), json!({"amount": 1})));
    }
    let rs = join_all(futs).await;
    assert_eq!(
        statuses(&rs),
        vec![200; 4],
        "{:?}",
        rs.iter().map(TestResponse::text).collect::<Vec<_>>()
    );
    let item = app.get(&format!("{items}/{id}"), Some(&t)).await.json();
    assert_eq!(item["quantity"], json!(2.0));
    let lot_sum: f64 = item["lots"]
        .as_array()
        .unwrap()
        .iter()
        .map(|l| l["quantity"].as_f64().unwrap())
        .sum();
    assert_eq!(lot_sum, 2.0);
    assert_eq!(item["lots"][0]["quantity"], json!(1.0));
    assert_eq!(item["lots"][1]["quantity"], json!(1.0));
}

#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
async fn concurrent_move_to_inventory_creates_one_item() {
    let app = TestApp::new().await;
    let (t, hh) = app.seed_owner_household().await;
    let loc = first_location(&app, hh).await;
    let base = format!("/api/v1/households/{hh}/shopping-items");
    let url = format!("{base}/move-to-inventory");

    for round in 0..ROUNDS {
        let s = app
            .post(
                &base,
                Some(&t),
                json!({"name": format!("우유{round}"), "category": "DAIRY", "quantity": 2, "unit": "팩"}),
            )
            .await
            .json();
        let body = json!({"items": [{"shopping_item_id": s["id"], "location_id": loc}]});

        // `냉장고에 넣기` 여러 번 누름 → 품목 1개, 나머지 요청은 409(진행 중 경합) 또는 404(이미 끝남)
        let rs = join_all((0..3).map(|_| app.post(&url, Some(&t), body.clone()))).await;
        let ok = rs.iter().filter(|r| r.status == 201).count();
        assert_eq!(
            ok,
            1,
            "{:?}",
            rs.iter().map(TestResponse::text).collect::<Vec<_>>()
        );
        for r in rs.iter().filter(|r| r.status != 201) {
            match r.status {
                409 => assert_eq!(r.error_code(), "SHOPPING_ITEM_ALREADY_MOVED"),
                404 => assert_eq!(r.error_code(), "SHOPPING_ITEM_NOT_FOUND"),
                other => panic!("unexpected status {other}: {}", r.text()),
            }
        }
    }
    let n_items = count(
        &app,
        "SELECT COUNT(*) FROM items WHERE household_id = $1",
        hh,
    )
    .await;
    assert_eq!(n_items, ROUNDS as i64);
    let n_lots = count(
        &app,
        "SELECT COUNT(*) FROM item_lots WHERE household_id = $1",
        hh,
    )
    .await;
    assert_eq!(n_lots, ROUNDS as i64);
    let n_shop = count(
        &app,
        "SELECT COUNT(*) FROM shopping_items WHERE household_id = $1",
        hh,
    )
    .await;
    assert_eq!(n_shop, 0);
}

#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
async fn concurrent_registrations_respect_user_cap() {
    let app = TestApp::with_settings(|s| s.family_registration_code = CODE.into()).await;
    // 상한 기본 2명 → 동시에 4명 가입해도 2명만 성공
    let rs = join_all((0..4).map(|i| {
        app.post(
            "/api/v1/auth/register",
            None,
            json!({
                "username": format!("member{i}"),
                "password": "password-1234",
                "nickname": format!("가족{i}"),
                "registration_code": CODE,
            }),
        )
    }))
    .await;
    assert_eq!(
        statuses(&rs),
        vec![201, 201, 403, 403],
        "{:?}",
        rs.iter().map(TestResponse::text).collect::<Vec<_>>()
    );
    for r in rs.iter().filter(|r| r.status == 403) {
        assert_eq!(r.error_code(), "REGISTRATION_CLOSED");
    }
    let mut tx = app.state.db.begin().await.unwrap();
    let n = tx
        .scalar_i64(
            "SELECT COUNT(id) FROM users WHERE username IS NOT NULL",
            params![],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    assert_eq!(n, 2);
}

// ---------------------------------------------------------------------------
// Phase 60 — 보관 장소·카테고리
// ---------------------------------------------------------------------------

async fn create_location(app: &TestApp, t: &str, hh: i64, name: &str) -> i64 {
    let r = app
        .post(
            &format!("/api/v1/households/{hh}/locations"),
            Some(t),
            json!({"name": name}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    r.json()["id"].as_i64().unwrap()
}

#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
async fn restrict_location_delete_never_cascades_concurrent_item() {
    let app = TestApp::new().await;
    let (t, hh) = app.seed_owner_household().await;
    let items = format!("/api/v1/households/{hh}/items");

    for round in 0..ROUNDS {
        let loc = create_location(&app, &t, hh, &format!("빈 칸{round}")).await;
        let del_url = format!("/api/v1/households/{hh}/locations/{loc}?strategy=restrict");
        let body = json!({
            "location_id": loc, "name": format!("두부{round}"), "category": "ETC", "unit": "모", "quantity": 1,
        });
        // 확인과 삭제 사이에 품목이 끼어들면 FK CASCADE 로 품목이 조용히 사라지던 경합
        let (del, created) = tokio::join!(
            app.delete(&del_url, Some(&t)),
            app.post(&items, Some(&t), body)
        );
        match (del.status, created.status) {
            (200, 404) => assert_eq!(created.error_code(), "LOCATION_NOT_FOUND"),
            (409, 201) => {
                assert_eq!(del.error_code(), "LOCATION_NOT_EMPTY");
                let id = created.json()["id"].as_i64().unwrap();
                let got = app.get(&format!("{items}/{id}"), Some(&t)).await;
                assert_eq!(got.status, 200, "item vanished: {}", got.text());
                assert_eq!(got.json()["location_id"], json!(loc));
            }
            other => panic!(
                "unexpected statuses {other:?}: delete={} item={}",
                del.text(),
                created.text()
            ),
        }
    }
}

#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
async fn opposite_parent_moves_cannot_create_cycle() {
    let app = TestApp::new().await;
    let (t, hh) = app.seed_owner_household().await;
    let base = format!("/api/v1/households/{hh}/locations");

    for round in 0..ROUNDS {
        let a = create_location(&app, &t, hh, &format!("A{round}")).await;
        let b = create_location(&app, &t, hh, &format!("B{round}")).await;
        // A → B 아래, B → A 아래를 동시에: 둘 다 순환 검사를 통과하면 두 장소가 트리에서 사라진다
        let (url_a, url_b) = (format!("{base}/{a}"), format!("{base}/{b}"));
        let (ra, rb) = tokio::join!(
            app.patch(&url_a, Some(&t), json!({"parent_id": b})),
            app.patch(&url_b, Some(&t), json!({"parent_id": a}))
        );
        let mut s = vec![ra.status, rb.status];
        s.sort_unstable();
        assert_eq!(s, vec![200, 400], "{} / {}", ra.text(), rb.text());
        let failed = if ra.status == 400 { &ra } else { &rb };
        assert_eq!(failed.error_code(), "LOCATION_CYCLE_DETECTED");
    }

    // 트리에 모든 장소가 남아 있어야 한다
    fn count_nodes(nodes: &Value) -> usize {
        nodes
            .as_array()
            .unwrap()
            .iter()
            .map(|n| 1 + count_nodes(&n["children"]))
            .sum()
    }
    let flat = app
        .get(&format!("{base}?format=flat"), Some(&t))
        .await
        .json();
    let tree = app.get(&base, Some(&t)).await.json();
    let n_db = count(
        &app,
        "SELECT COUNT(*) FROM storage_locations WHERE household_id = $1",
        hh,
    )
    .await;
    assert_eq!(flat.as_array().unwrap().len() as i64, n_db);
    assert_eq!(count_nodes(&tree) as i64, n_db);
}

#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
async fn concurrent_same_name_category_creates_one() {
    let app = TestApp::new().await;
    let (t, hh) = app.seed_owner_household().await;
    let url = format!("/api/v1/households/{hh}/categories");

    for round in 0..ROUNDS {
        let name = format!("간식{round}");
        let rs = join_all((0..2).map(|_| app.post(&url, Some(&t), json!({"name": name})))).await;
        assert_eq!(
            statuses(&rs),
            vec![201, 409],
            "{:?}",
            rs.iter().map(TestResponse::text).collect::<Vec<_>>()
        );
        let dup = rs.iter().find(|r| r.status == 409).unwrap();
        assert_eq!(dup.error_code(), "CATEGORY_NAME_DUPLICATE");
        let mut tx = app.state.db.begin().await.unwrap();
        let n = tx
            .scalar_i64(
                "SELECT COUNT(*) FROM household_categories WHERE household_id = $1 AND name = $2",
                params![hh, &name],
            )
            .await
            .unwrap();
        tx.commit().await.unwrap();
        assert_eq!(n, 1);
    }
}

/// 기본 카테고리가 없는 가구를 두 요청이 동시에 처음 조회해도 기본 카테고리를 한 번만 넣는다(500 없음).
#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
async fn concurrent_first_category_list_seeds_defaults_once() {
    let app = TestApp::new().await;
    let (t, hh) = app.seed_owner_household().await;
    let url = format!("/api/v1/households/{hh}/categories");

    for _ in 0..ROUNDS {
        let mut tx = app.state.db.begin().await.unwrap();
        tx.execute(
            "DELETE FROM household_categories WHERE household_id = $1",
            params![hh],
        )
        .await
        .unwrap();
        tx.commit().await.unwrap();

        let rs = join_all((0..3).map(|_| app.get(&url, Some(&t)))).await;
        assert_eq!(
            statuses(&rs),
            vec![200, 200, 200],
            "{:?}",
            rs.iter().map(TestResponse::text).collect::<Vec<_>>()
        );
        let lens: Vec<usize> = rs
            .iter()
            .map(|r| r.json().as_array().unwrap().len())
            .collect();
        assert!(lens.iter().all(|n| *n == lens[0] && *n > 0), "{lens:?}");
        assert_eq!(
            count(
                &app,
                "SELECT COUNT(*) FROM household_categories WHERE household_id = $1",
                hh
            )
            .await,
            lens[0] as i64
        );
    }
}

// ---------------------------------------------------------------------------
// Phase 63 — 잠금 순서 (교착 방지)
// ---------------------------------------------------------------------------

async fn create_shopping(app: &TestApp, t: &str, hh: i64, name: &str, category: &str) -> i64 {
    let r = app
        .post(
            &format!("/api/v1/households/{hh}/shopping-items"),
            Some(t),
            json!({"name": name, "category": category, "quantity": 1, "unit": "개"}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    r.json()["id"].as_i64().unwrap()
}

async fn create_item(app: &TestApp, t: &str, hh: i64, loc: i64, name: &str, category: &str) -> i64 {
    let r = app
        .post(
            &format!("/api/v1/households/{hh}/items"),
            Some(t),
            json!({"location_id": loc, "name": name, "category": category, "unit": "개", "quantity": 1}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    r.json()["id"].as_i64().unwrap()
}

#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
async fn opposite_order_move_to_inventory_does_not_deadlock() {
    let app = TestApp::new().await;
    let (t, hh) = app.seed_owner_household().await;
    let loc = first_location(&app, hh).await;
    let url = format!("/api/v1/households/{hh}/shopping-items/move-to-inventory");

    for round in 0..ROUNDS {
        // 1) 서로 반대 순서로 같은 두 품목에 합치기: [s1→A, s2→B] vs [s3→B, s4→A] → 둘 다 성공
        let a = create_item(&app, &t, hh, loc, &format!("사과{round}"), "ETC").await;
        let b = create_item(&app, &t, hh, loc, &format!("배{round}"), "ETC").await;
        let mut s = Vec::new();
        for i in 0..4 {
            s.push(create_shopping(&app, &t, hh, &format!("과일{round}-{i}"), "ETC").await);
        }
        let body1 = json!({"items": [
            {"shopping_item_id": s[0], "location_id": loc, "merge_into_item_id": a},
            {"shopping_item_id": s[1], "location_id": loc, "merge_into_item_id": b},
        ]});
        let body2 = json!({"items": [
            {"shopping_item_id": s[2], "location_id": loc, "merge_into_item_id": b},
            {"shopping_item_id": s[3], "location_id": loc, "merge_into_item_id": a},
        ]});
        let (r1, r2) = tokio::join!(
            app.post(&url, Some(&t), body1),
            app.post(&url, Some(&t), body2)
        );
        assert_eq!(
            (r1.status, r2.status),
            (201, 201),
            "{} / {}",
            r1.text(),
            r2.text()
        );
        for id in [a, b] {
            let item = app
                .get(&format!("/api/v1/households/{hh}/items/{id}"), Some(&t))
                .await
                .json();
            assert_eq!(item["lots"].as_array().unwrap().len(), 3, "{item}");
            assert_eq!(item["quantity"], json!(3.0));
        }

        // 2) 같은 장보기 행을 서로 반대 순서로: 한 요청만 성공, 다른 요청은 409(경합) 또는 404
        let s1 = create_shopping(&app, &t, hh, &format!("우유{round}"), "ETC").await;
        let s2 = create_shopping(&app, &t, hh, &format!("두유{round}"), "ETC").await;
        let body1 = json!({"items": [
            {"shopping_item_id": s1, "location_id": loc},
            {"shopping_item_id": s2, "location_id": loc},
        ]});
        let body2 = json!({"items": [
            {"shopping_item_id": s2, "location_id": loc},
            {"shopping_item_id": s1, "location_id": loc},
        ]});
        let (r1, r2) = tokio::join!(
            app.post(&url, Some(&t), body1),
            app.post(&url, Some(&t), body2)
        );
        let rs = [r1, r2];
        assert_eq!(
            rs.iter().filter(|r| r.status == 201).count(),
            1,
            "{:?}",
            rs.iter().map(TestResponse::text).collect::<Vec<_>>()
        );
        for r in rs.iter().filter(|r| r.status != 201) {
            match r.status {
                409 => assert_eq!(r.error_code(), "SHOPPING_ITEM_ALREADY_MOVED"),
                404 => assert_eq!(r.error_code(), "SHOPPING_ITEM_NOT_FOUND"),
                other => panic!("unexpected status {other}: {}", r.text()),
            }
        }
    }
    let n_shop = count(
        &app,
        "SELECT COUNT(*) FROM shopping_items WHERE household_id = $1",
        hh,
    )
    .await;
    assert_eq!(n_shop, 0);
    // 합치기 대상 2개 + 새 품목 2개 (라운드마다)
    let n_items = count(
        &app,
        "SELECT COUNT(*) FROM items WHERE household_id = $1",
        hh,
    )
    .await;
    assert_eq!(n_items, 4 * ROUNDS as i64);
}

#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
async fn category_delete_and_move_to_inventory_do_not_deadlock() {
    let app = TestApp::new().await;
    let (t, hh) = app.seed_owner_household().await;
    let loc = first_location(&app, hh).await;
    let cats = format!("/api/v1/households/{hh}/categories");
    let url = format!("/api/v1/households/{hh}/shopping-items/move-to-inventory");

    for round in 0..ROUNDS {
        let r = app
            .post(&cats, Some(&t), json!({"name": format!("임시{round}")}))
            .await;
        assert_eq!(r.status, 201, "{}", r.text());
        let (cat_id, code) = (
            r.json()["id"].as_i64().unwrap(),
            r.json()["code"].as_str().unwrap().to_string(),
        );
        let item = create_item(&app, &t, hh, loc, &format!("간장{round}"), &code).await;
        let shop = create_shopping(&app, &t, hh, &format!("간장{round}"), &code).await;
        let body = json!({"items": [
            {"shopping_item_id": shop, "location_id": loc, "merge_into_item_id": item},
        ]});
        // 장보기 행 → 품목 행(넣기) vs 품목 → 장보기(이전 카테고리 삭제) 순서로 잠그면 교착
        let del_url = format!("{cats}/{cat_id}");
        let (moved, deleted) = tokio::join!(
            app.post(&url, Some(&t), body),
            app.delete(&del_url, Some(&t))
        );
        assert_eq!(moved.status, 201, "{}", moved.text());
        assert_eq!(deleted.status, 200, "{}", deleted.text());
        let got = app
            .get(&format!("/api/v1/households/{hh}/items/{item}"), Some(&t))
            .await
            .json();
        assert_eq!(got["category"], json!("ETC"), "{got}");
        assert_eq!(got["lots"].as_array().unwrap().len(), 2, "{got}");
    }
}

#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
async fn item_move_and_cascade_location_delete_do_not_deadlock() {
    let app = TestApp::new().await;
    let (t, hh) = app.seed_owner_household().await;
    let base = format!("/api/v1/households/{hh}/locations");

    for round in 0..ROUNDS {
        let parent = create_location(&app, &t, hh, &format!("선반{round}")).await;
        let mut child = Vec::new();
        for i in 0..2 {
            let r = app
                .post(
                    &base,
                    Some(&t),
                    json!({"name": format!("칸{round}-{i}"), "parent_id": parent}),
                )
                .await;
            assert_eq!(r.status, 201, "{}", r.text());
            child.push(r.json()["id"].as_i64().unwrap());
        }
        let item = create_item(&app, &t, hh, child[0], &format!("김치{round}"), "ETC").await;
        let item_url = format!("/api/v1/households/{hh}/items/{item}");
        // 품목 → 장소(이동) vs 장소 → 품목(연쇄 삭제) 순서로 잠그면 교착
        let del_url = format!("{base}/{parent}?strategy=cascade");
        let (moved, deleted) = tokio::join!(
            app.patch(&item_url, Some(&t), json!({"location_id": child[1]})),
            app.delete(&del_url, Some(&t))
        );
        assert_eq!(deleted.status, 200, "{}", deleted.text());
        match moved.status {
            200 => {}
            404 => assert!(
                ["ITEM_NOT_FOUND", "LOCATION_NOT_FOUND"].contains(&moved.error_code().as_str()),
                "{}",
                moved.text()
            ),
            other => panic!("unexpected status {other}: {}", moved.text()),
        }
        // 어느 쪽이 먼저든 품목은 함께 삭제된다
        assert_eq!(app.get(&item_url, Some(&t)).await.status, 404);
    }

    // HTTP 로는 경합 창이 좁아 잘 겹치지 않으므로, PostgreSQL 에서는 연쇄 삭제의 잠금 순서(장소 `FOR UPDATE`
    // → 품목 삭제)를 직접 재현해 품목 수정이 그 사이에 끼어들게 한다.
    if app.state.db.kind() != fridge_server::db::DbKind::Postgres {
        return;
    }
    let parent = create_location(&app, &t, hh, "재현 선반").await;
    let mut child = Vec::new();
    for i in 0..2 {
        let r = app
            .post(
                &base,
                Some(&t),
                json!({"name": format!("재현 칸{i}"), "parent_id": parent}),
            )
            .await;
        child.push(r.json()["id"].as_i64().unwrap());
    }
    let item = create_item(&app, &t, hh, child[0], "재현 김치", "ETC").await;
    let item_url = format!("/api/v1/households/{hh}/items/{item}");
    let mut tx = app.state.db.begin().await.unwrap();
    tx.execute(
        "SELECT id FROM storage_locations WHERE id IN ($1, $2) ORDER BY id FOR UPDATE",
        params![child[0], child[1]],
    )
    .await
    .unwrap();
    let deleter = async move {
        // 품목 수정이 잠금을 기다리는 지점까지 가도록 잠시 기다린 뒤 품목을 지운다
        tokio::time::sleep(std::time::Duration::from_millis(300)).await;
        let r = tx
            .execute("DELETE FROM items WHERE id = $1", params![item])
            .await;
        tx.commit().await.unwrap();
        r
    };
    let (moved, deleted) = tokio::join!(
        app.patch(&item_url, Some(&t), json!({"location_id": child[1]})),
        deleter
    );
    assert_eq!(deleted.expect("deadlock in delete"), 1);
    assert_eq!(moved.status, 404, "{}", moved.text());
    assert_eq!(moved.error_code(), "ITEM_NOT_FOUND");
}

#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
async fn concurrent_failures_after_lock_expiry_all_count() {
    let app = TestApp::with_settings(|s| {
        s.family_registration_code = CODE.into();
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
                "username": "wife", "password": "StrongPassword!1",
                "nickname": "아내", "registration_code": CODE,
            }),
        )
        .await;
    assert_eq!(reg.status, 201, "{}", reg.text());
    // 5회 실패로 잠긴 뒤 잠금이 끝난 상태
    let mut tx = app.state.db.begin().await.unwrap();
    tx.execute(
        "UPDATE users SET failed_login_attempts = 5, locked_until = $1 WHERE username = 'wife'",
        params![fridge_server::time::utc_now() - chrono::Duration::seconds(1)],
    )
    .await
    .unwrap();
    tx.commit().await.unwrap();

    // 잠금 만료 뒤 동시에 3번 틀리면 모두 "첫 실패"로 1회만 세던 경합 → 3회로 센다
    let wrong = json!({"username": "wife", "password": "WrongPassword!"});
    let rs = join_all((0..3).map(|_| app.post("/api/v1/auth/login", None, wrong.clone()))).await;
    assert_eq!(statuses(&rs), vec![401, 401, 401]);
    let mut tx = app.state.db.begin().await.unwrap();
    let row = tx
        .fetch_one(
            "SELECT failed_login_attempts, locked_until FROM users WHERE username = 'wife'",
            params![],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    assert_eq!(row.get::<i64>("failed_login_attempts").unwrap(), 3);
    assert!(
        row.get::<Option<chrono::DateTime<chrono::Utc>>>("locked_until")
            .unwrap()
            .is_none()
    );
}
