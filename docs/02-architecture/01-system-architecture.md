# 01. 전체 시스템 아키텍처 (System Architecture)

> **상태**: 초안 (Draft)  
> **최종 수정일**: 2026-12-14  
> **관련 문서**: [OCI Always Free 및 무료 DB 인프라 설계](./02-oci-always-free-infra.md), [DB ERD 및 호환성 설계](./03-database-erd.md), [API 명세](./04-api-spec.md)

---

## 1. 시스템 구성도

```mermaid
flowchart TB
    subgraph Client["Android App (Kotlin / Jetpack Compose)"]
        UI["Compose UI\n(보관장소 트리 / 품목 / 이력)"]
        VM["ViewModel & UseCases\n(MVVM / Clean Architecture)"]
        ROOM["Room Local DB\n(오프라인 캐시 & 알림 기준 데이터)"]
        WM["WorkManager\n(주기적 유통기한 체크 & 로컬 알림)"]
        NET["Retrofit + OkHttp\n(JWT Interceptor / Authenticator)"]
        UI --> VM
        VM --> ROOM
        VM --> NET
        WM --> ROOM
        WM --> NET
    end

    subgraph WebProto["1단계: Web Prototype (기능 실험용)"]
        WEB["경량 웹 프론트엔드\n(보관장소 트리·재고·초대 API 검증)"]
    end

    subgraph OAuth["외부 인증 제공자"]
        GOOGLE["Google OAuth"]
        KAKAO["Kakao OAuth"]
    end

    subgraph OCI["OCI Compute VM (Always Free)"]
        PROXY["Caddy / Nginx\n(HTTPS / Reverse Proxy)"]
        API["Rust API Server (fridge-server)\nAxum 0.8 + tokio\n(Router -> Service -> DB)"]
        DB_ADAPTER["SQLx 0.9 DB 계층\n(DB_PROVIDER: postgres / supabase / sqlite)"]
        WORKER["Python AI 워커 (ai-worker, 선택)\nFastAPI + LangGraph/DeepAgents\n(Compose 프로필 py-ai, 내부 :8100)"]
        PROXY --> API
        API --> DB_ADAPTER
        API -.->|"deepagents 위임 (X-Worker-Token)\n장애 시 fast 폴백"| WORKER
    end

    subgraph LLM["외부 LLM API"]
        OPENAI["OpenAI"]
        GEMINI["Google Gemini"]
    end

    subgraph DB_OPTIONS["DB (환경 설정으로 교체)"]
        PG[("운영: PostgreSQL 16\n(VM 내 Docker local-db 프로필)")]
        SUPA[("대안: Supabase PostgreSQL\n(Free Tier / Pooler)")]
        LOCAL_DB[("개발/테스트: SQLite")]
    end

    UI -.->|소셜 SDK 로그인| OAuth
    NET -->|HTTPS REST API + JWT| PROXY
    WEB -->|REST API + JWT| PROXY
    API -.->|토큰 검증| OAuth
    DB_ADAPTER -->|운영 연결| PG
    DB_ADAPTER -.->|선택 연결| SUPA
    DB_ADAPTER -.->|개발/테스트| LOCAL_DB
    API -->|fast 파이프라인| LLM
    WORKER -->|deepagents 파이프라인| LLM
```

---

## 2. 계층별 책임 분리 및 DB 추상화 원칙

### 2.1 Android 클라이언트 (Kotlin)
- **Presentation Layer**: Jetpack Compose 기반 단방향 데이터 흐름(UDF), UI State 관리
- **Domain Layer**: 비즈니스 모델 및 유스케이스(트리 경로 계산, D-Day 계산, 재고 검증)
- **Data Layer**:
  - `RemoteDataSource`: Retrofit 기반 백엔드 REST API 통신, OkHttp `Interceptor`로 Access Token 주입 및 `Authenticator`로 Refresh Token 자동 갱신
  - `LocalDataSource`: Room DB를 활용한 보관 장소/품목 캐싱(빠른 초기 로딩 및 오프라인 조회 지원)
    - **스키마 보존 (Phase 55)**: Room DB(현재 v6)는 스키마를 `android/app/schemas/`에 JSON으로 내보내 저장소에 보관합니다. 스키마 기록이 없는 v1–v5에서 올라올 때만 캐시를 지우고 다시 만들며(`fallbackToDestructiveMigrationFrom(1..5)`), v6부터는 서버에 아직 보내지 못한 장보기 체크(`shopping_items.pendingPurchased`)가 들어 있으므로 다음 버전으로 올릴 때 반드시 `Migration`을 작성합니다(없으면 앱 실행·`MigrationTestHelper` 테스트에서 실패).
- **Background Layer**: `WorkManager`가 하루 1~2회 백그라운드에서 서버 최신 품목 동기화(가능 시) 후 Room 데이터 기준으로 임박/만료 품목을 판별하여 Android 로컬 알림 발송

### 2.2 백엔드 API 서버 (Rust Axum + SQLx) — DB 벤더 중립 설계
Phase 25(2026-12-09)부터 백엔드는 Rust 크레이트 `fridge-server`(`server/`)입니다. 기존 FastAPI 서버와 **동일한 REST 계약**(`/api/v1/...` 경로·JSON 필드·에러 코드·상태 코드)과 환경 변수를 유지하므로 Android 앱은 변경하지 않았습니다. FastAPI 코드는 `legacy/fastapi-server/`에 참조·롤백용으로 보존하며 API 서버로는 배포하지 않습니다. 단, Phase 26부터 같은 코드베이스의 `app/worker.py`가 **Python AI 워커**(2.3절)로 선택 배포됩니다.

- **Router Layer (`src/routes/`)**: Axum 라우터, `serde` 기반 요청 검증(실패 시 `422` `{"detail": [...]}`), JWT 인증 및 가구 소속 권한(Authorization) 검증. 공통 미들웨어로 Request-ID, Gzip, CORS, 요청 크기 제한, 레이트리밋(`FORWARDED_ALLOW_IPS` 신뢰 프록시 대역 기준 클라이언트 IP)을 적용합니다.
- **Service Layer (`src/services/`, `src/ai/`)**: 보관 장소 트리·활동 로그·미디어·진단 리포트·AI 메뉴 추천(fast 파이프라인, Phase 24 쿼터·라우팅) 등 도메인 로직.
- **DB Layer (`src/db/`, SQLx 0.9)**:
  - **PostgreSQL**(운영: VM 내 Docker `local-db` 프로필 / 대안: Supabase)과 **SQLite**(개발·테스트)를 단일 코드베이스로 지원하며, 양쪽에서 동작하는 표준 SQL만 사용합니다(보관 장소 트리는 가구 단위 전체 노드 조회 후 메모리에서 조립).
  - `DB_PROVIDER`, `DATABASE_URL`에 따라 커넥션 풀을 생성합니다. SQLAlchemy 형식 URL(`postgresql+psycopg://`, `sqlite:///./x.db`)도 그대로 받으며, `SUPABASE_USE_TRANSACTION_POOLER=true`이면 Prepared Statement 캐시를 끕니다.
  - **Oracle ADB는 지원하지 않습니다**(`DB_PROVIDER=oracle`이면 기동 실패).
  - 마이그레이션은 `server/migrations/{postgres,sqlite}/NNNN_*.sql`을 기존 Alembic `alembic_version` 테이블과 호환되는 실행기로 기동 시 자동 적용합니다.
- **배포 형태**: CI에서 빌드한 멀티스테이지 Docker 이미지(`debian:trixie-slim` 런타임, 비루트 `appuser`)를 `compose.prod.yml`로 Caddy와 함께 실행합니다. 상세: [백엔드 개발·배포 가이드](../04-guides/01-backend-setup.md).

### 2.3 Python AI 워커 (Phase 26, 선택 구성)
Rust로 포팅하지 않은 `LangGraph` + `DeepAgents` 파이프라인(`AI_MENU_PIPELINE=deepagents`)만 Python 워커(`legacy/fastapi-server/app/worker.py`, `Dockerfile.worker`)가 실행합니다. 계약 단일 기준: [AI 메뉴 추천 명세 2.6절](../03-features/05-ai-menu-recommendation.md).

- **역할 경계**: Rust API가 유일한 공개 진입점으로 인증·일일 한도·쿼터 예약·`ai_usage_logs` 기록·결과 검증을 담당합니다. 워커는 DB·JWT 없이 LLM 호출만 수행하는 **무상태 내부 서비스**이며, 사용량 엔트리를 응답으로 돌려주면 Rust가 기록합니다.
- **통신**: Compose 내부 네트워크에서 `POST {PY_AI_WORKER_URL}/internal/v1/menu-agent/deepagents`(헤더 `X-Worker-Token`), 헬스체크 `GET /healthz`. 호스트·외부로 포트를 공개하지 않으며 Caddy도 워커로 프록시하지 않습니다.
- **선택 기동·폴백**: `compose.prod.yml`의 `ai-worker` 서비스는 프로필 `py-ai`로 기본 비활성입니다. `api`는 워커에 의존(`depends_on`)하지 않으며, 워커 미설정(`PY_AI_WORKER_URL` 빈 값)·연결 실패·타임아웃·`5xx` 시 `fast` 파이프라인으로 폴백합니다.
- **자원**: `mem_limit: 384m`(1GB VM 메모리 예산 — [인프라 설계 5절](./02-oci-always-free-infra.md) 참조).

---

## 3. 핵심 데이터 흐름

### 3.1 소셜 로그인 및 JWT 발급
1. Android 앱에서 Google 또는 Kakao SDK를 통해 소셜 토큰(ID Token / Access Token) 획득
2. 앱이 백엔드 `POST /api/v1/auth/social/{provider}`로 토큰 전송
3. 백엔드가 Google/Kakao 검증 엔드포인트(또는 JWKS)로 토큰 유효성 확인 후 사용자 조회/생성
4. 백엔드가 자체 JWT `access_token`(단기) 및 `refresh_token`(장기, DB 해시 저장) 발급

### 3.2 재고 변경 및 가족 공유
1. 가족 구성원 A가 품목 등록·수정·소비·폐기 API 호출
2. 백엔드가 단일 DB 트랜잭션 내에서 `items` 테이블 갱신 + `activity_logs` 변경 이력 저장
3. 가족 구성원 B가 앱 실행 또는 새로고침 시 최신 재고와 변경 이력을 조회하고 Room 캐시 갱신

### 3.3 유통기한 로컬 알림
1. Android `WorkManager`의 `PeriodicWorkRequest`가 지정 시간(예: 매일 오전 9시)에 실행
2. 네트워크 연결 시 `GET /api/v1/households/{id}/items/expiring` 호출하여 Room 갱신 (오프라인 시 기존 Room 캐시 사용)
3. 사용자 알림 설정(예: D-3, D-1, 당일)에 해당하는 품목이 있으면 Android `NotificationManager`로 요약 알림 표시

---

## 변경 이력

| 날짜 | 변경 내용 | 주요 파일 |
|---|---|---|
| 2026-12-14 | **Phase 55 Room 스키마 보존 반영** — 2.1절 `LocalDataSource`에 스키마 내보내기·파괴적 마이그레이션 범위(v1–v5만)·v6 이후 `Migration` 필수 규칙 추가 | `android/app/schemas/`, `android/app/src/main/java/com/fridge/manager/core/database/AppDatabase.kt`, `android/app/src/main/java/com/fridge/manager/core/di/AppModule.kt` |
| 2026-12-09 | **Phase 26 Python AI 워커 반영** — 구성도에 `ai-worker`(프로필 `py-ai`, 내부 `:8100`)·외부 LLM API 추가, 2.3절 신설(Rust ↔ 워커 역할 경계·내부 통신·선택 기동·`fast` 폴백·`mem_limit`), 2.2절 `legacy/fastapi-server/` 설명 갱신 | `server/compose.prod.yml`, `legacy/fastapi-server/app/worker.py`, `docs/02-architecture/01-system-architecture.md` |
| 2026-12-09 | **Phase 25 백엔드 Rust 전환 반영** — 구성도의 API 서버를 Rust(Axum 0.8 + SQLx 0.9) `fridge-server`로, DB 옵션을 PostgreSQL(운영/Supabase) + SQLite(개발·테스트)로 갱신(Oracle ADB 제거), 2.2절 백엔드 계층 구조 재작성, `legacy/fastapi-server/` 보존 명시 | `server/`, `legacy/fastapi-server/`, `docs/02-architecture/01-system-architecture.md` |
