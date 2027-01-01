"""Phase 257 — 추천 결과의 지역 이름(`resolved_region`)에 좌표를 싣지 않는다.

앱이 좌표(`latitude`·`longitude`)를 보내면 지역 이름표는 `서울 강남구 (GPS 37.4979, 127.0276)` 꼴이
된다(`resolve_region_label`). 결과는 가구 구성원 모두가 보므로, 저장하는 결과·API 응답·활동 기록·
워커 응답·프롬프트에는 좌표를 뺀 이름만 쓴다(`result_region_label` = `privacy_safe_region`).
Rust `server/tests/phase257_region_privacy.rs` 와 같은 기대값이다.

- 가구 지역 + 좌표 → 가구 지역 이름 그대로
- 좌표만 → `대한민국`
- 가구 지역만 → 가구 지역 이름 그대로
"""

from __future__ import annotations

import json
import re
from typing import Any

import pytest
from fastapi.testclient import TestClient
from langchain_core.messages import AIMessage
from sqlalchemy import Engine, select
from sqlalchemy.orm import sessionmaker

from app.core.config import settings
from app.db.models import MenuRecommendation
from app.db.models.activity_log import ActivityLog
from app.schemas.menu_recommendation import (
    AvailableIngredient,
    MenuRecommendationAgentOutput,
    MenuRecommendationRequest,
    RecommendedMenu,
)
from app.services import menu_agent as ma
from app.services import menu_graph as mg
from app.worker import TOKEN_HEADER, WORKER_PATH
from app.worker import create_app as create_worker_app
from tests import test_phase257_worker as tw

LAT = 37.497942
LNG = 127.027621
REGION = "서울 강남구 역삼동"
GPS_LABEL = "서울 강남구 역삼동 (GPS 37.4979, 127.0276)"
GPS_ONLY_LABEL = "GPS (37.4979, 127.0276)"
# (가구 지역, 좌표를 보내는지, 기대하는 지역 이름)
CASES: list[tuple[str | None, bool, str]] = [
    (REGION, True, REGION),
    (None, True, "대한민국"),
    (REGION, False, REGION),
]
# 시각의 초(`12:00:37.49…`)와 헷갈리지 않게 앞 글자가 숫자·`:` 가 아닌 것만 본다
_COORDINATE = re.compile(r"(^|[^0-9:])(37\.49|127\.02)")
_DECIMAL = re.compile(r"-?\d{1,3}\.\d+")


def _assert_no_coordinates(what: str, text: str) -> None:
    """글 어디에도 좌표·`GPS` 가 없어야 한다(응답·저장 결과·활동 기록·워커 응답·프롬프트)."""
    assert "gps" not in text.lower(), f"{what}: {text}"
    assert not _COORDINATE.search(text), f"{what}: {text}"


def _assert_plain_name(what: str, name: str) -> None:
    """지역 이름·매장 이름에는 소수점 숫자(좌표 꼴)가 없어야 한다."""
    assert not _DECIMAL.search(name), f"{what}: {name}"
    assert "gps" not in name.lower(), f"{what}: {name}"


class _Household:
    def __init__(self, region_name: str | None, preferred_marts: str | None = None) -> None:
        self.region_name = region_name
        self.preferred_marts = preferred_marts


def _request(coords: bool, **extra: Any) -> MenuRecommendationRequest:
    location = {"latitude": LAT, "longitude": LNG} if coords else {}
    return MenuRecommendationRequest(**location, **extra)


# ---------------------------------------------------------------------------
# 이름표
# ---------------------------------------------------------------------------


def test_result_label_never_carries_coordinates() -> None:
    # 안에서 쓰는 이름표는 전과 같다(좌표가 붙는다) — 결과에 넣는 이름표는 좌표를 뺀다
    assert ma.resolve_region_label(_Household(REGION), _request(True)) == GPS_LABEL  # type: ignore[arg-type]
    assert ma.resolve_region_label(_Household(None), _request(True)) == GPS_ONLY_LABEL  # type: ignore[arg-type]
    for region, coords, expected in CASES:
        label = ma.result_region_label(_Household(region), _request(coords))  # type: ignore[arg-type]
        assert label == expected
        _assert_plain_name("label", label)
    assert ma.result_region_label(_Household(None), _request(False)) == "대한민국"  # type: ignore[arg-type]
    # 직접 적은 지역(`region_override`)은 그대로
    typed = _request(True, region_override="부산 해운대구")
    assert ma.result_region_label(_Household(REGION), typed) == "부산 해운대구"  # type: ignore[arg-type]


def test_stub_output_and_verification_drop_coordinates() -> None:
    # 샘플(stub) 결과: 좌표가 붙은 이름표를 받아도 지역·매장 이름에 싣지 않는다
    out = ma._generate_stub_output([], _request(True), GPS_LABEL, "이마트")
    assert out.resolved_region == REGION
    dumped = out.model_dump_json()
    _assert_no_coordinates("stub output", dumped)
    assert "이마트 (서울 강남구 역삼동)" in dumped
    # 검증 단계: 어떤 이름표를 받아도 결과에는 좌표 없는 이름만
    raw = MenuRecommendationAgentOutput(
        resolved_region=GPS_LABEL, menus=[RecommendedMenu(title="두부김치", summary="요약")]
    )
    for label, expected in ((GPS_LABEL, REGION), (GPS_ONLY_LABEL, "대한민국"), (REGION, REGION)):
        verified = ma.verify_and_match_output(raw, [], label, verify_youtube=False)
        assert verified.resolved_region == expected
        _assert_no_coordinates("verified", verified.model_dump_json())


# ---------------------------------------------------------------------------
# API(stub 경로): 응답·저장 결과·활동 기록
# ---------------------------------------------------------------------------


def _login(client: TestClient, nickname: str, email: str) -> dict[str, str]:
    tokens = client.post(
        "/api/v1/auth/dev-login", json={"nickname": nickname, "email": email}
    ).json()
    return {"Authorization": f"Bearer {tokens['access_token']}"}


def _household(client: TestClient, headers: dict[str, str], region: str | None) -> int:
    hh_id = client.post(
        "/api/v1/households",
        json={"name": "좌표집", "create_default_locations": True},
        headers=headers,
    ).json()["id"]
    if region is not None:
        res = client.patch(
            f"/api/v1/households/{hh_id}/location-settings",
            json={"region_name": region, "preferred_marts": "이마트"},
            headers=headers,
        )
        assert res.status_code == 200, res.text
    locations = client.get(f"/api/v1/households/{hh_id}/locations", headers=headers).json()
    for name in ("돼지고기", "김치", "두부"):
        res = client.post(
            f"/api/v1/households/{hh_id}/items",
            json={
                "location_id": locations[0]["id"],
                "name": name,
                "category": "FRESH",
                "quantity": 1,
                "unit": "개",
            },
            headers=headers,
        )
        assert res.status_code == 201, res.text
    return hh_id


@pytest.fixture()
def stub_mode(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(settings, "ai_menu_mode", "stub")
    monkeypatch.setattr(settings, "ai_menu_daily_limit_per_household", 20)


@pytest.mark.parametrize(("region", "coords", "expected"), CASES)
def test_api_stores_and_returns_no_coordinates(
    client: TestClient,
    sqlite_engine: Engine,
    stub_mode: None,
    region: str | None,
    coords: bool,
    expected: str,
) -> None:
    headers = _login(client, "좌표", "phase257-region@example.com")
    hh_id = _household(client, headers, region)
    body: dict[str, Any] = {"servings": 2}
    if coords:
        body.update(latitude=LAT, longitude=LNG)
    base = f"/api/v1/households/{hh_id}/menu-recommendations"
    res = client.post(base, json=body, headers=headers)
    assert res.status_code == 201, res.text
    data = res.json()
    assert data["status"] == "SUCCEEDED"
    assert data["resolved_region"] == expected
    _assert_no_coordinates("API response", res.text)
    _assert_plain_name("resolved_region", data["resolved_region"])
    stores = [
        option["store_name"]
        for menu in data["menus"]
        for missing in menu["missing_ingredients"]
        for key in ("nearby_mart_options", "online_shopping_options")
        for option in missing[key]
    ]
    assert any(f"({expected})" in store for store in stores), stores
    for store in stores:
        _assert_plain_name("store_name", store)

    session = sessionmaker(bind=sqlite_engine)()
    try:
        row = session.get(MenuRecommendation, data["id"])
        assert row is not None
        assert json.loads(row.result_json)["resolved_region"] == expected
        _assert_no_coordinates("result_json", row.result_json)
        log = session.scalars(
            select(ActivityLog).where(
                ActivityLog.entity_type == "MENU_RECOMMENDATION",
                ActivityLog.entity_id == data["id"],
            )
        ).one()
        assert json.loads(log.detail_json or "{}")["resolved_region"] == expected
        _assert_no_coordinates("activity log", log.detail_json or "")
        # 요청 원문은 앱이 보낸 값 그대로 보관한다 — 응답으로 내보내지 않는다
        assert ("37.497942" in row.request_context_json) is coords
    finally:
        session.close()

    # 목록·상세 응답도 같다
    for url in (base, f"{base}/{data['id']}"):
        got = client.get(url, headers=headers)
        assert got.status_code == 200, got.text
        _assert_no_coordinates(url, got.text)
        assert expected in got.text


def test_rows_stored_before_the_fix_are_read_without_coordinates(
    client: TestClient, sqlite_engine: Engine, stub_mode: None
) -> None:
    headers = _login(client, "옛기록", "phase257-old-rows@example.com")
    hh_id = _household(client, headers, REGION)
    base = f"/api/v1/households/{hh_id}/menu-recommendations"
    rec_id = client.post(base, json={"servings": 2}, headers=headers).json()["id"]
    # 전 버전이 저장한 꼴로 바꾼다(좌표가 붙은 이름표, 좌표만 있는 이름표)
    for old, expected in ((GPS_LABEL, REGION), (GPS_ONLY_LABEL, "대한민국")):
        session = sessionmaker(bind=sqlite_engine)()
        try:
            row = session.get(MenuRecommendation, rec_id)
            assert row is not None
            stored = json.loads(row.result_json)
            stored["resolved_region"] = old
            row.result_json = json.dumps(stored, ensure_ascii=False)
            session.commit()
        finally:
            session.close()
        for url in (base, f"{base}/{rec_id}"):
            got = client.get(url, headers=headers)
            assert got.status_code == 200, got.text
            _assert_no_coordinates(url, got.text)
            found = got.json()
            record = found[0] if isinstance(found, list) else found
            assert record["resolved_region"] == expected


# ---------------------------------------------------------------------------
# 워커: 서버가 좌표가 붙은 이름표를 보내도(예전 서버) 응답·프롬프트에는 좌표가 없다
# ---------------------------------------------------------------------------


@pytest.mark.parametrize(
    ("label", "expected"),
    [(GPS_LABEL, REGION), (GPS_ONLY_LABEL, "대한민국"), (REGION, REGION)],
)
def test_worker_response_and_prompts_carry_no_coordinates(
    monkeypatch: pytest.MonkeyPatch, label: str, expected: str
) -> None:
    monkeypatch.setattr(settings, "app_env", "local")
    monkeypatch.setattr(settings, "py_ai_worker_token", tw.TOKEN)
    monkeypatch.setattr(settings, "openai_api_key", "sk-test-dummy")
    monkeypatch.setattr(settings, "gemini_api_key", "")
    monkeypatch.setattr(settings, "daiso_mcp_enabled", False)
    prompts: list[str] = []
    answer = MenuRecommendationAgentOutput(
        resolved_region=GPS_LABEL,  # 모델이 되돌려 쓴 값은 쓰지 않는다
        menus=[
            RecommendedMenu(
                title=title,
                summary="요약",
                available_ingredients=[
                    AvailableIngredient(name=n, matched_item_id=i) for n, i in tw._ids(names)
                ],
            )
            for title, names in (
                ("두부김치", ["두부", "김치"]),
                ("돼지고기김치찌개", ["돼지고기", "김치"]),
            )
        ],
    )

    def fake(
        model_name: str, system: str, user: str, *, on_message: Any = None, **kwargs: Any
    ) -> MenuRecommendationAgentOutput:
        prompts.extend([system, user])
        if on_message is not None:
            on_message(
                AIMessage(
                    content="{}",
                    usage_metadata={"input_tokens": 9, "output_tokens": 1, "total_tokens": 10},
                )
            )
        return answer

    monkeypatch.setattr(ma, "_invoke_structured_model", fake)
    monkeypatch.setattr(
        mg,
        "decide_route",
        lambda *_a, **_k: mg.Route(
            mg.TIER_LITE, "테스트 고정", price_research=False, allowed=(mg.TIER_LITE,)
        ),
    )
    body = tw._worker_body()
    body["resolved_region"] = label
    body["request"] = {"servings": 2, "fridge_only": False, "latitude": LAT, "longitude": LNG}
    with TestClient(create_worker_app()) as worker:
        res = worker.post(WORKER_PATH, json=body, headers={TOKEN_HEADER: tw.TOKEN})
    assert res.status_code == 200, res.text
    data = res.json()
    assert data["output"]["resolved_region"] == expected
    _assert_no_coordinates("worker response", res.text)
    assert prompts
    for prompt in prompts:
        _assert_no_coordinates("prompt", prompt)
    assert any(f"기준 지역: {expected}\n" in prompt for prompt in prompts)
