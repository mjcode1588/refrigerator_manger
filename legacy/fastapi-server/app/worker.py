"""Phase 26: stateless Python AI worker for the Rust server (`deepagents` pipeline only).

The Rust server (`server/`) stays the only public entry point: authentication, daily limits,
quota routing/reservation, `ai_usage_logs` persistence and result verification all happen
there. This worker only runs the LangGraph + DeepAgents pipeline that was not ported to Rust
(docs/03-features/05-ai-menu-recommendation.md section 2.6).

- `GET  /healthz` -> `{"status": "ok"}` (no token)
- `POST /internal/v1/menu-agent/deepagents` (header `X-Worker-Token: <PY_AI_WORKER_TOKEN>`)

No DB engine, JWT or Alembic is touched: usage is held in a per-request `MemoryUsageStore`
seeded from the Rust usage snapshot (`usage_totals`) and only the entries created during this
run are returned. Run with `uvicorn app.worker:app --host 0.0.0.0 --port 8100`.
"""

from __future__ import annotations

import hmac
import logging
import time
from collections.abc import AsyncIterator
from contextlib import asynccontextmanager
from datetime import UTC, datetime
from typing import Any

from fastapi import FastAPI, Request, status
from fastapi.responses import JSONResponse
from pydantic import BaseModel, ConfigDict, Field, ValidationError
from starlette.concurrency import run_in_threadpool

from app.core.config import settings
from app.core.errors import AppError, register_exception_handlers
from app.schemas.menu_recommendation import (
    MenuRecommendationRequest,
    ProviderPreference,
    QuotaBucketKey,
)
from app.services import menu_agent
from app.services.ai_quota import (
    AiUsageContext,
    MemoryUsageStore,
    UsageEntry,
    bucket_configs,
)

logger = logging.getLogger(__name__)

WORKER_PATH = "/internal/v1/menu-agent/deepagents"
TOKEN_HEADER = "X-Worker-Token"
# usage_totals 시드 시 버킷당 합성 엔트리 상한 (요청 수 제한은 gemini_free(기본 20회)만 사용)
MAX_SEED_ENTRIES_PER_BUCKET = 10_000
SNAPSHOT_MODEL_NAME = "rust-usage-snapshot"
SNAPSHOT_TASK_ROLE = "SNAPSHOT"


# ---------------------------------------------------------------------------
# Request / response contract (section 2.6)
# ---------------------------------------------------------------------------


class InventoryRow(BaseModel):
    """One row of `build_inventory_snapshot` (identical schema in Rust and Python)."""

    model_config = ConfigDict(extra="ignore")

    id: int
    name: str = Field(max_length=200)
    category: str | None = None
    quantity: float = 0.0
    unit: str | None = None
    days_until_expiry: int | None = None
    memo: str | None = None


class BucketUsageTotals(BaseModel):
    tokens: int = Field(default=0, ge=0)
    requests: int = Field(default=0, ge=0)
    searches: int = Field(default=0, ge=0)


class WorkerRequest(BaseModel):
    model_config = ConfigDict(extra="ignore")

    inventory: list[InventoryRow] = Field(default_factory=list, max_length=2000)
    request: MenuRecommendationRequest
    resolved_region: str = Field(max_length=300)
    preferred_marts: str | None = Field(default=None, max_length=500)
    bucket: QuotaBucketKey
    provider_preference: ProviderPreference | None = None
    strict: bool | None = None
    usage_totals: dict[QuotaBucketKey, BucketUsageTotals] = Field(default_factory=dict)
    household_id: int | None = None
    recommendation_id: int | None = None
    # Phase 66: 서버가 이 요청을 기다리는 남은 시간(초). 없으면 전체 제한 없음(이전 동작).
    deadline_seconds: float | None = Field(default=None, gt=0, le=3600)


def _usage_entry_json(entry: UsageEntry) -> dict[str, Any]:
    return {
        "provider": entry.provider,
        "model_name": entry.model_name,
        "task_role": entry.task_role,
        "input_tokens": entry.input_tokens,
        "output_tokens": entry.output_tokens,
        "total_tokens": entry.total_tokens,
        "search_calls": entry.search_calls,
    }


def seed_usage_store(
    usage_totals: dict[str, BucketUsageTotals],
    now: datetime | None = None,
) -> MemoryUsageStore:
    """Seed synthetic entries so `MemoryUsageStore.totals()` matches the Rust daily totals.

    The store counts requests as rows, so a bucket gets `requests` rows (the first carrying all
    tokens and searches). With tokens/searches but zero requests one row is still needed, which
    over-counts by one request (conservative for the free-tier guard).
    """
    created_at = now or datetime.now(UTC)
    entries: list[UsageEntry] = []
    for bucket, totals in usage_totals.items():
        count = totals.requests
        if count == 0 and (totals.tokens > 0 or totals.searches > 0):
            count = 1
        count = min(count, MAX_SEED_ENTRIES_PER_BUCKET)
        for index in range(count):
            first = index == 0
            entries.append(
                UsageEntry(
                    provider=bucket,
                    model_name=SNAPSHOT_MODEL_NAME,
                    task_role=SNAPSHOT_TASK_ROLE,
                    total_tokens=totals.tokens if first else 0,
                    search_calls=totals.searches if first else 0,
                    created_at=created_at,
                )
            )
    return MemoryUsageStore(entries)


# ---------------------------------------------------------------------------
# Auth
# ---------------------------------------------------------------------------


def _expected_token() -> str:
    return settings.py_ai_worker_token.strip()


def _check_worker_token(request: Request) -> None:
    expected = _expected_token()
    if not expected:
        if settings.is_production:
            # 기동 시 차단되지만, 런타임 설정 변경에 대비해 요청도 모두 거부한다.
            raise AppError(
                "WORKER_TOKEN_NOT_CONFIGURED",
                "PY_AI_WORKER_TOKEN이 설정되어 있지 않아 요청을 처리할 수 없습니다.",
                status.HTTP_503_SERVICE_UNAVAILABLE,
            )
        return  # 로컬 개발: 토큰 미설정 시 인증 생략
    provided = request.headers.get(TOKEN_HEADER) or ""
    if not hmac.compare_digest(provided.encode("utf-8"), expected.encode("utf-8")):
        raise AppError(
            "WORKER_UNAUTHORIZED",
            "워커 토큰이 올바르지 않습니다.",
            status.HTTP_401_UNAUTHORIZED,
        )


# ---------------------------------------------------------------------------
# Pipeline execution (blocking; runs in the thread pool)
# ---------------------------------------------------------------------------


def _error_response(err: AppError, usage: list[dict[str, Any]]) -> JSONResponse:
    details = {**(err.details or {}), "usage": usage}
    return JSONResponse(
        status_code=err.status_code,
        content={"error": {"code": err.code, "message": err.message, "details": details}},
    )


def run_deepagents(payload: WorkerRequest) -> JSONResponse:
    """Run `_run_live_langgraph_deepagent` on the Rust-reserved bucket (no re-routing)."""
    store = seed_usage_store(dict(payload.usage_totals))
    ctx = AiUsageContext(
        store=store,
        household_id=payload.household_id,
        recommendation_id=payload.recommendation_id,
        provider_preference=payload.provider_preference or payload.request.provider_preference,
        strict=payload.strict,
    )
    if payload.deadline_seconds is not None:
        ctx.deadline = time.monotonic() + payload.deadline_seconds
    stage_holder = {"stage": "init"}
    started = time.perf_counter()
    try:
        output = menu_agent._run_live_langgraph_deepagent(
            inventory=[row.model_dump() for row in payload.inventory],
            request=payload.request,
            resolved_region=payload.resolved_region,
            preferred_marts=payload.preferred_marts,
            stage_holder=stage_holder,
            usage_context=ctx,
            forced_bucket=payload.bucket,
            # Rust가 verify_and_match_output을 다시 수행하므로 oEmbed 네트워크 검증은 생략
            verify_youtube=False,
        )
    except AppError as app_err:
        logger.warning("AI worker deepagents failed: %s (stage=%s)", app_err.code,
                       stage_holder["stage"])
        return _error_response(app_err, [_usage_entry_json(e) for e in ctx.records])
    except Exception as exc:
        elapsed_ms = int((time.perf_counter() - started) * 1000)
        logger.exception(
            "AI worker deepagents pipeline failed at stage=%s (%dms)",
            stage_holder["stage"],
            elapsed_ms,
        )
        classified = menu_agent._classify_ai_exception(
            exc, stage=stage_holder["stage"], elapsed_ms=elapsed_ms
        )
        return _error_response(classified, [_usage_entry_json(e) for e in ctx.records])

    synthesis_model = ctx.synthesis_model or bucket_configs()[payload.bucket].model_name
    return JSONResponse(
        status_code=status.HTTP_200_OK,
        content={
            "output": output.model_dump(mode="json"),
            "synthesis_model": synthesis_model,
            "usage": [_usage_entry_json(e) for e in ctx.records],
            "notices": list(ctx.notices),
        },
    )


# ---------------------------------------------------------------------------
# App
# ---------------------------------------------------------------------------


def validate_worker_startup() -> None:
    """Fail fast in production (APP_ENV != local) without a shared worker token."""
    if _expected_token():
        return
    if settings.is_production:
        raise RuntimeError(
            "운영 환경(APP_ENV != local)에서는 PY_AI_WORKER_TOKEN 설정이 필요합니다."
        )
    logger.warning("PY_AI_WORKER_TOKEN is empty: worker token check disabled (local only)")


@asynccontextmanager
async def _lifespan(_app: FastAPI) -> AsyncIterator[None]:
    validate_worker_startup()
    yield


def create_app() -> FastAPI:
    app = FastAPI(
        title="Refrigerator Manager AI Worker",
        docs_url=None,
        redoc_url=None,
        openapi_url=None,
        lifespan=_lifespan,
    )
    register_exception_handlers(app)

    @app.get("/healthz")
    async def healthz() -> dict[str, str]:
        return {"status": "ok"}

    @app.post(WORKER_PATH)
    async def run_menu_agent_deepagents(request: Request) -> JSONResponse:
        # 토큰을 본문 파싱보다 먼저 검증한다(미인증 요청에 검증 오류 정보 노출 방지).
        _check_worker_token(request)
        body = await request.body()
        try:
            payload = WorkerRequest.model_validate_json(body)
        except ValidationError as exc:
            raise AppError(
                "VALIDATION_ERROR",
                "워커 요청 형식이 올바르지 않습니다.",
                422,
                details={
                    "errors": exc.errors(include_url=False, include_context=False,
                                         include_input=False)
                },
            ) from exc
        # LLM 호출은 동기 블로킹 → 스레드풀에서 실행해 이벤트 루프를 막지 않는다.
        return await run_in_threadpool(run_deepagents, payload)

    return app


app = create_app()
