import pytest
from fastapi.testclient import TestClient

from app.core.config import Settings
from app.core.config import settings as global_settings


def _login(client: TestClient, nickname: str) -> dict:
    res = client.post("/api/v1/auth/dev-login", json={"nickname": nickname})
    assert res.status_code == 200, res.text
    return res.json()


def _auth(token: str) -> dict[str, str]:
    return {"Authorization": f"Bearer {token}"}


def test_production_rejects_weak_settings() -> None:
    with pytest.raises(RuntimeError):
        Settings(app_env="production", allow_dev_login=False).validate_production_security()
    with pytest.raises(RuntimeError):
        Settings(
            app_env="production", jwt_secret_key="x" * 64, allow_dev_login=True
        ).validate_production_security()
    with pytest.raises(RuntimeError):
        Settings(
            app_env="production",
            jwt_secret_key="x" * 64,
            allow_dev_login=False,
            family_registration_code="short",
        ).validate_production_security()
    Settings(
        app_env="production", jwt_secret_key="x" * 64, allow_dev_login=False
    ).validate_production_security()
    Settings(
        app_env="production",
        jwt_secret_key="x" * 64,
        allow_dev_login=False,
        family_registration_code="our-home-secret-2026",
    ).validate_production_security()
    Settings(app_env="local").validate_production_security()


def test_refresh_reuse_revokes_all_tokens(client: TestClient) -> None:
    tokens = _login(client, "reuse")
    old_refresh = tokens["refresh_token"]
    rotated = client.post("/api/v1/auth/refresh", json={"refresh_token": old_refresh})
    assert rotated.status_code == 200
    new_refresh = rotated.json()["refresh_token"]

    # 폐기된 토큰 재사용 -> 401 및 활성 토큰 전체 폐기
    reuse = client.post("/api/v1/auth/refresh", json={"refresh_token": old_refresh})
    assert reuse.status_code == 401
    after = client.post("/api/v1/auth/refresh", json={"refresh_token": new_refresh})
    assert after.status_code == 401


def test_logout_rejects_other_users_refresh_token(client: TestClient) -> None:
    a = _login(client, "alice")
    b = _login(client, "bob")
    res = client.post(
        "/api/v1/auth/logout",
        json={"refresh_token": a["refresh_token"]},
        headers=_auth(b["access_token"]),
    )
    assert res.status_code == 403
    # Alice의 토큰은 그대로 유효
    ok = client.post("/api/v1/auth/refresh", json={"refresh_token": a["refresh_token"]})
    assert ok.status_code == 200


def test_auth_rate_limit_returns_429(client: TestClient, monkeypatch) -> None:
    monkeypatch.setattr(global_settings, "rate_limit_auth_per_minute", 3)
    codes = [
        client.post("/api/v1/auth/dev-login", json={"nickname": f"u{i}"}).status_code
        for i in range(5)
    ]
    assert codes[:3] == [200, 200, 200]
    assert codes[3:] == [429, 429]


def test_invite_code_cannot_exceed_max_uses(client: TestClient, db_session) -> None:
    owner = _login(client, "owner")
    household = client.post(
        "/api/v1/households",
        json={"name": "우리집"},
        headers=_auth(owner["access_token"]),
    ).json()
    invite = client.post(
        f"/api/v1/households/{household['id']}/invites",
        json={"max_uses": 1},
        headers=_auth(owner["access_token"]),
    )
    assert invite.status_code in (200, 201), invite.text
    code = invite.json()["code"]

    first = _login(client, "joiner1")
    second = _login(client, "joiner2")
    r1 = client.post(
        "/api/v1/households/join", json={"code": code}, headers=_auth(first["access_token"])
    )
    r2 = client.post(
        "/api/v1/households/join", json={"code": code}, headers=_auth(second["access_token"])
    )
    assert r1.status_code == 200, r1.text
    assert r2.status_code == 400
    assert r2.json()["error"]["code"] == "INVITE_CODE_EXHAUSTED"


def test_health_failure_does_not_leak_exception(client: TestClient, monkeypatch) -> None:
    import app.main as main_module

    def boom(*_a, **_k):
        raise RuntimeError("secret-connection-string")

    monkeypatch.setattr(main_module, "check_db_health", boom)
    res = client.get("/api/v1/health")
    assert res.status_code == 503
    assert "secret-connection-string" not in res.text
    assert "detail" not in res.json()


def test_social_endpoints_removed(client: TestClient) -> None:
    assert client.post("/api/v1/auth/social/google", json={"id_token": "x"}).status_code == 404
    assert client.post("/api/v1/auth/social/kakao", json={"access_token": "x"}).status_code == 404


def test_family_registration_code_and_two_user_cap(client: TestClient, monkeypatch) -> None:
    monkeypatch.setattr(global_settings, "family_registration_code", "")
    disabled = client.post(
        "/api/v1/auth/register",
        json={
            "username": "husband",
            "password": "StrongPassword!1",
            "nickname": "남편",
            "registration_code": "any-code",
        },
    )
    assert disabled.status_code == 403
    assert disabled.json()["error"]["code"] == "REGISTRATION_DISABLED"

    monkeypatch.setattr(global_settings, "family_registration_code", "our-home-secret-2026")
    monkeypatch.setattr(global_settings, "max_registered_users", 2)

    wrong_code = client.post(
        "/api/v1/auth/register",
        json={
            "username": "husband",
            "password": "StrongPassword!1",
            "nickname": "남편",
            "registration_code": "wrong-code",
        },
    )
    assert wrong_code.status_code == 403
    assert wrong_code.json()["error"]["code"] == "INVALID_REGISTRATION_CODE"

    r1 = client.post(
        "/api/v1/auth/register",
        json={
            "username": "husband",
            "password": "StrongPassword!1",
            "nickname": "남편",
            "registration_code": "our-home-secret-2026",
        },
    )
    assert r1.status_code == 201, r1.text

    dup = client.post(
        "/api/v1/auth/register",
        json={
            "username": "HUSBAND",
            "password": "StrongPassword!1",
            "nickname": "남편",
            "registration_code": "our-home-secret-2026",
        },
    )
    assert dup.status_code == 409
    assert dup.json()["error"]["code"] == "USERNAME_ALREADY_EXISTS"

    r2 = client.post(
        "/api/v1/auth/register",
        json={
            "username": "wife",
            "password": "StrongPassword!2",
            "nickname": "아내",
            "registration_code": "our-home-secret-2026",
        },
    )
    assert r2.status_code == 201, r2.text

    # 3번째 외부인 가입은 올바른 등록코드여도 자동 차단
    r3 = client.post(
        "/api/v1/auth/register",
        json={
            "username": "outsider",
            "password": "StrongPassword!3",
            "nickname": "외부인",
            "registration_code": "our-home-secret-2026",
        },
    )
    assert r3.status_code == 403
    assert r3.json()["error"]["code"] == "REGISTRATION_CLOSED"


def test_login_lockout_after_five_failures(client: TestClient, monkeypatch) -> None:
    monkeypatch.setattr(global_settings, "family_registration_code", "our-home-secret-2026")
    monkeypatch.setattr(global_settings, "rate_limit_enabled", False)
    monkeypatch.setattr(global_settings, "auth_max_failed_attempts", 5)
    monkeypatch.setattr(global_settings, "auth_lockout_minutes", 15)

    reg = client.post(
        "/api/v1/auth/register",
        json={
            "username": "husband",
            "password": "StrongPassword!1",
            "nickname": "남편",
            "registration_code": "our-home-secret-2026",
        },
    )
    assert reg.status_code == 201

    for _ in range(5):
        res = client.post(
            "/api/v1/auth/login",
            json={"username": "husband", "password": "WrongPassword!"},
        )
        assert res.status_code == 401

    # 5회 실패 후 올바른 비밀번호를 입력해도 잠금 유지
    locked = client.post(
        "/api/v1/auth/login",
        json={"username": "husband", "password": "StrongPassword!1"},
    )
    assert locked.status_code == 429
    assert locked.json()["error"]["code"] == "ACCOUNT_LOCKED"


def test_media_requires_auth_and_household_membership(
    client: TestClient, tmp_path, monkeypatch
) -> None:
    monkeypatch.setattr(global_settings, "media_storage_dir", str(tmp_path))
    monkeypatch.setattr(global_settings, "rate_limit_enabled", False)

    alice = _login(client, "alice_media")
    bob = _login(client, "bob_media")
    alice_hh = client.post(
        "/api/v1/households",
        json={"name": "앨리스집"},
        headers=_auth(alice["access_token"]),
    ).json()["id"]
    client.post(
        "/api/v1/households",
        json={"name": "밥집"},
        headers=_auth(bob["access_token"]),
    )

    urls = client.post(
        f"/api/v1/households/{alice_hh}/items/photo-upload-url",
        json={"detail_size_bytes": 1024, "thumb_size_bytes": 512, "content_type": "image/webp"},
        headers=_auth(alice["access_token"]),
    ).json()

    valid_webp = b"RIFF\x24\x00\x00\x00WEBPVP8 " + b"\x00" * 16

    # 타 가구 멤버(bob)는 앨리스 가구 미디어 경로에 업로드 불가(403)
    bob_upload = client.put(
        urls["thumb_upload_url"],
        content=valid_webp,
        headers=_auth(bob["access_token"]),
    )
    assert bob_upload.status_code == 403

    # 위조된 비-WebP 바이트 업로드 차단(400)
    bad_format = client.put(
        urls["thumb_upload_url"],
        content=b"<html>not a webp</html>",
        headers=_auth(alice["access_token"]),
    )
    assert bad_format.status_code == 400
    assert bad_format.json()["error"]["code"] == "INVALID_MEDIA_FORMAT"

    # 잘못된 미디어 키 형식 차단(400)
    bad_key = client.put(
        "/api/v1/media/upload/arbitrary/path.webp",
        content=valid_webp,
        headers=_auth(alice["access_token"]),
    )
    assert bad_key.status_code == 400
    assert bad_key.json()["error"]["code"] == "INVALID_MEDIA_KEY"

    # 정상 업로드
    ok_upload = client.put(
        urls["thumb_upload_url"],
        content=valid_webp,
        headers=_auth(alice["access_token"]),
    )
    assert ok_upload.status_code == 200

    media_url = f"/api/v1/media/{urls['thumb_image_key']}"
    # 비인증 조회 차단(401)
    assert client.get(media_url).status_code == 401
    # 타 가구 멤버 조회 차단(403)
    assert client.get(media_url, headers=_auth(bob["access_token"])).status_code == 403
    # 같은 가구 멤버 조회 허용(200) + private 캐시 헤더
    ok_get = client.get(media_url, headers=_auth(alice["access_token"]))
    assert ok_get.status_code == 200
    assert ok_get.content == valid_webp
    assert "private" in ok_get.headers.get("cache-control", "")


def test_media_upload_rate_limit_and_pruning(
    client: TestClient, tmp_path, monkeypatch
) -> None:
    from app.core.rate_limit import RateLimiter

    # RateLimiter 만료 키 자동 정리 검증
    limiter = RateLimiter(window_seconds=0, max_keys=2)
    assert limiter.hit("k1", 5) is True
    assert limiter.hit("k2", 5) is True
    assert limiter.hit("k3", 5) is True
    assert len(limiter._hits) <= 2

    # 미디어 업로드 Rate Limit (429) 검증
    monkeypatch.setattr(global_settings, "media_storage_dir", str(tmp_path))
    monkeypatch.setattr(global_settings, "rate_limit_enabled", True)
    monkeypatch.setattr(global_settings, "rate_limit_media_upload_per_minute", 2)

    user = _login(client, "rl_media")
    hh_id = client.post(
        "/api/v1/households",
        json={"name": "리밋집"},
        headers=_auth(user["access_token"]),
    ).json()["id"]
    urls = client.post(
        f"/api/v1/households/{hh_id}/items/photo-upload-url",
        json={"detail_size_bytes": 1024, "thumb_size_bytes": 512, "content_type": "image/webp"},
        headers=_auth(user["access_token"]),
    ).json()
    valid_webp = b"RIFF\x24\x00\x00\x00WEBPVP8 " + b"\x00" * 16
    statuses = [
        client.put(
            urls["thumb_upload_url"],
            content=valid_webp,
            headers=_auth(user["access_token"]),
        ).status_code
        for _ in range(3)
    ]
    assert statuses == [200, 200, 429]


def test_shopping_item_missing_returns_404_not_500(client: TestClient) -> None:
    user = _login(client, "shop_404")
    hh_id = client.post(
        "/api/v1/households",
        json={"name": "장보기집"},
        headers=_auth(user["access_token"]),
    ).json()["id"]
    res = client.patch(
        f"/api/v1/households/{hh_id}/shopping-items/999999",
        json={"name": "없는품목"},
        headers=_auth(user["access_token"]),
    )
    assert res.status_code == 404
    assert res.json()["error"]["code"] == "SHOPPING_ITEM_NOT_FOUND"


def test_docs_disabled_in_production(monkeypatch) -> None:
    from app.main import create_app

    monkeypatch.setattr(global_settings, "app_env", "production")
    monkeypatch.setattr(global_settings, "jwt_secret_key", "x" * 64)
    monkeypatch.setattr(global_settings, "allow_dev_login", False)
    monkeypatch.setattr(global_settings, "family_registration_code", "our-home-secret-2026")

    prod_app = create_app()
    prod_client = TestClient(prod_app)
    assert prod_client.get("/docs").status_code == 404
    assert prod_client.get("/redoc").status_code == 404
    assert prod_client.get("/api/v1/openapi.json").status_code == 404


def test_authenticated_releases_endpoints_and_path_traversal_guard(
    client: TestClient, tmp_path, monkeypatch
) -> None:
    import hashlib
    import json

    monkeypatch.setattr(global_settings, "releases_dir", str(tmp_path))
    monkeypatch.setattr(global_settings, "rate_limit_enabled", True)
    monkeypatch.setattr(global_settings, "rate_limit_release_download_per_minute", 6)

    apk_bytes = b"PK\x03\x04dummy-signed-apk-payload"
    apk_sha = hashlib.sha256(apk_bytes).hexdigest()
    (tmp_path / "fridge-manager-latest.apk").write_bytes(apk_bytes)
    (tmp_path / "latest.json").write_text(
        json.dumps(
            {
                "versionName": "0.2.0",
                "versionCode": 25,
                "fileName": "fridge-manager-v0.2.0-b25.apk",
                "latestFileName": "fridge-manager-latest.apk",
                "sha256": apk_sha,
                "sizeBytes": len(apk_bytes),
            }
        ),
        encoding="utf-8",
    )

    # 1, 2: 비인증 요청은 메타데이터·다운로드 모두 401 차단
    assert client.get("/api/v1/releases/android/latest").status_code == 401
    assert client.get("/api/v1/releases/android/latest.apk").status_code == 401

    user = _login(client, "release_user")
    headers = _auth(user["access_token"])

    # 3: 메타데이터 조회
    meta_res = client.get("/api/v1/releases/android/latest", headers=headers)
    assert meta_res.status_code == 200
    meta = meta_res.json()
    assert meta["latest_android_version_code"] == 25
    assert meta["latest_android_version_name"] == "0.2.0"
    assert meta["sha256"] == apk_sha
    assert meta["size_bytes"] == len(apk_bytes)
    assert meta["download_url"] == "/api/v1/releases/android/latest.apk"

    # 4: APK 바이너리 다운로드
    apk_res = client.get("/api/v1/releases/android/latest.apk", headers=headers)
    assert apk_res.status_code == 200
    assert apk_res.content == apk_bytes
    assert "private" in apk_res.headers.get("cache-control", "")
    assert "no-store" in apk_res.headers.get("cache-control", "")
    assert apk_res.headers.get("x-content-type-options") == "nosniff"

    # 5, 6: latest.json 내 Path Traversal 파일명은 거부됨
    (tmp_path / "latest.json").write_text(
        json.dumps(
            {
                "versionName": "0.2.1",
                "versionCode": 26,
                "latestFileName": "../evil.apk",
                "sha256": apk_sha,
            }
        ),
        encoding="utf-8",
    )
    bad_meta = client.get("/api/v1/releases/android/latest", headers=headers)
    assert bad_meta.status_code == 200
    assert bad_meta.json()["download_url"] is None
    assert client.get("/api/v1/releases/android/latest.apk", headers=headers).status_code == 404

    # 7: 7번째 호출은 Rate Limit(429)
    rl_res = client.get("/api/v1/releases/android/latest", headers=headers)
    assert rl_res.status_code == 429


def test_inbox_access_separation_and_rate_limit(
    client: TestClient, monkeypatch
) -> None:
    monkeypatch.setattr(global_settings, "family_registration_code", "our-home-secret-2026")
    monkeypatch.setattr(global_settings, "max_registered_users", 5)
    monkeypatch.setattr(global_settings, "inbox_read_key", "inbox_key_1234567890abcdef1234567890")
    monkeypatch.setattr(global_settings, "inbox_admin_usernames", "")
    monkeypatch.setattr(global_settings, "rate_limit_enabled", False)

    alice_tok = client.post(
        "/api/v1/auth/register",
        json={
            "username": "alice_op",
            "password": "StrongPassword!1",
            "nickname": "앨리스",
            "registration_code": "our-home-secret-2026",
        },
    ).json()["access_token"]
    bob_tok = client.post(
        "/api/v1/auth/register",
        json={
            "username": "bob_user",
            "password": "StrongPassword!2",
            "nickname": "밥",
            "registration_code": "our-home-secret-2026",
        },
    ).json()["access_token"]

    alice_h = _auth(alice_tok)
    bob_h = _auth(bob_tok)

    # 각자 진단 리포트·피드백 등록
    assert (
        client.post(
            "/api/v1/diagnostics/reports",
            headers=alice_h,
            json={"app_version": "0.1.60", "payload_text": "alice diagnostic"},
        ).status_code
        == 201
    )
    assert (
        client.post(
            "/api/v1/diagnostics/reports",
            headers=bob_h,
            json={"app_version": "0.1.60", "payload_text": "bob diagnostic"},
        ).status_code
        == 201
    )
    alice_fb_id = client.post(
        "/api/v1/feedback",
        headers=alice_h,
        json={"category": "FEATURE", "title": "앨리스 메모", "content": "내용 A"},
    ).json()["id"]
    bob_fb_id = client.post(
        "/api/v1/feedback",
        headers=bob_h,
        json={"category": "BUG", "title": "밥 메모", "content": "내용 B"},
    ).json()["id"]

    # 일반 사용자(bob)는 본인 소유 항목만 조회 가능
    bob_diags = client.get("/api/v1/diagnostics/reports", headers=bob_h).json()
    assert len(bob_diags) == 1
    assert bob_diags[0]["payload_text"] == "bob diagnostic"

    bob_fbs = client.get("/api/v1/feedback", headers=bob_h).json()
    assert [fb["id"] for fb in bob_fbs] == [bob_fb_id]

    # 일반 사용자(bob)는 타인(alice)의 피드백 상태 변경 불가(403)
    assert (
        client.patch(
            f"/api/v1/feedback/{alice_fb_id}",
            headers=bob_h,
            json={"status": "DONE"},
        ).status_code
        == 403
    )

    # X-Inbox-Key는 전체 조회 및 타인 항목 상태 변경 가능
    key_h = {"X-Inbox-Key": "inbox_key_1234567890abcdef1234567890"}
    assert len(client.get("/api/v1/diagnostics/reports", headers=key_h).json()) == 2
    assert len(client.get("/api/v1/feedback", headers=key_h).json()) == 2
    assert (
        client.patch(
            f"/api/v1/feedback/{alice_fb_id}",
            headers=key_h,
            json={"status": "IN_PROGRESS"},
        ).status_code
        == 200
    )

    # INBOX_ADMIN_USERNAMES에 포함된 운영자 계정은 JWT로도 전체 조회·상태 변경 가능
    monkeypatch.setattr(global_settings, "inbox_admin_usernames", "alice_op")
    assert len(client.get("/api/v1/diagnostics/reports", headers=alice_h).json()) == 2
    assert len(client.get("/api/v1/feedback", headers=alice_h).json()) == 2
    assert (
        client.patch(
            f"/api/v1/feedback/{bob_fb_id}",
            headers=alice_h,
            json={"status": "DONE"},
        ).status_code
        == 200
    )

    # 인박스 Rate Limit 적용 (429)
    monkeypatch.setattr(global_settings, "rate_limit_enabled", True)
    monkeypatch.setattr(global_settings, "rate_limit_inbox_per_minute", 2)
    assert client.get("/api/v1/diagnostics/reports", headers=key_h).status_code == 200
    assert client.get("/api/v1/feedback", headers=key_h).status_code == 200
    assert client.get("/api/v1/diagnostics/reports", headers=key_h).status_code == 429


def test_menu_recommendation_slot_reservation_and_failure_rollback(
    client: TestClient, monkeypatch
) -> None:
    import app.api.routers.menu_recommendations as menu_router
    from app.core.errors import AppError
    from app.schemas.menu_recommendation import MenuRecommendationAgentOutput

    monkeypatch.setattr(global_settings, "rate_limit_enabled", False)
    monkeypatch.setattr(global_settings, "ai_menu_daily_limit_per_household", 1)

    user = _login(client, "menu_race")
    headers = _auth(user["access_token"])
    hh_id = client.post(
        "/api/v1/households",
        json={"name": "메뉴동시성집"},
        headers=headers,
    ).json()["id"]

    # 1) exclude_ingredients 원소 50자 초과 시 422 검증
    too_long = client.post(
        f"/api/v1/households/{hh_id}/menu-recommendations",
        json={"exclude_ingredients": ["x" * 51]},
        headers=headers,
    )
    assert too_long.status_code == 422

    # 2) 동기 실행 중 실패 시 RUNNING 선점 행이 FAILED로 전환되어 재시도 허용
    call_counter = {"n": 0}
    concurrent_status: list[int] = []

    def fake_generate(
        *, household, active_items, request, progress_callback=None, usage_context=None
    ):
        call_counter["n"] += 1
        if call_counter["n"] == 1:
            raise AppError("AI_TIMEOUT", "simulated timeout", 504)
        # 두 번째 호출 실행 도중 들어온 동시 요청은 RUNNING 선점 덕분에 즉시 429 차단되어야 함
        dup = client.post(
            f"/api/v1/households/{hh_id}/menu-recommendations",
            json={"servings": 2},
            headers=headers,
        )
        concurrent_status.append(dup.status_code)
        return (
            MenuRecommendationAgentOutput(resolved_region="대한민국", menus=[]),
            "gpt-test-stub",
        )

    monkeypatch.setattr(menu_router, "generate_menu_recommendation", fake_generate)

    first = client.post(
        f"/api/v1/households/{hh_id}/menu-recommendations",
        json={"servings": 2},
        headers=headers,
    )
    assert first.status_code == 504

    second = client.post(
        f"/api/v1/households/{hh_id}/menu-recommendations",
        json={"servings": 2},
        headers=headers,
    )
    assert second.status_code == 201
    assert concurrent_status == [429]


def test_refresh_token_atomic_update_concurrent_requests(tmp_path, monkeypatch) -> None:
    import threading
    from concurrent.futures import ThreadPoolExecutor

    from sqlalchemy.orm import sessionmaker

    from app.core.config import DbProvider, Settings
    from app.db.base import Base
    from app.db.engine import create_db_engine
    from app.db.session import get_db
    from app.main import create_app

    monkeypatch.setattr(global_settings, "rate_limit_enabled", False)
    monkeypatch.setattr(global_settings, "auth_refresh_reuse_grace_seconds", 0)

    db_url = f"sqlite:///{tmp_path / 'refresh_race.db'}"
    engine = create_db_engine(Settings(db_provider=DbProvider.SQLITE, database_url=db_url))
    Base.metadata.create_all(bind=engine)
    session_local = sessionmaker(
        bind=engine, autocommit=False, autoflush=False, expire_on_commit=False
    )

    app = create_app()

    def override_db():
        session = session_local()
        try:
            yield session
        finally:
            session.close()

    app.dependency_overrides[get_db] = override_db

    try:
        with TestClient(app) as c1, TestClient(app) as c2:
            tokens = c1.post("/api/v1/auth/dev-login", json={"nickname": "race_refresh"}).json()
            raw_refresh = tokens["refresh_token"]

            barrier = threading.Barrier(2)

            def do_refresh(cli: TestClient) -> int:
                barrier.wait(timeout=5)
                res = cli.post("/api/v1/auth/refresh", json={"refresh_token": raw_refresh})
                return res.status_code

            with ThreadPoolExecutor(max_workers=2) as pool:
                f1 = pool.submit(do_refresh, c1)
                f2 = pool.submit(do_refresh, c2)
                codes = sorted([f1.result(), f2.result()])

            assert codes == [200, 401]
    finally:
        Base.metadata.drop_all(bind=engine)
        engine.dispose()

