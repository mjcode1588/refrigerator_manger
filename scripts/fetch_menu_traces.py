#!/usr/bin/env python3
"""
메뉴 추천 실행 요약(Phase 242 trace)을 운영자 키로 조회해 터미널에 보여주는 CLI.

서버의 `GET /diagnostics/menu-recommendations/traces` · `/{id}/trace` 를 읽기만 한다.
요약에는 수치와 정해진 코드만 있다(메뉴·재료 이름 없음). 인박스 키는 화면·오류 메시지에 찍지 않는다.

인증·주소는 fetch_diagnostics.py 와 같다:
  - 키: 환경변수 FRIDGE_INBOX_KEY 또는 diagnostics_local/.env.local 의 FRIDGE_INBOX_KEY
        (없으면 FRIDGE_ACCESS_TOKEN — 관리자 아이디의 토큰)
  - 주소: --base-url 또는 FRIDGE_API_BASE_URL (환경변수 → .env.local → 기본값)

사용 예시:
  python scripts/fetch_menu_traces.py                  # 최근 20건
  python scripts/fetch_menu_traces.py --limit 50
  python scripts/fetch_menu_traces.py --failed-only    # 실패했거나 오류 코드가 남은 것만
  python scripts/fetch_menu_traces.py --stages         # 목록 + 단계별 시간
  python scripts/fetch_menu_traces.py --id 123         # 추천 하나 자세히
  python scripts/fetch_menu_traces.py --id 123 --json  # 서버 응답 그대로
"""

from __future__ import annotations

import argparse
import json
import os
import sys
import urllib.error
import urllib.parse
import urllib.request
from datetime import datetime, timedelta, timezone
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[1]
LOCAL_ENV_PATH = REPO_ROOT / "diagnostics_local" / ".env.local"
DEFAULT_BASE_URL = "https://myfridges.duckdns.org/api/v1"
KST = timezone(timedelta(hours=9), "KST")
BAR_WIDTH = 24
NO_TRACE = "기록 없음 — Phase 242 이전이거나 정리된 작업"

# 요약 줄·상세에서 이미 보여주는 키(나머지는 "기타"로 그대로 보여준다)
_KNOWN_TRACE_KEYS = {
    "v", "request_id", "pipeline", "worker_fallback", "stages", "stages_dropped", "total_ms",
    "inventory_total", "inventory_sent", "expired_excluded", "selected_items", "menus_generated",
    "menus_returned", "dropped", "llm_calls", "search_calls", "worker", "worker_trace_dropped",
    "error_code",
}
_KNOWN_WORKER_KEYS = {"nodes", "nodes_dropped", "total_ms", "route"}

_HTTP_MESSAGES = {
    401: "인증 실패(401): 인박스 키가 없거나 서버의 INBOX_READ_KEY 와 다릅니다.",
    403: "권한 없음(403): 운영자(인박스 키 또는 관리자 아이디)만 조회할 수 있습니다.",
    404: "찾을 수 없음(404): 그 번호의 추천이 없거나, 서버가 아직 Phase 242 이전 버전입니다.",
    422: "잘못된 요청(422): --limit 는 1~50, --id 는 양의 정수여야 합니다.",
    429: "요청이 너무 많습니다(429): 잠시 뒤 다시 시도하세요.",
}


class _NoRedirect(urllib.request.HTTPRedirectHandler):
    """다른 주소로 넘어가며 인증 헤더가 따라가지 않도록 리다이렉트를 따르지 않는다."""

    def redirect_request(self, req, fp, code, msg, headers, newurl):  # noqa: D102
        return None


def _http_json(url: str, *, headers: dict[str, str] | None = None, timeout: int = 15):
    req = urllib.request.Request(
        url, headers={"Accept": "application/json", **(headers or {})}, method="GET"
    )
    opener = urllib.request.build_opener(_NoRedirect)
    try:
        with opener.open(req, timeout=timeout) as resp:
            raw = resp.read().decode("utf-8")
    except urllib.error.HTTPError as err:
        # 응답 본문·헤더는 그대로 찍지 않는다(정해진 안내만)
        if err.code in _HTTP_MESSAGES:
            msg = _HTTP_MESSAGES[err.code]
        elif 300 <= err.code < 400:
            msg = f"서버가 다른 주소로 넘기려 했습니다({err.code}): --base-url 을 확인하세요."
        elif err.code >= 500:
            msg = f"서버 오류({err.code}): 서버 상태를 확인하세요 (scripts/check_health.sh)."
        else:
            msg = f"HTTP {err.code}"
        raise RuntimeError(f"{msg} ({url})") from None
    except urllib.error.URLError as err:
        raise RuntimeError(f"네트워크 연결 실패 ({url}): {err.reason}") from None
    except TimeoutError:
        raise RuntimeError(f"응답 시간 초과 {timeout}초 ({url})") from None
    try:
        return json.loads(raw)
    except ValueError:
        raise RuntimeError(f"서버 응답이 JSON 이 아닙니다 ({url})") from None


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


def _cfg(name: str, local_env: dict[str, str]) -> str:
    return (os.getenv(name) or local_env.get(name) or "").strip()


def _build_auth_headers(local_env: dict[str, str]) -> dict[str, str]:
    inbox_key = _cfg("FRIDGE_INBOX_KEY", local_env)
    if inbox_key:
        return {"X-Inbox-Key": inbox_key}
    token = _cfg("FRIDGE_ACCESS_TOKEN", local_env)
    if token:
        return {"Authorization": f"Bearer {token}"}
    raise RuntimeError(
        "FRIDGE_INBOX_KEY 가 필요합니다. 환경변수로 주거나 diagnostics_local/.env.local 에 적으세요 "
        "(scripts/inbox.env.example 참고)."
    )


def _check_base_url(base_url: str) -> str:
    parts = urllib.parse.urlsplit(base_url)
    host = (parts.hostname or "").lower()
    if parts.scheme == "https" and host:
        return base_url.rstrip("/")
    if parts.scheme == "http" and host in ("127.0.0.1", "localhost", "::1"):
        return base_url.rstrip("/")
    raise RuntimeError("--base-url 은 https 주소여야 합니다 (http 는 localhost 만 허용 — 키가 평문으로 나갑니다).")


# ---------------------------------------------------------------- 출력


def _kst(value) -> str:
    if not isinstance(value, str) or not value:
        return "-"
    try:
        dt = datetime.fromisoformat(value.replace("Z", "+00:00"))
    except ValueError:
        return value[:16]
    if dt.tzinfo is None:
        dt = dt.replace(tzinfo=timezone.utc)
    return dt.astimezone(KST).strftime("%Y-%m-%d %H:%M")


def _num(value, what: str):
    """숫자(불리언 제외)만 받는다. 아니면 ValueError → 그 행은 원문 JSON 으로 보여준다."""
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        raise ValueError(f"{what} 가 숫자가 아님")
    return value


def _opt_num(value, what: str):
    return None if value is None else _num(value, what)


def _opt_dict(value, what: str) -> dict | None:
    if value is None:
        return None
    if not isinstance(value, dict):
        raise ValueError(f"{what} 가 객체가 아님")
    return value


def _show(value) -> str:
    return "-" if value is None else str(value)


def _secs(ms) -> str:
    return "-" if ms is None else f"{ms / 1000:.1f}s"


def _ms(ms) -> str:
    return f"{ms:,.0f}ms" if float(ms).is_integer() else f"{ms:,.1f}ms"


def _timings(entries, name_key: str, what: str) -> list[tuple[str, float]]:
    if entries is None:
        return []
    if not isinstance(entries, list):
        raise ValueError(f"{what} 가 배열이 아님")
    out = []
    for e in entries:
        if not isinstance(e, dict):
            raise ValueError(f"{what} 항목이 객체가 아님")
        out.append((str(e.get(name_key, "?")), _num(e.get("ms"), f"{what}.ms")))
    return out


def _timeline(rows: list[tuple[str, float]], indent: str = "    ") -> list[str]:
    """실행 순서 그대로, 가장 오래 걸린 것을 기준으로 한 막대와 함께."""
    if not rows:
        return []
    width = max(len(name) for name, _ in rows)
    ms_width = max(len(_ms(ms)) for _, ms in rows)
    longest = max(ms for _, ms in rows)
    total = sum(ms for _, ms in rows)
    lines = []
    for name, ms in rows:
        cells = round(BAR_WIDTH * ms / longest) if longest > 0 else 0
        if ms > 0 and cells == 0:
            cells = 1
        pct = f"{100 * ms / total:3.0f}%" if total > 0 else "  -"
        lines.append(f"{indent}{name:<{width}}  {_ms(ms):>{ms_width}} {pct}  {'█' * cells}".rstrip())
    return lines


def _pipeline_label(trace: dict) -> str:
    pipeline = trace.get("pipeline")
    label = _show(pipeline)
    worker = _opt_dict(trace.get("worker"), "worker")
    route = _opt_dict((worker or {}).get("route"), "worker.route")
    if route and route.get("tier") is not None:
        label += f"({route['tier']})"
    if _opt_dict(trace.get("worker_fallback"), "worker_fallback"):
        label += "←worker대체"
    return label


def _extras(obj: dict, known: set[str]) -> str:
    rest = {k: v for k, v in obj.items() if k not in known}
    return json.dumps(rest, ensure_ascii=False, sort_keys=True) if rest else ""


def _summary_line(item: dict, trace: dict | None) -> str:
    head = f"#{item.get('id')} {_kst(item.get('created_at'))} {_show(item.get('status'))}"
    error_code = item.get("error_code") or (trace or {}).get("error_code")
    if trace is None:
        line = f"{head} {NO_TRACE}"
    else:
        total_ms = _opt_num(trace.get("total_ms"), "total_ms")
        counts = {
            k: _opt_num(trace.get(k), k)
            for k in ("menus_returned", "menus_generated", "inventory_total", "inventory_sent",
                      "llm_calls", "search_calls")
        }
        line = (
            f"{head} {_pipeline_label(trace)} {_secs(total_ms)}"
            f" menus {_show(counts['menus_returned'])}/{_show(counts['menus_generated'])}"
            f" inv {_show(counts['inventory_total'])}→{_show(counts['inventory_sent'])}"
            f" llm {_show(counts['llm_calls'])} search {_show(counts['search_calls'])}"
        )
    if error_code:
        line += f" err={error_code}"
    return line


def _detail_lines(item: dict, trace: dict) -> list[str]:
    lines: list[str] = []
    stages = _timings(trace.get("stages"), "stage", "stages")
    if stages:
        lines.append("  단계별 시간:")
        lines.extend(_timeline(stages))
    if trace.get("stages_dropped"):
        lines.append(f"    (상한을 넘어 기록하지 않은 단계 {trace['stages_dropped']}개)")

    worker = _opt_dict(trace.get("worker"), "worker")
    if worker:
        nodes = _timings(worker.get("nodes"), "node", "worker.nodes")
        worker_total = _opt_num(worker.get("total_ms"), "worker.total_ms")
        title = "  워커 노드별 시간"
        if worker_total is not None:
            title += f" (합계 {_secs(worker_total)})"
        if nodes or worker_total is not None:
            lines.append(title + ":")
            lines.extend(_timeline(nodes))
        if worker.get("nodes_dropped"):
            lines.append(f"    (상한을 넘어 기록하지 않은 노드 {worker['nodes_dropped']}개)")
        route = _opt_dict(worker.get("route"), "worker.route")
        if route:
            lines.append("  워커 경로: " + " ".join(f"{k}={_show(v)}" for k, v in route.items()))
        rest = _extras(worker, _KNOWN_WORKER_KEYS)
        if rest:
            lines.append(f"  워커 기타: {rest}")
    if trace.get("worker_trace_dropped"):
        lines.append("  워커 요약: 검사에 걸리거나 너무 커서 저장하지 않음")

    dropped = _opt_dict(trace.get("dropped"), "dropped")
    if dropped is not None:
        lines.append("  빠진 메뉴: " + " ".join(
            f"{label} {_show(dropped.get(key))}"
            for key, label in (("cap", "개수상한"), ("verification", "검증"), ("policy", "정책"))
        ) + "".join(f" {k} {_show(v)}" for k, v in dropped.items()
                    if k not in ("cap", "verification", "policy")))
    lines.append(
        f"  재고: 전체 {_show(trace.get('inventory_total'))} · 보낸 것 {_show(trace.get('inventory_sent'))}"
        f" · 기한 지나 제외 {_show(trace.get('expired_excluded'))} · 고른 품목 {_show(trace.get('selected_items'))}"
    )
    fallback = _opt_dict(trace.get("worker_fallback"), "worker_fallback")
    if fallback:
        text = f"  워커→fast 대체 사유: {_show(fallback.get('reason_code'))}"
        if fallback.get("http_status") is not None:
            text += f" (HTTP {fallback['http_status']})"
        lines.append(text)
    error_code = item.get("error_code") or trace.get("error_code")
    if error_code:
        lines.append(f"  오류 코드: {error_code}")
    lines.append(
        f"  요청 id: {_show(trace.get('request_id'))} · 모델: {_show(item.get('model_name'))}"
        f" · 가구: {_show(item.get('household_id'))} · 형식 v{_show(trace.get('v'))}"
    )
    rest = _extras(trace, _KNOWN_TRACE_KEYS)
    if rest:
        lines.append(f"  기타: {rest}")
    return lines


def render_item(item, *, detail: bool) -> str:
    """추천 하나를 사람이 읽는 글로. 형식이 어긋난 행은 죽지 않고 원문 JSON 을 보여준다."""
    try:
        if not isinstance(item, dict):
            raise ValueError("항목이 객체가 아님")
        trace = _opt_dict(item.get("trace"), "trace")
        lines = [_summary_line(item, trace)]
        if detail and trace is not None:
            lines.extend(_detail_lines(item, trace))
        return "\n".join(lines)
    except Exception as exc:  # noqa: BLE001 — 한 행 때문에 전체 출력을 포기하지 않는다
        ident = item.get("id") if isinstance(item, dict) else "?"
        raw = json.dumps(item, ensure_ascii=False, sort_keys=True)
        return f"#{ident} 요약 형식을 읽지 못했습니다({exc}) — 원문: {raw}"


def is_failed(item) -> bool:
    if not isinstance(item, dict):
        return True  # 읽지 못한 행은 숨기지 않는다
    trace = item.get("trace")
    return (
        item.get("status") == "FAILED"
        or bool(item.get("error_code"))
        or (isinstance(trace, dict) and bool(trace.get("error_code")))
    )


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="메뉴 추천 실행 요약(trace) 조회 CLI — 운영자 전용")
    parser.add_argument(
        "--base-url",
        default=None,
        help=f"API Base URL (기본: FRIDGE_API_BASE_URL 또는 {DEFAULT_BASE_URL})",
    )
    parser.add_argument("--limit", type=int, default=20, help="조회할 최신 추천 수 (1~50, 기본 20)")
    parser.add_argument("--id", type=int, default=None, help="추천 번호 하나만 자세히 조회")
    parser.add_argument("--json", action="store_true", help="서버 응답 JSON 을 그대로 출력")
    parser.add_argument("--failed-only", action="store_true",
                        help="목록에서 FAILED 이거나 오류 코드가 남은 추천만")
    parser.add_argument("--stages", action="store_true", help="목록에서도 단계별 시간 등 상세 표시")
    parser.add_argument("--timeout", type=int, default=15, help="응답 대기 시간(초, 기본 15)")
    args = parser.parse_args(argv)

    try:
        if not 1 <= args.limit <= 50:
            raise RuntimeError("--limit 는 1~50 사이여야 합니다.")
        if args.id is not None and args.id < 1:
            raise RuntimeError("--id 는 1 이상의 정수여야 합니다.")
        if args.timeout < 1:
            raise RuntimeError("--timeout 은 1 이상이어야 합니다.")
        local_env = _load_local_env(LOCAL_ENV_PATH)
        base_url = _check_base_url(
            args.base_url or _cfg("FRIDGE_API_BASE_URL", local_env) or DEFAULT_BASE_URL
        )
        headers = _build_auth_headers(local_env)
        root = f"{base_url}/diagnostics/menu-recommendations"

        if args.id is not None:
            data = _http_json(f"{root}/{args.id}/trace", headers=headers, timeout=args.timeout)
            if args.json:
                print(json.dumps(data, ensure_ascii=False, indent=2))
            else:
                print(render_item(data, detail=True))
            return 0

        data = _http_json(f"{root}/traces?limit={args.limit}", headers=headers, timeout=args.timeout)
        if not isinstance(data, list):
            raise RuntimeError("예상치 못한 응답 형식입니다 (목록이 아님).")
        items = [i for i in data if is_failed(i)] if args.failed_only else data
        if args.json:
            print(json.dumps(items, ensure_ascii=False, indent=2))
            return 0
        if not items:
            print("실패한 추천이 없습니다." if args.failed_only and data else "추천 기록이 없습니다.")
        for item in items:
            print(render_item(item, detail=args.stages))
        if args.failed_only:
            print(f"-- 최근 {len(data)}건 중 실패·오류 {len(items)}건")
        return 0
    except Exception as exc:  # noqa: BLE001
        print(f"[ERROR] {exc}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
