"""Lightweight httpx client for daiso-mcp (https://mcp.aka.page).

Used as an optional helper tool for:
1. Finding real nearby marts via Naver Local Search (no extra API key required).
2. Checking real-time convenience store prices & stock (GS25, CU, 7-Eleven, Emart24).

Always enforces a short timeout and never raises unhandled errors to the caller so
the AI agent can seamlessly fall back to OpenAI web_search if mcp.aka.page is slow or down.
"""

from __future__ import annotations

import json
import logging
from typing import Any, Protocol

import httpx

from app.core.config import settings

logger = logging.getLogger(__name__)


class DeadlineBudget(Protocol):
    """Phase 87: per-request deadline (implemented by `AiUsageContext`); `call_timeout`
    raises its deadline exception once the deadline has passed."""

    def call_timeout(self, configured: float, where: str) -> float: ...


class DaisoMcpClient:
    """Stateless Streamable HTTP JSON-RPC client for daiso-mcp."""

    def __init__(
        self,
        base_url: str | None = None,
        timeout_seconds: float | None = None,
        enabled: bool | None = None,
        deadline: DeadlineBudget | None = None,
    ) -> None:
        self.base_url = (base_url or settings.daiso_mcp_base_url).rstrip("/")
        self.timeout_seconds = (
            timeout_seconds
            if timeout_seconds is not None
            else settings.daiso_mcp_timeout_seconds
        )
        self.enabled = settings.daiso_mcp_enabled if enabled is None else enabled
        self.deadline = deadline

    def _call_mcp_tool(self, tool_name: str, arguments: dict[str, Any]) -> dict[str, Any]:
        if not self.enabled:
            return {"ok": False, "fallback": True, "reason": "daiso_mcp_disabled", "data": []}

        payload = {
            "jsonrpc": "2.0",
            "id": 1,
            "method": "tools/call",
            "params": {
                "name": tool_name,
                "arguments": arguments,
            },
        }
        headers = {
            "Content-Type": "application/json",
            "Accept": "application/json, text/event-stream",
        }
        # Phase 87: 마감이 지났으면 예외를 그대로 올려 파이프라인을 멈추고(폴백 결과로 삼키지
        # 않음), 남았으면 제한 시간 = min(설정값, 남은 시간 - 여유)
        timeout = (
            self.deadline.call_timeout(self.timeout_seconds, f"daiso_{tool_name}")
            if self.deadline is not None
            else self.timeout_seconds
        )
        try:
            with httpx.Client(timeout=timeout) as client:
                response = client.post(self.base_url, json=payload, headers=headers)
                response.raise_for_status()
                parsed = self._parse_response(response)
                return {"ok": True, "fallback": False, "data": parsed}
        except Exception as exc:
            logger.warning(
                "daiso-mcp call '%s' failed (falling back to web_search): %s",
                tool_name,
                exc,
            )
            return {
                "ok": False,
                "fallback": True,
                "reason": str(exc),
                "data": [],
            }

    @staticmethod
    def _parse_response(response: httpx.Response) -> Any:
        content_type = response.headers.get("content-type", "")
        text = response.text.strip()
        is_sse = (
            "text/event-stream" in content_type
            or text.startswith("event:")
            or text.startswith("data:")
        )
        if is_sse:
            # Extract last JSON data line from SSE response
            for line in reversed(text.splitlines()):
                if line.startswith("data:"):
                    raw_json = line[len("data:") :].strip()
                    if raw_json:
                        body = json.loads(raw_json)
                        return body.get("result", body)
            return {"raw": text[:1500]}
        body = response.json()
        return body.get("result", body)

    def search_nearby_marts(self, region: str) -> dict[str, Any]:
        """Search real nearby grocery marts using Naver Local Search via daiso-mcp."""
        query = f"{region.strip()} 마트" if region.strip() else "마트"
        return self._call_mcp_tool(
            "search_places",
            {
                "service": "naver",
                "query": query,
                "pageSize": 5,
            },
        )

    def search_convenience_store_products(
        self,
        ingredient: str,
        service: str = "gs25",
    ) -> dict[str, Any]:
        """Search convenience store product prices (gs25, cu, seveneleven, emart24)."""
        return self._call_mcp_tool(
            "search_products",
            {
                "service": service,
                "query": ingredient.strip(),
                "pageSize": 3,
            },
        )
