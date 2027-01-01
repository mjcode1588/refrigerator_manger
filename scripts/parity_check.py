#!/usr/bin/env python3
"""FastAPI(legacy) ↔ Rust(server/) 응답 동등성(differential) 검사 하네스.

두 서버를 각자 새 PostgreSQL DB 로 띄운 뒤 동일한 시나리오를 순서대로 재생하고,
각 단계의 상태 코드와 JSON 본문을 정규화(id → 생성 순서 라벨, 토큰/시각/request_id/
생성 코드·키·uuid 마스킹)해서 비교한다. 422 응답은 상태 코드만 비교한다.

사용법 (저장소 루트 기준):
    cd legacy/fastapi-server && uv run python ../../scripts/parity_check.py [옵션]

옵션:
    --build          Rust 서버를 `cargo build --release` 후 실행 (기본: 이미 빌드된 바이너리 사용,
                     없으면 빌드)
    --rust-bin PATH  사용할 Rust 바이너리 경로
    --keep           종료 시 DB/임시 디렉터리/프로세스를 정리하지 않음 (디버깅용)
    --only REGEX     이름이 REGEX 에 맞는 단계만 출력 (실행은 전체)
    -v, --verbose    모든 단계 결과 출력

필요 환경: PostgreSQL 16 (localhost:5432, user postgres, trust 인증), legacy venv(httpx, psycopg, PyJWT).
"""

from __future__ import annotations

import argparse
import base64
import datetime as dt
import hashlib
import json
import os
import re
import secrets
import shutil
import signal
import subprocess
import sys
import tempfile
import time
import traceback
from collections.abc import Callable
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any
from zoneinfo import ZoneInfo

import httpx
import jwt
import psycopg

REPO = Path(__file__).resolve().parents[1]
PY_DIR = REPO / "legacy" / "fastapi-server"
RS_DIR = REPO / "server"
PG_ADMIN = "postgresql://postgres@localhost:5432/postgres"
PY_PORT = 8901
RS_PORT = 8902
API = "/api/v1"
JWT_SECRET = "parity-check-secret-0123456789abcdef0123456789"
INBOX_KEY = "parity-inbox-key-0123456789abcdef"
REG_CODE = "testcode-1234"
KST = ZoneInfo("Asia/Seoul")

# 1x1 lossless WebP
WEBP = base64.b64decode("UklGRhoAAABXRUJQVlA4TA0AAAAvAAAAEAcQERGIiP4HAA==")


# ---------------------------------------------------------------------------
# 서버 프로세스 / DB
# ---------------------------------------------------------------------------


@dataclass
class Server:
    name: str
    base: str
    db: str
    db_url_sqla: str
    media_dir: Path
    proc: subprocess.Popen | None = None
    log_path: Path | None = None
    client: httpx.Client | None = None
    ctx: dict[str, Any] = field(default_factory=dict)
    idmap: dict[str, dict[Any, int]] = field(default_factory=dict)
    strmap: dict[str, dict[str, int]] = field(default_factory=dict)

    def label(self, kind: str, value: Any) -> str:
        m = self.idmap.setdefault(kind, {})
        if value not in m:
            m[value] = len(m) + 1
        return f"<{kind}#{m[value]}>"

    def slabel(self, kind: str, value: str) -> str:
        m = self.strmap.setdefault(kind, {})
        if value not in m:
            m[value] = len(m) + 1
        return f"<{kind}#{m[value]}>"

    def sql(self, statement: str, params: tuple = ()) -> list[tuple]:
        with psycopg.connect(f"postgresql://postgres@localhost:5432/{self.db}", autocommit=True) as c:
            cur = c.execute(statement, params)
            return cur.fetchall() if cur.description else []


def admin_sql(statement: str) -> None:
    with psycopg.connect(PG_ADMIN, autocommit=True) as c:
        c.execute(statement)


def common_env(releases_dir: Path, media_dir: Path) -> dict[str, str]:
    env = {k: v for k, v in os.environ.items() if not k.startswith(("VIRTUAL_ENV",))}
    env.update(
        {
            "APP_ENV": "local",
            "JWT_SECRET_KEY": JWT_SECRET,
            "ALLOW_DEV_LOGIN": "true",
            "FAMILY_REGISTRATION_CODE": REG_CODE,
            "MAX_REGISTERED_USERS": "2",
            "AUTH_MAX_FAILED_ATTEMPTS": "3",
            "AUTH_LOCKOUT_MINUTES": "15",
            "MEDIA_STORAGE_DIR": str(media_dir),
            "RELEASES_DIR": str(releases_dir),
            "AI_MENU_MODE": "stub",
            "MIN_ANDROID_VERSION_CODE": "3",
            "MAINTENANCE_MESSAGE": "점검 예정",
            "RATE_LIMIT_ENABLED": "true",
            "RATE_LIMIT_AUTH_PER_MINUTE": "1000",
            "RATE_LIMIT_JOIN_PER_MINUTE": "1000",
            "RATE_LIMIT_MEDIA_UPLOAD_PER_MINUTE": "1000",
            "RATE_LIMIT_DIAGNOSTIC_REPORT_PER_MINUTE": "40",
            "RATE_LIMIT_INBOX_PER_MINUTE": "1000",
            "RATE_LIMIT_RELEASE_DOWNLOAD_PER_MINUTE": "1000",
            "DIAGNOSTIC_REPORT_MAX_CHARS": "200",
            "INBOX_READ_KEY": INBOX_KEY,
            "INBOX_ADMIN_USERNAMES": "",
            "MEDIA_CLEANUP_ENABLED": "false",
            "OPENAI_API_KEY": "",
            "GEMINI_API_KEY": "",
            # Phase 265: `DAISO_MCP_ENABLED` 는 뺐다(가격 정보와 함께 없어진 설정)
            "RUST_LOG": "info,sqlx=warn",
        }
    )
    return env


def wait_healthy(srv: Server, timeout: float = 180.0) -> None:
    deadline = time.time() + timeout
    last = ""
    while time.time() < deadline:
        if srv.proc is not None and srv.proc.poll() is not None:
            raise RuntimeError(f"{srv.name} exited early (code {srv.proc.returncode}); see {srv.log_path}")
        try:
            r = httpx.get(srv.base + API + "/health", timeout=2)
            if r.status_code == 200:
                return
            last = f"{r.status_code} {r.text[:200]}"
        except httpx.HTTPError as e:
            last = str(e)
        time.sleep(0.5)
    raise RuntimeError(f"{srv.name} not healthy: {last}; see {srv.log_path}")


def find_rust_bin(args: argparse.Namespace) -> Path:
    if args.rust_bin:
        return Path(args.rust_bin)
    rel = RS_DIR / "target" / "release" / "fridge-server"
    dbg = RS_DIR / "target" / "debug" / "fridge-server"
    if args.build or not (rel.exists() or dbg.exists()):
        print("[setup] cargo build --release ...", flush=True)
        subprocess.run(["cargo", "build", "--release"], cwd=RS_DIR, check=True)
        return rel
    if rel.exists() and dbg.exists():
        return rel if rel.stat().st_mtime >= dbg.stat().st_mtime else dbg
    return rel if rel.exists() else dbg


# ---------------------------------------------------------------------------
# 정규화
# ---------------------------------------------------------------------------

TS_RE = re.compile(r"^\d{4}-\d{2}-\d{2}[T ]\d{2}:\d{2}:\d{2}(\.\d+)?(Z|[+-]\d{2}:?\d{2})?$")
MEDIA_KEY_RE = re.compile(r"households/(\d+)/items/(\d{8})/([0-9a-f]{32})_(detail|thumb)\.webp")
CUSTOM_RE = re.compile(r"CUSTOM_[0-9A-F]{8}")

ID_KEYS = {
    "household_id": "household",
    "location_id": "location",
    "parent_id": "location",
    "user_id": "user",
    "actor_user_id": "user",
    "created_by": "user",
    "purchased_by": "user",
    "target_user_id": "user",
    "shopping_item_id": "shopping",
    "next_cursor": "activity",
    "created_item_ids": "item",
    "matched_item_id": "item",
}
ENTITY_KIND = {
    "ITEM": "item",
    "LOCATION": "location",
    "CATEGORY": "category",
    "MEMBER": "user",
    "SHOPPING_ITEM": "shopping",
}
MASK_KEYS = {"access_token", "refresh_token", "request_id"}


def norm_str(s: str, srv: Server) -> str:
    m = TS_RE.match(s)
    if m:
        tz = m.group(2) or "naive"
        return f"<ts{tz if tz in ('Z', 'naive') else '+off'}>"

    def mk(m: re.Match[str]) -> str:
        return (
            f"households/{srv.label('household', int(m.group(1)))}/items/<date>/"
            f"{srv.slabel('uuid', m.group(3))}_{m.group(4)}.webp"
        )

    s = MEDIA_KEY_RE.sub(mk, s)
    s = CUSTOM_RE.sub(lambda m: srv.slabel("custom", m.group(0)), s)
    return s


def norm_id(v: Any, kind: str, srv: Server) -> Any:
    if isinstance(v, bool) or v is None:
        return v
    if isinstance(v, int):
        return srv.label(kind, v)
    if isinstance(v, list):
        return [norm_id(x, kind, srv) for x in v]
    return v


def norm(v: Any, kind: str, srv: Server) -> Any:
    if isinstance(v, dict):
        out: dict[str, Any] = {}
        for k, val in v.items():
            if k in MASK_KEYS and isinstance(val, str):
                out[k] = "<masked>"
            elif k == "id":
                out[k] = norm_id(val, kind, srv)
            elif k in ID_KEYS:
                out[k] = norm_id(val, ID_KEYS[k], srv)
            elif k == "entity_id":
                ek = ENTITY_KIND.get(str(v.get("entity_type")), "entity")
                if v.get("action_type") == "CLEARED":
                    ek = "household"
                out[k] = norm_id(val, ek, srv)
            elif k == "code" and kind.endswith("invite") and isinstance(val, str):
                out[k] = "<invite-code>"
            elif k == "households":
                out[k] = norm(val, "household", srv)
            elif k == "user":
                out[k] = norm(val, "user", srv)
            elif k == "items" and kind.endswith("activities"):
                out[k] = norm(val, "activity", srv)
            else:
                out[k] = norm(val, kind, srv)
        return out
    if isinstance(v, list):
        return [norm(x, kind, srv) for x in v]
    if isinstance(v, str):
        return norm_str(v, srv)
    return v


# ---------------------------------------------------------------------------
# 단계 실행 / 비교
# ---------------------------------------------------------------------------

Ctx = dict[str, Any]
Val = Any  # 값 또는 ctx → 값 함수


def resolve(v: Val, c: Ctx) -> Any:
    if callable(v):
        return v(c)
    if isinstance(v, str) and "{" in v:
        return v.format(**c)
    return v


@dataclass
class Result:
    status: int
    headers: httpx.Headers
    body: Any
    raw: bytes
    is_json: bool


@dataclass
class StepRecord:
    idx: int
    name: str
    ok: bool
    py: Result | None
    rs: Result | None
    py_norm: Any = None
    rs_norm: Any = None
    note: str = ""


class Runner:
    def __init__(self, py: Server, rs: Server, args: argparse.Namespace) -> None:
        self.py = py
        self.rs = rs
        self.args = args
        self.records: list[StepRecord] = []

    @property
    def servers(self) -> tuple[Server, Server]:
        return (self.py, self.rs)

    def _send(
        self,
        srv: Server,
        method: str,
        path: Val,
        token: Val,
        json_body: Val,
        content: Val,
        headers: dict[str, Val] | None,
        params: Val,
    ) -> Result:
        c = srv.ctx
        url = resolve(path, c)
        if not url.startswith("/api") and not url.startswith("http") and not url.startswith("/"):
            url = API + "/" + url
        elif not url.startswith(("/api", "http")):
            url = API + url
        hdrs: dict[str, str] = {}
        tok = resolve(token, c) if token is not None else None
        if tok:
            hdrs["Authorization"] = tok if tok.lower().startswith(("bearer", "basic")) or tok.startswith(" ") else f"Bearer {tok}"
        for k, v in (headers or {}).items():
            hdrs[k] = resolve(v, c)
        kwargs: dict[str, Any] = {"headers": hdrs}
        if json_body is not None:
            kwargs["content"] = json.dumps(resolve(json_body, c), ensure_ascii=False).encode()
            hdrs.setdefault("Content-Type", "application/json")
        elif content is not None:
            kwargs["content"] = resolve(content, c)
        if params is not None:
            kwargs["params"] = resolve(params, c)
        assert srv.client is not None
        r = srv.client.request(method, url, **kwargs)
        raw = r.content
        ctype = r.headers.get("content-type", "")
        body: Any = None
        is_json = False
        if "json" in ctype:
            try:
                body = json.loads(raw) if raw else None
                is_json = True
            except ValueError:
                body = raw.decode(errors="replace")
        else:
            body = raw
        return Result(r.status_code, r.headers, body, raw, is_json)

    def step(
        self,
        name: str,
        method: str,
        path: Val,
        *,
        token: Val = None,
        json: Val = None,
        content: Val = None,
        headers: dict[str, Val] | None = None,
        params: Val = None,
        kind: str = "obj",
        save: Callable[[Ctx, Any, Result], None] | None = None,
        compare: str = "auto",
        ignore: tuple[str, ...] = (),
        expect: int | None = None,
        cmp_headers: tuple[str, ...] = (),
    ) -> tuple[Result, Result]:
        results: list[Result] = []
        for srv in self.servers:
            try:
                res = self._send(srv, method, path, token, json, content, headers, params)
            except Exception as e:  # noqa: BLE001
                res = Result(-1, httpx.Headers(), f"EXCEPTION {type(e).__name__}: {e}", b"", False)
            results.append(res)
            if save is not None and res.status != -1 and 200 <= res.status < 300:
                try:
                    save(srv.ctx, res.body, res)
                except Exception as e:  # noqa: BLE001
                    print(f"  [save error on {srv.name} in {name!r}] {e}")
        py_r, rs_r = results
        rec = StepRecord(len(self.records) + 1, name, True, py_r, rs_r)
        notes: list[str] = []
        if py_r.status != rs_r.status:
            rec.ok = False
            notes.append(f"status {py_r.status} != {rs_r.status}")
        mode = compare
        if mode == "auto":
            if py_r.status == 422 and not (isinstance(py_r.body, dict) and "error" in py_r.body):
                mode = "status"
            elif py_r.is_json or rs_r.is_json:
                mode = "json"
            else:
                mode = "bytes"
        if mode == "json":
            pn = norm(_strip(py_r.body, ignore), kind, self.py) if py_r.is_json else py_r.body
            rn = norm(_strip(rs_r.body, ignore), kind, self.rs) if rs_r.is_json else rs_r.body
            rec.py_norm, rec.rs_norm = pn, rn
            if pn != rn:
                rec.ok = False
                notes.append("body differs")
        elif mode == "bytes":
            ph = hashlib.sha256(py_r.raw).hexdigest()[:16]
            rh = hashlib.sha256(rs_r.raw).hexdigest()[:16]
            pct = py_r.headers.get("content-type", "")
            rct = rs_r.headers.get("content-type", "")
            rec.py_norm = {"sha": ph, "len": len(py_r.raw), "content-type": pct}
            rec.rs_norm = {"sha": rh, "len": len(rs_r.raw), "content-type": rct}
            if ph != rh or pct != rct:
                rec.ok = False
                notes.append("bytes/content-type differ")
        for h in cmp_headers:
            pv, rv = py_r.headers.get(h), rs_r.headers.get(h)
            if pv != rv:
                rec.ok = False
                notes.append(f"header {h}: {pv!r} != {rv!r}")
        if expect is not None and py_r.status != expect:
            notes.append(f"(python returned {py_r.status}, scenario expected {expect})")
        rec.note = "; ".join(notes)
        self.records.append(rec)
        if self.args.verbose or not rec.ok:
            if not self.args.only or re.search(self.args.only, name):
                self._print(rec)
        return py_r, rs_r

    def both(self, fn: Callable[[Server], None]) -> None:
        for srv in self.servers:
            fn(srv)

    def _print(self, rec: StepRecord) -> None:
        tag = "OK  " if rec.ok else "DIFF"
        assert rec.py is not None and rec.rs is not None
        print(f"[{tag}] #{rec.idx:03d} {rec.name}  (py={rec.py.status} rs={rec.rs.status}) {rec.note}")
        if not rec.ok:
            pv = rec.py_norm if rec.py_norm is not None else rec.py.body
            rv = rec.rs_norm if rec.rs_norm is not None else rec.rs.body
            diffs = list(_diff(pv, rv, "$"))
            if rec.py.status == rec.rs.status and diffs and len(_short(pv, 10**9)) > 600:
                for line in diffs[:12]:
                    print("    " + line)
                if len(diffs) > 12:
                    print(f"    ... {len(diffs) - 12} more differing path(s)")
            else:
                print("    python:", _short(pv))
                print("    rust  :", _short(rv))


def _diff(a: Any, b: Any, path: str):
    """구조적 차이 경로를 (최대한 짧게) 나열한다."""
    if isinstance(a, dict) and isinstance(b, dict):
        for k in list(a.keys()) + [k for k in b if k not in a]:
            if k not in b:
                yield f"{path}.{k}: only in python = {_short(a[k], 200)}"
            elif k not in a:
                yield f"{path}.{k}: only in rust = {_short(b[k], 200)}"
            else:
                yield from _diff(a[k], b[k], f"{path}.{k}")
    elif isinstance(a, list) and isinstance(b, list):
        if len(a) != len(b):
            yield f"{path}: list length python={len(a)} rust={len(b)}"
        for i, (x, y) in enumerate(zip(a, b)):
            yield from _diff(x, y, f"{path}[{i}]")
    elif a != b:
        yield f"{path}: python={_short(a, 300)} rust={_short(b, 300)}"


def _strip(body: Any, ignore: tuple[str, ...]) -> Any:
    if not ignore:
        return body
    if isinstance(body, dict):
        return {k: _strip(v, ignore) for k, v in body.items() if k not in ignore}
    if isinstance(body, list):
        return [_strip(x, ignore) for x in body]
    return body


def _short(v: Any, limit: int = 2500) -> str:
    s = json.dumps(v, ensure_ascii=False, default=lambda o: repr(o)[:120]) if not isinstance(v, (bytes, str)) else repr(v)[:limit]
    return s if len(s) <= limit else s[:limit] + " …"


# ---------------------------------------------------------------------------
# 시나리오
# ---------------------------------------------------------------------------


def make_token(sub: Any, *, exp_delta: int = 1800, typ: str = "access", secret: str = JWT_SECRET) -> str:
    now = int(time.time())
    payload: dict[str, Any] = {"iat": now, "exp": now + exp_delta, "type": typ}
    if sub is not None:
        payload["sub"] = str(sub)
    return jwt.encode(payload, secret, algorithm="HS256")


def bearer(key: str) -> Callable[[Ctx], str]:
    return lambda c: c[key]


def scenario(r: Runner, releases_dir: Path) -> None:  # noqa: C901, PLR0915
    S = r.step
    today = dt.datetime.now(KST).date()
    d = lambda n: (today + dt.timedelta(days=n)).isoformat()  # noqa: E731
    long = lambda n: "가" * n  # noqa: E731

    def tok_save(key: str, uid_key: str | None = None) -> Callable[[Ctx, Any, Result], None]:
        def _s(c: Ctx, b: Any, _r: Result) -> None:
            c[key] = b["access_token"]
            c[key + "_rt"] = b["refresh_token"]
            if uid_key:
                c[uid_key] = b["user"]["id"]

        return _s

    def put(key: str, f: Callable[[Any], Any]) -> Callable[[Ctx, Any, Result], None]:
        def _s(c: Ctx, b: Any, _r: Result) -> None:
            c[key] = f(b)

        return _s

    def loc_by_name(b: list[dict], name: str) -> int:
        return next(x["id"] for x in b if x["name"] == name)

    # ---------------- health / generic errors ----------------
    S("health", "GET", "/health", kind="health")
    S("unknown route 404", "GET", "/nope")
    S("unknown route outside prefix", "GET", "/api/v2/health")
    S("405 on /households DELETE", "DELETE", "/households")
    S("405 on health POST", "POST", "/health")
    S("trailing slash /households/", "GET", "/households/", cmp_headers=("location",))
    S("X-Request-ID echo", "GET", "/health", headers={"X-Request-ID": "parity-req-1234"}, cmp_headers=("x-request-id",))

    # ---------------- auth: register ----------------
    reg = lambda **kw: {"username": "alice", "password": "password-123", "nickname": "앨리스", "registration_code": REG_CODE, **kw}  # noqa: E731
    S("register wrong code", "POST", "/auth/register", json=reg(registration_code="nope"))
    S("register code with spaces ok-strip but wrong", "POST", "/auth/register", json=reg(registration_code=" testcode-12345 "))
    S("register short username", "POST", "/auth/register", json=reg(username="ab"))
    S("register bad pattern", "POST", "/auth/register", json=reg(username="bad name"))
    S("register short password", "POST", "/auth/register", json=reg(password="short"))
    S("register blank nickname", "POST", "/auth/register", json=reg(nickname="   "))
    S("register missing field", "POST", "/auth/register", json={"username": "alice", "password": "password-123"})
    S("register wrong type", "POST", "/auth/register", json=reg(username=123))
    S("register malformed json", "POST", "/auth/register", content=b"{bad json", headers={"Content-Type": "application/json"})
    S("register empty body", "POST", "/auth/register", content=b"", headers={"Content-Type": "application/json"})
    S("register array body", "POST", "/auth/register", json=[1, 2])
    S("register alice", "POST", "/auth/register", json=reg(username="Alice", registration_code=f"  {REG_CODE} "), kind="token", save=tok_save("A", "uid_a"))
    S("register whitespace password", "POST", "/auth/register", json=reg(username="eve", password="          "))
    S("register duplicate username (case)", "POST", "/auth/register", json=reg(username="ALICE"))
    S("register bob", "POST", "/auth/register", json=reg(username="bob", nickname=" 밥 "), kind="token", save=tok_save("B", "uid_b"))
    S("register third -> closed", "POST", "/auth/register", json=reg(username="charlie"))

    # ---------------- auth: login ----------------
    S("login alice uppercase", "POST", "/auth/login", json={"username": "  ALICE ", "password": "password-123"}, kind="token", save=tok_save("A2"))
    S("login wrong password", "POST", "/auth/login", json={"username": "alice", "password": "wrong-pass"})
    S("login unknown user", "POST", "/auth/login", json={"username": "nobody", "password": "whatever1"})
    S("login empty username", "POST", "/auth/login", json={"username": "", "password": "x"})
    S("login too long password", "POST", "/auth/login", json={"username": "alice", "password": "x" * 129})
    S("login alice resets failures", "POST", "/auth/login", json={"username": "alice", "password": "password-123"}, kind="token")
    for i in range(3):
        S(f"login bob wrong #{i + 1}", "POST", "/auth/login", json={"username": "bob", "password": "bad-password"})
    S("login bob locked", "POST", "/auth/login", json={"username": "bob", "password": "password-123"})

    # ---------------- auth: dev-login ----------------
    S("dev-login carol", "POST", "/auth/dev-login", json={"nickname": " Carol ", "email": "carol@example.com"}, kind="token", save=tok_save("C", "uid_c"))
    S("dev-login carol again (case)", "POST", "/auth/dev-login", json={"nickname": "CAROL"}, kind="token")
    S("dev-login dave", "POST", "/auth/dev-login", json={"nickname": "dave"}, kind="token", save=tok_save("D", "uid_d"))
    S("dev-login blank", "POST", "/auth/dev-login", json={"nickname": "  "})
    S("dev-login long email", "POST", "/auth/dev-login", json={"nickname": "x", "email": "e" * 256})
    S("dev-login email null", "POST", "/auth/dev-login", json={"nickname": "erin", "email": None}, kind="token", save=tok_save("E", "uid_e"))

    # ---------------- auth: refresh / logout ----------------
    S("refresh A2", "POST", "/auth/refresh", json=lambda c: {"refresh_token": c["A2_rt"]}, kind="token", save=tok_save("A3"))
    S("refresh A2 reuse -> revoke all", "POST", "/auth/refresh", json=lambda c: {"refresh_token": c["A2_rt"]})
    S("refresh A3 now revoked", "POST", "/auth/refresh", json=lambda c: {"refresh_token": c["A3_rt"]})
    S("refresh unknown", "POST", "/auth/refresh", json={"refresh_token": "nope"})
    S("refresh empty", "POST", "/auth/refresh", json={"refresh_token": ""})
    S("refresh missing", "POST", "/auth/refresh", json={})
    S("login alice again", "POST", "/auth/login", json={"username": "alice", "password": "password-123"}, kind="token", save=tok_save("A4"))
    S("logout other user's token", "POST", "/auth/logout", token=bearer("C"), json=lambda c: {"refresh_token": c["A4_rt"]})
    S("logout unknown token", "POST", "/auth/logout", token=bearer("A"), json={"refresh_token": "unknown"})
    S("logout no auth", "POST", "/auth/logout", json={"refresh_token": "unknown"})
    S("logout no auth + malformed json", "POST", "/auth/logout", content=b"{", headers={"Content-Type": "application/json"})
    S("logout no auth + invalid schema", "POST", "/auth/logout", json={"x": 1})
    S("logout A4", "POST", "/auth/logout", token=bearer("A"), json=lambda c: {"refresh_token": c["A4_rt"]})
    S("logout A4 again", "POST", "/auth/logout", token=bearer("A"), json=lambda c: {"refresh_token": c["A4_rt"]})
    S("refresh after logout (reuse)", "POST", "/auth/refresh", json=lambda c: {"refresh_token": c["A4_rt"]})

    # ---------------- auth: token edge cases ----------------
    S("me no auth", "GET", "/users/me")
    S("me basic auth", "GET", "/users/me", headers={"Authorization": "Basic abc"})
    S("me bearer empty", "GET", "/users/me", headers={"Authorization": "Bearer "})
    S("me bearer garbage", "GET", "/users/me", headers={"Authorization": "Bearer abc.def.ghi"})
    S("me lowercase bearer", "GET", "/users/me", headers={"Authorization": lambda c: "bearer " + c["A"]}, kind="me")
    S("me bearer double space", "GET", "/users/me", headers={"Authorization": lambda c: "Bearer  " + c["A"]}, kind="me")
    S("me expired token", "GET", "/users/me", headers={"Authorization": lambda c: "Bearer " + make_token(c["uid_a"], exp_delta=-60)})
    S("me wrong secret", "GET", "/users/me", headers={"Authorization": lambda c: "Bearer " + make_token(c["uid_a"], secret="other-secret-key-of-sufficient-length")})
    S("me refresh-type jwt", "GET", "/users/me", headers={"Authorization": lambda c: "Bearer " + make_token(c["uid_a"], typ="refresh")})
    S("me jwt without sub", "GET", "/users/me", headers={"Authorization": "Bearer " + make_token(None)})
    S("me jwt non-int sub", "GET", "/users/me", headers={"Authorization": "Bearer " + make_token("abc")})
    S("me jwt unknown user", "GET", "/users/me", headers={"Authorization": "Bearer " + make_token(999999)})
    S("me alice", "GET", "/users/me", token=bearer("A"), kind="me")
    S("patch me", "PATCH", "/users/me", token=bearer("A"), json={"nickname": "  앨리스2  "}, kind="user")
    S("patch me same", "PATCH", "/users/me", token=bearer("A"), json={"nickname": "앨리스2"}, kind="user")
    S("patch me blank", "PATCH", "/users/me", token=bearer("A"), json={"nickname": " "})
    S("patch me too long", "PATCH", "/users/me", token=bearer("A"), json={"nickname": "x" * 101})
    S("patch me null", "PATCH", "/users/me", token=bearer("A"), json={"nickname": None})

    # ---------------- households ----------------
    S("create household no auth", "POST", "/households", json={"name": "x"})
    S("create household no auth malformed", "POST", "/households", content=b"[", headers={"Content-Type": "application/json"})
    S("create household blank", "POST", "/households", token=bearer("A"), json={"name": "   "})
    S("create household too long", "POST", "/households", token=bearer("A"), json={"name": "x" * 101})
    S("create household name int", "POST", "/households", token=bearer("A"), json={"name": 5})
    S("create household H1", "POST", "/households", token=bearer("A"), json={"name": "  우리집  "}, kind="household", save=put("H1", lambda b: b["id"]))
    S("create household H2 no defaults (lax bool)", "POST", "/households", token=bearer("A"), json={"name": "별장", "create_default_locations": "false"}, kind="household", save=put("H2", lambda b: b["id"]))
    S("create household D (dave)", "POST", "/households", token=bearer("D"), json={"name": "데이브집"}, kind="household", save=put("HD", lambda b: b["id"]))
    S("list households alice", "GET", "/households", token=bearer("A"), kind="household")
    S("me alice with households", "GET", "/users/me", token=bearer("A"), kind="me")
    S("patch household", "PATCH", "/households/{H1}", token=bearer("A"), json={"name": " 우리 집 "}, kind="household")
    S("patch household same name", "PATCH", "/households/{H1}", token=bearer("A"), json={"name": "우리 집"}, kind="household")
    S("patch household non-member", "PATCH", "/households/{H1}", token=bearer("D"), json={"name": "hack"})
    S("patch household non-member invalid body", "PATCH", "/households/{H1}", token=bearer("D"), json={"name": ""})
    S("patch household nonexistent", "PATCH", "/households/999999", token=bearer("A"), json={"name": "x"})
    S("patch household bad id", "PATCH", "/households/abc", token=bearer("A"), json={"name": "x"})
    S("patch household huge id", "PATCH", "/households/99999999999999999999", token=bearer("A"), json={"name": "x"})
    S("patch household negative id", "PATCH", "/households/-1", token=bearer("A"), json={"name": "x"})
    # Phase 265: 동네·단골 마트는 저장하지 않는다(Phase 263) — 두 서버 모두 요청을 검사만 하고 200 과
    # 두 칸이 null 인 가구 응답을 돌려준다(아래 단계의 비교 대상). 이름은 예전 그대로 둔다.
    S("location settings", "PATCH", "/households/{H1}/location-settings", token=bearer("A"), json={"region_name": " 서울 마포구 ", "preferred_marts": "이마트, 홈플러스"}, kind="household")
    S("location settings blank -> null", "PATCH", "/households/{H1}/location-settings", token=bearer("A"), json={"region_name": "  ", "preferred_marts": None}, kind="household")
    S("location settings empty body", "PATCH", "/households/{H1}/location-settings", token=bearer("A"), json={}, kind="household")
    S("location settings too long", "PATCH", "/households/{H1}/location-settings", token=bearer("A"), json={"region_name": "x" * 101})
    S("location settings non-member", "PATCH", "/households/{H1}/location-settings", token=bearer("D"), json={})
    S("households after location settings (values stay null)", "GET", "/households", token=bearer("A"), kind="household")
    S("members H1", "GET", "/households/{H1}/members", token=bearer("A"), kind="member")
    S("members non-member", "GET", "/households/{H1}/members", token=bearer("D"))
    S("invite default", "POST", "/households/{H1}/invites", token=bearer("A"), json={}, kind="invite", save=put("INV1", lambda b: b["code"]))
    S("invite single use (lax int)", "POST", "/households/{H1}/invites", token=bearer("A"), json={"expires_in_hours": "2", "max_uses": 1.0}, kind="invite", save=put("INV2", lambda b: b["code"]))
    S("invite for expiry test", "POST", "/households/{H1}/invites", token=bearer("A"), json={"expires_in_hours": 1, "max_uses": 3}, kind="invite", save=put("INV3", lambda b: b["code"]))
    S("invite hours 0", "POST", "/households/{H1}/invites", token=bearer("A"), json={"expires_in_hours": 0})
    S("invite hours 169", "POST", "/households/{H1}/invites", token=bearer("A"), json={"expires_in_hours": 169})
    S("invite max_uses 51", "POST", "/households/{H1}/invites", token=bearer("A"), json={"max_uses": 51})
    S("invite max_uses float", "POST", "/households/{H1}/invites", token=bearer("A"), json={"max_uses": 1.5})
    S("invite non-member", "POST", "/households/{H1}/invites", token=bearer("D"), json={})
    S("join too short", "POST", "/households/join", token=bearer("C"), json={"code": "abc"})
    S("join too long", "POST", "/households/join", token=bearer("C"), json={"code": "x" * 17})
    S("join unknown", "POST", "/households/join", token=bearer("C"), json={"code": "ZZZZZZZZ"})
    S("join no auth", "POST", "/households/join", json={"code": "ZZZZZZZZ"})
    S("join carol (lowercase+spaces)", "POST", "/households/join", token=bearer("C"), json=lambda c: {"code": f" {c['INV1'].lower()} "}, kind="household")
    S("join carol again", "POST", "/households/join", token=bearer("C"), json=lambda c: {"code": c["INV1"]})
    S("join owner own household", "POST", "/households/join", token=bearer("A"), json=lambda c: {"code": c["INV1"]})
    S("join single-use by erin", "POST", "/households/join", token=bearer("E"), json=lambda c: {"code": c["INV2"]}, kind="household")
    S("join single-use exhausted", "POST", "/households/join", token=bearer("D"), json=lambda c: {"code": c["INV2"]})
    r.both(lambda s: s.sql("UPDATE invite_codes SET expires_at = now() - interval '1 minute' WHERE code = %s", (s.ctx["INV3"],)))
    S("join expired", "POST", "/households/join", token=bearer("D"), json=lambda c: {"code": c["INV3"]})
    S("members H1 after joins", "GET", "/households/{H1}/members", token=bearer("C"), kind="member")
    S("patch household by member", "PATCH", "/households/{H1}", token=bearer("C"), json={"name": "x"})
    S("invite by member", "POST", "/households/{H1}/invites", token=bearer("C"), json={})
    S("member removes owner", "DELETE", "/households/{H1}/members/{uid_a}", token=bearer("C"))
    S("owner removes nonexistent", "DELETE", "/households/{H1}/members/999999", token=bearer("A"))
    S("remove bad target id", "DELETE", "/households/{H1}/members/abc", token=bearer("A"))
    S("owner leaves with members", "DELETE", "/households/{H1}/members/{uid_a}", token=bearer("A"))
    S("owner removes erin", "DELETE", "/households/{H1}/members/{uid_e}", token=bearer("A"))
    S("erin removed: access", "GET", "/households/{H1}/members", token=bearer("E"))
    S("dave leaves own household (sole owner)", "DELETE", "/households/{HD}/members/{uid_d}", token=bearer("D"))
    S("dave lists households", "GET", "/households", token=bearer("D"), kind="household")

    # ---------------- categories ----------------
    S("categories list H1", "GET", "/households/{H1}/categories", token=bearer("C"), kind="category")
    S("categories list H2 (seed)", "GET", "/households/{H2}/categories", token=bearer("A"), kind="category", save=put("H2CATS", lambda b: [x["id"] for x in b]))
    S("categories non-member", "GET", "/households/{H1}/categories", token=bearer("D"))
    S("categories bad hh id", "GET", "/households/x/categories", token=bearer("A"))
    S("create category", "POST", "/households/{H1}/categories", token=bearer("A"), json={"name": " 과일 ", "color_hex": "#ff00aa", "icon": " nutrition "}, kind="category", save=put("CAT1", lambda b: b["id"]) )
    r.both(lambda s: s.ctx.__setitem__("CAT1_CODE", None))
    S("get CAT1 code", "GET", "/households/{H1}/categories", token=bearer("A"), kind="category", save=put("CAT1_CODE", lambda b: next(x["code"] for x in b if x["name"] == "과일")))
    S("create category defaults", "POST", "/households/{H1}/categories", token=bearer("A"), json={"name": "냉동식품", "icon": "  ", "color_hex": ""}, kind="category", save=put("CAT2", lambda b: b["id"]))
    S("create category explicit order", "POST", "/households/{H1}/categories", token=bearer("A"), json={"name": "간식", "sort_order": 0}, kind="category", save=put("CAT3", lambda b: b["id"]))
    S("create category duplicate", "POST", "/households/{H1}/categories", token=bearer("A"), json={"name": "과일"})
    S("create category dup default name", "POST", "/households/{H1}/categories", token=bearer("A"), json={"name": "기타"})
    S("create category bad color", "POST", "/households/{H1}/categories", token=bearer("A"), json={"name": "x", "color_hex": "red"})
    S("create category color 7 hex", "POST", "/households/{H1}/categories", token=bearer("A"), json={"name": "x", "color_hex": "#1234567"})
    S("create category neg order", "POST", "/households/{H1}/categories", token=bearer("A"), json={"name": "x", "sort_order": -1})
    S("create category long name", "POST", "/households/{H1}/categories", token=bearer("A"), json={"name": long(51)})
    S("create category blank name", "POST", "/households/{H1}/categories", token=bearer("A"), json={"name": "  "})
    S("create category long icon", "POST", "/households/{H1}/categories", token=bearer("A"), json={"name": "x", "icon": "i" * 51})
    S("update category rename", "PATCH", "/households/{H1}/categories/{CAT1}", token=bearer("C"), json={"name": "제철과일", "sort_order": 3}, kind="category")
    S("update category icon null", "PATCH", "/households/{H1}/categories/{CAT1}", token=bearer("C"), json={"icon": None, "color_hex": None}, kind="category")
    S("update category icon blank", "PATCH", "/households/{H1}/categories/{CAT1}", token=bearer("C"), json={"icon": "  "}, kind="category")
    S("update category noop", "PATCH", "/households/{H1}/categories/{CAT1}", token=bearer("C"), json={}, kind="category")
    S("update category dup name", "PATCH", "/households/{H1}/categories/{CAT1}", token=bearer("C"), json={"name": "기타"})
    S("update category same name", "PATCH", "/households/{H1}/categories/{CAT1}", token=bearer("C"), json={"name": "제철과일"}, kind="category")
    S("update category name null", "PATCH", "/households/{H1}/categories/{CAT1}", token=bearer("C"), json={"name": None}, kind="category")
    S("update category bad color", "PATCH", "/households/{H1}/categories/{CAT1}", token=bearer("C"), json={"color_hex": "#GGGGGG"})
    S("update category color lower", "PATCH", "/households/{H1}/categories/{CAT1}", token=bearer("C"), json={"color_hex": "#abcdef"}, kind="category")
    S("update category other household", "PATCH", "/households/{H1}/categories/{H2CATS[0]}", token=bearer("A"), json={"name": "x"})
    S("update category nonexistent", "PATCH", "/households/{H1}/categories/999999", token=bearer("A"), json={"name": "x"})
    S("update category non-member", "PATCH", "/households/{H1}/categories/{CAT1}", token=bearer("D"), json={"name": "x"})

    # ---------------- locations ----------------
    S("locations tree H1", "GET", "/households/{H1}/locations", token=bearer("A"), kind="location")
    S("locations flat H1", "GET", "/households/{H1}/locations", token=bearer("A"), params={"format": "flat"}, kind="location",
      save=lambda c, b, _r: c.update({"L_FRIDGE": loc_by_name(b, "주방 냉장고"), "L_PANTRY": loc_by_name(b, "팬트리"), "L_COOL": loc_by_name(b, "냉장실"), "L_FREEZE": loc_by_name(b, "냉동실")}))
    S("locations bad format", "GET", "/households/{H1}/locations", token=bearer("A"), params={"format": "xml"})
    S("locations H2 empty", "GET", "/households/{H2}/locations", token=bearer("A"), kind="location")
    S("create location H2 root", "POST", "/households/{H2}/locations", token=bearer("A"), json={"name": "창고", "storage_type": "ROOM_TEMP"}, kind="location", save=put("L_H2", lambda b: b["id"]))
    S("create location child", "POST", "/households/{H1}/locations", token=bearer("A"), json=lambda c: {"name": " 야채칸 ", "parent_id": c["L_COOL"], "storage_type": "FRIDGE", "icon": "  ", "sort_order": 2}, kind="location", save=put("L_VEG", lambda b: b["id"]))
    S("create location grandchild", "POST", "/households/{H1}/locations", token=bearer("A"), json=lambda c: {"name": "왼쪽", "parent_id": c["L_VEG"]}, kind="location", save=put("L_LEFT", lambda b: b["id"]))
    S("create location root2", "POST", "/households/{H1}/locations", token=bearer("C"), json={"name": "베란다", "icon": "🌿", "sort_order": 5}, kind="location", save=put("L_BAL", lambda b: b["id"]))
    S("create location parent other hh", "POST", "/households/{H1}/locations", token=bearer("A"), json=lambda c: {"name": "x", "parent_id": c["L_H2"]})
    S("create location parent nonexistent", "POST", "/households/{H1}/locations", token=bearer("A"), json={"name": "x", "parent_id": 999999})
    S("create location bad type", "POST", "/households/{H1}/locations", token=bearer("A"), json={"name": "x", "storage_type": "fridge"})
    S("create location blank name", "POST", "/households/{H1}/locations", token=bearer("A"), json={"name": "  "})
    S("create location long name", "POST", "/households/{H1}/locations", token=bearer("A"), json={"name": "x" * 101})
    S("create location neg order", "POST", "/households/{H1}/locations", token=bearer("A"), json={"name": "x", "sort_order": -1})
    S("create location long icon", "POST", "/households/{H1}/locations", token=bearer("A"), json={"name": "x", "icon": "i" * 51})
    S("create location non-member", "POST", "/households/{H1}/locations", token=bearer("D"), json={"name": "x"})
    S("locations tree after create", "GET", "/households/{H1}/locations", token=bearer("A"), kind="location")
    S("update location rename", "PATCH", "/households/{H1}/locations/{L_BAL}", token=bearer("A"), json={"name": "베란다 선반", "icon": "🪴", "storage_type": "ROOM_TEMP", "sort_order": 4}, kind="location")
    S("update location noop", "PATCH", "/households/{H1}/locations/{L_BAL}", token=bearer("A"), json={}, kind="location")
    S("update location icon blank keeps", "PATCH", "/households/{H1}/locations/{L_BAL}", token=bearer("A"), json={"icon": " "}, kind="location")
    S("update location move under pantry", "PATCH", "/households/{H1}/locations/{L_BAL}", token=bearer("A"), json=lambda c: {"parent_id": c["L_PANTRY"]}, kind="location")
    S("update location move to root", "PATCH", "/households/{H1}/locations/{L_BAL}", token=bearer("A"), json={"change_parent": True, "parent_id": None}, kind="location")
    S("update location cycle self", "PATCH", "/households/{H1}/locations/{L_FRIDGE}", token=bearer("A"), json=lambda c: {"parent_id": c["L_FRIDGE"]})
    S("update location cycle descendant", "PATCH", "/households/{H1}/locations/{L_FRIDGE}", token=bearer("A"), json=lambda c: {"parent_id": c["L_LEFT"]})
    S("update location parent other hh", "PATCH", "/households/{H1}/locations/{L_BAL}", token=bearer("A"), json=lambda c: {"parent_id": c["L_H2"]})
    S("update location nonexistent", "PATCH", "/households/{H1}/locations/999999", token=bearer("A"), json={"name": "x"})
    S("update location other hh", "PATCH", "/households/{H1}/locations/{L_H2}", token=bearer("A"), json={"name": "x"})
    S("update location bad type", "PATCH", "/households/{H1}/locations/{L_BAL}", token=bearer("A"), json={"storage_type": "BOGUS"})
    S("update location blank name", "PATCH", "/households/{H1}/locations/{L_BAL}", token=bearer("A"), json={"name": " "})
    S("update location change_parent wrong type", "PATCH", "/households/{H1}/locations/{L_BAL}", token=bearer("A"), json={"change_parent": "maybe"})
    S("locations flat after updates", "GET", "/households/{H1}/locations", token=bearer("A"), params={"format": "flat"}, kind="location")

    # ---------------- items ----------------
    S("photo-upload-url", "POST", "/households/{H1}/items/photo-upload-url", token=bearer("A"), json={"detail_size_bytes": 1000, "thumb_size_bytes": 500},
      save=lambda c, b, _r: c.update({"P1_D": b["detail_image_key"], "P1_T": b["thumb_image_key"], "P1_DU": b["detail_upload_url"], "P1_TU": b["thumb_upload_url"]}))
    S("photo-upload-url 2", "POST", "/households/{H1}/items/photo-upload-url", token=bearer("A"), json={"detail_size_bytes": 512000, "thumb_size_bytes": 102400, "content_type": " IMAGE/WEBP "},
      save=lambda c, b, _r: c.update({"P2_D": b["detail_image_key"], "P2_T": b["thumb_image_key"]}))
    S("photo-upload-url H2", "POST", "/households/{H2}/items/photo-upload-url", token=bearer("A"), json={"detail_size_bytes": 1, "thumb_size_bytes": 1},
      save=lambda c, b, _r: c.update({"PH2_D": b["detail_image_key"]}))
    S("photo-upload-url size 0", "POST", "/households/{H1}/items/photo-upload-url", token=bearer("A"), json={"detail_size_bytes": 0, "thumb_size_bytes": 1})
    S("photo-upload-url too big", "POST", "/households/{H1}/items/photo-upload-url", token=bearer("A"), json={"detail_size_bytes": 512001, "thumb_size_bytes": 1})
    S("photo-upload-url png", "POST", "/households/{H1}/items/photo-upload-url", token=bearer("A"), json={"detail_size_bytes": 1, "thumb_size_bytes": 1, "content_type": "image/png"})
    S("photo-upload-url missing", "POST", "/households/{H1}/items/photo-upload-url", token=bearer("A"), json={})
    S("photo-upload-url non-member", "POST", "/households/{H1}/items/photo-upload-url", token=bearer("D"), json={"detail_size_bytes": 1, "thumb_size_bytes": 1})

    # media
    S("media upload detail", "PUT", lambda c: c["P1_DU"], token=bearer("A"), content=WEBP)
    S("media upload thumb", "PUT", lambda c: c["P1_TU"], token=bearer("C"), content=WEBP)
    S("media upload P2 detail", "PUT", lambda c: f"{API}/media/upload/{c['P2_D']}", token=bearer("A"), content=WEBP + b"\0" * 100)
    S("media upload P2 thumb", "PUT", lambda c: f"{API}/media/upload/{c['P2_T']}", token=bearer("A"), content=WEBP)
    S("media upload H2 detail", "PUT", lambda c: f"{API}/media/upload/{c['PH2_D']}", token=bearer("A"), content=WEBP)
    S("media upload thumb too big", "PUT", lambda c: c["P1_TU"], token=bearer("A"), content=WEBP + b"\0" * (100 * 1024))
    S("media upload detail too big", "PUT", lambda c: c["P1_DU"], token=bearer("A"), content=WEBP + b"\0" * (500 * 1024))
    S("media upload empty", "PUT", lambda c: c["P1_DU"], token=bearer("A"), content=b"")
    S("media upload not webp", "PUT", lambda c: c["P1_DU"], token=bearer("A"), content=b"\x89PNG\r\n\x1a\n" + b"\0" * 20)
    S("media upload bad key", "PUT", "/media/upload/households/1/items/x.webp", token=bearer("A"), content=WEBP)
    S("media upload traversal", "PUT", "/media/upload/households/1/items/20260101/../../../../etc/passwd", token=bearer("A"), content=WEBP)
    S("media upload non-member", "PUT", lambda c: c["P1_DU"], token=bearer("D"), content=WEBP)
    S("media upload no auth", "PUT", lambda c: c["P1_DU"], content=WEBP)
    S("media upload no auth bad key", "PUT", "/media/upload/x", content=WEBP)
    S("media download detail", "GET", lambda c: f"{API}/media/{c['P1_D']}", token=bearer("C"), cmp_headers=("cache-control",))
    S("media download range", "GET", lambda c: f"{API}/media/{c['P1_D']}", token=bearer("C"), headers={"Range": "bytes=0-3"},
      cmp_headers=("content-range",))
    S("media download thumb", "GET", lambda c: f"{API}/media/{c['P1_T']}", token=bearer("A"))
    S("media download non-member", "GET", lambda c: f"{API}/media/{c['P1_D']}", token=bearer("D"))
    S("media download no auth", "GET", lambda c: f"{API}/media/{c['P1_D']}")
    S("media download missing file", "GET", lambda c: f"{API}/media/{c['P1_D'].replace('_detail', '_thumb').replace(c['P1_D'].split('/')[-1][:8], '00000000')}", token=bearer("A"))
    S("media download bad key", "GET", "/media/foo/bar.webp", token=bearer("A"))
    S("media download upload-prefix", "GET", lambda c: f"{API}/media/upload/{c['P1_D']}", token=bearer("A"))
    S("media PUT on download path", "PUT", lambda c: f"{API}/media/{c['P1_D']}", token=bearer("A"), content=WEBP)

    S("create item milk", "POST", "/households/{H1}/items", token=bearer("A"),
      json=lambda c: {"location_id": c["L_COOL"], "name": " 우유 ", "category": " dairy ", "quantity": 2, "unit": "팩", "expiry_date": d(2), "memo": "  ", "detail_image_key": c["P1_D"], "thumb_image_key": "/" + c["P1_T"]},
      kind="item", save=put("I_MILK", lambda b: b["id"]))
    S("create item egg", "POST", "/households/{H1}/items", token=bearer("C"),
      json=lambda c: {"location_id": c["L_VEG"], "name": "계란", "category": "FRESH", "quantity": "1.5", "unit": "판", "expiry_date": d(0), "expiry_type": "BEST_BEFORE", "memo": "냉장 보관"},
      kind="item", save=put("I_EGG", lambda b: b["id"]))
    S("create item meat (rounding)", "POST", "/households/{H1}/items", token=bearer("A"),
      json=lambda c: {"location_id": c["L_FREEZE"], "name": "Beef 등심", "category": "meat_fish", "quantity": 0.335, "expiry_date": d(-1)},
      kind="item", save=put("I_MEAT", lambda b: b["id"]))
    S("create item rice", "POST", "/households/{H1}/items", token=bearer("A"),
      json=lambda c: {"location_id": c["L_PANTRY"], "name": "rice", "expiry_type": "NONE", "quantity": 10.5, "unit": "kg"},
      kind="item", save=put("I_RICE", lambda b: b["id"]))
    S("create item juice", "POST", "/households/{H1}/items", token=bearer("A"),
      json=lambda c: {"location_id": c["L_COOL"], "name": "오렌지 주스", "category": "BEVERAGE", "quantity": 1, "expiry_date": d(10), "memo": "100% 과즙"},
      kind="item", save=put("I_JUICE", lambda b: b["id"]))
    S("create item apple custom cat", "POST", "/households/{H1}/items", token=bearer("A"),
      json=lambda c: {"location_id": c["L_LEFT"], "name": "사과", "category": c["CAT1_CODE"].lower(), "quantity": 3, "expiry_date": d(3), "detail_image_key": c["P2_D"], "thumb_image_key": c["P2_T"]},
      kind="item", save=put("I_APPLE", lambda b: b["id"]))
    S("create item yogurt", "POST", "/households/{H1}/items", token=bearer("A"),
      json=lambda c: {"location_id": c["L_COOL"], "name": "요거트", "category": "DAIRY", "quantity": 4, "expiry_date": d(4)},
      kind="item", save=put("I_YOG", lambda b: b["id"]))
    S("create item in H2", "POST", "/households/{H2}/items", token=bearer("A"),
      json=lambda c: {"location_id": c["L_H2"], "name": "라면", "quantity": 5, "detail_image_key": c["PH2_D"]}, kind="item", save=put("I_H2", lambda b: b["id"]))
    bad_item = lambda **kw: (lambda c: {"location_id": c["L_COOL"], "name": "x", **kw})  # noqa: E731
    S("create item qty 0", "POST", "/households/{H1}/items", token=bearer("A"), json=bad_item(quantity=0))
    S("create item qty negative", "POST", "/households/{H1}/items", token=bearer("A"), json=bad_item(quantity=-1))
    S("create item qty string junk", "POST", "/households/{H1}/items", token=bearer("A"), json=bad_item(quantity="abc"))
    S("create item qty overflow", "POST", "/households/{H1}/items", token=bearer("A"), json=bad_item(quantity=1e9))
    S("create item qty NaN string", "POST", "/households/{H1}/items", token=bearer("A"), json=bad_item(quantity="NaN"))
    S("create item unknown category", "POST", "/households/{H1}/items", token=bearer("A"), json=bad_item(category="NOPE"))
    S("create item blank category", "POST", "/households/{H1}/items", token=bearer("A"), json=bad_item(category="  "))
    S("create item category too long", "POST", "/households/{H1}/items", token=bearer("A"), json=bad_item(category="C" * 31))
    S("create item bad expiry type", "POST", "/households/{H1}/items", token=bearer("A"), json=bad_item(expiry_type="SOON"))
    S("create item bad date", "POST", "/households/{H1}/items", token=bearer("A"), json=bad_item(expiry_date="2026-13-01"))
    S("create item blank name", "POST", "/households/{H1}/items", token=bearer("A"), json=bad_item(name="   "))
    S("create item long name", "POST", "/households/{H1}/items", token=bearer("A"), json=bad_item(name="n" * 151))
    S("create item blank unit", "POST", "/households/{H1}/items", token=bearer("A"), json=bad_item(unit=" "))
    S("create item long memo", "POST", "/households/{H1}/items", token=bearer("A"), json=bad_item(memo="m" * 501))
    S("create item bad media key", "POST", "/households/{H1}/items", token=bearer("A"), json=bad_item(detail_image_key="foo.webp"))
    S("create item other hh media key", "POST", "/households/{H1}/items", token=bearer("A"), json=lambda c: {"location_id": c["L_COOL"], "name": "x", "detail_image_key": c["PH2_D"]})
    S("create item blank media key", "POST", "/households/{H1}/items", token=bearer("A"), json=lambda c: {"location_id": c["L_COOL"], "name": "블랭크키", "thumb_image_key": "  "}, kind="item", save=put("I_BLANK", lambda b: b["id"]))
    S("create item location other hh", "POST", "/households/{H1}/items", token=bearer("A"), json=lambda c: {"location_id": c["L_H2"], "name": "x"})
    S("create item location missing", "POST", "/households/{H1}/items", token=bearer("A"), json={"name": "x"})
    S("create item location nonexistent", "POST", "/households/{H1}/items", token=bearer("A"), json={"location_id": 999999, "name": "x"})
    S("create item non-member", "POST", "/households/{H1}/items", token=bearer("D"), json=lambda c: {"location_id": c["L_COOL"], "name": "x"})
    S("create item non-member bad body", "POST", "/households/{H1}/items", token=bearer("D"), json={})

    S("list items default", "GET", "/households/{H1}/items", token=bearer("A"), kind="item")
    S("list items sort name", "GET", "/households/{H1}/items", token=bearer("A"), params={"sort": "name"}, kind="item")
    S("list items sort recent", "GET", "/households/{H1}/items", token=bearer("A"), params={"sort": "recent"}, kind="item")
    S("list items bad sort", "GET", "/households/{H1}/items", token=bearer("A"), params={"sort": "price"})
    S("list items location fridge (sub)", "GET", "/households/{H1}/items", token=bearer("A"), params=lambda c: {"location_id": c["L_FRIDGE"]}, kind="item")
    S("list items location cool no sub", "GET", "/households/{H1}/items", token=bearer("A"), params=lambda c: {"location_id": c["L_COOL"], "include_sublocations": "false"}, kind="item")
    S("list items location cool sub=1", "GET", "/households/{H1}/items", token=bearer("A"), params=lambda c: {"location_id": c["L_COOL"], "include_sublocations": "1"}, kind="item")
    S("list items bad include_sub", "GET", "/households/{H1}/items", token=bearer("A"), params={"include_sublocations": "maybe"})
    S("list items bad location_id", "GET", "/households/{H1}/items", token=bearer("A"), params={"location_id": "abc"})
    S("list items unknown location", "GET", "/households/{H1}/items", token=bearer("A"), params={"location_id": 999999}, kind="item")
    S("list items category lower", "GET", "/households/{H1}/items", token=bearer("A"), params={"category": " dairy "}, kind="item")
    S("list items category too long", "GET", "/households/{H1}/items", token=bearer("A"), params={"category": "x" * 31})
    S("list items q", "GET", "/households/{H1}/items", token=bearer("A"), params={"q": "우"}, kind="item")
    S("list items q memo case", "GET", "/households/{H1}/items", token=bearer("A"), params={"q": "BEEF"}, kind="item")
    S("list items q percent", "GET", "/households/{H1}/items", token=bearer("A"), params={"q": "100%"}, kind="item")
    S("list items q underscore", "GET", "/households/{H1}/items", token=bearer("A"), params={"q": "_"}, kind="item")
    S("list items status bad", "GET", "/households/{H1}/items", token=bearer("A"), params={"status": "active"})
    S("list items non-member", "GET", "/households/{H1}/items", token=bearer("D"))
    S("expiring default", "GET", "/households/{H1}/items/expiring", token=bearer("A"), kind="item")
    S("expiring 0", "GET", "/households/{H1}/items/expiring", token=bearer("A"), params={"within_days": 0}, kind="item")
    S("expiring 3", "GET", "/households/{H1}/items/expiring", token=bearer("A"), params={"within_days": 3}, kind="item")
    S("expiring 90", "GET", "/households/{H1}/items/expiring", token=bearer("A"), params={"within_days": 90}, kind="item")
    S("expiring 91", "GET", "/households/{H1}/items/expiring", token=bearer("A"), params={"within_days": 91})
    S("expiring -1", "GET", "/households/{H1}/items/expiring", token=bearer("A"), params={"within_days": -1})
    S("get item", "GET", "/households/{H1}/items/{I_MILK}", token=bearer("C"), kind="item")
    S("get item other hh", "GET", "/households/{H1}/items/{I_H2}", token=bearer("A"))
    S("get item nonexistent", "GET", "/households/{H1}/items/999999", token=bearer("A"))
    S("get item bad id", "GET", "/households/{H1}/items/abc", token=bearer("A"))
    S("get item non-member", "GET", "/households/{H1}/items/{I_MILK}", token=bearer("D"))

    S("update item rename+qty up", "PATCH", "/households/{H1}/items/{I_MILK}", token=bearer("A"), json={"name": " 저지방 우유 ", "quantity": 3}, kind="item")
    S("update item qty down", "PATCH", "/households/{H1}/items/{I_MILK}", token=bearer("A"), json={"quantity": "1.25"}, kind="item")
    S("update item noop", "PATCH", "/households/{H1}/items/{I_MILK}", token=bearer("A"), json={}, kind="item")
    S("update item move", "PATCH", "/households/{H1}/items/{I_MILK}", token=bearer("C"), json=lambda c: {"location_id": c["L_VEG"]}, kind="item")
    S("update item same location", "PATCH", "/households/{H1}/items/{I_MILK}", token=bearer("C"), json=lambda c: {"location_id": c["L_VEG"]}, kind="item")
    S("update item clear expiry", "PATCH", "/households/{H1}/items/{I_JUICE}", token=bearer("A"), json={"clear_expiry_date": True, "expiry_date": d(5)}, kind="item")
    S("update item set expiry", "PATCH", "/households/{H1}/items/{I_JUICE}", token=bearer("A"), json={"expiry_date": d(6), "expiry_type": "BEST_BEFORE"}, kind="item")
    S("update item memo null", "PATCH", "/households/{H1}/items/{I_JUICE}", token=bearer("A"), json={"memo": None}, kind="item")
    S("update item memo set", "PATCH", "/households/{H1}/items/{I_JUICE}", token=bearer("A"), json={"memo": " 새 메모 "}, kind="item")
    S("update item memo blank", "PATCH", "/households/{H1}/items/{I_JUICE}", token=bearer("A"), json={"memo": "   "}, kind="item")
    S("update item clear_memo wins", "PATCH", "/households/{H1}/items/{I_EGG}", token=bearer("A"), json={"memo": "x", "clear_memo": True}, kind="item")
    S("update item category", "PATCH", "/households/{H1}/items/{I_RICE}", token=bearer("A"), json={"category": "processed", "unit": " 포대 "}, kind="item")
    S("update item bad category", "PATCH", "/households/{H1}/items/{I_RICE}", token=bearer("A"), json={"category": "NOPE"})
    S("update item qty 0", "PATCH", "/households/{H1}/items/{I_RICE}", token=bearer("A"), json={"quantity": 0})
    S("update item bad expiry type", "PATCH", "/households/{H1}/items/{I_RICE}", token=bearer("A"), json={"expiry_type": "never"})
    S("update item blank name", "PATCH", "/households/{H1}/items/{I_RICE}", token=bearer("A"), json={"name": ""})
    S("update item location other hh", "PATCH", "/households/{H1}/items/{I_RICE}", token=bearer("A"), json=lambda c: {"location_id": c["L_H2"]})
    S("update item other hh item", "PATCH", "/households/{H1}/items/{I_H2}", token=bearer("A"), json={"name": "x"})
    S("update item images replace", "PATCH", "/households/{H1}/items/{I_MILK}", token=bearer("A"), json=lambda c: {"detail_image_key": c["P2_D"]}, kind="item")
    S("media old detail deleted?", "GET", lambda c: f"{API}/media/{c['P1_D']}", token=bearer("A"))
    S("update item images other hh", "PATCH", "/households/{H1}/items/{I_MILK}", token=bearer("A"), json=lambda c: {"thumb_image_key": c["PH2_D"]})
    S("update item images blank -> null", "PATCH", "/households/{H1}/items/{I_MILK}", token=bearer("A"), json={"thumb_image_key": " "}, kind="item")
    S("media old thumb deleted?", "GET", lambda c: f"{API}/media/{c['P1_T']}", token=bearer("A"))
    S("update item clear images", "PATCH", "/households/{H1}/items/{I_APPLE}", token=bearer("A"), json={"clear_images": True, "detail_image_key": "ignored"}, kind="item")
    S("media apple detail deleted?", "GET", lambda c: f"{API}/media/{c['P2_D']}", token=bearer("A"))
    S("media apple thumb deleted?", "GET", lambda c: f"{API}/media/{c['P2_T']}", token=bearer("A"))

    S("consume partial", "POST", "/households/{H1}/items/{I_YOG}/consume", token=bearer("A"), json={"amount": 1.5, "note": " 아침 "}, kind="item")
    S("consume remaining", "POST", "/households/{H1}/items/{I_YOG}/consume", token=bearer("A"), json={"remaining_quantity": "1.005"}, kind="item")
    S("consume remaining too big", "POST", "/households/{H1}/items/{I_YOG}/consume", token=bearer("A"), json={"remaining_quantity": 100})
    S("consume both", "POST", "/households/{H1}/items/{I_YOG}/consume", token=bearer("A"), json={"amount": 1, "remaining_quantity": 1})
    S("consume amount 0", "POST", "/households/{H1}/items/{I_YOG}/consume", token=bearer("A"), json={"amount": 0})
    S("consume remaining negative", "POST", "/households/{H1}/items/{I_YOG}/consume", token=bearer("A"), json={"remaining_quantity": -0.5})
    S("consume note too long", "POST", "/households/{H1}/items/{I_YOG}/consume", token=bearer("A"), json={"note": "n" * 201})
    S("consume note blank", "POST", "/households/{H1}/items/{I_YOG}/consume", token=bearer("A"), json={"amount": "0.004", "note": "   "}, kind="item")
    S("consume malformed", "POST", "/households/{H1}/items/{I_YOG}/consume", token=bearer("A"), content=b"{", headers={"Content-Type": "application/json"})
    S("consume remaining 0", "POST", "/households/{H1}/items/{I_YOG}/consume", token=bearer("A"), json={"remaining_quantity": 0}, kind="item")
    S("consume empty body all", "POST", "/households/{H1}/items/{I_EGG}/consume", token=bearer("C"), kind="item")
    S("consume null body", "POST", "/households/{H1}/items/{I_MEAT}/consume", token=bearer("A"), content=b"null", headers={"Content-Type": "application/json"}, kind="item")
    S("consume big amount", "POST", "/households/{H1}/items/{I_BLANK}/consume", token=bearer("A"), json={"amount": 99}, kind="item")
    S("consume other hh", "POST", "/households/{H1}/items/{I_H2}/consume", token=bearer("A"), json={})
    S("consume non-member", "POST", "/households/{H1}/items/{I_MILK}/consume", token=bearer("D"), json={})
    S("consume already consumed", "POST", "/households/{H1}/items/{I_EGG}/consume", token=bearer("A"), json={"amount": 1}, kind="item")
    S("discard juice", "POST", "/households/{H1}/items/{I_JUICE}/discard", token=bearer("A"), kind="item")
    S("discard juice again", "POST", "/households/{H1}/items/{I_JUICE}/discard", token=bearer("A"), kind="item")
    S("discard other hh", "POST", "/households/{H1}/items/{I_H2}/discard", token=bearer("A"))
    S("list consumed", "GET", "/households/{H1}/items", token=bearer("A"), params={"status": "CONSUMED"}, kind="item")
    S("list discarded", "GET", "/households/{H1}/items", token=bearer("A"), params={"status": "DISCARDED", "sort": "recent"}, kind="item")
    S("stats current month", "GET", "/households/{H1}/items/stats", token=bearer("A"))
    # KST 월 경계: 2026-11-30 15:30 UTC = 2026-12-01 00:30 KST, 14:59:59 UTC = 11-30 23:59:59 KST
    r.both(lambda s: s.sql("UPDATE items SET updated_at = '2026-11-30 15:30:00+00' WHERE id = %s", (s.ctx["I_EGG"],)))
    r.both(lambda s: s.sql("UPDATE items SET updated_at = '2026-11-30 14:59:59+00' WHERE id = %s", (s.ctx["I_MEAT"],)))
    r.both(lambda s: s.sql("UPDATE items SET updated_at = '2026-11-15 00:00:00+00', status='DISCARDED' WHERE id = %s", (s.ctx["I_BLANK"],)))
    S("stats 2026-11", "GET", "/households/{H1}/items/stats", token=bearer("A"), params={"month": "2026-11"})
    S("stats 2026-12", "GET", "/households/{H1}/items/stats", token=bearer("A"), params={"month": "2026-12"})
    S("stats 2025-12 empty", "GET", "/households/{H1}/items/stats", token=bearer("A"), params={"month": "2025-12"})
    S("stats bad month 13", "GET", "/households/{H1}/items/stats", token=bearer("A"), params={"month": "2026-13"})
    S("stats bad month 00", "GET", "/households/{H1}/items/stats", token=bearer("A"), params={"month": "2026-00"})
    S("stats bad pattern", "GET", "/households/{H1}/items/stats", token=bearer("A"), params={"month": "2026-1"})
    S("stats unicode digits", "GET", "/households/{H1}/items/stats", token=bearer("A"), params={"month": "２０２６-１１"})
    S("stats trailing newline", "GET", "/households/{H1}/items/stats", token=bearer("A"), params={"month": "2026-11\n"})
    S("stats non-member", "GET", "/households/{H1}/items/stats", token=bearer("D"))
    S("list items after consume", "GET", "/households/{H1}/items", token=bearer("A"), kind="item")
    S("delete item", "DELETE", "/households/{H1}/items/{I_MILK}", token=bearer("A"))
    S("media milk detail deleted?", "GET", lambda c: f"{API}/media/{c['P2_D']}", token=bearer("A"))
    S("delete item again", "DELETE", "/households/{H1}/items/{I_MILK}", token=bearer("A"))
    S("delete item other hh", "DELETE", "/households/{H1}/items/{I_H2}", token=bearer("A"))

    # ---------------- category delete (after items exist) ----------------
    S("delete category bad move target", "DELETE", "/households/{H1}/categories/{CAT1}", token=bearer("A"), params={"move_to_code": "NOPE"})
    S("delete category move to self", "DELETE", "/households/{H1}/categories/{CAT1}", token=bearer("A"), params=lambda c: {"move_to_code": c["CAT1_CODE"]})
    S("delete category long move code", "DELETE", "/households/{H1}/categories/{CAT1}", token=bearer("A"), params={"move_to_code": "x" * 31})
    S("delete category move fresh", "DELETE", "/households/{H1}/categories/{CAT1}", token=bearer("A"), params={"move_to_code": " fresh "})
    S("items after category delete", "GET", "/households/{H1}/items", token=bearer("A"), params={"category": "FRESH"}, kind="item")
    S("delete category default->ETC", "DELETE", "/households/{H1}/categories/{CAT2}", token=bearer("A"), params={"move_to_code": "  "})
    S("delete category nonexistent", "DELETE", "/households/{H1}/categories/{CAT1}", token=bearer("A"))
    S("delete category other hh", "DELETE", "/households/{H1}/categories/{H2CATS[0]}", token=bearer("A"))
    for i in range(6):
        S(f"H2 delete category #{i + 1}", "DELETE", lambda c, i=i: f"/households/{c['H2']}/categories/{c['H2CATS'][i]}", token=bearer("A"))
    S("H2 delete last category", "DELETE", "/households/{H2}/categories/{H2CATS[6]}", token=bearer("A"))
    S("H2 categories after deletes", "GET", "/households/{H2}/categories", token=bearer("A"), kind="category")
    S("H2 create item invalid ETC", "POST", "/households/{H2}/items", token=bearer("A"), json=lambda c: {"location_id": c["L_H2"], "name": "x"})

    # ---------------- shopping items ----------------
    SH = "/households/{H1}/shopping-items"
    S("shopping list empty", "GET", SH, token=bearer("A"), kind="shopping")
    S("shopping create", "POST", SH, token=bearer("A"), json={"name": "  두부 ", "category": " fresh ", "quantity": "2", "unit": " 모 ", "memo": " 국산 "}, kind="shopping", save=put("S1", lambda b: b["id"]))
    S("shopping create defaults", "POST", SH, token=bearer("C"), json={"name": "휴지"}, kind="shopping", save=put("S2", lambda b: b["id"]))
    S("shopping create 3", "POST", SH, token=bearer("A"), json={"name": "식빵", "quantity": 0.5, "memo": "  "}, kind="shopping", save=put("S3", lambda b: b["id"]))
    S("shopping create 4", "POST", SH, token=bearer("A"), json={"name": "버터", "category": "DAIRY"}, kind="shopping", save=put("S4", lambda b: b["id"]))
    S("shopping create qty 0", "POST", SH, token=bearer("A"), json={"name": "x", "quantity": 0})
    S("shopping create qty neg string", "POST", SH, token=bearer("A"), json={"name": "x", "quantity": "-1"})
    S("shopping create blank name", "POST", SH, token=bearer("A"), json={"name": " "})
    S("shopping create long name", "POST", SH, token=bearer("A"), json={"name": "n" * 151})
    S("shopping create missing name", "POST", SH, token=bearer("A"), json={"quantity": 1})
    S("shopping create bad category", "POST", SH, token=bearer("A"), json={"name": "x", "category": "NOPE"})
    S("shopping create long memo", "POST", SH, token=bearer("A"), json={"name": "x", "memo": "m" * 501})
    S("shopping create name int", "POST", SH, token=bearer("A"), json={"name": 1})
    S("shopping create non-member", "POST", SH, token=bearer("D"), json={"name": "x"})
    S("shopping create non-member bad", "POST", SH, token=bearer("D"), json={})
    S("shopping list", "GET", SH, token=bearer("A"), kind="shopping")
    S("shopping purchase S1", "PATCH", SH + "/{S1}", token=bearer("C"), json={"is_purchased": True}, kind="shopping")
    S("shopping purchase S1 again", "PATCH", SH + "/{S1}", token=bearer("A"), json={"is_purchased": True}, kind="shopping")
    S("shopping purchase S2 (lax)", "PATCH", SH + "/{S2}", token=bearer("A"), json={"is_purchased": "yes"}, kind="shopping")
    S("shopping update memo/name", "PATCH", SH + "/{S3}", token=bearer("A"), json={"name": " 통밀식빵 ", "memo": "  ", "quantity": 1, "category": "processed"}, kind="shopping")
    S("shopping update memo set", "PATCH", SH + "/{S3}", token=bearer("A"), json={"memo": "주말"}, kind="shopping")
    S("shopping update memo null keeps", "PATCH", SH + "/{S3}", token=bearer("A"), json={"memo": None}, kind="shopping")
    S("shopping clear memo", "PATCH", SH + "/{S3}", token=bearer("A"), json={"clear_memo": True, "memo": "x"}, kind="shopping")
    S("shopping noop", "PATCH", SH + "/{S3}", token=bearer("A"), json={}, kind="shopping")
    S("shopping update bad qty", "PATCH", SH + "/{S3}", token=bearer("A"), json={"quantity": -2})
    S("shopping update bad category", "PATCH", SH + "/{S3}", token=bearer("A"), json={"category": "zzz"})
    S("shopping update bad bool", "PATCH", SH + "/{S3}", token=bearer("A"), json={"is_purchased": "perhaps"})
    S("shopping update nonexistent", "PATCH", SH + "/999999", token=bearer("A"), json={})
    S("shopping update bad id", "PATCH", SH + "/abc", token=bearer("A"), json={})
    S("shopping list mixed", "GET", SH, token=bearer("A"), kind="shopping")
    S("shopping unpurchase S2", "PATCH", SH + "/{S2}", token=bearer("A"), json={"is_purchased": False}, kind="shopping")
    S("shopping delete S4", "DELETE", SH + "/{S4}", token=bearer("A"))
    S("shopping delete S4 again", "DELETE", SH + "/{S4}", token=bearer("A"))
    S("shopping clear purchased", "POST", SH + "/clear-purchased", token=bearer("A"))
    S("shopping clear purchased none", "POST", SH + "/clear-purchased", token=bearer("A"))
    S("shopping clear-purchased PATCH", "PATCH", SH + "/clear-purchased", token=bearer("A"), json={})
    S("shopping clear-purchased GET", "GET", SH + "/clear-purchased", token=bearer("A"))
    S("shopping create 5", "POST", SH, token=bearer("A"), json={"name": "양파", "category": "FRESH", "quantity": 3, "unit": "개", "memo": "망"}, kind="shopping", save=put("S5", lambda b: b["id"]))
    S("move empty list", "POST", SH + "/move-to-inventory", token=bearer("A"), json={"items": []})
    S("move missing items", "POST", SH + "/move-to-inventory", token=bearer("A"), json={})
    S("move items not list", "POST", SH + "/move-to-inventory", token=bearer("A"), json={"items": {"a": 1}})
    S("move bad entry", "POST", SH + "/move-to-inventory", token=bearer("A"), json={"items": [{"shopping_item_id": "x"}]})
    S("move too many", "POST", SH + "/move-to-inventory", token=bearer("A"), json=lambda c: {"items": [{"shopping_item_id": c["S2"], "location_id": c["L_PANTRY"]}] * 51})
    S("move bad expiry_type", "POST", SH + "/move-to-inventory", token=bearer("A"), json=lambda c: {"items": [{"shopping_item_id": c["S2"], "location_id": c["L_PANTRY"], "expiry_type": "X"}]})
    S("move location other hh", "POST", SH + "/move-to-inventory", token=bearer("A"), json=lambda c: {"items": [{"shopping_item_id": c["S2"], "location_id": c["L_H2"]}]})
    S("move nonexistent shopping (atomic)", "POST", SH + "/move-to-inventory", token=bearer("A"), json=lambda c: {"items": [{"shopping_item_id": c["S2"], "location_id": c["L_PANTRY"]}, {"shopping_item_id": 999999, "location_id": c["L_PANTRY"]}]})
    S("shopping list after failed move", "GET", SH, token=bearer("A"), kind="shopping")
    S("move ok (dup ids)", "POST", SH + "/move-to-inventory", token=bearer("A"),
      json=lambda c: {"items": [{"shopping_item_id": c["S2"], "location_id": c["L_PANTRY"]}, {"shopping_item_id": c["S5"], "location_id": c["L_COOL"], "expiry_date": d(7), "expiry_type": "BEST_BEFORE"}, {"shopping_item_id": c["S2"], "location_id": c["L_COOL"]}]},
      kind="move", save=put("MOVED", lambda b: b["created_item_ids"]))
    S("move ok single", "POST", SH + "/move-to-inventory", token=bearer("A"), json=lambda c: {"items": [{"shopping_item_id": c["S3"], "location_id": c["L_PANTRY"], "expiry_date": None}]}, kind="move")
    S("shopping list after move", "GET", SH, token=bearer("A"), kind="shopping")
    S("items after move", "GET", "/households/{H1}/items", token=bearer("A"), params={"sort": "name"}, kind="item")
    S("shopping non-member list", "GET", SH, token=bearer("D"))

    # ---------------- location delete strategies ----------------
    LP = "/households/{H1}/locations"
    S("delete loc restrict non-empty children", "DELETE", LP + "/{L_FRIDGE}", token=bearer("A"))
    S("delete loc restrict non-empty items", "DELETE", LP + "/{L_PANTRY}", token=bearer("A"))
    S("delete loc bad strategy", "DELETE", LP + "/{L_PANTRY}", token=bearer("A"), params={"strategy": "nuke"})
    S("delete loc move no target", "DELETE", LP + "/{L_PANTRY}", token=bearer("A"), params={"strategy": "move"})
    S("delete loc move bad target id", "DELETE", LP + "/{L_PANTRY}", token=bearer("A"), params={"strategy": "move", "move_to_location_id": "x"})
    S("delete loc move into self", "DELETE", LP + "/{L_FRIDGE}", token=bearer("A"), params=lambda c: {"strategy": "move", "move_to_location_id": c["L_FRIDGE"]})
    S("delete loc move into descendant", "DELETE", LP + "/{L_FRIDGE}", token=bearer("A"), params=lambda c: {"strategy": "move", "move_to_location_id": c["L_LEFT"]})
    S("delete loc move other hh target", "DELETE", LP + "/{L_PANTRY}", token=bearer("A"), params=lambda c: {"strategy": "move", "move_to_location_id": c["L_H2"]})
    S("delete loc move pantry->balcony", "DELETE", LP + "/{L_PANTRY}", token=bearer("A"), params=lambda c: {"strategy": "move", "move_to_location_id": c["L_BAL"]})
    S("items after move-delete", "GET", "/households/{H1}/items", token=bearer("A"), params={"sort": "name"}, kind="item")
    S("delete loc move veg->cool (children move)", "DELETE", LP + "/{L_VEG}", token=bearer("A"), params=lambda c: {"strategy": "move", "move_to_location_id": c["L_COOL"]})
    S("tree after move-deletes", "GET", LP, token=bearer("A"), kind="location")
    # 사진이 있는 품목을 만들고 cascade 로 지운 뒤 파일 삭제 여부 확인
    S("photo-upload-url 3", "POST", "/households/{H1}/items/photo-upload-url", token=bearer("A"), json={"detail_size_bytes": 10, "thumb_size_bytes": 10},
      save=lambda c, b, _r: c.update({"P3_D": b["detail_image_key"], "P3_T": b["thumb_image_key"]}))
    S("media upload P3 detail", "PUT", lambda c: f"{API}/media/upload/{c['P3_D']}", token=bearer("A"), content=WEBP)
    S("media upload P3 thumb", "PUT", lambda c: f"{API}/media/upload/{c['P3_T']}", token=bearer("A"), content=WEBP)
    S("create item with photo in left", "POST", "/households/{H1}/items", token=bearer("A"),
      json=lambda c: {"location_id": c["L_LEFT"], "name": "포도", "detail_image_key": c["P3_D"], "thumb_image_key": c["P3_T"]}, kind="item")
    S("delete loc cascade fridge", "DELETE", LP + "/{L_FRIDGE}", token=bearer("A"), params={"strategy": "cascade"})
    S("media P3 detail deleted?", "GET", lambda c: f"{API}/media/{c['P3_D']}", token=bearer("A"))
    S("media P3 thumb deleted?", "GET", lambda c: f"{API}/media/{c['P3_T']}", token=bearer("A"))
    S("tree after cascade", "GET", LP, token=bearer("A"), kind="location")
    S("items after cascade (all statuses)", "GET", "/households/{H1}/items", token=bearer("A"), params={"status": "CONSUMED"}, kind="item")
    S("delete loc nonexistent", "DELETE", LP + "/{L_FRIDGE}", token=bearer("A"))
    S("delete loc restrict empty", "DELETE", LP + "/{L_BAL}", token=bearer("A"), params={"strategy": "cascade"})
    S("delete loc other hh", "DELETE", LP + "/{L_H2}", token=bearer("A"))
    S("delete loc non-member", "DELETE", "/households/{H2}/locations/{L_H2}", token=bearer("C"))

    # ---------------- activities ----------------
    AP = "/households/{H1}/activities"
    S("activities default", "GET", AP, token=bearer("A"), kind="activities", save=put("ACT_CUR", lambda b: b["next_cursor"]))
    S("activities page 2", "GET", AP, token=bearer("A"), params=lambda c: {"cursor": c["ACT_CUR"], "limit": 100}, kind="activities")
    S("activities limit 1", "GET", AP, token=bearer("A"), params={"limit": 1}, kind="activities")
    S("activities limit 100", "GET", AP, token=bearer("A"), params={"limit": 100}, kind="activities")
    S("activities cursor 1", "GET", AP, token=bearer("A"), params={"cursor": 1}, kind="activities")
    S("activities cursor huge", "GET", AP, token=bearer("A"), params={"cursor": 10**12, "limit": 3}, kind="activities")
    S("activities limit 0", "GET", AP, token=bearer("A"), params={"limit": 0})
    S("activities limit 101", "GET", AP, token=bearer("A"), params={"limit": 101})
    S("activities bad cursor", "GET", AP, token=bearer("A"), params={"cursor": "abc"})
    S("activities non-member", "GET", AP, token=bearer("D"))
    S("activities H2", "GET", "/households/{H2}/activities", token=bearer("A"), params={"limit": 100}, kind="activities")

    # ---------------- diagnostics ----------------
    DP = "/diagnostics/reports"
    secret_text = (
        "line1 Authorization: Bearer abc.def-ghi== end\n"
        "jwt eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.c2lnbmF0dXJlLXZhbHVl\n"
        'key sk-abcdefghijklmnop "password": "hunter2", refresh_token=xyz cookie: a=b\n'
        "mail me@example.com 끝"
    )
    S("diag create", "POST", DP, token=bearer("A"), json={"app_version": " 1.2.3 ", "device_model": " Pixel 9 ", "android_version": "15", "event_count": 3, "summary": "요약 me@example.com", "payload_text": secret_text}, kind="diag")
    S("diag create truncation", "POST", DP, token=bearer("C"), json={"app_version": "1.0", "payload_text": "가" * 500, "summary": "", "device_model": "   "}, kind="diag")
    S("diag create minimal", "POST", DP, token=bearer("D"), json={"app_version": "v", "payload_text": "x"}, kind="diag")
    S("diag create blank payload", "POST", DP, token=bearer("A"), json={"app_version": "1", "payload_text": "    "})
    S("diag create empty payload", "POST", DP, token=bearer("A"), json={"app_version": "1", "payload_text": ""})
    S("diag create missing app_version", "POST", DP, token=bearer("A"), json={"payload_text": "x"})
    S("diag create event_count 501", "POST", DP, token=bearer("A"), json={"app_version": "1", "payload_text": "x", "event_count": 501})
    S("diag create event_count str", "POST", DP, token=bearer("A"), json={"app_version": "1", "payload_text": "x", "event_count": "7"}, kind="diag")
    S("diag create long summary", "POST", DP, token=bearer("A"), json={"app_version": "1", "payload_text": "x", "summary": "s" * 301})
    S("diag create no auth", "POST", DP, json={"app_version": "1", "payload_text": "x"})
    S("diag list own", "GET", DP, token=bearer("A"), kind="diag")
    S("diag list inbox key", "GET", DP, headers={"X-Inbox-Key": INBOX_KEY}, kind="diag")
    S("diag list inbox key + limit", "GET", DP, headers={"X-Inbox-Key": f"  {INBOX_KEY} "}, params={"limit": 2}, kind="diag")
    S("diag list bad inbox key", "GET", DP, headers={"X-Inbox-Key": "wrong"}, token=bearer("A"))
    S("diag list empty inbox key", "GET", DP, headers={"X-Inbox-Key": ""}, token=bearer("A"))
    S("diag list limit 51", "GET", DP, token=bearer("A"), params={"limit": 51})
    S("diag list limit 0", "GET", DP, token=bearer("A"), params={"limit": 0})
    S("diag list no auth", "GET", DP)
    r.both(lambda s: s.sql("UPDATE diagnostic_reports SET expires_at = now() - interval '1 second' WHERE user_id = %s", (s.ctx["uid_d"],)))
    S("diag list after expiry", "GET", DP, headers={"X-Inbox-Key": INBOX_KEY}, kind="diag")

    # ---------------- feedback ----------------
    FP = "/feedback"
    S("feedback create", "POST", FP, token=bearer("A"), json={"category": "BUG", "title": " 버튼 안됨 ", "content": "password=abc 눌러도 반응 없음", "app_version": " 1.0.0 "}, kind="feedback", save=put("F1", lambda b: b["id"]))
    S("feedback create default cat", "POST", FP, token=bearer("C"), json={"title": "다크모드", "content": "원해요"}, kind="feedback", save=put("F2", lambda b: b["id"]))
    S("feedback create bad category", "POST", FP, token=bearer("A"), json={"category": "bug", "title": "t", "content": "c"})
    S("feedback create blank title", "POST", FP, token=bearer("A"), json={"title": "   ", "content": "c"})
    S("feedback create long title", "POST", FP, token=bearer("A"), json={"title": "t" * 121, "content": "c"})
    S("feedback create long app_version", "POST", FP, token=bearer("A"), json={"title": "t", "content": "c", "app_version": "v" * 65})
    S("feedback create missing content", "POST", FP, token=bearer("A"), json={"title": "t"})
    S("feedback list own", "GET", FP, token=bearer("A"), kind="feedback")
    S("feedback list inbox", "GET", FP, headers={"X-Inbox-Key": INBOX_KEY}, kind="feedback")
    S("feedback list status filter", "GET", FP, headers={"X-Inbox-Key": INBOX_KEY}, params={"status": "OPEN", "limit": 1}, kind="feedback")
    S("feedback list bad status", "GET", FP, token=bearer("A"), params={"status": "CLOSED"})
    S("feedback list limit 101", "GET", FP, token=bearer("A"), params={"limit": 101})
    S("feedback patch own", "PATCH", FP + "/{F1}", token=bearer("A"), json={"status": "IN_PROGRESS"}, kind="feedback")
    S("feedback patch own same", "PATCH", FP + "/{F1}", token=bearer("A"), json={"status": "IN_PROGRESS"}, kind="feedback")
    S("feedback patch other's", "PATCH", FP + "/{F2}", token=bearer("A"), json={"status": "DONE"})
    S("feedback patch inbox", "PATCH", FP + "/{F2}", headers={"X-Inbox-Key": INBOX_KEY}, json={"status": "DONE"}, kind="feedback")
    S("feedback patch bad status", "PATCH", FP + "/{F1}", token=bearer("A"), json={"status": "done"})
    S("feedback patch nonexistent", "PATCH", FP + "/999999", token=bearer("A"), json={"status": "DONE"})
    S("feedback patch bad id", "PATCH", FP + "/abc", token=bearer("A"), json={"status": "DONE"})
    S("feedback delete other's", "DELETE", FP + "/{F2}", token=bearer("A"))
    S("feedback delete nonexistent", "DELETE", FP + "/999999", token=bearer("A"))
    S("feedback delete inbox key only", "DELETE", FP + "/{F1}", headers={"X-Inbox-Key": INBOX_KEY})
    S("feedback delete own", "DELETE", FP + "/{F1}", token=bearer("A"))
    S("feedback list after delete", "GET", FP, headers={"X-Inbox-Key": INBOX_KEY}, kind="feedback")

    # ---------------- releases ----------------
    RP = "/releases/android/latest"
    S("release latest none", "GET", RP, token=bearer("A"))
    S("release apk none", "GET", RP + ".apk", token=bearer("A"))
    S("release latest no auth", "GET", RP)
    apk = b"PK\x03\x04" + b"fake-apk" * 100
    (releases_dir / "app-release-12.apk").write_bytes(apk)
    (releases_dir / "latest.json").write_text(json.dumps({"versionCode": 12, "versionName": " 1.12.0 ", "latestFileName": "app-release-12.apk", "sha256": "AB" * 32}))
    S("health with release", "GET", "/health")
    S("release latest", "GET", RP, token=bearer("A"))
    S("release apk download", "GET", RP + ".apk", token=bearer("A"), cmp_headers=("content-disposition", "cache-control", "x-content-type-options", "content-length"))
    S("release apk download identity", "GET", RP + ".apk", token=bearer("A"), headers={"Accept-Encoding": "identity"},
      cmp_headers=("content-disposition", "cache-control", "content-length", "accept-ranges"))
    S("release apk range", "GET", RP + ".apk", token=bearer("A"), headers={"Accept-Encoding": "identity", "Range": "bytes=0-9"},
      cmp_headers=("content-range", "content-length"))
    S("release apk bad range", "GET", RP + ".apk", token=bearer("A"), headers={"Accept-Encoding": "identity", "Range": "bytes=5000-6000"},
      cmp_headers=("content-range",))
    (releases_dir / "latest.json").write_text(json.dumps({"versionCode": "13", "fileName": "app-release-12.apk", "sha256": "nothex", "sizeBytes": "77"}))
    S("release latest str code + size", "GET", RP, token=bearer("A"))
    S("health str code", "GET", "/health")
    (releases_dir / "latest.json").write_text(json.dumps({"versionCode": 14.0, "versionName": 1.5, "latestFileName": "app-release-12.apk", "sizeBytes": 0}))
    S("release latest float code", "GET", RP, token=bearer("A"))
    S("health float code", "GET", "/health")
    (releases_dir / "latest.json").write_text(json.dumps({"versionCode": 15, "latestFileName": "../evil.apk"}))
    S("release latest unsafe name", "GET", RP, token=bearer("A"))
    S("release apk unsafe name", "GET", RP + ".apk", token=bearer("A"))
    S("health unsafe name", "GET", "/health")
    (releases_dir / "latest.json").write_text(json.dumps({"versionCode": 16, "latestFileName": "missing.apk"}))
    S("release latest missing apk", "GET", RP, token=bearer("A"))
    S("release apk missing", "GET", RP + ".apk", token=bearer("A"))
    (releases_dir / "latest.json").write_text("{not json")
    S("release latest broken json", "GET", RP, token=bearer("A"))
    S("health broken json", "GET", "/health")
    (releases_dir / "latest.json").write_text(json.dumps({"versionCode": True, "latestFileName": "app-release-12.apk"}))
    S("release latest bool code", "GET", RP, token=bearer("A"))
    S("health bool code", "GET", "/health")

    # ---------------- 확인용(차이가 예상되는 관대한 파싱 probe; 별도 가구에서 실행) ----------------
    S("probe household", "POST", "/households", token=bearer("A"), json={"name": "probe", "create_default_locations": False}, kind="household", save=put("HP", lambda b: b["id"]))
    S("probe location", "POST", "/households/{HP}/locations", token=bearer("A"), json={"name": "p"}, kind="location", save=put("LP1", lambda b: b["id"]))
    PP = "/households/{HP}"
    probe_n = iter(range(1, 1000))
    _S = S

    def S(name, method, path, **kw):  # noqa: N802 - probe: 한쪽만 생성될 수 있으므로 top-level id 네임스페이스를 단계별로 분리
        if "kind" in kw:
            kw["kind"] = f"probe{next(probe_n)}_{kw['kind']}"
        return _S(name, method, path, **kw)

    S("probe loc storage_type null", "POST", PP + "/locations", token=bearer("A"), json={"name": "n1", "storage_type": None}, kind="location")
    S("probe loc sort_order null", "POST", PP + "/locations", token=bearer("A"), json={"name": "n2", "sort_order": None}, kind="location")
    S("probe loc sort_order '3'", "POST", PP + "/locations", token=bearer("A"), json={"name": "n3", "sort_order": "3"}, kind="location")
    S("probe loc parent_id '1' string", "POST", PP + "/locations", token=bearer("A"), json=lambda c: {"name": "n4", "parent_id": str(c["LP1"])}, kind="location")
    S("probe category sort_order '2'", "POST", PP + "/categories", token=bearer("A"), json={"name": "c1", "sort_order": "2"}, kind="category")
    S("probe item location_id string", "POST", PP + "/items", token=bearer("A"), json=lambda c: {"location_id": str(c["LP1"]), "name": "i1"}, kind="item")
    S("probe item datetime expiry", "POST", PP + "/items", token=bearer("A"), json=lambda c: {"location_id": c["LP1"], "name": "i2", "expiry_date": "2026-12-20T00:00:00"}, kind="item")
    S("probe item quantity bool", "POST", PP + "/items", token=bearer("A"), json=lambda c: {"location_id": c["LP1"], "name": "i3", "quantity": True}, kind="item")
    S("probe item quantity 1e-3", "POST", PP + "/items", token=bearer("A"), json=lambda c: {"location_id": c["LP1"], "name": "i4", "quantity": 0.001}, kind="item")
    S("probe item quantity exp", "POST", PP + "/items", token=bearer("A"), json=lambda c: {"location_id": c["LP1"], "name": "i5", "quantity": 1e2}, kind="item")
    S("probe item expiry_type null", "POST", PP + "/items", token=bearer("A"), json=lambda c: {"location_id": c["LP1"], "name": "i6", "expiry_type": None})
    S("probe item extra field", "POST", PP + "/items", token=bearer("A"), json=lambda c: {"location_id": c["LP1"], "name": "i7", "bogus": 1}, kind="item")
    S("probe household array body", "POST", "/households", token=bearer("A"), json=["배열집", False], kind="household")
    S("probe consume array body", "POST", PP + "/items/999999/consume", token=bearer("A"), json=[1])
    S("probe update clear_memo string", "PATCH", PP + "/items/999999", token=bearer("A"), json={"clear_memo": "true"})
    S("probe update location change_parent string", "PATCH", PP + "/locations/{LP1}", token=bearer("A"), json={"change_parent": "true"}, kind="location")
    S("probe invite expires float 2.0", "POST", PP + "/invites", token=bearer("A"), json={"expires_in_hours": 2.0}, kind="invite")
    S("probe shopping qty int-string", "POST", PP + "/shopping-items", token=bearer("A"), json={"name": "s", "quantity": "3"}, kind="shopping")
    S("probe consume amount string", "POST", PP + "/items/999999/consume", token=bearer("A"), json={"amount": "1"})
    S("probe text/plain json body", "POST", "/households", token=bearer("A"), content=b'{"name": "plain"}', headers={"Content-Type": "text/plain"}, kind="household")
    S("probe no content-type json body", "POST", "/auth/dev-login", content=b'{"nickname": "zed"}', kind="token")

    S = _S
    # ---------------- rate limit (diagnostic_report bucket: diag + feedback, 40/min) ----------------
    for i in range(30):
        # 모두 유효한 본문으로 보낸다. (Rust 는 깨진 JSON 요청도 버킷에 세지만 FastAPI 는 본문 파싱 실패 시
        # 의존성 실행 전에 422 를 내므로 세지 않는다 — 별도 deviation 으로 보고)
        res = S(f"rate-limit burst #{i + 1}", "POST", FP, token=bearer("C"), json={"title": f"t{i}", "content": "c"}, kind="feedback")
        if res[0].status == 429 and res[1].status == 429:
            break


def schema_snapshot(srv: Server) -> set[tuple]:
    cols = srv.sql(
        "SELECT 'col', table_name, column_name, data_type, COALESCE(character_maximum_length, -1), "
        "COALESCE(numeric_precision, -1), COALESCE(numeric_scale, -1), is_nullable, "
        "regexp_replace(COALESCE(column_default, ''), 'nextval\\(.*\\)', 'nextval') , is_identity "
        "FROM information_schema.columns WHERE table_schema = 'public'"
    )
    idx = srv.sql("SELECT 'idx', tablename, indexname, indexdef FROM pg_indexes WHERE schemaname = 'public'")
    cons = srv.sql(
        "SELECT 'con', conrelid::regclass::text, conname, pg_get_constraintdef(oid) FROM pg_constraint "
        "WHERE connamespace = 'public'::regnamespace"
    )
    return {tuple(str(x) for x in r) for r in cols + idx + cons}


def compare_schemas(py: Server, rs: Server) -> list[str]:
    a, b = schema_snapshot(py), schema_snapshot(rs)
    print(f"[schema] snapshot rows: python={len(a)} rust={len(b)}")
    out = [f"only python: {x}" for x in sorted(a - b)] + [f"only rust:   {x}" for x in sorted(b - a)]
    return out


# ---------------------------------------------------------------------------
# main
# ---------------------------------------------------------------------------


def main() -> int:  # noqa: PLR0915
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--build", action="store_true")
    ap.add_argument("--rust-bin")
    ap.add_argument("--keep", action="store_true")
    ap.add_argument("--only")
    ap.add_argument("-v", "--verbose", action="store_true")
    args = ap.parse_args()

    rand = secrets.token_hex(4)
    tmp = Path(tempfile.mkdtemp(prefix=f"parity_{rand}_"))
    releases_dir = tmp / "releases"
    releases_dir.mkdir()
    rs_cwd = tmp / "rs_cwd"
    rs_cwd.mkdir()
    py = Server("python", f"http://127.0.0.1:{PY_PORT}", f"parity_py_{rand}", "", tmp / "media_py")
    rs = Server("rust", f"http://127.0.0.1:{RS_PORT}", f"parity_rs_{rand}", "", tmp / "media_rs")
    for s in (py, rs):
        s.media_dir.mkdir()

    procs: list[subprocess.Popen] = []
    created_dbs: list[str] = []
    exit_code = 1
    try:
        rust_bin = find_rust_bin(args)
        for s in (py, rs):
            admin_sql(f'CREATE DATABASE "{s.db}"')
            created_dbs.append(s.db)
        print(f"[setup] databases {py.db}, {rs.db}; tmp {tmp}", flush=True)

        py_env = common_env(releases_dir, py.media_dir)
        py_env.update({"DB_PROVIDER": "postgres", "DATABASE_URL": f"postgresql+psycopg://postgres@localhost:5432/{py.db}"})
        subprocess.run([sys.executable, "-m", "alembic", "upgrade", "head"], cwd=PY_DIR, env=py_env, check=True,
                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        py.log_path = tmp / "python.log"
        py.proc = subprocess.Popen(
            [sys.executable, "-m", "uvicorn", "app.main:app", "--host", "127.0.0.1", "--port", str(PY_PORT)],
            cwd=PY_DIR, env=py_env, stdout=open(py.log_path, "wb"), stderr=subprocess.STDOUT, start_new_session=True,
        )
        procs.append(py.proc)

        rs_env = common_env(releases_dir, rs.media_dir)
        rs_env.update({"DB_PROVIDER": "postgres", "DATABASE_URL": f"postgres://postgres@localhost:5432/{rs.db}", "PORT": str(RS_PORT), "HOST": "127.0.0.1"})
        rs.log_path = tmp / "rust.log"
        rs.proc = subprocess.Popen([str(rust_bin)], cwd=rs_cwd, env=rs_env, stdout=open(rs.log_path, "wb"), stderr=subprocess.STDOUT, start_new_session=True)
        procs.append(rs.proc)
        print(f"[setup] rust binary {rust_bin}", flush=True)

        wait_healthy(py)
        wait_healthy(rs)
        for s in (py, rs):
            # keep-alive 비활성화: uvicorn 은 처리되지 않은 예외(500) 후 연결을 끊으므로 재사용 시 RST 가 난다
            s.client = httpx.Client(base_url=s.base, timeout=60, follow_redirects=False,
                                    limits=httpx.Limits(max_keepalive_connections=0))
        print("[setup] both servers healthy; running scenario\n", flush=True)

        runner = Runner(py, rs, args)
        schema_diff = compare_schemas(py, rs)
        try:
            scenario(runner, releases_dir)
        except Exception:  # noqa: BLE001
            print("\n[scenario aborted]")
            traceback.print_exc()

        total = len(runner.records)
        ok = sum(1 for x in runner.records if x.ok)
        print(f"\n===== SUMMARY: {ok}/{total} steps match ({(100.0 * ok / total) if total else 0:.1f}%), {total - ok} mismatch(es) =====")
        for x in runner.records:
            if not x.ok:
                print(f"  #{x.idx:03d} {x.name}: {x.note}")
        if schema_diff:
            print(f"[schema] {len(schema_diff)} difference(s) between alembic (python) and Rust migrations:")
            for line in schema_diff[:40]:
                print("   ", line)
        else:
            print("[schema] alembic and Rust migrations produce identical columns/indexes/constraints")
        for s in (py, rs):
            if s.log_path and s.log_path.exists():
                txt = s.log_path.read_text(errors="replace")
                n = txt.count("Traceback") + txt.count("Unhandled error") + txt.count("panicked")
                if n:
                    print(f"[note] {s.name} log has {n} unhandled error trace(s): {s.log_path}")
        exit_code = 0 if ok == total else 2
    finally:
        for s in (py, rs):
            if s.client is not None:
                s.client.close()
        if not args.keep:
            for p in procs:
                try:
                    os.killpg(p.pid, signal.SIGTERM)
                except ProcessLookupError:
                    pass
            for p in procs:
                try:
                    p.wait(timeout=10)
                except subprocess.TimeoutExpired:
                    os.killpg(p.pid, signal.SIGKILL)
            for name in created_dbs:
                try:
                    admin_sql(f'DROP DATABASE IF EXISTS "{name}" WITH (FORCE)')
                except Exception as e:  # noqa: BLE001
                    print(f"[cleanup] failed to drop {name}: {e}")
            shutil.rmtree(tmp, ignore_errors=True)
        else:
            print(f"[keep] processes {[p.pid for p in procs]}, dbs {created_dbs}, tmp {tmp}")
    return exit_code


if __name__ == "__main__":
    sys.exit(main())
