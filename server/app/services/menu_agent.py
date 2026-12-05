"""AI Today's Menu Recommendation Pipeline (LangGraph + DeepAgents Hybrid).

Architecture (Option A - 1GB RAM optimized):
- Outer LangGraph StateGraph handles deterministic steps:
  1. load_inventory -> sort ACTIVE fridge items by expiry D-Day
  2. deep_research  -> DeepAgents Supervisor + recipe_researcher + price_researcher
                       (gpt-6-luna via OpenAI Responses API + web_search + daiso-mcp helper)
  3. verify_and_match -> re-verify matched_item_id against real DB items,
                         sanitize all URLs (http/https only), compute missing cost totals
- Heavy AI libraries (langgraph, deepagents, langchain_openai) are LAZILY imported
  only when live execution is requested, keeping idle RAM low on OCI E2.1.Micro.
"""

from __future__ import annotations

import json
import logging
import re
import time
from collections.abc import Callable
from datetime import datetime
from typing import Any, TypedDict
from urllib.parse import urlparse

from app.core.config import settings
from app.core.errors import AppError
from app.db.models import Household, Item
from app.schemas.item import KST, ItemCategory
from app.schemas.menu_recommendation import (
    AvailableIngredient,
    MenuRecommendationAgentOutput,
    MenuRecommendationRequest,
    MissingIngredient,
    PriceOption,
    RecommendedMenu,
)
from app.services.daiso_mcp_client import DaisoMcpClient

logger = logging.getLogger(__name__)


def sanitize_url(url: str | None) -> str | None:
    """Allow only http:// and https:// URLs; strip unsafe schemes (e.g. javascript:)."""
    if not url:
        return None
    cleaned = url.strip()
    if not cleaned:
        return None
    try:
        parsed = urlparse(cleaned)
    except ValueError:
        return None
    if parsed.scheme.lower() not in {"http", "https"} or not parsed.netloc:
        return None
    return cleaned


def _days_until_expiry(item: Item) -> int | None:
    if item.expiry_date is None:
        return None
    today_kst = datetime.now(KST).date()
    return (item.expiry_date - today_kst).days


def build_inventory_snapshot(items: list[Item]) -> list[dict[str, Any]]:
    """Serialize ACTIVE fridge items sorted by expiry urgency (soonest first)."""
    snapshot: list[dict[str, Any]] = []
    for item in items:
        d_day = _days_until_expiry(item)
        snapshot.append(
            {
                "id": item.id,
                "name": item.name,
                "category": item.category,
                "quantity": float(item.quantity),
                "unit": item.unit,
                "days_until_expiry": d_day,
                "memo": item.memo,
            }
        )
    snapshot.sort(
        key=lambda row: (
            row["days_until_expiry"] is None,
            row["days_until_expiry"] if row["days_until_expiry"] is not None else 9999,
            row["id"],
        )
    )
    return snapshot


def compact_inventory_for_prompt(
    inventory: list[dict[str, Any]],
    max_items: int | None = None,
) -> list[dict[str, Any]]:
    """Trim inventory sent to LLM prompts to save input tokens (soonest expiry first)."""
    limit = max_items if max_items is not None else settings.ai_menu_max_inventory_items
    sliced = inventory[:limit] if limit > 0 else inventory
    compacted: list[dict[str, Any]] = []
    for row in sliced:
        entry: dict[str, Any] = {
            "id": row["id"],
            "name": row["name"],
            "category": row["category"],
            "quantity": row["quantity"],
            "unit": row["unit"],
            "days_until_expiry": row["days_until_expiry"],
        }
        memo = row.get("memo")
        if isinstance(memo, str) and memo.strip():
            entry["memo"] = memo.strip()[:80]
        compacted.append(entry)
    return compacted


def resolve_region_label(
    household: Household,
    request: MenuRecommendationRequest,
) -> str:
    if request.region_override:
        return request.region_override
    if request.latitude is not None and request.longitude is not None:
        if household.region_name:
            return (
                f"{household.region_name} "
                f"(GPS {request.latitude:.4f}, {request.longitude:.4f})"
            )
        return f"GPS ({request.latitude:.4f}, {request.longitude:.4f})"
    if household.region_name:
        return household.region_name
    return "대한민국"


def _normalize_name(text: str) -> str:
    return "".join(text.lower().split())


def verify_and_match_output(
    output: MenuRecommendationAgentOutput,
    inventory: list[dict[str, Any]],
    resolved_region: str,
) -> MenuRecommendationAgentOutput:
    """Deterministically re-match fridge items, sanitize URLs, and compute totals."""
    by_id = {row["id"]: row for row in inventory}
    by_norm_name = {_normalize_name(row["name"]): row for row in inventory}

    def find_match(ing: AvailableIngredient) -> dict[str, Any] | None:
        if ing.matched_item_id is not None and ing.matched_item_id in by_id:
            return by_id[ing.matched_item_id]
        norm = _normalize_name(ing.name)
        if norm in by_norm_name:
            return by_norm_name[norm]
        for inv_norm, row in by_norm_name.items():
            if norm and (norm in inv_norm or inv_norm in norm):
                return row
        return None

    verified_menus: list[RecommendedMenu] = []
    for menu in output.menus:
        verified_avail: list[AvailableIngredient] = []
        for ing in menu.available_ingredients:
            matched = find_match(ing)
            if matched is not None:
                verified_avail.append(
                    AvailableIngredient(
                        name=ing.name,
                        required_amount=ing.required_amount,
                        matched_item_id=matched["id"],
                        fridge_quantity=matched["quantity"],
                        fridge_unit=matched["unit"],
                        days_until_expiry=matched["days_until_expiry"],
                    )
                )
            else:
                verified_avail.append(
                    AvailableIngredient(
                        name=ing.name,
                        required_amount=ing.required_amount,
                        matched_item_id=None,
                        fridge_quantity=None,
                        fridge_unit=None,
                        days_until_expiry=None,
                    )
                )

        verified_missing: list[MissingIngredient] = []
        computed_nearby = 0
        has_nearby_price = False
        computed_online = 0
        has_online_price = False

        for miss in menu.missing_ingredients:
            clean_nearby = [
                opt.model_copy(update={"url": sanitize_url(opt.url)})
                for opt in miss.nearby_mart_options
            ]
            clean_online = [
                opt.model_copy(update={"url": sanitize_url(opt.url)})
                for opt in miss.online_shopping_options
            ]
            nearby_prices = [o.price_krw for o in clean_nearby if o.price_krw is not None]
            if nearby_prices:
                computed_nearby += min(nearby_prices)
                has_nearby_price = True
            online_prices = [o.price_krw for o in clean_online if o.price_krw is not None]
            if online_prices:
                computed_online += min(online_prices)
                has_online_price = True

            verified_missing.append(
                miss.model_copy(
                    update={
                        "nearby_mart_options": clean_nearby,
                        "online_shopping_options": clean_online,
                    }
                )
            )

        verified_menus.append(
            menu.model_copy(
                update={
                    "recipe_url": sanitize_url(menu.recipe_url),
                    "available_ingredients": verified_avail,
                    "missing_ingredients": verified_missing,
                    "estimated_missing_cost_nearby_krw": (
                        menu.estimated_missing_cost_nearby_krw
                        if menu.estimated_missing_cost_nearby_krw is not None
                        else (computed_nearby if has_nearby_price else None)
                    ),
                    "estimated_missing_cost_online_krw": (
                        menu.estimated_missing_cost_online_krw
                        if menu.estimated_missing_cost_online_krw is not None
                        else (computed_online if has_online_price else None)
                    ),
                }
            )
        )

    return MenuRecommendationAgentOutput(
        resolved_region=output.resolved_region or resolved_region,
        menus=verified_menus,
    )


def _generate_stub_output(
    inventory: list[dict[str, Any]],
    request: MenuRecommendationRequest,
    resolved_region: str,
    preferred_marts: str | None,
) -> MenuRecommendationAgentOutput:
    """Deterministic stub output for tests and local development without OPENAI_API_KEY."""
    primary_mart = (
        preferred_marts.split(",")[0].strip()
        if preferred_marts and preferred_marts.strip()
        else "이마트"
    )
    used_items = inventory[:3]
    avail_list = [
        AvailableIngredient(
            name=item["name"],
            required_amount=f"1{item['unit']}",
            matched_item_id=item["id"],
            fridge_quantity=item["quantity"],
            fridge_unit=item["unit"],
            days_until_expiry=item["days_until_expiry"],
        )
        for item in used_items
    ]
    expiring_names = [
        item["name"]
        for item in used_items
        if item["days_until_expiry"] is not None and item["days_until_expiry"] <= 5
    ]

    style_suffix = f" ({request.style_preference})" if request.style_preference else ""
    menu1 = RecommendedMenu(
        title=f"냉장고 털이 돼지고기 김치찌개{style_suffix}",
        summary=(
            f"보유 중인 재료를 우선 활용해 {request.servings}인분 기준으로 "
            "빠르게 끓일 수 있는 든든한 집밥 메뉴입니다."
        ),
        cook_minutes=min(request.max_cook_minutes or 25, 25),
        difficulty="쉬움",
        recipe_url="https://www.10000recipe.com/recipe/6873683",
        recipe_source="만개의레시피",
        used_expiring_items=expiring_names,
        available_ingredients=avail_list,
        missing_ingredients=[
            MissingIngredient(
                name="두부 1모",
                required_amount="1모 (300g)",
                category=ItemCategory.FRESH,
                nearby_mart_options=[
                    PriceOption(
                        channel="NEARBY_MART",
                        store_name=f"{primary_mart} ({resolved_region})",
                        product_name="풀무원 국산콩 찌개두부 300g",
                        price_krw=3480,
                        price_display="약 3,480원",
                        distance_or_delivery="주변 마트 기준",
                        url="https://emart.ssg.com/search.ssg?query=%EB%91%90%EB%B6%80",
                        note="주변 마트 행사 시 2,980원대",
                    ),
                    PriceOption(
                        channel="CONVENIENCE_STORE",
                        store_name="GS25 (주변 편의점)",
                        product_name="찌개용 두부 290g",
                        price_krw=2200,
                        price_display="2,200원",
                        distance_or_delivery="도보권 편의점 즉시 구매",
                        url=None,
                        note="daiso-mcp 편의점 실시간 조회 기준",
                    ),
                ],
                online_shopping_options=[
                    PriceOption(
                        channel="ONLINE_SHOPPING",
                        store_name="쿠팡",
                        product_name="곰곰 국산콩 찌개두부 300g",
                        price_krw=1980,
                        price_display="1,980원 (로켓프레시)",
                        distance_or_delivery="새벽배송",
                        url="https://www.coupang.com/np/search?q=%EB%91%90%EB%B6%80",
                        note="15,000원 이상 무료배송",
                    ),
                ],
            ),
            MissingIngredient(
                name="대파",
                required_amount="1대",
                category=ItemCategory.FRESH,
                nearby_mart_options=[
                    PriceOption(
                        channel="NEARBY_MART",
                        store_name=f"{primary_mart} ({resolved_region})",
                        product_name="국산 흙대파 1단",
                        price_krw=2980,
                        price_display="약 2,980원",
                        distance_or_delivery="주변 마트 기준",
                        url="https://emart.ssg.com/search.ssg?query=%EB%8C%80%ED%8C%8C",
                        note=None,
                    ),
                ],
                online_shopping_options=[
                    PriceOption(
                        channel="ONLINE_SHOPPING",
                        store_name="네이버쇼핑",
                        product_name="국내산 손질 대파 500g",
                        price_krw=2690,
                        price_display="2,690원",
                        distance_or_delivery="택배 1~2일",
                        url="https://search.shopping.naver.com/search/all?query=%EB%8C%80%ED%8C%8C",
                        note="배송비 별도 3,000원",
                    ),
                ],
            ),
        ],
    )

    return MenuRecommendationAgentOutput(
        resolved_region=resolved_region,
        menus=[menu1],
    )


class _MenuGraphState(TypedDict):
    inventory: list[dict[str, Any]]
    request_context: dict[str, Any]
    resolved_region: str
    preferred_marts: str
    agent_output: MenuRecommendationAgentOutput | None


def build_daiso_tools(daiso_client: DaisoMcpClient) -> list[Any]:
    """Create LangChain tools backed by DaisoMcpClient (lazily imports langchain_core)."""
    from langchain_core.tools import tool

    @tool
    def lookup_nearby_marts(region: str) -> str:
        """주변 오프라인 마트(이마트·홈플러스·하나로마트·동네 마트 등) 위치를 조회합니다."""
        result = daiso_client.search_nearby_marts(region)
        return json.dumps(result, ensure_ascii=False)[:2500]

    @tool
    def lookup_convenience_store_prices(ingredient: str, store_brand: str = "gs25") -> str:
        """주변 편의점(gs25, cu, seveneleven, emart24)의 소량 식재료 가격/상품 정보를 조회합니다."""
        brand = store_brand.lower().strip()
        if brand not in {"gs25", "cu", "seveneleven", "emart24"}:
            brand = "gs25"
        result = daiso_client.search_convenience_store_products(ingredient, service=brand)
        return json.dumps(result, ensure_ascii=False)[:2500]

    return [lookup_nearby_marts, lookup_convenience_store_prices]


def build_menu_supervisor(
    *,
    llm: Any,
    daiso_client: DaisoMcpClient | None = None,
    include_web_search: bool = True,
) -> Any:
    """Assemble the DeepAgents Supervisor + subagents graph with StateBackend isolation."""
    from deepagents import create_deep_agent
    from deepagents.backends import StateBackend

    client = daiso_client or DaisoMcpClient()
    daiso_tools = build_daiso_tools(client)
    web_search_tools: list[Any] = [{"type": "web_search"}] if include_web_search else []

    recipe_subagent: dict[str, Any] = {
        "name": "recipe_researcher",
        "description": (
            "냉장고 보유 식재료(유통기한 임박 우선)와 사용자 조건에 맞는 한국어 오늘의 메뉴 "
            "2~3개를 선정하고, OpenAI web_search로 실제 접속 가능한 레시피 참고 링크와 "
            "필요 재료 목록을 조사합니다."
        ),
        "system_prompt": (
            "당신은 한국 가정식 레시피 리서처입니다. "
            "반드시 web_search를 사용해 실제 존재하는 만개의레시피, 유튜브, 블로그 등의 "
            "한국어 레시피 URL을 찾아 포함하세요. 추측성 URL을 만들지 마세요."
        ),
        "tools": list(web_search_tools),
    }

    price_subagent: dict[str, Any] = {
        "name": "price_researcher",
        "description": (
            "냉장고에 없는 부족한 식재료에 대해 (1) 주변 오프라인 마트 및 편의점 가격, "
            "(2) 인터넷 쇼핑(쿠팡·네이버쇼핑·컬리·이마트몰 등) 가격과 링크를 모두 조사합니다."
        ),
        "system_prompt": (
            "당신은 한국 장보기 가격 비교 전문가입니다. "
            "부족한 각 식재료에 대해 다음 두 채널을 모두 조사하세요:\n"
            "1) 주변 마트/편의점: 먼저 lookup_nearby_marts로 주변 실제 마트명을 확인하고, "
            "소량 식재료는 lookup_convenience_store_prices로 편의점 가격을 확인하세요. "
            "보조 툴이 실패(fallback=true)하거나 대형마트 신선식품 시세가 필요하면 "
            "web_search로 주변 마트(이마트/홈플러스/하나로마트 등) 가격을 검색하세요.\n"
            "2) 인터넷 쇼핑: web_search로 쿠팡, 네이버쇼핑, 컬리, 이마트몰 등의 "
            "현재 가격, 배송 정보, 실제 상품/검색 링크를 찾으세요."
        ),
        "tools": [*daiso_tools, *web_search_tools],
    }

    return create_deep_agent(
        model=llm,
        backend=StateBackend(),
        tools=[*daiso_tools, *web_search_tools],
        subagents=[recipe_subagent, price_subagent],
        response_format=MenuRecommendationAgentOutput,
        system_prompt=(
            "당신은 우리집 냉장고 식재료 기반 '오늘의 메뉴' 추천 총괄 에이전트입니다.\n"
            "반드시 아래 절차를 따르세요:\n"
            "1. 제공된 냉장고 재고(특히 days_until_expiry가 작거나 임박한 재료)를 최대한 활용하는 "
            "메뉴 2~3개를 recipe_researcher 서브에이전트로 조사해 "
            "실제 참고 레시피 링크를 확보하세요.\n"
            "2. 각 메뉴의 재료를 '냉장고 보유 재료(available_ingredients, matched_item_id 포함)'와 "
            "'부족한 재료(missing_ingredients)'로 정확히 분류하세요.\n"
            "3. 부족한 재료는 price_researcher 서브에이전트로 "
            "'주변 마트/편의점 가격(nearby_mart_options)'과 "
            "'인터넷 쇼핑 가격(online_shopping_options)'을 둘 다 채우세요.\n"
            "4. 모든 응답은 한국어로 작성하고 지정된 구조화 스키마"
            "(MenuRecommendationAgentOutput)로 반환하세요."
        ),
    )


def parse_supervisor_result(result: dict[str, Any]) -> MenuRecommendationAgentOutput:
    """Parse structured_response or fallback JSON from final supervisor message."""
    structured = result.get("structured_response")
    if isinstance(structured, MenuRecommendationAgentOutput):
        return structured
    if isinstance(structured, dict):
        return MenuRecommendationAgentOutput.model_validate(structured)

    messages = result.get("messages") or []
    if not messages:
        raise ValueError("Supervisor returned neither structured_response nor messages.")
    last_msg = messages[-1]
    last_content = (
        last_msg.get("content") if isinstance(last_msg, dict) else getattr(last_msg, "content", "")
    )
    if isinstance(last_content, list):
        text_parts = [
            part.get("text", "") for part in last_content if isinstance(part, dict)
        ]
        raw_text = "\n".join(text_parts)
    else:
        raw_text = str(last_content)
    return MenuRecommendationAgentOutput.model_validate_json(raw_text)


def build_menu_graph(
    supervisor: Any,
    *,
    recursion_limit: int | None = None,
) -> Any:
    """Compile the outer deterministic LangGraph StateGraph around a supervisor runnable."""
    from langgraph.graph import END, START, StateGraph

    effective_recursion_limit = (
        recursion_limit if recursion_limit is not None else settings.ai_menu_recursion_limit
    )

    def node_load_inventory(state: _MenuGraphState) -> dict[str, Any]:
        return {"inventory": state["inventory"]}

    def node_deep_research(state: _MenuGraphState) -> dict[str, Any]:
        prompt_inventory = compact_inventory_for_prompt(state["inventory"])
        user_prompt = (
            f"기준 지역: {state['resolved_region']}\n"
            f"선호 마트/쇼핑몰: {state['preferred_marts'] or '지정 없음'}\n"
            f"요청 조건: {json.dumps(state['request_context'], ensure_ascii=False)}\n"
            f"현재 냉장고 보유 식재료(유통기한 임박순): "
            f"{json.dumps(prompt_inventory, ensure_ascii=False)}\n\n"
            "위 냉장고 재료를 활용해 오늘의 메뉴 2~3개를 추천하고, "
            "각 메뉴의 참고 레시피 링크, 냉장고 보유 재료 매칭, "
            "부족한 재료의 주변 마트·편의점 가격과 인터넷 쇼핑 가격을 모두 조사해 주세요."
        )
        result = supervisor.invoke(
            {"messages": [{"role": "user", "content": user_prompt}]},
            config={"recursion_limit": effective_recursion_limit},
        )
        parsed = parse_supervisor_result(result)
        return {"agent_output": parsed}

    def node_verify_and_match(state: _MenuGraphState) -> dict[str, Any]:
        raw_output = state["agent_output"]
        if raw_output is None:
            raise AppError("AI_EMPTY_RESULT", "메뉴 추천 결과를 생성하지 못했습니다.", 502)
        verified = verify_and_match_output(
            raw_output,
            state["inventory"],
            state["resolved_region"],
        )
        return {"agent_output": verified}

    graph_builder = StateGraph(_MenuGraphState)
    graph_builder.add_node("load_inventory", node_load_inventory)
    graph_builder.add_node("deep_research", node_deep_research)
    graph_builder.add_node("verify_and_match", node_verify_and_match)
    graph_builder.add_edge(START, "load_inventory")
    graph_builder.add_edge("load_inventory", "deep_research")
    graph_builder.add_edge("deep_research", "verify_and_match")
    graph_builder.add_edge("verify_and_match", END)
    return graph_builder.compile()


_SECRET_TOKEN_RE = re.compile(
    r"(sk-[A-Za-z0-9_-]{8,}|Bearer\s+[A-Za-z0-9._-]+|api[_-]?key\s*[:=]\s*\S+)",
    re.IGNORECASE,
)


def _scrub_error_hint(exc: Exception, max_len: int = 200) -> str:
    raw = " ".join(str(exc).split())
    scrubbed = _SECRET_TOKEN_RE.sub("[REDACTED]", raw)
    if len(scrubbed) > max_len:
        return scrubbed[: max_len - 3] + "..."
    return scrubbed


def _classify_ai_exception(
    exc: Exception,
    *,
    stage: str,
    elapsed_ms: int,
) -> AppError:
    err_name = type(exc).__name__
    err_lower = f"{err_name} {exc}".lower()
    details: dict[str, Any] = {
        "stage": stage,
        "error_type": err_name,
        "model": settings.openai_model,
        "elapsed_ms": elapsed_ms,
        "hint": _scrub_error_hint(exc),
    }

    if isinstance(exc, TimeoutError) or "timeout" in err_lower or "timed out" in err_lower:
        return AppError(
            "AI_TIMEOUT",
            (
                f"AI 메뉴 추천 응답 시간이 초과되었습니다({elapsed_ms / 1000:.1f}초). "
                "잠시 후 다시 시도해 주세요."
            ),
            504,
            details=details,
        )
    if (
        "authentication" in err_lower
        or "api key" in err_lower
        or "unauthorized" in err_lower
        or "permissiondenied" in err_lower
    ):
        return AppError(
            "AI_AUTH_ERROR",
            "OpenAI API 인증에 실패했습니다. 서버의 OPENAI_API_KEY 설정을 확인해 주세요.",
            502,
            details=details,
        )
    if "ratelimit" in err_lower or "quota" in err_lower or "429" in err_lower:
        return AppError(
            "AI_RATE_LIMITED",
            "OpenAI API 호출 한도 또는 크레딧이 초과되었습니다.",
            429,
            details=details,
        )
    if (
        "notfound" in err_lower
        or "model_not_found" in err_lower
        or "does not exist" in err_lower
        or "badrequest" in err_lower
    ):
        return AppError(
            "AI_MODEL_ERROR",
            (
                f"AI 모델({settings.openai_model}) 호출에 실패했습니다. "
                "모델명 또는 요청 형식을 확인해 주세요."
            ),
            502,
            details=details,
        )
    if "recursion" in err_lower:
        return AppError(
            "AI_RECURSION_LIMIT",
            "AI 탐색 단계가 허용 한도를 초과했습니다. 조건을 간단히 하여 다시 시도해 주세요.",
            502,
            details=details,
        )
    return AppError(
        "AI_RECOMMENDATION_FAILED",
        "오늘의 메뉴 추천 중 오류가 발생했습니다. 잠시 후 다시 시도해 주세요.",
        502,
        details=details,
    )


def _run_live_langgraph_deepagent(
    inventory: list[dict[str, Any]],
    request: MenuRecommendationRequest,
    resolved_region: str,
    preferred_marts: str | None,
    stage_holder: dict[str, str] | None = None,
) -> MenuRecommendationAgentOutput:
    """Execute the LangGraph + DeepAgents hybrid pipeline with lazy imports."""
    if not settings.openai_api_key.strip():
        raise AppError(
            "AI_NOT_CONFIGURED",
            "OPENAI_API_KEY가 설정되어 있지 않습니다. 서버 환경변수를 확인해 주세요.",
            503,
            details={"stage": "config_check", "model": settings.openai_model},
        )

    if stage_holder is not None:
        stage_holder["stage"] = "build_agent"

    # Lazy imports to keep OCI 1GB RAM idle footprint minimal
    from langchain_openai import ChatOpenAI

    llm = ChatOpenAI(
        model=settings.openai_model,
        api_key=settings.openai_api_key,
        use_responses_api=True,
        timeout=settings.ai_menu_timeout_seconds,
    )
    supervisor = build_menu_supervisor(
        llm=llm,
        daiso_client=DaisoMcpClient(),
        include_web_search=True,
    )
    compiled = build_menu_graph(
        supervisor,
        recursion_limit=settings.ai_menu_recursion_limit,
    )

    if stage_holder is not None:
        stage_holder["stage"] = "deep_research"

    final_state = compiled.invoke(
        {
            "inventory": inventory,
            "request_context": request.model_dump(mode="json"),
            "resolved_region": resolved_region,
            "preferred_marts": preferred_marts or "",
            "agent_output": None,
        }
    )
    if stage_holder is not None:
        stage_holder["stage"] = "verify_and_match"

    output = final_state.get("agent_output")
    if output is None:
        raise AppError(
            "AI_EMPTY_RESULT",
            "메뉴 추천 결과를 생성하지 못했습니다.",
            502,
            details={"stage": "verify_and_match", "model": settings.openai_model},
        )
    return output


def _build_candidate_models() -> list[str]:
    ordered: list[str] = []
    for name in [settings.openai_model, *settings.openai_fallback_models_list]:
        cleaned = name.strip()
        if cleaned and cleaned not in ordered:
            ordered.append(cleaned)
    return ordered or ["gpt-4o-mini"]


def _invoke_structured_model(
    model_name: str,
    system_prompt: str,
    user_prompt: str,
) -> MenuRecommendationAgentOutput:
    """Invoke a single OpenAI model with Pydantic structured output (fast path)."""
    from langchain_openai import ChatOpenAI

    timeout_sec = min(45, max(15, settings.ai_menu_timeout_seconds))
    llm = ChatOpenAI(
        model=model_name,
        api_key=settings.openai_api_key,
        timeout=timeout_sec,
        max_retries=1,
    )
    structured_llm = llm.with_structured_output(MenuRecommendationAgentOutput)
    result = structured_llm.invoke(
        [
            {"role": "system", "content": system_prompt},
            {"role": "user", "content": user_prompt},
        ]
    )
    if isinstance(result, MenuRecommendationAgentOutput):
        return result
    if isinstance(result, dict):
        return MenuRecommendationAgentOutput.model_validate(result)
    raise ValueError(f"Unexpected structured output type: {type(result).__name__}")


def _run_fast_structured_pipeline(
    inventory: list[dict[str, Any]],
    request: MenuRecommendationRequest,
    resolved_region: str,
    preferred_marts: str | None,
    stage_holder: dict[str, str] | None = None,
    progress_callback: Callable[[str], None] | None = None,
) -> tuple[MenuRecommendationAgentOutput, str]:
    """Fast, reliable 2-step pipeline with automatic model fallback (5~15s typical)."""
    if not settings.openai_api_key.strip():
        raise AppError(
            "AI_NOT_CONFIGURED",
            "OPENAI_API_KEY가 설정되어 있지 않습니다. 서버 환경변수를 확인해 주세요.",
            503,
            details={"stage": "config_check", "model": settings.openai_model},
        )

    mart_context = ""
    if settings.daiso_mcp_enabled:
        if stage_holder is not None:
            stage_holder["stage"] = "prefetch_marts"
        if progress_callback is not None:
            progress_callback("주변 마트 정보 확인 중...")
        try:
            mart_res = DaisoMcpClient().search_nearby_marts(resolved_region)
            if not mart_res.get("fallback"):
                mart_context = json.dumps(mart_res, ensure_ascii=False)[:1200]
        except Exception:
            logger.debug("Fast pipeline mart prefetch skipped", exc_info=True)

    system_prompt = (
        "당신은 한국 가정식 '오늘의 메뉴' 추천 및 장보기 가격 비교 전문가입니다.\n"
        "제공된 냉장고 식재료(유통기한 임박 우선)를 최대한 활용해 한국어 메뉴 2~3개를 추천하세요.\n"
        "규칙:\n"
        "1. 보유 재료(available_ingredients)에는 제공된 냉장고 항목의 "
        "정확한 matched_item_id를 매핑하세요.\n"
        "2. 부족한 재료(missing_ingredients)마다 주변 마트/편의점(nearby_mart_options)과 "
        "인터넷 쇼핑(online_shopping_options, 쿠팡·네이버쇼핑·컬리·이마트몰) 시세와 "
        "검색 URL(예: https://search.shopping.naver.com/search/all?query=...)을 채우세요.\n"
        "3. recipe_url에는 만개의레시피 검색 링크 등 실제 접속 가능한 https URL을 제공하세요.\n"
        "4. 모든 텍스트는 자연스러운 한국어로 작성하고 지정된 스키마로 반환하세요."
    )
    prompt_inventory = compact_inventory_for_prompt(inventory)
    user_prompt = (
        f"기준 지역: {resolved_region}\n"
        f"선호 마트/쇼핑몰: {preferred_marts or '지정 없음'}\n"
        f"주변 마트 조회 참고: {mart_context or '일반 대형마트(이마트/홈플러스/하나로마트) 기준'}\n"
        f"요청 조건: {json.dumps(request.model_dump(mode='json'), ensure_ascii=False)}\n"
        f"현재 냉장고 보유 식재료(유통기한 임박순): "
        f"{json.dumps(prompt_inventory, ensure_ascii=False)}"
    )

    candidates = _build_candidate_models()
    last_exc: Exception | None = None
    for idx, model_name in enumerate(candidates):
        if stage_holder is not None:
            stage_holder["stage"] = f"fast_llm:{model_name}"
        if progress_callback is not None:
            progress_callback(f"AI 메뉴·가격 생성 중 ({model_name})...")
        try:
            raw_output = _invoke_structured_model(model_name, system_prompt, user_prompt)
            if stage_holder is not None:
                stage_holder["stage"] = "verify_and_match"
            verified = verify_and_match_output(raw_output, inventory, resolved_region)
            return verified, model_name
        except Exception as exc:
            last_exc = exc
            err_lower = f"{type(exc).__name__} {exc}".lower()
            is_auth_err = (
                "authentication" in err_lower
                or "api key" in err_lower
                or "unauthorized" in err_lower
            )
            if is_auth_err or idx == len(candidates) - 1:
                raise
            logger.warning(
                "Fast AI model %s failed (%s); falling back to next candidate model",
                model_name,
                type(exc).__name__,
            )

    assert last_exc is not None
    raise last_exc


def generate_menu_recommendation(
    *,
    household: Household,
    active_items: list[Item],
    request: MenuRecommendationRequest,
    progress_callback: Callable[[str], None] | None = None,
) -> tuple[MenuRecommendationAgentOutput, str]:
    """Run stub, fast+fallback, or deepagents pipeline and return (verified_output, model_name)."""
    inventory = build_inventory_snapshot(active_items)
    resolved_region = resolve_region_label(household, request)

    if settings.ai_menu_mode.strip().lower() == "stub":
        raw = _generate_stub_output(
            inventory=inventory,
            request=request,
            resolved_region=resolved_region,
            preferred_marts=household.preferred_marts,
        )
        verified = verify_and_match_output(raw, inventory, resolved_region)
        return verified, f"{settings.openai_model}-stub"

    started = time.perf_counter()
    stage_holder = {"stage": "init"}
    pipeline_mode = settings.ai_menu_pipeline.strip().lower()
    try:
        if pipeline_mode == "deepagents":
            if progress_callback is not None:
                progress_callback("딥리서치 에이전트 실행 중...")
            try:
                verified = _run_live_langgraph_deepagent(
                    inventory=inventory,
                    request=request,
                    resolved_region=resolved_region,
                    preferred_marts=household.preferred_marts,
                    stage_holder=stage_holder,
                )
                return verified, settings.openai_model
            except AppError as app_err:
                if app_err.code == "AI_NOT_CONFIGURED":
                    raise
                logger.warning(
                    "DeepAgents pipeline failed (%s); falling back to fast structured pipeline",
                    app_err.code,
                )
            except Exception as deep_exc:
                err_lower = f"{type(deep_exc).__name__} {deep_exc}".lower()
                if "authentication" in err_lower or "api key" in err_lower:
                    raise
                logger.warning(
                    "DeepAgents pipeline raised %s; falling back to fast structured pipeline",
                    type(deep_exc).__name__,
                )

        return _run_fast_structured_pipeline(
            inventory=inventory,
            request=request,
            resolved_region=resolved_region,
            preferred_marts=household.preferred_marts,
            stage_holder=stage_holder,
            progress_callback=progress_callback,
        )
    except AppError:
        raise
    except Exception as exc:
        elapsed_ms = int((time.perf_counter() - started) * 1000)
        logger.exception(
            "AI menu recommendation pipeline failed at stage=%s (%dms)",
            stage_holder["stage"],
            elapsed_ms,
        )
        raise _classify_ai_exception(
            exc,
            stage=stage_holder["stage"],
            elapsed_ms=elapsed_ms,
        ) from exc
