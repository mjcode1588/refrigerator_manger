//! Phase 59 — 소유자 없는 가구 방지·소유자 넘기기.
//!
//! - 마지막 구성원이 나가면 남은 초대 코드를 지우고, 소유자가 없는 가구에는 참여할 수 없다.
//! - `PATCH /households/{id}/members/{user_id}` `{"role":"OWNER"}` 로 방장을 넘긴다.
//! - 마지막 소유자의 탈퇴와 초대 코드 참여가 동시에 와도 소유자 없는 구성원이 생기지 않는다
//!   (PostgreSQL 은 가구 행 `FOR UPDATE`, SQLite 는 `BEGIN IMMEDIATE`).

mod common;

use common::{TestApp, TestResponse};
use fridge_server::params;
use futures::future::join_all;
use serde_json::json;

async fn app() -> TestApp {
    TestApp::with_settings(|s| s.rate_limit_enabled = false).await
}

async fn count(app: &TestApp, sql: &str, hh: i64) -> i64 {
    let mut tx = app.state.db.begin().await.unwrap();
    let n = tx.scalar_i64(sql, params![hh]).await.unwrap();
    tx.commit().await.unwrap();
    n
}

async fn invite(app: &TestApp, hh: i64, token: &str) -> String {
    let r = app
        .post(
            &format!("/api/v1/households/{hh}/invites"),
            Some(token),
            json!({"max_uses": 5}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    r.json()["code"].as_str().unwrap().to_string()
}

async fn join(app: &TestApp, token: &str, code: &str) -> TestResponse {
    app.post(
        "/api/v1/households/join",
        Some(token),
        json!({"code": code}),
    )
    .await
}

async fn user_id(app: &TestApp, token: &str) -> i64 {
    app.get("/api/v1/users/me", Some(token)).await.json()["id"]
        .as_i64()
        .unwrap()
}

fn member_path(hh: i64, uid: i64) -> String {
    format!("/api/v1/households/{hh}/members/{uid}")
}

const INVITES: &str = "SELECT COUNT(*) FROM invite_codes WHERE household_id = $1";
const MEMBERS: &str = "SELECT COUNT(*) FROM household_members WHERE household_id = $1";
const OWNERS: &str =
    "SELECT COUNT(*) FROM household_members WHERE household_id = $1 AND role = 'OWNER'";

#[tokio::test]
async fn sole_owner_leaving_removes_invites_and_blocks_join() {
    let app = app().await;
    let (owner, hh) = app.setup_household().await;
    let owner_id = user_id(&app, &owner).await;
    let code = invite(&app, hh, &owner).await;
    invite(&app, hh, &owner).await;
    assert_eq!(count(&app, INVITES, hh).await, 2);

    let r = app.delete(&member_path(hh, owner_id), Some(&owner)).await;
    assert_eq!(r.status, 200, "{}", r.text());
    // 초대 코드는 지우고 가구 데이터(가구 행·보관 장소)는 남긴다
    assert_eq!(count(&app, INVITES, hh).await, 0);
    assert_eq!(count(&app, MEMBERS, hh).await, 0);
    assert_eq!(
        count(&app, "SELECT COUNT(*) FROM households WHERE id = $1", hh).await,
        1
    );
    assert!(
        count(
            &app,
            "SELECT COUNT(*) FROM storage_locations WHERE household_id = $1",
            hh
        )
        .await
            > 0
    );

    // 예전 초대 코드로는 들어갈 수 없다
    let (_, joiner) = app.seed_user("지영", None).await;
    let r = join(&app, &joiner, &code).await;
    assert_eq!(r.status, 404, "{}", r.text());
    assert_eq!(r.error_code(), "INVALID_INVITE_CODE");
    assert_eq!(count(&app, MEMBERS, hh).await, 0);
}

#[tokio::test]
async fn join_household_without_owner_is_rejected() {
    // Phase 59 이전에 만들어진 소유자 없는 가구(초대 코드가 남은 상태)
    let app = app().await;
    let (owner_id, owner) = app.seed_user("민수", None).await;
    let hh = app.seed_household(owner_id, "우리집").await;
    let code = invite(&app, hh, &owner).await;
    let (member_id, _) = app.seed_user("지영", None).await;
    app.seed_member(hh, member_id).await;
    let mut tx = app.state.db.begin().await.unwrap();
    tx.execute(
        "DELETE FROM household_members WHERE household_id = $1 AND role = 'OWNER'",
        params![hh],
    )
    .await
    .unwrap();
    tx.commit().await.unwrap();

    let (_, joiner) = app.seed_user("철수", None).await;
    let r = join(&app, &joiner, &code).await;
    assert_eq!(r.status, 409, "{}", r.text());
    assert_eq!(r.error_code(), "HOUSEHOLD_HAS_NO_OWNER");
    assert_eq!(count(&app, MEMBERS, hh).await, 1);
    // 사용 횟수도 차감되지 않는다
    assert_eq!(
        count(
            &app,
            "SELECT COALESCE(SUM(used_count), 0) FROM invite_codes WHERE household_id = $1",
            hh
        )
        .await,
        0
    );
}

#[tokio::test]
async fn transfer_ownership_then_former_owner_can_leave() {
    let app = app().await;
    let (owner, hh) = app.setup_household().await;
    let owner_id = user_id(&app, &owner).await;
    let code = invite(&app, hh, &owner).await;
    let (a_id, a) = app.seed_user("지영", None).await;
    let (b_id, b) = app.seed_user("철수", None).await;
    assert_eq!(join(&app, &a, &code).await.status, 200);
    assert_eq!(join(&app, &b, &code).await.status, 200);

    // 넘기기 전에는 떠날 수 없다
    let r = app.delete(&member_path(hh, owner_id), Some(&owner)).await;
    assert_eq!(r.error_code(), "LAST_OWNER_CANNOT_LEAVE");

    let r = app
        .patch(
            &member_path(hh, a_id),
            Some(&owner),
            json!({"role": "OWNER"}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let members = r.json();
    let roles: Vec<(i64, String)> = members
        .as_array()
        .unwrap()
        .iter()
        .map(|m| {
            (
                m["user_id"].as_i64().unwrap(),
                m["role"].as_str().unwrap().to_string(),
            )
        })
        .collect();
    assert_eq!(
        roles,
        vec![
            (owner_id, "MEMBER".to_string()),
            (a_id, "OWNER".to_string()),
            (b_id, "MEMBER".to_string()),
        ]
    );
    assert_eq!(count(&app, OWNERS, hh).await, 1);
    // 가구 목록의 role 도 바뀐다
    let list = app.get("/api/v1/households", Some(&a)).await.json();
    assert_eq!(list[0]["role"], "OWNER");

    // 이전 방장은 더 이상 방장 권한이 없다
    let r = app
        .post(
            &format!("/api/v1/households/{hh}/invites"),
            Some(&owner),
            json!({}),
        )
        .await;
    assert_eq!(r.status, 403);
    let r = app
        .patch(
            &member_path(hh, b_id),
            Some(&owner),
            json!({"role": "OWNER"}),
        )
        .await;
    assert_eq!(r.status, 403);
    // 새 방장은 초대 코드를 만들 수 있다
    invite(&app, hh, &a).await;

    // 이전 방장은 이제 나갈 수 있다
    let r = app.delete(&member_path(hh, owner_id), Some(&owner)).await;
    assert_eq!(r.status, 200, "{}", r.text());
    assert_eq!(count(&app, MEMBERS, hh).await, 2);
    // 다른 구성원이 남아 있으므로 초대 코드는 그대로
    assert!(count(&app, INVITES, hh).await > 0);

    // 활동 기록
    let mut tx = app.state.db.begin().await.unwrap();
    let row = tx
        .fetch_one(
            "SELECT actor_user_id, entity_type, entity_id, detail_json FROM activity_logs \
             WHERE household_id = $1 AND action_type = 'OWNER_TRANSFERRED'",
            params![hh],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    assert_eq!(row.get::<i64>("actor_user_id").unwrap(), owner_id);
    assert_eq!(row.get::<String>("entity_type").unwrap(), "MEMBER");
    assert_eq!(row.get::<i64>("entity_id").unwrap(), a_id);
    assert_eq!(
        row.get::<String>("detail_json").unwrap(),
        format!(r#"{{"from_user_id": {owner_id}, "to_user_id": {a_id}}}"#)
    );
}

#[tokio::test]
async fn transfer_ownership_errors() {
    let app = app().await;
    let (owner, hh) = app.setup_household().await;
    let owner_id = user_id(&app, &owner).await;
    let (a_id, a) = app.seed_user("지영", None).await;
    app.seed_member(hh, a_id).await;
    let (outsider_id, outsider) = app.seed_user("철수", None).await;

    // 구성원(MEMBER)은 넘길 수 없다
    let r = app
        .patch(
            &member_path(hh, owner_id),
            Some(&a),
            json!({"role": "OWNER"}),
        )
        .await;
    assert_eq!(r.status, 403);
    assert_eq!(r.error_code(), "FORBIDDEN");
    // 가구 밖 사용자
    let r = app
        .patch(
            &member_path(hh, a_id),
            Some(&outsider),
            json!({"role": "OWNER"}),
        )
        .await;
    assert_eq!(r.status, 403);
    // 구성원이 아닌 대상
    let r = app
        .patch(
            &member_path(hh, outsider_id),
            Some(&owner),
            json!({"role": "OWNER"}),
        )
        .await;
    assert_eq!(r.status, 404);
    assert_eq!(r.error_code(), "MEMBER_NOT_FOUND");
    let r = app
        .patch(
            &member_path(hh, 999_999),
            Some(&owner),
            json!({"role": "OWNER"}),
        )
        .await;
    assert_eq!(r.status, 404);
    // 자기 자신
    let r = app
        .patch(
            &member_path(hh, owner_id),
            Some(&owner),
            json!({"role": "OWNER"}),
        )
        .await;
    assert_eq!(r.status, 400);
    assert_eq!(r.error_code(), "CANNOT_TRANSFER_TO_SELF");
    // OWNER 외 역할·형식 오류
    for body in [
        json!({"role": "MEMBER"}),
        json!({"role": "owner"}),
        json!({}),
        json!({"role": 1}),
    ] {
        let r = app.patch(&member_path(hh, a_id), Some(&owner), body).await;
        assert_eq!(r.status, 422, "{}", r.text());
    }
    let r = app
        .patch(
            &format!("/api/v1/households/{hh}/members/abc"),
            Some(&owner),
            json!({"role": "OWNER"}),
        )
        .await;
    assert_eq!(r.status, 422);
    // 아무것도 바뀌지 않았다
    assert_eq!(count(&app, OWNERS, hh).await, 1);
    assert_eq!(
        count(
            &app,
            "SELECT COUNT(*) FROM activity_logs WHERE household_id = $1 AND action_type = 'OWNER_TRANSFERRED'",
            hh
        )
        .await,
        0
    );
}

/// 경합이 매번 겹치지는 않으므로 여러 번 반복한다.
const ROUNDS: usize = 8;

#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
async fn sole_owner_leave_and_join_do_not_leave_ownerless_members() {
    let app = app().await;
    for round in 0..ROUNDS {
        let (owner_id, owner) = app.seed_user(&format!("방장{round}"), None).await;
        let hh = app.seed_household(owner_id, "우리집").await;
        let code = invite(&app, hh, &owner).await;
        let (_, joiner) = app.seed_user(&format!("참여{round}"), None).await;

        let leave_path = member_path(hh, owner_id);
        let (leave, joined) = futures::join!(
            app.delete(&leave_path, Some(&owner)),
            join(&app, &joiner, &code)
        );
        let members = count(&app, MEMBERS, hh).await;
        let owners = count(&app, OWNERS, hh).await;
        let detail = format!(
            "round {round}: leave {} / join {}",
            leave.text(),
            joined.text()
        );
        if leave.status == 200 {
            // 탈퇴가 먼저: 참여는 거부되고 가구는 비어 있으며 초대 코드도 없다
            assert!(matches!(joined.status, 404 | 409), "{detail}");
            assert_eq!(members, 0, "{detail}");
            assert_eq!(count(&app, INVITES, hh).await, 0, "{detail}");
        } else {
            // 참여가 먼저: 마지막 소유자는 떠날 수 없다
            assert_eq!(leave.error_code(), "LAST_OWNER_CANNOT_LEAVE", "{detail}");
            assert_eq!(joined.status, 200, "{detail}");
            assert_eq!(members, 2, "{detail}");
        }
        assert!(members == 0 || owners == 1, "{detail}");
    }
}

#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
async fn concurrent_transfers_keep_single_owner() {
    let app = app().await;
    for round in 0..ROUNDS {
        let (owner_id, owner) = app.seed_user(&format!("방장{round}"), None).await;
        let hh = app.seed_household(owner_id, "우리집").await;
        let (a_id, _) = app.seed_user("지영", None).await;
        let (b_id, _) = app.seed_user("철수", None).await;
        app.seed_member(hh, a_id).await;
        app.seed_member(hh, b_id).await;
        let (pa, pb) = (member_path(hh, a_id), member_path(hh, b_id));
        let rs = join_all([
            app.patch(&pa, Some(&owner), json!({"role": "OWNER"})),
            app.patch(&pb, Some(&owner), json!({"role": "OWNER"})),
        ])
        .await;
        let mut st: Vec<u16> = rs.iter().map(|r| r.status).collect();
        st.sort_unstable();
        assert_eq!(
            st,
            vec![200, 403],
            "{:?}",
            rs.iter().map(TestResponse::text).collect::<Vec<_>>()
        );
        assert_eq!(count(&app, OWNERS, hh).await, 1);
    }
}
