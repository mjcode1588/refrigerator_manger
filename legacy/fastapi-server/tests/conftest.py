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


@pytest.fixture(autouse=True)
def _clear_link_cache() -> None:
    """Phase 268: 찾은 레시피 링크의 기억은 프로세스 전역이다 — 테스트 사이에 남지 않게 비운다."""
    from app.services import menu_links

    menu_links.LINK_CACHE.clear()


@pytest.fixture
def no_partial_fill(monkeypatch: pytest.MonkeyPatch) -> None:
    """Phase 267: 쓸 메뉴가 하나 남았을 때 실제 요리 목록의 후보로 모자란 자리를 채우는 동작을 끈다.

    그 전 Phase 의 테스트(다시 생성·등급 올림·실행 요약·워커 응답)는 "메뉴 하나가 남은 장면"으로
    다른 동작을 본다. 그 장면을 그대로 두려고 쓴다 — 쓸 메뉴가 하나도 없을 때 대신 만드는 동작
    (Phase 251·252)은 그대로다. 채우는 동작 자체는 `test_phase267_worker.py` 가 본다."""
    from app.core.config import settings

    monkeypatch.setattr(settings, "ai_catalog_partial_fill_enabled", False)


def pytest_addoption(parser: pytest.Parser) -> None:
    parser.addoption(
        "--run-live-ai",
        action="store_true",
        default=False,
        help="Run Tier 4 live_ai smoke tests against real OpenAI API.",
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


@pytest.fixture(autouse=True)
def _block_youtube_network(monkeypatch: pytest.MonkeyPatch) -> None:
    """Phase 23: 테스트에서 실제 YouTube oEmbed/Data API 네트워크 호출을 차단한다.

    기본 oEmbed 검증기는 '일시 장애(None)'로 응답하고, 로컬 .env의 YOUTUBE_API_KEY도 무시한다.
    검증 동작이 필요한 테스트는 `youtube_verifier`를 직접 주입하거나 다시 monkeypatch 한다.
    """
    from app.core.config import settings

    monkeypatch.setattr(
        "app.services.menu_agent.fetch_youtube_oembed",
        lambda _video_id, timeout_seconds=None: (None, None),
    )
    monkeypatch.setattr(settings, "youtube_api_key", "")
    # Phase 24: 로컬 .env의 GEMINI_API_KEY로 실제 Gemini가 호출되지 않도록 차단하고,
    # 테스트 간 프로세스 전역 무료 한도 예약이 남지 않도록 초기화한다.
    monkeypatch.setattr(settings, "gemini_api_key", "")
    from app.services.ai_quota import reset_reservations_for_tests

    reset_reservations_for_tests()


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
