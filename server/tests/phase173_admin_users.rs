//! Phase 173·174 — 계정 목록·삭제 명령, 없는 아이디 로그인 잠금.

mod common;

use common::TestApp;
use fridge_server::admin_users::{DeleteUserError, USER_REFERENCES, delete_user, list_users};
use fridge_server::db::DbKind;
use fridge_server::params;
use serde_json::json;

async fn scalar(app: &TestApp, sql: &str) -> i64 {
    let mut tx = app.state.db.begin().await.unwrap();
    let n = tx.scalar_i64(sql, params![]).await.unwrap();
    tx.commit().await.unwrap();
    n
}

async fn role(app: &TestApp, household: i64, user: i64) -> Option<String> {
    let mut tx = app.state.db.begin().await.unwrap();
    let row = tx
        .fetch_optional(
            "SELECT role FROM household_members WHERE household_id = $1 AND user_id = $2",
            params![household, user],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    row.map(|r| r.get("role").unwrap())
}

/// 자동으로 정리되지 않는 `users` 참조가 새로 생기면 목록에 넣도록 실제 스키마와 비교한다.
#[tokio::test]
async fn reference_list_matches_schema() {
    let app = TestApp::new().await;
    let sql = match app.state.db.kind() {
        DbKind::Postgres => {
            "SELECT c.conrelid::regclass::text AS tbl, a.attname::text AS col FROM pg_constraint c \
             JOIN pg_attribute a ON a.attrelid = c.conrelid AND a.attnum = c.conkey[1] \
             WHERE c.contype = 'f' AND c.confrelid = 'users'::regclass AND c.confdeltype IN ('a', 'r')"
        }
        DbKind::Sqlite => {
            "SELECT m.name AS tbl, f.\"from\" AS col FROM sqlite_master m, \
             pragma_foreign_key_list(m.name) f WHERE m.type = 'table' AND f.\"table\" = 'users' \
             AND f.on_delete IN ('NO ACTION', 'RESTRICT')"
        }
    };
    let mut tx = app.state.db.begin().await.unwrap();
    let mut actual: Vec<(String, String)> = tx
        .fetch_all(sql, params![])
        .await
        .unwrap()
        .iter()
        .map(|r| (r.get("tbl").unwrap(), r.get("col").unwrap()))
        .collect();
    tx.commit().await.unwrap();
    let mut listed: Vec<(String, String)> = USER_REFERENCES
        .iter()
        .map(|(t, c)| (t.to_string(), c.to_string()))
        .collect();
    actual.sort();
    listed.sort();
    assert_eq!(actual, listed);
}

#[tokio::test]
async fn deletes_account_and_keeps_household_data() {
    let app = TestApp::new().await;
    let (old, old_token) = app.seed_user("mj", Some("old_id")).await;
    let (keep, _) = app.seed_user("도비", Some("keep_id")).await;
    let (son, _) = app.seed_user("아들", Some("son_id")).await;
    // 혼자 쓰던 가구, 도비와 함께 쓰는 가구, 아들과만 쓰는 가구
    let alone = app.seed_household(old, "혼자").await;
    let shared = app.seed_household(old, "함께").await;
    app.seed_member(shared, keep).await;
    let with_son = app.seed_household(old, "아들과").await;
    app.seed_member(with_son, son).await;
    let r = app
        .post(
            &format!("/api/v1/households/{alone}/shopping-items"),
            Some(&old_token),
            json!({"name": "우유"}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());

    let r = app
        .post(
            &format!("/api/v1/households/{shared}/invites"),
            Some(&old_token),
            json!({}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());

    // 미리보기는 아무것도 바꾸지 않는다
    let preview = delete_user(&app.state.db, "old_id", "keep_id", false)
        .await
        .unwrap();
    assert!(!preview.executed);
    assert_eq!(list_users(&app.state.db).await.unwrap().len(), 3);
    assert_eq!(role(&app, alone, keep).await, None);

    let done = delete_user(&app.state.db, " OLD_ID ", "keep_id", true)
        .await
        .unwrap();
    assert_eq!(done.moved_records, preview.moved_records);
    assert!(done.moved_records >= 4, "{done:?}");
    assert_eq!(done.taken_over, vec!["혼자", "함께"]);
    assert_eq!(done.promoted, vec!["아들과"]);

    let users = list_users(&app.state.db).await.unwrap();
    assert_eq!(users.iter().map(|u| u.id).collect::<Vec<_>>(), [keep, son]);
    assert_eq!(
        users[0].to_string(),
        format!("{keep} | keep_id | 도비 | 혼자(방장, 1명) | 함께(방장, 1명)")
    );
    assert_eq!(role(&app, with_son, son).await.as_deref(), Some("OWNER"));
    assert_eq!(scalar(&app, "SELECT COUNT(*) FROM shopping_items").await, 1);
    // 지운 사람이 가진 초대 코드로 다시 들어올 수 없다
    assert_eq!(scalar(&app, "SELECT COUNT(*) FROM invite_codes").await, 0);
    // 지운 계정의 로그인은 바로 끊긴다
    assert_eq!(
        app.get("/api/v1/users/me", Some(&old_token)).await.status,
        401
    );
}

#[tokio::test]
async fn refuses_unknown_or_same_account() {
    let app = TestApp::new().await;
    app.seed_user("mj", Some("only_id")).await;
    let db = &app.state.db;
    assert!(matches!(
        delete_user(db, "nobody", "only_id", true).await,
        Err(DeleteUserError::UnknownUser(n)) if n == "nobody"
    ));
    assert!(matches!(
        delete_user(db, "only_id", "nobody", true).await,
        Err(DeleteUserError::UnknownUser(_))
    ));
    assert!(matches!(
        delete_user(db, "only_id", "Only_ID", true).await,
        Err(DeleteUserError::SameUser)
    ));
    assert_eq!(list_users(db).await.unwrap().len(), 1);
}

/// 틀린 비밀번호를 되풀이해도 있는 아이디와 없는 아이디의 응답이 똑같다.
#[tokio::test]
async fn login_answers_do_not_reveal_which_names_exist() {
    let app = TestApp::with_settings(|s| {
        s.auth_max_failed_attempts = 3;
        s.family_registration_code = "code-for-test".into();
    })
    .await;
    let r = app
        .post(
            "/api/v1/auth/register",
            None,
            json!({"username": "realname", "password": "password1234", "nickname": "나",
                   "registration_code": "code-for-test"}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    let mut answers = vec![];
    for name in ["realname", "ghostname"] {
        let mut seen = vec![];
        for _ in 0..5 {
            let r = app
                .post(
                    "/api/v1/auth/login",
                    None,
                    json!({"username": name, "password": "wrong-password"}),
                )
                .await;
            seen.push((r.status, r.json()["error"]["message"].clone()));
        }
        answers.push(seen);
    }
    assert_eq!(answers[0], answers[1]);
    assert_eq!(answers[0][2].0, 401);
    assert_eq!(answers[0][3].0, 429);
}
