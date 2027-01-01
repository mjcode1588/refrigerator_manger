"""Phase 250: 실제 요리 목록(`dish_catalog.json`)에서 고르기 (워커 LangGraph 노드).

- 새 노드 `candidate_dishes`: 목록에서 냉장고 재료로 만들 수 있는 요리를 LLM 없이 고른다.
- 생성 프롬프트: 후보가 있으면 후보 구역(Phase 256: 재고 뒤) + 후보에서 고르라는 할 일 문장·규칙,
  없으면 후보 없는 규칙.
- `policy_filter`: 목록의 요리는 재료 나열 제목 검사를 받지 않는다(목록 밖이라고 빼지는 않는다).
- `rerank`: 고른 재료 수·임박 재료 점수가 같으면 목록의 요리를 앞에 둔다. 실행 요약
  `catalog`(수치만).

표는 `server/tests/fixtures/phase250_cases.json` 하나를 Rust 테스트
(`server/tests/phase250_dish_catalog.rs`)와 같이 읽는다. 한쪽만 고치면 그쪽 테스트가 깨진다.
"""

from __future__ import annotations

import json
from collections import Counter
from pathlib import Path
from typing import Any

from app.schemas.menu_recommendation import (
    AvailableIngredient,
    MenuRecommendationAgentOutput,
    MenuRecommendationRequest,
    RecommendedMenu,
)
from app.services import dish_catalog as dc
from app.services import ingredient_match as im
from app.services import menu_agent
from app.services import menu_graph as mg
from tests.graph_helpers import graph_from_supervisor

_SERVER = Path(__file__).resolve().parents[3] / "server"
_FIXTURES = _SERVER / "tests" / "fixtures"
CASES: dict[str, Any] = json.loads((_FIXTURES / "phase250_cases.json").read_text(encoding="utf-8"))


def _inventory(key: str) -> list[dict[str, Any]]:
    """공유 표의 냉장고(긴급도순 — Rust 는 `sort_by_urgency` 로 같은 순서를 만든다)."""
    rows = [{**r, "quantity": 1.0, "unit": "개", "memo": None} for r in CASES["inventories"][key]]
    return mg.sort_by_urgency(rows)


def _run_case(case: dict[str, Any]) -> list[dict[str, Any]]:
    o = case["options"]
    return mg.dish_candidates(
        _inventory(case["inventory"]),
        selected_ids=o["selected_ids"],
        fridge_only=o["fridge_only"],
        max_cook_minutes=o["max_cook_minutes"],
        avoid=o["avoid"],
        recent=o["recent"],
        cooked=o["cooked"],
        disliked=o["disliked"],
        prioritize_expiring=o["prioritize_expiring"],
    )


def _case(name: str) -> dict[str, Any]:
    return next(c for c in CASES["candidate_cases"] if c["name"] == name)


def _titles(candidates: list[dict[str, Any]]) -> list[str]:
    return [c["title"] for c in candidates]


def _named(title: str, names: list[str]) -> RecommendedMenu:
    return RecommendedMenu(
        title=title,
        summary="요약",
        available_ingredients=[AvailableIngredient(name=n) for n in names],
    )


def _owned(title: str, owned: list[tuple[str, int]]) -> RecommendedMenu:
    return RecommendedMenu(
        title=title,
        summary="요약",
        available_ingredients=[AvailableIngredient(name=n, matched_item_id=i) for n, i in owned],
    )


# ---------------------------------------------------------------------------
# 목록 검사
# ---------------------------------------------------------------------------


def test_dish_catalog_files_are_identical() -> None:
    rust = (_SERVER / "src" / "ai" / "dish_catalog.json").read_bytes()
    assert dc.CATALOG_PATH.read_bytes() == rust


def test_catalog_entries_are_well_formed() -> None:
    cat = dc.catalog()
    # Phase 267: 요리 60개를 더했다(상한 400 → 500)
    assert 250 <= len(cat.dishes) <= 500
    r = im.rules()
    types = {t for t, _, _ in r.dish_types} | {r.dish_type_other}
    vocabulary = set(cat.ingredients)
    assert len(vocabulary) == len(cat.ingredients)
    keys: set[str] = set()
    used: set[str] = set()
    for d in cat.dishes:
        assert d.type in types, d.title
        # 종류는 제목을 분류한 값과 같다(최종 메뉴의 dish_type 과 어긋나지 않게)
        assert d.type == im.classify_dish_type(d.title), d.title
        assert 5 <= d.minutes <= 180, d.title
        # Phase 267: 부재료 상한 6 → 7 (된장찌개에 콩나물, 미역국에 들깨가루를 더했다)
        assert 1 <= len(d.main) <= 3 and len(d.optional) <= 7, d.title
        assert d.key == mg.normalize_title(d.title)
        every = [*d.main, *d.optional]
        assert len(set(every)) == len(every), d.title
        assert set(every) <= vocabulary, (d.title, set(every) - vocabulary)
        used.update(every)
        for m in d.main:
            assert im.match_pantry_staple(m) is None, (d.title, m)
        # 제목·다른 이름은 정규화 기준으로 겹치지 않고, 자기 재료로 Phase 249 제목 검사를 통과하며,
        # 목록의 요리로 인식된다
        for name in (d.title, *d.aliases):
            key = mg.normalize_title(name)
            assert key not in keys, name
            keys.add(key)
            assert im.unreal_title_reason(name, every, True) is None, name
            assert dc.in_catalog(name) == d.title, name
    assert len(cat.by_key) == len(keys)
    # 재료 이름: 정규화해도 그대로이고, 자기 자신과 100점으로 맞고, 그대로 먹는 재료가 아니며,
    # 목록 어딘가에서 쓰인다
    for name in cat.ingredients:
        assert im.normalize(name).full == name, name
        assert im.match_score(name, name) == 100, name
        assert not im.is_eat_as_is(name, "FRESH"), name
        assert name in used, name
    for name, alts in cat.alternatives.items():
        assert name in vocabulary, name
        for alt in alts:
            assert im.normalize(alt).full == alt, (name, alt)
            assert not im.is_eat_as_is(alt, "FRESH"), (name, alt)
    assert cat.assumed_staples <= vocabulary
    # 제외 낱말: 목록의 재료에만 붙고, 그 재료 자신(과 다른 이름)을 막지 않는다
    assert len(cat.not_match) >= 10
    for name, words in cat.not_match.items():
        assert name in vocabulary and words, name
        for own in dc.ingredient_names(name):
            assert dc.ingredient_matches(name, own), (name, own)
    # 묶음: 둘 이상의 요리가 같은 이름을 쓴다(혼자면 뜻이 없다)
    families = Counter(d.family for d in cat.dishes if d.family)
    assert families and min(families.values()) >= 2, families
    # 고구마맛탕은 국물이 아니다
    assert next(d for d in cat.dishes if d.title == "고구마맛탕").type == "기타"


def test_ingredient_matches_follow_the_shared_fixture() -> None:
    rows = CASES["ingredient_matches"]
    assert len(rows) >= 100
    for ingredient, name, expected in rows:
        assert dc.ingredient_matches(ingredient, name) is expected, (ingredient, name)
    # 이름이 지목한 쌍: 갈비 제품은 소갈비가 아니고, LA갈비는 소갈비다
    table = {(i, n): e for i, n, e in rows}
    for name in ("떡갈비", "닭갈비", "돼지갈비", "등갈비"):
        assert table[("소갈비", name)] is False
    assert table[("소갈비", "LA갈비")] is True


# ---------------------------------------------------------------------------
# 후보 고르기 (공유 표)
# ---------------------------------------------------------------------------


def test_candidates_match_the_shared_fixture() -> None:
    cases = CASES["candidate_cases"]
    assert len(cases) >= 15
    for case in cases:
        name = case["name"]
        got = _run_case(case)
        assert got == case["expect"], name
        assert dc.candidates_block(got) == case["block"], name
        assert len(got) <= mg.DISH_CANDIDATE_LIMIT
        assert set(case["include"]) <= set(_titles(got)), name
        fridge_only = case["options"]["fridge_only"]
        by_title = {d.title: d for d in dc.catalog().dishes}
        # 거의 같은 요리(묶음)는 하나만 — Phase 267: 묶음마다 `family_max` 개까지(계란 요리 3개)
        families = Counter(
            by_title[c["title"]].family for c in got if by_title[c["title"]].family
        )
        assert all(n <= dc.family_limit(f) for f, n in families.items()), (name, families)
        for cand in got:
            # 사용자가 품목을 골랐으면 그 품목을 쓰는 요리만
            if case["options"]["selected_ids"]:
                assert cand["uses_selected"] > 0, (name, cand["title"])
            # 주재료가 모자라도 그 요리를 정하는 첫 번째 주재료는 냉장고에 있다
            if cand["missing"]:
                assert cand["main"][0] == by_title[cand["title"]].main[0], (name, cand["title"])
            # 그대로 먹는 재료(과일·요거트·주스)는 제목에도 재료에도 나오지 않는다
            for bad in CASES["forbidden_in_titles"]:
                assert bad not in cand["title"], (name, cand["title"])
                if not case["options"]["selected_ids"]:
                    owned = [*cand["owned_main"], *cand["owned_optional"]]
                    assert not any(bad in n for n in owned), (name, cand["title"])
            assert cand["owned_main"], (name, cand["title"])
            assert len(cand["missing"]) <= (0 if fridge_only else 1), (name, cand["title"])
            assert dc.in_catalog(cand["title"]) == cand["title"]


def test_complaint_fridge_gets_real_dishes_only() -> None:
    fridge_only = _run_case(_case("complaint_fridge_only"))
    normal = _run_case(_case("complaint_normal"))
    assert len(fridge_only) == 12 and len(normal) == 12
    # 냉장고 재료 전용: 밥이 냉장고에 없으면 밥 요리는 후보가 아니다. 일반 요청은 있는 것으로 본다.
    assert all(c["type"] != "밥" for c in fridge_only)
    # Phase 267: 고기·생선이 첫 주재료인 요리에 점수를 더해 베이컨볶음밥 대신 계란볶음밥이 남는다
    assert "계란볶음밥" in _titles(normal)
    assert "계란볶음밥" in _titles(_run_case(_case("complaint_fridge_only_with_rice")))
    # 임박한 샤인머스켓(D-0)은 어느 후보의 점수에도 들어가지 않는다(빼도 결과가 같다)
    rows = [r for r in _inventory("complaint") if r["name"] != "샤인머스켓"]
    assert mg.dish_candidates(rows, fridge_only=True) == fridge_only


def test_candidate_rules_hold_on_the_fixture_cases() -> None:
    # 고른 재료를 쓰는 요리만 후보다. 쓰는 요리가 없으면(그대로 먹는 재료) 후보가 없다.
    selected = _run_case(_case("selected_item_first"))
    assert len(selected) >= 2 and all(c["uses_selected"] > 0 for c in selected)
    assert "미나리" in selected[0]["owned_main"]
    for name in ("selected_eat_as_is_item", "family_selected_apple_has_no_candidates"):
        assert _run_case(_case(name)) == [] and dc.candidates_block([]) == ""
    # 조리 시간 조건
    assert all(c["minutes"] <= 15 for c in _run_case(_case("cook_time_limit_15")))
    # 못 먹는 재료: 돼지고기(베이컨·햄 포함)·계란을 쓰는 후보가 없다
    for c in _run_case(_case("excluded_pork_and_egg")):
        owned = [*c["owned_main"], *c["owned_optional"]]
        assert not {"돼지고기", "베이컨", "달걀"} & set(owned), c["title"]
        assert "계란" not in c["title"] and "제육" not in c["title"]
    # 최근 추천·요리·별로예요 메뉴는 12개 안에 들지 못한다(새 메뉴가 충분할 때)
    repeats = _titles(_run_case(_case("recent_cooked_disliked_go_last")))
    assert not {"돼지고기김치찌개", "두부김치", "순두부찌개"} & set(repeats)
    # 종류 다양성: 한 종류가 상한을 넘지 않고, 같은 종류로 시작하지 않는다
    for name in ("type_diversity", "type_diversity_fridge_only", "complaint_normal"):
        got = _run_case(_case(name))
        counts = Counter(c["type"] for c in got)
        assert max(counts.values()) <= mg.DISH_SAME_TYPE_MAX, (name, counts)
        assert len(counts) >= 5, (name, counts)
        assert got[0]["type"] != got[1]["type"], name
    # 주재료 하나가 모자란 요리는 일반 요청에서만, 다 있는 요리 뒤에 나온다
    missing = _run_case(_case("missing_one_main"))
    flags = [bool(c["missing"]) for c in missing]
    assert flags == sorted(flags) and flags[0] is False and flags[-1] is True
    assert _titles(_run_case(_case("missing_one_main_fridge_only"))) == ["알리오올리오"]
    # 주재료가 모자란 요리는 그 요리를 정하는 첫 번째 주재료가 있을 때만: 버터만 있다고
    # 오징어버터구이를, 우유·라면만 있다고 로제떡볶이·라볶이를 권하지 않는다
    assert _run_case(_case("defining_main_butter_only")) == []
    assert not {"로제떡볶이", "라볶이", "크림파스타"} & set(
        _titles(_run_case(_case("defining_main_milk_and_ramen")))
    )
    # 갈비 제품(떡갈비)은 소갈비가 아니다. 등갈비·닭가슴살·건새우는 자기 요리가 나온다.
    # Phase 267: 떡갈비 제품은 익히기만 하면 되는 제품이라 떡갈비 요리 하나만 후보다(갈비 요리는
    # 없다)
    assert _titles(_run_case(_case("galbi_product_is_not_beef_ribs"))) == ["떡갈비"]
    ribs = _titles(_run_case(_case("back_ribs_get_their_own_dishes")))
    assert ribs[:2] == ["등갈비구이", "등갈비찜"] and "제육볶음" not in ribs
    breast = _run_case(_case("chicken_breast_gets_its_own_dishes"))
    # Phase 267: 치킨까스(닭가슴살 + 빵가루)가 목록에 생겼다
    assert breast and all("닭가슴살" in c["title"] or c["title"] == "치킨까스" for c in breast)
    shrimp = _titles(_run_case(_case("dried_shrimp_is_not_shrimp")))
    assert "건새우볶음" in shrimp and "새우볶음밥" not in shrimp
    # 꼭 필요한 가루·마요네즈가 없으면 냉장고 재료 전용 후보가 아니다(일반 요청은 사야 하는
    # 재료로 보여 준다). 가루가 있으면 후보다.
    poor = _titles(_run_case(_case("essential_flour_missing_fridge_only")))
    assert not {"김치전", "파전", "계란샐러드"} & set(poor)
    flour = {c["title"]: c for c in _run_case(_case("essential_flour_missing_normal"))}
    assert flour["파전"]["missing"] == ["부침가루"]
    assert {"김치전", "파전"} <= set(_titles(_run_case(_case("essential_flour_owned_fridge_only"))))
    # 매운 음식을 못 먹으면 `매운` 태그 요리가 없다(못 먹는 재료 목록에서 온 말만 본다)
    spicy = {d.title for d in dc.catalog().dishes if mg.DISH_SPICY_TAG in d.tags}
    assert {"김치찌개", "제육볶음", "떡볶이", "마파두부", "닭볶음탕", "비빔국수"} <= spicy
    assert spicy & set(_titles(_run_case(_case("family_normal"))))
    for name in ("family_avoid_spicy", "family_avoid_spicy_phrase_and_egg"):
        got = _titles(_run_case(_case(name)))
        assert len(got) == 12 and not spicy & set(got), name
    for words in (["매운것"], ["매운 음식"], ["돼지고기", "매운거"], ["맵지 않게"]):
        assert mg.avoids_spicy(words), words
    assert not mg.avoids_spicy([]) and not mg.avoids_spicy(["돼지고기", "계란", "고추"])
    # 고기 냉장고: 불고기·삼겹살구이가 앞쪽(5개 안)에 온다
    for name in ("meat_fridge", "meat_fridge_only"):
        assert {"불고기", "삼겹살구이"} <= set(_titles(_run_case(_case(name)))[:5]), name
    # 돼지고기 + 김치, 30분 이내: 김치찌개가 앞쪽(2개 안)에 온다
    # Phase 267: 첫 주재료가 고기인 요리에 점수를 더해 제육볶음이 맨 앞이고 김치찌개가 그다음이다
    assert "돼지고기김치찌개" in _titles(_run_case(_case("pork_kimchi_within_30_minutes")))[:2]
    # 같은 종류가 연달아 나오지 않는다(다른 종류가 남아 있는 동안)
    for name in ("complaint_normal", "family_normal", "meat_fridge"):
        # Phase 267: 고기 냉장고는 후보가 8개로 줄었다(같은 주재료 상한) — 주재료가 모두 있는
        # 후보(같은 묶음) 안에서 다른 종류가 남아 있는 앞쪽만 본다
        got = _run_case(_case(name))[: 5 if name == "meat_fridge" else 7]
        assert all(a["type"] != b["type"] for a, b in zip(got, got[1:], strict=False)), name
    # 빈 냉장고·그대로 먹는 재료만 있는 냉장고: 후보 없음 → 프롬프트에 아무것도 붙지 않는다
    for name in ("empty_fridge_has_no_candidates", "as_is_only_has_no_candidates"):
        got = _run_case(_case(name))
        assert got == [] and dc.candidates_block(got) == ""


def test_fast_filter_does_not_change_the_result() -> None:
    # 글자 겹침으로 먼저 거르는 단계(워커에만 있다)는 결과를 바꾸지 않는다
    class _Everything(frozenset):  # type: ignore[type-arg]
        def isdisjoint(self, other: Any) -> bool:
            return False

    original = mg._related_chars
    try:
        for case in CASES["candidate_cases"]:
            mg._related_chars = original
            fast = _run_case(case)
            mg._related_chars = lambda _name: _Everything()  # type: ignore[assignment]
            assert _run_case(case) == fast, case["name"]
    finally:
        mg._related_chars = original


# ---------------------------------------------------------------------------
# 목록의 요리인지 · 재료 나열 검사 면제
# ---------------------------------------------------------------------------


def test_in_catalog_matches_the_shared_fixture() -> None:
    rows = CASES["in_catalog"]
    assert len(rows) >= 40
    for title, expected in rows:
        assert dc.in_catalog(title) == expected, title
    assert dc.in_catalog(None) is None


def test_catalog_dishes_are_not_flagged_as_ingredient_lists() -> None:
    rows = CASES["waiver"]
    assert len(rows) >= 12
    waived = 0
    for r in rows:
        title, ings = r["title"], r["ingredients"]
        # Phase 249 의 제목 검사는 그대로다
        assert im.unreal_title_reason(title, ings, True) == r["phase249"], title
        # 메뉴 단계: 목록의 요리는 재료 나열 검사를 받지 않는다. 그대로 먹는 재료는 그대로 건다.
        assert mg.unreal_menu_reason(_named(title, ings), [], []) == r["phase250"], title
        assert (dc.in_catalog(title) is not None) == r["in_catalog"], title
        waived += r["phase249"] == im.UNREAL_INGREDIENT_LIST and r["phase250"] is None
    assert waived >= 4


def test_phase249_fixture_titles_that_are_now_unflagged() -> None:
    # Phase 249 표에서 재료 나열로 걸리던 제목 가운데 목록의 요리라서 이제 걸리지 않는 것은
    # 하나뿐이다. 신고된 제목(complaints)은 하나도 풀리지 않는다.
    old = json.loads((_FIXTURES / "phase249_cases.json").read_text(encoding="utf-8"))
    now_unflagged: list[str] = []
    for key in ("complaints", "unreal_dishes"):
        for c in old[key]:
            if c["expect"] is None:
                continue
            got = mg.unreal_menu_reason(_named(c["title"], c["ingredients"]), [], [])
            if got is None:
                assert key != "complaints", c["title"]
                now_unflagged.append(c["title"])
            else:
                assert got == c["expect"], c["title"]
    # Phase 267: 가운데 낀 낱말 하나를 빼고 보는 단계가 생겨 한 제목이 더 목록의 요리로 풀린다
    # (`콩나물 김치 두부 국` → 김치콩나물국)
    assert now_unflagged == ["베이컨 대파 계란 볶음밥", "콩나물 김치 두부 국"]
    assert all(dc.in_catalog(c["title"]) is None for c in old["complaints"])


def test_policy_filter_keeps_catalog_dishes_and_rejects_invented_off_catalog_ones() -> None:
    # Phase 267: 목록 밖 제목은 더 엄격하게 본다 — 재료 두 개 + 요리 꼴(`미나리 순두부찜`), 목록의
    # 요리 앞에 그 요리에 넣지 않는 재료(`토마토 된장찌개`)는 건다. 재료 하나에 목록에 없는 요리
    # 이름을 붙인 제목(`순두부 들깨탕`)과 이름만 둔 실제 요리(`마라탕`)는 전과 같이 남는다.
    inv = _inventory("complaint")
    cands = [
        {"menu": _named(t, n), "non_fridge": [], "has_fridge_item": True}
        for t, n in [
            ("돼지고기 두부 김치찌개", ["돼지고기", "두부", "김치"]),  # 목록의 요리(면제)
            ("미나리 순두부 달걀찜", ["미나리", "순두부", "달걀"]),  # 재료 나열(걸림)
            ("순두부 들깨탕", ["순두부"]),  # 목록 밖이지만 걸리지 않음 → 남는다
            ("미나리 순두부찜", ["미나리", "순두부"]),  # 재료 두 개 + 요리 낱말
            ("토마토 된장찌개", ["토마토", "된장"]),  # 된장찌개에 넣지 않는 재료
            ("마라탕", ["두부"]),  # 이름만 둔 실제 요리
        ]
    ]
    out = mg.policy_filter(cands, inv, avoid=[], fridge_only=False)
    assert [m.title for m in out["kept_menus"]] == [
        "돼지고기 두부 김치찌개",
        "순두부 들깨탕",
        "마라탕",
    ]
    assert [(r["title"], r["reason"], r["kind"]) for r in out["round_rejections"]] == [
        ("미나리 순두부 달걀찜", mg.REJECT_UNREAL, im.UNREAL_INGREDIENT_LIST),
        ("미나리 순두부찜", mg.REJECT_UNREAL, im.UNREAL_INGREDIENT_PAIR),
        ("토마토 된장찌개", mg.REJECT_UNREAL, im.UNREAL_FOREIGN_PREFIX),
    ]


# ---------------------------------------------------------------------------
# 프롬프트
# ---------------------------------------------------------------------------


def test_prompt_strings_match_the_shared_fixture() -> None:
    p = CASES["prompts"]
    assert dc.CANDIDATE_PROMPT_RULE == p["rule"]
    assert dc.CANDIDATE_BLOCK_HEAD == p["block_head"]
    assert dc.CANDIDATE_BLOCK_MAX_CHARS == p["block_max_chars"]
    assert mg.DISH_CANDIDATE_LIMIT == p["candidate_limit"]
    for case in CASES["candidate_cases"]:
        got = _run_case(case)
        block = dc.candidates_block(got)
        if not got:
            assert block == ""
            continue
        assert len(block) <= dc.CANDIDATE_BLOCK_MAX_CHARS
        # Phase 256: 사야 하는 재료가 있는 후보가 없으면 '+' 설명이 없는 머리말
        head = (
            dc.CANDIDATE_BLOCK_HEAD
            if any(c["missing"] for c in got)
            else dc.CANDIDATE_BLOCK_HEAD_OWNED_ONLY
        )
        assert block.startswith(head)
        # 규칙까지 합쳐도 프롬프트가 1,000자 넘게 늘지 않는다
        # Phase 256: 후보 줄(재고 뒤의 독립 구역)과 규칙은 따로 들어간다 — 글자 수 합만 본다
        # Phase 267: 후보 줄에 조리 시간·가진 부재료를 적어 길어졌다 — 상한(900자)만 본다
        # 냉장고 품목 이름(사용자 글)은 넣지 않는다 — 목록의 재료 이름만
        assert not any(w in block for w in ("500g", "오뚜기", "비비고", "동원", "국거리", "15구"))


def test_candidate_block_drops_trailing_candidates_past_the_size_bound() -> None:
    one = {"title": "가" * 60, "main": ["두부"], "missing": ["김치"]}
    block = dc.candidates_block([one] * 40)
    assert len(block) <= dc.CANDIDATE_BLOCK_MAX_CHARS
    part = f"{one['title']}(두부 +김치)"
    assert 1 <= block.count(part) < 40
    assert block.endswith(part)


def _prompt(key: str, **ctx: Any) -> tuple[str, str]:
    """(후보 없이 만든 프롬프트, `candidate_dishes` 노드를 거친 프롬프트)."""
    request_context = {"prioritize_expiring": True, **ctx}
    state: dict[str, Any] = {
        "request_context": request_context,
        "resolved_region": "서울",
        **mg.prioritize_inventory(_inventory(key), request_context),
    }
    state.update(
        mg.build_context(
            state["inventory"],
            request_context,
            recent_menus=[],
            recently_cooked=[],
            avoid_ingredients=[],
            max_items=0,
        )
    )
    # Phase 256: 규칙은 상태로 만든다(후보가 있으면 규칙 글도 달라진다)
    before = mg.build_generate_prompt(state, web_search=False)  # type: ignore[arg-type]
    state["dish_candidates"] = mg.state_dish_candidates(state)
    after = mg.build_generate_prompt(state, web_search=False)  # type: ignore[arg-type]
    return before, after


def test_generate_prompt_carries_the_candidates_as_their_own_block() -> None:
    # Phase 256: 후보는 규칙 줄 사이가 아니라 재고 뒤·할 일 문장 앞의 독립 구역이다. 할 일 문장과
    # 규칙의 첫 줄이 "후보에서 고른다"이고, 자료 속 지시 금지 문장은 계속 규칙의 마지막 줄이다.
    guard = f"- {menu_agent.DATA_ONLY_GUARD}"
    for fridge_only in (False, True):
        before, after = _prompt("complaint", fridge_only=fridge_only)
        assert dc.CANDIDATE_PROMPT_RULE not in before and "실제 요리 후보" not in before
        assert before.endswith(guard) and after.endswith(guard)
        assert before.count(guard) == after.count(guard) == 1
        # 재고까지는 같은 글이고, 그 바로 뒤(빈 줄 하나)가 후보 구역 → 할 일 문장 → 규칙이다
        head = after[: after.index("실제 요리 후보(")]
        assert head.endswith("}]\n\n") and before.startswith(head)
        block, blank, task, first_rule = after[len(head) :].split("\n")[:4]
        assert block.startswith("실제 요리 후보(") and blank == ""
        # Phase 267: 조건(스타일·못 먹는 재료·조리 시간·고른 재료)이 없고 후보가 4개 이상이면
        # 후보 밖에서 보충한다는 말이 없는 문장·규칙이다
        assert task == menu_agent.CANDIDATE_TASK_SENTENCE_STRICT
        assert first_rule == dc.CANDIDATE_PROMPT_RULE_STRICT
        assert "보충" not in after
        # Phase 267: 후보 줄에 조리 시간과 가진 부재료를 적는다
        assert "순두부찌개[20분](순두부 | 부재료: " in block and "미나리무침[10분](미나리" in block
        assert "샤인머스켓" not in block
        assert ("계란볶음밥" in block) is (not fridge_only)
        assert "<<<" not in after
        # 후보 구역 + 규칙을 넣어도 프롬프트가 1,000자 넘게 늘지 않는다(실제 요리 규칙·긴 할 일
        # 문장이 빠져 오히려 줄어들 수 있다)
        assert len(after) - len(before) <= 1000
        # 후보가 있으면 실제 요리 규칙은 빠진다(시스템 프롬프트의 한 줄로 충분하다)
        assert menu_agent.REAL_DISH_PROMPT_RULE in before
        assert menu_agent.REAL_DISH_PROMPT_RULE not in after
    # 준 규칙 글(옛 호출)이 금지 문장으로 끝나면, 지난 메뉴 규칙(context_rules)은 그 앞에 들어가
    # 금지 문장이 마지막 줄로 남는다(Phase 256: 전에는 금지 문장 뒤에 붙었다)
    rules = f"- 규칙\n{guard}"
    state: dict[str, Any] = {
        "request_context": {},
        "resolved_region": "서울",
        "context_rules": "- 최근 추천한 메뉴(피하기): []",
        "dish_candidates": [{"title": "계란말이", "main": ["계란"], "missing": []}],
    }
    prompt = mg.build_generate_prompt(state, rules_text=rules)  # type: ignore[arg-type]
    block = f"{dc.CANDIDATE_BLOCK_HEAD_OWNED_ONLY}계란말이(계란)"
    assert prompt.endswith(
        f"[]\n\n{block}\n\n{menu_agent.CANDIDATE_TASK_SENTENCE}\n"
        f"- 규칙\n- 최근 추천한 메뉴(피하기): []\n{guard}"
    )
    # 금지 문장으로 끝나지 않는 규칙 글에는 끝에 붙인다
    prompt = mg.build_generate_prompt(state, rules_text="- 규칙")  # type: ignore[arg-type]
    assert prompt.endswith("- 규칙\n- 최근 추천한 메뉴(피하기): []")


def test_generate_prompt_is_unchanged_without_candidates() -> None:
    for key in ("as_is_only", "empty"):
        before, after = _prompt(key)
        assert after == before
    # 사용자가 고른 품목을 쓰는 후보가 없으면(샤인머스켓) 후보 줄도 규칙도 붙지 않는다 —
    # 고른 재료 규칙만 남는다. 쓰는 후보가 있으면(미나리) 그 후보만 실린다.
    before, after = _prompt("complaint", selected_item_ids=[1])
    assert after == before
    before, after = _prompt("complaint", selected_item_ids=[2])
    block = next(line for line in after.split("\n") if line.startswith("실제 요리 후보("))
    assert "미나리무침[10분](미나리" in block and "순두부찌개" not in block
    assert "실제 요리 후보(" not in before


# ---------------------------------------------------------------------------
# rerank · 실행 요약 · stub
# ---------------------------------------------------------------------------


def test_rerank_puts_catalog_dishes_before_off_catalog_ones() -> None:
    inv = _inventory("complaint")
    ids = {r["name"]: r["id"] for r in inv}
    # Phase 267: 목록 밖 요리는 임박 재료를 두 개 써도 목록의 요리 뒤다(Phase 250 은 임박 재료
    # 점수가 같을 때만 목록을 봤다)
    off_list = _owned(
        "미나리 돼지고기 냄비", [("미나리", ids["미나리"]), ("돼지고기", ids["돼지고기"])]
    )
    real = _owned("계란말이", [("달걀", ids["달걀"])])
    # 임박 재료 점수가 같으면(같은 재료) 목록의 요리가 앞이다
    same_off = _owned("미나리 냄비", [("미나리", ids["미나리"])])
    same_real = _owned("미나리무침", [("미나리", ids["미나리"])])
    for history in ({}, {"국물": 3}):
        kw: dict[str, Any] = {
            "selected_ids": [],
            "recent": [],
            "cooked": [],
            "fallback_notice": None,
            "cooked_dish_types": history,
        }
        menus, _ = mg.rerank([off_list, real], inv, prioritize_expiring=True, **kw)
        assert [m.title for m in menus] == ["계란말이", "미나리 돼지고기 냄비"]
        menus, _ = mg.rerank([same_off, same_real], inv, prioritize_expiring=True, **kw)
        assert [m.title for m in menus] == ["미나리무침", "미나리 냄비"]
        # 임박 재료 우선이 꺼져 있으면 목록의 요리가 앞이다
        menus, _ = mg.rerank([off_list, real], inv, prioritize_expiring=False, **kw)
        assert [m.title for m in menus] == ["계란말이", "미나리 돼지고기 냄비"]
    made_up = off_list
    # 고른 재료를 쓴 메뉴는 여전히 맨 앞이다
    picked = made_up.model_copy(update={"used_selected_items": ["미나리"]})
    menus, _ = mg.rerank(
        [real, picked],
        inv,
        selected_ids=[ids["미나리"]],
        prioritize_expiring=False,
        recent=[],
        cooked=[],
        fallback_notice=None,
    )
    assert [m.title for m in menus] == ["미나리 돼지고기 냄비", "계란말이"]


class _Supervisor:
    def __init__(self, output: MenuRecommendationAgentOutput) -> None:
        self.output = output
        self.prompts: list[str] = []

    def invoke(self, payload: dict[str, Any], config: Any = None) -> dict[str, Any]:
        self.prompts.append(payload["messages"][0]["content"])
        return {"structured_response": self.output}


def _graph_input(key: str) -> dict[str, Any]:
    return {
        "inventory": [dict(r) for r in _inventory(key)],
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


def test_graph_runs_the_candidate_node_and_reports_catalog_counts() -> None:
    assert mg.NODE_CANDIDATES == "candidate_dishes" and mg.NODE_CANDIDATES in mg.GRAPH_NODES
    sup = _Supervisor(
        MenuRecommendationAgentOutput(
            menus=[
                _named("순두부 들깨탕", ["순두부"]),
                _named("순두부찌개", ["순두부", "달걀"]),
                _named("돼지고기 두부 김치찌개", ["돼지고기", "두부", "김치"]),
            ]
        )
    )
    compiled = graph_from_supervisor(sup, verify_youtube=False)
    assert mg.NODE_CANDIDATES in set(compiled.get_graph().nodes.keys())
    final = compiled.invoke(_graph_input("complaint"))
    # 후보는 생성 전에 상태에 들어가고, 프롬프트에 실린다
    assert _titles(final["dish_candidates"]) == _titles(_run_case(_case("complaint_normal")))
    assert len(sup.prompts) == 1
    # Phase 256: 후보 구역(재고 뒤) → 할 일 문장 → 규칙("후보에서 고른다"가 첫 줄)
    assert "실제 요리 후보(" in sup.prompts[0]
    # Phase 267: 조건이 없고 후보가 4개 이상이라 보충 이야기가 없는 문장·규칙이다
    assert (
        f"\n\n{menu_agent.CANDIDATE_TASK_SENTENCE_STRICT}\n{dc.CANDIDATE_PROMPT_RULE_STRICT}\n"
        in sup.prompts[0]
    )
    # 목록 밖 요리(재료 하나 + 목록에 없는 요리 이름)는 빠지지 않는다.
    # Phase 267: 순서는 목록의 요리가 먼저다 — 목록 밖 요리는 맨 뒤.
    titles = [m.title for m in final["agent_output"].menus]
    assert titles[-1] == "순두부 들깨탕" and len(titles) == 3
    trace = final["trace"]
    nodes = [n["node"] for n in trace["nodes"]]
    assert nodes[:3] == ["prioritize_inventory", "build_context", "candidate_dishes"]
    assert nodes.index("candidate_dishes") < nodes.index("generate")
    assert trace["catalog"] == {"candidates": 12, "in_catalog": 2, "off_catalog": 1}
    assert trace["rejections"] == {}
    # 수치만 담는다
    dumped = json.dumps(trace, ensure_ascii=False)
    assert not any(w in dumped for w in ("순두부", "김치", "미나리"))


def test_graph_without_candidates_keeps_the_phase249_prompt() -> None:
    sup = _Supervisor(MenuRecommendationAgentOutput(menus=[_named("과일샐러드", ["샤인머스켓"])]))
    final = graph_from_supervisor(sup, verify_youtube=False).invoke(
        _graph_input("as_is_only")
    )
    assert final["dish_candidates"] == []
    assert "실제 요리 후보" not in sup.prompts[0]
    assert final["trace"]["catalog"] == {"candidates": 0, "in_catalog": 0, "off_catalog": 1}


def test_stub_picks_its_menu_from_the_candidates() -> None:
    inv = _inventory("complaint")
    for fridge_only in (False, True):
        request = MenuRecommendationRequest(fridge_only=fridge_only, style_preference="한식")
        out = menu_agent._generate_stub_output(inv, request)
        assert len(out.menus) == 1
        menu = out.menus[0]
        # 첫 후보의 이름 + 스타일 꼬리. 보유 재료는 그 요리에 맞은 냉장고 품목이다.
        # Phase 267: 후보 점수가 바뀌었다. 보완: 통고기(`돼지고기`)로는 동그랑땡을 권하지 않아
        # 첫 후보는 제육볶음이다
        assert menu.title == "제육볶음 (한식)"
        assert dc.in_catalog(menu.title) == "제육볶음"
        names = [a.name for a in menu.available_ingredients]
        assert {"돼지고기", "대파", "양파"} <= set(names)
        assert "샤인머스켓" not in names
        assert mg.unreal_menu_reason(menu, inv, []) is None
    # 후보가 없으면 예전 샘플 제목 그대로
    out = menu_agent._generate_stub_output([], MenuRecommendationRequest())
    assert out.menus[0].title == "냉장고 털이 돼지고기 김치찌개"
    out = menu_agent._generate_stub_output(
        _inventory("as_is_only"), MenuRecommendationRequest(fridge_only=True)
    )
    assert out.menus[0].title == "냉장고 재료 초간단 볶음"


def test_catalog_load_failure_degrades_to_off_catalog(monkeypatch: Any) -> None:
    # 목록을 읽지 못해도(파일 손상 등) 걸러 내기·정렬·실행 요약이 요청을 실패시키지 않는다 —
    # "목록에 없는 요리"로 본다
    def broken(_title: str | None) -> str | None:
        raise ValueError("broken catalog")

    monkeypatch.setattr(dc, "in_catalog", broken)
    assert dc.in_catalog_or_none("김치찌개") is None
    menu = _named("돼지고기 두부 김치찌개", ["돼지고기", "두부", "김치"])
    assert mg.unreal_menu_reason(menu, [], []) == im.UNREAL_INGREDIENT_LIST
    assert mg._off_catalog(_named("김치찌개", ["김치"])) == 1
    inv = _inventory("complaint")
    menus, _ = mg.rerank(
        [_named("김치찌개", ["김치"]), _named("계란말이", ["달걀"])],
        inv,
        selected_ids=[],
        prioritize_expiring=True,
        recent=[],
        cooked=[],
        fallback_notice=None,
    )
    assert len(menus) == 2
    trace = mg.build_trace({"kept_menus": menus})
    assert trace["catalog"]["in_catalog"] == 0 and trace["catalog"]["off_catalog"] == 2
