"""Phase 106: the `ai-worker` service in `server/compose.prod.yml` gets only what the worker reads.

- no `env_file` (it used to receive the whole `server/.env`, incl. JWT/DB/registration/inbox keys);
- none of `JWT_SECRET_KEY`, `DATABASE_URL`, `FAMILY_REGISTRATION_CODE`, `INBOX_READ_KEY`;
- every `Settings` field read by the modules `app.worker` imports is passed as `${KEY-default}`
  (no colon: an empty value in `.env` stays empty, a missing key gets the default — the same as
  `env_file`), and the default equals the `Settings` default;
- the worker starts in production mode with only these variables (no JWT/DB settings needed).
"""

from __future__ import annotations

import json
import os
import re
import subprocess
import sys
from pathlib import Path

import yaml

from app.core.config import Settings

WORKER_ROOT = Path(__file__).resolve().parents[1]
COMPOSE_FILE = WORKER_ROOT.parents[1] / "server" / "compose.prod.yml"
FORBIDDEN = ("JWT_SECRET_KEY", "DATABASE_URL", "FAMILY_REGISTRATION_CODE", "INBOX_READ_KEY")
# `settings.<property>` → the field(s) it reads
PROPERTY_FIELDS = {
    "openai_fallback_models_list": "openai_fallback_models",
    "gemini_fallback_models_list": "gemini_fallback_models",
    "is_production": "app_env",
}
PASSTHROUGH = re.compile(r"^\$\{([A-Z0-9_]+)-(.*)\}$")


def _worker_service() -> dict:
    data = yaml.safe_load(COMPOSE_FILE.read_text(encoding="utf-8"))
    return data["services"]["ai-worker"]


def _worker_environment() -> dict[str, str]:
    env = _worker_service().get("environment")
    assert isinstance(env, dict), "ai-worker environment must be a KEY: value mapping"
    return {str(k): str(v) for k, v in env.items()}


def _settings_read_by_worker() -> set[str]:
    """Settings fields referenced (`settings.<name>`) by every `app.*` module the worker imports.

    Runs in a fresh interpreter so modules imported by other tests (app.main etc.) don't count."""
    code = (
        "import json, sys\n"
        "import app.worker\n"
        "print(json.dumps(sorted(m.__file__ for n, m in list(sys.modules.items())\n"
        "    if (n == 'app' or n.startswith('app.')) and getattr(m, '__file__', None))))\n"
    )
    out = subprocess.run(
        [sys.executable, "-c", code],
        cwd=WORKER_ROOT,
        capture_output=True,
        text=True,
        check=True,
    ).stdout
    files = json.loads(out.strip().splitlines()[-1])
    assert any(f.endswith("worker.py") for f in files)
    names: set[str] = set()
    for f in files:
        names |= set(re.findall(r"\bsettings\.(\w+)", Path(f).read_text(encoding="utf-8")))
    fields: set[str] = set()
    for name in names:
        field = PROPERTY_FIELDS.get(name, name)
        assert field in Settings.model_fields, (
            f"settings.{name} is not a Settings field; map it in PROPERTY_FIELDS"
        )
        fields.add(field)
    return fields


def test_ai_worker_has_no_env_file() -> None:
    assert "env_file" not in _worker_service()


def test_ai_worker_does_not_receive_unused_secrets() -> None:
    env = _worker_environment()
    text = json.dumps(env)
    for key in FORBIDDEN:
        assert key not in env
        assert key not in text


def test_ai_worker_environment_matches_settings_read_by_worker() -> None:
    env = _worker_environment()
    expected = {name.upper() for name in _settings_read_by_worker()}
    missing = expected - set(env)
    extra = set(env) - expected
    assert not missing, f"worker reads these but compose does not pass them: {sorted(missing)}"
    assert not extra, f"compose passes these but the worker does not read them: {sorted(extra)}"
    # the documented worker variables (backend-setup 4·9, ai-menu 2.6) are among them
    for key in (
        "OPENAI_API_KEY",
        "GEMINI_API_KEY",
        "AI_MENU_TIMEOUT_SECONDS",
        "PY_AI_WORKER_TOKEN",
        "PY_AI_WORKER_MAX_CONCURRENCY",
        "PY_AI_WORKER_MAX_BODY_BYTES",
        "APP_ENV",
    ):
        assert key in env


def test_ai_worker_no_longer_receives_removed_pipeline_settings() -> None:
    """Phase 268: 워커는 그래프 하나만 돌린다 — 경로 선택(`AI_MENU_PIPELINE`)과 DeepAgents 총괄
    에이전트의 되풀이 상한(`AI_MENU_RECURSION_LIMIT`)을 읽지 않으므로 넘기지 않는다. 결정 방식
    (`AI_DECISION_MODE`)은 받되 무시한다(rules 가 아니면 시작할 때 알린다)."""
    env = _worker_environment()
    assert "AI_MENU_PIPELINE" not in env and "AI_MENU_RECURSION_LIMIT" not in env
    assert "AI_DECISION_MODE" in env


def test_ai_worker_defaults_equal_settings_defaults() -> None:
    for key, value in _worker_environment().items():
        match = PASSTHROUGH.match(value)
        assert match, f"{key}: use '${{{key}-<default>}}' (got {value!r})"
        assert match.group(1) == key, f"{key} interpolates another variable {match.group(1)}"
        field = key.lower()
        parsed = Settings(_env_file=None, **{field: match.group(2)})
        assert getattr(parsed, field) == Settings.model_fields[field].default, (
            f"{key}: compose default {match.group(2)!r} != Settings default"
        )


def test_worker_starts_in_production_with_only_compose_variables(tmp_path: Path) -> None:
    env = {"PATH": os.environ.get("PATH", ""), "PYTHONPATH": str(WORKER_ROOT)}
    for key, value in _worker_environment().items():
        env[key] = PASSTHROUGH.match(value).group(2)  # type: ignore[union-attr]
    env["APP_ENV"] = "production"
    env["PY_AI_WORKER_TOKEN"] = "x" * 32
    code = (
        "from fastapi.testclient import TestClient\n"
        "from app.worker import app\n"
        "with TestClient(app) as client:\n"
        "    assert client.get('/healthz').json() == {'status': 'ok'}\n"
        "print('ok')\n"
    )
    result = subprocess.run(
        # cwd 는 빈 임시 폴더: 로컬 개발용 .env(pydantic env_file)를 읽지 않게
        [sys.executable, "-c", code], cwd=tmp_path, env=env, capture_output=True, text=True
    )
    assert result.returncode == 0, result.stderr
    assert result.stdout.strip().endswith("ok")
