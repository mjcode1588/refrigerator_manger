from datetime import datetime
from typing import Literal

from pydantic import BaseModel, Field

FeedbackCategory = Literal["FEATURE", "BUG", "UI"]
FeedbackStatus = Literal["OPEN", "IN_PROGRESS", "DONE"]


class FeatureRequestCreate(BaseModel):
    category: FeedbackCategory = "FEATURE"
    title: str = Field(..., min_length=1, max_length=120)
    content: str = Field(..., min_length=1, max_length=4000)
    app_version: str | None = Field(default=None, max_length=64)


class FeatureRequestUpdate(BaseModel):
    status: FeedbackStatus


class FeatureRequestResponse(BaseModel):
    id: int
    user_id: int
    user_nickname: str
    category: str
    title: str
    content: str
    status: str
    app_version: str | None = None
    created_at: datetime
    updated_at: datetime
