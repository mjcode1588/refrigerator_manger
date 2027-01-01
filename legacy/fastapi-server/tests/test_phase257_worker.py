"""Phase 257: 후보 가운데 하나를 고르는 칸(`catalog_title`)과 모델에게 묻지 않는 칸 (워커).

- A: 프롬프트에 보인 후보가 3개 이상이면 lite·standard 등급의 응답 형식(OpenAI strict·Gemini)
  메뉴 맨 앞에 필수 칸 `catalog_title`(enum: 보인 후보 제목 + `후보에 없음`)을 넣는다. 검증 전에
  그 값을 제목에 반영하고 비운다. deep 등급(총괄 에이전트)은 응답 형식이 고정이라 그대로다.
- B: 서버가 덮어쓰는 칸(`used_expiring_items`, `resolved_region`, `fridge_only`,
  `selected_item_ids`, `selected_item_names`)은 응답 형식에서 뺀다. 값은 전과 같이 받고 보낸다.
- D: 실행 요약 `catalog.picked`·`catalog.not_in_list`(수만).

표는 `server/tests/fixtures/phase257_cases.json` 하나를 Rust 테스트
(`server/tests/phase257_catalog_title.rs`)와 같이 읽는다. 한쪽만 고치면 그쪽 테스트가 깨진다.
"""

from __future__ import annotations

import json
import re
from pathlib import Path
from typing import Any

import httpx
import pytest
from fastapi.testclient import TestClient
from langchain_core.messages import AIMessage

from app.core.config import settings
from app.schemas.menu_recommendation import (
    AvailableIngredient,
    MenuRecommendationAgentOutput,
    MenuRecommendationResponse,
    RecommendedMenu,
)
from app.services import dish_catalog as dc
from app.services import menu_agent as ma
from app.services import menu_graph as mg
from app.services.ai_quota import BUCKET_GEMINI_FREE, AiUsageContext, MemoryUsageStore
from app.services.gemini_client import GeminiResult, to_gemini_schema
from app.worker import TOKEN_HEADER, WORKER_PATH, create_app
from tests.graph_helpers import graph_from_supervisor

_SERVER = Path(__file__).resolve().parents[3] / "server"
_FIXTURES = _SERVER / "tests" / "fixtures"
_SCHEMAS = _SERVER / "src" / "ai" / "schemas"
CASES: dict[str, Any] = json.loads((_FIXTURES / "phase257_cases.json").read_text(encoding="utf-8"))
P256: dict[str, Any] = json.loads((_FIXTURES / "phase256_cases.json").read_text(encoding="utf-8"))
P251: dict[str, Any] = json.loads((_FIXTURES / "phase251_cases.json").read_text(encoding="utf-8"))
FAST = {c["name"]: c for c in P256["fast_prompts"]}
SCHEMAS = {c["name"]: c for c in CASES["schemas"]}
COMPLAINT: list[str] = SCHEMAS["complaint_fridge_12_candidates"]["titles"]
TOKEN = "phase257-worker-token"
FIELD = dc.CATALOG_TITLE_FIELD
SENTINEL = dc.CATALOG_NOT_IN_LIST


def _dumps(value: Any) -> str:
    return json.dumps(value, ensure_ascii=False)


def _fast_prompt(case: dict[str, Any], catalog_choice: bool) -> str:
    return ma.fast_user_prompt(
        request_context=case["request"],
        selected=case["selected"],
        other=case["other"],
        recipe_research=case["recipe_research"],
        candidates=case["candidates"],
        context_rules=case["context_rules"],
        research_from_candidates=case["research_from_candidates"],
        catalog_choice=catalog_choice,
        # Phase 267: 후보에 쓰이지 않아 이름만 적는 품목(없으면 빈 목록)
        other_names=case.get("other_names") or [],
    )


def _strict(case: dict[str, Any]) -> bool:
    """Phase 267: 이 요청이 후보만 고르게 하는 요청인지(보인 후보 4개 이상·조건 없음)."""
    request = case["request"]
    return dc.candidates_only(
        case["candidates"],
        style_preference=request.get("style_preference"),
        has_avoid=bool(request.get("exclude_ingredients")),
        max_cook_minutes=request.get("max_cook_minutes"),
        has_selected=bool(case["selected"]),
    )


# ---------------------------------------------------------------------------
# 문장·상수 (Rust 와 글자 하나까지 같다)
# ---------------------------------------------------------------------------


def test_constants_match_the_shared_fixture() -> None:
    c = CASES["constants"]
    assert c["field"] == dc.CATALOG_TITLE_FIELD == "catalog_title"
    assert c["not_in_list"] == dc.CATALOG_NOT_IN_LIST == "후보에 없음"
    assert c["choice_min"] == dc.CATALOG_CHOICE_MIN == ma.RESEARCH_CANDIDATE_MIN
    assert c["description"] == dc.CATALOG_TITLE_DESCRIPTION
    assert c["prompt_rule"] == dc.CATALOG_CHOICE_PROMPT_RULE
    assert dc.CATALOG_CHOICE_PROMPT_RULE == (
        "- 각 메뉴의 catalog_title에는 고른 후보의 이름을 그대로 넣고, "
        '후보 밖에서 보충한 메뉴만 "후보에 없음"으로 둡니다.'
    )


# ---------------------------------------------------------------------------
# A. 후보 제목 — 프롬프트에 보인 것만, 3개 이상일 때만
# ---------------------------------------------------------------------------


def test_choice_titles_are_the_candidates_shown_in_the_prompt() -> None:
    cases = CASES["choice_titles"]
    assert len(cases) >= 33
    with_field = truncated = 0
    for c in cases:
        name = c["name"]
        cands = c["candidates"] if "candidates" in c else FAST[name]["candidates"]
        shown = dc.prompt_candidate_titles(cands)
        choice = dc.catalog_choice_titles(cands)
        assert shown == c["shown"], name
        assert choice == c["choice"], name
        block = dc.candidates_block(cands)
        at = 0
        for title in shown:
            at = block.index(f"{title}[", at)  # Phase 267: 제목 뒤에 `[조리 시간]`
        if len(shown) < len(cands):
            truncated += 1
            # (`두부찌개` 는 `순두부찌개` 안에도 있으므로 조각의 머리로 찾는다)
            assert f", {cands[len(shown)]['title']}[" not in block, name
        if len(shown) >= dc.CATALOG_CHOICE_MIN:
            with_field += 1
            assert choice == shown, name
        else:
            assert choice == [], name
        for title in choice:
            # 실제 후보 고르기로 만든 경우(점검 냉장고)와 표에 직접 적은 후보는 모두 실제 요리
            # 목록의 제목이다(사용자 글·냉장고 품목 이름이 아니다)
            if name.startswith("audit_") or "candidates" in c:
                assert dc.in_catalog_or_none(title) is not None, (name, title)
            assert title != SENTINEL
    assert with_field >= 11
    assert truncated >= 1


def test_prompt_rule_appears_only_with_the_field() -> None:
    cases = CASES["fast_prompts"]
    assert len(cases) >= 30
    with_rule = 0
    for c in cases:
        name = c["name"]
        src = FAST[name]
        choice = bool(dc.catalog_choice_titles(src["candidates"]))
        assert choice == c["catalog_choice"], name
        prompt = _fast_prompt(src, choice)
        assert prompt == c["prompt"], name
        lines = prompt.split("\n")
        # Phase 267: 후보만 고르게 하는 요청은 `후보에 없음` 이야기가 없는 규칙 줄을 쓴다
        strict = _strict(src)
        choice_rule = (
            dc.CATALOG_CHOICE_PROMPT_RULE_STRICT if strict else dc.CATALOG_CHOICE_PROMPT_RULE
        )
        other_rule = (
            dc.CATALOG_CHOICE_PROMPT_RULE if strict else dc.CATALOG_CHOICE_PROMPT_RULE_STRICT
        )
        count = lines.count(choice_rule)
        assert other_rule not in lines, name
        if choice:
            with_rule += 1
            assert count == 1, name
            at = lines.index(
                dc.CANDIDATE_PROMPT_RULE_STRICT if strict else dc.CANDIDATE_PROMPT_RULE
            )
            assert lines[at + 1] == choice_rule, name
            assert prompt.endswith(f"- {ma.DATA_ONLY_GUARD}"), name
            without = _fast_prompt(src, False).split("\n")
            assert lines == [*without[: at + 1], choice_rule, *without[at + 1 :]]
            assert ('"후보에 없음"' in prompt) is (not strict), name
        else:
            assert count == 0 and FIELD not in prompt, name
            assert prompt == src["expected"], name
            if not src["candidates"]:
                assert _fast_prompt(src, True) == prompt, name
    assert with_rule >= 11
    # 후보 구역이 없으면 켜도 넣지 않는다
    rules = ma._phase23_prompt_rules(
        fridge_only=False, has_selected=False, web_search=False, catalog_choice=True
    )
    assert FIELD not in rules


# ---------------------------------------------------------------------------
# A. 요청마다 만드는 응답 형식
# ---------------------------------------------------------------------------


def _assert_strict(node: Any, path: str = "") -> int:
    """OpenAI strict 형식의 규칙: 모든 객체가 `additionalProperties: false` 이고 `required` 가 모든
    칸을 든다. 본 객체 수를 돌려준다."""
    seen = 0
    if isinstance(node, dict):
        props = node.get("properties")
        if isinstance(props, dict):
            seen += 1
            assert node.get("additionalProperties") is False, path
            assert node.get("required") == list(props), path
        for key, value in node.items():
            seen += _assert_strict(value, f"{path}/{key}")
    elif isinstance(node, list):
        for i, value in enumerate(node):
            seen += _assert_strict(value, f"{path}/{i}")
    return seen


def test_static_schemas_are_the_ones_the_rust_server_sends() -> None:
    """Rust 가 싣는 고정 형식 파일 셋은 이 Pydantic 모델에서 나온 것과 글자 하나까지 같다."""

    def read(name: str) -> str:
        return (_SCHEMAS / name).read_text(encoding="utf-8")

    def dump(value: Any) -> str:
        return json.dumps(value, ensure_ascii=False, indent=1)

    assert read("openai_response_format.json") == dump(ma._openai_strict_response_format())
    assert read("menu_output_pydantic.json") == dump(
        MenuRecommendationAgentOutput.model_json_schema()
    )
    assert read("gemini_response_schema.expected.json") == dump(
        to_gemini_schema(MenuRecommendationAgentOutput)
    )
    # 후보가 없으면 고정 형식 그대로
    assert ma.openai_response_format_for(None) == ma._openai_strict_response_format()
    assert ma.openai_response_format_for([]) == SCHEMAS["no_field"]["openai"]
    assert ma.gemini_response_schema_for([]) == SCHEMAS["no_field"]["gemini"]
    assert ma.gemini_response_schema_for(None) == to_gemini_schema(MenuRecommendationAgentOutput)
    assert FIELD not in _dumps(ma.openai_response_format_for([]))
    # 만든 형식을 고쳐도 고정 형식은 그대로다(사본)
    changed = ma.openai_response_format_for(COMPLAINT)
    changed["json_schema"]["schema"]["$defs"]["RecommendedMenu"]["properties"].clear()
    assert FIELD not in _dumps(ma._openai_strict_response_format())
    assert ma.openai_response_format_for(COMPLAINT) == (
        SCHEMAS["complaint_fridge_12_candidates"]["openai"]
    )


def test_openai_schema_with_twelve_candidates_is_a_valid_strict_schema() -> None:
    case = SCHEMAS["complaint_fridge_12_candidates"]
    assert len(COMPLAINT) == 12 == mg.DISH_CANDIDATE_LIMIT
    fmt = ma.openai_response_format_for(COMPLAINT)
    assert _dumps(fmt) == _dumps(case["openai"])
    assert fmt["type"] == "json_schema"
    assert fmt["json_schema"]["strict"] is True
    assert fmt["json_schema"]["name"] == "MenuRecommendationAgentOutput"
    schema = fmt["json_schema"]["schema"]
    # Phase 263: 가격 후보 객체가 형식에서 빠졌다
    assert _assert_strict(schema) == 4  # 최상위 + 메뉴 + 보유 재료 + 부족 재료
    menu = schema["$defs"]["RecommendedMenu"]
    assert list(menu["properties"])[:2] == [FIELD, "title"]
    assert menu["required"][0] == FIELD
    assert menu["properties"][FIELD] == {
        "description": dc.CATALOG_TITLE_DESCRIPTION,
        "enum": [*COMPLAINT, SENTINEL],
        "title": "Catalog Title",
        "type": "string",
    }
    # 고정 형식과는 그 칸 하나만 다르다
    del menu["properties"][FIELD]
    menu["required"].remove(FIELD)
    assert _dumps(fmt) == _dumps(ma._openai_strict_response_format())


def test_gemini_schema_with_twelve_candidates_carries_the_same_choice() -> None:
    case = SCHEMAS["complaint_fridge_12_candidates"]
    schema = ma.gemini_response_schema_for(COMPLAINT)
    assert _dumps(schema) == _dumps(case["gemini"])
    menu = schema["properties"]["menus"]["items"]
    assert next(iter(menu["properties"])) == FIELD
    assert menu["properties"][FIELD] == {
        "description": dc.CATALOG_TITLE_DESCRIPTION,
        "enum": [*COMPLAINT, SENTINEL],
        "type": "STRING",
    }
    assert menu["required"] == [FIELD, "title", "summary"]
    dumped = _dumps(schema)
    for banned in ("$ref", "$defs", "additionalProperties", "anyOf", '"title": "'):
        assert banned not in dumped, banned
    # Phase 257: 메뉴 하나의 칸 순서(`propertyOrdering`)를 적는다 — 고르는 칸이 맨 앞, 나머지는
    # 고정 형식의 순서 그대로. 요청별 형식의 메뉴에만 있다(고정 형식·다른 객체에는 없다).
    static = to_gemini_schema(MenuRecommendationAgentOutput)
    static_menu = static["properties"]["menus"]["items"]
    assert menu[ma.GEMINI_PROPERTY_ORDERING] == [FIELD, *static_menu["properties"]]
    assert menu[ma.GEMINI_PROPERTY_ORDERING] == list(menu["properties"])
    assert dumped.count("propertyOrdering") == 1
    assert "propertyOrdering" not in _dumps(static)
    assert "propertyOrdering" not in _dumps(ma.gemini_response_schema_for([]))
    assert "propertyOrdering" not in _dumps(ma.openai_response_format_for(COMPLAINT))
    del menu[ma.GEMINI_PROPERTY_ORDERING]
    del menu["properties"][FIELD]
    menu["required"].remove(FIELD)
    assert schema == static
    three = SCHEMAS["three_candidates"]
    assert ma.openai_response_format_for(three["titles"]) == three["openai"]
    assert ma.gemini_response_schema_for(three["titles"]) == three["gemini"]


def _completion(payload: dict[str, Any] | str) -> dict[str, Any]:
    content = payload if isinstance(payload, str) else _dumps(payload)
    return {
        "id": "chatcmpl-1",
        "object": "chat.completion",
        "created": 1,
        "model": "gpt-test",
        "choices": [
            {
                "index": 0,
                "finish_reason": "stop",
                "message": {"role": "assistant", "content": content},
            }
        ],
        "usage": {"prompt_tokens": 50, "completion_tokens": 7, "total_tokens": 57},
    }


def _mock_openai(
    monkeypatch: pytest.MonkeyPatch, answers: list[dict[str, Any] | str]
) -> list[dict[str, Any]]:
    """실제 langchain-openai 가 보내는 HTTP 요청을 잡는다(요청 본문 목록을 돌려준다)."""
    import langchain_openai

    bodies: list[dict[str, Any]] = []

    def handler(request: httpx.Request) -> httpx.Response:
        bodies.append(json.loads(request.content))
        answer = answers[min(len(bodies) - 1, len(answers) - 1)]
        return httpx.Response(200, json=_completion(answer))

    real = langchain_openai.ChatOpenAI

    def build(**kwargs: Any) -> Any:
        return real(http_client=httpx.Client(transport=httpx.MockTransport(handler)), **kwargs)

    monkeypatch.setattr(langchain_openai, "ChatOpenAI", build)
    monkeypatch.setattr(settings, "openai_api_key", "sk-test-dummy")
    return bodies


def test_openai_request_carries_the_per_request_format_verbatim(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    """실제 langchain-openai 를 거쳐도 요청 본문의 `response_format` 은 우리가 만든 그대로다.
    사용량 콜백(`on_message`)도 전과 같이 돈다."""
    answer = {
        "fallback_notice": None,
        "menus": [{"catalog_title": COMPLAINT[1], "title": "지어낸 이름", "summary": "요약"}],
    }
    bodies = _mock_openai(monkeypatch, [answer])
    seen: list[Any] = []
    out = ma._invoke_structured_model(
        "gpt-test", "시스템", "사용자", on_message=seen.append, catalog_titles=COMPLAINT
    )
    assert len(bodies) == 1
    assert _dumps(bodies[0]["response_format"]) == _dumps(
        SCHEMAS["complaint_fridge_12_candidates"]["openai"]
    )
    assert [m["role"] for m in bodies[0]["messages"]] == ["system", "user"]
    assert isinstance(out, MenuRecommendationAgentOutput)
    assert out.menus[0].catalog_title == COMPLAINT[1]
    assert out.menus[0].title == "지어낸 이름"  # 제목 반영은 검증 단계가 한다
    assert len(seen) == 1 and seen[0].usage_metadata["total_tokens"] == 57
    # 후보가 없으면 전과 같은 길(고정 형식)
    out = ma._invoke_structured_model("gpt-test", "시스템", "사용자", on_message=seen.append)
    assert _dumps(bodies[1]["response_format"]) == _dumps(ma._openai_strict_response_format())
    assert out.menus[0].title == "지어낸 이름" and len(seen) == 2


def test_invalid_answer_to_the_per_request_format_goes_to_repair(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    answers: list[dict[str, Any] | str] = [
        "메뉴를 만들 수 없습니다",
        '{"menus": [{"title": ""}]}',
        "",
    ]
    _mock_openai(monkeypatch, answers)
    for bad in answers:
        seen: list[Any] = []
        with pytest.raises(ma.StructuredOutputError) as caught:
            ma._invoke_structured_model(
                "gpt-test", "s", "u", on_message=seen.append, catalog_titles=COMPLAINT
            )
        assert caught.value.raw_text == bad
        assert len(seen) == 1  # 검증에 실패해도 사용량은 기록된다


def test_schema_build_failure_falls_back_to_the_fixed_format(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    """고르는 칸은 선택 사항이다: 형식을 만들지 못하면 고정 형식으로 부른다(검증은 같게 본다)."""
    bodies = _mock_openai(monkeypatch, [{"fallback_notice": None, "menus": []}])

    def boom(_titles: Any) -> dict[str, Any]:
        raise RuntimeError("no converter")

    monkeypatch.setattr(ma, "openai_response_format_for", boom)
    out = ma._invoke_structured_model("gpt-test", "s", "u", catalog_titles=COMPLAINT)
    assert out.menus == []
    assert FIELD not in _dumps(bodies[0]["response_format"])


# ---------------------------------------------------------------------------
# B. 모델에게 묻지 않는 칸
# ---------------------------------------------------------------------------


def test_server_owned_fields_are_not_in_the_llm_schemas() -> None:
    removed = CASES["removed_from_llm_schema"]
    assert len(removed["top"]) == 4 and removed["menu"] == ["used_expiring_items"]
    raw = MenuRecommendationAgentOutput.model_json_schema()
    strict = ma._openai_strict_response_format()["json_schema"]["schema"]
    gemini = to_gemini_schema(MenuRecommendationAgentOutput)
    for label, schema in (("pydantic", raw), ("openai", strict), ("gemini", gemini)):
        dumped = _dumps(schema)
        for name in (*removed["top"], *removed["menu"], FIELD):
            assert f'"{name}"' not in dumped, (label, name)
        for name in ("expiring_used_count", "reason_line", "dish_type"):
            assert name not in dumped, (label, name)
        assert list(schema["properties"]) == ["fallback_notice", "menus"], label
        assert schema["description"] == CASES["schema_description"], label
        for word in ("Phase", "verify_and_match", "result_json", "DeepAgents"):
            assert word not in dumped, (label, word)
    assert "\n" not in CASES["schema_description"] and len(CASES["schema_description"]) < 60
    assert strict["required"] == ["fallback_notice", "menus"]
    assert _assert_strict(strict) == 4
    # Phase 263: 가격 칸은 어느 형식에도 없다(모델에게 묻지 않는다)
    for gone in ("nearby_mart_options", "online_shopping_options", "estimated_missing_cost",
                 "PriceOption", "price_krw"):
        for schema in (strict, raw, gemini):
            assert gone not in json.dumps(schema), gone
    # 모델 자체에는 칸이 그대로 있다(값을 받고, 저장하고, Rust 에 보낸다)
    for name in removed["top"]:
        assert name in MenuRecommendationAgentOutput.model_fields
    assert "used_expiring_items" in RecommendedMenu.model_fields


def test_parsing_still_accepts_the_removed_fields_and_never_emits_the_choice() -> None:
    old = {
        "resolved_region": "부산",
        "fridge_only": True,
        "selected_item_ids": [3, 4],
        "selected_item_names": ["두부", "계란"],
        "fallback_notice": None,
        "menus": [
            {
                "catalog_title": " 두부김치 ",
                "title": "두부 김치",
                "summary": "요약",
                "used_expiring_items": ["두부"],
            }
        ],
    }
    parsed = MenuRecommendationAgentOutput.model_validate(old)
    assert parsed.resolved_region == "부산" and parsed.fridge_only is True
    assert parsed.selected_item_ids == [3, 4]
    assert parsed.selected_item_names == ["두부", "계란"]
    assert parsed.menus[0].used_expiring_items == ["두부"]
    assert parsed.menus[0].catalog_title == "두부김치"
    new = MenuRecommendationAgentOutput.model_validate(
        {"fallback_notice": None, "menus": [{"title": "두부김치", "summary": "요약"}]}
    )
    assert new.resolved_region == "대한민국" and new.menus[0].catalog_title is None
    for bad in (7, None, "", "   ", ["a"]):
        menu = RecommendedMenu.model_validate({"title": "a", "summary": "b", "catalog_title": bad})
        assert menu.catalog_title is None
    # 저장·응답·워커→서버 결과에는 `catalog_title` 이 없고, 나머지 칸은 전과 같이 모두 있다
    for dumped in (parsed.model_dump(), parsed.model_dump(mode="json")):
        assert FIELD not in dumped["menus"][0]
        assert set(dumped) == {
            "resolved_region",
            "fridge_only",
            "selected_item_ids",
            "selected_item_names",
            "fallback_notice",
            "menus",
        }
        assert dumped["menus"][0]["used_expiring_items"] == ["두부"]
    assert FIELD not in parsed.model_dump_json()
    # 옛 서버의 API 응답 모델·문서(OpenAPI)에도 실리지 않는다
    response_schema = _dumps(MenuRecommendationResponse.model_json_schema())
    assert FIELD not in response_schema


def _row(item_id: int, name: str, days: int | None) -> dict[str, Any]:
    return {
        "id": item_id,
        "name": name,
        "category": "FRESH",
        "quantity": 1.0,
        "unit": "개",
        "days_until_expiry": days,
        "memo": None,
    }


def _owned(title: str, items: list[tuple[str, int]], **extra: Any) -> RecommendedMenu:
    return RecommendedMenu(
        title=title,
        summary="요약",
        available_ingredients=[
            AvailableIngredient(name=name, matched_item_id=item_id) for name, item_id in items
        ],
        **extra,
    )


def test_fast_path_verification_sets_every_removed_field_from_the_request() -> None:
    inventory = [_row(1, "두부", 1), _row(2, "김치", 20), _row(3, "계란", 9), _row(4, "밥", None)]
    raw = MenuRecommendationAgentOutput(
        resolved_region="모델이 쓴 지역",
        fridge_only=True,
        selected_item_ids=[99, 2],
        selected_item_names=["없는 재료"],
        menus=[
            _owned(
                "두부김치",
                [("두부", 1), ("김치", 2), ("밥", 4), ("두부", 1)],
                used_expiring_items=["김치", "없는 재료"],
            )
        ],
    )
    out = ma.verify_and_match_output(
        raw, inventory, selected_item_ids=[3, 1], verify_youtube=False
    )
    # Phase 261: 지역 칸은 요청 값도 모델 값도 아닌 고정 값
    assert out.resolved_region == "대한민국"
    assert out.fridge_only is False
    assert out.selected_item_ids == [3, 1]
    assert out.selected_item_names == ["계란", "두부"]
    # 임박 재료는 실제로 맞춘 품목(D≤3)으로 다시 계산한다(중복 없이, 기한 없는 품목 제외)
    assert out.menus[0].used_expiring_items == ["두부"]
    blank = MenuRecommendationAgentOutput(menus=[_owned("두부김치", [("두부", 1), ("김치", 2)])])
    again = ma.verify_and_match_output(
        blank, inventory, selected_item_ids=[3, 1], verify_youtube=False
    )
    assert again.resolved_region == "대한민국"
    assert again.menus[0].used_expiring_items == ["두부"]
    # 다시 확인해도 같다
    assert (
        ma.verify_and_match_output(
            out, inventory, selected_item_ids=[3, 1], verify_youtube=False
        )
        == out
    )


# ---------------------------------------------------------------------------
# A. 고른 값을 제목에 반영
# ---------------------------------------------------------------------------


def test_apply_cases_match_the_shared_fixture() -> None:
    cases = CASES["apply"]
    assert len(cases) >= 15
    for c in cases:
        raw = MenuRecommendationAgentOutput.model_validate(
            {"menus": [{"summary": "요약", **m} for m in c["menus"]]}
        )
        # Phase 257: 후보(주재료)로 고른 값이 재료와 맞는지 본다
        out, picked, not_in_list = dc.apply_catalog_choice(raw, c["titles"], c["candidates"])
        assert [m.title for m in out.menus] == c["expected"]["titles"], c["name"]
        assert picked == c["expected"]["picked"], c["name"]
        assert not_in_list == c["expected"]["not_in_list"], c["name"]
        assert all(m.catalog_title is None for m in out.menus), c["name"]
        assert dc.apply_catalog_choice(out, c["titles"], c["candidates"])[0] == out, c["name"]


# ---------------------------------------------------------------------------
# 그래프·워커 끝에서 끝까지
# ---------------------------------------------------------------------------


def _inventory(key: str = "complaint") -> list[dict[str, Any]]:
    rows = [{**r, "quantity": 1.0, "unit": "개", "memo": None} for r in P251["inventories"][key]]
    return mg.sort_by_urgency(rows)


def _ids(names: list[str]) -> list[tuple[str, int]]:
    by_name = {r["name"]: r["id"] for r in _inventory()}
    return [(n, by_name[n]) for n in names]


def _worker_body(inventory: list[dict[str, Any]] | None = None) -> dict[str, Any]:
    keys = ("id", "name", "category", "quantity", "unit", "days_until_expiry", "memo")
    return {
        "inventory": [
            {k: v for k, v in row.items() if k in keys} for row in (inventory or _inventory())
        ],
        "request": {"servings": 2, "fridge_only": False},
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


class _Calls:
    def __init__(self) -> None:
        self.prompts: list[str] = []
        self.titles: list[list[str] | None] = []


def _worker(
    monkeypatch: pytest.MonkeyPatch,
    outputs: list[MenuRecommendationAgentOutput | Exception],
    *,
    tier: str = mg.TIER_LITE,
    inventory: list[dict[str, Any]] | None = None,
) -> tuple[dict[str, Any], _Calls]:
    """워커 HTTP 요청 한 번. `_invoke_structured_model` 만 대역이다(받은 후보 제목을 적는다)."""
    monkeypatch.setattr(settings, "app_env", "local")
    monkeypatch.setattr(settings, "py_ai_worker_token", TOKEN)
    monkeypatch.setattr(settings, "openai_api_key", "sk-test-dummy")
    monkeypatch.setattr(settings, "gemini_api_key", "")
    calls = _Calls()

    def fake(
        model_name: str, system: str, user: str, *, on_message: Any = None, **kwargs: Any
    ) -> MenuRecommendationAgentOutput:
        calls.prompts.append(user)
        calls.titles.append(kwargs.get("catalog_titles"))
        if on_message is not None:
            on_message(
                AIMessage(
                    content="{}",
                    usage_metadata={"input_tokens": 9, "output_tokens": 1, "total_tokens": 10},
                )
            )
        out = outputs[min(len(calls.prompts) - 1, len(outputs) - 1)]
        if isinstance(out, Exception):
            raise out
        return out

    monkeypatch.setattr(ma, "_invoke_structured_model", fake)
    monkeypatch.setattr(
        mg,
        "decide_route",
        lambda *_a, **_k: mg.Route(tier, "테스트 고정", allowed=(tier,)),
    )
    with TestClient(create_app()) as client:
        res = client.post(WORKER_PATH, json=_worker_body(inventory), headers={TOKEN_HEADER: TOKEN})
    assert res.status_code == 200, res.text
    return res.json(), calls


def _listed(prompt: str) -> list[str]:
    line = next(
        ln
        for ln in prompt.split("\n")
        if ln.startswith((dc.CANDIDATE_BLOCK_HEAD, dc.CANDIDATE_BLOCK_HEAD_OWNED_ONLY))
    )
    body = line.split("): ", 1)[1]
    # Phase 267: 조각은 `제목[20분](주재료 | 부재료: …)` — 제목은 `[` 앞이다
    return [part.split("[")[0] for part in body.split("), ")]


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


def test_worker_invented_title_with_a_valid_choice_becomes_the_candidate(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    output = MenuRecommendationAgentOutput(
        resolved_region="모델이 쓴 지역",
        menus=[
            _owned(
                "돼지고기 두부 대파 스튜",
                _ids(["돼지고기", "김치"]),
                catalog_title="돼지고기김치찌개",
            ),
            _owned("두부 김치 볶음 한 접시", _ids(["두부", "김치"]), catalog_title="두부김치"),
        ],
    )
    data, calls = _worker(monkeypatch, [output])
    assert len(calls.prompts) == 1
    listed = _listed(calls.prompts[0])
    assert len(listed) >= dc.CATALOG_CHOICE_MIN
    # 응답 형식에 넣는 후보 = 프롬프트에 보인 후보(순서 그대로, 최대 12개) — 모두 목록의 제목이다
    assert calls.titles == [listed]
    assert len(listed) <= mg.DISH_CANDIDATE_LIMIT
    assert all(dc.in_catalog_or_none(t) is not None for t in listed)
    # Phase 267: 조건이 없고 후보가 4개 이상이라 `후보에 없음` 이야기가 없는 규칙 줄·응답 형식이다
    assert calls.prompts[0].split("\n").count(dc.CATALOG_CHOICE_PROMPT_RULE_STRICT) == 1
    assert dc.CATALOG_CHOICE_PROMPT_RULE not in calls.prompts[0]
    assert dc.titles_strict(calls.titles[0])
    # 결과: 지어낸 제목은 없고 후보 이름이다. 워커→서버 결과에 그 칸은 없다
    titles = sorted(m["title"] for m in data["output"]["menus"])
    assert titles == ["돼지고기김치찌개", "두부김치"]
    assert FIELD not in _dumps(data["output"])
    # Phase 261: 워커 요청이 지역을 실어 와도(예전 API 서버) 결과의 지역 칸은 고정 값
    assert data["output"]["resolved_region"] == "대한민국"
    assert "서울 마포구" not in "".join(calls.prompts) and "기준 지역" not in "".join(calls.prompts)
    assert data["trace"]["catalog"]["picked"] == 2
    assert data["trace"]["catalog"]["not_in_list"] == 0
    assert data["trace"]["catalog"]["in_catalog"] == 2
    _assert_counts_only(data["trace"])


def test_worker_sentinel_with_invented_titles_keeps_the_existing_fallback(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    invented = MenuRecommendationAgentOutput(
        menus=[
            RecommendedMenu(
                title=title,
                summary="요약",
                catalog_title=SENTINEL,
                available_ingredients=[AvailableIngredient(name=n) for n in names],
            )
            for title, names in (
                ("샤인머스켓 미나리 오리엔탈 무침", ["샤인머스켓", "미나리"]),
                (
                    "샤인머스켓 베이컨대파 크림치즈 김말이",
                    ["샤인머스켓", "베이컨", "대파", "크림치즈", "김"],
                ),
            )
        ]
    )
    data, calls = _worker(monkeypatch, [invented])
    # 전과 같이: 걸러지고, 한 번 다시 만들고, 그래도 없으면 실제 요리 목록으로 대신 채운다
    assert len(calls.prompts) == 2
    assert calls.titles[0] and calls.titles[0] == calls.titles[1]
    assert "실제 요리 이름이 아닌 메뉴 2개를 뺐어요." in calls.prompts[1]
    # Phase 267: 후보 점수 변경으로 대신 채우는 요리가 달라졌다
    # 보완: 통고기(`돼지고기`)로는 동그랑땡을 권하지 않는다
    assert sorted(m["title"] for m in data["output"]["menus"]) == ["돼지고기김치찌개", "제육볶음"]
    assert data["notices"] == [mg.CATALOG_FALLBACK_NOTICE]
    assert data["trace"]["fallback"]["catalog_fallback"] is True
    assert data["trace"]["catalog"]["picked"] == 0
    assert data["trace"]["catalog"]["not_in_list"] == 4  # 두 차례 × 2
    assert FIELD not in _dumps(data["output"])
    _assert_counts_only(data["trace"])


def test_worker_choice_whose_ingredients_do_not_fit_keeps_the_model_title(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    # Phase 257: 재료는 다른 요리인데 칸만 후보로 고른 메뉴에는 후보 제목을 붙이지 않는다
    output = MenuRecommendationAgentOutput(
        menus=[
            _owned("미나리 두부 부침", _ids(["미나리", "두부"]), catalog_title="돼지고기김치찌개"),
            _owned("지어낸 이름", _ids(["두부", "김치"]), catalog_title="두부김치"),
        ]
    )
    data, _calls = _worker(monkeypatch, [output])
    titles = [m["title"] for m in data["output"]["menus"]]
    assert "돼지고기김치찌개" not in titles and "두부김치" in titles
    assert data["trace"]["catalog"]["picked"] == 1
    assert data["trace"]["catalog"]["not_in_list"] == 1


def test_worker_unknown_missing_and_duplicate_choices(monkeypatch: pytest.MonkeyPatch) -> None:
    output = MenuRecommendationAgentOutput(
        menus=[
            _owned("첫 번째", _ids(["돼지고기", "김치"]), catalog_title="돼지고기김치찌개"),
            # Phase 257: 같은 후보를 또 고른 메뉴 — 제목이 그 후보와 겹치면 뺀다
            _owned(
                "김치찌개", _ids(["돼지고기", "김치", "두부"]), catalog_title="돼지고기김치찌개"
            ),
            _owned("두부김치", _ids(["두부", "김치"]), catalog_title="세상에 없는 요리"),
            _owned("순두부찌개", _ids(["순두부"])),
        ]
    )
    data, _calls = _worker(monkeypatch, [output])
    menus = data["output"]["menus"]
    titles = sorted(m["title"] for m in menus)
    assert titles == ["돼지고기김치찌개", "두부김치", "순두부찌개"]
    kimchi = next(m for m in menus if m["title"] == "돼지고기김치찌개")
    assert len(kimchi["available_ingredients"]) == 2  # 처음 것이 남는다
    assert data["trace"]["catalog"]["picked"] == 1
    assert data["trace"]["catalog"]["not_in_list"] == 2


def test_worker_with_fewer_than_three_candidates_is_unchanged(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    # 그대로 먹는 재료뿐인 냉장고: 후보가 없다 → 형식도 프롬프트도 전과 같고, 그 칸을 보내도
    # 쓰지 않는다
    inventory = [_row(1, "샤인머스켓", 0), _row(2, "오렌지주스", 5)]
    output = MenuRecommendationAgentOutput(
        menus=[_owned("과일 화채", [("샤인머스켓", 1)], catalog_title="돼지고기김치찌개")]
    )
    data, calls = _worker(monkeypatch, [output], inventory=inventory)
    assert calls.titles and all(t is None for t in calls.titles)
    assert all(FIELD not in p for p in calls.prompts)
    assert all(m["title"] != "돼지고기김치찌개" for m in data["output"]["menus"])
    assert FIELD not in _dumps(data["output"])
    assert "picked" not in data["trace"]["catalog"]
    assert "not_in_list" not in data["trace"]["catalog"]


class _Supervisor:
    def __init__(self, output: MenuRecommendationAgentOutput) -> None:
        self.output = output
        self.prompts: list[str] = []

    def invoke(self, payload: dict[str, Any], config: Any = None) -> dict[str, Any]:
        self.prompts.append(payload["messages"][0]["content"])
        return {"structured_response": self.output}


def test_deep_tier_keeps_the_fixed_format_and_ignores_the_field() -> None:
    """deep 등급(총괄 에이전트)은 응답 형식이 고정이다: 규칙 줄도 없고, 모델이 그 칸을 보내도 쓰지
    않는다(형식으로 묶지 않은 값은 믿지 않는다)."""
    output = MenuRecommendationAgentOutput(
        menus=[
            _owned("돼지고기 김치찌개", _ids(["돼지고기", "김치"]), catalog_title="두부김치"),
            _owned("두부김치", _ids(["두부", "김치"])),
        ]
    )
    sup = _Supervisor(output)
    final = graph_from_supervisor(sup, verify_youtube=False).invoke(
        {
            "inventory": _inventory(),
            "request_context": {"servings": 2, "fridge_only": False, "prioritize_expiring": True},
            "resolved_region": "서울",
            "preferred_marts": "",
            "recent_menus": [],
            "recently_cooked": [],
            "avoid_ingredients": [],
            "notices": [],
            "route": None,
            "agent_output": None,
        }
    )
    assert len(_listed(sup.prompts[0])) >= dc.CATALOG_CHOICE_MIN
    assert FIELD not in sup.prompts[0]
    out: MenuRecommendationAgentOutput = final["agent_output"]
    assert sorted(m.title for m in out.menus) == ["돼지고기김치찌개", "두부김치"]
    assert all(m.catalog_title is None for m in out.menus)
    assert out.resolved_region == "대한민국"  # Phase 261: 고정 값
    assert "picked" not in final["trace"]["catalog"]
    # 총괄 에이전트의 응답 형식은 고정 모델 그대로다
    assert FIELD not in _dumps(MenuRecommendationAgentOutput.model_json_schema())


def _ctx() -> AiUsageContext:
    return AiUsageContext(store=MemoryUsageStore(), strict=True)


def test_gemini_bucket_gets_the_same_per_request_schema(monkeypatch: pytest.MonkeyPatch) -> None:
    seen: list[dict[str, Any]] = []
    answer = {
        "fallback_notice": None,
        "menus": [
            {
                "catalog_title": COMPLAINT[0],
                "title": "지어낸 이름",
                "summary": "요약",
                "available_ingredients": [{"name": "돼지고기 앞다리살"}],
            }
        ],
    }

    def generate(self: Any, prompt: str, **kwargs: Any) -> GeminiResult:
        seen.append(kwargs)
        return GeminiResult(text=_dumps(answer), model_name="gemini-test")

    monkeypatch.setattr(ma.GeminiClient, "generate", generate)
    out, model = ma._call_bucket(
        _ctx(), BUCKET_GEMINI_FREE, ma.TASK_SYNTHESIS, "s", "u", catalog_titles=COMPLAINT
    )
    assert model == "gemini-test"
    assert _dumps(seen[0]["response_schema"]) == _dumps(
        SCHEMAS["complaint_fridge_12_candidates"]["gemini"]
    )
    assert out.menus[0].catalog_title == COMPLAINT[0]
    candidates = FAST["audit_normal_research"]["candidates"]
    applied, picked, not_in_list = dc.apply_catalog_choice(out, COMPLAINT, candidates)
    assert applied.menus[0].title == COMPLAINT[0] and (picked, not_in_list) == (1, 0)
    # 후보(주재료)를 주지 않으면 재료가 맞는지 알 수 없다 → 모델의 제목 그대로
    applied, picked, not_in_list = dc.apply_catalog_choice(out, COMPLAINT)
    assert applied.menus[0].title == "지어낸 이름" and (picked, not_in_list) == (0, 1)
    # 후보가 없으면 고정 형식
    ma._call_bucket(_ctx(), BUCKET_GEMINI_FREE, ma.TASK_SYNTHESIS, "s", "u")
    assert seen[1]["response_schema"] == to_gemini_schema(MenuRecommendationAgentOutput)


def test_repair_call_uses_the_same_per_request_schema(monkeypatch: pytest.MonkeyPatch) -> None:
    calls: list[tuple[str, Any]] = []
    good = MenuRecommendationAgentOutput(
        menus=[_owned("지어낸 이름", [], catalog_title=COMPLAINT[0])]
    )

    def fake(
        model_name: str, system: str, user: str, *, on_message: Any = None, **kwargs: Any
    ) -> MenuRecommendationAgentOutput:
        calls.append((user, kwargs.get("catalog_titles")))
        if len(calls) == 1:
            raise ma.StructuredOutputError("bad", '{"menus": 1}')
        return good

    monkeypatch.setattr(ma, "_invoke_structured_model", fake)
    monkeypatch.setattr(ma, "_openai_model_chain", lambda _b: [("openai_bulk", "gpt-test")])
    ctx = _ctx()
    monkeypatch.setattr(ctx, "route", lambda _role: ["openai_bulk"])
    monkeypatch.setattr(ctx, "reserve", lambda bucket: object())
    monkeypatch.setattr(ctx, "release", lambda _r: None)
    out, _model = ma._synthesize_on_bucket(
        ctx, "openai_bulk", "s", "u", lambda: None, catalog_titles=COMPLAINT
    )
    assert out == good
    assert len(calls) == 2
    assert calls[1][0].startswith("다음 출력은 지정된 JSON 스키마")
    assert calls[0][1] == calls[1][1] == COMPLAINT


def test_stub_mode_still_works_without_the_field(monkeypatch: pytest.MonkeyPatch) -> None:
    from app.schemas.menu_recommendation import MenuRecommendationRequest

    inventory = _inventory()
    raw = ma._generate_stub_output(
        inventory=inventory,
        request=MenuRecommendationRequest(),
    )
    out = ma.verify_and_match_output(raw, inventory, verify_youtube=False)
    assert out.menus and out.resolved_region == "대한민국"
    assert all(m.catalog_title is None for m in out.menus)
    assert FIELD not in out.model_dump_json()
