#!/usr/bin/env python3
"""
OCI 서버에 저장된 원격 진단 리포트를 안전하게 조회해 로컬 .gitignore 폴더에 저장하는 CLI.

사용 예시:
  python scripts/fetch_diagnostics.py
  python scripts/fetch_diagnostics.py --limit 5
  FRIDGE_USERNAME=myid FRIDGE_PASSWORD=mypw python scripts/fetch_diagnostics.py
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


def _render_markdown(reports: list[dict]) -> str:
    lines = ["# 원격 진단 리포트 (로컬 전용 — Git 추적 제외)", ""]
    if not reports:
        lines.append("저장된 진단 리포트가 없습니다.")
        return "\n".join(lines) + "\n"

    for item in reports:
        lines.extend(
            [
                f"## Report #{item.get('id')} — {item.get('created_at')}",
                f"- **사용자**: {item.get('user_nickname')} (ID {item.get('user_id')})",
                f"- **앱 버전**: `{item.get('app_version')}`",
                f"- **기기 / OS**: {item.get('device_model') or '-'} / Android {item.get('android_version') or '-'}",
                f"- **오류 건수**: {item.get('event_count')}건",
                f"- **요약**: {item.get('summary') or '-'}",
                f"- **자동 삭제 예정**: {item.get('expires_at')}",
                "",
                "```text",
                str(item.get("payload_text") or "").rstrip(),
                "```",
                "",
            ]
        )
    return "\n".join(lines)


def main() -> int:
    parser = argparse.ArgumentParser(description="원격 진단 리포트 조회 CLI")
    parser.add_argument(
        "--base-url",
        default=os.getenv("FRIDGE_API_BASE_URL", "https://myfridges.duckdns.org/api/v1"),
        help="FastAPI Base URL (기본: https://myfridges.duckdns.org/api/v1)",
    )
    parser.add_argument("--limit", type=int, default=10, help="조회할 최신 리포트 수 (1~50)")
    parser.add_argument("--username", default=None, help="로그인 아이디 (미지정 시 환경변수/프롬프트)")
    parser.add_argument(
        "--out",
        default="diagnostics_local/latest_reports.md",
        help="저장할 로컬 Markdown 파일 경로 (.gitignore 보호 폴더 권장)",
    )
    args = parser.parse_args()

    try:
        headers = _build_auth_headers(args.base_url, args.username)
        limit = max(1, min(50, args.limit))
        reports = _http_json(
            f"{args.base_url.rstrip('/')}/diagnostics/reports?limit={limit}",
            headers=headers,
        )
        if not isinstance(reports, list):
            raise RuntimeError("예상치 못한 응답 형식입니다.")

        out_path = Path(args.out)
        out_path.parent.mkdir(parents=True, exist_ok=True)
        out_path.write_text(_render_markdown(reports), encoding="utf-8")
        print(f"[OK] 진단 리포트 {len(reports)}건을 저장했습니다 -> {out_path}")
        return 0
    except Exception as exc:
        print(f"[ERROR] {exc}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
