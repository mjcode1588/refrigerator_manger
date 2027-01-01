use std::net::SocketAddr;

use fridge_server::config::Settings;
use fridge_server::db::{self, Db};
use fridge_server::state::AppState;
use fridge_server::{build_app, jobs};

#[tokio::main]
async fn main() -> anyhow::Result<()> {
    tracing_subscriber::fmt()
        .with_env_filter(
            tracing_subscriber::EnvFilter::try_from_default_env()
                .unwrap_or_else(|_| "info,sqlx=warn,tower_http=warn".into()),
        )
        .init();

    // Phase 179: 명령 이름을 잘못 치면 서버가 하나 더 뜨지 않게 멈춘다
    let command = std::env::args().nth(1);
    if let Some(name) = command.as_deref()
        && !COMMANDS.contains(&name)
    {
        anyhow::bail!(
            "알 수 없는 명령: {name} (사용할 수 있는 명령: {})",
            COMMANDS.join(", ")
        );
    }

    let settings = Settings::from_env().map_err(anyhow::Error::msg)?;

    // Phase 179: `fridge-server check-config` — DB 에 연결하지 않고 설정만 점검한다. 고칠 것이 있으면 종료 코드 1
    if command.as_deref() == Some("check-config") {
        let (lines, needs_fix) = settings.config_report();
        for line in lines {
            println!("{line}");
        }
        std::process::exit(i32::from(needs_fix));
    }

    // `fridge-server healthcheck`: 컨테이너 HEALTHCHECK 용 (python/curl 없는 런타임 이미지)
    if std::env::args().nth(1).as_deref() == Some("healthcheck") {
        let url = format!(
            "http://127.0.0.1:{}{}/health",
            settings.port, settings.api_v1_prefix
        );
        let resp = reqwest::Client::new()
            .get(&url)
            .timeout(std::time::Duration::from_secs(5))
            .send()
            .await?;
        if resp.status().is_success() {
            return Ok(());
        }
        anyhow::bail!("healthcheck failed: HTTP {}", resp.status());
    }
    settings
        .validate_production_security()
        .map_err(anyhow::Error::msg)?;
    for warning in settings.production_security_warnings() {
        tracing::warn!("운영 보안 설정 경고: {warning}");
    }

    // `fridge-server migrate` 는 마이그레이션만 수행하고 종료
    let migrate_only = std::env::args().nth(1).as_deref() == Some("migrate");

    // DB 기동 직후 일시적 연결 지연에 대비해 최대 5회 재시도 (entrypoint.sh 와 동일)
    let mut attempt = 1;
    let database = loop {
        match Db::connect(&settings).await {
            Ok(d) => match db::migrate::run(&d).await {
                Ok(applied) => {
                    if !applied.is_empty() {
                        tracing::info!("Applied {} migration(s): {:?}", applied.len(), applied);
                    }
                    break d;
                }
                Err(e) if attempt >= 5 => return Err(e),
                Err(e) => tracing::warn!("Migration failed ({e}); retrying... ({attempt}/5)"),
            },
            Err(e) if attempt >= 5 => return Err(e),
            Err(e) => tracing::warn!("Waiting for database... ({e}) ({attempt}/5)"),
        }
        attempt += 1;
        tokio::time::sleep(std::time::Duration::from_secs(2)).await;
    };
    if migrate_only {
        return Ok(());
    }
    // Phase 154: `fridge-server reset-password <아이디>` — 새 비밀번호는 표준 입력 한 줄
    if std::env::args().nth(1).as_deref() == Some("reset-password") {
        let result = run_reset_password(&database).await;
        database.close().await;
        return result;
    }
    // Phase 173: 계정 목록·삭제
    if matches!(command.as_deref(), Some("list-users" | "delete-user")) {
        let result = run_user_command(&database, command.as_deref() == Some("delete-user")).await;
        database.close().await;
        return result;
    }

    // Phase 258: `fridge-server scrub-location-data [--apply]` — 옛 추천 기록에 남은 좌표를 지운다
    // Phase 263: 저장된 동네·단골 마트 설정과 옛 추천 기록의 가격 정보·지역 이름도 지운다
    if command.as_deref() == Some("scrub-location-data") {
        let result = run_scrub_location_data(&database).await;
        database.close().await;
        return result;
    }

    let addr: SocketAddr = format!("{}:{}", settings.host, settings.port).parse()?;
    // Phase 85: 이전 프로세스가 끝내지 못한 AI 추천 작업(`RUNNING`)을 정리한다(단일 인스턴스).
    match fridge_server::routes::menu_recommendations::fail_interrupted_jobs_on_startup(&database)
        .await
    {
        Ok(0) => {}
        Ok(n) => tracing::warn!("Marked {n} interrupted AI menu job(s) as FAILED on startup."),
        Err(e) => tracing::error!("Interrupted AI menu job cleanup failed: {e}"),
    }
    let state = AppState::new(settings, database);
    let cleanup = jobs::spawn_periodic_cleanup(state.clone());
    let app = build_app(state.clone());

    let listener = tokio::net::TcpListener::bind(addr).await?;
    tracing::info!("Listening on http://{addr}");
    // Phase 97: 종료 신호 뒤에는 진행 중 요청을 최대 SHUTDOWN_GRACE 동안만 기다린다
    // (Compose `stop_grace_period: 30s` 보다 짧게, 강제 종료 전에 DB 연결을 정리하도록).
    let signalled = std::sync::Arc::new(tokio::sync::Notify::new());
    let notify = signalled.clone();
    let serve = axum::serve(
        listener,
        app.into_make_service_with_connect_info::<SocketAddr>(),
    )
    .with_graceful_shutdown(async move {
        shutdown_signal().await;
        notify.notify_one();
    });
    tokio::select! {
        r = serve => r?,
        _ = async {
            signalled.notified().await;
            tokio::time::sleep(SHUTDOWN_GRACE).await;
        } => tracing::warn!("Graceful shutdown timed out after {:?}; closing remaining requests.", SHUTDOWN_GRACE),
    }

    if let Some(h) = cleanup {
        h.abort();
    }
    state.db.close().await;
    Ok(())
}

/// Phase 154: 비밀번호 재설정 명령. 아이디가 없거나 비밀번호가 규칙에 맞지 않으면 0 이 아닌 종료 코드.
async fn run_reset_password(database: &Db) -> anyhow::Result<()> {
    let Some(username) = std::env::args().nth(2) else {
        anyhow::bail!(
            "사용법: fridge-server reset-password <아이디>  (새 비밀번호는 표준 입력 한 줄)"
        );
    };
    eprintln!("'{username}' 계정의 새 비밀번호를 한 줄로 입력하세요:");
    let password = fridge_server::admin::read_password_line(&mut std::io::stdin().lock())?
        .ok_or_else(|| anyhow::anyhow!("표준 입력에서 새 비밀번호를 읽지 못했습니다."))?;
    let outcome = fridge_server::admin::reset_password(database, &username, &password).await?;
    println!(
        "비밀번호를 바꿨습니다: {} (사용자 id {}), 잠금 해제, 로그인 세션 {}개 종료",
        outcome.username, outcome.user_id, outcome.revoked_refresh_tokens
    );
    Ok(())
}

/// Phase 258: 위치 정보 정리 명령. `--apply` 가 없으면 세기만 하고 아무것도 바꾸지 않는다.
/// Phase 263: 바꿀 것이 없어도 종료 코드는 0 이다(배포할 때마다 실행해도 된다). 출력에는 개수와 글자 수만 있다.
async fn run_scrub_location_data(database: &Db) -> anyhow::Result<()> {
    let args: Vec<String> = std::env::args().skip(2).collect();
    let apply = match args.as_slice() {
        [] => false,
        [flag] if flag == "--apply" => true,
        _ => anyhow::bail!("사용법: fridge-server scrub-location-data [--apply]"),
    };
    let report = fridge_server::admin_scrub::scrub_location_data(database, apply)
        .await
        .map_err(|e| anyhow::anyhow!("DB 오류: {e:?}"))?;
    for line in report.lines() {
        println!("{line}");
    }
    Ok(())
}

const COMMANDS: [&str; 7] = [
    "healthcheck",
    "migrate",
    "check-config",
    "reset-password",
    "list-users",
    "delete-user",
    "scrub-location-data",
];

/// Phase 97: 종료 신호 뒤 진행 중 요청을 기다리는 최대 시간.
const SHUTDOWN_GRACE: std::time::Duration = std::time::Duration::from_secs(25);

async fn shutdown_signal() {
    let ctrl_c = async {
        let _ = tokio::signal::ctrl_c().await;
    };
    #[cfg(unix)]
    let term = async {
        if let Ok(mut s) = tokio::signal::unix::signal(tokio::signal::unix::SignalKind::terminate())
        {
            s.recv().await;
        }
    };
    #[cfg(not(unix))]
    let term = std::future::pending::<()>();
    tokio::select! { _ = ctrl_c => {}, _ = term => {} }
}

/// Phase 173: `list-users`, `delete-user <아이디> --give-to <아이디> [--yes]`.
async fn run_user_command(database: &Db, delete: bool) -> anyhow::Result<()> {
    use fridge_server::admin_users::{delete_user, list_users};
    if delete {
        let args: Vec<String> = std::env::args().skip(2).collect();
        let (username, successor, execute) = match args.as_slice() {
            [user, flag, to] if flag == "--give-to" => (user, to, false),
            [user, flag, to, yes] if flag == "--give-to" && yes == "--yes" => (user, to, true),
            _ => anyhow::bail!(
                "사용법: fridge-server delete-user <지울 아이디> --give-to <기록을 넘겨받을 아이디> [--yes]"
            ),
        };
        let plan = delete_user(database, username, successor, execute).await?;
        println!(
            "{}: {username} (id {}) → 기록 {}건을 {successor} (id {})에게 넘김",
            if plan.executed {
                "지웠습니다"
            } else {
                "미리보기(아직 지우지 않음)"
            },
            plan.user_id,
            plan.moved_records,
            plan.successor_id,
        );
        for name in &plan.taken_over {
            println!("- 가구 '{name}': {successor} 계정이 방장이 됨");
        }
        for name in &plan.promoted {
            println!("- 가구 '{name}': 가장 오래된 다른 구성원이 방장이 됨");
        }
        if !plan.executed {
            println!("실제로 지우려면 같은 명령 끝에 --yes 를 붙이세요. 먼저 DB 백업을 권합니다.");
            return Ok(());
        }
    }
    println!("id | 아이디 | 별명 | 가구");
    for user in list_users(database).await? {
        println!("{user}");
    }
    Ok(())
}
