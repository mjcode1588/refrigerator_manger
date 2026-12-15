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

    let settings = Settings::from_env().map_err(anyhow::Error::msg)?;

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
