# 03. 테스팅 전략 및 품질 검증 가이드 (Testing Strategy)

> **상태**: 확정 (Final)  
> **최종 수정일**: 2026-12-22  
> **관련 문서**: [개발 로드맵](../01-planning/02-roadmap.md), [백엔드 개발 가이드](./01-backend-setup.md), [Android 개발 가이드](./02-android-setup.md), [AI 오늘의 메뉴 추천 명세](../03-features/05-ai-menu-recommendation.md)

---

## 1. 테스트 피라미드 및 기본 원칙

무과금(OCI Always Free) 환경과 소규모 개발 리소스를 고려해, **빠르고 비용이 들지 않는 단위·통합 테스트에 80% 이상을 집중**하고, 핵심 흐름만 E2E로 검증합니다.

```mermaid
flowchart TB
    E2E["E2E / 실기기 스모크 테스트 (10%)\nAndroid 실기기 ↔ OCI Rust API ↔ PostgreSQL"]
    INT["통합 테스트 (30%)\nAxum 라우터 oneshot + DB(SQLite/PostgreSQL) · Room · WorkManager"]
    UNIT["단위 테스트 (60%)\n도메인/유스케이스(트리·D-Day·권한) · ViewModel · Repository Mock"]
    E2E --- INT --- UNIT
```

### 핵심 원칙
1. **외부 서비스 격리**: OAuth 서버, LLM API, 실제 운영 DB(PostgreSQL / Supabase)에 의존하지 않고도 로컬에서 전체 테스트 스위트가 100% 통과해야 합니다.
2. **다중 DB 호환성 보장**: 백엔드 테스트는 SQLite(초고속)와 PostgreSQL(운영/Supabase 호환) 양쪽에서 같은 스위트가 통과해야 합니다(CI에서 두 모드 모두 실행).
3. **보안·권한·알림 우선 검증**: 가족 가구 간 데이터 격리, 트리 순환 참조 방지, 오프라인 시 Room 폴백 및 중복 알림 방지를 최우선 테스트 대상으로 삼습니다.

---

## 2. 백엔드 테스팅 (Rust Axum + cargo test)

> [!NOTE]
> Phase 25(2026-12-09)부터 백엔드는 Rust(`server/`, 크레이트 `fridge-server`)입니다. 기존 pytest 시나리오는 Rust 통합 테스트로 포팅했으며, FastAPI 서버와 pytest 스위트는 `legacy/fastapi-server/`에 참조·차등 비교용으로 남아 있습니다. 단, Phase 26의 **Python AI 워커**(`app/worker.py`) 테스트는 CI에서 계속 실행합니다(2.7절).

### 2.1 테스트 계층 및 도구
| 계층 | 도구 | 대상 | 실행 속도 |
|---|---|---|---|
| **단위 테스트 (Unit)** | `#[test]` / `#[tokio::test]` (`server/src/**` 내부 `mod tests`, 77개) | 설정 파싱·운영 Fail-Fast, URL 정규화, 마이그레이션 실행기, JWT·scrypt, 레이트리밋 등 | 매우 빠름 (ms) |
| **API / 통합 테스트 (Integration)** | `server/tests/*.rs` (278개, 단위와 합쳐 355개 — Phase 119 기준) — `tower::ServiceExt::oneshot`으로 실제 Axum 라우터 호출 | 라우터 → 서비스 → DB 트랜잭션, 401/403 권한, 에러 코드·422 `detail` 형식 | 빠름 (초 단위) |
| **DB 호환성 (SQLite ↔ PostgreSQL)** | 동일 테스트를 `TEST_PG_URL` 지정 시 PostgreSQL로 재실행 (테스트마다 새 DB 생성) | 양쪽 마이그레이션(`0001`~`0016`, `server/src/db/migrate.rs`), SQL 방언 차이, `NUMERIC`·시각 타입 매핑 | CI 필수 |
| **차등 비교 (Differential Parity)** | `scripts/parity_check.py` | FastAPI(legacy) ↔ Rust 응답 상태 코드·정규화된 JSON 본문 비교 (554단계) | 수동 / 마이그레이션 검증 시 |

### 2.2 필수 테스트 시나리오
1. **인증 (`auth`)**
   - 가족 자체 로그인·등록 코드·가입 인원 상한·계정 잠금, Refresh Token Rotation(재사용 시 폐기 토큰 거부) 검증
   - 운영 환경 Fail-Fast(약한 `JWT_SECRET_KEY`, `ALLOW_DEV_LOGIN=true`) 및 Rate Limiting 검증
2. **가구 권한 및 데이터 격리 (`households`)**
   - 타 가구의 `location_id`, `item_id` 조회/수정/삭제 시 `403 Forbidden` 반환 확인
   - `MEMBER`가 초대 코드 발급(`POST /invites`)이나 가구명 수정 시 `403 Forbidden` 반환 확인
   - 만료된 초대 코드, 사용 횟수 초과 초대 코드 거부 확인
   - **방장 넘기기·소유자 없는 가구 방지 (Phase 59, `household_ownership.rs`)**: 혼자 남은 방장이 나가면 초대 코드 삭제·예전 코드로 참여 불가, 방장 없는 가구 참여 `409 HOUSEHOLD_HAS_NO_OWNER`, 넘기기 후 이전 방장 탈퇴 가능·권한 이동·활동 기록, 넘기기 오류(`403`·`404`·`400`·`422`), 마지막 방장 탈퇴 ↔ 참여 동시 요청과 두 넘기기 동시 요청(가구 행 잠금 없으면 PostgreSQL에서 실패함을 확인)
3. **자유 트리 보관 장소 (`locations`)**
   - 자기 자신 또는 자신의 하위 노드를 `parent_id`로 지정 시 `LOCATION_CYCLE_DETECTED` 에러 검증
   - `DELETE` 전략(`restrict` / `move` / `cascade`)별 하위 장소·품목 처리 및 트랜잭션 롤백 검증
4. **품목 재고 및 변경 이력 (`items` & `activities`)**
   - 등록·수량 수정·부분 소비·전량 소비(`CONSUMED`)·폐기(`DISCARDED`) 시 `activity_logs`가 **동일 트랜잭션 내**에 함께 기록되는지 검증
   - 공백 문자열 필드 `NULL` 정규화 검증
   - **동시 요청 (Phase 51, `concurrency.rs`)**: 같은 품목 동시 소비·묶음 소비 후 수량 정확, 같은 장보기 항목 동시 입고 → 품목 1개(`409 SHOPPING_ITEM_ALREADY_MOVED`), 동시 가입 → 인원 상한 유지. `join_all`로 동시에 보내므로 `TEST_PG_URL`(PostgreSQL READ COMMITTED)에서 의미가 있고, SQLite에서도 같은 결과를 확인
   - **동시 요청 (Phase 63, `concurrency.rs`, 잠금 순서)**: 서로 반대 순서로 같은 두 품목에 합치는 `냉장고에 넣기` 2건 → 둘 다 `201`·묶음 수 정확, 같은 장보기 행 2개를 반대 순서로 입고 → 하나만 `201`(나머지 `409`/`404`), 카테고리 삭제 + 그 카테고리 장보기 합치기 → 둘 다 성공, 품목 하위 장소 이동 + 상위 장소 `cascade` 삭제 → `500` 없음·품목 삭제(PostgreSQL에서는 연쇄 삭제 잠금 순서를 직접 재현해 확정적으로 검사), 잠금 만료 뒤 동시 로그인 실패 3건 → 카운터 3. 수정 전 코드에서는 교착(`40P01` → `500`)·카운터 1로 실패
   - **동시 요청 (Phase 60, `concurrency.rs`)**: 보관 장소 `restrict` 삭제 + 같은 장소 품목 등록 → 삭제 `409 LOCATION_NOT_EMPTY`·품목 유지 또는 삭제 성공·품목 `404`(품목이 조용히 사라지지 않음), 두 장소를 서로의 하위로 동시 이동 → 하나만 성공·트리에 모든 장소 유지, 같은 이름 카테고리 동시 생성 → `201`·`409 CATEGORY_NAME_DUPLICATE`. 변경 없는 `PATCH`(보관 장소·카테고리·장보기) 활동 기록 미생성은 `inventory_hardening.rs`
5. **AI 메뉴 추천 (`menu_recommendations`)**: stub 모드 API, fast 파이프라인·티어드 라우팅(가짜 LLM 주입), Gemini/OpenAI HTTP 클라이언트(로컬 mock HTTP 서버) 검증

### 2.3 디렉토리 구조 (`server/tests/`)

> (Phase 262·264 에서 제거) 서버의 가짜 daiso 구현과 지역 해석 테스트는 지웠습니다(`ai_support/mod.rs`는 가짜 LLM·YouTube만, 제거 확인은 `phase261_no_region.rs`·`phase263_no_prices.rs`).

```text
server/tests/
├── common/mod.rs                  # 테스트 앱/DB 생성(SQLite 인메모리 또는 TEST_PG_URL 기반 새 PG DB), 요청 헬퍼, DB 직접 시드
├── ai_support/mod.rs              # 가짜 LLM·daiso·YouTube 구현 (외부 호출 없음)
├── health.rs                      # 헬스체크·점검 모드·앱 버전
├── auth_households.rs             # 가족 자체 인증, JWT 발급/갱신, 가구 생성·초대·권한 격리
├── household_ownership.rs         # Phase 59 방장 넘기기, 마지막 구성원 탈퇴 시 초대 코드 삭제, 방장 없는 가구 참여 거부, 탈퇴·참여 동시 요청
├── auth_security.rs               # Fail-Fast, 토큰 재사용 감지, Rate Limiting, 운영 설정
├── inventory_categories.rs        # 카테고리
├── inventory_locations_items.rs   # 자유 트리 CRUD, 순환 참조 방지, 품목·변경 이력
├── media_uploads.rs               # Phase 62 사진 키 발급 기록: 앱 흐름·연결 전 재업로드, 미발급·다른 구성원·만료 키 업로드 거부, 다른 품목 키 재사용 거부, 교체·삭제 시 기록 정리, 미사용 키 정리, `0014` 백필, 사진 정리 경합(PostgreSQL), 보관 장소 연쇄 삭제의 품목 → 키 기록 잠금 순서(PostgreSQL)
├── inventory_hardening.rs         # 미디어 업로드/다운로드·월간 통계 하드닝, 통계 기준 시각 `finished_at`(Phase 54)·`0013` 백필, 사진 정리 DB 실패 시 파일 유지(Phase 56), 변경 없는 `PATCH` 활동 기록 제외(Phase 60)
├── shopping_items_api.rs          # 가구 공유 장보기 리스트 CRUD·구매 토글·중복 방지
├── input_validation.rs            # Phase 50 입력 검증(수량 범위·묶음 합계, 소비·개봉 수량(Phase 54), sort_order 범위, 검색어 길이·LIKE 이스케이프)·로그인 잠금 만료 후 카운터
├── diagnostics_api.rs / feedback_api.rs / releases_api.rs   # 진단 리포트·기능 제안 인박스·인증 APK 배포
├── ai_menu_api.rs                 # 메뉴 추천 API(stub/live+가짜 LLM), 일일 한도, Phase 23/24 계약, 작업 제한 시간·늦은 결과 덮어쓰기 방지·주기 정리(Phase 56)
├── ai_menu_agent.rs               # 재고 스냅샷·지역 해석·URL 정제·재매칭·fast 파이프라인·라우팅 단위 테스트
├── ai_llm_clients.rs              # Gemini REST·OpenAI Chat Completions 구조화 호출 (mock HTTP 서버)
├── concurrency.rs                 # Phase 51 동시 요청(소비·입고·가입) 직렬화, Phase 60 보관 장소 삭제·순환·카테고리 이름, Phase 63 잠금 순서(교착)·로그인 실패 카운터
└── parity_regressions.rs          # 차등 비교에서 발견된 불일치 회귀 테스트
```

### 2.4 AI 파이프라인 테스트 구조 (fast / stub)

> (Phase 262·264 에서 제거) 아래 표의 `resolve_region_label` 우선순위·최저가 합산·가짜 daiso 항목은 해당 코드와 함께 지웠습니다.

Rust 서버는 `fast` 구조화 파이프라인과 `stub` 모드를 직접 실행하고, `AI_MENU_PIPELINE=deepagents`는 Phase 26부터 Python AI 워커에 위임합니다(워커 미설정·장애 시 `fast`). 따라서 Rust 쪽에는 LangGraph/DeepAgents 조립·Tool-Calling 리플레이 계층(Tier 2·3)이 없으며, 위임 계약은 2.7절에서 검증합니다. 외부 LLM 비용과 비결정성은 trait 객체 주입으로 격리합니다.

| 계층 | 실행 시점 | 외부 호출 | 핵심 검증 항목 |
|---|---|---|---|
| **단위** (`ai_menu_agent.rs`) | 매 커밋 / CI | 없음 | `build_inventory_snapshot` 임박순·`None` 후순위 정렬, `resolve_region_label` 우선순위, `sanitize_url` XSS/스킴 차단, `verify_and_match_output` ID·정규화·부분 일치 매칭 및 최저가 합산, 유튜브 허용 목록·ID 추출, `fridge_only` 검증 |
| **파이프라인·라우팅** (`ai_menu_agent.rs`, `ai_menu_api.rs`) | 매 커밋 / CI | 없음 (가짜 LLM·daiso·YouTube) | `task_role`별 버킷 선택·상위 모델 강등·strict 가드, `429 AI_FREE_QUOTA_EXHAUSTED`(한도 미차감), 스키마 실패 시 `REPAIR` 1회, `ai_usage_logs` 기록, `deepagents` 설정 시 fast 폴백 |
| **HTTP 클라이언트** (`ai_llm_clients.rs`) | 매 커밋 / CI | 로컬 mock HTTP 서버 | Gemini `x-goog-api-key` 헤더·Grounding·모델 폴백·thinking 설정 거부 시 재시도, OpenAI `response_format=json_schema` 요청 본문·재시도·사용량 파싱 |
| **Live 스모크** | 수동 | 실제 OpenAI/Gemini | Rust 전용 자동 테스트는 없음. 필요 시 `AI_MENU_MODE=live`로 서버를 띄워 실제 키로 1회 호출해 확인 |

### 2.5 실행 명령 규칙
```bash
# 기본 CI / 로컬 실행 (SQLite 인메모리, 외부 호출 없음)
cd server && cargo test

# PostgreSQL 모드 (테스트마다 새 DB 생성; db 모듈 왕복 테스트는 TEST_DATABASE_URL 사용)
cd server && TEST_PG_URL=postgres://postgres@localhost:5432 \
  TEST_DATABASE_URL=postgres://postgres@localhost:5432/postgres cargo test

# 특정 테스트 파일만
cd server && cargo test --test ai_menu_agent

# 린트 (CI와 동일)
cd server && cargo fmt --all -- --check && cargo clippy --all-targets -- -D warnings
```

### 2.6 FastAPI ↔ Rust 차등 비교 하네스 (`scripts/parity_check.py`)
- **동작**: 두 서버를 각각 새 PostgreSQL DB로 띄운 뒤 같은 시나리오(554단계)를 순서대로 재생하고, 단계별 상태 코드와 JSON 본문을 정규화(id → 생성 순서 라벨, 토큰·시각·request_id·생성 코드 마스킹)해 비교합니다. `422` 응답은 상태 코드만 비교합니다.
- **실행** (PostgreSQL 16 `localhost:5432`, `postgres` 사용자 trust 인증 필요):
  ```bash
  cd legacy/fastapi-server && uv run python ../../scripts/parity_check.py --build
  # 옵션: --rust-bin PATH, --keep(정리 생략), --only REGEX, -v
  ```
- **최신 결과 (2026-12-09)**: **533/554 일치**. 나머지 21건은 모두 아래의 허용된 차이입니다.
  | 차이 | Python(FastAPI) | Rust |
  |---|---|---|
  | 느슨한 타입 입력 (`"3"` → int, `"true"` → bool, datetime 문자열 → date) | Pydantic이 강제 변환해 수용 | `422` 거부 |
  | 정수가 아닌 JWT `sub`, 범위를 넘는 거대 id | `500` | `401` / `422` |
  | 인증 누락 + 잘못된 JSON 본문 | `422` (본문 검증 먼저) | `401` (인증 먼저) |
  | 끝 슬래시 경로 | `307` 리다이렉트 | 리다이렉트 없음 |
  | 미디어 다운로드 `Range` 요청 | 부분 응답 지원 | 미지원(전체 응답) |
  | JSON 본문 `Content-Type` 검사 | JSON이 아니면 거부 | 검사하지 않음 |
  | GET 경로에 `HEAD` 요청 | `405` | 허용 |
  | APK 다운로드 응답 전송 방식 | — | gzip 압축 시 chunked 인코딩(`Content-Length` 없음) |
- 발견된 실제 불일치는 수정 후 `server/tests/parity_regressions.rs`에 회귀 테스트로 남깁니다.

### 2.7 Rust ↔ Python AI 워커 계약 테스트 (Phase 26)
`deepagents` 위임 계약([AI 명세 2.6절](../03-features/05-ai-menu-recommendation.md))은 양쪽에서 외부 LLM 호출 없이 각각 검증합니다.

| 쪽 | 위치 | 외부 호출 | 핵심 검증 항목 |
|---|---|---|---|
| **Python 워커 (pytest)** | `legacy/fastapi-server/tests/test_ai_worker.py` | 없음 (LLM·파이프라인 주입/모킹) | `GET /healthz` → `{"status":"ok"}`, `X-Worker-Token` 불일치·누락 시 `401`, 요청 스키마(`inventory`·`request`·`bucket`·`usage_totals` 등) 수용, Rust가 지정한 `bucket` 미재라우팅, `200` 응답의 `output`·`synthesis_model`·`usage[]`·`notices`, 실패 시 `{"error":{"code","message","details"}}` + `details.usage`, 마감 시 OpenAI 재시도 0회·제한 시간 여유·Gemini·다이소 제한 시간 축소와 시도마다 마감 확인, 동시 실행 초과 `503 WORKER_BUSY`, 토큰 없는 로컬은 루프백만, 본문 상한 `413`, 요청 시각 기준 마감(Phase 87) |
| **Rust 위임 클라이언트 (cargo test)** | `server/tests/ai_py_worker.rs` (가짜 워커 주입 + 로컬 목 HTTP 서버) | 없음 (가짜 워커) | `PY_AI_WORKER_URL` 미설정 시 `fast` 실행, 워커 성공 시 사용량 `ai_usage_logs` 기록·`verify_and_match_output`·`model_name`=`synthesis_model`, 연결 실패·타임아웃·`5xx`·파싱 실패·`AI_NOT_CONFIGURED` 시 예약 해제 후 `fast` 폴백, `401`/`403` 계열·`NO_FRIDGE_ONLY_MENU_FOUND`는 폴백 없이 실패, `/status` `pipeline_mode` 실효값 |

```bash
# Python 워커 (CI deploy-server.yml worker-test Job 과 동일)
cd legacy/fastapi-server
uv sync --frozen --extra dev
uv run ruff check .
uv run pytest -q tests/test_ai_worker.py

# Rust 가짜 워커 테스트는 일반 cargo test 에 포함
cd server && cargo test
```
- 실제 LLM을 거치는 워커 Live 스모크는 자동화하지 않습니다. 필요 시 [백엔드 가이드 9.2절](./01-backend-setup.md#9-python-ai-워커-phase-26-deepagents-위임)대로 워커와 Rust 서버를 함께 띄워 `AI_MENU_PIPELINE=deepagents`로 1회 호출해 확인합니다.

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

### 3.3 오프라인·지연 Room 캐시 폴백 테스트 (Phase 43, `src/test` — 에뮬레이터 불필요)

`OfflineCacheFallbackTest`는 Robolectric으로 JVM에서 실제 Room(메모리 DB)을 띄우고, 실제 `FridgeRepository`와 앱과 같은 Retrofit/Json 설정을 MockWebServer에 붙여 실행합니다.

- **확인하는 계약**: 동기화가 실패해도(연결 불가, 시간 초과, 본문 중간 끊김, `5xx`, 깨진 응답) 이미 받아 둔 캐시는 지워지지 않고 `observe*` Flow로 계속 나온다. 오프라인 중 변경은 실패하고 캐시 값은 그대로다.
- **실행**: `gradle -p android testDebugUnitTest --tests '*OfflineCacheFallbackTest'` (전체 `testDebugUnitTest`에도 포함, CI에서 함께 실행)
- **프레임워크 jar**: Robolectric이 쓰는 Android 프레임워크 jar(`android-all-instrumented`, SDK 34·35)는 Gradle이 의존성으로 받아 `app/build/robolectric-android-all/`에 두고, 테스트는 오프라인 모드(`robolectric.offline=true`)로 그 폴더를 읽습니다. 테스트 실행 중에 Robolectric이 Maven Central에서 직접 내려받게 두면 요청 제한(`429`)에 걸릴 때 테스트가 통째로 실패합니다(2026-12-14 CI에서 발생). Robolectric 버전이나 `@Config(sdk)`를 바꾸면 `libs.versions.toml`의 `robolectricAndroidAll*` 버전도 함께 맞춥니다.
- **저장소 순서**: `android/settings.gradle.kts`는 `google()` → Maven Central의 Google 미러(`maven-central.storage-download.googleapis.com`) → `mavenCentral()` 순서로 찾습니다. CI 러너에서 `repo.maven.apache.org`가 `429`로 거절해 빌드가 실패한 적이 있어(2026-12-14) 미러를 먼저 씁니다.
- 새 저장소 동작을 추가할 때는 `실패 시 캐시 유지` 테스트를 이 파일에 함께 추가합니다.

### 3.4 장보기 오프라인 구매 체크 테스트 (Phase 46, `src/test`)

`ShoppingOfflinePurchaseTest`(9개)는 3.3과 같은 구성(Robolectric + 메모리 Room + MockWebServer)으로 구매 체크의 대기·재전송을 확인합니다.

- **확인하는 계약**: 연결이 끊겨도 체크는 기기에 남는다. 다음 동기화는 대기 체크를 먼저 보낸 뒤 목록을 받는다. 동기화가 다시 실패해도(연결 끊김, `503`) 대기 체크는 남는다. 여러 번 바꾼 품목은 마지막 값만 한 번 보낸다. 서버가 거절하면 되돌린다. 서버에서 지워진 품목(`404`)은 캐시에서도 지운다.
- **실행**: `gradle -p android testDebugUnitTest --tests '*ShoppingOfflinePurchaseTest'`
- **연결 복구 판단 (Phase 47)**: `ReconnectSyncTest`(5개) — 끊겼다 돌아온 순간에만, 밀린 일이 있을 때만 동기화하는지와 `NetworkAvailabilityMonitor`가 현재 연결 상태를 먼저 내보내는지 확인합니다. 실제 네트워크 전환 콜백은 실기기에서 확인합니다.
- 오프라인은 OkHttp 인터셉터에서 `UnknownHostException`을 던져 흉내 냅니다. MockWebServer의 소켓 끊김 정책을 연달아 쓰면 다음 요청이 `ConnectException`으로 실패하는 경우가 있어(2026-12-14 CI에서 발생) 쓰지 않습니다.
- 테스트 함수 이름은 영문으로 씁니다. `= runBlocking { }` 본문은 함수 이름이 들어간 클래스 파일을 만드는데, 로캘이 UTF-8이 아닌 환경에서는 한글 파일 이름 때문에 컴파일이 실패합니다.

### 3.5 화면 상태·오류 처리 테스트 (Phase 53, `src/test`)

- **취소는 실패가 아님**: `RunCatchingCancellableTest`(5개) — 폴링과 같은 구조의 작업을 취소하면 `onFailure`가 실행되지 않고, 블록 안 `withTimeout` 시간 초과는 실패로 돌아오는지 확인합니다. 표준 `runCatching`이 취소를 실패로 삼키던 동작도 회귀 기준으로 남겨 둡니다.
- **오류 문구**: `NetworkErrorMessagesTest`에 5개 추가 — 서버 메시지 없는 `HTTP 409`는 기본 문구, 서버 메시지·앱 문구 코드·연결 문제 안내 순서.
- **세션 만료**: `AuthNetworkTest`에 4개 추가·1개 보강 — `/auth/refresh` `401`·`403`·토큰 저장 실패 시 세션 만료 알림 1회, `503`에서는 알림 없음, `SessionEvents` 전달.
- **D-day 날짜**: `KstTodayTest`(3개) — 시계를 바꿔 KST 자정 전후 `refresh` 결과 확인. `OfflineCacheFallbackTest`에 1개 추가 — 같은 캐시 품목이 기준 날짜에 따라 D-day·상태가 다시 계산되는지.
- `MainViewModel` 전체 흐름(세션 만료 시 화면 상태 초기화, 가구 전환 시 필터 초기화)은 Hilt·Android 의존이 커서 JVM 테스트 대상이 아니며 실기기에서 확인합니다.

### 3.6 유통기한 알림 예약·권한 상태 테스트 (Phase 52, `src/test`)

- **`ExpiryAlertScheduleTest`(12개, 순수 JVM)**: 다음 알림 시각까지의 초기 지연(시각 전·후·정각·1분 미만·기기 시간대와 무관한 KST 기준), 예약 정책(같은 시각+작업 있음 → `KEEP`, 시각 변경·저장 시각 없음·작업 없음 → 다시 예약), 알림 대상 필터(만료 포함/제외, 기준일)
- **`NotificationPermissionStateTest`(6개, 순수 JVM)**: Android 버전·권한·알림 켜짐·다시 묻기 가능 여부에 따른 `권한 허용`/`설정 열기` 안내 결정
- **`ExpiryCheckSchedulerTest`(5개, Robolectric + `work-testing`)**: `WorkManagerTestInitHelper`로 실제 WorkManager에 예약해, 같은 시각이면 작업 id가 그대로이고 시각을 바꾸면 새 id·새 초기 지연으로 바뀌는지, 끄면 작업과 저장 시각이 지워지는지 확인 (고정 `Clock` 주입)
- **Phase 75 추가**: `ExpiryAlertScheduleTest` 2개(늦게 실행돼도 다음 예약은 다음 날 제시각, 실행 후 다시 예약 조건), `NotificationPermissionStateTest` 4개(유통기한 채널 중요도 `IMPORTANCE_NONE`이면 꺼짐, 채널 없음·앱 알림 꺼짐), `ExpiryNotificationLaunchTest` 4개(순수 JVM — 처음 생성될 때만 `임박` 이동, 회전·최근 앱 목록 재실행 무시), `ExpiryCheckSchedulerTest` 4개(한 번 실행 작업 사용, 이전 주기 작업 예약·취소 시 정리, 09:40 실행 뒤 다음 예약 지연 23시간 20분), `NotificationPreferencesTest` 1개(Robolectric — 마지막 알림 날짜만 지우고 설정 유지)
- **실행**: `gradle -p android testDebugUnitTest --tests '*notification*' --tests '*NotificationPreferencesTest'`
- 실제 알림 표시·권한 대화상자·시스템 설정 이동·절전 상태의 실행 시각·화면 회전은 실기기에서 확인합니다.

### 3.7 Room 스키마 보존·로그아웃 전 대기 체크 전송 테스트 (Phase 55, `src/test`)

- **스키마 내보내기**: `AppDatabase`는 `exportSchema = true`이고 KSP 인자 `room.schemaLocation`으로 `android/app/schemas/<DB 클래스>/<버전>.json`을 만듭니다(`assembleDebug`·컴파일 때 생성). **엔티티를 바꾸면 버전을 올리고, 새 JSON을 함께 커밋하며, `Migration`을 작성**합니다. 스키마 폴더는 `debug`·`androidTest` assets로 등록되어 있습니다. Robolectric은 `test` 소스 세트 assets가 아니라 앱의 `mergeDebugAssets`를 읽기 때문에 `debug`에 넣었으며, debug APK에만 JSON 몇 KB가 들어가고 release APK에는 들어가지 않습니다.
- **`AppDatabaseSchemaTest`(2개, Robolectric + `room-testing`)**: `MigrationTestHelper`로 보관한 v6 스키마 DB를 만들고 대기 체크 행을 넣은 뒤, 앱과 같은 빌더 설정(`AppModule.applyMigrationPolicy()`)으로 열어 행이 남는지 확인합니다. 엔티티를 바꾸고 버전·JSON을 그대로 두면 Room 식별 해시 불일치로 실패합니다. 스키마 기록이 없는 v5 DB는 지우고 v6으로 다시 만드는지도 확인합니다.
- **v7 이후 마이그레이션 테스트**: 버전을 올릴 때 `helper.createDatabase(name, 6)` → `helper.runMigrationsAndValidate(name, 7, true, MIGRATION_6_7)` 테스트를 같은 클래스에 추가합니다.
- **`LogoutPendingFlushTest`(4개, Robolectric + 메모리 Room + MockWebServer, 3.4와 같은 구성)**: 두 가구에 걸친 대기 체크 3건을 모두 보내면 남은 건수 0(대화상자 없음), 오프라인이면 3건 그대로 보고, 한 가구만 `503`이면 그 가구 건수만 남음, 대기 체크가 없으면 요청 없음.
- **`LogoutPendingDecisionTest`(4개, 순수 JVM)**: 남은 건수 → 바로 로그아웃/확인 대화상자 결정과 안내 문구.
- **실행**: `gradle -p android testDebugUnitTest --tests '*AppDatabaseSchemaTest' --tests '*LogoutPending*'`
- 대화상자 표시·버튼 동작(`MainViewModel`·Compose)은 실기기에서 확인합니다.

### 3.8 사진 압축 크기·방향 계산 테스트 (Phase 61, `src/test`)

- **`PhotoSizingTest`(14개, 순수 JVM)**: `core/media/PhotoSizing.kt`의 순수 함수를 확인합니다.
  - `computeSampleSize`: 원본이 기준(`1280px`) 이하이면 `1`, 디코딩 결과의 긴 변이 기준 이상인 가장 큰 2의 거듭제곱(예: `4000×3000` → `2`, 108MP `12000×9000` → `8`, 세로 사진도 긴 변 기준), 잘못된 값이면 `1`.
  - `exifTransform`: EXIF 방향 1–8 → 회전(0/90/180/270)·좌우 반전, 알 수 없는 값(0, 99 등)은 변환 없음.
  - `shrinkDimensions`·`encodeWithinLimit`: 가짜 인코더(바이트 수 = 픽셀 수 × 품질)로 품질 `85→35` 순서, 최저 품질로도 넘으면 `0.8`배씩 축소, 만든 그림을 모두 정리, 끝내 넘으면 `null`(제한을 넘는 바이트를 돌려주지 않음), 빈 결과 거절, 1×1에서 멈춤, 제한과 같은 크기 허용.
- 기존 `ImageCompressorTest`(3개)는 `computeScaledDimensions`를 확인합니다.
- **실행**: `gradle -p android testDebugUnitTest --tests '*PhotoSizingTest' --tests '*ImageCompressorTest'`
- 실제 비트맵 디코딩·EXIF 읽기·WebP 인코딩(`ImageCompressor.compressFromUri`)은 Robolectric 비트맵 지원이 제한적이라 자동 테스트하지 않고 실기기에서 확인합니다(옆으로 찍힌 사진, 50MP 이상 사진).

### 3.9 세션 만료 시 대기 체크 보관·만료 신호 테스트 (Phase 64, `src/test`)

- **`PendingPurchaseVaultTest`(10개, 순수 JVM)**: 메모리 저장소(`InMemoryVaultStore`)로 보관함 규칙을 확인합니다. 같은 사용자는 행을 그대로 돌려받음, 대기 체크 없는 행은 보관하지 않음, 다른 사용자 로그인·소유자 모름이면 버림, `discardStash`는 사용자 기록 유지, 같은 사용자의 연속 만료는 합치고 새 값 우선, 다른 사용자의 만료는 덮어씀, 빈 보관 요청은 기존 내용 유지, `clear`는 모두 삭제, 읽을 수 없는 내용은 버림.
- **`SessionEventsTest`(5개, 순수 JVM)**: 처음엔 만료 없음, 구독자 없이 난 만료가 남아 있다가 한 번만 처리됨, 처리 후 다시 울리지 않음, 처리 전 여러 번 난 만료도 한 번, 처리 후 새 만료는 다시 알림.
- **`AuthNetworkTest`**: 기존 "구독 중일 때 전달" 테스트를 "구독 전 만료가 남아 있다가 처리됨"으로 바꿨습니다.
- **`LogoutPendingFlushTest` +2(Robolectric)**: 세션 만료 정리는 대기 체크 3건을 보관함에 넣고 Room을 비우며 서버에 요청하지 않음, 직접 로그아웃은 보관함과 사용자 기록을 지움.
- **실행**: `gradle -p android testDebugUnitTest --tests '*PendingPurchaseVaultTest' --tests '*SessionEventsTest' --tests '*LogoutPendingFlushTest' --tests '*AuthNetworkTest'`
- 재로그인 후 Room 복원·전송(`FridgeRepository.onLoggedIn` → 기존 `flushPendingShoppingPurchases`)과 `MainViewModel`의 만료 처리·로그인 직렬화는 로그인 시 `TokenCipher`(Android Keystore)가 필요해 자동 테스트하지 않고 실기기에서 확인합니다.

### 3.10 늦은 새로고침 응답·성공 후 동기화 실패 테스트 (Phase 69, `src/test`)

- **`HouseholdSyncGuardTest`(4개, 순수 JVM)**: `CompletableDeferred`로 붙잡아 둔 목록 응답이 그 사이 끝난 변경 뒤에 오면 버림, 요청 전에 끝난 변경은 상관없음, 다른 가구의 변경은 막지 않음, Room 반영이 실패해도 진행 중인 응답은 버림.
- **`StaleRefreshAndFollowUpSyncTest`(4개, Robolectric + 메모리 Room + MockWebServer `Dispatcher`)**: 새로고침 GET을 붙잡아 둔 사이 `consumeItem`이 끝나면 늦은 응답으로 수량이 되돌아가지 않고 한 번 더 받음(변경 번호 검사를 끄면 실패하는 것 확인), `냉장고에 넣기` 뒤 재고·장보기 동기화가 끊겨도(`IOException`) 성공하고 입고한 장보기 행은 Room에서 지워짐, 장보기 추가 뒤 목록 새로고침이 실패해도 Room에 행이 남음, 보관 장소 추가·수정·삭제 뒤 동기화가 끊겨도 예외 없이 Room에 반영됨.
- **실행**: `gradle -p android testDebugUnitTest --tests '*HouseholdSyncGuardTest' --tests '*StaleRefreshAndFollowUpSyncTest'`
- `MainViewModel`의 후속 새로고침 최선 노력 처리(`refreshAfterChange`)는 ViewModel 테스트 기반이 없어 코드 검토와 실기기에서 확인합니다.

### 3.11 중복 실행 방지·가구 전환 뒤 늦은 결과 테스트 (Phase 72, `src/test`)

- **`ActionGuardsTest`(6개, 순수 JVM)**: `InFlightFlag`는 끝나기 전 두 번째 시작을 거부하고 끝나면 다시 허용, 응답을 붙잡아 둔 사이 두 번 누르면 동작은 한 번만 실행, `CurrentHouseholdCheck`는 현재 가구일 때만 통과(다른 가구·로그아웃 `null`은 거부), 응답 대기 중 가구를 바꾸면 늦은 결과(초대 코드)를 반영하지 않음, 가구가 그대로면 반영, 기본 유통기한 날짜가 UTC 전날이어도 KST 날짜 기준(`kstDate`).
- **실행**: `gradle -p android testDebugUnitTest --tests '*ActionGuardsTest'`
- `MainViewModel`에 이 확인을 연결한 부분(버튼 비활성, 각 결과 반영 전 확인)과 동기화 실패 문구는 ViewModel 테스트 기반이 없어 코드 검토와 실기기에서 확인합니다.
- **`MissingShoppingMessageTest`(3개, 순수 JVM, Phase 73)**: 부족 재료 장보기 추가 결과 문구 — 모두 추가, 일부 건너뜀(`이미 있는 N개는 건너뜀`), 모두 이미 있음. 서버 쪽 건너뛰기는 `server/tests/ai_menu_api.rs` 종단 테스트에서 확인

### 3.12 로그아웃·토큰 갱신 경합, 앱 업데이트 테스트 (Phase 77, `src/test`)

- **`TokenRefresherTest`(4개, MockWebServer)**: 갱신 요청을 서버에서 붙잡아 둔 사이 로그아웃(`clearSession`)하면 갱신 결과를 저장하지 않고 새 리프레시 토큰을 `Bearer <새 액세스 토큰>`으로 `/auth/logout`에 폐기 요청, 그 사이 다른 로그인(`startSession`)이 있으면 로그인 토큰 유지, 늦게 온 갱신 거절(`401`)은 새 세션을 지우거나 만료 신호를 보내지 않음, 끼어든 것이 없으면 저장하고 새 액세스 토큰 반환
- **`LogoutTokenRefreshTest`(1개, Robolectric + 메모리 Room + MockWebServer)**: 액세스 토큰이 만료된 상태의 `FridgeRepository.logout()` — `401` → 갱신(R1→R2) → 재시도(R1) 뒤 R2로 한 번 더 폐기 요청, 끝나면 토큰 없음(Keystore가 없어 메모리 AES 키 사용)
- **`AppUpdateDecisionTest`(5개, 순수 JVM)**: 최신 버전 코드가 없어도 최소 버전 미만이면 강제(표시 버전은 최소 버전), 강제 아니고 최신 없음·같음이면 안내 없음, 최신이 최소보다 낮으면 최소 버전 표시
- **`InAppApkUpdaterTest` 4개 추가**: `401`이면 한 번 갱신 후 새 토큰으로 재시도, 갱신할 수 없으면 `다시 로그인` 안내로 실패(요청 1회), 다운로드 중 두 번째 요청 무시(요청 1회), 남은 APK는 처음엔 지우고 설치 대기 중이면 남김
- **실행**: `gradle -p android testDebugUnitTest --tests '*TokenRefresherTest' --tests '*LogoutTokenRefreshTest' --tests '*AppUpdateDecisionTest' --tests '*InAppApkUpdaterTest'`
- 실제 설치기·4초 제한으로 끊긴 로그아웃의 실행 간 동작은 실기기에서 확인합니다.

### 3.13 등록 기본 기한·수정 시트 요청·수량 입력 테스트 (Phase 79, `src/test`)

- **`QuantityRoundingTest`(7개, 순수 JVM)**: `round2`가 `Int` 범위를 넘는 수량(30,000,000·99,999,999.99)을 그대로 두고 HALF_EVEN(`0.125 → 0.12`, `0.135 → 0.14`)으로 반올림, `NaN`·무한대에서 멈추지 않음, `formatQuantity`가 지수 표기 없이 표시, `parseQuantity`가 `1,5`·`.5`는 받고 `NaN`·`Infinity`·`1e3`·`1,000`은 거부, 묶음 입력에 `NaN`이면 오류.
- **`ItemEditRequestTest`(9개, 순수 JVM)**: 손대지 않은 시트는 빈 요청, 메모만 바꾸면 메모만 전송, 바꾼 필드 전송·이름 공백 정리·수량 반올림, 지운 기한·메모만 `clear_*`(원래 비어 있던 값은 보내지 않음), `NONE` 전환 시 기한 지우기, 묶음 2개 이상이면 수량·기한 미전송, 카테고리 대소문자 무시, 사진 지우기 전달, 수량 칸 오류 문구.
- **`Phase79DraftAndAdjustTest`(10개, 순수 JVM)**: 손대지 않은 초안의 기본 기한이 날짜가 바뀌면 따라가고 `초기화`가 보이지 않음, 직접 고른 날짜는 유지, 기본값과 같은 날짜는 내용 아님, 기한 없는 AI 가져오기도 같은 기본값, `초기화` 전에 시작한 사진 압축 결과는 버리고 그렇지 않으면 유지, `adjustedQuantity` 계산, `KeyedSerialRunner`가 같은 품목 연타 3번을 최신 값 기준으로 모두 반영(2 → 5)·다른 품목은 기다리지 않음·실패해도 잠금 해제.
- **실행**: `gradle -p android testDebugUnitTest --tests '*QuantityRoundingTest' --tests '*ItemEditRequestTest' --tests '*Phase79DraftAndAdjustTest'`
- 실제 버튼 연타·두 기기 동시 수정·사진 압축 중 `초기화`는 실기기에서 확인합니다.

### 3.14 완료 비우기·냉장고에 넣기·의견·진단 보내기 테스트 (Phase 82, `src/test`)

- **`ShoppingOfflinePurchaseTest` 3개 추가(Robolectric + MockWebServer)**: `완료 비우기`가 오프라인에서 푼 체크를 먼저 `PATCH`로 보낸 뒤 `POST clear-purchased`, 오프라인이면 요청 없이 `PendingShoppingPurchasesException`(대기 체크 유지), 대기 체크 전송이 `503`이면 비우기 요청을 보내지 않음.
- **`MoveToInventorySnapshotTest`(5개, 순수 JVM)**: 열 때 구매 완료 id만 순서대로 기억, 시트를 연 뒤 들어온 항목은 보내지 않음, 지워졌거나 체크를 푼 항목은 뺌, 열 때 순서·최신 행 사용, 모두 사라지면 빈 목록.
- **`FeedbackDraftTest`(3개, 순수 JVM)**: 보낸 값과 입력란이 같으면(앞뒤 공백 제외) 비움, 기다리는 사이 제목·내용을 고쳤으면 남김.
- **`DiagnosticLogStoreTest`(3개, 순수 JVM)**: 보낸 기록만 지우고 보내는 사이 생긴 기록은 남김, 모두 보냈으면 빈 목록, 빈 id 집합은 변화 없음.
- **실행**: `gradle -p android testDebugUnitTest --tests '*ShoppingOfflinePurchaseTest' --tests '*MoveToInventorySnapshotTest' --tests '*FeedbackDraftTest' --tests '*DiagnosticLogStoreTest'`
- `냉장고에 넣기` 버튼 비활성(`InFlightFlag`, `ActionGuardsTest`로 검증된 기존 클래스)과 실제 시트 동작은 실기기에서 확인합니다.

### 3.15 저장된 목록 보기·로그인 반쯤 성공·내보내짐·메뉴 재시도·카테고리 동기화 테스트 (Phase 84, `src/test`)

- **`Phase84PoliciesTest`(12개, 순수 JVM)**: `저장된 목록 보기`는 토큰·가구 id가 있고 연결 실패(점검 포함)일 때만, 강제 업데이트·확인 중·연결됨·세션 없음이면 불가, 배너는 점검이면 점검 문구·연결되면 숨김, `LaunchConnectionClassifier`가 강제 업데이트만 `isForceUpdate`, 연결 화면 실패·저장된 목록 보기 중도 `밀린 일`(앱을 오프라인으로 켠 뒤 연결되면 재확인), 가구 목록 판단(유지·첫 가구로 전환·가구 없음), 진행 중 추천 기억(같은 가구에서만 이어서 확인, 다른 추천이 끝나면 유지, 끝나면 지움), 진행 중 상태 판별, `(n/3)` 표시와 멈춤 기준 일치, 다음 KST 자정까지 남은 시간.
- **`LoginHouseholdCheckAndCategoryGuardTest`(5개, Robolectric + MockWebServer)**: 로그인 뒤 `/users/me`가 `500`이면 `AuthApiException`(안내 문구)·토큰 삭제·리프레시 토큰 폐기 요청 1번, 성공하면 첫 가구 선택, 가구가 없으면 이전 가구 선택 삭제, `forgetHousehold`는 그 가구의 품목·카테고리만 지움, 카테고리 목록 GET을 붙잡아 둔 사이 카테고리를 만들면 늦은 예전 목록을 버리고 한 번 더 받아 새 카테고리 유지.
- **실행**: `gradle -p android testDebugUnitTest --tests '*Phase84PoliciesTest' --tests '*LoginHouseholdCheckAndCategoryGuardTest'`
- 연결 화면 `저장된 목록 보기`·배너·네트워크 복구 자동 재확인, 가구 선택 단계 `다시 확인`·`로그아웃`, 내보내진 뒤 가구 전환, 메뉴 `다시 시도`가 진행 중 추천을 이어서 확인하는지, 자정 갱신은 실기기에서 확인합니다(`MainViewModel` 흐름은 단위 테스트 없음).

### 3.16 장소 순서·삭제 안내·아이콘, 사진 선택 순서, AI 가져오기 건너뛰기, 알림 권한 첫 거절 테스트 (Phase 88, `src/test`)

- **`Phase88PoliciesTest`(17개, 순수 JVM)**: 순서 바꾸기(같은 순서 `0` 형제에서 `▲`가 실제로 위로, 바뀌지 않는 항목은 보내지 않음, 띄엄띄엄한 순서 0부터 다시 매김, 입력 순서 무관, 없는·같은 id면 전송 없음), 삭제 `409` 코드 구분(`LOCATION_NOT_EMPTY`·`LAST_LOCATION`·그 밖)과 장소 하나면 삭제 막음, 함께 삭제 확인 문구(기록은 상위 장소로 옮겨 통계 유지)·`409` 뒤 안내, 아이콘 변경 값(그대로면 `null`·기본으로 바꾸면 `""`·대소문자 무시), 등록 초안 사진 선택 번호(연달아 고르면 늦은 앞 사진 버림·압축 중 지우면 되살아나지 않음·실패 시 진행 표시 내림), `이 품목 건너뛰기`(지금 품목 버리고 다음 품목 채움, 가져온 뒤 고쳤는지 판단), 장소 매칭(전체 경로 먼저·`>` 주변 공백 무시·같은 이름 여럿이면 매칭 안 함·이름 하나뿐이면 매칭)과 프롬프트 전체 경로.
- **`Phase88PhotoTest`(5개, Robolectric)**: `PhotoPickSequencer`(마지막 선택만 최신·지우면 진행 표시 내림), 하루 지난 촬영 임시 파일만 삭제·폴더 없음, 카메라 실행 `ActivityNotFoundException`이면 종료하지 않고 안내 문구.
- **`NotificationPermissionStateTest`(+4개, 순수 JVM)**: "설명 불가 거부" 한 번은 `권한 허용` 유지, 두 번이면 `설정 열기`·처음 막힘 확정 때만 설정 열기, 허용·설명 가능 거부면 0으로, 예전 요청 기록만 있으면 1. `AiItemImportTest` 프롬프트 장소 목록 기대값을 전체 경로로 바꿈.
- **실행**: `gradle -p android testDebugUnitTest --tests '*Phase88PoliciesTest' --tests '*Phase88PhotoTest' --tests '*NotificationPermissionStateTest' --tests '*AiItemImportTest'`
- 장소 `▲`/`▼`(진행 중 비활성·실패 뒤 다시 받음), `409` 뒤 삭제 대화상자 다시 열림, 아이콘 `기본(유형 따라)` 저장, 카메라 없는 기기·연달아 사진 고르기, 건너뛰기 확인 대화상자, 알림 권한 창 바깥 눌러 닫기 뒤 동작은 실기기에서 확인합니다(`MainViewModel`·Compose 흐름은 단위 테스트 없음).

### 3.17 토큰 암호화 키 일시 오류·복호화 결과 구분·설정 파일 손상·오류 문구·진단 요약 테스트 (Phase 89, `src/test`)

- **`Phase89TokenTest`(8개, 순수 JVM)**: `encryptAll`이 키를 한 번만 받아 두 토큰을 암호화하고 일시 오류(`KeyStoreException`)면 키를 지우지 않고 다시 시도, 키가 깨지면(`UnrecoverableKeyException`) 키를 한 번 새로 만들어 둘 다 새 키로, 일시 오류가 두 번이면 키를 지우지 않고 `TokenEncryptionException`, `decryptResult`의 값·영구 무효(다른 키 암호문·형식 오류·`InvalidKeyException`)·일시 오류 구분, 같은 암호문 메모리 캐시(저장 때 넣고 지우면 다시 키 저장소), 원인 사슬 분류, 짧은 재시도(50·150ms 뒤 포기, 영구 무효면 바로), 토큰 흐름이 일시 오류 동안 null을 내보내지 않음.
- **`Phase89TokenStorageTest`(4개, Robolectric + MockWebServer)**: 저장 중 일시 오류에도 키를 지우지 않고 두 토큰을 다시 읽음, 복호화 일시 오류면 `hasAccessToken()`은 참·`getAccessToken()`은 `TokenUnavailableException`·회복 뒤 값, 로그아웃이 리프레시 토큰 읽기 일시 오류 뒤 다시 읽어 서버 폐기 요청 1번(`Bearer A1`, 본문 `R1`), 손상 처리기가 빈 설정을 돌려줌.
- **`Phase89NetworkTest`(4개, 순수 JVM)**: JSON 아닌 오류 본문은 `HTML 응답: 제목`(제목 속 호스트 가림)·`JSON 아닌 응답 (형식, N자)`만, 네트워크 예외 원문의 호스트·IP·포트를 `<host>`로, 토큰은 알고 있는 API 호스트에만(허용 호스트를 모르면 붙이지 않음).
- **`NetworkErrorMessagesTest`(+1개)**: 알 수 없는 예외의 영어 원문은 기본 문구로, `AuthApiException`·`TokenUnavailableException`은 앱 문구(토큰 일시 오류는 연결 문구가 아님). `TokenCipherTest`는 일시 오류 재시도에서 키를 지우지 않는 것으로 기대값을 바꿈.
- **실행**: `gradle -p android testDebugUnitTest --tests '*Phase89TokenTest' --tests '*Phase89TokenStorageTest' --tests '*Phase89NetworkTest' --tests '*NetworkErrorMessagesTest' --tests '*TokenCipherTest'`
- 실제 Android Keystore 일시 오류·키 무효화(잠금 화면 변경 등)와 로그인 화면 유지 여부는 실기기에서 확인합니다(Robolectric에는 Keystore가 없어 메모리 키로 대신함).

### 3.18 검색어 공백·마지막 수량 줄이기 확인·수정 저장 결과·장보기 바뀐 필드만 전송·이미 지워진 항목·표시 테스트 (Phase 92, `src/test`)

- **`Phase92PoliciesTest`(13개, 순수 JVM)**: 검색어 앞뒤 공백 무시(`InventorySearch`), 수량 1·0.5에서 `−`면 확인 창·그 밖은 바로 조정(`QuantityStepDecision`), 수정 저장은 성공(`null`)일 때만 시트 닫고 실패하면 문구 유지(`ItemEditSaveOutcome`), 장보기 수정 요청이 바꾼 필드만 담음·손대지 않은 필드는 다른 가족이 바꾼 값을 되돌리지 않음·메모는 사용자가 지웠을 때만 `clear_memo`·최신 값과 같거나 공백·대소문자만 다르면 보내지 않음·JSON에 바뀐 필드만(`{"unit":"팩"}`)(`ShoppingItemUpdate`), 구매 시각 오늘(KST)이면 `HH:mm`·아니면 `M/d HH:mm`·UTC 같은 날이라도 KST 전날이면 날짜 표시(`ShoppingPurchasedTime`), 큰 수량 지수 표기 없음(`ShoppingQuantityText`), 옮기기 시트 장소 선택 유지·사라지면 첫 장소(`MoveLocationSelection`), 복원 직후 목록이 비어 있으면 시트를 닫지 않음(`SheetTargetPresence`), 서버 날짜 형식 오류는 기한 없음(`CalculateDDayUseCase`).
- **`Phase92ShoppingGoneTest`(3개, Robolectric + MockWebServer)**: 이미 지워진 장보기 항목 삭제(`404`)는 성공으로 보고 기기 목록에서 지움, `500`은 실패로 남고 목록 유지, 수정 `404`는 기기 목록에서 지우고 `ShoppingItemGoneException`(`이미 삭제된 항목이에요. 목록에서 지웠어요.`).
- **실행**: `gradle -p android testDebugUnitTest --tests '*Phase92PoliciesTest' --tests '*Phase92ShoppingGoneTest'`
- 회전·`개발자 옵션 > 활동 유지 안 함`으로 탭·상세·수정·장보기 편집 시트와 입력값 복원, 수정 저장 중 표시·실패 시 시트 유지, `−` 확인 창, 상세 시트 `−`/`+`·입력칸의 TalkBack 이름, 48dp 터치 영역은 실기기에서 확인합니다(Compose 흐름은 단위 테스트 없음).

### 3.19 초대 코드 붙여넣기·입력 정리·만료 표시·방장 전용 동작·프로필 저장 결과·알림 설정 변환 테스트 (Phase 93, `src/test`)

- **`Phase93PoliciesTest`(11개, 순수 JVM)**: 공유 문장 통째 붙여넣기·한글에 붙은 코드·소문자에서 8자리 코드만 추출, 여러 개면 마지막·9자 이상 이어진 영문·숫자 안의 8자는 코드로 보지 않음, 서버 글자에 없는 코드(`ABCD1234`)는 영문·숫자만 남겨 앞 8자(`InviteCodeInput.extractFromPasted`), 직접 입력은 띄어쓰기·`-`·한글을 버리고 대문자 8자(`normalizeTyped`), 입력칸에 문장이 한 번에 들어오면 코드를 찾고 8자 뒤 한 글자는 무시(`onFieldChange`), 8자일 때만 참여·0·1·I·L·O 안내·예시에 공백 없음, 만료 시각 KST `M/d HH:mm까지 · N회 사용 가능`(시간대 없는 값은 UTC, 해석 실패면 횟수만)·만료 시각이 되면 지움·해석 실패면 그대로 둠(`InviteCodeDisplay`), 방장만 발급·이름 변경·역할 모르면 구성원(`HouseholdRolePolicy`), 바뀐 값만 보내고 구성원은 냉장고 이름 제외(`ProfileSaveRequest.plan`), 둘 다 성공하면 합친 안내·한쪽 실패면 성공 안내 + 실패 이유이고 시트 유지·하나만 요청했으면 이유에 접두어 없음(`ProfileSaveOutcome.combine`).
- **`NotificationPreferencesTest` +1(Robolectric)**: 변환으로 기준일·시각을 연달아 바꿔도 두 변경이 모두 남음(`updateSettings { it.copy(...) }`).
- **실행**: `gradle -p android testDebugUnitTest --tests '*Phase93PoliciesTest' --tests '*NotificationPreferencesTest'`
- 회전·다크 모드 전환·`활동 유지 안 함`으로 로그인·가구 설정·설정 시트 입력 복원, 실제 키보드(영문·대문자·자동 수정 끔·`이동`/완료 키), 클립보드 붙여넣기, 구성원 계정 화면, TalkBack 이름·탭 역할, 큰 글씨 칩 줄바꿈은 실기기에서 확인합니다(Compose 흐름은 단위 테스트 없음).

### 3.20 메뉴 추천 입력 보존·무료 AI 초기화 시각·등록 초안 저장·진행 중 추천 기억·늦은 목록 합치기 테스트 (Phase 94, `src/test`)

> (Phase 259 에서 제거) GPS 좌표 저장 변환(`GpsCoordsSaver`) 테스트는 위치 수집 제거(Phase 259)와 함께 지웠습니다.

- **`Phase94PoliciesTest`(8개, 순수 JVM)**: 무료 AI 없음 안내에 초기화 시각 붙임·시각을 모르거나 공백이면 마침표 문구(`NoFreeAiNotice`), 고른 재료 id·GPS 좌표 저장 변환 왕복·좌표 없음은 저장 안 함(`SelectedIdsSaver`·`GpsCoordsSaver`), 등록 초안이 답변 글·대기열·입력값·추가 묶음·기본 장소를 저장하고 사진 바이트는 빼고 되살림·가져온 뒤 고친 것도 유지(`AddItemDraftState.toSnapshot`·`restoreFrom`, `AddItemDraftSaved`), 크기 상한을 넘으면 답변 글·대기열을 빼고 그래도 넘으면 저장 안 함, 깨진 JSON 무시, 24시간 지난 진행 중 추천 기억 버림·같은 가구이고 생성 중이 아닐 때만 자동으로 이어서 확인(`PendingMenuRestorePolicy`), 새로고침 시작 뒤 성공한 추천이 늦은 응답에 없으면 남김·요청 전에 끝났거나 응답에 있으면 서버 목록·초기화 뒤에는 서버 목록(`MenuListFreshness`).
- **`Phase94SavedStateTest`(2개, Robolectric)**: `SavedStateHandle` 저장(`savedStateProvider().saveState()`) → 새 handle(`createHandle`)로 등록 초안 복원(사진 없음), `AiMenuPreferences` 진행 중 추천 기억 저장·읽기·삭제(엔진 선호는 유지).
- **실행**: `gradle -p android testDebugUnitTest --tests '*Phase94PoliciesTest' --tests '*Phase94SavedStateTest'`
- 다른 탭에 다녀오기·회전·`활동 유지 안 함`으로 메뉴 추천 조건·재료 선택 유지, 앱 종료 뒤 진행 중 추천 이어서 확인, 체크박스·스위치·버튼의 TalkBack 이름과 48dp, 링크 열 앱 없음 안내는 실기기에서 확인합니다(Compose 흐름은 단위 테스트 없음).

### 3.21 최소 버전보다 낮은 최신 버전·받은 APK 버전 확인·내려받기 취소 테스트 (Phase 96, `src/test`)

- **`Phase96PoliciesTest`(5개, 순수 JVM)**: 강제 업데이트인데 최신 버전이 최소 버전보다 낮거나 없으면 `준비 중`·내려받기 없음, 최신 버전이 최소 버전을 채우거나 선택 업데이트면 내려받기 허용(현재보다 높을 때만)(`AppUpdateOfferPolicy`), `decideAppUpdate`의 `isPreparing` 표시, 받은 APK versionCode가 안내 값과 다르거나 현재 이하·읽지 못하면 거부(`ApkVersionCheck`).
- **`Phase96DownloadTest`(4개, MockWebServer)**: 안내 버전과 다른 APK·현재보다 높지 않은 APK 거부와 파일 삭제, `startDownload`가 업데이트 관리자 범위에서 실행되고 진행 중 두 번째 시작은 무시, 아주 천천히 오는 본문을 받는 중 `cancelDownload()`하면 막힌 읽기가 바로 끊기고 `Idle`·받던 파일 삭제·다시 시작 가능.
- `InAppApkUpdaterTest`의 가짜 검증기는 APK versionCode를 돌려주도록 바뀜(테스트 수 변화 없음).
- **실행**: `gradle -p android testDebugUnitTest --tests '*Phase96PoliciesTest' --tests '*Phase96DownloadTest' --tests '*InAppApkUpdaterTest'`
- 내려받기 중 화면 회전(진행 표시 유지), 준비 중 안내의 `다시 확인`, 실패 뒤 `다시 시도`가 정보를 다시 받는지는 사이드로드 빌드 실기기에서 확인합니다.

### 3.22 프로세스 종료 뒤 메뉴 추천 입력 복원·복원된 시트 대상 정리 테스트 (Phase 98, `src/test`)

> (Phase 261 에서 제거) 지역 입력(가구 지역 따라가기·직접 고침 여부) 테스트는 동네 기능 제거(Phase 261)와 함께 지웠습니다.

- **`Phase98PoliciesTest`(9개, 순수 JVM)**: 가구를 아직 모르면 저장한 값 그대로·같은 가구면 고른 재료와 추천 유지·저장한 가구와 다르면 기본값(가구별 기억한 추천, 가구 지역)·가구를 모를 때 저장한 값은 정해진 가구의 값으로 이어 씀·지역은 직접 고치지 않았을 때만 가구 지역을 따라감·맞춘 결과를 다시 맞춰도 같음(`TodayMenuHouseholdInputs.reconcile`), 목록을 읽기 전에는 대상을 지우지 않고 읽은 뒤 없으면 한 번도 나타나지 않았어도 지움(`RestoredSheetTarget.shouldClear`), 다른 가구의 목록이거나 아직 읽기 전이면 읽은 목록으로 보지 않음(`RestoredSheetTarget.loadedIdsFor`).
- **`Phase98SavedStateTest`(1개, Robolectric)**: 메뉴 추천 입력(저장한 가구 번호·고른 재료·고른 추천·지역·직접 고침 여부, 번호 없음 포함) 저장 변환 왕복(`TodayMenuHouseholdInputs.Saver`).
- **실행**: `gradle -p android testDebugUnitTest --tests '*Phase98PoliciesTest' --tests '*Phase98SavedStateTest'`
- `활동 유지 안 함`으로 메뉴 추천 재료·추천 칩·고친 지역이 복원 뒤에도 남는지, 다른 기기에서 지운 품목·장보기 항목의 수정 시트를 연 채 앱이 종료된 뒤 다시 열면 숨은 시트 상태가 정리되는지는 실기기에서 확인합니다(Compose 흐름은 단위 테스트 없음).

### 3.23 알림 예약 복구·로그아웃 시 알림·작업 정리·알림 눌러 열기·예약 시각 올림 테스트 (Phase 100, `src/test`)

- **`Phase100PoliciesTest`(9개, 순수 JVM)**: 분 단위 올림(`Phase100Policies.ceilMinutes`), 초가 남으면 예약 지연을 올려 설정 시각 이후에 실행·지연이 지난 실행 시각은 항상 설정 시각 이후(`ExpiryAlertSchedule.initialDelayMinutes`), 앱 시작 때 로그인과 가구가 모두 있어야 예약 확인(`shouldSyncScheduleOnLaunch`), 토큰이 없을 때만 워커 종료(`shouldStopForLoggedOut`), 끝부분 설정 → 처음 읽은 설정 → 기본 시각 순으로 다음 예약·알림을 껐거나 작업이 취소되면 예약 안 함(`nextRunAfterWork`), 알림으로 열 때마다 요청 번호 증가(`ExpiryNotificationLaunch.nextOpenRequest`).
- **`Phase100ExpiryWorkerTest`(4개, Robolectric + `WorkManagerTestInitHelper`·`TestListenableWorkerBuilder`)**: 토큰이 없으면 워커가 예약 작업을 취소하고 저장된 예약 시각을 지운 뒤 성공, 로그인 상태면(가구 없음) 끝날 때 설정 시각으로 다음 작업 예약, 알림을 꺼 두면 다음 예약 없음, 요약 알림 지우기(보낸 적 없어도 안전)와 알림 Intent의 `FLAG_ACTIVITY_SINGLE_TOP`·`임박` 표시.
- **실행**: `gradle -p android testDebugUnitTest --tests '*Phase100PoliciesTest' --tests '*Phase100ExpiryWorkerTest'`
- 앱이 열려 있을 때 알림을 누르면 입력 중이던 시트가 남은 채 `임박` 목록이 열리는지, 로그아웃 뒤 알림창이 비는지, 작업 기록을 지운 뒤 앱을 다시 켜면 예약이 되살아나는지는 실기기에서 확인합니다(`onNewIntent`·Compose 흐름과 `MainViewModel` 시작 예약은 단위 테스트 없음).

### 3.24 재고 화면 이름 변경 권한·순서 버튼 진행 중 비활성·진단 힌트 요약 테스트 (Phase 101, `src/test`)

- **`Phase101PoliciesTest`(3개, 순수 JVM)**: 재고 화면 `냉장고 이름 수정`은 방장(대소문자 무시)만 활성, 구성원·역할 모름(`null`·빈 값·모르는 값)은 비활성·`방장만 변경할 수 있어요`·창 열지 않음(`InventoryHouseholdRename`), 순서 바꾸기 진행 중이면 위·아래 모두 비활성, 처음은 위로·끝은 아래로·하나뿐이면 둘 다 못 감(`ReorderButtons`).
- **`Phase101DiagnosticHintTest`(4개, 순수 JVM)**: 앱 예외(`UserFacingException`)는 원문 그대로, 그 밖은 `예외 종류: 원문`에서 호스트·IP를 `<host>`로 가림, 원문 없으면 종류만·200자 상한(`DiagnosticSummaries.exceptionHint`), 시작 연결 확인 분류(`LaunchConnectionClassifier`)도 같은 규칙.
- **실행**: `gradle -p android testDebugUnitTest --tests '*Phase101PoliciesTest' --tests '*Phase101DiagnosticHintTest'`
- 구성원 계정으로 재고 화면 가구 메뉴의 `냉장고 이름 수정`이 비활성·안내로 보이는지, 카테고리 위·아래를 누른 직후 버튼이 잠깐 비활성되는지는 실기기에서 확인합니다(Compose 흐름과 `MainViewModel` 진단 기록은 단위 테스트 없음).

### 3.25 장보기 체크 404·계속 거절되는 대기 체크·끝난 품목 캐시·모든 가구 대기 체크·체크 연타 순서 테스트 (Phase 102, `src/test`)

- **`Phase102PoliciesTest`(5개, 순수 JVM)**: 대기 체크 전송 실패 처리(`PendingPurchaseFlushPolicy`) — `IOException`(시간 초과 포함)은 멈춤, `404`는 행 삭제, `400`·`403`·`409`·`422`는 대기 해제, `401`·`429`·5xx와 HTTP·연결이 아닌 오류는 대기를 남기고 계속. `ACTIVE`만 기기 품목 표에 둠(`ItemCachePolicy`), 보낼 가구는 중복 없이 번호 순(`PendingPurchaseHouseholds`).
- **`Phase102ShoppingSyncTest`(6개, Robolectric·메모리 Room·MockWebServer)**: 체크 `PATCH` `404`는 `ShoppingItemGoneException`·행 삭제·대기 0, 503으로 거절된 대기 체크는 남기고 다음 품목 `PATCH`와 목록 `GET`을 계속, 연결 문제면 첫 품목에서 멈추고 목록도 받지 않음, 거절로 남은 대기가 있으면 `완료 비우기` 요청을 보내지 않음(`PendingShoppingPurchasesException`), 모든 가구 전송은 가구 1이 연결 실패여도 가구 2를 보내고 남은 1건 반환, 소비·폐기 응답(`CONSUMED`·`DISCARDED`)은 기기 품목 행 삭제·부분 소비(`ACTIVE`)는 유지.
- **`Phase102PurchaseToggleOrderTest`(2개, 순수 JVM)**: 같은 품목의 체크·해제는 앞선 요청이 끝난 뒤 순서대로(`KeyedSerialRunner`), 다른 품목은 서로 막지 않음.
- **기존 테스트 수정**: `ShoppingOfflinePurchaseTest.pendingCheckSurvivesServerErrorDuringSync` — 대기 체크 전송이 503이어도 목록을 받고 대기 체크는 남음(예전에는 새로고침이 `HttpException`으로 실패).
- **실행**: `gradle -p android testDebugUnitTest --tests '*Phase102*'`
- 연결 복구 시 다른 가구의 대기 체크 전송(`MainViewModel.observeReconnectForSync`)과 체크 연타의 화면 반영은 실기기에서 확인합니다(뷰모델 흐름은 단위 테스트 없음).

### 3.26 백업 서비스 제한 시간·받은 편지함 훅 신뢰 경계·업로드 토큰·검증 건너뜀·수명 주기 합치기 테스트 (Phase 103, `scripts/tests`)

- **`test_check_inbox_hook.py`(8개, 신규)**: `_http_json`을 가짜 함수로 바꿔 네트워크 없이 실행. 시스템 메시지(`injectSteps[].systemMessage`)에 의견 제목·진단 요약·항목 번호가 없고 개수와 로컬 파일 경로만 있음(원문은 `diagnostics_local/*.md`에만), 훅 입력의 `cwd`가 저장소 경로를 바꾸지 않음(다른 폴더의 `.env.local`을 읽지도, 그곳에 쓰지도 않음), 미완료 의견을 `status=OPEN`·`status=IN_PROGRESS`로 각각 조회해 최신순으로 합침, 항목 없음·네트워크 오류·잘못된 입력에도 `{}`/정상 종료.
- **`test_upload_backup_oci.py`(+2, 9개)**: 가짜 `CURL_BIN`이 인자에 PAR 토큰이 있으면 실패(97)하고 `-K -`가 없으면 실패(98) — 기존 업로드·재시도 경우가 모두 이 조건에서 통과. curl 표준 오류는 `curl error (attempt N): …`로 기록되고 토큰은 `/p/***/`로 가려짐.
- **`test_backup_db.py`(+4)**: `verify_backup.sh`가 3(건너뜀)으로 끝나면 `.verified` 없이 백업 성공, 그때도 업로드 실패면 1. `verify_backup.sh`는 `local-db` 없이 `postgres`가 꺼졌을 때·백업이 없을 때 3. `fridge-db-backup.service`의 `[Service]`에 `TimeoutStartSec=2h`(텍스트 확인). `test_verify_backup.py`의 백업 없음 기대값도 3으로 변경.
- **`test_oci_backup_setup.py`(+4)**: 수명 주기 정책을 읽어 다른 규칙은 그대로(같은 객체) 두고 `delete-old-db-backups`만 교체, 없으면 끝에 추가, `404`는 정책 없음, 읽기 실패(`403`)면 쓰지 않음. PR 검사(`pr-check.yml`)가 `oci>=2.120`·`cryptography`를 설치한 뒤 실행해 CI에서도 건너뛰지 않습니다.
- **실행**: `python -m unittest discover -s scripts/tests -v` — `oci`·`cryptography`가 있는 가상 환경에서 61개 모두 실행·통과(건너뜀 0), 없는 환경에서는 OCI 10개 건너뜀.
- `smoke_test_release_apk.sh`(부팅 미완료 시 중단, 앱 프로세스 충돌·ANR만 실패, here-string)와 `setup-oci-backup.yml`의 `trap`은 단위 테스트 없음 — 가짜 `adb`로 수동 확인, 워크플로는 YAML 파싱과 원격 스크립트 `bash -n`으로 확인했습니다.

### 3.27 활동 기록 KST 날짜·무료 AI 초기화 시각·자정 뒤 AI 메뉴 상태 다시 불러오기 테스트 (Phase 104, `src/test`)

- **`Phase104PoliciesTest`(7개, 순수 JVM)**: 활동 기록 날짜는 KST(`2026-12-14T23:30:00Z` → `2026-12-15`, 소수 초·시간대 없는 문자열은 UTC로), 해석 못 하면 앞 10자리(`ActivityLogDate`). 무료 AI 없음 안내의 초기화 시각은 설정됨·소진 칸만(OpenAI 미설정 00:00Z·Gemini 소진 08:00Z → `오늘 오후 5:00 초기화`), 소진 칸 중 가장 이른 시각·사용 가능 칸 무시, 소진 칸이 없거나 시각이 없으면 전체 최솟값·빈 목록은 `null`(`NoFreeAiReset`). 앱 시작·자정 다시 불러오기는 가구가 없으면 부르지 않고 있으면 그 가구로, 불러오는 중에는 겹쳐 부르지 않고 끝나면 다시 부름(`AiMenuStatusDayReload`).
- **실행**: `gradle -p android testDebugUnitTest --tests '*Phase104*'`
- 밤에 한도를 다 쓴 뒤 화면을 켜 둔 채 자정을 넘기거나 아침에 앱으로 돌아왔을 때 `오늘 추천 완료 · 내일 0시 초기화`와 비활성 버튼이 풀리는지는 실기기에서 확인합니다(`MainViewModel.onAppStart` 흐름은 단위 테스트 없음).

### 3.28 릴리스 빌드 예외 이름 유지·R8 매핑 보관 확인 (Phase 105, 빌드 확인)

- **`assembleRelease`(로컬, 서명 없이 `app-release-unsigned.apk`)**: `mapping.txt`에서 `TokenUnavailableException`·`retrofit2.HttpException`·`JsonDecodingException`·`StreamResetException`·`SerializationException`이 원래 이름 그대로인지 확인(`-keepnames class * extends java.lang.Throwable`).
- **워크플로**: `deploy-android-apk.yml` YAML 파싱, R8 매핑 산출물(`mapping-v<버전>-b<코드>`, 90일, 파일 없으면 실패) 단계가 AAB 산출물 다음에 있음.
- 축소된 클래스로 API 응답을 해석해 보는 자동 시험은 없음(보류).

### 3.29 AI 워커 환경 변수·감시기 SDK 지연 불러오기·버전 고정·배포 전 디스크 확인 (Phase 106, 워커 `tests`·`scripts/tests`)

- **`legacy/fastapi-server/tests/test_phase106_worker_env.py`(5개, 신규, CI `worker-test`의 `test_*worker*.py`에 포함)**: `server/compose.prod.yml`을 읽어 `ai-worker`에 `env_file`이 없음, `JWT_SECRET_KEY`·`DATABASE_URL`·`FAMILY_REGISTRATION_CODE`·`INBOX_READ_KEY`가 어디에도 없음, `environment:` 키 집합이 `app.worker`가 불러오는 `app.*` 모듈(새 인터프리터에서 확인)의 `settings.<이름>` 참조(속성은 필드로 바꿈: `*_fallback_models_list`→`*_fallback_models`, `is_production`→`APP_ENV`)와 정확히 같음(빠진 키·남는 키 모두 실패), 모든 값이 `${KEY-기본값}` 형태이고 기본값을 `Settings`로 해석하면 필드 기본값과 같음, 이 40개 값만 넣고 `APP_ENV=production`·토큰을 준 새 프로세스에서 워커가 기동해 `/healthz`가 `ok`(JWT·DB 설정 없이).
- **`scripts/tests/test_ampere_watcher.py`(8개, 신규)**: 새 인터프리터에서 `watcher` 모듈 import, 설정 파일 없음(`main()` 0), `mode = "off"`(`--once`) 뒤에도 `oci`가 `sys.modules`에 없음, `run({"mode": "off"})`는 SDK 를 부르지 않음, `notify` 모드는 가짜 `oci` 모듈로 감시를 시작해 용량 리포트를 한 번 확인(`1회 확인 완료.`), 실제 SDK 가 있으면 `is_transient`(429·5xx 참, 400·그 밖의 예외 거짓), `requirements.txt`는 `oci==X.Y.Z` 한 줄이고 `pr-check.yml`이 같은 버전을 설치.
- **PR 검사**: `pr-check.yml`이 `server/ampere-watcher/**` 변경에도 실행되고 `oci==2.194.0`을 설치합니다.
- **실행**: `cd legacy/fastapi-server && uv run ruff check . && AI_MENU_MODE=stub uv run pytest -q tests/test_ai_worker.py tests/test_phase106_worker_env.py`(58개 통과), `python -m unittest discover -s scripts/tests -v`(`oci==2.194.0`·`cryptography` 가상 환경에서 69개 통과·건너뜀 0, 없는 환경은 OCI 11개 건너뜀).
- **워크플로·Compose**: `compose.prod.yml`과 모든 워크플로 YAML 파싱, `deploy-server.yml`의 각 `run`과 원격 스크립트(heredoc) `bash -n`, `docker compose config`로 `.env`의 빈 값(`GEMINI_FALLBACK_MODELS=`)은 빈 값 그대로·없는 키는 기본값·`oom_score_adj`(-900·500·500) 반영 확인, 디스크 확인 스크립트를 로컬에서 기준 2048MB(통과)·아주 큰 값(실패, 종료 코드 1)으로 실행.
- 감시기 빌드 실패 시 이전 이미지 유지·`--scale ampere-watcher=0` 경로와 실제 VM 디스크 확인은 단위 테스트 없음 — 다음 배포 로그에서 확인합니다.

### 3.30 꺼진 AI 칸 초기화 시각·체크 화면 즉시 반영·대기 체크 보내기 차례 테스트 (Phase 107, `src/test`)

- **`Phase107NoFreeAiResetTest`(1개, 순수 JVM)**: 한도 0으로 끈 칸은 `EXHAUSTED`여도 초기화 시각 후보가 아님(한도 0 칸 01:00Z·한도 있는 소진 칸 08:00Z → 08:00Z), 한도 있는 소진 칸이 없으면 전체 최솟값.
- **`Phase107PoliciesTest`(5개, 순수 JVM)**: 보낼 값은 기기 최신 상태의 반대(행이 없으면 화면 값의 반대, `PurchaseToggleDecision`). `PurchaseToggleTracker` — 첫 요청 거절은 더 나중 탭이 있으면 그대로·마지막 탭 거절은 처음 상태로, 앞선 요청이 받아들여졌으면 그 서버 값으로 되돌림, 나중 탭이 있으면 응답을 쓰지 않음, 끝난 요청은 다시 되돌리지 않음·품목끼리 분리, 대기 체크 전송 성공이 기준 값을 맞춤.
- **`Phase107ShoppingPurchaseOrderTest`(5개, Robolectric·메모리 Room·MockWebServer)**: 첫 `PATCH`를 붙잡은 채 — 두 번째 탭이 기기에 바로 보이고 앞 요청이 끝난 뒤 해제를 보냄, 세 번 연타는 체크·해제·체크 순서로 가고 마지막 값이 남음, 첫 요청 500이어도 두 번째 탭 값을 되돌리지 않음, 보내는 중인 대기 체크가 끝난 뒤에 사용자 해제를 보냄, 보내는 중인 사용자 체크 뒤의 대기 체크 보내기는 차례를 기다렸다가 대기가 풀렸으면 다시 보내지 않음.
- **실행**: `gradle -p android testDebugUnitTest --tests '*Phase107*'`
- 실기기의 느린 네트워크에서 연타했을 때 화면 반영은 확인하지 않았습니다(뷰모델은 저장소 함수를 부르기만 함).

### 3.31 사진 압축 마무리·등록 두 번 누름·사진 오류 문구·수정 시트 새 사진 저장 테스트 (Phase 108, `src/test`)

- **`Phase108PhotoPickRunTest`(4개, 순수 JVM·`runTest`)**: `PhotoPickRun` — 성공이면 결과를 초안에 넣고 압축 중 표시를 내리며 임시 파일을 한 번 지움, 실패면 표시를 내리고 앱 예외 문구만 원문(시스템 예외는 `이미지를 처리할 수 없습니다.`), 압축 중 작업 취소(화면 이탈)에도 표시를 내리고 임시 파일을 지우며 문구는 남기지 않음, 그사이 다시 골랐거나 `초기화`했으면 늦은 결과·문구를 버리고 최신 선택의 표시는 건드리지 않음.
- **`Phase108PoliciesTest`(3개, 순수 JVM)**: `PhotoErrorText` — `PhotoTooLargeException`·`PhotoProcessingException`(읽기 실패·형식·메모리 부족)만 원문, `FileNotFoundException`(URI)·일반 예외·빈 문구는 기본 문구, 카메라 실패는 `카메라를 실행할 수 없습니다.`. `DraftSubmitGate` — 첫 누름에 바로 `등록 중`을 켜고 이전 오류를 지움, 두 번째 누름은 무시, 중단하면 다시 누를 수 있음. `EditSheetPhotoSaving` — 합계 400KB 이하만 저장, 복원은 두 장 모두 있을 때만.
- **실행**: `gradle -p android testDebugUnitTest --tests '*Phase108*'`
- 테스트 메서드 이름에 한글을 쓰면 `runTest` 람다 클래스 파일 이름 때문에 ASCII 로캘 빌드에서 컴파일러가 실패해, `Phase108PhotoPickRunTest`는 영문 이름에 한글 설명 주석을 붙였습니다.
- 실기기에서 압축 중 회전·탭 전환, 수정 시트 회전 뒤 새 사진 유지는 확인하지 않았습니다(뷰모델·화면은 위 규칙을 부르기만 함).

### 3.32 텍스트 입력 정규화·AI 장보기 수량·날짜 범위·카테고리 대소문자·사진 한도 설정 테스트 (Phase 109·108 서버, `server/tests`)

- **`tests/phase109_text.rs`(8개, 신규)**:
  - AI 부족 재료 장보기 추가 `quantity` `0.001` → `422 greater_than`(`POST /shopping-items`와 같은 `type`·`msg`), `1e9`·`"100000000"` → `422 less_than_equal`(`loc: ["body", "items", i, "quantity"]`), `1.005` → `1.00`·생략 → `1.00`·`99999999.99` 허용, 실패 요청은 아무것도 넣지 않음.
  - NFD `우유`로 만든 장보기·단위·품목 이름은 NFC로 저장, AI 추가의 NFC `우유`·앞뒤 공백 NFD는 건너뜀, DB에 직접 넣은 NFD 행도 같은 키, 카테고리 NFC 뒤 NFD 같은 이름 `409`, NFD 검색어로 NFC 품목 검색, NFD 낱자 150개(정규화 후 75자)는 150자 제한 안.
  - 폭 없는 공백·결합자·BOM·방향 제어만 있는 품목·장보기·카테고리·보관 장소·가구 이름·별명·AI 부족 재료 이름 → `422 string_too_short`, 사이에 낀 형식 문자는 지우고 저장(중복 판정 포함), 메모 `\u200B` → `null`.
  - 한 줄 필드 줄바꿈·탭·제어 문자(품목 이름·카테고리 코드·메모의 BEL, 장보기 이름·단위, 카테고리·장소·가구 이름, 의견 제목·본문의 BS, 별명, 지역) → `422 string_pattern_mismatch`, 메모·의견 본문의 줄바꿈·탭은 저장, 앞뒤 줄바꿈은 공백 제거, 진단 기록은 제어 문자를 지우고 `201`.
  - 날짜 `-5000-01-01`·`0000-01-01`·`1899-12-31` → `422 greater_than_equal`, `+10000-01-01` → `less_than_equal`, `1900-01-01`·`9999-12-31` 허용, 생성 `lots[].opened_at`·묶음 추가·수정·개봉·장보기 → 재고 이동 날짜도 검사.
  - 카테고리 `Snack` 뒤 `snack` 생성·다른 카테고리를 ` SNACK `으로 수정 `409`, 자기 이름의 대소문자만 바꾸기는 `200`.
  - 공백뿐인 의견 `app_version`·진단 `device_model`·`android_version`·`summary` → `NULL`, 묶음 메모 200자 + 앞뒤 공백 허용·201자 `422 string_too_long`·줄바꿈 허용.
  - `MEDIA_MAX_DETAIL_BYTES=204800`·`MEDIA_MAX_THUMB_BYTES=51200`이면 사진 업로드 주소 발급에서 한도 + 1 → `422 less_than_equal`(`msg`에 설정 값), 한도 값은 `200`, 기본 설정은 예전 고정 값(512000·102400)과 같음.
- **단위 테스트(2개 추가)**: `text::tests` — NFC·형식 문자 제거·결합 문자 합치기·`fold_key`, 한 줄·여러 줄 제어 문자 규칙·`strip_controls`. `auth::fields` 길이 테스트에 `line_text` 확인 추가.
- **실행**: `cargo fmt --check`, `cargo clippy --all-targets -- -D warnings`, `cargo test`(SQLite 318개), `TEST_PG_URL=postgres://postgres:postgres@localhost:5432 cargo test`(PostgreSQL 318개). 기존 테스트 수정 없음.
- 이미 저장된 NFD·형식 문자 행은 바꾸지 않습니다(마이그레이션 없음). 비교가 필요한 곳(카테고리 이름·AI 장보기 중복)만 저장 값도 정규화해 비교합니다.

### 3.33 재고 검색 NFC·이름 정렬·월 바뀜 리포트·필터 정리·폐기 확인·묶음 표시 테스트 (Phase 110, `src/test`)

- **`Phase110PoliciesTest`(10개, 순수 JVM)**: `InventorySearch` — 분리형(NFD) 이름·검색어·메모도 찾고 대소문자 구분 없음. `InventoryItemOrder` — 이름순은 NFC 이름을 한국어 `Collator`로 비교(분리형 이름이 맨 앞으로 가지 않음)·같은 이름은 id 순, 대소문자는 1차 기준이 아님, 기한순은 D-day 빠른 순·기한 없음 맨 뒤·같은 D-day는 이름순 규칙. `InventoryFilterSelection` — 없어진 장소 id·카테고리 코드는 선택 해제. `ExpiringOpenTracker` — 알림 열기 요청이면 `임박`을 켜고 가구가 바뀌면 끄며 A→B→A로 돌아와도 다시 켜지 않음, 새 요청이면 다시 켬, 가구를 아직 모를 때 연 요청은 처음 정해지는 가구에서 유지. `MonthlyStatsMonthRollover` — 불러온 월과 KST 오늘의 월이 다를 때만 다시 불러옴(불러온 적 없으면 아님). `DiscardConfirmTarget` — id로 지금 목록에서 찾고 없으면 `null`. `InventoryLotChips` — 묶음 2개 이상이면 `묶음 N`, 개봉 묶음이 있으면 `개봉`.
- **실행**: `gradle -p android testDebugUnitTest --tests '*Phase110*'`
- 테스트 메서드 이름은 3.31절과 같은 이유로 영문 이름에 한글 설명 주석을 붙였습니다.
- 실기기에서 TalkBack 읽기·48dp 누름 영역, 동기화 배너가 뜰 때 장소 탭 가로 스크롤 유지, 켜 둔 채 월이 바뀔 때 리포트 갱신은 확인하지 않았습니다(화면·뷰모델은 위 규칙을 부르기만 함).

### 3.34 로그아웃 뒤 입력 비움·입력 검증 오류 문구·가입 입력 규칙·가구 만들기 후속 실패 테스트 (Phase 111, `src/test`)

- **`Phase111PoliciesTest`(7개, 순수 JVM)**: `AuthSecretsReset` — 로그인 상태가 바뀔 때(로그아웃·로그인 성공)만 비우고 처음 그린 로그아웃 상태·같은 상태 유지에는 비우지 않음. `RegisterInputRules` — 아이디 허용 문자·3~32자(앞뒤 공백 제거), 비밀번호 8~128 코드 포인트(이모지는 1자로 셈, 공백 유지), 닉네임·가구 이름 앞뒤 공백 제거 뒤 1~100자·가운데 제어 문자(탭 포함) 거절·끝 줄바꿈은 서버처럼 허용, 등록 버튼 조건, 100 코드 포인트 자르기에서 서로게이트 쌍 유지. `HouseholdSetupFollowUp` — 만든·참여한 가구를 목록에 넣고(같은 id 교체) 안내 문구에 `실패`가 없음.
- **`Phase111ValidationErrorMessagesTest`(4개, 순수 JVM)**: `ValidationErrorMessages.fromRawBody` — 가입 필드(`username`·`password`·`nickname`·`name`)의 `string_too_short`·`string_too_long`·`string_pattern_mismatch`, 중첩 `loc`(`["body","items",0,"quantity"]`)의 `greater_than`, `less_than_equal`·날짜 `greater_than_equal`·`missing`·`json_invalid`·모르는 필드·빈 `detail`, `error` 봉투·문자열 `detail`·JSON 아님은 `null`, 받침에 따른 조사.
- **`Phase111ValidationErrorRepositoryTest`(3개, Robolectric·MockWebServer·실제 `FridgeRepository`)**: 가입 `422`가 `AuthApiException`의 한국어 필드 문구가 되고, 읽을 수 없는 `422`도 `인증에 실패했습니다`가 아님. 가구 만들기 `422`는 `extractErrorBody`→`NetworkErrorMessages.userMessage`로 `가구 생성 실패` 대신 필드 문구.
- **실행**: `gradle -p android testDebugUnitTest --tests '*Phase111*'`
- 테스트 메서드 이름은 3.31절과 같은 이유로 영문 이름을 씁니다.
- 화면(로그아웃 뒤 입력칸 비움·입력칸 아래 안내)과 뷰모델 후속 실패 흐름은 위 규칙을 부르기만 하며, 실기기 확인은 하지 않았습니다.

### 3.35 AI 추천 형식 오류 수리·마감 안 재시도·저장 결과 재검증·사용량 집계 테스트 (Phase 112, `server/tests`)

> (Phase 262·264 에서 제거) GPS가 붙은 지역 120자·가격 1억 원 상한·합계 포화 테스트는 지역·가격 칸 제거와 함께 지웠습니다.

- **`tests/phase112_ai.rs`(21개, 신규)**:
  - 형식 오류: 목 OpenAI 서버가 스키마에 맞지 않는 본문을 주면 대체 모델이 있어도 요청은 합성 1회 + 수리 1회(수리 프롬프트에 원문 포함, 기록 `SYNTHESIS`·`REPAIR`), JSON 아닌 본문도 `StructuredOutputError`(원문 8000자). `classify_ai_exception`은 문구의 `4290` 같은 숫자로는 `AI_RATE_LIMITED`가 아니고 `status_code = 429`면 `AI_RATE_LIMITED`.
  - 마감: `deadline_call_timeout`(마감 없음·넉넉함·남은 시간 − 20초·5초 미만 `None`·지난 마감)과 `retry_fits`를 직접 정한 시각(가짜 시계)으로 확인. 목 서버로 재시도 대기 뒤 시간이 모자라면 `429` 재시도 없이 1회, 마감이 넉넉하면 `500` 뒤 재시도, 마감이 10초 남으면 OpenAI·Gemini 모두 요청 0건(`AI_TIMEOUT`), `429 insufficient_quota`는 재시도 없음. 가짜 LLM으로 `insufficient_quota`면 `balanced_premium`의 premium → bulk(대체 모델 포함)를 건너뛰고 Gemini 합성, 작업 마감이 OpenAI·Gemini 호출에 그대로 전달됨.
  - 저장 결과: 147자 한글 메뉴 이름·150자 재료 이름의 검색 링크가 500자 안·글자 단위로 잘림·재검증 통과, GPS가 붙은 100자 지역이 120자, `i64::MAX` 가격이 1억 원으로·합계 포화, 151자 메뉴 이름은 `validate_for_storage`가 `502 AI_RECOMMENDATION_FAILED`. API로 같은 결과를 내면 `FAILED`·`used_today` 0.
  - 사용량: 가짜 OpenAI가 사용량 없이 성공하면 `TIMEOUT_ESTIMATE`(예약 추정치) 1건, 사용량이 있으면 `SYNTHESIS`만, Gemini 검색이 사용량 없이 성공하면 검색 1회 포함 추정치. 워커가 사용량 없이 성공하면 추정치 기록·메뉴 5개·목록 20개.
  - 워커 응답: `cap_worker_output` 목록별 상한, 목 워커가 1MB 넘는 본문을 주면 `InvalidResponse`(`may_have_consumed`), 작은 본문은 그대로 읽음.
  - 모델 이름: `OPENAI_MODEL`·`OPENAI_BULK_MODEL` 70자로 비동기 추천 → `RUNNING`·`SUCCEEDED` 모두 64자(PostgreSQL `VARCHAR(64)`에서도 통과).
- **기존 테스트 수정**: `ai_llm_clients.rs` 스키마 불일치 응답 → `StructuredOutputError`·원문·재시도 없음, `ai_menu_agent.rs` `synthesis_timeout_records_reservation_estimate`의 연결 실패 경우는 뒤이은 성공 호출이 사용량을 보고하게 함(의도: 연결 실패는 추정치 없음). 가짜 OpenAI에 받은 마감 기록·`usage_on_error`, 가짜 Gemini에 받은 마감·`usage_missing` 추가.
- **실행**: `cargo fmt --check`, `cargo clippy --all-targets -- -D warnings`, `cargo test`(SQLite 339개), `TEST_PG_URL=postgres://postgres:postgres@localhost:5432 cargo test`(PostgreSQL 339개).
- 실제 OpenAI·Gemini의 `Retry-After` 헤더 대기는 목 서버가 헤더를 보내지 않아 기본 0.5초 대기로 확인했습니다(같은 `retry_fits` 규칙).

### 3.36 장보기 50개씩 나눠 넣기·일부 실패 안내·단위 불일치 품목·입력 상한·합치기 후보 NFC 테스트 (Phase 113, `src/test`)

- **`Phase113PoliciesTest`(13개, 순수 JVM)**: `ShoppingMoveChunks` — 50개씩 나누기(120→50·50·20, 51→50·1, 빈 목록), 실패한 묶음에서 멈추고 보낸·못 보낸 항목 구분, 모두 성공, `N개 넣었고, 나머지 M개는 …` 문구(하나도 못 넣었으면 이유만). `MergeUnitMismatch` — `details.shopping_item_id` 읽기(코드가 다르거나 `details`가 없으면 `null`), 받침에 따른 `'우유'는`·`'식빵'은`. `ShoppingMoveOutcome` 성공 때만 닫기. `ValidationErrorMessages` 목록 `too_long`·`too_short`(원문 한도 읽기, `fromRawBody`). `ShoppingInputLimits` 서버 상한(150·30·500)·코드 포인트 자르기(서로게이트 쌍 유지). 장소 없음 안내, 시트 상태 저장 값 왕복, 목록·합치기 행 수량 표기 동일(`1개`), `SameItemMatcher.normalizeName` NFD 이름.
- **`Phase113ChunkedMoveTest`(2개, Robolectric·메모리 Room·MockWebServer·실제 `FridgeRepository`)**: 구매 완료 120개를 50·50·20개 요청으로 보내고 기기 목록이 비는지, 두 번째 요청이 `409 MERGE_UNIT_MISMATCH`면 세 번째를 보내지 않고 첫 묶음 50개 행만 지워지며 `extractErrorBody`의 `details.shopping_item_id`를 읽는지.
- **실행**: `gradle -p android testDebugUnitTest --tests '*Phase113*'`
- 테스트 메서드 이름은 3.31절과 같은 이유로 영문 이름을 씁니다.
- 화면(입력 유지·시트 안 오류 문구·체크 행 접근성·회전 유지)은 위 규칙을 부르기만 하며, 실기기 확인은 하지 않았습니다.

### 3.37 설정 화면 이름 상한·시트 대상 id 찾기·편집 창 닫기·구성원 수 표기·행 버튼 설명·삭제 진행 중 막기 테스트 (Phase 114, `src/test`)

- **`Phase114PoliciesTest`(10개, 순수 JVM)**: `SettingsNameLimits` — 카테고리 50·장소 100 코드 포인트 자르기(서로게이트 쌍 유지), 서버 상한(`routes/categories.rs`·`routes/locations.rs`)과 같은 값. `SheetTargetLookup` — id로 지금 목록에서 찾기(이름이 바뀌면 새 값), 저장한 id가 목록에 없을 때만 `isGone`. `EditorDialogResult` — 성공(`null`)일 때만 닫기, 수정 창은 같은 대상이 열려 있을 때만 닫기. `SettingsCountLabels` — 구성원 수 모르면 `가족 –명`, `최근 N건`. `RowActionLabels` — 위로·아래로·수정·삭제·하위 추가·메모 삭제·색상 설명에 이름, 마지막 장소 삭제 불가 이유.
- **`Phase114InFlightIdsTest`(3개, 순수 JVM)**: `InFlightIds` — 같은 id 다시 시작 무시, 다른 id는 따로 진행, 끝내면 다시 시작 가능(진행 중이 아닌 id 끝내기도 안전).
- **실행**: `gradle -p android testDebugUnitTest --tests '*Phase114*'`
- 테스트 메서드 이름은 3.31절과 같은 이유로 영문 이름을 씁니다.
- 화면(결과 콜백으로 창 닫기·창 안 문구·회전 유지·확인 창·스위치 행 `toggleable`·견본 라디오 역할)은 위 규칙을 부르기만 하며, 실기기 확인은 하지 않았습니다.

### 3.38 오늘 메뉴 빈 결과·선택 품목 재시도·실패 문구·가구 전환 진행·링크 테스트 (Phase 115, `server/tests`·`src/test`)

- **서버(3개 신규)**:
  - `ai_menu_agent.rs` `fast_pipeline_empty_menus_raise_no_menu_found_and_record_usage`: 고속 파이프라인이 메뉴 0개를 내면 `NO_MENU_FOUND`(`422`, `quota_consumed=false`), LLM 호출 1회의 사용량은 그대로 기록.
  - `ai_menu_agent.rs` `validate_for_storage_rejects_empty_menus`: 저장 전 검사에서 메뉴 0개 → 일반 `NO_MENU_FOUND`, 냉장고 전용 `NO_FRIDGE_ONLY_MENU_FOUND`.
  - `ai_menu_api.rs` `no_menu_found_sync_422_and_async_failed_without_quota`: 빈 결과 stub으로 동기 `422`·이력 `FAILED`·같은 문구, 비동기 `201` 뒤 `FAILED`·`NO_MENU_FOUND`, 둘 다 `used_today` 0, 정상 stub으로 바꾸면 바로 `201`.
- **기존 테스트 수정(의도 유지)**: `ensure_fridge_only_menus_raises_422`의 일반 요청 통과 경우를 메뉴 1개로 바꾸고 0개면 `NO_MENU_FOUND`를 확인, `phase112_ai.rs` `resolved_region_is_truncated_to_120_chars`의 저장 전 재검증을 메뉴 1개로.
- **`Phase115PoliciesTest`(8개, 순수 JVM)**: 코드별 사용자 문구(9개 코드 모두 있음·환경 변수·제공자 이름 없음), 코드별 상태(`503`·`502`·`429`·`504`·`422`, 코드 없음 `502`, 모르는 코드 `null`)와 시간 초과 종류, 서버 문구는 `hint`(`서버 메시지: …`)에만, 정상 결과(`NO_MENU_FOUND`·일일 한도)는 `HTTP` 표시 없음·장애는 `HTTP 502: …`, `INVALID_SELECTED_ITEMS`·`EMPTY_FRIDGE_INVENTORY`만 품목 새로 받기, 0개 성공 판정·문구, 가구 전환 뒤 이어서 확인 조건, 안전한 http/https 주소만 링크(`javascript:`·`intent:`·호스트 없음·빈 값 제외).
- **실행**: 서버 `cargo test`(SQLite 342개)·`TEST_PG_URL=… cargo test`(PostgreSQL 342개), Android `gradle -p android testDebugUnitTest`(609개, 브랜치 기준 — 병합 후 622)·`assembleDebug`.
- 테스트 메서드 이름은 3.31절과 같은 이유로 영문 이름을 씁니다. 화면(펼친 제목·재료 이름 말줄임·링크 행)과 뷰모델 연결은 위 규칙을 부르기만 하며, 실기기 확인은 하지 않았습니다.

### 3.39 저장 진행 중 표시·결과, 수정 시트 사진 캐시 파일, AI 재료 이름 제어 문자 테스트 (Phase 116, `server/tests`·`src/test`)

- **서버(2개 신규)**:
  - `phase116.rs` `ai_missing_ingredient_names_with_control_characters_are_sanitized`: `POST .../add-to-shopping` 이름의 줄바꿈·탭·`\r\n`을 공백 하나로 바꿔 `201`(`대파`·`두부 (부침용)`·`애호박 1개`), 메모 줄바꿈 유지, 바꾼 이름이 이미 있으면 `skipped_names`, 제어 문자만 있는 이름·단위의 탭·직접 입력 `POST /shopping-items` 이름의 줄바꿈은 그대로 `422`.
  - `text::tests` `sanitize_generated_line_replaces_controls`: 제어 문자 → 공백·이어진 공백 한 칸, 제어 문자가 없으면 그대로(두 칸 공백 유지), 정규화 뒤 한 줄 검사 통과.
- **`Phase116SaveRequestTrackerTest`(6개, 순수 JVM)**: `SaveRequestTracker` — 같은 이름 진행 중이면 두 번째 시작 무시·다른 이름은 따로, 끝내면 결과(번호·문구) 기록·진행 중 해제, 다시 시작하면 이전 결과 지움(번호 증가), 같은 번호만 지우기, 취소(`abandon`)·이미 끝난 번호로 끝내기는 결과 없음. `SaveRequestUiState` — 진행 중 판정, 기다리는 창만 결과 반영. `SaveKeys` 이름이 대상마다 다름.
- **`Phase116EditSheetPhotoFilesTest`(4개, 순수 JVM·`TemporaryFolder`)**: `EditSheetPhotoFiles` — 500KB 사진도 64자 키만 저장·다시 읽으면 같은 바이트·같은 사진은 같은 키(파일 두 개), 파일을 지웠거나 키가 이상하면(`../` 등) 새 사진 빠짐·빈 사진은 쓰지 않음, 하루 지난 파일만 정리, 시트가 빠질 때 지울지(활동 살아 있음·사용자가 끝냄은 지움, 회전·시스템 종료는 남김).
- **기존 테스트 수정**: `Phase108PoliciesTest` 수정 시트 새 사진 — 저장 상태 상한이 없어져 400KB 넘는 사진도 저장 대상(빈 사진은 제외), 바이트 복원 함수 검사 제거(파일 읽기로 옮김).
- **실행**: 서버 `cargo test`(SQLite 344개)·`TEST_PG_URL=… cargo test`(PostgreSQL 344개), Android `gradle -p android testDebugUnitTest`(632개)·`assembleDebug`.
- 테스트 메서드 이름은 3.31절과 같은 이유로 영문 이름을 씁니다. 화면 연결(`SaveResultEffect`·저장 버튼 막기·사진 저장기·`DisposableEffect` 파일 지우기)은 위 규칙을 부르기만 하며, 실기기 회전·백그라운드 전환 확인은 하지 않았습니다.

### 3.40 묶음 진행 중 표시·소비량 반올림·오래된 묶음 동기화·날짜 범위·행 접근성 테스트 (Phase 117, `src/test`)

- **`Phase117PoliciesTest`(9개, 순수 JVM)**: `LotActionKeys` 이름(`"$itemId:$lotId"`·`lot-open:<lotId>`·`lot-edit:<lotId>`·`lot-discard:<lotId>`·`lot-add:<itemId>`). `ConsumeAmountPlan` — 남은 양 반올림(1.234→1.23), 0.004만 먹은 입력은 반올림하면 변화 없어 기록 불가, 해석할 수 없는 남은 양은 불가, 반올림해 0이 되면 다 먹음 문구, 보내기 전 반올림(음수는 0)·문구(`묶음을 다 먹었어요.`/`먹고 남은 양을 기록했습니다.`). `LotStaleErrors` — `404`·`409`, `422` 중 `INVALID_REMAINING_QUANTITY`·`INVALID_OPEN_QUANTITY`만 동기화. `LotTargetLookup` — id로 찾기·없으면 `null`. `LotRowA11y` — `묶음 작업 열기/닫기`·`접힘`/`펼침, 처리 중`. `ItemLots.parseDate` — 1900-01-01·9999-12-31 경계 허용, 1899-12-31·0001-01-01·+10000-01-01 거절, 범위 밖 문구와 형식 오류 문구 구분(`buildAddLotInput` 포함).
- **`Phase117InFlightKeysTest`(3개, 순수 JVM)**: `InFlightKeys` — 같은 묶음 반복 요청 무시, 다른 묶음·다른 품목은 따로, 끝나면 다시 시작 가능.
- **실행**: Android `gradle -p android testDebugUnitTest`(644개)·`assembleDebug`.
- 테스트 메서드 이름은 3.31절과 같은 이유로 영문 이름을 씁니다. 화면 연결(묶음 버튼 막기·`SaveResultEffect`·`rememberSaveable`·행 semantics)과 저장소 `refreshItemsIfStale`·오류 본문 비소비 읽기는 위 규칙을 부르기만 하며, 실기기 회전·읽기 화면 확인은 하지 않았습니다.

### 3.41 소비 0 기록 방지·수량 줄이기 묶음 기록·일부 개봉 처음 수량·합치기 오류 위치 테스트 (Phase 118, `server/tests`)

- **서버(3개 신규, `item_lots.rs`)**:
  - `patch_lowering_quantity_records_deducted_lots`: 묶음 2개(2·3) 품목을 PATCH `quantity: "1.5"`로 줄이면 `UPDATED` 상세 `lots`가 FIFO 순 `[{lot_id, consumed 2, remaining 0}, {lot_id, consumed 1.5, remaining 1.5}]`, 수량 증가·묶음 1개 품목 감소에는 `lots` 없음.
  - `partial_open_split_reduces_original_initial_quantity`: 5장 중 2장 개봉 → 원래 3/3·새 2/2, 일부 먹은 묶음(처음 5·남은 4)에서 1.5 개봉 → 원래 남은 2.5·처음 3.5, 처음 수량이 남은 양보다 작아지지 않음(2/2에서 1 개봉 → 1/1).
  - `merge_overflow_reports_request_item_location`: 장보기 입고 두 번째 항목 합치기로 합계 상한을 넘으면 `422` loc `["body","items",1,"quantity"]`(전체 롤백), 묶음 추가 라우트는 loc `["body","quantity"]`.
- **기존 테스트 보강**: `finished_items_expiry_none_and_quantity_rounding` — 남은 수량 `"1.004"`(1.00 품목)를 품목 소비·묶음 소비로 보내면 `200`·`ACTIVE`·메모(`note` 무시)·`updated_at` 그대로, 그 품목의 `CONSUMED` 활동 0건.
- **실행**: `cargo test`(SQLite 347개)·`TEST_PG_URL=… cargo test`(PostgreSQL 347개).

### 3.42 동기 AI 오류 원문 제거·AI 작업 요청 id·워커 로그 설정·로그 정리 테스트 (Phase 119, `server/tests`·`legacy/fastapi-server/tests`)

- **서버(8개 신규)**:
  - `ai_menu_api.rs` `sync_failure_response_omits_provider_error_text`: 동기 추천이 `502 AI_AUTH_ERROR`로 실패하면 `details`에 `hint`·`error_type`·`model`이 없고 `stage`는 남으며, 응답 본문에 공급자 원문(`secret-detail-xyz`·가려진 키 끝 `abcd`)이 없음. 작업은 `FAILED`.
  - `ai_py_worker.rs` `ai_job_runs_inside_request_id_scope`: `X-Request-ID: req-p119-sync`(동기)·`req-p119-async`(비동기) 요청에서 가짜 워커가 본 `current_request_id()`가 각각 같은 값(`tokio::spawn` 너머 전달).
  - `ai_py_worker.rs` `http_worker_forwards_request_id_header`: `REQUEST_ID` 범위 안의 HTTP 워커 호출은 `x-request-id`를 싣고, 범위 밖이면 싣지 않음.
  - `ai_py_worker.rs` `fallback_reason_includes_scrubbed_stage_and_hint`: 워커 `500` 대체 사유에 `stage=supervisor`·`hint=…`가 붙고 `AIza…` 키는 가려지며 500자 이하.
  - `phase119.rs` `scrub_masks_gemini_and_masked_openai_keys`·`scrub_truncates_to_max_len`: `AIza…`·`sk-proj-****abcd`·예전 형식(`sk-…`·`Bearer …`)을 `[REDACTED]`로, 일반 문장은 그대로, 500자 제한.
  - `phase119.rs` `openai_status_error_truncates_non_json_body`: JSON이 아닌 긴 본문은 메시지 500자(`...`로 끝남), 짧은 JSON 오류 메시지는 그대로.
  - `phase119.rs` `panic_message_extracts_str_and_string_payloads`: `&str`·`String` 패닉 내용 추출, 그 밖은 `unknown panic`.
- **워커(2개 신규, `test_ai_worker.py`)**: `test_request_id_header_is_included_in_failure_logs`(실패 로그에 `[request_id=req-p119-worker]`, 규칙에 안 맞는 값은 `[request_id=-]`·위조 줄 없음), `test_worker_module_configures_logging`(새 프로세스에서 `app.worker`를 불러오면 루트 로거에 처리기가 있고 `LOG_LEVEL=debug`가 적용됨).
- **실행**: `cargo test`(SQLite 355개)·`TEST_PG_URL=… cargo test`(PostgreSQL 355개), 워커 `uv run ruff check .`·`AI_MENU_MODE=stub uv run pytest -q tests/test_*worker*.py`(60개).

### 3.43 사진 캐시·크기 맞춤 디코딩·DNS 대체 순서·다시 연결 동기화·APK 진행 갱신 테스트 (Phase 120, `src/test`)

- **`Phase120ImageCacheTest`(5개, 순수 JVM)**: `ImageSampleSize.compute` — 가로·세로가 모두 목표 이상으로 남는 가장 큰 2의 거듭제곱(1024×768→48px 16, 4000×3000→1080×500 2, 400→100 4·399→100 2), 원본이 작거나 크기를 모르면 1. `cacheKey`에 표시 크기 포함. `FailedUrlRegistry` — 실패 주소 5분 동안 다시 요청 안 함·5분 지나면 잊고 다시 시도, `clear`로 모두 잊음.
- **`Phase120ResilientDnsTest`(8개, 순수 JVM·가짜 저장소·실행기)**: `ResilientDnsResolver` — 시스템 DNS 성공은 IP 묶음이 바뀔 때만 저장, 실패 시 기억한 주소를 DoH 없이 바로 돌려주고 DoH 갱신은 백그라운드 한 번(대기 중 중복 없음, 갱신 결과 저장), 백그라운드 갱신은 호스트별 1분에 한 번·실패해도 이전 주소 유지, 24시간 지난 캐시는 쓰지 않고 DoH, 캐시가 없으면 DoH 두 곳 동시 조회(빠른 쪽 결과로 2초 안에 끝남), 모두 실패면 `UnknownHostException`, 아무도 답하지 않으면 대기 상한에서 끝남. `DnsPersistPolicy` — 처음·묶음 변경(순서 무시)·저장 시각이 TTL 절반보다 오래됐을 때만 씀.
- **`Phase120ReconnectSyncGateTest`(3개, 순수 JVM)**: `ReconnectSyncGate` — 보이는 중이면 바로 실행, 보이지 않는 동안 다시 연결되면 다음 시작 때 한 번만, 첫 시작 전 다시 연결도 미룸.
- **`Phase120DownloadProgressThrottleTest`(4개, 순수 JVM)**: `DownloadProgressThrottle` — 첫 호출은 내보내고 200ms 안의 16KB 버퍼는 버림, 256KB와 200ms를 함께 채워야 내보냄, 느린 내려받기도 1초마다, 10MB/s 1초 동안 5번.
- **실행**: Android `gradle -p android testDebugUnitTest`(664개)·`assembleDebug`.
- 테스트 메서드 이름은 3.31절과 같은 이유로 영문 이름을 씁니다. 사진 받기(`enqueue` 취소·HTTP 디스크 캐시·`BitmapFactory` 디코딩)·`collectAsStateWithLifecycle`·`Dispatchers.Default` 변환은 위 규칙을 부르기만 하며, 실기기 스크롤·백그라운드 전환 확인은 하지 않았습니다.

### 3.44 초대 코드 민감 클립·외부 링크 https·영상 화면 이동 범위·인증 화면 캡처·잠금 화면 알림 테스트 (Phase 121, `src/test`)

- **`Phase121PoliciesTest`(5개, 순수 JVM)**: `toSafeExternalHttpsUrl` — `http`(대소문자 무관)는 `https`로 올리고 앞뒤 공백 제거, `https`는 그대로, `javascript`·`intent`·`file`·`ftp`·호스트 없음·`null`은 `null`. `Phase121PlayerNavigation` — 페이지 이동은 `https`의 `youtube-nocookie.com`·`youtube.com`·하위 도메인만(`http`·`accounts.google.com`·`i.ytimg.com`·`youtube.com.evil.com`·`notyoutube.com` 거절), 메인 프레임의 그 밖의 링크는 누른 경우에만 외부 열기(`http`는 `https`로), 누르지 않은 이동·`intent:`는 막음, 하위 프레임·리소스는 기존 넓은 허용 목록(`googlevideo.com` 허용, `evil.com`·`http` 거절, `data:`는 기본 처리). `SensitiveClipPolicy` 키 값·API 33 경계, `Phase121SecureAuthWindow`(로그아웃 상태만), 공개 알림 문구 `유통기한 임박 품목 N개`(음수는 0).
- **`Phase121AndroidTest`(2개, Robolectric SDK 34)**: `copySensitiveText`가 넣은 클립의 텍스트와 설명 extras의 `android.content.extra.IS_SENSITIVE = true`, 유통기한 요약 알림이 `VISIBILITY_PRIVATE`이고 공개 버전 본문이 `유통기한 임박 품목 2개`이며 품목 이름이 없음.
- **기존 테스트 갱신**: `AuthNetworkTest`(`ftp` 거절 추가)·`Phase115PoliciesTest`(`http` 링크 기대값을 `https`로), `Phase100ExpiryWorkerTest`(`showExpirySummary`의 `itemCount` 인자).
- **실행**: Android `gradle -p android testDebugUnitTest`(671개)·`assembleDebug`.
- 테스트 메서드 이름은 3.31절과 같은 이유로 영문 이름을 씁니다. `FLAG_SECURE` 켜고 끄기·WebView 이동 콜백·R8 `Log` 제거 규칙은 위 규칙을 부르기만 하며 실기기·릴리스 빌드에서 확인합니다.

### 3.45 회전 시 수정 시트 새 사진 보존·https 올림 포트 (Phase 123, `src/test`)

- **`Phase116EditSheetPhotoFilesTest`(보강)**: Android 10+ 회전(정리 시점 `isDestroyed` 거짓·구성 변경 참)이면 지우지 않음.
- **`Phase123UrlPortTest`(1개, 순수 JVM)**: `http://host:80` → `https://host`, 다른 포트·https 443은 그대로.
- 서버 중복 키 기록 수준 변경(warn)은 응답 동작이 같아 기존 테스트로 확인.

### 3.46 다이소 호출 상한·실행당 호출 수·기본 마감·실패 로그·연결 끊김·운영 stub 경고 테스트 (Phase 124, `legacy/fastapi-server/tests`·`server/src`)

> (Phase 262·264 에서 제거) 다이소 클라이언트(`daiso_mcp_client.py`)와 그 상한·마감 테스트는 지웠습니다. 나머지(호출 수 상한·기본 마감·실패 로그·연결 끊김·stub 경고)는 그대로입니다.

- **워커(9개 신규, `test_ai_worker.py`)**:
  - 다이소 클라이언트(`httpx.MockTransport` + 조각 단위 스트리밍 본문): 1.6MB 응답은 256KB를 넘는 순간 멈추고 대체 결과(`fallback: true`, `exceeded`)·전체를 읽지 않음, 조금씩 보내는 응답은 전체 시간(0.3초)에서 멈춤(1.5초 안), 워커 마감 남은 2초면 설정값 5초 대신 0.5초에서 멈춤, 작은 응답은 정상 해석.
  - 실행당 LLM 호출 수: 콜백이 20번까지 허용하고 21번째 시작에서 `LlmCallLimitExceeded` → `AI_RECURSION_LIMIT`, 워커 요청에서 상한 0이면 실제 OpenAI 요청 없이 `502 AI_RECURSION_LIMIT`·`details.model`이 실제 버킷 모델(`OPENAI_BULK_MODEL`)·사용량 유지.
  - 기본 마감: `default_deadline_seconds() == 2 × AI_MENU_TIMEOUT_SECONDS`, 마감 없는 요청도 그 시간이 지나면 `504 AI_TIMEOUT`.
  - 실패 로그: INFO에서는 예외 종류·가린 요약(`[REDACTED]`, 키 원문 없음)만·`exc_info` 없음, DEBUG에서만 추적.
  - 연결 끊김: ASGI로 본문 일부 뒤 `http.disconnect`를 보내면 `499`·ERROR 로그 없음·파이프라인 미실행, 이어서 같은 앱(동시 실행 1개)의 정상 요청이 `200`(슬롯 해제).
- **기존 테스트 갱신**: `test_without_deadline_keeps_previous_llm_limits` → `test_without_deadline_uses_default_deadline`(호출당 제한은 설정값 그대로, 재시도 0회), `tests/ai/test_menu_agent_unit.py`의 다이소 JSON·SSE 해석 테스트를 `httpx.Client.post` 바꿔치기 대신 `MockTransport`로.
- **서버(1개 신규, `config.rs` 단위)**: `production_warns_when_ai_menu_mode_is_stub` — 운영에서 `AI_MENU_MODE= Stub `이면 경고 1개(기동은 허용), 로컬 stub은 경고 없음.
- **실행**: 워커 `uv run ruff check .`·`AI_MENU_MODE=stub uv run pytest -q tests/test_*worker*.py`(69개), `cargo test`(SQLite 356개)·`TEST_PG_URL=… cargo test`(PostgreSQL 356개). 워커 이미지(`Dockerfile.worker`)는 이 환경에 docker가 없어 빌드하지 않음.

### 3.47 장소 개수·깊이, 품목·묶음·카테고리·초대 코드 상한, 끝난 품목 목록 상한 테스트 (Phase 128, `server/tests`·`server/src`)

상한 직전까지는 DB에 직접 넣고(API로 품목 2000개를 만들면 느림) 마지막 몇 건만 API로 확인합니다. 상한 값은 설정이 아니라 코드 상수(`MAX_LOCATIONS_PER_HOUSEHOLD` 등, Phase 91과 같은 방식)이며 테스트도 같은 상수를 씁니다.

- **통합(10개, `tests/phase128_limits.rs`)**:
  - `location_count_limit`: 200번째 장소 `201`, 201번째 `409 LOCATION_LIMIT_REACHED`(문구에 200), 개수 그대로·목록 `200`.
  - `location_depth_limit_on_create`: 1~5단계 생성(`depth` 0~4), 5단계 아래 생성 `409 LOCATION_DEPTH_LIMIT`.
  - `location_depth_limit_on_move`: 높이 2 하위 트리를 4단계 아래로 옮기면 `409`, 3단계 아래는 `200`, 이름만 수정은 `200`, 삭제 `move`로 하위 장소(높이 2)를 4단계 장소 아래로 붙이면 `409`, 최상위로 옮기기는 `200`.
  - `legacy_deep_locations_still_work`: 직접 넣은 8단계 사슬 — 트리·평면 목록 `200`(`depth` 7·전체 경로), 깊은 장소 이름 수정 `200`, 그 아래 생성 `409`, 얕아지는 이동 `200`, 다시 깊어지는 이동 `409`.
  - `active_item_limit`: ACTIVE 1999개 + 다 먹은 품목 1개에서 등록 1건 `201`, 다음 등록 `409 ITEM_LIMIT_REACHED`(문구에 2000), 다 먹은 품목 묶음 추가(되살리기) `409`, ACTIVE 품목 묶음 추가 `201`, `냉장고에 넣기` 새 품목·다 먹은 품목 합치기 `409`(장보기 항목 유지), ACTIVE 품목 합치기 `201`, 하나 소비 뒤 새 품목 입고 `201`.
  - `active_lot_limit`: 묶음 50개 품목에 묶음 추가·장보기 합치기·일부 개봉 `409 LOT_LIMIT_REACHED`, 전부 개봉 `200`, 묶음 하나 폐기 뒤 합치기 `201`(ACTIVE 묶음 50개).
  - `finished_item_list_is_capped`: `CONSUMED` 510개 중 끝난 시각 최근 500개만, `DISCARDED` 0개, ACTIVE 520개는 전부.
  - `category_limit`: 기본 포함 99개에서 추가 `201`, 다음 `409 CATEGORY_LIMIT_REACHED`.
  - `invite_codes_keep_latest_active`: 만료·다 쓴 코드 각 1개 + 새 코드 12개 → 가장 오래된 활성 2개만 지워지고 만료·다 쓴 코드는 그대로, 지워진 코드로 참여 `404 INVALID_INVITE_CODE`, 남은 코드로 참여 `200`.
  - `concurrent_creates_respect_limits`(`multi_thread`): 상한 1개 전에서 품목 등록 3건·장소 생성 3건을 동시에 보내면 각각 1건만 성공(PostgreSQL에서 `Items`·`Locations` 가구 잠금 확인).
- **단위(4개, `services::locations::tests`)**: `iterative_matches_recursive`(무작위 300회 — 순환·자기 참조·없는 상위 포함 — 반복문 경로·트리가 이전 재귀 구현과 같음), `deep_chain_does_not_overflow`(3000단계 사슬), `move_depth_rule`, `move_depth_legacy_not_deeper`.
- **실행**: `cargo fmt --check`, `cargo clippy --all-targets -- -D warnings`, `cargo test`(SQLite 370개)·`TEST_PG_URL=… cargo test`(PostgreSQL 370개).

### 3.48 사진 업로드 할당량·미사용 키 나눠 정리·보존 기간 정리·동시 요청 상한·상태 확인 캐시·리프레시 토큰 상한 테스트 (Phase 129, `server/tests`)

- **통합 9개(`phase129_abuse.rs`)**:
  - `photo_upload_url_is_rate_limited_per_ip`: 발급 IP당 분당 상한 2로 두면 세 번째가 `429 RATE_LIMITED`.
  - `pending_upload_keys_are_capped_per_household`: 기본 상한(키 20개)에서 10번 발급 뒤 11번째 `409 MEDIA_UPLOAD_LIMIT_REACHED`(행 20개 그대로), 다른 가구는 영향 없음, 만료된 키는 세지 않아 다시 발급.
  - `claimed_keys_do_not_count_as_pending_and_stored_photos_are_capped`: 미사용 상한 4·사진 상한 2에서 사진 품목 2개를 만들면(품목에 쓰인 키는 미사용으로 세지 않음) 다음 발급 `409 MEDIA_QUOTA_EXCEEDED`(문구에 `2장`), 사진을 지우면 다시 발급.
  - `unclaimed_upload_cleanup_runs_in_batches`: 만료·유예 지난 미사용 키 1007개(500개 묶음 3번)를 모두 지우고 유예 안의 키 1개는 남김.
  - `old_activity_logs_and_done_feedback_are_deleted_in_batches`: 400일 지난 활동 기록 1003개만 지우고 최근 5개 유지, 의견은 오래된 `DONE` 2개만 지우고 최근 `DONE`·오래된 `OPEN`·`IN_PROGRESS`는 유지, 보존 일수 0 이하면 아무것도 지우지 않음, 활동 목록 `200`, 주기 작업(`run_cleanup_once`)도 설정 값으로 돎.
  - `concurrency_limit_sheds_with_server_busy_but_health_stays_open`: 상한 2의 허가를 모두 잡아 두면 API는 `503 SERVER_BUSY`(표준 오류 본문·`X-Request-ID`), `/health`는 `200 healthy`, 허가를 놓으면 정상.
  - `concurrency_limit_zero_disables_it`: 상한 0이면 계층을 붙이지 않음.
  - `health_db_check_is_cached`: 캐시 안 5번 요청에 확인 1번, 앱에서 한 번 확인한 뒤 DB 연결을 닫아도 캐시 시간 동안 같은 `healthy` 응답.
  - `live_refresh_tokens_are_capped_without_mass_revocation_on_old_device`: 유예 0초에서 체험 로그인 22번 → 살아 있는 토큰 20개, 상한으로 폐기된 가장 오래된 토큰 갱신은 `401`이고 다른 토큰은 20개 그대로, 최신 토큰 회전은 `200`(개수 유지), 회전으로 폐기된 토큰 재사용은 지금처럼 전체 폐기.
- **실행**: `cargo fmt --check`, `cargo clippy --all-targets -- -D warnings`, `cargo test`(SQLite 365개)·`TEST_PG_URL=… cargo test`(PostgreSQL 16, 365개).

### 3.49 큰 글꼴 목록 배치 기준·하단 탭 알림 점 상태 설명·입력란 이름 테스트 (Phase 130, `src/test`)

- **`Phase130PoliciesTest`(4개, 순수 JVM)**: `LargeFontRowLayout.useStackedRow` — 글꼴 배율 1.0·1.15·1.29는 한 줄, 1.3·1.5·2.0은 배지·칩 다음 줄, `NaN`은 한 줄, 칩 최대 1줄. `BottomNavDotState` — 장보기 점이 있으면 `새 항목 있음`, 전체 탭 점이 있으면 `임박 품목 있음`, 점이 없으면 `null`. `InputFieldLabels` 이름이 비지 않고 서로 다름, 최소 누름 영역 48dp·탭 글자 1줄·누름 안내 문구.
- **실행**: Android `gradle -p android testDebugUnitTest`(676개)·`assembleDebug`.
- 테스트 메서드 이름은 3.31절과 같은 이유로 영문 이름을 씁니다. 최소 높이·`SystemBarStyle`·`heading`·`toggleable`/`selectable`·`Surface(selected)`·`stateDescription`은 화면 코드에서 위 규칙을 부르거나 Compose 기본 의미를 쓰며, 큰 글꼴(1.3·1.5·2.0배) 화면 테스트는 Compose UI 테스트 의존성이 필요해 보류(실기기 확인).

### 3.50 등록 뒤 냉장고 이동·장소 탭 `전체` 스크롤·AI 공유 사진 한 번 찍기 테스트 (Phase 131, `src/test`)

- **`Phase131PoliciesTest`(10개, 순수 JVM)**: `AfterRegisterNavigation` — 대기열 0개면 이동, 남아 있으면 머묾, 요청 번호 올리기, `등록` 탭일 때만 적용. 초안 `onSubmitSucceeded`가 다음 품목을 채웠는지 돌려줌. `AiQueuePhotoReuse` — 첫 품목은 AI 공유 사진(압축 중 포함)이면 유지·그 밖은 지움, 대기열 품목은 체크가 켜져 있고 기억한 사진이 있을 때만 다시 붙임, 체크 표시 조건. 초안 흐름 — AI 공유 사진은 붙여 넣어 채워도 유지(가져온 직후 `고친 내용 없음`)·다음 품목에 같은 사진·체크를 끄면 지움, 직접 고른 사진은 지금처럼 지움, 압축 중 붙여 넣어도 결과가 들어옴, 사본 파일은 다시 찍을 때·대기열 끝·`초기화`에 해제(공유 요청은 한 번만 소비). `AiShareCopyScaling` — JPEG·4MB 이하만 그대로 복사, 크기 모름·JPEG 아님은 다시 인코딩, 긴 변 2560px 축소. `ZoneTabScroll.shouldRevealAll`. `AiShareFiles` — 하루 지난 사본만 정리, 사본 폴더 밖 경로는 지우지 않음.
- **`Phase131ShareIntentTest`(1개, Robolectric)**: 공유 Intent가 선택 창(`ACTION_CHOOSER`)으로 감싼 `ACTION_SEND`이고 `image/jpeg`·`EXTRA_STREAM`(사진 주소)·`EXTRA_TEXT`(프롬프트)·`ClipData`·읽기 권한 플래그를 가짐.
- **실행**: Android `gradle -p android testDebugUnitTest`(687개)·`assembleDebug`.
- 테스트 메서드 이름은 3.31절과 같은 이유로 영문 이름을 씁니다. 카메라·앨범·공유 시트 실행과 탭 이동 화면 동작은 실기기 확인(Compose UI 테스트 의존성 없음).

### 3.51 수정 시트·상세 시트 `유통기한 다른 병 추가` 테스트 (Phase 132, `src/test`)

- **`Phase132PoliciesTest`(8개, 순수 JVM)**: `AddLotEntryPolicy` — `ACTIVE` 품목이면 보이고 눌림, 소비·폐기 품목·콜백 없음은 숨김, 서버 상한 50개에서 끄고 `묶음은 최대 50개까지예요`(등록 상한 20개에서는 켜짐), 같은 품목 추가 진행 중이면 끔. `LotAddRebase` — 품목이 새로 받은 값으로 바뀌기 전에는 맞추지 않음, 비교 기준의 수량·기한만 새 값으로 바꾸고(이름 등 유지) 바뀐 입력이 없으면 수량·기한을 보내지 않음, 기다리는 중·묶음 2개 이상이면 옛 입력 수량·기한을 보내지 않음(`buildItemUpdateRequest`). `EditSheetLotHint` — 합계·대표 기한 문구(기한 없으면 합계만), 묶음별 관리 안내.
- **실행**: Android `gradle -p android testDebugUnitTest`(695개)·`assembleDebug`.
- 테스트 메서드 이름은 3.31절과 같은 이유로 영문 이름을 씁니다. 창 열기·닫기와 시트 갱신 화면 동작은 실기기 확인(Compose UI 테스트 의존성 없음).

### 3.52 지난 날짜 기한 방지 테스트 (Phase 133, `src/test`)

- **`Phase133PoliciesTest`(5개, 순수 JVM)**: `PastExpiryDates` — 어제·2024년은 지난 날짜, 오늘·미래·빈 값·해석 불가는 아님, UTC 2026-12-14 15:30이 KST 2026-12-15(`kstDate`)로 판단, 가장 이른 지난 날짜. `AiImportPastExpiry.apply` — 지난 날짜만 `NONE`·날짜 비움·날짜와 유형 보류, 오늘·미래·`NONE`은 그대로, 안내 표시 조건·문구. 초안 흐름 — 첫 품목 보류(가져온 직후 `고친 내용 없음`), `이 날짜 그대로 쓰기`로 유형·날짜 적용, 대기열 다음 품목(미래)은 그대로·그다음 지난 날짜는 다시 보류, 유형을 직접 고르면 안내 숨김, `초기화`에 비움. Phase 94 저장 상태 JSON 왕복과 예전 형태 읽기. `SubmitPastDateConfirm.decide` — 미래·오늘은 바로 보냄, 추가 묶음 행 포함 가장 이른 지난 날짜로 확인, `NONE`·이미 확인함은 바로 보냄, 창 문구.
- **`AiItemImportTest`**: 프롬프트에 제조일자 구분·`제조일로부터 N개월까지`·memo `제조일 YYYY-MM-DD` 규칙이 들어 있는지 추가 확인.
- **실행**: Android `gradle -p android testDebugUnitTest`(692개)·`assembleDebug`.
- 테스트 메서드 이름은 3.31절과 같은 이유로 영문 이름을 씁니다. 확인 창·안내 줄 화면 동작은 실기기 확인(Compose UI 테스트 의존성 없음).

### 3.53 묶음 창·수정 시트 지난 날짜 확인 테스트 (Phase 134, `src/test`)

- **`Phase134PoliciesTest`(4개, 순수 JVM)**: `PastDateChange.needsConfirm` — 묶음 추가(원래 날짜 없음)의 지난 날짜, 미래→지난 날짜, 지난 날짜→다른 지난 날짜, 앞뒤 공백은 확인. 원래부터 지난 날짜를 바꾸지 않음(공백만 다름 포함)은 묻지 않음. 오늘·미래·빈 값·해석 불가·유형 `NONE`은 묻지 않음. `SavePastDateConfirm` — 제목·`날짜 고치기`(Phase 133과 같음)·`그대로 저장`·문구 `유통기한 YYYY-MM-DD은(는) 오늘보다 이전이에요. 이대로 저장할까요?`.
- **실행**: Android `gradle -p android testDebugUnitTest`(704개)·`assembleDebug`.
- 테스트 메서드 이름은 3.31절과 같은 이유로 영문 이름을 씁니다. 확인 창 화면 동작(묶음 창·수정 시트 위에 뜨기, 회전 유지)은 실기기 확인(Compose UI 테스트 의존성 없음).

### 3.54 두 기기 동시 수정 테스트 (Phase 136, 서버 `tests/`·Android `src/test`)

- **서버 `phase136_concurrency.rs`(5개, SQLite·PostgreSQL)**: 다른 가족이 1개 소비한 뒤 `quantity_delta: -1`이 서버의 지금 수량에서 빼고 `UPDATED` 기록·소수 차이 반올림. 묶음 여러 개 — 다른 가족이 묶음을 추가한 뒤 `+1`은 그 최신 묶음에, `−1`은 FIFO 묶음에서 빼고 `UPDATED` 상세 `lots`(Phase 118 형식). `quantity`와 함께(`loc: ["body"]`)·0·`"0.004"`(`loc: ["body","quantity_delta"]`)는 `422`, 결과 0 이하는 `422 INVALID_QUANTITY_DELTA`이고 함께 온 이름도 안 바뀜. 다 먹은 품목에 수량·차이·기한·기한 지우기는 `409 ITEM_NOT_ACTIVE`(활동 늘지 않음), 이름·메모 수정은 `200`. 위치 설정 `partial: true` — 마트만·지역만(`null`은 그대로)·빈 값 지움·빈 부분 수정, `partial` 없는 구버전 요청은 빠진 칸을 지움.
- **서버 `item_lots.rs`**: 끝난(폐기) 품목 PATCH 수량을 반올림 저장하던 검사를 `409 ITEM_NOT_ACTIVE`로 바꾸고 반올림 저장은 사용 중 품목으로 확인.
- **`Phase136PoliciesTest`(12개, 순수 JVM)**: `LocationEditChanges` — 안 바뀌면 빈 본문, 이름만 바뀌면 부모·유형 안 보냄, 부모를 최상위·다른 장소로 바꾸면 `change_parent`와 `parent_id`, 유형·아이콘(기본으로 되돌리면 `""`, 대소문자만 다르면 안 보냄). `CategoryEditChanges` — 바뀐 이름·아이콘·색만, 빈 이름 안 보냄. `LocationSettingsChanges` — 바뀐 칸만 `partial: true`, 지운 칸은 `""`. `QuantityDeltaRequest` — `quantity_delta`만. `LotStaleErrors` — `422 INVALID_QUANTITY_DELTA`·`409 ITEM_NOT_ACTIVE`·`404` 다시 받기. `MinusConsumeAmount` — 보이던 수량(둘째 자리), 0이면 없음. `ConsumeResultKind` — `ACTIVE`만 남은 양 기록.
- **`Phase136RepositoryTest`(5개, Robolectric·MockWebServer)**: `updateQuantity`가 `{"quantity_delta":-1}`만 보내고 응답 수량 저장, `updateQuantity`·`moveItem`·`updateItem`이 `409 ITEM_NOT_ACTIVE`면 목록을 다시 받아 끝난 품목을 지우고 오류를 다시 던짐, `422 INVALID_QUANTITY_DELTA`도 다시 받기, `consumeItem(amount = 보이던 수량)` 본문·응답 상태 반환, 위치 설정은 바뀐 칸과 `partial`만.
- **실행**: 서버 `cargo test`(SQLite·`TEST_PG_URL` 각 384개), Android `gradle -p android testDebugUnitTest`(723개)·`assembleDebug`.
- 테스트 메서드 이름은 3.31절과 같은 이유로 영문 이름을 씁니다. 편집 창의 처음 값 유지(회전·목록 갱신 중)는 실기기 확인(Compose UI 테스트 의존성 없음).

### 3.55 생성 요청 중복 방지 키·AI 추천 진행 중 작업 재사용 테스트 (Phase 137, `server/tests`)

- **`phase137_idempotency.rs`(통합 10개)**: 같은 키로 품목 등록·묶음 추가·묶음 일부 개봉·장보기 추가·장소 추가를 두 번 보내면 한 번만 만들어지고 두 번째는 같은 상태·본문·`Content-Type` + `Idempotent-Replayed: true`(같은 키도 경로가 다르면 따로). 같은 키에 다른 본문·다른 가구 경로는 `422 IDEMPOTENCY_KEY_REUSED`, 다른 사용자는 같은 키를 따로 씀. 헤더 없음·토큰 없음(`401`)·대상 아닌 경로/메서드(잘못된 키도 무시)는 지금과 같음. 잘못된 키(공백·`.`·`/`·129자)는 `422`(`loc` `["header", "Idempotency-Key"]`), 128자는 통과. 첫 요청이 `422`·`404`면 저장하지 않고 고친 요청을 같은 키로 보내면 성공. 처리 중 행을 직접 넣으면 `409 IDEMPOTENCY_IN_PROGRESS`(본문이 다르면 `422`), 5분 넘은 처리 중 행은 다시 실행. 24시간 지난 키는 새 요청, 정리 함수는 보존 0이면 아무것도 안 하고 오래된 행만 500행씩 삭제, 주기 정리 작업(`run_cleanup_once`)에도 포함. 같은 키 동시 요청 4개는 품목 1개(나머지는 `201` 재생 또는 `409`). AI 추천 비동기 요청은 1분 전 `RUNNING` 작업을 그대로 돌려줌(`AI-Job-Reused: true`, 작업 수·`used_today` 1, 하루 한도 1이어도 `429` 아님), 다른 가구 작업은 재사용 안 함, 6분 지난 작업은 정리하고 새로 만듦, 동기 요청은 재사용하지 않음.
- **단위 2개(`server/src/idempotency.rs`)**: 키 형식 규칙, 요청 지문이 경로·본문을 모두 반영.
- **실행**: `cargo test`(SQLite)·`TEST_PG_URL=… cargo test`(PostgreSQL) 각 391개.

### 3.56 약한 네트워크 쓰기 테스트 (Phase 138, `src/test`)

- **`Phase138PoliciesTest`(11개, 순수 JVM)**: `IdempotencyKeyHolder` — 같은 내용은 같은 키·내용이 바뀌거나 비우면 새 키, `IDEMPOTENCY_KEY_REUSED`일 때만 키 버림. `SubmissionKeyStore` — 저장 이름별 키, 실패(처리 중)는 유지·성공하면 지움, 다른 가구의 같은 내용은 다른 키. 새 키가 서버 형식(`[A-Za-z0-9_-]` 1~128자)인지. `UploadedPhotoKeys`는 같은 사진 객체일 때만 재사용. `OfflineWriteGuard` 막기 문구·띠 표시 조건(저장된 목록 보기·로그아웃 상태 제외). `serverFailureMessage`(5xx·생성 504). `InFlightCounts`·`ItemActionKeys`(저장 이름과 겹치지 않음). `ConnectivityRetry`. `InventoryMoveRecovery`·`DeleteGonePolicy`. `MenuPostTimeoutRecovery.pickRunning`(2분 안·지금 가구·진행 중 중 가장 최근, 시간대 표기·시간대 없는 날짜). 메인 클라이언트 `callTimeout` 45초 상수.
- **`Phase138RepositoryTest`(7개, Robolectric·MockWebServer)**: 품목 등록 첫 요청이 응답 없이 시간 초과된 뒤 다시 시도하면 같은 `Idempotency-Key`를 보내고 품목은 하나만 저장, 내용이 바뀌면 새 키, 장보기·장소·묶음 추가·일부 개봉이 키를 보내고 키가 없으면 머리글을 빼는지, `409 IDEMPOTENCY_IN_PROGRESS` 문구, 프록시 `504`(HTML 본문)·`502`(빈 본문) 문구, 카테고리·장소 삭제 `404` 성공·목록 다시 받기, 그 밖의 삭제 오류는 그대로 던짐.
- **실행**: Android `gradle -p android testDebugUnitTest`(741개)·`assembleDebug`.
- 테스트 메서드 이름은 3.31절과 같은 이유로 영문 이름을 씁니다. 오프라인 띠·진행 중 버튼·`다시 시도` 스낵바와 `냉장고에 넣기`·AI 추천 이어 보기(뷰모델 흐름)는 실기기 확인(Compose UI·뷰모델 테스트 의존성 없음).

### 3.57 Phase 136~138 회귀 보완 테스트 (Phase 139, `src/test`)

- **`Phase139PoliciesTest`(14개, 순수 JVM)**: `ActionRetryPolicy` — 수량 차이·`amount` 소비(남은 양이 함께 와도)는 다시 시도 안전하지 않음, 남은 양·다 먹음 소비·폐기·삭제·이동은 안전, 소비 종류 판정, 목록 다시 받기 안내 문구. `SubmissionKeyTtl` 경계(10분·시계 뒤로 감). `IdempotencyKeyHolder` — 10분 안 같은 내용만 같은 키, 실패 시각 기록·다시 시도 시작 때 지움. `SubmissionKeyStore` — 창 닫기 `drop`, 저장 이름별 유효 시간, `dropSettled`(동기화 시작 전에 실패한 키만 버리고 진행 중·동기화 뒤 실패·다른 목록 키는 유지). `SubmissionScopes.forSaveKey`. `AlreadyMovedChunk.split`(사라진 항목만 옮김, 목록 못 받으면 0개)·부분 실패 문구. `IdempotentReplay` 머리글 판정. `PerCallTimeout.callFactory`가 `CallTimeoutTag`가 있는 요청만 120초.
- **`Phase139RepositoryTest`(5개, Robolectric·MockWebServer)**: 장보기 추가 응답이 `Idempotent-Replayed: true`면 응답 항목을 넣지 않고 목록을 다시 받음, 처음 응답은 목록 없이 바로 넣음, 품목 등록 재생 응답도 목록 다시 받기·목록을 못 받으면 응답을 넣음, 클라이언트 전체 시간 제한 1초에서 태그(5초) 업로드는 1.5초 지연에도 성공하고 태그 없는 요청은 시간 초과.
- **실행**: Android `gradle -p android testDebugUnitTest`(760개)·`assembleDebug`.
- 테스트 메서드 이름은 3.31절과 같은 이유로 영문 이름을 씁니다. 수량·`amount` 소비 실패 안내, 창 닫기 키 버리기, `냉장고에 넣기` 부분 실패 흐름(뷰모델)은 실기기 확인(Compose UI·뷰모델 테스트 의존성 없음).

### 3.58 앱 종료 뒤 복원 테스트 (Phase 140, `src/test`)

- **`Phase140PoliciesTest`(10개, 순수 JVM)**: 초안 저장 형태 왕복(`submitInFlight`·`submitIdempotencyKey`·`aiShareFilePath`·`hadPhoto`), 새 칸이 없는 예전 저장도 기본값으로 읽힘, 복원 때 등록 중이었으면 직전 등록 확인 안내(등록 중으로는 되살리지 않음), 사진이 있었으면 사진 빠짐 안내, AI 공유 사본은 파일이 있을 때만 다시 맡고 초기화 때 지움. `IdempotencyKeyHolder.snapshot`·`restore` — 10분 안 같은 내용은 같은 키·다른 내용은 새 키, 10분이 지났거나 형식이 틀리면 버림, 초안 왕복 뒤 같은 지문이면 같은 키. `ItemEditFieldsSaver` 왕복(빈 칸 `null` 포함). `RestoredSaveAwait`(기다리던 중인데 진행 중·결과가 모두 없을 때만 유실)·`SaveKeys.itemUpdate`.
- **실행**: Android `gradle -p android testDebugUnitTest`(770개)·`assembleDebug`.
- 테스트 메서드 이름은 3.31절과 같은 이유로 영문 이름을 씁니다. 수정 시트 저장 추적·회전 뒤 닫힘, 추가 창 직전 저장 안내, 작은 화면 상태 회전 유지는 실기기 확인(Compose UI 테스트 의존성 없음).

### 3.59 DB 쿼리·인덱스 테스트 (Phase 141, `server/tests`)

- **`phase141_indexes.rs`(통합 2개)**: 마이그레이션 `0018` 뒤 `ix_items_household_status_finished`·`ix_menu_recommendations_running`이 있음(SQLite `sqlite_master`, PostgreSQL `pg_indexes`)·부분 인덱스 정의에 `RUNNING` 조건이 들어 있음. 끝난 품목 목록(`ORDER BY COALESCE(finished_at, updated_at) DESC, id DESC LIMIT 500`)·월별 통계(같은 식 범위) 쿼리의 실행 계획이 새 인덱스를 쓰고 목록은 따로 정렬하지 않음(SQLite `EXPLAIN QUERY PLAN`, PostgreSQL `EXPLAIN` — 작은 테스트 표라 트랜잭션 안에서만 순차·비트맵 읽기를 꺼 인덱스 사용 가능 여부만 봄).
- **`media_uploads.rs` 정리 테스트 보강**: 기록은 미연결인데 품목이 `detail_image_key` 또는 `thumb_image_key`로만 가리키는 키는 남기고, 같은 발급 묶음의 가리키지 않는 키·만료된 미연결 키는 지움(`NOT EXISTS` 두 개로 바꾼 뒤에도 같은 결과).
- 기존 마이그레이션 테스트(리비전 이름 32자 이하, 빈 SQLite를 최신까지 적용·두 번째 실행은 아무것도 안 함)는 `0018`까지 포함해 통과.
- **실행**: `cargo test`(SQLite)·`TEST_PG_URL=… cargo test`(PostgreSQL) 각 398개.

### 3.60 AI 추천 알고리즘 테스트 (Phase 142, `server/src/ai/ingredient_match.rs`·`server/tests`)

- **`ingredient_match.rs` 단위(5개, 표 기반)**: 정규화(괄호·수량·수식어, `생강`은 그대로), 일치 점수 표 34행(같은 이름 100·동의어 95·낱말 85·상위⊃하위 80·끝 일치 70, 금지 쌍 `파/양파`·`파/파프리카`·`고추/고추장`·`고추/고춧가루`·`간장/된장`·`마늘/마늘종`·`배추/배추김치`, 한 글자 부분 일치 없음, 가공품 꼬리 `레몬즙`·`감자전분`, 하위→상위 불일치), 가장 좋은 품목 고르기(같은 점수면 앞 품목), LLM id 느슨한 확인(`소고기`↔`한우 불고기용` 받음, `고추`↔`고추장` 거절), 금지 쌍 대칭.
- **`phase142_ai_algorithm.rs`(10개 단위·2개 통합)**: 긴급도 점수 표(D-0~3·D-4~7·D-8~14·D-15+·기한 없음·개봉·냉동), 스냅숏 정렬(개봉 가산·냉동 감산·같은 점수 id 순)과 `urgent`·`opened` 참일 때만 실음, 기한 지난 품목 제외(고른 품목·D-0 유지)·안내 문구(3개 + `외 N개`), `prioritize_expiring=false` 종류 고르게, `used_expiring_items` 재계산(LLM 값 무시·중복 없음)·`expiring_used_count`·임박 점수 정렬(`false`면 LLM 순서), 고른 재료 정렬이 우선, `expiring_used_count` 저장 왕복·LLM 스키마에 없음, 부족 재료를 냉장고와 다시 맞춰 보유로 옮김(동의어 `파`→`대파`, `달걀`→`유정란 계란`, 이미 보유면 중복 안 함)·비용 합계 재계산(옮긴 것이 없으면 LLM 합계 유지), LLM `matched_item_id` 이름 확인(`고추`→고추장 id는 청양고추로), 냉장고 전용에서 `고추`↔`고추장`·냉장고에 없는 `파` 메뉴 제외·굴소스·통깨 기본 양념. 통합: 가짜 OpenAI `fast` 파이프라인으로 기한 지난 재료가 프롬프트에 없고 안내됨, 냉동·개봉 묶음 반영 긴급도순 프롬프트, LLM이 쓴 엉뚱한 `used_expiring_items` 덮어쓰기, 임박 재료 메뉴가 앞으로, 부족 재료 `대파`가 보유로 옮겨지고 합계 재계산·저장 상세 같음. stub 모드 기한 지난 안내·D-3 기준 `used_expiring_items`.
- **바뀐 기존 테스트**: `ai_menu_agent.rs` — 기본 양념 12 → 16종(굴소스·맛술·올리고당·깨), 기본 양념 예시 `굴소스` → `버터`(굴소스가 기본 양념이 되어 냉장고 전용 제외·일반 모드 부족 재료 예시로 쓸 수 없음), 프롬프트 행 키에 D-1 품목의 `urgent` 추가. `ai_menu_api.rs` — 만들 수 없는 stub 메뉴의 부족 재료 `굴소스` → `버터`(같은 이유). 품목 도우미에 새 필드(`opened_at`·`storage_type`·`opened`)는 `..Default::default()`.
- **실행**: `cargo test`(SQLite)·`TEST_PG_URL=… cargo test`(PostgreSQL) 각 415개.

### 3.61 화면 다듬기 테스트 (Phase 143, `src/test`)

> (Phase 262·264 에서 제거) `MissingShoppingMemo`는 `된장찌개용 · 200g`(메뉴 이름 + 필요량)만 확인합니다 — 가장 싼 구매처·가격 경우는 Phase 263에서 지웠습니다.

- **`Phase143PoliciesTest`(23개, 순수 JVM)**: `MenuReasonLine`(보유 재료 D-day 붙이기·이름만·`D-Day`·`만료`, 최대 3개 뒤 `+N`, 서버 `expiring_used_count`가 더 크면 그 수, 빈 목록·공백·중복 이름), `AvailableIngredientOrder`(임박·만료 먼저, 나머지 서버 순서), `MissingShoppingMemo`(메뉴 이름·필요량·가장 싼 구매처, 가격·필요량 없음, 500자 자르기), `ConsumedSnackbarText`(을/를), `ExpiringStrip`(0~3일·보관 중만, D-day·이름 순, `(+N)`, 고르기 창 처음 선택 중복 없음·최대 30개), `MenuConditionDefaults` 왕복·깨진 값 기본값, `MenuGenerateGate`(빈 냉장고 끔, 버튼 문구), `AiAnswerClipboard`(답 찾음 문구, 답 아님·빈 클립보드·공유 프롬프트 그대로면 펼치기, 기다리지 않으면 아무것도 안 함), 초안 `awaitingAiAnswer` 저장 왕복·채우기·초기화에서 해제, 수량 0 확인 창 문구.
- **실행**: Android `gradle -p android testDebugUnitTest`(793개)·`assembleDebug`.
- 테스트 메서드 이름은 3.31절과 같은 이유로 영문 이름을 씁니다. 조건 창 순서·고급 설정 접기, 카드 순서·영상 한 줄, 화면 복귀 때 클립보드 읽기(Android 10+ 포커스), `장보기 보기` 탭 이동은 실기기 확인(Compose UI 테스트 의존성 없음).

### 3.62 새 흐름 3가지 테스트 (Phase 144, `src/test`)

- **`Phase144PoliciesTest`(17개, 순수 JVM)**: `CookedMenuUsage`(맞춘 품목 id → 이름 순으로 찾기·사라진 id는 이름으로, 임박 먼저 D-day·이름 순, 기본 양념·`pantry_seasonings`·`SAUCE`·끝난 품목·못 찾은 재료 제외, 같은 품목 한 줄, 장소·수량 표시), 기본 `다 씀`/`일부 씀`(수량 − 1), `CookedUsageStepper`(1·0.5 단위, 0보다 크고 지금 수량보다 작게, 1개는 일부 씀 불가), 체크한 줄만 동작·`Remain.deltaFrom`(이미 남은 양 이하이면 보내지 않음), 고른 값 저장 문자열 왕복, 결과 문구(`재료 N개를 정리했어요`·`N개 중 M개를 정리하지 못했어요`), `FrequentItemRanking`(90일·횟수 → 최근 순·정규화 이름 묶기·최대 8개, 사용 중 품목 보충·중복 안 셈·시각 해석, 기록 90일·300개, 사라진 장소는 채우지 않음), 초안 `applyFrequentItem`(유통기한·메모 유지), `PurchasedMoveSheet`(같은 이름 지난번 장소·사라진 장소 건너뜀·없으면 기본, 품목별 장소·기한·합치기 요청, 기한 없는 품목 합치기는 기한 안 보냄, 지난 날짜 확인, 날짜 저장 왕복, 문구).
- **실행**: Android `gradle -p android testDebugUnitTest`(810개)·`assembleDebug`.
- 테스트 메서드 이름은 3.31절과 같은 이유로 영문 이름을 씁니다. 바텀시트 배치·날짜 고르기 창·칩 가로 스크롤·사용 처리 스낵바 `다시 시도`는 실기기 확인(Compose UI 테스트 의존성 없음).

### 3.63 AI 추천 알고리즘 2 테스트 (Phase 145, `server/src/ai/menu_history.rs`·`server/tests`)

- **`menu_history.rs` 단위(9개)**: 메뉴 이름 정규화·겹침(같음·한쪽 포함 2글자 이상, 한 글자 제외), 반복 회피 정렬(최근 추천 뒤로·3일 안 요리 더 뒤로·같은 등급 안 순서 유지·모두 겹치면 그대로·기록 없으면 그대로), 못 먹는 재료 합치기(가구 저장 먼저·대소문자 무시 중복·빈 값), 제외 매칭(상위→하위 품목 이름·끝 일치·양념, 금지 쌍 `파/양파`·`간장/된장`은 제외 안 함), 제외 안내 문구, 이유 줄 우선순위·형식(`D-1`·`D-Day`·`D+2`·` +N`·두 조각·40자 넘지 않음·해당 없음 `None`), 프롬프트 규칙 문구.
- **`menu_preferences.rs` 단위(1개)**: `avoid_ingredients` 정리·검증(공백·빈 값·중복, 필드 없음·문자열·숫자·51자·중복 뺀 뒤 21개 거절, 중복 뺀 뒤 20개 통과).
- **`phase145_ai_algorithm2.rs`(통합 9개)**: 못 먹는 재료 `GET`/`PUT`(빈 기본값·정리·다른 구성원 읽기/쓰기·`updated_by`·`422` `loc` 6가지·실패 시 값 유지·비우기·비구성원 `403`·토큰 없음 `401`), 가구 저장 `새우` + 요청 `파`로 메뉴 2개 제외·안내·저장 요청 조건은 원래 값·금지 쌍 `양파`는 제외 안 함·모두 빠지면 `422 NO_MENU_FOUND`(한도 미차감), 최근 추천 반복 회피(7일 안 성공만, 8일 전·실패 무시, 모두 겹치면 그대로, 요리했어요 뒤 더 뒤로), 서버 `reason_line`(임박 `D-1`·`D-Day`, 고른 재료, 냉장고 재료만, 다시 읽어도 같음), `fast` 프롬프트의 `최근 추천한 메뉴(피하기)`·`못 먹는 재료` 규칙·요청 조건 JSON 합친 `exclude_ingredients`, 요리했어요 기록(`201`→같은 날 다른 구성원 `200 already_recorded`·다른 메뉴 새 기록·없는 번호 `404 MENU_NOT_FOUND`·음수 `404`·문자 `422`·없는/다른 가구 추천 `404`·비구성원 `403`·`401`·실패 추천 `400 MENU_RECOMMENDATION_NOT_SUCCEEDED`), `Idempotency-Key` 같은 응답 재생, 180일 보존 정리(0이면 끔), 마이그레이션 `0019` 테이블·인덱스와 최신 리비전.
- **바뀐 기존 테스트**: `HouseholdInfo`에 `history` 필드가 생겨 `ai_menu_agent.rs`·`ai_py_worker.rs`·`phase112_ai.rs`의 구조체 값에 `..Default::default()` 추가(동작 변화 없음).
- **실행**: `cargo test`(SQLite)·`TEST_PG_URL=… cargo test`(PostgreSQL) 각 434개.

### 3.64 Phase 143·144 검토 수정 테스트 (Phase 147, `src/test`)

- **`Phase147PoliciesTest`(14개, 순수 JVM)**: `CookedUsageRetryPolicy`(다시 시도는 항상 동기화 먼저, 첫 시도는 앞선 시도가 연결 오류 뒤 동기화하지 못했을 때만, 연결 오류 + 동기화 실패일 때만 `동기화 안 됨` 표시, 동기화 뒤 최신 수량이면 보낼 차이 없음, 문구), `ExpiringNameResolver`·`MenuReasonLine`(냉장고 품목 이름 → 맞춰진 AI 재료 짧은 이름·D-day, 공백·대소문자 무시·가장 이른 D-day, 품목 D-day 없으면 맞춰진 재료 D-day, 맞춰진 재료 없으면 품목 이름, 냉장고에 없으면 AI 재료 이름으로), `ReasonInventoryItem.from`, `SessionGeneration`(세대가 바뀌면 쓰지 않음·현재 세대면 씀·쓰는 중에는 지우기가 기다림).
- **실행**: Android `gradle -p android testDebugUnitTest`(824개)·`assembleDebug`.
- 테스트 메서드 이름은 3.31절과 같은 이유로 영문 이름을 씁니다. 시트가 오프라인·처리 중에 닫히지 않는지, 동기화 실패 스낵바 `다시 시도`는 실기기 확인(Compose UI 테스트 의존성 없음).

### 3.65 LangGraph 워커 그래프·매칭 오판 수정 테스트 (Phase 146, 워커 `tests/test_phase146_worker_graph.py`·`server/src/ai/ingredient_match.rs`·`server/tests`)

> (Phase 262·264 에서 제거) 부족→보유 뒤 합계 기대값(가까운 마트·온라인 금액) 테스트는 가격 칸 제거와 함께 지웠습니다.

- **워커 `test_phase146_worker_graph.py`(88개, `AI_MENU_MODE=stub`, CI 워커 테스트 묶음 `test_*worker*.py`에 포함)**: 공유 매칭 표가 Rust 사본과 같음·기본 양념 16종, 매칭 오판 표(띄어쓴 가공품·끝 일치 양방향·맛 접두어·앞부분 허용 꼬리, Phase 142 금지 쌍) 35쌍 불일치·유지할 일치 19쌍 점수, 정규화·LLM 아이디 확인·금지 쌍 대칭, `avoid_hit`(`땅콩`↔`땅콩버터` 제외 유지, `파`↔`양파` 아님), 필요량 읽기·보유량 비교, 긴급도 점수 표 15개(Rust와 같은 값), `prioritize_inventory`(정렬·기한 지난 품목 분리·고른 품목 유지·안내·종류 고르게), `build_context`(`urgent`·`opened`, 못 먹는 재료 합치기, Rust와 같은 규칙 문구), `verify_candidates`(85점 이상만 보유로·필요량 초과 유지·합계 차감·0 하한·모두 옮기면 `null`, 잘못된 LLM 아이디, 가공품 미매칭), `policy_filter`(못 먹는 재료·냉장고 밖 재료·뺀 이유), 재생성 판정, `rerank`·`explain`(임박 재료 활용 점수·반복 뒤로·이유 줄·40자), 실제 LangGraph 컴파일 + 가짜 감독 에이전트(노드 7개, 재생성 1회와 피드백 문구, 최대 1회, 예산 없음·뺀 메뉴 없음이면 재생성 안 함, `route` 예약), 워커 요청 스키마(새 선택 필드·옛 요청·101개 거절), 워커 엔드포인트(기록 포함 요청 → 재생성·`reason_line`·`expiring_used_count`·안내, 기록 없는 옛 요청).
- **바뀐 워커 테스트**: `tests/ai/test_langgraph_pipeline.py`의 그래프 노드 이름 확인을 새 노드 7개로.
- **Rust 단위(`ingredient_match.rs` +5개)**: 코드 검토 오판 30쌍 불일치·유지 14쌍 점수, `avoid_hit`, `best_match_scored`, 표 크기, `ingredient_rules_files_are_identical`(`CARGO_MANIFEST_DIR` 기준 두 JSON 파일을 읽어 같은 값인지).
- **`phase146_langgraph_matching.rs`(통합 7개)**: 두 표 동일·기본 양념, 오판 표, 못 먹는 재료 포함 확인, 필요량 읽기, 부족→보유(70점 유지·필요량 초과 유지·95/100점 이동·합계 = LLM 합계 − 옮긴 재료 최저가), 합계 0 하한·모두 옮기면 `null`, 띄어쓴 가공품이 보유로 끌려오지 않음.
- **`ai_py_worker.rs`**: 요청 본문 키에 `recent_menus`·`recently_cooked`·`avoid_ingredients`, 재고 행에 `urgency_score`·`opened`·`storage_type`; 새 테스트 1개 — 가구 기록·저장 못 먹는 재료 + 요청 제외 재료를 합쳐 보내고(`request`는 원래 그대로), 워커가 보낸 `reason_line`·`expiring_used_count`는 Rust 가 다시 계산·못 먹는 재료 메뉴는 Rust 가 다시 뺌.
- **바뀐 기존 테스트**: `phase142_ai_algorithm.rs` 합계 기대값(옮긴 재료 최저가 차감: 가까운 마트 `9900`, 온라인 `7999`), `ai_menu_agent.rs` 기본 양념 반복을 `BASIC_PANTRY_STAPLES.iter()`로(표가 `LazyLock`).
- **실행**: 서버 `cargo test`(SQLite)·`TEST_PG_URL=… cargo test`(PostgreSQL) 각 447개. 워커 `ruff check .`, `AI_MENU_MODE=stub pytest tests/test_ai_worker.py tests/test_phase106_worker_env.py tests/ai/test_langgraph_pipeline.py tests/test_phase146_worker_graph.py`(70 + 5 + 88 = 163개).

### 3.66 LangGraph 결정 노드 비용 최적화 테스트 (Phase 148, 워커 `tests/test_phase148_worker_route.py`·`server/src/ai/worker.rs`·`server/tests/ai_py_worker.rs`)

> (Phase 262·264 에서 제거) 가격 조사(`price_lookup` 노드·`apply_price_results`·다이소/Gemini 가격 답 읽기·`PRICE_RESEARCH` 사용량·`price_research` 규칙 열) 테스트는 지웠습니다. 결정 규칙·결정 모델·등급 올리기 테스트는 그대로입니다.

- **워커 `test_phase148_worker_route.py`(39개, `AI_MENU_MODE=stub`, CI 워커 테스트 묶음 `test_*worker*.py`에 포함, LLM·Gemini·다이소는 모두 가짜)**:
  - 결정 규칙: `decide_route` 규칙 표 12행(마감 60초 미만·버킷 `LOW`/`EXHAUSTED`·냉장고만+적음·검색 0+적음 → `lite`, 검색 2회+120초 → `deep`, 그 밖 `standard`, `price_research`), 애매함(재고 3~7개)·허용 등급, `route_features`(상태 사전에서 남은 요청·검색, `EXHAUSTED`면 0).
  - 결정 모델(순수): 애매할 때만·`rules` 모드면 묻지 않음, 허용 밖 답·`None`·예외(시간 초과) → 규칙 + `(결정 모델 실패·규칙 사용)`, `deep` 불가면 모델이 `deep`을 골라도 규칙, 프롬프트 1200자 상한·답 읽기·`next_tier`·`TASK_DECISION`.
  - 가격 조사: 부족 재료 중복 제거·가격 있는 것 제외·8개 상한, `apply_price_results` 빈 칸만 채우고 합계 재계산, 다이소 결과(MCP `content[].text` JSON)·Gemini 답(`재료 | 판매처 | 가격 | URL`) 읽기, 출처 없으면 `skipped`.
  - 실제 LangGraph 컴파일(가짜 감독 에이전트·가짜 등급 생성): 노드에 `route_decision`·`price_lookup`, `lite` 프롬프트(검색 규칙 없음·가격 비워 두기), 가격 분기 탐(최종 메뉴 부족 재료만·중복 제거·합계)/건너뜀(`price_research` 없음·냉장고 재료만), 등급 올리기(`lite → standard` 1회, 두 번째도 부족하면 끝, 마감 부족이면 안 올림, `deep`은 그대로·뺀 메뉴가 있으면 `deep`으로 재생성).
  - 워커 엔드포인트: `lite`(합성 1회·제한 시간·재시도 0·결정론적 링크·감독 에이전트 안 만듦), 짧은 마감 → `lite`·`price_lookup=none`, `deep`(감독 에이전트에 다이소·가격 도구 없음, 다이소로 찾은 재료는 Gemini에 묻지 않고 나머지만 `PRICE_RESEARCH` 1회, 가격·합계 채움), `standard`(`RECIPE_RESEARCH` → `SYNTHESIS`), 올리기(`SYNTHESIS` 2회·`escalated_from`), 호출 상한 1이면 올리지 않음·0이면 `AI_RECURSION_LIMIT`, 결정 모델 Gemini(`flash-lite`·60토큰·8초·`responseSchema`·재료 이름 없음, `DECISION` 사용량)·`openai_bulk`(가짜 `ChatOpenAI`, `DECISION` 사용량·`max_tokens=60`·재시도 0), 실패 4종(이상한 답·말뿐인 답·`GeminiError`·시간 초과) → 규칙, strict 한도·남은 요청 5회 미만·짧은 마감이면 묻지 않음.
- **바뀐 워커 테스트**: `test_ai_worker.py`·`test_phase146_worker_graph.py`·`tests/ai/test_phase23_pipeline.py`는 감독 에이전트 경로를 보도록 `menu_graph.decide_route`를 `deep`으로 고정; 응답 키에 `route`, `deep` 감독 에이전트는 다이소·가격 도구 없음(`test_phase24_routing_pipeline.py`도), 다이소 마감 확인은 `price_lookup`의 다이소 클라이언트로.
- **Rust**: `worker.rs` 단위 +1(`route` 정리 — 대소문자·공백, 모르는 키·틀린 등급 버림, `decided_by`/`price_lookup` 기본값, `reason` 80자), `quota.rs` 단위 +1(`DECISION` 라우팅 `gemini_free → openai_bulk`), `ai_py_worker.rs` +4(`DECISION`·`PRICE_RESEARCH` 사용량 기록·`ctx.worker_route`, 옛 워커·검증 실패 폴백이면 `route` 없음, API 생성·단건·`/usage` 최근 실행 `usage_summary.route`와 `DECISION` 행, `fast` 결과에는 `route` 없음). `phase112_ai.rs`·`ai_py_worker.rs` 가짜 `WorkerSuccess`에 `route: None`.
- **실행**: 서버 `cargo test`(SQLite)·`TEST_PG_URL=… cargo test`(PostgreSQL) 각 453개. 워커 `ruff check .`, `AI_MENU_MODE=stub pytest tests/test_ai_worker.py tests/test_phase106_worker_env.py tests/ai/test_langgraph_pipeline.py tests/test_phase146_worker_graph.py tests/test_phase148_worker_route.py`(65 + 5 + 5 + 88 + 39 = 202개, CI 워커 묶음 197개).

### 3.67 Phase 145 앱 연결 테스트 (Phase 149, `src/test`)

- **`Phase149PoliciesTest`(23개, 순수 JVM)**: `AvoidIngredients`(앞뒤 공백·빈 값·대소문자 무시 중복 정리와 순서, 정리 뒤 20개 한도·`최대 20개까지 적을 수 있어요`, 50자·줄바꿈 검사, 추가 — 빈 입력·중복·너무 김·가득 참, 대소문자 무시 지우기, 예시 칩 숨김, `N / 20개`, 바뀜 확인·`저장` 켜짐 조건, 저장 문자열 왕복, `마지막 수정: 12월 18일` KST 날짜(자정 넘김·연말)·없거나 읽지 못하면 숨김), `AvoidIngredientsConditionLine`, `AvoidIngredientsState.savedFor`(다른 가구 값 숨김), `422` `avoid_ingredients` 검증 문구, `MenuReasonText`(서버 `reason_line` 우선·없거나 빈 값이면 Phase 143·147 줄), DTO `reason_line` 매핑, `CookedMenuIndex`(정렬된 목록을 넘겨도 서버 위치·같은 값 메뉴는 객체로 구분), `CookedMenuRecordRequest`(키 한 번), `CookedMenuRecordPolicy`(한 번만 다시, 404·400은 포기).
- **`Phase149RepositoryTest`(7개, Robolectric + MockWebServer, 3.56절과 같은 `127.0.0.1` 바인딩)**: 실제 `FridgeRepository`로 `GET /menu-preferences`(목록·`updated_at`, 저장 전 `null`), `PUT` 본문 `{"avoid_ingredients":[...]}`·서버 정리 목록 반환, `422` 검증 문구, `POST .../menus/{index}/cooked` `201`(본문 없음·`Idempotency-Key` 전송)·`200 already_recorded`(성공, 같은 키)·`404` 예외.
- **실행**: Android `gradle -p android testDebugUnitTest`(854개)·`assembleDebug`.
- 테스트 메서드 이름은 3.31절과 같은 이유로 영문 이름을 씁니다. 하위 화면 회전·프로세스 종료 뒤 편집 유지, 나가기 확인, 조건 창 바로가기는 실기기 확인(Compose UI 테스트 의존성 없음).

---
### 3.68 AI 추천 알고리즘 3 테스트 (Phase 150, 워커 `tests/test_phase150_worker_algo.py`·`server/src/ai/menu_history.rs`·`server/tests/phase150_ai_algorithm3.rs`)

- **워커 `test_phase150_worker_algo.py`(68개, `AI_MENU_MODE=stub`, CI 워커 묶음 `test_*worker*.py`에 포함, LLM 없음)**:
  - 조리 시간 표 12행(`60/30`·`41/30` 뺌, `40/30`·`20/10`·`72/60` 유지, 시간·조건 없음 유지), `policy_filter` 사유 `cook_time_over`·`cook_dropped`, 안내 문구.
  - 메뉴 종류 표 32행(`김치볶음밥→밥`, `제육볶음→볶음`, `제육볶음 덮밥→밥`, `닭볶음탕→국물`, `콩나물국밥→국물`, `전복죽→밥`, `탕수육→기타` 등)과 공유 JSON(Rust 복사본과 같음, 규칙 순서).
  - `rerank`: `dish_type` 붙이기·위 두 메뉴 다양성(`기타`끼리 아님, 반복 등급·고른 재료 수 다르면 안 올림), 자주 해 먹는 종류 동점 처리(반복 등급·임박 재료가 먼저, 기록 없으면 그대로).
  - 양 부족 표 12행(`300g`/`0.2kg`, `2개`/`3ea`, `1/2개`, 다른 단위·`적당량`·보유량 모름), `verify_candidates`의 `insufficient`, 이유 줄 `양 부족 가능`(덧붙임·단독·40자 넘으면 생략), 필드 선택성(LLM 스키마에 없음, `true`만).
  - 재생성 피드백 문구(조리 시간·`다른 종류도 섞어 주세요`), `same_dish_type`(3개 이상·`기타` 제외), 실제 LangGraph 컴파일 2개(조리 시간 + 같은 종류 → 재생성 피드백 두 줄·안내·순서, 같은 종류만으로는 재생성 안 함), 워커 요청 `cooked_dish_types`(기본 `{}`, 음수·51종 거절).
- **Rust 단위**: `menu_history.rs` +6(조리 시간 표·안내 순서·모두 빠짐, 종류·다양성, 동점 처리, 종류 세기, 이유 줄 양 부족), `ingredient_match.rs` +1(종류 표 32행·규칙 순서).
- **`phase150_ai_algorithm3.rs`(8개)**: stub(조리 시간 제외·안내·다양성·`dish_type`·`insufficient` 키 있음/없음·이유 줄·저장 후 다시 읽기, 모두 빠지면 `422 NO_MENU_FOUND` 한도 그대로), `load_menu_history` 60일·다른 가구·`기타` 제외와 stub 동점 처리, 200행 상한, 양 부족 표, 옛 결과·워커 `null`/`false`/이상한 값 읽기, 워커 경로(요청 `cooked_dish_types`·`max_cook_minutes`, 워커가 남긴 긴 메뉴·틀린 `dish_type`을 Rust 가 다시 판단), fast 경로(같은 규칙).
- **바뀐 기존 테스트**: `ai_py_worker.rs` 워커 요청 키 목록에 `cooked_dish_types`, `phase145_ai_algorithm2.rs` 순서 기대값 2곳(위 두 메뉴가 모두 국물이면 감자볶음이 둘째로).
- **실행**: 서버 `cargo test`(SQLite)·`TEST_PG_URL=… cargo test`(PostgreSQL) 각 468개. 워커 `ruff check .`, `AI_MENU_MODE=stub pytest tests/test_ai_worker.py tests/test_phase106_worker_env.py tests/ai/test_langgraph_pipeline.py tests/test_phase146_worker_graph.py tests/test_phase148_worker_route.py tests/test_phase150_worker_algo.py`(202 + 68 = 270개).

---
### 3.69 Phase 150 앱 표시 테스트 (Phase 151, `src/test`)

- **`Phase151PoliciesTest`(7개, 순수 JVM)**: DTO 선택 필드(`dish_type` 앞뒤 공백 제거·키 없음·빈 값·모르는 값, 재료 `insufficient` `true`/없음/`false`, `fallback_notice` `조리 시간이 긴 메뉴 2개를 뺐어요`·`reason_line` ` · 양 부족 가능` 그대로), `MenuDishTypeLabel`(9종 표시·`기타`·없음·빈 값·모르는 값·`무침` 숨김, 화면 읽기 `메뉴 종류 국물`), `InsufficientIngredientLabel`(표시 여부, 맞춘 id 재료가 같은 이름 다른 품목으로 번지지 않음), `CookedMenuUsage` 기본값(양 부족 줄은 수량 3·10이어도 `다 씀`·체크, 아닌 줄은 Phase 144 `일부 씀`, 동작 `Finish`), `CookTimeOverCondition`(길 때만, 같거나 짧음·어느 한쪽 없음·조건 0은 아님).
- **실행**: Android `gradle -p android testDebugUnitTest`(861개)·`assembleDebug`.
- 테스트 메서드 이름은 3.31절과 같은 이유로 영문 이름을 씁니다. 라벨 배치·말줄임은 실기기 확인(Compose UI 테스트 의존성 없음).

### 3.70 Phase 145~150 검토 수정 테스트 (Phase 152, 워커 `tests/test_phase152_worker_fixes.py`·`server/tests/phase152_review_fixes.rs`)

> (Phase 262·264 에서 제거) 합계(`remapped_totals`) 테스트는 가격 칸 제거와 함께 지웠습니다.

- **워커 `test_phase152_worker_fixes.py`(20개, `AI_MENU_MODE=stub`, LLM 없음 — `_invoke_structured_model`·모델 체인·남은 시간을 대역으로)**:
  - 시도마다 마감·상한: 첫 모델이 시간 초과로 실패하면 둘째 모델은 남은 시간으로 다시 계산한 제한 시간(`남은 − 1.5초`)·재시도 0회, 호출 수는 시도마다 1회; 남은 시간 − 여유가 0.5초 미만이면 다음 모델을 부르지 않고 `WorkerDeadlineExceeded`; 상한 19회에서 시작하면 둘째 시도 전에 `LlmCallLimitExceeded`; 마감이 없어도 워커 그래프에서는 시도마다 세고 재시도 0회.
  - 수리(`REPAIR`): 형식 오류 뒤 수리 버킷 × 모델 시도마다 남은 시간 제한 시간·재시도 0회·호출 1회, 남은 시간이 다하면 마감 오류로 끝남(예전: 기본 15~45초·재시도 1회·1회만 셈); 수리 성공 경로.
  - 관문 없는 기존 `_call_bucket`(빠른 경로)은 제한 시간·재시도 인자를 넘기지 않음(그대로).
  - 등급 올리기 표 8행(마감·한도 `lite` 안 올림, 냉장고만·검색 0회 `lite → standard`까지, 냉장고만·검색 1회·시간 100초 `standard` 안 올림, 내부 `allowed`·`limit`은 `public_route`에 없음), deep 허용 요청의 단계 올리기·`can_escalate` 거절·1회 상한, 실제 LangGraph 컴파일 2개(한도 부족 `lite`는 메뉴 1개여도 재생성 안 함, 냉장고만 `standard`는 `deep`으로 안 감).
  - 합계: 두부 3,500원(옮김)·대파 1,500원(남음)·LLM 3,000원 → 1,500원, 남은 재료에 가격 없으면 빼기, 남은 재료 없으면 `None`.
- **바뀐 기존 워커 테스트**: `test_phase146_worker_graph.py` 합계 기대값(온라인 9,000 − 1,800 = 7,200 → 남은 재료 합 5,900), `test_phase148_worker_route.py` 등급 올리기 테스트 3곳이 `Route(..., allowed=TIER_ORDER)`로 허용 등급을 명시.
- **`phase152_review_fixes.rs`(3개)**: 요리했어요 고유 위반(먼저 넣은 기록과 같은 키로 `insert_cooked_event`) → 오류 없이 기존 기록·`already_recorded: true`·처음 누른 사람 그대로·행 1개, 새 키는 새로 넣음; `request_conditions` 생성·단건·목록(값 있음·기본값 `max_cook_minutes: null`), 저장 요청이 JSON이 아니면 키 없음; `RequestConditions::from_context_json` 파싱(예전 기록 기본값, 형식 틀림 7가지 → 없음).
- **바뀐 기존 서버 테스트**: `phase146_langgraph_matching.rs` 합계 기대값(온라인 7,200 → 5,900) + 새 합계 테스트 1개, `phase142_ai_algorithm.rs` 합계(9,999 − 2,000 = 7,999 → 남은 양파 1,500), `ai_menu_api.rs` 응답 키 순서 끝에 `request_conditions`.
- **실행**: 서버 `cargo fmt --check`·`cargo clippy --all-targets -- -D warnings`·`cargo test`(SQLite)·`TEST_PG_URL=… cargo test`(PostgreSQL) 각 472개. 워커 `ruff check .`, `AI_MENU_MODE=stub pytest tests/test_ai_worker.py tests/test_phase106_worker_env.py tests/ai/test_langgraph_pipeline.py tests/test_phase146_worker_graph.py tests/test_phase148_worker_route.py tests/test_phase150_worker_algo.py tests/test_phase152_worker_fixes.py` 290개.

### 3.71 요리했어요 가구 고정·재료 없이 기록·조건보다 김 테스트 (Phase 153, `src/test`)

- **`Phase153PoliciesTest`(14개, 순수 JVM)**: `CookedHouseholdPin`(첫 시도는 지금 가구로 고정·가구 없음이면 아무것도 안 함, 다시 시도는 같은 가구일 때만·다른 가구나 가구 없음이면 `가구가 바뀌어 다시 시도하지 않았어요`), `CookedRecordOnly`(처리 중·메뉴 위치 -1·추천 id 0·없음이면 사용 불가, `다시 시도`는 연결 오류·`5xx`·`409`에 한 번만·`404`·`400`은 없음, 문구, 넘긴 가구·같은 키로 보냄·`already_recorded` 성공), `request_conditions`(있음·키 없음·`null`, `max_cook_minutes` `null`이면 제한 없음), `MenuCookTimeLabel`(길 때만 `40분(조건보다 김)`, 같거나 짧음·조건 없음·0·조리 시간 없음), 카드 요약 줄.
- **`Phase153RepositoryTest`(3개, Robolectric + MockWebServer, `127.0.0.1`에 묶음)**: 기록만이 넘긴(고정한) 가구 경로 `POST /households/7/menu-recommendations/9/menus/2/cooked`로 가고 본문 없음·`Idempotency-Key` 그대로, `already_recorded` `200` 두 번 같은 키·다른 가구 경로로 가지 않음, 다른 가구 `404`는 예외.
- **실행**: Android `gradle -p android testDebugUnitTest`(878개)·`assembleDebug`.
- 테스트 메서드 이름은 3.31절과 같은 이유로 영문 이름을 씁니다. ViewModel 연결(가구 전환 중 처리·시트 닫힘·스낵바)과 글자 버튼 배치는 실기기 확인(Compose UI 테스트 의존성 없음).

### 3.72 실수 되돌리기·계정 잠김 방지 테스트 (Phase 154, `server/tests/phase154_restore_reset.rs`·`src/test`)

- **서버 `phase154_restore_reset.rs`(6개, SQLite·PostgreSQL)**: 묶음 2개 품목 일부 소비(`amount`, 그대로 동작·`ACTIVE` 품목 되돌리기 `409 ITEM_NOT_RESTORABLE`) → `다 먹었어요` → `restore` `200`·`ACTIVE`·마지막 소비분만 묶음별로 되살림(수량·기한·`finished_at` 비움)·활동 `RESTORED`·다시 `restore` `409`·월간 통계 소비 0; 품목 폐기 → 버린 묶음 수량 그대로 되살림·통계 폐기 0; 묶음 소비 뒤 마지막 묶음 폐기(`LOT_DISCARDED`) → 그 묶음만; 다른 가구 사람이 자기 가구 경로 `404 ITEM_NOT_FOUND`·남의 가구 경로 `403`·없는 품목 `404`, 끝낸 지 25시간 `409`, 묶음 기록 없는 옛 폐기 기록 `409`; `Idempotency-Key` 같은 키 두 번 → 두 번째 `Idempotent-Replayed: true`·같은 본문·`RESTORED` 1개; `reset_password`(명령이 부르는 함수) — 잠긴 계정·짧은 비밀번호 거절·모르는 아이디 거절·아이디 공백·대문자 정리·리프레시 토큰 폐기(옛 토큰 `401`)·옛 비밀번호 `401`·새 비밀번호 잠금 없이 `200`.
- **서버 단위**: `restore.rs` `plan_restore` 표(소비 묶음 사용량, 상태·활동 불일치, 옛 폐기 기록, 폐기 묶음 목록, `LOT_DISCARDED` `item_discarded`, 빈 목록), `admin.rs` 비밀번호 규칙(가입과 같음)·표준 입력 한 줄 읽기(`\r\n` 떼기·빈 입력).
- **`Phase154PoliciesTest`(7개, 순수 JVM)**: 응답 상태 → 끝낸 방식, 알림 문구(`'우유'를 다 먹음으로 정리했어요`는 Phase 143과 같음·`'우유'를 버렸어요`·받침 `을`·영문), 되돌리기 상수(약 8초), 알림마다 다른 중복 방지 키·가구 고정, 삭제 문구, 알림 작업 `403`만 건너뜀, 토큰 갱신 다시 시도 간격·횟수.
- **`Phase154RepositoryTest`(4개, Robolectric + MockWebServer, `127.0.0.1`에 묶음)**: 되돌리기가 넘긴 가구 경로 `POST /households/1/items/5/restore`·`Idempotency-Key` 그대로·뒤이어 목록 다시 받기·Room에 다시 보임, `409` 예외·목록 다시 받기, 삭제 `DELETE` 뒤 Room에서 빠짐, `404`는 성공·`403`은 예외(목록 그대로).
- **`Phase154TokenRefreshRetryTest`(3개, MockWebServer `127.0.0.1`)**: 응답이 사라짐(`DISCONNECT_AFTER_REQUEST`) 1번 뒤 성공 → 같은 리프레시 토큰으로 2번째에 새 토큰, 계속 끊기면 3번(처음 + 2번)에서 멈추고 토큰 유지, `401`은 다시 보내지 않고 세션 정리 1번.
- **실행**: 서버 `cargo fmt --check`·`cargo clippy --all-targets -- -D warnings`·`cargo test`(SQLite)·`TEST_PG_URL=… cargo test`(PostgreSQL) 각 481개. Android `gradle -p android testDebugUnitTest`(892개)·`assembleDebug`.
- 테스트 메서드 이름은 3.31절과 같은 이유로 영문 이름을 씁니다. 두 버튼 알림·8초 표시·삭제 확인 창·알림 작업 전체 흐름은 실기기 확인(Compose UI·WorkManager 테스트 의존성 없음, 403 판정은 순수 함수로 확인).

### 3.73 입력 쉽게 — 날짜 표기·수량 직접 입력·지난 달 리포트 테스트 (Phase 155, `src/test`)

- **`Phase155PoliciesTest`(12개, 순수 JVM)**: 날짜 해석 표(받음 17건: `2027-01-15`·`2027.01.15`·`2027.1.15`·`2027/1/15`·`27.1.15`→2027·`99.12.31`→2099·`20270115`·`2027. 1. 15.`·앞뒤·구분자 공백·윤년 `2028.2.29`; 거절 19건: `2027.02.30`·`2027-02-29`·13월·0월·32일·`27.2.30`·`20270230`·7·9자리·`2027.01`·`2027년 1월 15일`·빈 값·점 두 개·`+10000-01-01`·세 자리 해), `YYYY-MM-DD` 정리, `ItemLots.parseDate`·범위 안내·묶음 추가 저장값 ISO, 수정 시트 요청이 `2027.1.15`를 원래 날짜와 같다고 보고 `27.2.1`은 `2027-02-01`로 보냄, 지난 날짜 확인(Phase 133·134)이 점·8자리 표기에도 적용, 달력 처음 날짜(해석 실패·빈 값·2100년 넘음 → 오늘)·밀리초 왕복·`확인`/`취소`, 수량 검증(수정 시트와 같은 문구·반올림·쉼표 소수·최댓값)·설명 문구, 단위별 칩(`g`·`ml`·` mL `→100·500·1000, `kg`·`L`→0.5·1·2, `개`·`봉`·없음 → 없음), 달 이동(이번 달 다음 막음·24달 전 이전 막음·범위로 맞춤)·`YYYY-MM` 형식·회전 뒤 되살림(깨진 값·미래 → 이번 달, 너무 옛날 → 24달 전), 지난 달 상태가 가구·달이 같을 때만 쓰임.
- **`Phase155RepositoryTest`(2개, Robolectric + MockWebServer, `127.0.0.1`에 묶음)**: 지난 달 요청이 `GET /households/7/items/stats?month=2026-11`, 이번 달 요청은 `month` 없음.
- **기존 테스트 조정**: `Phase117PoliciesTest.lotInputsShowRangeMessage`의 형식 오류 예시를 `2026/01/01`(이제 받음)에서 `2026-13-01`로 바꿈.
- **실행**: `gradle -p android testDebugUnitTest`(906개)·`assembleDebug`.
- 테스트 메서드 이름은 3.31절과 같은 이유로 영문 이름을 씁니다. 달력 창 열기·수량 칸 포커스·리포트 카드 버튼은 실기기 확인(Compose UI 테스트 의존성 없음).

### 3.74 가족 구성원 관리·앱에서 비밀번호 바꾸기 테스트 (Phase 156, `server/tests/phase156_members_password.rs`·`src/test`)

- **서버 `phase156_members_password.rs`(4개, SQLite·PostgreSQL)**: 두 기기 로그인 → `POST /users/me/password` `200`·로그인과 같은 모양(`token_type`·`expires_in`·`user`) → 두 기기의 옛 리프레시 토큰 모두 `401 INVALID_REFRESH_TOKEN`(유예 시간이 지난 뒤 다시 보내도 탈취 의심 전체 폐기 없음 — 새 토큰은 그대로 `/users/me`·갱신 `200`)·옛 비밀번호 로그인 `401`·새 비밀번호 `200`; 틀린 지금 비밀번호 `400 INVALID_CURRENT_PASSWORD`·실패 횟수 1 → 맞으면 0으로 → 상한(3)까지 틀리면 다음 시도 `429 ACCOUNT_LOCKED`·로그인도 잠김; 새 비밀번호 짧음·129자 `422`·공백만 `400 INVALID_PASSWORD`·지금과 같음 `400 PASSWORD_UNCHANGED`·빈 지금 비밀번호 `422`(모두 실패 횟수 0)·로그인 없이 `401`·체험 계정 `400 PASSWORD_NOT_SET`; 구성원은 다른 구성원 내보내기·방장 넘기기·방장 내보내기 `403`, 다른 구성원이 있는 유일한 방장 나가기 `400 LAST_OWNER_CANNOT_LEAVE`, 구성원 스스로 나가기 `200`(뒤로 목록 `403`), 방장 넘기기 → 대상 `OWNER`·나 `MEMBER`, 예전 방장은 내보내기 `403`·새 방장은 `200`, 예전 방장 나가기 `200`.
- **`Phase156PoliciesTest`(10개, 순수 JVM)**: 방장만 다른 구성원 줄에 메뉴(내 줄·구성원·내 id 모름 → 없음), ` (나)`·`방장`/`구성원`·이니셜(앞 공백·이모지·빈 값)·머리 문구, 마지막 방장 나가기 막음(혼자·방장 둘이면 아님), 확인 창 문구 3개, 구성원 오류 문구(`LAST_OWNER_CANNOT_LEAVE`·`403`·`404`)·목록 다시 받기 판단, 상태가 가구에 묶임, 비밀번호 검사(빈 지금·짧음·129자·128자 한글 받음·공백만·불일치·같음·이모지 8개 받음), 보내기 버튼 켜짐, 서버 오류 문구(`INVALID_CURRENT_PASSWORD` → `지금 비밀번호가 맞지 않아요`·`PASSWORD_UNCHANGED`·`PASSWORD_NOT_SET`·잠금 문구 그대로).
- **`Phase156RepositoryTest`(5개, Robolectric + MockWebServer, `127.0.0.1`에 묶음)**: 구성원 목록 + `/users/me` id, 방장 넘기기 `PATCH /households/7/members/2` 본문에 `"role":"OWNER"`(기본값이 직렬화되지 않는 문제를 이 테스트로 찾아 고침)·바뀐 목록, 내보내기 `DELETE`·`400 LAST_OWNER_CANNOT_LEAVE` 문구, 비밀번호 바꾸기 성공 → 응답 토큰(`NEW_A`·`NEW_R`)이 저장소에 저장·요청 본문 `current_password`·`new_password`, 틀린 지금 비밀번호 → 토큰 그대로·문구.
- **실행**: 서버 `cargo fmt --check`·`cargo clippy --all-targets -- -D warnings`·`cargo test`(SQLite)·`TEST_PG_URL=… cargo test`(PostgreSQL) 각 485개. Android `gradle -p android testDebugUnitTest`(921개)·`assembleDebug`.
- 테스트 메서드 이름은 3.31절과 같은 이유로 영문 이름을 씁니다. 구성원 화면·`⋮` 메뉴·확인 창·비밀번호 시트(회전 뒤 입력 유지 포함)와 나간 뒤 가구 전환은 실기기 확인(Compose UI 테스트 의존성 없음).

### 3.75 Phase 154~156 검토 수정 테스트 (Phase 157, `server/tests/phase157_auth_retry.rs`·`src/test`)

- **서버 `phase157_auth_retry.rs`(7개, SQLite·PostgreSQL)**: `reset-password` 뒤 폐기 토큰이 모두 `replaced_by_id = -1` → 재설정 뒤 새 비밀번호로 로그인 → 폐기 시각을 1시간 전으로 바꿔(유예 120초 밖) 옛 토큰 갱신 `401 INVALID_REFRESH_TOKEN`·새 기기 갱신 `200`; 회전 응답 유실(A → A2) 뒤 다른 기기 비밀번호 변경으로 A2 폐기 → 유예 밖 A 재사용 `401`·비밀번호 바꾼 기기 토큰 `200`; 후속 토큰을 상한(`0`)으로 폐기한 경우도 `401`·다른 기기 `200`; 후속 토큰이 살아 있으면 여전히 탈취로 보고 후속·다른 기기 모두 폐기, 정상 회전(A → A2 → A3) 뒤 A 재사용도 전체 폐기; 비밀번호 바꾸기 같은 내용 재시도 `200`·실패 횟수 0·새 토큰과 첫 응답 토큰 모두 갱신 `200`·새 비밀번호 로그인, 둘 다 틀리면 `400 INVALID_CURRENT_PASSWORD`·횟수 1; 잠긴 뒤 재시도(새 비밀번호 일치)도 `429 ACCOUNT_LOCKED`·횟수 그대로 3. 해시 경합 `409 PASSWORD_CHANGE_CONFLICT`는 두 요청의 확인·저장 사이를 맞추기 어려워 자동 테스트 없음.
- **`Phase157PoliciesTest`(9개, 순수 JVM, 오늘 2026-12-18 고정)**: 한 줄 등록 `2027.1.15` → 요청 `expiry_date` `2027-01-15`(직렬화 본문에 원문 없음)·`20270115`·`27.1.15`·`2027. 1. 15.`·`2027/1/15`, 여러 줄 ISO·최상위는 가장 이른 날짜·합계 수량, 기한 없음·빈 칸·달력에 없는 날짜(보내지 않음), 묶음 추가·`isoDateOrNull`·장보기 넣기 ISO, 두 자리 연도 `15.01.27` 거절·365일 전 받음·366일 전 거절·미래·최근은 받음·네 자리 `2015.01.27` 받음, 문구(`dateErrorMessage`·등록 `2번째 묶음: …`·묶음 추가)·달력 처음 날짜는 오늘·칸 정리 안 함·지난 날짜 확인 안 뜸, 나가기 `404`·`403`만 이미 나간 것(`400`·`409`·`500`·네트워크 아님), `PASSWORD_CHANGE_CONFLICT` → `잠시 뒤 다시 시도해 주세요`.
- **바꾼 기존 테스트**: `Phase155PoliciesTest` — 두 자리 연도 규칙에 맞춰 해석 테스트에 오늘을 넘기고 `00.1.1`(2000년) 받음 사례를 뺌, 지난 날짜 확인 사례 `24.8.28` → `26.8.28`.
- **실행**: 서버 `cargo fmt --check`·`cargo clippy --all-targets -- -D warnings`·`cargo test`(SQLite)·`TEST_PG_URL=… cargo test`(PostgreSQL) 각 492개. Android `gradle -p android assembleDebug testDebugUnitTest`(930개).
- 테스트 메서드 이름은 3.31절과 같은 이유로 영문 이름을 씁니다. 등록 화면 칸에서 나가지 않고 `등록`·두 자리 연도 안내 표시·나가기 재시도는 실기기 확인(Compose UI 테스트 의존성 없음).

### 3.76 접근성 2차 테스트 (Phase 158, `src/test`)

- **`Phase158PoliciesTest`(12개, 순수 JVM, 지금 2026-12-18T12:00Z 고정)**: 되돌리기 알림 시간(권장 없음·0·음수 → 15초, 60초 그대로, 8초 권장도 15초), 활동 기록 배지(`RESTORED` `되돌림`·`DISCARDED` `폐기`·`DELETED` `삭제`·소문자·색 묶음, 모르는 종류·`null`·빈 값 `변경`), 이름 없는 기록 본문(`품목`·`보관 장소`·`기록`), 되돌리기 조건(소비·폐기·품목까지 버린 묶음 폐기만, `RESTORED`·`DELETED`·장보기 항목 아님, 다른 가구·가구 모름·품목 id 없음·보관 중·`409`로 숨김 아님), 24시간 경계(23:59:59 보임·정확히 24시간·이틀 전 숨김, `+09:00` 표기, 미래 시각은 방금, 읽지 못한 시각 숨김), 목록에서 품목마다 가장 최근 끝냄 기록만, `409`만 숨김, D-day 화면 읽기(`3일 남음`·`유통기한 3일 남음`·`오늘까지`·`2일 지남`·`기한 없음`), 빠른 선택 칩 한 줄 개수(3 → 큰 글씨 2), `⋮` 화면 읽기 `냉장실 관리`.
- **실행**: Android `gradle -p android assembleDebug testDebugUnitTest`(942개).
- 테스트 메서드 이름은 3.31절과 같은 이유로 영문 이름을 씁니다. 알림이 앞 알림 뒤에 보일 때부터 재는지·톡백 권장 시간, 큰 글씨 1.3배·2배 배치, `⋮` 메뉴, 톡백 읽기는 실기기 확인(Compose UI 테스트 의존성 없음).

### 3.77 장보기 항목별 지연 목록 테스트 (Phase 159, `src/test`)

- **`Phase159PoliciesTest`(8개, 순수 JVM)**: 행 위치 `ShoppingRowPosition.of(index, count)` — 하나(네 모서리·구분선 없음), 첫 행(위 모서리·구분선), 가운데(모서리 없음·구분선), 끝 행(아래 모서리·구분선 없음), 두 행은 첫·끝, 500행에서 첫·끝 하나씩·가운데 498개·구분선 499개, 범위 밖 위치는 가까운 끝, 구역별 키 `u-7`·`p-7`이 겹치지 않음.
- **실행**: Android `gradle -p android assembleDebug testDebugUnitTest`(938개).
- 테스트 메서드 이름은 3.31절과 같은 이유로 영문 이름을 씁니다. 실제 스크롤 부드러움·체크 때 행만 다시 그려지는지·톡백 행 단위 이동은 실기기 확인(Compose UI 테스트 의존성 없음).

### 3.78 화면 테스트 — Robolectric + Compose, 큰 글씨 (Phase 160, `src/test/.../ui/screens`)

에뮬레이터 없이 JVM에서 Compose 화면을 실제로 그려 글자·버튼·콜백을 확인합니다(3.1절 순수 정책 테스트를 보완, 3.2절 `androidTest` 화면 테스트와 같은 API).

- **의존성**: `testImplementation(platform(libs.androidx.compose.bom))` + `testImplementation(libs.androidx.compose.ui.test.junit4)`(버전은 BOM). `createComposeRule()`이 띄우는 `ComponentActivity`는 기존 `debugImplementation(libs.androidx.compose.ui.test.manifest)`가 등록합니다. 새 저장소·init 스크립트 없이 기존 저장소에서 받습니다.
- **오프라인 Robolectric**: 3.3절처럼 `build.gradle.kts`가 SDK 34·35 `android-all-instrumented` jar를 의존성으로 받아 `robolectric.offline=true`·`robolectric.dependency.dir`로 넘기므로 테스트 중 내려받기가 없습니다. NATIVE 그래픽 라이브러리도 Robolectric 의존성(`nativeruntime`)에 들어 있습니다.
- **클래스 설정**: `@RunWith(ParameterizedRobolectricTestRunner::class)`(글꼴 배율 파라미터, 한 배율만이면 `RobolectricTestRunner`), `@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h740dp")`(Hilt 앱 대신 빈 `Application`, 작은 휴대폰 화면), **`@GraphicsMode(GraphicsMode.Mode.NATIVE)` 필수** — 기본 LEGACY는 글자 폭을 재지 않아(글자 칸 폭 1px 등) 배치·클릭 위치가 틀어지고 `performClick`이 콜백을 부르지 않습니다.
- **도우미(`ScreenTestSupport.kt`)**: `rule.setScaledContent(fontScale) { ... }` — `FridgeTheme`로 감싸고 `LocalDensity`를 `Density(density, fontScale)`로 바꿔 기기 글꼴 크기 설정과 같게 그립니다. `FontScales.ALL`(1.0·2.0)을 `@Parameters`로 씁니다. `assertTextFits()` — 병합하지 않은 글자 노드(`useUnmergedTree = true`)의 `TextLayoutResult`에서 줄마다 실제 글자 폭 ≤ 글자 칸 폭, 높이 넘침 없음, 말줄임 없음(줄바꿈은 허용). `didOverflowWidth`는 문단 최대 폭 기준이라 쓰지 않습니다. `ScreenTestSupportTest`가 2.0에서 글자 높이가 커지고 말줄임을 잡는지 확인합니다.
- **화면 테스트 쓰는 법**: 화면·시트 함수를 뷰모델·Hilt 없이 가짜 상태와 콜백(횟수·인자를 지역 변수에 기록)으로 바로 부릅니다(`internal` 화면도 같은 모듈이라 호출 가능). 스크롤 안 요소는 `performScrollTo()`, 지연 목록은 `onNode(hasScrollToNodeAction()).performScrollToNode(...)` 뒤 `assertIsDisplayed()`. 버튼은 병합 트리에서 `hasText(...) and hasClickAction()`으로 찾고 `assertIsEnabled()`·`performClick()` 뒤 콜백을 확인합니다. 아이콘 버튼은 `onNodeWithContentDescription`. 같은 글자가 여러 노드면 `onAllNodesWithText`. 바텀시트(`ModalBottomSheet`)·확인 창·드롭다운 메뉴도 같은 규칙으로 찾습니다(창이 여러 개면 `onRoot()`는 쓰지 않음). 끝나지 않는 진행 표시(`CircularProgressIndicator` 무한)는 테스트가 기다리게 하므로 불러오는 중 상태는 피하고 불러온 상태를 넘깁니다.
- **`Phase160RecentScreensTest`(10개 × 글꼴 1.0·2.0 = 20개)**: 두 버튼 알림(두 버튼 보임·화면 폭 안·`장보기에 추가`는 닫기까지·`되돌리기` 동작), 요리했어요 시트(줄·기본 양념 제외·`다 씀|일부 씀` 줄마다·남은 양 스테퍼·주 버튼이 `Remain`/`Finish` 동작 목록·`재료 처리 없이 기록만`), 못 먹는 재료(입력 → `추가` → 칩·`2 / 20개`·예시 칩 추가·저장 꺼짐 → 켜짐 → 저장 목록), 가족 구성원(방장: 다른 줄만 `⋮`·`방장 넘기기`/`내보내기` → 확인 → `onRemove(2)`, 마지막 방장 나가기 안내; 구성원: `⋮`·초대 없음, 나가기 확인 → `onLeave`), 비밀번호 시트(세 입력 칸·안내·보기 버튼·입력 콜백·제출·취소), 빠른 선택 칩(1개 기준·전체 기준 칩, `반` → `남은 양 기록` 2.5), 월간 리포트(이번 달 `다음 달 ▶` 꺼짐, `◀ 지난 달` → `2026-11`·지난 달 숫자, `다음 달` → `null`·다시 꺼짐), 장보기(5행이 각각 체크 행·수정·삭제로 보이고 화면 폭 안, 행 누르면 체크 콜백, `구매 완료 2`·`냉장고에 넣기`). 각 화면의 주요 버튼 글자는 `assertTextFits()`로 글꼴 2.0에서도 잘림 없음을 확인합니다.
- **실행**: Android `gradle -p android assembleDebug testDebugUnitTest`(971개). 화면 테스트 21개는 약 10초(첫 화면이 NATIVE 그래픽 준비 포함 약 3초, 이후 하나에 0.1~0.5초). 빌드 폴더를 지운 전체 실행 1분 16초 → 1분 27초.
- 실기기에서만 확인할 것: 톡백 읽기 순서·실제 기기 글꼴(제조사 글꼴)·키보드가 올라온 배치·애니메이션 부드러움.

### 3.79 주요 화면 큰 글씨·동작 화면 테스트 (Phase 161, `src/test/.../ui/screens`)

3.78절 방식(Robolectric NATIVE 그래픽, 360×740dp, 글꼴 1.0·2.0)으로 매일 쓰는 화면을 확인합니다.

- **도우미 추가(`ScreenTestSupport.kt`)**: `rule.assertTextsFit("…")` — 같은 글자 노드를 모두 `assertTextFits()`로 확인(줄바꿈 허용). `assertSingleLineFitsOrEllipsized()` — 한 줄 말줄임(`maxLines = 1` + `TextOverflow.Ellipsis`)으로 정한 글자는 한 줄에 다 들어가거나 넘치면 반드시 말줄임(…)이어야 하고 말줄임 없이 잘리면 실패, 말줄임했으면 `true`.
- **테스트용 노출(동작 변경 없음)**: 재고 목록 줄을 `InventoryItemRow`(`internal`)로 꺼냄(목록은 이것을 부름), `RecommendedMenuCard`·`ActivityCompactRow`는 `private` → `internal`.
- **`Phase161MainScreensTest`(7개 × 2 = 14개)**: 재고 줄(이름 잘림 없음, 배지 화면 읽기 `유통기한 3일 남음`·`유통기한 2일 지남`, 배지 글자는 병합 줄에 없음, 줄 `onClickLabel` `상세 보기`·콜백, 2.0이면 배지가 이름 아래 줄·1.0은 오른쪽), 긴 이름 한 줄 말줄임, 상세 묶음 줄(2.0 유통기한이 수량 아래 줄·왼쪽 정렬), 등록 자주 등록한 품목 칩(이름·단위·장소 채움), 날짜 칸·달력 버튼(누름 48dp, `assertTouchWidthIsEqualTo`) → 달력 창 `확인`·`취소`, 수량 숫자 눌러 `1.5` 입력·완료 → 초안 반영·`g`/`kg` 빠른 칩, 점 날짜 `2099.1.15`를 칸에서 나가지 않고 `등록하기` → 요청 `2099-01-15`(Phase 157).
- **`Phase161MenuAndSettingsTest`(6개 × 2 = 12개)**: 접힌 메뉴 카드(제목·`국물`·`메뉴 종류 국물`·`40분(조건보다 김) · …`·이유 줄 한 줄 말줄임·`펼치기`), 펼친 카드(이유 줄 전체·재료 임박 순·`양 부족 가능`·2.0이면 보유량 등이 이름 아래 줄·장보기 버튼 → 콜백·선택 풀림·`이 메뉴로 요리했어요` → 시트), 냉장고만 안내 카드(2.0 버튼 위아래·1.0 나란히·세 콜백), 활동 기록 줄(`되돌림`·`폐기`·`삭제`·`변경`·`소비`, 서버 코드 안 보임, 2.0 날짜 다음 줄, `되돌리기` 한 줄만·48dp·콜백), 보관 장소·분류 관리 시트(위/아래 48dp·끝에서 꺼짐·순서 바꿈 콜백, `⋮` → 메뉴 항목이 화면 안).
- **쓰는 법 메모**: 시트·메뉴가 열리면 창이 여럿이라 `onRoot()`를 못 쓰므로 화면 폭(360dp)을 고정값으로 비교합니다. 세로 스크롤 안 가로 스크롤 줄(자주 등록한 품목 칩)은 `performScrollTo()`가 가로만 움직이므로 세로 스크롤 노드(`VerticalScrollAxisRange`)에 `ScrollBy`를 먼저 보냅니다. 아래 고정 줄(`등록하기`)은 스크롤 밖이라 `performScrollTo()` 없이 확인합니다. Material3 `IconButton`은 보이는 칸 40dp·누름 영역 48dp라 `assertTouchWidthIsEqualTo(48.dp)`로 봅니다. 글자 칸이 자동 포커스되는 창(장소 수정 창)은 커서 깜박임으로 화면이 쉬지 않아(`AppNotIdleException`) 열지 않습니다.
- **발견·수정(1건)**: 펼친 카드 `냉장고에 있는 재료` 칩이 글꼴 2.0에서 재료 이름 칸이 16dp로 눌려 `두부`가 두 줄·높이 넘침 → 큰 글씨(1.3배~)면 보유량·D-day·`양 부족 가능`을 이름 아래 줄로(`TodayMenuScreen.kt`).
- **실행**: Android `gradle -p android assembleDebug testDebugUnitTest`(997개). Phase 161 화면 테스트 26개는 약 4초, 빌드 폴더가 있을 때 `assembleDebug testDebugUnitTest` 전체 약 45초~1분.

### 3.80 나머지 화면 큰 글씨·동작 화면 테스트 (Phase 162, `src/test/.../ui/screens`)

3.78·3.79절 방식(Robolectric NATIVE 그래픽, 360×740dp, 글꼴 1.0·2.0)으로 남은 화면을 확인합니다.

- **테스트용 노출(동작 변경 없음)**: 장보기 `냉장고에 넣기` 시트 `MovePurchasedToInventoryBottomSheet` `private` → `internal`. 추천 조건 창은 `TodayMenuScreen` 안에 있어 화면 전체를 그리고 `조건 변경`으로 엽니다.
- **`Phase162RemainingScreensTest`(7개 × 2 = 14개)**: 로그인(제목·라벨 잘림 없음, 안내 문구 한 줄 말줄임, 칸·탭 화면 폭 안, 입력 전 제출 꺼짐, 보기 버튼 48dp·`비밀번호 숨기기`로 바뀜, `onLogin("minsu", "password1")`), 가입(`a!`·`short` → 아이디·비밀번호 오류 문구 보임·잘림 없음, 버튼 꺼져 눌러도 콜백 없음, 고치면 문구 사라지고 `onRegister`), 초대 코드(`0`이 섞이면 `초대 코드에는 0·1·I·L·O가…`, `a7k9-m2pq` → `A7K9M2PQ` 참여, 붙여넣기 버튼), 설정 첫 화면(`못 먹는 재료 2개`·`가족 구성원 3명`·`유통기한 알림 오전 9시 · D-3`(알림 권한 허용)·`가족 초대 코드`·`비밀번호 바꾸기` — 지연 목록 `performScrollToNode`, 값 한 줄 말줄임·화면 폭 안, 누르면 콜백; 0개면 `미설정`), 품목 수정 창(`15.01.27` → `연도는 네 자리로 적어 주세요 (예: 2027.01.15)` 잘림 없음, 달력 버튼 48dp → 달력 창 확인·취소, `지우기`, `유통기한 다른 병 추가` 켜짐; `잘못 등록했어요 · 삭제` → 확인 창 취소면 콜백 없음·`삭제`면 한 번).
- **`Phase162SheetsTest`(4개 × 2 = 8개)**: 장보기→냉장고 시트(제목·안내, 품목별 장소 버튼 `우유 보관 장소 냉장실` → 드롭다운 `냉장고 > 냉동실`, `유통기한 선택` → 달력 `확인` → 오늘 날짜·지우기 48dp → 지운 뒤 다시 선택, `2개 냉장고에 넣기` → 우유 냉동실·오늘, 계란 냉장실·기한 없음), 추천 조건 창(임박 재료 띠는 D-3 이내만·누를 수 있음, 저장 조건 3인·15분 선택·냉장고 재료만 켬·임박 우선 끔, `못 먹는 재료 2개 적용 중`, `고급 설정` 접힘 → 동네 칸 → 접힘, `이 조건으로 추천받기 (오늘 2회 남음)` → 저장 조건 그대로 `onGenerate`·창 닫힘, 다시 열어 못 먹는 재료 줄 → 창 닫고 바로가기), AI로 등록(클립보드에 AI 답 JSON·`awaitingAiAnswer`면 화면에 돌아온 것으로 보고 `AI 답을 찾았어요 · 우유 외 2개` → `채우기` → 이름 `우유`·대기 `계란`·`두부`; AI 답이 아니면 붙여넣기 영역 펼침·`AI 답을 복사한 뒤 여기를 누르세요`·`프롬프트 복사`·`붙여넣기`).
- **쓰는 법 메모**: 클립보드는 `RuntimeEnvironment.getApplication()`의 `ClipboardManager`에 미리 넣습니다(`ON_RESUME`은 관찰자를 붙일 때 따라 잡아 한 번 옵니다). 같은 글자가 탭·버튼 둘이면(`로그인`) `onAllNodes(...)[i]`로 고릅니다. 글꼴 2.0에서 화면보다 긴 부분 화면(AI로 등록)은 테스트에서 세로 스크롤 `Column`에 넣고 `performScrollTo()`. 묶음 추가 창(글자 칸 자동 포커스)은 3.79절 이유로 열지 않습니다.
- **발견·수정**: 없음(글꼴 2.0에서 잘림·말줄임 없는 잘림·화면 밖 버튼·오류 없음).
- **실행**: Android `gradle -p android assembleDebug testDebugUnitTest`(1019개). Phase 162 화면 테스트 22개는 약 11초.

### 3.81 재료 매칭·메뉴 종류·기본 양념 정답 세트 (Phase 163, 서버·워커)

공유 표(`ingredient_rules.json`) 규칙을 실제 한국 가정 냉장고 이름으로 크게 확인합니다.

- **정답 파일**: `server/tests/data/ingredient_match_golden.json`(`pairs` 297쌍: `required`·`inventory`·`expect`·`note`, 판정 보류는 `skip`·`skip_reason`·`current`; `pantry_staples` 55개: `name`·`expect`(정식 이름 또는 `null`))과 `server/tests/data/dish_type_golden.json`(`titles` 203개: `title`·`expect`). 워커 `legacy/fastapi-server/tests/data/`에 바이트까지 같은 복사본(서버 테스트가 비교).
- **서버 `server/tests/phase163_golden.rs`(3개)**: 두 복사본 같음, 재료 쌍 중복 없음·보류 5% 이하·보류 쌍은 `current`와 같음·나머지 잘못 맞춤/놓침 0(정확도 출력), 기본 양념 `match_pantry_staple` 전부 일치, 메뉴 종류 `classify_dish_type` 전부 일치.
- **워커 `tests/test_phase163_worker_golden.py`(14개)**: 같은 판정(Python `ingredient_match`), 서버 복사본 바이트 비교(서버 폴더 없으면 건너뜀), 브랜드 이름·헷갈리는 쌍 몇 개를 따로 확인. 두 쪽이 같은 파일로 모두 통과하므로 Rust·Python 결과가 모든 쌍에서 같습니다.
- **정확도(수정 전 → 후)**: 재료 매칭 223/289(77.2%, 잘못 맞춤 15·놓침 51) → 289/289, 메뉴 종류 164/203(80.8%) → 203/203, 기본 양념 48/55(87.3%) → 55/55.
- **바꾼 기존 기대값**: `김치`↔`배추김치` 점수 70 → 95(동의어 묶음, `ingredient_match.rs` 표 테스트·`test_phase146_worker_graph.py`), 기본 양념 별칭 수 35 → 46(`rules_table_loads_with_expected_sizes` 테스트).
- **정답 추가 방법**: 두 파일에 같은 줄을 넣고(한 줄에 한 항목) 서버 `cargo test --test phase163_golden`·워커 `pytest tests/test_phase163_worker_golden.py`로 확인. 틀리면 공유 표를 고치고 두 JSON을 같은 내용으로 둡니다.
- **실행**: 서버 SQLite·PostgreSQL 각 495개, 워커 지정 테스트 304개(8개 파일).

### 3.82 메뉴 평가 저장·추천 반영·평가 버튼 (Phase 164, 서버·워커·Android)
- **서버 통합** `server/tests/phase164_menu_feedback.rs`(SQLite·PostgreSQL 모두): `PUT .../feedback` 좋아요 → 다른 구성원 별로예요(같은 행 덮어쓰기) → `null` 취소 두 번(행 삭제, 다시 `200`), 본문 검증 `422`; 다른 가구 `404`·구성원 아님 `403`·로그인 없음 `401`·없는 순번 `404 MENU_NOT_FOUND`·완료되지 않은 추천 `400`; 상세·목록·생성 응답 메뉴별 `feedback`; 다음 추천 순서(별로예요 등급 3이 요리했어요 등급 2보다 뒤, 좋아요 종류 동점 앞)와 `load_menu_history`의 `disliked_titles`·`liked_dish_types`; 365일 보존 정리; 마이그레이션 `0020` 테이블·인덱스. 워커 요청 키 목록(`ai_py_worker.rs`)에 `disliked_menus`·`liked_dish_types`.
- **서버 단위** `menu_history.rs`: 등급 3 정렬, 좋아요 +2 동점 처리(`dish_type_score`), 프롬프트 `싫어한 메뉴(피하기)` 문구.
- **워커** `tests/test_phase164_worker_feedback.py`: Rust 상수·문구 일치, `repeat_rank` 3, `rerank` 결과가 Rust 단위 테스트와 같음, `build_context`·그래프 프롬프트, 요청 필드 선택·상한.
- **Android** `Phase164PoliciesTest`(토글·취소, 문구, 위치 모를 때 막기, 화면 값 우선순위, 되돌리기·마지막 탭만 반영), `Phase164RepositoryTest`(MockWebServer: `PUT` 경로·본문 `{"rating":"DISLIKE"}`·`{"rating":null}`·`Idempotency-Key`, 응답 메뉴 `feedback` 읽기), `Phase164MenuFeedbackScreenTest`(글꼴 1.0·2.0: 버튼 48dp 이상·화면 안·큰 글씨 세로 쌓기·`selected` 상태·다시 누르면 취소, 펼친 카드의 서버 평가 표시와 콜백 위치).
### 3.83 메뉴 평가 연속 탭 순서·빈 메뉴 이름 키 (Phase 165, 서버·Android)
- **서버** `server/tests/phase165_menu_title_key.rs`(SQLite·PostgreSQL 모두): 결과 JSON에 공백뿐(`"   "`)·기호뿐(`"!!!"`)·보통 이름 메뉴를 넣은 추천으로 공백뿐 메뉴의 `PUT .../feedback`(`LIKE`·`null`)·`POST .../cooked`가 `422 MENU_TITLE_INVALID`이고 `menu_feedback`·`menu_cooked_events`에 행이 없음, 기호뿐·보통 이름은 `200`·`201`로 저장. 도우미 `checked_menu_title_key` 직접 확인(빈 키만 거절, 기호뿐은 접은 키).
- **Android** `Phase165PoliciesTest`(`FeedbackSendQueue`): 한 번 탭(한 번 보내고 끝, 별로예요 안내), 좋아요 뒤 보내는 중 취소 → 끝난 뒤 `null` 한 번 더(다른 메뉴는 따로 바로 보냄), 보낸 값으로 돌아온 연속 탭은 더 보내지 않음·여러 번 탭해도 마지막 값 하나만, 실패면 서버가 확인한 마지막 값으로 되돌림(보내는 중 바뀐 값이 있으면 그 값을 보냄), 가구가 바뀌면 남은 값 버림.

### 3.84 공개 가입 코드·재고 장소별 보기·보안 보강 (Phase 166~168, 서버·Android)

> (Phase 262·264 에서 제거) `phase168_hardening.rs`의 다이소 256KB·리다이렉트 테스트는 서버 daiso 클라이언트와 함께 지웠습니다.

- **서버** `auth_security.rs`(예시 가입 코드 운영 거절), `phase168_hardening.rs`(로그인 자리가 차도 로그인한 사용자는 처리, 본문 16KB, 끝나지 않는 본문 `408` — 시계를 멈춰 확인하려고 `tokio` `test-util`을 테스트 의존성으로 추가, 다이소 256KB·리다이렉트), `config.rs` 경고 규칙.
- **Android** `Phase167PoliciesTest`(장소 순서·하위 장소·장소 없음·같은 이름·깨진 부모), `Phase167InventorySectionsScreenTest`(머리글이 품목 위, 장소를 고르면 머리글 없음, 글꼴 1.0·2.0).

### 3.85 기한 표시가 없는 식재료 (Phase 169, Android)
- `NoLabelExpiryTest`(방법별 프롬프트, 산 날짜 + 일수, 범위·미래 산 날짜·잘못된 일수, 포장 기한 우선, 프롬프트를 AI 답으로 착각하지 않음), `Phase169NoLabelExpiryScreenTest`(칩·직접 입력·기억, 글꼴 1.0·2.0). 챗봇이 실제로 웹 검색을 하는지는 챗봇 앱에서 직접 확인해야 합니다.

### 3.86 여러 품목 한 번에 등록 (Phase 170, Android)
- `Phase170PoliciesTest`(빈 값 기본값, 의심 품목 제외, 묶음 더하기 조건, 폼 수정 반영, 남은 품목 처리, 결과 문구, 보내기 중단 규칙, Phase 175 재시도 키·방식 고정과 앱 종료 뒤 되살리기), `Phase170BulkImportScreenTest`(고르기·진행·닫힘, 글꼴 1.0·2.0).

### 3.87 계정 관리 명령·로그인 응답 (Phase 173·174, 서버)
- `phase173_admin_users.rs`: `users`를 가리키는 칸 목록을 실제 스키마(PostgreSQL `pg_constraint`, SQLite `pragma_foreign_key_list`)와 비교 — 새 표가 `users`를 자동 정리 없이 가리키면 실패하므로 `USER_REFERENCES`에 추가합니다. 미리보기 무변경, 방장 승계, 있는·없는 아이디의 로그인 응답 비교.
- `phase177_login_guard.rs`: 요청에 `ConnectInfo`를 넣어 서로 다른 주소를 흉내 냅니다(남이 잠가도 쓰던 주소는 로그인, 쓰던 주소도 자기 횟수로 잠김, 토큰 갱신으로도 기억).

### 3.88 백업 매일 확인 (Phase 182, 배포)
- `scripts/tests/test_check_backup.py`: 임시 폴더와 가짜 `systemctl`로 `check_backup.sh`의 8개 경우 — 정상(PAR 토큰이 출력되지 않음), VM 밖 복사 없음(종료 코드 2), 오래된 백업, 백업 없음·타이머 꺼짐, 손상, 복원 검증 오래됨, 업로드 기록 없음·오래됨, 로컬 DB 없는 VM.
- Phase 183: 어젯밤 실패(26시간), 배포 전 백업 제외, 서비스 실패, `.env` 읽기 실패 4개 추가(모두 12개). 서버 `phase177_login_guard.rs`에 쓰던 주소 전체 상한, `ai_llm_clients.rs`에 상한을 넘는 LLM 응답 추가.
- 워크플로(`backup-check.yml`)는 YAML 파싱과 각 단계 `bash -n`만 확인했고, 실제 VM 실행은 머지 뒤 수동 실행으로 확인합니다.

### 3.89 화면 복귀 새로고침·대기 체크 재전송 (Phase 184, Android)
- `Phase184PoliciesTest`: 화면 복귀 새로고침 조건(연결됨, 30초 간격, 시계가 뒤로 간 경우), 대기 체크 재전송 예약 조건과 간격, `냉장고에 넣기`의 없는 품목·장소 오류에서 다시 받기와 안내 문구.
- `ExpiryNotificationTextTest`: 지난 품목 하나의 알림 제목.
- Phase 185: 병이 하나일 때만 병 단위로 보내는 규칙, 알림 열기 요청 추적기의 저장·복원(탭 이동 뒤 다시 켜지지 않음, 새 요청은 켬) 2개 추가.
- Phase 186: g·ml 단위의 요리 사용 칸·처음 값, 대신 받은 추천 안내와 끝난 추천 기억 정리, 평가 화면 값 버리기 3개 추가. 서버 `phase137_idempotency.rs`에 다른 가족의 진행 중 추천 표시 1개.
- Phase 187: 이미 보낸 품목을 다시 보낼 때의 결정(같은 요청·다른 방식), 대기열에 잇기 안내. `NoLabelExpiryTest`에 산 날짜가 없는 답의 기한 계산.
- Phase 188: 시각으로 만든 알림 요청 번호, 이미 보낸 요청 표시의 유효 조건, 새 답 채우기 확인 조건, g·ml 칸마다 고를 자리 4개 이상.
- Phase 189: 묶음 추가 실패가 확실한지(`404`, 처리 중이 아닌 `409`), 목록을 읽기 전·시계가 뒤로 간 경우의 표시 유지.
- Phase 190: 닫은 업데이트 안내를 다시 띄울 조건(같은 버전은 숨김, 더 새 버전·강제는 표시). 연결 화면 위 업데이트 창은 실기기 확인이 필요합니다.
- 뷰모델의 실제 재전송·새로고침 흐름은 단위 테스트가 없고 실기기 확인도 하지 못했습니다.

### 3.90 못 먹는 재료 제외 (Phase 192, AI 워커·서버)
- 워커 `tests/test_phase146_worker_graph.py`: 금지 쌍이어도 잡는 이름 6쌍, 예외(`버터` ↔ `땅콩버터`), 메뉴 이름, 그리고 양념·부족 재료·이름에만 못 먹는 재료가 있는 세 메뉴가 모두 빠지는 재현 사례.
- 서버 `ingredient_match.rs`·`menu_history.rs` 단위 테스트에 같은 쌍과 메뉴 이름, `phase146_langgraph_matching.rs`에 못 먹는 재료에 걸리는 양념만 검증 뒤에도 남는지.

### 3.91 워커 다시 만들기·가격 조회·품목 번호 (Phase 193, AI 워커·서버)

> (Phase 262·264 에서 제거) 편의점 상품 매칭·가격 숫자 고르기·가격 조회 오류 테스트는 가격 조사와 함께 지웠습니다. 다시 만들기·품목 번호 테스트는 그대로입니다.

- `test_phase146_worker_graph.py`: 다시 만들기가 실패해도 앞 차례 메뉴로 끝나는지, 첫 차례 실패는 그대로 실패하는지, `matched_item_id`로 맛 표현·가공품을 인정하지 않는지.
- `test_phase148_worker_route.py`: 편의점 상품 매칭(다른 상품 제외), 가격 숫자 고르기, 검색 답의 이름 배정, 긴 주소, 가격 조회 중 예상하지 못한 오류.
- 서버 `ingredient_match.rs`에 같은 품목 번호 규칙.
- Phase 195: 형태 말(`통조림`·`가루`·`분말`)이 붙은 보유 재료, 못 먹는 재료 예외 쌍과 `고춧가루`, 메뉴 이름의 재료가 아닌 말, 가격 숫자 12가지(단가·배송비·정가·단위)를 워커와 서버 단위 테스트에 추가.
- Phase 196: 묶음 말·한 글자 재료가 걸리는 17쌍과 걸리지 않아야 하는 10쌍(`유제품` ↔ `두유`, `게` ↔ `계란`, `콩` ↔ `간장`, `밀` ↔ `쌀국수` 등), 메뉴 이름 4개를 워커와 서버에 같은 값으로 추가. 두 `ingredient_rules.json`이 같은지는 기존 서버 테스트가 확인.
- Phase 197: 묶음 안의 묶음·추가한 이름·예외 쌍(재료 24쌍, 메뉴 이름 11개), 13번째 기본 양념이 걸리는 메뉴, 할인가·묶음 수·괄호 있는 상품 이름을 워커와 서버에 추가.

## 4. 개발 → 배포 → 운영 단계별 테스트 프로세스

전체 개발 및 배포 주기는 **로컬 검증 → 배포 → 배포 후 실환경 검증** 순서로 진행합니다.

```mermaid
flowchart LR
    S1["1. 로컬 개발 및 테스트\n(Rust cargo test + 웹 실험 + Android 단위/에뮬레이터)"] --> S2["2. 서버·앱 배포\n(OCI VM + PostgreSQL + APK/내부 테스트)"]
    S2 --> S3["3. 배포 후 실환경 테스트\n(HTTPS · 소셜 로그인 · 실기기 알림 · 가족 E2E)"]
```

### 4.1 1단계: 로컬 개발 및 테스트 (배포 전 필수 통과)
1. **백엔드 로컬 검증**:
   - `cargo test`(SQLite) 및 `TEST_PG_URL=... cargo test`(PostgreSQL) 100% 통과 — 빈 DB 마이그레이션(`0001`~`0011`) 적용 포함
   - `cargo fmt --check` 및 `cargo clippy --all-targets -- -D warnings` 통과
   - API 계약 변경 시 `scripts/parity_check.py`로 FastAPI 대비 차이 확인(마이그레이션 검증 기간)
2. **웹 프론트엔드 기능 실험 (로컬)**:
   - 로컬 Rust 서버(`cargo run`, `http://localhost:8000`) ↔ 로컬 웹 프론트 연동
   - 가구 생성/초대, 보관 장소 자유 트리 생성·이동·삭제, 품목 등록·소비·폐기 및 변경 이력 왕복 확인
3. **Android 로컬 검증 (Phase 4)**:
   - JVM 단위 테스트(`./gradlew testDebugUnitTest`) 및 Room/WorkManager 계측 테스트 통과
   - 에뮬레이터 ↔ 로컬 Rust 서버 연동(또는 개발 서버)으로 주요 화면 흐름 확인

### 4.2 CI 자동화 (GitHub Actions 무료 티어)
Public 저장소 무료(Private 저장소도 월 2,000분 무료) 범위 내에서 PR/Push마다 자동 실행합니다.
- **Backend Job (`deploy-server.yml` `test`)**: PR 및 `main` push마다 `cargo fmt --check` + `cargo clippy -D warnings` + `cargo test`(SQLite) + PostgreSQL 16 서비스 컨테이너 기반 `cargo test` 실행. 통과 시에만 `main`에서 이미지 빌드·배포
- **AI Worker Job (`deploy-server.yml` `worker-test`, Phase 26)**: `test`와 병렬로 `legacy/fastapi-server`에서 `uv sync --frozen --extra dev` → `ruff check .` → 워커 테스트(`tests/**/test_*worker*.py`, 없으면 실패) 실행. `deploy`는 `test`·`worker-test` 모두 통과해야 진행. 트리거 경로에 `legacy/fastapi-server/**` 포함
- **PR Check (`pr-check.yml`, Phase 44)**: `android/**`·`scripts/**`를 바꾸는 PR마다 `scripts/tests` 단위 테스트, `testDebugUnitTest`(Robolectric 캐시 폴백 테스트 포함), `assembleDebug` 실행. 배포·서명·Secret을 쓰지 않음
  - `scripts/tests`(`python -m unittest discover -s scripts/tests -v`)는 43개입니다(Phase 74 기준, `oci` SDK가 없으면 6개 건너뜀). 이 중 `test_backup_db.py` 15개(Phase 57·74)는 PATH 앞에 둔 가짜 `docker`로 `backup_db.sh`의 덤프 도중 실패 시 `*.gz.tmp` 삭제, `COMPOSE_PROFILES`에 `local-db`가 있는데 `postgres`가 꺼져 있으면 실패(종료 코드 1), 하루 넘은 `fridge_*.gz.tmp` 정리, 로컬 DB가 없는 VM은 건너뜀(0), SQLite 폴백과 `verify_backup.sh`의 같은 실패·건너뜀 규칙, (Phase 74) 검증 성공 시 `.verified` 표시·실패 시 없음, 보관 기간이 지나도 가장 최근에 검증된 백업 유지·고아 표시 정리, `BACKUP_TAG`·`UPLOAD_BACKUP=0`, 잘못된 태그 거부를 확인합니다.
  - 배포 워크플로의 VM 원격 스크립트(되돌리기 포함)는 자동 테스트가 없습니다. 바꿀 때는 `actionlint`, 원격 스크립트를 따로 꺼낸 `shellcheck`, 가짜 `git`·`docker`·`curl`로 성공·헬스체크 실패(되돌리기)·첫 배포(되돌릴 이미지 없음)를 한 번씩 돌려 봅니다(Phase 57에서 수행). `server/compose.prod.yml`은 `docker compose -f server/compose.prod.yml --profile local-db --profile py-ai config -q`로 확인합니다.
- **Android Build & Release Smoke Gate (`deploy-android-apk.yml`)**:
  1. `testDebugUnitTest` (JVM 단위 테스트 — 동기화 타임아웃·무한 로딩 방지, 인증/네트워크, 도메인 로직)
  2. `assembleRelease` + `apksigner verify` (R8 난독화 및 서명 적용된 실제 배포용 APK 생성)
  3. **Release APK Emulator Smoke Gate (`reactivecircus/android-emulator-runner`)**:
     - 실제 서명된 Release APK를 Android 에뮬레이터에 `adb install -r`로 설치 및 실행(`am start -W`)
     - 앱 프로세스 생존(`pidof`), Logcat `FATAL EXCEPTION` / `ANR` 0건, UI 계층(`uiautomator dump`) 정상 렌더링 검증
     - **실패 시 OCI 배포 단계를 원천 차단**하여 R8 누락·부팅 크래시·무한 로딩 APK의 배포를 방지
  4. **게이트 기반 자동 배포**: 스모크 게이트를 통과한 `main` push·`v*` 태그 push는 자동으로 `fridge-manager-latest.apk`와 `latest.json`을 갱신하여 인앱 업데이트에 반영 (`workflow_dispatch`에서 `upload_latest=false` 지정 시 프리뷰만 업로드)

### 4.3 2단계: 서버 및 앱 배포
- **백엔드 배포**: CI에서 빌드한 Rust 이미지(`fridge-server:latest`)를 OCI Compute VM(Always Free)에 `docker load` 후 Caddy(HTTPS)와 함께 기동, 기동 시 PostgreSQL 마이그레이션 자동 적용
- **앱 배포**: Release/Staging 빌드 생성(OCI HTTPS 도메인 `API_BASE_URL` 주입, 서명 키 적용) 후 OCI 정적 호스팅 APK 배포 및 인앱 원클릭 업데이트 제공

### 4.4 3단계: 배포 후 실환경 테스트 (Post-Deployment Smoke Test)
배포 직후 실제 클라우드 및 모바일 기기 환경에서 아래 항목을 반드시 최종 검증합니다. 실기기/에뮬레이터 UI/E2E 검증은 **무선 디버깅 또는 로컬 AVD + Google ARTEMIS**([04-artemis-wireless-testing.md](./04-artemis-wireless-testing.md))를 통해 자동화하여 반복 실행합니다.
1. **인프라/DB 헬스체크**: `GET https://<domain>/api/v1/health` → PostgreSQL 연결 `200 OK` 및 SSL 인증서 유효성 확인
2. **가족 자체 로그인 & JWT 갱신**: Android 실기기/에뮬레이터에서 로그인 → Access Token 만료 후 Refresh Token 자동 갱신 동작 확인
3. **가족 공동 관리 E2E (ARTEMIS 시나리오)**: 2대 이상의 기기(가족 계정 A·B)에서 초대 코드 참여 후, 기기 A에서 품목 등록/소비 시 기기 B 새로고침 및 변경 이력에 즉시 반영되는지 확인
4. **WorkManager 로컬 알림 실기기 검증**: 실기기 배터리 최적화/알림 권한(`POST_NOTIFICATIONS`) 허용 상태에서 임박 품목 알림 수신 및 알림 탭 시 딥링크 이동 확인
5. **무료 티어 안전 점검**: OCI Budget Alert 정상 설정 여부 및 DB 자동 중지 방지 `cron` 동작 확인

### 4.5 운영 DB 복제본 기반 배포 전 리허설 (Phase 34)
운영 계정 수가 `MAX_REGISTERED_USERS`에 도달해 운영 서버에서 가입이 막혀 있고, 운영 데이터에 테스트 흔적을 남기지 않기 위해 **API E2E는 VM에서 운영 DB 복제본 위에 임시 서버를 띄워** 실행합니다. 운영 컨테이너는 건드리지 않습니다.

1. **복제**: `server-postgres-1` 안에서 `createdb fridge_e2e` → `pg_dump fridge | psql fridge_e2e` (운영 DB 크기 ~10MB)
2. **임시 서버 기동**: 배포 대상 이미지(`fridge-server:<sha>`)를 `server_default` 네트워크, `127.0.0.1:18000`으로 `docker run`. 운영 `.env`를 그대로 쓰되 `DATABASE_URL`(→`fridge_e2e`), `MAX_REGISTERED_USERS`, `FAMILY_REGISTRATION_CODE`, `AI_MENU_MODE=stub`, `PY_AI_WORKER_URL=`, `OPENAI_API_KEY=`, `GEMINI_API_KEY=`, `MEDIA_STORAGE_DIR=/tmp/media`만 덮어써 외부 과금 호출을 차단합니다(`DAISO_MCP_ENABLED=false`는 Phase 264부터 읽지 않는 변수라 목록에서 뺐습니다). 기동 로그에서 마이그레이션 적용(예: `0010→0011`)과 panic 여부를 확인합니다.
3. **API E2E (`scripts/e2e_api.py BASE REG_CODE`, 표준 라이브러리만 사용)**: 가입(잘못된 코드 403·중복 409)·로그인·토큰 회전/재사용 차단·로그아웃, 가구 생성·초대·참여·비구성원 차단·탈퇴 후 접근 차단, 보관 장소 트리, 카테고리 생성·이관 삭제, 품목 등록·검증 오류·하위 장소 포함 조회·임박 조회·수정/이동·부분/전체 소비·폐기·삭제, 사진 업로드 URL·WebP 업로드·비 WebP 거부·인증 미디어 조회, 변경 이력, 장보기 추가·구매 토글·완료 비우기·삭제, 위치 설정·AI 메뉴(stub) 생성·이력 공유 — 총 57개 검증
4. **운영 읽기 전용 스모크**: `/api/v1/health` 200, 토큰 없는 `/users/me` 401, `/docs`·`/openapi.json` 404, HTTP→HTTPS 308, 인증서 만료일
5. **정리**: 임시 컨테이너 삭제 및 `dropdb fridge_e2e`

> 2026-12-10 리허설에서 운영 `.env`의 `CORS_ALLOW_ORIGINS=*`로 Rust 서버가 기동 시 panic하는 결함이 발견되어 Phase 34에서 수정했습니다. 배포 전 리허설을 반드시 거치는 이유입니다.

### 4.6 Android 클라이언트 계약 E2E (Phase 39, Android SDK 불필요)
`scripts/e2e_api.py`는 서버만 검증합니다. 앱이 실제로 쓰는 요청 본문과 응답 디코딩이 서버와 맞는지는 **앱 원본 `ApiService.kt`·`Dtos.kt`를 JVM에서 컴파일한** `tools/android-api-contract/`로 확인합니다. Retrofit·kotlinx.serialization 버전과 `Json { ignoreUnknownKeys = true; coerceInputValues = true }` 설정은 앱(`AppModule.provideJson`)과 같습니다. 응답에 DTO 필수 필드가 없거나 타입이 다르면 앱과 똑같이 `SerializationException`으로 실패합니다.

1. **서버 기동** (운영 서버 금지 — 테스트 계정·가구가 생성됨): 로컬 `fridge-server`를 `AI_MENU_MODE=stub`, `RATE_LIMIT_ENABLED=false`, `MAX_REGISTERED_USERS` 충분히 크게, SQLite 또는 PostgreSQL로 띄웁니다. 4.5절 VM 임시 서버(`127.0.0.1:18000`)에도 그대로 쓸 수 있습니다.
2. **실행** (JDK 21, Gradle 8.x):
   ```bash
   cd tools/android-api-contract && gradle run --args="http://127.0.0.1:18000/api/v1/ <FAMILY_REGISTRATION_CODE>"
   ```
3. **범위**: 앱 `ApiService`의 모든 메서드 — 인증(가입·로그인·refresh·로그아웃 후 재사용 차단, 오류 봉투 `ApiErrorEnvelope` 파싱), 가구·초대·참여·구성원, 카테고리·보관 장소 CRUD, 품목 등록(단일·묶음)·조회·임박·통계·사진 업로드/교체/삭제·소비·폐기, 묶음 추가·소비·개봉 분할·수정·폐기, 변경 이력, 장보기 CRUD·`냉장고에 넣기`(Phase 38 합치기 포함)·완료 비우기, AI 메뉴 상태·사용량·비동기 생성 폴링·부족 재료 장보기 추가, 진단 리포트, 의견 — 총 86개 검증
4. **2026-12-13 결과**: main `9d4a632` 서버, SQLite·PostgreSQL 16 각각 **86/86 통과**

> 앱 DTO(`Dtos.kt`)나 서버 응답 스키마를 바꾸는 PR은 이 검사를 함께 돌립니다. Room 캐시·UI·오프라인 폴백은 이 도구의 범위 밖이며 Android SDK가 있는 환경의 계측 테스트로 확인합니다.

---

## 변경 이력
- **2027-01-01**: 본문 정리 — 제거된 위치·동네·가격 기능 설명을 현재 동작으로 고침(해당 절 머리에 `(Phase 262·264 에서 제거)` 안내). (문서)
- **2026-12-18**: **Phase 165 반영(서버·Android)** — 3.83절 신설(서버 `phase165_menu_title_key.rs` 2개, Android `Phase165PoliciesTest` 5개). 서버 SQLite·PostgreSQL 각 505개, Android 1038개 통과. (`server/tests/phase165_menu_title_key.rs`, `android/app/src/test/java/com/fridge/manager/ui/main/Phase165PoliciesTest.kt`)
- **2026-12-18**: **Phase 164 반영(서버·워커·Android)** — 3.82절 신설(서버 `phase164_menu_feedback.rs` 5개·단위 3개, 워커 `test_phase164_worker_feedback.py` 8개, Android `Phase164PoliciesTest` 7개·`Phase164RepositoryTest` 3개·`Phase164MenuFeedbackScreenTest` 4개). 서버 SQLite·PostgreSQL 각 503개, 워커 312개, Android 1033개 통과. (`server/tests/phase164_menu_feedback.rs`, `legacy/fastapi-server/tests/test_phase164_worker_feedback.py`, `android/app/src/test/java/com/fridge/manager/ui/main/Phase164PoliciesTest.kt`, `android/app/src/test/java/com/fridge/manager/data/repository/Phase164RepositoryTest.kt`, `android/app/src/test/java/com/fridge/manager/ui/screens/Phase164MenuFeedbackScreenTest.kt`)
- **2026-12-18**: **Phase 163 반영(서버·워커)** — 3.81절 신설(재료 매칭 297쌍·기본 양념 55개·메뉴 종류 203개 정답 세트, 서버 `phase163_golden.rs` 3개·워커 `test_phase163_worker_golden.py` 14개, 정확도 77.2%·87.3%·80.8% → 100%). 서버 SQLite·PostgreSQL 각 495개, 워커 304개 통과. (`server/tests/phase163_golden.rs`, `server/tests/data/ingredient_match_golden.json`, `server/tests/data/dish_type_golden.json`, `legacy/fastapi-server/tests/test_phase163_worker_golden.py`)
- **2026-12-18**: **Phase 162 반영(Android)** — 3.80절 신설(나머지 화면 화면 테스트: `Phase162RemainingScreensTest` 14개·`Phase162SheetsTest` 8개 — 로그인·가입·초대 코드, 설정 첫 화면, 품목 수정 창, 장보기→냉장고 시트, 추천 조건 창, AI로 등록; 고친 버그 없음). Android 1019개 통과. (`android/app/src/test/java/com/fridge/manager/ui/screens/Phase162RemainingScreensTest.kt`, `android/app/src/test/java/com/fridge/manager/ui/screens/Phase162SheetsTest.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/ShoppingListScreen.kt`)
- **2026-12-18**: **Phase 161 반영(Android)** — 3.79절 신설(주요 화면 화면 테스트: `Phase161MainScreensTest` 14개·`Phase161MenuAndSettingsTest` 12개 — 재고 줄·상세 묶음 줄, 새 품목 등록, 오늘 메뉴 카드·냉장고만 안내 카드, 활동 기록 줄, 보관 장소·분류 관리 시트; 도우미 `assertTextsFit`·`assertSingleLineFitsOrEllipsized`; 메뉴 재료 칩 큰 글씨 잘림 1건 수정). Android 997개 통과. (`android/app/src/test/java/com/fridge/manager/ui/screens/ScreenTestSupport.kt`, `android/app/src/test/java/com/fridge/manager/ui/screens/Phase161MainScreensTest.kt`, `android/app/src/test/java/com/fridge/manager/ui/screens/Phase161MenuAndSettingsTest.kt`)
- **2026-12-18**: **Phase 160 반영(Android)** — 3.78절 신설(화면 테스트 쓰는 법: `ui-test-junit4` 테스트 전용·오프라인 Robolectric·`@GraphicsMode(NATIVE)` 필수, 글꼴 배율 도우미 `setScaledContent`·`assertTextFits`; `Phase160RecentScreensTest` 20개: 최근 화면 8곳 글꼴 1.0·2.0, `ScreenTestSupportTest` 1개). Android 971개 통과. (`android/app/build.gradle.kts`, `android/app/src/test/java/com/fridge/manager/ui/screens/ScreenTestSupport.kt`, `android/app/src/test/java/com/fridge/manager/ui/screens/ScreenTestSupportTest.kt`, `android/app/src/test/java/com/fridge/manager/ui/screens/Phase160RecentScreensTest.kt`)
- **2026-12-18**: **Phase 159 반영(Android)** — 3.77절 신설(`Phase159PoliciesTest` 8개: 장보기 행 위치별 모서리·구분선, 500행, 범위 밖 위치, 구역별 지연 목록 키). Android 938개 통과. (`android/app/src/test/java/com/fridge/manager/ui/main/Phase159PoliciesTest.kt`)
- **2026-12-18**: **Phase 158 반영(Android)** — 3.76절 신설(`Phase158PoliciesTest` 12개: 되돌리기 알림 시간·대체값, 활동 기록 배지 이름·모르는 종류 `변경`, 활동 기록 되돌리기 조건·24시간 경계·지금 가구·품목마다 최신 기록·`409` 숨김, D-day 화면 읽기 문구, 빠른 선택 칩 배치). Android 942개 통과. (`docs/04-guides/03-testing-strategy.md`, `android/app/src/test/java/com/fridge/manager/ui/main/Phase158PoliciesTest.kt`)
- **2026-12-18**: **Phase 157 반영(서버·Android)** — 3.75절 신설(서버 `phase157_auth_retry.rs` 7개: 재설정 뒤 옛 토큰 재사용 401만, 회전 유실 후속 토큰이 비밀번호 변경·상한으로 폐기 401만, 살아 있는·정상 회전 후속 토큰은 여전히 전체 폐기, 비밀번호 변경 재시도 200·실패 안 셈, 잠긴 뒤 재시도 429; Android `Phase157PoliciesTest` 9개, `Phase155PoliciesTest` 두 자리 연도 사례 조정). 서버 SQLite·PostgreSQL 각 492개, Android 930개. (`server/tests/phase157_auth_retry.rs`, `android/app/src/test/java/com/fridge/manager/ui/main/Phase157PoliciesTest.kt`, `android/app/src/test/java/com/fridge/manager/ui/main/Phase155PoliciesTest.kt`)
- **2026-12-18**: **Phase 156 반영(서버·Android)** — 3.74절 신설(서버 `phase156_members_password.rs` 4개: 비밀번호 바꾸기 성공·다른 기기 토큰 폐기·새 토큰 동작, 틀린 지금 비밀번호·로그인과 같은 잠금, 규칙 위반·같은 비밀번호·체험 계정, 방장 전용 내보내기·넘기기·스스로 나가기·마지막 방장; Android `Phase156PoliciesTest` 10개, `Phase156RepositoryTest` 5개). 서버 SQLite·PostgreSQL 각 485개, Android 921개. (`server/tests/phase156_members_password.rs`, `android/app/src/test/java/com/fridge/manager/ui/main/Phase156PoliciesTest.kt`, `android/app/src/test/java/com/fridge/manager/data/repository/Phase156RepositoryTest.kt`)
- **2026-12-18**: **Phase 155 반영(Android)** — 3.73절 신설(`Phase155PoliciesTest` 12개: 날짜 표기 해석 표·ISO 정리·지난 날짜 확인 적용·달력 처음 날짜, 수량 직접 입력 검증·단위별 칩, 월간 리포트 달 이동 범위·형식·되살림; `Phase155RepositoryTest` 2개: `?month=` 전송), `Phase117PoliciesTest` 형식 오류 예시 조정. Android 906개 통과. (`android/app/src/test/java/com/fridge/manager/ui/main/Phase155PoliciesTest.kt`, `android/app/src/test/java/com/fridge/manager/data/repository/Phase155RepositoryTest.kt`, `android/app/src/test/java/com/fridge/manager/ui/main/Phase117PoliciesTest.kt`)
- **2026-12-18**: **Phase 154 반영(서버·Android)** — 3.72절 신설(서버 `phase154_restore_reset.rs` 6개: 되돌리기 소비·폐기·마지막 묶음 폐기·24시간·다른 가구·옛 기록·중복 방지 키, `reset_password`; 단위 `plan_restore`·비밀번호 규칙·입력 읽기 3개; Android `Phase154PoliciesTest` 7개, `Phase154RepositoryTest` 4개, `Phase154TokenRefreshRetryTest` 3개). 서버 SQLite·PostgreSQL 각 481개, Android 892개.
- **2026-12-18**: **Phase 153 반영(Android)** — 3.71절 신설(`Phase153PoliciesTest` 14개: 요리했어요 가구 고정 판정, 재료 처리 없이 기록만 사용 가능·다시 시도 판정·같은 가구·같은 키, `request_conditions` 있음·없음·`null`, `조건보다 김` 조리 시간 문구; `Phase153RepositoryTest` 3개: MockWebServer 기록만이 고정한 가구 경로로 감). Android 878개.
- **2026-12-18**: **Phase 152 반영(워커·서버)** — 3.70절 신설(워커 `tests/test_phase152_worker_fixes.py` 20개: 모델 시도마다 제한 시간·호출 수·마감 임박 건너뜀·호출 상한·수리 마감·기존 경로 그대로, 등급 올리기 허용 표·실제 그래프, 부족 재료 합계; 서버 `phase152_review_fixes.rs` 3개: 요리했어요 고유 위반 → 기존 기록, `request_conditions` 있음/없음·파싱; 합계 기대값 갱신 Phase 142·146). 서버 SQLite·PostgreSQL 각 472개, 워커 지정 290개.
- **2026-12-18**: **Phase 151 반영(Android)** — 3.69절 신설(`Phase151PoliciesTest` 7개: DTO `dish_type`·`insufficient` 선택 필드, 메뉴 종류 라벨 표시, 요리했어요 양 부족 재료 기본 `다 씀`, 조건보다 김 규칙). Android 861개.
- **2026-12-18**: **Phase 150 반영(워커·서버)** — 3.68절 신설(워커 `tests/test_phase150_worker_algo.py` 68개: 조리 시간 표·종류 분류 표·다양성·동점 처리·양 부족 표·재생성 피드백·실제 그래프; 서버 `menu_history.rs` 단위 +6·`ingredient_match.rs` +1·`phase150_ai_algorithm3.rs` 8개, 기존 요청 키·순서 기대값 갱신). 서버 SQLite·PostgreSQL 각 468개, 워커 270개(6개 파일) 통과.
- **2026-12-18**: **Phase 148 반영(워커·서버)** — 3.66절 신설(워커 `tests/test_phase148_worker_route.py` 39개: 결정 규칙 표·결정 모델 대체·가격 조사 분기·등급 올리기 1회·호출 상한·`DECISION` 사용량·응답 `route`; 기존 워커 테스트는 `deep` 고정; 서버 `worker.rs`·`quota.rs` 단위 각 +1·`ai_py_worker.rs` +4). 서버 SQLite·PostgreSQL 각 453개, 워커 202개(5개 파일) 통과.
- **2026-12-18**: **Phase 149 반영(Android)** — 3.67절 신설(`Phase149PoliciesTest` 23개: 못 먹는 재료 정리·한도·바뀜 확인·KST 날짜·422 문구, 서버 추천 이유 우선·DTO, 요리했어요 서버 메뉴 위치·키·다시 시도 판정, `Phase149RepositoryTest` 7개: MockWebServer `GET/PUT /menu-preferences`·요리했어요 `201`/`200`·`Idempotency-Key`). Android 854개.
- **2026-12-18**: **Phase 146 반영(워커·서버)** — 3.65절 신설(워커 `tests/test_phase146_worker_graph.py` 88개: 노드 순수 함수·공유 매칭 표·오판 표·실제 LangGraph 컴파일과 재생성 1회 분기·확장 요청; 서버 `ingredient_match.rs` 단위 +5개·`phase146_langgraph_matching.rs` 7개·`ai_py_worker.rs` +1개, 합계 기대값 갱신). 서버 SQLite·PostgreSQL 각 447개, 워커 163개 통과.
- **2026-12-18**: **Phase 147 반영(Android)** — 3.64절 신설(`Phase147PoliciesTest` 14개: 요리했어요 다시 시도 전 동기화 판정, 추천 이유 냉장고 품목 이름·`matched_item_id` D-day 찾기, 등록 기록 세션 세대 확인·잠금). Android 824개 통과. (`android/app/src/test/java/com/fridge/manager/ui/main/Phase147PoliciesTest.kt`, `docs/04-guides/03-testing-strategy.md`)
- **2026-12-18**: **Phase 144 반영(Android)** — 3.62절 신설(`Phase144PoliciesTest` 17개: 이 메뉴로 요리했어요 줄 만들기·정렬·양념 제외, 기본 다 씀/일부 씀·남은 양 스테퍼 범위, 남은 양 차이 계산, 결과 문구, 자주 등록한 품목 순위·이름 묶기·최대 8개·기록 보관, 칩 채우기, 냉장고에 넣기 기본 장소·품목별 요청·지난 날짜). 전체 `testDebugUnitTest` 810개 통과, `assembleDebug` 성공. (`android/app/src/test/java/com/fridge/manager/ui/main/Phase144PoliciesTest.kt`)
- **2026-12-18**: **Phase 145 반영** — 3.63절 신설(`menu_history.rs` 단위 9개: 이름 겹침·반복 회피 정렬·못 먹는 재료 합치기·제외 매칭·이유 줄·프롬프트 규칙, `menu_preferences.rs` 단위 1개, `phase145_ai_algorithm2.rs` 통합 9개: 못 먹는 재료 API 검증·권한, 제외·안내·모두 빠지면 `NO_MENU_FOUND`, 반복 회피, `reason_line`, 프롬프트, 요리했어요 기록 하루 한 번·권한·중복 방지 키, 180일 정리, 마이그레이션 `0019`). 서버 SQLite·PostgreSQL 각 434개 통과.
- **2026-12-18**: **Phase 143 반영(Android)** — 3.61절 신설(`Phase143PoliciesTest` 23개: 왜 이 메뉴인지 줄, 보유 재료 순서, 부족 재료 메모, 다 먹음 알림 조사, 임박 재료 띠, 추천 조건 저장 형식, 추천 버튼 조건·문구, AI 답 클립보드 판정, 초안 기다림 표시, 확인 창 문구). 전체 `testDebugUnitTest` 793개 통과, `assembleDebug` 성공. (`android/app/src/test/java/com/fridge/manager/ui/main/Phase143PoliciesTest.kt`)
- **2026-12-18**: **Phase 142 반영** — 3.60절 신설(`ingredient_match.rs` 단위 5개: 정규화·일치 점수 표·금지 쌍·LLM id 확인, `phase142_ai_algorithm.rs` 12개: 긴급도 점수·정렬·기한 지난 품목 제외 안내·종류 고르게, 임박 재료 재계산·재정렬, 부족 재료 보유로 옮김·비용 재계산, 냉장고 전용 `고추`/`고추장` 거절, 가짜 LLM·stub 통합). 기존 테스트 기본 양념 16종·예시 `버터`·`urgent` 키 반영. 서버 SQLite·PostgreSQL 각 415개 통과.
- **2026-12-16**: **Phase 141 반영** — 3.59절 신설(통합 2개 `phase141_indexes.rs`: 새 인덱스 존재·끝난 품목 목록·월별 통계 실행 계획, `media_uploads.rs` 정리 테스트에 detail·thumb로만 가리키는 키 유지 추가). 서버 SQLite·PostgreSQL 각 398개 통과. (`server/tests/phase141_indexes.rs`, `server/tests/media_uploads.rs`)
- **2026-12-16**: **Phase 140 반영(Android)** — 3.58절 신설(`Phase140PoliciesTest` 10개: 초안 저장 형태 새 칸 왕복·예전 저장 읽기, 복원 안내(직전 등록 확인·사진 빠짐), AI 공유 사본 다시 맡기, 중복 방지 키 저장·복원과 10분 유효, `ItemEditFieldsSaver` 왕복, 저장 추적 유실 판정). 전체 `testDebugUnitTest` 770개 통과, `assembleDebug` 성공. (`android/app/src/test/java/com/fridge/manager/ui/main/Phase140PoliciesTest.kt`)
- **2026-12-15**: **Phase 139 보완(CI)** — `Phase138RepositoryTest.createItemRetryAfterTimeoutReusesSameKey`가 CI에서 간헐적으로 `ConnectException`으로 실패 — 시간 초과 흉내를 `SocketPolicy.NO_RESPONSE`에서 읽기 제한보다 긴 헤더 지연으로 바꾸고, 실제 원인(시간 초과 뒤 OkHttp가 `localhost`의 다른 주소 `::1`로 재시도해 CI에서 연결 거절)을 막도록 `Phase138·139RepositoryTest`의 모의 서버를 `127.0.0.1`에만 묶음. (`android/app/src/test/java/com/fridge/manager/data/repository/Phase138RepositoryTest.kt`)
- **2026-12-15**: **Phase 139 반영(Android)** — 3.57절 신설(`Phase139PoliciesTest` 14개·`Phase139RepositoryTest` 5개: 다시 시도 안전 판정, 중복 방지 키 유효 시간·버리기, 이미 옮김 409 나누기, 재생 응답 목록 다시 받기, 사진 올리기 시간 제한). 전체 `testDebugUnitTest` 760개 통과, `assembleDebug` 성공. (`android/app/src/test/java/com/fridge/manager/ui/main/Phase139PoliciesTest.kt`, `android/app/src/test/java/com/fridge/manager/data/repository/Phase139RepositoryTest.kt`)
- **2026-12-15**: **Phase 138 반영(Android)** — 3.56절 신설(`Phase138PoliciesTest` 11개·`Phase138RepositoryTest` 7개: 중복 방지 키 전송·다시 시도 같은 키, 오프라인 막기, 서버 장애 문구, 품목 동작 진행 표시, 냉장고에 넣기 복구, 삭제 404, AI 추천 이어 보기). 전체 `testDebugUnitTest` 741개 통과, `assembleDebug` 성공. (`android/app/src/test/java/com/fridge/manager/ui/main/Phase138PoliciesTest.kt`, `android/app/src/test/java/com/fridge/manager/data/repository/Phase138RepositoryTest.kt`)
- **2026-12-15**: **Phase 137 반영** — 3.55절 신설(통합 10개 `phase137_idempotency.rs`, 단위 2개 `idempotency.rs`: 생성 요청 중복 방지 키 재생·다른 요청 거절·실패 뒤 재시도·처리 중 충돌·동시 요청·정리, AI 추천 진행 중 작업 재사용). 서버 SQLite·PostgreSQL 각 391개 통과. (`server/tests/phase137_idempotency.rs`, `server/src/idempotency.rs`)
- **2026-12-15**: **Phase 136 반영** — 3.54절 추가: 서버 `phase136_concurrency.rs`(5개, 수량 차이·끝난 품목 수정 거절·위치 설정 부분 수정), `item_lots.rs` 끝난 품목 PATCH 수량 검사를 `409`로 갱신, Android `Phase136PoliciesTest`(12개)·`Phase136RepositoryTest`(5개). 서버 SQLite·PostgreSQL 각 384개, Android 723개 통과. (`server/tests/phase136_concurrency.rs`, `server/tests/item_lots.rs`, `android/app/src/test/java/com/fridge/manager/ui/main/Phase136PoliciesTest.kt`, `android/app/src/test/java/com/fridge/manager/data/repository/Phase136RepositoryTest.kt`)
- **2026-12-15**: **Phase 135 반영** — `phase129_abuse.rs` 사진 상한 테스트에 끝난 품목 사진 제외 경우 추가, `Phase135AiShareGenerationTest`(2개) 추가. Android 706개 통과. (`server/tests/phase129_abuse.rs`, `android/app/src/test/java/com/fridge/manager/ui/main/Phase135AiShareGenerationTest.kt`)
- **2026-12-15**: **Phase 134 반영(Android)** — 3.53절 신설(`Phase134PoliciesTest` 4개). 전체 `testDebugUnitTest` 704개 통과, `assembleDebug` 성공. (`android/app/src/test/java/com/fridge/manager/ui/main/Phase134PoliciesTest.kt`)
- **2026-12-15**: **Phase 133 반영(Android)** — 3.52절 신설(`Phase133PoliciesTest` 5개, `AiItemImportTest` 프롬프트 검사 보강). 전체 `testDebugUnitTest` 692개 통과, `assembleDebug` 성공. (`android/app/src/test/java/com/fridge/manager/ui/main/Phase133PoliciesTest.kt`, `android/app/src/test/java/com/fridge/manager/domain/item/AiItemImportTest.kt`)
- **2026-12-15**: **Phase 132 반영(Android)** — 3.51절 신설(`Phase132PoliciesTest` 8개). 전체 `testDebugUnitTest` 695개 통과, `assembleDebug` 성공. (`android/app/src/test/java/com/fridge/manager/ui/main/Phase132PoliciesTest.kt`)
- **2026-12-15**: **Phase 131 반영(Android)** — 3.50절 신설(`Phase131PoliciesTest` 10개·`Phase131ShareIntentTest` 1개). 전체 `testDebugUnitTest` 687개 통과, `assembleDebug` 성공. (`android/app/src/test/java/com/fridge/manager/ui/main/Phase131PoliciesTest.kt`, `android/app/src/test/java/com/fridge/manager/ui/main/Phase131ShareIntentTest.kt`)
- **2026-12-15**: **Phase 129 반영** — 3.48절 신설(통합 9개, `phase129_abuse.rs`: 사진 업로드 주소 발급 속도 제한·가구당 미사용 키·사진 수 상한, 미사용 키 500개씩 정리, 활동 기록·처리 완료 의견 보존 기간 정리, 동시 요청 상한 `503 SERVER_BUSY`와 `/health` 제외, `/health` DB 확인 캐시, 리프레시 토큰 20개 상한). 서버 SQLite·PostgreSQL 각 365개 통과. (`server/tests/phase129_abuse.rs`)
- **2026-12-15**: **Phase 128 반영(서버)** — 3.47절 신설(통합 10개 `tests/phase128_limits.rs`, 단위 4개 `services::locations::tests`). SQLite·PostgreSQL 각 370개 통과. (`server/tests/phase128_limits.rs`, `server/src/services/locations.rs`)
- **2026-12-15**: **Phase 130 반영(Android)** — 3.49절 신설(`Phase130PoliciesTest` 4개). 전체 `testDebugUnitTest` 676개 통과, `assembleDebug` 성공. (`android/app/src/test/java/com/fridge/manager/ui/main/Phase130PoliciesTest.kt`)
- **2026-12-15**: **Phase 124 반영(워커·서버)** — 3.46절 신설(워커 9개·서버 단위 1개 추가, 마감 없는 요청 테스트를 기본 마감 기준으로·다이소 해석 테스트를 `MockTransport`로 수정). 워커 CI 테스트 69개, 서버 SQLite·PostgreSQL 각 356개 통과. (`legacy/fastapi-server/tests/test_ai_worker.py`, `legacy/fastapi-server/tests/ai/test_menu_agent_unit.py`, `server/src/config.rs`)
- **2026-12-15**: **Phase 127 반영** — `scripts/e2e_api.py` 리프레시 재사용 검사를 유예 규칙(Phase 76)과 맞춤. 로컬 SQLite 서버(`AI_MENU_MODE=stub`, 새 DB)에서 E2E 73/73 통과(같은 DB로 다시 돌리면 가입 상한 2명 때문에 실패하므로 매번 새 DB 사용). (`scripts/e2e_api.py`)
- **2026-12-15**: **Phase 126 반영** — `Phase123UrlPortTest`에 퍼센트 인코딩 경우 추가(Android 672개 유지), 워커 `test_failure_log_omits_model_output_for_output_validation_errors` 추가(70개). (`android/app/src/test/java/com/fridge/manager/core/network/Phase123UrlPortTest.kt`, `legacy/fastapi-server/tests/test_ai_worker.py`)
- **2026-12-15**: **Phase 123 반영** — 3.45절 신설(`Phase123UrlPortTest` 1개, `Phase116EditSheetPhotoFilesTest` 보강). Android `testDebugUnitTest` 672개, 서버 SQLite·PostgreSQL 각 355개 통과. (`android/app/src/test/java/com/fridge/manager/core/network/Phase123UrlPortTest.kt`, `android/app/src/test/java/com/fridge/manager/core/media/Phase116EditSheetPhotoFilesTest.kt`)
- **2026-12-15**: **Phase 122 반영(문서)** — 2.1절 표 단위 77개·통합 278개(합 355개, `#[test]`·`#[tokio::test]` 수 확인)·마이그레이션 `0001`~`0016`으로 갱신, Phase 115 Android 테스트 수 609개는 브랜치 기준(병합 후 622)으로 표시, Phase 111 서버 테스트 기록 보완. 코드·테스트 변경 없음. (`docs/04-guides/03-testing-strategy.md`)
- **2026-12-15**: **Phase 121 반영(Android)** — 3.44절 신설(7개: `Phase121PoliciesTest` 5, `Phase121AndroidTest` 2), `AuthNetworkTest`·`Phase115PoliciesTest`·`Phase100ExpiryWorkerTest` 갱신. 전체 `testDebugUnitTest` 671개 통과, `assembleDebug`·`assembleRelease` 성공. (`android/app/src/test/java/com/fridge/manager/ui/main/Phase121PoliciesTest.kt`, `android/app/src/test/java/com/fridge/manager/core/notification/Phase121AndroidTest.kt`, `android/app/src/test/java/com/fridge/manager/AuthNetworkTest.kt`, `android/app/src/test/java/com/fridge/manager/ui/main/Phase115PoliciesTest.kt`, `android/app/src/test/java/com/fridge/manager/core/notification/Phase100ExpiryWorkerTest.kt`)
- **2026-12-15**: **Phase 120 반영(Android)** — 3.43절 신설(20개: `Phase120ImageCacheTest` 5, `Phase120ResilientDnsTest` 8, `Phase120ReconnectSyncGateTest` 3, `Phase120DownloadProgressThrottleTest` 4). 전체 `testDebugUnitTest` 664개 통과, `assembleDebug` 성공. (`android/app/src/test/java/com/fridge/manager/core/media/Phase120ImageCacheTest.kt`, `android/app/src/test/java/com/fridge/manager/core/network/Phase120ResilientDnsTest.kt`, `android/app/src/test/java/com/fridge/manager/core/network/Phase120ReconnectSyncGateTest.kt`, `android/app/src/test/java/com/fridge/manager/core/update/Phase120DownloadProgressThrottleTest.kt`)
- **2026-12-15**: **Phase 119 반영(서버·워커)** — 3.42절 신설(서버 8개: `tests/phase119.rs` 4·`ai_py_worker.rs` 3·`ai_menu_api.rs` 1, 워커 2개: `test_ai_worker.py`). SQLite·PostgreSQL 각 355개, 워커 pytest 60개 통과. (`server/tests/phase119.rs`, `server/tests/ai_py_worker.rs`, `server/tests/ai_menu_api.rs`, `legacy/fastapi-server/tests/test_ai_worker.py`)
- **2026-12-15**: **Phase 118 반영(서버)** — 3.41절 신설(3개: `tests/item_lots.rs`), `finished_items_expiry_none_and_quantity_rounding`에 소비 0 활동·메모·`updated_at` 검사 추가. SQLite·PostgreSQL 각 347개 통과. (`server/tests/item_lots.rs`)
- **2026-12-15**: **Phase 117 반영(Android)** — 3.40절 신설(12개: `Phase117PoliciesTest` 9, `Phase117InFlightKeysTest` 3). 전체 `testDebugUnitTest` 644개 통과, `assembleDebug` 성공. (`android/app/src/test/java/com/fridge/manager/ui/main/Phase117PoliciesTest.kt`, `android/app/src/test/java/com/fridge/manager/ui/main/Phase117InFlightKeysTest.kt`)
- **2026-12-15**: **Phase 116 반영(서버·Android)** — 3.39절 신설(서버 2개: `tests/phase116.rs` 1·`text::tests` 1, Android 10개: `Phase116SaveRequestTrackerTest` 6·`Phase116EditSheetPhotoFilesTest` 4). `Phase108PoliciesTest` 사진 저장 기대값을 상한 없음으로 수정. SQLite·PostgreSQL 각 344개, `testDebugUnitTest` 632개 통과, `assembleDebug` 성공. (`server/tests/phase116.rs`, `server/src/text.rs`, `android/app/src/test/java/com/fridge/manager/ui/main/Phase116SaveRequestTrackerTest.kt`, `android/app/src/test/java/com/fridge/manager/core/media/Phase116EditSheetPhotoFilesTest.kt`, `android/app/src/test/java/com/fridge/manager/ui/main/Phase108PoliciesTest.kt`)
- **2026-12-15**: **Phase 115 반영(서버·Android)** — 3.38절 신설(서버 3개: `ai_menu_agent.rs` 2·`ai_menu_api.rs` 1, Android 8개: `Phase115PoliciesTest`). `ensure_fridge_only_menus_raises_422`·`resolved_region_is_truncated_to_120_chars`를 메뉴 1개로 수정(의도 유지). SQLite·PostgreSQL 각 342개, `testDebugUnitTest` 609개(브랜치 기준, 병합 후 622) 통과, `assembleDebug` 성공. (`server/tests/ai_menu_agent.rs`, `server/tests/ai_menu_api.rs`, `server/tests/phase112_ai.rs`, `android/app/src/test/java/com/fridge/manager/ui/main/Phase115PoliciesTest.kt`)
- **2026-12-15**: **Phase 114 반영(Android)** — 3.37절 신설(13개: `Phase114PoliciesTest` 10, `Phase114InFlightIdsTest` 3). 전체 `testDebugUnitTest` 614개 통과, `assembleDebug` 성공. (`android/app/src/test/java/com/fridge/manager/ui/main/Phase114PoliciesTest.kt`, `android/app/src/test/java/com/fridge/manager/ui/main/Phase114InFlightIdsTest.kt`)
- **2026-12-15**: **Phase 113 반영(Android)** — 3.36절 신설(15개: `Phase113PoliciesTest` 13, `Phase113ChunkedMoveTest` 2), `Phase92PoliciesTest` 수량 표기 기대값 수정(`2 개`→`2개`). 전체 `testDebugUnitTest` 601개 통과, `assembleDebug` 성공. (`android/app/src/test/java/com/fridge/manager/ui/main/Phase113PoliciesTest.kt`, `android/app/src/test/java/com/fridge/manager/data/repository/Phase113ChunkedMoveTest.kt`)
- **2026-12-15**: **Phase 112 반영(서버)** — 3.35절 신설(21개: `tests/phase112_ai.rs`). `ai_llm_clients.rs` 스키마 불일치 검사·`ai_menu_agent.rs` 연결 실패 추정치 검사 수정. SQLite·PostgreSQL 각 339개 통과. (`server/tests/phase112_ai.rs`, `server/tests/ai_support/mod.rs`)
- **2026-12-15**: **Phase 111 반영(서버)** — `tests/input_validation.rs` `test_login_failure_after_lock_expiry_counts_from_one`에 계정 잠금 응답의 `details.retry_after_seconds`(14분~15분)·문구 `15분 후` 검사 추가(테스트 수 변화 없음). (`server/tests/input_validation.rs`, Phase 122에서 기록 보완)
- **2026-12-15**: **Phase 111 반영(Android)** — 3.34절 신설(14개: `Phase111PoliciesTest`·`Phase111ValidationErrorMessagesTest`·`Phase111ValidationErrorRepositoryTest`). 전체 `testDebugUnitTest` 586개 통과, `assembleDebug` 성공. (`android/app/src/test/java/com/fridge/manager/ui/main/Phase111PoliciesTest.kt`, `android/app/src/test/java/com/fridge/manager/core/network/Phase111ValidationErrorMessagesTest.kt`, `android/app/src/test/java/com/fridge/manager/data/repository/Phase111ValidationErrorRepositoryTest.kt`)
- **2026-12-15**: **Phase 110 반영(Android)** — 3.33절 신설(10개: `Phase110PoliciesTest`). 전체 `testDebugUnitTest` 572개 통과, `assembleDebug` 성공. (`android/app/src/test/java/com/fridge/manager/ui/main/Phase110PoliciesTest.kt`)
- **2026-12-15**: **Phase 109·108(서버) 반영** — 3.32절 신설(10개: `tests/phase109_text.rs` 8, `text::tests` 2). SQLite·PostgreSQL 각 318개 통과, 기존 테스트 수정 없음. (`server/tests/phase109_text.rs`, `server/src/text.rs`)
- **2026-12-15**: **Phase 108 반영(Android)** — 3.31절 신설(7개: `Phase108PhotoPickRunTest` 4, `Phase108PoliciesTest` 3). 전체 `testDebugUnitTest` 562개 통과, `assembleDebug` 성공. (`android/app/src/test/java/com/fridge/manager/ui/main/Phase108PhotoPickRunTest.kt`, `android/app/src/test/java/com/fridge/manager/ui/main/Phase108PoliciesTest.kt`)
- **2026-12-15**: **Phase 107 반영** — 3.30절 신설(11개: `Phase107NoFreeAiResetTest` 1, `Phase107PoliciesTest` 5, `Phase107ShoppingPurchaseOrderTest` 5). 전체 `testDebugUnitTest` 555개 통과, `assembleDebug` 성공. (`android/app/src/test/java/com/fridge/manager/ui/main/Phase107NoFreeAiResetTest.kt`, `android/app/src/test/java/com/fridge/manager/domain/shopping/Phase107PoliciesTest.kt`, `android/app/src/test/java/com/fridge/manager/data/repository/Phase107ShoppingPurchaseOrderTest.kt`)
- **2026-12-15**: **Phase 106 반영** — 3.29절 신설(13개: `test_phase106_worker_env.py` 5, `test_ampere_watcher.py` 8). 워커 테스트 58개·`scripts/tests` 69개 통과, compose·워크플로 YAML 파싱·`bash -n`. PR 검사에 감시기 경로·`oci==2.194.0` 반영. (`legacy/fastapi-server/tests/test_phase106_worker_env.py`, `scripts/tests/test_ampere_watcher.py`, `.github/workflows/pr-check.yml`)
- **2026-12-15**: **Phase 105 반영** — 3.28절 신설(릴리스 빌드 매핑에서 예외 이름 유지 확인, 매핑 산출물 단계). (`android/app/proguard-rules.pro`, `.github/workflows/deploy-android-apk.yml`)
- **2026-12-15**: **Phase 104 반영(Android)** — 3.27절 신설(7개: `Phase104PoliciesTest` 7). 전체 `testDebugUnitTest` 544개 통과, `assembleDebug` 성공. (`android/app/src/test/java/com/fridge/manager/ui/main/Phase104PoliciesTest.kt`)
- **2026-12-15**: **Phase 103 반영** — 3.26절 신설(18개 추가: `test_check_inbox_hook.py` 8, `test_upload_backup_oci.py` 2, `test_backup_db.py` 4, `test_oci_backup_setup.py` 4). `scripts/tests` 61개 통과(`oci`·`cryptography` 설치 환경, 건너뜀 0). PR 검사에 `oci`·`cryptography` 설치 추가. (`scripts/tests/test_check_inbox_hook.py`, `scripts/tests/test_upload_backup_oci.py`, `scripts/tests/test_backup_db.py`, `scripts/tests/test_verify_backup.py`, `scripts/tests/test_oci_backup_setup.py`, `.github/workflows/pr-check.yml`)
- **2026-12-15**: **Phase 102 반영** — 3.25절 신설(13개: `Phase102PoliciesTest` 5, `Phase102ShoppingSyncTest` 6, `Phase102PurchaseToggleOrderTest` 2), `ShoppingOfflinePurchaseTest` 1개를 새 규칙으로 수정. 전체 `testDebugUnitTest` 537개 통과, `assembleDebug` 성공. (`android/app/src/test/java/com/fridge/manager/domain/shopping/Phase102PoliciesTest.kt`, `android/app/src/test/java/com/fridge/manager/data/repository/Phase102ShoppingSyncTest.kt`, `android/app/src/test/java/com/fridge/manager/ui/main/Phase102PurchaseToggleOrderTest.kt`, `android/app/src/test/java/com/fridge/manager/data/repository/ShoppingOfflinePurchaseTest.kt`)
- **2026-12-15**: **Phase 101 반영** — 3.24절 신설(7개: `Phase101PoliciesTest` 3, `Phase101DiagnosticHintTest` 4). 전체 `testDebugUnitTest` 524개 통과, `assembleDebug` 성공. (`android/app/src/test/java/com/fridge/manager/ui/main/Phase101PoliciesTest.kt`, `android/app/src/test/java/com/fridge/manager/core/network/Phase101DiagnosticHintTest.kt`)
- **2026-12-15**: **Phase 100 반영** — 3.23절 신설(13개: `Phase100PoliciesTest` 9, `Phase100ExpiryWorkerTest` 4). 전체 `testDebugUnitTest` 517개 통과, `assembleDebug` 성공. (`android/app/src/test/java/com/fridge/manager/domain/notification/Phase100PoliciesTest.kt`, `android/app/src/test/java/com/fridge/manager/core/notification/Phase100ExpiryWorkerTest.kt`)
- **2026-12-15**: **Phase 98 반영** — 3.22절 신설(10개: `Phase98PoliciesTest` 9, `Phase98SavedStateTest` 1). 전체 `testDebugUnitTest` 504개 통과, `assembleDebug` 성공. (`android/app/src/test/java/com/fridge/manager/ui/main/Phase98PoliciesTest.kt`, `android/app/src/test/java/com/fridge/manager/ui/main/Phase98SavedStateTest.kt`)
- **2026-12-15**: **Phase 97 반영** — 통합 1개(`phase97_runtime.rs`: APK 응답 gzip 제외·`Content-Length` 유지, JSON 목록은 gzip), 단위 1개(사진 보관 일수 최소 1일). 단위 72개 + 통합 234개 = 306개, SQLite·PostgreSQL 16 각각 통과. `Caddyfile`은 Caddy 2.8.4 `caddy validate`로 확인.
- **2026-12-15**: **Phase 96 반영** — 3.21절 신설(9개: `Phase96PoliciesTest` 5, `Phase96DownloadTest` 4). 전체 `testDebugUnitTest` 494개 통과, `assembleDebug` 성공. (`android/app/src/test/java/com/fridge/manager/core/update/Phase96PoliciesTest.kt`, `android/app/src/test/java/com/fridge/manager/core/update/Phase96DownloadTest.kt`, `android/app/src/test/java/com/fridge/manager/core/update/InAppApkUpdaterTest.kt`)
- **2026-12-15**: **Phase 95 반영** — `health.rs`에 `latest.json` versionCode `0`·`-3`·`3000000000`·`true`를 최신 정보 없음으로 보는지 확인 추가(테스트 수 변화 없음, SQLite·PostgreSQL 16 각각 304개 통과). 배포 워크플로 변경은 YAML 파싱과 셸 조각 로컬 확인.
- **2026-12-15**: **Phase 94 반영** — 3.20절 신설(10개: `Phase94PoliciesTest` 8, `Phase94SavedStateTest` 2). 전체 `testDebugUnitTest` 473개 통과, `assembleDebug` 성공. (`android/app/src/test/java/com/fridge/manager/ui/main/Phase94PoliciesTest.kt`, `android/app/src/test/java/com/fridge/manager/ui/main/Phase94SavedStateTest.kt`)
- **2026-12-15**: **Phase 93 반영** — 3.19절 신설(12개: `Phase93PoliciesTest` 11, `NotificationPreferencesTest` +1). 전체 `testDebugUnitTest` 475개 통과, `assembleDebug` 성공. (`android/app/src/test/java/com/fridge/manager/ui/main/Phase93PoliciesTest.kt`, `android/app/src/test/java/com/fridge/manager/core/datastore/NotificationPreferencesTest.kt`)
- **2026-12-15**: **Phase 92 반영** — 3.18절 신설(16개: `Phase92PoliciesTest` 13, `Phase92ShoppingGoneTest` 3). 전체 `testDebugUnitTest` 463개 통과, `assembleDebug` 성공. (`android/app/src/test/java/com/fridge/manager/ui/main/Phase92PoliciesTest.kt`, `android/app/src/test/java/com/fridge/manager/data/repository/Phase92ShoppingGoneTest.kt`)
- **2026-12-15**: **Phase 91 반영** — 통합 7개(`phase91_hardening.rs`: 본문·배열·쿼리 `%00` NUL 문자 `422 string_pattern_mismatch`(장보기·품목·장소·카테고리·가구·참여·의견·진단·가입·닉네임), 장보기 두 번 삭제 시 두 번째 `404`·`DELETED` 1개, 장보기 수정 시 다른 필드 유지, 행 잠금·카테고리 삭제 중 수정은 기다린 뒤 최신 값으로 계산(구매 체크 유지·삭제된 카테고리 되살리지 않음), 가구 잠금 대기 중 초대 삭제 `404 INVALID_INVITE_CODE`·만료 `INVITE_CODE_EXPIRED`, 사용자당 가구 20개·참여 `409 HOUSEHOLD_LIMIT_REACHED`, 가구당 장보기 500개 `409 SHOPPING_LIMIT_REACHED`), 단위 테스트에 NUL 길이 검사 확인 추가. 동시성 2개는 수정 전 코드로 PostgreSQL에서 실패함을 확인. 단위 71개 + 통합 233개 = 304개, SQLite·PostgreSQL 16 각각 통과.
- **2026-12-15**: **Phase 90 반영** — 통합 4개(`phase90_auth.rs`: 동시에 몰린 틀린 시도 12건 중 5건만 검사·7건 `ACCOUNT_LOCKED`·잠긴 뒤 맞는 비밀번호도 `429`, 상한 직전 성공 시 횟수·잠금 초기화, 해시 차례 대기 초과 `503 AUTH_BUSY`, 가입 마감 시 틀린 코드도 `REGISTRATION_CLOSED`), 단위 2개(운영 설정 범위·보호 장치 끄기 거부와 짧은 워커 토큰 경고, 레이트리밋 버킷별 키 상한·IPv6 /64 묶음). 단위 71개 + 통합 226개 = 297개, SQLite·PostgreSQL 16 각각 통과.
- **2026-12-15**: **Phase 89 반영** — 3.17절 신설(17개: `Phase89TokenTest` 8, `Phase89TokenStorageTest` 4, `Phase89NetworkTest` 4, `NetworkErrorMessagesTest` +1), `TokenCipherTest` 일시 오류 재시도 기대값 갱신. 전체 `testDebugUnitTest` 447개 통과, `assembleDebug` 성공. (`android/app/src/test/java/com/fridge/manager/core/datastore/Phase89TokenTest.kt`, `android/app/src/test/java/com/fridge/manager/core/datastore/Phase89TokenStorageTest.kt`, `android/app/src/test/java/com/fridge/manager/core/network/Phase89NetworkTest.kt`, `android/app/src/test/java/com/fridge/manager/core/network/NetworkErrorMessagesTest.kt`, `android/app/src/test/java/com/fridge/manager/core/datastore/TokenCipherTest.kt`)
- **2026-12-15**: **Phase 88 반영** — 3.16절 신설(26개: `Phase88PoliciesTest` 17, `Phase88PhotoTest` 5, `NotificationPermissionStateTest` +4). 전체 `testDebugUnitTest` 430개 통과, `assembleDebug` 성공. (`android/app/src/test/java/com/fridge/manager/ui/main/Phase88PoliciesTest.kt`, `android/app/src/test/java/com/fridge/manager/core/media/Phase88PhotoTest.kt`, `android/app/src/test/java/com/fridge/manager/domain/notification/NotificationPermissionStateTest.kt`, `android/app/src/test/java/com/fridge/manager/domain/item/AiItemImportTest.kt`)
- **2026-12-15**: **Phase 87 반영** — 워커 `tests/test_ai_worker.py` 25개 추가·3개 갱신(토큰 없는 로컬 루프백 허용·비루프백 `401`, `is_loopback_host`, OpenAI 재시도 `0`·제한 시간 여유, 콜백 축소, Gemini 시도마다 마감 확인·제한 시간 축소, 다이소 제한 시간·마감 예외, `503 WORKER_BUSY`, `Content-Length`·분할 전송 `413`, 잘못된 `Content-Length` `400`, 요청 시각 기준 마감). CI와 같은 선택(`tests/**/test_*worker*.py`) 53개 통과, `ruff check .` 통과. 전체 `pytest` 276개 통과·1개 건너뜀(`test_web_prototype_served`는 `legacy/web-proto` 경로가 없어 이번 변경 전부터 실패).
- **2026-12-15**: **Phase 86 반영** — 통합 2개(`inventory_locations_items.rs` `phase86_location_sort_order_cascade_keeps_history_last_location`, `ai_py_worker.rs` `worker_crash_records_estimate_and_hint_is_not_exposed`), 워커 전송 오류 테스트에 `sent` 필드 반영. 단위 69개 + 통합 222개 = 291개, SQLite·PostgreSQL 16 각각 통과.
- **2026-12-15**: **Phase 85 반영** — 통합 3개(`ai_menu_api.rs` `interrupted_jobs_failed_on_startup_and_detail_reaps_stale`·`failed_job_message_omits_provider_error_text`, `ai_menu_agent.rs` `synthesis_timeout_records_reservation_estimate`). 단위 69개 + 통합 220개 = 289개, SQLite·PostgreSQL 16 각각 통과.
- **2026-12-15**: **Phase 84 반영** — 3.15절 신설(17개: `Phase84PoliciesTest` 12, `LoginHouseholdCheckAndCategoryGuardTest` 5). 전체 `testDebugUnitTest` 404개 통과, `assembleDebug` 성공. (`android/app/src/test/java/com/fridge/manager/ui/main/Phase84PoliciesTest.kt`, `android/app/src/test/java/com/fridge/manager/data/repository/LoginHouseholdCheckAndCategoryGuardTest.kt`)
- **2026-12-15**: **Phase 83 반영** — 통합 3개(`phase83_hardening.rs`: 월별 통계 오래된 달, 사진 원자 저장·본문 오류 `400`·크기 초과 `413`, 카테고리 확인 공유 잠금이 배타 잠금을 막음(PostgreSQL)). 단위 69개 + 통합 217개 = 286개, SQLite·PostgreSQL 16 각각 통과.
- **2026-12-15**: **Phase 82 반영** — 3.14절 신설(14개: `ShoppingOfflinePurchaseTest` 3, `MoveToInventorySnapshotTest` 5, `FeedbackDraftTest` 3, `DiagnosticLogStoreTest` 3). 전체 `testDebugUnitTest` 387개 통과, `assembleDebug` 성공. (`android/app/src/test/java/com/fridge/manager/data/repository/ShoppingOfflinePurchaseTest.kt`, `android/app/src/test/java/com/fridge/manager/domain/shopping/MoveToInventorySnapshotTest.kt`, `android/app/src/test/java/com/fridge/manager/domain/feedback/FeedbackDraftTest.kt`, `android/app/src/test/java/com/fridge/manager/core/diagnostics/DiagnosticLogStoreTest.kt`)
- **2026-12-15**: **Phase 81 반영** — 단위 1개(`maintenance_tests::maintenance_path_rules`), 통합 1개(`health.rs` `maintenance_mode_blocks_api_except_health_and_releases`) 추가, `health_reports_db_and_release_info`·`health_parses_version_code_like_python_int`에 APK 파일·파일 이름 조건 반영, `members_list_remove_and_leave`에 내보낸 구성원 재참여 `404` 확인. 단위 69개 + 통합 214개 = 283개, SQLite·PostgreSQL 16 각각 통과. 이름 변경 잠금 안 재확인은 순서대로 보내는 테스트로는 재현되지 않아(추출기에서 먼저 막힘) 코드 검토로 확인.
- **2026-12-15**: **Phase 80 반영** — 통합 1개(`inventory_locations_items.rs` `phase80_location_delete_icon_default_category_and_move_rules`). 단위 68개 + 통합 213개 = 281개, SQLite·PostgreSQL 16 각각 통과.
- **2026-12-15**: **Phase 79 반영** — 3.13절 신설(26개: `QuantityRoundingTest` 7, `ItemEditRequestTest` 9, `Phase79DraftAndAdjustTest` 10, 모두 순수 JVM). 전체 `testDebugUnitTest` 373개 통과, `assembleDebug` 성공. (`android/app/src/test/java/com/fridge/manager/domain/item/QuantityRoundingTest.kt`, `android/app/src/test/java/com/fridge/manager/ui/components/ItemEditRequestTest.kt`, `android/app/src/test/java/com/fridge/manager/ui/main/Phase79DraftAndAdjustTest.kt`)
- **2026-12-15**: **Phase 78 반영** — 통합 1개(`item_lots.rs` `finished_items_expiry_none_and_quantity_rounding`) 추가, 폐기된 품목의 묶음 폐기 재시도 기대 오류를 `ITEM_NOT_ACTIVE`로 갱신. Android `StaleRefreshAndFollowUpSyncTest`에 `consumeOfItemFinishedElsewhereRefreshesListAndRethrows` 1개(전체 347개). 단위 68개 + 통합 212개 = 280개, SQLite·PostgreSQL 16 각각 통과.
- **2026-12-15**: **Phase 77 반영** — 3.12절 신설(14개: `TokenRefresherTest` 4, `LogoutTokenRefreshTest` 1, `AppUpdateDecisionTest` 5, `InAppApkUpdaterTest` 4). 전체 `testDebugUnitTest` 346개 통과, `assembleDebug` 성공. (`android/app/src/test/java/com/fridge/manager/core/network/TokenRefresherTest.kt`, `android/app/src/test/java/com/fridge/manager/data/repository/LogoutTokenRefreshTest.kt`, `android/app/src/test/java/com/fridge/manager/data/repository/AppUpdateDecisionTest.kt`, `android/app/src/test/java/com/fridge/manager/core/update/InAppApkUpdaterTest.kt`)
- **2026-12-15**: **Phase 76 반영** — 통합 2개(`auth_security.rs` `test_refresh_retry_after_lost_response_reissues_tokens`, `test_refresh_retry_is_not_allowed_after_logout_or_grace`) 추가, 유예 0초를 전제로 한 기존 테스트 2개는 유예 0초를 명시, `auth_households.rs` 회전 테스트는 후속 토큰을 쓴 뒤 재사용 거부로 갱신. 단위 68개 + 통합 211개 = 279개, SQLite·PostgreSQL 16 각각 통과.
- **2026-12-15**: **Phase 75 반영** — 3.6절에 15개 추가(순수 JVM 10개, Robolectric 5개). 전체 `testDebugUnitTest` 332개 통과, `assembleDebug` 성공. (`android/app/src/test/java/com/fridge/manager/domain/notification/`, `android/app/src/test/java/com/fridge/manager/core/notification/`, `android/app/src/test/java/com/fridge/manager/core/datastore/NotificationPreferencesTest.kt`)
- **2026-12-15**: **Phase 74 반영** — `test_backup_db.py` 5개 추가(`scripts/tests` 43개 통과·6개 건너뜀). 배포 원격 스크립트는 워크플로에서 추출해 `bash -n`·shellcheck로 확인.
- **2026-12-15**: **Phase 73 반영** — Android `MissingShoppingMessageTest` 3개(3.11절), 서버 `ai_menu_api.rs` 종단 테스트에 부족 재료 중복 건너뛰기 확인 추가(통합 테스트 수 변화 없음).
- **2026-12-15**: **Phase 72 반영** — 3.11절 신설(`ActionGuardsTest` 6개, 순수 JVM). 전체 `testDebugUnitTest` 314개 통과, `assembleDebug` 성공. (`android/app/src/test/java/com/fridge/manager/ui/main/ActionGuardsTest.kt`)
- **2026-12-15**: **Phase 71 반영** — 통합 1개(`diagnostics_api.rs` `daily_submission_limit_per_user_and_kind`) 추가, `health.rs` CORS 테스트 2개는 자격 증명 헤더 확인으로 갱신. 단위 68개 + 통합 209개 = 277개, SQLite·PostgreSQL 16 각각 통과.
- **2026-12-15**: **Phase 68·70 반영** — 단위 2개(`dropped_context_releases_held_reservations`, `revision_names_fit_alembic_version_column`) 추가·`html_unescape` 한글 제목 사례 보강, 통합 1개(`ai_menu_api.rs` `pipeline_panic_marks_job_failed_sync_and_async`). 단위 68개 + 통합 208개 = 276개, SQLite·PostgreSQL 16 각각 통과. 리비전 이름이 `VARCHAR(32)`를 넘으면 SQLite는 통과하고 PostgreSQL만 실패하므로 길이 단위 테스트로 막음.
- **2026-12-15**: **Phase 69 반영** — 3.10절 신설(`HouseholdSyncGuardTest` 4개 순수 JVM, `StaleRefreshAndFollowUpSyncTest` 4개 Robolectric). 이번 작업 환경에서는 Robolectric 파일이 캐시에 있어 전체 `testDebugUnitTest` 308개가 통과했고 `assembleDebug` 성공. (`android/app/src/test/java/com/fridge/manager/data/repository/`)
- **2026-12-14**: **Phase 66 반영** — 워커 `tests/test_ai_worker.py` 7개 추가(마감 초과 시 `504 AI_TIMEOUT`·사용량 포함·이후 호출 없음, `deadline_seconds` 검증 등, 28개 통과), Rust `config.rs` 워커 제한 시간 보정 단위 테스트 1개·요청 본문 `deadline_seconds` 확인. Phase 65와 합친 상태에서 단위 66개 + 통합 207개 = 273개, SQLite·PostgreSQL 16 각각 통과.
- **2026-12-14**: **Phase 65 반영** — `auth_security.rs`에 `test_refresh_reuse_waits_for_in_flight_rotation`(PostgreSQL 전용, 미커밋 회전 중 재사용 → 새 토큰도 폐기), `config.rs` 단위 테스트 `production_rejects_unsupported_jwt_algorithm` 추가. 단위 65개 + 통합 207개 = 272개, SQLite·PostgreSQL 16 각각 통과.
- **2026-12-14**: **Phase 62·63 병합 확인** — `media_uploads.rs`에 `cascade_location_delete_locks_items_before_media_uploads` 1개 추가(품목 행을 쥔 트랜잭션이 키 기록을 잠그는 사이 연쇄 삭제 실행, PostgreSQL 전용). 단위 64개 + 통합 206개 = 270개, SQLite·PostgreSQL 16 각각 통과.
- **2026-12-14**: **Phase 63 반영** — `concurrency.rs` 4개(반대 순서 `냉장고에 넣기`, 카테고리 삭제·`냉장고에 넣기`, 품목 이동·장소 연쇄 삭제, 잠금 만료 뒤 동시 로그인 실패). 통합 194 → 198개, 단위 64개 포함 SQLite·PostgreSQL 16 각 262개 통과. (`server/tests/concurrency.rs`)
- **2026-12-14**: **Phase 62 반영** — `media_uploads.rs` 7개 추가(앱 흐름·연결 전 재업로드·연결 후 `409`, 미발급 `404`·다른 구성원 `403`·만료 `410`·업로드 전 연결 `400`·종류 불일치, 다른 품목 키 재사용 `409`, 교체·삭제·품목 삭제 시 기록·파일 정리, 미사용 키 정리, `0014` 백필(공유 키 포함), 사진 정리 대상 선택 뒤 사진이 바뀐 경우(PostgreSQL 행 잠금으로 재현)), `inventory_locations_items.rs` 사진 테스트를 지운 키 재업로드 `404`로 수정. 단위 64개 + 통합 201개 = 265개, SQLite·PostgreSQL 16 각각 통과. (`server/tests/media_uploads.rs`, `server/tests/inventory_locations_items.rs`)
- **2026-12-14**: **Phase 64 반영** — 3.9절 신설(`PendingPurchaseVaultTest` 10개, `SessionEventsTest` 5개, `AuthNetworkTest` 만료 신호 테스트 교체, `LogoutPendingFlushTest` +2). 순수 JVM 15개는 컴파일된 클래스로 직접 실행해 통과, Robolectric 테스트와 전체 `testDebugUnitTest`는 작업 환경의 Maven Central `429`로 미실행(CI에서 확인). `assembleDebug`·`compileDebugUnitTestKotlin` 성공. (`android/app/src/test/java/com/fridge/manager/core/datastore/`, `android/app/src/test/java/com/fridge/manager/data/repository/`, `android/app/src/test/java/com/fridge/manager/AuthNetworkTest.kt`)
- **2026-12-14**: **Phase 59·60 병합 확인** — `concurrency.rs`에 기본 카테고리 첫 생성 동시 조회 테스트 1개 추가. 합친 상태에서 단위 64개 + 통합 194개 = 258개, SQLite·PostgreSQL 16 각각 통과.
- **2026-12-14**: **Phase 60 반영** — `concurrency.rs` 3개(보관 장소 `restrict` 삭제·품목 등록 동시 요청, 반대 방향 상위 장소 동시 이동, 같은 이름 카테고리 동시 생성), `inventory_hardening.rs` 1개(변경 없는 `PATCH` 활동 기록 제외). 통합 테스트 183 → 187개, SQLite·PostgreSQL 각 251개 통과. (`server/tests/concurrency.rs`, `server/tests/inventory_hardening.rs`)
- **2026-12-14**: **Phase 59 반영** — `household_ownership.rs` 6개 추가(혼자 남은 방장 탈퇴 시 초대 코드 삭제·참여 거부, 방장 없는 가구 참여 `409`, 방장 넘기기 후 탈퇴·활동 기록, 넘기기 오류, 탈퇴 ↔ 참여 동시 요청, 넘기기 동시 요청). 2.1절 개수 갱신(단위 64개 + 통합 189개 = 253개, SQLite·PostgreSQL 16 모드 각각 통과). (`server/tests/household_ownership.rs`)
- **2026-12-14**: **Phase 61 반영** — 3.8절 신설(`PhotoSizingTest` 14개: `inSampleSize` 계산, EXIF 방향 → 회전·반전, 용량 초과 시 크기 축소 반복). 컴파일된 클래스로 직접 실행해 기존 `ImageCompressorTest`와 함께 17개 통과, 전체 `testDebugUnitTest`는 작업 환경의 Maven Central `429`로 미실행(CI에서 확인). `assembleDebug`·`compileDebugUnitTestKotlin` 성공. (`android/app/src/main/java/com/fridge/manager/core/media/PhotoSizing.kt`, `android/app/src/test/java/com/fridge/manager/core/media/PhotoSizingTest.kt`)
- **2026-12-14**: **Phase 57 CI 실패 수정** — `test_backup_db.py`가 CI에서 간헐 실패하던 원인(스크립트의 `pipefail` + `grep -q` SIGPIPE 경합)을 스크립트에서 제거. 테스트 변경 없음. (`scripts/backup_db.sh`, `scripts/verify_backup.sh`)
- **2026-12-14**: **Phase 56 반영** — `ai_menu_api.rs` 3개(작업 전체 제한 시간 초과 시 `FAILED`·`504 AI_TIMEOUT`·진행 중 예약 추정치 기록, 정리된 작업에 늦게 도착한 결과 미저장 `AI_JOB_STALE`, 주기 정리 작업에서 모든 가구의 멈춘 작업 정리), `ai_py_worker.rs` 1개(워커 시간 초과 시 `TIMEOUT_ESTIMATE` 기록, 연결 실패는 미기록), `inventory_hardening.rs` 1개(트리거로 DB 갱신을 실패시켜 사진 파일·키 유지 확인 후 정상 정리), 단위 2개(`config.rs` 제한 시간 보정, `quota.rs` 미해제 예약 정산) 추가. 2.1절 개수 갱신(단위 64개 + 통합 183개 = 247개, SQLite·PostgreSQL 16 모드 각각 통과). 가짜 LLM에 지연·대기(`delay`·`gate`) 추가. (`server/tests/ai_menu_api.rs`, `server/tests/ai_py_worker.rs`, `server/tests/inventory_hardening.rs`, `server/tests/ai_support/mod.rs`)
- **2026-12-14**: **Phase 57 반영** — `scripts/tests/test_backup_db.py` 10개 추가(가짜 `docker`로 백업 실패 경로 확인, `scripts/tests` 전체 38개 통과·6개 건너뜀). 4.2절에 개수와 배포 원격 스크립트·`compose.prod.yml` 확인 방법 추가. (`scripts/tests/test_backup_db.py`)
- **2026-12-14**: **Phase 55 반영** — 3.7절 신설(`AppDatabaseSchemaTest` 2개, `LogoutPendingFlushTest` 4개, `LogoutPendingDecisionTest` 4개), Room 스키마 JSON 보관·`room-testing` 단위 테스트 의존성 추가. 순수 JVM 4개는 컴파일된 클래스로 직접 실행해 통과, Robolectric 6개와 전체 `testDebugUnitTest`는 작업 환경의 Maven Central `429`로 미실행(CI에서 확인). `assembleDebug`·`compileDebugUnitTestKotlin` 성공. (`android/app/build.gradle.kts`, `android/app/schemas/`, `android/app/src/test/java/com/fridge/manager/core/database/AppDatabaseSchemaTest.kt`, `android/app/src/test/java/com/fridge/manager/data/repository/LogoutPendingFlushTest.kt`, `android/app/src/test/java/com/fridge/manager/domain/shopping/LogoutPendingDecisionTest.kt`)
- **2026-12-14**: **Phase 52 반영** — 3.6절 신설(`ExpiryAlertScheduleTest` 12개, `NotificationPermissionStateTest` 6개, `ExpiryCheckSchedulerTest` 5개). 순수 JVM 18개 통과, `ExpiryCheckSchedulerTest`와 전체 `testDebugUnitTest`는 작업 환경의 Maven Central `429`로 미실행(CI에서 확인). (`android/app/src/test/java/com/fridge/manager/domain/notification/`, `android/app/src/test/java/com/fridge/manager/core/notification/ExpiryCheckSchedulerTest.kt`, `android/app/build.gradle.kts`)
- **2026-12-14**: **Phase 54 반영** — `inventory_hardening.rs` 2개(과거 달에 소비·폐기한 품목에 사진 정리·카테고리 삭제·보관 장소 `move` 삭제·완료 품목 수정 후 월별 통계 불변, `0013` 백필), `input_validation.rs` 1개(소비·묶음 소비·개봉 수량 반올림·상한) 추가. 2.1절 개수 갱신(단위 62개 + 통합 178개 = 240개, SQLite·PostgreSQL 16 모드 각각 통과), DB 호환성 마이그레이션 범위 `0013`까지. (`server/tests/inventory_hardening.rs`, `server/tests/input_validation.rs`)
- **2026-12-14**: **Phase 53 반영** — 3.5절 신설(`RunCatchingCancellableTest` 5개, `KstTodayTest` 3개, `NetworkErrorMessagesTest` +5, `AuthNetworkTest` +4, `OfflineCacheFallbackTest` +1). 컴파일만 확인, 실행은 Maven Central `429`로 로컬 미실시(CI 확인 필요, 예상 236개). (`android/app/src/test/java/com/fridge/manager/`)
- **2026-12-14**: **Phase 50·51 병합 확인** — 두 작업을 합친 상태에서 `cargo fmt`·`clippy -D warnings` 통과, `cargo test` SQLite·PostgreSQL 16 각 237개 통과(Phase 48 기준 227개 + `input_validation.rs` 6개 + `concurrency.rs` 4개).
- **2026-12-14**: **Phase 51 반영** — 2.2·2.3절에 동시 요청 테스트 `concurrency.rs` 4개 추가. SQLite·PostgreSQL 각 231개 통과. (`server/tests/concurrency.rs`)
- **2026-12-14**: **Phase 50 반영** — 2.3절에 `input_validation.rs`(6개) 추가, 2.1절 개수를 현재 기준으로 갱신(단위 62개 + 통합 171개 = 233개, SQLite·PostgreSQL 16 모드 각각 통과). (`server/tests/input_validation.rs`)
- **2026-12-14**: **Phase 47 반영** — 3.4절에 `ReconnectSyncTest` 5개 추가. `testDebugUnitTest` 218개 통과. (`android/app/src/test/java/com/fridge/manager/core/network/ReconnectSyncTest.kt`)
- **2026-12-14**: **Phase 46 반영** — 3.4절 신설(`ShoppingOfflinePurchaseTest` 9개: 오프라인 구매 체크 대기·재전송). `testDebugUnitTest` 213개 통과. (`android/app/src/test/java/com/fridge/manager/data/repository/ShoppingOfflinePurchaseTest.kt`)
- **2026-12-14**: **Phase 44 PR Check 워크플로 반영** — 4.2절에 `pr-check.yml` 추가. (`docs/04-guides/03-testing-strategy.md`, `.github/workflows/pr-check.yml`)
- **2026-12-14**: **Phase 43 오프라인·지연 Room 캐시 폴백 테스트 추가** — 3.3절 신설(Robolectric + 메모리 Room + MockWebServer, 10개). (`docs/04-guides/03-testing-strategy.md`, `android/app/src/test/java/com/fridge/manager/data/repository/OfflineCacheFallbackTest.kt`)
- **2026-12-13**: **Phase 39 Android 클라이언트 계약 E2E 추가** — 4.6절 신설(앱 원본 `ApiService`·DTO를 JVM에서 컴파일해 서버 호출, 86개 검증, SQLite·PostgreSQL 86/86 통과). (`docs/04-guides/03-testing-strategy.md`, `tools/android-api-contract/`)
- **2026-12-10**: **Phase 34 배포 전 리허설 절차 추가** — 4.5절 신설(운영 DB 복제본 + 임시 Rust 서버 기반 API E2E 57개, 운영 읽기 전용 스모크, 정리 절차), CORS 와일드카드 회귀 테스트(`server/tests/health.rs`). (`docs/04-guides/03-testing-strategy.md`, `server/tests/health.rs`)
- **2026-12-09**: **Phase 26 Python AI 워커 테스트 반영** — 2.7절 신설(워커 pytest `tests/test_ai_worker.py`: 헬스·토큰 `401`·요청/응답·오류 `details.usage` 계약 / Rust 가짜 워커 HTTP 서버 테스트: 위임·사용량 기록·`fast` 폴백·비폴백 오류·`/status` 실효값), 4.2절 CI `worker-test` Job(`ruff` + 워커 pytest, `deploy` 선행 조건) 추가. (`docs/04-guides/03-testing-strategy.md`, `.github/workflows/deploy-server.yml`, `legacy/fastapi-server/tests/test_ai_worker.py`)
- **2026-12-09**: **Phase 25 백엔드 Rust 전환 반영** — 백엔드 테스트를 `cargo test`(단위 55개 + 통합 140개 = 195개, SQLite/`TEST_PG_URL` PostgreSQL 모드) 기준으로 재작성, AI 파이프라인 테스트를 fast/stub 구조로 축소(LangGraph/DeepAgents 계층 삭제), FastAPI ↔ Rust 차등 비교 하네스(`scripts/parity_check.py`, 533/554 일치·허용 차이 21건) 및 CI(`cargo fmt`/`clippy`/`test` + PostgreSQL 서비스) 반영. (`docs/04-guides/03-testing-strategy.md`, `server/tests/`, `scripts/parity_check.py`, `.github/workflows/deploy-server.yml`)
- **2026-12-06**: CI에 **Release APK 에뮬레이터 스모크 게이트**(실제 서명 Release APK 설치·부팅·Logcat 무크래시·UI 렌더링 검증 후 통과 시에만 배포) 및 `fridge-manager-latest.apk` 승격 분리 정책 반영. (`docs/04-guides/03-testing-strategy.md`)
- **2026-11-30**: 백엔드 테스트 디렉토리 구조를 실제 `server/tests/`에 맞춰 현행화하고, **섹션 2.4 AI 파이프라인(`LangGraph` + `DeepAgents`) 4계층 테스트 구조(Tier 1 단위 · Tier 2 그래프/조립 · Tier 3 Tool-Calling 리플레이 · Tier 4 Live AI 스모크/Eval)** 및 DI 경계·실행 명령 규칙 신설. (`docs/04-guides/03-testing-strategy.md`)
