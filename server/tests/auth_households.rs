//! `tests/test_auth_and_households.py` 포팅 + auth/households 라우터 계약 테스트.

mod common;

use common::{TestApp, TestResponse};
use fridge_server::params;
use serde_json::{Value, json};

const CODE: &str = "our-home-secret-2026";

async fn family_app() -> TestApp {
    TestApp::with_settings(|s| s.family_registration_code = CODE.into()).await
}

async fn register(app: &TestApp, username: &str, password: &str, nickname: &str) -> TestResponse {
    app.post(
        "/api/v1/auth/register",
        None,
        json!({
            "username": username,
            "password": password,
            "nickname": nickname,
            "registration_code": CODE,
        }),
    )
    .await
}

async fn dev_login_full(app: &TestApp, nickname: &str) -> Value {
    let r = app
        .post(
            "/api/v1/auth/dev-login",
            None,
            json!({"nickname": nickname}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    r.json()
}

fn keys(v: &Value) -> Vec<String> {
    v.as_object().unwrap().keys().cloned().collect()
}

#[tokio::test]
async fn test_register_login_and_refresh_rotation() {
    let app = family_app().await;
    let reg = register(&app, "Husband_01", "StrongPassword!1", "남편").await;
    assert_eq!(reg.status, 201, "{}", reg.text());
    let reg_data = reg.json();
    assert_eq!(reg_data["user"]["nickname"], "남편");

    // 대소문자 구분 없이 로그인 가능
    let bad = app
        .post(
            "/api/v1/auth/login",
            None,
            json!({"username": "husband_01", "password": "WrongPassword!"}),
        )
        .await;
    assert_eq!(bad.status, 401);
    assert_eq!(bad.error_code(), "INVALID_CREDENTIALS");

    let ok = app
        .post(
            "/api/v1/auth/login",
            None,
            json!({"username": "husband_01", "password": "StrongPassword!1"}),
        )
        .await;
    assert_eq!(ok.status, 200, "{}", ok.text());
    let refresh1 = ok.json()["refresh_token"].as_str().unwrap().to_string();

    // Refresh token rotation
    let refreshed = app
        .post(
            "/api/v1/auth/refresh",
            None,
            json!({"refresh_token": refresh1}),
        )
        .await;
    assert_eq!(refreshed.status, 200);
    let refresh2 = refreshed.json()["refresh_token"]
        .as_str()
        .unwrap()
        .to_string();
    assert_ne!(refresh2, refresh1);

    // Phase 76: 후속 토큰(refresh2)을 쓴 뒤에는 회전된 토큰 재사용은 실패해야 한다
    // (후속 토큰이 살아 있는 유예 시간 안 재시도는 응답 유실로 보고 다시 발급 — auth_security.rs)
    let refresh3 = app
        .post(
            "/api/v1/auth/refresh",
            None,
            json!({"refresh_token": refresh2}),
        )
        .await;
    assert_eq!(refresh3.status, 200);
    let reused = app
        .post(
            "/api/v1/auth/refresh",
            None,
            json!({"refresh_token": refresh1}),
        )
        .await;
    assert_eq!(reused.status, 401);

    let access = refreshed.json()["access_token"]
        .as_str()
        .unwrap()
        .to_string();
    let me = app.get("/api/v1/users/me", Some(&access)).await;
    assert_eq!(me.status, 200);
    assert_eq!(me.json()["nickname"], "남편");
}

#[tokio::test]
async fn test_household_invite_and_permissions() {
    let app = family_app().await;
    let owner = register(&app, "husband", "StrongPassword!1", "남편")
        .await
        .json();
    let member = register(&app, "wife", "StrongPassword!2", "아내")
        .await
        .json();
    let owner_t = owner["access_token"].as_str().unwrap();
    let member_t = member["access_token"].as_str().unwrap();

    let hh = app
        .post(
            "/api/v1/households",
            Some(owner_t),
            json!({"name": "우리집", "create_default_locations": true}),
        )
        .await;
    assert_eq!(hh.status, 201);
    let hh_id = hh.json()["id"].as_i64().unwrap();

    // Non-member cannot access household resources
    // (Python 원본은 /locations 를 사용; 이 파트에서는 같은 의존성을 쓰는 /members 로 검증)
    let forbidden = app
        .get(
            &format!("/api/v1/households/{hh_id}/members"),
            Some(member_t),
        )
        .await;
    assert_eq!(forbidden.status, 403);
    assert_eq!(forbidden.error_code(), "FORBIDDEN");

    let inv = app
        .post(
            &format!("/api/v1/households/{hh_id}/invites"),
            Some(owner_t),
            json!({"expires_in_hours": 24, "max_uses": 2}),
        )
        .await;
    assert_eq!(inv.status, 201);
    let code = inv.json()["code"].as_str().unwrap().to_string();

    let join = app
        .post(
            "/api/v1/households/join",
            Some(member_t),
            json!({"code": code}),
        )
        .await;
    assert_eq!(join.status, 200);
    assert_eq!(join.json()["role"], "MEMBER");

    // Member cannot issue invite code (OWNER only)
    let member_inv = app
        .post(
            &format!("/api/v1/households/{hh_id}/invites"),
            Some(member_t),
            json!({"expires_in_hours": 24, "max_uses": 2}),
        )
        .await;
    assert_eq!(member_inv.status, 403);

    // Activity log recorded JOINED (Python 원본은 /activities API 로 확인; 여기서는 DB 직접 확인)
    let mut tx = app.state.db.begin().await.unwrap();
    let rows = tx
        .fetch_all(
            "SELECT action_type, entity_type, detail_json FROM activity_logs WHERE household_id = $1",
            params![hh_id],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    assert!(rows.iter().any(|r| {
        r.get::<String>("action_type").unwrap() == "JOINED"
            && r.get::<String>("entity_type").unwrap() == "MEMBER"
            && r.get::<String>("detail_json").unwrap() == r#"{"nickname": "아내"}"#
    }));
}

#[tokio::test]
async fn token_response_shape_and_field_order() {
    let app = TestApp::new().await;
    let r = app
        .post(
            "/api/v1/auth/dev-login",
            None,
            json!({"nickname": "  민수  ", "email": "minsu@example.com"}),
        )
        .await;
    assert_eq!(r.status, 200);
    let body = r.json();
    assert_eq!(
        keys(&body),
        [
            "access_token",
            "refresh_token",
            "token_type",
            "expires_in",
            "user"
        ]
    );
    assert_eq!(body["token_type"], "bearer");
    assert_eq!(body["expires_in"], 30 * 60);
    assert_eq!(keys(&body["user"]), ["id", "nickname", "email"]);
    assert_eq!(body["user"]["nickname"], "민수");
    assert_eq!(body["refresh_token"].as_str().unwrap().len(), 64);

    // 같은 닉네임(대소문자/공백 무시)은 같은 사용자
    let again = app
        .post(
            "/api/v1/auth/dev-login",
            None,
            json!({"nickname": "민수", "email": null}),
        )
        .await
        .json();
    assert_eq!(again["user"]["id"], body["user"]["id"]);
    assert_eq!(again["user"]["email"], "minsu@example.com");

    // email 생략 시 null 로 직렬화
    let other = dev_login_full(&app, "Bob").await;
    assert_eq!(other["user"]["email"], Value::Null);
    let same = dev_login_full(&app, "  BOB ").await;
    assert_eq!(same["user"]["id"], other["user"]["id"]);
    assert_eq!(same["user"]["nickname"], "Bob");
}

#[tokio::test]
async fn dev_login_disabled_and_validation() {
    let app = TestApp::with_settings(|s| s.allow_dev_login = false).await;
    let r = app
        .post("/api/v1/auth/dev-login", None, json!({"nickname": "x"}))
        .await;
    assert_eq!(r.status, 404);
    assert_eq!(r.error_code(), "NOT_FOUND");
    assert_eq!(
        r.json()["error"]["message"],
        "체험 로그인이 비활성화되어 있습니다."
    );

    let app = TestApp::new().await;
    for body in [
        json!({"nickname": "   "}),
        json!({}),
        json!({"nickname": 1}),
        json!({"nickname": "x".repeat(101)}),
        json!({"nickname": "ok", "email": "e".repeat(256)}),
    ] {
        let r = app.post("/api/v1/auth/dev-login", None, body).await;
        assert_eq!(r.status, 422, "{}", r.text());
    }
}

#[tokio::test]
async fn register_validation_errors() {
    let app = family_app().await;
    let base = json!({
        "username": "husband",
        "password": "StrongPassword!1",
        "nickname": "남편",
        "registration_code": CODE,
    });
    let cases = [
        ("username", json!("ab")),
        ("username", json!("bad name")),
        ("username", json!("x".repeat(33))),
        ("password", json!("short")),
        ("password", json!("p".repeat(129))),
        ("nickname", json!("   ")),
        ("registration_code", json!("  ")),
    ];
    for (field, val) in cases {
        let mut b = base.clone();
        b[field] = val;
        let r = app.post("/api/v1/auth/register", None, b).await;
        assert_eq!(r.status, 422, "{field}: {}", r.text());
    }
    // 공백만 있는 비밀번호(8자 이상) → 400
    let mut b = base.clone();
    b["password"] = json!("        ");
    let r = app.post("/api/v1/auth/register", None, b).await;
    assert_eq!(r.status, 400);
    assert_eq!(r.error_code(), "INVALID_PASSWORD");

    // 등록코드는 앞뒤 공백 무시
    let mut b = base.clone();
    b["registration_code"] = json!(format!("  {CODE} "));
    b["nickname"] = json!("  남편 ");
    let r = app.post("/api/v1/auth/register", None, b).await;
    assert_eq!(r.status, 201, "{}", r.text());
    assert_eq!(r.json()["user"]["nickname"], "남편");
    assert_eq!(r.json()["user"]["email"], Value::Null);
}

#[tokio::test]
async fn login_unknown_user_and_success_resets_counter() {
    let app = TestApp::with_settings(|s| {
        s.family_registration_code = CODE.into();
        s.rate_limit_enabled = false;
        s.auth_max_failed_attempts = 3;
    })
    .await;
    let r = app
        .post(
            "/api/v1/auth/login",
            None,
            json!({"username": "ghost", "password": "whatever1"}),
        )
        .await;
    assert_eq!(r.status, 401);
    assert_eq!(r.error_code(), "INVALID_CREDENTIALS");

    // dev-login 사용자(비밀번호 없음)도 로그인 불가
    dev_login_full(&app, "ghost").await;
    let r = app
        .post(
            "/api/v1/auth/login",
            None,
            json!({"username": "ghost", "password": "whatever1"}),
        )
        .await;
    assert_eq!(r.status, 401);

    register(&app, "husband", "StrongPassword!1", "남편").await;
    for _ in 0..2 {
        let r = app
            .post(
                "/api/v1/auth/login",
                None,
                json!({"username": "husband", "password": "nope"}),
            )
            .await;
        assert_eq!(r.status, 401);
    }
    let ok = app
        .post(
            "/api/v1/auth/login",
            None,
            json!({"username": "  HUSBAND ", "password": "StrongPassword!1"}),
        )
        .await;
    assert_eq!(ok.status, 200, "{}", ok.text());
    let mut tx = app.state.db.begin().await.unwrap();
    let n = tx
        .scalar_i64(
            "SELECT failed_login_attempts FROM users WHERE username = 'husband'",
            params![],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    assert_eq!(n, 0);

    // 카운터가 초기화되었으므로 2회 더 실패해도 잠기지 않는다
    for _ in 0..2 {
        app.post(
            "/api/v1/auth/login",
            None,
            json!({"username": "husband", "password": "nope"}),
        )
        .await;
    }
    let ok = app
        .post(
            "/api/v1/auth/login",
            None,
            json!({"username": "husband", "password": "StrongPassword!1"}),
        )
        .await;
    assert_eq!(ok.status, 200);
}

#[tokio::test]
async fn refresh_invalid_and_expired_tokens() {
    let app = TestApp::new().await;
    let r = app
        .post(
            "/api/v1/auth/refresh",
            None,
            json!({"refresh_token": "nope"}),
        )
        .await;
    assert_eq!(r.status, 401);
    assert_eq!(r.error_code(), "INVALID_REFRESH_TOKEN");
    let r = app
        .post("/api/v1/auth/refresh", None, json!({"refresh_token": ""}))
        .await;
    assert_eq!(r.status, 422);

    let tokens = dev_login_full(&app, "exp").await;
    let raw = tokens["refresh_token"].as_str().unwrap();
    let mut tx = app.state.db.begin().await.unwrap();
    tx.execute(
        "UPDATE refresh_tokens SET expires_at = $1",
        params![fridge_server::time::utc_now() - chrono::Duration::seconds(1)],
    )
    .await
    .unwrap();
    tx.commit().await.unwrap();
    let r = app
        .post("/api/v1/auth/refresh", None, json!({"refresh_token": raw}))
        .await;
    assert_eq!(r.status, 401);
}

#[tokio::test]
async fn logout_revokes_own_token() {
    let app = TestApp::new().await;
    let t = dev_login_full(&app, "alice").await;
    let access = t["access_token"].as_str().unwrap();
    let refresh = t["refresh_token"].as_str().unwrap();

    // 인증 없이 로그아웃 불가
    let r = app
        .post(
            "/api/v1/auth/logout",
            None,
            json!({"refresh_token": refresh}),
        )
        .await;
    assert_eq!(r.status, 401);
    assert_eq!(r.error_code(), "UNAUTHORIZED");

    let r = app
        .post(
            "/api/v1/auth/logout",
            Some(access),
            json!({"refresh_token": refresh}),
        )
        .await;
    assert_eq!(r.status, 200);
    assert_eq!(r.json(), json!({"status": "ok"}));
    // 이미 폐기된/모르는 토큰도 ok
    let r = app
        .post(
            "/api/v1/auth/logout",
            Some(access),
            json!({"refresh_token": "unknown"}),
        )
        .await;
    assert_eq!(r.status, 200);
    let r = app
        .post(
            "/api/v1/auth/refresh",
            None,
            json!({"refresh_token": refresh}),
        )
        .await;
    assert_eq!(r.status, 401);
}

#[tokio::test]
async fn users_me_get_and_patch() {
    let app = TestApp::new().await;
    let token = app.dev_login("민수", "minsu@example.com").await;
    let me = app.get("/api/v1/users/me", Some(&token)).await.json();
    assert_eq!(keys(&me), ["id", "nickname", "email", "households"]);
    assert_eq!(me["households"], json!([]));

    let (token, hh) = app.setup_household().await;
    let me = app.get("/api/v1/users/me", Some(&token)).await.json();
    assert_eq!(
        me["households"],
        json!([{"id": hh, "name": "우리집", "role": "OWNER"}])
    );

    let r = app
        .patch(
            "/api/v1/users/me",
            Some(&token),
            json!({"nickname": "  철수 "}),
        )
        .await;
    assert_eq!(r.status, 200);
    assert_eq!(
        r.json(),
        json!({"id": me["id"], "nickname": "철수", "email": "minsu@example.com"})
    );
    let r = app
        .patch("/api/v1/users/me", Some(&token), json!({"nickname": " "}))
        .await;
    assert_eq!(r.status, 422);
    assert_eq!(app.get("/api/v1/users/me", None).await.status, 401);
    let r = app.get("/api/v1/users/me", Some("garbage")).await;
    assert_eq!(r.error_code(), "INVALID_TOKEN");
}

#[tokio::test]
async fn household_create_defaults_and_listing() {
    let app = TestApp::new().await;
    let (token, hh) = app.setup_household().await;
    let list = app.get("/api/v1/households", Some(&token)).await;
    assert_eq!(list.status, 200);
    let list = list.json();
    let first = &list[0];
    assert_eq!(
        keys(first),
        [
            "id",
            "name",
            "role",
            "region_name",
            "preferred_marts",
            "created_at"
        ]
    );
    assert_eq!(first["id"], hh);
    assert_eq!(first["role"], "OWNER");
    assert_eq!(first["region_name"], Value::Null);
    assert!(first["created_at"].as_str().unwrap().ends_with('Z'));

    let mut tx = app.state.db.begin().await.unwrap();
    let locs = tx
        .fetch_all(
            "SELECT id, parent_id, name, storage_type, icon, sort_order FROM storage_locations \
             WHERE household_id = $1 ORDER BY id",
            params![hh],
        )
        .await
        .unwrap();
    let cats = tx
        .scalar_i64(
            "SELECT COUNT(*) FROM household_categories WHERE household_id = $1",
            params![hh],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    let summary: Vec<(String, String, String, i64, Option<i64>)> = locs
        .iter()
        .map(|r| {
            (
                r.get("name").unwrap(),
                r.get("storage_type").unwrap(),
                r.get("icon").unwrap(),
                r.get("sort_order").unwrap(),
                r.get("parent_id").unwrap(),
            )
        })
        .collect();
    let fridge_id: i64 = locs[0].get("id").unwrap();
    assert_eq!(
        summary,
        vec![
            ("주방 냉장고".into(), "FRIDGE".into(), "🧊".into(), 0, None),
            ("팬트리".into(), "PANTRY".into(), "📦".into(), 1, None),
            (
                "냉장실".into(),
                "FRIDGE".into(),
                "🥗".into(),
                0,
                Some(fridge_id)
            ),
            (
                "냉동실".into(),
                "FREEZER".into(),
                "❄️".into(),
                1,
                Some(fridge_id)
            ),
        ]
    );
    assert_eq!(cats, 7);

    // 기본 장소 없이 생성 (카테고리는 항상 시드)
    let r = app
        .post(
            "/api/v1/households",
            Some(&token),
            json!({"name": "  별장 ", "create_default_locations": false}),
        )
        .await;
    assert_eq!(r.status, 201);
    assert_eq!(r.json()["name"], "별장");
    let hh2 = r.json()["id"].as_i64().unwrap();
    let mut tx = app.state.db.begin().await.unwrap();
    let n = tx
        .scalar_i64(
            "SELECT COUNT(*) FROM storage_locations WHERE household_id = $1",
            params![hh2],
        )
        .await
        .unwrap();
    let c = tx
        .scalar_i64(
            "SELECT COUNT(*) FROM household_categories WHERE household_id = $1",
            params![hh2],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    assert_eq!((n, c), (0, 7));
    let ids: Vec<i64> = app
        .get("/api/v1/households", Some(&token))
        .await
        .json()
        .as_array()
        .unwrap()
        .iter()
        .map(|h| h["id"].as_i64().unwrap())
        .collect();
    assert_eq!(ids, vec![hh, hh2]);

    for body in [
        json!({"name": "  "}),
        json!({}),
        json!({"name": "x".repeat(101)}),
        json!({"name": "a", "create_default_locations": null}),
    ] {
        let r = app.post("/api/v1/households", Some(&token), body).await;
        assert_eq!(r.status, 422, "{}", r.text());
    }
    assert_eq!(
        app.post("/api/v1/households", None, json!({"name": "a"}))
            .await
            .status,
        401
    );
}

#[tokio::test]
async fn household_update_and_location_settings() {
    let app = TestApp::new().await;
    let (owner, hh) = app.setup_household().await;
    let member = app.dev_login("지수", "jisu@example.com").await;
    let code = app
        .post(
            &format!("/api/v1/households/{hh}/invites"),
            Some(&owner),
            json!({}),
        )
        .await
        .json()["code"]
        .as_str()
        .unwrap()
        .to_lowercase();
    // 소문자/공백 코드도 정규화되어 참여 가능
    let j = app
        .post(
            "/api/v1/households/join",
            Some(&member),
            json!({"code": format!(" {code} ")}),
        )
        .await;
    assert_eq!(j.status, 200, "{}", j.text());

    let r = app
        .patch(
            &format!("/api/v1/households/{hh}"),
            Some(&owner),
            json!({"name": " 새집 "}),
        )
        .await;
    assert_eq!(r.status, 200);
    assert_eq!(r.json()["name"], "새집");
    assert_eq!(r.json()["role"], "OWNER");
    let r = app
        .patch(
            &format!("/api/v1/households/{hh}"),
            Some(&member),
            json!({"name": "멤버집"}),
        )
        .await;
    assert_eq!(r.status, 403);

    let r = app
        .patch(
            &format!("/api/v1/households/{hh}/location-settings"),
            Some(&member),
            json!({"region_name": " 서울 강남구 역삼동 ", "preferred_marts": "이마트,홈플러스,쿠팡"}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let b = r.json();
    // Phase 263: 예전 앱의 설정 저장은 성공하지만 아무것도 저장하지 않는다(두 칸은 언제나 null)
    assert_eq!(b["region_name"], Value::Null);
    assert_eq!(b["preferred_marts"], Value::Null);
    assert_eq!(b["role"], "MEMBER");
    assert_eq!(b["name"], "새집");

    let r = app
        .patch(
            &format!("/api/v1/households/{hh}/location-settings"),
            Some(&owner),
            json!({"region_name": "   "}),
        )
        .await;
    assert_eq!(r.status, 200);
    assert_eq!(r.json()["region_name"], Value::Null);
    assert_eq!(r.json()["preferred_marts"], Value::Null);

    let r = app
        .patch(
            &format!("/api/v1/households/{hh}/location-settings"),
            Some(&owner),
            json!({"region_name": "x".repeat(101)}),
        )
        .await;
    assert_eq!(r.status, 422);
    let r = app
        .patch(
            "/api/v1/households/abc/location-settings",
            Some(&owner),
            json!({}),
        )
        .await;
    assert_eq!(r.status, 422);
}

#[tokio::test]
async fn members_list_remove_and_leave() {
    let app = TestApp::with_settings(|s| s.rate_limit_enabled = false).await;
    let (owner, hh) = app.setup_household().await;
    let owner_id = app.get("/api/v1/users/me", Some(&owner)).await.json()["id"]
        .as_i64()
        .unwrap();
    let code = app
        .post(
            &format!("/api/v1/households/{hh}/invites"),
            Some(&owner),
            json!({"max_uses": 3}),
        )
        .await
        .json()["code"]
        .as_str()
        .unwrap()
        .to_string();
    let a = dev_login_full(&app, "a").await;
    let b = dev_login_full(&app, "b").await;
    let a_t = a["access_token"].as_str().unwrap();
    let b_t = b["access_token"].as_str().unwrap();
    let a_id = a["user"]["id"].as_i64().unwrap();
    let b_id = b["user"]["id"].as_i64().unwrap();
    for t in [a_t, b_t] {
        let r = app
            .post("/api/v1/households/join", Some(t), json!({"code": code}))
            .await;
        assert_eq!(r.status, 200);
    }
    // 이미 참여한 가구
    let r = app
        .post("/api/v1/households/join", Some(a_t), json!({"code": code}))
        .await;
    assert_eq!(r.status, 409);
    assert_eq!(r.error_code(), "ALREADY_HOUSEHOLD_MEMBER");

    let members = app
        .get(&format!("/api/v1/households/{hh}/members"), Some(a_t))
        .await
        .json();
    let arr = members.as_array().unwrap();
    assert_eq!(arr.len(), 3);
    // Phase 259: 구성원 목록은 다른 사람의 이메일을 돌려주지 않는다(`email` 칸 없음)
    assert_eq!(keys(&arr[0]), ["user_id", "nickname", "role", "joined_at"]);
    assert_eq!(arr[0]["user_id"], owner_id);
    assert_eq!(arr[0]["role"], "OWNER");
    assert!(!members.to_string().contains("minsu@example.com"));
    assert_eq!(arr[1]["user_id"], a_id);
    assert_eq!(arr[1]["role"], "MEMBER");

    // MEMBER 는 다른 구성원을 내보낼 수 없다
    let r = app
        .delete(
            &format!("/api/v1/households/{hh}/members/{b_id}"),
            Some(a_t),
        )
        .await;
    assert_eq!(r.status, 403);
    assert_eq!(
        r.json()["error"]["message"],
        "다른 구성원을 내보낼 권한이 없습니다."
    );
    // 유일한 OWNER 는 다른 구성원이 있으면 떠날 수 없다
    let r = app
        .delete(
            &format!("/api/v1/households/{hh}/members/{owner_id}"),
            Some(&owner),
        )
        .await;
    assert_eq!(r.status, 400);
    assert_eq!(r.error_code(), "LAST_OWNER_CANNOT_LEAVE");
    // 존재하지 않는 구성원
    let r = app
        .delete(
            &format!("/api/v1/households/{hh}/members/999999"),
            Some(&owner),
        )
        .await;
    assert_eq!(r.status, 404);
    assert_eq!(r.error_code(), "MEMBER_NOT_FOUND");
    let r = app
        .delete(
            &format!("/api/v1/households/{hh}/members/abc"),
            Some(&owner),
        )
        .await;
    assert_eq!(r.status, 422);

    // MEMBER 본인 탈퇴
    let r = app
        .delete(
            &format!("/api/v1/households/{hh}/members/{a_id}"),
            Some(a_t),
        )
        .await;
    assert_eq!(r.status, 200);
    assert_eq!(r.json(), json!({"status": "ok"}));
    let r = app
        .get(&format!("/api/v1/households/{hh}/members"), Some(a_t))
        .await;
    assert_eq!(r.status, 403);
    // OWNER 가 내보내기
    let r = app
        .delete(
            &format!("/api/v1/households/{hh}/members/{b_id}"),
            Some(&owner),
        )
        .await;
    assert_eq!(r.status, 200);
    // Phase 81: 내보낸 구성원은 아직 남은 같은 초대 코드로 다시 들어올 수 없다(코드를 지움).
    let r = app
        .post("/api/v1/households/join", Some(b_t), json!({"code": code}))
        .await;
    assert_eq!(r.status, 404, "{}", r.text());
    assert_eq!(r.error_code(), "INVALID_INVITE_CODE");
    // 혼자 남은 OWNER 는 떠날 수 있다
    let r = app
        .delete(
            &format!("/api/v1/households/{hh}/members/{owner_id}"),
            Some(&owner),
        )
        .await;
    assert_eq!(r.status, 200);
    assert_eq!(
        app.get("/api/v1/households", Some(&owner)).await.json(),
        json!([])
    );

    let mut tx = app.state.db.begin().await.unwrap();
    let rows = tx
        .fetch_all(
            "SELECT actor_user_id, entity_id, detail_json FROM activity_logs \
             WHERE household_id = $1 AND action_type = 'LEFT' ORDER BY id",
            params![hh],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    let got: Vec<(i64, i64, String)> = rows
        .iter()
        .map(|r| {
            (
                r.get("actor_user_id").unwrap(),
                r.get("entity_id").unwrap(),
                r.get("detail_json").unwrap(),
            )
        })
        .collect();
    assert_eq!(
        got,
        vec![
            (a_id, a_id, format!(r#"{{"target_user_id": {a_id}}}"#)),
            (owner_id, b_id, format!(r#"{{"target_user_id": {b_id}}}"#)),
            (
                owner_id,
                owner_id,
                format!(r#"{{"target_user_id": {owner_id}}}"#)
            ),
        ]
    );
}

#[tokio::test]
async fn invite_validation_and_join_errors() {
    let app = TestApp::with_settings(|s| s.rate_limit_enabled = false).await;
    let (owner, hh) = app.setup_household().await;
    let inv = app
        .post(
            &format!("/api/v1/households/{hh}/invites"),
            Some(&owner),
            json!({"expires_in_hours": "48"}),
        )
        .await;
    assert_eq!(inv.status, 201, "{}", inv.text());
    let body = inv.json();
    assert_eq!(
        keys(&body),
        ["code", "expires_at", "max_uses", "used_count"]
    );
    assert_eq!(body["max_uses"], 5);
    assert_eq!(body["used_count"], 0);
    let code = body["code"].as_str().unwrap().to_string();
    assert_eq!(code.len(), 8);
    assert!(body["expires_at"].as_str().unwrap().ends_with('Z'));

    for b in [
        json!({"expires_in_hours": 0}),
        json!({"expires_in_hours": 169}),
        json!({"max_uses": 0}),
        json!({"max_uses": 51}),
        json!({"max_uses": 1.5}),
        json!({"max_uses": null}),
    ] {
        let r = app
            .post(&format!("/api/v1/households/{hh}/invites"), Some(&owner), b)
            .await;
        assert_eq!(r.status, 422, "{}", r.text());
    }
    // 본문 누락 → 422
    let r = app
        .post_empty(&format!("/api/v1/households/{hh}/invites"), Some(&owner))
        .await;
    assert_eq!(r.status, 422);

    let joiner = app.dev_login("joiner", "j@example.com").await;
    let r = app
        .post(
            "/api/v1/households/join",
            Some(&joiner),
            json!({"code": "ZZZZZZZZ"}),
        )
        .await;
    assert_eq!(r.status, 404);
    assert_eq!(r.error_code(), "INVALID_INVITE_CODE");
    for c in ["abc", "x".repeat(17).as_str()] {
        let r = app
            .post("/api/v1/households/join", Some(&joiner), json!({"code": c}))
            .await;
        assert_eq!(r.status, 422);
    }
    assert_eq!(
        app.post("/api/v1/households/join", None, json!({"code": code}))
            .await
            .status,
        401
    );

    // 만료된 코드
    let mut tx = app.state.db.begin().await.unwrap();
    tx.execute(
        "UPDATE invite_codes SET expires_at = $1 WHERE code = $2",
        params![
            fridge_server::time::utc_now() - chrono::Duration::minutes(1),
            &code
        ],
    )
    .await
    .unwrap();
    tx.commit().await.unwrap();
    let r = app
        .post(
            "/api/v1/households/join",
            Some(&joiner),
            json!({"code": code}),
        )
        .await;
    assert_eq!(r.status, 400);
    assert_eq!(r.error_code(), "INVITE_CODE_EXPIRED");
}

#[tokio::test]
async fn join_rate_limit_returns_429() {
    let app = TestApp::with_settings(|s| s.rate_limit_join_per_minute = 2).await;
    let token = app.dev_login("rl", "rl@example.com").await;
    let mut codes = Vec::new();
    for _ in 0..3 {
        codes.push(
            app.post(
                "/api/v1/households/join",
                Some(&token),
                json!({"code": "ZZZZZZZZ"}),
            )
            .await
            .status,
        );
    }
    assert_eq!(codes, vec![404, 404, 429]);
}
