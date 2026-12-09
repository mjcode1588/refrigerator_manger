from datetime import timedelta

from fastapi.testclient import TestClient
from sqlalchemy.orm import Session

from app.db.base import utc_now
from app.db.models import DiagnosticReport
from app.services.diagnostics import sanitize_diagnostic_text


def _login_headers(client: TestClient, nickname: str = "진단테스터") -> dict[str, str]:
    res = client.post("/api/v1/auth/dev-login", json={"nickname": nickname})
    assert res.status_code == 200
    token = res.json()["access_token"]
    return {"Authorization": f"Bearer {token}"}


def test_sanitize_diagnostic_text_redacts_secrets_and_truncates() -> None:
    raw = (
        "Authorization: Bearer abc123.def456.ghi789\n"
        "jwt=eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.abcDEF1234567890\n"
        '{"password": "mySecretPassword!", "refresh_token": "tok_xyz_999"}\n'
        "key=sk-proj-1234567890abcdef\n"
        "contact=family.user@example.com"
    )
    cleaned = sanitize_diagnostic_text(raw, max_chars=2000)
    assert "abc123.def456.ghi789" not in cleaned
    assert "eyJhbGciOiJIUzI1NiJ9" not in cleaned
    assert "mySecretPassword!" not in cleaned
    assert "tok_xyz_999" not in cleaned
    assert "sk-proj-1234567890abcdef" not in cleaned
    assert "family.user@example.com" not in cleaned
    assert "[REDACTED]" in cleaned

    truncated = sanitize_diagnostic_text("A" * 500, max_chars=100)
    assert len(truncated) <= 100
    assert truncated.endswith("[TRUNCATED]")


def test_diagnostic_reports_create_list_and_auth(client: TestClient) -> None:
    # 미인증 요청은 401 거부
    unauth = client.post(
        "/api/v1/diagnostics/reports",
        json={"app_version": "0.1.50 (50)", "payload_text": "sample log"},
    )
    assert unauth.status_code == 401

    headers = _login_headers(client)
    create_res = client.post(
        "/api/v1/diagnostics/reports",
        headers=headers,
        json={
            "app_version": "0.1.50 (50)",
            "device_model": "SM-S911N",
            "android_version": "15",
            "event_count": 2,
            "summary": "메인 동기화 오류 확인 Bearer topsecret123",
            "payload_text": "GET /items failed\nAuthorization: Bearer topsecret123\nuser@test.com",
        },
    )
    assert create_res.status_code == 201
    created = create_res.json()
    assert created["id"] > 0

    list_res = client.get("/api/v1/diagnostics/reports?limit=10", headers=headers)
    assert list_res.status_code == 200
    items = list_res.json()
    assert len(items) == 1
    assert items[0]["app_version"] == "0.1.50 (50)"
    assert items[0]["device_model"] == "SM-S911N"
    assert items[0]["event_count"] == 2
    assert "topsecret123" not in items[0]["payload_text"]
    assert "topsecret123" not in (items[0]["summary"] or "")
    assert "user@test.com" not in items[0]["payload_text"]


def test_expired_diagnostic_reports_auto_cleaned_on_list(
    client: TestClient,
    db_session: Session,
) -> None:
    headers = _login_headers(client)
    res = client.post(
        "/api/v1/diagnostics/reports",
        headers=headers,
        json={"app_version": "0.1.50 (50)", "payload_text": "old expired log"},
    )
    assert res.status_code == 201
    report_id = res.json()["id"]

    # 만료 시각을 과거로 조작
    row = db_session.get(DiagnosticReport, report_id)
    assert row is not None
    row.expires_at = utc_now() - timedelta(hours=1)
    db_session.commit()

    list_res = client.get("/api/v1/diagnostics/reports", headers=headers)
    assert list_res.status_code == 200
    assert list_res.json() == []


def test_inbox_read_key_grants_scoped_read_only_access(
    client: TestClient,
    monkeypatch,
) -> None:
    from app.core.config import settings

    headers = _login_headers(client)
    res = client.post(
        "/api/v1/diagnostics/reports",
        headers=headers,
        json={"app_version": "0.1.51 (51)", "payload_text": "scoped key test"},
    )
    assert res.status_code == 201

    valid_key = "inbox_key_1234567890abcdef1234567890"
    monkeypatch.setattr(settings, "inbox_read_key", valid_key)

    # 올바른 X-Inbox-Key로 조회 성공
    ok_res = client.get("/api/v1/diagnostics/reports", headers={"X-Inbox-Key": valid_key})
    assert ok_res.status_code == 200
    assert len(ok_res.json()) == 1

    # 잘못된 키는 401 차단
    bad_res = client.get("/api/v1/diagnostics/reports", headers={"X-Inbox-Key": "wrong-key"})
    assert bad_res.status_code == 401

    # X-Inbox-Key로는 일반 가구/재고 API 접근 불가 (401)
    hh_res = client.get("/api/v1/households", headers={"X-Inbox-Key": valid_key})
    assert hh_res.status_code == 401
