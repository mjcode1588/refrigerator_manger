#!/usr/bin/env python3
"""
Antigravity SessionStart 훅 스크립트.

새 대화가 시작될 때 로컬 .gitignore 파일(diagnostics_local/.env.local) 또는 환경변수의
가족 계정으로 OCI 서버의 미완료 기능 제안(OPEN)과 최근 진단 리포트를 조회해
diagnostics_local/ 폴더에 저장하고, 항목이 있을 때만 에이전트 컨텍스트(injectSteps)로 주입한다.

보안·안정성 원칙:
- 인증 정보는 Git 추적 제외 경로(diagnostics_local/.env.local) 또는 환경변수에서만 읽는다.
- 설정이 없거나 네트워크 오류가 나도 조용히 `{}`를 반환(exit 0)해 대화 시작을 절대 막지 않는다.
"""

from __future__ import annotations

import json
import os
import sys
import urllib.request
from pathlib import Path


def _load_local_env(env_path: Path) -> dict[str, str]:
    values: dict[str, str] = {}
    if not env_path.is_file():
        return values
    for raw_line in env_path.read_text(encoding="utf-8").splitlines():
        line = raw_line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        k, v = line.split("=", 1)
        k = k.strip()
        v = v.strip().strip('"').strip("'")
        if k:
            values[k] = v
    return values


def _http_json(
    url: str,
    *,
    method: str = "GET",
    headers: dict[str, str] | None = None,
    body: dict | None = None,
    timeout: int = 4,
) -> dict | list:
    req_headers = {"Accept": "application/json", **(headers or {})}
    data = None
    if body is not None:
        data = json.dumps(body).encode("utf-8")
        req_headers["Content-Type"] = "application/json"
    req = urllib.request.Request(url, data=data, headers=req_headers, method=method)
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        raw = resp.read().decode("utf-8")
        return json.loads(raw) if raw else {}


def _render_feedback_md(items: list[dict]) -> str:
    lines = ["# 앱 기능 제안 · 개발 메모 (로컬 전용 — Git 추적 제외)", ""]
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


def _render_diagnostics_md(reports: list[dict]) -> str:
    lines = ["# 원격 진단 리포트 (로컬 전용 — Git 추적 제외)", ""]
    for item in reports:
        lines.extend(
            [
                f"## Report #{item.get('id')} — {item.get('created_at')}",
                f"- **사용자**: {item.get('user_nickname')} · **앱 버전**: `{item.get('app_version')}`",
                f"- **기기 / OS**: {item.get('device_model') or '-'} / Android {item.get('android_version') or '-'}",
                f"- **오류 건수**: {item.get('event_count')}건 · **요약**: {item.get('summary') or '-'}",
                "",
                "```text",
                str(item.get("payload_text") or "").rstrip(),
                "```",
                "",
            ]
        )
    return "\n".join(lines)


def main() -> int:
    # stdin JSON 읽기 (Antigravity 훅 입력)
    repo_root = Path(__file__).resolve().parents[1]
    try:
        raw_stdin = sys.stdin.read().strip()
        if raw_stdin:
            payload = json.loads(raw_stdin)
            cwd_str = payload.get("cwd")
            if isinstance(cwd_str, str) and Path(cwd_str).is_dir():
                repo_root = Path(cwd_str)
    except Exception:
        pass

    diag_dir = repo_root / "diagnostics_local"
    local_env = _load_local_env(diag_dir / ".env.local")

    def get_cfg(key: str, default: str = "") -> str:
        return (os.getenv(key) or local_env.get(key) or default).strip()

    base_url = get_cfg("FRIDGE_API_BASE_URL", "https://myfridges.duckdns.org/api/v1").rstrip("/")
    inbox_key = get_cfg("FRIDGE_INBOX_KEY")
    token = get_cfg("FRIDGE_ACCESS_TOKEN")
    username = get_cfg("FRIDGE_USERNAME")
    password = get_cfg("FRIDGE_PASSWORD")

    if not inbox_key and not token and not (username and password):
        print("{}")
        return 0

    try:
        if inbox_key:
            headers = {"X-Inbox-Key": inbox_key}
        else:
            if not token:
                login_resp = _http_json(
                    f"{base_url}/auth/login",
                    method="POST",
                    body={"username": username, "password": password},
                    timeout=4,
                )
                if not isinstance(login_resp, dict) or not login_resp.get("access_token"):
                    print("{}")
                    return 0
                token = str(login_resp["access_token"])
            headers = {"Authorization": f"Bearer {token}"}
        feedback_items = _http_json(f"{base_url}/feedback?status=OPEN&limit=20", headers=headers, timeout=4)
        diag_reports = _http_json(f"{base_url}/diagnostics/reports?limit=10", headers=headers, timeout=4)

        feedback_list = feedback_items if isinstance(feedback_items, list) else []
        diag_list = diag_reports if isinstance(diag_reports, list) else []

        if not feedback_list and not diag_list:
            print("{}")
            return 0

        diag_dir.mkdir(parents=True, exist_ok=True)
        summary_lines = [
            "[Fridge Inbox 자동 점검 결과] 앱에서 서버로 올라온 미처리 항목이 감지되었습니다."
        ]

        if feedback_list:
            fb_path = diag_dir / "feature_requests.md"
            fb_path.write_text(_render_feedback_md(feedback_list), encoding="utf-8")
            titles = ", ".join(f"#{x.get('id')} {x.get('title')}" for x in feedback_list[:5])
            summary_lines.append(
                f"- 미완료 기능 제안/개발 메모 {len(feedback_list)}건 ({titles}) -> diagnostics_local/feature_requests.md"
            )

        if diag_list:
            dg_path = diag_dir / "latest_reports.md"
            dg_path.write_text(_render_diagnostics_md(diag_list), encoding="utf-8")
            latest = diag_list[0]
            summary_lines.append(
                f"- 최근 원격 진단 리포트 {len(diag_list)}건 (최신 #{latest.get('id')}: {latest.get('summary') or '상세 확인 필요'}) -> diagnostics_local/latest_reports.md"
            )

        summary_lines.append(
            "사용자가 이 항목의 문서화·구현·디버깅을 요청하면 `.agents/skills/triage-inbox/SKILL.md` 절차에 따라 먼저 가장 가벼운 모델(`Model=\"flash_lite\"`) 서브에이전트로 `docs/` 문서와 `02-roadmap.md` Phase를 정리한 뒤 진행하세요."
        )

        out = {
            "injectSteps": [
                {
                    "systemMessage": {
                        "systemMessage": "\n".join(summary_lines),
                    }
                }
            ]
        }
        print(json.dumps(out, ensure_ascii=False))
        return 0
    except Exception:
        print("{}")
        return 0


if __name__ == "__main__":
    raise SystemExit(main())
