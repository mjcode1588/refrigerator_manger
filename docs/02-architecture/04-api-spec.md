# 04. REST API 명세 (API Specification)

> **상태**: 초안 (Draft)  
> **최종 수정일**: 2026-12-08  
> **관련 문서**: [DB ERD](./03-database-erd.md), [인증 및 가구 공유](../03-features/01-auth-and-household.md), [보관 장소 및 재고](../03-features/02-storage-and-inventory.md), [장보기 리스트](../03-features/04-shopping-list.md)

---

## 1. 공통 규격

- **Base URL**: `https://<your-oci-domain>/api/v1`
- **인증 헤더**: `Authorization: Bearer <access_token>` (로그인/토큰 갱신/헬스체크 제외 필수)
- **요청 추적 헤더**: 모든 응답에 `X-Request-ID` 헤더를 포함하여 클라이언트 오류 진단과 서버 로그를 1:1 매칭합니다.
- **Content-Type**: `application/json; charset=utf-8`
- **날짜/시간 포맷**:
  - 날짜(`expiry_date`): ISO 8601 `YYYY-MM-DD`
  - 타임스탬프: ISO 8601 UTC `YYYY-MM-DDTHH:MM:SSZ`

### 공통 에러 응답 포맷
```json
{
  "error": {
    "code": "AI_TIMEOUT",
    "message": "AI 메뉴 추천 응답 시간이 초과되었습니다.",
    "request_id": "a1b2c3d4e5f6",
    "details": {
      "stage": "deep_research",
      "error_type": "APITimeoutError",
      "model": "gpt-6-luna",
      "elapsed_ms": 75210
    }
  }
}
```

---

## 2. 엔드포인트 목록

### 2.1 시스템 / 헬스체크 / 릴리즈
| Method | Endpoint | 설명 | 인증 |
|---|---|---|---|
| `GET` | `/health` | 서버 및 DB 상태, 점검 모드(`maintenance`), 최소 앱 버전(`min_android_version_code`), 최신 앱 버전 코드/이름(`latest_android_version_code`, `latest_android_version_name`) 확인. **보안상 APK 다운로드 URL(`android_download_url`)이나 비밀 경로(`APK_DOWNLOAD_PATH`), DB 장애(`503`) 내부 예외 문자열(`detail`)은 노출하지 않음** | 불필요 |
| `GET` | `/releases/android/latest` | 최신 Android APK 메타데이터(`latest_android_version_code`, `latest_android_version_name`, `sha256`, `size_bytes`, `download_url`) 조회 (**IP Rate Limit 적용**) | 필요 |
| `GET` | `/releases/android/latest.apk` | 최신 Android 서명 APK 파일 스트리밍 다운로드 (`Cache-Control: private, no-store`, `X-Content-Type-Options: nosniff`, 경로 순회 차단 및 **IP Rate Limit 적용**) | 필요 |

### 2.2 인증 (`auth`)
> **Rate Limiting**: `/auth/*` 엔드포인트는 IP 기준 분당 요청 횟수 제한을 적용하며 초과 시 `429 TOO_MANY_REQUESTS`를 반환합니다.

| Method | Endpoint | 설명 | 인증 |
|---|---|---|---|
| `POST` | `/auth/register` | 가족 등록코드(`FAMILY_REGISTRATION_CODE`) 검증 및 최대 인원(`MAX_REGISTERED_USERS`, 기본 2명) 확인 후 아이디·비밀번호 계정 생성(`201 Created`) 및 JWT 발급. 에러: `REGISTRATION_DISABLED`(403), `INVALID_REGISTRATION_CODE`(403), `REGISTRATION_CLOSED`(403), `USERNAME_ALREADY_EXISTS`(409) | 불필요 |
| `POST` | `/auth/login` | 아이디·비밀번호(`scrypt` 상수시간 검증) 로그인 및 JWT 발급(`200 OK`). 5회 실패 시 15분 계정 잠금. 에러: `INVALID_CREDENTIALS`(401), `ACCOUNT_LOCKED`(429) | 불필요 |
| `POST` | `/auth/refresh` | Refresh Token으로 새 Access/Refresh Token **DB 조건부 `UPDATE ... WHERE revoked_at IS NULL` 기반 원자적 재발급** (Rotation). **이미 폐기된 토큰 재사용 감지 시(유예 윈도우 외) 해당 사용자의 전체 Refresh Token 일괄 폐기** | 불필요 |
| `POST` | `/auth/logout` | 현재 사용자의 본인 소유(`user_id` 일치) Refresh Token 폐기 | 필요 |
| `GET` | `/users/me` | 내 프로필 및 소속 가구 목록 조회 | 필요 |
| `PATCH` | `/users/me` | 닉네임 등 프로필 수정 | 필요 |

### 2.3 가구 및 가족 공유 (`households`)
| Method | Endpoint | 설명 | 권한 |
|---|---|---|---|
| `POST` | `/households` | 새 가구(우리집) 생성 (생성자가 `OWNER`) | 로그인 사용자 |
| `GET` | `/households` | 내가 속한 가구 목록 조회 | 로그인 사용자 |
| `PATCH` | `/households/{household_id}` | 가구 이름 수정 | `OWNER` |
| `GET` | `/households/{household_id}/members` | 가구 구성원 목록 조회 | `MEMBER`+ |
| `DELETE` | `/households/{household_id}/members/{user_id}` | 구성원 추방 또는 본인 탈퇴 | `OWNER` 또는 본인 |
| `POST` | `/households/{household_id}/invites` | 초대 코드 생성 (만료시간, 최대 사용 횟수 설정) | `OWNER` |
| `POST` | `/households/join` | 초대 코드 입력하여 가구 참여 (**원자적 `used_count` 차감 및 무차별 대입 방어용 Rate Limiting 적용**) | 로그인 사용자 |

### 2.4 보관 장소 트리 (`locations`)
| Method | Endpoint | 설명 | 권한 |
|---|---|---|---|
| `GET` | `/households/{household_id}/locations` | 가구의 전체 보관 장소 트리 조회 (`flat` 또는 `tree` 포맷) | `MEMBER`+ |
| `POST` | `/households/{household_id}/locations` | 새 보관 장소/하위 구역 생성 (`parent_id`, `storage_type`, `icon`, `sort_order` 선택) | `MEMBER`+ |
| `PATCH` | `/households/{household_id}/locations/{location_id}` | 이름, 보관 유형(`storage_type`), 아이콘, 정렬 순서, `parent_id`(이동, `change_parent=true`로 최상위 승격 가능) 수정 | `MEMBER`+ |
| `DELETE` | `/households/{household_id}/locations/{location_id}` | 보관 장소 삭제 (`strategy=restrict\|move\|cascade`, `move_to_location_id` 선택) | `MEMBER`+ |

### 2.4.1 커스텀 카테고리 (`categories`)
| Method | Endpoint | 설명 | 권한 |
|---|---|---|---|
| `GET` | `/households/{household_id}/categories` | 가구별 카테고리 목록 조회 (`sort_order, id` 순, 미등록 시 기본 7종 자동 시드) | `MEMBER`+ |
| `POST` | `/households/{household_id}/categories` | 새 커스텀 카테고리 생성 (`name`, `icon`, `color_hex`, `sort_order` — `201 Created`, 고유 `code` 자동 부여) | `MEMBER`+ |
| `PATCH` | `/households/{household_id}/categories/{category_id}` | 카테고리 표시 이름(`name`), 아이콘(`icon`), 색상(`color_hex`), 정렬 순서(`sort_order`) 수정 | `MEMBER`+ |
| `DELETE` | `/households/{household_id}/categories/{category_id}` | 카테고리 삭제 (`move_to_code` 쿼리로 소속 품목·장보기 항목 일괄 이관, 기본값 `ETC`, 마지막 1개 삭제 시 `400 LAST_CATEGORY_CANNOT_DELETE`) | `MEMBER`+ |

### 2.5 품목 재고 (`items`)
| Method | Endpoint | 설명 | 권한 |
|---|---|---|---|
| `GET` | `/households/{household_id}/items` | 품목 목록 조회 (필터: `location_id`, `include_sublocations`, `status`, `category`, `q`, `sort`) | `MEMBER`+ |
| `GET` | `/households/{household_id}/items/expiring` | 유통기한 임박/만료 품목 조회 (`within_days=7`, WorkManager 동기화용) | `MEMBER`+ |
| `POST` | `/households/{household_id}/items/photo-upload-url` | 품목 사진(`detail` 1280px WebP ≤500KB, `thumb` 400px WebP ≤100KB) 직접 업로드용 Pre-signed URL 발급 | `MEMBER`+ |
| `POST` | `/households/{household_id}/items` | 품목 등록 (`detail_image_key`, `thumb_image_key` 선택 포함) | `MEMBER`+ |
| `GET` | `/households/{household_id}/items/{item_id}` | 품목 상세 조회 | `MEMBER`+ |
| `PATCH` | `/households/{household_id}/items/{item_id}` | 품목 정보/수량/보관 장소 수정 | `MEMBER`+ |
| `POST` | `/households/{household_id}/items/{item_id}/consume` | 소비 처리 (`amount` 또는 `remaining_quantity` 지정 시 부분 수량 차감·남은 양 기록, 미지정 또는 0 남김 시 `CONSUMED` 전환, `note` 선택) | `MEMBER`+ |
| `POST` | `/households/{household_id}/items/{item_id}/discard` | 폐기 처리 (`DISCARDED` 전환) | `MEMBER`+ |
| `DELETE` | `/households/{household_id}/items/{item_id}` | 오등록 품목 영구 삭제 | `MEMBER`+ |

### 2.6 변경 이력 (`activities`)
| Method | Endpoint | 설명 | 권한 |
|---|---|---|---|
| `GET` | `/households/{household_id}/activities` | 가구 내 재고/장소/구성원 변경 이력 커서(Cursor) 기반 페이지네이션 조회 | `MEMBER`+ |

### 2.7 장보기 리스트 (`shopping-items`)
| Method | Endpoint | 설명 | 권한 |
|---|---|---|---|
| `GET` | `/households/{household_id}/shopping-items` | 가구 공유 장보기 리스트 조회 (미구매 상단 최신순 + 구매 완료 하단 최근 구매순, `purchased_by_nickname` 포함) | `MEMBER`+ |
| `POST` | `/households/{household_id}/shopping-items` | 장보기 품목 추가 (`201 Created`) | `MEMBER`+ |
| `PATCH` | `/households/{household_id}/shopping-items/{shopping_item_id}` | 장보기 품목 정보 수정 및 `is_purchased` 구매 완료/취소 토글 (`purchased_by`, `purchased_at` 자동 기록/초기화) | `MEMBER`+ |
| `DELETE` | `/households/{household_id}/shopping-items/{shopping_item_id}` | 장보기 품목 개별 삭제 (`204 No Content`) | `MEMBER`+ |
| `POST` | `/households/{household_id}/shopping-items/clear-purchased` | 구매 완료된 항목 일괄 비우기 (`deleted_count` 반환) | `MEMBER`+ |

### 2.8 가구 위치 설정 및 AI 오늘의 메뉴 추천 (`menu-recommendations`)
| Method | Endpoint | 설명 | 권한 |
|---|---|---|---|
| `PATCH` | `/households/{household_id}/location-settings` | 가구 동네 주소(`region_name`) 및 선호 마트(`preferred_marts`) 저장 | `MEMBER`+ |
| `GET` | `/households/{household_id}/menu-recommendations/status` | AI 서버 설정 상태 및 가구 일일 사용량 조회 (`ai_menu_mode`, `pipeline_mode`, `openai_model`, `fallback_models`, `api_key_configured`, `daiso_mcp_enabled`, `daily_limit`, `used_today`, `remaining_today`, `resets_at`, `today_recommendation_id` — 민감 키 미노출) | `MEMBER`+ |
| `POST` | `/households/{household_id}/menu-recommendations` | 오늘의 메뉴 추천 생성 (`async_mode=true` 시 즉시 작업 ID·`RUNNING` 반환 후 백그라운드 실행, 고속 구조화 파이프라인 + 자동 모델 폴백). **`selected_item_ids`(선택 주재료 ID 최대 30개, 타 가구·비활성 ID 포함 시 `400 INVALID_SELECTED_ITEMS`) 및 `fridge_only`(기본 `false`, 체크 시 `missing_ingredients`·가격 비교 생략, 빈 냉장고 시 `400 EMPTY_FRIDGE_INVENTORY`, 조합 불가 시 `422 NO_FRIDGE_ONLY_MENU_FOUND` 및 일일 한도 미차감) 지원**. 가구별 락 하에 LLM 호출 전 `RUNNING` 행 원자적 선점 예약으로 경쟁 조건(TOCTOU) 차단, 동기 실패 시 `FAILED` 전환. 가구당 하루 1회(KST 자정 초기화) 제한 초과 시 `429 AI_DAILY_LIMIT_REACHED`, `exclude_ingredients` 원소당 최대 50자 제한 | `MEMBER`+ |
| `GET` | `/households/{household_id}/menu-recommendations` | 가구 공유 AI 메뉴 추천 히스토리 목록 조회 (최신순, 기본 20건, `requested_by_nickname` 포함) | `MEMBER`+ |
| `GET` | `/households/{household_id}/menu-recommendations/{recommendation_id}` | 특정 AI 메뉴 추천 상세 및 비동기 작업 상태(`PENDING`/`RUNNING`/`SUCCEEDED`/`FAILED`, `progress_stage`, `error_code`, `error_message`, `requested_by_nickname`) 조회 | `MEMBER`+ |
| `POST` | `/households/{household_id}/menu-recommendations/{recommendation_id}/add-to-shopping` | 선택한 부족 재료를 가구 공유 장보기 리스트(`shopping_items`)에 일괄 추가 (`201 Created`) | `MEMBER`+ |

---

## 3. 주요 요청/응답 예시

### 품목 등록 (`POST /households/{household_id}/items`)
**Request**:
```json
{
  "location_id": 12,
  "name": "서울우유 1L",
  "category": "DAIRY",
  "quantity": 2,
  "unit": "팩",
  "expiry_date": "2026-11-26",
  "expiry_type": "USE_BY",
  "memo": "행사 상품 1+1",
  "detail_image_key": "households/1/items/20261121/uuid_detail.webp",
  "thumb_image_key": "households/1/items/20261121/uuid_thumb.webp"
}
```

**Response (`201 Created`)**:
```json
{
  "id": 105,
  "household_id": 1,
  "location_id": 12,
  "location_path": "주방 냉장고 > 냉장실 > 문쪽 선반",
  "name": "서울우유 1L",
  "category": "DAIRY",
  "quantity": 2.0,
  "initial_quantity": 2.0,
  "unit": "팩",
  "expiry_date": "2026-11-26",
  "expiry_type": "USE_BY",
  "d_day": 7,
  "status": "ACTIVE",
  "memo": "행사 상품 1+1",
  "detail_image_url": "https://objectstorage.../uuid_detail.webp",
  "thumb_image_url": "https://objectstorage.../uuid_thumb.webp",
  "updated_at": "2026-11-19T18:30:00Z"
}
```

### 품목 소비 및 남은 양 기록 (`POST /households/{household_id}/items/{item_id}/consume`)
**Request** (`amount` 또는 `remaining_quantity` 중 하나만 전달, 둘 다 생략 시 전량 소비):
```json
{
  "remaining_quantity": 0.5,
  "note": "반만 먹고 지퍼백 보관"
}
```

**Response (`200 OK`)**:
- `remaining_quantity > 0`인 경우 `status`는 `"ACTIVE"`로 유지되며 `quantity`가 `0.5`로 갱신되고 `initial_quantity`는 유지되어 잔여 비율(ProgressBar) 계산에 사용됩니다.
- `activity_logs`에는 `consumed`, `remaining`, `unit`, `note`(선택)가 함께 기록됩니다.

### AI 오늘의 메뉴 추천 생성 (`POST /households/{household_id}/menu-recommendations`, Phase 23 확장)
**Request** (`selected_item_ids` 미지정/빈 배열 시 기존처럼 전체 임박순 재고 사용, `fridge_only=true` 시 냉장고 보유 재료 + 기본 양념류만 사용):
```json
{
  "servings": 2,
  "max_cook_minutes": 30,
  "style_preference": "든든한 집밥",
  "exclude_ingredients": ["고수"],
  "prioritize_expiring": true,
  "selected_item_ids": [105, 108, 112],
  "fridge_only": true,
  "latitude": null,
  "longitude": null,
  "region_override": "서울 강남구 역삼동"
}
```

**Response (`201 Created`)**:
```json
{
  "id": 42,
  "household_id": 1,
  "requested_by_nickname": "엄마",
  "model_name": "gpt-6-luna",
  "status": "SUCCEEDED",
  "progress_stage": "완료",
  "error_code": null,
  "error_message": null,
  "resolved_region": "서울 강남구 역삼동",
  "fridge_only": true,
  "selected_item_ids": [105, 108, 112],
  "selected_item_names": ["삼겹살", "배추김치", "양파"],
  "fallback_notice": null,
  "menus": [
    {
      "title": "삼겹살 김치볶음",
      "summary": "냉장고에 있는 삼겹살과 김치, 양파만으로 빠르게 볶아내는 한 끼입니다.",
      "cook_minutes": 20,
      "difficulty": "쉬움",
      "recipe_url": "https://www.10000recipe.com/recipe/6873683",
      "recipe_source": "만개의레시피",
      "youtube_url": "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
      "youtube_video_id": "dQw4w9WgXcQ",
      "youtube_title": "초간단 삼겹살 김치볶음 황금레시피",
      "used_expiring_items": ["삼겹살", "양파"],
      "used_selected_items": ["삼겹살", "배추김치", "양파"],
      "pantry_seasonings": ["식용유", "설탕", "간장", "후추"],
      "available_ingredients": [
        {
          "name": "삼겹살",
          "required_amount": "400g",
          "matched_item_id": 105,
          "fridge_quantity": 400.0,
          "fridge_unit": "g",
          "days_until_expiry": 2
        }
      ],
      "missing_ingredients": [],
      "estimated_missing_cost_nearby_krw": null,
      "estimated_missing_cost_online_krw": null
    }
  ],
  "created_at": "2026-12-08T11:00:00Z"
}
```
> 참고: `youtube_url`, `youtube_video_id`, `youtube_title`은 선택 필드이며 검증된 유튜브 레시피 영상이 없을 경우 `null`로 반환됩니다(유튜브 호스트 허용 목록 및 oEmbed 실존 검증 적용).

**Phase 23 주요 에러 코드 (`POST /households/{household_id}/menu-recommendations`)**:
| HTTP | Error Code | 발생 조건 | 일일 한도 차감 |
|---|---|---|---|
| `400` | `INVALID_SELECTED_ITEMS` | `selected_item_ids` 중 현재 가구 소속이 아니거나 `ACTIVE` 상태가 아닌 `item_id` 포함 (타 가구 IDOR 차단) | 미차감 |
| `400` | `EMPTY_FRIDGE_INVENTORY` | `fridge_only=true` 요청 시 가구에 `ACTIVE` 재고가 0건인 경우 | 미차감 |
| `422` | `NO_FRIDGE_ONLY_MENU_FOUND` | `fridge_only=true`에서 냉장고 재료 + 기본 양념만으로 조리 가능한 메뉴가 0건인 경우 (비동기 모드에서는 `status="FAILED"` 반환) | 미차감 |
| `429` | `AI_DAILY_LIMIT_REACHED` | 당일(KST) 가구당 허용 횟수(`RUNNING`/`SUCCEEDED`) 도달 | - |

### 원격 진단 리포트 전송 및 조회 (`POST/GET /diagnostics/reports`, Phase 18)
- **목적**: Git 저장소 쓰기 키 노출 없이 앱 내 진단·오류 로그를 서버 DB에 안전하게 보관(14일 TTL 자동 만료)하고, 개발 PC에서 CLI(`scripts/fetch_diagnostics.py`)로 조회합니다.
- **보안 규격**:
  - 인증된 가족 계정(`Authorization: Bearer <access_token>`)만 호출 가능
  - IP 기준 Rate Limit(`rate_limit_diagnostic_report_per_minute`, 기본 분당 5회) 및 페이로드 최대 32KB 제한
  - 앱 전송 전 + 서버 저장 전 이중 정규식 마스킹(`Bearer ...`, `token`, `password`, `Cookie`, `api_key`, 이메일 등 → `[REDACTED]`)
- **`POST /api/v1/diagnostics/reports`** (`201 Created`):
  - Request: `{ "app_version": "0.1.42 (42)", "device_model": "SM-S911N", "android_version": "15", "event_count": 3, "summary": "...", "payload_text": "..." }`
  - Response: `{ "id": 12, "created_at": "...", "expires_at": "..." }`
- **`GET /api/v1/diagnostics/reports?limit=20`** (`200 OK`):
  - 최근 저장된(만료되지 않은) 진단 리포트 목록을 최신순으로 반환하며 `limit_inbox` Rate Limit(분당 30회)을 적용합니다.
  - **권한 분리**: 로컬 훅/CLI 전용 `X-Inbox-Key: <INBOX_READ_KEY>` 또는 `INBOX_ADMIN_USERNAMES` 운영자 계정은 전체 리포트를 조회하고, 일반 앱 JWT 사용자는 본인(`user_id`)이 제출한 리포트만 조회할 수 있습니다(일반 가구/재고 API는 `X-Inbox-Key`로 접근 불가).

### 인앱 기능 제안 · 개발 메모 (`POST/GET/PATCH/DELETE /feedback`, Phase 19)
- **목적**: 앱 사용 중 필요한 기능이나 개선 사항을 바로 메모해 서버 DB에 저장하고, 개발 PC에서 CLI(`scripts/fetch_feedback.py`)로 조회해 개발에 반영합니다.
- **보안 규격**: 인증된 가족 계정(`Authorization: Bearer <access_token>`) 전용, 등록 시 민감정보 마스킹 및 Rate Limit(등록 분당 5회, 인박스 조회/상태 변경 `limit_inbox` 분당 30회) 적용.
- **`POST /api/v1/feedback`** (`201 Created`): `{ "category": "FEATURE|BUG|UI", "title": "...", "content": "...", "app_version": "..." }`
- **`GET /api/v1/feedback?status=OPEN&limit=50`** (`200 OK`): 최신순 목록 반환 (`status` 생략 시 전체. `X-Inbox-Key`·`INBOX_ADMIN_USERNAMES` 운영자는 전체, 일반 JWT 사용자는 본인 작성분만 조회)
- **`PATCH /api/v1/feedback/{id}`** (`200 OK`): `{ "status": "OPEN|IN_PROGRESS|DONE" }` 상태 갱신 (`X-Inbox-Key`·`INBOX_ADMIN_USERNAMES` 운영자는 전체, 일반 JWT 사용자는 본인 작성분만 허용하며 타인 항목 시 `403 FORBIDDEN`)
- **`DELETE /api/v1/feedback/{id}`** (`204 No Content`): 작성자 본인 항목 삭제 (타인 요청 시 `403 FORBIDDEN`)

---

## 변경 이력

| 날짜 | 변경 내용 | 주요 파일 |
|---|---|---|
| 2026-12-08 | Phase 23 AI 메뉴 추천 고도화 — `POST /menu-recommendations` 요청(`selected_item_ids`, `fridge_only`) 및 응답(`fridge_only`, `selected_item_ids`, `selected_item_names`, `fallback_notice`, `used_selected_items`, `pantry_seasonings`, `youtube_url`, `youtube_video_id`, `youtube_title`) 스펙과 에러 코드(`INVALID_SELECTED_ITEMS`, `EMPTY_FRIDGE_INVENTORY`, `NO_FRIDGE_ONLY_MENU_FOUND`) 추가 | `docs/02-architecture/04-api-spec.md` |
| 2026-12-07 | Phase 22 보안 하드닝 — `/health`에서 `android_download_url` 제거 및 인증 기반 `GET /releases/android/latest(.apk)` 신설, 인박스 `limit_inbox` Rate Limit 및 운영자/본인 권한 분리, AI 추천 일일 한도 `RUNNING` 원자적 선점·`exclude_ingredients` 50자 제한, `/auth/refresh` 조건부 `UPDATE` 적용 | `docs/02-architecture/04-api-spec.md`, `server/app/` |
| 2026-12-06 | 인앱 기능 제안·개발 메모 엔드포인트(`POST/GET/PATCH/DELETE /feedback`) 명세 추가 (Phase 19) | `docs/02-architecture/04-api-spec.md` |
| 2026-12-06 | 원격 진단 리포트 수집·조회 엔드포인트(`POST/GET /api/v1/diagnostics/reports`) 및 이중 마스킹·Rate Limit·14일 TTL 명세 추가 (Phase 18) | `docs/02-architecture/04-api-spec.md` |
| 2026-11-21 | 품목 사진 2단계 WebP(`detail` + `thumb`) 업로드를 위한 `/items/photo-upload-url` 엔드포인트 및 품목 등록 요청/응답 이미지 필드(`detail_image_key`, `thumb_image_key`, `detail_image_url`, `thumb_image_url`) 추가 | `docs/02-architecture/04-api-spec.md` |
| 2026-11-21 | `/items/{item_id}/consume` 요청 스펙에 남은 양 직접 기록(`remaining_quantity`) 및 소비 메모(`note`) 필드 추가 | `docs/02-architecture/04-api-spec.md` |
| 2026-11-21 | 품목 응답(`ItemResponse`)에 기준 수량(`initial_quantity`) 필드 추가 (남은 양 ProgressBar 백엔드 동기화용) | `docs/02-architecture/04-api-spec.md`, `docs/02-architecture/03-database-erd.md` |
| 2026-11-21 | 보안 하드닝 규격 반영 — `/health` DB 내부 에러 문자열(`detail`) 미노출, `/auth/*`·`/households/join` Rate Limiting(`429`), `/auth/refresh` 탈취 감지, `/auth/logout` 토큰 소유권 검증, `/households/join` 원자적 사용 횟수 차감 명세 추가 | `docs/02-architecture/04-api-spec.md` |
| 2026-11-22 | 백엔드 구현 반영 — 오류 코드 RATE_LIMITED(429), FORBIDDEN(403, 타인 refresh token 로그아웃), /health 503 응답에서 detail 제거 | server/app/core/config.py, server/app/core/rate_limit.py, server/app/main.py, server/app/api/routers/auth.py, server/app/api/routers/households.py, server/Caddyfile, server/entrypoint.sh, server/tests/test_security_hardening.py |
| 2026-11-25 | 소셜 로그인(`/auth/social/google`, `/auth/social/kakao`) 제거 및 가족 전용 자체 인증 엔드포인트(`POST /auth/register`, `POST /auth/login`) 및 에러 코드 명세 추가 | `docs/02-architecture/04-api-spec.md` |
| 2026-11-26 | 가구 공유 장보기 리스트 엔드포인트(`GET/POST/PATCH/DELETE /households/{household_id}/shopping-items`, `POST .../clear-purchased`) 추가 | `docs/02-architecture/04-api-spec.md` |
| 2026-11-30 | 가구 위치 설정(`PATCH /households/{household_id}/location-settings`) 및 AI 오늘의 메뉴 추천(`POST/GET /households/{household_id}/menu-recommendations`, `POST .../add-to-shopping`) 추가 | `docs/02-architecture/04-api-spec.md` |
| 2026-11-30 | 가구별 커스텀 카테고리 CRUD(`GET/POST/PATCH/DELETE /households/{household_id}/categories`) 및 보관 장소 `PATCH`/`DELETE` 옵션 상세 명세 보완 (Phase 8) | `docs/02-architecture/04-api-spec.md` |
| 2026-12-01 | `X-Request-ID` 요청 추적 헤더 및 에러 응답 `request_id`·AI 진단 `details`(`stage`, `error_type`, `model`, `elapsed_ms`, 마스킹된 `hint`) 규격 추가 (Phase 9) | `docs/02-architecture/04-api-spec.md`, `server/app/core/errors.py`, `server/app/main.py`, `server/app/services/menu_agent.py` |
| 2026-12-01 | AI 메뉴 추천 비동기 작업 모드(`POST ?async_mode=true`, `status`/`progress_stage`/`error_code`/`error_message`) 및 서버 상태 점검(`GET /menu-recommendations/status`) 추가 (Phase 10) | `docs/02-architecture/04-api-spec.md`, `server/app/api/routers/menu_recommendations.py`, `server/app/services/menu_agent.py` |
| 2026-12-01 | AI 메뉴 추천 가구당 하루 1회(KST 자정 초기화) 제한(`429 AI_DAILY_LIMIT_REACHED`), `/status` 일일 사용량 필드 및 응답 `requested_by_nickname` 명세 추가 (Phase 14) | `docs/02-architecture/04-api-spec.md` |
| 2026-12-05 | `PATCH /items/{id}` `clear_memo` 필드 추가, 품목 등록/수정 시 `detail_image_key`/`thumb_image_key` 가구 소속 검증(`400 INVALID_MEDIA_KEY`), `/items/{id}/consume` 422 표준 `AppError` 통일 및 고착 `RUNNING` AI 작업 자동 복구(`AI_JOB_STALE`) 명세 반영 (Phase 15) | `docs/02-architecture/04-api-spec.md` |
| 2026-12-05 | `POST /households/{id}/shopping-items/move-to-inventory` 일괄 입고, `GET /households/{id}/items/stats` 월간 소비·폐기 통계, `POST /auth/refresh` 5초 회전 유예 및 `GZipMiddleware` 응답 압축 명세 추가 (Phase 16) | `docs/02-architecture/04-api-spec.md` |
