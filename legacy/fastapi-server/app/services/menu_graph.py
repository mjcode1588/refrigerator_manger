"""Phase 146: menu recommendation algorithm as LangGraph nodes (Python AI worker).

Graph (compiled by `compile_menu_graph`, lazily importing langgraph) — Phase 268 기준:

    START → prioritize_inventory → build_context → candidate_dishes → route_decision → generate
          → verify_and_match → policy_filter
          → (usable menus < 2, something was rejected, one regenerate left, budget left)
              ? generate (with feedback, one tier higher) : rerank → explain → attach_links → END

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

Phase 148 (cost optimization): a `route_decision` node between `build_context` and `generate`
picks an execution tier (`lite` / `standard`, `decide_route` rule table), and the single
regenerate runs one tier higher (`lite → standard`). Phase 268: the `deep` tier (DeepAgents
supervisor) and the optional decision model are gone; without a `decide` callable the route
stays `None` and generation runs at `standard`.

    START → prioritize_inventory → build_context → route_decision → generate → verify_and_match
          → policy_filter → (regenerate once, one tier higher) | rerank
          → explain → END

Phase 263 (가격 정보 삭제): `rerank` 뒤의 조건부 `price_lookup` 노드(daiso-mcp 편의점 상품 조회 +
Gemini 가격 검색)와 가격 후보·합계 계산(`verify_price_options`·`remapped_totals`·
`fill_moved_search_links`)을 지웠다. 부족 재료는 이름·필요량·분류만 남는다.

Phase 150 (algorithm 3, same rules as the Rust final verification and fast path):
- `verify_and_match`: owned ingredients whose fridge amount is known to be short (same unit
  family) get `insufficient: true` (Rust `matched_ingredient`);
- `policy_filter`: menus clearly longer than `max_cook_minutes` (C > M × 1.2 and C > M + 10;
  no cook time → kept) are dropped with a regenerate reason and the notice
  `조리 시간이 긴 메뉴 N개를 뺐어요`; a round whose ≥3 menus share one dish type adds
  `다른 종류도 섞어 주세요` to the regenerate feedback (only when a regenerate runs anyway);
- `rerank`: `dish_type` from the shared table, `cooked_dish_types` (household cooking history of
  the last 60 days) as the last tie-breaker, then the top-two diversity swap;
- `explain`: `양 부족 가능` appended to the reason line when it still fits 40 chars.

Phase 164 (menu feedback, same rules as Rust `menu_history`):
- worker request `disliked_menus` (menus rated `별로예요` in the last 60 days) → `build_context`
  prompt rule `- 싫어한 메뉴(피하기): [...]` and `rerank` repeat rank 3 (behind menus cooked
  within 3 days);
- worker request `liked_dish_types` ({dish type: likes in the last 180 days}) → each like adds
  `LIKED_DISH_TYPE_WEIGHT` to the `cooked_dish_types` tie-break count.

Phase 249 (실제로 없는 요리 막기, Rust `menu_history`·`agent`와 같은 규칙):
- `build_context`: 그대로 먹는 재료(과일·간식·음료, `ingredient_match.is_eat_as_is`)를 요리 재료
  뒤로 보내고 `urgent` 대신 `as_is`로 표시한다(사용자가 고른 품목은 그대로).
- 생성 프롬프트: 실제로 있는 요리·평범한 이름, 임박 재료는 어울릴 때만(`menu_agent`의
  `URGENCY_PROMPT_RULE`·`REAL_DISH_PROMPT_RULE`·`AS_IS_PROMPT_RULE`·`RESEARCH_DISH_RULE`).
- `policy_filter`: 사유 코드 `unreal_dish` — 그대로 먹는 재료에 조리법을 붙인 제목, 재료 3개
  이상을 늘어놓은 제목(`ingredient_match.unreal_title_reason`). 걸린 메뉴는 빼 두고
  (`unreal_held`) 다시 만들기 안내에 사유를 싣는다.
- `rerank`: 걸리지 않은 메뉴가 2개보다 적으면 걸러 둔 재료 나열 제목을 2개까지, 하나도 없으면
  3개까지(없으면 첫 메뉴 하나) 되살린다(`restore_unreal_held`, 마지막 차례 것부터) — 이 규칙
  때문에 메뉴가 0개가 되지는 않는다. 임박 재료 점수·이유 줄에는 그대로 먹는 재료를 넣지 않는다.

Phase 250 (실제 요리 목록에서 고르기, Rust `dish_catalog.rs`와 같은 규칙):
- 새 노드 `candidate_dishes`(`build_context` 다음): 실제 요리 목록(`dish_catalog.json`)에서
  냉장고 재료로 만들 수 있는 요리를 LLM 없이 고른다(`dish_candidates`, 최대 12개).

    START → prioritize_inventory → build_context → candidate_dishes → route_decision → generate …

- 생성 프롬프트: 후보가 있으면 후보 구역(`dish_catalog.candidates_block`, Phase 256: 재고 뒤)과
  후보에서 고르라는 할 일 문장·규칙을 넣는다.
  모델은 이름을 짓지 않고 후보에서 고른다. 후보가 없으면 프롬프트는 Phase 249와 같다.
- `policy_filter`: 목록의 요리(`dish_catalog.in_catalog`)는 재료 나열 제목(`ingredient_list`)
  검사를 받지 않는다(`참치 두부 김치찌개`). 목록에 없다는 이유만으로 빼지는 않는다.
- `rerank`: 고른 재료 수와 임박 재료 점수가 같으면 목록의 요리를 앞에 둔다(동점 처리).
- 실행 요약: `catalog {candidates, in_catalog, off_catalog}` (수치만).

Phase 251 (지어낸 메뉴만 남지 않게, Rust `dish_catalog.rs`·`menu_history.rs`와 같은 규칙):
- 후보 점수: 40분을 넘는 요리는 넘는 3분마다 1점을 더 뺀다(최대 9점, 90분을 넘으면 10분마다
  1점 더 — `dish_minutes_penalty`).
  못 먹는 재료의 `매콤`도 매운 음식으로 보고, `매운탕`이 들어간 낱말은 보지 않는다.
- `rerank`: 다시 만든 뒤에도 걸리지 않은 메뉴가 하나도 없으면, 걸린 메뉴를 되살리는 대신 실제
  요리 목록의 후보(주재료가 모두 냉장고에 있는 것)로 메뉴를 2개까지 만든다
  (`catalog_fallback_menus`, LLM 호출 없음). 안내 문구(`CATALOG_FALLBACK_NOTICE`)는 `notices`로
  나가고, 실행 요약에 `fallback.catalog_fallback`(true)이 생긴다. 만들 수 있는 후보가 없으면
  Phase 249 그대로(걸린 메뉴를 되살린다). 못 먹는 재료가 부재료에라도 걸리는 요리·`별로예요`를
  준 메뉴는 만들지 않고, 이유 줄에 `냉장고 재료만`을 쓰지 않으며, 안내 문구는 맨 앞에 둔다.

Phase 268 (고른 뒤 링크 찾기, Rust `links.rs`·`agent.rs attach_recipe_links` 와 같은 규칙):
- 새 노드 `attach_links`(`explain` 다음, 마지막 노드): 마지막 메뉴(검증·정책·채우기·정렬이 끝난 것)
  가운데 레시피 링크가 비었거나 검색 페이지인 메뉴의 제목으로 검색을 **한 번** 해 링크를 붙인다
  (`menu_links.attach_links`, LLM 합성 없음). 실제 요리 목록으로 대신 만들거나 채운 메뉴도 같다.

    … → policy_filter → (regenerate once) | rerank → explain → attach_links → END

- 후보가 3개 이상인 요청의 `generate` 는 검색하지 않는다(프롬프트에 웹검색 글이 없다). 후보 없이
  만드는 요청만 전과 같이 standard 등급에서 재료 이름으로 먼저 검색하고(`research_before_pick`),
  그 실행의 `attach_links` 는 또 검색하지 않는다.
- 고른 뒤 검색은 등급과 상관없이 한다(lite 포함 — 등급은 고르기 전 검색의 차이다). 마감이 가까워
  lite 로 간 실행만 하지 않는다. 남은 검색이 예비분 이하면(`ai_quota.search_quota_low`,
  `AI_LINK_SEARCH_RESERVE`) 어느 등급도 건너뛴다. 목록의 요리에 붙인 링크는 24시간 기억한다
  (`menu_links.LINK_CACHE`).
- 실제 요리 목록으로 대신 만든 메뉴는 출처 표기(`만개의레시피 검색`)를 그대로 두고 만개의레시피
  주소만 붙인다(앱이 그 표기로 대신 만든 메뉴를 알아본다).
- 실행 요약: `links {searched, cached, attached, skipped_quota}` (수치만).
- `deep` 등급(DeepAgents 총괄 에이전트)은 지웠다 — Phase 194 부터 어느 설정으로도 고르지 않았다.

Phase 252 (메뉴가 하나도 없을 때도, Rust `menu_history.rs` `catalog_fallback` 과 같은 규칙):
- `rerank`: 걸린 메뉴가 없어도 쓸 메뉴가 하나도 없으면(못 먹는 재료·조리 시간·냉장고 재료 전용
  검증으로 모두 빠졌거나, 다시 만든 뒤에도 모델이 메뉴를 내지 않음) 같은 방법으로 실제 요리
  목록의 후보에서 메뉴를 만든다(같은 안내 문구). 만들 수 있는 후보가 없으면 예전처럼 메뉴 0개로
  끝난다(워커는 냉장고 재료 전용이면 422, 아니면 빈 결과 → Rust 가 fast 로 대체).
- 실행 요약: 대신 만든 실행에 `fallback.catalog_fallback_reason` — `all_unreal`(모두 실제로 없는
  요리 이름) 또는 `no_menu`(메뉴 0개).
"""

from __future__ import annotations

import json
import logging
import re
import time
from collections.abc import Callable, Mapping, Sequence
from dataclasses import dataclass, field
from functools import lru_cache
from typing import Any, TypedDict

from app.schemas.menu_recommendation import (
    NEUTRAL_REGION,
    REASON_LINE_MAX_CHARS,
    AvailableIngredient,
    MenuRecommendationAgentOutput,
    MissingIngredient,
    RecommendedMenu,
)
from app.services import dish_catalog
from app.services import ingredient_match as im

logger = logging.getLogger(__name__)

# Node names (Phase 148: `route_decision` between BUILD_CONTEXT and GENERATE).
# Phase 263: 가격 정보를 없앴다 — RERANK 와 EXPLAIN 사이의 `price_lookup` 노드를 지웠다.
NODE_PRIORITIZE = "prioritize_inventory"
NODE_BUILD_CONTEXT = "build_context"
# Phase 250: 실제 요리 목록에서 후보를 고르는 노드(LLM 호출 없음)
NODE_CANDIDATES = "candidate_dishes"
NODE_ROUTE = "route_decision"
NODE_GENERATE = "generate"
NODE_VERIFY = "verify_and_match"
NODE_POLICY = "policy_filter"
NODE_RERANK = "rerank"
NODE_EXPLAIN = "explain"
# Phase 268: 마지막 메뉴의 레시피 링크 찾기(LLM 합성 없음, 검색은 많아야 한 번)
NODE_ATTACH_LINKS = "attach_links"
GRAPH_NODES: tuple[str, ...] = (
    NODE_PRIORITIZE,
    NODE_BUILD_CONTEXT,
    NODE_CANDIDATES,
    NODE_ROUTE,
    NODE_GENERATE,
    NODE_VERIFY,
    NODE_POLICY,
    NODE_RERANK,
    NODE_EXPLAIN,
    NODE_ATTACH_LINKS,
)

EXPIRING_SOON_DAYS = 3
URGENCY_OPENED_BONUS = 15
URGENCY_FREEZER_PENALTY = 30
RECENT_MENU_MAX_TITLES = 15
# Phase 164: Rust `LIKED_DISH_TYPE_WEIGHT`, `DISLIKED_MENU_MAX_TITLES`
LIKED_DISH_TYPE_WEIGHT = 2
DISLIKED_MENU_MAX_TITLES = 50
PROMPT_TITLE_MAX_CHARS = 40
SHORT_COOK_MINUTES = 15
MAX_PANTRY_SEASONINGS = 12
# Phase 228: 메뉴 하나의 부족 재료 개수 상한 (Rust `MAX_MISSING_INGREDIENTS` = 워커 목록 상한 20)
MAX_MISSING_INGREDIENTS = 20
REMAP_MIN_SCORE = 85
# 재생성 분기: 쓸 수 있는 메뉴가 이보다 적으면 한 번만 다시 생성
MIN_USABLE_MENUS = 2
MAX_REGENERATIONS = 1
DEFAULT_FALLBACK_NOTICE = (
    "선택한 재료만으로 메뉴 구성이 제한되어 냉장고 내 다른 보유 재료를 함께 활용했어요."
)

REJECT_AVOID = "avoid_ingredient"
REJECT_NON_FRIDGE = "non_fridge_ingredient"
# Phase 150: 조리 시간 조건 초과 (C > M × 1.2 그리고 C > M + 10)
REJECT_COOK_TIME = "cook_time_over"
# Phase 249: 실제로 없는 요리 이름(그대로 먹는 재료 + 조리법, 재료 3개 이상 나열)
REJECT_UNREAL = "unreal_dish"
COOK_TIME_RATIO_TENTHS = 12
COOK_TIME_MARGIN_MINUTES = 10
# Phase 150: 이유 줄에 붙이는 양 부족 조각, 같은 종류 재생성 피드백
INSUFFICIENT_REASON = "양 부족 가능"
MIX_DISH_TYPES_FEEDBACK = "다른 종류도 섞어 주세요"
# Phase 249: 다시 생성할 때 붙이는 사유·안내 (실제로 없는 요리 이름)
# Phase 256: 요리 이름 예시와 그대로 먹는 재료 낱말을 뺐다. 후보가 남아 있지 않을 때만 붙인다.
UNREAL_RETRY_FEEDBACK = (
    "- 레시피 사이트에 그 이름으로 올라 있는 흔한 가정식을 그 요리의 평범한 이름으로 다시 "
    "추천하세요."
)
# Phase 256: 실제로 없는 요리 이름으로 뺀 메뉴는 제목을 되풀이하지 않고 수만 적는다(지어낸 제목을
# 다시 보여 주면 모델이 그 제목을 고쳐 쓰려 든다). `- 실제 요리 이름이 아닌 메뉴 2개를 뺐어요.`
UNREAL_COUNT_FEEDBACK_HEAD = "- 실제 요리 이름이 아닌 메뉴 "
UNREAL_COUNT_FEEDBACK_TAIL = "개를 뺐어요."
# 남은 후보가 있으면 같은 줄에 잇는다(이름은 목록의 말이다)
UNREAL_REMAINING_CANDIDATES_HEAD = " 남은 후보에서 고르세요: "
SAME_DISH_TYPE_MIN_MENUS = 3


class MenuGraphState(TypedDict, total=False):
    # 입력 (워커 요청)
    inventory: list[dict[str, Any]]
    request_context: dict[str, Any]
    # Phase 261: 동네 기능을 없앴다 — `resolved_region`·`preferred_marts` 칸이 없다(그래프는 지역도
    # 단골 마트도 쓰지 않는다)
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
    # Phase 267: 후보에 쓰이지 않아 프롬프트에 이름만 적는 품목
    other_names: list[str]
    context_rules: str
    avoid: list[str]
    # Phase 250: candidate_dishes — 실제 요리 목록에서 고른 후보(`dish_candidates` 결과)
    dish_candidates: list[dict[str, Any]]
    # Phase 148: route_decision 결과 {"tier", "reason", "decided_by", "escalated_from"?}
    # (결정 노드가 없으면 None — Phase 146 동작). Phase 263: 가격 조사 칸은 없앴다
    # Phase 152: + "allowed"(허용 등급), "limit"(lite 를 고른 한도·마감 사유 또는 None)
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
    # Phase 150: 조리 시간 초과로 뺀 메뉴 수, 이번 차례 메뉴가 모두 같은 종류면 그 종류,
    # 최근 60일 요리 기록의 종류 빈도 (워커 요청 `cooked_dish_types`)
    cook_dropped: int
    same_dish_type: str | None
    cooked_dish_types: dict[str, int]
    # Phase 249: 실제로 없는 요리 이름으로 걸러 둔 메뉴 [{"menu", "kind"}] + 걸린 차례 "round"
    # (쓸 메뉴가 모자랄 때만 rerank 가 되살린다)와 그렇게 되살린 수
    unreal_held: list[dict[str, Any]]
    unreal_kept: int
    # Phase 251: 실제 요리 목록의 후보로 대신 만든 메뉴 수(모두 걸렸을 때만 0보다 크다)
    catalog_fallback: int
    # Phase 252: 대신 만든 사유 코드(`all_unreal`·`no_menu`, 대신 만들지 않았으면 None)
    catalog_fallback_reason: str | None
    # Phase 257: 응답 형식의 `catalog_title` 로 (후보에서 고른 메뉴 수, 후보 밖 메뉴 수) — 그 칸을
    # 요구한 실행에서만 세고(`catalog_choice`), 다시 생성한 차례까지 더한다
    catalog_choice: bool
    # Phase 257: 이번 차례(마지막 생성)의 호출이 그 칸이 있는 형식이었는지 — 차례마다 새로 적는다
    # (`catalog_choice` 는 한 번이라도 그랬으면 True 로 남아 실행 요약의 키를 만든다)
    catalog_choice_now: bool
    catalog_picked: int
    catalog_not_in_list: int
    # Phase 257: 제공자가 요청마다 만든 응답 형식을 거절했거나(HTTP 400·422) 그 형식의 호출이 시간
    # 초과로 끝나, 남은 호출을 고정 형식으로 부른 실행
    catalog_schema_fallback: bool
    # Phase 164: 최근 60일 `별로예요` 메뉴, 최근 180일 `좋아요` 메뉴 종류 수 (워커 요청)
    disliked_menus: list[str]
    liked_dish_types: dict[str, int]
    # rerank / explain → 최종 결과
    agent_output: MenuRecommendationAgentOutput | None
    # Phase 241: 실행 요약(수치만). `trace_meta` = {"t0": 시작 시각, "nodes": [{node, ms}],
    # "over": 상한을 넘어 버린 수, "verify_dropped": 검증에서 빠진 메뉴 수},
    # `regenerate_failed` = 다시 만들기가
    # 실패해 앞 차례 메뉴로 끝냄, `trace` = 마지막 노드가 만든 요약(만들지 못하면 없음)
    trace_meta: dict[str, Any]
    regenerate_failed: bool
    trace: dict[str, Any] | None
    # Phase 268: generate 가 메뉴를 고르기 전에 검색했는지(후보 없이 만드는 standard 차례) —
    # 그랬으면 attach_links 는 또 검색하지 않는다
    research_before_pick: bool
    # Phase 268: attach_links 의 수치 {searched, cached, attached, skipped_quota} — 링크가 필요한
    # 메뉴를 본 실행에만 있다
    link_counts: dict[str, int]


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


def row_eat_as_is(row: Mapping[str, Any]) -> bool:
    """Phase 249 (Rust `InventoryRow::eat_as_is`): 그대로 먹는 재료(과일·간식·음료·디저트)인지.
    냉장고에서 빼지는 않고, 임박 재료 우선 대상·점수에서 빼고 프롬프트에 `as_is`로 표시한다."""
    return im.is_eat_as_is(str(row.get("name") or ""), row.get("category"))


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
    # Phase 243: `str.isalnum()` 대신 Rust `is_alphanumeric()` 과 같은 판정
    return "".join(
        c for c in _TITLE_BRACKET_RE.sub(" ", title.lower()) if im.is_rust_alphanumeric(c)
    )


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


def prompt_disliked_titles(disliked: list[str]) -> list[str]:
    """Phase 164 (Rust `prompt_disliked_titles`): deduped, 15 names, 40 chars each."""
    return [t[:PROMPT_TITLE_MAX_CHARS] for t in dedupe_titles(disliked, RECENT_MENU_MAX_TITLES)]


def menu_history_prompt_rules(
    recent: list[str],
    cooked: list[str],
    excluded: list[str],
    disliked: list[str] | None = None,
) -> str:
    """Same wording as Rust `menu_history_prompt_rules`."""
    rules: list[str] = []
    titles = prompt_avoid_titles(recent, cooked)
    if titles:
        rules.append(
            f"- 최근 추천한 메뉴(피하기): {_dumps(titles)} — 같은 메뉴나 이름만 조금 다른 비슷한 "
            "메뉴는 추천하지 말고 다른 메뉴를 고르세요."
        )
    disliked_titles = prompt_disliked_titles(list(disliked or []))
    if disliked_titles:
        rules.append(
            f"- 싫어한 메뉴(피하기): {_dumps(disliked_titles)} — 가족이 별로라고 한 메뉴예요. "
            "같은 메뉴나 이름만 조금 다른 비슷한 메뉴는 추천하지 마세요."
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


def compact_row(row: dict[str, Any], as_is: bool = False) -> dict[str, Any]:
    """Rust `compact_row`: prompt row with `urgent`/`opened` only when true.
    Phase 249: `as_is=True`(그대로 먹는 재료)면 `urgent` 대신 `as_is`를 싣는다."""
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
    if as_is:
        entry["as_is"] = True
    elif is_expiring(row):
        entry["urgent"] = True
    if row.get("opened"):
        entry["opened"] = True
    return entry


def row_avoided(row: Mapping[str, Any], avoid: Sequence[str]) -> bool:
    """Phase 256 (Rust `row_avoided`): 품목 이름이 못 먹는 재료에 걸리는지(`avoid_hit`)."""
    name = str(row.get("name") or "")
    return any(im.avoid_hit(ex, name) for ex in avoid)


# Phase 256 (Rust `PROMPT_CANDIDATE_EXTRA_ROWS`): 후보의 주재료로 맞은 품목이 품목 수 상한에 걸려
# 프롬프트에서 빠졌을 때, 상한을 넘겨 더 싣는 품목 수의 최대.
PROMPT_CANDIDATE_EXTRA_ROWS = 12


def extend_prompt_inventory(
    other_inventory: list[dict[str, Any]],
    inventory: list[dict[str, Any]],
    selected_ids: Sequence[int],
    candidates: Sequence[Mapping[str, Any]],
    avoid: Sequence[str] = (),
) -> list[dict[str, Any]]:
    """Phase 256 (Rust `extend_prompt_inventory`): 후보는 품목 60개까지 보고 고르는데
    프롬프트 재고는 상한(기본 30개)에서 잘려, 후보의 주재료가 프롬프트에 없을 수 있었다
    (모델이 `matched_item_id` 를 적지 못하고, 냉장고 재료 전용에서는 규칙과 어긋난다).
    후보의 주재료로 맞은 품목(`owned_main`
    이름 → 후보를 고를 때 본 품목 중 그 이름의 첫 품목)이 프롬프트에 없으면 더 싣는다 —
    후보 순서·주재료 순서대로, `PROMPT_CANDIDATE_EXTRA_ROWS`개까지. 더 싣는 품목은 요리 재료
    (그대로 먹는 재료가 아님)라 `as_is` 표시 재료 앞, 요리 재료 끝에 넣는다."""
    _, rows = candidate_rows(inventory, list(selected_ids))
    shown = {r["id"] for r in other_inventory} | set(selected_ids)
    extra: list[dict[str, Any]] = []
    for cand in candidates:
        for name in cand.get("owned_main") or []:
            row = next((r for r in rows if str(r.get("name") or "") == name), None)
            if row is None or row["id"] in shown or row_avoided(row, avoid):
                continue
            if len(extra) >= PROMPT_CANDIDATE_EXTRA_ROWS:
                break
            shown.add(row["id"])
            extra.append(compact_row(row))
    if not extra:
        return other_inventory
    cut = next(
        (i for i, r in enumerate(other_inventory) if r.get("as_is") is True),
        len(other_inventory),
    )
    return [*other_inventory[:cut], *extra, *other_inventory[cut:]]


# Phase 267 보완 (Rust `PROMPT_URGENT_EXTRA_ROWS`): 보인 후보가 쓰지 않아도 그대로 싣는 임박 품목 수
PROMPT_URGENT_EXTRA_ROWS = 8


def diet_prompt_inventory(
    other_inventory: list[dict[str, Any]],
    inventory: list[dict[str, Any]],
    selected_ids: Sequence[int],
    candidates: Sequence[Mapping[str, Any]],
) -> tuple[list[dict[str, Any]], list[str]]:
    """Phase 267 (Rust `diet_prompt_inventory`): 후보가 보일 때(프롬프트에 실린 후보가
    `dish_catalog.CATALOG_CHOICE_MIN` 개 이상) 프롬프트 재고를 줄인다 — (그대로 싣는 품목, 이름만
    적는 품목 이름).

    - 프롬프트에 실린 후보가 주재료·부재료로 쓰는 품목(`owned_main`·`owned_optional` 이름 → 후보를
      고를 때 본 품목 중 그 이름의 첫 품목)은 전과 같이 JSON 한 줄로 싣는다.
    - 그 밖의 품목은 이름만 한 줄에 모아 적는다(`menu_agent.other_names_line`).
    - `as_is` 표시 품목(그대로 먹는 재료)은 둘 다에서 뺀다. 사용자가 고른 품목은 언제나
      `selected_inventory` 에 그대로 있다.

    후보가 그보다 적으면 아무것도 바꾸지 않는다(이름 목록은 빈 목록). 검증이 아는 재고
    (`inventory`)는 그대로다 — 모델이 이름만 적힌 품목을 써도 전과 같이 이름으로 맞춘다.

    Phase 267 보완: 임박 표시(`urgent` — 유통기한 3일 이내이거나 개봉해서 긴급도가 높은 품목)가
    붙은 품목은 보인 후보가 쓰지 않아도 `PROMPT_URGENT_EXTRA_ROWS` 개까지 그대로 싣는다(긴급한
    것부터 — 프롬프트 재고는 긴급도순이다). 임박 재료를 먼저 쓰라는 규칙이 가리키는 품목의 남은
    일수·수량이 이름만 적은 줄에서는 보이지 않았다."""
    shown = set(dish_catalog.prompt_candidate_titles(candidates))
    if len(shown) < dish_catalog.CATALOG_CHOICE_MIN:
        return other_inventory, []
    _, rows = candidate_rows(inventory, list(selected_ids))
    used: set[Any] = set()
    for cand in candidates:
        if str(cand.get("title")) not in shown:
            continue
        for name in [*(cand.get("owned_main") or []), *(cand.get("owned_optional") or [])]:
            row = next((r for r in rows if str(r.get("name") or "") == name), None)
            if row is not None:
                used.add(row["id"])
    kept: list[dict[str, Any]] = []
    names: list[str] = []
    urgent_extra = 0
    for row in other_inventory:
        if row["id"] in used:
            kept.append(row)
        elif row.get("as_is") is True:
            continue
        elif row.get("urgent") is True and urgent_extra < PROMPT_URGENT_EXTRA_ROWS:
            # Phase 267 보완: 임박 품목은 후보가 쓰지 않아도 그대로 싣는다
            urgent_extra += 1
            kept.append(row)
        else:
            names.append(str(row.get("name") or ""))
    return kept, names


def build_context(
    inventory: list[dict[str, Any]],
    request_context: dict[str, Any],
    *,
    recent_menus: list[str],
    recently_cooked: list[str],
    avoid_ingredients: list[str],
    max_items: int,
    disliked_menus: list[str] | None = None,
) -> dict[str, Any]:
    selected_ids = context_selected_ids(request_context)
    selected = [r for r in inventory if r["id"] in selected_ids]
    avoid = merge_avoid_ingredients(
        avoid_ingredients, list(request_context.get("exclude_ingredients") or [])
    )
    # Phase 256: 못 먹는 재료에 걸리는 품목은 프롬프트 재고에 싣지 않는다(규칙은 쓰지
    # 말라는데 재고에는 보이던 모순). 사용자가 고른 품목은 그대로 싣는다. 검증이 아는
    # 재고(`inventory`)는 그대로라, 모델이 그 품목을 쓴 메뉴는 전과 같이 걸러진다.
    rest = [
        r
        for r in inventory
        if r["id"] not in selected_ids and not row_avoided(r, avoid)
    ]
    # Phase 249: 그대로 먹는 재료(과일·간식·음료)는 긴급도와 상관없이 요리 재료 뒤에 둔다(순서
    # 유지, 품목 수 상한에 걸리면 먼저 잘린다). 사용자가 고른 품목은 표시하지 않는다.
    other = [(r, False) for r in rest if not row_eat_as_is(r)]
    other += [(r, True) for r in rest if row_eat_as_is(r)]
    if max_items > 0:
        other = other[: max(0, max_items - len(selected))]
    return {
        "selected_ids": selected_ids,
        "selected_inventory": [compact_row(r) for r in selected],
        "other_inventory": [compact_row(r, as_is) for r, as_is in other],
        "avoid": avoid,
        "context_rules": menu_history_prompt_rules(
            recent_menus, recently_cooked, avoid, list(disliked_menus or [])
        ),
    }


# ---------------------------------------------------------------------------
# candidate_dishes (Phase 250)
# ---------------------------------------------------------------------------

# Phase 250 (Rust `dish_catalog.rs` 의 같은 이름 상수): 후보 수, 맞춰 보는 냉장고 품목 수(고른 품목
# 제외, 긴급도순 앞에서부터), 점수 가중치
DISH_CANDIDATE_LIMIT = 12
DISH_CANDIDATE_MAX_ROWS = 60
DISH_SCORE_BASE = 10
DISH_SCORE_EXTRA_MAIN = 4
DISH_SCORE_OPTIONAL = 3
# Phase 267: 4 → 3 (부재료가 많이 맞는 곁들임 요리가 주재료 요리를 앞서지 않게)
DISH_SCORE_OPTIONAL_MAX = 3
DISH_SCORE_URGENT_MAX = 20
# Phase 267: 첫 주재료가 고기·생선·해산물(품목 분류 `MEAT_FISH` 이거나 목록의 `protein` 재료)이면
# 더하는 점수 — 끼니가 되는 요리를 앞에 둔다
# Phase 267 보완: 6 → 4 (대표 가정식 점수를 올리면서 같이 낮췄다)
DISH_SCORE_PROTEIN = 4
DISH_PROTEIN_CATEGORY = "MEAT_FISH"
# Phase 267: 가진 주재료 가운데 유통기한이 오늘·내일(`DISH_URGENT_MAIN_DAYS` 일 이하)인 품목이
# 있으면 더하는 점수. 임박 재료 점수는 주재료 품목만 센다(부재료로 조금 쓰는 것은 세지 않는다).
DISH_SCORE_URGENT_MAIN = 6
DISH_URGENT_MAIN_DAYS = 1
# Phase 267: 곁들이는 반찬(`반찬` 태그)은, 반찬이 아닌 후보가 `DISH_SIDE_MIN_OTHERS` 개 이상이면
# 이만큼 점수를 뺀다
DISH_SIDE_TAG = "반찬"
DISH_SCORE_SIDE_PENALTY = 6
DISH_SIDE_MIN_OTHERS = 5
# Phase 267 보완: 8 → 12 (김치볶음밥·떡국·카레라이스 같은 대표 가정식이 부재료만 많이 맞는 요리
# 뒤로 밀려 후보 12개에 들지 못했다)
DISH_SCORE_POPULAR = 12
DISH_POPULAR_TAG = "대표"
# Phase 267 보완: 조리 시간이 `DISH_SLOW_MINUTES` 분 이상인 요리는 이만큼 더 뺀다 — 사용자가 조리
# 시간 조건을 그 이상으로 직접 주었을 때(`max_cook_minutes >= DISH_SLOW_MINUTES`)는 빼지 않는다
DISH_SLOW_MINUTES = 40
DISH_SCORE_SLOW_PENALTY = 4
# Phase 267 보완: 원하는 스타일 글에 맞는 요리(`dish_catalog.style_match_count`)에 맞은 줄마다
# 더하는 점수(`DISH_STYLE_MAX_MATCHES` 줄까지) — 거르지 않고 앞에 둔다
DISH_SCORE_STYLE = 10
DISH_STYLE_MAX_MATCHES = 2
# Phase 267 보완: 후보에 넣는 고기·생선 요리의 최소 수(그런 요리가 있을 때) — 점수순으로 고른 후보에
# 이보다 적으면 고기·생선 요리를 이 수까지 먼저 고른다
DISH_PROTEIN_MIN = 3
# 못 먹는 재료에 매운 음식이 있으면 빼는 요리의 태그
DISH_SPICY_TAG = "매운"
# 못 먹는 재료(넓힌 낱말 포함)에 이 말이 들어 있으면 매운 음식을 피하는 것으로 본다
# Phase 251: `매콤`도 매운 음식으로 본다(`매콤한 음식`)
DISH_SPICY_AVOID_WORDS = ("매운", "맵", "매콤")
# Phase 251: 이 말이 들어간 낱말은 요리·재료 이름이라 매운 음식 피하기로 보지 않는다(`매운탕`)
DISH_SPICY_NOT_WORDS = ("매운탕",)
DISH_MINUTES_PER_PENALTY = 20
# Phase 251: 조리 시간이 이보다 길면 넘는 시간 `DISH_LONG_MINUTES_PER_PENALTY`분마다 1점을 더 뺀다
# (수육 70분·갈비찜 100분이 20~30분 요리보다 앞에 오지 않게)
DISH_LONG_MINUTES = 40
DISH_LONG_MINUTES_PER_PENALTY = 3
# Phase 251: 그렇게 더 빼는 점수의 상한 — 냉장고 재료가 다 있는 육개장(90분)이 후보에서 사라지지
# 않게. 상한 뒤에는 `DISH_VERY_LONG_MINUTES`분을 넘는 `DISH_VERY_LONG_MINUTES_PER_PENALTY`분마다
# 1점만 더 뺀다(갈비찜 100분이 LA갈비구이보다 앞에 오지 않게).
DISH_LONG_PENALTY_MAX = 9
DISH_VERY_LONG_MINUTES = 90
DISH_VERY_LONG_MINUTES_PER_PENALTY = 10
# 같은 주재료(첫 번째로 맞은 냉장고 품목)로 시작하는 후보의 최대 수
DISH_SAME_MAIN_MAX = 2
# 같은 종류(`type`) 후보의 최대 수
DISH_SAME_TYPE_MAX = 3
# Phase 267: 같은 주재료 상한까지 풀어서 채우는 후보 수 — 상한을 지킨 후보가 이보다 적을 때만
# (계란·김치뿐인 냉장고) 그 수까지 채운다
DISH_UNCAPPED_MIN = 6


@lru_cache(maxsize=1024)
def _related_chars(name: str) -> frozenset[str]:
    """Phase 250: 재료 이름과 그 동의어·하위 재료(`돼지고기` ⊃ `삼겹살`)에 나오는 글자."""
    rules = im.rules()
    words = {name, *im._synonyms_of(name)}
    for generic, specifics in rules.generic_groups:
        if generic == im.canonical(name):
            words.update(specifics)
    return frozenset("".join(words).lower())


def avoids_spicy(avoid: list[str]) -> bool:
    """Phase 250 (Rust `avoids_spicy`): 못 먹는 재료(가구 저장 + 요청 제외 재료)에 매운 음식이
    있는지 — 넓힌 낱말(`ingredient_match.avoid_terms`: `매운것` → 고추·고추장·매운 …)
    어느 하나에 `매운`·`맵`·`매콤`이 들어 있으면 True. 스타일 글은 보지 않는다.
    Phase 251: `매운탕`이 들어간 낱말은 요리·재료 이름이므로 보지 않는다."""
    return any(
        word in term
        for ex in avoid
        for term in im.avoid_terms(ex)
        if not any(skip in term for skip in DISH_SPICY_NOT_WORDS)
        for word in DISH_SPICY_AVOID_WORDS
    )


def dish_minutes_penalty(minutes: int) -> int:
    """Phase 251 (Rust `dish_minutes_penalty`): 조리 시간으로 빼는 점수 — 20분마다 1점, 40분을
    넘으면 넘는 3분마다 1점 더(`DISH_LONG_PENALTY_MAX`점까지), 90분을 넘으면 넘는 10분마다 1점 더
    (정수 계산). 30분 → 1, 70분(수육) → 3 + 9, 90분(육개장) → 4 + 9, 100분(갈비찜) → 5 + 9 + 1."""
    return (
        minutes // DISH_MINUTES_PER_PENALTY
        + min(
            max(0, minutes - DISH_LONG_MINUTES) // DISH_LONG_MINUTES_PER_PENALTY,
            DISH_LONG_PENALTY_MAX,
        )
        + max(0, minutes - DISH_VERY_LONG_MINUTES) // DISH_VERY_LONG_MINUTES_PER_PENALTY
    )


def candidate_rows(
    inventory: list[dict[str, Any]], selected_ids: list[int] | None
) -> tuple[list[int], list[dict[str, Any]]]:
    """Phase 251 (Rust `candidate_rows`): 후보를 고를 때 맞춰 보는 품목 — (냉장고에 있는 고른 품목
    번호, 품목 목록). 사용자가 고른 품목(먼저) + 그 밖의 품목 앞에서 `DISH_CANDIDATE_MAX_ROWS`개.
    그대로 먹는 재료(과일·간식·음료)는 사용자가 고른 것만 넣는다. `dish_candidates` 와
    `catalog_fallback_menus` 가 같은 목록을 쓴다(후보의 품목 이름 → 같은 품목)."""
    by_id = {r["id"]: r for r in inventory}
    selected = [i for i in dict.fromkeys(selected_ids or []) if i in by_id]
    rows = [by_id[i] for i in selected]
    rows += [r for r in inventory if r["id"] not in selected and not row_eat_as_is(r)][
        :DISH_CANDIDATE_MAX_ROWS
    ]
    return selected, rows


def dish_candidates(
    inventory: list[dict[str, Any]],
    *,
    selected_ids: list[int] | None = None,
    fridge_only: bool = False,
    max_cook_minutes: int | None = None,
    avoid: list[str] | None = None,
    recent: list[str] | None = None,
    cooked: list[str] | None = None,
    disliked: list[str] | None = None,
    prioritize_expiring: bool = True,
    limit: int = DISH_CANDIDATE_LIMIT,
    style_preference: str | None = None,
) -> list[dict[str, Any]]:
    """Phase 250 (Rust `dish_candidates`): 실제 요리 목록에서 냉장고 재료로 만들 수 있는 요리를
    LLM 없이 고른다. `inventory` 는 긴급도순(`prioritize_inventory` 결과).

    1. 맞춰 볼 품목: 사용자가 고른 품목(먼저) + 그 밖의 품목 앞에서 `DISH_CANDIDATE_MAX_ROWS`개.
       그대로 먹는 재료(과일·간식·음료)는 사용자가 고른 것만 넣는다.
    2. 재료 맞추기: 목록의 재료 이름(과 `alternatives`)을 `ingredient_match.best_match_scored`
       로 맞춘다(점수가 같으면 앞 품목). 그 재료의 제외 낱말(`not_match`: `돼지고기` ✗ `갈비`)이
       들어간 품목은 맞춰 보지 않는다. 못 먹는 재료에 걸리는 재료(이름이나 맞은 품목)는 쓰지
       않는다.
    3. 요리마다: 조리 시간이 조건보다 길면(`minutes > max_cook_minutes`) 뺀다. 제목이나
       주재료가 못 먹는 재료에 걸리면 뺀다. 못 먹는 재료에 매운 음식이 있으면(`avoids_spicy`)
       `매운` 태그 요리를 뺀다. 주재료가 하나도 냉장고에 없으면 뺀다.
       냉장고 재료 전용이면 주재료가 모두 있어야 하고(부재료는 없어도 됨), 아니면 주재료 하나까지
       모자라도 된다(`missing`) — 단, 첫 번째 주재료(그 요리를 정하는 재료)는 냉장고에 있어야
       한다(버터만 있다고 오징어버터구이를 권하지 않는다). `assumed_staples`(밥)는 일반
       요청에서는 있는 것으로 본다. 사용자가 품목을 골랐으면 고른 품목을 쓰는 요리만 남긴다.
    4. 점수 = 10 + (있는 주재료 − 1) × 4 + 있는 부재료(최대 4개) × 3 + 임박 재료 점수(쓴 품목 중
       임박하고 그대로 먹는 재료가 아닌 것의 긴급도 합 ÷ 10, 최대 20 — `prioritize_expiring` 일
       때만) + 대표 가정식(`대표` 태그)이면 8 − 조리 시간 ÷ 20 − (Phase 251) 40분을 넘는 시간 ÷ 3
       (최대 9) − 90분을 넘는 시간 ÷ 10.
    5. 순서: 고른 재료를 쓴 수(많은 것 먼저) → 반복 등급(`repeat_rank`: 새 메뉴 먼저) → 주재료가
       모자란 요리는 뒤 → 점수 → 정규화한 제목.
    6. 앞에서부터 `limit`개를 고른다 — 이미 고른 후보와 제목이 겹치거나(`titles_overlap`: 김치찌개
       ⊂ 돼지고기김치찌개), 같은 묶음(`family`: 된장국·된장찌개·두부찌개)이거나, 같은 주재료
       품목(첫 번째로 맞은 품목)으로 시작하는 후보가 이미
       `DISH_SAME_MAIN_MAX`개거나, 같은 종류(`type`)가 이미 `DISH_SAME_TYPE_MAX`개면 건너뛴다.
       그래도 자리가 남으면(재료가 적은 냉장고) 뒤의 두 상한 없이 한 번 더 돌아 채운다.
    7. 고른 후보를, 5의 앞 세 값이 같은 묶음 안에서 점수순(5의 순서)으로 놓되 바로 앞 후보와
       종류가 같으면 종류가 다른 다음 후보를 먼저 놓는다 — 찌개만 줄줄이 나오지 않게, 그러면서
       점수 높은 요리(불고기·삼겹살구이)가 종류 차례를 기다리느라 뒤로 밀리지 않게.

    결과 항목: title, type, minutes, main(있는 주재료의 목록 이름), owned_main·owned_optional
    (맞은 냉장고 품목 이름), missing(모자란 주재료의 목록 이름), uses_selected, score.

    Phase 267 에서 바뀐 것:
    - 2: 요리의 `cut_not`(불고기 ✗ 다짐·국거리)이 들어간 품목은 그 요리의 주재료로 맞추지 않고,
      점수가 같으면 `cut_prefer`(불고기 ← 불고기용)가 들어간 품목을 먼저 맞춘다.
    - 3: 익히기만 하면 되는 제품(`dish_catalog.prepared_dish_index`: 양념 불고기·떡갈비·닭갈비
      밀키트)이 있으면 그 품목 하나로 그 요리의 주재료가 모두 있다고 본다. 이미 만들어 둔 요리
      (`made_dish_index`: 계란말이·된장찌개)가 품목으로 있으면 그 요리는 후보에서 뺀다.
    - 4: 부재료는 최대 3개까지 세고, 임박 재료 점수는 주재료 품목만 센다. 가진 주재료에 오늘·내일
      까지인 품목이 있으면 +6, 첫 주재료가 고기·생선·해산물이면 +6, 반찬(`반찬` 태그)은 반찬이
      아닌 후보가 5개 이상이면 −6.
    - 5: 점수가 같으면 주재료가 실제로 모두 맞은 요리(집에 있다고 친 밥 없이) → 대표 가정식 →
      짧은 제목 → 정규화한 제목.
    - 6: 묶음은 `family_max` 개까지(계란 요리 3개, 없으면 1개). 같은 종류 상한만 푼 둘째 바퀴
      뒤에, 같은 주재료 상한까지 푼 셋째 바퀴는 후보가 `DISH_UNCAPPED_MIN` 개가 될 때까지만 돈다.
    - 결과 항목에 optional(가진 부재료의 목록 이름 — 후보 줄에 적는다)이 생겼다.

    Phase 267 보완:
    - 2: 요리의 `cut_need`(동그랑땡·떡갈비 ← 다짐·다진)는 고기·생선 주재료(`protein`)를 맞출 때
      그 말 가운데 하나가 품목 이름에 있어야 한다(통삼겹·앞다리살로 동그랑땡을 권하지 않는다). 이미
      만든 요리에 `남은` 을 붙인 품목(`남은 카레`)은 날재료로 맞추지 않는다.
    - 4: 대표 가정식 +12(8 에서), 고기·생선 +4(6 에서), 조리 시간이 40분 이상이면 −4(사용자가 조리
      시간을 40분 이상으로 직접 주었으면 빼지 않는다), 원하는 스타일 글(`style_preference`)의
      낱말에 맞는 요리는 맞은 줄마다 +10(두 줄까지 — `dish_catalog.style_keywords`)."""
    cat = dish_catalog.catalog()
    style = dish_catalog.style_entries(style_preference)
    slow_penalty = not (max_cook_minutes is not None and max_cook_minutes >= DISH_SLOW_MINUTES)
    avoid = list(avoid or [])
    selected, rows = candidate_rows(inventory, selected_ids)
    names = [(index, str(row.get("name") or "")) for index, row in enumerate(rows)]
    normalized = [im.normalize(name).full for _, name in names]
    no_spicy = avoids_spicy(avoid)
    # 빠르게 거르기(결과는 같다): 맞으려면 품목 이름이 재료 이름·동의어·하위 재료와 글자를 하나는
    # 나눠 가져야 한다. Rust 는 충분히 빨라 이 단계가 없다.
    name_chars = [set(name.lower()) for _, name in names]
    matched: dict[tuple[str, tuple[str, ...], tuple[str, ...], tuple[str, ...]], int | None] = {}

    def row_avoid(index: int) -> bool:
        return any(im.avoid_hit(ex, names[index][1]) for ex in avoid)

    # Phase 267: `남은 카레`·`남은 불고기`(이미 만든 요리)는 다른 요리의 날재료로 맞추지 않는다
    leftover = [dish_catalog.made_prefixed(name) for _, name in names]

    def match(
        ingredient: str,
        cut_not: tuple[str, ...] = (),
        cut_prefer: tuple[str, ...] = (),
        cut_need: tuple[str, ...] = (),
    ) -> int | None:
        """맞은 품목의 위치(`rows`), 없거나 못 먹는 재료면 None.
        Phase 267: `cut_not` 의 말이 들어간 품목은 맞춰 보지 않고, 점수가 같으면 `cut_prefer` 의
        말이 들어간 품목을 먼저 맞춘다(둘 다 그 요리의 주재료를 맞출 때만 준다). `cut_need` 는
        고기·생선 재료(`protein`)에만 건다 — 그 말 가운데 하나가 품목 이름에 있어야 한다
        (동그랑땡 ← 다짐육)."""
        if ingredient not in cat.protein:
            cut_need = ()
        memo = (ingredient, cut_not, cut_prefer, cut_need)
        if memo not in matched:
            # (점수, 먼저 맞출 품목인지, 위치) — 다른 이름끼리는 (점수, 먼저 맞출 품목인지)가 더
            # 클 때만 바꾼다(같으면 앞 이름), 한 이름 안에서는 같으면 앞 품목
            best: tuple[int, int, int] | None = None
            if not any(im.avoid_hit(ex, ingredient) for ex in avoid):
                for name in dish_catalog.ingredient_names(ingredient):
                    chars = _related_chars(name)
                    found: tuple[int, int, int] | None = None
                    for index, row_name in names:
                        if chars.isdisjoint(name_chars[index]) or dish_catalog.vetoed(
                            ingredient, row_name, normalized[index]
                        ):
                            continue
                        if leftover[index] or any(word in row_name for word in cut_not):
                            continue
                        if cut_need and not any(word in row_name for word in cut_need):
                            continue
                        score = im.match_score(name, row_name)
                        if score is None:
                            continue
                        prefer = 1 if any(word in row_name for word in cut_prefer) else 0
                        if found is None or (score, prefer) > found[:2]:
                            found = (score, prefer, index)
                    if found is not None and (best is None or found[:2] > best[:2]):
                        best = found
            index = best[2] if best is not None else None
            if index is not None and row_avoid(index):
                index = None
            matched[memo] = index
        return matched[memo]

    # Phase 267: 익히기만 하면 되는 제품(`양념 불고기`·`떡갈비`·`닭갈비 밀키트`) → 그 요리(앞 품목
    # 먼저), 이미 만들어 둔 요리(`계란말이`·`된장찌개`) → 그 요리의 품목 위치들
    prepared: dict[int, int] = {}
    made: dict[int, list[int]] = {}
    for index, row_name in names:
        dish_index = dish_catalog.prepared_dish_index(row_name)
        if dish_index is not None and not row_avoid(index):
            prepared.setdefault(dish_index, index)
        dish_index = dish_catalog.made_dish_index(row_name)
        if dish_index is not None:
            made.setdefault(dish_index, []).append(index)

    # (후보, 첫 번째로 맞은 주재료 품목 위치, 묶음, 요리, 반복 등급, 고기·생선 요리인지)
    found_dishes: list[
        tuple[dict[str, Any], int, str | None, dish_catalog.Dish, int, bool]
    ] = []
    for dish_index, dish in enumerate(cat.dishes):
        if max_cook_minutes is not None and dish.minutes > max_cook_minutes:
            continue
        if any(
            im.avoid_hit_title(ex, dish.title) or any(im.avoid_hit(ex, m) for m in dish.main)
            for ex in avoid
        ):
            continue
        if no_spicy and DISH_SPICY_TAG in dish.tags:
            continue
        used: list[int] = []
        main: list[str] = []
        owned_main: list[str] = []
        missing: list[str] = []
        product = prepared.get(dish_index)
        if product is not None:
            # Phase 267: 제품 하나로 그 요리의 주재료가 모두 있다고 본다
            used.append(product)
            main = list(dish.main)
            owned_main.append(names[product][1])
        else:
            for ingredient in dish.main:
                index = match(ingredient, dish.cut_not, dish.cut_prefer, dish.cut_need)
                if index is not None:
                    main.append(ingredient)
                    if index not in used:
                        used.append(index)
                        owned_main.append(names[index][1])
                elif fridge_only or ingredient not in cat.assumed_staples:
                    missing.append(ingredient)
            if not used or len(missing) > (0 if fridge_only else 1):
                continue
            # 주재료가 모자라면, 그 요리를 정하는 첫 번째 주재료는 냉장고에 있어야 한다
            if (
                missing
                and match(dish.main[0], dish.cut_not, dish.cut_prefer, dish.cut_need) is None
            ):
                continue
        # Phase 267: 이미 만들어 둔 그 요리가 냉장고에 있으면(그 품목을 이 요리의 주재료로 쓰는
        # 경우가 아니면) 같은 요리를 또 권하지 않는다
        if dish_index in made and not any(i in used for i in made[dish_index]):
            continue
        first_main = used[0]
        main_rows = list(used)
        owned_optional: list[str] = []
        optional: list[str] = []
        for ingredient in dish.optional:
            index = match(ingredient)
            if index is not None and index not in used:
                used.append(index)
                owned_optional.append(names[index][1])
                optional.append(ingredient)
        urgent = 0
        urgent_main = 0
        if prioritize_expiring:
            # Phase 267: 임박 재료 점수는 주재료 품목만 센다
            cooking = [rows[i] for i in main_rows if not row_eat_as_is(rows[i])]
            urgent = sum(max(row_urgency(r), 1) for r in cooking if is_expiring(r))
            if any(
                isinstance(r.get("days_until_expiry"), int)
                and not isinstance(r.get("days_until_expiry"), bool)
                and r["days_until_expiry"] <= DISH_URGENT_MAIN_DAYS
                for r in cooking
            ):
                urgent_main = DISH_SCORE_URGENT_MAIN
        category = rows[first_main].get("category")
        protein = (
            str(getattr(category, "value", category) or "").strip().upper()
            == DISH_PROTEIN_CATEGORY
            or main[0] in cat.protein
        )
        score = (
            DISH_SCORE_BASE
            + DISH_SCORE_EXTRA_MAIN * (len(owned_main) - 1)
            + DISH_SCORE_OPTIONAL * min(len(owned_optional), DISH_SCORE_OPTIONAL_MAX)
            + min(urgent // 10, DISH_SCORE_URGENT_MAX)
            + urgent_main  # Phase 267
            + (DISH_SCORE_POPULAR if DISH_POPULAR_TAG in dish.tags else 0)
            + (DISH_SCORE_PROTEIN if protein else 0)  # Phase 267
            - dish_minutes_penalty(dish.minutes)  # Phase 251: 긴 요리는 더 뺀다
            # Phase 267 보완: 40분 이상이면 더 뺀다, 원하는 스타일에 맞으면 더한다
            - (DISH_SCORE_SLOW_PENALTY if slow_penalty and dish.minutes >= DISH_SLOW_MINUTES else 0)
            + DISH_SCORE_STYLE
            * min(dish_catalog.style_match_count(style, dish), DISH_STYLE_MAX_MATCHES)
        )
        uses_selected = sum(1 for i in used if rows[i]["id"] in selected)
        # 사용자가 품목을 골랐으면 그 품목을 쓰는 요리만 후보다(없으면 후보 없음 — 프롬프트에는
        # 고른 재료 규칙만 남는다)
        if selected and uses_selected == 0:
            continue
        rank = repeat_rank(dish.title, list(recent or []), list(cooked or []), disliked)
        found_dishes.append(
            (
                {
                    "title": dish.title,
                    "type": dish.type,
                    "minutes": dish.minutes,
                    "main": main,
                    "optional": optional,
                    "owned_main": owned_main,
                    "owned_optional": owned_optional,
                    "missing": missing,
                    "uses_selected": uses_selected,
                    "score": score,
                },
                first_main,
                dish.family,
                dish,
                rank,
                protein,
            )
        )
    # Phase 267: 반찬이 아닌 후보가 충분하면 반찬의 점수를 뺀다
    others = sum(1 for f in found_dishes if DISH_SIDE_TAG not in f[3].tags)
    Key = tuple[int, int, int, int, int, int, int, str]
    scored: list[tuple[Key, dict[str, Any], int, str | None, bool]] = []
    for cand, first_main, family, dish, rank, protein in found_dishes:
        if others >= DISH_SIDE_MIN_OTHERS and DISH_SIDE_TAG in dish.tags:
            cand["score"] -= DISH_SCORE_SIDE_PENALTY
        # Phase 267: 점수가 같으면 주재료가 실제로 모두 맞은 요리(집에 있다고 친 밥 없이) → 대표
        # 가정식 → 짧은 제목 → 정규화한 제목
        key: Key = (
            -cand["uses_selected"],
            rank,
            1 if cand["missing"] else 0,
            -cand["score"],
            1 if len(cand["main"]) + len(cand["missing"]) < len(dish.main) else 0,
            0 if DISH_POPULAR_TAG in dish.tags else 1,
            len(dish.key),
            dish.key,
        )
        scored.append((key, cand, first_main, family, protein))
    # 상한(같은 주재료 품목·같은 종류)은 점수순으로 놓은 뒤에 센다 — 주재료 품목마다 점수가 높은
    # 두 요리가 남는다
    scored.sort(key=lambda entry: entry[0])

    def select(protein_first: int) -> list[tuple[Key, dict[str, Any], bool]]:
        """6. 앞에서부터 고른다(제목 겹침·묶음·같은 주재료·같은 종류 상한). `protein_first` 가
        0 보다 크면 맨 먼저 고기·생선 요리(새 메뉴이고 주재료가 모두 있는 것)를 그 수까지 고른다
        — 이때는 주재료 품목마다 하나씩만(소고기 요리만 셋이 되지 않게)."""
        picked: list[tuple[Key, dict[str, Any], bool]] = []
        main_counts: dict[int, int] = {}
        type_counts: dict[str, int] = {}
        family_counts: dict[str, int] = {}
        # 첫 바퀴는 상한을 모두 지키고, 자리가 남으면(재료가 적은 냉장고) 둘째 바퀴에서 같은 종류
        # 상한 없이 채운다. Phase 267: 같은 주재료 상한은 셋째 바퀴에서만 풀고, 그때는
        # `DISH_UNCAPPED_MIN` 개까지만 채운다(계란 요리만 열 개가 되지 않게).
        for main_max, cap_type, target, only_protein in (
            (1, True, min(limit, protein_first), True),
            (DISH_SAME_MAIN_MAX, True, limit, False),
            (DISH_SAME_MAIN_MAX, False, limit, False),
            (None, False, min(limit, DISH_UNCAPPED_MIN), False),
        ):
            for key, cand, first_main, family, protein in scored:
                if len(picked) >= target:
                    break
                if only_protein and not (protein and key[1] == 0 and key[2] == 0):
                    continue
                if (
                    any(titles_overlap(key[7], other[7]) for other, _, _ in picked)
                    # Phase 267: 묶음마다 `family_max` 개까지(없으면 하나)
                    or (
                        family is not None
                        and family_counts.get(family, 0) >= dish_catalog.family_limit(family)
                    )
                    or (main_max is not None and main_counts.get(first_main, 0) >= main_max)
                    or (cap_type and type_counts.get(cand["type"], 0) >= DISH_SAME_TYPE_MAX)
                ):
                    continue
                if family is not None:
                    family_counts[family] = family_counts.get(family, 0) + 1
                main_counts[first_main] = main_counts.get(first_main, 0) + 1
                type_counts[cand["type"]] = type_counts.get(cand["type"], 0) + 1
                picked.append((key, cand, protein))
        return picked

    chosen = select(0)
    # Phase 267 보완: 고른 후보에 고기·생선 요리가 `DISH_PROTEIN_MIN` 개보다 적으면, 고기·생선
    # 요리를 그 수까지 먼저 고르고 다시 채운다(재료가 많은 냉장고에서 끼니가 되는 요리가 밀려나지
    # 않게)
    if sum(1 for _, _, protein in chosen if protein) < DISH_PROTEIN_MIN:
        chosen = select(DISH_PROTEIN_MIN)
    picked = [(key, cand) for key, cand, _ in chosen]
    picked.sort(key=lambda entry: entry[0])
    # 7. 묶음(고른 재료 수·반복 등급·모자람) 안에서 점수순을 지키되 같은 종류가 연달아 나오지 않게
    out: list[dict[str, Any]] = []
    start = 0
    while start < len(picked):
        end = start
        while end < len(picked) and picked[end][0][:3] == picked[start][0][:3]:
            end += 1
        pending = [cand for _, cand in picked[start:end]]
        while pending:
            last = out[-1]["type"] if out else None
            pos = next((i for i, cand in enumerate(pending) if cand["type"] != last), 0)
            out.append(pending.pop(pos))
        start = end
    return out


def state_dish_candidates(state: Mapping[str, Any]) -> list[dict[str, Any]]:
    """Phase 250: `candidate_dishes` 노드가 하는 일 — 그래프 상태로 `dish_candidates` 를 부른다."""
    ctx = state.get("request_context") or {}
    return dish_candidates(
        list(state.get("inventory") or []),
        selected_ids=list(state.get("selected_ids") or context_selected_ids(ctx)),
        fridge_only=bool(ctx.get("fridge_only")),
        max_cook_minutes=_request_max_cook(ctx),
        avoid=list(state.get("avoid") or []),
        recent=list(state.get("recent_menus") or []),
        cooked=list(state.get("recently_cooked") or []),
        disliked=list(state.get("disliked_menus") or []),
        prioritize_expiring=bool(ctx.get("prioritize_expiring", True)),
        # Phase 267 보완: 원하는 스타일 글의 낱말에 맞는 요리를 앞에 둔다(글은 싣지 않는다)
        style_preference=ctx.get("style_preference"),
    )


# ---------------------------------------------------------------------------
# route_decision (Phase 148)
# ---------------------------------------------------------------------------

TIER_LITE = "lite"
TIER_STANDARD = "standard"
# Phase 268: `deep`(DeepAgents 총괄 에이전트, LLM 최대 20회) 등급을 지웠다 — Phase 194 부터 어느
# 규칙·설정으로도 고르지 않았다. 옛 값이 경로에 실려 오면(테스트·옛 호출) standard 로 실행한다
# (`run_tier`).
TIER_ORDER: tuple[str, ...] = (TIER_LITE, TIER_STANDARD)
DECIDED_BY_RULES = "rules"
# Phase 268: 결정 모델(`AI_DECISION_MODE=model`)을 지웠다. 두 등급의 차이는 검색 한 번(고른 뒤
# 링크 찾기, 또는 후보 없이 만들 때의 사전 검색)뿐이고 그 검색은 한도·기억이 다시 거른다 — 그것을
# 정하려고 LLM 을 한 번 더 부를 이유가 없다. 설정 값은 받되 무시한다(워커 시작 때 한 번 알린다).
# 옛 실행 요약·응답의 `decided_by: "model"` 은 더는 만들지 않는다.
DECISION_MODES = (DECIDED_BY_RULES,)

# 결정 규칙 기준값 (docs/03-features/05-ai-menu-recommendation.md 2.11절 표)
# 마감까지 이보다 적게 남으면 lite
ROUTE_LITE_MAX_SECONDS = 60.0
# 재고가 이 개수 이하면 "재료가 적음"
ROUTE_FEW_ITEMS = 5
# 이 상태인 버킷은 "한도 부족" (ai_quota.build_bucket_status 와 같은 의미)
QUOTA_SHORT_STATES = frozenset({"LOW", "EXHAUSTED", "UNCONFIGURED"})
# 한 등급 올려 재생성할 때 마감까지 필요한 최소 시간
# Phase 193: standard 는 검색(최대 20초) 뒤에 생성하므로 30초로는 모자라 시간 초과가 잦았다 → 50초
ESCALATE_MIN_SECONDS: dict[str, float] = {TIER_STANDARD: 50.0}

# Phase 152: lite 를 고른 제한 사유 (이 사유로 고른 lite 는 재생성 때 올리지 않는다)
LIMIT_DEADLINE_SHORT = "deadline_short"
LIMIT_QUOTA_SHORT = "quota_short"

# ai_quota 버킷 이름 (DB 모듈을 끌어오지 않도록 문자열로 둔다)
_BUCKET_OPENAI_BULK = "openai_bulk"
_BUCKET_GEMINI_FREE = "gemini_free"  # ai_quota.BUCKET_GEMINI_FREE


@dataclass(frozen=True)
class RouteFeatures:
    """Summary features for `decide_route` (no names, only counts and quota states)."""

    inventory_count: int
    selected_count: int
    urgent_count: int
    fridge_only: bool
    exec_bucket_state: str = "AVAILABLE"
    openai_bulk_state: str = "AVAILABLE"
    gemini_requests_remaining: int = 0
    gemini_searches_remaining: int = 0
    seconds_left: float | None = None


@dataclass(frozen=True)
class Route:
    tier: str
    reason: str
    decided_by: str = DECIDED_BY_RULES
    allowed: tuple[str, ...] = field(default=(TIER_LITE,))
    # Phase 152: 한도·마감 때문에 lite 를 고른 사유 (LIMIT_*), 그 밖에는 None
    limit: str | None = None

    def as_state(self) -> dict[str, Any]:
        """Graph-state route. Phase 152: keeps the allowed tiers and the limit flag so the
        regenerate escalation stays inside the decision table (internal, not in `public_route`)."""
        return {
            "tier": self.tier,
            "reason": self.reason,
            "decided_by": self.decided_by,
            "allowed": list(self.allowed),
            "limit": self.limit,
        }


def _status_field(status: Any, name: str, default: Any) -> Any:
    if status is None:
        return default
    if isinstance(status, Mapping):
        return status.get(name, default)
    return getattr(status, name, default)


def route_features(
    state: MenuGraphState,
    *,
    statuses: Mapping[str, Any],
    exec_bucket: str,
    seconds_left: float | None,
) -> RouteFeatures:
    """Features from the graph state and the per-bucket quota statuses (`AiQuotaBucketStatus`
    or dicts with `status`/`requests_remaining`/`searches_remaining`)."""
    ctx = state.get("request_context") or {}
    inventory = list(state.get("inventory") or [])
    fridge_only = bool(ctx.get("fridge_only"))
    gemini = statuses.get(_BUCKET_GEMINI_FREE)
    gemini_state = str(_status_field(gemini, "status", "UNCONFIGURED"))
    gemini_usable = gemini_state in ("AVAILABLE", "LOW")
    requests_left = _status_field(gemini, "requests_remaining", 0)
    searches_left = _status_field(gemini, "searches_remaining", 0)
    return RouteFeatures(
        inventory_count=len(inventory),
        selected_count=len(state.get("selected_inventory") or []),
        urgent_count=sum(1 for r in inventory if is_expiring(r)),
        fridge_only=fridge_only,
        exec_bucket_state=str(
            _status_field(statuses.get(exec_bucket), "status", "AVAILABLE")
        ),
        openai_bulk_state=str(
            _status_field(statuses.get(_BUCKET_OPENAI_BULK), "status", "AVAILABLE")
        ),
        gemini_requests_remaining=int(requests_left or 0) if gemini_usable else 0,
        gemini_searches_remaining=int(searches_left or 0) if gemini_usable else 0,
        seconds_left=seconds_left,
    )


def decide_route(features: RouteFeatures) -> Route:
    """Rule table (cost 0). First matching row wins:

    | # | 조건 | 등급 |
    |---|---|---|
    | 1 | 마감까지 < ROUTE_LITE_MAX_SECONDS(60초) | lite |
    | 2 | 실행 버킷 또는 openai_bulk 가 LOW/EXHAUSTED | lite |
    | 3 | 냉장고 재료만 · 재고 ≤ ROUTE_FEW_ITEMS(5) | lite |
    | 4 | Gemini 검색 남은 횟수 0 · 재고 ≤ 5 | lite |
    | 5 | 그 밖 | standard |

    Phase 268: 두 등급은 **고르기 전에 검색을 하느냐**만 다르다(LLM 합성은 둘 다 한 번).
    - lite: 고르기 전에는 검색하지 않는다.
    - standard: 후보 없이 만드는 요청은 고르기 전에 재료 이름으로 한 번 검색한다.
    - 고른 뒤 링크 찾기(`attach_links` 노드)는 두 등급 모두 한다 — 그 제목으로 한 번, 남은 검색이
      예비분(`AI_LINK_SEARCH_RESERVE`) 이하면 건너뛰고 기억해 둔 링크가 있으면 검색하지 않는다.
      마감이 가까워 lite 로 간 실행(`deadline_short`)과 고르기 전에 이미 검색한 실행만 하지 않는다.
    결정 모델(`AI_DECISION_MODE=model`)은 지웠다 — 이 표만 쓴다.
    Phase 263: 가격 정보를 없앴다 — 가격 조사 여부(`price_research`)는 정하지 않는다.

    `allowed` = 이 요청에서 쓸 수 있는 등급(Phase 152 재생성 등급 올리기의 상한): 1·2번 행은 lite
    만(`limit` = deadline_short / quota_short), 그 밖에는 lite·standard."""
    f = features
    if f.seconds_left is not None and f.seconds_left < ROUTE_LITE_MAX_SECONDS:
        return Route(TIER_LITE, "마감이 가까워 간단히 생성", limit=LIMIT_DEADLINE_SHORT)
    if f.exec_bucket_state in QUOTA_SHORT_STATES or f.openai_bulk_state in QUOTA_SHORT_STATES:
        return Route(
            TIER_LITE,
            "OpenAI 무료 한도가 적어 간단히 생성",
            limit=LIMIT_QUOTA_SHORT,
        )
    allowed = (TIER_LITE, TIER_STANDARD)
    few = f.inventory_count <= ROUTE_FEW_ITEMS
    if f.fridge_only and few:
        tier, reason = TIER_LITE, "냉장고 재료만·재료가 적어 간단히 생성"
    elif f.gemini_searches_remaining <= 0 and few:
        tier, reason = TIER_LITE, "검색 한도가 없고 재료가 적어 간단히 생성"
    else:
        tier, reason = TIER_STANDARD, "레시피 검색 후 생성"
    return Route(tier, reason, allowed=allowed)


def next_tier(tier: str) -> str:
    """lite → standard (standard stays standard)."""
    if tier not in TIER_ORDER:
        return TIER_ORDER[-1]
    return TIER_ORDER[min(TIER_ORDER.index(tier) + 1, len(TIER_ORDER) - 1)]


def run_tier(route: Mapping[str, Any] | None) -> str:
    """Phase 268: 이 경로로 생성할 등급. 경로가 없거나(결정 노드 없이 만든 그래프) 모르는 값
    (지운 `deep` 등)이면 standard 로 실행한다 — 모르는 값은 한 줄 알린다."""
    tier = str((route or {}).get("tier") or "")
    if tier in TIER_ORDER:
        return tier
    if tier:
        logger.warning("route: unknown tier %r runs as %s", tier[:20], TIER_STANDARD)
    return TIER_STANDARD


def escalation_target_for(
    route: Mapping[str, Any] | None,
    *,
    can_escalate: Callable[[str], bool] | None = None,
) -> str | None:
    """Phase 148·152: the tier a regenerate may run at, or None to keep the tier.

    One step up (lite → standard), once per run, only to a tier in the route's `allowed`
    list, never for a lite chosen for quota or deadline reasons (`limit`), and only when
    `can_escalate(target)` (deadline) agrees. A route without `allowed` (built outside
    `decide_route`) keeps the Phase 148 behaviour."""
    if not route or not route.get("tier"):
        return None
    tier = str(route["tier"])
    if tier not in TIER_ORDER or route.get("escalated_from") or route.get("limit"):
        return None
    target = next_tier(tier)
    if target == tier:
        return None
    allowed = route.get("allowed")
    if allowed is not None and target not in allowed:
        return None
    if can_escalate is not None and not can_escalate(target):
        return None
    return target


def public_route(route: dict[str, Any] | None) -> dict[str, Any] | None:
    """Worker response `route` object. Phase 263: 가격 조사 상태(`price_lookup`)는 싣지 않는다
    (Rust 서버는 그 칸이 없어도 받고, 있어도 버린다)."""
    if not route:
        return None
    out: dict[str, Any] = {
        "tier": route.get("tier"),
        "reason": route.get("reason"),
        "decided_by": route.get("decided_by"),
    }
    if route.get("escalated_from"):
        out["escalated_from"] = route["escalated_from"]
    return out


# ---------------------------------------------------------------------------
# generate (prompt only; the supervisor call lives in the node)
# ---------------------------------------------------------------------------


# Phase 256: 재료 줄 설명에 붙이는 `as_is` 뜻 (Rust `AS_IS_LEGEND` 와 같은 글). 그런 재료가 프롬프트
# 재고에 있을 때만 붙인다(`menu_agent.inventory_prompt_block`).
AS_IS_LEGEND = "as_is=그대로 먹는 재료(요리에 쓰지 않음)"


def remaining_candidate_titles(
    candidates: Sequence[Mapping[str, Any]],
    kept_titles: Sequence[str],
    rejected_titles: Sequence[str] = (),
    repeat_titles: Sequence[str] = (),
) -> list[str]:
    """Phase 256: 다시 생성할 때 알려 주는 남은 후보 — 이미 고른 메뉴(`kept_titles`), 이번에 뺀
    메뉴(`rejected_titles`: 못 먹는 재료·조리 시간·냉장고 밖 재료 등 사유와 무관하게), 최근 추천·
    요리했거나 별로예요를 준 메뉴(`repeat_titles`)와 제목이 겹치지(`titles_overlap`) 않는 후보.
    방금 뺀 요리나 피할 요리를 다시 권하면 한 번뿐인 다시 생성이 헛돈다."""
    taken = [
        key
        for key in (
            normalize_title(str(t)) for t in (*kept_titles, *rejected_titles, *repeat_titles)
        )
        if key
    ]
    return [
        str(c["title"])
        for c in candidates
        if not any(titles_overlap(normalize_title(str(c["title"])), k) for k in taken)
    ]


def state_remaining_candidate_titles(
    state: Mapping[str, Any], kept_titles: Sequence[str]
) -> list[str]:
    """Phase 256: 그래프 상태로 남은 후보를 고른다 — 뺀 메뉴는 상태의 `rejections`(제목), 피할
    메뉴는 그래프가 순서에서 미루는 것과 같은 기록(최근 추천·요리·별로예요)."""
    return remaining_candidate_titles(
        list(state.get("dish_candidates") or []),
        kept_titles,
        rejected_titles=[
            str(r.get("title") or "") for r in state.get("rejections") or []
        ],
        repeat_titles=[
            *(state.get("recent_menus") or []),
            *(state.get("recently_cooked") or []),
            *(state.get("disliked_menus") or []),
        ],
    )


def regenerate_feedback(
    rejections: list[dict[str, Any]],
    kept_titles: list[str],
    repeat_titles: list[str],
    *,
    same_dish_type: str | None = None,
    candidate_titles: Sequence[str] | None = None,
) -> str:
    """Prompt section for the single regenerate pass (Phase 150: cook-time reasons and the
    `다른 종류도 섞어 주세요` line when the previous round was all one dish type).
    Phase 256: 실제로 없는 요리 이름으로 뺀 메뉴는 제목을 적지 않고 수만 적는다. 남은 후보
    (`candidate_titles`)가 있으면 그 이름을 잇고, 없으면 `UNREAL_RETRY_FEEDBACK` 를 붙인다.
    다른 사유(못 먹는 재료·조리 시간·냉장고 밖 재료)는 전과 같이 제목을 적는다."""
    lines = [
        "[다시 생성] 이전 답에서 아래 메뉴를 뺐어요. "
        "같은 이유에 걸리지 않는 다른 메뉴를 추천하세요."
    ]
    unreal = 0
    for r in rejections:
        names = ", ".join(r.get("names") or [])
        if r["reason"] == REJECT_AVOID:
            why = f"못 먹는 재료 사용({names})"
        elif r["reason"] == REJECT_COOK_TIME:
            why = (
                f"조리 시간이 조건보다 김({r.get('cook_minutes')}분, "
                f"조건 {r.get('max_cook_minutes')}분 이내)"
            )
        elif r["reason"] == REJECT_UNREAL:
            unreal += 1
            continue
        else:
            why = f"냉장고 밖 재료 사용({names})" if names else "냉장고 재료를 쓰지 않음"
        lines.append(f"- {r['title']}: {why}")
    remaining = list(candidate_titles or [])
    if unreal:
        line = f"{UNREAL_COUNT_FEEDBACK_HEAD}{unreal}{UNREAL_COUNT_FEEDBACK_TAIL}"
        if remaining:
            line += f"{UNREAL_REMAINING_CANDIDATES_HEAD}{', '.join(remaining)}"
        lines.append(line)
    if repeat_titles:
        lines.append(f"- 최근 추천·요리한 메뉴와 겹침(피하기): {_dumps(repeat_titles)}")
    if kept_titles:
        lines.append(f"- 이미 고른 메뉴(다시 추천하지 마세요): {_dumps(kept_titles)}")
    if same_dish_type:
        lines.append(f"- 메뉴 종류가 모두 {same_dish_type}이에요: {MIX_DISH_TYPES_FEEDBACK}")
    if unreal and not remaining:
        lines.append(UNREAL_RETRY_FEEDBACK)  # Phase 249
    return "\n".join(lines)


def state_research_from_candidates(
    state: Mapping[str, Any], from_query: bool | None = None
) -> bool:
    """Phase 256: 이 실행의 레시피 검색 질의를 후보 요리 이름으로 만드는지. 질의를 만든 쪽이 알려
    준 값(`from_query`: standard 등급의 `generate_for_tier`)이 있으면 그 값을 쓰고, 없으면(deep·
    옛 호출) 같은 후보 이름으로 같은 판단(`menu_agent.research_uses_candidates`)을 한다. 후보
    구역이 프롬프트에 실제로 있을 때만 True 다(머리말이 가리킬 구역이 있어야 한다)."""
    from app.services import menu_agent

    candidates = state.get("dish_candidates") or []
    if not dish_catalog.candidates_block(candidates):
        return False
    if from_query is not None:
        return from_query
    return menu_agent.research_uses_candidates([str(c["title"]) for c in candidates])


def state_catalog_choice_titles(state: Mapping[str, Any]) -> list[str]:
    """Phase 257: 이 실행의 응답 형식 `catalog_title` 에 넣을 후보 제목 — 프롬프트 후보 구역에
    실제로 실린 후보(`dish_catalog.catalog_choice_titles`: 3개 미만이면 빈 목록).
    Phase 267: 후보만 고르게 하는 요청이면 목록에 `strict` 표시를 붙인다(응답 형식에 `후보에 없음`
    값을 넣지 않는다)."""
    return dish_catalog.CatalogTitles(
        dish_catalog.catalog_choice_titles(list(state.get("dish_candidates") or [])),
        state_candidates_only(state),
    )


def state_candidates_only(state: Mapping[str, Any]) -> bool:
    """Phase 267: 이 실행이 후보만 고르게 하는 요청인지(`dish_catalog.candidates_only`) — 보인
    후보가 4개 이상이고 스타일·못 먹는 재료(가구 저장 + 요청)·조리 시간·고른 재료가 모두 없다."""
    from app.services import menu_agent

    ctx = state.get("request_context") or {}
    return dish_catalog.candidates_only(
        list(state.get("dish_candidates") or []),
        style_preference=ctx.get("style_preference"),
        has_avoid=bool(state.get("avoid")) or bool(ctx.get("exclude_ingredients")),
        max_cook_minutes=menu_agent.prompt_max_cook_minutes(ctx),
        has_selected=bool(state.get("selected_inventory")),
    )


def state_urgency(state: Mapping[str, Any]) -> bool:
    """Phase 256: 임박·개봉 규칙·설명·표시를 프롬프트에 싣는지(`prioritize_expiring`, 기본 True)."""
    return bool((state.get("request_context") or {}).get("prioritize_expiring", True))


def state_prompt_rules(
    state: Mapping[str, Any],
    *,
    web_search: bool,
    staples_text: str | None = None,
    search_tools: bool = False,
    research_from_candidates: bool | None = None,
    catalog_choice: bool = False,
) -> str:
    """Phase 256: 그래프 상태로 규칙 줄을 만든다(`menu_agent._phase23_prompt_rules`) — 후보가
    있는지, 프롬프트 재고에 `as_is` 재료가 있는지, 스타일·조리 시간·인분, 피할 메뉴·못 먹는 재료,
    검색 질의를 후보 이름으로 만드는지, 임박 재료 우선을 껐는지. `search_tools` 는 모델이 검색
    도구를 직접 쓰는 deep 등급."""
    from app.services import menu_agent

    ctx = state.get("request_context") or {}
    servings = ctx.get("servings")
    return menu_agent._phase23_prompt_rules(
        fridge_only=bool(ctx.get("fridge_only")),
        has_selected=bool(state.get("selected_inventory")),
        web_search=web_search,
        staples_text=staples_text,
        urgency_rule=state_urgency(state),
        has_candidates=bool(dish_catalog.candidates_block(state.get("dish_candidates") or [])),
        has_as_is=menu_agent.has_as_is_rows(state.get("other_inventory") or []),
        style_preference=ctx.get("style_preference"),
        servings=servings if isinstance(servings, int) and not isinstance(servings, bool) else None,
        context_rules=str(state.get("context_rules") or ""),
        research_from_candidates=state_research_from_candidates(state, research_from_candidates),
        max_cook_minutes=menu_agent.prompt_max_cook_minutes(ctx),
        search_tools=search_tools,
        # Phase 257: 응답 형식에 `catalog_title` 칸을 넣은 호출에서만 그 규칙 한 줄
        catalog_choice=catalog_choice,
        # Phase 267: 후보만 고르게 하는 요청이면 보충 이야기를 뺀다
        candidates_only=state_candidates_only(state),
    )


def build_generate_prompt(
    state: MenuGraphState,
    *,
    rules_text: str | None = None,
    feedback: str | None = None,
    web_search: bool = True,
    research: str | None = None,
    staples_text: str | None = None,
    research_from_candidates: bool | None = None,
    catalog_choice: bool = False,
) -> str:
    """Phase 263: 가격 정보를 없앴다 — 가격을 나중에 조사한다는 표시(`defer_prices`)가 없다. 후보가
    없을 때의 할 일 문장은 냉장고 재료 전용이 아니면 `TASK_SENTENCE_DEFAULT` 하나다.

    Phase 256: 구역 순서는 `menu_agent.compose_user_prompt` — 요청 조건(줄인 JSON) → 재고 →
    웹검색 참고(`research`, 표시 줄 안) → 실제 요리 후보 → 할 일 문장 → 규칙 → 자료 속 지시 금지
    문장(규칙의 마지막 줄) → 다시 생성 안내(`feedback`). `rules_text` 를 주지 않으면 상태로 규칙을
    만든다(`state_prompt_rules`). 준 규칙 글(옛 호출·테스트)이 금지 문장으로 끝나면 피할 메뉴·못
    먹는 재료 줄(`context_rules`)을 그 앞에 넣어 금지 문장이 마지막 줄이게 한다."""
    from app.services import menu_agent

    ctx = state["request_context"]
    fridge_only = bool(ctx.get("fridge_only"))
    candidate_block = dish_catalog.candidates_block(state.get("dish_candidates") or [])
    if candidate_block:
        # Phase 267: 후보만 고르게 하는 요청이면 보충 이야기가 없는 문장
        task_text = (
            menu_agent.CANDIDATE_TASK_SENTENCE_STRICT
            if state_candidates_only(state)
            else menu_agent.CANDIDATE_TASK_SENTENCE
        )
    elif fridge_only:
        task_text = menu_agent.TASK_SENTENCE_FRIDGE_ONLY
    else:
        task_text = menu_agent.TASK_SENTENCE_DEFAULT
    inventory_block = menu_agent.inventory_prompt_block(
        state.get("selected_inventory") or [],
        state.get("other_inventory") or [],
        state_urgency(state),
        # Phase 267: 후보에 쓰이지 않아 이름만 적는 품목
        list(state.get("other_names") or []),
    )
    if rules_text is None:
        all_rules = state_prompt_rules(
            state,
            web_search=web_search,
            staples_text=staples_text,
            # Phase 256: 검색을 하는데 검색 글이 프롬프트에 없으면 모델이 도구로 직접 검색하는
            # deep 등급(총괄 에이전트)이다 — 링크 기준이 "검색으로 실제 확인한 URL"
            search_tools=web_search and not research,
            research_from_candidates=research_from_candidates,
            catalog_choice=catalog_choice,
        )
    else:
        all_rules = rules_text
        context_rules = str(state.get("context_rules") or "")
        guard_line = f"- {menu_agent.DATA_ONLY_GUARD}"
        if context_rules:
            if all_rules.endswith(guard_line):
                all_rules = f"{all_rules[: -len(guard_line)]}{context_rules}\n{guard_line}"
            else:
                all_rules = f"{all_rules}\n{context_rules}"
    # Phase 261: 동네 기능을 없앴다 — 머리말에 `기준 지역:`·`선호 마트/쇼핑몰:` 줄이 없다.
    # Phase 238: 요청 조건·재고 이름과 메모·지난 메뉴 제목·못 먹는 재료는 JSON으로
    # 적어도 `<`·`>`가 그대로 남으므로, 가짜 시작·끝 표시를 만들지 못하게 `<`·`>`가 3개 이상 이어진
    # 곳을 지운다(`compose_user_prompt` 가 표시 줄 밖의 글 전체에 한다).
    return menu_agent.compose_user_prompt(
        head=(
            f"요청 조건: {_dumps(menu_agent.prompt_conditions(ctx))}\n"
            f"{inventory_block}\n\n"
        ),
        research_lines=menu_agent.research_prompt_lines(
            research,
            from_candidates=state_research_from_candidates(state, research_from_candidates),
        ),
        candidate_block=candidate_block,
        task=task_text,
        rules=all_rules,
        feedback=feedback,
    )


# ---------------------------------------------------------------------------
# verify_and_match
# ---------------------------------------------------------------------------


def _add_unique(target: list[str], value: str) -> None:
    if value and value not in target:
        target.append(value)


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

    def id_not_denied(self, ing: AvailableIngredient) -> bool:
        """Phase 230 (Rust `Matcher::id_not_denied`): LLM이 준 `matched_item_id`가 실제 냉장고
        품목이고, 그 품목이 필요한 재료와 분명히 다른 재료(금지 쌍·맛 표현·가공품)는 아닌지.
        `find`가 못 맞춘 재료에만 쓴다."""
        row = self.by_id.get(ing.matched_item_id) if ing.matched_item_id is not None else None
        return row is not None and not im.llm_id_denied(ing.name, row["name"])


def _matched_ingredient(name: str, amount: str, row: dict[str, Any]) -> AvailableIngredient:
    """Rust `matched_ingredient` (Phase 150: `insufficient` when the fridge amount is short)."""
    short = im.amount_insufficient(amount, row.get("quantity"), row.get("unit"))
    return AvailableIngredient(
        name=name,
        required_amount=amount,
        matched_item_id=row["id"],
        fridge_quantity=row.get("quantity"),
        fridge_unit=row.get("unit"),
        days_until_expiry=row.get("days_until_expiry"),
        insufficient=True if short else None,
    )


def _normalize_name(text: str) -> str:
    """Rust `normalize_name` (lowercase, whitespace removed)."""
    return "".join(text.lower().split())


def append_unmatched_as_missing(
    remaining: list[MissingIngredient],
    moved: list[MissingIngredient],
    unmatched: list[AvailableIngredient],
) -> None:
    """Phase 228 (Rust `append_unmatched_as_missing`): 냉장고와 맞지 않은 "보유 재료"를 부족 재료로
    옮긴다. 이름(소문자·공백 제거)이 이미 부족 재료나 보유로 옮겨진 재료에 있으면 넣지 않고,
    상한(`MAX_MISSING_INGREDIENTS`)에 닿으면 버린다. 필요량은 그대로(비어 있으면 `1개`),
    분류는 `ETC`."""
    for ing in unmatched:
        key = _normalize_name(ing.name)
        if (
            not key
            or len(remaining) >= MAX_MISSING_INGREDIENTS
            or any(_normalize_name(m.name) == key for m in [*remaining, *moved])
        ):
            continue
        amount = ing.required_amount.strip()
        if amount:
            remaining.append(MissingIngredient(name=ing.name, required_amount=amount))
        else:
            remaining.append(MissingIngredient(name=ing.name))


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
    for menu_index, menu in enumerate(output.menus):
        avail: list[AvailableIngredient] = []
        pantry: list[str] = []
        non_fridge: list[str] = []
        extra_names: list[str] = []
        # Phase 228: 냉장고와 맞지 않은 보유 재료(기본 양념 제외) — 일반 요청에서 부족 재료로 옮긴다
        unmatched_avail: list[AvailableIngredient] = []
        # Phase 230: 품목 번호는 맞지만 같은 재료로 확인되지 않아 연결 없이 보유로 둔 재료 수
        kept_unlinked = 0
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
            # Phase 228: 냉장고 어느 품목과도 맞지 않는 "보유 재료"는 보유로 두지 않는다.
            # 기본 양념이면 양념 목록으로, 아니면 부족 재료로 옮긴다(부족 재료 단계에서 합친다).
            # Phase 230: LLM이 실제 냉장고 품목을 가리켰고 분명히 다른 재료(금지 쌍·맛 표현·
            # 가공품)가 아니면 집에 있는 재료로 보고 연결 없이 보유로 둔다(`무` ↔ `조선무`).
            # 품목 번호가 없거나 없는 품목이거나 분명히 다른 재료일 때만 아래에서 옮긴다.
            if m.id_not_denied(ing):
                kept_unlinked += 1
                avail.append(
                    AvailableIngredient(name=ing.name, required_amount=ing.required_amount)
                )
                continue
            # Phase 230: 수식어·양이 붙었거나 여러 개를 한 줄에 적은 기본 양념도 양념으로 본다
            # (`소금 약간`, `물 500ml`, `소금, 후추`). 일부만 기본 양념이면 부족 재료 하나로 옮긴다.
            staples = im.match_pantry_staples(ing.name)
            if staples is not None:
                # Phase 228: 못 먹는 재료 확인이 원래 이름을 놓치지 않게 남긴다
                extra_names.append(ing.name.strip()[:150])
                for staple in staples:
                    _add_unique(pantry, staple)
            else:
                unmatched_avail.append(ing)
        if kept_unlinked:
            # Phase 230: 얼마나 자주 생기는지 볼 수 있게 남긴다(재료 이름은 남기지 않는다)
            logger.info(
                "verify: menu #%d valid id kept unlinked=%d (not confirmed, not denied)",
                menu_index,
                kept_unlinked,
            )
        for raw in menu.pantry_seasonings:
            if not isinstance(raw, str) or not raw.strip():
                continue
            # Phase 192·197: 양념은 화면에서 빠지거나 개수 상한에 잘려도
            # 못 먹는 재료 확인에는 모두 남긴다(`땅콩버터`, 13번째 `참기름`)
            extra_names.append(raw.strip()[:150])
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
            # Phase 228: 맞지 않은 보유 재료를 부족 재료 뒤에 붙인다
            # Phase 263: 가격 후보 다듬기·합계 계산·쇼핑 검색 링크 채우기는 없앴다
            append_unmatched_as_missing(remaining, moved, unmatched_avail)
            missing = remaining
        used_ids = {a.matched_item_id for a in avail if a.matched_item_id is not None}
        used_selected = [m.by_id[i]["name"] for i in effective_selected if i in used_ids]
        from app.services.menu_agent import sanitize_recipe_url

        verified = menu.model_copy(
            update={
                # Phase 256: 목록의 요리 제목과 띄어쓰기만 다르면 목록의 제목으로 맞춘다
                "title": dish_catalog.snap_title_or_none(menu.title) or menu.title,
                # Phase 230: http 레시피 주소는 https로 바꿔 남긴다(유튜브 확인 전에)
                "recipe_url": sanitize_recipe_url(menu.recipe_url),
                "available_ingredients": avail,
                "missing_ingredients": missing,
                "pantry_seasonings": pantry[:MAX_PANTRY_SEASONINGS],
                "used_selected_items": used_selected,
            }
        )
        candidates.append(
            {
                "menu": verified,
                "non_fridge": non_fridge,
                "extra_names": extra_names,
                "has_fridge_item": bool(used_ids),
            }
        )
    return candidates


# ---------------------------------------------------------------------------
# policy_filter
# ---------------------------------------------------------------------------


def excluded_hit(
    menu: RecommendedMenu,
    inventory: list[dict[str, Any]],
    excluded: list[str],
    extra_names: list[str] | None = None,
) -> str | None:
    """Rust `excluded_hit`: first avoid name found in owned (incl. matched fridge item names),
    missing ingredients, seasonings (Phase 192: also the raw non-staple ones in `extra_names`)
    or the menu title."""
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
    names.extend(extra_names or [])
    for ex in excluded:
        if any(im.avoid_hit(ex, n) for n in names) or im.avoid_hit_title(ex, menu.title):
            return ex
    return None


def excluded_menus_notice(hit_names: list[str], dropped: int) -> str | None:
    if dropped == 0:
        return None
    names = [n[:20] for n in hit_names[:3]]
    if len(hit_names) > 3:
        names.append(f"외 {len(hit_names) - 3}개")
    return f"못 먹는 재료({', '.join(names)})가 들어간 메뉴 {dropped}개를 뺐어요"


def cook_time_exceeds(cook_minutes: int | None, max_cook_minutes: int | None) -> bool:
    """Phase 150 (Rust `cook_time_exceeds`): clearly longer than the request limit —
    C > M × 1.2 and C > M + 10. No cook time or no limit → False (kept)."""
    if cook_minutes is None or max_cook_minutes is None:
        return False
    c, m = int(cook_minutes), int(max_cook_minutes)
    return c * 10 > m * COOK_TIME_RATIO_TENTHS and c > m + COOK_TIME_MARGIN_MINUTES


def long_cook_notice(dropped: int) -> str | None:
    """Rust `long_cook_notice`."""
    return f"조리 시간이 긴 메뉴 {dropped}개를 뺐어요" if dropped > 0 else None


def same_dish_type(menus: list[RecommendedMenu]) -> str | None:
    """Phase 150: the shared dish type when ≥3 menus all have the same known type (`기타` never
    counts), else None."""
    if len(menus) < SAME_DISH_TYPE_MIN_MENUS:
        return None
    types = {im.classify_dish_type(m.title) for m in menus}
    if len(types) != 1:
        return None
    only = next(iter(types))
    return None if only == im.rules().dish_type_other else only


def unreal_check_names(menu: RecommendedMenu, by_id: Mapping[Any, dict[str, Any]]) -> list[str]:
    """Phase 249 (Rust `unreal_check_names`): 제목 검사에 쓰는 메뉴의 재료 이름 — 보유 재료(맞춘
    냉장고 품목 이름 포함)와 부족 재료. 양념 분류(`SAUCE`) 품목과 맞춘 재료는 뺀다."""
    names: list[str] = []
    for a in menu.available_ingredients:
        row = by_id.get(a.matched_item_id) if a.matched_item_id is not None else None
        if row is not None:
            category = row.get("category")
            if str(getattr(category, "value", category) or "").strip().upper() == "SAUCE":
                continue
        names.append(a.name)
        if row is not None:
            names.append(str(row.get("name") or ""))
    names.extend(m.name for m in menu.missing_ingredients)
    return names


def unreal_menu_reason(
    menu: RecommendedMenu, inventory: list[dict[str, Any]], selected_ids: list[int]
) -> str | None:
    """Phase 249 (Rust `unreal_menu_reason`): 실제로 없는 요리 이름으로 보이면 그 사유. 사용자가
    그대로 먹는 재료를 직접 골랐으면 그 재료에 조리법을 붙인 제목 검사(C1)는 하지 않는다."""
    check_as_is = not any(r["id"] in selected_ids and row_eat_as_is(r) for r in inventory)
    by_id = {r["id"]: r for r in inventory}
    names = unreal_check_names(menu, by_id)
    reason = im.unreal_title_reason(menu.title, names, check_as_is)
    # Phase 250: 목록의 요리(`참치 두부 김치찌개` → 김치찌개)는 재료 나열 제목으로 보지 않는다.
    # 그대로 먹는 재료에 조리법을 붙인 제목(`as_is`)은 그대로 건다.
    listed = dish_catalog.in_catalog_or_none(menu.title) is not None
    if reason == im.UNREAL_INGREDIENT_LIST and listed:
        return None
    # Phase 267: 목록에 없는 제목은 더 엄격하게 본다(재료 두 개 + 요리 꼴, 목록의 요리 앞에 그
    # 요리에 넣지 않는 재료, 그대로 먹는 재료가 든 제목). 목록을 읽지 못하면 전과 같다.
    if reason is None and not listed:
        try:
            reason = dish_catalog.off_catalog_reason(
                menu.title, names, unreal_inventory_names(inventory), check_as_is
            )
        except Exception as exc:  # noqa: BLE001 - 목록 문제로 추천 전체가 실패하면 안 된다
            logger.warning("off-catalog check skipped (%s)", type(exc).__name__)
    return reason


def unreal_inventory_names(inventory: Sequence[Mapping[str, Any]]) -> list[str]:
    """Phase 267 (Rust `unreal_inventory_names`): 목록 밖 제목 검사에 쓰는 냉장고 품목 이름 —
    양념 분류(`SAUCE`) 품목은 뺀다(`unreal_check_names` 와 같은 기준)."""
    names: list[str] = []
    for row in inventory:
        category = row.get("category")
        if str(getattr(category, "value", category) or "").strip().upper() == "SAUCE":
            continue
        names.append(str(row.get("name") or ""))
    return names


# Phase 249 (Rust `UNREAL_FILL_MIN`·`UNREAL_ALL_FLAGGED_MAX`): 걸리지 않은 메뉴가 이보다 적으면
# 재료 나열 제목을 되살려 채우는 수, 모두 걸렸을 때 되살리는 재료 나열 제목의 최대 수
UNREAL_FILL_MIN = 2
UNREAL_ALL_FLAGGED_MAX = 3


def restore_unreal_held(
    held: list[dict[str, Any]], kept: list[RecommendedMenu] | None = None
) -> list[RecommendedMenu]:
    """Phase 249 (Rust `filter_unreal_menus` 의 2·3단계): 걸러 둔 메뉴 가운데 되살릴 메뉴.

    - 걸리지 않은 메뉴(`kept`)가 `UNREAL_FILL_MIN`개보다 적으면 재료 나열 제목(덜 심한 쪽)을 그
      수까지 되살린다. 그대로 먹는 재료에 조리법을 붙인 제목(`as_is`)은 되살리지 않는다.
    - 걸리지 않은 메뉴가 하나도 없으면 재료 나열 제목을 `UNREAL_ALL_FLAGGED_MAX`개까지, 그것도
      없으면 첫 메뉴 하나만 되살린다(0개로 끝내지 않는다).

    마지막 차례(`round`가 큰 쪽)에서 걸린 메뉴부터 되살리고, 차례 안에서는 원래 순서를 지킨다.
    같은 제목은 한 번만. 제목은 그대로 둔다."""
    kept = list(kept or [])
    if len(kept) >= UNREAL_FILL_MIN:
        return []
    ordered = sorted(held, key=lambda h: -int(h.get("round") or 0))  # 안정 정렬
    target = UNREAL_FILL_MIN if kept else UNREAL_ALL_FLAGGED_MAX
    restored: list[RecommendedMenu] = []
    seen = {normalize_title(m.title) for m in kept}
    for h in ordered:
        if len(kept) + len(restored) >= target:
            break
        # 다시 만든 차례가 같은 제목을 또 냈으면 한 번만 되살린다
        key = normalize_title(h["menu"].title)
        # Phase 267: 목록 밖 제목에 거는 덜 심한 사유(재료 두 개·다른 요리의 재료)도 되살릴 수 있다
        if h.get("kind") in im.UNREAL_RESTORABLE and key not in seen:
            seen.add(key)
            restored.append(h["menu"])
    if not kept and not restored and ordered:
        return [ordered[0]["menu"]]
    return restored


# Phase 251 (Rust `dish_catalog.rs` 의 같은 이름 상수): 모델이 낸 메뉴가 모두 실제로 없는 요리
# 이름에 걸렸을 때, 실제 요리 목록의 후보로 대신 만드는 메뉴 수·안내 문구·요약 문장·레시피 출처
CATALOG_FALLBACK_MAX_MENUS = 2
CATALOG_FALLBACK_NOTICE = (
    "AI가 알맞은 요리를 찾지 못해, 냉장고 재료로 만들 수 있는 요리를 대신 골랐어요."
)
CATALOG_FALLBACK_SUMMARY_HEAD = "냉장고에 있는 재료("
CATALOG_FALLBACK_SUMMARY_TAIL = (
    ")로 만들 수 있는 요리예요. 만드는 법은 레시피 링크에서 확인해 주세요."
)
CATALOG_FALLBACK_RECIPE_SOURCE = "만개의레시피 검색"
CATALOG_FALLBACK_AMOUNT = "적당량"
# Phase 251: `repeat_rank` 의 `별로예요` 등급 — 대신 만드는 메뉴에서 뺀다
REPEAT_RANK_DISLIKED = 3


def is_catalog_fallback_menu(menu: RecommendedMenu) -> bool:
    """Phase 251 (Rust `is_catalog_fallback_menu`): `catalog_fallback_menu` 가 만든 메뉴인지 —
    요약이 정해진 머리말·꼬리말이고 레시피 출처가 정해진 글이다. 이유 줄에서 `냉장고 재료만`을
    빼는 데 쓴다(워커가 만든 메뉴를 Rust 가 다시 계산할 때도 같은 결과)."""
    summary = menu.summary or ""
    return (
        menu.recipe_source == CATALOG_FALLBACK_RECIPE_SOURCE
        and summary.startswith(CATALOG_FALLBACK_SUMMARY_HEAD)
        and summary.endswith(CATALOG_FALLBACK_SUMMARY_TAIL)
    )


def catalog_fallback_avoided(dish: dish_catalog.Dish, avoid: Sequence[str]) -> bool:
    """Phase 251 (Rust `catalog_fallback_avoided`): 대신 만드는 메뉴는 모델이 조리법을 다시 보지
    않으므로, 못 먹는 재료(`ingredient_match.avoid_hit` — 가공품 포함: 돼지고기 → 햄·베이컨)가
    그 요리의 제목·주재료·**부재료** 어느 하나에라도 걸리면 True(부재료가 냉장고에 없어도 —
    김밥의 계란). 못 먹는 재료에 매운 음식이 있으면 `매운` 태그 요리도 True."""
    avoid = list(avoid)
    if not avoid:
        return False
    if avoids_spicy(avoid) and DISH_SPICY_TAG in dish.tags:
        return True
    return any(
        im.avoid_hit_title(ex, dish.title)
        or any(im.avoid_hit(ex, name) for name in (*dish.main, *dish.optional))
        for ex in avoid
    )


def catalog_fallback_menu(
    cand: Mapping[str, Any],
    inventory: list[dict[str, Any]],
    selected_ids: list[int] | None = None,
    avoid: Sequence[str] | None = None,
) -> RecommendedMenu | None:
    """Phase 251 (Rust `catalog_fallback_menu`): 실제 요리 목록의 후보 하나로 메뉴를 만든다.
    실제로 아는 것만 채운다 — 조리 순서·분량·가격은 지어내지 않는다.

    - 주재료가 모두 냉장고에 있는 후보만(`missing` 없음, 목록의 주재료 수 = 맞은 주재료 수 —
      일반 요청에서 있다고 치는 `밥`도 실제로 있어야 한다). 아니면 None.
    - 제목·조리 시간 = 목록 값, 종류 = 제목 분류, 난이도 = 스키마 기본값(`보통`).
    - 요약 = 정해진 문장 + 가진 주재료의 목록 이름.
    - 보유 재료 = 후보에 맞은 냉장고 품목(주재료, 부재료 순) — 이름은 품목 이름, 필요량은
      `적당량`(검증 단계의 기본값), 품목 번호·보유량·남은 일수는 품목 값.
    - 못 먹는 재료(`avoid`)가 그 요리의 제목·주재료·부재료에 걸리면 None
      (`catalog_fallback_avoided` — 부재료가 냉장고에 없어도).
    - 부족 재료·양념 = 없음. 레시피 = 만개의레시피 검색 링크. 유튜브 = 없음.
    - 고른 재료·임박 재료·이유 줄은 검증·설명 단계와 같은 계산. 단, 이유 줄에 `냉장고 재료만`은
      넣지 않는다(양념·부재료를 적지 않은 메뉴라 그렇게 말할 수 없다 — `is_catalog_fallback_menu`).
    - 만든 메뉴가 실제로 없는 요리 이름 검사에 걸리면(생기지 않아야 한다) None."""
    from app.services.menu_agent import _recipe_search_link

    cat = dish_catalog.catalog()
    index = cat.by_key.get(normalize_title(str(cand.get("title") or "")))
    if index is None:
        return None
    dish = cat.dishes[index]
    if cand.get("missing") or len(cand.get("main") or []) != len(dish.main):
        return None
    if catalog_fallback_avoided(dish, avoid or ()):
        return None
    selected, rows = candidate_rows(inventory, selected_ids)
    used: list[dict[str, Any]] = []
    for name in [*(cand.get("owned_main") or []), *(cand.get("owned_optional") or [])]:
        # 후보를 고를 때와 같은 목록에서 같은 이름의 첫 품목(점수가 같으면 앞 품목이 맞았다)
        row = next((r for r in rows if str(r.get("name") or "") == name), None)
        if row is None:
            return None
        if all(u["id"] != row["id"] for u in used):
            used.append(row)
    if not used:
        return None
    used_ids = {r["id"] for r in used}
    by_id = {r["id"]: r for r in inventory}
    menu = RecommendedMenu(
        title=dish.title,
        summary=(
            f"{CATALOG_FALLBACK_SUMMARY_HEAD}{', '.join(cand.get('main') or [])}"
            f"{CATALOG_FALLBACK_SUMMARY_TAIL}"
        ),
        cook_minutes=dish.minutes,
        recipe_url=_recipe_search_link(dish.title),
        recipe_source=CATALOG_FALLBACK_RECIPE_SOURCE,
        available_ingredients=[
            _matched_ingredient(str(r["name"]), CATALOG_FALLBACK_AMOUNT, r) for r in used
        ],
        used_selected_items=[str(by_id[i]["name"]) for i in selected if i in used_ids],
        dish_type=im.classify_dish_type(dish.title),
    )
    expiring = [str(r["name"]) for r in _expiring_rows(menu, by_id)]
    menu = menu.model_copy(
        update={"used_expiring_items": expiring, "expiring_used_count": len(expiring)}
    )
    if unreal_menu_reason(menu, inventory, list(selected_ids or [])) is not None:
        return None
    return menu.model_copy(update={"reason_line": build_reason_line(menu, inventory)})


# Phase 267 보완 (Rust `CATALOG_FALLBACK_STAPLE_MAX_MINUTES`): 대신 만드는 메뉴로 먼저 고르는 대표
# 가정식의 조리 시간 상한
CATALOG_FALLBACK_STAPLE_MAX_MINUTES = 30


def catalog_fallback_staple(menu: RecommendedMenu) -> bool:
    """Phase 267 보완 (Rust `catalog_fallback_staple`): 대신 만든 메뉴가 금방 만드는 대표 가정식인지
    — 목록의 그 요리에 `대표` 태그가 있고 조리 시간이 `CATALOG_FALLBACK_STAPLE_MAX_MINUTES` 분
    이하다. 모델 없이 내놓는 메뉴는 누구나 아는 요리부터 고른다."""
    cat = dish_catalog.catalog()
    index = cat.by_key.get(normalize_title(menu.title))
    if index is None:
        return False
    dish = cat.dishes[index]
    return DISH_POPULAR_TAG in dish.tags and dish.minutes <= CATALOG_FALLBACK_STAPLE_MAX_MINUTES


def catalog_fallback_menus(
    candidates: Sequence[Mapping[str, Any]],
    inventory: list[dict[str, Any]],
    selected_ids: list[int] | None = None,
    limit: int = CATALOG_FALLBACK_MAX_MENUS,
    *,
    avoid: Sequence[str] | None = None,
    recent: Sequence[str] | None = None,
    cooked: Sequence[str] | None = None,
    disliked: Sequence[str] | None = None,
    kept: Sequence[RecommendedMenu] = (),
) -> list[RecommendedMenu]:
    """Phase 251 (Rust `catalog_fallback_menus`): 후보 순서대로, 주재료가 모두 있는 후보로 메뉴를
    `limit`개까지 만든다. 둘째부터는 이미 고른 메뉴와 종류가 다른 후보를 먼저 찾고, 없으면 다음
    후보를 쓴다. 만들 수 있는 후보가 없으면 빈 목록.
    Phase 267 보완: 종류가 다른 후보 가운데 금방 만드는 대표 가정식(`catalog_fallback_staple` —
    `대표` 태그, 30분 이하)을 먼저 고른다(첫 메뉴 포함).

    - 못 먹는 재료(`avoid`)가 제목·주재료·부재료에 걸리는 요리는 만들지 않는다.
    - `별로예요`를 준 메뉴(`repeat_rank` 3)는 만들지 않는다 — 그것뿐이면 빈 목록(Phase 249 대로).
    - 최근에 추천했거나(1) 요리한(2) 메뉴는 새 메뉴(0)가 하나라도 있으면 쓰지 않는다.
    - Phase 267 (Rust `catalog_fill_menus`): `kept`(이미 고른 메뉴 — 모자란 자리만 채울 때)와
      제목이 겹치거나(`titles_overlap`) 같은 묶음(`family` — 그 묶음의 상한까지)인 후보는 쓰지
      않고, 종류도 `kept` 와 다른 후보를 먼저 찾는다."""
    kept = list(kept)
    kept_keys = [normalize_title(m.title) for m in kept]
    family_counts: dict[str, int] = {}
    if kept:
        cat = dish_catalog.catalog()
        for m in kept:
            base = dish_catalog.in_catalog(m.title)
            family = cat.dishes[cat.by_key[normalize_title(base)]].family if base else None
            if family is not None:
                family_counts[family] = family_counts.get(family, 0) + 1
    built: list[tuple[int, RecommendedMenu]] = []
    for cand in candidates:
        if kept:
            key = normalize_title(str(cand.get("title") or ""))
            if any(titles_overlap(key, k) for k in kept_keys):
                continue
            index = dish_catalog.catalog().by_key.get(key)
            family = dish_catalog.catalog().dishes[index].family if index is not None else None
            if family is not None and family_counts.get(family, 0) >= dish_catalog.family_limit(
                family
            ):
                continue
        rank = repeat_rank(
            str(cand.get("title") or ""),
            list(recent or []),
            list(cooked or []),
            list(disliked or []),
        )
        if rank >= REPEAT_RANK_DISLIKED:
            continue
        menu = catalog_fallback_menu(cand, inventory, selected_ids, avoid)
        if menu is not None:
            built.append((rank, menu))
    fresh = [menu for rank, menu in built if rank == 0]
    pool = fresh or [menu for _, menu in built]
    picked: list[RecommendedMenu] = []
    kept_types = {m.dish_type or im.classify_dish_type(m.title) for m in kept}
    while pool and len(picked) < limit:
        types = kept_types | {m.dish_type for m in picked}
        # Phase 267 보완: 종류가 다른 후보 가운데 금방 만드는 대표 가정식
        # (`catalog_fallback_staple`)을 먼저 찾고, 없으면 종류가 다른 첫 후보, 그것도 없으면 첫 후보
        fresh_type = [i for i, m in enumerate(pool) if m.dish_type not in types]
        pos = next(
            (i for i in fresh_type if catalog_fallback_staple(pool[i])),
            fresh_type[0] if fresh_type else 0,
        )
        picked.append(pool.pop(pos))
    return picked


# Phase 252: 실제 요리 목록의 후보로 대신 만든 사유 코드 (Rust `CATALOG_FALLBACK_REASON_*`)
CATALOG_FALLBACK_REASON_ALL_UNREAL = "all_unreal"
CATALOG_FALLBACK_REASON_NO_MENU = "no_menu"
# Phase 267: 쓸 메뉴가 하나는 있어 모자란 자리만 목록의 후보로 채웠다
CATALOG_FALLBACK_REASON_PARTIAL_FILL = "partial_fill"
CATALOG_FALLBACK_REASONS = (
    CATALOG_FALLBACK_REASON_ALL_UNREAL,
    CATALOG_FALLBACK_REASON_NO_MENU,
    CATALOG_FALLBACK_REASON_PARTIAL_FILL,
)


def catalog_fallback_reason(flagged: int, built: int, kept: int = 0) -> str | None:
    """Phase 252 (Rust `catalog_fallback_reason`): 대신 만든 사유 코드. 만들지 않았으면 None,
    실제로 없는 요리 이름에 걸린 메뉴가 있었으면 `all_unreal`, 없었으면 `no_menu`.
    Phase 267: 쓸 메뉴가 남아 있어(`kept` > 0) 모자란 자리만 채웠으면 `partial_fill`."""
    if built <= 0:
        return None
    if kept > 0:
        return CATALOG_FALLBACK_REASON_PARTIAL_FILL
    return CATALOG_FALLBACK_REASON_ALL_UNREAL if flagged > 0 else CATALOG_FALLBACK_REASON_NO_MENU


def state_fill_menus(
    state: Mapping[str, Any], kept: Sequence[RecommendedMenu]
) -> list[RecommendedMenu]:
    """Phase 267: 그래프 상태로, 쓸 메뉴(`kept`)가 `MIN_USABLE_MENUS` 개보다 적을 때 실제 요리
    목록의 후보로 모자란 자리를 채울 메뉴(LLM 호출 없음). 모자라지 않거나 만들 수 있는 후보가
    없으면 빈 목록. 후보는 요청 조건(고른 재료·냉장고 재료 전용·조리 시간·못 먹는 재료·기록)으로
    이미 고른 것이다. 실패해도 추천은 그대로 진행한다.
    쓸 메뉴가 남아 있을 때의 채우기는 설정(`ai_catalog_partial_fill_enabled`)으로 끌 수 있다."""
    kept = list(kept)
    need = MIN_USABLE_MENUS - len(kept)
    if need <= 0:
        return []
    if kept:
        # 설정(`AI_CATALOG_PARTIAL_FILL_ENABLED=false`)으로 끄면 쓸 메뉴가 남아 있을 때는 채우지
        # 않는다(Phase 252 까지의 동작)
        from app.services import menu_agent

        if not menu_agent.catalog_partial_fill_enabled():
            return []
    try:
        return catalog_fallback_menus(
            list(state.get("dish_candidates") or []),
            state["inventory"],
            list(state.get("selected_ids") or []),
            need,
            avoid=list(state.get("avoid") or []),
            recent=list(state.get("recent_menus") or []),
            cooked=list(state.get("recently_cooked") or []),
            disliked=list(state.get("disliked_menus") or []),
            kept=kept,
        )
    except Exception as exc:  # noqa: BLE001 - 대신 고르기는 선택 사항
        logger.warning("catalog fallback skipped (%s)", type(exc).__name__)
        return []


def policy_filter(
    candidates: list[dict[str, Any]],
    inventory: list[dict[str, Any]],
    *,
    avoid: list[str],
    fridge_only: bool,
    previous_kept: list[RecommendedMenu] | None = None,
    max_cook_minutes: int | None = None,
    selected_ids: list[int] | None = None,
) -> dict[str, Any]:
    """Drop fridge-only violators, menus with avoid ingredients and (Phase 150) menus clearly
    longer than `max_cook_minutes`; menus repeating an already kept title (from the previous
    round) are skipped. Returns kept menus (previous first), this round's rejections, the number
    of cook-time drops and the round's single dish type (≥3 menus, see `same_dish_type`)."""
    kept = list(previous_kept or [])
    cook_dropped = 0
    # 앞 차례에서 고른 메뉴와 같은 이름만 건너뛴다(한 차례 안의 중복은 Rust처럼 그대로 둔다).
    previous_keys = {normalize_title(k.title) for k in kept}
    rejections: list[dict[str, Any]] = []
    hits: list[str] = []
    unreal_held: list[dict[str, Any]] = []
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
        hit = excluded_hit(menu, inventory, avoid, cand.get("extra_names"))
        if hit is not None:
            rejections.append({"title": menu.title, "reason": REJECT_AVOID, "names": [hit]})
            hits.append(hit)
            continue
        if cook_time_exceeds(menu.cook_minutes, max_cook_minutes):
            rejections.append(
                {
                    "title": menu.title,
                    "reason": REJECT_COOK_TIME,
                    "names": [],
                    "cook_minutes": menu.cook_minutes,
                    "max_cook_minutes": max_cook_minutes,
                }
            )
            cook_dropped += 1
            continue
        # Phase 249: 실제로 없는 요리 이름. 여기서는 빼 두기만 하고(`unreal_held`), 다시 만들어도
        # 쓸 메뉴가 하나도 없을 때 rerank 가 되살린다 — 이 규칙 때문에 메뉴가 0개가 되지는 않는다.
        kind = unreal_menu_reason(menu, inventory, list(selected_ids or []))
        if kind is not None:
            rejections.append(
                {"title": menu.title, "reason": REJECT_UNREAL, "names": [], "kind": kind}
            )
            unreal_held.append({"menu": menu, "kind": kind})
            continue
        if previous_keys and normalize_title(menu.title) in previous_keys:
            continue
        kept.append(menu)
    return {
        "kept_menus": kept,
        "round_rejections": rejections,
        "avoid_hits": hits,
        "cook_dropped": cook_dropped,
        "same_dish_type": same_dish_type([c["menu"] for c in candidates]),
        "unreal_held": unreal_held,
    }


def should_regenerate(
    *,
    kept_count: int,
    generations: int,
    round_rejections: list[dict[str, Any]],
    raw_menu_count: int,
    budget_ok: bool,
    escalatable: bool = False,
    fill_count: int = 0,
) -> bool:
    """Conditional edge after `policy_filter`: one more `generate` only when fewer than
    `MIN_USABLE_MENUS` menus are usable, this round rejected something (or produced nothing),
    no regenerate has run yet and the deadline / LLM-call budget allows it.

    Phase 148: when the retry can run one tier higher (`escalatable`), too few menus is enough
    on its own (a cheap tier that produced one menu gets one upgraded retry).

    Phase 267: `fill_count` 는 실제 요리 목록의 후보로 모자란 자리를 채울 수 있는 메뉴 수
    (`state_fill_menus` — 모자란 자리 채우기를 설정으로 끄면 언제나 0 이다). 쓸 메뉴가 하나라도
    있고 채워서 `MIN_USABLE_MENUS` 개가 되면(`fill_count >= MIN_USABLE_MENUS − kept_count`) 다시
    만들지 않는다(LLM 호출 한 번을 아낀다 — 뺀 이유가 무엇이든). 그 밖에는 Phase 267 전과 같다:
    채울 수 없으면(후보가 없거나 설정으로 껐으면) 뺀 이유가 실제로 없는 요리 이름뿐이어도 한 번
    다시 만든다(등급을 올릴 수 있으면 올려서)."""
    if not (
        kept_count < MIN_USABLE_MENUS
        and generations <= MAX_REGENERATIONS
        and (bool(round_rejections) or raw_menu_count == 0 or escalatable)
        and budget_ok
    ):
        return False
    # Phase 267: 쓸 메뉴가 있고 목록의 후보로 모자란 자리를 모두 채울 수 있을 때만 다시 만들지
    # 않는다
    return not (kept_count > 0 and fill_count >= MIN_USABLE_MENUS - kept_count)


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


def repeat_rank(
    title: str,
    recent: list[str],
    cooked: list[str],
    disliked: list[str] | None = None,
) -> int:
    """0 = new, 1 = overlaps a recent recommendation, 2 = cooked within 3 days,
    3 = rated `별로예요` in the last 60 days (Phase 164)."""
    key = normalize_title(title)
    if disliked and any(titles_overlap(key, normalize_title(t)) for t in disliked):
        return 3
    if any(titles_overlap(key, normalize_title(t)) for t in cooked):
        return 2
    if any(titles_overlap(key, normalize_title(t)) for t in recent):
        return 1
    return 0


def _expiring_coverage(menu: RecommendedMenu, by_id: dict[Any, dict[str, Any]]) -> int:
    # Phase 249: 그대로 먹는 재료는 점수에 넣지 않는다(억지로 넣은 메뉴가 앞에 오지 않게)
    return sum(
        max(row_urgency(r), 1) for r in _expiring_rows(menu, by_id) if not row_eat_as_is(r)
    )


def _off_catalog(menu: RecommendedMenu) -> int:
    """Phase 250: 정렬 키 — 실제 요리 목록의 요리면 0, 아니면 1(목록의 요리가 앞)."""
    return 0 if dish_catalog.in_catalog_or_none(menu.title) is not None else 1


def dish_type_score(
    dish_type: str,
    cooked_dish_types: Mapping[str, int] | None,
    liked_dish_types: Mapping[str, int] | None,
) -> int:
    """Phase 164 (Rust `MenuHistory::dish_type_score`): cooked count + likes × weight."""
    cooked = max(int((cooked_dish_types or {}).get(dish_type, 0)), 0)
    liked = max(int((liked_dish_types or {}).get(dish_type, 0)), 0)
    return cooked + liked * LIKED_DISH_TYPE_WEIGHT


def cooked_type_tiebreak(
    menus: list[RecommendedMenu],
    by_id: dict[Any, dict[str, Any]],
    *,
    prioritize_expiring: bool,
    recent: list[str],
    cooked: list[str],
    cooked_dish_types: Mapping[str, int] | None,
    disliked: list[str] | None = None,
    liked_dish_types: Mapping[str, int] | None = None,
) -> list[RecommendedMenu]:
    """Phase 150 (Rust `cooked_type_tiebreak`): within equal (repeat rank, selected count,
    expiring coverage when prioritizing) keys, dish types cooked more often in the last 60 days
    come slightly earlier (stable; no history → unchanged).
    Phase 164: each like of the dish type adds `LIKED_DISH_TYPE_WEIGHT` to the count."""
    if not cooked_dish_types and not liked_dish_types:
        return list(menus)

    def key(mm: RecommendedMenu) -> tuple[int, int, int, int, int]:
        count = dish_type_score(
            mm.dish_type or im.classify_dish_type(mm.title), cooked_dish_types, liked_dish_types
        )
        return (
            repeat_rank(mm.title, recent, cooked, disliked),
            -len(mm.used_selected_items),
            # Phase 250 → Phase 267: 목록 밖 요리는 임박 재료 점수보다 먼저 본다(뒤로)
            _off_catalog(mm),
            -_expiring_coverage(mm, by_id) if prioritize_expiring else 0,
            -count,
        )

    return sorted(menus, key=key)


def diversify_top_two(
    menus: list[RecommendedMenu],
    recent: list[str],
    cooked: list[str],
    disliked: list[str] | None = None,
) -> list[RecommendedMenu]:
    """Phase 150 (Rust `diversify_top_two`): when the first two menus share a known dish type,
    the first later menu of another type with the same repeat rank and the same number of
    selected ingredients as the second menu moves to the second place (earlier rules win;
    otherwise unchanged)."""
    if len(menus) < 3:
        return list(menus)
    other = im.rules().dish_type_other
    first, second = menus[0].dish_type, menus[1].dish_type
    if first is None or first == other or first != second:
        return list(menus)
    rank = repeat_rank(menus[1].title, recent, cooked, disliked)
    selected = len(menus[1].used_selected_items)
    for j in range(2, len(menus)):
        cand = menus[j]
        if (
            cand.dish_type != first
            and repeat_rank(cand.title, recent, cooked, disliked) == rank
            and len(cand.used_selected_items) == selected
        ):
            out = list(menus)
            out.insert(1, out.pop(j))
            return out
    return list(menus)


def rerank(
    menus: list[RecommendedMenu],
    inventory: list[dict[str, Any]],
    *,
    selected_ids: list[int],
    prioritize_expiring: bool,
    recent: list[str],
    cooked: list[str],
    fallback_notice: str | None,
    cooked_dish_types: Mapping[str, int] | None = None,
    disliked: list[str] | None = None,
    liked_dish_types: Mapping[str, int] | None = None,
) -> tuple[list[RecommendedMenu], str | None]:
    """Selected-first (and expiring coverage when prioritizing), then repeats to the back.
    Phase 150: `dish_type` on every menu, cooked-type tie-breaker, top-two diversity.
    Phase 250: 고른 재료 수·임박 재료 점수가 같으면 실제 요리 목록의 요리를 앞에 둔다.
    Phase 267: 고른 재료 수 다음에 바로 실제 요리 목록의 요리인지를 본다 — 목록 밖 요리는 임박
    재료를 더 써도 목록의 요리 뒤다."""
    by_id = {r["id"]: r for r in inventory}
    effective_selected = [i for i in dict.fromkeys(selected_ids) if i in by_id]
    ordered = [m.model_copy(update={"dish_type": im.classify_dish_type(m.title)}) for m in menus]
    # Phase 267: 고른 재료 수 → 목록의 요리 먼저 → 임박 재료 점수(Phase 250 은 임박 재료 점수가
    # 같을 때만 목록을 봤다 — 지어낸 이름이 임박 재료를 많이 적어 앞에 오곤 했다)
    if prioritize_expiring:
        ordered.sort(
            key=lambda mm: (
                -len(mm.used_selected_items),
                _off_catalog(mm),
                -_expiring_coverage(mm, by_id),
            )
        )
    else:
        ordered.sort(key=lambda mm: (-len(mm.used_selected_items), _off_catalog(mm)))
    if (
        effective_selected
        and fallback_notice is None
        and any(not mm.used_selected_items for mm in ordered)
    ):
        fallback_notice = DEFAULT_FALLBACK_NOTICE
    if recent or cooked or disliked:
        ordered.sort(key=lambda mm: repeat_rank(mm.title, recent, cooked, disliked))
    ordered = cooked_type_tiebreak(
        ordered,
        by_id,
        prioritize_expiring=prioritize_expiring,
        recent=recent,
        cooked=cooked,
        cooked_dish_types=cooked_dish_types,
        disliked=disliked,
        liked_dish_types=liked_dish_types,
    )
    return diversify_top_two(ordered, recent, cooked, disliked), fallback_notice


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
    # Phase 249: 그대로 먹는 재료(과일·간식·음료)는 임박 재료 활용으로 내세우지 않는다
    expiring = sorted(
        (r for r in _expiring_rows(menu, by_id) if not row_eat_as_is(r)),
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
    # Phase 251: 실제 요리 목록으로 대신 만든 메뉴는 양념·부재료를 적지 않으므로 말하지 않는다
    if (
        not menu.missing_ingredients
        and any(a.matched_item_id is not None for a in menu.available_ingredients)
        and not is_catalog_fallback_menu(menu)
    ):
        parts.append(["냉장고 재료만"])
    if menu.cook_minutes is not None and menu.cook_minutes <= SHORT_COOK_MINUTES:
        parts.append([f"{menu.cook_minutes}분 요리"])
    return parts


def build_reason_line(menu: RecommendedMenu, inventory: list[dict[str, Any]]) -> str | None:
    """Rust `build_reason_line`: first one or two reasons joined by ` · `, at most 40 chars."""
    by_id = {r["id"]: r for r in inventory}
    parts = _reason_parts(menu, by_id)

    def fits(s: str) -> bool:
        return len(s) <= REASON_LINE_MAX_CHARS

    line = _base_reason_line(parts, fits)
    if any(a.insufficient for a in menu.available_ingredients):
        # Phase 150: 양 부족은 가장 낮은 순위 — 40자 안에 들어갈 때만 덧붙인다.
        if line is None:
            return INSUFFICIENT_REASON
        if fits(f"{line} · {INSUFFICIENT_REASON}"):
            return f"{line} · {INSUFFICIENT_REASON}"
    return line


def _base_reason_line(parts: list[list[str]], fits: Callable[[str], bool]) -> str | None:
    if not parts:
        return None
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


def _request_max_cook(request_context: Mapping[str, Any]) -> int | None:
    raw = request_context.get("max_cook_minutes")
    if isinstance(raw, bool) or not isinstance(raw, int):
        return None
    return raw


# ---------------------------------------------------------------------------
# Phase 241: 실행 요약(trace) — 수치·코드만 담는다(재료·메뉴 이름, 사용자 글, URL 없음)
# ---------------------------------------------------------------------------

TRACE_MAX_NODES = 40
_TRACE_REJECT_CODES = (REJECT_AVOID, REJECT_NON_FRIDGE, REJECT_COOK_TIME, REJECT_UNREAL)
_TRACE_TIERS = ("lite", "standard")


def _trace_int(value: Any) -> int:
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        return 0
    return max(0, int(value))


def _trace_code(value: Any, allowed: tuple[str, ...]) -> str | None:
    """정해진 코드만 통과시킨다(그 밖의 글은 요약에 넣지 않는다)."""
    return value if isinstance(value, str) and value in allowed else None


def build_trace(state: Mapping[str, Any]) -> dict[str, Any]:
    """Phase 241: 그래프 상태에서 실행 요약을 만든다. 수치·불리언·정해진 코드만 담는다
    (Phase 119: 재료·메뉴 이름, 사용자 글, URL은 로그·요약에 남기지 않는다).

    키: nodes [{node, ms}] (실행 순서, 최대 `TRACE_MAX_NODES`), nodes_dropped(상한을 넘은 수,
    있을 때만), total_ms, generations, menus, rejections {사유 코드: 수},
    dropped {avoid, cook_time, fridge_only, verification, unreal},
    route {tier, decided_by, escalated_from?, limit?} (결정이
    있을 때만; Phase 263: 가격 조사 수치 `price_lookup` 은 없앴다),
    fallback {regenerate_failed, fallback_notice, unreal_kept},
    catalog {candidates, in_catalog, off_catalog} (Phase 250: 실제 요리 목록의 후보 수, 돌려준
    메뉴 가운데 목록의 요리 수·목록 밖 요리 수).
    Phase 249: rejections 에 `unreal_dish`(실제로 없는 요리 이름) 코드가 생기고, 걸린 메뉴가
    있었던 실행에만 dropped.unreal(그 사유로 걸린 수)·fallback.unreal_kept(다른 메뉴가 모자라
    되살린 수)가 생긴다.
    Phase 251: 모두 걸려 실제 요리 목록의 후보로 대신 만든 실행에만 fallback.catalog_fallback
    (true)이 생긴다.
    Phase 252: 그 실행에 fallback.catalog_fallback_reason(`all_unreal`·`no_menu`)도 생긴다.
    Phase 257: 응답 형식에 `catalog_title` 칸을 넣은 실행에만 catalog.picked(제목을 그 칸의 후보로
    정한 메뉴 수)·catalog.not_in_list(`후보에 없음`이거나 값이 없던·목록에 없던 메뉴 수)가 생긴다
    (다시 생성한 차례까지 더한 수).
    Phase 268: attach_links 가 링크가 필요한 메뉴를 본 실행에만 links {searched(검색 질의에 실은
    제목 수), cached(기억해 둔 링크를 쓴 메뉴 수), attached(레시피 링크를 붙인 메뉴 수),
    skipped_quota(검색 한도가 적거나 없어 검색하지 않은 제목 수)}가 생긴다."""
    meta = state.get("trace_meta") or {}
    nodes = [
        {"node": str(n.get("node"))[:40], "ms": _trace_int(n.get("ms"))}
        for n in list(meta.get("nodes") or [])[:TRACE_MAX_NODES]
    ]
    t0 = meta.get("t0")
    total_ms = (
        int((time.perf_counter() - t0) * 1000)
        if isinstance(t0, float)
        else sum(n["ms"] for n in nodes)
    )
    rejections: dict[str, int] = {}
    for rejection in state.get("rejections") or []:
        code = _trace_code(rejection.get("reason"), _TRACE_REJECT_CODES) or "other"
        rejections[code] = rejections.get(code, 0) + 1
    trace: dict[str, Any] = {
        "nodes": nodes,
        "total_ms": max(0, total_ms),
        "generations": _trace_int(state.get("generations")),
        "menus": len(state.get("kept_menus") or []),
        "rejections": rejections,
        "dropped": {
            "avoid": _trace_int(state.get("avoid_dropped")),
            "cook_time": _trace_int(state.get("cook_dropped")),
            "fridge_only": rejections.get(REJECT_NON_FRIDGE, 0),
            "verification": _trace_int(meta.get("verify_dropped")),
        },
        "fallback": {
            "regenerate_failed": bool(state.get("regenerate_failed")),
            "fallback_notice": bool(state.get("fallback_notice")),
        },
    }
    # Phase 249: 선택 키 — 실제로 없는 요리 이름에 걸린 메뉴가 있었던 실행에만 생긴다
    if rejections.get(REJECT_UNREAL):
        trace["dropped"]["unreal"] = rejections[REJECT_UNREAL]
        # Phase 267: 세부 사유별 수(정해진 코드만) — 사유 코드 자체는 `unreal_dish` 하나다
        kinds: dict[str, int] = {}
        for rejection in state.get("rejections") or []:
            if rejection.get("reason") != REJECT_UNREAL:
                continue
            kind = _trace_code(rejection.get("kind"), im.UNREAL_KINDS) or "other"
            kinds[kind] = kinds.get(kind, 0) + 1
        trace["dropped"]["unreal_kinds"] = kinds
    unreal_kept = _trace_int(state.get("unreal_kept"))
    if unreal_kept:
        trace["fallback"]["unreal_kept"] = unreal_kept
    # Phase 251: 선택 키 — 모두 걸려 실제 요리 목록의 후보로 대신 만든 실행에만 생긴다(수는
    # `menus`·`catalog.in_catalog` 에 있다)
    if _trace_int(state.get("catalog_fallback")):
        trace["fallback"]["catalog_fallback"] = True
        # Phase 252: 대신 만든 사유 코드(정해진 두 값만)
        reason = _trace_code(state.get("catalog_fallback_reason"), CATALOG_FALLBACK_REASONS)
        if reason:
            trace["fallback"]["catalog_fallback_reason"] = reason
        # Phase 267: 대신 만든(채운) 메뉴 수 — 모자란 자리만 채운 실행은 `menus` 와 다르다
        trace["fallback"]["catalog_fallback_menus"] = _trace_int(state.get("catalog_fallback"))
    # Phase 250: 실제 요리 목록 — 후보 수와, 돌려준 메뉴 가운데 목록의 요리·목록 밖 요리 수
    kept_menus = list(state.get("kept_menus") or [])
    in_catalog = sum(
        1
        for m in kept_menus
        if isinstance(getattr(m, "title", None), str)
        and dish_catalog.in_catalog_or_none(m.title) is not None
    )
    trace["catalog"] = {
        "candidates": len(state.get("dish_candidates") or []),
        "in_catalog": in_catalog,
        "off_catalog": len(kept_menus) - in_catalog,
    }
    # Phase 257: 선택 키 — 응답 형식에 `catalog_title` 칸을 넣은 실행에만 생긴다(수만 적는다)
    if state.get("catalog_choice"):
        trace["catalog"]["picked"] = _trace_int(state.get("catalog_picked"))
        trace["catalog"]["not_in_list"] = _trace_int(state.get("catalog_not_in_list"))
    # Phase 257: 선택 키 — 제공자가 그 형식을 거절해 고정 형식으로 다시 부른 실행에만 생긴다
    if state.get("catalog_schema_fallback"):
        trace["catalog"]["schema_fallback"] = True
    # Phase 268: 선택 키 — attach_links 가 링크가 필요한 메뉴를 본 실행에만 생긴다(수만 적는다)
    link_counts = state.get("link_counts")
    if isinstance(link_counts, Mapping):
        trace["links"] = {
            key: _trace_int(link_counts.get(key))
            for key in ("searched", "cached", "attached", "skipped_quota")
        }
    over = _trace_int(meta.get("over"))
    if over:
        trace["nodes_dropped"] = over
    route = state.get("route")
    if route:
        # reason(문장)은 응답 `route`에 이미 있으므로 넣지 않는다
        public: dict[str, Any] = {
            "tier": _trace_code(route.get("tier"), _TRACE_TIERS),
            "decided_by": _trace_code(route.get("decided_by"), DECISION_MODES),
        }
        escalated = _trace_code(route.get("escalated_from"), _TRACE_TIERS)
        if escalated:
            public["escalated_from"] = escalated
        limit = _trace_code(route.get("limit"), (LIMIT_DEADLINE_SHORT, LIMIT_QUOTA_SHORT))
        if limit:
            public["limit"] = limit
        trace["route"] = public
    return trace


def finish_trace(
    trace: Mapping[str, Any],
    *,
    llm_calls: int,
    searches: int,
    recipe_cache_hit: bool,
    search_skipped: bool,
) -> dict[str, Any]:
    """Phase 241: 그래프 밖(실행 맥락)에서만 아는 수치를 요약에 더한다 —
    research {recipe_cache_hit, searches}, llm_calls, fallback.search_skipped."""
    out = dict(trace)
    out["research"] = {
        "recipe_cache_hit": bool(recipe_cache_hit),
        "searches": _trace_int(searches),
    }
    out["llm_calls"] = _trace_int(llm_calls)
    out["fallback"] = {**(out.get("fallback") or {}), "search_skipped": bool(search_skipped)}
    return out


def trace_log_line(trace: Mapping[str, Any], request_id: str) -> str:
    """Phase 241: 실행 요약 한 줄(INFO 로그). 노드 이름·시간과 수치만 쓴다."""
    nodes = ",".join(f"{n['node']}:{n['ms']}" for n in trace.get("nodes") or [])
    route = trace.get("route") or {}
    return (
        f"menu_graph trace request_id={request_id} total_ms={trace.get('total_ms')} "
        f"nodes={nodes} generations={trace.get('generations')} "
        f"rejections={sum((trace.get('rejections') or {}).values())} "
        f"menus={trace.get('menus')} llm_calls={trace.get('llm_calls', 0)} "
        f"tier={route.get('tier') or '-'}"
    )


def _timed_node(
    name: str, fn: Callable[[MenuGraphState], dict[str, Any]], *, last: bool = False
) -> Callable[[MenuGraphState], dict[str, Any]]:
    """Phase 241: 노드 실행 시간을 `trace_meta`에 실행 순서대로 쌓고(재생성은 같은 이름이 다시
    쌓인다, 최대 `TRACE_MAX_NODES`), 마지막 노드에서 `trace`를 만든다. 요약을 만들다 실패해도
    실행은 그대로 끝낸다(요약만 뺀다)."""

    def run(state: MenuGraphState) -> dict[str, Any]:
        started = time.perf_counter()
        out = fn(state)
        try:
            meta = dict(state.get("trace_meta") or {})
            meta.setdefault("t0", started)
            nodes = list(meta.get("nodes") or [])
            entry = {"node": name, "ms": int((time.perf_counter() - started) * 1000)}
            if len(nodes) < TRACE_MAX_NODES:
                nodes.append(entry)
            else:
                meta["over"] = int(meta.get("over") or 0) + 1
            meta["nodes"] = nodes
            if name == NODE_VERIFY:
                raw = state.get("raw_output")
                lost = (len(raw.menus) if raw is not None else 0) - len(
                    out.get("candidates") or []
                )
                meta["verify_dropped"] = int(meta.get("verify_dropped") or 0) + max(0, lost)
            out = {**out, "trace_meta": meta}
            if last:
                out["trace"] = build_trace({**state, **out})
        except Exception as exc:  # noqa: BLE001 - 요약은 선택 사항
            logger.warning("menu_graph trace skipped (%s)", type(exc).__name__)
        return out

    return run


# ---------------------------------------------------------------------------
# Graph assembly
# ---------------------------------------------------------------------------


# Phase 256: `build_prompt(web_search, research=None, research_from_candidates=None)` —
# `research`(웹검색 참고 글)를 주면 프롬프트 안(재고 뒤·후보 앞)에 표시 줄로 감싸 넣는다.
# `research_from_candidates` 는 그 글의 검색 질의를 후보 요리 이름으로 만들었는지(머리말·규칙이
# 달라진다). `build_prompt.candidate_titles` 는 이 실행의 실제
# 요리 후보 이름(검색 질의를 후보 이름으로 만들 때 쓴다).
PromptBuilder = Callable[..., str]
TierGenerator = Callable[[str, PromptBuilder], MenuRecommendationAgentOutput]


def compile_menu_graph(
    *,
    generate_for_tier: TierGenerator,
    rules_text_for: Callable[..., str] | None = None,
    max_inventory_items: int,
    staples_text: str | None = None,
    can_regenerate: Callable[[], bool] | None = None,
    verify_youtube: Callable[[list[RecommendedMenu]], list[RecommendedMenu]] | None = None,
    decide: Callable[[MenuGraphState], dict[str, Any]] | None = None,
    can_escalate: Callable[[str], bool] | None = None,
    keep_on_regenerate_error: Callable[[BaseException], bool] | None = None,
    attach_links: Callable[
        [list[RecommendedMenu], bool], tuple[list[RecommendedMenu], dict[str, int], list[int]]
    ]
    | None = None,
) -> Any:
    """Compile the menu recommendation StateGraph (lazy langgraph import).

    START → prioritize_inventory → build_context → candidate_dishes → route_decision → generate
          → verify_and_match → policy_filter → (regenerate once, one tier higher) | rerank
          → explain → attach_links → END

    - `generate_for_tier(tier, build_prompt)` runs one SYNTHESIS at `lite` / `standard` and
      returns the parsed output. Phase 268: 유일한 생성 자리다 — DeepAgents 총괄 에이전트를 부르던
      `invoke_supervisor` 와 `deep` 등급은 지웠다. 경로가 없거나(결정 콜러블 없이 만든 그래프)
      모르는 등급이면 standard 로 부른다(`run_tier`).
    - Phase 193: `keep_on_regenerate_error(exc)` — when a regenerate pass fails and menus from
      an earlier pass were already kept, return those instead of failing the whole run (the
      caller says which errors still have to fail, e.g. an LLM auth error).
    - `rules_text_for(fridge_only, has_selected[, web_search])` returns the Phase 23 prompt rules.
      Phase 256: 주지 않으면(기본) 그래프 상태로 규칙을 만든다(`state_prompt_rules`: 후보·as_is·
      스타일·인분·피할 메뉴). `staples_text` 는 냉장고 재료 전용 규칙에 적는 기본 양념 이름.
    - `can_regenerate()` reports whether the deadline / LLM-call budget allows one more pass.
    - `verify_youtube(menus)` applies the YouTube check (the worker leaves it to Rust).
    - Phase 148: `decide(state)` returns the route dict (None → route stays as given);
      `can_escalate(next_tier)` reports whether the deadline allows a retry one tier higher.
    - Phase 263: 가격 정보를 없앴다 — `price_lookup` 콜러블과 그 노드가 없다(rerank → explain).
    - Phase 268: `attach_links(menus, allow_search)` → (메뉴, 수치, 유튜브 주소를 붙인 위치). 마지막
      노드 `attach_links` 가 부른다(없으면 그 노드는 아무것도 하지 않는다). `allow_search` 는
      standard 등급이고 이 실행이 고르기 전에 검색하지 않았을 때만 참이다.
    """
    from langgraph.graph import END, START, StateGraph

    def node_route(state: MenuGraphState) -> dict[str, Any]:
        if decide is None:
            return {"route": state.get("route")}
        return {"route": decide(state)}

    def escalation_target(state: MenuGraphState) -> str | None:
        return escalation_target_for(state.get("route"), can_escalate=can_escalate)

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
            "cook_dropped": 0,
            "same_dish_type": None,
            "unreal_held": [],
            "unreal_kept": 0,
            "catalog_fallback": 0,
            "catalog_fallback_reason": None,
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
            disliked_menus=list(state.get("disliked_menus") or []),
        )

    def node_candidates(state: MenuGraphState) -> dict[str, Any]:
        # Phase 250: 실제 요리 목록에서 후보를 고른다(LLM 호출 없음). 실패해도 추천은 그대로
        # 진행한다(후보 없이 = Phase 249 프롬프트).
        try:
            candidates = state_dish_candidates(state)
            # Phase 256: 후보의 주재료로 맞은 품목이 프롬프트 재고에서 잘렸으면 더 싣는다
            other = extend_prompt_inventory(
                list(state.get("other_inventory") or []),
                list(state.get("inventory") or []),
                list(state.get("selected_ids") or []),
                candidates,
                list(state.get("avoid") or []),
            )
            # Phase 267: 후보가 보이면 후보에 쓰이는 품목만 그대로 싣고 나머지는 이름만 적는다
            other, other_names = diet_prompt_inventory(
                other,
                list(state.get("inventory") or []),
                list(state.get("selected_ids") or []),
                candidates,
            )
            return {
                "dish_candidates": candidates,
                "other_inventory": other,
                "other_names": other_names,
            }
        except Exception as exc:  # noqa: BLE001 - 후보는 선택 사항
            logger.warning("candidate_dishes skipped (%s)", type(exc).__name__)
            return {"dish_candidates": []}

    def keep_earlier_menus(
        state: MenuGraphState, generations: int, exc: Exception
    ) -> dict[str, Any] | None:
        """Phase 193: 다시 만들기가 실패해도(시간 초과 등) 앞 차례에서 고른 메뉴가 있으면 그것으로
        끝낸다. 전체를 실패시키면 서버가 빠른 추천으로 한 번 더 호출해 사용량만 더 쓴다.
        올리려던 단계는 실행되지 않았으므로 경로 표시는 그대로 둔다. 해당하지 않으면 `None`."""
        keep = (
            generations > 0
            # Phase 249: 걸러 둔 메뉴(`unreal_held`)만 있어도 끝낼 수 있다 — rerank 가 되살린다
            and (bool(state.get("kept_menus")) or bool(state.get("unreal_held")))
            and keep_on_regenerate_error is not None
            and keep_on_regenerate_error(exc)
        )
        if not keep:
            return None
        logger.warning(
            "regenerate failed (%s); keeping %d menu(s) from the earlier pass (%d held)",
            type(exc).__name__,
            len(state.get("kept_menus") or []),
            len(state.get("unreal_held") or []),
        )
        return {
            "raw_output": MenuRecommendationAgentOutput(menus=[]),
            "generations": generations + 1,
            "regenerate_failed": True,  # Phase 241: 실행 요약의 fallback 표시
        }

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
                    list(state.get("disliked_menus") or []),
                )
            ]
            feedback = regenerate_feedback(
                list(state.get("rejections") or []),
                [m.title for m in kept],
                repeats,
                same_dish_type=state.get("same_dish_type"),
                # Phase 256: 지어낸 제목 대신 남은 후보를 알려 준다
                candidate_titles=state_remaining_candidate_titles(
                    state, [m.title for m in kept]
                ),
            )
        fridge_only = bool(ctx.get("fridge_only"))
        has_selected = bool(state.get("selected_inventory"))

        def rules_for(web_search: bool) -> str | None:
            # Phase 256: 기본은 상태로 만든 규칙(None → `build_generate_prompt` 가 만든다)
            if rules_text_for is None:
                return None
            return rules_text_for(fridge_only, has_selected, web_search)

        # Phase 257: 이번 생성 호출이 `catalog_title` 칸을 요구했는지(`build_prompt` 가 적는다)
        used_choice = [False]
        route = dict(state.get("route") or {})
        if generations > 0:
            target = escalation_target(state)
            if target is not None:
                logger.info("route: regenerate escalates %s -> %s", route.get("tier"), target)
                route = {**route, "tier": target, "escalated_from": route.get("tier")}
        # Phase 268: 경로가 없거나 모르는 등급(지운 `deep` 등)이면 standard 로 생성한다
        tier = run_tier(route)

        def build_prompt(
            web_search: bool,
            research: str | None = None,
            research_from_candidates: bool | None = None,
            catalog_choice: bool = False,
        ) -> str:
            # Phase 256: `research_from_candidates` — 검색 질의를 후보 이름으로 만들었는지
            # (질의를 만든 쪽이 알려 준다. None 이면 같은 후보 이름으로 같은 판단을 한다)
            # Phase 257: `catalog_choice` — 응답 형식에 `catalog_title` 칸을 넣는 호출인지
            if catalog_choice:
                used_choice[0] = True
            return build_generate_prompt(
                state,
                rules_text=rules_for(web_search),
                feedback=feedback,
                web_search=web_search,
                research=research,
                staples_text=staples_text,
                research_from_candidates=research_from_candidates,
                catalog_choice=catalog_choice,
            )

        # Phase 256: 검색 질의를 후보 요리 이름으로 만들 수 있게 후보 이름을 함께 넘긴다
        build_prompt.candidate_titles = [  # type: ignore[attr-defined]
            str(c["title"]) for c in state.get("dish_candidates") or []
        ]
        # Phase 257: 응답 형식의 `catalog_title` 에 넣을 후보(프롬프트에 보인 후보가 3개 이상일
        # 때만, 아니면 빈 목록). lite·standard 등급의 `generate_for_tier` 가 이 목록으로 요청마다
        # 응답 형식을 만들고 `build_prompt(..., catalog_choice=True)` 로 규칙 한 줄을 넣는다.
        build_prompt.catalog_titles = state_catalog_choice_titles(state)  # type: ignore[attr-defined]
        # Phase 267: 후보가 보이는지(시스템 프롬프트의 첫 지시가 달라진다)
        from app.services import menu_agent as _menu_agent

        build_prompt.candidates_shown = _menu_agent.candidates_shown(  # type: ignore[attr-defined]
            list(state.get("dish_candidates") or [])
        )
        # Phase 267 보완: 후보만 고르게 하는 요청인지 — 그때만 시스템 프롬프트가 "후보에 적힌
        # 이름만"이라고 하고, 아니면(조건이 있거나 후보가 적으면) 사용자 글의 규칙대로 보충을
        # 허용한다
        build_prompt.candidates_only = state_candidates_only(state)  # type: ignore[attr-defined]

        try:
            raw = generate_for_tier(tier, build_prompt)
        except Exception as exc:
            kept_instead = keep_earlier_menus(state, generations, exc)
            if kept_instead is None:
                raise
            if getattr(build_prompt, "catalog_schema_fallback", False):  # Phase 257
                kept_instead["catalog_schema_fallback"] = True
            return kept_instead
        # Phase 257: 결과를 만든 호출이 고정 형식이었으면(제공자가 그 형식을 거절해 다시 불렀거나,
        # 거절을 기억하는 동안) 이번 차례는 그 칸을 요구하지 않은 것으로 본다
        if getattr(build_prompt, "catalog_choice_used", None) is False:
            used_choice[0] = False
        update: dict[str, Any] = {
            "raw_output": raw,
            "generations": generations + 1,
            "catalog_choice": bool(state.get("catalog_choice")) or used_choice[0],
            # Phase 257: 이번 차례의 결과(`raw_output`)를 만든 호출이 그 칸이 있는 형식이었는지
            "catalog_choice_now": used_choice[0],
        }
        if getattr(build_prompt, "catalog_schema_fallback", False):
            update["catalog_schema_fallback"] = True
        if state.get("route"):
            # 경로 없이 만든 그래프는 경로 없는 채로 둔다
            update["route"] = route
        # Phase 268: 이 차례가 고르기 전에 검색했으면 attach_links 는 또 검색하지 않는다
        if getattr(build_prompt, "research_before_pick", False):
            update["research_before_pick"] = True
        return update

    def node_verify(state: MenuGraphState) -> dict[str, Any]:
        raw = state.get("raw_output")
        if raw is None:
            from app.core.errors import AppError

            raise AppError("AI_EMPTY_RESULT", "메뉴 추천 결과를 생성하지 못했습니다.", 502)
        ctx = state["request_context"]
        # Phase 257: 모델이 고른 `catalog_title` 을 제목에 반영한다(제목 표기 맞춤·실제로 없는 요리
        # 이름 검사보다 먼저). 그 칸을 요구하지 않은 실행(후보 3개 미만·deep 등급)에서는 값을 보지
        # 않고 비우기만 한다. 실패해도 추천은 그대로 진행한다(모델의 제목으로).
        choice_update: dict[str, Any] = {}
        try:
            # 이번 차례의 호출이 그 칸이 있는 형식이었을 때만 본다(`catalog_choice_now` — 다시
            # 생성한 차례가 고정 형식이었으면 그 결과의 메뉴를 후보 밖으로 세지 않는다)
            titles = (
                state_catalog_choice_titles(state) if state.get("catalog_choice_now") else []
            )
            raw, picked, not_in_list = dish_catalog.apply_catalog_choice(
                raw, titles, list(state.get("dish_candidates") or [])
            )
            choice_update = {
                "raw_output": raw,
                "catalog_picked": int(state.get("catalog_picked") or 0) + picked,
                "catalog_not_in_list": int(state.get("catalog_not_in_list") or 0) + not_in_list,
            }
        except Exception as exc:  # noqa: BLE001 - 고르는 칸은 선택 사항
            logger.warning("catalog choice skipped (%s)", type(exc).__name__)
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
            **choice_update,
        }

    def node_policy(state: MenuGraphState) -> dict[str, Any]:
        out = policy_filter(
            state.get("candidates") or [],
            state["inventory"],
            avoid=list(state.get("avoid") or []),
            fridge_only=bool(state["request_context"].get("fridge_only")),
            previous_kept=list(state.get("kept_menus") or []),
            max_cook_minutes=_request_max_cook(state["request_context"]),
            selected_ids=list(state.get("selected_ids") or []),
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
            "cook_dropped": int(state.get("cook_dropped") or 0) + out["cook_dropped"],
            "same_dish_type": out["same_dish_type"],
            # Phase 249: 걸린 차례(`round`)를 적어 둔다 — 되살릴 때 마지막 차례 것부터 쓴다
            "unreal_held": [
                *(state.get("unreal_held") or []),
                *({**h, "round": int(state.get("generations") or 0)} for h in out["unreal_held"]),
            ],
        }

    def route_after_policy(state: MenuGraphState) -> str:
        raw = state.get("raw_output")
        kept = list(state.get("kept_menus") or [])
        regenerate = should_regenerate(
            kept_count=len(kept),
            generations=int(state.get("generations") or 0),
            round_rejections=list(state.get("round_rejections") or []),
            raw_menu_count=len(raw.menus) if raw is not None else 0,
            budget_ok=can_regenerate() if can_regenerate is not None else True,
            escalatable=escalation_target(state) is not None,
            # Phase 267: 쓸 메뉴가 있을 때는 목록의 후보로 채울 수 있으면 다시 만들지 않는다
            fill_count=len(state_fill_menus(state, kept)) if kept else 0,
        )
        return NODE_GENERATE if regenerate else NODE_RERANK

    def node_rerank(state: MenuGraphState) -> dict[str, Any]:
        ctx = state["request_context"]
        kept = list(state.get("kept_menus") or [])
        # Phase 249: 걸리지 않은 메뉴가 2개보다 적으면 재료 나열 제목을 2개까지, 하나도 없으면
        # 3개까지(없으면 첫 메뉴 하나) 되살린다(0개로 끝내지 않는다)
        held = list(state.get("unreal_held") or [])
        fallback_notice = state.get("fallback_notice")
        update: dict[str, Any] = {}
        # Phase 251: 걸리지 않은 메뉴가 하나도 없으면(모두 실제로 없는 요리 이름), 지어낸 메뉴를
        # 되살리는 대신 실제 요리 목록의 후보(주재료가 모두 있는 것)로 메뉴를 만든다. LLM 호출 없음.
        # 만들 수 있는 후보가 없을 때만 예전처럼 되살린다. 실패해도 추천은 그대로 진행한다.
        # Phase 252: 걸린 메뉴가 없어도 쓸 메뉴가 하나도 없으면(못 먹는 재료·조리 시간·냉장고 재료
        # 전용 검증으로 모두 빠졌거나 모델이 메뉴를 내지 않음) 같은 방법으로 만든다. 후보가 없으면
        # 예전처럼 메뉴 0개로 끝난다.
        # Phase 267: 쓸 메뉴가 2개보다 적으면(하나만 남았을 때도) 먼저 목록의 후보로 모자란 자리를
        # 채운다. 지어낸 제목은 그렇게 채울 후보가 하나도 없을 때만 되살린다.
        kept_before = len(kept)
        catalog_menus = state_fill_menus(state, kept)
        if catalog_menus:
            # 메뉴 이름(가구 재고 기반)은 로그에 남기지 않는다
            reason = catalog_fallback_reason(len(held), len(catalog_menus), kept_before)
            logger.info(
                "catalog fallback (%s): %d menu(s) flagged, %d kept; %d catalog menu(s) added",
                reason,
                len(held),
                kept_before,
                len(catalog_menus),
            )
            unreal_kept = 0
            if kept_before:
                # 모자란 자리만 채웠다 — 남은 메뉴와 모델의 안내 문구는 그대로 둔다
                kept = [*kept, *catalog_menus]
                notice_text = dish_catalog.CATALOG_PARTIAL_FILL_NOTICE
            else:
                kept = catalog_menus
                # 모델이 쓴 안내 문구는 빠진 메뉴에 대한 글이다
                fallback_notice = None
                notice_text = CATALOG_FALLBACK_NOTICE
            # 안내 문구는 맨 앞에 둔다 — 합친 글이 300자에서 잘려도 남는다. 같은 안내가 이미 있으면
            # (앞선 안내나 모델의 안내 문구 안) 한 번만 싣는다.
            notices = [
                *([] if fallback_notice and notice_text in fallback_notice else [notice_text]),
                *(n for n in state.get("notices") or [] if n != notice_text),
            ]
            update = {
                "catalog_fallback": len(catalog_menus),
                "catalog_fallback_reason": reason,
                "notices": notices,
            }
        else:
            restored = restore_unreal_held(held, kept)
            unreal_kept = len(restored)
            kept = [*kept, *restored]
        menus, notice = rerank(
            kept,
            state["inventory"],
            selected_ids=list(state.get("selected_ids") or []),
            prioritize_expiring=bool(ctx.get("prioritize_expiring", True)),
            recent=list(state.get("recent_menus") or []),
            cooked=list(state.get("recently_cooked") or []),
            fallback_notice=fallback_notice,
            cooked_dish_types=dict(state.get("cooked_dish_types") or {}),
            disliked=list(state.get("disliked_menus") or []),
            liked_dish_types=dict(state.get("liked_dish_types") or {}),
        )
        return {
            "kept_menus": menus,
            "fallback_notice": notice,
            "unreal_kept": unreal_kept,
            **update,
        }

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
        cook_notice = long_cook_notice(int(state.get("cook_dropped") or 0))
        if cook_notice and cook_notice not in notices:
            notices.append(cook_notice)
        output = MenuRecommendationAgentOutput(
            # Phase 261: 동네 기능을 없앴다 — 지역 칸은 언제나 같은 값(모델·요청 값을 쓰지 않는다)
            resolved_region=NEUTRAL_REGION,
            fridge_only=bool(ctx.get("fridge_only")),
            selected_item_ids=selected,
            selected_item_names=[by_id[i]["name"] for i in selected],
            fallback_notice=state.get("fallback_notice"),
            menus=menus,
        )
        return {"agent_output": output, "notices": notices}

    def node_attach_links(state: MenuGraphState) -> dict[str, Any]:
        """Phase 268: 마지막 메뉴의 레시피 링크를 찾아 붙인다. 이 노드는 실패하지 않는다 — 검색·
        한도 조회가 실패해도 메뉴는 그대로 돌려준다(빈 링크는 호출한 쪽이 검색 페이지로 채운다)."""
        from app.services import menu_links

        output = state.get("agent_output")
        if attach_links is None or output is None:
            return {}
        if not any(menu_links.needs_link(m) for m in output.menus):
            return {}
        route = state.get("route") or {}
        # 고르기 전에 이미 검색한 실행은 또 하지 않는다(기억만 쓴다). lite 등급도 고른 뒤 검색은
        # 한다 — 등급은 고르기 **전** 검색을 하느냐의 차이다(남은 검색이 예비분 이하면 어느 등급도
        # 건너뛴다). 마감이 가까워 lite 로 간 실행만 하지 않는다(시간이 없어 고른 등급이다).
        allow_search = not state.get("research_before_pick") and (
            route.get("limit") != LIMIT_DEADLINE_SHORT
        )
        try:
            menus, counts, touched = attach_links(list(output.menus), allow_search)
            if touched and verify_youtube is not None:
                # 붙인 유튜브 주소는 기존 확인 단계를 거친다(워커는 Rust 가 확인한다)
                checked = verify_youtube([menus[i] for i in touched])
                for index, menu in zip(touched, checked, strict=True):
                    menus[index] = menu
        except Exception as exc:  # noqa: BLE001 - 링크는 선택 사항
            logger.warning("attach_links skipped (%s)", type(exc).__name__)
            return {}
        return {
            "agent_output": output.model_copy(update={"menus": menus}),
            "link_counts": {
                key: _trace_int(counts.get(key)) for key in menu_links.LINK_COUNT_KEYS
            },
        }

    builder = StateGraph(MenuGraphState)
    # Phase 241: 노드마다 실행 시간을 재고, 마지막 노드에서 실행 요약을 만든다
    builder.add_node(NODE_PRIORITIZE, _timed_node(NODE_PRIORITIZE, node_prioritize))
    builder.add_node(NODE_BUILD_CONTEXT, _timed_node(NODE_BUILD_CONTEXT, node_build_context))
    builder.add_node(NODE_CANDIDATES, _timed_node(NODE_CANDIDATES, node_candidates))
    builder.add_node(NODE_ROUTE, _timed_node(NODE_ROUTE, node_route))
    builder.add_node(NODE_GENERATE, _timed_node(NODE_GENERATE, node_generate))
    builder.add_node(NODE_VERIFY, _timed_node(NODE_VERIFY, node_verify))
    builder.add_node(NODE_POLICY, _timed_node(NODE_POLICY, node_policy))
    builder.add_node(NODE_RERANK, _timed_node(NODE_RERANK, node_rerank))
    builder.add_node(NODE_EXPLAIN, _timed_node(NODE_EXPLAIN, node_explain))
    # Phase 268: 마지막 노드 — 고른 뒤 링크 찾기(실행 요약도 여기서 만든다)
    builder.add_node(
        NODE_ATTACH_LINKS, _timed_node(NODE_ATTACH_LINKS, node_attach_links, last=True)
    )
    builder.add_edge(START, NODE_PRIORITIZE)
    builder.add_edge(NODE_PRIORITIZE, NODE_BUILD_CONTEXT)
    builder.add_edge(NODE_BUILD_CONTEXT, NODE_CANDIDATES)
    builder.add_edge(NODE_CANDIDATES, NODE_ROUTE)
    builder.add_edge(NODE_ROUTE, NODE_GENERATE)
    builder.add_edge(NODE_GENERATE, NODE_VERIFY)
    builder.add_edge(NODE_VERIFY, NODE_POLICY)
    builder.add_conditional_edges(
        NODE_POLICY, route_after_policy, {NODE_GENERATE: NODE_GENERATE, NODE_RERANK: NODE_RERANK}
    )
    # Phase 263: 가격 정보를 없앴다 — rerank 뒤에는 바로 explain
    builder.add_edge(NODE_RERANK, NODE_EXPLAIN)
    builder.add_edge(NODE_EXPLAIN, NODE_ATTACH_LINKS)
    builder.add_edge(NODE_ATTACH_LINKS, END)
    return builder.compile()
