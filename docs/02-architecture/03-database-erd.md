# 03. 데이터베이스 설계 (DB 벤더 중립 ERD 및 호환성 가이드)

> **상태**: 초안 (Draft)  
> **최종 수정일**: 2026-12-18  
> **관련 문서**: [전체 시스템 아키텍처](./01-system-architecture.md), [보관 장소 및 재고 명세](../03-features/02-storage-and-inventory.md), [장보기 리스트 명세](../03-features/04-shopping-list.md), [AI 오늘의 메뉴 추천 명세](../03-features/05-ai-menu-recommendation.md)

---

## 1. DB 벤더 중립 설계 원칙

본 스키마는 **PostgreSQL**(운영: VM 내 Docker / Supabase)과 **SQLite**(개발·테스트)에서 동일한 애플리케이션 코드로 동작하도록 설계합니다. (Phase 25 Rust 서버 전환으로 **Oracle Autonomous Database 지원은 종료**되었습니다. 아래 Oracle 관련 원칙은 기존 스키마가 벤더 중립적으로 설계된 배경으로 남겨 둡니다.)

1. **ANSI SQL 표준 타입 사용**: 특정 벤더 전용 타입(`VARCHAR2`, `NUMBER`, `JSONB`, `UUID` 전용 함수 등)에 직접 의존하지 않습니다. 스키마는 기존 Alembic(SQLAlchemy 2.0 추상 타입) 마이그레이션에서 생성된 DDL을 DB별 SQL 파일(`server/migrations/{postgres,sqlite}/`)로 이식해 관리합니다.
2. **표준 계층 쿼리 사용**: 자유 트리 보관 장소 조회 시 Oracle 전용 `CONNECT BY` 대신 Oracle과 PostgreSQL 모두 지원하는 **ANSI 표준 `WITH RECURSIVE` CTE** (또는 가구 단위 전체 노드 조회 후 애플리케이션 메모리 트리 조립)를 사용합니다.
3. **식별자 네이밍**: 모든 테이블명과 컬럼명은 소문자 `snake_case`를 사용하며, Oracle/PostgreSQL 양쪽의 예약어(`user`, `group`, `order`, `level`, `date` 등)를 피합니다.

---

## 2. 논리 ERD (ANSI SQL 표준 타입 기준)

```mermaid
erDiagram
    users ||--o{ social_accounts : "links"
    users ||--o{ refresh_tokens : "owns"
    users ||--o{ idempotency_keys : "dedupes creates"
    users ||--o{ household_members : "joins"
    households ||--o{ household_members : "has"
    households ||--o{ invite_codes : "issues"
    households ||--o{ storage_locations : "contains"
    households ||--o{ household_categories : "defines"
    storage_locations ||--o{ storage_locations : "parent_of (tree)"
    storage_locations ||--o{ items : "stores"
    items ||--o{ item_lots : "has lots"
    households ||--o{ media_uploads : "issues photo keys"
    items |o--o{ media_uploads : "claims"
    households ||--o{ items : "owns"
    households ||--o{ shopping_items : "plans"
    users ||--o{ shopping_items : "purchases"
    households ||--o{ activity_logs : "records"
    users ||--o{ activity_logs : "performs"

    users {
        BIGINT id PK
        VARCHAR username UK
        VARCHAR password_hash
        VARCHAR nickname
        VARCHAR email
        INTEGER failed_login_attempts
        TIMESTAMPTZ locked_until
        TIMESTAMPTZ created_at
        TIMESTAMPTZ updated_at
    }

    social_accounts {
        BIGINT id PK
        BIGINT user_id FK
        VARCHAR provider
        VARCHAR provider_user_id
        TIMESTAMPTZ created_at
    }

    refresh_tokens {
        BIGINT id PK
        BIGINT user_id FK
        VARCHAR token_hash
        TIMESTAMPTZ expires_at
        TIMESTAMPTZ revoked_at
        TIMESTAMPTZ created_at
        BIGINT replaced_by_id
    }

    households {
        BIGINT id PK
        VARCHAR name
        BIGINT created_by FK
        TIMESTAMPTZ created_at
    }

    household_members {
        BIGINT id PK
        BIGINT household_id FK
        BIGINT user_id FK
        VARCHAR role
        TIMESTAMPTZ joined_at
    }

    invite_codes {
        BIGINT id PK
        BIGINT household_id FK
        VARCHAR code UK
        BIGINT created_by FK
        TIMESTAMPTZ expires_at
        INTEGER max_uses
        INTEGER used_count
        TIMESTAMPTZ created_at
    }

    storage_locations {
        BIGINT id PK
        BIGINT household_id FK
        BIGINT parent_id FK
        VARCHAR name
        VARCHAR storage_type
        VARCHAR icon
        INTEGER sort_order
        TIMESTAMPTZ created_at
        TIMESTAMPTZ updated_at
    }

    household_categories {
        BIGINT id PK
        BIGINT household_id FK
        VARCHAR code
        VARCHAR name
        VARCHAR icon
        VARCHAR color_hex
        INTEGER sort_order
        BOOLEAN is_default
        TIMESTAMPTZ created_at
        TIMESTAMPTZ updated_at
    }

    items {
        BIGINT id PK
        BIGINT household_id FK
        BIGINT location_id FK
        VARCHAR name
        VARCHAR category
        DECIMAL quantity
        DECIMAL initial_quantity
        VARCHAR unit
        DATE expiry_date
        VARCHAR expiry_type
        VARCHAR status
        VARCHAR memo
        VARCHAR detail_image_key
        VARCHAR thumb_image_key
        BIGINT created_by FK
        BIGINT updated_by FK
        TIMESTAMPTZ created_at
        TIMESTAMPTZ updated_at
        TIMESTAMPTZ finished_at
    }

    item_lots {
        BIGINT id PK
        BIGINT item_id FK
        BIGINT household_id FK
        DECIMAL quantity
        DECIMAL initial_quantity
        DATE expiry_date
        DATE opened_at
        VARCHAR memo
        VARCHAR status
        BIGINT created_by FK
        TIMESTAMPTZ created_at
        TIMESTAMPTZ updated_at
    }

    idempotency_keys {
        BIGINT id PK
        BIGINT user_id FK
        VARCHAR scope
        VARCHAR idempotency_key
        VARCHAR request_hash
        INTEGER status_code
        VARCHAR content_type
        TEXT response_body
        TIMESTAMPTZ created_at
        TIMESTAMPTZ completed_at
    }

    media_uploads {
        VARCHAR key PK
        BIGINT household_id FK
        BIGINT issued_by FK
        TIMESTAMPTZ issued_at
        TIMESTAMPTZ expires_at
        TIMESTAMPTZ uploaded_at
        BIGINT claimed_item_id FK
    }

    activity_logs {
        BIGINT id PK
        BIGINT household_id FK
        BIGINT actor_user_id FK
        VARCHAR entity_type
        BIGINT entity_id
        VARCHAR action_type
        TEXT detail_json
        TIMESTAMPTZ created_at
    }

    shopping_items {
        BIGINT id PK
        BIGINT household_id FK
        VARCHAR name
        VARCHAR category
        DECIMAL quantity
        VARCHAR unit
        VARCHAR memo
        BOOLEAN is_purchased
        BIGINT purchased_by FK
        TIMESTAMPTZ purchased_at
        BIGINT created_by FK
        BIGINT updated_by FK
        TIMESTAMPTZ created_at
        TIMESTAMPTZ updated_at
    }

    households ||--o{ ai_usage_logs : "consumes"
    menu_recommendations ||--o{ ai_usage_logs : "records"

    ai_usage_logs {
        BIGINT id PK
        BIGINT household_id FK
        BIGINT recommendation_id FK
        VARCHAR provider
        VARCHAR model_name
        VARCHAR task_role
        INTEGER input_tokens
        INTEGER output_tokens
        INTEGER total_tokens
        INTEGER search_calls
        TIMESTAMPTZ created_at
    }

    households ||--o| household_menu_preferences : "avoids"
    households ||--o{ menu_cooked_events : "cooked"
    menu_recommendations ||--o{ menu_cooked_events : "from"
    households ||--o{ menu_feedback : "rates"
    menu_recommendations ||--o{ menu_feedback : "from"

    household_menu_preferences {
        BIGINT household_id PK, FK
        TEXT avoid_ingredients
        TIMESTAMPTZ updated_at
        BIGINT updated_by FK
    }

    menu_cooked_events {
        BIGINT id PK
        BIGINT household_id FK
        BIGINT recommendation_id FK
        INTEGER menu_index
        VARCHAR menu_title
        VARCHAR title_key
        DATE cooked_date
        BIGINT cooked_by FK
        TIMESTAMPTZ cooked_at
    }

    menu_feedback {
        BIGINT id PK
        BIGINT household_id FK
        BIGINT recommendation_id FK
        INTEGER menu_index
        VARCHAR menu_title
        VARCHAR title_key
        VARCHAR dish_type
        VARCHAR rating
        BIGINT rated_by FK
        TIMESTAMPTZ created_at
        TIMESTAMPTZ updated_at
    }
```

---

## 3. 논리 타입 ↔ PostgreSQL / SQLite 타입 매핑

| 논리 타입 | (레거시) SQLAlchemy 2.0 정의 | PostgreSQL / Supabase | SQLite (개발·테스트) |
|---|---|---|---|
| **PK Identity** | `BigInteger` + `Identity()` | `BIGINT GENERATED BY DEFAULT AS IDENTITY` | `INTEGER PRIMARY KEY` (rowid 자동 증가) |
| **문자열** | `String(n)` | `VARCHAR(n)` | `VARCHAR(n)` |
| **수량(소수점)** | `Numeric(10, 2)` | `NUMERIC(10, 2)` | `NUMERIC(10, 2)` |
| **날짜** | `Date` | `DATE` | `DATE` |
| **타임스탬프(UTC)** | `DateTime(timezone=True)` | `TIMESTAMPTZ` | `DATETIME` |
| **JSON 이력** | `JSON` (또는 `Text` + 직렬화) | `JSON` / `TEXT` | `JSON` / `TEXT` |

> [!NOTE]
> 레거시 Alembic은 SQLite에서 `0005`~`0007` 테이블 PK를 `id BIGINT`로 생성해 자동 증가가 되지 않았습니다. Rust 서버의 SQLite 마이그레이션은 이를 `INTEGER`(rowid 별칭)로 보정했으며, PostgreSQL 스키마는 Alembic 결과와 동일합니다(`pg_dump -s` 비교 확인).

> [!NOTE]
> **빈 문자열(`""`) 정규화**: (Oracle 호환을 위해 도입된 규칙으로) 빈 문자열과 `NULL`의 의미를 통일하기 위해 백엔드 요청 검증 단계에서 공백/빈 문자열 선택 필드(`memo`, `icon` 등)는 일괄 `None`(`NULL`)으로 정규화합니다.

---

## 4. 주요 테이블 상세 및 자유 트리 조회 전략

### 4.1 `users` / `social_accounts` / `refresh_tokens`
- `users`: 자체 로그인용 `username`(64자, 유니크, Nullable), `password_hash`(255자, `scrypt` 솔트 해시, Nullable), `failed_login_attempts`(기본 0), `locked_until`(TIMESTAMPTZ, Nullable) 포함.
- `social_accounts`: `(provider, provider_user_id)` 복합 유니크 제약(로컬 체험 로그인 `DEV` 및 레거시 호환용으로 테이블 유지).
- `refresh_tokens`: SHA-256 해시(`token_hash`) 저장, 로그아웃/회전 시 `revoked_at` 기록. **Phase 76**: 회전 시 `replaced_by_id`(후속 토큰 id, Nullable, 마이그레이션 `0016_add_refresh_replaced_by`) 기록 — 회전 응답 유실 후 재시도(유예 시간 안·후속 토큰 살아 있음)만 재발급하고, 로그아웃·전체 폐기로 폐기된 토큰은 이 값이 없어 재발급하지 않음.
  - **보존 (Phase 48)**: 갱신할 때마다 새 행이 생기고 이전 행은 폐기 표시만 됩니다. 만료(`expires_at`) 후 7일이 지난 행은 주기 정리 작업(운영 환경, 기동 60초 후와 이후 `MEDIA_CLEANUP_INTERVAL_HOURS`마다)에서 삭제합니다. 폐기됐지만 아직 만료 전인 행은 재사용 탐지에 쓰이므로 남깁니다.

### 4.2 `households` / `household_members` / `invite_codes`
- `household_members`: `(household_id, user_id)` 유니크 제약, `role`은 `OWNER` | `MEMBER`.
- `invite_codes`: 영숫자 8자리 유니크 코드, 만료 시간(`expires_at`) 및 최대 사용 횟수(`max_uses`). 만료 후 7일이 지난 행은 같은 주기 정리 작업에서 삭제합니다(Phase 48).

### 4.3 `storage_locations` (자유 트리 구조)
- `parent_id`: 최상위 보관 장소는 `NULL`, 하위 구역은 부모 `storage_locations.id` 참조.
- **무결성 규칙**: 동일 `household_id` 소속 검증 및 순환 참조(Cycle) 방지.
- **DB 중립적 트리 조회 방식**:
  - 가정당 보관 장소 노드 수는 통상 10~100개 수준이므로, `WHERE household_id = :household_id ORDER BY sort_order, id`로 한 번에 조회 후 백엔드(Rust 서비스 계층)에서 트리와 전체 경로(`full_path`)를 조립하는 방식이 **가장 빠르고 PostgreSQL/SQLite 양쪽에서 100% 동일하게 동작**합니다.
  - 특정 노드의 모든 하위 `location_id` 필터링이 DB 쿼리 레벨에서 필요할 경우, 양쪽이 모두 지원하는 표준 `WITH RECURSIVE` 쿼리를 사용합니다.

### 4.4 `items`, `household_categories` & `activity_logs`
- `household_categories`: 가구별 커스텀 카테고리 정의 테이블. `(household_id, code)` 복합 유니크 제약. 기본 7종(`FRESH`, `MEAT_FISH`, `DAIRY`, `PROCESSED`, `BEVERAGE`, `SAUCE`, `ETC`)을 가구 생성(또는 최초 조회) 시 자동 시드하며, 앱에서 이름·아이콘·색상·정렬 순서를 수정하거나 신규 커스텀 코드(`CUSTOM_*`)를 추가·삭제할 수 있습니다.
- `items.category`: `String(30)` — 해당 가구의 `household_categories.code` 값 저장 (기본 7종 및 커스텀 카테고리 코드 지원).
- `items.expiry_type`: `USE_BY` | `BEST_BEFORE` | `NONE`
- `items.status`: `ACTIVE` | `CONSUMED` | `DISCARDED`
- `items.finished_at` (Nullable, Phase 54): 소비·폐기된 시각. 상태가 `CONSUMED`/`DISCARDED`로 **바뀔 때만** 기록하고, 다시 `ACTIVE`가 되면(묶음 추가·장보기 입고 합치기) `NULL`로 지웁니다. 같은 상태에서의 수정·사진 정리·카테고리 이관·보관 장소 이동은 `updated_at`만 바꾸고 이 값은 그대로 둡니다. 월별 통계(`GET /items/stats`)와 `detail` 사진 정리 기준은 `COALESCE(finished_at, updated_at)`입니다. 마이그레이션 `0013_add_item_finished_at`이 기존 완료 품목을 `updated_at`으로 채운 뒤, `activity_logs`에 마지막 소비·폐기 기록(`CONSUMED`·`DISCARDED`·`LOT_DISCARDED`)이 있으면 그 시각으로 보정합니다. API 응답에는 노출하지 않습니다.
- `items.detail_image_key` / `items.thumb_image_key` (Nullable): DB에 이미지 바이너리를 저장하지 않고, OCI Object Storage(또는 `/data/media`) 오브젝트 키만 보관합니다. `CONSUMED`/`DISCARDED` 전환(`finished_at`) 후 30일이 지난 품목의 `detail_image_key`는 배치/TTL 정책에 의해 정리(`NULL` 초기화 및 오브젝트 삭제)됩니다.
- `activity_logs`: `entity_type`(`ITEM`|`LOCATION`|`CATEGORY`|`MEMBER`|`SHOPPING_ITEM`), `action_type`(`CREATED`|`UPDATED`|`MOVED`|`CONSUMED`|`DISCARDED`|`DELETED`|`JOINED`|`LEFT`|`OWNER_TRANSFERRED`(Phase 59)|`PURCHASED`|`UNPURCHASED`|`CLEARED`), `detail_json` 저장.
- `activity_logs` 인덱스: `(household_id, created_at)`, `(household_id, id)`(Phase 70, 마이그레이션 `0015_add_activity_household_ix`) — 활동 기록 목록은 `household_id`로 거른 뒤 `id` 역순 키셋(`id < cursor ORDER BY id DESC LIMIT n`)으로 읽으므로 뒤 인덱스로 필요한 행만 바로 읽습니다.

### 4.4.1 `item_lots` (품목 묶음, Phase 36)
- 한 품목 안에서 `수량 · 유통기한 · 개봉일`이 같은 단위. 상세 규칙: [품목 묶음 명세](../03-features/06-item-lots.md).
- 컬럼: `item_id`(FK → `items.id`, `ON DELETE CASCADE`), `household_id`(FK, 가구 범위 조회·권한 확인용 중복 보관), `quantity`/`initial_quantity`(`NUMERIC(10,2)`), `expiry_date`(NULL 허용), `opened_at`(DATE, NULL = 미개봉), `memo`(`VARCHAR(200)`), `status`(`ACTIVE`|`CONSUMED`|`DISCARDED`), `created_by`(FK → `users.id`), `created_at`/`updated_at`.
- **`items.quantity`·`items.expiry_date`는 ACTIVE 묶음의 합계·최솟값 캐시**이며 서버가 묶음 변경과 같은 트랜잭션에서 갱신합니다. 기존 인덱스·조회(임박 품목, AI 메뉴, 통계)는 그대로 품목 캐시를 씁니다.
- 마이그레이션 `0012_add_item_lots`(PostgreSQL·SQLite): 테이블·인덱스 생성 후 모든 기존 품목에 묶음 1개를 백필(품목의 `quantity`·`initial_quantity`·`expiry_date`·`status`·`created_by`·시각 복사).

### 4.4.2 `media_uploads` (사진 업로드 키 발급 기록, Phase 62)
- `photo-upload-url`이 발급한 detail·thumb 키 1개당 1행. 발급된 키만 업로드·품목 연결을 허용하고 한 키를 한 품목만 쓰게 합니다. 규칙: [API 명세 2.5.1절](./04-api-spec.md#251-품목-사진-파일-media).
- 컬럼: `key`(`VARCHAR(255)`, PK — 미디어 키), `household_id`(FK → `households.id`, `ON DELETE CASCADE`), `issued_by`(FK → `users.id`, `ON DELETE SET NULL`, NULL 허용), `issued_at`, `expires_at`(발급 + 300초), `uploaded_at`(NULL = 아직 업로드 전), `claimed_item_id`(FK → `items.id`, `ON DELETE SET NULL`, NULL = 품목에 연결 전).
- 품목 사진 교체·삭제, 품목 삭제, 보관 장소 일괄 삭제, 소비·폐기 후 `detail` 사진 정리 때 이전 키의 행을 지웁니다(`ON DELETE SET NULL`은 놓친 경로의 안전망 — 연결이 풀린 행은 미사용 정리 대상). `claimed_item_id IS NULL`이고 `expires_at`이 24시간 넘게 지난 행은 주기 정리 작업이 지우고 커밋 뒤 파일을 지웁니다.
- 마이그레이션 `0014_add_media_uploads`(PostgreSQL·SQLite): 테이블·인덱스 생성 후 기존 품목의 `detail_image_key`·`thumb_image_key`(빈 문자열 제외)를 연결된 키로 백필(`issued_by` = 품목 `created_by`, `issued_at`·`expires_at`·`uploaded_at` = 품목 `created_at`). 같은 키를 여러 품목이 쓰고 있으면 id가 가장 작은 품목에 연결합니다.
- **운영 반영 위험**: 운영은 PostgreSQL이며 백필은 `items` 전체를 한 번 훑는 `INSERT … SELECT`(품목당 최대 2행)라 현재 규모(품목 수십 개)에서는 즉시 끝납니다. 배포 전 `SELECT detail_image_key, COUNT(*) FROM items GROUP BY 1 HAVING COUNT(*) > 1`(thumb도 같음)로 공유 키가 있는지 확인하고, 있으면 연결받지 못한 품목은 자기 키를 유지·조회할 수는 있지만 그 사진을 교체·삭제해도 파일이 남는다는 점을 기록합니다. 되돌릴 때는 서버를 이전 버전으로 돌려도 테이블이 남아 있을 뿐 동작에 영향이 없습니다(이전 서버는 테이블을 읽지 않음).

### 4.4.3 `idempotency_keys` (생성 요청 중복 방지 키, Phase 137)
- `Idempotency-Key` 헤더가 붙은 생성 요청(품목 등록·묶음 추가·묶음 일부 개봉·장보기 추가·장소 추가) 1건당 1행. 규칙: [API 명세 `생성 요청 중복 방지 키`](./04-api-spec.md).
- 컬럼: `id`(PK), `user_id`(FK → `users.id`, `ON DELETE CASCADE`), `scope`(`VARCHAR(160)`, `POST` + 경로 틀, 예: `POST /households/{household_id}/items`), `idempotency_key`(`VARCHAR(128)`), `request_hash`(`VARCHAR(64)`, 실제 경로·쿼리 + 본문 SHA-256 16진수), `status_code`·`content_type`·`response_body`(`TEXT`, 256KB까지; 처리 중이면 NULL), `created_at`, `completed_at`(NULL = 처음 요청 처리 중).
- 인덱스: `UQ(user_id, scope, idempotency_key)`(같은 키 동시 요청은 한쪽만 들어감), `(created_at)`(정리). 실패(2xx 아님) 응답은 행을 지워 저장하지 않습니다.
- `IDEMPOTENCY_KEY_RETENTION_HOURS`(기본 24시간)가 지난 행은 주기 정리 작업이 500행씩 지웁니다. 처리 중으로 5분 넘게 남은 행은 같은 키가 다시 오면 지우고 다시 실행합니다.
- 마이그레이션 `0017_add_idempotency_keys`(PostgreSQL·SQLite): 빈 테이블·인덱스만 만들어 백필이 없습니다. 이전 서버로 되돌려도 테이블이 남을 뿐 영향이 없습니다.

### 4.5 `shopping_items` (가구 공유 장보기 리스트)
- 가구당 단일 공유 장보기 리스트 항목을 저장합니다.
- `is_purchased`: 구매 완료 여부(기본 `false`).
- `purchased_by` / `purchased_at`: 누군가 구매 완료 체크 시 구매자 `users.id`와 구매 시각(UTC)을 기록하여 다른 가족이 중복 구매하지 않도록 표시합니다. 구매 취소 시 `NULL`로 초기화됩니다.

### 4.6 `households` 위치 설정 & `menu_recommendations` (AI 오늘의 메뉴 추천)
- `households.region_name` (`String(100)`, Nullable): **쓰지 않음(Phase 261–264).** 예전에는 주변 마트 검색 기본 동네 주소를 저장했습니다. 열은 남아 있지만 서버가 읽지도 쓰지도 않고 값은 항상 `NULL`입니다(저장돼 있던 값은 정리 명령 `scrub-location-data`가 `NULL`로 바꿈, API 응답은 항상 `null`).
- `households.preferred_marts` (`String(255)`, Nullable): **쓰지 않음(Phase 261–264).** 예전에는 쉼표 구분 선호 마트/쇼핑몰 목록을 저장했습니다. 위와 같이 항상 `NULL`입니다. 두 열을 지우는 마이그레이션은 없습니다(구조 변경 없음).
- `menu_recommendations`: `id`, `household_id`(FK), `requested_by`(FK), `request_context_json`(`Text`), `result_json`(`Text`), `model_name`(`String(64)`), `created_at`(`TIMESTAMPTZ`) 저장. `request_context_json`의 `latitude`·`longitude`·`region_override`는 키만 남고 값은 `null`, `result_json`의 `resolved_region`은 항상 `대한민국`, 가격 후보 칸은 `[]`·예상 비용 칸은 `null`입니다(Phase 258–264, 예전 행은 같은 정리 명령이 맞춤).

### 4.6.1 `household_menu_preferences` / `menu_cooked_events` (못 먹는 재료·요리했어요 기록, Phase 145)
- 마이그레이션 `0019_add_menu_prefs_cooked`.
- `household_menu_preferences`: 가구당 한 행(`household_id` PK, FK → `households.id` `ON DELETE CASCADE`). `avoid_ingredients`(`TEXT`, JSON 문자열 배열 — 정리 뒤 최대 20개·각 50자), `updated_at`, `updated_by`(FK → `users.id`, `ON DELETE SET NULL`). `PUT`은 `INSERT … ON CONFLICT (household_id) DO UPDATE`로 덮어씁니다. 행이 없으면 빈 목록으로 봅니다.
- `menu_cooked_events`: `id`, `household_id`(FK `CASCADE`), `recommendation_id`(FK → `menu_recommendations.id`, `SET NULL`), `menu_index`(`INTEGER`), `menu_title`(`VARCHAR(150)`), `title_key`(`VARCHAR(150)`, 정규화 메뉴 이름 — 소문자·괄호 안 제거·글자와 숫자만), `cooked_date`(`DATE`, KST), `cooked_by`(FK → `users.id`, `SET NULL`), `cooked_at`(`TIMESTAMPTZ`). `UQ(household_id, title_key, cooked_date)`로 같은 날 같은 메뉴는 한 번(기록 API는 가구 잠금 `MenuCooked` 뒤 먼저 찾아 있으면 그 행을 돌려줌). 180일 지난 행은 주기 정리 작업이 500행씩 지웁니다.

### 4.6.2 `menu_feedback` (메뉴 평가 좋아요·별로예요, Phase 164)
- 마이그레이션 `0020_add_menu_feedback` (테이블·인덱스 추가만).
- `id`, `household_id`(FK `CASCADE`), `recommendation_id`(FK → `menu_recommendations.id`, `SET NULL`), `menu_index`(`INTEGER`), `menu_title`(`VARCHAR(150)`), `title_key`(`VARCHAR(150)`, `menu_cooked_events`와 같은 정규화), `dish_type`(`VARCHAR(20)`, 선택), `rating`(`VARCHAR(10)`, `LIKE`·`DISLIKE`), `rated_by`(FK → `users.id`, `SET NULL`), `created_at`, `updated_at`(`TIMESTAMPTZ`).
- `UQ(household_id, title_key)`: 가구+메뉴 이름 키당 마지막 평가 하나(`INSERT ... ON CONFLICT DO UPDATE`, 취소는 행 삭제). `updated_at`이 365일 지난 행은 주기 정리 작업이 500행씩 지웁니다.

### 4.7 `diagnostic_reports` (원격 진단 리포트 — 14일 자동 만료, Phase 18)
- `id` (PK), `user_id` (FK → `users.id`, `ON DELETE CASCADE`), `app_version` (`String(64)`), `device_model` (`String(100)`), `android_version` (`String(32)`), `event_count` (`Integer`), `summary` (`String(300)`), `payload_text` (`Text`, 요청은 1~65,536자, 민감정보 마스킹 후 `DIAGNOSTIC_REPORT_MAX_CHARS`(기본 32,768자)로 잘라 저장), `created_at` (`TIMESTAMPTZ`), `expires_at` (`TIMESTAMPTZ`, 기본 `created_at + 14일`).
- 인덱스: `(created_at)`, `(expires_at)` — 최신 리포트 조회 및 주기적 만료 정리 최적화.

### 4.8 `feature_requests` (인앱 기능 제안 · 개발 메모, Phase 19)
- `id` (PK), `user_id` (FK → `users.id`, `ON DELETE CASCADE`), `category` (`String(20)`: `FEATURE` | `BUG` | `UI`), `title` (`String(120)`), `content` (`Text`, 최대 4,000자·민감정보 마스킹), `status` (`String(20)`: `OPEN` | `IN_PROGRESS` | `DONE`), `app_version` (`String(64)`, Nullable), `created_at`, `updated_at`.
- 인덱스: `(status, created_at)` — 미완료 요청 필터 및 최신순 조회 최적화.

### 4.9 `ai_usage_logs` (AI 모델별 무료 한도 사용량 기록, Phase 24)
- LLM 호출 1건당 1행을 기록해 무료 버킷 잔여량(`/menu-recommendations/status`, `/usage`)과 추천별 `usage_summary`를 계산합니다. 상세 정책은 [AI 메뉴 추천 2.5절](../03-features/05-ai-menu-recommendation.md#25-멀티-llm-티어드-라우팅--무료-한도-관리-정책-phase-24)을 따릅니다.

| 컬럼 | 논리 타입 (레거시 SQLAlchemy 표기) | NULL | 설명 |
|---|---|---|---|
| `id` | `BIGINT` (`BigInteger` + `Identity()`) | N | PK |
| `household_id` | `BIGINT` (FK → `households.id`, `ON DELETE SET NULL`) | Y | 호출을 유발한 가구 (가구 삭제 후에도 서버 전체 한도 집계를 유지하기 위해 `SET NULL`) |
| `recommendation_id` | `BIGINT` (FK → `menu_recommendations.id`, `ON DELETE SET NULL`) | Y | 연결된 추천 작업 |
| `provider` | `VARCHAR(32)` (`String(32)`) | N | 무료 한도 버킷 키: `openai_bulk` \| `openai_premium` \| `gemini_free` |
| `model_name` | `VARCHAR(64)` (`String(64)`) | N | 실제 호출 모델 (예: `gpt-5.6-luna`, `gemini-3.8-flash`, 폴백 시 `gemini-3.5-flash-lite`) |
| `task_role` | `VARCHAR(32)` (`String(32)`) | N | `SUPERVISOR` \| `RECIPE_RESEARCH` \| `SYNTHESIS` \| `REPAIR` \| `DECISION`(Phase 148, 워커 결정 모델) \| `TIMEOUT_ESTIMATE`(Phase 56, 시간 초과 추정치). `PRICE_RESEARCH`는 Phase 264부터 새로 기록되지 않습니다(가격 조사 제거) — 예전 행에는 남아 있을 수 있고 검색 역할로 집계합니다 |
| `input_tokens` | `INTEGER` | N | 기본 `0` |
| `output_tokens` | `INTEGER` | N | 기본 `0` (Gemini는 `thoughtsTokenCount` 포함) |
| `total_tokens` | `INTEGER` | N | 기본 `0` (제공자 응답의 총 토큰, 없으면 `input_tokens + output_tokens`) |
| `search_calls` | `INTEGER` | N | 기본 `0` (Gemini Grounding 사용 요청 = `1`) |
| `created_at` | `TIMESTAMPTZ` (`DateTime(timezone=True)`, UTC) | N | 호출 완료 시각 |

- **ANSI SQL 기준 정의** (PostgreSQL 기준, 벤더 전용 타입·`JSONB` 미사용):
```sql
CREATE TABLE ai_usage_logs (
    id                BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
    household_id      BIGINT NULL REFERENCES households (id) ON DELETE SET NULL,
    recommendation_id BIGINT NULL REFERENCES menu_recommendations (id) ON DELETE SET NULL,
    provider          VARCHAR(32) NOT NULL,
    model_name        VARCHAR(64) NOT NULL,
    task_role         VARCHAR(32) NOT NULL,
    input_tokens      INTEGER DEFAULT 0 NOT NULL,
    output_tokens     INTEGER DEFAULT 0 NOT NULL,
    total_tokens      INTEGER DEFAULT 0 NOT NULL,
    search_calls      INTEGER DEFAULT 0 NOT NULL,
    created_at        TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX ix_ai_usage_logs_provider_created ON ai_usage_logs (provider, created_at);
CREATE INDEX ix_ai_usage_logs_household_created ON ai_usage_logs (household_id, created_at);
CREATE INDEX ix_ai_usage_logs_recommendation ON ai_usage_logs (recommendation_id);
```
- **마이그레이션**: 리비전 `0011_add_ai_usage_logs` (리비전 ID 22자, 32자 제한 준수, 이전 리비전 `0010_add_feature_requests`). Phase 25부터 `server/migrations/{postgres,sqlite}/0011_add_ai_usage_logs.sql`로 관리하며 `alembic_version` 테이블에 동일 리비전 ID를 기록합니다.
- **보존**: `AI_USAGE_LOG_RETENTION_DAYS`(기본 90일) 경과 행은 주기적으로 삭제합니다.

---

## 5. 주요 인덱스 전략

| 테이블 | 인덱스 컬럼 | 목적 |
|---|---|---|
| `storage_locations` | `(household_id, parent_id, sort_order)` | 가구별 트리 탐색 및 정렬 최적화 |
| `household_categories` | `(household_id, sort_order)` / `UQ(household_id, code)` | 가구별 커스텀 카테고리 정렬 조회 및 코드 중복 방지 |
| `items` | `(household_id, status, expiry_date)` | 임박/만료 품목 조회 및 WorkManager 동기화 |
| `items` | `(household_id, location_id, status)` | 특정 보관 장소 내 재고 목록 조회 |
| `items` | `(household_id, status, COALESCE(finished_at, updated_at), id)` (`ix_items_household_status_finished`) | 끝난 품목 목록 최근 순 500개·월별 통계 범위 조회 (Phase 141, 쿼리 식과 글자 그대로 같아야 SQLite도 사용) |
| `item_lots` | `(item_id, status)` | 품목별 ACTIVE 묶음 조회·캐시 재계산 |
| `item_lots` | `(household_id, status, expiry_date)` | 가구 단위 묶음 기한 조회 |
| `media_uploads` | `(claimed_item_id)` / `(expires_at)` | 품목별 연결 키 조회, 미사용 키 정리 (Phase 62) |
| `idempotency_keys` | `UQ(user_id, scope, idempotency_key)` / `(created_at)` | 같은 키 재요청 조회·동시 요청 한 번만, 보존 시간 정리 (Phase 137) |
| `shopping_items` | `(household_id, is_purchased, created_at)` | 장보기 리스트 미구매/구매완료 분리 정렬 조회 |
| `menu_recommendations` | `(household_id, created_at)` | 가구별 AI 메뉴 추천 히스토리 최신순 조회 |
| `menu_recommendations` | `(household_id, created_at) WHERE status = 'RUNNING'` (`ix_menu_recommendations_running`, 부분 인덱스) | 진행 중 작업 정리·재사용 조회 (Phase 141) |
| `menu_cooked_events` | `UQ(household_id, title_key, cooked_date)` (`ux_menu_cooked_events_daily`) | 같은 날 같은 메뉴 한 번 (Phase 145) |
| `menu_cooked_events` | `(household_id, cooked_at)` (`ix_menu_cooked_events_household_cooked`) | 가구 최근 3일 요리 기록 조회(반복 회피) (Phase 145) |
| `menu_cooked_events` | `(cooked_at)` (`ix_menu_cooked_events_cooked_at`) | 180일 보존 정리 (Phase 145) |
| `menu_feedback` | `UQ(household_id, title_key)` (`ux_menu_feedback_title`) | 가구+메뉴당 마지막 평가 한 행 (Phase 164) |
| `menu_feedback` | `(household_id, updated_at)` (`ix_menu_feedback_household_updated`) | 최근 60일 별로예요·180일 좋아요 조회 (Phase 164) |
| `menu_feedback` | `(updated_at)` (`ix_menu_feedback_updated_at`) | 365일 보존 정리 (Phase 164) |
| `activity_logs` | `(household_id, created_at)` | 가구별 최신 변경 이력 조회 |
| `ai_usage_logs` | `(provider, created_at)` | 버킷별 당일(리셋 주기) 서버 전체 무료 한도 사용량 집계 |
| `ai_usage_logs` | `(household_id, created_at)` | 가구별 최근 AI 사용 내역 조회 (`/usage`의 `recent_runs`) |
| `ai_usage_logs` | `(recommendation_id)` | 추천별 `usage_summary` 합산 |

---

## 변경 이력

| 날짜 | 변경 내용 | 주요 파일 |
|---|---|---|
| 2027-01-01 | 본문 정리 — 제거된 위치·동네·가격 기능 설명을 현재 동작으로 고침 | (문서) |
| 2027-01-01 | Phase 264: `households.region_name`·`preferred_marts` 는 쓰지 않음(정리 명령이 `NULL` 로). 추천 결과의 가격 칸·지역은 빈 값·상수. 구조 변경 없음 | `server/src/admin_scrub.rs` |
| 2027-01-01 | Phase 258: `menu_recommendations.request_context_json` 의 `latitude`·`longitude` 는 저장할 때 `null`(요청 원문에서 좌표만 뺌). 구조 변경 없음 | `server/src/ai/schema.rs`, `server/src/routes/menu_recommendations.rs` |
| 2026-12-25 | Phase 242: `menu_recommendations.trace_json`(TEXT, NULL) — 추천 실행 기록(단계별 시간·개수, 숫자·코드만). 마이그레이션 `0022_add_menu_rec_trace` | `server/migrations/*/0022_add_menu_rec_trace.sql` |
| 2026-11-21 | `items` 테이블에 외부 스토리지 연동용 `detail_image_key`, `thumb_image_key` 컬럼 추가 (이미지 바이너리 DB 미저장 및 TTL 정리 정책 반영) | `docs/02-architecture/03-database-erd.md` |
| 2026-11-25 | `users` 테이블에 가족 전용 자체 인증 컬럼(`username`, `password_hash`, `failed_login_attempts`, `locked_until`) 추가 | `docs/02-architecture/03-database-erd.md` |
| 2026-11-26 | `shopping_items` 테이블 및 `(household_id, is_purchased, created_at)` 인덱스 추가 (가구 공유 장보기 리스트 및 중복 구매 방지용 구매자·시각 기록) | `docs/02-architecture/03-database-erd.md` |
| 2026-11-30 | `households` 위치 컬럼(`region_name`, `preferred_marts`) 및 `menu_recommendations` 테이블·인덱스 추가 (Phase 7 AI 오늘의 메뉴 추천) | `docs/02-architecture/03-database-erd.md` |
| 2026-12-06 | `feature_requests` 테이블 및 `(status, created_at)` 인덱스 추가 (Phase 19 인앱 기능 제안·개발 메모) | `docs/02-architecture/03-database-erd.md` |
| 2026-12-06 | `diagnostic_reports` 테이블 및 `(created_at)`/`(expires_at)` 인덱스 추가 (Phase 18 원격 진단 리포트 · 14일 TTL 자동 만료) | `docs/02-architecture/03-database-erd.md` |
| 2026-12-08 | Phase 24 구현 완료 — `server/app/db/models/ai_usage_log.py` 및 Alembic `0011_add_ai_usage_logs`(`down_revision=0010_add_feature_requests`, 리비전 길이 테스트 포함)가 본 문서 4.9절 컬럼·인덱스·FK(`ON DELETE SET NULL`)와 일치함을 확인 | `server/app/db/models/ai_usage_log.py`, `server/alembic/versions/0011_add_ai_usage_logs.py` |
| 2026-12-08 | `ai_usage_logs.model_name` 예시를 Phase 24 Gemini 기본 모델(`gemini-3.8-flash`)·폴백 모델로 갱신 | `docs/02-architecture/03-database-erd.md` |
| 2026-12-08 | `ai_usage_logs` 테이블(ANSI SQL 정의, FK `ON DELETE SET NULL`) 및 `(provider, created_at)`/`(household_id, created_at)`/`(recommendation_id)` 인덱스, Alembic `0011_add_ai_usage_logs` 추가 (Phase 24 멀티 LLM 무료 한도 사용량 기록) | `docs/02-architecture/03-database-erd.md` |
| 2026-11-30 | `household_categories` 테이블·유니크/정렬 인덱스 추가 및 `items.category`/`shopping_items.category` 커스텀 코드 연동 명세 반영 (Phase 8) | `docs/02-architecture/03-database-erd.md` |
| 2026-12-09 | **Phase 25 백엔드 Rust 전환 반영** — 지원 DB를 PostgreSQL(운영/Supabase) + SQLite(개발·테스트)로 정리(Oracle ADB 지원 종료), 타입 매핑표를 PostgreSQL/SQLite 기준으로 교체, 마이그레이션 관리 위치(`server/migrations/{postgres,sqlite}/`, `alembic_version` 호환) 및 SQLite `0005`~`0007` PK 보정 명시 | `server/migrations/`, `server/src/db/migrate.rs`, `docs/02-architecture/03-database-erd.md` |
| 2026-12-10 | **Phase 36 품목 묶음(로트)** — `item_lots` 테이블(수량·유통기한·개봉일·상태), `items.quantity`/`expiry_date`를 ACTIVE 묶음 합계·최솟값 캐시로 정의, 인덱스 `(item_id, status)`·`(household_id, status, expiry_date)`, 마이그레이션 `0012_add_item_lots` 백필 | `docs/02-architecture/03-database-erd.md`, `server/migrations/{postgres,sqlite}/0012_add_item_lots.sql` |
| 2026-12-14 | **Phase 48** — `refresh_tokens`·`invite_codes` 만료 후 7일 경과 행 주기 삭제 규칙 추가(4.1, 4.2) | `server/src/services/auth_cleanup.rs`, `server/src/jobs.rs`, `docs/02-architecture/03-database-erd.md` |
| 2026-12-14 | **Phase 54** — `items.finished_at`(소비·폐기 시각, Nullable) 추가. 월별 통계·`detail` 사진 정리 기준을 `updated_at`에서 `finished_at`으로 변경, 마이그레이션 `0013_add_item_finished_at` 백필(`updated_at` → 활동 기록 보정) | `server/migrations/{postgres,sqlite}/0013_add_item_finished_at.sql`, `server/src/routes/items.rs`, `server/src/services/media.rs`, `docs/02-architecture/03-database-erd.md` |
| 2026-12-14 | **Phase 59** — 활동 기록 `action_type`에 `LEFT`(기존 누락)·`OWNER_TRANSFERRED`(방장 넘기기) 명시. 마지막 구성원이 가구를 나가면 그 가구의 `invite_codes` 행 삭제(가구 데이터는 유지). 스키마 변경 없음 | `server/src/routes/households.rs`, `docs/02-architecture/03-database-erd.md` |
| 2026-12-14 | **Phase 62** — `media_uploads` 테이블(사진 업로드 키 발급·업로드·품목 연결 기록), 인덱스 `(claimed_item_id)`·`(expires_at)`, 마이그레이션 `0014_add_media_uploads`(기존 품목 키를 연결된 키로 백필), 운영 반영 위험 메모 | `docs/02-architecture/03-database-erd.md`, `server/migrations/{postgres,sqlite}/0014_add_media_uploads.sql` |
| 2026-12-15 | **Phase 70** — `activity_logs (household_id, id)` 인덱스, 마이그레이션 `0015_add_activity_household_ix` | `docs/02-architecture/03-database-erd.md`, `server/migrations/{postgres,sqlite}/0015_add_activity_household_ix.sql` |
| 2026-12-15 | **Phase 76** — `refresh_tokens.replaced_by_id`(후속 토큰 id) 추가, 마이그레이션 `0016_add_refresh_replaced_by` | `server/migrations/{postgres,sqlite}/0016_add_refresh_replaced_by.sql`, `server/src/routes/auth.rs` |
| 2026-12-15 | **Phase 99** — `diagnostic_reports.payload_text` 크기 설명을 코드와 맞춤(요청 1~65,536자, 마스킹 후 32,768자로 자름) | `server/src/routes/diagnostics/mod.rs`, `server/src/config.rs` |
| 2026-12-16 | **Phase 141** — 인덱스 `items (household_id, status, COALESCE(finished_at, updated_at), id)`(`ix_items_household_status_finished`)·부분 인덱스 `menu_recommendations (household_id, created_at) WHERE status = 'RUNNING'`(`ix_menu_recommendations_running`), 마이그레이션 `0018_add_items_finished_ix`(인덱스만, 백필 없음) | `server/migrations/{postgres,sqlite}/0018_add_items_finished_ix.sql`, `server/src/db/migrate.rs` |
| 2026-12-15 | **Phase 137** — `idempotency_keys` 테이블(생성 요청 중복 방지 키, 처음 성공 응답 저장), 인덱스 `UQ(user_id, scope, idempotency_key)`·`(created_at)`, 마이그레이션 `0017_add_idempotency_keys` | `server/migrations/{postgres,sqlite}/0017_add_idempotency_keys.sql`, `server/src/idempotency.rs` |
| 2026-12-18 | **Phase 145** — `household_menu_preferences`(가구 못 먹는 재료 JSON 배열)·`menu_cooked_events`(요리했어요 기록, `UQ(household_id, title_key, cooked_date)`·`(household_id, cooked_at)`·`(cooked_at)`, 180일 보존) 테이블, 마이그레이션 `0019_add_menu_prefs_cooked` | `server/migrations/{postgres,sqlite}/0019_add_menu_prefs_cooked.sql`, `server/src/db/migrate.rs` |
| 2026-12-25 | **Phase 226** — `activity_logs` 색인 `ix_activity_logs_entity (household_id, entity_type, entity_id, id)`(품목별 기록 조회·되돌리기), 마이그레이션 `0021_add_activity_entity_ix`(색인 추가만) | `server/migrations/{postgres,sqlite}/0021_add_activity_entity_ix.sql`, `server/src/db/migrate.rs` |
| 2026-12-18 | **Phase 164** — `menu_feedback`(메뉴 평가 `LIKE`·`DISLIKE`, `UQ(household_id, title_key)`·`(household_id, updated_at)`·`(updated_at)`, 365일 보존) 테이블, 마이그레이션 `0020_add_menu_feedback` | `server/migrations/{postgres,sqlite}/0020_add_menu_feedback.sql`, `server/src/db/migrate.rs` |
