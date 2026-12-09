//! 통합 테스트 공용 하네스 (FastAPI `tests/conftest.py` 의 `client` 픽스처 대응).
//!
//! ```ignore
//! mod common;
//! let app = common::TestApp::new().await;
//! let token = app.dev_login("민수", "minsu@example.com").await;
//! let res = app.post("/api/v1/households", Some(&token), json!({"name": "우리집"})).await;
//! assert_eq!(res.status, 201);
//! ```
#![allow(dead_code)]

use axum::Router;
use axum::body::Body;
use axum::http::{HeaderMap, Method, Request};
use fridge_server::config::{DbProvider, Settings};
use fridge_server::db::{Db, migrate};
use fridge_server::state::AppState;
use http_body_util::BodyExt;
use serde_json::Value;
use tower::ServiceExt;

pub struct TestApp {
    pub router: Router,
    pub state: AppState,
    _dir: tempfile::TempDir,
}

pub struct TestResponse {
    pub status: u16,
    pub headers: HeaderMap,
    pub bytes: Vec<u8>,
}

impl TestResponse {
    pub fn json(&self) -> Value {
        serde_json::from_slice(&self.bytes).unwrap_or_else(|_| {
            panic!(
                "response is not JSON (status {}): {}",
                self.status,
                String::from_utf8_lossy(&self.bytes)
            )
        })
    }
    pub fn text(&self) -> String {
        String::from_utf8_lossy(&self.bytes).into_owned()
    }
    /// `{"error": {"code": ...}}` 의 code
    pub fn error_code(&self) -> String {
        self.json()["error"]["code"]
            .as_str()
            .unwrap_or_default()
            .to_string()
    }
}

impl TestApp {
    pub async fn new() -> Self {
        Self::with_settings(|_| {}).await
    }

    /// 임시 디렉터리의 SQLite 파일 DB + 테스트 기본 설정(`Settings::for_tests`)에 `f` 로 덮어쓰기.
    pub async fn with_settings(f: impl FnOnce(&mut Settings)) -> Self {
        let dir = tempfile::tempdir().unwrap();
        let mut settings = Settings::for_tests();
        settings.database_url = format!("sqlite:///{}", dir.path().join("test.db").display());
        settings.media_storage_dir = dir.path().join("media").to_string_lossy().into_owned();
        settings.releases_dir = dir.path().join("releases").to_string_lossy().into_owned();
        // TEST_PG_URL=postgres://postgres@localhost:5432 이면 테스트마다 새 PostgreSQL DB 사용
        if let Ok(base) = std::env::var("TEST_PG_URL") {
            let base = base.trim_end_matches('/').to_string();
            let name = format!("t_{}", uuid::Uuid::new_v4().simple());
            let admin = Db::connect(&Settings {
                db_provider: DbProvider::Postgres,
                database_url: format!("{base}/postgres"),
                ..Settings::default()
            })
            .await
            .unwrap();
            if let Db::Pg(pool) = &admin {
                sqlx::query(sqlx::AssertSqlSafe(format!("CREATE DATABASE {name}")))
                    .execute(pool)
                    .await
                    .unwrap();
            }
            admin.close().await;
            settings.db_provider = DbProvider::Postgres;
            settings.database_url = format!("{base}/{name}");
        }
        f(&mut settings);
        let db = Db::connect(&settings).await.unwrap();
        migrate::run(&db).await.unwrap();
        let state = AppState::new(settings, db);
        Self::from_state(state, dir)
    }

    pub fn from_state(state: AppState, dir: tempfile::TempDir) -> Self {
        let router = fridge_server::build_app(state.clone());
        TestApp {
            router,
            state,
            _dir: dir,
        }
    }

    pub fn temp_path(&self) -> &std::path::Path {
        self._dir.path()
    }

    pub async fn request_raw(&self, req: Request<Body>) -> TestResponse {
        let resp = self.router.clone().oneshot(req).await.unwrap();
        let status = resp.status().as_u16();
        let headers = resp.headers().clone();
        let bytes = resp
            .into_body()
            .collect()
            .await
            .unwrap()
            .to_bytes()
            .to_vec();
        TestResponse {
            status,
            headers,
            bytes,
        }
    }

    pub async fn request(
        &self,
        method: Method,
        path: &str,
        token: Option<&str>,
        body: Option<Value>,
        extra_headers: &[(&str, &str)],
    ) -> TestResponse {
        let mut b = Request::builder().method(method).uri(path);
        if let Some(t) = token {
            b = b.header("authorization", format!("Bearer {t}"));
        }
        for (k, v) in extra_headers {
            b = b.header(*k, *v);
        }
        let req = match body {
            Some(v) => b
                .header("content-type", "application/json")
                .body(Body::from(v.to_string()))
                .unwrap(),
            None => b.body(Body::empty()).unwrap(),
        };
        self.request_raw(req).await
    }

    pub async fn get(&self, path: &str, token: Option<&str>) -> TestResponse {
        self.request(Method::GET, path, token, None, &[]).await
    }
    pub async fn post(&self, path: &str, token: Option<&str>, body: Value) -> TestResponse {
        self.request(Method::POST, path, token, Some(body), &[])
            .await
    }
    pub async fn post_empty(&self, path: &str, token: Option<&str>) -> TestResponse {
        self.request(Method::POST, path, token, None, &[]).await
    }
    pub async fn patch(&self, path: &str, token: Option<&str>, body: Value) -> TestResponse {
        self.request(Method::PATCH, path, token, Some(body), &[])
            .await
    }
    pub async fn put(&self, path: &str, token: Option<&str>, body: Value) -> TestResponse {
        self.request(Method::PUT, path, token, Some(body), &[])
            .await
    }
    pub async fn delete(&self, path: &str, token: Option<&str>) -> TestResponse {
        self.request(Method::DELETE, path, token, None, &[]).await
    }

    /// `POST /auth/dev-login` → access_token (auth 라우터 구현 후 사용 가능)
    pub async fn dev_login(&self, nickname: &str, email: &str) -> String {
        let r = self
            .post(
                "/api/v1/auth/dev-login",
                None,
                serde_json::json!({"nickname": nickname, "email": email}),
            )
            .await;
        assert_eq!(r.status, 200, "dev-login failed: {}", r.text());
        r.json()["access_token"].as_str().unwrap().to_string()
    }

    /// dev-login + 가구 생성(기본 보관장소 포함) → (token, household_id)
    pub async fn setup_household(&self) -> (String, i64) {
        let token = self.dev_login("민수", "minsu@example.com").await;
        let r = self
            .post(
                "/api/v1/households",
                Some(&token),
                serde_json::json!({"name": "우리집", "create_default_locations": true}),
            )
            .await;
        assert_eq!(r.status, 201, "create household failed: {}", r.text());
        (token, r.json()["id"].as_i64().unwrap())
    }
}
