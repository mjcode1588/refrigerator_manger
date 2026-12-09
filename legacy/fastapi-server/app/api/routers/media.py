from fastapi import APIRouter, Depends, Request, status
from fastapi.responses import FileResponse
from sqlalchemy.orm import Session

from app.api.deps import get_current_user, get_household_membership
from app.core.errors import AppError
from app.core.rate_limit import limit_media_upload
from app.db.models import User
from app.db.session import get_db
from app.services.media import (
    extract_household_id_from_media_key,
    resolve_media_path,
    save_media_bytes,
)

router = APIRouter(prefix="/media", tags=["media"])


@router.put(
    "/upload/{image_key:path}",
    status_code=status.HTTP_200_OK,
    dependencies=[Depends(limit_media_upload)],
)
async def upload_media_object(
    image_key: str,
    request: Request,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> dict[str, str]:
    household_id = extract_household_id_from_media_key(image_key)
    get_household_membership(household_id=household_id, user=user, db=db)
    payload = await request.body()
    save_media_bytes(image_key, payload)
    return {"image_key": image_key, "status": "uploaded"}


@router.get("/{image_key:path}")
def get_media_object(
    image_key: str,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> FileResponse:
    household_id = extract_household_id_from_media_key(image_key)
    get_household_membership(household_id=household_id, user=user, db=db)
    target = resolve_media_path(image_key)
    if not target.is_file():
        raise AppError("MEDIA_NOT_FOUND", "이미지 파일을 찾을 수 없습니다.", 404)
    return FileResponse(
        path=target,
        media_type="image/webp",
        headers={"Cache-Control": "private, max-age=3600"},
    )
