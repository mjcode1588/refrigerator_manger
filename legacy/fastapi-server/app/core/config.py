from enum import StrEnum

from pydantic import Field
from pydantic_settings import BaseSettings, SettingsConfigDict

WEAK_JWT_SECRETS = {
    "dev-insecure-secret-change-in-production",
    "change-this-to-a-random-64-byte-hex-secret",
    "secret",
    "changeme",
}


class DbProvider(StrEnum):
    SQLITE = "sqlite"
    POSTGRES = "postgres"
    SUPABASE = "supabase"
    ORACLE = "oracle"


class Settings(BaseSettings):
    model_config = SettingsConfigDict(
        env_file=".env",
        env_file_encoding="utf-8",
        extra="ignore",
    )

    app_name: str = "Refrigerator Manager API"
    app_env: str = "local"
    api_v1_prefix: str = "/api/v1"
    cors_allow_origins: str = "http://localhost:3000,http://localhost:5173"

    # 다중 DB 설정
    db_provider: DbProvider = DbProvider.SQLITE
    database_url: str = "sqlite:///./local_dev.db"
    db_pool_size: int = 5
    db_max_overflow: int = 5
    db_echo: bool = False

    # Supabase Transaction Pooler(6543) 사용 시 prepared statement 비활성화
    supabase_use_transaction_pooler: bool = False

    # Oracle ADB mTLS Wallet 사용 시(선택)
    oracle_wallet_dir: str | None = None
    oracle_wallet_password: str | None = None

    # JWT 설정
    jwt_secret_key: str = "dev-insecure-secret-change-in-production"
    jwt_algorithm: str = "HS256"
    jwt_access_expire_minutes: int = 30
    jwt_refresh_expire_days: int = 30

    # 가족 전용 자체 인증 및 체험 로그인 설정
    allow_dev_login: bool = True
    family_registration_code: str = ""
    max_registered_users: int = 2
    auth_max_failed_attempts: int = 5
    auth_lockout_minutes: int = 15
    auth_refresh_reuse_grace_seconds: int = 0

    # 점검 모드 및 최소/최신 앱 버전
    maintenance_mode: bool = False
    maintenance_message: str | None = None
    min_android_version_code: int = 1
    releases_dir: str = "./releases"
    # 하위 호환용(.env 잔류 허용) — /health 및 비인증 정적 서빙에 노출하지 않음
    apk_download_path: str = "apk"

    # 품목 이미지 스토리지 및 자동 정리 설정 (로컬 /data/media 또는 OCI Object Storage)
    media_storage_dir: str = "./data/media"
    media_public_base_url: str = ""
    media_max_detail_bytes: int = 500 * 1024
    media_max_thumb_bytes: int = 100 * 1024
    media_cleanup_enabled: bool = True
    media_cleanup_retention_days: int = 30
    media_cleanup_interval_hours: int = 24

    # Rate Limiting (IP 기준 슬라이딩 윈도우, 단일 프로세스 메모리)
    rate_limit_enabled: bool = True
    rate_limit_auth_per_minute: int = 20
    rate_limit_join_per_minute: int = 10
    rate_limit_ai_menu_per_minute: int = 5
    rate_limit_media_upload_per_minute: int = 30
    rate_limit_diagnostic_report_per_minute: int = 5
    rate_limit_inbox_per_minute: int = 30
    rate_limit_release_download_per_minute: int = 10

    # 원격 진단 리포트 보관·용량 정책, 인박스 키, 운영자 계정 목록
    diagnostic_report_retention_days: int = 14
    diagnostic_report_max_chars: int = 32_768
    inbox_read_key: str = ""
    inbox_admin_usernames: str = ""

    # AI 오늘의 메뉴 추천 (OpenAI + LangGraph + DeepAgents)
    openai_api_key: str = ""
    openai_model: str = "gpt-6-luna"
    openai_fallback_models: str = "gpt-4.1-mini,gpt-4o-mini"
    ai_menu_mode: str = "live"  # "live" | "stub"
    # Phase 268: 이 서버(워커 포함)에서는 두 값이 같은 경로다(LangGraph 그래프). Rust 서버에서만
    # `deepagents` 가 "워커에 맡긴다"는 뜻이다.
    ai_menu_pipeline: str = "fast"  # "fast" | "deepagents"
    ai_menu_timeout_seconds: int = 75
    ai_menu_recursion_limit: int = 15
    ai_menu_daily_limit_per_household: int = 1
    ai_menu_max_inventory_items: int = 30

    # Phase 23: 유튜브 레시피 영상 검증(oEmbed, 키 불필요) 및 선택적 YouTube Data API v3 보강
    ai_menu_youtube_verify_enabled: bool = True
    youtube_api_key: str = ""
    youtube_timeout_seconds: float = 3.0

    # Phase 24: 멀티 LLM 티어드 라우팅 & 무료 한도 버킷
    # openai_bulk: 대량 작업 담당 / openai_premium: 상위 모델 최소 사용 (서버 전체 합계 기준)
    openai_bulk_model: str = "gpt-5.6-luna"
    openai_bulk_daily_token_limit: int = 2_000_000
    openai_premium_model: str = "gpt-6-luna"
    openai_premium_daily_token_limit: int = 250_000
    openai_quota_reset_timezone: str = "UTC"
    # gemini_free: httpx REST + Google Search Grounding (추가 SDK 없음)
    gemini_api_key: str = ""
    gemini_model: str = "gemini-3.8-flash"
    gemini_fallback_models: str = "gemini-3.5-flash-lite,gemini-4-hydrogen"
    gemini_daily_token_limit: int = 1_000_000
    gemini_daily_request_limit: int = 20
    gemini_daily_search_limit: int = 20
    gemini_quota_reset_timezone: str = "America/Los_Angeles"
    gemini_timeout_seconds: float = 20.0
    gemini_thinking_budget: int = 0
    # 라우팅·가드
    ai_routing_strategy: str = "auto"  # auto | openai_bulk | gemini_free | balanced_premium
    ai_strict_free_tier_guard: bool = True
    ai_quota_safety_margin_percent: int = 10
    ai_quota_low_percent: int = 80
    # Phase 268: 고른 요리의 링크 찾기는 오늘 남은 검색 수가 이 수 이하면 하지 않는다(남은 검색은
    # 후보 없이 메뉴를 찾아야 하는 요청에 남긴다). 0 이면 검색 한도가 끝날 때까지 한다.
    ai_link_search_reserve: int = 4
    ai_premium_min_remaining_tokens: int = 60_000
    ai_menu_estimated_tokens_per_run: int = 40_000
    ai_max_output_tokens_per_call: int = 4000
    ai_usage_log_retention_days: int = 90
    # Phase 148: 워커 LangGraph 결정 노드 — rules(규칙 표, 비용 0).
    # Phase 268: `model`(애매할 때 결정 모델에 물음)은 지웠다 — 값은 받되 무시한다(규칙 표만 쓴다).
    ai_decision_mode: str = "rules"
    # Phase 257: 응답 형식에 `catalog_title`(후보 가운데 하나를 고르는 칸)을 넣을지. 끄면 그 칸도
    # 프롬프트의 그 규칙 한 줄도 없다(Phase 256 과 같다). 제공자가 형식을 거절할 때 끄는 스위치.
    ai_catalog_choice_enabled: bool = True
    # Phase 267: 쓸 메뉴가 하나만 남았을 때 실제 요리 목록의 후보로 모자란 자리를 채울지
    # (`partial_fill`). 끄면 Phase 252 까지처럼 남은 메뉴만 돌려준다(쓸 메뉴가 하나도 없을 때 대신
    # 만드는 동작은 그대로다). Rust `ai_catalog_partial_fill_enabled` 와 같은 스위치.
    ai_catalog_partial_fill_enabled: bool = True

    # Phase 26: Rust 서버 → Python AI 워커(app.worker) 공유 비밀 (X-Worker-Token)
    py_ai_worker_token: str = ""
    # Phase 87: 워커 동시 실행 상한(넘으면 503 WORKER_BUSY → 서버가 fast 폴백)과 요청 본문 상한
    py_ai_worker_max_concurrency: int = Field(default=1, ge=1, le=16)
    py_ai_worker_max_body_bytes: int = Field(default=2 * 1024 * 1024, ge=1024)

    # Phase 263: 가격 정보를 없앴다 — daiso-mcp 설정(`DAISO_MCP_ENABLED`·`DAISO_MCP_BASE_URL`·
    # `DAISO_MCP_TIMEOUT_SECONDS`)을 지웠다. 환경 변수에 남아 있어도 읽지 않는다.

    @property
    def openai_fallback_models_list(self) -> list[str]:
        return [m.strip() for m in self.openai_fallback_models.split(",") if m.strip()]

    @property
    def gemini_fallback_models_list(self) -> list[str]:
        return [m.strip() for m in self.gemini_fallback_models.split(",") if m.strip()]

    @property
    def inbox_admin_usernames_set(self) -> set[str]:
        return {u.strip().lower() for u in self.inbox_admin_usernames.split(",") if u.strip()}

    @property
    def is_production(self) -> bool:
        return self.app_env.strip().lower() != "local"

    @property
    def cors_origins_list(self) -> list[str]:
        return [o.strip() for o in self.cors_allow_origins.split(",") if o.strip()]

    def validate_production_security(self) -> None:
        """운영 환경(APP_ENV != local)에서 취약한 설정이면 기동을 차단한다 (Fail-Fast)."""
        if not self.is_production:
            return
        problems: list[str] = []
        secret = self.jwt_secret_key
        if (
            secret in WEAK_JWT_SECRETS
            or secret.startswith(("dev-insecure", "change-this"))
            or len(secret) < 32
        ):
            problems.append("JWT_SECRET_KEY가 기본값이거나 너무 짧습니다(32자 이상 필요).")
        if self.allow_dev_login:
            problems.append("운영 환경에서는 ALLOW_DEV_LOGIN=false 여야 합니다.")
        reg_code = self.family_registration_code.strip()
        if reg_code and len(reg_code) < 8:
            problems.append(
                "FAMILY_REGISTRATION_CODE는 8자 이상이어야 합니다(비워두면 신규 가입 비활성화)."
            )
        if problems:
            raise RuntimeError("운영 환경 보안 설정 오류: " + " ".join(problems))


settings = Settings()
