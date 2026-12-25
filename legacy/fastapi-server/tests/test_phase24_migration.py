"""Phase 24: Alembic 0011_add_ai_usage_logs revision consistency and SQLite upgrade/downgrade."""

from __future__ import annotations

import importlib.util
import logging
from collections.abc import Iterator
from pathlib import Path

import pytest
from alembic.config import Config
from alembic.script import ScriptDirectory
from sqlalchemy import create_engine, inspect

from alembic import command
from app.core.config import settings
from app.db.models import AiUsageLog

SERVER_DIR = Path(__file__).resolve().parents[1]
MIGRATION = SERVER_DIR / "alembic" / "versions" / "0011_add_ai_usage_logs.py"


@pytest.fixture(autouse=True)
def _restore_logging() -> Iterator[None]:
    """Phase 233: alembic/env.py 의 fileConfig 가 바꾼 로깅 설정을 테스트 뒤에 되돌린다.

    fileConfig 는 이미 만들어진 로거(app.worker 등)를 모두 disabled 로 만들고 루트 핸들러·레벨을
    바꾼다. 되돌리지 않으면 이 파일보다 늦게 실행되는 caplog 테스트가 로그를 받지 못해 실패한다
    (지금은 이 파일이 CI 선택에서 맨 마지막이라 드러나지 않았을 뿐).
    """
    root = logging.getLogger()
    loggers = [lg for lg in root.manager.loggerDict.values() if isinstance(lg, logging.Logger)]
    disabled = {lg: lg.disabled for lg in loggers}
    levels = {lg: lg.level for lg in loggers}
    root_level, root_handlers = root.level, list(root.handlers)
    yield
    for lg in root.manager.loggerDict.values():
        if isinstance(lg, logging.Logger):
            lg.disabled = disabled.get(lg, False)
            if lg in levels:
                lg.setLevel(levels[lg])
    root.setLevel(root_level)
    root.handlers[:] = root_handlers


def _alembic_config() -> Config:
    cfg = Config(str(SERVER_DIR / "alembic.ini"))
    cfg.set_main_option("script_location", str(SERVER_DIR / "alembic"))
    return cfg


def test_revision_ids_fit_alembic_version_column() -> None:
    script = ScriptDirectory.from_config(_alembic_config())
    heads = script.get_heads()
    assert heads == ["0011_add_ai_usage_logs"]
    for rev in script.walk_revisions():
        assert len(rev.revision) <= 32, rev.revision
    rev = script.get_revision("0011_add_ai_usage_logs")
    assert rev is not None and rev.down_revision == "0010_add_feature_requests"

    spec = importlib.util.spec_from_file_location("m0011", MIGRATION)
    assert spec is not None and spec.loader is not None
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    assert module.revision == "0011_add_ai_usage_logs"


def test_orm_model_matches_doc_columns_and_indexes() -> None:
    table = AiUsageLog.__table__
    assert table.name == "ai_usage_logs"
    assert {c.name for c in table.columns} == {
        "id", "household_id", "recommendation_id", "provider", "model_name", "task_role",
        "input_tokens", "output_tokens", "total_tokens", "search_calls", "created_at",
    }
    index_cols = {tuple(c.name for c in ix.columns) for ix in table.indexes}
    assert ("provider", "created_at") in index_cols
    assert ("household_id", "created_at") in index_cols
    assert table.c.household_id.nullable and table.c.recommendation_id.nullable
    for fk in table.foreign_keys:
        assert fk.ondelete == "SET NULL"


def test_sqlite_upgrade_and_downgrade(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    db_url = f"sqlite:///{(tmp_path / 'mig.db').as_posix()}"
    monkeypatch.setattr(settings, "database_url", db_url)
    cfg = _alembic_config()
    command.upgrade(cfg, "head")

    engine = create_engine(db_url)
    try:
        insp = inspect(engine)
        assert "ai_usage_logs" in insp.get_table_names()
        indexes = {
            ix["name"]: tuple(ix["column_names"]) for ix in insp.get_indexes("ai_usage_logs")
        }
        assert indexes["ix_ai_usage_logs_provider_created"] == ("provider", "created_at")
        assert indexes["ix_ai_usage_logs_household_created"] == ("household_id", "created_at")

        command.downgrade(cfg, "0010_add_feature_requests")
        assert "ai_usage_logs" not in inspect(engine).get_table_names()
    finally:
        engine.dispose()
