from dataclasses import dataclass

import jwt
from fastapi import Depends, Header
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from sqlalchemy import select
from sqlalchemy.orm import Session

from app.core.config import settings
from app.core.errors import AppError
from app.core.security import constant_time_equals, decode_access_token
from app.db.models import HouseholdMember, User
from app.db.session import get_db

bearer_scheme = HTTPBearer(auto_error=False)
_MIN_INBOX_KEY_LENGTH = 24


@dataclass(frozen=True)
class InboxPrincipal:
    is_inbox_key: bool
    user: User | None = None

    @property
    def is_operator(self) -> bool:
        if self.is_inbox_key:
            return True
        if self.user is not None and self.user.username:
            return self.user.username.strip().lower() in settings.inbox_admin_usernames_set
        return False


def get_current_user(
    credentials: HTTPAuthorizationCredentials | None = Depends(bearer_scheme),
    db: Session = Depends(get_db),
) -> User:
    if credentials is None or not credentials.credentials:
        raise AppError("UNAUTHORIZED", "인증 토큰이 필요합니다.", 401)
    try:
        user_id = decode_access_token(credentials.credentials)
    except jwt.ExpiredSignatureError as exc:
        raise AppError("TOKEN_EXPIRED", "액세스 토큰이 만료되었습니다.", 401) from exc
    except jwt.InvalidTokenError as exc:
        raise AppError("INVALID_TOKEN", "유효하지 않은 액세스 토큰입니다.", 401) from exc

    user = db.get(User, user_id)
    if user is None:
        raise AppError("USER_NOT_FOUND", "사용자를 찾을 수 없습니다.", 401)
    return user


def get_inbox_principal(
    x_inbox_key: str | None = Header(default=None, alias="X-Inbox-Key"),
    credentials: HTTPAuthorizationCredentials | None = Depends(bearer_scheme),
    db: Session = Depends(get_db),
) -> InboxPrincipal:
    """
    인박스(진단 리포트·기능 제안 조회/상태 변경) 권한 분리 인증.
    1) X-Inbox-Key 헤더가 서버 INBOX_READ_KEY(24자 이상)와 상수시간 일치하면 운영자(전체) 권한
    2) 그렇지 않으면 JWT 인증을 수행하되, INBOX_ADMIN_USERNAMES에 포함된 계정만 운영자(전체) 권한,
       일반 사용자는 본인(user_id) 소유 항목만 접근 가능
    """
    expected = settings.inbox_read_key.strip()
    if x_inbox_key is not None:
        if len(expected) >= _MIN_INBOX_KEY_LENGTH and constant_time_equals(
            x_inbox_key.strip(), expected
        ):
            return InboxPrincipal(is_inbox_key=True, user=None)
        raise AppError("INVALID_INBOX_KEY", "유효하지 않은 인박스 접근 키입니다.", 401)
    user = get_current_user(credentials=credentials, db=db)
    return InboxPrincipal(is_inbox_key=False, user=user)


def get_household_membership(
    household_id: int,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> HouseholdMember:
    stmt = select(HouseholdMember).where(
        HouseholdMember.household_id == household_id,
        HouseholdMember.user_id == user.id,
    )
    member = db.execute(stmt).scalar_one_or_none()
    if member is None:
        raise AppError("FORBIDDEN", "해당 가구에 접근 권한이 없습니다.", 403)
    return member


def require_household_owner(
    member: HouseholdMember = Depends(get_household_membership),
) -> HouseholdMember:
    if member.role != "OWNER":
        raise AppError("FORBIDDEN", "가구 방장(OWNER) 권한이 필요합니다.", 403)
    return member
