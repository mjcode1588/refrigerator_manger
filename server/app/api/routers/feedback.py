from fastapi import APIRouter, Depends, Query, Response, status
from sqlalchemy import select
from sqlalchemy.orm import Session

from app.api.deps import InboxPrincipal, get_current_user, get_db, get_inbox_principal
from app.core.errors import AppError
from app.core.rate_limit import limit_diagnostic_report, limit_inbox
from app.db.models import FeatureRequest, User
from app.schemas.feedback import (
    FeatureRequestCreate,
    FeatureRequestResponse,
    FeatureRequestUpdate,
    FeedbackStatus,
)
from app.services.diagnostics import sanitize_diagnostic_text

router = APIRouter(prefix="/feedback", tags=["feedback"])


def _to_response(row: FeatureRequest, nickname: str) -> FeatureRequestResponse:
    return FeatureRequestResponse(
        id=row.id,
        user_id=row.user_id,
        user_nickname=nickname,
        category=row.category,
        title=row.title,
        content=row.content,
        status=row.status,
        app_version=row.app_version,
        created_at=row.created_at,
        updated_at=row.updated_at,
    )


@router.post(
    "",
    response_model=FeatureRequestResponse,
    status_code=status.HTTP_201_CREATED,
    dependencies=[Depends(limit_diagnostic_report)],
)
def create_feature_request(
    payload: FeatureRequestCreate,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> FeatureRequestResponse:
    title = sanitize_diagnostic_text(payload.title, max_chars=120)
    content = sanitize_diagnostic_text(payload.content, max_chars=4000)
    if not title or not content:
        raise AppError("INVALID_FEEDBACK", "제목과 내용을 모두 입력해 주세요.", 400)

    item = FeatureRequest(
        user_id=user.id,
        category=payload.category,
        title=title,
        content=content,
        status="OPEN",
        app_version=payload.app_version.strip()[:64] if payload.app_version else None,
    )
    db.add(item)
    db.commit()
    db.refresh(item)
    return _to_response(item, user.nickname)


@router.get(
    "",
    response_model=list[FeatureRequestResponse],
    dependencies=[Depends(limit_inbox)],
)
def list_feature_requests(
    status_filter: FeedbackStatus | None = Query(default=None, alias="status"),
    limit: int = Query(default=50, ge=1, le=100),
    principal: InboxPrincipal = Depends(get_inbox_principal),
    db: Session = Depends(get_db),
) -> list[FeatureRequestResponse]:
    stmt = (
        select(FeatureRequest, User.nickname)
        .join(User, User.id == FeatureRequest.user_id)
        .order_by(FeatureRequest.created_at.desc(), FeatureRequest.id.desc())
        .limit(limit)
    )
    if not principal.is_operator:
        if principal.user is None:
            raise AppError("UNAUTHORIZED", "인증 토큰이 필요합니다.", 401)
        stmt = stmt.where(FeatureRequest.user_id == principal.user.id)
    if status_filter is not None:
        stmt = stmt.where(FeatureRequest.status == status_filter)

    rows = db.execute(stmt).all()
    return [_to_response(row, nickname) for row, nickname in rows]


@router.patch(
    "/{feedback_id}",
    response_model=FeatureRequestResponse,
    dependencies=[Depends(limit_inbox)],
)
def update_feature_request_status(
    feedback_id: int,
    payload: FeatureRequestUpdate,
    principal: InboxPrincipal = Depends(get_inbox_principal),
    db: Session = Depends(get_db),
) -> FeatureRequestResponse:
    row_tuple = db.execute(
        select(FeatureRequest, User.nickname)
        .join(User, User.id == FeatureRequest.user_id)
        .where(FeatureRequest.id == feedback_id)
    ).first()
    if row_tuple is None:
        raise AppError("FEEDBACK_NOT_FOUND", "해당 기능 요청을 찾을 수 없습니다.", 404)

    item, nickname = row_tuple
    if not principal.is_operator and (
        principal.user is None or item.user_id != principal.user.id
    ):
        raise AppError("FORBIDDEN", "본인이 작성한 메모의 상태만 변경할 수 있습니다.", 403)
    item.status = payload.status
    db.commit()
    db.refresh(item)
    return _to_response(item, nickname)


@router.delete("/{feedback_id}", status_code=status.HTTP_204_NO_CONTENT)
def delete_feature_request(
    feedback_id: int,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> Response:
    item = db.get(FeatureRequest, feedback_id)
    if item is None:
        raise AppError("FEEDBACK_NOT_FOUND", "해당 기능 요청을 찾을 수 없습니다.", 404)
    if item.user_id != user.id:
        raise AppError("FORBIDDEN", "본인이 작성한 메모만 삭제할 수 있습니다.", 403)
    db.delete(item)
    db.commit()
    return Response(status_code=status.HTTP_204_NO_CONTENT)
