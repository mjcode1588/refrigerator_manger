"""Phase 24: multi-LLM free-tier quota buckets, tiered routing and usage logging.

Buckets (= `ai_usage_logs.provider`):
- `openai_bulk`    : OPENAI_BULK_MODEL (gpt-5.6-luna) — bulk work (SUPERVISOR / SYNTHESIS)
- `openai_premium` : OPENAI_PREMIUM_MODEL (gpt-6-luna) — minimal use (auto: REPAIR only,
                     balanced_premium: SYNTHESIS), auto-demoted to openai_bulk when low
- `gemini_free`    : GEMINI_MODEL (+ GEMINI_FALLBACK_MODELS) — Google Search grounding

Usage is aggregated server-wide (all households) per bucket since local midnight of the
bucket's reset timezone. "Check remaining -> reserve estimate" is done atomically under a
process-wide lock (single-worker deployment on OCI 1GB).
"""

from __future__ import annotations

import itertools
import logging
import threading
import time
from collections.abc import Callable, Iterable
from dataclasses import dataclass, field
from datetime import UTC, datetime, timedelta
from typing import Any, Protocol
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

from sqlalchemy import delete, func, select
from sqlalchemy.orm import Session

from app.core.config import settings
from app.core.errors import AppError
from app.db.models import AiUsageLog
from app.schemas.menu_recommendation import (
    PROVIDER_PREFERENCES,
    AiQuotaBucketStatus,
    UsageBreakdownEntry,
    UsageSummary,
)

logger = logging.getLogger(__name__)

BUCKET_OPENAI_BULK = "openai_bulk"
BUCKET_OPENAI_PREMIUM = "openai_premium"
BUCKET_GEMINI_FREE = "gemini_free"
BUCKET_ORDER: tuple[str, ...] = (BUCKET_OPENAI_BULK, BUCKET_OPENAI_PREMIUM, BUCKET_GEMINI_FREE)
BUCKET_LABELS: dict[str, str] = {
    BUCKET_OPENAI_BULK: "OpenAI 대량 (무료)",
    BUCKET_OPENAI_PREMIUM: "OpenAI 상위 (무료)",
    BUCKET_GEMINI_FREE: "Gemini 무료",
}

TASK_SUPERVISOR = "SUPERVISOR"
TASK_RECIPE_RESEARCH = "RECIPE_RESEARCH"
# Phase 263: 가격 정보를 없앴다 — 워커는 이 역할로 호출하지 않는다. 예전에 기록된 사용량을 읽는
# 쪽(검색 역할 분류)을 위해 이름만 남긴다(Rust `TASK_PRICE_RESEARCH`).
TASK_PRICE_RESEARCH = "PRICE_RESEARCH"
TASK_SYNTHESIS = "SYNTHESIS"
TASK_REPAIR = "REPAIR"
# Phase 148: 워커 결정 노드의 선택적 결정 모델 호출(AI_DECISION_MODE=model, 애매할 때만)
TASK_DECISION = "DECISION"
# Phase 241: 요청을 보낸 뒤 시간 초과 등으로 사용량을 받지 못한 호출의 추정치 기록
# (Rust `TASK_TIMEOUT_ESTIMATE`와 같은 값. 호출 단계가 아니므로 TASK_ROLES에는 넣지 않는다)
TASK_TIMEOUT_ESTIMATE = "TIMEOUT_ESTIMATE"
TASK_ROLES: tuple[str, ...] = (
    TASK_SUPERVISOR,
    TASK_RECIPE_RESEARCH,
    TASK_PRICE_RESEARCH,
    TASK_SYNTHESIS,
    TASK_REPAIR,
    TASK_DECISION,
)
RESEARCH_ROLES = frozenset({TASK_RECIPE_RESEARCH, TASK_PRICE_RESEARCH})
# 한도를 넘어도(non-strict) openai_bulk 로 계속하지 않는 선택 단계 (실패하면 건너뜀)
OPTIONAL_ROLES = frozenset({TASK_DECISION})

FREE_QUOTA_EXHAUSTED_CODE = "AI_FREE_QUOTA_EXHAUSTED"
FREE_QUOTA_EXHAUSTED_MESSAGE = (
    "오늘 사용할 수 있는 무료 AI 사용량을 모두 사용했습니다. 리셋 이후 다시 시도해 주세요. "
    "(오늘 추천 횟수는 차감되지 않았습니다)"
)
# Phase 263: 가격 정보를 없앴다 — 안내의 `레시피·가격 링크` 에서 `·가격` 을 뺐다(Rust 와 같은 글)
SEARCH_EXHAUSTED_NOTICE = (
    "오늘 무료 웹검색 한도를 모두 사용해 검색 없이 추천했어요. "
    "레시피 링크는 검색 결과 페이지로 안내해요."
)

# task_role별 후보 버킷 순서 (05-ai-menu-recommendation.md 2.5절 3)).
# 연구(검색) 단계에서 openai_bulk는 "검색 없이 지식 기반 + 결정론적 검색 링크" 경로를 뜻한다.
# SUPERVISOR는 DeepAgents(LangChain ChatOpenAI) 전용이므로 항상 openai_bulk.
_AUTO_ROUTES: dict[str, list[str]] = {
    TASK_RECIPE_RESEARCH: [BUCKET_GEMINI_FREE, BUCKET_OPENAI_BULK],
    TASK_PRICE_RESEARCH: [BUCKET_GEMINI_FREE, BUCKET_OPENAI_BULK],
    TASK_SUPERVISOR: [BUCKET_OPENAI_BULK],
    TASK_SYNTHESIS: [BUCKET_OPENAI_BULK, BUCKET_GEMINI_FREE],
    TASK_REPAIR: [BUCKET_OPENAI_PREMIUM, BUCKET_OPENAI_BULK],
    # 가장 싼 버킷 먼저 (Gemini 무료 → openai_bulk)
    TASK_DECISION: [BUCKET_GEMINI_FREE, BUCKET_OPENAI_BULK],
}
ROUTING_TABLE: dict[str, dict[str, list[str]]] = {
    "auto": _AUTO_ROUTES,
    "openai_bulk": {
        **_AUTO_ROUTES,
        TASK_SYNTHESIS: [BUCKET_OPENAI_BULK, BUCKET_GEMINI_FREE],
        TASK_REPAIR: [BUCKET_OPENAI_BULK],
    },
    "gemini_free": {
        **_AUTO_ROUTES,
        TASK_SYNTHESIS: [BUCKET_GEMINI_FREE, BUCKET_OPENAI_BULK],
        TASK_REPAIR: [BUCKET_GEMINI_FREE, BUCKET_OPENAI_BULK],
    },
    "balanced_premium": {
        **_AUTO_ROUTES,
        TASK_SYNTHESIS: [BUCKET_OPENAI_PREMIUM, BUCKET_OPENAI_BULK, BUCKET_GEMINI_FREE],
    },
}


# ---------------------------------------------------------------------------
# Bucket configuration & reset periods
# ---------------------------------------------------------------------------


@dataclass(frozen=True)
class BucketConfig:
    bucket: str
    label: str
    model_name: str
    configured: bool
    token_limit: int
    request_limit: int | None
    search_limit: int
    reset_timezone: str


def bucket_configs() -> dict[str, BucketConfig]:
    openai_ok = bool(settings.openai_api_key.strip())
    gemini_ok = bool(settings.gemini_api_key.strip())
    return {
        BUCKET_OPENAI_BULK: BucketConfig(
            bucket=BUCKET_OPENAI_BULK,
            label=BUCKET_LABELS[BUCKET_OPENAI_BULK],
            model_name=settings.openai_bulk_model,
            configured=openai_ok,
            token_limit=max(0, settings.openai_bulk_daily_token_limit),
            request_limit=None,
            # strict 모드는 OpenAI 내장 web_search(호출당 과금 가능)를 쓰지 않는다
            search_limit=0,
            reset_timezone=settings.openai_quota_reset_timezone,
        ),
        BUCKET_OPENAI_PREMIUM: BucketConfig(
            bucket=BUCKET_OPENAI_PREMIUM,
            label=BUCKET_LABELS[BUCKET_OPENAI_PREMIUM],
            model_name=settings.openai_premium_model,
            configured=openai_ok,
            token_limit=max(0, settings.openai_premium_daily_token_limit),
            request_limit=None,
            search_limit=0,
            reset_timezone=settings.openai_quota_reset_timezone,
        ),
        BUCKET_GEMINI_FREE: BucketConfig(
            bucket=BUCKET_GEMINI_FREE,
            label=BUCKET_LABELS[BUCKET_GEMINI_FREE],
            model_name=settings.gemini_model,
            configured=gemini_ok,
            token_limit=max(0, settings.gemini_daily_token_limit),
            request_limit=max(0, settings.gemini_daily_request_limit),
            search_limit=max(0, settings.gemini_daily_search_limit),
            reset_timezone=settings.gemini_quota_reset_timezone,
        ),
    }


def _zone(tz_name: str) -> ZoneInfo:
    try:
        return ZoneInfo(tz_name)
    except (ZoneInfoNotFoundError, ValueError):
        logger.warning("Unknown quota reset timezone %r; falling back to UTC", tz_name)
        return ZoneInfo("UTC")


def period_bounds(tz_name: str, now: datetime | None = None) -> tuple[datetime, datetime]:
    """Return (start_utc, next_reset_utc) of the current day in `tz_name` (DST-aware)."""
    zone = _zone(tz_name)
    current = (now or datetime.now(UTC)).astimezone(zone)
    start_local = current.replace(hour=0, minute=0, second=0, microsecond=0)
    next_day = (start_local + timedelta(days=1)).date()
    end_local = datetime(next_day.year, next_day.month, next_day.day, tzinfo=zone)
    return start_local.astimezone(UTC), end_local.astimezone(UTC)


def effective_openai_fallback_models() -> list[str]:
    """OPENAI_FALLBACK_MODELS filtered by the strict free-tier guard (free bucket models only)."""
    models = settings.openai_fallback_models_list
    if not settings.ai_strict_free_tier_guard:
        return models
    free_models = {settings.openai_bulk_model, settings.openai_premium_model}
    excluded = [m for m in models if m not in free_models]
    if excluded:
        logger.warning(
            "AI_STRICT_FREE_TIER_GUARD: excluding non-free fallback model(s) %s", excluded
        )
    return [m for m in models if m in free_models]


def resolve_provider_preference(value: str | None) -> str:
    if value in PROVIDER_PREFERENCES:
        return str(value)
    default = settings.ai_routing_strategy.strip().lower()
    return default if default in PROVIDER_PREFERENCES else "auto"


# ---------------------------------------------------------------------------
# Usage stores
# ---------------------------------------------------------------------------


@dataclass
class UsageTotals:
    tokens: int = 0
    requests: int = 0
    searches: int = 0

    def plus(self, other: UsageTotals) -> UsageTotals:
        return UsageTotals(
            self.tokens + other.tokens,
            self.requests + other.requests,
            self.searches + other.searches,
        )


@dataclass
class UsageEntry:
    provider: str
    model_name: str
    task_role: str
    input_tokens: int = 0
    output_tokens: int = 0
    total_tokens: int = 0
    search_calls: int = 0
    household_id: int | None = None
    recommendation_id: int | None = None
    created_at: datetime = field(default_factory=lambda: datetime.now(UTC))


class UsageStore(Protocol):
    def totals(self, bucket: str, start: datetime, end: datetime) -> UsageTotals: ...

    def add(self, entry: UsageEntry) -> None: ...


class DbUsageStore:
    """Persists each LLM call immediately in its own short-lived session so the rows survive
    a rollback of the caller's transaction (success or failure must both be recorded)."""

    def __init__(self, session_factory: Callable[[], Session]) -> None:
        self._session_factory = session_factory
        self._lock = threading.Lock()

    def totals(self, bucket: str, start: datetime, end: datetime) -> UsageTotals:
        with self._lock, self._session_factory() as db:
            row = db.execute(
                select(
                    func.coalesce(func.sum(AiUsageLog.total_tokens), 0),
                    func.count(AiUsageLog.id),
                    func.coalesce(func.sum(AiUsageLog.search_calls), 0),
                ).where(
                    AiUsageLog.provider == bucket,
                    AiUsageLog.created_at >= start,
                    AiUsageLog.created_at < end,
                )
            ).one()
        return UsageTotals(int(row[0] or 0), int(row[1] or 0), int(row[2] or 0))

    def add(self, entry: UsageEntry) -> None:
        with self._lock, self._session_factory() as db:
            db.add(
                AiUsageLog(
                    household_id=entry.household_id,
                    recommendation_id=entry.recommendation_id,
                    provider=entry.provider[:32],
                    model_name=entry.model_name[:64],
                    task_role=entry.task_role[:32],
                    input_tokens=entry.input_tokens,
                    output_tokens=entry.output_tokens,
                    total_tokens=entry.total_tokens,
                    search_calls=entry.search_calls,
                    created_at=entry.created_at,
                )
            )
            db.commit()


class MemoryUsageStore:
    """In-memory store for tests / callers without a DB session."""

    def __init__(self, entries: Iterable[UsageEntry] | None = None) -> None:
        self.entries: list[UsageEntry] = list(entries or [])
        self._lock = threading.Lock()

    def totals(self, bucket: str, start: datetime, end: datetime) -> UsageTotals:
        with self._lock:
            rows = [
                e for e in self.entries
                if e.provider == bucket and start <= e.created_at < end
            ]
        return UsageTotals(
            sum(e.total_tokens for e in rows),
            len(rows),
            sum(e.search_calls for e in rows),
        )

    def add(self, entry: UsageEntry) -> None:
        with self._lock:
            self.entries.append(entry)


def db_usage_store(db: Session) -> DbUsageStore:
    from sqlalchemy.orm import sessionmaker

    return DbUsageStore(
        sessionmaker(bind=db.get_bind(), autoflush=False, expire_on_commit=False)
    )


# ---------------------------------------------------------------------------
# Bucket status
# ---------------------------------------------------------------------------


def _safe_threshold(limit: int) -> float:
    margin = min(100, max(0, settings.ai_quota_safety_margin_percent))
    return limit * (100 - margin) / 100


def build_bucket_status(
    cfg: BucketConfig,
    totals: UsageTotals,
    resets_at: datetime,
) -> AiQuotaBucketStatus:
    tokens_remaining = max(0, cfg.token_limit - totals.tokens)
    raw_percent = totals.tokens * 100 / cfg.token_limit if cfg.token_limit > 0 else 100.0
    percent = round(min(100.0, raw_percent), 1)
    request_pct = (
        totals.requests * 100 / cfg.request_limit
        if cfg.request_limit
        else 0.0
    )
    if not cfg.configured:
        state = "UNCONFIGURED"
    elif (
        cfg.token_limit <= 0
        or totals.tokens >= _safe_threshold(cfg.token_limit)
        or (
            cfg.request_limit is not None
            and (cfg.request_limit <= 0 or totals.requests >= _safe_threshold(cfg.request_limit))
        )
    ):
        state = "EXHAUSTED"
    elif max(raw_percent, request_pct) >= settings.ai_quota_low_percent:
        state = "LOW"
    else:
        state = "AVAILABLE"
    return AiQuotaBucketStatus(
        bucket=cfg.bucket,  # type: ignore[arg-type]
        label=cfg.label,
        model_name=cfg.model_name,
        configured=cfg.configured,
        token_limit=cfg.token_limit,
        tokens_used=totals.tokens,
        tokens_remaining=tokens_remaining,
        token_usage_percent=percent,
        request_limit=cfg.request_limit,
        requests_used=totals.requests,
        requests_remaining=(
            max(0, cfg.request_limit - totals.requests) if cfg.request_limit is not None else None
        ),
        search_limit=cfg.search_limit,
        searches_used=totals.searches,
        searches_remaining=max(0, cfg.search_limit - totals.searches),
        status=state,  # type: ignore[arg-type]
        resets_at=resets_at,
    )


def get_quota_statuses(
    store: UsageStore,
    now: datetime | None = None,
    extra: dict[str, UsageTotals] | None = None,
) -> list[AiQuotaBucketStatus]:
    """Bucket statuses in fixed order openai_bulk, openai_premium, gemini_free."""
    configs = bucket_configs()
    statuses: list[AiQuotaBucketStatus] = []
    for bucket in BUCKET_ORDER:
        cfg = configs[bucket]
        start, end = period_bounds(cfg.reset_timezone, now)
        totals = store.totals(bucket, start, end)
        if extra and bucket in extra:
            totals = totals.plus(extra[bucket])
        statuses.append(build_bucket_status(cfg, totals, end))
    return statuses


def active_providers(statuses: Iterable[AiQuotaBucketStatus]) -> list[str]:
    return [s.bucket for s in statuses if s.status in ("AVAILABLE", "LOW")]


# ---------------------------------------------------------------------------
# Reservations (process-wide lock)
# ---------------------------------------------------------------------------

_RESERVATION_LOCK = threading.Lock()
_RESERVATIONS: dict[int, tuple[str, UsageTotals]] = {}
_RESERVATION_IDS = itertools.count(1)


def _reserved_totals() -> dict[str, UsageTotals]:
    out: dict[str, UsageTotals] = {}
    for bucket, totals in _RESERVATIONS.values():
        out[bucket] = out.get(bucket, UsageTotals()).plus(totals)
    return out


def reset_reservations_for_tests() -> None:
    with _RESERVATION_LOCK:
        _RESERVATIONS.clear()


@dataclass
class Reservation:
    id: int
    bucket: str
    with_search: bool


def _estimated_tokens() -> int:
    return max(0, settings.ai_menu_estimated_tokens_per_run)


def _premium_allowed(status: AiQuotaBucketStatus) -> bool:
    return (
        status.status == "AVAILABLE"
        and status.tokens_remaining >= settings.ai_premium_min_remaining_tokens
    )


def _can_afford(status: AiQuotaBucketStatus, est_tokens: int, *, strict: bool) -> bool:
    if status.status == "UNCONFIGURED":
        return False
    if not strict:
        return status.status != "EXHAUSTED" or status.bucket == BUCKET_OPENAI_BULK
    if status.status == "EXHAUSTED":
        return False
    if _safe_threshold(status.token_limit) - status.tokens_used < est_tokens:
        return False
    if status.request_limit is not None and status.requests_used + 1 > _safe_threshold(
        status.request_limit
    ):
        return False
    return True


def _search_available(status: AiQuotaBucketStatus) -> bool:
    return status.search_limit > 0 and status.searches_used < status.search_limit


def search_quota_low(status: AiQuotaBucketStatus) -> bool:
    """Phase 268 (Rust `search_quota_low`): 검색 한도가 적은지 — 고른 요리의 링크 찾기처럼 없어도
    되는 검색은 이때 하지 않는다(남은 검색은 후보 없이 메뉴를 찾아야 하는 요청에 남긴다). Gemini
    버킷이 `LOW` 이하이거나(토큰·요청 수 기준, `AI_QUOTA_LOW_PERCENT`), 오늘 남은 검색 수가
    예비분(`AI_LINK_SEARCH_RESERVE`, 기본 4) 이하면 적다고 본다. 후보가 보이는 요청이 대부분이라
    예비분은 비율이 아니라 횟수로 둔다(기본 한도 20회면 전과 같이 16회를 쓴 뒤에 멈춘다)."""
    if status.status != "AVAILABLE" or not _search_available(status):
        return True
    remaining = status.search_limit - status.searches_used
    return remaining <= max(0, settings.ai_link_search_reserve)


# ---------------------------------------------------------------------------
# Per-run usage context (routing + reservation + recording)
# ---------------------------------------------------------------------------


class WorkerDeadlineExceeded(TimeoutError):
    """Phase 66: the per-request worker deadline passed (classified as `504 AI_TIMEOUT`)."""


# Phase 87: 마감이 있을 때 호출 하나의 HTTP 제한 시간 = min(설정값, 남은 시간 - 여유).
# 여유는 응답 직렬화·네트워크 왕복 몫으로, 서버가 먼저 끊어 사용량을 잃지 않게 한다.
DEADLINE_CALL_BUFFER_SECONDS = 1.5
MIN_CALL_TIMEOUT_SECONDS = 0.5


def deadline_call_timeout(configured: float, remaining: float | None) -> float:
    """Per-call timeout bounded by the remaining deadline budget (minus a small buffer)."""
    if remaining is None:
        return configured
    budget = remaining - DEADLINE_CALL_BUFFER_SECONDS
    return max(MIN_CALL_TIMEOUT_SECONDS, min(configured, budget))


class AiUsageContext:
    """Routing/recording facade passed through one recommendation run."""

    def __init__(
        self,
        *,
        store: UsageStore | None = None,
        household_id: int | None = None,
        recommendation_id: int | None = None,
        provider_preference: str | None = None,
        strict: bool | None = None,
    ) -> None:
        self.store: UsageStore = store if store is not None else MemoryUsageStore()
        self.household_id = household_id
        self.recommendation_id = recommendation_id
        self.provider_preference = resolve_provider_preference(provider_preference)
        self.strict = settings.ai_strict_free_tier_guard if strict is None else strict
        self.records: list[UsageEntry] = []
        self.notices: list[str] = []
        self.synthesis_model: str | None = None
        self.search_skipped = False
        # Phase 148: 워커 결정 노드 결과(응답 `route`) — 그래프가 결정하지 않았으면 None
        self.route_info: dict[str, Any] | None = None
        # Phase 241: 그래프 실행 요약(응답 `trace`, 수치만) — 만들지 못했으면 None
        self.trace_info: dict[str, Any] | None = None
        # Phase 241: 이번 실행에서 OpenAI `insufficient_quota`(크레딧 소진)를 받았는지
        # (Rust `openai_insufficient_quota`: 남은 OpenAI 모델·버킷을 건너뛴다)
        self.openai_insufficient_quota = False
        # Phase 257: 이 실행에서 제공자가 요청마다 만든 응답 형식(`catalog_title`)을 거절해 고정
        # 형식으로 다시 불렀는지 — 그 뒤의 호출(다른 모델·수리·다시 생성)은 모두 고정 형식을 쓴다
        self.catalog_schema_fallback = False
        # Phase 257: 마지막으로 성공한 합성·수리 호출이 `catalog_title` 칸이 있는 형식이었는지
        self.catalog_choice_in_output = False
        # Phase 66: 절대 마감 시각(time.monotonic 기준). None이면 전체 제한 없음(이전 동작).
        self.deadline: float | None = None

    # --- deadline (Phase 66) -----------------------------------------------
    def remaining_seconds(self) -> float | None:
        if self.deadline is None:
            return None
        return self.deadline - time.monotonic()

    def check_deadline(self, where: str) -> None:
        """Raise `WorkerDeadlineExceeded` once the request deadline has passed, so no further
        LLM or search call starts after the Rust server has given up on this request."""
        remaining = self.remaining_seconds()
        if remaining is not None and remaining <= 0:
            raise WorkerDeadlineExceeded(f"worker deadline exceeded before {where}")

    def call_timeout(self, configured: float, where: str) -> float:
        """Phase 87: check the deadline before one outbound call and return its HTTP timeout
        (`configured` when no deadline is set)."""
        self.check_deadline(where)
        return deadline_call_timeout(configured, self.remaining_seconds())

    # --- status -----------------------------------------------------------
    def statuses(self, *, include_reservations: bool = True) -> dict[str, AiQuotaBucketStatus]:
        extra = _reserved_totals() if include_reservations else None
        return {s.bucket: s for s in get_quota_statuses(self.store, extra=extra)}

    def route(self, task_role: str) -> list[str]:
        """Ordered, usable candidate buckets for a task role (EXHAUSTED/UNCONFIGURED skipped,
        openai_premium auto-demoted to openai_bulk when low)."""
        statuses = self.statuses()
        return self._route_with(task_role, statuses)

    def _route_with(
        self, task_role: str, statuses: dict[str, AiQuotaBucketStatus]
    ) -> list[str]:
        raw = ROUTING_TABLE[self.provider_preference][task_role]
        ordered: list[str] = []
        for bucket in raw:
            if bucket == BUCKET_OPENAI_PREMIUM and not _premium_allowed(statuses[bucket]):
                bucket = BUCKET_OPENAI_BULK  # 상위 모델 자동 강등
            if bucket not in ordered:
                ordered.append(bucket)
        est = _estimated_tokens()
        usable = [
            b for b in ordered if _can_afford(statuses[b], est, strict=self.strict)
        ]
        if (
            not usable
            and not self.strict
            and statuses[BUCKET_OPENAI_BULK].configured
            and task_role not in RESEARCH_ROLES
            and task_role not in OPTIONAL_ROLES
        ):
            usable = [BUCKET_OPENAI_BULK]  # 운영자 명시 non-strict: 한도 초과 후에도 계속
        return usable

    def search_available(self) -> bool:
        return _search_available(self.statuses()[BUCKET_GEMINI_FREE])

    def search_state(self) -> str:
        """Phase 268: 고른 요리의 링크 찾기가 검색해도 되는지 — `ok`·`low`(한도가 적음)·
        `exhausted`(검색 한도가 끝남)·`off`(Gemini 미설정). `menu_links.QUOTA_*` 와 같은 값."""
        status = self.statuses()[BUCKET_GEMINI_FREE]
        if not status.configured:
            return "off"
        if not _search_available(status):
            return "exhausted"
        return "low" if search_quota_low(status) else "ok"

    # --- reservations -----------------------------------------------------
    def reserve(self, bucket: str, *, with_search: bool = False) -> Reservation | None:
        """Atomically check remaining quota and reserve the run estimate for one call."""
        est = _estimated_tokens()
        with _RESERVATION_LOCK:
            statuses = {
                s.bucket: s
                for s in get_quota_statuses(self.store, extra=_reserved_totals())
            }
            status = statuses[bucket]
            if not _can_afford(status, est, strict=self.strict):
                return None
            if with_search and not _search_available(status):
                return None
            rid = next(_RESERVATION_IDS)
            _RESERVATIONS[rid] = (
                bucket,
                UsageTotals(tokens=est, requests=1, searches=1 if with_search else 0),
            )
        return Reservation(id=rid, bucket=bucket, with_search=with_search)

    def release(self, reservation: Reservation | None) -> None:
        if reservation is None:
            return
        with _RESERVATION_LOCK:
            _RESERVATIONS.pop(reservation.id, None)

    # --- recording --------------------------------------------------------
    def record(
        self,
        *,
        provider: str,
        model_name: str,
        task_role: str,
        input_tokens: int = 0,
        output_tokens: int = 0,
        total_tokens: int | None = None,
        search_calls: int = 0,
    ) -> UsageEntry:
        entry = UsageEntry(
            provider=provider,
            model_name=model_name,
            task_role=task_role,
            input_tokens=max(0, int(input_tokens)),
            output_tokens=max(0, int(output_tokens)),
            total_tokens=max(
                0,
                int(total_tokens) if total_tokens else int(input_tokens) + int(output_tokens),
            ),
            search_calls=max(0, int(search_calls)),
            household_id=self.household_id,
            recommendation_id=self.recommendation_id,
        )
        self.records.append(entry)
        try:
            self.store.add(entry)
        except Exception:
            logger.exception("Failed to persist AI usage log (provider=%s)", provider)
        return entry

    def record_estimate(self, bucket: str, *, with_search: bool = False) -> UsageEntry:
        """Phase 241: 사용량을 받지 못했지만 제공자가 토큰을 썼을 수 있는 호출을 예약 추정치로
        기록한다 (Rust `record_reservation_estimate`: 예약한 버킷·그 버킷의 기본 모델,
        `TIMEOUT_ESTIMATE`, 입력·출력 0, 합계 = 실행당 추정 토큰, 검색 예약이면 검색 1회)."""
        return self.record(
            provider=bucket,
            model_name=bucket_configs()[bucket].model_name,
            task_role=TASK_TIMEOUT_ESTIMATE,
            total_tokens=_estimated_tokens(),
            search_calls=1 if with_search else 0,
        )

    def add_notice(self, text: str) -> None:
        if text not in self.notices:
            self.notices.append(text)

    # --- errors -----------------------------------------------------------
    def quota_exhausted_error(self, task_role: str = TASK_SYNTHESIS) -> AppError:
        statuses = self.statuses(include_reservations=False)
        raw = ROUTING_TABLE[self.provider_preference][task_role]
        exhausted: list[str] = []
        for bucket in raw:
            if bucket == BUCKET_OPENAI_PREMIUM and not _premium_allowed(statuses[bucket]):
                bucket = BUCKET_OPENAI_BULK
            if statuses[bucket].configured and bucket not in exhausted:
                exhausted.append(bucket)
        return build_free_quota_exhausted_error(
            exhausted_buckets=exhausted,
            statuses=statuses,
            provider_preference=self.provider_preference,
        )


def build_free_quota_exhausted_error(
    *,
    exhausted_buckets: list[str],
    statuses: dict[str, AiQuotaBucketStatus],
    provider_preference: str,
) -> AppError:
    resets = [statuses[b].resets_at for b in exhausted_buckets if b in statuses]
    resets_at = min(resets) if resets else min(s.resets_at for s in statuses.values())
    return AppError(
        FREE_QUOTA_EXHAUSTED_CODE,
        FREE_QUOTA_EXHAUSTED_MESSAGE,
        429,
        details={
            "exhausted_buckets": exhausted_buckets,
            "strict_free_tier_guard": settings.ai_strict_free_tier_guard,
            "provider_preference": provider_preference,
            "resets_at": resets_at.astimezone(UTC).isoformat().replace("+00:00", "Z"),
            "quota_consumed": False,
        },
    )


def ensure_free_quota_available(store: UsageStore, provider_preference: str | None) -> None:
    """Pre-reservation check: raise 429 AI_FREE_QUOTA_EXHAUSTED when no configured bucket can
    handle the mandatory SYNTHESIS step under the strict guard. When no bucket is configured
    at all, the pipeline reports AI_NOT_CONFIGURED instead."""
    if not settings.ai_strict_free_tier_guard:
        return
    ctx = AiUsageContext(store=store, provider_preference=provider_preference, strict=True)
    statuses = ctx.statuses()
    if not any(
        statuses[b].configured for b in ROUTING_TABLE[ctx.provider_preference][TASK_SYNTHESIS]
    ):
        return
    if ctx._route_with(TASK_SYNTHESIS, statuses):
        return
    raise ctx.quota_exhausted_error(TASK_SYNTHESIS)


# ---------------------------------------------------------------------------
# Summaries, recent runs and retention
# ---------------------------------------------------------------------------


def summarize_entries(entries: Iterable[Any]) -> UsageSummary:
    """Group usage rows by (provider, model_name, task_role) in first-call order."""
    ordered = sorted(
        entries,
        key=lambda e: (
            _as_utc(getattr(e, "created_at", None)),
            getattr(e, "id", 0) or 0,
        ),
    )
    groups: dict[tuple[str, str, str], UsageBreakdownEntry] = {}
    for e in ordered:
        key = (e.provider, e.model_name, e.task_role)
        g = groups.get(key)
        if g is None:
            g = UsageBreakdownEntry(provider=e.provider, model_name=e.model_name,
                                    task_role=e.task_role)
            groups[key] = g
        g.request_count += 1
        g.input_tokens += int(e.input_tokens or 0)
        g.output_tokens += int(e.output_tokens or 0)
        g.total_tokens += int(e.total_tokens or 0)
        g.search_calls += int(e.search_calls or 0)
    breakdown = list(groups.values())
    return UsageSummary(
        total_tokens=sum(g.total_tokens for g in breakdown),
        input_tokens=sum(g.input_tokens for g in breakdown),
        output_tokens=sum(g.output_tokens for g in breakdown),
        search_calls=sum(g.search_calls for g in breakdown),
        models_used=sorted({g.model_name for g in breakdown}),
        breakdown=breakdown,
    )


def _as_utc(value: datetime | None) -> datetime:
    if value is None:
        return datetime.min.replace(tzinfo=UTC)
    return value if value.tzinfo else value.replace(tzinfo=UTC)


def summarize_usage(db: Session, recommendation_ids: Iterable[int]) -> dict[int, UsageSummary]:
    ids = sorted({int(i) for i in recommendation_ids})
    result: dict[int, UsageSummary] = {i: UsageSummary() for i in ids}
    if not ids:
        return result
    rows = list(
        db.execute(
            select(AiUsageLog)
            .where(AiUsageLog.recommendation_id.in_(ids))
            .order_by(AiUsageLog.created_at, AiUsageLog.id)
        )
        .scalars()
        .all()
    )
    by_rec: dict[int, list[AiUsageLog]] = {}
    for row in rows:
        if row.recommendation_id is not None:
            by_rec.setdefault(row.recommendation_id, []).append(row)
    for rec_id, rec_rows in by_rec.items():
        result[rec_id] = summarize_entries(rec_rows)
    return result


def cleanup_expired_ai_usage_logs(db: Session, retention_days: int | None = None) -> int:
    days = settings.ai_usage_log_retention_days if retention_days is None else retention_days
    cutoff = datetime.now(UTC) - timedelta(days=max(1, days))
    result = db.execute(delete(AiUsageLog).where(AiUsageLog.created_at < cutoff))
    db.commit()
    return int(result.rowcount or 0)
