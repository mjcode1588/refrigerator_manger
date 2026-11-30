from collections.abc import Generator

import pytest
from fastapi.testclient import TestClient
from sqlalchemy import Engine
from sqlalchemy.orm import Session, sessionmaker

from app.core.config import DbProvider, Settings
from app.db.base import Base
from app.db.engine import create_db_engine
from app.db.models import (  # noqa: F401
    ActivityLog,
    Household,
    HouseholdMember,
    InviteCode,
    Item,
    RefreshToken,
    SocialAccount,
    StorageLocation,
    User,
)
from app.db.session import get_db
from app.main import create_app


def pytest_addoption(parser: pytest.Parser) -> None:
    parser.addoption(
        "--run-live-ai",
        action="store_true",
        default=False,
        help="Run Tier 4 live_ai smoke tests against real OpenAI API and daiso-mcp.",
    )


def pytest_collection_modifyitems(
    config: pytest.Config,
    items: list[pytest.Item],
) -> None:
    if config.getoption("--run-live-ai"):
        return
    skip_live = pytest.mark.skip(reason="Pass --run-live-ai to run live_ai smoke tests.")
    for item in items:
        if "live_ai" in item.keywords:
            item.add_marker(skip_live)


@pytest.fixture()
def sqlite_engine() -> Generator[Engine, None, None]:
    cfg = Settings(
        db_provider=DbProvider.SQLITE,
        database_url="sqlite:///:memory:",
    )
    engine = create_db_engine(cfg)
    Base.metadata.create_all(bind=engine)
    yield engine
    Base.metadata.drop_all(bind=engine)
    engine.dispose()


@pytest.fixture()
def db_session(sqlite_engine: Engine) -> Generator[Session, None, None]:
    testing_session_local = sessionmaker(
        bind=sqlite_engine,
        autocommit=False,
        autoflush=False,
        expire_on_commit=False,
    )
    session = testing_session_local()
    try:
        yield session
    finally:
        session.close()


@pytest.fixture()
def client(sqlite_engine: Engine) -> TestClient:
    testing_session_local = sessionmaker(
        bind=sqlite_engine,
        autocommit=False,
        autoflush=False,
        expire_on_commit=False,
    )
    app = create_app()
    app.state.db_engine = sqlite_engine
    app.state.db_provider = DbProvider.SQLITE

    def override_get_db() -> Generator[Session, None, None]:
        session = testing_session_local()
        try:
            yield session
        finally:
            session.close()

    app.dependency_overrides[get_db] = override_get_db
    return TestClient(app)
