"""Lightweight Gemini REST client (Phase 24) — httpx only, no Google SDK dependency.

- API key is sent via the `x-goog-api-key` header (never in the URL / logs).
- Google Search Grounding via `tools: [{"google_search": {}}]` (text output only; search and
  JSON-schema output are never combined in one request so fallback models behave the same).
- Structured synthesis via `responseMimeType="application/json"` + `responseSchema`.
- Thinking tokens limited by `thinkingConfig.thinkingBudget`; a 400 rejection retries once
  without the thinking config.
- 429 / 503 / 404 on a model -> next model from `GEMINI_FALLBACK_MODELS` (left to right).
- `usageMetadata` -> input/output(+thoughts)/total tokens; grounded requests -> search_calls=1.
- Phase 87: with a `deadline` (e.g. `AiUsageContext`) every attempt re-checks the deadline
  (raising its deadline exception) and uses `min(timeout_seconds, remaining - buffer)`.
"""

from __future__ import annotations

import json
import logging
from collections.abc import Callable
from dataclasses import dataclass, field
from typing import Any, Protocol

import httpx
from pydantic import BaseModel

from app.core.config import settings

logger = logging.getLogger(__name__)

GEMINI_API_BASE_URL = "https://generativelanguage.googleapis.com/v1beta"
_FALLBACK_STATUS_CODES = frozenset({404, 429, 503})
_SCHEMA_KEYS = frozenset(
    {
        "type",
        "format",
        "description",
        "nullable",
        "enum",
        "items",
        "properties",
        "required",
        "minItems",
        "maxItems",
        "minimum",
        "maximum",
    }
)


class GeminiError(Exception):
    """Gemini call failure. `status_code` is the last HTTP status (None for network errors)."""

    def __init__(
        self,
        message: str,
        *,
        status_code: int | None = None,
        quota_exhausted: bool = False,
    ) -> None:
        super().__init__(message)
        self.status_code = status_code
        self.quota_exhausted = quota_exhausted


@dataclass
class GeminiResult:
    text: str
    model_name: str
    input_tokens: int = 0
    output_tokens: int = 0
    total_tokens: int = 0
    search_calls: int = 0
    web_search_queries: list[str] = field(default_factory=list)
    grounding_urls: list[str] = field(default_factory=list)
    has_usage: bool = False

    def parse_json(self) -> Any:
        return json.loads(_strip_code_fence(self.text))


UsageCallback = Callable[[GeminiResult], None]


class DeadlineBudget(Protocol):
    """Phase 87: per-request deadline (implemented by `AiUsageContext`).

    `call_timeout` raises the deadline exception once the deadline has passed, otherwise
    returns the HTTP timeout for one call (`configured` when no deadline is set)."""

    def call_timeout(self, configured: float, where: str) -> float: ...


def _strip_code_fence(text: str) -> str:
    cleaned = text.strip()
    if cleaned.startswith("```"):
        cleaned = cleaned.split("\n", 1)[1] if "\n" in cleaned else ""
        if cleaned.rstrip().endswith("```"):
            cleaned = cleaned.rstrip()[:-3]
    return cleaned.strip()


def to_gemini_schema(model: type[BaseModel] | dict[str, Any]) -> dict[str, Any]:
    """Convert a Pydantic JSON schema into Gemini's OpenAPI-subset `responseSchema`.

    Inlines `$ref`/`$defs`, turns `anyOf[X, null]` into `X` + `nullable`, upper-cases types
    and drops keywords Gemini does not accept (title, default, pattern, maxLength ...).
    """
    raw = model.model_json_schema() if isinstance(model, type) else model
    defs: dict[str, Any] = raw.get("$defs", {})

    def convert(node: Any) -> Any:
        if not isinstance(node, dict):
            return node
        if "$ref" in node:
            ref_name = node["$ref"].rsplit("/", 1)[-1]
            return convert(defs.get(ref_name, {}))
        if "anyOf" in node:
            options = [o for o in node["anyOf"] if o.get("type") != "null"]
            nullable = len(options) != len(node["anyOf"])
            base = convert(options[0]) if options else {"type": "STRING"}
            if nullable:
                base = {**base, "nullable": True}
            if "description" in node:
                base["description"] = node["description"]
            return base
        out: dict[str, Any] = {}
        for key, value in node.items():
            if key not in _SCHEMA_KEYS:
                continue
            if key == "type":
                out[key] = str(value).upper()
            elif key == "properties":
                out[key] = {name: convert(sub) for name, sub in value.items()}
            elif key == "items":
                out[key] = convert(value)
            else:
                out[key] = value
        if "properties" in out and "type" not in out:
            out["type"] = "OBJECT"
        return out

    return convert(raw)


def _extract_text(payload: dict[str, Any]) -> str:
    texts: list[str] = []
    for candidate in payload.get("candidates") or []:
        content = candidate.get("content") or {}
        for part in content.get("parts") or []:
            if isinstance(part, dict) and isinstance(part.get("text"), str):
                if part.get("thought"):
                    continue
                texts.append(part["text"])
        if texts:
            break
    return "".join(texts)


def _extract_grounding(payload: dict[str, Any]) -> tuple[list[str], list[str]]:
    # Phase 268: 출처 제목(`web.title`)은 읽지 않는다 — 페이지가 정하는 글이라 링크를 받아들이는
    # 호스트를 정하는 데 쓸 수 없다(`menu_links.trusted_hosts` 는 출처 주소의 호스트만 본다).
    queries: list[str] = []
    urls: list[str] = []
    for candidate in payload.get("candidates") or []:
        meta = candidate.get("groundingMetadata") or {}
        for q in meta.get("webSearchQueries") or []:
            if isinstance(q, str) and q not in queries:
                queries.append(q)
        for chunk in meta.get("groundingChunks") or []:
            web = chunk.get("web") if isinstance(chunk, dict) else None
            uri = web.get("uri") if isinstance(web, dict) else None
            if isinstance(uri, str) and uri not in urls:
                urls.append(uri)
    return queries, urls


def _int(value: Any) -> int:
    try:
        return max(0, int(value))
    except (TypeError, ValueError):
        return 0


class GeminiClient:
    def __init__(
        self,
        *,
        api_key: str | None = None,
        model: str | None = None,
        fallback_models: list[str] | None = None,
        timeout_seconds: float | None = None,
        thinking_budget: int | None = None,
        max_output_tokens: int | None = None,
        base_url: str = GEMINI_API_BASE_URL,
        http_client: httpx.Client | None = None,
    ) -> None:
        self.api_key = (api_key if api_key is not None else settings.gemini_api_key).strip()
        self.model = (model or settings.gemini_model).strip()
        self.fallback_models = (
            fallback_models
            if fallback_models is not None
            else settings.gemini_fallback_models_list
        )
        self.timeout_seconds = (
            timeout_seconds if timeout_seconds is not None else settings.gemini_timeout_seconds
        )
        self.thinking_budget = (
            thinking_budget if thinking_budget is not None else settings.gemini_thinking_budget
        )
        self.max_output_tokens = (
            max_output_tokens
            if max_output_tokens is not None
            else settings.ai_max_output_tokens_per_call
        )
        self.base_url = base_url.rstrip("/")
        self._http_client = http_client

    @property
    def configured(self) -> bool:
        return bool(self.api_key)

    @property
    def model_chain(self) -> list[str]:
        chain: list[str] = []
        for name in [self.model, *self.fallback_models]:
            cleaned = name.strip()
            if cleaned and cleaned not in chain:
                chain.append(cleaned)
        return chain

    def _post(
        self, model_name: str, body: dict[str, Any], timeout: float | None = None
    ) -> httpx.Response:
        url = f"{self.base_url}/models/{model_name}:generateContent"
        headers = {"x-goog-api-key": self.api_key, "Content-Type": "application/json"}
        effective = self.timeout_seconds if timeout is None else timeout
        if self._http_client is not None:
            return self._http_client.post(url, json=body, headers=headers, timeout=effective)
        return httpx.post(url, json=body, headers=headers, timeout=effective)

    def _build_body(
        self,
        prompt: str,
        *,
        system_instruction: str | None,
        use_search: bool,
        response_schema: dict[str, Any] | None,
        include_thinking: bool,
    ) -> dict[str, Any]:
        generation_config: dict[str, Any] = {"maxOutputTokens": self.max_output_tokens}
        if include_thinking:
            generation_config["thinkingConfig"] = {"thinkingBudget": self.thinking_budget}
        body: dict[str, Any] = {
            "contents": [{"role": "user", "parts": [{"text": prompt}]}],
            "generationConfig": generation_config,
        }
        if system_instruction:
            body["systemInstruction"] = {"parts": [{"text": system_instruction}]}
        if use_search:
            body["tools"] = [{"google_search": {}}]
        elif response_schema is not None:
            generation_config["responseMimeType"] = "application/json"
            generation_config["responseSchema"] = response_schema
        return body

    def generate(
        self,
        prompt: str,
        *,
        system_instruction: str | None = None,
        use_search: bool = False,
        response_schema: dict[str, Any] | None = None,
        on_usage: UsageCallback | None = None,
        deadline: DeadlineBudget | None = None,
    ) -> GeminiResult:
        """Call generateContent with model fallback. `on_usage` fires for every response
        that carries usageMetadata (including ones later rejected as empty).

        With `deadline`, each attempt (thinking retry, fallback model) first re-checks it —
        the deadline exception propagates, it is not turned into `GeminiError` — and the
        HTTP timeout is limited to the remaining budget."""
        if not self.configured:
            raise GeminiError("GEMINI_API_KEY is not configured")
        if use_search and response_schema is not None:
            raise ValueError("Google Search grounding and responseSchema cannot be combined")

        last_error: GeminiError | None = None
        for model_name in self.model_chain:
            include_thinking = True
            for _attempt in range(2):
                body = self._build_body(
                    prompt,
                    system_instruction=system_instruction,
                    use_search=use_search,
                    response_schema=response_schema,
                    include_thinking=include_thinking,
                )
                timeout = (
                    deadline.call_timeout(self.timeout_seconds, "gemini_call")
                    if deadline is not None
                    else self.timeout_seconds
                )
                try:
                    resp = self._post(model_name, body, timeout)
                except httpx.HTTPError as exc:
                    last_error = GeminiError(f"Gemini network error ({type(exc).__name__})")
                    break
                if resp.status_code == 200:
                    return self._handle_success(resp, model_name, use_search, on_usage)
                if resp.status_code == 400 and include_thinking:
                    # Model rejected thinkingConfig -> retry once without it
                    include_thinking = False
                    continue
                last_error = GeminiError(
                    f"Gemini HTTP {resp.status_code} ({model_name})",
                    status_code=resp.status_code,
                    quota_exhausted=resp.status_code == 429,
                )
                break
            if last_error is not None and last_error.status_code in _FALLBACK_STATUS_CODES:
                logger.warning(
                    "Gemini model %s failed (HTTP %s); trying next fallback model",
                    model_name,
                    last_error.status_code,
                )
                continue
            break
        assert last_error is not None
        raise last_error

    def _handle_success(
        self,
        resp: httpx.Response,
        model_name: str,
        use_search: bool,
        on_usage: UsageCallback | None,
    ) -> GeminiResult:
        try:
            payload = resp.json()
        except ValueError as exc:
            raise GeminiError("Gemini returned non-JSON response", status_code=200) from exc
        usage = payload.get("usageMetadata")
        has_usage = isinstance(usage, dict)
        usage = usage if isinstance(usage, dict) else {}
        input_tokens = _int(usage.get("promptTokenCount"))
        output_tokens = _int(usage.get("candidatesTokenCount")) + _int(
            usage.get("thoughtsTokenCount")
        )
        total_tokens = _int(usage.get("totalTokenCount")) or input_tokens + output_tokens
        queries, urls = _extract_grounding(payload)
        result = GeminiResult(
            text=_extract_text(payload),
            model_name=model_name,
            input_tokens=input_tokens,
            output_tokens=output_tokens,
            total_tokens=total_tokens,
            search_calls=1 if use_search else 0,
            web_search_queries=queries,
            grounding_urls=urls,
            has_usage=has_usage,
        )
        if on_usage is not None and has_usage:
            on_usage(result)
        if not result.text.strip():
            raise GeminiError("Gemini returned an empty candidate", status_code=200)
        return result
