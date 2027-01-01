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

import json
import logging
from collections.abc import Mapping, Sequence
from dataclasses import dataclass
from functools import lru_cache
from pathlib import Path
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
CANDIDATE_BLOCK_HEAD = (
    "실제 요리 후보(냉장고 재료와 맞는 흔한 요리. 괄호 안은 가진 주재료, '+' 뒤는 사야 하는 "
    "재료): "
)
# Phase 256: 사야 하는 재료가 있는 후보가 없을 때의 머리말('+' 설명 없음)
CANDIDATE_BLOCK_HEAD_OWNED_ONLY = (
    "실제 요리 후보(냉장고 재료와 맞는 흔한 요리. 괄호 안은 가진 주재료): "
)
# 후보 줄(머리말 포함)의 최대 글자 수 — 넘으면 뒤쪽 후보부터 뺀다
CANDIDATE_BLOCK_MAX_CHARS = 900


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
        )
        for d in raw["dishes"]
    )
    by_key: dict[str, int] = {}
    for index, dish in enumerate(dishes):
        for name in (dish.title, *dish.aliases):
            by_key.setdefault(im._title_key(name), index)
    return DishCatalog(
        dishes=dishes,
        by_key=by_key,
        keys_by_length=tuple(sorted(by_key.items(), key=lambda kv: (-len(kv[0]), kv[0]))),
        assumed_staples=frozenset(raw.get("assumed_staples") or ()),
        alternatives={name: tuple(alts) for name, alts in raw.get("alternatives") or ()},
        not_match={name: tuple(words) for name, words in raw.get("not_match") or ()},
        title_modifiers=frozenset(raw.get("title_modifiers") or ()),
        ingredients=tuple(raw.get("ingredients") or ()),
    )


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


def _dish_uses(dish: Dish, word: str) -> bool:
    """낱말이 그 요리의 주재료·부재료(와 `alternatives`)에 맞는지."""
    return any(
        im.match_score(name, word) is not None
        for ingredient in (*dish.main, *dish.optional)
        for name in ingredient_names(ingredient)
    )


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
    return any(
        _dish_uses(other, word)
        for other in catalog().dishes
        if other is not dish
        and (
            other.key.endswith(dish.key)
            or (dish.family is not None and other.family == dish.family)
        )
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
    제외 낱말(`not_match`)이 들어 있으면 True — 그 품목은 이 재료로 맞추지 않는다."""
    return any(w in name or w in normalized for w in catalog().not_match.get(ingredient, ()))


def ingredient_matches(ingredient: str, name: str) -> bool:
    """Phase 250 (Rust `ingredient_matches`): 냉장고 품목 이름이 목록의 재료로 맞는지 —
    제외 낱말(`vetoed`)에 걸리지 않고, 재료 이름이나 다른 이름(`ingredient_names`) 가운데 하나가
    `ingredient_match.match_score` 로 맞는다. `menu_graph.dish_candidates` 의 2단계와 같은 규칙
    (공유 표 `ingredient_matches`)."""
    if vetoed(ingredient, name, im.normalize(name).full):
        return False
    return any(im.match_score(n, name) is not None for n in ingredient_names(ingredient))


def candidates_block(candidates: Sequence[Mapping[str, Any]]) -> str:
    """Phase 250 (Rust `candidates_block`): 후보 구역(Phase 256: 재고 뒤·할 일 문장 앞의 독립 구역,
    `menu_agent.compose_user_prompt`) 한 줄 — `제목(가진 주재료 +사야 하는 재료)` 를
    쉼표로 잇는다. 이름은 모두 목록의 말이다(냉장고 품목 이름·사용자 글은 넣지 않는다).
    `CANDIDATE_BLOCK_MAX_CHARS` 를 넘으면 뒤쪽 후보부터 뺀다. 후보가 없으면 빈 글."""
    parts: list[str] = []
    has_missing = False
    size = len(CANDIDATE_BLOCK_HEAD)
    for cand in candidates:
        inner = "·".join(cand.get("main") or [])
        missing = "·".join(cand.get("missing") or [])
        if missing:
            inner = f"{inner} +{missing}" if inner else f"+{missing}"
        part = f"{cand['title']}({inner})"
        extra = len(part) + (2 if parts else 0)
        if size + extra > CANDIDATE_BLOCK_MAX_CHARS:
            break
        parts.append(part)
        has_missing = has_missing or bool(missing)
        size += extra
    if not parts:
        return ""
    # Phase 256: 사야 하는 재료가 있는 후보가 하나도 없으면(냉장고 재료 전용은 언제나) '+' 설명을
    # 뺀다
    head = CANDIDATE_BLOCK_HEAD if has_missing else CANDIDATE_BLOCK_HEAD_OWNED_ONLY
    return f"{head}{', '.join(parts)}"
