"""Phase 252: 메뉴가 하나도 없을 때도 실제 요리 목록으로 대신 만들기 (워커).

Phase 251 은 모델이 낸 메뉴가 모두 실제로 없는 요리 이름에 걸렸을 때만 대신 만들었다. 이제는
다른 이유(못 먹는 재료·조리 시간·냉장고 재료 전용 검증·빈 모델 출력)로 쓸 메뉴가 하나도 없을
때도 같은 방법(`catalog_fallback_menus`)으로 만든다. 만들 수 있는 후보가 없으면 예전처럼 메뉴
0개로 끝난다(냉장고 재료 전용이면 422, 아니면 빈 결과 → Rust 가 fast 로 대체).

표는 `server/tests/fixtures/phase252_cases.json`(+ 냉장고·기대 메뉴는 `phase251_cases.json`)을
Rust 테스트(`server/tests/phase252_no_menu_fallback.rs`)와 같이 읽는다.
"""

from __future__ import annotations

import json
import re
from pathlib import Path
from typing import Any

import pytest
from fastapi.testclient import TestClient
from langchain_core.messages import AIMessage
from langchain_core.outputs import ChatGeneration, LLMResult

from app.core.config import settings
from app.core.errors import AppError
from app.schemas.menu_recommendation import (
    AvailableIngredient,
    MenuRecommendationAgentOutput,
    MissingIngredient,
    RecommendedMenu,
)
from app.services import dish_catalog as dc
from app.services import menu_agent
from app.services import menu_graph as mg
from app.worker import TOKEN_HEADER, WORKER_PATH, create_app

_FIXTURES = Path(__file__).resolve().parents[3] / "server" / "tests" / "fixtures"
CASES: dict[str, Any] = json.loads((_FIXTURES / "phase252_cases.json").read_text(encoding="utf-8"))
P251: dict[str, Any] = json.loads((_FIXTURES / "phase251_cases.json").read_text(encoding="utf-8"))
FALLBACK_CASES = {c["name"]: c for c in P251["fallback_cases"]}
ZERO_CASES = CASES["zero_menu_cases"]


def _inventory(key: str) -> list[dict[str, Any]]:
    rows = [{**r, "quantity": 1.0, "unit": "개", "memo": None} for r in P251["inventories"][key]]
    return mg.sort_by_urgency(rows)


def _strip_nulls(value: Any) -> Any:
    if isinstance(value, dict):
        return {k: _strip_nulls(v) for k, v in value.items() if v is not None}
    if isinstance(value, list):
        return [_strip_nulls(v) for v in value]
    return value


def _titles(menus: list[RecommendedMenu]) -> list[str]:
    return sorted(m.title for m in menus)


def _model_output(case: dict[str, Any]) -> MenuRecommendationAgentOutput:
    return MenuRecommendationAgentOutput(
        menus=[
            RecommendedMenu(
                title=m["title"],
                summary="요약",
                cook_minutes=m["cook_minutes"],
                available_ingredients=[AvailableIngredient(name=n) for n in m["owned"]],
                missing_ingredients=[MissingIngredient(name=n) for n in m["missing"]],
            )
            for m in case["model"]
        ]
    )


class _ScriptedSupervisor:
    def __init__(self, outputs: list[MenuRecommendationAgentOutput | Exception]) -> None:
        self.outputs = outputs
        self.prompts: list[str] = []

    def invoke(self, payload: dict[str, Any], config: Any = None) -> dict[str, Any]:
        self.prompts.append(payload["messages"][0]["content"])
        out = self.outputs[min(len(self.prompts) - 1, len(self.outputs) - 1)]
        if isinstance(out, Exception):
            raise out
        return {"structured_response": out}


def _state(case: dict[str, Any]) -> dict[str, Any]:
    fallback = FALLBACK_CASES[case["fallback_case"]]
    o = fallback["options"]
    context: dict[str, Any] = {
        "servings": 2,
        "fridge_only": o["fridge_only"],
        "prioritize_expiring": o["prioritize_expiring"],
        "selected_item_ids": o["selected_ids"],
    }
    if o["max_cook_minutes"] is not None:
        context["max_cook_minutes"] = o["max_cook_minutes"]
    return {
        "inventory": [dict(r) for r in _inventory(fallback["inventory"])],
        "request_context": context,
        "resolved_region": "서울",
        "preferred_marts": "",
        "recent_menus": o["recent"],
        "recently_cooked": o["cooked"],
        "disliked_menus": o["disliked"],
        "avoid_ingredients": o["avoid"],
        "notices": [],
        "route": None,
        "agent_output": None,
    }


def _run(
    case: dict[str, Any], outputs: list[Any] | None = None, **build: Any
) -> tuple[dict[str, Any], _ScriptedSupervisor]:
    sup = _ScriptedSupervisor(outputs if outputs is not None else [_model_output(case)])
    final = menu_agent.build_menu_graph(sup, verify_youtube=False, **build).invoke(_state(case))
    return final, sup


def _case(name: str) -> dict[str, Any]:
    return next(c for c in ZERO_CASES if c["name"] == name)


_TRACE_TEXT = re.compile(r"^[A-Za-z0-9_.:-]{1,40}$")


def _assert_counts_only(value: Any) -> None:
    """Rust `validate_worker_trace` 와 같은 규칙: 숫자·불리언·null·짧은 코드 문자열만."""
    if isinstance(value, dict):
        for k, v in value.items():
            assert _TRACE_TEXT.match(k), k
            _assert_counts_only(v)
    elif isinstance(value, list):
        for v in value:
            _assert_counts_only(v)
    elif isinstance(value, str):
        assert _TRACE_TEXT.match(value), value
    else:
        assert value is None or isinstance(value, (bool, int, float))


# ---------------------------------------------------------------------------
# 공유 표
# ---------------------------------------------------------------------------


def test_strings_match_the_shared_fixture() -> None:
    s = CASES["strings"]
    assert mg.CATALOG_FALLBACK_REASON_ALL_UNREAL == s["reason_all_unreal"]
    assert mg.CATALOG_FALLBACK_REASON_NO_MENU == s["reason_no_menu"]
    assert menu_agent.FRIDGE_ONLY_NO_MENU_CODE == s["fridge_only_code"]
    assert mg.catalog_fallback_reason(0, 0) is None
    assert mg.catalog_fallback_reason(3, 0) is None
    assert mg.catalog_fallback_reason(3, 2) == "all_unreal"
    assert mg.catalog_fallback_reason(0, 2) == "no_menu"


def test_fixture_covers_every_zero_menu_reason() -> None:
    assert {c["why"] for c in ZERO_CASES} == {"empty", "avoid", "cook_time", "fridge_only"}
    assert sum(1 for c in ZERO_CASES if c["titles"]) >= 6
    assert {c["error_code"] for c in ZERO_CASES if not c["titles"]} == {
        "NO_MENU_FOUND",
        "NO_FRIDGE_ONLY_MENU_FOUND",
    }
    for c in ZERO_CASES:
        expected = FALLBACK_CASES[c["fallback_case"]]
        assert c["titles"] == sorted(m["title"] for m in expected["menus"]), c["name"]
        assert (c["reason"] is None) == (not c["titles"]) == (c["error_code"] is not None)


@pytest.mark.parametrize("case", ZERO_CASES, ids=[c["name"] for c in ZERO_CASES])
def test_zero_menu_outcomes_match_the_shared_fixture(case: dict[str, Any]) -> None:
    final, sup = _run(case)
    expected = FALLBACK_CASES[case["fallback_case"]]
    output: MenuRecommendationAgentOutput = final["agent_output"]
    # 먼저 한 번 다시 만든다(주된 처방) — 그래도 쓸 메뉴가 없을 때만 대신 만든다
    assert len(sup.prompts) == 2, case["name"]
    assert _titles(output.menus) == case["titles"]
    trace = final["trace"]
    _assert_counts_only(trace)
    if not case["titles"]:
        # 만들 수 있는 후보가 없다: 예전처럼 메뉴 0개(안내·표시 없음)
        assert output.menus == [] and final["catalog_fallback"] == 0
        assert final.get("catalog_fallback_reason") is None
        assert mg.CATALOG_FALLBACK_NOTICE not in final["notices"]
        assert "catalog_fallback" not in trace["fallback"]
        assert "catalog_fallback_reason" not in trace["fallback"]
        assert trace["menus"] == 0
        return
    # 메뉴 내용은 Phase 251 순수 함수 결과(공유 표)와 같다
    want = {m["title"]: m for m in expected["menus"]}
    for menu in output.menus:
        assert _strip_nulls(menu.model_dump()) == want[menu.title], case["name"]
        assert dc.in_catalog(menu.title) == menu.title
        assert mg.is_catalog_fallback_menu(menu)
    assert final["notices"][0] == mg.CATALOG_FALLBACK_NOTICE
    assert final["notices"].count(mg.CATALOG_FALLBACK_NOTICE) == 1
    assert output.fallback_notice is None
    assert final["catalog_fallback"] == len(output.menus)
    assert final["catalog_fallback_reason"] == case["reason"] == "no_menu"
    assert trace["fallback"]["catalog_fallback"] is True
    assert trace["fallback"]["catalog_fallback_reason"] == "no_menu"
    assert "unreal_kept" not in trace["fallback"] and "unreal" not in trace["dropped"]
    assert trace["menus"] == len(output.menus)
    assert trace["catalog"]["in_catalog"] == len(output.menus)
    assert trace["catalog"]["off_catalog"] == 0
    assert len(json.dumps(trace)) < 4096


# ---------------------------------------------------------------------------
# 그래프: 메뉴가 0개가 되는 길마다
# ---------------------------------------------------------------------------


def test_avoid_drop_keeps_its_notice_after_the_fallback_notice() -> None:
    final, _ = _run(_case("all_dropped_by_avoid"))
    notices = final["notices"]
    assert notices[0] == mg.CATALOG_FALLBACK_NOTICE and len(notices) == 2
    assert "돼지고기" in notices[1]
    trace = final["trace"]
    assert trace["dropped"]["avoid"] == 4  # 두 차례 × 메뉴 2개
    assert trace["rejections"] == {mg.REJECT_AVOID: 4}
    # 대신 만든 메뉴는 못 먹는 재료를 쓰지 않는다
    for menu in final["agent_output"].menus:
        assert all("돼지고기" not in a.name for a in menu.available_ingredients)


def test_cook_time_drop_builds_only_quick_dishes() -> None:
    final, _ = _run(_case("all_dropped_by_cook_time"))
    assert final["trace"]["dropped"]["cook_time"] == 4
    for menu in final["agent_output"].menus:
        assert menu.cook_minutes is not None and menu.cook_minutes <= 15
    assert final["notices"][0] == mg.CATALOG_FALLBACK_NOTICE


def test_fridge_only_drop_builds_fridge_only_safe_menus() -> None:
    case = _case("all_dropped_by_fridge_only_verification")
    final, _ = _run(case)
    output: MenuRecommendationAgentOutput = final["agent_output"]
    assert output.fridge_only is True and len(output.menus) == 2
    assert final["trace"]["dropped"]["fridge_only"] == 4
    ids = {r["id"] for r in _inventory("complaint")}
    for menu in output.menus:
        assert menu.missing_ingredients == [] and menu.pantry_seasonings == []
        assert all(a.matched_item_id in ids for a in menu.available_ingredients)
    # 냉장고 재료 전용 검사(기존 함수)를 그대로 통과한다 — 422 가 나가지 않는다
    menu_agent.ensure_fridge_only_menus(
        output, menu_agent.MenuRecommendationRequest(fridge_only=True)
    )


def test_fridge_only_without_candidate_still_raises_the_original_error() -> None:
    final, _ = _run(_case("only_disliked_candidate_keeps_fridge_only_error"))
    output: MenuRecommendationAgentOutput = final["agent_output"]
    assert output.menus == []
    with pytest.raises(AppError) as err:
        menu_agent.ensure_fridge_only_menus(
            output, menu_agent.MenuRecommendationRequest(fridge_only=True)
        )
    assert err.value.code == "NO_FRIDGE_ONLY_MENU_FOUND" and err.value.status_code == 422


def test_selected_item_fallback_uses_it_or_stays_empty() -> None:
    final, _ = _run(_case("empty_output_selected_item_is_used"))
    assert all(m.used_selected_items == ["미나리"] for m in final["agent_output"].menus)
    # 고른 재료를 쓰는 후보가 없으면 만들지 않는다
    final2, _ = _run(_case("selected_item_without_candidate_keeps_no_menu_found"))
    assert final2["dish_candidates"] == [] and final2["agent_output"].menus == []


def test_no_fallback_when_the_regenerated_round_has_a_menu() -> None:
    case = _case("all_dropped_by_avoid")
    real = MenuRecommendationAgentOutput(
        menus=[
            RecommendedMenu(
                title="순두부찌개",
                summary="요약",
                available_ingredients=[AvailableIngredient(name="순두부")],
            )
        ]
    )
    final, sup = _run(case, [_model_output(case), real])
    assert len(sup.prompts) == 2
    # Phase 267: 다시 만든 차례의 메뉴 하나는 그대로 쓰고, 모자란 자리 하나만 목록의 후보로 채운다
    # (모두 바꾸지는 않는다 — 안내 문구도 "대신 골랐어요"가 아니다)
    titles = _titles(final["agent_output"].menus)
    assert len(titles) == 2 and "순두부찌개" in titles
    assert final["catalog_fallback"] == 1
    assert final["catalog_fallback_reason"] == mg.CATALOG_FALLBACK_REASON_PARTIAL_FILL
    assert mg.CATALOG_FALLBACK_NOTICE not in final["notices"]
    assert dc.CATALOG_PARTIAL_FILL_NOTICE in final["notices"]
    assert final["trace"]["fallback"]["catalog_fallback_reason"] == "partial_fill"


def test_fallback_when_regenerate_cannot_run_or_fails() -> None:
    case = _case("all_dropped_by_cook_time")
    # 다시 만들 수 없을 때(시간·호출 상한): LLM 호출이 늘지 않는다
    final, sup = _run(case, can_regenerate=lambda: False)
    assert len(sup.prompts) == 1
    assert _titles(final["agent_output"].menus) == case["titles"]
    assert final["trace"]["fallback"]["catalog_fallback_reason"] == "no_menu"
    # 앞 차례에 쓸 메뉴가 없는데 다시 만들기가 실패하면(시간 초과 등) 예전처럼 오류로 끝난다.
    # "메뉴 없음"이 아니라 모델 호출 실패다(Rust 가 fast 로 대체하고, 거기서도 0개면 대신 만든다)
    with pytest.raises(TimeoutError):
        _run(case, [_model_output(case), TimeoutError("regenerate timed out")])


def test_all_unreal_reason_is_still_reported() -> None:
    # Phase 251 의 길: 모두 실제로 없는 요리 이름 → 사유 코드는 all_unreal
    case = dict(_case("empty_output_normal"))
    invented = MenuRecommendationAgentOutput(
        menus=[
            RecommendedMenu(
                title="샤인머스켓 미나리 오리엔탈 무침",
                summary="요약",
                available_ingredients=[
                    AvailableIngredient(name="샤인머스켓"),
                    AvailableIngredient(name="미나리"),
                ],
            )
        ]
    )
    final, _ = _run(case, [invented])
    assert _titles(final["agent_output"].menus) == case["titles"]
    assert final["catalog_fallback_reason"] == "all_unreal"
    assert final["trace"]["fallback"]["catalog_fallback_reason"] == "all_unreal"


def test_failing_builder_ends_with_zero_menus_as_before(monkeypatch: pytest.MonkeyPatch) -> None:
    def boom(*_a: Any, **_k: Any) -> Any:
        raise RuntimeError("catalog broken")

    monkeypatch.setattr(mg, "catalog_fallback_menus", boom)
    final, _ = _run(_case("empty_output_normal"))
    assert final["agent_output"].menus == [] and final["catalog_fallback"] == 0
    assert final["notices"] == []


def test_trace_reason_only_accepts_the_known_codes() -> None:
    base = {"catalog_fallback": 2, "kept_menus": []}
    for reason in ("all_unreal", "no_menu"):
        trace = mg.build_trace({**base, "catalog_fallback_reason": reason})
        assert trace["fallback"]["catalog_fallback_reason"] == reason
    # 정해진 코드가 아니면(글·이름) 넣지 않는다
    for bad in ("돼지고기김치찌개", "other", 3, None):
        trace = mg.build_trace({**base, "catalog_fallback_reason": bad})
        assert trace["fallback"]["catalog_fallback"] is True
        assert "catalog_fallback_reason" not in trace["fallback"]
    # 대신 만들지 않았으면 사유도 없다
    trace = mg.build_trace({"catalog_fallback": 0, "catalog_fallback_reason": "no_menu"})
    assert "catalog_fallback_reason" not in trace["fallback"]


# ---------------------------------------------------------------------------
# 워커 응답까지
# ---------------------------------------------------------------------------

TOKEN = "worker-token-for-tests-0123456789abcdef"


class _WorkerSupervisor:
    def __init__(self, captured: dict[str, Any], output: MenuRecommendationAgentOutput) -> None:
        self.captured = captured
        self.output = output

    def invoke(self, payload: dict[str, Any], config: Any = None) -> Any:
        self.captured["calls"] = self.captured.get("calls", 0) + 1
        message = AIMessage(
            content="ok",
            usage_metadata={"input_tokens": 100, "output_tokens": 50, "total_tokens": 150},
        )
        self.captured["llm"].callbacks[0].on_llm_end(
            LLMResult(generations=[[ChatGeneration(message=message)]])
        )
        return {"structured_response": self.output}


def _post_worker(
    monkeypatch: pytest.MonkeyPatch,
    inventory_key: str,
    request: dict[str, Any],
    output: MenuRecommendationAgentOutput,
) -> tuple[Any, dict[str, Any]]:
    monkeypatch.setattr(settings, "app_env", "local")
    monkeypatch.setattr(settings, "py_ai_worker_token", TOKEN)
    monkeypatch.setattr(settings, "openai_api_key", "sk-test-dummy")
    monkeypatch.setattr(settings, "gemini_api_key", "")
    captured: dict[str, Any] = {}

    def fake_build(**kwargs: Any) -> Any:
        captured.update(kwargs)
        return _WorkerSupervisor(captured, output)

    monkeypatch.setattr(menu_agent, "build_menu_supervisor", fake_build)
    monkeypatch.setattr(
        mg,
        "decide_route",
        lambda *_a, **_k: mg.Route(
            mg.TIER_DEEP, "테스트 고정", allowed=(mg.TIER_DEEP,)
        ),
    )
    body = {
        "inventory": [
            {
                k: v
                for k, v in row.items()
                if k in ("id", "name", "category", "quantity", "unit", "days_until_expiry", "memo")
            }
            for row in _inventory(inventory_key)
        ],
        "request": {"servings": 2, **request},
        "resolved_region": "서울 마포구",
        "preferred_marts": "",
        "bucket": "openai_bulk",
        "provider_preference": "auto",
        "strict": True,
        "usage_totals": {
            b: {"tokens": 0, "requests": 0, "searches": 0}
            for b in ("openai_bulk", "openai_premium", "gemini_free")
        },
        "household_id": 1,
        "recommendation_id": 10,
    }
    with TestClient(create_app()) as client:
        res = client.post(WORKER_PATH, json=body, headers={TOKEN_HEADER: TOKEN})
    return res, captured


def test_worker_returns_catalog_menus_when_the_model_returns_none(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    res, captured = _post_worker(
        monkeypatch, "complaint", {"fridge_only": False}, MenuRecommendationAgentOutput(menus=[])
    )
    assert res.status_code == 200, res.text
    data = res.json()
    assert captured["calls"] == 2  # 생성 + 다시 만들기, 그 밖의 LLM 호출은 없다
    output = MenuRecommendationAgentOutput.model_validate(data["output"])
    # Phase 267: 후보 점수 변경. 보완: 통고기로는 동그랑땡을 권하지 않는다
    assert sorted(_titles(output.menus)) == ["돼지고기김치찌개", "제육볶음"]
    assert data["notices"] == [mg.CATALOG_FALLBACK_NOTICE]
    assert data["trace"]["fallback"]["catalog_fallback"] is True
    assert data["trace"]["fallback"]["catalog_fallback_reason"] == "no_menu"
    _assert_counts_only(data["trace"])
    # 모델 호출 사용량은 그대로 보고한다(대신 만들었다고 사용량을 숨기지 않는다)
    assert data["usage"] and sum(u["total_tokens"] for u in data["usage"]) == 300


def test_worker_fridge_only_returns_catalog_menus_instead_of_422(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    res, _ = _post_worker(
        monkeypatch, "complaint", {"fridge_only": True}, MenuRecommendationAgentOutput(menus=[])
    )
    assert res.status_code == 200, res.text
    output = MenuRecommendationAgentOutput.model_validate(res.json()["output"])
    assert output.fridge_only is True
    # Phase 267: 후보 점수 변경. 보완: 통고기로는 동그랑땡을 권하지 않는다
    assert sorted(_titles(output.menus)) == ["돼지고기김치찌개", "제육볶음"]
    assert res.json()["trace"]["fallback"]["catalog_fallback_reason"] == "no_menu"


def test_worker_fridge_only_without_candidate_still_returns_zero_menus(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    # 워커는 예전처럼 빈 결과(200)를 준다 — Rust 가 `NO_FRIDGE_ONLY_MENU_FOUND`(422)로 끝낸다
    res, _ = _post_worker(
        monkeypatch, "as_is_only", {"fridge_only": True}, MenuRecommendationAgentOutput(menus=[])
    )
    assert res.status_code == 200, res.text
    data = res.json()
    assert data["output"]["menus"] == [] and data["output"]["fridge_only"] is True
    assert data["notices"] == []
    assert "catalog_fallback" not in data["trace"]["fallback"]


def test_worker_without_candidate_still_returns_zero_menus(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    # 일반 요청: 빈 결과(200) 그대로 — Rust 가 fast 경로로 대체한다(Phase 223)
    res, _ = _post_worker(
        monkeypatch, "as_is_only", {"fridge_only": False}, MenuRecommendationAgentOutput(menus=[])
    )
    assert res.status_code == 200, res.text
    data = res.json()
    assert data["output"]["menus"] == []
    assert mg.CATALOG_FALLBACK_NOTICE not in data["notices"]
    assert "catalog_fallback" not in data["trace"]["fallback"]
