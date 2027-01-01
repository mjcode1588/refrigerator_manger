"""Phase 26: stateless Python AI worker for the Rust server (`deepagents` pipeline only).

The Rust server (`server/`) stays the only public entry point: authentication, daily limits,
quota routing/reservation, `ai_usage_logs` persistence and result verification all happen
there. This worker only runs the LangGraph menu graph that was not ported to Rust
(docs/03-features/05-ai-menu-recommendation.md section 2.6).

Phase 268: 이름(`deepagents`)은 주소·함수 이름에 남은 옛 이름이다 — DeepAgents 총괄 에이전트는
지웠고 워커는 LangGraph 그래프 하나(`menu_agent.run_menu_graph`)만 돌린다. 그래프의 마지막 노드
(`attach_links`)가 고른 메뉴의 레시피 링크를 찾는다(Rust 는 워커 결과에 다시 검색하지 않는다).

- `GET  /healthz` -> `{"status": "ok"}` (no token)
- `POST /internal/v1/menu-agent/deepagents` (header `X-Worker-Token: <PY_AI_WORKER_TOKEN>`)
  → `{"output", "synthesis_model", "usage", "notices", "route"}` (Phase 148 `route`: the tier the
  graph's decision node picked)

No DB engine, JWT or Alembic is touched: usage is held in a per-request `MemoryUsageStore`
seeded from the Rust usage snapshot (`usage_totals`) and only the entries created during this
run are returned. Run with `uvicorn app.worker:app --host 0.0.0.0 --port 8100`.

Phase 87 guards (all errors keep `{"error": {"code", "message", "details": {"usage": []}}}`):
- no `PY_AI_WORKER_TOKEN` (local only) -> only loopback clients are accepted, others `401`;
- `Content-Length` (and the streamed body) above `PY_AI_WORKER_MAX_BODY_BYTES` -> `413`;
- more than `PY_AI_WORKER_MAX_CONCURRENCY` runs at once -> `503 WORKER_BUSY` (Rust falls back
  to the fast pipeline);
- the deadline (`deadline_seconds`) counts from when the request was received; without one the
  default is `2 * AI_MENU_TIMEOUT_SECONDS` (Phase 124).
"""

from __future__ import annotations

import asyncio
import hmac
import ipaddress
import json
import logging
import os
import re
import time
from collections.abc import AsyncIterator
from contextlib import asynccontextmanager
from datetime import UTC, datetime
from typing import Annotated, Any

from fastapi import FastAPI, Request, status
from fastapi.responses import JSONResponse
from pydantic import BaseModel, ConfigDict, Field, ValidationError
from starlette.concurrency import run_in_threadpool
from starlette.requests import ClientDisconnect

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

# Phase 119: 워커 로그 설정 — 설정이 없으면 info 로그가 버려지고 나머지도 수준·이름 없이 나갔다.
# 이미 루트 로거에 처리기가 있으면(`basicConfig`는 그때 아무것도 하지 않음) 그 설정을 그대로 쓴다.
# 사용자 내용(재고·요청 본문)은 로그에 남기지 않는다.
if not logging.getLogger().handlers:
    logging.basicConfig(
        level=os.getenv("LOG_LEVEL", "INFO").upper(),
        format="%(asctime)s %(levelname)s %(name)s %(message)s",
    )

# Phase 119: Rust 서버가 보내는 요청 id(`X-Request-ID`).
# Rust와 같은 문자 규칙(영숫자·`._-`, 4~64자)만 받는다.
REQUEST_ID_HEADER = "X-Request-ID"
_SAFE_REQUEST_ID = re.compile(r"^[A-Za-z0-9._-]{4,64}$")


def request_id_from(request: Request) -> str:
    """`X-Request-ID` 헤더 값(규칙에 맞지 않거나 없으면 `-`)."""
    raw = (request.headers.get(REQUEST_ID_HEADER) or "").strip()
    return raw if _SAFE_REQUEST_ID.fullmatch(raw) else "-"

WORKER_PATH = "/internal/v1/menu-agent/deepagents"
TOKEN_HEADER = "X-Worker-Token"
# usage_totals 시드 시 버킷당 합성 엔트리 상한 (요청 수 제한은 gemini_free(기본 20회)만 사용)
MAX_SEED_ENTRIES_PER_BUCKET = 10_000
SNAPSHOT_MODEL_NAME = "rust-usage-snapshot"
SNAPSHOT_TASK_ROLE = "SNAPSHOT"
WORKER_BUSY_CODE = "WORKER_BUSY"
PAYLOAD_TOO_LARGE_CODE = "PAYLOAD_TOO_LARGE"
# Phase 124: 본문을 받는 중 호출자가 끊음(nginx 관례 499, 실제로 받는 쪽은 없음)
CLIENT_DISCONNECTED_CODE = "CLIENT_DISCONNECTED"
CLIENT_CLOSED_REQUEST = 499
_LOOPBACK_HOSTNAMES = frozenset({"localhost"})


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
    # Phase 146: Rust 긴급도 점수·개봉 여부·보관 장소 유형 (없으면 그래프가 계산/기본값)
    urgency_score: int | None = None
    opened: bool = False
    storage_type: str | None = Field(default=None, max_length=30)


# Phase 146: 최근 메뉴·요리 기록·못 먹는 재료 목록 상한 (Rust `WORKER_MAX_HISTORY_*`)
MAX_HISTORY_ITEMS = 100
MAX_HISTORY_CHARS = 300
HistoryName = Annotated[str, Field(max_length=MAX_HISTORY_CHARS)]
# Phase 150: `cooked_dish_types` 상한 (종류 이름 20자, 종류 50개, 횟수 0~10000)
MAX_COOKED_DISH_TYPES = 50
DishTypeName = Annotated[str, Field(min_length=1, max_length=20)]
DishTypeCount = Annotated[int, Field(ge=0, le=10_000)]


class BucketUsageTotals(BaseModel):
    tokens: int = Field(default=0, ge=0)
    requests: int = Field(default=0, ge=0)
    searches: int = Field(default=0, ge=0)


class WorkerRequest(BaseModel):
    model_config = ConfigDict(extra="ignore")

    inventory: list[InventoryRow] = Field(default_factory=list, max_length=2000)
    request: MenuRecommendationRequest
    # Phase 261: 동네 기능을 없앴다. 예전 API 서버는 지역 이름을 보내고 새 서버는 고정 값을 보낸다 —
    # 어느 쪽이든 받기만 하고 쓰지 않는다(없어도 되고, 형식·길이도 검사하지 않는다). 단골 마트
    # (`preferred_marts`)도 같다(새 서버는 null 을 보낸다).
    resolved_region: Any = None
    preferred_marts: Any = None
    bucket: QuotaBucketKey
    provider_preference: ProviderPreference | None = None
    strict: bool | None = None
    usage_totals: dict[QuotaBucketKey, BucketUsageTotals] = Field(default_factory=dict)
    household_id: int | None = None
    recommendation_id: int | None = None
    # Phase 66: 서버가 이 요청을 기다리는 남은 시간(초).
    # Phase 124: 없으면 기본 마감(`default_deadline_seconds`)을 쓴다.
    deadline_seconds: float | None = Field(default=None, gt=0, le=3600)
    # Phase 146: 그래프 build_context·policy_filter·rerank 입력 (없으면 빈 목록)
    recent_menus: list[HistoryName] = Field(default_factory=list, max_length=MAX_HISTORY_ITEMS)
    recently_cooked: list[HistoryName] = Field(
        default_factory=list, max_length=MAX_HISTORY_ITEMS
    )
    avoid_ingredients: list[HistoryName] = Field(
        default_factory=list, max_length=MAX_HISTORY_ITEMS
    )
    # Phase 150: 최근 60일 `요리했어요` 기록의 메뉴 종류 빈도 {종류: 횟수} (없으면 빈 값,
    # 그래프 `rerank`의 마지막 동점 처리)
    cooked_dish_types: dict[DishTypeName, DishTypeCount] = Field(
        default_factory=dict, max_length=MAX_COOKED_DISH_TYPES
    )
    # Phase 164: 최근 60일 `별로예요` 메뉴 이름(프롬프트 `싫어한 메뉴(피하기)`·rerank 등급 3),
    # 최근 180일 `좋아요` 메뉴 종류 수(동점 처리에 좋아요 × 2), 없으면 빈 값
    disliked_menus: list[HistoryName] = Field(default_factory=list, max_length=MAX_HISTORY_ITEMS)
    liked_dish_types: dict[DishTypeName, DishTypeCount] = Field(
        default_factory=dict, max_length=MAX_COOKED_DISH_TYPES
    )


def default_deadline_seconds() -> float:
    """Phase 124: deadline used when the request carries none (`2 * AI_MENU_TIMEOUT_SECONDS`).
    The Rust server always sends one; this only bounds direct/older callers."""
    return 2.0 * max(1, int(settings.ai_menu_timeout_seconds))



def _failure_log_hint(exc: BaseException) -> str:
    """Phase 126: 실패 로그 요약. LLM 출력 검증 계열(`StructuredOutputError`, pydantic
    `ValidationError`, JSON·값 오류 = `ValueError`)은 메시지에 모델 출력(메뉴·재료 이름)이 섞이므로
    요약 없이 `-`만 남기고, 그 밖은 비밀값을 가린 요약을 남긴다."""
    for err in menu_agent._exception_chain(exc):
        if isinstance(err, (menu_agent.StructuredOutputError, ValidationError, ValueError)):
            return "-"
    return menu_agent._scrub_error_hint(exc)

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


def is_loopback_host(host: str | None) -> bool:
    """True for 127.0.0.0/8, ::1 (incl. IPv4-mapped) and `localhost`."""
    if not host:
        return False
    cleaned = host.strip().lower()
    if cleaned in _LOOPBACK_HOSTNAMES:
        return True
    try:
        addr = ipaddress.ip_address(cleaned.strip("[]").split("%", 1)[0])
    except ValueError:
        return False
    mapped = getattr(addr, "ipv4_mapped", None)
    return bool(addr.is_loopback or (mapped is not None and mapped.is_loopback))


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
        # Phase 87: 로컬 개발에서 토큰이 없으면 같은 기기(루프백)에서 온 요청만 허용한다
        # (0.0.0.0으로 띄운 워커를 같은 네트워크의 다른 기기가 인증 없이 쓰지 못하게).
        client_host = request.client.host if request.client else None
        if is_loopback_host(client_host):
            return
        raise AppError(
            "WORKER_UNAUTHORIZED",
            "워커 토큰이 설정되어 있지 않아 이 기기(루프백)의 요청만 허용합니다.",
            status.HTTP_401_UNAUTHORIZED,
        )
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


def run_deepagents(
    payload: WorkerRequest, received_at: float | None = None, request_id: str = "-"
) -> JSONResponse:
    """Run `menu_agent.run_menu_graph` on the Rust-reserved bucket (no re-routing).

    `received_at` (`time.monotonic()` at handler entry) anchors the deadline so time spent
    reading the body or waiting for a pool thread counts against it (Phase 87)."""
    store = seed_usage_store(dict(payload.usage_totals))
    ctx = AiUsageContext(
        store=store,
        household_id=payload.household_id,
        recommendation_id=payload.recommendation_id,
        provider_preference=payload.provider_preference or payload.request.provider_preference,
        strict=payload.strict,
    )
    deadline_seconds = (
        payload.deadline_seconds
        if payload.deadline_seconds is not None
        else default_deadline_seconds()
    )
    start = received_at if received_at is not None else time.monotonic()
    ctx.deadline = start + deadline_seconds
    stage_holder = {"stage": "init"}
    started = time.perf_counter()
    try:
        output = menu_agent.run_menu_graph(
            inventory=[row.model_dump() for row in payload.inventory],
            request=payload.request,
            stage_holder=stage_holder,
            usage_context=ctx,
            forced_bucket=payload.bucket,
            # Rust가 verify_and_match_output을 다시 수행하므로 oEmbed 네트워크 검증은 생략
            verify_youtube=False,
            # Phase 268: Rust 가 결과를 다시 정리한다(대신 만든 메뉴의 출처 표기는 그대로 보낸다)
            rust_finishes=True,
            history={
                "recent_menus": list(payload.recent_menus),
                "recently_cooked": list(payload.recently_cooked),
                "avoid_ingredients": list(payload.avoid_ingredients),
                "cooked_dish_types": dict(payload.cooked_dish_types),
                "disliked_menus": list(payload.disliked_menus),
                "liked_dish_types": dict(payload.liked_dish_types),
            },
        )
    except AppError as app_err:
        logger.warning(
            "AI worker deepagents failed: %s (stage=%s) [request_id=%s]",
            app_err.code,
            stage_holder["stage"],
            request_id,
        )
        return _error_response(app_err, [_usage_entry_json(e) for e in ctx.records])
    except Exception as exc:
        elapsed_ms = int((time.perf_counter() - started) * 1000)
        # Phase 124: 전체 추적에는 모델 출력(메뉴·재료 이름)이 섞일 수 있어 예외 종류와 가린
        # 요약만 남기고, 추적은 DEBUG일 때만 붙인다.
        logger.error(
            "AI worker deepagents pipeline failed at stage=%s (%dms) [request_id=%s]: %s: %s",
            stage_holder["stage"],
            elapsed_ms,
            request_id,
            type(exc).__name__,
            _failure_log_hint(exc),
            exc_info=exc if logger.isEnabledFor(logging.DEBUG) else None,
        )
        classified = menu_agent._classify_ai_exception(
            exc,
            stage=stage_holder["stage"],
            elapsed_ms=elapsed_ms,
            # Phase 124: 이 실행이 실제로 쓴 모델(Rust가 정한 버킷의 모델)
            model=bucket_configs()[payload.bucket].model_name,
        )
        return _error_response(classified, [_usage_entry_json(e) for e in ctx.records])

    synthesis_model = ctx.synthesis_model or bucket_configs()[payload.bucket].model_name
    content: dict[str, Any] = {
        "output": output.model_dump(mode="json"),
        "synthesis_model": synthesis_model,
        "usage": [_usage_entry_json(e) for e in ctx.records],
        "notices": list(ctx.notices),
        # Phase 148: 결정 노드가 고른 실행 등급 {tier, reason, decided_by, escalated_from?,
        # } (Rust 가 결과 메타데이터·로그에 남김, 옛 Rust 는 무시. Phase 263: `price_lookup` 없음)
        "route": ctx.route_info,
    }
    trace = _response_trace(ctx.trace_info, request_id)
    if trace is not None:
        # Phase 241: 실행 요약(수치만, 선택 항목 — 없으면 키를 넣지 않는다).
        # Rust 는 모르는 키를 무시한다.
        content["trace"] = trace
    return JSONResponse(status_code=status.HTTP_200_OK, content=content)


# Phase 241: 응답 `trace`의 크기 상한(바이트). 넘으면 요약을 빼고 응답한다.
MAX_TRACE_BYTES = 4096


def _response_trace(trace: dict[str, Any] | None, request_id: str) -> dict[str, Any] | None:
    """Phase 241: 응답에 넣을 실행 요약을 확인하고 요약 한 줄을 INFO로 남긴다(요청당 한 번).
    JSON으로 만들 수 없거나 너무 크면, 또는 로그를 만들다 실패하면 요약 없이 응답한다."""
    if not trace:
        return None
    try:
        size = len(json.dumps(trace, ensure_ascii=False).encode("utf-8"))
        if size > MAX_TRACE_BYTES:
            logger.warning("menu_graph trace dropped (%d bytes) [request_id=%s]", size, request_id)
            return None
        from app.services import menu_graph  # 지연 import (menu_agent 와 같은 방식)

        logger.info("%s", menu_graph.trace_log_line(trace, request_id))
    except Exception as exc:  # noqa: BLE001 - 요약은 선택 사항
        logger.warning(
            "menu_graph trace skipped (%s) [request_id=%s]", type(exc).__name__, request_id
        )
        return None
    return trace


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


def warn_ignored_settings() -> None:
    """Phase 268: 받기는 하지만 더는 쓰지 않는 설정을 시작할 때 한 번 알린다."""
    if settings.ai_decision_mode.strip().lower() not in ("", "rules"):
        logger.warning(
            "AI_DECISION_MODE=%s is ignored since Phase 268: the route is decided by the rule "
            "table only (the decision model was removed)",
            settings.ai_decision_mode.strip()[:20],
        )


@asynccontextmanager
async def _lifespan(_app: FastAPI) -> AsyncIterator[None]:
    validate_worker_startup()
    warn_ignored_settings()
    yield


def _max_body_bytes() -> int:
    return max(1, int(settings.py_ai_worker_max_body_bytes))


def _payload_too_large(limit: int) -> AppError:
    return AppError(
        PAYLOAD_TOO_LARGE_CODE,
        "워커 요청 본문이 너무 큽니다.",
        413,
        details={"max_bytes": limit},
    )


def _check_content_length(request: Request, limit: int) -> None:
    """Reject by `Content-Length` before reading any of the body."""
    raw = request.headers.get("content-length")
    if raw is None:
        return
    try:
        declared = int(raw)
    except ValueError:
        declared = -1
    if declared < 0:
        raise AppError(
            "VALIDATION_ERROR",
            "Content-Length 헤더가 올바르지 않습니다.",
            status.HTTP_400_BAD_REQUEST,
        )
    if declared > limit:
        raise _payload_too_large(limit)


async def _read_body_limited(request: Request, limit: int) -> bytes:
    """Read the body in chunks and stop as soon as it exceeds `limit` (chunked uploads or a
    wrong `Content-Length`)."""
    chunks: list[bytes] = []
    size = 0
    async for chunk in request.stream():
        size += len(chunk)
        if size > limit:
            raise _payload_too_large(limit)
        chunks.append(chunk)
    return b"".join(chunks)


def create_app() -> FastAPI:
    app = FastAPI(
        title="Refrigerator Manager AI Worker",
        docs_url=None,
        redoc_url=None,
        openapi_url=None,
        lifespan=_lifespan,
    )
    register_exception_handlers(app)
    # Phase 87: 프로세스 전체 동시 실행 상한(이 앱의 이벤트 루프 하나에서만 사용).
    max_concurrency = max(1, int(settings.py_ai_worker_max_concurrency))
    run_slots = asyncio.Semaphore(max_concurrency)
    app.state.max_concurrency = max_concurrency

    @app.exception_handler(AppError)
    async def worker_app_error_handler(_request: Request, exc: AppError) -> JSONResponse:
        # 워커 오류는 모두 Rust가 읽는 형태(details.usage 포함)로 응답한다.
        return _error_response(exc, [])

    @app.get("/healthz")
    async def healthz() -> dict[str, str]:
        return {"status": "ok"}

    @app.post(WORKER_PATH)
    async def run_menu_agent_deepagents(request: Request) -> JSONResponse:
        # Phase 87: 마감은 요청을 받은 시각부터 센다(본문 읽기·스레드 대기 포함).
        received_at = time.monotonic()
        # 토큰을 본문 파싱보다 먼저 검증한다(미인증 요청에 검증 오류 정보 노출 방지).
        _check_worker_token(request)
        limit = _max_body_bytes()
        _check_content_length(request, limit)
        if run_slots.locked():
            # 기다리지 않고 바로 거절 → Rust가 빠른 경로(fast)로 대체한다.
            raise AppError(
                WORKER_BUSY_CODE,
                "AI 워커가 다른 추천을 처리하고 있습니다.",
                status.HTTP_503_SERVICE_UNAVAILABLE,
                details={"max_concurrency": max_concurrency},
            )
        async with run_slots:
            return await _handle_run(request, limit, received_at)

    async def _handle_run(request: Request, limit: int, received_at: float) -> JSONResponse:
        try:
            body = await _read_body_limited(request, limit)
        except ClientDisconnect:
            # Phase 124: 본문을 읽는 중 호출자가 끊으면 받을 사람이 없으므로 조용히 끝낸다
            # (ERROR·추적 없이). 슬롯은 호출한 쪽의 `async with`가 해제한다.
            logger.info(
                "AI worker client disconnected while sending the body [request_id=%s]",
                request_id_from(request),
            )
            return JSONResponse(
                status_code=CLIENT_CLOSED_REQUEST,
                content={
                    "error": {
                        "code": CLIENT_DISCONNECTED_CODE,
                        "message": "요청 본문을 받는 중 연결이 끊겼습니다.",
                        "details": {"usage": []},
                    }
                },
            )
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
        # 클라이언트가 끊겨도 스레드가 끝날 때까지 기다리므로 슬롯은 실제 실행 동안 유지된다.
        return await run_in_threadpool(
            run_deepagents, payload, received_at, request_id_from(request)
        )

    return app


app = create_app()
