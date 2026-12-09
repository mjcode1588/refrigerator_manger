from datetime import date, datetime
from decimal import Decimal
from enum import StrEnum
from zoneinfo import ZoneInfo

from pydantic import BaseModel, Field, field_validator, model_validator

KST = ZoneInfo("Asia/Seoul")


def _blank_to_none(v: str | None) -> str | None:
    if v is None:
        return None
    stripped = v.strip()
    return stripped if stripped else None


class ItemCategory(StrEnum):
    FRESH = "FRESH"
    MEAT_FISH = "MEAT_FISH"
    DAIRY = "DAIRY"
    PROCESSED = "PROCESSED"
    BEVERAGE = "BEVERAGE"
    SAUCE = "SAUCE"
    ETC = "ETC"


class ExpiryType(StrEnum):
    USE_BY = "USE_BY"
    BEST_BEFORE = "BEST_BEFORE"
    NONE = "NONE"


class ItemStatus(StrEnum):
    ACTIVE = "ACTIVE"
    CONSUMED = "CONSUMED"
    DISCARDED = "DISCARDED"


class ExpiryState(StrEnum):
    EXPIRED = "EXPIRED"
    TODAY = "TODAY"
    EXPIRING_SOON = "EXPIRING_SOON"
    SAFE = "SAFE"
    NONE = "NONE"


def compute_expiry_meta(
    expiry_date: date | None,
    *,
    alert_days: int = 3,
    today: date | None = None,
) -> tuple[int | None, ExpiryState]:
    if expiry_date is None:
        return None, ExpiryState.NONE
    ref_today = today or datetime.now(KST).date()
    d_day = (expiry_date - ref_today).days
    if d_day < 0:
        return d_day, ExpiryState.EXPIRED
    if d_day == 0:
        return 0, ExpiryState.TODAY
    if d_day <= alert_days:
        return d_day, ExpiryState.EXPIRING_SOON
    return d_day, ExpiryState.SAFE


class CreateItemRequest(BaseModel):
    location_id: int
    name: str = Field(min_length=1, max_length=150)
    category: str = Field(default=ItemCategory.ETC.value, min_length=1, max_length=30)
    quantity: Decimal = Field(default=Decimal("1"), gt=0)
    unit: str = Field(default="개", min_length=1, max_length=30)
    expiry_date: date | None = None
    expiry_type: ExpiryType = ExpiryType.USE_BY
    memo: str | None = Field(default=None, max_length=500)
    detail_image_key: str | None = Field(default=None, max_length=255)
    thumb_image_key: str | None = Field(default=None, max_length=255)

    @field_validator("name", "unit", mode="before")
    @classmethod
    def strip_required_text(cls, v: str) -> str:
        return v.strip() if isinstance(v, str) else v

    @field_validator("category", mode="before")
    @classmethod
    def normalize_category(cls, v: str) -> str:
        return v.strip().upper() if isinstance(v, str) else v

    @field_validator("memo", mode="before")
    @classmethod
    def normalize_memo(cls, v: str | None) -> str | None:
        return _blank_to_none(v)


class UpdateItemRequest(BaseModel):
    location_id: int | None = None
    name: str | None = Field(default=None, min_length=1, max_length=150)
    category: str | None = Field(default=None, min_length=1, max_length=30)
    quantity: Decimal | None = Field(default=None, gt=0)
    unit: str | None = Field(default=None, min_length=1, max_length=30)
    expiry_date: date | None = None
    clear_expiry_date: bool = False
    expiry_type: ExpiryType | None = None
    memo: str | None = Field(default=None, max_length=500)
    clear_memo: bool = False
    detail_image_key: str | None = Field(default=None, max_length=255)
    thumb_image_key: str | None = Field(default=None, max_length=255)
    clear_images: bool = False

    @field_validator("name", "unit", mode="before")
    @classmethod
    def strip_optional_text(cls, v: str | None) -> str | None:
        return v.strip() if isinstance(v, str) else v

    @field_validator("category", mode="before")
    @classmethod
    def normalize_category(cls, v: str | None) -> str | None:
        return v.strip().upper() if isinstance(v, str) else v

    @field_validator("memo", mode="before")
    @classmethod
    def normalize_memo(cls, v: str | None) -> str | None:
        return _blank_to_none(v)


class ConsumeItemRequest(BaseModel):
    amount: Decimal | None = Field(default=None, gt=0)
    remaining_quantity: Decimal | None = Field(default=None, ge=0)
    note: str | None = Field(default=None, max_length=200)

    @field_validator("note")
    @classmethod
    def normalize_note(cls, v: str | None) -> str | None:
        return _blank_to_none(v)

    @model_validator(mode="after")
    def validate_amount_or_remaining(self) -> "ConsumeItemRequest":
        if self.amount is not None and self.remaining_quantity is not None:
            raise ValueError("Provide either amount or remaining_quantity, not both")
        return self


class ItemResponse(BaseModel):
    id: int
    household_id: int
    location_id: int
    location_path: str
    name: str
    category: str
    quantity: float
    initial_quantity: float
    unit: str
    expiry_date: date | None
    expiry_type: str
    d_day: int | None
    expiry_state: ExpiryState
    status: str
    memo: str | None
    detail_image_key: str | None = None
    thumb_image_key: str | None = None
    detail_image_url: str | None = None
    thumb_image_url: str | None = None
    updated_at: datetime


class PhotoUploadUrlRequest(BaseModel):
    detail_size_bytes: int = Field(gt=0, le=512000)
    thumb_size_bytes: int = Field(gt=0, le=102400)
    content_type: str = Field(default="image/webp")

    @field_validator("content_type")
    @classmethod
    def validate_content_type(cls, v: str) -> str:
        normalized = v.strip().lower()
        if normalized != "image/webp":
            raise ValueError("Only image/webp is supported")
        return normalized


class PhotoUploadUrlResponse(BaseModel):
    detail_image_key: str
    thumb_image_key: str
    detail_upload_url: str
    thumb_upload_url: str
    expires_in_seconds: int = 300


class MonthlyItemStatsResponse(BaseModel):
    month: str
    consumed_count: int
    discarded_count: int
    consumption_rate_percent: int | None
    top_discarded_category: str | None = None
