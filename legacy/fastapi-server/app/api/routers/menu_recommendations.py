import json
import logging
import threading
from datetime import UTC, datetime, timedelta

from fastapi import APIRouter, BackgroundTasks, Depends, Query, status
from sqlalchemy import desc, select
from sqlalchemy.orm import Session, sessionmaker

from app.api.deps import get_household_membership
from app.core.config import settings
from app.core.errors import AppError
from app.core.rate_limit import limit_ai_menu
from app.db.models import Household, HouseholdMember, Item, MenuRecommendation, ShoppingItem, User
from app.db.session import get_db
from app.schemas.item import KST
from app.schemas.menu_recommendation import (
    AddMissingToShoppingRequest,
    AddMissingToShoppingResponse,
    AiMenuStatusResponse,
    AiUsageResponse,
    AiUsageRun,
    MenuRecommendationAgentOutput,
    MenuRecommendationRequest,
    MenuRecommendationResponse,
    UsageSummary,
)
from app.services.activity import record_activity
from app.services.ai_quota import (
    AiUsageContext,
    active_providers,
    db_usage_store,
    effective_openai_fallback_models,
    ensure_free_quota_available,
    get_quota_statuses,
    resolve_provider_preference,
    summarize_usage,
)
from app.services.categories import ensure_default_categories, validate_category_code
from app.services.menu_agent import (
    generate_menu_recommendation,
    privacy_safe_region,
    result_region_label,
)

logger = logging.getLogger(__name__)

router = APIRouter(
    prefix="/households/{household_id}/menu-recommendations",
    tags=["menu-recommendations"],
)

_COUNTED_STATUSES = ("RUNNING", "SUCCEEDED")
_STALE_RUNNING_JOB_MINUTES = 5

_RESERVE_LOCKS_GUARD = threading.Lock()
_HOUSEHOLD_RESERVE_LOCKS: dict[int, threading.Lock] = {}


def _get_household_reserve_lock(household_id: int) -> threading.Lock:
    with _RESERVE_LOCKS_GUARD:
        lock = _HOUSEHOLD_RESERVE_LOCKS.get(household_id)
        if lock is None:
            lock = threading.Lock()
            _HOUSEHOLD_RESERVE_LOCKS[household_id] = lock
        return lock


def _reap_stale_running_jobs(db: Session, household_id: int) -> None:
    """Mark stuck RUNNING jobs older than _STALE_RUNNING_JOB_MINUTES as FAILED."""
    cutoff = datetime.now(UTC) - timedelta(minutes=_STALE_RUNNING_JOB_MINUTES)
    stale_rows = list(
        db.execute(
            select(MenuRecommendation).where(
                MenuRecommendation.household_id == household_id,
                MenuRecommendation.status == "RUNNING",
                MenuRecommendation.created_at < cutoff,
            )
        )
        .scalars()
        .all()
    )
    if not stale_rows:
        return
    for row in stale_rows:
        row.status = "FAILED"
        row.progress_stage = "시간 초과"
        row.error_code = "AI_JOB_STALE"
        row.error_message = (
            "이전 추천 작업이 비정상 종료되어 자동 정리되었습니다. 다시 시도해 주세요."
        )
    db.commit()


def _kst_today_bounds_utc() -> tuple[datetime, datetime]:
    """Return (start_utc, end_utc) for the current KST calendar day."""
    now_kst = datetime.now(KST)
    start_kst = now_kst.replace(hour=0, minute=0, second=0, microsecond=0)
    end_kst = start_kst + timedelta(days=1)
    return start_kst.astimezone(UTC), end_kst.astimezone(UTC)


def _get_daily_usage(
    db: Session,
    household_id: int,
) -> tuple[int, int, int, datetime, int | None]:
    """Return (daily_limit, used_today, remaining_today, resets_at_utc, today_recommendation_id)."""
    _reap_stale_running_jobs(db, household_id)
    day_start_utc, day_end_utc = _kst_today_bounds_utc()
    today_rows = list(
        db.execute(
            select(MenuRecommendation.id)
            .where(
                MenuRecommendation.household_id == household_id,
                MenuRecommendation.created_at >= day_start_utc,
                MenuRecommendation.created_at < day_end_utc,
                MenuRecommendation.status.in_(_COUNTED_STATUSES),
            )
            .order_by(desc(MenuRecommendation.created_at), desc(MenuRecommendation.id))
        )
        .scalars()
        .all()
    )
    daily_limit = max(0, settings.ai_menu_daily_limit_per_household)
    used_today = len(today_rows)
    remaining_today = max(0, daily_limit - used_today) if daily_limit > 0 else 999
    today_rec_id = today_rows[0] if today_rows else None
    return daily_limit, used_today, remaining_today, day_end_utc, today_rec_id


def _load_nicknames(db: Session, user_ids: set[int]) -> dict[int, str]:
    if not user_ids:
        return {}
    rows = db.execute(select(User.id, User.nickname).where(User.id.in_(user_ids))).all()
    return {uid: nickname for uid, nickname in rows}


def _to_response(
    row: MenuRecommendation,
    requested_by_nickname: str | None = None,
    usage_summary: UsageSummary | None = None,
) -> MenuRecommendationResponse:
    try:
        parsed = MenuRecommendationAgentOutput.model_validate_json(row.result_json)
    except Exception:
        parsed = MenuRecommendationAgentOutput(resolved_region="대한민국", menus=[])
    return MenuRecommendationResponse(
        id=row.id,
        household_id=row.household_id,
        requested_by_nickname=requested_by_nickname,
        model_name=row.model_name,
        status=row.status or "SUCCEEDED",
        progress_stage=row.progress_stage,
        error_code=row.error_code,
        error_message=row.error_message,
        # Phase 257: 좌표를 싣지 않는다(전에 저장된 결과에는 좌표가 붙어 있을 수 있다)
        resolved_region=privacy_safe_region(parsed.resolved_region),
        fridge_only=parsed.fridge_only,
        selected_item_ids=parsed.selected_item_ids,
        selected_item_names=parsed.selected_item_names,
        fallback_notice=parsed.fallback_notice,
        menus=parsed.menus,
        usage_summary=usage_summary or UsageSummary(),
        created_at=row.created_at,
    )


def _usage_summary_for(db: Session, recommendation_id: int) -> UsageSummary:
    return summarize_usage(db, [recommendation_id]).get(recommendation_id, UsageSummary())


def _stored_provider_preference(row: MenuRecommendation) -> str:
    try:
        ctx = json.loads(row.request_context_json or "{}")
    except ValueError:
        ctx = {}
    value = ctx.get("provider_preference") if isinstance(ctx, dict) else None
    # Phase 24 이전 레코드는 기본 전략 auto로 표시
    return value if isinstance(value, str) and value else "auto"


def _is_live_mode() -> bool:
    return settings.ai_menu_mode.strip().lower() != "stub"


def _validate_phase23_inputs(
    db: Session,
    household_id: int,
    payload: MenuRecommendationRequest,
) -> list[str]:
    """Validate selected_item_ids / fridge_only BEFORE reserving the daily quota.

    Returns selected item names in request order. Any foreign-household, non-ACTIVE or
    non-existent id yields the same 400 INVALID_SELECTED_ITEMS (no IDOR oracle).
    """
    selected_ids = list(payload.selected_item_ids)
    selected_names: list[str] = []
    if selected_ids:
        rows = db.execute(
            select(Item.id, Item.name).where(
                Item.id.in_(selected_ids),
                Item.household_id == household_id,
                Item.status == "ACTIVE",
            )
        ).all()
        names_by_id = {item_id: name for item_id, name in rows}
        if len(names_by_id) != len(selected_ids):
            raise AppError(
                "INVALID_SELECTED_ITEMS",
                "선택한 식재료 중 현재 냉장고에서 사용할 수 없는 항목이 있습니다. "
                "식재료 목록을 새로고침한 뒤 다시 선택해 주세요.",
                status.HTTP_400_BAD_REQUEST,
            )
        selected_names = [names_by_id[i] for i in selected_ids]

    if payload.fridge_only and not selected_ids:
        has_active = db.execute(
            select(Item.id)
            .where(Item.household_id == household_id, Item.status == "ACTIVE")
            .limit(1)
        ).first()
        if has_active is None:
            raise AppError(
                "EMPTY_FRIDGE_INVENTORY",
                "냉장고에 보유 중인 식재료가 없어 냉장고 재료 전용 추천을 할 수 없습니다. "
                "식재료를 먼저 등록하거나 장보기 포함 추천을 이용해 주세요.",
                status.HTTP_400_BAD_REQUEST,
            )
    return selected_names


def _get_recommendation_or_404(
    db: Session,
    household_id: int,
    recommendation_id: int,
) -> MenuRecommendation:
    rec = db.get(MenuRecommendation, recommendation_id)
    if rec is None or rec.household_id != household_id:
        raise AppError(
            "MENU_RECOMMENDATION_NOT_FOUND",
            "메뉴 추천 기록을 찾을 수 없습니다.",
            status.HTTP_404_NOT_FOUND,
        )
    return rec


def _run_menu_recommendation_job(
    *,
    recommendation_id: int,
    household_id: int,
    user_id: int,
    payload: MenuRecommendationRequest,
    session_factory: sessionmaker[Session],
) -> None:
    db = session_factory()
    try:
        record = db.get(MenuRecommendation, recommendation_id)
        household = db.get(Household, household_id)
        if record is None or household is None:
            return

        active_items = list(
            db.execute(
                select(Item).where(
                    Item.household_id == household_id,
                    Item.status == "ACTIVE",
                )
            )
            .scalars()
            .all()
        )

        def update_stage(stage_text: str) -> None:
            record.progress_stage = stage_text[:100]
            db.commit()

        usage_context = AiUsageContext(
            store=db_usage_store(db),
            household_id=household_id,
            recommendation_id=recommendation_id,
            provider_preference=payload.provider_preference,
        )
        output, model_name = generate_menu_recommendation(
            household=household,
            active_items=active_items,
            request=payload,
            progress_callback=update_stage,
            usage_context=usage_context,
        )
        record.result_json = output.model_dump_json()
        record.model_name = model_name
        record.status = "SUCCEEDED"
        record.progress_stage = "완료"
        record.error_code = None
        record.error_message = None

        record_activity(
            db,
            household_id=household_id,
            actor_user_id=user_id,
            entity_type="MENU_RECOMMENDATION",
            entity_id=record.id,
            action_type="CREATED",
            detail={
                "model_name": model_name,
                "menu_titles": [m.title for m in output.menus],
                # Phase 257: 활동 기록에도 좌표 없는 지역 이름만
                "resolved_region": privacy_safe_region(output.resolved_region),
                "fridge_only": output.fridge_only,
                "selected_item_count": len(output.selected_item_ids),
                "provider_preference": payload.provider_preference,
            },
        )
        db.commit()
    except AppError as err:
        db.rollback()
        record = db.get(MenuRecommendation, recommendation_id)
        if record is not None:
            record.status = "FAILED"
            record.progress_stage = "실패"
            record.error_code = err.code[:64]
            hint = err.details.get("hint") if isinstance(err.details, dict) else None
            msg = err.message
            if hint:
                msg = f"{msg} ({hint})"
            record.error_message = msg[:500]
            db.commit()
    except Exception as exc:
        logger.exception("Background AI menu job failed (id=%s)", recommendation_id)
        db.rollback()
        record = db.get(MenuRecommendation, recommendation_id)
        if record is not None:
            record.status = "FAILED"
            record.progress_stage = "실패"
            record.error_code = "AI_RECOMMENDATION_FAILED"
            record.error_message = (
                f"오늘의 메뉴 추천 중 오류가 발생했습니다 ({type(exc).__name__})."
            )[:500]
            db.commit()
    finally:
        db.close()


@router.get("/status", response_model=AiMenuStatusResponse)
def get_ai_menu_status(
    household_id: int,
    membership: HouseholdMember = Depends(get_household_membership),
    db: Session = Depends(get_db),
) -> AiMenuStatusResponse:
    daily_limit, used_today, remaining_today, resets_at, today_rec_id = _get_daily_usage(
        db, membership.household_id
    )
    quotas = get_quota_statuses(db_usage_store(db))
    return AiMenuStatusResponse(
        ai_menu_mode=settings.ai_menu_mode,
        pipeline_mode=settings.ai_menu_pipeline,
        # Phase 24: openai_model은 openai_bulk 버킷 모델, 폴백은 strict 가드 적용 후 목록
        openai_model=settings.openai_bulk_model,
        fallback_models=effective_openai_fallback_models(),
        api_key_configured=bool(settings.openai_api_key.strip()),
        daiso_mcp_enabled=settings.daiso_mcp_enabled,
        daily_limit=daily_limit,
        used_today=used_today,
        remaining_today=remaining_today,
        resets_at=resets_at,
        today_recommendation_id=today_rec_id,
        routing_strategy=resolve_provider_preference(None),
        strict_free_tier_guard=settings.ai_strict_free_tier_guard,
        active_providers=active_providers(quotas),
        quotas=quotas,
    )


@router.get("/usage", response_model=AiUsageResponse)
def get_ai_usage(
    household_id: int,
    limit: int = Query(default=10, ge=1, le=50),
    membership: HouseholdMember = Depends(get_household_membership),
    db: Session = Depends(get_db),
) -> AiUsageResponse:
    """Phase 24: 무료 AI 버킷 잔여량(서버 전체) + 현재 가구 최근 실행 사용 내역.

    `/{recommendation_id}`보다 먼저 선언되어 `usage`가 ID 경로로 해석되지 않는다.
    """
    quotas = get_quota_statuses(db_usage_store(db))
    rows = list(
        db.execute(
            select(MenuRecommendation)
            .where(MenuRecommendation.household_id == membership.household_id)
            .order_by(desc(MenuRecommendation.created_at), desc(MenuRecommendation.id))
            .limit(limit)
        )
        .scalars()
        .all()
    )
    summaries = summarize_usage(db, [row.id for row in rows])
    nicknames = _load_nicknames(db, {row.requested_by for row in rows})
    return AiUsageResponse(
        routing_strategy=resolve_provider_preference(None),
        strict_free_tier_guard=settings.ai_strict_free_tier_guard,
        quota_reset_timezone=settings.openai_quota_reset_timezone,
        resets_at=min(q.resets_at for q in quotas),
        quotas=quotas,
        recent_runs=[
            AiUsageRun(
                recommendation_id=row.id,
                status=row.status or "SUCCEEDED",
                provider_preference=_stored_provider_preference(row),
                requested_by_nickname=nicknames.get(row.requested_by),
                created_at=row.created_at,
                usage_summary=summaries.get(row.id, UsageSummary()),
            )
            for row in rows
        ],
    )


@router.post(
    "",
    response_model=MenuRecommendationResponse,
    status_code=status.HTTP_201_CREATED,
    dependencies=[Depends(limit_ai_menu)],
)
def create_menu_recommendation(
    household_id: int,
    payload: MenuRecommendationRequest,
    background_tasks: BackgroundTasks,
    async_mode: bool = Query(default=False),
    membership: HouseholdMember = Depends(get_household_membership),
    db: Session = Depends(get_db),
) -> MenuRecommendationResponse:
    # Phase 23: 일일 한도(RUNNING) 선점 전에 선택 재료·빈 냉장고 검증 → 실패 시 한도 미차감
    selected_names = _validate_phase23_inputs(db, membership.household_id, payload)
    # Phase 24: 미지정 시 서버 기본 전략으로 확정해 request_context_json에 함께 저장
    payload = payload.model_copy(
        update={"provider_preference": resolve_provider_preference(payload.provider_preference)}
    )

    with _get_household_reserve_lock(membership.household_id):
        if db.get_bind().dialect.name != "sqlite":
            household = db.execute(
                select(Household)
                .where(Household.id == membership.household_id)
                .with_for_update()
            ).scalar_one_or_none()
        else:
            household = db.get(Household, membership.household_id)
        if household is None:
            raise AppError("NOT_FOUND", "가구를 찾을 수 없습니다.", status.HTTP_404_NOT_FOUND)

        daily_limit, used_today, remaining_today, resets_at, today_rec_id = _get_daily_usage(
            db, membership.household_id
        )
        if daily_limit > 0 and used_today >= daily_limit:
            raise AppError(
                "AI_DAILY_LIMIT_REACHED",
                (
                    f"오늘의 AI 메뉴 추천은 하루 {daily_limit}회만 이용할 수 있습니다. "
                    "내일 0시(KST)에 초기화되며, 오늘 받은 추천 결과를 가족과 함께 확인해 주세요."
                ),
                status.HTTP_429_TOO_MANY_REQUESTS,
                details={
                    "daily_limit": daily_limit,
                    "used_today": used_today,
                    "remaining_today": remaining_today,
                    "resets_at": resets_at.isoformat(),
                    "today_recommendation_id": today_rec_id,
                },
            )

        # Phase 24: 무료 한도 사전 판정 (RUNNING 선점 전, 레코드 미생성·일일 한도 미차감)
        if _is_live_mode():
            ensure_free_quota_available(db_usage_store(db), payload.provider_preference)

        requester = db.get(User, membership.user_id)
        requester_nickname = requester.nickname if requester is not None else None
        # Phase 257: 진행 중 자리 결과에도 좌표 없는 지역 이름만 저장한다
        resolved_region = result_region_label(household, payload)
        empty_output = MenuRecommendationAgentOutput(
            resolved_region=resolved_region,
            fridge_only=payload.fridge_only,
            selected_item_ids=list(payload.selected_item_ids),
            selected_item_names=selected_names,
            menus=[],
        )
        record = MenuRecommendation(
            household_id=membership.household_id,
            requested_by=membership.user_id,
            request_context_json=json.dumps(payload.model_dump(mode="json"), ensure_ascii=False),
            result_json=empty_output.model_dump_json(),
            # Phase 24: 실행 전 자리표시 모델은 대량 버킷 모델(완료 시 실제 SYNTHESIS 모델로 갱신)
            model_name=settings.openai_bulk_model,
            status="RUNNING",
            progress_stage="냉장고 재료 분석 중...",
        )
        db.add(record)
        db.commit()
        db.refresh(record)

    if async_mode:
        session_factory = sessionmaker(
            bind=db.get_bind(),
            autoflush=False,
            autocommit=False,
            expire_on_commit=False,
        )
        background_tasks.add_task(
            _run_menu_recommendation_job,
            recommendation_id=record.id,
            household_id=membership.household_id,
            user_id=membership.user_id,
            payload=payload,
            session_factory=session_factory,
        )
        return _to_response(record, requested_by_nickname=requester_nickname)

    record_id = record.id
    try:
        active_items = list(
            db.execute(
                select(Item).where(
                    Item.household_id == membership.household_id,
                    Item.status == "ACTIVE",
                )
            )
            .scalars()
            .all()
        )

        usage_context = AiUsageContext(
            store=db_usage_store(db),
            household_id=membership.household_id,
            recommendation_id=record_id,
            provider_preference=payload.provider_preference,
        )
        output, model_name = generate_menu_recommendation(
            household=household,
            active_items=active_items,
            request=payload,
            usage_context=usage_context,
        )

        record = db.get(MenuRecommendation, record_id)
        if record is None:  # pragma: no cover
            raise AppError(
                "MENU_RECOMMENDATION_NOT_FOUND",
                "메뉴 추천 기록을 찾을 수 없습니다.",
                404,
            )
        record.result_json = output.model_dump_json()
        record.model_name = model_name
        record.status = "SUCCEEDED"
        record.progress_stage = "완료"
        record.error_code = None
        record.error_message = None

        record_activity(
            db,
            household_id=membership.household_id,
            actor_user_id=membership.user_id,
            entity_type="MENU_RECOMMENDATION",
            entity_id=record.id,
            action_type="CREATED",
            detail={
                "model_name": model_name,
                "menu_titles": [m.title for m in output.menus],
                # Phase 257: 활동 기록에도 좌표 없는 지역 이름만
                "resolved_region": privacy_safe_region(output.resolved_region),
                "fridge_only": output.fridge_only,
                "selected_item_count": len(output.selected_item_ids),
                "provider_preference": payload.provider_preference,
            },
        )
        db.commit()
        db.refresh(record)
        return _to_response(
            record,
            requested_by_nickname=requester_nickname,
            usage_summary=_usage_summary_for(db, record.id),
        )
    except AppError as err:
        db.rollback()
        failed_record = db.get(MenuRecommendation, record_id)
        if failed_record is not None:
            failed_record.status = "FAILED"
            failed_record.progress_stage = "실패"
            failed_record.error_code = err.code[:64]
            hint = err.details.get("hint") if isinstance(err.details, dict) else None
            msg = f"{err.message} ({hint})" if hint else err.message
            failed_record.error_message = msg[:500]
            db.commit()
        raise
    except Exception as exc:
        db.rollback()
        failed_record = db.get(MenuRecommendation, record_id)
        if failed_record is not None:
            failed_record.status = "FAILED"
            failed_record.progress_stage = "실패"
            failed_record.error_code = "AI_RECOMMENDATION_FAILED"
            failed_record.error_message = (
                f"오늘의 메뉴 추천 중 오류가 발생했습니다 ({type(exc).__name__})."
            )[:500]
            db.commit()
        raise


@router.get("", response_model=list[MenuRecommendationResponse])
def list_menu_recommendations(
    household_id: int,
    limit: int = Query(default=20, ge=1, le=50),
    membership: HouseholdMember = Depends(get_household_membership),
    db: Session = Depends(get_db),
) -> list[MenuRecommendationResponse]:
    rows = list(
        db.execute(
            select(MenuRecommendation)
            .where(MenuRecommendation.household_id == membership.household_id)
            .order_by(desc(MenuRecommendation.created_at), desc(MenuRecommendation.id))
            .limit(limit)
        )
        .scalars()
        .all()
    )
    nicknames = _load_nicknames(db, {row.requested_by for row in rows})
    summaries = summarize_usage(db, [row.id for row in rows])
    return [
        _to_response(
            row,
            requested_by_nickname=nicknames.get(row.requested_by),
            usage_summary=summaries.get(row.id),
        )
        for row in rows
    ]


@router.get("/{recommendation_id}", response_model=MenuRecommendationResponse)
def get_menu_recommendation(
    household_id: int,
    recommendation_id: int,
    membership: HouseholdMember = Depends(get_household_membership),
    db: Session = Depends(get_db),
) -> MenuRecommendationResponse:
    row = _get_recommendation_or_404(db, membership.household_id, recommendation_id)
    requester = db.get(User, row.requested_by)
    return _to_response(
        row,
        requested_by_nickname=requester.nickname if requester is not None else None,
        usage_summary=_usage_summary_for(db, row.id),
    )


@router.post(
    "/{recommendation_id}/add-to-shopping",
    response_model=AddMissingToShoppingResponse,
    status_code=status.HTTP_201_CREATED,
)
def add_missing_ingredients_to_shopping(
    household_id: int,
    recommendation_id: int,
    payload: AddMissingToShoppingRequest,
    membership: HouseholdMember = Depends(get_household_membership),
    db: Session = Depends(get_db),
) -> AddMissingToShoppingResponse:
    rec = _get_recommendation_or_404(db, membership.household_id, recommendation_id)
    fallback_categories, _ = ensure_default_categories(db, membership.household_id)
    fallback_code = fallback_categories[0].code if fallback_categories else "ETC"

    created_ids: list[int] = []
    for entry in payload.items:
        try:
            category_code = validate_category_code(
                db, membership.household_id, entry.category.value
            )
        except AppError:
            category_code = fallback_code
        shopping_item = ShoppingItem(
            household_id=membership.household_id,
            name=entry.name,
            category=category_code,
            quantity=entry.quantity,
            unit=entry.unit,
            memo=entry.memo,
            is_purchased=False,
            purchased_by=None,
            purchased_at=None,
            created_by=membership.user_id,
            updated_by=membership.user_id,
        )
        db.add(shopping_item)
        db.flush()
        created_ids.append(shopping_item.id)

    record_activity(
        db,
        household_id=membership.household_id,
        actor_user_id=membership.user_id,
        entity_type="SHOPPING_ITEM",
        entity_id=rec.id,
        action_type="CREATED",
        detail={
            "source": "menu_recommendation",
            "recommendation_id": rec.id,
            "added_count": len(created_ids),
            "names": [e.name for e in payload.items],
        },
    )
    db.commit()
    return AddMissingToShoppingResponse(
        added_count=len(created_ids),
        shopping_item_ids=created_ids,
    )
