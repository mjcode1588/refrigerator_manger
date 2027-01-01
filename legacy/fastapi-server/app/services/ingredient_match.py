"""Phase 146: ingredient name matching shared with the Rust server.

Python port of `server/src/ai/ingredient_match.rs` (Phase 142 + Phase 146 fixes). The tables
(modifiers, synonyms, generic⊃specific, deny pairs, processed words, flavour prefixes, allowed
prefix tails, pantry staples) live in `ingredient_rules.json`, an identical copy of
`server/src/ai/ingredient_rules.json` (a Rust test compares the two files).

Scores (higher = more certain, `None` = different ingredient):
- 100 same normalized name, 95 same synonym group (deny pairs → `None` from here on)
- 85 one word of a multi-word name equals the other name, unless a processed word follows it,
  a flavour prefix precedes it, or another word is a deny pair (`딸기` ≠ `딸기 우유`)
- 80 generic required name covers a specific fridge item (`돼지고기` ⊃ `삼겹살`)
- 70 the required (shorter) name ends the fridge item name and the extra front is not a
  flavour/compound prefix (`고추` ↔ `청양고추`, not `우유` ↔ `바나나우유`)
- 60 the shorter name starts the longer one and the rest is an allowed tail (`치즈` ↔ `치즈큐브`)

Phase 150: the same JSON carries `dish_types` (menu title → dish type, Rust
`ingredient_match::classify_dish_type`) and `개`/`ea` became one unit family for amount parsing.

Pure functions only (no LangChain/LangGraph imports).
"""

from __future__ import annotations

import json
import re
from collections.abc import Callable, Iterable
from dataclasses import dataclass, field
from functools import lru_cache
from pathlib import Path
from typing import Any

from app.services.rust_text import RUST_WS, is_rust_alphanumeric, rust_trim

RULES_PATH = Path(__file__).with_name("ingredient_rules.json")


@dataclass(frozen=True)
class EatAsIsRules:
    """Phase 249 (Rust `EatAsIsRules`): `ingredient_rules.json` 의 `eat_as_is`."""

    categories: tuple[str, ...] = ()
    category_exceptions: tuple[str, ...] = ()
    names: tuple[str, ...] = ()
    not_names: tuple[str, ...] = ()
    not_exact: tuple[str, ...] = ()
    cook_ok_names: tuple[str, ...] = ()
    dish_words: tuple[str, ...] = ()
    dish_word_exceptions: tuple[str, ...] = ()
    title_allow: tuple[str, ...] = ()
    sauce_names: tuple[str, ...] = ()
    # Phase 267: `not_names` 보다 먼저 보는 이름(같을 때만) — `감자칩`
    exact_names: tuple[str, ...] = ()


@dataclass(frozen=True)
class IngredientRules:
    modifier_tokens: tuple[str, ...]
    modifier_prefixes: tuple[str, ...]
    synonym_groups: tuple[tuple[str, ...], ...]
    generic_groups: tuple[tuple[str, tuple[str, ...]], ...]
    deny_pairs: tuple[tuple[str, str], ...]
    processed_words: frozenset[str]
    flavour_prefixes: tuple[str, ...]
    prefix_allowed_tails: frozenset[str]
    generic_bigrams: frozenset[str]
    pantry_staples: tuple[str, ...]
    pantry_aliases: dict[str, str]
    # Phase 150: (type, suffixes, contains) in table order, and the fallback type
    dish_types: tuple[tuple[str, tuple[str, ...], tuple[str, ...]], ...] = ()
    dish_type_other: str = "기타"
    # Phase 196: 못 먹는 재료 묶음 말·한 글자 재료 → 구체적인 이름들
    avoid_groups: tuple[tuple[str, tuple[str, ...]], ...] = ()
    # Phase 249: 그대로 먹는 재료(과일·간식·음료·디저트) 표
    eat_as_is: EatAsIsRules = field(default_factory=lambda: EatAsIsRules())


def load_rules_json() -> dict[str, Any]:
    """Raw parsed `ingredient_rules.json`."""
    return json.loads(RULES_PATH.read_text(encoding="utf-8"))


@lru_cache(maxsize=1)
def rules() -> IngredientRules:
    """Shared matching tables (read once)."""
    raw = load_rules_json()
    return IngredientRules(
        modifier_tokens=tuple(raw["modifier_tokens"]),
        modifier_prefixes=tuple(raw["modifier_prefixes"]),
        synonym_groups=tuple(tuple(g) for g in raw["synonym_groups"]),
        generic_groups=tuple((g, tuple(specs)) for g, specs in raw["generic_groups"]),
        deny_pairs=tuple((x, y) for x, y in raw["deny_pairs"]),
        processed_words=frozenset(raw["processed_words"]),
        flavour_prefixes=tuple(raw["flavour_prefixes"]),
        prefix_allowed_tails=frozenset(raw["prefix_allowed_tails"]),
        generic_bigrams=frozenset(raw["generic_bigrams"]),
        pantry_staples=tuple(raw["pantry_staples"]),
        pantry_aliases={k: v for k, v in raw["pantry_aliases"]},
        dish_types=tuple(
            (d["type"], tuple(d["suffixes"]), tuple(d["contains"])) for d in raw["dish_types"]
        ),
        dish_type_other=raw["dish_type_other"],
        avoid_groups=tuple((g, tuple(names)) for g, names in raw.get("avoid_groups", [])),
        eat_as_is=EatAsIsRules(
            **{k: tuple(v) for k, v in (raw.get("eat_as_is") or {}).items()}
        ),
    )


_BRACKET_RE = re.compile(r"\([^)]*\)|\[[^\]]*\]|\{[^}]*\}")
_SEPARATOR_RE = re.compile(r"[,/·+&_\-~:;]")
_TRAILING_QTY_RE = re.compile(
    r"\d[\d.,/]*(kg|g|ml|l|개입|개|구|모|팩|봉지|봉|단|근|마리|인분|입|캔|병|알|쪽|컵|큰술|작은술)?$"
)
_PAREN_RE = re.compile(r"\([^)]*\)")


@dataclass(frozen=True)
class NormalizedName:
    tokens: tuple[str, ...]
    full: str


def _strip_token(token: str) -> str | None:
    t = _TRAILING_QTY_RE.sub("", token, count=1)
    if not t or (t[0].isascii() and t[0].isdigit()):
        return None
    r = rules()
    if t in r.modifier_tokens:
        return None
    for p in r.modifier_prefixes:
        if t.startswith(p) and len(t) - len(p) >= 2:
            return t[len(p) :]
    return t


# Phase 250: 결과를 기억해 둔다 — 실제 요리 후보를 고를 때 같은 이름을 수천 번 정규화한다.
# 순수 함수이고 결과(`NormalizedName`)는 바뀌지 않는 값이라 안전하다.
@lru_cache(maxsize=8192)
def normalize(name: str) -> NormalizedName:
    """Lowercase, drop bracket contents, quantities (`15구`, `300g`) and modifiers, join words."""
    spaced = _SEPARATOR_RE.sub(" ", _BRACKET_RE.sub(" ", name.lower()))
    tokens = tuple(t for t in (_strip_token(w) for w in spaced.split()) if t is not None)
    full = "".join(tokens) if tokens else "".join(spaced.split())
    return NormalizedName(tokens=tokens, full=full)


def canonical(word: str) -> str:
    for group in rules().synonym_groups:
        if word in group:
            return group[0]
    return word


def _synonyms_of(word: str) -> tuple[str, ...]:
    for group in rules().synonym_groups:
        if word in group:
            return group
    return (word,)


def is_denied(a: str, b: str) -> bool:
    """True when a deny pair says these are different ingredients (symmetric)."""
    for x, y in rules().deny_pairs:

        def only_x(s: str, x: str = x, y: str = y) -> bool:
            return x in s and y not in s

        if (only_x(a) and y in b) or (only_x(b) and y in a):
            return True
    return False


def _is_flavour_word(word: str) -> bool:
    return any(word == w or (len(w) >= 2 and word.startswith(w)) for w in rules().flavour_prefixes)


def _is_blocked_extra(extra: str) -> bool:
    return any(
        extra == w or (len(w) >= 2 and (extra.startswith(w) or extra.endswith(w)))
        for w in rules().flavour_prefixes
    )


def _word_match(multi: NormalizedName, single: str) -> bool:
    if len(multi.tokens) < 2:
        return False
    target = canonical(single)
    processed = rules().processed_words
    for k, token in enumerate(multi.tokens):
        if canonical(token) != target:
            continue
        if any(o in processed for o in multi.tokens[k + 1 :]):
            continue
        if any(_is_flavour_word(o) for o in multi.tokens[:k]):
            continue
        if any(is_denied(single, o) for j, o in enumerate(multi.tokens) if j != k):
            continue
        return True
    return False


def _generic_covers(required: str, inventory: NormalizedName) -> bool:
    req = canonical(required)
    for generic, specifics in rules().generic_groups:
        if generic != req:
            continue
        for s in specifics:
            if inventory.full.endswith(s) or any(t.endswith(s) for t in inventory.tokens):
                return True
    return False


def _suffix_match(required: str, inventory: str) -> bool:
    if len(required) >= len(inventory):
        return False
    for s in _synonyms_of(required):
        if len(s) >= 2 and inventory.endswith(s):
            if not _is_blocked_extra(inventory[: len(inventory) - len(s)]):
                return True
    return False


def _prefix_match(a: str, b: str) -> bool:
    short, long = (a, b) if len(a) <= len(b) else (b, a)
    if len(short) < 2 or not long.startswith(short):
        return False
    rest = long[len(short) :]
    return bool(rest) and rest in rules().prefix_allowed_tails


def match_score(required: str, inventory: str) -> int | None:
    """Match score between a required ingredient and a fridge item name (`None` = different)."""
    r = normalize(required)
    i = normalize(inventory)
    if not r.full or not i.full:
        return None
    if r.full == i.full:
        return 100
    if canonical(r.full) == canonical(i.full):
        return 95
    if is_denied(r.full, i.full):
        return None
    if _word_match(i, r.full) or _word_match(r, i.full):
        return 85
    if _generic_covers(r.full, i):
        return 80
    if _suffix_match(r.full, i.full):
        return 70
    if _prefix_match(r.full, i.full):
        return 60
    return None


# Phase 192: names that contain an avoided word without being made from it (`버터` ↔ `땅콩버터`).
# Phase 195: `배추` ↔ `양배추`(다른 채소), `고추` ↔ `고추냉이`(와사비).
AVOID_SAFE_PAIRS: tuple[tuple[str, str], ...] = (
    ("버터", "땅콩버터"),
    ("배추", "양배추"),
    ("고추", "고추냉이"),
    # Phase 196: `밀` 을 피할 때 넓히는 `국수` 에 쌀국수는 넣지 않는다
    ("국수", "쌀국수"),
    # Phase 197: 묶음 말을 넓힌 이름이 다른 음식 이름에 들어 있는 경우
    ("라면", "쌀라면"),
    ("크림", "코코넛크림"),
    ("가재", "가재미"),
    ("대구", "대구막창"),
    ("대구", "대구식"),
    ("매운", "안매운"),
)
# Phase 195: 사이시옷으로 글자가 달라지는 말 (`고추` → `고춧가루`).
AVOID_SPELLING_VARIANTS: tuple[tuple[str, str], ...] = (("고춧", "고추"), ("만둣", "만두"))
# Phase 195: 메뉴 이름에서 재료가 아닌 말 (`세 가지 나물`, `오리엔탈 샐러드`, `감자탕`).
_TITLE_NON_INGREDIENT_RE = re.compile(
    r"(?:한|두|세|네|몇|여러|[0-9]+)\s*가지|오리엔탈|오리지널|감자탕"
)
# Phase 195: 형태만 다른 같은 재료 (`참치 통조림`, `카레가루`) — LLM 품목 번호 확인에서 막지 않는다.
LLM_ID_FORM_WORDS: frozenset[str] = frozenset({"통조림", "가루", "분말"})


def avoid_contains(avoid: str, text: str) -> bool:
    """True when `text` (already normalised, no spaces) contains the avoided name or a synonym
    (2+ chars). Deny pairs are NOT consulted: they say two names are different fridge items
    (`새우` ≠ `새우젓`), not that the product is safe for someone avoiding the ingredient."""
    if not avoid or not text:
        return False
    for variant, plain in AVOID_SPELLING_VARIANTS:
        text = text.replace(variant, plain)
    for s in _synonyms_of(avoid):
        if len(s) < 2 or s not in text:
            continue
        if any(s == x and y in text for x, y in AVOID_SAFE_PAIRS):
            continue
        return True
    return False


def _avoid_group_members(word: str) -> tuple[str, ...] | None:
    key = canonical(normalize(word).full)
    if not key:
        return None
    for group, names in rules().avoid_groups:
        if canonical(normalize(group).full) == key:
            return names
    return None


def avoid_terms(avoid: str) -> tuple[str, ...]:
    """Phase 196: the avoided name plus what it stands for when it is a group word
    (`유제품` → 우유·치즈·버터…) or a one-character ingredient the containment rule cannot use
    (`게` → 꽃게·게살·게장…). Compared after normalisation and synonym mapping."""
    members = _avoid_group_members(avoid)
    if members is None:
        return (avoid,)
    # Phase 197: 묶음 안의 이름이 다른 묶음의 이름이면 한 번 더 넓힌다(`해산물` → `생선` → 고등어…)
    terms: list[str] = [avoid]
    for name in members:
        for term in (name, *(_avoid_group_members(name) or ())):
            if term not in terms:
                terms.append(term)
    return tuple(terms)


def _avoid_safe(avoid: str, text: str) -> bool:
    """A safe pair applies: the name holds the avoided word but is a different food."""
    words = _synonyms_of(avoid)
    return any(x in words and y in text for x, y in AVOID_SAFE_PAIRS)


def _avoid_hit_one(avoid: str, name: str) -> bool:
    a = normalize(avoid).full
    n = normalize(name).full
    if _avoid_safe(a, n):
        return False
    if match_score(avoid, name) is not None:
        return True
    return avoid_contains(a, n)


def avoid_hit(avoid: str, name: str) -> bool:
    """Avoid-ingredient check: a score, or the name contains the avoided name (2+ chars,
    synonyms included). Phase 192: products made from the ingredient count even when a deny
    pair separates them for fridge matching (`새우젓`, `순두부`, `크림치즈`).
    Phase 196: group words and one-character ingredients are expanded first (`avoid_terms`)."""
    return any(_avoid_hit_one(term, name) for term in avoid_terms(avoid))


def avoid_hit_title(avoid: str, title: str) -> bool:
    """Phase 192: the menu title names the avoided ingredient (`새우볶음밥`)."""
    compact = "".join(_TITLE_NON_INGREDIENT_RE.sub(" ", title).split())
    return any(avoid_contains(normalize(term).full, compact) for term in avoid_terms(avoid))


def _llm_id_blocked(required: str, inventory: NormalizedName) -> bool:
    """Phase 193: the fridge name holds the required word but as a flavour or a processed
    product (`딸기 우유`, `소고기 다시다`, `바나나맛우유`, `계란과자`) — the name-only matcher
    already rejects these, so an LLM-supplied id must not bring them back."""
    target = canonical(required)
    processed = rules().processed_words - LLM_ID_FORM_WORDS
    tokens = inventory.tokens or (inventory.full,)
    # 같은 낱말이 있는데 낱말 규칙(앞의 맛 표현·뒤의 가공품 말)이 막은 경우
    if any(canonical(t) == target for t in tokens) and not _word_match(inventory, required):
        # 형태 말만 뒤따르면(`참치 통조림`) 같은 재료다
        others = [t for t in tokens if canonical(t) != target]
        if others and all(t in LLM_ID_FORM_WORDS for t in others):
            return False
        return len(tokens) >= 2
    for token in tokens:
        for s in _synonyms_of(required):
            if len(s) < 2 or s == token:
                continue
            # 맛 표현 + 재료 (`바나나맛우유`)
            if token.endswith(s) and _is_blocked_extra(token[: len(token) - len(s)]):
                return True
            # 재료 + 가공품 말 (`계란과자`, `토마토소스`)
            if token.startswith(s) and token[len(s) :] in processed:
                return True
    return False


def llm_id_denied(required: str, inventory: str) -> bool:
    """Phase 230 (Rust `llm_id_denied`): LLM이 준 `matched_item_id`의 품목이 필요한 재료와
    "분명히 다른 재료"인지. 금지 쌍(`is_denied`)이거나 맛 표현·가공품(`_llm_id_blocked`)이면 True
    (이름이 비어도 True). False는 "같다고 확인되지는 않았지만 막을 근거도 없음"
    (`무` ↔ `조선무`, `생선` ↔ `고등어`)."""
    r = normalize(required).full
    i = normalize(inventory)
    return not r or not i.full or is_denied(r, i.full) or _llm_id_blocked(r, i)


def compatible_for_llm_id(required: str, inventory: str) -> bool:
    """Looser check for an LLM-provided `matched_item_id` (a score, or a shared non-generic
    2-char piece without a deny pair)."""
    if match_score(required, inventory) is not None:
        return True
    r = normalize(required).full
    i_norm = normalize(inventory)
    i = i_norm.full
    if not r or not i or is_denied(r, i) or _llm_id_blocked(r, i_norm):
        return False
    bigrams = rules().generic_bigrams
    return any(r[k : k + 2] not in bigrams and r[k : k + 2] in i for k in range(len(r) - 1))


def best_match_scored(
    required: str, candidates: Iterable[tuple[int, str]]
) -> tuple[int, int] | None:
    """(score, id) of the best fridge item; ties keep the earlier (more urgent) item."""
    best: tuple[int, int] | None = None
    for item_id, name in candidates:
        score = match_score(required, name)
        if score is not None and (best is None or score > best[0]):
            best = (score, item_id)
    return best


def best_match(required: str, candidates: Iterable[tuple[int, str]]) -> int | None:
    found = best_match_scored(required, candidates)
    return found[1] if found else None


def match_pantry_staple(name: str | None) -> str | None:
    """Canonical pantry staple (16 kinds, Rust `match_pantry_staple`) or None."""
    if not name:
        return None
    norm = "".join(name.lower().split())
    aliases = rules().pantry_aliases
    return aliases.get(norm) or aliases.get(_PAREN_RE.sub("", norm))


_STAPLE_SPLIT_RE = re.compile(r"[,·/]")

# Phase 231: 기본 양념 옆에 붙어도 되는 낱말(양·온도·정도). Rust `STAPLE_UNIT_WORDS`·
# `STAPLE_STATE_WORDS`·`STAPLE_NUMBER_RE`와 같아야 한다.
_STAPLE_UNIT_WORDS = frozenset(
    "큰술 작은술 스푼 숟가락 컵 꼬집 줌 방울 ml l g kg 개 조금 약간 약간씩 적당량 적당히 톡톡 "
    "한 두 세 반".split()
)
_STAPLE_STATE_WORDS = frozenset("뜨거운 끓는 끓인 찬 차가운 미지근한 따뜻한".split())
_STAPLE_NUMBER_RE = re.compile(r"^(?:[0-9]+/[0-9]+|[0-9]+\.[0-9]+|[0-9]+)(.*)$", re.DOTALL)


def is_staple_qualifier(token: str) -> bool:
    """Phase 231 (Rust `is_staple_qualifier`): 양·온도·정도를 나타내는 낱말인지 — (a) 수·분수·
    소수(`2`, `1/2`, `0.5`)에 단위가 붙어도 됨(`500ml`), (b) 단위 낱말, (c) 온도·상태 낱말.
    소문자로 바꿔 본다."""
    t = token.lower()
    if t in _STAPLE_UNIT_WORDS or t in _STAPLE_STATE_WORDS:
        return True
    m = _STAPLE_NUMBER_RE.match(t)
    return m is not None and (not m.group(1) or m.group(1) in _STAPLE_UNIT_WORDS)


def match_pantry_staples(
    name: str | None, lookup: Callable[[str | None], str | None] | None = None
) -> list[str] | None:
    """Phase 230 (Rust `match_pantry_staples`): 수식어·양이 붙었거나 여러 개를 한 줄에 적은 기본
    양념(`소금 약간`, `물 500ml`, `소금, 후추`)의 정식 이름들. 먼저 이름 전체를, 아니면 `,` `·` `/`
    로 나눈 조각마다 원래 글자와 정규화한 이름(`normalize(...).full`)으로 찾는다. 조각이 모두 기본
    양념일 때만 그 이름들(중복 없이)을 돌려주고, 하나라도 아니면 None.
    `lookup`은 기본 양념 찾기 함수(기본 `match_pantry_staple`; 예전 경로는 자기 표를 넘긴다)."""
    find = lookup or match_pantry_staple

    def exact(part: str) -> str | None:
        return find(part) or find(normalize(part).full)

    def one(part: str) -> str | None:
        # Phase 231: 그래도 안 맞으면 띄어쓰기로 나눈 낱말에서 양·온도·정도 낱말을 뺀 나머지가 기본
        # 양념인지 본다(`뜨거운 물`, `소금 한 꼬집`, `다진 마늘 1 큰술`). 뺄 낱말이 없거나 나머지가
        # 없으면 None — `간장 게장`·`버터 한 조각`·`소금 후추`는 아니다.
        # Rust `staple_with_qualifiers`.
        found = exact(part)
        if found is not None:
            return found
        tokens = part.split()
        rest = [t for t in tokens if not is_staple_qualifier(t)]
        if not rest or len(rest) == len(tokens):
            return None
        return exact(" ".join(rest))

    if not name:
        return None
    whole = one(name)
    if whole is not None:
        return [whole]
    out: list[str] = []
    for part in (p.strip() for p in _STAPLE_SPLIT_RE.split(name)):
        if not part:
            continue
        staple = one(part)
        if staple is None:
            return None
        if staple not in out:
            out.append(staple)
    return out or None


# ---------------------------------------------------------------------------
# Amounts (missing → owned remap)
# ---------------------------------------------------------------------------

# Phase 243: 숫자는 ASCII `[0-9]` 만(전각 `３００g` 는 Rust `.parse::<f64>()` 가 못 읽어 None 이다 —
# 파이썬 `float("３００")` 은 읽어서 워커만 양 부족 표시를 달았다), 공백은 Rust `\s` 와 같게
# (U+001C~U+001F 제외). `\Z` — `$` 는 끝 줄바꿈 앞에서도 맞지만 결과는 같다(뒤 공백 허용).
_AMOUNT_RE = re.compile(
    rf"^{RUST_WS}*([0-9]+(?:\.[0-9]+)?)(?:{RUST_WS}*/{RUST_WS}*([0-9]+))?{RUST_WS}*([a-zA-Z가-힣]+){RUST_WS}*\Z"
)
_UNIT_BASE = {
    "kg": ("g", 1000.0),
    "킬로그램": ("g", 1000.0),
    "킬로": ("g", 1000.0),
    "g": ("g", 1.0),
    "그램": ("g", 1.0),
    "l": ("ml", 1000.0),
    "리터": ("ml", 1000.0),
    "ml": ("ml", 1.0),
    "밀리리터": ("ml", 1.0),
    # Phase 150: 개수 단위 묶음
    "개": ("개", 1.0),
    "ea": ("개", 1.0),
}


def _unit_base(unit: str | None) -> tuple[str, float]:
    # Phase 243: Rust `trim()` 과 같은 공백 기준
    u = rust_trim(unit or "").lower()
    return _UNIT_BASE.get(u, (u, 1.0))


def parse_amount(text: str | None) -> tuple[float, str] | None:
    """`300g`·`1/2개`·`2 개` → (value in base unit, base unit); otherwise None."""
    m = _AMOUNT_RE.match(text or "")
    if m is None:
        return None
    value = float(m.group(1))
    if m.group(2) is not None:
        den = float(m.group(2))
        if den == 0:
            return None
        value /= den
    unit, factor = _unit_base(m.group(3))
    return value * factor, unit


def amount_exceeds_stock(required_amount: str | None, quantity: float, unit: str | None) -> bool:
    """True when both amounts parse to the same unit and more is needed than the fridge holds."""
    need = parse_amount(required_amount)
    if need is None:
        return False
    have_unit, factor = _unit_base(unit)
    return need[1] == have_unit and need[0] > float(quantity) * factor + 1e-9


def amount_insufficient(
    required_amount: str | None, quantity: float | None, unit: str | None
) -> bool:
    """Phase 150: owned ingredient whose fridge amount is known to be short (same unit family,
    `amount_exceeds_stock`). Unknown quantity → False."""
    if quantity is None:
        return False
    return amount_exceeds_stock(required_amount, float(quantity), unit)


# ---------------------------------------------------------------------------
# Dish types (Phase 150)
# ---------------------------------------------------------------------------

_TITLE_BRACKET_RE = re.compile(r"\([^)]*\)|\[[^\]]*\]|\{[^}]*\}")


def _title_key(title: str) -> str:
    """Same as Rust `menu_history::normalize_title` (lowercase, brackets out, letters/digits)."""
    return "".join(c for c in _TITLE_BRACKET_RE.sub(" ", title.lower()) if is_rust_alphanumeric(c))


def classify_dish_type(title: str | None) -> str:
    """Rust `classify_dish_type`: the table keyword that ends latest in the normalized title
    (`suffixes` only at the very end, `contains` anywhere); ties → longer keyword, then earlier
    rule. Nothing → `dish_type_other` (`기타`). `김치볶음밥` → 밥, `제육볶음` → 볶음."""
    r = rules()
    key = _title_key(title or "")
    best: tuple[int, int, int] | None = None
    best_type = r.dish_type_other
    if not key:
        return best_type
    for index, (dish, suffixes, contains) in enumerate(r.dish_types):
        cands: list[tuple[int, int, int]] = []
        for kw in suffixes:
            if kw and key.endswith(kw):
                cands.append((len(key), len(kw), -index))
        for kw in contains:
            pos = key.rfind(kw) if kw else -1
            if pos >= 0:
                cands.append((pos + len(kw), len(kw), -index))
        for cand in cands:
            if best is None or cand > best:
                best = cand
                best_type = dish
    return best_type


# ---------------------------------------------------------------------------
# Phase 249: 그대로 먹는 재료 · 실제로 없는 요리 이름 (Rust `ingredient_match.rs` 와 같은 규칙)
# ---------------------------------------------------------------------------

UNREAL_AS_IS = "as_is"
UNREAL_INGREDIENT_LIST = "ingredient_list"
INGREDIENT_LIST_MIN = 3
# Phase 267: 실제 요리 목록에 없는 제목에만 거는 사유(Rust 의 같은 이름 상수) — 재료 두 개에 요리
# 낱말을 붙인 제목, 목록의 요리 앞에 그 요리에 넣지 않는 재료를 붙인 제목
UNREAL_INGREDIENT_PAIR = "ingredient_pair"
UNREAL_FOREIGN_PREFIX = "foreign_prefix"
INGREDIENT_PAIR_MIN = 2
# Phase 267: 다른 메뉴가 모자라고 목록의 후보로도 채울 수 없을 때 되살릴 수 있는 사유(덜 심한 쪽)
UNREAL_RESTORABLE = (UNREAL_INGREDIENT_LIST, UNREAL_INGREDIENT_PAIR, UNREAL_FOREIGN_PREFIX)
UNREAL_KINDS = (UNREAL_AS_IS, *UNREAL_RESTORABLE)


def is_eat_as_is(name: str | None, category: Any = None) -> bool:
    """Rust `is_eat_as_is`: 그대로 먹는 재료(과일·간식·음료·디저트)인지.

    마지막 낱말이나 전체가 `not_names`(배추·감자·사과식초 …)로 시작하거나 `not_exact`(포도주)와
    같으면 아니다. 마지막 낱말(또는
    전체)이 `names`와 같거나 2글자 이상 이름으로 끝나면 맞다(한 글자 `배`·`감`·`귤`은 같을 때만).
    분류가 `categories`(BEVERAGE)면 맞되, 마지막 낱말이 `category_exceptions`(우유·육수 …)로 끝나고
    전체가 맛 접두어로 시작하지 않으면 요리 재료로 본다."""
    r = rules()
    e = r.eat_as_is
    nn = normalize(name or "")
    if not nn.tokens:
        return False
    last = nn.tokens[-1]
    # Phase 267: `not_names`(감자 …)로 시작해도 그대로 먹는 이름(`감자칩`)
    if last in e.exact_names or nn.full in e.exact_names:
        return True
    if any(last.startswith(x) or nn.full.startswith(x) for x in e.not_names):
        return False
    if last in e.not_exact or nn.full in e.not_exact:
        return False
    if any(last == n or nn.full == n or (len(n) >= 2 and last.endswith(n)) for n in e.names):
        return True
    cat = str(getattr(category, "value", category) or "").strip().upper()
    if cat not in {c.upper() for c in e.categories}:
        return False
    flavoured = any(len(p) >= 2 and nn.full.startswith(p) for p in r.flavour_prefixes)
    exception = any(last.endswith(x) for x in e.category_exceptions)
    return not (exception and not flavoured)


def title_tokens(title: str | None) -> list[str]:
    """Rust `title_tokens`: 소문자, 괄호 내용 제거, 글자·숫자가 아닌 곳에서 나눈다."""
    text = _TITLE_BRACKET_RE.sub(" ", (title or "").lower())
    tokens: list[str] = []
    current: list[str] = []
    for c in text:
        if is_rust_alphanumeric(c):
            current.append(c)
        elif current:
            tokens.append("".join(current))
            current = []
    if current:
        tokens.append("".join(current))
    return tokens


def has_dish_word(tokens: list[str], skip: Iterable[str] = ()) -> bool:
    """Rust `has_dish_word`·`has_dish_word_skipping`: 두 글자 이상 요리 낱말은 어느 낱말 끝에서나,
    한 글자는 마지막 낱말 끝에서만. `설탕` 같은 예외 낱말과 `skip`(재료 이름과 같은 낱말:
    `콩나물`)은 건너뛴다."""
    e = rules().eat_as_is
    last = len(tokens) - 1
    skipped = set(skip)
    return any(
        t not in e.dish_word_exceptions
        and t not in skipped
        and any(w and t.endswith(w) and (len(w) >= 2 or i == last) for w in e.dish_words)
        for i, t in enumerate(tokens)
    )


def _as_is_name_in_token(token: str, name: str) -> bool:
    if token == name:
        return True
    if not name:
        return False
    if len(name) == 1:
        return token.startswith(name) and token[1:] in rules().eat_as_is.dish_words
    if len(name) == 2:
        return token.startswith(name) or token.endswith(name)
    return name in token


def title_uses_eat_as_is(title: str | None) -> bool:
    """Rust `title_uses_eat_as_is` (C1): 그대로 먹는 재료에 조리법을 붙인 제목인지."""
    e = rules().eat_as_is
    key = _title_key(title or "")
    if any(a and a in key for a in e.title_allow):
        return False
    tokens = title_tokens(title)
    if not has_dish_word(tokens):
        return False
    names = [n for n in e.names if n not in e.cook_ok_names]
    return any(
        not any(t.startswith(x) for x in e.not_names)
        and t not in e.not_exact
        and any(_as_is_name_in_token(t, n) for n in names)
        for t in tokens
    )


def title_has_as_is_token(title: str | None) -> bool:
    """Phase 267 (Rust `title_has_as_is_token`): 제목 낱말에 그대로 먹는 재료가 있는지 —
    `title_uses_eat_as_is` 에서 요리 낱말이 있어야 한다는 조건만 뺀 것(`샤인머스켓 샐러드`).
    실제 요리 목록에 없는 제목에만 쓴다."""
    e = rules().eat_as_is
    key = _title_key(title or "")
    if any(a and a in key for a in e.title_allow):
        return False
    names = [n for n in e.names if n not in e.cook_ok_names]
    return any(
        t in e.exact_names
        or (
            not any(t.startswith(x) for x in e.not_names)
            and t not in e.not_exact
            and any(_as_is_name_in_token(t, n) for n in names)
        )
        for t in title_tokens(title)
    )


def title_allowed(title: str | None) -> bool:
    """Phase 267 (Rust `title_allowed`): 정규화한 제목에 `title_allow`(그대로 먹는 재료가 들어가도
    실제로 있는 요리: 과일샐러드·파인애플볶음밥)의 말이 들어 있는지."""
    key = _title_key(title or "")
    return any(a and a in key for a in rules().eat_as_is.title_allow)


def has_dish_form(tokens: list[str], skip: Iterable[str] = ()) -> bool:
    """Phase 267 (Rust `has_dish_form`): 제목이 요리 꼴인지 — 요리 낱말(`has_dish_word`)이 있거나,
    마지막 낱말(재료 이름과 같은 낱말 `skip` 은 제외)이 메뉴 종류 표로 분류된다(`파스타`·
    `그라탕`·`샐러드`)."""
    skip = list(skip)
    if has_dish_word(tokens, skip):
        return True
    if not tokens or tokens[-1] in skip:
        return False
    return classify_dish_type(tokens[-1]) != rules().dish_type_other


def title_ingredient_count(
    title: str | None, names: Iterable[str], exact_single: Iterable[str] = ()
) -> int:
    """Rust `title_ingredient_count` (C2): 제목에 나열된 서로 다른 재료 수. 기본 양념·소스 이름
    (`sauce_names`)과 한 글자 이름은 세지 않고, 센 말이 다른 센 말 안에 들어 있으면 하나로 친다.
    Phase 267: 한 글자 이름(`김`)도 `exact_single`(냉장고 품목의 정규화한 이름)에 있고 제목 낱말이
    그 이름이거나 그 이름 + 요리 낱말(`김말이`)이면 센다."""
    r = rules()
    key = _title_key(title or "")
    all_tokens = title_tokens(title)
    tokens = sorted((t for t in all_tokens if len(t) >= 2), key=lambda t: -len(t))
    single = set(exact_single)
    spans: list[str] = []
    for name in names:
        nn = normalize(name)
        if (
            len(nn.full) == 1
            and nn.full in single
            and nn.full not in spans
            and any(
                t == nn.full
                or (t.startswith(nn.full) and t[1:] in r.eat_as_is.dish_words)
                for t in all_tokens
            )
        ):
            spans.append(nn.full)
            continue
        if len(nn.full) < 2 or nn.full in r.pantry_aliases or nn.full in r.eat_as_is.sauce_names:
            continue
        keys = [nn.full, *nn.tokens, *_synonyms_of(nn.full)]
        for t in nn.tokens:
            keys.extend(_synonyms_of(t))
        keys = sorted((k for k in keys if len(k) >= 2), key=lambda k: -len(k))
        span = next((k for k in keys if k in key), None)
        if span is None:
            span = next((t for t in tokens if nn.full.startswith(t) or nn.full.endswith(t)), None)
        if span is not None and span not in spans:
            spans.append(span)
    return sum(1 for s in spans if not any(o != s and s in o for o in spans))


def unreal_title_reason(
    title: str | None, ingredient_names: Iterable[str], check_as_is: bool = True
) -> str | None:
    """Rust `unreal_title_reason`: 실제로 없는 요리로 보이는 제목이면 사유, 아니면 None.
    재료 나열(C2)을 볼 때는 재료 이름과 같은 제목 낱말을 요리 낱말로 치지 않는다(`콩나물`)."""
    if check_as_is and title_uses_eat_as_is(title):
        return UNREAL_AS_IS
    ingredient_names = list(ingredient_names)
    skip: list[str] = []
    for name in ingredient_names:
        nn = normalize(name)
        skip.append(nn.full)
        skip.extend(nn.tokens)
    if (
        has_dish_word(title_tokens(title), skip)
        and title_ingredient_count(title, ingredient_names) >= INGREDIENT_LIST_MIN
    ):
        return UNREAL_INGREDIENT_LIST
    return None
