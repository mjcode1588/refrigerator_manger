//! Phase 241 — 운영 관찰·대기 상한.
//!
//! - 요청 구간(`req`): 느린 요청·오류 로그 줄에 경로 틀·요청 id·사용자/가구 번호만 남는다.
//! - PostgreSQL 대기 상한(문장 실행·잠금 대기): 넘으면 `503 DB_BUSY`, 중복 방지 키에 저장되지 않는다.
//! - 정리 한 회 제한 시간, 사진 업로드 본문 제한 시간.

mod common;

use std::collections::HashMap;
use std::io::Write;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use axum::body::Body;
use axum::http::{Method, Request};
use axum::response::IntoResponse;
use common::TestApp;
use fridge_server::config::{DbProvider, Settings};
use fridge_server::db::{Db, DbKind, migrate, pg_session_timeout_sql};
use fridge_server::error::{AppError, DB_BUSY_CODE, is_db_wait_limit_sqlstate};
use fridge_server::jobs::{PassError, run_pass_with_timeout};
use fridge_server::params;
use fridge_server::routes::media::read_media_body;
use fridge_server::services::household_lock::{HouseholdLockScope, lock_household};
use fridge_server::should_log_request;
use serde_json::json;
use tracing_subscriber::fmt::MakeWriter;

// ---- 로그 모으기 ----

#[derive(Clone, Default)]
struct LogBuf(Arc<Mutex<Vec<u8>>>);

impl LogBuf {
    fn text(&self) -> String {
        String::from_utf8_lossy(&self.0.lock().unwrap()).into_owned()
    }
    fn lines_with(&self, needle: &str) -> Vec<String> {
        self.text()
            .lines()
            .filter(|l| l.contains(needle))
            .map(str::to_string)
            .collect()
    }
}

impl Write for LogBuf {
    fn write(&mut self, buf: &[u8]) -> std::io::Result<usize> {
        self.0.lock().unwrap().extend_from_slice(buf);
        Ok(buf.len())
    }
    fn flush(&mut self) -> std::io::Result<()> {
        Ok(())
    }
}

impl<'a> MakeWriter<'a> for LogBuf {
    type Writer = LogBuf;
    fn make_writer(&'a self) -> Self::Writer {
        self.clone()
    }
}

/// 이 스레드(현재 스레드 런타임)의 로그를 모은다. 돌려준 가드가 살아 있는 동안만.
fn capture_logs() -> (LogBuf, tracing::subscriber::DefaultGuard) {
    let buf = LogBuf::default();
    let subscriber = tracing_subscriber::fmt()
        .with_writer(buf.clone())
        .with_ansi(false)
        .with_max_level(tracing::Level::INFO)
        .finish();
    (buf, tracing::subscriber::set_default(subscriber))
}

/// `delay` 뒤에 본문을 한 번에 보내는 요청 본문 (느린 요청 만들기).
fn delayed_body(delay: Duration, bytes: Vec<u8>) -> Body {
    Body::from_stream(futures::stream::once(async move {
        tokio::time::sleep(delay).await;
        Ok::<_, std::io::Error>(bytes)
    }))
}

// ---- 1. 설정 ----

#[test]
fn slow_request_and_db_timeout_settings_defaults_and_parsing() {
    let d = Settings::default();
    assert_eq!(d.slow_request_log_ms, 1500);
    assert_eq!(d.db_statement_timeout_ms, 30_000);
    assert_eq!(d.db_lock_timeout_ms, 10_000);
    assert_eq!(d.db_idle_in_tx_timeout_ms, 60_000);

    let map: HashMap<String, String> = [
        ("SLOW_REQUEST_LOG_MS", "250"),
        ("DB_STATEMENT_TIMEOUT_MS", "5000"),
        ("DB_LOCK_TIMEOUT_MS", "0"),
        ("DB_IDLE_IN_TX_TIMEOUT_MS", "1_000"),
    ]
    .into_iter()
    .map(|(k, v)| (k.to_string(), v.to_string()))
    .collect();
    let s = Settings::from_map(&map).unwrap();
    assert_eq!(s.slow_request_log_ms, 250);
    assert_eq!(s.db_statement_timeout_ms, 5000);
    assert_eq!(s.db_lock_timeout_ms, 0);
    assert_eq!(s.db_idle_in_tx_timeout_ms, 1000);

    let bad: HashMap<String, String> = [("SLOW_REQUEST_LOG_MS".to_string(), "fast".to_string())]
        .into_iter()
        .collect();
    assert!(Settings::from_map(&bad).is_err());
}

#[test]
fn request_log_rule() {
    // 400 이상은 느린 요청 로그를 꺼도 항상 남긴다.
    assert!(should_log_request(400, 0, 0));
    assert!(should_log_request(503, 1, -1));
    // 느린 요청: 기준 이상일 때만, 0 이하면 끔.
    assert!(!should_log_request(200, 1499, 1500));
    assert!(should_log_request(200, 1500, 1500));
    assert!(!should_log_request(200, 60_000, 0));
    assert!(!should_log_request(201, 60_000, -5));
}

#[test]
fn session_timeout_sql_follows_settings() {
    let pg = Settings {
        db_provider: DbProvider::Postgres,
        ..Settings::default()
    };
    assert_eq!(
        pg_session_timeout_sql(&pg).as_deref(),
        Some(
            "SET statement_timeout = 30000; SET lock_timeout = 10000; \
             SET idle_in_transaction_session_timeout = 60000"
        )
    );
    // 0 이하인 항목은 걸지 않는다.
    let partial = Settings {
        db_statement_timeout_ms: 0,
        db_idle_in_tx_timeout_ms: -1,
        ..pg.clone()
    };
    assert_eq!(
        pg_session_timeout_sql(&partial).as_deref(),
        Some("SET lock_timeout = 10000")
    );
    let none = Settings {
        db_statement_timeout_ms: 0,
        db_lock_timeout_ms: 0,
        db_idle_in_tx_timeout_ms: 0,
        ..pg.clone()
    };
    assert_eq!(pg_session_timeout_sql(&none), None);
    // 세션 설정이 다른 클라이언트로 새는 Transaction Pooler 에서는 걸지 않는다.
    let pooler = Settings {
        db_provider: DbProvider::Supabase,
        supabase_use_transaction_pooler: true,
        ..Settings::default()
    };
    assert_eq!(pg_session_timeout_sql(&pooler), None);
    let supabase_session = Settings {
        db_provider: DbProvider::Supabase,
        ..Settings::default()
    };
    assert!(pg_session_timeout_sql(&supabase_session).is_some());
}

#[test]
fn only_wait_limit_sqlstates_map_to_db_busy() {
    assert!(is_db_wait_limit_sqlstate("57014"));
    assert!(is_db_wait_limit_sqlstate("55P03"));
    for other in ["23505", "40001", "40P01", "25P03", "57P01", ""] {
        assert!(!is_db_wait_limit_sqlstate(other), "{other}");
    }
    let e = AppError::db_busy("canceling statement due to statement timeout");
    assert_eq!(e.status.as_u16(), 503);
    assert_eq!(e.code, DB_BUSY_CODE);
    assert!(!e.is_unique_violation());
}

// ---- 1. 요청 구간·느린 요청 로그 ----

#[tokio::test]
async fn slow_request_is_logged_with_route_template_and_ids_only() {
    let app = TestApp::with_settings(|s| s.slow_request_log_ms = 40).await;
    let (token, hh) = app.seed_owner_household().await;
    let (logs, _guard) = capture_logs();

    let body =
        json!({"name": "비밀우유", "quantity": 1, "unit": "개", "memo": "메모는남기지않는다"});
    let req = Request::builder()
        .method(Method::POST)
        .uri(format!(
            "/api/v1/households/{hh}/shopping-items?debug=querysecret"
        ))
        .header("authorization", format!("Bearer {token}"))
        .header("content-type", "application/json")
        .header("x-request-id", "slow-req-241")
        .body(delayed_body(
            Duration::from_millis(120),
            body.to_string().into_bytes(),
        ))
        .unwrap();
    let res = app.request_raw(req).await;
    assert_eq!(res.status, 201, "{}", res.text());
    assert_eq!(res.headers.get("x-request-id").unwrap(), "slow-req-241");

    let lines = logs.lines_with("HTTP POST");
    assert_eq!(lines.len(), 1, "{}", logs.text());
    let line = &lines[0];
    assert!(
        line.contains("HTTP POST /api/v1/households/{household_id}/shopping-items -> 201 ("),
        "{line}"
    );
    assert!(line.contains("[request_id=slow-req-241]"), "{line}");
    // 요청 구간: 요청 id·메서드·경로 틀·사용자/가구 번호
    assert!(line.contains("req{"), "{line}");
    assert!(line.contains("id=slow-req-241"), "{line}");
    assert!(line.contains("method=POST"), "{line}");
    assert!(
        line.contains("route=\"/api/v1/households/{household_id}/shopping-items\"")
            || line.contains("route=/api/v1/households/{household_id}/shopping-items"),
        "{line}"
    );
    assert!(line.contains("user_id="), "{line}");
    assert!(line.contains(&format!("household_id={hh}")), "{line}");
    // 실제 경로(번호 포함)·쿼리·본문·이름·토큰은 어디에도 없다.
    let all = logs.text();
    assert!(!all.contains(&format!("/households/{hh}/")), "{all}");
    for secret in [
        "querysecret",
        "비밀우유",
        "메모는남기지않는다",
        "민수",
        token.as_str(),
    ] {
        assert!(!all.contains(secret), "{secret} leaked: {all}");
    }
}

#[tokio::test]
async fn fast_ok_request_is_not_logged_but_errors_always_are() {
    // 기본값(1500ms): 빠른 200 은 남기지 않는다.
    let app = TestApp::new().await;
    let (token, hh) = app.seed_owner_household().await;
    let (logs, _guard) = capture_logs();
    let res = app
        .get(
            &format!("/api/v1/households/{hh}/shopping-items"),
            Some(&token),
        )
        .await;
    assert_eq!(res.status, 200, "{}", res.text());
    assert!(logs.lines_with("HTTP ").is_empty(), "{}", logs.text());

    // 400 이상은 지금처럼 항상 남긴다. 맞는 경로가 없으면 실제 경로 대신 `unmatched`.
    let res = app
        .get("/api/v1/households/987654/nope", Some(&token))
        .await;
    assert_eq!(res.status, 404);
    let res = app
        .get("/api/v1/households/987654/shopping-items", None)
        .await;
    assert_eq!(res.status, 401);
    let lines = logs.lines_with("HTTP GET");
    assert_eq!(lines.len(), 2, "{}", logs.text());
    assert!(
        lines[0].contains("HTTP GET unmatched -> 404"),
        "{}",
        lines[0]
    );
    assert!(
        lines[1].contains("HTTP GET /api/v1/households/{household_id}/shopping-items -> 401"),
        "{}",
        lines[1]
    );
    assert!(!logs.text().contains("987654"), "{}", logs.text());
}

#[tokio::test]
async fn slow_logging_can_be_turned_off() {
    let app = TestApp::with_settings(|s| s.slow_request_log_ms = 0).await;
    let (token, hh) = app.seed_owner_household().await;
    let (logs, _guard) = capture_logs();
    let req = Request::builder()
        .method(Method::POST)
        .uri(format!("/api/v1/households/{hh}/shopping-items"))
        .header("authorization", format!("Bearer {token}"))
        .header("content-type", "application/json")
        .body(delayed_body(
            Duration::from_millis(60),
            json!({"name": "두부", "quantity": 1, "unit": "모"})
                .to_string()
                .into_bytes(),
        ))
        .unwrap();
    let res = app.request_raw(req).await;
    assert_eq!(res.status, 201, "{}", res.text());
    assert!(logs.lines_with("HTTP ").is_empty(), "{}", logs.text());
}

/// 중복 방지 키가 붙은 생성 요청은 핸들러가 따로 띄운 작업에서 돈다. 그 안에서 남는 로그 줄에도 요청 구간이 붙는다.
#[tokio::test]
async fn detached_idempotent_handler_logs_inside_request_span() {
    let app = TestApp::new().await;
    let (token, hh) = app.seed_owner_household().await;
    let (logs, _guard) = capture_logs();
    // 없는 보관 장소 → 핸들러(따로 띄운 작업)가 4xx 를 낸다. 사용자 번호는 그 작업 안의 추출기가 남긴다.
    let res = app
        .request(
            Method::POST,
            &format!("/api/v1/households/{hh}/items"),
            Some(&token),
            Some(json!({"name": "우유", "quantity": 1, "unit": "개", "location_id": 99_999_999})),
            &[
                ("Idempotency-Key", "p241-detached"),
                ("x-request-id", "idem-req-241"),
            ],
        )
        .await;
    assert!((400..500).contains(&res.status), "{}", res.text());
    let lines = logs.lines_with("HTTP POST");
    assert_eq!(lines.len(), 1, "{}", logs.text());
    let line = &lines[0];
    assert!(
        line.contains("HTTP POST /api/v1/households/{household_id}/items -> "),
        "{line}"
    );
    assert!(line.contains("id=idem-req-241"), "{line}");
    assert!(line.contains("user_id="), "{line}");
    assert!(line.contains(&format!("household_id={hh}")), "{line}");
}

// ---- 2. DB 대기 상한 (PostgreSQL) ----

const ALL_SCOPES: [HouseholdLockScope; 7] = [
    HouseholdLockScope::Locations,
    HouseholdLockScope::Categories,
    HouseholdLockScope::Members,
    HouseholdLockScope::Shopping,
    HouseholdLockScope::Items,
    HouseholdLockScope::MediaUploads,
    HouseholdLockScope::MenuCooked,
];

async fn first_location(app: &TestApp, hh: i64) -> i64 {
    let mut tx = app.state.db.begin().await.unwrap();
    let id = tx
        .scalar_i64(
            "SELECT MIN(id) FROM storage_locations WHERE household_id = $1",
            params![hh],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    id
}

#[tokio::test]
async fn lock_wait_over_limit_answers_503_db_busy_and_is_not_stored() {
    let app = TestApp::with_settings(|s| s.db_lock_timeout_ms = 300).await;
    let (token, hh) = app.seed_owner_household().await;
    let loc = first_location(&app, hh).await;
    let path = format!("/api/v1/households/{hh}/items");
    let body = json!({"name": "우유", "quantity": 1, "unit": "개", "location_id": loc});
    let post = async |key: &str| {
        app.request(
            Method::POST,
            &path,
            Some(&token),
            Some(body.clone()),
            &[("Idempotency-Key", key), ("x-request-id", "busy-req-241")],
        )
        .await
    };

    if app.state.db.kind() != DbKind::Postgres {
        // SQLite: 가구 잠금이 없고 대기 상한 설정도 쓰이지 않는다. 그대로 성공한다.
        let res = post("p241-sqlite").await;
        assert_eq!(res.status, 201, "{}", res.text());
        return;
    }

    // 다른 트랜잭션이 이 가구의 잠금을 모두 잡고 놓지 않는다.
    let mut holder = app.state.db.begin().await.unwrap();
    for scope in ALL_SCOPES {
        lock_household(&mut holder, hh, scope).await.unwrap();
    }

    let (logs, guard) = capture_logs();
    let started = Instant::now();
    let res = post("p241-busy").await;
    let waited = started.elapsed();
    drop(guard);
    assert_eq!(res.status, 503, "{}", res.text());
    assert_eq!(res.error_code(), "DB_BUSY");
    let err = &res.json()["error"];
    assert_eq!(
        err["message"],
        "서버가 잠시 바빠요. 잠시 후 다시 시도해 주세요."
    );
    assert_eq!(err["request_id"], "busy-req-241");
    // 응답에 DB 원문은 없다.
    assert!(!res.text().contains("lock timeout"), "{}", res.text());
    assert!(waited >= Duration::from_millis(250), "{waited:?}");
    assert!(waited < Duration::from_secs(8), "{waited:?}");
    // DB 대기 경고 줄에도 요청 구간(요청 id)이 붙는다.
    let warn = logs.lines_with("DB wait limit hit (55P03)");
    assert_eq!(warn.len(), 1, "{}", logs.text());
    assert!(warn[0].contains("id=busy-req-241"), "{}", warn[0]);
    assert!(
        warn[0].contains("/api/v1/households/{household_id}/items"),
        "{}",
        warn[0]
    );

    // 잠금이 풀리면 같은 키로 다시 보낸 요청이 새로 실행된다 (503 은 저장되지 않았다).
    holder.rollback().await.unwrap();
    let res = post("p241-busy").await;
    assert_eq!(res.status, 201, "{}", res.text());
    assert!(res.headers.get("idempotent-replayed").is_none());
    let again = post("p241-busy").await;
    assert_eq!(again.status, 201);
    assert_eq!(again.headers.get("idempotent-replayed").unwrap(), "true");
}

#[tokio::test]
async fn statement_over_limit_maps_to_503_db_busy() {
    let app = TestApp::with_settings(|s| s.db_statement_timeout_ms = 200).await;
    if app.state.db.kind() != DbKind::Postgres {
        return;
    }
    let mut tx = app.state.db.begin().await.unwrap();
    let started = Instant::now();
    let err = tx
        .fetch_optional("SELECT pg_sleep(5)", params![])
        .await
        .unwrap_err();
    assert!(started.elapsed() < Duration::from_secs(4));
    assert_eq!(err.status.as_u16(), 503);
    assert_eq!(err.code, "DB_BUSY");
    drop(tx);
    let resp = err.into_response();
    assert_eq!(resp.status().as_u16(), 503);

    // 정리 작업의 묶음 삭제처럼 상한을 끈 트랜잭션은 끊기지 않는다.
    let mut tx = app.state.db.begin().await.unwrap();
    tx.disable_statement_timeout().await.unwrap();
    tx.fetch_optional("SELECT pg_sleep(0.5)", params![])
        .await
        .unwrap();
    tx.commit().await.unwrap();
    // `SET LOCAL` 은 그 트랜잭션에서 끝난다 — 다음 트랜잭션에는 다시 상한이 걸려 있다.
    let mut tx = app.state.db.begin().await.unwrap();
    let err = tx
        .fetch_optional("SELECT pg_sleep(5)", params![])
        .await
        .unwrap_err();
    assert_eq!(err.code, "DB_BUSY");
}

/// 기본 설정으로 만든 풀의 연결에는 기본 대기 상한이 걸려 있다 (전체 테스트가 이 상태로 돈다).
#[tokio::test]
async fn default_pool_connections_carry_default_limits() {
    let app = TestApp::new().await;
    if app.state.db.kind() != DbKind::Postgres {
        return;
    }
    let mut tx = app.state.db.begin().await.unwrap();
    for (name, expected) in [
        ("statement_timeout", "30s"),
        ("lock_timeout", "10s"),
        ("idle_in_transaction_session_timeout", "1min"),
    ] {
        let row = tx
            .fetch_one("SELECT current_setting($1) AS v", params![name.to_string()])
            .await
            .unwrap();
        assert_eq!(row.get::<String>("v").unwrap(), expected, "{name}");
    }
    tx.commit().await.unwrap();
}

/// 다른 프로세스가 마이그레이션 잠금을 잠금 대기 상한보다 오래 잡고 있어도, 마이그레이션은 끊기지 않고
/// 기다렸다가 적용된다 (마이그레이션 트랜잭션은 연결의 대기 상한에서 빠진다).
#[tokio::test]
async fn migration_is_exempt_from_session_limits() {
    let Ok(base) = std::env::var("TEST_PG_URL") else {
        return;
    };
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

    let db = Db::connect(&Settings {
        db_provider: DbProvider::Postgres,
        database_url: format!("{base}/{name}"),
        db_lock_timeout_ms: 200,
        db_statement_timeout_ms: 400,
        ..Settings::default()
    })
    .await
    .unwrap();
    // `alembic_version` 표를 먼저 만들어 둔다 (잠금 밖의 첫 확인이 문장 상한에 걸리지 않게).
    assert_eq!(migrate::current_revision(&db).await.unwrap(), None);

    let mut holder = db.begin().await.unwrap();
    holder
        .execute(
            "SELECT pg_advisory_xact_lock($1)",
            params![migrate::MIGRATION_ADVISORY_LOCK_KEY],
        )
        .await
        .unwrap();
    let release = tokio::spawn(async move {
        tokio::time::sleep(Duration::from_millis(900)).await;
        holder.rollback().await.unwrap();
    });
    let started = Instant::now();
    let applied = migrate::run(&db).await.unwrap();
    assert!(started.elapsed() >= Duration::from_millis(800));
    assert_eq!(applied.len(), migrate::MIGRATIONS.len());
    release.await.unwrap();
    assert_eq!(
        migrate::current_revision(&db).await.unwrap().as_deref(),
        Some(migrate::head_revision())
    );
    db.close().await;
}

// ---- 2b. 정리 한 회 제한 시간 ----

#[tokio::test]
async fn cleanup_pass_wrapper_times_out_and_reports_panics() {
    // 끝나지 않는 작업: 제한 시간 뒤 오류를 돌려주고 작업은 중단된다.
    let dropped = Arc::new(Mutex::new(false));
    struct MarkOnDrop(Arc<Mutex<bool>>);
    impl Drop for MarkOnDrop {
        fn drop(&mut self) {
            *self.0.lock().unwrap() = true;
        }
    }
    let mark = MarkOnDrop(dropped.clone());
    let limit = Duration::from_millis(50);
    let started = Instant::now();
    let r = run_pass_with_timeout(limit, async move {
        let _mark = mark;
        std::future::pending::<()>().await;
    })
    .await;
    assert_eq!(r, Err(PassError::TimedOut(limit)));
    assert!(started.elapsed() < Duration::from_secs(5));
    assert!(r.unwrap_err().to_string().contains("timed out"));
    for _ in 0..100 {
        if *dropped.lock().unwrap() {
            break;
        }
        tokio::time::sleep(Duration::from_millis(10)).await;
    }
    assert!(*dropped.lock().unwrap(), "timed-out pass was not aborted");

    // 제때 끝나면 성공.
    assert_eq!(
        run_pass_with_timeout(Duration::from_secs(5), async {}).await,
        Ok(())
    );
    // 패닉은 오류로 돌려주고 호출한 쪽은 계속 돈다.
    let r = run_pass_with_timeout(Duration::from_secs(5), async { panic!("boom") }).await;
    assert!(matches!(r, Err(PassError::Panicked(_))), "{r:?}");
}

#[tokio::test]
async fn cleanup_pass_still_runs_with_limits() {
    // 기본 대기 상한이 걸린 상태에서 정리 한 회가 끝까지 돈다 (두 DB 모두).
    let app = TestApp::new().await;
    let state = app.state.clone();
    let r = run_pass_with_timeout(Duration::from_secs(60), async move {
        fridge_server::jobs::run_cleanup_once(&state).await
    })
    .await;
    assert_eq!(r, Ok(()));
}

// ---- 2c. 사진 업로드 본문 제한 시간 ----

#[tokio::test]
async fn media_body_that_never_finishes_times_out_with_408() {
    let stalled = Body::from_stream(futures::stream::pending::<Result<Vec<u8>, std::io::Error>>());
    let err = read_media_body(stalled, 1024, Duration::from_millis(50))
        .await
        .unwrap_err();
    assert_eq!(err.status.as_u16(), 408);
    assert_eq!(err.code, "REQUEST_TIMEOUT");

    // 제때 온 본문·크기 초과는 전과 같다 (상한+1 바이트까지는 읽고, 저장 단계가 다시 걸러 낸다).
    let ok = read_media_body(Body::from(vec![1u8; 1024]), 1024, Duration::from_secs(5))
        .await
        .unwrap();
    assert_eq!(ok.len(), 1024);
    let err = read_media_body(Body::from(vec![1u8; 1026]), 1024, Duration::from_secs(5))
        .await
        .unwrap_err();
    assert_eq!(err.status.as_u16(), 413);
    assert_eq!(err.code, "MEDIA_FILE_TOO_LARGE");
}
