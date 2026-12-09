from fastapi.testclient import TestClient


def _login_headers(client: TestClient, nickname: str = "피드백테스터") -> dict[str, str]:
    res = client.post("/api/v1/auth/dev-login", json={"nickname": nickname})
    assert res.status_code == 200
    return {"Authorization": f"Bearer {res.json()['access_token']}"}


def test_feedback_crud_masking_and_status_filter(client: TestClient) -> None:
    # 미인증 차단
    assert (
        client.post(
            "/api/v1/feedback",
            json={"category": "FEATURE", "title": "테스트", "content": "내용"},
        ).status_code
        == 401
    )

    headers = _login_headers(client)
    create_res = client.post(
        "/api/v1/feedback",
        headers=headers,
        json={
            "category": "FEATURE",
            "title": "바코드 스캔 추가",
            "content": "우유 살 때 바코드로 바로 등록하고 싶어요 Bearer secret999",
            "app_version": "0.1.51 (51)",
        },
    )
    assert create_res.status_code == 201
    created = create_res.json()
    fid = created["id"]
    assert created["status"] == "OPEN"
    assert "secret999" not in created["content"]

    # OPEN 목록 조회
    open_list = client.get("/api/v1/feedback?status=OPEN", headers=headers)
    assert open_list.status_code == 200
    assert len(open_list.json()) == 1

    # 상태 DONE으로 변경
    patch_res = client.patch(f"/api/v1/feedback/{fid}", headers=headers, json={"status": "DONE"})
    assert patch_res.status_code == 200
    assert patch_res.json()["status"] == "DONE"

    # OPEN 필터에서는 제외되고 DONE 필터에서 조회
    assert client.get("/api/v1/feedback?status=OPEN", headers=headers).json() == []
    assert len(client.get("/api/v1/feedback?status=DONE", headers=headers).json()) == 1

    # 타인 삭제는 403 차단
    other_headers = _login_headers(client, nickname="다른구성원")
    forbidden_del = client.delete(f"/api/v1/feedback/{fid}", headers=other_headers)
    assert forbidden_del.status_code == 403

    # 본인 삭제는 204 성공
    del_res = client.delete(f"/api/v1/feedback/{fid}", headers=headers)
    assert del_res.status_code == 204
    assert client.get("/api/v1/feedback", headers=headers).json() == []


def test_feedback_inbox_key_can_read_and_mark_done_but_cannot_delete(
    client: TestClient,
    monkeypatch,
) -> None:
    from app.core.config import settings

    headers = _login_headers(client)
    created = client.post(
        "/api/v1/feedback",
        headers=headers,
        json={"category": "UI", "title": "다크모드", "content": "밤에 눈부셔요"},
    ).json()
    fid = created["id"]

    valid_key = "inbox_key_1234567890abcdef1234567890"
    monkeypatch.setattr(settings, "inbox_read_key", valid_key)
    key_headers = {"X-Inbox-Key": valid_key}

    # X-Inbox-Key로 조회 및 DONE 처리 가능
    assert len(client.get("/api/v1/feedback?status=OPEN", headers=key_headers).json()) == 1
    patch_res = client.patch(
        f"/api/v1/feedback/{fid}", headers=key_headers, json={"status": "DONE"}
    )
    assert patch_res.status_code == 200
    assert patch_res.json()["status"] == "DONE"

    # X-Inbox-Key로 삭제는 불가 (JWT 필수 -> 401)
    assert client.delete(f"/api/v1/feedback/{fid}", headers=key_headers).status_code == 401
