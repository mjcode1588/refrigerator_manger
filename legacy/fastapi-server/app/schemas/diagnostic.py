from datetime import datetime

from pydantic import BaseModel, Field


class DiagnosticReportCreate(BaseModel):
    app_version: str = Field(..., min_length=1, max_length=64)
    device_model: str | None = Field(default=None, max_length=100)
    android_version: str | None = Field(default=None, max_length=32)
    event_count: int = Field(default=0, ge=0, le=500)
    summary: str | None = Field(default=None, max_length=300)
    payload_text: str = Field(..., min_length=1, max_length=65_536)


class DiagnosticReportCreatedResponse(BaseModel):
    id: int
    created_at: datetime
    expires_at: datetime


class DiagnosticReportItem(BaseModel):
    id: int
    user_id: int
    user_nickname: str
    app_version: str
    device_model: str | None = None
    android_version: str | None = None
    event_count: int
    summary: str | None = None
    payload_text: str
    created_at: datetime
    expires_at: datetime
