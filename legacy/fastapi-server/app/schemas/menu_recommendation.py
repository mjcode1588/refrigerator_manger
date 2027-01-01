import re
from datetime import datetime
from decimal import Decimal
from typing import Annotated, Any, Literal

from pydantic import BaseModel, Field, StrictInt, field_validator
from pydantic.json_schema import SkipJsonSchema

from app.schemas.item import ItemCategory, _blank_to_none

MAX_SELECTED_ITEM_IDS = 30
# Phase 145/146: 서버가 만드는 추천 이유 한 줄 최대 길이 (Rust `REASON_LINE_MAX_CHARS`)
REASON_LINE_MAX_CHARS = 40
# Phase 150: 메뉴 종류 이름 최대 길이 (Rust `DISH_TYPE_MAX_CHARS`)
DISH_TYPE_MAX_CHARS = 20
_MAX_DB_BIGINT = 9_223_372_036_854_775_807
YOUTUBE_VIDEO_ID_RE = re.compile(r"^[A-Za-z0-9_-]{11}$")

# Phase 24: 멀티 LLM 티어드 라우팅 전략 / 무료 한도 버킷
ProviderPreference = Literal["auto", "openai_bulk", "gemini_free", "balanced_premium"]
PROVIDER_PREFERENCES: tuple[str, ...] = ("auto", "openai_bulk", "gemini_free", "balanced_premium")
QuotaBucketKey = Literal["openai_bulk", "openai_premium", "gemini_free"]
QuotaBucketState = Literal["AVAILABLE", "LOW", "EXHAUSTED", "UNCONFIGURED"]


class MenuRecommendationRequest(BaseModel):
    servings: int = Field(default=2, ge=1, le=10)
    max_cook_minutes: int | None = Field(default=None, ge=5, le=240)
    style_preference: str | None = Field(default=None, max_length=120)
    exclude_ingredients: list[Annotated[str, Field(min_length=1, max_length=50)]] = Field(
        default_factory=list, max_length=20
    )
    prioritize_expiring: bool = True
    # Phase 23: 사용자가 직접 고른 주재료(현재 가구 ACTIVE 식재료 ID) 및 냉장고 재료 전용 추천
    selected_item_ids: list[Annotated[StrictInt, Field(gt=0, le=_MAX_DB_BIGINT)]] = Field(
        default_factory=list, max_length=200
    )
    fridge_only: bool = False
    # Phase 24: 미지정(null) 시 서버 기본 전략(AI_ROUTING_STRATEGY) 적용
    provider_preference: ProviderPreference | None = None
    latitude: float | None = Field(default=None, ge=-90.0, le=90.0)
    longitude: float | None = Field(default=None, ge=-180.0, le=180.0)
    # Phase 261: 동네 기능을 없앴다. 예전 앱·예전 API 서버가 보내도 값을 읽지 않는다(형식·길이
    # 검사도 하지 않는다 — 어떤 값이든 422 가 아니다). 키는 저장된 행·워커 계약과 모양을 맞추려고
    # 남기되 값은 항상 None.
    region_override: Any = None

    @field_validator("region_override", mode="before")
    @classmethod
    def ignore_region_override(cls, v: Any) -> None:
        return None

    @field_validator("style_preference", mode="before")
    @classmethod
    def normalize_optional_str(cls, v: str | None) -> str | None:
        return _blank_to_none(v)

    @field_validator("exclude_ingredients", mode="before")
    @classmethod
    def normalize_exclude_list(cls, v: list[str] | None) -> list[str]:
        if not v:
            return []
        return [item.strip() for item in v if isinstance(item, str) and item.strip()]

    @field_validator("selected_item_ids", mode="before")
    @classmethod
    def normalize_selected_none(cls, v: Any) -> Any:
        return [] if v is None else v

    @field_validator("selected_item_ids", mode="after")
    @classmethod
    def dedupe_selected_item_ids(cls, v: list[int]) -> list[int]:
        deduped = list(dict.fromkeys(v))
        if len(deduped) > MAX_SELECTED_ITEM_IDS:
            raise ValueError(
                f"selected_item_ids는 최대 {MAX_SELECTED_ITEM_IDS}개까지 선택할 수 있습니다."
            )
        return deduped


# Phase 261: 동네 기능을 없앴다. 결과·응답·활동 기록의 `resolved_region` 에 언제나 넣는 값 — 예전
# 앱은 이 칸을 그대로 화면 머리말에 쓰므로(`OO님이 받은 추천 · {resolved_region}`) 빈 글 대신 가구
# 지역이 없을 때 쓰던 값을 둔다(Rust `NEUTRAL_REGION`).
NEUTRAL_REGION = "대한민국"


class PriceOption(BaseModel):
    channel: Literal["NEARBY_MART", "CONVENIENCE_STORE", "ONLINE_SHOPPING"]
    store_name: str = Field(min_length=1, max_length=120)
    product_name: str = Field(min_length=1, max_length=200)
    price_krw: int | None = Field(default=None, ge=0)
    price_display: str = Field(min_length=1, max_length=100)
    distance_or_delivery: str | None = Field(default=None, max_length=120)
    url: str | None = Field(default=None, max_length=500)
    note: str | None = Field(default=None, max_length=200)


def _drop_unusable_price_options(v: Any) -> Any:
    """Phase 223: 가게 이름이나 가격 표시가 빈 선택지 하나 때문에 전체 응답이 실패하지 않도록
    그 선택지만 뺀다(다른 오류는 그대로 검증에 맡긴다)."""
    if not isinstance(v, list):
        return v

    def blank(option: Any, key: str) -> bool:
        if isinstance(option, PriceOption):
            return False
        if not isinstance(option, dict):
            return False
        value = option.get(key)
        return value is None or (isinstance(value, str) and not value.strip())

    return [o for o in v if not (blank(o, "store_name") or blank(o, "price_display"))]


def _strip_and_truncate(v: Any, max_chars: int) -> Any:
    """Phase 223: 너무 긴 글은 실패시키지 않고 앞뒤 공백을 떼고 자른다."""
    return v.strip()[:max_chars] if isinstance(v, str) else v


class AvailableIngredient(BaseModel):
    name: str = Field(min_length=1, max_length=150)
    required_amount: str = Field(default="적당량", max_length=80)
    matched_item_id: int | None = None
    fridge_quantity: float | None = None
    fridge_unit: str | None = None
    days_until_expiry: int | None = None
    # Phase 150: 필요량이 냉장고 보유량보다 많으면(같은 단위로 읽힐 때만) True, 아니면 없음.
    # 검증 단계가 채운다(LLM 스키마에는 넣지 않음).
    insufficient: SkipJsonSchema[bool | None] = None

    @field_validator("insufficient", mode="before")
    @classmethod
    def only_true_insufficient(cls, v: Any) -> bool | None:
        return True if v is True else None


class MissingIngredient(BaseModel):
    name: str = Field(min_length=1, max_length=150)
    required_amount: str = Field(default="1개", max_length=80)
    category: ItemCategory = ItemCategory.ETC
    nearby_mart_options: list[PriceOption] = Field(default_factory=list)
    online_shopping_options: list[PriceOption] = Field(default_factory=list)

    # Phase 223: 빈 가게 이름·가격 표시 선택지는 목록에서만 뺀다
    @field_validator("nearby_mart_options", "online_shopping_options", mode="before")
    @classmethod
    def drop_unusable_options(cls, v: Any) -> Any:
        return _drop_unusable_price_options(v)


class RecommendedMenu(BaseModel):
    # Phase 257: 모델이 '실제 요리 후보' 가운데 고른 이름(요청마다 만드는 응답 형식에서만 enum 으로
    # 요구한다 — `dish_catalog.apply_catalog_choice` 가 제목에 반영한 뒤 비운다). 고정 형식에는 넣지
    # 않고(SkipJsonSchema), 저장·응답·워커→서버 결과에도 싣지 않는다(exclude).
    catalog_title: SkipJsonSchema[str | None] = Field(default=None, exclude=True)
    title: str = Field(min_length=1, max_length=150)
    summary: str = Field(min_length=1, max_length=400)
    cook_minutes: int | None = Field(default=None, ge=1, le=300)
    difficulty: str = Field(default="보통", max_length=30)
    recipe_url: str | None = Field(default=None, max_length=500)
    recipe_source: str = Field(default="웹 레시피", max_length=80)
    # Phase 23: 유튜브 레시피 영상 (허용 호스트·11자 ID·oEmbed 실존 검증 후에만 노출)
    youtube_url: str | None = Field(default=None, max_length=500)
    youtube_video_id: str | None = Field(default=None, max_length=11)
    youtube_title: str | None = Field(default=None, max_length=200)
    # Phase 257: 서버가 실제로 맞춘 냉장고 품목으로 다시 계산한다(모델에게 묻지 않는다 —
    # LLM 스키마에는 넣지 않음). 값은 전과 같이 받고 저장한다.
    used_expiring_items: SkipJsonSchema[list[str]] = Field(default_factory=list)
    # Phase 23: 실제 활용한 선택 주재료명, 조리에 필요한 기본 양념류
    used_selected_items: list[str] = Field(default_factory=list)
    pantry_seasonings: list[str] = Field(default_factory=list)
    available_ingredients: list[AvailableIngredient] = Field(default_factory=list)
    missing_ingredients: list[MissingIngredient] = Field(default_factory=list)
    estimated_missing_cost_nearby_krw: int | None = Field(default=None, ge=0)
    estimated_missing_cost_online_krw: int | None = Field(default=None, ge=0)
    # Phase 146: 워커 그래프 `explain` 노드가 채운다(LLM 스키마에는 넣지 않음).
    # Rust가 다시 계산한다.
    expiring_used_count: SkipJsonSchema[int | None] = None
    reason_line: SkipJsonSchema[str | None] = None
    # Phase 150: 메뉴 종류(공유 표 `dish_types`, 예: 국물·볶음·밥·기타). 그래프 `rerank`가 채우고
    # Rust가 다시 계산한다(LLM 스키마에는 넣지 않음).
    dish_type: SkipJsonSchema[str | None] = None

    # Phase 223: 범위를 벗어난 값 하나 때문에 LLM 응답 전체가 실패하지 않도록 너그럽게 받는다
    @field_validator("cook_minutes", mode="before")
    @classmethod
    def drop_invalid_cook_minutes(cls, v: Any) -> int | None:
        if isinstance(v, bool):
            return None
        if isinstance(v, float) and v.is_integer():
            v = int(v)
        elif isinstance(v, str) and v.strip().isascii() and v.strip().isdigit():
            v = int(v.strip())
        if not isinstance(v, int) or not 1 <= v <= 300:
            return None
        return v

    @field_validator("title", mode="before")
    @classmethod
    def trim_title(cls, v: Any) -> Any:
        return _strip_and_truncate(v, 150)

    # Phase 257: 형식에 맞지 않는 값(글이 아님·빈 글)은 없는 것으로 본다(전체 실패 아님)
    @field_validator("catalog_title", mode="before")
    @classmethod
    def trim_catalog_title(cls, v: Any) -> str | None:
        if not isinstance(v, str):
            return None
        cleaned = v.strip()
        return cleaned[:150] if cleaned else None

    @field_validator("summary", mode="before")
    @classmethod
    def trim_summary(cls, v: Any) -> Any:
        return _strip_and_truncate(v, 400)

    @field_validator("difficulty", mode="before")
    @classmethod
    def trim_difficulty(cls, v: Any) -> Any:
        return _strip_and_truncate(v, 30)

    @field_validator("recipe_source", mode="before")
    @classmethod
    def trim_recipe_source(cls, v: Any) -> Any:
        return _strip_and_truncate(v, 80)

    @field_validator("recipe_url", mode="before")
    @classmethod
    def drop_oversized_recipe_url(cls, v: Any) -> Any:
        if not isinstance(v, str):
            return v
        cleaned = v.strip()
        return cleaned if len(cleaned) <= 500 else None

    @field_validator("dish_type", mode="before")
    @classmethod
    def trim_dish_type(cls, v: Any) -> str | None:
        if not isinstance(v, str):
            return None
        cleaned = " ".join(v.split())
        return cleaned[:DISH_TYPE_MAX_CHARS] if cleaned else None

    @field_validator("expiring_used_count", mode="before")
    @classmethod
    def drop_invalid_expiring_count(cls, v: Any) -> int | None:
        if isinstance(v, bool) or not isinstance(v, int) or v < 0:
            return None
        return v

    @field_validator("reason_line", mode="before")
    @classmethod
    def trim_reason_line(cls, v: Any) -> str | None:
        if not isinstance(v, str):
            return None
        cleaned = " ".join(v.split())
        return cleaned[:REASON_LINE_MAX_CHARS] if cleaned else None

    @field_validator("youtube_video_id", mode="before")
    @classmethod
    def drop_invalid_video_id(cls, v: Any) -> str | None:
        """LLM이 형식에 맞지 않는 ID를 내놓아도 전체 응답이 실패하지 않도록 None 처리."""
        if not isinstance(v, str):
            return None
        cleaned = v.strip()
        return cleaned if YOUTUBE_VIDEO_ID_RE.fullmatch(cleaned) else None

    @field_validator("youtube_url", mode="before")
    @classmethod
    def drop_oversized_youtube_url(cls, v: Any) -> str | None:
        if not isinstance(v, str):
            return None
        cleaned = v.strip()
        return cleaned if cleaned and len(cleaned) <= 500 else None

    @field_validator("youtube_title", mode="before")
    @classmethod
    def trim_youtube_title(cls, v: Any) -> str | None:
        if not isinstance(v, str):
            return None
        cleaned = " ".join(v.split())
        return cleaned[:200] if cleaned else None


class MenuRecommendationAgentOutput(BaseModel):
    """냉장고 재료로 만드는 오늘의 메뉴 추천 결과입니다."""

    # Phase 257: 위 한 줄은 LLM 응답 형식의 `description` 으로 그대로 나간다(내부 설명을 싣지
    # 않는다).
    # 요청 맥락 칸(`resolved_region`, `fridge_only`, `selected_item_*`)은 검증 단계가 요청 값으로
    # 확정한다(모델 값은 쓰지 않는다) — LLM 스키마에서 빼고(SkipJsonSchema), 값은 전과 같이 받고
    # `result_json` 에 저장한다(옛 워커·옛 기록은 그대로 읽힌다).
    # Phase 261: 동네 기능을 없앴다 — `resolved_region` 은 예전 앱이 읽는 칸이라 남기되 검증 단계가
    # 언제나 `NEUTRAL_REGION` 으로 채운다(지역 이름을 싣지 않는다).
    resolved_region: SkipJsonSchema[str] = Field(default=NEUTRAL_REGION, max_length=120)
    fridge_only: SkipJsonSchema[bool] = False
    selected_item_ids: SkipJsonSchema[list[int]] = Field(default_factory=list)
    selected_item_names: SkipJsonSchema[list[str]] = Field(default_factory=list)
    fallback_notice: str | None = Field(default=None, max_length=300)
    menus: list[RecommendedMenu] = Field(default_factory=list)

    @field_validator("fallback_notice", mode="before")
    @classmethod
    def trim_fallback_notice(cls, v: Any) -> str | None:
        if not isinstance(v, str):
            return None
        cleaned = " ".join(v.split())
        return cleaned[:300] if cleaned else None


class AiQuotaBucketStatus(BaseModel):
    """Phase 24: 무료 한도 버킷 상태 (`/status`·`/usage` 공통, 서버 전체 합계 기준)."""

    bucket: QuotaBucketKey
    label: str
    model_name: str
    configured: bool
    token_limit: int
    tokens_used: int
    tokens_remaining: int
    token_usage_percent: float
    request_limit: int | None = None
    requests_used: int
    requests_remaining: int | None = None
    search_limit: int
    searches_used: int
    searches_remaining: int
    status: QuotaBucketState
    resets_at: datetime


class UsageBreakdownEntry(BaseModel):
    provider: str
    model_name: str
    task_role: str
    request_count: int = 0
    input_tokens: int = 0
    output_tokens: int = 0
    total_tokens: int = 0
    search_calls: int = 0


class UsageSummary(BaseModel):
    total_tokens: int = 0
    input_tokens: int = 0
    output_tokens: int = 0
    search_calls: int = 0
    models_used: list[str] = Field(default_factory=list)
    breakdown: list[UsageBreakdownEntry] = Field(default_factory=list)


class AiMenuStatusResponse(BaseModel):
    ai_menu_mode: str
    pipeline_mode: str
    openai_model: str
    fallback_models: list[str]
    api_key_configured: bool
    daiso_mcp_enabled: bool
    daily_limit: int = 1
    used_today: int = 0
    remaining_today: int = 1
    resets_at: datetime | None = None
    today_recommendation_id: int | None = None
    # Phase 24 확장
    routing_strategy: str = "auto"
    strict_free_tier_guard: bool = True
    active_providers: list[str] = Field(default_factory=list)
    quotas: list[AiQuotaBucketStatus] = Field(default_factory=list)


class AiUsageRun(BaseModel):
    recommendation_id: int
    status: str
    provider_preference: str
    requested_by_nickname: str | None = None
    created_at: datetime
    usage_summary: UsageSummary = Field(default_factory=UsageSummary)


class AiUsageResponse(BaseModel):
    routing_strategy: str
    strict_free_tier_guard: bool
    quota_reset_timezone: str
    resets_at: datetime
    quotas: list[AiQuotaBucketStatus]
    recent_runs: list[AiUsageRun] = Field(default_factory=list)


class MenuRecommendationResponse(BaseModel):
    id: int
    household_id: int
    requested_by_nickname: str | None = None
    model_name: str
    status: str = "SUCCEEDED"
    progress_stage: str | None = None
    error_code: str | None = None
    error_message: str | None = None
    resolved_region: str
    fridge_only: bool = False
    selected_item_ids: list[int] = Field(default_factory=list)
    selected_item_names: list[str] = Field(default_factory=list)
    fallback_notice: str | None = None
    menus: list[RecommendedMenu]
    usage_summary: UsageSummary = Field(default_factory=UsageSummary)
    created_at: datetime


class MissingIngredientShoppingEntry(BaseModel):
    name: str = Field(min_length=1, max_length=150)
    category: ItemCategory = ItemCategory.ETC
    quantity: Decimal = Field(default=Decimal("1.00"), gt=0)
    unit: str = Field(default="개", min_length=1, max_length=30)
    memo: str | None = Field(default=None, max_length=500)

    @field_validator("name", "unit", mode="before")
    @classmethod
    def strip_required(cls, v: str) -> str:
        return v.strip()

    @field_validator("memo", mode="before")
    @classmethod
    def normalize_memo(cls, v: str | None) -> str | None:
        return _blank_to_none(v)


class AddMissingToShoppingRequest(BaseModel):
    items: list[MissingIngredientShoppingEntry] = Field(min_length=1, max_length=30)


class AddMissingToShoppingResponse(BaseModel):
    added_count: int
    shopping_item_ids: list[int]
