"""Phase 250: 실제 요리 목록(`dish_catalog.json`).

Rust `server/src/ai/dish_catalog.rs` 와 같은 규칙이다.

Phase 249 까지는 "실제로 있는 요리인지"를 모델에 맡겼다(재료 두 개짜리 지어낸 이름은 통과).
여기서는 흔한 가정식 목록을 두고, 모델이 이름을 짓는 대신 목록에서 **고르게** 한다.

- `dish_catalog.json`: `server/src/ai/dish_catalog.json` 과 글자 하나까지 같아야 한다
  (서버 테스트 `dish_catalog_files_are_identical`, 워커 테스트 같은 이름).
- `catalog()`: 처음 쓸 때 한 번 읽는다.
- `in_catalog(title)`: 메뉴 제목이 목록의 요리인지(바탕 요리 이름, 아니면 None).
- `candidates_block(candidates)`: 생성 프롬프트의 후보 구역 한 줄(Phase 256: 규칙 줄과 따로,
  재고 바로 뒤에 놓는다. 규칙 문장은 `CANDIDATE_PROMPT_RULE`).

후보를 고르는 함수(`dish_candidates`)는 그래프 노드와 함께 `menu_graph.py` 에 있다.
순수 함수만 둔다(LangChain/LangGraph import 없음).
"""

from __future__ import annotations

import copy
import json
import logging
from collections.abc import Mapping, Sequence
from dataclasses import dataclass
from functools import lru_cache
from pathlib import Path
from types import MappingProxyType
from typing import Any

from app.services import ingredient_match as im

logger = logging.getLogger(__name__)

CATALOG_PATH = Path(__file__).with_name("dish_catalog.json")

# Phase 250: 프롬프트에 붙이는 문장(Rust `dish_catalog.rs` 의 같은 이름 상수와 글자 하나까지 같다)
# Phase 256: 후보는 규칙 줄이 아니라 재고 바로 뒤의 독립 구역이다. 이 규칙은 "후보에서 고른다"만
# 말하고, 후보 밖 요리는 조건에 맞는 후보가 2개보다 적을 때만 허용한다.
CANDIDATE_PROMPT_RULE = (
    "- 메뉴는 '실제 요리 후보'에서 고르세요. 요청 조건(원하는 스타일·못 먹는 재료·조리 시간)에 "
    "맞는 후보가 2개보다 적을 때만 후보 밖에서 누구나 아는 흔한 요리를 그 평범한 이름으로 "
    "보충합니다."
)
# Phase 267: 후보만 고르게 하는 요청(`candidates_only`)의 같은 규칙 — 후보 밖에서 보충한다는 말이
# 없다(그 말이 지어낸 요리의 빌미였다). 모자라면 서버가 후보로 채운다.
CANDIDATE_PROMPT_RULE_STRICT = "- 메뉴는 '실제 요리 후보'에서만 고르세요."
# Phase 267: 후보 줄에 조리 시간과 가진 부재료도 적는다(모델이 그럴듯한 재료를 적게)
CANDIDATE_BLOCK_HEAD = (
    "실제 요리 후보(냉장고 재료와 맞는 흔한 요리. [ ] 안은 조리 시간, 괄호 안은 가진 주재료, "
    "'부재료:' 뒤는 가진 부재료, '+' 뒤는 사야 하는 재료): "
)
# Phase 256: 사야 하는 재료가 있는 후보가 없을 때의 머리말('+' 설명 없음)
CANDIDATE_BLOCK_HEAD_OWNED_ONLY = (
    "실제 요리 후보(냉장고 재료와 맞는 흔한 요리. [ ] 안은 조리 시간, 괄호 안은 가진 주재료, "
    "'부재료:' 뒤는 가진 부재료): "
)
# Phase 267: 후보 줄의 조각 — `제목[20분](주재료 | 부재료: 달걀·대파)`
CANDIDATE_MINUTES_UNIT = "분"
CANDIDATE_OPTIONAL_HEAD = " | 부재료: "
# 후보 줄(머리말 포함)의 최대 글자 수 — 넘으면 뒤쪽 후보부터 뺀다
CANDIDATE_BLOCK_MAX_CHARS = 900

# Phase 257: 후보 가운데 하나를 고르는 칸(Rust `dish_catalog.rs` 의 같은 이름 상수와 글자 하나까지
# 같다). 프롬프트에 보인 후보가 `CATALOG_CHOICE_MIN` 개 이상일 때만 요청마다 만드는 응답 형식의
# 메뉴 맨 앞에 `catalog_title`(enum: 보인 후보 제목 + `CATALOG_NOT_IN_LIST`)을 넣는다.
CATALOG_TITLE_FIELD = "catalog_title"
CATALOG_NOT_IN_LIST = "후보에 없음"
CATALOG_CHOICE_MIN = 3
# 응답 형식에서 이 칸에 붙이는 설명(고정 문장 — 사용자 글·냉장고 품목 이름은 넣지 않는다)
CATALOG_TITLE_DESCRIPTION = (
    "'실제 요리 후보'에서 고른 요리의 이름. 후보 밖에서 보충한 메뉴만 '후보에 없음'."
)
# 이 칸이 응답 형식에 있을 때만 규칙 줄에 넣는다(후보 규칙 바로 뒤)
CATALOG_CHOICE_PROMPT_RULE = (
    "- 각 메뉴의 catalog_title에는 고른 후보의 이름을 그대로 넣고, 후보 밖에서 보충한 메뉴만 "
    '"후보에 없음"으로 둡니다.'
)
# Phase 267: 후보만 고르게 하는 요청(`candidates_only`) — 응답 형식의 `catalog_title` 에
# `후보에 없음` 값이 없고, 설명·규칙 줄에도 그 말이 없다
CATALOG_TITLE_DESCRIPTION_STRICT = "'실제 요리 후보'에서 고른 요리의 이름."
CATALOG_CHOICE_PROMPT_RULE_STRICT = (
    "- 각 메뉴의 catalog_title에는 고른 후보의 이름을 그대로 넣습니다."
)
# Phase 267: 후보만 고르게 하는 데 필요한 보인 후보 수
CANDIDATES_ONLY_MIN = 4
# Phase 267: 실제 요리 목록의 후보로 모자란 자리만 채웠을 때의 안내 문구
# (Rust `CATALOG_PARTIAL_FILL_NOTICE`)
CATALOG_PARTIAL_FILL_NOTICE = (
    "알맞은 요리가 부족해, 냉장고 재료로 만들 수 있는 요리를 하나 더 골랐어요."
)


def candidates_only(
    candidates: Sequence[Mapping[str, Any]],
    *,
    style_preference: Any = None,
    has_avoid: bool = False,
    max_cook_minutes: Any = None,
    has_selected: bool = False,
) -> bool:
    """Phase 267 (Rust `candidates_only`): 후보 밖에서 보충하라는 말을 프롬프트·응답 형식에서 모두
    빼는 요청인지 — 프롬프트에 보인 후보가 `CANDIDATES_ONLY_MIN` 개 이상이고, 원하는 스타일·못 먹는
    재료(가구 저장 + 요청)·조리 시간·사용자가 고른 재료가 모두 없다. 조건이 있으면 후보가 조건에
    맞지 않을 수 있어 전과 같이 보충을 허용한다."""
    if isinstance(style_preference, str) and style_preference.strip():
        return False
    if has_avoid or has_selected or max_cook_minutes is not None:
        return False
    return len(prompt_candidate_titles(candidates)) >= CANDIDATES_ONLY_MIN


@dataclass(frozen=True)
class Dish:
    title: str
    type: str
    main: tuple[str, ...]
    optional: tuple[str, ...]
    minutes: int
    tags: tuple[str, ...]
    aliases: tuple[str, ...]
    # 거의 같은 요리 묶음(`된장국`·`된장찌개`·`두부찌개`) — 후보에는 묶음마다 하나만. 없으면 None
    family: str | None
    # 정규화한 제목(`menu_graph.normalize_title` 과 같은 키)
    key: str
    # Phase 267: 품목 이름에 이 말이 들어 있으면 이 요리의 주재료로 보지 않는다(불고기 ✗ 다짐육)
    cut_not: tuple[str, ...] = ()
    # Phase 267: 점수가 같으면 이 말이 들어간 품목을 먼저 맞춘다(불고기 ← 불고기용)
    cut_prefer: tuple[str, ...] = ()
    # Phase 267: 고기·생선 주재료(`protein`)로 맞추는 품목 이름에 이 말 가운데 하나가 있어야 한다
    # (동그랑땡·떡갈비 ← 다짐육 — 통삼겹·앞다리살은 아니다)
    cut_need: tuple[str, ...] = ()


@dataclass(frozen=True)
class StyleKeyword:
    """Phase 267 (Rust `StyleKeyword`): 원하는 스타일 글의 낱말 → 그 스타일에 맞는 요리.
    `words` 가운데 하나가 글(공백을 뺀 소문자)에 들어 있고 `unless` 는 하나도 없으면 이 줄이 켜진다.
    요리는 `types`(종류)·`tags`·`title`(제목에 든 말)·`main`(주재료)·`max_minutes`(조리 시간 이하)
    가운데 하나라도 맞고 `not_tags` 의 태그가 없으면 맞는다(조건이 `not_tags` 뿐이면 그 태그가
    없는 요리 모두)."""

    words: tuple[str, ...]
    unless: tuple[str, ...] = ()
    types: tuple[str, ...] = ()
    tags: tuple[str, ...] = ()
    title: tuple[str, ...] = ()
    main: tuple[str, ...] = ()
    max_minutes: int | None = None
    not_tags: tuple[str, ...] = ()


@dataclass(frozen=True)
class DishCatalog:
    dishes: tuple[Dish, ...]
    # 정규화한 제목·다른 이름 → `dishes` 위치
    by_key: Mapping[str, int]
    # 긴 키부터(같으면 가나다순) — 붙여 쓴 제목에서 바탕 요리를 찾는 순서
    keys_by_length: tuple[tuple[str, int], ...]
    # 일반 요청에서는 집에 있다고 보는 재료(`밥`). 냉장고 재료 전용에서는 실제로 있어야 한다.
    assumed_staples: frozenset[str]
    # 재료 이름 → 냉장고 품목과 맞출 때 함께 써 보는 다른 이름
    alternatives: Mapping[str, tuple[str, ...]]
    # 재료 이름 → 이 말이 들어간 냉장고 품목은 그 재료로 보지 않는다(`돼지고기` ✗ `갈비`,
    # `새우` ✗ `건새우`, `토마토` ✗ `소스`)
    not_match: Mapping[str, tuple[str, ...]]
    # 제목 앞에 붙어도 같은 요리로 보는 꾸밈말(`매콤`·`얼큰`·`간단`)
    title_modifiers: frozenset[str]
    # 목록에 쓴 재료 이름 전체(오타 확인용)
    ingredients: tuple[str, ...]
    # Phase 267: 묶음 이름 → 후보에 넣는 최대 수(없으면 1)
    family_max: Mapping[str, int] = MappingProxyType({})
    # Phase 267: 고기·생선·해산물 재료(첫 주재료가 이 재료면 후보 점수를 더한다)
    protein: frozenset[str] = frozenset()
    # Phase 267: (품목 이름에 들어 있는 말, 요리 위치) — 익히기만 하면 되는 제품
    prepared: tuple[tuple[str, int], ...] = ()
    prepared_words: tuple[str, ...] = ()
    prepared_not: tuple[str, ...] = ()
    # Phase 267: 품목 이름이 이 말로 끝나면 제품이 아니다(`불고기 양념`), 제품 낱말 바로 뒤에 이
    # 말이 오면 그 제품이 아니다(`떡갈비맛 소시지`)
    prepared_not_suffixes: tuple[str, ...] = ()
    prepared_not_after: tuple[str, ...] = ()
    made_prefixes: tuple[str, ...] = ()
    # Phase 267: 이름만 둔 실제 요리(정규화한 제목) — 원래 이름은 `known_dishes`
    known_keys: frozenset[str] = frozenset()
    known_dishes: tuple[str, ...] = ()
    # Phase 267: 어느 요리에 더 넣어도 같은 요리로 보는 재료 낱말 → 그렇게 보는 요리 종류(`type`)
    # (`치즈` 라면·`김치` 칼국수 — `치즈` 미역국은 아니다)
    variant_addins: Mapping[str, frozenset[str]] = MappingProxyType({})
    # Phase 267: 붙여 쓴 제목에서 하나를 빼거나 옮겨 보는 재료 낱말 — 목록의 재료 이름·다른 이름·
    # `variant_addins` 의 낱말. 한 글자 낱말은 재료 이름(`무`·`김`·`굴`)과 `variant_addins` 만.
    # 긴 낱말부터(같으면 글자순).
    variant_words: tuple[str, ...] = ()
    # Phase 267: 원하는 스타일 글의 낱말 → 그 스타일에 맞는 요리(후보 점수에 더한다)
    style_keywords: tuple[StyleKeyword, ...] = ()
    # Phase 267: 스타일 글에 이 말이 있으면(빼고·말고·싫) 어느 줄도 켜지 않는다
    style_negations: tuple[str, ...] = ()


def load_catalog_json() -> dict[str, Any]:
    """Raw parsed `dish_catalog.json`."""
    return json.loads(CATALOG_PATH.read_text(encoding="utf-8"))


@lru_cache(maxsize=1)
def catalog() -> DishCatalog:
    """실제 요리 목록(처음 쓸 때 한 번 읽는다)."""
    raw = load_catalog_json()
    dishes = tuple(
        Dish(
            title=d["title"],
            type=d["type"],
            main=tuple(d["main"]),
            optional=tuple(d.get("optional") or ()),
            minutes=int(d["minutes"]),
            tags=tuple(d.get("tags") or ()),
            aliases=tuple(d.get("aliases") or ()),
            family=d.get("family") or None,
            key=im._title_key(d["title"]),
            cut_not=tuple(d.get("cut_not") or ()),
            cut_prefer=tuple(d.get("cut_prefer") or ()),
            cut_need=tuple(d.get("cut_need") or ()),
        )
        for d in raw["dishes"]
    )
    by_key: dict[str, int] = {}
    for index, dish in enumerate(dishes):
        for name in (dish.title, *dish.aliases):
            by_key.setdefault(im._title_key(name), index)
    # Phase 267
    addins = {str(word): frozenset(types) for word, types in raw.get("variant_addins") or ()}
    ingredients = tuple(raw.get("ingredients") or ())
    words = {*ingredients, *addins}
    for _name, alts in raw.get("alternatives") or ():
        words.update(alt for alt in alts if len(alt) >= 2)
    return DishCatalog(
        dishes=dishes,
        by_key=by_key,
        keys_by_length=tuple(sorted(by_key.items(), key=lambda kv: (-len(kv[0]), kv[0]))),
        assumed_staples=frozenset(raw.get("assumed_staples") or ()),
        alternatives={name: tuple(alts) for name, alts in raw.get("alternatives") or ()},
        not_match={name: tuple(words) for name, words in raw.get("not_match") or ()},
        title_modifiers=frozenset(raw.get("title_modifiers") or ()),
        ingredients=ingredients,
        # Phase 267
        family_max={name: int(limit) for name, limit in raw.get("family_max") or ()},
        protein=frozenset(raw.get("protein") or ()),
        prepared=tuple(
            (str(word), by_key[im._title_key(title)]) for word, title in raw.get("prepared") or ()
        ),
        prepared_words=tuple(raw.get("prepared_words") or ()),
        prepared_not=tuple(raw.get("prepared_not") or ()),
        prepared_not_suffixes=tuple(raw.get("prepared_not_suffixes") or ()),
        prepared_not_after=tuple(raw.get("prepared_not_after") or ()),
        made_prefixes=tuple(raw.get("made_prefixes") or ()),
        known_keys=frozenset(im._title_key(t) for t in raw.get("known_dishes") or ()),
        known_dishes=tuple(raw.get("known_dishes") or ()),
        variant_addins=addins,
        variant_words=tuple(sorted(words, key=lambda w: (-len(w), w))),
        style_negations=tuple(raw.get("style_negations") or ()),
        style_keywords=tuple(
            StyleKeyword(
                words=tuple(e.get("words") or ()),
                unless=tuple(e.get("unless") or ()),
                types=tuple(e.get("types") or ()),
                tags=tuple(e.get("tags") or ()),
                title=tuple(e.get("title") or ()),
                main=tuple(e.get("main") or ()),
                max_minutes=e.get("max_minutes"),
                not_tags=tuple(e.get("not_tags") or ()),
            )
            for e in raw.get("style_keywords") or ()
        ),
    )


def family_limit(family: str | None) -> int:
    """Phase 267 (Rust `family_limit`): 그 묶음에서 후보에 넣는 최대 수(`family_max`, 없으면 1)."""
    if family is None:
        return 1
    return max(1, int(catalog().family_max.get(family, 1)))


def style_entries(style_preference: Any) -> tuple[StyleKeyword, ...]:
    """Phase 267 (Rust `style_entries`): 원하는 스타일 글에서 켜진 `style_keywords` 줄(표의 순서).
    글은 소문자로 바꾸고 공백을 모두 뺀 뒤 낱말이 들어 있는지만 본다(글 자체는 어디에도 싣지
    않는다). 글이 없거나 맞는 낱말이 없으면 빈 목록. 글에 `style_negations`(빼고·말고·싫)의 말이
    있으면 무엇을 빼 달라는 글일 수 있어 빈 목록이다(점수를 더하지 않을 뿐, 글은 모델이 읽는다)."""
    if not isinstance(style_preference, str):
        return ()
    text = "".join(style_preference.lower().split())
    if not text or any(w in text for w in catalog().style_negations):
        return ()
    return tuple(
        entry
        for entry in catalog().style_keywords
        if any(w in text for w in entry.words) and not any(w in text for w in entry.unless)
    )


def style_matches(entry: StyleKeyword, dish: Dish) -> bool:
    """Phase 267 (Rust `style_matches`): 요리가 그 스타일 줄에 맞는지(`StyleKeyword` 설명)."""
    if any(tag in dish.tags for tag in entry.not_tags):
        return False
    conditions = bool(
        entry.types or entry.tags or entry.title or entry.main or entry.max_minutes is not None
    )
    if not conditions:
        return bool(entry.not_tags)
    return (
        dish.type in entry.types
        or any(tag in dish.tags for tag in entry.tags)
        or any(word in dish.title for word in entry.title)
        or any(m in entry.main for m in dish.main)
        or (entry.max_minutes is not None and dish.minutes <= entry.max_minutes)
    )


def style_match_count(entries: Sequence[StyleKeyword], dish: Dish) -> int:
    """Phase 267 (Rust `style_match_count`): 켜진 스타일 줄 가운데 그 요리가 맞는 줄의 수."""
    return sum(1 for entry in entries if style_matches(entry, dish))


def prepared_dish_index(name: str | None) -> int | None:
    """Phase 267 (Rust `prepared_dish_index`): 냉장고 품목이 익히기만 하면 되는 제품이면 그 요리의
    위치, 아니면 None. 품목 이름에서 글자·숫자만 남긴 말(`_title_key`)에 (가) `prepared` 의 말이
    들어 있거나(`양념 불고기` → 불고기, `떡갈비`), (나) `prepared_words`(밀키트)가 들어 있고 그
    말을 뺀 나머지가 요리 제목·다른 이름과 같으면(`닭갈비 밀키트` → 닭갈비) 그 요리다.
    `prepared_not`(소스·가루·과자·라면·만두·볶음밥·버거·피자)이 들어간 품목, `prepared_not_suffixes`
    (양념)로 끝나는 품목(`불고기 양념` — `양념 불고기` 는 제품)은 아니다. 제품 낱말 바로 뒤에
    `prepared_not_after`(맛)가 오면 그 낱말은 건너뛴다(`떡갈비맛 소시지`)."""
    cat = catalog()
    key = im._title_key(name or "")
    if (
        not key
        or any(w in key for w in cat.prepared_not)
        or any(key.endswith(w) for w in cat.prepared_not_suffixes)
    ):
        return None
    for word, index in cat.prepared:
        start = key.find(word)
        if start < 0:
            continue
        tail = key[start + len(word) :]
        if any(tail.startswith(w) for w in cat.prepared_not_after):
            continue
        return index
    for word in cat.prepared_words:
        if word in key:
            index = cat.by_key.get(key.replace(word, ""))
            if index is not None:
                return index
    return None


def made_prefixed(name: str | None) -> bool:
    """Phase 267 (Rust `made_prefixed`): 품목 이름이 `made_prefixes`(남은·먹다남은)로 시작하고 그
    뒤의 이름이 요리 제목·다른 이름과 같은지(`남은 카레`·`남은 불고기`) — 이미 만든 요리라 다른
    요리의 날재료로 맞추지 않는다(`남은 치킨`·`남은 밥` 은 요리 제목이 아니라 재료로 쓴다)."""
    cat = catalog()
    key = im._title_key(name or "")
    return any(
        key.startswith(prefix) and len(key) > len(prefix) and key[len(prefix) :] in cat.by_key
        for prefix in cat.made_prefixes
    )


def made_dish_index(name: str | None) -> int | None:
    """Phase 267 (Rust `made_dish_index`): 냉장고 품목 이름이 요리 제목·다른 이름과 같으면(앞의
    `made_prefixes` — `남은` — 는 떼고 본다) 그 요리의 위치. 이미 만들어 둔 요리(`계란말이`·
    `된장찌개`)라 같은 요리를 후보로 권하지 않는 데 쓴다."""
    cat = catalog()
    key = im._title_key(name or "")
    if not key:
        return None
    for prefix in cat.made_prefixes:
        if key.startswith(prefix) and len(key) > len(prefix):
            key = key[len(prefix) :]
            break
    return cat.by_key.get(key)


def ingredient_names(name: str) -> tuple[str, ...]:
    """목록의 재료 이름과, 냉장고 품목과 맞출 때 함께 써 보는 다른 이름(`스파게티면` → `파스타`)."""
    return (name, *catalog().alternatives.get(name, ()))


def _prefix_ok(dish: Dish, word: str) -> bool:
    """제목에서 바탕 요리 앞에 붙은 낱말이 그 요리를 바꾸지 않는지: 꾸밈말(`매콤`), 기본 양념
    (`간장`), 그 요리의 주재료·부재료(`돼지고기` 김치찌개, `삼겹살` 김치찌개)."""
    if not word:
        return False
    if word in catalog().title_modifiers or word in im.rules().pantry_aliases:
        return True
    return any(
        im.match_score(name, word) is not None
        for ingredient in (*dish.main, *dish.optional)
        for name in ingredient_names(ingredient)
    )


# Phase 251: 꾸밈 낱말을 넓게 볼 때(`in_catalog` 둘째 바퀴) 바탕 요리 앞에 붙을 수 있는 낱말 수
IN_CATALOG_VARIANT_MAX_WORDS = 3
# Phase 267: 가운데 낀 낱말을 빼고 보는(`in_catalog` 셋째 단계) 제목의 낱말 수
IN_CATALOG_MIDDLE_MIN_WORDS = 3
IN_CATALOG_MIDDLE_MAX_WORDS = 6
# Phase 267: 자리를 옮겨 보는(`in_catalog` 마지막 단계) 재료 낱말의 최소 글자 수
IN_CATALOG_MOVE_MIN_CHARS = 2


def _dish_uses(dish: Dish, word: str) -> bool:
    """낱말이 그 요리의 주재료·부재료(와 `alternatives`)에 맞는지."""
    return any(
        im.match_score(name, word) is not None
        for ingredient in (*dish.main, *dish.optional)
        for name in ingredient_names(ingredient)
    )


def _addin_ok(dish: Dish, word: str) -> bool:
    """Phase 267 (Rust `addin_ok`): 낱말이 그 요리 종류에 더 넣어도 같은 요리로 보는 재료인지
    (`variant_addins`: `치즈` 라면·`김치` 칼국수·`콩나물` 라면)."""
    types = catalog().variant_addins.get(word)
    return types is not None and dish.type in types


def _variant_prefix_ok(dish: Dish, word: str) -> bool:
    """Phase 251 (Rust `variant_prefix_ok`): `_prefix_ok` 를 넓힌 것 — 그 요리의 주재료·부재료가
    아니어도, **같은 요리의 다른 종류**(제목이 그 요리 이름으로 끝나는 목록의 요리: 볶음밥 ←
    김치볶음밥·참치볶음밥, 또는 같은 묶음 `family`: 된장국 ← 된장찌개)에 쓰는 재료면 된다.
    그대로 먹는 재료(과일·간식·음료)는 안 된다. 목록의 다른 요리에만 쓰는 재료(`토마토`
    된장국, `치즈` 미역국)는 여전히 안 된다."""
    if _prefix_ok(dish, word):
        return True
    if not word or im.is_eat_as_is(word):
        return False
    # Phase 267: 묶음은 "거의 같은 요리"(후보에 하나만 넣는 묶음)일 때만 본다 — 계란 요리처럼
    # 여러 개를 넣는 묶음(`family_max` > 1)은 서로 다른 요리다
    shares_family = dish.family is not None and family_limit(dish.family) == 1
    return any(
        _dish_uses(other, word)
        for other in catalog().dishes
        if other is not dish
        and (other.key.endswith(dish.key) or (shares_family and other.family == dish.family))
    )


def in_catalog(title: str | None) -> str | None:
    """Phase 250 (Rust `in_catalog`): 메뉴 제목이 목록의 요리면 그 바탕 요리 이름, 아니면 None.

    제목 낱말(`ingredient_match.title_tokens`)을 앞에서부터 k개 떼고 남은 낱말을 붙인 말이
    (가) 목록의 제목·다른 이름과 같거나, (나) 목록의 제목·다른 이름으로 끝나고 그 앞에 붙은 말이
    첫 낱말 안에 있으며(`삼겹살김치찌개`) 허용되면 그 요리다. 뗀 낱말은 모두 허용되는
    낱말이어야 한다 — 꾸밈말, 기본 양념, **그 요리의** 주재료·부재료
    (`참치 두부 김치찌개` → 김치찌개). 그 요리에 넣지 않는 재료를
    앞에 붙인 제목(`미나리 순두부 달걀찜`)은 목록의 요리가 아니다. k 는 작은 것부터, (가)를
    (나)보다 먼저, (나)는 긴 이름부터 본다.

    Phase 251: 위에서 찾지 못하면 한 바퀴 더 돈다 — 앞에 붙은 낱말(붙여 쓴 말 포함
    `IN_CATALOG_VARIANT_MAX_WORDS`개까지)이 같은 요리의 다른 종류에 쓰는 재료여도 된다
    (`_variant_prefix_ok`: `김치 참치 계란 볶음밥` → 볶음밥, `바지락 애호박 두부 된장국` →
    된장국). 뗀 낱말에 그대로 먹는 재료가 있으면 목록의 요리가 아니다."""
    cat = catalog()
    tokens = im.title_tokens(title)
    for wide in (False, True):
        ok = _variant_prefix_ok if wide else _prefix_ok
        for k in range(len(tokens)):
            rest = "".join(tokens[k:])
            prefix = tokens[:k]
            # Phase 251: 넓게 볼 때는 뗀 낱말이 너무 많거나 그대로 먹는 재료면 그만둔다
            if wide and k and (k > IN_CATALOG_VARIANT_MAX_WORDS or im.is_eat_as_is(tokens[k - 1])):
                break
            index = cat.by_key.get(rest)
            if index is not None and all(ok(cat.dishes[index], p) for p in prefix):
                return cat.dishes[index].title
            # 붙여 쓴 말도 낱말 하나로 센다
            if wide and k >= IN_CATALOG_VARIANT_MAX_WORDS:
                continue
            for key, idx in cat.keys_by_length:
                glue = len(rest) - len(key)
                # 붙은 말은 첫 낱말 안에서 끝나야 한다(여러 낱말을 이어 붙여 한 재료로 보지 않는다)
                if 0 < glue < len(tokens[k]) and rest.endswith(key):
                    dish = cat.dishes[idx]
                    if ok(dish, rest[:glue]) and all(ok(dish, p) for p in prefix):
                        return dish.title
    # Phase 267: 가운데 낀 낱말 하나(`참치 김치 두부 찌개` → 참치김치찌개) — 첫 낱말과 마지막
    # 낱말이 아닌 낱말 하나를 뺀 나머지를 붙인 말이 목록의 제목·다른 이름과 같고, 뺀 낱말이 **그
    # 요리의** 꾸밈말·기본 양념·주재료·부재료(`_prefix_ok`)면 그 요리다. 둘 이상은 빼지 않는다
    # (`느타리버섯 당근 양파 볶음` 은 여전히 재료 나열이다). 앞에서부터 뗀 경우는 위에서 이미 봤다.
    count = len(tokens)
    if IN_CATALOG_MIDDLE_MIN_WORDS <= count <= IN_CATALOG_MIDDLE_MAX_WORDS:
        for removed in range(1, count - 1):
            rest = "".join(t for i, t in enumerate(tokens) if i != removed)
            index = cat.by_key.get(rest)
            if index is not None and _prefix_ok(cat.dishes[index], tokens[removed]):
                return cat.dishes[index].title
    # Phase 267: 붙여 쓴 제목에서 재료 낱말 하나(`variant_words`)를 뺀 나머지가 목록의 제목·다른
    # 이름과 같고, 뺀 낱말이 **그 요리의** 주재료·부재료이거나(`_prefix_ok`) 그 요리 종류에 더 넣는
    # 재료(`_addin_ok`)면 그 요리다 — `김치치즈전` → 김치전, `고등어무조림` → 고등어조림,
    # `콩나물라면` → 라면. 그대로 먹는 재료는 빼 보지 않는다. 긴 낱말부터, 앞자리부터 본다.
    key = "".join(tokens)
    if not key:
        return None
    for word in cat.variant_words:
        start = key.find(word)
        while start >= 0:
            index = cat.by_key.get(key[:start] + key[start + len(word) :])
            if index is not None and not im.is_eat_as_is(word):
                dish = cat.dishes[index]
                if _prefix_ok(dish, word) or _addin_ok(dish, word):
                    return dish.title
            start = key.find(word, start + 1)
    # Phase 267: 재료 낱말 하나의 자리만 다른 제목(`달걀 토마토 볶음` = 토마토달걀볶음) — 두 글자
    # 이상 재료 낱말 하나를 다른 자리로 옮긴 말이 목록의 제목·다른 이름과 같으면 그 요리다.
    for word in cat.variant_words:
        if len(word) < IN_CATALOG_MOVE_MIN_CHARS:
            break
        start = key.find(word)
        while start >= 0:
            rest = key[:start] + key[start + len(word) :]
            for pos in range(len(rest) + 1):
                if pos == start:
                    continue
                index = cat.by_key.get(rest[:pos] + word + rest[pos:])
                if index is not None:
                    return cat.dishes[index].title
            start = key.find(word, start + 1)
    return None


def known_dish(title: str | None) -> bool:
    """Phase 267 (Rust `known_dish`): 제목이 이름만 둔 실제 요리(`known_dishes`)인지 — 정규화한
    제목이 같거나, 앞의 꾸밈말(`title_modifiers`)을 뗀 나머지를 붙인 말이 같다(`얼큰한 마라탕`)."""
    cat = catalog()
    tokens = im.title_tokens(title)
    if "".join(tokens) in cat.known_keys:
        return True
    k = 0
    while k < len(tokens) - 1 and tokens[k] in cat.title_modifiers:
        k += 1
        if "".join(tokens[k:]) in cat.known_keys:
            return True
    return False


def _ingredient_word(word: str, inventory_names: Sequence[str]) -> bool:
    """Phase 267: 제목 낱말이 재료인지 — 그대로 먹는 재료이거나, 냉장고 품목과 맞거나
    (`ingredient_match.match_score`), 목록의 재료로 맞는다(`ingredient_matches`)."""
    if im.is_eat_as_is(word):
        return True
    if any(im.match_score(word, name) is not None for name in inventory_names):
        return True
    return any(ingredient_matches(ingredient, word) for ingredient in catalog().ingredients)


def foreign_prefix(title: str | None, inventory_names: Sequence[str] = ()) -> bool:
    """Phase 267 (Rust `foreign_prefix`): 제목이 목록의 요리 이름(제목·다른 이름)으로 끝나는데 그
    앞에 붙은 낱말(띄어 쓴 낱말이나 첫 낱말 안에 붙여 쓴 말) 가운데 **재료인데**(`_ingredient_word`)
    그 요리의 다른 종류에도 쓰지 않는(`_variant_prefix_ok` 가 아닌) 말이 있는지 — `토마토 된장찌개`.
    `in_catalog` 와 같은 순서로 찾은 첫 바탕 요리만 본다. 재료가 아닌 낱말(`우리집`·`스페셜`)은
    걸지 않는다."""
    cat = catalog()
    tokens = im.title_tokens(title)

    def foreign(dish: Dish, words: Sequence[str]) -> bool:
        return any(
            not _variant_prefix_ok(dish, w) and _ingredient_word(w, inventory_names)
            for w in words
        )

    for k in range(len(tokens)):
        rest = "".join(tokens[k:])
        index = cat.by_key.get(rest)
        if index is not None and k:
            return foreign(cat.dishes[index], tokens[:k])
        for key, idx in cat.keys_by_length:
            glue = len(rest) - len(key)
            if 0 < glue < len(tokens[k]) and rest.endswith(key):
                return foreign(cat.dishes[idx], [*tokens[:k], rest[:glue]])
    return False


def off_catalog_reason(
    title: str | None,
    names: Sequence[str],
    inventory_names: Sequence[str] = (),
    check_as_is: bool = True,
) -> str | None:
    """Phase 267 (Rust `off_catalog_reason`): 실제 요리 목록에 없는 제목(`in_catalog` 가 None)에만
    거는 검사 — 사유 코드 또는 None. `names` 는 그 메뉴의 재료 이름(`unreal_check_names`),
    `inventory_names` 는 냉장고 품목 이름(양념 분류 제외).

    - 이름만 둔 실제 요리(`known_dish`: 마라탕·닭한마리)와 `title_allow` 의 요리(과일샐러드·
      파인애플볶음밥)는 걸지 않는다.
    - `as_is`: 제목 낱말에 그대로 먹는 재료가 있다(요리 낱말이 없어도 — `샤인머스켓 샐러드`).
      `title_allow` 는 통과, `check_as_is=False`(사용자가 그런 재료를 직접 고름)면 보지 않는다.
    - `ingredient_pair`: 제목이 요리 꼴이고(`has_dish_form`) 제목에 나열된 재료가
      `INGREDIENT_PAIR_MIN` 개 이상이다 — 메뉴의 재료와 냉장고 품목 이름으로 세고, 한 글자 이름
      (`김`)도 냉장고 품목 이름과 같으면 센다(`크림치즈 김말이`·`미나리 순두부찜`).
    - `foreign_prefix`: 목록의 요리 앞에 그 요리에 넣지 않는 재료를 붙였다(`토마토 된장찌개`)."""
    if not im._title_key(title or "") or known_dish(title) or im.title_allowed(title):
        return None
    if check_as_is and im.title_has_as_is_token(title):
        return im.UNREAL_AS_IS
    every = [*names, *inventory_names]
    if not check_as_is:
        # 사용자가 그대로 먹는 재료를 직접 골랐으면 그 재료는 나열된 재료로 세지 않는다(그 재료를
        # 쓰는 메뉴를 막지 않는다 — Phase 249 의 C1 면제와 같은 뜻)
        every = [name for name in every if not im.is_eat_as_is(name)]
    skip: list[str] = []
    for name in every:
        nn = im.normalize(name)
        skip.append(nn.full)
        skip.extend(nn.tokens)
    single = [im.normalize(name).full for name in inventory_names]
    if (
        im.has_dish_form(im.title_tokens(title), skip)
        and im.title_ingredient_count(title, every, single) >= im.INGREDIENT_PAIR_MIN
    ):
        return im.UNREAL_INGREDIENT_PAIR
    if foreign_prefix(title, inventory_names):
        return im.UNREAL_FOREIGN_PREFIX
    return None


def snap_title(title: str | None) -> str | None:
    """Phase 256 (Rust `snap_title`): 메뉴 제목이 목록의 요리 제목과 띄어쓰기만 다르면 목록의 제목,
    아니면 None(그대로 둔다). `돼지고기 김치찌개` → `돼지고기김치찌개`.

    정규화한 제목이 목록의 키와 같고, 공백을 모두 뺀 글자가 그 요리의 **제목**(공백을 뺀 것)과 같을
    때만 바꾼다. 다른 이름(`aliases`)·꾸밈말이나 재료를 앞에 붙인 제목(`in_catalog` 의 나머지 경우)·
    괄호 글이 붙은 제목은 바꾸지 않는다 — 모델이 쓴 말을 지우지 않는다. 기록·반응 조회는 정규화한
    제목으로 하므로 이렇게 바꿔도 같은 메뉴로 찾는다."""
    if not title:
        return None
    cat = catalog()
    index = cat.by_key.get(im._title_key(title))
    if index is None:
        return None
    canonical = cat.dishes[index].title
    if canonical == title or "".join(canonical.split()) != "".join(title.split()):
        return None
    return canonical


def snap_title_or_none(title: str | None) -> str | None:
    """`snap_title` 과 같지만, 목록을 읽지 못해도 요청을 실패시키지 않는다(제목 그대로)."""
    try:
        return snap_title(title)
    except Exception as exc:  # noqa: BLE001 - 목록 문제로 추천 전체가 실패하면 안 된다
        logger.warning("dish catalog unavailable (%s); title kept", type(exc).__name__)
        return None


def in_catalog_or_none(title: str | None) -> str | None:
    """`in_catalog` 와 같지만, 목록을 읽지 못해도(파일 손상 등) 요청을 실패시키지 않는다 —
    "목록에 없는 요리"로 보고 넘어간다(재료 나열 검사 면제·정렬·실행 요약에서 쓴다)."""
    try:
        return in_catalog(title)
    except Exception as exc:  # noqa: BLE001 - 목록 문제로 추천 전체가 실패하면 안 된다
        # 메뉴 이름(가구 재고 기반)은 로그에 남기지 않는다
        logger.warning("dish catalog unavailable (%s); treated as off-catalog", type(exc).__name__)
        return None


def vetoed(ingredient: str, name: str, normalized: str) -> bool:
    """Phase 250 (Rust `vetoed`): 냉장고 품목(`name`, 정규화한 이름 `normalized`)에 그 재료의
    제외 낱말(`not_match`)이 들어 있으면 True — 그 품목은 이 재료로 맞추지 않는다.
    Phase 267: `=` 로 시작하는 낱말은 품목의 정규화한 이름(이나 이름)이 그 뒤의 말과 **같을** 때만
    건다(`중화면` ✗ `짜장면` — `짜장면사리` 는 맞는다)."""
    for w in catalog().not_match.get(ingredient, ()):
        if w.startswith("="):
            if normalized == w[1:] or name == w[1:]:
                return True
        elif w in name or w in normalized:
            return True
    return False


def ingredient_matches(ingredient: str, name: str) -> bool:
    """Phase 250 (Rust `ingredient_matches`): 냉장고 품목 이름이 목록의 재료로 맞는지 —
    제외 낱말(`vetoed`)에 걸리지 않고, 재료 이름이나 다른 이름(`ingredient_names`) 가운데 하나가
    `ingredient_match.match_score` 로 맞는다. `menu_graph.dish_candidates` 의 2단계와 같은 규칙
    (공유 표 `ingredient_matches`)."""
    if vetoed(ingredient, name, im.normalize(name).full):
        return False
    return any(im.match_score(n, name) is not None for n in ingredient_names(ingredient))


def _shown_candidates(
    candidates: Sequence[Mapping[str, Any]],
) -> tuple[list[str], list[str], bool]:
    """Phase 257: 후보 구역에 실제로 실리는 후보 — (`제목(재료)` 조각, 제목, 사야 하는 재료가 있는
    후보가 있는지). `CANDIDATE_BLOCK_MAX_CHARS` 를 넘으면 뒤쪽 후보부터 뺀다."""
    # Phase 267: 먼저 가진 부재료까지 적어 보고, 상한을 넘으면 부재료를 모두 빼고 다시 만든다
    # (그래도 넘으면 전과 같이 뒤쪽 후보부터 뺀다)
    full = [candidate_part(cand, with_optional=True) for cand in candidates]
    if len(CANDIDATE_BLOCK_HEAD) + sum(len(p) for p in full) + 2 * max(0, len(full) - 1) <= (
        CANDIDATE_BLOCK_MAX_CHARS
    ):
        return (
            full,
            [str(c["title"]) for c in candidates],
            any(c.get("missing") for c in candidates),
        )
    parts: list[str] = []
    titles: list[str] = []
    has_missing = False
    size = len(CANDIDATE_BLOCK_HEAD)
    for cand in candidates:
        part = candidate_part(cand, with_optional=False)
        extra = len(part) + (2 if parts else 0)
        if size + extra > CANDIDATE_BLOCK_MAX_CHARS:
            break
        parts.append(part)
        titles.append(str(cand["title"]))
        has_missing = has_missing or bool(cand.get("missing"))
        size += extra
    return parts, titles, has_missing


def candidate_part(cand: Mapping[str, Any], *, with_optional: bool) -> str:
    """Phase 267 (Rust `candidate_part`): 후보 줄의 한 조각 —
    `제목[20분](주재료 +사야 하는 재료 | 부재료: 달걀·대파)`. 이름은 모두 목록의 말이다.

    가진 주재료가 집에 있다고 치는 재료(`assumed_staples`: 밥)뿐이면 그 자리에 가진 부재료의 첫
    번째를 적는다(`볶음밥(계란 | 부재료: 대파)` — `볶음밥(밥)` 은 모델에 아무것도 알려 주지
    않는다). 가진 부재료가 없으면 그대로 둔다."""
    staples = catalog().assumed_staples
    main = [str(m) for m in cand.get("main") or []]
    optional = [str(o) for o in cand.get("optional") or []]
    if main and optional and all(m in staples for m in main):
        main, optional = optional[:1], optional[1:]
    inner = "·".join(main)
    missing = "·".join(cand.get("missing") or [])
    if missing:
        inner = f"{inner} +{missing}" if inner else f"+{missing}"
    if with_optional and optional:
        inner = f"{inner}{CANDIDATE_OPTIONAL_HEAD}{'·'.join(optional)}"
    # 조리 시간이 없는 후보(옛 호출·테스트)는 그 칸을 적지 않는다
    minutes = cand.get("minutes")
    tag = f"[{minutes}{CANDIDATE_MINUTES_UNIT}]" if minutes is not None else ""
    return f"{cand['title']}{tag}({inner})"


def candidates_block(candidates: Sequence[Mapping[str, Any]]) -> str:
    """Phase 250 (Rust `candidates_block`): 후보 구역(Phase 256: 재고 뒤·할 일 문장 앞의 독립 구역,
    `menu_agent.compose_user_prompt`) 한 줄 — `제목(가진 주재료 +사야 하는 재료)` 를
    쉼표로 잇는다. 이름은 모두 목록의 말이다(냉장고 품목 이름·사용자 글은 넣지 않는다).
    `CANDIDATE_BLOCK_MAX_CHARS` 를 넘으면 뒤쪽 후보부터 뺀다. 후보가 없으면 빈 글."""
    parts, _titles, has_missing = _shown_candidates(candidates)
    if not parts:
        return ""
    # Phase 256: 사야 하는 재료가 있는 후보가 하나도 없으면(냉장고 재료 전용은 언제나) '+' 설명을
    # 뺀다
    head = CANDIDATE_BLOCK_HEAD if has_missing else CANDIDATE_BLOCK_HEAD_OWNED_ONLY
    return f"{head}{', '.join(parts)}"


def prompt_candidate_titles(candidates: Sequence[Mapping[str, Any]]) -> list[str]:
    """Phase 257 (Rust `prompt_candidate_titles`): 후보 구역에 실제로 실린 후보의 제목(실린 순서,
    같은 제목은 한 번). 모두 실제 요리 목록의 제목이다(사용자 글이 아니다)."""
    return list(dict.fromkeys(_shown_candidates(candidates)[1]))


def catalog_choice_titles(candidates: Sequence[Mapping[str, Any]]) -> list[str]:
    """Phase 257 (Rust `catalog_choice_titles`): 응답 형식의 `catalog_title` 에 넣을 후보 제목.
    프롬프트에 보인 후보가 `CATALOG_CHOICE_MIN` 개보다 적으면 빈 목록(칸을 넣지 않는다)."""
    titles = prompt_candidate_titles(candidates)
    return titles if len(titles) >= CATALOG_CHOICE_MIN else []


class CatalogTitles(list):  # type: ignore[type-arg]
    """Phase 267: 응답 형식의 `catalog_title` 에 넣는 후보 제목 목록 + 후보만 고르게 하는 요청인지
    (`strict` — 그때는 `후보에 없음` 값을 넣지 않는다). 보통 목록처럼 쓴다."""

    def __init__(self, titles: Sequence[str] = (), strict: bool = False) -> None:
        super().__init__(titles)
        self.strict = strict


def titles_strict(titles: Any) -> bool:
    """Phase 267: 후보 제목 목록에 붙은 `strict` 표시(보통 목록이면 False)."""
    return bool(getattr(titles, "strict", False))


def catalog_title_property(titles: Sequence[str], strict: bool = False) -> dict[str, Any]:
    """Phase 257: 응답 형식에 넣는 `catalog_title` 칸 — 후보 제목(보인 순서) + `후보에 없음`.
    Phase 267: `strict`(후보만 고르게 하는 요청)면 `후보에 없음` 값과 그 설명이 없다."""
    return {
        "description": CATALOG_TITLE_DESCRIPTION_STRICT if strict else CATALOG_TITLE_DESCRIPTION,
        "enum": list(titles) if strict else [*titles, CATALOG_NOT_IN_LIST],
        "title": "Catalog Title",
        "type": "string",
    }


def inject_catalog_title(
    schema: Mapping[str, Any], titles: Sequence[str], strict: bool = False
) -> dict[str, Any]:
    """Phase 257 (Rust `llm::inject_catalog_title`): JSON 스키마(`$defs.RecommendedMenu` 가 있는
    Pydantic 스키마 또는 OpenAI strict 스키마)의 메뉴 맨 앞에 필수 칸 `catalog_title` 을 넣은
    사본. `titles` 가 비면 그대로의 사본이다. 다른 키(`additionalProperties` 등)는 건드리지
    않는다."""
    out = copy.deepcopy(dict(schema))
    if not titles:
        return out
    menu = out["$defs"]["RecommendedMenu"]
    menu["properties"] = {
        CATALOG_TITLE_FIELD: catalog_title_property(titles, strict),
        **{k: v for k, v in menu["properties"].items() if k != CATALOG_TITLE_FIELD},
    }
    menu["required"] = [
        CATALOG_TITLE_FIELD,
        *(k for k in menu.get("required") or [] if k != CATALOG_TITLE_FIELD),
    ]
    return out


def _squeeze(text: str) -> str:
    return "".join(text.split())


def _titles_overlap(a: str, b: str) -> bool:
    """`menu_graph.titles_overlap`(Rust `titles_overlap`)와 같은 규칙 — 정규화한 두 이름이 같거나
    한쪽(2글자 이상)이 다른 쪽에 들어 있다."""
    if not a or not b:
        return False
    if a == b:
        return True
    short, long = (a, b) if len(a) <= len(b) else (b, a)
    return len(short) >= 2 and short in long


def catalog_pick_plausible(cand: Mapping[str, Any], menu: Any) -> bool:
    """Phase 257 (Rust `catalog_pick_plausible`): 모델이 적은 재료로 보아 그 후보를 고른 것이 맞는지
    — 후보의 주재료(프롬프트에 보인 것: 가진 주재료 `main` + 사야 하는 주재료 `missing`, 목록의
    이름) 가운데 하나라도 메뉴의 보유 재료·부족 재료 이름 가운데 하나와 맞아야 한다
    (`ingredient_matches` — 다른 이름·제외 낱말 포함, `국산 돼지고기 앞다리살`·`순두부 1봉` 같은
    꾸밈말·분량이 붙어도 맞는다). 재료를 하나도 적지 않은 메뉴는 맞지 않는 것으로 본다. 지어낸
    요리의 재료를 적고 칸만 후보로 고른 메뉴에 후보 제목을 붙이지 않기 위한 검사다."""
    names = [
        str(getattr(ing, "name", "") or "")
        for ing in [
            *(getattr(menu, "available_ingredients", None) or []),
            *(getattr(menu, "missing_ingredients", None) or []),
        ]
    ]
    mains = [*(cand.get("main") or []), *(cand.get("missing") or [])]
    return any(ingredient_matches(str(main), name) for main in mains for name in names)


def apply_catalog_choice(
    output: Any, titles: Sequence[str], candidates: Sequence[Mapping[str, Any]] = ()
) -> tuple[Any, int, int]:
    """Phase 257 (Rust `apply_catalog_choice`): 모델이 고른 `catalog_title` 을 제목에 반영한다.
    제목 검사·표기 맞춤보다 먼저 부른다. 돌려주는 값: (결과, 후보에서 고른 메뉴 수, 후보 밖
    메뉴 수).

    - `catalog_title` 이 `titles`(이 요청의 응답 형식에 넣은 후보) 가운데 하나고(공백만 다른 것
      포함) 메뉴의 재료가 그 후보와 맞으면(`catalog_pick_plausible` — `candidates` 에서 그 제목의
      후보를 찾는다) 제목을 그 후보 제목으로 바꾼다 — 모델이 쓴 `title` 은 쓰지 않는다.
    - `후보에 없음`·없는 값·목록에 없는 값(형식을 지키지 않은 응답)·재료가 그 후보와 맞지 않는
      값이면 모델의 제목을 그대로 두고, 뒤의 검사(실제로 없는 요리 이름·순서·대신 채우기)가 전과
      같이 본다.
    - 같은 후보를 두 번 고르면 처음 것이 그 후보다. 뒤의 것은 모델이 쓴 제목이 그 후보 제목과
      다르고 겹치지도 않으면(`titles_overlap` — 정규화한 제목) 후보 밖 메뉴로 남기고(제목 그대로),
      아니면 뺀다.
    - `catalog_title` 은 언제나 비운다(저장·응답에 싣지 않는다). `titles` 가 비면(칸을 요구하지
      않은 요청) 값을 보지 않고 비우기만 하며 수는 모두 0 이다."""
    by_key: dict[str, str] = {}
    for t in titles:
        by_key.setdefault(_squeeze(t), t)
    by_title: dict[str, Mapping[str, Any]] = {}
    for cand in candidates:
        by_title.setdefault(str(cand.get("title")), cand)
    picked = 0
    not_in_list = 0
    seen: set[str] = set()
    menus: list[Any] = []
    for menu in output.menus:
        raw = getattr(menu, CATALOG_TITLE_FIELD, None)
        choice = by_key.get(_squeeze(raw)) if isinstance(raw, str) else None
        if choice is not None:
            cand = by_title.get(choice)
            if cand is None or not catalog_pick_plausible(cand, menu):
                choice = None
        cleared = menu if raw is None else menu.model_copy(update={CATALOG_TITLE_FIELD: None})
        if choice is None:
            if by_key:
                not_in_list += 1
            menus.append(cleared)
            continue
        if choice in seen:
            # 처음 고른 메뉴의 제목은 후보 제목으로 바뀌어 있다
            picked_key = im._title_key(choice)
            own = im._title_key(str(menu.title))
            if not own or own == picked_key or _titles_overlap(own, picked_key):
                continue
            not_in_list += 1
            menus.append(cleared)
            continue
        seen.add(choice)
        picked += 1
        menus.append(menu.model_copy(update={"title": choice, CATALOG_TITLE_FIELD: None}))
    return output.model_copy(update={"menus": menus}), picked, not_in_list
