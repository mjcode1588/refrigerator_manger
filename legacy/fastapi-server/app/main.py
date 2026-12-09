import asyncio
import json
import logging
import re
import time
import uuid
from collections.abc import AsyncIterator, Awaitable, Callable
from contextlib import asynccontextmanager
from pathlib import Path

from fastapi import FastAPI, Request, Response, status
from fastapi.middleware.cors import CORSMiddleware
from fastapi.middleware.gzip import GZipMiddleware
from fastapi.responses import JSONResponse, RedirectResponse
from fastapi.staticfiles import StaticFiles

from app.api.routers.activities import router as activities_router
from app.api.routers.auth import router as auth_router
from app.api.routers.categories import router as categories_router
from app.api.routers.diagnostics import router as diagnostics_router
from app.api.routers.feedback import router as feedback_router
from app.api.routers.households import router as households_router
from app.api.routers.items import router as items_router
from app.api.routers.locations import router as locations_router
from app.api.routers.media import router as media_router
from app.api.routers.menu_recommendations import router as menu_recommendations_router
from app.api.routers.releases import router as releases_router
from app.api.routers.shopping_items import router as shopping_items_router
from app.core.config import settings
from app.core.errors import register_exception_handlers
from app.core.rate_limit import RateLimiter
from app.db.engine import check_db_health
from app.db.session import SessionLocal
from app.db.session import engine as default_engine
from app.services.ai_quota import cleanup_expired_ai_usage_logs
from app.services.diagnostics import cleanup_expired_diagnostic_reports
from app.services.media import cleanup_expired_detail_images

logger = logging.getLogger(__name__)
_SAFE_REQUEST_ID_RE = re.compile(r"^[A-Za-z0-9._-]{4,64}$")


def _read_latest_android_release() -> dict[str, int | str | None]:
    """releases/latest.json 에서 최신 Android APK 버전 코드/이름만 읽는다 (다운로드 URL 미노출)."""
    empty: dict[str, int | str | None] = {
        "latest_android_version_code": None,
        "latest_android_version_name": None,
    }
    latest_file = Path(settings.releases_dir) / "latest.json"
    if not latest_file.is_file():
        return empty
    try:
        data = json.loads(latest_file.read_text(encoding="utf-8"))
        version_code = int(data.get("versionCode"))
        version_name = str(data.get("versionName") or "").strip() or None
        return {
            "latest_android_version_code": version_code,
            "latest_android_version_name": version_name,
        }
    except Exception:
        logger.warning("Failed to parse %s", latest_file, exc_info=True)
        return empty


async def _periodic_media_cleanup_loop() -> None:
    """소비·폐기 후 보관 기간이 지난 상세 이미지를 주기적으로 정리한다."""
    interval_seconds = max(1, settings.media_cleanup_interval_hours) * 3600
    # 기동 직후 부하를 피하기 위해 60초 후 1차 실행
    await asyncio.sleep(60)
    while True:
        try:
            def _run_cleanup() -> tuple[int, int, int]:
                with SessionLocal() as db:
                    cleaned_media = cleanup_expired_detail_images(
                        db,
                        retention_days=settings.media_cleanup_retention_days,
                    )
                    cleaned_diag = cleanup_expired_diagnostic_reports(db)
                    # Phase 24: AI_USAGE_LOG_RETENTION_DAYS 경과 ai_usage_logs 삭제
                    cleaned_usage = cleanup_expired_ai_usage_logs(db)
                    return cleaned_media, cleaned_diag, cleaned_usage

            cleaned_media, cleaned_diag, cleaned_usage = await asyncio.to_thread(_run_cleanup)
            if cleaned_usage > 0:
                logger.info("Cleaned %d expired AI usage log row(s).", cleaned_usage)
            if cleaned_media > 0:
                logger.info("Cleaned %d expired detail media file(s).", cleaned_media)
            if cleaned_diag > 0:
                logger.info("Cleaned %d expired diagnostic report(s).", cleaned_diag)
        except asyncio.CancelledError:
            raise
        except Exception:
            logger.exception("Periodic media cleanup failed.")
        await asyncio.sleep(interval_seconds)


@asynccontextmanager
async def _app_lifespan(_app: FastAPI) -> AsyncIterator[None]:
    cleanup_task: asyncio.Task[None] | None = None
    if settings.media_cleanup_enabled and settings.is_production:
        cleanup_task = asyncio.create_task(_periodic_media_cleanup_loop())
    try:
        yield
    finally:
        if cleanup_task is not None:
            cleanup_task.cancel()
            try:
                await cleanup_task
            except asyncio.CancelledError:
                pass


def create_app() -> FastAPI:
    settings.validate_production_security()
    enable_docs = not settings.is_production
    app = FastAPI(
        title=settings.app_name,
        openapi_url=f"{settings.api_v1_prefix}/openapi.json" if enable_docs else None,
        docs_url="/docs" if enable_docs else None,
        redoc_url="/redoc" if enable_docs else None,
        lifespan=_app_lifespan,
    )

    app.state.rate_limiter = RateLimiter()
    register_exception_handlers(app)
    app.add_middleware(GZipMiddleware, minimum_size=500)

    @app.middleware("http")
    async def request_id_middleware(
        request: Request,
        call_next: Callable[[Request], Awaitable[Response]],
    ) -> Response:
        incoming = (request.headers.get("X-Request-ID") or "").strip()
        req_id = incoming if _SAFE_REQUEST_ID_RE.match(incoming) else uuid.uuid4().hex[:12]
        request.state.request_id = req_id
        started = time.perf_counter()
        response = await call_next(request)
        elapsed_ms = int((time.perf_counter() - started) * 1000)
        response.headers["X-Request-ID"] = req_id
        if response.status_code >= 400 or elapsed_ms >= 5000:
            logger.info(
                "HTTP %s %s -> %s (%dms) [request_id=%s]",
                request.method,
                request.url.path,
                response.status_code,
                elapsed_ms,
                req_id,
            )
        return response

    if settings.cors_origins_list:
        app.add_middleware(
            CORSMiddleware,
            allow_origins=settings.cors_origins_list,
            allow_credentials=True,
            allow_methods=["*"],
            allow_headers=["*"],
        )

    @app.get(f"{settings.api_v1_prefix}/health", tags=["system"])
    def health_check() -> JSONResponse:
        db_engine = getattr(app.state, "db_engine", default_engine)
        db_provider = getattr(app.state, "db_provider", settings.db_provider)
        try:
            check_db_health(db_engine, db_provider)
        except Exception:
            logger.exception("DB health check failed")
            return JSONResponse(
                status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
                content={
                    "status": "unhealthy",
                    "db_provider": db_provider.value,
                },
            )
        latest_release = _read_latest_android_release()
        return JSONResponse(
            status_code=status.HTTP_200_OK,
            content={
                "status": "healthy",
                "db_provider": db_provider.value,
                "maintenance": settings.maintenance_mode,
                "maintenance_message": settings.maintenance_message,
                "min_android_version_code": settings.min_android_version_code,
                **latest_release,
            },
        )

    app.include_router(auth_router, prefix=settings.api_v1_prefix)
    app.include_router(households_router, prefix=settings.api_v1_prefix)
    app.include_router(categories_router, prefix=settings.api_v1_prefix)
    app.include_router(locations_router, prefix=settings.api_v1_prefix)
    app.include_router(items_router, prefix=settings.api_v1_prefix)
    app.include_router(activities_router, prefix=settings.api_v1_prefix)
    app.include_router(media_router, prefix=settings.api_v1_prefix)
    app.include_router(shopping_items_router, prefix=settings.api_v1_prefix)
    app.include_router(menu_recommendations_router, prefix=settings.api_v1_prefix)
    app.include_router(diagnostics_router, prefix=settings.api_v1_prefix)
    app.include_router(feedback_router, prefix=settings.api_v1_prefix)
    app.include_router(releases_router, prefix=settings.api_v1_prefix)

    # Phase 3 웹 기능 실험용 정적 UI 마운트 (로컬 환경)
    web_proto_dir = Path(__file__).resolve().parents[2] / "web-proto"
    if settings.app_env == "local" and web_proto_dir.is_dir():
        app.mount("/web", StaticFiles(directory=str(web_proto_dir), html=True), name="web-proto")

        @app.get("/", include_in_schema=False)
        def root_redirect() -> RedirectResponse:
            return RedirectResponse(url="/web/")

    return app


app = create_app()
