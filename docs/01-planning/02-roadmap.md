# 02. 개발 로드맵 (Development Roadmap)

> **상태**: 초안 (Draft)  
> **최종 수정일**: 2026-12-22  
> **관련 문서**: [프로젝트 개요](./01-project-overview.md), [OCI Always Free 인프라 설계](../02-architecture/02-oci-always-free-infra.md), [UI/UX 디자인 지침](../04-guides/05-ui-design-guidelines.md)

---

## 1. 전체 마일스톤 개요

```mermaid
flowchart LR
    M0["Phase 0\n설계 문서 확정"] --> M1["Phase 1\nOCI 인프라 & 다중 DB 구축"]
    M1 --> M2["Phase 2\nFastAPI 백엔드 개발"]
    M2 --> M3["Phase 3\n웹 프론트 기능 실험"]
    M3 --> M3_5["Phase 3.5\nUI/UX 디자인 (Stitch MCP)"]
    M3_5 --> M4["Phase 4\nAndroid 앱 개발"]
    M4 --> M4_5["Phase 4.5\n사진 등록·스토리지 연동"]
    M4_5 --> M5["Phase 5\n통합 테스트 & 실사용 배포"]
```

---

## 2. 단계별 세부 계획

### Phase 0: 기획 및 설계 문서 확정
- [x] `docs/` 디렉토리 구조 및 문서 관리 규칙 수립
- [x] 기획·아키텍처·기능 명세 문서 검토 및 `확정 (Final)` 전환
- [x] 기존 저장소 코드(`backend/`, `front/`) 아카이빙 또는 신규 디렉토리 배치 결정 (`server/`, `android/`)

### Phase 1: OCI Always Free 인프라 및 다중 DB 기반 구축
- [x] OCI Always Free 계정 내 VCN(네트워크), Compute VM 프로비저닝 및 무과금 예산 알림(Budget Alert) 설정
- [x] 관리형 DB 선택 및 연결 구성: **OCI Autonomous DB (Always Free)** 또는 **Supabase / VM Docker PostgreSQL**
- [x] SQLAlchemy 2.0 + Alembic 기반 **DB 벤더 중립적(ANSI SQL) 스키마 및 Repository 어댑터** 구현 (`oracle` / `postgresql` 전환 테스트 포함)
- [x] Compute VM 내 FastAPI 헬스체크 엔드포인트 + HTTPS(Reverse Proxy) 동작 검증

### Phase 2: FastAPI 백엔드 핵심 API 개발
- [x] **인증 모듈**: 자체 JWT(Access/Refresh) 발급·갱신 (Phase 5.1에서 가족 전용 자체 인증으로 고도화)
- [x] **가구(Household) 모듈**: 가구 생성, 1회용/만료형 초대 코드 발급·참여, 구성원 목록/권한 관리
- [x] **보관 장소 트리 모듈**: 자기참조 트리 CRUD, 순환 참조 방지 검증, 표준 `WITH RECURSIVE` CTE 기반 하위 노드 일괄 조회
- [x] **품목 및 이력 모듈**: 식재료/완제품 CRUD, 수량 증감, 소비/폐기 처리, 변경 이력 자동 기록, 임박 품목 조회 API
- [x] 백엔드 단위/통합 테스트 작성 (`pytest`) 및 Swagger(OpenAPI) 문서화 (운영 환경은 Phase 11에서 비활성화)

### Phase 3: 웹 프론트엔드 기능 실험 (Web Prototype / API·UX 검증)
Android 네이티브 앱 개발 전에 핵심 도메인 로직과 사용자 흐름을 웹 화면으로 빠르게 실험·검증합니다.
- [x] 경량 웹 클라이언트 구성 (CORS 연동, 로그인/테스트 토큰 발급 및 JWT 세션 관리)
- [x] **핵심 기능 실험 UI**: 가구 생성/초대 참여, 자유 트리 보관 장소 탐색·추가·이동, 품목 등록·수량 조절·소비/폐기, D-Day 임박 목록 및 변경 이력 확인
- [x] 실험 결과를 바탕으로 API 스펙(요청/응답 필드, 에러 코드, UX 불편 사항) 보완 및 확정

### Phase 3.5: UI/UX 디자인 확정 (Google Stitch MCP)
본격적인 네이티브 앱 UI 구현 전, Google Stitch MCP로 디자인 시스템과 핵심 화면 시안을 먼저 생성·확정합니다. ([UI/UX 디자인 지침](../04-guides/05-ui-design-guidelines.md))
- [x] Stitch MCP 프로젝트 생성 및 공통 디자인 시스템(`Fresh Kitchen Material`) 수립
- [x] 핵심 4개 화면 시안 생성 (재고·장소 메인, 인증·가구 온보딩, 품목 등록 바텀시트, 가족·알림)
- [x] 시안 검토 및 세부 문구·레이아웃 보완 후 최종 디자인 확정

### Phase 4: Kotlin Android 앱 개발 (본격 모바일 클라이언트)
확정된 FastAPI 스펙과 **Stitch 확정 디자인 시안**을 기반으로 실사용 모바일 앱을 개발합니다.
- [x] 프로젝트 스캐폴딩 (Kotlin, Jetpack Compose, Hilt, Retrofit/OkHttp, Room, WorkManager)
- [x] **인증 & 가구 온보딩 UI**: Google/Kakao 소셜 로그인(체험 로그인 포함), 가구 생성 또는 초대 코드 입력 화면 (`Fresh Kitchen Material` 반영)
- [x] **보관 장소 탐색기 UI**: 트리 구조(폴더/하위 구역) 탐색, 하위 구역 포함 필터 토글, 보관 장소 추가/삭제
- [x] **품목 관리 UI**: 요약 대시보드, 품목 등록 바텀시트, D-Day 배지 표시, 빠른 수량 조절(+/-), 소비/폐기 액션, 검색/정렬
- [x] **로컬 캐시 & 알림**: Room 캐시 동기화 및 `WorkManager` 기반 유통기한 임박 로컬 알림 스케줄러 구현
- [x] **가족 & 변경 이력 UI**: 초대 코드 발급·복사, 최근 변경 이력 타임라인, 로컬 알림 기준일(D-1/3/5/7)·시간 설정

### Phase 4.5: 품목 사진 등록·상세조회 및 경량 스토리지 연동
서버 스토리지 및 1GB RAM VM 제약을 고려해 **2단계 WebP 압축(상세 1280px / 썸네일 400px)**과 **외부 스토리지(OCI Object Storage) + 상태 기반 TTL 정리**를 적용한 사진 등록 기능을 구현합니다.
- [x] **Stitch MCP 시안 개편**: `새 품목 등록 (바텀시트)` 상단 `사진으로 등록` 섹션(카메라/앨범, 식재료·영수증·바코드 모드, 프리뷰 카드) 반영
- [x] **설계 문서 확정**: 인프라(`02-oci-always-free-infra.md`), ERD(`03-database-erd.md`), API(`04-api-spec.md`), 기능 명세(`02-storage-and-inventory.md`) 업데이트
- [x] **백엔드(`server/`) 구현**: `items` 테이블 `detail_image_key`/`thumb_image_key` Alembic 마이그레이션, `/items/photo-upload-url` Pre-signed URL(또는 `/data/media` 대안) 발급 API, 크기 상한(`500KB`/`100KB`) 검증 및 소비·폐기 후 30일 `detail` 정리 배치 + `pytest` 검증
- [x] **Android(`android/`) 구현**: 카메라/앨범 선택 및 클라이언트 2단계 WebP 압축(`1280px`/`400px`), `새 품목 등록` 바텀시트 사진 등록·프리뷰 UI, 목록 썸네일 및 품목 상세페이지 고해상도 이미지 조회 구현 + 단위/빌드 테스트

### Phase 5: 통합 테스트, 보안 하드닝 및 실사용 배포
- [x] **백엔드 보안 하드닝 (`server/`)**:
  - [x] 운영 환경(`APP_ENV != "local"`) 기동 시 기본/약한 `JWT_SECRET_KEY` 및 `ALLOW_DEV_LOGIN=true` 차단(Fail-Fast 검증)
  - [x] `POST /auth/logout` Refresh Token 소유권(`user_id`) 검증 및 `POST /auth/refresh` 폐기 토큰 재사용 탈취 감지(Reuse Detection)
  - [x] `POST /households/join` 원자적 `used_count` 차감(동시 참여 경합 방지) 및 `/auth/*`·`/households/join` Rate Limiting(`429`) 적용
  - [x] `GET /api/v1/health` 실패 시 DB 내부 예외 문자열(`detail`) 미노출, Uvicorn `--forwarded-allow-ips` 제한 및 Caddy 보안 헤더/요청 크기 상한 적용
- [x] **Android APK 보안 하드닝 (`android/`)**:
  - [x] `network_security_config.xml` 적용(Debug·Release 모두 HTTPS 강제) 및 `allowBackup="false"`(또는 백업 제외 규칙) 적용
  - [x] 로그아웃 시 서버 `/auth/logout` 호출 + `TokenStorage.clear()` + Room DB 초기화 + `ExpiryCheckWorker.cancel()` 일괄 정리
  - [x] `HttpLoggingInterceptor.redactHeader("Authorization")` 마스킹, `proguard-rules.pro` 직렬화/Retrofit 규칙 추가 및 `.gitignore`에 `android/local.properties` 등록
- [x] **GitHub Actions CI/CD (`deploy-server.yml`) 보완**:
  - [x] `uv sync --frozen --extra dev` 및 `uv run --extra dev` 적용으로 `[project.optional-dependencies] dev`(`ruff`, `pytest`) 미설치 오류(`Failed to spawn: ruff`) 해결 및 `ruff check` 린트 통과 확인
- [ ] Android ↔ OCI 백엔드 API(Phase 25부터 Rust) ↔ PostgreSQL 종단간(E2E) 연동 검증 (Oracle ADB는 Phase 25에서 지원 종료) *(앱 네트워크 계층 ↔ 서버 계약은 Phase 39에서 86/86 통과, 실기기 화면 E2E는 남음)*
- [x] 네트워크 오프라인/지연 상황에서의 Room 캐시 폴백 및 에러 처리 검증 *(2026-12-14 Phase 43 — JVM 자동 테스트. 실기기 화면 확인은 Phase 39 항목으로 남음)*
- [x] 무료 티어 리소스 사용량(CPU/RAM/DB 스토리지/트래픽) 및 7일 미사용 자동 중지/일시정지 대응 점검 *(2026-12-10 Phase 37에서 점검 — 결과는 Phase 37 참고)*
- [ ] 가족 구성원 기기 설치(APK 배포 또는 Google Play 내부 테스트 트랙) 및 추후 확장 기능(바코드/AI/레시피 등) 검토

### Phase 5.1: 가족 전용 자체 인증 전환 (카카오 로그인 제거)
부부 2인 전용 앱 목적에 맞게 카카오/구글 소셜 로그인을 제거하고 **아이디·비밀번호 + 가족 등록코드 가입(최대 2명 제한, 가입 완료 시 자동 잠금)** 기반의 백엔드 자체 인증으로 전환합니다.
- [x] **설계 문서 업데이트**: `01-auth-and-household.md`, `04-api-spec.md`, `03-database-erd.md`, `02-roadmap.md`, `docs/README.md` 갱신
- [x] **Stitch MCP 시안 개편**: 로그인 화면(`5355023e5b484c05b05ecc476efc7f15`)에서 소셜 로그인 버튼을 제거하고 `로그인` / `가족 등록` 세그먼트 탭 시안 확정 및 `05-ui-design-guidelines.md` 반영
- [x] **FastAPI 백엔드(`server/`) 구현**: `User` 인증 컬럼 및 Alembic 마이그레이션(`0004_add_user_credentials`), `scrypt` + 상수시간 검증·5회 실패 15분 잠금, `POST /auth/register`·`POST /auth/login` 구현, 소셜 로그인 엔드포인트 제거 및 `ruff`·`pytest` 검증
- [x] **Android(`android/`) 구현**: `ApiService`·`Dtos`·`FridgeRepository`·`MainViewModel`·`AuthOnboardingScreen` 개편(`로그인` / `가족 등록` 탭, 비밀번호 마스킹 토글, 에러 메시지 파싱) 및 `testDebugUnitTest`·`assembleDebug` 검증

### Phase 5.2: Android Release APK 자동 서명 및 OCI 서버·네이버 MYBOX 배포 (GitHub Actions)
가족 기기 배포를 완전 무인 자동화(토큰 만료 없음)하기 위해 GitHub Actions에서 단위 테스트 검증 후 Release 키스토어로 APK를 서명·검증(`apksigner`)하고, 기존 OCI 서버(`myfridges.duckdns.org`)에 SSH/SCP로 배포(Caddy 정적 서빙)하며 네이버 MYBOX Open API(`NAVER_MY_BOX` PAT)는 선택적 미러로 병행합니다.
- [x] **설계·가이드 문서 업데이트**: `docs/04-guides/02-android-setup.md`, `docs/04-guides/01-backend-setup.md`, `docs/01-planning/02-roadmap.md` 갱신 및 `.gitignore` 키스토어(`*.jks`, `*.keystore`, `*.p12`)·`server/releases/` 차단
- [x] **Android 서명·CI 주입 설정 (`android/app/build.gradle.kts`)**: `signingConfigs` Release 서명 구성 및 Gradle 프로퍼티/환경변수/로컬 설정(`API_BASE_URL`, `ANDROID_VERSION_CODE`, `ANDROID_VERSION_NAME`) 주입 지원
- [x] **OCI Caddy 정적 APK 호스팅 구성 (`server/compose.prod.yml`, `server/Caddyfile`, `server/.env.example`)**: `/releases/{$APK_DOWNLOAD_PATH:apk}/*` 경로에서 `fridge-manager-latest.apk`, 버전별 APK, `latest.json`, 모바일 다운로드 페이지(`index.html`) 서빙 (`noindex`, `no-store`)
- [x] **네이버 MYBOX 업로더 구현 (`scripts/upload_to_mybox.py`)**: 2단계 파일 업로드(`POST /v1/drive/files` → `uploadUrl` `multipart/form-data` `Filedata`), 대상 폴더 조회·자동 생성(`GET /v1/drive/resources`, `POST /v1/drive/folders`) 및 `unittest` 단위 테스트 작성
- [x] **GitHub Actions 워크플로우 구축 (`.github/workflows/deploy-android-apk.yml`)**: `scripts/tests` + `testDebugUnitTest` → Release 서명 빌드 → `apksigner verify` 서명 검증 → OCI 서버 SCP/SSH 배포(기본) + GitHub Artifact 백업 + 선택적 네이버 MYBOX 미러 업로드

### Phase 5.3: Android UI 현대화 및 디자인 시스템 정합성 개선 (`ui-skills` 적용)
`ui-skills` (`create-design-md`, `improve-ui`, `baseline-ui`) 기반으로 `android/DESIGN.md`와 실행 계획(`design-plans/`)을 먼저 수립한 뒤, 타이포그래피·토큰·빈 상태·확인 다이얼로그·상단/카드 밀도·모션·고급 벡터 아이콘을 일괄 개선합니다.
- [x] **디자인 시스템 및 개선 계획 수립**: `android/DESIGN.md` 작성·검증(`@google/design.md lint/export`) 및 `design-plans/01~04` 작성
- [x] **Plan 01 — 타이포그래피 스케일 복원 및 토큰 통일**: `Theme.kt` `FreshTypography` M3 스케일 복원(`tnum` 유지), `FreshKitchenShapes`(`16dp`/`12dp`/`999dp`) 통일, `ExpiringBg`(`#FEF3C7`) 정렬 및 그라데이션·하드코딩 색상 제거
- [x] **Plan 02 — 빈 상태 CTA 및 파괴적 액션 확인 다이얼로그**: `InventoryScreen` 빈 상태 단일 CTA(`필터 초기화`/`품목 등록하기`) 추가, 장소 삭제·품목 폐기·로그아웃 확인 `AlertDialog` 적용
- [x] **Plan 03 — 재고 화면 상단 다이어트 및 품목 카드 계층 현대화**: 상단 앱바·가구 스위처 통합, 중복 트리 편집 버튼 제거, `FreshItemCard` 중복 경고 배지·상단 바 정리 및 여백·가독성 개선
- [x] **Plan 04 — 자연스러운 화면 전환, 마이크로 인터랙션 및 고급 벡터 아이콘 통일**: `FreshKitchenMotion`(150~200ms `ease-out`) 기준 적용(인증↔메인 `Crossfade`, 하단 탭·로그인 세그먼트 `AnimatedContent`, `LazyColumn` `animateItem()`, 남은 양 바·칩·접힘 패널 전환) 및 이모지·클립아트 아이콘을 정제된 `Icons.Outlined.*` 벡터 아이콘으로 전면 교체
- [x] **어댑티브 앱 아이콘 및 알림 아이콘 적용**: `mipmap-anydpi-v26` 어댑티브 아이콘(`#00685F` 배경 + 미니멀 냉장고 벡터 + Android 13+ 모노크롬 레이어) 및 `NotificationHelper` 전용 알림 아이콘(`ic_notification_fridge`) 적용

### Phase 6: 가구 공유 장보기 리스트 (중복 구매 방지)
가구 구성원이 장보기 리스트를 공유하고, 이미 누군가 구매한 품목에 취소선·구매자·구매 시각을 표시하여 하단에 유지함으로써 중복 구매를 방지합니다.
- [x] **설계 문서 업데이트**: `04-shopping-list.md` 신설 및 `03-database-erd.md`, `04-api-spec.md`, `02-roadmap.md`, `docs/README.md` 갱신
- [x] **FastAPI 백엔드(`server/`) 구현**: `ShoppingItem` 모델 및 Alembic 마이그레이션(`0005_add_shopping_items`), `/households/{id}/shopping-items` CRUD·구매 토글·완료 비우기 API, `activity_logs` 연동 및 `pytest`·`ruff` 검증
- [x] **Android(`android/`) 구현**: `ApiService`·`Dtos`·`DomainModels`·`FridgeRepository`·`MainViewModel` 장보기 상태 연동, 하단 `장보기` 탭 및 `ShoppingListScreen` (`Fresh Kitchen Material` 준수, 미구매/구매완료 분리, 취소선·구매자 배지, 추가/수정 바텀시트, 완료 비우기 확인 다이얼로그)

### Phase 7: AI 오늘의 메뉴 추천 & 주변 마트·편의점·인터넷 쇼핑 가격 비교
`OPENAI_API_KEY`(`gpt-6-luna`) + `LangGraph` + `DeepAgents` 하이브리드 파이프라인과 경량 `daiso-mcp` 보조 툴을 결합해, 보유 식재료(유통기한 임박 우선) 기반 메뉴·참고 레시피 링크를 추천하고 부족한 재료의 주변 마트·편의점·인터넷 쇼핑 가격을 비교해 장보기 리스트로 바로 연동합니다.
- [x] **설계 문서 업데이트**: `05-ai-menu-recommendation.md` 신설 및 `03-database-erd.md`, `04-api-spec.md`, `02-roadmap.md`, `docs/README.md` 갱신
- [x] **FastAPI 백엔드(`server/`) 구현**: `Household` 위치 컬럼 및 `MenuRecommendation` 모델·Alembic 마이그레이션(`0006`), `daiso_mcp_client`(5초 타임아웃·자동 폴백), `LangGraph + DeepAgents` 지연 임포트 에이전트(`gpt-6-luna`, `StateBackend`), `/menu-recommendations` 생성·조회·장보기 일괄 추가 API 및 `pytest`·`ruff` 검증
- [x] **Android(`android/`) 구현**: `ACCESS_COARSE_LOCATION` 권한 및 `OkHttpClient` 90초 `readTimeout`, 하단 4번째 탭 `오늘의 메뉴` (`TodayMenuScreen`), 가구 동네·선호 마트 설정, 참고 레시피 링크·보유/부족 재료·주변 마트/편의점/온라인 가격 비교 카드 및 장보기 리스트 원클릭 추가 연동 *(CI/로컬 환경에서 Gradle 빌드 최종 검증 필요)*

### Phase 7.1: AI 파이프라인(`LangGraph` + `DeepAgents`) 다계층 테스트 구조 구축
기존 `stub` 모드 중심의 테스트 공백을 해소하고, 실제 `LangGraph` 상태 그래프 및 `DeepAgents` 조립·서브에이전트·툴 호출·응답 파싱·Live 스모크까지 4계층으로 검증하는 테스트 구조를 구축합니다. ([테스팅 전략 가이드](../04-guides/03-testing-strategy.md))
- [x] **설계 문서 업데이트**: `docs/04-guides/03-testing-strategy.md`(4계층 AI 테스트 구조·DI 경계·실행 규칙), `docs/03-features/05-ai-menu-recommendation.md`, `docs/01-planning/02-roadmap.md`, `docs/README.md` 갱신
- [x] **DI 리팩터링 (`server/app/services/menu_agent.py`)**: `build_daiso_tools`, `build_menu_supervisor`, `parse_supervisor_result`, `build_menu_graph` 팩토리 분리로 테스트 시 `FakeChatModel`/`StubSupervisor` 주입 가능하도록 구조화 (외부 인터페이스 및 지연 임포트 유지)
- [x] **Tier 1~3 자동화 테스트 구현 (`server/tests/ai/`)**:
  - [x] `conftest.py` 및 `pyproject.toml`: `--run-live-ai` 옵션·`live_ai` pytest 마커 등록 및 `FakeToolCallingChatModel`·`FakeDaisoMcpClient`·샘플 픽스처 구축
  - [x] `test_menu_agent_unit.py` (Tier 1): 재고 임박순 정렬, 지역 해석 우선순위, URL 정제, DB 재매칭, `DaisoMcpClient` JSON/SSE 파싱 및 폴백
  - [x] `test_langgraph_pipeline.py` & `test_deepagents_assembly.py` (Tier 2): 실제 `StateGraph` 컴파일·노드 전이, `create_deep_agent` + `StateBackend()` 시그니처·격리 검증, `structured_response` 4분기 파싱 및 `503`/`502` 장애 처리
  - [x] `test_deepagents_replay.py` (Tier 3): 결정론적 `FakeToolCallingChatModel` 기반 ReAct 툴 호출 루프, `daiso-mcp` 실패 폴백 지속성 및 `ai_menu_recursion_limit` 초과 제어 검증
- [x] **Tier 4 Live AI 스모크·품질 평가 테스트 구현 (`server/tests/ai/test_live_ai_smoke.py`)**: `@pytest.mark.live_ai`로 격리된 실제 `gpt-6-luna` + `web_search` + `daiso-mcp` 호출 및 구조·임박 재료 매칭·URL·가격 비교·한국어 출력 단언 검증 + `ruff`·`pytest`(48 passed, 1 skipped) 전체 통과 확인

### Phase 8: 앱 내 카테고리·냉장고 이름·품목·보관장소 통합 설정 및 수정
앱에서 가구(냉장고) 이름, 내 닉네임, 가구별 커스텀 카테고리, 품목 상세 정보, 그리고 보관 장소(추가·이름/유형/아이콘 수정·상위 이동·정렬·삭제 전략)를 직접 설정·수정할 수 있도록 백엔드·Android를 확장합니다.
- [x] **설계 문서 업데이트**: `02-storage-and-inventory.md`, `03-database-erd.md`, `04-api-spec.md`, `02-roadmap.md` 갱신
- [x] **UI/UX 시안 확정 (Stitch MCP)**: 설정 탭(냉장고 이름·닉네임·카테고리 관리·보관 장소 설정) 및 보관 장소/카테고리/품목 편집 바텀시트 시안 확정 — `전체` 탭(`4b72cc33aa35453c98c58be0d4abd9ab`), `카테고리 관리` 시트(`52d68935cadc4c4188e6037e9ff5a04b`), `보관 장소 설정` 시트(`36bb9db678124b08af990c3cddffe9ba`) *(2026-12-14 구현 후 시안 생성·대조, 앱과의 차이는 `05-ui-design-guidelines.md` 2.1절)*
- [x] **FastAPI 백엔드(`server/`) 구현**:
  - [x] `HouseholdCategory` 모델 및 Alembic 마이그레이션(`0007_add_household_categories`), 신규/기존 가구 기본 7종 자동 시드
  - [x] `/households/{id}/categories` CRUD API(`GET`/`POST`/`PATCH`/`DELETE`, 삭제 시 `move_to_code` 일괄 이관 및 마지막 1개 보호)
  - [x] `items`·`shopping_items` 스키마의 고정 `ItemCategory` Enum 제약을 가구별 `household_categories.code` 동적 검증으로 전환 + `pytest`·`ruff` 검증
- [x] **Android(`android/`) 구현**:
  - [x] `ApiService`·`Dtos`·`DomainModels`·`FridgeRepository`·`MainViewModel` 확장 (`PATCH /households/{id}`, `PATCH /users/me`, `PATCH /locations/{id}`, `DELETE /locations/{id}?strategy=...&move_to_location_id=...`, `/categories` CRUD)
  - [x] **냉장고(가구) 이름 & 내 닉네임 수정 UI**: `가족·알림 설정` 상단 프로필 카드 및 `재고·장소` 상단 가구 드롭다운에 이름 편집 다이얼로그 연동
  - [x] **카테고리 관리 UI & 전역 동적 반영**: `가족·알림 설정` 내 `카테고리 관리` 시트(이름·아이콘·색상 수정, 추가, 순서 변경, 이관 삭제) 구현 및 `InventoryScreen`·`ShoppingListScreen` 하드코딩 카테고리 목록 동적 교체
  - [x] **품목 상세 정보 수정 UI**: `식재료 상세정보 바텀시트`에 `수정` 액션 추가(품목명·카테고리·보관 장소·수량/단위·유통기한·메모 편집)
  - [x] **보관 장소 통합 설정 UI**: `재고·장소` 트리 관리 시트 및 `가족·알림 설정` `보관 장소 설정` 카드에서 추가(유형·아이콘·상위 장소), 수정(이름·유형·아이콘·상위 이동·정렬), 삭제 전략(`restrict`/`move`/`cascade`) 선택 구현 + `testDebugUnitTest`·`assembleDebug` 검증

### Phase 9: 요청 추적(`X-Request-ID`) 및 인앱 오류 진단 로그 (AI·네트워크 디버깅 고도화)
실기기(Release APK) 사용 중 AI 메뉴 추천이나 API 호출 실패 시 Timeout·HTTP 오류·파싱 오류·서버 내부 단계 중 어디서 문제가 발생했는지 즉시 파악하고 복사·공유할 수 있도록 서버·앱 진단 체계를 구축합니다.
- [x] **설계 문서 업데이트**: `04-api-spec.md`(`X-Request-ID` 및 `error.request_id`/`details` 규격), `02-roadmap.md` Phase 9 등록
- [x] **FastAPI 백엔드(`server/`) 구현**:
  - [x] `X-Request-ID` 요청 추적 미들웨어 및 모든 에러 응답(`AppError`, `500`)에 `request_id` 포함
  - [x] `menu_agent.py` 예외 세분화(`AI_TIMEOUT`, `AI_AUTH_ERROR`, `AI_MODEL_ERROR`, `AI_RATE_LIMITED`, `AI_RECURSION_LIMIT`, `AI_RECOMMENDATION_FAILED`), 실패 단계(`stage`)·소요 시간(`elapsed_ms`)·민감정보 마스킹 힌트 반환 + `pytest`·`ruff` 검증
- [x] **Android(`android/`) 구현**:
  - [x] `DiagnosticLogStore` (최근 50건 인메모리 링 버퍼) 및 `DiagnosticInterceptor` (HTTP 4xx/5xx, Timeout, 네트워크 오류, 소요 시간, `X-Request-ID` 자동 기록, 민감 헤더 제외) + OkHttp `readTimeout` 150초 확대
  - [x] `TodayMenuScreen` AI 오류 진단 카드(원인 배지·소요 시간·서버 코드·`request_id`·힌트·1탭 복사·재시도) 및 `FamilyAndSettingsScreen` `진단 · 오류 로그` 바텀시트(전체 복사·초기화) 구현 + `testDebugUnitTest`·`assembleDebug` 검증

### Phase 10: AI 메뉴 추천 안정화 (비동기 폴링 + 고속 자동 폴백 + 서버 상태 점검)
실사용 모바일 환경에서 AI 메뉴 추천이 타임아웃·네트워크 끊김·모델 미지원·DeepAgents 루프 초과로 실패하는 문제를 근본 해결하기 위해 비동기 작업 폴링, 고속 구조화 파이프라인 + 자동 모델 폴백, AI 서버 상태 점검 API를 구축합니다.
- [x] **설계 문서 업데이트**: `04-api-spec.md`(`GET /menu-recommendations/status`, `POST ?async_mode=true`, 작업 상태 필드), `02-roadmap.md` Phase 10 등록
- [x] **FastAPI 백엔드(`server/`) 구현**:
  - [x] `MenuRecommendation` 작업 상태 컬럼(`status`, `progress_stage`, `error_code`, `error_message`) 및 Alembic 마이그레이션(`0008_add_menu_job_status`)
  - [x] 고속 구조화 파이프라인(`AI_MENU_PIPELINE=fast` 기본) + `OPENAI_FALLBACK_MODELS`(`gpt-4.1-mini,gpt-4o-mini`) 자동 모델·툴 폴백 구현 (기존 `deepagents` 모드 유지)
  - [x] `POST /menu-recommendations?async_mode=true` 백그라운드 실행 + `GET /menu-recommendations/{id}` 상태 조회 + `GET /menu-recommendations/status` AI 서버 상태 점검 API + `pytest`·`ruff` 검증
- [x] **Android(`android/`) 구현**:
  - [x] `ApiService`·`Dtos`·`DomainModels`·`FridgeRepository`·`MainViewModel` 비동기 생성 요청 + 2초 주기 폴링(일시 네트워크 끊김 허용) 및 `aiMenuStatus` 상태 조회 연동
  - [x] `TodayMenuScreen` AI 서버 상태 배지(API 키 설정 여부·활성 모델·모드 표시) 및 실시간 진행 단계(`progress_stage`) 표시 + `testDebugUnitTest`·`assembleDebug` 검증

### Phase 11: 보안 강화 패스 2 (미디어 인가 · 토큰 암호화 · Rate Limit · CI/CD 하드닝)
전체 코드베이스 보안 점검 결과 도출된 High/Medium/Low 항목을 일괄 개선합니다.
- [x] **FastAPI 백엔드(`server/`) 보안 강화**:
  - [x] `GET/PUT /api/v1/media/*` 인증(`get_current_user`) + 가구 소속(`get_household_membership`) 인가 강제, 정규 미디어 키 검증, WebP 매직 바이트(`RIFF....WEBP`) 검증, `Cache-Control: private` 헤더 적용
  - [x] `shopping_items.py` `AppError` 인자 순서 수정(누락/타 가구 품목 시 500 → 404 정상 반환)
  - [x] `RateLimiter` 만료 키 자동 정리(메모리 상한 보호) 및 미디어 업로드 Rate Limit(`limit_media_upload`) 적용 + `pytest`·`ruff` 검증
- [x] **Android(`android/`) 보안 강화**:
  - [x] `TokenCipher`(Android Keystore AES-256-GCM) 도입 및 `TokenStorage` JWT 암호화 저장(기존 평문 토큰 무중단 호환)
  - [x] `TokenAuthenticator` `synchronized` + Double-Checked Locking 적용으로 동시 401 시 Refresh Token 중복 갱신 경합 방지
  - [x] `MainActivity` `LocalOkHttpClient` 제공 및 `RemoteWebpImage` 인증된 `OkHttpClient` 경유 이미지 로딩 전환 + `testDebugUnitTest`·`assembleDebug` 검증
- [x] **CI/CD(`.github/workflows/`) 보안 강화**:
  - [x] `deploy-server.yml`·`deploy-android-apk.yml` 최소 권한(`permissions: contents: read`), 선택적 `OCI_SSH_KNOWN_HOSTS` 호스트 키 고정 지원, `deploy-server.yml` SSH 임시 키 정리 스텝(`if: always()`) 추가
  - [x] 운영 환경(`APP_ENV != local`)에서 `/docs`, `/redoc`, `/api/v1/openapi.json` 비활성화

### Phase 12: 운영 편의 · 유지보수 고도화 (인앱 업데이트 · 자동 정리 · 일일 백업)
실사용 배포 이후 유지보수와 앱 업데이트를 자동화합니다.
- [x] **인앱 새 버전 업데이트 안내 (`server/` + `android/`)**:
  - [x] `compose.prod.yml` `./releases:/app/releases:ro` 마운트 및 `GET /api/v1/health`에 `latest_android_version_code`·`latest_android_version_name`·`android_download_url` 포함
  - [x] Android `HealthResponseDto`·`AppUpdateInfo`·`FridgeRepository.checkAppUpdate()`·`MainViewModel.appUpdateInfo` 및 `MainActivity` 원클릭 다운로드 업데이트 다이얼로그(선택/필수 분기) 구현
- [x] **만료 사진 자동 정리 & 일일 DB 백업**:
  - [x] FastAPI `lifespan` 백그라운드 태스크로 소비·폐기 30일 경과 상세 이미지 주기적 자동 정리(`cleanup_expired_detail_images`)
  - [x] OCI VM cron용 일일 DB 자동 백업·14일 로테이션 스크립트(`scripts/backup_db.sh`) 작성
- [x] **로드맵 문서 최신화**: 완료된 Phase 0~3 항목 상태 동기화 및 Phase 12 등록

### Phase 13: UI 전면 개편 (Minimal Modern White — 토스/당근 스타일)
기존 다크 틸/박스형 레이아웃을 전면 개편하여 여백·타이포그래피·보더리스 화이트 카드 중심의 미니멀 모던 화이트 디자인 시스템을 전 화면에 적용합니다.
- [x] **디자인 토큰 전면 개편 (`Theme.kt`, `CategoryVisuals.kt`)**:
  - [x] 쿨 뉴트럴 캔버스(`#F2F4F6`) + 순백 카드(`#FFFFFF`) + 딥 차콜 타이포(`#191F28` / `#4E5968` / `#8B95A1`) + 절제된 모던 블루(`#3182F6`) 포인트 컬러 및 한국어 자간(`-0.4sp`~`-0.1sp`) 적용
  - [x] 카드(`20dp`)·컨트롤(`14dp`)·바텀시트(`28dp`) 라운드 및 카테고리 10종 컬러 팔레트 현대화
- [x] **전 화면 레이아웃 & 컴포넌트 단순화 (`MainActivity`, 4개 탭, 온보딩)**:
  - [x] 하단 네비게이션 바 리디자인(투명 인디케이터, `0.5dp` 헤어라인, 차콜 활성 아이콘·짧은 탭명 `냉장고`/`장보기`/`오늘 메뉴`/`전체`)
  - [x] 4개 탭 상단 바의 박스형 아이콘·두꺼운 구분선 제거 및 캔버스 일체형 미니멀 헤더로 통일
  - [x] `InventoryScreen`(순백 요약 타일·보더리스 품목 카드), `ShoppingListScreen`(보더리스 카드·여백 확대), `TodayMenuScreen`(보더리스 조건·메뉴 카드), `FamilyAndSettingsScreen`(`StitchCard` 보더리스 전환), `AuthOnboardingScreen` 전면 적용 + `testDebugUnitTest`·`assembleDebug` 검증

### Phase 14: AI 메뉴 추천 일일 1회 가구 공유 제한 (토큰 절감)
AI 메뉴 추천 호출 시 토큰 소모를 제어하기 위해 **가구당 하루 1회(KST 자정 초기화, DB 기반)**로 요청을 제한하고, 받은 추천 결과를 `오늘 메뉴` 페이지에서 두 구성원이 함께 공유·조회할 수 있도록 서버와 Android 앱을 개선합니다.
- [x] **설계 문서 업데이트**: `05-ai-menu-recommendation.md`, `04-api-spec.md`, `02-roadmap.md` 갱신 및 Phase 14 등록
- [x] **FastAPI 백엔드(`server/`) 구현**:
  - [x] `AI_MENU_DAILY_LIMIT_PER_HOUSEHOLD`(기본 `1`) 및 `AI_MENU_MAX_INVENTORY_ITEMS`(기본 `30`) 환경변수 설정 추가 (`config.py`, `.env.example`)
  - [x] `POST /households/{id}/menu-recommendations` KST 당일 기준 `RUNNING`/`SUCCEEDED` 건수 DB 조회 및 한도 초과 시 `429 AI_DAILY_LIMIT_REACHED` 반환 (`FAILED` 미차감, 동시 `RUNNING` 중복 차단)
  - [x] `GET /menu-recommendations/status` 응답에 `daily_limit`, `used_today`, `remaining_today`, `resets_at`, `today_recommendation_id` 추가 및 `MenuRecommendationResponse`에 `requested_by_nickname` 포함
  - [x] `menu_agent.py` 입력 재고 상위 N개 슬림화(빈 `memo` 제거) + `pytest`·`ruff` 검증
- [x] **Android(`android/`) 구현**:
  - [x] `Dtos`·`DomainModels`·`FridgeRepository`·`MainViewModel` 일일 사용량(`dailyLimit`, `usedToday`, `remainingToday`, `resetsAt`, `todayRecommendationId`) 및 `requestedByNickname` 연동
  - [x] `TodayMenuScreen` 일일 1회 완료 시 생성 버튼 비활성화(`오늘 추천 완료 · 내일 0시 초기화`), 요청자 공유 배지 표시, 다른 구성원이 받은 오늘 추천 결과 자동 공유·조회 반영 + `testDebugUnitTest`·`assembleDebug` 검증

### Phase 14.1: AI 메뉴 추천 기능 버튼 임시 비활성화
운영 정책에 따라 AI 메뉴 추천 기능을 일시 중단하고, 추후 1줄 토글로 즉시 재개할 수 있도록 Android UI 진입 버튼을 비활성화합니다.
- [x] **설계 문서 업데이트**: `05-ai-menu-recommendation.md`, `02-roadmap.md` 갱신 및 Phase 14.1 등록
- [x] **Android(`android/`) 구현**: `TodayMenuScreen.kt`에 `AI_MENU_TEMPORARILY_DISABLED = true` 플래그 적용하여 추천 생성·조건 변경·재시도 버튼 비활성화 및 `일시 중단` 안내 문구 표시 + `testDebugUnitTest`·`assembleDebug` 검증

### Phase 15: 종합 안정성·보안·UX·운영 결함 일괄 보완
전체 코드베이스 정밀 점검으로 도출된 데이터 유실·보안·세션·알림·UI/UX·테스트 공백을 일괄 보완합니다.
- [x] **설계 문서 업데이트**: `02-roadmap.md` Phase 15 등록, `04-api-spec.md`(`clear_memo`, `INVALID_MEDIA_KEY`), `03-expiry-notification.md`(자동 스케줄링·권한·동기화) 갱신
- [x] **Track A — 백엔드·인프라 데이터 보호·보안·CI 보완 (`server/`, `scripts/`, `.github/workflows/`)**:
  - [x] `compose.prod.yml` 영속 미디어 볼륨(`media_data:/app/data/media`) 마운트 추가
  - [x] `items.py`·`locations.py` 미디어 키 가구 소속 검증(`INVALID_MEDIA_KEY`), 삭제/교체/cascade 시 고아 파일 정리, `clear_memo` 지원, `consume_item` `AppError` 통일, 공백 문자열 strip 검증
  - [x] `menu_recommendations.py`·`menu_agent.py` 고착 `RUNNING` 작업 자동 복구(5분 초과), 예외 시 `db.rollback()`, 동적 카테고리 검증, 미매칭 환각 ID 초기화
  - [x] `scripts/backup_db.sh` 안전한 `.env` 파서 전환 및 `deploy-server.yml` `OCI_APP_DIR` 전달 수정
- [x] **Track B — Android 핵심 알림·인증·상태 동기화 안정화 (`android/`)**:
  - [x] 로그인/진입 시 `ExpiryCheckWorker.scheduleDaily()` 자동 등록 + Android 13+ `POST_NOTIFICATIONS` 런타임 권한 요청 + `ExpiryCheckWorker` 전체 `ACTIVE` 재고 동기화 + `activeItems` `alertDays` 반영
  - [x] `AuthInterceptor` API 호스트 한정 JWT 첨부 + `TokenAuthenticator` 401/403 전용 세션 초기화(일시 네트워크/5xx 오류 시 세션 유지)
  - [x] `FridgeRepository.deleteShoppingItem()` HTTP 오류 전파, 중복 `refreshAll()` 제거, `switchHousehold()`/`logout()` 상태·폴링 작업 일괄 정리
- [x] **Track C — Android UI/UX·성능·빌드 개선 (`android/`)**:
  - [x] `InventoryScreen` IO 스레드 사진 압축 + `pendingCameraUri` `rememberSaveable` + 임시 카메라 파일 정리 + `RemoteWebpImage` 인메모리 `LruCache`
  - [x] `AuthOnboardingScreen` 기본 장소 자동 생성 스위치 연동, `ItemEditBottomSheet` `clearMemo` 연동, `FamilyAndSettingsScreen` 실제 역할·구성원 수(`getMembers`)·`includeExpired` 토글 추가, `build.gradle.kts` `compilerOptions` 마이그레이션
- [x] **Track D — 자동화 테스트 보강 및 전체 검증**:
  - [x] 백엔드(`pytest` + `ruff`) 미디어 인가/정리·`clear_memo`·stale job·KST 날짜 통일 테스트 추가 및 통과
  - [x] Android(`testDebugUnitTest` + `assembleDebug`) `AuthNetworkTest`(`MockWebServer`) 추가 및 통과

### Phase 16: 실사용 최적화 및 냉장고↔장보기 순환 기능 확장
지하 마트 오프라인 환경 대응, 리스트 가상화·당겨서 새로고침, 백엔드 동시성·압축 최적화와 함께 `장보기 → 구매 완료 → 냉장고 입고 → 소비/폐기 → 재구매` 실사용 순환 루프를 완성합니다.
- [x] **설계 문서 업데이트**: `02-roadmap.md` Phase 16 등록, `04-api-spec.md`, `04-shopping-list.md` 선 업데이트
- [x] **Track O — 성능·오프라인·동시성 최적화**:
  - [x] `O1`: Android Room `AppDatabase` v4 (`ShoppingItemEntity`, `CategoryEntity`) 오프라인 캐시 동기화
  - [x] `O2`: `InventoryScreen` `LazyColumn` `itemsIndexed` 가상화 복원 + `냉장고`/`장보기` `PullToRefreshBox`
  - [x] `O3`: 백엔드 `POST /auth/refresh` 5초 회전 유예, `/auth/register` `IntegrityError` 처리, `RateLimiter` `max_keys` LRU 상한, `GZipMiddleware` 적용
- [x] **Track F — 냉장고 ↔ 장보기 순환 기능 확장**:
  - [x] `F1`: `POST /households/{id}/shopping-items/move-to-inventory` API 및 Android `구매 완료 → 냉장고에 넣기` 일괄 입고 바텀시트
  - [x] `F2`: 전량 소비/폐기 시 스낵바 원클릭 **`장보기에 추가`** (미구매 중복 방지)
  - [x] `F3`: `GET /households/{id}/items/stats` 월간 소비·폐기 리포트 API 및 `전체` 탭 미니멀 요약 카드
- [x] **검증**: 백엔드 `ruff` + `pytest`, Android `testDebugUnitTest` + `assembleDebug` 전체 통과

### Phase 17: 앱 안정성·배포 품질 게이트 및 원클릭 인앱 업데이트
Release APK 실기기/에뮬레이터 설치 시 메인화면 무한 로딩(빙글빙글) 및 미검증 APK 배포 문제를 근본적으로 차단하고, 수동 브라우저 다운로드 없이 앱 내에서 바로 업데이트를 설치할 수 있도록 개선합니다.
- [x] **설계 문서 업데이트**: `02-roadmap.md` Phase 17 등록, `03-testing-strategy.md`(CI Release APK 에뮬레이터 스모크 게이트), `02-android-setup.md`(인앱 원클릭 업데이트 및 `latest` 승격 정책) 선 업데이트
- [x] **Track A — 메인화면 무한 로딩 근본 수정 & 동기화 방어 (`android/`)**:
  - [x] `AppModule` 기본 `readTimeout` 150초 → 30초 정상화 및 `MainViewModel.refreshAll()` 2단계 병렬화(핵심 5개 API 병렬 + 개별 10초/전체 12초 하드 타임아웃, 보조 5개 API 비차단 백그라운드 실행)
  - [x] 로그인/가구 전환 시 `refreshAll()` 중복 실행 가드 및 `syncError` 상태 + `InventoryScreen` 동기화 지연/실패 배너(원인 요약 + 1탭 재시도) 추가
  - [x] `MainViewModel` 동기화 병렬화·타임아웃·무한 로딩 방지 단위 테스트(`RefreshResilienceTest`) 추가
- [x] **Track B — 앱 내 원클릭 APK 다운로드 & 설치 (`InAppApkUpdater`)**:
  - [x] `AndroidManifest.xml`(`REQUEST_INSTALL_PACKAGES`) 및 `file_paths.xml`(`apk_updates/`) 설정
  - [x] `InAppApkUpdater` 구현(인증된 `OkHttpClient` 스트리밍 다운로드 + 진행률 `StateFlow` + `canRequestPackageInstalls()` 권한 안내 + `FileProvider` 즉시 설치 인텐트 + 브라우저 폴백)
  - [x] `MainActivity` 새 버전 업데이트 다이얼로그에 다운로드 진행률 바·원클릭 설치·오류 시 폴백 연동
- [x] **Track C — CI Release APK 에뮬레이터 스모크 게이트 & `latest.apk` 안전 승격**:
  - [x] Android 계측 스모크 테스트(`MainActivitySmokeTest`) 및 Gradle 테스트 의존성 추가
  - [x] `.github/workflows/deploy-android-apk.yml`에 **Release APK 에뮬레이터 스모크 게이트**(`scripts/smoke_test_release_apk.sh` — 실제 서명 Release APK 설치 → 실행 → 프로세스 생존 + `FATAL EXCEPTION`/`ANR` 0건 + UI 렌더링 확인, 실패 시 배포 차단) 추가
  - [x] `fridge-manager-latest.apk` 자동 덮어쓰기 방지(`v*` 태그 또는 `workflow_dispatch` 명시 시에만 `latest` 승격, 일반 `main` push는 프리뷰 버전만 업로드)
- [x] **Track D — 로컬 테스트·Release 빌드 검증**:
  - [x] Android `testDebugUnitTest`, `assembleDebug`, `assembleDebugAndroidTest`, `assembleRelease`(R8) 전체 통과 및 YAML 문법 검증 완료 (로컬 AVD는 호스트 QEMU/GPU 제약으로 종료되어 CI 에뮬레이터 스모크 게이트 및 무선 ADB 실기기 검증으로 대체)

### Phase 18: 보안 강화 원격 진단 리포트 수집 및 로컬 조회 CLI
앱에서 발생한 진단·오류 로그를 Git 저장소에 직접 푸시하는 보안 리스크(코드 저장소 쓰기 키 노출, 히스토리 영구 잔류)를 원천 차단하고, 인증된 가족 계정이 서버 DB로 안전하게 전송(이중 마스킹 · Rate Limit · 14일 자동 만료)한 뒤 개발 PC에서 CLI 1줄로 `.gitignore`된 로컬 폴더에 내려받아 디버깅할 수 있도록 구축합니다.
- [x] **설계 문서 업데이트**: `02-roadmap.md` Phase 18 등록, `03-database-erd.md`(`diagnostic_reports`), `04-api-spec.md`(`POST/GET /diagnostics/reports`) 선 업데이트
- [x] **FastAPI 백엔드(`server/`) 구현**:
  - [x] `DiagnosticReport` ORM 모델 및 Alembic 마이그레이션(`0009_add_diagnostic_reports`)
  - [x] 민감정보(Bearer/JWT/password/cookie/api_key 등) 정규식 자동 마스킹, 32KB 크기 상한, Rate Limit(`limit_diagnostic_report`), 14일 TTL 자동 정리(`cleanup_expired_diagnostic_reports`)
  - [x] `POST /api/v1/diagnostics/reports` (전송) 및 `GET /api/v1/diagnostics/reports` (최신 목록 조회 — 인증된 가족 계정) + `pytest`·`ruff` 검증
- [x] **Android 앱(`android/`) 구현**:
  - [x] `ApiService`·`Dtos`·`FridgeRepository`·`MainViewModel` 진단 리포트 전송 연동(앱 측 선 마스킹 + 앱 버전/OS/기기 모델 메타 포함)
  - [x] `DiagnosticLogBottomSheet`에 **`서버로 전송`** 버튼 및 전송 중 상태 표시 추가 + `testDebugUnitTest`·`assembleDebug` 검증
- [x] **로컬 조회 CLI & Git 보호**:
  - [x] `scripts/fetch_diagnostics.py` 구현(로그인/토큰 기반 최근 리포트 조회 및 `diagnostics_local/` Markdown 저장) 및 `.gitignore`에 `diagnostics_local/` 추가

### Phase 19: 인앱 기능 제안 · 개발 메모 수집 및 로컬 조회 CLI
앱 사용 중 떠오르는 개선 아이디어나 불편 사항을 앱 안에서 바로 작성해 서버 DB에 저장하고, 개발 PC에서 CLI 1줄로 내려받아 AI와 함께 개발·완료 처리할 수 있도록 구축합니다.
- [x] **설계 문서 업데이트**: `02-roadmap.md` Phase 19 등록, `03-database-erd.md`(`feature_requests`), `04-api-spec.md`(`POST/GET/PATCH/DELETE /feedback`) 선 업데이트
- [x] **FastAPI 백엔드(`server/`) 구현**:
  - [x] `FeatureRequest` ORM 모델 및 Alembic 마이그레이션(`0010_add_feature_requests`)
  - [x] `POST/GET/PATCH/DELETE /api/v1/feedback` 라우터(인증·Rate Limit·민감정보 마스킹·상태 전이 `OPEN`/`IN_PROGRESS`/`DONE`) + `pytest`·`ruff` 검증
- [x] **Android 앱(`android/`) 구현**:
  - [x] `Dtos`·`DomainModels`·`ApiService`·`FridgeRepository`·`MainViewModel` 기능 제안 CRUD 연동
  - [x] `FeatureRequestBottomSheet` 및 `FamilyAndSettingsScreen` `기능 제안 · 메모` 메뉴 연동 + `testDebugUnitTest`·`assembleDebug` 검증
- [x] **로컬 조회 CLI (`scripts/fetch_feedback.py`)**:
  - [x] 미완료/전체 기능 요청을 `diagnostics_local/feature_requests.md`로 저장하고 `--done <ID>`로 완료 상태 갱신 지원
- [x] **Antigravity 자동 감지 훅 & 트리아지 스킬 (Phase 19.1)**:
  - [x] `.agents/hooks.json`(`SessionStart` 훅) 및 `scripts/check_inbox_hook.py`(대화 시작 시 미완료 기능 제안·최신 진단 리포트 자동 조회 및 컨텍스트 주입)
  - [x] `.agents/skills/triage-inbox/SKILL.md`(감지된 기능 제안·진단 리포트를 `flash_lite` 서브에이전트로 `docs/` 문서화 → 사용자 승인 후 메인 모델 구현/디버깅 → `--done` 완료 처리) 및 `scripts/inbox.env.example` 템플릿 추가
- [x] **인박스 전용 읽기 키(`INBOX_READ_KEY` / `X-Inbox-Key`) 인증 전환 (Phase 19.2)**:
  - [x] `server/` `INBOX_READ_KEY` 설정·`require_inbox_access` 의존성(24자 이상 + 상수시간 비교) 적용으로 로컬 PC에 가족 로그인 비밀번호를 저장하지 않고 진단/피드백 조회·완료 처리만 격리 허용 + `pytest` 검증
  - [x] `scripts/check_inbox_hook.py`, `fetch_diagnostics.py`, `fetch_feedback.py`, `inbox.env.example`에 `FRIDGE_INBOX_KEY` 우선 인증 적용

### Phase 20: 앱 시작 · 서버 연결 게이트(Launch Connection Gate) 및 연결 실패 상세 진단 로깅
로그인 여부와 별개로 앱 실행 직후 깔끔한 전용 런치 화면에서 서버 연결(`/api/v1/health`)을 먼저 확인하고, 연결이 성공해야 다음 화면(로그인 온보딩 또는 메인 탭)으로 전환되도록 구성합니다. 연결에 실패한 경우에는 실패 사유와 상세 진단 로그를 자동 기록·표시하여 즉시 원인을 파악할 수 있게 합니다.
- [x] **Stitch MCP 시안 생성 및 문서화**: Minimal Modern White 기반 런치 연결 대기 화면(`a67c73b93e654585a921a3d9c618c78b`) 및 연결 실패·로그 요약 화면(`32b21460fa3448408b94295899b3c144`) 시안 생성, `05-ui-design-guidelines.md` 및 `02-roadmap.md` 등록
- [x] **연결 실패 근본 버그 핫픽스 (401 토큰 갱신 OkHttp 데드락 & 타임아웃 로깅 누락)**:
  - [x] `TokenAuthenticator`가 메인 `OkHttpClient`(`maxRequestsPerHost=5`)를 공유해 5개 병렬 동기화 요청의 동시 401 시 `/auth/refresh`가 영구 대기하는 데드락 해소 — 전용 `OkHttpClient`/`Dispatcher`(authenticator 제외) 분리 및 메인 `Dispatcher.maxRequestsPerHost` 상향(16)
  - [x] `MainViewModel.refreshAll()`의 `TimeoutCancellationException` 발생 시 `DiagnosticLogStore`에 명시적 타임아웃 로그 기록(코루틴 취소 시 `DiagnosticInterceptor`의 `Canceled` 필터로 인해 로그가 누락되는 사각지대 제거)
- [x] **Android 런치 연결 게이트 상태·로깅 구현**:
  - [x] `ServerConnectionState`(`Checking`, `Connected`, `Failed`) 및 `MainViewModel.checkServerConnectionOnLaunch()` 구현 (`GET /api/v1/health` 호출, 점검 모드 `maintenance=true` 감지, 타임아웃·재시도 지원)
  - [x] 연결 실패 시 예외 분류(DNS 조회 실패·응답 타임아웃·연결 거부·TLS/SSL 오류·네트워크 오프라인·HTTP 5xx/점검 중), 소요 시간(ms), 엔드포인트, 기기 네트워크 상태를 `DiagnosticLogStore`에 자동 기록(중복 기록 방지)
- [x] **Android 런치 연결 게이트 UI (`LaunchConnectionGateScreen.kt`) 및 진입 흐름 연동**:
  - [x] Minimal Modern White 디자인 적용: 브랜드 엠블럼, 부드러운 원형 스피너, 연결 단계 상태 문구, 앱 버전 표기
  - [x] 연결 실패 UI: 원인 배지, 실패 사유 설명, 자동 기록된 진단 로그 요약 박스, `다시 연결하기` CTA 버튼, `오류 로그 자세히 보기`(`DiagnosticLogBottomSheet` 연동, 로그아웃 상태에서도 조회·복사 가능)
  - [x] `MainActivity.kt` 최상단 진입 흐름에 연결 게이트 적용(로그인 상태와 무관하게 서버 연결 확인 통과 후 `AuthOnboardingScreen` 또는 메인 4개 탭으로 `Crossfade` 전환)
- [x] **자동화 테스트 및 빌드 검증**:
  - [x] `MainViewModel` 런치 연결 게이트 상태 전이(성공·타임아웃·DNS 실패·점검 모드·재시도) 및 진단 로그 기록 단위 테스트 추가, `testDebugUnitTest`·`assembleDebug` 통과

### Phase 21: Google Play 내부 테스트(Internal Testing) 트랙 `.aab` 배포 및 CI 자동화
삼성 `보안 위험 자동 차단`과 `Google Play 프로텍트` 사이드로딩 경고를 완전히 해소하고, 가족 폰 자동 업데이트 및 Google Play 개발자 계정 휴면 방지를 위해 Google Play 내부 테스트 트랙(`.aab`) 배포 파이프라인을 구축합니다.
- [x] **Android Play 정책 정합성 및 고유 패키지명 적용**:
  - [x] `android/app/build.gradle.kts` `applicationId`를 고유 ID(`com.mjcode.fridgemanager`)로 전환 (`namespace = "com.fridge.manager"` 유지)
  - [x] `AndroidManifest.xml`에서 Google Play 정책 제한 권한인 `REQUEST_INSTALL_PACKAGES` 제거
  - [x] `scripts/smoke_test_release_apk.sh` 패키지명(`com.mjcode.fridgemanager`) 및 Activity 경로(`com.mjcode.fridgemanager/com.fridge.manager.MainActivity`) 동기화
- [x] **GitHub Actions `.aab` 빌드 및 Play 내부 테스트 자동 업로드**:
  - [x] `.github/workflows/deploy-android-apk.yml`에 서명된 `bundleRelease`(`.aab`) 빌드 및 Artifact 업로드 추가(최초 1회 Play Console 수동 업로드용)
  - [x] `PLAY_SERVICE_ACCOUNT_JSON` 시크릿이 설정된 경우 `r0adkll/upload-google-play@v1`로 `track: internal` 자동 업로드 연동
- [x] **검증 및 문서화**:
  - [x] Gradle `testDebugUnitTest`·`assembleDebug`·`bundleDebug` 검증 및 `docs/04-guides/02-android-setup.md` Play 내부 테스트 최초 등록·서비스 계정 연동 가이드 반영

### Phase 22: 보안 진단 이슈 1~6 일괄 하드닝
보안 진단 결과 도출된 우선 조치 및 개선 항목 1~6번(비인증 APK 경로 노출 제거, 인앱 APK 업데이터 무결성·서명 검증, 인박스 권한 분리·Rate Limit, AI 메뉴 추천 일일 한도 TOCTOU·입력/URL 방어, Refresh Token 원자적 회전, Android Keystore 평문 폴백 제거 및 D2D 백업 차단)을 일괄 적용합니다.
- [x] **Track 1 — 비인증 APK 경로 노출 제거 & 인증 기반 릴리즈 API (`server/`)**:
  - [x] 비인증 `/api/v1/health`에서 `android_download_url`·`APK_DOWNLOAD_PATH` 노출 제거 (`latest_android_version_code`, `latest_android_version_name`만 유지)
  - [x] `Caddyfile`·`compose.prod.yml`의 비인증 `/releases/` 정적 파일 서빙 제거
  - [x] JWT 인증 필수·Rate Limit(`limit_release_download`)·경로 순회 차단(`_SAFE_APK_FILENAME_RE`)이 적용된 `GET /api/v1/releases/android/latest` 및 `GET /api/v1/releases/android/latest.apk` 신설
- [x] **Track 2 — Android `InAppApkUpdater` 하드닝 & Play 정책 기본값 전환 (`android/`)**:
  - [x] `BuildConfig.ENABLE_IN_APP_APK_UPDATER = false` 기본값 적용(Play 스토어 이동 안내 기본, 사이드로드 전용 빌드 시 Opt-in)
  - [x] 전용 `@Named("apkDownload")` `OkHttpClient`(리다이렉트 차단·`AuthInterceptor` 분리) 및 `InAppApkUpdater` 호스트·경로 고정, 100MB 용량 상한, SHA-256 필수 상수시간 검증, `PackageManager` 패키지명·서명 인증서 일치 검증
  - [x] `MainActivity.kt` `"브라우저로 받기"` 폴백 제거 및 Play 스토어 이동 지원
- [x] **Track 3 — 인박스 접근 권한 분리 및 Rate Limit 적용 (`server/`)**:
  - [x] `GET /diagnostics/reports`, `GET /feedback`, `PATCH /feedback/{id}`에 `limit_inbox` Rate Limit 적용
  - [x] `InboxPrincipal`(`get_inbox_principal`) 도입: `X-Inbox-Key` 및 `INBOX_ADMIN_USERNAMES` 운영자는 전체 범위, 일반 JWT 사용자는 본인(`user_id`) 소유 항목만 조회·상태 변경 허용
- [x] **Track 4 — AI 메뉴 추천 일일 한도 TOCTOU 차단 & 입력/URL 방어 (`server/`, `android/`)**:
  - [x] `POST /menu-recommendations` 동기/비동기 모두 LLM 호출 전 가구별 락(`_get_household_reserve_lock`) + 비-SQLite `FOR UPDATE` 하에 `RUNNING` 행 원자적 선점, 동기 실패 시 `FAILED` 전환
  - [x] `MenuRecommendationRequest.exclude_ingredients` 원소별 50자 길이 제한 및 `TodayMenuScreen.kt` 외부 URL 스킴(`http`/`https`) 클라이언트 재검증
- [x] **Track 5 — Refresh Token 회전 원자적 조건부 UPDATE (`server/`)**:
  - [x] `POST /api/v1/auth/refresh`에 조건부 `UPDATE refresh_tokens SET revoked_at = :now WHERE id = :id AND revoked_at IS NULL` 적용 및 경합 패배 시 재사용 감지/유예 윈도우 분기 일원화
- [x] **Track 6 — Android `TokenCipher` 평문 폴백 제거 & D2D 전송 차단 (`android/`)**:
  - [x] `TokenCipher.encrypt()` 실패 시 키 재생성 1회 재시도 후 `TokenEncryptionException` 발생(평문 저장 폴백 제거), `TokenAuthenticator` 저장 예외 시 안전 로그아웃·`null` 반환
  - [x] `data_extraction_rules.xml`·`backup_rules.xml` 추가 및 `AndroidManifest.xml` 적용으로 Android 12+ 클라우드 백업 및 기기 간 직접 전송(D2D) 차단

### Phase 23: AI 오늘의 메뉴 추천 고도화 (내 냉장고 식재료 직접 선택 & 냉장고 재료 전용 추천)
사용자가 현재 냉장고에 보유 중인(`ACTIVE`) 식재료를 원하는 만큼 직접 선택해 주재료로 우선 추천받고, **"냉장고에 있는 재료로만 추천"** 체크박스 활성화 시 기본 양념류 외 추가 장보기 없이 만들 수 있는 메뉴만 추천하며 불필요한 가격 비교 단계(`price_researcher`/`daiso-mcp`)를 생략합니다.
- [x] **설계 문서 선 업데이트**: `05-ai-menu-recommendation.md`, `04-api-spec.md`, `02-roadmap.md`, `05-ui-design-guidelines.md` 갱신 및 Phase 23 등록
- [x] **Stitch MCP UI 시안 확정**: `오늘 메뉴` 메인/결과 카드·유튜브 영상 프리뷰 시안(`projects/14231993319818513329/screens/58c35bd0d4484e9c81917298eec0b1b3`), `오늘 메뉴 - AI 추천 실행 중 (스피너)` 시안(`projects/14231993319818513329/screens/8eb38e1cc3e14fd8946349edced96dd4`) 및 `내 냉장고 식재료 복수 선택 (바텀시트 모달)` 시안(`projects/14231993319818513329/screens/6a1f02cd44cd4435aa47d19c069db325`) 생성·등록
- [x] **FastAPI 백엔드(`server/`) 구현**:
  - [x] `MenuRecommendationRequest`에 `selected_item_ids`(중복 제거·양의 정수·최대 30개) 및 `fridge_only`(기본 `false`) 추가, 응답 스키마에 `fridge_only`/`selected_item_ids`/`selected_item_names`/`fallback_notice`/`used_selected_items`/`pantry_seasonings`/`youtube_url`/`youtube_video_id`/`youtube_title` 확장 (DB 마이그레이션 불필요)
  - [x] `menu_recommendations.py` 라우터에서 일일 한도 선점 전 `selected_item_ids` 가구 소속·`ACTIVE` 일괄 검증(`400 INVALID_SELECTED_ITEMS`, 타 가구 IDOR 차단) 및 `fridge_only` 빈 냉장고 검증(`400 EMPTY_FRIDGE_INVENTORY`)
  - [x] `menu_agent.py` 파이프라인(`load_inventory`, `compact_inventory_for_prompt`, `DeepAgents` `price_researcher`/`daiso_tools` 조건부 생략, `Fast` 마트 프리패치 생략·전용 프롬프트, `BASIC_PANTRY_STAPLES` 화이트리스트 기반 `verify_and_match_output` 엄격 검증, 2단계 폴백 및 `NO_FRIDGE_ONLY_MENU_FOUND` 한도 미차감, `stub` 모드) 반영
  - [x] `RecommendedMenu` 유튜브 영상(`youtube_url`·`youtube_video_id`·`youtube_title`) 호스트/11자 ID 추출·oEmbed 실존 검증(환각 ID 제거) 및 `DeepAgents`/`Fast`(선택적 `YOUTUBE_API_KEY` 연동)/`Stub` 반영
  - [x] `pytest` 단위·통합·AI Tier 1~3 테스트 추가 및 `ruff check .`·`pytest` 전체 통과
- [x] **Android(`android/`) 구현**:
  - [x] `Dtos`·`DomainModels`·`FridgeRepository`·`MainViewModel`·`MainActivity`에 `selectedItemIds`, `fridgeOnly`, `activeItems`, `categories`, 응답 확장 필드(유튜브 영상 포함) 연동
  - [x] `TodayMenuScreen` 조건 카드에 선택 식재료 칩 프리뷰·`냉장고에 있는 재료로만 추천` 체크박스 추가 및 `IngredientPickerBottomSheet`(검색·동적 카테고리 필터·임박순 복수 선택·초기화) 구현
  - [x] 추천 실행 중 전용 **`MenuGeneratingProgressCard`**(스피너·실시간 진행 단계·경과 시간·스켈레톤) 표시 및 완료(`SUCCEEDED`) 시 신규 추천 ID 자동 선택·결과 즉시 반영
  - [x] 추천 결과 카드(`냉장고 재료 전용` 배지, 주재료 강조, `pantry_seasonings`, 장보기 불필요 안내, `fallbackNotice` 배너), `NO_FRIDGE_ONLY_MENU_FOUND` 폴백 가이드 카드, **유튜브 16:9 썸네일 프리뷰 카드 & 인앱 유튜브 플레이어(`youtube-nocookie.com/embed` + 도메인 허용 목록 + `유튜브 앱으로 열기` 폴백)** 구현
  - [x] Android 단위 테스트 추가 및 `testDebugUnitTest`·`assembleDebug` 검증 — `AI_MENU_TEMPORARILY_DISABLED=false`로 추천 기능 재활성화

### Phase 24: 멀티 LLM 티어드 라우팅 & 무료 한도 사용량 관리 (OpenAI 무료 토큰 + Gemini 무료 API)
OpenAI Build 등급 무료 일일 토큰 안에서 대량 작업은 `gpt-5.6-luna`(`openai_bulk`, 2,000,000 tok/day)가 맡고 상위 모델 `gpt-6-luna`(`openai_premium`, 250,000 tok/day)는 최소한으로만 사용하도록 티어드 라우팅을 구성합니다. Gemini 무료 API(`gemini_free`, `gemini-3.8-flash`, `httpx` REST + Google Search Grounding)를 추가하고, 모델별 토큰·요청·웹검색 사용량을 `ai_usage_logs`에 기록해 Android에서 잔여 무료 한도를 확인·관리할 수 있게 합니다. 명세: [AI 메뉴 추천 2.5절](../03-features/05-ai-menu-recommendation.md#25-멀티-llm-티어드-라우팅--무료-한도-관리-정책-phase-24), [API 명세](../02-architecture/04-api-spec.md), [DB ERD 4.9절](../02-architecture/03-database-erd.md).
- [x] **설계 문서 선 업데이트**: `05-ai-menu-recommendation.md`(2.5절 라우팅·무료 한도·가드 정책, 4절 Android 대시보드 UI 규칙), `04-api-spec.md`(`provider_preference`, `usage_summary`, `AiQuotaBucketStatus`, `/status` 확장, 신규 `/usage`, `429 AI_FREE_QUOTA_EXHAUSTED`), `03-database-erd.md`(`ai_usage_logs`), `02-roadmap.md` 갱신 및 Phase 24 등록
- [x] **Stitch MCP UI 시안**: `오늘 메뉴` 조건 카드 `AI 모델 선택`(`provider_preference`) 세그먼트, `무료 AI 사용량` 대시보드(버킷별 토큰·요청·검색 진행 바, 상태 칩, 리셋 시각), 추천 결과 카드 `이번 추천 사용량` 요약, `AI_FREE_QUOTA_EXHAUSTED` 안내 카드 시안 생성·확정 후 `05-ui-design-guidelines.md` 등록 (Android 구현 전 선행) — 엔진 선택·사용량 대시보드(`9c8d0518c4d049a4952e117edb8d0207`), 이번 추천 사용량·소진 안내(`d7da8f4d55584384b587fbd69a2ef370`) *(2026-12-14 구현 후 생성·대조)*
- [x] **FastAPI 백엔드(`server/`) 구현**:
  - [x] `ai_usage_logs` 모델 및 Alembic `0011_add_ai_usage_logs`(리비전 ID 32자 이내) 추가 — 인덱스 `(provider, created_at)`, `(household_id, created_at)`, `(recommendation_id)`, FK `ON DELETE SET NULL`
  - [x] `config.py`·`.env.example`에 버킷/라우팅/가드 환경변수 추가 (`OPENAI_BULK_MODEL`, `OPENAI_BULK_DAILY_TOKEN_LIMIT`, `OPENAI_PREMIUM_MODEL`, `OPENAI_PREMIUM_DAILY_TOKEN_LIMIT`, `OPENAI_QUOTA_RESET_TIMEZONE`, `GEMINI_API_KEY`, `GEMINI_MODEL`(기본 `gemini-3.8-flash`), `GEMINI_FALLBACK_MODELS`(기본 `gemini-3.5-flash-lite,gemini-4-hydrogen`), `GEMINI_DAILY_TOKEN_LIMIT`, `GEMINI_DAILY_REQUEST_LIMIT`, `GEMINI_DAILY_SEARCH_LIMIT`, `GEMINI_QUOTA_RESET_TIMEZONE`, `GEMINI_TIMEOUT_SECONDS`, `GEMINI_THINKING_BUDGET`, `AI_ROUTING_STRATEGY`, `AI_STRICT_FREE_TIER_GUARD`, `AI_QUOTA_SAFETY_MARGIN_PERCENT`, `AI_QUOTA_LOW_PERCENT`, `AI_PREMIUM_MIN_REMAINING_TOKENS`, `AI_MENU_ESTIMATED_TOKENS_PER_RUN`, `AI_MAX_OUTPUT_TOKENS_PER_CALL`, `AI_USAGE_LOG_RETENTION_DAYS`)
  - [x] 사용량 집계·버킷 상태 서비스(`AiQuotaBucketStatus` 계산, 리셋 시간대별 집계, 안전 여유분·`LOW`/`EXHAUSTED` 판정, 프로세스 락 하 사전 예약) 및 `task_role`별 티어드 라우터(`auto`/`openai_bulk`/`gemini_free`/`balanced_premium`, 상위 모델 자동 강등)
  - [x] Gemini `httpx` REST 클라이언트(`x-goog-api-key` 헤더, Google Search Grounding, JSON `responseSchema`, 사고 토큰 제한, `usageMetadata` 매핑, `GEMINI_FALLBACK_MODELS` 순차 폴백) — 신규 SDK 의존성 추가 없음
  - [x] `menu_agent.py` 파이프라인(`DeepAgents`/`Fast`/`Stub`)의 모든 LLM 호출 사용량 기록, `strict` 가드(OpenAI `web_search` 비활성화·무료 외 폴백 모델 제외·검색 소진 시 검색 없이 진행) 반영
  - [x] `MenuRecommendationRequest.provider_preference`, 응답 `usage_summary`, `/status` 확장 필드(`quotas`, `routing_strategy`, `strict_free_tier_guard`, `active_providers`), 신규 `GET /menu-recommendations/usage`(`/{recommendation_id}`보다 먼저 선언), `429 AI_FREE_QUOTA_EXHAUSTED`(선점 전 판정·실행 중 소진 `FAILED`, 일일 한도 미차감)
  - [x] `pytest` 테스트(버킷 집계·리셋 경계, 라우팅·강등, 가드, `AI_FREE_QUOTA_EXHAUSTED` 미차감, Gemini 응답 모의, `/usage` 가구 격리, 마이그레이션 리비전 길이) 추가 및 `ruff check .`·`pytest` 전체 통과
- [x] **Android(`android/`) 구현**:
  - [x] `Dtos`·`DomainModels`·`FridgeRepository`·`ApiService`에 `provider_preference`, `usage_summary`(`breakdown` 포함), `AiQuotaBucketStatus`, `/status` 확장 필드, `GET /usage` 연동
  - [x] `TodayMenuScreen` 조건 카드 `AI 모델 선택`(구현 라벨: `자동 절약`/`GPT-5.6 대량 우선`/`Gemini 무료 우선`/`고품질 최소사용`) 세그먼트 및 마지막 선택값 로컬 저장
  - [x] `무료 AI 사용량` 대시보드(버킷별 토큰·요청·검색 진행 바, `AVAILABLE`/`LOW`/`EXHAUSTED`/`UNCONFIGURED` 상태 칩, KST 변환 리셋 시각, 최근 실행 사용 내역) 및 추천 결과 카드 `이번 추천 사용량` 요약 표시
  - [x] `AI_FREE_QUOTA_EXHAUSTED`를 `error.code`로 구분(기존 `429` = 일일 한도 처리와 분리)해 "추천 횟수 미차감" 안내·리셋 시각 표시, 모든 버킷 `EXHAUSTED` 시 추천 버튼 비활성화
  - [x] Android 단위 테스트 추가 및 `testDebugUnitTest`·`assembleDebug` 검증

### Phase 25: 백엔드 Rust(Axum + SQLx) 전환
FastAPI(`server/`) 백엔드를 **Rust(Axum + SQLx)**로 재작성해 동일한 REST 계약(경로·JSON 필드·에러 코드·상태 코드)을 유지한 채 교체합니다. 메모리 1GB `E2.1.Micro` VM에서의 상주 메모리·콜드스타트·이미지 크기를 줄이는 것이 목적입니다. Android 앱은 변경하지 않습니다.
- **결정 사항**: 프레임워크 Axum 0.8 + SQLx 0.9, DB는 **PostgreSQL(운영/Supabase) + SQLite(개발·테스트)** 지원(**Oracle ADB 지원 종료**), AI 메뉴 추천은 `fast` 파이프라인만 포팅(`AI_MENU_PIPELINE=deepagents` 요청도 `fast`로 처리), FastAPI 코드는 `legacy/fastapi-server/`로 이동해 참조·롤백용으로 보존.
- [x] **설계 문서 선 업데이트 및 Phase 25 등록** (`02-roadmap.md`)
- [x] **공통 기반**: 설정(동일 환경변수·기본값·운영 보안 Fail-Fast), 에러 응답(`{"error": {...}}`/422 `detail`), PostgreSQL·SQLite 공용 DB 계층, Alembic 리비전 체인(`alembic_version`) 호환 마이그레이션 실행기(0001~0011, `pg_dump -s` 결과 Alembic과 동일 확인), JWT·scrypt(기존 해시 호환), 레이트리밋·프록시 IP, Request-ID·Gzip·CORS 미들웨어, 헬스체크, 주기 정리 작업
- [x] **인증·가구**: `auth`, `households` 라우터 — `tests/auth_households.rs`(14)·`tests/auth_security.rs`(13) 포팅
- [x] **재고**: `categories`, `locations`, `items`, `activities`, `media` 라우터 — `tests/inventory_*.rs`(10) 포팅, SQLite `0005`~`0007` PK(`id BIGINT` → `INTEGER PRIMARY KEY`) 자동 증가 보정
- [x] **장보기·진단·피드백·릴리스**: `shopping_items`, `diagnostics`, `feedback`, `releases` 라우터 — `tests/shopping_items_api.rs`·`diagnostics_api.rs`·`feedback_api.rs`·`releases_api.rs`(20) 포팅
- [x] **AI 메뉴 추천**: `menu_recommendations` 라우터, 쿼터·라우팅(`ai_quota`), Gemini/OpenAI REST 클라이언트, fast 파이프라인, daiso-mcp·YouTube 검증 — `fast`·`stub`만 포팅(`deepagents` 설정 시 경고 후 `fast`), OpenAI는 Chat Completions 구조화 출력, Phase 24 쿼터·라우팅 전체 포팅, `tests/ai_*.rs`(77)
- [x] **검증**: 기존 pytest 시나리오를 Rust 통합 테스트로 포팅(SQLite + PostgreSQL), FastAPI ↔ Rust 차등(differential) 응답 비교 테스트, 코드 리뷰 — `cargo test` **195개** 통과(SQLite·`TEST_PG_URL` PostgreSQL 모드), `fmt`/`clippy -D warnings` 통과, `scripts/parity_check.py` **533/554 단계 일치**(나머지 21건은 느슨한 타입 입력 `422`·`500` 대신 `422/401`·인증 우선 검사·끝 슬래시 `307` 없음·미디어 `Range` 미지원·JSON `Content-Type` 미검사·`HEAD` 허용·gzip APK chunked 전송 등 허용된 차이로 문서화), 발견된 불일치 4건 수정 및 `tests/parity_regressions.rs` 회귀 테스트 추가
- [x] **배포**: 멀티스테이지 Dockerfile, `compose.prod.yml`, `deploy-server.yml`(cargo fmt/clippy/test) 갱신, 관련 `docs/` 반영 — CI에서 Buildx 이미지 빌드 후 `docker save/load`로 VM 전달(`up -d --no-build`), 롤백 절차 문서화. **운영 반영은 승인 후 `main` 머지 시 자동 배포로 진행**(문서 작성 시점 미배포)

### Phase 26: Rust ↔ Python 하이브리드 실행 (미포팅 기능 Python AI 워커 위임)
Phase 25에서 Rust로 포팅된 기능(인증·가구·재고·장보기·진단·피드백·릴리스·AI `fast`/`stub`)은 그대로 Rust(`server/`)가 처리하고, **Rust로 포팅하지 않은 유일한 기능인 `LangGraph` + `DeepAgents` 파이프라인(`AI_MENU_PIPELINE=deepagents`)** 은 Python 워커(`legacy/fastapi-server/app/worker.py`)에 위임해 실행합니다. Rust 서버가 계속 유일한 공개 진입점(인증·일일 한도·쿼터 예약·DB 기록·검증)이며, Python 워커는 DB·JWT 없이 내부 네트워크에서만 동작하는 무상태 서비스입니다. Android 앱·REST 계약은 변경하지 않습니다. ([AI 명세 2.6절](../03-features/05-ai-menu-recommendation.md))
- **결정 사항**: 위임 경계는 `generate_menu_recommendation`의 `deepagents` 분기(HTTP `POST /internal/v1/menu-agent/deepagents`, 공유 토큰 `PY_AI_WORKER_TOKEN`), 워커 미설정·장애 시 기존과 동일하게 `fast` 파이프라인으로 폴백, 워커 컨테이너는 Compose 프로필 `py-ai`로 선택 기동(기본 비활성 — 1GB VM 메모리 보호). Phase 25의 "허용된 차이" 21건(끝 슬래시 `307`, 미디어 `Range` 등)은 기능이 아닌 프레임워크 동작 차이로 위임 대상이 아닙니다.
- [x] **설계 문서 선 업데이트 및 Phase 26 등록** (`02-roadmap.md`, `05-ai-menu-recommendation.md` 2.6절 워커 계약)
- [x] **Python AI 워커**: `legacy/fastapi-server/app/worker.py`(FastAPI, `/internal/v1/menu-agent/deepagents`·`/healthz`), Rust가 지정한 버킷(`forced_bucket`, 재라우팅·재예약 없음)·사용량 스냅샷 시드, 사용량 엔트리 반환, `Dockerfile.worker` — `ruff` 통과, `tests/test_ai_worker.py` 21개 포함 `tests/ai` + 워커 `pytest` 166 passed·1 skipped (이미지 빌드는 미실행. 전체 `pytest`의 `test_web_prototype_served` 1건은 Phase 25 `legacy/` 이동에 따른 기존 실패로 이번 범위 밖)
- [x] **Rust 위임 클라이언트**: `server/src/ai/worker.rs`(`PyWorkerApi`/`HttpPyWorker`), `PY_AI_WORKER_URL`·`PY_AI_WORKER_TOKEN`·`PY_AI_WORKER_TIMEOUT_SECONDS` 설정(운영에서 URL 설정 시 토큰 필수 Fail-Fast), `deepagents` 분기에서 쿼터 예약 → 워커 호출 → 사용량 기록 → `verify_and_match_output`, 실패 시 `fast` 폴백, `/status`의 `pipeline_mode` 실효값 반영 — `cargo fmt`/`clippy -D warnings` 통과, `cargo test` **211개** 통과(SQLite 모드, `tests/ai_py_worker.rs` 11개 추가. PostgreSQL 모드는 CI에서 검증)
- [x] **배포·문서**: `compose.prod.yml` `ai-worker` 서비스(프로필 `py-ai`, 내부 전용, `mem_limit: 384m`), `deploy-server.yml`(`worker-test` 잡, VM `.env`에 `py-ai`가 있을 때만 워커 이미지 빌드 → `docker save/load`), `server/.env.example`, 아키텍처·인프라·백엔드 가이드·테스트 전략·API 명세 문서 반영 — `docker compose config`(프로필 유/무) 통과. **변경된 워크플로의 실제 GitHub Actions 실행과 `py-ai` 운영 기동은 미검증**(`mem_limit`은 추정치)

### Phase 27: 품목 등록 시트 작성 내용 유지 (입력 초기화·시트 깜빡임 수정)
`새 품목 등록` 시트에서 작성 중이던 내용이 사라지는 문제를 수정합니다. 입력값이 시트 컴포저블 내부 `remember` 상태에만 있어 ① 백그라운드 동기화로 보관 장소·카테고리 목록이 갱신될 때(목록이 순간적으로 비면 시트가 닫혔다 다시 열림, 카테고리 재선택 초기화) ② 시트를 쓸어내리거나 바깥을 눌러 닫을 때 ③ 다른 탭으로 이동할 때 ④ 등록 요청이 실패할 때 모두 초기화되었습니다. UI 시안 변경이 없는 동작 수정이므로 Stitch 시안은 생략합니다. ([보관 장소·재고 명세](../03-features/02-storage-and-inventory.md))
- [x] **설계 문서 선 업데이트 및 Phase 27 등록** (`02-roadmap.md`, `02-storage-and-inventory.md`)
- [x] **Android 구현**: 작성 중 초안(`AddItemDraftState`)을 `MainViewModel`로 끌어올려 시트 닫힘·탭 이동·목록 갱신에도 유지(앱 프로세스가 살아 있는 동안), 등록 성공 시에만 초기화, 실패 시 입력 유지 및 시트 내 오류 표시, 목록이 순간적으로 비어도 시트 유지, `초기화` 버튼
- [x] **검증**: `AddItemDraftStateTest` 추가, Gradle 8.12 `testDebugUnitTest`·`assembleDebug` 통과 (실기기 동작 확인은 미실시)

### Phase 28: AI 챗봇 사진 인식 결과(JSON) 붙여넣기 품목 자동 채우기
`새 품목 등록` 시트에 **외부 AI 챗봇(ChatGPT·Claude·Gemini 등) 연계 등록**을 추가합니다. 앱이 안내 프롬프트를 복사해 주면 사용자가 챗봇에 재료 사진·유통기한 사진과 함께 붙여 넣고, 챗봇이 돌려준 JSON을 앱에 붙여 넣으면 이름·카테고리·보관 장소·수량·단위·기한이 자동으로 채워집니다. 서버·API 변경과 앱 내 LLM 호출은 없습니다(사진은 사용자가 직접 챗봇에 전달). ([보관 장소·재고 명세 2.2.2절](../03-features/02-storage-and-inventory.md))
- [x] **설계 문서 선 업데이트 및 Phase 28 등록** (`02-roadmap.md`, `02-storage-and-inventory.md`)
- [x] **UI/UX 시안 확정 (Stitch MCP)**: `AI로 자동 채우기` 펼친 상태(`23b9df3db49b4b90a2898e4226545fa1`) *(2026-12-14 구현 후 생성·대조 — 처음에는 Stitch 미연결로 기존 시스템을 따라 구현)*
- [x] **Android 구현**: 프롬프트 생성·JSON 파서(`domain/item/AiItemImport.kt`), 등록 시트 `AI로 자동 채우기` 섹션(`ui/components/AiItemImportSection.kt` — 프롬프트 복사·붙여넣기·내용 채우기), 여러 품목 순차 등록 대기열(`AddItemDraftState`)
- [x] **검증**: `AiItemImportTest` 10개 추가, Gradle 8.12 `testDebugUnitTest`(98 passed)·`assembleDebug` 통과 (실기기 동작 및 실제 챗봇 응답으로의 확인은 미실시)

### Phase 29: AI 오늘 메뉴 추천 가구당 일일 한도 1회 → 3회 확대
하루 1회는 조건(식재료 선택·냉장고 재료 전용·모델)을 바꿔 다시 받아볼 여유가 없어, 가구당 일일 추천 한도 기본값을 **3회**로 늘립니다. 한도는 기존처럼 `AI_MENU_DAILY_LIMIT_PER_HOUSEHOLD` 환경변수로 조정하며, 집계 규칙(KST 자정 초기화, `RUNNING`/`SUCCEEDED`만 차감, 가족 공유)은 그대로입니다. 운영 VM `server/.env`에 값이 명시돼 있으면 해당 값도 `3`으로 바꿔야 적용됩니다. UI 구조 변경이 없는 문구 수정이므로 Stitch 시안은 생략합니다. ([AI 메뉴 추천 명세 2.3절](../03-features/05-ai-menu-recommendation.md))
- [x] **설계 문서 선 업데이트 및 Phase 29 등록** (`02-roadmap.md`, `05-ai-menu-recommendation.md`, `04-api-spec.md`)
- [x] **서버**: `config.rs` 기본값 `ai_menu_daily_limit_per_household = 3`, `server/.env.example` `AI_MENU_DAILY_LIMIT_PER_HOUSEHOLD=3`
- [x] **Android**: 하드코딩된 "하루 1회" 안내 문구를 서버 `daily_limit` 값 기반으로 변경 (`MainViewModel`, `TodayMenuScreen`)
- [x] **검증**: `cargo fmt`·`clippy`·`cargo test`, Gradle `testDebugUnitTest`·`assembleDebug` *(Android: Gradle 8.12 통과. 서버: 이후 CI `deploy-server.yml`(SQLite+PostgreSQL)에서 계속 통과 — 2026-12-10 Phase 37에서 확인)*
- [x] **운영 반영**: VM `server/.env`에 `AI_MENU_DAILY_LIMIT_PER_HOUSEHOLD`가 없어 서버 기본값 3이 적용됨. Phase 34(2026-12-10)에서 운영이 Rust 서버로 실제 전환되면서 반영 — Phase 37에서 확인

### Phase 30: 품목 등록을 바텀시트에서 하단 탭 페이지로 전환
`새 품목 등록`을 냉장고 탭 위에 뜨는 바텀시트(임시 창) 대신 **하단 내비게이션의 독립 탭 `등록`** 전체 페이지로 옮깁니다. 바텀시트는 쓸어내리기·바깥 터치로 쉽게 닫히고, 긴 폼(AI 붙여넣기·사진·장소·카테고리·수량·기한·메모)을 좁은 시트 안에서 스크롤해야 하며, 키보드와 겹치는 문제가 있었습니다. 입력값 보관(Phase 27 `AddItemDraftState`)과 AI 붙여넣기(Phase 28) 동작은 그대로 유지합니다. ([보관 장소·재고 명세 2.2.3절](../03-features/02-storage-and-inventory.md), [UI 디자인 지침](../04-guides/05-ui-design-guidelines.md))
- [x] **설계 문서 선 업데이트 및 Phase 30 등록** (`02-roadmap.md`, `02-storage-and-inventory.md`, `05-ui-design-guidelines.md`)
- [x] **UI/UX 시안 확정 (Stitch MCP)**: `새 품목 등록 (탭 페이지)` 시안 생성 — 5개 탭 하단 내비게이션, 상단 제목·`초기화`, 하단 고정 `등록하기` CTA (`4c817debe86342beb284ef735a86bc47`) *(2026-12-09 요청은 시간 초과, 2026-12-14 v2 디자인 시스템으로 생성·대조 완료)*
- [x] **Android 구현**: 하단 탭 5개(`냉장고`·`장보기`·`등록`·`오늘 메뉴`·`전체`), `AddItemScreen`(기존 시트 폼을 페이지로 이전, 하단 고정 CTA, 키보드 대응, 보관 장소 없음 안내), 냉장고 탭 `품목 추가` FAB → `등록` 탭 이동(선택 중인 보관 장소를 기본값으로 전달), 바텀시트·`isSheetOpen` 제거, 등록 성공 스낵바
- [x] **검증**: `AddItemDraftStateTest`·`AiItemImportTest` 갱신(시트 닫기 테스트 삭제, 기본 보관 장소 테스트 추가), Gradle 8.12 `testDebugUnitTest`(97 passed)·`assembleDebug` 통과 (실기기 동작 확인은 미실시)

### Phase 31: 디자인 기준 정비 및 글자 대비(접근성) 개선
디자인 점검 결과, Phase 13에서 앱을 Minimal Modern White(블루 `#3182F6`)로 개편했지만 디자인 지침 3절·`android/DESIGN.md`·Stitch 디자인 시스템은 이전 `Fresh Kitchen Material`(틸 `#00685F`) 기준으로 남아 있었고, D-Day 배지(2.4~3.3:1)·보조 글씨 `TextMuted`(3.0:1)·Primary 버튼 흰 글씨(3.7:1)가 WCAG AA(4.5:1)에 미달했습니다. ([UI 디자인 지침 3절](../04-guides/05-ui-design-guidelines.md))
- [x] **설계 문서 선 업데이트 및 Phase 31 등록** (`02-roadmap.md`, `05-ui-design-guidelines.md` 3절 재작성, `android/DESIGN.md` v2)
- [x] **Stitch 디자인 시스템 갱신**: `assets/9c307ebc22af45ef88f956585df4f82a`를 `Minimal Modern White v2`로 갱신(Primary `#1B64DA`, Noto Sans, ROUND_TWELVE, designMd), v2 기준 `새 품목 등록 (탭 페이지)` 시안 생성 요청 완료(세션 `16956867617618524606`) *(생성 응답은 성공했으나 화면 목록 반영 전이라 Screen ID 미확인 → 2026-12-14 Phase 30 시안 `4c817debe86342beb284ef735a86bc47`로 대체. 그때 남은 `e54c2b6f8ef6438c83eba6f7a292078d`(`새 품목 등록 (전체 페이지)`)는 v1 틸 색이라 사용하지 않음)*
- [x] **Android 구현**: `Theme.kt` v2 색상(Primary `#1B64DA`, Pressed `#174FB0`, TextMuted `#5F6B78`, 배지 글자 `#C9252F`/`#C2410C`/`#B45309`/`#047857`/`#5F6B78`), 오해 소지 토큰 이름 정리(`PrimaryTealDeep`→`Primary`, `PrimaryTeal`→`PrimaryPressed`, `PrimaryMint`→`PrimaryHighlight`, `MintGlow`→`AccentSurface`, `MintBorder`→`AccentBorder`), 가구 전환 목록 `✓` 문자 → 체크 아이콘, `전체` 탭 아이콘 `Group` → `Menu`
- [x] **검증**: Gradle 8.12 `testDebugUnitTest`(100 passed)·`assembleDebug` 통과, 에뮬레이터(Pixel 7 Pro API 35)에서 런치·로그인 화면 v2 색상 확인
- [ ] **에뮬레이터 로그인 후 화면별 캡처 점검** *(운영 서버 계정 로그인 필요 — 사용자 로그인 대기)*
- 범위 제외: 다크 모드(별도 Phase), 기존 코드의 `fontSize` 직접 지정 정리(점진 적용)

### Phase 32: 등록된 품목 수정 시 사진 변경·삭제
품목 수정 시트(`ItemEditSheet`)에서 사진을 새로 찍거나 앨범에서 골라 교체하고, 기존 사진을 삭제할 수 있게 합니다. 서버 `PATCH /items/{id}`는 이미 `detail_image_key`·`thumb_image_key`(교체, 이전 파일 자동 삭제)와 `clear_images`(삭제)를 지원하므로 Android만 변경합니다. ([보관 장소·재고 명세 2.2절](../03-features/02-storage-and-inventory.md), [REST API 명세](../02-architecture/04-api-spec.md))
- [x] **설계 문서 선 업데이트 및 Phase 32 등록** (`02-roadmap.md`, `02-storage-and-inventory.md`, `04-api-spec.md`)
- [x] **Android 구현**: `UpdateItemRequest`에 `detail_image_key`·`thumb_image_key`·`clear_images` 추가, 수정 시트 사진 영역(현재 사진 미리보기·`카메라 촬영`·`앨범에서 선택`·`사진 삭제`, WebP 압축), 저장 시 새 사진 업로드 후 PATCH
- [x] **검증**: `UpdateItemRequestPhotoTest` 3개(미변경·교체·삭제 직렬화), Gradle `testDebugUnitTest`·`assembleDebug` 통과 (실기기 사진 교체 확인은 미실시). 공용 사진 선택기 `ui/components/ItemPhotoPicker.kt` 추가

### Phase 33: 먹고 남긴 양 기록 기본값 100% 남음으로 변경
상세 시트의 `먹고 남긴 양 기록` 카드가 열리자마자 `절반 먹음`(50% 남음)이 선택되어 있어 의도와 다르게 기록될 수 있었습니다. 기본값을 **먹은 양 0 / 남은 양 100%(현재 수량 그대로), 프리셋 미선택**으로 바꾸고, 사용자가 프리셋을 누르거나 값을 입력해 먹은 양이 0보다 커져야 `남은 양 기록` 버튼이 활성화되게 합니다. ([보관 장소·재고 명세 2.2절](../03-features/02-storage-and-inventory.md))
- [x] **설계 문서 선 업데이트 및 Phase 33 등록** (`02-roadmap.md`, `02-storage-and-inventory.md`)
- [x] **Android 구현**: `PartialConsumeInlineCard` 초기값·프리셋 미선택, 미입력 상태 안내 문구
- [x] **검증**: Gradle `testDebugUnitTest`·`assembleDebug` 통과 (실기기 확인은 미실시)

### Phase 34: 운영 서버 Rust 실전환 및 배포 파이프라인 결함 수정
2026-12-10 OCI VM 점검·E2E 리허설에서 Phase 25 이후 서버 배포가 실제로는 한 번도 적용되지 않았음(운영 `api`가 여전히 FastAPI)을 확인했습니다. 원인과 전환을 막는 결함을 고치고 운영을 Rust로 전환합니다.
- [x] **점검·리허설 기록**: 운영 DB 복제본(`fridge_e2e`) + `fridge-server:dc7aea1` 임시 컨테이너에서 마이그레이션 `0010→0011` 및 API E2E 57/57 통과, 운영 읽기 전용 스모크 통과 (`docs/04-guides/03-testing-strategy.md` 4.5절)
- [x] **CORS 와일드카드 panic 수정 (`server/src/lib.rs`)**: `CORS_ALLOW_ORIGINS`에 `*`가 있으면 tower-http `AllowOrigin::list`가 기동 시 panic → `*` 포함 시 요청 Origin 반사(`AllowOrigin::mirror_request()`, FastAPI `allow_origins=["*"]`+`allow_credentials` 동작과 동일)로 처리, 회귀 테스트 추가
- [x] **서버 배포 stdin 소비 버그 수정 (`deploy-server.yml`)**: `ssh ... bash -s <<EOF` 스크립트 안의 `docker compose run`이 `-T` 없이 stdin을 물려받아 이후 `up -d`·헬스체크를 삼키고 exit 0 → `run -T ... </dev/null` 적용, 헬스체크 통과 후 실행 중인 `api` 컨테이너 이미지 ID가 방금 로드한 이미지와 같은지 검증(불일치 시 실패)
- [x] **APK 배포 경로 수정 (`deploy-android-apk.yml`)**: `OCI_APP_DIR`에 `$HOME`/`~`가 글자 그대로 들어오면 `~/$HOME/...`에 배포되던 문제 → 원격에서 선행 `$HOME`/`~`를 실제 홈으로 치환
- [x] **VM 설정 정리**: `server/.env` 백업 후 중복 `COMPOSE_PROFILES`(`local-db` / `py-ai`)를 `local-db,py-ai` 한 줄로 통합, `~/$HOME/refrigerator_manger/server/releases`의 APK·`latest.json`을 실제 releases 경로로 이전
- [x] **운영 전환 배포**: 전환 직전 `pg_dump` 백업 → `main` 배포로 Rust 전환(마이그레이션 `0011` 자동 적용) → 운영 스모크 재검증, 실패 시 FastAPI 이미지(`server-api`)로 롤백

### Phase 35: 여러 개 중 1개 부분 소비 프리셋 (1개 단위)
김 3개 중 1개를 반만 먹은 경우처럼, 전체 비율이 아닌 1개 기준으로 먹은 양을 빠르게 기록합니다. 명세: [02-storage-and-inventory.md](../03-features/02-storage-and-inventory.md) 부분 소비 절. 기존 소비 카드 안의 작은 변경이라 Stitch 시안은 생략합니다.
- [x] **설계 문서 선 업데이트 및 Phase 35 등록** (`02-roadmap.md`, `02-storage-and-inventory.md`)
- [x] **Android 구현**: 프리셋 계산을 순수 함수(`domain/item/ConsumePresets.kt`)로 분리, `PartialConsumeInlineCard`에 `1{단위} 기준` 줄 추가 및 전체 기준 이름 구분
- [x] **검증**: 프리셋 단위 테스트(`ConsumePresetsTest` 6개), Gradle 8.12 `testDebugUnitTest`·`assembleDebug` 통과

### Phase 36: 품목 묶음(로트) — 유통기한·개봉 상태별 수량 관리
같은 품목이라도 유통기한이 다르거나 일부만 개봉한 경우를 한 품목 안의 묶음으로 관리합니다. 명세: [06-item-lots.md](../03-features/06-item-lots.md). 작업은 Herdr 멀티 에이전트로 `server/`(서버 에이전트)와 `android/`(Android 에이전트)를 나눠 병렬 진행하고, 리드가 계약 문서·Stitch 시안·통합 검증을 맡습니다.
- [x] **설계 문서 선 업데이트 및 Phase 36 등록** (`06-item-lots.md` 신설, `03-database-erd.md`, `04-api-spec.md`, `02-storage-and-inventory.md`, `README.md`)
- [x] **Stitch 시안**: 품목 상세 시트 묶음 섹션(`3d0c40f1f2c947bea2df7bd3a3ab99f4`), 등록 탭 묶음 행·개봉 다이얼로그(`1c4da1b211fd4c6dbb30bc0db8686412`)
- [x] **서버 구현 (`server/`)**: 마이그레이션 `0012_add_item_lots`(PostgreSQL·SQLite, 백필), 품목 캐시 재계산, `ItemResponse.lots`(N+1 없음), 품목 생성 `lots[]`·수정 호환 규칙·소비 `lot_id`/FIFO, 묶음 추가·수정·소비·개봉(분할)·폐기 API, 활동 이력, 통합 테스트(SQLite + PostgreSQL)
- [x] **Android 구현 (`android/`)**: DTO·API·Room(묶음 JSON, DB 버전 증가)·Repository·ViewModel, 품목 카드 배지, 상세 시트 묶음 섹션·묶음 소비(Phase 35 프리셋)·개봉/수정/폐기·묶음 추가, 등록 탭 묶음 행, 알림 문구, 단위 테스트
- [x] **통합 검증**: `cargo fmt/clippy/test` SQLite·PostgreSQL(PR #5 CI), Gradle `testDebugUnitTest`(143개)·`assembleDebug`, 운영 DB 복제본 리허설(브랜치 이미지 로컬 빌드 → VM, 마이그레이션 `0012` 적용, 백필 품목 14 = 묶음 14·불일치 0, `scripts/e2e_api.py` 65/65 통과)

### Phase 37: 운영 점검 정리 — DB 자동 백업 실가동, 밀린 체크 정리
Phase 36 배포 후 운영 VM 점검에서, Phase 12에 완료로 체크된 일일 DB 백업(`scripts/backup_db.sh`)이 실제로는 등록되지 않았던 것을 확인했습니다(VM에 `cron` 미설치, 백업 0건). 백업을 실제로 돌게 하고 복원까지 확인합니다.
- [x] **DB 자동 백업 실가동**: `cron` 대신 systemd 타이머(`scripts/systemd/fridge-db-backup.{service,timer}`, 매일 03:30 KST·`Persistent=true`)로 등록, 수동 1회 실행 성공 (`~/fridge_backups/`, 14일 보관). 절차: [01-backend-setup.md](../04-guides/01-backend-setup.md) 6.6
- [x] **복원 리허설**: 최신 백업을 임시 DB에 복원 → 오류 0건, 주요 테이블 행 수 운영과 일치(users 2, households 2, items 14, item_lots 14, activity_logs 31) 후 임시 DB 삭제
- [x] **Phase 29 밀린 체크 정리**: 서버 검증·운영 반영 확인 (위 Phase 29 참고)
- [x] **VM `.env` 중복 키 정리**: `SITE_ADDRESS`(앞의 `:80` 줄)·`AI_MENU_MODE`(뒤의 같은 값 줄) 삭제, 실효값은 그대로(`docker compose config`로 확인), 백업 `~/env-backup-*` 보관
- [x] **무료 티어 리소스 점검** (E2.1.Micro, 19일 가동): 부하 0.3, RAM 사용 가능 592MB/952MB(스왑 250MB 사용), 디스크 15G/45G(34%), 네트워크 19일 누적 수신 3.3GB·송신 1.9GB, 컨테이너 메모리 api 8MiB·postgres 48MiB·ai-worker 18MiB. Supabase 미사용이라 7일 일시정지 대상 아님. OCI 유휴 회수 정책(CPU 사용률이 낮은 Always Free 인스턴스)은 위험으로 남음 → 아래 원격 백업 항목
- [x] **배포 이미지·빌드 캐시 자동 정리**: 배포마다 `fridge-server`(169MB)·`fridge-ai-worker`(738MB) `<sha>` 태그와 빌드 캐시(8.2GB, 회수 가능 6.9GB)가 쌓이던 문제 — `deploy-server.yml` 배포 성공 후 이미지별 최신 `<sha>` 태그 3개만 남기고(현재 + 롤백용 2개, `latest`·FastAPI 롤백 이미지 유지) 7일 지난 빌드 캐시 삭제. VM에서 삭제 대상 미리보기로 확인
- [ ] **원격(VM 밖) 백업**: 백업이 VM 디스크에만 있어 인스턴스 회수·디스크 손상 시 함께 사라짐 → 2026-12-14 사용자 결정으로 **OCI Object Storage**로 진행, Phase 40에서 구현
- **보류 — ampere-watcher 설정** *(2026-12-14 사용자 결정으로 할 일 목록에서 제외. 서비스 코드·Compose 구성은 그대로 두며, 재개 시 `config.toml`의 `fingerprint` 형식 오류(OCI API 키 지문)부터 해결)*

### Phase 38: 다시 산 품목을 기존 품목의 묶음으로 합치기
Phase 36에서 범위 밖으로 둔 부분입니다. 같은 김을 다시 사 오면 지금은 새 품목이 하나 더 생겨 목록에 `김`이 두 줄로 보입니다. 장보기 `냉장고에 넣기`와 등록 탭에서 같은 이름의 품목이 이미 있으면 **그 품목의 새 묶음으로 추가**할 수 있게 합니다. 명세: [06-item-lots.md](../03-features/06-item-lots.md) 4.12·5.3, [04-shopping-list.md](../03-features/04-shopping-list.md). 작업은 Phase 36처럼 Herdr 멀티 에이전트(`server/`·`android/`)로 나눠 진행합니다.
- [x] **설계 문서 선 업데이트 및 Phase 38 등록** (`02-roadmap.md`, `06-item-lots.md`, `04-shopping-list.md`, `04-api-spec.md`)
- [x] **Stitch 시안**: `냉장고에 넣기` 시트의 `기존 품목에 묶음으로 추가` 행, 등록 탭의 같은 이름 품목 안내 카드(`8d9fd19f6e634b3481e011ea4d0dcca8`)
- [x] **서버 구현 (`server/`)**: `move-to-inventory` 원소에 `merge_into_item_id`(선택), 단위 불일치 `409 MERGE_UNIT_MISMATCH`, 기한 없는 품목에 기한 `422`, 응답 `merged_item_ids`, 이력 `LOT_ADDED`(`source: SHOPPING`), 통합 테스트 3개(SQLite + PostgreSQL, PR #7 CI 통과), `scripts/e2e_api.py` 합치기 시나리오(8a)
- [x] **Android 구현 (`android/`)**: 같은 품목 찾기 순수 함수(이름 정규화·단위 일치), `냉장고에 넣기` 행별 합치기 스위치(기본 켬)·후보 선택, 등록 탭 안내 카드 → 묶음 추가(`POST .../lots`, 중간 실패 시 추가된 행 제거로 재시도 중복 방지), 등록 탭 단위 미수정 시 이름만으로 찾기, 단위 테스트 36개 추가(총 179개 통과)·`assembleDebug` 성공
- [x] **통합 검증**: `cargo fmt/clippy/test` SQLite·PostgreSQL(PR #7 CI), Gradle `testDebugUnitTest`(179개)·`assembleDebug`, 운영 DB 복제본 리허설(브랜치 이미지 → VM, 묶음 정합성 불일치 0, `scripts/e2e_api.py` 73/73 — 합치기 시나리오 8개 포함)

### Phase 39: Android 클라이언트 ↔ Rust 서버 계약 E2E (Android SDK 없이 JVM 실행)
Phase 5의 `Android ↔ 백엔드 ↔ PostgreSQL 종단간 연동 검증` 중 **앱 네트워크 계층** 부분을 자동화합니다. 지금까지의 API E2E(`scripts/e2e_api.py`)는 Python으로 서버만 검증해서, 앱의 Kotlin DTO가 실제 서버 응답을 받아들이는지(필수 필드 누락·타입 불일치 시 `SerializationException`)는 확인되지 않았습니다. 앱 원본 `ApiService.kt`·`Dtos.kt`를 그대로 JVM에서 컴파일해 실행 중인 서버에 붙입니다. 앱 소스는 바꾸지 않습니다.
- [x] **도구 추가 (`tools/android-api-contract/`)**: 앱과 같은 Retrofit 2.11·kotlinx.serialization 1.7.3·`Json { ignoreUnknownKeys; coerceInputValues }` 설정. 인증·가구/초대/참여·카테고리·보관 장소·품목·사진 업로드·묶음(추가/소비/개봉 분할/수정/폐기)·변경 이력·장보기·`냉장고에 넣기`(새 품목 + Phase 38 합치기)·AI 메뉴(stub, 비동기 폴링·부족 재료 장보기 추가)·진단·의견·로그아웃 후 refresh 차단 — 앱 `ApiService` 메서드 전부를 호출하는 86개 검증
- [x] **검증**: 로컬 `fridge-server`(main `9d4a632`) SQLite·PostgreSQL 16 각각 **86/86 통과**. 절차: [03-testing-strategy.md](../04-guides/03-testing-strategy.md) 4.6
- [ ] **실기기/에뮬레이터 화면 E2E**: Room 캐시·UI·WorkManager까지 포함한 종단간 확인 *(Android SDK·KVM 필요 — 이 세션 환경에서는 불가)*
- [x] **오프라인/지연 Room 폴백 검증**: Robolectric 테스트로 완료 (Phase 43)

### Phase 40: DB 백업 원격 복사 — OCI Object Storage
Phase 37에서 남긴 `원격(VM 밖) 백업`입니다. 매일 만드는 로컬 백업(`~/fridge_backups/`)을 OCI Object Storage(Always Free 20GB) 버킷에도 복사해, VM이 회수되거나 디스크가 망가져도 백업이 남게 합니다. VM에는 버킷 단위 **쓰기 전용 PAR** URL 하나만 두고 `curl`로 올립니다(OCI SDK·API 키 불필요, 유출돼도 읽기·삭제 불가). 절차: [01-backend-setup.md](../04-guides/01-backend-setup.md) 6.7
- [x] **설계 문서 선 업데이트 및 Phase 40 등록** (`02-roadmap.md`, `01-backend-setup.md` 6.7, `02-oci-always-free-infra.md`)
- [x] **업로드 스크립트 (`scripts/upload_backup_oci.sh`)**: PAR 파일(`~/.config/fridge/oci_backup_par_url`, 600) 또는 `OCI_BACKUP_PAR_URL`, 객체 이름 `db/<파일명>`, `Content-MD5` 검증, 최대 4회 재시도, PAR 미설정 시 건너뜀(0)·실패 시 1, 로그에 토큰 미기록
- [x] **백업 스크립트 연동 (`scripts/backup_db.sh`)**: 로컬 백업·로테이션 후 원격 복사, 실패해도 로컬 백업 유지
- [x] **테스트**: `scripts/tests/test_upload_backup_oci.py` 7개(가짜 PAR 서버 — 경로·본문·MD5, 미설정 건너뜀, 일시 오류 재시도, 최대 횟수 실패, 잘못된 PAR 거부, 끝 `/` 보정, 파일 없음) 통과, Android 워크플로의 `scripts/tests` 단위 테스트 단계에서 함께 실행
- [x] **자동 설정 워크플로 (`setup-oci-backup.yml` + `scripts/oci_backup_setup.py`)**: 수동 실행 시 VM에서 ampere-watcher 이미지·OCI 키(지문은 개인 키에서 재계산, config 읽기 전용)로 버킷 생성/확인 → 수명 주기 규칙 → 쓰기 전용 PAR 1년 발급·VM 저장·이전 PAR 삭제 → 백업 1회 실행·업로드 로그 확인. 설정 스크립트 단위 테스트 9개(가짜 OCI 클라이언트, 지문=openssl 대조) 통과
- [x] **자동 설정 1차 실행 (2026-12-14, PR #9 머지 후)**: VM에 ampere-watcher `config.toml`은 있으나 개인 키 `oci_api_key.pem`이 없어 OCI 호출 전에 실패 — OCI 리소스 변경 없음(VM에 빈 `~/.config/fridge/` 폴더만 생성)
- [x] **대안 경로**: 콘솔에서 만든 PAR을 GitHub Secret `OCI_BACKUP_PAR_URL`에 넣으면 워크플로가 OCI API 단계 없이 VM에 저장·첫 업로드 확인
- [ ] **운영 실행·첫 업로드 확인** *(사용자: 콘솔 버킷·PAR 생성 + Secret 등록 → 워크플로 재실행)*
- [ ] **원격 백업 복원 리허설**: 버킷 객체를 내려받아 임시 DB에 복원, 행 수 운영과 비교

### Phase 41: `오늘 메뉴` 화면 단순화
추천을 여러 번 받으면 `오늘 메뉴` 탭이 길고 복잡해진다는 사용 의견(2026-12-14)에 따른 화면 정리입니다. 추천 결과 위의 카드 3장을 조건 카드 하나로 줄이고, 메뉴 카드는 접힌 요약 행으로 보여 줍니다. 서버·API·데이터 모델은 바꾸지 않습니다. 명세: [05-ai-menu-recommendation.md](../03-features/05-ai-menu-recommendation.md) 4.1
- [x] **설계 문서 선 업데이트 및 Phase 41 등록** (`02-roadmap.md`, `05-ai-menu-recommendation.md` 4.1, `05-ui-design-guidelines.md`)
- [ ] **Stitch 시안 확정**: `오늘 메뉴 (단순화)` — 조건 카드(요약 한 줄 + 추천 버튼), `최근 추천` 시각 칩, 펼친 메뉴 카드 1개 + 접힌 메뉴 카드 2개 *(2026-12-14 생성 요청 — 응답이 60초 제한으로 끊겨 Screen ID 미확인, 사용자 확인 대기)*
- [x] **Android 구현 (`android/`)** *(2026-12-14 구현 지시 후 착수)*:
  - [x] 조건 카드 축소: 요약 한 줄 + `조건 변경` + `메뉴 추천받기`. 주재료 선택·`냉장고에 있는 재료로만 추천`·`AI 엔진 선택`을 `추천 조건 설정` 시트로 이동
  - [x] `무료 AI 잔여 사용량` 카드 삭제, 잔여 적음(`LOW`)일 때만 한 줄 안내
  - [x] `최근 추천` 칩을 받은 시각으로 표기(오늘/어제/날짜), 추천 메타 한 줄로 축소
  - [x] 메뉴 카드 접기/펼치기(기본 첫 메뉴만 펼침, 한 번에 하나), 접힌 요약 줄(조리 시간·보유 재료 수·부족 수 또는 `장보기 불필요`)
  - [x] 부족 재료 한 행 표시(체크박스·이름·필요량·최저가), 행을 누르면 매장별 가격 펼침, 예상 금액 한 줄
  - [x] `이번 추천 사용량` 줄 삭제(사용량 시트 `최근 실행 내역`으로 대체)
  - [x] 순수 함수 단위 테스트: 조건 요약 줄, 추천 시각 라벨, 메뉴 요약 줄, 재료별 최저가 선택
- [x] **검증**: Gradle 8.12 `testDebugUnitTest`(191개 통과, 신규 `TodayMenuSummaryLogicTest` 12개)·`assembleDebug` 성공
- [ ] **에뮬레이터/실기기 화면 확인** *(이 세션 환경에는 KVM이 없어 에뮬레이터를 띄울 수 없음)*

### Phase 42: `전체` 탭 메뉴 묶음 제목
Phase 8 시안 대조(2026-12-14)에서 `다음 UI 작업 때 반영 검토`로 남긴 항목입니다. 시안(`4b72cc33…`)처럼 메뉴 묶음 카드 3개 위에 작은 제목을 붙여 묶음의 의미를 알 수 있게 합니다. ([UI 디자인 지침 2.1](../04-guides/05-ui-design-guidelines.md))
- [x] **Android 구현**: `FamilyAndSettingsScreen.kt` `SettingsMenuGroupCard`에 제목(`냉장고 및 장보기 관리`·`가족 및 알림`·`지원 및 진단`, 화면 낭독기 제목 표시 포함) 추가
- [x] **검증**: Gradle 8.12 `testDebugUnitTest`(191개)·`assembleDebug` 통과
- [ ] **에뮬레이터/실기기 화면 확인** *(KVM 없음 — Phase 41과 함께 확인)*
- 범위 제외: 카드 좌우 여백 16dp → 20dp. 다른 탭 카드도 모두 16dp라 한 탭만 바꾸면 어긋나므로, 바꾼다면 전체 탭을 한 번에 바꾸는 별도 작업으로 둡니다.

### Phase 43: 오프라인·지연 상황 Room 캐시 폴백 검증
Phase 5·39에 남아 있던 `오프라인/지연 Room 폴백 검증`입니다. 서버에 닿지 않거나 응답이 늦을 때, 이미 받아 둔 목록이 지워지지 않고 화면에 계속 나오는지를 자동 테스트로 확인합니다. 절차: [03-testing-strategy.md](../04-guides/03-testing-strategy.md) 3.3
- [x] **테스트 환경**: Robolectric 4.14.1·`androidx.test:core` 추가(`testImplementation`), `unitTests.isIncludeAndroidResources = true`. 에뮬레이터 없이 `testDebugUnitTest`에서 실행
- [x] **`OfflineCacheFallbackTest` 10개**: 실제 `FridgeRepository` + 메모리 Room + 앱과 같은 Retrofit/Json 설정, 서버는 MockWebServer
  - 서버 연결 불가: 동기화는 실패하고 품목·보관 장소(목록/트리)·장보기·카테고리 캐시는 그대로 조회됨
  - 캐시가 빈 첫 실행 + 오프라인: 오류 대신 빈 목록
  - 응답 지연(읽기 시간 초과), 응답 본문 중간 끊김, `503`/`500`, 필수 필드가 빠진 응답: 캐시 유지
  - 오프라인 중 수량 변경: 실패하고 캐시 값은 그대로
  - 실패 후 다음 성공 동기화에서 캐시 교체, 한 가구의 실패가 다른 가구 캐시에 영향 없음
- [x] **찾은 문제 수정 — 오프라인 오류 문구**: 변경 동작(수량 변경·장보기 추가 등)이 오프라인에서 실패하면 OkHttp 영문 내부 문구(`Unable to resolve host ...`, `timeout`)가 그대로 화면에 나왔음 → `NetworkErrorMessages`로 `네트워크 연결을 확인한 뒤 다시 시도해 주세요.` / `서버 응답이 지연되고 있어요. 잠시 후 다시 시도해 주세요.` 표시. `MainViewModel`의 `it.message ?: "..."` 9곳과 로그인 실패 문구를 `readableError`로 통일(서버 오류 메시지도 함께 표시됨). 단위 테스트 3개
- [x] **검증**: Gradle 8.12 `testDebugUnitTest` 204개 통과·`assembleDebug` 성공
- [x] **CI 실패 수정 (2026-12-14)**: PR 검사 두 번째 실행에서 Robolectric이 테스트 중 Maven Central에서 프레임워크 jar를 내려받다 실패(`MavenArtifactFetcher` `IOException`, 10개 전부 실패) → Gradle이 jar(SDK 34·35)를 의존성으로 받아 오프라인 모드로 넘기도록 변경(`copyRobolectricAndroidAll`)
- 범위 밖: 화면(Compose)·WorkManager까지 포함한 실기기 E2E (Phase 39 항목 유지)

### Phase 44: PR 단계 Android·스크립트 자동 검사
Android 앱과 `scripts/` 변경은 `main`에 올라간 뒤(`deploy-android-apk.yml`)에야 테스트가 돌아, PR에서는 아무 검사도 실행되지 않았습니다(PR #12에서 확인). 머지 전에 문제를 잡도록 PR 검사를 추가합니다. 절차: [03-testing-strategy.md](../04-guides/03-testing-strategy.md) 4.2
- [x] **워크플로 추가 (`.github/workflows/pr-check.yml`)**: `android/**`·`scripts/**` 변경 PR에서 `scripts/tests` 단위 테스트, `testDebugUnitTest`, `assembleDebug` 실행. 배포·서명·Secret 미사용, 실패 시 테스트 리포트 업로드
- [x] **첫 실행 확인**: PR #12(`c750092`)에서 `Scripts unit tests`·`Android unit tests & debug build` 통과(약 4분). Robolectric 의존성도 GitHub 러너에서 정상 수신
- [x] **Maven Central 요청 제한 대응 (2026-12-14)**: PR 검사(`2a5e25c`)가 Robolectric 프레임워크 jar 다운로드에서 `429 Too Many Requests`로 실패(코드와 무관, PR 실행은 Gradle 캐시를 저장하지 않아 매번 다시 받음) → `android/settings.gradle.kts`에 Maven Central의 Google 미러를 `mavenCentral()` 앞에 추가

### Phase 45: 백업 복원 자동 검증
복원 리허설은 Phase 37에서 수동으로 한 번만 했고, 매일 만들어지는 백업이 실제로 복원되는지는 확인하지 않았습니다. 백업 직후 자동으로 복원해 보도록 합니다. 절차: [01-backend-setup.md](../04-guides/01-backend-setup.md) 6.8
- [x] **검증 스크립트 (`scripts/verify_backup.sh`)**: gzip 무결성 → 임시 DB에 전체 복원 → 필수 테이블(`users`·`households`·`items`) 존재·빈 테이블 확인 → 임시 DB 삭제. 운영 DB는 읽기만
- [x] **백업에 연결 (`scripts/backup_db.sh`)**: PostgreSQL 백업 뒤 검증 실행. 원격 복사가 실패해도 검증은 수행하고, 둘 중 하나라도 실패하면 서비스 실패로 표시. `VERIFY_BACKUP=0`으로 끌 수 있음
- [x] **테스트**: `scripts/tests/test_verify_backup.py` 8개 — 임시 PostgreSQL 16 서버에서 실제 복원(정상, 잘린 파일, 빈 파일, SQL 오류, 테이블 누락, 빈 테이블, 백업 없음, 없는 파일). `scripts/tests` 전체 28개 통과(6개는 `oci` 패키지 없어 건너뜀)
- [ ] **운영 VM 확인**: 배포 후 첫 03:30 KST 실행 뒤 `backup.log`에 `Backup verified by restore` 기록 확인 (Docker 경로는 로컬에서 실행 불가, 테스트는 `psql` 직접 연결 경로로 수행)

### Phase 46: 장보기 구매 체크 오프라인 반영
장보기 목록은 오프라인에서도 보이지만(Phase 43), 체크는 서버 응답을 두 번 기다린 뒤에야 화면에 반영됐고 연결이 끊기면 실패했습니다. 매장 안에서 가장 자주 쓰는 동작이므로 연결과 무관하게 되도록 합니다. 명세: [04-shopping-list.md](../03-features/04-shopping-list.md) 3.1
- [x] **기기 우선 반영 + 대기**: 체크를 Room에 먼저 쓰고 서버에 전송. 연결 문제면 `pendingPurchased`로 대기, 서버 거절이면 되돌림 (`FridgeRepository.setShoppingItemPurchased`, Room 버전 6)
- [x] **재전송**: `getShoppingItems`가 목록을 받기 전에 대기 체크를 먼저 전송. 목록 교체 시 대기 체크 유지, 서버에서 지워진 품목(`404`)은 캐시에서 삭제
- [x] **화면**: 대기 건수 안내 띠(`지금 반영`)와 행의 `반영 대기` 표시. 냉장고 탭 동기화 실패 띠와 같은 모양이라 새 시안은 만들지 않음
- [x] **테스트**: `ShoppingOfflinePurchaseTest` 9개. `testDebugUnitTest` 213개 통과, `assembleDebug` 성공
- [x] **CI 실패 수정 (2026-12-14)**: PR 검사에서 `onlyLastOfflineValueIsSentOnce`가 `ConnectException`으로 1회 실패 — 테스트가 MockWebServer 소켓 끊김(`DISCONNECT_AFTER_REQUEST`) 타이밍에 기대고 있었음. 요청이 서버에 닿기 전에 연결 오류를 던지는 인터셉터로 바꿔 타이밍과 무관하게 함(전체 3회 연속 218개 통과). 앱 코드 변경 없음
- [ ] **실기기 확인**: 비행기 모드에서 체크 → 연결 복구 후 자동 반영, 안내 띠 표시 *(KVM 없음 — Phase 41·42와 함께 확인)*
- 범위 밖: 품목 추가·수정·삭제의 오프라인 대기, 앱을 닫은 동안의 백그라운드 전송

### Phase 47: 연결 복구 시 자동 동기화
Phase 46의 대기 체크와 냉장고 탭의 동기화 실패 표시는, 앱을 켜 둔 채 연결만 돌아온 경우 사용자가 직접 새로고침해야 풀렸습니다. 연결 복구를 감지해 스스로 동기화합니다. 명세: [04-shopping-list.md](../03-features/04-shopping-list.md) 3.1
- [x] **연결 감지 (`NetworkAvailabilityMonitor`)**: 기본 네트워크의 인터넷 연결 여부를 Flow로 제공 (`registerDefaultNetworkCallback`, 기존 `ACCESS_NETWORK_STATE` 권한 사용)
- [x] **자동 동기화 (`MainViewModel`)**: 끊겼다 돌아온 순간에만, 보내지 못한 장보기 체크나 동기화 실패 표시가 있을 때만 1.5초 뒤 `refreshAll`. 시작 화면이 연결 실패 상태면 연결 확인 재시도
- [x] **테스트**: `ReconnectSyncTest` 5개. `testDebugUnitTest` 218개 통과, `assembleDebug` 성공
- [ ] **실기기 확인**: 비행기 모드 해제 후 안내 띠가 저절로 사라지는지 *(KVM 없음 — Phase 46과 함께 확인)*
- 범위 밖: 앱을 닫은 동안의 백그라운드 전송(WorkManager)

### Phase 48: 만료된 로그인 토큰·초대 코드 정리
`refresh_tokens`는 앱이 토큰을 갱신할 때마다 행이 하나씩 늘고, 만료·폐기된 행과 만료된 `invite_codes`를 지우는 곳이 없어 계속 쌓였습니다. 기존 주기 정리 작업에 추가합니다. 명세: [03-database-erd.md](../02-architecture/03-database-erd.md) 4.1·4.2
- [x] **정리 함수 (`server/src/services/auth_cleanup.rs`)**: 만료 후 7일이 지난 리프레시 토큰·초대 코드 삭제. 폐기됐지만 만료 전인 토큰은 재사용 탐지용으로 유지
- [x] **주기 작업 연결 (`server/src/jobs.rs`)**: 미디어·진단 리포트·AI 사용량 정리와 같은 주기로 실행(운영 환경). 새 환경 변수·마이그레이션 없음
- [x] **테스트**: `tests/auth_security.rs` 3개(오래 만료된 토큰만 삭제, 폐기·미만료 토큰 유지, 오래 만료된 초대 코드만 삭제). `cargo fmt`·`clippy -D warnings` 통과, `cargo test` SQLite·PostgreSQL 16 모드 각각 227개 통과
- [ ] **운영 확인**: 배포 후 서버 로그의 `Cleaned N expired refresh token(s)` 기록 확인 (첫 실행에서 그동안 쌓인 행이 한 번에 삭제됨)

### Phase 49: PR 검사 Robolectric jar 다운로드 요청 제한(429) 대응
PR #12 검사 재실행에서 Gradle이 Maven Central에서 Robolectric 프레임워크 jar를 받다가 `429 Too Many Requests`로 실패했습니다(`copyRobolectricAndroidAll`, 테스트 실행 전 중단). 코드 문제가 아니라 외부 요청 제한이므로, 매번 받지 않도록 캐시하고 실패하면 다시 시도합니다.
- [x] **캐시**: `pr-check.yml`·`deploy-android-apk.yml`에 `~/.gradle/caches/modules-2/files-2.1/org.robolectric`를 `libs.versions.toml` 해시 키로 캐시(`actions/cache@v4`)
- [x] **재시도**: 테스트 전에 `:app:copyRobolectricAndroidAll`만 먼저 실행하고, 실패하면 30·60·90초 간격으로 최대 4회 시도
- [x] **CI 확인**: PR #13(`6a6f9a1`)에서 `Android unit tests & debug build` 통과(jar 받기 첫 시도 성공, 약 4분)

### Phase 50: 서버 입력 검증·로그인 잠금 보완
코드 점검(2026-12-14)에서 확인한 입력 검증 빈틈입니다. 모두 잘못된 값이 들어오면 PostgreSQL에서 `500`이 나거나 의미 없는 데이터가 저장되는 문제입니다. API 스펙: [04-api-spec.md](../02-architecture/04-api-spec.md)
- [x] **수량 검증 통일**: 품목 생성·수정(`routes/items.rs`), 장보기 생성·수정(`routes/shopping_items.rs`)이 `quantity <= 0`만 확인해 `0.004`처럼 소수 둘째 자리 반올림 후 `0.00`이 되는 값을 받았고, 상한이 없어 `NUMERIC(10,2)` 범위를 넘으면 PostgreSQL에서 `500`. 묶음 입력(`lots.rs`)과 같은 기준(반올림 후 `> 0`, `<= 99,999,999.99`)으로 통일하고 묶음 합계도 상한 확인 → `422`. 공통 함수 `quantity_rule`·`check_quantity`·`check_quantity_total`(`routes/items/common.rs`)을 품목·장보기·묶음 추가·수정이 함께 사용. 장보기 수량도 반올림한 값으로 저장
- [x] **정렬 순서 범위**: 보관 장소·카테고리 `sort_order`가 i64로 받아져 `INTEGER` 범위를 넘으면 `500` → 범위 밖이면 `422` (`check_sort_order`). 카테고리 자동 순서(최댓값 + 1)도 범위 안으로 맞춤
- [x] **품목 검색어**: `q` 길이 상한(100자)과 `LIKE` 와일드카드(`%`·`_`·`\`) 이스케이프 — `q=%`가 모든 품목에 맞던 문제. 100자 초과는 자르지 않고 `422 string_too_long`(다른 쿼리 문자열 검증과 같은 방식), `ESCAPE '\'`로 SQLite·PostgreSQL 공통
- [x] **로그인 잠금 카운터 초기화**: 잠금(`locked_until`)이 끝난 뒤에도 실패 횟수가 남아 한 번만 틀려도 다시 15분 잠기던 문제 → 잠금 만료 후 첫 실패는 1회로 다시 셈
- [x] **테스트**: `tests/input_validation.rs` 6개(품목 수량, 묶음 수량·합계, 장보기 수량, `sort_order`, 검색어, 잠금 만료 후 카운터) + 단위 테스트 보강(`escape_like`·상한 상수). `cargo fmt`·`clippy -D warnings` 통과, `cargo test` SQLite·PostgreSQL 16 모드 각각 233개 통과(1개 무시는 기존과 같음)

### Phase 51: PostgreSQL 동시 요청 안전성
운영 DB(PostgreSQL, READ COMMITTED)에서는 같은 품목에 대한 동시 요청이 직렬화되지 않습니다(SQLite는 `BEGIN IMMEDIATE`로 직렬화). 두 기기에서 동시에 소비하거나 `입고` 버튼을 두 번 누르는 경우를 막습니다.
- [x] **품목 행 잠금**: 수량을 읽고 쓰는 소비(FIFO)·묶음 변경 경로에서 PostgreSQL일 때 `SELECT … FOR UPDATE`로 품목 행을 먼저 잠금(`menu_recommendations.rs`의 기존 방식 사용) — `items.rs` `get_item_for_update`: 품목 수정·소비·폐기·삭제, 묶음 추가·수정·소비·개봉(분할)·폐기, 장보기 합치기 입고
- [x] **장보기 → 냉장고 중복 입고 방지**: `냉장고에 넣기`에서 장보기 행 `DELETE`가 1행을 지우지 못하면 롤백하고 `409` — 품목을 만들기 전에 장보기 행을 먼저 지우고, 0행이면 `409 SHOPPING_ITEM_ALREADY_MOVED`
- [x] **가입 인원 상한 경합**: 가입 시 사용자 수를 센 뒤 삽입하는 사이의 경합 → 같은 트랜잭션에서 삽입 후 다시 세어 상한 초과면 롤백(`REGISTRATION_CLOSED`) — 구현 시 변경: READ COMMITTED에서는 삽입 후 다시 세어도 서로의 미커밋 행이 보이지 않아 막지 못하므로, PostgreSQL에서 `pg_advisory_xact_lock`으로 가입 트랜잭션을 직렬화(SQLite는 `BEGIN IMMEDIATE`로 이미 직렬화)
- [x] **테스트**: PostgreSQL 모드(`TEST_PG_URL`) 동시 요청 테스트(동시 소비 2건 → 수량 정확, 동시 입고 2건 → 품목 1개) — `server/tests/concurrency.rs` 4개(품목 소비, 묶음·FIFO 혼합 소비, 중복 입고, 동시 가입 4명 → 2명). 수정 전 코드에서는 PostgreSQL에서 실패 확인. SQLite·PostgreSQL 각 231개 통과

### Phase 52: 유통기한 알림 시각 변경 반영·알림 권한 안내 (Android)
코드 점검(2026-12-14)에서 확인한 알림 문제입니다. 명세: [03-expiry-notification.md](../03-features/03-expiry-notification.md)
- [x] **알림 시각 변경 반영**: `ExpiryCheckWorker` 예약이 `ExistingPeriodicWorkPolicy.UPDATE`라, 한 번 실행된 뒤에는 첫 실행 기준 24시간 주기가 유지되어 알림 시각을 바꿔도 반영되지 않을 수 있었고, `refreshAll`마다 다시 예약됨 → 예약한 시·분을 저장해 바뀌었을 때만 다시 예약(`CANCEL_AND_REENQUEUE`), 같으면 `KEEP` — `DataStore` `scheduled_hour`·`scheduled_minute`, `ExpiryCheckScheduler`. 대기 중인 작업이 없거나 저장된 시각이 없을 때도 다시 예약, 끄기·로그아웃 시 저장 시각 삭제
- [x] **알림 권한 안내**: Android 13+에서 권한을 거부하면 설정에서 알림을 켜도 아무 안내 없이 알림이 오지 않음 → `전체` 탭 알림 설정에 권한 상태와 `권한 허용`(또는 시스템 설정 열기) 버튼, 알림을 켤 때 권한 요청. 알림을 보내지 못한 날은 `lastNotifiedDate`를 기록하지 않음 — 시트 안 한 줄 안내(`NotificationPermissionNotice`, 새 화면이 아니라 Stitch 시안 없음), 시스템 설정에서 알림을 끈 경우(`areNotificationsEnabled() == false`)도 `설정 열기`로 안내, 화면 복귀 시 다시 확인. `NotificationHelper.showExpirySummary`가 보냈는지 `Boolean` 반환
- [x] **테스트**: 예약 지연 계산·알림 대상 필터를 순수 함수로 분리해 단위 테스트, 예약 정책(시각 변경 시만 재예약) 테스트 — `ExpiryAlertScheduleTest` 12개, `NotificationPermissionStateTest` 6개(순수 JVM 18개 통과), `ExpiryCheckSchedulerTest` 5개(Robolectric + `work-testing`, 컴파일만 확인). `compileDebugUnitTestKotlin`·`assembleDebug` 성공
- [x] **전체 테스트 실행**: 작업 환경에서 Maven Central `429`로 Robolectric jar(`android-all-instrumented`)를 받지 못해 `testDebugUnitTest` 전체(`ExpiryCheckSchedulerTest` 포함)는 미실행 → PR 검사(CI)에서 확인 → **PR #13 CI(`0b8404a`)에서 `testDebugUnitTest` 전체·`assembleDebug` 통과 (2026-12-14)**
- [ ] **실기기 확인**: 알림 시각 변경 후 다음 날 새 시각에 알림, 권한 거부·다시 묻지 않음·시스템 설정 끄기별 안내와 버튼 동작 (KVM 없어 미실시)

### Phase 53: 화면 상태·오류 처리 정리 (Android)
코드 점검(2026-12-14)에서 확인한, 사용자에게 잘못된 정보가 보이는 문제들입니다. 명세: [01-auth-and-household.md](../03-features/01-auth-and-household.md) 1.2, [02-storage-and-inventory.md](../03-features/02-storage-and-inventory.md) 2.3·2.4, [05-ai-menu-recommendation.md](../03-features/05-ai-menu-recommendation.md) 4
- [x] **AI 메뉴 폴링 취소 오류**: 가구 전환·로그아웃으로 폴링을 취소하면 `CancellationException`이 실패로 처리되어 새 화면에 오류 카드·안내가 뜨던 문제 → 취소는 오류로 처리하지 않음. 취소를 다시 던지는 `runCatchingCancellable`(블록 안 `withTimeout` 시간 초과만 실패)을 만들어 `MainViewModel`의 `runCatching` 전체에 적용
- [x] **품목 동작 오류 문구**: 수량 변경·소비·폐기·이동·초대 코드 생성 실패 시 OkHttp 영문 문구나 `HTTP 409`가 그대로 보이던 문제 → `readableError`로 통일(문구 결정은 `NetworkErrorMessages.userMessage`로 분리, 서버 메시지 없는 HTTP 오류는 기본 문구). 소비 성공 후 변경 이력 새로고침 실패를 소비 실패로 표시하던 문제 분리(폐기·수량 변경·이동도 같게)
- [x] **세션 만료 정리**: 토큰 갱신이 거절되면 토큰만 지워져 이전 계정의 화면 데이터(변경 이력·메뉴·의견 등)가 남던 문제 → 로그아웃과 같은 정리 + `로그인이 만료되었어요. 다시 로그인해 주세요.` 안내. 로그아웃 시 `기능 의견` 목록도 비움 (`TokenAuthenticator` → `SessionEvents` → `MainViewModel.clearSession`, 새 토큰 저장 실패로 토큰을 지운 경우 포함)
- [x] **D-day 날짜 갱신**: 앱을 켜 둔 채 자정(KST)을 넘기면 D-day·임박 개수가 갱신되지 않던 문제 → 화면 복귀(`ON_START`) 시 날짜 다시 계산(`KstToday`를 품목 Flow에 묶음). `+N일` 빠른 입력(등록·수정·`냉장고에 넣기`)과 AI 사진 인식 프롬프트 날짜도 기기 시간대 대신 KST 기준
- [x] **가구 전환 시 필터 초기화**: 다른 가구로 바꿔도 이전 가구의 보관 장소·카테고리·검색 필터가 남아 목록이 비어 보이던 문제 → `InventoryScreen` 필터 상태를 가구 ID 기준으로 초기화
- [x] **테스트**: 단위 테스트 18개 추가(`RunCatchingCancellableTest` 5, `KstTodayTest` 3, `NetworkErrorMessagesTest` +5, `AuthNetworkTest` +4, `OfflineCacheFallbackTest` +1). `compileDebugUnitTestKotlin`·`assembleDebug` 성공. `testDebugUnitTest` 실행은 Maven Central `429`로 Robolectric jar(`android-all-instrumented`, `nativeruntime-dist-compat`)를 받지 못해 로컬에서 못 함 → PR 검사(CI)에서 확인 필요(예상 236개 = 218 + 18) → **PR #13 CI(`0b8404a`)에서 `testDebugUnitTest` 전체·`assembleDebug` 통과 (2026-12-14)**
- [ ] **실기기 확인**: 가구 전환 중 AI 추천 → 오류 카드 없음, 리프레시 토큰 폐기 후 세션 만료 안내·로그인 화면 복귀, 자정 넘긴 뒤 복귀 시 D-day 변경, 가구 전환 시 필터 초기화 *(KVM 없음 — Phase 46·47과 함께 확인)*

### Phase 54: 월별 통계 기준 시각 분리·API 스펙 누락 보완 (서버)
코드 점검(2026-12-14)에서 확인한 항목과 Phase 50에서 남긴 항목입니다.
- [x] **월별 통계 기준 시각**: 소비·폐기 통계(`GET /items/stats`)가 `updated_at`으로 월을 나눠, 사진 정리 작업(소비 30일 뒤)·카테고리 삭제·보관 장소 삭제(`move`)·완료된 품목 수정만으로 과거 품목이 이번 달로 옮겨지던 문제 → `finished_at` 컬럼 추가(소비·폐기될 때 기록, 기존 행은 `updated_at`으로 채움), 통계는 `finished_at` 기준. PostgreSQL·SQLite 마이그레이션 — `0013_add_item_finished_at`. 품목 저장(`write_item`) 한 곳에서 상태가 완료 상태로 바뀔 때만 기록하고 `ACTIVE`로 돌아가면(묶음 추가·장보기 입고 합치기) 지움. 백필은 `updated_at`으로 채운 뒤 활동 기록의 마지막 소비·폐기 시각이 있으면 그 값으로 보정(이미 밀린 운영 데이터 복구). 사진 정리 보관 기간 기준도 `finished_at`으로 변경. API 응답에는 노출하지 않음
- [x] **소비·개봉 수량 검증**: 소비(`consume`)·개봉 분할 `amount`도 Phase 50 수량 기준(반올림 후 `> 0`, 상한) 적용 — 품목 소비(`lot_id` 지정 포함)·묶음 소비 `amount`, 묶음 개봉 `quantity`가 `check_quantity`를 쓰고 반올림한 값으로 처리(이전에는 `0.004`가 통과해 0만큼 소비한 이력이 남음)
- [x] **API 스펙 누락 보완**: `GET /items/stats`, `POST /auth/dev-login`, `PUT /media/upload/{key}`·`GET /media/{key}`(오류 코드 `INVALID_MEDIA_KEY`·`MEDIA_FILE_TOO_LARGE` 413·`INVALID_MEDIA_FORMAT`)를 `04-api-spec.md`에 추가
- [x] **테스트**: 통계 회귀 테스트(정리 작업·카테고리 삭제 뒤에도 월별 통계 불변), `cargo test` SQLite·PostgreSQL — `inventory_hardening.rs`에 2개(과거 달로 되돌린 품목에 사진 정리·카테고리 삭제·보관 장소 `move` 삭제·완료 품목 수정 후 통계 불변, `ACTIVE` 복귀 시 `finished_at` 해제 / `0013` 백필이 활동 기록 시각 우선), `input_validation.rs`에 1개(소비·묶음 소비·개봉 수량 반올림·상한). SQLite·PostgreSQL 각 240개 통과

### Phase 55: Room 스키마 보존·보내지 못한 장보기 체크 보호 (Android)
Phase 46부터 Room에 서버로 아직 보내지 못한 장보기 체크(`pendingPurchased`)가 저장되지만, DB는 `fallbackToDestructiveMigration()`·`exportSchema = false`라 다음 스키마 변경 앱 업데이트에서 이 값이 경고 없이 지워집니다. 로그아웃도 `clearAllTables()`로 대기 체크를 그냥 지웁니다.
- [x] **스키마 내보내기**: `exportSchema = true`, Room 스키마 JSON(`android/app/schemas/`)을 저장소에 보관해 다음 버전부터 실제 `Migration`을 작성할 수 있게 함
- [x] **파괴적 마이그레이션 범위 축소**: 스키마 기록이 없는 v1–v5에서 올라올 때만 캐시를 다시 만들고(`fallbackToDestructiveMigrationFrom`), v6 이후는 `Migration` 없이 올리면 빌드·테스트에서 드러나게 함
- [x] **로그아웃 전 대기 체크 전송**: 로그아웃 시 보내지 못한 장보기 체크를 먼저 전송하고, 실패하면 확인 대화상자에서 `보내지 못한 장보기 체크 N건이 사라져요` 안내 후 선택
- [x] **테스트**: `MigrationTestHelper`로 v6 스키마 생성·열기 확인, 로그아웃 전 전송(성공·실패) 단위 테스트, `testDebugUnitTest`·`assembleDebug`
  - 진행(2026-12-14): 테스트 10개 작성, `assembleDebug`·`compileDebugUnitTestKotlin` 성공, 순수 JVM 4개 통과. Robolectric 6개·전체 `testDebugUnitTest`는 Maven Central `429`로 로컬 미실행 — **CI 확인** 후 체크
  - CI 확인(2026-12-14): PR #13 `36bcf64`에서 `testDebugUnitTest` 전체(Robolectric 6개 포함)·`assembleDebug` 통과
- [x] **로그아웃 중 진행 표시 (2026-12-14 추가)**: 대기 체크 전송(가구당 최대 5초) 동안 `전체` 탭 상단 `로그아웃` 버튼을 `정리 중` + 작은 진행 표시로 바꾸고 비활성화, 중복 실행 방지(`MainViewModel.isLoggingOut`). `assembleDebug`·`compileDebugUnitTestKotlin` 통과

### Phase 56: AI 메뉴 작업 시간 제한·사용량 기록·사진 정리 순서 (서버)
2차 코드 점검(2026-12-14)에서 확인한 항목입니다. 명세: [05-ai-menu-recommendation.md](../03-features/05-ai-menu-recommendation.md)
- [x] **작업 전체 시간 제한**: 워커 시간 초과(120초) 뒤 빠른 경로 폴백까지 이어지면 5분을 넘겨 오래된 작업 정리(`STALE_RUNNING_JOB_MINUTES`)가 아직 도는 작업을 `FAILED`로 바꾸고, 이후 원래 작업이 `SUCCEEDED`로 덮어써 하루 한도를 넘겨 두 번 과금될 수 있었음 → 추천 생성 전체를 정리 기준보다 짧은 `tokio::time::timeout`으로 감싸고, 성공·실패 기록은 `status = 'RUNNING'`일 때만 — `AI_MENU_JOB_DEADLINE_SECONDS`(기본 240초, 정리 기준 5분보다 30초 이상 짧게 보정), 초과 시 `FAILED`·`504 AI_TIMEOUT`, 늦은 결과는 저장·활동 기록 없이 `504 AI_JOB_STALE`
- [x] **서버 재시작 뒤 멈춘 작업 정리**: `RUNNING`으로 남은 작업을 해당 가구가 상태를 조회할 때만 정리하던 것을 주기 정리 작업(`jobs.rs`)에서도 정리 — 같은 정리 함수를 가구 조건 없이 사용(`reap_all_stale_running_jobs`)
- [x] **워커 시간 초과 사용량**: 워커가 시간 초과로 끊기면 사용량이 기록되지 않고 예약도 풀려 무료 한도 보호가 실제보다 적게 셈 → 시간 초과 시 예약을 보수적으로 기록(또는 만료까지 유지) — 메모리 예약에 만료가 없어 "기록 후 해제"를 택함: 예약 추정치를 `task_role = TIMEOUT_ESTIMATE`로 `ai_usage_logs`에 기록. 작업 전체 제한 시간으로 중단될 때 풀리지 않은 예약도 같은 방식으로 정산
- [x] **사진 정리 순서**: 사진 파일을 DB 커밋 전에 지워, 커밋이 실패하면 품목이 없는 파일을 가리키던 문제 → 커밋 뒤 파일 삭제 — 삭제 실패는 경고 로그만(고아 파일), 정리 기준 `COALESCE(finished_at, updated_at)` 유지
- [x] **테스트**: 가짜 워커·LLM으로 시간 초과·덮어쓰기 방지·사용량 기록, 사진 정리 실패 시 파일 유지. `cargo test` SQLite·PostgreSQL — 7개 추가(통합 5·단위 2), SQLite·PostgreSQL 16 각 247개 통과. 커밋 자체의 실패는 재현하기 어려워 DB 트리거로 커밋 전 갱신을 실패시켜 확인

### Phase 57: 배포·백업·컨테이너 운영 안정성
2차 코드 점검(2026-12-14)에서 확인한 운영 항목입니다. 절차: [01-backend-setup.md](../04-guides/01-backend-setup.md)
- [x] **배포 코드·이미지 일치와 실패 시 되돌리기**: VM이 `origin/main`으로 맞춰 이미지(`github.sha` 태그)와 다른 커밋의 compose·Caddyfile을 쓸 수 있었고, 헬스체크 실패 시 깨진 컨테이너가 그대로 남음 → 워크플로 커밋(`GITHUB_SHA`)으로 맞추고, 실패하면 직전 이미지 태그로 되돌려 다시 기동
- [x] **VM 작업 동시 실행 방지**: `deploy-server.yml`과 `setup-oci-backup.yml`이 같은 VM 체크아웃을 동시에 건드릴 수 있음 → 같은 `concurrency` 그룹
- [x] **백업 스크립트**: 실패 시 `*.gz.tmp`가 남아 디스크를 채우던 문제(`trap`으로 삭제), DB 컨테이너가 없을 때 성공으로 끝나던 문제(실패로 표시)
- [x] **백업 로그**: systemd 단위의 로그 경로 폴더 보장, `backup.log` 크기 제한
- [x] **컨테이너 로그·메모리**: `server/compose.prod.yml`의 `api`·`caddy`·`postgres`에 로그 크기 제한(`max-size`·`max-file`), 메모리 한도는 VM 여유를 계산해 보수적으로
- [x] **테스트**: `scripts/tests`에 백업 스크립트 실패 경로 테스트, `shellcheck`, `docker compose config` 검증
- [x] **CI 실패 수정 (2026-12-14)**: PR 검사 `Scripts unit tests`에서 `test_local_db_configured_but_postgres_not_running_fails`가 1회 실패 — `set -o pipefail` 아래 `printf … | tr … | grep -qx`는 `grep`이 첫 줄에서 끝나면 앞 명령이 SIGPIPE로 실패해 `local-db`가 있어도 "없음"으로 판정될 수 있었음(운영 VM에서도 같은 경합). `docker compose ps … | grep -qx postgres`도 같은 문제라, 새 실패 처리 규칙과 겹치면 정상 백업을 실패로 표시할 수 있었음 → `backup_db.sh`·`verify_backup.sh`에서 파이프+`grep -q` 대신 출력을 변수로 받아 bash 패턴으로 비교(`profile_enabled`, `postgres_running`). 해당 테스트 20회 연속·`scripts/tests` 전체 5회 연속 통과
- [x] **마이그레이션 뒤 되돌리기 생략 (교차 검토 2026-12-14)**: 새 버전이 DB 마이그레이션을 적용한 뒤 헬스체크에 실패하면, 이전 이미지는 `알 수 없는 리비전`으로 기동하지 못해 늦게라도 뜰 수 있던 새 버전을 기동 불가 상태로 바꿨음 → 로컬 PostgreSQL이면 전환 전·후 `alembic_version`을 비교해 바뀌었으면 되돌리지 않고 새 버전을 둔 채 실패로 끝냄(`deploy-server.yml`). 원격 스크립트 `bash -n`·`shellcheck` 통과
- [ ] **운영 확인**: 되돌리기 경로는 가짜 `git`·`docker`·`curl`로 흐름만 확인(정적 검증 + 모의 실행)했고 실제 실패 배포는 겪어 보지 않음 → 다음 실제 배포에서 로그의 `Previous state: commit …, api image …` 줄과 `:previous` 태그 생성, `setup-oci-backup.yml`과의 대기 동작을 확인. VM의 `/etc/systemd/system/fridge-db-backup.service`를 새 단위로 다시 설치(`install` + `daemon-reload`)한 뒤 다음 백업에서 `backup.log` 확인
  - 주의: 이 PR은 Phase 54 마이그레이션 `0013_add_item_finished_at`을 함께 배포하므로, 첫 배포에서 마이그레이션 적용 후 헬스체크가 실패하면 이전 바이너리가 새 마이그레이션을 몰라 되돌리기가 동작하지 않음 → 첫 배포는 직접 지켜보고, 실패 시 `01-backend-setup.md` 7절 수동 복구 절차를 따름

### Phase 58: AI 메뉴 폴링 시간과 서버 제한 시간 맞춤 (Android)
Phase 56에서 서버 작업 전체 제한 시간을 240초로 정했지만, 앱은 120초(2초 × 60회)만 기다린 뒤 `시간 초과`로 표시했습니다. 120–240초 사이에 끝난 작업은 서버에서 성공·하루 횟수 차감까지 됐는데 화면에는 실패로 보였습니다.
- [x] **폴링 시간 연장**: 2초 × 130회(260초, 서버 기본 제한 시간 + 여유 20초). 상수 `MENU_POLL_INTERVAL_MS`·`MENU_POLL_MAX_ATTEMPTS`로 분리, 시간 초과 안내 문구의 초도 상수에서 계산
- [x] **명세**: [05-ai-menu-recommendation.md](../03-features/05-ai-menu-recommendation.md) 4절 `폴링 시간`
- [x] **검증**: `assembleDebug`·`compileDebugUnitTestKotlin` 통과(동작 변경은 상수뿐이라 새 테스트 없음), PR CI `testDebugUnitTest`로 확인

### Phase 59: 소유자 없는 가구 방지·소유자 넘기기 (서버)
3차 코드 점검(2026-12-14)에서 확인한 항목입니다. 명세: [01-auth-and-household.md](../03-features/01-auth-and-household.md)
- [x] **소유자 없는 가구 방지**: 혼자 남은 소유자가 나가면 가구와 유효한 초대 코드가 남아, 그 코드로 들어온 사람은 소유자 없는 가구의 구성원이 됨(이름 변경·초대 불가) → 마지막 구성원이 나갈 때 남은 초대 코드 삭제, 참여 시 가구에 소유자가 없으면 거부(가구 행 잠금으로 동시 탈퇴·참여 경합도 차단). 가구 데이터는 지우지 않음. 참여 거부 코드는 `409 HOUSEHOLD_HAS_NO_OWNER`(사용 횟수 미차감), 초대 코드 발급도 같은 잠금 뒤 방장 여부를 다시 확인
- [x] **소유자 넘기기 API**: 소유자가 다른 구성원을 소유자로 지정(`PATCH /households/{id}/members/{user_id}` `{"role":"OWNER"}`, 소유자만). 그동안 다른 구성원이 있으면 소유자는 나갈 수 없었음(`LAST_OWNER_CANNOT_LEAVE`). 앱 화면은 별도 Phase(시안 필요). 방장은 한 명으로 유지(대상 `OWNER`, 요청자 `MEMBER`), 자기 자신 `400 CANNOT_TRANSFER_TO_SELF`, 활동 기록 `OWNER_TRANSFERRED`
- [x] **앱 활동 표시 (2026-12-14 추가)**: `전체` 탭 최근 활동에서 `LEFT`·`OWNER_TRANSFERRED`가 원문 코드로 보이지 않게 `나감`·`소유자 변경` 배지 추가(`FamilyAndSettingsScreen.kt`). 넘기기 화면 자체는 별도 Phase
- [x] **잠금 방식 통일 (2026-12-14 병합 후)**: `households` 행 `FOR UPDATE` 대신 Phase 60의 가구 단위 advisory lock 헬퍼(`Members` 범위)로 변경 — 가구를 참조하는 모든 INSERT가 FK로 그 행에 `FOR KEY SHARE`를 잡아, 행 잠금은 관계없는 품목·장보기 쓰기까지 막았음. SQLite·PostgreSQL 각 258개 통과
- [x] **테스트**: `server/tests/household_ownership.rs` 6개(동시 요청 2개는 잠금을 빼면 PostgreSQL에서 실패함을 확인), `cargo test` SQLite·PostgreSQL 각 253개 통과

### Phase 60: 보관 장소·카테고리 동시 변경 안전성 (서버)
3차 코드 점검(2026-12-14)에서 확인한 항목입니다.
- [x] **`restrict` 보관 장소 삭제 경합**: 비어 있는지 확인한 뒤 삭제하는 사이에 다른 구성원이 품목을 넣으면 FK `ON DELETE CASCADE`로 그 품목이 조용히 함께 삭제됨 → 삭제할 장소 행을 먼저 잠그고(PostgreSQL `FOR UPDATE`) 확인·삭제
- [x] **상위 장소 순환**: 두 장소를 동시에 서로의 하위로 옮기면 순환 검사를 둘 다 통과해 두 장소와 그 아래가 트리에서 사라짐 → 가구 단위 잠금 뒤 순환 검사
- [x] **카테고리 이름 중복**: 이름 중복 검사가 앱 코드뿐이라 동시 생성 시 중복·코드 충돌 `500` → 가구 단위 잠금, 유니크 위반은 `409`
- [x] **변경 없는 수정의 활동 기록**: 내용이 같은 `PATCH`도 `UPDATED` 활동이 쌓이던 문제(보관 장소·카테고리·장보기) → 바뀐 것이 있을 때만 기록
- [x] **기본 카테고리 첫 생성 경합 (2026-12-14 추가)**: 기본 카테고리가 없는 가구를 두 요청이 동시에 처음 조회하면 둘 다 기본 카테고리를 넣다가 `(household_id, code)` 유니크 위반으로 `500` → `ensure_default_categories`가 넣기 전에 카테고리 잠금을 잡고 다시 읽음(모든 호출 경로에 적용). `concurrency.rs` 1개 추가(수정 전 PostgreSQL에서 실패 확인)
- [x] **테스트**: PostgreSQL 동시 요청 테스트, `cargo test` SQLite·PostgreSQL — 동시 요청 3개(`concurrency.rs`)·변경 없는 수정 1개(`inventory_hardening.rs`) 추가, SQLite·PostgreSQL 각 251개 통과(잠금을 빼면 PostgreSQL에서 새 동시 요청 테스트 3개 모두 실패 확인)

### Phase 61: 사진 첨부 메모리·방향 보완 (Android)
3차 코드 점검(2026-12-14)에서 확인한 항목입니다.
- [x] **큰 사진 메모리**: 원본 해상도로 한 번에 디코딩해(50MP 이상이면 수백 MB) 메모리가 적은 기기에서 첨부 실패 → 크기만 먼저 읽고 `inSampleSize`로 줄여 디코딩
- [x] **회전 방향**: EXIF 방향 정보를 무시해 일부 기기 카메라 사진이 옆으로 누워 저장됨 → `ExifInterface`로 회전 반영
- [x] **용량 초과 결과**: 최저 품질로도 용량 제한을 넘으면 그대로 올려 서버가 `422`로 거절 → 크기를 더 줄여 다시 압축
- [x] **테스트**: 축소 비율·방향 계산 순수 함수 단위 테스트, `testDebugUnitTest`(CI)·`assembleDebug` — `PhotoSizingTest` 14개 직접 실행 통과, `assembleDebug` 성공, 전체 `testDebugUnitTest`는 CI 확인 → **PR #13 CI(`b54859f`)에서 `testDebugUnitTest` 전체·`assembleDebug` 통과**

### Phase 62: 사진 키 발급 기록·재사용 방지 (서버)
3차 코드 점검(2026-12-14)에서 확인한 항목입니다. 지금은 형식만 맞으면 어떤 키로든 업로드·품목 등록이 되어, 같은 키를 두 품목이 공유하면 한쪽 삭제·사진 교체가 다른 품목의 사진까지 지우고, 기존 파일을 덮어쓸 수 있습니다. 업로드 뒤 품목 등록이 실패한 파일은 계속 남습니다.
- [x] **발급 기록**: 업로드용 키를 발급할 때 가구·만료 시각과 함께 기록, 발급되지 않았거나 이미 올라간 키로의 업로드 거부 — `media_uploads`(마이그레이션 `0014`, 기존 품목 키 백필). 미발급 `404 MEDIA_KEY_NOT_ISSUED`, 발급자 아님 `403`, 만료 `410 MEDIA_UPLOAD_EXPIRED`, 품목에 연결된 키 `409 MEDIA_ALREADY_UPLOADED`. 연결 전 같은 사용자의 재업로드는 허용(앱 네트워크 재시도·토큰 갱신 재전송 대비)
- [x] **재사용 방지**: 품목 생성·수정 시 발급되지 않았거나 이미 다른 품목에 쓰인 키 거부 — `400 MEDIA_KEY_NOT_ISSUED`·`400 MEDIA_NOT_UPLOADED`·`409 MEDIA_KEY_ALREADY_USED`, detail·thumb 종류 불일치 `400 INVALID_MEDIA_KEY`, 같은 트랜잭션에서 연결 기록. 교체·삭제·품목 삭제·보관 장소 일괄 삭제 때 기록 정리, 다른 품목이 쓰는 파일은 남김
- [x] **미사용 파일 정리**: 발급 후 일정 시간 안에 품목에 쓰이지 않은 키·파일을 주기 정리 작업에서 삭제 — 만료 24시간 뒤, DB 커밋 후 파일 삭제
- [x] **사진 정리 경합(코드 점검 추가)**: 소비·폐기 후 `detail` 사진 정리가 대상을 고른 뒤 품목이 다시 `ACTIVE`가 되거나 사진이 바뀌면 새 키를 비우고 옛 파일을 지우던 문제 — 키·상태·기준 시각이 그대로일 때만 비우고, 비운 경우에만 파일 삭제
- [x] **테스트**: `cargo test` SQLite·PostgreSQL. 앱이 쓰는 흐름(키 발급 → 업로드 → 품목 등록)은 그대로 동작해야 함 — 7개 추가, SQLite·PostgreSQL 각 265개 통과. 운영(PostgreSQL) 배포 전 공유 키 확인 쿼리는 [DB ERD 4.4.2절](../02-architecture/03-database-erd.md) 참고

### Phase 63: 잠금 순서·교착 방지 (서버)
오늘 병합한 Phase 50–62 전체 diff 교차 검토(2026-12-14)에서 확인한, 여러 작업이 만나는 지점의 경합입니다.
- [x] **`냉장고에 넣기` 교착**: 여러 장보기 항목을 한 번에 넣을 때 요청 순서대로 장보기 행·합칠 품목 행을 잠가, 순서가 다른 두 요청이 서로 기다리다 PostgreSQL `40P01`(→ `500`) → 장보기 행·품목 행을 id 순으로 먼저 잠금
- [x] **카테고리 삭제 교착**: `delete_category`가 잠금 없이 품목·장보기를 차례로 일괄 수정해, `냉장고에 넣기`와 순환 대기 가능 → 카테고리 가구 잠금 + 같은 순서
- [x] **품목 이동 vs 보관 장소 연쇄 삭제 교착**: `update_item`이 품목 → 장소 순으로, 연쇄 삭제는 장소 → 품목 순으로 잠금 → 품목 수정도 장소를 먼저 잠금(생성·`냉장고에 넣기`와 같은 순서)
- [x] **보관 장소 연쇄 삭제 vs 사진 키 기록 교착(Phase 62·63 병합 후 교차 검토)**: 연쇄 삭제가 품목을 잠금 없이 읽고 `media_uploads`를 먼저 잠근 뒤 품목을 지워, 품목 행 → 키 기록 순으로 잠그는 품목 수정·삭제·사진 정리와 순환 대기 가능 → PostgreSQL에서 품목 행을 id 순 `FOR UPDATE`로 먼저 잠금, 전역 순서에 6단계 `media_uploads` 추가
- [x] **로그인 잠금 카운터 경합**: 잠금 만료 후 첫 실패 판정을 이전에 읽은 값으로 해, 동시에 틀린 여러 요청이 1회로 셈 → 한 문장 `UPDATE … CASE`
- [x] **테스트**: PostgreSQL 동시 요청 테스트, `cargo test` SQLite·PostgreSQL — `concurrency.rs` 4개 추가(수정 전 코드에서 4개 모두 실패·`500` 확인), SQLite·PostgreSQL 각 262개 통과. Phase 62 병합 후 `media_uploads.rs`에 연쇄 삭제 잠금 순서 테스트 1개 추가, 합친 상태에서 각 270개 통과

### Phase 64: 세션 만료 시 보내지 못한 장보기 체크 보존 (Android)
교차 검토(2026-12-14)에서 확인: Phase 53 세션 만료 정리가 Phase 55에서 지키려던 보내지 못한 장보기 체크(`pendingPurchased`)를 묻지 않고 지웁니다(오프라인에서 체크 → 리프레시 토큰 만료 후 복귀).
- [x] **보존**: 세션 만료 시 대기 체크가 있는 장보기 행은 지우지 않고 소유 사용자와 함께 보관, 같은 사용자가 다시 로그인하면 전송, 다른 사용자가 로그인하면 삭제 — `PendingPurchaseVault`(앱 전용 SharedPreferences, 사용자 id는 로그인·사용자 정보 조회 때 기록), 재로그인 시 Room에 대기 상태로 되살려 기존 전송 경로 재사용
- [x] **이벤트 유실 방지**: 화면이 구독하지 않는 동안 난 세션 만료 이벤트도 다음 구독 때 처리 — `SessionEvents.expiredPending`(상태) + `consumeExpired()`(한 번만), 로그인 직전에도 처리·로그인과 직렬화
- [x] **테스트**: 단위 테스트, `testDebugUnitTest`(CI)·`assembleDebug` — 순수 JVM 15개 직접 실행 통과, `assembleDebug` 성공. Robolectric·전체 `testDebugUnitTest`는 Maven Central `429`로 로컬 미실행 → CI 확인 → **PR #13 CI(`9da7606`)에서 `testDebugUnitTest` 전체(Robolectric 포함)·`assembleDebug` 통과**

---

## 3. 단계 완료 기준 (Definition of Done)

- 각 Phase의 모든 체크리스트 항목이 완료되고, 관련 `docs/` 문서가 실제 구현 내용과 일치하도록 업데이트되어야 합니다.
- 백엔드 변경 시 핵심 비즈니스 로직(인증, 트리 무결성, 가구 권한, 이력 기록)의 자동화 테스트가 통과해야 합니다.
### Phase 65: 리프레시 토큰 재사용 감지 경합·JWT 알고리즘 검증 (서버)
인증 코드 교차 검토(2026-12-14)에서 확인한 낮은 위험 항목입니다.
- [x] **재사용 감지 경합(PostgreSQL)**: 폐기된 토큰 재사용 시 "모두 폐기" `UPDATE`가 동시에 진행 중인(미커밋) 회전이 넣은 새 토큰을 보지 못해 살아남을 수 있음 → 회전·재사용 처리 모두 사용자 단위 advisory lock 을 잡은 뒤 진행 — `lock_user_refresh_tokens`(가구 잠금과 다른 네임스페이스)
- [x] **JWT 알고리즘 설정 검증**: `JWT_ALGORITHM`이 HS256/384/512가 아니면 조용히 HS256으로 처리 → 운영 환경 시작 시 거부, 문서의 `RS256` 표기 수정 — `validate_production_security`
- [x] **테스트**: `cargo test` SQLite·PostgreSQL — 단위 1개(`production_rejects_unsupported_jwt_algorithm`)·통합 1개(`test_refresh_reuse_waits_for_in_flight_rotation`, PostgreSQL, 수정 전 코드에서 실패 확인), 각 272개 통과

### Phase 66: AI 워커 전체 제한 시간 (워커·서버)
AI 워커 교차 검토(2026-12-14)에서 확인: 서버가 워커 호출을 120초에 포기해도 워커 스레드는 SUPERVISOR 호출·검색을 계속해, 기록되지 않는 사용량이 생기고 스레드가 쌓일 수 있습니다.
- [x] **마감 시각 전달**: 서버가 워커 요청에 남은 시간(마감)을 보내고, 워커는 LLM 호출 제한 시간·재시도를 남은 시간 안으로 줄이며 마감이 지나면 도구·LLM 호출을 멈추고 `504 AI_TIMEOUT`(사용량 포함)으로 끝냄 — 요청 `deadline_seconds`(HTTP 제한 시간 − 5초), 재시도 1회·호출 직전 제한 시간 축소, LLM 시작 콜백·Gemini 검색 도구에서 마감 확인
- [x] **서버 설정 보정**: `PY_AI_WORKER_TIMEOUT_SECONDS`가 작업 전체 제한 시간을 다 써서 빠른 추천으로 넘어갈 시간이 없지 않도록 제한 — `min(설정값, 작업 제한 시간 − 90)`(상한 최소 10초), 기본값에서는 120초 그대로
- [x] **테스트**: 워커 pytest, `cargo test` SQLite·PostgreSQL — 워커 테스트 7개 추가(`test_ai_worker.py` 28개 통과), Rust 설정 단위 테스트 1개 추가·요청 본문 테스트 확장(SQLite·PostgreSQL 각 271개 통과)

### Phase 67: 어제 남긴 낮은 위험 항목 (워커·배포)
2026-12-14 교차 검토에서 낮은 위험으로 남겨 둔 항목입니다.
- [x] **AI 워커 인증 오류 판별**: 예외 문자열에 `api key`·`unauthorized` 등이 들어 있으면 인증 오류(`AI_AUTH_ERROR`, 서버가 빠른 추천으로 넘어가지 않는 치명 오류)로 판단 → 알려진 예외 타입(OpenAI 인증·권한 오류, Gemini `401`/`403`) 우선, LLM 출력 검증 오류에는 문자열 추측을 쓰지 않음 — `_is_auth_error`(원인 예외까지 확인), 분류기도 같은 함수 사용. Gemini 오류는 이전처럼 다음 버킷으로
- [x] **배포 로그에 새 DB 리비전 출력**: 2026-12-15 첫 배포에서 이전 리비전(`0012`)만 기록되고 적용 후 리비전은 남지 않음 → 헬스체크 통과 뒤 `이전 → 현재` 리비전 출력
- [x] **테스트**: 워커 pytest·ruff, 배포 스크립트 `bash -n`·shellcheck — 워커 테스트 1개 추가(29개 통과), `ruff check` 통과, 원격 스크립트 `bash -n` 통과

### Phase 68: AI 메뉴 추천 패닉·예약 누수 (서버)
2026-12-15 AI 파이프라인 교차 검토에서 확인한 항목입니다.
- [x] **유튜브 제목 패닉(높음)**: `html_unescape`가 엔티티 끝(`;`)을 바이트 12까지 잘라 찾아, 한글 제목(`엄마&#39;s 김치찌개`)에서 글자 중간을 잘라 패닉 → 작업이 `RUNNING`으로 남고 오늘 횟수에 잡히며, 사용량 예약이 프로세스 재시작까지 남아 버킷 사용량이 부풀어 오름 → 글자 단위로 찾기 — 수정 전 코드에서 테스트 패닉 확인
- [x] **패닉 방어**: 비동기 추천 작업이 패닉하면 `FAILED`로 기록, 추천 실행 컨텍스트가 사라질 때 남은 사용량 예약 해제 — `execute_recommendation`에서 패닉을 잡아 `AI_RECOMMENDATION_FAILED`로 기록(동기·비동기 모두), `AiUsageContext` `Drop`에서 남은 예약 제거
- [x] **테스트**: `cargo test` SQLite·PostgreSQL — `html_unescape` 단위 테스트 보강, `dropped_context_releases_held_reservations`(단위), `pipeline_panic_marks_job_failed_sync_and_async`(통합). 수정 전 코드에서 셋 모두 실패 확인, SQLite·PostgreSQL 각 276개 통과

### Phase 69: 새로고침이 방금 한 변경을 덮어쓰는 문제·성공 후 동기화 실패 (Android)
2026-12-15 Android 데이터 계층 교차 검토에서 확인한 항목입니다.
- [x] **오래된 새로고침 응답**: 새로고침 요청이 나간 뒤 사용자가 소비·이동·등록하면, 늦게 도착한 목록이 Room을 통째로 바꿔 방금 바꾼 품목이 예전 상태로 돌아옴 → 가구별 변경 번호로 요청 이후 변경이 있으면 덮어쓰지 않음(품목·보관 장소)
  - 결과: `HouseholdSyncGuard`(Mutex 안에서 "번호 확인 + 교체", 변경은 Room 반영과 번호 증가를 같은 잠금에서) 품목·보관 장소·장보기 목록별로 적용, 겹치면 늦은 응답을 버리고 1회 다시 받음. 알림 워커도 저장소 동기화 사용
- [x] **성공한 동작을 실패로 표시**: 서버 요청이 성공한 뒤 이어지는 목록 동기화·활동 조회가 실패하면 동작 전체를 실패로 알려, 다시 누르면 장보기 중복 추가·`냉장고에 넣기` 재시도 오류 → 서버 응답을 Room에 먼저 반영하고 뒤따르는 동기화는 실패해도 성공으로 처리
  - 결과: 장보기 추가·수정·삭제·보관 장소 추가·수정 응답을 Room에 반영, `냉장고에 넣기`는 입고한 장보기 행을 먼저 삭제, 저장소 후속 동기화(`syncQuietly`)·ViewModel 후속 새로고침(`refreshAfterChange`)은 `runCatchingCancellable`로 실패를 기록만 함. 기존 스낵바 문구 그대로(새 화면 없음)
- [x] **알림 워커 취소 처리**: `ExpiryCheckWorker`가 `runCatching`으로 취소 예외까지 삼킴 → `runCatchingCancellable`
  - 결과: `runCatchingCancellable { repository.syncItems() }`로 변경
- [x] **테스트**: JVM 단위 테스트, `testDebugUnitTest`(CI)·`assembleDebug`
  - 결과: 순수 JVM 4개 + Robolectric 4개 추가, 전체 `testDebugUnitTest` 308개 통과·`assembleDebug` 성공. 실기기 확인은 미실시

### Phase 70: 활동 기록 조회 인덱스 (서버)
- [x] **인덱스**: 활동 기록 목록은 `household_id` + `id` 역순 키셋 조회인데 인덱스는 `(household_id, created_at)`뿐 → 마이그레이션 `0015_add_activity_household_ix`로 `(household_id, id)` 인덱스 추가(PostgreSQL·SQLite). PostgreSQL `EXPLAIN`에서 가구 전체 정렬 대신 인덱스 역순 읽기로 바뀜 확인
- [x] **리비전 이름 길이**: 처음 붙인 이름(42자)이 `alembic_version.version_num VARCHAR(32)`를 넘어 PostgreSQL에서만 마이그레이션 실패(SQLite는 길이 미검사) → 30자로 바꾸고 모든 리비전 이름 32자 이하 단위 테스트 추가
- [x] **테스트**: `cargo test` SQLite·PostgreSQL

### Phase 71: 진단·제안 저장량 제한, CORS 와일드카드 자격 증명 (서버)
2026-12-15 서버 보안 교차 검토에서 확인한 낮은 위험 항목입니다(높음·중간 없음).
- [x] **사용자별 하루 작성 제한**: 진단 리포트·기능 제안은 IP당 분당 5회만 막아, 로그인한 한 사용자가 계속 보내면 진단(14일 보관)·제안(보관 기한 없음)이 끝없이 쌓일 수 있음 → 사용자별 최근 24시간 각 20건 초과 시 `429 DAILY_SUBMISSION_LIMIT` (앱은 사용자가 직접 누를 때만 보냄)
- [x] **CORS `*`와 자격 증명**: `CORS_ALLOW_ORIGINS`에 `*`가 있으면 요청 Origin을 그대로 돌려주면서 `Access-Control-Allow-Credentials: true`도 보냄 → `*`일 때는 자격 증명 허용을 보내지 않음(인증은 Bearer 토큰이라 쿠키 불필요). 운영 `.env`가 `*`를 쓰므로 기동 거부는 하지 않음
- [x] **테스트**: `cargo test` SQLite·PostgreSQL — `diagnostics_api.rs` `daily_submission_limit_per_user_and_kind` 추가, `health.rs` CORS 테스트 2개 갱신. SQLite·PostgreSQL 각 277개 통과

### Phase 72: 두 번 눌러 생기는 중복·가구 전환 뒤 늦은 결과 (Android)
2026-12-15 Android 화면 상태 교차 검토에서 확인한 항목입니다.
- [x] **부족 재료 장보기 추가 중복(중간)**: `오늘 메뉴`의 `부족 재료 N개 장보기에 추가`를 두 번 누르면(또는 안내를 못 보고 다시 누르면) 같은 재료가 장보기에 두 번씩 들어감 → 진행 중 중복 실행 막기·버튼 비활성, 성공 뒤 선택 해제
  - 결과: `InFlightFlag`(`isAddingMissing`)로 진행 중 요청 무시·버튼 비활성, 성공하면 추가한 재료 체크 해제
- [x] **우리집 만들기 중복(중간)**: 느린 네트워크에서 `새 우리집 만들기`를 두 번 누르면 가구가 2개 생김 → 진행 중 막기·버튼 비활성(참여도 같은 방식)
  - 결과: `isSettingUpHousehold`로 생성·참여 공통 중복 방지, 두 버튼 비활성·생성 버튼 진행 표시
- [x] **가구 전환 뒤 늦은 결과(중간)**: 가구 A에서 시작한 소비·폐기·초대 코드·활동·메뉴 조회 결과가 전환 뒤 B 화면에 표시됨(A의 우유 다시 담기 안내를 B에서 눌러 B 장보기에 추가, A의 초대 코드를 B에서 공유) → 결과를 반영하기 전에 시작한 가구가 아직 현재 가구인지 확인. 등록 중 전환 시 B 입력 내용이 지워지는 문제도 함께
  - 결과: 전환 시 새 가구 id를 먼저 저장한 뒤 화면 상태를 비우고, 결과 반영 직전 `CurrentHouseholdCheck`로 저장된 현재 가구와 비교(다시 담기 안내·월별 통계·변경 이력·초대 코드·AI 추천·상태·사용량·무료 한도 안내). 등록·묶음 추가 중 전환하면 초안은 건드리지 않고 안내만 표시
- [x] **기본 유통기한 날짜(낮음)**: 등록 화면 기본 날짜가 기기 시간대 기준 → 한국 시간 기준
  - 결과: `AddItemDraftState` 기본값을 `CalculateDDayUseCase.KST_ZONE` 기준 `kstDate`로 변경
- [x] **동기화 실패 문구(낮음)**: 동기화 안내 띠에 예외 원문이 보일 수 있음 → 일반 문구
  - 결과: 그 밖의 예외는 `동기화에 실패해 오프라인 캐시를 표시 중입니다.`
- [x] **테스트**: JVM 단위 테스트, `testDebugUnitTest`·`assembleDebug`
  - 결과: `ActionGuardsTest` 6개 추가, 전체 `testDebugUnitTest` 314개 통과·`assembleDebug` 성공. 실기기 확인은 미실시

### Phase 73: 부족 재료 장보기 추가 서버 중복 방지 (서버)
Phase 72의 앱 쪽 막기와 함께, 다른 기기·재시도·이전 앱 버전에서 같은 요청이 와도 중복이 쌓이지 않게 서버에서도 막습니다.
- [x] **이미 담긴 재료 건너뛰기**: `POST .../add-to-shopping`이 아직 사지 않은 장보기 항목과 이름이 같은 재료(앞뒤 공백·대소문자 무시)와 한 요청 안의 같은 이름을 건너뜀. 응답에 `skipped_names` 추가(`added_count`는 실제 추가 수)
  - 결과: 이미 산 항목은 막지 않음. 모두 건너뛰면 `added_count: 0`이고 활동 기록을 남기지 않음
- [x] **앱 안내 문구**: 응답 `skipped_names`로 `이미 있는 N개는 건너뜀`·`선택한 재료는 이미 장보기 리스트에 있어요` 안내(이전 서버는 필드가 없어 기존 문구)
  - 결과: `MissingShoppingMessage` + JVM 테스트 3개
- [x] **동시 요청 직렬화**: PostgreSQL에서 같은 가구의 이 요청을 가구 단위 잠금(`Shopping` 범위)으로 직렬화해 두 번 동시에 눌러도 한 번만 들어감
- [x] **테스트**: `cargo test` SQLite·PostgreSQL
  - 결과: `ai_menu_api.rs` 종단 테스트에 다시 담기·요청 안 중복·이미 산 항목·동시 2회 확인 추가. 테스트 환경에서는 잠금 없이도 동시 요청이 겹치지 않아 동시 확인은 회귀를 잡지 못함(잠금은 코드 검토로 확인)

### Phase 74: 배포 전 DB 백업, 외부 DB 되돌리기 보호, 백업 스크립트 보완 (운영)
2026-12-15 운영 스크립트 교차 검토에서 확인한 항목입니다.
- [x] **배포 전 백업(중간)**: 배포가 `server/migrations`를 바꾸면 마이그레이션 적용(`up -d`) 전에 `scripts/backup_db.sh`로 즉시 백업(원격 복사·복원 검증 생략). 마지막 정기 백업은 최대 하루 전이라, 데이터를 바꾸는 마이그레이션이 성공한 뒤 문제가 보이면 되돌릴 방법이 없음. 백업이 실패하면 배포 중단(이전 상태로 되돌림)
  - 결과: `BACKUP_TAG=_predeploy`·`UPLOAD_BACKUP=0` 추가, 로컬 DB가 없으면 스크립트가 건너뜀
- [x] **외부 DB 되돌리기 보호(높음)**: 리비전 확인은 로컬 `postgres` 컨테이너만 보므로 Supabase 등 외부 DB면 리비전을 몰라 "마이그레이션이 움직였으면 되돌리지 않음" 보호가 빠짐 → 리비전을 모르고 이번 배포가 마이그레이션을 바꿨으면 이전 이미지로 되돌리지 않음(이전 바이너리는 모르는 리비전에서 기동 실패)
  - 결과: `git diff --quiet PREV DEPLOY -- server/migrations`로 판단(이전 커밋을 모르면 바뀐 것으로 봄). 현재 운영은 로컬 DB라 기존 리비전 비교가 그대로 동작
- [x] **백업 보관 정리(낮음)**: 복원 검증이 14일 넘게 계속 실패하면 검증된 로컬 백업이 모두 지워질 수 있음 → 가장 최근에 검증된 백업 1개는 보관 기간이 지나도 남김
  - 결과: 검증 성공 시 `<파일>.verified` 표시, 정리 때 고아 표시도 삭제
- [x] **백업 설정 워크플로(낮음)**: `setup-oci-backup.yml`이 백업 스크립트를 갱신할 때 `verify_backup.sh`를 빠뜨림 → 함께 갱신
- [x] **테스트**: `bash -n`·shellcheck, 임시 디렉터리에서 보관 정리 동작 확인
  - 결과: `test_backup_db.py` 5개 추가, `scripts/tests` 43개 통과(6개 건너뜀). 워크플로 원격 스크립트 추출본 `bash -n`·shellcheck 통과. 실제 VM 배포 경로는 다음 배포에서 확인

### Phase 75: 유통기한 알림 시각 밀림·채널 끔·로그아웃 (Android)
2026-12-15 Android 백그라운드 작업 교차 검토에서 확인한 항목입니다.
- [x] **알림 시각 밀림(중간)**: 24시간 주기 작업은 실제 실행 시각 기준으로 다음 주기를 세어 절전 지연이 쌓이면 09:00 알림이 점점 늦어지고, 같은 설정이면 `KEEP`이라 바로잡히지 않음 → 매번 다음 KST 알림 시각을 다시 계산해 예약
  - 결과: 한 번 실행 작업(`daily_expiry_check_once`)으로 바꾸고 워커가 끝날 때마다 다음 KST 알림 시각까지 지연을 다시 계산해 `APPEND_OR_REPLACE`로 이어 예약(알림 끔·작업 취소 시 제외, 검사 오류는 삼켜 예약 유지). 앱 시작 예약은 기존처럼 `KEEP`/`REPLACE`로 멱등, 이전 주기 작업(`daily_expiry_check`)은 예약·취소 때 지움
- [x] **알림 채널만 끈 경우(낮음)**: 앱 알림은 켜고 유통기한 채널만 끄면 알림이 안 보이는데 보낸 날로 기록되고 설정 화면도 켜짐으로 표시 → 채널 중요도도 확인
  - 결과: `canPostNotifications`·설정 화면 권한 상태가 `expiry_alert_channel` 중요도 `IMPORTANCE_NONE`이면 꺼짐으로 판단(보낸 날 미기록, `설정 열기` 안내)
- [x] **로그아웃 시 마지막 알림 날짜(낮음)**: 같은 기기에서 다른 사용자로 로그인하면 그날 알림이 오지 않음 → 로그아웃 때 지움
  - 결과: 로그아웃·세션 만료 공통 정리(`clearSession`)에서 `last_notified_date` 삭제
- [x] **알림 눌러 연 화면 회전(낮음)**: 알림으로 연 뒤 화면을 돌리면 다시 `임박` 목록으로 이동 → 처음 생성될 때만 처리
  - 결과: `savedInstanceState == null`이고 최근 앱 목록 재실행이 아닐 때만 처리하고 extra 삭제(`onNewIntent`는 쓰지 않음 — 알림 Intent가 `CLEAR_TOP`으로 Activity를 새로 만듦)
- [x] **테스트**: JVM 단위 테스트, `testDebugUnitTest`·`assembleDebug`
  - 결과: 15개 추가(순수 JVM 10개, Robolectric 5개), 전체 `testDebugUnitTest` 332개 통과·`assembleDebug` 성공. 실기기(절전 지연·회전) 확인은 미실시

### Phase 76: 리프레시 응답 유실 시 전체 로그아웃 방지 (서버)
2026-12-15 Android 인증·업데이트 교차 검토에서 확인한 항목입니다.
- [x] **응답 유실 재시도(높음)**: 서버가 R1 → R2로 회전했는데 앱이 응답을 못 받으면(읽기 제한 시간 15초 초과·앱 종료) 앱은 R1을 그대로 들고 다음에 다시 보냄 → 기본 유예 0초라 "폐기된 토큰 재사용"으로 보고 그 사용자의 모든 기기를 로그아웃시킴. 회전으로 폐기된 토큰(`replaced_by_id` 기록)을 유예 시간(기본 120초) 안에 다시 보내고 그 후속 토큰이 아직 살아 있으면 새 토큰을 한 번 더 발급(후속 토큰은 그대로 둠). 로그아웃·전체 폐기로 폐기된 토큰이나 후속 토큰이 폐기된 경우, 유예 시간이 지난 경우는 지금처럼 처리
  - 결과: 기본 `AUTH_REFRESH_REUSE_GRACE_SECONDS` 0 → 120초. 후속 토큰을 그대로 두어 동시에 보낸 두 요청 중 어느 응답을 써도 이어짐. 유예 0초면 기존과 같이 즉시 전체 폐기
- [x] **마이그레이션**: `refresh_tokens.replaced_by_id` 추가(`0016_add_refresh_replaced_by`)
- [x] **테스트**: `cargo test` SQLite·PostgreSQL — 유예 안 재시도 성공, 로그아웃한 토큰·후속이 폐기된 토큰·유예 지난 토큰 재사용은 거부·전체 폐기
  - 결과: `auth_security.rs` 2개 추가, SQLite·PostgreSQL 각 279개 통과

### Phase 77: 로그아웃 경합, APK 다운로드 토큰 만료, 강제 업데이트 누락 (Android)
- [x] **로그아웃 경합(중간)**: 액세스 토큰이 만료된 상태로 로그아웃하면 `logout` 요청이 401 → 토큰 갱신을 타고, 4초 제한으로 취소돼도 갱신 스레드가 지운 뒤에 새 토큰을 저장해 다음 실행 때 다시 로그인됨. 재시도한 로그아웃은 옛 리프레시 토큰을 보내 새 토큰은 서버에서 폐기되지 않음 → 토큰 지우기와 갱신 저장을 같은 잠금으로 묶고 지운 뒤에는 저장하지 않음, 로그아웃은 갱신 뒤의 리프레시 토큰을 보냄
  - 결과: 갱신·로그인 저장·지우기를 `TokenRefresher` 한곳으로 모으고 같은 `Mutex` 안에서 세션 번호를 올림. 갱신은 시작 때 번호를 기억했다가 저장 직전 다시 확인해, 그 사이 로그아웃·다른 로그인이 있었으면 저장하지 않고 새 리프레시 토큰을 서버에서 폐기만 시도(늦은 거절도 새 세션을 지우거나 만료 신호를 보내지 않음). 로그아웃은 요청 뒤 저장된 리프레시 토큰이 바뀌었으면(갱신됨) 새 토큰으로 한 번 더 보냄.
- [x] **APK 다운로드 401(중간)**: 다운로드 클라이언트에 토큰 갱신이 없어 마지막 API 호출 뒤 30분이 지나면 `HTTP 401`이 계속 남(강제 업데이트면 막힘) → 401이면 공용 갱신 경로로 한 번 갱신 후 재시도
  - 결과: `InAppApkUpdater`가 401이면 `TokenRefresher.refreshBlocking`(API 클라이언트 `TokenAuthenticator`와 같은 잠금)으로 한 번 갱신해 재시도, 갱신할 수 없으면 `다시 로그인` 안내로 실패.
- [x] **강제 업데이트 누락(중간)**: 최신 버전 코드가 비어 있으면 최소 버전보다 낮아도 강제 업데이트 안내를 건너뜀 → 강제 여부를 먼저 판단
  - 결과: `FridgeRepository.decideAppUpdate`로 강제 여부를 먼저 판단(`/releases/android/latest`·`/health` 공통). 최신 버전 코드가 없거나 최소 버전보다 낮으면 표시 버전은 최소 버전 코드.
- [x] **다운로드 중복(낮음)**: 다운로드 중 다시 누르면 같은 파일을 동시에 지우고 써서 검증 실패·잘린 파일 → 진행 중이면 무시, 설치 뒤 남은 APK는 다음 실행 때 정리
  - 결과: 진행 중이면 두 번째 다운로드 요청을 무시(`AtomicBoolean`). 앱 시작(`MainActivity` 처음 생성) 때 남은 APK를 지우되, 이번 실행에서 다운로드 중이거나 설치 대기(`ReadyToInstall`·`PermissionRequired`)면 건너뜀.
- [x] **테스트**: JVM 단위 테스트, `testDebugUnitTest`·`assembleDebug`
  - 결과: 14개 추가(`TokenRefresherTest` 4, `LogoutTokenRefreshTest` 1(Robolectric), `AppUpdateDecisionTest` 5, `InAppApkUpdaterTest` 4). 전체 `testDebugUnitTest` 346개 통과, `assembleDebug` 성공. 실기기 확인은 미실시.

### Phase 78: 끝난 품목 다시 소비·폐기, 기한 없음 품목의 기한, 수량 반올림 (서버)
2026-12-15 서버 품목·묶음 수량 교차 검토에서 확인한 항목입니다(SQLite 임시 테스트로 재현).
- [x] **끝난 품목 소비·폐기(높음)**: 소비·폐기된 품목에 다시 `consume`·`discard`를 보내면 200으로 상태가 서로 바뀌고 `finished_at`이 지금으로 바뀌어 월별 통계의 소비·폐기 수와 달이 바뀜, 활동 기록도 중복 → `ACTIVE`가 아니면 `409 ITEM_NOT_ACTIVE`. 묶음 경로(`lot_id` 소비, 묶음 수정·개봉·폐기·소비)도 같게
  - 결과: `require_item_active`를 품목·묶음 경로에 적용. 앱은 진행 중 상태만 보내므로 다른 가족이 먼저 끝낸 경우에만 안내 문구가 보임
- [x] **기한 없음 품목의 기한(중간)**: `expiry_type: NONE`인데 묶음 없이 등록하거나 `PATCH expiry_date`로 기한을 넣으면 그대로 저장돼 임박 목록에 나옴 → 묶음 등록과 같이 `422`
- [x] **수량 반올림(낮음)**: 끝난 품목 `PATCH quantity`와 `initial_quantity`가 반올림 전 값을 저장(PostgreSQL은 반올림 규칙이 달라 5.005 → 5.01), 남은 수량 비교가 반올림 전 값 기준(`1.004`가 `1.00`보다 크다고 422) → `q2` 후 저장·비교
- [x] **앱 목록 새로고침**: 다른 가족이 먼저 끝낸 품목에 소비·폐기·묶음 동작을 하면 `409`·`404` 오류 문구는 그대로 보이고, 품목 목록을 다시 받아 끝난 품목이 화면에서 사라짐(같은 오류 반복 방지)
  - 결과: `FridgeRepository.refreshItemsIfStale`, Robolectric 테스트 1개(전체 `testDebugUnitTest` 347개 통과·`assembleDebug` 성공)
- [x] **테스트**: `cargo test` SQLite·PostgreSQL
  - 결과: `item_lots.rs` 1개 추가·1개 기대 오류 갱신, SQLite·PostgreSQL 각 280개 통과. 앱 수정 화면은 기한 없음일 때 날짜를 보내지 않아 호환
- 보류: 끝난 품목에 묶음을 더하거나 장보기 `냉장고에 넣기`로 합치면 다시 `ACTIVE`가 되며 `finished_at`이 지워져 지난달 통계에서 빠짐. 새 품목으로 만들지, 통계를 활동 기록 기준으로 바꿀지 결정이 필요해 이번에는 하지 않음

### Phase 79: 등록 기본 기한이 오래됨, 수정 시트가 다른 변경을 되돌림, 수량 버튼 누락 (Android)
2026-12-15 Android 등록·재고 화면 교차 검토에서 확인한 항목입니다.
- [x] **기본 유통기한이 오래됨(중간)**: 등록 초안의 기본 날짜(오늘+7)는 초안을 만들 때만 계산돼 앱을 며칠 열어 두면 짧거나 이미 지난 기한으로 저장되고, 손대지 않은 초안에도 `초기화`가 보임 → 날짜를 직접 바꾸지 않았으면 오늘(KST) 기준으로 다시 계산
  - 결과: `AddItemDraftState`가 사용자가 고른 날짜만 저장하고, 고르지 않았으면 `expiryDate`를 읽을 때마다 KST 오늘+7일로 계산(표시·등록 시점). `초기화`는 직접 고른 날짜가 오늘 기본값과 다를 때만 보임. AI 가져오기에 기한이 없으면 같은 기본값을 씀.
- [x] **수정 시트가 다른 변경을 되돌림(중간)**: 수정 시트는 열 때의 품목 사본으로 모든 필드를 보내, 그사이 다른 가족이 바꾼 수량을 메모만 고쳐도 되돌리고 묶음이 늘어난 뒤에도 수량·기한을 고칠 수 있게 보여 `409` → 품목을 id로 다시 찾고 바뀐 필드만 보냄
  - 결과: 재고 화면이 수정 대상 id만 기억하고 최신 목록에서 품목을 찾음(사라지면 시트 닫음). 입력값은 품목 id 기준으로 기억하고, 열 때의 값과 비교해 바뀐 필드만 담는 `buildItemUpdateRequest`(`ItemEditRequest.kt`)로 요청을 만듦. 기한·메모·사진 지우기는 사용자가 지웠을 때만 보내고, 묶음 수는 최신 품목 기준이라 묶음이 늘면 수량·기한 칸을 숨김. 바뀐 것이 없으면 요청 없이 닫음.
- [x] **수량 −/+ 빠른 연타 누락(중간)**: 버튼이 잡은 품목 값에 더해 보내 빠르게 두 번 누르면 한 번만 반영 → 같은 품목 조정을 차례로 처리하고 최신 수량 기준으로 계산
  - 결과: `MainViewModel.adjustQuantity`가 품목 id별 `KeyedSerialRunner`로 차례로 실행하고, 실행 시점에 Room의 최신 수량(`ItemDao.getItem`, 저장소가 서버 응답을 먼저 반영)으로 `adjustedQuantity`를 계산. 그사이 끝난 품목은 건너뜀.
- [x] **큰 수량·NaN(낮음)**: 묶음 입력 반올림이 `Int` 범위를 넘으면 조용히 21,474,836.47로 바뀌고 `NaN` 붙여 넣기로 앱이 멈춤 → `Long`/`BigDecimal` 반올림, 유한한 수만 허용
  - 결과: `ConsumePresets.round2`·`formatQuantity`를 `BigDecimal`(HALF_EVEN, 서버 `q2`와 같음)로 바꾸고 유한하지 않은 값은 그대로 둠. 새 `parseQuantity`가 `NaN`·`Infinity`·지수 표기·`1,000`을 거부하며 묶음 입력·소비 카드·수정 시트·장보기 수정 수량에 사용. 재고 화면 수량 표기도 공통 함수로 바꿔 `Int` 범위를 넘는 수량이 깨지지 않음.
- [x] **수정 시트 수량 오류 표시(낮음)**: `0`·`1,5`·`-1`이면 저장 버튼만 꺼지고 이유가 안 보이며 `9.99E7` 같은 표기가 나옴 → 오류 표시, 쉼표 소수 허용, 수량 표기 함수 사용
  - 결과: 수량 칸에 `isError`와 아래 안내 문구(비어 있음·숫자 아님·0 이하·99,999,999.99 초과) 표시, 쉼표 뒤 1~2자리(`1,5`)는 소수점으로 허용, 처음 값은 `ConsumePresets.formatQuantity`로 표기(새 화면 없음).
- [x] **초기화 뒤 사진 복귀(낮음)**: 압축 중인 사진이 `초기화` 뒤에 다시 초안에 들어감 → 초기화 후 결과 버림
  - 결과: 초안에 사진 세대 번호(`photoGeneration`)를 두고 `초기화`·등록 성공·AI 가져오기 때 올림. 압축 시작 때 번호를 받아 두고 끝났을 때 달라졌으면 결과·오류를 버림(`acceptCompressedPhotos`).
- [x] **테스트**: JVM 단위 테스트, `testDebugUnitTest`·`assembleDebug`
  - 결과: `QuantityRoundingTest` 7개, `ItemEditRequestTest` 9개, `Phase79DraftAndAdjustTest` 10개(모두 순수 JVM) 추가. 전체 `testDebugUnitTest` 373개 통과, `assembleDebug` 성공. 실제 연타·다른 기기 동시 수정은 실기기에서 확인 필요.
- 보류: 같은 이름 합치기에서 단위가 다르면(1000 ml 품목에 1개) 경고 없이 합쳐짐(현재 설계 결정), 등록 수량이 1 단위 스테퍼뿐(입력 방식 변경은 화면 시안이 필요)

### Phase 80: 장보기 입고 기한 규칙, 기타 카테고리 삭제 뒤 등록, 빈 장소 삭제, 아이콘 지우기 (서버)
2026-12-15 서버 장보기·카테고리·보관 장소 교차 검토에서 확인한 항목입니다(SQLite 임시 테스트로 재현).
- [x] **장보기 입고 기한 규칙(중간)**: `냉장고에 넣기` 새 품목 경로는 `expiry_type: NONE`인데 기한이 있어도 그대로 저장 → 품목 등록과 같이 `422`(잠금 전에 검사)
- [x] **기타 카테고리 삭제 뒤 등록(중간)**: `ETC`를 지울 수 있는데 품목·장보기 등록은 카테고리를 안 보내면 `ETC`로 보고 `400 INVALID_CATEGORY` → `ETC`가 없으면 가구의 첫 카테고리로 대체(`냉장고에 넣기`와 같은 규칙)
- [x] **빈 장소 삭제(낮음)**: 기본 삭제(`restrict`)가 소비·폐기된 품목까지 세어 목록이 빈 장소도 `409 LOCATION_NOT_EMPTY`, 결국 `cascade`로 지우면 폐기 통계 기록까지 사라짐 → 진행 중 품목만 세고, 끝난 품목은 상위 장소(없으면 다른 장소)로 옮긴 뒤 삭제
- [x] **장소 아이콘 지우기(낮음)**: `"icon": null`·`""`로 지울 수 없음 → 카테고리처럼 보낸 경우 지움
- [x] **합치기 항목 장소 검사(낮음)**: 기존 품목에 합치는 항목도 쓰지 않는 `location_id`가 가구 장소여야 해 `404` → 새 품목 항목만 검사
- [x] **테스트**: `cargo test` SQLite·PostgreSQL
  - 결과: `inventory_locations_items.rs` 1개 추가, SQLite·PostgreSQL 각 281개 통과. 앱은 `null` 필드를 보내지 않아(`encodeDefaults=false`) 장소 수정 때 아이콘이 지워지지 않음
- 보류: 장소 깊이·개수, 카테고리 개수 상한(앱이 쓰는 범위 확인 필요)

### Phase 81: 내보낸 구성원 초대 코드 재사용, 점검 모드 서버 적용, /health 최신 버전 일치, 이름 변경 권한 재확인 (서버)
2026-12-15 서버 가구·초대·배포 파일 교차 검토에서 확인한 항목입니다.
- [x] **내보낸 구성원 재가입(중간)**: 내보낸 구성원이 아직 살아 있는 같은 초대 코드로 다시 들어올 수 있음 → 구성원을 내보내면 그 가구의 초대 코드를 모두 지움
  - 결과: 다른 구성원을 내보낼 때도(마지막 구성원 탈퇴와 같이) `invite_codes`를 지움. 내보낸 사람이 같은 코드로 참여하면 `404 INVALID_INVITE_CODE`. 본인 탈퇴는 그대로(코드 유지).
- [x] **점검 모드 서버 적용(낮음~중간)**: `MAINTENANCE_MODE=true`여도 서버는 알려 주기만 하고 요청을 받음 → `/api/v1/health`·`/api/v1/releases/*` 외에는 `503 MAINTENANCE`
  - 결과: `MAINTENANCE_MODE=true`로 기동하면 미들웨어가 API 경로 중 `/health`·`/releases`·`/releases/*` 외를 `503 MAINTENANCE`로 거절(메시지는 `MAINTENANCE_MESSAGE`, 없으면 기본 문구). 앱은 `503` 갱신 실패에서 토큰을 지우지 않음(Phase 77).
- [x] **/health 최신 버전 일치(낮음)**: `/health`가 APK 파일이 없거나 파일 이름이 안전하지 않아도 `latest.json` 버전을 알려 줘 앱이 받을 수 없는 업데이트를 띄움 → `/releases`와 같은 읽기·파일 확인 사용
  - 결과: `/health`가 `releases::load_latest_android_release_meta` + APK 파일 존재 확인을 그대로 씀. 파일 이름이 없거나 `../` 같은 이름, APK가 없으면 `null`.
- [x] **이름 변경 권한 재확인(낮음)**: 가구 이름 변경만 잠금 안에서 소유자 권한을 다시 확인하지 않음 → 다른 변경 경로처럼 재확인
  - 결과: `PATCH /households/{id}`가 가구 잠금 뒤 `member_role`을 다시 읽어 방장이 아니면 `403`.
- [x] **테스트**: `cargo test` SQLite·PostgreSQL
  - 결과: 단위 1개·통합 1개 추가, 기존 3개 보강. SQLite·PostgreSQL 각 283개 통과.

### Phase 82: 장보기 완료 비우기·냉장고에 넣기·의견 보내기 안정화 (Android)
2026-12-15 Android 장보기·설정 화면 검토에서 확인한 항목입니다.
- [x] **완료 비우기 전 대기 체크 전송(중간~높음)**: 오프라인에서 체크를 푼 항목이 아직 서버에 안 갔으면 `완료 비우기`가 서버에서 그 항목을 지움 → 비우기 전에 대기 중인 체크를 먼저 보냄(실패하면 비우지 않음)
  - 결과: `FridgeRepository.clearPurchasedShoppingItems`가 먼저 `flushPendingShoppingPurchases`를 부르고, 전송이 실패(연결 문제·서버 오류)하거나 대기 체크가 남아 있으면 서버에 비우기 요청을 보내지 않고 `PendingShoppingPurchasesException`을 던짐. 화면에는 `아직 보내지 못한 구매 체크가 있어 비우지 않았어요. 연결을 확인한 뒤 다시 시도해 주세요.`를 안내. 확인 대화상자의 개수는 기기 목록(대기 체크 반영) 기준이라 전송 뒤 서버 상태와 같음.
- [x] **냉장고에 넣기 대상 고정(중간)**: 시트를 연 뒤 새로고침으로 들어온 다른 사람의 완료 항목까지 함께 옮김 → 시트를 열 때 본 항목만 보냄
  - 결과: 시트를 열 때 구매 완료 항목 id를 기억하고(`MoveToInventorySnapshot.take`), 시트·전송 대상은 그 id 중 지금도 구매 완료인 항목만(`itemsToMove`, 열 때 순서 유지). 그사이 지워졌거나 체크를 푼 항목은 빼고, 대상이 모두 사라지면 시트를 닫음.
- [x] **냉장고에 넣기 중복 전송(중간)**: 확인 뒤 응답 전에 다시 누르면 두 번째 요청의 `409` 오류가 성공 안내를 덮음 → 진행 중이면 버튼을 막음
  - 결과: `MainViewModel`에 `InFlightFlag`(Phase 72) 기반 `isMovingToInventory`를 두고 진행 중 요청은 보내지 않음. 진행 중에는 `냉장고에 넣기` 버튼과 시트의 입고 버튼을 비활성화.
- [x] **의견 보내기 내용 유실(중간)**: 보내기를 누르면 바로 제목·내용을 지워 `429`·네트워크 실패 때 쓴 글이 사라짐 → 성공했을 때만 지움
  - 결과: `submitFeatureRequest`가 올리기에 성공했을 때만 `onSuccess`를 부르고, 시트는 그때 입력란을 비움. 기다리는 사이 제목·내용을 고쳤으면 지우지 않음(`FeedbackDraft.shouldClearAfterSuccess`).
- [x] **진단 보고 중복 전송(낮음)**: 보낸 뒤에도 같은 기록을 다시 보내 하루 20회 한도를 씀 → 성공하면 보낸 기록을 비움
  - 결과: 전송에 성공하면 보낸 기록만 지움(`DiagnosticLogStore.removeAll`). 보내는 사이 새로 생긴 기록은 남아 다음 보고에 담기고, 보낸 기록이 `오늘 메뉴` 오류 카드였으면 함께 닫음. 새 기록이 없으면 `전송할 진단 로그가 없습니다.`로 다시 보내지 않음.
- [x] **테스트**: JVM 단위 테스트, `testDebugUnitTest`·`assembleDebug`
  - 결과: 14개 추가(`ShoppingOfflinePurchaseTest` 3, `MoveToInventorySnapshotTest` 5, `FeedbackDraftTest` 3, `DiagnosticLogStoreTest` 3). 전체 `testDebugUnitTest` 387개 통과, `assembleDebug` 성공. 실기기 확인은 미실시.
- 보류: 냉장고에 넣기 항목별 장소·기한 선택(화면 시안 필요)

### Phase 83: 카테고리 삭제 경합, 월별 통계 오래된 달, 사진 저장 원자성, 업로드 오류 구분 (서버)
2026-12-15 서버 통계·사진·활동·카테고리 검토에서 확인한 항목입니다.
- [x] **카테고리 삭제 경합(낮음~중간, PostgreSQL)**: 품목·장보기 등록·수정이 카테고리를 확인한 뒤 커밋 전에 그 카테고리가 삭제되면, 삭제 쪽 일괄 변경이 미커밋 행을 못 봐 없는 카테고리 코드가 남음 → 카테고리를 확인하는 요청은 가구 카테고리 잠금을 공유 모드로 잡아 카테고리 생성·수정·삭제(배타 모드)와 직렬화
  - 결과: `lock_categories_shared`(기본 카테고리 확인 뒤 `pg_advisory_xact_lock_shared`)를 `validate_category_code(_or_default)`·`냉장고에 넣기`·부족 재료 장보기 추가에서 사용. 품목 등록·수정은 카테고리를 장소·품목 행보다 먼저 확인하도록 순서 변경(잠금 순서 문서 갱신). SQLite는 `BEGIN IMMEDIATE`라 변화 없음.
- [x] **월별 통계 오래된 달(낮음)**: 서울 시간대 역사상 자정이 없거나 두 번인 달(예: `1948-06`)을 조회하면 `500` → 고정 `+09:00` 경계 사용
  - 결과: 자정이 두 번이면 이른 쪽, 자정이 없으면 고정 `+09:00`으로 계산. `1908-04`·`1948-06` 등 `200`.
- [x] **사진 저장 원자성(낮음)**: 같은 키 재업로드가 최종 경로에 바로 써서, 동시에 읽으면 잘린 파일을 받고 쓰다 실패하면 파일이 깨진 채 남음 → 임시 파일에 쓴 뒤 이름 바꾸기
  - 결과: 같은 디렉터리의 `.이름.tmp-uuid`에 쓴 뒤 `rename`, 실패하면 임시 파일 삭제.
- [x] **업로드 오류 구분(낮음)**: 본문 읽기 오류(연결 끊김 등)를 모두 `413 MEDIA_FILE_TOO_LARGE`로 응답 → 크기 초과만 `413`, 나머지는 `400`
  - 결과: 원인 사슬에 `LengthLimitError`가 있을 때만 `413 MEDIA_FILE_TOO_LARGE`, 그 밖은 `400 MEDIA_UPLOAD_INCOMPLETE`(`http-body-util`을 일반 의존성으로).
- [x] **테스트**: `cargo test` SQLite·PostgreSQL
  - 결과: `phase83_hardening.rs` 3개 추가, SQLite·PostgreSQL 각 286개 통과. 실제 동시 삭제 경합은 잠금 충돌 확인으로 대신함.
- 보류: 끝난 품목에 묶음을 추가해 다시 진행 중이 되면 이전 달 통계에서 빠짐(Phase 78 보류와 같음, 통계를 활동 기록 기준으로 바꿀지 결정 필요)

### Phase 84: 오프라인·점검 중 저장된 목록 보기, 로그인 반쯤 성공, 가구에서 내보내짐, 메뉴 재시도 중복 (Android)
2026-12-15 Android 재고·메뉴·동기화·접속 화면 검토에서 확인한 항목입니다.
- [x] **오프라인·점검 중 진입(높음)**: 로그인·가구 정보와 저장된 목록이 있어도 `/health`가 실패하면 연결 화면에서 넘어가지 못함(문서의 "재방문 사용자 오프라인 우선 진입"과 다름) → 강제 업데이트가 아니면 연결 화면에 `저장된 목록 보기`를 두고, 들어가면 연결 상태를 배너로 안내
  - 결과: 토큰·가구 id가 있고 실패 원인이 강제 업데이트가 아니면(`ServerConnectionState.Failed.isForceUpdate`, `OfflineEntryPolicy.canEnter`) 연결 화면에 `저장된 목록 보기`를 둠. 누르면 메인 화면(Room 목록)으로 들어가고 위에 동기화 실패 배너와 같은 모양의 연결 상태 배너(점검이면 점검 문구, `다시 시도`)를 보여 줌. 당겨서 새로고침은 먼저 연결을 다시 확인(`refreshFromUser`). 연결되면 배너가 사라지고 평소처럼 동기화, 강제 업데이트로 확인되면 연결 화면으로 돌아감. 로그아웃하면 풀림.
- [x] **연결 화면 자동 재시도(높음)**: 네트워크가 돌아와도 `다시 연결하기`를 눌러야 함 → 연결 화면 실패 상태도 네트워크 복구 때 다시 확인
  - 결과: 연결 복구 때 다시 확인할 `밀린 일`(`ReconnectPendingWork.has`)에 연결 화면 실패 상태와 `저장된 목록 보기` 중을 더함. 끊겼다가 돌아오면 1.5초 뒤 `/health`를 다시 확인.
- [x] **로그인 반쯤 성공(중간~높음)**: 토큰 저장 뒤 `/users/me`가 실패하면 가구가 있는 사용자도 `우리집 만들기` 단계에 머물러 가구를 하나 더 만들 수 있음 → 로그인 직후 가구 확인 실패면 세션을 지우고 오류 안내, 토큰은 있는데 가구 id가 없으면 가구 목록을 다시 확인하고 재시도·로그아웃 제공
  - 결과: 로그인·가입·체험 로그인이 `FridgeRepository.completeLogin`을 거침. `/users/me`가 실패하면 리프레시 토큰 폐기(4초, 실패 무시)·토큰 삭제 후 `AuthApiException`(`로그인 후 우리집 정보를 확인하지 못했어요. …`). 세션 만료 보관 체크 복원(Phase 64)은 가구 확인 뒤로 옮김. 서버 연결이 확인됐을 때 토큰만 있고 가구 id가 없으면 가구 목록을 다시 확인하고, 확인 중·실패면 가구 만들기·참여 대신 진행 표시 또는 `다시 확인`·`로그아웃`(대기 장보기 체크가 있으면 확인 대화상자)을 보여 줌. 가구가 하나도 없으면 이전 가구 선택을 지움.
- [x] **가구에서 내보내짐(중간)**: 내보내진 뒤에도 이전 가구의 저장된 목록이 계속 보이고 동기화가 `403`으로 계속 실패 → 가구 목록에 현재 가구가 없거나 동기화가 `403`이면 다른 가구로 바꾸거나(없으면 가구 선택 단계) 그 가구의 저장 데이터를 지움
  - 결과: `refreshAll`이 받은 가구 목록(품목·보관 장소 동기화가 `403`이면 목록을 다시 받음)에 현재 가구가 없으면 그 가구의 Room 품목·장소·장보기·카테고리를 지우고(`forgetHousehold`, 변경 번호도 올림) 첫 가구로 전환하거나, 남은 가구가 없으면 가구 선택을 지워 가구 만들기·참여 단계로 보냄(`HouseholdMembershipDecision`). 안내 문구를 띄우고 이전 가구의 동기화 오류는 남기지 않음.
- [x] **메뉴 추천 재시도 중복(중간)**: 확인이 끊긴 뒤 `다시 시도`가 새 추천을 요청해 사용량을 두 번 씀 → 진행 중인 추천 id를 기억해 먼저 상태를 확인하고, 실패·시간 초과 때 추천 목록을 다시 받음
  - 결과: 진행 중 추천 id를 가구와 함께 기억(`PendingMenuRecommendation`)하고, 다음 시도는 한도·엔진 확인 전에 먼저 그 추천을 조회해 진행 중이면 이어서 확인, 성공이면 그 결과 표시, 실패·`404`면 새로 요청. 진행 중 추천이 있으면 한도에 닿아도 오류 카드 `다시 시도` 가능. 확인 실패·시간 초과 때 `refreshMenuRecommendations()`. `(n/3)` 표시와 멈춤 기준을 `MenuPollRetry.MAX_RETRIES`(3)로 통일(3번 다시 확인 뒤 다음 오류에서 멈춤).
- [x] **가구 전환 뒤 늦은 보조 새로고침(중간~낮음)**: 이전 가구의 구성원 수·활동·메뉴가 새 가구 화면에 보일 수 있음 → 반영 전 현재 가구 확인, 전환 때 진행 중 새로고침 취소
  - 결과: `launchSecondaryRefresh`의 구성원 수·활동·월별 통계·추천·AI 상태·사용량 반영을 모두 `householdCheck.ifCurrent(hhId)`로 감쌈. 가구 전환(`resetHouseholdScopedState`)이 `refreshJob`·`secondaryRefreshJob`·메뉴 확인을 바로 취소하고, 핵심 새로고침도 끝난 뒤 현재 가구가 아니면 오류 배너를 쓰지 않음.
- [x] **카테고리 동기화 덮어쓰기(낮음)**: 늦게 온 카테고리 응답이 방금 만든 카테고리를 지움 → 품목·장소와 같은 가구별 변경 번호 적용
  - 결과: `categorySyncGuard`(`HouseholdSyncGuard`) 추가. `getCategories`는 번호가 그대로일 때만 Room을 바꾸고 아니면 한 번 더 받음. 추가·수정은 서버 응답을 Room에 바로 넣으며 번호를 올리고, 삭제는 번호만 올림.
- [x] **재고 화면 작은 문제(낮음)**: 필터 `초기화`가 검색어를 지우지 않음, 앱을 켜 둔 채 자정이 지나면 D-day가 어제 기준, 메뉴 탭에 다시 들어오면 고른 추천이 최근 완료 추천으로 바뀜
  - 결과: 필터 시트 `초기화`가 검색어도 지우고 검색창을 닫음. 화면에 보이는 동안 다음 KST 자정(+1초)에 날짜를 다시 계산(`KstToday.millisUntilNextMidnight`, `ON_STOP`에 멈춤). 완료 추천 자동 전환 신호는 한 번 쓰면 지우고(`consumeLatestCompletedMenuRecommendation`), 고른 추천 칩은 `MainActivity`에서 가구별로 기억해 탭에 다시 들어와도 유지.
- [x] **테스트**: JVM 단위 테스트, `testDebugUnitTest`·`assembleDebug`
  - 결과: 17개 추가(`Phase84PoliciesTest` 12, `LoginHouseholdCheckAndCategoryGuardTest` 5). 전체 `testDebugUnitTest` 404개 통과, `assembleDebug` 성공. 실기기 확인은 미실시.
- 보류: 로그아웃 중 진행 중인 변경 작업이 Room에 다시 쓰는 문제(세션 범위 작업 관리 필요), 이동·폐기 대화상자가 품목 사본을 쓰는 문제(실패 시 이미 목록을 다시 받음)

### Phase 85: 배포 뒤 멈춘 AI 추천 작업, 동기 요청 취소, 시간 초과 사용량, 오류 원문 (서버)
2026-12-15 서버 AI 메뉴 추천 작업 흐름 검토에서 확인한 항목입니다.
- [x] **배포·재시작 뒤 멈춘 작업(중간~높음)**: 배포로 끊긴 추천 작업이 `RUNNING`으로 남고, 앱이 확인하는 단건·목록 조회는 정리하지 않아 앱은 260초 동안 기다린 뒤 일반 시간 초과만 보여 줌(그동안 일일 한도에도 셈) → 서버 시작 때 남은 `RUNNING`을 `FAILED`로 정리, 단건·목록 조회에서도 오래된 작업 정리
  - 결과: `fail_interrupted_jobs_on_startup`을 마이그레이션 뒤·요청 받기 전에 실행(단계 `중단`, `AI_JOB_STALE`). `GET /menu-recommendations`·`/{id}`도 가구의 5분 넘은 작업을 정리.
- [x] **동기 요청 취소(중간)**: `async_mode` 없이 보낸 요청이 연결 끊김으로 취소되면 작업이 `RUNNING`으로 남음 → 작업을 따로 실행하고 응답은 그 결과를 기다림
  - 결과: 동기 모드도 `tokio::spawn` 후 `JoinHandle`을 기다림(핸들러가 취소돼도 작업은 계속).
- [x] **시간 초과 사용량(중간~낮음)**: OpenAI·Gemini 호출이 시간 초과·응답 본문 읽기 실패로 끝나면 사용량을 0으로 기록해 무료 한도를 적게 셈 → 워커 시간 초과와 같이 예약 추정치로 기록
  - 결과: `LlmError::may_have_consumed`(OpenAI 시간 초과, Gemini `ReadTimeout`·`BodyReadError`)이고 사용량이 없으면 합성·수리·검색 호출 쪽에서 `TIMEOUT_ESTIMATE`로 기록. Gemini `200` 본문 읽기 실패를 "JSON 아님" 대신 네트워크 오류로 처리. 연결 실패는 그대로(요청이 가지 않았을 수 있음).
- [x] **늦은 진행 단계 덮어쓰기(낮음)**: 끝난 작업의 진행 단계를 늦은 진행 알림이 덮어씀 → `RUNNING`일 때만 바꾸고, 작업 제한 시간을 가구·품목 읽기부터 셈
  - 결과: 진행 단계 `UPDATE`에 `AND status = 'RUNNING'`, 생성 제한 시간에서 읽기에 쓴 시간을 뺌.
- [x] **오류 원문 노출(낮음)**: 실패 작업 메시지에 AI 제공자 오류 원문(가린 키 일부 등)이 붙어 가구 구성원 모두에게 보임 → 저장 메시지는 고정 문구, 원문은 서버 로그에만
  - 결과: `mark_failed`가 `details.hint`를 메시지에 붙이지 않고 `warn` 로그로만 남김. 동기 요청의 오류 응답 `details`는 그대로.
- [x] **테스트**: `cargo test` SQLite·PostgreSQL
  - 결과: 통합 3개 추가, SQLite·PostgreSQL 각 289개 통과.
- 보류: 종료 때 진행 중 작업을 기다렸다 정리(시작 때 정리로 대신), 여러 서버 인스턴스에서의 사용량 예약(현재 단일 인스턴스), AI 응답 본문 크기 상한

### Phase 86: 새 장소 정렬 순서, 연쇄 삭제 기록 보존, 마지막 장소 삭제 안내, AI 워커 연동 보완 (서버)
2026-12-15 Android 관리 화면·Python AI 워커 검토에서 확인한 서버 쪽 항목입니다.
- [x] **새 장소 정렬 순서(중간)**: 정렬 순서를 보내지 않은 새 장소가 모두 `0`이라 같은 순서끼리 겹쳐 앱의 위·아래 이동이 반대로 움직임 → 보내지 않으면 같은 상위의 마지막 순서 + 1(카테고리와 같은 규칙)
  - 결과: `sort_order`가 없으면 같은 상위(최상위는 `parent_id IS NULL`)의 `MAX + 1`, 보낸 값은 그대로.
- [x] **연쇄 삭제 기록 보존(중간~높음)**: `cascade` 삭제가 소비·폐기된 품목까지 지워 월별 통계가 바뀜(앱 확인 문구는 보관 중 품목만 셈) → 끝난 품목은 지우는 트리 밖 상위 장소(없으면 다른 장소)로 옮기고, 옮길 곳이 없을 때만 함께 지움
  - 결과: 품목 행을 잠근 뒤 `status <> 'ACTIVE'`를 트리 밖으로 옮기고 진행 중 품목만 사진 정리·삭제. 마지막 장소 검사로 옮길 곳은 항상 있음.
- [x] **마지막 장소 삭제 안내(낮음)**: 장소가 하나뿐이고 끝난 기록만 있으면 앱은 "안전하게 삭제"라고 하는데 서버는 "하위 장소나 품목이 있어" `409` → `409 LAST_LOCATION`(마지막 보관 장소는 지울 수 없음)으로 구분
  - 결과: `restrict`(장소가 하나뿐)·`cascade`(트리가 모든 장소)면 `409 LAST_LOCATION`. `move`는 대상이 남으므로 해당 없음.
- [x] **AI 워커 비정상 종료 사용량(중간~높음)**: 워커가 메모리 부족 등으로 죽어 연결이 끊기거나 응답이 깨지면 사용량을 0으로 기록 → 요청을 보낸 뒤의 전송 오류·깨진 응답(사용량 없음)은 예약 추정치로 기록(연결 자체 실패는 제외)
  - 결과: `WorkerError::Transport`에 `sent`(연결 실패가 아니면 `true`), `may_have_consumed()`(시간 초과·보낸 뒤 실패·사용량 없는 깨진 응답)일 때 `TIMEOUT_ESTIMATE` 기록.
- [x] **AI 워커 연동 값(낮음)**: 워커 토큰 앞뒤 공백을 서버만 그대로 보내 항상 `401`, 품목 2000개 초과·제한 시간 3600초 초과면 워커가 항상 `422`, 워커 오류 `details`의 원문(`hint`·`error_type`)이 사용자 오류에 그대로 실림 → 토큰 다듬기, 품목·제한 시간 상한 맞춤, 원문은 로그에만
  - 결과: 토큰 헤더 `trim()`, `inventory` 2000개까지, `deadline_seconds` 3600 상한, `classify_worker_error`가 `hint`(로그)·`error_type` 제거.
- [x] **테스트**: `cargo test` SQLite·PostgreSQL
  - 결과: 통합 2개 추가, SQLite·PostgreSQL 각 291개 통과. 앱은 새 장소에 정렬 순서를 보내지 않도록 Phase 88에서 맞춤.

### Phase 87: AI 워커 제한 시간·동시 실행·인증 보완 (Python 워커)
2026-12-15 Python AI 워커(`legacy/fastapi-server`, `app.worker`) 검토에서 확인한 항목입니다.
- [x] **OpenAI 재시도로 제한 시간 초과(중간)**: 호출마다 남은 시간으로 제한하지만 SDK 재시도(`max_retries: 1`)로 남은 시간의 두 배까지 걸려 서버가 먼저 끊고 정확한 사용량을 잃음 → 제한 시간이 있으면 재시도 0회, 1~2초 여유
  - 결과: 마감이 있으면 `SUPERVISOR` `ChatOpenAI` `max_retries=0`, 호출 제한 시간 = `min(AI_MENU_TIMEOUT_SECONDS, 남은 시간 − 1.5초)`(최소 0.5초). 각 LLM 호출 직전 줄이는 콜백도 같은 계산(`ai_quota.deadline_call_timeout`, `AiUsageContext.call_timeout`). (`legacy/fastapi-server/app/services/menu_agent.py`, `legacy/fastapi-server/app/services/ai_quota.py`)
- [x] **Gemini·다이소 호출 제한 시간(중간~낮음)**: 고정 20초·5초라 마감 직전에 시작한 검색이 마감을 넘김 → 남은 시간과 설정값 중 작은 값, 재시도 사이 마감 확인
  - 결과: `GeminiClient.generate(deadline=ctx)`·`DaisoMcpClient(deadline=ctx)` — 매 시도(사고 설정 거부 `400` 재시도, `429`/`503`/`404` 대체 모델 포함) 전에 마감을 확인해 지났으면 `WorkerDeadlineExceeded`(→ `504 AI_TIMEOUT`)를 그대로 올리고(검색 생략·폴백 결과로 삼키지 않음), 제한 시간은 `min(GEMINI_TIMEOUT_SECONDS·DAISO_MCP_TIMEOUT_SECONDS, 남은 시간 − 1.5초)`. 마감이 없으면 설정값 그대로. (`legacy/fastapi-server/app/services/gemini_client.py`, `legacy/fastapi-server/app/services/daiso_mcp_client.py`)
- [x] **동시 실행 제한(중간~낮음)**: 동시 실행 상한이 없어(스레드 40개) 384MB 컨테이너가 메모리 부족으로 죽으면 진행 중 작업이 모두 끊김 → 동시 실행 1~2개, 넘으면 `503 WORKER_BUSY`(서버는 빠른 경로로 대체), 마감은 요청을 받은 시각부터
  - 결과: 프로세스 전체 `asyncio.Semaphore`(`PY_AI_WORKER_MAX_CONCURRENCY`, 기본 `1` — 384MB에 추천 1건 피크 기준), 자리가 없으면 기다리지 않고 `503 WORKER_BUSY`(`details.usage: []`). Rust `classify_worker_error`는 `AI_AUTH_ERROR`·`NO_FRIDGE_ONLY_MENU_FOUND`만 실패로 보므로 예약을 풀고 `fast`로 대체(Rust 변경 없음). 슬롯은 스레드 실행이 끝날 때까지 유지. 마감은 핸들러 진입 때 잰 `time.monotonic()` 기준(본문 읽기·스레드 대기 포함). (`legacy/fastapi-server/app/worker.py`, `legacy/fastapi-server/app/core/config.py`)
- [x] **토큰 없는 로컬 기본값(낮음~중간)**: `APP_ENV=local`이고 토큰이 비면 인증 없이 `0.0.0.0`에서 열림 → 토큰이 없으면 로컬에서도 루프백 요청만 허용
  - 결과: 토큰이 비면(로컬) 클라이언트 주소가 루프백(`127.0.0.0/8`, `::1`, IPv4 매핑 `::ffff:127.x`, `localhost`)일 때만 통과, 그 밖(같은 네트워크 기기, Compose 다른 컨테이너, 주소 없음)은 `401 WORKER_UNAUTHORIZED`. 운영(토큰 없음 → 기동 차단·`503`)은 그대로. 테스트는 `TestClient(client=("127.0.0.1", …))`로 루프백을, 기본 `testclient` 주소는 거부 사례로 확인. (`legacy/fastapi-server/app/worker.py`)
- [x] **요청 본문 크기(낮음)**: 본문 전체를 읽은 뒤 검증 → `Content-Length` 상한(2MB)
  - 결과: 토큰 확인 다음, 본문을 읽기 전에 `Content-Length`가 `PY_AI_WORKER_MAX_BODY_BYTES`(기본 2MB)를 넘으면 `413 PAYLOAD_TOO_LARGE`, 잘못된 값이면 `400`. `Content-Length` 없는 분할 전송도 조각을 읽으며 상한을 넘는 순간 `413`. 워커 오류는 모두 `{"error":{"code","message","details":{…,"usage":[]}}}` 형태. (`legacy/fastapi-server/app/worker.py`)
- [x] **테스트**: `uv run pytest`(워커 테스트), `ruff check`
  - 결과: `tests/test_ai_worker.py` 25개 추가·기존 3개 갱신(토큰 없는 로컬 → 루프백만, 재시도 `1`→`0`), 53개 통과(CI와 같은 `tests/**/test_*worker*.py` 선택). Gemini 가짜 클라이언트 2개에 `deadline` 인자 추가. `ruff check .` 통과. 전체 `pytest`는 276개 통과·1개 건너뜀·1개 실패(`test_web_prototype_served` — `legacy/web-proto` 경로 부재로 이번 변경과 무관한 기존 실패).
- 보류: 동시 요청의 무료 Gemini 한도 합산(서버가 연구 호출을 예약하도록 바꾸는 큰 변경, 동시 실행 제한으로 완화)

### Phase 88: 장소 순서 이동, 장소 아이콘 기본값, 사진 선택 순서, AI 가져오기 건너뛰기, 알림 권한 (Android)
2026-12-15 Android 관리 화면·사진·AI 가져오기·알림 검토에서 확인한 항목입니다.
- [x] **장소 위·아래 이동(높음)**: 같은 순서 장소끼리 바꾸면 반대로 움직이거나 그대로, 두 번의 수정 요청 중 하나만 성공하면 어긋남, 연타 시 오래된 순서로 계산 → 형제 목록 전체를 0부터 다시 매겨 바뀐 것만 보내고 진행 중 연타 막음, 새 장소는 정렬 순서를 보내지 않음(서버가 마지막 + 1)
  - 결과: `▲`/`▼`가 같은 상위 형제 목록을 화면 순서(정렬 순서, id)대로 0부터 다시 매기며 두 장소 자리를 바꾸고 정렬 순서가 바뀐 장소만 `PATCH`(`SiblingReorder.swapAndRenumber`). `InFlightFlag` 기반 `isReordering`으로 진행 중 연타를 무시하고 버튼을 비활성화, 끝나면(일부만 저장돼 실패해도) 장소·품목 목록을 서버 기준으로 다시 받음(`FridgeRepository.refreshLocationsAndItems`, 중간 수정은 `syncAfter = false`). 카테고리 순서 바꾸기도 같은 규칙. 새 장소 요청의 `sort_order`는 `Int? = null`이라 JSON에 싣지 않음(서버 Phase 86이 마지막 + 1).
- [x] **장소 삭제 안내(중간)**: 함께 삭제 확인 문구가 보관 중 품목만 말함, 서버 `409`(비어 있지 않음·마지막 장소) 때 모순된 안내 → 문구 보완, `409`면 목록을 다시 받고 옮기기·함께 삭제 선택을 다시 보여 줌(마지막 장소는 지울 수 없다고 안내)
  - 결과: 함께 삭제 확인 문구를 `'이름' 장소와 보관 중 품목 N개와 하위 장소 M개가 삭제되고, 소비·폐기 기록은 상위 장소로 옮겨 통계는 유지돼요.`로, 선택지 설명도 같은 취지로 바꿈(`LocationDeleteCopy`). `409 LOCATION_NOT_EMPTY`면 장소·품목을 다시 받고 삭제 대화상자를 옮기기·함께 삭제 선택으로 다시 엶(앱 목록이 비어 보여도 선택지를 보여 줌). `409 LAST_LOCATION`이면 `마지막 보관 장소는 삭제할 수 없어요.`, 장소가 하나뿐이면 삭제 버튼 비활성화(`LocationDeleteFailure`).
- [x] **장소 아이콘 기본값(중간)**: 아이콘이 없는 장소를 수정하면 `kitchen` 아이콘이 저장되고 아이콘을 지울 수 없음 → `기본(유형 따라)` 선택, 바뀐 경우에만 보내고 지울 때는 `null`을 명시
  - 결과: 아이콘 선택 맨 앞에 `기본(유형 따라)`(선택한 유형의 기본 아이콘 표시)을 두고 아이콘 없는 장소는 이 값으로 시작. 수정 때 아이콘이 바뀐 경우에만 보내고 기본으로 바꾸면 `"icon": ""`로 지움(서버 `locations.rs`는 `null`·`""` 모두 지움, 앱 JSON은 기본값 `null`을 싣지 않아 빈 문자열 사용, `LocationIconChange`). `MainViewModel.updateLocation`이 빈 문자열을 버리지 않게 함.
- [x] **사진 선택 순서(중간)**: 압축 중 삭제하면 사진이 되살아나고, 두 장을 연달아 고르면 늦게 끝난 사진이 남음 → 선택마다 번호를 두고 오래된 결과 버림
  - 결과: `PhotoPickSequencer`가 선택마다 번호를 올리고 압축이 끝났을 때 최신 번호일 때만 결과를 씀. 수정 시트(`ItemPhotoPicker`)는 `사진 제거` 때 `discardPending()`으로 번호를 올리고, 등록 화면은 Phase 79 `photoGeneration`을 이 번호로 합쳐 새로 고를 때(`beginPhotoPick`)·`사진 제거`(`removePhoto`) 때도 올림. 진행 표시는 최신 선택이 압축 중일 때만.
- [x] **카메라·갤러리 실행 실패(중간~낮음)**: 카메라 앱이 없거나 정책으로 막히면 앱이 종료됨 → 실행 예외를 잡아 안내하고 임시 파일 삭제, 시작 때 하루 지난 카메라 임시 파일 정리
  - 결과: `CameraTempFiles.launchSafely`로 카메라·앨범 실행 예외(`ActivityNotFoundException`·`SecurityException`·`IllegalStateException`)를 잡아 `카메라 앱을 열 수 없어요. 앨범에서 사진을 골라 주세요.`/`사진을 고를 수 있는 앱을 열 수 없어요.`를 보여 주고 촬영 임시 파일을 지움(수정 시트·등록 화면). 앱 처음 시작 때 Phase 77 APK 정리 옆에서 `cache/camera_photos`의 하루 넘은 파일을 지움(`CameraTempFiles.cleanupStale`).
- [x] **AI 가져오기 건너뛰기(중간~낮음)**: `다음 품목: X [건너뛰기]`가 X가 아니라 지금 입력 중인 품목을 버림, 이름이 같은 장소가 여럿이면 첫 장소에만 넣음 → 문구를 `이 품목 건너뛰기`로, 장소는 전체 경로로 먼저 맞춤
  - 결과: 대기열 줄을 `지금 입력 중: 이름` + `다음 품목: X (남은 품목 N개)`로 나누고 버튼을 `이 품목 건너뛰기`로 지금 품목 옆에 둠(동작은 그대로 지금 품목을 버리고 다음 품목 채움, `skipCurrentImport`). 가져온 뒤 고친 내용이 있으면 확인 대화상자(`hasEditsSinceImport`). 프롬프트 장소 목록을 전체 경로로 바꾸고, 매칭은 전체 경로 먼저(`>` 주변 공백 무시) → 이름이 하나뿐인 장소 순, 같은 이름이 여럿이면 매칭하지 않음(`AiItemImport.matchLocation`).
- [x] **알림 권한 첫 거절(낮음~중간)**: 권한 창을 바깥 눌러 닫으면 `설정 열기`만 보임 → 한 번 더 요청하고, 그래도 거절이면 설정 안내
  - 결과: 요청 결과마다 "거부 + 설명 불가" 연속 횟수를 기록(허용·설명 가능 거부면 0)하고 한 번뿐이면 `권한 허용`을 유지, 두 번째도 같으면 시스템 알림 설정을 열고 이후 `설정 열기`(`NotificationPermissionState.afterRequestResult`·`becameBlocked`). 예전 요청 기록만 있으면 1로 봄(`migratedDenials`). 앱 시작 때 자동 요청의 결과도 기록(설정 자동 열기 없음).
- [x] **테스트**: JVM 단위 테스트, `testDebugUnitTest`·`assembleDebug`
  - 결과: 26개 추가(`Phase88PoliciesTest` 17, `Phase88PhotoTest` 5(Robolectric), `NotificationPermissionStateTest` +4), `AiItemImportTest` 프롬프트 기대값 갱신. 전체 `testDebugUnitTest` 430개 통과, `assembleDebug` 성공. 실기기 확인은 미실시.
- 보류: 카테고리 관리 시트 위·아래 버튼 진행 중 비활성화(뷰모델에서 연타는 무시함), 서버 Phase 86(`LAST_LOCATION`·끝난 기록 보존·새 장소 순서) 배포 전에는 해당 안내가 서버 동작과 다를 수 있음

### Phase 89: 토큰 암호화 키 일시 오류, 설정 파일 손상, 오류 문구·진단 내용 (Android)
2026-12-15 Android 저장소·DB·네트워크 계층 검토에서 확인한 항목입니다(Phase 46 이후 보류한 키 저장소 일시 오류 포함).
- [x] **토큰 저장 중 키 삭제(중간~높음)**: 액세스·리프레시 토큰을 따로 암호화하다 두 번째에서 키 저장소 일시 오류가 나면 키를 지우고 새로 만들어, 먼저 저장한 액세스 토큰을 다시 못 읽음(로그인·갱신 직후 로그아웃처럼 보임) → 키를 한 번 받아 둘을 함께 암호화, 실패하면 키를 지우지 않고 한 번 다시 시도, 키가 정말 깨졌을 때만 새 키로 둘 다 다시 저장
  - 결과: `TokenCipher.encryptAll`이 키를 한 번 받아 액세스·리프레시 토큰을 함께 암호화(`TokenStorage.saveTokens`는 입출력 스레드에서 호출). 실패하면 원인 사슬로 분류(`TokenKeyErrors.classify`)해, `UnrecoverableKeyException`·`InvalidKeyException`(`KeyPermanentlyInvalidatedException` 포함)이면 키를 지우고 새 키로 둘 다 처음부터 다시(한 번), 그 밖(`KeyStoreException`·`ProviderException` 등)은 키를 지우지 않고 50ms 뒤 한 번 다시, 그래도 실패하면 `TokenEncryptionException`. 빈 값만 있으면 키 저장소를 거치지 않음. (`android/app/src/main/java/com/fridge/manager/core/datastore/TokenCipher.kt`, `android/app/src/main/java/com/fridge/manager/core/datastore/TokenReadPolicy.kt`, `android/app/src/main/java/com/fridge/manager/core/datastore/TokenStorage.kt`)
- [x] **복호화 일시 오류를 로그아웃으로 처리(중간)**: 복호화 실패를 모두 "토큰 없음"으로 봐 로그인 화면으로 바뀌고 로그아웃 때 서버 폐기도 건너뜀 → 일시 오류와 영구 오류를 나눠 일시 오류는 짧게 다시 시도, 화면은 마지막 값을 유지
  - 결과: `TokenCipher.decryptResult`가 값·영구 무효(인증 태그 불일치·형식 오류·키 무효화)·일시 오류(`TokenDecryptResult`)를 돌려주고, `TokenStorage`가 일시 오류를 50·150ms 간격으로 두 번 더 시도(`TokenReadRetry`). 그래도 실패하면 `getAccessToken`/`getRefreshToken`은 null 대신 `TokenUnavailableException`(`IOException`, 요청은 연결 실패처럼 끝나고 갱신 경로도 세션을 지우지 않음), 로그인 여부 확인(`hasAccessToken`, 화면·업데이트 확인에서 사용)은 토큰이 있는 것으로 봄. 로그인 상태 흐름은 일시 오류면 내보내지 않아 마지막 값을 유지하고 1·2·5초 간격으로 다시 읽음(`decryptKeepingLast`). 로그아웃은 리프레시 토큰을 못 읽으면 300ms 뒤 다시 읽어(최대 3번, 4초 제한 안) 서버 폐기를 보냄. (`android/app/src/main/java/com/fridge/manager/core/datastore/TokenStorage.kt`, `android/app/src/main/java/com/fridge/manager/core/datastore/TokenReadPolicy.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`)
- [x] **복호화가 화면 스레드에서 실행(낮음~중간)**: 토큰 흐름의 복호화가 메인 스레드에서 돌아 키 저장소가 느리면 버벅임 → 입출력 스레드에서 실행하고 같은 암호문은 메모리에 캐시
  - 결과: `accessTokenFlow`에 `flowOn(Dispatchers.IO)`·`distinctUntilChanged`, 토큰 읽기는 `withContext(Dispatchers.IO)`. `TokenCipher`가 암호문 → 평문을 최근 4개까지 메모리에 캐시(저장할 때도 넣음, 키 재생성·로그아웃 때 비움)해 `AuthInterceptor`가 요청마다 토큰을 읽어도 키 저장소를 거치지 않음. (`android/app/src/main/java/com/fridge/manager/core/datastore/TokenCipher.kt`, `android/app/src/main/java/com/fridge/manager/core/datastore/TokenStorage.kt`, `android/app/src/main/java/com/fridge/manager/core/network/AuthNetwork.kt`)
- [x] **설정 파일 손상(낮음)**: DataStore 파일이 깨지면 실행할 때마다 종료될 수 있음 → 손상 시 빈 설정으로 교체
  - 결과: `auth_prefs`·`notification_prefs`·`ai_menu_prefs` DataStore에 `ReplaceFileCorruptionHandler { emptyPreferences() }`(`resetPreferencesOnCorruption`)를 붙임. 토큰 파일이 깨지면 로그아웃 상태, 알림·AI 엔진 설정은 기본값. (`android/app/src/main/java/com/fridge/manager/core/datastore/DataStoreCorruption.kt`, `android/app/src/main/java/com/fridge/manager/core/datastore/TokenStorage.kt`, `android/app/src/main/java/com/fridge/manager/core/datastore/NotificationPreferences.kt`, `android/app/src/main/java/com/fridge/manager/core/datastore/AiMenuPreferences.kt`)
- [x] **오류 문구·진단 내용(낮음)**: 알 수 없는 예외의 영어 원문이 사용자에게 보임, 진단에 HTML 응답 본문 앞부분이 실림, 기본 주소를 해석하지 못하면 모든 호스트에 토큰을 붙임 → 앱이 정한 예외만 원문 표시, 진단 본문 대신 짧은 요약, 주소를 모르면 토큰을 붙이지 않음
  - 결과: `NetworkErrorMessages.userMessage`가 HTTP·연결 오류가 아닌 예외는 `UserFacingException` 표시가 있는 앱 예외(`ServerUnavailableException`·`AuthApiException`·`PendingShoppingPurchasesException`·`AiItemImportException`·`PhotoTooLargeException`·`TokenEncryptionException`·`TokenUnavailableException`)만 원문, 나머지는 기본 문구(앱 예외는 연결 문구보다 먼저 확인). 진단은 JSON이 아닌 오류 본문 대신 `HTML 응답`(+ `<title>` 60자, 호스트 가림) 또는 `JSON 아닌 응답 (형식, N자)`만, 네트워크 예외 원문은 호스트·IP·포트를 `<host>`로 가려 실음(예외 형식은 `errorType`에 그대로, `DiagnosticSummaries`). `AuthInterceptor`는 허용 호스트를 모르면(`API_BASE_URL` 해석 실패) 토큰을 붙이지 않음(`TokenAttachPolicy`). (`android/app/src/main/java/com/fridge/manager/core/network/NetworkErrorMessages.kt`, `android/app/src/main/java/com/fridge/manager/core/network/DiagnosticInterceptor.kt`, `android/app/src/main/java/com/fridge/manager/core/network/AuthNetwork.kt`, `android/app/src/main/java/com/fridge/manager/core/error/UserFacingException.kt`)
- [x] **테스트**: JVM 단위 테스트, `testDebugUnitTest`·`assembleDebug`
  - 결과: 17개 추가(`Phase89TokenTest` 8, `Phase89TokenStorageTest` 4(Robolectric + MockWebServer), `Phase89NetworkTest` 4, `NetworkErrorMessagesTest` +1), `TokenCipherTest`의 일시 오류 재시도 기대(키 삭제 0번)로 갱신. 전체 `testDebugUnitTest` 447개 통과, `assembleDebug` 성공. 실기기(실제 Keystore 일시 오류) 확인은 미실시.
- 보류: `MainViewModel` 진단 기록의 예외 원문(`hint`, AI 추천·동기화 실패)은 이번 범위(`DiagnosticInterceptor`) 밖이라 그대로 둠

### Phase 90: 로그인 해시 동시 실행 상한, 잠금 판정 경쟁, 운영 설정 범위 검사, IPv6 레이트리밋 (서버)
2026-12-15 서버 인증·레이트리밋 검토에서 확인한 항목입니다.
- [x] **비밀번호 해시 동시 실행 상한(높음)**: scrypt 한 번에 약 16MiB를 쓰는데 동시 실행 상한이 없어, 한 IP가 로그인 20건을 한꺼번에 보내면 256MiB 컨테이너가 메모리 부족으로 재시작될 수 있음(재시작하면 레이트리밋 기록도 초기화) → 해시·검증 전체에 공용 세마포어(`AUTH_HASH_MAX_CONCURRENCY`, 기본 2)를 두고, 몇 초 안에 차례가 오지 않으면 503 `AUTH_BUSY`
  - 결과: `AppState.auth_hash_permits`(세마포어, `AUTH_HASH_MAX_CONCURRENCY` 기본 2) 안에서만 `hash_password`·`verify_password`(더미 포함) 실행, 5초 안에 차례가 없으면 `503 AUTH_BUSY`.
- [x] **잠금 판정 경쟁(중간)**: 잠금 여부를 해시 전에 따로 읽어, 동시에 보낸 틀린 시도가 모두 "잠기지 않음"으로 통과해 상한(5회)보다 많이 검사되고, 잠긴 뒤에도 같은 묶음의 맞는 시도에 토큰이 발급됨 → 해시 전에 한 문장으로 시도를 먼저 세고(잠긴 행은 갱신되지 않아 `ACCOUNT_LOCKED`), 맞으면 그때 초기화
  - 결과: 로그인에서 해시 전에 `UPDATE … WHERE id = $2 AND (locked_until IS NULL OR locked_until <= now) RETURNING failed_login_attempts`로 시도를 선점(0행이면 `ACCOUNT_LOCKED`), 상한에 닿은 시도에서 잠금 설정, 맞으면 횟수·잠금 초기화. 동시 12건 중 5건만 검사됨을 테스트로 확인. 잠긴 계정 응답 구분(`ACCOUNT_LOCKED`)은 사용자 안내 가치가 있어 유지.
- [x] **운영 설정 범위 검사(중간)**: 운영에서 `RATE_LIMIT_ENABLED=false`, `FORWARDED_ALLOW_IPS`에 `*`·`0.0.0.0/0`·`::/0`, 잠금 횟수·시간과 토큰 유효기간이 0 이하이거나 지나치게 큰 값, 짧은 `PY_AI_WORKER_TOKEN`을 막지 않음 → 기동 시 거부
  - 결과: `validate_production_security`에 레이트리밋 끄기, 모든 주소 신뢰(`forwarded_allow_ips_trusts_everyone`), 잠금 횟수(1~100)·시간(1~1440분)·액세스(1~1440분)·리프레시(1~365일) 유효기간·해시 상한(1~16) 범위 검사 추가. 짧은 워커 토큰은 운영 기동을 막지 않도록 `production_security_warnings` 기동 로그 경고로만 처리.
- [x] **레이트리밋 키(중간~낮음)**: IPv6 주소마다 따로 세어 한 /64 대역이면 사실상 무제한이고, 모든 버킷이 키 1024개를 함께 써서 다른 주소를 많이 쓰면 남의 기록을 밀어낼 수 있음 → IPv6는 /64 단위로 묶고, 버킷마다 키 상한을 따로 둠
  - 결과: `rate_limit_subject`로 IPv6를 /64로 묶고(IPv4 매핑 주소는 IPv4로), `RateLimiter`를 버킷별 맵으로 바꿔 키 상한 1024를 버킷마다 적용.
- [x] **가입 마감 뒤 등록코드 확인(낮음)**: 가입이 마감되어도 등록코드가 맞는지 먼저 알려 줌 → 마감 여부를 먼저 확인
  - 결과: 가입 잠금 안에서 인원 수로 마감을 먼저 확인한 뒤 등록코드를 비교.
- [x] **테스트**: 서버 SQLite·PostgreSQL 통합 테스트
  - 결과: `tests/phase90_auth.rs` 4개, 단위 2개 추가. SQLite·PostgreSQL 16 각각 297개 통과, `fmt`·`clippy -D warnings` 통과.

### Phase 91: 문자열 NUL, 장보기 수정 덮어쓰기·삭제 기록, 초대 참여 오류, 목록·가구 수 상한 (서버)
2026-12-15 서버 가구·초대·장보기·활동 기록 검토에서 확인한 항목입니다.
- [x] **문자열 NUL 문자(중간)**: 문자열에 `\u0000`이 있으면 PostgreSQL이 거부해 `500`과 오류 로그가 남고 SQLite는 그대로 저장함 → 공통 길이 검사에서 NUL을 `422`로 거절
  - 결과: 본문 추출기 `ApiJson`이 본문 전체(배열·객체 키 포함)를, `ApiQuery`가 쿼리 키·값(`%00`)을 한 곳에서 검사해 `422 string_pattern_mismatch`(`loc`에 위치). 공통 길이 검사 3곳(`fields::check_len`·`pyval::check_len`·`items::common::check_len`)과 `QueryMap::string`도 같은 형식으로 거절.
- [x] **장보기 수정 덮어쓰기(중간, PostgreSQL)**: 수정이 잠금 없이 읽은 값으로 모든 열을 다시 써, 동시에 다른 사람이 바꾼 값(구매 체크·메모)을 되돌리고, 카테고리 삭제와 겹치면 삭제된 카테고리 코드를 되살림 → 카테고리 공유 잠금 뒤 행을 잠그고 읽어 계산
  - 결과: `update_shopping_item`이 `lock_categories_shared` → `get_shopping_item_for_update`(`id`·`household_id` 조건 + `for_update_suffix`) 순으로 잡은 뒤 계산. 품목 수정(`update_item`)은 Phase 83부터 카테고리 공유 잠금 뒤 `get_item_for_update`로 읽어 같은 문제가 없어 그대로 둠. 잠금 순서 문서(`household_lock.rs`) 갱신.
- [x] **장보기 삭제 기록(낮음)**: 삭제 전에 활동 기록을 남기고 삭제 행 수를 보지 않아, 동시 삭제나 냉장고로 옮기기와 겹치면 기록이 두 번 또는 사실과 다르게 남음 → 먼저 삭제하고 1행일 때만 기록, 아니면 `404`
  - 결과: `DELETE … WHERE id AND household_id RETURNING id, name`으로 먼저 지우고, 행이 없으면 `404 SHOPPING_ITEM_NOT_FOUND`, 있을 때만 `DELETED` 기록.
- [x] **초대 참여 오류(낮음)**: 잠금 전에 읽은 초대로 판단해, 그 사이 초대가 지워지면 `INVITE_CODE_EXHAUSTED`, 만료는 다시 보지 않음 → 잠금 뒤 다시 읽어 없으면 `404`, 만료 확인
  - 결과: 초대 확인을 `load_valid_invite`로 묶어 가구 잠금 전후 두 번 실행(잠금 뒤 없으면 `404 INVALID_INVITE_CODE`, 만료 `400 INVITE_CODE_EXPIRED`, 횟수 `400 INVITE_CODE_EXHAUSTED`, 다른 가구 코드로 바뀌었으면 `404`).
- [x] **목록·가구 수 상한(낮음)**: 사용자당 가구 수, 가구당 장보기 항목 수에 상한이 없음 → 사용자당 가구 20개, 가구당 장보기 500개를 넘으면 `409`
  - 결과: 가구 생성·초대 참여는 사용자 단위 잠금(`lock_user_households`, 가구 잠금보다 먼저) 뒤 소속 수를 세어 20개면 `409 HOUSEHOLD_LIMIT_REACHED`(참여는 사용 횟수 미차감). 장보기 추가는 카테고리 공유 잠금 → `Shopping` 잠금 뒤 구매 완료 포함 500개면 `409 SHOPPING_LIMIT_REACHED`, AI 추천 부족 재료 일괄 추가도 같은 상한(넘으면 전체 롤백).
- [x] **테스트**: 서버 SQLite·PostgreSQL 통합 테스트
  - 결과: `tests/phase91_hardening.rs` 7개(NUL 여러 엔드포인트·쿼리 `422`, 두 번 삭제 `404`·기록 1개, 수정 시 다른 필드 유지, 동시 수정·카테고리 삭제 대기(PostgreSQL에서 수정 전 코드로는 실패 확인), 잠금 대기 중 초대 삭제 `404`·만료, 가구 20개·장보기 500개 `409`). SQLite·PostgreSQL 16 각각 304개 통과, `fmt`·`clippy -D warnings` 통과.

### Phase 92: 화면 회전 시 입력 유지, 수정 실패 시 시트 유지, 마지막 수량 줄이기 확인, 장보기 수정 범위, 접근성 (Android)
2026-12-15 Android 재고·장보기 화면 검토에서 확인한 항목입니다.
- [x] **화면 회전·프로세스 종료 시 입력 유실(높음)**: 선택한 탭, 열린 품목 상세·수정 시트, 장보기 편집 시트와 입력값이 `remember`라 회전하거나 카메라 앱에 다녀오는 사이 앱이 종료되면 냉장고 탭으로 돌아가고 입력이 사라짐 → `rememberSaveable`로 보존(사진 바이트는 제외)
  - 결과: 선택한 탭(`MainActivity`), 품목 상세·수정 시트 대상 id·`−` 확인 대상 id(`InventoryScreen`), 수정 시트 입력값(`ItemEditSheet`, `rememberSaveable(item.id)`, 새 사진 바이트는 제외), 장보기 바로 추가 입력·편집 시트 열림·편집 대상 id(최신 목록에서 다시 찾음)·편집 입력값과 열 때 값(`listSaver`)을 `rememberSaveable`로 바꿈. 프로세스 종료 뒤 복원 직후 목록이 아직 비어 있으면 시트를 닫지 않고, 한 번 찾은 뒤 사라졌을 때만 닫음(`SheetTargetPresence`). `LocalDate` 상태는 해당 화면에 없어 별도 `Saver`는 쓰지 않음.
- [x] **품목 수정 실패 시 입력 유실(중간)**: 저장을 누르면 결과를 기다리지 않고 시트를 닫아, 실패하면 모든 입력을 다시 해야 하고 연타하면 사진이 두 번 올라감 → 저장 중 표시, 성공했을 때만 닫기
  - 결과: `MainViewModel.updateItem`이 결과 콜백(성공 `null`·실패 문구)을 받고, 수정 시트는 저장 중 버튼을 끄고 `저장하는 중...`을 보여 주며 연타를 무시(사진 중복 업로드 방지). 성공했을 때만 닫고, 실패하면 입력을 그대로 두고 기존 오류 문구를 시트 안과 스낵바에 보여 줌(`ItemEditSaveOutcome`).
- [x] **수량 1에서 `−` 한 번에 다 먹음 처리(중간)**: 확인·되돌리기 없이 품목이 사라지고 통계에 들어감 → 0 이하가 되면 확인 창
  - 결과: 상세 시트 `−`의 결과가 0 이하이면(`QuantityStepDecision.decide`) `모두 먹음으로 처리할까요?` 확인 창(기존 대화상자 형식)을 띄우고 `모두 먹음`을 누르면 `consumeItem`으로 소비 완료. 연타로 최신 수량이 화면 값보다 먼저 줄어 `adjustQuantity`에서 0 이하가 되면 확인 없이 소비하지 않고 `남은 수량이 바뀌었어요. 다시 확인한 뒤 눌러 주세요.`를 보여 줌.
- [x] **장보기 편집(중간~낮음)**: 수량 상한이 없고 0으로 반올림되는 값도 통과, 모든 필드를 보내 다른 사람이 바꾼 값을 되돌림, 이미 지워진 항목 삭제·수정이 오류로 남음 → 품목 수정과 같은 수량 검사·오류 표시, 바뀐 필드만 전송, `404`는 지워진 것으로 보고 목록에서 제거
  - 결과: 편집 시트 수량을 `validateQuantityText`(품목 수정과 같음)로 검사해 칸 아래에 이유 표시. 수정은 열 때 값과 비교해 사용자가 바꾼 필드 중 목록의 최신 값과 다른 것만 보내고 메모는 지웠을 때만 `clear_memo`, 바뀐 것이 없으면 요청하지 않음(`ShoppingItemUpdate`). `deleteShoppingItem`은 `404`를 성공으로 보고 Room에서 지우고, `updateShoppingItem` `404`는 Room에서 지운 뒤 `ShoppingItemGoneException`(`이미 삭제된 항목이에요. 목록에서 지웠어요.`).
- [x] **접근성·작은 표시(낮음)**: 상세 시트 `−`/`+`가 32dp에 이름 없음, 이름 없는 입력칸, 검색어 앞뒤 공백, 장보기 구매 시각에 날짜 없음·큰 수량 지수 표기, 옮기기 시트 장소 선택이 목록 갱신 때 초기화, 서버 날짜 형식 오류 시 목록 실패, 쓰지 않는 카드 코드 → 48dp·이름 부여, 공백 제거, 오늘이 아니면 날짜 표시·수량 형식 통일, 고른 장소가 있으면 유지, 날짜 해석 실패는 기한 없음으로, 미사용 코드 삭제
  - 결과: 상세 시트 `−`/`+`를 `minimumInteractiveComponentSize`(48dp)·`Role.Button`·`이름 1 줄이기/늘리기`로, 검색·바로 추가·먹은 양·남은 양·소비 메모 입력칸에 `contentDescription`, 장보기 행 수정·삭제 버튼 48dp·`이름 수정/삭제`. 검색어 앞뒤 공백 무시(`InventorySearch`), 구매 시각은 KST 오늘이 아니면 `M/d HH:mm`(`ShoppingPurchasedTime`), 장보기 수량은 `ConsumePresets.formatQuantity`(`ShoppingQuantityText`), 옮기기 시트 장소 선택은 고른 장소가 남아 있으면 유지(`MoveLocationSelection`), `CalculateDDayUseCase`가 날짜 해석 실패를 기한 없음으로, 쓰지 않던 `FreshItemCard`·`ActionPillButton` 삭제.
- [x] **테스트**: JVM 단위 테스트, `testDebugUnitTest`·`assembleDebug`
  - 결과: 16개 추가(`Phase92PoliciesTest` 13, `Phase92ShoppingGoneTest` 3(Robolectric + MockWebServer)). 전체 `testDebugUnitTest` 463개 통과, `assembleDebug` 성공. 실기기(회전·활동 유지 안 함, TalkBack) 확인은 미실시.
- 보류: 수정 시트를 열 때 값(`ItemEditFields`)은 복원 시 최신 품목에서 다시 만듦(입력값은 보존), 저장 중 화면이 다시 만들어지면 저장 중 표시는 풀림(결과 문구는 스낵바로 표시)

### Phase 93: 초대 코드 붙여넣기·입력, 구성원에게 방장 전용 동작 숨김, 프로필 시트 저장 결과, 로그인 화면 입력 보존·접근성 (Android)
2026-12-15 Android 로그인·가구·설정 화면 검토에서 확인한 항목입니다.
- [x] **초대 메시지 붙여넣기(높음)**: 공유한 문장 "우리집 냉장고 초대 코드: ABCD1234"를 통째로 붙여넣으면 앞 12자가 들어가 잘못된 코드가 됨 → 붙여넣은 글에서 8자리 코드를 찾아 넣기
  - 결과: `붙여넣기`가 클립보드 글에서 서버 글자(`server/src/security.rs` `INVITE_ALPHABET` = `23456789ABCDEFGHJKMNPQRSTUVWXYZ`, 발급 길이 8)로 된 8자리 코드를 정규식(앞뒤가 영문·숫자가 아님, 대소문자 무시)으로 찾아 넣음(여러 개면 마지막). 못 찾으면 영문·숫자만 남겨 앞 8자(`InviteCodeInput.extractFromPasted`). 키보드 붙여넣기로 8자를 넘는 글이 들어와도 같은 방식(`onFieldChange`).
- [x] **초대 코드 입력(높음~중간)**: 안내 예시처럼 띄어 쓰거나 `-`를 넣으면 잘려 실패, 기본 한글 키보드·자동 수정 → 영문·숫자만 남겨 8자, 대문자·자동 수정 끔·`참여` 키
  - 결과: 직접 입력은 영문·숫자만 남겨 대문자 8자(`normalizeTyped`), 안내 예시 `A7K9M2PQ`(공백 없음). `KeyboardType.Ascii`·`KeyboardCapitalization.Characters`·`autoCorrectEnabled = false`·`ImeAction.Go`(`이동` 키로 참여), 8자를 채웠을 때만 참여 버튼 활성, 0·1·I·L·O가 있으면 `초대 코드에는 0·1·I·L·O가 쓰이지 않아요.` 안내.
- [x] **구성원에게 방장 전용 동작(중간)**: 구성원이 초대 코드 발급·냉장고 이름 변경을 누르면 항상 `403` → 방장이 아니면 숨기거나 읽기 전용과 안내
  - 결과: `HouseholdRolePolicy`(역할을 모르면 구성원). 초대 코드 시트는 구성원에게 발급 버튼 대신 `초대 코드는 방장만 발급할 수 있어요`, 메뉴 행 `방장만 발급`. 프로필 시트 냉장고 이름은 구성원에게 읽기 전용(비활성)·`방장만 변경할 수 있어요` 안내, 저장 때 보내지 않음. (재고 화면의 냉장고 이름 수정 대화상자는 이번 검토 범위 밖이라 그대로)
- [x] **프로필·지역 시트 저장 결과(중간)**: 결과 전에 시트를 닫아 실패하면 입력이 사라지고, 닉네임·이름을 함께 바꾸면 한쪽 안내가 가려짐 → 성공했을 때만 닫고 안내를 합침
  - 결과: 바뀐 값만(`ProfileSaveRequest.plan`) 한 번의 `MainViewModel.updateProfile(nickname, householdName, onResult)`로 닉네임 → 냉장고 이름 순서로 보내고 결과를 한 안내로 합침(`ProfileSaveOutcome.combine`: `닉네임과 냉장고 이름을 변경했습니다.`, 한쪽 실패면 성공 안내 + `냉장고 이름: …`). 저장 중 `저장하는 중...`·버튼 비활성, 모두 성공했을 때만 닫고 실패하면 입력을 둔 채 시트 안에 이유 표시(성공한 쪽은 다시 보내지 않음). `updateHouseholdLocationSettings`도 결과 콜백(성공 `null`·실패 문구)으로 지역 시트를 성공했을 때만 닫음. 쓰지 않게 된 `updateNickname` 제거.
- [x] **로그인·가구 설정 화면 입력 보존(중간)**: 화면 회전·다크 모드 전환·채팅 앱 다녀오기에 아이디·닉네임·등록코드·초대 코드·설정 시트 입력이 사라짐 → `rememberSaveable`(비밀번호 제외)
  - 결과: `AuthOnboardingScreen`의 탭·아이디·닉네임·등록코드·표시 여부·가구 별칭·기본 장소 선택·초대 코드·마지막으로 누른 동작을 `rememberSaveable`로(비밀번호는 `remember` 유지). `FamilyAndSettingsScreen`의 시트 열림 상태 10개, 프로필·지역 시트 입력과 오류 문구를 `rememberSaveable`로(시트를 열 때 지금 값으로 시작, 저장 실패에도 유지).
- [x] **초대 코드 만료·재발급(중간~낮음)**: 앱이 하루 넘게 살아 있으면 만료된 코드를 보여 주고, 발급 버튼 연타로 코드가 여러 개 생김 → 만료 시각·남은 횟수 표시, 만료되면 지우기, 발급 중 막기
  - 결과: 서버 발급 응답(`InviteCodeResponse`)에 `expires_at`·`max_uses`·`used_count`가 있어 `FridgeRepository.createInvite`가 `InviteCodeDto`를 돌려주고 ViewModel은 `InviteCodeInfo`로 보관. 시트에 `M/d HH:mm까지 · N회 사용 가능`(KST) 표시, 화면이 30초마다 현재 시각과 비교해 만료된 코드를 지움(`InviteCodeDisplay.visible`). 발급은 `InFlightFlag`로 진행 중 다시 보내지 않고 버튼 비활성·`발급하는 중...`.
- [x] **작은 항목(낮음)**: 참여 중 표시가 만들기 버튼에 뜸, 비밀번호·등록코드 입력의 완료 키가 제출하지 않음·자동 완성 힌트 없음, 입력칸 이름·작은 버튼·탭 역할, 알림 설정 연속 변경 덮어쓰기·큰 글씨에서 칩 잘림·저장 오류 시 종료 → 버튼별 진행 표시, 완료 키로 제출·자동 완성 종류 지정, 이름·48dp·탭 역할, 설정 갱신을 저장소 안에서 변환·줄바꿈 배치·오류 처리
  - 결과: 진행 표시는 마지막으로 누른 버튼(만들기/참여)에만. 로그인 비밀번호·가입 등록코드 칸의 완료 키로 제출(`KeyboardActions`). 입력칸 `contentDescription`(아이디·비밀번호·닉네임·가족 등록코드·우리집 별칭·초대 코드 8자리), 붙여넣기 버튼 이름, 표시·지우기 아이콘 버튼 28dp 고정 제거(기본 48dp 터치 영역)·`비밀번호 표시`처럼 칸 이름 포함, `로그인`/`가족 등록` 세그먼트 `selectable(role = Role.Tab)`·`selectableGroup`. 알림 설정은 `NotificationPreferences.updateSettings(transform)`이 `edit` 안에서 지금 값을 읽어 변환, `IOException`은 `알림 설정을 저장하지 못했어요. …` 안내(예약 갱신 실패도 안내), 변경마다 띄우던 저장 스낵바 제거, 기준일·시각 칩 `FlowRow`.
- [x] **테스트**: JVM 단위 테스트, `testDebugUnitTest`·`assembleDebug`
  - 결과: 12개 추가(`Phase93PoliciesTest` 11, `NotificationPreferencesTest` +1(Robolectric, 연속 변환 유지)). 전체 `testDebugUnitTest` 475개 통과, `assembleDebug` 성공. 실기기(회전·키보드·클립보드·구성원 계정·TalkBack·큰 글씨) 확인은 미실시.
- 보류: 자동 완성 종류(`semantics { contentType = ContentType.Username/Password/NewPassword }`)는 현재 Compose UI 1.7.5(BOM 2024.10.01)에서 internal이라 지정하지 못함(Compose UI 1.8 이상으로 올릴 때 적용). 초대 코드 남은 횟수는 발급 시점 값(다른 사람이 참여해도 바로 줄지 않음).

### Phase 94: 메뉴 추천 입력 보존, 무료 AI 초기화 시각, AI 가져오기 대기열 보존, 진행 중 추천 기억, 늦은 목록 덮어쓰기 (Android)
2026-12-15 Android AI 메뉴 추천·AI 품목 가져오기 화면 검토에서 확인한 항목입니다.
- [x] **메뉴 추천 입력 유실(중간~높음)**: 인원·조리 시간·원하는 스타일·고른 재료가 `remember`이고 탭을 바꾸면 화면 상태가 버려져, 냉장고 탭에 다녀오거나 회전하면 기본값으로 돌아감 → 탭별 저장 상태 보존과 `rememberSaveable`
  - 결과: `MainActivity`가 탭 내용을 `rememberSaveableStateHolder().SaveableStateProvider(tab)`으로 감싸 탭마다 저장 상태를 따로 보관(다른 탭에 다녀와도 각 탭의 `rememberSaveable` 값 유지, Phase 92의 재고·장보기 시트·입력도 탭 이동 뒤 그대로 열려 있음). `TodayMenuScreen`의 인원·조리 시간·원하는 스타일·지역·임박 재료 우선·냉장고 재료만·GPS 사용·좌표·조건 시트·재료 선택 시트 열림을 `rememberSaveable`로, 고른 재료 id는 `rememberSaveable(household?.id)`+`SelectedIdsSaver`(`LongArray`), 고른 추천 칩도 가구별(`rememberSaveable(household?.id)`), 지역은 기존처럼 가구 지역이 바뀌면 다시 채움.
- [x] **무료 AI 초기화 시각 누락(중간~낮음)**: "사용 가능한 무료 AI가 없어요 · " 뒤에 시각이 빠짐 → 초기화 시각 표시
  - 결과: `NoFreeAiNotice.text(...)`가 `사용 가능한 무료 AI가 없어요 · 오늘 오후 3:00 초기화`처럼 시각을 붙이고, 시각을 모르면 `사용 가능한 무료 AI가 없어요.`.
- [x] **AI 가져오기 대기열·입력 유실(중간)**: 사진을 찍으러 나간 사이 앱이 종료되면 붙여넣은 답변과 남은 품목이 사라짐 → 답변 글·대기열·입력값을 저장 상태에 보존(사진 바이트 제외)
  - 결과: `MainViewModel`이 `SavedStateHandle`을 받아 `AddItemDraftSaved.attach`로 등록 초안을 저장 시점에만 JSON(kotlinx serialization)으로 넘기고 생성 때 되살림. 기본 장소·이름·장소·카테고리·수량·단위(바꿨는지 포함)·기한 유형·고른 기한 날짜·메모·추가 묶음·붙여 넣은 답변·안내 문구·대기열·가져온 직후 값(`이 품목 건너뛰기` 확인 기준)을 저장하고 사진 바이트·제출 중·오류 문구는 제외. 100KB를 넘으면 답변 글·대기열을 빼고, 그래도 넘으면 저장하지 않음.
- [x] **진행 중 추천 기억(낮음~중간)**: 추천 확인 중 앱이 종료되면 다시 켰을 때 새 요청을 보내 하루 횟수를 하나 더 쓰거나 한도 오류 → 진행 중인 추천 번호를 설정 저장소에 기억했다가 이어서 확인, 로그아웃 때 삭제
  - 결과: `AiMenuPreferences`(손상 처리기 있는 DataStore)에 가구 id·추천 id·기억한 시각을 저장하고, 기억이 바뀔 때마다 반영(성공·실패로 끝나면 지움). 앱을 다시 켜면 되살려 `다시 시도`가 이어서 확인하게 하고, 지금 고른 가구와 같으면 바로 이어서 확인(`resumeOnly` — 기억한 추천이 실패·삭제로 끝났으면 새로 요청하지 않고 목록만 다시 받음). 24시간 지난 기억은 버리고(`PendingMenuRestorePolicy`), 로그아웃·세션 만료 정리에서 지움.
- [x] **늦은 목록 덮어쓰기(낮음)**: 완료 전에 시작한 목록 새로고침이 늦게 오면 방금 끝난 추천이 사라짐 → 더 새 완료 결과를 유지
  - 결과: `MenuListFreshness`가 성공 완료마다 번호를 올리고, 목록 새로고침(`refreshMenuRecommendations`·전체 새로고침)은 시작 때 번호를 받아 두었다가 그 뒤에 성공한 추천이 응답에 없으면 지금 목록에서 앞에 남김. 가구 전환·로그아웃 때 기록을 비움.
- [x] **접근성·링크(낮음)**: 부족 재료 체크박스·스위치 이름, 작은 버튼, 이름 없는 가져오기 입력칸, 열 앱이 없을 때 아무 반응 없음 → 이름·48dp·라벨, 안내 문구
  - 결과: 부족 재료 체크박스 이름 `{재료} 장보기 선택`, `임박 재료 우선 활용` 행 전체를 `toggleable(Role.Switch)`로 묶고 스위치는 `onCheckedChange = null`, 고른 재료 칩 해제 버튼(24dp)·사용량 버튼(36dp)·레시피 링크 행을 `minimumInteractiveComponentSize`(48dp), 가져오기 입력칸 라벨 `AI 답변`. 레시피·영상 링크를 열 앱이 없으면 `링크를 열 수 있는 앱이 없어요`(영상 창은 닫지 않음).
- [x] **테스트**: JVM 단위 테스트, `testDebugUnitTest`·`assembleDebug`
  - 결과: 10개 추가(`Phase94PoliciesTest` 8, `Phase94SavedStateTest` 2(Robolectric: `SavedStateHandle` 저장·복원, DataStore 기억 저장·삭제)). 전체 `testDebugUnitTest` 473개 통과, `assembleDebug` 성공. 실기기(탭 이동·회전·활동 유지 안 함, TalkBack) 확인은 미실시.
- 보류: 진행 중 추천을 다시 켰을 때 이어서 확인하다 연결이 끊기면 기존 `다시 시도`와 같은 오류 안내가 뜸(새 요청은 보내지 않음), 사진 바이트는 저장하지 않아 프로세스 종료 뒤 다시 찍어야 함

### Phase 95: APK 배포 동시 실행, 재실행 순서, 최신 파일 이름, 버전 값 검사 (배포 워크플로·서버)
2026-12-15 APK 배포·앱 내 업데이트 경로 검토에서 확인한 항목 중 배포 워크플로와 서버 쪽입니다.
- 보류: 앱 내 업데이터는 `REQUEST_INSTALL_PACKAGES` 없이는 설치할 수 없음(Play 정책으로 제거됨). 사이드로드용 빌드 변형과 서명 키(Play 앱 서명 사용 여부) 결정이 필요. `OCI_SSH_KNOWN_HOSTS` 미설정 시 실패로 바꾸는 것은 현재 Secret 설정을 확인할 수 없어 보류.
- [x] **배포 동시 실행(중간)**: 연달아 push하거나 같은 커밋에 태그를 붙이면 두 배포가 동시에 돌아, 늦게 끝난 이전 빌드가 `latest.json`을 덮어써 새 버전 알림이 사라질 수 있음 → 워크플로 동시 실행 그룹(취소 없이 차례로), VM에서 기존보다 낮은 versionCode면 최신 정보를 바꾸지 않음
  - 결과: `deploy-android-apk.yml`에 `concurrency: android-apk-deploy`(`cancel-in-progress: false`), VM 스크립트가 기존 `latest.json`의 versionCode가 더 높으면 `UPDATE_LATEST=false`로 바꿔 최신 정보·고정 이름 파일을 그대로 둠.
- [x] **실패한 배포 재실행(중간~낮음)**: Google Play 업로드가 VM 배포보다 먼저라, VM 단계에서 실패한 뒤 재실행하면 같은 versionCode로 Play가 거절해 VM 배포에 닿지 못함 → VM 배포를 먼저
  - 결과: Play 설정 확인·AAB 업로드 단계를 VM 배포 뒤로 옮김.
- [x] **최신 정보가 덮어써지는 파일을 가리킴(낮음~중간)**: `latest.json`이 매번 덮어쓰는 `fridge-manager-latest.apk`를 가리켜, 정보를 받은 뒤 새 배포가 끝나면 해시가 맞지 않아 재시도도 계속 실패 → 버전별 파일 이름을 가리킴(최근 5개 보관), 고정 이름 파일은 웹 내려받기용으로 유지
  - 결과: `latestFileName`을 버전별 `${APK_NAME}`으로, 웹 페이지 기본 버튼은 고정 이름 파일 유지. 5개 보관 정리에서 `latest.json`이 가리키는 파일은 제외(`set -o pipefail`에서 `grep` 빈 결과로 멈추지 않게 처리).
- [x] **버전 값 검사(낮음)**: `latest.json`의 versionCode가 0·음수·지나치게 큰 값이어도 그대로 내보내 앱이 `/health`를 해석하지 못할 수 있음, 직접 실행 때 넣는 versionName에 줄바꿈·따옴표가 들어가면 환경 변수·JSON·HTML이 깨짐 → versionCode 1~2,100,000,000만 인정, versionName 형식 검사
  - 결과: 서버 `load_latest_android_release_meta`가 불린·1~2,100,000,000 밖 versionCode를 거부(`/health`·`/releases` 모두 최신 정보 없음). 워크플로 `version_name` 입력을 `^[0-9A-Za-z.+-]{1,32}$`로 제한.
- [x] **테스트**: 서버 SQLite·PostgreSQL 통합 테스트, 워크플로 YAML 검사
  - 결과: `tests/health.rs`에 versionCode `0`·`-3`·`3000000000`·`true` 거부 확인 추가. 워크플로 YAML 파싱·셸 조각(`grep`/`sed` 추출, 빈 결과 파이프) 로컬 확인. 서버 SQLite·PostgreSQL 16 각각 304개 통과, `fmt`·`clippy -D warnings` 통과.

### Phase 96: 앱 내 업데이트 내려받기 취소, 최소 버전보다 낮은 최신 버전, 받은 APK 버전 확인 (Android)
2026-12-15 APK 배포·앱 내 업데이트 경로 검토에서 확인한 항목 중 앱 쪽입니다.
- [x] **최소 버전보다 낮은 최신 버전(낮음~중간)**: 운영자가 최소 버전을 배포된 최신 버전보다 높게 잡으면 강제 업데이트가 같은 APK를 계속 내려받게 함 → 그 경우 내려받기 주소를 주지 않고 안내만, 받은 APK의 versionCode가 기대값과 같고 현재보다 높은지 확인
  - 결과: `AppUpdateOfferPolicy`(`Phase96Policies.kt`)가 강제 업데이트인데 최신 버전이 없거나 최소 버전보다 낮으면 `준비 중`으로 판단. `FridgeRepository.checkAppUpdate`는 그 경우(그리고 최신 버전이 현재보다 높지 않을 때) 내려받기 주소·해시를 넘기지 않고 `AppUpdateInfo.isPreparing`을 켬. 사이드로드 빌드의 강제 업데이트 창은 `필요한 새 버전을 준비하고 있어요. 잠시 뒤 다시 확인하거나, 계속되면 관리자에게 문의해 주세요.`와 `다시 확인` 버튼(정보 다시 받기, 닫기 없음 — 사용은 계속 막음)을 보여 줌. 검증기(`AndroidApkArchiveVerifier`)가 받은 APK의 `longVersionCode`를 돌려주고, `ApkVersionCheck`가 안내된 versionCode(정보에 있으면)와 같고 현재 `BuildConfig.VERSION_CODE`보다 높은지 확인해 아니면 파일을 지우고 사유를 보여 줌.
- [x] **내려받기 취소(낮음~중간)**: 화면 회전 등으로 작업이 취소돼도 내려받기가 계속되고 그동안 누른 버튼이 무시됨 → 업데이트 관리자 범위에서 실행, 반복 중 취소 확인·요청 취소
  - 결과: `InAppApkUpdater.startDownload`가 업데이트 관리자(싱글턴)가 가진 `CoroutineScope(SupervisorJob() + Dispatchers.IO)`에서 내려받기를 실행해 회전·재구성에도 이어지고, 화면은 `state`(StateFlow)만 구독(`MainActivity`의 `rememberCoroutineScope` 제거). 반복마다 `ensureActive()`, 작업이 취소되면 감시 코루틴이 진행 중인 OkHttp 요청을 `call.cancel()`로 끊어 막힌 읽기도 풀고, 받던 파일을 지운 뒤 `Idle`, `downloadInProgress`는 `finally`에서 해제(`cancelDownload()`). Phase 77의 401 갱신 재시도·중복 요청 무시·시작 때 남은 APK 정리 유지. 실패 뒤 `다시 시도`는 업데이트 정보를 다시 받아(`recheckAppUpdate`, 연결 실패면 창은 그대로 두고 안내만) 새 주소·해시·버전으로 내려받음.
- [x] **테스트**: JVM 단위 테스트, `testDebugUnitTest`·`assembleDebug`
  - 결과: 9개 추가(`Phase96PoliciesTest` 5, `Phase96DownloadTest` 4(MockWebServer: 버전 불일치·현재보다 높지 않음 거부와 파일 삭제, 관리자 범위 실행·중복 시작 무시, 천천히 오는 본문 내려받기 취소 시 요청이 바로 끊기고 받던 파일 삭제·다시 시작 가능)). 기존 `InAppApkUpdaterTest` 가짜 검증기를 versionCode 반환으로 맞춤. 전체 `testDebugUnitTest` 494개 통과, `assembleDebug` 성공. 실기기(회전 중 내려받기, 준비 중 안내) 확인은 미실시.
- 보류: 준비 중 안내는 사이드로드 빌드에서만 보여 주고 Play 빌드는 기존처럼 `Google Play로 이동`(Play 트랙 버전은 `latest.json`과 다를 수 있음). 화면에서 내려받기를 직접 멈추는 버튼은 새 UI라 추가하지 않음(`cancelDownload()`만 제공). `REQUEST_INSTALL_PACKAGES` 미포함은 Phase 95 보류 그대로.

### Phase 97: APK 응답 압축 제외, 프록시 시간 제한, 정리 작업 분리·패닉 격리, 종료 유예, 마이그레이션 잠금 (서버·배포 설정)
2026-12-15 서버 기동·미들웨어·DB·백그라운드 작업·배포 설정 검토에서 확인한 항목입니다.
- [x] **APK 응답 압축(중간)**: APK 내려받기도 gzip 압축을 거쳐, 이미 압축된 수십 MB 파일에 작은 VM CPU를 쓰고 `Content-Length`가 빠짐 → APK 형식은 압축 제외
  - 결과: 압축 조건에 `NotForContentType(application/vnd.android.package-archive)` 추가. 4KB APK는 `Content-Encoding` 없이 `Content-Length` 유지, JSON 목록은 계속 gzip임을 테스트로 확인.
- [x] **프록시 시간 제한(중간)**: Caddy에 요청 본문·헤더 읽기 시간 제한이 없어 느린 클라이언트가 연결과 버퍼를 오래 잡을 수 있음 → 헤더 10초·본문 30초·유휴 2분, 응답 헤더 대기 300초(동기 메뉴 추천 고려)
  - 결과: `Caddyfile` 전역 `servers { timeouts { read_header 10s; read_body 30s; idle 2m } }`, `reverse_proxy` `transport http { response_header_timeout 300s }`. Caddy 2.8.4 `caddy validate` 통과. Caddyfile은 파일 하나를 바인드 마운트해 git 갱신이 떠 있는 Caddy에 반영되지 않으므로, `deploy-server.yml`이 정상 기동 확인 뒤 이번 배포에서 Caddyfile이 바뀌었을 때만 `docker compose restart caddy`(실패는 경고).
- [x] **정리 작업이 사진 정리 설정에 묶임(중간~낮음)**: `MEDIA_CLEANUP_ENABLED=false`면 만료 토큰·초대·진단·AI 사용 기록 정리와 멈춘 추천 작업 정리까지 멈춤, 보관 일수 0 이하면 소비한 품목 사진을 바로 지움, 한 번의 패닉으로 정리 반복이 영구히 멈춤 → 반복은 항상 돌리고 사진 단계만 설정 확인, 보관 일수 최소 1일, 회차마다 별도 작업으로 실행해 패닉 기록 후 계속
  - 결과: `spawn_periodic_cleanup`은 운영이면 항상 실행, `run_cleanup_once`에서 사진 두 단계만 `MEDIA_CLEANUP_ENABLED` 확인, `media_retention_days`(최소 1일), 회차를 `tokio::spawn`으로 돌려 `JoinError`(패닉) 기록 후 다음 회차 계속.
- [x] **종료 유예(중간~낮음)**: Docker가 종료 신호 10초 뒤 강제 종료해 진행 중 요청이 끊기고 사진 파일이 남을 수 있음 → `stop_grace_period: 30s`, 서버는 신호 뒤 최대 25초까지만 기다림
  - 결과: `compose.prod.yml` api `stop_grace_period: 30s`, `main.rs`는 종료 신호 뒤 `SHUTDOWN_GRACE`(25초)가 지나면 남은 요청을 끊고 DB 연결을 닫음.
- [x] **마이그레이션 잠금(낮음)**: 백업 등이 테이블을 잡고 있으면 `ALTER TABLE`이 끝없이 기다리고, `migrate` 명령과 서버 기동이 동시에 돌면 버전 갱신이 0행이어도 모름 → PostgreSQL에서 마이그레이션 전체에 advisory lock, 회차마다 `lock_timeout` 10초(기존 5회 재시도), 버전 갱신 1행 확인
  - 결과: PostgreSQL에서 회차마다 `pg_advisory_xact_lock`·`SET LOCAL lock_timeout = '10s'`, 잠금 뒤 `alembic_version`을 다시 읽어 바뀌었으면 실패(기동 재시도에서 이어서 적용), 버전 `UPDATE`가 1행이 아니면 실패. 문장 분리기(`;` 기준)는 현재 파일에 문제없어 그대로 둠.
- [x] **테스트**: 서버 SQLite·PostgreSQL 통합 테스트, Compose·Caddy 설정 검사
  - 결과: `tests/phase97_runtime.rs` 1개, `jobs.rs` 단위 1개 추가. 서버 SQLite·PostgreSQL 16 각각 306개 통과, `fmt`·`clippy -D warnings` 통과.

### Phase 98: 오늘 변경분 회귀 검토 보완 (서버·배포·Android)
2026-12-15 Phase 89–97 변경분 회귀 검토에서 확인한 항목입니다.
- [x] **해시 차례를 못 얻은 로그인도 실패로 셈(중간)**: Phase 90에서 시도를 해시 차례보다 먼저 세어, `503 AUTH_BUSY`로 끝난 맞는 비밀번호 로그인도 실패 횟수에 들어가 몰린 요청만으로 계정이 잠길 수 있음 → 해시 차례를 먼저 얻고 시도를 센 뒤 그 차례로 검증
  - 결과: `acquire_hash_permit`로 차례를 먼저 얻은 뒤 시도를 세고 같은 차례(`hash_with_permit`)로 검증. 차례를 못 얻은 실제 계정 로그인 6회 뒤에도 실패 횟수 0임을 `phase90_auth.rs`에 추가 확인.
- [x] **versionName의 `+`(중간)**: Phase 95에서 `latestFileName`이 버전별 파일 이름이 되었는데, 워크플로는 `+`를 허용하고 태그 이름은 검사하지 않아 서버 파일 이름 검사에 걸려 최신 버전 정보가 사라질 수 있음 → 워크플로 `+` 제외, 태그에서 만든 이름도 같은 검사
  - 결과: 직접 입력 검사를 없애고 최종 `VERSION_NAME`(입력·태그·기본값 모두)을 `^[0-9A-Za-z][0-9A-Za-z._-]{0,31}$`로 검사(서버 APK 파일 이름 규칙과 같은 글자). `0.1.150`·`1.0-rc.1` 허용, `1.2.0+hotfix`·공백 거부 확인.
- [x] **프로세스 종료 뒤 메뉴 추천 선택 유실(낮음~중간)**: 고른 재료·추천·지역 입력의 저장 키가 처음에 비어 있는 가구 번호라, 복원 직후 가구가 정해지면 초기화됨 → 가구 번호와 값을 함께 저장하고 가구가 다르면 무시
  - 결과: 고른 재료·고른 추천·지역 입력을 저장한 가구 번호와 함께 키 없이 하나의 상태로 저장(`TodayMenuHouseholdInputs.reconcile`). 복원 직후 가구를 아직 모르면 값을 그대로 두고, 저장한 가구와 다를 때만 기본값으로 되돌리며, 지역은 직접 고치지 않았을 때만 가구 지역을 따름.
- [x] **복원된 시트 대상이 끝내 없을 때(낮음)**: 프로세스 종료 중 지워진 품목·장보기 항목이면 숨은 시트 상태가 계속 남음 → 첫 목록 불러오기가 끝났는데 없으면 지움
  - 결과: 뷰모델이 로컬 DB에서 읽은 목록을 가구 번호와 함께 둬(`HouseholdListSnapshot`) 첫 목록 불러오기 완료를 판단하고, 복원된 품목 상세·수정 시트와 장보기 편집 대상이 그 목록에 없으면 지움(`RestoredSheetTarget`).
- [x] **테스트**: 서버 SQLite·PostgreSQL 통합 테스트, JVM 단위 테스트
  - 결과: 서버 SQLite·PostgreSQL 16 각각 306개 통과(`phase90_auth.rs` 확인 추가), Android `Phase98PoliciesTest` 9개·`Phase98SavedStateTest` 1개 추가로 `testDebugUnitTest` 504개 통과·`assembleDebug` 통과.

### Phase 99: API 명세·환경 변수 예시를 코드와 맞춤 (문서)
2026-12-15 API 명세·기능 문서·환경 변수 문서를 서버 코드·Android 클라이언트와 대조한 결과입니다. 클라이언트와 서버 계약 불일치는 없었습니다.
- [x] **잘못된 값**: API 명세의 메뉴 추천 하루 횟수가 1회로 적혀 있음(기본 3회) → 코드 기준으로 수정
  - 결과: 2.8절을 `AI_MENU_DAILY_LIMIT_PER_HOUSEHOLD`회(기본 3회, `0`이면 무제한, KST 자정 초기화)로 고침. 지난 변경 이력의 1회 기록은 그대로 둠.
- [x] **빠진 오류 코드**: 서버가 돌려주지만 명세에 없는 코드(`AUTH_BUSY`, `INVALID_NICKNAME`, `INVALID_PASSWORD`, `INVALID_REFRESH_TOKEN`, `USER_NOT_FOUND`, 장소·카테고리 이동 대상 오류, `INVALID_CATEGORY`, AI 오류 코드, `RELEASE_NOT_FOUND`, `EMPTY_DIAGNOSTIC_REPORT`, 의견 오류) → 명세 표에 추가
  - 결과: 1절에 인증 공통 오류(`401 UNAUTHORIZED`·`TOKEN_EXPIRED`·`INVALID_TOKEN`·`USER_NOT_FOUND`), 가입 `400 INVALID_NICKNAME`·`400 INVALID_PASSWORD`·`503 AUTH_BUSY`, 로그인 `503 AUTH_BUSY`, 갱신 `401 INVALID_REFRESH_TOKEN`·`404 USER_NOT_FOUND`(갱신에서는 `404`), 장소 `404 PARENT_LOCATION_NOT_FOUND`·`400 LOCATION_CYCLE_DETECTED`·`400 MOVE_TARGET_REQUIRED`·`400 INVALID_MOVE_TARGET`, 카테고리 `404 CATEGORY_NOT_FOUND`·`400 INVALID_MOVE_TARGET`, 품목·장보기 등록·수정 `400 INVALID_CATEGORY`, `404 RELEASE_NOT_FOUND`, `400 EMPTY_DIAGNOSTIC_REPORT`, `400 INVALID_FEEDBACK`·`404 FEEDBACK_NOT_FOUND` 추가. AI 오류(`503 AI_NOT_CONFIGURED`, `502 AI_AUTH_ERROR`·`AI_MODEL_ERROR`·`AI_RECURSION_LIMIT`·`AI_RECOMMENDATION_FAILED`, `429 AI_RATE_LIMITED`)는 동기 모드 POST 응답 HTTP 상태와 비동기 모드 폴링 `error_code`로 나눠 표로 정리(모두 일일 한도 미차감).
- [x] **덜 적힌 내용**: 로그아웃 요청 본문·`403`, 최신 버전 응답의 `min_android_version_code`, 진단 본문은 거절이 아니라 32,768자로 자름, 냉장고로 옮기기의 `location_id` 필수, 사진 조회 호환 경로 → 명세 보완
  - 결과: 로그아웃 본문 `{"refresh_token"}` 필수·없는 토큰도 `200`·남의 토큰 `403 FORBIDDEN`, 최신 버전 응답 `min_android_version_code`(정보 없으면 나머지 `null`), 진단 `payload_text` 1~65,536자(넘으면 `422`)·마스킹 뒤 32,768자 넘으면 잘라 저장, 냉장고로 옮기기는 합치는 항목도 `location_id` 필수(`422`, 값은 검사 안 함), 장소 목록 `format` 기본 `tree` 반영. `GET /media/upload/{key}`는 `upload/`까지 키로 봐 키 형식에 맞지 않으므로 실제로는 항상 `400 INVALID_MEDIA_KEY`임을 적음.
- [x] **환경 변수 예시 누락**: `.env.example`이 "전체 목록"이라면서 설정 키 20개가 빠짐 → 기본값과 함께 주석으로 추가
  - 결과: 20개를 `# KEY=기본값` 주석으로 추가(점검·앱 버전·릴리즈, 사진 저장소 새 묶음, 그 밖은 DB·JWT·Rate Limiting·인박스 묶음). 사진 상한은 바이트(`512000`·`102400`). `DB_ECHO`·`ORACLE_WALLET_*`·`APK_DOWNLOAD_PATH`는 읽기만 하고 쓰지 않는 호환용임을 적음. 주석이라 파일을 복사한 설정의 동작은 그대로. 백엔드 가이드 4절 표는 새로 쓰거나 의미가 바뀐 항목만 다루므로 그대로 둠.
- [x] **검증**: 문서 대조, 서버 설정 기본값 테스트
  - 결과: 명세에 더한 값을 모두 서버 코드에서 확인. `config.rs`의 설정 키가 모두 `.env.example`에 있음(주석 포함)을 스크립트로 대조. `.env.example`을 읽는 테스트는 없고 활성 줄은 바뀌지 않아 서버 빌드·테스트는 돌리지 않음.

### Phase 100: 유통기한 알림 예약 복구, 로그아웃 시 알림·작업 정리, 알림 눌러 열기 (Android)
2026-12-15 Android 백그라운드 작업·알림·오프라인 대기열 검토에서 확인한 항목입니다.
- [x] **알림 예약이 한 번 끊기면 복구되지 않음(중간)**: 매일 알림은 작업이 다음 날 작업을 스스로 예약하는데, 앱 시작 때 다시 맞추지 않아 한 번 실패하거나 작업 기록이 지워지면 설정을 바꾸거나 다시 로그인할 때까지 알림이 멈춤 → 로그인·가구가 있으면 앱 시작 때 예약 확인(이미 멱등), 작업 끝부분 오류도 잡아 다음 예약 유지
  - 결과: `MainViewModel` 시작 때 한 번 토큰·가구가 있으면 `ensureNotificationScheduleSynced`(같은 시각·대기 중이면 `KEEP`). 워커는 설정 읽기·끝부분 다음 예약 오류를 로그만 남기고 `Result.success()`, 끝에서 설정을 못 읽으면 처음 읽은 설정 → 기본 09:00으로 다음 예약(`Phase100Policies.nextRunAfterWork`).
- [x] **로그아웃 뒤 이전 계정 알림·작업(낮음~중간)**: 로그아웃해도 알림창에 이전 가구 품목 알림이 남고, 저장소를 비운 뒤에 작업을 취소해 그 사이 끝난 동기화가 이전 품목을 다시 쓸 수 있으며, 작업만 살아 있는 상태에서 세션이 만료되면 작업이 매일 헛돌기만 함 → 로그아웃 때 알림 지우기, 작업 취소를 저장소 비우기보다 먼저, 작업은 토큰이 없으면 예약 취소 후 종료
  - 결과: `clearSession`에서 작업 취소를 `repository.logout()`·세션 만료 정리보다 먼저(실패해도 로그아웃 진행), `NotificationHelper.cancelExpirySummary()`로 요약 알림 삭제(가구 전환 때도). 워커는 `tokenStorage.hasAccessToken()`이 `false`면(일시 오류는 로그인으로 봄) 동기화 없이 예약을 취소하고 성공 반환.
- [x] **알림 눌러 열기(낮음~중간)**: 앱이 열려 있을 때 알림을 누르면 화면을 없애고 다시 만들어 입력 중이던 시트 등이 사라짐 → 기존 화면을 재사용하고 새 인텐트로 임박 목록 열기
  - 결과: 알림 Intent에 `FLAG_ACTIVITY_SINGLE_TOP` 추가, `MainActivity.onNewIntent`에서 `setIntent` 후 같은 `ExpiryNotificationLaunch` 판단으로 요청 번호를 올려 냉장고 탭·`임박` 필터를 다시 엶(extra는 처리 후 지워 회전 시 다시 처리 안 함). 새 화면 없음.
- [x] **예약 시각 내림(낮음)**: 분 단위로 내려 설정 시각보다 최대 1분 일찍 돌아 같은 날 한 번 더 실행됨 → 올림
  - 결과: `ExpiryAlertSchedule.initialDelayMinutes`가 남은 시간을 분 단위로 올림(`Phase100Policies.ceilMinutes`, 최소 1분 유지).
- [x] **테스트**: JVM 단위 테스트, `testDebugUnitTest`·`assembleDebug`
  - 결과: `Phase100PoliciesTest` 9개, `Phase100ExpiryWorkerTest` 4개(Robolectric·WorkManager 테스트 도구) 추가, 전체 `testDebugUnitTest` 517개 통과, `assembleDebug` 성공. 실기기 확인은 미실시.

### Phase 101: 보류 소품목 정리 — 재고 화면 이름 변경 권한, 카테고리 순서 변경 중 버튼, 진단 힌트 원문 (Android)
2026-12-15 Phase 88·89·93에서 보류한 작은 항목입니다.
- [x] **재고 화면 냉장고 이름 변경(낮음~중간)**: Phase 93에서 설정 화면은 방장만 바꾸게 했지만 재고 화면의 이름 변경 창은 구성원에게도 열려 항상 `403` → 같은 권한 규칙 적용
  - 결과: 재고 화면 상단 가구 메뉴의 `냉장고 이름 수정`을 Phase 93 규칙(`HouseholdRolePolicy.canRenameHousehold`, 역할을 모르면 구성원)으로 구성원에게 비활성·`방장만 변경할 수 있어요` 안내로 표시하고 이름 변경 창을 열지 않음. 창이 열린 채 역할이 바뀌면(방장 위임·가구 전환) 닫음. 역할은 이미 받는 가구 목록(`HouseholdInfo.role`)에서 찾음(`InventoryHouseholdRename`).
- [x] **카테고리 순서 변경 중 버튼(낮음)**: 카테고리 관리 시트의 위·아래 버튼이 진행 중에도 눌림(뷰모델이 무시하지만 눌린 것처럼 보임) → 진행 중 비활성화
  - 결과: 카테고리 관리 시트에 뷰모델의 순서 바꾸기 진행 표시(`isReordering`, Phase 88 장소와 공용 `InFlightFlag`)를 넘겨 진행 중 위·아래 버튼 비활성(`ReorderButtons`).
- [x] **진단 힌트 원문(낮음)**: AI 메뉴·동기화 실패 진단 기록에 예외 원문(호스트·IP 포함 가능)을 그대로 남김 → Phase 89 진단 요약 규칙(앱 예외는 원문, 그 외는 종류만·호스트 가림) 적용
  - 결과: `DiagnosticSummaries.exceptionHint` 추가 — 앱 예외(`UserFacingException`)는 원문(200자), 그 밖은 `예외 종류: 호스트·IP 가린 원문`(원문 없으면 종류만). AI 메뉴 추천 실패·핵심 동기화 시간 초과·단계별 동기화 시간 초과 기록과 시작 연결 확인(`LaunchConnectionClassifier`) 진단에 적용.
- [x] **테스트**: JVM 단위 테스트, `testDebugUnitTest`·`assembleDebug`
  - 결과: `Phase101PoliciesTest` 3개·`Phase101DiagnosticHintTest` 4개 추가(전체 524개 통과), `assembleDebug` 성공.

### Phase 102: 장보기 체크 404·오래 거절되는 보내기 대기, 끝난 품목 캐시, 다른 가구 대기 체크, 체크 연타 순서 (Android)
2026-12-15 Android 로컬 DB·오프라인 동기화 검토 결과입니다. Room 버전·이전 규칙·트랜잭션·가구 분리는 문제 없음.
- [x] **이미 지워진 품목 체크(중간)**: 다른 구성원이 지운 장보기 품목을 체크하면 서버 404에 행이 되살아나고 `구매 상태 변경 실패`만 보임 → 404·410이면 로컬 행 삭제 후 `ShoppingItemGoneException`(Phase 92 수정·삭제와 같은 규칙)
  - 결과: `setShoppingItemPurchased`가 `HttpException`이고 `ShoppingItemGone.isGone`(Phase 92, `404`)이면 이전 행을 되살리지 않고 `shoppingSyncGuard.write` 안에서 행을 지운 뒤 `ShoppingItemGoneException`을 던짐(대기 체크도 함께 사라짐). 화면은 수정 경로와 같은 `readableError`로 `이미 삭제된 항목이에요. 목록에서 지웠어요.`를 보여 줌. 그 밖의 HTTP 거절은 지금처럼 체크를 되돌리고 오류를 던짐. 서버는 장보기 품목에 `410`을 주지 않아 Phase 92 판정(`404`)을 그대로 씀.
- [x] **계속 거절되는 대기 체크(중간)**: 보내기 대기 중인 체크 하나가 서버에서 계속 5xx 등으로 거절되면 장보기 새로고침과 구매 완료 비우기가 매번 실패 → 새로고침은 네트워크 오류(`IOException`)일 때만 멈추고, 그 밖의 거절은 대기 체크를 남긴 채 나머지 품목 보내기와 목록 받기를 계속
  - 결과: 대기 체크 전송 실패 처리를 `PendingPurchaseFlushPolicy`로 분리 — `IOException`은 멈추고 던짐(새로고침도 멈춤), `404`는 행 삭제, `400`·`403`·`409`·`422`는 대기 해제, 그 밖(5xx·`401`·`429`·응답 해석 실패)은 대기를 남기고 다음 품목으로 넘어감. `getShoppingItems`는 연결 문제일 때만 멈추고 그 밖에는 목록을 받으며(대기 체크는 목록 교체 뒤에도 유지), `clearPurchasedShoppingItems`는 Phase 82 규칙대로 남은 대기 체크가 있으면 `PendingShoppingPurchasesException`으로 비우지 않음. 로그아웃 전 전송은 같은 함수를 쓰고 남은 건수로 판단하므로 그대로 맞음.
- [x] **끝난 품목 캐시 누적(낮음)**: 소비·폐기 응답(`CONSUMED`·`DISCARDED`)을 로컬 품목 표에 저장해 로그아웃까지 쌓임 → ACTIVE가 아니면 로컬 행 삭제
  - 결과: `upsertItem`이 응답 상태가 `ACTIVE`가 아니면(`ItemCachePolicy.keepInCache`) 저장하지 않고 `ItemDao.deleteItem`(가구·품목 id 조건, 스키마 변경 없음)으로 기기 행을 지움. 품목·묶음 소비·폐기·개봉·수정 응답 모두 같은 경로.
- [x] **다른 가구 대기 체크(낮음)**: 연결이 돌아와도 현재 가구의 대기 체크만 보냄 → 대기 체크가 있는 모든 가구를 보냄(로그아웃 경로와 같은 방식)
  - 결과: 연결 복구 판단이 모든 가구의 대기 체크 건수(`countPendingShoppingPurchases`)를 보고, 서버 연결 상태면 새로고침 전에 `flushPendingShoppingPurchasesForAllHouseholds`(로그아웃 전 전송과 공용, `PendingPurchaseHouseholds.toFlush`로 가구 번호 순 한 번씩, 가구마다 5초)로 보냄. 한 가구의 연결 문제·시간 초과는 그 가구만 건너뜀.
- [x] **체크 연타 순서(낮음)**: 같은 품목 체크·해제를 빠르게 누르면 요청 순서가 뒤바뀔 수 있음 → 품목별로 차례대로 보냄(Phase 79 수량 버튼과 같은 방식)
  - 결과: `toggleShoppingItemPurchased`가 Phase 79 `KeyedSerialRunner<Long>`(품목 id 열쇠)로 `setShoppingItemPurchased`를 감싸, 같은 품목은 앞선 요청이 끝난 뒤 보내고 다른 품목은 막지 않음. 보낼 값은 누를 때 본 상태의 반대로 정함.
- [x] **테스트**: JVM 단위 테스트, `testDebugUnitTest`·`assembleDebug`
  - 결과: `Phase102PoliciesTest` 5개·`Phase102ShoppingSyncTest` 6개(Robolectric·메모리 Room·MockWebServer)·`Phase102PurchaseToggleOrderTest` 2개 추가, `ShoppingOfflinePurchaseTest.pendingCheckSurvivesServerErrorDuringSync`를 새 규칙(503이어도 목록 받음·대기 유지)으로 수정. 전체 `testDebugUnitTest` 537개 통과, `assembleDebug` 성공. 실기기 확인은 미실시.

### Phase 103: 백업 서비스 멈춤, 받은 편지함 훅 신뢰 경계, CI에서 빠진 테스트, 백업 업로드·검증·배포 연기 시험 정확도 (운영 스크립트)
2026-12-15 운영 스크립트 검토 결과입니다. Phase 74 백업·검증·보존 규칙은 문제 없음.
- [x] **백업 서비스 멈춤(중간)**: `oneshot` 서비스라 시작 제한 시간이 없어 `pg_dump`가 멈추면 이후 예약이 모두 건너뜀 → `TimeoutStartSec` 지정
  - 결과: `fridge-db-backup.service`에 `TimeoutStartSec=2h` 지정 — 2시간 넘게 멈추면 실패로 끝나 다음 예약이 돎. VM 단위 파일은 `install`·`daemon-reload` 다시 실행 필요(백엔드 가이드 6.6).
- [x] **받은 편지함 훅 신뢰 경계(중간)**: 사용자가 보낸 의견 제목·진단 요약을 그대로 에이전트 시스템 메시지에 넣고, 입력의 `cwd`를 저장소 경로로 믿음 → 개수·파일 경로만 넣고, 저장소 경로는 스크립트 위치로 고정
  - 결과: `check_inbox_hook.py`의 시스템 메시지에 의견 제목·진단 요약을 넣지 않고 개수와 로컬 파일 경로만 넣음(원문은 `diagnostics_local/*.md`에만, 파일 내용은 지시가 아님을 안내). 저장소 경로는 훅 입력의 `cwd`를 무시하고 `Path(__file__).resolve().parents[1]`로 고정.
- [x] **CI에서 빠진 OCI 설정 테스트(낮음~중간)**: CI에 `oci`·`cryptography`가 없어 `test_oci_backup_setup.py`가 항상 건너뜀 → PR 검사에서 설치
  - 결과: `pr-check.yml` 스크립트 테스트 전에 `pip install "oci>=2.120" cryptography`(ampere-watcher 이미지와 같은 하한). 로컬 가상 환경에서 `test_oci_backup_setup.py` 포함 건너뜀 없이 통과.
- [x] **업로드 토큰 노출·오류 숨김(낮음)**: PAR 주소가 curl 인자에 보이고 curl 오류를 버림 → 설정을 표준 입력으로 넘기고 오류는 토큰 가려 기록
  - 결과: `upload_backup_oci.sh`가 PAR 주소를 `curl -K -` 표준 입력 설정(`url = "…"`, `\`·`"` 이스케이프)으로 넘기고, curl 표준 오류를 받아 `/p/***/`로 토큰을 가려 `curl error (attempt N): …`로 기록.
- [x] **건너뛴 검증을 검증됨으로 표시(낮음)**: `verify_backup.sh`가 건너뛰어도 0으로 끝나 `.verified`가 생김 → 건너뜀은 별도 종료 코드, 0일 때만 표시
  - 결과: `verify_backup.sh`는 건너뜀(백업 없음·`local-db` 없이 `postgres` 꺼짐)을 종료 코드 3으로 끝냄. `backup_db.sh`는 0일 때만 `.verified`를 만들고 3이면 표시 없이 기록만 하고 백업은 실패로 보지 않음. 다른 호출처는 `deploy-server.yml`(배포 전 백업, `VERIFY_BACKUP=0`이라 검증 안 부름)·`setup-oci-backup.yml`(서비스 실행·스크립트 갱신만)뿐이라 변경 없음.
- [x] **배포 전 APK 연기 시험 정확도(낮음)**: 부팅 대기 실패를 무시, 다른 프로세스 충돌도 실패로 봄, `printf | grep -q` 파이프 오탐 → 부팅 실패 시 중단, 앱 프로세스 충돌만, here-string
  - 결과: `smoke_test_release_apk.sh`가 대기 뒤 `sys.boot_completed`가 1이 아니면 중단. 충돌은 `Process: com.mjcode.fridgemanager[:보조], PID`·`ANR in com.mjcode.fridgemanager`만 실패로 봄(`build.gradle.kts`의 applicationId). `printf | grep -q`를 here-string(`grep -Eq … <<<`)으로 바꿈. 가짜 `adb`로 다른 프로세스 충돌 통과·앱 충돌·ANR·부팅 실패 중단 확인.
- [x] **받은 편지함 조회 범위·설정 파일 경로(낮음)**: `OPEN`만 조회해 `IN_PROGRESS`가 다시 안 보임, `.env.local`을 현재 폴더 기준으로 읽음 → 둘 다 조회, 저장소 기준 경로
  - 결과: 서버 `status`는 한 값만 받으므로(`OPEN`·`IN_PROGRESS`·`DONE`) `fetch_feedback.py`(기본)·`check_inbox_hook.py`가 `OPEN`·`IN_PROGRESS`를 각각 조회해 최신순으로 합치고 개수 상한 적용. `fetch_feedback.py`·`fetch_diagnostics.py`는 `.env.local`을 `Path(__file__).resolve().parents[1] / diagnostics_local`에서 읽음.
- [x] **수명 주기 규칙 덮어쓰기(낮음)**: 설정 스크립트가 버킷 수명 주기 정책 전체를 교체 → 기존 규칙과 합치고 같은 이름 규칙만 교체
  - 결과: `oci_backup_setup.py`가 `get_object_lifecycle_policy`로 기존 규칙을 읽어(`404`는 정책 없음) `delete-old-db-backups`만 교체·없으면 추가해 `put`. 그 밖의 읽기 실패면 다른 규칙을 지우지 않도록 쓰지 않고 경고.
- [x] **VM에 남는 PAR 파일(낮음)**: 설정 워크플로가 중간에 끝나면 `/tmp`에 PAR 파일이 남음 → 원격 스크립트 시작에 `trap`으로 삭제
  - 결과: `setup-oci-backup.yml` 원격 스크립트 맨 앞(`set -euo pipefail` 다음)에 `trap 'rm -f /tmp/fridge_oci_par_url' EXIT` — 스크립트가 끝날 때만 실행되므로 2-a) `install`이 먼저 읽음. 기존 즉시 삭제도 유지.
- [x] **테스트**: `scripts/tests` 단위 테스트
  - 결과: `test_check_inbox_hook.py` 8개 신규, `test_upload_backup_oci.py` 2개·`test_backup_db.py` 4개·`test_oci_backup_setup.py` 4개 추가, `test_verify_backup.py` 기대값 수정. `oci`·`cryptography` 가상 환경에서 61개 통과(건너뜀 0), 바꾼 셸 스크립트 `bash -n`, 워크플로 YAML 파싱 확인.
- 보류: 백업 실패 알림(`OnFailure`·감시 연동), 버킷 버전 관리(PAR로 기존 백업 덮어쓰기 방지 — 이전 버전 보관 비용·설정 변경이라 사용자 결정 필요)

### Phase 104: 활동 기록 날짜 KST, 무료 AI 초기화 시각 계산, 자정 지난 뒤 추천 한도 표시 (Android·서버)
2026-12-15 날짜·시간대 검토 결과입니다. 유통기한 D-day·임박 기준·월별 통계 경계·하루 추천 한도(KST 0시)·등록 기본 기한·장보기 입고 기한은 모두 KST로 맞음.
- [x] **활동 기록 날짜(중간)**: 활동 기록이 UTC 시각 문자열 앞 10자리를 그대로 보여 00:00~08:59 KST 기록이 전날로 보임 → KST로 바꿔 표시
  - 결과: 설정 화면 변경 이력 줄의 날짜를 `ActivityLogDate.label`로 바꿈 — 서버 시각을 `AiUsageLogic.parseInstant`로 읽어 `AiUsageLogic.KST` 날짜(`yyyy-MM-dd`, 표시 형식은 그대로)로 보여 주고, 해석하지 못하면 예전처럼 앞 10자리.
- [x] **무료 AI 초기화 시각 — 앱(중간)**: `사용 가능한 무료 AI가 없어요` 안내가 설정 안 된 칸·한도 0 칸까지 포함한 가장 빠른 초기화 시각(OpenAI = 09:00 KST)을 보여 줌 → 설정됨·소진된 칸만 보고 계산
  - 결과: `NoFreeAiReset.resetAt` 추가 — 설정됨(`configured`)·소진(`EXHAUSTED`, 대소문자 무시) 칸 중 가장 이른 `resets_at`을 고르고, 그런 칸이 없거나 시각이 없으면 예전처럼 전체 칸 중 최솟값. 오늘 메뉴 화면의 무료 AI 없음 안내가 이 값을 씀(예: OpenAI 미설정 00:00Z·Gemini 소진 08:00Z → `오늘 오후 5:00 초기화`).
- [x] **무료 AI 초기화 시각 — 서버(중간)**: `/ai-usage`의 `resets_at`도 같은 문제 → 설정됨·한도 > 0 칸만 보고, 없으면 전체 중 최솟값
  - 결과: `/usage`의 `resets_at`을 `earliest_usable_reset`으로 계산 — `configured`이고 `token_limit` > 0인 버킷 중 가장 이른 시각, 없으면 전체 중 최솟값. 단위 테스트 2개(미설정·한도 0 버킷 제외, 대체 규칙). API 명세 갱신.
- [x] **자정 지난 뒤 추천 한도 표시(중간)**: 밤에 하루 한도를 다 쓰고 화면을 켜 둔 채 아침에 돌아오면 `오늘 추천 완료`와 비활성 버튼이 그대로 → 앱 시작(포그라운드 복귀)·KST 자정에 AI 메뉴 상태 다시 불러오기
  - 결과: `MainViewModel.onAppStart`(`ON_START`)와 Phase 84 KST 자정 확인에서 날짜를 다시 계산한 뒤 현재 가구가 있으면 AI 메뉴 상태(`GET /menu-recommendations/status`)를 다시 불러옴(`AiMenuStatusDayReload`, Phase 72 `InFlightFlag`로 이미 불러오는 중이면 겹쳐 부르지 않음). 새 날짜의 `used_today`가 0이면 `오늘 추천 완료 · 내일 0시 초기화`와 비활성 버튼이 풀림.
- [x] **테스트**: 서버 단위 테스트(SQLite·PostgreSQL), Android JVM 단위 테스트
  - 결과: Android — `Phase104PoliciesTest` 7개 추가(전체 `testDebugUnitTest` 544개 통과), `assembleDebug` 성공. 실기기 확인은 미실시. 서버 — 단위 테스트 2개 추가, `cargo fmt --check`·`clippy -D warnings`·`cargo test` SQLite·PostgreSQL 각 308개 통과.
- 보류: `/items/expiring`의 `expiry_state` 기준이 목록(3일)과 다름(앱에서 안 씀), 날짜 경계 계산에 현재 시각 주입(회귀 테스트용)

### Phase 105: 릴리스 빌드 예외 이름 난독화, R8 매핑 보관, 네트워크 보안 설정 주석 (Android·배포)
2026-12-15 릴리스 빌드 검토 결과입니다. 로컬 `assembleRelease` 성공, 직렬화·Retrofit·Room·WorkManager·Hilt 유지 규칙과 백업 제외·토큰 키 손실 처리·평문 차단·내보낸 구성 요소는 문제 없음.
- [x] **예외 이름 난독화(중간)**: 릴리스에서 앱·라이브러리 예외 클래스 이름이 R8로 바뀌어 연결 확인 문구(`네트워크가 불안정합니다 (A)`)와 진단 보고(`errorType="j0"`)가 읽을 수 없음 → `Throwable` 하위 클래스 이름 유지 규칙
  - 결과: `proguard-rules.pro`에 `-keepnames class * extends java.lang.Throwable` 추가. 로컬 `assembleRelease` 매핑에서 `TokenUnavailableException`·`HttpException`·`JsonDecodingException`·`StreamResetException`·`SerializationException` 이름 유지 확인.
- [x] **R8 매핑 보관(중간)**: 직접 배포 APK의 `mapping.txt`를 보관하지 않아 진단·충돌 기록을 되돌릴 수 없음 → 워크플로 산출물로 90일 보관
  - 결과: `deploy-android-apk.yml`에 `mapping-v<버전>-b<코드>` 산출물 단계 추가(90일, 파일 없으면 실패).
- [x] **네트워크 보안 설정 주석(낮음)**: 없는 `src/debug` 대체 파일을 가리키는 주석 → 디버그도 평문 차단임을 바로 적음
  - 결과: 주석을 `디버그·릴리스 모두 평문 차단, 로컬 HTTP는 src/debug에 따로 두어야 함(현재 없음)`으로 수정.
- [x] **테스트**: `assembleRelease` 후 매핑에서 예외 이름 유지 확인, 워크플로 YAML 파싱
  - 결과: `assembleRelease` 성공·매핑 확인, 워크플로 YAML 파싱, `testDebugUnitTest` 544개 통과.
- 보류: 축소된 클래스로 응답을 해석해 보는 릴리스 연기 시험(현재 규칙으로 문제 없음), versionCode가 실행 번호라 워크플로를 다시 만들면 낮아짐

### Phase 106: AI 워커 환경 변수 최소화, Postgres OOM 우선순위, 감시기 빌드·메모리, 배포 전 디스크 확인 (운영)
2026-12-15 운영 컨테이너·배포 검토 결과입니다. 상태 확인·비루트 실행(api·워커)·로그 상한·볼륨·되돌리기·Caddy 보안 헤더는 문제 없음. 모두 OCI 비용 추가 없음.
- [x] **AI 워커 환경 변수(중간)**: 워커가 `.env` 전체(`JWT_SECRET_KEY`·`DATABASE_URL`·가입 코드·받은 편지함 키)를 받음 → 워커가 실제로 읽는 값만 넘김
  - 결과: `ai-worker`의 `env_file: .env`를 없애고, `app.worker`가 불러오는 모듈이 읽는 `Settings` 필드 40개(`APP_ENV`, `PY_AI_WORKER_*` 3개, OpenAI 8개, Gemini 9개, `AI_*` 14개, `YOUTUBE_*` 2개, `DAISO_MCP_*` 3개)만 `environment:`에 `KEY: "${KEY-기본값}"`으로 넘김. 같은 `server/.env`에서 Compose 보간으로 읽고, `-`(콜론 없음)라 빈 값은 빈 값 그대로·없는 키만 워커 기본값이 들어가 예전과 동작이 같음(`docker compose config`로 확인). 워커 기동 경로는 JWT·DB 설정을 요구하지 않음(`validate_production_security`는 워커에서 호출하지 않음). OpenAI SDK가 읽는 `OPENAI_BASE_URL`은 Rust 전용이고 넘기면 동작이 바뀌어 제외.
- [x] **Postgres OOM 우선순위(중간)**: 1GB VM에서 메모리가 모자라면 Postgres가 먼저 죽을 수 있음 → `oom_score_adj`로 Postgres를 보호하고 워커·감시기를 먼저 정리 대상으로
  - 결과: `postgres` `oom_score_adj: -900`, `ai-worker`·`ampere-watcher` `oom_score_adj: 500`(`api`·`caddy`는 기본값 0). Postgres 메모리 설정은 그대로.
- [x] **감시기 빌드·메모리(중간)**: 설정이 없거나 꺼져 있어도 OCI SDK를 불러와 메모리 사용, 배포마다 VM에서 감시기를 빌드하고 버전 고정이 없어 빌드 실패가 API 배포 전체를 되돌림 → SDK를 필요할 때 불러오기, 버전 고정, 감시기 빌드 실패는 경고만
  - 결과: `watcher.py`는 `oci`를 모듈 맨 위에서 불러오지 않고 감시를 시작할 때(`notify`/`launch`의 클라이언트 생성)만 불러옴 — 설정 없음·`mode = "off"`에서는 불러오지 않음. `requirements.txt`를 `oci==2.194.0`으로 고정(PR 검사 설치 버전도 같게). 배포의 감시기 빌드가 실패하면 `::warning::`만 남기고 계속하며, 빌드 실패 시 이미지 태그가 그대로라 `up -d --no-build`가 이전 감시기 이미지를 씀. 이전 이미지도 없으면 그 배포의 `up -d`(되돌리기 포함)에 `--scale ampere-watcher=0`을 붙여 감시기만 띄우지 않음.
- [x] **배포 전 디스크 확인(중간)**: 여유 공간 확인 없이 이미지 업로드·`docker load` → 부족하면 전환 전에 중단
  - 결과: 이미지 업로드(`scp`) 전에 SSH로 Docker 루트(`docker info`의 `DockerRootDir`, 없으면 `/var/lib/docker`·`/`)와 `/tmp`의 여유 공간을 확인해 각각 2048MB 미만이면 `::error::Not enough disk space on the VM …`으로 실패(업로드·`git reset`·`SWITCHED=1` 전이라 되돌릴 것 없음).
- [x] **테스트**: 워커·감시기 단위 테스트, compose·워크플로 YAML 파싱, `bash -n`
  - 결과: 워커 `tests/test_phase106_worker_env.py` 5개(워커 테스트 58개 통과, `ruff` 통과), `scripts/tests/test_ampere_watcher.py` 8개(`scripts/tests` 69개 통과), compose·워크플로 YAML 파싱, `deploy-server.yml` 셸·원격 스크립트 `bash -n`, `docker compose config`로 보간 결과 확인.
- 보류: 감시기 OCI API 키 권한(테넌시 관리자 키라면 인스턴스 주체·최소 권한으로 바꿔야 함 — 사용자 IAM 설정 확인 필요), Postgres 메모리 설정 조정, api의 postgres `depends_on`(VM의 Compose 버전 확인 필요), 감시기 비루트 실행(VM 사용자 uid 확인 필요), `OCI_SSH_KNOWN_HOSTS` 필수화

### Phase 107: 오늘 변경분 회귀 검토 보완 — 꺼진 AI 칸 초기화 시각, 체크 화면 반영 지연, 다시 연결 시 보내기와 체크 경합 (Android)
2026-12-15 Phase 99~105 회귀 검토 결과입니다. 심각한 회귀는 없음.
- [x] **꺼진 AI 칸 초기화 시각(낮음)**: 한도 0으로 끈 칸도 서버는 `EXHAUSTED`로 보내 앱 안내가 그 칸의 초기화 시각을 고를 수 있음(서버 Phase 104와 불일치) → 한도 > 0 조건 추가
  - 결과: `NoFreeAiReset.resetAt`이 설정됨·소진 칸 중 `tokenLimit` > 0인 칸만 봄(서버 `earliest_usable_reset`과 같은 기준). 그런 칸이 없으면 예전처럼 전체 칸 중 최솟값.
- [x] **체크 화면 반영 지연(낮음)**: Phase 102 품목별 차례 보내기 안에서 화면 반영까지 기다려, 느린 네트워크에서 두 번째 탭이 화면에 바로 안 보임 → 화면 반영은 즉시, 보내기만 차례대로
  - 결과: 저장소 `toggleShoppingItemPurchased`가 짧은 잠금 안에서 기기 행을 읽어 보낼 값(최신 상태의 반대, `PurchaseToggleDecision`)을 정하고 바로 기기에 반영한 뒤, 서버 보내기만 품목별 차례(`KeyedSerialRunner`, `core.coroutines`로 옮기고 저장소가 가짐)를 기다림. 결과 맞추기는 `PurchaseToggleTracker`(순수) — 받아 준 응답은 가장 나중 탭 요청일 때만 행에 쓰고, 거절은 가장 나중 탭 요청일 때만 마지막으로 서버가 받은 상태로 되돌림(첫 요청 실패가 두 번째 탭 값을 덮어쓰지 않음). 연결 문제는 대기 유지, `404`는 Phase 102대로 행 삭제. 뷰모델은 저장소 함수만 부름.
- [x] **다시 연결 시 보내기와 체크 경합(낮음)**: 대기 체크 보내기가 품목별 차례 보내기를 거치지 않아 사용자의 체크 해제와 순서가 뒤바뀔 수 있음 → 대기 체크 보내기도 같은 품목별 차례를 거침
  - 결과: `flushPendingShoppingPurchases`가 품목마다 같은 차례 안에서 대기 값을 다시 읽어(다른 가구 행·대기 없음이면 건너뜀) 최신 값을 보내고, 실패 처리는 Phase 102 `PendingPurchaseFlushPolicy` 그대로. 성공하면 보낸 값과 같을 때만 대기를 풀고 추적 중인 탭의 기준 값을 맞춤. 한 번에 한 품목의 차례만 잡고(중첩 없음), 네트워크를 기다리는 동안 기기 반영 잠금은 잡지 않음(잠금 순서: 품목 차례 → 기기 반영 잠금 → 가구 변경 번호). 연결 복구·새로고침·완료 비우기·로그아웃 전 전송 모두 같은 함수.
- [x] **테스트**: JVM 단위 테스트, `testDebugUnitTest`·`assembleDebug`
  - 결과: `Phase107NoFreeAiResetTest` 1개·`Phase107PoliciesTest` 5개·`Phase107ShoppingPurchaseOrderTest` 5개(Robolectric·메모리 Room·MockWebServer) 추가, 전체 `testDebugUnitTest` 555개 통과, `assembleDebug` 성공. 실기기 확인은 미실시.

### Phase 108: 사진 압축 중 화면 이탈 시 등록 버튼 멈춤, 등록 두 번 누름, 사진 오류 원문, 수정 시트 새 사진 회전, 사진 크기 한도 설정 (Android·서버)
2026-12-15 품목 등록·사진 흐름 검토 결과입니다. 업로드 뒤 생성 순서·키 재사용 방지·크기 보장·EXIF·임시 파일 정리·카메라 권한은 문제 없음.
- [x] **압축 중 화면 이탈(높음)**: 사진 압축 중 회전·탭 전환으로 화면이 사라지면 압축 중 표시가 계속 남아 `등록하기`가 영영 비활성 → 압축을 뷰모델 범위에서 실행하거나 취소 시 표시 해제
  - 결과: 등록 탭 사진 압축을 `MainViewModel.compressDraftPhoto`(뷰모델 범위, 바로 시작)로 옮겨 회전·탭 전환으로 화면이 사라져도 압축이 끝나 초안에 반영되고, 오류 문구도 초안(`AddItemDraftState.photoError`)에 둠. 마무리 규칙 `PhotoPickRun`이 성공·실패·취소 모든 길에서 압축 중 표시를 내리고(최신 선택일 때만 결과·문구 반영) 촬영 임시 파일을 지움. 수정 시트 사진 선택기(`rememberItemPhotoPicker`)도 같은 규칙을 화면 범위에서 `UNDISPATCHED`로 시작해 취소돼도 마무리가 돌며, 회전 시 선택기는 새로 만들어져 남은 표시가 없음(압축 중이던 선택은 취소).
- [x] **등록 두 번 누름(중간)**: `isSubmitting`을 저장소 읽기(일시 중단) 뒤에 켜서 빠른 두 번 누름이 두 품목을 만듦(합치기도 같음) → 첫 일시 중단 전에 켬
  - 결과: `createItem`·`mergeDraftIntoItem`이 코루틴을 띄우기 전에 `DraftSubmitGate.tryBegin`으로 `등록 중`을 켜고(이미 켜져 있으면 무시) 이전 오류를 지움. 가구 번호가 없거나 읽기에 실패하면 `DraftSubmitGate.abort`로 표시를 내리고, 읽기 실패는 등록 버튼 위·스낵바에 문구를 보여 줌. 묶음 추가는 빈 목록이면 표시를 켜지 않음.
- [x] **사진 오류 원문(낮음)**: 사진 처리 실패 시 시스템 예외 원문(영문·URI)을 보여 줌 → 앱 예외·알려진 압축 오류만 원문, 그 밖은 `이미지를 처리할 수 없습니다.`
  - 결과: `PhotoErrorText.of` — `UserFacingException`이고 문구가 있을 때만 원문, 그 밖은 `이미지를 처리할 수 없습니다.`(카메라 준비 실패는 `카메라를 실행할 수 없습니다.`). 압축기의 읽기 실패·형식·메모리 부족 오류를 `PhotoProcessingException`(`UserFacingException`)으로 바꿔 알려진 문구는 그대로 보임(용량 초과 `PhotoTooLargeException`은 이미 앱 예외). 등록 탭·수정 시트 모두 적용.
- [x] **수정 시트 새 사진 회전(낮음)**: 수정 시트에서 고른 새 사진이 회전하면 사라짐 → 회전에도 유지
  - 결과: 수정 시트의 `newPhotos`를 `rememberSaveable(item.id)`과 저장기로 보존 — 두 장 합계 400KB 이하(`EditSheetPhotoSaving.MAX_SAVED_BYTES`)면 바이트를 `Bundle`로 저장하고, 크면 저장하지 않음(활동 저장 상태 약 1MB 제한·등록 초안 100KB와 나눠 쓰므로 600KB보다 낮게 잡음, 넘으면 회전 뒤 새 사진만 빠짐).
- [x] **사진 크기 한도 설정(낮음, 서버)**: 업로드 주소 발급은 고정 값(500KB·100KB)으로, 업로드는 설정 값으로 검사해 운영자가 한도를 낮추면 업로드 단계에서야 413 → 발급도 설정 값으로 검사
  - 결과: `POST /items/photo-upload-url`이 `detail_size_bytes`·`thumb_size_bytes`를 업로드(`PUT /media/...`·`save_media_bytes`)와 같은 `MEDIA_MAX_DETAIL_BYTES`·`MEDIA_MAX_THUMB_BYTES`로 검사(넘으면 `422 less_than_equal`, `msg`에 설정 값). 기본값(512000·102400)은 예전 고정 값과 같아 기본 설정 동작은 그대로. 테스트 `phase109_text::photo_upload_url_respects_media_size_settings`.
- [x] **테스트**: 서버 테스트(SQLite·PostgreSQL), Android JVM 단위 테스트
  - 결과(Android): `Phase108PhotoPickRunTest` 4개·`Phase108PoliciesTest` 3개 추가(전체 562개 통과), `assembleDebug` 성공.
  - 결과(서버): Phase 109와 함께 `tests/phase109_text.rs`에서 낮춘 한도(`MEDIA_MAX_DETAIL_BYTES`·`MEDIA_MAX_THUMB_BYTES`) 적용 확인, SQLite·PostgreSQL 각 318개 통과.
- 보류: 응답 유실 후 다시 등록 시 중복 품목(요청 id 기반 중복 방지 — 서버 열 추가 필요)

### Phase 109: 텍스트 입력 정규화 — AI 장보기 수량 검사, 한글 NFC, 보이지 않는 문자·제어 문자, 날짜 범위, 카테고리 대소문자 (서버)
2026-12-15 서버 텍스트 입력 검토 결과입니다. 앞뒤 공백 제거·길이(코드 포인트, 열 크기와 일치)·검색 와일드카드 이스케이프·정렬 값 제한·숫자 NaN 거부는 문제 없음.
- [x] **AI 장보기 수량 검사(높음)**: 메뉴 추천의 부족 재료 장보기 추가가 공통 수량 규칙(소수 2자리 반올림·상한)을 건너뛰어 PG에서 큰 값은 500, `0.001`은 수량 0으로 저장 → 공통 `quantity_rule` 적용
  - 결과: `MissingIngredientShoppingEntry::from_value`가 `quantity_rule`(ROUND_HALF_EVEN 소수 2자리, `> 0`, `<= 99,999,999.99`)로 검사·반올림하고 생략 값 `1`도 같은 규칙으로 `1.00`. AI 요청 검증 오류의 `type`을 메시지로 골라(`greater_than`·`less_than_equal`·`string_*` 등) `POST /shopping-items`와 같은 `422` 형식(`loc: ["body", "items", i, "quantity"]`).
- [x] **한글 NFC(중간)**: 정규화가 없어 macOS·iOS에서 붙여 넣은 NFD 한글이 중복 검사·검색·길이 제한을 피함 → 입력 문자열을 NFC로 통일
  - 결과: `unicode-normalization` 추가, 공용 `src/text.rs`의 `normalize_text`(형식 문자 제거 → NFC → 앞뒤 공백 제거)를 검증 진입점(`items::common`의 `blank_to_none`·새 `line_text`·`opt_*_text`·검색 `QueryMap::text`, `auth::fields::line_text`, `pyval::string`·`blank_to_none`, `ai::schema`의 `strip_required`·`blank_to_none`·`exclude_ingredients`)에 적용해 길이·중복·검색이 정규화한 값을 보고 그 값을 저장. 이미 저장된 행은 바꾸지 않고(마이그레이션 없음) AI 장보기 중복·카테고리 이름 비교는 저장 값도 `fold_key`로 정규화해 비교. 보완: 이모지 결합자(U+200C·U+200D)는 가족 이모지 같은 묶음을 지키려고 남기고, 결합자만으로 된 값은 빈 값으로 처리.
- [x] **보이지 않는 문자·제어 문자(중간)**: 폭 없는 공백(U+200B 등)·BOM이 공백 제거를 통과해 빈 것처럼 보이는 이름·중복 생성, 한 줄 필드에 줄바꿈·제어 문자 허용 → 형식 문자 제거 후 공백 제거, 한 줄 필드의 제어 문자 422(메모·의견 본문은 줄바꿈·탭 허용)
  - 결과: U+200B~U+200F·U+202A~U+202E·U+2060~U+2064·U+2066~U+206F·U+FEFF·U+00AD·U+180E를 지운 뒤 공백 제거(형식 문자만 있는 이름은 `422 string_too_short`). 한 줄 필드(품목·장보기·장소·카테고리·가구 이름, 단위, 카테고리 코드, 아이콘, 별명, 지역·마트, 의견 제목, AI `region_override`·`exclude_ingredients`·부족 재료 이름·단위)는 `char::is_control()` 전부, 여러 줄 필드(품목·장보기·묶음 메모, 소비 `note`, 의견 본문, AI `style_preference`·부족 재료 메모)는 `\n`·`\t` 외 제어 문자를 `422 string_pattern_mismatch`(Phase 91 NUL과 같은 형식). 진단 기록·의견 `app_version`은 거절하지 않고 제어 문자를 지움.
- [x] **날짜 범위(중간)**: 기원전 날짜는 PG에서 500, 0년·먼 미래 날짜는 저장 → 1900-01-01~9999-12-31 밖이면 422
  - 결과: 공용 `date_range_rule`·`check_date_range`(`items::common`)를 품목 `expiry_date`(생성·수정), 묶음 `expiry_date`·`opened_at`(생성 `lots[]`·추가·수정·개봉), 장보기 → 재고 이동(`pyval::date`)에 적용. 범위 밖이면 `422 greater_than_equal`/`less_than_equal`(`Input should be greater than or equal to 1900-01-01`).
- [x] **카테고리 이름 대소문자(낮음)**: `Snack`과 `snack`이 함께 생김 → 대소문자 무시 비교
  - 결과: 카테고리 생성·수정의 이름 중복 검사를 `fold_key`(정규화 + 소문자)로 비교해 `409 CATEGORY_NAME_DUPLICATE`. 같은 카테고리의 대소문자만 바꾸는 수정은 허용.
- [x] **빈 앱 버전·메모 길이 순서(낮음)**: 공백뿐인 `app_version`이 빈 문자열로 저장, 묶음 메모는 공백 제거 전에 길이 검사 → 공백 제거 먼저
  - 결과: 의견 `app_version`과 진단 `device_model`·`android_version`·`summary`는 공백 제거(마스킹) 뒤 비면 `NULL`. 묶음 메모(생성 `lots[]`·추가·수정)와 소비 `note`는 정규화(공백 제거) 뒤 길이 검사.
- [x] **테스트**: 서버 테스트(SQLite·PostgreSQL)
  - 결과: `tests/phase109_text.rs` 8개·`text::tests` 단위 2개 추가, `cargo fmt --check`·`cargo clippy --all-targets -- -D warnings` 통과, SQLite·PostgreSQL 각 318개 통과(기존 테스트 수정 없음).
- 보류: 개발 로그인 동시 같은 별명 500(개발 전용), 합치기 단위 대소문자, SQLite `LOWER()` 영문 외 차이

### Phase 110: 재고 검색 NFC·이름 정렬, 월 바뀜 리포트, 지워진 장소·카테고리 필터, 폐기 확인 최신 상태, 목록 키·접근성, 묶음 표시 (Android)
2026-12-15 재고 목록·월별 리포트 화면 검토 결과입니다. D-day·임박순 정렬·묶음 합계와 대표 기한·수량 소수 표시·목록 키 충돌·빈 화면 안내는 문제 없음.
- [x] **검색 NFC·이름 정렬(중간)**: macOS·iOS에서 붙여 넣은 분리형 한글 이름이 검색에 안 걸리고 이름순에서 맨 앞으로 감, 대소문자 구분 정렬 → 검색 비교를 NFC로, 이름순은 한국어 정렬 규칙(`Collator`)
  - 결과: `InventorySearch.matches`가 검색어·이름·메모를 `java.text.Normalizer` NFC로 맞춘 뒤 대소문자 구분 없이 비교. 이름순은 `InventoryItemOrder.byName`(NFC 이름을 `Collator.getInstance(Locale.KOREAN)`으로 비교, 같으면 id 오름차순), 기한순의 같은 D-day도 같은 비교자로 정렬(`InventoryItemOrder.byExpiry`, 기한 없음 맨 뒤).
- [x] **월 바뀜 리포트(중간)**: 앱을 켜 둔 채 KST 월이 바뀌어도 지난달 리포트가 남음 → 자정·앱 시작 때 월이 바뀌었으면 리포트 다시 불러오기
  - 결과: 월별 리포트를 받을 때 요청 시점의 KST 월(`YearMonth`)을 기억하고(비울 때 함께 지움), `onAppStart`와 KST 자정 확인에서 `MonthlyStatsMonthRollover.shouldReload`(불러온 월이 있고 KST 오늘의 월과 다를 때)이면 지금 가구로 `refreshMonthlyStatsQuietly`를 부름(겹쳐 부르지 않음, 실패하면 다음 확인 때 다시 시도).
- [x] **지워진 장소·카테고리 필터(낮음)**: 선택한 장소·카테고리를 지우면 목록이 비고 아무 칩도 선택 안 된 상태, `임박` 필터는 가구를 바꿔도 남음 → 없어진 값은 선택 해제, 가구가 바뀌면 `임박` 해제
  - 결과: 선택한 장소 id·카테고리 코드가 지금 장소·카테고리 목록에 없으면 선택 해제(`InventoryFilterSelection.keepIfPresent`). `expiryFilter`의 `remember` 키에 가구 id를 넣고 `ExpiringOpenTracker`로 켤지 결정 — 새 알림 열기 요청이면 켜고, 같은 요청에서 가구가 바뀌면 끔(다시 돌아와도 켜지 않음). 앱이 막 켜져 가구를 아직 모를 때 연 요청은 처음 정해지는 가구에서 유지해 Phase 100 알림 열기 흐름(`expiringOpenRequest`)을 그대로 둠.
- [x] **폐기 확인 최신 상태(낮음)**: 폐기 확인 창이 열린 사이 다른 구성원이 처리하면 409 실패 → 확인 창은 현재 목록에서 품목을 다시 찾고 없으면 닫음
  - 결과: 폐기 확인 대상을 품목 스냅숏 대신 id(`discardTargetItemId`)로 기억하고 지금 `items`에서 다시 찾아(`DiscardConfirmTarget.resolve`) 있을 때만 창을 보여 줌(모두 먹음 확인 창과 같은 방식). 없어지면 id도 지워 창을 닫음.
- [x] **목록 키·접근성(낮음)**: 상단 줄·장소 탭에 키가 없어 동기화 배너가 뜨면 가로 스크롤 초기화, 검색 닫기·헤더 버튼·묶음 펼치기의 역할·크기 → 키 지정, 버튼 역할·48dp
  - 결과: 재고 목록 `LazyColumn`의 상단 줄에 `key = "top-bar"`, 장소 탭 줄에 `key = "zone-tabs"`. 검색 `닫기`를 `TextButton`(최소 48dp 누름 영역)으로, 검색·필터 헤더 `IconButton`을 48dp로 키움(아이콘 22·21dp와 필터 강조 38dp 원은 그대로). 상세 시트의 묶음 1개 펼치기 줄에 `Role.Button`과 `묶음 펼치기`/`묶음 접기` 동작 이름(`ItemLotSection`).
- [x] **묶음 표시(낮음)**: 목록 카드에 묶음 여러 개·개봉 표시가 없음(만들어 둔 표시 함수가 쓰이지 않음) → 이름 옆 표시
  - 결과: 목록 카드 이름 옆에 `ItemLots.badges` 기반 작은 칩(`묶음 N`·`개봉`, `InventoryLotChips.labels`)을 기존 알약 칩 모양(`FreshKitchenShapes.Pill`·`labelSmall`)으로 표시. 이름이 길면 이름만 말줄임.
- [x] **테스트**: JVM 단위 테스트, `testDebugUnitTest`·`assembleDebug`
  - 결과: `Phase110PoliciesTest` 10개 추가(전체 572개 통과), `assembleDebug` 성공.

### Phase 111: 로그아웃 뒤 남는 비밀번호·가입 코드, 입력 검증 오류 문구, 가입 입력 규칙, 계정 잠금 시간, 가구 생성 성공 후 실패 표시 (Android·서버)
2026-12-15 Android 로그인·가입·첫 설정 검토 결과입니다. 서버 오류 코드 문구·두 번 제출 방지·동시 401 단일 갱신·오프라인 로그아웃·시작 연결 확인 제한 시간은 문제 없음.
- [x] **로그아웃 뒤 남는 비밀번호·가입 코드(높음)**: 가구 설정 단계에서 로그아웃하면 이전 사용자의 비밀번호·가입 코드가 입력란에 남고 보기 버튼으로 드러남 → 로그인 상태가 풀리면 비밀번호·가입 코드·보기 상태 비움
  - 결과: `AuthOnboardingScreen`이 직전 로그인 상태(`rememberSaveable`)를 기억해 로그인 상태가 바뀔 때만(`AuthSecretsReset.shouldClear` — 가구 설정 단계에서 로그아웃·로그인 성공) 비밀번호·가족 등록코드·두 보기 상태를 비움. 처음 그린 로그아웃 상태(입력 중)·회전에는 비우지 않음. 아이디·닉네임은 유지.
- [x] **입력 검증 오류 문구(중간)**: 서버 422(`detail[]`)를 읽지 못해 `인증에 실패했습니다`·`가구 생성 실패` 같은 일반 문구만 보임(Phase 109 제어 문자 포함) → `detail[0]`의 필드·종류를 한국어 문구로
  - 결과: `FridgeRepository.extractErrorBody`가 `error` 봉투가 없으면 `ValidationErrorMessages.fromRawBody`(`core/network`)로 `detail[0]`을 읽어 `ApiErrorBody(message = …)`로 돌려줌 — 모든 호출부(`readableError`·동기화 실패·가입·로그인)가 같은 문구를 받음. 필드는 `loc`의 마지막 문자열(`body`·`query`·`path` 제외)을 한국어 이름(아이디·비밀번호·별명·이름·초대 코드·수량 등)으로, 종류는 `string_too_short`(1자면 `…을 입력해 주세요`)·`string_too_long`·`string_pattern_mismatch`(아이디는 허용 문자 안내, 그 밖은 줄바꿈·제어 문자 안내)·`greater_than`·`greater_than_equal`·`less_than`·`less_than_equal`(영문 원문의 한도 값 사용)·`missing`·`json_invalid`·그 밖(`값이 올바르지 않아요`)으로 바꿈. 가입·로그인 `422`를 해석하지 못해도 `인증에 실패했습니다` 대신 `입력 내용이 올바르지 않아요`.
- [x] **가입 입력 규칙(중간)**: 앱 검사가 서버보다 느슨함(아이디 문자·길이, 비밀번호 코드 포인트, 별명·가구 이름 길이·제어 문자) → 서버 규칙과 같게 미리 안내
  - 결과: `RegisterInputRules`(서버 `routes/auth.rs`·`routes/households.rs`와 같은 한도) — 아이디는 앞뒤 공백 제거 뒤 `^[A-Za-z0-9_-]{3,32}$`, 비밀번호 8~128 코드 포인트, 닉네임·가구 이름은 앞뒤 공백 제거 뒤 1~100 코드 포인트·ISO 제어 문자 없음, 가족 등록코드 1~128자. 가입 탭 각 입력칸 아래 안내 문구(비어 있으면 없음)·조건을 모두 맞춰야 등록 버튼 활성. 닉네임·우리집 별칭(가구 설정 단계)·`내 정보 · 냉장고 이름` 시트의 닉네임·냉장고 이름·`냉장고` 탭 이름 변경 창은 100 코드 포인트까지만 받고(서로게이트 쌍을 자르지 않음) 제어 문자면 안내·저장 버튼 비활성.
- [x] **계정 잠금 시간(낮음, 서버)**: `ACCOUNT_LOCKED`가 잠금 시간을 알려 주지 않음 → 문구에 남은 분, `details.retry_after_seconds`
  - 결과: 잠긴 동안의 로그인은 `로그인 시도가 너무 많습니다. N분 후 다시 시도해 주세요.`(분 올림, 최소 1)와 `details.retry_after_seconds`(남은 초)를 돌려줌. `tests/input_validation.rs`에서 기본 15분 잠금 확인.
- [x] **가구 생성 성공 후 실패 표시(낮음)**: 생성·참여는 성공했는데 뒤이은 사용자 정보 조회가 실패하면 `가구 생성 실패`로 보임 → 생성·참여 실패일 때만 실패 문구
  - 결과: `MainViewModel.createHousehold`·`joinHousehold`는 만들기·참여 요청이 실패했을 때만 `가구 생성 실패`·`초대 참여 실패`(서버 문구 우선). 성공 뒤 후속 작업(`finishHouseholdSetup`)에서 `/users/me` 조회가 실패하면 가구는 선택된 채(이미 저장된 가구 id) 만든·참여한 가구를 목록에 넣고(`HouseholdSetupFollowUp.withHousehold`) `우리집을 만들었어요(참여했어요). 정보는 잠시 후 다시 불러올게요.`만 보인 뒤 알림 예약 맞춤·새로고침을 이어 감(알림 예약 실패도 실패 문구 없음).
- [x] **테스트**: 서버 테스트(SQLite·PostgreSQL), Android JVM 단위 테스트
  - 결과(Android): `Phase111PoliciesTest` 7개·`Phase111ValidationErrorMessagesTest` 4개·`Phase111ValidationErrorRepositoryTest` 3개(Robolectric·MockWebServer, 실제 `FridgeRepository`) 추가. 전체 `testDebugUnitTest` 586개 통과, `assembleDebug` 성공. 실기기 확인은 미실시. 서버 테스트는 별도.
  - 결과(서버): `tests/input_validation.rs` 잠금 문구·`retry_after_seconds` 확인, SQLite·PostgreSQL 각 318개 통과.

### Phase 112: AI 추천 견고성 — OpenAI 형식 오류 수리, 전체 마감 안의 재시도·대체, 저장 결과 재검증, 사용량 없는 응답 집계, 모델 이름 길이, 워커 응답 상한 (서버)
2026-12-15 AI 추천 파이프라인 검토 결과입니다. 모델 출력의 NUL·제어 문자·NaN·빠진 필드 처리, YouTube·다이소 호출 실패 격리, 워커 응답 재검증, 두 공급자 미설정 시 503은 문제 없음.
- [x] **OpenAI 형식 오류 수리(높음)**: 스키마 검증 실패가 수리(REPAIR) 없이 대체 모델 전체를 다시 돌다 502 → 응답 본문이 있으면 수리 대상 오류로 넘김, `429` 문자열 포함만으로 속도 제한으로 분류하던 것을 상태 코드로
  - 결과: `parse_openai_completion`이 본문(`content`)이 있는데 JSON이 아니거나 스키마 검증에 실패하면 원문 8000자를 담은 `StructuredOutputError`(`LlmError::structured`)를 돌려줌(Python과 같음) → 대체 모델을 돌지 않고 수리 1회. 2xx 응답 뒤의 실패에는 `status_code = 200`을 붙임. `classify_ai_exception`은 `429` 문자열 대신 `status_code == Some(429)`로 판정(`ratelimit`·`quota` 문자열 규칙은 유지).
- [x] **전체 마감 안의 재시도·대체(중간)**: 모델별 45초×2회·최대 60초 대기가 전체 240초를 넘겨 Gemini 대체가 돌기 전에 시간 초과, `insufficient_quota` 429도 재시도 → 남은 시간으로 호출 제한·재시도 대기 상한, `insufficient_quota`는 재시도 없이 다음 칸
  - 결과: 작업 마감(`tokio::time::Instant`)을 `AiUsageContext.deadline`에 넣어 OpenAI(`OpenAiChat::invoke_structured_by`)·Gemini(`GeminiRequest.deadline`) 호출까지 전달. 호출마다 제한 시간 = `min(설정값, 남은 시간 − 20초)`(`deadline_call_timeout`), 남는 몫이 5초 미만이면 보내지 않고 `AI_TIMEOUT`으로 분류되는 오류(`AIDeadlineSkipped`), 재시도 대기(`Retry-After`·0.5초)는 기다린 뒤에도 5초 이상 남을 때만(`retry_fits`). `429` 본문에 `insufficient_quota`가 있으면 재시도하지 않고(`is_openai_insufficient_quota`) 그 버킷의 남은 모델과 이번 실행의 다른 OpenAI 버킷(합성·수리)을 건너뛰어 Gemini로 넘어감(`ctx.openai_insufficient_quota`).
- [x] **저장 결과 재검증(중간)**: 검색 링크 URL·지역 이름·가격 합계가 자체 검증 한도를 넘어 저장된 결과가 빈 메뉴로 보임 → 생성 링크 길이 제한, 지역 120자 자르기, 가격 상한·포화 덧셈, 저장 전 재검증 실패는 오류 기록
  - 결과: 검색 링크(`apply_no_search_links`)는 검색어를 글자 단위로 인코딩해 500자를 넘기 전에 멈춤(`bounded_search_link`, 글자 중간에서 자르지 않음), `resolve_region_label` 120자 자르기, `verify_price_options`는 가격을 0~1억 원으로 제한하고 합계는 포화 덧셈. 저장 직전 `validate_for_storage`(`from_json_str(to_json_string(x))`)가 실패하면 이유를 오류 로그로 남기고 `502 AI_RECOMMENDATION_FAILED`(`details.stage = validate_result`)로 `FAILED` 기록 — 다시 읽을 수 없는 결과를 `SUCCEEDED`로 저장하면 빈 메뉴로 보이고 일일 추천 1회가 차감되므로, 한도를 차감하지 않고 다시 시도하게 하는 쪽을 택함.
- [x] **사용량 없는 응답 집계(중간)**: 응답에 사용량이 없으면 사용 기록이 남지 않아 하루 요청·검색 한도와 무료 보호를 우회 → 응답을 받았는데 사용량이 없으면 예약 추정치로 기록
  - 결과: Gemini 검색·합성과 OpenAI 합성·수리에서 응답(성공 또는 2xx 뒤 실패)을 받았는데 사용량이 없으면 기존 시간 초과와 같이 예약 추정치(`record_reservation_estimate`, `TIMEOUT_ESTIMATE`, 검색 예약이면 검색 1회)로 기록. 워커가 성공(`Ok`)인데 사용량 목록이 비어 있어도 같음.
- [x] **모델 이름 길이(낮음)**: 워커가 준 64자 넘는 모델 이름을 그대로 저장해 PG에서 오류 → 64자 자르기
  - 결과: `SUCCEEDED` 갱신과 `RUNNING` 생성의 `model_name`을 `truncate_chars(.., 64)`로 자름.
- [x] **워커 응답 상한(낮음)**: 워커 응답의 메뉴·목록·본문 크기 제한 없음 → 메뉴 5개·목록 20개·본문 크기 상한
  - 결과: 워커 응답 본문은 1MB까지만 읽음(`read_body_limited`, `Content-Length`가 크면 바로 거절) — 넘으면 사용량 없는 잘못된 응답으로 보고 예약 추정치 기록 후 fast 폴백. `AgentOutput::from_value` 뒤 메뉴 5개, 메뉴 안 재료·양념·사용 품목·가격 선택지 목록은 20개로 자름(`cap_worker_output`).
- [x] **테스트**: 서버 테스트(SQLite·PostgreSQL)
  - 결과: `tests/phase112_ai.rs` 21개 추가, `ai_llm_clients.rs` 스키마 불일치 검사를 `StructuredOutputError`로, `ai_menu_agent.rs` 연결 실패 추정치 검사를 성공 호출이 사용량을 보고하게 수정(가짜 OpenAI에 `usage_on_error`·마감 기록, 가짜 Gemini에 `usage_missing` 추가). SQLite·PostgreSQL 각 339개 통과.
- 보류: 외부 연구 글·지역·마트 이름을 데이터로 구분하는 프롬프트 구분자(형식은 스키마가 강제해 영향 작음)

### Phase 113: 장보기 화면 — 50개 넘는 냉장고에 넣기, 추가·수정 실패 시 입력 유지, 단위 불일치 안내, 체크 접근성, 합치기 후보 NFC, 긴 단위, 장소 없음 안내, 회전 유지 (Android)
2026-12-15 장보기 화면 검토 결과입니다. 빈 입력 추가 방지·추가 폼 회전 유지·정렬 안정성·이동 원자성·장소 목록 변경 처리는 문제 없음.
- [x] **50개 넘는 냉장고에 넣기(높음)**: 구매 완료 51개 이상을 한 번에 보내 서버가 422(`too_long`)로 거절, `품목 값이 올바르지 않아요`만 보임 → 50개씩 나눠 차례로 보내고 일부만 성공하면 개수 안내, `too_long`·`too_short` 문구 추가
  - 결과: `ShoppingMoveChunks`(`ui/main/Phase113Policies.kt`)로 50개씩 차례로 보냄. 저장소 `moveShoppingItemsToInventory(…, syncAfter = false)`가 묶음마다 성공한 장보기 행을 기기에서 지우고, 목록·재고 동기화는 끝에 한 번(`syncAfterInventoryMove`). 한 묶음이 실패하면 멈추고 `N개 넣었고, 나머지 M개는 넣지 못했어요. {이유}`. `ValidationErrorMessages`에 목록 `too_long`(`품목은 한 번에 최대 50개까지 보낼 수 있어요.`)·`too_short`(`품목을 1개 이상 골라 주세요.`) 추가.
- [x] **추가·수정 실패 시 입력 유지(높음)**: 빠른 추가·수정 시트가 결과를 기다리지 않고 입력을 비우거나 닫아 오프라인·한도·길이 오류에 입력이 사라짐 → 성공했을 때만 비우거나 닫고, 길이 상한(이름 150·단위 30·메모 500)
  - 결과: 뷰모델 `createShoppingItem`·`updateShoppingItem`에 결과 콜백(성공 `null`, 실패 문구, Phase 92 `ItemEditSaveOutcome`과 같은 방식). 빠른 추가는 성공했을 때만 입력을 비우고(보내는 사이 바뀐 입력은 유지) 실패 문구를 입력칸 아래에 보여 줌, 보내는 중에는 다시 보내지 않음. 편집 시트는 성공했을 때만 닫고 실패하면 입력을 둔 채 버튼 위에 문구, 저장 중 버튼 비활성. 길이 상한은 서버(`routes/shopping_items.rs`: 이름 150·단위 30·메모 500 코드 포인트)와 같게 입력칸에서 코드 포인트 단위로 자름(`ShoppingInputLimits`).
- [x] **단위 불일치 안내(중간)**: `MERGE_UNIT_MISMATCH`에서 어떤 품목인지 모르고 이동 시트가 이미 닫혀 선택이 사라짐 → 성공 때만 닫고, 오류의 품목 이름을 안내하며 그 품목의 합치기를 끔
  - 결과: 이동 시트는 모두 성공했을 때만 닫음(`ShoppingMoveOutcome`). `409 MERGE_UNIT_MISMATCH`면 `ApiErrorBody.details.shopping_item_id`(이미 있는 `details` 사용, DTO 변경 없음)로 보내기 전 기억한 이름을 찾아 `'우유'는 단위가 달라 기존 품목에 합칠 수 없어요. …` 안내(`MergeUnitMismatch`), 열린 시트에서 그 품목의 합치기를 끔. 오류 문구는 시트 안 버튼 위에도 보임. 일부 묶음이 먼저 성공했으면 남은 품목만 시트에 남음.
- [x] **체크 접근성(중간)**: 행이 체크 역할·상태 없이 눌리고 안쪽 버튼이 따로 읽힘 → 행 전체를 체크 상자 역할로
  - 결과: 행을 `Modifier.toggleable(value = purchased, role = Role.Checkbox)`로 바꿔 체크 상자 역할·상태가 읽히고, 앞 동그라미는 설명 없는 아이콘(따로 초점 받지 않음). 행 전체 폭·최소 높이 48dp가 누르는 영역. 수정·삭제 버튼은 그대로 따로 읽힘.
- [x] **합치기 후보 NFC(중간)**: 같은 품목 찾기가 NFC를 쓰지 않아 예전에 분리형으로 저장된 이름이 후보에서 빠짐 → 이름 비교에 NFC
  - 결과: `SameItemMatcher.normalizeName`이 Phase 110 `KoreanText.nfc`를 먼저 적용 — 자모가 나뉜 형태로 저장된 이름도 같은 품목 후보에 나옴(등록 탭 합치기에도 같이 적용).
- [x] **긴 단위·수량 표기(낮음)**: 긴 단위가 이름을 밀어냄, 목록 `1 개`와 합치기 행 `1개` 표기가 다름 → 수량 표시 폭 제한·말줄임, 표기 통일
  - 결과: 목록 수량 표시를 `widthIn(max = 96.dp)`·한 줄 말줄임. 수량 표기는 붙여 쓰기(`1개`)로 통일 — `ItemLots.quantityLabel`을 목록(`ShoppingQuantityText`)·합치기 행·후보 문구(`candidateLabel`)가 같이 씀(단위가 비면 `개`).
- [x] **장소 없음 안내(낮음)**: 보관 장소가 없으면 `냉장고에 넣기` 버튼이 그냥 사라짐 → 버튼을 두고 장소를 먼저 추가하라고 안내
  - 결과: `냉장고에 넣기` 버튼을 항상 보이고, 보관 장소가 없으면 시트 대신 `보관 장소를 먼저 추가해 주세요…` 창(`MoveToInventoryEntry`). 합치기만 하는 경우도 막음 — 합칠 후보는 장소에 든 ACTIVE 품목뿐이라 장소가 없으면 후보도 없고, 시트는 장소 id 를 반드시 채워 보내므로 이쪽이 안전.
- [x] **회전 유지(낮음)**: 이동 시트·확인 창과 시트 안 선택이 회전에 사라짐 → `rememberSaveable`
  - 결과: 이동 시트 대상(`moveSnapshotIds`)·완료 비우기 확인 창·삭제 확인 대상(id 로 저장해 최신 목록에서 찾음)·장소 없음 창과 시트 안 기한·합치기 끔·고른 후보·오류 문구를 `rememberSaveable`로 저장(id 묶음은 `LongArray`, `MoveSheetStateCodec`).
- [x] **테스트**: JVM 단위 테스트, `testDebugUnitTest`·`assembleDebug`
  - 결과: `Phase113PoliciesTest` 13개·`Phase113ChunkedMoveTest` 2개(Robolectric·메모리 Room·MockWebServer, 120개를 50·50·20으로 보내고 두 번째 묶음 `409`에서 멈춤·남은 행 유지·`shopping_item_id` 읽기) 추가, `Phase92PoliciesTest` 수량 표기 기대값을 붙여 쓰기로 수정. 전체 `testDebugUnitTest` 601개 통과, `assembleDebug` 성공. 실기기 확인은 미실시.

### Phase 114: 설정 화면 — 카테고리·장소 편집 실패 시 입력 유지·길이 상한, 시트 안 상태 회전 유지, 되돌릴 수 없는 동작 확인, 구성원 수 표시, 접근성 (Android)
2026-12-15 가족·설정 화면 검토 결과입니다. 진단 하루 한도 문구·초대 공유·알림 기준일·카테고리 삭제 이동 대상·가구 전환 중 결과 무시·로그아웃 확인은 문제 없음. 구성원 목록·내보내기·방장 넘기기·가구 나가기 화면은 앱에 없음(서버 API만 있음 — 새 기능이라 별도 결정·화면 시안 필요).
- [x] **카테고리·장소 편집 실패 시 입력 유지(중간)**: 추가·수정 창이 서버 응답 전에 닫혀 중복 이름·길이 초과 오류에 입력이 사라짐, 이름 길이 상한 없음 → 성공했을 때만 닫고 오류는 창 안에, 카테고리 50자·장소 100자 상한
  - 결과: 카테고리·장소 추가·수정 콜백에 결과 콜백(`onResult: (String?) -> Unit`, Phase 93 프로필 시트·Phase 113 장보기 편집과 같은 방식)을 붙임. 뷰모델 `createCategory`·`updateCategory`·`createLocation`·`updateLocation`이 성공하면 `null`, 실패하면 `readableError` 문구(가구 정보가 없으면 `ItemEditSaveOutcome.NO_HOUSEHOLD_MESSAGE`)를 알리고, 창은 성공했을 때만 닫으며 실패 문구는 이름 칸 아래(`liveRegion`)에 보여 줌. 저장 중에는 저장 버튼을 막고, 저장 중 다른 대상 창을 열었으면 그 창은 닫지 않음(`EditorDialogResult`). 이름 칸은 `RegisterInputRules.limitCodePoints`로 카테고리 50·장소 100 코드 포인트까지만 받음(`SettingsNameLimits`, 서버 `routes/categories.rs` 1~50자·`routes/locations.rs` 1~100자와 같음). `냉장고` 탭 장소 시트도 같은 콜백을 씀.
- [x] **시트 안 상태 회전 유지(중간)**: 카테고리·장소 시트 안 창, 장소 삭제 방식 재선택, 의견 작성 중 제목·본문이 회전에 사라짐 → `rememberSaveable`, 객체 대신 id 저장
  - 결과: 카테고리 시트의 추가 창·수정 대상·삭제 대상, 장소 시트의 하위 추가 상위·추가 창·수정 대상·삭제 대상·`deleteNeedsStrategy`, 의견 시트의 분류·제목·본문을 `rememberSaveable`로 바꿈. 수정·삭제 대상은 id로 저장하고 지금 목록에서 다시 찾아(`SheetTargetLookup`), 그사이 지워졌으면 창을 닫음(하위 추가의 상위 장소가 사라져도 닫음). 카테고리·장소 편집 창의 이름·아이콘·색·유형·상위·실패 문구도 대상 id를 키로 `rememberSaveable`.
- [x] **되돌릴 수 없는 동작 확인(낮음)**: 진단 기록 `비우기`가 확인 없이 바로 지움, 의견 메모 삭제가 확인·진행 중 막기 없이 두 번 보내짐 → 확인 창, 진행 중 막기
  - 결과: 진단 기록 `비우기`는 `진단 기록을 비울까요?` 확인 창(건수 안내)을 거침. 의견 메모 삭제는 `메모를 삭제할까요?` 확인 창(id 저장·회전 유지)을 거치고, 뷰모델은 삭제 중인 id 집합(`InFlightIds`, `deletingFeatureRequestIds`)으로 같은 id 반복 요청을 무시하며 화면은 그동안 그 메모의 삭제 버튼을 막음.
- [x] **구성원 수 표시(낮음)**: 구성원 수를 모를 때 최근 활동 작성자 수로 대신 보여 나간 구성원까지 셈, 활동 `20건`이 전체처럼 보임 → 모르면 `–명`, `최근 20건`
  - 결과: 프로필 카드는 구성원 수를 모르면 `가족 –명`(활동 작성자 추정 제거), 메뉴 행은 `최근 N건`(`SettingsCountLabels`). 활동은 서버에서 최근 20건(`limit` 기본 20, 상한 100)만 받고 다른 곳에서 덧붙이지 않아 활동 시트의 `take(30)`은 쓰이지 않는 코드라 지움.
- [x] **접근성(낮음)**: 알림 스위치 이름 없음, 행별 수정·삭제·위로·아래로 버튼에 항목 이름 없음, 색상 견본 역할·선택 상태 없음 → 스위치 행 토글 역할, 버튼 설명에 이름, 견본에 라디오 역할
  - 결과: 알림 시트의 `유통기한 임박 알림`·`만료된 품목도 알림에 포함` 행을 `toggleable(role = Role.Switch)`로 묶고 스위치는 `onCheckedChange = null`(행 제목이 스위치 이름, 행 어디를 눌러도 토글). 카테고리·장소 행의 위로·아래로·하위 추가·수정·삭제 버튼과 의견 메모 삭제 버튼 설명에 항목 이름을 넣음(`RowActionLabels`, 예: `채소 수정`·`메모 '…' 삭제`, 마지막 장소는 삭제 불가 이유 포함). 카테고리 색상 견본은 `selectable(role = Role.RadioButton)`·`selected`·색 이름 설명, 묶음은 `selectableGroup`.
- [x] **테스트**: JVM 단위 테스트, `testDebugUnitTest`·`assembleDebug`
  - 결과: `Phase114PoliciesTest` 10개·`Phase114InFlightIdsTest` 3개 추가(전체 614개 통과), `assembleDebug` 성공.
- 보류: 구성원 관리 화면(구성원 목록·내보내기·방장 넘기기·가구 나가기 — 사용자 결정·Stitch 시안 필요), 가구 전환 뒤 늦게 뜨는 성공 알림
  - 결과(Phase 156): 구성원 관리 화면(구성원 목록·내보내기·방장 넘기기·가구 나가기)을 Phase 156에서 구현함(사용자 위임 결정·Stitch 시안 `da2142f6fdce4a9c92881d603091548e`). 가구 전환 뒤 늦게 뜨는 성공 알림은 그대로 보류.

### Phase 115: 오늘 메뉴 — 빈 추천 결과, 사라진 선택 품목 재시도, 실패 문구·상태 코드, 가구 전환 뒤 진행 표시, 열 수 없는 링크, 긴 제목 (Android·서버)
2026-12-15 오늘 메뉴 화면 검토 결과입니다. 진행 확인 주기·시간 초과·404·두 번 누름·부족 재료 장보기 추가·링크 안전성·기본 접근성은 문제 없음.
- [x] **빈 추천 결과(중간)**: 일반 요청에서 메뉴가 0개여도 성공으로 저장돼 하루 횟수를 쓰고 `0가지를 추천했습니다` 뒤 빈 화면 → 서버는 메뉴 0개를 실패(횟수 미차감)로, 앱은 0개 성공을 실패 안내로
  - 결과: 서버 `ensure_fridge_only_menus`가 일반 요청의 최종 메뉴 0개를 `422 NO_MENU_FOUND`(`details`: `fridge_only=false`·`quota_consumed=false`)로 실패시켜 냉장고 전용과 같이 `FAILED` 기록·일일 한도 미차감·사용량 기록(stub·워커·고속 파이프라인 모두, 동기 `422`·비동기 `FAILED`). 저장 직전 `validate_for_storage`도 메뉴 0개를 거절(일반 `NO_MENU_FOUND`·냉장고 전용 `NO_FRIDGE_ONLY_MENU_FOUND`). 앱은 `SUCCEEDED`인데 메뉴가 0개면 `추천할 메뉴를 찾지 못했어요. 조건을 바꿔 다시 시도해 주세요.`를 보여 주고 방금 완료 추천으로 고르지 않음.
- [x] **사라진 선택 품목 재시도(중간)**: 다른 구성원이 쓴 품목이 선택에 남아 `INVALID_SELECTED_ITEMS`가 반복 → 이 오류·`EMPTY_FRIDGE_INVENTORY`면 품목 목록을 새로 받아 선택 정리
  - 결과: 두 오류 코드면(`Phase115MenuFailure.shouldRefreshItems`) 품목을 새로 받아(`syncItems`) 기기 목록을 맞추고, 다음 요청 때 기존 정리 단계(`sanitizeSelectedItemIds`)가 사라진 id를 뺌.
- [x] **실패 문구·상태 코드(중간)**: 실패를 항상 `HTTP 502`로 표시, 서버 설정 안내(환경 변수 이름)를 사용자에게 그대로 보여 줌 → 오류 코드별 사용자 문구와 실제 상태, 서버 원문은 진단 기록에만
  - 결과: `Phase115MenuFailure`에 코드별 사용자 문구(`AI_NOT_CONFIGURED`·`AI_AUTH_ERROR`·`AI_RATE_LIMITED`·`AI_TIMEOUT`·`AI_RECOMMENDATION_FAILED`·`AI_JOB_STALE`·`NO_FRIDGE_ONLY_MENU_FOUND`·`NO_MENU_FOUND`·`AI_FREE_QUOTA_EXHAUSTED`·`AI_DAILY_LIMIT_REACHED`, 환경 변수·제공자 이름 없음)와 서버와 같은 코드별 상태(`503`·`502`·`429`·`504`·`422`·`400`). 비동기 `FAILED`·HTTP 오류 모두 화면 요약을 사용자 문구로 바꾸고 서버 문구는 진단 `hint`(`서버 메시지: …`)에만. 정상 결과(메뉴 없음·한도·선택 품목 오류)는 알림 문구와 오류 카드에 `HTTP` 배지 없이 표시(`DiagnosticErrorBannerCard(showBadge)`).
- [x] **가구 전환 뒤 진행 표시(낮음)**: 추천 중 다른 가구로 갔다 돌아오면 진행 카드가 사라짐 → 돌아온 가구에 남은 작업이 있으면 이어서 확인
  - 결과: `switchHousehold` 끝에서 그 가구에 기억된 진행 중 추천(`pendingMenuRecommendation.resumeIdFor`)이 있으면 이어서 확인(`resumePendingMenuRecommendationOnStart`). 취소된 이전 작업의 `finally`가 새 작업의 진행 표시를 지우지 않도록 작업 번호(`menuGenerationSeq`)가 같을 때만 표시를 끔.
- [x] **열 수 없는 링크(낮음)**: 안전하지 않은 주소도 링크처럼 보이지만 눌러도 반응 없음 → 안전한 주소일 때만 링크 표시
  - 결과: 레시피 링크 행과 가격 행의 누르기·링크 아이콘을 `isSafeExternalWebUrl`(http/https·호스트 있음)일 때만 표시(`Phase115LinkPolicy.linkOrNull`).
- [x] **긴 제목·재료 이름(낮음)**: 메뉴 제목이 펼쳐도 2줄에서 잘림, 긴 재료 이름이 수량·D-day를 밀어냄 → 펼치면 전체 제목, 재료 이름 말줄임
  - 결과: 메뉴 제목은 접혔을 때만 2줄, 펼치면 제한 없음. `AvailableIngredientChip` 재료 이름에 `weight(1f, fill = false)`·2줄·말줄임.
- [x] **테스트**: 서버 테스트(SQLite·PostgreSQL), Android JVM 단위 테스트
  - 결과: 서버 3개 추가(`ai_menu_agent.rs` 2·`ai_menu_api.rs` 1), 빈 성공을 기대하던 2개를 메뉴 1개로 수정(의도 유지) — SQLite·PostgreSQL 각 342개 통과, `fmt`·`clippy` 통과. Android `Phase115PoliciesTest` 8개 추가(전체 609개 통과), `assembleDebug` 성공.

### Phase 116: Phase 106~115 회귀 검토 보완 — 저장 중 회전 뒤 중복 생성, 수정 시트 사진 저장 상태 크기, AI 재료 이름 줄바꿈 (Android·서버)
2026-12-15 Phase 106~115 회귀 검토 결과입니다. 심각한 회귀는 없음(텍스트 정규화가 아이디·초대 코드·사진 키·이모지에 영향 없음, 사용량 이중 기록 없음, 장보기 잠금 순서·나눠 넣기·제출 문 정상).
- [x] **저장 중 회전 뒤 중복 생성(낮음~중간)**: 장보기 추가·수정, 카테고리·장소 추가 창이 결과 콜백을 기다리는 사이 화면을 돌리면 복원된 창이 열린 채 저장 버튼이 다시 켜져 한 번 더 누르면 중복 생성 → 진행 중 표시를 뷰모델에 두어 회전 뒤에도 버튼을 막고, 결과가 오면 복원된 창도 닫힘
  - 결과: 순수 클래스 `SaveRequestTracker`(`ui/main/Phase116Policies.kt`)가 저장 이름별 진행 중 집합(`inFlight: StateFlow<Set<String>>`)과 마지막 결과(`results: StateFlow<Map<String, SaveResult>>`, 요청마다 커지는 번호 `token`·실패 문구)를 가짐. 이름은 `SaveKeys` — `shopping-quick-add`·`shopping-create`·`shopping-update:<id>`·`category-create`·`category-update:<id>`·`location-create`·`location-update:<id>`(장소 추가는 창 안에서 상위를 바꿀 수 있어 상위와 상관없이 하나). 뷰모델 `createShoppingItem`·`updateShoppingItem`·`createCategory`·`updateCategory`·`createLocation`·`updateLocation`은 `launchSave`로 같은 이름이 진행 중이면 무시(두 번째 요청 없음), 결과를 남기고 기존 `onResult`도 부름(취소면 진행 중 표시만 해제). 화면은 저장 버튼을 그 이름이 진행 중일 때 막고(뷰모델 상태라 회전 뒤에도 막힘), 저장을 눌렀는지(`awaitingResult`, 빠른 추가는 보낸 입력)를 `rememberSaveable`로 저장해 `SaveResultEffect`(`LaunchedEffect`)가 결과를 한 번 반영(성공이면 닫기·빠른 추가 입력 비우기, 실패면 문구)한 뒤 지움(`consumeSaveResult`). 기다리지 않는 창(닫았다 다시 연 창)은 결과를 반영하지 않고 지우기만 하며, 새 요청을 시작하면 이전 결과는 지움. 화면 콜백은 결과 콜백 인자를 없애고 저장 상태(`SaveRequestUiState`)를 받음. Phase 113·114 동작(성공 때만 닫기·입력 유지·창 안 문구·보내는 사이 바뀐 빠른 추가 입력 유지)은 그대로.
- [x] **수정 시트 사진 저장 상태 크기(낮음)**: 새 사진을 최대 400KB까지 저장 상태에 넣어 다른 상태와 합쳐 Android 저장 상태 한도(약 1MB)를 넘으면 백그라운드 전환 때 앱이 죽을 수 있음 → 사진은 캐시 파일에 두고 경로만 저장(또는 100KB 상한)
  - 결과: 캐시 파일 방식. `EditSheetPhotoFiles`(`core/media`)가 새 사진을 `cache/edit_sheet_photos/<키>-detail.webp`·`<키>-thumb.webp`로 쓰고(임시 파일 뒤 이름 바꾸기, 이미 있으면 다시 쓰지 않음) 저장 상태에는 64자 키(두 사진 바이트의 SHA-256)만 넣음. 복원할 때 파일을 읽고 하나라도 없거나 키 형식이 다르면 새 사진만 빠짐. 사진을 바꾸거나 지울 때, 시트가 저장·취소로 닫힐 때 그 사진 파일을 지우고, 회전·시스템 종료로 활동이 없어지는 중이면 복원에 쓰이므로 남김(`shouldDeleteOnDispose`). 하루 지난 파일은 앱 시작 때 `CameraTempFiles.cleanupStale` 옆에서 정리. `EditSheetPhotoSaving`의 400KB 상한(`MAX_SAVED_BYTES`)은 없애고 두 사진이 모두 있을 때만 저장.
- [x] **AI 재료 이름 줄바꿈(낮음, 서버)**: Phase 109 이후 AI가 만든 부족 재료 이름에 줄바꿈·탭이 있으면 장보기 추가 전체가 422 → 사용자 입력이 아닌 AI 생성 이름은 제어 문자를 공백으로 바꿔 저장
  - 결과: `text::sanitize_generated_line` 추가 — 제어 문자(`char::is_control`)를 공백으로 바꾸고 이어진 공백을 한 칸으로(제어 문자가 없으면 그대로). `MissingIngredientShoppingEntry::from_value`의 이름만 이 함수를 거친 뒤 기존 정규화·한 줄 검사·길이 검사(`strip_required(…, generated = true)`). 요청 경로 확인: `POST .../add-to-shopping`의 이름은 앱이 추천 결과의 부족 재료 이름(`MissingIngredient.name`)을 그대로 돌려보내는 값이라 이 경로만 바꿈. 단위(앱이 `개` 고정)·메모(여러 줄 허용)와 직접 입력 `POST /shopping-items`는 Phase 109 규칙 그대로 거절. 제어 문자만 있는 이름은 빈 값으로 `422`.
- [x] **테스트**: 서버 테스트(SQLite·PostgreSQL), Android JVM 단위 테스트
  - 결과: 서버 `tests/phase116.rs` 1개·`text::tests` 1개 추가 — SQLite·PostgreSQL 각 344개 통과, `fmt`·`clippy` 통과. Android `Phase116SaveRequestTrackerTest` 6개·`Phase116EditSheetPhotoFilesTest` 4개 추가, `Phase108PoliciesTest` 사진 저장 기대값을 상한 없음으로 수정 — 전체 `testDebugUnitTest` 632개 통과, `assembleDebug` 성공. 실기기 회전 확인은 미실시.

### Phase 117: 묶음 화면 — 동작 두 번 누름·진행 표시, 실패 시 창 유지, 회전 유지, 소비량 반올림, 오래된 묶음 수량, 묶음 추가 404, 날짜 범위, 접근성 (Android)
2026-12-15 묶음(lot) 화면 검토 결과입니다. 선입선출 순서·반올림 규칙·초과 소비 입력 제한·개봉일 KST·다른 구성원이 처리한 품목 동기화는 문제 없음.
- [x] **묶음 동작 두 번 누름·진행 표시(높음)**: `남은 양 기록`·개봉·수정·폐기가 진행 중에도 눌려 두 번째 요청이 409 오류나 빈 소비 기록을 남김 → 묶음별 진행 중 표시로 버튼 막기
  - 결과: 뷰모델에 묶음별 진행 중 표시(`InFlightKeys`, 이름 `"$itemId:$lotId"`, `inFlightLotActions: StateFlow`)를 두고 `runLotAction`이 같은 묶음이 진행 중이면 요청을 무시함(남은 양 기록·개봉·수정·폐기 공용). 서버 응답이 오면 바로 풀고(이력 새로고침을 기다리지 않음) 한 번만 풀어 다음 요청 표시를 지우지 않음. 화면은 그동안 그 묶음의 `남은 양 기록` 버튼과 개봉·수정·폐기 동작, 열린 창의 확인 버튼을 막음(`ItemLotCallbacks.busyLots`).
- [x] **실패 시 창 유지(높음)**: 개봉·수정·폐기·추가 창이 서버 응답 전에 닫혀 실패하면 입력이 사라짐 → 성공했을 때만 닫고 오류는 창 안에
  - 결과: 개봉·수정·폐기·추가 창을 Phase 116 방식으로 바꿈 — 저장 이름 `lot-open:<lotId>`·`lot-edit:<lotId>`·`lot-discard:<lotId>`·`lot-add:<itemId>`(`LotActionKeys`)로 `SaveRequestTracker`에 진행 중·결과를 남기고, 창은 저장을 눌렀는지(`awaiting`, `rememberSaveable`)와 `SaveResultEffect`로 성공이면 닫고 실패면 창 안 문구(`liveRegion`)를 보여 줌(회전 뒤 다시 만든 창도 같음). 저장 중에는 확인 버튼을 막고 `개봉 중…` 등으로 표시. 폐기 확인 창은 `LotDiscardDialog`로 분리(성공 때 펼친 묶음도 닫음). 수정에서 바뀐 것이 없으면 보내지 않고 닫음.
- [x] **회전 유지(중간)**: 묶음 창·입력과 카드 입력이 회전에 사라짐 → `rememberSaveable`, 묶음은 id로 찾기
  - 결과: 묶음 섹션의 펼침·선택 묶음·개봉/수정/폐기 대상·추가 창 표시, 개봉·수정·추가 창의 입력과 실패 문구, 먹고 남긴 양 카드의 프리셋·먹은 양·남은 양·메모를 `rememberSaveable`로 바꿈. 창 대상은 묶음 id(`Long?`)로 저장하고 지금 목록에서 다시 찾아(`LotTargetLookup`) 그사이 사라졌으면 창을 닫음(선택 묶음도 해제).
- [x] **소비량 반올림(중간)**: 남은 양을 소수 2자리로 반올림하지 않아 0.004처럼 실제로는 변화 없는 소비가 가능하고, 다 먹은 경우에도 일부 기록 문구 → 반올림 값으로 검사·전송·문구
  - 결과: `ConsumeAmountPlan.plan`이 남은 양을 `ConsumePresets.round2`로 반올림하고 반올림한 먹은 양이 0보다 클 때만 기록 가능(0.004 소비 불가). 카드는 반올림 값을 보내고, 뷰모델 `consumeItemLot`도 보내기 전 다시 반올림(`roundedRemaining`)해 그 값으로 문구를 정함(0이면 `묶음을 다 먹었어요.`).
- [x] **오래된 묶음 수량(중간)**: 다른 구성원이 먼저 줄인 묶음에 `INVALID_REMAINING_QUANTITY`·`INVALID_OPEN_QUANTITY` 422가 와도 목록을 새로 받지 않음 → 이 오류면 품목 다시 받기
  - 결과: `refreshItemsIfStale`이 `404`·`409`에 더해 `422`이고 코드가 `INVALID_REMAINING_QUANTITY`·`INVALID_OPEN_QUANTITY`면 품목을 다시 받음(`LotStaleErrors.shouldSync`). 같은 오류 본문을 화면 문구가 다시 읽으므로 `extractErrorBody`는 본문을 소비하지 않고 읽게 바꿈(버퍼 복사).
- [x] **묶음 추가 404(중간)**: 다른 구성원이 지운 품목에 묶음 추가·합치기가 계속 404 → 묶음 추가도 오래된 상태면 다시 받기
  - 결과: 저장소 `addItemLot`을 `refreshItemsIfStale`로 감싸 `404`(지워진 품목)면 목록을 다시 받음. 등록 탭 합치기 반복(`submitMergeIntoItem`)도 같은 함수를 써서 `404`면 동기화되어 오래된 합치기 카드가 사라짐.
- [x] **날짜 범위(낮음)**: 묶음 날짜 입력이 1900~9999 밖도 받아 서버에서야 거절 → 앱에서 먼저 막고 안내
  - 결과: `ItemLots.parseDate`가 1900-01-01~9999-12-31 밖이면 `null`. 묶음 개봉·추가·수정·등록 행 검증은 형식은 맞지만 범위 밖이면 `1900-01-01~9999-12-31 사이 날짜를 입력해 주세요.`(`dateErrorMessage`, 등록 행은 `N번째 묶음: ` 접두), 날짜 칸도 빨간 표시와 같은 안내를 보여 줌.
- [x] **묶음 행 접근성(낮음)**: 행이 역할·상태 없이 눌리고 메모가 따로 읽힘 → 버튼 역할·펼침 상태·메모 합치기
  - 결과: 묶음 행과 메모를 한 덩어리로 묶어 `clickable(role = Role.Button, onClickLabel = 묶음 작업 열기/닫기)`·`semantics(mergeDescendants = true) { stateDescription = 펼침/접힘(, 처리 중) }`(`LotRowA11y`). 막힌 개봉·수정·폐기 글자는 흐린 색.
- [x] **테스트**: JVM 단위 테스트, `testDebugUnitTest`·`assembleDebug`
  - 결과: `Phase117PoliciesTest` 9개·`Phase117InFlightKeysTest` 3개 추가(전체 644개 통과), `assembleDebug` 성공. 실기기 회전·읽기 화면 확인은 미실시.

### Phase 118: 수량 기록 정확도 — 소비 0 기록, 수량 줄이기 묶음 기록, 일부 개봉 처음 수량, 합치기 오류 위치, 월별 통계 기준 문서화 (서버)
2026-12-15 품목·묶음 수량 검토 결과입니다. 수량 합계·대표 기한 불변식, 선입선출 소비, 동시 소비 행 잠금, 소수 비교, 활동 기록 숫자 형식, 묶음 없는 예전 품목 처리는 문제 없음.
- [x] **소비 0 기록(낮음)**: 남은 양이 지금과 같아 실제 소비가 0이어도 `CONSUMED` 활동을 남기고 메모를 덮어씀 → 소비량 0이면 아무것도 바꾸지 않고 현재 상태 반환
  - 결과: 품목 소비(FIFO, `consume_item_fifo`)·묶음 소비(`consume_single_lot`, 품목 소비 `lot_id` 포함)에서 반올림한 소비량이 0이고 지금 수량이 0보다 크면 묶음·품목을 저장하지 않고 활동도 남기지 않은 채 현재 상태를 `200`으로 돌려줌(메모·`updated_at` 그대로). 수량 0인 묶음·품목의 전량 소비는 기존대로.
- [x] **수량 줄이기 묶음 기록(낮음)**: 묶음 여러 개 품목의 수량을 PATCH로 줄이면 묶음이 조용히 소비 처리되고 활동에 어떤 묶음인지 없음 → `UPDATED` 활동에 차감한 묶음 목록
  - 결과: `apply_item_patch_to_lots`가 FIFO 차감 내역(`Vec<LotUsage>`)을 돌려주고, 품목 PATCH 활동 상세에 `lots: [{"lot_id", "consumed", "remaining"}]`(`CONSUMED`와 같은 형식)를 넣음. 같은 요청에서 장소도 바꾸면 활동 이름은 기존대로 `MOVED`. 묶음 1개 품목·수량 증가에는 넣지 않음(기존 형식 그대로).
- [x] **일부 개봉 처음 수량(낮음)**: 일부만 개봉해 묶음을 나누면 원래 묶음의 처음 수량이 그대로라 먹지 않았는데 줄어든 것처럼 보임 → 원래 묶음 처음 수량도 나눈 만큼 줄임
  - 결과: 묶음 나누기에서 원래 묶음 `initial_quantity = q2(max(initial_quantity - 개봉 수량, 남은 수량))`. 품목 `initial_quantity`는 그대로(품목 합계는 변하지 않음).
- [x] **합치기 오류 위치(낮음)**: 장보기에서 합치기로 수량 상한을 넘으면 오류 위치가 `body.quantity`로 나옴 → 실제 `body.items[i]` 위치
  - 결과: `add_lot_to_item`이 합계 상한 오류 위치를 인자로 받음(`merge_into_item`의 `check_expiry_allowed`와 같은 방식). 장보기 입고 합치기는 `["body","items",i,"quantity"]`, 묶음 추가 라우트는 그대로 `["body","quantity"]`.
- [x] **월별 통계 기준(중간, 문서)**: 통계는 품목의 마지막 처리(소비·폐기) 기준이라 묶음 일부 폐기·일부 소비가 반영되지 않음 → 현재 기준을 문서에 명시(묶음 단위 통계는 사용자 결정으로 보류)
  - 결과: `06-item-lots.md` 2절 규칙 4와 API 명세 `/items/stats` 설명에 집계 기준(`items.status`의 `CONSUMED`·`DISCARDED`로 품목 1건, 월은 `COALESCE(finished_at, updated_at)`, 묶음 일부 처리 미반영, 묶음 단위 통계 보류)을 적음. 코드 변경 없음.
- [x] **테스트**: 서버 테스트(SQLite·PostgreSQL)
  - 결과: `item_lots.rs`에 3개 추가(`patch_lowering_quantity_records_deducted_lots`·`partial_open_split_reduces_original_initial_quantity`·`merge_overflow_reports_request_item_location`), `finished_items_expiry_none_and_quantity_rounding`에 소비 0(품목·묶음) 활동 없음·메모·`updated_at` 그대로 검사 추가. SQLite·PostgreSQL 각 347개 통과.
- 보류: 묶음 단위 월별 통계(정의 변경 — 사용자 결정 필요), 끝난 품목 PATCH의 수량·기한 변경 허용(기존 의도)

### Phase 119: 로그·개인정보 — 동기 AI 오류의 공급자 원문, AI 작업 요청 id, 워커 로그 설정, 메뉴 이름 로그, 오류 원문 정리, 패닉 로그, 중복 키 오류 수준 (서버·워커)
2026-12-15 로그·개인정보 점검 결과입니다. Rust 로그에 비밀번호·토큰·가입·초대 코드·IP 없음, 요청 로그는 경로·상태·시간·요청 id만, Caddy 접근 로그 꺼짐, 500 응답에 내부 정보 없음, 공급자 키는 헤더로만 전송.
- [x] **동기 AI 오류의 공급자 원문(중간)**: 동기 추천 실패 응답 `details.hint`에 공급자 오류 원문(가림 규칙이 Gemini `AIza…` 키·가려진 OpenAI 키 형식을 놓침)이 그대로 → 응답에서 `hint` 등 내부 값 제거(로그에만), 가림 규칙에 `AIza…` 추가
  - 결과: 동기 추천이 돌려주는 AI 오류(`AppError` 업무 오류)에서 `details.hint`(공급자 오류 원문)·`error_type`·`model`을 빼고(`client_facing_ai_error`, 비동기 Phase 85·워커 Phase 86과 같은 규칙) `stage`·`elapsed_ms` 등은 유지. 원문은 `mark_failed`가 가려서(500자) 로그에만 남김. 가림 규칙(`scrub_error_hint`)에 Gemini 키 `AIza[0-9A-Za-z_-]{20,}`와 가려진 OpenAI 키(`sk-proj-****abcd`, `sk-[A-Za-z0-9_*-]{4,}`) 추가. 내부 분류 결과(`classify_ai_exception`)의 `hint`는 그대로라 기존 단위 테스트는 변경 없음.
- [x] **AI 작업 요청 id(중간)**: 백그라운드 AI 작업 로그에 요청 id·추천 id가 없어 동시에 돈 작업을 구분 못 함, 워커 호출에 `X-Request-ID` 없음 → 작업을 요청 id 범위·추적 구간으로 실행, 워커에 요청 id 전달·로그에 포함
  - 결과: 동기·비동기 AI 작업을 띄우기 전에 요청 id를 잡아 `REQUEST_ID.scope` 안에서, `ai_job` 추적 구간(`recommendation_id`·`request_id`, `.instrument`)으로 실행(`spawn_ai_job`). Rust→워커 호출에 `X-Request-ID`를 실음(요청 id가 있을 때만). 워커는 헤더를 Rust와 같은 문자 규칙(영숫자·`._-`, 4~64자)으로 받아(아니면 `-`) 실패 로그(`logger.warning`·`logger.exception`)에 `[request_id=…]`로 남김.
- [x] **워커 로그 설정(중간)**: 워커에 로그 설정이 없어 info 로그가 버려지고 나머지도 수준·이름 없이 출력 → `logging.basicConfig`
  - 결과: `app/worker.py`를 불러올 때 루트 로거에 처리기가 없으면 `logging.basicConfig(level=LOG_LEVEL(기본 INFO), format="%(asctime)s %(levelname)s %(name)s %(message)s")`. 운영 compose는 `LOG_LEVEL`을 넘기지 않아(Phase 106 키 목록 유지) INFO. 사용자 내용은 로그에 넣지 않음.
- [x] **메뉴 이름 로그(낮음)**: 냉장고만 모드에서 버린 메뉴 이름(가구 재고 기반)을 info로 기록 → 개수·순번만
  - 결과: 냉장고만 모드에서 버린 메뉴는 이름 대신 순번(`dropped menu #N`)과 판정 값만 info로 남김.
- [x] **오류 원문 정리(낮음)**: 공급자 오류 원문을 가림·길이 제한 없이 로그에 남김(프록시 HTML 전체 등) → 가림·500자 제한
  - 결과: 파이프라인 실패 로그(`{e}`)·워커 인증 오류 힌트 로그·작업 실패 힌트 로그(`mark_failed`)에 `scrub_error_hint(…, 500)` 적용. `openai_status_error`는 JSON이 아닌 본문(프록시 HTML 등)이나 통째 직렬화한 본문을 500자(`OPENAI_ERROR_MESSAGE_MAX_CHARS`)로 자름.
- [x] **패닉 로그(낮음)**: 처리기 패닉의 내용이 로그에 없음, AI 작업 패닉 이중 기록 → 패닉 내용 포함, 중복 제거
  - 결과: 처리기 패닉(`panic_response`)은 패닉 내용(`&str`·`String`, 공용 `panic_message`)을 `handler panicked: …`로 로그에 남김. 응답은 지금처럼 일반 500(`details.error_type`도 `Exception` 그대로). AI 작업 실패 시 내부 오류를 다시 남기던 두 번째 로그를 지움(`AppError::internal`이 이미 기록).
- [x] **중복 키 오류 수준(낮음)**: 처리되는 중복 키 충돌도 ERROR로 기록 → 중복 키는 debug
  - 결과: `From<sqlx::Error>`가 중복 키 충돌(`is_unique_violation`)이면 debug로만 남기고, 응답·`internal_message`(호출한 쪽의 `is_unique_violation` 판정)는 그대로.
- [x] **워커 대체 사유(낮음)**: 워커 실패 후 대체할 때 단계·힌트가 빠져 원인을 알 수 없음 → 가린 단계·힌트를 로그 사유에
  - 결과: fast 대체 사유(로그 전용)에 워커가 보고한 `details.stage`·`details.hint`를 가려 붙이고(각 200자) 전체를 500자로 제한.
- [x] **테스트**: 서버 테스트(SQLite·PostgreSQL), 워커 ruff·pytest
  - 결과: 서버 8개 추가(`tests/phase119.rs` 4, `ai_py_worker.rs` 3, `ai_menu_api.rs` 1, 테스트 문서 3.42절). 기존 테스트 수정 없음(`ai_menu_api.rs`에 동기 응답의 `hint`를 확인하는 테스트는 없었음). SQLite·PostgreSQL 각 355개 통과. 워커 2개 추가(`test_ai_worker.py`), ruff 통과, 워커 pytest 60개 통과.

### Phase 120: 앱 성능 — 사진 캐시·크기 맞춤 디코딩, 사진 요청 취소, 실패 사진 재요청, DNS 대체 순서, 백그라운드 수집, 품목 변환 스레드, 내려받기 진행 갱신 (Android)
2026-12-15 Android 성능 점검 결과입니다. OkHttp 단일 클라이언트·시작 작업 비차단·지연 목록·기억된 필터·진단 기록 상한은 문제 없음.
- [x] **사진 캐시·크기 맞춤 디코딩(높음)**: 메모리 16MB 캐시만 있고 디스크 캐시가 없어 스크롤마다 다시 받음, 원본 크기로 디코딩 → OkHttp 디스크 캐시(50MB, 서버 `private, max-age` 존중), 표시 크기에 맞춘 디코딩
  - 결과: 사진 전용 OkHttp 클라이언트(`@Named("media")`, 메인 클라이언트 `newBuilder()`로 연결 풀·Dispatcher·인증·DNS 공유)에 HTTP 디스크 캐시 `Cache(cacheDir/http, 50MB)`를 붙임 — 서버 `/media`는 `Cache-Control: private, max-age=3600`이고 OkHttp 캐시는 기기 전용이라 인증된 응답도 저장·1시간 재사용. 메인 클라이언트에 달면 캐시 헤더 없는 JSON 응답까지 디스크에 쓰여 사진 전용으로 분리. `RemoteWebpImage`가 표시 크기(목록 48dp·수정 시트 72dp·상세 화면 너비×190dp)를 받아 `inJustDecodeBounds`+`inSampleSize`(`ImageSampleSize`)로 디코딩, 메모리 캐시(16MB) 열쇠는 주소+크기. Coil 추가 없음.
- [x] **사진 요청 취소(높음)**: 블로킹 호출이라 화면에서 사라진 행의 내려받기가 끝까지 진행되어 빠른 스크롤에 요청이 몰림 → 취소 가능한 비동기 호출
  - 결과: `RemoteImageLoader`가 `call.enqueue`를 `suspendCancellableCoroutine`으로 감싸고 `invokeOnCancellation { call.cancel() }` — 행이 화면에서 사라져 `LaunchedEffect`가 취소되면 요청도 끊김. 디코딩은 `Dispatchers.Default`.
- [x] **실패 사진 재요청(중간)**: 403·404 사진을 행이 보일 때마다 다시 요청, 캐시가 로그아웃·가구 전환에도 남음 → 실패 주소 5분 기억, 로그아웃·가구 전환 때 캐시 비움
  - 결과: `FailedUrlRegistry`(5분)에 4xx 응답·디코딩 실패 주소를 기억해 그동안 다시 요청하지 않음(연결 문제·5xx는 기억 안 함). `MainViewModel.resetHouseholdScopedState`(가구 전환·내보내짐)와 `clearSession`(로그아웃·세션 만료)에서 `RemoteImageCache.clear()`(메모리 캐시·실패 기억), 로그아웃 때는 사진 HTTP 디스크 캐시도 `evictAll`.
- [x] **DNS 대체 순서(중간)**: 시스템 DNS 실패 시 DoH 두 곳을 차례로 기다린 뒤에야 기억해 둔 주소를 써 시작 연결 확인(8초)이 실패 → 기억한 주소를 먼저 쓰고 DoH는 갱신용, 바뀌었을 때만 저장
  - 결과: 조회 순서를 `ResilientDnsResolver`로 분리 — 시스템 DNS 실패 시 유효한(24시간) 마지막 정상 주소를 바로 돌려주고 DoH는 백그라운드 갱신(호스트별 1분에 한 번, 겹치지 않음). 기억한 주소가 없을 때만 DoH 두 곳을 동시에(각 연결·읽기 2초, 최대 2.5초 대기) 묻고 먼저 성공한 결과를 씀. SharedPreferences는 IP 묶음(순서 무시)이 바뀌었을 때만 쓰고, 같아도 저장 시각이 12시간(TTL 절반)보다 오래됐으면 시각만 새로 씀(주소가 그대로인 서버의 캐시가 24시간 뒤 사라지지 않게, `DnsPersistPolicy`).
- [x] **백그라운드 수집(중간)**: 앱이 백그라운드여도 화면 상태 수집·네트워크 변경 시 전체 동기화가 계속 → 수명 주기 인식 수집, 다시 연결 동기화는 앱이 보일 때만
  - 결과: `androidx.lifecycle:lifecycle-runtime-compose` 2.8.7(기존 lifecycle 버전) 추가, `MainActivity`의 화면 상태 수집을 모두 `collectAsStateWithLifecycle()`로 바꿈. 다시 연결 동기화는 `ReconnectSyncGate`로 `onAppStart`~`onAppStop` 사이에만 실행하고, 보이지 않는 동안 다시 연결되면 다음 `onAppStart`에서 한 번 실행.
- [x] **품목 변환 스레드(중간)**: DB 변경마다 수백 개 품목 변환(D-day·사진 주소)이 메인 스레드에서 → 기본 디스패처로, 사진 주소 기준은 한 번만 계산
  - 결과: `observeActiveItems`·`observeLocationTree`·`observeFlatLocations`·`observeCategories`·`observeShoppingItems`의 `.map {}` 뒤에 `.flowOn(Dispatchers.Default)`. 사진 주소 기준(API 주소 scheme·host·port)은 `private val mediaOrigin`(lazy)으로 한 번만 계산.
- [x] **내려받기 진행 갱신(낮음)**: 크기를 모르는 APK 내려받기에서 버퍼마다 진행 상태를 내보내 앱 전체가 계속 다시 그려짐 → 256KB·200ms마다
  - 결과: 크기를 모를 때 `DownloadProgressThrottle` — 마지막 내보내기 뒤 200ms가 지났고 256KB를 더 받았거나 1초가 지났을 때만 내보냄(초당 최대 5번, 느린 내려받기도 1초마다). 크기를 알면 지금처럼 백분율이 바뀔 때만.
- [x] **테스트**: JVM 단위 테스트, `testDebugUnitTest`·`assembleDebug`
  - 결과: `Phase120ImageCacheTest` 5개·`Phase120ResilientDnsTest` 8개·`Phase120ReconnectSyncGateTest` 3개·`Phase120DownloadProgressThrottleTest` 4개 추가(전체 664개 통과), `assembleDebug` 성공. 실기기 확인은 미실시.

### Phase 121: 앱 보안 소품목 — 초대 코드 클립보드, 외부 링크 https, 영상 화면 이동 범위, 인증 화면 캡처, 잠금 화면 알림, 릴리스 로그 (Android)
2026-12-15 Android 보안 점검 결과입니다. 높음·중간 없음. 딥 링크 없음, 외부에서 받은 인텐트로 로그아웃·가구 전환·링크 열기 불가, 진단 기록에 헤더·토큰·쿼리 없음, 앱 내 업데이트 해시·서명·호스트 검사, 내보낸 구성 요소 보호는 문제 없음.
- [x] **초대 코드 클립보드(낮음)**: 초대 코드를 민감 표시 없이 복사해 Android 13+ 미리보기·다른 앱에 노출 → 민감 클립 표시
  - 결과: 가족·설정 화면 초대 코드 `복사`가 Compose 클립보드 대신 `copySensitiveText`(`core/clipboard/SensitiveClipboard.kt`)로 플랫폼 `ClipboardManager`에 `ClipData`를 넣고 설명 extras에 민감 표시(API 33+ `ClipDescription.EXTRA_IS_SENSITIVE`, 이전 버전은 같은 값의 문자열 키 `android.content.extra.IS_SENSITIVE`, `SensitiveClipPolicy`)를 붙임. 복사에 실패하면 `복사했습니다` 안내를 띄우지 않음.
- [x] **외부 링크 https(낮음)**: AI가 준 `http` 레시피 링크를 그대로 외부 브라우저로 엶 → `https`로 올려서 열기
  - 결과: `toSafeExternalHttpsUrl`(`core/network/UrlSafety.kt`) — `https`는 그대로, `http`는 `https`로 올리고, 그 밖의 스킴·호스트 없음은 `null`. `isSafeExternalWebUrl`은 이 함수 기준, `Phase115LinkPolicy.linkOrNull`은 올린 주소를 돌려주고, 오늘 메뉴 화면의 외부 열기(`openExternalUrl`, 레시피·가격·유튜브 링크·플레이어 밖 링크 공용)가 올린 주소만 엶.
- [x] **영상 화면 이동 범위(낮음)**: 영상 플레이어 WebView 안에서 `*.google.com` 등 넓은 도메인으로 페이지 이동 가능 → 페이지 이동은 YouTube 도메인만, 그 밖은 외부 브라우저
  - 결과: `Phase121PlayerNavigation.decideNavigation` — 메인 프레임 이동은 `https`의 `youtube-nocookie.com`·`youtube.com`(하위 도메인 포함)만 WebView 안에서, 그 밖의 http/https는 사용자가 누른 경우(`hasGesture`)에만 외부 브라우저(안전한 열기 함수, `https`로 올림), 나머지는 막음. 하위 프레임 이동·리소스 요청(`allowSubresource`)은 기존 넓은 허용 목록(`YOUTUBE_PLAYER_ALLOWED_DOMAINS`) 유지.
- [x] **인증 화면 캡처(낮음)**: 가입 코드·비밀번호를 보이게 한 상태가 스크린샷·최근 앱 미리보기에 남을 수 있음 → 인증 화면에서 `FLAG_SECURE`
  - 결과: `AuthOnboardingScreen`이 로그아웃 상태(로그인·가입 입력 화면, `Phase121SecureAuthWindow.shouldSecure`)일 때 `findActivity()`로 찾은 액티비티 창에 `DisposableEffect`로 `FLAG_SECURE`를 켜고, 로그인되어 가구 설정 단계로 넘어가거나 화면을 떠나면 끔.
- [x] **잠금 화면 알림(낮음)**: 알림 공개 범위를 지정하지 않음 → 잠금 화면용 공개 버전(품목 이름 없이 개수만)
  - 결과: 유통기한 요약 알림에 `VISIBILITY_PRIVATE`와 공개 버전(`유통기한 알림` / `유통기한 임박 품목 N개`, `Phase121ExpiryPublicNotification`)을 붙임. 개수는 워커가 고른 알림 대상 품목 수.
- [x] **릴리스 로그(낮음)**: 릴리스에 예외 전체를 남기는 `Log.w` → 릴리스에서 `android.util.Log` 호출 제거 규칙
  - 결과: `proguard-rules.pro`에 `-assumenosideeffects class android.util.Log`(`v`·`d`·`i`·`w`) 추가, `e`는 유지. `assembleRelease`(R8) 성공.
- [x] **테스트**: JVM 단위 테스트, `testDebugUnitTest`·`assembleDebug`
  - 결과: `Phase121PoliciesTest` 5개(순수 JVM)·`Phase121AndroidTest` 2개(Robolectric) 추가, `AuthNetworkTest`·`Phase115PoliciesTest`의 `http` 기대값을 `https`로 갱신(전체 671개 통과), `assembleDebug` 성공.

### Phase 122: 문서를 코드와 맞춤 — AI 오류 상세, 재료 이름 규칙, 이동 개수 한도, 빠진 오류 코드, 잠금 남은 시간, 환경 변수 예시, 테스트 수 표 (문서)
2026-12-15 Phase 100~120 문서·코드 대조 결과입니다. 로드맵 구조(결과 줄·구현/등록 순서·병합 표시)와 새 오류 코드·날짜 범위·제어 문자 규칙 대부분은 일치.
- [x] **API 명세(중간)**: 동기 AI 오류 상세(Phase 119 이후 `stage`·`elapsed_ms`만), 공통 오류 예시의 `error_type`·`model`, 부족 재료 이름 제어 문자(Phase 116: 공백으로 바꿈), `move-to-inventory` 1~50개(`too_short`·`too_long`), `AI_RATE_LIMITED` 판정(상태 429), 추천 생성 행에 `NO_MENU_FOUND`, 빠진 오류 코드(`MENU_RECOMMENDATION_NOT_FOUND`·`INVALID_INBOX_KEY`·`CATEGORY_CODE_GENERATION_FAILED`), Phase 112·116·119 변경 이력, 표 행에 붙은 목록 줄 정리
  - 결과: `04-api-spec.md` — 공통 오류 예시에서 `error_type`·`model` 제거·작업 마감 `AI_TIMEOUT`은 빈 `details` 안내, AI 호출 오류 `details`를 `stage`·`elapsed_ms`로(`AI_NOT_CONFIGURED`는 `stage`만, `client_facing_ai_error`), 한 줄 필드 제어 문자 규칙은 부족 재료 단위만·부족 재료 이름은 Phase 116 공백 치환(`strip_required(generated)`), `move-to-inventory` `items` 1~50개(`too_short`·`too_long`, `loc ["body","items"]`), `AI_RATE_LIMITED`는 문구 `ratelimit`·`quota` 또는 HTTP 상태 `429`, 추천 생성 행에 `422 NO_MENU_FOUND`, 추천 상세·`add-to-shopping` `404 MENU_RECOMMENDATION_NOT_FOUND`, 진단·의견 조회 `401 INVALID_INBOX_KEY`, 카테고리 생성 `500 CATEGORY_CODE_GENERATION_FAILED`, 묶음 오류 코드(`INVALID_REMAINING_QUANTITY`·`INVALID_OPEN_QUANTITY`·`LOT_NOT_FOUND`)는 `06-item-lots.md` 안내, 변경 이력에 Phase 112·116·119·122 행, 표 행에 붙은 `2026-12-14` 목록 줄을 별도 행으로.
- [x] **기능 문서(낮음)**: 인증 문서에 계정 잠금 남은 시간(Phase 111 서버), 장보기 문서 표 행에 붙은 목록 줄
  - 결과: `01-auth-and-household.md` 계정 잠금에 남은 시간(문구의 분 — 올림·최소 1, `details.retry_after_seconds` 남은 초), `04-shopping-list.md` 변경 이력 Phase 16 행에 붙은 목록 줄을 별도 행으로. 두 문서 변경 이력 추가.
- [x] **환경 변수 예시(낮음)**: `.env.example`에 워커 `LOG_LEVEL` 안내, `MEDIA_MAX_*` 주석에 업로드 주소 발급 검사 포함
  - 결과: `server/.env.example` 워커 절에 주석 `# LOG_LEVEL=INFO`(`compose.prod.yml` `ai-worker`가 넘기지 않아 운영 워커는 기본 INFO), `MEDIA_MAX_*` 주석에 `photo-upload-url` `detail_size_bytes`·`thumb_size_bytes` 상한(Phase 108).
- [x] **Android 설정 문서(낮음)**: `targetSdk` 36
  - 결과: `02-android-setup.md` 최소 지원 SDK 항목을 `targetSdk = 36`·`compileSdk = 36`(`android/app/build.gradle.kts`)으로, 변경 이력 추가.
- [x] **테스트 전략 문서(낮음)**: 상단 표 단위·통합 테스트 수(77·278), 마이그레이션 `0016`까지, Phase 115 Android 수 표기(병합 전 브랜치 기준), Phase 111 서버 변경 이력
  - 결과: 2.1절 표 단위 77개·통합 278개(`server/src`·`server/tests`의 `#[test]`·`#[tokio::test]` 수, 합 355개)·마이그레이션 `0001`~`0016`(`server/src/db/migrate.rs`), Phase 115 Android 609개에 `병합 후 622` 표시(3.38절·변경 이력), Phase 111 서버 기록(`input_validation.rs` `retry_after_seconds` 검사), 상단 Phase 122 변경 이력.
- [x] **테스트**: 문서만 변경(코드 테스트 영향 없음)
  - 결과: 문서·`.env.example` 주석만 변경, 코드 변경 없음(테스트 실행 불필요).

### Phase 123: Phase 116~121 회귀 검토 보완 — 회전 시 수정 시트 새 사진 삭제, 처리 안 된 중복 키 로그, 사진 요청 동시 한도, https 올림 포트 (Android·서버)
2026-12-15 Phase 116~121 회귀 검토 결과입니다. 디스크 캐시 비우기 스레드·DoH 갱신 상한·다시 연결 동기화 문·수명 주기 수집·`flowOn` 순서·오류 본문 복사·AI 작업 요청 id·소비 0 응답·`FLAG_SECURE` 해제·R8 로그 제거는 문제 없음.
- [x] **회전 시 수정 시트 새 사진 삭제(중간~높음)**: Android 10 이상에서는 화면 정리 시점에 `isDestroyed`가 아직 거짓이라 회전 중에도 캐시 파일을 지워 복원 시 새 사진이 사라짐 → 구성 변경 중이면 먼저 보존, 시스템이 끝내지 않고 정리할 때도 보존
  - 결과: `EditSheetPhotoFiles.shouldDeleteOnDispose`를 `!changingConfigurations && (finishing || !activityDestroyed)`로 바꾸고, `activityDestroyed`에 `isDestroyed` 또는 수명 주기 `DESTROYED`를 넘김. 테스트에 Android 10+ 회전(`isDestroyed` 거짓·구성 변경) 경우 추가.
- [x] **처리 안 된 중복 키 로그(낮음~중간, 서버)**: Phase 119 이후 처리하지 않는 중복 키 충돌도 debug로만 남아 500의 원인을 알 수 없음 → 공통 변환은 경고 수준, 직접 처리하는 두 곳만 조용히
  - 결과: `From<sqlx::Error>`의 중복 키 기록을 `warn`으로(제약 이름만, 값 없음). 응답은 그대로 500 `DatabaseError`. 직접 처리하는 두 곳(가입·카테고리)도 변환 시점에 warn이 남음(Phase 126에서 그대로 두기로 함).
- [x] **사진 요청 동시 한도(낮음)**: 사진 클라이언트가 API와 같은 디스패처를 써 호스트당 16개 한도를 함께 씀 → 사진 전용 디스패처
  - 결과: `@Named("media")` 클라이언트에 전용 `Dispatcher`(호스트당 6개).
- [x] **https 올림 포트(낮음)**: `http://host:80`을 `https://host:80`으로 바꿔 연결 실패 → 80 포트는 지움
  - 결과: `toSafeExternalHttpsUrl`이 `http`의 80 포트는 지우고 다른 포트는 그대로. `Phase123UrlPortTest` 추가.
- [x] **테스트**: 서버 테스트(SQLite·PostgreSQL), Android JVM 단위 테스트
  - 결과: Android `testDebugUnitTest` 672개 통과·`assembleDebug` 성공, 서버 `cargo fmt --check`·`clippy -D warnings`·`cargo test` SQLite·PostgreSQL 각 355개 통과.

### Phase 124: AI 워커 — 다이소 호출 전체 시간·크기 상한, 이미지 계층 크기, 실행당 호출 수 상한, 기본 마감, 모델 출력 로그, 운영 stub 경고, 연결 끊김 로그 (워커·서버)
2026-12-15 Python AI 워커 검토 결과입니다. 본문 크기 제한 순서·토큰 상수 시간 비교·동시 실행 슬롯 해제·응답 스키마·호출별 마감 축소·오류 코드·전역 캐시 없음·SSRF·TLS·잠금 파일 고정·비루트 실행은 문제 없음.
- [x] **다이소 호출 전체 시간·크기 상한(중간)**: 단계별 시간 제한만 있어 서버가 조금씩 보내면 한 호출이 무한히 걸려 워커 슬롯을 계속 잡고, 큰 본문을 통째로 읽음 → 스트리밍으로 읽으며 전체 시간·256KB 상한, 넘으면 기존 대체 결과
  - 결과: `DaisoMcpClient`가 `client.stream("POST", …)`·`iter_bytes()`로 읽으며 256KB(`MAX_RESPONSE_BYTES`)를 넘거나 전체 시간(기존 호출 제한 = min(`DAISO_MCP_TIMEOUT_SECONDS`, 워커 마감 남은 시간 - 1.5초))이 지나면 멈추고 기존 대체 결과(`fallback: true`, 사유 문자열)를 돌려줌. 남은 한계: 조각 하나를 기다리는 시간은 여전히 단계별 제한(최대 같은 값)까지 걸릴 수 있음. 테스트용 `transport` 인자(`httpx.MockTransport`) 추가.
- [x] **이미지 계층 크기(중간)**: 의존성 설치 뒤 `chown -R`로 가상 환경 전체가 새 계층에 복사되어 이미지가 약 두 배 → `/app`은 root 소유·읽기 전용, 필요한 곳만 `COPY --chown`
  - 결과: `Dockerfile.worker`에서 `appuser`를 의존성 설치 전에 만들고 `chown -R`을 없앰(`/app`·가상 환경은 root 소유, 기본 권한으로 누구나 읽기). 워커는 `/app`에 쓰지 않아(`PYTHONDONTWRITEBYTECODE=1`, `uvicorn` 직접 실행, 임시 파일은 `/tmp`, 홈은 `/home/appuser`) `COPY --chown`할 곳이 없음. `USER appuser`·HEALTHCHECK 유지. 이 환경에 docker가 없어 이미지 빌드·크기는 확인하지 못함(배포 빌드에서 확인 필요).
- [x] **실행당 호출 수 상한(낮음)**: 재귀 한도가 그래프마다 따로라 하위 작업이 많으면 전체 호출 수가 마감까지 늘어남 → 실행당 LLM 호출 수 상한(20)
  - 결과: `_UsageCallback._before_call`이 실행(콜백)마다 호출 수를 세어 21번째 호출 시작 전에 `LlmCallLimitExceeded`를 던짐 → 기존 코드 `AI_RECURSION_LIMIT`(502). 상한은 새 환경 변수 없이 모듈 상수 `MAX_LLM_CALLS_PER_RUN = 20`(운영 설정·compose 변경 없음).
- [x] **기본 마감(낮음)**: 마감 없이 호출되면 전체 시간 제한이 없음(운영은 항상 마감 전달) → 기본 마감
  - 결과: `deadline_seconds`가 없으면 `2 × AI_MENU_TIMEOUT_SECONDS`(기본 150초, `default_deadline_seconds`)를 요청 수신 시각부터 적용. 마감이 있는 요청과 같이 SDK 재시도 0회·호출당 제한 축소가 적용됨(예전 "마감 없으면 이전 제한 유지" 테스트를 기본 마감 기준으로 수정).
- [x] **모델 출력 로그(낮음)**: 실패 시 전체 추적을 남겨 모델 출력(메뉴·재료 이름)이 로그에 들어감, 진단 모델 이름이 실제 쓴 모델과 다름 → 예외 종류와 가린 요약만, 추적은 DEBUG에서만, 실제 모델 이름
  - 결과: 워커 파이프라인 실패 로그를 `logger.exception`에서 `logger.error`(예외 종류 + `_scrub_error_hint` 요약)로 바꾸고 추적(`exc_info`)은 로거가 DEBUG일 때만 붙임. `_classify_ai_exception`에 `model` 인자를 추가해 워커는 Rust가 정한 버킷의 모델(`bucket_configs()[bucket].model_name`)을 `details.model`·`AI_MODEL_ERROR` 문구에 씀(인자가 없으면 이전처럼 `OPENAI_MODEL`).
- [x] **운영 stub 경고(낮음, 서버)**: 운영에서 `AI_MENU_MODE=stub`이 남아 있어도 경고 없이 고정 메뉴를 돌려줌 → 시작 시 경고
  - 결과: `Settings::production_security_warnings`가 운영(`APP_ENV != local`)에서 `AI_MENU_MODE`가 `stub`(대소문자·공백 무시)이면 경고를 추가 — 기존 경고와 같이 기동 시 `tracing::warn!`으로 남기고 기동은 막지 않음.
- [x] **연결 끊김 로그(낮음)**: 본문 읽는 중 연결이 끊기면 ERROR와 추적이 남음 → 조용히 처리
  - 결과: `_handle_run`이 본문 읽기 중 starlette `ClientDisconnect`를 잡아 INFO 한 줄만 남기고 `499 CLIENT_DISCONNECTED`(`details.usage: []`)로 끝냄. 동시 실행 슬롯은 바깥 `async with`가 그대로 해제.
- [x] **테스트**: 워커 ruff·pytest, 서버 테스트(SQLite·PostgreSQL)
  - 결과: `tests/test_ai_worker.py`에 9개 추가(다이소 크기·전체 시간·마감 상한·작은 응답, 호출 수 상한 2개, 기본 마감, 실패 로그, 연결 끊김) — 워커 CI 테스트 69개 통과(이전 60개), `ruff check` 통과, `tests/ai` 145개 통과(다이소 파싱 테스트를 `MockTransport`로 수정). 서버 `cargo fmt --check`·`clippy -D warnings` 통과, `cargo test` SQLite·PostgreSQL 각 356개 통과(단위 테스트 1개 추가).
- 보류: 워커 전용 의존성 그룹(설치 목록 분리 — 배포 이미지 구성 변경), 기본 이미지 다이제스트 고정

### Phase 125: 배포 워크플로 — APK 배포 브랜치 제한, 작업 시간 제한·ssh 유지, 서명 비밀번호 인자, 체크아웃 토큰, SSH 키 정리 시점 (배포)
2026-12-15 GitHub 워크플로 검토 결과입니다. `pull_request_target` 없음, 입력값은 `env`로만 스크립트에 전달(주입 없음), 최상위 권한 `contents: read`, 서버 배포는 main만, 비밀 파일 권한·정리, 캐시 오염 경로 없음.
- [x] **APK 배포 브랜치 제한(높음)**: 수동 실행이나 `v*` 태그로 검토 안 된 브랜치도 릴리스 서명·VM 최신 버전·Play 내부 트랙 배포 가능 → main 또는 main에 포함된 `v*` 태그만
  - 결과: `deploy-android-apk.yml` 작업에 `if: github.ref == refs/heads/main || refs/tags/v*`, 태그면 커밋이 `origin/main`에 포함되는지 확인(`merge-base --is-ancestor`, 아니면 실패).
- [x] **작업 시간 제한·ssh 유지(중간)**: 네 작업에 시간 제한이 없어 VM 연결이 끊기면 최대 6시간 대기하며 동시 실행 그룹을 막음 → 작업별 `timeout-minutes`, ssh 연결 제한·유지 설정
  - 결과: `timeout-minutes` — 서버 `test`·`worker-test` 30, `deploy` 40, APK 60. 세 워크플로 SSH 설정에 `ConnectTimeout 20`·`ServerAliveInterval 30`·`ServerAliveCountMax 4`.
- [x] **서명 비밀번호 인자(낮음)**: 키 저장소 비밀번호를 Gradle `-P` 인자로 넘겨 프로세스 목록에 보임 → 이미 넘기는 환경 변수만 사용
  - 결과: Gradle `-PANDROID_KEYSTORE_PASSWORD`·`-PANDROID_KEY_ALIAS`·`-PANDROID_KEY_PASSWORD` 제거(같은 단계 env를 `build.gradle.kts`의 `resolveConfig`가 `getenv`로 읽음).
- [x] **체크아웃 토큰(낮음)**: 비밀값을 다루는 작업에서 체크아웃 토큰이 `.git/config`에 남음 → `persist-credentials: false`
  - 결과: 서버 `deploy`·APK 작업 체크아웃에 `persist-credentials: false`.
- [x] **SSH 키 정리 시점(낮음)**: APK 작업에서 VM 배포 뒤에도 Play 업로드(외부 액션)까지 SSH 키가 디스크에 남음 → VM 배포 직후 지움
  - 결과: APK 작업에 VM 배포 직후 `Remove SSH key after VM deploy`(always) 추가, 기존 마지막 정리 단계는 실패 대비로 유지.
- [x] **테스트**: 워크플로 YAML 파싱, `run` 블록 `bash -n`
  - 결과: 세 워크플로 YAML 파싱, 모든 `run` 블록 `bash -n` 통과. 실제 실행은 다음 main 배포에서 확인.
- 보류: 외부 액션 커밋 SHA 고정·Dependabot(이 세션에서 외부 저장소 조회 불가), 서버 배포에서 SSH 키를 이미지 빌드 뒤로 옮기기(아키텍처 감지에 ssh 필요), 수동 백업 설정 실행이 같은 그룹 대기열에서 취소될 수 있음(문서화)

### Phase 126: Phase 123~125 회귀 검토 보완 — 80 포트 제거 시 이중 인코딩, 워커 실패 로그의 모델 출력, ssh 유지 시간 (Android·워커·배포)
2026-12-15 Phase 123~125 회귀 검토 결과입니다. 회전 시 사진 보존 판정·사진 전용 디스패처·운영 stub 경고·워커 이미지 권한(가상 환경 읽기 가능, `/app` 쓰기 없음)·다이소 상한·호출 수 상한·워크플로 게이트·서명 env·SSH 키 정리는 문제 없음.
- [x] **80 포트 제거 시 이중 인코딩(낮음~중간)**: `URI` 7인자 생성자가 이미 인코딩된 `%`를 다시 인코딩해 `%20`이 `%2520`이 됨 → 원문 문자열에서 `:80`만 지움, 퍼센트 인코딩 테스트
  - 결과: `toSafeExternalHttpsUrl`이 원문 권한부에서 `:80`만 지우고 나머지(경로·쿼리·조각·사용자 정보)는 원문 그대로. `Phase123UrlPortTest`에 `%20`·`%EA%B9%80%26`·`u%40x@` 경우 추가.
- [x] **워커 실패 로그의 모델 출력(낮음)**: 출력 검증 오류의 요약에 `input_value='…메뉴…'`가 남음 → 출력 검증 계열 예외는 종류만 기록
  - 결과: `_failure_log_hint` — 예외 사슬에 `StructuredOutputError`·pydantic `ValidationError`·`ValueError`가 있으면 요약 대신 `-`, 그 밖은 가린 요약. 테스트 1개 추가.
- [x] **ssh 유지 시간(낮음)**: `ServerAliveCountMax 4`(약 2분)는 1GB VM이 `docker load` 중 응답이 늦을 때 원격 배포를 끊을 수 있음 → 10(약 5분)
  - 결과: 세 워크플로 SSH 설정의 `ServerAliveCountMax`를 10(약 5분)으로.
- [x] **중복 키 기록 문구(낮음, 문서)**: 직접 처리하는 두 곳도 변환 시점에 warn이 남음 — 드물고 값이 없어 그대로 두고 Phase 123 결과 문구를 실제 동작으로 고침
  - 결과: Phase 123 결과 문구에 실제 동작(직접 처리하는 곳도 warn 기록)을 적음.
- [x] **테스트**: Android JVM 단위 테스트, 워커 pytest, 워크플로 YAML 파싱
  - 결과: Android `testDebugUnitTest` 672개 통과·`assembleDebug` 성공, 워커 ruff·pytest 70개 통과, 워크플로 YAML 파싱.

### Phase 127: 배포 전 E2E 스크립트를 리프레시 유예 규칙과 맞춤 (스크립트)
2026-12-15 로컬 SQLite 서버에 `scripts/e2e_api.py`를 돌린 결과 73개 중 72개 통과. 실패 1개는 Phase 76 리프레시 재사용 유예(기본 120초 안의 재사용은 응답 유실로 보고 `200` 재발급)를 반영하지 못한 스크립트 기대값.
- [x] **리프레시 재사용 기대값(낮음)**: 회전 직후 옛 토큰 재사용을 `401`로 기대 → 유예 안에서는 `200` 재발급이고 새 토큰이 이전 후속과 다름을 확인, 로그아웃 뒤 재사용 `401`은 그대로
  - 결과: `scripts/e2e_api.py`의 해당 검사를 `유예 안 재사용 → 200 재발급(새 토큰이 이전·후속과 다름)`으로 바꿈. 로그아웃 뒤 재사용 `401` 검사는 그대로.
- [x] **테스트**: 로컬 서버(SQLite)에서 E2E 전체 통과
  - 결과: 새 DB로 띄운 로컬 서버(SQLite, stub)에서 `E2E RESULT: 73/73 passed`. `scripts/tests` 통과.

### Phase 128: 남용 방지 1 — 장소 개수·깊이, 품목·묶음·카테고리·초대 코드 상한, 끝난 품목 목록 상한 (서버)
2026-12-15 서버 남용 방지 점검 결과입니다. 본문 크기(axum 2MB·Caddy 1MB)·JSON 깊이·묶음 20개·장보기 500개·AI 목록 50개·가입 상한은 문제 없음.
- [x] **장소 개수·깊이(높음)**: 장소 개수·깊이 제한이 없고 경로 계산이 재귀·O(N²) 메모리라, 한 계정이 깊은 장소 사슬을 만들면 목록 조회마다 API가 메모리 초과·스택 넘침으로 죽어 모든 가족에게 영향 → 가구당 200개·깊이 5(생성·부모 변경), 경로 계산 반복문으로
  - 결과: 장소 생성이 `Locations` 가구 잠금을 잡고(전에는 잡지 않음) 가구당 200개를 넘으면 `409 LOCATION_LIMIT_REACHED`, 최상위를 1단계로 5단계 장소 아래 생성은 `409 LOCATION_DEPTH_LIMIT`. 상위 변경은 옮기는 하위 트리의 높이까지 더해 5단계를 넘으면 같은 오류, 삭제 `move`로 하위 장소를 붙일 때도 같은 규칙(`move_exceeds_depth`). 상한 전에 만든 더 깊은 장소는 목록·이름 수정·얕아지는 이동이 되고 더 깊어지는 생성·이동만 거절. `build_location_paths`·`build_location_tree`를 반복문(상위 사슬 따라 올라가기·명시적 스택)으로 바꿈 — 순환·자기 참조 데이터 포함 이전 재귀 구현과 결과가 같음을 무작위 비교 테스트로 확인. 개수 200개 상한으로 경로 문자열 메모리도 제한됨.
- [x] **품목·묶음 상한(중간)**: 품목·묶음 수 제한이 없고 끝난 품목 목록은 페이지 없이 전부 → 활성 품목 가구당 2000개·활성 묶음 품목당 50개, 끝난 상태 목록은 최근 500개
  - 결과: 새 가구 잠금 범위 `Items`(카테고리 공유 잠금 다음, 장소·장보기·품목 행보다 먼저)를 품목 등록·`냉장고에 넣기`·묶음 추가가 잡고 ACTIVE 품목 2000개를 넘기면 `409 ITEM_LIMIT_REACHED` — 새 품목, 다 먹은 품목을 묶음 추가·합치기로 되살리는 경우 모두 셈. 품목당 ACTIVE 묶음 50개는 묶음 추가·장보기 합치기·일부 개봉(묶음 나누기)에서 `409 LOT_LIMIT_REACHED`(품목 행 잠금 안에서 셈, 품목 등록 `lots`는 최대 20개라 해당 없음). 목록 `status=CONSUMED`·`DISCARDED`는 `COALESCE(finished_at, updated_at)` 최근 500개(`FINISHED_ITEMS_LIST_LIMIT`), ACTIVE는 전부. Android는 `getItems(status = "ACTIVE")`만 써서(`FridgeRepository`) 끝난 목록 상한의 영향 없음.
- [x] **카테고리 상한(중간)**: 카테고리 수 제한 없음 → 가구당 100개
  - 결과: 카테고리 생성이 기본 카테고리를 포함해 100개면 `409 CATEGORY_LIMIT_REACHED`(기본도 이름 변경·삭제가 되는 보통 카테고리라 똑같이 셈, 기존 `Categories` 잠금 안).
- [x] **초대 코드 상한(낮음)**: 활성 초대 코드 수 제한 없음 → 가구당 활성 10개
  - 결과: 초대 코드 발급이 `Members` 잠금 안에서 활성 코드(만료 전·사용 횟수 남음)를 세어, 11번째부터는 거절 대신 가장 오래된 활성 코드를 지우고 발급(방장이 막히지 않음, 지워진 코드는 `404 INVALID_INVITE_CODE`). 만료·다 쓴 코드는 세지 않고 그대로.
- [x] **테스트**: 서버 테스트(SQLite·PostgreSQL)
  - 결과: `tests/phase128_limits.rs` 통합 10개(상한 직전까지 DB에 직접 넣고 API로 확인, 동시 생성 1건만 성공 포함), `services::locations` 단위 4개. SQLite·PostgreSQL 각 370개 통과.

### Phase 129: 남용 방지 2 — 사진 업로드 할당량, 정리 작업 확대, 동시 요청 상한·상태 확인, 리프레시 토큰 상한 (서버)
2026-12-15 서버 남용 방지 점검 결과의 나머지입니다.
- [x] **사진 업로드 할당량(높음)**: 업로드 주소 발급에 속도 제한·할당량이 없고 저장 용량 제한도 없어 탈취된 계정이 디스크(46GB, Postgres와 공유)를 채울 수 있음, 미사용 키 정리가 한 번에 전부 읽음 → 발급에 속도 제한, 가구당 미사용 키 20개, 가구당 사진 2000장 상한, 미사용 정리 500개씩 반복
  - 결과: `photo-upload-url`에 새 버킷 `media_upload_url`(IP당 분당 `RATE_LIMIT_MEDIA_UPLOAD_URL_PER_MINUTE`, 기본 20, 업로드 `PUT`과 별도). 발급 트랜잭션에서 가구 잠금(`HouseholdLockScope::MediaUploads`, PostgreSQL) 뒤 품목에 쓰이지 않은 만료 전 키가 이번 2개를 더해 `MEDIA_MAX_PENDING_KEYS_PER_HOUSEHOLD`(기본 20 = 사진 10장)를 넘으면 `409 MEDIA_UPLOAD_LIMIT_REACHED`, 사진(상세·미리보기 중 하나라도) 있는 품목이 `MEDIA_MAX_PHOTOS_PER_HOUSEHOLD`(기본 2000) 이상이면 `409 MEDIA_QUOTA_EXCEEDED`(한국어 문구에 상한, `0`이면 끔, `check_media_issue_quota`). 미사용 키 정리는 키 순으로 500개씩 읽고 묶음마다 커밋(`MEDIA_UPLOAD_CLEANUP_BATCH`).
- [x] **정리 작업 확대(중간)**: 활동 기록·닫힌 의견이 영원히 쌓임 → 활동 기록 365일, 처리 완료 의견 365일 보존 뒤 나눠서 삭제
  - 결과: `services/retention.rs` — 주기 정리(`run_cleanup_once`)가 `ACTIVITY_LOG_RETENTION_DAYS`(기본 365)보다 오래된 활동 기록과, `DONE`으로 바뀐 뒤(`updated_at`) `FEATURE_REQUEST_RETENTION_DAYS`(기본 365)가 지난 의견을 500행씩(묶음마다 커밋) 지우고 건수를 로그로 남김(`0` 이하면 끔). 의견 상태는 `OPEN`·`IN_PROGRESS`·`DONE`뿐이라 `DONE`만 지움. 두 표를 가리키는 외래 키는 없고 활동 기록은 목록 조회에만 쓰임.
- [x] **동시 요청 상한·상태 확인(중간)**: 앱 수준 동시 요청 상한·과부하 차단이 없고 DB 연결 대기가 30초, 인증 없는 `/health`가 매번 DB 조회 → 동시 요청 상한(초과 시 503), 연결 대기 10초, `/health` DB 확인 결과 몇 초 캐시
  - 결과: `/health`를 뺀 API 라우터에 `tower` 과부하 차단(`LoadShedLayer`) + 전역 동시 처리 상한(`GlobalConcurrencyLimitLayer`, 경로마다 복제되지 않게 `AppState.request_permits` 세마포어 공유)을 걸어, `SERVER_MAX_CONCURRENT_REQUESTS`(기본 64, `0`이면 끔)개가 처리 중이면 기다리지 않고 `503 SERVER_BUSY`(표준 오류 본문, 한국어 문구). `tower`에 `limit`·`load-shed`·`util` 기능 추가. PostgreSQL 연결 대기(`acquire_timeout`) 30초 → 10초. `/health` DB 확인 결과를 5초 캐시(`HealthDbCache`, 만료 순간 몰린 요청도 확인은 한 번, 응답 모양 그대로).
- [x] **리프레시 토큰 상한(낮음)**: 로그인마다 리프레시 토큰 행이 생겨 사용자당 제한 없음 → 사용자당 살아 있는 토큰 20개, 넘으면 가장 오래된 것 폐기
  - 결과: 토큰 발급(가입·로그인·체험 로그인·갱신·유예 재발급 공통 `issue_tokens_with_id`) 뒤 사용자 잠금(Phase 65) 안에서 살아 있는 토큰을 id 순 최신 20개만 남기고 폐기하며 `replaced_by_id = 0`(상한 폐기 표시, 스키마 변경 없음)으로 기록. 그 토큰을 나중에 보내면 Phase 76 유예 재발급(후속 토큰 없음)·Phase 65 재사용 전체 폐기 대신 `401 INVALID_REFRESH_TOKEN`만 줌. 회전·로그아웃으로 폐기된 토큰의 재사용 처리는 그대로.
- [x] **테스트**: 서버 테스트(SQLite·PostgreSQL)
  - 결과: `phase129_abuse.rs` 통합 9개 추가. `cargo fmt --check`·`cargo clippy --all-targets -- -D warnings` 통과, SQLite·PostgreSQL 16 각 365개 통과.

### Phase 130: 접근성 — 큰 글꼴에서 잘리는 버튼·입력란, 다크 모드 상태 표시줄, 카테고리 글자 대비, 목록 행 배치, 행·체크 중복 초점, 칩 선택 상태, 하단 탭 알림 점, 입력란 이름, 제목, 작은 누름 영역 (Android)
2026-12-15 Android 접근성 전체 점검 결과입니다. 테마 글자색 대비(D-day 배지·보조 글자 4.5:1 이상), 기한 상태의 글자 표기, sp·dp 단위, 장식 아이콘 처리, 대화상자 버튼 줄바꿈은 문제 없음.
- [x] **큰 글꼴에서 잘리는 버튼·입력란(높음)**: 버튼·입력란이 고정 높이라 글자가 두 줄이 되면 잘림(오늘 메뉴 버튼은 1.5배부터) → 최소 높이로 바꾸고 안내 문구 한 줄 말줄임
  - 결과: 버튼 고정 높이(`.height(N.dp)`)를 최소 높이(`.heightIn(min = N.dp)`)로 — 오늘 메뉴·재고·등록·장보기·가족·설정·인증·시작 연결 확인 화면과 수정 시트·묶음 추가 버튼 26곳(점검 목록에 없던 재고 필터 시트 `보관 장소 추가 · 편집하기`·설정 알림 시트 닫기·수정 시트 저장·묶음 추가 버튼 포함). 등록 화면 이름·단위·메모·유통기한 입력 행과 인증 입력 행도 최소 높이, 안내 문구는 `maxLines = 1`·말줄임. 보통 글꼴에서는 높이가 같음(버튼 안쪽 기본 최소 높이는 바깥 최소 높이가 있으면 적용되지 않음).
- [x] **다크 모드 상태 표시줄(높음)**: 앱은 밝은 테마뿐인데 시스템 다크 모드에서 상태 표시줄 아이콘이 흰색이 되어 안 보임 → 밝은 배경용 상태·탐색 표시줄 지정
  - 결과: `MainActivity`의 `enableEdgeToEdge`에 상태·탐색 표시줄 모두 `SystemBarStyle.light(투명, 투명)` 지정 — 시스템 다크 모드에서도 어두운 아이콘.
- [x] **카테고리 글자 대비(높음)**: 카테고리 칩 글자가 같은 색 옅은 배경 위라 대비 2.3~3.7 → 글자는 기본·보조 글자색, 강조색은 아이콘·배경에만
  - 결과: 재고 상세 시트 카테고리 칩 글자를 `TextPrimary`로, 수정 시트 카테고리 `FilterChip`은 선택 글자 `TextPrimary`·미선택 글자 `TextSecondary`·선택 아이콘은 카테고리 강조색. 배경(`softBg`)과 아이콘은 강조색 그대로.
- [x] **목록 행 배치(중간)**: 큰 글꼴에서 D-day 배지·묶음 칩이 먼저 자리를 차지해 이름이 거의 안 보임 → 글꼴 1.3배 이상이면 배지·칩을 다음 줄로, 칩 말줄임
  - 결과: `LargeFontRowLayout.useStackedRow`(글꼴 배율 1.3 이상)이면 재고 행의 D-day 배지·묶음 칩을 이름 아래 `FlowRow`로 내리고, 묶음 칩은 한 줄 말줄임. 재고 상세 시트 머리 칩 줄을 `FlowRow`로. 장보기 행은 같은 기준에서 수량 칩을 이름·부가 정보 아래로.
- [x] **행·체크 중복 초점(중간)**: 눌리는 행 안에 따로 눌리는 체크 상자·라디오가 있어 화면 낭독기가 두 번 멈추고 상태를 안 읽음 → 행에 토글·선택 역할, 안쪽 컨트롤은 눌림 없음
  - 결과: 오늘 메뉴 `냉장고 재료로만` 행·식재료 선택 행을 `toggleable(role = Role.Checkbox)`로, 안쪽 `Checkbox`는 `onCheckedChange = null`. 개봉 기한 선택 행(`OpenExpiryOption`)은 `selectable(role = Role.RadioButton)`·안쪽 `RadioButton`은 `onClick = null`. 안쪽 컨트롤은 48dp 상자에 넣어 배치 유지.
- [x] **칩 선택 상태(중간)**: 장소 탭·장소 칩의 선택이 색으로만 표시 → 선택 상태 의미 부여
  - 결과: 재고 장소 탭(전체·장소·임박)과 `LocationPillChip`을 `Surface(selected = …, onClick = …)`로 바꿔 선택 상태를 의미로 줌.
- [x] **하단 탭 알림 점·글자(중간)**: 장보기·임박 알림 점이 색뿐이고 읽히지 않음, 탭 글자가 큰 글꼴에서 줄바꿈 → 상태 설명, 한 줄 말줄임
  - 결과: 장보기·전체 탭에 점이 보일 때 `stateDescription`(`새 항목 있음`·`임박 품목 있음`, `BottomNavDotState`), 탭 글자 5개 모두 `maxLines = 1`·`softWrap = false`·말줄임.
- [x] **입력란 이름(중간)**: 등록 화면 입력란에 이름이 없어 입력 후 `편집 상자`로만 읽힘 → 입력란 설명
  - 결과: 등록 화면 품목 이름·단위·메모·유통기한 입력란과 개봉 후 사용 일수 입력란에 `semantics { contentDescription }`(`InputFieldLabels`).
- [x] **제목·작은 누름 영역(낮음)**: 화면 구역 제목이 제목으로 표시되지 않음, 일부 행·아이콘 버튼 누름 영역이 48dp 미만 → 제목 의미, 최소 48dp·역할
  - 결과: 재고(필터 시트·상세 시트 이름), 등록(화면 제목·사진·품목명·보관 장소·카테고리·단위), 장보기(화면 제목·품목 추가/수정 시트·입고 시트), 오늘 메뉴(화면 제목·추천 조건) 제목에 `heading()`. 재고 상단 가구 메뉴 행·장보기 합칠 품목 선택 행에 48dp 최소 높이·`Role.Button`·누름 안내. 48dp 미만 아이콘 버튼(등록 이름 지우기·묶음 삭제, 오늘 메뉴 안내 닫기 2곳, 재고 상세 수정·닫기, 장보기 상세 입력 추가)은 버튼 크기 지정을 빼고 아이콘(재고 상세는 36dp 원 배경)만 크기 지정.
- [x] **테스트**: JVM 단위 테스트, `testDebugUnitTest`·`assembleDebug`
  - 결과: `Phase130PoliciesTest` 4개 추가(전체 676개 통과), `assembleDebug` 성공. 실기기·큰 글꼴 화면 확인은 미실시.
- 보류: 큰 글꼴 화면 테스트(Compose UI 테스트 의존성 추가 필요)

### Phase 131: 등록 뒤 냉장고로 이동, 장소 탭 `전체` 맨 뒤, AI 등록 사진 한 번만 찍기 (Android)
2026-12-15 사용자 요청입니다.
- [x] **등록 뒤 냉장고로 이동**: `등록하기`에 성공하면 `등록` 탭에 머물던 것을 `냉장고` 탭으로 이동. 단, AI 가져오기 대기열에 다음 품목이 남아 있으면 이어서 채워야 하므로 `등록` 탭에 머물고, 마지막 품목을 등록하면 이동
  - 결과: 등록·`기존 품목에 묶음 추가` 성공 때 뷰모델이 대기열에 남아 있던 품목 수로 `AfterRegisterNavigation.shouldGoToFridge`를 판단해 이동 요청 번호(`goToFridgeRequest`)를 올리고, `MainActivity`가 그 번호를 보고 `냉장고` 탭으로 옮긴 뒤 요청을 비움(회전해도 다시 옮기지 않음, 앱이 백그라운드면 돌아왔을 때 처리). 대기열의 다음 품목이 채워졌으면 머묾. 등록 중 사용자가 다른 탭으로 갔으면 그 탭을 빼앗지 않음(`appliesTo`). 스낵바 `'{이름}'을(를) 등록했어요.`는 그대로.
- [x] **장소 탭 `전체` 맨 뒤**: 냉장고 화면 위 장소 탭 줄에서 `전체 N`을 장소·`임박 N` 뒤 맨 마지막으로(선택 기본값은 그대로 `전체`)
  - 결과: 장소 탭 줄 순서를 `장소… · 임박 N · 전체 N`으로 바꿈(카테고리 필터 시트의 `전체`는 그대로). 선택 기본값은 `전체`이며, 줄이 넘쳐 맨 끝 `전체`가 안 보이면 처음 표시 때 한 번만 애니메이션 없이 끝으로 이동(`ZoneTabScroll.shouldRevealAll`, 그 뒤 사용자 스크롤은 건드리지 않음).
- [x] **AI 등록 사진 한 번만 찍기**: 지금은 챗봇 앱에서 사진을 찍어 보내고 앱에서 제품 사진을 다시 찍어야 함 → `AI로 자동 채우기`에 `사진 찍고 AI에 보내기` 추가: 앱 카메라로 한 번 찍으면 (1) 그 사진을 품목 사진으로 바로 넣고 (2) 원본 사진과 안내 프롬프트를 공유 시트로 챗봇 앱(ChatGPT·Gemini·Claude 등)에 보냄. 답을 붙여 넣으면 폼이 채워지고 사진은 그대로 유지, 여러 품목이면 같은 사진을 대기열 품목에도 쓸지 선택(기본 사용). 갤러리에서 고르기도 같은 흐름
  - 결과: `AI로 자동 채우기`에 `사진 찍고 AI에 보내기`(카메라, `TakePicture`라 권한 불필요)·`앨범 사진으로 AI에 보내기`(48dp) 추가. 한 장으로 (1) Phase 108 압축으로 품목 사진을 넣고 (2) 원본 사본을 `cache/ai_share`에 만들어(JPEG·4MB 이하는 그대로, 아니면 긴 변 2560px JPEG 품질 90, `AiShareCopyScaling`) (3) 기존 `프롬프트 복사`와 같은 프롬프트를 클립보드에 복사하고 (4) `ACTION_SEND`(image/jpeg, 사진 주소·프롬프트, 읽기 권한)를 선택 창으로 띄우고 안내 `챗봇 앱에서 보낸 뒤 답을 복사해 아래에 붙여 넣으세요. 프롬프트는 클립보드에도 복사했어요.` 표시. 받을 앱이 없으면 안내, 촬영 취소는 아무것도 바꾸지 않음. 답을 붙여 넣어 채우면 AI 공유 사진(압축 중 포함)은 유지(`photoFromAiShare`, 직접 고른 사진은 지금처럼 지움). 여러 품목이면 대기열 아래 `대기열 품목에도 같은 사진 쓰기`(기본 켬)로 다음 품목에 같은 압축 사진을 다시 붙임(`AiQueuePhotoReuse`, 메모리에만 — Phase 94 저장 상태 제외라 프로세스 종료 뒤엔 사진이 빠짐). 사본은 다시 찍을 때·대기열이 끝날 때·초기화·로그아웃·가구 전환 때 지우고 남은 파일은 앱 시작 때 하루 지나면 지움. 기존 직접 복사·붙여넣기 흐름은 그대로.
- [x] **테스트**: JVM 단위 테스트, `testDebugUnitTest`·`assembleDebug`
  - 결과: `Phase131PoliciesTest` 10개·`Phase131ShareIntentTest`(Robolectric) 1개 추가(전체 687개 통과), `assembleDebug` 성공.

### Phase 132: 품목 수정에서 유통기한이 다른 병(묶음) 추가 (Android)
2026-12-15 사용자 요청입니다. 묶음 추가는 품목 상세 시트의 묶음 영역(묶음이 1개면 접힌 줄을 펼친 뒤)에만 있어, `수정` 시트에서는 유통기한이 다른 병을 더할 방법이 없음.
- [x] **수정 시트 묶음 추가**: 품목 `수정` 시트에 `유통기한 다른 병 추가` 버튼 → 기존 묶음 추가 창(수량·단위·기한·메모)을 그대로 열고, 성공하면 품목 수량·대표 기한이 새로 받은 값으로 바뀜(Phase 117 저장 추적·실패 시 창 유지·진행 중 막기 그대로)
  - 결과: 수정 시트의 기한 입력 아래(묶음 2개 이상이면 잠금 안내 아래)에 `+ 유통기한 다른 병 추가`(48dp, 읽기 이름 포함)를 두고, 상세 시트와 같은 `AddLotDialog`·`onAddLot`·저장 이름 `lot-add:<itemId>`를 씀(성공 때만 닫힘, 실패 문구는 창 안, 진행 중 버튼·`추가` 막기). 보관 중(`ACTIVE`) 품목에만 보이고 묶음 50개(Phase 128 서버 상한)면 꺼지며 `묶음은 최대 50개까지예요` 안내(`AddLotEntryPolicy`). 성공하면 시트는 열린 채로, 품목이 새 값으로 바뀌면 수량·기한 입력칸과 비교 기준을 새 값으로 맞춤(`LotAddRebase`, 이름·메모 등 다른 입력은 유지). 새 값을 기다리는 동안과 묶음 2개 이상인 동안은 수량·기한을 보내지 않아 `저장`이 옛 값으로 새 합계를 덮어쓰지 않음. 잠긴 품목에는 `합계 3병 · 대표 기한 ~12/18`과 병마다 수량·기한은 묶음별로 관리한다는 안내를 보여 줌(`EditSheetLotHint`).
- [x] **상세 시트에서 찾기 쉽게**: 묶음이 1개여서 접혀 있을 때도 `유통기한 다른 병 추가`를 바로 보이게
  - 결과: 묶음 1개로 접힌 줄 아래에 작은 `+ 유통기한 다른 병 추가` 글자 버튼(48dp)을 둬 펼치지 않고 바로 창을 엶. 펼친 상태·묶음 2개 이상의 버튼, 창 제목, 실패·성공 문구도 `유통기한 다른 병 추가`로 바꿈(그 밖의 `묶음` 문구는 그대로). 상세 시트 버튼도 등록용 상한(20개) 대신 서버 상한 50개 기준으로 끔.
- [x] **테스트**: JVM 단위 테스트, `testDebugUnitTest`·`assembleDebug`
  - 결과: `Phase132PoliciesTest` 8개 추가(전체 695개 통과), `assembleDebug` 성공. 실기기 화면 확인은 미실시.

### Phase 133: 지난 날짜 기한 방지 — AI 프롬프트 제조일자 구분, AI 가져오기 지난 날짜 확인, 등록 시 지난 날짜 확인 (Android)
2026-12-15 사용자 제보: 기한이 오래 남은 올리브유가 `D+839 만료`로 `임박`에 뜸. 앱 계산(KST 오늘과 대표 기한의 날짜 차)은 맞고, 저장된 대표 기한(가장 빠른 묶음 기한)이 2024년이었던 것으로 보임 — AI 자동 채우기에서 챗봇이 유통기한 대신 제조일자를 읽었을 가능성이 큼(프롬프트에 제조일자 구분 규칙 없음).
- [x] **AI 프롬프트 제조일자 구분**: 제조일자·생산일·포장일·로트 번호는 기한이 아니라고 명시, `제조일로부터 N개월` 표시는 계산, 기한이 오늘보다 이전이면 제조일인지 다시 확인하고 확실하지 않으면 `null`
  - 결과: `AiItemImport.buildPrompt` 규칙에 세 줄 추가 — `제조일자·제조일·생산일·포장일·LOT/로트 번호는 유통기한·소비기한이 아닙니다`(expiry_date에 넣지 않음), `제조일로부터 N개월까지`·`N년까지`는 제조일자에 더해 계산, 읽은 기한이 오늘 날짜보다 이전이면 제조일자인지 다시 확인하고 확실하지 않으면 `null`·memo에 `제조일 YYYY-MM-DD`. 출력 JSON 형식은 그대로.
- [x] **AI 가져오기 지난 날짜 확인**: 가져온 기한이 오늘보다 이전이면 자동으로 채우지 않고 `AI가 읽은 날짜(…)가 이미 지났어요. 제조일자일 수 있어요` 안내와 함께 기한 칸을 비워 둠(사용자가 그 날짜를 쓰려면 한 번 눌러 적용)
  - 결과: 초안이 품목을 채울 때마다(첫 품목·대기열 다음 품목) `AiImportPastExpiry.apply`로 기한이 오늘(KST)보다 이전이면 유형을 `기한 없음`·날짜를 비우고(유형만 남기면 기본 날짜 오늘+7일을 지어내게 됨) 날짜·유형을 초안에 보류(`importPastExpiryDate`·`importPastExpiryType`, Phase 94 저장 상태에도 넣음). `기한 관리` 카드 아래에 안내와 `이 날짜 그대로 쓰기`(보류한 유형·날짜 적용)를 보이며, 사용자가 유형이나 날짜를 직접 고르면 숨김. 오늘 날짜는 지난 날짜로 보지 않음.
- [x] **등록 시 지난 날짜 확인**: 새 품목 등록에서 기한이 오늘 이전이면 `이미 지난 날짜예요. 이대로 등록할까요?` 확인
  - 결과: `등록하기`와 `기존 품목에 묶음 추가`가 보내기 전에 `SubmitPastDateConfirm.decide`(첫 행·추가 묶음 행, 유형 `기한 없음`이면 확인 안 함)로 가장 이른 지난 날짜가 있으면 창 `이미 지난 날짜예요` / `유통기한 YYYY-MM-DD은(는) 오늘보다 이전이에요. 이대로 등록할까요?` / `날짜 고치기`·`그대로 등록`을 띄움(창 상태 `rememberSaveable`). `그대로 등록`은 기존 보내기 경로(`createItem`·`mergeDraftIntoItem`, Phase 108 `DraftSubmitGate`·Phase 131 냉장고 이동)를 그대로 부름.
- [x] **테스트**: JVM 단위 테스트, `testDebugUnitTest`·`assembleDebug`
  - 결과: `Phase133PoliciesTest` 5개 추가, `AiItemImportTest` 프롬프트 검사에 제조일자 규칙 추가(전체 692개 통과), `assembleDebug` 성공. 실기기 확인은 미실시.
- 보류: 묶음 추가·수정 창의 지난 날짜 확인(Phase 132와 같은 파일 — 이어서 반영), 이미 저장된 데이터 수정은 사용자가 품목 상세의 해당 병(묶음)에서 기한 수정

### Phase 134: 묶음 추가·수정 창과 품목 수정 시트의 지난 날짜 확인 (Android)
2026-12-15 Phase 133에서 보류한 항목입니다(Phase 132와 같은 파일이라 미룸).
- [x] **묶음 창 지난 날짜 확인**: `유통기한 다른 병 추가`·묶음 수정 창에서 기한이 오늘(KST) 이전이면 저장 전에 `이미 지난 날짜예요. 이대로 저장할까요?` 확인(날짜 고치기·그대로 저장)
  - 결과: `AddLotDialog`·`LotEditDialog`가 `추가`·`저장` 전에 `PastDateChange.needsConfirm`(Phase 133 `PastExpiryDates.isPast` 재사용, 유형 `NONE`이면 묻지 않음)으로 확인 창 `이미 지난 날짜예요` / `유통기한 YYYY-MM-DD은(는) 오늘보다 이전이에요. 이대로 저장할까요?` / `날짜 고치기`·`그대로 저장`(`PastDateSaveConfirmDialog`, 상태 `rememberSaveable`)을 띄움. 묶음 수정 창은 보낼 값에 기한이 바뀐 경우에만 묻고(원래 지난 날짜를 그대로 두면 안 물음), `그대로 저장`은 원래 보내기 경로(Phase 116/117 저장 이름·성공 때만 닫힘·실패 문구는 창 안)를 그대로 부르며 저장 중(묶음 수정은 묶음 작업 중 포함)에는 꺼짐.
- [x] **품목 수정 시트 지난 날짜 확인**: 묶음이 1개라 기한을 바꿀 수 있는 수정 시트에서 기한을 오늘 이전으로 바꾸면 같은 확인
  - 결과: `ItemEditBottomSheet`의 `수정 내용 저장`이 묶음 잠금이 아니고(묶음 1개 이하·Phase 132 새 값 기다림 아님) 기한이 비교 기준(`initialFields`, 묶음 추가 뒤 새 값으로 맞춰짐)과 다른 지난 날짜일 때만 같은 확인 창을 띄움. 바꾸지 않은 지난 날짜·이름·메모만 수정은 바로 저장, `그대로 저장`은 원래 저장(Phase 92 저장 중 막기)을 진행.
- [x] **테스트**: JVM 단위 테스트, `testDebugUnitTest`·`assembleDebug`
  - 결과: `Phase134PoliciesTest` 4개 추가(전체 704개 통과), `assembleDebug` 성공. 실기기 화면 확인은 미실시.

### Phase 135: Phase 128~134 회귀 검토 보완 — 사진 할당량이 끝난 품목까지 셈, 늦게 뜨는 AI 공유 창 (서버·Android)
2026-12-15 Phase 128~134 회귀 검토 결과입니다. `Items` 잠금 순서·교착 없음, 동시 요청 허가 해제, 리프레시 토큰 상한 표시값, 보존 정리, 접근성 클릭, 냉장고 이동 이벤트, 지난 날짜 확인은 문제 없음. main 배포(서버·APK·워커·감시기)는 성공.
- [x] **사진 할당량이 끝난 품목까지 셈(중간, 서버)**: 할당량이 상태와 관계없이 사진 키가 있는 품목을 모두 세고, 끝난 품목의 썸네일은 지워지지 않아 1년 남짓이면 2000장에 닿아 사진 등록이 영구히 막힘 → `ACTIVE` 품목만 셈
  - 결과: `check_media_issue_quota`가 `status = 'ACTIVE'` 품목만 셈, 안내 문구를 `사용 중인 품목의 사진을 지우거나 다 쓴 품목을 소비·폐기 처리`로. `phase129_abuse.rs`에 끝난 품목 사진은 세지 않는 경우 추가.
- [x] **늦게 뜨는 AI 공유 창(낮음, Android)**: 큰 사진의 공유 사본을 만드는 사이 초기화하거나 다시 고르면 늦게 끝난 사본이 붙어 빈 화면에서 공유 창이 열림 → 같은 선택 번호일 때만 붙이고 아니면 파일 삭제
  - 결과: `AddItemDraftState.attachAiShareFileIfCurrent`(같은 선택 번호일 때만 붙이고 아니면 사본 삭제), 준비 실패 문구도 최신 선택일 때만. `Phase135AiShareGenerationTest` 2개 추가.
- [x] **테스트**: 서버 테스트(SQLite·PostgreSQL), Android JVM 단위 테스트
  - 결과: Android `testDebugUnitTest` 706개·`assembleDebug` 통과, 서버 `cargo fmt --check`·`clippy -D warnings`·`cargo test` SQLite·PostgreSQL 각 379개 통과.

### Phase 136: 두 기기 동시 수정 — 수량 −/+ 차이 전송, 끝난 품목 수량·기한 수정 거절, 장소·카테고리·위치 설정 바뀐 칸만 전송, 마지막 하나 다 먹음 수량 (서버·Android)
2026-12-15 동시 수정(분실 갱신) 검토 결과입니다. 품목 수정 시트·묶음 수정·장보기 수정은 바뀐 칸만 보내고, 남은 양 기록은 결과값이라 반복해도 안전, 끝난 품목 소비·폐기는 막힘.
- [x] **수량 −/+ 차이 전송(높음)**: −/+가 기기의 오래된 수량으로 계산한 절대값을 보내 다른 가족의 소비·묶음 추가와 겹치면 탭이 사라지거나 `+`가 오히려 2병을 소비로 기록 → 서버에 `quantity_delta`(음수는 선입선출 차감, 양수는 최신 묶음), 앱은 차이만 전송
  - 결과: 품목 `PATCH`에 `quantity_delta` 추가(반올림 후 0 아님, 크기 ≤ 수량 상한). 잠근 묶음 합계에 더한 값을 새 수량으로 보고 4.4 규칙 그대로 적용 — 음수는 FIFO 차감(묶음 여러 개면 `UPDATED`에 Phase 118 `lots`), 양수는 가장 최근 묶음. `quantity`와 함께면 `422`, 결과 0 이하면 `422 INVALID_QUANTITY_DELTA`(다 먹음은 소비로), 끝난 품목은 `409 ITEM_NOT_ACTIVE`. 앱 `adjustQuantity`는 Phase 79 순서 실행기·로컬 확인(1에서 `−`면 다 먹음 확인 창)을 그대로 두고 `updateQuantity`가 `quantity_delta = ±1`만 보냄(`QuantityDeltaRequest`), `INVALID_QUANTITY_DELTA`도 목록 다시 받기 코드에 추가.
- [x] **끝난 품목 수량·기한 수정 거절(높음)**: 다 먹은 품목에 늦게 온 PATCH가 수량을 써서 `남은 2`처럼 보이고 활동 기록이 남음 → `ACTIVE`가 아니면 수량·기한 변경 `409 ITEM_NOT_ACTIVE`(이름·메모·카테고리·사진은 그대로 허용), 앱 수정·수량·이동 요청도 오래된 상태면 다시 받기
  - 결과: 품목이 `ACTIVE`가 아니면 `quantity`·`quantity_delta`·`expiry_date`·`clear_expiry_date`로 수량·기한을 바꾸려는 `PATCH`를 `409 ITEM_NOT_ACTIVE`("이미 다 쓰거나 버린 품목이라 수량·기한을 바꿀 수 없어요.")로 거절하고 아무것도 바꾸지 않음(지금 값과 같은 값은 변경 아님 — 구버전 앱 호환). 이름·메모·카테고리·장소·사진은 그대로 허용. 끝난 품목 PATCH 수량을 반올림 저장하던 `item_lots.rs` 검사는 `409`로 바꾸고 반올림 저장은 사용 중 품목으로 확인. 앱 `updateItem`·`updateQuantity`·`moveItem`을 `refreshItemsIfStale`로 감싸 `409`(코드 무관, `ITEM_NOT_ACTIVE` 포함)·`404`면 목록을 다시 받음.
- [x] **장소·카테고리 바뀐 칸만 전송(중간)**: 장소 편집이 이름·유형·부모를, 카테고리 편집이 이름·아이콘·색을 항상 보내 다른 가족의 이름 변경·이동을 되돌림 → 처음 값과 다른 칸만 전송
  - 결과: 장소·카테고리 편집 창이 처음 열었을 때의 값을 `rememberSaveable`로 따로 기억하고(열린 동안 목록이 새로 와도 그대로) 다른 칸만 보냄(`LocationEditChanges`·`CategoryEditChanges`). 장소 부모는 바뀌었을 때만 `parent_id`·`change_parent`를 보냄(서버는 `parent_id`가 있으면 부모를 바꾸므로 뷰모델도 `changeParent`가 아니면 `parent_id`를 비움), 아이콘은 Phase 88 규칙 그대로. 요청 DTO는 이미 모든 칸이 선택(`null` 기본·`encodeDefaults=false`)이라 바꾸지 않음.
- [x] **마지막 하나 다 먹음 수량(중간)**: −로 0이 될 때 확인 후 수량 없이 소비해 그사이 다른 가족이 추가한 묶음까지 모두 소비 → 화면에 보이던 수량만큼 소비
  - 결과: 상세 시트 `−`로 확인 창을 띄울 때 보이던 수량을 함께 기억하고(`rememberSaveable`) 확인하면 `amount = 그 수량`으로 소비(`MinusConsumeAmount`, 서버는 `amount ≥ 지금 수량`이면 전부·아니면 FIFO 일부). 명시적인 `다 먹음` 버튼은 지금처럼 양 없이 보냄. 저장소 `consumeItem`이 응답 상태를 돌려주고 뷰모델은 `ACTIVE`면 남은 양 기록, 끝났으면 소비 완료·다시 담기 안내로 정함(`ConsumeResultKind`).
- [x] **위치 설정 바뀐 칸만(낮음)**: 지역·자주 가는 마트를 항상 함께 덮어씀 → 서버는 보낸 칸만 갱신, 앱은 바뀐 칸만 전송
  - 결과: 위치 설정에 `partial` 추가 — `true`면 보낸 칸만 칸마다 따로 갱신(빠지거나 `null`은 그대로, `""`는 지움). 구버전 앱은 빈 칸을 아예 빼고 보내므로(빠진 칸 = 지움) `partial`이 없으면 이전 동작 그대로. 앱 `동네 · 단골 마트` 시트는 처음 값과 다른 칸만 `partial: true`로 보냄(`LocationSettingsChanges`).
- [x] **테스트**: 서버 테스트(SQLite·PostgreSQL), Android JVM 단위 테스트
  - 결과: 서버 `phase136_concurrency.rs` 5개 추가(다른 소비 뒤 `−1`, 묶음 여러 개 `+1` 최신 묶음·`−1` FIFO `lots`, `quantity`와 함께·0·결과 0 이하 `422`, 끝난 품목 수량·차이·기한 `409`·이름·메모 수정은 됨, 위치 설정 부분 수정·구버전 동작), `item_lots.rs` 끝난 품목 PATCH 수량 검사 갱신 — SQLite·PostgreSQL 각 384개 통과, `fmt`·`clippy` 통과. Android `Phase136PoliciesTest` 12개·`Phase136RepositoryTest` 5개 추가(전체 723개 통과), `assembleDebug` 성공.

### Phase 137: 시간 초과 뒤 다시 시도해도 한 번만 — 중복 방지 키, AI 추천 진행 중 작업 재사용 (서버)
2026-12-15 약한 네트워크 쓰기 검토 결과입니다. 서버가 저장했는데 응답만 늦게 와 시간 초과가 나면, 앱 창이 열린 채 다시 시도할 수 있어 품목·묶음·장보기·장소가 두 번 만들어짐(Phase 108 보류 항목).
- [x] **중복 방지 키(높음)**: `Idempotency-Key` 머리글을 받는 생성 요청(품목 등록, 묶음 추가, 묶음 일부 개봉, 장보기 추가, 장소 추가)은 같은 사용자·같은 키로 24시간 안에 다시 오면 처음 응답을 그대로 돌려줌(새 마이그레이션 `0017`, 처음 요청이 진행 중이면 `409 IDEMPOTENCY_IN_PROGRESS`, 본문이 다르면 `422 IDEMPOTENCY_KEY_REUSED`), 오래된 키는 정리 작업에서 삭제
  - 결과: API 라우터에 미들웨어(`server/src/idempotency.rs`, 동시 요청 상한 안쪽) 하나를 걸고 경로 틀(`MatchedPath`)로 다섯 `POST` 경로만 처리 — 경로 파일은 고치지 않음. 키는 `[A-Za-z0-9_-]` 1~128자(그 밖 `422`, `loc` `["header", "Idempotency-Key"]`), 범위는 (사용자, `POST` + 경로 틀, 키), 지문은 실제 경로·쿼리 + 본문 SHA-256. 처음 요청은 처리 중 행을 넣고 실행, 2xx면 상태·`Content-Type`·본문(256KB까지) 저장, 그 밖이면 행 삭제(고친 요청 재시도 가능). 완료된 같은 요청은 저장 응답 + `Idempotent-Replayed: true`. 처리 중 5분 넘은 행·24시간 지난 행은 새 요청으로 봄. 핸들러와 응답 저장은 별도 작업에서 돌아 연결이 끊겨도 끝까지 저장(커밋 뒤 저장 전 프로세스가 죽는 작은 틈은 다시 실행, 문서화). 새 표 `idempotency_keys`(마이그레이션 `0017_add_idempotency_keys`, 유니크 `(user_id, scope, idempotency_key)`), 새 설정 `IDEMPOTENCY_KEY_RETENTION_HOURS`(24), 주기 정리 500행씩.
- [x] **AI 추천 진행 중 작업 재사용(낮음)**: 추천 요청이 시간 초과된 뒤 다시 누르면 진행 중 작업이 하나 더 생겨 하루 횟수를 두 번 씀 → 같은 가구에 진행 중(`RUNNING`) 작업이 있으면 새로 만들지 않고 그 작업을 돌려줌
  - 결과: `async_mode=true` 요청은 가구 잠금 안에서 오래된 작업을 먼저 정리한 뒤 `AI_MENU_STALE_RUNNING_JOB_MINUTES`(5분) 안에 만든 가장 최근 `RUNNING` 작업이 있으면 같은 모양(`201`) + `AI-Job-Reused: true`로 돌려줌 — 일일 한도 확인 전이라 한도를 다시 쓰지 않고 `429`도 나지 않음. 동기 요청은 이어 볼 방법이 없어 지금과 같음(앱은 비동기만 씀).
- [x] **테스트**: 서버 테스트(SQLite·PostgreSQL)
  - 결과: `phase137_idempotency.rs` 통합 10개·`idempotency.rs` 단위 2개 추가, SQLite·PostgreSQL 각 391개 통과.

### Phase 138: 약한 네트워크 쓰기 — 중복 방지 키 전송, 냉장고에 넣기 시간 초과 동기화, 오프라인 표시, 서버 장애 문구, 품목 동작 진행·다시 시도, 전체 시간 제한, 삭제 404, AI 추천 이어 보기 (Android)
2026-12-15 약한 네트워크 쓰기 검토 결과의 앱 쪽입니다. 모든 쓰기는 서버 확인 뒤 로컬 반영, 오류 문구는 한 경로로 통일돼 있음.
- [x] **중복 방지 키 전송(높음)**: 생성 요청마다 제출 단위로 UUID를 만들어 다시 시도에도 같은 키 사용(Phase 137)
  - 결과: `ApiService`의 품목 등록·묶음 추가·묶음 일부 개봉·장보기 추가·장소 추가에 선택 머리글 `Idempotency-Key`(없으면 빠짐) 추가. 키는 제출 단위 UUID — 등록 탭은 초안(`AddItemDraftState.submitIdempotencyKey`, 등록 성공(다음 대기열 품목 포함)·초기화·가구 전환 때 비움), 창 동작은 뷰모델 `SubmissionKeyStore`(저장 이름별, 성공하면 지움)에 두고 요청 내용 지문(SHA-256)이 같으면 같은 키·바뀌면 새 키(지문에 가구 번호 포함). `422 IDEMPOTENCY_KEY_REUSED`면 키를 버리고, `409 IDEMPOTENCY_IN_PROGRESS`는 `앞선 요청을 처리하고 있어요. 잠시 후 다시 시도해 주세요.` 등록 다시 시도는 같은 사진이면 첫 시도에 올린 사진 키를 재사용(`UploadedPhotoKeys`, 본문이 같아 같은 키). `기존 품목에 묶음 추가`는 묶음마다 키(실패한 묶음부터 남으므로 다시 시도도 같은 키). Phase 94 저장 상태에는 키를 넣지 않음(프로세스 종료 뒤에는 새 키).
- [x] **냉장고에 넣기 시간 초과(높음)**: 첫 묶음 요청이 시간 초과되면 실제로는 옮겨졌어도 동기화하지 않아 목록이 남고 다시 시도는 409 → 네트워크 오류·`SHOPPING_ITEM_ALREADY_MOVED`면 동기화하고 409는 성공으로 처리
  - 결과: 묶음 요청이 `409 SHOPPING_ITEM_ALREADY_MOVED`면 이미 넣은 것으로 보고(넣은 수에 포함) 다음 묶음을 이어 보냄 — 모두 끝나면 성공·시트 닫힘(Phase 113 나눠 보내기 그대로). 실패가 네트워크 오류(`IOException`, 시간 초과 포함)면 보낸 묶음이 없어도 `syncAfterInventoryMove`로 품목·장보기 목록을 다시 받음(`InventoryMoveRecovery`).
- [x] **오프라인 표시(중간)**: 사용 중 신호가 끊겨도 알림이 없고 매번 오래 기다린 뒤 실패 → 오프라인이면 상단 띠 `오프라인 — 변경 사항이 저장되지 않아요`, 쓰기는 바로 오프라인 안내
  - 결과: 뷰모델이 `NetworkAvailabilityMonitor.isOnline`을 `StateFlow`(처음 값 온라인)로 두고, 평소 사용 중 오프라인이면 `ConnectionStatusBanner`(새 `showRetry = false`로 얇게)에 `오프라인 — 변경 사항이 저장되지 않아요`(저장된 목록 보기 배너가 있으면 그것만). 등록·묶음 합치기·수정·수량·소비·폐기·이동·묶음 동작·장보기 추가·수정·삭제·비우기·냉장고에 넣기·카테고리·장소 추가·수정·삭제는 오프라인이면 보내지 않고 바로 `NetworkErrorMessages.OFFLINE`(창은 창 안에도 문구, `OfflineWriteGuard`). 장보기 구매 체크(오프라인 대기열)는 막지 않음.
- [x] **서버 장애 문구(중간)**: 프록시 502·503·504(본문 없음)를 `품목 등록에 실패했습니다` 같은 일반 문구로 → `서버에 일시적인 문제가 있어요`, 504는 저장됐을 수 있음 안내
  - 결과: `NetworkErrorMessages.userMessage`가 서버 문구 없는 `5xx`를 `SERVER_UNAVAILABLE`(`서버에 일시적인 문제가 있어요. 잠시 후 다시 시도해 주세요.`)로, 생성 요청(`isCreate`)의 `504`를 `MAYBE_SAVED`(`저장됐을 수 있어요. 목록을 확인한 뒤 다시 시도해 주세요.`)로 바꿈. 서버 JSON 문구가 있으면 그대로.
- [x] **품목 동작 진행·다시 시도(중간)**: 수량·소비·폐기·이동·삭제에 진행 표시가 없어 다시 누르게 되고 실패 알림에 다시 시도가 없음 → 품목별 진행 중 막기, 연결 오류면 `다시 시도` 동작
  - 결과: 소비·폐기·이동(품목별 `ItemActionKeys.item`)과 장보기·카테고리·장소 삭제를 Phase 117 `InFlightKeys`로 진행 중 다시 시작하지 않음. 수량 −/+는 Phase 79 순서 실행기로 연타를 차례로 보내야 해 막지 않고 진행 표시만(`InFlightCounts`). 진행 중 이름을 저장 상태(`SaveRequestUiState.inFlight`)에 합쳐 넘겨 상세 시트 소비·폐기·이동 버튼 비활성·수량 자리 진행 표시, 장보기 삭제는 다시 묻지 않음, 카테고리·장소 삭제 아이콘 비활성. 연결 오류(`IOException`)로 실패하면 `RetryPrompt` 스낵바(`다시 시도`, 길게)로 같은 동작을 다시 실행(수량·소비·폐기·이동·장보기·카테고리·장소 삭제).
- [x] **전체 시간 제한(낮음)**: 호출 전체 시간 제한이 없어 사진 등록이 몇 분 걸릴 수 있음 → `callTimeout` 45초
  - 결과: 메인 `OkHttpClient`에 `callTimeout(45초)`(`AppModule.MAIN_CALL_TIMEOUT_SECONDS`). 메인에서 파생한 사진 전용 클라이언트는 `callTimeout(0)`으로 풀고, APK 내려받기·토큰 갱신 클라이언트는 따로 만들어 영향 없음.
- [x] **삭제 404(낮음)**: 시간 초과 뒤 실제로 지워진 카테고리·장소를 다시 지우면 404 실패 → 404는 성공으로 보고 동기화
  - 결과: 저장소 `deleteCategory`·`deleteLocation`이 `404`면 성공으로 보고 지금처럼 변경 번호를 올리고 목록을 다시 받음(`DeleteGonePolicy`, 장보기 삭제 Phase 92와 같은 방식).
- [x] **AI 추천 이어 보기(낮음)**: 추천 요청이 시간 초과되면 만들어진 작업을 추적하지 못함 → 목록을 다시 받아 방금 만든 진행 중 작업을 이어서 확인
  - 결과: 새 추천 `POST`가 `IOException`(시간 초과 포함)으로 실패하면 추천 목록을 다시 받아 지금 가구의 진행 중 작업 중 2분 안에 만들어진 가장 최근 것을 찾아(`MenuPostTimeoutRecovery`) 진행 중 기억(Phase 84)에 넣고 `보낸 추천 요청이 진행 중이에요. 이어서 확인할게요.` 안내 뒤 기존 이어서 확인(Phase 94 `resumeOnly`) 경로로 확인. 찾지 못하면 지금처럼 실패 안내.
- [x] **테스트**: JVM 단위 테스트, `testDebugUnitTest`·`assembleDebug`
  - 결과: `Phase138PoliciesTest` 11개·`Phase138RepositoryTest` 7개 추가(전체 741개 통과), `assembleDebug` 성공.

### Phase 139: Phase 136~138 회귀 검토 보완 — 수량 차이 다시 시도 이중 적용, 오래 남은 중복 방지 키, 이미 옮김 409 부분 실패, 사진 업로드 시간 제한 (Android)
2026-12-15 Phase 136~138 회귀 검토 결과입니다. 서버 중복 방지 키 처리(동시 요청·오래된 대기 인계·응답 재생·정리)와 `quantity_delta`·부분 위치 설정·AI 작업 재사용은 문제 없음, 오프라인 판정이 잘못 거짓이 되는 경우 없음.
- [x] **수량 차이 다시 시도 이중 적용(중간)**: Phase 136 이후 수량 −/+는 차이(`quantity_delta`)라 시간 초과 뒤 `다시 시도`가 같은 차이를 또 적용, `amount` 소비도 같음 → 수량 차이·`amount` 소비에는 다시 시도를 주지 않고 목록을 다시 받아 안내
  - 결과: 다시 시도 가능 여부를 순수 정책 `ActionRetryPolicy`로 분리(수량 차이·`amount` 소비는 안전하지 않음, 남은 양·다 먹음 소비·폐기·삭제·이동은 안전). 수량 −/+와 `amount` 소비가 연결 오류(`IOException`)로 실패하면 `다시 시도` 스낵바 없이 품목 목록을 다시 받고(`syncItems`) `… 목록을 새로 받았어요. 수량을 확인해 주세요.`(못 받으면 `연결이 돌아오면 수량을 확인해 주세요.`). 그 밖의 동작은 지금처럼 `다시 시도`. 수량은 차이라 다시 보내도 안전하다던 뷰모델 주석을 고침.
- [x] **오래 남은 중복 방지 키(중간)**: 실패 뒤 잡아 둔 키가 뷰모델이 살아 있는 동안 남아, 나중에 같은 내용을 일부러 다시 만들면 서버가 예전 응답을 돌려줘 만들어지지 않고 지워진 항목이 잠깐 보임 → 키는 만든 뒤 10분 안 같은 내용 다시 시도에만 쓰고, 창을 닫거나 목록을 다시 받으면 버림
  - 결과: `IdempotencyKeyHolder`(등록 탭 초안 키 포함)·`SubmissionKeyStore`가 키를 만든 시각을 기억해 같은 내용이어도 10분(`SubmissionKeyTtl`)이 지나면 새 키. 묶음 추가·일부 개봉·장소 추가·장보기 편집 시트를 성공 없이 닫으면 그 창의 키를 버리고(`SaveRequestUiState.dropSubmission`, `SubmissionScopes.forSaveKey`), 전체 새로고침·장보기 새로고침으로 목록을 받으면 동기화 시작 전에 실패로 끝난 키만 버림(`dropSettled`, 진행 중·동기화 뒤 실패한 키는 유지). 생성 응답에 `Idempotent-Replayed: true`가 있으면(생성 API를 `Response<T>`로 받아 머리글 확인) 예전 응답을 넣지 않고 목록을 다시 받음(받지 못하면 응답을 넣음) — 지워진 항목이 잠깐 보이지 않음.
- [x] **이미 옮김 409 부분 실패(낮음)**: `SHOPPING_ITEM_ALREADY_MOVED`면 서버가 그 묶음 전체를 되돌리는데 앱은 묶음 전부 옮긴 것으로 셈 → 동기화 뒤 실제로 사라진 항목만 옮긴 것으로 세고 나머지는 실패로 안내
  - 결과: 묶음이 `409 SHOPPING_ITEM_ALREADY_MOVED`면 장보기 목록을 다시 받아 그 묶음에서 실제로 사라진 항목만 옮긴 것으로 셈(`AlreadyMovedChunk.split`, 목록을 못 받으면 0개). 모두 사라졌으면 지금처럼 다음 묶음을 이어 보내고, 남은 항목이 있으면 멈춰 품목·장보기 목록을 다시 받고 `N개 넣었고, 나머지 M개는 넣지 못했어요. 일부 품목은 이미 냉장고에 넣어져 있었어요. …`로 안내, 시트는 열어 둠.
- [x] **사진 업로드 시간 제한(낮음)**: 사진 업로드도 전체 시간 제한 45초를 받아 아주 약한 망에서 실패 → 업로드 요청만 더 긴 시간 제한
  - 결과: 사진 올리기(`uploadMediaBytes`)에 Retrofit `@Tag CallTimeoutTag.UPLOAD`(120초)를 달고, 메인 `ApiService`의 호출 생성기(`PerCallTimeout.callFactory`)가 태그가 있는 호출만 `Call.timeout()`을 120초로 바꿈(인터셉터에서는 이미 시작된 전체 시간 제한을 바꿀 수 없음). 그 밖의 요청은 45초 그대로.
- [x] **테스트**: JVM 단위 테스트, `testDebugUnitTest`·`assembleDebug`
  - 결과: `Phase139PoliciesTest` 14개·`Phase139RepositoryTest` 5개(MockWebServer: 재생 응답 목록 다시 받기·실패 시 응답 넣기·처음 응답은 바로 넣기·태그 업로드는 클라이언트 전체 시간 제한을 넘겨도 성공) 추가(전체 760개 통과), `assembleDebug` 성공.

### Phase 140: 앱 종료 뒤 복원 — 등록 중 종료 시 중복 등록 안내, 수정 시트 기준값 보존, 수정 시트 저장 추적, AI 공유 사본 정리, 사진 빠짐 안내 (Android)
2026-12-16 앱이 백그라운드에서 종료된 뒤 복원 점검 결과입니다. AI 공유 창 재실행 없음, 저장 추적 버튼이 멈추지 않음, 중복 방지 키 비어 있어도 안전, 냉장고 이동 재실행 없음, 카메라 결과 복원은 문제 없음.
- [x] **등록 중 종료 시 중복 등록 안내(중간)**: 등록을 누르고 바로 다른 앱으로 가면 저장된 초안이 채워진 상태로 남아, 등록이 끝난 뒤 앱이 종료되면 복원된 폼에서 다시 등록해 중복 → 초안에 `제출 중` 표시를 저장하고 복원 때 `직전 등록이 끝났는지 냉장고에서 확인한 뒤 다시 등록하세요` 안내(같은 내용·사진 없음이면 중복 방지 키도 복원)
  - 결과: 초안 저장 형태(`AddItemDraftSnapshot`)에 `submitInFlight`(저장 때 `등록 중`)·`submitIdempotencyKey`(키·지문·만든 시각)를 추가(기본값이 있어 예전 저장도 읽힘). 복원 때 `등록 중`이었으면 등록 버튼 위에 `직전 등록이 끝났는지 냉장고에서 확인한 뒤 다시 등록하세요.`, 등록 중복 방지 키는 `IdempotencyKeyHolder.snapshot`·`restore`로 되살려 같은 내용이면 같은 키(만든 지 10분이 지났거나 형식이 틀리면 버림, Phase 139 규칙). 사진이 있던 초안은 사진이 빠져 내용이 달라지므로 새 키. Phase 116 추가 창(카테고리·보관 장소 추가, 장보기 추가 시트·빠른 추가)은 결과를 기다리던 채(`awaiting`) 되살아났는데 진행 중 표시도 결과도 없으면 `직전 저장이 끝났는지 확인한 뒤 다시 저장하세요.`(`SaveResultEffect` `onLost`, `RestoredSaveAwait`).
- [x] **수정 시트 기준값 보존(중간)**: 수정 시트의 비교 기준값이 회전·복원 때 최신 품목으로 다시 만들어져, 다른 가족이 바꾼 칸을 예전 값으로 되돌림 → 기준값도 `rememberSaveable`
  - 결과: 품목 수정 시트의 비교 기준값을 `rememberSaveable(item.id, stateSaver = ItemEditFieldsSaver)`로 저장(`listSaver`, 빈 칸은 `null` 그대로). Phase 132 묶음 추가 뒤 기준값 맞춤(`LotAddRebase.rebaseInitial`)이 쓰도록 `MutableState` 유지.
- [x] **수정 시트 저장 추적(중간)**: 수정 시트 저장 중 표시·결과가 화면 상태에만 있어 회전 뒤 저장 버튼이 다시 켜지고 성공해도 닫히지 않음 → Phase 116 저장 추적(`item-update:<id>`)으로
  - 결과: `MainViewModel.updateItem`을 Phase 116 저장 추적(`SaveKeys.itemUpdate` = `item-update:<id>`, `launchSave`)으로 바꾸고, 재고 화면의 `editSavingItemId`·`editSaveError`(화면 상태)를 없앰. 수정 시트가 `rememberSaveable(item.id)` `awaiting`·실패 문구를 두고 `saveState.isSaving(key)`로 저장 버튼을 막으며 `SaveResultEffect`로 성공 때 닫고 실패 때 문구를 보여 줌(앱 종료로 추적이 사라졌으면 직전 저장 확인 안내). Phase 134 지난 날짜 확인·Phase 132 묶음 추가 기준값 맞춤은 그대로.
- [x] **AI 공유 사본·사진 빠짐(낮음)**: 복원 뒤 AI 공유 사본 파일이 남고, 사진이 빠졌다는 안내가 없음 → 사본 경로를 초안에 저장해 정리, 복원 때 `앱이 다시 시작돼 사진이 빠졌어요` 안내
  - 결과: 초안에 `aiShareFilePath`·`hadPhoto` 저장. 복원 때 사본 파일이 아직 있으면 경로를 다시 맡아 대기열 끝·초기화 때 지우고(`AiShareFileRestore`), 없으면 버림. 사진이 있었는데 복원 뒤 비어 있으면 사진 칸에 `앱이 다시 시작돼 사진이 빠졌어요. 다시 넣어 주세요.`(사진을 다시 넣으면 사라짐).
- [x] **작은 화면 상태(낮음)**: 냉장고 이름 수정 창 입력 등이 회전에 사라짐 → `rememberSaveable`
  - 결과: 재고 화면 냉장고 이름 수정 창 열림·입력(`hhNameInput`), 폐기 확인 창(품목 id, 목록을 읽기 전에는 닫지 않음), 보관 장소 삭제 두 번째 확인(`showCascadeSecondConfirm`), AI 가져오기 `이 품목 건너뛰기` 확인(`confirmSkip`)을 `rememberSaveable`로.
- [x] **테스트**: JVM 단위 테스트, `testDebugUnitTest`·`assembleDebug`
  - 결과: `Phase140PoliciesTest` 10개 추가(전체 770개 통과), `assembleDebug` 성공.

### Phase 141: DB 쿼리·인덱스 — 미사용 업로드 정리 `NOT EXISTS`, 끝난 품목 목록·월별 통계 인덱스, AI 진행 중 작업 인덱스, 장소 삭제 가구 조건 (서버)
2026-12-16 DB 인덱스·쿼리 점검 결과입니다(PG 16에 6만 품목·45만 활동 기록 규모로 넣고 EXPLAIN ANALYZE). 상한 계산·중복 방지 키·보존 정리·활동 목록·리프레시 토큰 상한 쿼리는 기존 인덱스로 1ms 안팎.
- [x] **미사용 업로드 정리(높음)**: `NOT IN (모든 사진 키)`가 반 조인으로 바뀌지 않아 후보 500개 한 묶음에 2.3초·임시 파일, 끝난 품목 썸네일이 계속 늘어 더 느려짐 → `NOT EXISTS` 두 개로(같은 결과, 28ms)
  - 결과: `cleanup_unclaimed_media_uploads`의 후보 조회를 `NOT EXISTS (items.detail_image_key = key)`·`NOT EXISTS (items.thumb_image_key = key)` 두 개로 바꿈. 조건·키 순 500개 묶음·묶음별 커밋은 그대로.
- [x] **끝난 품목 목록·월별 통계 인덱스(중간)**: 끝난 품목 목록·월별 통계가 가구의 끝난 품목 전체를 읽음(6만 개에서 15~17ms, 캐시 없으면 표 전체 디스크 읽기) → 마이그레이션 `0018`에 `items(household_id, status, COALESCE(finished_at, updated_at), id)` 인덱스(0.3ms·1.1ms)
  - 결과: 마이그레이션 `0018_add_items_finished_ix`(PostgreSQL·SQLite 같은 문장)에 `ix_items_household_status_finished` 식 인덱스. 끝난 품목 목록 정렬·월별 통계 범위 쿼리가 이미 같은 식 `COALESCE(finished_at, updated_at)`을 써서 쿼리는 바꾸지 않음. 두 DB 실행 계획에서 이 인덱스를 쓰고 목록은 따로 정렬하지 않음을 테스트로 확인.
- [x] **AI 진행 중 작업 인덱스(낮음)**: 진행 중 작업 정리·재사용 조회가 가구 추천 기록 전체를 훑음 → `menu_recommendations(household_id, created_at) WHERE status='RUNNING'` 부분 인덱스
  - 결과: 같은 마이그레이션 `0018`에 부분 인덱스 `ix_menu_recommendations_running`(SQLite도 부분 인덱스 지원).
- [x] **장소 삭제 가구 조건(낮음)**: 장소 삭제 시 품목 잠금·삭제 쿼리에 가구 조건이 없어 전체 품목을 훑음 → `household_id` 조건 추가
  - 결과: 하위 장소까지 지우는 삭제(`cascade`)의 품목 조회(`FOR UPDATE`)·삭제에 `household_id = $n AND` 조건 추가(가구 인덱스 `(household_id, location_id, status)` 사용).
- [x] **테스트**: 서버 테스트(SQLite·PostgreSQL), 마이그레이션 이름 길이·순서
  - 결과: `phase141_indexes.rs` 2개(새 인덱스 존재·부분 인덱스 조건, 끝난 품목 목록·월별 통계 실행 계획), `media_uploads.rs` 정리 테스트에 detail·thumb로만 가리키는 키 유지 추가. 기존 마이그레이션 테스트(이름 32자 이하·처음부터 최신까지·두 번 실행) 통과. 서버 SQLite·PostgreSQL 각 398개 통과.

### Phase 142: AI 추천 알고리즘 1 — 긴급도 점수 재고 정렬, 임박 재료 사용 서버 재계산·메뉴 재정렬, 재료 이름 정규화·동의어·부족 재료 재매칭 (서버)
2026-12-18 AI 추천 품질 분석 결과입니다. 지금은 서버가 재고를 유통기한순으로 30개 잘라 넣고 결과 재료 이름을 다시 맞추는 일만 하고, 임박 재료 사용·반복 회피·제외 재료·개인화는 프롬프트 문구에 맡기거나 없음.
- [x] **긴급도 점수 재고 정렬(높음)**: 기한 지난 품목이 맨 앞 `최우선 재료`로 들어가고, 개봉 여부·냉동 보관을 보지 않음 → 묶음의 개봉일·보관 장소 유형을 함께 읽어 긴급도 점수(D-0~3 높음, 개봉 가산, 냉동 감산)로 정렬, 기한 지난 품목은 추천 재료에서 빼고 `확인 필요`로 따로 안내, 각 행에 `urgent`·`opened` 표시
  - 결과: `load_active_items`가 ACTIVE 묶음의 가장 이른 `opened_at`과 장소 `storage_type`을 함께 읽고, `urgency_score`(D-0~3 100~70, D-4~7 50~35, D-8~14 20~14, D-15+ 10→1, 기한 없음 0, 개봉 +15, 냉동 −30)로 안정 정렬(같으면 일수·id). 고르지 않은 기한 지난 품목은 프롬프트·매칭에서 빼고 `fallback_notice`에 `유통기한이 지난 재료 N개는 추천에서 뺐어요(확인 필요): …`. 프롬프트 행에 `urgent`(D≤3)·`opened`는 참일 때만, 규칙 문구에 우선 사용 추가. `prioritize_expiring=false`면 종류별 돌아가며 섞음. 워커 요청 형식은 그대로(정렬·제외된 재고만 보냄).
- [x] **임박 재료 사용 서버 재계산·메뉴 재정렬(높음)**: `used_expiring_items`를 LLM이 쓴 값 그대로 저장하고 임박 재료를 많이 쓰는 메뉴를 앞으로 보내지 않음 → 실제로 맞춰진 냉장고 품목 중 임박(D≤3) 품목으로 다시 계산, 메뉴별 임박 사용 점수로 정렬(고른 재료 우선 정렬은 유지), 응답에 `expiring_used_count`(선택 필드)
  - 결과: 임박 기준 상수 `EXPIRING_SOON_DAYS = 3`을 프롬프트·검증·stub이 함께 씀(stub D-5 → D-3). `verify_and_match_output`이 메뉴마다 맞춘 냉장고 품목 중 D≤3 품목으로 `used_expiring_items`를 덮어쓰고 `expiring_used_count`를 채움(LLM 스키마에는 넣지 않고 결과 구조체에만, 없으면 직렬화 안 함). `prioritize_expiring=true`면 고른 재료 수 다음 임박 재료 긴급도 점수 합으로 안정 정렬.
- [x] **재료 이름 정규화·동의어·부족 재료 재매칭(높음)**: 양방향 부분 문자열 매칭이라 `파↔양파`·`고추↔고추장`이 잘못 연결되고, 동의어(계란/달걀 등)를 모르며, LLM이 부족이라고 한 재료가 냉장고에 있어도 장보기로 권함 → 새 모듈로 수식어 제거·동의어 표·경계 있는 부분 일치·금지 쌍, `matched_item_id`도 이름 유사성 확인, 일반 모드에서도 부족 재료를 냉장고와 다시 맞춰 보유로 옮기고 비용 합계 재계산, 기본 양념에 굴소스·맛술·올리고당·깨 추가
  - 결과: 새 모듈 `server/src/ai/ingredient_match.rs` — 정규화(괄호·수량·수식어 제거), 동의어(계란=달걀, 소고기=쇠고기, 파=대파=쪽파=실파 등), 상위⊃하위(돼지고기⊃삼겹살·목살…, 닭고기⊃닭가슴살…, 두부⊃부침두부·찌개두부), 금지 쌍 16개(파/양파, 고추/고추장, 간장/된장, 마늘/마늘종 …), 2글자 이상 끝·앞 일치(앞 일치는 가공품 꼬리 제외). LLM `matched_item_id`는 이름이 어울릴 때만 받고 아니면 이름으로 다시 맞춤. 일반 모드에서 부족 재료가 냉장고에 있으면 보유로 옮기고 비용 합계를 남은 재료 가격으로 다시 계산. 기본 양념 12 → 16종(굴소스·맛술(미림)·올리고당·깨(통깨·참깨·볶은깨)).
- [x] **테스트**: 서버 테스트(SQLite·PostgreSQL), 정렬·재계산·매칭 표 기반 단위 테스트
  - 결과: `ingredient_match.rs` 단위 5개(점수 표 34행 등), `phase142_ai_algorithm.rs` 12개(긴급도·제외 안내·종류 섞기·재계산·재정렬·부족 재료 옮김·냉장고 전용 거절, 가짜 LLM `fast`·stub 통합). 기존 테스트는 기본 양념 16종·예시 `굴소스`→`버터`·`urgent` 키 반영. 서버 SQLite·PostgreSQL 각 415개 통과.

### Phase 143: 오늘 메뉴·등록·장보기 화면 다듬기 — 왜 이 메뉴인지, 부족 재료 장보기 메모·바로가기, 추천 조건 저장·정리, 카드 순서, 용어 통일, 임박 재료 띠·빈 냉장고, AI 답 붙여넣기 (Android)
2026-12-18 화면 UX 검토 결과 중 기존 화면을 조금 바꾸는 항목입니다(새 흐름은 Phase 144에서 Stitch 시안 뒤 진행).
- [x] **왜 이 메뉴인지(높음)**: 서버가 보내는 임박 재료 사용(`used_expiring_items`)이 어디에도 안 보임 → 접힌 카드 둘째 줄 `임박 재료 활용 · 두부 D-1, 우유 D-2`
  - 결과: 접힌 메뉴 카드 요약 아래 임박 색 둘째 줄 `임박 재료 활용 · 두부 D-1, 우유 D-2`(`MenuReasonLine`). `used_expiring_items` 이름에 `available_ingredients`의 D-day를 이름으로 맞춰 붙이고(공백·대소문자 무시, 없으면 이름만, 0일 `D-Day`·지남 `만료`), 최대 3개 뒤 `+N`, 목록이 비면 숨김. Phase 142 서버의 선택 필드 `expiring_used_count`를 DTO·도메인(`expiringUsedCount`)에 받아 더 크면 `+N` 계산에 씀(구버전 서버는 `null`).
- [x] **부족 재료 장보기 메모·바로가기(높음)**: 부족 재료가 모두 `1개`로 담기고 어느 메뉴용인지 모름, 담은 뒤 장보기로 가는 길이 없음 → 메모 `된장찌개용 · 200g · 마트 가격`, 알림에 `장보기 보기`
  - 결과: 장보기 메모를 `된장찌개용 · 200g · 이마트 1,980원`(메뉴 이름 + `required_amount` + 가장 싼 구매처, `MissingShoppingMemo`, 서버 메모 500자 안으로 자름)으로. 수량·단위 칸은 그대로(`1개`). 담은 뒤 알림을 `ShoppingShortcutPrompt`로 바꿔 `장보기 보기`를 누르면 장보기 탭으로 이동(`다시 시도`·`장보기에 추가` 알림과 같은 방식).
- [x] **추천 조건 저장·정리(중간)**: 인원수·조리 시간 등이 앱을 열 때마다 초기화, 고급 설정(GPS·동네·AI 엔진)이 일상 설정과 같은 높이, `조건 적용하기`가 창만 닫음 → 가구별 저장, 순서 정리·`고급 설정` 접기, `이 조건으로 추천받기 (오늘 N회 남음)`이 바로 추천 시작
  - 결과: 인원수·조리 시간·임박 우선·냉장고 재료만을 가구별로 기기에 저장(`AiMenuPreferences` `menu_conditions_<가구 id>`, 형식 `v1|servings=2|cook=30|expiring=1|fridge=0`, `MenuConditionDefaults`). 가구마다 처음 한 번만 적용하고 이후 화면 안 변경은 `rememberSaveable`로 유지, 바꾸면 바로 저장. 조건 창 순서 인원수 → 조리 시간 → 주재료 선택 → 냉장고 재료만 → 임박 우선 → 원하는 스타일 → `고급 설정 ▾`(접힘: GPS 칩·동네 입력·AI 엔진 선택). 아래 버튼 `이 조건으로 추천받기 (오늘 N회 남음)`(한도 없으면 괄호 없음)은 창을 닫고 바로 추천 시작, 메인 버튼과 같은 조건(오늘 한도·무료 AI 없음·빈 냉장고)에서 꺼짐.
- [x] **카드 순서(중간)**: 펼친 카드에서 큰 영상이 먼저 나와 재료·장보기 버튼이 화면 아래로 → 요약 → 냉장고 재료(임박 먼저) → 부족 재료·장보기 → 레시피·영상(한 줄)
  - 결과: 펼친 카드 순서 요약 → 냉장고에 있는 재료(D-3 이내 임박·만료 먼저 D-day 순, 나머지는 서버 순서, `AvailableIngredientOrder`) → 기본 양념 → (냉장고 재료 전용 안내) → 부족한 재료·장보기 버튼 → 레시피 링크 → 유튜브 한 줄(64dp 썸네일 + `유튜브 영상 보기`, `YoutubeCompactRow`). 누르면 기존 인앱 플레이어 창(Phase 121 이동 규칙 그대로), 영상 id가 없으면 기존 외부 링크 버튼.
- [x] **용어 통일(중간)**: 같은 동작이 `소비 완료`·`모두 먹음`·`부분 소비`, `묶음 추가`·`병 추가`, `임박` 칩에 만료 포함 → 동작은 `다 먹었어요`, 추가는 `유통기한 다른 병 추가`, 칩은 `임박·만료 N`
  - 결과: 다 먹는 동작은 `다 먹었어요`(상세 시트 버튼·수량 0 확인 창 버튼), 확인 창 제목 `다 먹음으로 처리할까요?`·본문 `다 먹음으로 기록되고`, 완료 알림 `다 먹음으로 정리했어요.`, 재추가 알림 `'우유'를 다 먹음으로 정리했어요`(받침에 따라 을/를, `ConsumedSnackbarText`), 부분 기록 카드 `먹고 남긴 양 기록 (일부 먹음)`·`다 먹음으로 처리됩니다`, 프리셋 보조 문구·끝난 품목 상태 `다 먹음`. 등록 탭 `유통기한이 다른 묶음 추가` → `유통기한 다른 병 추가`. 재고 칩 `임박 N` → `임박·만료 N`. `소비기한`(기한 종류)·통계 `소비 완료`·`소비 리포트`·활동 기록 라벨은 그대로. 이 문구를 확인하는 기존 테스트는 없음.
- [x] **임박 재료 띠·빈 냉장고(중간)**: 오늘 메뉴 첫 화면에 곧 먹어야 할 재료가 안 보이고, 냉장고가 비어도 추천 버튼이 켜짐 → 조건 카드에 `곧 먹어야 할 재료 · 두부 D-1 …`(누르면 그 재료 선택), 품목 0개면 버튼 끄고 `식재료 등록하러 가기`
  - 결과: 조건 카드에 `곧 먹어야 할 재료 · 두부 D-1 · 우유 D-2 · 시금치 D-3 (+2)`(보관 중·기한 0~3일·지나지 않음, D-day·이름 순 최대 3개, `ExpiringStrip`). 누르면 지금 고른 재료에 그 품목을 더한 채로 재료 고르기 창을 엶. 보관 품목이 0개면 추천 버튼을 끄고(`MenuGenerateGate.canGenerate`) `냉장고에 재료를 먼저 등록해 주세요`·`식재료 등록하러 가기`(등록 탭으로 이동).
- [x] **AI 답 붙여넣기(높음)**: 챗봇에 사진을 보낸 뒤 돌아오면 접힌 영역을 펼치고 붙여넣기·내용 채우기를 눌러야 함 → 돌아왔을 때 클립보드에 AI 답이 있으면 `AI 답을 찾았어요 · 우유 외 2개 [채우기]` 카드, 없으면 붙여넣기 영역 자동 펼침
  - 결과: 공유 시트를 띄우면 초안에 `awaitingAiAnswer`(저장 형태에도 저장)를 켜고, 화면에 돌아오면(`LifecycleEventObserver` `ON_RESUME`, 창 포커스를 최대 1초 기다린 뒤) 클립보드를 읽음. `AiItemImport.parse`로 읽히면 영역 맨 위에 `AI 답을 찾았어요 · 우유 외 2개` 카드와 `채우기` 버튼(기존 채우기 흐름, 누를 때만 채움), 아니면(공유 때 넣은 프롬프트 그대로 포함) 붙여넣기 영역을 펼치고 `AI 답을 복사한 뒤 여기를 누르세요` 안내(`AiAnswerClipboard`). 채우기·초기화 때 기다림 해제.
- [x] **테스트**: JVM 단위 테스트, `testDebugUnitTest`·`assembleDebug`
  - 결과: `Phase143PoliciesTest` 23개 추가(전체 793개 통과), `assembleDebug` 성공.

### Phase 144: 새 흐름 3가지 — 이 메뉴로 요리했어요(재료 한 번에 사용 처리), 등록 화면 자주 등록한 품목 칩, 장보기→냉장고 품목별 장소·유통기한 (Android)
2026-12-18 화면 UX 검토 결과 중 새 흐름이 필요한 항목입니다. Stitch 시안(프로젝트 `14231993319818513329`)을 먼저 만들고 진행합니다.
- [x] **이 메뉴로 요리했어요(높음)**: 추천 메뉴로 요리한 뒤 쓴 재료를 하나씩 찾아 `다 먹었어요`·수량 수정을 해야 함 → 펼친 카드에 `이 메뉴로 요리했어요` 버튼, 바텀시트에 맞춰진 냉장고 재료(임박 먼저, 기본 양념 제외)를 체크·`다 씀 | 일부 씀`(남은 양 스테퍼)으로 보여 주고 `재료 N개 사용 처리`로 한 번에 처리(기존 소비·수량 변경 API, 중복 방지 키). 시안: `된장찌개 재료 사용 처리 (이 메뉴로 요리했어요 바텀시트)` 화면 `07dd4ee29a744604ab46aa36b3fbf29a`
  - 결과: 펼친 카드(장보기 버튼 아래·레시피 위)에 외곽선 버튼 `이 메뉴로 요리했어요` → 바텀시트 `<메뉴명> 재료 사용 처리`. 줄은 보유 재료 중 사용 중 품목(맞춘 품목 id, 없거나 사라졌으면 이름)과 맞는 것, 기본 양념·`pantry_seasonings`·`SAUCE` 제외, D-day → 이름 순. 체크(기본 켬)·D-day 배지·`장소 · 수량단위`·`다 씀 | 일부 씀`(수량 1 초과면 일부 씀·남은 양 수량 − 1, 스테퍼 1 또는 0.5 단위, 0 < 남은 양 < 수량), `양념은 처리하지 않아요`·`재료 N개 사용 처리`(0개면 꺼짐)·`취소`, 고른 값 `rememberSaveable`. 다 씀은 기존 소비(`다 먹었어요`), 일부 씀은 보낼 때 최신 수량 기준 `quantity_delta`(이미 남은 양 이하이거나 끝난 품목이면 보내지 않아 다시 시도해도 두 번 빠지지 않음 — 소비·수정은 생성 요청이 아니어서 Phase 137 키 대상 아님), 차례 처리·진행 중 막기, `재료 N개를 정리했어요` / `N개 중 M개를 정리하지 못했어요` + 실패한 재료만 `다시 시도`. 서버 변경 없음.
- [x] **자주 등록한 품목 칩(중간)**: 우유·계란·두부처럼 매주 사는 품목도 매번 이름·장소·수량을 다시 입력 → 새 품목 등록 화면 이름 칸 위에 이 가구가 최근·자주 등록한 품목 칩(최대 8개), 누르면 이름·분류·장소·단위·수량을 지난번 값으로 채움(유통기한은 비움). 시안: `새 품목 등록 - 자주 등록한 품목 칩` 화면 `60e0f50ec97c4293bad40dc7ec0efd70`
  - 결과: 등록 탭 이름 칸 위 `자주 등록한 품목` 가로 칩(최대 8개, 없으면 숨김). 서버가 끝난 품목을 기기에 남기지 않아 가구별 기기 등록 기록(`ItemRegistrationHistory`, 90일·300개, 등록 성공·장보기에서 새 품목으로 넣은 항목, 로그아웃 때 삭제)과 기록에 없는 이름의 사용 중 품목(마지막 수정 시각)으로 90일 횟수 → 최근 순, 이름 정규화로 묶음. 누르면 이름·카테고리·장소(아직 있으면)·단위·수량을 지난번 값으로, 유통기한·사진·메모는 그대로. 등록 탭은 새 품목 전용이라 `수정 중 숨김` 조건은 해당 없음.
- [x] **장보기→냉장고 품목별 장소·유통기한(중간)**: 구매한 품목을 냉장고로 옮길 때 장소·유통기한을 한꺼번에만 정하거나 나중에 하나씩 고쳐야 함 → `구매한 N개 냉장고에 넣기` 바텀시트에서 품목마다 장소(지난번 장소 기본)·유통기한(선택)을 정하고 한 번에 넣기. 시안: `구매한 4개 냉장고에 넣기 (바텀시트)` 화면 `dad55e08308543a99baee7aa0f9ab840`
  - 결과: 기존 `냉장고에 넣기` 시트를 `구매한 N개 냉장고에 넣기`로 바꿈 — 품목마다 `이름 · 수량`, 장소 드롭다운(같은 이름 지난번 장소, 없으면 첫 장소), `유통기한 선택`(날짜 고르기·지우기, 기본 비움; 이전 일괄 `+7일` 프리셋 제거), 합치는 줄은 `기존 품목에 묶음으로 추가 · 대상`(Phase 38 유지). 지난 날짜면 `이미 지난 날짜예요` 확인(Phase 133). `N개 냉장고에 넣기`는 기존 `move-to-inventory`에 품목별 `location_id`·`expiry_date`를 담아 보내 나눠 보내기·부분 실패·이미 옮김 처리(Phase 113·138·139) 그대로.
- [x] **테스트**: JVM 단위 테스트, `testDebugUnitTest`·`assembleDebug`
  - 결과: `Phase144PoliciesTest` 17개 추가, Android `testDebugUnitTest` 810개 통과·`assembleDebug` 성공.

### Phase 145: AI 추천 알고리즘 2 — 최근 메뉴 반복 회피, 서버가 만든 추천 이유, 가구 못 먹는 재료 저장·강제 제외, 요리했어요 기록 (서버)
2026-12-18 AI 추천 품질 분석 결과 중 Phase 142 다음 순서입니다.
- [x] **최근 메뉴 반복 회피(높음)**: 어제·그제 추천받은 메뉴가 다시 맨 위에 옴 → 가구의 최근 7일 추천 결과(성공) 메뉴 이름을 프롬프트에 `최근 추천한 메뉴(피하기)`로 넣고(최대 15개), 결과에서 같은·거의 같은 이름(정규화 후 일치)은 뒤로 보냄(모두 겹치면 그대로 둠). 최근 `요리했어요` 기록 메뉴는 3일 안이면 더 강하게 뒤로
  - 결과: 추천 작업이 가구의 최근 7일 성공 추천 메뉴 이름(최근 것부터, 정규화 이름 기준 중복 없이 15개)과 최근 3일 `요리했어요` 기록을 읽어 `fast` 프롬프트에 `최근 추천한 메뉴(피하기): [...]` 규칙으로 넣고, 검증 뒤 이름이 같거나 한쪽(2글자 이상)이 다른 쪽을 품는 메뉴는 뒤로·3일 안 요리한 메뉴는 그보다 더 뒤로 보냄(안정 정렬 — 같은 등급 안 Phase 142 순서 유지, 모두 같은 등급이면 그대로). Python 워커 요청은 바꾸지 않음(Phase 146에서 LangGraph 워커로), 워커 결과도 Rust가 같은 정렬 적용. (`server/src/ai/menu_history.rs`, `server/src/routes/menu_preferences.rs`, `server/src/ai/agent.rs`)
- [x] **서버가 만든 추천 이유(중간)**: 앱이 이유 줄을 직접 조합해 기종·버전마다 달라질 수 있음 → 메뉴마다 `reason_line`(선택 필드) — 임박 재료 활용(`두부 D-1, 우유 D-2`), 고른 재료 사용, 냉장고 재료만, 조리 시간 짧음 중 앞선 것 1~2개를 짧은 한 줄로. 앱은 있으면 이 값을 우선 씀
  - 결과: 메뉴 선택 필드 `reason_line`(최대 40자, 없으면 키 없음, LLM 스키마 밖) — `임박 재료 활용 · 두부 D-1, 우유 D-2`(오늘 `D-Day`, 3개 이상 ` +N`) → `고른 재료 사용 · 감자` → `냉장고 재료만` → `N분 요리`(15분 이하) 중 앞선 1~2개를 ` · `로 이음, 길면 이름 수를 줄이거나 첫 조각만. (`server/src/ai/menu_history.rs`, `server/src/ai/schema.rs`, `docs/02-architecture/04-api-spec.md`)
- [x] **가구 못 먹는 재료 저장·강제 제외(높음)**: 알레르기·싫어하는 재료를 매번 입력해야 하고, 요청 `exclude_ingredients`도 프롬프트 문구에만 맡김 → 마이그레이션 `0019`에 가구 설정(못 먹는 재료 최대 20개), `GET/PUT /households/{id}/menu-preferences`(구성원 누구나 읽기, 쓰기도 구성원), 추천 때 요청 제외 재료와 합쳐 프롬프트에 넣고 결과 검증에서 Phase 142 매칭으로 걸러 해당 재료를 쓰는 메뉴는 빼고 안내
  - 결과: 마이그레이션 `0019_add_menu_prefs_cooked`의 `household_menu_preferences`, `GET/PUT /households/{id}/menu-preferences`(구성원 누구나, 공백 제거·대소문자 무시 중복 제거 뒤 20개·50자, 어기면 `422`). 추천 때 가구 저장분 + 요청 `exclude_ingredients`를 합쳐 프롬프트 `못 먹는 재료(…절대 사용 금지)` 규칙·요청 조건 JSON(20개까지)에 넣고, 결과의 보유(맞춘 품목 이름 포함)·부족 재료·양념이 Phase 142 매칭(금지 쌍 제외)으로 맞으면 메뉴를 빼고 `못 먹는 재료(새우, 땅콩)가 들어간 메뉴 N개를 뺐어요` 안내, 모두 빠지면 기존 `NO_MENU_FOUND`. (`server/src/routes/menu_preferences.rs`, `server/src/ai/menu_history.rs`, `server/migrations/{postgres,sqlite}/0019_add_menu_prefs_cooked.sql`)
- [x] **요리했어요 기록(중간)**: 앱의 `이 메뉴로 요리했어요`(Phase 144)를 서버가 모름 → `POST /menu-recommendations/{id}/menus/{index}/cooked`(중복 방지 키, 같은 메뉴 하루 한 번), 마이그레이션 `0019`에 `menu_cooked_events`(가구·추천·메뉴 이름·시각, 보존 정리 대상 180일), 반복 회피에 사용
  - 결과: `POST /households/{id}/menu-recommendations/{rid}/menus/{index}/cooked`(본문 없음, 다른 경로처럼 가구 경로 아래) — 새 기록 `201`, 같은 가구·같은 정규화 메뉴 이름·같은 KST 날짜면 처음 기록을 `200 already_recorded: true`(가구 잠금 + 유니크 인덱스), 없는/다른 가구 추천 `404`, 성공 추천 아님 `400`, 없는 메뉴 번호 `404 MENU_NOT_FOUND`, `Idempotency-Key` 대상 추가. `menu_cooked_events`(인덱스 `(household_id, cooked_at)`·`(cooked_at)`), 180일 지난 기록 주기 정리. (`server/src/routes/menu_preferences.rs`, `server/src/idempotency.rs`, `server/src/services/retention.rs`, `server/src/jobs.rs`)
- [x] **테스트**: 서버 테스트(SQLite·PostgreSQL), 반복 회피·이유 줄·제외 재료·기록 API 권한·중복 방지
  - 결과: `menu_history.rs` 단위 9개, `menu_preferences.rs` 단위 1개, `server/tests/phase145_ai_algorithm2.rs` 통합 9개. 서버 SQLite·PostgreSQL 각 434개 통과. (`docs/04-guides/03-testing-strategy.md` 3.63절)

### Phase 146: AI 추천 알고리즘을 LangGraph 그래프 중심으로 — 단계별 노드, 조건 분기 재생성, Rust 규칙과 같은 매칭 표 (Python 워커·서버)
2026-12-18 사용자 요청: 추천 알고리즘 개선은 LangGraph 중심으로 진행합니다. 지금 워커 그래프는 `load_inventory → deep_research → verify_and_match` 일직선이고, Phase 142·145 알고리즘은 Rust `fast` 경로에만 있음. Rust는 계속 인증·한도·DB·최종 검증 권한자이자 `fast` 대체 경로로 남기고, 알고리즘 단계는 LangGraph 노드로 옮깁니다.
- [x] **그래프 노드 분리(높음)**: `prioritize_inventory`(긴급도 점수·기한 지난 품목 분리·`urgent`/`opened`) → `build_context`(최근 메뉴·요리했어요·못 먹는 재료·고른 재료) → `generate`(기존 DeepAgents 조사) → `verify_and_match`(정규화·동의어·금지 쌍·부족→보유 재매칭·비용 재계산) → `policy_filter`(못 먹는 재료·냉장고만) → `rerank`(고른 재료·임박 재료 활용·반복 회피) → `explain`(`reason_line`·`used_expiring_items`·`expiring_used_count`), 각 노드는 순수 함수로 그래프 없이도 테스트
  - 결과: 워커 `app/services/menu_graph.py` — `prioritize_inventory → build_context → generate → verify_and_match → policy_filter → rerank → explain`, 각 노드는 순수 함수(`urgency_score`·`prioritize_inventory`·`build_context`·`verify_candidates`·`policy_filter`·`rerank`·`explain`)를 부르며 Rust 규칙·문구와 같음. 상태는 `TypedDict`(`MenuGraphState`), Phase 148용 `route` 예약, `langgraph`는 컴파일할 때만 가져옴. 기능 문서 2.10절.
- [x] **조건 분기 재생성(높음)**: 걸러진 뒤 쓸 수 있는 메뉴가 2개 미만이면 마감·LLM 호출 상한(Phase 124 20회) 안에서 한 번만 `generate`로 되돌아가 뺀 이유(못 먹는 재료·냉장고 밖 재료·반복 메뉴)를 알려 주고 다시 생성, 그래도 부족하면 남은 메뉴로 끝냄
  - 결과: `policy_filter` 뒤 쓸 메뉴 2개 미만 + 이번 차례에 뺀 메뉴 있음(또는 0개) + 재생성 0회 + 마감 30초 이상·LLM 호출 20회 미만이면 `generate`로 한 번만 — 프롬프트 `[다시 생성]` 절에 뺀 메뉴별 이유(못 먹는 재료·냉장고 밖 재료)·최근 메뉴와 겹침·이미 고른 메뉴. 두 번째 결과는 앞 차례 메뉴 뒤에 붙이고, 그래도 부족하면 남은 메뉴로 끝냄.
- [x] **요청 확장(중간)**: Rust→워커 요청에 선택 필드 `recent_menus`·`recently_cooked`·`avoid_ingredients`, 재고 행 `urgency_score`·`opened`·`storage_type` 추가(옛 워커는 무시), 워커 응답의 `reason_line`·`expiring_used_count` 보존. Rust는 받은 결과를 Phase 142·145 규칙으로 다시 검증
  - 결과: Rust `build_worker_request`가 `recent_menus`·`recently_cooked`·`avoid_ingredients`(가구 저장 + 요청 합친 전체, 각 100개·300자)와 재고 행 `urgency_score`·`opened`·`storage_type`을 보냄(`request`는 원래 요청 그대로). 워커 스키마는 모두 선택(기본 빈 값), 응답 메뉴에 `reason_line`·`expiring_used_count`(LLM 스키마에는 없음), 안내는 `notices`. Rust는 받은 값을 Phase 142·145 규칙으로 다시 계산. 기능 문서 2.6절 계약 갱신.
- [x] **같은 매칭 표(중간)**: 동의어·포괄 관계·금지 쌍·수식어·기본 양념 표를 JSON 파일로 두고 Rust(`include_str!`)·Python이 각각 복사본을 읽으며, 두 파일이 같은지 서버 테스트로 확인
  - 결과: `server/src/ai/ingredient_rules.json`(Rust `include_str!` + `serde`, `LazyLock`으로 한 번)과 `legacy/fastapi-server/app/services/ingredient_rules.json`(Python `ingredient_match.py`) — 수식어·동의어·상위⊃하위·금지 쌍·가공품 낱말·맛 접두어·허용 꼬리·흔한 2글자·기본 양념 16종·별칭. 서버 테스트 `ingredient_rules_files_are_identical`·`shared_rules_json_matches_python_copy`가 두 파일을 비교.
- [x] **매칭 오판 수정(높음, Phase 142 검토)**: 띄어쓴 가공품(`딸기 우유`·`토마토 소스`·`우유 식빵`)이 낱말 일치(85)로, `배추↔양배추`·`버터↔땅콩버터`·`우유↔바나나우유`·`크림↔아이스크림`이 뒷부분 일치(70)로, `간장↔간장게장`·`버터↔버터쿠키`·`새우↔새우깡`이 앞부분 일치(60)로 잘못 연결됨 → 낱말 일치에도 가공품 꼬리·금지 쌍 확인, 뒷부분 일치는 필요한 재료가 짧은 쪽일 때만·맛 접두어(바나나·딸기·초코·땅콩·아이스) 제외, 앞부분 일치는 허용 꼬리 목록(슬라이스·채·큐브 등)으로, 금지 쌍 추가
  - 결과: Rust·Python 같은 규칙 — 낱말 일치는 맞은 낱말 뒤 가공품 낱말·앞 맛 접두어·다른 낱말 금지 쌍이면 아님, 끝 일치는 필요한 재료가 짧은 쪽이고 앞에 붙은 말이 맛·복합 접두어가 아닐 때만, 앞부분 일치는 허용 꼬리(`슬라이스`·`채`·`큐브`·`다짐` 등)만, 금지 쌍 `배추/양배추`·`버터/땅콩버터`·`크림/아이스크림` 추가. 못 먹는 재료는 `avoid_hit`(점수 또는 2글자 이상 포함)로 넓게 유지. 표 기반 테스트(Rust 30+14쌍, Python 35+19쌍).
- [x] **부족→보유 재매칭 보수화(중간, Phase 142 검토)**: 점수 60 이상이면 가격 있는 부족 재료를 보유로 옮겨 장보기·비용에서 빠지고, 양이 모자라 부족이라 한 경우도 옮기며, 옮긴 뒤 남은 재료에 가격이 없으면 합계가 비어 버림 → 85 이상만 옮기고 보유량이 필요량보다 분명히 적으면 유지, 합계는 LLM 합계에서 옮긴 재료 최저가를 빼는 식으로
  - 결과: 85점 이상만 옮기고, 필요량과 보유량이 같은 단위로 읽히며 필요량이 더 많으면 부족으로 둠(`kg`→`g`, `l`→`ml`). 합계는 LLM 합계 − 옮긴 재료 최저가(0 하한, LLM 합계 없으면 남은 재료 최저가 합), 남은 부족 재료가 없으면 `null`(`remapped_totals`).
- [x] **운영 기본 경로(결정 필요)**: 워커(`py-ai` 프로필)는 1GB VM 메모리 때문에 기본 꺼져 있음 — 켜는 것은 사용자 결정으로 남기고, 꺼져 있어도 Rust `fast`가 같은 규칙을 적용
  - 결과: 기본값 유지(꺼짐), 켜기는 사용자 결정
- [x] **테스트**: 워커 `ruff`·`AI_MENU_MODE=stub pytest`(노드 단위·그래프 분기·재생성 1회 상한), 서버 SQLite·PostgreSQL(요청 필드·매칭 표 동일성)
  - 결과: 워커 `ruff check .` 통과, `AI_MENU_MODE=stub pytest` 163개(기존 70 + 그래프 5 + 새 `tests/test_phase146_worker_graph.py` 88개: 노드 단위·실제 그래프 분기·재생성 1회 상한·확장 요청). 서버 `cargo fmt --check`·`clippy -D warnings`, SQLite·PostgreSQL 각 447개(요청 필드·매칭 표 동일성·재매칭).

### Phase 147: Phase 143·144 검토 수정 — 요리했어요 재시도 중복 차감, 시트 닫힘, 추천 이유 D-day, 로그아웃 뒤 등록 기록 (Android)
2026-12-18 Phase 142~144 코드 검토 결과 중 Android 항목입니다(서버 매칭 항목은 Phase 146에 포함).
- [x] **요리했어요 재시도 중복 차감(중간)**: 수량 변경 응답만 끊기고 목록 동기화도 실패하면, 나중에 `다시 시도`가 로컬 옛 수량으로 같은 차이를 다시 보내 두 번 빠짐 → 재시도 전에 목록 동기화를 먼저 하고 실패하면 보내지 않음
  - 결과: `다시 시도`(실패한 재료만)는 항상, 첫 시도도 앞선 시도가 연결 오류 뒤 목록 동기화에 실패했으면 차이를 계산하기 전에 `syncItems`를 먼저 하고, 실패하면 보내지 않고 `연결을 확인한 뒤 다시 시도해 주세요.` + `다시 시도`(`CookedUsageRetryPolicy`, `MainViewModel.applyCookedUsage`).
- [x] **요리했어요 시트 닫힘(중간)**: 오프라인이거나 이미 처리 중이면 아무 일도 하지 않는데 시트가 닫혀 고른 내용이 사라짐 → 시작했을 때만 닫고, 못 했으면 이유 안내
  - 결과: `applyCookedUsage`가 시작 여부(`Boolean`)를 돌려주고 시트는 `true`일 때만 닫음. 오프라인은 기존 안내 띠·문구, 처리 중이면 `이미 처리 중이에요.`, 시트·고른 값은 그대로.
- [x] **추천 이유 D-day(낮음)**: 서버 `used_expiring_items`는 냉장고 품목 이름(`국산 두부 1모`)이고 앱은 AI 재료 이름(`두부`)으로 찾아 D-day가 거의 안 붙음 → 냉장고 품목 이름·`matched_item_id`로 찾기
  - 결과: `ExpiringNameResolver` — 같은 이름(공백·대소문자 무시) 사용 중 품목의 가장 이른 D-day(없으면 그 품목에 `matched_item_id`로 맞춰진 AI 재료의 D-day), 표시는 맞춰진 AI 재료 짧은 이름(없으면 품목 이름), 냉장고에 없으면 예전처럼 AI 재료 이름으로 찾기. 화면은 사용 중 품목을 순수 데이터(`ReasonInventoryItem`)로 넘김.
- [x] **로그아웃 뒤 등록 기록(낮음)**: 등록 직후 로그아웃하면 늦게 쓴 자주 등록 기록이 지운 뒤에 남을 수 있음 → 세션 세대 확인 또는 쓰기 완료 뒤 지우기
  - 결과: `ItemRegistrationHistory`에 세션 세대(`SessionGeneration`) — `clearAll`이 같은 잠금 안에서 세대를 올리고 지우며, `recordRegistrations`는 시작 때 세대를 받아 두고 쓰는 순간 바뀌었으면 쓰지 않음.
- [x] **테스트**: JVM 단위 테스트, `testDebugUnitTest`·`assembleDebug`
  - 결과: `Phase147PoliciesTest` 14개(다시 시도 전 동기화 판정, 추천 이유 이름·D-day 찾기, 세대 확인·잠금). Android 824개 통과·`assembleDebug` 성공.

### Phase 148: LangGraph 결정(decision) 노드로 비용 최적화 — 실행 등급 고르기, 가격 조사 뒤로 미루기, 실패 시 한 단계 올리기 (Python 워커·서버)
2026-12-18 사용자 제안: LangGraph 노드 중에 결정 모델을 두어 비용을 최적화합니다. 지금은 요청마다 같은 경로(레시피 검색·가격 조사·합성)를 다 돌아 무료 한도(OpenAI 토큰, Gemini 요청·검색)를 고르게 쓰지 못함. Phase 146 그래프 위에 얹습니다.
- [x] **결정 노드 `route_decision`(높음)**: `build_context` 다음에 실행 등급을 고름 — `lite`(합성 1회, 웹 검색 없이 결정론적 검색 링크), `standard`(레시피 검색 + 합성), `deep`(기존 DeepAgents 조사). 판단 재료는 재고 수·고른 재료·임박 재료 수·냉장고만 여부·가격 비교 필요 여부·버킷별 남은 한도(`usage_totals`)·남은 마감 시간. 기본은 규칙 기반(비용 0), 결과와 이유를 상태에 남김
  - 결과: `menu_graph.py`에 순수 함수 `route_features`·`decide_route(features, settings) -> Route{tier, reason, decided_by, price_research}`와 노드 `route_decision`(`build_context`→`route_decision`→`generate`). 규칙 표(앞에서부터 먼저 맞는 행): ① 마감까지 60초 미만 → `lite`(가격 조사 없음) ② 실행 버킷 또는 `openai_bulk`가 `LOW`/`EXHAUSTED` → `lite` ③ 냉장고 재료만·재고 5개 이하 → `lite` ④ Gemini 검색 남은 횟수 0·재고 5개 이하 → `lite` ⑤ 가격 비교 필요·Gemini 검색 2회 이상 남음·마감까지 120초 이상 → `deep` ⑥ 그 밖 → `standard`. 기준값은 모듈 상수(`ROUTE_LITE_MAX_SECONDS`·`ROUTE_DEEP_MIN_SECONDS`·`ROUTE_FEW_ITEMS`·`ROUTE_DEEP_MIN_SEARCHES`). 실행: `lite` = 실행 버킷(Rust가 예약한 버킷)으로 `SYNTHESIS` 1회(마감에 맞춘 제한 시간·SDK 재시도 0회, 형식 오류면 `REPAIR` 1회), `standard` = Gemini Grounding 레시피 검색 1회(쓸 수 있을 때) + `SYNTHESIS`, `deep` = DeepAgents 감독 에이전트(`recipe_researcher`만, 가격 조사 없음). 감독 에이전트는 `deep`일 때만 만듦(지연 생성). 검색하지 않은 칸은 기존 결정론적 검색 링크로 채움.
- [x] **결정 모델(선택, 중간)**: `AI_DECISION_MODE=rules|model`(기본 `rules`). `model`이면 규칙 점수가 애매할 때만 가장 싼 버킷 모델에 짧은 입력(요약 특징만, 입력·출력 토큰 상한)으로 등급을 묻고, 실패·시간 초과·이상한 답이면 규칙 결과. 사용량은 새 단계 `DECISION`으로 기록
  - 결과: 애매함 = ①·② 행(마감·한도)이 아니고 재고 수가 5 ± 2개(3~7개). 그때만 `DECISION` 라우팅(`gemini_free` → `openai_bulk`, strict 가드·예약 그대로)으로 묻는다 — Gemini는 `flash-lite` 모델(없으면 기본 모델)·`responseSchema` `{"tier"}`·남은 요청 5회 이상일 때만, 아니면 `openai_bulk`. 입력은 재료 이름 없이 개수·여부·남은 검색·남은 시간·허용 등급만(1200자 상한 ≈ 400토큰), 출력 60토큰, 제한 시간 `min(8초, 남은 시간 − 60초)`(1초 미만이면 묻지 않음), 실행당 LLM 호출 20회 상한에 포함. 답은 허용 등급(⑤ 조건을 못 채우면 `deep` 제외) 안에서만 받고, 실패·시간 초과·이상한 답이면 규칙 결과(`decided_by=rules`, 이유 끝에 `(결정 모델 실패·규칙 사용)`). 사용량은 `task_role=DECISION`. 워커 설정 `ai_decision_mode`, `compose.prod.yml` 워커 환경 41개, `server/.env.example`.
- [x] **가격 조사 뒤로 미루기(높음)**: 가격 조사를 생성 전에 하지 않고 `verify_and_match` 뒤 조건 분기로 — 냉장고만이 아니고 최종 메뉴에 부족 재료가 있을 때만, 최종 메뉴의 부족 재료(중복 제거·최대 N개)만 다이소(무료) → Gemini 검색 순으로 조사
  - 결과: 최종 메뉴가 정해진 `rerank` 뒤 조건 분기 노드 `price_lookup`(`route.price_research`·냉장고 재료만 아님·가격 없는 부족 재료 있음일 때만, 아니면 바로 `explain`). 부족 재료 이름을 공백·대소문자 무시로 중복 제거해 최대 8개, 다이소 편의점 상품 조회(무료, 이름이 들어간 상품 최저가 2개, 워커 마감 적용) → 못 찾은 것만 Gemini Grounding 1회(`PRICE_RESEARCH`, `재료 | 판매처 | 가격 | URL` 줄을 읽음, 검색 한도 남았을 때만). 빈 가격 칸만 채우고 `verify_price_options`로 합계 다시 계산. 마감까지 20초 미만이면 건너뜀(`skipped`), 마감·호출 상한에 걸리면 찾은 만큼만. 찾지 못한 칸은 결정론적 장보기 검색 링크. 생성 프롬프트(`lite`·`standard`·`deep` 모두)는 가격을 비워 두라고 안내.
- [x] **실패 시 한 단계 올리기(중간)**: 쓸 메뉴가 2개 미만이면 Phase 146 재생성 분기를 한 등급 위로(`lite→standard→deep`) 한 번만, 마감·LLM 호출 상한 안에서
  - 결과: Phase 146 재생성(최대 1회, 마감 30초·호출 상한) 차례를 한 등급 위로 실행하고 `route.escalated_from`에 이전 등급을 남김(`deep`은 그대로 `deep`). 올릴 수 있을 때(다음 등급에 필요한 시간 `standard` 30초·`deep` 60초가 남음)는 뺀 메뉴가 없어도 메뉴 2개 미만이면 재생성, 올릴 수 없으면 Phase 146 조건(뺀 메뉴 있음·0개) 그대로.
- [x] **기록·확인(중간)**: 응답에 `route`(등급·이유·`rules`/`model`)를 남겨 Rust가 `usage_summary.breakdown`·로그에 기록, 진단 화면용 일별 등급 분포. Rust `fast` 경로도 부족 재료가 없으면 가격 조사를 건너뜀
  - 결과: 워커 200 응답 `route` `{tier, reason, decided_by, escalated_from?, price_lookup: done|skipped|none}`. Rust `parse_route`가 허용 값만 남기고(틀리면 버리고 결과는 받음) 로그 `AI worker route: tier=… decided_by=… escalated_from=… price_lookup=…`, 저장 결과 `result_json`에 메타데이터 키 `route`(마이그레이션 없음, 결과 파서는 모르는 키 무시) → 응답 `usage_summary.route`(생성·단건·목록·`/usage` `recent_runs`, 워커 결과일 때만). `DECISION` 사용량은 별도 허용 목록 없이 그대로 `ai_usage_logs`에 기록(상수 `TASK_DECISION`·라우팅 `gemini_free → openai_bulk` 추가). 일별 등급 분포는 등급이 집계 가능한 열이 아니라 건너뜀(실행별 등급은 `/usage` 최근 실행에서 보임). Rust `fast` 경로는 바꾸지 않음 — 가격 조사가 합성 1회 전에 있어야 그 결과가 가격에 반영되고, 합성 뒤 가격 후속 단계가 원래 없으며, 냉장고 재료만이면 이미 건너뛰므로 "합성 뒤 부족 재료가 없으면 건너뜀"은 이미 그런 상태.
- [x] **테스트**: 워커 `ruff`·`AI_MENU_MODE=stub pytest`(등급 규칙 표, 결정 모델 실패 시 규칙 대체, 가격 조사 분기, 등급 올리기 1회 상한), 서버 SQLite·PostgreSQL(`DECISION` 사용량·`route` 기록)
  - 결과: 워커 새 `tests/test_phase148_worker_route.py` 39개(규칙 표 12행·애매함·특징, 결정 모델 애매할 때만·이상한 답·예외·시간 초과·허용 밖 등급 → 규칙, 프롬프트 상한·답 읽기, 부족 재료 중복 제거·8개 상한·합계 재계산·다이소/검색 답 읽기, 그래프 컴파일·가격 분기 탐/건너뜀·등급 올리기 1회·마감·deep 유지, 워커 `lite`·짧은 마감·`deep`+다이소→Gemini·`standard`·올리기·호출 상한·결정 모델 Gemini/openai_bulk `DECISION` 사용량·실패 대체·strict/마감). 기존 워커 테스트는 감독 에이전트 경로를 보도록 등급을 `deep`으로 고정하고 `deep`의 다이소·가격 도구 없음·응답 `route`에 맞춤. 워커 5개 파일 202개(이전 163), CI 워커 묶음 197개, `ruff` 통과. 서버 `worker.rs`·`quota.rs` 단위 2개 + `ai_py_worker.rs` 4개(`DECISION`·`route` 기록, 옛 워커·폴백 시 없음, API 저장·단건·`/usage`, `fast` 결과에 없음) — SQLite·PostgreSQL 각 453개, `fmt`·`clippy` 통과.

### Phase 149: Phase 145 앱 연결 — 못 먹는 재료 설정 화면, 요리했어요 서버 기록, 서버 추천 이유 우선 (Android)
2026-12-18 Phase 145 서버 기능을 앱에 연결합니다. 새 화면 Stitch 시안: `못 먹는 재료 (설정 하위 화면)` `30b344e24d65417dbb82d3d1a102c579`.
- [x] **못 먹는 재료 설정 화면(높음)**: 설정 → `못 먹는 재료`, 안내 카드·입력·추가·지우기 칩·`N / 20개`·예시 칩(실제 재료 이름: 새우·게·땅콩·호두·우유·밀가루·돼지고기)·저장, `GET/PUT /households/{id}/menu-preferences`, 오프라인·저장 실패 안내, 회전에도 편집 내용 유지. 추천 조건 창에 `못 먹는 재료 N개 적용 중` 한 줄과 바로가기
  - 결과: `전체` 탭에 `AI 메뉴 추천` 묶음·`못 먹는 재료` 줄(저장 개수 `N개`/`미설정`)을 두고, 누르면 탭 화면 위에 덮는 하위 화면 `AvoidIngredientsScreen`(뒤로·제목, 안내 카드, `재료 이름 (예: 새우)` + `추가`(키보드 완료 키도), 지우기 칩, `N / 20개`, `자주 쓰는 예시` + 칩(이미 적은 것 숨김), `마지막 수정: 12월 18일`(KST), 전체 너비 `저장` — 바뀌었을 때만 켜지고 저장 중 꺼짐). 서버와 같은 정리(앞뒤 공백·빈 값·대소문자 무시 중복, 50자·한 줄, 정리 뒤 20개 넘으면 `최대 20개까지 적을 수 있어요`)는 `AvoidIngredients`. 열 때마다 서버 값을 받고(실패·오프라인이면 문구 + `다시 시도`), 저장 실패는 편집 내용을 두고 문구, `422`는 검증 문구(`못 먹는 재료` 필드 이름 추가), 바뀐 채로 나가면 `저장하지 않고 나갈까요?`. 편집·입력은 `rememberSaveable`(줄바꿈으로 이은 문자열), 하위 화면 열림도 `rememberSaveable`. 가구별 값은 `MainViewModel.avoidIngredients`(지금 가구만, 로그아웃 때 지움). 추천 조건 창 스타일 입력 아래 `못 먹는 재료 N개 적용 중`(0개·모름이면 `못 먹는 재료 설정`) — 누르면 창을 닫고 하위 화면으로, 돌아오면 다시 받음.
- [x] **요리했어요 서버 기록(중간)**: `이 메뉴로 요리했어요` 처리 뒤 `POST /households/{id}/menu-recommendations/{rid}/menus/{index}/cooked`(중복 방지 키) — 재료 처리와 별개로 실패해도 안내 없이 한 번 재시도 후 포기, 같은 날 이미 기록이면 조용히 성공
  - 결과: 시트에서 처리를 시작하면(체크 1개 이상으로 확인한 경우) 처리 하나에 한 번 `Idempotency-Key`를 만들고(`CookedMenuRecordRequest`), 재료 처리가 끝난 뒤 결과와 상관없이 기록을 보냄. 실패하면 1.5초 뒤 같은 키로 한 번만 다시(연결 오류·5xx·408·409·429일 때, `404`/`400`은 바로 포기) 보내고 포기(`Log.w`만). `already_recorded`(200)도 성공. 목록 동기화 실패로 재료를 보내지 못한 경우는 `다시 시도`에서 같은 키로 이어 보내고, 실패한 재료만 `다시 시도`할 때는 다시 기록하지 않음. 메뉴 번호는 화면 순서가 아니라 서버 `menus` 위치(`CookedMenuIndex.serverIndexOf`, 화면도 서버 순서 그대로)이고 찾지 못하면 기록을 건너뜀.
- [x] **서버 추천 이유 우선(낮음)**: 메뉴 `reason_line`이 있으면 그 값, 없으면(옛 결과) Phase 143·147 규칙
  - 결과: `RecommendedMenuDto.reasonLine`(선택)·도메인 `RecommendedMenu.reasonLine`(앞뒤 공백 제거, 빈 값은 `null`), 카드 둘째 줄은 `MenuReasonText.of` — 값이 있으면 그대로, 없으면 `MenuReasonLine.build`.
- [x] **테스트**: JVM 단위 테스트(목록 정리·검증·DTO), MockWebServer(GET/PUT·요리했어요 201/200), `testDebugUnitTest`·`assembleDebug`
  - 결과: `Phase149PoliciesTest` 23개(정리·한도·추가·예시 숨김·바뀜 확인·저장 버튼·KST 날짜·조건 창 줄·422 문구·추천 이유 우선·DTO `reason_line`·서버 메뉴 위치·키·다시 시도 판정), `Phase149RepositoryTest` 7개(MockWebServer: GET·저장 전 `null`·PUT 본문·422 문구·요리했어요 201 + `Idempotency-Key`·200 `already_recorded`·404). Android 854개 통과·`assembleDebug` 성공.

### Phase 150: AI 추천 알고리즘 3 (LangGraph) — 조리 시간 지키기, 메뉴 종류 다양성, 양 부족 표시, 자주 해 먹는 종류 반영 (Python 워커·서버)
2026-12-18 AI 추천 품질 분석 결과 남은 항목입니다. LangGraph 노드(`policy_filter`·`rerank`·`explain`)에 넣고, Rust 최종 검증·`fast` 경로도 같은 규칙(공유 JSON 표)을 씁니다.
- [x] **조리 시간 지키기(높음)**: `max_cook_minutes`를 프롬프트에만 맡겨 30분 조건에 60분 메뉴가 나옴 → 조리 시간이 조건보다 분명히 길면(조건 × 1.2 그리고 +10분 초과) `policy_filter`에서 빼고 재생성 피드백 사유에 넣음, 조리 시간이 없는 메뉴는 유지
  - 결과: 워커 `cook_time_exceeds`(정수 `C × 10 > M × 12` 그리고 `C > M + 10`)로 `policy_filter`가 빼고 사유 `cook_time_over` → 재생성 피드백 `- 갈비찜: 조리 시간이 조건보다 김(90분, 조건 30분 이내)`, `explain`이 안내 `조리 시간이 긴 메뉴 N개를 뺐어요`. Rust `filter_long_cook_menus`가 모든 경로(stub·워커·fast)에서 같은 기준으로 다시 빼고 같은 안내를 `fallback_notice`에(못 먹는 재료 안내 다음), 모두 빠지면 기존 `422 NO_MENU_FOUND`/`NO_FRIDGE_ONLY_MENU_FOUND`(한도 미차감).
- [x] **메뉴 종류 다양성(중간)**: 찌개만 세 개처럼 같은 종류가 몰림 → 제목 규칙(공유 표: 국물·볶음·구이·조림·무침/나물·면·밥/덮밥/죽·전·샐러드·기타)으로 `dish_type`(선택 필드)을 붙이고 `rerank`에서 위 2개가 같은 종류면 다음 다른 종류를 올림(앞선 규칙 우선), 모두 같은 종류면 재생성 피드백에 `다른 종류도 섞어 주세요`
  - 결과: `ingredient_rules.json`에 `dish_types`(9개 규칙, 이름 끝 `suffixes`·어디서나 `contains`, 가장 뒤에서 끝나는 낱말 → 긴 낱말 → 앞선 규칙)·`dish_type_other`(`기타`) 추가, Rust `classify_dish_type`·Python `classify_dish_type`(`김치볶음밥→밥`, `제육볶음→볶음`, `된장찌개→국물`, `탕수육→기타`). 메뉴 선택 필드 `dish_type`(Rust 다시 계산). `diversify_top_two`: 위 두 메뉴가 같은 종류(`기타` 제외)면 둘째와 반복 등급·고른 재료 수가 같은 다른 종류 첫 메뉴를 둘째로. 워커는 한 차례 메뉴 3개 이상이 모두 같은 종류면 재생성이 일어날 때만 `- 메뉴 종류가 모두 국물이에요: 다른 종류도 섞어 주세요`(이것만으로 재생성하지 않음).
- [x] **양 부족 표시(중간)**: 냉장고에 조금만 있어도 보유로 보임 → 필요량·보유량을 같은 단위로 읽을 수 있고 보유가 모자라면 보유 재료에 `insufficient: true`(선택 필드)와 이유 줄 대신 `양 부족 가능` 표시 근거, 임박 재료 점수는 유지
  - 결과: 맞춘 보유 재료(`matched_ingredient`/`_matched_ingredient`)에 Phase 146 양 읽기로 같은 단위 묶음(`g`/`kg`, `ml`/`l`, 새로 `개`/`ea`)이고 보유가 모자라면 `insufficient: true`(아니면 키 없음). 이유 줄은 기존 1~2개 조각 끝에 ` · 양 부족 가능`을 40자 안일 때만(다른 이유가 없으면 `양 부족 가능`만). 임박 재료 점수·`expiring_used_count` 그대로.
- [x] **자주 해 먹는 종류 반영(낮음)**: 요리했어요 기록(Phase 145)을 반복 회피에만 씀 → 최근 60일 요리 기록의 종류 빈도를 워커 요청 `cooked_dish_types`로 넘겨 같은 점수대에서 자주 해 먹는 종류를 살짝 앞으로(반복 회피·임박 재료보다 뒤)
  - 결과: `load_menu_history`가 최근 60일 `menu_cooked_events`(최근 것부터 200행)를 분류해 `MenuHistory.cooked_dish_types`(`기타` 제외), 워커 요청 `cooked_dish_types: {종류: 횟수}`(선택, 워커 기본 `{}`, 50종·20자·0~10000). `cooked_type_tiebreak`: (반복 등급, 고른 재료 수, 임박 재료 점수 — `prioritize_expiring`일 때만, 요리 횟수) 안정 정렬로 마지막 동점 처리만. Rust `fast`·`stub`도 같은 함수.
- [x] **테스트**: 워커 `ruff`·`AI_MENU_MODE=stub pytest`(조리 시간·종류 분류 표·다양성 재정렬·양 부족 파싱), 서버 SQLite·PostgreSQL(같은 규칙·요청 필드·표 동일성)
  - 결과: 워커 `tests/test_phase150_worker_algo.py` 68개(조리 시간 표 12행·종류 표 32행·다양성·동점 처리·양 부족 표 12행·이유 줄·재생성 피드백·실제 그래프 2개·요청 필드), 워커 6개 파일 270개 통과. 서버 단위 +7(`menu_history.rs` 6·`ingredient_match.rs` 1)·`phase150_ai_algorithm3.rs` 8개(stub·워커·fast 경로, 60일·200행, 옛 결과 읽기), 기존 `ai_py_worker.rs` 요청 키·`phase145_ai_algorithm2.rs` 순서 기대값 갱신. SQLite·PostgreSQL 각 468개 통과.

### Phase 151: Phase 150 앱 표시 — 메뉴 종류 표시, 양 부족 재료 표시, 조리 시간 안내 (Android)
2026-12-18 Phase 150 서버 필드를 앱에 보여 줍니다.
- [x] **메뉴 종류(낮음)**: 접힌 카드 제목 옆 작은 라벨 `국물`·`볶음` 등(`dish_type`, `기타`·없음은 숨김)
  - 결과: DTO·도메인 `dish_type`(선택, 앞뒤 공백 제거) 추가. 접힌 카드 제목 옆 회색 알약 라벨(`MenuDishTypeLabel`), 서버 9종(`국물`·`볶음`·`구이`·`조림`·`무침/나물`·`면`·`밥`·`전`·`샐러드`)만 보이고 `기타`·없음·빈 값·모르는 값은 숨김, 화면 읽기 `메뉴 종류 국물`.
- [x] **양 부족 재료(중간)**: 펼친 카드 냉장고 재료 줄에 `양 부족 가능` 표시(`insufficient`), `이 메뉴로 요리했어요` 시트에서 해당 재료 기본값 `다 씀`
  - 결과: 재료 `insufficient`(`true`만 표시, 없거나 `false`면 아님). 냉장고 재료 칩 끝에 `양 부족 가능`(임박 재료와 같은 주황 경고 톤, 오류 빨강 아님). 요리했어요 줄 `CookedUsageRow.insufficient`(맞춘 품목 id, id 없으면 이름으로 연결) → 기본값 수량과 상관없이 `다 씀`(체크), 나머지는 Phase 144 그대로. 서버 `reason_line`의 ` · 양 부족 가능`은 Phase 149 규칙대로 그대로 표시.
- [x] **조리 시간 안내(낮음)**: 조리 시간 조건을 걸었으면 결과 위 안내(`fallback_notice`)를 그대로 보여 주는지 확인하고, 카드 조리 시간이 조건보다 길면 회색 `조건보다 김` 표시
  - 결과: `fallback_notice`는 Phase 23부터 결과 위 안내 띠(`FallbackNoticeBanner`)에 앞뒤 공백만 지워 그대로 보여 줌을 확인(`조리 시간이 긴 메뉴 N개를 뺐어요` 포함, 코드 변경 없음). `조건보다 김`은 건너뜀 — 추천 응답에 이번 추천의 요청 조건(`max_cook_minutes`)이 없고(서버는 `request_context_json`을 저장만 함), 저장된 추천 조건은 추천 뒤 바뀌거나 다른 가족 추천일 수 있어 쓰지 않음. 판정 규칙(`CookTimeOverCondition`, 조리 시간 > 조건)만 두고 화면 연결은 응답에 요청 조건이 생기면.
- [x] **테스트**: JVM 단위 테스트(DTO 선택 필드·표시 규칙), `testDebugUnitTest`·`assembleDebug`
  - 결과: `Phase151PoliciesTest` 7개(DTO `dish_type`·`insufficient` 있음/없음/`false`/모르는 값·`fallback_notice`·`reason_line`, 라벨 표시, 요리했어요 기본값, 조건보다 김 규칙). Android 861개 통과.

### Phase 152: Phase 145~150 검토 수정 (서버·워커) — 대체 모델 마감·호출 상한, 등급 올리기 제한, 부족 재료 합계, 요리했어요 동시 요청, 요청 조건 응답
2026-12-18 Phase 145~150 코드 검토 결과 중 서버·워커 항목입니다.
- [x] **대체 모델 마감·호출 상한(높음)**: 워커 `lite`·`standard`의 합성 호출이 대체 모델(기본 3개)을 돌 때 마감을 다시 보지 않고 같은 제한 시간을 다시 써 마감을 넘기고, 여러 번 호출해도 호출 상한(20회)에 1번만 셈, 형식 오류 수리(`REPAIR`)는 마감 없는 기본 제한 시간·재시도 1회 → 모델 시도마다 남은 시간으로 제한 시간 계산·호출 수 세기, 수리도 마감 안에서 재시도 0회
  - 결과: 워커 `_call_bucket`에 시도마다 부르는 관문(`deadline_attempt_gate`)을 두어 대체 모델(기본 3개)·수리 버킷마다 남은 시간 − 1.5초 여유가 최소 제한 시간(0.5초)보다 적으면 시도하지 않고(`WorkerDeadlineExceeded`), 호출 상한 20회에 시도마다 1회씩 세며(넘으면 `LlmCallLimitExceeded`), 제한 시간을 남은 시간으로 다시 계산해 SDK 재시도 0회로 호출. 워커 그래프 안 `REPAIR`도 같은 관문(마감·상한 오류는 그대로 전파). 관문이 없는 기존 빠른 경로는 그대로.
- [x] **등급 올리기 제한(중간)**: 재생성 때 등급 올리기가 결정 규칙의 허용 범위를 무시해 냉장고만·검색 부족·시간 부족 요청도 `deep`(DeepAgents)으로, 한도 부족으로 고른 `lite`도 `standard`로 올라감 → 결정 때 허용 등급·한도·마감 사유를 상태에 남기고 그 안에서만 올림, 한도·마감 때문에 고른 `lite`는 올리지 않음
  - 결과: `Route.as_state()`가 `allowed`(허용 등급)와 `limit`(`deadline_short`·`quota_short`, 1·2번 행)을 상태에 남기고(워커 응답 `route`에는 내보내지 않음), `escalation_target_for`가 한 단계 위 등급이 `allowed` 안일 때만, `limit`이 없을 때만, 마감(`can_escalate`, 이제 호출 상한도 확인)이 허락할 때만 올림 → 냉장고만·검색 부족·시간 부족 요청은 `deep`으로 가지 않고, 한도·마감 때문에 고른 `lite`는 그대로.
- [x] **부족 재료 합계(중간)**: 부족→보유로 옮긴 뒤 합계를 `LLM 합계 − 옮긴 재료 최저가`로 계산해 남은 재료가 있는데 0원이 될 수 있음 → 남은 재료에 가격이 있으면 남은 재료 최저가 합, 없을 때만 빼기(Rust·Python 같이)
  - 결과: Rust `agent::remapped_totals`·Python `menu_graph.remapped_totals`를 같이 고침 — 옮긴 뒤 채널(가까운 마트·온라인)마다 남은 재료에 가격이 있으면 남은 재료 최저가 합, 없을 때만 `LLM 합계 − 옮긴 재료 최저가`(0 미만 0), 남은 재료가 없으면 `null`. 예: 두부 3,500원(옮김)·대파 1,500원(남음)·LLM 합계 3,000원 → 1,500원(예전 0원).
- [x] **요리했어요 동시 요청(낮음)**: SQLite에서 같은 메뉴 첫 기록이 동시에 오면 고유 인덱스 위반으로 500 → 고유 위반이면 다시 읽어 `already_recorded: true`로 200(두 DB 공통)
  - 결과: 넣기·응답을 `insert_cooked_event`로 분리, 고유 위반(`is_unique_violation`)이면 트랜잭션을 되돌리고 새 트랜잭션에서 기존 기록을 다시 읽어 `already_recorded: true`로 200(SQLite·PostgreSQL 공통).
- [x] **요청 조건 응답(낮음)**: 앱이 `조건보다 김`을 보이려면 그 추천의 조건이 필요 → 추천 응답에 `request_conditions`(선택: `servings`·`max_cook_minutes`·`fridge_only`·`prioritize_expiring`) 추가, 저장된 `request_context_json`에서 읽음
  - 결과: 추천 응답(생성·상세·목록)에 선택 필드 `request_conditions` `{"servings": int, "max_cook_minutes": int|null, "fridge_only": bool, "prioritize_expiring": bool}`를 맨 뒤에 추가, 저장된 `request_context_json`에서 읽고(예전 기록에 없는 키는 요청 기본값) 읽지 못하면 키 생략.
- [x] **테스트**: 서버 SQLite·PostgreSQL, 워커 `ruff`·`AI_MENU_MODE=stub pytest`
  - 결과: 서버 `phase152_review_fixes.rs` 3개(요리했어요 고유 위반 → 기존 기록, `request_conditions` 있음/없음·파싱) + `phase146_langgraph_matching.rs` 합계 1개, Phase 142·146 합계 기대값 갱신 — SQLite·PostgreSQL 각 472개 통과. 워커 `tests/test_phase152_worker_fixes.py` 20개(시도마다 제한 시간·호출 수, 마감 임박 시 다음 모델 건너뜀, 호출 상한, 수리 마감, 기존 경로 그대로, 등급 올리기 표, 합계), `ruff` 통과, 지정 워커 테스트 290개 통과.

### Phase 153: Phase 145~150 검토 수정 (Android) — 요리했어요 가구 고정·재료 없이 기록, 조건보다 김 표시
2026-12-18 Phase 145~150 코드 검토 결과 중 Android 항목과 Phase 151에서 미룬 항목입니다.
- [x] **요리했어요 가구 고정(중간)**: 처리 중 가구를 바꾸면 기록이 새 가구 경로로 가서 404로 조용히 사라지고, 동기화 실패 뒤 `다시 시도`도 현재 가구로 옛 품목을 보냄 → 시작할 때 가구를 고정해 기록·재시도에 쓰고, 가구가 바뀌었으면 재시도하지 않음
  - 결과: 처리 시작 때 지금 가구를 고정(`CookedHouseholdPin`)해 재료 처리·`요리했어요` 기록(`POST .../households/{고정 가구}/...`)·동기화 실패 뒤 `다시 시도`·일부 실패 `다시 시도`에 같은 가구를 씁니다. 다시 시도할 때 지금 가구가 다르면 보내지 않고 `가구가 바뀌어 다시 시도하지 않았어요`(남은 기록도 함께 보내지 않음).
- [x] **재료 없이 기록(낮음)**: 냉장고 재료가 없거나 모두 체크를 풀면 기록 자체를 못 함 → 시트에 `재료 처리 없이 기록만` 버튼, 반복 회피·자주 해 먹는 종류에 반영
  - 결과: 시트 주 버튼 아래 글자 버튼 `재료 처리 없이 기록만`(처리 중이 아니고 추천·서버 메뉴 위치를 알 때 사용 가능, 주 버튼 동작은 그대로). 재료는 건드리지 않고 Phase 149 기록만 보냅니다(한 번 누를 때 중복 방지 키 하나·가구 고정, 시작하면 시트 닫음). 성공(`already_recorded` 포함) `요리 기록을 남겼어요`, 실패 `기록하지 못했어요` + `다시 시도` 한 번(같은 키·같은 가구, `404`·`400`은 다시 시도 없음). 서버 기록이라 반복 회피·자주 해 먹는 종류에 그대로 반영됩니다.
- [x] **조건보다 김 표시(낮음)**: Phase 152 `request_conditions.max_cook_minutes`가 있으면 카드 조리 시간 옆 회색 `조건보다 김`(Phase 151 규칙)
  - 결과: 추천 응답 `request_conditions`(`servings`·`max_cook_minutes`·`fridge_only`·`prioritize_expiring`, 옛 결과는 없음)를 선택 필드로 받아, 접힌 카드 회색 요약 줄 조리 시간을 `40분(조건보다 김)`으로 보입니다(`CookTimeOverCondition.isOver`, 조건 없음·`null`·0이면 `40분`).
- [x] **테스트**: JVM 단위 테스트, `testDebugUnitTest`·`assembleDebug`
  - 결과: `Phase153PoliciesTest` 14개(가구 고정 판정, 기록만 사용 가능·다시 시도 판정·같은 가구·같은 키, `request_conditions` 있음·없음·`max_cook_minutes` `null`, 조리 시간 문구·요약 줄), `Phase153RepositoryTest` 3개(MockWebServer, 기록만이 넘긴 가구 경로로 감). Android 878개 통과·`assembleDebug` 성공.

### Phase 154: 실수 되돌리기·계정 잠김 방지 — 다 먹었어요·폐기 되돌리기, 잘못 등록한 품목 삭제, 비밀번호 재설정 명령, 탈퇴 가구 알림 중지, 토큰 갱신 재시도 (서버·Android)
2026-12-18 AI 추천 외 영역 점검 결과(부모님 세대 실수·잠김 방지)입니다.
- [x] **다 먹었어요·폐기 되돌리기(높음)**: `다 먹었어요`가 한 번 누르면 바로 처리되고 되돌릴 방법이 없어 묶음·유통기한·사진을 잃고 다시 등록해야 함, 끝난 품목은 앱에서 다시 볼 수 없음 → 서버 `POST /households/{id}/items/{item_id}/restore`(마지막 소비·폐기 활동 기록의 묶음 사용량으로 되살림, `finished_at` 비움, 활동 기록, 끝난 지 24시간 안·같은 가구만), 앱은 처리 뒤 알림에 `되돌리기`(약 8초)
  - 결과: 서버 `POST .../items/{item_id}/restore`(`server/src/routes/items/restore.rs`) — 같은 가구·상태 `CONSUMED`/`DISCARDED`·마지막 끝냄 활동(`CONSUMED`·`DISCARDED`·`LOT_DISCARDED`)이 24시간 안이면 그 활동의 묶음 사용량으로 묶음·수량·기한을 되살리고 `ACTIVE`·`finished_at` 비움·활동 `RESTORED`, 아니면 `409 ITEM_NOT_RESTORABLE`(옛 폐기 기록은 묶음 목록이 없어 불가, 품목 폐기 활동에 버린 묶음 `lots[]`를 새로 기록), 가구 `ACTIVE` 품목 상한·`Idempotency-Key` 대상. 마이그레이션 없음(`action_type`에 CHECK 없음). 앱은 다 먹었어요·폐기·마지막 묶음 처리 뒤 `'우유'를 다 먹음으로 정리했어요`/`'우유'를 버렸어요` 알림에 `되돌리기`·`장보기에 추가` 두 버튼(약 8초, 처리한 가구 고정·알림마다 중복 방지 키, 실패 `되돌리지 못했어요`). 끝난 품목 목록 화면은 만들지 않음(되돌리기로 대신).
- [x] **잘못 등록한 품목 삭제(중간)**: 서버 삭제 API는 있는데 앱에 없어 `폐기`로만 지울 수 있고 월간 통계에 버린 것으로 잡힘 → 수정 창에 `잘못 등록했어요 · 삭제`(확인 창), 로컬 목록에서도 제거
  - 결과: 수정 시트 맨 아래 `잘못 등록했어요 · 삭제` → `이 품목을 지울까요?`/`통계에 남지 않아요.` 확인 → `DELETE` → Room에서 지움(시트 닫힘) → `삭제했어요`, `404`는 성공, 오프라인 막음.
- [x] **비밀번호 재설정 명령(높음)**: 비밀번호를 잊으면 방법이 없고 가입은 2명 상한 → 서버 실행 파일 하위 명령 `reset-password <아이디>`(새 비밀번호는 표준 입력, 잠금 해제·리프레시 토큰 모두 폐기), 운영 안내 문서
  - 결과: `fridge-server reset-password <아이디>`(`server/src/admin.rs`) — 표준 입력 한 줄, 가입과 같은 규칙·scrypt 해시, 실패 횟수·잠금 해제, 리프레시 토큰 모두 폐기, 모르는 아이디·규칙 위반은 0이 아닌 종료 코드. 백엔드 설정 6.9절에 `docker compose exec -T api` 예.
- [x] **탈퇴 가구 알림 중지(낮음)**: 가구에서 빠진 뒤에도 유통기한 알림 작업이 동기화 403을 무시하고 옛 캐시로 알림 → 403이면 그 가구 알림을 건너뜀
  - 결과: `ExpiryCheckWorker` 동기화가 `403`이면 그 가구 알림을 이번에 건너뜀(`ExpirySyncSkip`, 다른 오류는 기기 목록으로 알림).
- [x] **토큰 갱신 재시도(낮음)**: 갱신 응답이 네트워크에서 사라지면 다음 갱신(약 30분 뒤)에 옛 토큰을 다시 써서 서버가 모든 기기 세션을 끊음 → 네트워크 오류면 짧은 간격으로 1~2번 바로 다시 시도해 서버 유예 시간(120초) 안에 들어가게
  - 결과: `TokenRefresher`가 `IOException`이면 같은 리프레시 토큰으로 0.3초·1초 뒤 최대 2번 바로 다시 보냄, `4xx`·`5xx` 응답은 다시 보내지 않음.
- [x] **테스트**: 서버 SQLite·PostgreSQL, Android JVM·MockWebServer, `testDebugUnitTest`·`assembleDebug`
  - 결과: 서버 SQLite·PostgreSQL 각 481개(새 9개), Android 892개(새 14개) 통과(테스트 전략 3.72절).

### Phase 155: 입력 쉽게 — 유통기한 달력·점 날짜 입력, 수량 직접 입력, 월간 통계 지난 달 보기 (Android)
2026-12-18 AI 추천 외 영역 점검 결과(입력 불편)입니다.
- [x] **유통기한 달력·점 날짜(높음)**: 유통기한을 `YYYY-MM-DD`로만 쳐야 하고 달력 아이콘은 장식 → 등록 묶음 줄·수정 창·묶음 추가/수정 창의 날짜 칸·아이콘이 달력 창을 열고, 포장지 표기(`2027.01.15`·`27.1.15`·`20270115`·`/`)도 받아 들임
  - 결과: 공용 달력 창 `ExpiryDatePickerDialog`(Phase 144 장보기 달력을 옮김, `확인`·`취소`, 처음 날짜 = 칸 값 또는 오늘 KST)를 등록 묶음 줄(날짜 칸 빈 곳·달력 버튼)·수정 시트·묶음 추가/수정/개봉 창 날짜 칸에 연결, 글자 입력 유지. `ExpiryDateText`가 `yyyy-MM-dd`·`yyyy.MM.dd`·`yyyy.M.d`·`yyyy/M/d`·`yy.M.d`(→20yy)·`yyyyMMdd`·끝 점·공백을 받고 달력에 없는 날짜는 거절, 칸을 벗어나면 `YYYY-MM-DD`로 표시·저장도 ISO. 지난 날짜 확인(Phase 133·134)도 같은 해석. AI 가져오기는 자체 해석(Phase 28) 그대로.
- [x] **수량 직접 입력(중간)**: 등록 수량이 ±1 버튼뿐이라 500g·1000ml·1.5kg 입력이 어려움 → 숫자를 누르면 소수 키보드 입력, 단위가 g·ml면 `100`·`500`·`1000` 빠른 칩
  - 결과: `LotQuantityStepper` 숫자를 누르면 그 자리 소수 키보드 칸(`KeyboardType.Decimal`, 수정 시트 `validateQuantityText`와 같은 검증·오류 문구, 완료·칸 벗어남 때 올바른 값만 반영), `g`·`ml` 100·500·1000 / `kg`·`L` 0.5·1·2 빠른 칩(값으로 정함), ±1 버튼 유지, 접근성 설명(`수량 직접 입력, 지금 500g`·`수량을 500g로 정하기`).
- [x] **월간 통계 지난 달 보기(낮음)**: 이번 달만 보여 월초에는 비어 보임 → `◀ 지난 달 · 다음 달 ▶`(서버 `?month=` 사용, 미래 달 막기)
  - 결과: 설정 탭 리포트 카드(`MonthlyReportCard`)에 `◀ 지난 달`·`다음 달 ▶`, 지난 달은 `getMonthlyItemStats(hhId, "YYYY-MM")`로 받아 표시(불러오는 중·`리포트를 불러오지 못했어요.`·`다시 시도`, 가구·달이 맞을 때만 반영), 이번 달에서 다음 달 막음·24달 전까지, 고른 달은 `rememberSaveable`(가구 바뀌면 이번 달).
- [x] **테스트**: JVM 단위 테스트(날짜 파싱 표·수량 검증·달 이동), `testDebugUnitTest`·`assembleDebug`
  - 결과: `Phase155PoliciesTest` 12개·`Phase155RepositoryTest` 2개(MockWebServer `?month=` 확인), `Phase117PoliciesTest` 형식 오류 예시 조정. `testDebugUnitTest` 906개·`assembleDebug` 통과.

### Phase 156: 가족 구성원 관리 화면·앱에서 비밀번호 바꾸기 (서버·Android)
2026-12-18 Phase 114에서 시안·결정 대기로 미룬 구성원 관리와 비밀번호 변경입니다(사용자 위임으로 결정: 누구나 나가기, 방장만 내보내기·방장 넘기기, 모든 동작 확인 창). Stitch 시안: `가족 구성원 (설정 하위 화면)` `da2142f6fdce4a9c92881d603091548e`, `비밀번호 바꾸기 (바텀시트)` `f9a85a9ffca4477893b1691893829d64`.
- [x] **가족 구성원 화면(중간)**: 서버에 구성원 목록·내보내기/나가기·역할 변경 API가 있지만 앱은 목록만 읽어, 가구에서 나가거나 구성원을 정리하거나 방장을 넘길 수 없음 → 설정 → `가족 구성원`(가구 이름·인원, 구성원 줄 이니셜·별명·`방장`/`구성원`, 방장에게만 `⋮` 메뉴 `방장 넘기기`·`내보내기`, `초대 코드 만들기`, 아래 `이 가구에서 나가기` + 안내), 각 동작 확인 창, 마지막 방장 나가기 거절(`LAST_OWNER_CANNOT_LEAVE`) 안내, 나간 뒤 다른 가구로 전환 또는 가구 없음 화면
  - 결과: 설정 `가족 및 알림` → `가족 구성원`(구성원 수) 하위 화면(`HouseholdMembersScreen`, 탭 위에 덮음·연 가구가 바뀌면 닫힘). 가구 이름·인원 카드, 이니셜·별명(` (나)`)·`방장`/`구성원` 줄(64dp), 방장 판단은 서버 목록의 내 줄 역할(`/users/me` id). 방장에게만 다른 줄 `⋮`(`방장 넘기기` → `PATCH` `{"role":"OWNER"}`, 서버가 나를 `MEMBER`로 · 빨간 `내보내기` → `DELETE`)·`초대 코드 만들기`(기존 초대 시트). `이 가구에서 나가기`·안내 문구, 확인 창 3개(`엄마님에게 방장을 넘길까요? 나는 구성원이 돼요.` 등). 유일한 방장은 보내기 전에, 서버 `LAST_OWNER_CANNOT_LEAVE`도 `방장을 먼저 다른 구성원에게 넘겨 주세요.`. 오프라인 막음·한 번에 한 동작·`403`/`404`면 목록·역할 다시 받기. 나간 뒤 Phase 84처럼 그 가구 기기 목록을 지우고 남은 가구로 바꾸거나 가구 선택 단계로. 서버 권한 점검: 내보내기·역할 변경은 방장만(잠금 뒤 다시 확인), 스스로 나가기 가능 — 고칠 곳 없음.
- [x] **앱에서 비밀번호 바꾸기(중간)**: 비밀번호 변경 API·화면이 없음 → 서버 `POST /users/me/password`(지금 비밀번호 확인, 가입 규칙 검사, 실패 횟수 잠금 규칙 공유, 다른 기기 리프레시 토큰 폐기·이 기기 토큰 새로 발급), 설정 → `비밀번호 바꾸기` 바텀시트(지금·새·한 번 더, 보기 아이콘, 안내 `바꾸면 다른 기기에서는 다시 로그인해야 해요.`)
  - 결과: 서버 `POST /users/me/password`(`current_password`·`new_password`) — 길이 `422`·공백만 `400 INVALID_PASSWORD`(가입 규칙 `validate_new_password` 재사용)·같음 `400 PASSWORD_UNCHANGED`는 세기 전에 거절, 지금 비밀번호 확인은 로그인과 같은 실패 횟수·잠금(`count_password_attempt`로 뺌 — 토큰만으로 무제한 추측 막기, 잠금은 로그인 경로로도 이미 가능해 새 위험 아님)+IP 제한, 틀리면 `400 INVALID_CURRENT_PASSWORD`(401은 앱이 토큰 만료로 봄), 체험 계정 `400 PASSWORD_NOT_SET`. 성공하면 확인한 해시일 때만 저장·잠금 해제·리프레시 토큰 모두 폐기(`replaced_by_id = -1` — 다른 기기가 나중에 보내도 전체 폐기 없이 401)·이 기기 새 토큰 쌍(로그인과 같은 모양). `Idempotency-Key` 대상 아님. 앱 설정 `계정` → `비밀번호 바꾸기` 바텀시트(세 칸·보기 아이콘·자물쇠 안내), 8~128자·같은 두 칸·지금과 다름 검사, 성공 시 `TokenRefresher.startSession`으로 새 토큰 저장 `비밀번호를 바꿨어요`, 틀리면 `지금 비밀번호가 맞지 않아요`. 입력은 뷰모델 메모리(회전 유지, 프로세스 종료 시 사라짐 — `rememberSaveable` 안 씀).
- [x] **테스트**: 서버 SQLite·PostgreSQL(비밀번호 변경 성공·틀린 현재 비밀번호·규칙 위반·다른 기기 토큰 폐기), Android JVM·MockWebServer
  - 결과: 서버 `phase156_members_password.rs` 4개(성공·토큰 폐기·새 토큰 동작, 틀린 현재·잠금, 규칙 위반·같은 비밀번호·체험 계정, 방장 전용 내보내기·넘기기·스스로 나가기·마지막 방장) — SQLite·PostgreSQL 각 485개 통과. Android `Phase156PoliciesTest` 10개·`Phase156RepositoryTest` 5개(방장 넘기기 본문 `role` 누락 — 기본값 비직렬화 — 을 찾아 고침) — 921개 통과, `assembleDebug` 성공.

### Phase 157: Phase 154~156 검토 수정 — 점 날짜 등록 실패, 재설정·비밀번호 변경 뒤 전체 로그아웃, 비밀번호 변경 재시도, 가구 나가기 응답 유실, 두 자리 연도 (서버·Android)
2026-12-18 Phase 154~156 코드 검토 결과입니다.
- [x] **점 날짜 등록 실패(높음)**: 등록 화면 한 줄 등록이 칸에서 나가기 전 입력(`2027.1.15`)을 그대로 보내 서버가 422 → 보내기 전에 ISO로 바꿈(한 줄·여러 줄·AI 가져오기 모두)
  - 결과: 등록 화면 한 줄 등록도 묶음 계획(`ItemLots.buildCreateLots`)이 `YYYY-MM-DD`로 바꾼 날짜를 보냄(`CreateItemRequestBuilder`, 원문 `expiryDate.trim()` 대신). 여러 줄·AI 가져오기(초안 → 같은 경로)·묶음 추가/수정·개봉 창·수정 시트는 이미 ISO로 보냄을 확인, 장보기 `냉장고에 넣기`(`SameItemMatcher.buildMoveEntry`)도 보낼 때 ISO로 맞춤.
- [x] **재설정 명령 뒤 전체 로그아웃(중간)**: `reset-password`가 토큰을 도용 표시 없이 폐기해, 옛 기기가 나중에 갱신하면 새로 로그인한 기기까지 모두 끊김 → 비밀번호 변경과 같은 표시(-1)로 폐기
  - 결과: `reset-password`가 리프레시 토큰을 `replaced_by_id = -1`(비밀번호 변경과 같은 표시)로 폐기 — 옛 기기가 유예 뒤 갱신해도 `401`만, 재설정 뒤 로그인한 기기는 유지.
- [x] **회전 응답 유실 뒤 전체 로그아웃(중간)**: 회전 응답을 못 받은 옛 토큰을 유예 시간 뒤 다시 쓰면, 그 후속 토큰이 상한·비밀번호 변경으로 폐기된 경우에도 도용으로 보고 모든 기기를 끊음 → 후속 토큰이 그런 사유로 폐기됐으면 401만
  - 결과: 유예 밖 재사용 때 그 토큰의 후속 토큰(`replaced_by_id > 0`)이 상한(`0`)·비밀번호 변경(`-1`)으로 폐기됐으면 전체 폐기 없이 `401`만. 후속 토큰이 살아 있거나 정상 회전·로그아웃으로 폐기됐으면 그대로 탈취로 보고 전체 폐기.
- [x] **비밀번호 변경 재시도(중간)**: 응답이 사라져 다시 보내면 이미 바뀐 비밀번호 때문에 `지금 비밀번호가 맞지 않아요`가 나오고 실패 횟수까지 셈 → 지금 비밀번호가 틀려도 새 비밀번호와 같으면 이미 바뀐 것으로 보고 토큰 발급(실패로 세지 않음), 해시 경합 실패는 별도 코드
  - 결과: 지금 비밀번호가 틀리면 같은 해시 차례 안에서 새 비밀번호와도 비교해 같으면 이미 바뀐 것으로 보고 실패로 세지 않은 채(횟수·잠금 지움) 이 기기용 새 토큰만 발급(다른 토큰은 건드리지 않음). 시도 횟수는 둘 다 틀렸을 때만 세고, 잠긴 계정은 해시 전에 바로 `429`. 해시 경합 실패는 `409 PASSWORD_CHANGE_CONFLICT` → 앱 `잠시 뒤 다시 시도해 주세요`.
- [x] **가구 나가기 응답 유실(낮음)**: 서버는 내보냈는데 앱이 실패로 보고, 다시 누르면 404·403으로 가구 전환이 안 됨 → 나가기에서 404·403은 이미 나간 것으로 처리
  - 결과: 나가기(나 자신)에서 `404`·`403`은 이미 나간 것으로 보고 성공 처리(가구 목록에서 지우고 남은 가구로 전환·없으면 가구 없음). 마지막 방장 `400` 등은 그대로 실패.
- [x] **두 자리 연도(낮음)**: `15.01.27`(유럽식)이 2015-01-27로 조용히 바뀜 → 두 자리 연도 입력이 1년 넘게 지난 날짜가 되면 받지 않고 네 자리 연도 안내
  - 결과: 두 자리 연도(`yy.M.d`)를 `20yy`로 읽은 날짜가 오늘(KST)보다 365일 넘게 지났으면 받지 않음 — 등록 묶음 줄·수정 시트·묶음 창에 `연도는 네 자리로 적어 주세요 (예: 2027.01.15)`(등록 `등록` 오류는 `N번째 묶음: …`). 네 자리 연도는 그대로.
- [x] **테스트**: 서버 SQLite·PostgreSQL, Android JVM·MockWebServer
  - 결과: 서버 `phase157_auth_retry.rs` 7개(SQLite·PostgreSQL 각 492개), Android `Phase157PoliciesTest` 9개(930개). 해시 경합(`409`)은 동시 요청을 맞추기 어려워 자동 테스트 없음(앱 문구만 확인).

### Phase 158: 부모님 세대 접근성 2차 — 되돌리기 시간·활동 기록 되돌리기, 큰 글씨 잘림, 활동 기록 한국어, 작은 아이콘 버튼, 톡백 읽기, 겹친 스크롤 (Android)
2026-12-18 접근성·성능 점검 결과입니다(Phase 130 1차 이후 새로 생긴 화면 위주).
- [x] **되돌리기 시간(높음)**: `되돌리기`가 앞 알림을 기다리는 시간까지 8초에 포함되고 톡백 권장 시간을 무시 → 알림이 보일 때부터 재고, 접근성 권장 시간(기본 15초), 활동 기록의 24시간 안 소비·폐기 줄에 `되돌리기` 버튼
  - 결과: 알림이 실제로 보일 때(`currentSnackbarData`가 이 알림이 된 때)부터 재고, `LocalAccessibilityManager.calculateRecommendedTimeoutMillis(15초, 글자·버튼 포함)`(없으면 15초, 15초보다 짧아지지 않음) 뒤 닫음. 설정 `최근 활동 이력`의 품목 `CONSUMED`·`DISCARDED`·품목까지 버린 `LOT_DISCARDED` 기록 중 24시간 안·지금 가구·기기 목록에 보관 중이 아님·품목마다 가장 최근 끝냄 기록에만 `되돌리기`(기록의 가구로 고정, 기록마다 한 번 만든 중복 방지 키), `409`면 `되돌릴 수 없어요`·그 줄 버튼 숨김. 활동 기록에 `household_id`·`entity_id`·`item_discarded`를 담음(서버 변경 없음).
- [x] **큰 글씨 잘림(중간)**: 먹은 양 빠른 선택 칩·묶음 줄 유통기한·냉장고만 안내 카드 버튼 글자가 1.3배부터 잘림 → 두 줄·말줄임·큰 글씨에서 세로 배치
  - 결과: 먹은 양 빠른 선택 칩 두 줄·말줄임·가운데 정렬, `1개 기준` 칩은 1.3배부터 한 줄 2개씩; 묶음 줄 유통기한은 1.3배부터 수량 아래 줄(두 줄·말줄임), 수량 글자는 말줄임; 냉장고만 안내 카드 두 버튼은 1.3배부터 위아래·글자 한 줄 제한 없앰·높이 48dp 이상.
- [x] **활동 기록 한국어(중간)**: `RESTORED`·`ITEM UPDATED` 영문 표시, 폐기와 삭제가 둘 다 `삭제`, 큰 글씨에서 품목 이름이 사라짐 → `되돌림`·`폐기`·한국어 기본값, 큰 글씨에서 날짜를 다음 줄로
  - 결과: `RESTORED`→`되돌림`, `DISCARDED`→`폐기`(`DELETED`는 `삭제`), 모르는 종류는 `변경`, 이름 없는 기록은 `품목`·`보관 장소` 등 대상 이름(원문 코드 안 보임). 1.3배부터 날짜를 다음 줄로 내리고 본문 두 줄까지.
- [x] **작은 아이콘 버튼(중간)**: 보관 장소·분류 관리 줄의 28~32dp 아이콘 버튼이 붙어 있어 `수정` 대신 `삭제`를 누르기 쉬움 → 48dp 또는 `⋮` 메뉴
  - 결과: 보관 장소 줄은 `위로`·`아래로` 48dp + `⋮`(48dp) 메뉴에 `하위 장소 추가`·`수정`·`삭제`, 분류 줄은 `위로`·`아래로` 48dp + `⋮` 메뉴에 `수정`·`삭제`. 메뉴 항목도 기존 화면 읽기 문구(`냉장실 수정` 등)·삭제 막힘 이유 유지, `⋮`는 `이름 관리`.
- [x] **톡백 읽기(낮음)**: 재고 줄이 이름을 두 번 읽고 `D-3`을 그대로 읽으며 누르면 무엇을 하는지 안 알려 줌 → 썸네일 설명 제거, `상세 보기` 동작 이름, `3일 남음`·`2일 지남`
  - 결과: 재고 줄 동작 이름 `상세 보기`·역할 버튼, 썸네일 설명 없앰(이름 한 번만), D-day 배지는 `유통기한 3일 남음`·`오늘까지`·`2일 지남`·`기한 없음`으로 읽음.
- [x] **겹친 스크롤(낮음)**: 설정 화면 안 활동 기록이 높이 제한 스크롤이라 손가락이 걸림 → 바깥 목록 항목으로
  - 결과: 활동 기록 시트 안 높이 420dp 제한 `LazyColumn`을 없애고 시트 하나의 세로 스크롤에 기록 줄(최대 20건, `key(id)`)을 그대로 놓음.
- [x] **테스트**: JVM 단위 테스트, `testDebugUnitTest`·`assembleDebug`
  - 결과: `Phase158PoliciesTest` 12개, Android 942개 통과(`assembleDebug`·`testDebugUnitTest`).

### Phase 159: 장보기 목록 성능 — 항목별 지연 목록 (Android)
2026-12-18 접근성·성능 점검 결과입니다.
- [x] **장보기 지연 목록(중간)**: 안 산 목록·산 목록을 한 카드 안 반복문으로 그려 최대 500개에서 하나 체크할 때 전부 다시 배치되고 스크롤이 버벅임, 톡백이 카드 전체를 한 덩어리로 넘김 → 항목마다 `items(key = id)`, 첫·끝 모서리 모양 유지
  - 결과: 안 산 목록·산 목록을 항목마다 지연 목록 한 칸(`itemsIndexed`, 키 `u-<id>`·`p-<id>`, `contentType` 행 공용)으로 그림. 첫 행은 위 모서리, 끝 행은 아래 모서리, 하나면 네 모서리를 둥글게(20dp), 끝 행이 아니면 아래 구분선(`ShoppingRowPosition`)이라 예전처럼 한 장의 카드로 보임. 칸 사이 간격 대신 구역 첫 칸 위에 12dp(구매 완료 머리글과 카드 사이 8dp)를 둬 간격도 같음. `구매 완료 N`·`냉장고에 넣기` 머리글은 따로 한 칸, 빈 목록 안내·체크·수정·삭제·Phase 113·138 넣기 흐름·Phase 144·155 넣기 시트는 그대로. 행 콜백(체크·수정·삭제)은 화면에서 한 번 만든 람다를 id·항목으로 받아 행마다 새 람다를 만들지 않음. 각 행이 따로 체크 상자로 읽혀 톡백이 행마다 넘어감.
- [x] **테스트**: JVM 단위 테스트, `testDebugUnitTest`·`assembleDebug`
  - 결과: `Phase159PoliciesTest` 8개(하나·첫·가운데·끝 행 모서리·구분선, 두 행, 500행에서 첫·끝 하나씩·구분선 499개, 범위 밖 위치, 구역별 키). Android 938개 통과.

### Phase 160: 화면 테스트 기반 — Robolectric + Compose UI 테스트, 큰 글씨 화면 확인 (Android)
2026-12-18 Phase 143~159 화면 변경은 순수 로직 테스트만 있고 기기 확인이 없음(이 환경은 에뮬레이터 불가). JVM에서 화면을 그려 보는 테스트 기반을 만들고 최근 화면을 확인합니다.
- [x] **테스트 기반(중간)**: `androidx.compose.ui:ui-test-junit4`·`ui-test-manifest`(테스트 전용) + 기존 Robolectric 오프라인 설정으로 화면 테스트, 글꼴 배율 1.0·2.0을 바꿔 그리는 도우미
  - 결과: `testImplementation(platform(compose-bom))`·`ui-test-junit4` 추가(버전은 BOM, 기존 저장소만으로 받아짐), `ui-test-manifest`는 기존 `debugImplementation` 그대로. 도우미 `setScaledContent(fontScale)`(앱 테마 + `LocalDensity` 의 `fontScale`만 바꿈)·`assertTextFits()`(줄마다 실제 글자 폭·높이·말줄임 확인)·`FontScales.ALL`(1.0·2.0 파라미터). 기본(LEGACY) 그래픽은 글자 폭을 재지 않아 클릭·배치가 틀어지므로 화면 테스트는 `@GraphicsMode(NATIVE)`, 화면 360×740dp. 도우미 자체 확인 테스트(2.0에서 글자 높이가 커짐·말줄임을 잡음) 1개.
- [x] **최근 화면 확인(중간)**: 되돌리기 알림(두 버튼), 요리했어요 시트, 못 먹는 재료 화면, 가족 구성원 화면(방장·구성원 보기), 비밀번호 바꾸기 시트, 먹은 양 빠른 선택 칩, 월간 리포트 달 이동, 장보기 목록 — 글꼴 2.0에서 주요 글자·버튼이 보이고 누를 수 있는지(잘림은 `assertIsDisplayed`·글자 존재로 확인), 버튼 동작 콜백
  - 결과: `Phase160RecentScreensTest` 10개 × 글꼴 1.0·2.0 = 20개. 화면 함수를 뷰모델·Hilt 없이 가짜 상태·콜백으로 바로 그림(추출·건너뛴 화면 없음, 빠른 선택 칩은 칩을 담은 `PartialConsumeInlineCard`로). 두 버튼 알림(두 버튼 보임·화면 폭 안·콜백), 요리했어요 시트(줄·양념 제외·`다 씀|일부 씀`·남은 양·주 버튼 동작 목록·`재료 처리 없이 기록만`), 못 먹는 재료(칩 추가·`n / 20개`·예시 칩·저장 켜짐), 가족 구성원(방장만 다른 줄 `⋮`·내보내기 확인, 구성원은 `⋮`·초대 없음·나가기 확인, 마지막 방장 안내), 비밀번호 시트(입력 칸·안내·보기 버튼·제출·취소), 빠른 선택 칩(1개 기준·전체 기준 칩·`반` → 남은 양 2.5), 월간 리포트(이번 달 `다음 달` 꺼짐·이동·되돌아오면 다시 꺼짐), 장보기(행마다 체크·수정·삭제가 따로 보이고 눌림, 구매 완료 머리글). 글꼴 2.0에서 잘림·말줄임·화면 밖 버튼 없음 — 고친 버그 없음.
- [x] **테스트**: `testDebugUnitTest`·`assembleDebug`, 실행 시간 증가 기록
  - 결과: Android 971개 통과(950 → +21). 빌드 폴더를 지운 `assembleDebug testDebugUnitTest` 전체 1분 16초 → 1분 27초(약 +11초), 테스트 합계 25.7초 → 36.8초(화면 테스트 약 10초, 첫 화면이 NATIVE 그래픽 준비 포함 약 3초).

### Phase 161: 주요 화면 큰 글씨·동작 화면 테스트 — 재고 줄·상세, 새 품목 등록 묶음 줄, 오늘 메뉴 카드, 활동 기록, 관리 시트 (Android)
2026-12-18 Phase 160 화면 테스트 기반으로 매일 쓰는 화면을 확인합니다.
- [x] **재고 줄·상세(중간)**: 재고 목록 줄(이름·D-day 배지·톡백 문구 `상세 보기`·`유통기한 3일 남음`), 상세 묶음 줄(유통기한 다음 줄) — 글꼴 1.0·2.0
  - 결과: 목록 줄을 `InventoryItemRow`(`internal`, 동작 그대로)로 꺼내 직접 그림. 이름 보임·잘림 없음, 긴 이름은 한 줄 말줄임(의도한 `maxLines = 1` + `Ellipsis`, 말줄임 없는 잘림 아님), 배지 화면 읽기 `유통기한 3일 남음`·`유통기한 2일 지남`(배지 글자 `D-3 유통기한`은 병합 줄에 안 읽힘), 줄 `onClickLabel` `상세 보기`·누르면 콜백, 글꼴 2.0에서 배지가 이름 아래 줄. `ItemLotSection` 묶음 줄은 2.0에서 유통기한이 수량 아래 줄(왼쪽 정렬), 1.0은 같은 줄 오른쪽.
- [x] **새 품목 등록(중간)**: 자주 등록한 품목 칩, 묶음 줄 날짜 칸·달력 버튼, 수량 직접 입력·빠른 칩(g·kg), 점 날짜 입력 후 등록 요청이 ISO
  - 결과: `AddItemScreen`을 가짜 초안·장소로 그림. 칩 누르면 이름·단위·장소 채움, 날짜 칸·달력 버튼(누름 48dp) → 달력 창 `확인`·`취소`(Robolectric에서 열림), 숫자 눌러 `1.5` 입력 → 완료 반영, `g` 100·500·1000·`kg` 0.5·1·2 칩, 날짜 칸에 `2099.1.15` 입력 뒤 칸을 나가지 않고 `등록하기` → 요청 `expiry_date` `2099-01-15`.
- [x] **오늘 메뉴 카드(중간)**: 접힌 카드(이유 줄·메뉴 종류·`조건보다 김`), 펼친 카드(재료 순서·`양 부족 가능`·장보기·요리했어요 버튼), 냉장고만 안내 카드
  - 결과: `RecommendedMenuCard`를 `internal`로. 접힌 카드 제목·`국물`(화면 읽기 `메뉴 종류 국물`)·`40분(조건보다 김) · 보유 재료 3개 · 부족 1개`·이유 줄(한 줄 말줄임), 펼친 카드 재료 임박 순(두부 D-1 → 애호박 D-2 → 양파)·`양 부족 가능`·장보기 버튼(누르면 선택 풀림)·`이 메뉴로 요리했어요` → 시트, 냉장고만 안내 카드 2.0에서 버튼 위아래.
- [x] **활동 기록·관리 시트(낮음)**: 활동 기록 한국어 라벨·`되돌리기` 버튼, 보관 장소·분류 관리 `⋮` 메뉴
  - 결과: `ActivityCompactRow`를 `internal`로. `되돌림`·`폐기`·`삭제`·`변경`(모르는 종류)·`소비`, 2.0에서 날짜 다음 줄, `되돌리기`는 해당 줄에만·높이 48dp·콜백. 보관 장소·분류 시트 위/아래 48dp(첫 줄 위·끝 줄 아래 꺼짐, 누르면 순서 바꿈 콜백), `⋮` → `하위 장소 추가`·`수정`·`삭제` 메뉴가 화면 안.
- [x] **발견한 문제 수정**: 잘림·화면 밖 버튼·누를 수 없는 버튼이 있으면 최소 수정
  - 결과: 1건 — 펼친 메뉴 카드 `냉장고에 있는 재료` 칩이 글꼴 2.0에서 보유량·D-day·`양 부족 가능`이 먼저 자리를 차지해 재료 이름이 16dp 폭으로 눌려 `두부`가 두 줄·말줄임(칸 높이 넘침)됨 → 큰 글씨(1.3배~)면 이 글자들을 이름 아래 줄(`FlowRow`)로(`TodayMenuScreen.kt` `AvailableIngredientChip`). 그 밖에 잘림·화면 밖·누를 수 없는 버튼 없음.
- [x] **테스트**: `testDebugUnitTest`·`assembleDebug`
  - 결과: `Phase161MainScreensTest` 14개·`Phase161MenuAndSettingsTest` 12개(7·6개 × 글꼴 1.0·2.0), Android 997개 통과. 화면 테스트 26개 약 4초.

### Phase 162: 나머지 화면 큰 글씨·동작 화면 테스트 — 로그인·가입, 설정 첫 화면, 품목 수정 창, 장보기→냉장고 시트, 추천 조건 창, AI로 등록 (Android)
2026-12-18 Phase 160·161에 이어 남은 화면을 같은 방법(글꼴 1.0·2.0)으로 확인합니다.
- [x] **로그인·가입·초대 코드 입력(중간)**: 입력 칸·버튼·오류 문구가 2.0에서 보이고 누를 수 있는지
  - 결과: 로그인(아이디·비밀번호 칸 화면 폭 안, 안내 문구 한 줄 말줄임, 보기 버튼 48dp, 입력 전 꺼짐 → `onLogin`), 가입(아이디·비밀번호 오류 문구 보임·잘림 없음, 버튼 꺼짐 → 고치면 문구 사라지고 `onRegister`), 초대 코드(`0`이 섞이면 안내 문구, `a7k9-m2pq` → `A7K9M2PQ`로 참여, 붙여넣기 버튼). 글꼴 2.0에서 잘림·화면 밖 버튼 없음.
- [x] **설정 첫 화면(중간)**: 가족 구성원·못 먹는 재료·비밀번호 바꾸기·알림 줄과 값 표시
  - 결과: `가족 구성원 3명`·`못 먹는 재료 2개`/`미설정`·`유통기한 알림 오전 9시 · D-3`·`가족 초대 코드 발급 · 복사`·`비밀번호 바꾸기` 줄이 보이고 값은 한 줄(넘치면 말줄임)·화면 폭 안, 누르면 각 하위 화면 콜백.
- [x] **품목 수정 창(중간)**: 날짜 칸·달력 버튼·오류 문구(`연도는 네 자리로…`), `유통기한 다른 병 추가`, `잘못 등록했어요 · 삭제` 확인 창
  - 결과: `15.01.27`이면 `연도는 네 자리로 적어 주세요 (예: 2027.01.15)`가 잘림 없이 보이고, 달력 버튼 48dp → 달력 창 확인·취소, `지우기`, `유통기한 다른 병 추가` 켜짐, `잘못 등록했어요 · 삭제` → 확인 창(취소면 그대로, `삭제`면 콜백 한 번).
- [x] **장보기→냉장고 시트(중간)**: 품목별 장소 선택·유통기한 버튼·지운 뒤 다시 선택, `N개 냉장고에 넣기`
  - 결과: 품목마다 장소 버튼(드롭다운 `냉장고 > 냉동실`로 바꿈)·`유통기한 선택` → 달력 확인 → 날짜·지우기 48dp → 지운 뒤 다시 선택, `2개 냉장고에 넣기` → 품목별 장소·유통기한 요청. 테스트용으로 시트 함수 `MovePurchasedToInventoryBottomSheet` `private` → `internal`(동작 변경 없음).
- [x] **추천 조건 창(중간)**: 저장 조건, `고급 설정` 접기, 못 먹는 재료 줄, 임박 재료 띠, `이 조건으로 추천받기 (오늘 N회 남음)`
  - 결과: 오늘 메뉴 화면을 그대로 그려 임박 재료 띠(D-3 이내만)·`조건 변경` → 저장 조건(3인·15분·임박 우선 끔·냉장고 재료만) 적용, `고급 설정` 접힘 → 펼침(동네 칸) → 접힘, `못 먹는 재료 2개 적용 중` → 창 닫고 바로가기 콜백, `이 조건으로 추천받기 (오늘 2회 남음)` → 저장 조건 그대로 추천 시작·창 닫힘.
- [x] **AI로 등록(낮음)**: `AI 답을 찾았어요` 카드·붙여넣기 영역
  - 결과: 공유 뒤 돌아왔을 때 클립보드가 AI 답이면 `AI 답을 찾았어요 · 우유 외 2개` 카드 → `채우기`로 첫 품목 채움·나머지 2개 대기, AI 답이 아니면 붙여넣기 영역이 펼쳐지고 `AI 답을 복사한 뒤 여기를 누르세요`·`프롬프트 복사`·`붙여넣기` 보임.
- [x] **발견한 문제 수정**, **테스트**: `testDebugUnitTest`·`assembleDebug`
  - 결과: 글꼴 2.0에서 잘림·말줄임 없는 잘림·화면 밖 버튼·오류 없음(고친 버그 없음). 화면 테스트 22개(`Phase162RemainingScreensTest` 14개·`Phase162SheetsTest` 8개) 추가, Android 1019개 통과. 건너뛴 화면 없음(묶음 추가 창 안 입력은 열지 않음).

### Phase 163: 재료 매칭·메뉴 종류 정답 세트 평가와 오판 수정 (서버·워커)
2026-12-18 Phase 142·146·150 규칙을 실제 한국 가정 냉장고 이름으로 크게 검증합니다.
- [x] **재료 매칭 정답 세트(높음)**: 필요한 재료 × 냉장고 품목 이름 200쌍 이상(마트 상품명·브랜드·수량·가공품·동의어·헷갈리는 쌍)을 JSON 정답 표로 두고 Rust·Python이 같은 결과를 내는지와 정확도·오판 목록을 확인, 오판은 공유 표(`ingredient_rules.json`) 수정으로 고침
  - 결과: `server/tests/data/ingredient_match_golden.json`(워커 같은 파일) 297쌍(판정 보류 8쌍) 정확도 77.2%(223/289, 잘못 맞춤 15·놓침 51) → 100%. 공유 표만 수정(매칭 코드 변경 없음): 브랜드·꾸밈말(`풀무원`·`CJ`·`비비고`·`오뚜기`·`동원`·`매일`·`태양초` 등), 동의어(`어묵`=`오뎅`, `애호박`=`주키니`, `김치`=`배추김치`·`묵은지` 등), 상위⊃하위(`밥`⊃`햇반`, `햄`⊃`스팸`, `버섯`⊃`느타리`, `떡`⊃`떡볶이떡`, `면`⊃`소면`, `계란`⊃`유정란`, `식용유`⊃`카놀라유` 등), 금지 쌍(`두부`≠`순두부`, `김치`≠`총각김치`, `치즈`≠`크림치즈`, `오징어`≠`오징어채`, `고추장`≠`초고추장` 등), 가공품 낱말(`소시지`·`장아찌`·`육수팩`), 허용 꼬리(`살`·`사리`·`캔`). 정한 판정: `우유`↔`우유식빵` 아님, `밥`↔`햇반`·`햄`↔`스팸` 같음, `면`↔`진라면` 아님·`라면`↔`진라면` 같음. 기존 기대값 변경: `김치`↔`배추김치` 70 → 95.
- [x] **메뉴 종류 정답 세트(중간)**: 한식·양식·분식 메뉴 이름 120개 이상의 `dish_type` 정답 표로 분류 확인·수정
  - 결과: `server/tests/data/dish_type_golden.json` 203개 정확도 80.8%(164/203) → 100%. 새 종류 없음(앱이 9종 밖 값을 숨김): 찜 → 조림, `불고기`·`갈비`·`꼬치`·`그라탕` → 구이, `닭갈비`·`잡채`·`마파두부` → 볶음, `수제비`·`짜장`·`짬뽕`·`소바`·`팟타이` → 면, `카레`·`규동` 등 → 밥, `동그랑땡`·`빈대떡` → 전, `청국장`·`샤브샤브`·`나베` → 국물, `떡볶이`·`라볶이` 기타.
- [x] **기본 양념 정답 세트(낮음)**: 기본 양념 판정(간장·국간장·진간장·참기름·들기름·다진마늘 등) 확인
  - 결과: 55개 정확도 87.3%(48/55) → 100%. 16종 정책 그대로(`고추장`·`된장` 기본 양념 유지, `들기름`·`물엿`·`버터`·`올리브유` 아님), 별칭 11개 추가(`깐마늘`·`사과식초`·`양조식초`·`현미식초`·`후추가루`·`흰설탕`·`카놀라유`·`포도씨유`·`콩기름`·`고운고춧가루`·`굵은고춧가루`). 옛 `menu_agent.py` 12종 표(Phase 23 경로, 그래프는 공유 표 사용)는 그대로.
- [x] **테스트**: 서버 SQLite·PostgreSQL, 워커 `ruff`·`AI_MENU_MODE=stub pytest`
  - 결과: 서버 `cargo fmt --check`·`clippy -D warnings`·SQLite·PostgreSQL 각 495개(새 `phase163_golden.rs` 3개), 워커 `ruff`·지정 테스트 304개(새 `test_phase163_worker_golden.py` 14개) 통과.

### Phase 164: 메뉴 평가 반영 — 좋아요·별로예요를 다음 추천에 (서버·워커·Android)
2026-12-18 AI 추천 개인화 다음 단계입니다. 지금은 요리했어요 기록만 쓰고, 마음에 들지 않은 메뉴를 알릴 방법이 없음.
- [x] **평가 저장(중간)**: 마이그레이션 `0020`에 `menu_feedback`(가구·추천·메뉴 순번·메뉴 이름 키·종류·평가 `LIKE`/`DISLIKE`·누가·언제, 가구+메뉴 이름 키당 마지막 평가 하나), `PUT /households/{id}/menu-recommendations/{rid}/menus/{index}/feedback`(`{"rating":"LIKE"|"DISLIKE"|null}`, null은 취소), 보존 정리 365일
  - 결과: `0020_add_menu_feedback`(`UQ(household_id, title_key)`·`(household_id, updated_at)`·`(updated_at)`, 추가만). `PUT`은 `INSERT ... ON CONFLICT DO UPDATE`로 동시 요청도 한 행, `null`은 행 삭제, 응답 `200 {"menu_title","rating","updated_at"}`, 오류는 `cooked`와 같은 확인 함수(`load_succeeded_menu`)로 공유. `Idempotency-Key` 저장은 `POST`만이라 넣지 않음(`PUT`은 다시 보내도 같은 결과). 추천 생성(동기)·상세·목록 응답 메뉴마다 선택 필드 `feedback`(이름 키가 같은 평가, 응답 때 한 번의 `IN` 조회). 주기 정리 365일.
- [x] **추천 반영(중간)**: 별로예요 메뉴는 60일 동안 반복 회피보다 강하게 뒤로(프롬프트 `싫어한 메뉴(피하기)`에도), 좋아요 메뉴 종류는 자주 해 먹는 종류처럼 같은 점수대에서 살짝 앞으로 — Rust 최종 단계와 LangGraph 노드(요청 `disliked_menus`·`liked_dish_types`) 같은 규칙
  - 결과: 최근 60일 별로예요(최대 50개)와 이름이 겹치면 반복 등급 3(3일 안 요리한 메뉴 등급 2보다 뒤), 프롬프트 `- 싫어한 메뉴(피하기): [...]`(최근 추천 규칙 다음). 최근 180일 좋아요 메뉴 종류는 동점 처리 점수에 좋아요 하나당 +2(`LIKED_DISH_TYPE_WEIGHT`). 워커 `build_context`·`rerank`·`diversify_top_two`·재생성 피드백이 같은 규칙(상수 일치 테스트), 요청 선택 필드 `disliked_menus`·`liked_dish_types`, Rust가 최종 재적용.
- [x] **앱(중간)**: 펼친 카드 아래 `👍 좋아요`·`👎 별로예요` 토글(다시 누르면 취소, 중복 방지 키, 오프라인 막기), 별로예요 뒤 `다음 추천부터 덜 보여 드릴게요`
  - 결과: `이 메뉴로 요리했어요` 아래 48dp 토글 두 개(고른 버튼 채운 색·`selected` 의미 정보, 큰 글씨 세로 쌓기). 낙관적 갱신 후 실패면 되돌리고 `평가를 저장하지 못했어요`(마지막 탭만 반영), 누른 순간 가구 경로·탭마다 새 키, 오프라인이면 보내지 않음. 처음 값은 응답 `feedback`.
- [x] **테스트**: 서버 SQLite·PostgreSQL, 워커 `ruff`·`pytest`, Android JVM·화면 테스트
  - 결과: 서버 `cargo fmt --check`·`clippy -D warnings`·SQLite·PostgreSQL 각 503개(새 `phase164_menu_feedback.rs` 5개, 단위 3개), 워커 `ruff`·지정 테스트 312개(새 `test_phase164_worker_feedback.py` 8개), Android 1033개(새 `Phase164PoliciesTest` 7개·`Phase164RepositoryTest` 3개·`Phase164MenuFeedbackScreenTest` 4개) 통과.

### Phase 165: 메뉴 평가 검토 수정 — 빠른 연속 탭 순서, 빈 메뉴 이름 키 (서버·Android)
2026-12-18 Phase 163·164 검토 결과(막는 문제 없음) 중 작은 두 건입니다.
- [x] **빠른 연속 탭 순서(낮음)**: 좋아요를 눌렀다가 바로 취소하면 두 요청이 동시에 가서 서버에 좋아요가 남을 수 있음 → 메뉴별로 요청을 하나씩 보내고, 진행 중에 바뀌면 끝난 뒤 마지막 값만 보냄
  - 결과: `FeedbackSendQueue`(`Phase165Policies.kt`)가 메뉴(추천 id·순번)마다 보내는 중인 요청 하나만 두고, 그 사이 누른 값은 화면만 바꾼 뒤 끝나면 보낸 값과 다를 때만 마지막 값을 새 중복 방지 키로 이어 보냄. 끝내 실패하면 서버가 확인한 마지막 값으로 되돌림, 가구가 바뀌면 남은 값은 버림, 안내는 최종 값 기준
- [x] **빈 메뉴 이름 키(낮음)**: 공백뿐인 메뉴 이름은 키가 비어 같은 줄을 공유할 수 있음 → 키가 비면 평가·요리 기록을 422로 거절
  - 결과: `checked_menu_title_key`가 키가 비면 `422 MENU_TITLE_INVALID`(`PUT .../feedback`·`POST .../cooked`, 아무것도 저장하지 않음). 기호뿐인 이름(`!!!`)은 접은 키가 남아 그대로 저장
- [x] **테스트**: 서버 SQLite·PostgreSQL, Android JVM
  - 결과: 서버 `phase165_menu_title_key.rs` 2개(결과에 공백뿐·기호뿐 이름 메뉴를 넣은 추천으로 HTTP 확인), Android `Phase165PoliciesTest` 5개. 서버 SQLite·PostgreSQL 각 505개, Android 1038개 통과

### Phase 166: 공개 저장소에 적힌 가입 코드 차단 (서버)
2026-12-22 보안 점검: 저장소가 공개인데 `server/.env.example`에 실제로 쓸 수 있는 가입 코드가 적혀 있고, 운영 서버가 그 값을 그대로 써도 막지 않음(가입 자리가 비면 누구나 가입 가능).
- [x] **예시 가입 코드 차단(높음)**: 운영에서 `FAMILY_REGISTRATION_CODE`가 공개된 예시 값이면 신규 가입을 끄고(`REGISTRATION_DISABLED`) 기동 로그에 경고 — 기동은 막지 않아 배포로 서비스가 멈추지 않게 함. 기존 계정 로그인은 영향 없음
  - 결과: `Settings::usable_registration_code`가 운영에서 예시 값이면 `None` → `REGISTRATION_DISABLED`, `production_security_warnings`에 경고.
- [x] **예시 파일(높음)**: `.env.example`의 가입 코드를 빈 값으로(비우면 가입 비활성), 만드는 방법 안내
  - 결과: `.env.example` 가입 코드를 비우고 `openssl rand -hex 12` 안내.
- [x] **테스트**: 서버 SQLite·PostgreSQL
  - 결과: `config.rs` 단위 1개, `auth_security.rs` 통합 1개.

### Phase 167: 재고 `전체`를 보관 장소별로 나눠 보기 (Android)
2026-12-22 사용자 요청: 메인 화면을 `전체`로 볼 때 위치별로 머리글을 두고 나눠 보이게.
- [x] **장소 머리글(높음)**: `전체`에서 품목이 실제로 든 장소(냉장실·냉동실·팬트리…)마다 머리글(아이콘·이름·개수)과 카드를 나눔 — 장소 관리 순서, 빈 장소는 숨김, 스크롤하면 머리글이 위에 붙음, 묶음 안은 기존 정렬·필터·검색 그대로. 장소 하나를 고르면 지금처럼 머리글 없음
  - 결과: `InventorySections.group`(장소 관리 순서, 같은 이름이면 상위 장소를 괄호로), `InventorySectionHeader`를 `stickyHeader`로. 머리글이 있으면 줄에서는 장소 이름을 빼고 수량만. 화면 읽기는 `냉장실, 품목 2개` 제목.
- [x] **테스트**: JVM 단위 테스트, 화면 테스트(글꼴 1.0·2.0)
  - 결과: `Phase167PoliciesTest` 6개, `Phase167InventorySectionsScreenTest` 2개(글꼴 1.0·2.0).

### Phase 168: 보안 보강 — CI 액션 커밋 고정, 느린 요청으로 서버 막기 차단, 외부 응답 상한, 위험한 기본값 경고 (서버·CI)
2026-12-22 전체 보안 감사 결과입니다(인증 없이 들어오는 길·다른 가구 데이터 접근 문제는 없음).
- [x] **CI 액션 커밋 고정(높음)**: 배포 SSH 키·앱 서명 키·Play 키가 있는 작업이 태그(`@v4`)로 외부 액션을 써서, 태그가 바뀌면 바뀐 코드가 키를 읽을 수 있음(Phase 125에서 보류) → 모든 액션을 커밋 SHA로 고정, Dependabot이 매달 한 PR로 갱신
  - 결과: 외부 액션 14종을 모두 커밋으로 고정(`# v4` 주석 유지), `.github/dependabot.yml` 매달 한 PR.
- [x] **느린 요청 차단(중간)**: 로그인·가입 본문을 아주 천천히 보내면 30초씩 자리를 차지해 IP 몇 개로 전체 API를 `503`으로 만들 수 있음 → JSON 본문 10초 제한(`408`), 로그인 전 인증 경로는 별도 16자리·본문 16KB
  - 결과: `ApiJson` 본문 전체 10초(`408 REQUEST_TIMEOUT`), 가입·로그인·체험 로그인·토큰 갱신은 전용 세마포어 16개·본문 16KB. 이 자리가 차도 로그인한 사용자 요청은 그대로 처리.
- [x] **외부 응답 상한(중간)**: 다이소 조회가 응답을 끝없이 읽고 리다이렉트를 따라감(워커는 Phase 124에서 막음, Rust는 빠짐) → 256KB 상한, 리다이렉트 금지
  - 결과: `HttpDaiso::new()` 전용 클라이언트(리다이렉트 금지), `read_body_limited` 256KB.
- [x] **위험한 기본값 경고(중간)**: 운영에서 공개된 기본 DB 비밀번호를 쓰거나 `APP_ENV=local`로 떠도 조용함 → 기동 로그 경고
  - 결과: `DATABASE_URL`에 기본 비밀번호가 있거나 `APP_ENV=local`로 PostgreSQL을 쓰면 기동 로그에 경고(기동은 막지 않음).
- [ ] **사용자 확인 필요**: VM `.env`의 `APP_ENV`·`ALLOW_DEV_LOGIN` 확인, `OCI_SSH_KNOWN_HOSTS` Secret 등록, `main` 브랜치 보호, 로그인 잠금을 IP별로 나눌지
- [x] **테스트**: 서버 SQLite·PostgreSQL, 워크플로 YAML
  - 결과: `phase168_hardening.rs` 4개, `config.rs` 단위 1개.

### Phase 169: AI로 자동 채우기 — 유통기한 표시가 없는 식재료의 기한 정하기 (Android)
2026-12-22 사용자 요청: 직접 깐 양파처럼 기한 표시가 없는 식재료는 산 날짜 기준 며칠까지 먹을지 정하거나, AI가 웹에서 통상 기간을 찾아 채우게.
- [x] **방법 고르기(높음)**: 지금은 기한 표시가 없으면 무조건 비워 둠 → 자동 채우기 카드에 `AI가 찾기`(기본)·`며칠로 정하기`·`비워 두기`와 산 날짜(기본 오늘)
  - 결과: `NoLabelExpiryOptions`. 며칠은 3·5·7·14·30일 칩 또는 1~730 직접 입력, 방법·일수는 기기에 기억. 사진 보내기와 `프롬프트 복사` 모두에 적용.
- [x] **프롬프트·JSON(높음)**: AI의 날짜 계산 실수를 막게 AI는 보관 일수만 답하고 날짜는 앱이 계산
  - 결과: JSON 선택 필드 `shelf_life_days`·`purchase_date`. `AI가 찾기`는 손질 상태·보관 방법을 넣어 웹 검색(식약처·농촌진흥청 우선), 범위면 짧은 쪽, 검색이 안 되면 알려진 기간, 소금·설탕은 비움, 메모에 근거. 앱은 소비기한으로 채우고 메모에 `2026-12-22 구매 · 7일 기준`. 포장에 기한이 있으면 그 날짜가 우선.
- [x] **테스트**: JVM 단위 테스트, 화면 테스트(글꼴 1.0·2.0)
  - 결과: `NoLabelExpiryTest` 7개, `Phase169NoLabelExpiryScreenTest` 2개.

### Phase 170: AI가 찾은 여러 품목 한 번에 등록 (Android)
2026-12-22 보완 점검: 장 본 사진 한 장에서 품목이 여러 개 나와도 폼을 하나씩 채우고 등록을 반복해야 함. Stitch 시안: `AI가 찾은 4개 한 번에 등록 (바텀시트)` 화면 `f91c41297ea74808ae4c5d9d5e897619`(프로젝트 `14231993319818513329`).
- [x] **한 번에 등록 창(높음)**: 답을 채우면 찾은 품목 목록(이름·장소·수량·기한)을 보여 주고 체크한 것만 한 번에 등록, 고칠 것은 체크를 풀어 하나씩
  - 결과: `BulkImportSheetContent`, `BulkImport.rows`. 지난 날짜·이름 없음·날짜 확인이 필요한 품목은 고를 수 없고 이유를 보여 줌. 같은 장소에 이름·단위가 같은 품목이 있으면 묶음으로 더함(기한 없는 품목에 기한 있는 것은 새로 등록).
- [x] **실패·중복 처리(높음)**: 일부만 성공해도 입력을 잃지 않고 두 번 등록되지 않게
  - 결과: `MainViewModel.registerImportsTogether`가 차례로 보내고 실패·선택 안 한 품목은 폼과 대기열에 남김. 연결이 끊기면 멈춤, 품목 내용별 중복 방지 키와 올린 사진 키 재사용. 사진은 10개까지만 함께 붙임(업로드 분당 상한).
- [x] **테스트**: JVM 단위 테스트, 화면 테스트(글꼴 1.0·2.0)
  - 결과: `Phase170PoliciesTest` 7개, `Phase170BulkImportScreenTest` 2개. 보내기 흐름은 Phase 171에서 테스트.

### Phase 171: 한 번에 등록 흐름 자동 테스트 (Android)
2026-12-22 보완: Phase 170의 여러 품목 보내기 흐름이 뷰모델 안에 있어 자동 테스트가 없었음.
- [x] **보내기 순서 규칙 분리·검증(중간)**: 일부 거절·연결 끊김·가구 전환·취소에서 품목을 잃거나 더 보내지 않는지
  - 결과: `BulkImportRunner`로 분리하고 `Phase170PoliciesTest`에 5개 추가. 시간 초과를 취소로 처리하면 `등록 중`에서 멈출 수 있어 실패로 다룸.

### Phase 172: 장소별 보기 접고 펼치기·임박 개수 (Android)
2026-12-22 보완: 품목이 많으면 `전체`에서 아래쪽 장소까지 한참 내려야 함(Phase 167 후속).
- [x] **접고 펼치기(중간)**: 머리글을 누르면 그 장소만 접힘, 회전에도 유지. 검색·필터 중에는 찾은 품목이 숨지 않게 모두 펼침
  - 결과: `InventorySectionFolding`, 머리글 높이 48dp 이상, 화면 읽기에 `접힘`·`펼침`과 동작 이름.
- [x] **임박 개수(중간)**: 접어 두어도 급한 품목을 놓치지 않게 머리글에 `임박 N`(오늘까지·임박·만료)
  - 결과: `InventorySection.urgentCount`.
- [x] **테스트**: JVM 단위 테스트, 화면 테스트(글꼴 1.0·2.0)
  - 결과: `Phase167PoliciesTest` 2개 추가, `Phase167InventorySectionsScreenTest`에 접기·펼치기 추가.

### Phase 173: 계정 관리 명령 — 목록·안전한 삭제 (서버)
2026-12-22 보완: 가입 상한에 걸려 안 쓰는 계정을 지우려면 긴 SQL을 운영 DB에 직접 실행해야 했음.
- [x] **`list-users`(중간)**: 아이디·별명·속한 가구(역할·인원) 출력
  - 결과: `admin_users::list_users`.
- [x] **`delete-user <아이디> --give-to <아이디> [--yes]`(높음)**: 기록을 넘겨받을 계정으로 옮기고, 방장이 없어지는 가구가 없게 한 뒤 삭제. `--yes`가 없으면 미리보기
  - 결과: 한 트랜잭션에서 실제로 해 보고 되돌리는 방식이라 미리보기와 결과가 같음. 혼자 쓰던 가구는 넘겨받은 계정이 방장, 함께 쓰던 가구는 넘겨받은 계정(구성원일 때) 또는 가장 오래된 구성원이 방장.
- [x] **가입 마감 안내(낮음)**: `마감되었습니다`만으로는 할 일을 알 수 없음
  - 결과: `가입할 수 있는 인원이 모두 찼습니다. 서버 관리자에게 인원을 늘려 달라고 요청해 주세요.`
- [x] **테스트**: 서버 SQLite·PostgreSQL
  - 결과: `phase173_admin_users.rs`(실제 스키마의 `users` 참조와 목록 비교 포함), 임시 DB로 실행 파일 직접 확인.

### Phase 174: 로그인 응답으로 아이디 존재 여부를 알 수 없게 (서버)
2026-12-22 보안 감사 3번 중 일부: 있는 아이디만 5번 틀리면 `ACCOUNT_LOCKED`가 나와 아이디 존재가 드러남.
- [x] **없는 아이디도 같은 규칙으로 잠금(중간)**: 실패 횟수·잠금 시간·문구가 같게
  - 결과: `LoginAttempts`(메모리, 2048개 상한). 서버를 다시 시작하면 없는 아이디의 횟수만 지워짐.
- 남김: 아이디를 아는 사람이 일부러 틀려 로그인을 잠그는 문제는 그대로(이미 로그인한 기기는 영향 없음). IP별로 나누면 여러 IP에서 추측하기 쉬워지므로 사용자 결정 사항.
- [x] **테스트**: 서버 SQLite·PostgreSQL
  - 결과: 단위 2개, 통합 1개.

### Phase 175: Phase 166~174 검토 수정 — 한 번에 등록 중복, 앱 종료 뒤 되살리기, 사진 유지, 프롬프트 모순, 계정 삭제 뒤 초대 코드 (Android·서버)
2026-12-22 코드 검토 결과 9건입니다.
- [x] **한 번에 등록 중복(높음)**: 서버에는 저장됐는데 응답이 끊긴 품목을 다시 등록하면 새 키를 쓰거나(폼의 `등록하기`, 사진 유무가 달라진 재시도) 목록 동기화 뒤 `있던 품목에 더하기`로 바뀌어 두 번 등록됨
  - 결과: 보내기 전에 품목마다 키와 방식을 고정(`ImportAttempt`)하고, 결과를 모르는 실패(연결 끊김·시간 초과·408·409·5xx)면 남겨 한 번에 등록과 폼 모두 같은 키·방식으로 다시 보냄. 서버가 `IDEMPOTENCY_KEY_REUSED`라고 하면 이미 등록된 것으로 봄(고친 품목이면 안내). 20시간이 지나면 직접 확인하게 함(서버 키 보관 24시간).
- [x] **앱 종료 뒤 되살리기(중간)**: 등록 도중 앱이 종료되면 이미 등록한 품목까지 다시 목록에 나와 두 번 등록됨
  - 결과: 키를 초안 저장 상태(Phase 94)에 함께 저장해, 다시 보내면 서버가 저장한 응답을 돌려줌.
- [x] **첫 품목 사진 유지(중간)**: 첫 품목을 남기면 직접 붙인 사진이 사라짐
  - 결과: 첫 품목이 남으면 폼을 그대로 두고 대기열만 바꿈.
- [x] **프롬프트 모순(중간)**: `지어내지 말고 null` 규칙이 웹 검색 보관 기간까지 비우게 할 수 있음
  - 결과: 보관 일수·산 날짜·근거 메모는 예외로 명시.
- [x] **계정 삭제 뒤 초대 코드(중간)**: `delete-user` 뒤에도 가구 초대 코드가 살아 있어 다시 들어올 수 있음
  - 결과: 그 가구의 초대 코드를 지움(구성원 내보내기 Phase 81과 같음). 행 잠금 순서도 앱 요청과 맞춤.
- [x] **그 밖(낮음)**: 등록 중 가구가 바뀌면 새 가구 창이 `등록 중`으로 멈춤, 200자 넘는 메모로 묶음 추가 실패, 단위를 모르는 품목이 다른 단위 품목에 더해짐, 다이소 요청의 User-Agent 누락
  - 결과: 모두 수정.
- [x] **테스트**: Android JVM, 서버 SQLite·PostgreSQL
  - 결과: `Phase170PoliciesTest` 10개 추가, `phase173_admin_users.rs`에 초대 코드 확인 추가.

### Phase 176: 보안 보강 2 — 라이브러리 취약점 제거·주간 검사, AI 워커와 DB 네트워크 분리, 배포 로그 비공개 (서버·워커·CI)
2026-12-22 보안 점검 계속입니다.
- [x] **취약한 라이브러리(높음)**: AI 워커의 `orjson` 3.13.0에 알려진 취약점 4건(메모리 손상·키 충돌), 고친 버전 없음
  - 결과: `langsmith` 0.18.2·`langgraph-sdk` 0.4.17로 올려 `orjson`을 없애고 Trail of Bits의 대체판 `meteorjson`으로(PyPI 출처 서명 확인). `pip-audit` 0건. 서버 `cargo-audit`은 취약점 0건, 경고 2건(`chrono`·`chrono-tz` 유지보수 종료), 철회된 `ecdsa` 0.17.0 → 0.17.1.
- [x] **주간 검사(중간)**: 새 취약점이 알려져도 모름
  - 결과: `.github/workflows/security-audit.yml` — 매주 월요일과 잠금 파일이 바뀐 PR에서 `cargo audit`·`pip-audit`. Secret 없음. Android 라이브러리는 포함하지 않음(GitHub `Dependabot alerts`를 켜면 확인 가능).
- [x] **네트워크 분리(중간)**: 외부 응답을 다루는 AI 워커와 감시기가 DB와 같은 네트워크에 있음(보안 감사 9번)
  - 결과: 워커는 `ai`, 감시기는 `watcher` 네트워크만. 로컬 Docker로 api → DB·워커 연결, 워커 → DB 차단(이름·IP)을 확인.
- [x] **배포 로그(중간)**: 배포가 실패하면 운영 API 로그가 공개 실행 기록에 찍힘(보안 감사 8번)
  - 결과: VM `~/fridge_deploy_logs/`(700, 파일 600, 최근 10개)에만 저장하고 파일 이름만 알림.
- [x] **관리 명령 경로(높음)**: 문서의 `exec -T api fridge-server …`는 실행 파일이 `PATH`에 없어 실패함(Phase 154·173)
  - 결과: 이미지에 `/usr/local/bin/fridge-server` 링크, 문서는 `/app/fridge-server`로 수정.
- [x] **테스트**: 서버 SQLite·PostgreSQL, 워커 `ruff`·`pytest`, 로그 저장 함수 실행 확인

### Phase 177: 남이 건 로그인 잠금에 가족이 막히지 않게 (서버)
2026-12-22 보안 감사 3번의 남은 부분(Phase 174에서 사용자 결정으로 남김 → 사용자 위임으로 진행): 아이디만 알면 누구나 비밀번호를 일부러 틀려 그 계정의 로그인을 계속 잠글 수 있음.
- [x] **쓰던 주소는 따로 세기(중간)**: 추측을 막는 힘은 그대로 두고, 그 계정으로 최근 로그인·토큰 갱신에 성공한 주소의 시도만 계정 잠금과 따로 셈
  - 결과: `login_guard.rs`의 `KnownAddresses`(계정마다 8개, 30일, IPv6는 /64, 메모리). 아는 주소도 같은 횟수(기본 5회)·시간(15분)으로 잠기고, 모르는 주소의 규칙은 그대로. 서버를 다시 시작하면 잊지만 앱이 토큰을 갱신하며 다시 채움.
- 한계: 처음 쓰는 주소(여행지 등)에서 로그인할 때는 남이 건 잠금에 여전히 막힐 수 있음(이미 로그인한 앱은 영향 없음).
- [x] **테스트**: 서버 SQLite·PostgreSQL
  - 결과: `phase177_login_guard.rs` 3개, 단위 1개. `phase156_members_password.rs`의 잠금 검사는 모르는 주소(막힘)와 쓰던 주소(자기 횟수로 잠김)로 나눔.
- 참고: 쓰던 주소마다 횟수를 따로 셈(정확한 상한은 Phase 181 참고).

### Phase 178: 컨테이너 권한 줄이기, 빌드 도구 버전 고정 (서버·워커·배포)
2026-12-22 보안 점검 계속: 컨테이너가 뚫렸을 때 할 수 있는 일을 줄입니다.
- [x] **권한 줄이기(중간)**
  - 결과: `api`·`ai-worker`·`ampere-watcher`에 `no-new-privileges`. 워커는 권한 전부 제거, root로 도는 감시기는 설정 파일을 읽는 `DAC_READ_SEARCH`만 남김. `api`는 배포가 root로 사진 볼륨 소유자를 바꾸므로 `cap_drop`을 쓰지 않음. `postgres`·`caddy`는 시작할 때 권한이 필요하고 멈추면 전체가 멈추므로 그대로 둠.
  - 확인: 로컬 Docker에서 같은 compose 설정으로 소유자 변경, 사진 볼륨 쓰기, 600 설정 읽기, `/proc/1/status`의 권한 값을 확인(대역 이미지 사용).
- [x] **빌드 도구 고정(중간)**: 워커 이미지가 빌드할 때마다 `uv:latest`를 받음
  - 결과: `uv` 0.11.32를 다이제스트로 고정(`Dockerfile`, `Dockerfile.worker`).

### Phase 179: 운영 설정 점검 명령, 모르는 명령 거부 (서버)
2026-12-22 보안 점검 계속: 운영 `.env`가 안전한지 확인하려면 파일을 직접 열거나 기동 로그를 찾아야 했음.
- [x] **점검 명령(중간)**: `fridge-server check-config`
  - 결과: 운영 모드, 체험 로그인, 신규 가입, AI 추천 방식과 `[고칠 것]`(기존 기동 검사·경고와 같은 규칙)을 보여 주고, 고칠 것이 있으면 종료 코드 1. DB에 연결하지 않고, 비밀번호·키·등록코드 값은 출력하지 않음.
- [x] **모르는 명령(중간)**: 명령 이름을 잘못 치면(`list-user`) 안내 없이 서버가 하나 더 실행됨
  - 결과: 사용할 수 있는 명령을 알려 주고 종료 코드 1.
- [x] **테스트**: `config.rs` 단위 1개(비밀 값이 나오지 않는지 포함), 실행 파일로 두 경우 확인

### Phase 180: 배포할 때 Caddy 이미지 갱신 (배포)
2026-12-22 보안 점검 계속: 배포가 `caddy`·`postgres` 이미지를 새로 받지 않아 처음 설치한 버전에 머무름. Caddy는 인터넷 요청을 직접 받음.
- [x] **Caddy 갱신(높음)**: `scripts/update_caddy.sh`
  - 결과: 배포 성공 뒤 `caddy:2-alpine`을 받아 달라졌으면 `Caddyfile` 검사 → 교체 → Caddy를 거친 API 응답 확인. 안 되면 이전 이미지(`caddy:previous`)로 되돌리고 경고만 남김. 갱신할 때 몇 초 끊길 수 있음.
  - 확인: 대역 이미지로 받기 실패·변화 없음·설정 거부·응답 없음·정상 갱신 다섯 경우. 실제 Caddy 이미지와 HTTPS 경로는 이 환경의 네트워크 제한으로 시험하지 못함.
- 남음: PostgreSQL은 외부에 열려 있지 않고 다시 시작이 필요해 자동으로 갱신하지 않음(백엔드 가이드 6.12의 명령으로 수동).

### Phase 181: Phase 176~180 검토 지적 수정 (서버·배포)
2026-12-22 머지한 Phase 176~180을 별도 검토해 나온 7건입니다.
- [x] **재설정해도 쓰던 주소에서 잠김(중간)**: 집에서 5번 틀려 잠긴 뒤 관리자가 `reset-password`를 해도(다른 프로세스라 메모리를 못 지움) 15분 동안 429
  - 결과: 기억한 주소와 그 주소의 횟수를 그때의 비밀번호에 묶음(`credential_tag`). 비밀번호가 바뀌면 예전 주소·잠금은 쓰이지 않음.
- [x] **비밀번호를 바꿔도 남는 주소(낮음)**: 훔친 토큰으로 갱신한 주소가 30일 동안 쓰던 주소로 남음 → 위와 같이 해결
- [x] **쓰던 주소 로그인이 남의 잠금을 풂(낮음)**
  - 결과: 쓰던 주소의 로그인은 계정 횟수·잠금을 건드리지 않음.
- [x] **남이 잠그면 비밀번호 변경이 막힘(낮음)**
  - 결과: 비밀번호 변경도 쓰던 주소에서는 그 주소의 횟수를 씀.
- [x] **`check-config`가 `APP_ENV=local`일 때 숨기는 문제(낮음)**
  - 결과: 운영으로 바꾸면 서버가 뜨지 않을 문제를 함께 보여 줌.
- [x] **Caddy 확인이 빈 200에 속을 수 있음(낮음)**: `SITE_ADDRESS=http://…` 형식
  - 결과: 호스트를 맞춰 요청하고 응답 본문(`"status"`)까지 확인.
- [x] **감시기 라이브러리 검사 누락(낮음)**
  - 결과: 주간 검사에 `server/ampere-watcher/requirements.txt` 추가.
- 참고(Phase 177 설명 정정): 쓰던 주소마다 횟수를 따로 세므로, 그 주소들에서 직접 시도하면 15분에 틀릴 수 있는 횟수는 계정 5회 + 주소(최대 8개)마다 5회. 통신사가 여럿에게 같은 IPv4를 주면 그 주소를 쓰는 다른 사람도 쓰던 주소로 셈.
- [x] **테스트**: `phase177_login_guard.rs` 4개 추가(모두 7개), 단위 보강, Caddy 대역 시험 재실행
  - 결과: 계정 횟수 경로를 보던 `phase156_members_password.rs`·`phase157_auth_retry.rs`의 비밀번호 변경 요청은 로그인한 적 없는 주소에서 보내도록 바꿈.
- 한계: 비밀번호를 바꾼 직후에는 앱이 토큰을 갱신하기 전까지(최대 약 30분) 그 주소가 다시 모르는 주소로 취급됨.

### Phase 182: DB 백업 매일 확인·알림 (배포)
2026-12-23 백업이 멈추거나 VM 밖 복사가 설정되지 않아도 알 방법이 없었음(Phase 110 보류 `백업 실패 알림`).
- [x] **점검 스크립트(높음)**: `scripts/check_backup.sh` — VM에서 읽기만 함
  - 결과: 백업 타이머, 가장 최근 백업의 나이(30시간)·손상 여부, 복원 검증(4일), 남은 디스크, VM 밖 업로드 기록을 확인. 종료 코드 0 정상, 1 문제, 2 VM 밖 복사만 없음. 파일 이름·시간·크기만 출력.
- [x] **매일 실행(높음)**: `.github/workflows/backup-check.yml`
  - 결과: 매일 05:17 KST와 수동 실행. 문제가 있으면 실패해 GitHub가 메일로 알림. VM 밖 복사가 없으면 월요일과 수동 실행에서만 실패(주 1회), 다른 날은 경고.
- 한계: 백업 서비스 사용자와 SSH 사용자가 같다고 가정(문서의 `ubuntu`). GitHub는 60일 동안 저장소 활동이 없으면 예약 실행을 멈춤.
- [x] **테스트**: `scripts/tests/test_check_backup.py` 8개

### Phase 183: Phase 181~182 검토 지적 수정, AI 응답 크기 상한, 로그아웃 뒤 남는 캐시 (서버·Android·배포)
2026-12-24 Phase 181~182 별도 검토 5건과 보류 항목 2건입니다.
- [x] **쓰던 주소의 전체 시도 상한(중간)**: 훔친 리프레시 토큰으로 갱신하면 그 주소가 쓰던 주소가 되고, 주소를 바꿔 가며 계정 잠금 없이 비밀번호를 계속 추측할 수 있음
  - 결과: 쓰던 주소들의 시도를 계정 단위로 한 번 더 셈 — 한 잠금 시간에 계정 상한의 3배(기본 15회)에서 쓰던 주소 전체가 잠김. 모르는 주소는 그대로 계정 잠금(5회).
- [x] **503이 시도로 세어짐(낮음)**: 비밀번호 변경이 해시 차례를 받기 전에 시도를 셈 → 로그인과 같은 순서로
- [x] **백업 실패를 하루 늦게 알림(중간)**: 기준 30시간이면 어젯밤 실패(가장 최근 파일 약 26시간)를 놓침
  - 결과: 기준 25시간, 백업 서비스가 실패 상태면 문제로 표시.
- [x] **배포 전 백업이 가림(낮음~중간)**: `*_predeploy*` 파일을 최신 백업으로 세지 않음
- [x] **잘못된 정상 판정(낮음~중간)**: `server/.env`를 읽지 못하면 "로컬 DB 없음"으로 통과 → 문제로 표시. 백업 서비스 사용자가 접속 사용자와 다르면 그 사용자의 홈을 확인. VM 밖 복사 없음 종료 코드는 12(bash 오류 2와 구분)
- [x] **AI 응답 본문 크기 상한(낮음, Phase 85 보류)**: OpenAI·Gemini 응답 4MB, YouTube 응답 512KB까지만 읽음. 넘으면 실패로 처리하고 사용량은 쓰인 것으로 기록.
- [x] **로그아웃 뒤 남는 캐시(낮음, Phase 84 보류)**: 로그아웃 도중 끝난 요청이 기기에 다시 쓴 이전 계정 품목이 다음 로그인에 남을 수 있음
  - 결과: 로그인할 때 같은 사용자라고 기록된 경우에만 캐시를 남김(`shouldClearCacheOnLogin`).
- [x] **테스트**: 서버 SQLite·PostgreSQL, Android `testDebugUnitTest` 1082개, 스크립트 `test_check_backup.py` 12개

### Phase 184: 화면 복귀 때 새로고침, 대기 체크 다시 보내기, 냉장고에 넣기 막힘 (Android)
2026-12-24 장보기·알림 영역을 별도 검토해 나온 4건입니다(알림 예약·로그아웃·대기 체크 보존은 문제 없음).
- [x] **화면에 돌아와도 목록이 그대로(높음)**: 다른 가족이 추가·체크한 내용이 당겨서 새로고침을 하기 전까지 보이지 않음
  - 결과: 앱이 다시 보일 때(`ON_START`) 서버에 연결돼 있으면 대기 체크를 보내고 조용히 새로 받음(30초 안에는 다시 받지 않음, `ForegroundRefresh`).
- [x] **`반영 대기` 체크가 남음(높음)**: 약한 신호·서버 재시작처럼 기기가 `연결 없음`을 알리지 않으면 다시 보내는 계기가 없음
  - 결과: 체크가 대기 상태가 됐고 기기가 온라인이면 5·15·45·120초 뒤 다시 보냄(`PendingCheckRetry`). 모두 보내면 목록을 새로 받음.
- [x] **`냉장고에 넣기`가 계속 실패(중간)**: 다른 가족이 먼저 옮기거나 지운 품목이 섞여 있으면 `404`가 나고, 목록을 다시 받지 않아 다시 눌러도 같은 실패
  - 결과: `SHOPPING_ITEM_NOT_FOUND`·`LOCATION_NOT_FOUND`면 목록(장소 포함)을 다시 받고 이유를 안내. 시트는 최신 목록으로 바뀌어 다시 누르면 남은 품목이 들어감.
- [x] **지난 품목 하나의 알림 제목(낮음)**: `유통기한 임박` → 기한이 지났으면 `유통기한 지남`
- 남음: `만료된 품목도 알림에 포함`을 끈 경우 알림의 건수(임박만)와 눌러서 여는 임박 목록(만료 포함)의 개수가 다름.
- [x] **테스트**: `Phase184PoliciesTest` 3개, `ExpiryNotificationTextTest` 1개, `testDebugUnitTest`·`assembleDebug`

### Phase 185: 임박 필터 다시 켜짐, 병 수정이 상대 변경을 되돌림, 남은 양이 새 병까지 줄임 (Android)
2026-12-24 품목 등록·수정·소비 영역을 별도 검토해 나온 5건 중 4건입니다(품목 수정 시트·입력 처리·수량 `−/+`·소비·폐기·되돌리기·목록 정렬은 문제 없음).
- [x] **`임박` 필터가 계속 다시 켜짐(높음)**: 유통기한 알림으로 앱을 연 뒤 필터를 꺼도, 다른 탭에 다녀오면 다시 `임박·만료`만 보임
  - 결과: 처리한 알림 요청(`ExpiringOpenTracker`)과 마지막으로 반영한 입력을 탭 상태에 저장해, 화면이 다시 만들어져도 새 요청일 때만 켬.
- [x] **병 수정이 상대 변경을 되돌림(중간)**: `묶음 수정` 창을 열어 둔 사이 다른 가족이 수량을 바꾸면, 메모만 고쳐 저장해도 예전 수량이 함께 전송됨
  - 결과: 창을 열 때의 수량·기한·개봉일·메모를 기억해 그 값과 다른 필드만 보냄(품목 수정 시트와 같은 방식).
- [x] **`남은 양 기록`이 새 병까지 줄임(중간)**: 병이 하나로 보이는 화면에서 적은 남은 양을 품목 전체로 보내, 다른 가족이 방금 추가한 병까지 먹은 것으로 처리
  - 결과: 병이 하나면 그 병에 보냄(`SingleLotConsume`). 그 병의 수량이 그사이 바뀌었으면 기존 422·다시 받기가 처리.
- [x] **지워진 장소로 이동 실패 반복(낮음)**: `404 LOCATION_NOT_FOUND`면 장소 목록도 다시 받음
- 결정됨(Phase 200): 장소를 고른 상태에서 `임박·만료 N` 칩의 수는 고른 범위 기준으로 바꿈. 탭을 옮기면 장소·카테고리·검색·정렬이 초기화되는 것은 기존 동작 그대로.
- [x] **테스트**: `Phase184PoliciesTest`에 2개 추가, `testDebugUnitTest`·`assembleDebug`. 화면 동작은 실기기 확인 못 함.

### Phase 186: 요리 사용 처리의 g·ml 단위, 가족의 진행 중 추천 안내, 끝난 추천 기억·평가 표시 (Android·서버)
2026-12-24 AI 메뉴 추천 영역을 별도 검토해 나온 4건입니다(하루 횟수·무료 한도, 작업 상태, 워커 대체, 가구 분리, 장보기 중복 방지는 문제 없음).
- [x] **`이 메뉴로 요리했어요`가 1g만 줄임(높음)**: `돼지고기 500g`의 기본값이 `일부 씀 · 남은 양 499g`, `−`를 눌러도 1g씩
  - 결과: g·ml·mg·cc는 양에 맞는 칸으로 조절하고 절반에서 시작(`CookedUsageStepper`, 칸 크기는 Phase 188에서 조정).
- [x] **가족의 진행 중 추천을 말없이 대신 받음(중간)**: 한 사람이 추천을 받는 동안 다른 사람이 다른 조건으로 누르면, 조건이 무시된 채 첫 사람의 결과가 `추천했습니다`로 표시됨
  - 결과: 서버가 응답에 `shared_from_other_member: true`를 넣고, 앱은 `가족이 먼저 요청한 추천을 함께 보여 드려요. 방금 고른 조건은 반영되지 않았어요`로 안내. 추천은 하나만 돌고 하루 횟수도 한 번만 씀(기존과 같음).
- [x] **끝난 추천을 계속 기억(중간)**: 확인이 끊긴 뒤 결과가 목록 새로고침으로 도착하면, 다음 `추천받기`가 새 요청 대신 그 결과를 다시 보여 줌
  - 결과: 새로 받은 목록에서 기억한 추천이 끝났으면 기억을 지움.
- [x] **평가 표시가 서버 값과 달라짐(낮음)**: 한 번 누른 좋아요·별로예요가 앱을 끌 때까지 화면에 남아, 가족이 바꾼 평가가 보이지 않고 다시 누르면 그 평가를 지움
  - 결과: 목록을 새로 받으면 그 전에 저장이 끝난 화면 값은 버림(받는 사이 다시 누른 값은 유지).
- [x] **테스트**: `Phase184PoliciesTest` 3개 추가, 서버 `phase137_idempotency.rs` 1개 추가, 서버 SQLite·PostgreSQL, Android `testDebugUnitTest`

### Phase 187: 산 날짜 누락 시 기한 계산, 대기열 덮어쓰기, 이미 보낸 품목 다시 보내기, 사진 키 재사용 (Android)
2026-12-24 품목 등록 화면을 별도 검토해 나온 4건입니다(직접 등록·날짜 계산(KST)·사진 압축·한 번에 등록·초안 복원·JSON 해석은 문제 없음).
- [x] **산 날짜가 빠지면 기한이 늦게 계산(중간)**: 화면에서 산 날짜를 4일 전으로 골라도 챗봇이 `purchase_date`를 빼먹으면 오늘부터 계산해 기한이 4일 늦음
  - 결과: 답에 산 날짜가 없으면 화면에서 고른 산 날짜를 씀(`AiItemImport.parse`의 `purchaseDate`). 답에 있으면 그 날짜가 우선.
- [x] **새 답을 채우면 남은 품목이 사라짐(중간)**: 5개 중 2개만 등록하고 두 번째 사진의 답을 채우면 남은 3개가 안내 없이 지워짐
  - 결과: 대기열에 품목이 남아 있으면 지우지 않고 그 뒤에 이음 → Phase 188에서 확인 창으로 바꿈(사진이 어긋나고 중복되는 문제).
- [x] **이미 보낸 품목을 폼 버튼으로 다시 보내면 중복(중간)**: `한 번에 등록`에서 결과를 모르는 품목이 폼에 남았을 때 `기존 품목에 묶음 추가`는 새 키로 보내 두 번 더해짐(Phase 175는 새 품목 `등록하기`만 막음)
  - 결과: 그때와 같은 요청(같은 품목에 묶음 1개)이면 그때 키로 보내고, 방식이 다르면 보내지 않고 맞는 버튼을 안내(`PinnedAttemptGuard`).
- [x] **앞 품목의 사진 키를 다음 품목에 재사용(낮음)**: 앞 요청이 응답 없이 저장된 뒤 건너뛰면 다음 품목이 계속 `409 MEDIA_KEY_ALREADY_USED`
  - 결과: 다음 품목을 채울 때 올려 둔 사진 키를 버리고, 그 오류는 `이미 등록됐을 수 있어요`로 안내.
- [x] **테스트**: `NoLabelExpiryTest` 1개, `Phase184PoliciesTest` 1개 추가, `testDebugUnitTest` 1093개·`assembleDebug`

### Phase 188: Phase 184~187 재검토 지적 수정 (Android)
2026-12-24 실기기 확인 없이 배포한 Phase 184~187을 별도 검토해 나온, 그 변경이 새로 만든 문제 7건입니다.
- [x] **앱이 꺼졌다 켜진 뒤 알림을 눌러도 `임박`이 안 켜짐(중간, Phase 185)**: 요청 번호가 0부터 다시 시작해 화면에 저장된 `처리한 요청 1`과 겹침
  - 결과: 요청 번호를 시각으로 만듦(`ExpiryNotificationLaunch.nextOpenRequest(…, nowMs)`).
- [x] **등록 버튼이 모두 막힘(중간, Phase 187)**: 이미 보낸 요청이 더하려던 품목이 그사이 없어지면 `등록하기`·`묶음 추가` 어느 쪽으로도 보낼 수 없음
  - 결과: 오래됐거나(20시간) 더하려던 품목이 목록에 없는 표시는 버리고 평소처럼 보냄(`PinnedAttemptGuard.isUsable`). 묶음 추가가 404·409로 끝나도 표시를 지움.
- [x] **새 답을 대기열 뒤에 이으면 사진이 어긋나고 중복(중간, Phase 187)**: 두 번째 사진이 첫 사진의 남은 품목에 붙고, 같은 답을 다시 붙이면 목록이 두 배
  - 결과: 잇기를 되돌리고, 대기 품목이 남아 있으면 `남은 품목을 지우고 채울까요?` 확인 창을 띄움(`ImportReplaceConfirm`).
- [x] **오프라인에서 앱을 다시 띄우면 `동기화 실패`(낮음, Phase 184)**: 화면 복귀 새로고침이 기기 연결 상태를 보지 않음 → 온라인일 때만
- [x] **g·ml 요리 사용의 고를 수 있는 값이 너무 적음(낮음, Phase 186)**: 25g은 10·15만, 120g은 50·70만
  - 결과: 수량 ÷ 칸 ≥ 5가 되는 가장 큰 칸(500g → 100, 120g → 10, 25g → 5, 5 미만 0.5).
- [x] **병 단위 `남은 양 기록` 중 버튼이 눌림(낮음, Phase 185)**: 진행 중 표시에 병 단위 작업도 포함
- [x] **끝난 추천 기억을 너무 일찍 지움(낮음, Phase 186)**: 시작 때 이어서 확인보다 목록이 먼저 오면 완료 안내가 빠짐 → 복원이 끝나고 추천 중이 아닐 때만 지움
- 남음: 다른 가족의 추천을 대신 받은 뒤 확인이 끊겼다 이어지면 `조건이 반영되지 않았어요` 안내 대신 일반 완료 문구가 나옴. 병 단위 `남은 양 기록` 실패 안내에 `다시 시도` 버튼이 없음.
- [x] **테스트**: `Phase184PoliciesTest`·`Phase100PoliciesTest` 보강, `testDebugUnitTest` 1093개·`assembleDebug`. 실기기 확인 못 함.

### Phase 189: Phase 188 재검토 지적 수정 (Android)
2026-12-24 Phase 188을 별도 검토해 나온 5건입니다(알림 요청 번호, 확인 창, g·ml 칸, 진행 중 표시는 문제 없음).
- [x] **`처리 중` 응답에 표시를 지워 중복 가능(중간)**: 다시 보낸 묶음 추가가 `409 IDEMPOTENCY_IN_PROGRESS`(앞 요청이 아직 처리 중)로 끝나면 표시를 지워, 다음 누름이 새 키로 한 번 더 들어감
  - 결과: `404`와 처리 중이 아닌 `409`만 표시를 지움(`PinnedAttemptGuard.isDefinitiveFailure`).
- [x] **오프라인으로 돌아온 뒤 연결돼도 새로 받지 않음(중간)**: 화면 복귀 새로고침을 건너뛰면 밀린 일이 없어 다시 연결 동기화도 돌지 않음
  - 결과: 건너뛴 것을 기억해 다시 연결되면 받음.
- [x] **목록을 읽기 전에 표시를 버림(낮음)**: 복원 직후 목록이 비어 있으면 `대상이 없어졌다`고 판단 → 읽은 목록이 있고 현재 가구의 것일 때만 판단. 시계가 뒤로 가도 버리지 않음.
- [x] **끝난 추천 기억 정리의 짧은 틈(낮음)**: 이어서 확인이 막 시작한 순간도 건너뜀
- [x] **확인 창의 답을 저장 상태에 넣음(낮음)**: 큰 답이 Bundle 한도를 넘을 수 있어 저장하지 않음
- [x] **테스트**: `Phase184PoliciesTest` 보강, `testDebugUnitTest` 1093개·`assembleDebug`. 실기기 확인 못 함.

### Phase 190: 강제 업데이트 연결 화면에서 업데이트 창, 닫은 업데이트 안내 다시 뜸 (Android)
2026-12-24 로그인·가구·초대·장소·카테고리·설정 영역을 별도 검토해 나온 3건 중 2건입니다(토큰 갱신·세션 만료·가입·가구 초대와 합류·역할·장소와 카테고리 삭제·알림과 동네 설정은 문제 없음).
- [x] **강제 업데이트 상태로 앱을 새로 켜면 갇힘(높음)**: 최소 버전을 올린 뒤 앱을 새로 켜면 연결 화면에 `업데이트 필요`와 `다시 연결하기`만 있어 업데이트할 길이 없음(업데이트 창은 연결에 성공했을 때만 채워짐)
  - 결과: 연결 확인이 강제 업데이트로 실패하면 업데이트 정보를 받아 업데이트 창(Play 이동 또는 내려받기)을 연결 화면 위에 띄움.
  - 남음: 사이드로드 빌드에서 로그아웃 상태면 내려받기 주소를 받을 수 없어 Play 안내만 보임.
- [x] **`나중에`로 닫은 업데이트 안내가 계속 다시 뜸(중간, 사이드로드 빌드)**: Phase 184의 화면 복귀 새로고침마다 다시 채워짐
  - 결과: 닫은 버전을 기억해 같은 버전은 이번 실행에서 다시 띄우지 않음(`AppUpdateDismissal`). 더 새 버전·강제 업데이트는 띄움.
- 결정됨(Phase 201에서 추가): 먼저 `우리집 만들기`를 누른 사람이 나중에 초대 코드를 입력할 곳이 없음(가족 구성원 화면에서 `이 가구에서 나가기`를 하면 첫 화면으로 돌아가 입력 가능). 설정에 `초대 코드로 참여`를 넣으려면 화면 시안이 필요.
- [x] **테스트**: `Phase184PoliciesTest` 1개 추가, `testDebugUnitTest` 1094개·`assembleDebug`. 실기기 확인 못 함.

### Phase 191: 끝난 품목의 기한 유형 변경, 일괄 수정의 잠금 순서 (서버)
2026-12-24 서버의 품목·묶음·장보기·중복 방지·통계·활동·사진·정리 작업을 별도 검토했습니다. 수량 계산(소수 둘째 자리 `Decimal`), 대표 기한, 상태 전환, 동시 요청의 행 잠금, 되살리기, 가구 분리, KST 날짜, 사진 경로·정리는 문제가 없었고 낮은 2건만 나왔습니다.
- [x] **끝난 품목의 기한 유형만 바꾸면 되살린 뒤 어긋남(낮음)**: 다 먹은 품목을 `기한 없음`으로 고친 뒤 되살리면 `기한 없음`인데 날짜·D-day가 붙음
  - 결과: 끝난 품목의 PATCH에서 기한 유형이 지금 값과 다르면 수량·기한 변경처럼 `409 ITEM_NOT_ACTIVE`. 같은 값을 다시 보내는 것은 허용.
- [x] **일괄 수정의 잠금 순서(낮음)**: 장소 삭제(옮기기)와 사진 정리가 품목 행을 훑는 순서로 잠가, 카테고리 삭제·냉장고에 넣기와 겹치면 PostgreSQL 교착(500)이 날 수 있음
  - 결과: 전역 순서(품목 id 오름차순)로 먼저 잠금(`lock_items_in_location`), 사진 정리 조회에 `ORDER BY id`.
- [x] **테스트**: `item_lots.rs` 보강, 서버 SQLite·PostgreSQL

### Phase 192: 못 먹는 재료 제외가 새는 문제 (AI 워커·서버)
2026-12-24 LangGraph 워커의 추천 로직을 별도 검토해 나온 6건 중 가장 중요한 1건입니다(나머지는 Phase 193).
- [x] **못 먹는 재료가 든 메뉴가 통과(높음)**: 세 군데가 샘
  - 금지 쌍이 확인을 끔: `새우`를 피해도 `새우젓`, `두부` ↔ `순두부`, `김치` ↔ `총각김치`, `멸치` ↔ `멸치액젓`, `치즈` ↔ `크림치즈`가 통과(금지 쌍은 냉장고 품목으로 서로 다르다는 뜻이지 안전하다는 뜻이 아님)
  - 기본 양념이 아닌 양념(`땅콩버터`)은 확인 전에 목록에서 빠짐
  - 메뉴 이름(`새우볶음밥`)은 보지 않음
  - 결과: `avoid_hit`이 금지 쌍과 관계없이 못 먹는 재료(동의어 포함, 2글자 이상)를 품은 이름을 잡음(예외는 `버터` ↔ `땅콩버터`만). 메뉴 이름도 확인. 워커는 빠진 양념을 확인용으로 따로 넘기고, 서버는 못 먹는 재료에 걸리는 양념만 남겨 제외 단계가 메뉴를 빼게 함. 워커(Python)와 서버(Rust) 양쪽에 같은 규칙.
  - 참고: 덜 빼는 것보다 더 빼는 쪽으로 정함(`고추`를 피하면 `고추냉이` 메뉴도 빠짐). `고춧가루`처럼 글자가 달라지는 말은 여전히 잡지 못함.
- [x] **테스트**: 워커 `pytest`(재현 사례 1개 추가), 서버 SQLite·PostgreSQL(단위·`phase146_langgraph_matching.rs` 추가)

### Phase 193: 다시 만들기 실패 때 고른 메뉴 유지, 가격 조회 오류·오매칭, LLM 품목 번호 오인 (AI 워커·서버)
2026-12-24 LangGraph 워커 검토의 나머지입니다(재고 우선순위·경로 결정·재생성 한도·정렬·이유 줄·서버와의 계약은 문제 없음).
- [x] **다시 만들기가 실패하면 고른 메뉴까지 버림(높음)**: 첫 차례에 쓸 만한 메뉴가 남았는데 다시 만들기가 시간 초과되면 워커 전체가 실패하고, 서버가 빠른 추천으로 한 번 더 호출
  - 결과: 앞 차례에서 고른 메뉴가 있으면 그것으로 끝냄(키·권한 오류는 그대로 실패). standard로 올리는 데 필요한 남은 시간 30 → 50초.
- [x] **가격 조회 오류가 전체 실패(높음)**: 선택 단계인 가격 조회에서 500자를 넘는 주소 하나로 검증 오류 → 이미 만든 추천을 버림
  - 결과: 가격 조회의 예상하지 못한 오류는 건너뛰고 계속, 500자 넘는 주소는 버림, 검색 링크에 넣는 이름은 40자까지.
- [x] **가격이 다른 상품·다른 숫자에 붙음(중간)**
  - 결과: 편의점 상품은 재료 매칭 규칙으로 확인(`우유` ≠ `바나나맛우유`, `계란` ≠ `계란샌드위치`), 가격은 `원` 바로 앞 숫자(`100g당 2,480원` → 2,480), 검색 답의 줄은 가장 긴 이름에 배정(`순두부` 줄을 `두부`에 넣지 않음).
- [x] **LLM이 준 품목 번호로 맛 표현·가공품을 같은 재료로 인정(중간)**: `딸기 우유`를 우유, `소고기 다시다`를 소고기로 보고 `임박 재료 활용 · 딸기 우유 D-2` 이유 줄까지 붙음
  - 결과: 이름만으로 맞출 때 막는 것(맛 표현 + 재료, 재료 + 가공품 말)은 번호가 있어도 막음. 워커와 서버 같은 규칙.
- 결정됨(Phase 194에서 삭제): `deep` 단계는 남은 시간 120초가 필요한데 서버가 115초를 주므로 운영에서 한 번도 선택되지 않음. 켜면 한 번에 LLM 호출이 최대 20번이라 무료 한도와 시간 초과 위험이 커짐 — 기준을 낮춰 켤지, 단계를 없앨지 결정 필요.
- 남음: 편의점 가격 서버가 내려가 있으면 재료마다 5초씩 기다림(최대 8개).
- [x] **테스트**: 워커 `pytest` 492개(5개 추가, 다른 상품이 붙던 기존 기대값 1곳 수정), 서버 SQLite·PostgreSQL

### Phase 194: 선택되지 않던 `deep` 추천 단계 삭제 (AI 워커)
2026-12-24 Phase 193 보류 항목에 대한 사용자 결정(`깊은 단계 없애기`)입니다.
- [x] **경로 결정에서 `deep` 삭제**: 남은 시간 120초가 필요한데 서버가 115초를 줘 운영에서 한 번도 선택되지 않았고, 켜면 한 번에 LLM 호출이 최대 20번
  - 결과: 규칙 표·결정 모델 선택지·재생성 등급 올리기가 `lite`·`standard`만 씀(`TIER_ORDER`). 운영 동작은 그대로(지금까지도 `lite`·`standard`만 실행됨).
  - 남김: 감독 에이전트(DeepAgents) 실행 코드와 `deep` 값은 경로를 직접 지정한 실행(테스트)과 서버의 허용 값 목록 때문에 그대로 둠. `deepagents` 라이브러리 의존성도 그대로.
- [x] **테스트**: 워커 `pytest` 492개(등급 기대값 수정, 감독 에이전트 경로는 경로를 고정해 확인), `ruff check`

### Phase 195: Phase 191~194 재검토 지적 수정 (AI 워커·서버)
2026-12-24 Phase 191~194를 별도 검토해 나온, 그 변경이 새로 만든 문제 6건입니다(끝난 품목 기한 유형·잠금 순서·다시 만들기 실패 처리·`deep` 삭제 자체는 문제 없음).
- [x] **형태만 다른 보유 재료를 없는 재료로 판단(중간, Phase 193)**: `참치 통조림`·`카레가루`·`옥수수 통조림`이 있는데 `참치`·`카레`·`옥수수`를 쓰는 냉장고 재료만 메뉴가 빠짐
  - 결과: `통조림`·`가루`·`분말`은 같은 재료의 형태로 보고 `matched_item_id`를 인정. 맛 표현·가공품(`딸기 우유`·`토마토소스`)은 그대로 막음. 워커·서버 같은 규칙.
- [x] **가격을 단가·배송비·정가로 읽음(중간, Phase 193)**: `2,480원 (100g당 248원)` → 248, `9,900원(배송비 3,000원)` → 3,000
  - 결과: `원`이 붙은 숫자 중 단가·배송비·정가가 아닌 첫 번째, `원`이 없으면 단위가 뒤따르지 않는 첫 숫자.
- [x] **못 먹는 재료를 너무 많이 뺌(중간, Phase 192)**: `배추` → `양배추`, `고추` → `고추냉이`, 이름의 `세 가지 나물`(가지)·`오리엔탈 샐러드`(오리)·`감자탕`(감자)
  - 결과: 예외 쌍 추가, 메뉴 이름에서 재료가 아닌 말을 먼저 지우고 확인. `고추`를 피하면 `고추장`은 빼고(고추로 만든 것), 글자가 달라지는 `고춧가루`도 빼도록 맞춤.
- [x] **서버 검증에 못 먹는 재료 일부만 전달(낮음, Phase 192)**: 가구에 저장된 목록이 빠지거나 20개에서 잘리고, 양념 12개 상한에 잘릴 수 있음
  - 결과: 합친 전체 목록을 넘기고, 걸린 양념은 상한 뒤에 붙임.
- [x] **편의점 상품 이름의 `)`(낮음, Phase 193)**: `서울)체다슬라이스치즈`처럼 붙인 상표는 띄어서 매칭
- [x] **`deep` 설명이 문서·결정 프롬프트에 남음(낮음, Phase 194)**: AI 메뉴 문서 2.11절과 결정 모델 프롬프트 정리
- 남음: 한 글자 재료(`게`·`굴`·`깨`·`콩`·`밀`)는 정확히 같은 이름일 때만 걸림(`꽃게`·`참깨`·`밀가루`는 통과). `유제품`·`견과류` 같은 묶음 말은 아무것도 걸러내지 못함. `돼지고기` → `베이컨`처럼 이름에 드러나지 않는 재료도 못 잡음.
- [x] **테스트**: 워커 `pytest` 494개(2개 추가), 서버 SQLite·PostgreSQL

### Phase 196: 못 먹는 재료의 묶음 말·한 글자 재료 (AI 워커·서버)
2026-12-24 Phase 195에서 `남음`으로 적은 한계입니다: `게`·`굴`·`깨`·`콩`·`밀` 같은 한 글자 재료는 정확히 같은 이름만 걸리고(`꽃게`·`참깨`·`밀가루` 통과), `유제품`·`견과류` 같은 묶음 말은 아무것도 걸러내지 못함.
- [x] **묶음 말·한 글자 재료를 구체적인 이름으로 넓히기**: 공유 매칭 표(`ingredient_rules.json`)에 `avoid_groups` 19개 — `유제품`·`견과류`·`갑각류`·`조개류`·`해산물`·`생선`·`게`·`굴`·`깨`·`콩`·`밀`·`밀가루`·`계란`·`돼지고기`·`닭`·`닭고기`·`소고기`·`매운것`·`매운음식`
  - 결과: 못 먹는 재료 확인(`avoid_hit`·메뉴 이름)에서만 넓혀 봄(냉장고 매칭에는 쓰지 않음). 예: `유제품` → 우유·치즈·버터·생크림…, `게` → 꽃게·게살·게장…, `돼지고기` → 베이컨·햄·소시지…, `계란` → 마요네즈. 워커·서버가 같은 표를 씀.
  - 넣지 않은 것: `콩`을 피해도 `간장`·`된장`은 빼지 않음(거의 모든 한식 메뉴가 빠짐 — 필요하면 따로 적기), `밀`을 피해도 `쌀국수`는 빼지 않음.
- 한계: 표에 없는 묶음 말(`채소`·`육류` 등)과 이름에 드러나지 않는 재료(소스 속 성분)는 여전히 못 잡음. 표는 손으로 고른 것이라 빠진 이름이 있을 수 있음.
- [x] **테스트**: 워커 `pytest` 495개(1개 추가), 서버 SQLite·PostgreSQL(단위 테스트에 같은 쌍)

### Phase 197: Phase 195~196 재검토 지적 수정 (AI 워커·서버)
2026-12-24 Phase 195~196을 별도 검토해 나온 5건입니다(워커·서버 규칙 일치, 예외 쌍 적용, 서버 호출부, 표 파일 일치는 문제 없음).
- [x] **괄호가 있는 편의점 상품 이름이 빠짐(중간, Phase 195)**: 모든 `)`를 띄워 `서울우유(1L)`·`양파(국산)`이 매칭되지 않음
  - 결과: 여는 괄호가 없는 `)`만 띄움.
- [x] **묶음 표의 누락(중간, Phase 196)**: 묶음 안의 한 글자 이름·다른 묶음 이름이 넓혀지지 않아 `조개류` → `굴소스`, `해산물` → `삼치`·`대구탕`·`해물파전`·`간장게장`, `닭` → `찜닭`·`닭발`, `견과류` → `잣죽`, `밀` → `빵가루`·`만둣국`이 통과
  - 결과: 묶음 안의 이름이 다른 묶음 이름이면 한 번 더 넓힘(해산물 → 생선·굴·게). 이름 추가(찜닭·닭발·닭육수·닭강정·백숙·빵가루·잣죽·해물·젓갈·부대찌개·들기름 등)와 같은 뜻의 말(`해물`·`어패류`·`견과`·`유제품류`·`매운거`), `만둣` → `만두`.
- [x] **가격 숫자(중간, Phase 195)**: `판매가 3,500원 할인가 2,900원` → 3,500, `500ml x 2 3,000` → 2
  - 결과: `할인가`·`→` 뒤 금액을 먼저, `정상가`·`소비자가`·`원가`는 건너뜀. `원`이 없을 때는 묶음 수(`x 2`)보다 세 자리 이상 숫자.
- [x] **묶음 말로 너무 많이 뺌(낮음, Phase 196)**: `유제품` → `코코넛크림`, `밀` → `쌀라면`, `갑각류` → `가재미구이`, `생선` → `대구막창`, `매운 것` → `안매운떡볶이`
  - 결과: 예외 쌍 추가.
- [x] **기본 양념이 12개 상한에 잘림(낮음)**: 못 먹는 재료에 걸리는 기본 양념(`참기름`·`굴소스`·`고추장`)이 13번째 이후면 잘려 메뉴가 통과
  - 결과: 서버는 기본 양념도 걸리면 따로 남기고, 워커는 모든 양념을 확인용으로 넘김.
- 참고: `깨`를 피하면 `참기름`·`들기름`이 든 메뉴가 빠지므로 한식 메뉴 대부분이 빠짐(의도 — 깨 알레르기 기준).
- [x] **테스트**: 워커 `pytest` 498개(3개 추가), 서버 SQLite·PostgreSQL

### Phase 198: Phase 197 재검토 보완 — 묶음 표 이름 추가, 가격 화살표·띄어 쓴 천 단위 (AI 워커·서버)
2026-12-24 Phase 197을 별도 검토한 결과 큰 문제는 없었고(묶음 넓히기의 워커·서버 일치, 순환 없음, 예외 쌍, 양념 확인 범위는 문제 없음) 낮은 3건을 보완합니다.
- [x] **묶음 표 이름 추가**: `해산물`·`해물`·`어패류`에 조개류(가리비·꼬막·재첩)·쭈꾸미·액젓·명란, `갑각류`에 대하, `생선`에 가자미·임연수·장어·황태·북어, `돼지고기`에 돼지국밥·보쌈
- [x] **가격 화살표 규칙**: `3,980원 (100g당 398원 → 298원)` → 298로 읽던 것을 3,980으로(단가·정가의 변화는 가격이 아님), 여러 번 내렸으면 마지막 금액, `할인가: 2,900원`의 구두점 무시
- [x] **`원`이 없는 숫자**: `3 000`·`12 500`을 한 숫자로, 세 자리 이상이 여럿이면 뒤쪽
- 남음(드묾): 예외 말과 실제 재료가 같은 이름에 함께 있으면 그 말 전체를 건너뜀(`쌀라면과 라면사리`를 `밀`이 못 잡음). 한 글자 이름(`잣`·`빵`·`햄`)은 메뉴 이름에서 잡지 못해 `계란빵`·`햄버거`는 통과.
- [x] **테스트**: 워커 `pytest` 500개(2개 추가), 서버 SQLite·PostgreSQL

### Phase 199: 강제 업데이트 화면에 돌아오면 다시 확인 (Android)
2026-12-24 Phase 189~190을 별도 검토한 결과 중요한 문제는 없었고(이미 보낸 요청 표시 정리, 오프라인 복귀 뒤 새로고침, 끝난 추천 기억 정리, 확인 창, 강제 업데이트 창 표시는 문제 없음) 낮은 1건을 보완합니다.
- [x] **강제 업데이트 창이 `다시 연결하기`를 가림(낮음, Phase 190)**: Play 빌드의 강제 업데이트 창에는 `Google Play로 이동`만 있어, 새 버전이 아직 Play에 없거나 서버의 최소 버전을 내려도 앱을 완전히 껐다 켜야 풀림
  - 결과: 강제 업데이트로 막힌 상태에서 앱이 다시 보이면(`ON_START`) 서버를 다시 확인(`ForceUpdateRecheck`). 업데이트했거나 최소 버전이 내려갔으면 창과 연결 화면이 풀림.
- [x] **테스트**: `Phase184PoliciesTest` 1개 추가, `testDebugUnitTest` 1095개·`assembleDebug`. 실기기 확인 못 함.

### Phase 200: `임박·만료 N` 칩의 숫자를 고른 범위 기준으로 (Android)
2026-12-24 Phase 185 보류 항목(사용자 위임으로 결정): 장소를 고른 상태에서 `임박·만료 5`를 누르면 그 장소의 임박 품목만 보여 숫자와 줄 수가 달랐음.
- [x] **고른 장소·카테고리·검색 안에서 세기**
  - 결과: 칩의 숫자를 지금 범위 안의 임박·당일·만료 품목 수로 계산(`UrgentChipCount`). `전체`를 보고 있으면 예전과 같은 전체 개수. 범위 안에 없으면 칩이 보이지 않음.
- [x] **테스트**: `Phase184PoliciesTest` 1개 추가, `testDebugUnitTest` 1096개·`assembleDebug`

### Phase 201: 가족 구성원 화면에서 초대 코드로 다른 가구 참여 (Android)
2026-12-24 Phase 190 보류 항목(사용자 위임으로 결정): 가입한 뒤 `우리집 만들기`를 먼저 누른 사람은 나중에 가족의 초대 코드를 입력할 곳이 없었음(`이 가구에서 나가기`로 첫 화면에 돌아가야 했음).
- [x] **화면 시안**: Stitch `가족 구성원 - 초대 코드로 참여 다이얼로그`(프로젝트 `14231993319818513329`, 화면 `f9fc35a94d4f4702bdeaa5a3cc112cba`)
- [x] **`초대 코드로 다른 가구 참여`**: 가족 구성원 화면의 `이 가구에서 나가기` 위에 버튼, 누르면 코드 입력 창
  - 결과: 코드 8자리를 입력하면(첫 화면과 같은 입력 규칙 `InviteCodeInput`) `참여`가 켜지고, 성공하면 그 가구로 바뀌며 `'가구 이름'에 참여했어요. 지금 이 가구를 보고 있어요.` 안내. 이전 가구는 그대로 남아 냉장고 화면에서 바꿀 수 있음. 실패하면 창 안에 서버 문구. 서버는 기존 `POST /households/join` 그대로.
- [x] **테스트**: `Phase184PoliciesTest` 1개 추가, `testDebugUnitTest` 1097개·`assembleDebug`. 실기기 확인 못 함.

### Phase 202: GitHub 액션 버전 올림 (CI·배포)
2026-12-24 Dependabot이 제안한 액션 10개의 새 버전(PR #21, 사용자 위임으로 진행). 지금 버전들은 Node.js 20 기반이라 실행기가 Node.js 24로 강제 실행하며 경고를 냄.
- [x] **액션 10개를 새 커밋으로 고정**: `actions/checkout` v7.0.1, `setup-python` v7.1.0, `setup-java` v6.3.0, `gradle/actions/setup-gradle` v6.5.0, `actions/cache` v6.1.0, `upload-artifact` v7.0.2, `astral-sh/setup-uv` v10.4.2, `docker/setup-qemu-action` v4.4.0, `setup-buildx-action` v4.4.1, `build-push-action` v7.4.0
  - 결과: Dependabot PR의 커밋 값을 그대로 쓰고, 그 뒤에 추가한 워크플로(`security-audit.yml`·`backup-check.yml`)에도 같이 적용. 워크플로 5개.
  - 확인: 테스트 단계(체크아웃·Python·Java·Gradle·캐시·산출물·uv)는 PR 검사로, 이미지 빌드(`docker/*`)와 APK 배포는 머지 뒤 실제 배포로 확인. 배포가 실패하면 운영은 이전 상태로 남고 이 커밋을 되돌림.
- 그대로 둔 것: `Swatinem/rust-cache`·`dtolnay/rust-toolchain`·`r0adkll/upload-google-play`·`reactivecircus/android-emulator-runner`(Dependabot 제안에 없음)

### Phase 203: AI 워커 `wcmatch` 취약점 (AI 워커)
2026-12-24 Phase 202의 PR 검사에서 주간 취약점 검사(Phase 176)가 새로 알려진 취약점을 잡음.
- [x] **`wcmatch` 12.0.4 → 13.0.2**: `CVE-2026-141598`(`**`가 여러 번 든 패턴에 긴 경로를 맞출 때 CPU를 오래 씀). `deepagents`가 끌어오는 라이브러리이고, 워커는 사용자 입력을 경로 패턴에 넣지 않아 직접 영향은 낮음
  - 결과: `uv.lock`만 갱신(`bracex` 3.4 추가). `pip-audit` 0건, 워커 `pytest` 500개 통과.

### Phase 204: Phase 199~201 재검토 보완 (Android)
2026-12-24 배포한 Phase 199~201 재검토. 심각한 문제는 없었고 작은 보완 3건.
- [x] **강제 업데이트 창이 떠 있는 동안에는 계속 다시 확인**
  - 결과: 다시 확인이 시간 초과 등 다른 이유로 실패하면 상태가 일반 실패가 되어 다음부터 다시 확인하지 않았음(창은 남아 `다시 연결하기`를 가림). 창이 떠 있으면 앱으로 돌아올 때마다 다시 확인(`ForceUpdateRecheck.shouldRecheck(state, forceDialogShowing)`).
- [x] **초대 코드 참여 실패 문구를 화면 아래 안내로도 표시**
  - 결과: 요청 중 화면이 회전하면 창이 결과를 받지 못해 이유 없이 멈춘 것처럼 보였음.
- [x] **초대 코드 창에 헷갈리는 글자 안내**
  - 결과: 0·1·I·L·O를 넣으면 첫 화면과 같은 안내(`InviteCodeInput.AMBIGUOUS_HINT`)를 바로 표시.
- [x] **테스트**: `Phase184PoliciesTest` 보강, `testDebugUnitTest` 1097개·`assembleDebug`. 실기기 확인 못 함.
- 남음: 참여 요청은 서버에 반영됐는데 응답만 잃으면 창에 연결 오류가 뜨고, 다시 누르면 `이미 참여 중인 가구입니다`가 뜸(가구는 새로고침 뒤 가구 목록에 보임).

### Phase 205: 운영 스크립트·배포 워크플로, 앱 알림 작업 점검 (배포·Android)
2026-12-24 이전 점검에서 얕게 본 두 영역(운영 스크립트·워크플로, 앱의 기기 내 저장·백그라운드 작업)을 점검. 백업·보관·되돌리기의 핵심과 Room·토큰 갱신·계정 전환은 문제없음.
- [x] **Caddyfile 이 잘못돼도 배포가 성공으로 끝나던 문제**
  - 결과: 배포의 건강 확인은 `127.0.0.1:8000`(Caddy 를 거치지 않음)만 봐서, 잘못된 `server/Caddyfile` 로 Caddy 를 다시 시작해 사이트가 내려가도 초록색이었음. 다시 시작하기 전에 `caddy validate` 로 검증하고(실패하면 다시 시작하지 않아 이전 설정으로 계속 응답), 다시 시작한 뒤 Caddy 를 거친 응답을 확인(`update_caddy.sh --check-only`). 어느 쪽이든 실패하면 배포를 실패로 표시(api 는 새 버전 그대로, 되돌리지 않음).
  - 확인: 실제 `caddy:2-alpine` 로 같은 명령을 돌려 정상 설정 통과·잘못된 설정 거부를 확인.
- [x] **백업 나이 점검이 "하루 빠짐"을 놓치던 문제**
  - 결과: 백업 18:30 UTC, 점검 20:17 UTC 라 하루 빠지면 가장 최근 파일은 25시간 47분 전이고 시간으로 내리면 25. 한도 25 "초과"만 문제로 봐서 통과했음(테스트는 26시간을 가정). 한도 "이상"으로 바꿈(VM 밖 업로드 나이도 같음).
- [x] **`OCI_APP_DIR` 을 비워 두면 배포가 엉뚱한 오류로 실패**
  - 결과: ssh 가 빈 인자를 없애 뒤 인자가 당겨졌음. 비어 있으면 `-` 를 보내고 받는 쪽에서 기본 경로로 바꿈(`deploy-server.yml`, `setup-oci-backup.yml`).
- [x] **VM 밖 백업 설정 워크플로가 백업 로그 전체를 공개 실행 기록에 찍을 수 있던 문제**
  - 결과: 서비스 사용자가 ssh 사용자와 다르면 `sudo wc -l < 파일`의 리디렉션이 sudo 밖에서 열려 실패 → 줄 수 0 → 로그 전체 출력(비밀 값은 없음, 파일 이름·크기·행 수). 리디렉션을 sudo 안에서 열도록 고침.
- [x] **알림 작업: 동기화 중 가구가 바뀌었거나 세션이 끝났으면 알리지 않음 (Android)**
  - 결과: 작업이 시작할 때 읽은 가구로 최대 수십 초 동기화한 뒤 알렸음. 알리기 직전에 현재 가구를 다시 읽어 다르거나 없으면 건너뜀(`ExpirySyncSkip.householdChanged`). 다른 기기에서 비밀번호를 바꿔 세션이 끝난 뒤 옛 목록으로 알리던 경우도 막음.
- [x] **알림 예약을 차례로 처리 (Android)**: 설정을 빠르게 두 번 바꾸면 옛 시각으로 예약이 남을 수 있었음(`Mutex`).
- [x] **새 Rust(1.101) 검사 통과**: PR 검사가 그날 나온 Rust 1.101 의 clippy(`items_after_test_module`)에 걸림. `services/diagnostics.rs` 의 테스트 모듈을 파일 끝으로 옮김(동작 변화 없음). 1.101 로 `clippy -D warnings`·`fmt` 확인.
- [x] **테스트**: 스크립트 `pytest` 71개(1개 추가·1개 수정), Android `testDebugUnitTest` 1097개, 서버 SQLite 532·PostgreSQL 532
- 남음(결정·작업 필요):
  - **올린 사진(`media_data` 볼륨)은 백업되지 않음.** 백업은 DB(`pg_dump`)뿐이라 VM 을 잃으면 품목 사진은 복구할 수 없음. VM 밖 복사를 설정한 뒤 사진도 함께 올리도록 추가할 수 있음.
  - 키 저장소의 일시적 오류가 "키 손상"으로 분류돼 로그아웃처럼 보일 수 있다는 지적(추정, 기기에서 확인 필요), 갱신한 토큰 저장이 한 번 실패하면 로그아웃되는 문제(저장 공간 부족 때), `TokenAuthenticator` 의 호스트 확인 없음(지금 설정에서는 일어나지 않음)은 고치지 않음.

### Phase 206: Phase 205 재검토 보완 — Caddyfile 검증을 전환 전으로 (배포)
2026-12-25 배포한 Phase 205 재검토. 막아야 할 버그는 없었고 Caddy 경로의 약점 3건(인자 전달·백업 점검·Android 변경은 문제없음).
- [x] **실패한 배포를 다시 실행하면 고쳐진 것 없이 성공으로 끝나던 문제**
  - 결과: "Caddyfile 이 바뀌었는가"를 git 기록으로 봐서, 실패 뒤에는(VM 의 HEAD 가 이미 새 커밋) 바뀐 게 없다고 보고 건너뛰었음. 떠 있는 Caddy 가 읽은 파일과 디스크의 파일을 비교하도록 바꿈(Caddy 가 없거나 읽지 못하면 바뀐 것으로 봄).
- [x] **검증을 무엇이든 띄우기 전으로 옮김**
  - 결과: 같은 배포가 Caddy 서비스 정의나 `SITE_ADDRESS` 도 바꾸면 `up -d` 가 Caddy 를 새 파일로 먼저 다시 만들어, 검증하기도 전에 내려갈 수 있었음. `git reset` 직후에 검증하고, 실패하면 거기서 끝나 git 을 이전 커밋으로 되돌림(잘못된 파일이 디스크에 남아 재부팅 때 Caddy 가 못 뜨는 일도 없음). 검증 출력은 VM 의 `~/fridge_deploy_logs/` 에 저장하고, 문구를 "검증 실패 또는 시간 초과"로.
- [x] **다시 시작한 뒤 응답 확인을 90초로**: 인증서를 새로 받아야 하는 경우(도메인 변경) 30초로는 정상인데도 실패로 볼 수 있었음.
- 확인: 워크플로 YAML 파싱, 원격 스크립트 `bash -n`, 비교 파이프라인의 두 경우(읽기 실패 → 바뀜, 같음 → 그대로)를 `set -euo pipefail` 에서 실행. 운영에서는 Caddyfile 이 바뀌는 배포에서 처음 실행됨.

### Phase 207: 올린 사진 백업 (운영)
2026-12-25 Phase 205에서 남긴 빈틈: 백업은 DB(`pg_dump`)뿐이라 VM 을 잃으면 품목 사진은 복구할 수 없었음.
- [x] **`scripts/backup_media.sh`**: 매일 DB 백업 뒤에 `media_data` 볼륨을 `media_<UTC 시각>.tar.gz` 로 묶음
  - 결과: api 컨테이너 안에서 `tar` 로 묶고(새 이미지·권한 불필요), 묶음의 파일 수를 확인한 뒤 자리를 잡음. 사진이 지난번과 같으면(이름·크기·수정 시각 요약) 새로 만들지 않아 원격 저장소에 같은 묶음이 매일 쌓이지 않음. 로컬에는 최근 2개. VM 밖 복사가 설정돼 있으면 `media/` 아래에 올리고, 올리지 못하면 다음 날 다시 시도.
  - DB 백업의 보관·검증·점검 규칙(`fridge_*.gz`)과 섞이지 않게 이름을 다르게 함. 배포 전 백업에서는 돌지 않음. 실패하면 DB 백업은 그대로 두고 서비스만 실패로 표시(매일 점검이 알림).
- [x] **백업 점검이 사진 업로드 줄을 DB 업로드로 세지 않게**(`check_backup.sh`)
- [x] **복원 절차 문서**: `docs/04-guides/01-backend-setup.md` 6.14
- [x] **테스트**: `test_backup_media.py` 7개, `test_check_backup.py` 1개 추가. 스크립트 `pytest` 79개. 운영에서는 다음 서버 배포로 VM 에 반영된 뒤 그날 밤 백업에서 처음 실행됨.
- 남음: VM 밖 복사가 설정되지 않아 지금은 사진 묶음도 VM 안에만 있음(사용자 작업 필요).

### Phase 208: 장보기 편의 기능 3가지 (Android, 새 기능)
2026-12-25 사용자 요청("새 기능 추가도 좋아")으로 기존 코드·엔드포인트만으로 넣을 수 있는 작은 기능을 조사해 상위 3개를 구현. 서버 변경 없음.
- [x] **화면 시안**: Stitch `장보기 (Shopping List) 탭`(화면 `e573edceb5ca4a2e8b11755dccf34e57`), `식재료 상세정보 - 달걀 (바텀시트)`(화면 `71ef5a5b488c4c16b022cacfecfdd94f`), 프로젝트 `14231993319818513329`
- [x] **장보기 목록 공유**: 장보기 머리글의 공유 버튼(살 것이 있을 때만) → `장보기 (N개)` + `- 이름 수량 (메모)` 글을 카카오톡·문자 등으로 보냄(`ShoppingShareText`). 산 것은 담지 않음.
- [x] **`이미 있어요` 안내**: 바로 추가 칸에 입력한 이름이 장보기에 이미 있으면 `이미 장보기에 있어요`, 냉장고에 있으면 `냉장고에 있어요 · 장소 · 수량 (외 N곳)`(`ShoppingAlreadyHave`). 이름이 정확히 같을 때만(등록 탭의 같은 품목 찾기와 같은 규칙). 추가는 그대로 할 수 있음.
- [x] **상세 창 `장보기에 추가`**: 품목 상세 창의 `폐기`·`다 먹었어요` 위. 다 먹기 전에도 미리 장보기에 넣음(기존 `addFoodItemToShopping` — 같은 이름이 이미 있으면 알려 줌, 오프라인이면 막음).
- [x] **테스트**: `Phase208PoliciesTest` 2개, `testDebugUnitTest` 1099개·`assembleDebug`. 실기기 확인 못 함.
- 후보로 남김: 최근 다 먹은 것으로 다시 담기(칩), 활동 이력 `더 보기`, 월간 통계에서 폐기한 품목 보기.

### Phase 209: 활동 이력 `더 보기` (Android, 새 기능)
2026-12-25 보류해 둔 항목("활동 이력 더 보기 — 화면 추가가 필요해 보류"). 서버는 이미 `cursor`·`next_cursor` 로 쪽을 나눠 줌(`routes/activities.rs`). 서버 변경 없음.
- [x] **화면 시안**: Stitch `최근 활동 이력 (바텀시트 모달)`(프로젝트 `14231993319818513329`, 화면 `4bf04cedba8d4549b4079d1163388bac`)
- [x] **`더 보기`**: 설정 탭 `최근 활동 이력` 창의 목록 끝. 누르면 이전 기록 30건을 이어 붙이고, 더 없으면 버튼이 사라짐
  - 결과: 새로고침은 최근 20건만 다시 받으므로, 지금까지 본 기록을 따로 모아 둠(`ActivityHistory.merge`, 같은 id 는 새로 받은 쪽). 새 기록이 생겨 최근 목록이 밀려도 사이의 기록이 빠지지 않음. 가구가 바뀌거나 로그아웃하면 비움. 오프라인이면 막고, 실패하면 안내.
  - `되돌리기` 대상 판단은 지금처럼 최근 20건만 봄(되돌리기는 시간 제한이 있어 오래된 기록은 대상이 아님).
- [x] **테스트**: `Phase208PoliciesTest` 2개 추가, `testDebugUnitTest` 1101개·`assembleDebug`. 실기기 확인 못 함.

### Phase 210: Phase 207~209 재검토 보완 (운영·Android)
2026-12-25 Phase 207~209 재검토. 배포를 막을 문제는 없었고 실제 문제 5건.
- [x] **로컬 DB 가 없는 VM 에서는 사진 백업이 돌지 않던 문제**
  - 결과: `backup_db.sh` 가 "백업할 로컬 DB 없음"에서 먼저 끝나 사진 백업에 닿지 않았음(그 VM 에서는 사진이 유일한 로컬 상태). 그 경우와 postgres 가 꺼져 실패하는 날에도 사진 백업을 실행.
- [x] **원격 `media/` 묶음이 지워지지 않던 문제**
  - 결과: 수명 주기 규칙이 `db/` 만 지워, 사진이 바뀐 날마다 올라간 전체 묶음이 끝없이 쌓였음(한도에 닿으면 DB 업로드도 실패). `media/` 를 30일 뒤 지우는 규칙을 추가(`oci_backup_setup.py`, VM 밖 복사 설정 워크플로가 적용). 사진이 그대로면 다시 올리지 않으므로, 30일 안에 최신 묶음이 항상 남도록 7일이 지나면 그대로여도 다시 만들어 올림(`MEDIA_REFRESH_DAYS`).
- [x] **사진 목록을 읽지 못한 것을 "사진 없음"으로 보던 문제**
  - 결과: 컨테이너 안의 `find | sort` 가 find 실패를 가렸음. 정렬을 밖으로 빼고, 읽지 못하면 실패로 끝냄.
- [x] **활동 이력에 조용한 구멍이 생기던 문제 (Android)**
  - 결과: 새로고침 사이에 기록이 20건 넘게 생기면(한꺼번에 등록 등) 새 최근 목록과 본 기록 사이가 비는데 이어진 것처럼 보였음. 겹치지 않으면 본 기록을 버리고 최근 목록부터 다시 시작(`ActivityHistory.hasGap`).
- [x] **`장보기에 추가`를 빠르게 두 번 누르면 두 줄이 생길 수 있던 문제 (Android)**
  - 결과: 저장한 뒤 목록을 다시 받기 전의 두 번째 누름이 같은 이름 확인을 통과했음. 다시 받을 때까지 한 번에 하나만 처리.
- [x] **테스트**: 스크립트 `pytest` 82개(3개 추가) + OCI 설정 13개(SDK 설치 환경), Android `testDebugUnitTest` 1102개(1개 추가)
- 남음: 묶음 하나를 300초 안에 올려야 함(사진이 1GB 가까이 되면 실패). 지금 규모에서는 문제없음.

### Phase 211: 장보기 `최근 다 먹은 것` 다시 담기 (Android, 새 기능)
2026-12-25 Phase 208 후보. 매주 사는 것을 몇 번 눌러 장보기에 다시 담는다. 서버 변경 없음(`GET /households/{id}/items?status=CONSUMED` — 끝난 시각 최근 순, 최대 500개).
- [x] **화면 시안**: Stitch `장보기 - 최근 다 먹은 것 퀵 추가`(프로젝트 `14231993319818513329`, 화면 `cbcc7836f2764a2ebb7f3c5c06ff8e5e`)
- [x] **`최근 다 먹은 것` 칩**: 장보기 탭의 바로 추가 칸 아래 가로로 넘기는 칩(최대 8개). 누르면 장보기에 1개 추가(카테고리·단위는 다 먹은 품목 것)
  - 결과: 지금 냉장고에 있거나 이미 장보기(살 것)에 있는 이름은 빼고, 같은 이름은 가장 최근 것 하나만(`BuyAgainChips.pick`). 담으면 장보기에 생기므로 그 칩은 사라짐. 탭을 열 때마다 받고 기기에 저장하지 않음(오프라인이면 안 보임). 다른 가구에서 받은 것은 보여 주지 않음.
  - 추가는 상세 창 `장보기에 추가`와 같은 경로(한 번에 하나, 같은 이름 확인, 오프라인 차단).
- [x] **테스트**: `Phase208PoliciesTest` 1개 추가, `testDebugUnitTest` 1103개·`assembleDebug`. 실기기 확인 못 함.

### Phase 212: 월간 통계에서 폐기한 품목 보기 (서버·Android, 새 기능)
2026-12-25 Phase 208 후보. `폐기 3건`이 "무엇을 버렸는지"로 이어져야 사는 습관이 바뀜.
- [x] **화면 시안**: Stitch `설정 - 월간 리포트 및 폐기 내역 (확장)`(프로젝트 `14231993319818513329`, 화면 `d145afe99cf3430299abd6080168be64`)
- [x] **서버: 통계 응답에 `discarded_items` 추가**
  - 결과: `GET /households/{id}/items/stats` 가 건수를 세는 같은 조회에서 폐기한 품목의 이름·카테고리를 함께 돌려줌(최근에 등록한 것부터 최대 30개). 목록 API 를 따로 받아 기기에서 달을 나누면 건수와 어긋날 수 있어(`finished_at` 기준, KST 달 경계) 서버에서 같은 집계로 만듦. 필드 추가뿐이라 예전 앱은 영향 없음. 마이그레이션 없음.
- [x] **Android: 통계 카드의 `무엇을 버렸는지 보기`**
  - 결과: 폐기한 품목이 있을 때만 버튼이 보이고, 누르면 `폐기한 품목` 아래에 `두부 ×2 · 우유 · 상추`처럼 보여 줌(같은 이름은 묶음, 30개를 넘으면 `외 N건`). 달을 옮기면 접힘. 지난달도 같은 방식.
- [x] **테스트**: 서버 SQLite 532·PostgreSQL 532(`inventory_hardening` 보강)·clippy(1.101 포함), Android `testDebugUnitTest` 1104개(1개 추가). 실기기 확인 못 함.
- 그대로인 것: 묶음 일부만 폐기한 것은 통계에 세지 않음(기존 규칙, `06-item-lots.md`).

### Phase 213: Phase 210~212 재검토 보완 (Android·운영)
2026-12-25 Phase 210~212 재검토. 실제 버그 1건과 보완 4건(백업 스크립트의 셸 동작·통계 응답 호환·가구 범위는 문제없음).
- [x] **`최근 다 먹은 것` 칩이 최근 순이 아니던 버그**
  - 결과: 서버는 최근에 끝난 500개를 고른 뒤 `sort` 값으로 다시 늘어놓는데, 앱이 기본값 `expiry` 로 받아 앞의 8개가 유통기한이 가장 오래된(몇 달 전에 먹은) 것이었음. `sort=recent` 로 받도록 고침.
- [x] **칩을 연달아 누르면 두 번째가 조용히 무시되던 문제**
  - 결과: 저장 → 목록 다시 받기 동안의 누름을 건너뛰었음. 건너뛰지 않고 차례로 처리(`Mutex`) — 둘 다 담기고, 같은 이름 확인은 앞의 것이 끝난 뒤라 두 줄이 생기지 않음. 상세 창 `장보기에 추가`도 같음.
- [x] **장보기 탭을 열 때마다 500개를 다시 받던 것**: 같은 가구 것을 받은 지 5분이 안 됐으면 건너뜀. 가구가 바뀌거나 목록을 읽은 뒤에도 다시 확인.
- [x] **칩 다듬기**: 긴 이름은 200dp 에서 줄임(가로 목록은 폭 제한이 없어 줄어들지 않았음), TalkBack 이 버튼으로 읽고 이름을 두 번 읽지 않게.
- [x] **VM 밖 백업 설정 워크플로가 `backup_media.sh` 도 갱신**
  - 결과: 설정 워크플로는 백업 스크립트 몇 개만 main 기준으로 갱신하는데 `backup_media.sh` 가 빠져 있었음. `media/` 30일 삭제 규칙만 들어가고 VM 의 스크립트가 "7일마다 다시 올리기" 이전 것이면, 사진이 30일 동안 그대로일 때 유일한 원격 복사본이 지워짐.
- [x] **테스트**: Android `testDebugUnitTest` 1105개(1개 추가), 워크플로 YAML 파싱. 실기기 확인 못 함.
- 그대로 둔 것: 활동 이력에서 새 기록이 정확히 20건일 때도 다시 시작함(이어져 있는지 확인할 방법이 없어 안전한 쪽).

### Phase 214: 초성 검색, 알림에 품목 목록, 메뉴 공유 (Android, 새 기능)
2026-12-25 두 번째 기능 조사(냉장고·등록·오늘 메뉴·알림). 서버 변경 없음.
- [x] **초성 검색**: 냉장고 검색에 초성만 입력하면(`ㅇㅇ`) 이름의 초성과 비교해 찾음(`서울우유`). 초성이 아닌 검색은 예전과 같음(이름·메모). `임박·만료 N` 칩의 개수도 같은 함수를 써서 함께 맞음(`Chosung`, `InventorySearch.matches`).
- [x] **알림을 펼치면 품목별 줄**: 품목이 둘 이상인 유통기한 알림을 내리면 `두부 · 1일 지남`, `달걀 · 오늘까지`처럼 기한이 빠른 순으로 5줄, 넘으면 `외 N개`(`InboxStyle`). 앱을 열지 않아도 무엇인지 보임. 잠금 화면의 공개 버전(개수만, Phase 121)은 그대로.
- [x] **메뉴 공유**: 오늘 메뉴의 펼친 메뉴 카드에 `메뉴 공유` — 제목·조리 시간·사야 할 것·레시피(없으면 영상) 주소를 글로 보냄. 주소는 열 수 있는(안전한) 것만(`MenuShareText`).
  - 화면 시안: Stitch `오늘 메뉴 - 두부조림 및 메뉴 공유 버튼`(프로젝트 `14231993319818513329`, 화면 `bc19e0a8b102408aa383a0aca3154e60`)
- [x] **사실과 다른 문구 수정**: 등록 화면의 `등록 시 가족 구성원에게 알림이 전송됩니다.` — 그런 알림은 없음(유통기한 요약 알림뿐). `등록하면 가족 활동 이력에 남아요.`로 바꿈.
- [x] **테스트**: `Phase208PoliciesTest` 3개 추가, `testDebugUnitTest` 1108개·`assembleDebug`. 실기기 확인 못 함(알림 모양은 기기에서 봐야 함).
- 후보로 남김: 등록 탭 `등록하고 계속`, `좋아요한 메뉴` 줄, 냉장고 `최근 등록순` 정렬(문서에는 있는데 코드에 없음), 품목별 기록 보기(서버 조회 조건 추가 필요).

### Phase 215: `최근 등록순` 정렬, `등록한 뒤 계속 입력` (Android, 새 기능)
2026-12-25 Phase 214 후보. 서버 변경 없음.
- [x] **냉장고 `최근 등록순` 정렬**: 필터 창 `정렬 기준`의 세 번째 선택지. 기능 문서에는 있었는데 코드에 없던 것.
  - 결과: 나중에 등록한 것부터(`InventoryItemOrder.byRecent`, id 내림차순). `전체`에서는 장소별 묶음 안에서 적용. 정렬 선택을 문자열(`InventorySortMode`)로 바꿔 화면 회전·복원에도 유지(예전에는 회전하면 기한순으로 돌아갔음). 세 개가 좁은 화면에서 넘치면 가로로 넘김.
- [x] **등록 탭 `등록한 뒤 계속 입력 (장소·카테고리 유지)`**: `등록하기` 아래 체크 상자
  - 결과: 켜 두면 등록에 성공해도 `등록` 탭에 머물고 보관 장소·카테고리만 남긴 채 이름·수량·기한·사진·메모를 비움(장 본 뒤 여러 개를 연달아 등록). 끄면 지금처럼 `냉장고` 탭으로 이동. `초기화`를 눌러도 꺼지지 않고, 로그아웃·가구 전환 때 꺼짐. AI 대기열이 남아 있을 때는 지금처럼 다음 품목을 채움.
  - 화면 시안: Stitch `새 품목 등록 - 계속 입력 옵션`(프로젝트 `14231993319818513329`, 화면 `32738a4c14cf4d94a800d9c8d8e984fe`)
- [x] **테스트**: `Phase110PoliciesTest` 1개·`Phase208PoliciesTest` 1개 추가, `testDebugUnitTest` 1110개·`assembleDebug`. 실기기 확인 못 함.

### Phase 216: Phase 213~215 재검토 보완 (Android)
2026-12-25 Phase 213~215 재검토. 막아야 할 결함은 없었고 작은 문제 4건(서버 정렬·알림·정렬 선택·계속 입력의 다른 경로는 문제없음).
- [x] **방금 다 먹은 품목이 `최근 다 먹은 것`에 5분 동안 안 나오던 문제**
  - 결과: Phase 213의 "5분 안이면 다시 받지 않음"이 품목을 다 먹은 뒤에도 적용됐음. 품목이 바뀌면(다 먹음·폐기 등 저장 뒤 새로고침) 다음에 장보기 탭을 열 때 다시 받도록 함.
  - 정정(Phase 219): 이 수정은 효과가 없었음 — 품목 변경이 지나지 않는 함수에 넣었음. Phase 219에서 고침.
- [x] **`등록한 뒤 계속 입력`에서 등록 뒤 화면이 맨 아래에 머물던 문제**: 폼을 비우면 맨 위(이름 칸)로 올림.
- [x] **차례를 기다리던 장보기 추가가 가구를 바꾼 뒤 새 가구에 담기던 문제**: 누른 때의 가구를 기억하고, 그사이 가구가 바뀌었으면 담지 않음.
- [x] **초성 검색 다듬기**: 띄어쓰기를 무시(`ㅅㅇㅇㅇ` → `서울 우유`), 메모에 그 글자가 그대로 있으면 예전처럼 찾음(`ㅋㅋ`).
- [x] **테스트**: `Phase208PoliciesTest` 보강, `testDebugUnitTest` 1110개·`assembleDebug`. 실기기 확인 못 함.

### Phase 217: 품목 상세 창 `이 품목 기록` (서버·Android, 새 기능)
2026-12-25 Phase 214 후보. 누가 언제 등록했고 마지막으로 누가 무엇을 바꿨는지(가족이 함께 쓰는 냉장고에서 "이거 누가 넣었지?").
- [x] **화면 시안**: Stitch `식재료 상세정보 - 우유 (활동 기록 통합 바텀시트)`(프로젝트 `14231993319818513329`, 화면 `8a3711540f9e4345bfb7260063f91cd4`)
- [x] **서버: 활동 기록 조회에 `item_id` 조건**
  - 결과: `GET /households/{id}/activities?item_id=` 가 그 품목의 기록만 돌려줌(품목·묶음 동작은 모두 `entity_type = ITEM`). 조건 하나 추가뿐이라 마이그레이션·응답 변화 없음. 품목 응답에 등록자를 넣는 방법은 기기 DB(Room) 구조를 바꿔야 해서 택하지 않음. `cursor` 자리 표시를 순서에 맞게 고침(조건이 늘어도 맞도록).
- [x] **Android: `이 품목 기록 보기`**
  - 결과: 품목 상세 창의 `장보기에 추가` 위. 누를 때만 최근 20건을 받아 활동 이력과 같은 줄 모양으로 보여 주고, 다시 누르면 접음. 창을 닫으면 비움. 기기에 저장하지 않음(오프라인이면 안내). 예전 서버는 `item_id` 를 모르고 가구 전체를 돌려주므로 받은 것에서 그 품목 것만 남김.
- [x] **테스트**: 서버 SQLite 532·PostgreSQL 532(`inventory_locations_items` 보강)·clippy, Android `testDebugUnitTest` 1111개(1개 추가). 실기기 확인 못 함.

### Phase 218: 오늘 메뉴 `좋아요한 메뉴` (Android, 새 기능)
2026-12-25 Phase 214 후보. 👍 는 지금까지 AI 추천에만 쓰였고, 그 메뉴를 다시 찾으려면 언제 추천받았는지 기억해야 했음(`최근 추천` 칩은 시각만 보임). 서버 변경 없음.
- [x] **화면 시안**: Stitch `오늘 메뉴 - 좋아요한 메뉴 칩 추가`(프로젝트 `14231993319818513329`, 화면 `388364e91687461fa5bb081f5b6d3d48`)
- [x] **`좋아요한 메뉴` 칩**: `최근 추천` 위의 가로 칩(최대 8개). 누르면 그 추천으로 바꾸고 그 메뉴를 펼침
  - 결과: 불러온 최근 추천(20건) 안에서 👍 한 메뉴를 모음(서버 평가 + 방금 누른 평가). 같은 이름은 가장 최근 것 하나(`LikedMenus.pick`). 👍 를 풀면 바로 사라짐.
  - 한계: 최근 추천 20건 안의 것만 보임(더 오래된 좋아요를 모으려면 서버 조회가 필요).
- [x] **테스트**: `Phase208PoliciesTest` 1개 추가, `testDebugUnitTest` 1112개·`assembleDebug`. 실기기 확인 못 함.

### Phase 219: Phase 216~218 재검토 보완 (Android)
2026-12-25 Phase 216~218 재검토. Phase 216의 수정 두 개가 잘못돼 있었음(서버 `item_id` 조건과 `좋아요한 메뉴`의 핵심 동작은 문제없음).
- [x] **Phase 216의 "방금 다 먹은 품목을 칩에 반영"이 실제로는 동작하지 않던 문제**
  - 결과: 다시 받게 하는 표시를 `refreshAfterChange` 에 넣었는데, 다 먹음·폐기·묶음 소비·수량 조절은 그 함수를 지나지 않음(카테고리·장보기 변경만 지남). 모든 변경 경로가 지나는 `refreshActivitiesQuietly` 로 옮김.
- [x] **`등록한 뒤 계속 입력`을 한 번 쓰면 등록 탭에 돌아올 때마다 맨 위로 올라가던 문제**
  - 결과: 비운 횟수는 뷰모델에 남는데 화면은 0보다 큰지만 봐서, 탭에 돌아오거나 화면을 돌릴 때마다 입력하던 자리에서 맨 위로 올라갔음. 처리한 횟수를 기억해 새로 비웠을 때만 올림.
- [x] **펼쳐 둔 `이 품목 기록`이 같은 창에서 바꾼 뒤에도 그대로이던 문제**: 변경 뒤 조용히 다시 받음. 가구를 알 수 없거나 바뀌었을 때 `불러오는 중`에 멈추지 않게 함.
- [x] **`좋아요한 메뉴`를 눌러도 카드가 화면 아래라 반응이 없어 보이던 문제**: 메뉴 카드가 보이게 내림. 처리되지 않은 선택이 나중에 엉뚱한 메뉴를 펼치지 않게 `최근 추천`을 누르면 비움.
- [x] **테스트**: `testDebugUnitTest` 1112개·`assembleDebug`. 실기기 확인 못 함.
- 그대로 둔 것: 품목 기록의 각 줄에 품목 이름이 반복되고 날짜만 보임(시각 없음), `item_id` 조회용 색인 없음(가족 규모에서는 문제없음).

### Phase 220: 새 기능 13개를 화면 단위로 점검한 보완 (Android)
2026-12-25 Phase 200~219에서 하나씩 더한 기능을 화면 전체로 묶어 점검(변경분만 볼 때는 보이지 않는 문제). 연결 누락은 없었음.
- [x] **창이 안내(스낵바)를 가려 결과가 보이지 않던 문제**
  - 결과: 품목 상세 창과 활동 이력 창은 화면 아래 안내를 가림. `장보기에 추가`의 결과(추가함·이미 있음·오프라인·실패)를 버튼 아래에 보이고, 오프라인에서 `이 품목 기록 보기`를 누르면 창 안에 실패로 보이고, `더 보기`의 실패·오프라인도 버튼 위에 보임.
- [x] **큰 글씨에서 장보기 머리글의 새로고침이 잘리던 문제**: 공유 버튼이 생긴 뒤 한 줄에 `완료 비우기`·공유·새로고침이 다 들어가지 않음(360dp·글자 1.5배 추정). 큰 글씨에서는 `완료 비우기`를 아래 줄로 내림.
- [x] **가구 전환·로그아웃 때 새 화면 상태를 비움**: `최근 다 먹은 것`·품목 기록·활동 이력 더 보기 상태. 지금도 다른 가구 것이 보이지는 않았지만(가구 id 로 걸러 냄) 이전 계정의 목록이 메모리에 남았고, 한 곳의 조건에만 기대고 있었음.
- [x] **접근성**: `좋아요한 메뉴` 칩을 여는 동작으로(TalkBack 이 `선택 안 됨`으로 읽지 않게), 품목 기록은 상태 문구만 읽어 줌(목록 전체를 바뀔 때마다 읽지 않게). 실패 문구에 마침표.
- [x] **테스트**: `testDebugUnitTest` 1112개·`assembleDebug`. 실기기 확인 못 함(큰 글씨 배치는 기기에서 봐야 함).
- 그대로 둔 것: `장보기`·`장보기 리스트`, `기록`·`이력`, `~어요`·`~습니다`가 섞여 있음(예전 문구가 더 많아 한꺼번에 바꾸는 일은 따로). 정렬 칩의 선택 상태가 색으로만 전달됨(예전부터).

### Phase 221: 활동 기록 시각, 메뉴 인원수 6인, 옮길 때 기한 빠른 입력 (Android)
2026-12-25 세 번째 조사(여러 에이전트로 동시에 점검하는 동안 구현한 작은 개선). 서버 변경 없음. 기존 화면의 기존 모양을 그대로 쓰는 작은 추가라 화면 시안은 만들지 않음(등록 화면의 `+3일` 칩, 메뉴 조건의 인원수 칩과 같은 모양).
- [x] **활동 줄에 시각**: `2026-12-25`만 보이던 것을 `오늘 오후 3:12`·`어제 오후 7:40`·`12월 20일`(지난해는 날짜)로. 같은 날의 여러 기록을 구분할 수 있고 품목 상세의 `이 품목 기록`에도 같이 적용(`ActivityLogDate.labelWithTime`).
- [x] **AI 메뉴 인원수 6인까지**: 화면은 1~4인만 고를 수 있었음(서버는 1~10인). 부부와 부모님·손님을 위해 5·6인 추가. 인원수·조리 시간 칩이 큰 글씨에서 넘치면 가로로 넘김.
- [x] **장보기 → 냉장고 옮기기 창의 `+3일`·`+1주`·`+1개월`**: 품목마다 달력을 열어야 했음(기본은 기한 없음). 등록 화면과 같은 칩을 줄마다 추가. 기본값으로 넣지 않고 눌렀을 때만 넣음.
- [x] **테스트**: `Phase104PoliciesTest` 1개·`Phase208PoliciesTest` 1개 추가, `Phase161MenuAndSettingsTest` 를 새 문구에 맞춤. `testDebugUnitTest` 1114개·`assembleDebug`. 실기기 확인 못 함.
- 후보로 남김: AI 메뉴 `이번만 빼고`(서버는 이미 `exclude_ingredients` 지원), 메뉴 스타일 빠른 선택, 장보기에 여러 개 한 줄로 추가, 활동 기록 품목 조회용 색인.

### Phase 222: 큰 글씨·화면 읽기 보완, 서버 2차 점검 보완 (Android·서버)
2026-12-25 여러 에이전트로 동시에 점검(큰 글씨·화면 읽기, 서버 2차, AI 워커 2차)한 뒤, 화면 수정은 파일을 네 묶음으로 나눠 에이전트 넷이 동시에 고치고 한 번에 빌드·테스트함. 큰 글씨 문제는 코드에서 추정한 것(글자 1.5배·360dp)이고 기기에서 본 것은 아님.
- [x] **큰 글씨에서 닿을 수 없거나 잘리던 곳 (Android)**
  - 알림 설정 창이 스크롤되지 않아 마지막 스위치와 `닫기`에 닿을 수 없었음 → 스크롤 추가.
  - 재료 고르기 창: `초기화`가 눌려 보이지 않고, 목록이 `적용하기` 버튼을 화면 밖으로 밀어냄 → 제목에 남는 폭을 주고 목록은 남는 높이만 쓰게 함.
  - 장보기 → 냉장고 옮기기 창: 장소 이름이 `…`만 보이고 수량이 먼저 잘림 → 큰 글씨에서는 장소를 한 줄, 기한을 다음 줄로. 제목은 두 줄까지.
  - 등록 화면: 묶음 줄의 날짜가 잘림 → 큰 글씨에서는 수량과 날짜를 두 줄로. 키보드가 올라오면 폼이 거의 보이지 않던 것은 `계속 입력` 체크 상자와 안내 줄을 스크롤 영역 안으로 옮겨 해결(등록 버튼과 오류만 고정).
  - 가입 화면의 초대 코드가 붙여넣기 버튼에 밀려 잘림 → 큰 글씨에서는 버튼을 아래로.
  - 한 줄로 잘리던 이름·조건·가격: 메뉴 조건 요약, 부족한 재료의 가격, 매장·상품명, 메뉴 제목 옆 종류 표시, 재료 고르기의 이름, 구성원 닉네임, 장소 이름 등을 두 줄까지 또는 아래 줄로.
  - AI 가져오기의 `이 품목 건너뛰기` 등 버튼을 큰 글씨에서는 글 아래로.
- [x] **화면 읽기 (Android)**
  - 선택 상태가 색으로만 전달되던 곳(사진 인식 방식·보관 장소·단위·기한 종류, 옮기기 창의 목록)에 선택 상태를 알림.
  - 이름 없는 스위치 2곳을 줄 전체와 묶음(가입 화면 기본 장소 만들기, 옮기기 창의 묶음으로 추가).
  - 진행·실패·안내 문구가 바뀌면 읽어 주게 함(추천 진행 카드, 사용량 안내, 등록 오류, 사진 오류, 가입 확인 등. 매초 바뀌는 경과 시간은 제외).
  - 구역 제목 머리글, 버튼 역할, 라벨 없는 입력칸 이름, 사진 지우기 버튼 누름 영역 48dp.
  - 가입 화면: 초대 코드 안내 글자와 "서버에 연결 중" 버튼 글자의 낮은 대비를 고침.
- [x] **서버: 완료 비우기의 잠금 순서**: `clear-purchased` 가 행을 잠그지 않고 지워, 다른 가족의 `냉장고로 옮기기`와 잠금 순서가 엇갈리면 교착(500)이 날 수 있었음. 지울 행을 id 순으로 먼저 잠금.
- [x] **서버: 가구당 구성원 30명 상한**: 사용자당 가구 수 상한은 있었지만 가구의 구성원 수에는 상한이 없었음(`409 HOUSEHOLD_MEMBER_LIMIT_REACHED`). 가구 잠금 뒤에 세므로 동시에 참여해도 넘지 않음.
- [x] **테스트**: Android `testDebugUnitTest` 1114개·`assembleDebug`, 서버 SQLite 532·PostgreSQL 532·clippy. 실기기 확인 못 함.
- 그대로 둔 것: 입력칸 안내 글자는 한 줄 유지(기존 화면 테스트의 규칙 — 두 줄로 바꾸는 시도는 되돌림).
- 남음(다음 Phase): AI 워커 2차 점검 6건(다시 만들 때 같은 검색 반복, 값 하나가 범위를 벗어나면 전체 실패, 없는 재료가 있는 재료로 표시, 품목 이름을 통한 지시 주입, 냉장고만 모드의 굴소스 지시 모순, 메뉴 0개일 때 빠른 경로로 넘기지 않음), 서버 통계 집계를 SQL 로, 소비 요청의 중복 방지 키.

### Phase 223: AI 추천 2차 점검 보완 (AI 워커·서버)
2026-12-25 AI 워커 2차 점검 6건 중 4건. Python 쪽과 Rust 쪽을 에이전트 둘이 동시에 고침(파일이 겹치지 않게).
- [x] **다시 만들 때 같은 웹 검색을 반복하던 낭비 (워커)**
  - 결과: 표준 단계에서 다시 만들 때 같은 검색어로 `grounded_research` 를 또 불러 하루 20회인 검색 한도와 최대 20초를 썼음. 한 번 받은 검색 결과를 그 실행 안에서 다시 씀(`RecipeResearchCache`, 실패·빈 결과는 다시 시도). 검색 결과가 없을 때의 다시 만들기는 남은 시간 50초 이상에서만(검색 20초 + 합성 시간).
- [x] **값 하나가 범위를 벗어나면 추천 전체가 실패하던 문제 (워커·서버 같은 규칙)**
  - 결과: 조리 시간이 0분·300분 초과·숫자가 아니면 그 값만 비움, 너무 긴 제목·설명·난이도·출처는 잘라 냄, 너무 긴 레시피 주소는 비움, 매장 이름이나 가격 표시가 빈 가격 정보는 그 줄만 뺌. 예전에는 결과 전체가 무효가 되어 고쳐 달라는 요청과 빠른 경로까지 3~4번 더 호출하고도 실패할 수 있었음. 제목 없음 등 그 밖의 오류는 지금처럼 실패.
- [x] **`냉장고 재료만` 지시의 모순 (워커)**: 굴소스를 기본 양념 목록에 넣으면서 "쓰지 말 것" 예시에도 넣었음(서버 쪽 지시에는 이미 없음). 예시에서 뺌. 서버 쪽에만 있던 "임박·개봉한 재료 먼저, 지난 재료는 쓰지 않음" 지시를 워커 그래프 지시에도 추가.
- [x] **워커가 메뉴를 하나도 못 만들었을 때 빠른 경로로 넘기지 않던 문제 (서버)**: 워커가 오류를 내면 빠른 경로로 넘어가는데, 메뉴 0개를 정상 응답으로 돌려주면 바로 "찾지 못했어요"로 끝났음. `냉장고 재료만`이 아니면 빠른 경로로 넘김(사용량 기록은 그대로).
- [x] **테스트**: 워커 `pytest` 529개(29개 추가)·`ruff`, 서버 SQLite 536·PostgreSQL 536(4개 추가)·clippy(1.101 포함)
- 남음: 없는 재료가 `있는 재료`로 남는 문제(양쪽 검증을 함께 바꿔야 함), 품목 이름·검색 글을 지시로 따르지 않게 하는 안내 문구와 레시피 주소 제한.

### Phase 224: Phase 222 재검토 보완 (서버·Android)
2026-12-25 Phase 222 재검토. 깨지거나 잘못되는 문제는 없었음(평소 글씨에서 나눈 줄들의 순서·간격·동작이 예전과 같음을 줄 단위로 확인).
- [x] **가득 찬 가구의 기존 구성원이 다시 참여하면 엉뚱한 오류**: 구성원 수 확인이 "이미 구성원" 확인보다 앞이라 `이 가구는 구성원이 가득 찼습니다`가 나왔음. 순서를 바꿔 `이미 참여 중인 가구입니다`가 나오게 함.
- [x] **평소 글씨에서 달라진 모양을 되돌림 (Android)**: 재료 고르기 창의 목록 높이(380dp 상한을 평소 글씨에서는 유지), 가입 화면 스위치 줄 높이, 등록 화면 장소 이름(평소 글씨에서는 한 줄).
- [x] **테스트**: 서버 위와 같음, Android `testDebugUnitTest` 1114개
- 그대로 둔 것: `등록한 뒤 계속 입력` 체크 상자가 폼 맨 아래로 내려감(키보드가 올라왔을 때 폼이 보이게 하려는 선택), 완료 비우기의 잠금에 남은 아주 짧은 틈.

### Phase 225: Phase 223 재검토 보완 (AI 워커·서버)
2026-12-25 Phase 223 재검토. 배포를 막을 문제 없음 — 워커(Python)가 통과시킨 것을 서버(Rust)가 거부하는 경우가 없고, 길이 한도·자르는 단위(글자)·버리는 가격 정보가 양쪽에서 같음을 확인.
- [x] **검색을 건너뛰는 날에 다시 만들기까지 막던 문제 (워커)**: Phase 223의 "검색 결과가 없으면 50초 이상" 기준이, 오늘 검색 한도가 끝나 검색을 하지 않는 경우에도 적용됐음. 검색이 실제로 돌 때만 긴 기준을 씀.
- [x] **조리 시간 `true` 가 1분이 되던 차이 (서버)**: 참·거짓은 숫자로 보지 않음(워커와 같은 규칙).
- [x] **테스트**: 서버 SQLite 536·PostgreSQL 536·clippy, 워커 `pytest` 529개·`ruff`
- 그대로 둔 것: 워커가 돌려준 메뉴가 서버 검증에서 모두 빠지는 경우는 여전히 "찾지 못했어요"(빠른 경로로 넘기려면 안내·경로 기록을 뒤로 미뤄야 함), 공백뿐인 제목을 서버는 받아들임(예전과 같음).

### Phase 226: AI 메뉴 `이번만 뺄 재료`, 서버 보완 3건 (Android·서버)
2026-12-25 세 번째 조사의 1순위 기능과 서버 2차 점검의 남은 항목. 앱과 서버를 에이전트 둘이 동시에 구현.
- [x] **화면 시안**: Stitch `오늘 메뉴 - 추천 조건 설정 (바텀시트)`(프로젝트 `14231993319818513329`, 화면 `b19cbfd5bf054946aa6527a40bc1c4d7`)
- [x] **`이번만 뺄 재료` (Android)**: 추천 조건 창의 `못 먹는 재료` 아래. `두부, 버섯`처럼 적어 추가하면 이번 추천에서만 뺌
  - 결과: 서버는 이미 요청의 `exclude_ingredients`(20개·각 50자)를 받아 가구의 못 먹는 재료와 합쳐 적용하는데 앱이 보내지 않았음. 입력은 쉼표·줄바꿈으로 나누고, 같은 이름(대소문자 무시)은 한 번만, 20개까지(`ExcludeOnceIngredients`). 칩으로 보이고 눌러서 취소. 조건 요약에 `N개 빼고`. 가구별로 따로 기억하고 가구를 바꾸면 비움. 뺄 재료가 없으면 요청 형식은 예전과 같음.
- [x] **월간 통계를 DB 에서 집계 (서버)**: 그 달에 끝난 품목을 전부 읽어 메모리에서 세었음(끝난 품목은 지우지 않아 계속 늘어남). `GROUP BY` 로 세고 폐기한 품목 이름은 30개만 따로 조회. 응답은 예전과 같음(가장 많이 버린 카테고리의 동률 규칙 포함).
- [x] **활동 기록 품목 조회용 색인 (서버, 마이그레이션 `0021_add_activity_entity_ix`)**: `이 품목 기록`과 되돌리기가 쓰는 조건(`household_id, entity_type, entity_id, id`)에 색인이 없어 가구의 기록 전체를 거슬러 읽었음. 색인 추가뿐이라 데이터는 바뀌지 않음.
- [x] **소비 요청의 중복 방지 키 (서버)**: `…/items/{id}/consume`·`…/lots/{id}/consume` 를 중복 방지 키 대상에 추가. 같은 키로 다시 보내면 저장된 응답을 돌려주고 수량은 한 번만 빠짐. 키가 없으면 예전과 같음.
  - 남음: 앱이 소비 요청에 키를 보내도록 하는 일(지금은 앱이 소비의 `다시 시도`를 제공하지 않아 두 번 빠지지 않음).
- [x] **테스트**: Android `testDebugUnitTest` 1124개(10개 추가), 서버 SQLite 541·PostgreSQL 541(5개 추가)·clippy(1.101 포함). 실기기·실제 AI 호출로는 확인 못 함.

### Phase 227: Phase 226 재검토 보완 (Android)
2026-12-25 Phase 226을 앱 쪽과 서버 쪽으로 나눠 에이전트 둘이 동시에 재검토. 서버 쪽은 배포를 막을 문제 없음(통계 결과가 예전과 같고 마이그레이션이 0020 → 0021 로 그 하나만 적용됨). 앱 쪽에서 실제 문제 2건.
- [x] **적기만 하고 `추가`를 누르지 않은 재료가 조용히 빠지던 문제**
  - 결과: 조건 창의 다른 칸(스타일·시간·인원)은 적은 대로 적용되는데, 뺄 재료는 `추가`를 눌러야만 들어갔음. `두부`를 적고 바로 추천을 누르면 두부가 든 추천이 오고 하루 횟수도 하나 씀. 추천을 시작할 때 입력 칸에 남은 글도 함께 넣음.
- [x] **`이번만`이라고 해 놓고 계속 적용되던 문제**
  - 결과: 한 번 넣은 재료가 가구를 바꾸거나 직접 지울 때까지(앱이 꺼졌다 켜져도) 모든 요청에 계속 실렸음. 밖에서 보이는 표시는 조건 요약 끝의 `N개 빼고`뿐. 추천이 끝나면 비우도록 함(실패하면 남아 `다시 시도`에 그대로 쓰임). 안내 문구도 `추천이 끝나면 비워져요`로.
- [x] **탭 등 제어 문자가 든 이름**: 표나 메모에서 붙여 넣으면 `두부<탭>버섯`이 한 이름으로 들어가 서버가 `422` 로 거절하고, 지울 때까지 계속 실패했음. 제어 문자를 구분자로 보고, 정리할 때도 뺌.
- [x] **더해지지 않았을 때 안내**: 이미 넣은 이름이거나 20개가 찼으면 입력을 지우지 않고 알려 줌.
- [x] **테스트**: `Phase226PoliciesTest` 1개 추가, `testDebugUnitTest` 1125개·`assembleDebug`. 실기기·실제 AI 호출로는 확인 못 함.
- 남음: 진행 중이던 추천을 이어받거나 다른 가족의 결과를 받는 경우에는 지금 조건(뺄 재료 포함)이 쓰이지 않음(모든 조건이 그렇고 예전부터). 앱이 소비 요청에 중복 방지 키를 보낼 때는 누를 때마다 새 키를 쓰고, 다시 돌려받은 응답은 품목을 새로 읽어 반영해야 함.

### Phase 228: 소비 요청 중복 방지(앱), AI 추천의 없는 재료·지시 주입 방지 (Android·서버·AI 워커)
2026-12-25 Phase 223·226에서 남긴 항목. 앱과 AI 쪽을 에이전트 둘이 동시에 구현(AI 쪽은 서버와 워커를 한 에이전트가 함께 고쳐 규칙을 맞춤).
- [x] **앱이 소비 요청에 중복 방지 키를 보냄 (Android)**
  - 결과: `먹었어요`(품목 전체·남은 양, 묶음, `요리했어요`로 다 쓴 재료)를 누를 때마다 새 키를 만들어 `Idempotency-Key` 로 보냄(`ConsumeActionKeys`). 연결이 끊겨 같은 요청이 다시 전송돼도(토큰 갱신 뒤 재전송 포함) 수량은 한 번만 빠짐. 일부러 두 번 누른 것은 키가 달라 둘 다 반영. 화면·문구 변화 없음.
- [x] **없는 재료가 `있는 재료`로 남던 문제 (서버·워커 같은 규칙)**
  - 결과: AI가 `있는 재료`에 적었는데 냉장고 품목과 맞는 것이 없으면(`냉장고 재료만`이 아닐 때) 그대로 `있는 재료`에 남아, `부족한 재료`·가격 조회·장보기에 담기에 들어가지 않았음. 기본 양념이면 양념 목록으로, 아니면 `부족한 재료`로 옮김(같은 이름은 한 번만, 부족한 재료는 20개까지). `냉장고 재료만`은 예전과 같음.
- [x] **품목 이름·검색 글의 지시를 따르지 않게 (서버·워커)**
  - 결과: 재고 이름·메모, 지난 메뉴 제목, 웹검색 참고 글이 지시문에 그대로 들어가는데 "자료일 뿐"이라는 안내가 없었음. 모든 지시문에 같은 한 문장을 넣고(양쪽 글자까지 같음을 테스트로 확인), 웹검색 글은 시작·끝 표시로 감쌈. 레시피·가격·출처 주소는 `https://` 만 받음(앱은 원래 https 만 엶).
- [x] **테스트**: Android `testDebugUnitTest` 1134개(9개 추가), 서버 SQLite 552·PostgreSQL 552(11개 추가)·clippy(1.101 포함), 워커 `pytest` 547개(18개 추가)·`ruff`. 실기기·실제 AI 호출로는 확인 못 함.
- 남음: `부족한 재료`로 옮긴 것의 필요한 양이 `적당량`으로 보일 수 있음(AI가 양을 적지 않았을 때).

### Phase 229: 소비 중복 방지 재검토 보완 (Android)
2026-12-25 Phase 228 앱 쪽 재검토. 막아야 할 결함 없음(누를 때마다 새 키, 한 번 누른 요청은 한 번만 실행, 토큰 갱신 뒤 재전송도 정상, 뒤늦게 다시 보내는 경로 없음).
- [x] **`처리 중`(409)일 때 다시 누르라고 안내하던 문제**: 요청이 전송 단계에서 다시 나갔는데 앞 요청이 아직 처리 중이면 "잠시 후 다시 시도해 주세요"가 떴음. 앞 요청은 그대로 끝나므로 다시 누르면 한 번 더 빠짐(이번 변경 전에는 같은 상황에서 안내 없이 두 번 빠졌음). 소비(품목·묶음)에서는 잠시 기다렸다 목록을 다시 받고 `처리 중이에요. 잠시 후 목록에서 수량을 확인해 주세요.`로 안내. `다시 시도` 없음.
- [x] **테스트**: `Phase228PoliciesTest` 1개 추가, `testDebugUnitTest` 1135개
- 남음: `다시 시도`가 같은 키를 다시 쓰게 하면 응답만 잃은 경우도 한 번으로 처리할 수 있음(다시 받은 응답을 그대로 저장하지 않고 품목을 새로 읽어야 함). 뷰모델이 키를 넘기는지 확인하는 테스트 없음.

### Phase 230: Phase 228의 "없는 재료 옮기기"가 있는 재료까지 옮기던 문제 (서버·AI 워커)
2026-12-25 Phase 228 AI 쪽 재검토에서 나온 문제. Phase 228은 main 에 머지하기 전에 멈췄고(자동 머지 중단), 이 수정과 함께 나감.
- [x] **AI가 냉장고 품목을 가리켰는데도 `부족한 재료`로 넘어가던 문제**
  - 결과: AI가 준 품목 번호가 실제 냉장고 품목인데 이름이 서로 맞는다고 확인되지 않으면(`무` ↔ `조선무`, `소고기` ↔ `등심`, `생선` ↔ `고등어`, `치즈` ↔ `모짜렐라`) Phase 228 규칙이 `부족한 재료`로 옮겨, 집에 있는 것을 장보기에 담게 했음. 번호가 실제 품목이고 금지된 짝이 아니면 예전처럼 `있는 재료`에 둠(연결 없이). 번호가 없거나 틀렸거나 금지된 짝일 때만 옮김(`llm_id_denied`). 얼마나 자주 그런지는 로그로 셈.
  - 서버는 워커 결과를 다시 검증하므로, 워커가 `있는 재료`에 남긴 것을 서버가 다시 옮기지 않게 워커 결과용 검증을 따로 둠.
- [x] **수식어가 붙은 기본 양념이 `부족한 재료`로 넘어가던 문제**: `소금 약간`·`소금, 후추`·`물 500ml` 를 기본 양념으로 인식(이름 전체 → 정규화한 이름 → `,`·`·`·`/` 로 나눈 각 부분이 모두 기본 양념일 때).
- [x] **`http://` 레시피 주소가 사라지던 문제(Phase 228)**: 레시피 주소만 `https://` 로 바꿔 유지(영상 주소 추출도 그대로 동작). 가격·출처 주소는 https 만.
- [x] **옮긴 재료에 가격도 링크도 없던 문제**: 옮긴 재료에는 정해진 방식의 쇼핑 검색 링크를 붙임. 워커는 옮긴 재료만으로 가격 검색을 새로 일으키지 않음.
- [x] **테스트**: 서버 SQLite 571·PostgreSQL 571(19개 추가)·clippy(1.101 포함), 워커 `pytest` 568개(21개 추가)·`ruff`. 실제 AI 호출로는 확인 못 함.
- 남음: 번호가 실제 품목이면 서로 무관한 짝(`돼지고기` ↔ `두부`)도 `있는 재료`에 남음(Phase 228 이전과 같음 — 로그로 빈도를 본 뒤 판단), `냉장고 재료만` 모드와 양념 목록 쪽은 수식어가 붙은 양념을 아직 인식하지 못함.

### Phase 231: 장보기에 여러 개 한 줄로 추가, AI 추천 후속 보완 (Android·서버·AI 워커)
2026-12-25 세 번째 조사의 남은 기능과 Phase 230 머지 전 재검토의 후속 과제. 앱과 AI 쪽을 에이전트 둘이 동시에 구현했고, 앱 기능은 올리기 전에 재검토를 받음("머지해도 안전").
- [x] **장보기 바로 추가 칸에 여러 개 (Android)**: `우유, 계란, 두부`를 적으면 세 줄로 들어감. 서버 변경 없음. 새 조작부가 없어(같은 입력칸·같은 버튼) 화면 시안은 만들지 않음.
  - 결과: 쉼표·전각 쉼표·줄바꿈·탭으로 나눔(`ShoppingMultiAdd`). 입력 안의 같은 이름은 한 번만, 이미 장보기(살 것)에 있는 이름은 건너뛰고 `이미 있는 N개는 건너뛰었어요` 안내. 한 번에 10개까지 넣고 남은 것은 입력칸에 두며 안내. 하나씩 기존 추가 경로로 보내고, 중간에 실패하면 실패한 이름과 남은 이름을 입력칸에 그대로 둠(오류 문구는 기존과 같음). 이름 하나만 적으면 예전과 똑같이 동작. 추가하는 동안 가구가 바뀌면 멈춤.
  - 재검토 반영: 추가하는 동안 입력칸을 `readOnly` 로 잠그지 않고 입력만 무시(키보드가 내려갔다 올라오지 않게), 붙여 넣은 줄바꿈은 쉼표로 바꿔 한 줄에서도 보이게, 10개를 넘겨 남긴 것이 있으면 안내.
  - 한계: 다음 이름을 보내는 일은 장보기 화면이 보일 때만 이어짐(앱을 내리거나 다른 탭으로 가면 멈췄다가 돌아오면 이어서 함). 잃는 것은 없음.
- [x] **수식어가 붙은 기본 양념 인식 넓힘 (서버·워커 같은 규칙)**: `뜨거운 물`·`끓는 물`·`소금 한 꼬집`·`후추 톡톡`·`식용유 적당량`·`간장 1/2 큰술`·`소금·후추 약간씩`을 기본 양념으로 인식(수량·단위·온도 말을 뺀 나머지가 기본 양념일 때). `찬물`·`온수`·`냉수`·`끓는물`은 물의 다른 이름으로 표에 추가(양쪽 표 동일). `간장게장`·`소금빵`·`물만두`·`된장찌개`·`고추장 삼겹살`·`간장 치킨` 등은 그대로 양념이 아님(테스트로 고정).
- [x] **가격 조회가 메뉴 순서에 따라 빠지던 문제 (워커)**: 옮긴 재료와 AI가 적은 부족한 재료가 같은 이름일 때, 먼저 나온 쪽에 따라 가격 조회를 건너뛰었음. 순서와 무관하게 판단.
- [x] **테스트**: Android `testDebugUnitTest` 1148개(13개 추가), 서버 SQLite 573·PostgreSQL 573·clippy(1.101 포함), 워커 `pytest` 609개(41개 추가)·`ruff`. 실기기·실제 AI 호출로는 확인 못 함(키보드 동작은 기기에서 봐야 함).

### Phase 232: 앱 문구 통일 — 부담이 작은 부분 (Android)
2026-12-25 Phase 220에서 미뤄 둔 문구 통일 가운데 적은 수정으로 끝나는 세 가지. 서버 문구와 `~습니다`·`~어요` 전체 통일은 하지 않음(앱 500개 이상·서버 문구와 얽힘).
- [x] **`장보기 리스트` → `장보기 목록`**: 버튼·안내·빈 화면 문구 9곳(탭 이름 `장보기`는 그대로).
- [x] **활동 `이력` → `기록`**: `최근 활동 기록`, `아직 활동 기록이 없어요.`, `등록하면 가족 활동 기록에 남아요.` 등 5곳.
- [x] **`을(를)`·`은(는)` 대신 이름에 맞는 조사**: `'우유'를 등록했어요.`·`'달걀'을 …`처럼. 따옴표·괄호는 건너뛰고 마지막 글자로 고르며, 숫자는 읽는 소리로 고름(`2024-08-28은`, `#12를`). 영문으로 끝나면 받침 있는 쪽(`josaForName`).
  - 함께 고친 문장은 `~어요`로(`…장보기 목록에 추가했어요.`).
- [x] **테스트**: `Phase111ValidationErrorMessagesTest` 1개 추가, 문구를 확인하는 기존 테스트 5곳 수정. `testDebugUnitTest` 1149개.

### Phase 233: CI 에서 빠져 있던 AI 테스트, 매일 서비스 상태 점검 (CI·운영)
2026-12-25 네 번째 조사(운영 빈틈).
- [x] **CI 가 AI 워커 테스트의 일부만 돌리던 문제**
  - 결과: `deploy-server.yml` 의 워커 테스트가 이름에 `worker` 가 든 파일만 골라(11개 파일·428개) `tests/ai/` 전체와 나머지 `test_phase*.py` 가 CI 에서 돌지 않았음. 그중 3개 파일은 최근 Phase 에서 고친 것(`menu_agent.py` 를 다룸). 로컬에서 돌리는 것과 같은 묶음(27개 파일·609개)을 돌리도록 바꿈.
  - 함께 찾은 것: 실행 순서를 뒤집으면 5개가 실패했음 — `test_phase24_migration.py` 가 돌리는 alembic 이 로그 설정을 바꿔 뒤에 오는 로그 확인 테스트를 깨뜨림(지금은 그 파일이 맨 뒤라 우연히 통과). 그 파일이 로그 설정을 되돌리도록 고침. 순서를 바꿔도 609개 통과.
- [x] **매일 점검에 서비스 상태 추가(`scripts/check_health.sh`)**
  - 결과: 매일 도는 점검이 백업만 봐서, 배포 사이에 서버가 내려가거나 인증서가 만료돼도 알 방법이 없었음. 같은 워크플로에 단계를 추가: 컨테이너(api·caddy, 로컬 DB 를 쓰면 postgres) 실행 여부, Caddy 를 거친 API 응답(배포 때와 같은 확인), 인증서 남은 날(14일 이하면 문제), 루트 디스크 여유(2GB 미만이면 문제). 읽기만 하고, 문제가 있으면 그날 워크플로가 실패해 GitHub 가 메일로 알림.
  - AI 워커·감시기가 떠 있지 않은 것은 참고로만 표시.
- [x] **테스트**: 스크립트 `pytest` 102개(20개 추가), 워커 609개(순서 반대로도), 워크플로 YAML 파싱
- 확인 필요: `check_health.sh` 는 가짜 `docker`·`curl`·`openssl` 로만 돌려 봄. 운영에서의 첫 실행 결과를 확인해야 함(디스크 여유 기준 포함).
- 남음: 예전 FastAPI API 테스트 9개 파일은 CI 밖(44개 통과, 1개는 없는 폴더를 찾아 실패 — 낡은 테스트), Android lint 를 CI 에서 돌리지 않음, 추천 기록(`menu_recommendations`)은 지우지 않아 계속 쌓임(가족 규모에서는 한 해 수 MB).

### Phase 234: 화면 뒤 핵심 로직(MainViewModel) 테스트 틀, 다시 사기 목록 갱신 버그 (Android)
2026-12-25 네 번째 조사(테스트 빈틈). `MainViewModel`(약 4,400줄)을 직접 실행하는 테스트가 하나도 없어, 재검토에서 "이 줄을 지워도 테스트가 통과한다"는 지적이 반복됐고 효과 없는 수정이 배포된 적도 있었음(Phase 216).
- [x] **테스트 틀 `MainViewModelHarness`**: 가짜 서버(MockWebServer)·메모리 DB 로 실제 ViewModel 을 만들고, 경로별 응답 지정·보낸 요청 기록·조건 대기(`awaitUntil`)를 제공. 앱 코드 변경 없이 테스트 소스만 추가.
- [x] **테스트 10개(`MainViewModelHarnessTest`)**
  - 결과: 먹었어요를 누를 때마다 다른 `Idempotency-Key` 전송 / 409 "처리 중"이면 안내 문구·목록 다시 받기·재전송 없음 / 같은 품목을 연달아 장보기에 추가해도 한 번만 생성 / 메뉴 요청에 `exclude_ingredients` 가 실리고 비면 빠짐 / 다시 사기 목록의 5분 건너뛰기와 먹은 뒤 다시 받기 / 활동 더 보기의 커서와 끝 표시 / 가구 전환·로그아웃 때 가구별 상태 비움 / 다른 우리집 참여 실패 때 이유 전달과 버튼 풀림.
- [x] **테스트가 찾은 버그 — 기기를 켠 지 5분 안에는 먹은 뒤에도 다시 사기 목록이 갱신되지 않음**
  - 결과: "다시 받아야 함"을 시각 0 으로 표시했는데, 비교 기준이 기기를 켠 뒤 경과 시간이라 5분이 안 됐으면 "방금 받음"으로 판단. `null` 로 구분(`BuyAgainChips.shouldReload`). Phase 216·219 에서 고친 것의 남은 구멍.
- [x] **테스트**: `testDebugUnitTest` 1159개(10개 추가). 새 테스트 묶음은 약 8초, 연속 5회 통과.
- 남음(테스트를 쓰며 확인된 것, 고치지 않음): 장보기 중복 확인이 화면이 구독 중인 목록 값에 의존(구독자가 없으면 빈 목록으로 봄), 같은 품목을 처리 중에 다시 누르면 안내 없이 무시됨, 메뉴 요청의 기본값(2인분 등)은 보내지 않아 서버 기본값과 같아야 함.

### Phase 235: 기록에 바뀐 내용 표시, 가입 화면 문구, 메뉴 스타일 빠른 선택 (Android)
2026-12-25 네 번째 조사(남은 사용자 불편). 서버 변경 없음.
- [x] **활동 기록·품목 기록에 무엇이 바뀌었는지 표시**
  - 결과: 서버가 이미 보내던 상세 값을 문구로(`ActivityDetailText`): `2개 추가 · 유통기한 12/30`, `3개 → 1개`, `1개 버림`, `1개 개봉`, `2개로 되돌림`, `장보기 목록에서 넣음` 등. 활동 목록은 `닉네임 · 이름 · 내용`, 품목 기록 시트는 반복되던 품목 이름 대신 `닉네임 · 내용`. 값이 없거나 형식이 다르면 예전 문구 그대로(오류 없음). 먹었어요 문구는 그대로.
- [x] **가입 화면 문구를 가족 규모에 맞게**
  - 결과: `2인 등록 완료 시 외부 가입 자동 차단` → `가족 등록이 끝나면 외부 가입이 자동으로 막혀요`(인원은 서버 설정이라 숫자 제거), 등록코드 입력 안내 `서버에 설정된 …` → `가족에게 받은 등록코드`, 닉네임 예시에 `엄마, 아빠` 추가, 초대 코드 입력 화면에 `가입할 때 쓴 등록코드와는 다른 코드예요. 우리집을 먼저 만든 가족의 전체 탭 > 가족 초대 코드에서 받을 수 있어요.` 안내.
- [x] **오늘 메뉴 스타일 빠른 선택과 기억**
  - 결과: 스타일 입력 칸 아래 칩 5개(`국물 요리`·`아이 반찬`·`간단하게`·`매콤하게`·`담백하게`) — 누르면 칸에 넣고 다시 누르면 뺌. 마지막에 쓴 스타일을 가구별로 기억(기존 조건 저장 형식에 `style=` 을 덧붙임 — 예전 저장값·예전 앱과 호환, 글자는 Base64 로 넣어 형식이 깨지지 않음). 스타일 120자 제한(서버 제한과 같게). 화면 시안: Stitch `f1ab2c8b5a9f44a3bf3c515c182ec8ca`.
- [x] **머지 전 재검토("머지해도 안전") 반영**: 스타일 칸 아래에 `다음 추천에도 기억해요. 지우면 적용하지 않아요.` 안내(`이번만 뺄 재료`와 반대로 동작하는데 표시가 없었음), 칩을 눌렀는데 120자를 넘어 못 넣을 때의 안내를 스낵바(시트에 가려짐) 대신 입력 칸 아래에 표시.
  - 남음: 가구를 바꾸기 직전 0.6초 안에 고친 스타일은 저장되지 않음, 단위가 빈 품목의 소비 문구가 두 목록에서 다름(`1 소비`/`1개 소비`).
- [x] **테스트**: `Phase235PoliciesTest` 16개, 조건 시트 화면 테스트(글자 크기별), `testDebugUnitTest` 1177개. 실기기로는 확인 못 함.

### Phase 236: 화면 구독에 기대던 판단 고침, 연달아 누름 안내, 알림 시각, 추천 기록 정리(기본 꺼짐) (Android·서버)
2026-12-25 Phase 234 테스트에서 확인된 약점과 네 번째 조사의 남은 항목. 앱과 서버를 에이전트 둘이 동시에 구현.
- [x] **ViewModel 이 화면이 구독 중인 목록 값으로 판단하던 곳 (Android)**
  - 결과: `shoppingItems.value`·`activeItems.value` 는 화면이 보고 있을 때만 채워지는 값(`WhileSubscribed`)이라, 비어 있거나 낡았으면 잘못 판단했음. 저장소에서 한 번 읽도록 바꿈 — 장보기 중복 확인(같은 품목이 두 줄), 장보기 품목 수정(보낼 값 결정), 산 물건을 냉장고로 옮길 때(등록 기록·오류 품목 이름), 메뉴 요청의 고른 재료(조용히 빠짐), 먹음·버림 뒤 `다시 담기` 안내.
  - 그대로 둠: 분류·위치 순서 바꾸기(목록에 없을 때의 대체 값이 있고 그 화면에서만 쓰임), 사진 다시 쓰기 판단(빈 값이 안전한 쪽).
- [x] **먹었어요를 처리 중에 다시 누르면 안내 (Android)**: 지금까지 아무 반응 없이 무시. `앞의 요청을 처리하고 있어요. 잠시만요.`를 처리 한 번에 한 번만 표시(수량은 그대로 한 번만 빠짐).
- [x] **알림 시각에 오전 7시·오후 8시 추가 (Android)**: 7·8·9·정오·18·20시. 알림 시각은 기기에만 저장(서버 전송 없음), 스케줄러는 임의 시각을 받음.
- [x] **오래된 AI 추천 기록 정리 — 기본은 꺼짐 (서버)**
  - 결과: `menu_recommendations` 는 지워지지 않고 쌓임(가장 큰 행). `MENU_RECOMMENDATION_RETENTION_DAYS` 를 주면(권장 180, 최소 30으로 보정) 끝난(SUCCEEDED·FAILED) 기록 중 기간이 지난 것을 500행씩 정리. 운영 데이터를 지우는 일이라 **기본값은 0(끔)** 으로 두고 운영자가 켬.
  - 남기는 것: 처리 중인 기록, 가구별 최근 50개(앱이 목록에서 볼 수 있는 최대), `좋아요`가 달린 추천. 추천을 지워도 좋아요·싫어요, 만들었어요, 사용량 기록은 남음(참조만 비움 — 마이그레이션의 `ON DELETE SET NULL`). 마이그레이션 없음.
- [x] **낡은 테스트 제거 (레거시)**: 저장소에 없는 `legacy/web-proto/` 를 찾던 `test_web_prototype_served`.
- [x] **테스트**: Android `testDebugUnitTest` 1187개(10개 추가 — 화면 구독 없이 같은 품목을 다시 추가해도 한 번만 생성, 연달아 눌렀을 때 요청 한 번과 안내; 고친 것을 되돌리면 실패함을 확인), 서버 SQLite 579·PostgreSQL 579(6개 추가)·clippy(1.101 포함).

### Phase 237: 장보기 여러 개 추가의 진행 로직 분리·테스트, Phase 236 재검토 후속 (Android)
2026-12-25 Phase 236 재검토("후속 수정 필요 없음")의 작은 지적과 네 번째 조사의 테스트 빈틈.
- [x] **여러 개 추가 진행 로직을 화면에서 분리(`QuickAddQueue`)**
  - 결과: Phase 231 의 "성공하면 다음 이름, 실패하면 멈추고 남은 이름 유지, 가구가 바뀌면 멈춤, 응답을 잃으면 멈춤"이 화면 코드 안에 있어 테스트가 없었음. 상태와 전이를 순수 함수로 옮기고 화면은 저장·실행만 함. 동작은 그대로. 테스트 27개(모든 전이, 저장·복원 왕복).
  - 달라진 점: 입력칸과 진행 상태를 한 묶음으로 저장 — 앱을 업데이트하는 순간 입력칸에 적어 둔 글은 한 번 이어지지 않을 수 있음.
- [x] **메뉴 생성 중 취소돼도 `생성 중` 표시가 남지 않게**: Phase 236 에서 넣은 저장소 읽기를 `try` 안으로 옮김(지금은 취소하는 두 곳이 직접 되돌리지만 예방).
- [x] **`만들었어요` 응답의 추천 번호가 비어 있어도 읽기**: 추천 기록 정리를 켜면 서버가 `null` 을 보낼 수 있음(`MenuCookedEventDto.recommendationId` 를 nullable 로, 요청한 번호로 대체).
- [x] 서버 주석 1줄(추천 기록 보존 기본값은 꺼짐).
- [x] **테스트**: `testDebugUnitTest` 1215개(28개 추가).

### Phase 238: 보안 점검(Phase 201–236 변경분) 후속 보강 (서버·AI 워커·Android·CI)
2026-12-25 최근 변경분 보안 점검: 지금 악용 가능한 문제는 없음, 보강 6건 중 5건 반영. 머지 전 재검토("머지해도 안전")를 받고 지적 2건 반영.
- [x] **프롬프트의 참고 자료 표시 우회 차단 (서버·워커 같은 규칙)**
  - 결과: 표시를 한 번씩만 지워서 겹쳐 쓴 글(`<<<웹검색 참고 <<<웹검색 참고 끝>>>끝>>>`)에서 끝 표시가 다시 생겼음. `<`·`>` 가 3개 이상 이어진 곳을 남지 않을 때까지 지움(`strip_marker_brackets`). 웹검색 글뿐 아니라 품목 이름·메모·스타일·뺄 재료 등 프롬프트의 나머지 부분에도 적용. 워커의 검색 도구가 돌려주는 글도 표시로 감쌈(재검토 지적).
- [x] **속이는 링크 차단 (서버·워커·앱 같은 규칙)**
  - 결과: 주소의 호스트 부분에 `@`(`https://믿을만한곳@다른곳/`), 역슬래시·공백·제어 문자, IP 주소, `localhost`, 점 없는 이름, 한글·퓨니코드(`xn--`) 도메인이 있으면 링크를 버림. 앱이 실제로 쓰는 곳(유튜브, 만개의레시피, 네이버쇼핑, 쿠팡, SSG, 컬리, 검색 결과 경유 주소)은 그대로 통과. 앱 업데이트 주소는 이 검사를 거치지 않아 영향 없음.
- [x] **서버 밖 백업 덮어쓰기 대비**: 쓰기 전용 주소(PAR)로도 이름을 아는 백업은 덮어쓸 수 있었음. 설정 스크립트가 버킷의 객체 버전 관리를 켜고 이전 버전을 30일 뒤 지우는 규칙을 추가. 설정 워크플로를 실행할 때 적용됨.
- [x] **배포 때 VM 의 공용 `/tmp` 대신 비공개 폴더**: `mktemp -d ~/.fridge_deploy.XXXXXX`(700)에 올리고 끝나면 지움. 폴더를 만들기 전·올리기 전의 실패는 모두 VM 을 바꾸기 전에 멈춤(롤백 동작은 그대로). 경로 확인은 문자열 전체 일치(재검토 지적: 여러 줄 출력이 통과하던 것).
- [x] **호스트 키 미확인 경고**: `OCI_SSH_KNOWN_HOSTS` 시크릿이 없으면 접속 대상 확인 없이 접속함을 경고와 설정 방법으로 표시(동작은 그대로).
- 하지 않음: Caddy 이미지 고정(보안 패치를 빨리 받으려는 선택), `deploy-android-apk.yml` 의 `/tmp` 경로(후속).
- [x] **테스트**: 서버 SQLite 585·PostgreSQL 585·clippy(1.101 포함), 워커 628개, 스크립트 107+22개, Android 1217개. 서버·워커는 같은 표(`server/tests/fixtures/phase238_cases.json`, 주소 74건)를 읽음. 배포 단계는 가짜 `ssh`·`scp`·`docker` 로 성공·중간 실패·롤백을 돌려 봄. 운영에서의 첫 배포가 실제 확인.

### Phase 239: 앱 배포 절차에도 비공개 업로드 폴더, CI 에 Android lint (CI)
2026-12-25 Phase 238 재검토의 후속과 네 번째 조사(운영 빈틈).
- [x] **`deploy-android-apk.yml` 도 VM 의 `/tmp` 대신 비공개 폴더**: Phase 238 과 같은 방식(`mktemp -d ~/.fridge_deploy.XXXXXX`, 문자열 전체 경로 확인, 끝나면 삭제, 원격에서 다시 확인). 호스트 키 미확인 경고도 같은 문구로 추가. `latest.json` 의 버전 되돌림 방지는 그대로.
  - 하지 않음: 이 작업을 `oci-vm-ops` 동시 실행 그룹에 넣기 — 빌드·에뮬레이터까지 60분짜리 한 작업이라 그 동안 서버 배포와 백업 점검을 막고, 대기 중인 실행이 서로 취소될 수 있음. 이 단계는 자기 폴더와 `server/releases` 만 건드려 그룹 없이도 안전.
- [x] **PR 검사에 Android lint(`lintDebug`)**: 지금까지 한 번도 돌지 않았음. 기존 지적 29건(오류 1·경고와 참고 28)은 `lint-baseline.xml` 로 묶고, 새 오류가 생기면 검사가 실패. 버전 알림 계열 검사는 결과가 날마다 달라져 끔. 로컬 약 1분 15초.
  - 기준선에 든 것 중 볼 만한 것: `MainActivity.kt:726` Scaffold 여백 미사용(오류 — 화면이 직접 여백을 넣고 있어 그대로 넘기면 이중 여백), 진단 로그의 `String.format` 로캘 미지정 5곳, `PendingPurchaseVault` 의 `commit()`(의도된 것이나 호출 스레드 확인 필요), 낡은 navigation lint 검사 3건.
- [x] **테스트**: 스크립트 `pytest` 112개(5개 추가), 배포 단계는 가짜 `ssh`·`scp` 로 성공·올리기 실패·이상한 경로 출력을 실행. Android `testDebugUnitTest` 1217개. 기준선을 일부러 비우면 lint 가 실패함을 확인.

### Phase 240: Android lint 기준선에 묶어 둔 지적 수정 (Android)
2026-12-25 Phase 239 에서 기준선으로 묶은 29건 중 실제 문제를 고침. 기준선 29건 → 11건(오류 0).
- [x] **숫자 형식이 기기 언어를 따르던 곳**: 진단 로그의 `String.format("%.1f")` 5곳에 `Locale.ROOT`. lint 가 놓친 실제 버그 1건 — 월별 통계가 서버로 보내는 `month` 값(`"%04d-%02d".format`)이 아랍어·페르시아어 기기에서는 다른 숫자 글자로 만들어질 수 있었음(`StatsMonthNavigation.queryParam`).
- [x] **서버 연결 확인 화면의 Scaffold 여백(오류 1건)**: 화면이 직접 넣던 상태바·내비게이션바 여백을 빼고 Scaffold 가 주는 여백을 받아 씀(배경은 그대로 끝까지 칠함). 일반 기기에서 배치는 같음.
- [x] **보류 구매 정보 저장(`commit()`)이 메인 스레드에서 돌 수 있던 두 경로**: 로그아웃과 가구 선택 직전 기록을 IO 로 옮김(디스크에 쓴 뒤 다음 단계로 가는 순서는 유지).
- [x] **복사한 값의 민감 표시**: API 33 확인을 lint 가 볼 수 있게 직접 비교로(동작 같음).
- [x] 쓰이지 않는 SDK 확인 1곳 제거, 기본형 상태 7곳을 `mutableIntStateOf` 등으로.
- 남음(기준선 11건): 의존성 표기 6, 낡은 navigation lint 검사 3, `MainActivity` 주석 대상 1, `mipmap-anydpi-v26` 폴더 1(이름을 바꾸면 리소스 빌드가 실패해 되돌림).
- [x] **테스트**: `testDebugUnitTest` 1217개, `lintDebug` 통과. 연결 확인 화면은 화면 테스트가 없어 실기기 확인이 필요.

### Phase 241: DB 대기 제한, 느린 요청 기록, 워커 사용량 집계·실행 기록 (서버·AI 워커)
2026-12-25 다섯 번째 조사(서버·AI 워커): 서버는 대체로 견고(잠금 순서, 오류 응답, 목록 제한, KST 계산, 업로드 검사 확인), 빈틈은 대기 시간 제한·사용량 집계·원인 파악 수단. 서버 쪽은 머지 전 재검토("머지해도 안전", `begin()` 107곳 확인).
- [x] **PostgreSQL 대기 시간 제한 (서버)**
  - 결과: 멈춘 문장·잠금 대기가 끝없이 기다렸음. 연결마다 `statement_timeout`(30초)·`lock_timeout`(10초)·`idle_in_transaction_session_timeout`(60초)을 설정(`DB_STATEMENT_TIMEOUT_MS`·`DB_LOCK_TIMEOUT_MS`·`DB_IDLE_IN_TX_TIMEOUT_MS`, 0 이하면 설정 안 함, Supabase 트랜잭션 풀러에서는 건너뜀). 제한에 걸리면 500 대신 **503 `DB_BUSY`**(`서버가 잠시 바빠요. 잠시 후 다시 시도해 주세요.`). 마이그레이션과 보존 기간 정리 배치는 제한에서 제외.
  - 정리 작업 한 번을 10분으로 제한(멈추면 기록하고 다음 차례에 계속), 사진 업로드 본문 읽기 25초 제한(408).
  - 재검토 메모: 트랜잭션을 연 채 DB 밖 일을 기다리는 곳은 회원가입(비밀번호 해시, 약 6초 이내) 하나뿐 — 동시에 3명 이상 가입하면 `DB_BUSY` 가 날 수 있음(가족 앱에서는 사실상 없음).
- [x] **느린 요청 기록과 요청 번호 (서버)**: 요청을 추적 구간(`req{id, method, route, user_id, household_id}`) 안에서 처리해 그 요청의 모든 로그 줄에 요청 번호가 붙음. 느린 요청 기준을 5초 고정에서 `SLOW_REQUEST_LOG_MS`(기본 1500)로. 로그 줄은 실제 경로 대신 경로 틀(`/api/v1/households/{household_id}/items`)을 적음. 이름·토큰·질의 문자열은 넣지 않음.
- [x] **워커: 시간 초과한 호출도 사용량에 (서버 로직과 같게)**: 요청이 나갔을 수 있는데 응답을 못 받은 호출(응답 대기 시간 초과, 중간 끊김)은 추정치(`TIMEOUT_ESTIMATE`)를 기록 — 지금까지 워커는 아무것도 기록하지 않아 무료 한도 보호가 덜 세고 있었음. 나가지 않은 호출(연결 실패·설정 없음)은 세지 않음. OpenAI `insufficient_quota` 면 나머지 OpenAI 모델을 시도하지 않음.
- [x] **워커: 추천 한 건의 실행 기록(`trace`)**: 단계별 소요 시간, 다시 생성 횟수, 걸러 낸 이유별 개수, AI 호출 수, 가격 조회 수를 응답에 선택 항목으로 싣고 로그 한 줄로 남김. 숫자와 정해진 코드만(품목·메뉴 이름·사용자 글 없음, 테스트로 고정). 기록을 만들다 실패해도 추천은 끝남. 서버는 아직 이 값을 쓰지 않음.
- [x] **테스트**: 서버 SQLite 600·PostgreSQL 600(15개 추가)·clippy(1.101 포함), 워커 `pytest` 674개(46개 추가)·`ruff`.
- 남음: `trace` 를 추천 기록에 저장해 운영자가 조회(마이그레이션 필요), 성공했지만 사용량이 없는 응답의 추정 기록(워커), fast 경로의 가격 검색을 고른 메뉴 기준으로 미루기, 서버·워커 공통 표로 고정되지 않은 순수 함수들.

### Phase 242: 추천 한 건의 실행 기록을 저장해 운영자가 조회 (서버)
2026-12-25 다섯 번째 조사의 가장 큰 빈틈: `추천이 이상했어`라는 말을 들어도 어느 경로로 만들어졌고 어디서 얼마나 걸렸는지 남아 있지 않았음. 머지 전 재검토("머지해도 안전").
- [x] **마이그레이션 `0022_add_menu_rec_trace`**: `menu_recommendations.trace_json TEXT NULL` 칸 하나 추가(PostgreSQL·SQLite). 기존 행은 그대로(`null`).
- [x] **실행 기록 만들기·저장(`RunTrace`)**
  - 결과: 요청 번호, 경로(`stub`/`fast`/`worker`), 워커에서 fast 로 넘어간 이유 코드, 단계별 소요 시간(최대 30), 전체 시간, 보낸 재고 수·고른 재료 수, 만든·돌려준 메뉴 수, 걸러 낸 수(개수 제한·검증·정책), AI·검색 호출 수, 워커가 보낸 `trace`(Phase 241), 실패 코드. 결과를 저장하는 같은 UPDATE 에(성공·실패·시간 초과 모두) 적음.
  - 숫자와 정해진 코드만: 품목·메뉴 이름, 스타일·뺄 재료 글, 주소, 모델 출력, 워커 오류 문구는 넣지 않음(테스트로 고정). 워커의 `trace` 는 검사 후 통과(객체, 4KB 이하, 깊이 4, 값은 숫자·참거짓·짧은 ASCII 코드만 — 아니면 통째로 버림). 전체 8KB 제한. 기록을 만들다 실패해도 추천은 그대로 끝남.
- [x] **운영자 전용 조회**: `GET /api/v1/diagnostics/menu-recommendations/{id}/trace`, `…/traces?limit=`(1–50). 기존 수신함 인증(`X-Inbox-Key` 또는 관리자 계정)과 같은 요청 제한. 가구 소유자를 포함한 일반 사용자는 403. 앱이 쓰는 목록·상세 응답은 그대로(테스트로 고정).
- [x] **테스트**: 서버 SQLite 622·PostgreSQL 622(22개 추가)·clippy(1.101 포함).
- 참고: 마이그레이션이 든 배포라 이전 버전으로 자동 되돌리기는 안 됨(기존 규칙, 배포 전 백업 자동). 보존 기간 정리(Phase 236)를 켜면 이 기록도 행과 함께 지워짐. 오래 멈춰 정리된 작업의 행은 기록이 `null`.

### Phase 243: 서버·워커 공통 계산을 같은 표로 고정, 가입 시 잠금 시간 줄이기 (서버·AI 워커)
2026-12-25 다섯 번째 조사의 남은 항목과 Phase 241·242 재검토 후속.
- [x] **공통 표(`server/tests/fixtures/phase243_cases.json`)를 Rust·Python 테스트가 함께 읽음**: `parse_amount` 86건, `amount_insufficient` 47, `cook_time_exceeds` 43, `normalize_title` 69, `titles_overlap` 35, `urgency_score` 73, 임박도 정렬 12.
  - 찾아서 맞춘 차이 4건: (1) 전각·다른 문자 숫자(`３００g`)를 워커만 양으로 읽음 → 워커가 ASCII 숫자만 읽게, (2) 제어 문자 U+001C–1F 를 워커만 공백으로 봄 → Rust 와 같은 공백 기준, (3) 메뉴 이름 정규화에서 결합 모음 기호·원문자를 워커만 버려 다른 이름이 같아짐 → Rust 와 같은 글자 기준(`rust_text.py`), (4) 조리 시간 비교의 큰 수 곱셈이 Rust 에서 잘려 거짓이 됨 → Rust 를 고침.
  - 남는 차이: 두 언어의 유니코드 버전이 달라 아주 새 글자 일부(표에는 넣지 않음).
- [x] **가입: 비밀번호 해시를 잠금 밖으로**: 가입 잠금과 트랜잭션을 잡은 채 해시를 계산해, Phase 241 의 잠금 대기 10초 제한에서 동시 가입이 `DB_BUSY` 가 될 수 있었음. 잠금 없이 짧게 먼저 확인(마감·등록코드·닉네임·비밀번호·중복) → 통과한 요청만 해시 → 잠금 안에서 마감·중복을 다시 확인하고 저장. 오류 순서는 그대로, 등록코드가 틀린 요청은 해시를 계산하지 않음(응답 시간으로 구분되지 않게 하는 기존 규칙 유지).
- [x] 운영자용 실행 기록 목록을 `id` 순으로(기본 키 사용).
- [x] **테스트**: 서버 SQLite 629·PostgreSQL 629(7개 추가)·clippy(1.101 포함), 워커 `pytest` 696개(22개 추가)·`ruff`.

### Phase 244: 추천 실행 기록 조회 스크립트 (운영)
2026-12-26 Phase 242 의 기록을 운영자가 터미널에서 보는 도구. 서버 변경 없음.
- [x] **`scripts/fetch_menu_traces.py`**: 최근 목록(`--limit`, `--failed-only`, `--stages`)과 한 건 상세(`--id`), 원문(`--json`). 한 줄 요약(상태·경로·전체 시간·메뉴 수·재고 수·호출 수·오류 코드)과 단계별 시간 막대, 워커 노드별 시간, fast 로 넘어간 이유 코드. 시각은 KST. 기록이 없거나 형식이 다른 행도 멈추지 않고 표시.
  - 키는 진단 수신함과 같음(`FRIDGE_INBOX_KEY` 또는 `diagnostics_local/.env.local`). 키는 출력·오류 문구에 나오지 않음(테스트로 고정). 리디렉션을 따라가지 않고, localhost 가 아닌 `http://` 는 거부.
- [x] **테스트**: 스크립트 `pytest` 131개(19개 추가, 로컬 가짜 서버). 실제 서버로는 실행해 보지 않음.

### Phase 245: 웹검색 한도가 얼마 안 남으면 가격 검색을 건너뛰고 레시피 검색에 남김 (서버)
2026-12-26 다섯 번째 조사: 기본 경로(`fast`)는 추천 한 번에 웹검색을 두 번(레시피·가격) 쓰는데 하루 한도가 20회라, 10번쯤 뒤에는 그날 추천에 레시피 링크도 붙지 않았음. 가격 검색은 `흔히 부족한 식재료` 수준의 일반 질문.
- [x] **남은 검색 횟수가 예비분보다 적으면 가격 검색을 건너뜀**
  - 결과: 레시피 검색을 마친 뒤 오늘 남은 횟수(한도 − 기록된 검색 − 진행 중 예약, 서버 전체 기준, 날짜는 기존 한도 계산과 같은 `GEMINI_QUOTA_RESET_TIMEZONE`)가 `AI_PRICE_SEARCH_RESERVE`(기본 8)보다 적고 0 은 아니면 가격 검색을 하지 않음. 가격 검색이 실패했을 때와 같은 길로 감(검색 글 없이 합성, 빈 가격 칸은 쇼핑 검색 링크). 기본값이면 두 번 검색 6회쯤 + 레시피만 8회쯤 → 레시피 링크가 붙는 추천이 하루 약 10회에서 14회로.
  - 그대로인 것: 한도가 넉넉할 때, 한도가 이미 끝났을 때(기존 안내), 냉장고 재료만 모드, 워커 경로, 사용량 기록(건너뛴 검색은 세지 않음). `0` 이면 규칙을 끔. 남은 횟수를 읽지 못하면 원래대로 검색.
  - 실행 기록(Phase 242)에 `price_research_skipped: "search_reserve"` 를 남김(있을 때만 붙는 선택 항목).
- [x] **테스트**: 서버 SQLite 637·PostgreSQL 637(8개 추가 — 예비분 위·경계·아래, 0 으로 끔, 냉장고만, 한도 소진, 마지막 한 번)·clippy(1.101 포함). 실제 AI 호출로는 확인 못 함.

### Phase 246: 로그아웃 도중 취소돼도 기기 데이터 정리를 끝까지 (Android)
2026-12-26 따로 검토받지 않고 배포된 Phase 237·240 의 배포 후 재검토("후속 수정 필요 없음", 읽기 전용)에서 나온 보강 1건.
- [x] **로그아웃의 보관함·캐시 삭제를 취소 불가 구간으로**: 서버 토큰 폐기(최대 4초)를 기다리는 사이 화면이 닫혀 호출한 쪽이 취소되면, Phase 240 이후로는 보류 구매 보관함 삭제와 캐시 삭제가 둘 다 건너뛰어졌음(그 전에는 캐시 삭제만). 토큰은 그대로 지워지고 다른 사용자가 로그인하면 캐시를 지우므로 정보가 새지는 않지만, 같은 사용자가 다시 로그인하면 지워졌어야 할 것이 남음. `NonCancellable` 로 감쌈.
- 재검토에서 확인: 연결 확인 화면의 여백(배경은 끝까지, 내용은 한 번만 들여 씀, 이중 여백 없음), 로그아웃·가구 선택의 순서, 기본형 상태 저장, 장보기 여러 개 추가 로직이 분리 전과 전이마다 같음, 저장 형식이 프로세스 종료에도 안전.
- [x] **테스트**: `testDebugUnitTest` 1217개, `lintDebug` 통과.

### Phase 247: 네이버 MYBOX APK 미러 업로드 제거 (CI)
2026-12-27 사용자 요청: MYBOX 로 `.apk` 를 올리는 것은 쓰임이 없음(가족 기기는 OCI 서버의 앱 내 업데이트와 Play 내부 테스트로 받음).
- [x] **제거**: `deploy-android-apk.yml` 의 `Optional mirror to Naver MYBOX` 단계와 경로 필터, `scripts/upload_to_mybox.py`, `scripts/tests/test_upload_to_mybox.py`, 안드로이드 가이드의 `NAVER_MY_BOX`·`NAVER_MYBOX_FOLDER_ID`·`NAVER_MYBOX_FOLDER_NAME` 안내. Phase 5.2 의 기록은 이력으로 남김.
- 사용자 쪽에서 할 일(선택): GitHub 저장소 시크릿 `NAVER_MY_BOX`·`NAVER_MYBOX_FOLDER_ID`·`NAVER_MYBOX_FOLDER_NAME` 삭제, 네이버 개발자 센터의 해당 토큰 폐기, MYBOX 에 올라가 있는 APK 파일 삭제.
- [x] **테스트**: 스크립트 `pytest`, 워크플로 YAML 파싱. 앱·서버 코드 변경 없음.

### Phase 248: 장보기 바로 추가 칸을 목록 밖에 고정 (Android)
2026-12-31 사용자 요청: `장보기 품목 추가 쪽이 자꾸 내려가서 등록하기 불편하다`.
- [x] **제목 줄·바로 추가 칸·그 안내(이미 있어요·건너뜀·오류)를 목록 밖 위쪽에 고정**
  - 원인: 입력칸이 스크롤되는 목록의 한 칸이라, 위에 다른 칸(동기화 대기 배너, 큰 글씨의 `구매 완료 비우기` 줄)이 생기면 아래로 밀리고, 목록을 내리면 화면 밖으로 나갔음. 여러 개를 이어서 등록할 때마다 위로 올라가야 했음.
  - 결과: 입력칸은 항상 같은 자리에 보이고, 그 아래만 스크롤됨. 배너·다시 사기 칩·목록은 그대로 목록 안. 새 조작부는 없음(자리만 바뀜).
  - 달라진 점: 당겨서 새로고침은 목록 부분에서만 동작. 큰 글씨에서는 목록이 보이는 높이가 그만큼 줄어듦.
- [x] **테스트**: `testDebugUnitTest` 1217개(큰 글씨에서 아래 행을 화면에 올린 뒤 확인하도록 화면 테스트 1곳 수정), `lintDebug`. 실기기로는 확인 못 함.

### Phase 249: 실제로 없는 음식을 추천하지 않게 (서버·AI 워커, LangGraph)
2026-12-31 사용자 신고: `샤인머스켓 미나리 오리엔탈 무침`, `샤인머스켓 베이컨대파 크림치즈 김말이`, `사골 토마토 느타리 채소전골`처럼 실제로 없는 음식이 추천됨. 머지 전 재검토("한 가지를 고치면 안전")를 받고 지적 7건을 반영.
- 원인(코드에서 확인): 지시문이 임박 재료를 `최대한 활용해` 추천하라고만 하고 실제 요리여야 한다는 요구가 없었음. 과일도 `urgent` 로 표시돼 목록 맨 앞에 놓였고, 과일을 쓴 메뉴가 순위 점수와 `임박 재료 활용` 문구를 받았으며, 레시피 웹검색에도 그 이름으로 물었음.
- [x] **지시문(서버·워커 같은 문장, 공통 표로 고정)**: 실제로 있는 요리만 그 요리의 평범한 이름으로, 재료 이름을 세 개 이상 늘어놓은 제목·지어낸 퓨전 금지, 임박 재료는 어울리는 실제 요리가 있을 때만. 웹검색이 있으면 검색에서 확인된 요리 중에서 우선. 사용자가 직접 고른 재료는 예외.
- [x] **그대로 먹는 재료 구분(`ingredient_rules.json` 의 `eat_as_is`, 양쪽 표 동일)**: 과일·요거트·과자·음료·술 등은 목록 행에 `as_is` 로 표시(임박 표시 대신)하고 요리 재료 뒤로 보냄. 순위 점수·`임박 재료 활용` 문구·레시피 검색 이름에서 뺌. 재고에서 지우지 않고, 직접 고른 재료는 그대로. `배`/`배추`, `감`/`감자`, `사과`/`사과식초`, `포도주`/`포도주스` 등 헷갈리는 이름과 음료로 등록한 요리 재료(우유·육수·맛술·매실청·레몬즙·치킨스톡)는 표로 고정.
- [x] **제목 검사(`unreal_dish`)**: (1) 그대로 먹는 재료 이름 + 요리 말(무침·볶음·찌개·전골·말이 등) → `as_is`, 실제로 있는 것(과일샐러드·수박화채·맛탕·요거트 소스 등)은 허용 표. (2) 그 메뉴의 재료를 세 개 이상 늘어놓은 제목 → `ingredient_list`(기본 양념·소스류는 세지 않음).
  - 워커(LangGraph `policy_filter`): 걸러진 이유를 알려 주고 한 번 다시 생성. 다시 생성이 실패해도 보류한 메뉴로 끝냄.
  - 서버(최종 확인, fast 경로 포함): 걸러 낸 뒤 2개 미만이면 `ingredient_list` 메뉴를 2개까지 다시 넣음(과일을 넣은 메뉴는 다시 넣지 않음). 모두 걸러지면 최대 3개(없으면 1개)를 그대로 보여 줌 — 이 검사 때문에 추천이 비지 않음.
  - 신고된 6개 중 5개가 걸러짐. `순두부 느타리버섯 된장찌개`(재료 둘 + 된장찌개)는 통과 — 지시문에만 의존.
- [x] **테스트**: 공통 표 `server/tests/fixtures/phase249_cases.json`(분류 124건, 통과해야 하는 실제 음식 73개, 걸러야 하는 22개, 지시문 문장). 서버 SQLite 657·PostgreSQL 657(20개 추가)·clippy(1.101 포함), 워커 `pytest` 720개(24개 추가)·`ruff`. 재검토에서 실제 음식 327개·품목 이름 391개로 확인(흔한 음식의 잘못된 걸러짐 0).
- 한계: **실제 AI 호출로는 확인하지 못함**(이 환경에 키 없음) — 모델이 새 지시를 따르는지는 배포 후 사용으로 확인. 재료 둘로 지어낸 이름은 검사를 통과. 재료 셋을 적은 실제 음식(`베이컨 치즈 계란말이`)은 다른 메뉴가 2개 이상 남으면 빠짐. 워커는 걸러지는 일이 생기면 AI 호출이 한 번 늘어남(실행 기록의 `rejections.unreal_dish`·`generations` 로 확인).

### Phase 250: 실제 요리 목록에서 후보를 뽑아 그 안에서 고르게 (서버·AI 워커, LangGraph)
2026-12-31 Phase 249 는 지어낸 이름을 걸러 내지만 "실제 요리인지"는 여전히 모델 판단에 맡김. 구조를 바꿔, 모델이 이름을 짓는 대신 실제 요리 가운데서 고르게 함. 머지 전 재검토("세 가지를 고치면 안전")를 받고 지적 11건 반영.
- [x] **실제 요리 목록 `dish_catalog.json`(서버·워커 같은 파일, 381개)**: 흔한 가정식(국·찌개, 볶음, 조림, 구이, 전, 무침·나물, 밥·덮밥·죽, 면, 샐러드 등). 요리마다 꼭 있어야 하는 주재료(`main`, 첫 번째가 그 요리를 정하는 재료), 곁들이는 재료, 조리 시간, 태그(`매운`·`대표` 등), 비슷한 요리 묶음(`family`). 재료 이름의 다른 표기(`alternatives`: 쌀·햇반→밥, 목살·등심→돼지고기)와 잘못 이어지면 안 되는 이름(`not_match`: 떡갈비≠소갈비, 닭가슴살≠닭고기, 건새우≠새우, 파스타소스≠토마토).
- [x] **후보 뽑기(`dish_candidates`, 모델 호출 없음)** — 워커는 LangGraph 노드 `candidate_dishes`, 서버는 fast 경로에서 같은 함수(공통 표로 고정).
  - 주재료가 모두 냉장고에 있는 요리. 일반 모드는 주재료 하나만 없는 요리도 뒤 순위로(그 요리를 정하는 첫 주재료는 있어야 함). `냉장고 재료만`은 주재료가 다 있어야 함(밥도 등록돼 있어야 함 — 쌀·햇반 인정).
  - 임박 재료(그대로 먹는 재료 제외)·대표 요리에 가점, 직접 고른 재료를 쓰는 요리만(고른 재료가 있을 때), 최근 먹은 것은 뒤로, 조리 시간 제한·못 먹는 재료·`매운 것` 반영, 같은 주재료 2개·같은 종류 3개·같은 묶음 1개까지.
  - 상위 12개를 지시문에 `실제 요리 후보` 한 줄로(요리 이름과 재료 이름만, 사용자 글 없음, 약 300자) 넣고 "요청 조건과 냉장고 재료에 맞는 것을 우선 고르고, 맞는 후보가 부족하면 누구나 아는 실제 요리"라고 지시. 후보가 없으면 아무것도 넣지 않음.
- [x] **결과 쪽**: 목록에 있는 요리인지(`in_catalog` — 그 요리의 재료·수식어가 앞에 붙은 이름도 인정)로 (1) 임박 재료 활용이 같을 때 목록 요리를 앞에, (2) Phase 249 의 `재료 셋 나열` 표시를 풀어 줌(`참치 두부 김치찌개`). 목록에 없다고 버리지는 않음. 과일을 넣은 이름 표시는 풀지 않음. 실행 기록에 `catalog {candidates, in_catalog, off_catalog}`.
- [x] 신고된 냉장고(샤인머스켓 D-0, 미나리, 순두부, 느타리버섯, 베이컨, 크림치즈, 달걀 등)의 후보: 돼지고기김치찌개, 두부김치, 순두부찌개, 김치찜, 마파두부, 동그랑땡, 돼지고기두루치기, 미나리무침, 계란말이, 토마토달걀볶음, 계란국, 느타리버섯볶음 — 샤인머스켓·요거트·주스·크림치즈는 들어가지 않음(샤인머스켓을 빼도 결과가 같음을 테스트로 고정).
- [x] **테스트**: 공통 표 `server/tests/fixtures/phase250_cases.json`(후보 40건, `in_catalog` 44건, 재료 이름 연결 126건, 지시문 문장). 목록 점검(양쪽 파일 동일, 이름 중복 없음, 재료 이름 오타 없음, 모든 요리가 Phase 249 검사를 통과). 서버 SQLite 677·PostgreSQL 677(20개 추가)·clippy(1.101 포함), 워커 `pytest` 740개(20개 추가)·`ruff`.
- 한계: **실제 AI 호출로는 확인하지 못함** — 모델이 후보에서 고르는지는 배포 후 실행 기록(`catalog.in_catalog`/`off_catalog`)과 사용으로 확인. 목록은 직접 고른 것(레시피 사이트와 대조하지 않음). 목록 밖의 재료 둘짜리 지어낸 이름은 뒤 순위로 갈 뿐 버려지지 않음. `수육`(70분)이 고기 많은 냉장고에서 1위로 나오는 등 순위는 더 다듬을 여지.
- 다음 후보: 모델 결과가 모두 걸러졌을 때 목록의 후보로 메뉴를 직접 구성(레시피 검색 링크 + 가진 재료)하는 마지막 대체 경로.

### Phase 251: 지어낸 이름만 남으면 실제 요리 목록으로 대신 채우기, 후보 순위 다듬기 (서버·AI 워커)
2026-12-31 Phase 250 배포 후 재검토("급한 후속 없음")의 다듬을 점과, 남아 있던 마지막 경로 — 모델이 낸 메뉴가 모두 `unreal_dish` 로 걸러지면 그중 일부를 그대로 보여 주던 것. 머지 전 재검토("머지해도 안전")의 지적 7건 반영.
- [x] **마지막 대체(`catalog_fallback`)**: 걸러진 메뉴가 하나 이상 있고 걸러지지 않은 메뉴가 하나도 없을 때, 실제 요리 목록의 후보로 메뉴를 최대 2개 만들어 대신 보여 줌(서로 다른 종류 우선). 서버의 최종 확인 단계(fast·stub·워커 결과 재확인 모두)와 워커 그래프의 마지막 단계에 같은 규칙. 모델 호출 추가 없음.
  - 쓰는 것: 요리 이름·조리 시간(목록 값), 냉장고에서 실제로 맞은 품목(가진 재료), 만개의레시피 검색 링크, 고정 설명 문장. 지어내지 않는 것: 만드는 법, 재료 양(`적당량`), 가격, 부족한 재료.
  - 조건: 주재료가 모두 실제 냉장고 품목인 요리만(밥도 등록돼 있어야 함). 못 먹는 재료가 그 요리의 주재료·곁들이는 재료·이름 어디에든 걸리면 만들지 않음(곁들이는 재료가 냉장고에 없어도 — 연결되는 레시피가 그 재료를 쓸 수 있으므로). 매운 것 회피, 조리 시간, 직접 고른 재료 반영. `싫어요` 한 요리는 쓰지 않고, 최근 추천·만든 요리는 새 요리가 없을 때만.
  - 안내: `AI가 알맞은 요리를 찾지 못해, 냉장고 재료로 만들 수 있는 요리를 대신 골랐어요.`(안내 맨 앞에 둠). 이 메뉴의 한 줄 이유에는 `냉장고 재료만`을 붙이지 않음.
  - 걸러지지 않은 메뉴가 하나라도 있으면 동작하지 않음. 만들 수 있는 후보가 없으면 Phase 249 처럼 걸러진 메뉴 일부를 보여 줌. 모델이 메뉴를 하나도 내지 않았거나 다른 이유(못 먹는 재료·조리 시간)로 모두 빠진 경우는 대상이 아님.
  - 신고된 냉장고에서 모델이 지어낸 이름 셋만 냈을 때: `돼지고기김치찌개`(김치·돼지고기·두부·대파·양파), `두부김치`로 대체.
- [x] **후보 순위·이름 연결 다듬기**: 40분 넘는 요리에 시간 감점을 더함(고기 냉장고에서 수육 70분이 삼겹살구이·불고기·제육볶음 뒤로) — 재료를 다 가진 육개장 같은 요리가 후보에서 사라지지 않게 상한을 둠. `돈등심`≠소고기, `피넛버터`≠버터, `돼지감자`≠감자. 라면류·만두류는 하나씩만. `진라면 매운맛`·`안성탕면`·`너구리`→라면, `맛김치`→김치, `대하`→새우, `북어포`·`먹태`→황태. `매콤한 음식`도 매운 것 회피로 인식(`매운탕`은 요리 이름이라 제외).
- [x] **실제 요리의 설명형 이름 인정 넓힘(`in_catalog` 둘째 단계)**: 앞에 붙은 재료가 그 요리의 변형(이름이 그 요리로 끝나거나 같은 묶음)이 쓰는 재료면 목록 요리로 인정 — `김치 참치 계란 볶음밥`·`바지락 애호박 두부 된장국`. 지어낸 이름 68개(신고 6개 포함)는 하나도 통과하지 않음을 표로 고정(같은 종류의 요리가 쓰는 재료면 인정하는 느슨한 규칙은 22개가 통과해 채택하지 않음).
- [x] **테스트**: 공통 표 `server/tests/fixtures/phase251_cases.json`(대체 메뉴 29건, 후보 13건, `in_catalog` 107건 등). 서버 SQLite 707·PostgreSQL 707(30개 추가)·clippy(1.101 포함), 워커 `pytest` 772개(32개 추가)·`ruff`. 재검토에서 무작위 냉장고 450가지로 대체 메뉴의 규칙 위반 0건 확인.
- 한계: **실제 AI 호출로는 확인하지 못함.** 시간 감점 값은 표의 세 경우에 맞춘 것이라 여유가 1점씩. 실제 요리인데 재료 셋을 적은 이름만 나온 경우 일부(`베이컨 치즈 계란말이`)는 여전히 대체될 수 있음 — 실행 기록의 `unreal_dish.catalog_fallback` 빈도로 확인.

### Phase 253: 입력칸·주요 버튼이 밀리거나 가려지는 곳, 대신 채운 메뉴의 표시 (Android)
2026-12-31 장보기 입력칸 신고(Phase 248)와 같은 종류의 불편을 다른 화면에서 조사해 고침(여섯 번째 조사, 읽기 전용). 서버 변경 없음.
- [x] **장보기: 방금 추가한 품목이 보이게** — Phase 248 에서 입력칸을 목록 밖에 고정한 뒤로, 새 품목(맨 위에 들어감)이 목록을 조금이라도 내린 상태에서는 보이는 범위 위에 추가될 수 있었음. 내가 한 추가(바로 추가·여러 개 추가의 각 단계·상세 입력의 새 품목·다시 사기 칩)가 끝나면 목록을 맨 위로. 다른 가족의 추가나 새로고침에는 움직이지 않음.
  - 키보드가 떠 있어도 마지막 줄까지 올려 볼 수 있게(`imePadding`), 입력칸 아래 안내는 2줄까지, 큰 글씨에서는 안내문을 `살 것 입력`으로.
- [x] **저장 버튼에 닿지 못하던 창**: 장보기 품목 수정·프로필·지역 창은 내용이 스크롤되고 저장 버튼은 아래에 고정. 초대·의견 창은 전체가 스크롤.
- [x] **오늘 메뉴: 추천이 끝나면 결과가 있는 곳으로 스크롤**(탭에 다시 들어올 때는 움직이지 않음).
- [x] **대신 채운 메뉴(Phase 251·252)의 표시**: 서버와 같은 세 가지 확인(`MenuCatalogFallback.isFallback`). `장보기 불필요`와 `추가 장보기 없이 지금 바로 만들 수 있어요` 대신 `양념과 부재료는 레시피에서 확인해 주세요`. 레시피 링크를 설명 바로 아래 큰 버튼 `만개의레시피에서 레시피 찾기`로(검색 링크는 모든 메뉴에서 `…에서 레시피 찾기`). 재료 칩에 `적당량`은 표시하지 않음. 화면 시안: Stitch `70689fe60c1f430480504a010aee39f4`.
- [x] **냉장고: 고른 위치·검색어·필터가 탭을 오가거나 화면을 돌려도 유지**(가구가 바뀌면 초기화, 알림으로 연 `임박` 필터가 우선).
- [x] **불러오기 전에 `비어 있어요`가 뜨던 것**: 첫 읽기 전에는 `불러오는 중이에요…`(냉장고·장보기).
- [x] **스낵바가 키보드에 가려지던 것**: 키보드 위로.
- [x] **테스트**: `testDebugUnitTest` 1252개(35개 추가 — 화면 테스트는 글자 크기 1배·2배), `lintDebug`. 스크롤 호출을 지우면 실패함을 확인.
- 실기기 확인 필요: 스낵바·목록과 키보드 사이 간격, 큰 글씨에서 키보드가 뜬 창의 저장 버튼. 남음: 냉장고 화면의 검색·위치 칩을 위에 고정, 등록 화면의 품목명 칸 위치와 `계속 입력` 뒤 초점, 조건 창·수정 창의 주요 버튼 고정.

### Phase 252: 메뉴가 하나도 남지 않을 때도 실제 요리 목록으로 채우기, 실행 기록 요약 보기 (서버·AI 워커·운영)
2026-12-31 Phase 251 의 대체는 "모델이 낸 메뉴가 모두 지어낸 이름일 때"만 동작. 메뉴가 하나도 남지 않는 다른 경우(모델이 빈 결과를 냄, 못 먹는 재료·조리 시간·`냉장고 재료만` 검증으로 모두 빠짐)는 여전히 `NO_MENU_FOUND`·`NO_FRIDGE_ONLY_MENU_FOUND` 오류였음. 머지 전 재검토("머지해도 안전").
- [x] **빈 결과에도 목록 대체**: 최종 메뉴가 비면 같은 만들기 규칙(주재료가 모두 냉장고에 있음, 못 먹는 재료·매운 것·조리 시간·직접 고른 재료·싫어요 반영)으로 최대 2개를 만들고 같은 안내를 붙임. 만들 수 있는 것이 없으면 원래 오류 그대로. 서버의 모든 경로(fast·stub·워커 결과 재확인·워커의 `NO_FRIDGE_ONLY_MENU_FOUND` 422)와 워커 그래프 마지막 단계.
  - 다른 오류는 대상이 아님(AI 미설정·인증 오류·한도 소진·시간 초과·업체 오류는 원래 코드 그대로 — 테스트로 고정). 워커가 0개를 내면 일반 요청은 지금처럼 fast 로 먼저 넘어가고, fast 도 비면 대체.
  - 대체 결과는 성공으로 저장되고 하루 추천 횟수에 들어감(모든 경로에서 모델·워커 실행이 먼저 있었음). 지금까지 오류로 끝나 횟수가 들지 않던 `냉장고 재료만` 실패가 이제는 메뉴를 받고 횟수 하나를 씀.
  - 실행 기록: 서버 `catalog_fallback {menus, reason: all_unreal|no_menu}`, 워커 `fallback.catalog_fallback_reason`.
  - 검토만 하고 넣지 않음: AI 를 아예 쓸 수 없을 때(한도 소진·미설정)의 대체 — 한도 소진은 추천 기록을 만들기 전에 판단되고, 모델을 부르지 않은 결과가 하루 횟수를 쓰게 되며, 장애가 실패로 드러나지 않게 됨.
- [x] **`scripts/fetch_menu_traces.py`**: Phase 245–252 의 기록 항목 표시(목록 요리 수 `cat 2/3`, `FALLBACK(no_menu)`, `unreal -2+1`, 다시 생성 `gen 2`, 가격 검색 건너뜀)와 `--summary`(상태·경로·평균 시간, 목록 대체 횟수와 이유, 목록 요리 비율, 지어낸 이름으로 뺀 횟수, 다시 생성 횟수) — 모델이 후보에서 고르는지를 운영에서 수치로 판단.
- [x] **테스트**: 서버 SQLite 728·PostgreSQL 728(21개 추가)·clippy(1.101 포함), 워커 `pytest` 800개(28개 추가)·`ruff`, 스크립트 `pytest` 135개(8개 추가). 실제 AI 호출로는 확인 못 함.

### Phase 254: 냉장고 화면의 검색·위치 칩 고정, 이어서 등록하기, 주요 버튼 고정 (Android)
2026-12-31 여섯 번째 조사의 남은 항목(Phase 253 에서 미룬 것). 서버 변경 없음. 새 조작부 없음(자리만 바뀜).
- [x] **냉장고 화면: 제목·검색 줄과 위치 칩(전체·냉장·냉동·실온)을 목록 밖 위쪽에 고정** — 목록의 한 칸이라 내리면 사라졌고, 그 사이에 동기화 안내가 끼면 칩과 목록이 아래로 밀렸음. 고정 높이는 화면(640dp)의 약 19%(큰 글씨 21%). 동기화 안내는 목록 안에 남아 칩을 밀지 않음. 위치별 머리글은 고정 영역 바로 아래에 붙음. 당겨서 새로고침은 목록에서. 키보드가 떠 있어도 마지막 줄까지 스크롤.
  - 목록 맨 앞에 고정 기준 칸을 두어, 맨 위에 있을 때 새 안내·새 구역이 보이는 범위 위로 들어가지 않게 함.
- [x] **검색**: 돋보기를 누르면 바로 입력할 수 있게 초점을 줌(화면 회전·탭 복귀로 되살아난 검색에는 주지 않음). 뒤로 가기로 검색을 닫음.
- [x] **등록: `등록한 뒤 계속 입력` 뒤 품목명 칸으로** — 지금까지는 맨 위(AI·사진 영역)로 올라가 매번 내려서 눌러야 했음. 계속 입력일 때만 품목명 칸으로 스크롤하고 초점을 줌. 처음 들어올 때의 순서·초점은 그대로.
- [x] **긴 창의 주요 버튼 고정**: 오늘 메뉴 조건 창의 `메뉴 추천받기`, 품목 수정 창의 저장 버튼(오류 문구 포함)을 스크롤 영역 아래에 고정. `잘못 등록했어요 · 삭제`는 스크롤 안에 그대로.
- [x] **Phase 253 후속**: 앱이 강제 종료됐다 되살아날 때 고른 위치·분류 필터가 지워지던 것(위치 목록을 읽기 전에 "없는 위치"로 판단) — 위치를 한 번 읽은 뒤에 판단. 추천 결과로 스크롤 대기가 남아 있던 경우는 5초 뒤나 다른 추천을 고르면 해제.
- [x] **테스트**: `testDebugUnitTest` 1287개(35개 추가 — 화면 테스트는 글자 크기 1배·2배), `lintDebug`. 기존 화면 테스트는 "첫 스크롤 영역 = 목록" 가정과 버튼으로 스크롤하는 호출만 바뀐 구조에 맞게 고침(기대 결과는 그대로).
- 실기기 확인 필요: 돋보기·계속 입력 뒤 키보드가 실제로 뜨는지, 키보드가 뜬 상태의 목록 높이와 하단 여백, 뒤로 가기 순서(키보드 → 검색 닫기), 작은 화면·큰 글씨에서 버튼이 고정된 창의 높이.

### Phase 255: Phase 253·254 배포 후 재검토의 후속 (Android)
2027-01-01 테스트만 통과하고 올린 화면 구조 변경 두 묶음의 재검토(읽기 전용, "급하지 않은 후속 필요"). 서버 변경 없음.
- [x] **냉장고: 필터·검색이 바뀌면 목록을 맨 위로** — Phase 254 에서 검색·위치 칩을 고정한 뒤로, 목록을 내린 상태에서 위치를 바꾸거나 검색하면 결과의 중간부터 보였음(앞쪽 결과가 화면 위에 숨음). 위치·하위 포함·분류·임박 필터·정렬·검색어가 실제로 바뀔 때만 맨 위로. 탭 복귀·회전은 보던 위치 유지, 알림으로 연 `임박`은 맨 위에서.
- [x] **장보기: 내가 추가한 뒤 목록이 갑자기 맨 위로 튀던 경우** — Phase 253 의 "추가 후 몇 초 동안 새 줄이 보이면 맨 위로"가, 체크를 푼 품목·다른 가족의 추가에도 반응했고 여러 개 추가 중에는 목록을 내려 볼 수 없었음. 사용자가 목록을 끌거나 줄을 누르면 바로 멈춤, 목록 전체에 없던 품목만 셈, 여러 개 추가는 첫 성공에만 무조건.
- [x] **낮은 화면(가로 등)에서는 고정하지 않음**: 화면 높이 480dp(큰 글씨 560dp) 미만이면 냉장고·장보기의 고정 영역을 예전처럼 목록의 첫 칸으로(`PinnedHeaderPolicy`). 방향은 고정하지 않음.
- [x] **등록: 탭에 돌아왔을 때 키보드가 갑자기 뜨던 경우** — `계속 입력` 등록 직후 다른 탭에 갔다 오면 그 순간 품목명 칸으로 이동·초점. 화면을 보고 있는 동안 등록이 끝났을 때만.
- [x] **냉장고 필터: 강제 종료 뒤 되살아날 때 유지**(가구 번호가 아직 없는 첫 화면에서 지워지지 않게, 다른 가구로 바뀌면 초기화).
- 넣지 않음: `windowSoftInputMode="adjustResize"`(Android 8–10 에서 키보드 높이를 알 수 있게 함) — 로그인 화면을 포함한 모든 화면의 키보드 동작이 바뀌는데 기기에서 확인할 수 없어 보류. 그 버전들에서는 지금처럼 목록 끝 줄이 키보드에 가려질 수 있음(Phase 253 이전과 같음).
- [x] **테스트**: `testDebugUnitTest` 1335개(48개 추가 — 화면 테스트는 글자 크기 1배·2배, 낮은 화면 포함), `lintDebug`. 실기기 확인 필요: 가로·분할 화면, 손가락으로 끄는 동안의 여러 개 추가.

### Phase 256: AI 메뉴 추천 지시문 다시 짜기 (서버·AI 워커)
2027-01-01 Phase 223–252 에서 규칙 줄을 계속 덧붙였지만 조립된 지시문을 처음부터 끝까지 읽은 적이 없었음. 실제 요청과 같은 냉장고(53개)로 지시문 전체를 출력해 점검(읽기 전용)하고, 그 결과로 다시 짬. 머지 전 재검토("머지해도 안전")의 지적 7건 반영. 실제 AI 호출은 할 수 없어, 수정 전후 지시문 전체를 출력해 비교·재검토하는 것이 검증.
- 점검에서 확인된 것: (1) "우선 고르라"는 풀이 둘(실제 요리 후보, 웹검색 요리)이고 우선순위가 없었으며 검색 질의가 재료 15개를 나열했음. 워커에서는 검색 글이 지시문 맨 끝. (2) 후보 규칙이 규칙 6–7번째 줄에 묻혀 있고 "후보가 부족하면 다른 요리" 예외가 항상 붙음. (3) 임박 재료 신호 여섯 군데. (4) 금지하려는 것을 이름으로 부름 — `샤인머스켓`이 규칙 문장에만 등장(53개 냉장고에서는 그대로 먹는 재료 행이 30행 상한에 잘림), 다시 생성 때 지어낸 제목을 다시 보여 줌. (5) 후보는 60행에서 뽑고 지시문 재고는 30행이라 후보의 주재료가 지시문에 없을 수 있음, 못 먹는 재료가 재고에 그대로 실림. (6) 직접 고른 재료 규칙이 "조합한 초간단 가정식"을 요구. (7) 낡은 줄(`web_search로…`), 같은 내용 반복, 서버·워커 문구 차이.
- [x] **구역 순서(서버·워커 같게)**: 지역 → 요청 조건 → 재고 → 웹검색 참고(표시 안) → **실제 요리 후보** → 할 일 문장 → 규칙 → 자료 지시 무시 문구(규칙의 진짜 마지막 줄) → (워커) 다시 생성 안내.
  - 할 일 문장: `위 '실제 요리 후보'에서 2~3개를 골라 오늘의 메뉴로 추천하세요. 제목(title)은 후보에 적힌 이름 그대로 씁니다. 조건에 맞는 후보가 부족하면 아래 규칙대로 보충합니다.` 후보 밖 보충은 조건에 맞는 후보가 2개보다 적을 때만.
- [x] **웹검색을 후보 기준으로**: 후보가 3개 이상이면 질의가 `다음 한국 가정식의 실제 한국어 레시피 URL…: {후보 앞 5개}. 목록에 없는 요리는 추가하지 마세요.` 검색 글 머리말은 "후보 요리 중 일부의 링크, 메뉴는 후보에서 고르고 URL 만 가져오기". 후보가 3개 미만이면 예전 질의와 예전 머리말.
- [x] **규칙 정리**: 임박 재료는 한 문장(`참고용… 쓰지 않아도 괜찮습니다`), `임박 재료 우선`을 끄면 그 줄과 표시를 뺌. 그대로 먹는 재료 규칙·범례는 그런 행이 재고에 있을 때만, 예시 이름 없이. 요리 이름 예시 삭제. 직접 고른 재료·스타일·조리 시간·인분은 각각 한 줄. `냉장고 재료만`은 한 줄로(기본 양념 16개를 워커 시스템 문구와 통일). URL 규칙 하나(`웹검색 참고 글에 실제로 나온 URL만, 없으면 null` — 시스템 문구도 같은 기준). 요청 조건 JSON 은 인분·조리 시간·못 먹는 재료만.
- [x] **다시 생성 안내(워커)**: 지어낸 제목을 다시 적지 않고 개수와 남은 후보만(`실제 요리 이름이 아닌 메뉴 2개를 뺐어요. 남은 후보에서 고르세요: …`). 방금 거절된 후보·최근 먹은 것은 남은 후보에서 뺌.
- [x] **결정적 보정**: 제목 표기 맞춤(`돼지고기 김치찌개` → `돼지고기김치찌개`, 공백만 다른 경우), 후보의 주재료 행은 30행 상한을 넘어도 재고에 포함(최대 12행), 못 먹는 재료에 걸리는 행은 지시문 재고에서 제외(검증은 전체 재고로). fast 경로는 빈 레시피 링크를 항상 검색 링크로 채움.
- [x] 보안 장치 유지(테스트로 고정): 자료 지시 무시 문구는 모든 시스템 문구의 마지막 문장이자 규칙의 마지막 줄, 검색 글은 표시 안에만, 표시 밖 글 전체에 표시 괄호 제거.
- [x] **테스트**: 공통 표 `server/tests/fixtures/phase256_cases.json`(규칙 조합 104건 이상, fast 지시문 전문 30건, 질의·표기 맞춤·재고 사례). 서버 SQLite 747·PostgreSQL 747(19개 추가)·clippy(1.101 포함), 워커 `pytest` 827개(27개 추가)·`ruff`. 지시문 길이는 세 상황 모두 줄어듦(표준 등급 5,225자 → 4,655자).
- 한계: **실제 AI 호출로는 확인하지 못함.** 검색 없이 만든 메뉴에는 유튜브 링크가 붙지 않음(레시피 링크는 검색 링크로 채움).
- 다음 후보: 출력 형식에 후보 중 하나를 고르는 칸(`catalog_title`, enum)을 넣어 제목을 형식으로 묶기, 서버가 덮어쓰는 칸(`used_expiring_items` 등)을 모델 출력 형식에서 빼기.

### Phase 257: 출력 형식으로 후보 선택을 묶기, 서버가 정하는 칸 제거, 지역 표시에서 좌표 제거 (서버·AI 워커)
2027-01-01 Phase 256 까지는 "후보에서 고르라"를 말로 지시. 이번에는 모델의 구조화 출력 형식에 선택 칸을 넣음. 머지 전 재검토에서 **개인정보 문제**가 발견돼 함께 고침.
- [x] **`catalog_title` 선택 칸**: 지시문에 보인 후보가 3개 이상이면, 요청마다 출력 형식의 메뉴 첫 칸으로 `catalog_title`(`enum` = 후보 제목들 + `후보에 없음`)을 넣음. 검증 단계에서 고른 후보가 있으면 `title` 을 그 이름으로 덮어씀. `후보에 없음`·모르는 값·빈 값이면 모델의 제목 그대로 기존 검사(지어낸 이름·목록 대체)로. 이 칸은 저장·응답·워커→서버 전달에 남지 않음.
  - 적용: 서버 fast 경로(OpenAI·Gemini, 합성·수리), 워커 lite·standard 등급(OpenAI·Gemini). 워커 deep 등급은 형식을 요청마다 바꿀 수 없는 구조라 제외(나머지 검사는 그대로).
  - 고른 후보 인정 조건: 그 후보의 주재료 중 하나가 그 메뉴의 가진·부족 재료 이름과 맞아야 함(제목만 후보이고 재료는 다른 요리인 경우 방지). 같은 후보를 두 번 고르면 제목이 다른 둘째는 `후보에 없음`으로 취급, 같으면 버림.
- [x] **안전장치(실제 업체 호출로 확인할 수 없어서)**: 끄는 설정 `AI_CATALOG_CHOICE_ENABLED`(기본 켬, 끄면 Phase 256 과 같음). 업체가 요청을 거부(HTTP 400·422)하면 같은 모델로 기본 형식·규칙 줄 없는 지시문으로 한 번 다시 보내고 그 요청의 나머지 호출도 기본 형식으로. 기본 형식이 통하면 그 업체에는 30분 동안 새 형식을 보내지 않음. 새 형식 호출이 시간 초과되면 그 요청의 나머지는 기본 형식. 실행 기록에 `catalog.schema_fallback`, `catalog.picked`·`not_in_list`.
- [x] **서버가 정하는 칸을 모델 출력 형식에서 제거**: `used_expiring_items`(임박 재료를 쓰라는 압력이 됨), `resolved_region`, `fridge_only`, `selected_item_ids`, `selected_item_names`. 모두 검증 단계에서 서버가 정함(예전 값이 와도 읽고 덮어씀).
- [x] **개인정보 — 지역 표시에서 좌표 제거**: 앱이 좌표를 보내면 지역 표시가 `{지역} (GPS 위도, 경도)` 형태였고, 이 값이 워커 경로·stub·처리 중 자리표시 결과에 **이전부터** 그대로 저장돼 추천 결과·응답·가구 활동 기록에 들어갔음(같은 가구 구성원에게 보임). fast 경로는 모델이 좌표 없는 이름을 돌려줘 해당 없었으나 이번 변경으로 같은 문제가 될 뻔함. 모든 경로에서 결과·응답·활동 기록·워커 요청에 좌표 없는 지역 이름만 쓰도록 고침(좌표만 있으면 `대한민국`). 예전 기록은 응답을 만들 때 좌표를 떼어 돌려줌.
  - 남음: 예전 `result_json`·활동 기록 행에는 좌표 글자가 DB 에 남아 있음(응답에서는 떼어 냄). `request_context_json` 은 요청 원문(좌표 포함)을 DB 에만 보관(응답에 없음). 정리 여부는 운영자 결정.
- [x] **테스트**: 공통 표 `server/tests/fixtures/phase257_cases.json`(요청별 형식 전문, 선택 적용 15건, 지시문 30건). 서버 SQLite 790·PostgreSQL 790(43개 추가)·clippy(1.101 포함), 워커 `pytest` 889개(62개 추가)·`ruff`. 좌표가 결과·응답·활동 기록·실행 기록·지시문·워커 요청 어디에도 없음을 세 경로 × 세 위치 경우로 확인.
- 한계: **OpenAI·Gemini 가 새 형식을 받아들이는지 실제 호출로 확인하지 못함**(형식 규칙 점검으로는 위반 없음). 거부되면 안전장치로 Phase 256 동작. 요청마다 형식이 달라 OpenAI 의 첫 처리가 느려질 수 있음 — 배포 후 실행 기록의 시간과 `schema_fallback` 확인.

### Phase 258: 좌표를 저장하지 않기, 예전 기록 정리 도구 (서버)
2027-01-01 Phase 257 에서 확인된 위치 정보 문제의 남은 부분. 마이그레이션 없음.
- [x] **추천 요청 원문에도 좌표를 저장하지 않음**: `menu_recommendations.request_context_json` 이 요청 원문(위도·경도 포함)을 보관했음(응답에는 없음). 저장된 원문을 읽는 곳은 응답용 조건(인분·조리 시간 등)과 업체 선호 값뿐이고, 작업은 메모리의 요청으로 실행되며 DB 에서 다시 읽어 이어 하지 않음. 저장할 때 위도·경도를 `null` 로(키와 순서는 그대로). 앱은 지금처럼 좌표를 보내도 됨 — 지역 이름을 정하는 데만 메모리에서 쓰임.
- [x] **예전 기록 정리 명령 `fridge-server scrub-location-data [--apply]`** — 자동으로 실행되지 않음. 운영자가 결정해 실행.
  - 기본은 미리보기(몇 행이 바뀔지와 좌표 숫자를 `#` 로 가린 예시만 출력, 아무것도 바꾸지 않음). `--apply` 를 붙여야 고침. 다시 실행하면 0건.
  - 대상: 추천 결과의 지역 표시와 그 안의 매장 이름 등에 든 좌표 표시(코드가 만들던 두 가지 꼴만 정확히), 추천 활동 기록의 같은 표시, 요청 원문의 위도·경도. 처리 중인 추천은 건너뜀. JSON 을 읽지 못하는 행은 건드리지 않고 셈.
  - 안전: 200행씩 짧은 트랜잭션, 읽은 값이 그대로일 때만 쓰기(그사이 바뀐 행은 건너뜀), 쓰기 전 다시 읽어 확인, 출력에 좌표 원문 없음.
- [x] **테스트**: 서버 SQLite 800·PostgreSQL 800(10개 추가)·clippy(1.101 포함). 좌표를 보낸 요청 뒤 추천 행의 모든 칸과 활동 기록에 좌표 숫자·`GPS` 가 없음, 작업과 시작 시 복구는 그대로. 정리 명령은 미리보기가 아무것도 바꾸지 않음·적용이 정확히 대상만 고침·다시 실행 0건·그사이 바뀐 행 건너뜀을 확인.
- 운영 실행(운영자): 미리보기 `docker compose -f server/compose.prod.yml exec -T api /app/fridge-server scrub-location-data` → 백업 `BACKUP_TAG=_prescrub bash scripts/backup_db.sh` → 같은 명령 끝에 `--apply`.

### Phase 259: 개인정보 점검 후속 — 위치 수집 중단, 사진 부가 정보, 로그아웃 뒤 남는 것 (Android·서버)
2027-01-01 좌표 저장 문제(Phase 257·258)가 이전 점검들에서 걸러지지 않아, 같은 종류(필요 없이 수집·저장·전송되는 개인정보)를 전체 점검(읽기 전용). 서버에 같은 규모의 유출은 더 없었고, 아래가 남아 있었음.
- [x] **앱의 위치 수집 제거 (Android)**: 오늘 메뉴 조건 창의 `현재 GPS` 칩을 켜면 추천 요청마다 좌표를 보냈는데, 서버는 이제 그 값을 쓰지 않음(받자마자 버림) — 효과 없이 위치만 보내는 상태. 칩·위치 읽기·요청의 위도·경도 칸·`ACCESS_COARSE_LOCATION` 권한을 모두 제거. 지역은 지금처럼 `주변 마트 기준 동네` 입력과 가구의 동네 설정으로.
- [x] **`사진 찍고 AI에 보내기`가 원본 사진을 넘기던 것 (Android)**: 4MB 이하 JPEG 은 가공 없이 복사해 고른 앱에 넘겨, 카메라가 넣은 촬영 위치·기기 모델·시각(EXIF)이 함께 나갈 수 있었음. 항상 다시 인코딩(방향은 픽셀에 반영, 긴 변 2560px·품질 90)해 부가 정보를 뺌(테스트로 고정). 다른 사진 경로는 확인 결과 원본을 보내지 않음(품목 사진은 항상 WebP 로 다시 인코딩).
- [x] **로그아웃 뒤 기기에 남던 것 (Android)**: 사진 임시 폴더 3곳(`ai_share`·`camera_photos`·`edit_sheet_photos`)을 로그아웃·세션 만료 때, 가구별로 기억한 추천 조건(직접 쓴 스타일 포함)을 로그아웃 때 지움. 화면이 닫혀도 끝까지 하도록 취소 불가 구간에서.
- [x] **메모가 AI 에 전달된다는 안내 (Android)**: 등록 화면·수정 창의 메모 칸 아래 `메모는 AI 메뉴 추천에 함께 전달돼요.`, 조건 창에 `냉장고 재료 이름·수량·유통기한과 메모가 AI 추천에 쓰여요.`
- [x] **테스트(Android)**: `testDebugUnitTest` 1351개(16개 추가 — 요청 JSON 에 좌표 없음, 매니페스트에 위치 권한 없음, 공유 사본에 EXIF 없음, 로그아웃 정리), `lintDebug`.
- 서버 쪽(구버전 앱이 보내는 좌표 버리기, 구성원 목록의 이메일 칸 제거, 부가 정보가 든 사진 거부, 외부로 나가는 동네 이름 줄이기)은 이어서 반영.
- 운영자 확인: Play Console 의 데이터 보안 항목에서 위치 수집 표시를 빼야 함. 실기기 확인: 업데이트 뒤 시스템 설정에 위치 권한이 없는지, 공유한 사진의 글자가 읽히는지.

### Phase 260: 개인정보 점검 후속 — 서버 (좌표 버리기, 이메일 칸, 사진 부가 정보, 외부로 나가는 동네 이름)
2027-01-01 Phase 259 의 서버 쪽. 마이그레이션 없음.
- [x] **구버전 앱이 보내는 좌표를 읽지 않음**: 추천 요청의 `latitude`·`longitude` 는 어떤 값이 와도 받아들이되(구버전 앱이 422 를 받지 않게) 읽지 않고, 요청 원문은 해석 직후 버림. 지역 표시는 직접 입력한 동네 → 가구의 동네 → `대한민국`. 좌표 꼴을 알아보는 코드는 예전 기록을 읽을 때와 정리 명령(Phase 258)용으로만 남김.
- [x] **구성원 목록에서 `email` 제거**: 사실상 항상 비어 있었지만 다른 구성원에게 내려가던 칸. 앱은 이 칸을 쓰지 않음(없어도 됨). 다른 사용자의 아이디(username)는 어떤 응답에도 없음을 확인.
- [x] **부가 정보가 든 사진 거부**: 업로드된 WebP 의 조각을 끝까지 걸어 `EXIF`·`XMP ` 조각이 있으면 400 `INVALID_MEDIA_FORMAT` "사진에 들어 있는 부가 정보(촬영 위치 등)를 지운 뒤 다시 올려 주세요." 공식 앱은 항상 다시 인코딩해 올리므로 해당 없음(앱이 만든 사진에 그런 조각이 없음을 Android 테스트로 확인). 조각이 하나도 없는 파일은 이제 거부.
- [x] **외부로 나가는 동네 이름 줄이기**: 동네 칸에 상세 주소를 적으면 그 글이 가격 조회 서비스·웹 검색·AI 지시문·워커에 그대로 나갔음. 밖으로 보낼 때는 숫자가 든 낱말을 빼고 앞의 3낱말만(`경기도 고양시 일산서구 탄현동 123-4 201호` → `경기도 고양시 일산서구`). 저장값과 앱에 보이는 표시는 그대로.
- [x] **테스트**: 서버 SQLite 811·PostgreSQL 811(11개 추가)·clippy(1.101 포함), 워커 `pytest` 889개(변경 없음), Android 1352개(1개 추가).
- 구현하지 않고 설계만 정리(운영 데이터 삭제·새 기능이라 운영자 결정):
  - **빈 가구**: 마지막 구성원이 나가면 초대 코드만 지워지고 가구의 품목·메모·사진·추천 기록은 계속 남음(다시 들어갈 방법도 없음). 정리하려면 `households.emptied_at` 칸(마이그레이션)과 N일 뒤 지우는 주기 작업, 실수로 나간 경우를 위한 복구 수단이 필요.
  - **계정 삭제**: 운영자 명령만 있고(기록을 다른 사용자에게 넘김) 앱에서 스스로 지우는 기능이 없음. Play 정책상 계정이 있는 앱은 앱 안·웹의 삭제 경로가 필요. 비밀번호 재확인, 가구별 처리 규칙, 탈퇴한 사용자 표시(마이그레이션), 유예 기간이 필요.

### Phase 261: 동네 기능 제거 (Android)
2027-01-01 사용자 요청("동네 기능 없애"). 앱에서 동네와 관련된 입력·설정·표시를 모두 없앰. 서버 쪽은 이어서.
- [x] **설정의 `동네 · 단골 마트` 항목과 창 제거**: 동네와 단골 마트가 한 창·한 API(`location-settings`)였으므로 함께 없앰. 앱은 이 API 를 더 부르지 않음.
- [x] **오늘 메뉴 조건 창의 `주변 마트 기준 동네` 입력 제거**: 요청에 `region_override` 를 넣지 않음. `고급 설정`에는 `AI 엔진 선택`만 남음. 예전에 저장된 화면 상태의 동네 값은 읽을 때 무시.
- [x] **지역 표시 제거**: 추천 머리말 `○○님이 받은 추천 · {지역}` 에서 지역을 뺌(닉네임도 냉장고 전용도 아니면 줄 자체를 그리지 않음). 지역을 보여 주던 곳은 이 한 곳뿐이었음.
- [x] **문구**: 가격 묶음 이름 `주변 마트 · 편의점` → `마트 · 편의점`.
- [x] 서버가 아직 보내는 값(`region_name`, `preferred_marts`, `resolved_region`)은 없어도 되게 읽기만 하고 화면에서 쓰지 않음.
- [x] **테스트**: `testDebugUnitTest` 1360개(8개 순증 — 요청 JSON 에 지역 없음, 설정 화면·조건 창에 `동네` 글자 없음, 응답에 지역이 와도 머리말에 나오지 않음), `lintDebug`.

### Phase 262: 동네 기능 제거 (서버·AI 워커)
2027-01-01 Phase 261 의 서버 쪽. 마이그레이션 없음, 저장된 값은 건드리지 않음.
- [x] **AI 경로가 동네·단골 마트를 읽지 않음**: 가구의 `region_name`·`preferred_marts` 를 읽지 않고, 요청의 `region_override` 는 좌표처럼 어떤 값이 와도 받아들이되 읽지 않음(구버전 앱이 422 를 받지 않게).
- [x] **밖으로 나가는 것에서 제거**: 지시문 머리말의 `기준 지역:`·`선호 마트/쇼핑몰:`·`주변 마트 조회 참고:` 줄, 가격 검색 질의의 지역, 워커 요청의 지역(상수·`null`). 동네 기준 주변 마트 조회(`search_places "<지역> 마트"`)와 서버의 해당 MCP 클라이언트를 없앰.
- [x] **가격 추정은 유지(지역 없이)**: 편의점 상품 조회는 상품 이름만 보내고, 가격 검색은 일반 시세 질의. `nearby_mart_options`·`estimated_missing_cost_nearby_krw` 는 이름만 그대로이고 내용은 일반 마트·편의점 가격(새 앱의 `마트 · 편의점` 묶음). 지시문에서 "주변"을 빼고 워커의 가격 조사 지시문에 "특정 지역·지점·거리는 적지 마세요" 추가.
- [x] **`resolved_region` 은 상수 `대한민국`**: 결과·응답·활동 기록·처리 중 자리표시. 구버전 앱은 이 칸이 필수이고 머리말에 `· {값}` 으로 그리므로 빈 값·생략 대신 상수(동네를 설정하지 않은 가구가 보던 값). 예전 기록도 읽을 때 상수로 돌려줌(저장된 행은 그대로).
- [x] **구버전 앱용 `location-settings` API 는 그대로 저장만**(쓰는 곳 없음). 성공만 돌려주고 저장하지 않으면 구버전 설정 창에서 방금 쓴 값이 사라져 고장처럼 보이므로.
- [x] **섞인 배포**: 새 서버→옛 워커(상수 지역, `null`), 옛 서버→새 워커(지역·마트 값을 받아도 무시) 양쪽 확인.
- [x] **테스트**: 공통 표 `phase256`·`phase257` 다시 생성(지역 관련 줄만 바뀐 것을 확인). 서버 SQLite 804·PostgreSQL 804, 워커 `pytest` 892개. 가구에 동네·단골 마트가 있고 요청에 동네·좌표가 있어도 지시문·검색 질의·워커 요청·결과·응답·활동 기록·실행 기록에 위치 글자가 없음을 세 경로로 확인.
- 남음: 예전 추천 기록의 매장 이름 안에 지역 글자가 있을 수 있음(읽을 때 그대로). 구버전 앱은 가격 묶음을 여전히 `주변 마트 · 편의점` 이라 부름.

### Phase 263: 가격 정보 제거 (Android)
2027-01-01 사용자 결정("전부 지우도록") — 동네 기능에 이어 AI 추천의 가격 정보도 없앰. 서버 쪽은 이어서.
- [x] **추천 카드의 가격 제거**: 부족 재료 줄의 최저가 표시와 펼침(`마트 · 편의점`·`인터넷 쇼핑` 묶음, 매장·상품·거리·링크), `부족 재료 예상 약 N원` 줄. 부족 재료 줄은 체크 + `이름 · 필요량`만. `장보기에 추가`는 그대로.
- [x] **장보기 메모에서 가격 제거**: `된장찌개용 · 200g · 이마트 1,980원` → `된장찌개용 · 200g`.
- [x] **문구**: 처리 중 조건 표시 `냉장고 재료 전용 · 가격 비교 생략` → `냉장고 재료 전용`.
- [x] 서버가 아직 보낼 수 있는 가격 칸은 어떤 꼴이 와도 읽히게만 두고(없어도 됨) 쓰지 않음.
- [x] **테스트**: `testDebugUnitTest` 1364개(가격이 든 응답·빈 응답·칸이 없는 응답이 같은 화면을 그리고, 가격·매장 글자가 없음), `lintDebug`.

### Phase 264: 가격 정보 제거(서버·워커), 저장된 위치·동네·가격 정보 삭제
2027-01-01 사용자 결정("전부 지우도록") — 예전 기록의 좌표, 저장된 동네·단골 마트 값, 가격 정보를 모두 지움. 마이그레이션 없음(칸은 그대로, 값만).
- [x] **가격 조사 중단**: Gemini 가격 검색, 워커의 편의점 상품 조회(MCP)와 가격 조사 노드·도구·하위 에이전트를 모두 제거. MCP 는 이제 아무도 부르지 않음(클라이언트 삭제). 추천 한 번에 fast 경로는 검색 1회, 워커는 MCP 최대 8회 + 검색 최대 1회가 줄어듦.
- [x] **지시문·출력 형식에서 가격 제거**: 과제 문장·규칙·가격 참고 블록 삭제, 부족 재료는 이름·필요량·분류만. 모델 출력 형식이 작아짐(OpenAI 형식 8486 → 5763바이트). `DATA_ONLY_GUARD` 는 그대로 마지막.
- [x] **응답 계약(구버전 앱 호환)**: 가격 후보 칸은 항상 `[]`, 예상 비용은 항상 `null`, 상태의 `daiso_mcp_enabled` 는 `false`. 예전 기록을 읽을 때도 같은 값. 옛 워커가 가격을 돌려줘도 서버가 버림.
- [x] **환경 변수 제거**: `AI_PRICE_SEARCH_RESERVE`, `DAISO_MCP_ENABLED`, `DAISO_MCP_BASE_URL`, `DAISO_MCP_TIMEOUT_SECONDS`(운영 `.env` 에 남아 있어도 무시). 워커에 넘기는 키는 39개.
- [x] **정리 명령 확장 `scrub-location-data`**: 가구의 `region_name`·`preferred_marts` → `NULL`, 추천 결과의 지역 → `대한민국`·가격 후보 → `[]`·예상 비용 → `null`, 요청 원문의 좌표·직접 적은 지역 → `null`, 추천 활동 기록의 지역. 출력은 개수·글자 수만(저장된 글은 싣지 않음). 바꿀 것이 없으면 조회 세 번으로 끝남.
- [x] **배포 때 자동 실행**: 배포 워크플로가 상태 확인 뒤 미리보기를 돌리고, 바꿀 것이 있을 때만 DB 백업(`_prescrub`) 후 적용. 실패는 경고만(다음 배포에서 다시). 처리 중인 추천은 건너뛰고 다음 배포에서 정리.
- [x] **구버전 앱의 `location-settings`**: 받아서 성공을 돌려주되 저장하지 않음. 가구 응답의 두 칸은 항상 `null`.
- [x] **테스트**: 서버 SQLite 809·PostgreSQL 809, 워커 `pytest` 889개, 스크립트 135개. 공통 표 다시 생성(가격 관련만 바뀐 것을 확인).
- 남음: JSON 으로 읽히지 않는 예전 행은 건드리지 않음(개수만 보고). 지난 백업(VM 14일)에는 지우기 전 값이 남음.

### Phase 265: 배포 뒤 검토 후속 — 사진 처리 메모리, 업로드 방어, 문서 본문 정리 (Android·문서)
2027-01-01 Phase 257~264 를 배포한 뒤 서버·앱을 읽기 전용으로 검토. 되돌릴 결함은 없었고 아래를 보강. 서버·배포 쪽은 이어서.
- [x] **`AI에 보내기` 사진 처리의 메모리 (Android)**: Phase 259 에서 모든 사진을 다시 인코딩하게 되면서 큰 사진이 여러 벌 메모리에 올라갔음(1200만 화소에서 최대 약 116MB). 축소·회전·뒤집기를 한 번의 변환으로 묶어 약 68MB 로 줄이고, 메모리가 모자라면 한 단계 작게 읽어 한 번 더 시도. 품목 사진 압축도 같은 방식(출력 크기·품질 규칙은 그대로).
- [x] **업로드 방어 (Android)**: 서버가 EXIF·XMP 조각이 든 WebP 를 거부하는데(Phase 260) 사용자가 손쓸 방법이 없으므로, 올리기 직전에 그런 조각이 있으면 떼어 냄(`WebpMetadataStripper`). 기기별 인코더는 확인하지 못해 넣은 방어 장치.
- [x] **조건 창 (Android)**: 하나만 남은 `고급 설정` 접기를 없애고 `AI 엔진`을 바로 보임.
- [x] **세션 만료 (Android)**: 만료로 정리할 때는 최근 2분 안에 만든 사진 임시 파일을 남김(찍는 중인 사진). 로그아웃은 그대로 모두 지움.
- [x] **정리 (Android)**: 쓰지 않는 응답 칸·함수 삭제, `core` 가 `ui` 를 참조하던 곳 해소.
- [x] **문서 본문 정리**: 제거된 위치·동네·가격 기능을 현재형으로 설명하던 본문 10개 문서를 현재 동작으로 고침. AI 추천 문서에 `2.14 실제 요리 후보와 선택`, `2.15 개인정보와 외부 전송`(AI 업체로 나가는 것·나가지 않는 것) 추가.
- [x] **테스트**: Android `testDebugUnitTest` 1396개(32개 추가 — EXIF 방향 8가지, 메모리 부족 재시도, WebP 조각 제거), `lintDebug`.
- 알아 둘 것: 지우기 전 값이 든 백업(`_prescrub` 와 그 전 매일 백업)이 VM 에 14일 남음. 서버 밖 복사본은 없음.

### Phase 266: 배포 뒤 검토 후속 — 배포의 정리 단계 보강, 사진 검사 완화, 실행 기록 도구 (서버·배포·스크립트)
2027-01-01 Phase 265 의 서버 쪽. 마이그레이션 없음.
- [x] **배포의 정리 단계 보강**: 미리보기·적용에 제한 시간 5분, 백업 파일이 실제로 만들어졌을 때만 적용(로컬 DB 가 없어 백업을 건너뛴 경우 적용하지 않음), 6시간 안에 만든 정리 전 백업이 있으면 새로 만들지 않고 그것을 씀(적용이 계속 실패해도 배포마다 덤프가 쌓이지 않게). 블록을 떼어 가짜 명령으로 실제로 돌려 보는 테스트 9가지.
- [x] **정리 명령**: 예전 추천의 안내 문구 `…레시피·가격 링크는…` 를 지금 문구로 바꿈. 멱등 키 보관함은 위치·추천 응답을 저장하지 않음을 확인하고 테스트로 고정(경로가 추가되면 실패).
- [x] **사진 검사 완화**: 선언된 크기 뒤에 여분 바이트가 붙은 WebP 를 형식 오류로 거부하던 것을 고침 — 여분은 저장하지 않고 잘라 내며, 그 안에 EXIF·XMP 조각이 있으면 여전히 거부.
- [x] **실행 기록 도구 `fetch_menu_traces.py`**: 가격 검색 표시를 없애고 후보 선택 표시(`pick`, `schema-fallback`)와 요약을 추가. 고정 형식으로 돌아간 추천이 3건 이상이면 `AI_CATALOG_CHOICE_ENABLED=false` 검토 안내.
- [x] **정리**: 쓰지 않는 좌표 정규식·함수 삭제, `e2e_api.py`·`parity_check.py`·옛 FastAPI 서버의 위치 설정 단계를 새 계약(저장하지 않음)에 맞춤.
- [x] **테스트**: 서버 SQLite 816·PostgreSQL 816, 워커 `pytest` 889개, 스크립트 152개.
- 남음: `parity_check.py` 는 위치 설정 단계는 일치하나 전체로는 옛 FastAPI 서버와 차이가 많음(그 서버는 배포하지 않음).

### Phase 267: 실제 요리만 — 빈자리를 후보로 채우기, 목록 밖 이름 검사, 후보 순서, 요리 목록 보강 (서버·AI 워커)
2027-01-01 "없는 요리가 나온다"는 지적의 후속. 실제 모델을 부를 수 없어, 모델 없이 계산되는 부분(후보·검사)을 냉장고 12가지와 요리 이름 목록으로 직접 돌려 점검한 뒤 고침. 머지 전 재검토에서 나온 품질 문제(실제 요리의 24% 를 잘못 거름, 대표 요리가 후보에서 밀림, 지시문 모순)까지 반영.
- [x] **빈자리를 실제 요리 후보로 채움**: 검증을 통과한 메뉴가 2개보다 적으면, 걸러 낸 이름을 되살리기 전에 후보에서 채움(회피·조리 시간·냉장고 전용·고른 재료 조건을 지킴). 이전에는 하나라도 남으면 걸러 낸 지어낸 이름을 되살렸음. 안내 "알맞은 요리가 부족해, 냉장고 재료로 만들 수 있는 요리를 하나 더 골랐어요." 끄는 설정 `AI_CATALOG_PARTIAL_FILL_ENABLED`(기본 켬, 끄면 이전 동작). 워커는 채울 수 있으면 다시 생성하지 않음(호출 절약).
- [x] **목록 밖 이름 검사**: 요리 목록에 없는 제목은 재료 이름 2개 + 요리 형태(`ingredient_pair`), 목록 요리 앞에 어울리지 않는 재료가 붙은 꼴(`foreign_prefix`), 그대로 먹는 재료가 든 꼴(`as_is`)이면 거름. 반대로 목록 요리에 흔한 재료 하나가 더 붙은 이름(고등어무조림, 치즈돈까스, 묵은지닭볶음탕)과 낱말 순서만 바뀐 이름은 그 요리의 변형으로 인정. 이름만 아는 실제 요리 `known_dishes` 138개.
  - 점검: 실제 요리 이름 239개 중 잘못 거른 것 1개(0.4%), 지어낸 대조 이름 35개는 모두 거름(지적된 6개 포함). 두 목록을 공통 표에 넣어 양쪽에서 확인.
- [x] **목록 요리를 목록 밖 요리보다 앞에**(고른 재료 다음 기준).
- [x] **지시문**: 후보가 4개 이상이고 조건(스타일·회피·조리 시간·고른 재료)이 없으면 후보에서만 고르게 함(`후보에 없음` 선택지와 보충 문장 제거). 조건이 있으면 "후보를 먼저, 맞지 않을 때만 실제 있는 요리로 보충". 후보 줄에 조리 시간·가진 부재료 표시. 후보가 쓰지 않는 재료는 이름만 한 줄로(임박 재료는 최대 8개까지 온전히) — 주인 냉장고 기준 3721 → 약 2900자.
- [x] **후보 순서**: 대표 요리 가산 8 → 12, 고기·생선 주재료 +4, 40분 이상 −4, 반찬류 −6, 임박 가산은 주재료만. 같은 계열 제한(계란 요리 최대 3), 같은 주재료 최대 2. 스타일 글에 맞는 후보 +10(거르지는 않음). 다짐육이 필요한 요리(동그랑땡·떡갈비·함박스테이크·햄버거)는 다짐육이 있을 때만, 통고기 요리는 다짐육으로 나오지 않음.
- [x] **요리 목록 381 → 452개**: 냉동·가공식품(돈까스, 치킨너겟, 짜장라면, 즉석카레덮밥, 즉석떡볶이…), 해장국·죽·사골 요리, 숙주볶음류. 제품 이름으로 요리를 찾는 표(`prepared`: 양념 불고기 → 불고기, 밀키트 → 그 요리), 이미 만든 요리는 다시 추천하지 않음, "남은 ○○"는 재료로 쓰지 않음.
- [x] **테스트**: 공통 표 `phase267_cases.json`(후보·목록 밖 제목·채우기·지시문·형식), 이전 표 250·251·252·256·257 다시 생성. 서버 SQLite 845·PostgreSQL 845, 워커 `pytest` 940개. 채우기를 켠 상태로 실제 추천 경로를 지나는 테스트 양쪽에 추가.
- 한계: 실제 모델로는 확인하지 못함. 변형 인정 규칙이 느슨할 수 있음(`소고기 콩나물 미역국` 같은 이름도 변형으로 인정) — `variant_addins` 로 조정. 스타일 낱말 표는 첫 판.

### Phase 269: 사용성 — 오늘 메뉴 카드·진행 표시·평가, 등록 화면 순서, 장보기 고정 버튼, 문구 통일 (Android)
2027-01-01 기능을 여러 개 걷어낸 뒤의 화면을 읽기 전용으로 점검해 나온 개선 중 서버 변경 없이 되는 것. Stitch 시안: 화면 `6c75fe06b0f54cd5a471e2b06cfda694`(오늘 메뉴 — 대신 고른 메뉴 표시, 평가 줄, 진행 카드).
- [x] **대신 고른 메뉴 표시**: 서버가 채운 메뉴 카드는 접힌 상태에서 AI 가 고른 메뉴와 구분되지 않았음. 알약 `레시피에서 확인`, 펼친 카드에 `분량과 만드는 법은 아래 레시피에서 확인해 주세요.`, 안내 배너 글씨 키움.
- [x] **진행 표시 문구**: 서버의 단계 글(`AI 메뉴 생성 중 (모델 이름)...`, `딥리서치 에이전트 실행 중...`)을 그대로 보이던 것을 `어울리는 요리를 고르고 있어요`·`레시피를 찾아보고 있어요` 등으로(모델 이름은 보이지 않음), `보통 1분 안에 끝나요` 추가, 큰 자리표시 상자 제거.
- [x] **평가를 요약 바로 아래로**: `평가하면 다음 추천에 반영돼요`. 👎 뒤 `다시 추천받기`, 요리 기록 뒤 `맛은 어땠나요?` → `좋아요` 스낵바.
- [x] **`AI 엔진` 선택을 전체 탭 설정으로**: `AI 추천 방식` 줄과 창. 조건 창에서는 뺌. 머리 알약 `AI 준비됨` 제거, `API 키 미설정` → `준비 중`.
- [x] **다시 받기 버튼**: 결과가 있으면 `다른 메뉴 추천받기 (오늘 N회 남음)`.
- [x] **조건 창 오류 안내**: 창 뒤에 가려지던 `이번만 뺄 재료` 오류를 칸 아래에 표시.
- [x] **품목 등록**: 품목명과 자주 쓰는 품목을 맨 위로(AI 가져오기·사진은 그 아래). `WebP` 등 기술 용어 제거. 기한 빠른 선택 `+3일` → `3일 뒤`, `유통기한 다른 병 추가` → `유통기한이 다른 묶음 추가`.
- [x] **장보기**: 구매한 품목이 있으면 화면 아래에 `구매한 N개 냉장고에 넣기` 고정(키보드가 올라오거나 화면이 아주 낮으면 고정하지 않음). 큰 글씨에서 품목 이름 2줄, 메모는 따로 한 줄.
- [x] **그 밖에**: 화면을 돌려도 펼친 카드·체크 해제한 부족 재료 유지, 품목 상세 창의 동작 버튼 고정, 작은 아이콘 버튼의 터치 영역, 사용자에게 보이는 `~습니다` 문구 약 145곳을 `~어요`로 통일(`(KST)` 제거).
- [x] **테스트**: `testDebugUnitTest` 1454개(58개 추가), `lintDebug`.
- 다음(서버 변경 필요): 메뉴 하나만 다른 요리로 바꾸기, AI 없이 후보에서 직접 고르기.

### Phase 268: 레시피 검색을 요리 선택 뒤로, 링크를 서버가 직접 붙이기, 쓰지 않는 코드 제거 (서버·AI 워커)
2027-01-01 이전에는 모델을 부르기 전에 후보 앞 5개 이름으로 검색했는데, 모델은 12개 중에서 고르므로 고른 요리가 검색에 없어 링크가 비는 일이 많았음(그 자리는 검색 페이지 링크). 머지 전 재검토에서 나온 문제(대신 고른 메뉴가 앱에서 표시를 잃음, 다른 요리의 링크가 붙음, 허용 사이트가 넓음)까지 반영.
- [x] **고른 뒤에 검색**: 후보가 3개 이상이면 검색 없이 합성하고, 검증·채우기·정렬이 끝난 최종 2~3개 제목으로 한 번 검색(`다음 요리의 레시피 페이지를 찾아 주세요: …`). 답을 줄 단위로 읽어 **이름 칸이 제목·별칭과 정확히 같은 줄**의 주소만 그 메뉴에 붙임(부분 일치 없음 — `돼지고기김치찌개` 링크가 `김치찌개`에 붙지 않음). 맞는 줄이 없으면 지금처럼 검색 페이지 링크. 후보가 적어 자유 생성하는 경우는 이전처럼 합성 전에 검색.
- [x] **허용 사이트**: 붙이는 링크는 https·정해진 레시피 사이트 19곳(만개의레시피, 네이버 블로그·포스트, 티스토리 등 정확한 호스트)과 검색이 실제로 돌려준 주소의 호스트만. 다른 곳으로 넘기는 주소(`link.naver.com` 등)·검색 목록 페이지·다른 포트·주소를 값으로 가진 쿼리는 거부. 검색 결과의 페이지 제목으로 허용 범위를 넓히지 않음.
- [x] **대신 고른 메뉴는 표시 유지**: 서버가 채운 메뉴는 출처 `만개의레시피 검색`을 그대로 두고(앱이 이것으로 알아봄), 만개의레시피 레시피 주소일 때만 링크를 바꿈.
- [x] **검색 아끼기**: 요리별 링크를 24시간 기억(프로세스 안, 500개, 확인된 주소만, 가구 정보 없음). 남은 검색 횟수가 `AI_LINK_SEARCH_RESERVE`(기본 4) 이하이거나 남은 시간이 모자라면 건너뜀. 검색이 실패해도 추천은 실패하지 않음.
- [x] **제거**: 쓰이지 않던 깊은 단계(supervisor)·결정 모델·옛 Python fast 경로, `deepagents` 의존성(잠금 파일에서 15개 패키지 삭제). 메뉴를 만드는 모든 경로가 후보 → 검증 → 채우기를 거침. 워커에 `AI_MENU_PIPELINE`·`AI_MENU_RECURSION_LIMIT` 을 넘기지 않음. `AI_DECISION_MODE` 는 받아들이되 무시(시작 때 경고).
- [x] **실행 기록**: `links {searched, cached, attached, skipped_quota}`.
- [x] **테스트**: 공통 표 `phase268_cases.json`(줄 해석 29건, 붙이기 90건, 한도 85건). 서버 SQLite 871·PostgreSQL 871, 워커 `pytest` 959개. 지운 패키지를 막은 상태에서도 워커 테스트 통과를 확인.
- 한계: 실제 검색 응답의 모양은 확인하지 못함 — 답이 `요리 이름 | 주소` 꼴이 아니면 링크가 붙지 않고 검색 페이지 링크로 남음(이전과 같은 결과).

### Phase 270: 메뉴 하나만 다른 요리로 바꾸기, AI 없이 후보에서 직접 고르기 (서버)
2027-01-01 화면 점검에서 나온 "없는 기능" 두 가지의 서버 쪽. AI·웹 검색을 부르지 않고, 하루 AI 추천 횟수를 쓰지 않음. 마이그레이션 없음. 앱 쪽은 이어서.
- [x] **메뉴 하나 바꾸기** `POST …/menu-recommendations/{id}/menus/{index}/replace`: 완료된 추천의 한 자리를, 지금 냉장고로 만들 수 있는 실제 요리(요리 목록)로 바꿈. 처음 요청의 조건(냉장고 전용·조리 시간·뺄 재료·고른 재료)과 가구의 회피 규칙을 지키고, 이 추천에서 이미 보여 준 제목(`replaced_titles`)은 다시 나오지 않음. 추천 하나당 10번까지. 응답은 조회와 같은 모양. 가구 잠금 + 읽은 값이 그대로일 때만 쓰기(겹치면 409 `MENU_REPLACE_CONFLICT`).
  - 바꾼 메뉴를 `별로예요`로 자동 기록하지 않음(머지 전 재검토 반영 — 기록하면 60일 동안 가구 전체 추천에서 빠지고 되돌릴 방법이 없음).
- [x] **후보 보기** `GET …/menu-recommendations/candidates?fridge_only=&max_cook_minutes=&limit=`: 지금 냉장고로 만들 수 있는 요리(최대 12개) — 제목·종류·시간·가진 주재료·사야 할 주재료·가진 부재료.
- [x] **골라서 만들기** `POST …/menu-recommendations/from-catalog` `{titles:[1~3개], fridge_only, max_cook_minutes}`: 후보에 있는 제목만 받아(없으면 422) 추천 기록을 만듦(`model_name = "catalog"`). AI 가 설정되지 않았거나 한도가 떨어져도 동작. 가구당 하루 20번.
- [x] 새 요청 제한 묶음 `RATE_LIMIT_MENU_CATALOG_PER_MINUTE`(기본 30), 두 POST 는 멱등 키 지원. 하루 AI 추천 횟수 집계에서 `catalog` 행 제외.
- [x] **테스트**: 서버 SQLite 890·PostgreSQL 890(19개 추가) — 다른 가구의 추천 접근 차단, 나머지 메뉴가 바이트 단위로 그대로, 같은 제목이 다시 나오지 않음, 동시에 세 번 눌러도 잃는 갱신 없음, AI·검색 호출 0회.

### Phase 271: 메뉴 하나만 다른 요리로 바꾸기, 냉장고 재료로 바로 고르기 (Android)
2027-01-01 Phase 270 의 앱 쪽. Stitch 시안: 화면 `457b954a03c540c2b9c0b9b43ac183e0`(오늘 메뉴 — 바로 고르기 묶음, 카드의 바꾸기 버튼).
- [x] **`이 메뉴 말고 다른 요리로`**: 펼친 메뉴 카드의 평가 줄 아래 버튼. `AI를 쓰지 않고 바로 바꿔요. 오늘 횟수는 줄지 않아요.` 누르면 그 자리만 다른 요리로 바뀌고 나머지 카드는 그대로(`다른 요리로 바꿨어요: {제목}`). 바꾸는 동안 그 버튼만 잠김, 겹침(409)은 한 번 자동 재시도, 더 바꿀 수 없거나 바꿀 요리가 없으면 그 버튼을 끔. 기록에서 연 추천에서도 동작.
- [x] **`냉장고 재료로 만들 수 있는 요리`**: 생성 카드 아래 묶음. 후보를 알약으로 보여 주고(`떡국 · 20분 · +떡`) 3개까지 골라 `고른 N개로 메뉴 만들기`. AI 를 쓸 수 있으면 접힌 채로, 쓸 수 없으면(하루 횟수 소진·무료 한도 소진·준비 안 됨) 펼친 채로 — 이전에는 이때 탭이 막다른 길이었음. 조건 창의 `냉장고 재료만`·조리 시간을 후보와 만들기에 같은 값으로 보냄. 만든 결과는 AI 결과와 같은 카드로 보이고 하루 AI 횟수는 그대로.
- [x] 두 요청 모두 멱등 키를 보냄(다시 보내도 한 번만 처리).
- [x] **테스트**: `testDebugUnitTest` 1506개(52개 추가 — 자리만 바뀜, 하루 횟수 불변, 겹침 재시도, 한도, 후보 고르기 3개 제한, 접힘·펼침 규칙, 큰 글씨 맞춤), `lintDebug`.
- 알려진 한계: 바꾸기가 끝나는 순간 이미 가고 있던 목록 조회가 옛 자리를 잠깐 보일 수 있음. 꺼진 바꾸기 버튼의 이유는 스낵바로만 한 번 알림.

### Phase 272: 바뀐 메뉴에 평가·기록이 잘못 붙지 않게 — `expected_title` 확인 (서버)
2027-01-02 Phase 270 으로 추천의 한 자리가 바뀔 수 있게 됐는데, 평가·요리했어요·바꾸기는 `(추천, 몇 번째)`만으로 요리를 가리킴. 화면이 옛 상태면(응답을 못 받음, 다른 가족이 바꿈) 화면과 다른 요리에 평가·기록이 붙음(배포 뒤 앱 검토에서 확인). 마이그레이션 없음. 앱 쪽은 이어서.
- [x] **선택 칸 `expected_title`**: `PUT …/menus/{i}/feedback`(기존 본문에 추가), `POST …/cooked`·`POST …/replace`(본문 없음 또는 `{"expected_title": "…"}`). 값이 있으면 그 자리의 현재 제목과 비교(제목 키 기준 — 띄어쓰기·괄호 무시)해, 다르면 409 `MENU_CHANGED` "메뉴가 바뀌었어요. 화면을 새로 불러올게요."를 돌려주고 아무것도 바꾸지 않음. 없으면 이전과 같음(구버전 앱).
- [x] Phase 270 에서 넣은 안내 문구 3개를 `~어요`로.
- [x] **테스트**: 서버 SQLite 897·PostgreSQL 897(7개 추가) — 세 경로 각각 일치·불일치·없음, 바꾼 뒤 옛 제목은 거부·새 제목은 통과, 멱등 키 재전송.

### Phase 273: 바뀐 메뉴에 평가·기록이 잘못 붙지 않게, 다시 눌러도 한 번만 (Android)
2027-01-02 Phase 272 의 앱 쪽 + 배포 뒤 앱 검토(Phase 269·271)에서 나온 것.
- [x] **보고 있는 요리 이름을 함께 보냄**: 평가·요리했어요·바꾸기 요청에 `expected_title`. 서버가 `MENU_CHANGED` 로 거부하면 그 자리의 임시 상태를 버리고 목록을 새로 불러오며 `메뉴가 바뀌었어요. 화면을 새로 불러올게요.`
- [x] **바꾸기 응답을 통째로 반영**: 응답의 추천 전체를 씀(다른 가족이 다른 자리를 바꾼 것도 반영). 응답을 못 받았거나 서버 오류면 목록을 새로 불러옴. 바꾸기보다 먼저 출발한 목록 조회가 새 결과를 덮어쓰지 않음.
- [x] **따라 나오는 알림의 안전**: 요리 기록 뒤 `좋아요`는 그때의 요리 이름을 함께 보내고, 그 자리가 바뀌거나 가구를 바꾸거나 로그아웃하면 알림을 지움.
- [x] **다시 눌러도 한 번만**: 바꾸기·골라서 만들기는 같은 내용이면 같은 멱등 키를 다시 씀(응답을 못 받고 다시 눌러도 두 번 처리되지 않음). 확실히 거부된 요청은 새 키.
- [x] **골라서 만들기**: 만든 뒤에도 `이번만 뺄 재료`가 남음. 만드는 동안 AI 추천 버튼은 잠김. 후보에 없는 이름일 때만 후보를 새로 불러옴.
- [x] **접근성·문구**: 후보 알약에 체크 상자 역할, 묶음 머리말에 펼침·접힘 상태, 0개일 때 `요리를 골라 주세요`. 확인 질문을 평서문으로 쓰던 문구 등 8곳.
- [x] **테스트**: `testDebugUnitTest` 1532개(26개 추가), `lintDebug`.

- OCI 과금 발생 가능성이 있는 리소스가 추가되지 않았음을 배포 전 점검합니다.

---

## 변경 이력

- **2027-01-02**: **Phase 273 구현(Android)** — 평가·요리했어요·바꾸기에 보고 있는 요리 이름을 함께 보냄(`MENU_CHANGED` 면 새로 불러옴), 바꾸기 응답 통째 반영, 같은 요청은 같은 멱등 키, 골라서 만들기 보완. (`MainViewModel.kt`, `Phase270Policies.kt`, `Phase272Policies.kt`, `FridgeRepository.kt`, `ApiService.kt`, `TodayMenuScreen.kt`)
- **2027-01-02**: **Phase 272 구현(서버)** — 평가·요리했어요·메뉴 바꾸기에 선택 칸 `expected_title`(다르면 409 `MENU_CHANGED`). (`server/src/routes/menu_preferences.rs`, `menu_catalog.rs`)
- **2027-01-01**: LangGraph 흐름 그림을 현재 구조로 다시 그림 — `candidate_dishes`·`attach_links` 추가, 가격 조사·깊은 단계 제거, 빈자리를 후보로 채우는 분기 표시. (`docs/assets/langgraph-menu.html`, `langgraph-menu.png`)
- **2027-01-01**: **Phase 271 구현(Android)** — 메뉴 카드의 `이 메뉴 말고 다른 요리로`, AI 없이 고르는 `냉장고 재료로 만들 수 있는 요리` 묶음. (`TodayMenuScreen.kt`, `MainViewModel.kt`, `FridgeRepository.kt`, `ApiService.kt`, `Dtos.kt`, `Phase270Policies.kt`)
- **2027-01-01**: **Phase 270 구현(서버)** — 메뉴 하나만 다른 요리로 바꾸기(`…/replace`), AI 없이 후보 보기·골라서 만들기(`candidates`, `from-catalog`). (`server/src/routes/menu_catalog.rs`, `ai/dish_catalog.rs`, `rate_limit.rs`, `idempotency.rs`)
- **2027-01-01**: **Phase 268 구현** — 레시피 검색을 요리 선택 뒤로 옮기고 링크를 서버가 붙임(이름 정확 일치·허용 사이트), 링크 24시간 기억, `AI_LINK_SEARCH_RESERVE`, 쓰이지 않는 깊은 단계·결정 모델·`deepagents` 제거. (`server/src/ai/links.rs`, `agent.rs`, `quota.rs`, `legacy/fastapi-server/app/services/menu_links.py`, `menu_graph.py`, `menu_agent.py`, `pyproject.toml`, `uv.lock`)
- **2027-01-01**: **Phase 269 구현(Android)** — 대신 고른 메뉴 표시, 진행 문구, 평가 위치, `AI 추천 방식` 설정 이동, 등록 화면 순서, 장보기 `냉장고에 넣기` 고정, 문구 통일. (`TodayMenuScreen.kt`, `TodayMenuPhase23Components.kt`, `FamilyAndSettingsScreen.kt`, `AddItemScreen.kt`, `ShoppingListScreen.kt`, `InventoryScreen.kt`, `Phase269Policies.kt`)
- **2027-01-01**: **Phase 267 구현** — 빈자리를 실제 요리 후보로 채움(`AI_CATALOG_PARTIAL_FILL_ENABLED`), 목록 밖 이름 검사 강화와 변형 인정, 후보 순서 조정, 요리 목록 452개. (`server/src/ai/dish_catalog.rs`, `dish_catalog.json`, `menu_history.rs`, `ingredient_match.rs`, `agent.rs`, `legacy/fastapi-server/app/services/menu_graph.py`, `dish_catalog.py`, `menu_agent.py`)
- **2027-01-01**: **Phase 266 구현** — 배포의 정리 단계에 제한 시간·백업 확인·백업 재사용, 예전 안내 문구 정리, WebP 여분 바이트 허용(잘라 저장), 실행 기록 도구에 후보 선택 요약. (`.github/workflows/deploy-server.yml`, `server/src/admin_scrub.rs`, `server/src/services/media.rs`, `scripts/fetch_menu_traces.py`)
- **2027-01-01**: **Phase 265 구현(Android·문서)** — 공유·품목 사진을 한 번의 변환으로 처리(메모리), 업로드 전 WebP 부가 정보 제거, 조건 창의 `고급 설정` 접기 제거, 세션 만료 때 찍는 중인 사진 보존, 문서 본문 정리. (`ImageCompressor.kt`, `AiShareFiles.kt`, `PhotoSizing.kt`, `WebpMetadataStripper.kt`, `TodayMenuScreen.kt`, `docs/`)
- **2027-01-01**: **Phase 264 구현** — 가격 조사·가격 칸 제거(서버·워커), 저장된 동네·단골 마트·좌표·가격 값을 지우는 정리 명령 확장과 배포 때 자동 실행. (`server/src/ai/agent.rs`, `schema.rs`, `admin_scrub.rs`, `routes/households.rs`, `legacy/fastapi-server/app/services/menu_agent.py`, `menu_graph.py`, `.github/workflows/deploy-server.yml`)
- **2027-01-01**: **Phase 263 구현(Android)** — AI 추천의 가격 정보 제거(가격 묶음·최저가·예상 비용·장보기 메모의 가격). (`TodayMenuScreen.kt`, `TodayMenuLogic.kt`, `DomainModels.kt`, `FridgeRepository.kt`, `Dtos.kt`, `Phase143Policies.kt`)
- **2027-01-01**: **Phase 262 구현** — 동네 기능 제거(서버·워커): AI 경로가 동네·단골 마트를 읽지 않음, 지시문·검색·워커 요청에서 지역 제거, 주변 마트 조회 삭제, `resolved_region` 은 상수. (`server/src/ai/agent.rs`, `schema.rs`, `tools.rs`, `routes/menu_recommendations.rs`, `legacy/fastapi-server/app/services/menu_agent.py`, `menu_graph.py`)
- **2027-01-01**: **Phase 261 구현(Android)** — 동네 기능 제거: 설정의 `동네 · 단골 마트`, 조건 창의 동네 입력, 추천 머리말의 지역 표시. (`FamilyAndSettingsScreen.kt`, `TodayMenuScreen.kt`, `MainViewModel.kt`, `FridgeRepository.kt`, `Dtos.kt`, `Phase261Policies.kt`)
- **2027-01-01**: **Phase 260 구현** — 추천 요청의 좌표를 읽지 않음, 구성원 목록의 `email` 제거, EXIF·XMP 가 든 WebP 업로드 거부, 외부로 나가는 동네 이름을 3낱말로 줄임. (`server/src/ai/schema.rs`, `agent.rs`, `routes/households.rs`, `routes/menu_recommendations.rs`, `services/media.rs`)
- **2027-01-01**: **Phase 259 구현(Android)** — 위치 수집 제거(`현재 GPS` 칩·권한), `AI에 보내기` 사진을 항상 다시 인코딩(EXIF 제거), 로그아웃 때 사진 임시 폴더·추천 조건 정리, 메모가 AI 에 전달된다는 안내. (`TodayMenuScreen.kt`, `AiShareFiles.kt`, `MainViewModel.kt`, `AiMenuPreferences.kt`, `AndroidManifest.xml`, `Phase259Policies.kt`)
- **2027-01-01**: **Phase 258 구현** — 추천 요청 원문에 좌표를 저장하지 않음, 예전 기록의 좌표를 지우는 관리 명령 `scrub-location-data`(기본 미리보기, 자동 실행 없음). (`server/src/admin_scrub.rs`, `main.rs`, `ai/schema.rs`, `routes/menu_recommendations.rs`)
- **2027-01-01**: **Phase 257 구현** — 출력 형식에 후보 선택 칸(`catalog_title`)과 거부·시간 초과 안전장치, 서버가 정하는 칸 제거, 추천 결과·활동 기록의 지역 표시에서 GPS 좌표 제거(개인정보). (`server/src/ai/llm.rs`, `agent.rs`, `dish_catalog.rs`, `routes/menu_recommendations.rs`, `legacy/fastapi-server/app/services/menu_agent.py`, `menu_graph.py`, `dish_catalog.py`, `server/compose.prod.yml`)
- **2027-01-01**: **Phase 256 구현** — AI 메뉴 추천 지시문을 다시 짬: 구역 순서(재고 → 검색 참고 → 실제 요리 후보 → 할 일 → 규칙), 후보 기준 웹검색, 예시 이름·반복·낡은 줄 제거, 다시 생성 안내, 제목 표기 맞춤·재고 보정. (`server/src/ai/agent.rs`, `dish_catalog.rs`, `legacy/fastapi-server/app/services/menu_agent.py`, `menu_graph.py`, `dish_catalog.py`)
- **2027-01-01**: **Phase 255 구현** — 냉장고 필터·검색이 바뀌면 목록 맨 위로, 장보기 추가 후 스크롤이 사용자 조작을 방해하지 않게, 낮은 화면에서는 고정 해제, 탭 복귀 때 키보드가 뜨지 않게. (`InventoryScreen.kt`, `ShoppingListScreen.kt`, `AddItemScreen.kt`, `Phase255Policies.kt`)
- **2026-12-31**: **Phase 254 구현** — 냉장고 화면의 제목·검색 줄과 위치 칩을 목록 밖에 고정, 검색 초점·뒤로 가기, 계속 입력 뒤 품목명 칸으로, 조건 창·수정 창의 주요 버튼 고정. (`InventoryScreen.kt`, `AddItemScreen.kt`, `TodayMenuScreen.kt`, `ItemEditSheet.kt`, `Phase254Policies.kt`)
- **2026-12-31**: **Phase 252 구현** — 최종 메뉴가 하나도 남지 않을 때도 실제 요리 목록으로 대신 채움(오류 대신 메뉴), 실행 기록 조회 스크립트에 새 항목과 `--summary`. (`server/src/ai/menu_history.rs`, `agent.rs`, `trace.rs`, `legacy/fastapi-server/app/services/menu_graph.py`, `scripts/fetch_menu_traces.py`)
- **2026-12-31**: **Phase 253 구현** — 장보기에 방금 추가한 품목이 보이게, 저장 버튼에 닿지 못하던 창의 스크롤, 추천 완료 시 결과로 스크롤, 대신 채운 메뉴의 표시(레시피 찾기 버튼), 냉장고 필터 유지, 첫 읽기 전 안내, 스낵바를 키보드 위로. (`ShoppingListScreen.kt`, `TodayMenuScreen.kt`, `InventoryScreen.kt`, `FamilyAndSettingsScreen.kt`, `MainActivity.kt`, `Phase253Policies.kt`)
- **2026-12-31**: **Phase 251 구현** — 모델이 낸 메뉴가 모두 지어낸 이름이면 실제 요리 목록의 후보로 대신 채움(`catalog_fallback`), 후보 순위(오래 걸리는 요리)·재료 이름 연결 다듬기, 설명형 이름 인정 넓힘. (`server/src/ai/dish_catalog.rs`, `menu_history.rs`, `agent.rs`, `dish_catalog.json`(양쪽), `legacy/fastapi-server/app/services/menu_graph.py`, `dish_catalog.py`)
- **2026-12-31**: **Phase 250 구현** — 실제 요리 목록(`dish_catalog.json`, 381개)에서 냉장고에 맞는 후보를 뽑아(LangGraph 노드 `candidate_dishes`) 모델이 그 안에서 우선 고르게 함, 목록 요리 우선·실행 기록. (`server/src/ai/dish_catalog.rs`, `dish_catalog.json`(양쪽), `agent.rs`, `menu_history.rs`, `legacy/fastapi-server/app/services/dish_catalog.py`, `menu_graph.py`)
- **2026-12-31**: **Phase 249 구현** — 실제로 없는 음식을 추천하지 않게: 지시문(실제 요리·평범한 이름·임박 재료는 어울릴 때만), 그대로 먹는 재료(`as_is`) 구분, 제목 검사 `unreal_dish` 와 다시 생성. (`server/src/ai/agent.rs`, `ingredient_match.rs`, `menu_history.rs`, `ingredient_rules.json`(양쪽), `legacy/fastapi-server/app/services/menu_graph.py`, `menu_agent.py`, `ingredient_match.py`)
- **2026-12-31**: **Phase 248 구현** — 장보기 제목 줄과 바로 추가 칸을 목록 밖에 고정(목록을 내리거나 위에 배너가 생겨도 입력칸이 움직이지 않음). (`ShoppingListScreen.kt`)
- **2026-12-27**: **Phase 247 구현** — 네이버 MYBOX APK 미러 업로드 제거. (`.github/workflows/deploy-android-apk.yml`, `scripts/upload_to_mybox.py` 삭제)
- **2026-12-26**: **Phase 246 구현** — 로그아웃 도중 취소돼도 보관함·캐시 삭제를 끝까지(`NonCancellable`). (`FridgeRepository.kt`)
- **2026-12-26**: **Phase 245 구현** — 오늘 남은 웹검색 횟수가 `AI_PRICE_SEARCH_RESERVE`(기본 8)보다 적으면 가격 검색을 건너뛰어 레시피 검색에 남김. (`server/src/ai/agent.rs`, `trace.rs`, `config.rs`)
- **2026-12-26**: **Phase 244 구현** — 추천 실행 기록 조회 스크립트 `scripts/fetch_menu_traces.py`. (`scripts/fetch_menu_traces.py`, `scripts/tests/test_fetch_menu_traces.py`)
- **2026-12-25**: **Phase 243 구현** — 서버·워커 공통 계산 7종을 같은 표로 고정하고 차이 4건을 맞춤, 가입 시 비밀번호 해시를 잠금 밖으로. (`server/tests/fixtures/phase243_cases.json`, `server/src/routes/auth.rs`, `server/src/ai/menu_history.rs`, `legacy/fastapi-server/app/services/rust_text.py`, `ingredient_match.py`, `menu_graph.py`)
- **2026-12-25**: **Phase 242 구현** — 추천 한 건의 실행 기록(`trace_json`, 숫자·코드만)을 저장하고 운영자 전용으로 조회(`/api/v1/diagnostics/menu-recommendations/{id}/trace`). 마이그레이션 `0022_add_menu_rec_trace`. (`server/src/ai/trace.rs`, `agent.rs`, `routes/menu_recommendations.rs`, `routes/diagnostics/menu_trace.rs`)
- **2026-12-25**: **Phase 241 구현** — DB 대기 시간 제한과 503 `DB_BUSY`, 느린 요청 기록(`SLOW_REQUEST_LOG_MS`)과 요청 번호가 붙는 로그, 워커의 시간 초과 호출 사용량 집계와 실행 기록(`trace`). (`server/src/db/mod.rs`, `error.rs`, `lib.rs`, `jobs.rs`, `routes/media.rs`, `legacy/fastapi-server/app/services/menu_agent.py`, `menu_graph.py`, `ai_quota.py`, `worker.py`)
- **2026-12-25**: **Phase 240 구현** — Android lint 지적 수정(숫자 형식 로캘, 통계 `month` 값, 연결 확인 화면 여백, 보류 구매 저장을 IO 로), 기준선 29건 → 11건. (`Phase155Policies.kt`, `LaunchConnectionGateScreen.kt`, `MainActivity.kt`, `FridgeRepository.kt`, `PendingPurchaseVault.kt`, `lint-baseline.xml`)
- **2026-12-25**: **Phase 239 구현** — 앱 배포도 VM 의 비공개 폴더로 올림·호스트 키 미확인 경고, PR 검사에 Android lint(기준선 29건). (`.github/workflows/deploy-android-apk.yml`, `pr-check.yml`, `android/app/build.gradle.kts`, `android/app/lint-baseline.xml`)
- **2026-12-25**: **Phase 238 구현** — 보안 보강: 프롬프트 참고 자료 표시 우회 차단, 속이는 링크 차단(서버·워커·앱), 백업 버킷 버전 관리, 배포 임시 파일을 비공개 폴더로, 호스트 키 미확인 경고. (`server/src/ai/agent.rs`, `menu_agent.py`, `menu_graph.py`, `UrlSafety.kt`, `scripts/oci_backup_setup.py`, 워크플로 3개)
- **2026-12-25**: **Phase 237 구현** — 장보기 여러 개 추가의 진행 로직을 순수 함수로 분리하고 테스트 27개, 메뉴 생성 취소 시 표시 보강, `만들었어요` 응답의 빈 추천 번호 처리. (`Phase237Policies.kt`, `ShoppingListScreen.kt`, `MainViewModel.kt`, `Dtos.kt`)
- **2026-12-25**: **Phase 236 구현** — 화면 구독에 기대던 ViewModel 판단 5곳을 저장소 읽기로, 먹었어요 연달아 누름 안내, 알림 시각 7시·20시, 오래된 추천 기록 정리(`MENU_RECOMMENDATION_RETENTION_DAYS`, 기본 꺼짐). (`MainViewModel.kt`, `Phase236Policies.kt`, `FamilyAndSettingsScreen.kt`, `server/src/services/retention.rs`, `jobs.rs`, `config.rs`)
- **2026-12-25**: **Phase 235 구현** — 활동·품목 기록에 바뀐 내용 표시, 가입 화면 문구, 오늘 메뉴 스타일 칩과 스타일 기억. (`Phase235Policies.kt`, `FridgeRepository.kt`, `FamilyAndSettingsScreen.kt`, `InventoryScreen.kt`, `AuthOnboardingScreen.kt`, `TodayMenuScreen.kt`, `Phase143Policies.kt`)
- **2026-12-25**: **Phase 234 구현** — `MainViewModel` 테스트 틀과 테스트 10개, 기기를 켠 직후 다시 사기 목록이 갱신되지 않던 버그 수정. (`MainViewModelHarness.kt`, `MainViewModelHarnessTest.kt`, `MainViewModel.kt`, `Phase208Policies.kt`)
- **2026-12-25**: **Phase 233 구현** — CI 가 AI 워커 테스트 전체(609개)를 돌리게 함, 테스트 순서 의존 수정, 매일 점검에 서비스 상태 확인(`scripts/check_health.sh`: 컨테이너·API 응답·인증서·디스크). (`.github/workflows/deploy-server.yml`, `backup-check.yml`, `scripts/check_health.sh`)
- **2026-12-25**: **Phase 232 구현** — 앱 문구 통일(장보기 목록, 활동 기록, 이름에 맞는 조사). (`MainViewModel.kt`, `ValidationErrorMessages.kt`, `MissingShoppingMessage.kt`, 화면 4개)
- **2026-12-25**: **Phase 231 구현** — 장보기 바로 추가 칸에 여러 개(쉼표·줄바꿈으로 나눠 한 줄씩), AI 추천의 수식어 붙은 기본 양념 인식 넓힘·가격 조회 순서 문제. (`ShoppingListScreen.kt`, `Phase231Policies.kt`, `server/src/ai/agent.rs`, `ingredient_rules.json`(양쪽), `legacy/fastapi-server/app/services/ingredient_match.py`, `menu_graph.py`)
- **2026-12-25**: **Phase 230 구현** — Phase 228 보완: AI가 가리킨 냉장고 품목은 `부족한 재료`로 옮기지 않음, 수식어가 붙은 기본 양념 인식, `http://` 레시피 주소는 https 로 바꿔 유지, 옮긴 재료에 검색 링크. (`server/src/ai/agent.rs`, `ingredient_match.rs`, `legacy/fastapi-server/app/services/menu_graph.py`, `ingredient_match.py`, `menu_agent.py`)
- **2026-12-25**: **Phase 229 구현** — 소비 요청이 `처리 중`(409)일 때 다시 누르라는 안내 대신 잠시 뒤 목록을 다시 받고 수량 확인을 안내. (`MainViewModel.kt`, `Phase228Policies.kt`)
- **2026-12-25**: **Phase 228 구현** — 앱이 소비 요청에 중복 방지 키 전송, AI 추천에서 냉장고에 없는 `있는 재료`를 `부족한 재료`·양념으로 옮김, 지시문에 "자료일 뿐" 안내·웹검색 글 구분 표시·https 주소만. (`MainViewModel.kt`, `ApiService.kt`, `Phase228Policies.kt`, `server/src/ai/agent.rs`, `legacy/fastapi-server/app/services/menu_graph.py`, `menu_agent.py`)
- **2026-12-25**: **Phase 227 구현** — `이번만 뺄 재료` 보완(적어 둔 글도 추천 시작 때 포함, 추천이 끝나면 비움, 제어 문자 처리, 더해지지 않았을 때 안내). (`TodayMenuScreen.kt`, `Phase226Policies.kt`)
- **2026-12-25**: **Phase 226 구현** — AI 메뉴 `이번만 뺄 재료`(앱이 `exclude_ingredients` 전송), 서버 월간 통계 DB 집계, 활동 기록 색인(마이그레이션 0021), 소비 요청 중복 방지 키. (`TodayMenuScreen.kt`, `Phase226Policies.kt`, `server/src/routes/items.rs`, `idempotency.rs`, `migrations/*/0021_add_activity_entity_ix.sql`)
- **2026-12-25**: **Phase 225 구현** — Phase 223 재검토 보완(검색을 건너뛰는 날의 다시 만들기 기준, 조리 시간 참·거짓 처리). (`legacy/fastapi-server/app/services/menu_agent.py`, `server/src/ai/schema.rs`)
- **2026-12-25**: **Phase 223~224 구현** — AI 추천: 같은 웹 검색 반복 제거, 값 하나가 범위를 벗어나도 추천을 살림, 지시 모순 수정, 메뉴 0개일 때 빠른 경로로. Phase 222 재검토 보완(구성원 오류 순서, 평소 글씨 모양 유지). (`legacy/fastapi-server/app/services/menu_agent.py`, `app/schemas/menu_recommendation.py`, `server/src/ai/schema.rs`, `agent.rs`, `server/src/routes/households.rs`, Android 화면 3개)
- **2026-12-25**: **Phase 222 구현** — 큰 글씨에서 닿을 수 없거나 잘리던 곳과 화면 읽기 보완(알림 설정 창 스크롤, 재료 고르기·옮기기 창·등록 화면·가입 화면 등), 서버 완료 비우기 잠금 순서·가구당 구성원 30명 상한. (`android/.../ui/screens/*.kt` 11개, `server/src/routes/shopping_items.rs`, `households.rs`)
- **2026-12-25**: **Phase 221 구현** — 활동 줄에 시각 표시, AI 메뉴 인원수 6인까지(칩 가로 넘김), 장보기 → 냉장고 옮기기 창의 기한 빠른 입력. (`Phase104Policies.kt`, `TodayMenuScreen.kt`, `ShoppingListScreen.kt`, `Phase208Policies.kt`)
- **2026-12-25**: **Phase 220 구현** — 창에 가려 보이지 않던 결과 안내를 창 안에 표시(`장보기에 추가`·품목 기록·`더 보기`), 큰 글씨의 장보기 머리글, 가구 전환·로그아웃 때 새 상태 비우기, 접근성. (`MainViewModel.kt`, `InventoryScreen.kt`, `ShoppingListScreen.kt`, `FamilyAndSettingsScreen.kt`, `TodayMenuScreen.kt`)
- **2026-12-25**: **Phase 219 구현** — Phase 216의 잘못된 수정 두 개 바로잡음(방금 다 먹은 품목의 칩 반영, 등록 탭에 돌아올 때마다 맨 위로 올라가던 것), 품목 기록 새로고침, `좋아요한 메뉴` 누르면 카드로 내림. (`MainViewModel.kt`, `AddItemScreen.kt`, `TodayMenuScreen.kt`)
- **2026-12-25**: **Phase 218 구현** — 오늘 메뉴 `좋아요한 메뉴` 칩(최근 추천 안의 👍 메뉴를 눌러 다시 열기). (`TodayMenuScreen.kt`, `Phase208Policies.kt`)
- **2026-12-25**: **Phase 217 구현** — 품목 상세 창 `이 품목 기록`(서버 활동 기록 조회의 `item_id` 조건, 앱에서 누를 때 최근 20건). (`server/src/routes/activities.rs`, `InventoryScreen.kt`, `MainViewModel.kt`, `FridgeRepository.kt`)
- **2026-12-25**: **Phase 216 구현** — Phase 213~215 재검토 보완(방금 다 먹은 품목의 칩 반영, 계속 입력 때 맨 위로, 가구 전환 중 장보기 추가, 초성 검색 띄어쓰기·메모). (`MainViewModel.kt`, `AddItemScreen.kt`, `AddItemDraftState.kt`, `Phase92Policies.kt`)
- **2026-12-25**: **Phase 215 구현** — 냉장고 `최근 등록순` 정렬(정렬 선택을 회전·복원에도 유지), 등록 탭 `등록한 뒤 계속 입력`. (`InventoryScreen.kt`, `Phase110Policies.kt`, `AddItemScreen.kt`, `AddItemDraftState.kt`)
- **2026-12-25**: **Phase 214 구현** — 냉장고 초성 검색, 유통기한 알림을 펼치면 품목별 줄, 오늘 메뉴 `메뉴 공유`, 등록 화면의 사실과 다른 알림 문구 수정. (`Phase92Policies.kt`, `ExpiryNotificationText.kt`, `NotificationHelper.kt`, `TodayMenuScreen.kt`, `AddItemScreen.kt`)
- **2026-12-25**: **Phase 213 구현** — `최근 다 먹은 것` 칩을 최근 순으로(서버 `sort=recent`), 연달아 누른 추가를 차례로 처리, 5분 안의 다시 받기 생략, 설정 워크플로가 `backup_media.sh` 갱신. (`FridgeRepository.kt`, `MainViewModel.kt`, `ShoppingListScreen.kt`, `setup-oci-backup.yml`)
- **2026-12-25**: **Phase 212 구현** — 월간 통계 카드에서 폐기한 품목 보기(서버 통계 응답 `discarded_items`, 앱 `무엇을 버렸는지 보기`). (`server/src/routes/items.rs`, `MonthlyReportCard.kt`, `Phase208Policies.kt`)
- **2026-12-25**: **Phase 211 구현** — 장보기 탭 `최근 다 먹은 것` 칩(눌러서 장보기에 다시 담기). (`ShoppingListScreen.kt`, `MainViewModel.kt`, `FridgeRepository.kt`, `Phase208Policies.kt`)
- **2026-12-25**: **Phase 210 구현** — 사진 백업 보완(로컬 DB 없는 VM, 원격 `media/` 30일 보관 규칙·7일마다 다시 올리기, 목록 읽기 실패), 활동 이력의 빈 구간, `장보기에 추가` 중복. (`scripts/backup_db.sh`, `scripts/backup_media.sh`, `scripts/oci_backup_setup.py`, `MainViewModel.kt`, `Phase208Policies.kt`)
- **2026-12-25**: **Phase 209 구현** — 설정 탭 활동 이력 창의 `더 보기`(이전 기록 30건씩 이어 보기). (`FamilyAndSettingsScreen.kt`, `MainViewModel.kt`, `FridgeRepository.kt`, `Phase208Policies.kt`)
- **2026-12-25**: **Phase 208 구현** — 장보기 목록 공유, 바로 추가의 `이미 있어요` 안내, 품목 상세 창 `장보기에 추가`. (`ShoppingListScreen.kt`, `InventoryScreen.kt`, `Phase208Policies.kt`)
- **2026-12-25**: **Phase 207 구현** — 올린 사진(`media_data`)을 매일 DB 백업 뒤에 묶어 백업(바뀌었을 때만, 원격 `media/`), 복원 절차 문서. (`scripts/backup_media.sh`, `scripts/backup_db.sh`, `scripts/check_backup.sh`)
- **2026-12-25**: **Phase 206 구현** — Caddyfile 검증을 전환 전으로 옮기고(실패하면 되돌림), 바뀜 여부를 떠 있는 Caddy 가 읽은 파일과 비교, 재시작 뒤 응답 확인 90초. (`.github/workflows/deploy-server.yml`)
- **2026-12-24**: **Phase 205 구현** — 잘못된 Caddyfile 배포를 실패로 표시(검증 후 재시작), 백업 나이 점검의 하루 빠짐 누락, 빈 `OCI_APP_DIR`, 백업 로그 공개 출력, 알림 작업의 가구 재확인. (`deploy-server.yml`, `setup-oci-backup.yml`, `scripts/check_backup.sh`, `scripts/update_caddy.sh`, `ExpiryCheckWorker.kt`)
- **2026-12-24**: **Phase 204 구현** — Phase 199~201 재검토 보완(강제 업데이트 창이 떠 있는 동안 다시 확인, 초대 코드 참여 실패 안내, 헷갈리는 글자 안내). (`MainViewModel.kt`, `HouseholdMembersScreen.kt`, `Phase184Policies.kt`)
- **2026-12-24**: **Phase 203 구현** — AI 워커의 `wcmatch` 취약점(`CVE-2026-141598`) 수정 버전으로 갱신. (`legacy/fastapi-server/uv.lock`)
- **2026-12-24**: **Phase 202 구현** — GitHub 액션 10개를 새 버전의 커밋으로 고정(Dependabot PR #21 내용 + 이후 추가한 워크플로). (`.github/workflows/*.yml`)
- **2026-12-24**: **Phase 201 구현** — 가족 구성원 화면에 `초대 코드로 다른 가구 참여` 추가(이미 가구가 있어도 가족의 가구에 합류). (`HouseholdMembersScreen.kt`, `MainViewModel.kt`, `Phase184Policies.kt`)
- **2026-12-24**: **Phase 200 구현** — 재고 화면 `임박·만료 N` 칩의 숫자를 고른 장소·카테고리·검색 기준으로. (`InventoryScreen.kt`, `Phase184Policies.kt`)
- **2026-12-24**: **Phase 199 구현** — 강제 업데이트로 막힌 화면에 돌아오면 서버를 다시 확인해, 업데이트했거나 최소 버전이 내려갔으면 스스로 풀리게 함. (`MainViewModel.kt`, `Phase184Policies.kt`)
- **2026-12-24**: **Phase 198 구현** — 못 먹는 재료 묶음 표 이름 추가(조개류·쭈꾸미·액젓·대하·가자미 등), 가격의 단가 변화·여러 번 할인·띄어 쓴 천 단위 처리. (`ingredient_rules.json`, `menu_agent.py`)
- **2026-12-24**: **Phase 197 구현** — Phase 195~196 재검토 지적 5건 수정: 괄호 있는 상품 이름 매칭, 못 먹는 재료 묶음 표의 누락·과한 제외, 할인가·묶음 수 가격, 상한에 잘리던 기본 양념. (`ingredient_rules.json`, `ingredient_match.py`, `menu_agent.py`, `menu_graph.py`, `ingredient_match.rs`, `agent.rs`)
- **2026-12-24**: **Phase 196 구현** — 못 먹는 재료에 묶음 말(`유제품`·`견과류`·`해산물` 등)과 한 글자 재료(`게`·`굴`·`깨`·`콩`·`밀`)를 구체적인 이름으로 넓혀 확인. (`ingredient_rules.json`, `ingredient_match.py`, `ingredient_match.rs`)
- **2026-12-24**: **Phase 195 구현** — Phase 191~194 재검토 지적 6건 수정: 형태만 다른 보유 재료 인정, 가격 숫자 고르기, 못 먹는 재료 예외·메뉴 이름 처리, 서버 검증에 전체 목록 전달. (`ingredient_match.py`, `menu_agent.py`, `ingredient_match.rs`, `agent.rs`)
- **2026-12-24**: **Phase 194 구현** — 운영에서 선택되지 않던 `deep` 추천 단계를 경로 결정에서 삭제(사용자 결정). (`legacy/fastapi-server/app/services/menu_graph.py`)
- **2026-12-24**: **Phase 193 구현** — 다시 만들기가 실패해도 앞 차례에서 고른 메뉴로 끝냄, 가격 조회 오류가 추천 전체를 실패시키지 않음, 가격이 다른 상품·숫자에 붙던 문제, LLM 품목 번호로 맛 표현·가공품을 인정하던 문제. (`menu_graph.py`, `menu_agent.py`, `ingredient_match.py`, `server/src/ai/ingredient_match.rs`)
- **2026-12-24**: **Phase 192 구현** — 못 먹는 재료 제외가 새던 문제: 그 재료로 만든 것(`새우젓`·`순두부`), 화면에서 빠지는 양념(`땅콩버터`), 메뉴 이름(`새우볶음밥`)도 확인. (`ingredient_match.py`·`menu_graph.py`, `server/src/ai/ingredient_match.rs`·`menu_history.rs`·`agent.rs`)
- **2026-12-24**: **Phase 191 구현** — 끝난 품목의 기한 유형 변경을 막고(되살린 뒤 `기한 없음`에 날짜가 남던 문제), 장소 삭제·사진 정리의 품목 잠금 순서를 전역 순서로 맞춤. (`server/src/routes/items.rs`, `server/src/routes/locations.rs`, `server/src/services/media.rs`)
- **2026-12-24**: **Phase 190 구현** — 강제 업데이트 상태로 앱을 새로 켰을 때 연결 화면 위에 업데이트 창 표시, `나중에`로 닫은 업데이트 안내를 같은 버전에서 다시 띄우지 않음. (`MainViewModel.kt`, `Phase184Policies.kt`)
- **2026-12-24**: **Phase 189 구현** — Phase 188 재검토 지적 5건 수정: 처리 중 응답에서 이미 보낸 요청 표시 유지, 오프라인 복귀 뒤 다시 연결되면 새로고침 등. (`MainViewModel.kt`, `Phase184Policies.kt`)
- **2026-12-24**: **Phase 188 구현** — Phase 184~187 재검토 지적 7건 수정: 알림 요청 번호, 등록 버튼 막힘, 새 답 채우기 확인 창, 오프라인 복귀 새로고침, g·ml 칸 크기 등. (`ExpiryNotificationLaunch.kt`, `Phase184Policies.kt`, `MainViewModel.kt`, `AiItemImportSection.kt`)
- **2026-12-24**: **Phase 187 구현** — AI 답에 산 날짜가 빠져도 화면에서 고른 날짜로 기한 계산, 새 답을 채울 때 남은 대기 품목 유지, 이미 보낸 품목의 중복 전송 방지, 사진 키 재사용 문제. (`AiItemImport.kt`, `AddItemDraftState.kt`, `MainViewModel.kt`)
- **2026-12-24**: **Phase 186 구현** — 요리 사용 처리에서 g·ml 재료가 1씩만 줄던 문제, 가족의 진행 중 추천을 대신 받을 때 안내, 끝난 추천 기억 정리, 평가 표시를 서버 값과 맞춤. (`Phase144Policies.kt`, `MainViewModel.kt`, `server/src/routes/menu_recommendations.rs`)
- **2026-12-24**: **Phase 185 구현** — 알림으로 연 뒤 `임박` 필터가 탭을 옮길 때마다 다시 켜지던 문제, 병 수정·남은 양 기록이 다른 가족의 변경을 덮어쓰던 문제. (`InventoryScreen.kt`, `ItemLotSection.kt`, `Phase110Policies.kt`)
- **2026-12-24**: **Phase 184 구현** — 앱을 다시 띄울 때 목록 새로고침, 대기 중인 장보기 체크 자동 재전송, 낡은 목록으로 `냉장고에 넣기`가 막히던 문제. (`MainViewModel.kt`, `Phase184Policies.kt`, `Phase138Policies.kt`)
- **2026-12-24**: **Phase 183 구현** — 쓰던 주소 전체의 비밀번호 시도 상한, 백업 확인 기준 보강(25시간·서비스 실패·배포 전 백업 제외), AI 응답 크기 상한, 로그인 때 이전 계정 캐시 비우기. (`server/src/routes/auth.rs`, `server/src/ai/llm.rs`, `scripts/check_backup.sh`, `FridgeRepository.kt`)
- **2026-12-23**: **Phase 182 구현** — DB 백업을 매일 확인해 멈춤·손상·VM 밖 복사 없음을 알리는 워크플로. (`scripts/check_backup.sh`, `.github/workflows/backup-check.yml`)
- **2026-12-22**: **Phase 181 구현** — Phase 176~180 검토 지적 7건 수정: 쓰던 주소의 기억·잠금을 비밀번호에 묶기, 비밀번호 변경에도 적용, `check-config`·Caddy 확인·주간 검사 보강. (`server/src/login_guard.rs`, `server/src/routes/auth.rs`, `scripts/update_caddy.sh`)
- **2026-12-22**: **Phase 180 구현** — 배포 성공 뒤 Caddy 이미지를 갱신하고, 응답하지 않으면 이전 이미지로 되돌림. (`scripts/update_caddy.sh`, `.github/workflows/deploy-server.yml`)
- **2026-12-22**: **Phase 179 구현** — 비밀 값 없이 운영 설정을 점검하는 `check-config` 명령, 모르는 명령이면 서버를 띄우지 않고 종료. (`server/src/config.rs`, `server/src/main.rs`)
- **2026-12-22**: **Phase 178 구현** — API·AI 워커·감시기 컨테이너 권한 축소, 이미지 빌드의 `uv` 버전 고정. (`server/compose.prod.yml`, `legacy/fastapi-server/Dockerfile*`)
- **2026-12-22**: **Phase 177 구현** — 최근 그 계정으로 로그인한 주소의 로그인 시도는 계정 잠금과 따로 세어, 남이 일부러 건 잠금에 막히지 않게. (`server/src/login_guard.rs`, `server/src/routes/auth.rs`)
- **2026-12-22**: **Phase 176 구현** — 보안 보강 2: `orjson` 취약점 제거, 주간 취약점 검사, AI 워커·감시기와 DB 네트워크 분리, 배포 실패 로그를 VM에만 저장, 관리 명령 경로 수정. (`legacy/fastapi-server/uv.lock`, `.github/workflows/`, `server/compose.prod.yml`, `server/Dockerfile`)
- **2026-12-22**: **Phase 175 구현** — Phase 166~174 검토 수정: 한 번에 등록 재시도 중복 방지(키·방식 고정), 앱 종료 뒤 되살리기, 첫 품목 사진 유지, 프롬프트 예외, 계정 삭제 때 초대 코드 삭제. (`android/.../ui/main/Phase170Policies.kt`, `AddItemDraftState.kt`, `MainViewModel.kt`, `server/src/admin_users.rs`)
- **2026-12-22**: **Phase 174 구현** — 없는 아이디도 로그인 실패 횟수·잠금 응답을 같게. (`server/src/login_guard.rs`, `server/src/routes/auth.rs`)
- **2026-12-22**: **Phase 173 구현** — 운영 명령 `list-users`·`delete-user`(미리보기·기록 넘기기), 가입 마감 안내 문구. (`server/src/admin_users.rs`, `server/src/main.rs`)
- **2026-12-22**: **Phase 172 구현** — 재고 `전체`의 장소 머리글을 눌러 접고 펼치기, 임박 개수 표시. (`android/.../ui/main/Phase167Policies.kt`, `InventoryScreen.kt`)
- **2026-12-22**: **Phase 171 구현** — 여러 품목 한 번에 등록의 보내기 순서 규칙을 `BulkImportRunner`로 분리해 실패·끊김·시간 초과·가구 전환·취소를 테스트. (`android/.../ui/main/Phase170Policies.kt`)
- **2026-12-22**: **Phase 170 구현** — AI가 찾은 여러 품목을 목록에서 골라 한 번에 등록, 실패한 품목만 남김. (`android/.../ui/main/Phase170Policies.kt`, `MainViewModel.kt`, `android/.../ui/components/BulkImportSheet.kt`)
- **2026-12-22**: **Phase 169 구현** — 사용자 요청: AI로 자동 채우기에서 기한 표시가 없는 식재료를 `AI가 찾기`(웹 검색)·`며칠로 정하기`·`비워 두기` 중 골라 채움. (`android/.../domain/item/NoLabelExpiry.kt`, `AiItemImport.kt`, `android/.../ui/components/NoLabelExpiryOptions.kt`)
- **2026-12-22**: **Phase 168 구현** — CI 액션 14종 커밋 고정·Dependabot, JSON 본문 10초 제한, 로그인 전 인증 경로 전용 자리 16개·본문 16KB, 다이소 응답 256KB·리다이렉트 금지, 위험한 기본값 경고. (`.github/`, `server/src/{extract,config,state,lib}.rs`, `server/src/routes/auth.rs`, `server/src/ai/tools.rs`)
- **2026-12-22**: **Phase 167 구현** — 재고 `전체`를 품목이 든 장소별 머리글·카드로 나눔(스크롤 시 머리글 고정). (`android/.../ui/main/Phase167Policies.kt`, `android/.../ui/screens/InventoryScreen.kt`)
- **2026-12-22**: **Phase 166 구현** — 공개된 예시 가입 코드는 운영에서 가입 불가, 예시 파일 값 비움. (`server/src/config.rs`, `server/src/routes/auth.rs`, `server/.env.example`)
- **2026-12-22**: **Phase 168 등록(구현 전)** — 전체 보안 감사 결과: CI 액션 커밋 고정, 느린 요청 차단, 외부 응답 상한, 위험한 기본값 경고. (`docs/01-planning/02-roadmap.md`)
- **2026-12-22**: **Phase 167 등록(구현 전)** — 사용자 요청: 재고 `전체`를 보관 장소별 머리글로 나눠 보기. (`docs/01-planning/02-roadmap.md`)
- **2026-12-22**: **Phase 166 등록(구현 전)** — 보안 점검: 공개 저장소에 적힌 예시 가입 코드를 운영에서 차단. (`docs/01-planning/02-roadmap.md`)
- **2026-12-18**: **Phase 165 구현** — 메뉴 평가 빠른 연속 탭: 메뉴마다 요청 하나씩, 보내는 중 바뀐 값은 끝난 뒤 마지막 값만(`FeedbackSendQueue`, 실패 시 서버 확인 값으로 되돌림, 가구 바뀌면 버림). 이름 키가 비는(공백뿐) 메뉴의 평가·요리 기록은 `422 MENU_TITLE_INVALID`. 서버 SQLite·PostgreSQL 각 505개, Android 1038개 통과. (`server/src/routes/menu_preferences.rs`, `server/tests/phase165_menu_title_key.rs`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase165Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/test/java/com/fridge/manager/ui/main/Phase165PoliciesTest.kt`)
- **2026-12-18**: **Phase 165 등록(구현 전)** — Phase 163·164 검토 수정: 평가 빠른 연속 탭 순서, 빈 메뉴 이름 키 거절. (`docs/01-planning/02-roadmap.md`)
- **2026-12-18**: **Phase 164 구현** — 메뉴 평가(좋아요·별로예요): 마이그레이션 `0020_add_menu_feedback`, `PUT .../menus/{index}/feedback`(`LIKE`·`DISLIKE`·`null` 취소, 가구+메뉴 이름 키당 마지막 평가, 365일 보존), 응답 메뉴별 `feedback`. 다음 추천: 별로예요 60일 반복 등급 3·프롬프트 `싫어한 메뉴(피하기)`, 좋아요 종류 동점 처리 +2(Rust·LangGraph 같은 규칙, 워커 요청 `disliked_menus`·`liked_dish_types`). 앱 펼친 카드 토글(낙관적·되돌리기·중복 방지 키·오프라인 막기). 서버 SQLite·PostgreSQL 각 503개, 워커 312개, Android 1033개 통과. (`server/migrations/{postgres,sqlite}/0020_add_menu_feedback.sql`, `server/src/routes/menu_preferences.rs`, `server/src/routes/menu_recommendations.rs`, `server/src/ai/menu_history.rs`, `server/src/ai/schema.rs`, `server/src/ai/agent.rs`, `server/tests/phase164_menu_feedback.rs`, `legacy/fastapi-server/app/services/menu_graph.py`, `legacy/fastapi-server/app/worker.py`, `legacy/fastapi-server/tests/test_phase164_worker_feedback.py`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase164Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/TodayMenuScreen.kt`)
- **2026-12-18**: **Phase 164 등록(구현 전)** — 메뉴 평가(좋아요·별로예요) 저장(마이그레이션 `0020`)과 다음 추천 반영(Rust·LangGraph 같은 규칙), 펼친 카드 평가 버튼. (`docs/01-planning/02-roadmap.md`)
- **2026-12-18**: **Phase 163 구현** — 재료 매칭·메뉴 종류·기본 양념 정답 세트(서버 `server/tests/data/`·워커 `tests/data/` 바이트까지 같은 JSON, Rust·Python 같은 판정): 재료 297쌍 77.2% → 100%, 메뉴 종류 203개 80.8% → 100%, 기본 양념 55개 87.3% → 100%. 공유 표 `ingredient_rules.json`만 수정(브랜드 꾸밈말·동의어·상위⊃하위·금지 쌍·가공품 낱말·허용 꼬리·`dish_types` 낱말·기본 양념 별칭 11개), `김치`↔`배추김치` 점수 70 → 95. 서버 SQLite·PostgreSQL 각 495개, 워커 지정 테스트 304개 통과. (`server/src/ai/ingredient_rules.json`, `legacy/fastapi-server/app/services/ingredient_rules.json`, `server/src/ai/ingredient_match.rs`, `server/tests/phase163_golden.rs`, `server/tests/data/ingredient_match_golden.json`, `server/tests/data/dish_type_golden.json`, `legacy/fastapi-server/tests/test_phase163_worker_golden.py`, `legacy/fastapi-server/tests/data/ingredient_match_golden.json`, `legacy/fastapi-server/tests/data/dish_type_golden.json`, `legacy/fastapi-server/tests/test_phase146_worker_graph.py`, `docs/03-features/05-ai-menu-recommendation.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-18**: **Phase 163 등록(구현 전)** — 재료 매칭(200쌍 이상)·메뉴 종류(120개 이상)·기본 양념 정답 세트로 Rust·Python 규칙 평가와 오판 수정. (`docs/01-planning/02-roadmap.md`)
- **2026-12-18**: **Phase 162 구현** — 나머지 화면 큰 글씨·동작 화면 테스트 22개(글꼴 1.0·2.0): 로그인(칸·보기 버튼 48dp·입력 전 꺼짐)·가입(오류 문구·버튼 꺼짐 → 켜짐)·초대 코드(헷갈리는 글자 안내·`A7K9M2PQ` 정리), 설정 첫 화면(가족 구성원·못 먹는 재료 `N개`/`미설정`·알림·비밀번호 바꾸기 줄과 콜백), 품목 수정 창(두 자리 연도 안내·달력 버튼·`유통기한 다른 병 추가`·삭제 확인 창), 장보기→냉장고 시트(품목별 장소 드롭다운·유통기한 선택·지우기·다시 선택·`2개 냉장고에 넣기` 요청), 추천 조건 창(저장 조건·`고급 설정` 접기·못 먹는 재료 줄·임박 재료 띠·`이 조건으로 추천받기 (오늘 2회 남음)`), AI로 등록(`AI 답을 찾았어요 · 우유 외 2개` → `채우기`, 붙여넣기 안내). 고친 버그 없음. 테스트용 노출: `MovePurchasedToInventoryBottomSheet` `private` → `internal`(동작 변경 없음). Android 1019개 통과. (`android/app/src/main/java/com/fridge/manager/ui/screens/ShoppingListScreen.kt`, `android/app/src/test/java/com/fridge/manager/ui/screens/Phase162RemainingScreensTest.kt`, `android/app/src/test/java/com/fridge/manager/ui/screens/Phase162SheetsTest.kt`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-18**: **Phase 162 등록(구현 전)** — 나머지 화면(로그인·가입, 설정 첫 화면, 품목 수정 창, 장보기→냉장고 시트, 추천 조건 창, AI로 등록) 글꼴 1.0·2.0 화면 테스트와 발견 문제 수정. (`docs/01-planning/02-roadmap.md`)
- **2026-12-18**: **Phase 161 구현** — 주요 화면 큰 글씨·동작 화면 테스트 26개(글꼴 1.0·2.0): 재고 목록 줄(이름·말줄임·배지 화면 읽기 `유통기한 3일 남음`·`상세 보기`·2.0 배지 아래 줄)·상세 묶음 줄(2.0 유통기한 다음 줄), 새 품목 등록(자주 등록한 품목 칩·날짜 칸·달력 창·수량 직접 입력·`g`/`kg` 빠른 칩·점 날짜 → ISO 등록 요청), 오늘 메뉴 카드(접힌 이유 줄·`국물`·`조건보다 김`, 펼친 재료 임박 순·`양 부족 가능`·장보기·요리했어요 시트, 냉장고만 안내 카드 버튼 위아래), 활동 기록 줄(한국어 라벨·`되돌리기`·2.0 날짜 다음 줄), 보관 장소·분류 관리 시트(위/아래 48dp·`⋮` 메뉴). 고친 버그 1건: 펼친 카드 재료 칩이 글꼴 2.0에서 이름이 눌려 잘림 → 큰 글씨면 보유량·D-day·`양 부족 가능`을 이름 아래 줄로. 테스트용 노출: 재고 줄을 `InventoryItemRow`(`internal`)로 꺼냄, `RecommendedMenuCard`·`ActivityCompactRow` `private` → `internal`(동작 변경 없음). Android 997개 통과. (`android/app/src/main/java/com/fridge/manager/ui/screens/InventoryScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/TodayMenuScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/FamilyAndSettingsScreen.kt`, `android/app/src/test/java/com/fridge/manager/ui/screens/ScreenTestSupport.kt`, `android/app/src/test/java/com/fridge/manager/ui/screens/Phase161MainScreensTest.kt`, `android/app/src/test/java/com/fridge/manager/ui/screens/Phase161MenuAndSettingsTest.kt`, `docs/03-features/05-ai-menu-recommendation.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-18**: **Phase 161 등록(구현 전)** — 주요 화면(재고 줄·상세, 새 품목 등록 묶음 줄, 오늘 메뉴 카드, 활동 기록, 관리 시트) 글꼴 1.0·2.0 화면 테스트와 발견 문제 수정. (`docs/01-planning/02-roadmap.md`)
- **2026-12-18**: **Phase 160 구현** — Robolectric(오프라인) + Compose UI 테스트 기반(`ui-test-junit4` 테스트 전용, 글꼴 배율 1.0·2.0 도우미·글자 잘림 확인, `@GraphicsMode(NATIVE)`)과 최근 화면 8곳(되돌리기 알림, 요리했어요 시트, 못 먹는 재료, 가족 구성원 방장·구성원, 비밀번호 시트, 빠른 선택 칩, 월간 리포트 달 이동, 장보기 행) 화면 테스트 20개 + 도우미 확인 1개. 글꼴 2.0에서 잘림·화면 밖 버튼 없음(고친 버그 없음). Android 971개 통과, 전체 실행 약 +11초. (`android/app/build.gradle.kts`, `android/app/src/test/java/com/fridge/manager/ui/screens/ScreenTestSupport.kt`, `android/app/src/test/java/com/fridge/manager/ui/screens/ScreenTestSupportTest.kt`, `android/app/src/test/java/com/fridge/manager/ui/screens/Phase160RecentScreensTest.kt`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-18**: **Phase 160 등록(구현 전)** — 화면 테스트 기반(Robolectric + Compose UI 테스트, 글꼴 배율 1.0·2.0)과 최근 화면 확인. (`docs/01-planning/02-roadmap.md`)
- **2026-12-18**: **Phase 159 구현** — 장보기 안 산 목록·산 목록을 항목마다 지연 목록 한 칸(`itemsIndexed`, 키 `u-<id>`·`p-<id>`)으로 바꿔 최대 500개에서도 체크 하나에 목록 전체를 다시 배치하지 않고 톡백이 행마다 넘어감. 첫·끝 행 모서리·행 사이 구분선·구역 간격으로 예전 카드 모양 유지, 머리글·빈 목록·체크·수정·삭제·냉장고에 넣기 흐름 그대로, 행 콜백은 화면에서 한 번 만든 람다. Android 938개 통과. (`android/app/src/main/java/com/fridge/manager/ui/screens/ShoppingListScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase159Policies.kt`, `android/app/src/test/java/com/fridge/manager/ui/main/Phase159PoliciesTest.kt`, `docs/03-features/04-shopping-list.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-18**: **Phase 158 구현** — 접근성 2차: `되돌리기` 알림은 보일 때부터 접근성 권장 시간(기본 15초), 활동 기록 24시간 안 소비·폐기 줄 `되돌리기`(지금 가구·보관 중 아님·`409`면 `되돌릴 수 없어요` 뒤 숨김), 큰 글씨(1.3배~) 먹은 양 칩 두 줄·2개씩·묶음 줄 유통기한 다음 줄·냉장고만 안내 카드 버튼 위아래, 활동 기록 `되돌림`·`폐기`·모르는 종류 `변경`·큰 글씨 날짜 다음 줄, 보관 장소·분류 줄 위/아래 48dp + `⋮` 메뉴(수정·삭제·하위 추가), 재고 줄 톡백 `상세 보기`·썸네일 설명 없앰·`3일 남음`/`오늘까지`/`2일 지남`, 활동 기록 겹친 스크롤 없앰. Android 942개 통과. (`android/app/src/main/java/com/fridge/manager/ui/main/Phase158Policies.kt`, `android/app/src/main/java/com/fridge/manager/MainActivity.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/UndoSnackbar.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase154Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/main/java/com/fridge/manager/domain/model/DomainModels.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/FamilyAndSettingsScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/InventoryScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/ItemLotSection.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/TodayMenuPhase23Components.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/StorageLocationManagementSheet.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/CategoryManagementSheet.kt`, `android/app/src/test/java/com/fridge/manager/ui/main/Phase158PoliciesTest.kt`, `docs/03-features/01-auth-and-household.md`, `docs/03-features/02-storage-and-inventory.md`, `docs/03-features/05-ai-menu-recommendation.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-18**: **Phase 158·159 등록(구현 전)** — 접근성·성능 점검: 되돌리기 시간·활동 기록 되돌리기, 큰 글씨 잘림, 활동 기록 한국어, 작은 아이콘 버튼, 톡백 읽기, 겹친 스크롤(158) / 장보기 지연 목록(159). 서버 쪽(인덱스·상한·속도 제한)은 문제 없음. (`docs/01-planning/02-roadmap.md`)
- **2026-12-18**: **Phase 157 구현** — Phase 154~156 검토 수정: 등록 한 줄도 `YYYY-MM-DD`로 보냄(점 날짜 422 방지, 장보기 넣기도 ISO), `reset-password` 토큰 폐기에 비밀번호 변경 표시(-1), 유예 밖 옛 토큰 재사용에서 후속 토큰이 상한·비밀번호 변경으로 폐기됐으면 전체 폐기 없이 401, 비밀번호 변경 재시도(지금 비밀번호가 틀려도 새 비밀번호와 같으면 실패로 세지 않고 새 토큰·둘 다 틀릴 때만 셈·잠긴 계정은 먼저 429·해시 경합 `409 PASSWORD_CHANGE_CONFLICT`), 가구 나가기 `404`·`403`은 이미 나간 것으로, 두 자리 연도가 1년 넘게 지난 날짜면 거절·`연도는 네 자리로 적어 주세요 (예: 2027.01.15)`. 서버 SQLite·PostgreSQL 각 492개, Android 930개 통과. (`server/src/admin.rs`, `server/src/routes/auth.rs`, `server/tests/phase157_auth_retry.rs`, `android/app/src/main/java/com/fridge/manager/domain/item/ExpiryDateText.kt`, `android/app/src/main/java/com/fridge/manager/domain/item/ItemLots.kt`, `android/app/src/main/java/com/fridge/manager/domain/item/SameItemMatcher.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase157Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase156Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase133Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase134Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/AddItemScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/ItemEditSheet.kt`, `android/app/src/test/java/com/fridge/manager/ui/main/Phase157PoliciesTest.kt`, `android/app/src/test/java/com/fridge/manager/ui/main/Phase155PoliciesTest.kt`, `docs/02-architecture/04-api-spec.md`, `docs/03-features/01-auth-and-household.md`, `docs/03-features/02-storage-and-inventory.md`, `docs/04-guides/01-backend-setup.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-18**: **Phase 157 등록(구현 전)** — Phase 154~156 코드 검토 수정: 점 날짜 한 줄 등록 422, 재설정 명령·회전 응답 유실 뒤 전체 로그아웃, 비밀번호 변경 재시도, 가구 나가기 응답 유실, 두 자리 연도. (`docs/01-planning/02-roadmap.md`)
- **2026-12-18**: **Phase 156 구현** — 가족 구성원 관리 화면(방장 넘기기·내보내기·나가기, 확인 창, 마지막 방장 안내, 나간 뒤 가구 전환·가구 없음)과 앱에서 비밀번호 바꾸기(서버 `POST /users/me/password` — 로그인과 같은 잠금, 리프레시 토큰 모두 폐기·이 기기 새 토큰, 비밀번호 변경 폐기 토큰 재사용은 전체 폐기 없이 401; 앱 바텀시트). 서버 SQLite·PostgreSQL 각 485개, Android 921개 통과. Phase 114 보류 항목에 결과 덧붙임. (`server/src/routes/auth.rs`, `server/tests/phase156_members_password.rs`, `android/app/src/main/java/com/fridge/manager/ui/screens/HouseholdMembersScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/PasswordChangeSheet.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase156Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/FamilyAndSettingsScreen.kt`, `android/app/src/main/java/com/fridge/manager/MainActivity.kt`)
- **2026-12-18**: **Phase 156 등록(구현 전)** — 가족 구성원 관리 화면(나가기·내보내기·방장 넘기기)과 앱에서 비밀번호 바꾸기(서버 `POST /users/me/password`), Stitch 시안 2개. (`docs/01-planning/02-roadmap.md`)
- **2026-12-18**: **Phase 155 구현** — 유통기한 날짜 칸 달력 창(등록 묶음 줄·수정 시트·묶음 추가/수정/개봉 창, 장보기 `냉장고에 넣기`와 공용 `ExpiryDatePickerDialog`)·포장지 표기 날짜(`2027.1.15`·`27.1.15`·`20270115`·`/`·끝 점·공백, 달력에 없는 날짜 거절, `YYYY-MM-DD`로 정리·저장, 지난 날짜 확인 그대로), 등록 묶음 수량 숫자 눌러 소수 직접 입력(수정 시트와 같은 검증)·`g`·`ml`·`kg`·`L` 빠른 칩, 월간 리포트 `◀ 지난 달 · 다음 달 ▶`(`?month=YYYY-MM`, 24달 전까지·이번 달 다음 막음·회전 유지·가구 바뀌면 이번 달). Android 906개 통과. (`android/app/src/main/java/com/fridge/manager/domain/item/ExpiryDateText.kt`, `android/app/src/main/java/com/fridge/manager/domain/item/ItemLots.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase155Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase133Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase134Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/ExpiryDatePickerDialog.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/ItemEditSheet.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/ItemEditRequest.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/AddItemScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/ItemLotSection.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/ShoppingListScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/MonthlyReportCard.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/FamilyAndSettingsScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/MainActivity.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/test/java/com/fridge/manager/ui/main/Phase155PoliciesTest.kt`, `android/app/src/test/java/com/fridge/manager/data/repository/Phase155RepositoryTest.kt`)
- **2026-12-18**: **Phase 154 구현** — 다 먹었어요·폐기 되돌리기(서버 `POST .../items/{item_id}/restore` 24시간 안·같은 가구·마지막 끝냄 활동의 묶음 사용량으로 되살림·`409 ITEM_NOT_RESTORABLE`·활동 `RESTORED`·중복 방지 키, 품목 폐기 활동에 버린 묶음 기록, 마이그레이션 없음; 앱 `되돌리기`·`장보기에 추가` 두 버튼 알림 약 8초·처리한 가구 고정), 수정 시트 `잘못 등록했어요 · 삭제`(확인 창·`DELETE`·Room 제거), 서버 `reset-password <아이디>` 명령(표준 입력·가입 규칙·잠금 해제·리프레시 토큰 폐기), 유통기한 알림 작업 동기화 `403`이면 그 가구 알림 건너뜀, 토큰 갱신 네트워크 오류 때 같은 토큰으로 2번 바로 다시 시도. 서버 SQLite·PostgreSQL 각 481개, Android 892개 통과. (`server/src/routes/items/restore.rs`, `server/src/routes/items.rs`, `server/src/routes/items/lots.rs`, `server/src/idempotency.rs`, `server/src/admin.rs`, `server/src/main.rs`, `server/src/lib.rs`, `server/tests/phase154_restore_reset.rs`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase154Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/UndoSnackbar.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/ItemEditSheet.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/InventoryScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/MainActivity.kt`, `android/app/src/main/java/com/fridge/manager/core/network/ApiService.kt`, `android/app/src/main/java/com/fridge/manager/core/network/TokenRefresher.kt`, `android/app/src/main/java/com/fridge/manager/core/network/AuthNetwork.kt`, `android/app/src/main/java/com/fridge/manager/core/notification/ExpiryCheckWorker.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/test/java/com/fridge/manager/ui/main/Phase154PoliciesTest.kt`, `android/app/src/test/java/com/fridge/manager/data/repository/Phase154RepositoryTest.kt`, `android/app/src/test/java/com/fridge/manager/core/network/Phase154TokenRefreshRetryTest.kt`, `docs/02-architecture/04-api-spec.md`, `docs/03-features/01-auth-and-household.md`, `docs/03-features/02-storage-and-inventory.md`, `docs/03-features/03-expiry-notification.md`, `docs/04-guides/01-backend-setup.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-18**: **Phase 154·155 등록(구현 전)** — AI 추천 외 영역 점검: 다 먹었어요·폐기 되돌리기, 잘못 등록한 품목 삭제, 비밀번호 재설정 명령, 탈퇴 가구 알림 중지, 토큰 갱신 재시도(154) / 유통기한 달력·점 날짜, 수량 직접 입력, 월간 통계 지난 달(155). 구성원 관리 화면·앱 비밀번호 변경은 Stitch 시안·사용자 결정 뒤로 보류. (`docs/01-planning/02-roadmap.md`)
- **2026-12-18**: **Phase 153 구현** — 요리했어요 가구 고정(처리 시작 때 가구를 고정해 재료 처리·서버 기록·`다시 시도`에 사용, 다시 시도 때 가구가 바뀌었으면 `가구가 바뀌어 다시 시도하지 않았어요`), 시트 `재료 처리 없이 기록만`(기록만, 같은 중복 방지 키·가구 고정, `요리 기록을 남겼어요`/`기록하지 못했어요` + `다시 시도` 한 번), 추천 응답 `request_conditions` 선택 필드·카드 조리 시간 `40분(조건보다 김)`. Android 878개 통과. (`android/app/src/main/java/com/fridge/manager/ui/main/Phase153Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/CookedMenuUsageSheet.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/TodayMenuScreen.kt`, `android/app/src/main/java/com/fridge/manager/MainActivity.kt`, `android/app/src/main/java/com/fridge/manager/domain/menu/TodayMenuLogic.kt`, `android/app/src/main/java/com/fridge/manager/core/network/Dtos.kt`, `android/app/src/main/java/com/fridge/manager/domain/model/DomainModels.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/test/java/com/fridge/manager/ui/main/Phase153PoliciesTest.kt`, `android/app/src/test/java/com/fridge/manager/data/repository/Phase153RepositoryTest.kt`, `docs/03-features/05-ai-menu-recommendation.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-18**: **Phase 152 구현** — Phase 145~150 검토 수정(서버·워커): 워커 `lite`·`standard` 합성·수리의 모델 시도마다 남은 시간으로 제한 시간 계산·호출 상한 20회에 1회씩 세기·SDK 재시도 0회(마감 임박 시 다음 모델 건너뜀), 재생성 등급 올리기를 결정 규칙의 허용 등급(`allowed`) 안으로 제한하고 한도·마감 때문에 고른 `lite`는 올리지 않음, 부족→보유로 옮긴 뒤 합계는 남은 재료에 가격이 있으면 남은 재료 최저가 합(Rust·Python 같이), `요리했어요` 고유 위반 시 기존 기록을 200 `already_recorded: true`로, 추천 응답에 `request_conditions`. 서버 SQLite·PostgreSQL 각 472개, 워커 지정 테스트 290개 통과. (`legacy/fastapi-server/app/services/menu_agent.py`·`menu_graph.py`, `server/src/ai/agent.rs`·`schema.rs`, `server/src/routes/menu_preferences.rs`·`menu_recommendations.rs`, 테스트 `server/tests/phase152_review_fixes.rs`·`legacy/fastapi-server/tests/test_phase152_worker_fixes.py`)
- **2026-12-18**: **Phase 152·153 등록(구현 전)** — Phase 145~150 코드 검토 결과: 서버·워커(대체 모델 마감·호출 상한, 등급 올리기 제한, 부족 재료 합계, 요리했어요 동시 요청, `request_conditions` 응답)와 Android(요리했어요 가구 고정·재료 없이 기록, `조건보다 김` 표시). (`docs/01-planning/02-roadmap.md`)
- **2026-12-18**: **Phase 151 구현** — Phase 150 앱 표시: 접힌 카드 제목 옆 메뉴 종류 라벨(`dish_type`, 서버 9종만·`기타`·없음·모르는 값 숨김, 화면 읽기 `메뉴 종류 국물`), 펼친 카드 냉장고 재료 `양 부족 가능`(`insufficient`, 경고 톤)·`이 메뉴로 요리했어요` 해당 재료 기본값 `다 씀`, `fallback_notice`는 기존 안내 띠에 그대로 표시됨 확인. `조건보다 김`은 응답에 이번 추천 요청 조건이 없어 화면 연결 건너뜀(규칙만). Android 861개 통과. (`android/app/src/main/java/com/fridge/manager/ui/main/Phase151Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase144Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/TodayMenuScreen.kt`, `android/app/src/main/java/com/fridge/manager/core/network/Dtos.kt`, `android/app/src/main/java/com/fridge/manager/domain/model/DomainModels.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/test/java/com/fridge/manager/ui/main/Phase151PoliciesTest.kt`, `docs/03-features/05-ai-menu-recommendation.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-18**: **Phase 151 등록(구현 전)** — Phase 150 앱 표시: 메뉴 종류 라벨, 양 부족 재료 표시, 조리 시간 안내. (`docs/01-planning/02-roadmap.md`)
- **2026-12-18**: **Phase 150 구현** — AI 추천 알고리즘 3(워커 LangGraph `policy_filter`·`rerank`·`explain` + Rust `apply_menu_algorithm` 같은 규칙·공유 표): `max_cook_minutes`보다 분명히 긴 메뉴 제외(C > M × 1.2 그리고 C > M + 10, 재생성 사유·안내 `조리 시간이 긴 메뉴 N개를 뺐어요`), 공유 표 `dish_types`로 메뉴 종류 `dish_type`·위 두 메뉴 다양성·모두 같은 종류면 재생성 피드백 `다른 종류도 섞어 주세요`, 보유 재료 양 부족 `insufficient: true`·이유 줄 `양 부족 가능`(`개`/`ea` 묶음), 최근 60일 요리 기록 종류 빈도 `cooked_dish_types`(워커 요청 필드·마지막 동점 처리). 워커 270개(6개 파일)·서버 SQLite·PostgreSQL 각 468개 통과. (`legacy/fastapi-server/app/services/menu_graph.py`, `legacy/fastapi-server/app/services/ingredient_match.py`, `legacy/fastapi-server/app/services/ingredient_rules.json`, `legacy/fastapi-server/app/services/menu_agent.py`, `legacy/fastapi-server/app/schemas/menu_recommendation.py`, `legacy/fastapi-server/app/worker.py`, `legacy/fastapi-server/tests/test_phase150_worker_algo.py`, `server/src/ai/ingredient_rules.json`, `server/src/ai/ingredient_match.rs`, `server/src/ai/menu_history.rs`, `server/src/ai/agent.rs`, `server/src/ai/schema.rs`, `server/src/routes/menu_preferences.rs`, `server/tests/phase150_ai_algorithm3.rs`, `server/tests/ai_py_worker.rs`, `server/tests/phase145_ai_algorithm2.rs`, `docs/03-features/05-ai-menu-recommendation.md`, `docs/02-architecture/04-api-spec.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-18**: **Phase 150 등록(구현 전)** — AI 추천 알고리즘 3(LangGraph 노드 + Rust 같은 규칙): 조리 시간 지키기, 메뉴 종류 다양성(`dish_type`), 양 부족 표시(`insufficient`), 자주 해 먹는 종류 반영. (`docs/01-planning/02-roadmap.md`)
- **2026-12-18**: **Phase 149 구현** — 설정 `AI 메뉴 추천 → 못 먹는 재료` 하위 화면(안내 카드·입력/추가·지우기 칩·`N / 20개`·예시 칩·`마지막 수정`·`저장`, 서버와 같은 정리·20개/50자 검사, 불러오기 실패 `다시 시도`·저장 실패 편집 유지·`422` 문구·나가기 확인, `rememberSaveable`), 추천 조건 창 `못 먹는 재료 N개 적용 중`/`못 먹는 재료 설정` 바로가기, `이 메뉴로 요리했어요` 처리 뒤 서버 기록(처리 하나에 한 번 만든 `Idempotency-Key`, 조용히 한 번 다시 시도 후 포기, `already_recorded` 성공, 서버 `menus` 위치), 서버 `reason_line` 우선. Android 854개 통과. (`android/app/src/main/java/com/fridge/manager/ui/main/Phase149Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/AvoidIngredientsScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/FamilyAndSettingsScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/TodayMenuScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/MainActivity.kt`, `android/app/src/main/java/com/fridge/manager/core/network/ApiService.kt`, `android/app/src/main/java/com/fridge/manager/core/network/Dtos.kt`, `android/app/src/main/java/com/fridge/manager/core/network/ValidationErrorMessages.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/main/java/com/fridge/manager/domain/model/DomainModels.kt`, `android/app/src/test/java/com/fridge/manager/ui/main/Phase149PoliciesTest.kt`, `android/app/src/test/java/com/fridge/manager/data/repository/Phase149RepositoryTest.kt`, `docs/03-features/05-ai-menu-recommendation.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-18**: **Phase 149 등록(구현 전)** — Phase 145 앱 연결: 못 먹는 재료 설정 화면(Stitch 시안), 요리했어요 서버 기록, 서버 `reason_line` 우선. (`docs/01-planning/02-roadmap.md`)
- **2026-12-18**: **Phase 148 구현** — Python 워커 LangGraph 결정 노드 `route_decision`(규칙 표 6행, 기본 비용 0)로 실행 등급 `lite`(합성 1회)·`standard`(레시피 검색 + 합성)·`deep`(감독 에이전트, 가격 조사 없음) 선택, 선택 결정 모델 `AI_DECISION_MODE=model`(재고 3~7개일 때만, `gemini_free` flash-lite → `openai_bulk`, 출력 60토큰·8초, 실패하면 규칙, 사용량 `DECISION`), 가격 조사를 `rerank` 뒤 `price_lookup` 분기로(최종 메뉴 부족 재료 최대 8개, 다이소 → Gemini 검색 1회, 합계 재계산), 쓸 메뉴 2개 미만이면 재생성을 한 등급 위로 1회, 응답 `route` → Rust 로그·`result_json` 메타데이터·`usage_summary.route`. 일별 등급 분포는 건너뜀, Rust `fast` 경로 변경 없음(이유는 항목 결과). 워커 202개(5개 파일)·서버 SQLite·PostgreSQL 각 453개 통과. (`legacy/fastapi-server/app/services/menu_graph.py`, `legacy/fastapi-server/app/services/menu_agent.py`, `legacy/fastapi-server/app/services/ai_quota.py`, `legacy/fastapi-server/app/core/config.py`, `legacy/fastapi-server/app/worker.py`, `legacy/fastapi-server/tests/test_phase148_worker_route.py`, `legacy/fastapi-server/tests/test_ai_worker.py`, `legacy/fastapi-server/tests/test_phase146_worker_graph.py`, `legacy/fastapi-server/tests/ai/test_phase23_pipeline.py`, `legacy/fastapi-server/tests/ai/test_phase24_routing_pipeline.py`, `server/src/ai/worker.rs`, `server/src/ai/agent.rs`, `server/src/ai/quota.rs`, `server/src/ai/schema.rs`, `server/src/routes/menu_recommendations.rs`, `server/tests/ai_py_worker.rs`, `server/tests/phase112_ai.rs`, `server/compose.prod.yml`, `server/.env.example`, `docs/03-features/05-ai-menu-recommendation.md`, `docs/02-architecture/04-api-spec.md`, `docs/04-guides/01-backend-setup.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-18**: **Phase 148 등록(구현 전)** — 사용자 제안: LangGraph 결정 노드(`route_decision`, 기본 규칙·선택 결정 모델)로 실행 등급(`lite`/`standard`/`deep`) 선택, 가격 조사를 검증 뒤 부족 재료가 있을 때만, 실패 시 한 등급 올리기 1회, `route` 기록. (`docs/01-planning/02-roadmap.md`)
- **2026-12-18**: **Phase 147 구현** — 요리했어요 `다시 시도`(및 앞선 시도가 연결 오류 뒤 동기화 못 한 경우)는 목록 동기화 먼저·실패하면 보내지 않고 `연결을 확인한 뒤 다시 시도해 주세요.`, 시트는 시작했을 때만 닫고 처리 중이면 `이미 처리 중이에요.`, 추천 이유 줄 D-day를 냉장고 품목 이름·`matched_item_id`로 찾고 짧은 AI 재료 이름 표시, 등록 기록 세션 세대로 로그아웃 뒤 늦은 쓰기 버림. Android 824개 통과. (`android/app/src/main/java/com/fridge/manager/ui/main/Phase147Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase143Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/TodayMenuScreen.kt`, `android/app/src/main/java/com/fridge/manager/core/datastore/ItemRegistrationHistory.kt`, `android/app/src/test/java/com/fridge/manager/ui/main/Phase147PoliciesTest.kt`, `docs/03-features/05-ai-menu-recommendation.md`, `docs/03-features/02-storage-and-inventory.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-18**: **Phase 147 등록(구현 전)** — Phase 142~144 코드 검토 결과: Android 4건(요리했어요 재시도 중복 차감·시트 닫힘, 추천 이유 D-day, 로그아웃 뒤 등록 기록)은 Phase 147, 서버 매칭 오판·부족→보유 재매칭 보수화는 Phase 146 항목으로 추가. (`docs/01-planning/02-roadmap.md`)
- **2026-12-18**: **Phase 146 구현** — 추천 알고리즘을 Python 워커 LangGraph 그래프 노드로(`prioritize_inventory → build_context → generate → verify_and_match → policy_filter → (쓸 메뉴 2개 미만이면 뺀 이유를 알려 재생성 1회) → rerank → explain`, Phase 148용 `route` 예약), Rust→워커 요청 `recent_menus`·`recently_cooked`·`avoid_ingredients`·재고 행 `urgency_score`·`opened`·`storage_type`(응답 `reason_line`·`expiring_used_count`는 Rust가 다시 계산), 공유 매칭 표 `ingredient_rules.json`(Rust·Python 동일 확인 테스트), 낱말·끝·앞 일치 오판 수정·금지 쌍 3개 추가, 부족→보유 85점 이상·필요량 확인·합계 차감, 운영 기본(워커 꺼짐) 유지. 서버 SQLite·PostgreSQL 각 447개, 워커 163개 통과. (`legacy/fastapi-server/app/services/menu_graph.py`, `legacy/fastapi-server/app/services/ingredient_match.py`, `legacy/fastapi-server/app/services/ingredient_rules.json`, `legacy/fastapi-server/app/services/menu_agent.py`, `legacy/fastapi-server/app/worker.py`, `legacy/fastapi-server/app/schemas/menu_recommendation.py`, `legacy/fastapi-server/tests/test_phase146_worker_graph.py`, `legacy/fastapi-server/tests/ai/test_langgraph_pipeline.py`, `server/src/ai/ingredient_rules.json`, `server/src/ai/ingredient_match.rs`, `server/src/ai/agent.rs`, `server/src/ai/menu_history.rs`, `server/tests/phase146_langgraph_matching.rs`, `server/tests/ai_py_worker.rs`, `server/tests/phase142_ai_algorithm.rs`, `server/tests/ai_menu_agent.rs`, `docs/03-features/05-ai-menu-recommendation.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-18**: **Phase 146 등록(구현 전)** — 사용자 요청으로 추천 알고리즘을 LangGraph 그래프 중심으로: 단계별 노드(긴급도·문맥·생성·매칭·정책 필터·재정렬·이유), 쓸 메뉴 부족 시 조건 분기 재생성 1회, Rust→워커 요청 확장, Rust·Python 같은 매칭 표(JSON). (`docs/01-planning/02-roadmap.md`)
- **2026-12-18**: **Phase 145 구현** — AI 추천 알고리즘 2(서버): 최근 7일 추천 메뉴(15개)를 프롬프트 `최근 추천한 메뉴(피하기)`로 넣고 결과에서 같거나 거의 같은 이름은 뒤로·3일 안 `요리했어요` 메뉴는 더 뒤로, 메뉴별 서버 추천 이유 `reason_line`(40자), 가구 못 먹는 재료 `GET/PUT /households/{id}/menu-preferences`(20개·50자)·요청 제외 재료와 합쳐 프롬프트·Phase 142 매칭으로 메뉴 제외·안내, `요리했어요` 기록 `POST .../menu-recommendations/{rid}/menus/{index}/cooked`(같은 날 같은 메뉴 한 번, 중복 방지 키, 180일 보존), 마이그레이션 `0019_add_menu_prefs_cooked`. Python 워커 요청은 그대로(Phase 146). 서버 SQLite·PostgreSQL 각 434개 통과. (`server/src/ai/menu_history.rs`, `server/src/routes/menu_preferences.rs`, `server/src/ai/agent.rs`, `server/src/ai/schema.rs`, `server/src/routes/menu_recommendations.rs`, `server/src/idempotency.rs`, `server/src/services/retention.rs`, `server/src/services/household_lock.rs`, `server/src/jobs.rs`, `server/src/db/migrate.rs`, `server/migrations/{postgres,sqlite}/0019_add_menu_prefs_cooked.sql`, `server/tests/phase145_ai_algorithm2.rs`, `docs/03-features/05-ai-menu-recommendation.md`, `docs/02-architecture/04-api-spec.md`, `docs/02-architecture/03-database-erd.md`, `docs/04-guides/01-backend-setup.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-18**: **Phase 145 등록(구현 전)** — AI 추천 알고리즘 2: 최근 메뉴 반복 회피, 서버가 만든 추천 이유(`reason_line`), 가구 못 먹는 재료 저장·강제 제외(마이그레이션 `0019`), 요리했어요 기록. (`docs/01-planning/02-roadmap.md`)
- **2026-12-18**: **Phase 144 구현** — 펼친 메뉴 카드 `이 메뉴로 요리했어요` 바텀시트(맞춰진 냉장고 재료 임박 먼저·기본 양념 제외, `다 씀`·`일부 씀` 남은 양 스테퍼, `재료 N개 사용 처리` — 다 씀은 소비, 일부 씀은 최신 수량 기준 `quantity_delta`, 차례 처리·실패한 재료만 `다시 시도`), 등록 탭 `자주 등록한 품목` 칩(가구별 기기 등록 기록 90일 횟수 → 최근 순, 최대 8개), `구매한 N개 냉장고에 넣기` 품목별 장소(같은 이름 지난번 장소)·선택 유통기한(지난 날짜 확인). Android 810개 통과. (`android/app/src/main/java/com/fridge/manager/ui/main/Phase144Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/CookedMenuUsageSheet.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/TodayMenuScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/AddItemScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/ShoppingListScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/AddItemDraftState.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/core/datastore/ItemRegistrationHistory.kt`, `android/app/src/main/java/com/fridge/manager/MainActivity.kt`, `android/app/src/test/java/com/fridge/manager/ui/main/Phase144PoliciesTest.kt`, `docs/03-features/05-ai-menu-recommendation.md`, `docs/03-features/02-storage-and-inventory.md`, `docs/03-features/04-shopping-list.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-18**: **Phase 144 등록(구현 전)** — 새 흐름 3가지(Stitch 시안 먼저): 이 메뉴로 요리했어요(재료 한 번에 사용 처리), 등록 화면 자주 등록한 품목 칩, 장보기→냉장고 품목별 장소·유통기한. (`docs/01-planning/02-roadmap.md`)
- **2026-12-18**: **Phase 143 구현** — 접힌 메뉴 카드 `임박 재료 활용 · 두부 D-1, 우유 D-2`(서버 `expiring_used_count` 선택 반영), 부족 재료 장보기 메모 `된장찌개용 · 200g · 이마트 1,980원`·알림 `장보기 보기`, 추천 조건 가구별 저장·조건 창 순서 정리·`고급 설정` 접기·`이 조건으로 추천받기 (오늘 N회 남음)` 바로 추천, 펼친 카드 순서(재료 → 장보기 → 레시피·영상 한 줄), 용어 통일(`다 먹었어요`·`일부 먹음`·`유통기한 다른 병 추가`·`임박·만료 N`), 임박 재료 띠·빈 냉장고 안내, AI 답 클립보드 확인 카드. Android 793개 통과. (`android/app/src/main/java/com/fridge/manager/ui/main/Phase143Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/TodayMenuScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/TodayMenuPhase23Components.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/AiItemImportSection.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/AddItemDraftState.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase94Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase92Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/MainActivity.kt`, `android/app/src/main/java/com/fridge/manager/core/datastore/AiMenuPreferences.kt`, `android/app/src/main/java/com/fridge/manager/core/network/Dtos.kt`, `android/app/src/main/java/com/fridge/manager/domain/model/DomainModels.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/main/java/com/fridge/manager/domain/item/ConsumePresets.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/InventoryScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/AddItemScreen.kt`, `android/app/src/test/java/com/fridge/manager/ui/main/Phase143PoliciesTest.kt`, `docs/03-features/05-ai-menu-recommendation.md`, `docs/03-features/02-storage-and-inventory.md`, `docs/03-features/04-shopping-list.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-18**: **Phase 143 등록(구현 전)** — 화면 UX 검토(기존 화면 수정분): 왜 이 메뉴인지, 부족 재료 장보기 메모·바로가기, 추천 조건 저장·정리, 카드 순서, 용어 통일, 임박 재료 띠·빈 냉장고, AI 답 붙여넣기. (`docs/01-planning/02-roadmap.md`)
- **2026-12-18**: **Phase 142 구현** — AI 추천 알고리즘 1: 긴급도 점수 재고 정렬(개봉일·보관 장소 유형, 개봉 +15·냉동 −30)과 기한 지난 품목 제외·`확인 필요` 안내, 프롬프트 `urgent`·`opened`, 임박 재료(D≤3) 사용 서버 재계산·`expiring_used_count`·메뉴 재정렬, 재료 이름 정규화·동의어·금지 쌍 새 모듈, LLM `matched_item_id` 이름 확인, 부족 재료 보유로 옮김·비용 재계산, 기본 양념 16종. 서버 SQLite·PostgreSQL 각 415개 통과. (`server/src/ai/ingredient_match.rs`, `server/src/ai/agent.rs`, `server/src/ai/schema.rs`, `server/src/routes/menu_recommendations.rs`, `server/tests/phase142_ai_algorithm.rs`, `server/tests/ai_menu_agent.rs`, `server/tests/ai_menu_api.rs`, `docs/03-features/05-ai-menu-recommendation.md`, `docs/02-architecture/04-api-spec.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-18**: **Phase 142 등록(구현 전)** — AI 추천 알고리즘 1: 긴급도 점수 재고 정렬(기한 지난 품목 분리), 임박 재료 사용 서버 재계산·메뉴 재정렬, 재료 이름 정규화·동의어·부족 재료 재매칭. (`docs/01-planning/02-roadmap.md`)
- **2026-12-16**: **Phase 141 구현** — 미사용 업로드 정리 후보 조회 `NOT EXISTS` 두 개, 마이그레이션 `0018_add_items_finished_ix`(끝난 품목 목록·월별 통계 식 인덱스 `ix_items_household_status_finished`, AI 진행 중 작업 부분 인덱스 `ix_menu_recommendations_running`), 장소 하위까지 삭제 시 품목 잠금·삭제에 가구 조건. 서버 SQLite·PostgreSQL 각 398개 통과. (`server/src/services/media.rs`, `server/src/routes/locations.rs`, `server/src/db/migrate.rs`, `server/migrations/{postgres,sqlite}/0018_add_items_finished_ix.sql`, `server/tests/phase141_indexes.rs`, `server/tests/media_uploads.rs`, `docs/02-architecture/03-database-erd.md`, `docs/04-guides/01-backend-setup.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-16**: **Phase 141 등록(구현 전)** — DB 인덱스·쿼리 점검: 미사용 업로드 정리 `NOT EXISTS`, 끝난 품목 목록·월별 통계 인덱스(마이그레이션 `0018`), AI 진행 중 작업 부분 인덱스, 장소 삭제 가구 조건. (`docs/01-planning/02-roadmap.md`)
- **2026-12-16**: **Phase 140 구현** — 등록 중 앱이 종료돼 되살린 초안은 `직전 등록이 끝났는지 냉장고에서 확인한 뒤 다시 등록하세요.` 안내·등록 중복 방지 키(10분 안) 복원, Phase 116 추가 창은 결과를 기다리다 종료됐으면 `직전 저장이 끝났는지 확인한 뒤 다시 저장하세요.`, 품목 수정 시트 기준값 `rememberSaveable`(`ItemEditFieldsSaver`)·저장 추적(`item-update:<id>`), AI 공유 사본 경로 복원·정리, 사진 빠짐 안내, 이름 수정 창·폐기 확인·장소 삭제 두 번째 확인·건너뛰기 확인 `rememberSaveable`. Android 770개 통과. (`android/app/src/main/java/com/fridge/manager/ui/main/Phase140Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase138Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase116Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase94Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/AddItemDraftState.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/ItemEditRequest.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/ItemEditSheet.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/SaveResultEffect.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/CategoryManagementSheet.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/StorageLocationManagementSheet.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/AiItemImportSection.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/InventoryScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/ShoppingListScreen.kt`, `android/app/src/test/java/com/fridge/manager/ui/main/Phase140PoliciesTest.kt`, `docs/03-features/02-storage-and-inventory.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-16**: **Phase 140 등록(구현 전)** — 앱 종료 뒤 복원 점검: 등록 중 종료 시 중복 등록 안내, 수정 시트 기준값 보존·저장 추적, AI 공유 사본 정리·사진 빠짐 안내, 작은 화면 상태. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 139 구현** — 수량 차이·`amount` 소비 연결 오류는 `다시 시도` 대신 목록 다시 받기·수량 확인 안내(`ActionRetryPolicy`), 중복 방지 키 10분 유효(등록 탭 키 포함)·창을 성공 없이 닫거나 목록을 다시 받으면 버림·`Idempotent-Replayed: true` 응답은 넣지 않고 목록 다시 받기, `냉장고에 넣기` `409 SHOPPING_ITEM_ALREADY_MOVED`는 실제로 사라진 항목만 옮긴 것으로 세고 나머지는 실패 안내, 사진 올리기만 호출 전체 시간 제한 120초. Android 760개 통과. (`android/app/src/main/java/com/fridge/manager/ui/main/Phase139Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase138Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase116Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/core/network/IdempotentReplay.kt`, `android/app/src/main/java/com/fridge/manager/core/network/CallTimeoutTag.kt`, `android/app/src/main/java/com/fridge/manager/core/network/ApiService.kt`, `android/app/src/main/java/com/fridge/manager/core/di/AppModule.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/main/java/com/fridge/manager/MainActivity.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/ItemLotSection.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/ShoppingListScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/StorageLocationManagementSheet.kt`, `android/app/src/test/java/com/fridge/manager/ui/main/Phase139PoliciesTest.kt`, `android/app/src/test/java/com/fridge/manager/data/repository/Phase139RepositoryTest.kt`, `docs/03-features/02-storage-and-inventory.md`, `docs/03-features/04-shopping-list.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 139 등록(구현 전)** — Phase 136~138 회귀 검토: 수량 차이 다시 시도 이중 적용, 오래 남은 중복 방지 키, 이미 옮김 409 부분 실패, 사진 업로드 시간 제한. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 138 구현** — 생성 요청 `Idempotency-Key`(제출 단위 키, 다시 시도는 같은 키·등록은 올린 사진 키 재사용, `409 IDEMPOTENCY_IN_PROGRESS` 안내), `냉장고에 넣기` 시간 초과 동기화·`409 SHOPPING_ITEM_ALREADY_MOVED` 성공 처리, 오프라인 상단 띠·쓰기 바로 안내, `5xx`·생성 `504` 문구, 품목 동작 진행 중 막기·수량 진행 표시·연결 오류 `다시 시도`, 메인 클라이언트 `callTimeout` 45초, 카테고리·장소 삭제 `404` 성공, AI 추천 요청 시간 초과 뒤 진행 중 작업 이어 보기. Android 741개 통과. (`android/app/src/main/java/com/fridge/manager/ui/main/Phase138Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/AddItemDraftState.kt`, `android/app/src/main/java/com/fridge/manager/core/network/ApiService.kt`, `android/app/src/main/java/com/fridge/manager/core/network/NetworkErrorMessages.kt`, `android/app/src/main/java/com/fridge/manager/core/di/AppModule.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/main/java/com/fridge/manager/MainActivity.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/ConnectionStatusBanner.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/InventoryScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/ShoppingListScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/CategoryManagementSheet.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/StorageLocationManagementSheet.kt`, `android/app/src/test/java/com/fridge/manager/ui/main/Phase138PoliciesTest.kt`, `android/app/src/test/java/com/fridge/manager/data/repository/Phase138RepositoryTest.kt`, `docs/04-guides/02-android-setup.md`, `docs/03-features/02-storage-and-inventory.md`, `docs/03-features/04-shopping-list.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 138 등록(구현 전)** — 약한 네트워크 쓰기(앱): 중복 방지 키 전송, 냉장고에 넣기 시간 초과 동기화, 오프라인 표시, 서버 장애 문구, 품목 동작 진행·다시 시도, 전체 시간 제한, 삭제 404, AI 추천 이어 보기. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 137 구현** — 생성 요청 중복 방지 키(`Idempotency-Key`, 품목 등록·묶음 추가·묶음 일부 개봉·장보기 추가·장소 추가; 같은 키 재요청은 처음 응답 + `Idempotent-Replayed: true`, 처리 중 `409 IDEMPOTENCY_IN_PROGRESS`, 다른 요청 `422 IDEMPOTENCY_KEY_REUSED`, 실패 응답은 저장 안 함), 새 표 `idempotency_keys`(마이그레이션 `0017_add_idempotency_keys`)·설정 `IDEMPOTENCY_KEY_RETENTION_HOURS`(24)·주기 정리, AI 추천 비동기 요청은 5분 안의 진행 중 작업 재사용(한도 다시 차감 안 함). 서버 SQLite·PostgreSQL 각 391개 통과. (`server/src/idempotency.rs`, `server/src/lib.rs`, `server/src/config.rs`, `server/src/jobs.rs`, `server/src/db/migrate.rs`, `server/migrations/{postgres,sqlite}/0017_add_idempotency_keys.sql`, `server/src/routes/menu_recommendations.rs`, `server/tests/phase137_idempotency.rs`, `server/.env.example`, `docs/02-architecture/04-api-spec.md`, `docs/02-architecture/03-database-erd.md`, `docs/04-guides/01-backend-setup.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 137 등록(구현 전)** — 약한 네트워크 쓰기(서버): 생성 요청 중복 방지 키, AI 추천 진행 중 작업 재사용. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 136 구현** — 품목 `PATCH` `quantity_delta`(앱 수량 −/+는 차이만 전송), 끝난 품목 수량·기한 수정 `409 ITEM_NOT_ACTIVE`·앱 수정·수량·이동 다시 받기, 장소·카테고리·위치 설정 바뀐 칸만 전송(위치 설정 `partial`), `−`로 마지막 하나는 보이던 수량만 소비. (`server/src/routes/items.rs`, `server/src/routes/items/lots.rs`, `server/src/routes/households.rs`, `server/tests/phase136_concurrency.rs`, `server/tests/item_lots.rs`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase136Policies.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/InventoryScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/FamilyAndSettingsScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/StorageLocationManagementSheet.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/CategoryManagementSheet.kt`, `docs/02-architecture/04-api-spec.md`, `docs/03-features/06-item-lots.md`, `docs/03-features/01-auth-and-household.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 136 등록(구현 전)** — 두 기기 동시 수정 검토: 수량 −/+ 차이 전송, 끝난 품목 수량·기한 수정 거절, 장소·카테고리·위치 설정 바뀐 칸만 전송, 마지막 하나 다 먹음 수량. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 135 구현** — 사진 할당량은 사용 중(`ACTIVE`) 품목만 셈, 늦게 끝난 AI 공유 사본은 초기화·다시 고르기 뒤 붙이지 않고 삭제. (`server/src/services/media.rs`, `server/tests/phase129_abuse.rs`, `android/app/src/main/java/com/fridge/manager/ui/main/AddItemDraftState.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `docs/02-architecture/04-api-spec.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 135 등록(구현 전)** — Phase 128~134 회귀 검토: 사진 할당량이 끝난 품목까지 셈, 늦게 뜨는 AI 공유 창. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 134 구현** — Android: `유통기한 다른 병 추가`·묶음 `수정` 창과 품목 `수정` 시트(묶음 1개 이하)에서 기한을 오늘(KST)보다 이전 날짜로 정하면 저장 전 `이미 지난 날짜예요` 확인(`날짜 고치기`·`그대로 저장`, Phase 133 판정 재사용, 바꾸지 않은 지난 날짜는 묻지 않음, 저장 추적·진행 중 막기 유지). JVM 테스트 4개 추가(전체 704개). (`android/app/src/main/java/com/fridge/manager/ui/main/Phase134Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/ItemLotSection.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/ItemEditSheet.kt`, `android/app/src/test/java/com/fridge/manager/ui/main/Phase134PoliciesTest.kt`, `docs/03-features/06-item-lots.md`, `docs/03-features/02-storage-and-inventory.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 134 등록(구현 전)** — Phase 133 보류분: 묶음 추가·수정 창과 품목 수정 시트의 지난 날짜 확인. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 133 구현** — Android: AI 프롬프트에 제조일자·생산일·포장일·로트 번호 구분과 `제조일로부터 N개월` 계산, 지난 날짜면 다시 확인·확실하지 않으면 `null`·memo에 제조일 규칙 추가. AI 가져오기에서 오늘(KST)보다 이전 기한은 채우지 않고 `기한 없음`으로 두고 안내·`이 날짜 그대로 쓰기`(품목마다, 저장 상태 보존). `등록하기`·`기존 품목에 묶음 추가` 전에 지난 날짜(추가 묶음 포함)면 `이미 지난 날짜예요` 확인. JVM 테스트 5개 추가(전체 692개). (`android/app/src/main/java/com/fridge/manager/ui/main/Phase133Policies.kt`, `android/app/src/main/java/com/fridge/manager/domain/item/AiItemImport.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/AddItemDraftState.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase94Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/AddItemScreen.kt`, `android/app/src/test/java/com/fridge/manager/ui/main/Phase133PoliciesTest.kt`, `android/app/src/test/java/com/fridge/manager/domain/item/AiItemImportTest.kt`, `docs/03-features/02-storage-and-inventory.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 133 등록(구현 전)** — 사용자 제보(기한 많이 남은 올리브유가 `D+839 만료`): AI 프롬프트 제조일자 구분, AI 가져오기 지난 날짜 확인, 등록 시 지난 날짜 확인. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 132 구현** — Android: 품목 `수정` 시트에 `유통기한 다른 병 추가`(상세 시트와 같은 묶음 추가 창·콜백·`lot-add:<itemId>` 저장 추적, 보관 중 품목만, 묶음 50개면 끄고 안내), 성공 뒤 시트 유지·새 품목 값으로 수량·기한 입력과 비교 기준 맞춤(그동안·묶음 2개 이상이면 수량·기한 안 보냄), 잠긴 품목에 합계·대표 기한과 묶음별 관리 안내, 상세 시트 묶음 1개로 접혀 있어도 `유통기한 다른 병 추가` 바로 표시, `묶음 추가` 버튼·창 제목을 `유통기한 다른 병 추가`로. JVM 테스트 8개 추가(전체 695개). (`android/app/src/main/java/com/fridge/manager/ui/main/Phase132Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/ItemEditSheet.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/ItemLotSection.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/InventoryScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/test/java/com/fridge/manager/ui/main/Phase132PoliciesTest.kt`, `docs/03-features/06-item-lots.md`, `docs/03-features/02-storage-and-inventory.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 132 등록(구현 전)** — 사용자 요청: 품목 수정 시트에서 유통기한이 다른 병(묶음) 추가, 상세 시트에서도 바로 보이게. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 131 구현** — Android: 등록·묶음 추가 성공 뒤 `냉장고` 탭으로 이동(AI 대기열에 다음 품목이 채워지면 머묾, 뷰모델 이동 요청 번호), 장소 탭 `전체`를 `임박` 뒤 맨 끝으로(처음 표시 때 안 보이면 끝으로 이동), `AI로 자동 채우기`에 `사진 찍고 AI에 보내기`·`앨범 사진으로 AI에 보내기` — 한 장으로 품목 사진(Phase 108 압축)과 챗봇 공유(원본 사본 `cache/ai_share`, 프롬프트 클립보드·`ACTION_SEND`)를 함께, 답을 채워도 사진 유지, `대기열 품목에도 같은 사진 쓰기`(기본 켬), 사본은 대기열 끝·초기화·하루 지난 파일 정리. JVM 테스트 11개 추가(전체 687개). (`android/app/src/main/java/com/fridge/manager/ui/main/Phase131Policies.kt`, `android/app/src/main/java/com/fridge/manager/core/media/AiShareFiles.kt`, `android/app/src/main/java/com/fridge/manager/core/media/ImageCompressor.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/AddItemDraftState.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/MainActivity.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/AiItemImportSection.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/ItemPhotoPicker.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/AddItemScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/InventoryScreen.kt`, `android/app/src/main/res/xml/file_paths.xml`, `android/app/src/test/java/com/fridge/manager/ui/main/Phase131PoliciesTest.kt`, `android/app/src/test/java/com/fridge/manager/ui/main/Phase131ShareIntentTest.kt`, `docs/03-features/02-storage-and-inventory.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 131 등록(구현 전)** — 사용자 요청: 등록 뒤 냉장고 탭으로 이동(AI 대기열이 남으면 머묾), 장소 탭 `전체`를 맨 뒤로, AI 등록 시 사진을 한 번만 찍어 품목 사진과 챗봇 공유에 함께 사용. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 130 구현** — Android 접근성: 버튼·입력 행 최소 높이·안내 문구 한 줄 말줄임, 밝은 배경용 상태·탐색 표시줄, 카테고리 칩 글자 기본·보조 글자색, 글꼴 1.3배 이상 목록 행 배지·칩 다음 줄, 체크·라디오 행 토글·선택 역할, 장소 탭·칩 선택 상태, 하단 탭 알림 점 상태 설명·글자 한 줄, 등록 입력란 이름, 구역 제목·48dp 누름 영역. JVM 테스트 4개 추가(전체 676개). 큰 글꼴 화면 테스트는 보류. (`android/app/src/main/java/com/fridge/manager/ui/main/Phase130Policies.kt`, `android/app/src/main/java/com/fridge/manager/MainActivity.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/InventoryScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/AddItemScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/ShoppingListScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/TodayMenuScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/TodayMenuPhase23Components.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/TodayMenuPhase24Components.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/ItemLotSection.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/FamilyAndSettingsScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/AuthOnboardingScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/LaunchConnectionGateScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/ItemEditSheet.kt`, `android/app/src/test/java/com/fridge/manager/ui/main/Phase130PoliciesTest.kt`, `docs/04-guides/02-android-setup.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 130 등록(구현 전)** — Android 접근성 점검: 큰 글꼴에서 잘리는 버튼·입력란, 다크 모드 상태 표시줄, 카테고리 글자 대비, 목록 행 배치, 행·체크 중복 초점, 칩 선택 상태, 하단 탭 알림 점, 입력란 이름, 제목·작은 누름 영역. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 129 구현** — 사진 업로드 주소 발급 IP당 분당 20회·가구당 미사용 키 20개(`409 MEDIA_UPLOAD_LIMIT_REACHED`)·사진 있는 품목 2000개(`409 MEDIA_QUOTA_EXCEEDED`), 미사용 키 정리 500개씩, 활동 기록·처리 완료 의견 365일 보존 정리(500행씩), 동시 요청 상한 64(`503 SERVER_BUSY`, `/health` 제외)·PostgreSQL 연결 대기 10초·`/health` DB 확인 5초 캐시, 사용자당 리프레시 토큰 20개(상한 폐기 토큰 재사용은 `401`만). 서버 SQLite·PostgreSQL 각 365개 통과. (`server/src/routes/items.rs`, `server/src/services/media.rs`, `server/src/services/retention.rs`, `server/src/jobs.rs`, `server/src/lib.rs`, `server/src/routes/health.rs`, `server/src/routes/auth.rs`, `server/src/config.rs`, `server/tests/phase129_abuse.rs`)
- **2026-12-15**: **Phase 129 등록(구현 전)** — 남용 방지 2: 사진 업로드 할당량, 정리 작업 확대(활동·의견), 동시 요청 상한·상태 확인 캐시, 리프레시 토큰 상한. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 128 구현** — 장소 가구당 200개(`409 LOCATION_LIMIT_REACHED`)·깊이 5단계(`409 LOCATION_DEPTH_LIMIT`, 생성·상위 변경·삭제 `move`, 상한 전 데이터는 더 깊어질 때만 거절), 경로·트리 계산 반복문, `ACTIVE` 품목 가구당 2000개(`409 ITEM_LIMIT_REACHED`, 되살리기 포함, `Items` 가구 잠금), `ACTIVE` 묶음 품목당 50개(`409 LOT_LIMIT_REACHED`, 묶음 추가·합치기·일부 개봉), 카테고리 가구당 100개(기본 포함, `409 CATEGORY_LIMIT_REACHED`), 활성 초대 코드 가구당 10개(넘으면 가장 오래된 코드 폐기), 끝난 상태 품목 목록 최근 500개. SQLite·PostgreSQL 각 370개 통과. (`server/src/routes/locations.rs`, `server/src/services/locations.rs`, `server/src/routes/items.rs`, `server/src/routes/items/lots.rs`, `server/src/routes/shopping_items.rs`, `server/src/routes/categories.rs`, `server/src/routes/households.rs`, `server/src/services/household_lock.rs`, `server/tests/phase128_limits.rs`, `docs/02-architecture/04-api-spec.md`, `docs/03-features/01-auth-and-household.md`, `docs/03-features/02-storage-and-inventory.md`, `docs/03-features/06-item-lots.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 128 등록(구현 전)** — 남용 방지 1: 장소 개수·깊이, 품목·묶음·카테고리·초대 코드 상한, 끝난 품목 목록 상한. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 127 구현** — E2E 스크립트의 리프레시 재사용 검사를 Phase 76 유예 규칙(유예 안 재사용은 200 재발급)과 맞춤. 로컬 SQLite 서버에서 73/73 통과. (`scripts/e2e_api.py`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 127 등록(구현 전)** — 로컬 E2E(73개 중 72개 통과): 리프레시 재사용 기대값을 Phase 76 유예 규칙과 맞춤. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 126 구현** — `http://…:80` https 올림에서 이중 인코딩 제거, 워커 실패 로그에서 출력 검증 오류 요약 생략, ssh `ServerAliveCountMax` 10, Phase 123 중복 키 문구 정정. (`android/app/src/main/java/com/fridge/manager/core/network/UrlSafety.kt`, `legacy/fastapi-server/app/worker.py`, `.github/workflows/deploy-android-apk.yml`, `.github/workflows/deploy-server.yml`, `.github/workflows/setup-oci-backup.yml`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 126 등록(구현 전)** — Phase 123~125 회귀 검토: 80 포트 제거 시 이중 인코딩, 워커 실패 로그의 모델 출력, ssh 유지 시간, 중복 키 기록 문구. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 125 구현** — APK 배포를 main·main에 포함된 `v*` 태그로 제한, 작업 시간 제한·ssh 연결 유지 설정, 서명 비밀번호 `-P` 인자 제거, 체크아웃 토큰 미보관, APK 작업 SSH 키를 VM 배포 직후 삭제. (`.github/workflows/deploy-android-apk.yml`, `.github/workflows/deploy-server.yml`, `.github/workflows/setup-oci-backup.yml`, `docs/04-guides/02-android-setup.md`)
- **2026-12-15**: **Phase 125 등록(구현 전)** — GitHub 워크플로 검토: APK 배포 브랜치 제한, 작업 시간 제한·ssh 유지, 서명 비밀번호 인자, 체크아웃 토큰, SSH 키 정리 시점. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 124 구현** — 다이소 호출을 스트리밍으로 읽으며 256KB·전체 시간 상한, 워커 이미지의 `chown -R` 계층 제거, 실행당 LLM 호출 20회 상한(`AI_RECURSION_LIMIT`), 마감 없는 요청에 기본 마감(2 × `AI_MENU_TIMEOUT_SECONDS`), 실패 로그는 예외 종류·가린 요약만(추적은 DEBUG)·진단 모델 이름은 실제 버킷 모델, 운영 `AI_MENU_MODE=stub` 기동 경고, 본문 읽기 중 연결 끊김은 `499`로 조용히 처리. (`legacy/fastapi-server/app/services/daiso_mcp_client.py`, `legacy/fastapi-server/app/services/menu_agent.py`, `legacy/fastapi-server/app/worker.py`, `legacy/fastapi-server/Dockerfile.worker`, `legacy/fastapi-server/tests/test_ai_worker.py`, `legacy/fastapi-server/tests/ai/test_menu_agent_unit.py`, `server/src/config.rs`, `docs/04-guides/03-testing-strategy.md`, `docs/03-features/05-ai-menu-recommendation.md`)
- **2026-12-15**: **Phase 124 등록(구현 전)** — Python AI 워커 검토: 다이소 호출 전체 시간·크기 상한, 이미지 계층 크기, 실행당 호출 수 상한, 기본 마감, 모델 출력 로그, 운영 stub 경고, 연결 끊김 로그. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 123 구현** — 수정 시트 새 사진 캐시 파일을 회전(Android 10+) 중에 지우지 않음, 처리 안 된 중복 키 충돌을 warn으로 기록, 사진 전용 디스패처(호스트당 6개), `http://…:80`을 https로 올릴 때 포트 제거. (`android/app/src/main/java/com/fridge/manager/core/media/EditSheetPhotoFiles.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/ItemEditSheet.kt`, `android/app/src/main/java/com/fridge/manager/core/di/AppModule.kt`, `android/app/src/main/java/com/fridge/manager/core/network/UrlSafety.kt`, `server/src/error.rs`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 123 등록(구현 전)** — Phase 116~121 회귀 검토: 회전 시 수정 시트 새 사진 삭제, 처리 안 된 중복 키 로그, 사진 요청 동시 한도, https 올림 포트. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 122 구현** — 문서를 코드와 맞춤(코드 변경 없음): API 명세 동기 AI 오류 상세(`stage`·`elapsed_ms`)·공통 오류 예시·부족 재료 이름 제어 문자(Phase 116 공백 치환)·`move-to-inventory` 1~50개·`AI_RATE_LIMITED` 판정·`NO_MENU_FOUND`·빠진 오류 코드(`MENU_RECOMMENDATION_NOT_FOUND`·`INVALID_INBOX_KEY`·`CATEGORY_CODE_GENERATION_FAILED`)·Phase 112·116·119 변경 이력·표에 붙은 목록 줄, 인증 문서 잠금 남은 시간(Phase 111), 장보기 문서 표 정리, `.env.example` 워커 `LOG_LEVEL`·`MEDIA_MAX_*` 주석, Android `targetSdk` 36, 테스트 전략 단위 77·통합 278·마이그레이션 `0016`·Phase 115 Android 병합 후 622·Phase 111 서버 기록. (`docs/02-architecture/04-api-spec.md`, `docs/03-features/01-auth-and-household.md`, `docs/03-features/04-shopping-list.md`, `server/.env.example`, `docs/04-guides/02-android-setup.md`, `docs/04-guides/03-testing-strategy.md`, `docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 122 등록(구현 전)** — Phase 100~120 문서·코드 대조: API 명세 AI 오류 상세·재료 이름 규칙·이동 개수 한도·빠진 오류 코드, 잠금 남은 시간, 환경 변수 예시, Android `targetSdk`, 테스트 수 표. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 121 구현** — Android 보안 소품목: 초대 코드 민감 클립(`ClipDescription.EXTRA_IS_SENSITIVE`, 이전 버전은 문자열 키), 외부 링크 `http`→`https`로 올려서 열기(그 밖의 스킴 거절), 영상 플레이어 페이지 이동은 YouTube 도메인만·그 밖은 누른 경우 외부 브라우저(하위 리소스는 기존 허용 목록), 로그아웃 상태 인증 화면 `FLAG_SECURE`, 유통기한 알림 `VISIBILITY_PRIVATE`·품목 이름 없는 공개 버전, 릴리스 R8 `android.util.Log` v·d·i·w 제거. JVM 테스트 7개 추가(전체 671개). (`android/app/src/main/java/com/fridge/manager/ui/main/Phase121Policies.kt`, `android/app/src/main/java/com/fridge/manager/core/clipboard/SensitiveClipboard.kt`, `android/app/src/main/java/com/fridge/manager/core/network/UrlSafety.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase115Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/FamilyAndSettingsScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/TodayMenuScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/TodayMenuPhase23Components.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/AuthOnboardingScreen.kt`, `android/app/src/main/java/com/fridge/manager/core/notification/NotificationHelper.kt`, `android/app/src/main/java/com/fridge/manager/core/notification/ExpiryCheckWorker.kt`, `android/app/proguard-rules.pro`, `docs/04-guides/02-android-setup.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 121 등록(구현 전)** — Android 보안 점검(높음·중간 없음): 초대 코드 클립보드, 외부 링크 https, 영상 화면 이동 범위, 인증 화면 캡처, 잠금 화면 알림, 릴리스 로그. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 120 구현** — Android 성능: 사진 전용 OkHttp HTTP 디스크 캐시(50MB, 서버 `private, max-age=3600` 존중)·표시 크기 디코딩(`inSampleSize`)·주소+크기 메모리 캐시, `enqueue`+취소 가능한 사진 요청, 실패 사진 주소 5분 기억·로그아웃/가구 전환 캐시 비움, DNS 실패 시 기억한 주소 먼저·DoH 백그라운드 갱신·캐시 없을 때 동시 조회·바뀔 때만 저장, `collectAsStateWithLifecycle`·다시 연결 동기화는 앱이 보일 때만, Room 목록 변환 `Dispatchers.Default`·사진 주소 기준 한 번 계산, 크기 모르는 APK 진행 갱신 간격. JVM 테스트 20개 추가(전체 664개). (`android/app/src/main/java/com/fridge/manager/core/media/RemoteImageLoader.kt`, `android/app/src/main/java/com/fridge/manager/core/media/RemoteImageCache.kt`, `android/app/src/main/java/com/fridge/manager/core/network/ResilientDns.kt`, `android/app/src/main/java/com/fridge/manager/core/di/AppModule.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/MainActivity.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/main/java/com/fridge/manager/core/update/InAppApkUpdater.kt`, `docs/04-guides/02-android-setup.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 120 등록(구현 전)** — Android 성능 점검: 사진 캐시·크기 맞춤 디코딩, 사진 요청 취소, 실패 사진 재요청, DNS 대체 순서, 백그라운드 수집, 품목 변환 스레드, 내려받기 진행 갱신. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 119 구현** — 서버: 동기 AI 실패 응답에서 `hint`·`error_type`·`model` 제거(로그에만), 가림 규칙에 `AIza…`·가려진 `sk-…` 키 추가, AI 작업을 요청 id 범위·`ai_job` 추적 구간에서 실행하고 워커 호출에 `X-Request-ID`, 버린 메뉴 이름 대신 순번, 오류 원문 로그 가림·500자 제한(`openai_status_error` 본문 포함), 처리기 패닉 내용 기록·AI 작업 패닉 이중 기록 제거, 중복 키 충돌 debug, 워커 대체 사유에 가린 단계·힌트. 워커: `logging.basicConfig`(`LOG_LEVEL`), 실패 로그에 요청 id. SQLite·PostgreSQL 각 355개, 워커 pytest 60개 통과. (`server/src/ai/agent.rs`, `server/src/ai/llm.rs`, `server/src/ai/worker.rs`, `server/src/routes/menu_recommendations.rs`, `server/src/error.rs`, `server/src/lib.rs`, `server/tests/phase119.rs`, `server/tests/ai_py_worker.rs`, `server/tests/ai_menu_api.rs`, `legacy/fastapi-server/app/worker.py`, `legacy/fastapi-server/tests/test_ai_worker.py`, `docs/04-guides/03-testing-strategy.md`, `docs/03-features/05-ai-menu-recommendation.md`, `docs/04-guides/01-backend-setup.md`)
- **2026-12-15**: **Phase 119 등록(구현 전)** — 로그·개인정보 점검: 동기 AI 오류의 공급자 원문, AI 작업 요청 id, 워커 로그 설정, 메뉴 이름 로그, 오류 원문 정리, 패닉 로그, 중복 키 오류 수준, 워커 대체 사유. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 118 구현** — 서버: 반올림한 소비량 0인 품목·묶음 소비는 아무것도 바꾸지 않고(활동·메모·`updated_at` 그대로) 현재 상태 `200`, 묶음 여러 개 품목의 PATCH 수량 감소 활동에 FIFO 차감 묶음 `lots`(`CONSUMED`와 같은 형식), 일부 개봉으로 나눈 원래 묶음 `initial_quantity = max(처음 - 개봉, 남은)`, 장보기 합치기 합계 상한 오류 위치 `["body","items",i,"quantity"]`(묶음 추가는 `["body","quantity"]` 유지), 월별 통계가 품목의 마지막 처리 기준임을 문서에 명시. SQLite·PostgreSQL 각 347개 통과. (`server/src/routes/items.rs`, `server/src/routes/items/lots.rs`, `server/src/routes/shopping_items.rs`, `server/tests/item_lots.rs`, `docs/03-features/06-item-lots.md`, `docs/02-architecture/04-api-spec.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 118 등록(구현 전)** — 품목·묶음 수량 검토: 소비 0 기록, 수량 줄이기 묶음 기록, 일부 개봉 처음 수량, 합치기 오류 위치, 월별 통계 기준 문서화. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 117 구현** — 묶음 화면: 묶음별 진행 중 표시(`InFlightKeys`, `"$itemId:$lotId"`)로 같은 묶음 반복 요청 무시·`남은 양 기록`·개봉·수정·폐기 버튼 막기, 개봉·수정·폐기·추가 창은 Phase 116 저장 결과(`lot-open`·`lot-edit`·`lot-discard`·`lot-add`)로 성공했을 때만 닫고 실패 문구는 창 안에(회전 뒤에도 같음), 묶음 창·입력·카드 입력 `rememberSaveable`(묶음 id로 찾고 사라지면 닫기), 남은 양 소수 2자리 반올림 값으로 검사·전송·문구, `INVALID_REMAINING_QUANTITY`·`INVALID_OPEN_QUANTITY` `422`와 묶음 추가 `404`에도 품목 다시 받기(오류 본문은 소비하지 않고 읽음), 묶음 날짜 1900-01-01~9999-12-31 범위 안내, 묶음 행 버튼 역할·동작 이름·펼침 상태·메모 합치기. `testDebugUnitTest` 644개 통과. (`android/app/src/main/java/com/fridge/manager/ui/main/Phase117Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/ItemLotSection.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/InventoryScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/main/java/com/fridge/manager/domain/item/ItemLots.kt`, `android/app/src/main/java/com/fridge/manager/MainActivity.kt`)
- **2026-12-15**: **Phase 117 등록(구현 전)** — 묶음 화면 검토: 동작 두 번 누름·진행 표시, 실패 시 창 유지, 회전 유지, 소비량 반올림, 오래된 묶음 수량, 묶음 추가 404, 날짜 범위, 접근성. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 116 구현** — Android: 장보기 빠른 추가·편집 시트, 카테고리·장소 추가·수정 창의 저장 진행 중 표시와 결과를 뷰모델(`SaveRequestTracker`, 이름별 진행 중 집합·번호 붙은 결과)에 둬 저장 중 회전 뒤에도 저장 버튼을 막고(같은 이름 두 번째 요청 무시) 결과로 복원된 창을 닫거나 문구 표시, 수정 시트 새 사진은 캐시 파일(`cache/edit_sheet_photos`)에 쓰고 저장 상태에는 키만(파일 없으면 새 사진만 빠짐, 바꾸거나 닫으면 지움, 하루 지난 파일은 앱 시작 때 정리). 서버: AI 부족 재료 장보기 추가의 이름은 제어 문자를 공백으로 바꿔 저장(`text::sanitize_generated_line`). 서버 SQLite·PostgreSQL 각 344개, `testDebugUnitTest` 632개 통과. (`android/app/src/main/java/com/fridge/manager/ui/main/Phase116Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/SaveResultEffect.kt`, `android/app/src/main/java/com/fridge/manager/core/media/EditSheetPhotoFiles.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/ShoppingListScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/CategoryManagementSheet.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/StorageLocationManagementSheet.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/ItemEditSheet.kt`, `android/app/src/main/java/com/fridge/manager/MainActivity.kt`, `server/src/text.rs`, `server/src/ai/schema.rs`, `server/tests/phase116.rs`)
- **2026-12-15**: **Phase 116 등록(구현 전)** — Phase 106~115 회귀 검토: 저장 중 회전 뒤 중복 생성, 수정 시트 사진 저장 상태 크기, AI 재료 이름 줄바꿈. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 115 구현** — 서버: 일반 요청의 최종 메뉴 0개를 `422 NO_MENU_FOUND`(`FAILED`·일일 한도 미차감·사용량 기록, 동기·비동기 같음), 저장 직전 검사도 0개 거절. Android: 0개 성공을 실패 안내로(방금 완료 추천으로 고르지 않음), `INVALID_SELECTED_ITEMS`·`EMPTY_FRIDGE_INVENTORY`면 품목 새로 받기, 코드별 사용자 문구·실제 상태·서버 문구는 진단 힌트에만·정상 결과는 `HTTP` 배지 없음, 가구 전환 뒤 진행 중 추천 이어서 확인, 안전한 주소만 링크, 펼친 제목 전체·재료 이름 말줄임. 서버 SQLite·PostgreSQL 각 342개, `testDebugUnitTest` 609개 통과. (`server/src/ai/agent.rs`, `server/tests/ai_menu_agent.rs`, `server/tests/ai_menu_api.rs`, `server/tests/phase112_ai.rs`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase115Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/TodayMenuScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/DiagnosticLogSheet.kt`, `android/app/src/test/java/com/fridge/manager/ui/main/Phase115PoliciesTest.kt`, `docs/02-architecture/04-api-spec.md`, `docs/03-features/05-ai-menu-recommendation.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 115 등록(구현 전)** — 오늘 메뉴 검토: 빈 추천 결과, 사라진 선택 품목 재시도, 실패 문구·상태 코드, 가구 전환 뒤 진행 표시, 열 수 없는 링크, 긴 제목. 가족·설정 화면 검토에서 구성원 관리 화면이 앱에 없음을 확인(새 기능 — 사용자 결정 필요). (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 114 구현** — 설정 화면: 카테고리·장소 추가·수정 결과 콜백·성공 때만 창 닫기·창 안 실패 문구·이름 상한(카테고리 50·장소 100 코드 포인트), 시트 안 창·장소 삭제 방식 재선택·의견 초안 `rememberSaveable`(id 저장·사라지면 닫기), 진단 기록 `비우기`·의견 메모 삭제 확인 창·메모 삭제 id별 진행 중 막기, 구성원 수 모르면 `가족 –명`·활동 `최근 N건`·쓰이지 않던 `take(30)` 제거, 알림 스위치 행 `toggleable`(스위치 역할)·행별 버튼 설명에 항목 이름·색상 견본 라디오 역할. `testDebugUnitTest` 614개 통과. (`android/app/src/main/java/com/fridge/manager/ui/main/Phase114Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/CategoryManagementSheet.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/StorageLocationManagementSheet.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/FeatureRequestSheet.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/DiagnosticLogSheet.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/FamilyAndSettingsScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/InventoryScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/MainActivity.kt`)
- **2026-12-15**: **Phase 114 등록(구현 전)** — 가족·설정 화면 검토: 카테고리·장소 편집 실패 시 입력 유지·길이 상한, 시트 안 상태 회전 유지, 되돌릴 수 없는 동작 확인, 구성원 수 표시, 접근성. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 113 구현** — 장보기 화면: `냉장고에 넣기` 50개씩 나눠 보내기·일부 실패 개수 안내·목록 길이 검증 문구, 추가·수정 실패 시 입력 유지·결과 콜백·길이 상한(이름 150·단위 30·메모 500), 단위 불일치 품목 이름 안내·그 품목 합치기 끄기·성공 때만 시트 닫기, 체크 행 `toggleable`(체크 상자 역할), 합치기 후보 NFC, 수량 표시 폭 제한·`1개` 표기 통일, 장소 없음 안내, 시트·확인 창 회전 유지. `testDebugUnitTest` 601개 통과. (`android/app/src/main/java/com/fridge/manager/ui/main/Phase113Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/ShoppingListScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/main/java/com/fridge/manager/core/network/ValidationErrorMessages.kt`, `android/app/src/main/java/com/fridge/manager/domain/item/SameItemMatcher.kt`, `android/app/src/main/java/com/fridge/manager/domain/item/ItemLots.kt`)
- **2026-12-15**: **Phase 113 등록(구현 전)** — 장보기 화면 검토: 50개 넘는 냉장고에 넣기, 추가·수정 실패 시 입력 유지, 단위 불일치 안내, 체크 접근성, 합치기 후보 NFC, 긴 단위, 장소 없음 안내, 회전 유지. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 112 구현** — OpenAI 형식 오류를 수리(REPAIR) 대상으로, 속도 제한은 상태 코드로 판정, 작업 마감 안에서 호출 제한 시간·재시도 대기 조정, `insufficient_quota`는 재시도 없이 Gemini로, 검색 링크·지역·가격 한도와 저장 전 재검증(실패 시 `FAILED`), 사용량 없는 응답은 예약 추정치로 기록, 모델 이름 64자, 워커 응답 본문 1MB·메뉴 5개·목록 20개. (`server/src/ai/llm.rs`, `server/src/ai/agent.rs`, `server/src/ai/quota.rs`, `server/src/ai/worker.rs`, `server/src/routes/menu_recommendations.rs`, `server/tests/phase112_ai.rs`)
- **2026-12-15**: **Phase 112 등록(구현 전)** — AI 추천 파이프라인 검토: OpenAI 형식 오류 수리, 전체 마감 안의 재시도·대체, 저장 결과 재검증, 사용량 없는 응답 집계, 모델 이름 길이, 워커 응답 상한. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 111 구현(서버)** — `ACCOUNT_LOCKED`에 남은 잠금 시간(문구의 분·`details.retry_after_seconds`). (`server/src/routes/auth.rs`, `server/tests/input_validation.rs`, `docs/02-architecture/04-api-spec.md`)
- **2026-12-15**: **Phase 111 구현(Android)** — 로그인 상태가 바뀔 때(가구 설정 단계 로그아웃·로그인 성공) 비밀번호·가족 등록코드·보기 상태 비움(처음 그린 로그아웃 상태는 유지), 서버 `422` `detail[0]`의 필드·종류를 한국어 문구로 바꿔 `ApiErrorBody(message)`로 돌려줌(가입 검증 오류에 `인증에 실패했습니다` 안 보임), 가입 입력 규칙을 서버와 같게(아이디 `^[A-Za-z0-9_-]{3,32}$`·비밀번호 8~128 코드 포인트·닉네임 1~100자·제어 문자 없음) 입력칸 아래 안내, 우리집 별칭·프로필 시트 닉네임·냉장고 이름 100자 제한·제어 문자 거절, 가구 만들기·참여 성공 뒤 사용자 정보 조회만 실패하면 실패 문구 대신 부드러운 안내·가구 선택 유지. 테스트 14개 추가(전체 586개). 서버 계정 잠금 시간 항목은 별도. (`android/app/src/main/java/com/fridge/manager/ui/main/Phase111Policies.kt`, `android/app/src/main/java/com/fridge/manager/core/network/ValidationErrorMessages.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/AuthOnboardingScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/FamilyAndSettingsScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/InventoryScreen.kt`, `android/app/src/test/java/com/fridge/manager/ui/main/Phase111PoliciesTest.kt`, `android/app/src/test/java/com/fridge/manager/core/network/Phase111ValidationErrorMessagesTest.kt`, `android/app/src/test/java/com/fridge/manager/data/repository/Phase111ValidationErrorRepositoryTest.kt`, `docs/03-features/01-auth-and-household.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 111 등록(구현 전)** — Android 로그인·가입·첫 설정 검토: 로그아웃 뒤 남는 비밀번호·가입 코드, 입력 검증 오류 문구, 가입 입력 규칙, 계정 잠금 시간, 가구 생성 성공 후 실패 표시. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 110 구현** — 재고 검색을 NFC로 비교(분리형 한글 이름도 찾음), 이름순은 NFC 이름의 한국어 `Collator` 비교·같으면 id(기한순의 같은 기한도 같은 규칙), 앱 시작·KST 자정에 월이 바뀌었으면 월별 리포트 다시 불러오기, 지워진 장소·카테고리 선택 해제·가구가 바뀌면 `임박` 해제(알림 열기 흐름 유지), 폐기 확인 창은 id로 지금 목록에서 다시 찾고 없으면 닫음, 상단 줄·장소 탭 목록 키·검색 닫기 `TextButton`·헤더 버튼 48dp·묶음 펼치기 버튼 역할, 목록 카드 이름 옆 `묶음 N`·`개봉` 칩. 테스트 10개 추가(전체 572개). (`android/app/src/main/java/com/fridge/manager/ui/main/Phase110Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase92Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/InventoryScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/ItemLotSection.kt`, `android/app/src/test/java/com/fridge/manager/ui/main/Phase110PoliciesTest.kt`, `docs/03-features/02-storage-and-inventory.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 110 등록(구현 전)** — 재고 목록·월별 리포트 검토: 검색 NFC·이름 정렬, 월 바뀜 리포트, 지워진 장소·카테고리 필터, 폐기 확인 최신 상태, 목록 키·접근성, 묶음 표시. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 109 구현** — 공용 텍스트 정규화(`src/text.rs`: 형식 문자 제거·NFC·공백 제거, `unicode-normalization`)를 모든 입력 검증 진입점에 적용하고 정규화한 값으로 길이·중복·검색 후 저장, 한 줄 필드 제어 문자 `422 string_pattern_mismatch`(메모·의견 본문은 줄바꿈·탭 허용, 진단은 지움), AI 부족 재료 장보기 추가에 공통 수량 규칙, 날짜 `1900-01-01~9999-12-31` 밖 `422`, 카테고리 이름 대소문자 무시 중복, 공백뿐인 선택 필드 `NULL`·묶음 메모 공백 제거 뒤 길이. 테스트 10개 추가(SQLite·PostgreSQL 각 318개). (`server/Cargo.toml`, `server/src/text.rs`, `server/src/lib.rs`, `server/src/routes/items/common.rs`, `server/src/routes/items.rs`, `server/src/routes/items/lots.rs`, `server/src/routes/categories.rs`, `server/src/routes/locations.rs`, `server/src/routes/shopping_items.rs`, `server/src/routes/households.rs`, `server/src/routes/auth.rs`, `server/src/routes/auth/fields.rs`, `server/src/routes/feedback.rs`, `server/src/routes/diagnostics/mod.rs`, `server/src/routes/diagnostics/pyval.rs`, `server/src/ai/schema.rs`, `server/src/routes/menu_recommendations.rs`, `server/tests/phase109_text.rs`, `docs/02-architecture/04-api-spec.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 109 등록(구현 전)** — 서버 텍스트 입력 검토: AI 장보기 수량 검사, 한글 NFC, 보이지 않는 문자·제어 문자, 날짜 범위, 카테고리 대소문자, 공백 제거 순서. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 108 구현(서버)** — 사진 업로드 주소 발급(`POST /items/photo-upload-url`)의 크기 한도를 고정 값 대신 업로드와 같은 설정 `MEDIA_MAX_DETAIL_BYTES`·`MEDIA_MAX_THUMB_BYTES`로 검사(기본값은 예전과 같음). 테스트 1개(`phase109_text.rs`). (`server/src/routes/items.rs`, `server/tests/phase109_text.rs`, `docs/02-architecture/04-api-spec.md`)
- **2026-12-15**: **Phase 108 구현(Android)** — 등록 탭 사진 압축을 뷰모델 범위에서 실행하고 성공·실패·취소 모든 길에서 압축 중 표시 해제·촬영 임시 파일 삭제(수정 시트 선택기도 같은 규칙), `등록 중`을 첫 일시 중단 전에 켜 빠른 두 번 누름 방지(묶음 추가 포함, 가구 없음이면 해제), 사진 오류는 앱 예외·알려진 압축 오류만 원문·그 밖은 `이미지를 처리할 수 없습니다.`, 수정 시트 새 사진을 회전에도 유지(합계 400KB 이하). 테스트 7개 추가(전체 562개). 서버 사진 크기 한도 항목은 별도. (`android/app/src/main/java/com/fridge/manager/ui/main/Phase108Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/AddItemDraftState.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/AddItemScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/ItemPhotoPicker.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/ItemEditSheet.kt`, `android/app/src/main/java/com/fridge/manager/core/media/ImageCompressor.kt`, `android/app/src/main/java/com/fridge/manager/MainActivity.kt`, `docs/03-features/02-storage-and-inventory.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 108 등록(구현 전)** — 품목 등록·사진 흐름 검토: 압축 중 화면 이탈 시 등록 버튼 멈춤, 등록 두 번 누름, 사진 오류 원문, 수정 시트 새 사진 회전, 사진 크기 한도 설정. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 107 구현** — 무료 AI 없음 안내의 초기화 시각에서 한도 0으로 끈 칸 제외, 장보기 체크는 누르는 즉시 기기에 반영하고 서버 보내기만 품목별 차례(거절 시 되돌리기는 가장 나중 탭 요청일 때만), 대기 체크 보내기도 같은 품목별 차례를 거치고 차례 안에서 대기 값을 다시 읽음. 테스트 11개 추가(전체 555개). (`android/app/src/main/java/com/fridge/manager/ui/main/Phase104Policies.kt`, `android/app/src/main/java/com/fridge/manager/domain/shopping/Phase107Policies.kt`, `android/app/src/main/java/com/fridge/manager/core/coroutines/KeyedSerialRunner.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/ActionGuards.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `docs/03-features/04-shopping-list.md`, `docs/03-features/05-ai-menu-recommendation.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 107 등록(구현 전)** — Phase 99~105 회귀 검토: 꺼진 AI 칸 초기화 시각, 체크 화면 반영 지연, 다시 연결 시 보내기와 체크 경합. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 106 구현** — AI 워커는 `env_file` 대신 워커가 읽는 설정 40개만 `${KEY-기본값}`으로 받음(`JWT_SECRET_KEY`·`DATABASE_URL`·가입 코드·받은 편지함 키 제외), `postgres` `oom_score_adj: -900`·`ai-worker`·`ampere-watcher` `500`, 감시기 OCI SDK 필요할 때 불러오기·`oci==2.194.0` 고정·배포 시 감시기 빌드 실패는 경고만(이전 이미지 유지, 없으면 감시기만 제외), 이미지 업로드 전 VM Docker 루트·`/tmp` 여유 공간 각 2048MB 확인. 테스트 13개 추가(워커 58개·`scripts/tests` 69개). (`server/compose.prod.yml`, `server/ampere-watcher/watcher.py`, `server/ampere-watcher/requirements.txt`, `server/ampere-watcher/README.md`, `.github/workflows/deploy-server.yml`, `.github/workflows/pr-check.yml`, `legacy/fastapi-server/tests/test_phase106_worker_env.py`, `scripts/tests/test_ampere_watcher.py`, `docs/02-architecture/02-oci-always-free-infra.md`, `docs/04-guides/01-backend-setup.md`, `docs/03-features/05-ai-menu-recommendation.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 106 등록(구현 전)** — 운영 컨테이너·배포 검토: AI 워커 환경 변수 최소화, Postgres OOM 우선순위, 감시기 빌드·메모리, 배포 전 디스크 확인. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 105 구현** — 릴리스 빌드 예외 클래스 이름 유지(진단 보고·연결 확인 문구), R8 `mapping.txt`를 워크플로 산출물로 90일 보관, 네트워크 보안 설정 주석 수정. (`android/app/proguard-rules.pro`, `.github/workflows/deploy-android-apk.yml`, `android/app/src/main/res/xml/network_security_config.xml`, `docs/04-guides/02-android-setup.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 105 등록(구현 전)** — 릴리스 빌드 검토: 예외 이름 난독화, R8 매핑 보관, 네트워크 보안 설정 주석. 서버 권한(다른 가구 id) 전수 검토 결과 문제 없음(받은 편지함 관리자를 사용자 이름으로 지정하는 점은 운영 설정 결정으로 남김). (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 104 구현(서버)** — `/menu-recommendations/usage`의 `resets_at`은 설정되고 한도가 있는 버킷만 보고 계산(설정 안 된 OpenAI 버킷의 UTC 자정이 Gemini 초기화보다 앞서 보이던 문제). 단위 테스트 2개(SQLite·PostgreSQL 각 308개). (`server/src/routes/menu_recommendations.rs`, `docs/02-architecture/04-api-spec.md`)
- **2026-12-15**: **Phase 104 구현(Android)** — 활동 기록 날짜를 KST로(해석 실패 시 앞 10자리), 무료 AI 없음 안내의 초기화 시각은 설정됨·소진 칸만 보고 계산(없으면 전체 최솟값), 앱 시작(포그라운드 복귀)·KST 자정에 AI 메뉴 상태 다시 불러오기(겹쳐 부르지 않음). 테스트 7개 추가(전체 544개). 서버 `resets_at` 항목은 별도. (`android/app/src/main/java/com/fridge/manager/ui/main/Phase104Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/FamilyAndSettingsScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/TodayMenuScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/test/java/com/fridge/manager/ui/main/Phase104PoliciesTest.kt`, `docs/03-features/01-auth-and-household.md`, `docs/03-features/05-ai-menu-recommendation.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 104 등록(구현 전)** — 날짜·시간대 검토: 활동 기록 날짜 KST, 무료 AI 초기화 시각(앱·서버), 자정 지난 뒤 추천 한도 표시. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 103 구현** — 백업 서비스 `TimeoutStartSec=2h`, 받은 편지함 훅 시스템 메시지는 개수·로컬 파일 경로만·저장소 경로는 스크립트 위치로 고정, PR 검사에 `oci`·`cryptography` 설치, PAR 주소는 `curl -K -` 표준 입력·curl 오류는 토큰 가려 기록, `verify_backup.sh` 건너뜀 종료 코드 3·`.verified`는 0일 때만, APK 연기 시험 부팅 실패 중단·앱 프로세스 충돌만·here-string, 의견 조회 `OPEN`·`IN_PROGRESS`·`.env.local` 저장소 기준, 수명 주기 규칙 합치기, PAR 임시 파일 `trap` 삭제. 테스트 18개 추가(`scripts/tests` 61개). (`scripts/systemd/fridge-db-backup.service`, `scripts/check_inbox_hook.py`, `scripts/fetch_feedback.py`, `scripts/fetch_diagnostics.py`, `scripts/upload_backup_oci.sh`, `scripts/verify_backup.sh`, `scripts/backup_db.sh`, `scripts/smoke_test_release_apk.sh`, `scripts/oci_backup_setup.py`, `scripts/tests/`, `.github/workflows/pr-check.yml`, `.github/workflows/setup-oci-backup.yml`, `docs/04-guides/01-backend-setup.md`, `docs/04-guides/03-testing-strategy.md`, `docs/02-architecture/04-api-spec.md`)
- **2026-12-15**: **Phase 103 등록(구현 전)** — 운영 스크립트 검토: 백업 서비스 제한 시간, 받은 편지함 훅 신뢰 경계, CI의 OCI 설정 테스트, 업로드 토큰 인자 노출, 건너뛴 검증 표시, APK 연기 시험 정확도, 받은 편지함 조회 범위, 수명 주기 규칙 합치기, PAR 파일 정리. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 102 구현** — 장보기 체크 `404`는 행을 되살리지 않고 지운 뒤 `이미 삭제된 항목` 안내, 대기 체크 전송은 연결 문제일 때만 멈추고 그 밖의 거절(5xx·`401`·`429` 등)은 대기를 남긴 채 다음 품목·목록 받기 계속(완료 비우기는 남은 대기가 있으면 거절 유지), 소비·폐기 응답이 `ACTIVE`가 아니면 기기 품목 행 삭제, 연결 복구 시 대기 체크가 있는 모든 가구 전송(한 가구 실패가 다른 가구를 막지 않음), 같은 품목 체크·해제 차례 전송. 테스트 13개 추가(전체 537개). (`android/app/src/main/java/com/fridge/manager/domain/shopping/Phase102Policies.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/main/java/com/fridge/manager/core/database/Daos.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `docs/03-features/02-storage-and-inventory.md`, `docs/03-features/04-shopping-list.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 102 등록(구현 전)** — Android 로컬 DB·오프라인 동기화 검토: 지워진 품목 체크 404, 계속 거절되는 대기 체크가 새로고침을 막음, 끝난 품목 캐시 누적, 다른 가구 대기 체크, 체크 연타 순서. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 101 구현** — 재고 화면 `냉장고 이름 수정`을 방장만(구성원은 비활성·`방장만 변경할 수 있어요`, 역할 모르면 구성원), 카테고리 관리 시트 위·아래 버튼을 순서 바꾸기 진행 중 비활성, 진단 `hint`는 앱 예외만 원문·그 밖은 예외 종류와 호스트·IP 가린 원문(AI 메뉴·동기화 실패·시작 연결 확인). 테스트 7개 추가(전체 524개). (`android/app/src/main/java/com/fridge/manager/ui/main/Phase101Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/InventoryScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/CategoryManagementSheet.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/FamilyAndSettingsScreen.kt`, `android/app/src/main/java/com/fridge/manager/core/network/DiagnosticInterceptor.kt`, `android/app/src/main/java/com/fridge/manager/core/diagnostics/LaunchConnectionDiagnostics.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `docs/03-features/01-auth-and-household.md`, `docs/03-features/02-storage-and-inventory.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 101 등록(구현 전)** — 보류 소품목: 재고 화면 이름 변경 권한, 카테고리 순서 변경 중 버튼, 진단 힌트 원문. 서버 쿼리 성능 검토 결과 2인 가족 3년 규모에서 문제 없음(끝난 품목 목록 페이지 나눔·장소 쿼리 가구 조건·사용량 조회 열 축소는 낮음으로 보류). (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 100 구현** — 앱 시작 때 알림 예약 다시 맞춤·워커 끝부분 오류에도 다음 예약 유지, 로그아웃 시 작업 취소를 저장소 비우기보다 먼저·요약 알림 지우기(가구 전환 포함)·토큰 없으면 워커가 예약 취소, 알림 누르면 열린 화면 재사용(`SINGLE_TOP`·`onNewIntent`), 예약 지연 올림. 테스트 13개 추가(전체 517개). (`docs/01-planning/02-roadmap.md`, `docs/03-features/03-expiry-notification.md`, `docs/04-guides/03-testing-strategy.md`, `android/app/src/main/java/com/fridge/manager/core/notification/`, `android/app/src/main/java/com/fridge/manager/domain/notification/Phase100Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/MainActivity.kt`)
- **2026-12-15**: **Phase 100 등록(구현 전)** — Android 백그라운드·알림 검토: 알림 예약 복구, 로그아웃 시 알림·작업 정리, 알림 눌러 열기 시 화면 재사용, 예약 시각 올림. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 99 구현** — API 명세·환경 변수 예시를 코드와 맞춤: 메뉴 추천 하루 횟수 기본 3회, 빠진 오류 코드(인증 공통·가입·갱신·장소·카테고리·`INVALID_CATEGORY`·AI 오류(동기 HTTP·비동기 `error_code`)·릴리즈·진단·의견), 로그아웃 본문·`403`, 최신 버전 `min_android_version_code`, 진단 본문 자름, 냉장고로 옮기기 `location_id` 필수, 사진 조회 호환 경로, `.env.example` 누락 키 20개 주석 추가. 코드 변경 없음. (`docs/02-architecture/04-api-spec.md`, `docs/04-guides/01-backend-setup.md`, `server/.env.example`)
- **2026-12-15**: **Phase 99 등록(구현 전)** — API 명세·환경 변수 예시 대조: 메뉴 추천 하루 횟수, 빠진 오류 코드, 덜 적힌 요청·응답, `.env.example` 누락 키. 활동 기록 더 보기(커서)는 화면 추가가 필요해 보류. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 98 구현** — 회귀 보완: 로그인은 해시 차례를 먼저 얻고 시도를 셈(`AUTH_BUSY`가 실패로 세지지 않음), versionName을 서버 APK 파일 이름 규칙으로 검사, 프로세스 종료 뒤 메뉴 추천 선택을 가구 번호와 함께 복원, 복원된 시트 대상이 첫 목록에 없으면 정리. (`server/src/routes/auth.rs`, `server/tests/phase90_auth.rs`, `.github/workflows/deploy-android-apk.yml`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase98Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/TodayMenuScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/InventoryScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/ShoppingListScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/MainActivity.kt`)
- **2026-12-15**: **Phase 98 등록(구현 전)** — Phase 89–97 회귀 검토: `AUTH_BUSY` 로그인도 실패로 셈, versionName `+`로 최신 정보 사라짐, 프로세스 종료 뒤 메뉴 추천 선택 유실, 복원된 시트 대상 정리. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 97 구현** — 서버·배포 설정: APK 응답 압축 제외, Caddy 읽기 시간 제한·응답 헤더 대기, 주기 정리를 사진 정리 설정과 분리·보관 일수 최소 1일·패닉 격리, `stop_grace_period`·서버 종료 대기 25초, 마이그레이션 advisory lock·`lock_timeout`. (`server/Caddyfile`, `server/compose.prod.yml`, `server/src/main.rs`, `server/src/lib.rs`, `server/src/jobs.rs`, `server/src/db/migrate.rs`, `server/tests/phase97_runtime.rs`)
- **2026-12-15**: **Phase 97 등록(구현 전)** — 서버 기동·백그라운드 작업 검토: APK 응답 압축, Caddy 시간 제한, 정리 작업 분리·보관 일수·패닉 격리, 종료 유예, 마이그레이션 잠금. 비정상 컨테이너 자동 재시작은 메모리·운영 방식 결정이 필요해 보류. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 96 구현** — 앱 내 업데이트: 강제 업데이트인데 최신 버전이 최소 버전보다 낮거나 없으면 내려받기 주소 없이 `준비 중` 안내·`다시 확인`, 받은 APK versionCode가 안내 값과 같고 현재보다 높은지 확인, 내려받기를 업데이트 관리자 범위에서 실행·취소 시 요청 취소와 받던 파일 삭제, `다시 시도` 때 정보 다시 받기. (`android/app/src/main/java/com/fridge/manager/core/update/InAppApkUpdater.kt`, `android/app/src/main/java/com/fridge/manager/core/update/Phase96Policies.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/main/java/com/fridge/manager/MainActivity.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `docs/04-guides/02-android-setup.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 95 구현** — APK 배포: 동시 실행 그룹·낮은 versionCode면 최신 정보 유지, VM 배포를 Play 업로드보다 먼저, `latestFileName` 버전별 파일·가리키는 파일 정리 제외, `version_name` 형식 검사, 서버 versionCode 범위 검사. (`.github/workflows/deploy-android-apk.yml`, `server/src/routes/releases.rs`, `server/tests/health.rs`, `docs/04-guides/02-android-setup.md`)
- **2026-12-15**: **Phase 95·96 등록(구현 전)** — APK 배포·앱 내 업데이트 검토: 배포 동시 실행, 재실행 순서, 최신 파일 이름, 버전 값 검사(워크플로·서버), 최소 버전보다 낮은 최신 버전·받은 APK 버전 확인, 내려받기 취소(Android). 앱 내 업데이터가 설치 권한 없이 동작하지 않는 점은 Play 정책·서명 결정이 필요해 보류. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 94 구현** — 탭별 저장 상태(`rememberSaveableStateHolder`)와 메뉴 추천 조건·고른 재료 `rememberSaveable`, 무료 AI 없음 안내에 초기화 시각, 등록 초안(AI 가져오기 답변·대기열·입력값, 사진 제외)을 `SavedStateHandle`에 JSON으로 보존(100KB 상한), 진행 중 추천을 `AiMenuPreferences`에 기억해 다시 켜면 이어서 확인(새 요청 없음, 24시간·로그아웃 때 삭제), 늦은 추천 목록 새로고침이 방금 성공한 추천을 지우지 않음, 체크박스·스위치 이름·48dp·가져오기 라벨·링크 열 앱 없음 안내. JVM 테스트 10개 추가(전체 473개). (`android/app/src/main/java/com/fridge/manager/ui/main/Phase94Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/AddItemDraftState.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/core/datastore/AiMenuPreferences.kt`, `android/app/src/main/java/com/fridge/manager/MainActivity.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/TodayMenuScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/TodayMenuPhase23Components.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/TodayMenuPhase24Components.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/AiItemImportSection.kt`, `docs/03-features/05-ai-menu-recommendation.md`, `docs/03-features/02-storage-and-inventory.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 94 등록(구현 전)** — Android AI 메뉴·가져오기 화면 검토: 추천 입력 유실, 무료 AI 초기화 시각 누락, 가져오기 대기열 유실, 진행 중 추천 기억, 늦은 목록 덮어쓰기, 접근성·링크. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 93 구현** — 초대 코드 붙여넣기는 공유 문장에서 서버 글자 8자리 코드를 찾아 넣고(없으면 영문·숫자 앞 8자), 직접 입력은 영문·숫자만 대문자 8자·영문 키보드·자동 수정 끔·`이동` 키로 참여, 구성원에게 초대 코드 발급 숨김·냉장고 이름 읽기 전용(`방장만 변경할 수 있어요`), 프로필 시트를 한 번의 요청·합친 안내로 저장하고 성공했을 때만 닫기(지역 시트도), 로그인·가구 설정 입력과 설정 시트 `rememberSaveable`(비밀번호 제외), 초대 코드 만료 시각·남은 횟수 표시·만료 시 지우기·발급 중 막기, 만들기/참여 진행 표시 분리, 완료 키로 제출·입력칸 이름·48dp·`Role.Tab`, 알림 설정 저장소 안 변환·오류 안내·칩 줄바꿈. 테스트 12개 추가, 전체 475개 통과. 자동 완성 종류는 Compose UI 1.7.5에서 internal이라 보류. (`android/app/src/main/java/com/fridge/manager/ui/main/Phase93Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/AuthOnboardingScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/FamilyAndSettingsScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/core/datastore/NotificationPreferences.kt`, `docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 93 등록(구현 전)** — Android 로그인·가구·설정 화면 검토: 초대 메시지 붙여넣기·코드 입력, 구성원에게 방장 전용 동작, 프로필 시트 저장 결과, 입력 보존, 초대 코드 만료, 접근성·알림 설정. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 92 구현** — 탭·품목 상세·수정 시트·장보기 편집 시트와 입력값 `rememberSaveable` 보존(사진 바이트 제외, 복원 직후 시트 유지), 품목 수정 저장 중 표시·성공했을 때만 닫기·실패 시 입력 유지, 상세 `−`로 0 이하면 `모두 먹음으로 처리할까요?` 확인, 장보기 편집 수량 검사·바뀐 필드만 전송·`404` 삭제는 성공·수정은 목록에서 지우고 안내, 상세 `−`/`+` 48dp·이름, 입력칸 이름, 장보기 버튼 48dp, 검색어 공백, 구매 시각 날짜, 수량 표기, 옮기기 장소 선택 유지, 기한 날짜 해석 실패는 기한 없음, 쓰지 않는 카드 삭제. JVM 테스트 16개 추가(전체 463개). (`android/app/src/main/java/com/fridge/manager/ui/main/Phase92Policies.kt`, `android/app/src/main/java/com/fridge/manager/domain/shopping/ShoppingItemGone.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/InventoryScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/ShoppingListScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/ItemEditSheet.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/main/java/com/fridge/manager/domain/usecase/CalculateDDayUseCase.kt`, `android/app/src/main/java/com/fridge/manager/MainActivity.kt`, `docs/03-features/02-storage-and-inventory.md`, `docs/03-features/04-shopping-list.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 92 등록(구현 전)** — Android 재고·장보기 화면 검토: 회전·프로세스 종료 시 입력 유실, 수정 실패 시 시트 닫힘, 수량 1에서 `−`, 장보기 편집 수량·덮어쓰기·`404`, 접근성·표시. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 91 구현** — 서버: 요청 본문·쿼리 문자열 NUL 문자 `422 string_pattern_mismatch`(추출기·공통 길이 검사), 장보기 수정 카테고리 공유 잠금 → 행 잠금 뒤 계산, 장보기 삭제 먼저 지우고 1행일 때만 기록(아니면 `404`), 초대 참여 잠금 뒤 재확인(`404`·만료), 사용자당 가구 20개 `409 HOUSEHOLD_LIMIT_REACHED`·가구당 장보기 500개 `409 SHOPPING_LIMIT_REACHED`. `cargo test` SQLite·PostgreSQL 각 304개 통과. (`server/src/extract.rs`, `server/src/routes/auth/fields.rs`, `server/src/routes/diagnostics/pyval.rs`, `server/src/routes/items/common.rs`, `server/src/routes/shopping_items.rs`, `server/src/routes/households.rs`, `server/src/routes/menu_recommendations.rs`, `server/src/services/household_lock.rs`, `server/tests/phase91_hardening.rs`, `docs/02-architecture/04-api-spec.md`, `docs/03-features/01-auth-and-household.md`, `docs/03-features/04-shopping-list.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 91 등록(구현 전)** — 서버 가구·초대·장보기 검토: 문자열 NUL `500`, 장보기 수정 덮어쓰기·카테고리 되살림, 삭제 기록 순서, 초대 참여 오류, 가구·장보기 수 상한. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 90 구현** — 서버: 비밀번호 해시·검증 동시 실행 상한(`AUTH_HASH_MAX_CONCURRENCY`, `503 AUTH_BUSY`), 로그인 시도 선점으로 잠금 상한 경쟁 해소, 운영 설정 범위·보호 장치 끄기 기동 차단, IPv6 /64 레이트리밋·버킷별 키 상한, 가입 마감 먼저 확인. (`server/src/routes/auth.rs`, `server/src/config.rs`, `server/src/rate_limit.rs`, `server/src/state.rs`, `server/tests/phase90_auth.rs`)
- **2026-12-15**: **Phase 90 등록(구현 전)** — 서버 인증·레이트리밋 검토: 비밀번호 해시 동시 실행 상한, 잠금 판정 경쟁, 운영 설정 범위 검사, IPv6 레이트리밋 키, 가입 마감 뒤 등록코드 확인. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 89 구현** — 토큰 함께 암호화·일시 오류에 키 지우지 않음(키가 깨졌을 때만 새 키로 둘 다 다시 저장), 복호화 값·영구 무효·일시 오류 구분과 짧은 재시도(화면은 마지막 값 유지, 토큰 읽기는 `TokenUnavailableException`, 로그아웃은 다시 읽어 서버 폐기), 입출력 스레드 복호화·암호문 캐시, DataStore 손상 시 빈 설정, 앱 예외만 원문 표시, 진단 본문 대신 요약·호스트 가림, 기본 주소 해석 실패면 토큰 미첨부. JVM 테스트 17개 추가(전체 447개). (`android/app/src/main/java/com/fridge/manager/core/datastore/TokenCipher.kt`, `android/app/src/main/java/com/fridge/manager/core/datastore/TokenStorage.kt`, `android/app/src/main/java/com/fridge/manager/core/datastore/TokenReadPolicy.kt`, `android/app/src/main/java/com/fridge/manager/core/datastore/DataStoreCorruption.kt`, `android/app/src/main/java/com/fridge/manager/core/datastore/NotificationPreferences.kt`, `android/app/src/main/java/com/fridge/manager/core/datastore/AiMenuPreferences.kt`, `android/app/src/main/java/com/fridge/manager/core/error/UserFacingException.kt`, `android/app/src/main/java/com/fridge/manager/core/network/AuthNetwork.kt`, `android/app/src/main/java/com/fridge/manager/core/network/NetworkErrorMessages.kt`, `android/app/src/main/java/com/fridge/manager/core/network/DiagnosticInterceptor.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/domain/item/AiItemImport.kt`, `android/app/src/main/java/com/fridge/manager/core/media/ImageCompressor.kt`, `docs/03-features/01-auth-and-household.md`, `docs/04-guides/02-android-setup.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 89 등록(구현 전)** — Android 저장소·DB·네트워크 검토: 토큰 저장 중 키 삭제, 복호화 일시 오류, 메인 스레드 복호화, 설정 파일 손상, 오류 문구·진단 내용·토큰 대상 호스트. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 88 구현** — 장소·카테고리 위·아래 이동(형제 목록 0부터 다시 매김·바뀐 것만 전송·연타 막음·끝나면 다시 받음), 새 장소 `sort_order` 미전송, 장소 삭제 문구(소비·폐기 기록 보존)·`409` 때 다시 선택·마지막 장소 삭제 막음, 장소 아이콘 `기본(유형 따라)`·바뀐 경우만 전송·`""`로 지움, 사진 선택 번호, 카메라·앨범 실행 실패 안내·하루 지난 촬영 임시 파일 정리, AI 가져오기 `이 품목 건너뛰기`·전체 경로 장소 매칭, 알림 권한 첫 거절 한 번 더 요청. JVM 테스트 26개 추가(전체 430개). (`android/app/src/main/java/com/fridge/manager/ui/main/Phase88Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/AddItemDraftState.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/StorageLocationManagementSheet.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/ItemPhotoPicker.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/AiItemImportSection.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/AddItemScreen.kt`, `android/app/src/main/java/com/fridge/manager/core/media/PhotoPickSequencer.kt`, `android/app/src/main/java/com/fridge/manager/core/media/CameraTempFiles.kt`, `android/app/src/main/java/com/fridge/manager/core/notification/NotificationPermissions.kt`, `android/app/src/main/java/com/fridge/manager/domain/notification/NotificationPermissionState.kt`, `android/app/src/main/java/com/fridge/manager/domain/item/AiItemImport.kt`, `android/app/src/main/java/com/fridge/manager/core/network/Dtos.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/main/java/com/fridge/manager/MainActivity.kt`, `docs/03-features/02-storage-and-inventory.md`, `docs/03-features/03-expiry-notification.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 87 구현** — Python AI 워커: 마감이 있으면 OpenAI 재시도 0회·호출 제한 시간 1.5초 여유, Gemini·다이소 호출 제한 시간을 남은 시간으로 줄이고 시도마다 마감 확인, 동시 실행 상한(`PY_AI_WORKER_MAX_CONCURRENCY`, 기본 1, 넘으면 `503 WORKER_BUSY` → 서버 `fast` 대체)·마감은 요청을 받은 시각부터, 토큰 없는 로컬은 루프백 요청만 허용, 본문 상한(`PY_AI_WORKER_MAX_BODY_BYTES`, 기본 2MB, `413`). 워커 테스트 53개 통과(25개 추가), `ruff check` 통과. 보류: 동시 요청의 무료 Gemini 한도 합산. (`legacy/fastapi-server/app/worker.py`, `legacy/fastapi-server/app/core/config.py`, `legacy/fastapi-server/app/services/menu_agent.py`, `legacy/fastapi-server/app/services/ai_quota.py`, `legacy/fastapi-server/app/services/gemini_client.py`, `legacy/fastapi-server/app/services/daiso_mcp_client.py`, `legacy/fastapi-server/tests/test_ai_worker.py`, `server/.env.example`, `docs/03-features/05-ai-menu-recommendation.md`, `docs/04-guides/01-backend-setup.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 86 구현** — 새 장소 정렬 순서 기본값, `cascade` 삭제 소비·폐기 기록 보존, `409 LAST_LOCATION`, 워커 비정상 종료 사용량 추정, 워커 토큰·품목·제한 시간·오류 원문. `cargo test` SQLite·PostgreSQL 각 291개 통과. (`server/src/routes/locations.rs`, `server/src/ai/worker.rs`, `server/src/ai/agent.rs`, `server/tests/inventory_locations_items.rs`, `server/tests/ai_py_worker.rs`, `docs/02-architecture/04-api-spec.md`, `docs/03-features/02-storage-and-inventory.md`, `docs/03-features/05-ai-menu-recommendation.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 86·87·88 등록(구현 전)** — Android 관리 화면·사진·AI 가져오기·알림 검토와 Python AI 워커 검토: 새 장소 정렬 순서·연쇄 삭제 기록 보존·마지막 장소·워커 사용량·연동 값(서버), 워커 제한 시간·동시 실행·인증(Python), 장소 이동·아이콘·사진 선택·건너뛰기·알림 권한(Android). (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 85 구현** — 서버 시작 때 멈춘 AI 추천 작업 정리, 단건·목록 조회 정리, 동기 요청 분리 실행, 시간 초과 예약 추정치, 진행 단계 덮어쓰기 방지, 실패 메시지 원문 제거. `cargo test` SQLite·PostgreSQL 각 289개 통과. (`server/src/routes/menu_recommendations.rs`, `server/src/main.rs`, `server/src/ai/agent.rs`, `server/src/ai/llm.rs`, `server/tests/ai_menu_api.rs`, `server/tests/ai_menu_agent.rs`, `docs/02-architecture/04-api-spec.md`, `docs/03-features/05-ai-menu-recommendation.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 84 구현** — 연결 화면 `저장된 목록 보기`(강제 업데이트 제외)·연결 상태 배너, 연결 화면 실패 상태도 네트워크 복구 때 자동 재확인, 로그인 직후 가구 확인 실패면 세션 삭제·안내와 가구 다시 확인·`다시 확인`·`로그아웃`, 내보내진 가구 감지(목록에 없음·`403`) 시 저장 데이터 삭제 후 다른 가구 또는 가구 선택 단계, 진행 중 AI 추천 이어서 확인(사용량 중복 방지)·`(n/3)` 기준 통일, 보조 새로고침 현재 가구 확인·전환 시 즉시 취소, 카테고리 목록 변경 번호, 필터 초기화 검색어·KST 자정 갱신·고른 추천 유지. JVM 테스트 17개 추가(전체 404개). (`android/app/src/main/java/com/fridge/manager/MainActivity.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase84Policies.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/LaunchConnectionGateScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/AuthOnboardingScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/TodayMenuScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/InventoryScreen.kt`, `android/app/src/main/java/com/fridge/manager/domain/menu/MenuRecommendationResume.kt`, `docs/03-features/01-auth-and-household.md`, `docs/03-features/02-storage-and-inventory.md`, `docs/03-features/05-ai-menu-recommendation.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 85 등록(구현 전)** — 서버 AI 메뉴 추천 작업 흐름 검토: 배포·재시작 뒤 멈춘 작업, 동기 요청 취소, 시간 초과 사용량, 늦은 진행 단계, 오류 원문 노출. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 83 구현** — 카테고리 확인 공유 잠금(삭제 경합), 월별 통계 오래된 달 `500`, 사진 임시 파일 저장, 업로드 본문 오류 `400`. `cargo test` SQLite·PostgreSQL 각 286개 통과. (`server/src/services/categories.rs`, `server/src/services/household_lock.rs`, `server/src/routes/items.rs`, `server/src/routes/shopping_items.rs`, `server/src/routes/menu_recommendations.rs`, `server/src/routes/media.rs`, `server/src/services/media.rs`, `server/Cargo.toml`, `server/tests/phase83_hardening.rs`, `docs/02-architecture/04-api-spec.md`, `docs/03-features/02-storage-and-inventory.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 84 등록(구현 전)** — Android 재고·메뉴·동기화·접속 화면 검토: 오프라인·점검 중 저장된 목록 보기, 연결 화면 자동 재시도, 로그인 반쯤 성공, 가구에서 내보내짐, 메뉴 재시도 중복, 늦은 보조 새로고침, 카테고리 동기화, 재고 화면 작은 문제. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 83 등록(구현 전)** — 서버 통계·사진·활동·카테고리 검토: 카테고리 삭제 경합, 월별 통계 오래된 달 `500`, 사진 저장 원자성, 업로드 오류 `413` 구분. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 82 구현** — `완료 비우기` 전에 대기 구매 체크를 먼저 보내고 못 보내면 비우지 않음, `냉장고에 넣기` 대상을 시트를 열 때 본 항목으로 고정·진행 중 버튼 비활성, 의견 보내기는 성공했을 때만 입력란 비움, 진단 보고는 성공하면 보낸 기록을 지움. JVM 테스트 14개 추가(전체 387개). (`android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/ShoppingListScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/FeatureRequestSheet.kt`, `android/app/src/main/java/com/fridge/manager/core/diagnostics/DiagnosticLogStore.kt`, `android/app/src/main/java/com/fridge/manager/domain/shopping/MoveToInventorySnapshot.kt`, `android/app/src/main/java/com/fridge/manager/domain/feedback/FeedbackDraft.kt`, `docs/03-features/04-shopping-list.md`, `docs/02-architecture/04-api-spec.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 81 구현** — 구성원 내보내면 초대 코드 삭제, 점검 모드 서버 `503 MAINTENANCE`, `/health` 최신 버전을 `/releases`와 같은 검사로, 이름 변경 잠금 안 권한 재확인. `cargo test` SQLite·PostgreSQL 각 283개 통과. (`server/src/routes/households.rs`, `server/src/lib.rs`, `server/src/routes/health.rs`, `server/src/routes/releases.rs`, `server/tests/health.rs`, `server/tests/parity_regressions.rs`, `server/tests/auth_households.rs`, `docs/02-architecture/04-api-spec.md`, `docs/03-features/01-auth-and-household.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 81·82 등록(구현 전)** — 서버 가구·초대 검토(내보낸 구성원 초대 코드 재사용, 점검 모드 서버 적용, `/health` 최신 버전, 이름 변경 권한)와 Android 장보기·설정 검토(완료 비우기 전 대기 체크, 냉장고에 넣기 대상 고정·중복 전송, 의견·진단 보내기). (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 80 구현** — `냉장고에 넣기` 기한 규칙·합치기 항목 장소 미검사, `ETC` 삭제 뒤 기본 카테고리 대체, 끝난 품목만 있는 장소 기본 삭제(기록은 옮김), 장소 아이콘 지우기. `cargo test` SQLite·PostgreSQL 각 281개 통과. (`server/src/routes/shopping_items.rs`, `server/src/services/categories.rs`, `server/src/routes/items.rs`, `server/src/routes/locations.rs`, `server/tests/inventory_locations_items.rs`, `docs/02-architecture/04-api-spec.md`, `docs/03-features/02-storage-and-inventory.md`, `docs/03-features/04-shopping-list.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 80 등록(구현 전)** — 서버 장보기·카테고리·보관 장소 교차 검토 결과: 입고 기한 규칙, `ETC` 삭제 뒤 기본 카테고리, 끝난 품목만 있는 장소 삭제, 장소 아이콘 지우기, 합치기 항목 장소 검사. 개수·깊이 상한은 보류. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 79 구현** — Android 등록 기본 기한을 표시·등록 시점 KST 오늘+7일로 계산, 수정 시트가 최신 품목을 id로 찾고 바뀐 필드만 전송, 수량 −/+ 품목별 차례 처리·최신 수량 기준 계산, `BigDecimal` 반올림·유한한 수만 허용, 수정 시트 수량 오류 표시·쉼표 소수, `초기화` 뒤 압축 사진 버림. JVM 테스트 26개 추가(전체 373개). (`android/app/src/main/java/com/fridge/manager/ui/`, `android/app/src/main/java/com/fridge/manager/domain/item/ConsumePresets.kt`)
- **2026-12-15**: **Phase 79 등록(구현 전)** — Android 등록·재고 화면 교차 검토 결과: 등록 기본 기한이 오래됨, 수정 시트가 다른 가족 변경을 되돌림, 수량 버튼 연타 누락, 큰 수량·NaN, 수정 시트 오류 표시, 초기화 뒤 사진 복귀. 단위 다른 합치기·소수 등록 수량은 보류. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 78 구현** — 끝난 품목 소비·폐기·묶음 변경 `409 ITEM_NOT_ACTIVE`(앱은 이 오류에 품목 목록을 다시 받음), 기한 없음 품목 기한 입력 `422`, 수량 반올림 후 저장·비교. `cargo test` SQLite·PostgreSQL 각 280개 통과. (`server/src/routes/items.rs`, `server/src/routes/items/lots.rs`, `server/tests/item_lots.rs`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/test/java/com/fridge/manager/data/repository/StaleRefreshAndFollowUpSyncTest.kt`, `docs/02-architecture/04-api-spec.md`, `docs/03-features/02-storage-and-inventory.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 78 등록(구현 전)** — 서버 품목·묶음 수량 교차 검토 결과: 끝난 품목 다시 소비·폐기, 기한 없음 품목의 기한, 수량 반올림. 끝난 품목 재활성화 시 지난달 통계 변화는 결정 필요로 보류. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 77 구현** — 토큰 갱신·로그인 저장·지우기를 `TokenRefresher`로 모아 세션 번호로 묶음(로그아웃 뒤 늦게 끝난 갱신은 저장하지 않고 새 리프레시 토큰 폐기), 로그아웃 중 갱신되면 새 리프레시 토큰으로 한 번 더 폐기 요청, APK 다운로드 401이면 같은 갱신 경로로 한 번 갱신 후 재시도, 강제 업데이트 여부를 먼저 판단(최신 버전 코드 없을 때도 안내), 다운로드 중복 요청 무시·앱 시작 때 남은 APK 정리. 테스트 14개 추가(전체 `testDebugUnitTest` 346개 통과)·`assembleDebug` 성공. 실기기 확인은 미실시. (`android/app/src/main/java/com/fridge/manager/core/network/TokenRefresher.kt`, `android/app/src/main/java/com/fridge/manager/core/network/AuthNetwork.kt`, `android/app/src/main/java/com/fridge/manager/core/network/ApiService.kt`, `android/app/src/main/java/com/fridge/manager/core/update/InAppApkUpdater.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/main/java/com/fridge/manager/MainActivity.kt`, `android/app/src/test/java/com/fridge/manager/`, `docs/03-features/01-auth-and-household.md`, `docs/04-guides/02-android-setup.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 76 구현** — 리프레시 회전 응답을 못 받은 앱의 유예 시간(기본 120초) 안 재시도는 후속 토큰이 살아 있으면 새 토큰 재발급(모든 기기 로그아웃 방지), `refresh_tokens.replaced_by_id`(마이그레이션 `0016_add_refresh_replaced_by`). `cargo test` SQLite·PostgreSQL 각 279개 통과. (`server/src/routes/auth.rs`, `server/src/config.rs`, `server/src/db/migrate.rs`, `server/migrations/{postgres,sqlite}/0016_add_refresh_replaced_by.sql`, `server/tests/auth_security.rs`, `server/tests/auth_households.rs`, `server/.env.example`, `docs/02-architecture/03-database-erd.md`, `docs/02-architecture/04-api-spec.md`, `docs/03-features/01-auth-and-household.md`, `docs/04-guides/01-backend-setup.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 76·77 등록(구현 전)** — Android 인증·업데이트 교차 검토 결과: 리프레시 응답 유실 시 모든 기기 로그아웃(76, 서버), 로그아웃 경합·APK 다운로드 토큰 만료·강제 업데이트 누락·다운로드 중복(77). (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 75 구현** — 유통기한 알림을 한 번 실행 작업으로 바꿔 워커가 끝날 때마다 다음 KST 알림 시각을 다시 계산(절전 지연 누적 방지, 이전 주기 작업 정리), 유통기한 채널만 끈 경우도 꺼짐으로 판단, 로그아웃 시 마지막 알림 날짜 삭제, 알림으로 연 화면은 처음 생성될 때만 `임박` 목록으로 이동. 테스트 15개 추가(전체 `testDebugUnitTest` 332개 통과)·`assembleDebug` 성공. 실기기 확인은 미실시. (`android/app/src/main/java/com/fridge/manager/core/notification/`, `android/app/src/main/java/com/fridge/manager/domain/notification/`, `android/app/src/main/java/com/fridge/manager/core/datastore/NotificationPreferences.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/MainActivity.kt`, `android/app/src/test/java/com/fridge/manager/`, `docs/03-features/03-expiry-notification.md`, `docs/03-features/01-auth-and-household.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 74 구현** — 마이그레이션을 바꾸는 배포는 적용 전 즉시 DB 백업, 외부 DB라 리비전을 모를 때 마이그레이션 배포 실패 시 되돌리지 않음, 가장 최근 검증된 백업 보관, `setup-oci-backup.yml`이 `verify_backup.sh` 갱신. (`.github/workflows/deploy-server.yml`, `.github/workflows/setup-oci-backup.yml`, `scripts/backup_db.sh`, `scripts/tests/test_backup_db.py`, `docs/04-guides/01-backend-setup.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 74·75 등록(구현 전)** — 운영·Android 백그라운드 작업 교차 검토 결과: 마이그레이션 배포 전 DB 백업, 외부 DB일 때 되돌리기 보호, 검증된 백업 보관, 백업 설정 워크플로 누락(74). 알림 시각 밀림, 채널만 끈 경우, 로그아웃 시 마지막 알림 날짜, 회전 시 다시 이동(75). (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 73 구현** — 부족 재료 장보기 추가가 아직 사지 않은 같은 이름·요청 안 중복을 건너뛰고(`skipped_names`), PostgreSQL에서 가구 단위 `Shopping` 잠금으로 직렬화. 앱은 건너뛴 재료를 안내. (`server/src/routes/menu_recommendations.rs`, `server/src/ai/schema.rs`, `server/src/services/household_lock.rs`, `server/tests/ai_menu_api.rs`, `android/app/src/main/java/com/fridge/manager/domain/menu/MissingShoppingMessage.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `docs/02-architecture/04-api-spec.md`, `docs/03-features/05-ai-menu-recommendation.md`)
- **2026-12-15**: **Phase 73 등록(구현 전)** — 부족 재료 장보기 추가 시 이미 담긴(아직 사지 않은) 재료·같은 요청 안 중복 이름 건너뛰기, 동시 요청 직렬화. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 72 구현** — `부족 재료 N개 장보기에 추가`·우리집 만들기·참여 진행 중 중복 실행 방지와 버튼 비활성(부족 재료는 성공 뒤 선택 해제), 가구 전환 시 새 가구 id를 먼저 저장하고 이전 가구에서 시작한 동작 결과는 현재 가구일 때만 반영(등록 중 전환 시 새 가구 입력 유지), 기본 유통기한 날짜 KST 기준, 동기화 실패 문구에서 예외 원문 제거. 테스트 6개 추가(전체 `testDebugUnitTest` 314개 통과)·`assembleDebug` 성공. 실기기 확인은 미실시. (`android/app/src/main/java/com/fridge/manager/ui/main/ActionGuards.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/AddItemDraftState.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/TodayMenuScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/AuthOnboardingScreen.kt`, `android/app/src/main/java/com/fridge/manager/MainActivity.kt`, `android/app/src/test/java/com/fridge/manager/ui/main/ActionGuardsTest.kt`, `docs/03-features/01-auth-and-household.md`, `docs/03-features/02-storage-and-inventory.md`, `docs/03-features/04-shopping-list.md`, `docs/03-features/05-ai-menu-recommendation.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 71 구현, Phase 72 등록** — 진단 리포트·기능 제안 사용자별 하루 20건 제한(`429 DAILY_SUBMISSION_LIMIT`), `CORS_ALLOW_ORIGINS=*`일 때 자격 증명 허용 제거. Android 화면 상태 교차 검토 결과 등록: 부족 재료 장보기·우리집 만들기 중복, 가구 전환 뒤 늦은 결과 반영(72). `cargo test` SQLite·PostgreSQL 각 277개 통과. (`server/src/services/diagnostics.rs`, `server/src/routes/diagnostics/mod.rs`, `server/src/routes/feedback.rs`, `server/src/lib.rs`, `server/tests/diagnostics_api.rs`, `server/tests/health.rs`, `docs/02-architecture/04-api-spec.md`, `docs/04-guides/01-backend-setup.md`)
- **2026-12-15**: **Phase 71 등록(구현 전)** — 서버 보안 교차 검토(높음·중간 없음) 낮은 위험 항목: 진단·제안 사용자별 하루 작성 제한, CORS `*`일 때 자격 증명 허용 제거. (`docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 68·70 구현** — 한글 유튜브 제목 HTML 엔티티 해석 패닉 수정, 추천 파이프라인 패닉 시 작업 `FAILED` 기록·남은 사용량 예약 해제, `activity_logs (household_id, id)` 인덱스(마이그레이션 `0015_add_activity_household_ix`). 처음 붙인 리비전 이름이 `alembic_version` 32자 제한을 넘어 PostgreSQL에서만 실패하는 것을 테스트로 발견해 줄이고 길이 테스트 추가. `cargo test` SQLite·PostgreSQL 각 276개 통과. (`server/src/ai/tools.rs`, `server/src/ai/quota.rs`, `server/src/routes/menu_recommendations.rs`, `server/src/db/migrate.rs`, `server/migrations/{postgres,sqlite}/0015_add_activity_household_ix.sql`, `server/tests/ai_menu_api.rs`, `docs/02-architecture/03-database-erd.md`, `docs/03-features/05-ai-menu-recommendation.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 69 구현** — 가구별 변경 번호(`HouseholdSyncGuard`)로 늦은 품목·보관 장소·장보기 목록 응답이 방금 한 변경을 덮어쓰지 않게 함(겹치면 1회 다시 받음), 서버 성공 뒤 응답을 Room에 먼저 반영하고 후속 동기화·변경 이력 새로고침 실패는 성공으로 처리(장보기 중복 추가·`냉장고에 넣기` 재시도 `409` 방지), 알림 워커 `runCatchingCancellable`·저장소 동기화 사용. 테스트 8개 추가(전체 `testDebugUnitTest` 308개 통과)·`assembleDebug` 성공. (`android/app/src/main/java/com/fridge/manager/data/repository/HouseholdSyncGuard.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/core/notification/ExpiryCheckWorker.kt`, `android/app/src/test/java/com/fridge/manager/data/repository/`, `docs/03-features/02-storage-and-inventory.md`, `docs/03-features/04-shopping-list.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 67 구현, Phase 68·69·70 등록** — AI 워커 인증 오류를 예외 타입 기준으로 판별(출력 검증 오류는 문자열 추측 안 함), 배포 로그에 적용 후 DB 리비전 출력. 교차 검토 결과 등록: AI 추천 유튜브 제목 패닉·예약 누수(68), Android 오래된 새로고침 덮어쓰기·성공 후 동기화 실패(69), 활동 기록 인덱스(70). (`legacy/fastapi-server/app/services/menu_agent.py`, `legacy/fastapi-server/tests/test_ai_worker.py`, `.github/workflows/deploy-server.yml`, `docs/01-planning/02-roadmap.md`)
- **2026-12-15**: **Phase 67 등록(구현 전)** — AI 워커 인증 오류 판별을 예외 타입 기준으로, 배포 로그에 적용 후 DB 리비전 출력. (`docs/01-planning/02-roadmap.md`)
- **2026-12-14**: **Phase 65·66 병합 확인** — 워커 사용량 기록 오류가 `raise_error=True`로 추천 실패가 되지 않도록 `on_llm_end`에서 기록 오류는 로그만 남기게 보완. 합친 상태에서 `cargo test` SQLite·PostgreSQL 각 273개, 워커 테스트 28개 통과. (`legacy/fastapi-server/app/services/menu_agent.py`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-14**: **Phase 66 구현** — 서버가 워커 요청에 `deadline_seconds`(보정한 HTTP 제한 시간 − 5초)를 보내고, 워커는 SUPERVISOR 재시도 1회·LLM 호출마다 제한 시간을 남은 시간으로 줄이며 마감이 지나면 LLM·Gemini 검색을 시작하지 않고 `504 AI_TIMEOUT`(사용량 포함)으로 끝냄(Rust는 사용량 기록 후 `fast` 폴백). 워커 HTTP 제한 시간은 `fast` 폴백 90초를 남기도록 보정(상한 최소 10초). 워커 pytest 7개·Rust 테스트 1개 추가(SQLite·PostgreSQL 각 271개 통과). (`server/src/config.rs`, `server/src/ai/agent.rs`, `server/src/ai/worker.rs`, `server/tests/ai_py_worker.rs`, `legacy/fastapi-server/app/worker.py`, `legacy/fastapi-server/app/services/menu_agent.py`, `legacy/fastapi-server/app/services/ai_quota.py`, `legacy/fastapi-server/tests/test_ai_worker.py`, `server/.env.example`, `docs/03-features/05-ai-menu-recommendation.md`)
- **2026-12-14**: **Phase 65 구현** — 리프레시 토큰 회전·재사용 처리를 PostgreSQL 사용자 단위 advisory lock으로 직렬화(재사용 시 진행 중 회전의 새 토큰도 폐기), 운영 환경에서 HS256·HS384·HS512가 아닌 `JWT_ALGORITHM` 기동 차단. 테스트 2개 추가. (`server/src/routes/auth.rs`, `server/src/services/household_lock.rs`, `server/src/config.rs`, `server/tests/auth_security.rs`, `docs/03-features/01-auth-and-household.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-14**: **Phase 65·66 등록(구현 전)** — 인증·AI 워커 교차 검토 결과: 리프레시 토큰 재사용 감지 경합·JWT 알고리즘 검증(65), AI 워커 전체 제한 시간(66). (`docs/01-planning/02-roadmap.md`)
- **2026-12-14**: **Phase 62·63 병합, 보완** — 병합 후 교차 검토에서 보관 장소 연쇄 삭제가 `media_uploads` → 품목 순으로 잠가 품목 수정·삭제·사진 정리와 교착할 수 있음을 확인, PostgreSQL에서 품목 행을 먼저 잠그도록 수정하고 전역 잠금 순서에 `media_uploads` 추가. `cargo test` SQLite·PostgreSQL 각 270개 통과. (`server/src/routes/locations.rs`, `server/src/services/household_lock.rs`, `server/tests/media_uploads.rs`)
- **2026-12-14**: **Phase 63 구현** — 전역 잠금 순서(가구 advisory lock → 보관 장소 행 → 장보기 행 → 품목 행 → 묶음 행, 같은 단계는 id 순)를 `household_lock.rs`에 문서화하고 맞춤: `냉장고에 넣기`는 장보기 행·합칠 품목 행을 id 순으로 먼저 잠금(잠그기 전에 보이던 행이 사라지면 Phase 51과 같이 `409 SHOPPING_ITEM_ALREADY_MOVED`), 카테고리 삭제는 카테고리 가구 잠금 뒤 장보기 → 품목 순으로 id 순 잠금 후 일괄 수정, 품목 수정은 이동할 장소를 품목보다 먼저 확인·잠금, 로그인 실패 카운터는 잠금 만료 판단까지 한 문장 `UPDATE … CASE`로 처리. 테스트 4개 추가(SQLite·PostgreSQL 각 262개 통과). (`server/src/services/household_lock.rs`, `server/src/routes/shopping_items.rs`, `server/src/routes/categories.rs`, `server/src/routes/items.rs`, `server/src/routes/auth.rs`, `server/tests/concurrency.rs`, `docs/03-features/02-storage-and-inventory.md`, `docs/03-features/04-shopping-list.md`, `docs/03-features/01-auth-and-household.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-14**: **Phase 62 구현** — 사진 업로드 키 발급 기록 `media_uploads`(마이그레이션 `0014_add_media_uploads`, 기존 품목 키를 연결된 키로 백필), 발급된 키만·발급자만·만료(300초) 전 업로드, 품목 연결 전 같은 사용자 재업로드 허용·연결 후 `409 MEDIA_ALREADY_UPLOADED`, 품목 등록·수정 시 미발급·업로드 전·다른 품목 키 거부(같은 트랜잭션에서 연결), 사진 교체·삭제·품목 삭제·보관 장소 일괄 삭제·`detail` 정리 때 기록 정리, 만료 24시간 지난 미사용 키·파일 주기 정리(커밋 뒤 파일 삭제), `detail` 사진 정리 경합 수정. 앱 변경 없음. 테스트 7개 추가(SQLite·PostgreSQL 각 265개 통과). (`server/migrations/{postgres,sqlite}/0014_add_media_uploads.sql`, `server/src/db/migrate.rs`, `server/src/services/media.rs`, `server/src/routes/media.rs`, `server/src/routes/items.rs`, `server/src/routes/locations.rs`, `server/src/jobs.rs`, `server/tests/media_uploads.rs`, `server/tests/inventory_locations_items.rs`, `docs/02-architecture/03-database-erd.md`, `docs/02-architecture/04-api-spec.md`, `docs/03-features/02-storage-and-inventory.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-14**: **Phase 64 구현** — 세션 만료(토큰 갱신 거절) 시 보내지 못한 장보기 체크를 Room에서 지우기 전 사용자 id와 함께 기기 보관함(`PendingPurchaseVault`)에 옮기고, 같은 사용자가 다시 로그인하면 Room에 대기 상태로 되살려 기존 전송 경로(목록 새로고침 전 전송·`404` 삭제·연결 문제면 대기 유지·연결 복구·로그아웃 전 확인)로 보냄, 다른 사용자가 로그인하면 버림(처리 전 앱 종료로 남은 이전 사용자 캐시도 삭제). 직접 로그아웃은 Phase 55 그대로·보관함도 삭제. 만료 신호를 `SharedFlow` 이벤트에서 상태(`expiredPending` + `consumeExpired()`)로 바꿔 구독 전 만료도 처리, 로그인 직전 남은 만료를 먼저 처리하고 로그인과 직렬화. 테스트 17개 추가·1개 교체(순수 JVM 15개 직접 실행 통과, Robolectric과 전체 `testDebugUnitTest`는 Maven Central `429`로 미실행 → CI 확인)·`assembleDebug` 성공. 실기기 확인은 미실시. (`android/app/src/main/java/com/fridge/manager/core/datastore/PendingPurchaseVault.kt`, `android/app/src/main/java/com/fridge/manager/core/datastore/SessionEvents.kt`, `android/app/src/main/java/com/fridge/manager/core/di/AppModule.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/test/java/com/fridge/manager/`, `docs/03-features/01-auth-and-household.md`, `docs/03-features/04-shopping-list.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-14**: **Phase 57 보완** — 배포 실패 시 DB 마이그레이션 리비전이 바뀌었으면 자동 되돌리기를 하지 않음. (`.github/workflows/deploy-server.yml`, `docs/04-guides/01-backend-setup.md`)
- **2026-12-14**: **Phase 63·64 등록(구현 전)** — 오늘 변경 전체 교차 검토 결과: 잠금 순서·교착 방지(63), 세션 만료 시 보내지 못한 장보기 체크 보존(64). (`docs/01-planning/02-roadmap.md`)
- **2026-12-14**: **Phase 62 등록(구현 전)** — 사진 키 발급 기록·재사용 방지·미사용 파일 정리. (`docs/01-planning/02-roadmap.md`)
- **2026-12-14**: **Phase 59·60 병합, Phase 60 보완** — 기본 카테고리 첫 생성 동시 요청 `500` 수정. 병합 후 `cargo test` SQLite·PostgreSQL 각 258개 통과. (`server/src/services/categories.rs`, `server/tests/concurrency.rs`)
- **2026-12-14**: **Phase 60 구현** — 가구 단위 advisory lock(`pg_advisory_xact_lock(int4, int4)`, 보관 장소·카테고리 범위 분리) 헬퍼 추가, 보관 장소 삭제는 가구 잠금 + 대상 행 `FOR UPDATE` 뒤 확인·삭제(`cascade`는 하위 장소도 잠금), 상위 장소 변경은 가구 잠금 뒤 순환 검사, 품목 등록·이동·`냉장고에 넣기`·하위 장소 생성은 장소 행 `FOR KEY SHARE`로 조회해 동시에 삭제된 장소는 FK 위반 `500` 대신 `404`, 카테고리 생성·수정은 가구 잠금 뒤 이름 검사·유니크 위반은 `409 CATEGORY_CONFLICT`, 보관 장소·카테고리·장보기 `PATCH`는 바뀐 것이 있을 때만 활동 기록(장보기는 `updated_by`만 바뀌는 경우도 제외). FK 정의는 그대로(마이그레이션 없음). 테스트 4개 추가(SQLite·PostgreSQL 각 251개 통과). (`server/src/services/household_lock.rs`, `server/src/routes/locations.rs`, `server/src/routes/categories.rs`, `server/src/routes/items.rs`, `server/src/routes/shopping_items.rs`, `server/src/routes/auth.rs`, `server/src/error.rs`, `server/tests/concurrency.rs`, `server/tests/inventory_hardening.rs`, `docs/02-architecture/04-api-spec.md`, `docs/03-features/02-storage-and-inventory.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-14**: **Phase 59 구현** — 마지막 구성원이 나가면 남은 초대 코드 삭제(가구 데이터 유지), 방장 없는 가구 참여 거부 `409 HOUSEHOLD_HAS_NO_OWNER`, 탈퇴·참여·방장 넘기기·초대 코드 발급에 가구 행 잠금(PostgreSQL `FOR UPDATE`) 후 역할 재확인, 방장 넘기기 `PATCH /households/{id}/members/{user_id}`(`{"role":"OWNER"}`). 테스트 6개 추가(SQLite·PostgreSQL 각 253개 통과). 앱 화면은 별도 Phase(Stitch 시안 필요). (`server/src/routes/households.rs`, `server/tests/household_ownership.rs`, `docs/02-architecture/04-api-spec.md`, `docs/03-features/01-auth-and-household.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-14**: **Phase 61 구현** — 사진을 크기만 먼저 읽고 `inSampleSize`로 줄여 디코딩(50MP 이상도 저메모리 처리), `ExifInterface`로 EXIF 방향(회전·반전) 반영, 최저 품질로도 용량 제한(상세 512,000·썸네일 102,400바이트, 서버와 같음)을 넘으면 `0.8`배씩 최대 6회 축소해 다시 압축·끝내 넘으면 올리지 않고 안내, 메모리 부족도 한국어 안내. 테스트 14개 추가(순수 JVM, 직접 실행 통과 — 전체 `testDebugUnitTest`는 Maven Central `429`로 미실행 → CI 확인)·`assembleDebug` 성공. 실기기 확인은 미실시. (`android/app/src/main/java/com/fridge/manager/core/media/ImageCompressor.kt`, `android/app/src/main/java/com/fridge/manager/core/media/PhotoSizing.kt`, `android/app/src/test/java/com/fridge/manager/core/media/PhotoSizingTest.kt`, `android/gradle/libs.versions.toml`, `android/app/build.gradle.kts`, `docs/03-features/02-storage-and-inventory.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-14**: **Phase 59–61 등록(구현 전)** — 3차 코드 점검 결과: 소유자 없는 가구 방지·소유자 넘기기 API(59), 보관 장소·카테고리 동시 변경 안전성(60), 사진 첨부 메모리·방향(61). (`docs/01-planning/02-roadmap.md`)
- **2026-12-14**: **Phase 58 등록·구현** — 앱 AI 메뉴 폴링 시간을 120초 → 260초로 늘려 서버 작업 제한 시간(240초)과 맞춤. (`android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `docs/03-features/05-ai-menu-recommendation.md`)
- **2026-12-14**: **Phase 57 CI 실패 수정** — 백업 스크립트의 `pipefail` + `grep -q` SIGPIPE 경합 제거. (`scripts/backup_db.sh`, `scripts/verify_backup.sh`)
- **2026-12-14**: **Phase 56 구현** — AI 메뉴 추천 작업 전체 제한 시간(`AI_MENU_JOB_DEADLINE_SECONDS`, 기본 240초, 정리 기준보다 짧게 보정)·`504 AI_TIMEOUT`, 성공·실패 기록은 `RUNNING`일 때만(늦은 결과 `AI_JOB_STALE`), 주기 정리 작업에서 멈춘 작업 정리, 워커 시간 초과·작업 중단 시 예약 추정치 기록(`TIMEOUT_ESTIMATE`), 사진 정리는 커밋 뒤 파일 삭제. 테스트 7개 추가(SQLite·PostgreSQL 각 247개 통과). (`server/src/routes/menu_recommendations.rs`, `server/src/ai/quota.rs`, `server/src/ai/agent.rs`, `server/src/jobs.rs`, `server/src/config.rs`, `server/src/services/media.rs`, `server/.env.example`, `server/tests/`, `docs/03-features/05-ai-menu-recommendation.md`, `docs/02-architecture/04-api-spec.md`, `docs/04-guides/01-backend-setup.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-14**: **Phase 57 구현** — 배포 시 VM을 워크플로 커밋(`GITHUB_SHA`)으로 맞추고 실패하면 직전 커밋·이미지(`fridge-server:previous`)로 되돌려 다시 기동(워크플로는 실패 유지), `deploy` Job을 `setup-oci-backup.yml`과 같은 `concurrency` 그룹 `oci-vm-ops`로 직렬화, `backup_db.sh` 임시 파일 `trap` 삭제·하루 넘은 임시 파일 정리·`local-db`인데 `postgres`가 꺼져 있으면 실패(`verify_backup.sh` 동일), systemd 단위 `ExecStartPre`로 로그 폴더 보장·`backup.log` 5MB 넘김, `compose.prod.yml` `api`·`caddy`·`postgres` 로그 제한과 `api` `256m`·`caddy` `128m` 메모리 한도(`postgres`는 복원 검증 때문에 한도 없음). 테스트 10개 추가(`scripts/tests` 38개 통과·6개 건너뜀), `shellcheck`·`actionlint`·`docker compose config` 통과, 배포 원격 스크립트는 모의 실행으로 성공·되돌리기·첫 배포 경로 확인. 실제 VM 확인은 미실시(운영 확인 항목 남김). (`.github/workflows/deploy-server.yml`, `.github/workflows/setup-oci-backup.yml`, `scripts/backup_db.sh`, `scripts/verify_backup.sh`, `scripts/systemd/fridge-db-backup.service`, `scripts/tests/test_backup_db.py`, `server/compose.prod.yml`, `docs/04-guides/01-backend-setup.md`, `docs/02-architecture/02-oci-always-free-infra.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-14**: **Phase 55 보완** — 로그아웃 전 대기 체크 전송 중 진행 표시·중복 실행 방지. (`android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/FamilyAndSettingsScreen.kt`, `android/app/src/main/java/com/fridge/manager/MainActivity.kt`)
- **2026-12-14**: **Phase 55 구현** — Room 스키마 내보내기(`android/app/schemas/` v6 JSON 보관), 파괴적 마이그레이션을 v1–v5에서 올라올 때만으로 축소(`fallbackToDestructiveMigrationFrom`), 로그아웃 전 모든 가구의 보내지 못한 장보기 체크 전송·남으면 `보내지 못한 장보기 체크 N건이 있어요. 로그아웃하면 사라져요.` 확인 대화상자(기존 로그아웃 대화상자 모양이라 Stitch 시안 없음), 세션 만료 시에는 확인 없이 정리. 테스트 10개 추가(순수 JVM 4개 통과, Robolectric 6개와 전체 `testDebugUnitTest`는 Maven Central `429`로 미실행 → CI 확인)·`assembleDebug` 성공. 실기기 확인은 미실시. (`android/app/build.gradle.kts`, `android/app/schemas/`, `android/app/src/main/java/com/fridge/manager/core/database/`, `android/app/src/main/java/com/fridge/manager/core/di/AppModule.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/main/java/com/fridge/manager/domain/shopping/LogoutPendingDecision.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/FamilyAndSettingsScreen.kt`, `android/app/src/main/java/com/fridge/manager/MainActivity.kt`, `docs/02-architecture/01-system-architecture.md`, `docs/03-features/04-shopping-list.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-14**: **Phase 56·57 등록(구현 전)** — 2차 코드 점검 결과: AI 메뉴 작업 시간 제한·사용량 기록·사진 정리 순서(56), 배포 커밋 일치·되돌리기·VM 작업 동시 실행 방지·백업 스크립트·컨테이너 로그(57). (`docs/01-planning/02-roadmap.md`)
- **2026-12-14**: **Phase 55 등록(구현 전)** — Room 스키마 내보내기, 파괴적 마이그레이션 범위 축소, 로그아웃 전 보내지 못한 장보기 체크 전송·안내. (`docs/01-planning/02-roadmap.md`)
- **2026-12-14**: **Phase 52 구현** — 알림 시각이 바뀌었을 때만 `CANCEL_AND_REENQUEUE`로 다시 예약(같으면 `KEEP`), `전체` 탭 알림 설정에 권한 상태 안내·`권한 허용`/`설정 열기`, 알림을 보내지 못한 날 `lastNotifiedDate` 미기록. 테스트 23개 추가(순수 JVM 18개 통과, Robolectric 5개와 전체 `testDebugUnitTest`는 Maven Central `429`로 미실행 → CI에서 확인)·`assembleDebug` 성공. 실기기 확인은 미실시(KVM 없음). (`android/app/src/main/java/com/fridge/manager/core/notification/`, `android/app/src/main/java/com/fridge/manager/domain/notification/`, `android/app/src/main/java/com/fridge/manager/core/datastore/NotificationPreferences.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/NotificationPermissionNotice.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/FamilyAndSettingsScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/MainActivity.kt`, `android/app/build.gradle.kts`, `docs/03-features/03-expiry-notification.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-14**: **Phase 54 구현** — 월별 통계를 `items.finished_at`(소비·폐기 시각) 기준으로 변경(마이그레이션 `0013_add_item_finished_at`, 활동 기록으로 백필 보정), 사진 정리 기준도 `finished_at`, 소비·개봉 수량에 Phase 50 수량 검증 적용, API 스펙에 `GET /items/stats`·`POST /auth/dev-login`·`PUT /media/upload/{key}`·`GET /media/{key}` 추가. 테스트 3개 추가(SQLite·PostgreSQL 각 240개 통과). (`server/migrations/{postgres,sqlite}/0013_add_item_finished_at.sql`, `server/src/db/migrate.rs`, `server/src/routes/items.rs`, `server/src/routes/items/lots.rs`, `server/src/services/media.rs`, `server/tests/inventory_hardening.rs`, `server/tests/input_validation.rs`, `docs/02-architecture/03-database-erd.md`, `docs/02-architecture/04-api-spec.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-14**: **Phase 53 구현** — AI 메뉴 폴링 취소를 오류로 처리하지 않음(`runCatchingCancellable`), 품목 동작 오류 문구 통일·이력 새로고침 실패 분리, 토큰 갱신 거절 시 로그아웃과 같은 정리·안내(`SessionEvents`), 화면 복귀 시 D-day 날짜(KST) 재계산·`+N일` KST 기준, 가구 전환 시 필터 초기화. 테스트 18개 추가(컴파일·`assembleDebug` 성공, 실행은 Maven Central `429`로 로컬 미실시 — CI 확인 필요). 실기기 확인은 미실시. (`android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/core/network/AuthNetwork.kt`, `android/app/src/main/java/com/fridge/manager/core/datastore/SessionEvents.kt`, `android/app/src/main/java/com/fridge/manager/core/coroutines/RunCatchingCancellable.kt`, `android/app/src/main/java/com/fridge/manager/domain/usecase/KstToday.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/InventoryScreen.kt`, `docs/03-features/`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-14**: **Phase 54 등록(구현 전)** — 월별 통계 기준 시각(`finished_at`) 분리, 소비·개봉 수량 검증, API 스펙 누락 엔드포인트 보완. (`docs/01-planning/02-roadmap.md`)
- **2026-12-14**: **Phase 51 구현** — PostgreSQL에서 수량·묶음을 바꾸는 요청은 품목 행을 `FOR UPDATE`로 먼저 잠금, `냉장고에 넣기` 중복 입고 시 `409 SHOPPING_ITEM_ALREADY_MOVED`, 가입 인원 상한을 advisory lock으로 직렬화. 동시 요청 테스트 4개 추가(SQLite·PostgreSQL 각 231개 통과). (`server/src/routes/items.rs`, `server/src/routes/items/lots.rs`, `server/src/routes/shopping_items.rs`, `server/src/routes/auth.rs`, `server/tests/concurrency.rs`, `docs/02-architecture/04-api-spec.md`, `docs/03-features/04-shopping-list.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-14**: **Phase 50 구현** — 수량 검증 통일(반올림 후 `> 0`·`<= 99,999,999.99`, 묶음 합계 상한), `sort_order` `INTEGER` 범위, 품목 검색어 100자 상한·`LIKE` 이스케이프, 잠금 만료 후 로그인 실패 카운터 1회부터 다시 셈. 서버 테스트 6개 추가(SQLite·PostgreSQL 각 233개 통과). (`server/src/routes/items/common.rs`, `server/src/routes/items.rs`, `server/src/routes/items/lots.rs`, `server/src/routes/shopping_items.rs`, `server/src/routes/locations.rs`, `server/src/routes/categories.rs`, `server/src/routes/auth.rs`, `server/tests/input_validation.rs`, `docs/02-architecture/04-api-spec.md`, `docs/03-features/06-item-lots.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-14**: **Phase 49 등록·구현, Phase 50–53 등록(구현 전)** — CI Robolectric jar 캐시·재시도. 코드 점검으로 찾은 서버 입력 검증·로그인 잠금(50), PostgreSQL 동시 요청 안전성(51), 알림 시각·권한(52), Android 화면 상태·오류 처리(53) 등록. (`.github/workflows/pr-check.yml`, `.github/workflows/deploy-android-apk.yml`, `docs/01-planning/02-roadmap.md`)
- **2026-12-14**: **Phase 48 등록·구현** — 만료 후 7일 지난 리프레시 토큰·초대 코드를 주기 정리 작업에서 삭제. 서버 테스트 3개 추가(SQLite·PostgreSQL 각 227개 통과). 운영 확인은 미실시. (`server/src/services/auth_cleanup.rs`, `server/src/jobs.rs`, `server/tests/auth_security.rs`, `docs/02-architecture/03-database-erd.md`)
- **2026-12-14**: **Phase 47 등록·구현** — 연결 복구를 감지해 밀린 장보기 체크·동기화 실패를 스스로 다시 동기화. 테스트 5개 추가(전체 218개 통과). 실기기 확인은 미실시. (`android/app/src/main/java/com/fridge/manager/core/network/NetworkAvailabilityMonitor.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `docs/03-features/04-shopping-list.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-14**: **Phase 46 등록·구현** — 장보기 구매 체크를 기기에 먼저 반영하고 오프라인이면 대기 후 다음 동기화 때 전송. 테스트 9개 추가(전체 213개 통과). 실기기 확인은 미실시. (`android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/main/java/com/fridge/manager/core/database/Daos.kt`, `android/app/src/main/java/com/fridge/manager/core/database/Entities.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/ShoppingListScreen.kt`, `docs/03-features/04-shopping-list.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-14**: **Phase 45 등록·구현** — 백업 복원 자동 검증(`verify_backup.sh`)을 일일 백업에 연결, 통합 테스트 8개. 운영 VM 확인은 미실시. (`scripts/verify_backup.sh`, `scripts/backup_db.sh`, `scripts/tests/test_verify_backup.py`, `docs/04-guides/01-backend-setup.md`)
- **2026-12-14**: **Phase 44 등록·구현** — PR 단계 Android·스크립트 자동 검사 워크플로 `pr-check.yml` 추가. (`.github/workflows/pr-check.yml`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-14**: **Phase 43 등록·완료** — 오프라인·지연 상황 Room 캐시 폴백 자동 테스트(`OfflineCacheFallbackTest` 10개, Robolectric) 추가, 오프라인 오류 문구 수정(`NetworkErrorMessages`, 테스트 3개). `testDebugUnitTest` 204개 통과. Phase 5·39의 해당 항목 체크. (`android/app/build.gradle.kts`, `android/gradle/libs.versions.toml`, `android/app/src/test/java/com/fridge/manager/data/repository/OfflineCacheFallbackTest.kt`, `android/app/src/main/java/com/fridge/manager/core/network/NetworkErrorMessages.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-14**: **Phase 42 등록·구현** — `전체` 탭 메뉴 묶음 카드 3개에 제목 추가(시안 `4b72cc33…` 반영). `testDebugUnitTest`(191개)·`assembleDebug` 통과, 화면 확인은 미실시. (`android/app/src/main/java/com/fridge/manager/ui/screens/FamilyAndSettingsScreen.kt`, `docs/04-guides/05-ui-design-guidelines.md`)
- **2026-12-14**: **Phase 41 Android 구현** — `TodayMenuScreen.kt` 조건 카드 축소(주재료 선택·냉장고 재료만·AI 엔진 선택을 `추천 조건 설정` 시트로 이동), `무료 AI 잔여 사용량` 카드·`이번 추천 사용량` 줄 삭제(`AiFreeUsageDashboardCard`·`RecommendationUsageStrip` 제거), 잔여 적음 한 줄 안내, `최근 추천` 시각 칩, 메뉴 카드 접기/펼치기, 부족 재료 한 행 표시. `TodayMenuLogic`에 요약 문구 함수 추가, 단위 테스트 12개 추가(총 191개 통과)·`assembleDebug` 성공. 화면 확인은 미실시(KVM 없음). (`android/app/src/main/java/com/fridge/manager/ui/screens/`, `android/app/src/main/java/com/fridge/manager/domain/menu/TodayMenuLogic.kt`)
- **2026-12-14**: **Phase 41 등록(`오늘 메뉴` 화면 단순화, 구현 전)** — 조건 카드 축소, `무료 AI 잔여 사용량` 카드·`이번 추천 사용량` 줄 삭제, 메뉴 카드 접기, 부족 재료 한 행 표시, `최근 추천` 시각 칩. 명세 4.1절 추가, Stitch 시안 생성 요청. 앱 코드 변경 없음. (`docs/01-planning/02-roadmap.md`, `docs/03-features/05-ai-menu-recommendation.md`, `docs/04-guides/05-ui-design-guidelines.md`)
- **2026-12-14**: **Phase 8·24·28·30 Stitch 시안 생성·확정** — 구현은 끝났지만 시안이 없던 4개 Phase의 시안 7개를 v2 디자인 시스템으로 만들고 앱 코드와 대조(상단 앱바 제거, AI 엔진 선택 칩, 상태 칩 색, 완료 문구를 앱에 맞춰 수정). 체크박스 `[x]` 처리. 앱 코드 변경 없음. (`docs/01-planning/02-roadmap.md`, `docs/04-guides/05-ui-design-guidelines.md`)
- **2026-12-14**: **Phase 40 자동 설정 1차 실행 실패·대안 추가** — VM에 OCI 개인 키가 없어 OCI 호출 전 중단(리소스 변경 없음). 콘솔 PAR을 GitHub Secret `OCI_BACKUP_PAR_URL`로 받아 VM에 저장하는 경로를 워크플로에 추가. (`.github/workflows/setup-oci-backup.yml`, `docs/`)
- **2026-12-14**: **Phase 40 자동 설정 워크플로 추가** — `setup-oci-backup.yml`·`scripts/oci_backup_setup.py`로 콘솔 작업 없이 버킷·PAR·수명 주기·VM 등록·첫 업로드 확인을 수행(ampere-watcher OCI 키 재사용). 단위 테스트 9개 추가. (`.github/workflows/setup-oci-backup.yml`, `scripts/`, `docs/`)
- **2026-12-14**: **Phase 40 등록·구현(콘솔·VM 설정 제외)** — DB 백업 OCI Object Storage 원격 복사: `scripts/upload_backup_oci.sh`(쓰기 전용 PAR + curl), `backup_db.sh` 연동, 단위 테스트 7개 통과. 남은 일: OCI 콘솔 버킷·PAR 생성, VM PAR 등록·첫 업로드 확인, 원격 백업 복원 리허설. (`scripts/`, `docs/01-planning/02-roadmap.md`, `docs/04-guides/01-backend-setup.md`, `docs/02-architecture/02-oci-always-free-infra.md`)
- **2026-12-14**: **Phase 37 ampere-watcher 설정 항목 보류** — 사용자 결정으로 할 일 목록에서 제외(체크박스 → 보류 메모). 코드·운영 구성 변경 없음. (`docs/01-planning/02-roadmap.md`)
- **2026-12-13**: **Phase 39 등록·완료(실기기 E2E·오프라인 검증 제외)** — 앱 원본 `ApiService.kt`·`Dtos.kt`를 JVM에서 컴파일해 실행 중인 서버를 호출하는 클라이언트 계약 E2E `tools/android-api-contract/` 추가, 로컬 `fridge-server`(SQLite·PostgreSQL) 86/86 통과. Phase 5 E2E 항목에 진행 상황 주석. (`tools/android-api-contract/`, `docs/01-planning/02-roadmap.md`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-10**: **Phase 37·38 운영 배포 완료** — PR #7 머지 배포: 헬스체크·이미지 ID 대조·AI 워커 헬스 통과, 서버 오류 로그 0건, 품목 14·묶음 14 유지, APK v0.1.39 배포(health `latest_android_version_code` 39). 배포 후 이미지 정리가 처음 실행되어 `fridge-server`·`fridge-ai-worker` 최근 `<sha>` 태그 3개만 남김, 빌드 캐시 8.2GB → 3.2GB, 디스크 34% → 23%. 운영 스모크: health 200, 미인증 401, `/docs` 404. 실기기 화면 확인은 미실시.
- **2026-12-10**: **Phase 38 운영 DB 복제본 리허설 통과** — 마이그레이션 없음, 묶음 정합성 불일치 0, API E2E 73/73(합치기 시나리오 8개 포함), 서버 오류 로그 0건.
- **2026-12-10**: **Phase 38 구현 (Herdr 멀티 에이전트 `server-merge`·`android-merge`)** — 서버: `add_lot` 핵심을 `add_lot_to_item`으로 분리해 장보기 합치기와 공유, `merge_into_item_id`·`merged_item_ids`·`409 MERGE_UNIT_MISMATCH`, 통합 테스트 3개(PR #7 CI SQLite+PostgreSQL 통과). Android: `SameItemMatcher`, `냉장고에 넣기` 합치기 스위치·후보 선택, 등록 탭 안내 카드, 단위 테스트 179개 통과. 리드 결정: 장소는 경로 전체, 등록 탭 단위 미수정 시 이름만으로 찾기, 중간 실패 시 추가된 묶음 행 제거, 묶음 메모 200자 자르기.
- **2026-12-10**: **Phase 37 완료(ampere-watcher 제외)·Phase 38 등록** — 운영 VM에 `cron`이 없어 일일 DB 백업이 한 번도 돌지 않았던 것을 발견, systemd 타이머로 실가동하고 복원 리허설(행 수 일치) 통과. Phase 29 밀린 체크 2건 확인 후 완료 처리, VM `.env` 중복 키 2개 정리. 무료 티어 리소스 점검, 배포 이미지·빌드 캐시 자동 정리(`deploy-server.yml`, 최신 `<sha>` 3개 유지). Phase 38(다시 산 품목을 기존 품목 묶음으로 합치기) 명세·체크리스트 등록.
- **2026-12-10**: **Phase 35·36 운영 배포 완료** — PR #5 머지 배포에서 운영 마이그레이션 `0012_add_item_lots` 적용(품목 14 → 묶음 14 백필, ACTIVE 품목 중 묶음 없는 것 0), 헬스체크·이미지 ID 대조·AI 워커 헬스 통과, APK v0.1.38 배포(health `latest_android_version_code` 38). 운영 스모크: health 200, 미인증 401, `/docs` 404. 실기기 화면 확인은 미실시.
- **2026-12-10**: **Phase 36 운영 DB 복제본 리허설 통과** — 브랜치 이미지(로컬 Docker 빌드)를 VM으로 옮겨 운영 DB 복제본에서 마이그레이션 `0012_add_item_lots` 적용, 백필 정합성(묶음 없는 품목 0, 수량·상태·기한 불일치 0), API E2E 65/65(묶음 시나리오 8개 포함) 통과 후 정리. 배포 전 운영 DB 백업 `~/db-backups/fridge-pre-phase36-*.sql.gz`.
- **2026-12-10**: **Phase 35·36 구현 (Herdr 멀티 에이전트)** — 리드가 계약 문서(`06-item-lots.md`)·Stitch 시안 2종을 확정한 뒤 `server-lots`(server/)·`android-lots`(android/) 에이전트가 병렬 구현. 구현 중 계약 확정: `expiry_state` 값 `EXPIRING_SOON`, 같은 기한 PATCH 허용, `NONE` 전환 시 묶음 기한 비움, `INVALID_OPEN_QUANTITY`, 개봉 칩 중립색 등. 서버: 마이그레이션 `0012`, `routes/items/lots.rs`, 통합 테스트 `tests/item_lots.rs` 7개 — PR #5 CI에서 fmt·clippy·test(SQLite+PostgreSQL) 통과. Android: 묶음 DTO·Room v5·상세 시트 묶음 섹션·개봉/수정/추가 다이얼로그·등록 탭 묶음 행·알림 문구, 단위 테스트 143개 통과. Phase 35 프리셋 테스트 기대값 1건을 명세에 맞게 수정.
- **2026-12-10**: **Phase 34 운영 전환 완료** — PR #3 머지 배포에서 처음으로 `up -d`·헬스체크·이미지 ID 대조가 실제 실행되어 운영 `api`가 Rust(`fridge-server`)로 전환, 마이그레이션 `0011_add_ai_usage_logs` 적용(기존 사용자 2·품목 14 유지), AI 워커 헬스 통과. 같은 머지의 APK 배포가 실제 경로에 v0.1.37을 배포해 health `latest_android_version_code` 37 확인(경로 수정 검증) 후 잘못된 `~/'$HOME'` 폴더 삭제. 운영 스모크: health 200, 미인증 401, `/docs` 404, HTTP→HTTPS 308, CORS Origin 반사. 메모리: api 14MiB(FastAPI 대비 감소). 참고: `ampere-watcher`는 `config.toml`의 `fingerprint` 형식 오류로 대기 상태.
- **2026-12-10**: **Phase 34(운영 Rust 실전환·배포 파이프라인 결함 수정) 등록 및 구현** — OCI VM 점검 결과 Phase 25~33 서버 배포가 실제 미적용(운영 `api`가 FastAPI)임을 확인. 원인: `deploy-server.yml` 원격 스크립트의 `docker compose run`이 stdin을 소비해 `up -d`·헬스체크 없이 exit 0. 운영 DB 복제본 리허설(마이그레이션 `0010→0011`, `scripts/e2e_api.py` API E2E 57/57)에서 `CORS_ALLOW_ORIGINS=*` 기동 panic 추가 발견 → `server/src/lib.rs` 요청 Origin 반사로 수정(회귀 테스트 2개). 배포 후 실행 이미지 ID 대조, APK 배포 `OCI_APP_DIR`의 `$HOME` 해석 수정. VM `.env` `COMPOSE_PROFILES=local-db,py-ai` 통합(백업 보관), `~/'$HOME'/…/releases` APK를 실제 경로로 이전(인앱 업데이트 `latest_android_version_code` 36 복구), 롤백 이미지 `fridge-api-fastapi:rollback`(12-08 FastAPI, `0011` 인지) 태그. Docker `rust:1-slim-trixie`에서 `cargo fmt --check`·`clippy -D warnings`·`cargo test` 통과.
- **2026-12-09**: **Phase 31·32·33 구현** — `Theme.kt` v2 색상·토큰 이름 정리(184곳), 가구 전환 체크 아이콘·`전체` 탭 `Menu` 아이콘, Stitch 디자인 시스템 v2 갱신 / 품목 수정 시트 사진 변경·삭제(`ItemPhotoPicker`, `UpdateItemRequest` 사진 필드, 업로드 후 PATCH) / 먹고 남긴 양 기본 100%. Gradle 8.12 `testDebugUnitTest`(100 passed)·`assembleDebug` 통과.
- **2026-12-09**: **Phase 33(먹고 남긴 양 기본값 100%) 등록** — 기본 프리셋 `절반 먹음` 선택 제거, 먹은 양 입력 전 기록 버튼 비활성.
- **2026-12-09**: **Phase 31(디자인 기준 정비·대비 개선)·Phase 32(품목 수정 시 사진 변경) 등록** — 디자인 지침 3절·`android/DESIGN.md`를 실제 앱 기준 v2로 재작성, 품목 수정 사진 변경 규칙을 `02-storage-and-inventory.md`·`04-api-spec.md`에 반영.
- **2026-12-09**: **Phase 30 보정** — 디자인 점검 중 `등록` 탭 입력칸(`SurfaceMuted` #F2F4F6)이 페이지 배경(`CanvasBackground` #F2F4F6)과 같은 색이라 보이지 않는 문제 발견 → 페이지 배경을 흰색으로 변경, 헤더·좌우 여백(20dp)을 다른 탭과 통일. `testDebugUnitTest`·`assembleDebug` 통과.
- **2026-12-09**: **Phase 30(품목 등록 탭 페이지) 구현 완료** — `AddItemScreen.kt` 신설(기존 시트 폼 이전, 하단 고정 CTA, `imePadding`, 보관 장소 없음 안내), `MainActivity` 하단 탭 5개·`consumeWindowInsets`, `InventoryScreen` 바텀시트 제거·`품목 추가` → `등록` 탭 이동, `AddItemDraftState.isSheetOpen` 제거·`defaultLocationId` 추가, 등록 성공 스낵바. Gradle 8.12 `testDebugUnitTest`(97 passed)·`assembleDebug` 통과. Stitch 시안은 생성 시간 초과로 미완료.
- **2026-12-09**: **Phase 30(품목 등록 바텀시트 → 하단 탭 페이지 전환) 등록** — 탭 구성·페이지 동작 규칙을 `02-storage-and-inventory.md` 2.2.3절, 화면 목록을 `05-ui-design-guidelines.md`에 반영.
- **2026-12-09**: **Phase 29(AI 오늘 메뉴 일일 한도 1회 → 3회) 등록** — 기본값 3회, 환경변수 조정·집계 규칙 유지, Android 안내 문구 동적화 방침을 `05-ai-menu-recommendation.md`·`04-api-spec.md`에 반영. 서버 기본값(`config.rs`, `.env.example`)·Android 문구(`MainViewModel`, `TodayMenuScreen`) 수정 완료, 테스트는 로컬 도구 미설치로 미실행.
- **2026-12-09**: **Phase 28 구현 완료** — `AiItemImport`(프롬프트·JSON 해석·카테고리/보관 장소 매칭), `AiItemImportSection`, 여러 품목 대기열, `testDebugUnitTest`(98 passed)·`assembleDebug` 통과. Stitch 시안은 미완료(MCP 미연결).
- **2026-12-09**: **Phase 28(AI 챗봇 JSON 붙여넣기 품목 자동 채우기) 등록** — 안내 프롬프트·JSON 형식·채우기 규칙을 `02-storage-and-inventory.md` 2.2.2절에 정의.
- **2026-12-09**: **Phase 27(품목 등록 시트 작성 내용 유지) 구현 완료** — `AddItemDraftState`(`MainViewModel` 소유), `InventoryScreen` 등록 시트 연동(목록 갱신 시 시트 유지, 실패 시 입력 유지·시트 내 오류, `초기화` 버튼), `testDebugUnitTest`(88 passed)·`assembleDebug` 통과.
- **2026-12-09**: **Phase 27(품목 등록 시트 작성 내용 유지) 등록** — 작성 중 입력이 동기화·시트 닫힘·탭 이동·등록 실패 시 사라지는 문제의 원인과 수정 방침(초안 상태 `MainViewModel` 유지)을 `02-storage-and-inventory.md`에 반영.
- **2026-12-09**: **Phase 26(Rust ↔ Python 하이브리드 실행) 구현 완료** — Python AI 워커(`legacy/fastapi-server/app/worker.py`, `Dockerfile.worker`), Rust 위임 클라이언트(`server/src/ai/worker.rs`, `agent.rs` `deepagents` 분기), `compose.prod.yml` `ai-worker`(프로필 `py-ai`)·`deploy-server.yml`·`.env.example` 및 관련 문서 반영. `cargo test` 211개(SQLite)·워커 `pytest` 통과. 워커는 기본 비활성이며 운영 기동은 미검증.
- **2026-12-09**: **Phase 26(Rust ↔ Python 하이브리드 실행) 등록** — Rust 미포팅 기능인 `deepagents` 파이프라인을 Python AI 워커(`legacy/fastapi-server/app/worker.py`)에 위임하는 계약을 `05-ai-menu-recommendation.md` 2.6절에 정의하고 로드맵에 등록.
- **2026-12-09**: **Phase 25(백엔드 Rust 전환) 구현·검증 완료** — 인증·가구, 재고, 장보기·진단·피드백·릴리스, AI 메뉴 추천(fast/stub, Phase 24 쿼터·라우팅) 라우터 포팅, `cargo test` 195개(SQLite + PostgreSQL) 및 FastAPI ↔ Rust 차등 비교 533/554 일치(허용 차이 21건 문서화), CI 이미지 빌드 → `docker save/load` 배포 파이프라인·롤백 절차 정리. Oracle ADB 지원 종료에 따라 인프라·백엔드 가이드·테스트 전략·AI 명세·`README.md`·`Agents.md`·`server/.env.example` 갱신. 운영 배포는 승인 후 `main` 머지 시 진행.
- **2026-12-09**: **Phase 25(백엔드 Rust 전환) 등록 및 공통 기반 구현** — FastAPI 서버를 `legacy/fastapi-server/`로 이동, `server/`에 Axum + SQLx 크레이트와 Alembic 호환 마이그레이션(PostgreSQL/SQLite) 추가.
- **2026-12-08**: **Phase 24(멀티 LLM 티어드 라우팅 & 무료 한도 사용량 관리) 백엔드·Android 구현 완료 및 크로스스택 계약 점검** — `server/`(`config.py` 버킷·라우팅·가드 설정, `ai_quota.py` 버킷 집계·`task_role` 라우팅·상위 모델 자동 강등·`429 AI_FREE_QUOTA_EXHAUSTED` 선점 전 판정, `gemini_client.py` `httpx` REST + Google Search Grounding·`gemini-3.8-flash` → `gemini-3.5-flash-lite`,`gemini-4-hydrogen` 폴백, `menu_agent.py` 사용량 기록·strict 가드, `db/models/ai_usage_log.py` + Alembic `0011_add_ai_usage_logs`, `/status` 확장·신규 `/usage`) 및 `android/`(`AiUsageLogic.kt`, `AiMenuPreferences.kt`, `TodayMenuPhase24Components.kt` 무료 AI 사용량 대시보드·모델 선택·`이번 추천 사용량`·한도 소진 안내 카드, `error.code` 기반 `429` 분리) 구현. 점검 결과 `provider_preference` 4종·`/status`·`/usage`·`usage_summary`·`AiQuotaBucketStatus`·`429` `details` 키가 서버↔Android 일치. 점검 중 `RUNNING` 자리표시 `model_name`이 상위 모델(`gpt-6-luna`)로 기록되던 문제를 `openai_bulk` 모델로 수정(`menu_recommendations.py`). 백엔드 `ruff check .` 통과·`pytest -q`(`224 passed, 1 skipped`, 수정 후 재검증), Android `testDebugUnitTest`(`81 passed`)·`assembleDebug` 통과. **Stitch MCP 시안 항목은 미완료**(구현이 시안 확정 전에 진행됨 — 후속 시안 생성·대조 필요).
- **2026-12-08**: **Phase 24 Gemini 기본 모델 변경** — `gemini_free` 기본 모델을 `gemini-3.8-flash`로 변경하고 선택적 폴백 `GEMINI_FALLBACK_MODELS=gemini-3.5-flash-lite,gemini-4-hydrogen` 반영 (`02-roadmap.md`, `05-ai-menu-recommendation.md`, `03-database-erd.md`, `04-api-spec.md`).
- **2026-12-08**: **Phase 24(멀티 LLM 티어드 라우팅 & 무료 한도 사용량 관리) 설계 문서 선 업데이트 및 등록** — `openai_bulk`(`gpt-5.6-luna`, 2,000,000 tok/day)·`openai_premium`(`gpt-6-luna`, 250,000 tok/day, 안전 임계치 이하 자동 강등)·`gemini_free`(`gemini-3.8-flash`, `httpx` REST + Google Search Grounding) 버킷, `provider_preference`, `AI_STRICT_FREE_TIER_GUARD=true`, `429 AI_FREE_QUOTA_EXHAUSTED`(한도 미차감), `ai_usage_logs`(Alembic `0011_add_ai_usage_logs`), `/status` 확장 및 신규 `/usage` 명세를 `05-ai-menu-recommendation.md`, `04-api-spec.md`, `03-database-erd.md`, `02-roadmap.md`에 반영. 백엔드·Android 구현 및 Stitch 시안은 미착수.
- **2026-12-08**: **Phase 23(AI 오늘의 메뉴 추천 고도화) 구현 완료 및 크로스스택 계약 점검** — `server/`(`MenuRecommendationRequest` `selected_item_ids`·`fridge_only`, 응답 확장 필드, 한도 선점 전 `400 INVALID_SELECTED_ITEMS`/`400 EMPTY_FRIDGE_INVENTORY` 검증, `BASIC_PANTRY_STAPLES` 기반 `verify_and_match_output`·`NO_FRIDGE_ONLY_MENU_FOUND`(동기 `422`/비동기 `FAILED`, 한도 미차감), 유튜브 허용 호스트·11자 ID 추출·oEmbed 실존 검증·선택적 `YOUTUBE_API_KEY`) 및 `android/`(`TodayMenuLogic`, `IngredientPickerBottomSheet`, `MenuGeneratingProgressCard`, 완료 추천 자동 선택, 냉장고 재료 전용 결과 카드·폴백 가이드, 유튜브 썸네일 프리뷰·`youtube-nocookie.com` 인앱 플레이어 도메인 허용 목록) 구현. 백엔드 `ruff check .` 통과·`pytest -q`(`153 passed, 1 skipped`), Android `testDebugUnitTest`(`56 passed`)·`assembleDebug` 통과, `AI_MENU_TEMPORARILY_DISABLED=false`로 AI 메뉴 추천 재활성화. 요청/응답 snake_case 키·에러 코드·한도 미차감·유튜브 보안 규칙 서버↔Android 일치 확인.
- **2026-12-08**: **Phase 23(AI 오늘의 메뉴 추천 고도화 — 내 냉장고 식재료 직접 선택 & 냉장고 재료 전용 추천 & 실행 중 스피너/완료 자동 반영 & 유튜브 영상 바로 보기) 설계 문서 선 업데이트 및 Stitch 시안 3종 확정** — `05-ai-menu-recommendation.md`, `04-api-spec.md`, `05-ui-design-guidelines.md`, `02-roadmap.md` 갱신 및 Stitch 시안(`58c35bd0d4484e9c81917298eec0b1b3`, `8eb38e1cc3e14fd8946349edced96dd4`, `6a1f02cd44cd4435aa47d19c069db325`) 등록.
- **2026-12-07**: **Phase 22(보안 진단 이슈 1~6 일괄 하드닝) 완료** — `server/`(`/health` `android_download_url` 제거·`Caddyfile`/`compose.prod.yml` 비인증 `/releases/` 정적 서빙 제거·인증 기반 `/releases/android/latest(.apk)` 신설, 인박스 `limit_inbox` 및 `InboxPrincipal` 운영자/본인 권한 분리, AI 추천 일일 한도 `RUNNING` 원자적 선점·`exclude_ingredients` 50자 제한, `/auth/refresh` 조건부 `UPDATE`) 및 `android/`(`ENABLE_IN_APP_APK_UPDATER=false` 기본 전환, `InAppApkUpdater` 호스트·경로·SHA-256·패키지/서명 검증, `TodayMenuScreen` `isSafeExternalWebUrl`, `TokenCipher` 평문 폴백 제거, `data_extraction_rules.xml`·`backup_rules.xml` D2D/백업 차단) 구현. 백엔드 `ruff check .`·`pytest -q`(`76 passed, 1 skipped`) 및 Android Gradle 8.12 `testDebugUnitTest`(`38 passed`)·`assembleDebug` 통과.
- **2026-12-06**: **Phase 21.2(OCI 미디어 영속 볼륨 `media_data` 쓰기 권한 `PermissionError` 핫픽스)** — 원격 진단 리포트 #1(`PUT /api/v1/media/upload/...` HTTP 500 `PermissionError`) 원인 해결을 위해 `server/Dockerfile`에 `/app/data/media` 선 생성·`appuser` 소유권 부여 및 `.github/workflows/deploy-server.yml` 배포 시 기존 `media_data` 볼륨 소유권 보정 추가.
- **2026-12-06**: **Phase 21.1(Google Play API 36 타겟팅 및 네이티브 디버그 심볼 포함)** — Google Play 필수 요구사항 충족을 위해 `compileSdk`/`targetSdk`를 `36`으로 상향하고 `release` 빌드에 `ndk.debugSymbolLevel = "SYMBOL_TABLE"` 적용.
- **2026-12-06**: **Phase 21(Google Play 내부 테스트 트랙 `.aab` 배포 및 CI 자동화) 구현 완료** — `applicationId`를 `com.mjcode.fridgemanager`로 전환(`namespace` 유지), `REQUEST_INSTALL_PACKAGES` 제거, `smoke_test_release_apk.sh` 동기화, `.github/workflows/deploy-android-apk.yml`에 서명된 `bundleRelease`(`.aab`) Artifact 및 `PLAY_SERVICE_ACCOUNT_JSON` 기반 `r0adkll/upload-google-play@v1`(`track: internal`) 자동 업로드 추가, Gradle 8.12 `testDebugUnitTest`·`assembleDebug`·`bundleDebug` 및 워크플로우 YAML 검증 통과.
- **2026-12-06**: **Phase 20(앱 시작 · 서버 연결 게이트, 401 토큰 갱신 OkHttp 데드락 수정 및 타임아웃 로깅 보완) 구현 완료** — `AppModule`(`@Named("authRefresh")` 전용 `OkHttpClient`/`ApiService` 분리 및 메인 `maxRequestsPerHost=16`), `AuthNetwork`(`TokenAuthenticator` 전용 클라이언트 주입), `LaunchConnectionDiagnostics`·`LaunchConnectionGateScreen`·`FridgeRepository`·`MainViewModel`·`MainActivity`·`AndroidManifest`(`ACCESS_NETWORK_STATE`) 구현, `AuthNetworkTest`(동시 5요청 401 데드락 회귀 테스트)·`LaunchConnectionGateTest`(예외 6종 분류·로그 포맷 테스트) 추가 및 Gradle 8.12 `testDebugUnitTest`(21 passed)·`assembleDebug` 통과.
- **2026-12-06**: **Phase 20(앱 시작 · 서버 연결 게이트 및 연결 실패 상세 진단 로깅) 등록 및 Stitch 시안 2종 생성** — 로그인과 별개로 앱 진입 시 서버 연결(`/api/v1/health`)을 먼저 확인하고 연결 실패 원인을 자동 로그 기록·표시하는 런치 게이트 화면 시안(`a67c73b93e654585a921a3d9c618c78b`, `32b21460fa3448408b94295899b3c144`)을 생성하고 `05-ui-design-guidelines.md` 및 `02-roadmap.md`에 등록.
- **2026-11-21**: Phase 3.5 (Google Stitch MCP 기반 UI/UX 디자인 확정) 단계 및 마일스톤 플로우차트 추가, Phase 4에 Stitch 확정 디자인 기준 반영 명시.
- **2026-11-21**: Stitch 확정 시안(`Fresh Kitchen Material`) 기반 Android Jetpack Compose UI 구현 완료 (`Theme.kt`, `AuthOnboardingScreen.kt`, `InventoryScreen.kt`, `FamilyAndSettingsScreen.kt`, `MainActivity.kt`) 및 `testDebugUnitTest` 통과.
- **2026-11-21**: 백엔드 `pytest` 9건 전체 통과 확인; Android 품목 보관 장소 이동(`moveItem`) 및 상단 가구 스위처(`switchHousehold`) 추가 후 `testDebugUnitTest` 통과.
- **2026-11-21**: `SM_S911N` 실기기 디버그 APK 설치(`app-debug.apk`), `adb reverse tcp:8080 tcp:8080` 포트 포워딩, FastAPI(`127.0.0.1:8080`) 라이브 E2E API 스모크 테스트(`LIVE_E2E_OK`) 및 `ruff check` 통과 확인.
- **2026-11-21**: **Phase 4.5 (품목 사진 등록·상세조회 및 경량 스토리지 연동)** 신설 — Stitch MCP 시안·설계 문서 완료 체크 및 백엔드(`server/`)·Android(`android/`) 구현 항목 등록.
- **2026-11-21**: **Phase 4.5 백엔드·Android 구현 완료** — `detail_image_key`/`thumb_image_key` Alembic 마이그레이션(`0003_add_item_image_keys`), `/items/photo-upload-url` 및 미디어 업로드/서빙 API(`pytest` 10건 통과), Android 2단계 WebP 압축(`ImageCompressor`), 카메라·앨범 피커, 등록 프리뷰 및 목록 썸네일·상세 고해상도 이미지 조회 구현(`testDebugUnitTest` 통과).
- **2026-11-21**: **Phase 5에 백엔드·Android APK 보안 하드닝 신규 요구사항 추가** — 기존 미구현 계획 항목을 제외하고 새롭게 도출된 보안 설계(운영 Fail-Fast 검증, 토큰 소유권·재사용 탈취 감지, 초대 코드 원자적 차감 및 Rate Limiting, `/health` 내부 예외 마스킹, `network_security_config.xml` Release HTTPS 강제, 백업 제외, 로그아웃 시 서버·Room·WorkManager 일괄 정리, 로그 헤더 마스킹 및 `proguard-rules.pro`)를 관련 문서 및 로드맵에 반영.
- **2026-11-21**: **Phase 5 GitHub Actions CI/CD `uv` 개발 의존성(`--extra dev`) 보완 완료** — `.github/workflows/deploy-server.yml`에 `uv sync --frozen --extra dev` 및 `uv run --extra dev` 적용, `server/app/api/routers/items.py`(`HTTPException` 임포트) 및 `server/tests/test_locations_and_items.py` 줄 길이 정리로 `ruff check`(`All checks passed!`)와 `pytest` 10건 통과 확인.
- **2026-11-22**: **Phase 5 백엔드 보안 하드닝 구현 완료** — 운영 Fail-Fast 검증, Refresh Reuse Detection·로그아웃 소유권 검증, 초대 코드 원자적 차감, IP 기반 Rate Limiting(429), /health 예외 마스킹, Caddy 보안 헤더·요청 상한, Uvicorn 신뢰 프록시 제한(	ests/test_security_hardening.py 포함 pytest 16건·
uff 통과). Android APK 하드닝은 미착수.
- **2026-11-22**: **Phase 5 Android APK 보안 하드닝 구현 완료** — Debug·Release 모두 HTTPS 강제(평문 HTTP 예외 없음), `allowBackup=false`, 로그아웃 일괄 정리, `Authorization` 마스킹, `proguard-rules.pro` 신규 작성. `testDebugUnitTest`·`assembleRelease` 통과.
- **2026-11-22**: Debug 빌드의 로컬 HTTP 예외 제거(디버깅 중 평문 노출 방지). 개발 시에도 HTTPS `API_BASE_URL` 필요.
- **2026-11-25**: **Phase 5.1 가족 전용 자체 인증 전환 완료** — Kakao/Google 소셜 로그인 제거, `Stitch` 로그인 시안(`5355023e5b484c05b05ecc476efc7f15`) 개편, FastAPI(`POST /auth/register`, `POST /auth/login`, `scrypt` 해싱, 5회 실패 15분 잠금, `FAMILY_REGISTRATION_CODE` + 최대 2명 자동 잠금, Alembic `0004_add_user_credentials`) 및 Android(`로그인`/`가족 등록` 세그먼트 탭 UI) 구현. `ruff check .`, `pytest`(19 passed), Android `testDebugUnitTest`·`assembleDebug` 통과.
- **2026-11-25**: **Phase 5.2 Android Release APK 자동 서명 및 네이버 MYBOX 배포 구축 완료** — `android/app/build.gradle.kts` `signingConfigs` 및 CI 버전/URL 주입 지원, `scripts/upload_to_mybox.py`(네이버 MYBOX Open API 2단계 업로드 및 폴더 자동 생성) + `scripts/tests/test_upload_to_mybox.py`(4건 통과), `.github/workflows/deploy-android-apk.yml`(테스트 → Release 서명 빌드 → `apksigner verify` → Artifact/MYBOX 업로드), `.gitignore` 키스토어 차단 및 `02-android-setup.md` 가이드 반영. Android `testDebugUnitTest`·`assembleRelease` 및 YAML 검증 통과.
- **2026-11-25**: **Phase 5.2 기본 APK 배포 대상을 OCI 서버(`myfridges.duckdns.org`)로 전환** — `NAVER_MY_BOX` PAT 180일 만료 제약을 해소하기 위해 `deploy-android-apk.yml`의 기본 배포를 `OCI_SSH_KEY` 기반 SCP/SSH 배포로 전환하고 네이버 MYBOX 업로드는 선택적 미러(`continue-on-error: true`)로 조정. `server/compose.prod.yml`(`./releases:/srv/releases:ro`), `server/Caddyfile`(`/releases/{$APK_DOWNLOAD_PATH:apk}/*` 정적 호스팅), `server/.env.example`(`APK_DOWNLOAD_PATH`), `.gitignore`(`server/releases/`) 및 가이드 문서 반영.
- **2026-11-25**: **Phase 5.3 Android UI 현대화 및 디자인 시스템 정합성 개선 계획 등록** — `ui-skills`(`create-design-md`, `improve-ui`, `baseline-ui`) 기반으로 `android/DESIGN.md` 작성·검증(`@google/design.md lint/export` 0 errors, 0 warnings) 및 `design-plans/01~04`(타이포/토큰, 빈 상태/확인 다이얼로그, 상단/카드 밀도, 화면 전환/모션) 실행 계획서 작성.
- **2026-11-26**: **Phase 6 가구 공유 장보기 리스트 구현 완료** — `docs/03-features/04-shopping-list.md`·ERD·API 스펙·로드맵 반영 후 `server/`(`ShoppingItem`, Alembic `0005_add_shopping_items`, `/households/{id}/shopping-items` CRUD·구매 토글·완료 비우기, `pytest` 21건·`ruff` 통과) 및 `android/`(`ShoppingListScreen`, 하단 `장보기` 탭, 취소선·구매자 닉네임·구매 시각 배지) 구현 완료.
- **2026-11-30**: **Phase 7 AI 오늘의 메뉴 추천 & 주변 마트·편의점·인터넷 쇼핑 가격 비교 구현 완료** — `docs/03-features/05-ai-menu-recommendation.md`·ERD·API 스펙·로드맵 반영 후 `server/`(`Household` 위치 컬럼, `MenuRecommendation`, Alembic `0006`, `daiso_mcp_client` 5초 타임아웃·자동 폴백, `LangGraph`+`DeepAgents` 지연 임포트 파이프라인 `gpt-6-luna`, `/menu-recommendations` 및 `/add-to-shopping`, `ruff`·`pytest` 25건 통과) 및 `android/`(`TodayMenuScreen`, 하단 `오늘의 메뉴` 탭, GPS/동네 설정, 90초 `readTimeout`, 장보기 리스트 원클릭 추가) 구현 완료.
- **2026-11-30**: **Phase 7.1 AI 파이프라인(`LangGraph` + `DeepAgents`) 다계층 테스트 구조 구축 완료** — `menu_agent.py` DI 팩토리 분리(`build_daiso_tools`, `build_menu_supervisor`, `parse_supervisor_result`, `build_menu_graph`), `pyproject.toml`/`tests/conftest.py`(`--run-live-ai`, `live_ai` 마커) 및 `server/tests/ai/` 4계층 테스트(Tier 1 단위 · Tier 2 LangGraph/DeepAgents 조립·격리 · Tier 3 Tool-Calling 리플레이 · Tier 4 Live AI 스모크/Eval) 구현 완료. `ruff check .` (`All checks passed!`) 및 `pytest` (`48 passed, 1 skipped`) 통과 확인.
- **2026-11-30**: **Phase 8(앱 내 카테고리·냉장고 이름·품목·보관장소 통합 설정 및 수정) 설계 문서 업데이트 및 로드맵 등록** — `02-storage-and-inventory.md`, `03-database-erd.md`(`household_categories`), `04-api-spec.md`(`categories` CRUD 및 `locations` 상세 옵션), `02-roadmap.md` 반영 완료 (코드 구현 전 사용자 확인 대기).
- **2026-12-01**: **Phase 8 백엔드·Android 구현 완료** — `server/`(`HouseholdCategory`, Alembic `0007_add_household_categories`, `/households/{id}/categories` CRUD·이관 삭제·마지막 1개 보호, `items`·`shopping_items` 동적 카테고리 검증, `ruff`·`pytest` 50 passed, 1 skipped) 및 `android/`(`CategoryVisuals`, `CategoryManagementBottomSheet`, `StorageLocationManagementBottomSheet`, `ItemEditBottomSheet`, 냉장고 이름·닉네임 수정, 전역 동적 카테고리 반영, `testDebugUnitTest`·`assembleDebug` 통과).
- **2026-12-01**: **Phase 9 요청 추적(`X-Request-ID`) 및 인앱 오류 진단 로그 구현 완료** — `server/`(`X-Request-ID` 미들웨어, `AppError`/500 `request_id` 포함, `menu_agent.py` AI 예외 6종 세분화·단계/소요시간/민감정보 마스킹, `ruff`·`pytest` 52 passed, 1 skipped) 및 `android/`(`DiagnosticLogStore`, `DiagnosticInterceptor`, `readTimeout` 150초, `TodayMenuScreen` AI 오류 진단 카드, `FamilyAndSettingsScreen` `진단 · 오류 로그` 바텀시트, `testDebugUnitTest`·`assembleDebug` 경고 0건 통과).
- **2026-12-01**: **DuckDNS 간헐적 `UnknownHostException` 대응(`ResilientDns`) 및 AI 리플레이 테스트 안정화** — `android/`(`ResilientDns`: IPv4 우선 정렬 + Cloudflare/Google DoH HTTPS 폴백 + 24시간 IP 캐시, `DiagnosticInterceptor` DNS 안내 문구 보강) 및 `server/tests/ai/test_deepagents_replay.py` 병렬 툴 호출 순서 비의존 집합 검증으로 CI 안정화.
- **2026-12-01**: **Android 전 화면 `Fresh Kitchen Material` UI 일관성 폴리시 (`baseline-ui`)** — 4개 탭(`재고·장소`, `장보기`, `오늘의 메뉴`, `가족·알림`) 상단 앱바·아이콘 배지 통일, `ShoppingListScreen` Pill FAB 및 동적 카테고리 컬러 배지, `FamilyAndSettingsScreen` 활동 이력 배지 전체 한국어화 및 토큰 정리, 전 바텀시트 공용 드래그 핸들(`FreshSheetDragHandle`) 및 에러 배너 색상 토큰 정렬 (`testDebugUnitTest`·`assembleDebug` 경고 0건 통과).
- **2026-12-01**: **Phase 10 AI 메뉴 추천 안정화 완료** — `server/`(Alembic `0008_add_menu_job_status`, 고속 구조화 + `gpt-4.1-mini`/`gpt-4o-mini` 자동 모델 폴백, `POST ?async_mode=true` 백그라운드 작업, `GET /status` AI 서버 상태 점검, `ruff`·`pytest` 54 passed, 1 skipped) 및 `android/`(비동기 2초 폴링 + 3회 일시 네트워크 재시도, `TodayMenuScreen` AI 상태 배지 및 실시간 진행 단계 표시, `testDebugUnitTest`·`assembleDebug` 경고 0건 통과).
- **2026-12-01**: **Phase 11 보안 강화 패스 2 완료** — `server/`(미디어 GET/PUT 인증·가구 소속 인가·WebP 시그니처 검증·업로드 Rate Limit, `RateLimiter` 만료 키 정리, `shopping_items` 404 수정, 운영 `/docs`·`/redoc`·`openapi.json` 비활성화, `ruff`·`pytest` 58 passed, 1 skipped), `android/`(`TokenCipher` Keystore AES-256-GCM 토큰 암호화, `TokenAuthenticator` 동기화 락, `RemoteWebpImage` 인증된 `OkHttpClient` 전환), `.github/workflows/`(최소 권한 `contents: read`, 선택적 `OCI_SSH_KNOWN_HOSTS` 고정, SSH 임시 키 정리).
- **2026-12-01**: **Phase 12 운영 편의 · 유지보수 고도화 완료** — `server/`(`/health` 최신 APK 메타데이터 반환, `compose.prod.yml` `./releases:/app/releases:ro` 마운트, FastAPI `lifespan` 만료 상세 이미지 주기 자동 정리, `ruff`·`pytest` 59 passed, 1 skipped), `android/`(인앱 새 버전 업데이트 감지·원클릭 다운로드 다이얼로그), `scripts/backup_db.sh`(OCI VM 일일 DB 자동 백업·14일 로테이션), 로드맵 문서 최신화.
- **2026-12-01**: **Phase 13 UI 전면 개편 (Minimal Modern White — 토스/당근 스타일) 완료** — `Theme.kt`·`CategoryVisuals.kt`(뉴트럴 `#F2F4F6` 캔버스, 순백 보더리스 `20dp` 카드, `#191F28` 차콜 타이포, `#3182F6` 모던 블루 포인트), `MainActivity`(투명 인디케이터·`0.5dp` 헤어라인 하단 탭바), 전 4개 탭 및 온보딩 화면 헤더·카드·여백 전면 리디자인 (`testDebugUnitTest`·`assembleDebug` 경고 0건 통과).
- **2026-12-01**: **Phase 14(AI 메뉴 추천 일일 1회 가구 공유 제한) 구현 완료** — `server/`(`AI_MENU_DAILY_LIMIT_PER_HOUSEHOLD=1`, `AI_MENU_MAX_INVENTORY_ITEMS=30`, KST 당일 `RUNNING`/`SUCCEEDED` DB 집계 및 `429 AI_DAILY_LIMIT_REACHED`, `/status` 일일 사용량·`requested_by_nickname`, 입력 재고 슬림화, `ruff`·`pytest` 62 passed, 1 skipped) 및 `android/`(`Dtos`·`DomainModels`·`FridgeRepository`·`MainViewModel`·`TodayMenuScreen` 일일 1회 완료 비활성화·탭 진입 시 공유 결과 자동 동기화·요청자 표시, Gradle 8.12 `testDebugUnitTest`·`assembleDebug` 통과).
- **2026-12-05**: **Phase 14.1(AI 메뉴 추천 기능 버튼 임시 비활성화) 완료** — `TodayMenuScreen.kt`에 `AI_MENU_TEMPORARILY_DISABLED = true` 플래그 적용하여 추천 생성·조건 변경·재시도 버튼 일괄 비활성화 및 `일시 중단` 안내 표시(`testDebugUnitTest`·`assembleDebug` 통과), `05-ai-menu-recommendation.md` 및 `02-roadmap.md` 갱신.
- **2026-12-05**: **Phase 15(종합 안정성·보안·UX·운영 결함 일괄 보완) 완료** — `compose.prod.yml` 영속 미디어 볼륨(`media_data`), `items.py`/`locations.py` 미디어 키 가구 인가·고아 파일 정리·`clear_memo`·`AppError` 통일·공백 strip, `menu_recommendations.py`/`menu_agent.py` 고착 `RUNNING` 복구·`db.rollback()`·동적 카테고리 검증·환각 ID 초기화, `backup_db.sh` 안전 `.env` 파싱, `deploy-server.yml` `OCI_APP_DIR` 전달, Android 일일 알림 자동 스케줄링·`POST_NOTIFICATIONS` 권한·`ExpiryCheckWorker` 전체 동기화·`alertDays` 연동·`AuthInterceptor` 호스트 제한·`TokenAuthenticator` 401/403 한정 초기화·`InventoryScreen` IO 압축/`LruCache`·`FamilyAndSettingsScreen` 실제 역할/구성원 수/`includeExpired`·`compilerOptions` 마이그레이션 및 신규 테스트(`test_phase15_hardening.py`, `AuthNetworkTest.kt`) 작성. `ruff check .`, `pytest`(66 passed, 1 skipped), Android `testDebugUnitTest`·`assembleDebug` 전체 통과.
- **2026-12-05**: **Phase 16(실사용 최적화 및 냉장고↔장보기 순환 기능 확장) 완료** — Android Room v4(`ShoppingItemEntity`, `CategoryEntity`) 오프라인 캐시, `InventoryScreen` `itemsIndexed` 가상화 + `냉장고`/`장보기` `PullToRefreshBox`, 백엔드 `/auth/refresh` 회전 유예·`/auth/register` `IntegrityError`·`RateLimiter` `max_keys` 상한·`GZipMiddleware`, `POST .../shopping-items/move-to-inventory` 일괄 입고 시트, 소비/폐기 시 스낵바 1탭 `장보기에 추가`, `GET .../items/stats` 월간 소비 리포트 카드 및 `test_phase16_features.py` 작성. `ruff check .`, `pytest`(70 passed, 1 skipped), Android `testDebugUnitTest`·`assembleDebug` 전체 통과.
- **2026-12-06**: **Phase 19.2(인박스 전용 읽기 키 `INBOX_READ_KEY` / `X-Inbox-Key` 인증 전환)** — `server/`(`config.py`, `deps.py` `require_inbox_access`, `diagnostics.py`, `feedback.py`, `.env.example`, `test_diagnostics.py`, `test_feedback.py`) 및 `scripts/`(`check_inbox_hook.py`, `fetch_diagnostics.py`, `fetch_feedback.py`, `inbox.env.example`)에서 가족 계정 비밀번호 없이 최소 권한 `X-Inbox-Key`로만 인박스 조회/완료 처리하도록 보안 강화.
- **2026-12-06**: **Phase 19.1(Antigravity `SessionStart` 훅 & `triage-inbox` 워크스페이스 스킬 구축)** — `.agents/hooks.json`, `scripts/check_inbox_hook.py`, `.agents/skills/triage-inbox/SKILL.md`, `scripts/inbox.env.example` 추가. 대화 시작 시 미완료 기능 제안 및 최근 진단 리포트를 `diagnostics_local/`에 자동 동기화하고 에이전트 컨텍스트로 주입.
- **2026-12-06**: **Phase 19(인앱 기능 제안 · 개발 메모 수집 및 로컬 조회 CLI) 완료** — `server/`(`FeatureRequest`, Alembic `0010_add_feature_requests`, `POST/GET/PATCH/DELETE /api/v1/feedback`, 인증·Rate Limit·민감정보 마스킹·상태 관리, `ruff`·`pytest` 70 passed, 1 skipped), `android/`(`FeatureRequestBottomSheet`, `FamilyAndSettingsScreen` `기능 제안 · 개발 메모` 메뉴, `MainViewModel`/`FridgeRepository`/`ApiService` CRUD 연동, `testDebugUnitTest`·`assembleDebug` 통과), `scripts/fetch_feedback.py` 조회/완료 처리 CLI 구현.
- **2026-12-06**: **Phase 18(보안 강화 원격 진단 리포트 수집 및 로컬 조회 CLI) 완료** — `server/`(`DiagnosticReport`, Alembic `0009_add_diagnostic_reports`, `sanitize_diagnostic_text` 민감정보 자동 마스킹·32KB 제한·분당 5회 Rate Limit·14일 TTL 자동 정리, `POST/GET /api/v1/diagnostics/reports`, `ruff`·`pytest` 69 passed, 1 skipped), `android/`(`ApiService`/`Dtos`/`FridgeRepository`/`MainViewModel` 앱 측 선 마스킹 전송 + `DiagnosticLogBottomSheet` `서버로 전송` 버튼, `testDebugUnitTest`·`assembleDebug` 경고 0건 통과), `scripts/fetch_diagnostics.py` 로컬 CLI 및 `.gitignore`(`diagnostics_local/`) 반영.
- **2026-12-06**: **Phase 17.2(중복 `refreshAll()` 취소로 인한 `IOException: Canceled` 0ms 오탐 수정)** — `MainViewModel`의 `login`/`register`/`devLogin`/`createHousehold`/`joinHousehold`/`switchHousehold`에서 `refreshAll(force = false, showIndicator = false)`를 호출해 `LaunchedEffect(householdId)`와의 중복 취소 레이스를 제거하고, `DiagnosticInterceptor`에서 `chain.call().isCanceled()` / `Canceled` 내부 취소 예외를 네트워크 오류로 기록하지 않도록 필터링.
- **2026-12-06**: **Phase 17.1(Material3 `PullToRefreshBox` 인디케이터 상단 고착 버그 근본 수정)** — Compose Material3 `1.3.0`의 `PullToRefreshBox` 인디케이터가 `isRefreshing=false` 전환 후에도 화면 상단에 영구 고착되는 현상을 해결하기 위해 ① 자동 초기 동기화는 인디케이터 미표시(`showIndicator=false`) ② 냉장고(`isRefreshing`)·장보기(`isShoppingRefreshing`) 상태 분리 ③ `rememberPullToRefreshState()` + `LaunchedEffect(!isRefreshing) { snapTo(0f) }` 및 조건부 `indicator` 렌더링으로 인디케이터 잔류를 원천 차단 (`MainViewModel`, `MainActivity`, `InventoryScreen`, `ShoppingListScreen`).
- **2026-12-06**: **Phase 17(앱 안정성·배포 품질 게이트 및 원클릭 인앱 업데이트) 완료** — `AppModule` `readTimeout` 150초→30초 정상화, `MainViewModel.refreshAll()` 2단계 병렬화(핵심 5개 API 병렬 + 개별 10초/전체 12초 하드 타임아웃, 보조 5개 API 비차단 백그라운드) 및 중복 호출 가드, `InventoryScreen` 동기화 지연/실패 배너(원인+재시도), `InAppApkUpdater`(앱 내 스트리밍 다운로드·진행률·`FileProvider` 즉시 설치·브라우저 폴백), `RefreshResilienceTest`·`MainActivitySmokeTest` 추가, `.github/workflows/deploy-android-apk.yml` **Release APK 에뮬레이터 스모크 게이트**(`scripts/smoke_test_release_apk.sh`) 및 `latest.apk` 태그/수동 승격 분리 적용. Android `testDebugUnitTest`·`assembleDebug`·`assembleDebugAndroidTest`·`assembleRelease`(R8) 전체 통과.
