import re

from pydantic import BaseModel, Field, field_validator

from app.schemas.item import _blank_to_none

_HEX_COLOR_RE = re.compile(r"^#[0-9A-Fa-f]{6}$")


def _normalize_color_hex(v: str | None) -> str | None:
    cleaned = _blank_to_none(v)
    if cleaned is None:
        return None
    if not _HEX_COLOR_RE.match(cleaned):
        raise ValueError("color_hex must be in #RRGGBB format")
    return cleaned.upper()


class CreateCategoryRequest(BaseModel):
    name: str = Field(min_length=1, max_length=50)
    icon: str | None = Field(default=None, max_length=50)
    color_hex: str | None = Field(default=None, max_length=16)
    sort_order: int | None = Field(default=None, ge=0)

    @field_validator("name", mode="before")
    @classmethod
    def strip_name(cls, v: str) -> str:
        return v.strip() if isinstance(v, str) else v

    @field_validator("icon", mode="before")
    @classmethod
    def normalize_icon(cls, v: str | None) -> str | None:
        return _blank_to_none(v)

    @field_validator("color_hex", mode="before")
    @classmethod
    def validate_color(cls, v: str | None) -> str | None:
        return _normalize_color_hex(v)


class UpdateCategoryRequest(BaseModel):
    name: str | None = Field(default=None, min_length=1, max_length=50)
    icon: str | None = Field(default=None, max_length=50)
    color_hex: str | None = Field(default=None, max_length=16)
    sort_order: int | None = Field(default=None, ge=0)

    @field_validator("name", mode="before")
    @classmethod
    def strip_name(cls, v: str | None) -> str | None:
        return v.strip() if isinstance(v, str) else v

    @field_validator("icon", mode="before")
    @classmethod
    def normalize_icon(cls, v: str | None) -> str | None:
        return _blank_to_none(v)

    @field_validator("color_hex", mode="before")
    @classmethod
    def validate_color(cls, v: str | None) -> str | None:
        return _normalize_color_hex(v)


class CategoryResponse(BaseModel):
    id: int
    household_id: int
    code: str
    name: str
    icon: str | None
    color_hex: str | None
    sort_order: int
    is_default: bool
