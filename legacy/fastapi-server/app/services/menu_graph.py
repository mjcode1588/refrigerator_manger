"""Phase 146: menu recommendation algorithm as LangGraph nodes (Python AI worker).

Graph (compiled by `compile_menu_graph`, lazily importing langgraph):

    START → prioritize_inventory → build_context → generate → verify_and_match → policy_filter
          → (usable menus < 2, something was rejected, one regenerate left, budget left)
              ? generate (with feedback) : rerank → explain → END

Every node delegates to a pure function in this module, so the algorithm is testable without
LangGraph and without an LLM. The rules mirror the Rust server (Phase 142·145), which stays the
final authority and re-verifies everything the worker returns:

- `prioritize_inventory`: Rust `urgency_score`/`sort_by_urgency`/`partition_expired`/
  `expired_items_notice`/`balance_by_category`
- `build_context`: compact rows with `urgent`/`opened`, Rust `menu_history_prompt_rules` wording
- `verify_and_match`: Rust `verify_and_match_output` with the shared matcher
  (`ingredient_match`, `ingredient_rules.json`), missing→owned remap only for score ≥ 85
- `policy_filter`: fridge-only violations and avoid ingredients (Rust `excluded_hit`)
- `rerank`: selected-first, expiring coverage, Rust `reorder_for_repeats`
- `explain`: `used_expiring_items`, `expiring_used_count`, Rust `build_reason_line`

Phase 148 hooks: the state reserves `route` (a `route_decision` node can be inserted between
`build_context` and `generate`) and price research can later move after `verify_and_match` as a
conditional branch; node names are constants below.
"""

from __future__ import annotations

import json
import logging
import re
from collections.abc import Callable
from typing import Any, TypedDict

from app.schemas.menu_recommendation import (
    REASON_LINE_MAX_CHARS,
    AvailableIngredient,
    MenuRecommendationAgentOutput,
    MissingIngredient,
    RecommendedMenu,
)
from app.services import ingredient_match as im

logger = logging.getLogger(__name__)

# Node names (Phase 148 inserts `route_decision` between BUILD_CONTEXT and GENERATE).
NODE_PRIORITIZE = "prioritize_inventory"
NODE_BUILD_CONTEXT = "build_context"
NODE_GENERATE = "generate"
NODE_VERIFY = "verify_and_match"
NODE_POLICY = "policy_filter"
NODE_RERANK = "rerank"
NODE_EXPLAIN = "explain"
GRAPH_NODES: tuple[str, ...] = (
    NODE_PRIORITIZE,
    NODE_BUILD_CONTEXT,
    NODE_GENERATE,
    NODE_VERIFY,
    NODE_POLICY,
    NODE_RERANK,
    NODE_EXPLAIN,
)

EXPIRING_SOON_DAYS = 3
URGENCY_OPENED_BONUS = 15
URGENCY_FREEZER_PENALTY = 30
RECENT_MENU_MAX_TITLES = 15
PROMPT_TITLE_MAX_CHARS = 40
SHORT_COOK_MINUTES = 15
MAX_PANTRY_SEASONINGS = 12
MAX_PRICE_KRW = 100_000_000
REMAP_MIN_SCORE = 85
# 재생성 분기: 쓸 수 있는 메뉴가 이보다 적으면 한 번만 다시 생성
MIN_USABLE_MENUS = 2
MAX_REGENERATIONS = 1
DEFAULT_FALLBACK_NOTICE = (
    "선택한 재료만으로 메뉴 구성이 제한되어 냉장고 내 다른 보유 재료를 함께 활용했어요."
)

REJECT_AVOID = "avoid_ingredient"
REJECT_NON_FRIDGE = "non_fridge_ingredient"


class MenuGraphState(TypedDict, total=False):
    # 입력 (워커 요청)
    inventory: list[dict[str, Any]]
    request_context: dict[str, Any]
    resolved_region: str
    preferred_marts: str
    recent_menus: list[str]
    recently_cooked: list[str]
    avoid_ingredients: list[str]
    # prioritize_inventory
    expired: list[dict[str, Any]]
    notices: list[str]
    # build_context
    selected_ids: list[int]
    selected_inventory: list[dict[str, Any]]
    other_inventory: list[dict[str, Any]]
    context_rules: str
    avoid: list[str]
    # Phase 148 예약: route_decision 결과 {"tier", "reason", "mode"}
    route: dict[str, Any] | None
    # generate / verify / policy_filter (재생성 루프)
    generations: int
    raw_output: MenuRecommendationAgentOutput | None
    candidates: list[dict[str, Any]]
    kept_menus: list[RecommendedMenu]
    rejections: list[dict[str, Any]]
    round_rejections: list[dict[str, Any]]
    avoid_hits: list[str]
    avoid_dropped: int
    fallback_notice: str | None
    # rerank / explain → 최종 결과
    agent_output: MenuRecommendationAgentOutput | None


# ---------------------------------------------------------------------------
# prioritize_inventory
# ---------------------------------------------------------------------------


def urgency_score(days_until_expiry: int | None, opened: bool, storage_type: str | None) -> int:
    """Rust `urgency_score`: D-0~3 100·90·80·70 (past due counts as D-0), D-4~7 50~35,
    D-8~14 20~14, D-15+ 10 minus 1 per 10 days (min 1), no expiry 0; opened +15, FREEZER −30."""
    d = days_until_expiry
    if d is None:
        base = 0
    elif d <= EXPIRING_SOON_DAYS:
        base = 100 - max(d, 0) * 10
    elif d <= 7:
        base = 50 - (d - 4) * 5
    elif d <= 14:
        base = 20 - (d - 8)
    else:
        base = max(10 - (d - 15) // 10, 1)
    if opened:
        base += URGENCY_OPENED_BONUS
    if isinstance(storage_type, str) and storage_type.upper() == "FREEZER":
        base -= URGENCY_FREEZER_PENALTY
    return base


def row_urgency(row: dict[str, Any]) -> int:
    """Urgency of a worker inventory row (the Rust value when sent, else computed)."""
    sent = row.get("urgency_score")
    if isinstance(sent, int) and not isinstance(sent, bool):
        return sent
    return urgency_score(
        row.get("days_until_expiry"), bool(row.get("opened")), row.get("storage_type")
    )


def is_expiring(row: dict[str, Any]) -> bool:
    days = row.get("days_until_expiry")
    return days is not None and days <= EXPIRING_SOON_DAYS


def sort_by_urgency(rows: list[dict[str, Any]]) -> list[dict[str, Any]]:
    """Rust `sort_by_urgency`: urgency desc, then days (none last), then id (stable)."""
    return sorted(
        rows,
        key=lambda r: (
            -row_urgency(r),
            r.get("days_until_expiry") is None,
            r.get("days_until_expiry") if r.get("days_until_expiry") is not None else 0,
            r["id"],
        ),
    )


def partition_expired(
    rows: list[dict[str, Any]], selected_ids: list[int]
) -> tuple[list[dict[str, Any]], list[dict[str, Any]]]:
    keep: list[dict[str, Any]] = []
    expired: list[dict[str, Any]] = []
    for row in rows:
        days = row.get("days_until_expiry")
        if row["id"] in selected_ids or days is None or days >= 0:
            keep.append(row)
        else:
            expired.append(row)
    return keep, expired


def expired_items_notice(expired: list[dict[str, Any]]) -> str | None:
    if not expired:
        return None
    names = [str(r.get("name") or "").strip()[:20] for r in expired[:3]]
    if len(expired) > 3:
        names.append(f"외 {len(expired) - 3}개")
    return f"유통기한이 지난 재료 {len(expired)}개는 추천에서 뺐어요(확인 필요): {', '.join(names)}"


def balance_by_category(rows: list[dict[str, Any]]) -> list[dict[str, Any]]:
    groups: dict[Any, list[dict[str, Any]]] = {}
    for row in rows:
        groups.setdefault(row.get("category"), []).append(row)
    out: list[dict[str, Any]] = []
    queues = list(groups.values())
    while any(queues):
        for q in queues:
            if q:
                out.append(q.pop(0))
    return out


def context_selected_ids(request_context: dict[str, Any]) -> list[int]:
    raw = request_context.get("selected_item_ids") or []
    return [i for i in raw if isinstance(i, int) and not isinstance(i, bool)]


def prioritize_inventory(
    inventory: list[dict[str, Any]], request_context: dict[str, Any]
) -> dict[str, Any]:
    """Urgency order, expired items out (unless selected, with notice), category balance when
    `prioritize_expiring` is false (Rust `prepare_inventory`)."""
    rows = [{**r, "urgency_score": row_urgency(r)} for r in inventory]
    keep, expired = partition_expired(sort_by_urgency(rows), context_selected_ids(request_context))
    if not request_context.get("prioritize_expiring", True):
        keep = balance_by_category(keep)
    notices = [n for n in [expired_items_notice(expired)] if n]
    return {"inventory": keep, "expired": expired, "notices": notices}


# ---------------------------------------------------------------------------
# build_context
# ---------------------------------------------------------------------------

_TITLE_BRACKET_RE = re.compile(r"\([^)]*\)|\[[^\]]*\]|\{[^}]*\}")


def normalize_title(title: str) -> str:
    """Rust `normalize_title`: lowercase, bracket contents removed, letters/digits only."""
    return "".join(c for c in _TITLE_BRACKET_RE.sub(" ", title.lower()) if c.isalnum())


def titles_overlap(a: str, b: str) -> bool:
    if not a or not b:
        return False
    if a == b:
        return True
    short, long = (a, b) if len(a) <= len(b) else (b, a)
    return len(short) >= 2 and short in long


def dedupe_titles(titles: list[str], max_count: int) -> list[str]:
    keys: list[str] = []
    out: list[str] = []
    for raw in titles:
        t = raw.strip()
        key = normalize_title(t)
        if not key or key in keys:
            continue
        keys.append(key)
        out.append(t)
        if len(out) >= max_count:
            break
    return out


def prompt_avoid_titles(recent: list[str], cooked: list[str]) -> list[str]:
    return [
        t[:PROMPT_TITLE_MAX_CHARS]
        for t in dedupe_titles([*cooked, *recent], RECENT_MENU_MAX_TITLES)
    ]


def _dumps(value: Any) -> str:
    return json.dumps(value, ensure_ascii=False)


def menu_history_prompt_rules(recent: list[str], cooked: list[str], excluded: list[str]) -> str:
    """Same wording as Rust `menu_history_prompt_rules`."""
    rules: list[str] = []
    titles = prompt_avoid_titles(recent, cooked)
    if titles:
        rules.append(
            f"- 최근 추천한 메뉴(피하기): {_dumps(titles)} — 같은 메뉴나 이름만 조금 다른 비슷한 "
            "메뉴는 추천하지 말고 다른 메뉴를 고르세요."
        )
    if excluded:
        rules.append(
            f"- 못 먹는 재료(알레르기·기피, 절대 사용 금지): {_dumps(list(excluded))} — 이 재료나 "
            "이 재료로 만든 재료가 보유 재료·부족 재료·양념 어디에든 들어가는 메뉴는 "
            "추천하지 마세요."
        )
    return "\n".join(rules)


def merge_avoid_ingredients(saved: list[str], requested: list[str]) -> list[str]:
    """Saved first, then requested; blank and case-insensitive duplicates dropped."""
    keys: set[str] = set()
    out: list[str] = []
    for raw in [*saved, *requested]:
        name = " ".join(str(raw).split())
        key = name.casefold()
        if not key or key in keys:
            continue
        keys.add(key)
        out.append(name)
    return out


def compact_row(row: dict[str, Any]) -> dict[str, Any]:
    """Rust `compact_row`: prompt row with `urgent`/`opened` only when true."""
    entry: dict[str, Any] = {
        "id": row["id"],
        "name": row["name"],
        "category": row.get("category"),
        "quantity": row.get("quantity"),
        "unit": row.get("unit"),
        "days_until_expiry": row.get("days_until_expiry"),
    }
    memo = row.get("memo")
    if isinstance(memo, str) and memo.strip():
        entry["memo"] = memo.strip()[:80]
    if is_expiring(row):
        entry["urgent"] = True
    if row.get("opened"):
        entry["opened"] = True
    return entry


def build_context(
    inventory: list[dict[str, Any]],
    request_context: dict[str, Any],
    *,
    recent_menus: list[str],
    recently_cooked: list[str],
    avoid_ingredients: list[str],
    max_items: int,
) -> dict[str, Any]:
    selected_ids = context_selected_ids(request_context)
    selected = [r for r in inventory if r["id"] in selected_ids]
    other = [r for r in inventory if r["id"] not in selected_ids]
    if max_items > 0:
        other = other[: max(0, max_items - len(selected))]
    avoid = merge_avoid_ingredients(
        avoid_ingredients, list(request_context.get("exclude_ingredients") or [])
    )
    return {
        "selected_ids": selected_ids,
        "selected_inventory": [compact_row(r) for r in selected],
        "other_inventory": [compact_row(r) for r in other],
        "avoid": avoid,
        "context_rules": menu_history_prompt_rules(recent_menus, recently_cooked, avoid),
    }


# ---------------------------------------------------------------------------
# generate (prompt only; the supervisor call lives in the node)
# ---------------------------------------------------------------------------


def regenerate_feedback(
    rejections: list[dict[str, Any]], kept_titles: list[str], repeat_titles: list[str]
) -> str:
    """Prompt section for the single regenerate pass."""
    lines = [
        "[다시 생성] 이전 답에서 아래 메뉴를 뺐어요. "
        "같은 이유에 걸리지 않는 다른 메뉴를 추천하세요."
    ]
    for r in rejections:
        names = ", ".join(r.get("names") or [])
        if r["reason"] == REJECT_AVOID:
            why = f"못 먹는 재료 사용({names})"
        else:
            why = f"냉장고 밖 재료 사용({names})" if names else "냉장고 재료를 쓰지 않음"
        lines.append(f"- {r['title']}: {why}")
    if repeat_titles:
        lines.append(f"- 최근 추천·요리한 메뉴와 겹침(피하기): {_dumps(repeat_titles)}")
    if kept_titles:
        lines.append(f"- 이미 고른 메뉴(다시 추천하지 마세요): {_dumps(kept_titles)}")
    return "\n".join(lines)


def build_generate_prompt(
    state: MenuGraphState, *, rules_text: str, feedback: str | None = None
) -> str:
    ctx = state["request_context"]
    fridge_only = bool(ctx.get("fridge_only"))
    if fridge_only:
        task_text = (
            "위 냉장고 재료와 기본 양념만으로 추가 장보기 없이 만들 수 있는 오늘의 메뉴 "
            "2~3개를 추천하고, 각 메뉴의 참고 레시피 링크와 냉장고 보유 재료 매칭, "
            "사용한 기본 양념(pantry_seasonings)을 정리해 주세요. 가격 조사는 생략하세요."
        )
        market_line = ""
    else:
        task_text = (
            "위 냉장고 재료를 활용해 오늘의 메뉴 2~3개를 추천하고, "
            "각 메뉴의 참고 레시피 링크, 냉장고 보유 재료 매칭, "
            "부족한 재료의 주변 마트·편의점 가격과 인터넷 쇼핑 가격을 모두 조사해 주세요."
        )
        market_line = f"선호 마트/쇼핑몰: {state.get('preferred_marts') or '지정 없음'}\n"
    selected = state.get("selected_inventory") or []
    other = state.get("other_inventory") or []
    if selected:
        inventory_block = (
            "★ 사용자가 직접 선택한 최우선 주재료"
            "(selected_inventory, 메뉴의 핵심 재료로 반드시 활용): "
            f"{_dumps(selected)}\n"
            "그 외 보유 식재료(other_inventory, 곁들임·부재료 후보, 긴급도순): "
            f"{_dumps(other)}"
        )
    else:
        inventory_block = (
            f"현재 냉장고 보유 식재료(긴급도순, urgent=임박·opened=개봉): {_dumps(other)}"
        )
    all_rules = rules_text
    if state.get("context_rules"):
        all_rules = f"{all_rules}\n{state['context_rules']}"
    prompt = (
        f"기준 지역: {state['resolved_region']}\n"
        f"{market_line}"
        f"요청 조건: {_dumps(ctx)}\n"
        f"{inventory_block}\n\n"
        f"{task_text}\n"
        f"{all_rules}"
    )
    if feedback:
        prompt = f"{prompt}\n\n{feedback}"
    return prompt


# ---------------------------------------------------------------------------
# verify_and_match
# ---------------------------------------------------------------------------


def _add_unique(target: list[str], value: str) -> None:
    if value and value not in target:
        target.append(value)


def _clean_options(options: list[Any]) -> list[Any]:
    from app.services.menu_agent import sanitize_url

    return [
        o.model_copy(
            update={
                "url": sanitize_url(o.url),
                "price_krw": None
                if o.price_krw is None
                else min(max(o.price_krw, 0), MAX_PRICE_KRW),
            }
        )
        for o in options
    ]


def verify_price_options(
    missing: list[MissingIngredient],
) -> tuple[list[MissingIngredient], int | None, int | None]:
    """Rust `verify_price_options`: sanitized options and min-price sums (None without prices)."""
    out: list[MissingIngredient] = []
    nearby = online = 0
    has_nearby = has_online = False
    for miss in missing:
        cn = _clean_options(miss.nearby_mart_options)
        co = _clean_options(miss.online_shopping_options)
        pn = [o.price_krw for o in cn if o.price_krw is not None]
        po = [o.price_krw for o in co if o.price_krw is not None]
        if pn:
            nearby += min(pn)
            has_nearby = True
        if po:
            online += min(po)
            has_online = True
        out.append(
            miss.model_copy(update={"nearby_mart_options": cn, "online_shopping_options": co})
        )
    return out, (nearby if has_nearby else None), (online if has_online else None)


def remapped_totals(
    menu: RecommendedMenu,
    moved: list[MissingIngredient],
    remaining: list[MissingIngredient],
    remaining_nearby: int | None,
    remaining_online: int | None,
) -> tuple[int | None, int | None]:
    """Rust `remapped_totals` (Phase 146): LLM totals minus moved items' min prices (floor 0)."""
    llm_nearby = menu.estimated_missing_cost_nearby_krw
    llm_online = menu.estimated_missing_cost_online_krw
    if not moved:
        return (
            llm_nearby if llm_nearby is not None else remaining_nearby,
            llm_online if llm_online is not None else remaining_online,
        )
    if not remaining:
        return None, None
    _, moved_nearby, moved_online = verify_price_options(moved)

    def minus(llm: int | None, moved_sum: int | None, fallback: int | None) -> int | None:
        if llm is None:
            return fallback
        return max(llm - (moved_sum or 0), 0)

    return (
        minus(llm_nearby, moved_nearby, remaining_nearby),
        minus(llm_online, moved_online, remaining_online),
    )


class _Matcher:
    def __init__(self, inventory: list[dict[str, Any]]) -> None:
        self.rows = inventory
        self.by_id = {row["id"]: row for row in inventory}

    def by_name_scored(self, name: str) -> tuple[int, dict[str, Any]] | None:
        found = im.best_match_scored(name, ((r["id"], r["name"]) for r in self.rows))
        if found is None:
            return None
        return found[0], self.by_id[found[1]]

    def by_name(self, name: str) -> dict[str, Any] | None:
        found = self.by_name_scored(name)
        return found[1] if found else None

    def find(self, ing: AvailableIngredient) -> dict[str, Any] | None:
        row = self.by_id.get(ing.matched_item_id) if ing.matched_item_id is not None else None
        if row is not None and im.compatible_for_llm_id(ing.name, row["name"]):
            return row
        return self.by_name(ing.name)


def _matched_ingredient(name: str, amount: str, row: dict[str, Any]) -> AvailableIngredient:
    return AvailableIngredient(
        name=name,
        required_amount=amount,
        matched_item_id=row["id"],
        fridge_quantity=row.get("quantity"),
        fridge_unit=row.get("unit"),
        days_until_expiry=row.get("days_until_expiry"),
    )


def verify_candidates(
    output: MenuRecommendationAgentOutput,
    inventory: list[dict[str, Any]],
    *,
    selected_ids: list[int],
    fridge_only: bool,
) -> list[dict[str, Any]]:
    """Rust `verify_and_match_output` per-menu step. Returns one candidate per menu:
    `{"menu", "non_fridge": [names], "has_fridge_item"}`; fridge-only violators are dropped
    later by `policy_filter`."""
    m = _Matcher(inventory)
    effective_selected = [i for i in dict.fromkeys(selected_ids) if i in m.by_id]
    candidates: list[dict[str, Any]] = []
    for menu in output.menus:
        avail: list[AvailableIngredient] = []
        pantry: list[str] = []
        non_fridge: list[str] = []
        for ing in menu.available_ingredients:
            row = m.find(ing)
            if row is not None:
                avail.append(_matched_ingredient(ing.name, ing.required_amount, row))
                continue
            staple = im.match_pantry_staple(ing.name)
            if fridge_only:
                if staple is not None:
                    _add_unique(pantry, staple)
                else:
                    non_fridge.append(ing.name)
                continue
            avail.append(AvailableIngredient(name=ing.name, required_amount=ing.required_amount))
        for raw in menu.pantry_seasonings:
            if not isinstance(raw, str) or not raw.strip():
                continue
            staple = im.match_pantry_staple(raw)
            if staple is not None:
                _add_unique(pantry, staple)
                continue
            if fridge_only:
                row = m.by_name(raw)
                if row is None:
                    non_fridge.append(raw.strip())
                elif all(a.matched_item_id != row["id"] for a in avail):
                    avail.append(_matched_ingredient(raw.strip()[:150], "적당량", row))
        if fridge_only:
            for miss in menu.missing_ingredients:
                staple = im.match_pantry_staple(miss.name)
                if staple is not None:
                    _add_unique(pantry, staple)
                    continue
                row = m.by_name(miss.name)
                if row is None:
                    non_fridge.append(miss.name)
                elif all(a.matched_item_id != row["id"] for a in avail):
                    avail.append(_matched_ingredient(miss.name, miss.required_amount, row))
            missing: list[MissingIngredient] = []
            nearby_total = online_total = None
        else:
            remaining: list[MissingIngredient] = []
            moved: list[MissingIngredient] = []
            for miss in menu.missing_ingredients:
                found = m.by_name_scored(miss.name)
                if (
                    found is not None
                    and found[0] >= REMAP_MIN_SCORE
                    and not im.amount_exceeds_stock(
                        miss.required_amount, found[1].get("quantity") or 0.0, found[1].get("unit")
                    )
                ):
                    moved.append(miss)
                    row = found[1]
                    if all(a.matched_item_id != row["id"] for a in avail):
                        avail.append(_matched_ingredient(miss.name, miss.required_amount, row))
                else:
                    remaining.append(miss)
            missing, cn, co = verify_price_options(remaining)
            nearby_total, online_total = remapped_totals(menu, moved, missing, cn, co)
        used_ids = {a.matched_item_id for a in avail if a.matched_item_id is not None}
        used_selected = [m.by_id[i]["name"] for i in effective_selected if i in used_ids]
        from app.services.menu_agent import sanitize_url

        verified = menu.model_copy(
            update={
                "recipe_url": sanitize_url(menu.recipe_url),
                "available_ingredients": avail,
                "missing_ingredients": missing,
                "pantry_seasonings": pantry[:MAX_PANTRY_SEASONINGS],
                "used_selected_items": used_selected,
                "estimated_missing_cost_nearby_krw": nearby_total,
                "estimated_missing_cost_online_krw": online_total,
            }
        )
        candidates.append(
            {
                "menu": verified,
                "non_fridge": non_fridge,
                "has_fridge_item": bool(used_ids),
            }
        )
    return candidates


# ---------------------------------------------------------------------------
# policy_filter
# ---------------------------------------------------------------------------


def excluded_hit(
    menu: RecommendedMenu, inventory: list[dict[str, Any]], excluded: list[str]
) -> str | None:
    """Rust `excluded_hit`: first avoid name found in owned (incl. matched fridge item names),
    missing ingredients or seasonings."""
    if not excluded:
        return None
    by_id = {r["id"]: r for r in inventory}
    names: list[str] = []
    for a in menu.available_ingredients:
        names.append(a.name)
        row = by_id.get(a.matched_item_id) if a.matched_item_id is not None else None
        if row is not None:
            names.append(row["name"])
    names.extend(m.name for m in menu.missing_ingredients)
    names.extend(menu.pantry_seasonings)
    for ex in excluded:
        if any(im.avoid_hit(ex, n) for n in names):
            return ex
    return None


def excluded_menus_notice(hit_names: list[str], dropped: int) -> str | None:
    if dropped == 0:
        return None
    names = [n[:20] for n in hit_names[:3]]
    if len(hit_names) > 3:
        names.append(f"외 {len(hit_names) - 3}개")
    return f"못 먹는 재료({', '.join(names)})가 들어간 메뉴 {dropped}개를 뺐어요"


def policy_filter(
    candidates: list[dict[str, Any]],
    inventory: list[dict[str, Any]],
    *,
    avoid: list[str],
    fridge_only: bool,
    previous_kept: list[RecommendedMenu] | None = None,
) -> dict[str, Any]:
    """Drop fridge-only violators and menus with avoid ingredients; menus repeating an already
    kept title (from the previous round) are skipped. Returns kept menus (previous first) and
    this round's rejections."""
    kept = list(previous_kept or [])
    # 앞 차례에서 고른 메뉴와 같은 이름만 건너뛴다(한 차례 안의 중복은 Rust처럼 그대로 둔다).
    previous_keys = {normalize_title(k.title) for k in kept}
    rejections: list[dict[str, Any]] = []
    hits: list[str] = []
    for index, cand in enumerate(candidates):
        menu: RecommendedMenu = cand["menu"]
        if fridge_only and (cand["non_fridge"] or not cand["has_fridge_item"]):
            # Phase 119: 메뉴 이름(가구 재고 기반)은 로그에 남기지 않는다.
            logger.info(
                "fridge_only: dropped menu #%d (violates=%s, has_fridge_item=%s)",
                index,
                bool(cand["non_fridge"]),
                cand["has_fridge_item"],
            )
            rejections.append(
                {"title": menu.title, "reason": REJECT_NON_FRIDGE, "names": cand["non_fridge"][:5]}
            )
            continue
        hit = excluded_hit(menu, inventory, avoid)
        if hit is not None:
            rejections.append({"title": menu.title, "reason": REJECT_AVOID, "names": [hit]})
            hits.append(hit)
            continue
        if previous_keys and normalize_title(menu.title) in previous_keys:
            continue
        kept.append(menu)
    return {"kept_menus": kept, "round_rejections": rejections, "avoid_hits": hits}


def should_regenerate(
    *,
    kept_count: int,
    generations: int,
    round_rejections: list[dict[str, Any]],
    raw_menu_count: int,
    budget_ok: bool,
) -> bool:
    """Conditional edge after `policy_filter`: one more `generate` only when fewer than
    `MIN_USABLE_MENUS` menus are usable, this round rejected something (or produced nothing),
    no regenerate has run yet and the deadline / LLM-call budget allows it."""
    return (
        kept_count < MIN_USABLE_MENUS
        and generations <= MAX_REGENERATIONS
        and (bool(round_rejections) or raw_menu_count == 0)
        and budget_ok
    )


# ---------------------------------------------------------------------------
# rerank / explain
# ---------------------------------------------------------------------------


def _expiring_rows(menu: RecommendedMenu, by_id: dict[Any, dict[str, Any]]) -> list[dict[str, Any]]:
    out: list[dict[str, Any]] = []
    for a in menu.available_ingredients:
        row = by_id.get(a.matched_item_id) if a.matched_item_id is not None else None
        if row is not None and is_expiring(row) and all(o["id"] != row["id"] for o in out):
            out.append(row)
    return out


def repeat_rank(title: str, recent: list[str], cooked: list[str]) -> int:
    """0 = new, 1 = overlaps a recent recommendation, 2 = cooked within 3 days."""
    key = normalize_title(title)
    if any(titles_overlap(key, normalize_title(t)) for t in cooked):
        return 2
    if any(titles_overlap(key, normalize_title(t)) for t in recent):
        return 1
    return 0


def rerank(
    menus: list[RecommendedMenu],
    inventory: list[dict[str, Any]],
    *,
    selected_ids: list[int],
    prioritize_expiring: bool,
    recent: list[str],
    cooked: list[str],
    fallback_notice: str | None,
) -> tuple[list[RecommendedMenu], str | None]:
    """Selected-first (and expiring coverage when prioritizing), then repeats to the back."""
    by_id = {r["id"]: r for r in inventory}
    effective_selected = [i for i in dict.fromkeys(selected_ids) if i in by_id]
    ordered = list(menus)
    if prioritize_expiring:
        ordered.sort(
            key=lambda mm: (
                -len(mm.used_selected_items),
                -sum(max(row_urgency(r), 1) for r in _expiring_rows(mm, by_id)),
            )
        )
    elif effective_selected:
        ordered.sort(key=lambda mm: -len(mm.used_selected_items))
    if (
        effective_selected
        and fallback_notice is None
        and any(not mm.used_selected_items for mm in ordered)
    ):
        fallback_notice = DEFAULT_FALLBACK_NOTICE
    if recent or cooked:
        ordered.sort(key=lambda mm: repeat_rank(mm.title, recent, cooked))
    return ordered, fallback_notice


def _d_label(days: int) -> str:
    if days == 0:
        return "D-Day"
    return f"D-{days}" if days > 0 else f"D+{-days}"


def _name_list(names: list[str], take: int, name_max: int) -> str:
    text = ", ".join(n.strip()[:name_max] for n in names[:take])
    if len(names) > take:
        text += f" +{len(names) - take}"
    return text


def _reason_parts(menu: RecommendedMenu, by_id: dict[Any, dict[str, Any]]) -> list[list[str]]:
    parts: list[list[str]] = []
    expiring = sorted(
        _expiring_rows(menu, by_id),
        key=lambda r: r["days_until_expiry"] if r.get("days_until_expiry") is not None else 1 << 62,
    )
    if expiring:
        labeled = [
            f"{str(r['name']).strip()[:10]} {_d_label(r.get('days_until_expiry') or 0)}"
            for r in expiring
        ]
        parts.append([f"임박 재료 활용 · {_name_list(labeled, k, 20)}" for k in (2, 1)])
    if menu.used_selected_items:
        parts.append(
            [f"고른 재료 사용 · {_name_list(menu.used_selected_items, k, 10)}" for k in (2, 1)]
        )
    if not menu.missing_ingredients and any(
        a.matched_item_id is not None for a in menu.available_ingredients
    ):
        parts.append(["냉장고 재료만"])
    if menu.cook_minutes is not None and menu.cook_minutes <= SHORT_COOK_MINUTES:
        parts.append([f"{menu.cook_minutes}분 요리"])
    return parts


def build_reason_line(menu: RecommendedMenu, inventory: list[dict[str, Any]]) -> str | None:
    """Rust `build_reason_line`: first one or two reasons joined by ` · `, at most 40 chars."""
    by_id = {r["id"]: r for r in inventory}
    parts = _reason_parts(menu, by_id)
    if not parts:
        return None

    def fits(s: str) -> bool:
        return len(s) <= REASON_LINE_MAX_CHARS

    for a in parts[0]:
        if len(parts) > 1:
            for b in parts[1]:
                if fits(f"{a} · {b}"):
                    return f"{a} · {b}"
        if fits(a):
            return a
    return parts[0][-1][:REASON_LINE_MAX_CHARS]


def explain(menus: list[RecommendedMenu], inventory: list[dict[str, Any]]) -> list[RecommendedMenu]:
    by_id = {r["id"]: r for r in inventory}
    out: list[RecommendedMenu] = []
    for menu in menus:
        used = [r["name"] for r in _expiring_rows(menu, by_id)]
        updated = menu.model_copy(
            update={"used_expiring_items": used, "expiring_used_count": len(used)}
        )
        out.append(
            updated.model_copy(update={"reason_line": build_reason_line(updated, inventory)})
        )
    return out


# ---------------------------------------------------------------------------
# Graph assembly
# ---------------------------------------------------------------------------


def compile_menu_graph(
    *,
    invoke_supervisor: Callable[[str], MenuRecommendationAgentOutput],
    rules_text_for: Callable[[bool, bool], str],
    max_inventory_items: int,
    can_regenerate: Callable[[], bool] | None = None,
    verify_youtube: Callable[[list[RecommendedMenu]], list[RecommendedMenu]] | None = None,
) -> Any:
    """Compile the Phase 146 StateGraph (lazy langgraph import).

    - `invoke_supervisor(prompt)` runs the DeepAgents supervisor and parses its output.
    - `rules_text_for(fridge_only, has_selected)` returns the Phase 23 prompt rules.
    - `can_regenerate()` reports whether the deadline / LLM-call budget allows one more pass.
    - `verify_youtube(menus)` applies the YouTube check (the worker leaves it to Rust).
    """
    from langgraph.graph import END, START, StateGraph

    def node_prioritize(state: MenuGraphState) -> dict[str, Any]:
        out = prioritize_inventory(state.get("inventory") or [], state["request_context"])
        return {
            "inventory": out["inventory"],
            "expired": out["expired"],
            "notices": [*(state.get("notices") or []), *out["notices"]],
            "generations": 0,
            "kept_menus": [],
            "rejections": [],
            "avoid_hits": [],
            "avoid_dropped": 0,
            "route": state.get("route"),
        }

    def node_build_context(state: MenuGraphState) -> dict[str, Any]:
        return build_context(
            state["inventory"],
            state["request_context"],
            recent_menus=list(state.get("recent_menus") or []),
            recently_cooked=list(state.get("recently_cooked") or []),
            avoid_ingredients=list(state.get("avoid_ingredients") or []),
            max_items=max_inventory_items,
        )

    def node_generate(state: MenuGraphState) -> dict[str, Any]:
        ctx = state["request_context"]
        generations = int(state.get("generations") or 0)
        feedback = None
        if generations > 0:
            kept = state.get("kept_menus") or []
            repeats = [
                m.title
                for m in kept
                if repeat_rank(
                    m.title,
                    list(state.get("recent_menus") or []),
                    list(state.get("recently_cooked") or []),
                )
            ]
            feedback = regenerate_feedback(
                list(state.get("rejections") or []), [m.title for m in kept], repeats
            )
        prompt = build_generate_prompt(
            state,
            rules_text=rules_text_for(
                bool(ctx.get("fridge_only")), bool(state.get("selected_inventory"))
            ),
            feedback=feedback,
        )
        return {"raw_output": invoke_supervisor(prompt), "generations": generations + 1}

    def node_verify(state: MenuGraphState) -> dict[str, Any]:
        raw = state.get("raw_output")
        if raw is None:
            from app.core.errors import AppError

            raise AppError("AI_EMPTY_RESULT", "메뉴 추천 결과를 생성하지 못했습니다.", 502)
        ctx = state["request_context"]
        candidates = verify_candidates(
            raw,
            state["inventory"],
            selected_ids=list(state.get("selected_ids") or []),
            fridge_only=bool(ctx.get("fridge_only")),
        )
        if verify_youtube is not None:
            checked = verify_youtube([c["menu"] for c in candidates])
            for cand, menu in zip(candidates, checked, strict=True):
                cand["menu"] = menu
        notice = state.get("fallback_notice")
        return {
            "candidates": candidates,
            "fallback_notice": notice if notice is not None else raw.fallback_notice,
        }

    def node_policy(state: MenuGraphState) -> dict[str, Any]:
        out = policy_filter(
            state.get("candidates") or [],
            state["inventory"],
            avoid=list(state.get("avoid") or []),
            fridge_only=bool(state["request_context"].get("fridge_only")),
            previous_kept=list(state.get("kept_menus") or []),
        )
        hits = list(state.get("avoid_hits") or [])
        for h in out["avoid_hits"]:
            if h not in hits:
                hits.append(h)
        return {
            "kept_menus": out["kept_menus"],
            "round_rejections": out["round_rejections"],
            "rejections": [*(state.get("rejections") or []), *out["round_rejections"]],
            "avoid_hits": hits,
            "avoid_dropped": int(state.get("avoid_dropped") or 0) + len(out["avoid_hits"]),
        }

    def route_after_policy(state: MenuGraphState) -> str:
        raw = state.get("raw_output")
        regenerate = should_regenerate(
            kept_count=len(state.get("kept_menus") or []),
            generations=int(state.get("generations") or 0),
            round_rejections=list(state.get("round_rejections") or []),
            raw_menu_count=len(raw.menus) if raw is not None else 0,
            budget_ok=can_regenerate() if can_regenerate is not None else True,
        )
        return NODE_GENERATE if regenerate else NODE_RERANK

    def node_rerank(state: MenuGraphState) -> dict[str, Any]:
        ctx = state["request_context"]
        menus, notice = rerank(
            list(state.get("kept_menus") or []),
            state["inventory"],
            selected_ids=list(state.get("selected_ids") or []),
            prioritize_expiring=bool(ctx.get("prioritize_expiring", True)),
            recent=list(state.get("recent_menus") or []),
            cooked=list(state.get("recently_cooked") or []),
            fallback_notice=state.get("fallback_notice"),
        )
        return {"kept_menus": menus, "fallback_notice": notice}

    def node_explain(state: MenuGraphState) -> dict[str, Any]:
        ctx = state["request_context"]
        menus = explain(list(state.get("kept_menus") or []), state["inventory"])
        by_id = {r["id"]: r for r in state["inventory"]}
        selected = [i for i in dict.fromkeys(state.get("selected_ids") or []) if i in by_id]
        notices = list(state.get("notices") or [])
        avoid_notice = excluded_menus_notice(
            list(state.get("avoid_hits") or []), int(state.get("avoid_dropped") or 0)
        )
        if avoid_notice and avoid_notice not in notices:
            notices.append(avoid_notice)
        raw = state.get("raw_output")
        output = MenuRecommendationAgentOutput(
            resolved_region=(raw.resolved_region if raw is not None else None)
            or state["resolved_region"],
            fridge_only=bool(ctx.get("fridge_only")),
            selected_item_ids=selected,
            selected_item_names=[by_id[i]["name"] for i in selected],
            fallback_notice=state.get("fallback_notice"),
            menus=menus,
        )
        return {"agent_output": output, "notices": notices}

    builder = StateGraph(MenuGraphState)
    builder.add_node(NODE_PRIORITIZE, node_prioritize)
    builder.add_node(NODE_BUILD_CONTEXT, node_build_context)
    builder.add_node(NODE_GENERATE, node_generate)
    builder.add_node(NODE_VERIFY, node_verify)
    builder.add_node(NODE_POLICY, node_policy)
    builder.add_node(NODE_RERANK, node_rerank)
    builder.add_node(NODE_EXPLAIN, node_explain)
    builder.add_edge(START, NODE_PRIORITIZE)
    builder.add_edge(NODE_PRIORITIZE, NODE_BUILD_CONTEXT)
    builder.add_edge(NODE_BUILD_CONTEXT, NODE_GENERATE)
    builder.add_edge(NODE_GENERATE, NODE_VERIFY)
    builder.add_edge(NODE_VERIFY, NODE_POLICY)
    builder.add_conditional_edges(
        NODE_POLICY, route_after_policy, {NODE_GENERATE: NODE_GENERATE, NODE_RERANK: NODE_RERANK}
    )
    builder.add_edge(NODE_RERANK, NODE_EXPLAIN)
    builder.add_edge(NODE_EXPLAIN, END)
    return builder.compile()
