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
  python scripts/fetch_menu_traces.py --limit 50 --summary   # 가져온 추천을 모아 본 요약

Phase 252: Phase 245~252 에서 생긴 요약 키도 읽는다 — 실제로 없는 요리 이름(`unreal_dish`),
실제 요리 목록(`catalog`), 목록으로 대신 만듦(`catalog_fallback {menus, reason}`)과 워커 요약의 같은 키.
Phase 265: 가격 정보를 없앴으므로(Phase 263) 가격 검색 건너뜀 표시·요약 줄을 지웠다(옛 기록의
`price_research_skipped` 키는 상세의 "기타"에 그대로 보인다). 대신 Phase 257 의 후보 선택 키를 읽는다 —
`catalog.picked`·`catalog.not_in_list`(응답 형식에 후보 선택 칸을 넣은 실행)·`catalog.schema_fallback`
(AI 업체가 그 형식을 거절하거나 시간 초과로 끝나 고정 형식으로 부른 실행)과 워커 요약의 같은 키.
요약 줄 끝의 표시:
  cat 2/3          돌려준 메뉴 3개 가운데 실제 요리 목록의 요리 2개
  FALLBACK(no_menu)   메뉴가 하나도 없어 목록의 요리로 대신 만듦 (all_unreal = 모두 지어낸 이름)
  unreal -2        실제로 없는 요리 이름으로 뺀 메뉴 2개 (+1 = 다른 메뉴가 모자라 그대로 둔 1개)
  gen 2            워커가 메뉴를 다시 만듦(생성 2회)
  pick 2/3         후보 선택을 요청한 실행 — 메뉴 3개 가운데 2개를 후보에서 고름(1개는 후보 밖)
  schema-fallback  AI 업체가 후보 선택 형식을 거절해(또는 시간 초과) 고정 형식으로 부름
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
    # Phase 252: Phase 245~252 에서 생긴 키
    # Phase 265: `price_research_skipped` 는 뺐다(Phase 263 에서 없어진 키 — 옛 기록에 있으면 "기타"로 보인다)
    "unreal_dish", "catalog", "catalog_fallback",
}
_KNOWN_WORKER_KEYS = {
    "nodes", "nodes_dropped", "total_ms", "route",
    # Phase 252: 워커 요약(Phase 241~252)의 키
    "generations", "menus", "rejections", "dropped", "fallback", "catalog", "llm_calls",
}
# Phase 265: 후보 선택 형식을 고정 형식으로 바꾼 실행이 이만큼 모이면 --summary 가 한 줄 안내를 덧붙인다
SCHEMA_FALLBACK_HINT_ROWS = 3
SCHEMA_FALLBACK_HINT = (
    "AI 업체가 후보 선택 형식을 거부하고 있을 수 있어요 — AI_CATALOG_CHOICE_ENABLED=false 를 검토하세요"
)
# Phase 252: 실제 요리 목록으로 대신 만든 사유 코드 → 설명
_FALLBACK_REASONS = {
    "all_unreal": "모델이 낸 메뉴가 모두 실제로 없는 요리 이름",
    "no_menu": "쓸 메뉴가 하나도 없었음(못 먹는 재료·조리 시간·검증·빈 결과)",
}
UNKNOWN_REASON = "?"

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


# ---------------------------------------------------------------- Phase 245~252 키


def _code(value) -> str:
    """요약의 코드 값(짧은 글)만 그대로 보여준다. 다른 형식이면 `?`."""
    return value if isinstance(value, str) and 0 < len(value) <= 40 else UNKNOWN_REASON


def _worker_part(trace: dict, key: str) -> dict:
    worker = _opt_dict(trace.get("worker"), "worker") or {}
    return _opt_dict(worker.get(key), f"worker.{key}") or {}


def _catalog_fallback(trace: dict) -> tuple[str, int | None, str] | None:
    """실제 요리 목록으로 대신 만든 실행이면 (사유 코드, 만든 수 또는 None, 만든 곳).

    - 서버: `catalog_fallback {menus, reason}`(Phase 252), 그 전에는 `unreal_dish.catalog_fallback`
    - 워커: `worker.fallback.catalog_fallback`(true) + `catalog_fallback_reason`(Phase 252)
    """
    own = _opt_dict(trace.get("catalog_fallback"), "catalog_fallback")
    if own:
        menus = _opt_num(own.get("menus"), "catalog_fallback.menus")
        if menus is None or menus > 0:
            return _code(own.get("reason")), menus, "server"
    unreal = _opt_dict(trace.get("unreal_dish"), "unreal_dish") or {}
    built = _opt_num(unreal.get("catalog_fallback"), "unreal_dish.catalog_fallback")
    if built:
        return "all_unreal", built, "server"
    worker_fallback = _worker_part(trace, "fallback")
    if worker_fallback.get("catalog_fallback"):
        reason = worker_fallback.get("catalog_fallback_reason")
        # Phase 251 워커는 사유를 적지 않았다 — 그때는 모두 지어낸 이름일 때만 대신 만들었다
        return (_code(reason) if reason is not None else "all_unreal"), None, "worker"
    return None


def _unreal_counts(trace: dict) -> tuple[int, int]:
    """실제로 없는 요리 이름으로 (뺀 메뉴 수, 걸렸지만 그대로 둔 수) — 서버와 워커를 더한다."""
    unreal = _opt_dict(trace.get("unreal_dish"), "unreal_dish") or {}
    dropped = _opt_num(unreal.get("dropped"), "unreal_dish.dropped") or 0
    kept = _opt_num(unreal.get("kept"), "unreal_dish.kept") or 0
    dropped += _opt_num(_worker_part(trace, "dropped").get("unreal"), "worker.dropped.unreal") or 0
    kept += _opt_num(_worker_part(trace, "fallback").get("unreal_kept"), "worker.unreal_kept") or 0
    return dropped, kept


def _catalog_counts(trace: dict) -> tuple[int, int] | None:
    """돌려준 메뉴 가운데 (실제 요리 목록의 요리 수, 목록 밖 요리 수). 키가 없으면 None."""
    catalog = _opt_dict(trace.get("catalog"), "catalog")
    if not catalog:
        return None
    listed = _opt_num(catalog.get("in_catalog"), "catalog.in_catalog")
    unlisted = _opt_num(catalog.get("off_catalog"), "catalog.off_catalog")
    if listed is None and unlisted is None:
        return None
    return listed or 0, unlisted or 0


def _catalog_choice(trace: dict) -> dict | None:
    """Phase 265: Phase 257 후보 선택 키. 하나도 없으면 None.

    - `asked`: 응답 형식에 후보 선택 칸(`catalog_title`)을 넣은 실행인지(`picked`·`not_in_list` 가 있음)
    - `picked`·`not_in_list`: 후보에서 고른 메뉴 수·후보 밖 메뉴 수
    - `schema_fallback`: 그 형식을 거절당해(또는 시간 초과) 고정 형식으로 부른 실행인지
    서버 요약 `catalog` 를 먼저 보고, 거기 없으면 워커 요약 `worker.catalog` 를 본다(같은 뜻의 키).
    """
    sources = (
        ("catalog", _opt_dict(trace.get("catalog"), "catalog") or {}),
        ("worker.catalog", _worker_part(trace, "catalog")),
    )
    choice = None
    for what, catalog in sources:
        picked = _opt_num(catalog.get("picked"), f"{what}.picked")
        not_in_list = _opt_num(catalog.get("not_in_list"), f"{what}.not_in_list")
        if choice is None and (picked is not None or not_in_list is not None):
            choice = (picked or 0, not_in_list or 0)
    schema_fallback = any(catalog.get("schema_fallback") is True for _, catalog in sources)
    if choice is None and not schema_fallback:
        return None
    return {
        "asked": choice is not None,
        "picked": choice[0] if choice else 0,
        "not_in_list": choice[1] if choice else 0,
        "schema_fallback": schema_fallback,
    }


def _worker_generations(trace: dict) -> int | None:
    worker = _opt_dict(trace.get("worker"), "worker") or {}
    return _opt_num(worker.get("generations"), "worker.generations")


def _markers(trace: dict) -> str:
    """요약 줄 끝에 붙이는 짧은 표시(해당할 때만)."""
    parts: list[str] = []
    counts = _catalog_counts(trace)
    if counts is not None:
        parts.append(f"cat {counts[0]}/{counts[0] + counts[1]}")
    fallback = _catalog_fallback(trace)
    if fallback is not None:
        parts.append(f"FALLBACK({fallback[0]})")
    dropped, kept = _unreal_counts(trace)
    if dropped or kept:
        parts.append(f"unreal -{dropped}" + (f"+{kept}" if kept else ""))
    generations = _worker_generations(trace)
    if generations is not None and generations >= 2:
        parts.append(f"gen {generations}")
    # Phase 265: 후보 선택(Phase 257) — 가격 검색 건너뜀 표시는 없앴다
    choice = _catalog_choice(trace)
    if choice is not None:
        if choice["asked"]:
            parts.append(f"pick {choice['picked']}/{choice['picked'] + choice['not_in_list']}")
        if choice["schema_fallback"]:
            parts.append("schema-fallback")
    return "".join(f" {p}" for p in parts)


def _counts_text(obj: dict) -> str:
    return " ".join(f"{k} {_show(v)}" for k, v in obj.items()) or "-"


def _phase252_lines(trace: dict) -> list[str]:
    """상세: 실제 요리 목록·후보 선택·없는 요리 이름·대신 만듦 + 워커 요약의 같은 키."""
    lines: list[str] = []
    catalog = _opt_dict(trace.get("catalog"), "catalog")
    # Phase 265: `catalog` 에 `schema_fallback` 만 있는 실행(메뉴 없이 끝남)에는 이 줄을 적지 않는다
    if catalog and any(catalog.get(k) is not None for k in ("candidates", "in_catalog", "off_catalog")):
        lines.append(
            f"  실제 요리 목록: 후보 {_show(catalog.get('candidates'))}"
            f" · 돌려준 메뉴 중 목록의 요리 {_show(catalog.get('in_catalog'))}"
            f" · 목록 밖 {_show(catalog.get('off_catalog'))}"
        )
    # Phase 265: 후보 선택(Phase 257)
    choice = _catalog_choice(trace)
    if choice is not None:
        parts = []
        if choice["asked"]:
            parts.append(f"후보에서 고른 메뉴 {choice['picked']} · 후보 밖 메뉴 {choice['not_in_list']}")
        if choice["schema_fallback"]:
            parts.append("형식을 거절당해(또는 시간 초과) 고정 형식으로 부름")
        lines.append("  후보 선택: " + " · ".join(parts))
    unreal = _opt_dict(trace.get("unreal_dish"), "unreal_dish")
    if unreal:
        text = (
            f"  없는 요리 이름: 뺀 메뉴 {_show(unreal.get('dropped'))}"
            f" · 그대로 둔 메뉴 {_show(unreal.get('kept'))}"
        )
        if unreal.get("catalog_fallback") is not None:
            text += f" · 목록으로 대신 만든 메뉴 {_show(unreal.get('catalog_fallback'))}"
        rest = _extras(unreal, {"dropped", "kept", "catalog_fallback"})
        lines.append(text + (f" {rest}" if rest else ""))
    fallback = _catalog_fallback(trace)
    if fallback is not None:
        reason, menus, where = fallback
        text = "  목록으로 대신 만듦: " + ("워커가 " if where == "worker" else "")
        text += f"{_show(menus)}개 · " if menus is not None else ""
        text += f"사유 {reason}"
        if reason in _FALLBACK_REASONS:
            text += f" ({_FALLBACK_REASONS[reason]})"
        lines.append(text)

    worker = _opt_dict(trace.get("worker"), "worker")
    if worker:
        head = [
            f"{label} {_show(worker.get(key))}"
            for key, label in (("generations", "생성"), ("menus", "메뉴"), ("llm_calls", "LLM 호출"))
            if worker.get(key) is not None
        ]
        if head:
            lines.append("  워커 실행: " + " · ".join(head))
        rejections = _opt_dict(worker.get("rejections"), "worker.rejections")
        if rejections:
            lines.append("  워커 거절 사유: " + _counts_text(rejections))
        dropped = _opt_dict(worker.get("dropped"), "worker.dropped")
        if dropped:
            lines.append("  워커 빠진 메뉴: " + _counts_text(dropped))
        worker_fallback = _opt_dict(worker.get("fallback"), "worker.fallback")
        if worker_fallback:
            # 꺼진 표시(false·0)는 빼고 켜진 것만 보여준다
            on = {k: v for k, v in worker_fallback.items() if v not in (False, None, 0)}
            text = " ".join(k if v is True else f"{k}={_show(v)}" for k, v in on.items())
            lines.append("  워커 대체·표시: " + (text or "없음"))
        worker_catalog = _opt_dict(worker.get("catalog"), "worker.catalog")
        if worker_catalog:
            lines.append(
                f"  워커 요리 목록: 후보 {_show(worker_catalog.get('candidates'))}"
                f" · 목록의 요리 {_show(worker_catalog.get('in_catalog'))}"
                f" · 목록 밖 {_show(worker_catalog.get('off_catalog'))}"
            )
    return lines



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
        ) + _markers(trace)  # Phase 252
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

    # Phase 252: Phase 245~252 키(실제 요리 목록·없는 요리 이름·대신 만듦) — Phase 265: 후보 선택
    lines.extend(_phase252_lines(trace))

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


# ---------------------------------------------------------------- --summary (Phase 252)


def _bump(counter: dict, key) -> None:
    key = key if isinstance(key, str) and key else UNKNOWN_REASON
    counter[key] = counter.get(key, 0) + 1


def summarize(items: list) -> dict:
    """가져온 추천을 모아 센다(수치만). 읽지 못한 행은 `unreadable` 로만 센다."""
    out: dict = {
        "rows": len(items), "status": {}, "pipeline": {}, "no_trace": 0, "unreadable": 0,
        "worker_fallback": 0, "timed": 0, "avg_total_ms": None,
        "catalog_fallback": {"rows": 0, "by_reason": {}},
        "menus": {"in_catalog": 0, "off_catalog": 0, "rows": 0},
        "unreal_dish": {"rows": 0, "menus": 0, "kept": 0},
        "regenerated": 0, "worker_rows": 0, "error_codes": {},
        # Phase 265: 후보 선택(Phase 257) — 요청한 추천 수, 고른 메뉴 수, 후보 밖 메뉴 수, 고정 형식으로 부른 추천 수
        "catalog_choice": {"rows": 0, "picked": 0, "not_in_list": 0, "schema_fallback": 0},
    }
    total_ms = 0.0
    for item in items:
        try:
            if not isinstance(item, dict):
                raise ValueError("항목이 객체가 아님")
            trace = _opt_dict(item.get("trace"), "trace")
            row: dict = {"status": item.get("status"), "error": item.get("error_code")}
            if trace is not None:
                row["error"] = row["error"] or trace.get("error_code")
                row.update(
                    pipeline=trace.get("pipeline"),
                    ms=_opt_num(trace.get("total_ms"), "total_ms"),
                    worker_fallback=bool(_opt_dict(trace.get("worker_fallback"), "worker_fallback")),
                    fallback=_catalog_fallback(trace),
                    catalog=_catalog_counts(trace),
                    unreal=_unreal_counts(trace),
                    generations=_worker_generations(trace),
                    has_worker=bool(_opt_dict(trace.get("worker"), "worker")),
                    choice=_catalog_choice(trace),
                )
        except Exception:  # noqa: BLE001 — 한 행 때문에 요약을 포기하지 않는다
            out["unreadable"] += 1
            continue
        # 여기부터는 실패하지 않는다 — 한 행이 반쯤만 세어지는 일이 없다
        _bump(out["status"], row["status"])
        if row["error"]:
            _bump(out["error_codes"], row["error"])
        if trace is None:
            out["no_trace"] += 1
            continue
        _bump(out["pipeline"], row["pipeline"])
        out["worker_fallback"] += row["worker_fallback"]
        if row["ms"] is not None:
            out["timed"] += 1
            total_ms += row["ms"]
        if row["fallback"] is not None:
            out["catalog_fallback"]["rows"] += 1
            _bump(out["catalog_fallback"]["by_reason"], row["fallback"][0])
        if row["catalog"] is not None:
            out["menus"]["rows"] += 1
            out["menus"]["in_catalog"] += row["catalog"][0]
            out["menus"]["off_catalog"] += row["catalog"][1]
        dropped, kept = row["unreal"]
        if dropped:
            out["unreal_dish"]["rows"] += 1
            out["unreal_dish"]["menus"] += dropped
        out["unreal_dish"]["kept"] += kept
        out["worker_rows"] += row["has_worker"]
        if row["generations"] is not None and row["generations"] >= 2:
            out["regenerated"] += 1
        if row["choice"] is not None:
            choice = out["catalog_choice"]
            choice["rows"] += row["choice"]["asked"]
            choice["picked"] += row["choice"]["picked"]
            choice["not_in_list"] += row["choice"]["not_in_list"]
            choice["schema_fallback"] += row["choice"]["schema_fallback"]
    if out["timed"]:
        out["avg_total_ms"] = round(total_ms / out["timed"], 1)
    return out


def _by_count(counter: dict) -> str:
    rows = sorted(counter.items(), key=lambda kv: (-kv[1], kv[0]))
    return " · ".join(f"{k} {v}" for k, v in rows) or "없음"


def render_summary(summary: dict) -> str:
    """`summarize` 결과를 사람이 읽는 글로."""
    rows = summary["rows"]
    traced = rows - summary["no_trace"] - summary["unreadable"]
    lines = [f"== 추천 {rows}건 요약 (실행 요약이 있는 것 {traced}건) =="]
    lines.append(f"상태: {_by_count(summary['status'])}")
    text = f"경로: {_by_count(summary['pipeline'])}"
    if summary["worker_fallback"]:
        text += f" (워커→fast 대체 {summary['worker_fallback']}건)"
    lines.append(text)
    avg = summary["avg_total_ms"]
    lines.append(f"평균 걸린 시간: {_secs(avg)}" + (f" ({summary['timed']}건)" if avg is not None else ""))
    fallback = summary["catalog_fallback"]
    text = f"실제 요리 목록으로 대신 만든 추천: {fallback['rows']}건"
    if fallback["rows"]:
        text += f" ({_by_count(fallback['by_reason'])})"
    lines.append(text)
    menus = summary["menus"]
    total = menus["in_catalog"] + menus["off_catalog"]
    text = f"돌려준 메뉴: 목록의 요리 {menus['in_catalog']} · 목록 밖 {menus['off_catalog']}"
    if total:
        text += f" (목록의 요리 {100 * menus['in_catalog'] / total:.0f}%, {menus['rows']}건)"
    lines.append(text)
    unreal = summary["unreal_dish"]
    text = f"없는 요리 이름으로 메뉴를 뺀 추천: {unreal['rows']}건 (메뉴 {unreal['menus']}개"
    lines.append(text + (f", 그대로 둔 메뉴 {unreal['kept']}개)" if unreal["kept"] else ")"))
    lines.append(
        f"다시 만든 추천(워커 생성 2회 이상): {summary['regenerated']}건"
        f" (워커 요약이 있는 것 {summary['worker_rows']}건)"
    )
    # Phase 265: 후보 선택(Phase 257)
    choice = summary["catalog_choice"]
    lines.append(
        f"후보 선택을 요청한 추천: {choice['rows']}건 (후보에서 고른 메뉴 {choice['picked']}개"
        f" · 후보 밖 메뉴 {choice['not_in_list']}개) · 고정 형식으로 부른 추천 {choice['schema_fallback']}건"
    )
    if choice["schema_fallback"] >= SCHEMA_FALLBACK_HINT_ROWS:
        lines.append(f"  → {SCHEMA_FALLBACK_HINT}")
    if summary["error_codes"]:
        lines.append(f"오류 코드: {_by_count(summary['error_codes'])}")
    if summary["no_trace"]:
        lines.append(f"실행 요약이 없는 추천: {summary['no_trace']}건")
    if summary["unreadable"]:
        lines.append(f"형식을 읽지 못한 행: {summary['unreadable']}건 (--json 으로 원문 확인)")
    return "\n".join(lines)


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
    parser.add_argument("--summary", action="store_true",
                        help="가져온 추천을 모아 본 요약만 표시(상태·경로·평균 시간·대신 만든 수·목록 비율 등)")
    parser.add_argument("--timeout", type=int, default=15, help="응답 대기 시간(초, 기본 15)")
    args = parser.parse_args(argv)

    try:
        if not 1 <= args.limit <= 50:
            raise RuntimeError("--limit 는 1~50 사이여야 합니다.")
        if args.id is not None and args.id < 1:
            raise RuntimeError("--id 는 1 이상의 정수여야 합니다.")
        if args.timeout < 1:
            raise RuntimeError("--timeout 은 1 이상이어야 합니다.")
        if args.summary and args.id is not None:
            raise RuntimeError("--summary 는 목록에만 쓸 수 있습니다 (--id 와 함께 쓸 수 없음).")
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
        if args.summary:
            # Phase 252: 가져온 행을 모아 센 요약만 보여준다(--json 이면 센 값 그대로)
            summary = summarize(items)
            if args.json:
                print(json.dumps(summary, ensure_ascii=False, indent=2))
            else:
                print(render_summary(summary))
                if args.failed_only:
                    print(f"-- 최근 {len(data)}건 중 실패·오류 {len(items)}건만 모았습니다")
            return 0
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
