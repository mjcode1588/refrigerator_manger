import json
import logging
import re
from pathlib import Path
from typing import Any

from fastapi import APIRouter, Depends
from fastapi.responses import FileResponse

from app.api.deps import get_current_user
from app.core.config import settings
from app.core.errors import AppError
from app.core.rate_limit import limit_release_download
from app.db.models import User

logger = logging.getLogger(__name__)

router = APIRouter(prefix="/releases", tags=["releases"])

_SAFE_APK_FILENAME_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._-]{0,127}\.apk$")
_SHA256_RE = re.compile(r"^[0-9a-fA-F]{64}$")


def _load_latest_android_release_meta() -> tuple[dict[str, Any], Path] | None:
    """releases/latest.json에서 검증된 최신 Android APK 메타데이터와 파일 경로를 읽는다."""
    base_dir = Path(settings.releases_dir).resolve()
    latest_file = base_dir / "latest.json"
    if not latest_file.is_file():
        return None
    try:
        data = json.loads(latest_file.read_text(encoding="utf-8"))
        version_code = int(data["versionCode"])
        version_name = str(data.get("versionName") or "").strip() or None
        file_name = str(data.get("latestFileName") or data.get("fileName") or "").strip()
        if not _SAFE_APK_FILENAME_RE.fullmatch(file_name):
            logger.warning("Unsafe APK filename rejected in %s: %r", latest_file, file_name)
            return None

        apk_path = (base_dir / file_name).resolve()
        if not apk_path.is_relative_to(base_dir):
            logger.warning("Path traversal rejected for APK path: %s", apk_path)
            return None

        raw_sha = str(data.get("sha256") or "").strip()
        sha256 = raw_sha.lower() if _SHA256_RE.fullmatch(raw_sha) else None

        size_bytes: int | None = None
        raw_size = data.get("sizeBytes")
        if raw_size is not None:
            parsed_size = int(raw_size)
            if parsed_size > 0:
                size_bytes = parsed_size
        if size_bytes is None and apk_path.is_file():
            size_bytes = apk_path.stat().st_size

        meta: dict[str, Any] = {
            "latest_android_version_code": version_code,
            "latest_android_version_name": version_name,
            "sha256": sha256,
            "size_bytes": size_bytes,
        }
        return meta, apk_path
    except Exception:
        logger.warning("Failed to parse %s", latest_file, exc_info=True)
        return None


@router.get(
    "/android/latest",
    dependencies=[Depends(limit_release_download)],
)
def get_latest_android_release(
    _user: User = Depends(get_current_user),
) -> dict[str, int | str | None]:
    loaded = _load_latest_android_release_meta()
    if loaded is None:
        return {
            "min_android_version_code": settings.min_android_version_code,
            "latest_android_version_code": None,
            "latest_android_version_name": None,
            "sha256": None,
            "size_bytes": None,
            "download_url": None,
        }

    meta, apk_path = loaded
    if not apk_path.is_file():
        return {
            "min_android_version_code": settings.min_android_version_code,
            "latest_android_version_code": None,
            "latest_android_version_name": None,
            "sha256": None,
            "size_bytes": None,
            "download_url": None,
        }

    return {
        "min_android_version_code": settings.min_android_version_code,
        "latest_android_version_code": meta["latest_android_version_code"],
        "latest_android_version_name": meta["latest_android_version_name"],
        "sha256": meta["sha256"],
        "size_bytes": meta["size_bytes"],
        "download_url": f"{settings.api_v1_prefix}/releases/android/latest.apk",
    }


@router.get(
    "/android/latest.apk",
    dependencies=[Depends(limit_release_download)],
)
def download_latest_android_apk(
    _user: User = Depends(get_current_user),
) -> FileResponse:
    loaded = _load_latest_android_release_meta()
    if loaded is None:
        raise AppError("RELEASE_NOT_FOUND", "최신 APK 파일을 찾을 수 없습니다.", 404)
    _meta, apk_path = loaded
    if not apk_path.is_file():
        raise AppError("RELEASE_NOT_FOUND", "최신 APK 파일을 찾을 수 없습니다.", 404)
    return FileResponse(
        path=apk_path,
        media_type="application/vnd.android.package-archive",
        filename=apk_path.name,
        headers={
            "Cache-Control": "private, no-store",
            "X-Content-Type-Options": "nosniff",
        },
    )
