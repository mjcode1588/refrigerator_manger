#!/usr/bin/env python3
"""
앱에서 작성해 올린 '기능 제안 · 개발 메모'를 서버에서 조회해 로컬 .gitignore 폴더에 저장하거나
개발 완료 상태로 갱신하는 CLI.

사용 예시:
  python scripts/fetch_feedback.py                 # 미완료(OPEN·IN_PROGRESS) 항목 조회 -> diagnostics_local/feature_requests.md
  python scripts/fetch_feedback.py --all           # 전체 항목 조회
  python scripts/fetch_feedback.py --done 3        # ID 3 항목을 DONE 상태로 변경
  python scripts/fetch_feedback.py --in-progress 3 # ID 3 항목을 IN_PROGRESS 상태로 변경
"""

from __future__ import annotations

import argparse
import getpass
import json
import os
import sys
import urllib.error
import urllib.request
from pathlib import Path

# Phase 103: 실행 위치와 관계없이 저장소 기준으로 .env.local 을 찾는다.
REPO_ROOT = Path(__file__).resolve().parents[1]
LOCAL_ENV_PATH = REPO_ROOT / "diagnostics_local" / ".env.local"
# Phase 103: 서버는 status 값을 하나만 받으므로(OPEN·IN_PROGRESS·DONE) 미완료 상태를 하나씩 조회해 합친다.
UNFINISHED_STATUSES = ("OPEN", "IN_PROGRESS")


def _http_json(
    url: str,
    *,
    method: str = "GET",
    headers: dict[str, str] | None = None,
    body: dict | None = None,
    timeout: int = 15,
) -> dict | list:
    req_headers = {"Accept": "application/json", **(headers or {})}
    data = None
    if body is not None:
        data = json.dumps(body).encode("utf-8")
        req_headers["Content-Type"] = "application/json"

    req = urllib.request.Request(url, data=data, headers=req_headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            raw = resp.read().decode("utf-8")
            return json.loads(raw) if raw else {}
    except urllib.error.HTTPError as err:
        detail = err.read().decode("utf-8", errors="replace")
        raise RuntimeError(f"HTTP {err.code} ({url}): {detail}") from err
    except urllib.error.URLError as err:
        raise RuntimeError(f"네트워크 연결 실패 ({url}): {err.reason}") from err


def _load_local_env(env_path: Path) -> dict[str, str]:
    values: dict[str, str] = {}
    if not env_path.is_file():
        return values
    for raw_line in env_path.read_text(encoding="utf-8").splitlines():
        line = raw_line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        k, v = line.split("=", 1)
        k, v = k.strip(), v.strip().strip('"').strip("'")
        if k:
            values[k] = v
    return values


def _build_auth_headers(base_url: str, username: str | None) -> dict[str, str]:
    local_env = _load_local_env(LOCAL_ENV_PATH)
    inbox_key = (os.getenv("FRIDGE_INBOX_KEY") or local_env.get("FRIDGE_INBOX_KEY") or "").strip()
    if inbox_key:
        return {"X-Inbox-Key": inbox_key}

    env_token = (os.getenv("FRIDGE_ACCESS_TOKEN") or local_env.get("FRIDGE_ACCESS_TOKEN") or "").strip()
    if env_token:
        return {"Authorization": f"Bearer {env_token}"}

    resolved_user = (username or os.getenv("FRIDGE_USERNAME") or "").strip()
    if not resolved_user:
        resolved_user = input("가족 아이디(username): ").strip()
    resolved_pass = os.getenv("FRIDGE_PASSWORD") or ""
    if not resolved_pass:
        resolved_pass = getpass.getpass("비밀번호: ")

    if not resolved_user or not resolved_pass:
        raise RuntimeError("FRIDGE_INBOX_KEY 또는 로그인 아이디·비밀번호가 필요합니다.")

    resp = _http_json(
        f"{base_url.rstrip('/')}/auth/login",
        method="POST",
        body={"username": resolved_user, "password": resolved_pass},
    )
    if not isinstance(resp, dict) or not resp.get("access_token"):
        raise RuntimeError("로그인 응답에서 access_token을 찾지 못했습니다.")
    return {"Authorization": f"Bearer {resp['access_token']}"}


def _fetch_unfinished(base: str, headers: dict[str, str], limit: int) -> list[dict]:
    """OPEN·IN_PROGRESS 항목을 각각 조회해 최신순(created_at, id 내림차순)으로 합치고 limit 개로 자른다."""
    merged: dict[object, dict] = {}
    for status in UNFINISHED_STATUSES:
        items = _http_json(f"{base}/feedback?status={status}&limit={limit}", headers=headers)
        if not isinstance(items, list):
            raise RuntimeError("예상치 못한 응답 형식입니다.")
        for item in items:
            if isinstance(item, dict):
                merged.setdefault(item.get("id"), item)
    ordered = sorted(
        merged.values(),
        key=lambda x: (str(x.get("created_at") or ""), x.get("id") if isinstance(x.get("id"), int) else -1),
        reverse=True,
    )
    return ordered[:limit]


def _render_markdown(items: list[dict]) -> str:
    lines = ["# 앱 기능 제안 · 개발 메모 (로컬 전용 — Git 추적 제외)", ""]
    if not items:
        lines.append("등록된 기능 제안이 없습니다.")
        return "\n".join(lines) + "\n"

    for item in items:
        lines.extend(
            [
                f"## #{item.get('id')} [{item.get('status')}] [{item.get('category')}] {item.get('title')}",
                f"- **작성자**: {item.get('user_nickname')} · **작성 시각**: {item.get('created_at')}",
                f"- **앱 버전**: `{item.get('app_version') or '-'}`",
                "",
                str(item.get("content") or "").strip(),
                "",
                "---",
                "",
            ]
        )
    return "\n".join(lines)


def main() -> int:
    parser = argparse.ArgumentParser(description="인앱 기능 제안 · 개발 메모 조회/상태 변경 CLI")
    parser.add_argument(
        "--base-url",
        default=os.getenv("FRIDGE_API_BASE_URL", "https://myfridges.duckdns.org/api/v1"),
    )
    parser.add_argument("--all", action="store_true", help="완료 항목 포함 전체 조회")
    parser.add_argument("--limit", type=int, default=50, help="최대 조회 건수 (1~100)")
    parser.add_argument("--done", type=int, default=None, help="해당 ID 항목을 DONE 처리")
    parser.add_argument("--in-progress", type=int, default=None, help="해당 ID 항목을 IN_PROGRESS 처리")
    parser.add_argument("--username", default=None)
    parser.add_argument("--out", default="diagnostics_local/feature_requests.md")
    args = parser.parse_args()

    try:
        headers = _build_auth_headers(args.base_url, args.username)
        base = args.base_url.rstrip("/")

        if args.done is not None:
            updated = _http_json(
                f"{base}/feedback/{args.done}",
                method="PATCH",
                headers=headers,
                body={"status": "DONE"},
            )
            print(f"[OK] #{args.done} 상태를 DONE으로 변경했습니다: {updated.get('title')}")
            return 0

        if args.in_progress is not None:
            updated = _http_json(
                f"{base}/feedback/{args.in_progress}",
                method="PATCH",
                headers=headers,
                body={"status": "IN_PROGRESS"},
            )
            print(f"[OK] #{args.in_progress} 상태를 IN_PROGRESS로 변경했습니다: {updated.get('title')}")
            return 0

        limit = max(1, min(100, args.limit))
        if args.all:
            items = _http_json(f"{base}/feedback?limit={limit}", headers=headers)
        else:
            items = _fetch_unfinished(base, headers, limit)
        if not isinstance(items, list):
            raise RuntimeError("예상치 못한 응답 형식입니다.")

        out_path = Path(args.out)
        out_path.parent.mkdir(parents=True, exist_ok=True)
        out_path.write_text(_render_markdown(items), encoding="utf-8")
        print(f"[OK] 기능 제안 {len(items)}건을 저장했습니다 -> {out_path}")
        return 0
    except Exception as exc:
        print(f"[ERROR] {exc}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
