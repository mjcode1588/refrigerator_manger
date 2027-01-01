"""scripts/fetch_menu_traces.py 단위 테스트 (Phase 242 운영자 조회 CLI).

로컬 가짜 HTTP 서버(127.0.0.1)만 쓴다 — 실제 서버로는 나가지 않는다.
`LOCAL_ENV_PATH` 는 없는 경로로 바꿔 실제 diagnostics_local/.env.local 을 읽지 않는다.
실행: python -m unittest discover -s scripts/tests -v
"""

import contextlib
import http.server
import importlib.util
import io
import json
import os
import pathlib
import shutil
import tempfile
import threading
import unittest
from unittest import mock

SCRIPTS = pathlib.Path(__file__).resolve().parents[1]

spec = importlib.util.spec_from_file_location("fetch_menu_traces", SCRIPTS / "fetch_menu_traces.py")
cli = importlib.util.module_from_spec(spec)
spec.loader.exec_module(cli)

KEY = "test-inbox-key-DO-NOT-PRINT-0123456789"

WORKER_TRACE = {
    "v": 1,
    "request_id": "req-abc123",
    "pipeline": "worker",
    "worker_fallback": None,
    "stages": [
        {"stage": "load_inventory", "ms": 40},
        {"stage": "worker_call", "ms": 18000},
        {"stage": "verify", "ms": 360},
    ],
    "total_ms": 18400,
    "inventory_total": 24,
    "inventory_sent": 24,
    "expired_excluded": 2,
    "selected_items": 0,
    "menus_generated": 5,
    "menus_returned": 3,
    "dropped": {"cap": 0, "verification": 1, "policy": 1},
    "llm_calls": 3,
    "search_calls": 1,
    "worker": {
        "nodes": [{"node": "build_context", "ms": 3}, {"node": "generate", "ms": 1200.5}],
        "total_ms": 1210,
        "route": {"tier": "standard", "decided_by": "rules", "limit": None},
        "rejections": {"non_fridge": 1},
    },
    "future_key": 7,
}
FALLBACK_TRACE = {
    "v": 1, "request_id": None, "pipeline": "fast",
    "worker_fallback": {"reason_code": "WORKER_TIMEOUT", "http_status": 504},
    "stages": [{"stage": "generate", "ms": 900}], "total_ms": 900,
    "inventory_total": 10, "inventory_sent": 8, "expired_excluded": 0, "selected_items": None,
    "menus_generated": None, "menus_returned": 0, "dropped": {"cap": 0, "verification": 0, "policy": 0},
    "llm_calls": 1, "search_calls": 0, "worker": None, "error_code": "AI_TIMEOUT",
}


def _item(rid, status="SUCCEEDED", trace=None, error_code=None, created="2026-12-25T13:10:00Z"):
    return {"id": rid, "household_id": 1, "status": status, "created_at": created,
            "model_name": "gemini-test", "error_code": error_code, "trace": trace}


ITEMS = [
    _item(123, trace=WORKER_TRACE),
    _item(122, status="FAILED", trace=FALLBACK_TRACE, error_code="AI_TIMEOUT"),
    _item(121, trace=None),
    _item(120, trace={"pipeline": "fast", "stages": "oops", "total_ms": "slow"}),
]


# ---- Phase 252: Phase 245~252 에서 생긴 키 (server/src/ai/trace.rs, 워커 menu_graph.build_trace) ----

def _base_trace(pipeline, total_ms, returned, generated, **extra):
    return {
        "v": 1, "request_id": None, "pipeline": pipeline, "worker_fallback": None, "stages": [],
        "total_ms": total_ms, "inventory_total": 12, "inventory_sent": 12, "expired_excluded": 0,
        "selected_items": 0, "menus_generated": generated, "menus_returned": returned,
        "dropped": {"cap": 0, "verification": 0, "policy": 0}, "llm_calls": 2, "search_calls": 1,
        "worker": None, **extra,
    }


# fast: 메뉴 0개 → 실제 요리 목록으로 대신 만듦(no_menu). `price_research_skipped` 는 Phase 263 에서 없어진
# 옛 키 — Phase 265 부터 표시하지 않지만 옛 기록에 남아 있어도 읽힌다("기타"로 보임)
NO_MENU_TRACE = _base_trace(
    "fast", 4000, 2, 3,
    price_research_skipped="search_reserve",
    catalog={"candidates": 12, "in_catalog": 2, "off_catalog": 0},
    catalog_fallback={"menus": 2, "reason": "no_menu"},
)
# fast: 모두 지어낸 이름 → 대신 만듦(all_unreal)
ALL_UNREAL_TRACE = _base_trace(
    "fast", 6000, 2, 3,
    unreal_dish={"dropped": 3, "kept": 0, "catalog_fallback": 2},
    catalog={"candidates": 12, "in_catalog": 2, "off_catalog": 0},
    catalog_fallback={"menus": 2, "reason": "all_unreal"},
)
# fast: 지어낸 메뉴 2개를 빼고 1개는 그대로 둠, 목록 밖 요리 1개
UNREAL_TRACE = _base_trace(
    "fast", 5000, 3, 5,
    unreal_dish={"dropped": 2, "kept": 1},
    catalog={"candidates": 9, "in_catalog": 2, "off_catalog": 1},
)
# 워커: 다시 만든 뒤 워커가 대신 만듦(Phase 252 워커 요약)
WORKER_FALLBACK_TRACE = _base_trace(
    "worker", 20000, 2, 2,
    catalog={"candidates": None, "in_catalog": 2, "off_catalog": 0},
    worker={
        "nodes": [{"node": "generate", "ms": 9000}, {"node": "generate", "ms": 8000}],
        "total_ms": 17500, "generations": 2, "menus": 2, "llm_calls": 4,
        "rejections": {"unreal_dish": 6},
        "dropped": {"avoid": 0, "cook_time": 0, "fridge_only": 0, "verification": 1, "unreal": 6},
        "price_lookup": {"requested": 0, "found": 0, "sources": {}},
        "fallback": {"regenerate_failed": False, "fallback_notice": False, "unreal_kept": 1,
                     "catalog_fallback": True, "catalog_fallback_reason": "no_menu",
                     "search_skipped": False},
        "catalog": {"candidates": 12, "in_catalog": 2, "off_catalog": 0},
        "route": {"tier": "deep", "decided_by": "rules"},
        "research": {"recipe_cache_hit": False, "searches": 1},
    },
)
# Phase 251 형식(사유 코드가 없던 때): 서버는 unreal_dish.catalog_fallback, 워커는 true 만
OLD_SERVER_TRACE = _base_trace(
    "fast", 3000, 2, 3, unreal_dish={"dropped": 3, "kept": 0, "catalog_fallback": 2})
OLD_WORKER_TRACE = _base_trace(
    "worker", 9000, 2, 2,
    worker={"generations": 1, "menus": 2, "fallback": {"catalog_fallback": True}})

# ---- Phase 265: Phase 257 후보 선택 키 (server/src/ai/trace.rs `catalog.picked`·`not_in_list`·`schema_fallback`) ----

# 응답 형식에 후보 선택 칸을 넣은 실행: 메뉴 3개 가운데 2개를 후보에서 고름
CHOICE_TRACE = _base_trace(
    "fast", 4000, 3, 3,
    catalog={"candidates": 10, "in_catalog": 2, "off_catalog": 1, "picked": 2, "not_in_list": 1})
# 업체가 그 형식을 거절해 고정 형식으로 다시 부른 실행
SCHEMA_FALLBACK_TRACE = _base_trace(
    "fast", 5000, 2, 2,
    catalog={"candidates": 10, "in_catalog": 1, "off_catalog": 1, "schema_fallback": True})
# 메뉴 없이 끝난 실행: `catalog` 에 `schema_fallback` 만 있다
SCHEMA_ONLY_TRACE = _base_trace(
    "fast", 2000, 0, None, catalog={"schema_fallback": True}, error_code="AI_PROVIDER_ERROR")
# 시간 초과 뒤 남은 호출만 고정 형식으로 부른 실행: 둘 다 있다
CHOICE_TIMEOUT_TRACE = _base_trace(
    "fast", 9000, 1, 1,
    catalog={"candidates": 8, "in_catalog": 1, "off_catalog": 0, "picked": 1, "not_in_list": 0,
             "schema_fallback": True})
# 워커 요약에만 후보 선택 키가 있는 실행
WORKER_CHOICE_TRACE = _base_trace(
    "worker", 15000, 2, 2,
    catalog={"candidates": None, "in_catalog": 2, "off_catalog": 0},
    worker={"generations": 1, "menus": 2,
            "catalog": {"candidates": 12, "in_catalog": 2, "off_catalog": 0, "picked": 1,
                        "not_in_list": 1, "schema_fallback": True}})
WORKER_SCHEMA_ONLY_TRACE = _base_trace(
    "worker", 8000, 2, 2, worker={"generations": 1, "menus": 2, "catalog": {"schema_fallback": True}})

P265_ITEMS = [
    _item(310, trace=CHOICE_TRACE),
    _item(309, trace=SCHEMA_FALLBACK_TRACE),
    _item(308, status="FAILED", trace=SCHEMA_ONLY_TRACE),
    _item(307, trace=CHOICE_TIMEOUT_TRACE),
    _item(306, trace=WORKER_CHOICE_TRACE),
    _item(305, trace=WORKER_SCHEMA_ONLY_TRACE),
    _item(304, trace=UNREAL_TRACE),
    "not-an-object",
]

P252_ITEMS = [
    _item(210, trace=NO_MENU_TRACE),
    _item(209, trace=ALL_UNREAL_TRACE),
    _item(208, trace=UNREAL_TRACE),
    _item(207, trace=WORKER_FALLBACK_TRACE),
    _item(206, trace=OLD_SERVER_TRACE),
    _item(205, trace=OLD_WORKER_TRACE),
    _item(204, status="FAILED", trace=FALLBACK_TRACE, error_code="AI_TIMEOUT"),
    _item(203, trace=None),
    _item(202, trace={"pipeline": "fast", "catalog": "oops"}),
    "not-an-object",
]


class _Handler(http.server.BaseHTTPRequestHandler):
    def do_GET(self):  # noqa: N802
        srv = self.server
        srv.requests.append((self.path, dict(self.headers)))
        status, body = srv.route(self.path, self.headers)
        data = body if isinstance(body, bytes) else json.dumps(body).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def log_message(self, *args):  # 테스트 출력 조용히
        pass


class FetchMenuTracesTest(unittest.TestCase):
    def setUp(self):
        self.tmp = pathlib.Path(tempfile.mkdtemp(prefix="menu_traces_"))
        self.addCleanup(shutil.rmtree, self.tmp, ignore_errors=True)
        self.server = http.server.HTTPServer(("127.0.0.1", 0), _Handler)
        self.server.requests = []
        self.server.route = self.route
        self.forced = None  # (status, body) 로 두면 모든 요청에 그 응답
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        self.addCleanup(self.server.server_close)
        self.addCleanup(self.server.shutdown)
        self.base = f"http://127.0.0.1:{self.server.server_address[1]}/api/v1"
        env = {k: v for k, v in os.environ.items() if not k.startswith("FRIDGE_")}
        env.update({"FRIDGE_INBOX_KEY": KEY, "FRIDGE_API_BASE_URL": self.base})
        for p in (
            mock.patch.dict(os.environ, env, clear=True),
            mock.patch.object(cli, "LOCAL_ENV_PATH", self.tmp / "none.env"),
        ):
            p.start()
            self.addCleanup(p.stop)

    def route(self, path, headers):
        if self.forced:
            return self.forced
        if headers.get("X-Inbox-Key") != KEY:
            return 401, {"detail": "nope"}
        prefix = "/api/v1/diagnostics/menu-recommendations/"
        if path.startswith(prefix + "traces?limit="):
            return 200, ITEMS[: int(path.rsplit("=", 1)[1])]
        if path.startswith(prefix) and path.endswith("/trace"):
            rid = int(path[len(prefix):].split("/")[0])
            found = [i for i in ITEMS if i["id"] == rid]
            return (200, found[0]) if found else (404, {"detail": "없음"})
        return 404, {"detail": "no route"}

    def run_cli(self, *argv):
        out, err = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            code = cli.main(list(argv))
        self.assertNotIn(KEY, out.getvalue())
        self.assertNotIn(KEY, err.getvalue())
        return code, out.getvalue(), err.getvalue()

    # ------------------------------------------------------------ 목록

    def test_list_renders_one_line_per_recommendation(self):
        code, out, err = self.run_cli()
        self.assertEqual(code, 0, err)
        lines = out.splitlines()
        self.assertEqual(len(lines), 4)
        # 13:10 UTC → 22:10 KST
        self.assertEqual(
            lines[0],
            "#123 2026-12-25 22:10 SUCCEEDED worker(standard) 18.4s menus 3/5 inv 24→24 llm 3 search 1",
        )
        self.assertEqual(
            lines[1],
            "#122 2026-12-25 22:10 FAILED fast←worker대체 0.9s menus 0/- inv 10→8 llm 1 search 0"
            " err=AI_TIMEOUT",
        )
        self.assertEqual(self.server.requests[0][0],
                         "/api/v1/diagnostics/menu-recommendations/traces?limit=20")
        self.assertEqual(self.server.requests[0][1].get("X-Inbox-Key"), KEY)

    def test_limit_is_sent_and_validated(self):
        code, out, _ = self.run_cli("--limit", "2")
        self.assertEqual(code, 0)
        self.assertEqual(len(out.splitlines()), 2)
        self.assertTrue(self.server.requests[-1][0].endswith("traces?limit=2"))
        sent = len(self.server.requests)
        for bad in ("0", "51", "-3"):
            code, out, err = self.run_cli("--limit", bad)
            self.assertEqual(code, 1)
            self.assertIn("--limit 는 1~50", err)
        self.assertEqual(len(self.server.requests), sent, "잘못된 limit 은 서버로 보내지 않는다")

    def test_trace_null_row(self):
        _, out, _ = self.run_cli()
        self.assertIn(
            "#121 2026-12-25 22:10 SUCCEEDED 기록 없음 — Phase 242 이전이거나 정리된 작업", out
        )
        code, out, _ = self.run_cli("--id", "121")
        self.assertEqual(code, 0)
        self.assertEqual(out.strip().splitlines(), [
            "#121 2026-12-25 22:10 SUCCEEDED 기록 없음 — Phase 242 이전이거나 정리된 작업"])

    def test_malformed_trace_prints_raw_json_and_keeps_going(self):
        code, out, err = self.run_cli("--stages")
        self.assertEqual(code, 0, err)
        row = [line for line in out.splitlines() if line.startswith("#120")]
        self.assertEqual(len(row), 1)
        self.assertIn("요약 형식을 읽지 못했습니다", row[0])
        self.assertIn('"stages": "oops"', row[0])
        self.assertIn("#123", out)

    def test_non_object_rows_and_odd_values_do_not_crash(self):
        weird = [
            "text", 5, None, {"id": 9},
            _item(8, trace={"stages": [{"ms": 5}], "worker": {"nodes": []}, "dropped": {}}),
            _item(7, trace={"stages": [{"stage": "a", "ms": 0}], "total_ms": 0}, created="bad"),
            _item(6, trace={"total_ms": True}),
        ]
        self.forced = (200, weird)
        code, out, err = self.run_cli("--stages")
        self.assertEqual(code, 0, err)
        self.assertNotIn("Traceback", out + err)
        for marker in ("#? ", "#9 ", "#8 ", "#7 ", "#6 "):
            self.assertIn(marker, out)

    def test_failed_only_filters_client_side(self):
        code, out, _ = self.run_cli("--failed-only")
        self.assertEqual(code, 0)
        lines = out.splitlines()
        self.assertTrue(lines[0].startswith("#122 "))
        self.assertEqual(lines[1], "-- 최근 4건 중 실패·오류 1건")
        self.assertEqual(len(lines), 2)
        # trace.error_code 만 있어도(상태는 성공) 걸러 보여준다
        self.forced = (200, [_item(1, trace={"error_code": "X_CODE"}), _item(2, trace={})])
        _, out, _ = self.run_cli("--failed-only")
        self.assertIn("#1 ", out)
        self.assertNotIn("#2 ", out)
        self.forced = (200, [_item(2, trace={})])
        _, out, _ = self.run_cli("--failed-only")
        self.assertIn("실패한 추천이 없습니다.", out)

    def test_empty_list(self):
        self.forced = (200, [])
        code, out, _ = self.run_cli()
        self.assertEqual(code, 0)
        self.assertIn("추천 기록이 없습니다.", out)

    # ------------------------------------------------------------ 하나

    def test_id_renders_stages_worker_nodes_and_codes(self):
        code, out, err = self.run_cli("--id", "123")
        self.assertEqual(code, 0, err)
        self.assertEqual(self.server.requests[-1][0],
                         "/api/v1/diagnostics/menu-recommendations/123/trace")
        lines = out.splitlines()
        self.assertTrue(lines[0].startswith("#123 2026-12-25 22:10 SUCCEEDED worker(standard) 18.4s"))
        stage_lines = [line for line in lines if line.lstrip().startswith(
            ("load_inventory", "worker_call", "verify"))]
        # 실행 순서 그대로, 가장 긴 단계가 막대 전체 폭
        self.assertEqual([line.split()[0] for line in stage_lines],
                         ["load_inventory", "worker_call", "verify"])
        self.assertIn("18,000ms", stage_lines[1])
        self.assertEqual(stage_lines[1].count("█"), cli.BAR_WIDTH)
        self.assertEqual(stage_lines[0].count("█"), 1)  # 아주 짧아도 한 칸
        self.assertIn("98%", stage_lines[1])
        self.assertIn("워커 노드별 시간 (합계 1.2s):", out)
        self.assertRegex(out, r"build_context\s+3ms")
        self.assertRegex(out, r"generate\s+1,200\.5ms")
        self.assertIn("워커 경로: tier=standard decided_by=rules limit=-", out)
        self.assertIn("워커 거절 사유: non_fridge 1", out)  # Phase 252: 아는 키가 됐다
        self.assertNotIn("워커 기타", out)
        self.assertIn("빠진 메뉴: 개수상한 0 검증 1 정책 1", out)
        self.assertIn("기한 지나 제외 2", out)
        self.assertIn("요청 id: req-abc123", out)
        self.assertIn('기타: {"future_key": 7}', out)  # 모르는 키도 버리지 않는다

    def test_id_shows_fallback_reason_and_error_code(self):
        code, out, _ = self.run_cli("--id", "122")
        self.assertEqual(code, 0)
        self.assertIn("워커→fast 대체 사유: WORKER_TIMEOUT (HTTP 504)", out)
        self.assertIn("오류 코드: AI_TIMEOUT", out)
        self.assertIn("요청 id: -", out)

    def test_stages_flag_adds_detail_to_list(self):
        _, plain, _ = self.run_cli()
        _, detailed, _ = self.run_cli("--stages")
        self.assertNotIn("단계별 시간", plain)
        self.assertEqual(detailed.count("단계별 시간:"), 2)

    # ------------------------------------------------------------ Phase 252: 새 키

    def test_summary_line_markers_for_new_trace_keys(self):
        self.forced = (200, P252_ITEMS)
        code, out, err = self.run_cli()
        self.assertEqual(code, 0, err)
        lines = {line.split()[0]: line for line in out.splitlines()}
        self.assertEqual(
            lines["#210"],
            "#210 2026-12-25 22:10 SUCCEEDED fast 4.0s menus 2/3 inv 12→12 llm 2 search 1"
            " cat 2/2 FALLBACK(no_menu)",
        )
        # Phase 265: 가격 검색 건너뜀 표시는 없앴다(옛 키가 있어도)
        self.assertNotIn("price-skip", out)
        self.assertTrue(lines["#209"].endswith(" cat 2/2 FALLBACK(all_unreal) unreal -3"))
        self.assertTrue(lines["#208"].endswith(" cat 2/3 unreal -2+1"), lines["#208"])
        self.assertNotIn("FALLBACK", lines["#208"])
        # 워커가 대신 만든 실행: 워커 요약의 사유·걸린 수·생성 횟수
        self.assertTrue(
            lines["#207"].endswith(" cat 2/2 FALLBACK(no_menu) unreal -6+1 gen 2"), lines["#207"])
        # 사유 코드가 없던 Phase 251 형식은 all_unreal 로 읽는다
        self.assertTrue(lines["#206"].endswith(" FALLBACK(all_unreal) unreal -3"), lines["#206"])
        self.assertTrue(lines["#205"].endswith(" FALLBACK(all_unreal)"), lines["#205"])
        self.assertNotIn("gen ", lines["#205"])
        # 표시가 없는 실행은 예전 줄 그대로, 형식이 어긋난 행은 원문
        self.assertTrue(lines["#204"].endswith("search 0 err=AI_TIMEOUT"))
        self.assertIn("요약 형식을 읽지 못했습니다", lines["#202"])
        self.assertIn("#? 요약 형식을 읽지 못했습니다", out)

    def test_detail_shows_new_server_keys(self):
        self.forced = (200, _item(210, trace=NO_MENU_TRACE))
        code, out, err = self.run_cli("--id", "210")
        self.assertEqual(code, 0, err)
        self.assertIn("  실제 요리 목록: 후보 12 · 돌려준 메뉴 중 목록의 요리 2 · 목록 밖 0", out)
        self.assertIn("  목록으로 대신 만듦: 2개 · 사유 no_menu (쓸 메뉴가 하나도 없었음", out)
        self.assertNotIn("없는 요리 이름:", out)
        # Phase 265: 없어진 옛 키는 따로 설명하지 않고 "기타"에 그대로 보여준다
        self.assertNotIn("가격 검색 건너뜀", out)
        self.assertIn('  기타: {"price_research_skipped": "search_reserve"}', out)

        self.forced = (200, _item(209, trace=ALL_UNREAL_TRACE))
        _, out, _ = self.run_cli("--id", "209")
        self.assertIn(
            "  없는 요리 이름: 뺀 메뉴 3 · 그대로 둔 메뉴 0 · 목록으로 대신 만든 메뉴 2", out)
        self.assertIn("  목록으로 대신 만듦: 2개 · 사유 all_unreal (모델이 낸 메뉴가 모두", out)
        self.assertNotIn("기타:", out)  # 새 키는 모두 아는 키다

        self.forced = (200, _item(208, trace=UNREAL_TRACE))
        _, out, _ = self.run_cli("--id", "208")
        self.assertIn("  없는 요리 이름: 뺀 메뉴 2 · 그대로 둔 메뉴 1\n", out)
        self.assertNotIn("목록으로 대신 만듦", out)

    def test_detail_shows_new_worker_keys(self):
        self.forced = (200, _item(207, trace=WORKER_FALLBACK_TRACE))
        code, out, err = self.run_cli("--id", "207")
        self.assertEqual(code, 0, err)
        self.assertIn("  실제 요리 목록: 후보 - · 돌려준 메뉴 중 목록의 요리 2 · 목록 밖 0", out)
        self.assertIn("  목록으로 대신 만듦: 워커가 사유 no_menu (", out)
        self.assertIn("  워커 실행: 생성 2 · 메뉴 2 · LLM 호출 4", out)
        self.assertIn("  워커 거절 사유: unreal_dish 6", out)
        self.assertIn(
            "  워커 빠진 메뉴: avoid 0 cook_time 0 fridge_only 0 verification 1 unreal 6", out)
        # 꺼진 표시는 빼고 켜진 것만
        self.assertIn(
            "  워커 대체·표시: unreal_kept=1 catalog_fallback catalog_fallback_reason=no_menu", out)
        self.assertNotIn("regenerate_failed", out)
        self.assertIn("  워커 요리 목록: 후보 12 · 목록의 요리 2 · 목록 밖 0", out)
        # 아직 따로 보여주지 않는 워커 키는 버리지 않고 그대로
        self.assertIn('워커 기타: {"price_lookup"', out)
        self.assertIn('"research"', out)

    def test_unknown_reason_and_odd_new_values_do_not_crash(self):
        odd = [
            _item(1, trace=_base_trace("fast", 1000, 1, 1,
                                       catalog_fallback={"menus": 1, "reason": "future_reason"})),
            _item(2, trace=_base_trace("fast", 1000, 1, 1, catalog_fallback={"menus": 1})),
            _item(3, trace=_base_trace("fast", 1000, 1, 1, catalog_fallback={"menus": 0,
                                                                              "reason": None})),
            _item(4, trace=_base_trace("fast", 1000, 1, 1, unreal_dish={"dropped": "many"})),
            _item(5, trace=_base_trace("fast", 1000, 1, 1, catalog={})),
            _item(6, trace=_base_trace("worker", 1000, 1, 1, worker={"fallback": "x"})),
            _item(7, trace=_base_trace("worker", 1000, 1, 1,
                                       worker={"generations": 3, "rejections": {},
                                               "fallback": {"catalog_fallback": False}})),
        ]
        self.forced = (200, odd)
        code, out, err = self.run_cli("--stages")
        self.assertEqual(code, 0, err)
        self.assertNotIn("Traceback", out + err)
        lines = {line.split()[0]: line for line in out.splitlines() if line.startswith("#")}
        self.assertTrue(lines["#1"].endswith(" FALLBACK(future_reason)"))
        self.assertTrue(lines["#2"].endswith(" FALLBACK(?)"))
        self.assertNotIn("FALLBACK", lines["#3"])
        self.assertIn("요약 형식을 읽지 못했습니다", lines["#4"])
        self.assertNotIn(" cat ", lines["#5"])
        self.assertIn("요약 형식을 읽지 못했습니다", lines["#6"])
        self.assertTrue(lines["#7"].endswith(" gen 3"))
        self.assertIn("  목록으로 대신 만듦: 1개 · 사유 future_reason\n", out)

    # ------------------------------------------------------------ Phase 265: 후보 선택(Phase 257) 키

    def test_catalog_choice_markers_and_detail(self):
        self.forced = (200, P265_ITEMS)
        code, out, err = self.run_cli()
        self.assertEqual(code, 0, err)
        lines = {line.split()[0]: line for line in out.splitlines()}
        self.assertTrue(lines["#310"].endswith(" cat 2/3 pick 2/3"), lines["#310"])
        # 형식을 거절당해 고정 형식으로 부른 실행: 선택 수는 없고 표시만
        self.assertTrue(lines["#309"].endswith(" cat 1/2 schema-fallback"), lines["#309"])
        self.assertNotIn("pick", lines["#309"])
        # 메뉴 없이 끝난 실행(catalog 에 schema_fallback 만 있음)
        self.assertTrue(lines["#308"].endswith(" schema-fallback err=AI_PROVIDER_ERROR"), lines["#308"])
        self.assertNotIn(" cat ", lines["#308"])
        # 시간 초과 뒤 남은 호출만 고정 형식: 선택 수와 표시가 같이 있다
        self.assertTrue(lines["#307"].endswith(" cat 1/1 pick 1/1 schema-fallback"), lines["#307"])
        # 워커 요약에만 있는 키도 읽는다
        self.assertTrue(lines["#306"].endswith(" cat 2/2 pick 1/2 schema-fallback"), lines["#306"])
        self.assertTrue(lines["#305"].endswith(" schema-fallback"), lines["#305"])
        # Phase 257 키가 없는 실행은 표시가 없다
        self.assertNotIn("pick", lines["#304"])
        self.assertNotIn("schema-fallback", lines["#304"])

        self.forced = (200, _item(310, trace=CHOICE_TRACE))
        _, out, _ = self.run_cli("--id", "310")
        self.assertIn("  실제 요리 목록: 후보 10 · 돌려준 메뉴 중 목록의 요리 2 · 목록 밖 1\n", out)
        self.assertIn("  후보 선택: 후보에서 고른 메뉴 2 · 후보 밖 메뉴 1\n", out)
        self.assertNotIn("기타:", out)

        self.forced = (200, _item(308, status="FAILED", trace=SCHEMA_ONLY_TRACE))
        _, out, _ = self.run_cli("--id", "308")
        self.assertIn("  후보 선택: 형식을 거절당해(또는 시간 초과) 고정 형식으로 부름\n", out)
        self.assertNotIn("실제 요리 목록:", out)

        self.forced = (200, _item(307, trace=CHOICE_TIMEOUT_TRACE))
        _, out, _ = self.run_cli("--id", "307")
        self.assertIn(
            "  후보 선택: 후보에서 고른 메뉴 1 · 후보 밖 메뉴 0 · 형식을 거절당해(또는 시간 초과) 고정 형식으로 부름",
            out)

        self.forced = (200, _item(306, trace=WORKER_CHOICE_TRACE))
        _, out, _ = self.run_cli("--id", "306")
        self.assertIn("  후보 선택: 후보에서 고른 메뉴 1 · 후보 밖 메뉴 1 · 형식을", out)
        self.assertIn("  워커 요리 목록: 후보 12 · 목록의 요리 2 · 목록 밖 0", out)

    def test_catalog_choice_summary_and_hint(self):
        self.forced = (200, P265_ITEMS)
        code, out, err = self.run_cli("--summary")
        self.assertEqual(code, 0, err)
        lines = out.splitlines()
        at = lines.index(
            "후보 선택을 요청한 추천: 3건 (후보에서 고른 메뉴 4개 · 후보 밖 메뉴 2개) · 고정 형식으로 부른 추천 5건")
        self.assertEqual(
            lines[at + 1],
            "  → AI 업체가 후보 선택 형식을 거부하고 있을 수 있어요 — AI_CATALOG_CHOICE_ENABLED=false 를 검토하세요",
        )
        self.assertNotIn("가격 검색", out)
        self.assertIn("형식을 읽지 못한 행: 1건", out)

        code, out, _ = self.run_cli("--summary", "--json")
        self.assertEqual(code, 0)
        data = json.loads(out)
        self.assertEqual(data["catalog_choice"],
                         {"rows": 3, "picked": 4, "not_in_list": 2, "schema_fallback": 5})
        self.assertEqual(data["unreadable"], 1)

        # 고정 형식으로 부른 추천이 3건 미만이면 안내가 없다
        self.forced = (200, [_item(310, trace=CHOICE_TRACE), _item(309, trace=SCHEMA_FALLBACK_TRACE),
                             _item(308, status="FAILED", trace=SCHEMA_ONLY_TRACE)])
        _, out, _ = self.run_cli("--summary")
        self.assertIn(
            "후보 선택을 요청한 추천: 1건 (후보에서 고른 메뉴 2개 · 후보 밖 메뉴 1개) · 고정 형식으로 부른 추천 2건",
            out)
        self.assertNotIn("AI_CATALOG_CHOICE_ENABLED", out)

    def test_old_and_unknown_trace_keys_are_tolerated(self):
        rows = [
            # Phase 263 에서 없어진 키·앞으로 생길 키·모르는 catalog 키
            _item(1, trace=_base_trace("fast", 1000, 1, 1, price_research_skipped="search_reserve",
                                       future_key={"a": 1},
                                       catalog={"candidates": 3, "in_catalog": 1, "off_catalog": 0,
                                                "future": 7})),
            # 값의 형식이 다른 Phase 257 키: 읽지 못한 행으로(원문) — 다른 행은 그대로
            _item(2, trace=_base_trace("fast", 1000, 1, 1, catalog={"picked": "two"})),
            # schema_fallback 이 true 가 아니면 표시하지 않는다
            _item(3, trace=_base_trace("fast", 1000, 1, 1,
                                       catalog={"in_catalog": 1, "off_catalog": 0,
                                                "schema_fallback": False, "picked": None})),
        ]
        self.forced = (200, rows)
        code, out, err = self.run_cli("--stages")
        self.assertEqual(code, 0, err)
        self.assertNotIn("Traceback", out + err)
        lines = {line.split()[0]: line for line in out.splitlines() if line.startswith("#")}
        self.assertTrue(lines["#1"].endswith(" cat 1/1"), lines["#1"])
        self.assertIn('"future_key": {"a": 1}', out)
        self.assertIn('"price_research_skipped": "search_reserve"', out)
        self.assertIn("요약 형식을 읽지 못했습니다", lines["#2"])
        self.assertTrue(lines["#3"].endswith(" cat 1/1"), lines["#3"])
        self.assertNotIn("후보 선택:", out)
        code, out, _ = self.run_cli("--summary")
        self.assertEqual(code, 0)
        self.assertIn("후보 선택을 요청한 추천: 0건", out)
        self.assertIn("형식을 읽지 못한 행: 1건", out)

    # ------------------------------------------------------------ Phase 252: --summary

    def test_summary_aggregates_fetched_rows(self):
        self.forced = (200, P252_ITEMS)
        code, out, err = self.run_cli("--summary", "--limit", "50")
        self.assertEqual(code, 0, err)
        self.assertTrue(self.server.requests[-1][0].endswith("traces?limit=50"))
        self.assertEqual(out.splitlines(), [
            "== 추천 10건 요약 (실행 요약이 있는 것 7건) ==",
            "상태: SUCCEEDED 7 · FAILED 1",
            "경로: fast 5 · worker 2 (워커→fast 대체 1건)",
            # (4000+6000+5000+20000+3000+9000+900) / 7
            "평균 걸린 시간: 6.8s (7건)",
            "실제 요리 목록으로 대신 만든 추천: 5건 (all_unreal 3 · no_menu 2)",
            "돌려준 메뉴: 목록의 요리 8 · 목록 밖 1 (목록의 요리 89%, 4건)",
            "없는 요리 이름으로 메뉴를 뺀 추천: 4건 (메뉴 14개, 그대로 둔 메뉴 2개)",
            "다시 만든 추천(워커 생성 2회 이상): 1건 (워커 요약이 있는 것 2건)",
            "후보 선택을 요청한 추천: 0건 (후보에서 고른 메뉴 0개 · 후보 밖 메뉴 0개) · 고정 형식으로 부른 추천 0건",
            "오류 코드: AI_TIMEOUT 1",
            "실행 요약이 없는 추천: 1건",
            "형식을 읽지 못한 행: 2건 (--json 으로 원문 확인)",
        ])
        self.assertNotIn("#210", out)  # 요약만 보여준다

    def test_summary_json_and_failed_only(self):
        self.forced = (200, P252_ITEMS)
        code, out, err = self.run_cli("--summary", "--json")
        self.assertEqual(code, 0, err)
        data = json.loads(out)
        self.assertEqual(data["rows"], 10)
        self.assertEqual(data["status"], {"SUCCEEDED": 7, "FAILED": 1})
        self.assertEqual(data["pipeline"], {"fast": 5, "worker": 2})
        self.assertEqual(data["catalog_fallback"],
                         {"rows": 5, "by_reason": {"no_menu": 2, "all_unreal": 3}})
        self.assertEqual(data["menus"], {"in_catalog": 8, "off_catalog": 1, "rows": 4})
        self.assertEqual(data["unreal_dish"], {"rows": 4, "menus": 14, "kept": 2})
        self.assertEqual((data["regenerated"], data["worker_rows"]), (1, 2))
        self.assertNotIn("price_research_skipped", data)
        self.assertEqual(data["catalog_choice"],
                         {"rows": 0, "picked": 0, "not_in_list": 0, "schema_fallback": 0})
        self.assertEqual((data["no_trace"], data["unreadable"]), (1, 2))
        self.assertEqual(data["avg_total_ms"], 6842.9)

        code, out, _ = self.run_cli("--summary", "--failed-only")
        self.assertEqual(code, 0)
        lines = out.splitlines()
        # 읽지 못한 행(문자열)은 숨기지 않으므로 실패 쪽에 든다
        self.assertEqual(lines[0], "== 추천 2건 요약 (실행 요약이 있는 것 1건) ==")
        self.assertIn("상태: FAILED 1", lines)
        self.assertIn("실제 요리 목록으로 대신 만든 추천: 0건", lines)
        self.assertEqual(lines[-1], "-- 최근 10건 중 실패·오류 2건만 모았습니다")

    def test_summary_of_empty_and_old_rows(self):
        self.forced = (200, [])
        code, out, err = self.run_cli("--summary")
        self.assertEqual(code, 0, err)
        self.assertIn("== 추천 0건 요약 (실행 요약이 있는 것 0건) ==", out)
        self.assertIn("상태: 없음", out)
        self.assertIn("평균 걸린 시간: -", out)
        self.assertIn("돌려준 메뉴: 목록의 요리 0 · 목록 밖 0\n", out)
        # Phase 245 이전 형식(새 키가 하나도 없음)도 그대로 센다
        self.forced = None
        code, out, err = self.run_cli("--summary")
        self.assertEqual(code, 0, err)
        self.assertIn("== 추천 4건 요약 (실행 요약이 있는 것 2건) ==", out)
        self.assertIn("경로: fast 1 · worker 1 (워커→fast 대체 1건)", out)
        self.assertIn("평균 걸린 시간: 9.7s (2건)", out)
        self.assertIn("실제 요리 목록으로 대신 만든 추천: 0건", out)
        self.assertIn("형식을 읽지 못한 행: 1건", out)

    def test_summary_cannot_be_combined_with_id(self):
        sent = len(self.server.requests)
        code, out, err = self.run_cli("--summary", "--id", "123")
        self.assertEqual(code, 1)
        self.assertIn("--summary 는 목록에만", err)
        self.assertEqual(len(self.server.requests), sent)

    # ------------------------------------------------------------ JSON

    def test_json_passthrough(self):
        code, out, _ = self.run_cli("--json")
        self.assertEqual(code, 0)
        self.assertEqual(json.loads(out), ITEMS)
        code, out, _ = self.run_cli("--id", "123", "--json")
        self.assertEqual(json.loads(out), ITEMS[0])
        code, out, _ = self.run_cli("--json", "--failed-only")
        self.assertEqual(json.loads(out), [ITEMS[1]])

    # ------------------------------------------------------------ 오류

    def test_401_message_has_no_key_and_no_server_body(self):
        with mock.patch.dict(os.environ, {"FRIDGE_INBOX_KEY": "wrong-key-SECRET-xyz"}):
            out, err = io.StringIO(), io.StringIO()
            with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
                code = cli.main([])
        self.assertEqual(code, 1)
        self.assertEqual(out.getvalue(), "")
        self.assertIn("[ERROR] 인증 실패(401)", err.getvalue())
        self.assertNotIn("wrong-key-SECRET-xyz", err.getvalue())
        self.assertNotIn("X-Inbox-Key", err.getvalue())
        self.assertNotIn("nope", err.getvalue())

    def test_http_error_messages(self):
        for status, expect in ((403, "권한 없음(403)"), (404, "찾을 수 없음(404)"),
                               (429, "요청이 너무 많습니다(429)"), (500, "서버 오류(500)"),
                               (503, "서버 오류(503)"), (418, "HTTP 418")):
            self.forced = (status, {"detail": "LEAKY-BODY"})
            code, out, err = self.run_cli("--id", "5")
            self.assertEqual(code, 1, status)
            self.assertIn(expect, err)
            self.assertNotIn("LEAKY-BODY", err)

    def test_redirect_is_not_followed(self):
        class _Redirect(_Handler):
            def do_GET(self):  # noqa: N802
                self.server.requests.append((self.path, dict(self.headers)))
                self.send_response(302)
                self.send_header("Location", f"{self.server.target}/stolen")
                self.send_header("Content-Length", "0")
                self.end_headers()

        redirecting = http.server.HTTPServer(("127.0.0.1", 0), _Redirect)
        redirecting.requests = []
        redirecting.target = self.base
        threading.Thread(target=redirecting.serve_forever, daemon=True).start()
        self.addCleanup(redirecting.server_close)
        self.addCleanup(redirecting.shutdown)
        code, _, err = self.run_cli(
            "--base-url", f"http://127.0.0.1:{redirecting.server_address[1]}/api/v1")
        self.assertEqual(code, 1)
        self.assertIn("다른 주소로 넘기려", err)
        self.assertEqual(self.server.requests, [], "키를 든 채 리다이렉트를 따라가지 않는다")

    def test_non_json_and_non_list_responses(self):
        self.forced = (200, b"<html>caddy</html>")
        code, _, err = self.run_cli()
        self.assertEqual(code, 1)
        self.assertIn("JSON 이 아닙니다", err)
        self.forced = (200, {"detail": "x"})
        code, _, err = self.run_cli()
        self.assertEqual(code, 1)
        self.assertIn("예상치 못한 응답 형식", err)

    def test_connection_failure(self):
        closed = http.server.HTTPServer(("127.0.0.1", 0), _Handler)
        port = closed.server_address[1]
        closed.server_close()
        code, _, err = self.run_cli("--base-url", f"http://127.0.0.1:{port}/api/v1")
        self.assertEqual(code, 1)
        self.assertIn("네트워크 연결 실패", err)

    def test_missing_key_and_plain_http_are_refused_before_any_request(self):
        with mock.patch.dict(os.environ, {"FRIDGE_INBOX_KEY": ""}):
            code, _, err = self.run_cli()
        self.assertEqual(code, 1)
        self.assertIn("FRIDGE_INBOX_KEY 가 필요합니다", err)
        code, _, err = self.run_cli("--base-url", "http://example.invalid/api/v1")
        self.assertEqual(code, 1)
        self.assertIn("https 주소여야", err)
        code, _, err = self.run_cli("--id", "0")
        self.assertEqual(code, 1)
        self.assertEqual(self.server.requests, [])

    def test_key_and_base_url_from_local_env_file(self):
        env_file = self.tmp / ".env.local"
        env_file.write_text(
            f'# comment\nFRIDGE_API_BASE_URL={self.base}\nFRIDGE_INBOX_KEY="{KEY}"\n', encoding="utf-8")
        clean = {k: v for k, v in os.environ.items() if not k.startswith("FRIDGE_")}
        with mock.patch.dict(os.environ, clean, clear=True), \
                mock.patch.object(cli, "LOCAL_ENV_PATH", env_file):
            code, out, err = self.run_cli("--limit", "1")
        self.assertEqual(code, 0, err)
        self.assertIn("#123", out)

    def test_access_token_fallback(self):
        self.forced = (200, [])
        with mock.patch.dict(os.environ, {"FRIDGE_INBOX_KEY": "", "FRIDGE_ACCESS_TOKEN": "tok-abc"}):
            code, _, _ = self.run_cli()
        self.assertEqual(code, 0)
        self.assertEqual(self.server.requests[-1][1].get("Authorization"), "Bearer tok-abc")
        self.assertNotIn("X-Inbox-Key", self.server.requests[-1][1])


if __name__ == "__main__":
    unittest.main()
