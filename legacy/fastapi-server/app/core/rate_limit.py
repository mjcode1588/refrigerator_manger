import threading
import time
from collections import defaultdict, deque

from fastapi import Request

from app.core.config import settings
from app.core.errors import AppError


class RateLimiter:
    """IP+버킷 기준 슬라이딩 윈도우(60초) 제한기. 단일 프로세스 메모리 기반."""

    def __init__(self, window_seconds: int = 60, max_keys: int = 1024) -> None:
        self.window = window_seconds
        self.max_keys = max_keys
        self._hits: dict[str, deque[float]] = defaultdict(deque)
        self._lock = threading.Lock()

    def _prune_expired_locked(self, now: float) -> None:
        expired_keys = [
            k for k, q in self._hits.items() if not q or now - q[-1] > self.window
        ]
        for k in expired_keys:
            del self._hits[k]

    def hit(self, key: str, limit: int) -> bool:
        now = time.monotonic()
        with self._lock:
            if len(self._hits) >= self.max_keys and key not in self._hits:
                self._prune_expired_locked(now)
                if len(self._hits) >= self.max_keys:
                    # 만료 정리 후에도 상한 초과 시 가장 오래된 키부터 제거해 메모리 상한 보장
                    overflow = len(self._hits) - self.max_keys + 1
                    oldest_keys = sorted(
                        self._hits.keys(),
                        key=lambda k: self._hits[k][-1] if self._hits[k] else 0.0,
                    )[:overflow]
                    for k in oldest_keys:
                        del self._hits[k]
            q = self._hits[key]
            while q and now - q[0] > self.window:
                q.popleft()
            if len(q) >= limit:
                return False
            q.append(now)
            return True


def _client_ip(request: Request) -> str:
    return request.client.host if request.client else "unknown"


def _check(request: Request, bucket: str, limit: int) -> None:
    if not settings.rate_limit_enabled:
        return
    limiter: RateLimiter = request.app.state.rate_limiter
    if not limiter.hit(f"{bucket}:{_client_ip(request)}", limit):
        raise AppError(
            "RATE_LIMITED",
            "요청이 너무 많습니다. 잠시 후 다시 시도해 주세요.",
            429,
        )


def limit_auth(request: Request) -> None:
    _check(request, "auth", settings.rate_limit_auth_per_minute)


def limit_join(request: Request) -> None:
    _check(request, "join", settings.rate_limit_join_per_minute)


def limit_ai_menu(request: Request) -> None:
    _check(request, "ai_menu", settings.rate_limit_ai_menu_per_minute)


def limit_media_upload(request: Request) -> None:
    _check(request, "media_upload", settings.rate_limit_media_upload_per_minute)


def limit_diagnostic_report(request: Request) -> None:
    _check(request, "diagnostic_report", settings.rate_limit_diagnostic_report_per_minute)


def limit_inbox(request: Request) -> None:
    _check(request, "inbox", settings.rate_limit_inbox_per_minute)


def limit_release_download(request: Request) -> None:
    _check(request, "release_download", settings.rate_limit_release_download_per_minute)
