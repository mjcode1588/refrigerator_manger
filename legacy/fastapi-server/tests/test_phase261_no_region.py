"""Phase 261 — 동네 기능을 없앴다: 지역·단골 마트는 어디에도 쓰이지 않고 밖으로 나가지 않는다.

가구에 지역(`region_name`)·단골 마트(`preferred_marts`)가 저장돼 있고, 예전 앱이 요청에
`region_override`·좌표를 실어 보내도:

- 프롬프트·검색 질의·워커 응답·저장 결과·API 응답·활동 기록 어디에도 지역 이름·마트 이름·좌표가 없다
- 결과의 `resolved_region` 은 언제나 `대한민국`(`NEUTRAL_REGION`) — 예전 앱이 화면 머리말에 그대로
  쓰는 칸이라 빈 글로 두지 않는다
- 예전에 저장된 결과(지역 이름·좌표가 든 것)를 읽어도 같은 고정 값만 돌려준다
- 가구 지역 설정 API(`location-settings`)는 예전 앱을 위해 그대로 동작한다(저장만 하고 쓰지 않는다)

Phase 257 의 좌표 검사(`test_phase257_region_privacy.py`)를 이어받아 넓힌 것이다.
Rust `server/tests/phase261_no_region.rs` 와 같은 기대값이다.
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
    NEUTRAL_REGION,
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
OVERRIDE = "부산 해운대구 우동"
MART = "킴스클럽 역삼점"
GPS_LABEL = "서울 강남구 역삼동 (GPS 37.4979, 127.0276)"
GPS_ONLY_LABEL = "GPS (37.4979, 127.0276)"
# 어디에도 나오면 안 되는 낱말(가구 지역·직접 적은 지역·단골 마트의 토막)
LOCATION_WORDS = ("서울", "강남", "역삼", "부산", "해운대", "우동", "킴스클럽")
# (가구 지역, 좌표·`region_override` 를 보내는지)
CASES: list[tuple[str | None, bool]] = [(REGION, True), (None, True), (REGION, False)]
# 시각의 초(`12:00:37.49…`)와 헷갈리지 않게 앞 글자가 숫자·`:` 가 아닌 것만 본다
_COORDINATE = re.compile(r"(^|[^0-9:])(37\.49|127\.02)")


def _assert_no_location(what: str, text: str) -> None:
    """글 어디에도 좌표·`GPS`·지역 이름·단골 마트 이름이 없어야 한다."""
    assert "gps" not in text.lower(), f"{what}: {text}"
    assert not _COORDINATE.search(text), f"{what}: {text}"
    for word in LOCATION_WORDS:
        assert word not in text, f"{what}: {word}: {text}"


def _request(old_app: bool) -> MenuRecommendationRequest:
    location = (
        {"latitude": LAT, "longitude": LNG, "region_override": OVERRIDE} if old_app else {}
    )
    return MenuRecommendationRequest(**location)


# ---------------------------------------------------------------------------
# 결과의 지역 칸·샘플 결과
# ---------------------------------------------------------------------------


def test_region_helpers_are_gone_and_the_result_field_is_constant() -> None:
    assert NEUTRAL_REGION == "대한민국"
    for name in ("resolve_region_label", "result_region_label", "privacy_safe_region"):
        assert not hasattr(ma, name), name
    assert _request(True).region_override is None
    # 검증 단계: 모델·워커가 어떤 값을 적어 와도 결과에는 고정 값만
    for label in (GPS_LABEL, GPS_ONLY_LABEL, REGION, OVERRIDE, ""):
        raw = MenuRecommendationAgentOutput(
            resolved_region=label, menus=[RecommendedMenu(title="두부김치", summary="요약")]
        )
        verified = ma.verify_and_match_output(raw, [], verify_youtube=False)
        assert verified.resolved_region == NEUTRAL_REGION
        _assert_no_location("verified", verified.model_dump_json())


def test_stub_output_names_no_place() -> None:
    out = ma._generate_stub_output([], _request(True))
    assert out.resolved_region == NEUTRAL_REGION
    dumped = out.model_dump_json()
    _assert_no_location("stub output", dumped)
    for word in ("주변", "도보", "동네", NEUTRAL_REGION + ")"):
        assert word not in dumped, word
    stores = [
        option.store_name
        for menu in out.menus
        for missing in menu.missing_ingredients
        for option in (*missing.nearby_mart_options, *missing.online_shopping_options)
    ]
    assert stores and all("(" not in store for store in stores), stores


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
        json={"name": "우리집", "create_default_locations": True},
        headers=headers,
    ).json()["id"]
    if region is not None:
        # 예전 앱의 가구 지역 설정은 그대로 받는다(저장하고 그대로 돌려준다)
        res = client.patch(
            f"/api/v1/households/{hh_id}/location-settings",
            json={"region_name": region, "preferred_marts": MART},
            headers=headers,
        )
        assert res.status_code == 200, res.text
        assert res.json()["region_name"] == region
        assert res.json()["preferred_marts"] == MART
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


@pytest.mark.parametrize(("region", "old_app"), CASES)
def test_api_stores_and_returns_no_location(
    client: TestClient,
    sqlite_engine: Engine,
    stub_mode: None,
    region: str | None,
    old_app: bool,
) -> None:
    headers = _login(client, "동네", "phase261-region@example.com")
    hh_id = _household(client, headers, region)
    body: dict[str, Any] = {"servings": 2}
    if old_app:
        body.update(latitude=LAT, longitude=LNG, region_override=OVERRIDE)
    base = f"/api/v1/households/{hh_id}/menu-recommendations"
    res = client.post(base, json=body, headers=headers)
    assert res.status_code == 201, res.text
    data = res.json()
    assert data["status"] == "SUCCEEDED"
    assert data["resolved_region"] == NEUTRAL_REGION
    _assert_no_location("API response", res.text)

    session = sessionmaker(bind=sqlite_engine)()
    try:
        row = session.get(MenuRecommendation, data["id"])
        assert row is not None
        assert json.loads(row.result_json)["resolved_region"] == NEUTRAL_REGION
        _assert_no_location("result_json", row.result_json)
        log = session.scalars(
            select(ActivityLog).where(
                ActivityLog.entity_type == "MENU_RECOMMENDATION",
                ActivityLog.entity_id == data["id"],
            )
        ).one()
        assert json.loads(log.detail_json or "{}")["resolved_region"] == NEUTRAL_REGION
        _assert_no_location("activity log", log.detail_json or "")
        # 저장하는 요청 조건에도 직접 적은 지역은 없다(키는 남고 값은 null)
        stored_request = json.loads(row.request_context_json)
        assert stored_request["region_override"] is None
        for word in LOCATION_WORDS:
            assert word not in row.request_context_json, word
    finally:
        session.close()

    # 목록·상세 응답도 같다
    for url in (base, f"{base}/{data['id']}"):
        got = client.get(url, headers=headers)
        assert got.status_code == 200, got.text
        _assert_no_location(url, got.text)


def test_rows_stored_before_the_change_are_read_without_any_region(
    client: TestClient, sqlite_engine: Engine, stub_mode: None
) -> None:
    headers = _login(client, "옛기록", "phase261-old-rows@example.com")
    hh_id = _household(client, headers, REGION)
    base = f"/api/v1/households/{hh_id}/menu-recommendations"
    rec_id = client.post(base, json={"servings": 2}, headers=headers).json()["id"]
    # 전 버전이 저장한 꼴로 바꾼다(지역 이름, 좌표가 붙은 이름표, 좌표만 있는 이름표)
    for old in (REGION, GPS_LABEL, GPS_ONLY_LABEL):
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
            _assert_no_location(url, got.text)
            found = got.json()
            record = found[0] if isinstance(found, list) else found
            assert record["resolved_region"] == NEUTRAL_REGION


# ---------------------------------------------------------------------------
# 워커: 예전 API 서버가 지역·단골 마트·`region_override` 를 보내도 쓰지 않는다
# ---------------------------------------------------------------------------


def _worker_answer(region: str) -> MenuRecommendationAgentOutput:
    return MenuRecommendationAgentOutput(
        resolved_region=region,  # 모델이 되돌려 쓴 값은 쓰지 않는다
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


@pytest.mark.parametrize(
    "contract",
    [
        # 예전 API 서버: 지역 이름(좌표가 붙은 것 포함)·단골 마트·직접 적은 지역을 보낸다
        {"resolved_region": GPS_LABEL, "preferred_marts": MART, "region_override": OVERRIDE},
        {"resolved_region": REGION, "preferred_marts": MART, "region_override": OVERRIDE},
        # 새 API 서버: 고정 값과 null
        {"resolved_region": NEUTRAL_REGION, "preferred_marts": None, "region_override": None},
        # 키가 아예 없어도 된다
        {},
        # 형식·길이를 검사하지 않는다
        {"resolved_region": "가" * 5000, "preferred_marts": ["x"], "region_override": 7},
    ],
)
def test_worker_ignores_region_fields_of_any_api_version(
    monkeypatch: pytest.MonkeyPatch, contract: dict[str, Any]
) -> None:
    monkeypatch.setattr(settings, "app_env", "local")
    monkeypatch.setattr(settings, "py_ai_worker_token", tw.TOKEN)
    monkeypatch.setattr(settings, "openai_api_key", "sk-test-dummy")
    monkeypatch.setattr(settings, "gemini_api_key", "")
    monkeypatch.setattr(settings, "daiso_mcp_enabled", False)
    prompts: list[str] = []
    answer = _worker_answer(GPS_LABEL)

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
    body.pop("resolved_region", None)
    body.pop("preferred_marts", None)
    body["request"] = {"servings": 2, "fridge_only": False, "latitude": LAT, "longitude": LNG}
    for key, value in contract.items():
        if key == "region_override":
            body["request"][key] = value
        else:
            body[key] = value
    with TestClient(create_worker_app()) as worker:
        res = worker.post(WORKER_PATH, json=body, headers={TOKEN_HEADER: tw.TOKEN})
    assert res.status_code == 200, res.text
    data = res.json()
    assert data["output"]["resolved_region"] == NEUTRAL_REGION
    _assert_no_location("worker response", res.text)
    assert prompts
    for prompt in prompts:
        _assert_no_location("prompt", prompt)
        for word in ("기준 지역", "선호 마트", "주변", NEUTRAL_REGION, "가가가가"):
            assert word not in prompt, word
    assert any(prompt.startswith("요청 조건: ") for prompt in prompts)


def test_price_lookup_query_and_daiso_calls_carry_no_region(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    """워커 가격 조사: 편의점 상품 조회(daiso-mcp)에는 상품 이름만, Gemini 검색 질의에는 재료
    이름만 나간다."""
    from app.services.ai_quota import AiUsageContext, MemoryUsageStore

    monkeypatch.setattr(settings, "daiso_mcp_enabled", True)
    monkeypatch.setattr(settings, "gemini_api_key", "gm-test")
    sent: list[tuple[str, dict[str, Any]]] = []
    queries: list[str] = []

    def fake_mcp(self: Any, tool_name: str, arguments: dict[str, Any]) -> dict[str, Any]:
        sent.append((tool_name, arguments))
        return {"ok": True, "fallback": False, "data": []}

    def fake_research(ctx: Any, task: str, prompt: str) -> str:
        queries.append(prompt)
        return "대파 | 쿠팡 | 2,500원 | https://www.coupang.com/np/search?q=x"

    monkeypatch.setattr(ma.DaisoMcpClient, "_call_mcp_tool", fake_mcp)
    monkeypatch.setattr(ma, "grounded_research", fake_research)
    results, status = ma.lookup_missing_prices(
        AiUsageContext(store=MemoryUsageStore()), ["대파"], lambda: None
    )
    assert status == "done" and results
    assert sent == [("search_products", {"service": "gs25", "query": "대파", "pageSize": 3})]
    assert len(queries) == 1 and queries[0].startswith("아래 식재료의 현재 가격을 찾아 주세요.")
    for word in ("지역", "주변", "기준으로", NEUTRAL_REGION):
        assert word not in queries[0], word
    assert not hasattr(ma.DaisoMcpClient, "search_nearby_marts")
