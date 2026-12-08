from datetime import datetime
from decimal import Decimal
from typing import Annotated, Literal

from pydantic import BaseModel, Field, field_validator

from app.schemas.item import ItemCategory, _blank_to_none


class MenuRecommendationRequest(BaseModel):
    servings: int = Field(default=2, ge=1, le=10)
    max_cook_minutes: int | None = Field(default=None, ge=5, le=240)
    style_preference: str | None = Field(default=None, max_length=120)
    exclude_ingredients: list[Annotated[str, Field(min_length=1, max_length=50)]] = Field(
        default_factory=list, max_length=20
    )
    prioritize_expiring: bool = True
    latitude: float | None = Field(default=None, ge=-90.0, le=90.0)
    longitude: float | None = Field(default=None, ge=-180.0, le=180.0)
    region_override: str | None = Field(default=None, max_length=100)

    @field_validator("style_preference", "region_override", mode="before")
    @classmethod
    def normalize_optional_str(cls, v: str | None) -> str | None:
        return _blank_to_none(v)

    @field_validator("exclude_ingredients", mode="before")
    @classmethod
    def normalize_exclude_list(cls, v: list[str] | None) -> list[str]:
        if not v:
            return []
        return [item.strip() for item in v if isinstance(item, str) and item.strip()]


class PriceOption(BaseModel):
    channel: Literal["NEARBY_MART", "CONVENIENCE_STORE", "ONLINE_SHOPPING"]
    store_name: str = Field(min_length=1, max_length=120)
    product_name: str = Field(min_length=1, max_length=200)
    price_krw: int | None = Field(default=None, ge=0)
    price_display: str = Field(min_length=1, max_length=100)
    distance_or_delivery: str | None = Field(default=None, max_length=120)
    url: str | None = Field(default=None, max_length=500)
    note: str | None = Field(default=None, max_length=200)


class AvailableIngredient(BaseModel):
    name: str = Field(min_length=1, max_length=150)
    required_amount: str = Field(default="적당량", max_length=80)
    matched_item_id: int | None = None
    fridge_quantity: float | None = None
    fridge_unit: str | None = None
    days_until_expiry: int | None = None


class MissingIngredient(BaseModel):
    name: str = Field(min_length=1, max_length=150)
    required_amount: str = Field(default="1개", max_length=80)
    category: ItemCategory = ItemCategory.ETC
    nearby_mart_options: list[PriceOption] = Field(default_factory=list)
    online_shopping_options: list[PriceOption] = Field(default_factory=list)


class RecommendedMenu(BaseModel):
    title: str = Field(min_length=1, max_length=150)
    summary: str = Field(min_length=1, max_length=400)
    cook_minutes: int | None = Field(default=None, ge=1, le=300)
    difficulty: str = Field(default="보통", max_length=30)
    recipe_url: str | None = Field(default=None, max_length=500)
    recipe_source: str = Field(default="웹 레시피", max_length=80)
    used_expiring_items: list[str] = Field(default_factory=list)
    available_ingredients: list[AvailableIngredient] = Field(default_factory=list)
    missing_ingredients: list[MissingIngredient] = Field(default_factory=list)
    estimated_missing_cost_nearby_krw: int | None = Field(default=None, ge=0)
    estimated_missing_cost_online_krw: int | None = Field(default=None, ge=0)


class MenuRecommendationAgentOutput(BaseModel):
    """Structured output returned by the DeepAgents/LangGraph synthesis stage."""

    resolved_region: str = Field(default="대한민국", max_length=120)
    menus: list[RecommendedMenu] = Field(default_factory=list)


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
    menus: list[RecommendedMenu]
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
