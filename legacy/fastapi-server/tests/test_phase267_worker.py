"""Phase 267: 실제 요리만 추천하기 (워커).

사용자가 신고한 지어낸 요리 이름이 여전히 새는 자리를 막는다.

- 검증: 실제 요리 목록에 없는 제목은 더 엄격하게 본다 — 재료 두 개 + 요리 꼴(`ingredient_pair`),
  목록의 요리 앞에 그 요리에 넣지 않는 재료(`foreign_prefix`), 그대로 먹는 재료가 든 제목(`as_is`).
  이름만 둔 실제 요리(`known_dishes`: 마라탕·닭한마리)는 걸지 않는다.
- 채우기: 쓸 메뉴가 2개보다 적으면 지어낸 제목을 되살리기 전에 목록의 후보로 모자란 자리를 채운다
  (`partial_fill`). 쓸 메뉴가 하나 있고 채울 수 있으면 다시 만들지 않는다.
- 순서: 목록 밖 요리는 목록의 요리 뒤다.
- 프롬프트: 조건이 없고 후보가 4개 이상이면 후보 밖에서 보충한다는 말을 모두 뺀다. 후보가 보이면
  시스템 프롬프트의 첫 지시가 "후보에서 고른다"이고, 후보 줄에 조리 시간·가진 부재료를 적고, 후보에
  쓰이지 않는 품목은 이름만 적는다.
- 후보: 점수(고기·생선 첫 주재료, 오늘·내일까지인 주재료, 반찬 감점), 같은 점수의 순서, 묶음 상한,
  같은 주재료 상한, 제품·이미 만든 요리, 자르는 말(`cut_not`·`cut_prefer`).
- 보완(병합 전 검토): 시스템 프롬프트의 "후보에 적힌 이름만"은 후보만 고르게 하는 요청일 때만,
  스타일 글에 맞는 후보 점수, 붙여 쓴 제목에서 재료 하나를 빼거나 옮긴 제목(`김치치즈전`·
  `달걀 토마토 볶음`), 실제 이름 239개·지어낸 이름 표, 대표 가정식 점수·40분 이상 감점·고기 부위
  (`cut_need`)·고기·생선 요리 최소 수, 채울 수 없으면 전과 같이 다시 만들기, 임박 품목은 그대로
  싣기, 제품이 아닌 품목·남은 요리, 안내 문구 한 번만, 워커 경로(HTTP) 테스트.

표는 `server/tests/fixtures/phase267_cases.json` 하나를 Rust 테스트
(`server/tests/phase267_real_dishes.rs`)와 같이 읽는다. 값은 워커 구현으로 만들었다.
"""

from __future__ import annotations

import json
from pathlib import Path
from typing import Any

import pytest

from app.schemas.menu_recommendation import (
    AvailableIngredient,
    MenuRecommendationAgentOutput,
    MissingIngredient,
    RecommendedMenu,
)
from app.services import dish_catalog as dc
from app.services import ingredient_match as im
from app.services import menu_agent as ma
from app.services import menu_graph as mg

_SERVER = Path(__file__).resolve().parents[3] / "server"
CASES: dict[str, Any] = json.loads(
    (_SERVER / "tests" / "fixtures" / "phase267_cases.json").read_text(encoding="utf-8")
)
GUARD_LINE = f"- {ma.DATA_ONLY_GUARD}"


def _inventory(key: str) -> list[dict[str, Any]]:
    rows = [{**r, "quantity": 1.0, "unit": "개", "memo": None} for r in CASES["inventories"][key]]
    return mg.sort_by_urgency(rows)


def _candidates(key: str, o: dict[str, Any]) -> list[dict[str, Any]]:
    return mg.dish_candidates(
        _inventory(key),
        selected_ids=o["selected_ids"],
        fridge_only=o["fridge_only"],
        max_cook_minutes=o["max_cook_minutes"],
        avoid=o["avoid"],
        recent=o["recent"],
        cooked=o["cooked"],
        disliked=o["disliked"],
        prioritize_expiring=o["prioritize_expiring"],
        style_preference=o.get("style_preference"),
    )


def _menu(
    title: str,
    owned: list[str],
    missing: list[str],
    minutes: int | None = None,
    inventory: list[dict[str, Any]] | None = None,
) -> RecommendedMenu:
    ids = {r["name"]: r["id"] for r in inventory or []}
    return RecommendedMenu(
        title=title,
        summary="요약",
        cook_minutes=minutes,
        available_ingredients=[
            AvailableIngredient(name=n, matched_item_id=ids.get(n)) for n in owned
        ],
        missing_ingredients=[MissingIngredient(name=n) for n in missing],
    )


def _case(section: str, name: str) -> dict[str, Any]:
    return next(c for c in CASES[section] if c["name"] == name)


# ---------------------------------------------------------------------------
# 문장·상수 (Rust 와 글자 하나까지 같다)
# ---------------------------------------------------------------------------


def test_strings_match_the_shared_fixture() -> None:
    s = CASES["strings"]
    for name in (
        "CANDIDATE_PROMPT_RULE_STRICT",
        "CATALOG_CHOICE_PROMPT_RULE_STRICT",
        "CATALOG_TITLE_DESCRIPTION_STRICT",
        "CANDIDATES_ONLY_MIN",
        "CATALOG_PARTIAL_FILL_NOTICE",
        "CANDIDATE_BLOCK_HEAD",
        "CANDIDATE_BLOCK_HEAD_OWNED_ONLY",
        "CANDIDATE_MINUTES_UNIT",
        "CANDIDATE_OPTIONAL_HEAD",
    ):
        assert getattr(dc, name) == s[name], name
    for name in (
        "CANDIDATE_TASK_SENTENCE_STRICT",
        "CANDIDATE_SYSTEM_LEAD",
        "INVENTORY_OTHER_NAMES_HEAD",
        "INVENTORY_OTHER_NAMES_MORE_HEAD",
        "INVENTORY_OTHER_NAMES_MORE_TAIL",
        "INVENTORY_OTHER_NAMES_MAX",
        "DATA_ONLY_GUARD",
    ):
        assert getattr(ma, name) == s[name], name
    for name in (
        "UNREAL_INGREDIENT_PAIR",
        "UNREAL_FOREIGN_PREFIX",
        "INGREDIENT_PAIR_MIN",
    ):
        assert getattr(im, name) == s[name], name
    assert list(im.UNREAL_KINDS) == s["UNREAL_KINDS"]
    assert list(im.UNREAL_RESTORABLE) == s["UNREAL_RESTORABLE"]
    assert im.UNREAL_AS_IS not in im.UNREAL_RESTORABLE
    for name in (
        "CATALOG_FALLBACK_REASON_PARTIAL_FILL",
        "DISH_SCORE_OPTIONAL_MAX",
        "DISH_SCORE_PROTEIN",
        "DISH_SCORE_URGENT_MAIN",
        "DISH_URGENT_MAIN_DAYS",
        "DISH_SCORE_SIDE_PENALTY",
        "DISH_SIDE_MIN_OTHERS",
        "DISH_SIDE_TAG",
        "DISH_UNCAPPED_MIN",
        "DISH_PROTEIN_CATEGORY",
    ):
        assert getattr(mg, name) == s[name], name
    # 보충 이야기가 없는 문장은 보충 이야기가 있는 문장의 앞부분이다(그 절만 뺐다)
    assert ma.CANDIDATE_TASK_SENTENCE.startswith(ma.CANDIDATE_TASK_SENTENCE_STRICT)
    for text in (
        ma.CANDIDATE_TASK_SENTENCE_STRICT,
        dc.CANDIDATE_PROMPT_RULE_STRICT,
        dc.CATALOG_CHOICE_PROMPT_RULE_STRICT,
        dc.CATALOG_TITLE_DESCRIPTION_STRICT,
        ma.CANDIDATE_SYSTEM_LEAD,
    ):
        assert "보충" not in text and dc.CATALOG_NOT_IN_LIST not in text
    assert mg.catalog_fallback_reason(1, 1, 1) == "partial_fill"
    assert mg.catalog_fallback_reason(0, 1, 1) == "partial_fill"
    assert mg.catalog_fallback_reason(1, 2, 0) == "all_unreal"
    assert mg.catalog_fallback_reason(0, 2) == "no_menu"
    assert mg.catalog_fallback_reason(3, 0, 1) is None
    assert "partial_fill" in mg.CATALOG_FALLBACK_REASONS


def test_system_prompts_match_the_shared_fixture() -> None:
    p = CASES["system_prompts"]
    variants = (
        ("", False, False),
        ("_candidates", True, True),
        ("_candidates_prefer", True, False),
    )
    bases = ("default", "fridge_only")
    assert set(p) == {f"{base}{suffix}" for base in bases for suffix, _, _ in variants}
    for fridge_only in (False, True):
        for suffix, shown, only in variants:
            key = f"{'fridge_only' if fridge_only else 'default'}{suffix}"
            text = ma.fast_system_prompt(fridge_only, shown, only)
            assert text == p[key], key
            assert ma.tier_system_prompt(fridge_only, shown, only) == text
            # 자료 속 지시 금지 문장이 마지막이고, 실제 요리 문장은 그 바로 앞이다
            assert text.endswith(f"\n{ma.REAL_DISH_SYSTEM_RULE}\n{ma.DATA_ONLY_GUARD}"), key
            assert text.count(ma.DATA_ONLY_GUARD) == 1
            # 보완: "후보에 적힌 이름만"은 후보만 고르게 하는 요청일 때만 — 보충을 허용하는 요청은
            # "후보를 먼저, 조건에 맞지 않을 때만 사용자 글의 규칙대로 보충"이다
            assert (ma.CANDIDATE_SYSTEM_LEAD in text) is (shown and only), key
            assert (ma.CANDIDATE_SYSTEM_LEAD_PREFER in text) is (shown and not only), key
            assert ("후보에 적힌 이름만" in text) is (shown and only), key
            assert ("보충" in text) is (shown and not only), key
            # 후보가 보일 때는 자유롭게 지어 추천하라는 첫 문장이 없다
            assert ("한국어 메뉴 2~3개를 추천하세요" in text) is (not shown)
    # 인자 없이 부르면 전과 같은 글이다(후보가 보이지 않으면 `candidates_only` 는 보지 않는다)
    assert ma.fast_system_prompt(False) == p["default"] == ma.TIER_SYSTEM_PROMPT
    assert ma.fast_system_prompt(True) == p["fridge_only"] == ma.tier_system_prompt(True)
    assert ma.fast_system_prompt(False, False, True) == p["default"]
    # 보충을 허용하는 글도 새 요리 이름을 지어내지 말라고 한다
    assert "새 요리 이름을 지어내지 않습니다" in ma.CANDIDATE_SYSTEM_LEAD_PREFER
    # 첫 지시만 다르다: 규칙 줄부터는 같은 글
    for base in ("default", "fridge_only"):
        rules = {p[f"{base}{suffix}"].split("\n규칙:\n", 1)[1] for suffix, _, _ in variants}
        assert len(rules) == 1, base


# ---------------------------------------------------------------------------
# 목록·표 (10·11)
# ---------------------------------------------------------------------------


def test_catalog_additions_match_the_shared_fixture() -> None:
    cat = dc.catalog()
    facts = CASES["catalog"]
    assert len(cat.dishes) == facts["dishes"] >= 440
    assert len(cat.known_dishes) == facts["known_dishes"] >= 100
    assert [[k, v] for k, v in cat.family_max.items()] == facts["family_max"] == [["계란", 3]]
    assert [d.title for d in cat.dishes if mg.DISH_SIDE_TAG in d.tags] == facts["side_dishes"]
    assert {"파무침", "상추겉절이", "무생채", "콩나물무침", "시금치나물", "숙주나물"} <= set(
        facts["side_dishes"]
    )
    assert [[d.title, list(d.cut_not)] for d in cat.dishes if d.cut_not] == facts["cut_not"]
    assert [[d.title, list(d.cut_prefer)] for d in cat.dishes if d.cut_prefer] == (
        facts["cut_prefer"]
    )
    for family, titles in facts["families"].items():
        assert [d.title for d in cat.dishes if d.family == family] == titles, family
    assert set(facts["families"]["계란"]) == {
        "감자계란국",
        "계란국",
        "계란말이",
        "계란밥",
        "계란찜",
        "계란볶음밥",
        "계란후라이",
        "스크램블에그",
        "오믈렛",
    }
    assert set(facts["families"]["제육"]) == {"제육볶음", "제육덮밥", "돼지불고기"}
    assert dc.family_limit("계란") == 3 and dc.family_limit("제육") == 1
    assert dc.family_limit(None) == 1 and dc.family_limit("없는 묶음") == 1
    # 이름만 둔 실제 요리는 목록의 제목·다른 이름과 겹치지 않고, 서로도 겹치지 않는다
    assert len(cat.known_keys) == len(cat.known_dishes)
    assert not cat.known_keys & set(cat.by_key)
    # 제품 표가 가리키는 요리는 모두 목록에 있고, 고기·생선 재료는 목록의 재료다
    assert all(0 <= index < len(cat.dishes) for _, index in cat.prepared)
    assert cat.protein <= set(cat.ingredients)
    # 반찬 태그: 무침·나물과(보완) 곁들이는 볶음·조림·구이·안주 — 끼니가 되는 종류(국물·밥·면)에는
    # 없다
    assert not any(
        d.type in ("국물", "밥", "면") for d in cat.dishes if mg.DISH_SIDE_TAG in d.tags
    )
    assert {"오징어버터구이", "멸치볶음", "콘치즈", "연근조림"} <= set(facts["side_dishes"])
    # 보완: 대표 가정식·고기 부위·더 넣는 재료
    assert [d.title for d in cat.dishes if mg.DISH_POPULAR_TAG in d.tags] == facts["popular"]
    assert {
        "김치찌개", "된장찌개", "제육볶음", "김치볶음밥", "계란말이", "카레라이스", "떡국",
        "잔치국수", "삼겹살구이", "불고기", "미역국", "순두부찌개", "떡볶이", "오므라이스",
        "비빔밥", "닭볶음탕", "부대찌개", "볶음밥",
    } <= set(facts["popular"])  # fmt: skip
    assert [[d.title, list(d.cut_need)] for d in cat.dishes if d.cut_need] == facts["cut_need"]
    assert [t for t, _ in facts["cut_need"]] == ["떡갈비", "함박스테이크", "동그랑땡", "햄버거"]
    assert [[w, sorted(t)] for w, t in cat.variant_addins.items()] == facts["variant_addins"]
    # 더 넣는 재료는 `기타` 종류(토스트·계란말이·떡볶이)에는 걸지 않는다 — 요리의 부재료로 적는다
    assert all("기타" not in types for _, types in facts["variant_addins"])
    assert len(cat.variant_words) == facts["variant_words"]
    assert list(cat.variant_words[:12]) == facts["variant_words_head"]
    lengths = [len(w) for w in cat.variant_words]
    assert lengths == sorted(lengths, reverse=True)
    assert {"무", "김", "굴"} <= set(cat.variant_words) and "묵" not in cat.variant_words
    assert len(cat.style_keywords) == facts["style_keywords"] >= 20


def test_eat_as_is_and_title_checks_match_the_shared_fixture() -> None:
    for name, category, expected in CASES["eat_as_is"]:
        assert im.is_eat_as_is(name, category) is expected, name
    for title, has_token, allowed, known in CASES["title_checks"]:
        assert im.title_has_as_is_token(title) is has_token, title
        assert im.title_allowed(title) is allowed, title
        assert dc.known_dish(title) is known, title
    # `감자칩` 은 `감자`(그대로 먹는 재료가 아님)로 시작하지만 과자다
    assert im.is_eat_as_is("감자칩", "PROCESSED") and not im.is_eat_as_is("감자", "FRESH")
    assert "감자칩" in im.rules().eat_as_is.exact_names


def test_in_catalog_and_matches_follow_the_shared_fixture() -> None:
    for title, base in CASES["in_catalog"]:
        assert dc.in_catalog(title) == base, title
    for ingredient, item, expected in CASES["ingredient_matches"]:
        assert dc.ingredient_matches(ingredient, item) is expected, (ingredient, item)

    def title_of(index: int | None) -> str | None:
        return None if index is None else dc.catalog().dishes[index].title

    for item, prepared, made in CASES["prepared"]:
        assert title_of(dc.prepared_dish_index(item)) == prepared, item
        assert title_of(dc.made_dish_index(item)) == made, item
    for item, expected in CASES["made_prefixed"]:
        assert dc.made_prefixed(item) is expected, item


def test_real_dish_names_pass_and_invented_names_do_not() -> None:
    """보완 2: 검토에서 모은 실제 요리 이름 239개와 지어낸 이름 — 그 재료만 든 냉장고로 본다."""

    sauces = ("고추장", "된장", "마요네즈", "새우젓")

    def reason(case: dict[str, Any]) -> str | None:
        rows = mg.sort_by_urgency(
            [
                {
                    "id": i,
                    "name": n,
                    "category": "SAUCE" if n in sauces else "FRESH",
                    "quantity": 1.0,
                    "unit": "개",
                    "days_until_expiry": 10,
                    "memo": None,
                    "opened": False,
                    "storage_type": "FRIDGE",
                }
                for i, n in enumerate(case["owned"], 1)
            ]
        )
        menu = _menu(case["title"], case["owned"], case["missing"], inventory=rows)
        return mg.unreal_menu_reason(menu, rows, [])

    real = CASES["real_names"]
    assert len(real) == 239
    rejected = []
    for case in real:
        title = case["title"]
        assert dc.in_catalog(title) == case["in_catalog"], title
        assert dc.known_dish(title) is case["known"], title
        got = reason(case)
        assert got == case["reason"], title
        if got is not None:
            rejected.append(title)
    # 걸리는 실제 이름은 5% 이하이고, 표에 적어 둔 것뿐이다
    assert rejected == CASES["real_names_rejected"] == ["바나나우유 프렌치토스트"]
    assert len(rejected) * 20 <= len(real)
    invented = CASES["invented_names"]
    assert len(invented) >= 30
    for case in invented:
        got = reason(case)
        assert got == case["reason"] and got is not None, case["title"]
        assert dc.in_catalog(case["title"]) is None and not dc.known_dish(case["title"])
    # 검토에서 이름을 든 것: 붙여 쓴 제목에서 재료 하나를 뺀다 / 자리를 옮긴다 / 다른 이름
    for title, base in [
        ("김치치즈전", "김치전"), ("고등어무조림", "고등어조림"), ("갈치무조림", "갈치조림"),
        ("묵은지닭볶음탕", "닭볶음탕"), ("참치계란말이", "계란말이"), ("치즈돈까스", "돈까스"),
        ("김치칼국수", "칼국수"), ("김치만두전골", "만두전골"), ("굴순두부찌개", "순두부찌개"),
        ("어묵무국", "어묵탕"), ("콩나물라면", "라면"), ("닭야채죽", "닭죽"),
        ("돈까스김밥", "김밥"), ("돼지고기장조림", "장조림"), ("두유콩국수", "콩국수"),
        ("달걀 토마토 볶음", "토마토달걀볶음"), ("대패삼겹숙주볶음", "삼겹살숙주볶음"),
        ("쭈삼", "쭈꾸미삼겹살"), ("황태콩나물국", "황태콩나물국"), ("감자계란국", "감자계란국"),
        ("소고기숙주볶음", "소고기숙주볶음"), ("소고기가지볶음", "소고기가지볶음"),
        ("오징어콩나물찜", "오징어콩나물찜"), ("크림떡볶이", "크림떡볶이"),
        ("로제떡볶이", "로제떡볶이"), ("애호박새우전", "애호박새우전"),
        ("차돌박이숙주찜", "차돌박이숙주찜"),
    ]:  # fmt: skip
        assert dc.in_catalog(title) == base, title
    for title in (
        "김치치즈전", "참치두부전", "아보카도토스트", "아보카도명란비빔밥", "과일샌드위치",
        "딸기샌드위치", "요거트샐러드", "감자치즈고로케", "치킨퀘사디아", "두유크림파스타",
        "새우계란볶음", "두부계란찜",
    ):  # fmt: skip
        assert dc.known_dish(title) or dc.in_catalog(title), title
    # 과일·요거트가 든 이름은 실제로 있는 요리(`title_allow`)만 통과한다
    assert im.title_allowed("과일샌드위치") and im.title_allowed("요거트샐러드")
    assert not im.title_allowed("샤인머스켓 샐러드")


def test_in_catalog_variant_rules() -> None:
    cat = dc.catalog()
    by_title = {d.title: d for d in cat.dishes}
    # 더 넣는 재료는 요리 종류가 맞을 때만: 치즈 라면(면) ○, 치즈 미역국(국물) ✗, 크림은 면만
    assert dc._addin_ok(by_title["라면"], "치즈") and not dc._addin_ok(by_title["미역국"], "치즈")
    assert dc._addin_ok(by_title["우동"], "크림") and not dc._addin_ok(by_title["김치찌개"], "크림")
    assert not dc._addin_ok(by_title["크림치즈토스트"], "김치")  # `기타` 종류에는 걸지 않는다
    assert not dc._addin_ok(by_title["라면"], "샤인머스켓")
    assert dc.in_catalog("치즈 미역국") is None and dc.in_catalog("크림 김치찌개") is None
    # 재료 하나만 뺀다: 둘을 빼야 목록의 요리가 되는 제목은 아니다
    assert dc.in_catalog("김치 치즈 전") == "김치전"
    assert dc.in_catalog("순두부 김치 그라탕") is None
    assert dc.in_catalog("느타리버섯 당근 양파 볶음") is None
    # 한 글자 재료(무·김·굴)도 그 요리의 재료일 때만 뺀다
    assert dc.in_catalog("고등어무조림") == "고등어조림"
    assert dc.in_catalog("참치 김 김치찌개") is None
    # 자리만 다른 제목
    assert dc.in_catalog("달걀토마토볶음") == dc.in_catalog("계란 토마토 볶음") == "토마토달걀볶음"
    assert dc.in_catalog("볶음 김치") == "김치볶음"
    # 제외 낱말의 `=`: 같은 이름만 건다
    assert not dc.ingredient_matches("중화면", "짜장면")
    assert dc.ingredient_matches("중화면", "짜장면사리")
    assert dc.vetoed("중화면", "냉동 짜장면", im.normalize("냉동 짜장면").full)


def test_style_keywords_match_the_shared_fixture() -> None:
    for text, words in CASES["style_entries"]:
        assert [e.words[0] for e in dc.style_entries(text)] == words, text
    by_title = {d.title: d for d in dc.catalog().dishes}
    for text, title, count in CASES["style_dishes"]:
        assert dc.style_match_count(dc.style_entries(text), by_title[title]) == count, (text, title)
    assert dc.style_entries(None) == () and dc.style_entries("") == () and dc.style_entries(3) == ()
    # 빼 달라는 글은 어느 줄도 켜지 않는다(점수를 더하지 않을 뿐, 글은 모델이 읽는다)
    assert dc.style_entries("매운 거 빼고") == () and dc.style_entries("파스타 말고") == ()
    assert [e.words[0] for e in dc.style_entries("안 매운 거")] == ["안매운"]
    pasta = dc.style_entries("양식 파스타")
    assert dc.style_match_count(pasta, by_title["크림파스타"]) == 2
    assert dc.style_match_count(pasta, by_title["샌드위치"]) == 1
    assert dc.style_match_count(pasta, by_title["김치찌개"]) == 0


def test_style_boost_puts_matching_candidates_first_without_filtering() -> None:
    plain = _candidates("pasta", _case("candidate_cases", "pasta_no_style")["options"])
    styled_case = _case("candidate_cases", "pasta_style_western_pasta")
    styled = _candidates("pasta", styled_case["options"])
    assert styled == styled_case["expect"]
    titles = [c["title"] for c in styled]
    # 스파게티면·토마토소스·베이컨·생크림이 있는 냉장고 + "양식 파스타": 파스타가 앞에 온다
    assert titles[0] == "크림파스타" and "토마토파스타" in titles[:3]
    assert [c["title"] for c in plain][0] != "크림파스타"
    # 거르지 않는다: 파스타가 아닌 후보도 남아 있다
    assert any("파스타" not in t for t in titles) and len(styled) == len(plain)
    score = {c["title"]: c["score"] for c in styled}
    base = {c["title"]: c["score"] for c in plain}
    assert score["크림파스타"] - base["크림파스타"] == 2 * mg.DISH_SCORE_STYLE
    assert score["돼지고기김치찌개"] == base["돼지고기김치찌개"]
    # 빼 달라는 글은 점수를 바꾸지 않는다
    negated = _case("candidate_cases", "pasta_style_negated_is_ignored")
    assert _candidates("pasta", negated["options"]) == plain
    # 그래프 상태의 스타일 글이 후보 점수에 쓰인다
    state = {
        "inventory": _inventory("pasta"),
        "request_context": {"style_preference": "양식 파스타", "prioritize_expiring": True},
    }
    assert mg.state_dish_candidates(state) == styled


def test_candidate_ranking_review_requirements() -> None:
    by_title = {d.title: d for d in dc.catalog().dishes}
    protein = dc.catalog().protein

    def run(name: str) -> list[dict[str, Any]]:
        case = _case("candidate_cases", name)
        return _candidates(case["inventory"], case["options"])

    # 신고가 나온 냉장고: 제육볶음과 돼지고기김치찌개가 앞 여섯 안에 있다
    owner = [c["title"] for c in run("owner")]
    assert {"제육볶음", "돼지고기김치찌개"} <= set(owner[:6])
    # 품목이 많은 냉장고: 고기·생선 요리 3개 이상, 대표 가정식 4개 이상, 앞 다섯에 40분 이상 요리가
    # 없다
    big = run("big40")
    assert sum(1 for c in big if by_title[c["title"]].main[0] in protein) >= mg.DISH_PROTEIN_MIN
    assert sum(1 for c in big if mg.DISH_POPULAR_TAG in by_title[c["title"]].tags) >= 4
    assert all(c["minutes"] < mg.DISH_SLOW_MINUTES for c in big[:5])
    assert not {"동그랑땡", "오징어버터구이"} & {c["title"] for c in big}
    # 대신 만드는 첫 메뉴는 금방 만드는 대표 가정식이다
    for key in ("owner", "big40"):
        case = _case("candidate_cases", key)
        first = mg.catalog_fallback_menus(run(key), _inventory(case["inventory"]), [], 2)[0]
        assert mg.catalog_fallback_staple(first), (key, first.title)
        assert first.cook_minutes is not None and first.cook_minutes <= 30
    # 통고기로는 동그랑땡·떡갈비를 권하지 않고, 다짐육이면 권한다
    whole = {c["title"] for c in run("whole_cuts_are_not_minced")}
    assert {"제육볶음", "삼겹살구이"} <= whole
    assert not {"동그랑땡", "떡갈비", "함박스테이크", "햄버거"} & whole
    minced = {c["title"] for c in run("minced_pork_makes_meatballs")}
    assert "동그랑땡" in minced and not {"제육볶음", "수육", "돈까스"} & minced
    # 남은 요리는 날재료가 아니다: 남은 카레 ✗ 카레라이스, 짜장면 ✗ 짬뽕, 짜장볶음면 → 짜장라면
    left = {c["title"] for c in run("leftover_dishes_are_not_raw_ingredients")}
    assert {"즉석카레덮밥", "짜장라면", "치킨마요덮밥"} <= left
    assert not {"카레라이스", "카레볶음밥", "짬뽕", "불고기", "볶음라면"} & left
    # 조리 시간을 40분 이상으로 직접 주면 40분 이상 요리의 감점(−4)이 없다
    meat = _inventory("meat")
    free = {c["title"]: c["score"] for c in mg.dish_candidates(meat)}
    asked = {c["title"]: c["score"] for c in mg.dish_candidates(meat, max_cook_minutes=60)}
    assert asked["찜닭"] - free["찜닭"] == mg.DISH_SCORE_SLOW_PENALTY
    assert asked["불고기"] == free["불고기"]
    under = {c["title"]: c["score"] for c in mg.dish_candidates(meat, max_cook_minutes=39)}
    assert "찜닭" not in under and under["불고기"] == free["불고기"]


def test_fallback_prefers_a_quick_staple_of_a_new_type() -> None:
    def menu(title: str) -> RecommendedMenu:
        dish = next(d for d in dc.catalog().dishes if d.title == title)
        return RecommendedMenu(title=title, summary="요약", cook_minutes=dish.minutes)

    assert mg.catalog_fallback_staple(menu("김치찌개"))
    assert not mg.catalog_fallback_staple(menu("김밥"))  # 대표지만 40분
    assert not mg.catalog_fallback_staple(menu("돼지고기콩나물찜"))  # 대표가 아니다
    assert not mg.catalog_fallback_staple(RecommendedMenu(title="마라탕", summary="요약"))
    assert mg.CATALOG_FALLBACK_STAPLE_MAX_MINUTES == 30


# ---------------------------------------------------------------------------
# 후보 (8·9·10·11)
# ---------------------------------------------------------------------------


def test_candidates_match_the_shared_fixture() -> None:
    cases = CASES["candidate_cases"]
    assert len(cases) >= 35
    by_title = {d.title: d for d in dc.catalog().dishes}
    for case in cases:
        name = case["name"]
        got = _candidates(case["inventory"], case["options"])
        assert got == case["expect"], name
        assert dc.candidates_block(got) == case["block"], name
        titles = [c["title"] for c in got]
        assert set(case["include"]) <= set(titles), name
        assert not set(case["exclude"]) & set(titles), name
        families: dict[str, int] = {}
        main_rows: dict[str, int] = {}
        for cand in got:
            family = by_title[cand["title"]].family
            if family:
                families[family] = families.get(family, 0) + 1
            main_rows[cand["owned_main"][0]] = main_rows.get(cand["owned_main"][0], 0) + 1
            assert len(cand["optional"]) == len(cand["owned_optional"]), (name, cand["title"])
            assert dc.in_catalog(cand["title"]) == cand["title"]
        assert all(n <= dc.family_limit(f) for f, n in families.items()), (name, families)
        # 같은 주재료 품목으로 시작하는 후보는 2개까지 — 그러면 6개가 안 될 때만 그 수까지 푼다
        if len(got) > mg.DISH_UNCAPPED_MIN:
            assert max(main_rows.values()) <= mg.DISH_SAME_MAIN_MAX, (name, main_rows)


def test_candidate_rules_hold_on_the_fixture_cases() -> None:
    def run(name: str) -> list[dict[str, Any]]:
        case = _case("candidate_cases", name)
        return _candidates(case["inventory"], case["options"])

    by_title = {d.title: d for d in dc.catalog().dishes}
    # 계란·김치뿐인 냉장고: 계란 요리만 열 개가 아니라 6개, 계란 묶음은 3개까지
    tiny = run("egg_kimchi")
    assert len(tiny) == mg.DISH_UNCAPPED_MIN
    assert sum(1 for c in tiny if by_title[c["title"]].family == "계란") <= 3
    assert {"김치볶음밥", "김치찌개"} <= {c["title"] for c in tiny}
    # 자르는 말: 불고기는 불고기용으로(다짐육·국거리가 먼저 있어도), 소고기무국은 국거리로
    beef = {c["title"]: c for c in run("beef_cuts_bulgogi_uses_the_bulgogi_cut")}
    assert beef["불고기"]["owned_main"] == ["한우 불고기용"]
    assert beef["소고기무국"]["owned_main"][0] == "소고기 국거리"
    # 다짐육만 있으면 불고기·스테이크·샤브샤브·육전·규동은 후보가 아니다
    ground = {c["title"] for c in run("ground_beef_is_not_bulgogi")}
    assert not {"불고기", "소고기스테이크", "샤브샤브", "육전", "규동"} & ground
    assert "소고기볶음밥" in ground
    assert "연어구이" not in {c["title"] for c in run("smoked_salmon_is_not_grilled")}
    # 제품: 그 품목 하나가 그 요리의 주재료다
    ready = {c["title"]: c for c in run("ready_made_products")}
    assert ready["불고기"]["owned_main"] == ["양념 불고기"] and not ready["불고기"]["missing"]
    assert ready["떡갈비"]["owned_main"] == ["떡갈비"]
    assert ready["닭갈비"]["owned_main"] == ["닭갈비 밀키트"]
    assert ready["부대찌개"]["owned_main"] == ["부대찌개 밀키트"]
    assert ready["치킨마요덮밥"]["owned_main"][0] == "남은 치킨"
    # 이미 만들어 둔 요리는 같은 요리를 또 권하지 않는다(재료가 있어도)
    made = {c["title"] for c in run("made_dishes_are_not_proposed_again")}
    assert not {"계란말이", "된장찌개", "김치찌개"} & made
    assert made  # 다른 요리는 나온다
    # 반찬은 반찬이 아닌 후보가 5개 이상일 때 6점을 뺀다
    sides = run("side_dishes_lose_points")
    side_titles = {d.title for d in dc.catalog().dishes if mg.DISH_SIDE_TAG in d.tags}
    non_side = [c for c in sides if c["title"] not in side_titles]
    assert len(non_side) >= mg.DISH_SIDE_MIN_OTHERS
    assert [c["title"] not in side_titles for c in sides[:3]] == [True, True, True]
    # 오늘·내일까지인 주재료가 있으면 점수를 더한다(임박 재료 우선을 끄면 더하지 않는다)
    on = {c["title"]: c["score"] for c in run("urgent_main_bonus")}
    off = {c["title"]: c["score"] for c in run("urgent_main_bonus_off")}
    assert on["된장국"] - off["된장국"] >= mg.DISH_SCORE_URGENT_MAIN  # 두부 D-1
    # 부재료(대파 D-1)만 임박한 요리는 임박 점수를 받지 않는다
    assert on["계란국"] == off["계란국"]
    # 55개 냉장고: 고기·생선이 첫 주재료인 후보가 3개 이상
    big = run("big40")
    protein = [
        c["title"]
        for c in big
        if next(m for m in by_title[c["title"]].main if m in c["main"]) in dc.catalog().protein
    ]
    assert len(protein) >= 3, protein
    # 같은 점수면 대표 가정식·짧은 제목이 먼저: 돼지고기김치찌개가 김치전골보다 앞
    # (같은 묶음이라 하나만)
    owner = [c["title"] for c in run("owner")]
    assert "돼지고기김치찌개" in owner and "김치전골" not in owner
    assert len(owner) == mg.DISH_CANDIDATE_LIMIT


# ---------------------------------------------------------------------------
# 목록 밖 제목 (2)
# ---------------------------------------------------------------------------


def test_off_catalog_titles_match_the_shared_fixture() -> None:
    cases = CASES["off_catalog"]
    assert len(cases) >= 55
    owner = _inventory("owner")
    seen: set[str | None] = set()
    for c in cases:
        menu = _menu(c["title"], c["owned"], c["missing"], inventory=owner)
        title = c["title"]
        assert dc.in_catalog(title) == c["in_catalog"], title
        assert dc.known_dish(title) is c["known"], title
        assert mg.unreal_menu_reason(menu, owner, c["selected_ids"]) == c["reason"], title
        seen.add(c["reason"])
        # 목록의 요리는 새 사유에 걸리지 않는다
        if c["in_catalog"] is not None:
            assert c["reason"] in (None, im.UNREAL_AS_IS), title
    assert seen == {None, *im.UNREAL_KINDS}


def test_reported_and_surveyed_titles() -> None:
    owner = _inventory("owner")
    reasons = {
        (c["title"], bool(c["selected_ids"])): c["reason"] for c in CASES["off_catalog"]
    }
    # 사용자가 신고한 6개는 모두 걸린다(Phase 249 에서는 마지막 하나가 통과했다)
    assert [
        reasons[(t, False)]
        for t in (
            "샤인머스켓 미나리 오리엔탈 무침",
            "샤인머스켓 베이컨대파 크림치즈 김말이",
            "사골 토마토 느타리 채소전골",
            "미나리 순두부 달걀찜",
            "느타리버섯 당근 양파 굴소스볶음",
            "순두부 느타리버섯 된장찌개",
        )
    ] == [
        "as_is",
        "as_is",
        "ingredient_list",
        "ingredient_list",
        "ingredient_list",
        "ingredient_pair",
    ]
    # 조사에서 통과하던 두 재료짜리 제목
    assert reasons[("미나리 순두부찜", False)] == im.UNREAL_INGREDIENT_PAIR
    assert reasons[("토마토 된장찌개", False)] == im.UNREAL_FOREIGN_PREFIX
    assert reasons[("크림치즈 김말이", False)] == im.UNREAL_INGREDIENT_PAIR  # 한 글자 `김`
    assert reasons[("샤인머스켓 샐러드", False)] == im.UNREAL_AS_IS  # 요리 낱말 없이도
    assert reasons[("김치 크림치즈 토스트", False)] == im.UNREAL_FOREIGN_PREFIX
    for title in ("미나리 베이컨 볶음", "미나리 페스토 파스타", "순두부 김치 그라탕"):
        assert reasons[(title, False)] == im.UNREAL_INGREDIENT_PAIR, title
    # 실제 요리: 이름만 둔 요리, 새로 넣은 요리, 가운데 낀 낱말
    for title in (
        "마라탕",
        "닭한마리",
        "미나리삼겹살",
        "돼지고기 콩나물찜",
        "참치 김치 두부 찌개",
        "차돌된장찌개",
        "명란파스타",
        "순두부 계란탕",
        "사골 순두부탕",
    ):
        assert reasons[(title, False)] is None, title
    # 사용자가 그대로 먹는 재료를 직접 골랐으면 그 재료 때문에 걸지 않는다
    assert reasons[("샤인머스켓 샐러드", True)] is None
    # (재료를 셋 나열한 제목은 그 재료를 골랐어도 Phase 249 대로 재료 나열로 걸린다)
    assert reasons[("샤인머스켓 미나리 오리엔탈 무침", True)] == im.UNREAL_INGREDIENT_LIST
    # 재료가 아닌 낱말을 앞에 붙인 제목은 걸지 않는다
    assert reasons[("우리집 된장찌개", False)] is None
    assert dc.off_catalog_reason("우리집 된장찌개", [], ["두부"]) is None
    assert dc.off_catalog_reason("", [], []) is None
    # 양념 분류 품목은 세지 않는다
    assert "굴소스" not in mg.unreal_inventory_names(owner)
    assert "미나리" in mg.unreal_inventory_names(owner)


def test_in_catalog_failure_keeps_the_old_check(monkeypatch: pytest.MonkeyPatch) -> None:
    # 목록을 읽지 못하면(파일 손상 등) 목록 밖 검사는 건너뛰고 Phase 249 검사만 한다
    def boom(*_args: Any, **_kwargs: Any) -> str | None:
        raise RuntimeError("catalog unavailable")

    monkeypatch.setattr(dc, "off_catalog_reason", boom)
    owner = _inventory("owner")
    pair = _menu("미나리 순두부찜", ["미나리", "순두부"], [], inventory=owner)
    assert mg.unreal_menu_reason(pair, owner, []) is None
    listed = _menu("미나리 순두부 달걀찜", ["미나리", "순두부", "달걀"], [], inventory=owner)
    assert mg.unreal_menu_reason(listed, owner, []) == im.UNREAL_INGREDIENT_LIST


# ---------------------------------------------------------------------------
# 채우기 (1)
# ---------------------------------------------------------------------------


def test_fill_menus_match_the_shared_fixture() -> None:
    cases = CASES["fill_cases"]
    assert len(cases) >= 12
    cat = dc.catalog()
    for c in cases:
        o = c["options"]
        rows = _inventory(c["inventory"])
        kept = [RecommendedMenu(title=t, summary="요약") for t in c["kept"]]
        menus = mg.catalog_fallback_menus(
            _candidates(c["inventory"], o),
            rows,
            o["selected_ids"],
            c["limit"],
            avoid=o["avoid"],
            recent=o["recent"],
            cooked=o["cooked"],
            disliked=o["disliked"],
            kept=kept,
        )
        name = c["name"]
        assert [m.title for m in menus] == c["titles"], name
        assert [m.dish_type for m in menus] == c["types"], name
        assert len(menus) <= c["limit"]
        for menu in menus:
            dish = cat.dishes[cat.by_key[mg.normalize_title(menu.title)]]
            assert mg.is_catalog_fallback_menu(menu)
            # 남은 메뉴와 제목이 겹치지 않고, 못 먹는 재료·조리 시간·별로예요 조건을 지킨다
            for kept_title in c["kept"]:
                assert not mg.titles_overlap(
                    mg.normalize_title(menu.title), mg.normalize_title(kept_title)
                ), name
            assert not mg.catalog_fallback_avoided(dish, o["avoid"]), name
            if o["max_cook_minutes"] is not None:
                assert dish.minutes <= o["max_cook_minutes"], name
            assert mg.repeat_rank(menu.title, o["recent"], o["cooked"], o["disliked"]) < 3
            if o["selected_ids"]:
                assert menu.used_selected_items, name
    by_name = {c["name"]: c for c in cases}
    # 남은 메뉴와 종류가 다른 후보를 먼저 찾는다
    assert by_name["owner_one_stew_kept"]["types"][0] != "국물"
    # 같은 묶음(김치찌개)·겹치는 제목은 채우지 않는다
    assert not any(
        "김치찌개" in t
        for t in by_name["owner_kimchi_stew_kept_skips_its_family_and_overlaps"]["titles"]
    )
    # 계란 묶음은 3개까지: 하나 남았으면 계란 요리로도 채우고, 셋이 남았으면 계란 요리는
    # 더 넣지 않는다
    assert by_name["egg_kimchi_egg_family_counts_up_to_three"]["titles"] == ["계란찜"]
    assert not any(
        "계란" in t for t in by_name["egg_kimchi_three_egg_dishes_kept"]["titles"]
    )


class _Supervisor:
    def __init__(self, outputs: list[MenuRecommendationAgentOutput | Exception]) -> None:
        self.outputs = outputs
        self.prompts: list[str] = []

    def invoke(self, payload: dict[str, Any], config: Any = None) -> dict[str, Any]:
        self.prompts.append(payload["messages"][0]["content"])
        out = self.outputs[min(len(self.prompts) - 1, len(self.outputs) - 1)]
        if isinstance(out, Exception):
            raise out
        return {"structured_response": out}


def _state(key: str, o: dict[str, Any]) -> dict[str, Any]:
    context: dict[str, Any] = {
        "servings": 2,
        "fridge_only": o["fridge_only"],
        "prioritize_expiring": o["prioritize_expiring"],
        "selected_item_ids": o["selected_ids"],
        "style_preference": o.get("style_preference"),
    }
    if o["max_cook_minutes"] is not None:
        context["max_cook_minutes"] = o["max_cook_minutes"]
    return {
        "inventory": [dict(r) for r in _inventory(key)],
        "request_context": context,
        "recent_menus": o["recent"],
        "recently_cooked": o["cooked"],
        "disliked_menus": o["disliked"],
        "avoid_ingredients": o["avoid"],
        "notices": [],
        "route": None,
        "agent_output": None,
    }


def _model(case: dict[str, Any]) -> MenuRecommendationAgentOutput:
    rows = _inventory(case["inventory"])
    return MenuRecommendationAgentOutput(
        menus=[
            _menu(m["title"], m["owned"], m["missing"], m["cook_minutes"], rows)
            for m in case["model"]
        ]
    )


def _run(
    case: dict[str, Any], outputs: list[Any] | None = None, **build: Any
) -> tuple[dict[str, Any], _Supervisor]:
    sup = _Supervisor(outputs if outputs is not None else [_model(case)])
    final = ma.build_menu_graph(sup, verify_youtube=False, **build).invoke(
        _state(case["inventory"], case["options"])
    )
    return final, sup


@pytest.mark.parametrize(
    "case", CASES["flow_cases"], ids=[c["name"] for c in CASES["flow_cases"]]
)
def test_flow_outcomes_match_the_shared_fixture(case: dict[str, Any]) -> None:
    # 한 번만 생성한다(다시 만들지 않는다) — Rust 빠른 추천과 같은 차례
    final, sup = _run(case, can_regenerate=lambda: False)
    assert len(sup.prompts) == 1
    output: MenuRecommendationAgentOutput = final["agent_output"]
    assert [m.title for m in output.menus] == case["titles"]
    filled = [m.title for m in output.menus if mg.is_catalog_fallback_menu(m)]
    assert filled == case["filled"]
    assert int(final.get("catalog_fallback") or 0) == len(filled)
    assert final.get("catalog_fallback_reason") == case["reason"]
    notices = final["notices"]
    kind = (
        "full"
        if mg.CATALOG_FALLBACK_NOTICE in notices
        else "partial"
        if dc.CATALOG_PARTIAL_FILL_NOTICE in notices
        else None
    )
    assert kind == case["notice"]
    if kind is not None:
        # 안내 문구는 맨 앞에 한 번
        assert notices[0] in (mg.CATALOG_FALLBACK_NOTICE, dc.CATALOG_PARTIAL_FILL_NOTICE)
        assert len(set(notices)) == len(notices)
    trace = final["trace"]
    assert trace["rejections"].get(mg.REJECT_UNREAL, 0) == case["flagged"]
    assert int(final.get("unreal_kept") or 0) == case["restored"]
    assert trace["dropped"].get("unreal_kinds", {}) == case["kinds"]
    fallback = trace["fallback"]
    assert fallback.get("catalog_fallback_reason") == case["reason"]
    assert fallback.get("catalog_fallback_menus", 0) == len(filled)
    # 채운 메뉴가 있으면 되살린 메뉴는 없다(지어낸 제목은 채울 후보가 없을 때만 되살린다)
    assert not (filled and case["restored"])
    # 목록 밖 요리는 목록의 요리 뒤다(고른 재료 수가 같을 때)
    ranks = [
        (-len(m.used_selected_items), 0 if dc.in_catalog(m.title) else 1) for m in output.menus
    ]
    assert ranks == sorted(ranks)
    # 실행 요약에는 이름이 없다
    dumped = json.dumps(trace, ensure_ascii=False)
    assert not any(m.title in dumped for m in output.menus)


def test_should_regenerate_prefers_filling_over_another_llm_call() -> None:
    unreal = {"title": "가", "reason": mg.REJECT_UNREAL, "names": [], "kind": "ingredient_pair"}
    avoid = {"title": "나", "reason": mg.REJECT_AVOID, "names": ["오이"]}
    base: dict[str, Any] = {"generations": 1, "raw_menu_count": 3, "budget_ok": True}

    def regen(kept: int, rejections: list[dict[str, Any]], fill: int, **kw: Any) -> bool:
        return mg.should_regenerate(
            kept_count=kept, round_rejections=rejections, fill_count=fill, **{**base, **kw}
        )

    # 쓸 메뉴가 없으면 전과 같다(다시 만든다) — 채울 수 있어도
    assert regen(0, [unreal], 2) and regen(0, [avoid], 2)
    assert regen(0, [], 0, raw_menu_count=0)
    # 쓸 메뉴가 하나: 채워서 2개가 되면 다시 만들지 않는다(뺀 이유가 무엇이든)
    assert not regen(1, [unreal], 1) and not regen(1, [avoid], 1)
    assert not regen(1, [unreal, avoid], 1)
    assert not regen(1, [], 1, escalatable=True)
    # 채울 수 없으면(후보가 없거나 설정으로 껐으면 fill = 0) Phase 267 전과 같다 — 뺀 이유가
    # 실제로 없는 요리 이름뿐이어도 한 번 다시 만든다
    assert regen(1, [unreal], 0) and regen(1, [unreal, unreal], 0)
    assert regen(1, [avoid], 0) and regen(1, [unreal, avoid], 0)
    assert regen(1, [{"title": "다", "reason": mg.REJECT_COOK_TIME, "names": []}], 0)
    assert regen(1, [{"title": "라", "reason": mg.REJECT_NON_FRIDGE, "names": []}], 0)
    # 뺀 메뉴가 없는 한 개짜리 결과는 등급을 올릴 수 있을 때만(전과 같다)
    assert regen(1, [], 0, escalatable=True) and not regen(1, [], 0)
    # 2개 이상·이미 다시 만듦·시간 없음은 전과 같다
    assert not regen(2, [avoid], 0)
    assert not regen(0, [avoid], 0, generations=2)
    assert not regen(0, [avoid], 0, budget_ok=False)


def test_graph_fills_instead_of_regenerating_when_one_menu_is_kept() -> None:
    # 실제 요리 하나 + 지어낸 제목 하나: LLM 을 한 번만 부르고 목록의 후보로 채운다
    case = _case("flow_cases", "one_real_and_one_pair")
    final, sup = _run(case)
    assert len(sup.prompts) == 1
    assert [m.title for m in final["agent_output"].menus] == case["titles"]
    assert final["trace"]["generations"] == 1
    # 못 먹는 재료로 하나가 빠져도 채울 수 있으면 다시 만들지 않는다
    case = _case("flow_cases", "avoid_drops_one_and_the_slot_is_filled")
    final, sup = _run(case)
    assert len(sup.prompts) == 1
    assert [m.title for m in final["agent_output"].menus] == case["titles"]
    assert final["notices"][0] == dc.CATALOG_PARTIAL_FILL_NOTICE
    # 쓸 메뉴가 하나도 없으면 전과 같이 한 번 다시 만든다 — 다시 만든 차례가 실제 요리를 내면
    # 그것을 쓴다
    case = _case("flow_cases", "all_invented")
    real = MenuRecommendationAgentOutput(
        menus=[_menu("순두부찌개", ["순두부"], []), _menu("토마토달걀볶음", ["토마토", "달걀"], [])]
    )
    final, sup = _run(case, [_model(case), real])
    assert len(sup.prompts) == 2 and "[다시 생성]" in sup.prompts[1]
    assert sorted(m.title for m in final["agent_output"].menus) == ["순두부찌개", "토마토달걀볶음"]
    assert final["catalog_fallback"] == 0 and final["notices"] == []
    # 다시 만든 차례가 하나만 내면 그 하나는 쓰고 나머지 한 자리만 채운다
    one = MenuRecommendationAgentOutput(menus=[_menu("순두부찌개", ["순두부"], [])])
    final, sup = _run(case, [_model(case), one])
    titles = [m.title for m in final["agent_output"].menus]
    assert len(sup.prompts) == 2 and len(titles) == 2 and "순두부찌개" in titles
    assert final["catalog_fallback_reason"] == "partial_fill"
    assert final["notices"] == [dc.CATALOG_PARTIAL_FILL_NOTICE]


def test_graph_keeps_the_model_notice_on_a_partial_fill() -> None:
    case = _case("flow_cases", "one_real_and_one_pair")
    raw = _model(case).model_copy(update={"fallback_notice": "모델이 쓴 안내"})
    final, _ = _run(case, [raw])
    # 모자란 자리만 채웠다: 남은 메뉴에 대한 모델의 안내는 그대로 둔다(모두 바꾼 경우에만 지운다)
    assert final["agent_output"].fallback_notice == "모델이 쓴 안내"
    assert final["notices"] == [dc.CATALOG_PARTIAL_FILL_NOTICE]
    full = _case("flow_cases", "all_invented")
    raw = _model(full).model_copy(update={"fallback_notice": "모델이 쓴 안내"})
    final, _ = _run(full, [raw], can_regenerate=lambda: False)
    assert final["agent_output"].fallback_notice is None
    assert final["notices"] == [mg.CATALOG_FALLBACK_NOTICE]


def test_restore_accepts_the_new_kinds_but_never_as_is() -> None:
    def held(title: str, kind: str) -> dict[str, Any]:
        return {"menu": RecommendedMenu(title=title, summary="요약"), "kind": kind, "round": 0}

    pair = held("미나리 순두부찜", im.UNREAL_INGREDIENT_PAIR)
    foreign = held("토마토 된장찌개", im.UNREAL_FOREIGN_PREFIX)
    fruit = held("샤인머스켓 샐러드", im.UNREAL_AS_IS)
    kept = [RecommendedMenu(title="순두부찌개", summary="요약")]
    assert [m.title for m in mg.restore_unreal_held([fruit, pair, foreign], kept)] == [
        "미나리 순두부찜"
    ]
    assert [m.title for m in mg.restore_unreal_held([fruit, foreign], [])] == ["토마토 된장찌개"]
    assert mg.restore_unreal_held([fruit], kept) == []


# ---------------------------------------------------------------------------
# 순서 (3)
# ---------------------------------------------------------------------------


def test_off_catalog_menus_sort_after_catalog_menus_outright() -> None:
    owner = _inventory("owner")
    # 임박 재료 셋을 쓰는 목록 밖 요리 < 임박 재료를 쓰지 않는 목록의 요리
    off = _menu("순두부 들깨탕", ["콩나물", "미나리", "느타리버섯"], [], inventory=owner)
    real = _menu("계란말이", ["달걀"], [], inventory=owner)
    known = _menu("마라탕", ["콩나물", "미나리"], [], inventory=owner)
    kw: dict[str, Any] = {"selected_ids": [], "recent": [], "cooked": [], "fallback_notice": None}
    for prioritize in (True, False):
        menus, _ = mg.rerank([off, known, real], owner, prioritize_expiring=prioritize, **kw)
        assert [m.title for m in menus][0] == "계란말이"
    # 목록 밖 요리끼리는 전과 같이 임박 재료 점수순(이름만 둔 실제 요리도 목록 밖이다)
    menus, _ = mg.rerank([known, off], owner, prioritize_expiring=True, **kw)
    assert [m.title for m in menus] == ["순두부 들깨탕", "마라탕"]
    # 고른 재료를 쓴 메뉴는 여전히 맨 앞이다
    minari = next(r["id"] for r in owner if r["name"] == "미나리")
    picked = off.model_copy(update={"used_selected_items": ["미나리"]})
    menus, _ = mg.rerank(
        [real, picked], owner, prioritize_expiring=True, **{**kw, "selected_ids": [minari]}
    )
    assert [m.title for m in menus] == ["순두부 들깨탕", "계란말이"]
    # 자주 해 먹는 종류 동점 처리도 같은 순서다
    menus, _ = mg.rerank(
        [off, real], owner, prioritize_expiring=True, cooked_dish_types={"국물": 5}, **kw
    )
    assert [m.title for m in menus] == ["계란말이", "순두부 들깨탕"]


# ---------------------------------------------------------------------------
# 프롬프트 (4·5·6·7)
# ---------------------------------------------------------------------------


def test_prompt_rules_match_the_shared_fixture() -> None:
    cases = CASES["rules"]
    assert len(cases) == 64
    staples = ", ".join(im.rules().pantry_staples)
    for c in cases:
        o = c["options"]
        rules = ma._phase23_prompt_rules(staples_text=staples, **o)
        assert rules == c["expected"], o
        lines = rules.split("\n")
        assert lines[-1] == GUARD_LINE and rules.count(ma.DATA_ONLY_GUARD) == 1
        strict = o["has_candidates"] and o["candidates_only"]
        assert (dc.CANDIDATE_PROMPT_RULE_STRICT in lines) is strict
        assert (dc.CANDIDATE_PROMPT_RULE in lines) is (o["has_candidates"] and not strict)
        assert (dc.CATALOG_CHOICE_PROMPT_RULE_STRICT in lines) is (
            strict and o["catalog_choice"]
        )
        if strict:
            # 보충 이야기가 어디에도 없다(스타일 줄은 조건이 있는 요청에만 있다 — 여기서는 표의
            # 조합)
            assert ma.RESEARCH_DISH_RULE_SUPPLEMENT not in lines
            assert dc.CATALOG_CHOICE_PROMPT_RULE not in lines
            assert "보충" not in rules and dc.CATALOG_NOT_IN_LIST not in rules
        if not o["has_candidates"]:
            # 후보 구역이 없으면 그 표시는 아무것도 바꾸지 않는다
            assert rules == ma._phase23_prompt_rules(
                staples_text=staples, **{**o, "candidates_only": False}
            )


def test_candidates_only_matches_the_shared_fixture() -> None:
    def synth(n: int) -> list[dict[str, Any]]:
        return [
            {
                "title": f"요리{i}",
                "minutes": 10 + i,
                "main": ["두부"],
                "optional": [],
                "missing": [],
            }
            for i in range(n)
        ]

    for c in CASES["candidates_only"]:
        got = dc.candidates_only(
            synth(c["candidates"]),
            style_preference=c["style_preference"],
            has_avoid=c["has_avoid"],
            max_cook_minutes=c["max_cook_minutes"],
            has_selected=c["has_selected"],
        )
        assert got is c["expected"], c
    assert [c["expected"] for c in CASES["candidates_only"]].count(True) == 3


def test_candidate_lines_match_the_shared_fixture() -> None:
    for c in CASES["candidate_parts"]:
        got = dc.candidate_part(c["candidate"], with_optional=c["with_optional"])
        assert got == c["expected"], c["candidate"]["title"]
    parts = {
        (c["candidate"]["title"], tuple(c["candidate"]["optional"]), c["with_optional"]): c[
            "expected"
        ]
        for c in CASES["candidate_parts"]
    }
    assert (
        parts[("순두부찌개", ("계란", "대파"), True)]
        == "순두부찌개[20분](순두부 | 부재료: 계란·대파)"
    )
    assert parts[("순두부찌개", ("계란", "대파"), False)] == "순두부찌개[20분](순두부)"
    # 가진 주재료가 밥뿐이면 가진 부재료의 첫 번째를 그 자리에 적는다
    assert parts[("볶음밥", ("계란", "대파"), True)] == "볶음밥[15분](계란 | 부재료: 대파)"
    assert parts[("볶음밥", ("계란",), True)] == "볶음밥[15분](계란)"
    assert parts[("흰죽", (), True)] == "흰죽[20분](밥)"  # 가진 부재료가 없으면 그대로
    assert parts[("계란밥", ("김",), True)] == "계란밥[5분](계란·밥 | 부재료: 김)"
    assert parts[("파전", ("계란",), True)] == "파전[20분](대파 +부침가루 | 부재료: 계란)"
    for c in CASES["blocks"]:
        block = dc.candidates_block(c["candidates"])
        assert block == c["block"], c["name"]
        assert dc.prompt_candidate_titles(c["candidates"]) == c["shown"], c["name"]
        assert len(block) <= dc.CANDIDATE_BLOCK_MAX_CHARS
    by_name = {c["name"]: c for c in CASES["blocks"]}
    # 상한을 넘으면 부재료부터 뺀다(후보는 모두 남는다). 그래도 넘으면 뒤쪽 후보를 뺀다.
    assert dc.CANDIDATE_OPTIONAL_HEAD in by_name["twelve_with_optionals_fit"]["block"]
    dropped = by_name["optionals_are_dropped_before_candidates"]
    assert dc.CANDIDATE_OPTIONAL_HEAD not in dropped["block"]
    assert len(dropped["shown"]) == len(dropped["candidates"])
    cut = by_name["then_trailing_candidates_are_dropped"]
    assert 0 < len(cut["shown"]) < len(cut["candidates"])
    assert by_name["empty"]["block"] == ""


def test_names_line_matches_the_shared_fixture() -> None:
    for c in CASES["names_lines"]:
        assert ma.other_names_line(c["names"]) == c["expected"], c["names"][:2]
    assert ma.other_names_line([]) == ""
    line = ma.other_names_line(["우유", '따"옴표', "줄\n바꿈"])
    # 한 줄이다: 이름은 JSON 배열로 적어 줄바꿈·따옴표가 줄을 끊지 못한다
    assert line.count("\n") == 1 and line.startswith(f"\n{ma.INVENTORY_OTHER_NAMES_HEAD}[")
    many = ma.other_names_line([f"재료{i}" for i in range(47)])
    assert many.endswith("] 외 7개") and '"재료39"' in many and '"재료40"' not in many


def _pipeline(case: dict[str, Any]) -> tuple[list[dict[str, Any]], ...]:
    request = case["request"]
    rows = _inventory(case["inventory"])
    built = mg.build_context(
        rows,
        request,
        recent_menus=[],
        recently_cooked=[],
        avoid_ingredients=case["avoid"],
        max_items=case["max_items"],
    )
    cands = mg.dish_candidates(
        rows,
        selected_ids=request["selected_item_ids"],
        fridge_only=request["fridge_only"],
        max_cook_minutes=request["max_cook_minutes"],
        avoid=case["avoid"],
        prioritize_expiring=request["prioritize_expiring"],
        style_preference=request["style_preference"],
    )
    extended = mg.extend_prompt_inventory(
        built["other_inventory"], rows, request["selected_item_ids"], cands, case["avoid"]
    )
    other, names = mg.diet_prompt_inventory(
        extended, rows, request["selected_item_ids"], cands
    )
    return built["selected_inventory"], extended, other, names, cands  # type: ignore[return-value]


def test_prompt_inventory_diet_matches_the_shared_fixture() -> None:
    cases = CASES["diet_cases"]
    assert len(cases) >= 15
    for c in cases:
        name = c["name"]
        selected, extended, other, names, cands = _pipeline(c)
        assert [x["title"] for x in cands] == c["candidates"], name
        assert [r["id"] for r in extended] == c["extended_ids"], name
        assert [r["id"] for r in other] == c["other_ids"], name
        assert names == c["other_names"], name
        assert [r["id"] for r in selected] == c["selected_ids_in_prompt"], name
        rows = {r["id"]: r for r in _inventory(c["inventory"])}
        if not ma.candidates_shown(cands):
            # 후보가 3개보다 적으면 줄이지 않는다
            assert other == extended and names == [], name
            continue
        # 그대로 싣는 품목 + 이름만 적는 품목 + 뺀 그대로 먹는 재료 = 줄이기 전 재고
        as_is = [r["id"] for r in extended if r.get("as_is")]
        named = [r["id"] for r in extended if r["name"] in names and r["id"] not in as_is]
        assert sorted([*c["other_ids"], *named, *as_is]) == sorted(c["extended_ids"]), name
        assert not any(r.get("as_is") for r in other), name
        assert not any(mg.row_eat_as_is(rows[i]) for i in c["other_ids"]), name
        # 그대로 싣는 품목은 어느 후보의 주재료·부재료이거나, (보완) 임박 표시가 붙은 품목이다 —
        # 임박 품목은 후보가 쓰지 않아도 8개까지 그대로 싣는다(긴급한 것부터)
        used = {n for x in cands for n in (*x["owned_main"], *x["owned_optional"])}
        extra = [r for r in other if r["name"] not in used]
        assert [r["id"] for r in extra] == c["urgent_extra_ids"], name
        assert all(r.get("urgent") is True for r in extra), name
        assert len(extra) <= mg.PROMPT_URGENT_EXTRA_ROWS, name
        assert not used & set(names), name
        if len(extra) < mg.PROMPT_URGENT_EXTRA_ROWS:
            # 상한에 닿지 않았으면 이름만 적은 품목 가운데 임박 품목은 없다
            named_rows = [r for r in extended if r["id"] in named]
            assert not any(r.get("urgent") is True for r in named_rows), name
    by_name = {c["name"]: c for c in cases}
    assert by_name["fruit_snack_as_is_rows_are_dropped"]["other_names"] == []
    # 보완: 임박 품목이 많으면 8개까지만 그대로 싣고 나머지는 이름만 적는다
    many = by_name["urgent_many_keeps_eight_full_rows"]
    assert len(many["urgent_extra_ids"]) == mg.PROMPT_URGENT_EXTRA_ROWS == 8
    assert len(many["other_names"]) >= 4
    # 사용자가 고른 그대로 먹는 재료는 고른 재료 구역에 그대로 있다
    assert by_name["owner_selected_eat_as_is_item"]["selected_ids_in_prompt"] == [1]


def test_fast_prompts_match_the_shared_fixture() -> None:
    cases = CASES["fast_prompts"]
    assert len(cases) >= 30
    strict_seen = 0
    for c in cases:
        name = c["name"]
        kw: dict[str, Any] = {
            "request_context": c["request"],
            "selected": c["selected"],
            "other": c["other"],
            "recipe_research": c["recipe_research"],
            "candidates": c["candidates"],
            "context_rules": c["context_rules"],
            "research_from_candidates": c["research_from_candidates"],
            "other_names": c["other_names"],
        }
        prompt = ma.fast_user_prompt(catalog_choice=c["catalog_choice"], **kw)
        assert prompt == c["expected"], name
        # 고정 형식으로 다시 부를 때: 규칙 줄 하나만 빠진 같은 글
        without = ma.fast_user_prompt(catalog_choice=False, **kw)
        assert ma.strip_catalog_choice_rule(prompt) == without, name
        assert ma.strip_catalog_choice_rule(without) == without, name
        # 보안: 금지 문장은 한 번만, 규칙의 마지막 줄. 웹검색 글은 표시 줄 안에만
        assert prompt.endswith(GUARD_LINE) and prompt.count(ma.DATA_ONLY_GUARD) == 1, name
        pairs = 1 if c["recipe_research"] else 0
        assert prompt.count(ma.RESEARCH_BLOCK_START) == prompt.count(ma.RESEARCH_BLOCK_END) == pairs
        assert prompt.count("<<<") == prompt.count(">>>") == pairs * 2, name
        if pairs:
            inside = prompt.split(ma.RESEARCH_BLOCK_START, 1)[1].split(ma.RESEARCH_BLOCK_END)[0]
            assert inside.strip() == c["recipe_research"], name
        strict = dc.candidates_only(
            c["candidates"],
            style_preference=c["request"]["style_preference"],
            has_avoid=bool(c["request"]["exclude_ingredients"]),
            max_cook_minutes=c["request"]["max_cook_minutes"],
            has_selected=bool(c["selected"]),
        )
        assert strict is c["strict"], name
        has_block = bool(dc.candidates_block(c["candidates"]))
        if strict:
            strict_seen += 1
            assert "보충" not in prompt and dc.CATALOG_NOT_IN_LIST not in prompt, name
            assert ma.CANDIDATE_TASK_SENTENCE_STRICT in prompt.split("\n"), name
        elif has_block:
            assert ma.CANDIDATE_TASK_SENTENCE in prompt.split("\n"), name
            assert dc.CANDIDATE_PROMPT_RULE in prompt.split("\n"), name
        shown = ma.candidates_shown(c["candidates"])
        assert shown is c["candidates_shown"], name
        key = f"{'fridge_only' if c['request']['fridge_only'] else 'default'}"
        suffix = ("_candidates" if strict else "_candidates_prefer") if shown else ""
        assert f"{key}{suffix}" == c["system"], name
        system = ma.fast_system_prompt(c["request"]["fridge_only"], shown, strict)
        assert system == CASES["system_prompts"][c["system"]], name
        # 보완 1: 사용자 글이 보충을 허용하면 시스템 글은 "후보에 적힌 이름만"이라고 하지 않는다
        assert not ("보충" in prompt and "후보에 적힌 이름만" in system), name
        assert ("보충" in system) is (shown and not strict), name
        # 재고 구역: 이름만 적는 줄은 그런 품목이 있을 때만, 재고 JSON 바로 다음 줄
        assert (ma.INVENTORY_OTHER_NAMES_HEAD in prompt) is bool(c["other_names"]), name
        assert len(prompt) <= c["before_diet_chars"], name
    assert strict_seen >= 8
    by_name = {c["name"]: c for c in cases}
    normal = by_name["owner_normal"]
    # 신고가 나온 냉장고: 그대로 먹는 재료(샤인머스켓)는 프롬프트에 없고, 글자 수가 줄었다
    assert "샤인머스켓" not in normal["expected"] and "as_is" not in normal["expected"]
    assert len(normal["expected"]) < normal["before_diet_chars"] * 0.8
    assert ma.AS_IS_PROMPT_RULE not in normal["expected"]
    # 사용자가 고른 그대로 먹는 재료는 그대로 실린다
    assert '"name": "샤인머스켓"' in by_name["owner_selected_eat_as_is_item"]["expected"]
    # 조건(스타일·못 먹는 재료·조리 시간·고른 재료)이 있으면 전과 같이 보충을 허용한다
    for name in (
        "owner_style_keeps_the_supplement_rule",
        "owner_exclude_keeps_the_supplement_rule",
        "owner_saved_avoid_keeps_the_supplement_rule",
        "owner_cook_time_keeps_the_supplement_rule",
        "owner_selected_minari",
    ):
        assert not by_name[name]["strict"] and "보충" in by_name[name]["expected"], name


def test_strict_schemas_match_the_shared_fixture() -> None:
    for c in CASES["schemas"]:
        name = c["name"]
        openai = ma.openai_response_format_for(c["titles"], c["strict"])
        gemini = ma.gemini_response_schema_for(c["titles"], c["strict"])
        assert openai == c["openai"], name
        assert gemini == c["gemini"], name
        # 목록에 붙인 표시로도 같은 형식이 나온다(그래프가 넘기는 길)
        marked = dc.CatalogTitles(c["titles"], c["strict"])
        assert ma.openai_response_format_for(marked) == openai, name
        assert ma.gemini_response_schema_for(marked) == gemini, name
        if not c["titles"]:
            continue
        menu = openai["json_schema"]["schema"]["$defs"]["RecommendedMenu"]
        choices = menu["properties"][dc.CATALOG_TITLE_FIELD]["enum"]
        assert (dc.CATALOG_NOT_IN_LIST in choices) is (not c["strict"]), name
        assert choices[: len(c["titles"])] == c["titles"], name
        assert menu["required"][0] == dc.CATALOG_TITLE_FIELD
        items = gemini["properties"]["menus"]["items"]
        assert (dc.CATALOG_NOT_IN_LIST in items["properties"][dc.CATALOG_TITLE_FIELD]["enum"]) is (
            not c["strict"]
        ), name
    # 표시가 없는 보통 목록은 전과 같다(`후보에 없음` 값이 있다)
    plain = ma.openai_response_format_for(["가", "나", "다"])
    assert dc.CATALOG_NOT_IN_LIST in json.dumps(plain, ensure_ascii=False)
    assert dc.titles_strict(dc.CatalogTitles(["가"], True)) and not dc.titles_strict(["가"])


def _choice(title: str, choice: Any, owned: list[str]) -> dict[str, Any]:
    menu: dict[str, Any] = {
        "title": title,
        "summary": "요약",
        "available_ingredients": [{"name": n, "required_amount": "적당량"} for n in owned],
    }
    if choice is not ...:
        menu["catalog_title"] = choice
    return menu


def test_apply_catalog_choice_tolerates_values_outside_a_strict_list() -> None:
    # 후보만 고르게 한 요청에서도 모델이 `후보에 없음`·없는 값·빈 값을 보내면 모델의 제목을
    # 그대로 두고
    # 뒤의 검사가 본다(형식을 지키지 않은 응답 때문에 실패하지 않는다)
    cands = _candidates("owner", _case("candidate_cases", "owner")["options"])
    titles = dc.CatalogTitles(dc.catalog_choice_titles(cands), True)
    first = cands[0]
    raw = MenuRecommendationAgentOutput.model_validate(
        {
            "menus": [
                _choice("지어낸 이름", first["title"], first["owned_main"]),
                _choice("미나리 순두부찜", dc.CATALOG_NOT_IN_LIST, ["미나리", "순두부"]),
                _choice("토마토 된장찌개", "목록에 없는 이름", ["토마토"]),
                _choice("마라탕", ..., ["두부"]),
                _choice("닭한마리", None, []),
            ]
        }
    )
    out, picked, not_in_list = dc.apply_catalog_choice(raw, titles, cands)
    assert [m.title for m in out.menus] == [
        first["title"],
        "미나리 순두부찜",
        "토마토 된장찌개",
        "마라탕",
        "닭한마리",
    ]
    assert (picked, not_in_list) == (1, 4)
    assert all(m.catalog_title is None for m in out.menus)


def test_graph_prompt_uses_the_state_for_the_strict_decision() -> None:
    # 가구에 저장한 못 먹는 재료만 있어도(요청의 제외 재료는 비어 있다) 조건이 있는 요청이다
    case = _case("flow_cases", "two_real_menus_are_left_alone")
    final, sup = _run(case, can_regenerate=lambda: False)
    assert mg.state_candidates_only(final)
    assert dc.titles_strict(mg.state_catalog_choice_titles(final))
    prompt = sup.prompts[0]
    assert ma.CANDIDATE_TASK_SENTENCE_STRICT in prompt.split("\n") and "보충" not in prompt
    # 후보가 보이면 후보에 쓰이지 않는 품목은 이름만 적고, 그대로 먹는 재료는 싣지 않는다
    assert final["other_names"] and ma.INVENTORY_OTHER_NAMES_HEAD in prompt
    assert "샤인머스켓" not in prompt and ma.AS_IS_PROMPT_RULE not in prompt
    assert not any(r.get("as_is") for r in final["other_inventory"])
    # 검증이 아는 재고는 그대로다(이름만 적힌 품목도 이름으로 맞춘다)
    assert len(final["inventory"]) == len(CASES["inventories"]["owner"])
    with_avoid = {**case, "options": {**case["options"], "avoid": ["땅콩"]}}
    final, sup = _run(with_avoid, can_regenerate=lambda: False)
    assert not mg.state_candidates_only(final)
    assert not dc.titles_strict(mg.state_catalog_choice_titles(final))
    assert ma.CANDIDATE_TASK_SENTENCE in sup.prompts[0].split("\n")
    assert dc.CANDIDATE_PROMPT_RULE in sup.prompts[0].split("\n")


def test_tier_generator_gets_the_candidate_system_prompt_flag() -> None:
    seen: dict[str, Any] = {}

    def generate(tier: str, build_prompt: Any) -> MenuRecommendationAgentOutput:
        seen["shown"] = build_prompt.candidates_shown
        seen["only"] = build_prompt.candidates_only
        seen["strict"] = dc.titles_strict(build_prompt.catalog_titles)
        seen["titles"] = list(build_prompt.catalog_titles)
        seen["prompt"] = build_prompt(False, None, None, catalog_choice=True)
        return MenuRecommendationAgentOutput(
            menus=[_menu("순두부찌개", ["순두부"], []), _menu("계란말이", ["달걀"], [])]
        )

    class _NoSupervisor:
        def invoke(self, payload: Any, config: Any = None) -> Any:
            raise AssertionError("lite tier must not call the supervisor")

    case = _case("flow_cases", "two_real_menus_are_left_alone")
    compiled = ma.build_menu_graph(
        _NoSupervisor(),
        verify_youtube=False,
        decide=lambda _s: mg.Route("lite", "빠르게").as_state(),
        generate_for_tier=generate,
    )
    final = compiled.invoke(_state(case["inventory"], case["options"]))
    assert seen["shown"] is True and seen["strict"] is True and seen["only"] is True
    assert seen["titles"] == dc.prompt_candidate_titles(final["dish_candidates"])
    assert dc.CATALOG_CHOICE_PROMPT_RULE_STRICT in seen["prompt"].split("\n")
    assert dc.CATALOG_NOT_IN_LIST not in seen["prompt"]
    # 실제 등급 생성기는 그 표시로 시스템 프롬프트를 고른다
    import inspect

    source = inspect.getsource(ma)
    assert 'bool(getattr(build_prompt, "candidates_shown", False))' in source
    assert 'bool(getattr(build_prompt, "candidates_only", False))' in source
    # 보완 1: 조건(원하는 스타일)이 있으면 후보는 보이지만 후보만 고르게 하지는 않는다
    styled = _state(case["inventory"], {**case["options"]})
    styled["request_context"]["style_preference"] = "양식 파스타"
    compiled.invoke(styled)
    assert seen["shown"] is True and seen["only"] is False and seen["strict"] is False
    assert dc.CANDIDATE_PROMPT_RULE in seen["prompt"].split("\n")


# ---------------------------------------------------------------------------
# 보완 4·8·9: 다시 만들기 조건, 안내 문구 한 번만, 워커 경로
# ---------------------------------------------------------------------------


def test_graph_regenerates_when_the_slot_cannot_be_filled(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    case = _case("flow_cases", "one_real_and_one_pair")
    real = MenuRecommendationAgentOutput(
        menus=[_menu("순두부찌개", ["순두부"], []), _menu("토마토달걀볶음", ["토마토", "달걀"], [])]
    )
    # 채우기를 켠 기본값: 채울 수 있으면 다시 만들지 않는다
    final, sup = _run(case, [_model(case), real])
    assert len(sup.prompts) == 1 and final["catalog_fallback_reason"] == "partial_fill"
    # 설정으로 끄면 Phase 267 전과 같다 — 뺀 이유가 실제로 없는 요리 이름뿐이어도 한 번 다시 만든다
    monkeypatch.setattr(ma.settings, "ai_catalog_partial_fill_enabled", False)
    final, sup = _run(case, [_model(case), real])
    assert len(sup.prompts) == 2 and "[다시 생성]" in sup.prompts[1]
    assert sorted(m.title for m in final["agent_output"].menus) == ["순두부찌개", "토마토달걀볶음"]
    assert final["catalog_fallback"] == 0 and final["notices"] == []
    # 끈 채로 다시 만든 차례도 지어낸 제목뿐이면 전과 같이 되살린다(목록의 후보로 채우지 않는다)
    final, sup = _run(case, [_model(case)])
    assert len(sup.prompts) == 2
    assert final["catalog_fallback"] == 0 and final["unreal_kept"] == 1
    assert [m.title for m in final["agent_output"].menus] == ["순두부찌개", "미나리 순두부찜"]
    # 켜져 있어도 채울 후보가 없으면(후보 없음) 다시 만든다
    monkeypatch.setattr(ma.settings, "ai_catalog_partial_fill_enabled", True)
    monkeypatch.setattr(mg, "state_dish_candidates", lambda state: [])
    final, sup = _run(case, [_model(case), real])
    assert len(sup.prompts) == 2
    assert sorted(m.title for m in final["agent_output"].menus) == ["순두부찌개", "토마토달걀볶음"]


def test_should_regenerate_with_the_switch_off_equals_the_old_rule() -> None:
    # 설정으로 끄면 `fill_count` 는 언제나 0 이다 — 그때의 결과는 Phase 267 전의 식과 같다
    def old_rule(kept: int, gens: int, rej: list[Any], raw: int, ok: bool, esc: bool) -> bool:
        return (
            kept < mg.MIN_USABLE_MENUS
            and gens <= mg.MAX_REGENERATIONS
            and (bool(rej) or raw == 0 or esc)
            and ok
        )

    unreal = {"title": "가", "reason": mg.REJECT_UNREAL, "names": []}
    avoid = {"title": "나", "reason": mg.REJECT_AVOID, "names": ["오이"]}
    for kept in (0, 1, 2, 3):
        for gens in (1, 2):
            for rej in ([], [unreal], [avoid], [unreal, avoid]):
                for raw in (0, 3):
                    for ok in (False, True):
                        for esc in (False, True):
                            got = mg.should_regenerate(
                                kept_count=kept,
                                generations=gens,
                                round_rejections=rej,
                                raw_menu_count=raw,
                                budget_ok=ok,
                                escalatable=esc,
                                fill_count=0,
                            )
                            assert got is old_rule(kept, gens, rej, raw, ok, esc)
                            # 채울 수 있으면(쓸 메뉴가 있을 때만) 다시 만들지 않는다
                            filled = mg.should_regenerate(
                                kept_count=kept,
                                generations=gens,
                                round_rejections=rej,
                                raw_menu_count=raw,
                                budget_ok=ok,
                                escalatable=esc,
                                fill_count=mg.MIN_USABLE_MENUS - kept,
                            )
                            assert filled is (got and kept <= 0)


def test_partial_fill_notice_appears_once() -> None:
    notice = dc.CATALOG_PARTIAL_FILL_NOTICE
    case = _case("flow_cases", "one_real_and_one_pair")
    # 모델의 안내 문구 안에 같은 문장이 이미 있으면(앞서 채우고 합친 글) 다시 싣지 않는다
    raw = _model(case).model_copy(update={"fallback_notice": f"{notice} 다른 안내"})
    final, _ = _run(case, [raw])
    assert final["catalog_fallback"] == 1 and final["notices"] == []
    merged = ma._merge_notices(final["agent_output"], final["notices"])
    assert merged.fallback_notice == f"{notice} 다른 안내"
    # 합칠 때도 이미 실은 글 안에 든 문장은 한 번만
    out = MenuRecommendationAgentOutput(menus=[], fallback_notice=f"{notice} 다른 안내")
    assert ma._merge_notices(out, [notice, "새 안내", notice]).fallback_notice == (
        f"{notice} 다른 안내 새 안내"
    )
    plain = MenuRecommendationAgentOutput(menus=[])
    assert ma._merge_notices(plain, [notice, notice]).fallback_notice == notice
    # 대신 골랐다는 안내는 여전히 맨 앞이다
    both = ma._merge_notices(plain, ["다른 안내", mg.CATALOG_FALLBACK_NOTICE])
    assert both.fallback_notice == f"{mg.CATALOG_FALLBACK_NOTICE} 다른 안내"


def test_worker_route_fills_the_missing_slot_with_partial_fill_on(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    """보완 9: 워커 경로(HTTP) — 모델이 목록의 요리 하나와 지어낸 제목 둘을 냈다."""
    from fastapi.testclient import TestClient
    from langchain_core.messages import AIMessage
    from langchain_core.outputs import ChatGeneration, LLMResult

    from app.worker import TOKEN_HEADER, WORKER_PATH, create_app

    token = "worker-token-for-tests-0123456789abcdef"
    settings = ma.settings
    monkeypatch.setattr(settings, "app_env", "local")
    monkeypatch.setattr(settings, "py_ai_worker_token", token)
    monkeypatch.setattr(settings, "openai_api_key", "sk-test-dummy")
    monkeypatch.setattr(settings, "gemini_api_key", "")
    assert settings.ai_catalog_partial_fill_enabled is True
    rows = _inventory("owner")
    output = MenuRecommendationAgentOutput(
        menus=[
            _menu("순두부찌개", ["순두부", "달걀"], [], 20, rows),
            _menu("미나리 순두부찜", ["미나리", "순두부"], [], 15, rows),
            _menu("토마토 된장찌개", ["토마토", "된장"], [], 20, rows),
        ]
    )
    captured: dict[str, Any] = {}

    class _WorkerSupervisor:
        def invoke(self, payload: dict[str, Any], config: Any = None) -> Any:
            captured["calls"] = captured.get("calls", 0) + 1
            message = AIMessage(
                content="ok",
                usage_metadata={"input_tokens": 100, "output_tokens": 50, "total_tokens": 150},
            )
            captured["llm"].callbacks[0].on_llm_end(
                LLMResult(generations=[[ChatGeneration(message=message)]])
            )
            return {"structured_response": output}

    def fake_build(**kwargs: Any) -> Any:
        captured.update(kwargs)
        return _WorkerSupervisor()

    monkeypatch.setattr(ma, "build_menu_supervisor", fake_build)
    monkeypatch.setattr(
        mg,
        "decide_route",
        lambda *_a, **_k: mg.Route(mg.TIER_DEEP, "테스트 고정", allowed=(mg.TIER_DEEP,)),
    )
    keys = ("id", "name", "category", "quantity", "unit", "days_until_expiry", "memo")
    body = {
        "inventory": [{k: v for k, v in row.items() if k in keys} for row in rows],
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
    with TestClient(create_app()) as client:
        res = client.post(WORKER_PATH, json=body, headers={TOKEN_HEADER: token})
    assert res.status_code == 200, res.text
    data = res.json()
    # 채울 수 있으므로 다시 만들지 않는다(LLM 호출 한 번)
    assert captured["calls"] == 1
    menus = MenuRecommendationAgentOutput.model_validate(data["output"]).menus
    titles = [m.title for m in menus]
    assert len(titles) == 2 and "순두부찌개" in titles
    filled = [m for m in menus if mg.is_catalog_fallback_menu(m)]
    assert len(filled) == 1 and dc.in_catalog(filled[0].title) == filled[0].title
    assert filled[0].dish_type != "국물"  # 남은 메뉴(찌개)와 종류가 다른 요리로 채운다
    assert not {"미나리 순두부찜", "토마토 된장찌개"} & set(titles)
    # 안내 문구는 한 번, 실행 요약에는 걸린 수·세부 사유·채운 사유가 남는다(제목은 없다)
    assert data["notices"] == [dc.CATALOG_PARTIAL_FILL_NOTICE]
    trace = data["trace"]
    assert trace["rejections"] == {mg.REJECT_UNREAL: 2} and trace["dropped"]["unreal"] == 2
    assert trace["dropped"]["unreal_kinds"] == {"ingredient_pair": 1, "foreign_prefix": 1}
    assert trace["fallback"]["catalog_fallback"] is True
    assert trace["fallback"]["catalog_fallback_reason"] == "partial_fill"
    dumped = json.dumps(trace, ensure_ascii=False)
    assert not any(t in dumped for t in ("미나리", "순두부찜", "토마토 된장찌개"))
