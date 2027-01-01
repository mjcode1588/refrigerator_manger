"""Phase 268: 고른 뒤 링크 찾기(워커).

- 메뉴를 고르기 전에는 검색하지 않는다(후보가 3개 이상인 요청). 검증·정책·채우기·정렬이 끝난
  마지막 메뉴 제목으로 검색을 한 번 하고(`attach_links` 노드), 답 글의 주소를 제목에 맞춰 붙인다.
- 검색 질의에는 요리 제목만 있다. 모르는 호스트·안전하지 않은 주소는 붙이지 않는다. 줄의 이름 칸이
  메뉴의 이름과 같아야 붙인다(이름이 들어 있기만 한 줄은 아니다).
- 남은 검색이 예비분(`AI_LINK_SEARCH_RESERVE`) 이하면 건너뛰고(안내 없음), 끝났으면 기존 안내
  문구를 남긴다. lite 등급도 고른 뒤 검색은 한다(마감이 가까워 lite 로 간 실행만 하지 않는다).
  목록의 요리에서 찾은 링크는 24시간 기억한다(알려진 레시피 사이트의 주소만).
- 실제 요리 목록으로 대신 만든 메뉴는 출처 표기(`만개의레시피 검색`)를 그대로 두고 만개의레시피
  주소만 붙인다(앱이 그 표기로 대신 만든 메뉴를 알아본다).
- 후보 없이 만드는 요청은 전과 같다(고르기 전에 재료 이름으로 검색, 그 글을 프롬프트에 싣는다).
- 살아 있는 추천은 모두 그래프(`run_menu_graph`)를 거친다 — 후보·검증·정책·채우기 없이 메뉴를
  만드는 경로가 없다.

표는 `server/tests/fixtures/phase268_cases.json` 하나를 Rust 테스트
(`server/tests/phase268_post_pick_links.rs`)와 같이 읽는다.
"""

from __future__ import annotations

import inspect
import json
from pathlib import Path
from typing import Any

import pytest
from fastapi.testclient import TestClient
from langchain_core.messages import AIMessage

from app.core.config import settings
from app.schemas.menu_recommendation import (
    AiQuotaBucketStatus,
    AvailableIngredient,
    MenuRecommendationAgentOutput,
    MenuRecommendationRequest,
    RecommendedMenu,
)
from app.services import ai_quota, menu_links
from app.services import menu_agent as ma
from app.services import menu_graph as mg
from app.services.ai_quota import (
    BUCKET_GEMINI_FREE,
    BUCKET_OPENAI_BULK,
    SEARCH_EXHAUSTED_NOTICE,
    AiUsageContext,
    MemoryUsageStore,
    UsageEntry,
)
from app.services.gemini_client import GeminiError, GeminiResult
from app.worker import TOKEN_HEADER, WORKER_PATH, create_app
from tests.graph_helpers import graph_from_supervisor

_SERVER = Path(__file__).resolve().parents[3] / "server"
CASES: dict[str, Any] = json.loads(
    (_SERVER / "tests" / "fixtures" / "phase268_cases.json").read_text(encoding="utf-8")
)
SEARCH_PAGE = "https://www.10000recipe.com/recipe/list.html?q="
R = "https://www.10000recipe.com/recipe/"
TOKEN = "worker-token-for-tests-0123456789abcdef"


# ---------------------------------------------------------------------------
# 공유 표 (Rust 와 글자 하나까지 같다)
# ---------------------------------------------------------------------------


def test_strings_numbers_and_hosts_match_the_shared_fixture() -> None:
    for name, value in CASES["strings"].items():
        assert getattr(menu_links, name) == value, name
    for name, value in CASES["numbers"].items():
        assert getattr(menu_links, name) == value, name
    assert list(menu_links.LINK_RECIPE_HOSTS) == CASES["recipe_hosts"]
    assert list(menu_links.LINK_10000RECIPE_HOSTS) == CASES["recipe_10000_hosts"]
    assert list(menu_links.LINK_REJECT_HOSTS) == CASES["reject_hosts"]
    assert list(menu_links.LINK_SEARCH_QUERY_KEYS) == CASES["search_query_keys"]
    assert list(menu_links.LINK_NAME_SUFFIXES) == CASES["name_suffixes"]
    # 넓은 꼬리 맞춤(`naver.com`·`tistory.com`·`daum.net`)은 없다 — 정확한 호스트와 `*.` 항목뿐
    for host in menu_links.LINK_RECIPE_HOSTS:
        assert host.count(".") >= 2 or host in ("10000recipe.com", "brunch.co.kr", "haemukja.com",
                                                "wtable.co.kr", "cookpad.com"), host
    assert [h for h in menu_links.LINK_RECIPE_HOSTS if h.startswith("*.")] == ["*.tistory.com"]
    assert set(menu_links.LINK_10000RECIPE_HOSTS) <= set(menu_links.LINK_RECIPE_HOSTS)
    assert list(menu_links.LINK_LABEL_WORDS) == CASES["label_words"]
    assert menu_links.SEARCH_LINK_SOURCE == mg.CATALOG_FALLBACK_RECIPE_SOURCE
    # 하루·500개
    assert menu_links.LINK_CACHE_TTL_SECONDS == 24 * 60 * 60
    assert menu_links.LINK_CACHE_MAX_ENTRIES == 500


def test_prompts_match_the_shared_fixture_and_carry_only_titles() -> None:
    assert len(CASES["prompts"]) >= 5
    for case in CASES["prompts"]:
        prompt = menu_links.picked_links_prompt(case["titles"])
        assert prompt == case["expected"]
        assert prompt.startswith(menu_links.PICKED_LINKS_PROMPT_HEAD)
        assert prompt.endswith("목록에 없는 요리는 추가하지 마세요.")
        assert "\n" not in prompt
        # 머리말·꼬리말을 떼면 제목만 남는다
        body = prompt[len(menu_links.PICKED_LINKS_PROMPT_HEAD) :].removesuffix(
            menu_links.PICKED_LINKS_PROMPT_TAIL
        )
        assert body == ", ".join(
            menu_links.query_title(t) for t in case["titles"][: menu_links.LINK_MAX_TITLES]
        )
    # 지역·가격·재고 이야기가 없다
    for word in ("지역", "동네", "가격", "시세", "냉장고", "재고"):
        assert word not in menu_links.PICKED_LINKS_PROMPT_HEAD + menu_links.PICKED_LINKS_PROMPT_TAIL


def test_link_keys_and_cache_keys_match_the_shared_fixture() -> None:
    for case in CASES["link_keys"]:
        assert menu_links.link_keys(case["title"]) == case["keys"], case["title"]
        assert menu_links.cache_key(case["title"]) == case["cache_key"], case["title"]
    # 목록에 없는 제목은 기억하지 않는다(사용자 글이 섞일 수 있다)
    assert menu_links.cache_key("우리집 비밀 볶음") is None


def test_trusted_hosts_match_the_shared_fixture() -> None:
    assert len(CASES["trusted_hosts"]) >= 2
    for case in CASES["trusted_hosts"]:
        got = menu_links.trusted_hosts(case["urls"])
        assert got == case["expected"]
        assert not set(got) & set(menu_links.LINK_REJECT_HOSTS)
    # 출처 제목은 받지 않는다(인자가 주소 목록 하나뿐이다)
    assert list(inspect.signature(menu_links.trusted_hosts).parameters) == ["grounding_urls"]
    assert not hasattr(GeminiResult(text="", model_name="m"), "grounding_titles")


def test_match_cases_match_the_shared_fixture() -> None:
    assert len(CASES["match_cases"]) >= 28
    for case in CASES["match_cases"]:
        assert "grounding_titles" not in case
        trusted = menu_links.trusted_hosts(case["grounding_urls"])
        hits = menu_links.match_links(case["titles"], case["text"], trusted)
        got = [{"recipe_url": h.recipe_url, "youtube_url": h.youtube_url} for h in hits]
        assert got == case["expected"], case["name"]
        # 같은 답이면 언제나 같은 결과다
        assert menu_links.match_links(case["titles"], case["text"], trusted) == hits
    by_name = {c["name"]: c for c in CASES["match_cases"]}

    def recipes(name: str) -> list[str | None]:
        return [h["recipe_url"] for h in by_name[name]["expected"]]

    # 안전하지 않거나 모르는 호스트의 주소는 하나도 붙지 않는다(http 는 https 로 바꿔 받는다)
    unsafe = by_name["unsafe_and_unknown_hosts"]["expected"]
    assert [h["recipe_url"] for h in unsafe] == [None, None, None, None, f"{R}77"]
    assert all(h["youtube_url"] is None for h in unsafe)
    # 목록에 없는 요리의 줄과 그 아래 줄의 주소는 앞 메뉴에 붙지 않는다
    other = by_name["other_dish_after_a_listed_one_does_not_inherit"]["expected"]
    assert other == [
        {"recipe_url": None, "youtube_url": None},
        {"recipe_url": f"{R}336", "youtube_url": None},
    ]
    # 목록에 없는 요리의 주소는 어디에도 붙지 않는다
    assert by_name["dish_not_in_the_list_is_ignored"]["expected"] == [
        {"recipe_url": f"{R}111", "youtube_url": None}
    ]
    # 리뷰에서 찾은 경우: 이름이 들어 있기만 한 줄은 그 메뉴의 줄이 아니다
    for name in (
        "longer_unchosen_dish_does_not_attach_to_a_chosen_substring",
        "sundubu_is_not_dubu",
        "longer_dish_with_a_suffix",
        "a_line_naming_two_dishes_attaches_to_neither",
        "redirect_hosts_in_grounding_are_still_rejected",
    ):
        assert all(
            h == {"recipe_url": None, "youtube_url": None} for h in by_name[name]["expected"]
        ), name
    # 이름 칸이 이름과 같거나 `레시피` 같은 말만 붙은 줄, 마크다운 링크·표·번호 목록은 받는다
    assert recipes("name_with_generic_suffix") == [f"{R}{i}" for i in range(1, 6)]
    assert recipes("markdown_link_names") == [f"{R}1", f"{R}2"]
    assert recipes("table_rows") == [f"{R}1", f"{R}2"]
    assert recipes("table_rows_with_a_number_column") == [f"{R}1", f"{R}2"]
    assert recipes("numbered_lists") == [f"{R}{i}" for i in range(1, 5)]
    # 자기 제목과 같은 메뉴가 바탕 요리가 같은 메뉴보다 먼저다
    assert recipes("own_title_wins_over_a_shared_base_dish") == [None, f"{R}9"]
    assert recipes("own_title_wins_over_a_shared_base_dish_2") == [f"{R}2", f"{R}1"]
    # 전각 세로줄로 나눈 줄은 주소 두 개다
    assert by_name["full_width_and_cjk_punctuation"]["expected"] == [
        {"recipe_url": f"{R}1", "youtube_url": "https://www.youtube.com/watch?v=abcdefghijk"},
        {"recipe_url": f"{R}2", "youtube_url": "https://www.youtube.com/watch?v=zzzzzzzzzzz"},
    ]
    # 정확한 호스트만: 돌려보내기·검색 호스트, 443 이 아닌 포트, 값이 주소인 쿼리는 받지 않는다
    assert recipes("exact_hosts_only") == [
        None,
        "https://cook.tistory.com/12",
        "https://www.10000recipe.com:443/recipe/55",
        "https://m.post.naver.com/viewer/postView.naver?volumeNo=1",
        "https://blog.naver.com/user/제육볶음-레시피?x=1#a",
    ]
    # 그 검색의 출처 주소의 호스트(와 `www.`·`m.` 붙인 것)만 더 받는다
    assert recipes("grounding_url_hosts_widen_exactly") == [
        "https://m.foodsite.co.kr/r/1",
        None,
        "https://recipes.example.kr/r/1",
    ]


@pytest.mark.parametrize("end", list("｜）」』，。、〉》】"))
def test_full_width_and_cjk_punctuation_ends_a_url(end: str) -> None:
    hits = menu_links.match_links(["김치찌개"], f"김치찌개 | {R}7{end}뒤", [])
    assert hits == [menu_links.LinkHit(recipe_url=f"{R}7")]
    two = menu_links.match_links(
        ["김치찌개"], f"김치찌개 ｜ {R}1｜https://youtu.be/abcdefghijk", []
    )
    assert two == [
        menu_links.LinkHit(f"{R}1", "https://www.youtube.com/watch?v=abcdefghijk")
    ]


def test_source_labels_apply_cases_and_quota_low_match_the_shared_fixture(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    for case in CASES["source_labels"]:
        assert menu_links.recipe_source_for(case["url"]) == case["expected"], case["url"]
        assert menu_links.is_cacheable_link(case["url"]) is case["cacheable"], case["url"]
    assert len(CASES["apply_cases"]) >= 60
    for case in CASES["apply_cases"]:
        menu = RecommendedMenu(
            title="김치찌개",
            summary=case["summary"],
            recipe_url=case["recipe_url"],
            recipe_source=menu_links.SEARCH_LINK_SOURCE,
            youtube_video_id=case["youtube_video_id"],
        )
        was_fallback = mg.is_catalog_fallback_menu(menu)
        out, recipe, youtube = menu_links.apply_hit(menu, menu_links.LinkHit(**case["hit"]))
        assert {
            "recipe_url": out.recipe_url,
            "recipe_source": out.recipe_source,
            "youtube_url": out.youtube_url,
            "recipe": recipe,
            "youtube": youtube,
            "needs_link": menu_links.needs_link(out),
            "fallback": mg.is_catalog_fallback_menu(out),
        } == case["expected"], case
        if was_fallback:
            # 대신 만든 메뉴는 표시를 잃지 않고, 만개의레시피 밖의 주소를 받지 않는다
            assert mg.is_catalog_fallback_menu(out)
            assert out.recipe_source == mg.CATALOG_FALLBACK_RECIPE_SOURCE
            assert out.recipe_url == case["recipe_url"] or menu_links.is_10000recipe_url(
                out.recipe_url or ""
            )
    assert settings.ai_link_search_reserve == CASES["link_search_reserve_default"] == 4
    for case in CASES["quota_low"]:
        monkeypatch.setattr(settings, "ai_link_search_reserve", case["reserve"])
        status = AiQuotaBucketStatus.model_construct(
            status=case["status"],
            search_limit=case["search_limit"],
            searches_used=case["searches_used"],
        )
        assert ai_quota.search_quota_low(status) is case["expected"], case


# ---------------------------------------------------------------------------
# 기억 (시계를 바꿔 본다)
# ---------------------------------------------------------------------------


def test_cache_expires_after_a_day_and_is_bounded() -> None:
    now = [1000.0]
    cache = menu_links.LinkCache(clock=lambda: now[0])
    hit = menu_links.LinkHit(recipe_url=f"{R}1")
    cache.put("김치찌개", menu_links.LinkHit())
    assert len(cache) == 0  # 빈 결과는 기억하지 않는다
    cache.put("김치찌개", hit)
    assert cache.get("김치찌개") == hit
    now[0] += menu_links.LINK_CACHE_TTL_SECONDS - 1
    assert cache.get("김치찌개") == hit
    now[0] += 1
    assert cache.get("김치찌개") is None and len(cache) == 0
    for index in range(menu_links.LINK_CACHE_MAX_ENTRIES + 20):
        now[0] += 1
        cache.put(f"요리{index}", hit)
    assert len(cache) == menu_links.LINK_CACHE_MAX_ENTRIES
    assert cache.get("요리0") is None and cache.get("요리519") == hit


# ---------------------------------------------------------------------------
# attach_links (검색 대역)
# ---------------------------------------------------------------------------


def _menu(title: str, **kw: Any) -> RecommendedMenu:
    return RecommendedMenu(title=title, summary="요약", **kw)


def _search_page(title: str) -> RecommendedMenu:
    return _menu(
        title, recipe_url=ma._recipe_search_link(title), recipe_source=menu_links.SEARCH_LINK_SOURCE
    )


def _fallback(title: str, **kw: Any) -> RecommendedMenu:
    """실제 요리 목록으로 대신 만든 메뉴 모양(요약·출처 표기가 정해진 글)."""
    menu = RecommendedMenu(
        title=title,
        summary=f"{mg.CATALOG_FALLBACK_SUMMARY_HEAD}김치, 두부{mg.CATALOG_FALLBACK_SUMMARY_TAIL}",
        recipe_url=ma._recipe_search_link(title),
        recipe_source=mg.CATALOG_FALLBACK_RECIPE_SOURCE,
        **kw,
    )
    assert mg.is_catalog_fallback_menu(menu)
    return menu


class _Search:
    """검색 대역. `text` 가 None 이면 보냈지만 답을 받지 못한 호출, `sent=False` 면 보내지 않은
    호출(경로·예약에서 막힘)이다."""

    def __init__(
        self, text: str | None, urls: list[str] | None = None, *, sent: bool = True
    ) -> None:
        self.text = text
        self.urls = urls or []
        self.sent = sent
        self.queries: list[str] = []

    def __call__(self, query: str) -> Any:
        self.queries.append(query)
        if not self.sent:
            return None
        return menu_links.LinkSearchResult(self.text, self.urls)


def test_query_names_exactly_the_final_titles_and_links_attach_deterministically() -> None:
    cache = menu_links.LinkCache()
    menus = [
        _menu("김치찌개"),
        _search_page("계란말이"),
        _menu("두부조림", recipe_url="https://blog.naver.com/own/1"),  # 이미 링크가 있다
        _menu("우리집 특제 볶음"),
    ]
    search = _Search(
        f"김치찌개 | {R}111 | https://www.youtube.com/watch?v=abcdefghijk\n"
        f"달걀말이 | https://evil.example.com/x\n"
        f"우리집 특제 볶음 | {R}333"
    )
    out, counts, touched, exhausted = menu_links.attach_links(menus, cache=cache, search=search)
    # 질의: 링크가 필요한 메뉴의 제목만(이미 링크가 있는 메뉴는 없다)
    assert search.queries == [
        menu_links.picked_links_prompt(["김치찌개", "계란말이", "우리집 특제 볶음"])
    ]
    assert "두부조림" not in search.queries[0]
    assert [m.recipe_url for m in out] == [
        f"{R}111",
        ma._recipe_search_link("계란말이"),  # 모르는 호스트 → 검색 페이지 링크 그대로
        "https://blog.naver.com/own/1",
        f"{R}333",
    ]
    assert out[0].recipe_source == "만개의레시피"
    assert out[1].recipe_source == menu_links.SEARCH_LINK_SOURCE
    assert out[0].youtube_url == "https://www.youtube.com/watch?v=abcdefghijk"
    assert counts == {"searched": 3, "cached": 0, "attached": 2, "skipped_quota": 0}
    assert touched == [0] and exhausted is False
    # 목록의 요리에 붙인 레시피 주소만 기억한다(목록 밖 제목·유튜브 주소는 기억하지 않는다)
    assert cache.get("김치찌개") == menu_links.LinkHit(recipe_url=f"{R}111")
    assert len(cache) == 1
    # 같은 입력이면 같은 결과
    again, *_ = menu_links.attach_links(
        menus, cache=menu_links.LinkCache(), search=_Search(search.text)
    )
    assert again == out


def test_cache_hit_avoids_the_second_search_until_it_expires() -> None:
    now = [0.0]
    cache = menu_links.LinkCache(clock=lambda: now[0])
    text = f"김치찌개 | {R}1\n계란말이 | {R}2"
    first = _Search(text)
    menus = [_menu("김치찌개"), _menu("계란말이")]
    menu_links.attach_links(menus, cache=cache, search=first)
    assert len(first.queries) == 1

    second = _Search(text)
    out, counts, _, _ = menu_links.attach_links(menus, cache=cache, search=second)
    assert second.queries == []  # 두 번째는 검색하지 않는다
    assert [m.recipe_url for m in out] == [f"{R}1", f"{R}2"]
    assert counts == {"searched": 0, "cached": 2, "attached": 2, "skipped_quota": 0}

    # 꾸밈말·재료를 붙인 제목도 같은 바탕 요리의 기억을 쓴다. 기억에 없는 제목만 질의에 싣는다.
    third = _Search(f"두부조림 | {R}3")
    out, counts, _, _ = menu_links.attach_links(
        [_menu("참치 두부 김치찌개"), _menu("두부조림")], cache=cache, search=third
    )
    assert third.queries == [menu_links.picked_links_prompt(["두부조림"])]
    assert [m.recipe_url for m in out] == [f"{R}1", f"{R}3"]
    assert counts == {"searched": 1, "cached": 1, "attached": 2, "skipped_quota": 0}

    now[0] += menu_links.LINK_CACHE_TTL_SECONDS
    fourth = _Search(text)
    menu_links.attach_links(menus, cache=cache, search=fourth)
    assert len(fourth.queries) == 1  # 하루가 지나면 다시 검색한다


@pytest.mark.parametrize(
    ("state", "skipped", "exhausted"),
    [
        (menu_links.QUOTA_LOW, 2, False),
        (menu_links.QUOTA_EXHAUSTED, 2, True),
        (menu_links.QUOTA_OFF, 0, False),
    ],
)
def test_no_search_when_the_quota_is_low(state: str, skipped: int, exhausted: bool) -> None:
    search = _Search(f"김치찌개 | {R}1")
    menus = [_search_page("김치찌개"), _menu("계란말이")]
    out, counts, touched, was_exhausted = menu_links.attach_links(
        menus, cache=menu_links.LinkCache(), search=search, quota_state=lambda: state
    )
    assert search.queries == []
    assert out == menus  # 메뉴는 그대로(검색 페이지 링크)
    assert counts == {"searched": 0, "cached": 0, "attached": 0, "skipped_quota": skipped}
    assert touched == [] and was_exhausted is exhausted


def test_without_a_search_callable_only_the_cache_is_used() -> None:
    cache = menu_links.LinkCache()
    cache.put("김치찌개", menu_links.LinkHit(recipe_url=f"{R}1"))
    out, counts, _, _ = menu_links.attach_links(
        [_menu("김치찌개"), _menu("계란말이")], cache=cache, search=None
    )
    assert [m.recipe_url for m in out] == [f"{R}1", None]
    assert counts == {"searched": 0, "cached": 1, "attached": 1, "skipped_quota": 0}
    # 검색을 보냈지만 답을 받지 못해도 메뉴는 그대로다(보낸 호출은 센다)
    failed = _Search(None)
    out, counts, _, _ = menu_links.attach_links(
        [_menu("계란말이")], cache=menu_links.LinkCache(), search=failed
    )
    assert out[0].recipe_url is None and counts["searched"] == 1 and counts["attached"] == 0
    # 보내지 않은 호출(경로·예약에서 막힘)은 검색한 것으로 세지 않는다
    unsent = _Search(f"계란말이 | {R}2", sent=False)
    out, counts, _, _ = menu_links.attach_links(
        [_menu("계란말이")], cache=menu_links.LinkCache(), search=unsent
    )
    assert out[0].recipe_url is None and len(unsent.queries) == 1
    assert counts == {"searched": 0, "cached": 0, "attached": 0, "skipped_quota": 0}


def test_grounding_only_hosts_are_attached_but_never_cached() -> None:
    cache = menu_links.LinkCache()
    menus = [_menu("김치찌개"), _menu("계란말이")]
    search = _Search(
        f"김치찌개 | https://m.foodsite.co.kr/r/1\n계란말이 | {R}2",
        ["https://www.foodsite.co.kr/list"],
    )
    out, counts, _, _ = menu_links.attach_links(menus, cache=cache, search=search)
    assert [m.recipe_url for m in out] == ["https://m.foodsite.co.kr/r/1", f"{R}2"]
    assert out[0].recipe_source == menu_links.LINK_SOURCE_WEB
    assert counts["attached"] == 2
    # 출처 덕분에만 받은 호스트의 주소는 그 요청에만 쓴다
    assert cache.get("김치찌개") is None
    assert cache.get("계란말이") == menu_links.LinkHit(recipe_url=f"{R}2")
    # 같은 답이라도 출처에 그 호스트가 없으면 붙지 않는다
    out, *_ = menu_links.attach_links(
        menus, cache=menu_links.LinkCache(), search=_Search(search.text)
    )
    assert [m.recipe_url for m in out] == [None, f"{R}2"]


def test_catalog_fallback_menus_keep_their_marking() -> None:
    """앱은 출처 표기(`만개의레시피 검색`)와 요약 글로 대신 만든 메뉴를 알아본다 — 링크를 찾아도
    그 표기를 바꾸지 않고, 만개의레시피 주소만 붙인다."""
    video = "https://www.youtube.com/watch?v=abcdefghijk"
    cache = menu_links.LinkCache()
    menus = [_fallback("김치찌개"), _fallback("계란말이"), _search_page("두부조림")]
    search = _Search(
        f"김치찌개 | {R}1 | {video}\n"
        f"계란말이 | https://blog.naver.com/a/2 | {video}\n"
        "두부조림 | https://blog.naver.com/a/3"
    )
    out, counts, touched, _ = menu_links.attach_links(menus, cache=cache, search=search)
    assert len(search.queries) == 1
    # 만개의레시피 주소: 주소만 바꾼다. 다른 사이트의 주소: 검색 페이지 링크 그대로
    assert [m.recipe_url for m in out] == [
        f"{R}1",
        ma._recipe_search_link("계란말이"),
        "https://blog.naver.com/a/3",
    ]
    assert [m.recipe_source for m in out] == [
        mg.CATALOG_FALLBACK_RECIPE_SOURCE,
        mg.CATALOG_FALLBACK_RECIPE_SOURCE,
        menu_links.LINK_SOURCE_WEB,  # 보통 메뉴는 전과 같이 링크에 맞게 바꾼다
    ]
    assert [mg.is_catalog_fallback_menu(m) for m in out] == [True, True, False]
    # 유튜브 주소는 대신 만든 메뉴에도 붙인다(앱의 그 카드도 영상 줄을 보인다)
    assert [m.youtube_url for m in out] == [video, video, None] and touched == [0, 1]
    assert counts == {"searched": 3, "cached": 0, "attached": 2, "skipped_quota": 0}
    # 찾은 주소는 그 요리의 주소로 기억한다 — 다음 요청은 다시 검색하지 않는다
    assert cache.get("계란말이") == menu_links.LinkHit(recipe_url="https://blog.naver.com/a/2")
    again = _Search("")
    out2, counts2, _, _ = menu_links.attach_links(menus, cache=cache, search=again)
    assert again.queries == []
    assert [m.recipe_url for m in out2] == [m.recipe_url for m in out]
    assert [m.recipe_source for m in out2] == [m.recipe_source for m in out]
    assert counts2 == {"searched": 0, "cached": 3, "attached": 2, "skipped_quota": 0}
    # 찾지 못한 것은 기억하지 않는다
    empty = menu_links.LinkCache()
    menu_links.attach_links([_fallback("김치찌개")], cache=empty, search=_Search("없음"))
    assert len(empty) == 0


def test_apply_hit_relabels_ordinary_menus_only() -> None:
    menu = _search_page("김치찌개")
    hit = menu_links.LinkHit(recipe_url="https://blog.naver.com/a/1")
    changed, recipe, _ = menu_links.apply_hit(menu, hit)
    assert recipe and changed.recipe_url == hit.recipe_url
    assert changed.recipe_source == menu_links.LINK_SOURCE_WEB
    assert not menu_links.needs_link(changed)
    assert "keep_source" not in inspect.signature(menu_links.apply_hit).parameters
    # 이미 링크·영상이 있는 메뉴는 건드리지 않는다
    other = menu_links.LinkHit(
        recipe_url=f"{R}5", youtube_url="https://www.youtube.com/watch?v=zzzzzzzzzzz"
    )
    with_video = changed.model_copy(update={"youtube_video_id": "abcdefghijk"})
    assert menu_links.apply_hit(with_video, other) == (with_video, False, False)


# ---------------------------------------------------------------------------
# 그래프: attach_links 노드
# ---------------------------------------------------------------------------


def _row(i: int, name: str, days: int = 5) -> dict[str, Any]:
    return {"id": i, "name": name, "category": "FRESH", "quantity": 1.0, "unit": "개",
            "days_until_expiry": days, "memo": None}


PANTRY = [_row(1, "두부"), _row(2, "김치", 20), _row(3, "계란", 9), _row(4, "돼지고기", 2),
          _row(5, "대파"), _row(6, "밥", 2)]


def _state(inventory: list[dict[str, Any]], **ctx: Any) -> dict[str, Any]:
    return {
        "inventory": inventory,
        "request_context": {"servings": 2, "prioritize_expiring": True, **ctx},
        "notices": [],
        "route": None,
        "agent_output": None,
    }


def _owned(title: str, *names: str, **kw: Any) -> RecommendedMenu:
    ids = {r["name"]: r["id"] for r in PANTRY}
    return _menu(
        title,
        available_ingredients=[
            AvailableIngredient(name=n, matched_item_id=ids.get(n)) for n in names
        ],
        **kw,
    )


class _Attach:
    """`attach_links(menus, allow_search)` 대역: 호출을 적고 `menu_links.attach_links` 로 붙인다."""

    def __init__(self, text: str | None) -> None:
        self.search = _Search(text)
        self.calls: list[tuple[list[str], bool]] = []
        self.cache = menu_links.LinkCache()

    def __call__(self, menus: list[RecommendedMenu], allow_search: bool) -> Any:
        self.calls.append(([m.title for m in menus], allow_search))
        out, counts, touched, _ = menu_links.attach_links(
            menus, cache=self.cache, search=self.search if allow_search else None
        )
        return out, counts, touched


def _compile(outputs: list[MenuRecommendationAgentOutput], tier: str, attach: Any) -> Any:
    calls = {"n": 0}

    def generate(_tier: str, build_prompt: Any) -> MenuRecommendationAgentOutput:
        build_prompt(False)
        index = min(calls["n"], len(outputs) - 1)
        calls["n"] += 1
        return outputs[index]

    return graph_from_supervisor(
        verify_youtube=False,
        decide=lambda _s: mg.Route(tier, "테스트", allowed=(tier,)).as_state(),
        generate_for_tier=generate,
        attach_links=attach,
    )


def test_attach_links_is_the_last_node_and_runs_on_the_final_menus() -> None:
    assert mg.GRAPH_NODES[-2:] == ("explain", "attach_links")
    attach = _Attach(f"두부김치 | {R}1\n계란말이 | {R}2 | https://youtu.be/abcdefghijk")
    out = MenuRecommendationAgentOutput(
        menus=[_owned("두부 김치", "두부", "김치"), _owned("계란말이", "계란")]
    )
    final = _compile([out], "standard", attach).invoke(_state(PANTRY))
    menus = final["agent_output"].menus
    # 검증·정렬이 끝난 마지막 제목으로 부른다(띄어 쓴 제목은 목록의 제목으로 맞춘 뒤)
    assert attach.calls == [([m.title for m in menus], True)]
    assert sorted(m.title for m in menus) == ["계란말이", "두부김치"]
    by_title = {m.title: m for m in menus}
    assert by_title["두부김치"].recipe_url == f"{R}1"
    assert by_title["계란말이"].recipe_url == f"{R}2"
    assert by_title["계란말이"].youtube_video_id == "abcdefghijk"  # 기존 확인 단계를 거친다
    assert final["link_counts"] == {
        "searched": 2, "cached": 0, "attached": 2, "skipped_quota": 0,
    }
    trace = final["trace"]
    assert trace["links"] == final["link_counts"]
    assert [n["node"] for n in trace["nodes"]][-2:] == ["explain", "attach_links"]
    # 요약에는 수치만 있다(제목·주소 없음)
    text = json.dumps(trace, ensure_ascii=False)
    assert "10000recipe" not in text and "두부" not in text and "http" not in text


def test_lite_tier_searches_after_the_pick_but_short_deadline_and_pre_pick_runs_do_not() -> None:
    out = MenuRecommendationAgentOutput(
        menus=[_owned("두부김치", "두부", "김치"), _owned("계란말이", "계란")]
    )
    # lite 등급도 고른 뒤 검색은 한다(등급은 고르기 전 검색의 차이다)
    lite = _Attach(f"두부김치 | {R}1")
    final = _compile([out], "lite", lite).invoke(_state(PANTRY))
    assert [allow for _, allow in lite.calls] == [True]
    assert len(lite.search.queries) == 1
    by_title = {m.title: m for m in final["agent_output"].menus}
    assert by_title["두부김치"].recipe_url == f"{R}1"
    assert final["trace"]["links"]["searched"] == 2
    # 한도가 적어 lite 로 간 실행(OpenAI 한도)도 같다 — 검색 한도는 따로 본다
    for limit, allowed in ((mg.LIMIT_QUOTA_SHORT, True), (mg.LIMIT_DEADLINE_SHORT, False)):
        attach = _Attach(f"두부김치 | {R}1")
        compiled = graph_from_supervisor(
            verify_youtube=False,
            decide=lambda _s, limit=limit: mg.Route("lite", "테스트", limit=limit).as_state(),
            generate_for_tier=lambda _tier, build_prompt: (build_prompt(False), out)[1],
            attach_links=attach,
        )
        final = compiled.invoke(_state(PANTRY))
        # 마감이 가까워 lite 로 간 실행만 검색하지 않는다(기억해 둔 링크만)
        assert [allow for _, allow in attach.calls] == [allowed], limit
        assert len(attach.search.queries) == int(allowed)

    # 고르기 전에 이미 검색한 실행(후보 없이 만드는 standard 차례)
    pre = _Attach(f"두부김치 | {R}1")

    def generate(_tier: str, build_prompt: Any) -> MenuRecommendationAgentOutput:
        build_prompt.research_before_pick = True
        build_prompt(True, "검색 글")
        return out

    compiled = graph_from_supervisor(
        verify_youtube=False,
        decide=lambda _s: mg.Route("standard", "검색").as_state(),
        generate_for_tier=generate,
        attach_links=pre,
    )
    final = compiled.invoke(_state(PANTRY))
    assert final["research_before_pick"] is True
    assert [allow for _, allow in pre.calls] == [False] and pre.search.queries == []


def test_catalog_fallback_and_filled_menus_get_links_too() -> None:
    # 모델의 메뉴가 모두 실제로 없는 요리 이름 → 실제 요리 목록의 후보로 대신 만든다
    invented = MenuRecommendationAgentOutput(
        menus=[_owned("김치 두부 계란 대파 볶음탕", "김치", "두부", "계란")]
    )
    probe = _Attach(None)
    final = _compile([invented], "standard", probe).invoke(_state(PANTRY))
    titles = [m.title for m in final["agent_output"].menus]
    assert final["catalog_fallback"] >= 1 and titles
    assert all(mg.is_catalog_fallback_menu(m) for m in final["agent_output"].menus)

    text = "\n".join(f"{t} | {R}{i + 10}" for i, t in enumerate(titles))
    attach = _Attach(text)
    final = _compile([invented], "standard", attach).invoke(_state(PANTRY))
    assert attach.search.queries == [menu_links.picked_links_prompt(titles)]
    for index, menu in enumerate(final["agent_output"].menus):
        assert menu.recipe_url == f"{R}{index + 10}", menu.title
        # 출처 표기는 그대로 — 앱이 이 표기와 요약 글로 대신 만든 메뉴를 알아본다
        assert menu.recipe_source == mg.CATALOG_FALLBACK_RECIPE_SOURCE
        assert mg.is_catalog_fallback_menu(menu)
    assert final["trace"]["links"]["attached"] == len(titles)
    # 만개의레시피 밖의 주소는 대신 만든 메뉴에 붙이지 않는다(검색 페이지 링크 그대로)
    blog = _Attach("\n".join(f"{t} | https://blog.naver.com/a/{i}" for i, t in enumerate(titles)))
    final = _compile([invented], "standard", blog).invoke(_state(PANTRY))
    assert len(blog.search.queries) == 1
    for menu in final["agent_output"].menus:
        assert menu.recipe_url.startswith(SEARCH_PAGE) and mg.is_catalog_fallback_menu(menu)
    assert final["trace"]["links"] == {
        "searched": len(titles), "cached": 0, "attached": 0, "skipped_quota": 0,
    }

    # 모자란 자리만 채운 메뉴도 같다(모델의 메뉴 하나 + 채운 메뉴)
    one = MenuRecommendationAgentOutput(menus=[_owned("계란말이", "계란")])
    probe = _Attach(None)
    final = _compile([one], "standard", probe).invoke(_state(PANTRY))
    titles = [m.title for m in final["agent_output"].menus]
    assert len(titles) >= 2 and final["catalog_fallback_reason"] == "partial_fill"
    assert probe.search.queries == [menu_links.picked_links_prompt(titles)]


def test_attach_failure_or_missing_callable_never_fails_the_run() -> None:
    out = MenuRecommendationAgentOutput(
        menus=[_owned("두부김치", "두부", "김치"), _owned("계란말이", "계란")]
    )

    def boom(_menus: Any, _allow: bool) -> Any:
        raise RuntimeError("search exploded")

    final = _compile([out], "standard", boom).invoke(_state(PANTRY))
    assert len(final["agent_output"].menus) == 2 and "link_counts" not in final
    assert "links" not in final["trace"]
    # 콜러블 없이 만든 그래프(옛 호출): 노드는 있고 아무것도 하지 않는다
    plain = _compile([out], "standard", None).invoke(_state(PANTRY))
    assert [n["node"] for n in plain["trace"]["nodes"]][-1] == "attach_links"
    assert "links" not in plain["trace"]


# ---------------------------------------------------------------------------
# 실행 맥락: attach_recipe_links (검색 한도·사용량 기록)
# ---------------------------------------------------------------------------


class _Gemini:
    script: list[Any] = []
    calls: list[dict[str, Any]] = []

    def __init__(self, *_a: Any, **kwargs: Any) -> None:
        self.kwargs = kwargs

    def generate(self, prompt: str, *, on_usage: Any = None, **kw: Any) -> GeminiResult:
        _Gemini.calls.append({"prompt": prompt, **kw})
        item = _Gemini.script.pop(0) if _Gemini.script else "{}"
        if isinstance(item, Exception):
            raise item
        text, urls = item if isinstance(item, tuple) else (item, [])
        result = GeminiResult(
            text=text, model_name="gemini-3.8-flash", input_tokens=40, output_tokens=5,
            total_tokens=45, search_calls=1 if kw.get("use_search") else 0,
            grounding_urls=list(urls), has_usage=True,
        )
        if on_usage is not None:
            on_usage(result)
        return result


@pytest.fixture()
def gemini(monkeypatch: pytest.MonkeyPatch) -> type[_Gemini]:
    monkeypatch.setattr(settings, "gemini_api_key", "gm-test")
    monkeypatch.setattr(settings, "openai_api_key", "sk-test-dummy")
    monkeypatch.setattr(ma, "GeminiClient", _Gemini)
    _Gemini.script = []
    _Gemini.calls = []
    return _Gemini


def _ctx(searches_used: int = 0) -> AiUsageContext:
    entries = []
    if searches_used:
        entries.append(
            UsageEntry(provider=BUCKET_GEMINI_FREE, model_name="gemini-3.8-flash",
                       task_role="RECIPE_RESEARCH", total_tokens=10, search_calls=searches_used)
        )
    return AiUsageContext(store=MemoryUsageStore(entries))


def test_search_is_recorded_as_recipe_research_and_uses_grounding_hosts(
    gemini: type[_Gemini], monkeypatch: pytest.MonkeyPatch
) -> None:
    monkeypatch.setattr(settings, "gemini_daily_request_limit", 1000)
    ctx = _ctx()
    gemini.script = [(
        "김치찌개 | https://m.foodsite.co.kr/r/1\n계란말이 | https://other.example.org/r/2",
        ["https://www.foodsite.co.kr/list",
         "https://vertexaisearch.cloud.google.com/grounding-api-redirect/abc"],
    )]
    counted: list[int] = []
    cache = menu_links.LinkCache()
    out, counts, _ = ma.attach_recipe_links(
        ctx,
        [_menu("김치찌개"), _menu("계란말이")],
        allow_search=True,
        count_call=lambda: counted.append(1),
        cache=cache,
    )
    assert len(cache) == 0  # 출처 덕분에만 받은 호스트의 주소는 기억하지 않는다
    (call,) = gemini.calls
    assert call["prompt"] == menu_links.picked_links_prompt(["김치찌개", "계란말이"])
    assert call["use_search"] is True and call["system_instruction"] == ma.GROUNDED_SYSTEM_PROMPT
    assert ma.GROUNDED_SYSTEM_PROMPT.endswith(ma.DATA_ONLY_GUARD)
    # 그 검색이 가져온 출처 주소의 호스트는 받고, 모르는 호스트는 받지 않는다
    assert [m.recipe_url for m in out] == ["https://m.foodsite.co.kr/r/1", None]
    assert counts == {"searched": 2, "cached": 0, "attached": 1, "skipped_quota": 0}
    assert [(e.provider, e.task_role, e.search_calls) for e in ctx.records] == [
        (BUCKET_GEMINI_FREE, "RECIPE_RESEARCH", 1)
    ]
    assert counted == [1] and ctx.notices == [] and ctx.search_skipped is False


@pytest.mark.parametrize(
    ("used", "reserve", "searched", "notice"),
    [
        (15, 4, True, None),
        (16, 4, False, None),
        (19, 4, False, None),
        (20, 4, False, SEARCH_EXHAUSTED_NOTICE),
        # 예비분은 설정이다(`AI_LINK_SEARCH_RESERVE`): 0 이면 검색 한도가 끝날 때까지 한다
        (16, 0, True, None),
        (19, 0, True, None),
        (20, 0, False, SEARCH_EXHAUSTED_NOTICE),
        (9, 10, True, None),
        (10, 10, False, None),
    ],
)
def test_low_search_quota_skips_the_lookup_and_exhausted_keeps_the_notice(
    gemini: type[_Gemini],
    monkeypatch: pytest.MonkeyPatch,
    used: int,
    reserve: int,
    searched: bool,
    notice: str | None,
) -> None:
    monkeypatch.setattr(settings, "gemini_daily_search_limit", 20)
    monkeypatch.setattr(settings, "gemini_daily_request_limit", 1000)
    monkeypatch.setattr(settings, "ai_link_search_reserve", reserve)
    ctx = _ctx(used)
    gemini.script = [f"김치찌개 | {R}1"]
    out, counts, _ = ma.attach_recipe_links(
        ctx, [_search_page("김치찌개")], allow_search=True, cache=menu_links.LinkCache()
    )
    if searched:
        assert len(gemini.calls) == 1 and out[0].recipe_url == f"{R}1"
        assert counts["searched"] == 1 and counts["skipped_quota"] == 0
        assert ctx.search_skipped is False
    else:
        # 남은 검색이 예비분 이하면 하지 않는다 — 메뉴는 검색 페이지 링크 그대로
        assert gemini.calls == []
        assert out[0].recipe_url.startswith(SEARCH_PAGE)
        assert counts == {"searched": 0, "cached": 0, "attached": 0, "skipped_quota": 1}
        assert ctx.search_skipped is True
    # 안내 문구는 한도가 끝났을 때만(적을 때는 없다)
    assert ctx.notices == ([notice] if notice else [])


def test_search_failure_or_short_deadline_keeps_the_menus(
    gemini: type[_Gemini], monkeypatch: pytest.MonkeyPatch
) -> None:
    import time

    monkeypatch.setattr(settings, "gemini_daily_request_limit", 1000)
    ctx = _ctx()
    gemini.script = [GeminiError("Gemini HTTP 503 (m)", status_code=503)]
    menus = [_search_page("김치찌개")]
    out, counts, _ = ma.attach_recipe_links(
        ctx, menus, allow_search=True, cache=menu_links.LinkCache()
    )
    assert out == menus and counts["searched"] == 1 and counts["attached"] == 0

    # 마감이 가까우면 검색하지 않는다
    gemini.calls.clear()
    late = _ctx()
    late.deadline = time.monotonic() + menu_links.LINK_SEARCH_MIN_SECONDS - 2
    out, counts, _ = ma.attach_recipe_links(
        late, menus, allow_search=True, cache=menu_links.LinkCache()
    )
    assert gemini.calls == [] and out == menus
    assert counts == {"searched": 0, "cached": 0, "attached": 0, "skipped_quota": 0}
    # 검색을 허용하지 않은 실행(고르기 전에 이미 검색했거나 마감이 가까운 lite)도 같다
    out, counts, _ = ma.attach_recipe_links(
        _ctx(), menus, allow_search=False, cache=menu_links.LinkCache()
    )
    assert gemini.calls == [] and out == menus


# ---------------------------------------------------------------------------
# 워커 끝에서 끝까지
# ---------------------------------------------------------------------------


@pytest.fixture()
def worker(gemini: type[_Gemini], monkeypatch: pytest.MonkeyPatch) -> dict[str, Any]:
    monkeypatch.setattr(settings, "app_env", "local")
    monkeypatch.setattr(settings, "py_ai_worker_token", TOKEN)
    monkeypatch.setattr(settings, "ai_strict_free_tier_guard", True)
    monkeypatch.setattr(settings, "gemini_daily_request_limit", 1000)
    captured: dict[str, Any] = {"outputs": [], "synth": []}

    def fake_structured(
        model_name: str, system: str, user: str, *, on_message: Any = None, **_limits: Any
    ) -> MenuRecommendationAgentOutput:
        captured["synth"].append({"system": system, "user": user})
        if on_message is not None:
            on_message(AIMessage(content="{}", usage_metadata={
                "input_tokens": 900, "output_tokens": 100, "total_tokens": 1000}))
        index = min(len(captured["synth"]) - 1, len(captured["outputs"]) - 1)
        return captured["outputs"][index]

    monkeypatch.setattr(ma, "_invoke_structured_model", fake_structured)
    return captured


def _post(inventory: list[dict[str, Any]], **extra: Any) -> Any:
    body: dict[str, Any] = {
        "inventory": inventory,
        "request": {"servings": 2},
        "bucket": "openai_bulk",
        "strict": True,
        "usage_totals": {},
        **extra,
    }
    with TestClient(create_app()) as client:
        return client.post(WORKER_PATH, json=body, headers={TOKEN_HEADER: TOKEN})


def _roles(body: dict[str, Any]) -> list[tuple[str, str, int]]:
    return [(u["provider"], u["task_role"], u["search_calls"]) for u in body["usage"]]


def test_worker_picks_first_then_searches_once_for_the_final_titles(
    worker: dict[str, Any], gemini: type[_Gemini]
) -> None:
    worker["outputs"] = [
        MenuRecommendationAgentOutput(
            menus=[
                # 검색 글 없이 모델이 적은 주소는 쓰지 않는다
                _owned("두부 김치", "두부", "김치", recipe_url=f"{R}999"),
                _owned("계란말이", "계란"),
            ]
        )
    ]
    gemini.script = [f"두부김치 | {R}1\n계란말이 | https://evil.example.com/x"]
    res = _post(PANTRY)
    assert res.status_code == 200, res.text
    body = res.json()
    assert body["route"]["tier"] == "standard"
    # 합성 한 번 → 검색 한 번(순서대로)
    assert _roles(body) == [
        (BUCKET_OPENAI_BULK, "SYNTHESIS", 0),
        (BUCKET_GEMINI_FREE, "RECIPE_RESEARCH", 1),
    ]
    user = worker["synth"][0]["user"]
    assert ma.RESEARCH_BLOCK_START not in user and "웹검색 참고(" not in user
    assert user.endswith(f"- {ma.DATA_ONLY_GUARD}")
    assert worker["synth"][0]["system"].endswith(ma.DATA_ONLY_GUARD)
    (call,) = gemini.calls
    titles = [m["title"] for m in body["output"]["menus"]]
    assert call["prompt"] == menu_links.picked_links_prompt(titles)
    # 질의에는 제목만 — 재고 이름(대파·밥)·요청 조건·지역이 없다
    for word in ("대파", "밥", "servings", "서울", "지역"):
        assert word not in call["prompt"], word
    by_title = {m["title"]: m for m in body["output"]["menus"]}
    assert by_title["두부김치"]["recipe_url"] == f"{R}1"
    assert by_title["계란말이"]["recipe_url"].startswith(SEARCH_PAGE)
    assert body["trace"]["links"] == {
        "searched": 2, "cached": 0, "attached": 1, "skipped_quota": 0,
    }
    assert body["trace"]["research"] == {"recipe_cache_hit": False, "searches": 1}
    assert body["notices"] == []

    # 같은 요리가 또 나오면 기억해 둔 링크를 쓰고, 기억에 없는 제목만 검색한다
    gemini.calls.clear()
    gemini.script = [f"계란말이 | {R}2"]
    res = _post(PANTRY)
    body = res.json()
    (call,) = gemini.calls
    assert call["prompt"] == menu_links.picked_links_prompt(["계란말이"])
    assert body["trace"]["links"] == {
        "searched": 1, "cached": 1, "attached": 2, "skipped_quota": 0,
    }
    # 둘 다 기억에 있으면 검색하지 않는다
    gemini.calls.clear()
    res = _post(PANTRY)
    assert gemini.calls == []
    assert _roles(res.json()) == [(BUCKET_OPENAI_BULK, "SYNTHESIS", 0)]
    assert res.json()["trace"]["links"] == {
        "searched": 0, "cached": 2, "attached": 2, "skipped_quota": 0,
    }


def test_worker_keeps_the_fallback_source_label(
    worker: dict[str, Any], gemini: type[_Gemini]
) -> None:
    worker["outputs"] = [
        MenuRecommendationAgentOutput(
            menus=[_owned("김치 두부 계란 대파 볶음탕", "김치", "두부", "계란")]
        )
    ]
    probe = _post(PANTRY, usage_totals={"gemini_free": {"tokens": 0, "requests": 0,
                                                        "searches": 20}})
    titles = [m["title"] for m in probe.json()["output"]["menus"]]
    assert titles and SEARCH_EXHAUSTED_NOTICE in probe.json()["notices"]
    menu_links.LINK_CACHE.clear()
    worker["synth"].clear()
    gemini.script = ["\n".join(f"{t} | {R}{i + 10}" for i, t in enumerate(titles))] * 2
    res = _post(PANTRY)
    assert res.status_code == 200, res.text
    menus = res.json()["output"]["menus"]
    for index, menu in enumerate(menus):
        assert menu["recipe_url"] == f"{R}{index + 10}"
        # 출처 표기는 그대로 — 앱과 Rust 가 이 표기로 대신 만든 메뉴를 알아본다(Rust 도 그대로 둔다)
        assert menu["recipe_source"] == mg.CATALOG_FALLBACK_RECIPE_SOURCE
        assert mg.is_catalog_fallback_menu(RecommendedMenu.model_validate(menu))
    assert res.json()["trace"]["fallback"]["catalog_fallback"] is True


def test_free_generation_path_is_unchanged(
    worker: dict[str, Any], gemini: type[_Gemini]
) -> None:
    """후보가 3개보다 적은 냉장고: 전과 같이 고르기 전에 재료 이름으로 검색하고 그 글을 프롬프트에
    싣는다. 고른 뒤에는 또 검색하지 않는다."""
    inventory = [_row(1, "미나리", 3), _row(2, "샤인머스켓", 7)]
    minari = AvailableIngredient(name="미나리", matched_item_id=1)
    worker["outputs"] = [
        MenuRecommendationAgentOutput(
            menus=[
                _menu("미나리무침", recipe_url=f"{R}5", available_ingredients=[minari]),
                _menu("미나리전", available_ingredients=[minari]),
            ]
        )
    ]
    gemini.script = [f"미나리무침 {R}5"]
    # 재료가 적으면 lite — 검색이 남아 있으면 standard 가 되도록 재료 수 기준을 넘긴다
    res = _post([*inventory, *(_row(10 + i, f"샤인머스켓{i}", 9) for i in range(5))])
    assert res.status_code == 200, res.text
    body = res.json()
    assert body["route"]["tier"] == "standard"
    assert _roles(body) == [
        (BUCKET_GEMINI_FREE, "RECIPE_RESEARCH", 1),
        (BUCKET_OPENAI_BULK, "SYNTHESIS", 0),
    ]
    (call,) = gemini.calls
    assert call["prompt"].startswith("냉장고 재료(미나리")
    user = worker["synth"][0]["user"]
    assert f"{ma.RESEARCH_BLOCK_HEADER}\n{ma.RESEARCH_BLOCK_START}\n미나리무침 {R}5" in user
    assert user.count(ma.RESEARCH_BLOCK_START) == 1 and user.count(ma.RESEARCH_BLOCK_END) == 1
    assert user.endswith(f"- {ma.DATA_ONLY_GUARD}")
    by_title = {m["title"]: m for m in body["output"]["menus"]}
    # 검색 글을 보고 모델이 적은 주소는 그대로, 없는 메뉴는 검색 페이지 링크
    assert by_title["미나리무침"]["recipe_url"] == f"{R}5"
    assert by_title["미나리전"]["recipe_url"].startswith(SEARCH_PAGE)
    assert body["trace"]["links"] == {
        "searched": 0, "cached": 0, "attached": 0, "skipped_quota": 0,
    }


# ---------------------------------------------------------------------------
# 메뉴를 만드는 경로는 그래프 하나뿐이다
# ---------------------------------------------------------------------------


def test_every_live_entry_point_goes_through_the_graph(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    from types import SimpleNamespace

    import app.worker as worker_module

    seen: list[dict[str, Any]] = []
    graph = inspect.getsource(ma.run_menu_graph)

    def fake_graph(**kwargs: Any) -> MenuRecommendationAgentOutput:
        seen.append(kwargs)
        return MenuRecommendationAgentOutput(menus=[_menu("계란말이")])

    monkeypatch.setattr(ma, "run_menu_graph", fake_graph)
    monkeypatch.setattr(settings, "ai_menu_mode", "live")
    # 이 서버의 API: 설정 값(fast·deepagents)과 상관없이 같은 그래프
    for pipeline in ("fast", "deepagents", "anything"):
        monkeypatch.setattr(settings, "ai_menu_pipeline", pipeline)
        output, _ = ma.generate_menu_recommendation(
            household=SimpleNamespace(), active_items=[], request=MenuRecommendationRequest()
        )
        assert [m.title for m in output.menus] == ["계란말이"]
    assert len(seen) == 3
    # 워커
    source = inspect.getsource(worker_module.run_deepagents)
    assert "menu_agent.run_menu_graph(" in source and "rust_finishes=True" in source

    # 합성 호출(LLM 으로 메뉴를 만드는 함수)은 그래프의 생성 콜러블 안에서만 부른다
    module = inspect.getsource(ma)
    for call in ("_synthesize_on_bucket(", "synthesize_with_routing("):
        uses = module.count(call) - module.count(f"def {call}")
        assert uses == graph.count(call) == 1, call
    # 그 콜러블은 그래프(후보 → 생성 → 검증 → 정책 → 정렬·채우기 → 이유 줄 → 링크)에만 넘긴다
    assert graph.count("generate_for_tier=generate_for_tier") == 1
    assert mg.GRAPH_NODES == (
        "prioritize_inventory", "build_context", "candidate_dishes", "route_decision", "generate",
        "verify_and_match", "policy_filter", "rerank", "explain", "attach_links",
    )
    # 그래프 밖에서 메뉴를 만들던 옛 경로는 없다
    for gone in ("_run_fast_structured_pipeline", "build_menu_supervisor", "_LazySupervisor",
                 "_run_live_langgraph_deepagent", "ask_decision_model"):
        assert not hasattr(ma, gone), gone
    assert not hasattr(mg, "TIER_DEEP")
