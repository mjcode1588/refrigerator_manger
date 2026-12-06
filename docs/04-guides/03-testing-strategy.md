# 03. 테스팅 전략 및 품질 검증 가이드 (Testing Strategy)

> **상태**: 확정 (Final)  
> **최종 수정일**: 2026-12-06  
> **관련 문서**: [개발 로드맵](../01-planning/02-roadmap.md), [백엔드 개발 가이드](./01-backend-setup.md), [Android 개발 가이드](./02-android-setup.md), [AI 오늘의 메뉴 추천 명세](../03-features/05-ai-menu-recommendation.md)

---

## 1. 테스트 피라미드 및 기본 원칙

무과금(OCI Always Free) 환경과 소규모 개발 리소스를 고려해, **빠르고 비용이 들지 않는 단위·통합 테스트에 80% 이상을 집중**하고, 핵심 흐름만 E2E로 검증합니다.

```mermaid
flowchart TB
    E2E["E2E / 실기기 스모크 테스트 (10%)\nAndroid 실기기 ↔ OCI FastAPI ↔ 선택 DB"]
    INT["통합 테스트 (30%)\nFastAPI TestClient + DB(SQLite/Postgres/Oracle) · Room · WorkManager"]
    UNIT["단위 테스트 (60%)\n도메인/유스케이스(트리·D-Day·권한) · ViewModel · Repository Mock"]
    E2E --- INT --- UNIT
```

### 핵심 원칙
1. **외부 서비스 격리**: Google/Kakao OAuth 서버, 실제 운영 DB(OCI ADB / Supabase)에 의존하지 않고도 로컬에서 전체 테스트 스위트가 100% 통과해야 합니다.
2. **다중 DB 호환성 보장**: 백엔드 테스트는 SQLite(초고속)뿐 아니라 PostgreSQL(Supabase 호환) / Oracle 방언 차이를 검증할 수 있도록 설계합니다.
3. **보안·권한·알림 우선 검증**: 가족 가구 간 데이터 격리, 트리 순환 참조 방지, 오프라인 시 Room 폴백 및 중복 알림 방지를 최우선 테스트 대상으로 삼습니다.

---

## 2. 백엔드 테스팅 (FastAPI + pytest)

### 2.1 테스트 계층 및 도구
| 계층 | 도구 | 대상 | 실행 속도 |
|---|---|---|---|
| **단위 테스트 (Unit)** | `pytest` | D-Day 계산, 초대 코드 생성, 트리 순환 참조 감지, 빈 문자열 정규화 | 매우 빠름 (ms) |
| **API / 통합 테스트 (Integration)** | `pytest` + `httpx.AsyncClient` + SQLAlchemy | 라우터 → 유스케이스 → Repository → DB 트랜잭션, 401/403 권한 체크 | 빠름 (초 단위) |
| **DB 호환성 테스트 (Compatibility)** | `pytest` + Docker PostgreSQL / Oracle Free (선택) | `alembic upgrade head`, `WITH RECURSIVE` CTE, `Numeric`/`DateTime` 매핑 | 선택적/CI |

### 2.2 필수 테스트 시나리오
1. **인증 및 소셜 로그인 (`auth`)**
   - Google/Kakao 토큰 검증 API 호출은 `httpx.MockTransport` 또는 Fake OAuth Client로 대체하여 성공/만료/위조 토큰 케이스 검증
   - Refresh Token Rotation 동작 확인 (재사용 시 폐기된 토큰 거부 검증)
2. **가구 권한 및 데이터 격리 (`households`)**
   - 타 가구의 `location_id`, `item_id` 조회/수정/삭제 시 `403 Forbidden` 반환 확인
   - `MEMBER`가 초대 코드 발급(`POST /invites`)이나 가구명 수정 시 `403 Forbidden` 반환 확인
   - 만료된 초대 코드, 사용 횟수 초과 초대 코드 거부 확인
3. **자유 트리 보관 장소 (`locations`)**
   - 자기 자신 또는 자신의 하위 노드를 `parent_id`로 지정 시 `LOCATION_CYCLE_DETECTED` 에러 검증
   - `DELETE` 전략(`restrict` / `move` / `cascade`)별 하위 장소·품목 처리 및 트랜잭션 롤백 검증
4. **품목 재고 및 변경 이력 (`items` & `activities`)**
   - 등록·수량 수정·부분 소비·전량 소비(`CONSUMED`)·폐기(`DISCARDED`) 시 `activity_logs`가 **동일 트랜잭션 내**에 함께 기록되는지 검증
   - Oracle 빈 문자열(`""`) ↔ PostgreSQL 호환을 위한 공백 필드 `NULL` 정규화 검증

### 2.3 권장 디렉토리 구조 (`server/tests/`)
```text
server/tests/
├── conftest.py                     # 테스트 DB 세션, TestClient, --run-live-ai 옵션/마커 설정
├── test_db_and_health.py           # DB 연결, 헬스체크, 다중 DB 방언 호환성
├── test_auth_and_households.py     # 가족 자체 인증, JWT 발급/갱신, 가구 생성·초대·권한 격리
├── test_locations_and_items.py     # 자유 트리 CRUD, 순환 참조 방지, 품목·사진·변경 이력
├── test_security_hardening.py      # Fail-Fast 검증, 토큰 재사용 감지, Rate Limiting
├── test_shopping_items.py          # 가구 공유 장보기 리스트 CRUD·구매 토글·중복 방지
├── test_menu_recommendations.py    # 메뉴 추천 API(stub 모드) 및 장보기 리스트 연동 E2E
└── ai/                             # LangGraph + DeepAgents AI 파이프라인 전용 다계층 테스트
    ├── conftest.py                 # Fake LLM, Stub Supervisor, 샘플 재고·응답 픽스처
    ├── test_menu_agent_unit.py     # Tier 1: 재고 스냅샷, 지역 해석, URL 정제, 재매칭, daiso-mcp 파싱
    ├── test_langgraph_pipeline.py  # Tier 2: StateGraph 컴파일·노드 전이·structured_response 파싱 분기·예외 처리
    ├── test_deepagents_assembly.py # Tier 2: create_deep_agent 시그니처·StateBackend 격리·서브에이전트/툴 바인딩
    ├── test_deepagents_replay.py   # Tier 3: Fake Tool-Calling LLM 기반 ReAct 루프·툴 폴백·recursion_limit 제어
    └── test_live_ai_smoke.py       # Tier 4 (@pytest.mark.live_ai): 실제 gpt-6-luna + web_search + daiso-mcp 스모크/품질 검증
```

---

### 2.4 AI 파이프라인 (`LangGraph` + `DeepAgents`) 다계층 테스트 구조

기존 `AI_MENU_MODE=stub` 기반 API 테스트만으로는 실제 `_run_live_langgraph_deepagent()` 내부의 `LangGraph` 상태 전이, `DeepAgents` 조립·서브에이전트 위임, 툴 호출, 구조화 출력 파싱이 검증되지 않습니다. 외부 LLM API 비용과 비결정성을 격리하면서도 실동작을 빈틈없이 보장하기 위해 **4계층(Tier 1 ~ Tier 4) 테스트 구조**를 적용합니다.

```mermaid
flowchart TB
    T4["Tier 4: Live AI 스모크 & 품질 평가 (@pytest.mark.live_ai)\n실제 gpt-6-luna + Responses API web_search + daiso-mcp (수동/야간)"]
    T3["Tier 3: 결정론적 Tool-Calling 리플레이 (CI 필수, 무료)\nFake Tool-Calling LLM으로 DeepAgents ReAct 루프·툴 폴백·recursion_limit 검증"]
    T2["Tier 2: LangGraph & DeepAgents 조립·계약 테스트 (CI 필수, 무료)\n실제 StateGraph 컴파일·노드 전이 + create_deep_agent 시그니처·StateBackend 격리·파싱 분기"]
    T1["Tier 1: 순수 단위 테스트 (CI 필수, 무료/ms)\n재고 임박순 정렬·지역 해석·URL 정제·DB 재매칭·daiso-mcp SSE/JSON/타임아웃 폴백"]
    T4 --- T3 --- T2 --- T1
```

#### 테스트 용이성(Testability)을 위한 의존성 주입(DI) 경계
`server/app/services/menu_agent.py`의 `_run_live_langgraph_deepagent()`를 테스트 가능한 조립 단위로 분리합니다(기존 외부 공개 인터페이스 `generate_menu_recommendation`은 유지):
- `build_daiso_tools(daiso_client)` → `lookup_nearby_marts`, `lookup_convenience_store_prices` 툴 생성 및 단위 검증 가능
- `build_menu_supervisor(llm, daiso_client, include_web_search=True)` → `create_deep_agent(...)` 조립 검증 및 `FakeChatModel` 주입 가능
- `build_menu_graph(supervisor)` → `StateGraph(_MenuGraphState)` 컴파일 및 `StubSupervisor` 주입 가능

#### 계층별 검증 매트릭스
| 계층 | 실행 시점 | 외부 호출 | 핵심 검증 항목 |
|---|---|---|---|
| **Tier 1 (단위)** | 매 커밋 / CI | 없음 | `build_inventory_snapshot` 임박순·`None` 후순위 정렬, `resolve_region_label` 우선순위, `sanitize_url` XSS/스킴 차단, `verify_and_match_output` ID·정규화·부분 일치 매칭 및 최저가 합산, `DaisoMcpClient` JSON/SSE 파싱 및 타임아웃·HTTP 오류 폴백 |
| **Tier 2 (그래프·조립)** | 매 커밋 / CI | 없음 | ① 실제 `StateGraph` 컴파일 및 `START → load_inventory → deep_research → verify_and_match → END` 전이 검증<br>② 실제 `create_deep_agent(..., backend=StateBackend(), subagents=[recipe_researcher, price_researcher], response_format=MenuRecommendationAgentOutput)` 호출 시 패키지 버전·시그니처 호환성 및 호스트 파일/셸 도구 미노출 검증<br>③ `supervisor.invoke()` 출력 파싱 4분기(`MenuRecommendationAgentOutput` 인스턴스 / `dict` / `messages[-1].content` JSON 문자열 / Responses API `list[dict]` 멀티파트) 검증<br>④ 경계·장애 처리: `OPENAI_API_KEY` 누락(`503 AI_NOT_CONFIGURED`), `agent_output is None`(`502 AI_EMPTY_RESULT`), 런타임 예외(`502 AI_RECOMMENDATION_FAILED`) |
| **Tier 3 (리플레이)** | 매 커밋 / CI | 없음 | 결정론적 `FakeToolCallingChatModel`을 주입해 DeepAgents 내부에서 `lookup_nearby_marts`·`lookup_convenience_store_prices` 툴 호출 → 결과 수신 → 최종 구조화 응답 반환까지의 전체 루프 검증; `daiso-mcp` 장애(`fallback=True`) 시 루프 지속성 및 `ai_menu_recursion_limit` 초과 시 무한 루프 차단 검증 |
| **Tier 4 (Live 스모크·Eval)** | 수동 / 릴리스 전 / 주간 스케줄 | OpenAI (`gpt-6-luna`) + `daiso-mcp` | `@pytest.mark.live_ai` + `--run-live-ai` 플래그 & `OPENAI_API_KEY` 설정 시에만 실행(기본 `pytest`에서는 자동 skip). 소형 샘플 재고로 1회 실제 호출 후: ① `MenuRecommendationAgentOutput` 스키마 통과 ② 제한 시간(`ai_menu_timeout_seconds`) 내 응답 ③ 임박 재료 `matched_item_id` 1건 이상 매칭 ④ `recipe_url` 유효 `http(s)` URL ⑤ 부족 재료의 `nearby_mart_options` + `online_shopping_options` 동시 채움 ⑥ 한국어 출력 여부 단언 |

#### 실행 명령 규칙
```bash
# 기본 CI / 로컬 실행 (Tier 1 ~ Tier 3 전체 실행, Tier 4 자동 Skip — 비용 0원)
cd server && uv run --extra dev pytest

# AI 파이프라인 계층(Tier 1 ~ Tier 3)만 빠르게 검증
cd server && uv run --extra dev pytest tests/ai

# Tier 4 Live AI 스모크·품질 평가 실행 (실제 OPENAI_API_KEY 필요)
cd server && uv run --extra dev pytest tests/ai/test_live_ai_smoke.py --run-live-ai -v -s
```

---

## 3. Android 앱 테스팅 (Kotlin + Jetpack Compose)

### 3.1 JVM 단위 테스트 (`src/test` — 에뮬레이터 불필요)
- **도구**: `JUnit5` (또는 `JUnit4`), `kotlinx-coroutines-test`, `Turbine`(Flow 검증), `MockK` (또는 Fake Repository)
- **테스트 대상**:
  - **Domain / UseCase**: D-Day 계산(`EXPIRED`, `TODAY`, `EXPIRING_SOON`, `SAFE`, `NONE`), 보관 장소 평면 리스트 → 트리 노드 변환
  - **ViewModel**: 로딩 → 성공 / 에러 UI State 전이, 검색어 및 필터 변경 시 목록 필터링 검증
  - **Network / Auth**: OkHttp `MockWebServer`를 사용해 Access Token 만료(401) 시 `TokenAuthenticator`가 Refresh 후 원요청을 자동 재시도하는지 검증

### 3.2 계측 / 로컬 DB / 백그라운드 테스트 (`src/androidTest`)
- **Room DAO 테스트**: `Room.inMemoryDatabaseBuilder()`로 실제 SQLite 쿼리(임박 품목 필터, 보관 장소별 조회, 트랜잭션 upsert) 검증
- **WorkManager 테스트**: `WorkManagerTestInitHelper` + `TestListenableWorkerBuilder<ExpiryCheckWorker>` 사용
  - 네트워크 성공 시: API 응답으로 Room 갱신 후 알림 발송 확인
  - 오프라인(네트워크 실패) 시: 기존 Room 캐시 기준으로 폴백 알림 발송 확인
  - 중복 방지: 동일 날짜(`last_notified_date == today`) 재실행 시 알림 미발송 확인
- **Compose UI 테스트**: `createComposeRule()`로 핵심 사용자 흐름 검증
  - 보관 장소 트리 펼치기/접기 및 하위 구역 이동
  - 품목 빠른 수량 조절(`-` / `+`) 및 수량 `0` 도달 시 소비 완료 확인 다이얼로그 표시

---

## 4. 개발 → 배포 → 운영 단계별 테스트 프로세스

전체 개발 및 배포 주기는 **로컬 검증 → 배포 → 배포 후 실환경 검증** 순서로 진행합니다.

```mermaid
flowchart LR
    S1["1. 로컬 개발 및 테스트\n(FastAPI pytest + 웹 실험 + Android 단위/에뮬레이터)"] --> S2["2. 서버·앱 배포\n(OCI VM + ADB/Supabase + APK/내부 테스트)"]
    S2 --> S3["3. 배포 후 실환경 테스트\n(HTTPS · 소셜 로그인 · 실기기 알림 · 가족 E2E)"]
```

### 4.1 1단계: 로컬 개발 및 테스트 (배포 전 필수 통과)
1. **백엔드 로컬 검증**:
   - 로컬 SQLite 또는 Docker PostgreSQL 환경에서 `pytest`(단위 + 통합 테스트) 100% 통과
   - `alembic upgrade head` 및 `downgrade` 마이그레이션 왕복 테스트
   - Swagger UI(`/docs`) 및 `ruff` 린트 통과
2. **웹 프론트엔드 기능 실험 (로컬)**:
   - 로컬 FastAPI(`http://localhost:8000`) ↔ 로컬 웹 프론트 연동
   - 가구 생성/초대, 보관 장소 자유 트리 생성·이동·삭제, 품목 등록·소비·폐기 및 변경 이력 왕복 확인
3. **Android 로컬 검증 (Phase 4)**:
   - JVM 단위 테스트(`./gradlew testDebugUnitTest`) 및 Room/WorkManager 계측 테스트 통과
   - 에뮬레이터 ↔ 로컬 FastAPI 연동(또는 개발 서버)으로 주요 화면 흐름 확인

### 4.2 CI 자동화 (GitHub Actions 무료 티어)
Public 저장소 무료(Private 저장소도 월 2,000분 무료) 범위 내에서 PR/Push마다 자동 실행합니다.
- **Backend Job**: Python 3.12 환경에서 `ruff`(린트) + `pytest` 실행
- **Android Build & Release Smoke Gate (`deploy-android-apk.yml`)**:
  1. `testDebugUnitTest` (JVM 단위 테스트 — 동기화 타임아웃·무한 로딩 방지, 인증/네트워크, 도메인 로직)
  2. `assembleRelease` + `apksigner verify` (R8 난독화 및 서명 적용된 실제 배포용 APK 생성)
  3. **Release APK Emulator Smoke Gate (`reactivecircus/android-emulator-runner`)**:
     - 실제 서명된 Release APK를 Android 에뮬레이터에 `adb install -r`로 설치 및 실행(`am start -W`)
     - 앱 프로세스 생존(`pidof`), Logcat `FATAL EXCEPTION` / `ANR` 0건, UI 계층(`uiautomator dump`) 정상 렌더링 검증
     - **실패 시 OCI 배포 단계를 원천 차단**하여 R8 누락·부팅 크래시·무한 로딩 APK의 배포를 방지
  4. **안전 배포 분리**: 일반 `main` push는 프리뷰 버전 파일(`fridge-manager-v*.apk`)만 업로드하며, `v*` 태그 push 또는 `workflow_dispatch(upload_latest=true)`일 때만 가족용 `fridge-manager-latest.apk` 및 `latest.json`을 갱신

### 4.3 2단계: 서버 및 앱 배포
- **백엔드 배포**: OCI Compute VM(Always Free)에 FastAPI + Caddy(HTTPS) 배포 및 선택 DB(Oracle ADB 또는 Supabase) `alembic upgrade head` 적용
- **앱 배포**: Release/Staging 빌드 생성(OCI HTTPS 도메인 `API_BASE_URL` 주입, 서명 키 적용) 후 OCI 정적 호스팅 APK 배포 및 인앱 원클릭 업데이트 제공

### 4.4 3단계: 배포 후 실환경 테스트 (Post-Deployment Smoke Test)
배포 직후 실제 클라우드 및 모바일 기기 환경에서 아래 항목을 반드시 최종 검증합니다. 실기기/에뮬레이터 UI/E2E 검증은 **무선 디버깅 또는 로컬 AVD + Google ARTEMIS**([04-artemis-wireless-testing.md](./04-artemis-wireless-testing.md))를 통해 자동화하여 반복 실행합니다.
1. **인프라/DB 헬스체크**: `GET https://<domain>/api/v1/health` → 선택 DB(Oracle ADB 또는 Supabase) 연결 `200 OK` 및 SSL 인증서 유효성 확인
2. **가족 자체 로그인 & JWT 갱신**: Android 실기기/에뮬레이터에서 로그인 → Access Token 만료 후 Refresh Token 자동 갱신 동작 확인
3. **가족 공동 관리 E2E (ARTEMIS 시나리오)**: 2대 이상의 기기(가족 계정 A·B)에서 초대 코드 참여 후, 기기 A에서 품목 등록/소비 시 기기 B 새로고침 및 변경 이력에 즉시 반영되는지 확인
4. **WorkManager 로컬 알림 실기기 검증**: 실기기 배터리 최적화/알림 권한(`POST_NOTIFICATIONS`) 허용 상태에서 임박 품목 알림 수신 및 알림 탭 시 딥링크 이동 확인
5. **무료 티어 안전 점검**: OCI Budget Alert 정상 설정 여부 및 DB 자동 중지 방지 `cron` 동작 확인

---

## 변경 이력
- **2026-12-06**: CI에 **Release APK 에뮬레이터 스모크 게이트**(실제 서명 Release APK 설치·부팅·Logcat 무크래시·UI 렌더링 검증 후 통과 시에만 배포) 및 `fridge-manager-latest.apk` 승격 분리 정책 반영. (`docs/04-guides/03-testing-strategy.md`)
- **2026-11-30**: 백엔드 테스트 디렉토리 구조를 실제 `server/tests/`에 맞춰 현행화하고, **섹션 2.4 AI 파이프라인(`LangGraph` + `DeepAgents`) 4계층 테스트 구조(Tier 1 단위 · Tier 2 그래프/조립 · Tier 3 Tool-Calling 리플레이 · Tier 4 Live AI 스모크/Eval)** 및 DI 경계·실행 명령 규칙 신설. (`docs/04-guides/03-testing-strategy.md`)
